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
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoProviderType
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
    fun summarizeRoutingOverridesFormatsAllSevenFieldsWithReadableLabels() {
        val full = ProjectModelRoutingConfig(
            projectId = "proj_full",
            videoProviderId = VideoProviderType.KLING.id,
            videoModelName = "kling-v2-master",
            videoResolution = "1080p",
            imageModelName = "doubao-seedream-3-0-t2i-250415",
            llmModelName = "deepseek-reasoner",
            ttsProviderType = TtsProviderType.FISH_SPEECH.id,
            lipSyncProviderType = LipSyncProviderType.FAL_LATENTSYNC.id,
            updatedAtMs = 123_456L
        )

        assertTrue(full.hasAnyOverride())
        assertEquals("独立模型路由", formatRoutingStatusLabel(full))

        val summary = summarizeRoutingOverrides(full)
        assertEquals(7, summary.size)
        assertEquals("视频引擎: 可灵AI", summary[0])
        assertEquals("视频模型: kling-v2-master", summary[1])
        assertEquals("视频分辨率: 1080p", summary[2])
        assertEquals("生图模型: doubao-seedream-3-0-t2i-250415", summary[3])
        assertEquals("编剧 LLM: deepseek-reasoner", summary[4])
        assertEquals("配音 TTS: Fish Speech", summary[5])
        assertEquals("对口型: fal.ai LatentSync", summary[6])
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
    fun buildUpdatedRoutingConfigTrimsFieldsAndPreservesProjectId() {
        val base = ProjectModelRoutingConfig(
            projectId = "  proj_alpha  ",
            videoProviderId = VideoProviderType.SEEDANCE.id,
            videoModelName = "doubao-seedance-1-0-pro-250528",
            videoResolution = "720p",
            imageModelName = "wanx2.1-t2i-turbo",
            llmModelName = "deepseek-chat",
            ttsProviderType = TtsProviderType.MINIMAX_TTS.id,
            lipSyncProviderType = LipSyncProviderType.KLING_LIPSYNC.id,
            updatedAtMs = 1000L
        )

        val updated = buildUpdatedRoutingConfig(
            base = base,
            videoProviderId = "  kling  ",
            videoModelName = "   ",
            videoResolution = " 1080p ",
            llmModelName = " deepseek-reasoner ",
            nowMs = 9999L
        )

        assertEquals("proj_alpha", updated.projectId)
        assertEquals("kling", updated.videoProviderId)
        assertEquals("", updated.videoModelName)
        assertEquals("1080p", updated.videoResolution)
        assertEquals("wanx2.1-t2i-turbo", updated.imageModelName)
        assertEquals("deepseek-reasoner", updated.llmModelName)
        assertEquals(TtsProviderType.MINIMAX_TTS.id, updated.ttsProviderType)
        assertEquals(LipSyncProviderType.KLING_LIPSYNC.id, updated.lipSyncProviderType)
        assertEquals(9999L, updated.updatedAtMs)

        // When nowMs <= 0, keeps base.updatedAtMs
        val keepTimestamp = buildUpdatedRoutingConfig(base = base, nowMs = 0L)
        assertEquals(1000L, keepTimestamp.updatedAtMs)
    }

    @Test
    fun findSecretViolationFieldDetectsApiKeysAndAllowsNormalModelNames() {
        val clean = ProjectModelRoutingConfig(
            projectId = "proj_clean",
            videoProviderId = VideoProviderType.RUNWAY.id,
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
        assertEquals(listOf("768p", "1080p"), availableResolutionsForProvider(VideoProviderType.HAILUO.id))
        assertEquals(listOf("480p", "720p", "1080p"), availableResolutionsForProvider(VideoProviderType.SEEDANCE.id))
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
            videoProviderId = VideoProviderType.KLING.id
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
    fun routingDialogSavesSelectedOverridesAndTriggersClearAndDismiss() {
        val initial = ProjectModelRoutingConfig(projectId = "proj_drama_01")
        var saved: ProjectModelRoutingConfig? = null
        var cleared = false
        var dismissed = false

        composeRule.setContent {
            HuangguoTheme {
                ProjectModelRoutingDialog(
                    projectTitle = "豪门逆袭第一季",
                    currentConfig = initial,
                    globalDefaultVideoProviderId = VideoProviderType.LOCAL_DEMO.id,
                    onSaveRouting = { saved = it },
                    onClearRouting = { cleared = true },
                    onDismiss = { dismissed = true }
                )
            }
        }

        composeRule.onNodeWithTag(ROUTING_DIALOG_SURFACE_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("豪门逆袭第一季").assertIsDisplayed()
        composeRule.onNodeWithText("全局默认模式").assertIsDisplayed()

        // Select Kling video provider and 1080p resolution
        composeRule.onNodeWithText(VideoProviderType.KLING.shortBadge).performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("1080p").performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        // Save
        composeRule.onNodeWithTag(ROUTING_SAVE_BUTTON_TAG).assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNotNull(saved)
        assertEquals("proj_drama_01", saved!!.projectId)
        assertEquals(VideoProviderType.KLING.id, saved!!.videoProviderId)
        assertEquals("1080p", saved!!.videoResolution)
        assertTrue(saved!!.hasAnyOverride())

        // Clear & Cancel
        composeRule.onNodeWithTag(ROUTING_CLEAR_BUTTON_TAG).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag(ROUTING_CANCEL_BUTTON_TAG).assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(cleared)
        assertTrue(dismissed)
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
