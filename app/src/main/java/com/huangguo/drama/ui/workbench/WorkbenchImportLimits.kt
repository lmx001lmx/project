package com.huangguo.drama.ui.workbench

import com.huangguo.drama.copyBounded
import com.huangguo.drama.data.ProjectBackupManager
import com.huangguo.drama.domain.NovelChapterParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

internal fun workbenchImportLimit(type: String): Long = when (type) {
    "zip" -> ProjectBackupManager.MAX_PORTABLE_ARCHIVE_BYTES
    "audio" -> 512L * 1024 * 1024
    "json" -> ProjectBackupManager.MAX_ZIP_TEXT_ENTRY_BYTES
    "docx", "epub" -> NovelChapterParser.MAX_EPUB_TOTAL_BYTES
    else -> NovelChapterParser.MAX_PLAIN_TEXT_FILE_BYTES
}

internal suspend fun InputStream.stageWorkbenchImport(file: File, type: String) {
    try {
        file.outputStream().use { output -> copyBounded(this, output, workbenchImportLimit(type)) }
    } catch (failure: Throwable) {
        file.delete()
        throw failure
    }
}

internal suspend fun InputStream.readWorkbenchText(maxBytes: Long = NovelChapterParser.MAX_PLAIN_TEXT_FILE_BYTES): String {
    val output = ByteArrayOutputStream()
    copyBounded(this, output, maxBytes)
    return output.toString(Charsets.UTF_8.name())
}
