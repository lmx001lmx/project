@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package com.huangguo.drama.data
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.media.moveFileAtomically
import com.huangguo.drama.comic.COMIC_BIBLE_MEDIA_PREFIX
import com.huangguo.drama.comic.COMIC_MEDIA_PREFIX
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicProductionSettings
import com.huangguo.drama.comic.packComicBible
import com.huangguo.drama.comic.packComicChapters
import com.huangguo.drama.comic.restoreComicBible
import com.huangguo.drama.comic.restoreComicChapters

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private fun ProjectBackupManager.readZipEntryUtf8Bounded(
    zis: ZipInputStream,
    entry: ZipEntry,
    entryName: String,
    maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES
): String = readZipEntryUtf8BoundedWithSha256(zis, entry, entryName, maxBytes).first

@PublishedApi internal class BoundedInputStream(
    input: InputStream,
    private val maxBytes: Long,
    private val entryName: String
) : FilterInputStream(input) {
    var totalBytesRead: Long = 0L
        private set
    var sawNonWhitespace: Boolean = false
        private set

    private fun checkLimit(added: Int) {
        if (added <= 0) return
        totalBytesRead += added
        if (totalBytesRead > maxBytes) {
            throw IOException("ZIP 条目大小超过安全上限 (${maxBytes} bytes): $entryName")
        }
    }

    private fun inspectByte(b: Int) {
        if (!sawNonWhitespace && b != ' '.code && b != '\t'.code && b != '\r'.code && b != '\n'.code) {
            sawNonWhitespace = true
        }
    }

    override fun read(): Int {
        val b = `in`.read()
        if (b >= 0) {
            checkLimit(1)
            inspectByte(b)
        }
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val read = `in`.read(b, off, len)
        if (read > 0) {
            checkLimit(read)
            if (!sawNonWhitespace) {
                for (i in off until off + read) {
                    val v = b[i].toInt() and 0xFF
                    if (v != ' '.code && v != '\t'.code && v != '\r'.code && v != '\n'.code) {
                        sawNonWhitespace = true
                        break
                    }
                }
            }
        }
        return read
    }

    override fun close() {
        // Do not close the underlying stream (e.g. ZipInputStream) when closing wrappers.
    }
}

internal inline fun <reified E : Throwable> ProjectBackupManager.findCause(t: Throwable): E? {
    var current: Throwable? = t
    while (current != null) {
        if (current is E) return current
        current = current.cause
    }
    return null
}

@OptIn(ExperimentalSerializationApi::class)
internal inline fun <reified T> ProjectBackupManager.writeZipJsonEntryWithSha256(
    zos: ZipOutputStream,
    entryName: String,
    value: T
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    zos.putNextEntry(ZipEntry(entryName))
    val dos = DigestOutputStream(zos, digest)
    val bos = BufferedOutputStream(dos)
    backupJson.encodeToStream(value, bos)
    bos.flush()
    dos.flush()
    zos.closeEntry()
    return digest.digest().toHexLower()
}

internal fun ProjectBackupManager.writeZipUtf8TextEntryWithSha256(
    zos: ZipOutputStream,
    entryName: String,
    textContent: String
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    zos.putNextEntry(ZipEntry(entryName))
    val dos = DigestOutputStream(zos, digest)
    val writer = BufferedWriter(OutputStreamWriter(dos, Charsets.UTF_8))
    writer.write(textContent)
    writer.flush()
    dos.flush()
    zos.closeEntry()
    return digest.digest().toHexLower()
}

@OptIn(ExperimentalSerializationApi::class)
internal inline fun <reified T> ProjectBackupManager.decodeZipJsonEntryBoundedWithSha256(
    zis: InputStream,
    entry: ZipEntry,
    entryName: String,
    maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES,
    emptyErrorMessage: String?,
    corruptErrorPrefix: String
): Pair<T?, String> {
    if (entry.size > maxBytes) {
        throw IOException("ZIP 条目大小超过安全上限 (${maxBytes} bytes): $entryName")
    }
    val digest = MessageDigest.getInstance("SHA-256")
    val bounded = BoundedInputStream(zis, maxBytes, entryName)
    val dis = DigestInputStream(bounded, digest)
    val bis = BufferedInputStream(dis)
    val decoded: T? = try {
        backupJson.decodeFromStream<T>(bis)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        findCause<IOException>(t)?.let { throw it }
        if (!bounded.sawNonWhitespace) {
            if (emptyErrorMessage != null) {
                throw IllegalArgumentException(emptyErrorMessage)
            }
            null
        } else {
            throw IllegalArgumentException("$corruptErrorPrefix: ${t.message}", t)
        }
    }
    val drainBuf = ByteArray(8192)
    while (dis.read(drainBuf) >= 0) {
        // Drain remaining bytes so SHA-256 and maxBytes cover the full ZIP entry
    }
    return decoded to digest.digest().toHexLower()
}

internal fun ProjectBackupManager.readZipEntryUtf8BoundedWithSha256(
    zis: InputStream,
    entry: ZipEntry,
    entryName: String,
    maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES
): Pair<String, String> {
    if (entry.size > maxBytes) {
        throw IOException("ZIP 条目大小超过安全上限 (${maxBytes} bytes): $entryName")
    }
    val digest = MessageDigest.getInstance("SHA-256")
    val bounded = BoundedInputStream(zis, maxBytes, entryName)
    val dis = DigestInputStream(bounded, digest)
    val reader = InputStreamReader(BufferedInputStream(dis), Charsets.UTF_8)
    val sb = StringBuilder()
    val charBuf = CharArray(8192)
    while (true) {
        val read = reader.read(charBuf)
        if (read < 0) break
        sb.append(charBuf, 0, read)
    }
    val drainBuf = ByteArray(1024)
    while (dis.read(drainBuf) >= 0) {
        // Ensure full digest coverage
    }
    return sb.toString() to digest.digest().toHexLower()
}

internal fun ProjectBackupManager.copyStreamWithSha256(input: InputStream, output: OutputStream?): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
        output?.write(buffer, 0, read)
    }
    return digest.digest().toHexLower()
}

@PublishedApi internal fun ByteArray.toHexLower(): String =
    joinToString(separator = "") { byte -> "%02x".format(Locale.US, byte.toInt() and 0xFF) }

internal fun ProjectBackupManager.readStreamUtf8BoundedImpl(
    input: InputStream,
    maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES,
    entryName: String = ""
): String {
    val bounded = BoundedInputStream(input, maxBytes, entryName)
    val reader = InputStreamReader(BufferedInputStream(bounded), Charsets.UTF_8)
    val sb = StringBuilder()
    val charBuf = CharArray(8192)
    while (true) {
        val read = reader.read(charBuf)
        if (read < 0) break
        sb.append(charBuf, 0, read)
    }
    return sb.toString()
}

internal fun ProjectBackupManager.readFileUtf8Bounded(
    file: File,
    maxBytes: Long = MAX_ZIP_TEXT_ENTRY_BYTES
): String {
    if (file.length() > maxBytes) {
        throw IOException("Sidecar 文件大小超过安全上限 (${maxBytes} bytes): ${file.name}")
    }
    return FileInputStream(file).use { fis ->
        readStreamUtf8Bounded(fis, maxBytes, file.name)
    }
}

internal fun ProjectBackupManager.validateAndNormalizeZipEntryName(
    rawName: String,
    targetRootCanonical: File,
    rootPathWithSep: String
): String {
    if (rawName.indexOf('\u0000') >= 0) {
        throw SecurityException("检测到非法 Zip Slip 空字节条目: $rawName")
    }
    val normalizedName = rawName.replace('\\', '/')
    if (normalizedName.isBlank() ||
        normalizedName.startsWith("/") ||
        Regex("^[a-zA-Z]:/").containsMatchIn(normalizedName) ||
        normalizedName.split('/').any { it == ".." }
    ) {
        throw SecurityException("检测到非法 Zip Slip 路径穿越条目: $rawName")
    }
    val resolvedTarget = File(targetRootCanonical, normalizedName).canonicalFile
    if (resolvedTarget != targetRootCanonical && !resolvedTarget.path.startsWith(rootPathWithSep)) {
        throw SecurityException("检测到非法 Zip Slip 路径穿越条目: $rawName")
    }
    return normalizedName
}

internal fun ProjectBackupManager.resolveSafeSubFile(
    normalizedRelativePath: String,
    targetRootCanonical: File,
    rootPathWithSep: String
): File? {
    if (normalizedRelativePath.isBlank() ||
        normalizedRelativePath.startsWith("/") ||
        normalizedRelativePath.split('/').any { it == ".." }
    ) {
        return null
    }
    val candidate = File(targetRootCanonical, normalizedRelativePath).canonicalFile
    return if (candidate.path.startsWith(rootPathWithSep)) candidate else null
}

internal fun ProjectBackupManager.atomicWriteStream(
    input: InputStream,
    targetFile: File,
    rollbackBackups: MutableList<ImportRollbackBackup>? = null
) {
    atomicWriteStreamWithSha256(input, targetFile, rollbackBackups)
}

internal fun ProjectBackupManager.atomicWriteStreamWithSha256(
    input: InputStream,
    targetFile: File,
    rollbackBackups: MutableList<ImportRollbackBackup>? = null
): String {
    targetFile.parentFile?.let { parent ->
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("无法创建目标目录: ${parent.absolutePath}")
        }
    }
    val tempFile = File(
        targetFile.parentFile ?: File("."),
        ".${targetFile.name}.${UUID.randomUUID().toString().take(8)}.tmp"
    )
    val targetExistedBeforeWrite = targetFile.exists()
    var existingBackup: File? = null
    try {
        if (rollbackBackups != null && targetFile.isFile) {
            val backup = File(
                targetFile.parentFile ?: File("."),
                ".${targetFile.name}.${UUID.randomUUID().toString().take(8)}.rollback"
            )
            try {
                targetFile.copyTo(backup, overwrite = false)
            } catch (t: Throwable) {
                runCatching { backup.delete() }
                throw t
            }
            existingBackup = backup
            rollbackBackups.add(ImportRollbackBackup(targetFile, backup))
        }
        val digestHex = FileOutputStream(tempFile).use { fos ->
            val hex = copyStreamWithSha256(input, fos)
            fos.fd.sync()
            hex
        }
        try {
            Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            try {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: UnsupportedOperationException) {
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
            }
        } catch (_: UnsupportedOperationException) {
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
        }
        return digestHex
    } catch (e: CancellationException) {
        runCatching { if (tempFile.exists()) tempFile.delete() }
        restoreFailedWrite(targetFile, existingBackup, rollbackBackups, targetExistedBeforeWrite)
        throw e
    } catch (t: Throwable) {
        runCatching { if (tempFile.exists()) tempFile.delete() }
        restoreFailedWrite(targetFile, existingBackup, rollbackBackups, targetExistedBeforeWrite)
        throw t
    }
}

private fun ProjectBackupManager.restoreFailedWrite(
    targetFile: File,
    backup: File?,
    rollbackBackups: MutableList<ImportRollbackBackup>?,
    targetExistedBeforeWrite: Boolean
) {
    if (backup != null) {
        val restored = runCatching {
            Files.copy(backup.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.isSuccess
        if (restored) {
            rollbackBackups?.removeAll { it.backup == backup }
            runCatching { backup.delete() }
        }
    } else if (!targetExistedBeforeWrite) {
        runCatching { targetFile.delete() }
    }
}

internal fun ProjectBackupManager.restoreRollbackBackups(backups: List<ImportRollbackBackup>) {
    backups.asReversed().forEach { item ->
        val restored = runCatching {
            Files.move(
                item.backup.toPath(),
                item.target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            true
        }.recoverCatching {
            Files.copy(item.backup.toPath(), item.target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrDefault(false)
        if (restored) {
            runCatching { item.backup.delete() }
        }
    }
}

internal fun ProjectBackupManager.cleanupRollbackBackups(backups: List<ImportRollbackBackup>) {
    backups.forEach { runCatching { it.backup.delete() } }
}

internal fun ProjectBackupManager.cleanupFiles(files: List<File>) {
    for (file in files) {
        runCatching { if (file.exists()) file.delete() }
    }
}

internal fun ProjectBackupManager.resolveExistingLocalFile(rawPath: String): File? {
    val trimmed = rawPath.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true)
    ) {
        return null
    }
    val cleanedPath = if (trimmed.startsWith("file:", ignoreCase = true)) {
        runCatching { File(java.net.URI(trimmed)).path }.getOrElse { trimmed.removePrefix("file://") }
    } else {
        trimmed
    }
    val file = File(cleanedPath)
    return if (file.exists() && file.isFile) file else null
}

internal fun ProjectBackupManager.newId(prefix: String): String =
    "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(12)}"

internal fun ProjectBackupManager.sanitizeFileSegment(raw: String): String =
    raw.trim()
        .replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
        .replace(Regex("_+"), "_")
        .trim('_')
        .take(32)
