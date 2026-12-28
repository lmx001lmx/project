package com.huangguo.drama.ui.workbench

import android.content.Context
import android.net.Uri
import com.huangguo.drama.copyBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File

internal enum class StudioMediaLimit(val bytes: Long) {
    IMAGE(32L * 1024 * 1024), AUDIO(256L * 1024 * 1024), VIDEO(1024L * 1024 * 1024)
}

internal suspend fun cacheStudioMedia(
    context: Context, uri: Uri, prefix: String, suffix: String, limit: StudioMediaLimit
): File {
    var staged: File? = null
    try {
        return withContext(Dispatchers.IO) {
            val file = File.createTempFile(prefix, suffix, context.cacheDir).also { staged = it }
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> copyBounded(input, output, limit.bytes) }
            } ?: error("无法打开所选文件")
            file
        }
    } catch (error: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
        throw error
    }
}

/** Copies a picked media URI into persistent app-managed storage under filesDir/studio_media. */
internal suspend fun persistStudioMedia(
    context: Context, uri: Uri, prefix: String, suffix: String, limit: StudioMediaLimit
): File {
    var target: File? = null
    try {
        return withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "studio_media")
            check(dir.isDirectory || dir.mkdirs()) { "无法创建媒体存储目录" }
            val file = File(dir, "${prefix}${java.util.UUID.randomUUID()}$suffix").also { target = it }
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> copyBounded(input, output, limit.bytes) }
            } ?: error("无法打开所选文件")
            check(file.isFile && file.length() > 0L) { "所选文件内容为空" }
            file
        }
    } catch (error: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) { target?.delete() }
        throw error
    }
}

/** The binder copies the file into managed storage before returning. */
internal suspend fun File.useStagedMedia(bind: suspend (File) -> Unit) {
    try {
        bind(this)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { delete() }
    }
}
