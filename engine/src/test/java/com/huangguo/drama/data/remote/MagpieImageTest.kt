package com.huangguo.drama.data.remote

import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicRegionMaskCompositor
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val IMAGE_TEST_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEUlEQVR4nGP4z8DwH4QZYAwAR8oH+WdZbrcAAAAASUVORK5CYII="

class MagpieImageTest {
    private val dir = Files.createTempDirectory("magpie").toFile()
    private val server = MockWebServer()
    private val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.SECONDS).build()), dir)
    private val gpt = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, server.url("/v1").toString(),
        "remote/openai/gpt-image-2", "mock", magpieMode = true, maxRetries = 0)
    private val ark = gpt.copy(modelName = "ark/doubao-seedream-5-0-pro")
    private fun image(name: String, data: String = IMAGE_TEST_PNG) = File(dir, name).apply {
        writeBytes(Base64.getDecoder().decode(data))
    }
    private val actor = image("actor.png")
    private val style = image("style.png")
    private val mask = image("mask.png", "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEklEQVR4nGP4z8DwH4iBJJQBADzVBfsDCB7UAAAAAElFTkSuQmCC")
    private val refs = listOf(actor.path, style.path)
    private val remote = listOf("https://example.invalid/actor", "https://example.invalid/style")
    private fun ok() = MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}""")
    private fun reject(code: Int, reason: String) = MockResponse().setResponseCode(code)
        .setBody("""{"error":{"message":"$reason"}}""").setHeader("Retry-After", "0")
    private suspend fun draw(cfg: ImageModelConfig, input: List<String> = emptyList()) = service.generateKeyframe(
        cfg, "渡口", "镜1", "result", referenceImageUrls = input, seed = 777, aspectRatio = "3:4")
    private suspend fun edit(cfg: ImageModelConfig): GeneratedKeyframeResult {
        val hint = ComicRegionMaskCompositor.prepareReferenceMask(actor, mask, File(dir, "guide.png"))!!
        return service.editPanelRegion(cfg, actor.path, hint.path, "整理衣领", "edit", seed = 88,
            originalImageFile = actor, maskImageFile = mask, referenceImageUrls = listOf(actor.path, hint.path, style.path),
            referenceInstructions = listOf("画风参考"))
    }

    @After fun close() { server.shutdown(); dir.deleteRecursively() }

    @Test fun modeIsOptInAndPersisted() {
        val old = Json.decodeFromString<ImageModelConfig>("""{"providerType":"OPENAI_COMPAT"}""")
        assertFalse(old.usesMagpie())
        assertFalse(gpt.sameBillingRoute(gpt.copy(magpieMode = false)))
        assertTrue(Json.decodeFromString<ImageModelConfig>(Json.encodeToString(ImageModelConfig.serializer(), gpt)).usesMagpie())
        assertEquals(10, gpt.copy(maxReferenceImages = 12).effectiveReferenceLimit())
        assertEquals("960x1280", gpt.copy(size = "2K").sizeForProfile(null, magpie = false))
        assertEquals("2K", gpt.copy(size = "2K").sizeForProfile(null, magpie = true))
    }

    @Test fun bothModelsSendAllFilesWithoutImageHostOrSeed() = runTest {
        for (cfg in listOf(gpt, ark)) {
            server.enqueue(ok())
            val submission = ModelSubmission { }
            withContext(submission) { draw(cfg, refs) }
            val req = server.takeRequest()
            assertEquals("/v1/images/edits", req.path)
            val form = req.body.readUtf8()
            assertEquals(2, Regex("filename=").findAll(form).count())
            assertTrue(form.contains("name=\"image[]\""))
            assertFalse(form.contains("name=\"seed\""))
            assertTrue(form.contains(cfg.modelName))
            assertEquals(2, submission.imageRequest!!.referenceCount)
            assertNull(submission.imageRequest!!.submittedSeed)
            assertTrue(form.contains(submission.imageRequest!!.size))
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun zeroLimitAndAssetNumberingMatchActualAttachments() = runTest {
        val ch = CharacterAsset("a", "p", "青", "主角", "黑发", "布衣", actor.path)
        for (limit in listOf(0, 2)) {
            server.enqueue(ok())
            service.generateCharacterPortrait(ark.copy(maxReferenceImages = limit), ch,
                DramaProject("p", "测试", DramaGenre.NOVEL_GENERAL, ""), "portrait", seed = 234,
                styleImageUrls = listOf(style.path, mask.path))
            val body = server.takeRequest().body.readUtf8()
            assertEquals(limit, Regex("filename=").findAll(body).count())
            assertFalse(body.contains("第3张图"))
            assertEquals(limit > 0, body.contains("第1张图"))
            assertFalse(body.contains("seed\""))
        }
        server.enqueue(ok())
        service.generateCharacterTurnaroundSheet(ark.copy(magpieMode = false, useImageArray = true, maxReferenceImages = 0),
            ch.copy(referenceImageUrl = remote.first()), "漫画", File(dir, "sheet.png"), styleImageUrls = remote).getOrThrow()
        val json = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertFalse(json.containsKey("image"))
        assertFalse(json.containsKey("image_urls"))
    }

    @Test fun rejectionsNeverRemoveReferencesOrRetryPolicyFailures() = runTest {
        val cfg = ark.copy(magpieMode = false, maxRetries = 3)
        for ((code, reason) in listOf(400 to "content_policy_violation", 422 to "unsupported image", 503 to "审核未通过")) {
            server.enqueue(reject(code, reason))
            val result = runCatching { draw(cfg, remote) }
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains(reason))
        }
        assertEquals(3, server.requestCount)
        assertTrue(runCatching { draw(cfg, refs) }.isFailure)
        assertEquals(3, server.requestCount)
    }

    @Test fun nativeGptAndReferenceSeedreamEachUseOnePost() = runTest {
        for (cfg in listOf(gpt, ark)) {
            server.enqueue(ok())
            val result = edit(cfg)
            assertTrue(result.outsideMaskPreserved)
            val req = server.takeRequest()
            assertEquals("/v1/images/edits", req.path)
            val form = req.body.readUtf8()
            assertEquals(3, Regex("filename=").findAll(form).count())
            assertEquals(cfg == gpt, form.contains("name=\"mask\""))
            assertEquals(cfg == ark, form.contains("white area"))
            assertTrue(form.contains("画风参考"))
            assertEquals(if (cfg == gpt) "MASK_NATIVE" else "REFERENCE_REDRAW", result.editMode)
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun editsStopOnRefusalAndMissingMandatoryInputs() = runTest {
        server.enqueue(reject(400, "content_policy_violation"))
        assertTrue(runCatching { edit(gpt.copy(maxRetries = 3)) }.isFailure)
        assertTrue(runCatching { edit(ark.copy(maxReferenceImages = 0)) }.isFailure)
        assertEquals(1, server.requestCount)
    }

    @Test fun nativeMaskDoesNotDisplaceTheCharacterReferenceOrShiftItsNumber() = runTest {
        val store = ComicBookStore(dir)
        val panel = ComicPanel("pane", 0, visualPrompt = "渡口", imagePath = actor.path,
            characterNames = listOf("沈青"), status = ComicPanelStatus.READY)
        store.saveChapter(ComicChapter("chapter", "project", 1, "开篇", panels = listOf(panel), mixedAspectRequested = true))
        val generator = ComicGenerationPipeline.createImageServicePanelGenerator(service, gpt.copy(maxReferenceImages = 2))
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = generator)
        server.enqueue(ok())
        val result = pipeline.generatePanelRegionEdit("project", "chapter", "pane", "整理衣领", mask,
            characterPortraitMap = mapOf("沈青" to style.path))
        assertEquals(ComicPanelStatus.READY, result.panels.single().status)
        assertEquals(1, server.requestCount)
        val body = server.takeRequest().body.readUtf8()
        assertEquals(3, Regex("filename=").findAll(body).count())
        assertTrue(body.contains("第2张图"))
        assertFalse(body.contains("第3张图"))
    }

    @Test fun zeroReferenceLimitBlocksNativeEditsEvenWithoutExtraImages() = runTest {
        assertTrue(runCatching {
            service.editPanelRegion(gpt.copy(maxReferenceImages = 0), actor.path, null, "整理衣领", "edit",
                originalImageFile = actor, maskImageFile = mask)
        }.isFailure)
        assertTrue(gpt.copy(modelName = "group/my-gpt-image-mix").usesReferenceMask())
        assertTrue(runCatching { draw(gpt.copy(size = "0x1024")) }.isFailure)
        assertEquals(0, server.requestCount)
    }

    @Test fun onlyAnUnsupportedEndpointCanTriggerLegacyMaskFallback() = runTest {
        val legacy = gpt.copy(magpieMode = false, maxRetries = 1)
        suspend fun legacyEdit() = withContext(ModelSubmission { }) {
            service.editPanelRegion(legacy, remote.first(), remote.last(), "衣领", "edit",
                originalImageFile = actor, maskImageFile = mask)
        }
        server.enqueue(reject(404, "model not found"))
        assertTrue(runCatching { legacyEdit() }.isFailure)
        assertEquals(1, server.requestCount)
        server.enqueue(reject(404, "unknown endpoint"))
        server.enqueue(ok())
        assertEquals("REFERENCE_REDRAW", legacyEdit().editMode)
        assertEquals(3, server.requestCount)
    }

    @Test fun jpegFromCdnIsTranscodedBeforePublishingPng() = runTest {
        // A real 12 × 8 JPEG, without a compile-time dependency on java.desktop.
        val jpeg = Base64.getDecoder().decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/" +
                "2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAAIAAwDASIAAhEBAxEB/" +
                "8QAFQABAQAAAAAAAAAAAAAAAAAAAAf/xAAUEAEAAAAAAAAAAAAAAAAAAAAA/8QAFQEBAQAAAAAAAAAAAAAAAAAABQf/xAAUEQEAAAAAAAAAAAAAAAAAAAAA/9oADAMBAAIRAxEAPwCOALiMf//Z"
        )
        server.enqueue(MockResponse().setBody("""{"data":[{"url":"${server.url("/cdn.jpg")}"}]}"""))
        server.enqueue(MockResponse().setBody(Buffer().write(jpeg)))
        val output = draw(ark).localFile
        assertEquals("result.png", output.name)
        assertEquals("png", ComicExporter.imageExtension(output))
        assertTrue(ComicExporter.isDecodableImage(output))
        // PNG IHDR contains big-endian width and height immediately after the type.
        java.io.RandomAccessFile(output, "r").use { png ->
            png.seek(16)
            assertEquals(12, png.readInt())
            assertEquals(8, png.readInt())
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun invalidImagesNeverReplaceExistingFileAndNestedReasonSurvives() = runTest {
        val old = image("result.png")
        server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"AQID"}]}"""))
        assertTrue(runCatching { draw(gpt) }.isFailure)
        server.enqueue(MockResponse().setBody("""{"data":[{"url":"${server.url("/cdn")}"}]}"""))
        server.enqueue(MockResponse().setBody("<html>error</html>"))
        assertTrue(runCatching { draw(ark) }.isFailure)
        server.enqueue(MockResponse().setBody("""{"data":[{"error":{"code":"Blocked","message":"审核未通过"}}]}"""))
        assertTrue(runCatching { draw(ark) }.exceptionOrNull()?.message.orEmpty().contains("审核未通过"))
        assertArrayEquals(actor.readBytes(), old.readBytes())
        assertFalse(dir.listFiles()!!.any { it.name.startsWith(".image_") })
    }

    @Test fun inlineBeatsExpiredUrlAndHandlesEscapedDataUri() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"url":"${server.url("/expired")}","b64_json":"$IMAGE_TEST_PNG"}]}"""))
        assertTrue(ComicExporter.isDecodableImage(draw(ark).localFile))
        server.enqueue(MockResponse().setBody("""{"data":[{"url":"data:image\/png;base64,$IMAGE_TEST_PNG"}]}"""))
        assertTrue(ComicExporter.isDecodableImage(draw(gpt).localFile))
        assertEquals(2, server.requestCount)
    }

    @Test fun onlyFirstDataItemCanSupplyInlineArtwork() {
        val staged = File(dir, "first-image")
        val reader = ImageResponseReader(staged)
        val payload = """{"meta":{"data":[{"b64_json":"ignored!"}]},
            "data":[{"preview":{"url":"data:image/png;base64,ignored!"},"b64_json":"-_8="},
            {"b64_json":"other!"}]}"""
        val metadata = reader.read(Buffer().writeUtf8(payload).asResponseBody())
        assertArrayEquals(byteArrayOf(0xfb.toByte(), 0xff.toByte()), staged.readBytes())
        assertTrue(metadata.contains("ignored!") && metadata.contains("other!"))
        assertFalse(metadata.contains("-_8="))
    }

    @Test fun largeChunkedInlinePayloadIsStreamedAndInvalidEnvelopeNeverPublishes() {
        val staged = File(dir, "staging")
        val reader = ImageResponseReader(staged)
        val source = Buffer().writeUtf8("""{"data":[{"b64_json":"""" )
        val block = "A".repeat(16384)
        repeat(1024) { source.writeUtf8(block) }
        source.writeUtf8("\"}]}")
        val body = source.asResponseBody()
        assertTrue(reader.read(body).length < 128)
        assertEquals(12L * 1024 * 1024, staged.length())
        assertTrue(runCatching { reader.read(Buffer().writeUtf8("""{"data":[{"b64_json":"abc""").asResponseBody()) }.isFailure)
    }

    @Test fun sizesRespectPanelQualityAndModelLimits() {
        val comic = service.forComicStaging(dir)
        assertEquals("2048x2048", comic.resolveEffectiveSize(gpt.copy(size = "2048x2048"), "1:1"))
        assertEquals("2048x2048", comic.resolveEffectiveSize(ark.copy(size = "2K"), "1:1"))
        assertEquals("1024x1536", comic.resolveEffectiveSize(gpt.copy(modelName = "account/gpt-image-1.5"), "3:4"))
        val lite = ark.copy(modelName = "ark/seedream-5.0-lite", size = "4K")
        assertEquals("4096x4096", comic.resolveEffectiveSize(lite, "1:1"))
        for (tier in listOf("1K", "2K", "4K")) for (ratio in listOf("3:4", "21:9", "9:16", "1:1")) {
            val (w, h) = comic.resolveEffectiveSize(gpt.copy(size = tier), ratio).split('x').map(String::toInt)
            assertTrue(w % 16 == 0 && h % 16 == 0 && maxOf(w, h) <= 3840)
            assertTrue(w * h in 655360..8294400)
            val (x,y) = ratio.split(':').map(String::toInt)
            assertEquals(w * y, h * x)
        }
    }
}
