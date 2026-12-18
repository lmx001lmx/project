package com.huangguo.drama.data.remote

import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import java.io.IOException
import java.io.OutputStream

internal const val IMAGE_LIMIT = 32L * 1024 * 1024
internal const val AUDIO_LIMIT = 128L * 1024 * 1024
internal const val VIDEO_LIMIT = 2L * 1024 * 1024 * 1024
private const val JSON_LIMIT = 16L * 1024 * 1024

internal class ResponseTooLargeException(message: String) : IOException(message)

// Content-Length can be absent or describe compressed bytes. Always bound the decoded stream too.
internal fun ResponseBody.boundedBytes(limit: Long = JSON_LIMIT): ByteArray {
    if (contentLength() > limit || source().request(limit + 1)) throw ResponseTooLargeException("响应超过 $limit 字节上限")
    return source().readByteArray()
}

internal fun ResponseBody.boundedText(): String = boundedBytes().toString(Charsets.UTF_8)

fun ResponseBody.copyBounded(output: OutputStream, limit: Long): Long {
    if (contentLength() > limit) throw ResponseTooLargeException("媒体超过 $limit 字节上限")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    byteStream().use { input ->
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > limit) throw ResponseTooLargeException("媒体超过 $limit 字节上限")
            output.write(buffer, 0, count)
        }
    }
    return total
}

internal fun OkHttpClient.Builder.sameOriginRedirects(
    trustedOrigin: (okhttp3.Interceptor.Chain) -> okhttp3.HttpUrl? = { it.call().request().url }
) = addNetworkInterceptor { chain ->
    val origin = trustedOrigin(chain)
    if (origin != null && !hasSameOrigin(origin, chain.request().url)) {
        throw IOException("已拒绝向其他站点转发带认证的请求")
    }
    chain.proceed(chain.request())
}
