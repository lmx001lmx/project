package com.huangguo.drama.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class StudioMegaClosureUiTest {

    @get:Rule
    val composeRule = createComposeRule()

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

    private fun sampleProject() = DramaProject(
        id = "proj_mega_1",
        title = "长篇玄幻测试剧",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "雨夜古楼，少年执剑破局"
    )

    private fun sampleEpisodes(projectId: String) = listOf(
        Episode(
            id = "ep_1",
            projectId = projectId,
            episodeNumber = 1,
            title = "第一章 初入重楼",
            synopsis = "主角踏入雨夜重楼",
            exportedVideoPath = "/tmp/ep1_done.mp4",
            storyMemorySummary = "主角拿到青铜钥匙",
            sourceNovelText = "“谁敢挡我！”林默拔剑而出，重楼之上雷声轰鸣。"
        ),
        Episode(
            id = "ep_2",
            projectId = projectId,
            episodeNumber = 2,
            title = "第二章 暗潮涌动",
            synopsis = "反派在暗处设下埋伏",
            exportedVideoPath = "",
            storyMemorySummary = "",
            sourceNovelText = "苏晚晴低声道：“小心身后。”"
        )
    )

    @Test
    fun lowDiskSpaceWarning_initialEpisodeAndActiveEpisodeChanged() {
        val project = sampleProject()
        val episodes = sampleEpisodes(project.id)
        var switchedEpisodeId = ""

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = episodes,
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
                    initialEpisodeId = "ep_1",
                    onActiveEpisodeChanged = { switchedEpisodeId = it },
                    availableDiskSpaceBytes = 128L * 1024L * 1024L
                )
            }
        }

        composeRule.onNodeWithText("存储空间不足预警：剩余仅 128 MB", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("跳至首个未成片章").performClick()
        composeRule.waitForIdle()
        assertEquals("ep_2", switchedEpisodeId)
    }

    @Test
    fun storyboardTab_statusFilter_duplicateShot_takesAndCompiledPrompt() {
        val project = sampleProject()
        val episodes = sampleEpisodes(project.id)
        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = "ep_1",
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "第一镜已成片且锁定",
                dialogue = "台词一",
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "shot_2",
                episodeId = "ep_1",
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "第二镜生成失败待重绘",
                dialogue = "台词二",
                status = ShotStatus.FAILED
            )
        )
        var duplicatedShotId = ""
        var restoredTakePath = ""
        var previewedShotId = ""

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = episodes,
                    allShots = shots,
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
                    initialEpisodeId = "ep_1",
                    lockedShotIds = setOf("shot_1"),
                    onDuplicateShot = { shotId ->
                        duplicatedShotId = shotId
                        Result.success(shots.first().copy(id = "shot_3", shotIndex = 3))
                    },
                    onListShotTakes = { shotId ->
                        if (shotId == "shot_1") {
                            listOf(ShotTakeRecord("/tmp/take_v1.mp4", 1_700_000_000_000L, "版本 v1"))
                        } else {
                            emptyList()
                        }
                    },
                    onRestoreShotTake = { _, takePath ->
                        restoredTakePath = takePath
                        Result.success(shots.first())
                    },
                    onPreviewCompiledPrompt = { _, shotId ->
                        previewedShotId = shotId
                        Result.success(
                            CompiledPromptPreview(
                                positivePrompt = "35mm live-action shot of Lin Mo in rain",
                                negativePrompt = "blurry, deformed hands",
                                estimatedTokens = 42
                            )
                        )
                    }
                )
            }
        }
        composeRule.onNodeWithText("分镜出片").performClick()
        composeRule.waitForIdle()

        // Filter: 失败 -> only shot_2 visible
        composeRule.onNodeWithText("失败").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("第二镜生成失败待重绘")
        composeRule.onNodeWithText("第二镜生成失败待重绘").assertIsDisplayed()
        composeRule.onAllNodesWithText("第一镜已成片且锁定").assertCountEquals(0)

        // Filter: 已锁定 -> only shot_1 visible
        scrollLazyListToText("已锁定")
        composeRule.onNodeWithText("已锁定").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("第一镜已成片且锁定")
        composeRule.onNodeWithText("第一镜已成片且锁定").assertIsDisplayed()
        composeRule.onAllNodesWithText("第二镜生成失败待重绘").assertCountEquals(0)

        // Duplicate shot
        scrollLazyListToText("克隆分镜")
        composeRule.onNodeWithText("克隆分镜").performClick()
        composeRule.waitForIdle()
        assertEquals("shot_1", duplicatedShotId)

        // Expand Takes & restore
        scrollLazyListToText("历史版本 (Take)")
        composeRule.onNodeWithText("历史版本 (Take)").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("恢复此版")
        composeRule.onNodeWithText("恢复此版").performClick()
        composeRule.waitForIdle()
        assertEquals("/tmp/take_v1.mp4", restoredTakePath)

        // Compiled prompt preview
        scrollLazyListToText("查看最终提示词")
        composeRule.onNodeWithText("查看最终提示词").performClick()
        composeRule.waitForIdle()
        assertEquals("shot_1", previewedShotId)
        scrollLazyListToText("约 42 tokens", substring = true)
        composeRule.onNodeWithText("约 42 tokens", substring = true).assertIsDisplayed()
    }

    @Test
    fun scriptTab_fidelityCheck_storyMemoryEdit_andGlossarySave() {
        val project = sampleProject()
        val episodes = sampleEpisodes(project.id)
        var analyzedEpisodeId = ""
        var savedMemoryPair: Pair<String, String>? = null
        var savedGlossary: ProjectGlossaryConfig? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = episodes,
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
                    initialEpisodeId = "ep_1",
                    onAnalyzeNovelFidelity = { epId ->
                        analyzedEpisodeId = epId
                        Result.success(
                            NovelFidelityReport(
                                dialogueCoveragePercent = 88,
                                missingCharacterNames = listOf("苏晚晴"),
                                estimatedTotalDurationSec = 45,
                                shotCount = 9,
                                suggestions = listOf("建议为第3镜补充苏晚晴角色绑定"),
                                summary = "原著还原度较高"
                            )
                        )
                    },
                    onUpdateEpisodeStoryMemory = { epId, summary ->
                        savedMemoryPair = epId to summary
                        Result.success(episodes.first().copy(storyMemorySummary = summary))
                    },
                    projectGlossary = ProjectGlossaryConfig(
                        pronunciationMap = mapOf("重楼" to "崇楼"),
                        customNegativePrompt = "anime, cartoon"
                    ),
                    onSaveProjectGlossary = { _, cfg ->
                        savedGlossary = cfg
                    }
                )
            }
        }

        // Switch to 剧本拆解 tab
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()

        // Fidelity check
        scrollLazyListToText("原著忠实度核对")
        composeRule.onNodeWithText("原著忠实度核对").performClick()
        composeRule.waitForIdle()
        assertEquals("ep_1", analyzedEpisodeId)
        scrollLazyListToText("对白覆盖率 88%", substring = true)
        composeRule.onAllNodesWithText("对白覆盖率 88%", substring = true).onFirst().assertIsDisplayed()
        scrollLazyListToText("漏绑角色：苏晚晴")
        composeRule.onNodeWithText("漏绑角色：苏晚晴").assertIsDisplayed()

        // Story memory editor
        scrollLazyListToText("跨章连贯记忆")
        composeRule.onNodeWithText("跨章连贯记忆").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("本章核心剧情与人物状态记忆")
        composeRule.onNodeWithText("主角拿到青铜钥匙").performTextClearance()
        composeRule.onNodeWithText("本章核心剧情与人物状态记忆").performTextInput("林默夺得古剑并结识苏晚晴")
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        scrollLazyListToText("保存跨章记忆")
        composeRule.onNodeWithText("保存跨章记忆").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("ep_1" to "林默夺得古剑并结识苏晚晴", savedMemoryPair)

        // Glossary card
        scrollLazyListToText("读音词典 & 全局负向词")
        composeRule.onNodeWithText("展开配置").performScrollTo().performClick()
        composeRule.waitForIdle()
        val verticalList = composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst()
        repeat(3) {
            verticalList.performTouchInput { swipeUp() }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithText("保存词典与负向词").performClick()
        composeRule.waitForIdle()
        assertEquals("崇楼", savedGlossary?.pronunciationMap?.get("重楼"))
        assertEquals("anime, cartoon", savedGlossary?.customNegativePrompt)
    }

    @Test
    fun characterSceneTab_unusedAssetCleanup_appearanceIndex_andSceneVariant() {
        val project = sampleProject()
        val episodes = sampleEpisodes(project.id)
        val characters = listOf(
            CharacterAsset(
                id = "char_1",
                projectId = project.id,
                name = "林默",
                roleTag = "男主",
                appearancePrompt = "剑眉星目黑衣青年",
                wardrobePrompt = "玄色长袍"
            )
        )
        val scenes = listOf(
            SceneAsset(
                id = "scene_1",
                projectId = project.id,
                name = "重楼大殿",
                environmentPrompt = "雕梁画栋的古风大殿"
            )
        )
        var cleanedProjectId = ""
        var derivedTriple: Triple<String, String, String>? = null

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = characters,
                    episodes = episodes,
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
                    scenes = scenes,
                    characterAppearanceIndex = mapOf("char_1" to (listOf(1, 3) to 5)),
                    unusedProjectAssets = UnusedProjectAssets(
                        unusedCharacterIds = listOf("char_orphan_1"),
                        unusedSceneIds = listOf("scene_orphan_1")
                    ),
                    onCleanupUnusedAssets = { pid ->
                        cleanedProjectId = pid
                        Result.success(2)
                    },
                    onDeriveSceneVariant = { pid, sid, label ->
                        derivedTriple = Triple(pid, sid, label)
                        Result.success(scenes.first().copy(id = "scene_1_night", name = "重楼大殿（$label）"))
                    }
                )
            }
        }

        // Switch to 角色场景 tab
        composeRule.onNodeWithText("角色场景").performClick()
        composeRule.waitForIdle()

        // Unused assets cleanup banner
        composeRule.onNodeWithText("发现 2 个未引用角色/场景 · 一键清理").assertIsDisplayed()
        composeRule.onNodeWithText("发现 2 个未引用角色/场景 · 一键清理").performClick()
        composeRule.waitForIdle()
        assertEquals(project.id, cleanedProjectId)

        // Character appearance badge
        scrollLazyListToText("登场：第 1、3 章 · 共 5 镜")
        composeRule.onNodeWithText("登场：第 1、3 章 · 共 5 镜").assertIsDisplayed()

        // Scene variant derivation
        scrollLazyListToText("衍生雨夜")
        composeRule.onNodeWithText("衍生雨夜").performClick()
        composeRule.waitForIdle()
        assertEquals(Triple(project.id, "scene_1", "雨夜"), derivedTriple)
    }

    @Test
    fun assembleTab_qualityPresetWatermarkProAssemble_andDeliveryExports() {
        val project = sampleProject()
        val episodes = sampleEpisodes(project.id)
        val tempClip = File.createTempFile("mega_ui_shot_", ".mp4").apply {
            writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03))
            deleteOnExit()
        }
        val shots = listOf(
            StoryboardShot(
                id = "shot_ready_1",
                episodeId = "ep_1",
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "古楼雨夜全景",
                dialogue = "这一战无可避免",
                status = ShotStatus.COMPLETED,
                localVideoPath = tempClip.absolutePath
            )
        )

        var capturedWatermark: String? = null
        var capturedQuality: ExportQualityPreset? = null
        val renderingStates = mutableListOf<Boolean>()
        var audiobookEpId = ""
        var htmlEpId = ""
        var publishKitEpIds: List<String> = emptyList()
        var syncCalibratedEpId = ""

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = episodes,
                    allShots = shots,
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
                    initialEpisodeId = "ep_1",
                    onInspectAudioVideoSync = {
                        listOf(AudioVideoSyncIssue("shot_ready_1", 1, 5, 7.2, 2.2))
                    },
                    onCalibrateShotDurations = { epId ->
                        syncCalibratedEpId = epId
                        Result.success(1)
                    },
                    onExportAudiobook = { epId ->
                        audiobookEpId = epId
                        Result.success(File("/tmp/ep1.wav") to File("/tmp/ep1.lrc"))
                    },
                    onExportStoryboardHtml = { epId ->
                        htmlEpId = epId
                        Result.success(File("/tmp/ep1_director.html"))
                    },
                    onBuildPublishMetadataKit = { _, epIds ->
                        publishKitEpIds = epIds
                        Result.success("【标题】长篇玄幻测试剧\n00:00 第一章 初入重楼")
                    },
                    onAssembleEpisodePro = { _, _, _, _, _, _, _, watermark, preset, onProgress ->
                        capturedWatermark = watermark
                        capturedQuality = preset
                        onProgress(100)
                        Result.success("/tmp/pro_export.mp4")
                    },
                    onRenderingActiveChanged = { active ->
                        renderingStates.add(active)
                    }
                )
            }
        }

        // Switch to 合成发布 tab
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.waitForIdle()

        // Select 720p quality preset and enter watermark text
        scrollLazyListToText("720p 快速审片")
        composeRule.onNodeWithText("720p 快速审片").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("角落水印文案（选填，如 @工作室名）")
        composeRule.onNodeWithText("角落水印文案（选填，如 @工作室名）").performTextInput("@黄果导演室")
        composeRule.waitForIdle()

        // AV sync inspect & calibrate
        scrollLazyListToText("音画时长自检与校准")
        composeRule.onNodeWithText("音画时长自检与校准").performClick()
        composeRule.waitForIdle()
        scrollLazyListToText("一键校准时长")
        composeRule.onNodeWithText("一键校准时长").performClick()
        composeRule.waitForIdle()
        assertEquals("ep_1", syncCalibratedEpId)

        // Delivery exports: Audiobook, HTML Storyboard, Publish Metadata Kit
        scrollLazyListToText("导出有声剧 (.wav+.lrc)")
        composeRule.onNodeWithText("导出有声剧 (.wav+.lrc)").performClick()
        composeRule.waitForIdle()
        assertEquals("ep_1", audiobookEpId)

        scrollLazyListToText("导出图文导演表 (.html)")
        composeRule.onNodeWithText("导出图文导演表 (.html)").performClick()
        composeRule.waitForIdle()
        assertEquals("ep_1", htmlEpId)

        scrollLazyListToText("复制发布物料包")
        composeRule.onNodeWithText("复制发布物料包").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("ep_1"), publishKitEpIds)

        // Trigger Pro Assemble and verify watermark, quality preset, and renderingActiveChanged
        scrollLazyListToText("合成导出 MP4")
        composeRule.onNodeWithText("合成导出 MP4").performClick()
        composeRule.waitForIdle()
        assertEquals("@黄果导演室", capturedWatermark)
        assertEquals(ExportQualityPreset.DRAFT_720P, capturedQuality)
        assertTrue(renderingStates.contains(true))
        assertTrue(renderingStates.contains(false))
    }
}
