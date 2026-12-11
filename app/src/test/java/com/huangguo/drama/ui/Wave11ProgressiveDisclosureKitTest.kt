package com.huangguo.drama.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.huangguo.drama.ui.components.CompactAdvancedToggleRow
import com.huangguo.drama.ui.components.DirectorDisclosureCard
import com.huangguo.drama.ui.components.StudioTierHeader
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class Wave11ProgressiveDisclosureKitTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun directorDisclosureCard_defaultCollapsed_togglesExpandAndCollapse_withBadgeAndSemantics() {
        val observedTransitions = mutableListOf<Boolean>()

        composeRule.setContent {
            HuangguoTheme {
                DirectorDisclosureCard(
                    title = "高级音画参数",
                    summary = "自定义人声闪避、响度归一化与过渡帧率",
                    badgeText = "3 项可选",
                    initiallyExpanded = false,
                    onExpandedChange = { observedTransitions.add(it) },
                    headerTestTag = "director_card_header"
                ) {
                    Text(text = "内部高级配置项内容")
                }
            }
        }

        composeRule.onNodeWithText("高级音画参数").assertIsDisplayed()
        composeRule.onNodeWithText("自定义人声闪避、响度归一化与过渡帧率").assertIsDisplayed()
        composeRule.onNodeWithText("3 项可选").assertIsDisplayed()
        composeRule.onNodeWithText("内部高级配置项内容").assertDoesNotExist()

        composeRule.onNodeWithTag("director_card_header")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已折叠"))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("内部高级配置项内容").assertIsDisplayed()
        composeRule.onNodeWithTag("director_card_header")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))
        assertEquals(listOf(true), observedTransitions)

        composeRule.onNodeWithTag("director_card_header").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("内部高级配置项内容").assertDoesNotExist()
        composeRule.onNodeWithTag("director_card_header")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已折叠"))
        assertEquals(listOf(true, false), observedTransitions)
    }

    @Test
    fun directorDisclosureCard_initiallyExpanded_showsContentImmediately() {
        composeRule.setContent {
            HuangguoTheme {
                DirectorDisclosureCard(
                    title = "分镜导出配置",
                    summary = "预设 MP4 编码与字幕烧录选项",
                    initiallyExpanded = true,
                    headerTestTag = "expanded_card_header"
                ) {
                    Text(text = "默认可见的高级导出面板")
                }
            }
        }

        composeRule.onNodeWithText("默认可见的高级导出面板").assertIsDisplayed()
        composeRule.onNodeWithTag("expanded_card_header")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))

        composeRule.onNodeWithTag("expanded_card_header").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("默认可见的高级导出面板").assertDoesNotExist()
        composeRule.onNodeWithTag("expanded_card_header")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已折叠"))
    }

    @Test
    fun directorDisclosureCard_controlledMode_respectsExternalStateAndCallback() {
        val callbackEvents = mutableListOf<Boolean>()

        composeRule.setContent {
            HuangguoTheme {
                var expandedState by remember { mutableStateOf(false) }
                DirectorDisclosureCard(
                    title = "受控模式折叠卡",
                    summary = "由外部 ViewModel 或父组件控制展开状态",
                    badgeText = "受控",
                    expanded = expandedState,
                    onExpandedChange = { next ->
                        callbackEvents.add(next)
                        expandedState = next
                    },
                    headerTestTag = "controlled_card_header"
                ) {
                    Text(text = "受控展开区域正文")
                }
            }
        }

        composeRule.onNodeWithText("受控").assertIsDisplayed()
        composeRule.onNodeWithText("受控展开区域正文").assertDoesNotExist()

        composeRule.onNodeWithTag("controlled_card_header").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("受控展开区域正文").assertIsDisplayed()
        assertEquals(listOf(true), callbackEvents)

        composeRule.onNodeWithTag("controlled_card_header").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("受控展开区域正文").assertDoesNotExist()
        assertEquals(listOf(true, false), callbackEvents)
    }

    @Test
    fun studioTierHeader_displaysTitleSubtitleBadgeAndHeadingSemantics() {
        composeRule.setContent {
            HuangguoTheme {
                StudioTierHeader(
                    title = "进阶导演工作区",
                    subtitle = "仅在需要精调镜头运镜与音频混音时展开",
                    badge = "P2 进阶",
                    modifier = Modifier.testTag("studio_tier_header")
                )
            }
        }

        composeRule.onNodeWithText("进阶导演工作区").assertIsDisplayed()
        composeRule.onNodeWithText("仅在需要精调镜头运镜与音频混音时展开").assertIsDisplayed()
        composeRule.onNodeWithText("P2 进阶").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_tier_header")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun compactAdvancedToggleRow_togglesStateAndDisplaysBadgeAndSemantics() {
        var toggleCount = 0

        composeRule.setContent {
            HuangguoTheme {
                var expanded by remember { mutableStateOf(false) }
                CompactAdvancedToggleRow(
                    label = "更多镜头微调",
                    expanded = expanded,
                    onToggle = {
                        toggleCount++
                        expanded = !expanded
                    },
                    badgeText = "已配置",
                    modifier = Modifier.testTag("compact_toggle_row")
                )
            }
        }

        composeRule.onNodeWithText("更多镜头微调").assertIsDisplayed()
        composeRule.onNodeWithText("已配置").assertIsDisplayed()
        composeRule.onNodeWithTag("compact_toggle_row")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已折叠"))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggleCount)
        composeRule.onNodeWithTag("compact_toggle_row")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))
    }
}
