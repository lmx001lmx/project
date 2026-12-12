package com.huangguo.drama.domain

import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.LedgerGroupSummary
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave10ProducerDashboardTest {

    private fun sampleProject(id: String = "proj_dash_1"): DramaProject = DramaProject(
        id = id,
        title = "长夜破晓",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "悬疑探案短剧测试项目"
    )

    @Test
    fun sixStageFunnelMathComputesAllStagesAndFailedShotsCorrectly() {
        val project = sampleProject()
        val episodes = listOf(
            Episode(
                id = "ep_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第一章 雨夜归来",
                synopsis = "开篇",
                exportedVideoPath = "/tmp/ep_1.mp4"
            ),
            Episode(
                id = "ep_2",
                projectId = project.id,
                episodeNumber = 2,
                title = "第二章 密室对峙",
                synopsis = "对峙",
                exportedVideoPath = ""
            ),
            Episode(
                id = "ep_3",
                projectId = project.id,
                episodeNumber = 3,
                title = "第三章 尚未拆镜",
                synopsis = "待改编",
                exportedVideoPath = ""
            )
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_1",
                projectId = project.id,
                name = "林深",
                roleTag = "男主",
                appearancePrompt = "黑衣青年",
                wardrobePrompt = "玄色长袍",
                referenceImageUrl = "https://cdn.example.com/char_1.png"
            ),
            CharacterAsset(
                id = "char_2",
                projectId = project.id,
                name = "苏晚",
                roleTag = "女主",
                appearancePrompt = "红衣女子",
                wardrobePrompt = "素白长裙",
                referenceImageUrl = "https://cdn.example.com/char_2.png"
            ),
            CharacterAsset(
                id = "char_3",
                projectId = project.id,
                name = "顾沉",
                roleTag = "反派",
                appearancePrompt = "灰袍男子",
                wardrobePrompt = "暗纹锦衣",
                referenceImageUrl = ""
            )
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = "ep_1",
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.CU,
                cameraMovement = CameraMovement.PUSH_IN,
                visualPrompt = "烛火摇曳下的青年近景",
                dialogue = "今晚必须查明真相。",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED,
                localVideoPath = "/tmp/s1.mp4",
                localAudioPath = "/tmp/s1.wav",
                lipSyncedVideoPath = "/tmp/s1_lip.mp4"
            ),
            StoryboardShot(
                id = "shot_2",
                episodeId = "ep_1",
                projectId = project.id,
                shotIndex = 2,
                scale = ShotScale.MS,
                cameraMovement = CameraMovement.PULL_OUT,
                visualPrompt = "大堂中景，两人对峙",
                dialogue = "你确定账本在这里？",
                durationSeconds = 4,
                status = ShotStatus.COMPLETED,
                localVideoPath = "/tmp/s2.mp4",
                localAudioPath = "/tmp/s2.wav",
                lipSyncedVideoPath = ""
            ),
            StoryboardShot(
                id = "shot_3",
                episodeId = "ep_2",
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.ORBIT,
                visualPrompt = "古镇长街全景，细雨朦胧",
                dialogue = "",
                narration = "夜色渐深，雨声未歇。",
                durationSeconds = 6,
                status = ShotStatus.DRAFT,
                localVideoPath = "",
                localAudioPath = ""
            ),
            StoryboardShot(
                id = "shot_4",
                episodeId = "ep_2",
                projectId = project.id,
                shotIndex = 2,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.FIXED,
                visualPrompt = "门廊剪影与灯笼晃动",
                dialogue = "",
                narration = "",
                durationSeconds = 3,
                status = ShotStatus.FAILED,
                errorMessage = "云端超时"
            )
        )

        val report = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = episodes,
            shots = shots,
            characters = characters,
            scenes = emptyList()
        )

        val f = report.funnel
        assertEquals(2, f.scriptAdaptedEpisodes)
        assertEquals(3, f.totalEpisodes)
        assertEquals(2, f.readyCharacters)
        assertEquals(3, f.totalCharacters)
        assertEquals(2, f.completedVideoShots)
        assertEquals(4, f.totalShots)
        assertEquals(1, f.failedVideoShots)
        assertEquals(2, f.voicedShots)
        assertEquals(3, f.speechShots)
        assertEquals(1, f.lipSyncedShots)
        assertEquals(2, f.eligibleLipSyncShots)
        assertEquals(1, f.exportedEpisodes)

        assertEquals(2f / 3f, f.scriptAdaptationRatio, 0.001f)
        assertEquals(2f / 3f, f.characterReadyRatio, 0.001f)
        assertEquals(0.5f, f.videoCompletionRatio, 0.001f)
        assertEquals(2f / 3f, f.voiceCompletionRatio, 0.001f)
        assertEquals(0.5f, f.lipSyncCompletionRatio, 0.001f)
        assertEquals(1f / 3f, f.exportCompletionRatio, 0.001f)
    }

    @Test
    fun budgetBurndownComputesEacBurnRatioOverrunAndProjectIsolation() {
        val project = sampleProject("proj_budget")
        val ledger = ActualCostLedgerSummary(
            entryCount = 20,
            succeededCount = 15,
            rejectedCount = 12,
            totalAmountCny = 1064.0,
            totalDurationSeconds = 120,
            firstTimestamp = 1000L,
            lastTimestamp = 2000L,
            byProject = listOf(
                LedgerGroupSummary(
                    key = "proj_budget",
                    label = "长夜破晓",
                    entryCount = 10,
                    succeededCount = 7,
                    rejectedCount = 3,
                    amountCny = 65.0,
                    durationSeconds = 40
                ),
                LedgerGroupSummary(
                    key = "proj_other",
                    label = "其他项目",
                    entryCount = 10,
                    succeededCount = 8,
                    rejectedCount = 9,
                    amountCny = 999.0,
                    durationSeconds = 80
                )
            ),
            byEpisode = emptyList(),
            byProvider = emptyList(),
            recentEntries = emptyList()
        )
        val remainingEstimate = ProductionCostEstimate(
            episodeCount = 2,
            shotCount = 10,
            pendingVideoShots = 6,
            totalVideoSeconds = 30,
            estimatedImageCalls = 4,
            estimatedTtsChars = 200,
            estimatedLipSyncShots = 2,
            estimatedDurationSeconds = 90,
            estimatedCostCny = 55.0,
            providerLabel = "Seedance",
            breakdown = emptyList()
        )

        val hardStopReport = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = emptyList(),
            shots = emptyList(),
            characters = emptyList(),
            scenes = emptyList(),
            actualCostSummary = ledger,
            bookCostEstimate = remainingEstimate,
            governanceConfig = CostGovernanceConfig(
                projectBudgetCapCny = 100.0,
                warningThresholdPercent = 80,
                hardStopEnabled = true
            )
        )

        assertEquals(65.0, hardStopReport.budget.actualSpentCny, 0.001)
        assertEquals(55.0, hardStopReport.budget.remainingEstimatedCny, 0.001)
        assertEquals(120.0, hardStopReport.budget.projectedTotalCny, 0.001)
        assertEquals(100.0, hardStopReport.budget.projectBudgetCapCny, 0.001)
        assertEquals(0.65f, hardStopReport.budget.burnRatio, 0.001f)
        assertEquals(20.0, hardStopReport.budget.projectedOverrunCny, 0.001)
        assertEquals(3, hardStopReport.budget.rejectedCount)
        assertTrue(hardStopReport.budget.isOverBudgetProjected)
        assertFalse(hardStopReport.budget.isCapExceeded)

        val budgetBlocker = hardStopReport.blockers.firstOrNull { it.id == "budget_projected_overrun" }
        assertNotNull(budgetBlocker)
        assertEquals(ProducerBlockerSeverity.BLOCKER, budgetBlocker?.severity)
        assertEquals(ProjectProducerDashboardAnalyzer.TAB_ASSEMBLE, budgetBlocker?.targetTab)

        val softWarnReport = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = emptyList(),
            shots = emptyList(),
            characters = emptyList(),
            scenes = emptyList(),
            actualCostSummary = ledger,
            bookCostEstimate = remainingEstimate,
            governanceConfig = CostGovernanceConfig(
                projectBudgetCapCny = 100.0,
                warningThresholdPercent = 80,
                hardStopEnabled = false
            )
        )
        val softBlocker = softWarnReport.blockers.firstOrNull { it.id == "budget_projected_overrun" }
        assertEquals(ProducerBlockerSeverity.WARNING, softBlocker?.severity)
    }

    @Test
    fun qualityRiskScanAndBlockerSortingCoverAllFourTargetTabs() {
        val project = sampleProject("proj_risks")
        val episodes = listOf(
            Episode(
                id = "ep_ready",
                projectId = project.id,
                episodeNumber = 1,
                title = "第一章 已就绪待合成",
                synopsis = "全镜完成但未导出",
                exportedVideoPath = ""
            ),
            Episode(
                id = "ep_risky",
                projectId = project.id,
                episodeNumber = 2,
                title = "第二章 高危与失败",
                synopsis = "存在高危提示词和失败镜",
                exportedVideoPath = ""
            ),
            Episode(
                id = "ep_unadapted",
                projectId = project.id,
                episodeNumber = 3,
                title = "第三章 待拆镜",
                synopsis = "暂无分镜",
                exportedVideoPath = ""
            )
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_ready",
                projectId = project.id,
                name = "主角A",
                roleTag = "男主",
                appearancePrompt = "短发青年",
                wardrobePrompt = "黑色风衣",
                referenceImageUrl = "https://cdn.example.com/a.png"
            ),
            CharacterAsset(
                id = "char_missing",
                projectId = project.id,
                name = "配角B",
                roleTag = "配角",
                appearancePrompt = "长发女子",
                wardrobePrompt = "青色长裙",
                referenceImageUrl = ""
            )
        )
        val scenes = listOf(
            SceneAsset(
                id = "scene_missing",
                projectId = project.id,
                name = "古宅大堂",
                environmentPrompt = "阴雨夜古宅",
                referenceImageUrl = "",
                localImagePath = ""
            )
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_ready_1",
                episodeId = "ep_ready",
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.PULL_OUT,
                visualPrompt = "清晨阳光洒在青石长街全景",
                dialogue = "",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED,
                localVideoPath = "/tmp/ready_1.mp4"
            ),
            StoryboardShot(
                id = "shot_risky_1",
                episodeId = "ep_risky",
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.CU,
                cameraMovement = CameraMovement.PUSH_IN,
                visualPrompt = "战场特写，鲜血四溅，血肉模糊的恐怖画面",
                dialogue = "快撤退！",
                durationSeconds = 5,
                status = ShotStatus.FAILED,
                errorMessage = "审核拦截"
            )
        )
        val reviewNotesByEpisode = mapOf(
            "ep_risky" to listOf(
                ShotReviewNote(
                    id = "note_foreign", shotId = "shot_risky_1", episodeId = "ep_risky",
                    projectId = "other", comment = "来自另一项目的同名章节"
                ),
                ShotReviewNote(
                    id = "note_open",
                    shotId = "shot_risky_1",
                    episodeId = "ep_risky",
                    projectId = project.id,
                    tagId = ReviewIssueTag.ARTIFACT.id,
                    comment = "画面边缘穿帮需重绘",
                    resolved = false
                ),
                ShotReviewNote(
                    id = "note_done",
                    shotId = "shot_ready_1",
                    episodeId = "ep_ready",
                    projectId = project.id,
                    tagId = ReviewIssueTag.PACING.id,
                    comment = "已修复节奏",
                    resolved = true
                )
            )
        )

        val report = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = episodes,
            shots = shots,
            characters = characters,
            scenes = scenes,
            reviewNotesByEpisode = reviewNotesByEpisode
        )

        assertTrue(report.qualityRisk.highRiskPromptCount >= 2)
        assertEquals(1, report.qualityRisk.openReviewNoteCount)
        assertTrue(report.blockers.isNotEmpty())

        // Verify strict non-decreasing severity sort order: BLOCKER -> WARNING -> INFO
        val sortOrders = report.blockers.map { it.severity.sortOrder }
        assertEquals(sortOrders.sorted(), sortOrders)
        assertEquals(ProducerBlockerSeverity.BLOCKER, report.blockers.first().severity)
        assertEquals(ProducerBlockerSeverity.INFO, report.blockers.last().severity)

        // Verify routing covers all 4 Studio tabs (0=Script, 1=Assets, 2=Storyboard, 3=Assemble)
        val routedTabs = report.blockers.map { it.targetTab }.toSet()
        assertTrue(ProjectProducerDashboardAnalyzer.TAB_SCRIPT in routedTabs)
        assertTrue(ProjectProducerDashboardAnalyzer.TAB_ASSETS in routedTabs)
        assertTrue(ProjectProducerDashboardAnalyzer.TAB_STORYBOARD in routedTabs)
        assertTrue(ProjectProducerDashboardAnalyzer.TAB_ASSEMBLE in routedTabs)

        val highRiskBlocker = report.blockers.first { it.id == "high_risk_prompts" }
        assertEquals("ep_risky", highRiskBlocker.episodeId)
        assertEquals("shot_risky_1", highRiskBlocker.shotId)
        assertEquals(ProjectProducerDashboardAnalyzer.TAB_STORYBOARD, highRiskBlocker.targetTab)
    }

    @Test
    fun monotonousEpisodeFlagsLowPacingAndHealthyProjectHasNoBlockers() {
        val project = sampleProject("proj_pacing")
        val epMonotonous = Episode(
            id = "ep_mono",
            projectId = project.id,
            episodeNumber = 1,
            title = "单调测试集",
            synopsis = "连续相同景别运镜与时长"
        )
        val monoShots = (1..5).map { idx ->
            StoryboardShot(
                id = "mono_$idx",
                episodeId = epMonotonous.id,
                projectId = project.id,
                shotIndex = idx,
                scale = ShotScale.MS,
                cameraMovement = CameraMovement.FIXED,
                visualPrompt = "室内对话中景 #$idx",
                dialogue = "台词 $idx",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED,
                localVideoPath = "/tmp/mono_$idx.mp4"
            )
        }

        val monoReport = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = listOf(epMonotonous),
            shots = monoShots,
            characters = emptyList(),
            scenes = emptyList()
        )
        assertTrue("ep_mono" in monoReport.qualityRisk.lowPacingEpisodeIds)
        assertTrue(monoReport.qualityRisk.averagePacingScore < ProjectProducerDashboardAnalyzer.LOW_PACING_SCORE_THRESHOLD)
        assertTrue(monoReport.blockers.any { it.id == "low_pacing_episodes" && it.targetTab == ProjectProducerDashboardAnalyzer.TAB_STORYBOARD })

        // Healthy, fully completed & exported project -> zero blockers
        val healthyEp = Episode(
            id = "ep_clean",
            projectId = project.id,
            episodeNumber = 1,
            title = "圆满收官",
            synopsis = "全流程交付完成",
            exportedVideoPath = "/tmp/ep_clean.mp4"
        )
        val healthyChars = listOf(
            CharacterAsset(
                id = "c_ok",
                projectId = project.id,
                name = "主角",
                roleTag = "男主",
                appearancePrompt = "清朗青年",
                wardrobePrompt = "素雅长衫",
                referenceImageUrl = "https://cdn.example.com/c_ok.png"
            )
        )
        val healthyScenes = listOf(
            SceneAsset(
                id = "sc_ok",
                projectId = project.id,
                name = "庭院",
                environmentPrompt = "晨雾庭院",
                referenceImageUrl = "https://cdn.example.com/sc_ok.png"
            )
        )
        val healthyShots = listOf(
            StoryboardShot(
                id = "h1",
                episodeId = healthyEp.id,
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.PULL_OUT,
                visualPrompt = "晨雾庭院远景",
                dialogue = "",
                durationSeconds = 4,
                status = ShotStatus.COMPLETED,
                localVideoPath = "/tmp/h1.mp4"
            ),
            StoryboardShot(
                id = "h2",
                episodeId = healthyEp.id,
                projectId = project.id,
                shotIndex = 2,
                scale = ShotScale.CU,
                cameraMovement = CameraMovement.PUSH_IN,
                visualPrompt = "主角微笑特写",
                dialogue = "一切尘埃落定了。",
                durationSeconds = 6,
                status = ShotStatus.COMPLETED,
                localVideoPath = "/tmp/h2.mp4",
                localAudioPath = "/tmp/h2.wav",
                lipSyncedVideoPath = "/tmp/h2_lip.mp4"
            )
        )

        val healthyReport = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = listOf(healthyEp),
            shots = healthyShots,
            characters = healthyChars,
            scenes = healthyScenes,
            governanceConfig = CostGovernanceConfig(projectBudgetCapCny = 200.0)
        )
        assertTrue(healthyReport.blockers.isEmpty())
        assertEquals(1.0f, healthyReport.funnel.overallProgressRatio, 0.001f)
        assertEquals(0, healthyReport.qualityRisk.highRiskPromptCount)
        assertEquals(0, healthyReport.qualityRisk.openReviewNoteCount)
    }
}
