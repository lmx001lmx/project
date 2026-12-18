package com.huangguo.drama.data.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class RemoteTransferTest {
    @Test
    fun redirectsCannotForwardModelCredentialsToAnotherOrigin() {
        MockWebServer().use { provider ->
            MockWebServer().use { other ->
                other.enqueue(MockResponse().setBody("unexpected"))
                provider.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/")))
                val request = Request.Builder().url(provider.url("/")).header("X-Key", "local-key").build()
                assertThrows(IOException::class.java) {
                    OkHttpClient().forModelSubmissions().newCall(request).execute().close()
                }
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test
    fun mediaDownloadsAllowHttpAndRedirectsToAnotherLocalPort() {
        MockWebServer().use { provider ->
            MockWebServer().use { media ->
                media.enqueue(MockResponse().setBody("image"))
                provider.enqueue(MockResponse().setResponseCode(302).setHeader("Location", media.url("/image")))
                val request = Request.Builder().url(provider.url("/media")).build()
                OkHttpClient().newCall(request).execute().use { response ->
                    assertEquals(200, response.code)
                    assertEquals("image", response.body!!.string())
                }
                val received = media.takeRequest()
                assertEquals(null, received.getHeader("Authorization"))
                assertEquals(null, received.getHeader("X-Key"))
            }
        }
    }

    @Test
    fun chunkedStreamsEnforceLimitAndAcceptExactSizeOnLanOrigin() {
        MockWebServer().use { server ->
            val url = server.url("/media")
            val client = OkHttpClient()
            val request = Request.Builder().url(url).build()
            for (size in listOf(4L, 3L)) {
                server.enqueue(MockResponse().setChunkedBody("1234", 1))
                client.newCall(request).execute().use { response ->
                    val output = ByteArrayOutputStream()
                    if (size == 4L) assertEquals(size, response.body!!.copyBounded(output, size))
                    else assertThrows(IOException::class.java) { response.body!!.copyBounded(output, size) }
                    assertFalse(output.size() > size)
                }
            }
        }
    }

    @Test
    fun exceptionsScrubBothTheDisplayMessageAndDiagnosticExcerpt() {
        val raw = "https://example.test/file?signature=private-value"
        val error = AdapterException(403, raw, raw)
        assertFalse(error.message.contains("private-value"))
        assertFalse(error.rawBody.contains("private-value"))
    }
}
