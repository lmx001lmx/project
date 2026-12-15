package com.huangguo.drama.ui.agent

import androidx.compose.runtime.saveable.listSaver

internal class DirectorDrafts {
    private val values = androidx.compose.runtime.mutableStateMapOf<Pair<String, String>, String>()
    private val recent = linkedSetOf<Pair<String, String>>()

    operator fun get(key: Pair<String, String>) = values[key].orEmpty()

    operator fun set(key: Pair<String, String>, value: String) {
        recent.remove(key)
        if (value.isEmpty()) values.remove(key) else {
            values[key] = value
            recent.add(key)
        }
    }

    // Keep whole drafts, newest first, within a bounded Activity saved-state budget.
    internal fun snapshot(): List<String> = buildList {
        var remaining = 64 * 1024
        for (key in recent.toList().asReversed()) {
            val text = this@DirectorDrafts[key]
            val size = key.first.length + key.second.length + text.length + 24
            if (size > remaining) continue
            remaining -= size
            add(key.first)
            add(key.second)
            add(text)
        }
    }

    companion object {
        fun restore(saved: List<String>) = DirectorDrafts().apply {
            saved.chunked(3).asReversed().forEach { (project, session, text) -> this[project to session] = text }
        }
        val saver = listSaver<DirectorDrafts, String>(save = { it.snapshot() }, restore = { restore(it) })
    }
}
