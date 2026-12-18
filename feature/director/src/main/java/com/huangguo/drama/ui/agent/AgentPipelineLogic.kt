package com.huangguo.drama.ui.agent

import androidx.compose.ui.graphics.Color
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.NovelAgentSkillAndCheckTools
import com.huangguo.drama.agent.RepositoryNovelToolExecutor
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.theme.HuangguoColors

internal fun toolStatusColor(status: ToolCallStatus): Color = when (status) {
    ToolCallStatus.SUCCEEDED -> HuangguoColors.EmeraldDone
    ToolCallStatus.RUNNING -> HuangguoColors.MangoGold
    ToolCallStatus.WAITING_APPROVAL -> HuangguoColors.MangoAmber
    ToolCallStatus.FAILED -> HuangguoColors.CrimsonHot
    ToolCallStatus.PENDING -> HuangguoColors.SandHigh
}

internal fun summarizeToolInvocations(invocations: List<AgentToolInvocation>): ToolStatusSummary {
    var succeeded = 0
    var running = 0
    var waitingApproval = 0
    var failed = 0
    var pending = 0
    invocations.forEach { inv ->
        when (inv.status) {
            ToolCallStatus.SUCCEEDED -> succeeded += 1
            ToolCallStatus.RUNNING -> running += 1
            ToolCallStatus.WAITING_APPROVAL -> waitingApproval += 1
            ToolCallStatus.FAILED -> failed += 1
            ToolCallStatus.PENDING -> pending += 1
        }
    }
    val ordered = buildList(invocations.size) {
        repeat(succeeded) { add(ToolCallStatus.SUCCEEDED) }
        repeat(running) { add(ToolCallStatus.RUNNING) }
        repeat(waitingApproval) { add(ToolCallStatus.WAITING_APPROVAL) }
        repeat(failed) { add(ToolCallStatus.FAILED) }
        repeat(pending) { add(ToolCallStatus.PENDING) }
    }
    return ToolStatusSummary(
        total = invocations.size,
        succeeded = succeeded,
        running = running,
        waitingApproval = waitingApproval,
        failed = failed,
        pending = pending,
        orderedSlots = ordered
    )
}

internal fun selectRecentInvocations(
    invocations: List<AgentToolInvocation>,
    limit: Int = 5
): List<AgentToolInvocation> {
    if (invocations.isEmpty()) return emptyList()
    val prioritized = invocations.sortedWith(
        compareBy<AgentToolInvocation> {
            when (it.status) {
                ToolCallStatus.RUNNING -> 0
                ToolCallStatus.WAITING_APPROVAL -> 1
                ToolCallStatus.PENDING -> 2
                ToolCallStatus.FAILED -> 3
                ToolCallStatus.SUCCEEDED -> 4
            }
        }.thenByDescending { it.startedAtMs }
    )
    return prioritized.take(limit)
}

internal fun buildPipelineStages(
    invocations: List<AgentToolInvocation>,
    episodes: List<Episode>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    isSessionRunning: Boolean,
): List<PipelineStageItem> {
    val portraitReadyCount = characters.count { it.referenceImageUrl.isNotBlank() }
    val sceneImageReadyCount = scenes.count {
        it.localImagePath.isNotBlank() || it.referenceImageUrl.isNotBlank()
    }
    val exportedEpisodeCount = episodes.count { it.exportedComicPath.isNotBlank() }
    val allEpisodesExported = episodes.isNotEmpty() && exportedEpisodeCount == episodes.size
    val exportedProgressLabel = when {
        episodes.isNotEmpty() && exportedEpisodeCount > 0 -> "$exportedEpisodeCount/${episodes.size} 章已导出"
        exportedEpisodeCount > 0 -> "$exportedEpisodeCount 章已导出"
        else -> null
    }

    val parseStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_IMPORT_NOVEL_TEXT ||
                it.toolName == RepositoryNovelToolExecutor.TOOL_READ_CHAPTER_SOURCE ||
                it.toolName == RepositoryNovelToolExecutor.TOOL_BUILD_STORY_BIBLE
        },
        assetCompleted = episodes.isNotEmpty() || characters.isNotEmpty() || scenes.isNotEmpty(),
        isSessionRunning = isSessionRunning
    )
    val portraitStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_GENERATE_CHARACTER_PORTRAITS ||
                it.toolName == RepositoryNovelToolExecutor.TOOL_GENERATE_SCENE_CONCEPT_ART
        },
        assetCompleted = portraitReadyCount > 0 || sceneImageReadyCount > 0,
        isSessionRunning = isSessionRunning
    )
    val inspectStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == RepositoryNovelToolExecutor.TOOL_INSPECT_VISUAL_CONSISTENCY ||
                it.toolName == NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY ||
                it.toolName == NovelAgentSkillAndCheckTools.TOOL_PREFLIGHT_CHECK_PRODUCTION ||
                it.toolName == NovelAgentSkillAndCheckTools.TOOL_INSPECT_EPISODE_QUALITY
        },
        assetCompleted = false,
        isSessionRunning = isSessionRunning
    )
    val storyboardStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER
        },
        assetCompleted = allEpisodesExported,
        isSessionRunning = isSessionRunning
    )
    val panelStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS
        },
        assetCompleted = allEpisodesExported,
        isSessionRunning = isSessionRunning
    )
    val bubbleStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES
        },
        assetCompleted = allEpisodesExported,
        isSessionRunning = isSessionRunning
    )
    val composeStatus = resolveStageStatus(
        matching = invocations.filter {
            it.toolName == NovelAgentComicTools.TOOL_EXPORT_COMIC_CHAPTER ||
                it.toolName == NovelAgentComicTools.TOOL_EXPORT_COMIC_OMNIBUS
        },
        assetCompleted = allEpisodesExported,
        isSessionRunning = isSessionRunning
    )

    return listOf(
        PipelineStageItem(
            stepIndex = 1,
            title = "小说解析",
            detail = if (episodes.isNotEmpty()) "${episodes.size} 章已解析" else stageFallbackLabel(parseStatus),
            status = parseStatus
        ),
        PipelineStageItem(
            stepIndex = 2,
            title = "角色与场景参考图",
            detail = buildList {
                if (characters.isNotEmpty()) add("角色 $portraitReadyCount/${characters.size}")
                if (scenes.isNotEmpty()) add("场景 $sceneImageReadyCount/${scenes.size}")
            }.joinToString(" · ").ifBlank { stageFallbackLabel(portraitStatus) },
            status = portraitStatus
        ),
        PipelineStageItem(
            stepIndex = 3,
            title = "视觉检查",
            detail = stageFallbackLabel(inspectStatus),
            status = inspectStatus
        ),
        PipelineStageItem(
            stepIndex = 4,
            title = "分镜改编",
            detail = exportedProgressLabel ?: stageFallbackLabel(storyboardStatus),
            status = storyboardStatus
        ),
        PipelineStageItem(
            stepIndex = 5,
            title = "分格绘制",
            detail = exportedProgressLabel ?: stageFallbackLabel(panelStatus),
            status = panelStatus
        ),
        PipelineStageItem(
            stepIndex = 6,
            title = "气泡对白",
            detail = exportedProgressLabel ?: stageFallbackLabel(bubbleStatus),
            status = bubbleStatus
        ),
        PipelineStageItem(
            stepIndex = 7,
            title = "导出成书",
            detail = exportedProgressLabel ?: stageFallbackLabel(composeStatus),
            status = composeStatus
        )
    )
}

private fun resolveStageStatus(
    matching: List<AgentToolInvocation>,
    assetCompleted: Boolean,
    isSessionRunning: Boolean
): PipelineStageStatus {
    if (matching.any { it.status == ToolCallStatus.RUNNING }) {
        return PipelineStageStatus.RUNNING
    }
    if (matching.any { it.status == ToolCallStatus.WAITING_APPROVAL }) {
        return PipelineStageStatus.WAITING_APPROVAL
    }
    if (isSessionRunning && matching.any { it.status == ToolCallStatus.PENDING }) {
        return PipelineStageStatus.RUNNING
    }
    val latest = matching.maxByOrNull { it.startedAtMs }
    if (latest != null && latest.status == ToolCallStatus.FAILED) {
        return PipelineStageStatus.FAILED
    }
    if (matching.any { it.status == ToolCallStatus.SUCCEEDED } || assetCompleted) {
        return PipelineStageStatus.DONE
    }
    return PipelineStageStatus.PENDING
}

private fun stageFallbackLabel(status: PipelineStageStatus): String = when (status) {
    PipelineStageStatus.DONE -> "已完成"
    PipelineStageStatus.RUNNING -> "进行中"
    PipelineStageStatus.WAITING_APPROVAL -> "待审批"
    PipelineStageStatus.FAILED -> "需重试"
    PipelineStageStatus.PENDING -> "待开始"
}
