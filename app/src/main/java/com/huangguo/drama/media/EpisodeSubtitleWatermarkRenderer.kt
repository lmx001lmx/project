package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio

/**
 * 剧集合成字幕排版/烧录、水印叠层、片头/角标/悬念尾卡绘制与胶片调色矩阵渲染器。
 *
 * 从 [EpisodeMediaComposer] 拆分，供其委托调用，保持对外 API 100% 兼容。
 */
internal object EpisodeSubtitleWatermarkRenderer {

    internal const val WATERMARK_CANVAS_WIDTH = 420
    internal const val WATERMARK_CANVAS_HEIGHT = 64
    internal const val SUBTITLE_CANVAS_WIDTH = 1080
    internal const val SUBTITLE_CANVAS_HEIGHT = 260
    internal const val LANDSCAPE_SUBTITLE_CANVAS_WIDTH = 1280
    internal const val LANDSCAPE_SUBTITLE_CANVAS_HEIGHT = 180
    internal const val END_CARD_CANVAS_WIDTH = 720
    internal const val END_CARD_CANVAS_HEIGHT = 1280
    internal const val LANDSCAPE_END_CARD_CANVAS_WIDTH = 1280
    internal const val LANDSCAPE_END_CARD_CANVAS_HEIGHT = 720
    internal const val PORTRAIT_COLD_OPEN_SUBTITLE = "高能短剧 · 竖屏直拍"
    internal const val LANDSCAPE_COLD_OPEN_SUBTITLE = "长篇影视 · 宽屏影院"
    internal const val TRANSITION_BITMAP_SIZE = 64

    private const val BADGE_CANVAS_WIDTH = 420
    private const val BADGE_CANVAS_HEIGHT = 92
    private const val HOOK_BANNER_WIDTH = 920
    private const val HOOK_BANNER_HEIGHT = 112
    private const val COLD_OPEN_TITLE_WIDTH = 760
    private const val COLD_OPEN_TITLE_HEIGHT = 130
    private const val SUBTITLE_SAFE_AREA_ANCHOR_Y = -0.58f
    private const val SUBTITLE_DEFAULT_ANCHOR_Y = -0.78f
    private const val LANDSCAPE_SUBTITLE_ANCHOR_Y = -0.84f
    private const val MAX_SUBTITLE_BEAT_CHARS = 16
    private const val MIN_SUBTITLE_BEAT_CHARS = 6
    private const val MIN_SUBTITLE_BEAT_MS = 450L
    private const val DEFAULT_SPEAKER_BADGE_COLOR = 0xFFFFB800.toInt()
    private const val NARRATION_FILL_COLOR = 0xFFF5F0E1.toInt()
    private const val NARRATION_BG_COLOR = 0x8C10141A.toInt()
    private val STRONG_PAUSE_REGEX = Regex("[。！？!?；;]")
    private val SUBTITLE_SPLIT_PUNCTUATION = setOf('。', '！', '？', '!', '?', '；', ';', '，', ',')
    private val SPEAKER_TURN_PREFIX_REGEX = Regex("^([^：:\n]{1,16})[：:]\\s*(.+)$")
    private val BRACKETED_STAGE_TAG_REGEX = Regex("^[\\[【（(].*[\\]】）)]$")

    internal fun buildFilmColorMatrix(grade: FilmColorGrade): FloatArray = when (grade) {
        FilmColorGrade.NATURAL -> floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )
        FilmColorGrade.WARM_GOLD -> floatArrayOf(
            1.12f, 0f, 0f, 0f,
            0f, 1.04f, 0f, 0f,
            0f, 0f, 0.86f, 0f,
            0.02f, 0.01f, -0.02f, 1f
        )
        FilmColorGrade.COLD_NOIR -> floatArrayOf(
            0.86f, 0f, 0f, 0f,
            0f, 1.04f, 0f, 0f,
            0f, 0f, 1.14f, 0f,
            -0.02f, 0.01f, 0.03f, 1f
        )
        FilmColorGrade.CINEMA_CONTRAST -> floatArrayOf(
            1.26f, -0.03f, -0.03f, 0f,
            -0.10f, 1.20f, -0.10f, 0f,
            -0.01f, -0.01f, 1.28f, 0f,
            -0.08f, -0.08f, -0.07f, 1f
        )
    }

    internal fun resolveEndCardCanvasSize(aspectRatio: VideoAspectRatio): Pair<Int, Int> {
        return if (aspectRatio.isLandscape) {
            LANDSCAPE_END_CARD_CANVAS_WIDTH to LANDSCAPE_END_CARD_CANVAS_HEIGHT
        } else {
            END_CARD_CANVAS_WIDTH to END_CARD_CANVAS_HEIGHT
        }
    }

    internal fun resolveEndCardCanvasSize(aspectRatio: String): Pair<Int, Int> {
        return resolveEndCardCanvasSize(VideoAspectRatio.fromRatio(aspectRatio))
    }

    internal fun resolveColdOpenSubtitleText(isLandscape: Boolean): String {
        return if (isLandscape) {
            LANDSCAPE_COLD_OPEN_SUBTITLE
        } else {
            PORTRAIT_COLD_OPEN_SUBTITLE
        }
    }

    internal fun resolveColdOpenSubtitleText(aspectRatio: String): String {
        return resolveColdOpenSubtitleText(VideoAspectRatio.fromRatio(aspectRatio).isLandscape)
    }

    internal fun computeSubtitleOverlayScale(
        videoWidthPx: Int,
        canvasWidth: Int = SUBTITLE_CANVAS_WIDTH
    ): Float {
        val safeCanvasWidth = canvasWidth.coerceAtLeast(1)
        if (videoWidthPx <= 0 || videoWidthPx >= safeCanvasWidth) return 1.0f
        return (videoWidthPx.toFloat() / safeCanvasWidth.toFloat()).coerceIn(0.35f, 1.0f)
    }

    internal fun resolveSubtitleAnchorY(respectVerticalSafeArea: Boolean): Float {
        return if (respectVerticalSafeArea) {
            SUBTITLE_SAFE_AREA_ANCHOR_Y
        } else {
            SUBTITLE_DEFAULT_ANCHOR_Y
        }
    }

    internal fun resolveSubtitleAnchorY(
        respectVerticalSafeArea: Boolean,
        aspectRatio: String,
        verticalOffsetNdc: Float = 0f
    ): Float {
        val resolved = VideoAspectRatio.fromRatio(aspectRatio)
        val baseY = if (resolved.isLandscape) {
            LANDSCAPE_SUBTITLE_ANCHOR_Y
        } else {
            resolveSubtitleAnchorY(respectVerticalSafeArea)
        }
        val safeOffset = if (verticalOffsetNdc.isFinite()) {
            verticalOffsetNdc.coerceIn(-0.18f, 0.25f)
        } else {
            0f
        }
        return (baseY + safeOffset).coerceIn(-0.95f, 0.85f)
    }

    internal data class ParsedSubtitleTurn(
        val speakerName: String,
        val text: String
    )

    internal fun parseDialogueSubtitleTurns(
        dialogue: String,
        defaultSpeakerName: String = ""
    ): List<ParsedSubtitleTurn> {
        val normalizedDefault = defaultSpeakerName.replace(Regex("\\s+"), " ").trim()
        val rawLines = dialogue
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (rawLines.isEmpty()) return emptyList()

        val turns = mutableListOf<ParsedSubtitleTurn>()
        for (line in rawLines) {
            val match = SPEAKER_TURN_PREFIX_REGEX.matchEntire(line)
            if (match != null) {
                val candidateSpeaker = match.groupValues[1].trim()
                val spokenText = match.groupValues[2]
                    .replace("「", "")
                    .replace("」", "")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (candidateSpeaker.isNotEmpty() &&
                    !BRACKETED_STAGE_TAG_REGEX.matches(candidateSpeaker) &&
                    spokenText.isNotEmpty()
                ) {
                    turns += ParsedSubtitleTurn(speakerName = candidateSpeaker, text = spokenText)
                    continue
                }
            }
            val cleanedLine = line
                .replace("「", "")
                .replace("」", "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleanedLine.isNotEmpty()) {
                val prevSpeaker = turns.lastOrNull()?.speakerName?.takeIf { it.isNotBlank() } ?: normalizedDefault
                turns += ParsedSubtitleTurn(speakerName = prevSpeaker, text = cleanedLine)
            }
        }
        return turns
    }

    private fun buildDialogueTurnCues(
        dialogue: String,
        durationMs: Long,
        baseOffsetMs: Long,
        maxEndMs: Long,
        defaultSpeakerName: String,
        defaultSpeakerColorHex: Long,
        speakerColorByName: Map<String, Long>
    ): List<EpisodeMediaComposer.TimedSubtitleCue> {
        val turns = parseDialogueSubtitleTurns(dialogue, defaultSpeakerName)
        if (turns.isEmpty()) return emptyList()

        fun resolveColor(speaker: String): Long {
            if (speaker.isBlank()) return defaultSpeakerColorHex
            return speakerColorByName[speaker]
                ?: speakerColorByName.entries.firstOrNull { it.key.equals(speaker, ignoreCase = true) }?.value
                ?: if (speaker.equals(defaultSpeakerName.trim(), ignoreCase = true)) defaultSpeakerColorHex else 0L
        }

        if (turns.size == 1) {
            val turn = turns.first()
            val colorHex = resolveColor(turn.speakerName)
            return splitDialogueIntoSubtitleBeats(turn.text, durationMs).map { (text, startMs, endMs) ->
                EpisodeMediaComposer.TimedSubtitleCue(
                    text = text,
                    startMs = baseOffsetMs + startMs,
                    endMs = (baseOffsetMs + endMs).coerceAtMost(maxEndMs),
                    isNarration = false,
                    speakerName = turn.speakerName,
                    speakerColorHex = colorHex
                )
            }
        }

        val safeDurationMs = durationMs.coerceAtLeast(1L)
        val totalWeight = turns.sumOf { it.text.length.coerceAtLeast(1).toLong() }.coerceAtLeast(1L)
        val minTurnMs = if (safeDurationMs >= turns.size.toLong() * MIN_SUBTITLE_BEAT_MS) MIN_SUBTITLE_BEAT_MS else 1L
        val remainingMs = (safeDurationMs - minTurnMs * turns.size.toLong()).coerceAtLeast(0L)

        val cues = mutableListOf<EpisodeMediaComposer.TimedSubtitleCue>()
        var cursorMs = 0L
        for (i in turns.indices) {
            val turn = turns[i]
            val turnStart = cursorMs
            val turnEnd = if (i == turns.lastIndex) {
                safeDurationMs
            } else {
                val share = (remainingMs * turn.text.length.coerceAtLeast(1).toLong()) / totalWeight
                val maxAllowed = (safeDurationMs - (turns.lastIndex - i).toLong()).coerceAtLeast(turnStart + 1L)
                (turnStart + minTurnMs + share).coerceIn(turnStart + 1L, maxAllowed)
            }
            val turnDurMs = (turnEnd - turnStart).coerceAtLeast(1L)
            val colorHex = resolveColor(turn.speakerName)
            val beats = splitDialogueIntoSubtitleBeats(turn.text, turnDurMs)
            for ((beatText, beatStart, beatEnd) in beats) {
                val cueStart = baseOffsetMs + turnStart + beatStart
                val cueEnd = (baseOffsetMs + turnStart + beatEnd)
                    .coerceAtMost(baseOffsetMs + turnEnd)
                    .coerceAtMost(maxEndMs)
                    .coerceAtLeast(cueStart + 1L)
                cues += EpisodeMediaComposer.TimedSubtitleCue(
                    text = beatText,
                    startMs = cueStart,
                    endMs = cueEnd,
                    isNarration = false,
                    speakerName = turn.speakerName,
                    speakerColorHex = colorHex
                )
            }
            cursorMs = turnEnd
        }
        return cues
    }

    internal fun buildSegmentSubtitleCues(
        narration: String,
        dialogue: String,
        durationMs: Long,
        defaultSpeakerName: String = "",
        defaultSpeakerColorHex: Long = 0L,
        speakerColorByName: Map<String, Long> = emptyMap(),
        speech: List<Pair<Long, Long>> = emptyList()
    ): List<EpisodeMediaComposer.TimedSubtitleCue> {
        val safeDurationMs = durationMs.coerceAtLeast(1L)
        val cleanNarration = narration
            .replace("「", "")
            .replace("」", "")
            .replace(Regex("\\s+"), " ")
            .trim()
        val cleanDialogue = dialogue
            .replace("「", "")
            .replace("」", "")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (speech.isNotEmpty()) {
            val turns = parseDialogueSubtitleTurns(dialogue, defaultSpeakerName)
            val firstDialogue = if (cleanNarration.isEmpty()) 0 else 1
            if (speech.size == turns.size + firstDialogue) {
                return speech.flatMapIndexed { index, (start, end) ->
                    val from = start.coerceAtLeast(0L)
                    val until = end.coerceAtMost(safeDurationMs)
                    if (from >= until) return@flatMapIndexed emptyList()
                    val turn = turns.getOrNull(index - firstDialogue)
                    val name = turn?.speakerName.orEmpty()
                    splitDialogueIntoSubtitleBeats(turn?.text ?: cleanNarration, until - from).map { (text, a, b) ->
                        EpisodeMediaComposer.TimedSubtitleCue(text, from + a, from + b, turn == null, name,
                            speakerColorByName[name] ?: defaultSpeakerColorHex)
                    }
                }
            }
        }
        return when {
            cleanNarration.isEmpty() && cleanDialogue.isEmpty() -> emptyList()
            cleanNarration.isEmpty() -> {
                buildDialogueTurnCues(
                    dialogue = dialogue,
                    durationMs = safeDurationMs,
                    baseOffsetMs = 0L,
                    maxEndMs = safeDurationMs,
                    defaultSpeakerName = defaultSpeakerName,
                    defaultSpeakerColorHex = defaultSpeakerColorHex,
                    speakerColorByName = speakerColorByName
                )
            }
            cleanDialogue.isEmpty() -> {
                splitDialogueIntoSubtitleBeats(cleanNarration, safeDurationMs).map { (text, startMs, endMs) ->
                    EpisodeMediaComposer.TimedSubtitleCue(
                        text = text,
                        startMs = startMs,
                        endMs = endMs,
                        isNarration = true
                    )
                }
            }
            safeDurationMs < 2L -> {
                listOf(
                    EpisodeMediaComposer.TimedSubtitleCue(
                        text = "$cleanNarration\n$cleanDialogue",
                        startMs = 0L,
                        endMs = safeDurationMs,
                        isNarration = false,
                        speakerName = defaultSpeakerName,
                        speakerColorHex = defaultSpeakerColorHex
                    )
                )
            }
            else -> {
                val nWeight = cleanNarration.length.coerceAtLeast(1).toLong()
                val dWeight = cleanDialogue.length.coerceAtLeast(1).toLong()
                val minPartMs = if (safeDurationMs >= MIN_SUBTITLE_BEAT_MS * 2L) MIN_SUBTITLE_BEAT_MS else 1L
                val narrationMs = ((safeDurationMs * nWeight) / (nWeight + dWeight))
                    .coerceIn(minPartMs, safeDurationMs - minPartMs)
                val dialogueMs = (safeDurationMs - narrationMs).coerceAtLeast(1L)

                val narrationCues = splitDialogueIntoSubtitleBeats(cleanNarration, narrationMs)
                    .map { (text, startMs, endMs) ->
                        EpisodeMediaComposer.TimedSubtitleCue(
                            text = text,
                            startMs = startMs,
                            endMs = endMs.coerceAtMost(narrationMs),
                            isNarration = true
                        )
                    }
                val dialogueCues = buildDialogueTurnCues(
                    dialogue = dialogue,
                    durationMs = dialogueMs,
                    baseOffsetMs = narrationMs,
                    maxEndMs = safeDurationMs,
                    defaultSpeakerName = defaultSpeakerName,
                    defaultSpeakerColorHex = defaultSpeakerColorHex,
                    speakerColorByName = speakerColorByName
                )
                narrationCues + dialogueCues
            }
        }
    }

    internal fun splitDialogueIntoSubtitleBeats(
        dialogue: String,
        durationMs: Long
    ): List<Triple<String, Long, Long>> {
        val trimmed = dialogue
            .replace("「", "")
            .replace("」", "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (trimmed.isEmpty()) return emptyList()

        val safeDurationMs = durationMs.coerceAtLeast(0L)
        val hasInternalStrongPause = trimmed.length > 1 &&
            trimmed.substring(0, trimmed.length - 1).contains(STRONG_PAUSE_REGEX)

        if (trimmed.length <= MAX_SUBTITLE_BEAT_CHARS && !hasInternalStrongPause) {
            return listOf(Triple(trimmed, 0L, safeDurationMs))
        }

        val rawClauses = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in trimmed) {
            current.append(ch)
            if (ch in SUBTITLE_SPLIT_PUNCTUATION) {
                val clause = current.toString().trim()
                if (clause.isNotEmpty()) {
                    rawClauses += clause
                }
                current.setLength(0)
            }
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) {
            rawClauses += tail
        }

        val boundedClauses = mutableListOf<String>()
        for (clause in rawClauses) {
            if (clause.length <= MAX_SUBTITLE_BEAT_CHARS) {
                boundedClauses += clause
            } else {
                var idx = 0
                while (idx < clause.length) {
                    val end = minOf(idx + MAX_SUBTITLE_BEAT_CHARS, clause.length)
                    val chunk = clause.substring(idx, end).trim()
                    if (chunk.isNotEmpty()) {
                        boundedClauses += chunk
                    }
                    idx = end
                }
            }
        }

        if (boundedClauses.isEmpty()) {
            return listOf(Triple(trimmed, 0L, safeDurationMs))
        }

        val merged = mutableListOf<String>()
        for (clause in boundedClauses) {
            if (merged.isEmpty()) {
                merged += clause
            } else {
                val prev = merged.last()
                if ((prev.length < MIN_SUBTITLE_BEAT_CHARS || clause.length < MIN_SUBTITLE_BEAT_CHARS) &&
                    prev.length + clause.length <= MAX_SUBTITLE_BEAT_CHARS
                ) {
                    merged[merged.lastIndex] = prev + clause
                } else {
                    merged += clause
                }
            }
        }
        if (merged.size >= 2 &&
            merged.last().length < MIN_SUBTITLE_BEAT_CHARS &&
            merged[merged.size - 2].length + merged.last().length <= MAX_SUBTITLE_BEAT_CHARS
        ) {
            val last = merged.removeAt(merged.lastIndex)
            merged[merged.lastIndex] = merged.last() + last
        }

        if (merged.size == 1) {
            return listOf(Triple(merged.first(), 0L, safeDurationMs))
        }

        val minBeatMs = if (safeDurationMs >= merged.size * MIN_SUBTITLE_BEAT_MS) {
            MIN_SUBTITLE_BEAT_MS
        } else {
            0L
        }
        val remainingMs = (safeDurationMs - minBeatMs * merged.size).coerceAtLeast(0L)
        val totalWeight = merged.sumOf { it.length.coerceAtLeast(1) }.coerceAtLeast(1)

        val result = ArrayList<Triple<String, Long, Long>>(merged.size)
        var cursorMs = 0L
        for (i in merged.indices) {
            val startMs = cursorMs
            val endMs = if (i == merged.lastIndex) {
                safeDurationMs
            } else {
                val share = (remainingMs * merged[i].length.coerceAtLeast(1)) / totalWeight
                (startMs + minBeatMs + share).coerceAtMost(safeDurationMs)
            }
            result += Triple(merged[i], startMs, endMs)
            cursorMs = endMs
        }
        return result
    }

    internal fun renderSubtitleBitmap(
        dialogue: String,
        subtitleStyle: SubtitleStylePreset = SubtitleStylePreset.HONGGUO_GOLD,
        speakerName: String = "",
        speakerColorHex: Long = 0L,
        isLandscape: Boolean = false,
        isNarration: Boolean = false,
        burnInConfig: SubtitleBurnInConfig = SubtitleBurnInConfig()
    ): Bitmap {
        val safeBurnIn = burnInConfig.normalized()
        val canvasWidth = if (isLandscape) LANDSCAPE_SUBTITLE_CANVAS_WIDTH else SUBTITLE_CANVAS_WIDTH
        val canvasHeight = if (isLandscape) LANDSCAPE_SUBTITLE_CANVAS_HEIGHT else SUBTITLE_CANVAS_HEIGHT
        val bitmap = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)

        val trimmedSpeaker = if (isNarration || !safeBurnIn.showSpeakerBadge) {
            ""
        } else {
            speakerName.replace(Regex("\\s+"), " ").trim()
        }
        val hasSpeaker = trimmedSpeaker.isNotEmpty()
        var subtitleAreaTop = 8f

        if (hasSpeaker) {
            val badgeText = "【$trimmedSpeaker】"
            val resolvedColor = when {
                speakerColorHex == 0L -> DEFAULT_SPEAKER_BADGE_COLOR
                (speakerColorHex and 0xFF000000L) == 0L -> (speakerColorHex or 0xFF000000L).toInt()
                else -> speakerColorHex.toInt()
            }
            val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = if (isLandscape) 20f else 26f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                val r = Color.red(resolvedColor)
                val g = Color.green(resolvedColor)
                val b = Color.blue(resolvedColor)
                val luminance = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                color = if (luminance > 0.55f) Color.parseColor("#1A1206") else Color.WHITE
            }
            val textWidth = badgeTextPaint.measureText(badgeText)
            val badgeWidth = (textWidth + if (isLandscape) 28f else 40f)
                .coerceIn(if (isLandscape) 104f else 136f, canvasWidth - 120f)
            val badgeHeight = if (isLandscape) 32f else 44f
            val badgeTop = if (isLandscape) 6f else 8f
            val badgeBottom = badgeTop + badgeHeight
            val badgeLeft = (canvasWidth - badgeWidth) / 2f
            val badgeRect = RectF(badgeLeft, badgeTop, badgeLeft + badgeWidth, badgeBottom)
            val badgeRadius = badgeHeight / 2f

            val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = resolvedColor
            }
            val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = if (isLandscape) 1.8f else 2.5f
                color = Color.argb(200, 255, 255, 255)
            }
            canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, badgeBorderPaint)

            val fm = badgeTextPaint.fontMetrics
            val baseline = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(badgeText, badgeRect.centerX(), baseline, badgeTextPaint)

            subtitleAreaTop = badgeBottom + if (isLandscape) 6f else 10f
        }

        val fillColor = if (isNarration) NARRATION_FILL_COLOR else subtitleStyle.fillColorHex.toInt()
        val strokeColor = subtitleStyle.strokeColorHex.toInt()
        val bgColor = if (isNarration && Color.alpha(subtitleStyle.bgColorHex.toInt()) == 0) {
            NARRATION_BG_COLOR
        } else {
            subtitleStyle.bgColorHex.toInt()
        }
        val hasBgBox = Color.alpha(bgColor) > 0

        val normalized = dialogue.replace(Regex("\\s+"), " ").trim()
        val text = normalized.ifEmpty { " " }
        val maxTextWidth = (canvasWidth * if (isLandscape) 0.86f else 0.82f).toInt()
        val verticalPadding = when {
            isLandscape -> if (hasSpeaker) 10f else 14f
            hasSpeaker -> 16f
            else -> 22f
        }
        val maxContentHeight = (canvasHeight - subtitleAreaTop - 8f - verticalPadding * 2f).coerceAtLeast(40f)

        val baseCandidateSizes = when {
            isLandscape && isNarration -> floatArrayOf(34f, 30f, 26f, 22f, 18f)
            isLandscape && hasSpeaker -> floatArrayOf(34f, 30f, 26f, 22f, 18f)
            isLandscape -> floatArrayOf(38f, 34f, 30f, 26f, 22f, 18f)
            hasSpeaker -> floatArrayOf(48f, 42f, 36f, 30f, 24f, 20f)
            else -> floatArrayOf(54f, 46f, 40f, 34f, 28f, 22f)
        }
        val candidateSizes = FloatArray(baseCandidateSizes.size) { i ->
            (baseCandidateSizes[i] * safeBurnIn.fontScale).coerceAtLeast(16f)
        }
        val textTypefaceStyle = if (isNarration) Typeface.ITALIC else Typeface.BOLD
        val baseStrokeWidthPx = when {
            isLandscape && isNarration -> 4.5f
            isLandscape -> 5.5f
            isNarration -> 6f
            else -> 8f
        }
        val strokeWidthPx = (baseStrokeWidthPx * safeBurnIn.strokeWidthScale).coerceAtLeast(1f)
        val maxLines = if (isLandscape) 2 else 3
        val lineSpacingPx = if (isLandscape) 6f else 10f

        lateinit var fillPaint: TextPaint
        lateinit var strokePaint: TextPaint
        lateinit var fillLayout: StaticLayout
        lateinit var strokeLayout: StaticLayout

        for (size in candidateSizes) {
            fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = fillColor
                textSize = size
                typeface = Typeface.create(Typeface.DEFAULT, textTypefaceStyle)
                isSubpixelText = true
            }
            strokePaint = TextPaint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokeWidthPx
                strokeJoin = Paint.Join.ROUND
                color = strokeColor
            }
            fillLayout = StaticLayout.Builder
                .obtain(text, 0, text.length, fillPaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(lineSpacingPx, 1.0f)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .build()
            strokeLayout = StaticLayout.Builder
                .obtain(text, 0, text.length, strokePaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(lineSpacingPx, 1.0f)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .build()
            if (fillLayout.height <= maxContentHeight) {
                break
            }
        }

        var maxLineWidth = 0f
        for (i in 0 until fillLayout.lineCount) {
            maxLineWidth = maxOf(maxLineWidth, fillLayout.getLineWidth(i))
        }

        val horizontalPadding = if (isLandscape) 32f else 44f
        val pillWidth = (maxLineWidth + strokePaint.strokeWidth + horizontalPadding * 2f)
            .coerceIn(if (isLandscape) 180f else 220f, canvasWidth - 64f)
        val pillHeight = (fillLayout.height + verticalPadding * 2f)
            .coerceAtMost(canvasHeight - subtitleAreaTop - 8f)

        val pillLeft = (canvasWidth - pillWidth) / 2f
        val pillBottom = canvasHeight - 8f
        val pillTop = (pillBottom - pillHeight).coerceAtLeast(subtitleAreaTop)
        val pillRect = RectF(pillLeft, pillTop, pillLeft + pillWidth, pillBottom)
        val cornerRadius = (pillHeight / 2f).coerceAtMost(44f)

        if (hasBgBox) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = bgColor
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgPaint)
        }

        val textTranslateX = (canvasWidth - maxTextWidth) / 2f
        val textTranslateY = pillTop + ((pillBottom - pillTop) - fillLayout.height) / 2f

        canvas.save()
        canvas.translate(textTranslateX, textTranslateY)
        strokeLayout.draw(canvas)
        fillLayout.draw(canvas)
        canvas.restore()

        return bitmap
    }

    internal fun renderEpisodeBadgeBitmap(badgeText: String): Bitmap {
        val canvasWidth = BADGE_CANVAS_WIDTH
        val canvasHeight = BADGE_CANVAS_HEIGHT
        val bitmap = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)

        val normalized = badgeText.replace(Regex("\\s+"), " ").trim()
        val text = normalized.ifEmpty { "第1集" }

        val inset = 4f
        val badgeRect = RectF(inset, inset, canvasWidth - inset, canvasHeight - inset)
        val cornerRadius = (canvasHeight - inset * 2f) / 2f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                badgeRect.left,
                badgeRect.top,
                badgeRect.right,
                badgeRect.bottom,
                Color.argb(232, 38, 28, 12),
                Color.argb(232, 16, 14, 12),
                Shader.TileMode.CLAMP
            )
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#E6B84C")
        }
        canvas.drawRoundRect(badgeRect, cornerRadius, cornerRadius, bgPaint)
        canvas.drawRoundRect(badgeRect, cornerRadius, cornerRadius, borderPaint)

        // Left golden accent bar
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#FFD54F")
        }
        val accentRect = RectF(26f, 26f, 36f, canvasHeight - 26f)
        canvas.drawRoundRect(accentRect, 5f, 5f, accentPaint)

        val textLeft = 52f
        val textRightPadding = 24f
        val maxTextWidth = (canvasWidth - textLeft - textRightPadding).toInt().coerceAtLeast(100)

        lateinit var fillPaint: TextPaint
        lateinit var strokePaint: TextPaint
        lateinit var fillLayout: StaticLayout
        lateinit var strokeLayout: StaticLayout

        val candidateSizes = floatArrayOf(34f, 28f, 24f)
        for (size in candidateSizes) {
            fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFE082")
                textSize = size
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isSubpixelText = true
            }
            strokePaint = TextPaint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = 4f
                strokeJoin = Paint.Join.ROUND
                color = Color.parseColor("#1A140A")
            }
            fillLayout = StaticLayout.Builder
                .obtain(text, 0, text.length, fillPaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .setMaxLines(1)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            strokeLayout = StaticLayout.Builder
                .obtain(text, 0, text.length, strokePaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .setMaxLines(1)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            if (fillPaint.measureText(text) <= maxTextWidth) {
                break
            }
        }

        val textTop = (canvasHeight - fillLayout.height) / 2f
        canvas.save()
        canvas.translate(textLeft, textTop)
        strokeLayout.draw(canvas)
        fillLayout.draw(canvas)
        canvas.restore()

        return bitmap
    }

    internal fun renderHookBannerBitmap(hookText: String): Bitmap {
        val canvasWidth = HOOK_BANNER_WIDTH
        val canvasHeight = HOOK_BANNER_HEIGHT
        val bitmap = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)

        val normalized = hookText.replace(Regex("\\s+"), " ").trim()
        val displayText = normalized.ifEmpty { "精彩继续，下集更高能！" }

        val inset = 4f
        val cardRect = RectF(inset, inset, canvasWidth - inset, canvasHeight - inset)
        val cardRadius = 28f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cardRect.left,
                cardRect.top,
                cardRect.right,
                cardRect.bottom,
                intArrayOf(
                    Color.argb(238, 108, 18, 28),
                    Color.argb(238, 56, 20, 18),
                    Color.argb(238, 44, 30, 12)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#F5C451")
        }
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, bgPaint)
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, borderPaint)

        // Left golden capsule tag: 「下集预告」
        val pillLeft = 22f
        val pillTop = 24f
        val pillRight = 204f
        val pillBottom = canvasHeight - 24f
        val pillRect = RectF(pillLeft, pillTop, pillRight, pillBottom)
        val pillRadius = (pillBottom - pillTop) / 2f

        val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                pillRect.left,
                pillRect.top,
                pillRect.right,
                pillRect.bottom,
                Color.parseColor("#FFE082"),
                Color.parseColor("#F59E0B"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillBgPaint)

        val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#241206")
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val pillFm = pillTextPaint.fontMetrics
        val pillBaseline = pillRect.centerY() - (pillFm.ascent + pillFm.descent) / 2f
        canvas.drawText("下集预告", pillRect.centerX(), pillBaseline, pillTextPaint)

        // Right white bold suspense hook copy with adaptive sizing & ellipsize
        val textLeft = pillRight + 22f
        val textRightPadding = 26f
        val maxTextWidth = (canvasWidth - textLeft - textRightPadding).toInt().coerceAtLeast(120)
        val maxTextHeight = (canvasHeight - 24f).toInt()

        lateinit var fillPaint: TextPaint
        lateinit var strokePaint: TextPaint
        lateinit var fillLayout: StaticLayout
        lateinit var strokeLayout: StaticLayout

        val candidateSizes = floatArrayOf(34f, 28f, 24f)
        for (size in candidateSizes) {
            fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = size
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isSubpixelText = true
            }
            strokePaint = TextPaint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = 4f
                strokeJoin = Paint.Join.ROUND
                color = Color.parseColor("#2A0B0E")
            }
            fillLayout = StaticLayout.Builder
                .obtain(displayText, 0, displayText.length, fillPaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(4f, 1.0f)
                .setIncludePad(false)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            strokeLayout = StaticLayout.Builder
                .obtain(displayText, 0, displayText.length, strokePaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(4f, 1.0f)
                .setIncludePad(false)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            if (fillLayout.height <= maxTextHeight && (fillLayout.lineCount == 1 || size <= 28f)) {
                break
            }
        }

        val textTop = ((canvasHeight - fillLayout.height) / 2f).coerceAtLeast(10f)
        canvas.save()
        canvas.translate(textLeft, textTop)
        strokeLayout.draw(canvas)
        fillLayout.draw(canvas)
        canvas.restore()

        return bitmap
    }

    internal fun renderColdOpenTitleBitmap(
        titleText: String,
        isLandscape: Boolean = false,
        customSubtitle: String = ""
    ): Bitmap {
        val canvasWidth = COLD_OPEN_TITLE_WIDTH
        val canvasHeight = COLD_OPEN_TITLE_HEIGHT
        val bitmap = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)

        val normalized = titleText.replace(Regex("\\s+"), " ").trim()
        val rawTitle = normalized.ifEmpty { "原著影视化" }
        val displayTitle = if (rawTitle.startsWith("《") && rawTitle.endsWith("》")) {
            rawTitle
        } else {
            "《$rawTitle》"
        }

        val inset = 4f
        val cardRect = RectF(inset, inset, canvasWidth - inset, canvasHeight - inset)
        val cardRadius = 24f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cardRect.left,
                cardRect.top,
                cardRect.right,
                cardRect.bottom,
                intArrayOf(
                    Color.argb(222, 34, 24, 10),
                    Color.argb(226, 16, 13, 10),
                    Color.argb(222, 28, 20, 9)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            shader = LinearGradient(
                cardRect.left,
                cardRect.top,
                cardRect.right,
                cardRect.bottom,
                Color.parseColor("#FFE082"),
                Color.parseColor("#C8962E"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, bgPaint)
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, borderPaint)

        val maxTitleWidth = (canvasWidth - 48).coerceAtLeast(120)
        lateinit var fillPaint: TextPaint
        lateinit var strokePaint: TextPaint
        lateinit var fillLayout: StaticLayout
        lateinit var strokeLayout: StaticLayout

        val candidateSizes = floatArrayOf(38f, 32f, 26f, 22f)
        for (size in candidateSizes) {
            fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFE082")
                textSize = size
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isSubpixelText = true
            }
            strokePaint = TextPaint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = 4f
                strokeJoin = Paint.Join.ROUND
                color = Color.parseColor("#1A1206")
            }
            fillLayout = StaticLayout.Builder
                .obtain(displayTitle, 0, displayTitle.length, fillPaint, maxTitleWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setMaxLines(1)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            strokeLayout = StaticLayout.Builder
                .obtain(displayTitle, 0, displayTitle.length, strokePaint, maxTitleWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setMaxLines(1)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            if (fillPaint.measureText(displayTitle) <= maxTitleWidth) {
                break
            }
        }

        val titleTop = 22f
        val titleTranslateX = (canvasWidth - maxTitleWidth) / 2f
        canvas.save()
        canvas.translate(titleTranslateX, titleTop)
        strokeLayout.draw(canvas)
        fillLayout.draw(canvas)
        canvas.restore()

        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6C27A")
            textSize = 22f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
        val subFm = subtitlePaint.fontMetrics
        val subCenterY = canvasHeight - 30f
        val subBaseline = subCenterY - (subFm.ascent + subFm.descent) / 2f
        val resolvedSub = customSubtitle.trim().ifEmpty { resolveColdOpenSubtitleText(isLandscape) }
        canvas.drawText(resolvedSub, canvasWidth / 2f, subBaseline, subtitlePaint)

        return bitmap
    }

    internal fun renderTransitionFlashBitmap(type: ShotTransitionType, alpha: Int): Bitmap {
        val clampedAlpha = alpha.coerceIn(0, 255)
        val color = when (type) {
            ShotTransitionType.FLASH_WHITE -> Color.argb(clampedAlpha, 255, 255, 255)
            ShotTransitionType.FADE_BLACK -> Color.argb(clampedAlpha, 0, 0, 0)
            ShotTransitionType.CUT -> Color.TRANSPARENT
        }
        return Bitmap.createBitmap(
            TRANSITION_BITMAP_SIZE,
            TRANSITION_BITMAP_SIZE,
            Bitmap.Config.ARGB_8888
        ).apply {
            eraseColor(color)
        }
    }

    internal fun renderCliffhangerEndCardBitmap(
        hookText: String,
        nextEpisodeLabel: String = "下集更精彩 · 点击追更",
        width: Int = END_CARD_CANVAS_WIDTH,
        height: Int = END_CARD_CANVAS_HEIGHT
    ): Bitmap {
        val safeWidth = width.coerceAtLeast(160)
        val safeHeight = height.coerceAtLeast(160)
        val bitmap = Bitmap.createBitmap(safeWidth, safeHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val isLandscapeCard = safeWidth > safeHeight

        // Deep dark adaptive gradient backdrop
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                0f,
                0f,
                safeHeight.toFloat(),
                intArrayOf(
                    Color.argb(242, 11, 10, 16),
                    Color.argb(242, 28, 15, 19),
                    Color.argb(242, 14, 11, 8)
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, safeWidth.toFloat(), safeHeight.toFloat(), bgPaint)

        val scale = minOf(safeWidth, safeHeight).toFloat() / END_CARD_CANVAS_WIDTH.toFloat()
        val margin = 36f * scale
        val cornerLen = 44f * scale

        // Subtle inner golden frame border
        val innerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1.8f * scale).coerceAtLeast(1f)
            color = Color.argb(110, 245, 196, 81)
        }
        val frameRect = RectF(margin, margin, safeWidth - margin, safeHeight - margin)
        canvas.drawRoundRect(frameRect, 20f * scale, 20f * scale, innerBorderPaint)

        // Golden L-shaped corner accents
        val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (4.5f * scale).coerceAtLeast(2f)
            strokeCap = Paint.Cap.ROUND
            color = Color.parseColor("#FFD54F")
        }
        val left = margin
        val top = margin
        val right = safeWidth - margin
        val bottom = safeHeight - margin
        // Top-left
        canvas.drawLine(left, top, left + cornerLen, top, cornerPaint)
        canvas.drawLine(left, top, left, top + cornerLen, cornerPaint)
        // Top-right
        canvas.drawLine(right - cornerLen, top, right, top, cornerPaint)
        canvas.drawLine(right, top, right, top + cornerLen, cornerPaint)
        // Bottom-left
        canvas.drawLine(left, bottom - cornerLen, left, bottom, cornerPaint)
        canvas.drawLine(left, bottom, left + cornerLen, bottom, cornerPaint)
        // Bottom-right
        canvas.drawLine(right - cornerLen, bottom, right, bottom, cornerPaint)
        canvas.drawLine(right, bottom - cornerLen, right, bottom, cornerPaint)

        // Top tag: 「下集高能预警」
        val headerTagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6C27A")
            textSize = 26f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val headerTagY = if (isLandscapeCard) safeHeight * 0.22f else safeHeight * 0.30f
        canvas.drawText("— 下集高能预警 —", safeWidth / 2f, headerTagY, headerTagPaint)

        // Center auto-wrapping prominent hook copy
        val normalizedHook = hookText.replace(Regex("\\s+"), " ").trim()
        val displayHook = normalizedHook.ifEmpty { "真相即将揭晓，下集更精彩！" }
        val maxHookWidth = (safeWidth - 120f * scale).toInt().coerceAtLeast(100)
        val maxHookHeight = (safeHeight * 0.34f).toInt().coerceAtLeast(80)

        lateinit var fillPaint: TextPaint
        lateinit var strokePaint: TextPaint
        lateinit var fillLayout: StaticLayout
        lateinit var strokeLayout: StaticLayout

        val candidateSizes = floatArrayOf(50f * scale, 42f * scale, 35f * scale, 28f * scale)
        for (size in candidateSizes) {
            fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFFDF5")
                textSize = size
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isSubpixelText = true
            }
            strokePaint = TextPaint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = (5f * scale).coerceAtLeast(2f)
                strokeJoin = Paint.Join.ROUND
                color = Color.parseColor("#1A0E08")
            }
            fillLayout = StaticLayout.Builder
                .obtain(displayHook, 0, displayHook.length, fillPaint, maxHookWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(12f * scale, 1.0f)
                .setIncludePad(false)
                .setMaxLines(4)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            strokeLayout = StaticLayout.Builder
                .obtain(displayHook, 0, displayHook.length, strokePaint, maxHookWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(12f * scale, 1.0f)
                .setIncludePad(false)
                .setMaxLines(4)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            if (fillLayout.height <= maxHookHeight) {
                break
            }
        }

        val hookX = (safeWidth - maxHookWidth) / 2f
        val hookY = (safeHeight * 0.46f - fillLayout.height / 2f).coerceAtLeast(safeHeight * 0.34f)
        canvas.save()
        canvas.translate(hookX, hookY)
        strokeLayout.draw(canvas)
        fillLayout.draw(canvas)
        canvas.restore()

        // Bottom golden CTA capsule
        val normalizedCta = nextEpisodeLabel.replace(Regex("\\s+"), " ").trim()
        val displayCta = normalizedCta.ifEmpty { "下集更精彩 · 点击追更" }
        val ctaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#241206")
            textSize = 28f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val ctaTextWidth = ctaPaint.measureText(displayCta)
        val capsuleWidth = (ctaTextWidth + 88f * scale).coerceIn(280f * scale, safeWidth - 96f * scale)
        val capsuleHeight = 76f * scale
        val capsuleLeft = (safeWidth - capsuleWidth) / 2f
        val capsuleTop = safeHeight * 0.78f
        val capsuleRect = RectF(capsuleLeft, capsuleTop, capsuleLeft + capsuleWidth, capsuleTop + capsuleHeight)
        val capsuleRadius = capsuleHeight / 2f

        val capsuleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                capsuleRect.left,
                capsuleRect.top,
                capsuleRect.right,
                capsuleRect.bottom,
                intArrayOf(
                    Color.parseColor("#FFE082"),
                    Color.parseColor("#F5C451"),
                    Color.parseColor("#D97706")
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val capsuleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (2.5f * scale).coerceAtLeast(1.5f)
            color = Color.parseColor("#FFF8E1")
        }
        canvas.drawRoundRect(capsuleRect, capsuleRadius, capsuleRadius, capsuleBgPaint)
        canvas.drawRoundRect(capsuleRect, capsuleRadius, capsuleRadius, capsuleBorderPaint)

        val ctaFm = ctaPaint.fontMetrics
        val ctaBaseline = capsuleRect.centerY() - (ctaFm.ascent + ctaFm.descent) / 2f
        canvas.drawText(displayCta, capsuleRect.centerX(), ctaBaseline, ctaPaint)

        return bitmap
    }

    internal fun renderWatermarkBitmap(
        watermarkText: String,
        corner: WatermarkCorner = WatermarkCorner.BOTTOM_RIGHT
    ): Bitmap {
        val canvasWidth = WATERMARK_CANVAS_WIDTH
        val canvasHeight = WATERMARK_CANVAS_HEIGHT
        val bitmap = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)

        val normalized = watermarkText.replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) return bitmap

        val maxTextWidth = (canvasWidth - 40).coerceAtLeast(80)
        var textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(155, 255, 255, 255)
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSubpixelText = true
        }
        val candidateSizes = floatArrayOf(24f, 20f, 17f)
        for (size in candidateSizes) {
            textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(155, 255, 255, 255)
                textSize = size
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isSubpixelText = true
            }
            if (textPaint.measureText(normalized) <= maxTextWidth) {
                break
            }
        }
        val strokePaint = TextPaint(textPaint).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            strokeJoin = Paint.Join.ROUND
            color = Color.argb(115, 10, 12, 16)
        }
        val displayText = TextUtils.ellipsize(
            normalized,
            textPaint,
            maxTextWidth.toFloat(),
            TextUtils.TruncateAt.END
        ).toString()

        val textWidth = textPaint.measureText(displayText).coerceAtMost(maxTextWidth.toFloat())
        val padH = 16f
        val padV = 8f
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val pillWidth = (textWidth + padH * 2f).coerceAtMost(canvasWidth - 8f)
        val pillHeight = (textHeight + padV * 2f).coerceAtMost(canvasHeight - 8f)
        val pillLeft = when (corner) {
            WatermarkCorner.TOP_LEFT, WatermarkCorner.BOTTOM_LEFT -> 4f
            WatermarkCorner.TOP_RIGHT, WatermarkCorner.BOTTOM_RIGHT -> (canvasWidth - 4f - pillWidth).coerceAtLeast(4f)
        }
        val pillRight = pillLeft + pillWidth
        val pillTop = (canvasHeight - pillHeight) / 2f
        val pillRect = RectF(pillLeft, pillTop, pillRight, pillTop + pillHeight)
        val pillRadius = pillHeight / 2f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(66, 12, 14, 18)
        }
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, bgPaint)

        val baseline = pillRect.centerY() - (fm.ascent + fm.descent) / 2f
        val textX = pillRect.left + padH
        canvas.drawText(displayText, textX, baseline, strokePaint)
        canvas.drawText(displayText, textX, baseline, textPaint)

        return bitmap
    }

    internal data class FittedVideoBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    internal fun computeFittedVideoBounds(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): FittedVideoBounds {
        val safeSrcW = sourceWidth.coerceAtLeast(1).toFloat()
        val safeSrcH = sourceHeight.coerceAtLeast(1).toFloat()
        val safeDstW = targetWidth.coerceAtLeast(1).toFloat()
        val safeDstH = targetHeight.coerceAtLeast(1).toFloat()
        val scale = minOf(safeDstW / safeSrcW, safeDstH / safeSrcH)
        val fittedW = safeSrcW * scale
        val fittedH = safeSrcH * scale
        val left = (safeDstW - fittedW) / 2f
        val top = (safeDstH - fittedH) / 2f
        return FittedVideoBounds(left = left, top = top, right = left + fittedW, bottom = top + fittedH)
    }

    internal fun computeFittedVideoRect(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): RectF {
        val bounds = computeFittedVideoBounds(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            targetWidth = targetWidth,
            targetHeight = targetHeight
        )
        return RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)
    }

    internal fun renderBlurPillarboxOverlayBitmap(
        sourceFrame: Bitmap?,
        targetWidth: Int,
        targetHeight: Int,
        sourceWidth: Int,
        sourceHeight: Int
    ): Bitmap {
        val safeW = targetWidth.coerceAtLeast(16)
        val safeH = targetHeight.coerceAtLeast(16)
        val bitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        if (sourceFrame != null && !sourceFrame.isRecycled && sourceFrame.width > 0 && sourceFrame.height > 0) {
            val tinyW = (safeW / 24).coerceIn(16, 48)
            val tinyH = (safeH / 24).coerceIn(16, 48)
            val downscaled = Bitmap.createScaledBitmap(sourceFrame, tinyW, tinyH, true)
            try {
                val blurPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                canvas.drawBitmap(
                    downscaled,
                    Rect(0, 0, downscaled.width, downscaled.height),
                    Rect(0, 0, safeW, safeH),
                    blurPaint
                )
            } finally {
                if (downscaled !== sourceFrame && !downscaled.isRecycled) {
                    runCatching { downscaled.recycle() }
                }
            }
            val scrimPaint = Paint().apply {
                style = Paint.Style.FILL
                color = Color.argb(128, 10, 12, 18)
            }
            canvas.drawRect(0f, 0f, safeW.toFloat(), safeH.toFloat(), scrimPaint)
        } else {
            val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    0f,
                    0f,
                    safeW.toFloat(),
                    safeH.toFloat(),
                    intArrayOf(
                        Color.rgb(18, 22, 32),
                        Color.rgb(30, 34, 48),
                        Color.rgb(16, 18, 26)
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, safeW.toFloat(), safeH.toFloat(), fallbackPaint)
        }

        // 将中间完整画面区域挖空为全透明，避免遮挡主体视频，仅保留虚化柱状/上下背景边
        val fittedRect = computeFittedVideoRect(sourceWidth, sourceHeight, safeW, safeH)
        val clearPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        canvas.drawRect(fittedRect, clearPaint)
        return bitmap
    }

    internal fun resolveWatermarkAnchors(
        corner: WatermarkCorner
    ): Pair<Pair<Float, Float>, Pair<Float, Float>> = when (corner) {
        WatermarkCorner.TOP_LEFT -> (-1f to 1f) to (-0.94f to 0.92f)
        WatermarkCorner.TOP_RIGHT -> (1f to 1f) to (0.94f to 0.92f)
        WatermarkCorner.BOTTOM_LEFT -> (-1f to -1f) to (-0.94f to -0.92f)
        WatermarkCorner.BOTTOM_RIGHT -> (1f to -1f) to (0.94f to -0.92f)
    }

    internal fun computeChapterCardAlpha(
        presentationTimeUs: Long,
        displayDurationMs: Long
    ): Float {
        val safeDurationUs = displayDurationMs.coerceIn(500L, 10_000L) * 1_000L
        if (presentationTimeUs < 0L || presentationTimeUs >= safeDurationUs) return 0f
        val fadeOutUs = minOf(400_000L, safeDurationUs / 3L).coerceAtLeast(1L)
        val fadeStartUs = (safeDurationUs - fadeOutUs).coerceAtLeast(0L)
        if (presentationTimeUs <= fadeStartUs) return 1f
        val progress = ((presentationTimeUs - fadeStartUs).toFloat() / fadeOutUs.toFloat()).coerceIn(0f, 1f)
        return (1f - smoothstep(0f, 1f, progress)).coerceIn(0f, 1f)
    }

    internal fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    internal fun renderWipeCurtainBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(
            TRANSITION_BITMAP_SIZE,
            TRANSITION_BITMAP_SIZE,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                0f,
                TRANSITION_BITMAP_SIZE.toFloat(),
                0f,
                intArrayOf(
                    Color.argb(0, 0, 0, 0),
                    Color.argb(240, 8, 10, 14),
                    Color.argb(255, 0, 0, 0),
                    Color.argb(240, 8, 10, 14),
                    Color.argb(0, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.08f, 0.5f, 0.92f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, TRANSITION_BITMAP_SIZE.toFloat(), TRANSITION_BITMAP_SIZE.toFloat(), paint)
        return bitmap
    }
}
