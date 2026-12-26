package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ImageCapacityAndUploadTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `retry and concurrent jobs share the same rolling profile limit`() = runTest {
        val limiter = ProviderRpmLimiter({ testScheduler.currentTime })
        val support = HttpAdapterSupport(OkHttpClient())
        val config = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, rpmBucketKey = "shared", rpmLimit = 1)
        val attempts = mutableListOf<Long>()
        suspend fun submit(retry: Boolean) {
            var rejected = retry
            postImageSubmissionWithRetry(config, support, null, PaidRetryBudget(1), limiter = limiter) {
                attempts += testScheduler.currentTime
                if (rejected) {
                    rejected = false
                    HttpCallResult(429, false, "busy", null, 1L)
                } else HttpCallResult(200, true, "ok", null)
            }
        }
        val first = async { submit(true) }
        runCurrent()
        val cancelled = async { submit(false) }
        runCurrent()
        cancelled.cancelAndJoin()
        limiter.acquire("another-profile", 1)
        assertEquals(0L, testScheduler.currentTime)
        val second = async { submit(false) }
        awaitAll(first, second)
        assertEquals(listOf(0L, 60_000L, 120_000L), attempts)
    }

    @Test fun `vision waits for quota before trying to read the image`() = runTest {
        val profile = AgentModelProfile(UUID.randomUUID().toString(), "vision", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://example.invalid/v1", "vision", "key", rpmLimit = 1)
        ProviderRpmLimiter.shared.acquire(profile.id, 1)
        val request = async {
            NovelAgentClient().inspectImage(profile, "test", "missing-file", "test")
        }
        runCurrent()
        assertFalse(request.isCompleted)
        request.cancelAndJoin()
    }

    @Test fun `public uploads deduplicate by content even when file metadata stays the same`() = runBlocking {
        val count = AtomicInteger()
        val uploader = ImageHostUploader(fakeClient { "https://cdn.example/${count.incrementAndGet()}" }, null)
        val config = ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE)
        val image = temp.newFile("reference.png").apply { writeText("before") }
        val stamp = image.lastModified()
        val urls = List(12) { async { uploader.uploadImage(config, image) } }.awaitAll()
        assertEquals(setOf("https://cdn.example/1"), urls.toSet())
        image.writeText("after!")
        assertTrue(image.setLastModified(stamp))
        assertEquals("https://cdn.example/2", uploader.uploadImage(config, image))
        assertEquals(2, count.get())
    }

    @Test fun `custom hosts always refresh signed URLs and isolate accounts`() = runBlocking {
        val headers = mutableListOf<String?>()
        val uploader = ImageHostUploader(fakeClient { request ->
            headers += request.header("Authorization")
            """{"data":{"url":"https://cdn.example/${headers.size}"}}"""
        }, null)
        val image = temp.newFile("test.png").apply { writeText("image") }
        val config = ImageHostConfig(uploadUrl = "https://example.invalid/upload", apiKey = "account-1")
        assertEquals("https://cdn.example/1", uploader.uploadImage(config, image))
        assertEquals("https://cdn.example/2", uploader.uploadImage(config, image))
        assertEquals("https://cdn.example/3", uploader.uploadImage(config.copy(apiKey = "account-2"), image))
        assertEquals(listOf("Bearer account-1", "Bearer account-1", "Bearer account-2"), headers)
    }

    private fun fakeClient(body: (okhttp3.Request) -> String) = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
            .body(body(chain.request()).toResponseBody()).build()
    }.build()
}
