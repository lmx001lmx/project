package com.huangguo.drama.security

/** One policy for transport errors, diagnostics, circuit breakers and crash logs. */
object SecretRedactor {
    private const val REDACTED = "[REDACTED]"

    private val BEARER_REGEX = Regex(
        """(?i)\b(Bearer|Basic|Token)\s+([A-Za-z0-9._~+/=-]{4,})"""
    )

    private val JSON_SECRET_FIELD_REGEX = Regex(
        """(?i)("([^"]*(?:api[_-]?key|secret|token|authorization|password|passphrase|signature|credential|secondary[_-]?key|ossaccesskeyid)[^"]*)"\s*:\s*")([^"\\]+(?:\\.[^"\\]*)*)(")"""
    )

    private val URL_USERINFO_REGEX = Regex(
        """(?i)(https?://)([^/\s@:]+:[^/\s@]+@)"""
    )

    private val URL_QUERY_SECRET_REGEX = Regex(
        """(?i)([?&](?:[^=&\s]*(?:signature|token|key|auth|secret|credential|password|passphrase)[^=&\s]*|sig|X-Amz-Credential|X-Amz-Signature|X-Amz-Security-Token|OSSAccessKeyId|X-Cos-Signature)=)([^&#\s]+)"""
    )

    private val STANDALONE_TOKEN_REGEX = Regex(
        """(?<![A-Za-z0-9_-])(?:(?:sk|ak|rk|pk|ghp|gho|xoxb|xoxp)[-_][A-Za-z0-9._-]{6,}|AIza[0-9A-Za-z_-]{20,}|eyJ[A-Za-z0-9_-]{8,}(?:\.[A-Za-z0-9_-]+)*)"""
    )

    fun redact(raw: String): String {
        if (raw.isEmpty()) return raw
        var result = raw
        result = BEARER_REGEX.replace(result) { match ->
            "${match.groupValues[1]} $REDACTED"
        }
        result = JSON_SECRET_FIELD_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED${match.groupValues[4]}"
        }
        result = URL_USERINFO_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED@"
        }
        result = URL_QUERY_SECRET_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        result = STANDALONE_TOKEN_REGEX.replace(result, REDACTED)
        return redactHeaders(result)
    }


    private val OKHTTP_HEADER_VALUE_REGEX = Regex(
        """(?i)\b(in\s+(?:Authorization|Proxy-Authorization|X-Api-Key|Api-Key|X-Auth-Token|[^\s]*key[^\s]*|[^\s]*token[^\s]*|[^\s]*auth[^\s]*)\s+value\s*:\s*)(.+)""",
        RegexOption.DOT_MATCHES_ALL
    )

    private val AUTH_HEADER_REGEX = Regex(
        """(?i)\b(Authorization|Proxy-Authorization|X-Api-Key|Api-Key|X-Auth-Token)\s*[:=]\s*(?:(Bearer|Key|Basic|Token)\s+)?([^\r\n,;]+)"""
    )

    private val COOKIE_HEADER_REGEX = Regex(
        """(?i)\b(Set-Cookie|Cookie)\s*:\s*([^\r\n]+)"""
    )

    private val KEY_SCHEME_REGEX = Regex(
        """(?i)\b(Key)\s+((?=[A-Za-z0-9._~+/=:-]*[0-9_:/+=.-])[A-Za-z0-9._~+/=:-]{6,})"""
    )

    private val KV_SECRET_REGEX = Regex(
        """(?i)\b((?:x-api-key|x-goog-api-key|x-amz-signature|x-amz-credential|ossaccesskeyid|api[_-]?key|secondary[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|secret[_-]?key|api[_-]?secret|client[_-]?secret|password|passphrase|signature|secret|token)\s*[:=]\s*)([^\s&;,'"]+)"""
    )

    private fun redactHeaders(raw: String): String {
        if (raw.isEmpty()) return raw
        var result = raw
        result = OKHTTP_HEADER_VALUE_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        result = AUTH_HEADER_REGEX.replace(result) { match ->
            val headerName = match.groupValues[1]
            val scheme = match.groupValues[2]
            if (scheme.isNotEmpty()) {
                "$headerName: $scheme $REDACTED"
            } else {
                "$headerName: $REDACTED"
            }
        }
        result = COOKIE_HEADER_REGEX.replace(result) { match ->
            "${match.groupValues[1]}: $REDACTED"
        }
        result = KEY_SCHEME_REGEX.replace(result) { match ->
            "${match.groupValues[1]} $REDACTED"
        }
        result = KV_SECRET_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        return result
    }

}
