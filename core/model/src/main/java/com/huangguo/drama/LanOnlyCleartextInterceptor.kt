package com.huangguo.drama

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.net.UnknownServiceException
import java.util.Locale

// Application interceptors run once per call. Network interceptors also see OkHttp follow-ups.
fun OkHttpClient.Builder.lanOnlyCleartext() = apply {
    if (interceptors().none { it is LanOnlyCleartextInterceptor }) addInterceptor(LanOnlyCleartextInterceptor())
    if (networkInterceptors().none { it is LanOnlyCleartextInterceptor }) addNetworkInterceptor(LanOnlyCleartextInterceptor())
}

class LanOnlyCleartextInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (!url.isHttps) {
            val peer = chain.connection()?.socket()?.inetAddress
            if (!isLanOrLocalHost(url.host) || (peer != null && !peer.isLoopbackAddress &&
                    !peer.isSiteLocalAddress && !peer.isLinkLocalAddress &&
                    !(peer.address.size == 16 && (peer.address[0].toInt() and 0xfe) == 0xfc))) {
                throw UnknownServiceException(
                "Cleartext HTTP to public host '${url.host}' is blocked by LanOnlyCleartextInterceptor. " +
                    "Use https:// for public endpoints or a loopback/LAN address."
                )
            }
        }
        val response = chain.proceed(request)
        if (response.isRedirect) {
            val target = response.header("Location")?.let(url::resolve)
            if (target != null && !target.isHttps && !isLanOrLocalHost(target.host)) {
                response.close()
                throw UnknownServiceException("Cleartext HTTP redirect to a public host is blocked. Use https:// instead.")
            }
        }
        return response
    }

    companion object {
        fun isLanOrLocalUrl(rawUrl: String): Boolean {
            val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
            val scheme = parsed.scheme.lowercase(Locale.ROOT)
            return (scheme == "http" || scheme == "https") && isLanOrLocalHost(parsed.host)
        }

        fun isLanOrLocalHost(rawHost: String): Boolean {
            val host = rawHost.trim()
                .lowercase(Locale.ROOT)
                .removePrefix("[")
                .removeSuffix("]")
                .trimEnd('.')
            if (host.isEmpty()) return false
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1" ||
                host == "10.0.2.2" || host == "10.0.3.2"
            ) {
                return true
            }
            if (host.endsWith(".local") && host.length > ".local".length) {
                return true
            }
            val octets = parseIpv4Octets(host) ?: return false
            val a = octets[0]
            val b = octets[1]
            return a == 10 ||
                a == 127 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254)
        }

        private fun parseIpv4Octets(host: String): IntArray? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            val result = IntArray(4)
            for (i in 0 until 4) {
                val part = parts[i]
                if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) {
                    return null
                }
                val value = part.toIntOrNull() ?: return null
                if (value !in 0..255) return null
                result[i] = value
            }
            return result
        }
    }
}
