package com.huangguo.drama.ui.agent

import android.content.Context
import android.net.Uri
import com.huangguo.drama.copyBounded
import com.huangguo.drama.resolveUriDisplayName
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun <T> withVideoExportSource(
    context: Context,
    rawPath: String,
    export: suspend (File, String) -> T
): T = withContext(Dispatchers.IO) {
    val path = rawPath.trim()
    val uri = Uri.parse(path).normalizeScheme()
    if (uri.scheme == "content") {
        val name = resolveUriDisplayName(context, uri).substringBeforeLast('.').take(100).ifBlank { "HuangguoDrama" }
        val temp = File.createTempFile("agent_video_", ".mp4", context.cacheDir)
        try {
            val available = (context.cacheDir.usableSpace - 32L * 1024 * 1024).coerceAtLeast(0)
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { copyBounded(input, it, available) }
            } ?: error("无法读取成片视频")
            export(temp, name)
        } finally {
            temp.delete()
        }
    } else {
        val file = when (uri.scheme) {
            null -> File(path)
            "file" -> File(requireNotNull(uri.path))
            else -> error("不支持的视频地址")
        }
        require(file.isFile && file.length() > 0) { "成片文件不存在或为空" }
        export(file, file.nameWithoutExtension.ifBlank { "HuangguoDrama" })
    }
}
