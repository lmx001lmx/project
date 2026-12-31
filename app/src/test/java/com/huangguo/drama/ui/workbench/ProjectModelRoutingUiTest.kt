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
import com.huangguo.drama.data.CorruptedProjectRoutingException
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ProjectModelRoutingStore
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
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

        assertEquals("全局默认模型", formatRoutingStatusLabel(custom))
        assertTrue(summarizeRoutingOverrides(custom).isEmpty())
        assertEquals(listOf("生图服务: my_gateway"), summarizeRoutingOverrides(custom.copy(imageProviderId = " my_gateway ")))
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
        assertEquals("扩展模型", findSecretViolationField(leakedVideo))
    }

    @Test
    fun imageRoutingUsesOnlyMatchingRemoteCredentials() {
        val global = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT, apiKey = "test-key")
        val defaults = ProjectModelRoutingConfig(projectId = "comic")
        assertEquals(global, defaults.resolveImage(global))
        val pinned = defaults.copy(imageProviderId = global.providerType.id, imageModelName = " custom ")
        assertEquals(global.copy(modelName = "custom"), pinned.resolveImage(global))
        val local = pinned.copy(imageProviderId = ImageProviderType.LOCAL_KEYFRAME.id)
        assertEquals(ImageModelConfig(size = global.size), local.resolveImage(global))
        assertTrue(runCatching { pinned.resolveImage(global.copy(apiKey = "")) }.isFailure)
        assertTrue(runCatching { pinned.copy(imageProviderId = ImageProviderType.DASHSCOPE_WANX_IMG.id).resolveImage(global) }.isFailure)

        val sunburst = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = "https://sunburst.example/v1",
            apiKey = "sun-key",
            modelName = "gpt-image-2.6-sunburst",
            modelFamily = com.huangguo.drama.domain.model.ImageModelFamily.GPT_IMAGE_26_SUNBURST,
            quality = "high",
            outputFormat = "png",
            inputFidelity = "high"
        )
        val agnesRoute = defaults.copy(
            imageProviderId = ImageProviderType.OPENAI_COMPAT.id,
            imageModelName = "agnes-image-2.5-flash"
        )
        val degraded = agnesRoute.resolveImage(sunburst)
        assertEquals("agnes-image-2.5-flash", degraded.modelName)
        assertEquals(com.huangguo.drama.domain.model.ImageModelFamily.AUTO, degraded.modelFamily)
        assertEquals("", degraded.quality)
        assertEquals("", degraded.outputFormat)
        assertEquals("", degraded.inputFidelity)

        val agnesProfile = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = "https://agnes.example/v1",
            apiKey = "agnes-key",
            modelName = "agnes-image-2.5-flash",
            modelFamily = com.huangguo.drama.domain.model.ImageModelFamily.AGNES_IMAGE_25_FLASH
        )
        val resolvedProfile = agnesRoute.resolveImage(sunburst) { providerId, modelName ->
            if (providerId == ImageProviderType.OPENAI_COMPAT.id && modelName == "agnes-image-2.5-flash") agnesProfile else null
        }
        assertEquals(agnesProfile, resolvedProfile)
    }

    @Test
    fun imageProviderSelectionSurvivesReloadAndRejectsSecrets() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val store = ProjectModelRoutingStore(dir)
            val config = ProjectModelRoutingConfig(projectId = "comic", imageProviderId = ImageProviderType.LOCAL_KEYFRAME.id)
            val saved = store.saveRouting(config)
            assertEquals(saved, ProjectModelRoutingStore(dir).getRouting(config.projectId))
            val unsafe = config.copy(imageProviderId = "sk-live-1234567890abcdef")
            assertEquals("生图服务", findSecretViolationField(unsafe))
            assertTrue(runCatching { store.saveRouting(unsafe) }.isFailure)
            assertEquals(saved, store.getRouting(config.projectId))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun comicRoutingOmitsEmptyLegacyFieldsButPreservesExistingOverrides() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val store = ProjectModelRoutingStore(dir)
            val comic = store.saveRouting(ProjectModelRoutingConfig(projectId = "漫画/一", imageModelName = "flux"))
            val raw = store.routingFileFor(comic.projectId).readText()
            for (key in listOf("videoProviderId", "videoModelName", "videoResolution", "ttsProviderType", "lipSyncProviderType")) {
                assertFalse(raw.contains(key))
            }
            val mixed = store.saveRouting(comic.copy(videoModelName = "legacy", ttsProviderType = "edge_tts"))
            assertEquals(mixed, store.getRouting(comic.projectId))
            val legacy = store.saveRouting(mixed.copy(imageModelName = ""))
            assertFalse(legacy.hasComicOverride())
            assertEquals(listOf(legacy), store.listAllRoutings())
            assertTrue(store.clearRouting(comic.projectId))
            assertFalse(store.clearRouting(comic.projectId))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidRoutingCannotFallBackOrExposeCredentials() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val store = ProjectModelRoutingStore(dir)
            val file = store.routingFileFor("comic")
            file.parentFile!!.mkdirs()
            for (raw in listOf(
                "{}",
                """{"projectId":"comic","unknown":"data"}""",
                """{"projectId":"other","imageModelName":"flux"}""",
                """{"projectId":"comic","imageModelName":"Bearer private-value"}""",
                """{"projectId":"comic","videoModelName":"Bearer private-value"}"""
            )) {
                file.writeText(raw)
                val error = runCatching { store.getEffectiveRouting("comic") }.exceptionOrNull()
                assertTrue(error is CorruptedProjectRoutingException)
                assertFalse(error?.message.orEmpty().contains("private-value"))
                assertTrue(runCatching { store.listAllRoutings() }.exceptionOrNull() is CorruptedProjectRoutingException)
                assertEquals(raw, file.readText())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearingOrSavingEmptyRoutingReportsDeletionFailure() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val store = ProjectModelRoutingStore(dir)
            val directory = store.routingFileFor("comic")
            assertTrue(directory.mkdirs())
            assertTrue(runCatching { store.clearRouting("comic") }.isFailure)
            assertTrue(runCatching { store.saveRouting(ProjectModelRoutingConfig(projectId = "comic")) }.isFailure)
            assertTrue(directory.isDirectory)
        } finally {
            dir.deleteRecursively()
        }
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
            imageProviderId = ImageProviderType.LOCAL_KEYFRAME.id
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
