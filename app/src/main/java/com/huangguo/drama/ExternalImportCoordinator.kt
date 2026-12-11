package com.huangguo.drama

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal const val EXTRA_EXTERNAL_IMPORT_CONSUMED = "com.huangguo.drama.EXTRA_EXTERNAL_IMPORT_CONSUMED"

private val SUPPORTED_EXTERNAL_IMPORT_EXTENSIONS = setOf("txt", "epub", "docx", "md", "markdown", "zip")

internal fun extractExternalImportUri(intent: Intent?): Uri? {
    if (intent == null) return null
    return when (intent.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
        }
        else -> null
    }
}

internal fun shouldProcessExternalImportIntent(
    intent: Intent?,
    isRestoredInstance: Boolean
): Boolean {
    if (isRestoredInstance || intent == null) return false
    if (intent.getBooleanExtra(EXTRA_EXTERNAL_IMPORT_CONSUMED, false)) return false
    return extractExternalImportUri(intent) != null
}

internal fun markExternalImportIntentConsumed(intent: Intent?) {
    if (intent == null) return
    intent.putExtra(EXTRA_EXTERNAL_IMPORT_CONSUMED, true)
    intent.action = Intent.ACTION_MAIN
    intent.data = null
    intent.removeExtra(Intent.EXTRA_STREAM)
}

internal fun resolveExternalImportExtension(displayName: String, mimeType: String?): String {
    val normalizedMime = mimeType.orEmpty().lowercase()
    val rawExt = displayName.substringAfterLast('.', "").trim().lowercase()
    return when {
        rawExt in SUPPORTED_EXTERNAL_IMPORT_EXTENSIONS -> rawExt
        normalizedMime.contains("zip") && !normalizedMime.contains("epub") -> "zip"
        normalizedMime.contains("epub") -> "epub"
        normalizedMime.contains("wordprocessingml") -> "docx"
        normalizedMime.contains("markdown") -> "md"
        normalizedMime.contains("text/plain") -> "txt"
        else -> rawExt
    }
}

internal fun resolveExternalImportTitle(
    displayName: String,
    fallback: String = "外部导入项目"
): String {
    return displayName.substringBeforeLast('.').trim().ifBlank { fallback }
}

internal fun resolveUriDisplayName(context: Context, uri: Uri): String {
    val queried = runCatchingCancellable {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()
    return queried?.trim()?.takeIf { it.isNotEmpty() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
}

internal suspend fun importNovelFileCreatingProject(
    repository: DramaRepository,
    file: File,
    defaultTitle: String,
    genre: DramaGenre,
    aspectRatio: String,
    narratorVoiceId: String,
    providerId: String
): Result<DramaProject> {
    return runCatchingCancellable {
        val safeTitle = defaultTitle.trim().ifBlank { file.nameWithoutExtension.ifBlank { "导入小说项目" } }
        val created = repository.createProject(
            title = safeTitle,
            genre = genre,
            logline = "从本地小说文件《$safeTitle》导入的长篇影视项目",
            visualStyle = "电影级真人写实质感，35mm自然光影，16:9长篇小说影视化构图",
            providerId = providerId
        )
        val resolvedRatio = VideoAspectRatio.fromRatio(aspectRatio).ratio
        val resolvedVoice = narratorVoiceId.trim().ifBlank { created.narratorVoiceId }
        if (resolvedRatio != created.aspectRatio || resolvedVoice != created.narratorVoiceId) {
            repository.updateProjectProductionSettings(
                projectId = created.id,
                aspectRatio = resolvedRatio,
                narratorVoiceId = resolvedVoice,
                storyBibleNotes = created.storyBibleNotes
            )
        }
        val importRes = repository.importNovelFile(created.id, file)
        if (importRes.isFailure) {
            runCatchingCancellable { repository.deleteProject(created.id) }
            throw importRes.exceptionOrNull() ?: IllegalStateException("小说解析失败")
        }
        val book = importRes.getOrThrow()
        val finalTitle = book.bookTitle.trim().ifBlank { safeTitle }
        if (finalTitle != created.title) {
            repository.updateProjectMetadata(created.id, finalTitle, genre, resolvedRatio).getOrElse { created }
        } else {
            created
        }
    }
}

internal suspend fun importExternalUri(
    context: Context,
    repository: DramaRepository,
    uri: Uri,
    activeProviderId: String
): Result<DramaProject> {
    val displayName = resolveUriDisplayName(context, uri)
    val mimeType = runCatchingCancellable { context.contentResolver.getType(uri) }.getOrNull()
    val ext = resolveExternalImportExtension(displayName, mimeType)
    val defaultTitle = resolveExternalImportTitle(displayName)
    var tempFile: File? = null
    return try {
        when (ext) {
            "zip" -> {
                val cached = File(context.cacheDir, "ext_import_${System.currentTimeMillis()}.zip")
                tempFile = cached
                val copied = withContext(Dispatchers.IO) {
                    val ok = context.contentResolver.openInputStream(uri)?.use { input ->
                        cached.outputStream().use { output -> input.copyTo(output) }
                        true
                    } ?: false
                    ok && cached.exists() && cached.length() > 0L
                }
                if (!copied) {
                    Result.failure(IllegalStateException("无法读取外部工程包 (.zip)"))
                } else {
                    repository.importPortableProjectZip(cached)
                }
            }
            "docx" -> {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }
                if (bytes == null || bytes.isEmpty()) {
                    Result.failure(IllegalStateException("无法读取外部 Word 文档 (.docx)"))
                } else {
                    repository.importNovelDocxAsProject(
                        inputStream = bytes.inputStream(),
                        defaultTitle = defaultTitle
                    )
                }
            }
            "md", "markdown" -> {
                val rawText = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.orEmpty()
                if (rawText.isBlank()) {
                    Result.failure(IllegalStateException("外部 Markdown 文件为空"))
                } else {
                    repository.importNovelMarkdownAsProject(
                        rawText = rawText,
                        defaultTitle = defaultTitle
                    )
                }
            }
            "txt", "epub" -> {
                val cached = File(context.cacheDir, "ext_novel_${System.currentTimeMillis()}.$ext")
                tempFile = cached
                val copied = withContext(Dispatchers.IO) {
                    val ok = context.contentResolver.openInputStream(uri)?.use { input ->
                        cached.outputStream().use { output -> input.copyTo(output) }
                        true
                    } ?: false
                    ok && cached.exists() && cached.length() > 0L
                }
                if (!copied) {
                    Result.failure(IllegalStateException("无法读取外部小说文件 (.$ext)"))
                } else {
                    importNovelFileCreatingProject(
                        repository = repository,
                        file = cached,
                        defaultTitle = defaultTitle,
                        genre = DramaGenre.NOVEL_GENERAL,
                        aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                        narratorVoiceId = "zh_male_narrator_warm",
                        providerId = activeProviderId
                    )
                }
            }
            else -> Result.failure(IllegalStateException("不支持的外部文件格式${if (ext.isNotBlank()) " (.$ext)" else ""}，仅支持 .txt / .epub / .docx / .md / .zip"))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    } finally {
        tempFile?.let { runCatchingCancellable { it.delete() } }
    }
}
