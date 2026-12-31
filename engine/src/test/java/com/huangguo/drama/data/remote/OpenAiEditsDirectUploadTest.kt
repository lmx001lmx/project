package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

class OpenAiEditsDirectUploadTest {
    private val pngBytes: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEUlEQVR4nGP4z8DwH4QZYAwAR8oH+WdZbrcAAAAASUVORK5CYII="
    )

    private fun writePng(dir: File, name: String): File =
        File(dir, name).apply { writeBytes(pngBytes) }

    private fun encodeRgbaPng(width: Int, height: Int, pixelAt: (Int, Int) -> Int): ByteArray {
        val raw = java.io.ByteArrayOutputStream()
        for (y in 0 until height) {
            raw.write(0)
            for (x in 0 until width) {
                val argb = pixelAt(x, y)
                raw.write((argb ushr 16) and 0xFF)
                raw.write((argb ushr 8) and 0xFF)
                raw.write(argb and 0xFF)
                raw.write((argb ushr 24) and 0xFF)
            }
        }
        val deflater = java.util.zip.Deflater()
        deflater.setInput(raw.toByteArray())
        deflater.finish()
        val idat = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) idat.write(buf, 0, deflater.deflate(buf))
        deflater.end()

        val out = java.io.ByteArrayOutputStream()
        val dos = java.io.DataOutputStream(out)
        dos.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, data: ByteArray) {
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            dos.writeInt(data.size)
            dos.write(typeBytes)
            dos.write(data)
            val crc = java.util.zip.CRC32().apply { update(typeBytes); update(data) }
            dos.writeInt(crc.value.toInt())
        }
        val ihdr = java.nio.ByteBuffer.allocate(13).putInt(width).putInt(height).put(8).put(6).put(0).put(0).put(0).array()
        chunk("IHDR", ihdr)
        chunk("IDAT", idat.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun writeMaskPng(dir: File, name: String): File =
        File(dir, name).apply {
            writeBytes(encodeRgbaPng(4, 4) { x, y -> if (x < 2 && y < 2) 0xFFFF0000.toInt() else 0x00000000 })
        }

    private fun directConfig(baseUrl: String, maxRefs: Int = 5): ImageModelConfig = ImageModelConfig(
        providerType = ImageProviderType.OPENAI_COMPAT,
        baseUrl = baseUrl,
        modelName = "gpt-image-2.6-sunburst",
        apiKey = "test-key",
        size = "1024x1536",
        useEditsDirectUpload = true,
        maxReferenceImages = maxRefs
    )

    @Test
    fun pureTextToImageStillUsesGenerationsAndOmitsSeed() = runBlocking {
        val dir = Files.createTempDirectory("openai-direct-t2i").toFile()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), dir).forComicStaging(dir)
                val cfg = directConfig(server.url("/v1/images/edits").toString())

                val result = service.generateKeyframe(
                    config = cfg,
                    prompt = "黑白灰阶漫画单页",
                    shotLabel = "第1格",
                    outputName = "t2i",
                    aspectRatio = "2:3",
                    seed = 12345L
                )

                val req = server.takeRequest()
                assertEquals("/v1/images/generations", req.path)
                val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
                assertEquals("gpt-image-2.6-sunburst", body.getValue("model").jsonPrimitive.content)
                assertEquals("1024x1536", body.getValue("size").jsonPrimitive.content)
                assertFalse(body.containsKey("seed"))
                assertFalse(body.containsKey("image"))
                assertFalse(body.containsKey("image_urls"))
                assertTrue(result.usedRemote)
                assertArrayEquals(java.util.Base64.getDecoder().decode(IMAGE_TEST_PNG), result.localFile.readBytes())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun singleLocalReferenceUsesMultipartEditsWithImageFieldAndOmitsSeed() = runBlocking {
        val dir = Files.createTempDirectory("openai-direct-single").toFile()
        try {
            val styleRef = writePng(dir, "style.png")
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), dir).forComicStaging(dir)
                val cfg = directConfig(server.url("/v1").toString())

                val result = service.generateKeyframe(
                    config = cfg,
                    prompt = "保持连续灰阶",
                    shotLabel = "第1格",
                    outputName = "single",
                    referenceImageUrls = listOf(styleRef.absolutePath),
                    aspectRatio = "2:3",
                    seed = 99L,
                    negativePrompt = "watermark"
                )

                val req = server.takeRequest()
                assertEquals("POST", req.method)
                assertEquals("/v1/images/edits", req.path)
                assertTrue(req.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
                val rawBody = req.body.readUtf8()
                assertTrue(rawBody.contains("""name="image""""))
                assertFalse(rawBody.contains("""name="image[]""""))
                assertFalse(rawBody.contains("""name="seed""""))
                assertTrue(rawBody.contains("Avoid: watermark"))
                assertTrue(rawBody.contains("Content-Type: image/png"))
                assertTrue(result.usedRemote)
                assertArrayEquals(pngBytes, result.localFile.readBytes())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun multiRefsUseImageArrayWithLocalAndRemoteDownloadCapTenAndNoFallback() = runBlocking {
        val dir = Files.createTempDirectory("openai-direct-multi").toFile()
        try {
            val localRefs = (1..4).map { writePng(dir, "ref_$it.png") }
            val extraLocalRefs = (5..10).map { writePng(dir, "ref_$it.png") }
            MockWebServer().use { server ->
                // 1) 4 local + 1 remote with cap 5 -> downloads remote ref, uploads 5 as image[], cleans temp file
                val remoteRefUrl = server.url("/remote/char.png").toString()
                server.enqueue(
                    MockResponse()
                        .setHeader("Content-Type", "image/png")
                        .setBody(okio.Buffer().write(pngBytes))
                )
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), dir).forComicStaging(dir)

                service.generateKeyframe(
                    config = directConfig(server.url("/v1").toString(), maxRefs = 5),
                    prompt = "多图直传",
                    shotLabel = "第2格",
                    outputName = "multi_5",
                    referenceImageUrls = localRefs.map { it.absolutePath } + remoteRefUrl,
                    aspectRatio = "2:3",
                    seed = 7L
                )

                val downloadReq = server.takeRequest()
                assertEquals("/remote/char.png", downloadReq.path)
                val editReq = server.takeRequest()
                assertEquals("/v1/images/edits", editReq.path)
                val editBody = editReq.body.readUtf8()
                assertEquals(5, Regex("""name="image\[\]"""").findAll(editBody).count())
                assertFalse(editBody.contains("""name="seed""""))
                assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith(".openai_ref_") })

                // 2) cap 10 sends all 10 local files
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                service.generateKeyframe(
                    config = directConfig(server.url("/v1").toString(), maxRefs = 10),
                    prompt = "十图直传",
                    shotLabel = "第3格",
                    outputName = "multi_10",
                    referenceImageUrls = (localRefs + extraLocalRefs).map { it.absolutePath },
                    aspectRatio = "2:3"
                )
                val req10 = server.takeRequest()
                assertEquals("/v1/images/edits", req10.path)
                assertEquals(10, Regex("""name="image\[\]"""").findAll(req10.body.readUtf8()).count())

                // 3) cap 0 sends pure text-to-image to /images/generations
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                service.generateKeyframe(
                    config = directConfig(server.url("/v1").toString(), maxRefs = 0),
                    prompt = "禁用参考图",
                    shotLabel = "第4格",
                    outputName = "cap_0",
                    referenceImageUrls = localRefs.map { it.absolutePath },
                    aspectRatio = "2:3"
                )
                val req0 = server.takeRequest()
                assertEquals("/v1/images/generations", req0.path)

                // 4) 422 must fail loudly without dropping references or retrying on /images/generations
                server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"message":"too many pixels"}}"""))
                val beforeCount = server.requestCount
                val rejected = runCatching {
                    service.generateKeyframe(
                        config = directConfig(server.url("/v1").toString(), maxRefs = 5),
                        prompt = "拒绝测试",
                        shotLabel = "第5格",
                        outputName = "rejected",
                        referenceImageUrls = localRefs.take(2).map { it.absolutePath },
                        aspectRatio = "2:3"
                    )
                }
                assertTrue(rejected.isFailure)
                assertTrue(rejected.exceptionOrNull()?.message.orEmpty().contains("too many pixels"))
                assertEquals(beforeCount + 1, server.requestCount)

                // 5) Missing local file fails before making any network call
                val missing = runCatching {
                    service.generateKeyframe(
                        config = directConfig(server.url("/v1").toString(), maxRefs = 5),
                        prompt = "缺失文件",
                        shotLabel = "第6格",
                        outputName = "missing",
                        referenceImageUrls = listOf(File(dir, "does_not_exist.png").absolutePath),
                        aspectRatio = "2:3"
                    )
                }
                assertTrue(missing.isFailure)
                assertEquals(beforeCount + 1, server.requestCount)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun portraitGenerationAllowsLocalReferencesAndNativeMaskEditOmitsSeed() = runBlocking {
        val dir = Files.createTempDirectory("openai-direct-assets").toFile()
        try {
            val charRef = writePng(dir, "char.png")
            val styleRef = writePng(dir, "style.png")
            val origRef = File(dir, "orig.png").apply {
                writeBytes(encodeRgbaPng(4, 4) { _, _ -> 0xFF224466.toInt() })
            }
            val maskRef = writeMaskPng(dir, "mask.png")
            MockWebServer().use { server ->
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), dir)
                val cfg = directConfig(server.url("/v1").toString(), maxRefs = 5)
                val project = DramaProject("p", "测试", DramaGenre.NOVEL_GENERAL, "", visualStyle = "柔和灰阶")
                val actor = CharacterAsset("c", "p", "林墨", "", "", "黑衣", charRef.absolutePath)

                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                service.generateCharacterPortrait(
                    config = cfg,
                    character = actor,
                    project = project,
                    outputFileName = "portrait",
                    seed = 55L,
                    styleImageUrls = listOf(styleRef.absolutePath)
                )
                val portraitReq = server.takeRequest()
                assertEquals("/v1/images/edits", portraitReq.path)
                val portraitBody = portraitReq.body.readUtf8()
                assertEquals(2, Regex("""name="image\[\]"""").findAll(portraitBody).count())
                assertFalse(portraitBody.contains("""name="seed""""))

                val maskB64 = Base64.getEncoder().encodeToString(origRef.readBytes())
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$maskB64"}]}"""))
                service.editPanelRegion(
                    config = cfg,
                    originalReferenceUrl = origRef.absolutePath,
                    maskReferenceUrl = null,
                    editInstruction = "修改领口",
                    outputName = "mask_edit",
                    aspectRatio = "2:3",
                    seed = 777L,
                    originalImageFile = origRef,
                    maskImageFile = maskRef
                )
                val maskReq = server.takeRequest()
                assertEquals("/v1/images/edits", maskReq.path)
                val maskBody = maskReq.body.readUtf8()
                assertTrue(maskBody.contains("""name="image""""))
                assertTrue(maskBody.contains("""name="mask""""))
                assertFalse(maskBody.contains("""name="seed""""))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun imageModelConfigDefaultsLegacyJsonAndClampsLimits() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString(
            ImageModelConfig.serializer(),
            """{"providerType":"OPENAI_COMPAT","baseUrl":"https://api.openai.com/v1","modelName":"gpt-image-2.6-sunburst","apiKey":"k"}"""
        )
        assertFalse(legacy.useEditsDirectUpload)
        assertFalse(legacy.usesLocalAssetUpload())
        assertEquals(4, legacy.effectiveReferenceLimit())

        val direct = legacy.copy(useEditsDirectUpload = true, maxReferenceImages = 15)
        assertTrue(direct.usesLocalAssetUpload())
        assertEquals(10, direct.effectiveReferenceLimit())

        val directZero = legacy.copy(useEditsDirectUpload = true, maxReferenceImages = -2)
        assertEquals(0, directZero.effectiveReferenceLimit())

        assertFalse(ImageModelConfig(providerType = ImageProviderType.DASHSCOPE_WANX_IMG, useEditsDirectUpload = true).usesLocalAssetUpload())
        assertEquals(4, ImageModelConfig(providerType = ImageProviderType.DASHSCOPE_WANX_IMG, maxReferenceImages = 9).effectiveReferenceLimit())
    }

    @Test
    fun sunburstUrlModeFallsBackToMultipartEditsOnlyWhenGenerationReferenceParamRejected() = runBlocking {
        val dir = Files.createTempDirectory("openai-url-ref-fallback").toFile()
        try {
            MockWebServer().use { server ->
                val refUrl = server.url("/cdn/ref.png").toString()
                server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Unknown parameter: 'image' for this endpoint"}}"""))
                server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(pngBytes)))
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), dir).forComicStaging(dir)
                val cfg = directConfig(server.url("/v1").toString()).copy(useEditsDirectUpload = false)
                val result = service.generateKeyframe(
                    config = cfg,
                    prompt = "图生图参考测试",
                    shotLabel = "第1格",
                    outputName = "url_ref_fallback",
                    referenceImageUrls = listOf(refUrl)
                )
                val first = server.takeRequest()
                val download = server.takeRequest()
                val edit = server.takeRequest()
                assertEquals("/v1/images/generations", first.path)
                assertEquals("/cdn/ref.png", download.path)
                assertEquals("/v1/images/edits", edit.path)
                assertTrue(edit.body.readUtf8().contains("""name="image""""))
                assertTrue(result.usedRemote)
                assertEquals(3, server.requestCount)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sunburstUrlModeDoesNotFallbackOnModerationRefusalOrUnrelatedParameterError() = runBlocking {
        val dir = Files.createTempDirectory("openai-url-ref-no-fallback").toFile()
        try {
            val cases = listOf(
                400 to """{"error":{"message":"Your request was rejected by the safety system: content_policy_violation"}}""",
                422 to """{"error":{"message":"Invalid prompt: text is too long"}}""",
                422 to """{"error":{"message":"Invalid image size format"}}"""
            )
            for ((code, body) in cases) {
                MockWebServer().use { server ->
                    val refUrl = server.url("/cdn/ref.png").toString()
                    server.enqueue(MockResponse().setResponseCode(code).setBody(body))
                    server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(pngBytes)))
                    server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                    val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), dir).forComicStaging(dir)
                    val cfg = directConfig(server.url("/v1").toString()).copy(useEditsDirectUpload = false)
                    val failed = runCatching {
                        service.generateKeyframe(
                            config = cfg,
                            prompt = "参考测试",
                            shotLabel = "第1格",
                            outputName = "url_no_fallback_${code}_${body.hashCode()}",
                            referenceImageUrls = listOf(refUrl)
                        )
                    }
                    assertTrue(failed.isFailure)
                    assertEquals("/v1/images/generations", server.takeRequest().path)
                    assertEquals(1, server.requestCount)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

}
