package com.huangguo.drama.ui.models

import java.net.URI

fun isValidHttpUrl(url: String): Boolean = runCatching {
    val uri = URI(url.trim()).parseServerAuthority()
    val host = uri.host.orEmpty()
    (uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) &&
        host.isNotBlank() && host.any { it.isLetterOrDigit() } &&
        uri.rawUserInfo == null && (uri.port == -1 || uri.port in 1..65535)
}.getOrDefault(false)
