package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlin.math.roundToInt

data class NovelFidelityReport(
    val dialogueCoveragePercent: Int,
    val missingCharacterNames: List<String>,
    val estimatedTotalDurationSec: Int,
    val shotCount: Int,
    val suggestions: List<String>,
    val summary: String,
    val missingDialogues: List<String> = emptyList(),
    val missingCharacterIds: List<String> = emptyList()
)

object NovelFidelityChecker {

    private data class ExtractedQuote(
        val raw: String,
        val core: String
    )

    private val QUOTED_DIALOGUE_REGEX = Regex(
        "“([^”\\r\\n]+)”|「([^」\\r\\n]+)」|『([^』\\r\\n]+)』|\"([^\"\\r\\n]+)\""
    )

    private val NON_CORE_CHAR_REGEX = Regex(
        """[\s\p{P}\p{S}，。！？；：、“”‘’「」『』（）()【】\[\]《》—…·~～\-]+"""
    )

    private const val MAX_LCS_TEXT_LEN = 240

    fun analyze(
        episode: Episode,
        shots: List<StoryboardShot>,
        projectCharacters: List<CharacterAsset>
    ): NovelFidelityReport {
        val sourceText = episode.sourceNovelText.ifBlank { episode.synopsis }.trim()
        val shotCount = shots.size
        val estimatedTotalDurationSec = shots.sumOf { it.durationSeconds }

        val extractedQuotes = extractQuotedDialogues(sourceText)
        val shotCoreTexts = shots.map { shot ->
            normalizeCoreText("${shot.narration} ${shot.dialogue}")
        }.filter { it.isNotEmpty() }
        val storyboardCorpus = shotCoreTexts.joinToString("")

        val (dialogueCoveragePercent, missingDialogues) = evaluateDialogueCoverage(
            extractedQuotes = extractedQuotes,
            shotCoreTexts = shotCoreTexts,
            storyboardCorpus = storyboardCorpus,
            shotCount = shotCount
        )

        val boundCharacterIds = shots.flatMap { it.characterIds }.toSet()
        val missingCharacters = projectCharacters
            .asSequence()
            .filter { character ->
                val name = character.name.trim()
                name.isNotEmpty() &&
                    sourceText.contains(name) &&
                    character.id !in boundCharacterIds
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
            dialogueCoveragePercent = dialogueCoveragePercent,
            missingCharacterNames = missingCharacterNames,
            estimatedTotalDurationSec = estimatedTotalDurationSec,
            shotCount = shotCount
        )

        val characterSummary = if (missingCharacterNames.isEmpty()) {
            "原著出场角色均已绑定"
        } else {
            "漏绑角色 ${missingCharacterNames.size} 位（${missingCharacterNames.joinToString("、")}）"
        }
        val summary = "共 ${shotCount} 个分镜（预计 ${estimatedTotalDurationSec} 秒），原著对白覆盖率 ${dialogueCoveragePercent}%，${characterSummary}。"

        return NovelFidelityReport(
            dialogueCoveragePercent = dialogueCoveragePercent,
            missingCharacterNames = missingCharacterNames,
            estimatedTotalDurationSec = estimatedTotalDurationSec,
            shotCount = shotCount,
            suggestions = suggestions,
            summary = summary,
            missingDialogues = missingDialogues,
            missingCharacterIds = missingCharacterIds
        )
    }

    private fun extractQuotedDialogues(sourceText: String): List<ExtractedQuote> {
        if (sourceText.isBlank()) return emptyList()
        val quotes = mutableListOf<ExtractedQuote>()
        for (match in QUOTED_DIALOGUE_REGEX.findAll(sourceText)) {
            val rawQuote = (1..4)
                .asSequence()
                .map { idx -> match.groupValues[idx] }
                .firstOrNull { it.isNotBlank() }
                ?.trim()
                .orEmpty()
            val core = normalizeCoreText(rawQuote)
            if (core.length >= 2) {
                quotes.add(ExtractedQuote(raw = rawQuote, core = core))
            }
        }
        return quotes
    }

    private fun evaluateDialogueCoverage(
        extractedQuotes: List<ExtractedQuote>,
        shotCoreTexts: List<String>,
        storyboardCorpus: String,
        shotCount: Int
    ): Pair<Int, List<String>> {
        if (extractedQuotes.isEmpty()) {
            val percent = if (shotCount > 0 && storyboardCorpus.isNotEmpty()) 100 else 0
            return percent to emptyList()
        }
        if (storyboardCorpus.isEmpty()) {
            return 0 to extractedQuotes.map { it.raw }.distinct()
        }

        var totalScore = 0.0
        val missing = mutableListOf<String>()
        for (quote in extractedQuotes) {
            val quoteCore = quote.core
            val score = when {
                storyboardCorpus.contains(quoteCore) -> 1.0
                else -> {
                    val bestShotRatio = shotCoreTexts.maxOfOrNull { shotCore ->
                        lcsLength(quoteCore, shotCore).toDouble() / quoteCore.length.toDouble()
                    } ?: 0.0
                    val corpusRatio = if (storyboardCorpus.length <= MAX_LCS_TEXT_LEN * 2) {
                        lcsLength(quoteCore, storyboardCorpus).toDouble() / quoteCore.length.toDouble()
                    } else {
                        0.0
                    }
                    val best = maxOf(bestShotRatio, corpusRatio)
                    if (best >= 0.35) best else 0.0
                }
            }
            if (score < 0.35) {
                missing.add(quote.raw)
            }
            totalScore += score
        }

        val percent = ((totalScore / extractedQuotes.size.toDouble()) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
        return percent to missing.distinct()
    }

    private fun buildSuggestions(
        sourceText: String,
        extractedQuoteCount: Int,
        dialogueCoveragePercent: Int,
        missingCharacterNames: List<String>,
        estimatedTotalDurationSec: Int,
        shotCount: Int
    ): List<String> {
        val list = mutableListOf<String>()
        if (shotCount == 0) {
            list.add("当前章节尚无分镜，建议先依据原著拆解关键场景与核心对白。")
        }
        if (sourceText.isBlank()) {
            list.add("当前章节缺少原著正文与剧情梗概，建议补充原稿后再执行忠实度核对。")
        }
        if (extractedQuoteCount > 0 && dialogueCoveragePercent < 60) {
            list.add("原著核心对白覆盖率偏低（${dialogueCoveragePercent}%），建议补齐遗漏的关键台词以保留剧情张力。")
        } else if (extractedQuoteCount > 0 && dialogueCoveragePercent < 85) {
            list.add("原著对白覆盖率为 ${dialogueCoveragePercent}%，可进一步核对重要情绪转折台词是否完整保留。")
        }
        if (missingCharacterNames.isNotEmpty()) {
            list.add("原著中出现的角色「${missingCharacterNames.joinToString("、")}」尚未绑定到任何分镜，建议补充角色关联以保持形象一致。")
        }
        if (shotCount > 0 && estimatedTotalDurationSec < 15) {
            list.add("当前预计总时长较短（${estimatedTotalDurationSec}秒），建议适当增加环境空镜或情绪停顿。")
        }
        if (list.isEmpty()) {
            list.add("分镜对白与角色绑定整体忠实于原著，可直接进入下一步生成。")
        }
        return list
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
