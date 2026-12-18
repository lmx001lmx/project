package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class Wave3UiIntegrationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun continuityTrackerPanelCollapsesExpandsAndTriggersAllCallbacks() {
        var states by mutableStateOf(
            listOf(
                ContinuityStateUiItem(
                    id = "c1",
                    category = ContinuityCategoryUi.INJURY,
                    subject = "林渊",
                    description = "左肩缠着渗血绷带",
                    startEpisodeIndex = 1,
                    isWarning = true,
                    warningMessage = "第 3 集分镜提示词未提及左肩绷带"
                ),
                ContinuityStateUiItem(
                    id = "c2",
                    category = ContinuityCategoryUi.WEATHER,
                    subject = "废寺外景",
                    description = "雷雨倾盆、石阶湿滑",
                    startEpisodeIndex = 2
                )
            )
        )
        var extractCount = 0
        val addedRecords = mutableListOf<Triple<ContinuityCategoryUi, String, String>>()
        val deletedIds = mutableListOf<String>()

        composeRule.setContent {
            HuangguoTheme {
                ContinuityTrackerPanel(
                    currentEpisodeIndex = 3,
                    activeStates = states,
                    warningCount = states.count { it.isWarning },
                    warningSummary = "检测到 1 处跨集伤痕连续性预警，请核对镜头提示词。",
                    onAddState = { cat, subject, desc ->
                        addedRecords += Triple(cat, subject, desc)
                        states = states + ContinuityStateUiItem(
                            id = "c_new_${addedRecords.size}",
                            category = cat,
                            subject = subject,
                            description = desc,
                            startEpisodeIndex = 3
                        )
                    },
                    onDeleteState = { id ->
                        deletedIds += id
                        states = states.filterNot { it.id == id }
                    },
                    onAutoExtractFromChapter = { extractCount++ }
                )
            }
        }

        // 初始展开：内容、预警徽标与两条激活状态均可见
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_CONTENT).assertIsDisplayed()
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_WARNING_BADGE, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("预警 1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("林渊").assertIsDisplayed()
        composeRule.onNodeWithText("废寺外景").assertIsDisplayed()

        // 折叠与再展开
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_HEADER).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_CONTENT).assertDoesNotExist()

        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_HEADER).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_CONTENT).assertIsDisplayed()

        // 触发“从章节正文自动抽取”
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_AUTO_EXTRACT_BTN).performClick()
        composeRule.waitForIdle()
        assertEquals(1, extractCount)

        // 展开新增表单并保存一条道具状态
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_TOGGLE_ADD_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_ADD_FORM).assertIsDisplayed()
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_CATEGORY_PREFIX}PROP").performClick()
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_INPUT_SUBJECT).performTextInput("苏晚")
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_INPUT_DESC).performTextInput("随身佩戴青玉佩")
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_CONFIRM_ADD_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(Triple(ContinuityCategoryUi.PROP, "苏晚", "随身佩戴青玉佩")),
            addedRecords
        )
        composeRule.onNodeWithText("苏晚").assertIsDisplayed()

        // 删除一条既有状态（二次确认）
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_DELETE_PREFIX}c1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("确认删除").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("c1"), deletedIds)
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_ITEM_PREFIX}c1").assertDoesNotExist()
    }

    private fun panel(index: Int, episodeId: String = "ep") = StoryboardShot(
        id = "shot_$index", episodeId = episodeId, projectId = "project", shotIndex = index,
        visualPrompt = "画面 $index", dialogue = ""
    )

    @Test
    fun promptPresetLibraryPanelSwitchesTabsAppliesAndSavesCustomPreset() {
        var presets by mutableStateOf(
            listOf(
                PromptPresetUiItem(
                    id = "builtin_noir",
                    name = "雨夜冷蓝逆光",
                    category = "电影光影",
                    promptSnippet = "35mm 变形宽银幕，雨夜冷蓝顶光与轮廓逆光，湿润反光青石路面",
                    cameraSpec = "中近景 · 缓推",
                    isBuiltIn = true
                ),
                PromptPresetUiItem(
                    id = "custom_gold",
                    name = "残阳古道柔焦",
                    category = "自定义光影",
                    promptSnippet = "逆光暖金丁达尔效应，长焦浅景深，风沙尘粒飘浮",
                    isBuiltIn = false
                )
            )
        )
        val shots = listOf(panel(1), panel(2), panel(3, "other"), panel(4))
        var lockedIds by mutableStateOf(setOf("shot_4"))
        val appliedToSelected = mutableListOf<Pair<String, String>>()
        val appliedToUnlocked = mutableListOf<String>()
        val savedCustom = mutableListOf<Triple<String, String, String>>()
        val deletedCustom = mutableListOf<String>()

        composeRule.setContent {
            HuangguoTheme {
                PromptPresetLibraryPanel(
                    presets = presets,
                    episodeId = "ep",
                    shots = shots,
                    lockedShotIds = lockedIds,
                    onApplyToSelectedShot = { id, preset -> appliedToSelected += (id to preset.id) },
                    onApplyToUnlockedShots = { appliedToUnlocked += it.id },
                    onSaveCustomPreset = { name, category, prompt ->
                        savedCustom += Triple(name, category, prompt)
                        presets = presets + PromptPresetUiItem(
                            id = "custom_saved_${savedCustom.size}",
                            name = name,
                            category = category,
                            promptSnippet = prompt,
                            isBuiltIn = false
                        )
                    },
                    onDeleteCustomPreset = { id ->
                        deletedCustom += id
                        presets = presets.filterNot { it.id == id }
                    }
                )
            }
        }

        // 折叠 / 展开验证
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_CONTENT).assertIsDisplayed()
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_HEADER).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_CONTENT).assertDoesNotExist()

        composeRule.onNodeWithTag(Wave3TestTags.PRESET_HEADER).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_CONTENT).assertIsDisplayed()

        composeRule.onNodeWithText("雨夜冷蓝逆光").assertIsDisplayed()
        val applySelected = composeRule.onNodeWithTag("${Wave3TestTags.PRESET_APPLY_SELECTED_PREFIX}builtin_noir")
        applySelected.assertIsNotEnabled()
        composeRule.onNodeWithText("第 3 格").assertDoesNotExist()
        composeRule.onNodeWithText("第 4 格").assertDoesNotExist()
        composeRule.onNodeWithText("第 2 格").performClick()
        composeRule.onNodeWithText("套用到第 2 格").assertIsDisplayed()
        applySelected.performClick()
        composeRule.runOnIdle { lockedIds = lockedIds + "shot_2" }
        applySelected.assertIsNotEnabled()
        composeRule.onNodeWithText("第 2 格").assertDoesNotExist()
        composeRule.onNodeWithTag("${Wave3TestTags.PRESET_APPLY_UNLOCKED_PREFIX}builtin_noir").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("确认套用").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("shot_2" to "builtin_noir"), appliedToSelected)
        assertEquals(listOf("builtin_noir"), appliedToUnlocked)

        // 切换到自定义预设标签页并删除已有自定义预设（二次确认）
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_TAB_CUSTOM).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("残阳古道柔焦").assertIsDisplayed()
        composeRule.onNodeWithTag("${Wave3TestTags.PRESET_DELETE_PREFIX}custom_gold").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("确认删除").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("custom_gold"), deletedCustom)

        // 保存新的自定义预设
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_TOGGLE_SAVE_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_SAVE_FORM).assertIsDisplayed()
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_INPUT_NAME).performTextInput("古风烛火特写")
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_INPUT_CATEGORY).performTextInput("  古风彩漫  ")
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_INPUT_PROMPT).performTextInput("人物特写，暖橙烛光，深色平涂阴影")
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_CONFIRM_SAVE_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(1, savedCustom.size)
        assertEquals(Triple("古风烛火特写", "古风彩漫", "人物特写，暖橙烛光，深色平涂阴影"), savedCustom.single())
        composeRule.onNodeWithText("古风彩漫").assertIsDisplayed()
        composeRule.onNodeWithText("古风烛火特写").assertIsDisplayed()
    }

    @Test
    fun allThreePanelsMountInsideLazyColumnWithoutNestedScrollException() {
        composeRule.setContent {
            HuangguoTheme {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("wave3_host_lazy_column"),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "continuity") {
                        ContinuityTrackerPanel(
                            currentEpisodeIndex = 2,
                            activeStates = listOf(
                                ContinuityStateUiItem(
                                    id = "s1",
                                    category = ContinuityCategoryUi.COSTUME,
                                    subject = "林渊",
                                    description = "玄色暗纹长袍，衣摆沾泥",
                                    startEpisodeIndex = 1
                                )
                            ),
                            onAddState = { _, _, _ -> },
                            onDeleteState = {},
                            onAutoExtractFromChapter = {}
                        )
                    }
                    item(key = "presets") {
                        PromptPresetLibraryPanel(
                            presets = listOf(
                                PromptPresetUiItem(
                                    id = "p1",
                                    name = "武侠雨夜慢门",
                                    promptSnippet = "雨丝拉丝慢门，蓝灰电影冷调",
                                    isBuiltIn = true
                                )
                            ),
                            episodeId = "ep",
                            shots = listOf(panel(1), panel(2), panel(3)),
                            lockedShotIds = emptySet(),
                            onApplyToSelectedShot = { _, _ -> },
                            onApplyToUnlockedShots = {},
                            onSaveCustomPreset = { _, _, _ -> }
                        )
                    }
                }
            }
        }

        // 依次滚动至面板并验证可正常布局与交互，无无限高度嵌套滚动异常
        composeRule.onNodeWithTag("wave3_host_lazy_column")
            .performScrollToNode(hasTestTag(Wave3TestTags.CONTINUITY_PANEL))
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_PANEL).assertIsDisplayed()

        composeRule.onNodeWithTag("wave3_host_lazy_column")
            .performScrollToNode(hasTestTag(Wave3TestTags.PRESET_PANEL))
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_PANEL).assertIsDisplayed()
    }
}
