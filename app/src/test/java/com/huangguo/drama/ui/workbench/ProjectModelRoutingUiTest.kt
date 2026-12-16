package com.huangguo.drama.ui.workbench

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class ProjectModelRoutingUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun summarizeRoutingOverridesReturnsEmptyForDefaultConfig() {
        val empty = ProjectModelRoutingConfig(projectId = "proj_empty")
        assertFalse(empty.hasAnyOverride())
        assertTrue(summarizeRoutingOverrides(empty).isEmpty())
        assertEquals("全局默认模型", formatRoutingStatusLabel(empty))
    }


    @Test
    fun summarizeRoutingOverridesHandlesWhitespaceAndCustomProviderIds() {
        val custom = ProjectModelRoutingConfig(
            projectId = "proj_custom",
            videoProviderId = "  my_gateway  ",
            videoModelName = "   ",
            ttsProviderType = "custom_tts_id",
            lipSyncProviderType = "custom_lip_id"
        )

        val summary = summarizeRoutingOverrides(custom)
        assertEquals(
            listOf(
                "视频引擎: my_gateway",
                "配音 TTS: custom_tts_id",
                "对口型: custom_lip_id"
            ),
            summary
        )
    }


    @Test
    fun findSecretViolationFieldDetectsApiKeysAndAllowsNormalModelNames() {
        val clean = ProjectModelRoutingConfig(
            projectId = "proj_clean",
            videoProviderId = "comic_default",
            videoModelName = "gen4_turbo",
            llmModelName = "deepseek-chat"
        )
        assertNull(findSecretViolationField(clean))

        val leakedLlm = clean.copy(llmModelName = "sk-live-1234567890abcdef")
        assertEquals("编剧 LLM 模型", findSecretViolationField(leakedLlm))

        val leakedVideo = clean.copy(videoModelName = "Bearer eyJhbGciOiJIUzI1NiJ9")
        assertEquals("视频模型", findSecretViolationField(leakedVideo))
    }

    @Test
    fun availableResolutionsForProviderReturnsProviderSpecificAndFallbackLists() {
        assertEquals(listOf("768p", "1080p"), availableResolutionsForProvider("comic_default"))
        assertEquals(listOf("480p", "720p", "1080p"), availableResolutionsForProvider("comic_default"))
        assertEquals(listOf("480p", "720p", "768p", "1080p"), availableResolutionsForProvider(""))
        assertEquals(listOf("480p", "720p", "768p", "1080p"), availableResolutionsForProvider("unknown"))
    }

    @Test
    fun statusBadgeShowsDefaultAndOverrideStatesAndHandlesClicks() {
        var clickCount = 0
        val defaultConfig = ProjectModelRoutingConfig(projectId = "proj_1")

        composeRule.setContent {
            HuangguoTheme {
                ProjectRoutingStatusBadge(
                    routingConfig = defaultConfig,
                    onClick = { clickCount++ }
                )
            }
        }

        composeRule.onNodeWithTag(ROUTING_STATUS_BADGE_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("全局默认模型").assertIsDisplayed()
        composeRule.onNodeWithTag(ROUTING_STATUS_BADGE_TAG).performClick()
        assertEquals(1, clickCount)
    }

    @Test
    fun statusBadgeShowsIndependentRoutingWhenOverrideActive() {
        val overrideConfig = ProjectModelRoutingConfig(
            projectId = "proj_2",
            videoProviderId = "comic_default"
        )

        composeRule.setContent {
            HuangguoTheme {
                ProjectRoutingStatusBadge(
                    routingConfig = overrideConfig,
                    onClick = {}
                )
            }
        }

        composeRule.onNodeWithText("独立模型路由").assertIsDisplayed()
    }


    @Test
    fun routingDialogBlocksSavingWhenSecretDetectedInField() {
        val unsafeConfig = ProjectModelRoutingConfig(
            projectId = "proj_unsafe",
            llmModelName = "sk-proj-secret-token-value"
        )

        composeRule.setContent {
            HuangguoTheme {
                ProjectModelRoutingDialog(
                    projectTitle = "安全校验测试项目",
                    currentConfig = unsafeConfig,
                    onSaveRouting = {},
                    onClearRouting = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("已启用独立路由").assertIsDisplayed()
        composeRule.onNodeWithTag(ROUTING_SAVE_BUTTON_TAG).assertIsNotEnabled()
    }
}
