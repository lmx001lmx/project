package com.huangguo.drama.comic

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.huangguo.drama.runCatchingCancellable
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile
import okio.ByteString.Companion.encodeUtf8

/**
 * 漫画导出文件（长图/页漫 PNG、PDF、CBZ）的系统相册保存、公共下载目录落盘与安全分享工具：
 * - 纯 Kotlin 文件名清洗与长度限制（[buildComicExportFileName]）
 * - 漫画导出格式 MIME 映射（[resolveComicMimeType]）
 * - 导出文件安全性校验（[isSafeExportFile]）
 * - 写入系统相册 `Pictures/<albumSubDir>`（[saveImageToGallery]，Android 10+ MediaStore `IS_PENDING` 原子提交）
 * - 写入系统下载目录 `Download/<subDir>`（[saveDocumentToDownloads]，用于 PDF / CBZ）
 * - 基于 FileProvider `${packageName}.fileprovider` 构建单/多文件安全分享 Intent（[buildShareIntent]）
 */
object ComicShareHelper {

    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private const val DEFAULT_PROJECT_TITLE = "未命名漫画"
    private const val DEFAULT_EXTENSION = "png"
    private const val MAX_TITLE_CHARS = 40
    private const val MAX_SUFFIX_CHARS = 24
    private const val MAX_EXTENSION_CHARS = 12
    private const val MAX_FILENAME_UTF8_BYTES = 180

    private const val MIME_PNG = "image/png"
    private const val MIME_JPEG = "image/jpeg"
    private const val MIME_WEBP = "image/webp"
    private const val MIME_PDF = "application/pdf"
    private const val MIME_CBZ = "application/vnd.comicbook+zip"
    private const val MIME_ZIP = "application/zip"
    private const val MIME_HTML = "text/html"
    private const val MIME_OCTET_STREAM = "application/octet-stream"

    private val invalidFileNameChars = Regex("[\\\\/:*?\"<>|\\x00-\\x1F\\x7F]+")
    private val repeatedDots = Regex("\\.{2,}")
    private val repeatedUnderscores = Regex("_{2,}")
    private val whitespaceRuns = Regex("\\s+")

    /**
     * 构建安全的漫画导出文件名，清洗非法文件名字符（`/ \ : * ? " < > | ..` 与控制字符），
     * 并限制字符与 UTF-8 字节长度以防止文件系统报错。
     *
     * 示例：`我的小说_第01话_条漫01.png`
     */
    fun buildComicExportFileName(
        projectTitle: String,
        chapterNumber: Int,
        suffix: String,
        extension: String,
        chapterTagOverride: String? = null
    ): String {
        val safeTitle = sanitizeFileSegment(projectTitle, MAX_TITLE_CHARS)
            .ifEmpty { DEFAULT_PROJECT_TITLE }
        val safeChapter = chapterNumber.coerceAtLeast(0)
        val defaultTag = String.format(Locale.ROOT, "第%02d话", safeChapter)
        val chapterTag = chapterTagOverride
            ?.let { sanitizeFileSegment(it, MAX_TITLE_CHARS) }
            ?.ifEmpty { defaultTag }
            ?: defaultTag
        val safeSuffix = sanitizeFileSegment(suffix, MAX_SUFFIX_CHARS)
        val safeExt = sanitizeExtension(extension)

        // Budget from the end, keeping the page number and edition identifier in long titles.
        val ending = (if (safeSuffix.isNotEmpty()) "_$safeSuffix" else "") + ".$safeExt"
        val available = MAX_FILENAME_UTF8_BYTES - ending.toByteArray().size - 1
        val tag = truncateUtf8Safely(chapterTag, available - 4).trimEnd('_', '.', ' ')
        val title = truncateUtf8Safely(safeTitle, available - tag.toByteArray().size).trimEnd('_', '.', ' ')
        return "${title}_$tag$ending"
    }

    /** Different branches can share an edition label. Include a stable short ID before that label. */
    fun buildChapterExportTag(chapter: ComicChapter): String {
        val baseNum = (chapter.parentChapterNumber ?: chapter.chapterNumber).coerceAtLeast(0)
        val subTag = chapter.subEpisodeIndex?.let {
            String.format(Locale.ROOT, "第%02d话-分%02d", baseNum, it.coerceAtLeast(1))
        } ?: String.format(Locale.ROOT, "第%02d话", baseNum)
        if (chapter.isPrimaryEdition && chapter.editionLabel.isBlank()) return subTag
        val branchId = chapter.id.encodeUtf8().sha256().hex().take(8)
        val label = sanitizeFileSegment(chapter.editionLabel, 12)
        return listOf(subTag, branchId, label).filter { it.isNotEmpty() }.joinToString("_")
    }

    fun hasLegacyPublicStoragePermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * 解析漫画导出文件的 MIME 类型：
     * - `.png` -> `image/png`
     * - `.jpg` / `.jpeg` -> `image/jpeg`
     * - `.webp` -> `image/webp`
     * - `.pdf` -> `application/pdf`
     * - `.cbz` -> `application/vnd.comicbook+zip`
     * - `.zip` -> `application/zip`
     * - 其他兜底 -> `application/octet-stream`
     */
    fun resolveComicMimeType(fileNameOrPath: String): String {
        val trimmed = fileNameOrPath.trim()
        if (trimmed.isEmpty()) return MIME_OCTET_STREAM

        val lastSlash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        val fileName = if (lastSlash >= 0) trimmed.substring(lastSlash + 1) else trimmed
        val dotIndex = fileName.lastIndexOf('.')
        if (dotIndex < 0 || dotIndex == fileName.lastIndex) return MIME_OCTET_STREAM

        val ext = fileName.substring(dotIndex + 1).trim().lowercase(Locale.ROOT)
        return when (ext) {
            "png" -> MIME_PNG
            "jpg", "jpeg" -> MIME_JPEG
            "webp" -> MIME_WEBP
            "pdf" -> MIME_PDF
            "cbz" -> MIME_CBZ
            "zip" -> MIME_ZIP
            "html", "htm" -> MIME_HTML
            else -> MIME_OCTET_STREAM
        }
    }

    /**
     * 只允许当前章节清单中的成品、来源版本仍有效的合集，或明确选择并重新排字的单格图。
     */
    fun isSafeExportFile(file: File): Boolean = runCatching {
        val source = file.canonicalFile
        if (!source.isFile || !source.canRead() || source.length() <= 0 || file.name != source.name) return@runCatching false
        if (source.parentFile?.name == "omnibus") {
            val root = source.parentFile?.parentFile?.parentFile ?: return@runCatching false
            if (root.name != "agent_comics") return@runCatching false
            val count = ComicBookStore(checkNotNull(root.parentFile)).currentOmnibusPageCount(source) ?: return@runCatching false
            return@runCatching isValidDocument(source, count)
        }
        if (source.parentFile?.name == "exports_center") {
            val project = source.parentFile?.parentFile ?: return@runCatching false
            val root = project.parentFile ?: return@runCatching false
            if (root.name != "agent_comics") return@runCatching false
            val store = ComicBookStore(checkNotNull(root.parentFile))
            return@runCatching when (resolveComicMimeType(source.name)) {
                MIME_ZIP -> ComicPublishManifest.isValidExportZip(source, project.name) { projectId, chapterId ->
                    store.loadChapter(projectId, chapterId)
                }
                MIME_HTML -> isValidDocument(source, null) &&
                    ComicPublishManifest.isValidExportHtml(source, project.name) { projectId, chapterId ->
                        store.loadChapter(projectId, chapterId)
                    }
                else -> false
            }
        }
        val exports = generateSequence(source.parentFile) { it.parentFile }.firstOrNull { it.name == "exports" }
            ?: return@runCatching false
        val folder = exports.parentFile ?: return@runCatching false
        val project = folder.parentFile ?: return@runCatching false
        val root = project.parentFile ?: return@runCatching false
        if (root.name != "agent_comics") return@runCatching false
        val chapter = ComicBookStore(checkNotNull(root.parentFile)).loadChapter(project.name, folder.name)
            ?: return@runCatching false
        if (chapter.projectId != project.name || chapter.id != folder.name) return@runCatching false
        val singlePanel = source.parentFile == exports && chapter.panels.any {
            source.name == "share_${it.id}_${chapter.contentVersion}.png" && it.isUsable()
        }
        if (!singlePanel && chapter.exportPaths().none { File(it).canonicalFile == source }) return@runCatching false
        isValidComicFile(source, chapter.renderedImagePaths().size)
    }.getOrDefault(false)

    fun isValidComicFile(source: File, pageCount: Int? = null): Boolean = runCatching {
        if (!source.isFile || !source.canRead() || source.length() == 0L) return@runCatching false
        when (resolveComicMimeType(source.name)) {
            MIME_PNG, MIME_JPEG, MIME_WEBP -> ComicExporter.imageExtension(source) ==
                source.extension.lowercase().replace("jpeg", "jpg") && ComicExporter.isDecodableImage(source)
            MIME_PDF, MIME_CBZ, MIME_HTML -> isValidDocument(source, pageCount)
            else -> false
        }
    }.getOrDefault(false)

    private fun isValidDocument(source: File, pageCount: Int?): Boolean =
        when (resolveComicMimeType(source.name)) {
            MIME_PDF -> java.io.RandomAccessFile(source, "r").use { input ->
                val start = ByteArray(5)
                val end = ByteArray(16)
                if (input.length() < end.size.toLong()) return@use false
                input.readFully(start)
                input.seek(input.length() - end.size)
                input.readFully(end)
                String(start, Charsets.US_ASCII) == "%PDF-" && String(end, Charsets.US_ASCII).trimEnd().endsWith("%%EOF")
            }
            MIME_CBZ -> ZipFile(source).use { zip ->
                if (pageCount == null) return@use zip.entries().asSequence().any {
                    !it.isDirectory && it.size > 0L && resolveComicMimeType(it.name) in setOf(MIME_PNG, MIME_JPEG, MIME_WEBP)
                }
                val count = pageCount
                val pageDigits = maxOf(3, count.toString().length)
                count > 0 && zip.size() == count + 1 && zip.getEntry("ComicInfo.xml") != null && (1..count).all { page ->
                    listOf("png", "jpg", "webp").any { ext ->
                        (zip.getEntry(String.format(Locale.ROOT, "%0${pageDigits}d.%s", page, ext))?.size ?: 0L) > 0
                    }
                }
            }
            MIME_HTML -> java.io.RandomAccessFile(source, "r").use { input ->
                val start = ByteArray(32)
                val end = ByteArray(32)
                if (input.length() < 24L) return@use false
                val startLen = minOf(start.size.toLong(), input.length()).toInt()
                input.readFully(start, 0, startLen)
                val endLen = minOf(end.size.toLong(), input.length()).toInt()
                input.seek(input.length() - endLen)
                input.readFully(end, 0, endLen)
                val head = String(start, 0, startLen, Charsets.UTF_8).trimStart()
                val tail = String(end, 0, endLen, Charsets.UTF_8).trimEnd()
                head.startsWith("<!DOCTYPE html>", ignoreCase = true) &&
                    tail.endsWith("</html>", ignoreCase = true)
            }
            else -> false
        }

    private fun requireCurrentExport(context: Context, file: File): File {
        val root = File(context.filesDir, "agent_comics").canonicalFile.toPath()
        val source = file.canonicalFile
        require(source.toPath().startsWith(root) && isSafeExportFile(source)) { "请重新导出当前版本的漫画" }
        return root.relativize(source.toPath()).subpath(0, 2).toFile()
    }

    private fun allowedShareRoots(context: Context): List<java.nio.file.Path> = listOf(
        File(context.filesDir, "agent_comics"),
        File(context.filesDir, "exports"),
        File(context.filesDir, "backups"),
        File(context.filesDir, "diagnostics"),
        context.cacheDir,
        context.filesDir
    ).map { it.canonicalFile.toPath() }

    private fun validateShareFile(context: Context, file: File): String {
        val source = file.canonicalFile
        require(source.isFile && source.canRead() && source.length() > 0L) { "待分享文件不存在或不可读: ${file.name}" }
        require(file.name == source.name) { "不允许分享符号链接或路径穿越文件: ${file.name}" }
        val agentComicsRoot = File(context.filesDir, "agent_comics").canonicalFile.toPath()
        if (source.toPath().startsWith(agentComicsRoot)) {
            val chapterRel = requireCurrentExport(context, source)
            return "chapter:${chapterRel.path}"
        }
        val allowedRoots = allowedShareRoots(context)
        require(allowedRoots.any { source.toPath().startsWith(it) }) {
            "不允许分享应用存储目录外的文件: ${file.name}"
        }
        return "app_storage"
    }

    /**
     * 将漫画图片（长图/页漫 PNG、JPG、WebP）保存到系统相册 `Pictures/<albumSubDir>`。
     * - Android 10+（API 29+）：使用 `MediaStore.Images.Media` 配合 `IS_PENDING` 原子写入，失败自动删除残留记录。
     * - Android 9 及以下：写入公共 Pictures 目录并触发媒体库扫描。
     */
    fun saveImageToGallery(
        context: Context,
        imageFile: File,
        albumSubDir: String = "HuangguoComic",
        displayName: String = imageFile.name,
        checkActive: () -> Unit = {}
    ): Result<String> = runCatchingCancellable {
        checkActive()
        requireCurrentExport(context, imageFile)
        val initialLength = imageFile.length()
        val initialLastModified = imageFile.lastModified()
        require(resolveComicMimeType(imageFile.name).startsWith("image/"))
        val safeDisplayName = sanitizeDeliveryFileName(displayName, imageFile.name)
        val cleanSubDir = validateRelativeSubDir(albumSubDir, "相册子目录")
        val mimeType = resolveImageMimeType(safeDisplayName, imageFile.name)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relativePath = if (cleanSubDir.isNotEmpty()) {
                "${Environment.DIRECTORY_PICTURES}/$cleanSubDir"
            } else {
                Environment.DIRECTORY_PICTURES
            }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, safeDisplayName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("无法在系统相册创建图片条目: $safeDisplayName")
            try {
                val written = resolver.openOutputStream(itemUri)?.use { rawOut ->
                    BufferedInputStream(FileInputStream(imageFile), STREAM_BUFFER_SIZE).use { input ->
                        BufferedOutputStream(rawOut, STREAM_BUFFER_SIZE).use { output ->
                            copyStream(input, output, checkActive)
                        }
                    }
                } ?: error("无法打开系统相册输出流: $itemUri")
                check(
                    imageFile.isFile &&
                        imageFile.length() == initialLength &&
                        imageFile.lastModified() == initialLastModified
                ) { "漫画成品在保存过程中已变更，请重试" }
                check(written == initialLength && written > 0L) { "写入系统相册不完整" }

                val completedValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                checkActive()
                check(resolver.update(itemUri, completedValues, null, null) == 1) { "系统相册发布失败" }
                itemUri.toString()
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        } else {
            val baseDir = resolveLegacyPublicDir(
                context = context,
                directoryType = Environment.DIRECTORY_PICTURES,
                fallbackDirName = "Pictures"
            )
            val destFile = writeFileAtomicallyToSubDir(
                sourceFile = imageFile,
                baseDir = baseDir,
                cleanSubDir = cleanSubDir,
                safeDisplayName = safeDisplayName,
                tempPrefix = ".tmp_img_",
                checkActive = checkActive
            )
            runCatching {
                MediaScannerConnection.scanFile(
                    context.applicationContext,
                    arrayOf(destFile.absolutePath),
                    arrayOf(mimeType),
                    null
                )
            }
            destFile.absolutePath
        }
    }

    /**
     * 将漫画文档（PDF / CBZ / 发布 ZIP）保存到系统下载目录 `Download/<subDir>`。
     * - Android 10+（API 29+）：使用 `MediaStore.Downloads` 配合 `IS_PENDING` 原子写入，失败自动删除残留记录。
     * - Android 9 及以下：写入公共 Downloads 目录。
     */
    fun saveDocumentToDownloads(
        context: Context,
        docFile: File,
        subDir: String = "HuangguoComic",
        displayName: String = docFile.name,
        checkActive: () -> Unit = {}
    ): Result<String> = runCatchingCancellable {
        checkActive()
        requireCurrentExport(context, docFile)
        val initialLength = docFile.length()
        val initialLastModified = docFile.lastModified()
        require(resolveComicMimeType(docFile.name) in setOf(MIME_PDF, MIME_CBZ, MIME_ZIP, MIME_HTML))
        val safeDisplayName = sanitizeDeliveryFileName(displayName, docFile.name)
        val cleanSubDir = validateRelativeSubDir(subDir, "下载子目录")
        val mimeType = resolveComicMimeType(safeDisplayName).let { candidate ->
            if (candidate == MIME_OCTET_STREAM) resolveComicMimeType(docFile.name) else candidate
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relativePath = if (cleanSubDir.isNotEmpty()) {
                "${Environment.DIRECTORY_DOWNLOADS}/$cleanSubDir"
            } else {
                Environment.DIRECTORY_DOWNLOADS
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeDisplayName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法在系统下载目录创建文档条目: $safeDisplayName")
            try {
                val written = resolver.openOutputStream(itemUri)?.use { rawOut ->
                    BufferedInputStream(FileInputStream(docFile), STREAM_BUFFER_SIZE).use { input ->
                        BufferedOutputStream(rawOut, STREAM_BUFFER_SIZE).use { output ->
                            copyStream(input, output, checkActive)
                        }
                    }
                } ?: error("无法打开系统下载目录输出流: $itemUri")
                check(
                    docFile.isFile &&
                        docFile.length() == initialLength &&
                        docFile.lastModified() == initialLastModified
                ) { "漫画成品在保存过程中已变更，请重试" }
                check(written == initialLength && written > 0L) { "写入系统下载目录不完整" }

                val completedValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                checkActive()
                check(resolver.update(itemUri, completedValues, null, null) == 1) { "系统下载发布失败" }
                itemUri.toString()
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        } else {
            val baseDir = resolveLegacyPublicDir(
                context = context,
                directoryType = Environment.DIRECTORY_DOWNLOADS,
                fallbackDirName = "Downloads"
            )
            val destFile = writeFileAtomicallyToSubDir(
                sourceFile = docFile,
                baseDir = baseDir,
                cleanSubDir = cleanSubDir,
                safeDisplayName = safeDisplayName,
                tempPrefix = ".tmp_doc_",
                checkActive = checkActive
            )
            destFile.absolutePath
        }
    }

    private fun stageFilesForProvider(
        context: Context,
        files: List<File>
    ): List<Pair<File, android.net.Uri>> {
        require(files.isNotEmpty()) { "待分享文件列表不能为空" }
        require(files.map { validateShareFile(context, it) }.distinct().size == 1) { "不能跨章节分享" }
        require(files.distinctBy { it.name }.size == files.size) { "分享文件名重复" }

        val shareRoot = File(context.cacheDir, "comic_share")
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        val root = shareRoot.canonicalFile
        check(root.parentFile == context.cacheDir.canonicalFile && root.name == "comic_share") { "漫画分享目录无效" }
        root.listFiles()?.forEach { dir ->
            if (dir.lastModified() !in 1L until cutoff || runCatching { UUID.fromString(dir.name).toString() }.getOrNull() != dir.name) return@forEach
            runCatching {
                if (dir.canonicalFile != dir || !dir.isDirectory) return@runCatching
                dir.listFiles()?.filter { it.canonicalFile == it && it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
                dir.delete()
            }
        }
        val shareDir = File(shareRoot, UUID.randomUUID().toString())
        check(shareDir.mkdirs()) { "无法创建漫画分享目录" }

        val authority = "${context.packageName}.fileprovider"
        return try {
            files.map { file ->
                val source = file.canonicalFile
                val copy = File(shareDir, source.name)
                ComicExporter.writeFileAtomically(copy) { output ->
                    val written = source.inputStream().use { it.copyTo(output) }
                    check(written == source.length() && written > 0L) { "漫画分享文件复制不完整" }
                }
                validateShareFile(context, file)
                file to FileProvider.getUriForFile(context, authority, copy)
            }
        } catch (error: Throwable) {
            shareDir.deleteRecursively()
            throw error
        }
    }

    /**
     * 通过 `FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)`
     * 构建单文件 `ACTION_SEND` 或多文件 `ACTION_SEND_MULTIPLE` 系统分享 Chooser Intent，
     * 并附带 `FLAG_GRANT_READ_URI_PERMISSION` 与 `ClipData` 临时读授权。
     */
    fun buildShareIntent(
        context: Context,
        files: List<File>,
        chooserTitle: String = "分享漫画作品"
    ): Result<Intent> = runCatchingCancellable {
        val staged = stageFilesForProvider(context, files)
        val uris = staged.map { it.second }

        val shareIntent = if (uris.size == 1) {
            val singleFile = staged.first().first
            val singleUri = uris.first()
            Intent(Intent.ACTION_SEND).apply {
                type = resolveComicMimeType(singleFile.name)
                putExtra(Intent.EXTRA_STREAM, singleUri)
                putExtra(Intent.EXTRA_SUBJECT, singleFile.name)
                clipData = ClipData.newRawUri(singleFile.name, singleUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            val mimeTypes = staged.map { resolveComicMimeType(it.first.name) }.distinct()
            val sharedMime = when {
                mimeTypes.size == 1 -> mimeTypes.first()
                mimeTypes.all { it.startsWith("image/") } -> "image/*"
                else -> "*/*"
            }
            val clip = ClipData.newRawUri(staged.first().first.name, uris.first()).apply {
                for (i in 1 until uris.size) {
                    addItem(ClipData.Item(uris[i]))
                }
            }
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = sharedMime
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                putExtra(Intent.EXTRA_SUBJECT, chooserTitle)
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        Intent.createChooser(shareIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = shareIntent.clipData
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * 通过 `cacheDir/comic_share/` 中转并通过 `FileProvider` 构建 `ACTION_VIEW` Chooser Intent，
     * 避免直接把原始路径传给 `FileProvider.getUriForFile`。
     */
    fun buildViewIntent(
        context: Context,
        file: File,
        chooserTitle: String = "打开漫画成品"
    ): Result<Intent> = runCatchingCancellable {
        val (sourceFile, uri) = stageFilesForProvider(context, listOf(file)).single()
        val mimeType = resolveComicMimeType(sourceFile.name)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(sourceFile.name, uri)
        }
        Intent.createChooser(viewIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = viewIntent.clipData
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun sanitizeFileSegment(raw: String, maxChars: Int): String {
        val replaced = raw.trim()
            .replace(repeatedDots, "_")
            .replace(invalidFileNameChars, "_")
            .replace(whitespaceRuns, "_")
            .replace(repeatedUnderscores, "_")
            .trim { it <= ' ' || it == '.' || it == '_' }
        if (replaced.isEmpty()) return ""
        return truncateCharsSafely(replaced, maxChars)
            .trimEnd { it <= ' ' || it == '.' || it == '_' }
    }

    private fun sanitizeExtension(rawExtension: String): String {
        val cleaned = rawExtension.trim()
            .trimStart('.')
            .replace(invalidFileNameChars, "")
            .replace(".", "")
            .replace(whitespaceRuns, "")
            .lowercase(Locale.ROOT)
        return truncateCharsSafely(cleaned, MAX_EXTENSION_CHARS)
            .ifEmpty { DEFAULT_EXTENSION }
    }

    private fun truncateCharsSafely(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        return text.substring(0, end.coerceAtLeast(0))
    }

    private fun truncateUtf8Safely(text: String, maxBytes: Int): String {
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        val builder = StringBuilder()
        var currentBytes = 0
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val chunk = text.substring(i, i + charCount)
            val chunkBytes = chunk.toByteArray(Charsets.UTF_8).size
            if (currentBytes + chunkBytes > maxBytes) {
                break
            }
            builder.append(chunk)
            currentBytes += chunkBytes
            i += charCount
        }
        return builder.toString()
    }

    private fun sanitizeDeliveryFileName(displayName: String, fallbackName: String): String {
        val candidate = displayName.trim().ifEmpty { fallbackName.trim() }
            .replace(repeatedDots, "_")
            .replace(invalidFileNameChars, "_")
            .trim { it <= ' ' || it == '.' }
        require(candidate.isNotEmpty() && candidate != "." && candidate != "..") {
            "无效的导出文件名: $displayName"
        }
        if (candidate.toByteArray(Charsets.UTF_8).size <= MAX_FILENAME_UTF8_BYTES) return candidate
        val dotIndex = candidate.lastIndexOf('.')
        val ext = if (dotIndex in 1 until candidate.lastIndex) candidate.substring(dotIndex) else ""
        val stem = if (ext.isNotEmpty()) candidate.substring(0, dotIndex) else candidate
        val extBytes = ext.toByteArray(Charsets.UTF_8).size
        val stemBudget = (MAX_FILENAME_UTF8_BYTES - extBytes).coerceAtLeast(1)
        val truncatedStem = truncateUtf8Safely(stem, stemBudget).trimEnd { it <= ' ' || it == '.' }
            .ifEmpty { "comic" }
        return truncatedStem + ext
    }

    private fun validateRelativeSubDir(subDir: String, label: String): String {
        val cleanSubDir = subDir.trim().trim('/')
        require(cleanSubDir.isEmpty() || cleanSubDir.split('/').all { segment ->
            segment.isNotBlank() &&
                segment == segment.trim() &&
                segment != "." &&
                segment != ".." &&
                !repeatedDots.containsMatchIn(segment) &&
                !invalidFileNameChars.containsMatchIn(segment)
        }) { "$label 必须是有效的相对路径: $subDir" }
        return cleanSubDir
    }

    private fun resolveImageMimeType(displayName: String, sourceFileName: String): String {
        val fromDisplay = resolveComicMimeType(displayName)
        if (fromDisplay.startsWith("image/")) return fromDisplay
        val fromSource = resolveComicMimeType(sourceFileName)
        if (fromSource.startsWith("image/")) return fromSource
        return MIME_PNG
    }

    @Suppress("DEPRECATION")
    private fun resolveLegacyPublicDir(
        context: Context,
        directoryType: String,
        fallbackDirName: String
    ): File {
        if (!hasLegacyPublicStoragePermission(context)) {
            throw SecurityException("缺少存储写入权限 (WRITE_EXTERNAL_STORAGE)，请授予存储权限后重试保存至 $fallbackDirName")
        }
        val publicDir = runCatching {
            Environment.getExternalStoragePublicDirectory(directoryType)
        }.getOrNull()
        if (publicDir != null && (publicDir.exists() || publicDir.mkdirs()) && publicDir.isDirectory && publicDir.canWrite()) {
            return publicDir
        }
        error("公共目录 $fallbackDirName 不可写，未保存文件")
    }

    private fun writeFileAtomicallyToSubDir(
        sourceFile: File,
        baseDir: File,
        cleanSubDir: String,
        safeDisplayName: String,
        tempPrefix: String,
        checkActive: () -> Unit = {}
    ): File {
        checkActive()
        val targetDir = if (cleanSubDir.isNotEmpty()) File(baseDir, cleanSubDir) else baseDir
        require(targetDir.canonicalFile.toPath().startsWith(baseDir.canonicalFile.toPath())) {
            "目标子目录超出允许目录范围: $cleanSubDir"
        }
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        check(targetDir.exists() && targetDir.isDirectory) {
            "目标目录不可用: ${targetDir.absolutePath}"
        }
        val destFile = File(targetDir, safeDisplayName)
        require(destFile.canonicalFile.parentFile == targetDir.canonicalFile && !destFile.isDirectory) {
            "无效的目标文件路径: ${destFile.absolutePath}"
        }
        val tmpFile = File.createTempFile(tempPrefix, ".tmp", targetDir)
        try {
            BufferedInputStream(FileInputStream(sourceFile), STREAM_BUFFER_SIZE).use { input ->
                BufferedOutputStream(FileOutputStream(tmpFile), STREAM_BUFFER_SIZE).use { output ->
                    val written = copyStream(input, output, checkActive)
                    check(written > 0L) { "写入目标文件失败，字节数为 0" }
                }
            }
            checkActive()
            check(isSafeExportFile(sourceFile) && tmpFile.length() == sourceFile.length()) { "漫画成品已变更" }
            return publishLegacyFile(tmpFile, destFile, checkActive)
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun truncateUtf8FromStartSafely(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val totalBytes = text.toByteArray(Charsets.UTF_8).size
        if (totalBytes <= maxBytes) return text
        var remainingBytes = totalBytes
        var i = 0
        while (i < text.length && remainingBytes > maxBytes) {
            val codePoint = text.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            remainingBytes -= text.substring(i, i + charCount).toByteArray(Charsets.UTF_8).size
            i += charCount
        }
        return text.substring(i)
    }

    // The destination is public and may already belong to the user. Never request replacement.
    @Synchronized
    private fun publishLegacyFile(tmp: File, requested: File, checkActive: () -> Unit): File {
        val extension = requested.name.removePrefix(requested.nameWithoutExtension)
        val maxAttempts = 10_000
        var index = 1
        while (index <= maxAttempts) {
            val dest = if (index == 1) requested else {
                val ending = " ($index)$extension"
                // Make room at the start of the title so the edition and page remain intact.
                val budget = (MAX_FILENAME_UTF8_BYTES - ending.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
                val stem = truncateUtf8FromStartSafely(requested.nameWithoutExtension, budget)
                File(requested.parentFile, stem + ending)
            }
            checkActive()
            try {
                Files.move(tmp.toPath(), dest.toPath())
                return dest
            } catch (_: FileAlreadyExistsException) {
                index++
            }
        }
        throw java.io.IOException("公共目录同名文件过多，无法保存: ${requested.name}")
    }

    private fun copyStream(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        checkActive: () -> Unit = {}
    ): Long {
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var totalBytes = 0L
        while (true) {
            checkActive()
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            totalBytes += read
        }
        output.flush()
        return totalBytes
    }
}
