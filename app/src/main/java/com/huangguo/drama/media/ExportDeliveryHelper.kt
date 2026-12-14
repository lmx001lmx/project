package com.huangguo.drama.media

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 导出文件交付与零压缩打包工具：
 * - MIME 类型推断（[inferMimeType]）
 * - 系统分享（[shareFile]，基于 FileProvider `${packageName}.fileprovider`）
 * - 写入公共下载目录（[saveFileToPublicDownloads]，Android Q+ MediaStore.Downloads 与低版本外部下载目录兜底）
 * - SAF `CreateDocument` 目标 Uri 流式写入（[copyFileToUri]）
 * - 零压缩 `ZipEntry.STORED` 流式打包（[streamPackFilesToStoredZip]，避免对已压缩 MP4 重复压缩消耗 CPU）
 */
object ExportDeliveryHelper {

    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private val invalidNameChars = Regex("[\\\\/:*?\"<>|\\x00-\\x1F\\x7F]+")

    fun inferMimeType(file: File): String {
        val ext = file.extension.trim().lowercase(Locale.ROOT)
        return when (ext) {
            "mp4" -> "video/mp4"
            "zip" -> "application/zip"
            "pdf" -> "application/pdf"
            "html" -> "text/html"
            "json" -> "application/json"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "avif" -> "image/avif"
            "srt", "vtt", "ass", "md", "csv", "fcpxml" -> "text/plain"
            "hgcfg" -> "application/octet-stream"
            "wav", "mp3" -> "audio/*"
            else -> "application/octet-stream"
        }
    }

    fun shareFile(
        context: Context,
        file: File,
        chooserTitle: String = "分享导出文件"
    ): Result<Unit> = runCatching {
        require(file.exists() && file.isFile && file.canRead() && file.length() > 0L) {
            "待分享文件不存在或为空: ${file.absolutePath}"
        }
        val authority = "${context.packageName}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, file)
        val mimeType = inferMimeType(file)

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newRawUri(file.name, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooserIntent = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooserIntent)
    }

    fun saveFileToPublicDownloads(
        context: Context,
        sourceFile: File,
        displayName: String = sourceFile.name,
        subDir: String = "HuangguoDrama"
    ): Result<String> = runCatching {
        require(sourceFile.exists() && sourceFile.isFile && sourceFile.canRead() && sourceFile.length() > 0L) {
            "源文件不存在或为空: ${sourceFile.absolutePath}"
        }
        val safeDisplayName = displayName.trim().ifEmpty { sourceFile.name }.replace(invalidNameChars, "_")
        require(safeDisplayName != "." && safeDisplayName != "..") { "无效的下载文件名" }
        val cleanSubDir = subDir.trim()
        require(cleanSubDir.isEmpty() || cleanSubDir.split('/').all { segment ->
            segment.isNotBlank() && segment == segment.trim() && segment != "." && segment != ".." &&
                !invalidNameChars.containsMatchIn(segment)
        }) { "下载子目录必须是有效的相对路径" }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relativePath = if (cleanSubDir.isNotEmpty()) {
                "${Environment.DIRECTORY_DOWNLOADS}/$cleanSubDir"
            } else {
                Environment.DIRECTORY_DOWNLOADS
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeDisplayName)
                put(MediaStore.Downloads.MIME_TYPE, inferMimeType(sourceFile))
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法在系统下载目录创建目标条目: $safeDisplayName")
            try {
                val written = resolver.openOutputStream(itemUri)?.use { rawOut ->
                    BufferedInputStream(FileInputStream(sourceFile), STREAM_BUFFER_SIZE).use { input ->
                        BufferedOutputStream(rawOut, STREAM_BUFFER_SIZE).use { output ->
                            copyStream(input, output)
                        }
                    }
                } ?: error("无法打开下载目录输出流: $itemUri")
                check(written > 0L && written == sourceFile.length()) { "写入下载目录不完整" }

                val completedValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                check(resolver.update(itemUri, completedValues, null, null) == 1) { "系统未发布下载文件" }
                itemUri.toString()
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        } else {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "Downloads")
            val targetDir = if (cleanSubDir.isNotEmpty()) File(baseDir, cleanSubDir) else baseDir
            require(targetDir.canonicalFile.toPath().startsWith(baseDir.canonicalFile.toPath())) {
                "下载子目录超出下载目录范围"
            }
            if (!targetDir.exists()) {
                targetDir.mkdirs()
            }
            check(targetDir.exists() && targetDir.isDirectory) {
                "下载目录不可用: ${targetDir.absolutePath}"
            }
            val destFile = File(targetDir, safeDisplayName)
            require(destFile.canonicalFile.parentFile == targetDir.canonicalFile && !destFile.isDirectory) {
                "无效的下载目标文件"
            }
            val tmpFile = File.createTempFile(".tmp_dl_", ".tmp", targetDir)
            try {
                BufferedInputStream(FileInputStream(sourceFile), STREAM_BUFFER_SIZE).use { input ->
                    BufferedOutputStream(FileOutputStream(tmpFile), STREAM_BUFFER_SIZE).use { output ->
                        val written = copyStream(input, output)
                        check(written > 0L) { "写入外部下载目录失败，字节数为 0" }
                    }
                }
                if (destFile.exists()) {
                    destFile.delete()
                }
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    runCatching { tmpFile.delete() }
                }
                destFile.absolutePath
            } finally {
                if (tmpFile.exists()) {
                    runCatching { tmpFile.delete() }
                }
            }
        }
    }

    fun copyFileToUri(
        context: Context,
        sourceFile: File,
        targetUri: Uri
    ): Result<Long> = runCatching {
        require(sourceFile.exists() && sourceFile.isFile && sourceFile.canRead() && sourceFile.length() > 0L) {
            "源文件不存在或为空: ${sourceFile.absolutePath}"
        }
        val resolver = context.contentResolver
        val outStream = resolver.openOutputStream(targetUri, "wt")
            ?: resolver.openOutputStream(targetUri, "w")
            ?: resolver.openOutputStream(targetUri)
            ?: error("无法打开目标 Uri 输出流: $targetUri")

        outStream.use { rawOut ->
            BufferedInputStream(FileInputStream(sourceFile), STREAM_BUFFER_SIZE).use { input ->
                BufferedOutputStream(rawOut, STREAM_BUFFER_SIZE).use { output ->
                    copyStream(input, output)
                }
            }
        }
    }

    fun streamPackFilesToStoredZip(
        files: List<File>,
        outputZip: File
    ): Result<File> = runCatching {
        val validFiles = files.filter { file ->
            file.exists() && file.isFile && file.canRead() && file.length() > 0L
        }
        require(validFiles.isNotEmpty()) { "没有可打包的有效文件" }

        val parentDir = outputZip.parentFile ?: File(".")
        if (!parentDir.exists()) {
            parentDir.mkdirs()
        }
        val tmpZip = File(parentDir, ".tmp_zip_${System.nanoTime()}_${outputZip.name}")
        val usedEntryNames = HashSet<String>()
        val buffer = ByteArray(STREAM_BUFFER_SIZE)

        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZip), STREAM_BUFFER_SIZE)).use { zos ->
                for (file in validFiles) {
                    val entryName = allocateUniqueZipEntryName(file.name, usedEntryNames)
                    val (byteCount, crcValue) = computeFileSizeAndCrc32(file, buffer)
                    val entry = ZipEntry(entryName).apply {
                        method = ZipEntry.STORED
                        size = byteCount
                        compressedSize = byteCount
                        crc = crcValue
                        val modified = file.lastModified()
                        if (modified > 0L) {
                            time = modified
                        }
                    }
                    zos.putNextEntry(entry)
                    BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zos.write(buffer, 0, read)
                        }
                    }
                    zos.closeEntry()
                }
                zos.finish()
            }

            check(tmpZip.exists() && tmpZip.length() > 0L) { "ZIP 打包输出为空" }
            if (outputZip.exists()) {
                outputZip.delete()
            }
            if (!tmpZip.renameTo(outputZip)) {
                tmpZip.copyTo(outputZip, overwrite = true)
                runCatching { tmpZip.delete() }
            }
            check(outputZip.exists() && outputZip.length() > 0L) {
                "ZIP 输出文件不可用: ${outputZip.absolutePath}"
            }
            outputZip
        } finally {
            if (tmpZip.exists()) {
                runCatching { tmpZip.delete() }
            }
        }
    }

    private fun computeFileSizeAndCrc32(file: File, buffer: ByteArray): Pair<Long, Long> {
        val crc32 = CRC32()
        var totalBytes = 0L
        BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                crc32.update(buffer, 0, read)
                totalBytes += read
            }
        }
        return totalBytes to crc32.value
    }

    private fun allocateUniqueZipEntryName(rawName: String, usedNames: MutableSet<String>): String {
        val baseName = rawName.trim().ifEmpty { "file" }
        if (usedNames.add(baseName.lowercase(Locale.ROOT))) {
            return baseName
        }
        val dotIdx = baseName.lastIndexOf('.')
        val stem = if (dotIdx > 0) baseName.substring(0, dotIdx) else baseName
        val ext = if (dotIdx > 0) baseName.substring(dotIdx) else ""
        var suffix = 2
        while (true) {
            val candidate = "${stem}_${suffix}$ext"
            if (usedNames.add(candidate.lowercase(Locale.ROOT))) {
                return candidate
            }
            suffix++
        }
    }

    private fun copyStream(input: BufferedInputStream, output: BufferedOutputStream): Long {
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var totalBytes = 0L
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            totalBytes += read
        }
        output.flush()
        return totalBytes
    }
}
