package com.huangguo.drama.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.filterToOne
import com.huangguo.drama.TopTab
import com.huangguo.drama.mainTabs
import com.huangguo.drama.buildPlayerRoute
import com.huangguo.drama.buildStudioRoute
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.VisualTimelineCard
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class WorkbenchPureModeAndQueueTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun generationQueueScreenShowsKpisFiltersFailedLogsAndTriggersCallbacks() {
        val activeTasks = listOf(
            QueueTaskItem(
                id = "work-run-1",
                title = "全自动出片 · 第1集 暴雨夜觉醒",
                stateLabel = "执行中 · 生成视频",
                progressPercent = 64,
                isRunning = true
            ),
            QueueTaskItem(
                id = "work-done-2",
                title = "批量分镜生成 · 第2集 豪门反转",
                stateLabel = "已完成",
                progressPercent = 100,
                isRunning = false
            )
        )
        val logs = listOf(
            TaskLogEntry(
                id = "log_ok_1",
                timestamp = 1_700_000_001_000L,
                providerName = "Seedance",
                shotId = "shot_1",
                action = "SUBMIT",
                httpCode = 200,
                success = true,
                message = "分镜1云端任务提交成功"
            ),
            TaskLogEntry(
                id = "log_ok_2",
                timestamp = 1_700_000_002_000L,
                providerName = "可灵AI",
                shotId = "shot_2",
                action = "DOWNLOAD",
                httpCode = 200,
                success = true,
                message = "分镜2成片下载完成"
            ),
            TaskLogEntry(
                id = "log_fail_1",
                timestamp = 1_700_000_003_000L,
                providerName = "海螺AI",
                shotId = "shot_3",
                action = "POLL",
                httpCode = 429,
                success = false,
                message = "触发限流，请稍后重试",
                rawSnippet = "rate_limit_exceeded"
            )
        )
        val projects = listOf(
            DramaProject(
                id = "proj_q1",
                title = "逆袭天尊",
                genre = DramaGenre.GOD_OF_WAR,
                logline = "暴雨夜觉醒"
            )
        )

        var cancelledTaskId: String? = null
        var openedProjectId: String? = null
        var modelHubClicked = false
        var workbenchClicked = false

        composeRule.setContent {
            HuangguoTheme {
                GenerationQueueScreen(
                    activeTasks = activeTasks,
                    taskLogs = logs,
                    projects = projects,
                    onCancelTask = { cancelledTaskId = it },
                    onOpenProject = { openedProjectId = it },
                    onGoToModelHub = { modelHubClicked = true },
                    onGoToWorkbench = { workbenchClicked = true }
                )
            }
        }

        // Verify KPI cards (进行中=1, 成功调用=2, 失败调用=1)
        composeRule.onNodeWithText("全局生成队列").assertIsDisplayed()
        composeRule.onNodeWithText("进行中").assertIsDisplayed()
        composeRule.onNodeWithText("成功调用").assertIsDisplayed()
        composeRule.onNodeWithText("失败调用").assertIsDisplayed()
        composeRule.onNodeWithText("2").assertIsDisplayed()

        // Verify cancel callback on running task
        composeRule.onNodeWithText("全自动出片 · 第1集 暴雨夜觉醒").assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()
        assertEquals("work-run-1", cancelledTaskId)

        // Verify quick navigation buttons
        composeRule.onNodeWithText("前往模型体检").performClick()
        assertTrue(modelHubClicked)
        composeRule.onNodeWithText("返回工作台").performClick()
        assertTrue(workbenchClicked)

        // Verify quick project shortcut
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("逆袭天尊"))
        composeRule.onNodeWithText("逆袭天尊").performScrollTo().performClick()
        assertEquals("proj_q1", openedProjectId)

        // Filter logs to 失败 only
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("失败"))
        composeRule.onNodeWithText("失败").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("触发限流，请稍后重试"))
        composeRule.onNodeWithText("触发限流，请稍后重试").assertIsDisplayed()
        composeRule.onNodeWithText("分镜1云端任务提交成功").assertDoesNotExist()
        composeRule.onNodeWithText("分镜2成片下载完成").assertDoesNotExist()
    }

    @Test
    fun workbenchProjectsScreenDisplaysPureWorkbenchTitleAndImportBackupButton() {
        val projects = listOf(
            DramaProject(
                id = "p_wb_1",
                title = "黑莲花重生",
                genre = DramaGenre.DOMINEERING_CEO,
                logline = "豪门千金绝地反击"
            ),
            DramaProject(
                id = "p_wb_2",
                title = "仙尊归来",
                genre = DramaGenre.AI_COMIC,
                logline = "一剑开天门"
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                WorkbenchProjectsScreen(
                    projects = projects,
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    onOpenProject = {},
                    onCreateProject = { _, _, _, _, _ -> },
                    onDeleteProject = {},
                    onGoToModelHub = {},
                    onImportProjectBackup = { Result.success(projects.first()) }
                )
            }
        }

        composeRule.onNodeWithText("小说 AI 影视工作台").assertIsDisplayed()
        composeRule.onNodeWithText("小说影视工作台").assertIsDisplayed()
        composeRule.onNodeWithText("项目总数 2").assertIsDisplayed()
        composeRule.onNodeWithText("导入备份").assertIsDisplayed()
    }

    @Test
    fun mainNavigationIncludesDirectorOnlyWhenAvailable() {
        val tabs = mainTabs(agentEnabled = true)
        assertEquals(listOf("agent_director", "workbench", "queue", "models"), tabs.map { it.route })
        assertEquals(listOf("总导演", "工作台", "队列", "模型"), tabs.map { it.label })
        assertEquals(listOf(TopTab.WORKBENCH, TopTab.QUEUE, TopTab.MODELS), mainTabs(agentEnabled = false))

        assertFalse(tabs.any { it.label.contains("剧场") || it.label.contains("刷剧") })
        assertFalse(tabs.any { it.route == "theater" || it.route == "feed" })

        // Verify route helper functions remain intact for backward compatibility
        assertEquals("studio/p_1", buildStudioRoute("p_1"))
        assertEquals("player/d_1?episode=2", buildPlayerRoute("d_1", 2))
    }

    @Test
    fun modelHubDisplaysAiModelEngineTitleAndOmitsLegacyTheaterTabWhenEmpty() {
        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw UnsupportedOperationException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {}
                )
            }
        }

        composeRule.onNodeWithText("AI 模型引擎中心").assertIsDisplayed()
        composeRule.onNodeWithText("追剧与历史").assertDoesNotExist()
        composeRule.onNodeWithText("历史播放归档", substring = true).assertDoesNotExist()
    }

    @Test
    fun modelHubHasDedicatedImageAndHostTabAndSavesImageSize() {
        var savedImageConfig: ImageModelConfig? = null

        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw UnsupportedOperationException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {},
                    imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
                    onSaveImageConfig = { savedImageConfig = it }
                )
            }
        }

        // Top 6-engine readiness overview pill jumps straight to image generation tab
        composeRule.onNodeWithText("生图").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("生图 & 图床").assertIsDisplayed()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("分镜文生图关键帧模型 (T2I → I2V)").assertIsDisplayed()
        composeRule.onNodeWithText("Seedream/Flux (OpenAI兼容)").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1024x1792").performScrollTo().performClick()
        composeRule.onNodeWithText("保存文生图配置").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(ImageProviderType.OPENAI_COMPAT, savedImageConfig?.providerType)
        assertEquals("1024x1792", savedImageConfig?.size)
        composeRule.onNodeWithText("文生图关键帧配置已保存").assertIsDisplayed()
    }

    @Test
    fun projectStudioShowsNovelImportAspectRatioSwitchAndShotNarration() {
        val project = DramaProject(
            id = "p_novel_1",
            title = "三体：红岸往事",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "深夜雷达峰向深空发出文明回响",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio
        )
        val ep = Episode(
            id = "ep_novel_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 科学边界",
            synopsis = "大兴安岭雷达峰的深夜监听",
            sourceNovelText = "深夜的大兴安岭雷达峰上，巨大的抛物面天线缓缓转向深空。"
        )
        val shot = StoryboardShot(
            id = "shot_novel_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "16:9 宽银幕电影级实拍，雪夜雷达峰全景",
            dialogue = "不要回答！",
            narration = "那一夜，人类文明第一次向浩瀚宇宙发出了微弱的回响。"
        )
        var updatedSettings: Triple<String, String, String>? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = listOf(ep),
                    allShots = listOf(shot),
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    onBack = {},
                    onGenerateScript = { _, _, _ -> throw UnsupportedOperationException() },
                    onSaveCharacter = {},
                    onDeleteCharacter = {},
                    onSaveShot = {},
                    onDeleteShot = {},
                    onGenerateShotVideo = { Result.failure(UnsupportedOperationException()) },
                    onBatchGenerateEpisode = { 0 to 0 },
                    onAssembleEpisode = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                    onSpeakDialogue = {},
                    onGoToModelHub = {},
                    onOpenTheater = {},
                    onImportNovelFile = { _, _ -> Result.success("已导入《三体》共 12 章（45000 字）") },
                    onUpdateProjectSettings = { _, aspectRatio, narratorVoiceId, storyBibleNotes ->
                        updatedSettings = Triple(aspectRatio, narratorVoiceId, storyBibleNotes)
                    }
                )
            }
        }

        // 1. 分镜出片页：验证原著原文对照区展开与分镜旁白展示
        composeRule.onNodeWithText("原著原文对照", substring = true).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("深夜的大兴安岭雷达峰上", substring = true).assertIsDisplayed()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("那一夜，人类文明第一次向浩瀚宇宙发出了微弱的回响。"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("旁白").assertIsDisplayed()
        composeRule.onNodeWithText("那一夜，人类文明第一次向浩瀚宇宙发出了微弱的回响。").assertIsDisplayed()

        // 2. 剧本拆解页：验证整本小说导入入口与全书画幅切换
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("整本小说导入 (.txt / .md / .docx / .epub)").assertIsDisplayed()
        composeRule.onNodeWithText("导入小说文件").assertIsDisplayed()
        composeRule.onNodeWithText("16:9 电影宽屏").assertIsDisplayed()

        composeRule.onNodeWithText("2.39:1 宽银幕").performClick()
        composeRule.waitForIdle()
        assertEquals(VideoAspectRatio.CINEMA_21_9.ratio, updatedSettings?.first)
    }

    @Test
    fun projectStudioShowsFaithfulAdaptStoryBiblePreviewAndLongFilmMerge() {
        val project = DramaProject(
            id = "p_long_film_1",
            title = "三体：红岸往事",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "深夜雷达峰向深空发出文明回响",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            storyBibleNotes = "1979年大兴安岭红岸基地，胶片冷峻纪实风"
        )
        val ep1 = Episode(
            id = "ep_long_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 科学边界",
            synopsis = "大兴安岭雷达峰的深夜监听",
            exportedVideoPath = "/tmp/ep1_long.mp4",
            sourceNovelText = "叶文洁在雷达峰上凝视着深空。"
        )
        val ep2 = Episode(
            id = "ep_long_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2章 台球",
            synopsis = "物理规律的崩塌与实验异常",
            exportedVideoPath = ""
        )
        val shot = StoryboardShot(
            id = "shot_long_1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "16:9 宽银幕电影级实拍，雪夜雷达峰全景",
            dialogue = "不要回答！",
            narration = "那一夜，人类文明第一次向浩瀚宇宙发出了微弱的回响。"
        )

        var faithfulAdaptCall: Pair<String, Int>? = null
        var extractedStoryBibleProjectId: String? = null
        var updatedSettings: Triple<String, String, String>? = null
        var mergedLongFilmCall: Pair<String, List<String>>? = null
        var cleanedCacheProjectId: String? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = listOf(ep1, ep2),
                    allShots = listOf(shot),
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    onBack = {},
                    onGenerateScript = { _, _, _ -> throw UnsupportedOperationException() },
                    onSaveCharacter = {},
                    onDeleteCharacter = {},
                    onSaveShot = {},
                    onDeleteShot = {},
                    onGenerateShotVideo = { Result.failure(UnsupportedOperationException()) },
                    onBatchGenerateEpisode = { 0 to 0 },
                    onAssembleEpisode = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                    onSpeakDialogue = {},
                    onGoToModelHub = {},
                    onOpenTheater = {},
                    onUpdateProjectSettings = { _, aspectRatio, narratorVoiceId, storyBibleNotes ->
                        updatedSettings = Triple(aspectRatio, narratorVoiceId, storyBibleNotes)
                    },
                    onAdaptChapterFaithfully = { epId, targetShotCount ->
                        faithfulAdaptCall = epId to targetShotCount
                        Result.success(listOf(shot))
                    },
                    onExtractStoryBible = { projId ->
                        extractedStoryBibleProjectId = projId
                        Result.success(3 to 2)
                    },
                    onMergeChaptersToLongFilm = { projId, episodeIds ->
                        mergedLongFilmCall = projId to episodeIds
                        Result.success(File("/tmp/santi_full.mp4") to File("/tmp/santi_full.srt"))
                    },
                    onCleanupProjectCache = { projId ->
                        cleanedCacheProjectId = projId
                        Result.success(2_621_440L)
                    }
                )
            }
        }

        // 1. 剧本拆解 Tab：验证全书进度条、目标镜数选择与按原著忠实拆解本章
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("全书进度：共 2 章 · 已成片 1 章").assertIsDisplayed()
        composeRule.onNodeWithText("12镜").performClick()
        composeRule.onNodeWithText("按原著忠实拆解本章").performClick()
        composeRule.waitForIdle()
        assertEquals(ep1.id to 12, faithfulAdaptCall)
        composeRule.onNodeWithText("已按原著忠实拆解生成 1 个分镜！").assertIsDisplayed()

        // 2. 角色场景 Tab：验证全书设定圣经保存与从小说自动提取人物与场景
        composeRule.onNodeWithText("角色场景").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("全书设定圣经 (Story Bible)").assertIsDisplayed()
        composeRule.onNodeWithText("保存全书设定").performClick()
        composeRule.waitForIdle()
        assertEquals("1979年大兴安岭红岸基地，胶片冷峻纪实风", updatedSettings?.third)

        composeRule.onNodeWithText("从小说自动提取人物与场景").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id, extractedStoryBibleProjectId)
        composeRule.onNodeWithText("本次提取 3 个角色、2 个场景。仍有未覆盖章节时可继续提取").assertIsDisplayed()

        // 3. 合成发布 Tab：验证 16:9 内嵌审片播放器、多章合片导出长视频与清理临时缓存
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("三体：红岸往事 · 第1集 第1章 科学边界", substring = true).assertIsDisplayed()

        composeRule.onNodeWithText("多章合片导出长视频").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id to listOf(ep1.id), mergedLongFilmCall)
        composeRule.onNodeWithText("多章合片完成：santi_full.mp4 + santi_full.srt").assertIsDisplayed()

        composeRule.onNodeWithText("清理已成片临时缓存").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id, cleanedCacheProjectId)
        composeRule.onNodeWithText("已清理临时缓存，释放空间 2.50 MB").assertIsDisplayed()
    }

    @Test
    fun projectStudioBatchAdaptAndChapterRangeMergeWork() {
        val project = DramaProject(
            id = "p_batch_range_1",
            title = "三体：红岸往事",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "深夜雷达峰向深空发出文明回响",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio
        )
        val ep1 = Episode(
            id = "ep_range_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 科学边界",
            synopsis = "大兴安岭雷达峰的深夜监听",
            exportedVideoPath = "/tmp/ep1_range.mp4",
            sourceNovelText = "叶文洁在雷达峰上凝视着深空。"
        )
        val ep2 = Episode(
            id = "ep_range_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2章 台球",
            synopsis = "物理规律的崩塌与实验异常",
            exportedVideoPath = "/tmp/ep2_range.mp4",
            sourceNovelText = "台球桌上的碰撞轨迹第一次出现偏差。"
        )
        val ep3 = Episode(
            id = "ep_range_3",
            projectId = project.id,
            episodeNumber = 3,
            title = "第3章 射手和农场主",
            synopsis = "农场主假说引发的震撼",
            exportedVideoPath = "",
            sourceNovelText = "农场里有一群火鸡，科学家火鸡宣布了宇宙规律。"
        )
        val shot = StoryboardShot(
            id = "shot_range_1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "16:9 宽银幕电影级实拍，雪夜雷达峰全景",
            dialogue = "不要回答！"
        )

        var batchAdaptCall: Triple<String, List<String>, Int>? = null
        var mergedLongFilmCall: Pair<String, List<String>>? = null
        var chapterTimestampsCall: Pair<String, List<String>>? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = listOf(ep1, ep2, ep3),
                    allShots = listOf(shot),
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    onBack = {},
                    onGenerateScript = { _, _, _ -> throw UnsupportedOperationException() },
                    onSaveCharacter = {},
                    onDeleteCharacter = {},
                    onSaveShot = {},
                    onDeleteShot = {},
                    onGenerateShotVideo = { Result.failure(UnsupportedOperationException()) },
                    onBatchGenerateEpisode = { 0 to 0 },
                    onAssembleEpisode = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                    onSpeakDialogue = {},
                    onGoToModelHub = {},
                    onOpenTheater = {},
                    onBatchAdaptChaptersFaithfully = { projId, episodeIds, targetShotCount ->
                        batchAdaptCall = Triple(projId, episodeIds, targetShotCount)
                        Result.success(2)
                    },
                    onMergeChaptersToLongFilm = { projId, episodeIds ->
                        mergedLongFilmCall = projId to episodeIds
                        Result.success(File("/tmp/santi_range.mp4") to File("/tmp/santi_range.srt"))
                    },
                    onBuildLongFilmChapters = { projId, episodeIds ->
                        chapterTimestampsCall = projId to episodeIds
                        Result.success("00:00 第1章 科学边界\n02:15 第2章 台球")
                    }
                )
            }
        }

        // 1. 剧本拆解 Tab：验证批量拆解未拆章节按钮与回调
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("12镜").performClick()
        composeRule.onNodeWithText("批量拆解未拆章节").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(project.id, emptyList<String>(), 12), batchAdaptCall)
        composeRule.onNodeWithText("批量忠实拆解：成功 2 章，跳过 1 章（已有分镜）").assertIsDisplayed()

        // 2. 合成发布 Tab：验证合片章节勾选切换、区间合片与复制章节时间码目录
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("全选").assertIsDisplayed()
        composeRule.onNodeWithText("✓ 第1章").assertIsDisplayed()
        composeRule.onNodeWithText("✓ 第2章").assertIsDisplayed()
        composeRule.onNodeWithText("第3章").assertDoesNotExist()

        // 取消勾选第1章，仅保留第2章
        composeRule.onNodeWithText("✓ 第1章").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("第1章").assertIsDisplayed()

        composeRule.onNodeWithText("多章合片导出长视频").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id to listOf(ep2.id), mergedLongFilmCall)

        composeRule.onNodeWithText("复制章节时间码目录").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id to listOf(ep2.id), chapterTimestampsCall)
        composeRule.onNodeWithText("已复制章节时间码目录到剪贴板：", substring = true).assertIsDisplayed()

        // 点选「全选」恢复全选后再次复制时间码目录
        composeRule.onNodeWithText("全选").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("✓ 第1章").assertIsDisplayed()
        composeRule.onNodeWithText("复制章节时间码目录").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id to listOf(ep1.id, ep2.id), chapterTimestampsCall)
    }

    @Test
    fun visualTimelineRendersPureNarrationAndMixedDialogueInT1TrackAndDetail() {
        val shots = listOf(
            StoryboardShot(
                id = "shot_narr_only",
                episodeId = "ep_tl_1",
                projectId = "proj_tl_1",
                shotIndex = 1,
                visualPrompt = "雪夜雷达峰远景",
                dialogue = "",
                narration = "风雪漫过雷达峰，深空传来微弱脉冲。",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "shot_narr_and_dlg",
                episodeId = "ep_tl_1",
                projectId = "proj_tl_1",
                shotIndex = 2,
                visualPrompt = "控制室特写",
                dialogue = "不要回答！",
                narration = "他缓缓按下发送键。",
                durationSeconds = 4,
                status = ShotStatus.COMPLETED
            )
        )
        var selectedId by mutableStateOf<String?>("shot_narr_only")

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = selectedId,
                    hasBgm = false,
                    onSelectShot = { selectedId = it },
                    onUpdateTrimAndOffset = { _, _, _, _ -> },
                    onMoveShot = { _, _ -> }
                )
            }
        }

        // Pure narration shot renders with [旁白] prefix on T1 track and detail status badge
        composeRule.onNodeWithText("[旁白] 风雪漫过雷达峰，深空传来微弱脉冲。").assertIsDisplayed()
        composeRule.onNodeWithText("纯旁白").assertIsDisplayed()
        composeRule.onNodeWithText("旁白：风雪漫过雷达峰，深空传来微弱脉冲。").assertIsDisplayed()

        // Switch to shot #2 with both narration and dialogue
        composeRule.onNodeWithContentDescription("视频轨分镜#2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("旁白+对白").assertIsDisplayed()
        composeRule.onNodeWithText("旁白：他缓缓按下发送键。").assertIsDisplayed()
        composeRule.onNodeWithText("对白：不要回答！").assertIsDisplayed()
    }

    @Test
    fun projectStudioFullLoopCoversBatchVisualsEditNovelPreviewNarratorInsertShotAndExportMarkdown() {
        val project = DramaProject(
            id = "p_full_loop_1",
            title = "雪夜孤城",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "风雪中孤城重启",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            narratorVoiceId = "zh_male_calm"
        )
        val ep = Episode(
            id = "ep_full_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 孤城初雪",
            synopsis = "暴雪降临前的静谧夜色",
            exportedVideoPath = "/tmp/ep_full_1.mp4",
            sourceNovelText = "鹅毛大雪覆盖了整座古城。城墙上的烽火骤然亮起。"
        )
        val character = CharacterAsset(
            id = "char_full_1",
            projectId = project.id,
            name = "沈砚",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，黑衣长袍",
            wardrobePrompt = "玄色披风"
        )
        val scene = SceneAsset(
            id = "scene_full_1",
            projectId = project.id,
            name = "北门城楼",
            environmentPrompt = "风雪交加的古老城楼"
        )
        val shot = StoryboardShot(
            id = "shot_full_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "16:9 电影宽屏，北门城楼全景",
            dialogue = "备战！",
            narration = "大雪封山之夜，战鼓响起。"
        )

        var batchVisualsProjectId: String? = null
        var updatedNovelCall: Triple<String, String, String>? = null
        var previewNarratorCall: Pair<String, String>? = null
        var insertedShotCall: Triple<String, String, String>? = null
        var exportedMarkdownCall: Pair<String, String?>? = null
        var exportedGalleryCall: Pair<String, String>? = null
        var enqueuedAutoProjectCall: Pair<String, List<String>>? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = listOf(character),
                    scenes = listOf(scene),
                    episodes = listOf(ep),
                    allShots = listOf(shot),
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    onBack = {},
                    onGenerateScript = { _, _, _ -> throw UnsupportedOperationException() },
                    onSaveCharacter = {},
                    onDeleteCharacter = {},
                    onSaveShot = {},
                    onDeleteShot = {},
                    onGenerateShotVideo = { Result.failure(UnsupportedOperationException()) },
                    onBatchGenerateEpisode = { 0 to 0 },
                    onAssembleEpisode = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                    onSpeakDialogue = {},
                    onGoToModelHub = {},
                    onOpenTheater = {},
                    onMergeChaptersToLongFilm = { _, _ ->
                        Result.success(File("/tmp/snow_city_full.mp4") to File("/tmp/snow_city_full.srt"))
                    },
                    onBatchGenerateVisualAssets = { projId ->
                        batchVisualsProjectId = projId
                        Result.success(2 to 1)
                    },
                    onUpdateEpisodeNovelSource = { epId, title, novelText ->
                        updatedNovelCall = Triple(epId, title, novelText)
                        ep.copy(title = title, sourceNovelText = novelText)
                    },
                    onInsertStoryboardShot = { epId, _, narration, _, visualPrompt ->
                        insertedShotCall = Triple(epId, narration, visualPrompt)
                        Result.success(
                            StoryboardShot(
                                id = "shot_full_2",
                                episodeId = epId,
                                projectId = project.id,
                                shotIndex = 2,
                                visualPrompt = visualPrompt,
                                dialogue = "",
                                narration = narration
                            )
                        )
                    },
                    onExportStoryboardMarkdown = { projId, epId ->
                        exportedMarkdownCall = projId to epId
                        Result.success(File("/tmp/ep1_storyboard.md"))
                    },
                    onExportLongFilmToGallery = { videoPath, displayTitle ->
                        exportedGalleryCall = videoPath to displayTitle
                        Result.success("Movies/HuangguoDrama/snow_city_full.mp4")
                    },
                    onEnqueueAutoProduceProject = { projId, epIds ->
                        enqueuedAutoProjectCall = projId to epIds
                    },
                    onPreviewNarratorVoice = { sampleText, voiceId ->
                        previewNarratorCall = sampleText to voiceId
                    }
                )
            }
        }

        // 1. 分镜出片 Tab：验证「+ 新增分镜」行内面板与回调
        composeRule.onNodeWithText("+ 新增分镜").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("画面提示词 (Visual Prompt)").performTextInput("风雪长镜头推近城楼")
        composeRule.onNodeWithText("旁白 (选填)").performTextInput("寒夜将尽。")
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("确认新增分镜"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("确认新增分镜").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(ep.id, "寒夜将尽。", "风雪长镜头推近城楼"), insertedShotCall)
        composeRule.onNodeWithText("已新增分镜 #2").assertIsDisplayed()

        // 2. 剧本拆解 Tab：验证「试听旁白」、「后台多章连制」与「编辑原著 / 保存原著」
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("试听旁白").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("鹅毛大雪覆盖了整座古城" to "zh_male_calm", previewNarratorCall)

        composeRule.onNodeWithText("后台多章连制").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id to listOf(ep.id), enqueuedAutoProjectCall)

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("本章原著对照"))
        composeRule.onNodeWithText("编辑原著").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("本章原著正文"))
        composeRule.onNodeWithText("本章原著正文").performTextInput("铁甲映雪。")
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("保存原著"))
        composeRule.onNodeWithText("保存原著").performClick()
        composeRule.waitForIdle()
        assertEquals(ep.id, updatedNovelCall?.first)
        assertEquals("第1章 孤城初雪", updatedNovelCall?.second)
        assertTrue(updatedNovelCall?.third?.contains("铁甲映雪。") == true)

        // 3. 角色场景 Tab：验证「一键补齐全部角色与场景图」
        composeRule.onNodeWithText("角色场景").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("一键补齐全部角色与场景图"))
        composeRule.onNodeWithText("一键补齐全部角色与场景图").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id, batchVisualsProjectId)
        composeRule.onNodeWithText("已补齐全部角色与场景图：角色 2 张、场景 1 张").assertIsDisplayed()

        // 4. 合成发布 Tab：验证「保存长片到系统相册」、「导出分镜脚本 (.md)」、「章节片头卡」与 BGM 档位
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("多章合片导出长视频").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("保存长片到系统相册").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("/tmp/snow_city_full.mp4" to "雪夜孤城", exportedGalleryCall)

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("交付、质检与工程备份"))
        composeRule.onNodeWithText("交付、质检与工程备份").performScrollTo().performClick()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("导出分镜脚本 (.md)"))
        composeRule.onNodeWithText("导出分镜脚本 (.md)").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id to ep.id, exportedMarkdownCall)
        composeRule.onNodeWithText("分镜脚本已导出：ep1_storyboard.md").assertIsDisplayed()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("画面、字幕与配乐"))
        composeRule.onNodeWithText("画面、字幕与配乐").performScrollTo().performClick()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("章节片头卡：开"))
        composeRule.onNodeWithText("章节片头卡：开").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("章节片头卡：关").assertIsDisplayed()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("静音 0%"))
        composeRule.onNodeWithText("静音 0%").assertIsDisplayed()
        composeRule.onNodeWithText("轻柔 15%").assertIsDisplayed()
        composeRule.onNodeWithText("标准 25%").assertIsDisplayed()
    }

    @Test
    fun projectStudioFinalCloseoutCoversReadinessBudgetSplitMergeVoicesLockZipAndTitleCard() {
        val readyClipFile = File.createTempFile("shot_ready_closeout_", ".mp4").apply {
            writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18))
            deleteOnExit()
        }
        val project = DramaProject(
            id = "p_closeout_1",
            title = "长安诡事录",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "盛唐夜雨中的机关迷案",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio
        )
        val ep1 = Episode(
            id = "ep_closeout_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 朱雀门夜雨",
            synopsis = "大雨倾盆，机关人现身朱雀门",
            sourceNovelText = "夜雨如注，朱雀门铜铃骤响。捕快沈昭按刀而立，凝视雨幕深处。"
        )
        val ep2 = Episode(
            id = "ep_closeout_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2章 暗渠秘匣",
            synopsis = "长安地下暗渠发现青铜秘匣",
            sourceNovelText = "暗渠石壁潮湿冰冷，火折子照亮了一枚刻满星图的青铜匣。"
        )
        val char1 = CharacterAsset(
            id = "char_closeout_1",
            projectId = project.id,
            name = "沈昭",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，皂衣佩刀",
            wardrobePrompt = "玄色官服"
        )
        val char2 = CharacterAsset(
            id = "char_closeout_2",
            projectId = project.id,
            name = "沈捕头",
            roleTag = "男主别名",
            appearancePrompt = "皂衣佩刀，神色冷峻",
            wardrobePrompt = "雨披官服"
        )
        val shot = StoryboardShot(
            id = "shot_closeout_1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "16:9 电影宽屏，雨夜朱雀门全景",
            dialogue = "来者何人！",
            status = ShotStatus.COMPLETED,
            localVideoPath = readyClipFile.absolutePath
        )
        val remainingCost = ProductionCostEstimate(
            episodeCount = 2,
            shotCount = 16,
            pendingVideoShots = 15,
            totalVideoSeconds = 75,
            estimatedImageCalls = 15,
            estimatedTtsChars = 600,
            estimatedLipSyncShots = 4,
            estimatedDurationSeconds = 480,
            estimatedCostCny = 36.5,
            providerLabel = "Seedance",
            breakdown = listOf("视频 15 镜", "生图 15 次")
        )
        val readinessItems = listOf(
            PreflightCheckItem(
                stage = "画幅规范",
                providerName = "16:9",
                status = PreflightStatus.READY,
                detail = "已统一横屏画幅"
            ),
            PreflightCheckItem(
                stage = "故事圣经",
                providerName = "StoryBible",
                status = PreflightStatus.WARN,
                detail = "建议补充人物关系"
            ),
            PreflightCheckItem(
                stage = "云端视频引擎",
                providerName = "Seedance",
                status = PreflightStatus.ERROR,
                detail = "尚未配置 API Key"
            )
        )

        var lockedIds by mutableStateOf(emptySet<String>())
        var budgetQueueCall: Triple<String, List<String>, Double>? = null
        var splitEpisodeId: String? = null
        var mergeEpisodeId: String? = null
        var autoAssignVoicesProjectId: String? = null
        var mergeCharactersCall: Triple<String, String, String>? = null
        var toggledLockShotId: String? = null
        var portableZipProjectId: String? = null
        var assembleFullCapture: Triple<String, Boolean, FilmColorGrade>? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = listOf(char1, char2),
                    episodes = listOf(ep1, ep2),
                    allShots = listOf(shot),
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    onBack = {},
                    onGenerateScript = { _, _, _ -> throw UnsupportedOperationException() },
                    onSaveCharacter = {},
                    onDeleteCharacter = {},
                    onSaveShot = {},
                    onDeleteShot = {},
                    onGenerateShotVideo = { Result.failure(UnsupportedOperationException()) },
                    onBatchGenerateEpisode = { 0 to 0 },
                    onAssembleEpisode = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                    onSpeakDialogue = {},
                    onGoToModelHub = {},
                    onOpenTheater = {},
                    bookRemainingCost = remainingCost,
                    longFormReadinessItems = readinessItems,
                    lockedShotIds = lockedIds,
                    onToggleShotLocked = { shotId ->
                        toggledLockShotId = shotId
                        val nextLocked = shotId !in lockedIds
                        lockedIds = if (nextLocked) lockedIds + shotId else lockedIds - shotId
                        nextLocked
                    },
                    onSplitEpisodeInHalf = { epId ->
                        splitEpisodeId = epId
                        Result.success(
                            ep1.copy(title = "第1章 朱雀门夜雨（上）") to
                                ep1.copy(id = "ep_closeout_1b", title = "第1章 朱雀门夜雨（下）")
                        )
                    },
                    onMergeEpisodeWithNext = { epId ->
                        mergeEpisodeId = epId
                        Result.success(ep1.copy(title = "第1-2章 朱雀门与暗渠"))
                    },
                    onMergeCharacters = { projId, srcId, dstId ->
                        mergeCharactersCall = Triple(projId, srcId, dstId)
                        Result.success(char2)
                    },
                    onAutoAssignCharacterVoices = { projId ->
                        autoAssignVoicesProjectId = projId
                        Result.success(2)
                    },
                    onEnqueueAutoProduceProjectWithBudget = { projId, epIds, maxBudgetCny ->
                        budgetQueueCall = Triple(projId, epIds, maxBudgetCny)
                    },
                    onExportPortableZip = { projId ->
                        portableZipProjectId = projId
                        Result.success(File("/tmp/changan_portable.zip"))
                    },
                    onAssembleEpisodeFull = { epId, _, _, _, _, includeChapterTitleCard, filmColorGrade, _ ->
                        assembleFullCapture = Triple(epId, includeChapterTitleCard, filmColorGrade)
                        Result.success("/tmp/ep1_final.mp4")
                    }
                )
            }
        }

        // 1. 分镜出片 Tab：验证「锁定定稿」切换为「已定稿锁定」
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("锁定定稿"))
        composeRule.onNodeWithText("锁定定稿").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(shot.id, toggledLockShotId)
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("已定稿锁定"))
        composeRule.onNodeWithText("已定稿锁定").assertIsDisplayed()

        // 2. 剧本拆解 Tab：验证全书剩余预估、长篇就绪徽章、预算熔断芯片 + 后台多章连制、对半拆章 / 与下章合并
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("全书剩余预估：剩 2 章 · 15 镜").assertIsDisplayed()
        composeRule.onNodeWithText("预计 ¥36.50 · 耗时 8分钟").assertIsDisplayed()
        composeRule.onNodeWithText("画幅规范").assertIsDisplayed()
        composeRule.onNodeWithText("故事圣经").assertIsDisplayed()
        composeRule.onNodeWithText("云端视频引擎").assertIsDisplayed()

        composeRule.onNodeWithText("¥50").performClick()
        composeRule.onNodeWithText("后台多章连制").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(project.id, listOf(ep1.id, ep2.id), 50.0), budgetQueueCall)

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("对半拆章"))
        composeRule.onNodeWithText("对半拆章").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(ep1.id, splitEpisodeId)
        composeRule.onNodeWithText("已对半拆章：「第1章 朱雀门夜雨（上）」与「第1章 朱雀门夜雨（下）」").assertIsDisplayed()

        composeRule.onNodeWithText("与下章合并").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(ep1.id, mergeEpisodeId)
        composeRule.onNodeWithText("已与下章合并为「第1-2章 朱雀门与暗渠」").assertIsDisplayed()

        // 3. 角色场景 Tab：验证「一键智能分配角色音色」与「合并重复角色」
        composeRule.onNodeWithText("角色场景").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("批量美术与配音"))
        composeRule.onNodeWithText("批量美术与配音").performScrollTo().performClick()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("一键智能分配角色音色"))
        composeRule.onNodeWithText("一键智能分配角色音色").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(project.id, autoAssignVoicesProjectId)
        composeRule.onNodeWithText("已为 2 个角色智能分配音色！").assertIsDisplayed()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("合并重复角色"))
        composeRule.onAllNodes(hasText("合并重复角色")).onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("并入 沈捕头"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("并入 沈捕头").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(project.id, char1.id, char2.id), mergeCharactersCall)
        composeRule.onNodeWithText("已合并重复角色至「沈捕头」！").assertIsDisplayed()

        // 4. 合成发布 Tab：验证「导出跨设备工程包 (.zip)」与 onAssembleEpisodeFull 透传 includeChapterTitleCard = true
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("交付、质检与工程备份"))
        composeRule.onNodeWithText("交付、质检与工程备份").performScrollTo().performClick()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("导出跨设备工程包 (.zip)"))
        composeRule.onNodeWithText("导出跨设备工程包 (.zip)").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(project.id, portableZipProjectId)
        composeRule.onNodeWithText("跨设备工程包已导出：changan_portable.zip").assertIsDisplayed()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("合成导出 MP4"))
        composeRule.onNodeWithText("合成导出 MP4").assertIsDisplayed().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasText("使用原声继续")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("使用原声继续").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(ep1.id, true, FilmColorGrade.NATURAL), assembleFullCapture)
    }
}
