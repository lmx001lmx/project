package com.huangguo.drama.data.remote

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Closeable

/** Limits apply before allocating a whole line or parsing its JSON. */
class StreamSizeLimitException(message: String) : IOException(message)

internal class BoundedSseReader(
    stream: InputStream,
    private val maxLineChars: Int = 1024 * 1024,
    private val maxTotalChars: Long = 8L * 1024 * 1024
) : Closeable {
    private val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
    private var total = 0L
    fun readLine(): String? {
        val line = StringBuilder()
        while (true) {
            val ch = reader.read()
            if (ch < 0) return if (line.isEmpty()) null else line.toString()
            if (++total > maxTotalChars) throw StreamSizeLimitException("SSE 响应超过累计容量上限")
            if (ch == '\n'.code) return line.toString().removeSuffix("\r")
            if (line.length >= maxLineChars && !(line.length == maxLineChars && ch == '\r'.code))
                throw StreamSizeLimitException("SSE 数据帧超过容量上限")
            line.append(ch.toChar())
        }
    }
    override fun close() = reader.close()
}
