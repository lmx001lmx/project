package com.huangguo.drama.data

import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.IMAGE_TEST_PNG
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class ShotImageSettingsTest {
    @get:Rule val directory = TemporaryFolder()
    private val shot = StoryboardShot("s", "ep", "p", 1, visualPrompt = "分镜原文", dialogue = "原对白")
    private fun reference() = directory.newFile().apply { writeBytes(Base64.getDecoder().decode(IMAGE_TEST_PNG)) }.absolutePath
    private fun preview(settings: ShotImageSettings) = CompiledPromptPreview(
        shot, settings, "自动画风与人物", "默认负向", 2, 2, true, ImageProviderType.OPENAI_COMPAT, 10
    )

    @Test fun manualImagesComeFirstAndCanReplaceAllAutomaticReferences() {
        val first = reference()
        val second = reference()
        val draft = ShotImageSettings(references = listOf(first))
        val automatic = listOf(first, second, "style")
        assertEquals(listOf(first, second), draft.selectReferences(automatic, 2))
        assertEquals(listOf(first), draft.copy(includeAutomatic = false).selectReferences(automatic, 2))
        assertEquals(listOf(second, first), draft.copy(references = listOf(second, first)).selectReferences(automatic, 2))
        assertEquals(emptyList<String>(), ShotImageSettings(includeAutomatic = false).selectReferences(automatic, 2))
    }

    @Test fun invalidManualInputsNeverFallBackToTextOrAnAutomaticImage() {
        val path = reference()
        val draft = ShotImageSettings(references = listOf(path))
        val invalid = listOf(draft.copy(prompt = " \n"), draft.copy(references = listOf(path, path)),
            draft.copy(references = listOf(path, reference())), draft.copy(references = listOf("missing.png")),
            draft.copy(references = listOf(directory.newFile().apply { writeText("not an image") }.absolutePath)))
        invalid.forEach { assertTrue(runCatching { it.selectReferences(listOf("auto"), 1) }.isFailure) }
        assertTrue(runCatching { draft.selectReferences(emptyList(), 0) }.isFailure)
    }

    @Test fun customTextRoundTripsAndResetFollowsTheCompilerAgain() {
        val draft = ShotImageSettings("  双人远景\n只保留这个描述  ", "", listOf(reference()), false)
        val loaded = Json.decodeFromString<ShotImageSettings>(Json.encodeToString(draft))
        assertEquals(draft, loaded)
        assertEquals(draft.prompt, preview(loaded).positivePrompt)
        assertEquals("", preview(loaded).copy(providerType = ImageProviderType.COMFYUI).negativePrompt)
        val reset = preview(loaded.copy(prompt = null, negativePrompt = null))
        assertEquals("自动画风与人物", reset.positivePrompt)
        assertEquals("默认负向", reset.copy(providerType = ImageProviderType.COMFYUI).negativePrompt)
        assertEquals("", reset.negativePrompt)
        assertEquals("原对白", shot.dialogue)
    }

    @Test fun magpieSendsOnlyTheEditedPromptAndSelectedImageForBothModelFamilies() = runTest {
        val text = "图 1 为构图参考。\n  两人并肩看雨  "
        val input = preview(ShotImageSettings(prompt = text, references = listOf(reference()), includeAutomatic = false))
        val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), directory.root)
        MockWebServer().use { server ->
            for (model in listOf("gpt-image-2", "doubao-seedream-5-5-261028")) {
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                val config = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, server.url("/v1").toString(), model, "mock", magpieMode = true)
                service.generateKeyframe(config, input.positivePrompt, "镜1", model,
                    referenceImageUrls = input.settings.selectReferences(listOf("missing-auto"), 2),
                    negativePrompt = input.negativePrompt, strictReferences = true)
                val request = server.takeRequest()
                assertEquals("/v1/images/edits", request.path)
                val body = request.body.readUtf8()
                assertEquals(text, body.substringAfter("name=\"prompt\"").substringAfter("\r\n\r\n").substringBefore("\r\n--"))
                assertTrue(body.contains("name=\"image\""))
                assertFalse(body.contains("name=\"image[]\""))
                assertFalse(body.contains("自动画风"))
                assertFalse(body.contains("默认负向"))
            }
            assertEquals(2, server.requestCount)
        }
    }
}
