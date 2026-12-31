package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.serialization.json.jsonArray
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class SeedreamImageRequestTest {
    private val config = ImageModelConfig(
        providerType = ImageProviderType.OPENAI_COMPAT,
        modelName = "doubao-seedream-5-5-261028", apiKey = "test-key", size = "768x1024"
    )

    @Test fun assetsShareStyleReferencesWithoutPhotographyOrDuplicatedImages() = runBlocking {
        val directory = Files.createTempDirectory("comic-sheet").toFile()
        try {
            MockWebServer().use { server ->
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), directory)
                val cfg = config.copy(baseUrl = server.url("/v1").toString(), useImageArray = true)
                val original = "https://example.invalid/identity.png"
                val style = "https://example.invalid/tone.png"
                val project = DramaProject("p", "晨", DramaGenre.NOVEL_GENERAL, "", visualStyle = "柔和灰阶")
                val actor = CharacterAsset("c", "p", "青", "", "", "白衣", original, outfitState = "束发")
                val scene = SceneAsset("s", "p", "山门", "石阶", referenceImageUrl = original)
                repeat(4) { server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}""")) }
                val styles = listOf(style, style)
                service.generateCharacterPortrait(cfg, actor, project, "portrait", styleImageUrls = styles)
                service.generateCharacterTurnaroundSheet(cfg, actor, project.visualStyle, directory.resolve("sheet.png"),
                    styleImageUrls = styles).getOrThrow()
                service.generateSceneConceptArt(cfg, scene, project, "scene", styleImageUrls = styles)
                service.generateCharacterPortrait(cfg, actor, project, "single", styleImageUrls = listOf(original))
                repeat(4) { index ->
                    val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                    val prompt = body.getValue("prompt").jsonPrimitive.content
                    assertTrue(prompt.contains("柔和灰阶"))
                    assertFalse(prompt.contains("photorealistic"))
                    assertFalse(prompt.contains("真人"))
                    assertFalse(prompt.contains("霓虹冷青"))
                    assertTrue(prompt.contains(if (index == 2) "第1张图用于场景「山门」" else "第1张图用于角色「青」"))
                    if (index == 1) {
                        assertTrue(prompt.contains("四视图") && prompt.contains("束发"))
                        assertTrue(prompt.contains("front view") && prompt.contains("back view"))
                    }
                    if (index < 3) {
                        assertTrue(prompt.contains("第2张图用于画风参考"))
                        assertEquals(listOf(original, style), body.getValue("image").jsonArray.map { it.jsonPrimitive.content })
                        assertFalse(body.containsKey("image_urls"))
                    } else {
                        assertEquals(original, body.getValue("image").jsonPrimitive.content)
                        assertFalse(prompt.contains("第2张图"))
                        assertTrue(prompt.contains("同时用于画风参考"))
                    }
                }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun referenceRedrawUsesFinalOrderAndNoProtocolRetryOnRejection() = runBlocking {
        val directory = Files.createTempDirectory("comic-order").toFile()
        try {
            MockWebServer().use { server ->
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), directory).forComicStaging(directory)
                val cfg = config.copy(baseUrl = server.url("/v1").toString())
                val original = "https://example.invalid/original.png"
                val style = "https://example.invalid/style.png"
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                service.editPanelRegion(cfg, original, null, "修整衣领", "edit", referenceImageUrls = listOf(original, style),
                    referenceInstructions = listOf("第2张图用于画风参考"))
                val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                assertEquals(original, body.getValue("image").jsonPrimitive.content)
                assertEquals(listOf(original, style), body.getValue("image_urls").jsonArray.map { it.jsonPrimitive.content })
                assertTrue(body.getValue("prompt").jsonPrimitive.content.contains("第2张图用于画风参考"))
                server.enqueue(MockResponse().setResponseCode(422))
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                val rejected = runCatching {
                    service.generateKeyframe(cfg.copy(useImageArray = true), "画面", "第1格", "test",
                        referenceImageUrls = listOf(original, style))
                }
                assertTrue(rejected.isFailure)
                assertEquals(2, server.requestCount)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun ordinaryAndComicRequestsSendModelCompatiblePortraitSize() = runBlocking {
        val directory = Files.createTempDirectory("seedream-size").toFile()
        try {
            MockWebServer().use { server ->
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), directory)
                for ((index, current) in listOf(service, service.forComicStaging(directory)).withIndex()) {
                    server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                    val result = current.generateKeyframe(
                        config = config.copy(baseUrl = server.url("/v1").toString()),
                        prompt = "漫画分格", negativePrompt = "heavy screen tone", shotLabel = "第一格", outputName = "panel_$index", aspectRatio = "3:4"
                    )
                    val request = server.takeRequest()
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    assertEquals("960x1280", body["size"]!!.jsonPrimitive.content)
                    assertEquals(if (index == 0) "漫画分格" else "漫画分格. Avoid: heavy screen tone",
                        body["prompt"]!!.jsonPrimitive.content)
                    assertEquals(config.modelName, body["model"]!!.jsonPrimitive.content)
                    assertTrue(result.usedRemote)
                    assertArrayEquals(java.util.Base64.getDecoder().decode(IMAGE_TEST_PNG), result.localFile.readBytes())
                }
                assertEquals(2, server.requestCount)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun ordinaryAndStagedReferenceRegionRedrawSendCompatibleSizes() = runBlocking {
        val directory = Files.createTempDirectory("seedream-region-size").toFile()
        try {
            MockWebServer().use { server ->
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), directory)
                for ((index, current) in listOf(service, service.forComicStaging(directory)).withIndex()) {
                    server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                    val result = current.editPanelRegion(
                        config = config.copy(baseUrl = server.url("/v1").toString()),
                        originalReferenceUrl = "https://images.example.invalid/original.png",
                        maskReferenceUrl = null, editInstruction = "修正手部", negativePrompt = "heavy ink",
                        outputName = "region_$index", aspectRatio = "3:4"
                    )
                    val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                    assertEquals("960x1280", body["size"]!!.jsonPrimitive.content)
                    assertEquals("https://images.example.invalid/original.png", body["image"]!!.jsonPrimitive.content)
                    assertEquals(1, Regex("Avoid: heavy ink").findAll(body["prompt"]!!.jsonPrimitive.content).count())
                    assertEquals("REFERENCE_REDRAW", result.editMode)
                    assertTrue(result.usedRemote)
                }
                assertEquals(2, server.requestCount)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun stagedPanelRatioOverridesUnrelatedConfiguredSizeBeforeModelAdaptation() {
        val directory = Files.createTempDirectory("seedream-aspects").toFile()
        try {
            val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), directory).forComicStaging(directory)
            assertEquals("1776x2368", service.resolveEffectiveSize(config.copy(size = "2048x2048"), "3:4"))
            assertEquals("1024x1536", service.forComicStaging(directory).resolveEffectiveSize(config, "2:3"))
            assertEquals("1280x960", service.resolveEffectiveSize(config, "4:3"))
            assertEquals("1736x744", service.resolveEffectiveSize(config, "21:9"))
            assertEquals("768x1024", service.resolveEffectiveSize(config.copy(modelName = "flux-edit"), "3:4"))
        } finally { directory.deleteRecursively() }
    }
}
