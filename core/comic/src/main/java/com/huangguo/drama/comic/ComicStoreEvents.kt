package com.huangguo.drama.comic

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class ComicStoreEvent(
    val projectId: String,
    val kind: Kind,
    val chapterId: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
) {
    enum class Kind {
        CHAPTER_SAVED,
        CHAPTER_DELETED,
        CHAPTER_RESTORED,
        SETTINGS_SAVED,
        BIBLE_SAVED,
        BIBLE_DELETED,
        BUNDLE_INSTALLED,
        BUNDLE_ROLLED_BACK,
        PROJECT_DETACHED
    }
}

/** 跨实例共享的漫画侧车变更事件流（按规范化 `agent_comics` 根目录区分）。 */
fun observeComicStoreEvents(rootFilesDir: File): SharedFlow<ComicStoreEvent> =
    ComicStoreEventBus.flowForRoot(File(rootFilesDir, "agent_comics"))

internal object ComicStoreEventBus {
    private val flows = ConcurrentHashMap<String, MutableSharedFlow<ComicStoreEvent>>()

    fun flowForRoot(comicsRootDir: File): SharedFlow<ComicStoreEvent> = mutableFlowForRoot(comicsRootDir)

    fun emit(comicsRootDir: File, event: ComicStoreEvent) {
        mutableFlowForRoot(comicsRootDir).tryEmit(event)
    }

    private fun mutableFlowForRoot(comicsRootDir: File): MutableSharedFlow<ComicStoreEvent> {
        val key = runCatching { comicsRootDir.canonicalPath }.getOrElse { comicsRootDir.absolutePath }
        return flows.computeIfAbsent(key) {
            MutableSharedFlow(replay = 1, extraBufferCapacity = 64)
        }
    }
}
