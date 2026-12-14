package com.huangguo.drama.testutil

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.rules.ExternalResource

class VideoDownloadServer : ExternalResource() {
    private val server = MockWebServer()
    private val videos = ConcurrentHashMap<String, ByteArray>()
    private val nextId = AtomicInteger()
    val baseUrl: String get() = server.url("/").toString()

    override fun before() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val bytes = videos[request.path] ?: return MockResponse().setResponseCode(404)
                return MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody(Buffer().write(bytes))
            }
        }
        server.start()
    }

    fun serve(file: File): String {
        val path = "/videos/${nextId.incrementAndGet()}.mp4"
        videos[path] = file.readBytes()
        return server.url(path).toString()
    }

    override fun after() {
        server.shutdown()
    }
}
