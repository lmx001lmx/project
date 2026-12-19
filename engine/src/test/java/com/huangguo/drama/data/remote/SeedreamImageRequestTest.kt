package com.huangguo.drama.data.remote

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

    @Test fun ordinaryAndComicRequestsSendModelCompatiblePortraitSize() = runBlocking {
        val directory = Files.createTempDirectory("seedream-size").toFile()
        try {
            MockWebServer().use { server ->
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), directory)
                for ((index, current) in listOf(service, service.forComicStaging(directory)).withIndex()) {
                    server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"AQID"}]}"""))
                    val result = current.generateKeyframe(
                        config = config.copy(baseUrl = server.url("/v1").toString()),
                        prompt = "漫画分格", shotLabel = "第一格", outputName = "panel_$index", aspectRatio = "3:4"
                    )
                    val request = server.takeRequest()
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    assertEquals("960x1280", body["size"]!!.jsonPrimitive.content)
                    assertEquals(config.modelName, body["model"]!!.jsonPrimitive.content)
                    assertTrue(result.usedRemote)
                    assertArrayEquals(byteArrayOf(1, 2, 3), result.localFile.readBytes())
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
                    server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"AQID"}]}"""))
                    val result = current.editPanelRegion(
                        config = config.copy(baseUrl = server.url("/v1").toString()),
                        originalReferenceUrl = "https://images.example.invalid/original.png",
                        maskReferenceUrl = null, editInstruction = "修正手部",
                        outputName = "region_$index", aspectRatio = "3:4"
                    )
                    val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                    assertEquals("960x1280", body["size"]!!.jsonPrimitive.content)
                    assertEquals("https://images.example.invalid/original.png", body["image"]!!.jsonPrimitive.content)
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
            assertEquals("960x1280", service.resolveEffectiveSize(config.copy(size = "2048x2048"), "3:4"))
            assertEquals("1280x960", service.resolveEffectiveSize(config, "4:3"))
            assertEquals("1736x744", service.resolveEffectiveSize(config, "21:9"))
            assertEquals("768x1024", service.resolveEffectiveSize(config.copy(modelName = "flux-edit"), "3:4"))
        } finally { directory.deleteRecursively() }
    }
}
