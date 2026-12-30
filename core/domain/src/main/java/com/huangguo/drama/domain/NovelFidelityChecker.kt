package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlin.math.roundToInt

enum class DialogueStatus { MATCHED, MISSING, NARRATED, OUT_OF_ORDER, WRONG_SPEAKER }

/** UTF-16 offsets refer to the original, untrimmed chapter, excluding the quote marks. */
data class DialogueCheck(
    val text: String,
    val start: Int,
    val endExclusive: Int,
    val status: DialogueStatus,
    val speakerId: String? = null
)

data class NovelFidelityReport(
    val dialogueCoveragePercent: Int,
    val missingCharacterNames: List<String>,
    val shotCount: Int,
    val suggestions: List<String>,
    val summary: String,
    val missingDialogues: List<String> = emptyList(),
    val missingCharacterIds: List<String> = emptyList(),
    val narrationCoveragePercent: Int = 100,
    val missingNarrationSentences: List<String> = emptyList(),
    val overallFidelityPercent: Int = dialogueCoveragePercent,
    val dialogueChecks: List<DialogueCheck> = emptyList(),
    // Dual-track Korean webtoon adaptation metrics: inner psychology/environment translated to visualPrompt
    val visualTranslationPercent: Int = 100,
    val translatedVisualSentences: List<String> = emptyList(),
    val untranslatedPsychologicalSentences: List<String> = emptyList(),
    val dualTrackFidelityPercent: Int = overallFidelityPercent
)

object NovelFidelityChecker {

    private data class ExtractedSegment(
        val raw: String,
        val core: String
    )

    private val NARRATION_SENTENCE_SPLIT_REGEX = Regex("[。！？!?；;\\r\\n]+")

    private val NON_CORE_CHAR_REGEX = Regex(
        """[\s\p{P}\p{S}，。！？；：、“”‘’「」『』（）()【】\[\]《》—…·~～\-]+"""
    )

    private const val MAX_LCS_TEXT_LEN = 800
    private const val FAITHFUL_MATCH_THRESHOLD = 0.50
    private const val MIN_FUZZY_NARRATION_LEN = 6

    private val PSYCH_OR_ENV_REGEX = Regex(
        """心中|心里|心底|内心|暗想|暗自|思忖|觉得|感到|意识到|心头一沉|眸光|眼神|瞳孔|神色|表情|脸色|指节|颤抖|心跳|呼吸|微风|夜色|月光|雨幕|阴沉|昏暗|空气|氛围|寂静|沉默|压抑|冷意|寒意|紧张|焦虑|不安|害怕|恐惧|愤怒|怒火|恼怒|悲伤|绝望|委屈|心碎|犹豫|动摇|心虚|震惊|惊讶|骇然|暧昧|脸红|潮红|绯红|耳尖|耳根|发烫|滚烫|炽热|低喘|喘息|娇喘|轻咬|咬唇|喉结|锁骨|微汗|汗湿|失神|水光|壁咚|贴近|环抱|俯身"""
    )

    private val EMOTION_TO_VISUAL_CUES: List<Pair<Regex, Regex>> = listOf(
        Regex("""紧张|焦虑|不安|害怕|恐惧|发冷|颤栗""") to
            Regex("""颤抖|冷汗|攥紧|紧握|瞳孔|缩紧|僵住|苍白|咬唇|移开视线|发抖|发白"""),
        Regex("""愤怒|怒火|恼怒|暴怒|杀意""") to
            Regex("""握拳|青筋|咬牙|皱眉|怒视|拍桌|压暗|冷光|攥紧|紧绷"""),
        Regex("""悲伤|绝望|委屈|心碎|失落|痛苦""") to
            Regex("""泪|红眶|低头|垂眸|颤抖|攥紧|蜷缩|破碎|压暗|高光消失|空镜"""),
        Regex("""犹豫|动摇|心虚|迟疑|闪躲""") to
            Regex("""移开视线|停顿|低头|攥|抿唇|躲闪|垂眸|握杯"""),
        Regex("""震惊|惊讶|骇然|愣住""") to
            Regex("""瞳孔|瞪大|僵住|倒吸|后退|定格|特写|震颤"""),
        Regex("""压抑|沉重|寂静|沉默|冷意|寒意|昏暗|阴沉|夜色|雨幕|月光""") to
            Regex("""压暗|阴影|冷青|逆光|沉默|特写|留白|空镜|雨|夜|月|昏暗|暗调|剪影|俯拍"""),
        Regex("""暧昧|脸红|潮红|绯红|耳尖|耳根|发烫|滚烫|炽热|低喘|喘息|轻咬|咬唇|喉结|锁骨|微汗|汗湿|失神|水光|壁咚|贴近|环抱|俯身""") to
            Regex("""绯红|红晕|微红|汗|水光|咬唇|微张|唇瓣|锁骨|耳尖|碎发|壁咚|环抱|俯身|逼近|贴近|柔光|浅景深|逆光|特写|剪影""")
    )

    fun analyze(
        episode: Episode,
        shots: List<StoryboardShot>,
        projectCharacters: List<CharacterAsset>
    ): NovelFidelityReport {
        val sourceText = episode.sourceNovelText.ifBlank { episode.synopsis }
        val shotCount = shots.size

        val extractedQuotes = checkDialogues(sourceText, shots.sortedBy { it.shotIndex }, projectCharacters)
        val extractedNarrations = extractKeyNarrationSentences(sourceText)
        val shotCoreTexts = shots.map { shot ->
            normalizeCoreText("${shot.narration} ${shot.dialogue}")
        }.filter { it.isNotEmpty() }
        val storyboardCorpus = shotCoreTexts.joinToString("")

        val (narrationCoveragePercent, missingNarrationSentences) = evaluateSegmentCoverage(
            segments = extractedNarrations,
            shotCoreTexts = shotCoreTexts,
            storyboardCorpus = storyboardCorpus
        )

        val visualCoreTexts = shots.map { shot -> normalizeCoreText(shot.visualPrompt) }.filter { it.isNotEmpty() }
        val visualCorpus = visualCoreTexts.joinToString("")
        val visualRawCorpus = shots.joinToString("\n") { it.visualPrompt }
        val psychOrEnvSegments = extractedNarrations.filter { PSYCH_OR_ENV_REGEX.containsMatchIn(it.raw) }
        val translatedVisualSentences = mutableListOf<String>()
        val untranslatedPsychologicalSentences = mutableListOf<String>()
        for (segment in psychOrEnvSegments) {
            val visualMatched = isVisuallyTranslated(segment, visualCoreTexts, visualCorpus, visualRawCorpus)
            val narrationMatched = segment.raw !in missingNarrationSentences
            if (visualMatched) {
                translatedVisualSentences.add(segment.raw)
            } else if (!narrationMatched) {
                untranslatedPsychologicalSentences.add(segment.raw)
            }
        }
        val visualTranslationPercent = if (psychOrEnvSegments.isEmpty()) {
            100
        } else {
            ((translatedVisualSentences.size.toDouble() / psychOrEnvSegments.size.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        }

        val (dialogueCoveragePercent, missingDialogues) = if (extractedQuotes.isNotEmpty()) {
            val missing = extractedQuotes.filter { it.status != DialogueStatus.MATCHED }
            val percent = 100 - (100.0 * missing.size / extractedQuotes.size).roundToInt()
            percent.coerceAtMost(if (missing.isEmpty()) 100 else 99) to missing.map { it.text }
        } else if (extractedNarrations.isNotEmpty()) {
            // Quote-less chapters are scored on narration/plot coverage instead of returning a fake 100%
            narrationCoveragePercent to emptyList()
        } else {
            0 to emptyList()
        }

        val overallFidelityPercent = when {
            extractedQuotes.isNotEmpty() && extractedNarrations.isNotEmpty() -> {
                val totalItems = extractedQuotes.size + extractedNarrations.size
                ((dialogueCoveragePercent * extractedQuotes.size + narrationCoveragePercent * extractedNarrations.size)
                    .toDouble() / totalItems.toDouble())
                    .roundToInt()
                    .coerceIn(0, 100)
            }
            extractedQuotes.isNotEmpty() -> dialogueCoveragePercent
            extractedNarrations.isNotEmpty() -> narrationCoveragePercent
            else -> dialogueCoveragePercent
        }

        val boundCharacterIds = shots.flatMap { it.characterIds }.toSet()
        val matchedSourceIds = CharacterNameMatcher.matchCharacterIdsInText(
            text = CharacterNameMatcher.visibleContext(NovelQuotes.withoutDialogue(sourceText, " "), ""),
            characters = projectCharacters,
            minLength = 1,
            ignoreCase = false
        ).toSet()
        val missingCharacters = projectCharacters
            .asSequence()
            .filter { character ->
                character.id in matchedSourceIds && character.id !in boundCharacterIds
            }
            .distinctBy { it.id }
            .toList()
        val missingCharacterNames = missingCharacters
            .map { it.name.trim() }
            .distinct()
        val missingCharacterIds = missingCharacters
            .map { it.id }
            .distinct()

        val suggestions = buildSuggestions(
            sourceText = sourceText,
            extractedQuoteCount = extractedQuotes.size,
            extractedNarrationCount = extractedNarrations.size,
            dialogueCoveragePercent = dialogueCoveragePercent,
            narrationCoveragePercent = narrationCoveragePercent,
            missingCharacterNames = missingCharacterNames,
            shotCount = shotCount
        )

        val differences = extractedQuotes.filter { it.status != DialogueStatus.MATCHED }.map {
            val label = when (it.status) {
                DialogueStatus.NARRATED -> "旁白承接"
                DialogueStatus.OUT_OF_ORDER -> "台词倒序"
                DialogueStatus.WRONG_SPEAKER -> "说话人错配"
                else -> "缺失对白"
            }
            "$label [${it.start},${it.endExclusive})：${it.text}"
        }
        val characterSummary = if (missingCharacterNames.isEmpty()) {
            "原著出场角色均已绑定"
        } else {
            "漏绑角色 ${missingCharacterNames.size} 位（${missingCharacterNames.joinToString("、")}）"
        }
        val coverageSummary = if (extractedQuotes.isNotEmpty()) {
            "原著对白覆盖率 ${dialogueCoveragePercent}%，叙事覆盖率 ${narrationCoveragePercent}%"
        } else {
            "原著叙事覆盖率 ${narrationCoveragePercent}%"
        }
        val summary = "共 ${shotCount} 个分镜，${coverageSummary}，${characterSummary}。"

        val dualTrackFidelityPercent = when {
            extractedQuotes.isEmpty() && extractedNarrations.isEmpty() -> overallFidelityPercent
            else -> {
                val plotSegments = extractedNarrations.filterNot { PSYCH_OR_ENV_REGEX.containsMatchIn(it.raw) }
                val missingSet = missingNarrationSentences.toSet()
                val translatedSet = translatedVisualSentences.toHashSet()
                val coveredPlot = plotSegments.count { it.raw !in missingSet }
                val coveredPsych = psychOrEnvSegments.count {
                    it.raw in translatedSet || it.raw !in missingSet
                }
                val matchedDialogues = extractedQuotes.count { it.status == DialogueStatus.MATCHED }
                val totalUnits = extractedQuotes.size + plotSegments.size + psychOrEnvSegments.size
                if (totalUnits == 0) overallFidelityPercent
                else (((matchedDialogues + coveredPlot + coveredPsych).toDouble() / totalUnits.toDouble()) * 100.0)
                    .roundToInt()
                    .coerceIn(0, 100)
            }
        }

        val visualTrackNotes = buildList {
            if (translatedVisualSentences.isNotEmpty()) {
                add("已将 ${translatedVisualSentences.size} 句心理/环境描写视觉化转译至分镜画面（90/10法则）。")
            }
            if (untranslatedPsychologicalSentences.isNotEmpty()) {
                add("有 ${untranslatedPsychologicalSentences.size} 句心理/环境描写尚未在画面或旁白中体现，建议转为具体动作、微表情或光影指令。")
            }
        }

        return NovelFidelityReport(
            dialogueCoveragePercent = dialogueCoveragePercent,
            missingCharacterNames = missingCharacterNames,
            shotCount = shotCount,
            suggestions = (if (differences.isEmpty()) suggestions else differences + suggestions.filterNot { "可直接进入" in it }) + visualTrackNotes,
            summary = summary,
            missingDialogues = missingDialogues,
            missingCharacterIds = missingCharacterIds,
            narrationCoveragePercent = narrationCoveragePercent,
            missingNarrationSentences = missingNarrationSentences,
            overallFidelityPercent = overallFidelityPercent.coerceAtMost(if (differences.isEmpty()) 100 else 99),
            dialogueChecks = extractedQuotes,
            visualTranslationPercent = visualTranslationPercent,
            translatedVisualSentences = translatedVisualSentences.distinct(),
            untranslatedPsychologicalSentences = untranslatedPsychologicalSentences.distinct(),
            dualTrackFidelityPercent = dualTrackFidelityPercent.coerceAtMost(if (differences.isEmpty()) 100 else 99)
        )
    }

    private data class SpokenRange(val start: Int, val end: Int, val speaker: String?, val ids: List<String>)
    private val dialogueLine = Regex("""[^\r\n]+""")
    private val speakerLabel = Regex("""^([^：:“‘「『"]{1,16})[：:]""")
    private val speechVerb = Regex("""(?:说道|说|问道|问|答道|答|喊道|喊|道)?[：:,，]?$""")
    private val clauseBoundary = Regex("""[。！？!?；;，,\r\n”’」』"]""")
    private val bareName = Regex("""[\p{L}·]{1,4}""")
    private val speechSuffix = Regex("""(?:(?:沉声|低声|轻声|高声|冷笑|苦笑|微笑|笑|怒|哽咽|缓缓|平静|激动|大声|小声|轻轻|冷冷|突然|接着|连忙|低头|抬头)(?:地|着)?)*(?:说道|说|问道|问|答道|答|喊道|喊|道)""")

    private fun containsCharacterName(source: String, name: String): Boolean =
        CharacterNameMatcher.containsBoundarySafe(source, name, ignoreCase = false)

    fun checkDialogues(
        source: String, shots: List<StoryboardShot>, characters: List<CharacterAsset>
    ): List<DialogueCheck> {
        val ranges = mutableListOf<SpokenRange>()
        val speech = buildString {
            for (shot in shots) {
                val quotes = NovelQuotes.scan(shot.dialogue).ranges
                var index = 0
                for (raw in dialogueLine.findAll(shot.dialogue)) {
                    while (index < quotes.size && quotes[index].last < raw.range.first) index++
                    val line = raw.value.trim()
                    // A colon inside a multi-line quote belongs to the speaker's words.
                    val insideQuote = index < quotes.size && raw.range.first in quotes[index]
                    val label = if (insideQuote) null else speakerLabel.find(line)
                    val start = length
                    append(normalizeCoreText(line.removePrefix(label?.value.orEmpty())))
                    if (length > start) ranges += SpokenRange(start, length, label?.groupValues?.get(1)?.trim(), shot.characterIds)
                }
            }
        }
        val narration = shots.joinToString("") { normalizeCoreText(it.narration) }
        val used = BooleanArray(speech.length)
        var cursor = 0
        var narrationCursor = 0
        return NovelQuotes.scan(source).ranges.mapNotNull { quote ->
            val body = source.substring(quote.first + 1, quote.last)
            val text = body.trim()
            val core = normalizeCoreText(text)
            if (core.isEmpty()) return@mapNotNull null
            val start = quote.first + 1 + body.indexOf(text)
            val prefix = source.substring(maxOf(0, quote.first - 40), quote.first).trimEnd()
            val speakerContext = clauseBoundary.split(speechVerb.replace(prefix, "")).last().trim()
            val speakerClause = clauseBoundary.split(prefix).last().trim().trimEnd('：', ':').trimEnd()
            val expectedMatch = characters.flatMap { character ->
                CharacterNameMatcher.allNames(character).mapNotNull { candidate ->
                    val matched = speakerClause == candidate ||
                        (speakerClause.startsWith(candidate) && speechSuffix.matches(speakerClause.removePrefix(candidate).trim()))
                    if (matched) character to candidate else null
                }
            }.maxByOrNull { it.second.length }
            val expected = expectedMatch?.first
            val expectedAllKeys = expected?.let { ch ->
                CharacterNameMatcher.allNames(ch).mapTo(mutableSetOf()) { CharacterNameMatcher.normalizeDedupKey(it) }
            }.orEmpty()
            val expectedName = expected?.name?.trim() ?: speakerContext.takeIf {
                bareName.matches(it) && (prefix.endsWith('：') || prefix.endsWith(':'))
            }
            val found = speech.indexOf(core, cursor)
            val status = if (found >= 0) {
                cursor = found + core.length
                used.fill(true, found, cursor)
                val wrong = expectedName != null && ranges.any { range ->
                    val speaker = range.speaker
                    range.start < cursor && range.end > found && if (speaker != null) {
                        val speakerKey = CharacterNameMatcher.normalizeDedupKey(speaker)
                        speaker != expectedName && (expected == null || speakerKey !in expectedAllKeys)
                    } else expected != null && range.ids.isNotEmpty() && expected.id !in range.ids
                }
                if (wrong) DialogueStatus.WRONG_SPEAKER else DialogueStatus.MATCHED
            } else {
                var earlier = speech.indexOf(core)
                while (earlier >= 0 && (earlier until earlier + core.length).any { used[it] }) {
                    earlier = speech.indexOf(core, earlier + 1)
                }
                when {
                    earlier >= 0 -> {
                        used.fill(true, earlier, earlier + core.length)
                        DialogueStatus.OUT_OF_ORDER
                    }
                    narration.indexOf(core, narrationCursor) >= 0 -> {
                        narrationCursor = narration.indexOf(core, narrationCursor) + core.length
                        DialogueStatus.NARRATED
                    }
                    else -> DialogueStatus.MISSING
                }
            }
            DialogueCheck(text, start, start + text.length, status, expected?.id)
        }.toList()
    }

    private fun extractKeyNarrationSentences(sourceText: String): List<ExtractedSegment> {
        if (sourceText.isBlank()) return emptyList()
        val withoutQuotes = NovelQuotes.withoutDialogue(sourceText, "\n")
        val segments = mutableListOf<ExtractedSegment>()
        val seenCores = HashSet<String>()
        for (part in NARRATION_SENTENCE_SPLIT_REGEX.split(withoutQuotes)) {
            val trimmed = part.trim().trim('：', ':', '，', ',', '、', '—', '-')
            if (trimmed.isEmpty()) continue
            val core = normalizeCoreText(trimmed)
            if (core.isNotEmpty() && seenCores.add(core)) {
                segments.add(ExtractedSegment(raw = trimmed, core = core))
            }
        }
        return segments
    }

    private fun evaluateSegmentCoverage(
        segments: List<ExtractedSegment>,
        shotCoreTexts: List<String>,
        storyboardCorpus: String
    ): Pair<Int, List<String>> {
        if (segments.isEmpty()) return 0 to emptyList()
        if (storyboardCorpus.isEmpty()) {
            return 0 to segments.map { it.raw }.distinct()
        }

        var totalScore = 0.0
        val missing = mutableListOf<String>()
        for (segment in segments) {
            val needleCore = segment.core
            val score = when {
                needleCore.length < MIN_FUZZY_NARRATION_LEN -> if (shotCoreTexts.any { needleCore in it }) 1.0 else 0.0
                storyboardCorpus.contains(needleCore) -> 1.0
                else -> {
                    val bestShotRatio = shotCoreTexts.maxOfOrNull { shotCore ->
                        computeValidatedMatchRatio(needleCore, shotCore)
                    } ?: 0.0
                    val corpusRatio = computeCorpusLcsRatio(needleCore, storyboardCorpus)
                    val best = maxOf(bestShotRatio, corpusRatio)
                    if (best >= FAITHFUL_MATCH_THRESHOLD) best else 0.0
                }
            }
            if (score < FAITHFUL_MATCH_THRESHOLD) {
                missing.add(segment.raw)
            }
            totalScore += score
        }

        val percent = ((totalScore / segments.size.toDouble()) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
        return percent to missing.distinct()
    }

    private fun computeCorpusLcsRatio(needleCore: String, storyboardCorpus: String): Double {
        if (needleCore.isEmpty() || storyboardCorpus.isEmpty()) return 0.0
        val windowSize = (needleCore.length * 3).coerceIn(64, MAX_LCS_TEXT_LEN)
        val candidateWindow = if (storyboardCorpus.length <= windowSize) {
            storyboardCorpus
        } else {
            selectBestCorpusWindow(needleCore, storyboardCorpus, windowSize)
        }
        return computeValidatedMatchRatio(needleCore, candidateWindow)
    }

    private fun computeValidatedMatchRatio(needleCore: String, haystack: String): Double {
        if (needleCore.isEmpty() || haystack.isEmpty()) return 0.0
        if (haystack.contains(needleCore)) return 1.0
        val lcsRatio = lcsLength(needleCore, haystack).toDouble() / needleCore.length.toDouble()
        if (lcsRatio < FAITHFUL_MATCH_THRESHOLD) return 0.0

        val bigramRecall = computeBigramRecall(needleCore, haystack)
        val minBigramRecall = when {
            needleCore.length <= 6 -> 0.50
            needleCore.length <= 14 -> 0.35
            else -> 0.25
        }
        if (bigramRecall < minBigramRecall) {
            return 0.0
        }
        return if (needleCore.length <= 6) {
            minOf(lcsRatio, bigramRecall)
        } else {
            lcsRatio
        }
    }

    private fun computeBigramRecall(needleCore: String, haystack: String): Double {
        if (needleCore.length < 2) {
            return if (haystack.contains(needleCore)) 1.0 else 0.0
        }
        if (haystack.length < 2) return 0.0
        val haystackBigrams = HashSet<String>(minOf(haystack.length, 1024))
        for (i in 0 until haystack.length - 1) {
            haystackBigrams.add(haystack.substring(i, i + 2))
        }
        val totalBigrams = needleCore.length - 1
        var matchedBigrams = 0
        for (i in 0 until totalBigrams) {
            if (needleCore.substring(i, i + 2) in haystackBigrams) {
                matchedBigrams++
            }
        }
        return matchedBigrams.toDouble() / totalBigrams.toDouble()
    }

    private fun selectBestCorpusWindow(
        needleCore: String,
        corpus: String,
        windowSize: Int
    ): String {
        if (corpus.length <= windowSize) return corpus
        val step = (windowSize / 2).coerceAtLeast(1)
        val needleBigrams = HashSet<String>()
        if (needleCore.length >= 2) {
            for (i in 0 until needleCore.length - 1) {
                needleBigrams.add(needleCore.substring(i, i + 2))
            }
        }
        var bestStart = 0
        var bestHits = -1
        var start = 0
        while (start < corpus.length) {
            val end = (start + windowSize).coerceAtMost(corpus.length)
            val hits = if (needleBigrams.isNotEmpty()) {
                var count = 0
                for (i in start until end - 1) {
                    if (corpus.substring(i, i + 2) in needleBigrams) {
                        count++
                    }
                }
                count
            } else {
                var count = 0
                for (i in start until end) {
                    if (corpus[i] in needleCore) count++
                }
                count
            }
            if (hits > bestHits) {
                bestHits = hits
                bestStart = start
            }
            if (end == corpus.length) break
            start += step
        }
        val bestEnd = (bestStart + windowSize).coerceAtMost(corpus.length)
        return corpus.substring(bestStart, bestEnd)
    }

    private fun buildSuggestions(
        sourceText: String,
        extractedQuoteCount: Int,
        extractedNarrationCount: Int,
        dialogueCoveragePercent: Int,
        narrationCoveragePercent: Int,
        missingCharacterNames: List<String>,
        shotCount: Int
    ): List<String> {
        val list = mutableListOf<String>()
        if (shotCount == 0) {
            list.add("当前章节尚无分镜，建议先依据原著拆解关键场景与核心对白。")
        }
        if (sourceText.isBlank()) {
            list.add("当前章节缺少原著正文与剧情梗概，建议补充原稿后再执行忠实度核对。")
        }
        if (extractedQuoteCount == 0 && extractedNarrationCount == 0) {
            list.add("缺少可核对的原著对白或叙事，请补充正文。")
        }
        if (extractedQuoteCount > 0 && dialogueCoveragePercent < 60) {
            list.add("原著核心对白覆盖率偏低（${dialogueCoveragePercent}%），建议补齐遗漏的关键台词以保留剧情张力。")
        } else if (extractedQuoteCount > 0 && dialogueCoveragePercent < 85) {
            list.add("原著对白覆盖率为 ${dialogueCoveragePercent}%，可进一步核对重要情绪转折台词是否完整保留。")
        }
        if (extractedNarrationCount > 0 && narrationCoveragePercent < 60) {
            list.add("原著关键叙事与情节旁白覆盖率偏低（${narrationCoveragePercent}%），建议补全遗漏的剧情推进与环境描写。")
        }
        if (missingCharacterNames.isNotEmpty()) {
            list.add("原著中出现的角色「${missingCharacterNames.joinToString("、")}」尚未绑定到任何分镜，建议补充角色关联以保持形象一致。")
        }
        if (list.isEmpty()) {
            list.add("分镜对白、叙事旁白与角色绑定整体忠实于原著，可直接进入下一步生成。")
        }
        return list
    }

    private fun isVisuallyTranslated(
        segment: ExtractedSegment,
        visualCoreTexts: List<String>,
        visualCorpus: String,
        visualRawCorpus: String
    ): Boolean {
        if (visualCorpus.isEmpty()) return false
        val needle = segment.core
        if (needle.length >= 2 && visualCorpus.contains(needle)) return true
        if (needle.length >= MIN_FUZZY_NARRATION_LEN) {
            val bestRatio = maxOf(
                visualCoreTexts.maxOfOrNull { computeValidatedMatchRatio(needle, it) } ?: 0.0,
                computeCorpusLcsRatio(needle, visualCorpus)
            )
            if (bestRatio >= FAITHFUL_MATCH_THRESHOLD) return true
        }
        return EMOTION_TO_VISUAL_CUES.any { (sourcePattern, visualPattern) ->
            sourcePattern.containsMatchIn(segment.raw) && visualPattern.containsMatchIn(visualRawCorpus)
        }
    }

    private fun normalizeCoreText(raw: String): String =
        NON_CORE_CHAR_REGEX.replace(raw, "").lowercase()

    private fun lcsLength(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        val s1 = if (a.length > MAX_LCS_TEXT_LEN) a.substring(0, MAX_LCS_TEXT_LEN) else a
        val s2 = if (b.length > MAX_LCS_TEXT_LEN) b.substring(0, MAX_LCS_TEXT_LEN) else b
        val prev = IntArray(s2.length + 1)
        val curr = IntArray(s2.length + 1)
        for (i in 1..s1.length) {
            val c1 = s1[i - 1]
            for (j in 1..s2.length) {
                curr[j] = if (c1 == s2[j - 1]) {
                    prev[j - 1] + 1
                } else {
                    maxOf(prev[j], curr[j - 1])
                }
            }
            System.arraycopy(curr, 0, prev, 0, curr.size)
        }
        return prev[s2.length]
    }
}
