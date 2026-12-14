package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.buildPlayerRoute
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.remote.CircuitState
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.buildStudioRoute
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.models.isValidHttpUrl
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.ProjectStudioWave2Actions
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class HuangguoUiSmokeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun answerMissingVoiceoverPrompt(continueWithOriginal: Boolean = true) {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText("使用原声继续").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(if (continueWithOriginal) "使用原声继续" else "取消").performClick()
    }

    private fun scrollLazyListToText(text: String, substring: Boolean = false) {
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText(text, substring = substring))
        composeRule.waitForIdle()
        try {
            composeRule.onAllNodesWithText(text, substring = substring)
                .onFirst()
                .performScrollTo()
            composeRule.waitForIdle()
        } catch (_: Throwable) {
            // Best-effort secondary scroll for tall LazyColumn items
        }
    }


    @Test
    fun workbenchScreenOpensCreateDramaDialog() {
        val projects = listOf(
            DramaProject(
                id = "p1",
                title = "测试项目A",
                genre = DramaGenre.AI_COMIC,
                logline = "简介"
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
                    onGoToModelHub = {}
                )
            }
        }

        composeRule.onNodeWithText("小说影视工作台").assertIsDisplayed()
        composeRule.onNodeWithText("新建小说项目").performClick()
        composeRule.onNodeWithText("立项新小说项目").assertIsDisplayed()
    }

    @Test
    fun workbenchEmptyStateRendersCleanly() {
        composeRule.setContent {
            HuangguoTheme {
                WorkbenchProjectsScreen(
                    projects = emptyList(),
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    onOpenProject = {},
                    onCreateProject = { _, _, _, _, _ -> },
                    onDeleteProject = {},
                    onGoToModelHub = {}
                )
            }
        }

        scrollLazyListToText("还没有小说项目")
        composeRule.onNodeWithText("还没有小说项目").assertIsDisplayed()
    }

    @Test
    fun modelHubDisplaysThirdPartyProviders() {
        val configs = VideoProviderType.entries.map { VideoModelConfig(providerType = it) }
        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = configs,
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw IllegalStateException("模拟连接超时") },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {}
                )
            }
        }

        scrollLazyListToText("即梦 / 火山方舟 Seedance")
        composeRule.onNodeWithText("即梦 / 火山方舟 Seedance").assertIsDisplayed()
        scrollLazyListToText("可灵 AI (Kling)")
        composeRule.onNodeWithText("可灵 AI (Kling)").assertIsDisplayed()
    }

    @Test
    fun modelHubHandlesProviderTestExceptionAndValidatesEditDialog() {
        val configs = listOf(VideoModelConfig(providerType = VideoProviderType.SEEDANCE))
        var savedCount = 0

        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = configs,
                    activeDefaultProviderId = VideoProviderType.SEEDANCE.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = { savedCount++ },
                    onSetDefaultProvider = {},
                    onTestProvider = { throw IllegalStateException("模拟超时") },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {}
                )
            }
        }

        scrollLazyListToText("测试连通")
        composeRule.onNodeWithText("测试连通").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Seedance 测试异常：模拟超时").assertIsDisplayed()

        scrollLazyListToText("配置 Key / 模型")
        composeRule.onNodeWithText("配置 Key / 模型").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(VideoProviderType.SEEDANCE.defaultBaseUrl).performTextClearance()
        composeRule.onNodeWithText("API Base URL").performTextInput("invalid-url")
        composeRule.onNodeWithText("保存配置").performClick()
        composeRule.onNodeWithText("API Base URL 必须以 http:// 或 https:// 开头").assertIsDisplayed()
        assertEquals(0, savedCount)
    }


    @Test
    fun projectStudioHandlesEmptyDataAndTabSwitching() {
        val project = DramaProject(
            id = "p_empty",
            title = "空项目测试",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "测试空分集与空角色兜底"
        )
        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = emptyList(),
                    allShots = emptyList(),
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
                    onOpenTheater = {}
                )
            }
        }

        composeRule.onNodeWithText("暂无剧集，请先前往「剧本拆解」生成分集与分镜").assertIsDisplayed()
        composeRule.onNodeWithText("角色场景").performClick()
        composeRule.onNodeWithText("暂无角色资产，点击「添加角色」锁定主角外貌与音色").assertIsDisplayed()
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.onNodeWithText("暂无可合成剧集，请先在「剧本拆解」生成分集并出片").assertIsDisplayed()
    }

    @Test
    fun projectStudioBatchFailureResetsLoadingAndEditDialogSwitchesShotsCleanly() {
        val project = DramaProject(
            id = "p_shots",
            title = "分镜测试项目",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "高能反转"
        )
        val ep = Episode(
            id = "ep_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集 觉醒",
            synopsis = "暴雨夜觉醒"
        )
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "分镜一画面描述",
                dialogue = "台词一"
            ),
            StoryboardShot(
                id = "s2",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "分镜二画面描述",
                dialogue = "台词二"
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = listOf(ep),
                    allShots = shots,
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    onBack = {},
                    onGenerateScript = { _, _, _ -> throw UnsupportedOperationException() },
                    onSaveCharacter = {},
                    onDeleteCharacter = {},
                    onSaveShot = {},
                    onDeleteShot = {},
                    onGenerateShotVideo = { Result.failure(IllegalStateException("单镜模拟失败")) },
                    onBatchGenerateEpisode = { throw IllegalStateException("模拟网络中断") },
                    onAssembleEpisode = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                    onSpeakDialogue = {},
                    onGoToModelHub = {},
                    onOpenTheater = {}
                )
            }
        }

        // Switch to Storyboard tab (default is now Tab 0 Script/Novel)
        composeRule.onNodeWithText("分镜出片").performClick()
        composeRule.waitForIdle()

        // Batch failure must reset loading state and show error banner
        composeRule.onNodeWithText("一键生成本集 (2镜)").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("批量生成失败：模拟网络中断").assertIsDisplayed()
        composeRule.onNodeWithText("一键生成本集 (2镜)").assertIsDisplayed()

        // Edit dialog opens shot 1 cleanly without stale data
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("编辑"))
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("编辑").onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("编辑镜 #1").assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()
    }


    @Test
    fun projectStudioNovelModeAndCharacterSceneArtCallbacksWork() {
        val project = DramaProject(
            id = "p_workflow",
            title = "工业化短剧工作流测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "豪门反转"
        )
        val lead = CharacterAsset(
            id = "char_1",
            projectId = project.id,
            name = "陆沉舟",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，黑色西装",
            wardrobePrompt = "定制黑西装"
        )
        val scene = SceneAsset(
            id = "scene_1",
            projectId = project.id,
            name = "暴雨天穹大厦门口",
            environmentPrompt = "玻璃幕墙大厦前广场大雨滂沱"
        )
        var portraitRequestedId: String? = null
        var sceneArtRequestedId: String? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = listOf(lead),
                    scenes = listOf(scene),
                    episodes = emptyList(),
                    allShots = emptyList(),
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
                    onGenerateCharacterPortrait = { charId ->
                        portraitRequestedId = charId
                        Result.success(lead.copy(referenceImageUrl = "https://cdn.example.com/portrait_1.png"))
                    },
                    onGenerateSceneConceptArt = { sceneId ->
                        sceneArtRequestedId = sceneId
                        Result.success(scene.copy(referenceImageUrl = "https://cdn.example.com/scene_1.png"))
                    }
                )
            }
        }

        // Switch to script workshop tab and toggle novel chapter mode
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.onNodeWithText("一句话创意").assertIsDisplayed()
        composeRule.onNodeWithText("网文/小说章节拆解").performClick()
        composeRule.onNodeWithText("粘贴小说章节正文（按原著忠实拆解为 16:9 影视分镜）", substring = true)
            .assertIsDisplayed()

        // Switch to character & scene tab and trigger portrait / concept art callbacks
        composeRule.onNodeWithText("角色场景").performClick()
        scrollLazyListToText("一键定妆照")
        composeRule.onNodeWithText("一键定妆照").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("char_1", portraitRequestedId)
        composeRule.onNodeWithText("角色「陆沉舟」定妆照已生成！").assertIsDisplayed()

        scrollLazyListToText("一键概念图")
        composeRule.onNodeWithText("一键概念图").performClick()
        composeRule.waitForIdle()
        assertEquals("scene_1", sceneArtRequestedId)
        composeRule.onNodeWithText("场景「暴雨天穹大厦门口」概念图已生成！").assertIsDisplayed()
    }

    @Test
    fun projectStudioAssembleSrtExportAndBgmVolumeSelectionWork() {
        val tempClip = File.createTempFile("smoke_clip_", ".mp4").apply {
            writeBytes(ByteArray(32) { 1 })
        }
        try {
            val project = DramaProject(
                id = "p_assemble",
                title = "合成发布测试项目",
                genre = DramaGenre.DOMINEERING_CEO,
                logline = "高甜反转"
            )
            val ep = Episode(
                id = "ep_asm_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集 顶楼重逢",
                synopsis = "暴雨重逢"
            )
            val shot = StoryboardShot(
                id = "shot_asm_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "顶楼霓虹夜景特写",
                dialogue = "好久不见。",
                status = ShotStatus.COMPLETED,
                localVideoPath = tempClip.absolutePath
            )
            var srtExportedEpId: String? = null
            var capturedBgmVolume: Float? = null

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
                        onExportEpisodeSrt = { epId ->
                            srtExportedEpId = epId
                            Result.success(File("episode_1_subtitles.srt"))
                        },
                        onAssembleEpisodeWithBgmVolume = { _, _, _, bgmVolume, _ ->
                            capturedBgmVolume = bgmVolume
                            Result.success("/tmp/out.mp4")
                        }
                    )
                }
            }

            // Verify auto lip-sync toggle on Storyboard tab
            scrollLazyListToText("自动制片与后台任务")
            composeRule.onNodeWithText("自动制片与后台任务").performClick()
            composeRule.onNodeWithText("自动对口型：关").performClick()
            composeRule.onNodeWithText("自动对口型：开").assertIsDisplayed()
            composeRule.onNodeWithText("自动为近景/特写台词镜触发口型同步").assertIsDisplayed()

            // Switch to Assemble & Publish tab
            composeRule.onNodeWithText("合成发布").performClick()
            scrollLazyListToText("画面、字幕与配乐")
            composeRule.onNodeWithText("画面、字幕与配乐").performClick()
            scrollLazyListToText("BGM音量(人声闪避)")
            composeRule.onNodeWithText("BGM音量(人声闪避)").assertIsDisplayed()
            scrollLazyListToText("轻柔 20%")
            composeRule.onNodeWithText("轻柔 20%").assertIsDisplayed()
            composeRule.onNodeWithText("标准 30%").assertIsDisplayed()
            composeRule.onNodeWithText("浓郁 45%").assertIsDisplayed()

            // Export SRT
            scrollLazyListToText("交付、质检与工程备份")
            composeRule.onNodeWithText("交付、质检与工程备份").performClick()
            scrollLazyListToText("导出 SRT 字幕")
            composeRule.onNodeWithText("导出 SRT 字幕").performClick()
            composeRule.waitForIdle()
            assertEquals("ep_asm_1", srtExportedEpId)
            composeRule.onNodeWithText("SRT 字幕已导出：episode_1_subtitles.srt").assertIsDisplayed()

            // Select 45% BGM volume and trigger MP4 assembly
            scrollLazyListToText("浓郁 45%")
            composeRule.onNodeWithText("浓郁 45%").performClick()
            scrollLazyListToText("合成导出 MP4")
            composeRule.onNodeWithText("合成导出 MP4").performClick()
            answerMissingVoiceoverPrompt(continueWithOriginal = false)
            composeRule.waitForIdle()
            assertTrue(capturedBgmVolume == null)
            composeRule.onNodeWithText("合成导出 MP4").performClick()
            answerMissingVoiceoverPrompt()
            composeRule.waitForIdle()
            assertEquals(0.45f, capturedBgmVolume ?: 0f, 0.001f)
        } finally {
            tempClip.delete()
        }
    }

    @Test
    fun projectStudioReorderCostEstimateAndBuiltInBgmWork() {
        val tempBgm = File.createTempFile("smoke_bgm_", ".wav").apply {
            writeBytes(ByteArray(32) { 2 })
        }
        try {
            val project = DramaProject(
                id = "p_order_bgm",
                title = "调序与内置BGM测试",
                genre = DramaGenre.ANCIENT_MYSTERY,
                logline = "悬疑反转"
            )
            val ep = Episode(
                id = "ep_order_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集 暗室迷局",
                synopsis = "深夜密室揭秘"
            )
            val shot1 = StoryboardShot(
                id = "shot_order_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "烛火摇曳的密室推镜头",
                dialogue = "门后藏着真相。"
            )
            val shot2 = StoryboardShot(
                id = "shot_order_2",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "主角回眸特写",
                dialogue = "原来是你。"
            )
            var reorderedCall: Triple<String, String, Boolean>? = null
            var bgmRequest: Pair<String, BgmMoodPreset>? = null

            composeRule.setContent {
                HuangguoTheme {
                    ProjectStudioScreen(
                        project = project,
                        characters = emptyList(),
                        episodes = listOf(ep),
                        allShots = listOf(shot1, shot2),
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
                        onReorderShot = { epId, shotId, moveUp ->
                            reorderedCall = Triple(epId, shotId, moveUp)
                            true
                        },
                        onGenerateBuiltInBgm = { epId, preset ->
                            bgmRequest = epId to preset
                            Result.success(tempBgm)
                        }
                    )
                }
            }

            // Storyboard tab displays pre-production cost estimate bar and triggers reorder callback
            composeRule.onNodeWithText("预算预估：", substring = true).assertIsDisplayed()
            composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("下移"))
            composeRule.waitForIdle()
            composeRule.onAllNodesWithText("下移").onFirst().performClick()
            composeRule.waitForIdle()
            assertEquals(Triple(ep.id, shot1.id, false), reorderedCall)

            // Assemble & Publish tab triggers built-in mood BGM callback and updates status banner
            composeRule.onNodeWithText("合成发布").performClick()
            scrollLazyListToText("画面、字幕与配乐")
            composeRule.onNodeWithText("画面、字幕与配乐").performClick()
            scrollLazyListToText("内置情绪 BGM（免版权）")
            composeRule.onNodeWithText("内置情绪 BGM（免版权）").assertIsDisplayed()
            scrollLazyListToText("悬疑紧张")
            composeRule.onNodeWithText("悬疑紧张").performClick()
            composeRule.waitForIdle()
            assertEquals(ep.id to BgmMoodPreset.TENSE_SUSPENSE, bgmRequest)
            composeRule.onNodeWithText("已选用内置情绪 BGM：悬疑紧张（支持人声闪避）").assertIsDisplayed()
        } finally {
            tempBgm.delete()
        }
    }

    @Test
    fun projectStudioSfxTransitionAndCharacterOutfitWork() {
        val project = DramaProject(
            id = "p_sfx_outfit",
            title = "音效转场与着装测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "豪门反转打脸"
        )
        val ep = Episode(
            id = "ep_sfx_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集 宴会打脸",
            synopsis = "宴会厅高能反转"
        )
        var charsState by mutableStateOf(
            listOf(
                CharacterAsset(
                    id = "char_outfit_1",
                    projectId = project.id,
                    name = "林晚",
                    roleTag = "女主",
                    appearancePrompt = "清冷眉眼，长卷发",
                    wardrobePrompt = "黑色礼服"
                )
            )
        )
        var shotsState by mutableStateOf(
            listOf(
                StoryboardShot(
                    id = "shot_sfx_1",
                    episodeId = ep.id,
                    projectId = project.id,
                    shotIndex = 1,
                    visualPrompt = "宴会厅近景反转特写",
                    dialogue = "你以为我还是三年前的我吗？"
                )
            )
        )
        val sfxTransitionCalls = mutableListOf<Triple<String, String, String>>()
        var outfitUpdateCall: Pair<String, String>? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = charsState,
                    episodes = listOf(ep),
                    allShots = shotsState,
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
                    onUpdateCharacterOutfitState = { charId, outfitState ->
                        outfitUpdateCall = charId to outfitState
                        charsState = charsState.map {
                            if (it.id == charId) it.copy(outfitState = outfitState) else it
                        }
                    },
                    onUpdateShotSfxTransition = { shotId, sfxCue, transitionType ->
                        sfxTransitionCalls += Triple(shotId, sfxCue, transitionType)
                        shotsState = shotsState.map {
                            if (it.id == shotId) it.copy(sfxCue = sfxCue, transitionType = transitionType) else it
                        }
                    }
                )
            }
        }

        // Storyboard tab: scroll LazyColumn to shot card then click SFX and transition quick toggle chips
        scrollLazyListToText("音效：自动")
        composeRule.onNodeWithText("音效：自动").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple("shot_sfx_1", "slap", "cut"), sfxTransitionCalls.last())
        scrollLazyListToText("音效：耳光脆响")
        composeRule.onNodeWithText("音效：耳光脆响").assertIsDisplayed()

        scrollLazyListToText("转场：硬切")
        composeRule.onNodeWithText("转场：硬切").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple("shot_sfx_1", "slap", "flash_white"), sfxTransitionCalls.last())
        scrollLazyListToText("转场：闪白冲击")
        composeRule.onNodeWithText("转场：闪白冲击").assertIsDisplayed()

        // Character & Scene tab: inline outfit state editing without AlertDialog
        composeRule.onNodeWithText("角色场景").performClick()
        composeRule.onNodeWithText("本集着装/状态：默认造型").assertIsDisplayed()
        composeRule.onNodeWithText("未绑定参考干声").assertIsDisplayed()
        scrollLazyListToText("更新着装状态")
        composeRule.onNodeWithText("更新着装状态").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("本集服装/状态")
        composeRule.onNodeWithText("本集服装/状态").performTextInput("雨夜湿透黑风衣")
        scrollLazyListToText("保存")
        composeRule.onNodeWithText("保存").performClick()
        composeRule.waitForIdle()
        assertEquals("char_outfit_1" to "雨夜湿透黑风衣", outfitUpdateCall)
        scrollLazyListToText("本集着装/状态：雨夜湿透黑风衣")
        composeRule.onNodeWithText("本集着装/状态：雨夜湿透黑风衣").assertIsDisplayed()
    }

    @Test
    fun projectStudioPacingDoctorCoverAndZipWork() {
        val tempCover = File.createTempFile("smoke_cover_", ".png").apply {
            writeBytes(ByteArray(32) { 3 })
        }
        val tempZip = File.createTempFile("smoke_jianying_", ".zip").apply {
            writeBytes(ByteArray(32) { 4 })
        }
        try {
            val project = DramaProject(
                id = "p_pacing_zip",
                title = "红果体检封面与打包测试",
                genre = DramaGenre.GOD_OF_WAR,
                logline = "豪门逆袭"
            )
            val ep = Episode(
                id = "ep_pacing_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集 逆风翻盘",
                synopsis = "三秒开篇高能反转"
            )
            val shot = StoryboardShot(
                id = "shot_pacing_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "霓虹雨夜特写，男主冷峻回眸",
                dialogue = "这一局，该换我发牌了。"
            )
            var coverEpId: String? = null
            var zipCall: Pair<String, File?>? = null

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
                        onGenerateCoverPoster = { epId ->
                            coverEpId = epId
                            Result.success(tempCover)
                        },
                        onExportJianyingZip = { epId, bgmFile ->
                            zipCall = epId to bgmFile
                            Result.success(tempZip)
                        }
                    )
                }
            }

            // Assemble & Publish tab: cover poster generation + Jianying draft ZIP packaging
            composeRule.onNodeWithText("合成发布").performClick()
            scrollLazyListToText("交付、质检与工程备份")
            composeRule.onNodeWithText("交付、质检与工程备份").performClick()
            scrollLazyListToText("生成 16:9 封面海报")
            composeRule.onNodeWithText("生成 16:9 封面海报").performClick()
            composeRule.waitForIdle()
            assertEquals(ep.id, coverEpId)
            composeRule.onNodeWithText("16:9 封面海报已生成：${tempCover.absolutePath}").assertIsDisplayed()
            scrollLazyListToText("分享封面海报")
            composeRule.onNodeWithText("分享封面海报").assertIsDisplayed()

            scrollLazyListToText("打包剪映草稿 ZIP")
            composeRule.onNodeWithText("打包剪映草稿 ZIP").performClick()
            composeRule.waitForIdle()
            assertEquals(ep.id to null, zipCall)
            composeRule.onNodeWithText("剪映草稿 ZIP 已打包：${tempZip.name}").assertIsDisplayed()
            composeRule.onNodeWithText("分享草稿 ZIP").assertIsDisplayed()
        } finally {
            tempCover.delete()
            tempZip.delete()
        }
    }

    @Test
    fun projectStudioTimelineSubtitlePresetAndMultiCharLockWork() {
        val project = DramaProject(
            id = "p_timeline",
            title = "时间轴与多角色测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "双强对峙"
        )
        val ep = Episode(
            id = "ep_tl_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集 双强交锋",
            synopsis = "宫门雨夜对峙"
        )
        val shot = StoryboardShot(
            id = "shot_tl_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf("c_a", "c_b"),
            visualPrompt = "双人对峙特写",
            dialogue = "你究竟是谁？"
        )
        var capturedTimeline: Triple<Long, Long, Long>? = null
        var capturedSubtitleStyle: String? = null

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
                    onUpdateShotTimeline = { _, trimStart, trimEnd, audioOffset ->
                        capturedTimeline = Triple(trimStart, trimEnd, audioOffset)
                    },
                    onUpdateEpisodeSubtitleStyle = { _, styleId ->
                        capturedSubtitleStyle = styleId
                    }
                )
            }
        }

        // Scroll to the shot card and click timeline trim chip
        scrollLazyListToText("入点：0ms")
        composeRule.onNodeWithText("入点：0ms").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(300L, 0L, 0L), capturedTimeline)

        // Switch to Assemble tab and pick a subtitle style preset
        composeRule.onNodeWithText("合成发布").performClick()
        scrollLazyListToText("画面、字幕与配乐")
        composeRule.onNodeWithText("画面、字幕与配乐").performClick()
        scrollLazyListToText("字幕：悬疑白字红底")
        composeRule.onNodeWithText("字幕：悬疑白字红底").performClick()
        composeRule.waitForIdle()
        assertEquals("suspense_red", capturedSubtitleStyle)
    }

    @Test
    fun projectStudioContinuationAndPrePublishQaWork() {
        val project = DramaProject(
            id = "p_qa_cont",
            title = "续写与成片质检测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "豪门反转"
        )
        val ep1 = Episode(
            id = "ep_qa_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集：暴雨亮牌",
            synopsis = "主角亮出身份"
        )
        val ep2 = Episode(
            id = "ep_qa_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2集：悬念升级",
            synopsis = "幕后黑手现身"
        )
        val shot1 = StoryboardShot(
            id = "shot_qa_1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "暴雨夜大厅对峙",
            dialogue = "游戏才刚刚开始。"
        )
        var episodesState by mutableStateOf(listOf(ep1))
        var continuedProjectId: String? = null
        var inspectedEpisodeId: String? = null
        val qaSummary = "成片质检通过：时长 5200ms · 分辨率 1080x1920 · 大小 2.0 KB"

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = episodesState,
                    allShots = listOf(shot1),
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
                    onGenerateNextEpisode = { projId ->
                        continuedProjectId = projId
                        episodesState = episodesState + ep2
                        Result.success(ep2)
                    },
                    onInspectExportedEpisode = { epId ->
                        inspectedEpisodeId = epId
                        Result.success(
                            EpisodeQaReport(
                                passed = true,
                                durationMs = 5200L,
                                fileSizeBytes = 2048L,
                                width = 1080,
                                height = 1920,
                                issues = emptyList(),
                                summary = qaSummary
                            )
                        )
                    }
                )
            }
        }

        // Script tab: trigger continuation
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("续写下一集")
        composeRule.onNodeWithText("续写下一集").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id, continuedProjectId)
        composeRule.onNodeWithText("已续写生成 第2集：悬念升级！").assertIsDisplayed()

        // Assemble tab: trigger pre-publish QA and verify card summary
        composeRule.onNodeWithText("合成发布").performClick()
        scrollLazyListToText("交付、质检与工程备份")
        composeRule.onNodeWithText("交付、质检与工程备份").performClick()
        scrollLazyListToText("成片质检验收")
        composeRule.onNodeWithText("成片质检验收").performClick()
        composeRule.waitForIdle()
        assertEquals(ep2.id, inspectedEpisodeId)
        scrollLazyListToText("质检通过")
        composeRule.onNodeWithText("质检通过").assertIsDisplayed()
        composeRule.onAllNodesWithText(qaSummary).onFirst().assertIsDisplayed()
    }

    @Test
    fun projectStudioLiveActionPresetWorks() {
        val project = DramaProject(
            id = "p_live_action",
            title = "真人影视画风测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "豪门逆袭"
        )
        var appliedProjectId: String? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = emptyList(),
                    allShots = emptyList(),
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
                    onApplyLiveActionPreset = { projId ->
                        appliedProjectId = projId
                    }
                )
            }
        }

        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.onNodeWithText("切换真人影视画风").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id, appliedProjectId)
        composeRule.onNodeWithText("已切换为真人影视级写实画风预设").assertIsDisplayed()
    }

    @Test
    fun projectStudioBatchArtVoiceAuditionAndMultiEpisodeWork() {
        val exportedMp4 = File.createTempFile("smoke_exported_", ".mp4").apply {
            writeBytes(ByteArray(32) { 5 })
        }
        val auditionAudio = File.createTempFile("smoke_voice_", ".wav").apply {
            writeBytes(ByteArray(32) { 6 })
        }
        try {
            val project = DramaProject(
                id = "p_batch_multi",
                title = "批量定妆连产与声纹试听测试",
                genre = DramaGenre.GOD_OF_WAR,
                logline = "豪门逆袭"
            )
            val lead = CharacterAsset(
                id = "char_voice_1",
                projectId = project.id,
                name = "顾言",
                roleTag = "男主",
                appearancePrompt = "冷峻轮廓，黑色大衣",
                wardrobePrompt = "定制大衣"
            )
            val scene = SceneAsset(
                id = "scene_batch_1",
                projectId = project.id,
                name = "霓虹天台",
                environmentPrompt = "暴雨霓虹天台"
            )
            val ep = Episode(
                id = "ep_batch_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集：天台摊牌",
                synopsis = "暴雨摊牌",
                exportedVideoPath = exportedMp4.absolutePath
            )
            val shot = StoryboardShot(
                id = "shot_batch_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "天台特写",
                dialogue = "这一步棋，我等了三年。"
            )
            var batchArtProjectId: String? = null
            var multiEpCall: Triple<String, Boolean, Boolean>? = null
            var voiceAuditionCall: Pair<String, String>? = null

            composeRule.setContent {
                HuangguoTheme {
                    ProjectStudioScreen(
                        project = project,
                        characters = listOf(lead),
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
                        onBatchGenerateCharactersAndScenes = { projId ->
                            batchArtProjectId = projId
                            Result.success(1 to 1)
                        },
                        onAutoProduceAllEpisodes = { projId, burnSubtitles, enableAutoLipSync, _ ->
                            multiEpCall = Triple(projId, burnSubtitles, enableAutoLipSync)
                            Result.success(
                                MultiEpisodeProductionReport(
                                    totalEpisodes = 1,
                                    succeededEpisodes = 1,
                                    failedEpisodes = 0,
                                    totalShotsSucceeded = 1,
                                    totalVideosFailed = 0,
                                    episodeResults = emptyList()
                                )
                            )
                        },
                        onAuditionCharacterVoice = { charId, sampleLine ->
                            voiceAuditionCall = charId to sampleLine
                            Result.success(auditionAudio)
                        }
                    )
                }
            }

            // Storyboard tab: trigger multi-episode auto production
            scrollLazyListToText("自动制片与后台任务")
            composeRule.onNodeWithText("自动制片与后台任务").performClick()
            composeRule.onNodeWithText("全剧多集连产").performClick()
            composeRule.waitForIdle()
            assertEquals(Triple(project.id, true, false), multiEpCall)
            composeRule.onNodeWithText("全剧多集连产完成：成功 1/1 集，成片 1 镜").assertIsDisplayed()

            // Character & Scene tab: batch generate portraits/scenes and audition voice
            composeRule.onNodeWithText("角色场景").performClick()
            scrollLazyListToText("批量美术与配音")
            composeRule.onNodeWithText("批量美术与配音").performClick()
            composeRule.onNodeWithText("一键全员定妆+场景图").performClick()
            composeRule.waitForIdle()
            assertEquals(project.id, batchArtProjectId)
            composeRule.onNodeWithText("已完成批量生图：角色定妆照 1 张、场景概念图 1 张").assertIsDisplayed()

            scrollLazyListToText("试听声纹")
            composeRule.onNodeWithText("试听声纹").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(lead.id to "", voiceAuditionCall)
            composeRule.onNodeWithText("已生成角色「顾言」声纹试听").assertIsDisplayed()

            // Assemble & Publish tab: preview exported MP4
            composeRule.onNodeWithText("合成发布").performClick()
            scrollLazyListToText("交付、质检与工程备份")
            composeRule.onNodeWithText("交付、质检与工程备份").performClick()
            scrollLazyListToText("预览成片 MP4")
            composeRule.onNodeWithText("预览成片 MP4").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("成片审片台").assertIsDisplayed()
            composeRule.onNodeWithText("关闭预演").performClick()
        } finally {
            exportedMp4.delete()
            auditionAudio.delete()
        }
    }

    @Test
    fun projectStudioNovelSplitTailFrameAndBackgroundQueueWork() {
        val project = DramaProject(
            id = "p_novel_tail",
            title = "长小说拆集与尾帧队列测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "豪门逆袭"
        )
        val ep1 = Episode(
            id = "ep_nt_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集：暴雨归来",
            synopsis = "主角暴雨夜归来"
        )
        val shot1 = StoryboardShot(
            id = "shot_nt_1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "暴雨夜街头远景",
            dialogue = "我回来了。"
        )
        val shot2 = StoryboardShot(
            id = "shot_nt_2",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "主角推门特写",
            dialogue = "这笔账该算了。"
        )
        var shotsState by mutableStateOf(listOf(shot1, shot2))
        var novelSplitCall: Triple<String, String, Int>? = null
        var bgProdEpId: String? = null
        var backgroundLipSync = false
        var extractTailShotId: String? = null
        var lastFrameUpdateCall: Pair<String, String>? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = listOf(ep1),
                    allShots = shotsState,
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
                    onImportNovelSplitEpisodes = { projId, novelText, epCount ->
                        novelSplitCall = Triple(projId, novelText, epCount)
                        Result.success(listOf(ep1))
                    },
                    onEnqueueProductionWithOptions = { epId, lipSync ->
                        bgProdEpId = epId
                        backgroundLipSync = lipSync
                        "work_bg_123"
                    },
                    onExtractPrevTailFrame = { shotId ->
                        extractTailShotId = shotId
                        Result.success(shot2.copy(firstFrameUrl = "https://cdn.example.com/tail_1.png"))
                    },
                    onUpdateShotLastFrame = { shotId, url ->
                        lastFrameUpdateCall = shotId to url
                        shotsState = shotsState.map {
                            if (it.id == shotId) it.copy(lastFrameUrl = url) else it
                        }
                    }
                )
            }
        }

        // 1. 剧本拆解 Tab：展开「导入长小说拆集」输入正文并拆分为多集
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("导入长小说拆集")
        composeRule.onNodeWithText("导入长小说拆集").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("粘贴小说或长剧本正文")
        composeRule.onNodeWithText("粘贴小说或长剧本正文").performTextInput("暴雨夜，陆沉舟推开顾家大门，全场震惊。")
        scrollLazyListToText("5集")
        composeRule.onNodeWithText("5集").performClick()
        scrollLazyListToText("一键拆分为多集")
        composeRule.onNodeWithText("一键拆分为多集").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(project.id, "暴雨夜，陆沉舟推开顾家大门，全场震惊。", 5), novelSplitCall)
        composeRule.onNodeWithText("已从长小说拆出 1 集剧本与分镜！").assertIsDisplayed()

        // 2. 分镜出片 Tab：后台挂起制片 + 第 2 镜衔接上一镜尾帧 + 锁定尾帧
        composeRule.onNodeWithText("分镜出片").performClick()
        scrollLazyListToText("自动制片与后台任务")
        composeRule.onNodeWithText("自动制片与后台任务").performClick()
        composeRule.onNodeWithText("自动对口型：关").performClick()
        composeRule.onNodeWithText("后台挂起制片").performClick()
        composeRule.waitForIdle()
        assertEquals(ep1.id, bgProdEpId)
        assertEquals(true, backgroundLipSync)
        composeRule.onNodeWithText("已加入后台制片队列", substring = true).assertIsDisplayed()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("衔接上一镜尾帧"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("衔接上一镜尾帧").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(shot2.id, extractTailShotId)
        composeRule.onNodeWithText("已提取上一镜尾帧作为镜 #2 首帧！").assertIsDisplayed()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("镜 #1"))
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("锁定尾帧").onFirst().performClick()
        composeRule.onNodeWithText("尾帧参考图 URL").performTextInput("https://cdn.example.com/end_frame.jpg")
        composeRule.onNodeWithText("保存尾帧").performClick()
        composeRule.waitForIdle()
        assertEquals(shot1.id to "https://cdn.example.com/end_frame.jpg", lastFrameUpdateCall)
        composeRule.onNodeWithText("已锁尾帧").assertIsDisplayed()

        // 3. 合成发布 Tab：片尾悬念尾卡与胶片调色快捷切换
        composeRule.onNodeWithText("合成发布").performClick()
        scrollLazyListToText("画面、字幕与配乐")
        composeRule.onNodeWithText("画面、字幕与配乐").performClick()
        scrollLazyListToText("片尾悬念尾卡", substring = true)
        composeRule.onNodeWithText("片尾悬念尾卡", substring = true).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("片尾悬念尾卡：开").assertIsDisplayed()
        composeRule.onNodeWithText("已开启片尾悬念尾卡", substring = true).assertIsDisplayed()

        composeRule.onNodeWithText("胶片调色：自然原片").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("胶片调色：暖金豪门").assertIsDisplayed()
        composeRule.onNodeWithText("胶片调色已切换：暖金豪门").assertIsDisplayed()
    }

    @Test
    fun projectStudioAssemblePassesEndCardAndFilmColorGradeOptions() {
        val tempClip = File.createTempFile("smoke_opt_clip_", ".mp4").apply {
            writeBytes(ByteArray(32) { 7 })
        }
        try {
            val project = DramaProject(
                id = "p_asm_opts",
                title = "高级合成选项透传测试",
                genre = DramaGenre.ANCIENT_MYSTERY,
                logline = "悬疑反转"
            )
            val ep = Episode(
                id = "ep_asm_opts_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集 暗夜迷踪",
                synopsis = "暴雨夜悬疑开场"
            )
            val shot = StoryboardShot(
                id = "shot_asm_opts_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "霓虹雨巷特写",
                dialogue = "真相就在门后。",
                status = ShotStatus.COMPLETED,
                localVideoPath = tempClip.absolutePath
            )
            var legacyAssembleCalled = false
            var capturedEpisodeId: String? = null
            var capturedBurnSubtitles: Boolean? = null
            var capturedBgmFile: File? = null
            var capturedBgmVolume: Float? = null
            var capturedIncludeEndCard: Boolean? = null
            var capturedColorGrade: FilmColorGrade? = null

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
                        onAssembleEpisode = { _, _, _, _ ->
                            legacyAssembleCalled = true
                            Result.failure(UnsupportedOperationException())
                        },
                        onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                        onSpeakDialogue = {},
                        onGoToModelHub = {},
                        onOpenTheater = {},
                        onAssembleEpisodeWithOptions = { epId, burnSubtitles, bgmFile, bgmVolume, includeEndCard, colorGrade ->
                            capturedEpisodeId = epId
                            capturedBurnSubtitles = burnSubtitles
                            capturedBgmFile = bgmFile
                            capturedBgmVolume = bgmVolume
                            capturedIncludeEndCard = includeEndCard
                            capturedColorGrade = colorGrade
                            Result.success("/tmp/out_opts.mp4")
                        }
                    )
                }
            }

            composeRule.onNodeWithText("合成发布").performClick()
            scrollLazyListToText("画面、字幕与配乐")
            composeRule.onNodeWithText("画面、字幕与配乐").performClick()
            scrollLazyListToText("片尾悬念尾卡：关")
            composeRule.onNodeWithText("片尾悬念尾卡：关").performClick()
            composeRule.waitForIdle()
            scrollLazyListToText("片尾悬念尾卡：开")
            composeRule.onNodeWithText("片尾悬念尾卡：开").performClick()
            composeRule.waitForIdle()
            scrollLazyListToText("片尾悬念尾卡：关")
            composeRule.onNodeWithText("片尾悬念尾卡：关").assertIsDisplayed()

            composeRule.onNodeWithText("胶片调色：自然原片").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("胶片调色：暖金豪门").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("胶片调色：冷青悬疑").assertIsDisplayed()

            scrollLazyListToText("轻柔 20%")
            composeRule.onNodeWithText("轻柔 20%").performClick()
            scrollLazyListToText("合成导出 MP4")
            composeRule.onNodeWithText("合成导出 MP4").performClick()
            answerMissingVoiceoverPrompt()
            composeRule.waitForIdle()

            assertFalse(legacyAssembleCalled)
            assertEquals(ep.id, capturedEpisodeId)
            assertEquals(true, capturedBurnSubtitles)
            assertEquals(null, capturedBgmFile)
            assertEquals(0.20f, capturedBgmVolume ?: 0f, 0.001f)
            assertEquals(false, capturedIncludeEndCard)
            assertEquals(FilmColorGrade.COLD_NOIR, capturedColorGrade)
        } finally {
            tempClip.delete()
        }
    }

    @Test
    fun projectStudioShowsCostEstimateTimelineAndBackupExport() {
        val project = DramaProject(
            id = "p_cost_tl_backup",
            title = "成本时间轴与工程备份测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "暴雨夜豪门对峙"
        )
        val ep = Episode(
            id = "ep_ctb_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集 摊牌时刻",
            synopsis = "主角亮明底牌"
        )
        val shot1 = StoryboardShot(
            id = "shot_ctb_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "霓虹雨夜大厅全景",
            dialogue = "今晚谁也别想走。"
        )
        val shot2 = StoryboardShot(
            id = "shot_ctb_2",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "主角特写冷笑",
            dialogue = "证据都在这里。"
        )
        var estimatedEpisodeId: String? = null
        var estimatedLipSync: Boolean? = null
        var exportedBackupProjectId: String? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = listOf(ep),
                    allShots = listOf(shot1, shot2),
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
                    onEstimateEpisodeWithOptions = { epId, lipSync ->
                        estimatedEpisodeId = epId
                        estimatedLipSync = lipSync
                        ProductionCostEstimate(
                            episodeCount = 1,
                            shotCount = 2,
                            pendingVideoShots = 2,
                            totalVideoSeconds = 10,
                            estimatedImageCalls = 2,
                            estimatedTtsChars = 14,
                            estimatedLipSyncShots = 1,
                            estimatedDurationSeconds = 95,
                            estimatedCostCny = 12.50,
                            providerLabel = "Seedance 2.0",
                            breakdown = listOf(
                                "视频生成 2镜：¥10.00",
                                "生图与配音对口型：¥2.50"
                            )
                        )
                    },
                    onExportProjectBackup = { projId ->
                        exportedBackupProjectId = projId
                        Result.success(
                            ProjectBackupSummary(
                                projectId = projId,
                                projectTitle = project.title,
                                episodeCount = 1,
                                characterCount = 2,
                                sceneCount = 1,
                                shotCount = 2,
                                filePath = "/tmp/huangguo_backup_ctb.json"
                            )
                        )
                    }
                )
            }
        }

        // 1. 分镜出片 Tab：触发「预估出片成本」并验证费用、耗时与明细展示
        scrollLazyListToText("自动制片与后台任务")
        composeRule.onNodeWithText("自动制片与后台任务").performClick()
        composeRule.onNodeWithText("自动对口型：关").performClick()
        composeRule.onNodeWithText("预估出片成本").performClick()
        composeRule.waitForIdle()
        assertEquals(ep.id, estimatedEpisodeId)
        assertEquals(true, estimatedLipSync)
        composeRule.onNodeWithText("Seedance 2.0 · 预估费用 ¥12.50 · 预计耗时 1分35秒").assertIsDisplayed()
        composeRule.onNodeWithText("• 视频生成 2镜：¥10.00").assertIsDisplayed()
        scrollLazyListToText("自动对口型：开")
        composeRule.onNodeWithText("自动对口型：开").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("• 视频生成 2镜：¥10.00").assertDoesNotExist()

        // 2. 合成发布 Tab：渲染「可视化多轨时间轴」并滚动触发「导出项目工程备份 (.json)」
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("可视化多轨时间轴").assertIsDisplayed()

        scrollLazyListToText("交付、质检与工程备份")
        composeRule.onNodeWithText("交付、质检与工程备份").performClick()
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("导出项目工程备份 (.json)"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("导出项目工程备份 (.json)").performClick()
        composeRule.waitForIdle()

        assertEquals(project.id, exportedBackupProjectId)
        composeRule.onNodeWithText(
            "项目工程备份已导出：/tmp/huangguo_backup_ctb.json（1集 · 2角色 · 1场景 · 2镜）"
        ).assertIsDisplayed()
    }

    @Test
    fun projectStudioShowsRetryFailedShotsButtonAndOmitsLegacyTheaterPreview() {
        val project = DramaProject(
            id = "p_retry_1",
            title = "失败重试测试剧",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "测试重试"
        )
        val ep = Episode(
            id = "ep_retry_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集 反杀",
            synopsis = "反杀"
        )
        val failedShot = StoryboardShot(
            id = "shot_fail_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "雨夜特写",
            dialogue = "开始反击",
            status = ShotStatus.FAILED
        )
        var retriedEpisodeId: String? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = listOf(ep),
                    allShots = listOf(failedShot),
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
                    onRetryFailedShots = { epId ->
                        retriedEpisodeId = epId
                        Result.success(1)
                    }
                )
            }
        }

        composeRule.onNodeWithText("重试失败分镜 (1)").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(ep.id, retriedEpisodeId)
        composeRule.onNodeWithText("已重试 1 个失败分镜").assertIsDisplayed()

        // Switch to Assemble tab and verify legacy theater preview strip is gone
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("前往剧场预览").assertDoesNotExist()
        composeRule.onNodeWithText("本地剧场预览（次要）").assertDoesNotExist()
    }

    @Test
    fun projectStudioAudioFirstSplitAndRenderCacheToggleWork() {
        val tempClip = File.createTempFile("smoke_cache_clip_", ".mp4").apply {
            writeBytes(ByteArray(32) { 5 })
        }
        try {
            val project = DramaProject(
                id = "p_audio_first",
                title = "有声书切镜与缓存测试项目",
                genre = DramaGenre.ANCIENT_MYSTERY,
                logline = "雨夜密案"
            )
            val ep = Episode(
                id = "ep_af_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集 序幕",
                synopsis = "序幕"
            )
            val shot = StoryboardShot(
                id = "shot_af_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "雨夜青石板巷全景",
                dialogue = "风起于青萍之末。",
                status = ShotStatus.COMPLETED,
                localVideoPath = tempClip.absolutePath
            )
            var capturedTitle: String? = null
            var capturedSubtitleText: String? = null
            var capturedReuseCache: Boolean? = null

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
                        onImportAudioFirstChapter = { title, _, subtitleText, _ ->
                            capturedTitle = title
                            capturedSubtitleText = subtitleText
                            Result.success(
                                Episode(
                                    id = ep.id,
                                    projectId = project.id,
                                    episodeNumber = 2,
                                    title = title.ifBlank { "第2集 有声书切镜章" },
                                    synopsis = "有声书自动切镜生成"
                                )
                            )
                        },
                        onAssembleEpisodeWithCache = { _, _, _, _, _, _, _, _, _, reuseCachedIfUnchanged, _ ->
                            capturedReuseCache = reuseCachedIfUnchanged
                            Result.success("/tmp/cached_out.mp4")
                        }
                    )
                }
            }

            val sampleSrt = "1\n00:00:00,000 --> 00:00:04,000\n深夜雨声敲打窗棂。"

            // 1. 剧本拆解 Tab：展开「有声书自动切镜 (Audio-First)」，输入 SRT 字幕并触发建章
            composeRule.onNodeWithText("剧本拆解").performClick()
            composeRule.waitForIdle()
            scrollLazyListToText("高级剧本与卷轴工具")
            composeRule.onNodeWithText("高级剧本与卷轴工具").performClick()
            scrollLazyListToText("有声书自动切镜 (Audio-First)")
            composeRule.onNodeWithText("有声书自动切镜 (Audio-First)").performClick()
            composeRule.waitForIdle()

            scrollLazyListToText("SRT/LRC 字幕粘贴（可选，留空按 WAV 静音能量自动切镜）")
            composeRule.onNodeWithText("SRT/LRC 字幕粘贴（可选，留空按 WAV 静音能量自动切镜）")
                .performTextInput(sampleSrt)
            composeRule.waitForIdle()

            scrollLazyListToText("开始切镜建章")
            composeRule.onNodeWithText("开始切镜建章").performClick()
            composeRule.waitForIdle()

            assertEquals("", capturedTitle)
            assertEquals(sampleSrt, capturedSubtitleText)

            // 2. 合成发布 Tab：验证「复用未变更渲染缓存」默认开启、可切换，并透传到合成回调
            composeRule.onNodeWithText("合成发布").performClick()
            composeRule.waitForIdle()
            scrollLazyListToText("复用未变更渲染缓存")
            composeRule.onNodeWithText("复用未变更渲染缓存").assertIsDisplayed()
            composeRule.onNodeWithText("输入未变时秒级复用上次成片").assertIsDisplayed()
            composeRule.onNodeWithText("已开启").assertIsDisplayed()

            composeRule.onNodeWithText("复用未变更渲染缓存").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("已关闭").assertIsDisplayed()

            scrollLazyListToText("合成导出 MP4")
            composeRule.onNodeWithText("合成导出 MP4").performClick()
            answerMissingVoiceoverPrompt()
            composeRule.waitForIdle()
            assertEquals(false, capturedReuseCache)
        } finally {
            tempClip.delete()
        }
    }

    @Test
    fun projectStudioWave2DirectorToolsWork() {
        val project = DramaProject(
            id = "p_wave2",
            title = "Wave2 导演工具测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "双强悬疑"
        )
        val ep = Episode(
            id = "ep_w2_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集 暗潮",
            synopsis = "开篇"
        )
        val shot = StoryboardShot(
            id = "shot_w2_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "陆沉舟在雨夜街头回眸",
            dialogue = "陆沉舟，你逃不掉。"
        )
        val lead = CharacterAsset(
            id = "char_w2_1",
            projectId = project.id,
            name = "陆沉舟",
            roleTag = "男主",
            appearancePrompt = "剑眉星目",
            wardrobePrompt = "黑风衣"
        )

        var savedSnapshotEpId: String? = null
        var previewFindText: String? = null
        var appliedReplaceScope: BatchReplaceFieldScope? = null
        var turnaroundCharId: String? = null
        var updatedVoiceSpeed: Pair<String, Float>? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = listOf(lead),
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
                    wave2Actions = ProjectStudioWave2Actions(
                        onSaveEpisodeSnapshot = { _, epId, label ->
                            savedSnapshotEpId = epId
                            Result.success(
                                EpisodeSnapshot(
                                    id = "snap_1",
                                    projectId = project.id,
                                    episodeId = epId,
                                    label = label,
                                    shotCount = 1,
                                    totalDurationSeconds = 5
                                )
                            )
                        },
                        onPreviewBatchReplace = { _, _, findText, _, _, _ ->
                            previewFindText = findText
                            BatchReplacePreview(
                                matchedShotCount = 2,
                                skippedLockedShotCount = 1,
                                totalOccurrences = 3,
                                samplePreviews = listOf("镜#1: 陆沉舟 -> 沈砚舟")
                            )
                        },
                        onApplyBatchReplace = { _, _, _, _, scope, _ ->
                            appliedReplaceScope = scope
                            Result.success(
                                BatchReplacePreview(
                                    matchedShotCount = 2,
                                    skippedLockedShotCount = 1,
                                    totalOccurrences = 3
                                )
                            )
                        },
                        onGenerateCharacterTurnaround = { _, charId ->
                            turnaroundCharId = charId
                            Result.success(File("turnaround_char_w2_1.png"))
                        },
                        onUpdateCharacterVoiceSpeed = { charId, speed ->
                            updatedVoiceSpeed = charId to speed
                            speed
                        }
                    )
                )
            }
        }

        // 1. 分镜 Tab：展开「历史快照」并保存当前快照
        composeRule.onNodeWithText("历史快照").performScrollTo().performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("保存当前快照")
        composeRule.onNodeWithText("保存当前快照").performClick()
        composeRule.waitForIdle()
        assertEquals(ep.id, savedSnapshotEpId)
        scrollLazyListToText("一键回滚")
        composeRule.onNodeWithText("一键回滚").assertIsDisplayed()

        // 2. 分镜 Tab：展开「批量替换」并触发预览与执行替换
        scrollLazyListToText("批量替换")
        composeRule.onNodeWithText("批量替换").performScrollTo().performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("查找词")
        composeRule.onNodeWithText("查找词").performTextInput("陆沉舟")
        scrollLazyListToText("替换为")
        composeRule.onNodeWithText("替换为").performTextInput("沈砚舟")
        scrollLazyListToText("预览命中")
        composeRule.onNodeWithText("预览命中").performClick()
        composeRule.waitForIdle()
        assertEquals("陆沉舟", previewFindText)
        scrollLazyListToText("命中 2 镜", substring = true)
        composeRule.onNodeWithText("命中 2 镜（共 3 处）· 跳过已锁定 1 镜").assertIsDisplayed()

        scrollLazyListToText("执行替换")
        composeRule.onNodeWithText("执行替换").performClick()
        composeRule.waitForIdle()
        assertEquals(BatchReplaceFieldScope.ALL, appliedReplaceScope)

        // 3. 角色场景 Tab：生成三视图设定表与切换角色语速
        composeRule.onNodeWithText("角色场景").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("生成三视图设定表")
        composeRule.onNodeWithText("生成三视图设定表").performClick()
        composeRule.waitForIdle()
        assertEquals(lead.id, turnaroundCharId)
        scrollLazyListToText("已生成三视图")
        composeRule.onNodeWithText("已生成三视图").assertIsDisplayed()

        scrollLazyListToText("1.15x")
        composeRule.onNodeWithText("1.15x").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(lead.id, updatedVoiceSpeed?.first)
        assertEquals(1.15f, updatedVoiceSpeed?.second ?: 0f, 0.001f)
    }

    @Test
    fun modelHubCircuitBreakerHealthPanelWork() {
        val configs = listOf(
            VideoModelConfig(providerType = VideoProviderType.SEEDANCE),
            VideoModelConfig(providerType = VideoProviderType.KLING)
        )
        val healthStatuses = listOf(
            ProviderHealthStatus(
                providerId = VideoProviderType.SEEDANCE.id,
                state = CircuitState.OPEN,
                consecutiveFailures = 3,
                remainingCooldownMs = 45_000L,
                lastError = "HTTP 429 Too Many Requests"
            ),
            ProviderHealthStatus(
                providerId = VideoProviderType.KLING.id,
                state = CircuitState.CLOSED,
                consecutiveFailures = 0,
                remainingCooldownMs = 0L,
                lastError = ""
            )
        )
        var resetCalled = false
        var resetProviderId: String? = "NOT_CALLED"

        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = configs,
                    activeDefaultProviderId = VideoProviderType.SEEDANCE.id,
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
                    providerHealthStatuses = healthStatuses,
                    onResetProviderCircuit = { providerId ->
                        resetCalled = true
                        resetProviderId = providerId
                    }
                )
            }
        }

        scrollLazyListToText("视频引擎健康与熔断状态")
        composeRule.onNodeWithText("视频引擎健康与熔断状态").assertIsDisplayed()
        scrollLazyListToText("冷却熔断")
        composeRule.onNodeWithText("冷却熔断").assertIsDisplayed()
        scrollLazyListToText("全部重置")
        composeRule.onNodeWithText("全部重置").performClick()
        composeRule.waitForIdle()
        assertTrue(resetCalled)
        assertEquals(null, resetProviderId)
    }
}
