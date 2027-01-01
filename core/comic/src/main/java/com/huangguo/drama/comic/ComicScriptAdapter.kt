package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ToptoonScriptRules
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

/**
 * 小说章节 -> 漫画分镜脚本适配器。
 *
 * 职责：
 * 1. 构建面向漫画导演的 System / User Prompt（强约束严格 JSON 与纯画面 visual_prompt）。
 * 2. 宽容解析 LLM 返回的 JSON（支持剥离 markdown 围栏、截取首个平衡 `{...}`、未知枚举容错、自动分页）。
 * 3. 提供零 API Key 的确定性本地降级拆格器（提取中英文引号对白与旁白，稳定输出 6–12 格）。
 * 4. 按条漫/页漫格式智能分配多样化页面布局模板。
 */
@kotlinx.serialization.Serializable
enum class ComicFidelityIssueKind(val label: String) {
    MISSING_DIALOGUE("漏台词"),
    WRONG_SPEAKER("说话人错位"),
    OUT_OF_ORDER("对白顺序倒置")
}

@kotlinx.serialization.Serializable
data class ComicFidelityIssue(
    val id: String,
    val kind: ComicFidelityIssueKind,
    val speaker: String = "",
    val dialogueText: String,
    val sourceSnippet: String = "",
    val actualSpeaker: String = "",
    val matchedPanelId: String? = null,
    val matchedPanelIndex: Int? = null,
    val suggestedInsertAfterPanelIndex: Int = 0
)

@kotlinx.serialization.Serializable
data class ComicFidelityReport(
    val totalNovelDialogues: Int,
    val coveredDialogues: Int,
    val coverageRatio: Float,
    val missingSnippets: List<String>,
    val issues: List<ComicFidelityIssue> = emptyList()
)

@kotlinx.serialization.Serializable
data class ComicEpisodeSplitPart(
    val chapterNumber: Int,
    val displayLabel: String,
    val title: String,
    val text: String,
    val startCharIndex: Int,
    val endCharIndex: Int,
    val estimatedPanels: Int,
    val parentChapterNumber: Int,
    val subEpisodeIndex: Int,
    val subEpisodeTotal: Int,
    val charRangeLabel: String
)

data class ComicAdaptationOutcome(
    val chapter: ComicChapter,
    val usedOfflineFallback: Boolean,
    val fallbackReason: String = "",
    val fidelityReport: ComicFidelityReport? = null
)

object ComicScriptAdapter {

    private const val DEFAULT_CHUNK_MAX_CHARS = 12_000
    const val DEFAULT_ULTRA_LONG_EPISODE_CHARS = 18_000
    private const val MAX_CHAPTER_CHUNKS = 4
    private const val MAX_TOTAL_CHUNKED_CHARS = DEFAULT_CHUNK_MAX_CHARS * MAX_CHAPTER_CHUNKS
    private const val MIN_TARGET_PANELS = 4
    const val MAX_LLM_PANELS = 80
    private const val MAX_PARSED_LLM_PANELS = 120
    private const val MAX_LLM_BUBBLES_PER_PANEL = 4
    private const val MAX_NARRATION_CHARS = 42

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        allowTrailingComma = true
        explicitNulls = false
    }

    private val dialogueRegex = ComicDialogueRules.dialogueRegex
    private fun String.safePrefix(length: Int) = take(length).dropLastWhile { it.isHighSurrogate() }

    private fun paragraphsOutsideDialogue(text: String): List<String> = dialogueRegex.replace(text) {
        it.value.replace('\n', ' ')
    }.split(Regex("""\n+""")).map { it.trim() }.filter { it.isNotEmpty() }

    private fun namedSpeaker(prefix: String) = ComicDialogueRules.namedSpeaker(prefix)
    private val shoutCueRegex = Regex("""(喊|吼|咆哮|尖叫|喝道|怒喝|shout|yell|scream|roar)""", RegexOption.IGNORE_CASE)
    private val thoughtCueRegex = Regex("""(心想|暗想|默念|心道|思索|心里|内心|thought|wondered|muttered internally)""", RegexOption.IGNORE_CASE)
    private val whisperCueRegex = Regex("""(低声|轻声|低语|耳语|悄声|呢喃|whisper|murmur)""", RegexOption.IGNORE_CASE)
    private val sfxCueRegex = Regex("""(轰隆|轰|砰|咔嚓|哗啦|铛|刷|咚|嗡|呼啸)""")

    fun summarizePreviousChapterContinuity(previousChapter: ComicChapter?): String {
        val prev = previousChapter ?: return ""
        val ordered = prev.panels.sortedBy { it.panelIndex }
        if (ordered.isEmpty()) return ""
        val tail = ordered.takeLast(2)
        val lastPanel = tail.last()
        val lastScene = tail.lastOrNull { it.sceneName.isNotBlank() }?.sceneName?.trim().orEmpty()
        val activeChars = tail.flatMap { it.characterNames }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(4)
        val visualCue = lastPanel.visualPrompt
            .replace(Regex("""[“”「」『』"]"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .safePrefix(100)
        val snapshotSummary = ComicContinuity.summarizeSnapshot(
            snapshot = ComicContinuity.currentSnapshot(prev),
            excludeLocationNotes = prev.continuityNotes
        )
        return buildString {
            append("第${prev.chapterNumber}话《${prev.title.trim().ifBlank { "上一话" }}》收尾")
            if (prev.continuityNotes.isNotBlank()) append("·承接设定[${prev.continuityNotes}]")
            if (snapshotSummary.isNotEmpty()) append("·话末快照[$snapshotSummary]")
            else {
                if (lastScene.isNotEmpty()) append("·场景[$lastScene]")
                if (activeChars.isNotEmpty()) append("·出场[${activeChars.joinToString("、")}]")
            }
            if (lastPanel.cameraAngle.isNotBlank()) append("·镜头[${lastPanel.cameraAngle.trim()}]")
            if (visualCue.isNotEmpty()) append("：$visualCue")
        }.safePrefix(480)
    }

    val COMMERCIAL_TARGET_PANEL_RANGE: IntRange = ToptoonScriptRules.COMMERCIAL_LONG_CHAPTER_RANGE

    private val TENSION_CUES_REGEX = Regex(
        "吻|唇|贴近|喘|呼吸|心跳|锁骨|纤腰|搂住|指尖|拥抱|怀里|壁咚|低语|耳畔|耳边|" +
            "潮红|绯红|颤抖|微湿|失神|压在|俯身|跨坐|床单|衣领|解扣|拉扯|对峙|泪|" +
            "崩溃|窒息|暧昧|滚烫|炽热|轻咬|抱紧|脸红|发烫|低喘|喉结|抵在|退无可退|四目相对"
    )
    private val TRANSITION_CUES_REGEX = Regex(
        "次日|第二天|翌日|几天后|一周后|回到家|上班|通勤|吃过饭|收拾|整理|" +
            "路上|坐车|地铁|办公室|会议|日常|平静|照常|一如往常|转眼|时间过得|清晨|午后"
    )
    private val NEGATED_TENSION_REGEX = Regex(
        """(?:并不|毫不|毫无|没有|未曾|并非|不是|算不上|谈不上|不再|毫无半点)\s*.{0,3}(?:吻|唇|贴近|喘|呼吸|心跳|拥抱|暧昧|脸红|潮红|绯红|发烫|低喘|紧张|拉扯|对峙|泪|崩溃|窒息)"""
    )
    private val EMOTION_PUNCT_REGEX = Regex("[！？!?…]+")

    private fun balancedQuoteRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        val stack = ArrayDeque<Char>()
        var quoteStart = 0
        var paragraphStart = true
        text.forEachIndexed { i, c ->
            val continuation = paragraphStart && stack.size == 1 && text[quoteStart] == c &&
                (c != '"' || text.getOrNull(i + 1)?.isLetterOrDigit() == true)
            if (!continuation) {
                if (stack.lastOrNull() == c) {
                    stack.removeLast()
                    if (stack.isEmpty()) ranges.add(quoteStart..i)
                } else {
                    val close = when (c) {
                        '“' -> '”'
                        '「' -> '」'
                        '『' -> '』'
                        '"' -> '"'
                        else -> null
                    }
                    if (close != null) {
                        if (stack.isEmpty()) quoteStart = i
                        stack.addLast(close)
                    }
                }
            }
            if (c == '\n' || c == '\r') paragraphStart = true
            else if (!c.isWhitespace()) paragraphStart = false
        }
        return ranges
    }

    private fun containingQuote(quoteRanges: List<IntRange>, pos: Int): IntRange? {
        var lo = 0
        var hi = quoteRanges.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val range = quoteRanges[mid]
            when {
                pos <= range.first -> hi = mid - 1
                pos > range.last -> lo = mid + 1
                else -> return range
            }
        }
        return null
    }

    // Mirrors engine's internal NovelSegments.pacingWeight because :core:comic cannot depend on :engine.
    private fun chunkPacingWeight(chunk: String): Double {
        if (chunk.isBlank()) return 1.0
        val sanitized = NEGATED_TENSION_REGEX.replace(chunk, "")
        val tensionHits = TENSION_CUES_REGEX.findAll(sanitized).count()
        val transitionHits = TRANSITION_CUES_REGEX.findAll(sanitized).count()
        val quoteCount = balancedQuoteRanges(chunk).size
        val emotionPunctHits = EMOTION_PUNCT_REGEX.findAll(chunk).count()

        if (tensionHits >= 2 || (tensionHits >= 1 && (quoteCount >= 2 || emotionPunctHits >= 2))) {
            val tensionBoost = (tensionHits * 0.18).coerceAtMost(0.65)
            val dialogueBoost = if (quoteCount >= 3) 0.18 else if (quoteCount >= 1) 0.08 else 0.0
            val punctBoost = if (emotionPunctHits >= 3) 0.15 else if (emotionPunctHits >= 1) 0.05 else 0.0
            return (1.12 + tensionBoost + dialogueBoost + punctBoost).coerceIn(1.18, 2.0)
        }
        if (tensionHits == 0 && quoteCount <= 1 && transitionHits >= 1) {
            val compression = (transitionHits * 0.13).coerceAtMost(0.38)
            return (0.94 - compression).coerceIn(0.60, 0.85)
        }
        return 1.0
    }

    private fun allocateBoundedPanelShares(
        chunks: List<String>,
        total: Int,
        minPerChunk: Int,
        maxPerChunk: Int
    ): List<Int> {
        val count = chunks.size
        if (count == 0) return emptyList()
        if (count == 1) return listOf(total)
        val safeMin = minPerChunk.coerceIn(1, (total / count).coerceAtLeast(1))
        val safeMax = maxPerChunk.coerceAtLeast((total + count - 1) / count)
        val weights = chunks.map { chunk ->
            val baseLen = kotlin.math.sqrt(chunk.length.coerceAtLeast(1).toDouble())
            baseLen * chunkPacingWeight(chunk)
        }
        val minWeight = weights.minOrNull()?.coerceAtLeast(1e-6) ?: 1.0
        var lo = 0.0
        var hi = safeMax.toDouble() / minWeight
        repeat(48) {
            val mid = (lo + hi) * 0.5
            var sum = 0.0
            for (w in weights) {
                sum += (mid * w).coerceIn(safeMin.toDouble(), safeMax.toDouble())
            }
            if (sum < total.toDouble()) lo = mid else hi = mid
        }
        val lambda = (lo + hi) * 0.5
        val exact = DoubleArray(count) { i ->
            (lambda * weights[i]).coerceIn(safeMin.toDouble(), safeMax.toDouble())
        }
        val shares = IntArray(count) { i ->
            kotlin.math.floor(exact[i]).toInt().coerceIn(safeMin, safeMax)
        }
        var leftover = total - shares.sum()
        if (leftover > 0) {
            val order = (0 until count).sortedWith(
                compareByDescending<Int> { exact[it] - kotlin.math.floor(exact[it]) }
                    .thenByDescending { weights[it] }
                    .thenByDescending { it }
            )
            var cursor = 0
            while (leftover > 0 && cursor < order.size * 2) {
                val idx = order[cursor % order.size]
                if (shares[idx] < safeMax) {
                    shares[idx]++
                    leftover--
                }
                cursor++
            }
        } else if (leftover < 0) {
            val order = (0 until count).sortedWith(
                compareBy<Int> { exact[it] - kotlin.math.floor(exact[it]) }
                    .thenBy { weights[it] }
                    .thenBy { it }
            )
            var cursor = 0
            while (leftover < 0 && cursor < order.size * 4) {
                val idx = order[cursor % order.size]
                if (shares[idx] > safeMin) {
                    shares[idx]--
                    leftover++
                }
                cursor++
            }
            if (leftover < 0) {
                for (idx in shares.indices) {
                    if (leftover >= 0) break
                    if (shares[idx] > 1) {
                        shares[idx]--
                        leftover++
                    }
                }
            }
        }
        return shares.toList()
    }

    private fun splitIntoQuoteSafeChunks(text: String, desiredChunks: Int): List<String> {
        val len = text.length
        if (desiredChunks <= 1 || len < desiredChunks) return listOf(text)
        val quoteRanges = balancedQuoteRanges(text)

        fun splitsSurrogatePair(pos: Int): Boolean =
            pos in 1 until len && text[pos - 1].isHighSurrogate() && text[pos].isLowSurrogate()

        fun isSafeBoundary(pos: Int): Boolean =
            pos in 1 until len && !splitsSurrogatePair(pos) && containingQuote(quoteRanges, pos) == null

        fun hasNonWhitespace(from: Int, to: Int): Boolean {
            for (i in from until to) {
                if (!text[i].isWhitespace()) return true
            }
            return false
        }

        val sentenceEnds = "。！？；.!?…"
        val closingQuotes = "”」』\""
        val halfSlice = (len / desiredChunks / 2).coerceAtLeast(1)

        fun nearestMatching(target: Int, minPos: Int, maxPos: Int, maxRadius: Int, predicate: (Int) -> Boolean): Int {
            val upperRadius = maxRadius.coerceAtLeast(0)
            for (d in 0..upperRadius) {
                val left = target - d
                if (left in minPos..maxPos && predicate(left)) return left
                if (d > 0) {
                    val right = target + d
                    if (right in minPos..maxPos && predicate(right)) return right
                }
            }
            return -1
        }

        val parts = mutableListOf<String>()
        var prevCut = 0
        for (idx in 1 until desiredChunks) {
            val remainingChunks = desiredChunks - idx
            val minPos = prevCut + 1
            val maxPos = (len - remainingChunks).coerceAtLeast(minPos)
            if (prevCut >= len - 1 || minPos > maxPos) break
            val target = ((len.toLong() * idx) / desiredChunks).toInt().coerceIn(minPos, maxPos)
            fun validSafe(pos: Int): Boolean =
                isSafeBoundary(pos) && hasNonWhitespace(prevCut, pos) && hasNonWhitespace(pos, len)

            var chosen = nearestMatching(target, minPos, maxPos, halfSlice) { pos ->
                validSafe(pos) && text[pos - 1] == '\n'
            }
            if (chosen < 0) {
                chosen = nearestMatching(target, minPos, maxPos, halfSlice) { pos ->
                    validSafe(pos) && (text[pos - 1] in sentenceEnds || text[pos - 1] in closingQuotes)
                }
            }
            if (chosen < 0) {
                chosen = nearestMatching(target, minPos, maxPos, halfSlice) { pos ->
                    validSafe(pos) && text[pos - 1].isWhitespace()
                }
            }
            if (chosen < 0) {
                chosen = nearestMatching(target, minPos, len - 1, maxOf(target - minPos, len - 1 - target)) { pos ->
                    validSafe(pos)
                }
            }
            if (chosen < 0) {
                // Only fall back to cutting at target when a single uninterrupted quote covers the entire remaining region.
                chosen = if (splitsSurrogatePair(target)) {
                    if (target > minPos) target - 1 else (target + 1).coerceAtMost(len - 1)
                } else {
                    target
                }
            }
            if (chosen > prevCut && chosen < len) {
                val slice = text.substring(prevCut, chosen).trim()
                if (slice.isNotEmpty()) {
                    parts.add(slice)
                    prevCut = chosen
                }
            }
        }
        if (prevCut < len) {
            val tail = text.substring(prevCut).trim()
            if (tail.isNotEmpty()) parts.add(tail)
        }
        return parts.ifEmpty { listOf(text) }
    }

    /**
     * 为商业长话（55–80 格）按 `COMMERCIAL_CHUNK_MAX_PANELS`（24 格/批）自动规划分批正文与配额，
     * 防止单次 JSON 输出 20+ 导演字段时触发截断或后半段退化为千篇一律的标准格。
     * 按张力/对白权重在安全边界内动态分配各批格数，并避免在成对对白引号内部硬切。
     */
    fun planCommercialLongChapterChunks(
        chapterText: String,
        requestedTotalPanels: Int?
    ): List<Pair<String, Int>> {
        val clean = chapterText.trim()
        if (clean.isEmpty()) return emptyList()
        val total = (requestedTotalPanels ?: COMMERCIAL_TARGET_PANEL_RANGE.first)
            .coerceIn(MIN_TARGET_PANELS, MAX_LLM_PANELS)
        if (total <= ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS) {
            return listOf(clean to total)
        }
        val desiredChunks = (total + ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS - 1) / ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS
        val maxChunkChars = (clean.length / desiredChunks).coerceAtLeast(400)
        val baseChunks = try {
            splitLongChapterText(clean, maxChunkChars = maxChunkChars)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
        val effectiveChunks = if (baseChunks.size >= desiredChunks) {
            baseChunks
        } else {
            splitIntoQuoteSafeChunks(clean, desiredChunks)
        }
        if (effectiveChunks.isEmpty()) return listOf(clean to total)
        val minPerChunk = minOf(MIN_TARGET_PANELS, total / effectiveChunks.size).coerceAtLeast(1)
        val maxPerChunk = maxOf(
            ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS,
            (total + effectiveChunks.size - 1) / effectiveChunks.size
        )
        val shares = allocateBoundedPanelShares(effectiveChunks, total, minPerChunk, maxPerChunk)
        return effectiveChunks.zip(shares)
    }

    fun applyAgnesScriptGuidance(
        messages: List<AgentLlmMessage>,
        targetAgnesImage: Boolean
    ): List<AgentLlmMessage> {
        if (!targetAgnesImage || messages.isEmpty()) return messages
        val rules = ToptoonScriptRules.AGNES_25_FLASH_SCRIPT_RULES
        return messages.mapIndexed { idx, msg ->
            val currentContent = msg.content.orEmpty()
            if (idx == 0 && msg.role == "system" && !currentContent.contains("【目标生图模型适配：Agnes Image 2.5 Flash】")) {
                val anchor = "\n【JSON Schema】"
                val updated = if (currentContent.contains(anchor)) {
                    currentContent.replaceFirst(anchor, "\n$rules\n$anchor")
                } else {
                    "$currentContent\n$rules"
                }
                msg.copy(content = updated)
            } else msg
        }
    }

    fun buildComicScriptMessages(
        chapterTitle: String,
        chapterText: String,
        artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
        format: ComicFormat = ComicFormat.WEBTOON_STRIP,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        targetPanelCountRange: IntRange = 12..20,
        targetPanelCount: Int? = null,
        chunkAllocation: Boolean = false,
        previousChapterContext: String = "",
        legacyFraming: Boolean = false,
        enableToptoonRules: Boolean = (format == ComicFormat.WEBTOON_STRIP),
        tensionArcGuidance: String = "",
        relationshipContext: String = "",
        characterVoiceContext: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null,
        episodeNumber: Int = 1,
        isLastChunk: Boolean = false
    ): List<AgentLlmMessage> {
        val clampedTarget = targetPanelCount?.takeIf { it > 0 }?.coerceIn(if (chunkAllocation) 1 else MIN_TARGET_PANELS, MAX_LLM_PANELS)
        val minPanels = clampedTarget ?: targetPanelCountRange.first.coerceAtLeast(MIN_TARGET_PANELS)
        val maxPanels = clampedTarget ?: targetPanelCountRange.last.coerceAtLeast(minPanels)

        val systemPrompt = buildString {
            appendLine("你是顶级商业漫画导演、分镜编剧与视觉总监，擅长将小说章节改编为富有镜头感、情绪张力与商业阅读节奏的漫画分镜脚本。")
            appendLine()
            appendLine("【输出格式硬性要求】")
            appendLine("1. 必须仅输出一个严格合法的 JSON 对象，不要输出任何开场白、解释、注释或额外文本。")
            if (format == ComicFormat.ILLUSTRATION_PAGE) {
                val pages = clampedTarget?.toString() ?: "$minPanels–$maxPanels"
                appendLine("2. 本段安排 $pages 页，panels 数组每项对应一页。优先在原文的地点、时间、动作或情绪变化处翻页，勿添加新事件。")
            } else if (clampedTarget != null) {
                appendLine("2. 本章必须拆分为 $clampedTarget 格（panels 数组长度严格为 $clampedTarget 格），兼顾开场定调、中景动作推进、关键情绪特写与章末悬念钩子。")
            } else {
                appendLine("2. 本章必须拆分为 $minPanels–$maxPanels 格（panels 数组长度在 $minPanels 到 $maxPanels 之间），兼顾开场定调、中景动作推进、关键情绪特写与章末悬念钩子。")
            }
            appendLine("3. 当前目标格式：${format.label}（${format.subtitle}）；当前目标画风：${artStyle.label}（${artStyle.subtitle}）。")
            if (format == ComicFormat.ILLUSTRATION_PAGE) {
                appendLine("每格独立占一页，以 2:3 竖幅为主，单一场景和视觉中心，禁止拼贴和画中分格。")
            }
            appendLine("4. 【铁律】每格的 `visual_prompt` 只能描述纯视觉画面（景别、构图、人物外貌与服装、动作神态、背景道具、光影色调与氛围），绝不能包含任何对白内容、文字、台词、气泡、字幕、拟声字或水印！所有可读文字必须且只能放在 `bubbles` 数组中。")
            if (format == ComicFormat.ILLUSTRATION_PAGE) {
                appendLine("【插画页漫逐页编剧】先按原文顺序识别场景、动作转折、人物反应和结果，再分配页数。每页只画一个能定格的瞬间，不在同图表现前后两个动作。")
                appendLine("换场先交代空间和人物站位，谈话用过肩与反应镜头，关键动作选动作峰值，必要时用道具特写承接。相邻页改变景别，保持视线方向、左右关系、持物、衣着与光源连续。")
                appendLine("camera_angle 写景别和视点，visual_prompt 写可见动作、人物位置、前中后景及光影，使用原著角色与场景名称。末页停在原文实际落点，不编造悬念。")
                appendLine("按原文保留对白顺序与说话人，长句按语义分配到相邻页，不为字数截断。无对白时可留空。safe_zone_hint 指定文字位置和留白，避开面部、手部及关键物件。")
            } else {
                appendLine("5. 每格气泡数量建议 0–2 个，单条气泡文本精炼有力（建议 25 字以内），并结合画面构图在 `safe_zone_hint` 中指明留白位置，避免气泡遮挡人物面部。")
                if (!legacyFraming) {
                    appendLine("6. 每格按独立文生图设计：visual_prompt 明写本格主体、可见动作或状态、画面位置和前后景；camera_angle 写景别和视点。不能用编号、同上或承接上一格代替画面。")
                    appendLine("7. 同场景相邻格保持人物外貌、站位和光源连续，但改变视觉焦点和取景。原文有人物动作或反应时不要只画环境；空镜定场后若仍需空镜，切到原文已有的局部细节，不重复全景，不虚构人物或事件。")
                }
                val sharedBlock = ToptoonScriptRules.buildSharedWebtoonPromptBlock(
                    enableToptoonRules = enableToptoonRules,
                    cloudSafetyTier = cloudSafetyTier,
                    tensionArcGuidance = tensionArcGuidance,
                    relationshipContext = relationshipContext,
                    characterVoiceContext = characterVoiceContext,
                    episodeNumber = episodeNumber,
                    sparseJsonForLongChapter = (clampedTarget ?: maxPanels) >= ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS,
                    includeCliffhangerGuidance = enableToptoonRules && (!chunkAllocation || isLastChunk)
                )
                if (sharedBlock.isNotBlank()) {
                    appendLine(sharedBlock)
                }
            }
            appendLine()
            appendLine("【JSON Schema】")
            appendLine(
                """
                {
                  "chapter_title": "章节标题",
                  "hook_ending": "话尾悬念钩子（可选，无则留空）",
                  "panels": [
                    {
                      "aspect": "WIDE_16_9 | ULTRAWIDE_21_9 | STANDARD_4_3 | SQUARE_1_1 | PORTRAIT_3_4 | PORTRAIT_4_5 | TALL_9_16 | TALL_1_2 | TALL_9_21 | PORTRAIT_2_3",
                      "camera_angle": "例如：广角俯拍全景 / 过肩中景 / 仰拍压迫近景 / 情绪大特写",
                      "visual_prompt": "纯画面视觉描述，严禁出现任何文字、台词、对话气泡或拟声字",
                      "safe_zone_hint": "例如：顶部左侧留白用于对白气泡",
                      "characters": ["角色名1", "角色名2"],
                      "scene": "场景名称",
                      "lighting_key": "HIGH_KEY | MID | LOW_KEY_SILHOUETTE（可选，用于控制高调留白/均衡灰阶/暗调剪影情绪页）",
                      "accent_color_hint": "可选局部点缀色描述，如 cyan glow / crimson eyes / none",
${if (format == ComicFormat.ILLUSTRATION_PAGE) "" else ToptoonScriptRules.COMIC_DIRECTOR_SCHEMA_HINT + "\n"}                      "bubbles": [
                        {
                          "speaker": "角色名（旁白或拟声词可留空）",
                          "text": "对白、旁白或拟声词文本",
                          "type": "SPEECH | WHISPER | SHOUT | THOUGHT | NARRATION | SFX",
                          "anchor": "TOP_LEFT | TOP_CENTER | TOP_RIGHT | BOTTOM_LEFT | BOTTOM_CENTER | BOTTOM_RIGHT | CUSTOM"
                        }
                      ]
                    }
                  ]
                }
                """.trimIndent()
            )
        }

        val cleanText = chapterText.trim()
        val userPrompt = buildString {
            appendLine("请将以下小说章节改编为漫画分镜脚本 JSON：")
            appendLine("章节标题：${chapterTitle.trim().ifBlank { "未命名章节" }}")
            appendLine("漫画格式：${format.label} (${format.name})")
            appendLine("美术风格：${artStyle.label} (${artStyle.name})")
            appendLine()
            appendLine("【已有角色设定（请保持名称、外貌与服装连续性）】")
            if (characters.isEmpty()) {
                appendLine("- 暂无预置角色，请从正文中自动提炼主要角色并保持全章造型一致。")
            } else {
                characters.forEach { c ->
                    val role = c.roleTag.trim().ifBlank { "角色" }
                    val appearance = c.appearancePrompt.trim().ifBlank { "按原著外貌" }
                    val wardrobe = c.wardrobePrompt.trim().ifBlank { "按原著服饰" }
                    val outfit = c.outfitState.trim().takeIf { it.isNotEmpty() }?.let { "；当前着装状态：$it" }.orEmpty()
                    val aliasText = c.aliases.takeIf { it.isNotEmpty() }?.joinToString("、")?.let { "；别名：$it" }.orEmpty()
                    appendLine("- ${c.name.trim()}（$role$aliasText）：外貌[$appearance]；服装[$wardrobe]$outfit")
                }
            }
            appendLine()
            appendLine("【已有场景设定】")
            if (scenes.isEmpty()) {
                appendLine("- 暂无预置场景，请从正文中提取关键地点与氛围。")
            } else {
                scenes.forEach { s ->
                    val env = s.environmentPrompt.trim().ifBlank { "按原著环境" }
                    val lighting = s.lightingStyle.trim().ifBlank { "自然氛围光" }
                    appendLine("- ${s.name.trim()}：环境[$env]；光影[$lighting]")
                }
            }
            appendLine()
            val continuity = previousChapterContext.trim()
            if (continuity.isNotEmpty()) {
                appendLine("【上一话视觉与剧情承接（开篇请保持场景、伤势、服装与情绪连贯）】")
                appendLine(continuity)
                appendLine()
            }
            appendLine("【小说章节正文】")
            appendLine(cleanText.ifBlank { "（本章正文为空，请根据标题创作连贯开篇分镜）" })
            appendLine()
            append("请严格输出符合上述 Schema 的 JSON 对象，确保 `visual_prompt` 绝对不包含任何文字或对白。")
        }

        return listOf(
            AgentLlmMessage(role = "system", content = systemPrompt),
            AgentLlmMessage(role = "user", content = userPrompt)
        )
    }

    fun parseComicChapterFromLlmJson(
        rawText: String,
        projectId: String,
        chapterId: String,
        chapterTitle: String,
        format: ComicFormat = ComicFormat.WEBTOON_STRIP,
        artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
        chapterNumber: Int = 1,
        readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
        strictMaxPanels: Int? = null
    ): ComicChapter {
        val jsonPayload = extractFirstJsonObject(rawText)
            ?: throw IllegalArgumentException("无法从模型输出中提取有效 JSON 对象")

        val root = try {
            lenientJson.parseToJsonElement(jsonPayload) as? JsonObject
        } catch (err: Exception) {
            throw IllegalArgumentException("漫画分镜 JSON 解析失败: ${err.message}", err)
        } ?: throw IllegalArgumentException("漫画分镜 JSON 根节点不是对象")

        val resolvedTitle = root.stringField("chapter_title", "chapterTitle", "title")
            ?.takeIf { it.isNotBlank() }
            ?: chapterTitle.trim().ifBlank { "第${chapterNumber}章" }

        val panelsArray = (root["panels"] ?: root["frames"] ?: root["storyboard"]) as? JsonArray
            ?: throw IllegalArgumentException("漫画分镜 JSON 缺少 panels 数组")

        if (strictMaxPanels != null && panelsArray.size > strictMaxPanels) {
            throw IllegalArgumentException("模型返回 ${panelsArray.size} 格，超过单次改编上限 $strictMaxPanels 格，请缩小范围或启用自动分话重试")
        }
        val effectivePanelElems = if (panelsArray.size > MAX_PARSED_LLM_PANELS) {
            java.util.logging.Logger.getLogger("ComicScriptAdapter")
                .warning("模型返回 ${panelsArray.size} 格，超过解析上限 $MAX_PARSED_LLM_PANELS 格，已温和截断保留前 $MAX_PARSED_LLM_PANELS 格")
            panelsArray.take(MAX_PARSED_LLM_PANELS)
        } else {
            panelsArray
        }
        val rawPanels = effectivePanelElems.mapIndexed { idx, elem ->
            val obj = elem as? JsonObject ?: throw IllegalArgumentException("第 ${idx + 1} 格内容无效")
            parsePanelObject(
                obj = obj,
                chapterId = chapterId,
                index = idx,
                format = format, readingDirection = readingDirection
            )
        }

        if (rawPanels.isEmpty()) {
            throw IllegalArgumentException("漫画分镜 JSON 解析后没有任何有效分格")
        }

        val pages = autoAssignPages(rawPanels, format)
        val panels = syncPanelPageIndices(varyRepeatedShots(rawPanels, format), pages)
        val hookEnding = root.stringField("hook_ending", "hookEnding", "cliffhanger").orEmpty().trim()
        return ComicChapter(
            id = chapterId,
            projectId = projectId,
            chapterNumber = chapterNumber,
            title = resolvedTitle,
            format = format,
            readingDirection = readingDirection,
            artStyle = artStyle,
            panels = panels,
            pages = pages,
            hookEnding = hookEnding
        )
    }

    private val shotNumber = Regex("""(?:[#＃]\s*\d+|第\s*\d+\s*(?:格|镜头)|(?:分镜|镜头|panel|shot)\s*#?\s*\d+)""", RegexOption.IGNORE_CASE)

    // Only newly generated scripts: never rewrite saved panels or change a paid retry's prompt.
    private fun varyRepeatedShots(panels: List<ComicPanel>, format: ComicFormat): List<ComicPanel> {
        if (format == ComicFormat.ILLUSTRATION_PAGE) return panels
        fun key(text: String) = shotNumber.replace(text, "").filter { it.isLetterOrDigit() }.lowercase()
        var repeated = 0
        return panels.mapIndexed { index, panel ->
            val previous = panels.getOrNull(index - 1)
            if (previous == null || panel.sceneName != previous.sceneName ||
                panel.characterNames != previous.characterNames || key(panel.cameraAngle) != key(previous.cameraAngle) ||
                key(panel.visualPrompt) != key(previous.visualPrompt)) {
                repeated = 0
                panel
            } else {
                repeated++
                val close = panel.cameraAngle.contains("特写") || panel.cameraAngle.contains("近景")
                panel.copy(cameraAngle = alternateFraming(panel.characterNames, repeated + if (close) 1 else 0))
            }
        }
    }

    private fun alternateFraming(characters: List<String>, offset: Int): String = when (offset % 3) {
        1 -> if (characters.isEmpty()) "低机位局部特写，聚焦已有前景细节，背景虚化"
             else "侧面近景，聚焦${characters.first()}的神态和动作，背景虚化"
        2 -> "高机位斜俯拍，主体偏置，沿对角线展示空间关系"
        else -> "平视中景，前景作框，视觉中心落在画面右侧三分线"
    }

    fun adaptChapterOffline(
        projectId: String,
        chapterId: String,
        chapterTitle: String,
        chapterText: String,
        format: ComicFormat = ComicFormat.WEBTOON_STRIP,
        artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        chapterNumber: Int = 1,
        minPanels: Int = 6,
        maxPanels: Int = 12,
        targetPanelCount: Int? = null,
        readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
        previousChapterContext: String = ""
    ): ComicChapter = buildFallbackComicChapter(
        projectId = projectId,
        chapterId = chapterId,
        chapterTitle = chapterTitle,
        chapterText = chapterText,
        format = format,
        artStyle = artStyle,
        characters = characters,
        scenes = scenes,
        chapterNumber = chapterNumber,
        minPanels = minPanels,
        maxPanels = maxPanels,
        targetPanelCount = targetPanelCount,
        readingDirection = readingDirection,
        previousChapterContext = previousChapterContext
    )

    fun buildFallbackComicChapter(
        projectId: String,
        chapterId: String,
        chapterTitle: String,
        chapterText: String,
        format: ComicFormat = ComicFormat.WEBTOON_STRIP,
        artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        chapterNumber: Int = 1,
        minPanels: Int = 6,
        maxPanels: Int = 12,
        targetPanelCount: Int? = null,
        readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
        previousChapterContext: String = ""
    ): ComicChapter {
        val clampedTarget = targetPanelCount?.takeIf { it > 0 }?.coerceIn(MIN_TARGET_PANELS, MAX_LLM_PANELS)
        val safeMin = clampedTarget ?: minPanels.coerceAtLeast(1)
        val safeMax = clampedTarget ?: maxPanels.coerceAtLeast(safeMin)
        val resolvedTitle = chapterTitle.trim().ifBlank { "第${chapterNumber}章" }
        val illustration = format == ComicFormat.ILLUSTRATION_PAGE
        val segments = segmentChapterText(chapterText, safeMin, safeMax, resolvedTitle, illustration)
        val sourceRanges = ComicSourceMap.locateParts(chapterText, segments)

        val lastBeat = segments.indexOfLast { it.isNotBlank() }
        val rawPanels = segments.mapIndexed { index, rawSegment ->
            val panelId = buildPanelId(chapterId, index)
            val hold = rawSegment.isBlank() && lastBeat >= 0
            val source = if (hold) segments[lastBeat] else rawSegment
            val matchedChars = matchCharactersInSegment(source, characters)
            val matchedScene = matchSceneInSegment(stripDialogueQuotes(source), scenes)
            val bubbles = extractBubblesFromSegment(
                segment = rawSegment,
                panelId = panelId,
                knownCharacters = characters,
                matchedCharacters = matchedChars, readingDirection = readingDirection
            )
            val visualPrompt = buildCleanVisualPrompt(
                rawSegment = if (hold && illustration) "延续上一页同一时刻，改变观察角度，保持人物和环境位置" else source,
                index = index,
                total = segments.size,
                matchedCharacters = matchedChars,
                matchedScene = matchedScene,
                chapterTitle = resolvedTitle,
                openingContinuity = if (index == 0) previousChapterContext else ""
            )
            val aspect = pickFallbackAspect(index, segments.size, format, bubbles)
            val cameraAngle = if (format == ComicFormat.ILLUSTRATION_PAGE) {
                illustrationCamera(rawSegment, index, segments.size, bubbles, matchedChars.size)
            } else if (hold) {
                alternateFraming(matchedChars.map { it.name }, index - lastBeat)
            } else pickFallbackCameraAngle(index, segments.size, bubbles)
            val safeZoneHint = if (format == ComicFormat.ILLUSTRATION_PAGE && bubbles.isNotEmpty())
                inferSafeZoneHint(bubbles) + "，避开面部、双手和关键物件" else inferSafeZoneHint(bubbles)

            ComicPanel(
                id = panelId,
                panelIndex = index,
                pageIndex = index,
                aspect = aspect,
                visualPrompt = if (illustration) "$visualPrompt 竖幅整页插画，单一场景、单一瞬间，不画分格边框。" else visualPrompt,
                safeZoneHint = safeZoneHint,
                cameraAngle = cameraAngle,
                sourceRange = sourceRanges[index],
                characterNames = matchedChars.map { it.name },
                sceneName = matchedScene?.name.orEmpty(),
                bubbles = bubbles,
                imagePath = "",
                status = ComicPanelStatus.PENDING,
                revision = 1
            )
        }

        val pages = autoAssignPages(rawPanels, format)
        val panels = syncPanelPageIndices(rawPanels, pages)
        val hookEnding = if (!illustration && lastBeat >= 0) {
            segments[lastBeat].replace(Regex("""\s+"""), " ").trim().take(60)
        } else ""
        return ComicChapter(
            id = chapterId,
            projectId = projectId,
            chapterNumber = chapterNumber,
            title = resolvedTitle,
            format = format,
            readingDirection = readingDirection,
            artStyle = artStyle,
            panels = panels,
            pages = pages,
            hookEnding = hookEnding
        )
    }

    /**
     * 将超长小说章节按段落边界拆分为多个片段：
     * - 默认单片上限 [maxChunkChars] = 12,000 字。
     * - 硬上限最多 4 片、总计不超过 48,000 字。
     */
    fun splitLongChapterText(
        chapterText: String,
        maxChunkChars: Int = DEFAULT_CHUNK_MAX_CHARS,
        failOnTruncate: Boolean = false
    ): List<String> {
        val safeMaxChunk = maxChunkChars.coerceAtLeast(1)
        val normalized = chapterText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()
        if (normalized.isEmpty()) return emptyList()

        if (failOnTruncate) {
            require(normalized.length <= MAX_TOTAL_CHUNKED_CHARS) {
                "章节正文字数(${normalized.length})超出单话上限($MAX_TOTAL_CHUNKED_CHARS)，请启用自动分话或拆分后重试"
            }
        }
        // Never feed a dangling half of a quotation to the visual prompt builder at the hard cap.
        val crossing = if (normalized.length > MAX_TOTAL_CHUNKED_CHARS) dialogueRegex.findAll(normalized)
            .takeWhile { it.range.first < MAX_TOTAL_CHUNKED_CHARS }
            .firstOrNull { it.range.last >= MAX_TOTAL_CHUNKED_CHARS } else null
        val capped = normalized.safePrefix(crossing?.range?.first ?: MAX_TOTAL_CHUNKED_CHARS)
        require(capped.isNotBlank()) { "首段对白超出漫画改编字数上限，请拆分后重试" }
        if (capped.length <= safeMaxChunk) return listOf(capped)

        val paragraphs = paragraphsOutsideDialogue(capped)

        val chunks = mutableListOf<String>()
        val current = StringBuilder()

        fun flushCurrent() {
            if (current.isNotEmpty() && chunks.size < MAX_CHAPTER_CHUNKS) {
                chunks.add(current.toString())
                current.setLength(0)
            }
        }

        for (para in paragraphs) {
            if (chunks.size >= MAX_CHAPTER_CHUNKS) break

            if (para.length > safeMaxChunk) {
                flushCurrent()
                if (chunks.size >= MAX_CHAPTER_CHUNKS) break
                var offset = 0
                while (offset < para.length && chunks.size < MAX_CHAPTER_CHUNKS) {
                    var end = (offset + safeMaxChunk).coerceAtMost(para.length)
                    if (end < para.length) {
                        val quote = dialogueRegex.findAll(para, offset).firstOrNull { end in it.range }
                        if (quote != null) {
                            require(quote.range.first != offset) { "单段对白超过 $safeMaxChunk 字，请拆分后重试" }
                            end = quote.range.first
                        }
                        if (para[end - 1].isHighSurrogate()) end = if (end == offset + 1) end + 1 else end - 1
                    }
                    chunks.add(para.substring(offset, end))
                    offset = end
                }
                continue
            }

            if (current.isEmpty()) {
                current.append(para)
            } else if (current.length + 2 + para.length <= safeMaxChunk) {
                current.append("\n\n").append(para)
            } else {
                flushCurrent()
                if (chunks.size >= MAX_CHAPTER_CHUNKS) break
                current.append(para)
            }
        }

        flushCurrent()
        if (failOnTruncate) {
            require(chunks.sumOf { part -> part.count { !it.isWhitespace() } } == normalized.count { !it.isWhitespace() }) {
                "章节超出最多 $MAX_CHAPTER_CHUNKS 段拆分上限，请启用自动分话或缩短原文后重试"
            }
        }
        return chunks
    }

    const val ULTRA_LONG_EPISODE_CHARS: Int = DEFAULT_ULTRA_LONG_EPISODE_CHARS

    // Paragraph and quote boundaries can exhaust the chunk limit before the character cap.
    fun completeChunks(text: String): List<String> {
        val chunks = splitLongChapterText(text)
        require(chunks.isNotEmpty()) { "分话正文为空" }
        require(chunks.sumOf { part -> part.count { !it.isWhitespace() } } == text.count { !it.isWhitespace() }) {
            "本话超出单话改编范围，请启用自动分话或缩短原文后重试"
        }
        return chunks
    }

    private fun normalizeChapterText(chapterText: String): String = chapterText
        .replace("\r\n", "\n")
        .replace("\r", "\n")
        .trim()

    fun legacyDraftPanelEstimate(text: String): Int {
        val dialogueCount = dialogueRegex.findAll(text).count()
        return ((dialogueCount * 0.9f + text.length / 260f).toInt()).coerceIn(6, 40)
    }

    /** Explicit totals remain chapter-wide. An automatic long chapter gets a budget per source chunk. */
    fun panelTargets(chunks: List<String>, requested: Int?): List<Int?> {
        if (chunks.isEmpty()) return emptyList()
        val total = requested?.takeIf { it > 0 }?.coerceIn(MIN_TARGET_PANELS, MAX_LLM_PANELS)
        if (total != null) return chunks.indices.map { i ->
            total / chunks.size + if (i < total % chunks.size) 1 else 0
        }
        if (chunks.size == 1) return listOf(null)
        return chunks.map { part ->
            val dialogues = dialogueRegex.findAll(part).count()
            ((part.length + 259) / 260 + dialogues / 2).coerceIn(1, MAX_LLM_PANELS)
        }
    }

    fun estimateEpisodePanelCount(text: String, targetPanelsPerEpisode: Int? = null): Int {
        targetPanelsPerEpisode?.takeIf { it > 0 }?.let { return it.coerceIn(MIN_TARGET_PANELS, MAX_LLM_PANELS) }
        // The creation preview must remain usable even when the user still needs to enable splitting.
        val chunks = if (text.length > DEFAULT_CHUNK_MAX_CHARS) try {
            splitLongChapterText(text)
        } catch (_: IllegalArgumentException) { emptyList() } else emptyList()
        return if (chunks.size > 1) panelTargets(chunks, null).filterNotNull().sum() else legacyDraftPanelEstimate(text)
    }

    private fun singleEpisodePart(
        chapterNumber: Int,
        chapterTitle: String,
        normalized: String,
        targetPanelsPerEpisode: Int?
    ): ComicEpisodeSplitPart {
        val baseTitle = chapterTitle.trim().ifBlank { "第 $chapterNumber 话" }
        return ComicEpisodeSplitPart(
            chapterNumber = chapterNumber,
            displayLabel = "第 $chapterNumber 话",
            title = baseTitle,
            text = normalized,
            startCharIndex = 0,
            endCharIndex = normalized.length,
            estimatedPanels = estimateEpisodePanelCount(normalized, targetPanelsPerEpisode),
            parentChapterNumber = chapterNumber,
            subEpisodeIndex = 1,
            subEpisodeTotal = 1,
            charRangeLabel = "全文 ${normalized.length} 字"
        )
    }

    /**
     * 统一的长章分话入口（创建页、整书计划与 Agent 共用同一套范围）：
     * 关闭自动拆分时保留整章单话；开启时按精确字符范围无损分话。
     */
    fun splitChapterIntoEpisodes(
        chapterNumber: Int,
        chapterTitle: String,
        chapterText: String,
        maxEpisodeChars: Int = ULTRA_LONG_EPISODE_CHARS,
        targetPanelsPerEpisode: Int? = null,
        splitUltraLongChapters: Boolean = true
    ): List<ComicEpisodeSplitPart> {
        val normalized = normalizeChapterText(chapterText)
        if (normalized.isEmpty()) return emptyList()
        if (!splitUltraLongChapters || normalized.length <= maxEpisodeChars.coerceAtLeast(1)) {
            return listOf(singleEpisodePart(chapterNumber, chapterTitle, normalized, targetPanelsPerEpisode))
        }
        return splitUltraLongChapterIntoEpisodes(
            chapterNumber = chapterNumber,
            chapterTitle = chapterTitle,
            chapterText = normalized,
            maxEpisodeChars = maxEpisodeChars,
            targetPanelsPerEpisode = targetPanelsPerEpisode
        )
    }

    /**
     * 超长小说章节无损自动分话：基于规范化原文做精确连续切片
     * （默认每话不超过 [maxEpisodeChars] = ULTRA_LONG_EPISODE_CHARS 字），
     * 优先在段落、句末与引号安全边界切分；每片的 [ComicEpisodeSplitPart.startCharIndex]
     * 与 [ComicEpisodeSplitPart.endCharIndex] 为 0-based 半开区间且首尾连续覆盖全文，不丢失换行。
     * 子话的 [ComicEpisodeSplitPart.chapterNumber] 保持父章号，由父章号、子话序号与稿件 ID 区分顺序。
     */
    fun splitUltraLongChapterIntoEpisodes(
        chapterNumber: Int,
        chapterTitle: String,
        chapterText: String,
        maxEpisodeChars: Int = ULTRA_LONG_EPISODE_CHARS,
        targetPanelsPerEpisode: Int? = null
    ): List<ComicEpisodeSplitPart> {
        val normalized = normalizeChapterText(chapterText)
        if (normalized.isEmpty()) return emptyList()
        val safeMax = maxEpisodeChars.coerceAtLeast(1)
        val baseTitle = chapterTitle.trim().ifBlank { "第 $chapterNumber 话" }
        if (normalized.length <= safeMax) {
            return listOf(singleEpisodePart(chapterNumber, baseTitle, normalized, targetPanelsPerEpisode))
        }

        val length = normalized.length
        val quoteRanges = dialogueRegex.findAll(normalized).map { it.range }.toList()
        val unsafeQuoteBoundary = BooleanArray(length + 1)
        quoteRanges.forEach { range ->
            // A cut at range.first is before the opening quote, and range.last + 1 is after the closing quote.
            for (pos in (range.first + 1)..range.last) {
                if (pos in unsafeQuoteBoundary.indices) unsafeQuoteBoundary[pos] = true
            }
        }
        fun splitsSurrogatePair(pos: Int): Boolean = pos in 1 until length &&
            normalized[pos - 1].isHighSurrogate() && normalized[pos].isLowSurrogate()
        fun isSafeBoundary(pos: Int): Boolean = pos in 1..length &&
            !unsafeQuoteBoundary[pos] && !splitsSurrogatePair(pos)

        val sentenceEnds = "。！？；.!?…"
        val closingQuotes = "”」』\""
        val ranges = mutableListOf<Pair<Int, Int>>()
        var start = 0
        while (start < length) {
            val hardEnd = (start + safeMax).coerceAtMost(length)
            if (hardEnd >= length) {
                ranges += start to length
                break
            }
            var cap = hardEnd
            if (splitsSurrogatePair(cap)) {
                cap = if (cap - 1 > start) cap - 1 else (cap + 1).coerceAtMost(length)
            }
            val minPreferred = start + (safeMax / 4).coerceAtLeast(1)
            var chosen = -1
            var pos = cap
            while (pos > start) {
                if (isSafeBoundary(pos)) {
                    val prev = normalized[pos - 1]
                    val isParagraph = prev == '\n'
                    val isSentenceEnd = prev in sentenceEnds || prev in closingQuotes ||
                        ((prev == '）' || prev == ')') && pos >= 2 && normalized[pos - 2] in sentenceEnds)
                    val isWhitespace = prev.isWhitespace()
                    if ((isParagraph || isSentenceEnd || isWhitespace) && pos >= minPreferred) {
                        chosen = pos
                        break
                    }
                }
                pos--
            }
            if (chosen <= start) {
                chosen = if (isSafeBoundary(cap)) {
                    cap
                } else {
                    val containingQuote = quoteRanges.firstOrNull { cap > it.first && cap <= it.last }
                    if (containingQuote != null && containingQuote.first > start &&
                        containingQuote.first >= minPreferred
                    ) {
                        containingQuote.first
                    } else {
                        cap
                    }
                }
            }
            if (chosen <= start) {
                chosen = (start + 1).coerceAtMost(length)
                if (splitsSurrogatePair(chosen) && chosen + 1 <= length) chosen++
            }
            if (chosen > length) chosen = length
            ranges += start to chosen
            start = chosen
        }

        val total = ranges.size
        return ranges.mapIndexed { idx, (partStart, partEnd) ->
            val partText = normalized.substring(partStart, partEnd)
            ComicEpisodeSplitPart(
                chapterNumber = chapterNumber,
                displayLabel = "第 $chapterNumber-${idx + 1} 话",
                title = "$baseTitle（${idx + 1}/$total）",
                text = partText,
                startCharIndex = partStart,
                endCharIndex = partEnd,
                estimatedPanels = estimateEpisodePanelCount(partText, targetPanelsPerEpisode),
                parentChapterNumber = chapterNumber,
                subEpisodeIndex = idx + 1,
                subEpisodeTotal = total,
                charRangeLabel = "第 ${partStart + 1}~$partEnd 字（共 ${partText.length} 字）"
            )
        }
    }

    /**
     * 合并分段改编后的多个子章节：
     * 拼接全部分格、重新编号 [ComicPanel.panelIndex] 与 [ComicPanel.id]（及气泡 ID），
     * 并重新执行 [autoAssignPages] 与 [syncPanelPageIndices]。
     */
    fun mergeChunkedChapters(
        baseChapter: ComicChapter,
        chunkChapters: List<ComicChapter>
    ): ComicChapter {
        if (chunkChapters.isEmpty()) return baseChapter

        val resolvedHookEnding = chunkChapters.asReversed()
            .firstOrNull { it.hookEnding.isNotBlank() }
            ?.hookEnding
            ?.trim()
            ?: baseChapter.hookEnding.trim()

        val mergedPanels = chunkChapters.flatMap { it.panels }
        if (mergedPanels.isEmpty()) {
            return baseChapter.copy(
                panels = emptyList(),
                pages = emptyList(),
                hookEnding = resolvedHookEnding
            )
        }

        val reindexedPanels = mergedPanels.mapIndexed { index, panel ->
            val newPanelId = buildPanelId(baseChapter.id, index)
            val reindexedBubbles = panel.bubbles.mapIndexed { bubbleIdx, bubble ->
                bubble.copy(id = "${newPanelId}_b${bubbleIdx + 1}")
            }
            panel.copy(
                id = newPanelId,
                panelIndex = index,
                pageIndex = index,
                bubbles = reindexedBubbles
            )
        }

        val pages = autoAssignPages(reindexedPanels, baseChapter.format)
        val syncedPanels = syncPanelPageIndices(reindexedPanels, pages)
        return baseChapter.copy(
            panels = syncedPanels,
            pages = pages,
            hookEnding = resolvedHookEnding
        )
    }

    /**
     * 校验原著章节中的中英文引号对白在漫画分格气泡中的保留覆盖率（纯 Kotlin 确定性实现）。
     */
    fun evaluateDialogueCoverage(
        chapterText: String,
        chapter: ComicChapter
    ): ComicFidelityReport {
        data class ExtractedDialogue(
            val dialogue: String,
            val speaker: String,
            val sourceSnippet: String
        )

        val novelDialogues = dialogueRegex.findAll(chapterText)
            .map { match ->
                val end = match.range.first
                val snippetStart = (match.range.first - 18).coerceAtLeast(0)
                val snippetEnd = (match.range.last + 22).coerceAtMost(chapterText.length)
                val snippet = chapterText.substring(snippetStart, snippetEnd)
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                ExtractedDialogue(
                    dialogue = match.groupValues[2].trim(),
                    speaker = namedSpeaker(chapterText.substring((end - 40).coerceAtLeast(0), end)),
                    sourceSnippet = snippet
                )
            }
            .filter { it.dialogue.isNotEmpty() }
            .toList()

        if (novelDialogues.isEmpty()) {
            return ComicFidelityReport(
                totalNovelDialogues = 0,
                coveredDialogues = 0,
                coverageRatio = 1.0f,
                missingSnippets = emptyList(),
                issues = emptyList()
            )
        }

        fun normalized(raw: String) = normalizeDialogueForMatch(raw).ifBlank { raw.trim() }
        val orderedPanels = chapter.panels.sortedBy { it.panelIndex }
        val speakers = mutableListOf<String>()
        val panelForCharOffset = mutableListOf<Pair<String, Int>>()
        val text = buildString {
            for (panel in orderedPanels) for (bubble in panel.bubbles) {
                if (bubble.type == ComicBubbleType.NARRATION || bubble.type == ComicBubbleType.SFX) continue
                val line = normalized(bubble.text)
                val speaker = bubble.speaker.trim()
                append(line)
                repeat(line.length) {
                    speakers += speaker
                    panelForCharOffset += (panel.id to panel.panelIndex)
                }
            }
        }

        var covered = 0
        val missing = mutableListOf<String>()
        val issues = mutableListOf<ComicFidelityIssue>()

        var cursor = 0
        var lastMatchedPanelIndex = 0
        for ((index, extracted) in novelDialogues.withIndex()) {
            val dialogue = extracted.dialogue
            val speaker = extracted.speaker
            val line = normalized(dialogue)
            var start = text.indexOf(line, cursor)
            while (start >= 0) {
                var owner = speaker
                val compatible = (start until start + line.length).all { i ->
                    if (owner.isBlank()) owner = speakers[i]
                    speakers[i].isBlank() || speakers[i].equals(owner, ignoreCase = true)
                }
                if (compatible) break
                start = text.indexOf(line, start + 1)
            }
            if (start >= 0) {
                cursor = start + line.length
                panelForCharOffset.getOrNull(start)?.let { (_, pIdx) -> lastMatchedPanelIndex = pIdx }
                covered++
            } else {
                val snippet = if (dialogue.length > 40) dialogue.safePrefix(40) + "…" else dialogue
                missing.add(snippet)

                // 分类诊断问题：说话人错位 / 对白倒置 / 彻底漏台词
                val afterCursorMatch = text.indexOf(line, cursor)
                val earlierMatch = if (cursor > 0) text.indexOf(line, 0) else -1
                val diagOffset = when {
                    afterCursorMatch >= 0 -> afterCursorMatch
                    earlierMatch in 0 until cursor -> earlierMatch
                    else -> -1
                }
                val matchedPanel = diagOffset.takeIf { it >= 0 }?.let { panelForCharOffset.getOrNull(it) }
                val actualSpeaker = if (diagOffset >= 0) {
                    (diagOffset until (diagOffset + line.length).coerceAtMost(speakers.size))
                        .map { speakers[it] }
                        .firstOrNull { it.isNotBlank() }
                        .orEmpty()
                } else ""

                val kind = when {
                    afterCursorMatch >= 0 && speaker.isNotBlank() && actualSpeaker.isNotBlank() &&
                        !actualSpeaker.equals(speaker, ignoreCase = true) -> ComicFidelityIssueKind.WRONG_SPEAKER
                    earlierMatch in 0 until cursor -> ComicFidelityIssueKind.OUT_OF_ORDER
                    speaker.isNotBlank() && diagOffset >= 0 && actualSpeaker.isNotBlank() &&
                        !actualSpeaker.equals(speaker, ignoreCase = true) -> ComicFidelityIssueKind.WRONG_SPEAKER
                    else -> ComicFidelityIssueKind.MISSING_DIALOGUE
                }
                issues += ComicFidelityIssue(
                    id = "fid_${index}_${line.hashCode()}",
                    kind = kind,
                    speaker = speaker,
                    dialogueText = dialogue,
                    sourceSnippet = extracted.sourceSnippet,
                    actualSpeaker = actualSpeaker,
                    matchedPanelId = matchedPanel?.first,
                    matchedPanelIndex = matchedPanel?.second,
                    suggestedInsertAfterPanelIndex = matchedPanel?.second ?: lastMatchedPanelIndex
                )
            }
        }

        return ComicFidelityReport(
            totalNovelDialogues = novelDialogues.size,
            coveredDialogues = covered,
            coverageRatio = covered.toFloat() / novelDialogues.size.toFloat(),
            missingSnippets = missing,
            issues = issues
        )
    }

    private fun normalizeDialogueForMatch(text: String): String {
        return ComicDialogueRules.normalize(text)
    }

    /**
     * 按漫画阅读格式自动分页：
     * - 条漫 (`WEBTOON_STRIP`): 每格独立流式垂直分镜单元 (`STRIP_VERTICAL`)。
     * - 页漫 (`MANGA_PAGE`): 在 `HERO_TOP_3` / `CLASSIC_4_UNEVEN` / `GRID_2X2` / `HERO_BOTTOM_3` / `DYNAMIC_5`
     *   之间智能轮换组合，确保相邻页模板不重复且尽量避免单格孤页。
     */
    fun autoAssignPages(
        panels: List<ComicPanel>,
        format: ComicFormat
    ): List<ComicPage> {
        if (panels.isEmpty()) return emptyList()

        if (format == ComicFormat.ILLUSTRATION_PAGE) {
            return panels.mapIndexed { index, panel ->
                ComicPage(index, ComicPageLayoutTemplate.FULL_PAGE, listOf(panel.id), marginScale = 1.48f)
            }
        }
        if (format == ComicFormat.WEBTOON_STRIP) {
            return panels.mapIndexed { index, panel ->
                ComicPage(
                    pageIndex = index,
                    layoutTemplate = ComicPageLayoutTemplate.STRIP_VERTICAL,
                    panelIds = listOf(panel.id)
                )
            }
        }

        val pages = mutableListOf<ComicPage>()
        var cursor = 0
        var pageIndex = 0
        var lastTemplate: ComicPageLayoutTemplate? = null

        val templateCycle = listOf(
            ComicPageLayoutTemplate.HERO_TOP_3 to 3,
            ComicPageLayoutTemplate.CLASSIC_4_UNEVEN to 4,
            ComicPageLayoutTemplate.DYNAMIC_5 to 5,
            ComicPageLayoutTemplate.GRID_2X2 to 4,
            ComicPageLayoutTemplate.HERO_BOTTOM_3 to 3
        )

        while (cursor < panels.size) {
            val remaining = panels.size - cursor
            val (template, takeCount) = chooseMangaPageTemplate(
                remaining = remaining,
                pageIndex = pageIndex,
                lastTemplate = lastTemplate,
                cycle = templateCycle
            )
            val slice = panels.subList(cursor, (cursor + takeCount).coerceAtMost(panels.size))
            pages.add(
                ComicPage(
                    pageIndex = pageIndex,
                    layoutTemplate = template,
                    panelIds = slice.map { it.id }
                )
            )
            lastTemplate = template
            cursor += slice.size
            pageIndex++
        }

        return pages
    }

    private fun syncPanelPageIndices(
        panels: List<ComicPanel>,
        pages: List<ComicPage>
    ): List<ComicPanel> {
        val pageIndexByPanelId = HashMap<String, Int>(panels.size)
        pages.forEach { page ->
            page.panelIds.forEach { panelId ->
                pageIndexByPanelId[panelId] = page.pageIndex
            }
        }
        return panels.map { panel ->
            val assignedPage = pageIndexByPanelId[panel.id] ?: panel.pageIndex
            if (assignedPage == panel.pageIndex) panel else panel.copy(pageIndex = assignedPage)
        }
    }

    private fun chooseMangaPageTemplate(
        remaining: Int,
        pageIndex: Int,
        lastTemplate: ComicPageLayoutTemplate?,
        cycle: List<Pair<ComicPageLayoutTemplate, Int>>
    ): Pair<ComicPageLayoutTemplate, Int> {
        return when (remaining) {
            1 -> ComicPageLayoutTemplate.FULL_PAGE to 1

            2 -> ComicPageLayoutTemplate.SPLIT_2 to 2

            3 -> (if (lastTemplate != ComicPageLayoutTemplate.HERO_TOP_3) {
                ComicPageLayoutTemplate.HERO_TOP_3
            } else {
                ComicPageLayoutTemplate.HERO_BOTTOM_3
            }) to 3

            4 -> (if (lastTemplate != ComicPageLayoutTemplate.CLASSIC_4_UNEVEN) {
                ComicPageLayoutTemplate.CLASSIC_4_UNEVEN
            } else {
                ComicPageLayoutTemplate.GRID_2X2
            }) to 4

            5 -> if (lastTemplate != ComicPageLayoutTemplate.DYNAMIC_5) {
                ComicPageLayoutTemplate.DYNAMIC_5 to 5
            } else {
                ComicPageLayoutTemplate.HERO_TOP_3 to 3
            }

            6 -> (if (lastTemplate != ComicPageLayoutTemplate.HERO_TOP_3) {
                ComicPageLayoutTemplate.HERO_TOP_3
            } else {
                ComicPageLayoutTemplate.HERO_BOTTOM_3
            }) to 3

            7 -> (if (lastTemplate != ComicPageLayoutTemplate.CLASSIC_4_UNEVEN) {
                ComicPageLayoutTemplate.CLASSIC_4_UNEVEN
            } else {
                ComicPageLayoutTemplate.GRID_2X2
            }) to 4

            else -> {
                for (offset in cycle.indices) {
                    val candidate = cycle[(pageIndex + offset) % cycle.size]
                    val leftover = remaining - candidate.second
                    if (candidate.first != lastTemplate && leftover != 1) {
                        return candidate
                    }
                }
                cycle[pageIndex % cycle.size]
            }
        }
    }

    internal fun extractFirstJsonObject(rawText: String): String? {
        var cleaned = rawText.trim()
        if (cleaned.isEmpty()) return null

        // 去除推理模型可能输出的 <think>...</think>
        cleaned = cleaned.replace(Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE), "").trim()

        // 如果包含 markdown 代码围栏，依次检查每个围栏内的 JSON 对象
        val fenceRegex = Regex("""```(?:json)?\s*([\s\S]*?)\s*```""", RegexOption.IGNORE_CASE)
        for (match in fenceRegex.findAll(cleaned)) {
            val fenced = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (fenced.isNotEmpty()) {
                findFirstBalancedJsonObject(fenced)?.let { return it }
            }
        }

        return findFirstBalancedJsonObject(cleaned)
    }

    private fun findFirstBalancedJsonObject(text: String): String? {
        var firstBalancedFallback: String? = null
        var searchFrom = 0
        while (searchFrom < text.length) {
            val start = text.indexOf('{', searchFrom)
            if (start < 0) break

            var depth = 0
            var inString = false
            var escaped = false
            var matchedEnd = -1
            for (i in start until text.length) {
                val ch = text[i]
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
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            matchedEnd = i
                            break
                        }
                    }
                }
            }
            if (matchedEnd >= 0) {
                val candidate = text.substring(start, matchedEnd + 1)
                if (runCatching { lenientJson.parseToJsonElement(candidate) is JsonObject }.getOrDefault(false)) {
                    return candidate
                }
                if (firstBalancedFallback == null) {
                    firstBalancedFallback = candidate
                }
                searchFrom = matchedEnd + 1
            } else {
                searchFrom = start + 1
            }
        }
        return firstBalancedFallback
    }

    private fun parsePanelObject(
        obj: JsonObject,
        chapterId: String,
        index: Int,
        format: ComicFormat,
        readingDirection: ComicReadingDirection
    ): ComicPanel {
        val panelId = buildPanelId(chapterId, index)
        val rawAspect = obj.stringField("aspect", "aspect_ratio", "aspectRatio")
        val aspect = parsePanelAspect(rawAspect, format)
        val cameraAngle = obj.stringField("camera_angle", "cameraAngle", "camera")
            ?.takeIf { it.isNotBlank() }
            ?: "中景平拍"
        val rawVisualPrompt = obj.stringField("visual_prompt", "visualPrompt", "prompt", "description")
            .orEmpty()
            .trim()
        val scene = obj.stringField("scene", "scene_name", "sceneName", "location").orEmpty().trim()
        val characters = parseStringList(obj["characters"] ?: obj["character_names"] ?: obj["characterNames"])
        val bubbles = parseBubbles(obj["bubbles"] ?: obj["dialogues"], panelId, readingDirection, format)
        val safeZoneHint = obj.stringField("safe_zone_hint", "safeZoneHint", "safe_zone")
            ?.takeIf { it.isNotBlank() }
            ?: inferSafeZoneHint(bubbles)

        val visualPrompt = rawVisualPrompt.ifBlank {
            buildString {
                if (scene.isNotEmpty()) append("场景：$scene，")
                if (characters.isNotEmpty()) append("出镜角色：${characters.joinToString("、")}，")
                append("$cameraAngle，电影级漫画构图，纯画面无文字")
            }
        }

        val lightingKey = parseLightingKey(obj.stringField("lighting_key", "lightingKey", "tone_key"))
        val accentColorHint = obj.stringField("accent_color_hint", "accentColorHint", "accent_color")
            .orEmpty().trim().takeIf { !it.equals("none", ignoreCase = true) }.orEmpty()
        val gutterTransition = obj.stringField("gutter_transition", "gutterTransition")
            ?.trim()?.uppercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { WebtoonGutterTransition.valueOf(it) }.getOrNull() }
        val gutterHeightMultiplier = ((obj["gutter_height_multiplier"] ?: obj["gutterHeightMultiplier"]) as? JsonPrimitive)
            ?.contentOrNull?.toFloatOrNull()
            ?.takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(0.25f, 5.0f) ?: 1.0f
        val compositeLayout = obj.stringField("composite_layout", "compositeLayout")
            ?.trim()?.uppercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { WebtoonCompositeLayout.valueOf(it) }.getOrNull() }
        val insetFocusPrompt = obj.stringField("inset_focus_prompt", "insetFocusPrompt").orEmpty().trim()
        val actionBeat = obj.stringField("action_beat", "actionBeat")
            ?.trim()?.uppercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { WebtoonActionBeat.valueOf(it) }.getOrNull() }
            ?: WebtoonActionBeat.NONE
        val eyeLine = obj.stringField("eye_line", "eyeLine")
            ?.trim()?.uppercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { WebtoonEyeLine.valueOf(it) }.getOrNull() }
            ?: WebtoonEyeLine.NONE
        val poseTemplateTag = obj.stringField("pose_template_tag", "poseTemplateTag").orEmpty().trim()
        val modelOverride = obj.stringField("model_override", "modelOverride").orEmpty().trim()
        val secondaryCropFocusX = ((obj["secondary_crop_focus_x"] ?: obj["secondaryCropFocusX"]) as? JsonPrimitive)
            ?.contentOrNull?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f
        val secondaryCropFocusY = ((obj["secondary_crop_focus_y"] ?: obj["secondaryCropFocusY"]) as? JsonPrimitive)
            ?.contentOrNull?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f
        val compositeSecondaryRatio = ((obj["composite_secondary_ratio"] ?: obj["compositeSecondaryRatio"]) as? JsonPrimitive)
            ?.contentOrNull?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.20f, 0.55f) ?: 0.36f
        val compositeDiagonalAngleOffset = ((obj["composite_diagonal_angle_offset"] ?: obj["compositeDiagonalAngleOffset"]) as? JsonPrimitive)
            ?.contentOrNull?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-0.25f, 0.25f) ?: 0.08f

        val rawCharWardrobeObj = (obj["character_wardrobe_states"] ?: obj["characterWardrobeStates"]) as? JsonObject
        val charWardrobeStates = rawCharWardrobeObj?.entries?.mapNotNull { (k, v) ->
            val name = k.trim()
            val state = (v as? JsonPrimitive)?.contentOrNull?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (name.isEmpty() || state.isEmpty()) null else name to state
        }?.toMap().orEmpty()
        val director = ComicDirectorSnapshot(
            shotAngle = obj.stringField("shot_angle", "shotAngle").orEmpty().trim().uppercase(Locale.ROOT),
            panelRhythm = obj.stringField("panel_rhythm", "panelRhythm").orEmpty().trim().uppercase(Locale.ROOT),
            lightingPreset = obj.stringField("lighting_preset", "lightingPreset").orEmpty().trim().uppercase(Locale.ROOT),
            twoShotStaging = obj.stringField("two_shot_staging", "twoShotStaging").orEmpty().trim().uppercase(Locale.ROOT),
            dominantCharacterName = obj.stringField("dominant_character", "dominantCharacter", "dominantCharacterId").orEmpty().trim(),
            spatialAnchor = obj.stringField("spatial_anchor", "spatialAnchor").orEmpty().trim().uppercase(Locale.ROOT),
            heightContrast = obj.stringField("height_contrast", "heightContrast").orEmpty().trim().uppercase(Locale.ROOT),
            wardrobeState = obj.stringField("wardrobe_state", "wardrobeState").orEmpty().trim().uppercase(Locale.ROOT),
            characterWardrobeStates = charWardrobeStates,
            microExpression = obj.stringField("micro_expression", "microExpression").orEmpty().trim().uppercase(Locale.ROOT),
            detailInsertFocus = obj.stringField("detail_insert_focus", "detailInsertFocus").orEmpty().trim().uppercase(Locale.ROOT),
            triadLayering = obj.stringField("triad_layering", "triadLayering").orEmpty().trim().uppercase(Locale.ROOT),
            povMode = obj.stringField("pov_mode", "povMode").orEmpty().trim().uppercase(Locale.ROOT),
            bubbleStyle = obj.stringField("bubble_style", "bubbleStyle").orEmpty().trim().uppercase(Locale.ROOT),
            innerMonologue = obj.stringField("inner_monologue", "innerMonologue").orEmpty().trim(),
            sfxText = obj.stringField("sfx_text", "sfxText").orEmpty().trim()
        ).takeIf { it.hasAnyDirective() }

        val effectiveBubbles = buildList {
            val styleToken = director?.bubbleStyle.orEmpty()
            var styledFirst = false
            bubbles.forEach { b ->
                if (!styledFirst && styleToken.isNotEmpty() && b.type == ComicBubbleType.SPEECH) {
                    styledFirst = true
                    val styled = when {
                        styleToken.contains("WHISPER") || styleToken.contains("BREATH") ->
                            b.copy(type = ComicBubbleType.WHISPER)
                        styleToken.contains("SHOUT") || styleToken.contains("SPIK") ->
                            b.copy(type = ComicBubbleType.SHOUT)
                        styleToken.contains("THOUGHT") || styleToken.contains("CLOUD") ->
                            b.copy(type = ComicBubbleType.THOUGHT)
                        styleToken.contains("NARRAT") || styleToken.contains("BOX") ->
                            b.copy(type = ComicBubbleType.NARRATION)
                        styleToken.contains("GUTTER_ABOVE") ->
                            b.copy(placementZone = ComicBubblePlacementZone.GUTTER_ABOVE, anchor = ComicBubbleAnchor.GUTTER_TOP)
                        styleToken.contains("GUTTER_BELOW") || styleToken.contains("GUTTER") ->
                            b.copy(placementZone = ComicBubblePlacementZone.GUTTER_BELOW, anchor = ComicBubbleAnchor.GUTTER_BOTTOM)
                        else -> b
                    }
                    add(styled)
                } else {
                    add(b)
                }
            }
            val mono = director?.innerMonologue.orEmpty().trim()
            if (mono.isNotEmpty() && none { it.text.trim().equals(mono, ignoreCase = true) }) {
                add(
                    ComicSpeechBubble(
                        id = "${panelId}_b_mono",
                        speaker = director?.dominantCharacterName.orEmpty(),
                        text = mono,
                        type = ComicBubbleType.THOUGHT,
                        anchor = ComicBubbleAnchor.TOP_LEFT,
                        placementZone = ComicBubblePlacementZone.IN_PANEL
                    )
                )
            }
            val sfx = director?.sfxText.orEmpty().trim()
            if (sfx.isNotEmpty() && none { it.type == ComicBubbleType.SFX && it.text.trim().equals(sfx, ignoreCase = true) }) {
                add(
                    ComicSpeechBubble(
                        id = "${panelId}_b_sfx",
                        speaker = "",
                        text = sfx,
                        type = ComicBubbleType.SFX,
                        anchor = ComicBubbleAnchor.BOTTOM_RIGHT,
                        placementZone = ComicBubblePlacementZone.IN_PANEL
                    )
                )
            }
        }

        return ComicPanel(
            id = panelId,
            panelIndex = index,
            pageIndex = index,
            aspect = aspect,
            visualPrompt = visualPrompt,
            safeZoneHint = safeZoneHint,
            cameraAngle = cameraAngle,
            characterNames = characters,
            sceneName = scene,
            bubbles = effectiveBubbles,
            imagePath = "",
            status = ComicPanelStatus.PENDING,
            revision = 1,
            lightingKey = lightingKey,
            accentColorHint = accentColorHint,
            gutterTransition = gutterTransition,
            gutterHeightMultiplier = gutterHeightMultiplier,
            compositeLayout = compositeLayout,
            insetFocusPrompt = insetFocusPrompt,
            secondaryCropFocusX = secondaryCropFocusX,
            secondaryCropFocusY = secondaryCropFocusY,
            compositeSecondaryRatio = compositeSecondaryRatio,
            compositeDiagonalAngleOffset = compositeDiagonalAngleOffset,
            actionBeat = actionBeat,
            eyeLine = eyeLine,
            poseTemplateTag = poseTemplateTag,
            director = director,
            modelOverride = modelOverride
        )
    }

    private fun parseLightingKey(raw: String?): ComicLightingKey? {
        val norm = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_').orEmpty()
        if (norm.isEmpty()) return null
        ComicLightingKey.entries.firstOrNull { it.name == norm }?.let { return it }
        return when {
            norm.contains("HIGH") || norm.contains("BRIGHT") || norm.contains("高调") || norm.contains("留白") -> ComicLightingKey.HIGH_KEY
            norm.contains("LOW") || norm.contains("DARK") || norm.contains("SILHOUETTE") || norm.contains("暗调") || norm.contains("剪影") -> ComicLightingKey.LOW_KEY_SILHOUETTE
            norm.contains("MID") || norm.contains("BALANCED") || norm.contains("均衡") || norm.contains("灰阶") -> ComicLightingKey.MID
            else -> null
        }
    }

    private fun parseBubbles(element: JsonElement?, panelId: String, readingDirection: ComicReadingDirection, format: ComicFormat): List<ComicSpeechBubble> {
        if (element == null || element is kotlinx.serialization.json.JsonNull) return emptyList()
        val arr = element as? JsonArray ?: throw IllegalArgumentException("气泡必须是数组")
        val bubbles = arr.mapIndexedNotNull { idx, item ->
            val obj = item as? JsonObject ?: throw IllegalArgumentException("第 ${idx + 1} 个气泡无效")
            val rawText = obj.stringField("text", "content", "dialogue", "line").orEmpty().trim()
            if (rawText.isEmpty()) return@mapIndexedNotNull null
            val text = rawText
            val speaker = obj.stringField("speaker", "character", "name").orEmpty().trim()
            val type = parseBubbleType(obj.stringField("type", "bubble_type", "bubbleType"))
            val anchor = parseBubbleAnchor(obj.stringField("anchor", "position", "placement"), idx, readingDirection)
            val placementZone = parseBubblePlacementZone(
                obj.stringField("placement_zone", "placementZone"),
                anchor
            )
            val targetSubPanel = when (obj.stringField("target_sub_panel", "targetSubPanel")?.trim()?.uppercase(Locale.ROOT)) {
                "SECONDARY", "INSET", "SUB", "副格", "插格" -> ComicBubbleSubPanel.SECONDARY
                else -> ComicBubbleSubPanel.PRIMARY
            }
            fun coordinate(key: String, default: Float) =
                (obj[key] as? JsonPrimitive)?.content?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: default
            ComicSpeechBubble(
                id = "${panelId}_b${idx + 1}",
                speaker = speaker,
                text = text,
                type = type,
                anchor = anchor,
                normalizedX = coordinate("normalized_x", anchor.defaultX.coerceIn(0f, 1f)),
                normalizedY = coordinate("normalized_y", anchor.defaultY.coerceIn(0f, 1f)),
                placementZone = placementZone,
                targetSubPanel = targetSubPanel
            )
        }
        require(format == ComicFormat.ILLUSTRATION_PAGE || bubbles.size <= MAX_LLM_BUBBLES_PER_PANEL) {
            "单格返回 ${bubbles.size} 个气泡，超过 $MAX_LLM_BUBBLES_PER_PANEL 个上限，请增加分格后重试"
        }
        return bubbles
    }

    fun parsePanelAspect(raw: String?, format: ComicFormat): ComicPanelAspect {
        val defaultAspect = if (format == ComicFormat.ILLUSTRATION_PAGE) {
            ComicPanelAspect.PORTRAIT_2_3
        } else if (format == ComicFormat.WEBTOON_STRIP) {
            ComicPanelAspect.PORTRAIT_3_4
        } else {
            ComicPanelAspect.STANDARD_4_3
        }
        val normalized = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_').orEmpty()
        if (normalized.isEmpty()) return defaultAspect

        ComicPanelAspect.entries.firstOrNull { it.name == normalized }?.let { return it }

        return when {
            normalized.contains("9_21") || normalized.contains("9:21") -> ComicPanelAspect.TALL_9_21
            normalized.contains("1_2") || normalized.contains("1:2") -> ComicPanelAspect.TALL_1_2
            normalized.contains("4_5") || normalized.contains("4:5") -> ComicPanelAspect.PORTRAIT_4_5
            normalized.contains("21_9") || normalized.contains("21:9") || normalized.contains("ULTRAWIDE") ->
                ComicPanelAspect.ULTRAWIDE_21_9
            normalized.contains("16_9") || normalized.contains("16:9") || normalized.contains("WIDE") || normalized.contains("LANDSCAPE") ->
                ComicPanelAspect.WIDE_16_9
            normalized.contains("4_3") || normalized.contains("4:3") || normalized.contains("STANDARD") ->
                ComicPanelAspect.STANDARD_4_3
            normalized.contains("1_1") || normalized.contains("1:1") || normalized.contains("SQUARE") ->
                ComicPanelAspect.SQUARE_1_1
            normalized == "2:3" || normalized == "2_3" -> ComicPanelAspect.PORTRAIT_2_3
            normalized.contains("3_4") || normalized.contains("3:4") || normalized.contains("PORTRAIT") ->
                ComicPanelAspect.PORTRAIT_3_4
            normalized.contains("9_16") || normalized.contains("9:16") || normalized.contains("TALL") || normalized.contains("VERTICAL") ->
                ComicPanelAspect.TALL_9_16
            else -> defaultAspect
        }
    }

    internal fun parseBubbleType(raw: String?): ComicBubbleType {
        val normalized = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_').orEmpty()
        if (normalized.isEmpty()) return ComicBubbleType.SPEECH

        ComicBubbleType.entries.firstOrNull { it.name == normalized }?.let { return it }

        return when {
            normalized.contains("SHOUT") || normalized.contains("YELL") || normalized.contains("SCREAM") ||
                normalized.contains("喊") || normalized.contains("吼") || normalized.contains("尖叫") ->
                ComicBubbleType.SHOUT
            normalized.contains("THOUGHT") || normalized.contains("INNER") || normalized.contains("MONOLOGUE") ||
                normalized.contains("心理") || normalized.contains("内心") ->
                ComicBubbleType.THOUGHT
            normalized.contains("WHISPER") || normalized.contains("MURMUR") ||
                normalized.contains("低语") || normalized.contains("耳语") || normalized.contains("轻声") ||
                normalized.contains("悄声") -> ComicBubbleType.WHISPER
            normalized.contains("NARRAT") || normalized.contains("CAPTION") || normalized.contains("旁白") ->
                ComicBubbleType.NARRATION
            normalized.contains("SFX") || normalized.contains("SOUND") || normalized.contains("拟声") ||
                normalized.contains("音效") ->
                ComicBubbleType.SFX
            else -> ComicBubbleType.SPEECH
        }
    }

    internal fun parseBubbleAnchor(raw: String?, bubbleIndex: Int = 0,
                                   readingDirection: ComicReadingDirection = ComicReadingDirection.LTR): ComicBubbleAnchor {
        val fallback = when ((if (readingDirection == ComicReadingDirection.RTL) bubbleIndex xor 1 else bubbleIndex) % 4) {
            0 -> ComicBubbleAnchor.TOP_LEFT
            1 -> ComicBubbleAnchor.TOP_RIGHT
            2 -> ComicBubbleAnchor.BOTTOM_LEFT
            else -> ComicBubbleAnchor.BOTTOM_RIGHT
        }
        val normalized = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_').orEmpty()
        if (normalized.isEmpty()) return fallback

        ComicBubbleAnchor.entries.firstOrNull { it.name == normalized }?.let { return it }

        return when {
            normalized == "TL" || normalized.contains("左上") -> ComicBubbleAnchor.TOP_LEFT
            normalized == "TC" || normalized == "TOP" || normalized.contains("中上") || normalized.contains("正上") || normalized.contains("顶部") ->
                ComicBubbleAnchor.TOP_CENTER
            normalized == "TR" || normalized.contains("右上") -> ComicBubbleAnchor.TOP_RIGHT
            normalized == "BL" || normalized.contains("左下") -> ComicBubbleAnchor.BOTTOM_LEFT
            normalized == "BC" || normalized == "BOTTOM" || normalized.contains("中下") || normalized.contains("正下") || normalized.contains("底部") ->
                ComicBubbleAnchor.BOTTOM_CENTER
            normalized == "BR" || normalized.contains("右下") -> ComicBubbleAnchor.BOTTOM_RIGHT
            normalized.contains("GUTTER_TOP") || normalized.contains("上留白") -> ComicBubbleAnchor.GUTTER_TOP
            normalized.contains("GUTTER_BOTTOM") || normalized.contains("下留白") -> ComicBubbleAnchor.GUTTER_BOTTOM
            normalized.contains("OVERLAP_TOP") || normalized.contains("跨上") -> ComicBubbleAnchor.BORDER_OVERLAP_TOP
            normalized.contains("OVERLAP_BOTTOM") || normalized.contains("跨下") -> ComicBubbleAnchor.BORDER_OVERLAP_BOTTOM
            normalized.contains("CUSTOM") || normalized.contains("自定义") -> ComicBubbleAnchor.CUSTOM
            else -> fallback
        }
    }

    private fun parseBubblePlacementZone(raw: String?, anchor: ComicBubbleAnchor): ComicBubblePlacementZone {
        val norm = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_').orEmpty()
        ComicBubblePlacementZone.entries.firstOrNull { it.name == norm }?.let { return it }
        return when {
            norm.contains("GUTTER_ABOVE") || norm.contains("上留白") -> ComicBubblePlacementZone.GUTTER_ABOVE
            norm.contains("GUTTER_BELOW") || norm.contains("下留白") -> ComicBubblePlacementZone.GUTTER_BELOW
            norm.contains("STRADDLE_TOP") || norm.contains("跨上") -> ComicBubblePlacementZone.STRADDLE_TOP
            norm.contains("STRADDLE_BOTTOM") || norm.contains("跨下") -> ComicBubblePlacementZone.STRADDLE_BOTTOM
            anchor == ComicBubbleAnchor.GUTTER_TOP -> ComicBubblePlacementZone.GUTTER_ABOVE
            anchor == ComicBubbleAnchor.GUTTER_BOTTOM -> ComicBubblePlacementZone.GUTTER_BELOW
            anchor == ComicBubbleAnchor.BORDER_OVERLAP_TOP -> ComicBubblePlacementZone.STRADDLE_TOP
            anchor == ComicBubbleAnchor.BORDER_OVERLAP_BOTTOM -> ComicBubblePlacementZone.STRADDLE_BOTTOM
            else -> ComicBubblePlacementZone.IN_PANEL
        }
    }

    private fun segmentChapterText(
        chapterText: String,
        minPanels: Int,
        maxPanels: Int,
        chapterTitle: String,
        illustration: Boolean
    ): List<String> {
        val normalized = chapterText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()

        if (normalized.isEmpty()) {
            if (illustration) return List(minPanels) { "$chapterTitle，围绕标题设计第${it + 1}页独立插画" }
            val beats = listOf(
                "$chapterTitle 开场全景，镜头缓慢推进氛围空间",
                "主角现身于画面中央，神情凝重观察四周",
                "细节特写，关键线索在光影中浮现",
                "冲突骤起，画面张力瞬间拉满",
                "情绪对峙近景，角色眼神坚定",
                "章末悬念定格，暗流涌动"
            )
            return List(minPanels) { i -> beats[i % beats.size] }
        }

        val paragraphs = paragraphsOutsideDialogue(normalized)
        // For illustrated pages prefer complete action beats, even in a single long paragraph.
        val beats = if (illustration) paragraphs.flatMap { splitSentencesRespectingQuotes(it) } else paragraphs
        val chunks = if (illustration && beats.size > maxPanels * 3) {
            // Bound the pairwise merge work on long dialogue-heavy chapters.
            beats.chunked((beats.size - 1) / (maxPanels * 3) + 1).map { it.joinToString(" ") }.toMutableList()
        } else beats.toMutableList()

        while (chunks.size < minPanels) {
            val longestIdx = chunks.indices.maxByOrNull { chunks[it].length } ?: break
            val longest = chunks[longestIdx]
            val splitParts = splitSentencesRespectingQuotes(longest)
            if (splitParts.size > 1) {
                chunks.removeAt(longestIdx)
                chunks.addAll(longestIdx, splitParts)
            } else {
                val clauseParts = splitSentencesRespectingQuotes(longest, clauses = true)
                if (clauseParts.size > 1) {
                    val mid = clauseParts.size / 2
                    val left = clauseParts.subList(0, mid).joinToString("")
                    val right = clauseParts.subList(mid, clauseParts.size).joinToString("")
                    chunks.removeAt(longestIdx)
                    chunks.add(longestIdx, right)
                    chunks.add(longestIdx, left)
                } else {
                    break
                }
            }
        }

        while (chunks.size > maxPanels) {
            var bestPairIdx = 0
            var bestCombinedLen = Int.MAX_VALUE
            for (i in 0 until chunks.size - 1) {
                val incoming = chunks[i + 1]
                val transition = illustration && (incoming.startsWith("次日") || incoming.startsWith("翌日") ||
                    incoming.startsWith("与此同时") || incoming.startsWith("另一边") || incoming.startsWith("突然"))
                val combinedLen = chunks[i].length + incoming.length + if (transition) normalized.length else 0
                if (combinedLen < bestCombinedLen) {
                    bestCombinedLen = combinedLen
                    bestPairIdx = i
                }
            }
            val merged = "${chunks[bestPairIdx]} ${chunks[bestPairIdx + 1]}"
            chunks[bestPairIdx] = merged
            chunks.removeAt(bestPairIdx + 1)
        }

        // 空段只延续结尾的画面，不把导演指令或开场原文当作新旁白。
        while (chunks.size < minPanels) chunks += ""

        return chunks
    }

    private fun splitSentencesRespectingQuotes(text: String, clauses: Boolean = false): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inDoubleQuote = false
        var cnQuoteDepth = 0
        val unmatchedAsciiQuoteIdx = if (text.count { it == '"' } % 2 != 0) text.lastIndexOf('"') else -1

        for (i in text.indices) {
            val ch = text[i]
            current.append(ch)
            when (ch) {
                '“', '「', '『' -> cnQuoteDepth++
                '”', '」', '』' -> if (cnQuoteDepth > 0) cnQuoteDepth--
                '"' -> if (i != unmatchedAsciiQuoteIdx) inDoubleQuote = !inDoubleQuote
                '\n' -> inDoubleQuote = false
            }
            val outsideQuotes = !inDoubleQuote && cnQuoteDepth == 0
            if (outsideQuotes && (ch in "。！？!?…”」』\"" || (clauses && ch in "，；,;"))) {
                val next = text.getOrNull(i + 1)
                if (next == null || next !in charArrayOf('”', '」', '』', '"', '！', '？', '!', '?', '…')) {
                    val piece = current.toString().trim()
                    if (piece.isNotEmpty()) {
                        result.add(piece)
                    }
                    current.setLength(0)
                }
            }
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) {
            result.add(tail)
        }
        return result
    }

    private fun extractBubblesFromSegment(
        segment: String,
        panelId: String,
        knownCharacters: List<CharacterAsset>,
        matchedCharacters: List<CharacterAsset>,
        readingDirection: ComicReadingDirection
    ): List<ComicSpeechBubble> {
        val bubbles = mutableListOf<ComicSpeechBubble>()
        val matches = dialogueRegex.findAll(segment).toList()

        matches.forEachIndexed { idx, match ->
            val dialogueText = match.groupValues[2].trim()
            if (dialogueText.isEmpty()) return@forEachIndexed
            val previousEnd = if (idx == 0) 0 else matches[idx - 1].range.last + 1
            val prefix = segment.substring(maxOf(previousEnd, match.range.first - 40), match.range.first)
            val speaker = inferSpeaker(prefix, knownCharacters, matchedCharacters)
            val type = when {
                thoughtCueRegex.containsMatchIn(prefix) -> ComicBubbleType.THOUGHT
                dialogueText.endsWith("！") || dialogueText.endsWith("!") || shoutCueRegex.containsMatchIn(prefix) ->
                    ComicBubbleType.SHOUT
                whisperCueRegex.containsMatchIn(prefix) -> ComicBubbleType.WHISPER
                else -> ComicBubbleType.SPEECH
            }
            val anchor = parseBubbleAnchor(null, idx, readingDirection)
            bubbles.add(
                ComicSpeechBubble(
                    id = "${panelId}_b${bubbles.size + 1}",
                    speaker = speaker,
                    text = dialogueText,
                    type = type,
                    anchor = anchor
                )
            )
        }

        val narrativeOnly = stripDialogueQuotes(segment)
        if (narrativeOnly.length >= 6 && bubbles.size < 2) {
            val caption = narrativeOnly.safePrefix(MAX_NARRATION_CHARS).let {
                if (narrativeOnly.length > MAX_NARRATION_CHARS) "$it…" else it
            }
            bubbles.add(
                ComicSpeechBubble(
                    id = "${panelId}_b${bubbles.size + 1}",
                    speaker = "",
                    text = caption,
                    type = ComicBubbleType.NARRATION,
                    anchor = if (bubbles.isEmpty()) ComicBubbleAnchor.TOP_CENTER else parseBubbleAnchor(null, 3, readingDirection)
                )
            )
        }

        val sfxMatch = sfxCueRegex.find(narrativeOnly)
        if (sfxMatch != null && bubbles.size < 2) {
            bubbles.add(
                ComicSpeechBubble(
                    id = "${panelId}_b${bubbles.size + 1}",
                    speaker = "",
                    text = "${sfxMatch.value}！",
                    type = ComicBubbleType.SFX,
                    anchor = parseBubbleAnchor(null, 2, readingDirection)
                )
            )
        }

        return bubbles
    }

    private fun inferSpeaker(
        prefix: String,
        knownCharacters: List<CharacterAsset>,
        matchedCharacters: List<CharacterAsset>
    ): String {
        val trimmed = prefix.trim()
        val pool = (knownCharacters + matchedCharacters).distinctBy { it.id }
        namedSpeaker(trimmed).takeIf { it.isNotBlank() }?.let { explicit ->
            return CharacterNameMatcher.resolveByCanonicalOrUniqueAlias(explicit, pool)?.name ?: explicit
        }
        val knownMatch = CharacterNameMatcher.findLastMatchedCharacter(trimmed, pool)?.name
        if (!knownMatch.isNullOrBlank()) return knownMatch

        return matchedCharacters.firstOrNull()?.name.orEmpty()
    }

    private fun stripDialogueQuotes(segment: String): String {
        return dialogueRegex.replace(segment, " ")
            .replace(Regex("""[“”「」『』"]"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trim('，', '。', '：', ':', ';', '；', ',')
    }

    private fun buildCleanVisualPrompt(
        rawSegment: String,
        index: Int,
        total: Int,
        matchedCharacters: List<CharacterAsset>,
        matchedScene: SceneAsset?,
        chapterTitle: String,
        openingContinuity: String = ""
    ): String {
        val visualAction = stripDialogueQuotes(rawSegment).safePrefix(120)
        val cleanContinuity = openingContinuity
            .replace(Regex("""[“”「」『』"]"""), "")
            .trim()
            .safePrefix(80)
        return buildString {
            if (cleanContinuity.isNotEmpty()) {
                append("承接前文状态：$cleanContinuity。")
            }
            if (matchedScene != null) {
                append("场景：${matchedScene.name}")
                if (matchedScene.environmentPrompt.isNotBlank()) {
                    append("（${matchedScene.environmentPrompt.trim().safePrefix(60)}）")
                }
                if (matchedScene.lightingStyle.isNotBlank()) {
                    append("，光影：${matchedScene.lightingStyle.trim().safePrefix(40)}")
                }
                append("。")
            }
            if (matchedCharacters.isNotEmpty()) {
                val charDesc = matchedCharacters.take(2).joinToString("；") { c ->
                    buildString {
                        append(c.name.trim())
                        if (c.appearancePrompt.isNotBlank()) append("，${c.appearancePrompt.trim().safePrefix(40)}")
                        if (c.wardrobePrompt.isNotBlank()) append("，身穿${c.wardrobePrompt.trim().safePrefix(35)}")
                    }
                }
                append("角色：$charDesc。")
            }
            if (visualAction.isNotEmpty()) {
                append("画面动作与氛围：$visualAction。")
            } else {
                append("画面动作与氛围：围绕《$chapterTitle》第${index + 1}/${total}格的戏剧性表情与肢体张力。")
            }
            append("高表现力漫画分镜构图，纯画面无文字、无对白气泡、无水印。")
        }
    }

    private fun containsAssetName(text: String, name: String): Boolean =
        CharacterNameMatcher.containsBoundarySafe(text, name, ignoreCase = true)

    private fun matchCharactersInSegment(
        segment: String,
        characters: List<CharacterAsset>
    ): List<CharacterAsset> {
        if (characters.isEmpty()) return emptyList()
        val target = CharacterNameMatcher.visibleContext(stripDialogueQuotes(segment), "")
        return CharacterNameMatcher.matchCharactersInText(target, characters, minLength = 1, ignoreCase = true)
    }

    private fun matchSceneInSegment(
        segment: String,
        scenes: List<SceneAsset>
    ): SceneAsset? {
        if (scenes.isEmpty()) return null
        return scenes.firstOrNull { s ->
            val name = s.name.trim()
            name.isNotEmpty() && containsAssetName(segment, name)
        }
    }

    private fun pickFallbackAspect(
        index: Int,
        total: Int,
        format: ComicFormat,
        bubbles: List<ComicSpeechBubble>
    ): ComicPanelAspect {
        if (format == ComicFormat.ILLUSTRATION_PAGE) return ComicPanelAspect.PORTRAIT_2_3
        if (index == 0) {
            return if (format == ComicFormat.WEBTOON_STRIP) ComicPanelAspect.TALL_9_16 else ComicPanelAspect.WIDE_16_9
        }
        if (index == total - 1) {
            return if (format == ComicFormat.WEBTOON_STRIP) ComicPanelAspect.TALL_9_16 else ComicPanelAspect.ULTRAWIDE_21_9
        }
        val hasShout = bubbles.any { it.type == ComicBubbleType.SHOUT }
        if (hasShout) {
            return if (format == ComicFormat.WEBTOON_STRIP) ComicPanelAspect.TALL_9_16 else ComicPanelAspect.ULTRAWIDE_21_9
        }
        return if (format == ComicFormat.WEBTOON_STRIP) {
            when (index % 4) {
                0 -> ComicPanelAspect.PORTRAIT_4_5
                1 -> ComicPanelAspect.TALL_9_16
                2 -> ComicPanelAspect.TALL_1_2
                else -> ComicPanelAspect.PORTRAIT_3_4
            }
        } else {
            when (index % 3) {
                0 -> ComicPanelAspect.WIDE_16_9
                1 -> ComicPanelAspect.STANDARD_4_3
                else -> ComicPanelAspect.SQUARE_1_1
            }
        }
    }

    private fun illustrationCamera(segment: String, index: Int, total: Int,
                                   bubbles: List<ComicSpeechBubble>, castSize: Int): String {
        val action = stripDialogueQuotes(segment)
        return when {
            total == 1 -> "竖幅中景，单一叙事瞬间"
            index == 0 -> "竖幅远景，建立环境和人物站位"
            bubbles.any { it.type == ComicBubbleType.THOUGHT } -> "面部近景，捕捉神态变化"
            Regex("推开|拔出|举起|跃起|冲向|挥动|转身|伸手").containsMatchIn(action) -> "动态中景，定格关键动作和手部细节"
            bubbles.any { it.type == ComicBubbleType.SPEECH || it.type == ComicBubbleType.SHOUT } ->
                if (castSize > 1 && index % 2 == 1) "过肩中景，保持对话视线方向" else "人物近景，捕捉说话时的表情"
            index == total - 1 -> "收束镜头，呈现原文结尾的状态"
            index % 2 == 0 -> "竖幅全景，交代空间关系"
            else -> "中近景，突出叙事焦点"
        }
    }

    private fun pickFallbackCameraAngle(
        index: Int,
        total: Int,
        bubbles: List<ComicSpeechBubble>
    ): String {
        if (index == 0) return "广角定场全景"
        if (index == total - 1) return "悬念推近特写"
        if (bubbles.any { it.type == ComicBubbleType.SHOUT }) return "低角度仰拍冲击近景"
        if (bubbles.any { it.type == ComicBubbleType.THOUGHT }) return "眼神局部特写"
        return when (index % 4) {
            0 -> "中景人物互动"
            1 -> "过肩对话镜头"
            2 -> "动态斜角中近景"
            else -> "俯拍空间调度"
        }
    }

    private fun inferSafeZoneHint(bubbles: List<ComicSpeechBubble>): String {
        val primary = bubbles.firstOrNull()?.anchor ?: return "顶部留白"
        return when (primary) {
            ComicBubbleAnchor.TOP_LEFT -> "左上角留白给对白气泡"
            ComicBubbleAnchor.TOP_CENTER -> "顶部居中留白给旁白框"
            ComicBubbleAnchor.TOP_RIGHT -> "右上角留白给对白气泡"
            ComicBubbleAnchor.BOTTOM_LEFT -> "左下角留白给对白气泡"
            ComicBubbleAnchor.BOTTOM_CENTER -> "底部居中留白给字幕或旁白"
            ComicBubbleAnchor.BOTTOM_RIGHT -> "右下角留白给对白气泡"
            ComicBubbleAnchor.GUTTER_TOP -> "格上方留白带悬浮对白"
            ComicBubbleAnchor.GUTTER_BOTTOM -> "格下方留白带悬浮对白"
            ComicBubbleAnchor.BORDER_OVERLAP_TOP -> "跨格上边线悬浮对白"
            ComicBubbleAnchor.BORDER_OVERLAP_BOTTOM -> "跨格下边线悬浮对白"
            ComicBubbleAnchor.CUSTOM -> "避开人物面部主体区域留白"
        }
    }

    private fun buildPanelId(chapterId: String, index: Int): String {
        val padded = (index + 1).toString().padStart(2, '0')
        return "${chapterId}_p$padded"
    }

    private fun JsonObject.stringField(vararg keys: String): String? {
        for (key in keys) {
            val elem = this[key] ?: continue
            val text = (elem as? JsonPrimitive)?.contentOrNull?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        return null
    }

    private fun parseStringList(element: JsonElement?): List<String> {
        return when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            is JsonPrimitive -> element.contentOrNull
                ?.split(',', '，', '、', ';', '；')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            else -> emptyList()
        }
    }
}
