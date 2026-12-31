package com.huangguo.drama

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream

suspend fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var remaining = maxBytes
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining + 1).toInt())
        if (count < 0) break
        require(count > 0 && count <= remaining) { "文件过大或无法读取（上限 ${maxBytes / 1024 / 1024} MB）" }
        output.write(buffer, 0, count)
        remaining -= count
    }
    require(remaining < maxBytes) { "所选文件为空" }
}
