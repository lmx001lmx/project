package com.huangguo.drama.data.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

object JsonPathExtractor {

    private val json = Json { ignoreUnknownKeys = true }

    fun parseOrNull(raw: String): JsonElement? =
        runCatching { json.parseToJsonElement(raw) }.getOrNull()

    /**
     * Resolves dot & array bracket paths such as:
     * - "id"
     * - "data.task_id"
     * - "data.task_result.videos[0].url"
     * - "output[0]"
     */
    fun extractString(root: JsonElement?, path: String): String {
        if (root == null || path.isBlank()) return ""
        var current: JsonElement? = root
        val segments = path.trim().split(".")
        for (segment in segments) {
            if (current == null) return ""
            val bracketIdx = segment.indexOf('[')
            if (bracketIdx >= 0 && segment.endsWith(']')) {
                val field = segment.substring(0, bracketIdx)
                val indexStr = segment.substring(bracketIdx + 1, segment.length - 1)
                val index = indexStr.toIntOrNull() ?: return ""
                if (field.isNotEmpty()) {
                    current = (current as? JsonObject)?.get(field) ?: return ""
                }
                val arr = current as? JsonArray ?: return ""
                current = arr.getOrNull(index)
            } else {
                current = (current as? JsonObject)?.get(segment)
            }
        }
        return when (val el = current) {
            is JsonPrimitive -> el.contentOrNull.orEmpty()
            else -> el?.toString().orEmpty()
        }
    }

    /**
     * Safely interpolates {{key}} placeholders into JSON templates.
     * Escapes quotes, backslashes, and newlines inside values.
     */
    fun renderTemplate(template: String, variables: Map<String, String>): String {
        var result = template
        for ((key, value) in variables) {
            result = result.replace("{{$key}}", escapeJsonStringContent(value))
        }
        return result
    }

    fun escapeJsonStringContent(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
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
