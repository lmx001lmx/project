package com.huangguo.drama

import java.util.Locale

object NetworkAddresses {
    fun isLanOrLocalHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase(Locale.ROOT)
            .removePrefix("[").removeSuffix("]").trimEnd('.')
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1" ||
            host == "10.0.2.2" || host == "10.0.3.2") return true
        if (host.endsWith(".local") && host.length > ".local".length) return true
        if (host.contains(':')) {
            return host.substringBefore(':').toIntOrNull(16)?.let { (it and 0xfe00) == 0xfc00 } == true
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return false
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
        }
        return octets[0] == 10 || octets[0] == 127 ||
            (octets[0] == 172 && octets[1] in 16..31) || (octets[0] == 192 && octets[1] == 168)
    }
}
