package com.huangguo.drama.domain.model

import java.util.Locale

/** Combine successive script fragments without replacing user-defined character details. */
fun CharacterAsset.withScriptDetails(incoming: CharacterAsset, baseline: CharacterAsset? = null): CharacterAsset {
    val priorAliases = baseline?.aliases.orEmpty().mapTo(mutableSetOf()) { CharacterNameMatcher.normalizeDedupKey(it) }
    val proposed = (incoming.aliases + incoming.name).filterNot {
        CharacterNameMatcher.normalizeDedupKey(it) in priorAliases || it == baseline?.name
    }
    val additions = CharacterNameMatcher.normalizeAliases(name, proposed)
    val keys = aliases.mapTo(mutableSetOf()) { CharacterNameMatcher.normalizeDedupKey(it) }
    val extra = additions.filter { keys.add(CharacterNameMatcher.normalizeDedupKey(it)) }
    return copy(
        aliases = aliases + extra.take((CharacterNameMatcher.MAX_ALIASES - aliases.size).coerceAtLeast(0)),
        appearancePrompt = if (baseline != null && appearancePrompt != baseline.appearancePrompt) appearancePrompt
            else appearancePrompt.ifBlank { incoming.appearancePrompt.trim() },
        wardrobePrompt = if (baseline != null && wardrobePrompt != baseline.wardrobePrompt) wardrobePrompt
            else wardrobePrompt.ifBlank { incoming.wardrobePrompt.trim() },
        roleTag = if (baseline != null && roleTag != baseline.roleTag) roleTag
            else roleTag.takeUnless { it.isBlank() || it == "待确认" } ?: incoming.roleTag.trim().ifBlank { roleTag }
    )
}

enum class DuplicateMatchReason(val label: String) {
    EXACT_OR_ALIAS("同名或别名重合"),
    NAME_CONTAINMENT("疑似简称或全称")
}

data class CharacterDuplicateCandidate(
    val sourceId: String,
    val sourceName: String,
    val targetId: String,
    val targetName: String,
    val reason: DuplicateMatchReason,
    val detail: String
)

/**
 * Shared boundary-safe, alias-aware character matching, alias normalization,
 * and inverted-index duplicate detection across script, comic, fidelity, and UI layers.
 */
object CharacterNameMatcher {
    const val MAX_ALIASES = 12

    private val PARENTHETICAL_SUFFIX_REGEX = Regex("""[（(][^）)]{1,12}[）)]$""")
    private val SEPARATOR_REGEX = Regex("""[\s·•・\-—_]+""")
    private val QUOTED_SPOKEN_BODY_REGEX = Regex("""[“「『"]([^”」』"\r\n]+)[”」』"]""")
    private val UNQUOTED_SPEECH_CUE_REGEX = Regex(
        """(?:低声|轻声|沉声|冷声|怒声|大声|小声|高声|缓缓|轻轻|冷冷|淡淡|笑着|哭着|开口|说道|问道|答道|回道|喊道|喝道|叹道|笑道|喃喃|自语|质问|反问|追问|回答|回应|低语|怒吼|咆哮|冷笑|苦笑|微笑|抬头|低头|转身)"""
    )
    private val INVALID_ALIAS_VALUES = setOf(
        "未提及", "无", "暂无", "未知", "主角", "配角", "龙套", "路人", "旁白", "画外音",
        "他", "她", "它", "我", "你", "他们", "她们", "我们", "你们", "自己", "对方", "众人"
    )
    private val MIDDLE_DOTS = setOf('·', '•', '・')
    private val GENERIC_TITLE_TOKENS = setOf(
        "先生", "小姐", "大人", "少爷", "公子", "姑娘", "老人", "老者", "少年", "少女",
        "男子", "女子", "男人", "女人", "师父", "师傅", "老板", "医生", "老师", "警官",
        "管家", "侍卫", "护卫", "丫鬟", "随从", "长老", "掌门", "城主", "皇帝", "皇后"
    )

    fun normalizeDedupKey(raw: String): String {
        val stripped = raw
            .replace(PARENTHETICAL_SUFFIX_REGEX, "")
            .replace(SEPARATOR_REGEX, "")
            .trim()
            .lowercase(Locale.ROOT)
        return stripped.ifBlank { raw.trim().lowercase(Locale.ROOT) }
    }

    fun normalizeAliases(
        canonicalName: String,
        rawAliases: Collection<String>,
        maxAliases: Int = MAX_ALIASES
    ): List<String> {
        val canonicalKey = normalizeDedupKey(canonicalName)
        val seenKeys = mutableSetOf<String>()
        if (canonicalKey.isNotEmpty()) seenKeys.add(canonicalKey)
        val result = mutableListOf<String>()
        for (raw in rawAliases) {
            val cleaned = raw
                .trim()
                .trim('"', '\'', '“', '”', '「', '」', '『', '』', '，', ',', '、', '；', ';', '。')
                .trim()
            if (cleaned.length < 2 || cleaned.length > 20) continue
            if (cleaned in INVALID_ALIAS_VALUES) continue
            val key = normalizeDedupKey(cleaned)
            if (key.isEmpty() || !seenKeys.add(key)) continue
            result.add(cleaned)
            if (result.size >= maxAliases) break
        }
        return result
    }

    fun parseAliasesInput(rawInput: String, canonicalName: String = ""): List<String> {
        if (rawInput.isBlank()) return emptyList()
        val split = rawInput.split('、', '，', ',', '；', ';', '/', '|', '\n')
        return normalizeAliases(canonicalName, split)
    }

    fun allNames(character: CharacterAsset): List<String> {
        val result = LinkedHashSet<String>()
        character.name.trim().takeIf { it.isNotEmpty() }?.let { result.add(it) }
        character.aliases.forEach { alias ->
            alias.trim().takeIf { it.isNotEmpty() }?.let { result.add(it) }
        }
        return result.toList()
    }

    /**
     * Build a lookup map from normalized canonical name and unique alias keys to character ID.
     * Canonical names always take precedence over aliases; ambiguous aliases shared by multiple
     * characters are omitted so they never bind the wrong character silently.
     */
    fun buildUniqueNameIndex(characters: List<CharacterAsset>): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val uniqueChars = characters.distinctBy { it.id }
        // Canonical names first.
        val canonicalBuckets = LinkedHashMap<String, MutableSet<String>>()
        uniqueChars.forEach { ch ->
            val key = normalizeDedupKey(ch.name)
            if (key.isNotEmpty()) {
                canonicalBuckets.getOrPut(key) { LinkedHashSet() }.add(ch.id)
            }
        }
        canonicalBuckets.forEach { (key, ids) ->
            if (ids.size == 1) result[key] = ids.first()
        }
        // Aliases only fill unoccupied keys and only when they uniquely identify one character.
        val aliasBuckets = LinkedHashMap<String, MutableSet<String>>()
        uniqueChars.forEach { ch ->
            ch.aliases.forEach { alias ->
                val key = normalizeDedupKey(alias)
                if (key.isNotEmpty() && key !in canonicalBuckets) {
                    aliasBuckets.getOrPut(key) { LinkedHashSet() }.add(ch.id)
                }
            }
        }
        aliasBuckets.forEach { (key, ids) ->
            if (ids.size == 1) result[key] = ids.first()
        }
        return result
    }

    fun resolveUniqueCharacterId(rawName: String, characters: List<CharacterAsset>): String? {
        val key = normalizeDedupKey(rawName)
        if (key.isEmpty()) return null
        return buildUniqueNameIndex(characters)[key]
    }

    fun resolveByCanonicalOrUniqueAlias(
        rawName: String,
        characters: List<CharacterAsset>
    ): CharacterAsset? {
        val targetId = resolveUniqueCharacterId(rawName, characters) ?: return null
        return characters.firstOrNull { it.id == targetId }
    }

    private val mentionClause = Regex("(?:回忆起?|想起|思念|提到|谈起|听说|想念|记起|梦见|得知)[^，。？！；\\n]*")

    /** Only visual evidence and speaker cues can add cast members to a shot. */
    fun visibleContext(visualPrompt: String, dialogue: String): String {
        val visual = mentionClause.replace(QUOTED_SPOKEN_BODY_REGEX.replace(visualPrompt, " "), " ")
        val speakers = dialogue.lineSequence().map { line ->
            val quote = line.indexOfAny(charArrayOf('“', '「', '『', '‘', '"'))
            if (quote >= 0) line.take(quote) else stripQuotedSpokenBodies(line)
        }.filter { it.isNotBlank() }.joinToString("\n")
        return "$visual\n$speakers"
    }

    fun stripQuotedSpokenBodies(dialogue: String): String {
        val trimmed = dialogue.trim()
        if (trimmed.isEmpty()) return ""
        if (QUOTED_SPOKEN_BODY_REGEX.containsMatchIn(trimmed)) {
            return QUOTED_SPOKEN_BODY_REGEX.replace(trimmed, " ").trim()
        }
        val colonIdx = trimmed.indexOfFirst { it == '：' || it == ':' }
        if (colonIdx in 1..16) {
            return trimmed.substring(0, colonIdx).trim()
        }
        val cueMatch = UNQUOTED_SPEECH_CUE_REGEX.find(trimmed)
        if (cueMatch != null && trimmed.length <= 28 && !trimmed.any { it == '。' || it == '？' || it == '！' || it == '?' || it == '!' }) {
            return trimmed.substring(0, cueMatch.range.first).trim()
        }
        return ""
    }

    fun isLatinOrWordChar(ch: Char): Boolean =
        ch == '_' || (ch in '0'..'9') || (ch in 'A'..'Z') || (ch in 'a'..'z') ||
            (ch.code in 0x00C0..0x024F)

    private fun isGeneralWordChar(ch: Char): Boolean =
        ch == '_' || ch.isLetterOrDigit()

    private fun isMiddleDotBoundaryBlocked(text: String, start: Int, endExclusive: Int, name: String): Boolean {
        if (name.any { it in MIDDLE_DOTS }) return false
        if (start >= 2 && text[start - 1] in MIDDLE_DOTS && text[start - 2].isLetterOrDigit()) {
            return true
        }
        if (endExclusive + 1 < text.length && text[endExclusive] in MIDDLE_DOTS && text[endExclusive + 1].isLetterOrDigit()) {
            return true
        }
        return false
    }

    private fun isOccurrenceBoundarySafe(text: String, start: Int, endExclusive: Int, name: String): Boolean {
        if (start < 0 || endExclusive > text.length || start >= endExclusive) return false
        val first = name.first()
        val last = name.last()
        val isSingleChar = name.length == 1

        if (isSingleChar || isLatinOrWordChar(first)) {
            if (start > 0) {
                val prev = text[start - 1]
                val blocked = if (isSingleChar) isGeneralWordChar(prev) else isLatinOrWordChar(prev)
                if (blocked) return false
            }
        }
        if (isSingleChar || isLatinOrWordChar(last)) {
            if (endExclusive < text.length) {
                val next = text[endExclusive]
                val blocked = if (isSingleChar) isGeneralWordChar(next) else isLatinOrWordChar(next)
                if (blocked) return false
            }
        }
        if (isMiddleDotBoundaryBlocked(text, start, endExclusive, name)) {
            return false
        }
        return true
    }

    fun containsBoundarySafe(text: String, name: String, ignoreCase: Boolean = true): Boolean {
        val cleanName = name.trim()
        if (text.isEmpty() || cleanName.isEmpty()) return false
        var fromIndex = 0
        while (fromIndex <= text.length - cleanName.length) {
            val found = text.indexOf(cleanName, startIndex = fromIndex, ignoreCase = ignoreCase)
            if (found < 0) return false
            if (isOccurrenceBoundarySafe(text, found, found + cleanName.length, cleanName)) {
                return true
            }
            fromIndex = found + 1
        }
        return false
    }

    /**
     * Find the last boundary-safe match offset of any name/alias of [characters] inside [text],
     * preferring longer matches at the same span so a shorter name never overrides a fuller name.
     */
    fun findLastMatchedCharacter(
        text: String,
        characters: List<CharacterAsset>,
        ignoreCase: Boolean = true
    ): CharacterAsset? {
        if (text.isEmpty() || characters.isEmpty()) return null
        val spans = collectBoundarySafeSpans(text, characters, minLength = 1, ignoreCase = ignoreCase)
        return spans.maxWithOrNull(compareBy<MatchSpan> { it.start }.thenBy { it.end - it.start })?.character
    }

    private data class MatchSpan(
        val character: CharacterAsset,
        val start: Int,
        val end: Int,
        val isCanonical: Boolean
    )

    private fun collectBoundarySafeSpans(
        text: String,
        characters: List<CharacterAsset>,
        minLength: Int,
        ignoreCase: Boolean
    ): List<MatchSpan> {
        if (text.isEmpty() || characters.isEmpty()) return emptyList()
        val rawSpans = mutableListOf<MatchSpan>()
        val uniqueChars = characters.distinctBy { it.id }

        // Only allow ambiguous aliases to match if uniquely owned.
        val aliasOwnerCount = HashMap<String, Int>()
        uniqueChars.forEach { ch ->
            ch.aliases.forEach { alias ->
                val key = normalizeDedupKey(alias)
                if (key.isNotEmpty()) aliasOwnerCount[key] = (aliasOwnerCount[key] ?: 0) + 1
            }
        }

        for (ch in uniqueChars) {
            val canonical = ch.name.trim()
            if (canonical.length >= minLength) {
                addOccurrences(text, ch, canonical, isCanonical = true, ignoreCase = ignoreCase, out = rawSpans)
            }
            for (alias in ch.aliases) {
                val cleanAlias = alias.trim()
                val key = normalizeDedupKey(cleanAlias)
                if (cleanAlias.length < minLength || key.isEmpty()) continue
                if (key == normalizeDedupKey(canonical)) continue
                if ((aliasOwnerCount[key] ?: 0) != 1) continue
                addOccurrences(text, ch, cleanAlias, isCanonical = false, ignoreCase = ignoreCase, out = rawSpans)
            }
        }
        if (rawSpans.isEmpty()) return emptyList()

        // Longest match first so e.g. "沈砚舟" consumes the span before "沈砚" can claim it.
        val sorted = rawSpans.sortedWith(
            compareByDescending<MatchSpan> { it.end - it.start }
                .thenByDescending { it.isCanonical }
                .thenBy { it.start }
        )
        val occupied = BooleanArray(text.length)
        val accepted = mutableListOf<MatchSpan>()
        for (span in sorted) {
            var overlaps = false
            for (i in span.start until span.end) {
                if (occupied[i]) {
                    overlaps = true
                    break
                }
            }
            if (!overlaps) {
                for (i in span.start until span.end) occupied[i] = true
                accepted.add(span)
            }
        }
        return accepted.sortedBy { it.start }
    }

    private fun addOccurrences(
        text: String,
        character: CharacterAsset,
        name: String,
        isCanonical: Boolean,
        ignoreCase: Boolean,
        out: MutableList<MatchSpan>
    ) {
        var fromIndex = 0
        while (fromIndex <= text.length - name.length) {
            val found = text.indexOf(name, startIndex = fromIndex, ignoreCase = ignoreCase)
            if (found < 0) break
            val end = found + name.length
            if (isOccurrenceBoundarySafe(text, found, end, name)) {
                out.add(MatchSpan(character, found, end, isCanonical))
            }
            fromIndex = found + 1
        }
    }

    fun matchCharactersInText(
        text: String,
        characters: List<CharacterAsset>,
        minLength: Int = 2,
        ignoreCase: Boolean = true
    ): List<CharacterAsset> {
        val accepted = collectBoundarySafeSpans(text, characters, minLength = minLength, ignoreCase = ignoreCase)
        return accepted.map { it.character }.distinctBy { it.id }
    }

    fun matchCharacterIdsInText(
        text: String,
        characters: List<CharacterAsset>,
        minLength: Int = 2,
        ignoreCase: Boolean = true
    ): List<String> = matchCharactersInText(text, characters, minLength, ignoreCase).map { it.id }

    /**
     * Inverted-index candidate finder for cross-chapter duplicate/alias merging.
     * Avoids global pairwise fuzzy clustering and recommends the higher-priority / richer
     * record as the merge target.
     */
    fun findDuplicateCandidates(characters: List<CharacterAsset>): List<CharacterDuplicateCandidate> {
        val unique = characters.distinctBy { it.id }
        if (unique.size < 2) return emptyList()
        val byId = unique.associateBy { it.id }

        val inverted = LinkedHashMap<String, MutableSet<String>>()
        for (ch in unique) {
            for (name in allNames(ch)) {
                val key = normalizeDedupKey(name)
                if (key.length >= 2) {
                    inverted.getOrPut(key) { LinkedHashSet() }.add(ch.id)
                }
            }
        }

        val seenPairs = mutableSetOf<String>()
        val candidates = mutableListOf<CharacterDuplicateCandidate>()

        fun emit(aId: String, bId: String, reason: DuplicateMatchReason, detail: String) {
            if (aId == bId) return
            val pairKey = if (aId < bId) "$aId|$bId" else "$bId|$aId"
            if (!seenPairs.add(pairKey)) return
            val a = byId[aId] ?: return
            val b = byId[bId] ?: return
            val (source, target) = orderMergeDirection(a, b)
            candidates.add(
                CharacterDuplicateCandidate(
                    sourceId = source.id,
                    sourceName = source.name,
                    targetId = target.id,
                    targetName = target.name,
                    reason = reason,
                    detail = detail
                )
            )
        }

        // 1. Exact normalized canonical/alias inverted-index hits.
        inverted.forEach { (key, ids) ->
            if (ids.size >= 2) {
                val list = ids.toList()
                for (i in list.indices) {
                    for (j in i + 1 until list.size) {
                        emit(list[i], list[j], DuplicateMatchReason.EXACT_OR_ALIAS, "共享名称/别名「$key」")
                    }
                }
            }
        }

        // 2. Targeted short-vs-long canonical name containment (prefix/suffix within 3 chars).
        val keyEntries = unique.mapNotNull { ch ->
            val key = normalizeDedupKey(ch.name)
            if (key.length >= 2 && ch.name.trim() !in GENERIC_TITLE_TOKENS) ch.id to key else null
        }
        for (i in keyEntries.indices) {
            val (aId, aKey) = keyEntries[i]
            for (j in i + 1 until keyEntries.size) {
                val (bId, bKey) = keyEntries[j]
                if (aKey == bKey) continue
                val shorter = if (aKey.length < bKey.length) aKey else bKey
                val longer = if (aKey.length < bKey.length) bKey else aKey
                val diff = longer.length - shorter.length
                if (shorter.length >= 2 && diff in 1..3 &&
                    (longer.startsWith(shorter) || longer.endsWith(shorter)) &&
                    shorter !in GENERIC_TITLE_TOKENS
                ) {
                    emit(aId, bId, DuplicateMatchReason.NAME_CONTAINMENT, "「${byId[aId]?.name}」与「${byId[bId]?.name}」")
                }
            }
        }

        return candidates.sortedBy { it.reason.ordinal }
    }

    private fun orderMergeDirection(a: CharacterAsset, b: CharacterAsset): Pair<CharacterAsset, CharacterAsset> {
        fun score(ch: CharacterAsset): Int {
            var s = ch.roleTier.priority * 100
            if (ch.referenceImageUrl.isNotBlank()) s += 40
            if (ch.roleTag.isNotBlank() && ch.roleTag != "待确认") s += 20
            if (!ch.appearancePrompt.startsWith("原著人物（")) s += 15
            s += ch.appearancePrompt.length.coerceAtMost(60) / 10
            s += ch.name.trim().length.coerceAtMost(6)
            return s
        }
        return if (score(a) >= score(b)) b to a else a to b
    }
}
