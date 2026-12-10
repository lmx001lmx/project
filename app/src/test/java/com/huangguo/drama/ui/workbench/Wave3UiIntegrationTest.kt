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

        // 删除一条既有状态
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_DELETE_PREFIX}c1").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("c1"), deletedIds)
        composeRule.onNodeWithTag("${Wave3TestTags.CONTINUITY_ITEM_PREFIX}c1").assertDoesNotExist()
    }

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
        val appliedToSelected = mutableListOf<String>()
        val appliedToUnlocked = mutableListOf<String>()
        val savedCustom = mutableListOf<Triple<String, String, String>>()
        val deletedCustom = mutableListOf<String>()

        composeRule.setContent {
            HuangguoTheme {
                PromptPresetLibraryPanel(
                    presets = presets,
                    selectedShotLabel = "镜 #2",
                    unlockedShotCount = 6,
                    onApplyToSelectedShot = { appliedToSelected += it.id },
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

        // 默认在内置预设标签页，验证套用到选中镜头与套用到未锁定镜头
        composeRule.onNodeWithText("雨夜冷蓝逆光").assertIsDisplayed()
        composeRule.onNodeWithTag("${Wave3TestTags.PRESET_APPLY_SELECTED_PREFIX}builtin_noir").performClick()
        composeRule.onNodeWithTag("${Wave3TestTags.PRESET_APPLY_UNLOCKED_PREFIX}builtin_noir").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("builtin_noir"), appliedToSelected)
        assertEquals(listOf("builtin_noir"), appliedToUnlocked)

        // 切换到自定义预设标签页并删除已有自定义预设
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_TAB_CUSTOM).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("残阳古道柔焦").assertIsDisplayed()
        composeRule.onNodeWithTag("${Wave3TestTags.PRESET_DELETE_PREFIX}custom_gold").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("custom_gold"), deletedCustom)

        // 保存新的自定义预设
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_TOGGLE_SAVE_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_SAVE_FORM).assertIsDisplayed()
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_INPUT_NAME).performTextInput("古风烛火特写")
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_INPUT_PROMPT).performTextInput("85mm 人像特写，摇曳暖橙烛光，低照度电影质感")
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_CONFIRM_SAVE_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(1, savedCustom.size)
        assertEquals("古风烛火特写", savedCustom.first().first)
        composeRule.onNodeWithText("古风烛火特写").assertIsDisplayed()
    }

    @Test
    fun proExportAndPublishPanelTriggersAllFourExportsAndShowsStatusFeedback() {
        var exportStatus by mutableStateOf(ProExportStatusUi())
        val triggeredActions = mutableListOf<ProExportActionUi>()

        composeRule.setContent {
            HuangguoTheme {
                ProExportAndPublishPanel(
                    status = exportStatus,
                    canExport = true,
                    onExportFcpxml = {
                        triggeredActions += ProExportActionUi.FCPXML_1_10
                        exportStatus = ProExportStatusUi(
                            lastMessage = "FCPXML 1.10 工程已导出",
                            lastOutputPath = "/exports/ep01_timeline.fcpxml"
                        )
                    },
                    onExportAssSubtitle = {
                        triggeredActions += ProExportActionUi.ASS_SUBTITLE
                        exportStatus = ProExportStatusUi(
                            lastMessage = "ASS 样式字幕已导出",
                            lastOutputPath = "/exports/ep01_styled.ass"
                        )
                    },
                    onExportBilingualSubtitles = {
                        triggeredActions += ProExportActionUi.BILINGUAL_SRT_VTT
                        exportStatus = ProExportStatusUi(
                            lastMessage = "双语 SRT/VTT 已导出",
                            lastOutputPath = "/exports/ep01_bilingual.vtt"
                        )
                    },
                    onGeneratePublishPack = {
                        triggeredActions += ProExportActionUi.MULTI_PLATFORM_PUBLISH_PACK
                        exportStatus = ProExportStatusUi(
                            lastMessage = "多平台发行包已生成（B站/YouTube/抖音/小红书）",
                            lastOutputPath = "/exports/ep01_publish_pack.zip"
                        )
                    }
                )
            }
        }

        // 折叠与展开
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_CONTENT).assertIsDisplayed()
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_HEADER).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_CONTENT).assertDoesNotExist()

        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_HEADER).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_CONTENT).assertIsDisplayed()

        // 依次触发四个导出入口并校验状态回显
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_FCPXML_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_STATUS_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("FCPXML 1.10 工程已导出").assertIsDisplayed()

        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_ASS_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("ASS 样式字幕已导出").assertIsDisplayed()

        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_BILINGUAL_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("双语 SRT/VTT 已导出").assertIsDisplayed()

        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_PUBLISH_PACK_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("多平台发行包已生成（B站/YouTube/抖音/小红书）").assertIsDisplayed()

        assertEquals(
            listOf(
                ProExportActionUi.FCPXML_1_10,
                ProExportActionUi.ASS_SUBTITLE,
                ProExportActionUi.BILINGUAL_SRT_VTT,
                ProExportActionUi.MULTI_PLATFORM_PUBLISH_PACK
            ),
            triggeredActions
        )

        // 忙碌状态下按钮自动禁用并展示处理中回显
        exportStatus = ProExportStatusUi(
            isBusy = true,
            activeAction = ProExportActionUi.FCPXML_1_10
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_FCPXML_BTN).assertIsNotEnabled()
        composeRule.onNodeWithText("正在执行：导出 FCPXML 1.10（达芬奇/FCP）...").assertIsDisplayed()
    }

    @Test
    fun allThreePanelsMountInsideLazyColumnWithoutNestedScrollException() {
        var fcpxmlClicked = false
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
                            selectedShotLabel = "镜 #1",
                            unlockedShotCount = 3,
                            onApplyToSelectedShot = {},
                            onApplyToUnlockedShots = {},
                            onSaveCustomPreset = { _, _, _ -> }
                        )
                    }
                    item(key = "export") {
                        ProExportAndPublishPanel(
                            onExportFcpxml = { fcpxmlClicked = true },
                            onExportAssSubtitle = {},
                            onExportBilingualSubtitles = {},
                            onGeneratePublishPack = {}
                        )
                    }
                }
            }
        }

        // 依次滚动至三个面板并验证可正常布局与交互，无无限高度嵌套滚动异常
        composeRule.onNodeWithTag("wave3_host_lazy_column")
            .performScrollToNode(hasTestTag(Wave3TestTags.CONTINUITY_PANEL))
        composeRule.onNodeWithTag(Wave3TestTags.CONTINUITY_PANEL).assertIsDisplayed()

        composeRule.onNodeWithTag("wave3_host_lazy_column")
            .performScrollToNode(hasTestTag(Wave3TestTags.PRESET_PANEL))
        composeRule.onNodeWithTag(Wave3TestTags.PRESET_PANEL).assertIsDisplayed()

        composeRule.onNodeWithTag("wave3_host_lazy_column")
            .performScrollToNode(hasTestTag(Wave3TestTags.EXPORT_PANEL))
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_PANEL).assertIsDisplayed()

        composeRule.onNodeWithTag("wave3_host_lazy_column")
            .performScrollToNode(hasTestTag(Wave3TestTags.EXPORT_FCPXML_BTN))
        composeRule.onNodeWithTag(Wave3TestTags.EXPORT_FCPXML_BTN).performClick()
        composeRule.waitForIdle()
        assertTrue(fcpxmlClicked)
    }
}
