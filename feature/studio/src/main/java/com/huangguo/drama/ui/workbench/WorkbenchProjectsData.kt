package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.ProjectLifecycleRecord
import com.huangguo.drama.data.ProjectLifecycleStore
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.domain.model.DramaProject

enum class BookshelfSortMode(val label: String) {
    RECENT("最近更新"),
    TITLE("书名"),
    PROGRESS("完片进度")
}

enum class ProjectLifecycleFilterTab(val label: String) {
    ACTIVE("全部活跃"),
    PINNED("已置顶"),
    ARCHIVED("已归档"),
    TRASH("回收站")
}

data class ProjectLifecycleCounts(
    val activeCount: Int = 0,
    val pinnedCount: Int = 0,
    val archivedCount: Int = 0,
    val trashCount: Int = 0
) {
    fun countFor(tab: ProjectLifecycleFilterTab): Int = when (tab) {
        ProjectLifecycleFilterTab.ACTIVE -> activeCount
        ProjectLifecycleFilterTab.PINNED -> pinnedCount
        ProjectLifecycleFilterTab.ARCHIVED -> archivedCount
        ProjectLifecycleFilterTab.TRASH -> trashCount
    }
}

fun computeProjectLifecycleCounts(
    projects: List<DramaProject>,
    lifecycleRecords: Map<String, ProjectLifecycleRecord>
): ProjectLifecycleCounts {
    var active = 0
    var pinned = 0
    var archived = 0
    var trash = 0
    for (proj in projects) {
        val rec = lifecycleRecords[proj.id]
        when {
            rec?.isTrashed == true -> trash++
            rec?.isArchived == true -> archived++
            else -> {
                active++
                if (rec?.isPinned == true) pinned++
            }
        }
    }
    return ProjectLifecycleCounts(
        activeCount = active,
        pinnedCount = pinned,
        archivedCount = archived,
        trashCount = trash
    )
}

fun collectActiveLifecycleTags(
    projects: List<DramaProject>,
    lifecycleRecords: Map<String, ProjectLifecycleRecord>
): List<String> {
    val validProjectIds = projects.asSequence().map { it.id }.toHashSet()
    val displayByLower = LinkedHashMap<String, String>()
    val countByLower = LinkedHashMap<String, Int>()
    for ((projectId, record) in lifecycleRecords) {
        if (validProjectIds.isNotEmpty() && projectId !in validProjectIds) continue
        if (record.isTrashed) continue
        val seenInProject = HashSet<String>()
        for (rawTag in record.tags) {
            val clean = rawTag.trim()
            if (clean.isEmpty()) continue
            val lower = clean.lowercase()
            if (!seenInProject.add(lower)) continue
            if (lower !in displayByLower) {
                displayByLower[lower] = clean
            }
            countByLower[lower] = (countByLower[lower] ?: 0) + 1
        }
    }
    return displayByLower.entries
        .sortedWith(
            compareByDescending<Map.Entry<String, String>> { countByLower[it.key] ?: 0 }
                .thenBy { it.key }
        )
        .map { it.value }
}

fun parseProjectTagsInput(
    raw: String,
    maxTags: Int = ProjectLifecycleStore.MAX_TAGS_PER_PROJECT
): List<String> {
    if (raw.isBlank() || maxTags <= 0) return emptyList()
    val seen = HashSet<String>()
    val result = ArrayList<String>()
    val tokens = raw.split(',', '，', '、', ';', '；', '\n', '\r')
    for (token in tokens) {
        val clean = token.trim().removePrefix("#").trim()
        if (clean.isEmpty()) continue
        if (seen.add(clean.lowercase())) {
            result += clean
            if (result.size >= maxTags) break
        }
    }
    return result
}

fun filterAndSortProjectsByLifecycle(
    projects: List<DramaProject>,
    lifecycleRecords: Map<String, ProjectLifecycleRecord> = emptyMap(),
    activeTab: ProjectLifecycleFilterTab = ProjectLifecycleFilterTab.ACTIVE,
    selectedTag: String? = null,
    searchQuery: String = "",
    sortMode: BookshelfSortMode = BookshelfSortMode.RECENT,
    projectProgressMap: Map<String, Pair<Int, Int>> = emptyMap(),
    projectShotProgress: Map<String, ProjectShotProgressRow> = emptyMap()
): List<DramaProject> {
    val cleanQuery = searchQuery.trim()
    val cleanTag = selectedTag?.trim().orEmpty()

    val filtered = projects.filter { proj ->
        val rec = lifecycleRecords[proj.id]
        val matchesTab = when (activeTab) {
            ProjectLifecycleFilterTab.ACTIVE -> rec?.isTrashed != true && rec?.isArchived != true
            ProjectLifecycleFilterTab.PINNED -> rec?.isTrashed != true && rec?.isArchived != true && rec?.isPinned == true
            ProjectLifecycleFilterTab.ARCHIVED -> rec?.isTrashed != true && rec?.isArchived == true
            ProjectLifecycleFilterTab.TRASH -> rec?.isTrashed == true
        }
        if (!matchesTab) return@filter false

        if (cleanTag.isNotEmpty()) {
            val hasTag = rec?.tags.orEmpty().any { it.trim().equals(cleanTag, ignoreCase = true) }
            if (!hasTag) return@filter false
        }

        if (cleanQuery.isNotEmpty()) {
            val matchesText = proj.title.contains(cleanQuery, ignoreCase = true) ||
                proj.logline.contains(cleanQuery, ignoreCase = true) ||
                rec?.tags.orEmpty().any { it.contains(cleanQuery, ignoreCase = true) }
            if (!matchesText) return@filter false
        }

        true
    }

    fun progressKey(proj: DramaProject): Float {
        val shotRow = projectShotProgress[proj.id]
        val (done, total) = projectProgressMap[proj.id] ?: (0 to 0)
        val hasProgress = total > 0 || (shotRow?.totalShots ?: 0) > 0
        return if (hasProgress) {
            computeProjectProgressRatio(
                doneChapters = done,
                totalChapters = total,
                shotProgress = shotRow
            )
        } else {
            -1f
        }
    }

    val secondaryComparator: Comparator<DramaProject> = when (sortMode) {
        BookshelfSortMode.RECENT -> compareByDescending<DramaProject> { it.updatedAt }
            .thenByDescending { lifecycleRecords[it.id]?.pinnedAtMs ?: 0L }
            .thenBy { it.title.lowercase() }
        BookshelfSortMode.TITLE -> compareBy<DramaProject> { it.title.lowercase() }
            .thenByDescending { it.updatedAt }
        BookshelfSortMode.PROGRESS -> compareByDescending<DramaProject> { progressKey(it) }
            .thenByDescending { it.updatedAt }
            .thenBy { it.title.lowercase() }
    }

    val finalComparator: Comparator<DramaProject> = if (activeTab == ProjectLifecycleFilterTab.TRASH) {
        compareByDescending<DramaProject> { lifecycleRecords[it.id]?.deletedAtMs ?: 0L }
            .then(secondaryComparator)
    } else {
        compareByDescending<DramaProject> { proj ->
            val rec = lifecycleRecords[proj.id]
            rec?.isPinned == true && !rec.isTrashed
        }.then(secondaryComparator)
    }

    return filtered.sortedWith(finalComparator)
}

internal fun computeProjectProgressRatio(
    doneChapters: Int,
    totalChapters: Int,
    shotProgress: ProjectShotProgressRow?
): Float {
    val totalShots = shotProgress?.totalShots ?: 0
    val completedShots = shotProgress?.completedShots ?: 0
    return when {
        totalChapters > 0 -> (doneChapters.toFloat() / totalChapters.toFloat()).coerceIn(0f, 1f)
        totalShots > 0 -> (completedShots.toFloat() / totalShots.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }
}
