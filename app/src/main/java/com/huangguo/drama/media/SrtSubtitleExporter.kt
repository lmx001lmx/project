package com.huangguo.drama.media

import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * 标准 UTF-8 SRT 字幕文件导出器。
 *
 * 按分镜序号累加时间轴，自动跳过空台词与空旁白镜头但保留其时长推进，
 * 支持长篇小说旁白（narration）与人物对白（dialogue）按时间比例切分输出，
 * 清理全角引号并对超长中文台词做最多两行的智能折行。
 */
data class ParsedSrtEntry(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

object SrtSubtitleExporter {

    private const val MAX_BEAT_CHARS = 16
    private const val MIN_BEAT_CHARS = 6
    private const val MIN_BEAT_DURATION_MS = 450L
    internal const val VOICEOVER_TAIL_PADDING_MS = 250L

    private val BREAK_PUNCTUATION = setOf(
        '，', '。', '！', '？', '；', '、', '：',
        ',', '.', '!', '?', ';', ':', ' '
    )

    private val BEAT_SPLIT_PUNCTUATION = setOf('。', '！', '？', '!', '?', '；', ';', '，', ',')
    private val STRONG_PAUSE_REGEX = Regex("[。！？!?；;]")
    private val INVISIBLE_CHARS_REGEX = Regex("[\u200B-\u200D\uFEFF]")
    private val UNICODE_WHITESPACE_REGEX = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")
    private val CHAPTER_PREFIX_REGEX = Regex("第\\s*[0-9零一二三四五六七八九十百千万两]+\\s*章")
    private val SRT_TIMECODE_LINE_REGEX = Regex(
        """^\s*(\d{1,3}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,3}):(\d{2}):(\d{2})[,.](\d{1,3})(?:\s+.*)?$"""
    )

    fun exportSrt(
        shots: List<StoryboardShot>,
        durationResolverMs: (StoryboardShot) -> Long = { it.durationSeconds.coerceAtLeast(1) * 1000L },
        outputFile: File
    ): File {
        val sortedShots = shots.sortedBy { it.shotIndex }
        val builder = StringBuilder()
        var cursorMs = 0L
        var cueIndex = 1

        for (shot in sortedShots) {
            val durationMs = durationResolverMs(shot).coerceAtLeast(1L)
            val startMs = cursorMs
            val endMs = safeAddDuration(cursorMs, durationMs)
            cursorMs = endMs

            val cleanNarration = sanitizeSubtitleText(shot.narration)
            val cleanDialogue = sanitizeSubtitleText(shot.dialogue)

            when {
                cleanNarration.isEmpty() && cleanDialogue.isEmpty() -> continue
                cleanNarration.isEmpty() -> {
                    val subtitleText = wrapCjkSubtitle(shot.dialogue)
                    if (subtitleText.isEmpty()) continue
                    appendSrtCue(builder, cueIndex++, startMs, endMs, subtitleText)
                }
                cleanDialogue.isEmpty() -> {
                    val narrationText = wrapCjkSubtitle(formatNarrationLine(cleanNarration))
                    if (narrationText.isEmpty()) continue
                    appendSrtCue(builder, cueIndex++, startMs, endMs, narrationText)
                }
                else -> {
                    val effectiveDurationMs = (endMs - startMs).coerceAtLeast(1L)
                    val narrationFormatted = formatNarrationLine(cleanNarration)
                    if (effectiveDurationMs < 2L) {
                        val combined = "$narrationFormatted\n$cleanDialogue"
                        appendSrtCue(builder, cueIndex++, startMs, endMs, combined)
                    } else {
                        val (narrationMs, _) = splitNarrationAndDialogueDurationMs(
                            narrationLength = cleanNarration.length,
                            dialogueLength = cleanDialogue.length,
                            totalDurationMs = effectiveDurationMs
                        )
                        val splitPointMs = safeAddDuration(startMs, narrationMs)
                        val narrationText = wrapCjkSubtitle(narrationFormatted)
                        val dialogueText = wrapCjkSubtitle(shot.dialogue)
                        if (narrationText.isNotEmpty()) {
                            appendSrtCue(builder, cueIndex++, startMs, splitPointMs, narrationText)
                        }
                        if (dialogueText.isNotEmpty()) {
                            appendSrtCue(builder, cueIndex++, splitPointMs, endMs, dialogueText)
                        }
                    }
                }
            }
        }

        return writeAtomically(builder.toString(), outputFile)
    }

    /**
     * 导出标准 WebVTT（`.vtt`）字幕文件，包含 `WEBVTT` 文件头与 `HH:MM:SS.mmm --> HH:MM:SS.mmm` 时间码，
     * 复用双轨旁白/对白切分与智能折行逻辑，并经 `.tmp` 原子落盘。
     */
    fun exportWebVtt(
        shots: List<StoryboardShot>,
        outputFile: File,
        durationProvider: (StoryboardShot) -> Long = { it.durationSeconds * 1000L }
    ): File {
        val sortedShots = shots.sortedBy { it.shotIndex }
        val builder = StringBuilder("WEBVTT\n\n")
        var cursorMs = 0L

        for (shot in sortedShots) {
            val durationMs = durationProvider(shot).coerceAtLeast(1L)
            val startMs = cursorMs
            val endMs = safeAddDuration(cursorMs, durationMs)
            cursorMs = endMs

            val cleanNarration = sanitizeSubtitleText(shot.narration)
            val cleanDialogue = sanitizeSubtitleText(shot.dialogue)

            when {
                cleanNarration.isEmpty() && cleanDialogue.isEmpty() -> continue
                cleanNarration.isEmpty() -> {
                    val subtitleText = wrapCjkSubtitle(shot.dialogue)
                    if (subtitleText.isEmpty()) continue
                    appendVttCue(builder, startMs, endMs, subtitleText)
                }
                cleanDialogue.isEmpty() -> {
                    val narrationText = wrapCjkSubtitle(formatNarrationLine(cleanNarration))
                    if (narrationText.isEmpty()) continue
                    appendVttCue(builder, startMs, endMs, narrationText)
                }
                else -> {
                    val effectiveDurationMs = (endMs - startMs).coerceAtLeast(1L)
                    val narrationFormatted = formatNarrationLine(cleanNarration)
                    if (effectiveDurationMs < 2L) {
                        val combined = "$narrationFormatted\n$cleanDialogue"
                        appendVttCue(builder, startMs, endMs, combined)
                    } else {
                        val (narrationMs, _) = splitNarrationAndDialogueDurationMs(
                            narrationLength = cleanNarration.length,
                            dialogueLength = cleanDialogue.length,
                            totalDurationMs = effectiveDurationMs
                        )
                        val splitPointMs = safeAddDuration(startMs, narrationMs)
                        val narrationText = wrapCjkSubtitle(narrationFormatted)
                        val dialogueText = wrapCjkSubtitle(shot.dialogue)
                        if (narrationText.isNotEmpty()) {
                            appendVttCue(builder, startMs, splitPointMs, narrationText)
                        }
                        if (dialogueText.isNotEmpty()) {
                            appendVttCue(builder, splitPointMs, endMs, dialogueText)
                        }
                    }
                }
            }
        }

        return writeAtomically(builder.toString(), outputFile)
    }

    /**
     * 导出标准 LRC 歌词时间轴格式（`[mm:ss.xx]文案`），复用双轨旁白/对白文案并经 `.tmp` 原子落盘。
     */
    fun exportLrc(
        shots: List<StoryboardShot>,
        outputFile: File,
        durationProvider: (StoryboardShot) -> Long = { it.durationSeconds * 1000L }
    ): File {
        val sortedShots = shots.sortedBy { it.shotIndex }
        val lines = mutableListOf<String>()
        var cursorMs = 0L

        for (shot in sortedShots) {
            val durationMs = durationProvider(shot).coerceAtLeast(1L)
            val startMs = cursorMs
            val endMs = safeAddDuration(cursorMs, durationMs)
            cursorMs = endMs

            val cleanNarration = sanitizeSubtitleText(shot.narration)
            val cleanDialogue = sanitizeSubtitleText(shot.dialogue)

            when {
                cleanNarration.isEmpty() && cleanDialogue.isEmpty() -> continue
                cleanNarration.isEmpty() -> {
                    lines += "${formatLrcTimestamp(startMs)}$cleanDialogue"
                }
                cleanDialogue.isEmpty() -> {
                    lines += "${formatLrcTimestamp(startMs)}${formatNarrationLine(cleanNarration)}"
                }
                else -> {
                    val effectiveDurationMs = (endMs - startMs).coerceAtLeast(1L)
                    val narrationFormatted = formatNarrationLine(cleanNarration)
                    if (effectiveDurationMs < 2L) {
                        lines += "${formatLrcTimestamp(startMs)}$narrationFormatted $cleanDialogue"
                    } else {
                        val (narrationMs, _) = splitNarrationAndDialogueDurationMs(
                            narrationLength = cleanNarration.length,
                            dialogueLength = cleanDialogue.length,
                            totalDurationMs = effectiveDurationMs
                        )
                        val splitPointMs = safeAddDuration(startMs, narrationMs)
                        lines += "${formatLrcTimestamp(startMs)}$narrationFormatted"
                        lines += "${formatLrcTimestamp(splitPointMs)}$cleanDialogue"
                    }
                }
            }
        }

        val content = if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n")
        return writeAtomically(content, outputFile)
    }

    /**
     * 健壮解析标准 SRT 字幕文本，兼容 UTF-8 BOM、CRLF/LF 换行及多行字幕内容。
     */
    fun parseSrtEntries(srtContent: String): List<ParsedSrtEntry> {
        val normalized = srtContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        if (normalized.isBlank()) return emptyList()

        val blocks = mutableListOf<List<String>>()
        val currentBlock = mutableListOf<String>()
        for (line in normalized.split('\n')) {
            if (line.isBlank()) {
                if (currentBlock.isNotEmpty()) {
                    blocks.add(currentBlock.toList())
                    currentBlock.clear()
                }
            } else {
                currentBlock.add(line)
            }
        }
        if (currentBlock.isNotEmpty()) {
            blocks.add(currentBlock.toList())
        }

        val entries = mutableListOf<ParsedSrtEntry>()
        for (block in blocks) {
            var timeLineIdx = -1
            var timeMatch: MatchResult? = null
            for (i in block.indices) {
                val match = SRT_TIMECODE_LINE_REGEX.matchEntire(block[i])
                if (match != null) {
                    timeLineIdx = i
                    timeMatch = match
                    break
                }
            }
            if (timeLineIdx < 0 || timeMatch == null) continue

            val startMs = parseTimecodeToMs(
                hours = timeMatch.groupValues[1],
                minutes = timeMatch.groupValues[2],
                seconds = timeMatch.groupValues[3],
                millisRaw = timeMatch.groupValues[4]
            )
            val endMs = parseTimecodeToMs(
                hours = timeMatch.groupValues[5],
                minutes = timeMatch.groupValues[6],
                seconds = timeMatch.groupValues[7],
                millisRaw = timeMatch.groupValues[8]
            ).coerceAtLeast(startMs)

            val parsedIndex = if (timeLineIdx > 0) {
                block[timeLineIdx - 1].removePrefix("\uFEFF").trim().toIntOrNull()
            } else {
                null
            }
            val cueText = if (timeLineIdx + 1 < block.size) {
                block.subList(timeLineIdx + 1, block.size)
                    .joinToString("\n") { it.trimEnd() }
                    .trim()
            } else {
                ""
            }
            if (cueText.isEmpty()) continue

            entries.add(
                ParsedSrtEntry(
                    index = parsedIndex ?: (entries.size + 1),
                    startMs = startMs,
                    endMs = endMs,
                    text = cueText
                )
            )
        }
        return entries
    }

    fun exportEpisodeToSrt(
        shots: List<StoryboardShot>,
        durationResolverMs: (StoryboardShot) -> Long = { it.durationSeconds.coerceAtLeast(1) * 1000L },
        speakerResolver: (StoryboardShot) -> String = { "" },
        outputFile: File,
        startOffsetMs: Long = 0L
    ): File = writeAtomically(
        buildEpisodeSrt(shots, durationResolverMs, speakerResolver, startOffsetMs),
        outputFile
    )

    internal fun buildEpisodeSrt(
        shots: List<StoryboardShot>,
        durationResolverMs: (StoryboardShot) -> Long,
        speakerResolver: (StoryboardShot) -> String,
        startOffsetMs: Long
    ): String {
        val sortedShots = shots.sortedBy { it.shotIndex }
        val builder = StringBuilder()
        appendEpisodeShotsToBuilder(
            builder = builder,
            sortedShots = sortedShots,
            baseOffsetMs = startOffsetMs.coerceAtLeast(0L),
            startingCueIndex = 1,
            maxChapterDurationMs = null,
            durationResolverMs = durationResolverMs,
            speakerResolver = speakerResolver
        )
        return builder.toString()
    }

    /**
     * 将多章分镜按章节顺序合并导出为一个完整的长视频合集 `.srt` 字幕文件。
     *
     * 每项 `Triple(episode, shots, chapterDurationMs)` 按顺序累加时间偏移量：
     * - 若 `chapterDurationMs > 0L`，下一章从 `当前偏移 + chapterDurationMs` 开始；
     * - 若 `chapterDurationMs <= 0L`，按该章分镜总时长估算并推进偏移量；
     * - 依次保留每章分镜的 `narration`（旁白）与 `dialogue`（对白）并连续编号，经过 `.tmp` 原子落盘。
     */
    internal fun resolveEffectiveShotDurationMs(
        shot: StoryboardShot,
        probedVideoDurationMs: Long = 0L
    ): Long {
        val baseVideoMs = probedVideoDurationMs.takeIf { it > 0L }
            ?: (shot.durationSeconds.coerceAtLeast(1).toLong() * 1000L)
        val audioMs = shot.audioDurationMs.coerceAtLeast(0L)
        return if (audioMs > baseVideoMs) {
            maxOf(baseVideoMs, safeAddDuration(audioMs, VOICEOVER_TAIL_PADDING_MS))
        } else {
            baseVideoMs
        }
    }

    fun mergeChapterSrtFiles(
        chapterItems: List<Triple<Episode, List<StoryboardShot>, Long>>,
        outputFile: File,
        characterNameById: Map<String, String> = emptyMap(),
        introDurationMs: Long = 0L,
        outroDurationMs: Long = 0L,
        shotDurationResolverMs: ((StoryboardShot) -> Long)? = null
    ): File {
        val builder = StringBuilder()
        var chapterOffsetMs = 0L
        var cueIndex = 1
        val safeIntroMs = introDurationMs.coerceAtLeast(0L)
        val safeOutroMs = outroDurationMs.coerceAtLeast(0L)

        for ((_, shots, chapterDurationMs) in chapterItems) {
            val sortedShots = shots.sortedBy { it.shotIndex }
            val durationResolver: (StoryboardShot) -> Long = shotDurationResolverMs ?: { shot ->
                resolveEffectiveShotDurationMs(shot)
            }
            val estimatedShotsDurationMs = sortedShots.fold(0L) { acc, shot ->
                safeAddDuration(acc, durationResolver(shot))
            }
            val estimatedChapterDurationMs = safeAddDuration(
                safeAddDuration(safeIntroMs, estimatedShotsDurationMs),
                safeOutroMs
            )
            val effectiveAdvanceMs = if (chapterDurationMs > 0L) {
                chapterDurationMs
            } else {
                estimatedChapterDurationMs
            }

            if (sortedShots.isNotEmpty() && effectiveAdvanceMs > 0L) {
                val appliedIntroMs = if (chapterDurationMs > 0L && safeIntroMs >= chapterDurationMs) {
                    0L
                } else {
                    safeIntroMs
                }
                val appliedOutroMs = if (chapterDurationMs > 0L && appliedIntroMs + safeOutroMs >= chapterDurationMs) {
                    0L
                } else {
                    safeOutroMs
                }
                val contentStartMs = safeAddDuration(chapterOffsetMs, appliedIntroMs)
                val availableContentWindowMs = (effectiveAdvanceMs - appliedIntroMs - appliedOutroMs).coerceAtLeast(1L)
                val maxBoundMs = if (chapterDurationMs > 0L && estimatedShotsDurationMs > availableContentWindowMs) {
                    availableContentWindowMs
                } else {
                    null
                }
                cueIndex = appendEpisodeShotsToBuilder(
                    builder = builder,
                    sortedShots = sortedShots,
                    baseOffsetMs = contentStartMs,
                    startingCueIndex = cueIndex,
                    maxChapterDurationMs = maxBoundMs,
                    durationResolverMs = durationResolver,
                    speakerResolver = { shot ->
                        shot.characterIds
                            .asSequence()
                            .mapNotNull { id -> characterNameById[id]?.takeIf { it.isNotBlank() } }
                            .firstOrNull()
                            .orEmpty()
                    }
                )
            }

            chapterOffsetMs = safeAddDuration(chapterOffsetMs, effectiveAdvanceMs)
        }

        return writeAtomically(builder.toString(), outputFile)
    }

    /**
     * 导出长篇小说多章合集的时间码章节目录（兼容 YouTube / B站章节格式）。
     *
     * 按章节顺序累计起始时间戳（1小时内为 `MM:SS`，达到或超过1小时自动升级为 `HH:MM:SS`），
     * 每行格式为 `00:00 第1章 章节名`（若章节标题已含「第X章」则不重复拼接），
     * 经由 `.tmp` 原子写入 `outputFile` 并返回完整字符串内容。
     */
    fun exportChapterTimestamps(
        chapterItems: List<Triple<Episode, List<StoryboardShot>, Long>>,
        outputFile: File,
        introDurationMs: Long = 0L,
        outroDurationMs: Long = 0L,
        shotDurationResolverMs: ((StoryboardShot) -> Long)? = null
    ): String {
        val lines = mutableListOf<String>()
        var chapterOffsetMs = 0L
        val safeIntroMs = introDurationMs.coerceAtLeast(0L)
        val safeOutroMs = outroDurationMs.coerceAtLeast(0L)
        val durationResolver: (StoryboardShot) -> Long = shotDurationResolverMs ?: { shot ->
            resolveEffectiveShotDurationMs(shot)
        }

        for ((episode, shots, chapterDurationMs) in chapterItems) {
            val timestamp = formatChapterTimestamp(chapterOffsetMs)
            val chapterLabel = formatChapterLabel(episode)
            lines += "$timestamp $chapterLabel"

            val estimatedShotsDurationMs = shots.sortedBy { it.shotIndex }.fold(0L) { acc, shot ->
                safeAddDuration(acc, durationResolver(shot))
            }
            val estimatedChapterDurationMs = safeAddDuration(
                safeAddDuration(safeIntroMs, estimatedShotsDurationMs),
                safeOutroMs
            )
            val effectiveAdvanceMs = if (chapterDurationMs > 0L) {
                chapterDurationMs
            } else {
                estimatedChapterDurationMs
            }
            chapterOffsetMs = safeAddDuration(chapterOffsetMs, effectiveAdvanceMs)
        }

        val content = lines.joinToString("\n")
        writeAtomically(content, outputFile)
        return content
    }

    private fun formatChapterTimestamp(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun formatChapterLabel(episode: Episode): String {
        val chapterNo = episode.episodeNumber.coerceAtLeast(1)
        val cleanTitle = sanitizeSubtitleText(episode.title)
        return when {
            cleanTitle.isEmpty() -> "第${chapterNo}章"
            CHAPTER_PREFIX_REGEX.containsMatchIn(cleanTitle) -> cleanTitle
            else -> "第${chapterNo}章 $cleanTitle"
        }
    }

    private fun appendEpisodeShotsToBuilder(
        builder: StringBuilder,
        sortedShots: List<StoryboardShot>,
        baseOffsetMs: Long,
        startingCueIndex: Int,
        maxChapterDurationMs: Long?,
        durationResolverMs: (StoryboardShot) -> Long,
        speakerResolver: (StoryboardShot) -> String
    ): Int {
        if (sortedShots.isEmpty()) return startingCueIndex

        val rawDurations = sortedShots.map { durationResolverMs(it).coerceAtLeast(1L) }
        val totalRawMs = rawDurations.fold(0L) { acc, d -> safeAddDuration(acc, d) }.coerceAtLeast(1L)
        val scaleTargetDurationMs = maxChapterDurationMs?.takeIf { it > 0L && totalRawMs > it }

        var cursorMs = baseOffsetMs
        var cueIndex = startingCueIndex
        val chapterEndLimitMs = scaleTargetDurationMs?.let { limitMs ->
            safeAddDuration(baseOffsetMs, limitMs)
        }

        for (i in sortedShots.indices) {
            val shot = sortedShots[i]
            val shotStartMs = cursorMs
            val shotEndMs = if (scaleTargetDurationMs != null && chapterEndLimitMs != null) {
                if (i == sortedShots.lastIndex) {
                    chapterEndLimitMs.coerceAtLeast(shotStartMs + 1L)
                } else {
                    val remainingShots = (sortedShots.lastIndex - i).toLong()
                    val scaledMs = ((rawDurations[i].toDouble() / totalRawMs.toDouble()) * scaleTargetDurationMs.toDouble())
                        .toLong()
                        .coerceAtLeast(1L)
                    val maxAllowedEnd = (chapterEndLimitMs - remainingShots).coerceAtLeast(shotStartMs + 1L)
                    safeAddDuration(shotStartMs, scaledMs).coerceAtMost(maxAllowedEnd)
                }
            } else {
                safeAddDuration(cursorMs, rawDurations[i])
            }
            cursorMs = shotEndMs

            val effectiveDurationMs = (shotEndMs - shotStartMs).coerceAtLeast(1L)
            val cleanNarration = sanitizeSubtitleText(shot.narration)
            val cleanDialogue = sanitizeSubtitleText(shot.dialogue)
            val speaker = sanitizeSubtitleText(speakerResolver(shot))

            when {
                cleanNarration.isEmpty() && cleanDialogue.isEmpty() -> continue
                cleanNarration.isEmpty() -> {
                    val beats = splitDialogueForSrt(shot.dialogue, effectiveDurationMs)
                    if (beats.isEmpty()) continue
                    for ((beatText, startOffsetMs, endOffsetMs) in beats) {
                        val cueStartMs = safeAddDuration(shotStartMs, startOffsetMs)
                        val cueEndMs = safeAddDuration(shotStartMs, endOffsetMs).coerceAtLeast(cueStartMs + 1L)
                        val lineText = if (speaker.isNotEmpty()) "【$speaker】$beatText" else beatText
                        appendSrtCue(builder, cueIndex++, cueStartMs, cueEndMs, lineText)
                    }
                }
                cleanDialogue.isEmpty() -> {
                    val beats = splitDialogueForSrt(cleanNarration, effectiveDurationMs)
                    if (beats.isEmpty()) continue
                    for ((beatText, startOffsetMs, endOffsetMs) in beats) {
                        val cueStartMs = safeAddDuration(shotStartMs, startOffsetMs)
                        val cueEndMs = safeAddDuration(shotStartMs, endOffsetMs).coerceAtLeast(cueStartMs + 1L)
                        appendSrtCue(builder, cueIndex++, cueStartMs, cueEndMs, formatNarrationLine(beatText))
                    }
                }
                else -> {
                    if (effectiveDurationMs < 2L) {
                        val dialoguePart = if (speaker.isNotEmpty()) "【$speaker】$cleanDialogue" else cleanDialogue
                        val combined = "${formatNarrationLine(cleanNarration)}\n$dialoguePart"
                        appendSrtCue(builder, cueIndex++, shotStartMs, shotEndMs, combined)
                    } else {
                        val (narrationMs, dialogueMs) = splitNarrationAndDialogueDurationMs(
                            narrationLength = cleanNarration.length,
                            dialogueLength = cleanDialogue.length,
                            totalDurationMs = effectiveDurationMs
                        )
                        val narrationEndMs = safeAddDuration(shotStartMs, narrationMs)

                        val narrationBeats = splitDialogueForSrt(cleanNarration, narrationMs)
                        for ((beatText, startOffsetMs, endOffsetMs) in narrationBeats) {
                            val cueStartMs = safeAddDuration(shotStartMs, startOffsetMs)
                            val cueEndMs = safeAddDuration(shotStartMs, endOffsetMs)
                                .coerceAtMost(narrationEndMs)
                                .coerceAtLeast(cueStartMs + 1L)
                            appendSrtCue(builder, cueIndex++, cueStartMs, cueEndMs, formatNarrationLine(beatText))
                        }

                        val dialogueBeats = splitDialogueForSrt(shot.dialogue, dialogueMs)
                        for ((beatText, startOffsetMs, endOffsetMs) in dialogueBeats) {
                            val cueStartMs = safeAddDuration(narrationEndMs, startOffsetMs)
                            val cueEndMs = safeAddDuration(narrationEndMs, endOffsetMs)
                                .coerceAtMost(shotEndMs)
                                .coerceAtLeast(cueStartMs + 1L)
                            val lineText = if (speaker.isNotEmpty()) "【$speaker】$beatText" else beatText
                            appendSrtCue(builder, cueIndex++, cueStartMs, cueEndMs, lineText)
                        }
                    }
                }
            }
        }

        return cueIndex
    }

    internal fun splitNarrationAndDialogueDurationMs(
        narrationLength: Int,
        dialogueLength: Int,
        totalDurationMs: Long
    ): Pair<Long, Long> {
        val safeTotal = totalDurationMs.coerceAtLeast(2L)
        val nWeight = narrationLength.coerceAtLeast(1).toLong()
        val dWeight = dialogueLength.coerceAtLeast(1).toLong()
        val totalWeight = nWeight + dWeight
        val minSegmentMs = if (safeTotal >= MIN_BEAT_DURATION_MS * 2L) MIN_BEAT_DURATION_MS else 1L
        val rawNarrationMs = (safeTotal * nWeight) / totalWeight
        val narrationMs = rawNarrationMs.coerceIn(minSegmentMs, safeTotal - minSegmentMs)
        val dialogueMs = (safeTotal - narrationMs).coerceAtLeast(1L)
        return narrationMs to dialogueMs
    }

    internal fun splitDialogueForSrt(
        dialogue: String,
        durationMs: Long,
        maxCharsPerCue: Int = MAX_BEAT_CHARS
    ): List<Triple<String, Long, Long>> {
        val cleaned = sanitizeSubtitleText(dialogue)
        if (cleaned.isEmpty()) return emptyList()

        val safeDurationMs = durationMs.coerceAtLeast(1L)
        val limit = maxCharsPerCue.coerceAtLeast(1)
        val hasInternalStrongPause = cleaned.length > 1 &&
            cleaned.substring(0, cleaned.length - 1).contains(STRONG_PAUSE_REGEX)

        if (cleaned.length <= limit && !hasInternalStrongPause) {
            return listOf(Triple(cleaned, 0L, safeDurationMs))
        }

        val rawClauses = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in cleaned) {
            current.append(ch)
            if (ch in BEAT_SPLIT_PUNCTUATION) {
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
            if (clause.length <= limit) {
                boundedClauses += clause
            } else {
                var idx = 0
                while (idx < clause.length) {
                    val end = minOf(idx + limit, clause.length)
                    val chunk = clause.substring(idx, end).trim()
                    if (chunk.isNotEmpty()) {
                        boundedClauses += chunk
                    }
                    idx = end
                }
            }
        }

        if (boundedClauses.isEmpty()) {
            return listOf(Triple(cleaned, 0L, safeDurationMs))
        }

        val merged = mutableListOf<String>()
        for (clause in boundedClauses) {
            if (merged.isEmpty()) {
                merged += clause
            } else {
                val prev = merged.last()
                if ((prev.length < MIN_BEAT_CHARS || clause.length < MIN_BEAT_CHARS) &&
                    prev.length + clause.length <= limit
                ) {
                    merged[merged.lastIndex] = prev + clause
                } else {
                    merged += clause
                }
            }
        }
        if (merged.size >= 2 &&
            merged.last().length < MIN_BEAT_CHARS &&
            merged[merged.size - 2].length + merged.last().length <= limit
        ) {
            val last = merged.removeAt(merged.lastIndex)
            merged[merged.lastIndex] = merged.last() + last
        }

        if (merged.size == 1 || safeDurationMs < merged.size.toLong()) {
            return listOf(Triple(if (merged.size == 1) merged.first() else cleaned, 0L, safeDurationMs))
        }

        val minBeatMs = if (safeDurationMs >= merged.size.toLong() * MIN_BEAT_DURATION_MS) {
            MIN_BEAT_DURATION_MS
        } else {
            1L
        }
        val remainingMs = (safeDurationMs - minBeatMs * merged.size.toLong()).coerceAtLeast(0L)
        val totalWeight = merged.sumOf { it.length.coerceAtLeast(1).toLong() }.coerceAtLeast(1L)

        val result = ArrayList<Triple<String, Long, Long>>(merged.size)
        var cursorMs = 0L
        for (i in merged.indices) {
            val startMs = cursorMs
            val endMs = if (i == merged.lastIndex) {
                safeDurationMs
            } else {
                val share = (remainingMs * merged[i].length.coerceAtLeast(1).toLong()) / totalWeight
                val maxAllowedEnd = safeDurationMs - (merged.lastIndex - i).toLong()
                (startMs + minBeatMs + share).coerceIn(startMs + 1L, maxAllowedEnd)
            }
            result += Triple(merged[i], startMs, endMs)
            cursorMs = endMs
        }
        return result
    }

    fun formatSrtTimestamp(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val hours = safeMs / 3_600_000L
        val minutes = (safeMs % 3_600_000L) / 60_000L
        val seconds = (safeMs % 60_000L) / 1_000L
        val millis = safeMs % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    fun formatVttTimestamp(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val hours = safeMs / 3_600_000L
        val minutes = (safeMs % 3_600_000L) / 60_000L
        val seconds = (safeMs % 60_000L) / 1_000L
        val millis = safeMs % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    fun formatLrcTimestamp(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val minutes = safeMs / 60_000L
        val seconds = (safeMs % 60_000L) / 1_000L
        val centiseconds = (safeMs % 1_000L) / 10L
        return String.format(Locale.US, "[%02d:%02d.%02d]", minutes, seconds, centiseconds)
    }

    private fun parseTimecodeToMs(
        hours: String,
        minutes: String,
        seconds: String,
        millisRaw: String
    ): Long {
        val h = hours.toLongOrNull() ?: 0L
        val m = minutes.toLongOrNull() ?: 0L
        val s = seconds.toLongOrNull() ?: 0L
        val paddedMillis = millisRaw.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return h * 3_600_000L + m * 60_000L + s * 1_000L + paddedMillis
    }

    private fun appendVttCue(
        builder: StringBuilder,
        startMs: Long,
        endMs: Long,
        text: String
    ) {
        builder.append(formatVttTimestamp(startMs))
            .append(" --> ")
            .append(formatVttTimestamp(endMs))
            .append('\n')
            .append(text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
            .append("\n\n")
    }

    fun wrapCjkSubtitle(text: String, maxCharsPerLine: Int = 18): String {
        val cleaned = sanitizeSubtitleText(text)
        if (cleaned.isEmpty()) return ""

        val limit = maxCharsPerLine.coerceAtLeast(1)
        if (cleaned.length <= limit) return cleaned

        val minBreakPos = (limit / 3).coerceAtLeast(1)
        var splitIndex = -1
        for (i in minOf(limit, cleaned.length - 1) downTo minBreakPos) {
            if (cleaned[i - 1] in BREAK_PUNCTUATION) {
                splitIndex = i
                break
            }
        }
        if (splitIndex == -1) {
            splitIndex = limit
        }

        val firstLine = cleaned.substring(0, splitIndex).trim()
        val secondLine = cleaned.substring(splitIndex).trim()
        return if (secondLine.isEmpty()) firstLine else "$firstLine\n$secondLine"
    }

    private fun appendSrtCue(
        builder: StringBuilder,
        cueIndex: Int,
        startMs: Long,
        endMs: Long,
        text: String
    ) {
        builder.append(cueIndex)
            .append('\n')
            .append(formatSrtTimestamp(startMs))
            .append(" --> ")
            .append(formatSrtTimestamp(endMs))
            .append('\n')
            .append(text)
            .append("\n\n")
    }

    private fun formatNarrationLine(cleanedNarration: String): String {
        return if (
            cleanedNarration.startsWith("【旁白】") ||
            cleanedNarration.startsWith("[旁白]") ||
            cleanedNarration.startsWith("（旁白）") ||
            cleanedNarration.startsWith("旁白：") ||
            cleanedNarration.startsWith("旁白:")
        ) {
            cleanedNarration
        } else {
            "【旁白】$cleanedNarration"
        }
    }

    private fun sanitizeSubtitleText(raw: String): String =
        raw
            .replace(INVISIBLE_CHARS_REGEX, "")
            .replace("「", "")
            .replace("」", "")
            .replace(UNICODE_WHITESPACE_REGEX, " ")
            .trim()

    private fun safeAddDuration(baseMs: Long, deltaMs: Long): Long {
        val safeBase = baseMs.coerceAtLeast(0L)
        val safeDelta = deltaMs.coerceAtLeast(0L)
        return if (Long.MAX_VALUE - safeBase < safeDelta) Long.MAX_VALUE else safeBase + safeDelta
    }

    private fun writeAtomically(content: String, outputFile: File): File {
        require(outputFile.name.isNotBlank()) { "Output file name must not be blank" }
        require(!outputFile.exists() || !outputFile.isDirectory) {
            "Output path must not be a directory: ${outputFile.path}"
        }
        val parentDir = outputFile.parentFile
        require(parentDir == null || !parentDir.exists() || parentDir.isDirectory) {
            "Output parent path is not a directory: ${parentDir?.path}"
        }
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw IOException("Failed to create output directory: ${parentDir.path}")
        }

        val tmpFile = File(
            parentDir ?: File("."),
            ".${outputFile.name}.${System.nanoTime()}.tmp"
        )
        try {
            tmpFile.writeText(content, Charsets.UTF_8)
            moveAtomically(tmpFile, outputFile)
            return outputFile
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            return
        } catch (_: IOException) {
            // 某些文件系统不支持 ATOMIC_MOVE，回退到标准覆盖移动
        } catch (_: UnsupportedOperationException) {
            // 回退到标准覆盖移动
        }

        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            return
        } catch (_: IOException) {
            // 回退到传统文件重命名 / 拷贝
        }

        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            runCatching { source.delete() }
        }
    }
}
