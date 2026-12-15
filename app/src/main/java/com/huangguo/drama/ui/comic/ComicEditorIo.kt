package com.huangguo.drama.ui.comic

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Owned by the open sheet. A failed or cancelled save leaves its draft in place. */
internal class ComicFormSubmission {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    suspend fun <T> submit(label: String, action: suspend () -> T, onSuccess: (T) -> Unit) {
        if (busy) return
        busy = true
        error = null
        try {
            val result = runCatchingCancellable { action() }
            currentCoroutineContext().ensureActive()
            result.fold(onSuccess, { error = "$label：${it.message ?: "请稍后重试"}" })
        } finally {
            busy = false
        }
    }
}

/** Called on the UI dispatcher. Coalesce fast page turns independently for each chapter. */
internal class ComicReadingProgressWriter {
    private val pending = mutableMapOf<String, Any>()
    private val lock = Mutex()

    suspend fun save(
        chapter: ComicChapter,
        write: suspend () -> ComicChapter?,
        onSaved: (ComicChapter) -> Unit,
        onFailure: (Throwable) -> Unit
    ) {
        val token = Any()
        pending[chapter.id] = token
        try {
            delay(250)
            lock.withLock {
                if (pending[chapter.id] !== token) return
                val result = runCatchingCancellable { checkNotNull(write()) { "章节已变化，请刷新后重试" } }
                currentCoroutineContext().ensureActive()
                if (pending[chapter.id] === token) result.fold(onSaved, onFailure)
            }
        } finally {
            if (pending[chapter.id] === token) pending.remove(chapter.id)
        }
    }
}
