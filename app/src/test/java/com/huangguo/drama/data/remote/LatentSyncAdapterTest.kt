package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class LatentSyncAdapterTest {

    private lateinit var server: MockWebServer
    private lateinit var support: HttpAdapterSupport
    private lateinit var tempDir: File
    private lateinit var service: LipSyncService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        support = HttpAdapterSupport(OkHttpClient())
        tempDir = createTempDirectory("latentsync_test").toFile()
        service = LipSyncService(support, tempDir)
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `validateLipSyncInputs rejects blank and non-http urls and out-of-range duration`() {
        val blankVideo = service.validateLipSyncInputs("", "https://cdn.example.com/a.wav")
        assertTrue(blankVideo.isFailure)
        assertTrue(blankVideo.exceptionOrNull()?.message.orEmpty().contains("视频 URL"))

        val fileVideo = service.validateLipSyncInputs("file:///sdcard/v.mp4", "https://cdn.example.com/a.wav")
        assertTrue(fileVideo.isFailure)
        assertTrue(fileVideo.exceptionOrNull()?.message.orEmpty().contains("http(s)://"))

        val blankAudio = service.validateLipSyncInputs("https://cdn.example.com/v.mp4", "   ")
        assertTrue(blankAudio.isFailure)
        assertTrue(blankAudio.exceptionOrNull()?.message.orEmpty().contains("音频 URL"))

        val ftpAudio = service.validateLipSyncInputs("https://cdn.example.com/v.mp4", "ftp://cdn.example.com/a.wav")
        assertTrue(ftpAudio.isFailure)
        assertTrue(ftpAudio.exceptionOrNull()?.message.orEmpty().contains("http(s)://"))

        val badDurationZero = service.validateLipSyncInputs(
            "https://cdn.example.com/v.mp4",
            "https://cdn.example.com/a.wav",
            durationSeconds = 0
        )
        assertTrue(badDurationZero.isFailure)
        assertTrue(badDurationZero.exceptionOrNull()?.message.orEmpty().contains("1..60"))

        val badDurationOver = service.validateLipSyncInputs(
            "https://cdn.example.com/v.mp4",
            "https://cdn.example.com/a.wav",
            durationSeconds = 61
        )
        assertTrue(badDurationOver.isFailure)
        assertTrue(badDurationOver.exceptionOrNull()?.message.orEmpty().contains("1..60"))
    }

    @Test
    fun `validateLipSyncInputs accepts valid http and https urls within duration bounds`() {
        assertTrue(
            service.validateLipSyncInputs(
                videoUrl = "https://cdn.example.com/shot_01.mp4",
                audioUrl = "http://127.0.0.1:8080/dialogue.wav",
                durationSeconds = 1
            ).isSuccess
        )
        assertTrue(
            service.validateLipSyncInputs(
                videoUrl = "https://cdn.example.com/shot_01.mp4",
                audioUrl = "https://cdn.example.com/dialogue.mp3",
                durationSeconds = 60
            ).isSuccess
        )
    }

    @Test
    fun `fal latentsync submits queue polls IN_QUEUE to COMPLETED fetches response_url and downloads mp4`() = runTest {
        val fakeMp4 = "FAKE_FAL_LATENTSYNC_MP4".toByteArray()
        val statusUrl = server.url("/fal-ai/latentsync/requests/req_fal_1001/status").toString()
        val responseUrl = server.url("/fal-ai/latentsync/requests/req_fal_1001").toString()
        val videoDownloadUrl = server.url("/media/latentsync_out.mp4").toString()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "request_id": "req_fal_1001",
                      "status": "IN_QUEUE",
                      "status_url": "$statusUrl",
                      "response_url": "$responseUrl"
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"status":"IN_QUEUE"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"status":"COMPLETED","response_url":"$responseUrl"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"video":{"url":"$videoDownloadUrl","content_type":"video/mp4"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "video/mp4")
                .setBody(Buffer().write(fakeMp4))
        )

        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.FAL_LATENTSYNC,
            baseUrl = server.url("").toString(),
            apiKey = "fal-key-secret-123"
        )

        val outputFile = service.applyLipSync(
            config = config,
            videoUrl = "https://cdn.example.com/input_shot.mp4",
            audioUrl = "https://cdn.example.com/input_audio.wav",
            shotId = "shot_fal_01",
            pollIntervalMs = 1L,
            maxAttempts = 5
        )

        assertTrue(outputFile.exists())
        assertTrue("Unexpected lipsync filename: ${outputFile.name}", outputFile.name.startsWith("lipsync_shot_fal_01_") && outputFile.name.endsWith(".mp4"))
        assertArrayEquals(fakeMp4, outputFile.readBytes())

        val submitReq = server.takeRequest()
        assertEquals("POST", submitReq.method)
        assertEquals("/fal-ai/latentsync", submitReq.path)
        assertEquals("Key fal-key-secret-123", submitReq.getHeader("Authorization"))
        val submitBody = submitReq.body.readUtf8()
        assertTrue(submitBody.contains("\"video_url\":\"https://cdn.example.com/input_shot.mp4\""))
        assertTrue(submitBody.contains("\"audio_url\":\"https://cdn.example.com/input_audio.wav\""))

        val poll1 = server.takeRequest()
        assertEquals("GET", poll1.method)
        assertEquals("/fal-ai/latentsync/requests/req_fal_1001/status", poll1.path)
        assertEquals("Key fal-key-secret-123", poll1.getHeader("Authorization"))

        val poll2 = server.takeRequest()
        assertEquals("GET", poll2.method)
        assertEquals("/fal-ai/latentsync/requests/req_fal_1001/status", poll2.path)
        assertEquals("Key fal-key-secret-123", poll2.getHeader("Authorization"))

        val resultReq = server.takeRequest()
        assertEquals("GET", resultReq.method)
        assertEquals("/fal-ai/latentsync/requests/req_fal_1001", resultReq.path)
        assertEquals("Key fal-key-secret-123", resultReq.getHeader("Authorization"))

        val downloadReq = server.takeRequest()
        assertEquals("GET", downloadReq.method)
        assertEquals("/media/latentsync_out.mp4", downloadReq.path)
    }

    @Test
    fun `fal latentsync throws diagnostic AdapterException when status is FAILED`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"request_id":"req_fail_01","status":"IN_QUEUE"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"status":"FAILED","error":"No face detected in target video"}""")
        )

        val config = LipSyncModelConfig(
            providerType = LipSyncProviderType.FAL_LATENTSYNC,
            baseUrl = server.url("").toString(),
            apiKey = "fal-key-fail"
        )

        try {
            service.applyLipSync(
                config = config,
                videoUrl = "https://cdn.example.com/no_face.mp4",
                audioUrl = "https://cdn.example.com/voice.wav",
                shotId = "shot_fal_fail",
                pollIntervalMs = 1L,
                maxAttempts = 3
            )
            fail("Expected AdapterException on FAILED status")
        } catch (e: AdapterException) {
            assertTrue(e.message.contains("No face detected in target video"))
            assertTrue(e.rawBody.contains("FAILED"))
            assertFalse(File(tempDir, "lipsync_shot_fal_fail.mp4").exists())
        }

        val submitReq = server.takeRequest()
        assertEquals("/fal-ai/latentsync", submitReq.path)
        val pollReq = server.takeRequest()
        assertEquals("/fal-ai/latentsync/requests/req_fail_01/status", pollReq.path)
    }
}
