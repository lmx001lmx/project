package com.huangguo.drama

import java.io.File
import java.util.UUID

internal class PendingSharedTextStore(cacheDir: File) {
    private val directory = File(cacheDir, "pending_shared_text")

    fun save(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= externalImportLimit("txt")) { "分享文本超过导入大小限制" }
        check(directory.isDirectory || directory.mkdirs()) { "无法保存待导入的分享文本" }
        val file = File(directory, "${UUID.randomUUID()}.txt")
        try {
            file.outputStream().use { it.write(bytes) }
        } catch (error: Exception) {
            file.delete()
            throw error
        }
        return file.name
    }

    fun restore(key: String?): String? {
        val file = resolve(key) ?: return null
        if (!file.isFile || file.length() > externalImportLimit("txt")) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun remove(key: String?) {
        resolve(key)?.delete()
    }

    private fun resolve(key: String?): File? {
        if (key == null || !KEY_PATTERN.matches(key)) return null
        val file = File(directory, key)
        return runCatching {
            file.takeIf { it.canonicalFile.parentFile == directory.canonicalFile }
        }.getOrNull()
    }

    private companion object {
        val KEY_PATTERN = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}\\.txt")
    }
}
