package com.huangguo.drama

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.text.HtmlCompat
import java.util.UUID
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ProjectBackupManager
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files

const val EXTRA_EXTERNAL_IMPORT_CONSUMED = "com.huangguo.drama.EXTRA_EXTERNAL_IMPORT_CONSUMED"

private val SUPPORTED_EXTERNAL_IMPORT_EXTENSIONS = setOf("txt", "epub", "docx", "md", "markdown", "html", "xhtml", "zip")
private val PROVIDER_AUTHORITY = Regex("[A-Za-z0-9_.-]+")

internal fun isExternalContentUri(uri: Uri, packageName: String = com.huangguo.drama.engine.BuildConfig.APP_ID): Boolean {
    val authority = uri.encodedAuthority ?: return false
    return uri.scheme == "content" && uri.isHierarchical && uri.toString().length <= 8192 &&
        PROVIDER_AUTHORITY.matches(authority) && !authority.equals(packageName, ignoreCase = true) &&
        !authority.startsWith("$packageName.", ignoreCase = true) && !uri.path.isNullOrBlank()
}

private fun pendingExternalFile(context: Context, uri: Uri): File? {
    if (uri.scheme != "content" || uri.authority != "${context.packageName}.fileprovider") return null
    val parts = uri.pathSegments
    if (parts.size != 3 || parts[0] != "pending_external" ||
        !Regex("[a-f0-9-]{36}").matches(parts[1]) || parts[2].contains('/') || parts[2].contains('\\')) return null
    val root = File(context.cacheDir, "pending_external").canonicalFile
    val directory = File(root, parts[1]).canonicalFile
    val file = File(directory, parts[2]).canonicalFile
    return file.takeIf { directory.parentFile == root && it.parentFile == directory && it.isFile }
}

fun discardPendingExternalDocument(context: Context, uri: Uri) {
    pendingExternalFile(context, uri)?.parentFile?.deleteRecursively()
}

suspend fun retainExternalImportUri(context: Context, uri: Uri): Uri = withContext(Dispatchers.IO) {
    requireExternalReadAccess(context, uri)
    if (pendingExternalFile(context, uri) != null) return@withContext uri
    runCatching {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    if (context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }) {
        return@withContext uri
    }
    val document = describeExternalDocument(context, uri)
    val directory = File(context.cacheDir, "pending_external/${UUID.randomUUID()}")
    check(directory.mkdirs()) { "无法暂存分享文件" }
    try {
        val safeTitle = document.title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").ifBlank { "import" }
        val file = File(directory, "$safeTitle.${document.extension}")
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output -> copyBounded(input, output, externalImportLimit(document.extension)) }
        } ?: error("无法读取分享文件")
        currentCoroutineContext().ensureActive()
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    } catch (error: Throwable) {
        directory.deleteRecursively()
        throw error
    }
}

private fun requireExternalReadAccess(context: Context, uri: Uri) {
    if (pendingExternalFile(context, uri) != null) return
    require(isExternalContentUri(uri, context.packageName)) { "仅支持其他应用分享的内容文件" }
    val provider = context.packageManager.resolveContentProvider(requireNotNull(uri.authority), 0)
    require(provider == null || (provider.packageName != context.packageName &&
        provider.applicationInfo?.uid != Process.myUid())) { "不允许导入应用内部文件" }
    // A provider may be hidden by package visibility. Require an actual URI grant even then.
    require(context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
        Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
        "文件读取授权无效，请重新选择文件"
    }
}

fun extractExternalImportUris(intent: Intent?): List<Uri> {
    if (intent?.action != Intent.ACTION_SEND_MULTIPLE) return listOfNotNull(extractExternalImportUri(intent))
    return try {
        val streams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        }
        val clipped = intent.clipData?.let { clip ->
            (0 until minOf(clip.itemCount, 50)).mapNotNull { clip.getItemAt(it).uri }
        }.orEmpty()
        (streams.orEmpty().take(50) + clipped).filter { isExternalContentUri(it) }.distinct().take(50)
    } catch (_: RuntimeException) { emptyList() }
}

fun extractExternalImportUri(intent: Intent?): Uri? {
    if (intent == null) return null
    return try {
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
        uri?.takeIf { isExternalContentUri(it) }
            ?: if (intent.action == Intent.ACTION_SEND) {
                intent.clipData?.let { clip ->
                    (0 until clip.itemCount).firstNotNullOfOrNull { index ->
                        clip.getItemAt(index).uri?.takeIf { isExternalContentUri(it) }
                    }
                }
            } else null
    } catch (_: RuntimeException) {
        null // Malformed or incorrectly typed extras from another app.
    }
}

fun extractSharedText(intent: Intent?): String? {
    if (intent?.action != Intent.ACTION_SEND) return null
    val type = intent.type?.substringBefore(';')?.lowercase()
    if (type != null && type != "*/*" && !type.startsWith("text/")) return null
    return runCatching {
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(Intent.EXTRA_HTML_TEXT)?.let {
                HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
            }?.takeIf { it.isNotBlank() }
    }.getOrNull()
}

fun shouldProcessExternalImportIntent(
    intent: Intent?,
    isRestoredInstance: Boolean
): Boolean {
    if (isRestoredInstance || intent == null) return false
    if (runCatching { intent.getBooleanExtra(EXTRA_EXTERNAL_IMPORT_CONSUMED, false) }.getOrDefault(true)) return false
    return intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE
}

fun externalImportHint(intent: Intent): String =
    if (intent.action == Intent.ACTION_SEND && runCatching { intent.hasExtra(Intent.EXTRA_TEXT) }.getOrDefault(false)) {
        "请将文字保存为 TXT 或 Markdown 文件后分享，或在导演对话框中粘贴文字"
    } else {
        "无法读取此分享，请使用文件选择器选择文件并授予读取权限"
    }

fun markExternalImportIntentConsumed(intent: Intent?) {
    if (intent == null) return
    intent.putExtra(EXTRA_EXTERNAL_IMPORT_CONSUMED, true)
    intent.action = Intent.ACTION_MAIN
    intent.data = null
    intent.clipData = null
    intent.removeExtra(Intent.EXTRA_STREAM)
    intent.removeExtra(Intent.EXTRA_TEXT)
    intent.removeExtra(Intent.EXTRA_HTML_TEXT)
}

fun resolveExternalImportExtension(displayName: String, mimeType: String?): String {
    val normalizedMime = mimeType.orEmpty().substringBefore(';').trim().lowercase()
    val rawExt = displayName.substringAfterLast('.', "").trim().lowercase()
    return when {
        rawExt in SUPPORTED_EXTERNAL_IMPORT_EXTENSIONS -> rawExt
        normalizedMime in setOf("application/zip", "application/x-zip-compressed") -> "zip"
        normalizedMime == "application/epub+zip" -> "epub"
        normalizedMime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        normalizedMime in setOf("text/markdown", "text/x-markdown") -> "md"
        normalizedMime == "text/html" -> "html"
        normalizedMime == "application/xhtml+xml" -> "xhtml"
        normalizedMime == "text/plain" -> "txt"
        else -> rawExt
    }
}

fun resolveExternalImportTitle(
    displayName: String,
    fallback: String = "外部导入项目"
): String {
    return displayName.substringBeforeLast('.').trim().ifBlank { fallback }
}

fun resolveUriDisplayName(context: Context, uri: Uri): String {
    val queried = runCatchingCancellable {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()
    return queried?.trim()?.takeIf { it.isNotEmpty() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
}

suspend fun importNovelFileCreatingProject(
    repository: DramaRepository,
    file: File,
    defaultTitle: String,
    genre: DramaGenre,
    aspectRatio: String,
    providerId: String
): Result<DramaProject> {
    return runCatchingCancellable {
        val safeTitle = defaultTitle.trim().ifBlank { file.nameWithoutExtension.ifBlank { "导入小说项目" } }
        val created = repository.createProject(
            title = safeTitle,
            genre = genre,
            logline = "从本地小说文件《$safeTitle》导入的漫画项目",
            visualStyle = "精致国漫厚涂质感，35mm自然光影，漫画分镜叙事构图",
            providerId = providerId,
            aspectRatio = aspectRatio
        )
        try {
            val book = repository.importNovelFile(created.id, file).getOrThrow()
            val tempStem = file.nameWithoutExtension.trim()
            val finalTitle = book.bookTitle.trim()
                .takeIf { it.isNotBlank() && it != tempStem && it != "未命名小说" }
                ?: safeTitle
            if (finalTitle != created.title) {
                repository.updateProjectMetadata(created.id, finalTitle, genre, created.aspectRatio).getOrThrow()
            } else {
                created
            }
        } catch (e: Exception) {
            withContext(NonCancellable) {
                runCatching { repository.deleteProject(created.id) }.exceptionOrNull()?.let(e::addSuppressed)
            }
            throw e
        }
    }
}

data class ExternalDocument(val uri: Uri, val title: String, val extension: String) {
    val isArchive get() = extension == "zip"
}

suspend fun describeExternalDocument(context: Context, uri: Uri): ExternalDocument =
    withContext(Dispatchers.IO) {
        requireExternalReadAccess(context, uri)
        val name = resolveUriDisplayName(context, uri).substringAfterLast('/').substringAfterLast('\\')
        val type = runCatchingCancellable { context.contentResolver.getType(uri) }.getOrNull()
        val ext = resolveExternalImportExtension(name, type)
        require(ext in SUPPORTED_EXTERNAL_IMPORT_EXTENSIONS) { "仅支持 .txt / .epub / .docx / .md / .html / .xhtml / .zip" }
        val title = resolveExternalImportTitle(name).take(64).replace(Regex("[\\p{C}]"), "_")
        ExternalDocument(uri, title, ext)
    }



fun externalImportLimit(extension: String): Long = when (extension) {
    "zip" -> ProjectBackupManager.MAX_PORTABLE_ARCHIVE_BYTES
    "epub", "docx" -> NovelChapterParser.MAX_EPUB_TOTAL_BYTES
    else -> NovelChapterParser.MAX_PLAIN_TEXT_FILE_BYTES
}

suspend fun <T> withExternalFile(
    context: Context,
    document: ExternalDocument,
    block: suspend (File) -> T
): T = withContext(Dispatchers.IO) {
    requireExternalReadAccess(context, document.uri)
    require(document.extension in SUPPORTED_EXTERNAL_IMPORT_EXTENSIONS)
    val limit = externalImportLimit(document.extension)
    val directory = Files.createTempDirectory(context.cacheDir.toPath(), "external_").toFile()
    try {
        val safeTitle = document.title.take(64).replace(Regex("[^\\p{L}\\p{N} ._-]"), "_")
        val file = File(directory, "$safeTitle.${document.extension}")
        context.contentResolver.openInputStream(document.uri)?.use { input ->
            file.outputStream().use { output -> copyBounded(input, output, limit) }
        } ?: error("无法打开所选文件")
        currentCoroutineContext().ensureActive()
        block(file)
    } finally {
        directory.deleteRecursively()
    }
}

suspend fun importExternalDocument(
    context: Context,
    repository: DramaRepository,
    document: ExternalDocument,
    activeProviderId: String
): DramaProject = withExternalFile(context, document) { file ->
    when (document.extension) {
        "zip" -> repository.importPortableProjectZip(file)
        "docx" -> file.inputStream().use {
            repository.importNovelDocxAsProject(
                inputStream = it,
                defaultTitle = document.title,
                genre = DramaGenre.NOVEL_GENERAL,
                aspectRatio = ComicAspectRatio.PORTRAIT_3_4.ratio
            )
        }
        "md", "markdown" -> repository.importNovelMarkdownAsProject(
            rawText = readBoundedMarkdownText(file),
            defaultTitle = document.title,
            genre = DramaGenre.NOVEL_GENERAL,
            aspectRatio = ComicAspectRatio.PORTRAIT_3_4.ratio
        )
        else -> importNovelFileCreatingProject(
            repository, file, document.title, DramaGenre.NOVEL_GENERAL,
            ComicAspectRatio.PORTRAIT_3_4.ratio, activeProviderId
        )
    }.getOrThrow()
}

private fun hasBytesPrefix(bytes: ByteArray, vararg prefix: Int): Boolean {
    if (bytes.size < prefix.size) return false
    for (i in prefix.indices) {
        if (bytes[i] != prefix[i].toByte()) return false
    }
    return true
}

private fun readBoundedMarkdownText(file: File): String {
    val sample = ByteArray(minOf(file.length().coerceAtLeast(0L), 64L * 1024L).toInt())
    if (sample.isNotEmpty()) {
        file.inputStream().use { input ->
            var offset = 0
            while (offset < sample.size) {
                val n = input.read(sample, offset, sample.size - offset)
                if (n <= 0) break
                offset += n
            }
        }
    }
    val charset = when {
        hasBytesPrefix(sample, 0xEF, 0xBB, 0xBF) -> Charsets.UTF_8
        hasBytesPrefix(sample, 0xFF, 0xFE) -> Charsets.UTF_16LE
        hasBytesPrefix(sample, 0xFE, 0xFF) -> Charsets.UTF_16BE
        else -> {
            val decodedUtf8 = runCatching {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(sample))
            }.isSuccess
            if (decodedUtf8) Charsets.UTF_8 else java.nio.charset.Charset.forName("GB18030")
        }
    }
    val sb = StringBuilder(file.length().coerceAtMost(4L * 1024L * 1024L).toInt().coerceAtLeast(1024))
    file.bufferedReader(charset).use { reader ->
        val buf = CharArray(8192)
        while (true) {
            val read = reader.read(buf)
            if (read <= 0) break
            sb.append(buf, 0, read)
        }
    }
    return sb.toString().removePrefix("\uFEFF")
}
