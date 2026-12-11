package com.huangguo.drama.data

import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.ui.workbench.BookshelfSortMode
import com.huangguo.drama.ui.workbench.ProjectLifecycleFilterTab
import com.huangguo.drama.ui.workbench.collectActiveLifecycleTags
import com.huangguo.drama.ui.workbench.computeProjectLifecycleCounts
import com.huangguo.drama.ui.workbench.filterAndSortProjectsByLifecycle
import com.huangguo.drama.ui.workbench.parseProjectTagsInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectLifecycleUiStateTest {

    private fun makeProject(
        id: String,
        title: String,
        logline: String = "测试简介 $id",
        updatedAt: Long = 1_000L
    ): DramaProject = DramaProject(
        id = id,
        title = title,
        genre = DramaGenre.GOD_OF_WAR,
        logline = logline,
        updatedAt = updatedAt
    )

    @Test
    fun `computeProjectLifecycleCounts partitions active pinned archived and trashed accurately`() {
        val projects = listOf(
            makeProject("p_active", "活跃项目"),
            makeProject("p_pinned", "置顶项目"),
            makeProject("p_archived", "归档项目"),
            makeProject("p_archived_pinned", "归档且曾置顶"),
            makeProject("p_trashed", "回收站项目"),
            makeProject("p_trashed_archived", "回收站且曾归档")
        )
        val records = mapOf(
            "p_pinned" to ProjectLifecycleRecord(projectId = "p_pinned", isPinned = true, pinnedAtMs = 500L),
            "p_archived" to ProjectLifecycleRecord(projectId = "p_archived", isArchived = true, archivedAtMs = 400L),
            "p_archived_pinned" to ProjectLifecycleRecord(
                projectId = "p_archived_pinned",
                isArchived = true,
                archivedAtMs = 450L,
                isPinned = true,
                pinnedAtMs = 300L
            ),
            "p_trashed" to ProjectLifecycleRecord(projectId = "p_trashed", deletedAtMs = 900L),
            "p_trashed_archived" to ProjectLifecycleRecord(
                projectId = "p_trashed_archived",
                isArchived = true,
                deletedAtMs = 950L
            )
        )

        val counts = computeProjectLifecycleCounts(projects, records)
        assertEquals(2, counts.activeCount)
        assertEquals(1, counts.pinnedCount)
        assertEquals(2, counts.archivedCount)
        assertEquals(2, counts.trashCount)
        assertEquals(2, counts.countFor(ProjectLifecycleFilterTab.ACTIVE))
        assertEquals(1, counts.countFor(ProjectLifecycleFilterTab.PINNED))
        assertEquals(2, counts.countFor(ProjectLifecycleFilterTab.ARCHIVED))
        assertEquals(2, counts.countFor(ProjectLifecycleFilterTab.TRASH))
    }

    @Test
    fun `filterAndSortProjectsByLifecycle filters each lifecycle tab properly`() {
        val projects = listOf(
            makeProject("p1", "普通活跃", updatedAt = 300L),
            makeProject("p2", "置顶活跃", updatedAt = 100L),
            makeProject("p3", "冷归档", updatedAt = 500L),
            makeProject("p4", "回收站早删", updatedAt = 600L),
            makeProject("p5", "回收站晚删", updatedAt = 200L)
        )
        val records = mapOf(
            "p2" to ProjectLifecycleRecord(projectId = "p2", isPinned = true, pinnedAtMs = 200L),
            "p3" to ProjectLifecycleRecord(projectId = "p3", isArchived = true, archivedAtMs = 400L),
            "p4" to ProjectLifecycleRecord(projectId = "p4", deletedAtMs = 1_000L),
            "p5" to ProjectLifecycleRecord(projectId = "p5", deletedAtMs = 2_000L)
        )

        val active = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            activeTab = ProjectLifecycleFilterTab.ACTIVE
        )
        // 置顶项目优先排在活跃列表最前，即使 updatedAt 更早
        assertEquals(listOf("p2", "p1"), active.map { it.id })

        val pinned = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            activeTab = ProjectLifecycleFilterTab.PINNED
        )
        assertEquals(listOf("p2"), pinned.map { it.id })

        val archived = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            activeTab = ProjectLifecycleFilterTab.ARCHIVED
        )
        assertEquals(listOf("p3"), archived.map { it.id })

        val trash = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            activeTab = ProjectLifecycleFilterTab.TRASH
        )
        // 回收站按删除时间倒序（最近删除在前）
        assertEquals(listOf("p5", "p4"), trash.map { it.id })
    }

    @Test
    fun `pinned projects stay at top across RECENT TITLE and PROGRESS sort modes`() {
        val projects = listOf(
            makeProject("p_unpinned_a", "Alpha", updatedAt = 9_000L),
            makeProject("p_unpinned_b", "Beta", updatedAt = 8_000L),
            makeProject("p_pinned_z", "Zeta", updatedAt = 1_000L),
            makeProject("p_pinned_m", "Mid", updatedAt = 2_000L)
        )
        val records = mapOf(
            "p_pinned_z" to ProjectLifecycleRecord(projectId = "p_pinned_z", isPinned = true, pinnedAtMs = 500L),
            "p_pinned_m" to ProjectLifecycleRecord(projectId = "p_pinned_m", isPinned = true, pinnedAtMs = 400L)
        )
        val progressMap = mapOf(
            "p_unpinned_a" to (10 to 10), // 100%
            "p_unpinned_b" to (5 to 10),  // 50%
            "p_pinned_z" to (3 to 10),    // 30%
            "p_pinned_m" to (1 to 10)     // 10%
        )

        val byRecent = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            sortMode = BookshelfSortMode.RECENT
        )
        assertEquals(listOf("p_pinned_m", "p_pinned_z", "p_unpinned_a", "p_unpinned_b"), byRecent.map { it.id })

        val byTitle = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            sortMode = BookshelfSortMode.TITLE
        )
        assertEquals(listOf("p_pinned_m", "p_pinned_z", "p_unpinned_a", "p_unpinned_b"), byTitle.map { it.id })

        val byProgress = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            sortMode = BookshelfSortMode.PROGRESS,
            projectProgressMap = progressMap
        )
        assertEquals(listOf("p_pinned_z", "p_pinned_m", "p_unpinned_a", "p_unpinned_b"), byProgress.map { it.id })
    }

    @Test
    fun `progress sort falls back to shot progress when chapter progress is absent`() {
        val projects = listOf(
            makeProject("p_none", "无进度", updatedAt = 500L),
            makeProject("p_half", "半成品", updatedAt = 100L),
            makeProject("p_done", "已完成", updatedAt = 200L)
        )
        val shotProgress = mapOf(
            "p_half" to ProjectShotProgressRow(projectId = "p_half", totalShots = 10, completedShots = 5, failedShots = 0),
            "p_done" to ProjectShotProgressRow(projectId = "p_done", totalShots = 4, completedShots = 4, failedShots = 0)
        )

        val result = filterAndSortProjectsByLifecycle(
            projects = projects,
            sortMode = BookshelfSortMode.PROGRESS,
            projectShotProgress = shotProgress
        )
        assertEquals(listOf("p_done", "p_half", "p_none"), result.map { it.id })
    }

    @Test
    fun `tag filter and search query work together case-insensitively including tag search`() {
        val projects = listOf(
            makeProject("p1", "大明风华", logline = "朝堂权谋", updatedAt = 300L),
            makeProject("p2", "长夜难明", logline = "都市悬疑", updatedAt = 200L),
            makeProject("p3", "深空回响", logline = "硬核科幻", updatedAt = 400L)
        )
        val records = mapOf(
            "p1" to ProjectLifecycleRecord(projectId = "p1", tags = listOf("古装", "S级")),
            "p2" to ProjectLifecycleRecord(projectId = "p2", tags = listOf("悬疑", "s级")),
            "p3" to ProjectLifecycleRecord(projectId = "p3", tags = listOf("科幻"))
        )

        val sTier = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            selectedTag = "s级"
        )
        assertEquals(listOf("p1", "p2"), sTier.map { it.id })

        val sTierAndQuery = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            selectedTag = "S级",
            searchQuery = "悬疑"
        )
        assertEquals(listOf("p2"), sTierAndQuery.map { it.id })

        val tagKeywordSearch = filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = records,
            searchQuery = "科幻"
        )
        assertEquals(listOf("p3"), tagKeywordSearch.map { it.id })
    }

    @Test
    fun `collectActiveLifecycleTags excludes trashed and unknown projects and orders by frequency`() {
        val projects = listOf(
            makeProject("p1", "一"),
            makeProject("p2", "二"),
            makeProject("p3", "三")
        )
        val records = mapOf(
            "p1" to ProjectLifecycleRecord(projectId = "p1", tags = listOf("古装", "爆款", "古装")),
            "p2" to ProjectLifecycleRecord(projectId = "p2", isArchived = true, tags = listOf("爆款", "长篇")),
            "p3" to ProjectLifecycleRecord(projectId = "p3", deletedAtMs = 1_000L, tags = listOf("回收站标签")),
            "p_deleted_from_db" to ProjectLifecycleRecord(projectId = "p_deleted_from_db", tags = listOf("幽灵标签"))
        )

        val tags = collectActiveLifecycleTags(projects, records)
        assertEquals(listOf("爆款", "古装", "长篇"), tags)
    }

    @Test
    fun `parseProjectTagsInput splits mixed delimiters strips hashes deduplicates and enforces max`() {
        val parsed = parseProjectTagsInput(" #古装, 爆款，#古装 ; 悬疑、  科幻\n 优先制作 ", maxTags = 4)
        assertEquals(listOf("古装", "爆款", "悬疑", "科幻"), parsed)

        assertTrue(parseProjectTagsInput("   , ， ; ").isEmpty())
    }

    @Test
    fun `default empty lifecycle records keeps all projects active for backward compatibility`() {
        val projects = listOf(
            makeProject("p1", "甲", updatedAt = 100L),
            makeProject("p2", "乙", updatedAt = 300L)
        )

        val result = filterAndSortProjectsByLifecycle(projects = projects)
        assertEquals(listOf("p2", "p1"), result.map { it.id })
    }
}
