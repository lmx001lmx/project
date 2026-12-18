package com.huangguo.drama.domain

import com.huangguo.drama.data.ActualCostLedgerAnalyzer
import com.huangguo.drama.data.BUDGET_CARRY
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.ProjectLedgerTotals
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
        logline = "悬疑探案漫画测试项目"
    )

    @Test
    fun fourStageFunnelCountsCompletedAndFailedPanels() {
        val project = sampleProject()
        val episodes = listOf(
            Episode(
                id = "ep_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第一章 雨夜归来",
                exportedComicPath = "/tmp/ep_1.png",
                synopsis = "开篇"
            ),
            Episode(
                id = "ep_2",
                projectId = project.id,
                episodeNumber = 2,
                title = "第二章 密室对峙",
                synopsis = "对峙"
            ),
            Episode(
                id = "ep_3",
                projectId = project.id,
                episodeNumber = 3,
                title = "第三章 尚未拆镜",
                synopsis = "待改编"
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
                visualPrompt = "烛火摇曳下的青年近景",
                dialogue = "今晚必须查明真相。",
                keyframeLocalPath = "/tmp/shot_1.png",
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "shot_2",
                episodeId = "ep_1",
                projectId = project.id,
                shotIndex = 2,
                scale = ShotScale.MS,
                visualPrompt = "大堂中景，两人对峙",
                dialogue = "你确定账本在这里？",
                keyframeLocalPath = "/tmp/shot_2.png",
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "shot_3",
                episodeId = "ep_2",
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.WS,
                visualPrompt = "古镇长街全景，细雨朦胧",
                dialogue = "",
                narration = "夜色渐深，雨声未歇。",
                status = ShotStatus.DRAFT
            ),
            StoryboardShot(
                id = "shot_4",
                episodeId = "ep_2",
                projectId = project.id,
                shotIndex = 2,
                scale = ShotScale.WS,
                visualPrompt = "门廊剪影与灯笼晃动",
                dialogue = "",
                narration = "",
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
        assertEquals(2, f.completedPanels)
        assertEquals(4, f.totalPanels)
        assertEquals(1, f.failedPanels)
        assertEquals(1, f.exportedEpisodes)

        assertEquals(2f / 3f, f.scriptAdaptationRatio, 0.001f)
        assertEquals(2f / 3f, f.characterReadyRatio, 0.001f)
        assertEquals(0.5f, f.panelCompletionRatio, 0.001f)
        assertEquals(1f / 3f, f.exportCompletionRatio, 0.001f)
        assertEquals(13f / 24f, f.overallProgressRatio, 0.001f)
    }

    @Test
    fun comicProgressUsesCurrentChaptersAndRoutesPendingWorkToComicStudio() {
        val report = ProjectProducerDashboardAnalyzer.analyze(
            project = sampleProject(),
            episodes = emptyList(),
            shots = emptyList(),
            characters = emptyList(),
            scenes = emptyList(),
            comics = ComicProductionStats(
                chapters = 2, storyboarded = 2, panels = 8, ready = 6, failed = 1,
                candidates = 2, exported = 1, remaining = 1, imageCalls = 2, costCny = 0.4
            )
        )
        val funnel = report.funnel
        assertEquals(8, funnel.totalPanels)
        assertEquals(6, funnel.completedPanels)
        assertEquals(1, funnel.failedPanels)
        assertEquals(1, funnel.exportedEpisodes)
        assertEquals(0.75f, funnel.panelCompletionRatio, 0.001f)
        assertEquals(0.75f, funnel.overallProgressRatio, 0.001f)
        val item = report.blockers.single()
        assertEquals("comic_production", item.id)
        assertEquals(ProjectProducerDashboardAnalyzer.TAB_ASSEMBLE, item.targetTab)
    }

    @Test
    fun projectCostsIncludeCarryAndRemainingWorkWithoutChangingBlockers() {
        val project = sampleProject("proj_budget")
        val carry = ActualCostLedgerEntry(
            id = "carry", timestamp = 1000L, projectId = project.id, shotId = "",
            providerId = "", providerName = "", modelName = "", action = BUDGET_CARRY, amountCny = 60.0
        )
        val payment = carry.copy(id = "new", action = "COMIC_REDRAW", amountCny = 5.0)
        val entries = listOf(carry, payment, payment.copy(id = "other", projectId = "proj_other", amountCny = 999.0)) +
            listOf("REJECTED", "NOT_CHARGED", "FAILED").map { payment.copy(id = it, amountCny = 0.0, outcome = it) }
        val ledger = ActualCostLedgerAnalyzer.projectTotals(entries, project.id)
        val remainingEstimate = ProductionCostEstimate(
            totalShots = 10,
            pendingPanelShots = 6,
            estimatedImageCalls = 4,
            imageCostCny = 55.0,
            totalCostCny = 55.0,
            estimatedSeconds = 90,
            remainingEpisodes = 2
        )

        fun dashboard(costs: ProjectLedgerTotals) = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = emptyList(),
            shots = emptyList(),
            characters = emptyList(),
            scenes = emptyList(),
            projectCosts = costs,
            bookCostEstimate = remainingEstimate
        )

        val report = dashboard(ledger)
        assertEquals(65.0, report.budget.actualSpentCny, 0.001)
        assertEquals(55.0, report.budget.remainingEstimatedCny, 0.001)
        assertEquals(120.0, report.budget.projectedTotalCny, 0.001)
        assertEquals(3, report.budget.rejectedCount)
        assertFalse(report.blockers.any { it.id.startsWith("budget") })
        assertEquals(dashboard(ProjectLedgerTotals()).blockers, report.blockers)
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
                synopsis = "全镜完成但未导出"
            ),
            Episode(
                id = "ep_risky",
                projectId = project.id,
                episodeNumber = 2,
                title = "第二章 超长提示词与失败",
                synopsis = "存在超长提示词和失败镜"
            ),
            Episode(
                id = "ep_unadapted",
                projectId = project.id,
                episodeNumber = 3,
                title = "第三章 待拆镜",
                synopsis = "暂无分镜"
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
                visualPrompt = "清晨阳光洒在青石长街全景",
                dialogue = "",
                keyframeLocalPath = "/tmp/shot_ready_1.png",
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "shot_risky_1",
                episodeId = "ep_risky",
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.CU,
                visualPrompt = "战场特写，鲜血四溅，血肉模糊的恐怖画面".repeat(50),
                dialogue = "快撤退！",
                status = ShotStatus.FAILED,
                errorMessage = "云端超时"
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
                    tagId = ReviewIssueTag.COMPOSITION.id,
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

        assertEquals(0, report.qualityRisk.highRiskPromptCount)
        assertEquals(1, report.qualityRisk.mediumRiskPromptCount)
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

        assertFalse(report.blockers.any { it.id == "high_risk_prompts" })
        val lengthNotice = report.blockers.first { it.id == "medium_risk_prompts" }
        assertEquals("ep_risky", lengthNotice.episodeId)
        assertEquals("shot_risky_1", lengthNotice.shotId)
        assertEquals(ProjectProducerDashboardAnalyzer.TAB_STORYBOARD, lengthNotice.targetTab)
        assertEquals(ProducerBlockerSeverity.INFO, lengthNotice.severity)
    }

    @Test
    fun promptContentDoesNotCreateQualityRisksOrBlockers() {
        val prompt = "斩首、喷血、尸体，迪士尼风格的宫崎骏画面，全裸和钢铁侠元素。"
        val project = sampleProject("proj_content").copy(storyBibleNotes = prompt)
        val episode = Episode(
            id = "ep_content",
            projectId = project.id,
            episodeNumber = 1,
            title = "内容原样保留",
            synopsis = prompt
        )
        val shot = StoryboardShot(
            id = "shot_content",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = prompt,
            dialogue = ""
        )

        val report = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = listOf(episode),
            shots = listOf(shot),
            characters = listOf(
                CharacterAsset(
                    id = "char_content",
                    projectId = project.id,
                    name = "角色",
                    roleTag = "主角",
                    appearancePrompt = prompt,
                    wardrobePrompt = prompt
                )
            ),
            scenes = listOf(
                SceneAsset(
                    id = "scene_content",
                    projectId = project.id,
                    name = "场景",
                    environmentPrompt = prompt
                )
            )
        )

        assertEquals(0, report.qualityRisk.highRiskPromptCount)
        assertEquals(0, report.qualityRisk.mediumRiskPromptCount)
        assertFalse(report.blockers.any { it.id == "high_risk_prompts" || it.id == "medium_risk_prompts" })
        assertEquals(prompt, shot.visualPrompt)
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
                visualPrompt = "室内对话中景 #$idx",
                dialogue = "台词 $idx",
                status = ShotStatus.COMPLETED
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
            exportedComicPath = "/tmp/healthy.png"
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
                visualPrompt = "晨雾庭院远景",
                dialogue = "",
                keyframeLocalPath = "/tmp/h1.png",
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "h2",
                episodeId = healthyEp.id,
                projectId = project.id,
                shotIndex = 2,
                scale = ShotScale.CU,
                visualPrompt = "主角微笑特写",
                dialogue = "一切尘埃落定了。",
                keyframeLocalPath = "/tmp/h2.png",
                status = ShotStatus.COMPLETED
            )
        )

        val healthyReport = ProjectProducerDashboardAnalyzer.analyze(
            project = project,
            episodes = listOf(healthyEp),
            shots = healthyShots,
            characters = healthyChars,
            scenes = healthyScenes
        )
        assertTrue(healthyReport.blockers.isEmpty())
        assertEquals(1.0f, healthyReport.funnel.overallProgressRatio, 0.001f)
        assertEquals(0, healthyReport.qualityRisk.highRiskPromptCount)
        assertEquals(0, healthyReport.qualityRisk.openReviewNoteCount)
    }
}
