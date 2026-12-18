package com.huangguo.drama.media

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.IOException

fun moveFileAtomically(source: File, target: File) {
    try {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (_: UnsupportedOperationException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Writes and syncs a sibling temporary file before publishing it. Failures keep the old target. */
fun writeFileAtomically(
    target: File,
    replace: (File, File) -> Unit = ::moveFileAtomically,
    withCommit: (() -> Unit) -> Unit = { it() },
    validate: (File) -> Unit = {},
    writer: (BufferedOutputStream) -> Unit
) {
    val parent = target.absoluteFile.parentFile ?: throw IOException("No parent for ${target.path}")
    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
        throw IOException("Failed to create directory: ${parent.path}")
    }
    val temporary = File.createTempFile(".${target.name}.", ".tmp", parent)
    try {
        FileOutputStream(temporary).use { file ->
            BufferedOutputStream(file, 16_384).use { output ->
                writer(output)
                output.flush()
                file.fd.sync()
            }
        }
        validate(temporary)
        withCommit { replace(temporary, target) }
    } finally {
        if (temporary.exists()) runCatching { temporary.delete() }
    }
}

fun writeTextAtomically(target: File, text: String) = writeFileAtomically(target) {
    it.write(text.toByteArray(Charsets.UTF_8))
}
