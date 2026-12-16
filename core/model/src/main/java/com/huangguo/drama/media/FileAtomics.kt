package com.huangguo.drama.media

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

fun moveFileAtomically(source: File, target: File) {
    try {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: AtomicMoveNotSupportedException) {
        if (!source.renameTo(target)) throw e
    } catch (e: UnsupportedOperationException) {
        if (!source.renameTo(target)) throw IOException("Cannot replace $target", e)
    }
}
