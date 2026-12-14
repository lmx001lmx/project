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
    fun redirectsCannotForwardCredentialsOrDownloadFromAnUnconfiguredLocalPort() {
        MockWebServer().use { provider ->
            MockWebServer().use { other ->
                val base = provider.url("/")
                val client = OkHttpClient()
                other.enqueue(MockResponse().setBody("unexpected"))
                for (guarded in listOf(client.forModelSubmissions(), client.mediaDownloads(base.toString()))) {
                    provider.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/")))
                    val request = Request.Builder().url(base).header("X-Key", "local-key").build()
                    assertThrows(IOException::class.java) { guarded.newCall(request).execute().close() }
                    assertEquals(0, other.requestCount)
                }
            }
        }
    }

    @Test
    fun chunkedStreamsEnforceLimitAndAcceptExactSizeOnConfiguredLanOrigin() {
        MockWebServer().use { server ->
            val url = server.url("/media")
            val client = OkHttpClient().mediaDownloads(url.toString())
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
