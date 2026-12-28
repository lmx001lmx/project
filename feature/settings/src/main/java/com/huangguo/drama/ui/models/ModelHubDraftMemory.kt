package com.huangguo.drama.ui.models

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf

/** Keeps uncommitted model settings in memory while their tab is temporarily uncomposed. */
internal class ModelHubDraftMemory {
    private data class Cell(
        val source: Any?,
        val state: MutableState<Any?>
    )

    private val cells = mutableMapOf<String, Cell>()

    @Suppress("UNCHECKED_CAST")
    fun <T> state(key: String, source: Any?, initial: () -> T): MutableState<T> {
        val current = cells[key]
        if (current == null || current.source != source) {
            cells[key] = Cell(source, mutableStateOf<Any?>(initial()))
        }
        return cells.getValue(key).state as MutableState<T>
    }

    fun clear(prefix: String) {
        cells.keys.removeAll { it.startsWith(prefix) }
    }

    fun clearAll() {
        cells.clear()
    }
}
