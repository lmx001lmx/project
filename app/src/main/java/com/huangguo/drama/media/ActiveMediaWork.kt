package com.huangguo.drama.media

import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

// Unwind on the Transformer's own dispatcher. A handler.post from invokeOnCancellation
// would let the caller release its directory lease before the muxer actually stops.
internal suspend fun awaitTransformer(
    start: (CancellableContinuation<File>, (Runnable) -> Unit) -> Unit
): File = withContext(Dispatchers.Main.immediate) {
    var stop: Runnable? = null
    try {
        suspendCancellableCoroutine<File> { continuation ->
            start(continuation) { stop = it }
        }
    } finally {
        stop?.run()
    }
}

/** Registration and the last age check + unlink share a lock, including nested merge passes. */
internal object ActiveMediaWork {
    private val users = mutableMapOf<File, Int>()

    fun acquire(vararg directories: File): Closeable {
        val roots = directories.map { it.canonicalFile }.distinct()
        var closed = false
        synchronized(users) { roots.forEach { users[it] = users.getOrDefault(it, 0) + 1 } }
        return Closeable {
            synchronized(users) {
                if (closed) return@synchronized
                closed = true
                roots.forEach {
                    val count = users.getValue(it) - 1
                    if (count == 0) users.remove(it) else users[it] = count
                }
            }
        }
    }

    fun deleteStale(file: File, minimumAgeMs: Long = 86_400_000L): Boolean = synchronized(users) {
        val path = file.canonicalFile.toPath()
        val modified = file.lastModified()
        file.isFile && modified > 0L && System.currentTimeMillis() - modified >= minimumAgeMs &&
            users.keys.none { path.startsWith(it.toPath()) } && file.delete()
    }
}
