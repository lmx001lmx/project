package com.huangguo.drama.data

import com.huangguo.drama.domain.model.StoryboardShot

/**
 * 分镜工作区单步编辑快照。
 */
data class StoryboardEditStep(
    val label: String,
    val beforeShots: List<StoryboardShot>,
    val afterShots: List<StoryboardShot>,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * 指定剧集当前的撤销 / 重做可用状态。
 */
data class UndoRedoState(
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val undoCount: Int = 0,
    val redoCount: Int = 0,
    val nextUndoLabel: String = "",
    val nextRedoLabel: String = ""
)

/**
 * 线程安全的分镜工作区步进式撤销 / 重做栈管理器（按 episodeId 隔离）。
 */
class StoryboardUndoRedoManager(
    private val maxStepsPerEpisode: Int = 30
) {
    init {
        require(maxStepsPerEpisode > 0) {
            "maxStepsPerEpisode must be positive, got $maxStepsPerEpisode"
        }
    }

    private class EpisodeHistory(
        val undoStack: ArrayDeque<StoryboardEditStep> = ArrayDeque(),
        val redoStack: ArrayDeque<StoryboardEditStep> = ArrayDeque()
    )

    private val lock = Any()
    private val histories = HashMap<String, EpisodeHistory>()

    fun recordEdit(step: StoryboardEditStep): UndoRedoState {
        val episodeId = (step.afterShots.firstOrNull() ?: step.beforeShots.firstOrNull())?.episodeId
            ?: return UndoRedoState()
        return recordEdit(episodeId, step.label, step.beforeShots, step.afterShots)
    }

    fun recordEdit(
        episodeId: String,
        label: String,
        beforeShots: List<StoryboardShot>,
        afterShots: List<StoryboardShot>
    ): UndoRedoState = synchronized(lock) {
        val beforeSnapshot = beforeShots.toList()
        val afterSnapshot = afterShots.toList()
        if (beforeSnapshot == afterSnapshot) {
            return@synchronized buildStateLocked(episodeId)
        }

        val history = histories.getOrPut(episodeId) { EpisodeHistory() }
        history.undoStack.addLast(
            StoryboardEditStep(
                label = label,
                beforeShots = beforeSnapshot,
                afterShots = afterSnapshot
            )
        )
        history.redoStack.clear()

        while (history.undoStack.size > maxStepsPerEpisode) {
            history.undoStack.removeFirst()
        }

        buildStateLocked(episodeId)
    }

    fun undo(episodeId: String): Pair<StoryboardEditStep, UndoRedoState>? = synchronized(lock) {
        val history = histories[episodeId] ?: return@synchronized null
        if (history.undoStack.isEmpty()) {
            return@synchronized null
        }

        val step = history.undoStack.removeLast()
        history.redoStack.addLast(step)
        step to buildStateLocked(episodeId)
    }

    fun peekUndo(episodeId: String): StoryboardEditStep? = synchronized(lock) {
        histories[episodeId]?.undoStack?.lastOrNull()
    }

    fun peekRedo(episodeId: String): StoryboardEditStep? = synchronized(lock) {
        histories[episodeId]?.redoStack?.lastOrNull()
    }

    fun commitUndo(episodeId: String, step: StoryboardEditStep): UndoRedoState? = synchronized(lock) {
        val history = histories[episodeId] ?: return@synchronized null
        if (history.undoStack.lastOrNull() != step) return@synchronized null
        history.undoStack.removeLast()
        history.redoStack.addLast(step)
        buildStateLocked(episodeId)
    }

    fun commitRedo(episodeId: String, step: StoryboardEditStep): UndoRedoState? = synchronized(lock) {
        val history = histories[episodeId] ?: return@synchronized null
        if (history.redoStack.lastOrNull() != step) return@synchronized null
        history.redoStack.removeLast()
        history.undoStack.addLast(step)
        buildStateLocked(episodeId)
    }

    fun redo(episodeId: String): Pair<StoryboardEditStep, UndoRedoState>? = synchronized(lock) {
        val history = histories[episodeId] ?: return@synchronized null
        if (history.redoStack.isEmpty()) {
            return@synchronized null
        }

        val step = history.redoStack.removeLast()
        history.undoStack.addLast(step)
        step to buildStateLocked(episodeId)
    }

    fun getState(episodeId: String): UndoRedoState = synchronized(lock) {
        buildStateLocked(episodeId)
    }

    /** Replay the two stacks from the new live state, so undoing one side never discards the other. */
    internal fun rebaseMergedHistory(
        firstId: String, secondId: String, first: List<StoryboardShot>, second: List<StoryboardShot>,
        merged: List<StoryboardShot>
    ) = synchronized(lock) {
        val left = histories.remove(firstId) ?: EpisodeHistory()
        val right = histories.remove(secondId) ?: EpisodeHistory()
        fun rebuild(undo: Boolean): ArrayDeque<StoryboardEditStep> {
            fun steps(history: EpisodeHistory) = if (undo) history.undoStack else history.redoStack
            val pending = (steps(left).reversed().map { true to it } + steps(right).reversed().map { false to it })
                .sortedBy { if (undo) -it.second.timestampMs else it.second.timestampMs }
            val result = ArrayDeque<StoryboardEditStep>()
            var a = first
            var b = second
            var live = merged
            for ((isLeft, step) in pending) {
                val expected = if (undo) step.afterShots else step.beforeShots
                if (expected != (if (isLeft) a else b)) continue
                val target = if (undo) step.beforeShots else step.afterShots
                if (isLeft) a = target else b = target
                val next = (a + b).mapIndexed { index, shot -> shot.copy(episodeId = firstId, shotIndex = index + 1) }
                if (next.distinctBy { it.id }.size != next.size) break
                result.addFirst(if (undo) step.copy(beforeShots = next, afterShots = live)
                    else step.copy(beforeShots = live, afterShots = next))
                live = next
                if (result.size >= maxStepsPerEpisode) break
            }
            return result
        }
        histories[firstId] = EpisodeHistory(rebuild(true), rebuild(false))
    }

    /** Snapshot the immutable lists under the lock; traversing files must not block UI edits. */
    internal fun referencedShots(): Sequence<StoryboardShot> {
        val steps = synchronized(lock) { histories.values.flatMap { it.undoStack + it.redoStack } }
        return steps.asSequence().flatMap { it.beforeShots.asSequence() + it.afterShots.asSequence() }.distinct()
    }

    fun clearEpisode(episodeId: String) = synchronized(lock) {
        histories.remove(episodeId)
        Unit
    }

    fun clearAll() = synchronized(lock) {
        histories.clear()
    }

    private fun buildStateLocked(episodeId: String): UndoRedoState {
        val history = histories[episodeId] ?: return UndoRedoState()
        return UndoRedoState(
            canUndo = history.undoStack.isNotEmpty(),
            canRedo = history.redoStack.isNotEmpty(),
            undoCount = history.undoStack.size,
            redoCount = history.redoStack.size,
            nextUndoLabel = history.undoStack.lastOrNull()?.label.orEmpty(),
            nextRedoLabel = history.redoStack.lastOrNull()?.label.orEmpty()
        )
    }
}
