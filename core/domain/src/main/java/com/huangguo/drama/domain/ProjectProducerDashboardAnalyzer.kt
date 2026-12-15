package com.huangguo.drama.domain

import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import java.util.Locale
import kotlin.math.round
import kotlin.math.roundToInt

enum class ProducerBlockerSeverity(val label: String, val sortOrder: Int) {
    BLOCKER("阻断", 0),
    WARNING("预警", 1),
    INFO("建议", 2)
}

data class ProducerBlockerItem(
    val id: String,
    val severity: ProducerBlockerSeverity,
    val targetTab: Int,
    val episodeId: String? = null,
    val shotId: String? = null,
    val title: String,
    val detail: String,
    val actionLabel: String
)

data class ProductionFunnelMetrics(
    val scriptAdaptedEpisodes: Int,
    val totalEpisodes: Int,
    val readyCharacters: Int,
    val totalCharacters: Int,
    val completedVideoShots: Int,
    val totalShots: Int,
    val voicedShots: Int,
    val speechShots: Int,
    val lipSyncedShots: Int,
    val eligibleLipSyncShots: Int,
    val exportedEpisodes: Int,
    val failedVideoShots: Int
) {
    val scriptAdaptationRatio: Float get() = safeRatio(scriptAdaptedEpisodes, totalEpisodes)
    val characterReadyRatio: Float get() = safeRatio(readyCharacters, totalCharacters)
    val videoCompletionRatio: Float get() = safeRatio(completedVideoShots, totalShots)
    val voiceCompletionRatio: Float get() = safeRatio(voicedShots, speechShots)
    val lipSyncCompletionRatio: Float get() = safeRatio(lipSyncedShots, eligibleLipSyncShots)
    val exportCompletionRatio: Float get() = safeRatio(exportedEpisodes, totalEpisodes)

    val overallProgressRatio: Float
        get() {
            val activeStages = buildList {
                if (totalEpisodes > 0) add(scriptAdaptationRatio)
                if (totalCharacters > 0) add(characterReadyRatio)
                if (totalShots > 0) add(videoCompletionRatio)
                if (speechShots > 0) add(voiceCompletionRatio)
                if (eligibleLipSyncShots > 0) add(lipSyncCompletionRatio)
                if (totalEpisodes > 0) add(exportCompletionRatio)
            }
            if (activeStages.isEmpty()) return 0f
            return (activeStages.sum() / activeStages.size).coerceIn(0f, 1f)
        }
}

data class ProjectBudgetBurndown(
    val actualSpentCny: Double,
    val remainingEstimatedCny: Double,
    val projectedTotalCny: Double,
    val projectBudgetCapCny: Double,
    val burnRatio: Float,
    val projectedOverrunCny: Double,
    val rejectedCount: Int,
    val warningThresholdPercent: Int = CostGovernanceConfig.DEFAULT_WARNING_THRESHOLD_PERCENT,
    val hardStopEnabled: Boolean = false
) {
    val hasBudgetCap: Boolean get() = projectBudgetCapCny > 0.0
    val projectedRatio: Float
        get() = if (projectBudgetCapCny > 0.0) {
            (projectedTotalCny / projectBudgetCapCny).toFloat().coerceAtLeast(0f)
        } else {
            0f
        }
    val isOverBudgetProjected: Boolean get() = projectedOverrunCny > 0.0
    val isCapExceeded: Boolean get() = hasBudgetCap && actualSpentCny >= projectBudgetCapCny
}

data class ProjectQualityRiskSummary(
    val highRiskPromptCount: Int,
    val mediumRiskPromptCount: Int,
    val averagePacingScore: Int,
    val lowPacingEpisodeIds: List<String>,
    val openReviewNoteCount: Int
)

data class ProjectProducerDashboardReport(
    val projectId: String,
    val projectTitle: String,
    val generatedAtMs: Long,
    val funnel: ProductionFunnelMetrics,
    val budget: ProjectBudgetBurndown,
    val qualityRisk: ProjectQualityRiskSummary,
    val blockers: List<ProducerBlockerItem>
) {
    val blockerCount: Int get() = blockers.count { it.severity == ProducerBlockerSeverity.BLOCKER }
    val warningCount: Int get() = blockers.count { it.severity == ProducerBlockerSeverity.WARNING }
    val infoCount: Int get() = blockers.count { it.severity == ProducerBlockerSeverity.INFO }
}

/**
 * 制片人项目总览分析器（纯 Kotlin 无副作用）：
 * 聚合 6 阶段生产漏斗、预算燃尽与完工估算（EAC）、过审/节奏/批注质量风险以及可一键跳转的阻断清单。
 */
object ProjectProducerDashboardAnalyzer {

    const val TAB_SCRIPT = 0
    const val TAB_ASSETS = 1
    const val TAB_STORYBOARD = 2
    const val TAB_ASSEMBLE = 3

    const val LOW_PACING_SCORE_THRESHOLD = 65

    private val LIP_SYNC_ELIGIBLE_SCALES = setOf(
        ShotScale.ECU,
        ShotScale.CU,
        ShotScale.MS
    )

    fun analyze(
        project: DramaProject,
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        actualCostSummary: ActualCostLedgerSummary? = null,
        bookCostEstimate: ProductionCostEstimate? = null,
        governanceConfig: CostGovernanceConfig = CostGovernanceConfig(),
        reviewNotesByEpisode: Map<String, List<ShotReviewNote>> = emptyMap(),
        nowMs: Long = System.currentTimeMillis()
    ): ProjectProducerDashboardReport {
        val projectEpisodes = episodes
            .filter { it.projectId == project.id || it.projectId.isBlank() }
            .sortedBy { it.episodeNumber }
        val projectEpisodeIds = projectEpisodes.map { it.id }.toSet()
        val projectShots = shots
            .filter {
                it.projectId == project.id ||
                    (it.projectId.isBlank() && it.episodeId in projectEpisodeIds)
            }
            .sortedWith(compareBy<StoryboardShot>({ epOrder(it.episodeId, projectEpisodes) }, { it.shotIndex }))
        val projectCharacters = characters.filter { it.projectId == project.id || it.projectId.isBlank() }
        val projectScenes = scenes.filter { it.projectId == project.id || it.projectId.isBlank() }

        val shotsByEpisode = projectShots.groupBy { it.episodeId }

        // 1. 6-stage production funnel
        val totalEpisodes = projectEpisodes.size
        val scriptAdaptedEpisodes = projectEpisodes.count { ep -> shotsByEpisode[ep.id].orEmpty().isNotEmpty() }
        val totalCharacters = projectCharacters.size
        val readyCharacters = projectCharacters.count { it.referenceImageUrl.isNotBlank() }

        val totalShots = projectShots.size
        val completedVideoShots = projectShots.count {
            it.status == ShotStatus.COMPLETED && it.localVideoPath.isNotBlank()
        }
        val failedVideoShots = projectShots.count { it.status == ShotStatus.FAILED }

        val speechShotList = projectShots.filter { it.dialogue.isNotBlank() || it.narration.isNotBlank() }
        val speechShots = speechShotList.size
        val voicedShots = speechShotList.count { it.localAudioPath.isNotBlank() }

        val eligibleLipSyncList = projectShots.filter {
            it.dialogue.isNotBlank() && it.scale in LIP_SYNC_ELIGIBLE_SCALES
        }
        val eligibleLipSyncShots = eligibleLipSyncList.size
        val lipSyncedShots = eligibleLipSyncList.count { it.lipSyncedVideoPath.isNotBlank() }

        val exportedEpisodes = projectEpisodes.count { it.exportedVideoPath.isNotBlank() }

        val funnel = ProductionFunnelMetrics(
            scriptAdaptedEpisodes = scriptAdaptedEpisodes,
            totalEpisodes = totalEpisodes,
            readyCharacters = readyCharacters,
            totalCharacters = totalCharacters,
            completedVideoShots = completedVideoShots,
            totalShots = totalShots,
            voicedShots = voicedShots,
            speechShots = speechShots,
            lipSyncedShots = lipSyncedShots,
            eligibleLipSyncShots = eligibleLipSyncShots,
            exportedEpisodes = exportedEpisodes,
            failedVideoShots = failedVideoShots
        )

        // 2. Budget burn-down & EAC
        val sanitizedGovernance = governanceConfig.sanitized()
        val (rawActualSpent, rejectedCount) = resolveProjectActualSpend(project.id, actualCostSummary)
        val actualSpentCny = roundCny(rawActualSpent.coerceAtLeast(0.0))
        val remainingEstimatedCny = roundCny(
            bookCostEstimate?.estimatedCostCny
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?: 0.0
        )
        val projectedTotalCny = roundCny(actualSpentCny + remainingEstimatedCny)
        val projectBudgetCapCny = roundCny(sanitizedGovernance.projectBudgetCapCny)
        val burnRatio = if (projectBudgetCapCny > 0.0) {
            (actualSpentCny / projectBudgetCapCny).toFloat().coerceAtLeast(0f)
        } else {
            0f
        }
        val projectedOverrunCny = if (projectBudgetCapCny > 0.0) {
            roundCny((projectedTotalCny - projectBudgetCapCny).coerceAtLeast(0.0))
        } else {
            0.0
        }

        val budget = ProjectBudgetBurndown(
            actualSpentCny = actualSpentCny,
            remainingEstimatedCny = remainingEstimatedCny,
            projectedTotalCny = projectedTotalCny,
            projectBudgetCapCny = projectBudgetCapCny,
            burnRatio = burnRatio,
            projectedOverrunCny = projectedOverrunCny,
            rejectedCount = rejectedCount,
            warningThresholdPercent = sanitizedGovernance.warningThresholdPercent,
            hardStopEnabled = sanitizedGovernance.hardStopEnabled
        )

        // 3. Quality & risk batch scan (Prompt Safety Lint + Pacing + Open Review Notes)
        var highRiskPromptCount = 0
        var mediumRiskPromptCount = 0
        var firstHighRiskEpisodeId: String? = null
        var firstHighRiskShotId: String? = null
        var firstMediumRiskEpisodeId: String? = null
        var firstMediumRiskShotId: String? = null

        val pacingScores = mutableListOf<Int>()
        val lowPacingEpisodeIds = mutableListOf<String>()

        for (episode in projectEpisodes) {
            val epShots = shotsByEpisode[episode.id].orEmpty()
            if (epShots.isEmpty()) continue

            val lintSummary = PromptSafetyLintChecker.lintEpisodeShots(epShots)
            highRiskPromptCount += lintSummary.highRiskCount
            mediumRiskPromptCount += lintSummary.mediumRiskCount

            if (firstHighRiskShotId == null && lintSummary.highRiskCount > 0) {
                val hitReport = lintSummary.reports.firstOrNull { report ->
                    report.hits.any { it.severity == PromptRiskSeverity.HIGH }
                }
                if (hitReport != null) {
                    firstHighRiskEpisodeId = episode.id
                    firstHighRiskShotId = hitReport.shotId
                }
            }
            if (firstMediumRiskShotId == null && lintSummary.mediumRiskCount > 0) {
                val hitReport = lintSummary.reports.firstOrNull { report ->
                    report.hits.any { it.severity == PromptRiskSeverity.MEDIUM }
                }
                if (hitReport != null) {
                    firstMediumRiskEpisodeId = episode.id
                    firstMediumRiskShotId = hitReport.shotId
                }
            }

            val pacingReport = ShotPacingAndVarietyAnalyzer.analyze(epShots)
            pacingScores += pacingReport.rhythmScore
            if (pacingReport.rhythmScore < LOW_PACING_SCORE_THRESHOLD) {
                lowPacingEpisodeIds += episode.id
            }
        }

        val averagePacingScore = if (pacingScores.isNotEmpty()) {
            pacingScores.average().roundToInt()
        } else {
            0
        }

        val allOpenNotes = reviewNotesByEpisode
            .filterKeys { it in projectEpisodeIds }
            .flatMap { (epId, notes) ->
                notes.filter {
                    !it.resolved && (it.projectId.isBlank() || it.projectId == project.id) &&
                        (it.episodeId.isBlank() || it.episodeId == epId)
                }.map { epId to it }
            }
            .sortedBy { (epId, note) ->
                epOrder(note.episodeId.ifBlank { epId }, projectEpisodes)
            }
        val openReviewNoteCount = allOpenNotes.size

        val qualityRisk = ProjectQualityRiskSummary(
            highRiskPromptCount = highRiskPromptCount,
            mediumRiskPromptCount = mediumRiskPromptCount,
            averagePacingScore = averagePacingScore,
            lowPacingEpisodeIds = lowPacingEpisodeIds,
            openReviewNoteCount = openReviewNoteCount
        )

        // 4. Prioritized blockers with targetTab (0..3) routing
        val blockers = buildBlockers(
            episodes = projectEpisodes,
            shots = projectShots,
            shotsByEpisode = shotsByEpisode,
            characters = projectCharacters,
            scenes = projectScenes,
            funnel = funnel,
            budget = budget,
            qualityRisk = qualityRisk,
            firstHighRiskEpisodeId = firstHighRiskEpisodeId,
            firstHighRiskShotId = firstHighRiskShotId,
            firstMediumRiskEpisodeId = firstMediumRiskEpisodeId,
            firstMediumRiskShotId = firstMediumRiskShotId,
            openNotes = allOpenNotes
        )

        return ProjectProducerDashboardReport(
            projectId = project.id,
            projectTitle = project.title,
            generatedAtMs = nowMs,
            funnel = funnel,
            budget = budget,
            qualityRisk = qualityRisk,
            blockers = blockers
        )
    }

    private fun buildBlockers(
        episodes: List<Episode>,
        shots: List<StoryboardShot>,
        shotsByEpisode: Map<String, List<StoryboardShot>>,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        funnel: ProductionFunnelMetrics,
        budget: ProjectBudgetBurndown,
        qualityRisk: ProjectQualityRiskSummary,
        firstHighRiskEpisodeId: String?,
        firstHighRiskShotId: String?,
        firstMediumRiskEpisodeId: String?,
        firstMediumRiskShotId: String?,
        openNotes: List<Pair<String, ShotReviewNote>>
    ): List<ProducerBlockerItem> {
        val items = mutableListOf<ProducerBlockerItem>()
        val episodeById = episodes.associateBy { it.id }

        // Budget overrun / warning -> Tab 3 (Assemble)
        if (budget.hasBudgetCap) {
            when {
                budget.isCapExceeded -> {
                    items += ProducerBlockerItem(
                        id = "budget_cap_exceeded",
                        severity = ProducerBlockerSeverity.BLOCKER,
                        targetTab = TAB_ASSEMBLE,
                        episodeId = episodes.firstOrNull()?.id,
                        shotId = null,
                        title = "项目花费已达预算上限",
                        detail = "已花费 ¥${formatCny(budget.actualSpentCny)} / 上限 ¥${formatCny(budget.projectBudgetCapCny)}，预计总完工成本 ¥${formatCny(budget.projectedTotalCny)}",
                        actionLabel = "查看预算"
                    )
                }
                budget.projectedOverrunCny > 0.0 -> {
                    val severity = if (budget.hardStopEnabled) {
                        ProducerBlockerSeverity.BLOCKER
                    } else {
                        ProducerBlockerSeverity.WARNING
                    }
                    items += ProducerBlockerItem(
                        id = "budget_projected_overrun",
                        severity = severity,
                        targetTab = TAB_ASSEMBLE,
                        episodeId = episodes.firstOrNull()?.id,
                        shotId = null,
                        title = "预计完工成本超支 ¥${formatCny(budget.projectedOverrunCny)}",
                        detail = "已花 ¥${formatCny(budget.actualSpentCny)} + 剩余预估 ¥${formatCny(budget.remainingEstimatedCny)} = ¥${formatCny(budget.projectedTotalCny)}（上限 ¥${formatCny(budget.projectBudgetCapCny)}）",
                        actionLabel = "控制成本"
                    )
                }
                budget.burnRatio * 100f >= budget.warningThresholdPercent -> {
                    items += ProducerBlockerItem(
                        id = "budget_warning_threshold",
                        severity = ProducerBlockerSeverity.WARNING,
                        targetTab = TAB_ASSEMBLE,
                        episodeId = episodes.firstOrNull()?.id,
                        shotId = null,
                        title = "预算已消耗 ${(budget.burnRatio * 100f).roundToInt()}%",
                        detail = "已超过 ${budget.warningThresholdPercent}% 预警线（¥${formatCny(budget.actualSpentCny)} / ¥${formatCny(budget.projectBudgetCapCny)}）",
                        actionLabel = "复核预算"
                    )
                }
            }
        }

        // Failed video shots -> Tab 2 (Storyboard)
        val firstFailedShot = shots.firstOrNull { it.status == ShotStatus.FAILED }
        if (funnel.failedVideoShots > 0 && firstFailedShot != null) {
            val epLabel = episodeById[firstFailedShot.episodeId]?.let { "第${it.episodeNumber}集" } ?: "当前章节"
            items += ProducerBlockerItem(
                id = "failed_video_shots",
                severity = ProducerBlockerSeverity.BLOCKER,
                targetTab = TAB_STORYBOARD,
                episodeId = firstFailedShot.episodeId,
                shotId = firstFailedShot.id,
                title = "${funnel.failedVideoShots} 个分镜视频生成失败",
                detail = "首个失败镜头：$epLabel 镜 #${firstFailedShot.shotIndex}${firstFailedShot.errorMessage.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()}",
                actionLabel = "重试分镜"
            )
        }

        // High-risk prompts -> Tab 2 (Storyboard)
        if (qualityRisk.highRiskPromptCount > 0) {
            val epLabel = firstHighRiskEpisodeId?.let { episodeById[it] }?.let { "第${it.episodeNumber}集" } ?: "分镜表"
            items += ProducerBlockerItem(
                id = "high_risk_prompts",
                severity = ProducerBlockerSeverity.BLOCKER,
                targetTab = TAB_STORYBOARD,
                episodeId = firstHighRiskEpisodeId,
                shotId = firstHighRiskShotId,
                title = "检测到 ${qualityRisk.highRiskPromptCount} 处高危过审提示词",
                detail = "$epLabel 存在云端高危拦截词，建议先执行提示词安全改写再提交渲染",
                actionLabel = "过审改写"
            )
        }

        // Missing character reference assets -> Tab 1 (Assets)
        val missingRefCharacters = characters.filter { it.referenceImageUrl.isBlank() }
        if (missingRefCharacters.isNotEmpty()) {
            val previewNames = missingRefCharacters.take(3).joinToString("、") { it.name.ifBlank { "未命名角色" } }
            val suffix = if (missingRefCharacters.size > 3) " 等 ${missingRefCharacters.size} 位角色" else ""
            val severity = if (funnel.totalShots > 0 && funnel.readyCharacters == 0) {
                ProducerBlockerSeverity.BLOCKER
            } else {
                ProducerBlockerSeverity.WARNING
            }
            items += ProducerBlockerItem(
                id = "missing_character_refs",
                severity = severity,
                targetTab = TAB_ASSETS,
                episodeId = null,
                shotId = null,
                title = "${missingRefCharacters.size} 位角色缺少参考定妆图",
                detail = "${previewNames}${suffix}尚未生成参考图，可能导致跨镜头人脸漂移",
                actionLabel = "补齐角色"
            )
        }

        // Missing scene reference assets -> Tab 1 (Assets)
        val missingRefScenes = scenes.filter { it.referenceImageUrl.isBlank() && it.localImagePath.isBlank() }
        if (missingRefScenes.isNotEmpty()) {
            val previewNames = missingRefScenes.take(3).joinToString("、") { it.name.ifBlank { "未命名场景" } }
            items += ProducerBlockerItem(
                id = "missing_scene_refs",
                severity = ProducerBlockerSeverity.WARNING,
                targetTab = TAB_ASSETS,
                episodeId = null,
                shotId = null,
                title = "${missingRefScenes.size} 个场景缺少参考底图",
                detail = "$previewNames 暂无场景锚点图，建议补全以稳固空间与光影一致性",
                actionLabel = "补齐场景"
            )
        }

        // Unadapted episodes -> Tab 0 (Script)
        val unadaptedEpisodes = episodes.filter { ep -> shotsByEpisode[ep.id].orEmpty().isEmpty() }
        if (unadaptedEpisodes.isNotEmpty()) {
            val firstUnadapted = unadaptedEpisodes.first()
            val severity = if (funnel.totalShots == 0) {
                ProducerBlockerSeverity.BLOCKER
            } else {
                ProducerBlockerSeverity.WARNING
            }
            items += ProducerBlockerItem(
                id = "unadapted_episodes",
                severity = severity,
                targetTab = TAB_SCRIPT,
                episodeId = firstUnadapted.id,
                shotId = null,
                title = "${unadaptedEpisodes.size} 个章节尚未拆镜改编",
                detail = "下一待拆镜章节：第${firstUnadapted.episodeNumber}集《${firstUnadapted.title}》",
                actionLabel = "去拆镜"
            )
        }

        // Open review notes -> Tab 2 (Storyboard)
        if (openNotes.isNotEmpty()) {
            val (epKey, firstNote) = openNotes.first()
            val targetEpId = firstNote.episodeId.ifBlank { epKey }
            val epLabel = episodeById[targetEpId]?.let { "第${it.episodeNumber}集" } ?: "分镜表"
            items += ProducerBlockerItem(
                id = "open_review_notes",
                severity = ProducerBlockerSeverity.WARNING,
                targetTab = TAB_STORYBOARD,
                episodeId = targetEpId,
                shotId = firstNote.shotId.takeIf { it.isNotBlank() },
                title = "${qualityRisk.openReviewNoteCount} 条审片批注未解决",
                detail = "$epLabel [${firstNote.tag.label}] ${firstNote.comment.take(40)}",
                actionLabel = "处理批注"
            )
        }

        // Low pacing episodes -> Tab 2 (Storyboard)
        if (qualityRisk.lowPacingEpisodeIds.isNotEmpty()) {
            val firstLowEpId = qualityRisk.lowPacingEpisodeIds.first()
            val epLabel = episodeById[firstLowEpId]?.let { "第${it.episodeNumber}集《${it.title}》" } ?: "部分章节"
            items += ProducerBlockerItem(
                id = "low_pacing_episodes",
                severity = ProducerBlockerSeverity.WARNING,
                targetTab = TAB_STORYBOARD,
                episodeId = firstLowEpId,
                shotId = null,
                title = "${qualityRisk.lowPacingEpisodeIds.size} 个章节镜头节奏偏单调",
                detail = "$epLabel 节奏评分低于 $LOW_PACING_SCORE_THRESHOLD（项目均分 ${qualityRisk.averagePacingScore}），建议一键优化景别与运镜",
                actionLabel = "优化节奏"
            )
        }

        // Medium-risk prompts -> Tab 2 (Storyboard)
        if (qualityRisk.mediumRiskPromptCount > 0) {
            items += ProducerBlockerItem(
                id = "medium_risk_prompts",
                severity = ProducerBlockerSeverity.INFO,
                targetTab = TAB_STORYBOARD,
                episodeId = firstMediumRiskEpisodeId,
                shotId = firstMediumRiskShotId,
                title = "${qualityRisk.mediumRiskPromptCount} 处中危提示词建议润色",
                detail = "存在潜在敏感或超长提示词，建议在批量生成前顺手润色",
                actionLabel = "检查提示词"
            )
        }

        // Episodes ready to assemble & export -> Tab 3 (Assemble)
        val readyToExport = episodes.filter { ep ->
            val epShots = shotsByEpisode[ep.id].orEmpty()
            ep.exportedVideoPath.isBlank() &&
                epShots.isNotEmpty() &&
                epShots.all { it.status == ShotStatus.COMPLETED && it.localVideoPath.isNotBlank() }
        }
        if (readyToExport.isNotEmpty()) {
            val firstReady = readyToExport.first()
            items += ProducerBlockerItem(
                id = "ready_to_export_episodes",
                severity = ProducerBlockerSeverity.INFO,
                targetTab = TAB_ASSEMBLE,
                episodeId = firstReady.id,
                shotId = null,
                title = "${readyToExport.size} 个章节已就绪待合成成片",
                detail = "第${firstReady.episodeNumber}集《${firstReady.title}》全部分镜已成片，可直接合成交付 MP4",
                actionLabel = "去合成"
            )
        }

        return items.sortedWith(compareBy<ProducerBlockerItem> { it.severity.sortOrder })
    }

    private fun resolveProjectActualSpend(
        projectId: String,
        summary: ActualCostLedgerSummary?
    ): Pair<Double, Int> {
        if (summary == null) return 0.0 to 0
        if (summary.byProject.isNotEmpty()) {
            val matched = summary.byProject.firstOrNull { it.key == projectId }
            return if (matched != null) {
                matched.amountCny to matched.rejectedCount
            } else {
                0.0 to 0
            }
        }
        return summary.totalAmountCny to summary.rejectedCount
    }

    private fun epOrder(episodeId: String, episodes: List<Episode>): Int {
        val idx = episodes.indexOfFirst { it.id == episodeId }
        return if (idx >= 0) idx else Int.MAX_VALUE
    }

    private fun roundCny(value: Double): Double =
        if (!value.isFinite()) 0.0 else round(value * 100.0) / 100.0

    private fun formatCny(value: Double): String =
        String.format(Locale.US, "%.2f", value)
}

private fun safeRatio(numerator: Int, denominator: Int): Float =
    if (denominator <= 0) 0f else (numerator.toFloat() / denominator.toFloat()).coerceIn(0f, 1f)
