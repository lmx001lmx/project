package com.huangguo.drama.media

import java.io.File
import java.util.zip.ZipFile

internal fun requireDeliveryMedia(label: String, vararg files: File) {
    val missing = files.filterNot { it.isFile && it.canRead() && it.length() > 0L }
    require(missing.isEmpty()) { "$label 缺失、为空或无法读取：${missing.joinToString { it.name }}" }
}

/** A merged cue can contain both preset IDs and local paths, in either order. */
internal fun requireDeliveryEffects(label: String, cue: String) {
    for (part in soundEffectParts(cue)) {
        val file = File(part)
        if (file.isAbsolute) requireDeliveryMedia(label, file)
    }
}

/** Check the central directory against the materials referenced by the project before publication. */
internal fun publishMediaZip(staged: File, target: File, references: Map<String, File>, documents: Set<String>) {
    ZipFile(staged).use { zip ->
        for (name in documents) check((zip.getEntry(name)?.size ?: 0L) > 0L) { "交付文件缺失：$name" }
        for ((name, source) in references) {
            requireDeliveryMedia("交付素材", source)
            check(zip.getEntry(name)?.size == source.length()) { "压缩包素材不完整：$name" }
        }
    }
    moveFileAtomically(staged, target)
}
