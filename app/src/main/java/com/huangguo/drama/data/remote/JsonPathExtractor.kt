package com.huangguo.drama.data.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

object JsonPathExtractor {

    private val json = Json { ignoreUnknownKeys = true }
    private val placeholderRegex = Regex("\\{\\{([a-zA-Z0-9_]+)\\}\\}")
    private val quotedOrPlainPlaceholderRegex = Regex("\"\\{\\{([a-zA-Z0-9_]+)\\}\\}\"|\\{\\{([a-zA-Z0-9_]+)\\}\\}")

    fun parseOrNull(raw: String): JsonElement? =
        if (raw.isBlank()) null else runCatching { json.parseToJsonElement(raw) }.getOrNull()

    /**
     * Resolves dot & array bracket paths such as:
     * - "id"
     * - "data.task_id"
     * - "data.task_result.videos[0].url"
     * - "output[0]"
     * - "$.data.url"
     */
    fun extractString(root: JsonElement?, path: String): String {
        if (root == null || path.isBlank()) return ""
        var normalized = path.trim()
        if (normalized == "$") return ""
        if (normalized.startsWith("$.")) {
            normalized = normalized.removePrefix("$.")
        } else if (normalized.startsWith("$[")) {
            normalized = normalized.removePrefix("$")
        }
        if (normalized.isBlank()) return ""

        var current: JsonElement? = root
        val segments = normalized.split(".")
        for (rawSegment in segments) {
            val segment = rawSegment.trim()
            if (segment.isEmpty()) return ""
            if (current == null) return ""
            val bracketIdx = segment.indexOf('[')
            if (bracketIdx >= 0) {
                if (!segment.endsWith(']')) return ""
                val field = segment.substring(0, bracketIdx).trim()
                if (field.isNotEmpty()) {
                    current = (current as? JsonObject)?.get(field) ?: return ""
                }
                var pos = bracketIdx
                while (pos < segment.length) {
                    if (segment[pos] != '[') return ""
                    val closeIdx = segment.indexOf(']', pos + 1)
                    if (closeIdx < 0) return ""
                    val indexStr = segment.substring(pos + 1, closeIdx).trim()
                    val index = indexStr.toIntOrNull() ?: return ""
                    if (index < 0) return ""
                    val arr = current as? JsonArray ?: return ""
                    current = arr.getOrNull(index) ?: return ""
                    pos = closeIdx + 1
                }
            } else {
                if (segment.contains(']')) return ""
                current = (current as? JsonObject)?.get(segment)
            }
        }
        return when (val el = current) {
            is JsonPrimitive -> el.contentOrNull.orEmpty()
            else -> el?.toString().orEmpty()
        }
    }

    /**
     * Safely interpolates {{key}} placeholders into JSON templates in a single pass.
     * Escapes quotes, backslashes, newlines, and control characters inside values.
     */
    fun renderTemplate(
        template: String,
        variables: Map<String, String>,
        rawJsonKeys: Set<String> = emptySet()
    ): String {
        if (rawJsonKeys.isEmpty()) {
            return placeholderRegex.replace(template) { match ->
                val key = match.groupValues[1]
                val value = variables[key]
                if (value != null) escapeJsonStringContent(value) else match.value
            }
        }
        return quotedOrPlainPlaceholderRegex.replace(template) { match ->
            val quotedKey = match.groupValues[1]
            if (quotedKey.isNotEmpty()) {
                val value = variables[quotedKey]
                when {
                    value == null -> match.value
                    quotedKey in rawJsonKeys -> value
                    else -> "\"${escapeJsonStringContent(value)}\""
                }
            } else {
                val plainKey = match.groupValues[2]
                val value = variables[plainKey]
                when {
                    value == null -> match.value
                    plainKey in rawJsonKeys -> value
                    else -> escapeJsonStringContent(value)
                }
            }
        }
    }

    fun escapeJsonStringContent(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    fun firstNonBlank(root: JsonElement?, vararg paths: String): String {
        for (p in paths) {
            val found = extractString(root, p)
            if (found.isNotBlank()) return found
        }
        return ""
    }
}
