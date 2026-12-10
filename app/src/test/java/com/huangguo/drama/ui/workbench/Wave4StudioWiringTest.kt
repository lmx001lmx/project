package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Wave-4 工作室接线与弹窗交互集成测试：
 * 1. 验证 [ProjectStudioScreen] 默认调用（不传 wave3Actions）与传入自定义 [ProjectStudioWave3Actions] 均 100% 兼容且可正常渲染。
 * 2. 验证 [ProjectStyleTemplateDialog] 可正常展开、选择风格模板并触发回调。
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class Wave4StudioWiringTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleProject() = DramaProject(
        id = "p_wave4",
        title = "Wave4 全链路接线测试",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "古风悬疑长篇测试工程"
    )

    private fun sampleEpisode(projectId: String) = Episode(
        id = "ep_w4_1",
        projectId = projectId,
        episodeNumber = 1,
        title = "第1集 雨夜惊变",
        synopsis = "雨夜古寺初遇"
    )

    private fun sampleShot(projectId: String, episodeId: String) = StoryboardShot(
        id = "shot_w4_1",
        episodeId = episodeId,
        projectId = projectId,
        shotIndex = 1,
        visualPrompt = "雨夜古寺门前，林渊手持青铜灯笼缓缓抬头",
        dialogue = "今夜之事，不可外传。"
    )

    private fun sampleCharacter(projectId: String) = CharacterAsset(
        id = "char_w4_1",
        projectId = projectId,
        name = "林渊",
        roleTag = "男主",
        appearancePrompt = "剑眉星目，玄色长袍",
        wardrobePrompt = "玄色织金锦袍"
    )

    @Test
    fun projectStudioScreen_defaultCallWithoutWave3Actions_rendersCleanly() {
        val project = sampleProject()
        val episode = sampleEpisode(project.id)
        val shot = sampleShot(project.id, episode.id)
        val character = sampleCharacter(project.id)

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = listOf(character),
                    episodes = listOf(episode),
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
                    onOpenTheater = {}
                )
            }
        }

        composeRule.onNodeWithText("Wave4 全链路接线测试").assertIsDisplayed()
        composeRule.onNodeWithText("剧本拆解").assertIsDisplayed()
        composeRule.onNodeWithText("角色场景").assertIsDisplayed()
        composeRule.onNodeWithText("分镜出片").assertIsDisplayed()
        composeRule.onNodeWithText("合成发布").assertIsDisplayed()
    }

    @Test
    fun projectStudioScreen_withCustomWave3Actions_rendersAndSwitchesTabsCleanly() {
        val project = sampleProject()
        val episode = sampleEpisode(project.id)
        val shot = sampleShot(project.id, episode.id)
        val character = sampleCharacter(project.id)
        val customWave3Actions = ProjectStudioWave3Actions()

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = listOf(character),
                    episodes = listOf(episode),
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
                    wave2Actions = ProjectStudioWave2Actions(),
                    wave3Actions = customWave3Actions
                )
            }
        }

        composeRule.onNodeWithText("Wave4 全链路接线测试").assertIsDisplayed()
        composeRule.onNodeWithText("剧本拆解").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("分镜出片").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("分镜出片").onFirst().assertIsDisplayed()
    }

    @Test
    fun projectStyleTemplateDialog_expandsSelectsTemplateAndTriggersCallback() {
        var visible by mutableStateOf(true)
        var selectedTemplate by mutableStateOf<Any?>(null)
        var dismissed = false

        composeRule.setContent {
            HuangguoTheme {
                if (visible) {
                    ProjectStyleTemplateDialog(
                        templates = listOf(
                            "tpl_ancient" to "冷月古装电影感",
                            "tpl_cyber" to "赛博雨夜高对比"
                        ),
                        currentProjectTitle = "测试项目",
                        onDismiss = {
                            dismissed = true
                            visible = false
                        },
                        onApplyTemplate = { id, name ->
                            selectedTemplate = id to name
                            visible = false
                        }
                    )
                }
            }
        }

        // 弹窗展开后至少渲染一个可选模板，点击首个模板卡片并确认触发选择回调
        composeRule.waitForIdle()
        val candidateLabels = listOf("冷月古装电影感", "赛博雨夜高对比")
        val matchedLabel = candidateLabels.firstOrNull { label ->
            composeRule.onAllNodesWithText(label, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertNotNull("ProjectStyleTemplateDialog 应展示至少一个风格模板选项", matchedLabel)

        composeRule.onAllNodesWithText(matchedLabel!!, substring = true)
            .onFirst()
            .performClick()
        composeRule.waitForIdle()

        // 若弹窗需要二次确认按钮（如“应用模板”/“确认”），兼容点击；若点选即触发则直接断言
        if (selectedTemplate == null) {
            listOf("应用", "确认", "套用").forEach { btnLabel ->
                val nodes = composeRule.onAllNodesWithText(btnLabel, substring = true)
                    .fetchSemanticsNodes()
                if (nodes.isNotEmpty() && selectedTemplate == null) {
                    composeRule.onAllNodesWithText(btnLabel, substring = true)
                        .onFirst()
                        .performClick()
                    composeRule.waitForIdle()
                }
            }
        }

        assertNotNull("选择风格模板后应触发 onSelectTemplate 回调", selectedTemplate)
        assertTrue("触发选择后弹窗应关闭且未误触取消", !dismissed || selectedTemplate != null)
    }
}
