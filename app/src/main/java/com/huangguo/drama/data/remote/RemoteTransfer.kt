package com.huangguo.drama.data.remote

import com.huangguo.drama.lanOnlyCleartext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.UnknownHostException

internal const val IMAGE_LIMIT = 32L * 1024 * 1024
internal const val AUDIO_LIMIT = 128L * 1024 * 1024
internal const val VIDEO_LIMIT = 2L * 1024 * 1024 * 1024
private const val JSON_LIMIT = 16L * 1024 * 1024

// Content-Length can be absent or describe compressed bytes. Always bound the decoded stream too.
internal fun ResponseBody.boundedBytes(limit: Long = JSON_LIMIT): ByteArray {
    if (contentLength() > limit || source().request(limit + 1)) throw IOException("响应超过 $limit 字节上限")
    return source().readByteArray()
}

internal fun ResponseBody.boundedText(): String = boundedBytes().toString(Charsets.UTF_8)

internal fun ResponseBody.copyBounded(output: OutputStream, limit: Long): Long {
    if (contentLength() > limit) throw IOException("媒体超过 $limit 字节上限")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    byteStream().use { input ->
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > limit) throw IOException("媒体超过 $limit 字节上限")
            output.write(buffer, 0, count)
        }
    }
    return total
}

internal fun OkHttpClient.Builder.sameOriginRedirects() = addNetworkInterceptor { chain ->
    if (!hasSameOrigin(chain.call().request().url, chain.request().url)) {
        throw IOException("已拒绝向其他站点转发带认证的请求")
    }
    chain.proceed(chain.request())
}

private fun InetAddress.isPrivatePeer(): Boolean {
    if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) return true
    val bytes = address
    val first = bytes[0].toInt() and 255
    return if (bytes.size == 16) (first and 0xfe) == 0xfc
    else first == 0 || first >= 240 || (first == 100 && (bytes[1].toInt() and 255) in 64..127)
}

/** A provider can link to public CDN assets. Private downloads require its exact configured origin. */
internal fun OkHttpClient.mediaDownloads(providerBase: String): OkHttpClient {
    val trusted = providerBase.trim().toHttpUrlOrNull()
    val resolver = dns
    return newBuilder().lanOnlyCleartext()
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname: String): List<InetAddress> = resolver.lookup(hostname).also { addresses ->
                if (hostname != trusted?.host && addresses.any { it.isPrivatePeer() }) {
                    throw UnknownHostException("拒绝下载未配置的本机或内网资源")
                }
            }
        })
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            val peer = chain.connection()?.socket()?.inetAddress
            if ((trusted == null || !hasSameOrigin(url, trusted)) &&
                (!url.isHttps || peer == null || peer.isPrivatePeer())) {
                throw IOException("第三方媒体必须使用公网 HTTPS 地址")
            }
            chain.proceed(chain.request())
        }.build()
}
