package com.huangguo.drama.data.remote

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

data class ExtractedJsonPayload(
    val json: String,
    val wasTruncatedRepaired: Boolean
)

/** Shared reasoning removal, JSON extraction and bounded repair for model responses. */
@OptIn(ExperimentalSerializationApi::class)
internal object LlmJsonPayloads {
    private val THINK_BLOCK_REGEX = Regex("""<think\b[^>]*>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val FENCE_REGEX = Regex("""```(?:[a-zA-Z0-9_-]+)?\s*([\s\S]*?)```""")
    private val UNCLOSED_FENCE_REGEX = Regex("""```(?:[a-zA-Z0-9_-]+)?\s*([\s\S]+)$""")
    private val containerJson = Json { allowTrailingComma = true }
    private val lenientJson = Json { isLenient = true; allowTrailingComma = true }
    fun stripReasoningThinkBlocks(raw: String): String {
        if (raw.isEmpty()) return ""
        var cleaned = THINK_BLOCK_REGEX.replace(raw, "")
        val openThink = cleaned.indexOf("<think", ignoreCase = true)
        if (openThink >= 0) {
            val orphanThinkClose = cleaned.lastIndexOf("</think>", ignoreCase = true)
            cleaned = if (orphanThinkClose > openThink) {
                cleaned.substring(0, openThink) + cleaned.substring(orphanThinkClose + "</think>".length)
            } else {
                // Unclosed <think> block (truncated mid-thought): drop the trailing reasoning fragment.
                cleaned.substring(0, openThink)
            }
        }
        return cleaned.trim()
    }

    fun extractJsonPayloadWithStatus(raw: String, completeShotsOnly: Boolean = false): ExtractedJsonPayload {
        val trimmed = stripReasoningThinkBlocks(raw)
        if (trimmed.isEmpty()) return ExtractedJsonPayload("", false)
        val fencedBlocks = FENCE_REGEX.findAll(trimmed)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val jsonFences = fencedBlocks.filter { it.startsWith("{") || it.startsWith("[") }
        if (jsonFences.isNotEmpty()) {
            selectBestJson(jsonFences, completeShotsOnly)?.let { return it }
            return ExtractedJsonPayload(jsonFences.first(), false)
        }
        if (fencedBlocks.isNotEmpty()) return ExtractedJsonPayload(fencedBlocks.first(), false)

        val candidateSource = UNCLOSED_FENCE_REGEX.find(trimmed)
            ?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: trimmed

        val firstBracket = candidateSource.indexOf('[')
        val firstBrace = candidateSource.indexOf('{')
        val rootSources = candidateSource.indices
            .filter { candidateSource[it].let { c -> c == '{' || c == '[' } && isRootLikeStart(candidateSource, it) }
            .map { candidateSource.substring(it) }

        // Prefer plausible root containers (never nested value objects inside a truncated root)
        // so brackets or schema examples in planning preambles cannot hijack extraction.
        selectBestJson(rootSources, completeShotsOnly)?.let { return it }
        val lastBracket = candidateSource.lastIndexOf(']')
        val lastBrace = candidateSource.lastIndexOf('}')
        val hasBracketRange = firstBracket >= 0 && lastBracket > firstBracket
        val hasBraceRange = firstBrace >= 0 && lastBrace > firstBrace
        val fallback = if (hasBracketRange && (!hasBraceRange || firstBracket < firstBrace)) {
            candidateSource.substring(firstBracket, lastBracket + 1)
        } else if (hasBraceRange) {
            candidateSource.substring(firstBrace, lastBrace + 1)
        } else {
            candidateSource
        }
        return ExtractedJsonPayload(fallback, false)
    }

    fun extractJsonPayload(raw: String): String = extractJsonPayloadWithStatus(raw).json

    private fun extractBalancedJsonFrom(source: String, startIdx: Int): String? {
        if (startIdx !in source.indices) return null
        val openChar = source[startIdx]
        if (openChar != '{' && openChar != '[') return null
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (i in startIdx until source.length) {
            val ch = source[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> stack.addLast(ch)
                '}' -> {
                    if (stack.isEmpty() || stack.last() != '{') return null
                    stack.removeLast()
                    if (stack.isEmpty()) return source.substring(startIdx, i + 1)
                }
                ']' -> {
                    if (stack.isEmpty() || stack.last() != '[') return null
                    stack.removeLast()
                    if (stack.isEmpty()) return source.substring(startIdx, i + 1)
                }
            }
        }
        return null
    }

    private fun isRootLikeStart(source: String, index: Int): Boolean {
        var i = index - 1
        while (i >= 0 && source[i].isWhitespace()) i--
        if (i < 0) return true
        val prev = source[i]
        if (prev == ',' || prev == '[') return false
        if (prev != ':') return true
        var j = i - 1
        while (j >= 0 && source[j].isWhitespace()) j--
        return j < 0 || source[j] != '"'
    }

    private fun selectBestJson(sources: List<String>, completeShotsOnly: Boolean): ExtractedJsonPayload? {
        val balanced = sources.mapNotNull { src ->
            extractBalancedJsonFrom(src, 0)?.takeIf(::isValidContainer)
        }
        balanced.maxByOrNull(::containerPriority)?.takeIf { containerPriority(it) >= 3_000_000 }?.let {
            return ExtractedJsonPayload(it, false)
        }
        val repaired = sources.mapNotNull { src ->
            repairTruncatedJson(src, completeShotsOnly)?.takeIf(::isValidContainer)
        }
        repaired.maxByOrNull(::containerPriority)?.takeIf { containerPriority(it) >= 3_000_000 }?.let {
            return ExtractedJsonPayload(it, true)
        }
        if (balanced.isNotEmpty()) return ExtractedJsonPayload(balanced.maxBy(::containerPriority), false)
        return repaired.maxByOrNull(::containerPriority)?.let { ExtractedJsonPayload(it, true) }
    }

    private fun containerPriority(text: String): Int {
        val element = runCatching { containerJson.parseToJsonElement(text) }.getOrNull() ?: return -1
        val tier = when {
            element is JsonObject && ("episodes" in element || "shots" in element) -> 3
            element is JsonObject -> 2
            else -> 1
        }
        return tier * 1_000_000 + text.length.coerceAtMost(999_999)
    }

    private fun isValidContainer(candidate: String): Boolean {
        if (candidate.isBlank()) return false
        val element = runCatching { containerJson.parseToJsonElement(candidate) }.getOrNull() ?: return false
        return when (element) {
            is JsonObject -> true
            is kotlinx.serialization.json.JsonArray -> element.isNotEmpty() && element.all { it is JsonObject }
            else -> false
        }
    }

    private fun repairTruncatedJson(truncated: String, completeShotsOnly: Boolean): String? {
        val clean = truncated.trim()
        if (clean.isEmpty() || (clean[0] != '{' && clean[0] != '[')) return null

        // Collect completed container boundaries ('}' / ']') outside strings so we salvage only
        // complete objects/arrays and never fabricate half-truncated string values or empty stubs.
        val cutPoints = collectRepairCutPoints(clean, completeShotsOnly)

        val maxBacktrackSteps = 64
        var steps = 0
        for (idx in cutPoints.size - 1 downTo 0) {
            if (steps++ >= maxBacktrackSteps) break
            val cutPos = cutPoints[idx]
            if (cutPos <= 1 || cutPos > clean.length) continue
            val prefix = clean.substring(0, cutPos)
            val candidate = closeOpenJsonPrefix(prefix) ?: continue
            if (isValidContainer(candidate)) {
                return candidate
            }
        }
        return null
    }

    private fun collectRepairCutPoints(clean: String, completeShotsOnly: Boolean): List<Int> {
        val cutPoints = mutableListOf<Int>()
        val containers = ArrayDeque<String>()
        var lastKey = ""
        var expectingKey = false
        var i = 0
        while (i < clean.length) {
            when (val ch = clean[i]) {
                '"' -> {
                    val endQuote = findClosingQuote(clean, i + 1)
                    if (endQuote < 0) break
                    if (expectingKey) lastKey = clean.substring(i + 1, endQuote)
                    expectingKey = false
                    i = endQuote
                }
                ':' -> expectingKey = false
                ',' -> expectingKey = containers.lastOrNull().let { it == "{" || it == "{shot" }
                '{' -> {
                    containers.addLast(if (containers.lastOrNull() == "[shots") "{shot" else "{")
                    expectingKey = true
                }
                '[' -> {
                    val isShotArray = lastKey.equals("shots", ignoreCase = true) || containers.isEmpty()
                    containers.addLast(if (isShotArray) "[shots" else "[")
                    lastKey = ""
                    expectingKey = false
                }
                '}', ']' -> {
                    val closed = containers.removeLastOrNull()
                    val isShot = ch == '}' && closed == "{shot"
                    if (!completeShotsOnly || isShot) cutPoints.add(i + 1)
                    expectingKey = false
                }
            }
            i++
        }
        return cutPoints
    }

    private fun findClosingQuote(text: String, startIndex: Int): Int {
        var escaped = false
        for (idx in startIndex until text.length) {
            val ch = text[idx]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                return idx
            }
        }
        return -1
    }

    private fun closeOpenJsonPrefix(prefix: String): String? {
        val sb = StringBuilder(prefix.trimEnd())
        if (sb.isEmpty()) return null

        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (i in 0 until sb.length) {
            val ch = sb[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> stack.addLast(ch)
                '}' -> {
                    if (stack.isEmpty() || stack.last() != '{') return null
                    stack.removeLast()
                }
                ']' -> {
                    if (stack.isEmpty() || stack.last() != '[') return null
                    stack.removeLast()
                }
            }
        }

        if (inString) {
            if (escaped && sb.isNotEmpty() && sb[sb.length - 1] == '\\') {
                sb.deleteCharAt(sb.length - 1)
            }
            sb.append('"')
        } else {
            while (sb.isNotEmpty() && (sb[sb.length - 1].isWhitespace() || sb[sb.length - 1] == ',')) {
                sb.deleteCharAt(sb.length - 1)
            }
        }

        for (i in stack.size - 1 downTo 0) {
            sb.append(if (stack[i] == '{') '}' else ']')
        }
        return sb.toString()
    }

    fun extractJsonObjectPayload(raw: String): String {
        val cleaned = stripReasoningThinkBlocks(raw)
        if (cleaned.isEmpty()) return ""

        val fencedBlocks = FENCE_REGEX.findAll(cleaned)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val preferredFenced = fencedBlocks.firstOrNull { it.startsWith("{") }
        if (preferredFenced != null) {
            if (isValidJsonObject(preferredFenced)) return preferredFenced
            repairTruncatedJsonObject(preferredFenced)?.let { return it }
            return preferredFenced
        }
        if (fencedBlocks.isNotEmpty()) return fencedBlocks.first()

        val candidate = UNCLOSED_FENCE_REGEX.find(cleaned)
            ?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: cleaned

        val firstBrace = candidate.indexOf('{')
        if (firstBrace < 0) return candidate

        extractBalancedJsonFrom(candidate, firstBrace)
            ?.takeIf { isValidJsonObject(it) }
            ?.let { return it }

        repairTruncatedJsonObject(candidate.substring(firstBrace))
            ?.let { return it }

        val lastBrace = candidate.lastIndexOf('}')
        return if (lastBrace > firstBrace) {
            candidate.substring(firstBrace, lastBrace + 1)
        } else {
            candidate.substring(firstBrace)
        }
    }

    private fun isValidJsonObject(candidate: String): Boolean {
        if (candidate.isBlank()) return false
        return runCatching { lenientJson.parseToJsonElement(candidate) is JsonObject }
            .getOrDefault(false)
    }

    private fun repairTruncatedJsonObject(truncated: String): String? {
        val clean = truncated.trim()
        if (!clean.startsWith("{")) return null

        var inString = false
        var escaped = false
        var lastCommaOutsideString = -1
        val stack = ArrayDeque<Char>()

        for (i in clean.indices) {
            val ch = clean[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> stack.addLast(ch)
                '}' -> if (stack.isNotEmpty() && stack.last() == '{') stack.removeLast()
                ']' -> if (stack.isNotEmpty() && stack.last() == '[') stack.removeLast()
                ',' -> if (stack.size == 1) lastCommaOutsideString = i
            }
        }

        if (!inString && stack.size == 1 && stack.last() == '{' && !clean.endsWith(':')) {
            val closed = clean.removeSuffix(",") + "}"
            if (isValidJsonObject(closed)) return closed
        }
        if (lastCommaOutsideString <= 0) return null
        val completeFields = clean.substring(0, lastCommaOutsideString) + "}"
        return completeFields.takeIf { isValidJsonObject(it) }
    }

}
