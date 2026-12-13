package com.huangguo.drama.media

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Audio-First 整章切镜后的单个音频分镜片段。
 */
data class AudioFirstSegment(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long,
    val text: String,
    val clippedWavFile: File?
)

/**
 * Audio-First 整章切镜结果，包含切分模式、片段列表以及可直接入库 Room 的分镜草案列表。
 */
data class AudioFirstSplitResult(
    val totalDurationMs: Long,
    val mode: String,
    val segments: List<AudioFirstSegment>,
    val shots: List<StoryboardShot>,
    val diagnosticMessage: String? = null
)

/**
 * 「先音频后画面（Audio-First）」整章有声书自动切镜引擎。
 *
 * 纯端侧实现，无外部依赖，支持两种切镜模式：
 * - 模式 A（字幕时间码切镜）：解析 `.srt` / `.lrc` 时间轴，智能合并过短字幕为影视分镜段，
 *   并在输入为合法 PCM WAV 时按采样精确裁切独立 `.wav` 片段（`.tmp` 原子落盘）。
 * - 模式 B（纯音频静音能量切镜）：解析 16-bit PCM WAV 帧，按滑动窗口计算 RMS 振幅，
 *   在自然静音气口自动切镜并裁切独立 `.wav` 片段。
 */
object AudioFirstChapterSplitter {

    const val MODE_SRT = "srt"
    const val MODE_LRC = "lrc"
    const val MODE_SILENCE = "silence"
    const val MODE_EMPTY = "empty"

    const val DEFAULT_MIN_SHOT_MS = 3_000L
    const val DEFAULT_MAX_SHOT_MS = 10_000L
    const val DEFAULT_TARGET_SHOT_MS = 5_000L
    const val DEFAULT_SILENCE_MIN_SHOT_MS = 1_500L
    const val DEFAULT_RMS_WINDOW_MS = 50L
    const val DEFAULT_SILENCE_RMS_THRESHOLD = 0.015
    const val DEFAULT_MIN_SILENCE_MS = 350L

    private const val WAV_HEADER_SIZE = 44
    private const val PCM_FORMAT_TAG = 1
    private const val EXTENSIBLE_FORMAT_TAG = 0xFFFE
    private const val MAX_SUPPORTED_CHANNELS = 8
    private const val MAX_SUPPORTED_SAMPLE_RATE = 384_000
    private const val FULL_SCALE_16BIT = 32768.0
    private const val DEFAULT_TRAILING_LRC_DURATION_MS = 3_000L
    private const val STREAM_BUFFER_BYTES = 64 * 1024

    private val LRC_TIMESTAMP_REGEX = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
    private val LRC_OFFSET_REGEX = Regex("^\\[offset:([+-]?\\d+)\\]$", RegexOption.IGNORE_CASE)
    private val LRC_META_TAG_REGEX = Regex("^\\[[a-zA-Z]{2,}:.*\\]$")

    private val NARRATION_PREFIXES = listOf(
        "【旁白】", "[旁白]", "（旁白）", "(旁白)", "旁白：", "旁白:"
    )

    private val SHOT_SCALE_PATTERN = listOf(
        ShotScale.WS,
        ShotScale.MS,
        ShotScale.CU,
        ShotScale.OTS,
        ShotScale.MS,
        ShotScale.ECU
    )

    private val CAMERA_MOVEMENT_PATTERN = listOf(
        CameraMovement.PUSH_IN,
        CameraMovement.FIXED,
        CameraMovement.FOLLOW,
        CameraMovement.ORBIT,
        CameraMovement.PULL_OUT,
        CameraMovement.PAN_UP
    )

    private data class ParsedWavHeader(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val byteRate: Long,
        val blockAlign: Int,
        val dataOffset: Long,
        val dataSize: Long,
        val sourceFile: File
    ) {
        val totalFrames: Long
            get() = if (blockAlign > 0) dataSize / blockAlign.toLong() else 0L

        val durationMs: Long
            get() = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate.toLong() else 0L
    }

    private data class WavParseOutcome(
        val header: ParsedWavHeader?,
        val diagnosticMessage: String? = null
    )

    private data class SilenceRun(
        val startMs: Long,
        val endMs: Long
    ) {
        val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
        val midpointMs: Long get() = startMs + durationMs / 2L
    }

    /**
     * 统一入口：根据是否提供字幕内容自动路由至模式 A（SRT/LRC 切镜）或模式 B（纯音频静音切镜）。
     */
    fun splitChapterAudio(
        projectId: String,
        episodeId: String,
        sourceAudioFile: File?,
        outputDir: File,
        subtitleContent: String? = null,
        subtitleFormat: String? = null,
        minShotMs: Long = DEFAULT_MIN_SHOT_MS,
        maxShotMs: Long = DEFAULT_MAX_SHOT_MS,
        targetShotMs: Long = DEFAULT_TARGET_SHOT_MS,
        windowMs: Long = DEFAULT_RMS_WINDOW_MS,
        silenceRmsThreshold: Double = DEFAULT_SILENCE_RMS_THRESHOLD,
        minSilenceMs: Long = DEFAULT_MIN_SILENCE_MS,
        defaultProviderId: String = "local_demo",
        fallbackTotalDurationMs: Long = 0L,
        requireCompleteAudio: Boolean = false
    ): AudioFirstSplitResult {
        if (!subtitleContent.isNullOrBlank()) {
            return splitBySubtitles(
                projectId = projectId,
                episodeId = episodeId,
                subtitleContent = subtitleContent,
                sourceAudioFile = sourceAudioFile,
                outputDir = outputDir,
                subtitleFormat = subtitleFormat,
                minShotMs = minShotMs,
                maxShotMs = maxShotMs,
                defaultProviderId = defaultProviderId,
                fallbackTotalDurationMs = fallbackTotalDurationMs,
                requireCompleteAudio = requireCompleteAudio
            )
        }
        if (sourceAudioFile == null) {
            return AudioFirstSplitResult(
                totalDurationMs = fallbackTotalDurationMs.coerceAtLeast(0L),
                mode = MODE_EMPTY,
                segments = emptyList(),
                shots = emptyList()
            )
        }
        return splitBySilence(
            projectId = projectId,
            episodeId = episodeId,
            sourceWavFile = sourceAudioFile,
            outputDir = outputDir,
            targetShotMs = targetShotMs,
            maxShotMs = maxShotMs,
            minShotMs = minOf(minShotMs, DEFAULT_SILENCE_MIN_SHOT_MS).coerceAtLeast(500L),
            windowMs = windowMs,
            silenceRmsThreshold = silenceRmsThreshold,
            minSilenceMs = minSilenceMs,
            defaultProviderId = defaultProviderId
        )
    }

    /**
     * 模式 A：基于 SRT / LRC 字幕时间码进行切镜，智能合并过短字幕并在音频为合法 PCM WAV 时裁切独立片段。
     */
    fun splitBySubtitles(
        projectId: String,
        episodeId: String,
        subtitleContent: String,
        sourceAudioFile: File? = null,
        outputDir: File? = null,
        subtitleFormat: String? = null,
        minShotMs: Long = DEFAULT_MIN_SHOT_MS,
        maxShotMs: Long = DEFAULT_MAX_SHOT_MS,
        defaultProviderId: String = "local_demo",
        fallbackTotalDurationMs: Long = 0L,
        requireCompleteAudio: Boolean = false
    ): AudioFirstSplitResult {
        val wavDurationMs = sourceAudioFile?.let { safeReadWavDurationMs(it) } ?: 0L
        val effectiveFallbackTotalMs = maxOf(wavDurationMs, fallbackTotalDurationMs.coerceAtLeast(0L))

        val (resolvedMode, rawEntries) = parseSubtitlesAuto(
            subtitleContent = subtitleContent,
            subtitleFormat = subtitleFormat,
            fallbackTotalDurationMs = effectiveFallbackTotalMs
        )

        if (rawEntries.isEmpty()) {
            return AudioFirstSplitResult(
                totalDurationMs = effectiveFallbackTotalMs,
                mode = resolvedMode,
                segments = emptyList(),
                shots = emptyList()
            )
        }

        val safeMinMs = minShotMs.coerceAtLeast(500L)
        if (requireCompleteAudio) {
            val invalid = rawEntries.mapIndexedNotNull { index, entry ->
                (index + 1).takeIf { entry.startMs < 0L || entry.endMs <= entry.startMs || entry.endMs > wavDurationMs }
            }
            require(invalid.isEmpty()) { "字幕片段 ${invalid.joinToString()} 超出音频范围或时长无效，请校正时间码" }
        }
        val safeMaxMs = maxShotMs.coerceAtLeast(safeMinMs)
        val mergedEntries = mergeShortSubtitleEntries(
            entries = rawEntries,
            minShotMs = safeMinMs,
            maxShotMs = safeMaxMs
        )

        val parsedWav = if (sourceAudioFile != null && outputDir != null) {
            parsePcmWav(sourceAudioFile)
        } else {
            null
        }
        val sliceContext = if (parsedWav != null && outputDir != null && ensureOutputDir(outputDir)) {
            parsedWav to outputDir
        } else {
            null
        }

        val segments = ArrayList<AudioFirstSegment>(mergedEntries.size)
        for (i in mergedEntries.indices) {
            val entry = mergedEntries[i]
            val segIndex = i + 1
            val startMs = entry.startMs.coerceAtLeast(0L)
            val rawEndMs = entry.endMs.coerceAtLeast(startMs)
            val clampedEndMs = if (parsedWav != null && parsedWav.durationMs > 0L) {
                rawEndMs.coerceAtMost(parsedWav.durationMs).coerceAtLeast(startMs)
            } else {
                rawEndMs
            }
            val durationMs = (clampedEndMs - startMs).coerceAtLeast(0L)

            val clippedFile = if (sliceContext != null && durationMs > 0L) {
                val (wavHeader, targetDir) = sliceContext
                val targetFile = File(
                    targetDir,
                    String.format(Locale.US, "shot_%03d_%d_%d.wav", segIndex, startMs, clampedEndMs)
                )
                val sliced = sliceParsedWav(wavHeader, startMs, clampedEndMs, targetFile)
                if (sliced) targetFile else null
            } else {
                null
            }

            segments.add(
                AudioFirstSegment(
                    index = segIndex,
                    startMs = startMs,
                    endMs = clampedEndMs,
                    durationMs = durationMs,
                    text = entry.text,
                    clippedWavFile = clippedFile
                )
            )
        }

        val maxSegmentEndMs = segments.maxOfOrNull { it.endMs } ?: 0L
        val totalDurationMs = maxOf(effectiveFallbackTotalMs, maxSegmentEndMs)
        val shots = buildStoryboardShots(
            projectId = projectId,
            episodeId = episodeId,
            segments = segments,
            defaultProviderId = defaultProviderId
        )

        return AudioFirstSplitResult(
            totalDurationMs = totalDurationMs,
            mode = resolvedMode,
            segments = segments,
            shots = shots
        )
    }

    /**
     * 模式 B：基于 16-bit PCM WAV 静音能量自动寻找自然气口切镜，并裁切独立 `.wav` 片段。
     */
    fun splitBySilence(
        projectId: String,
        episodeId: String,
        sourceWavFile: File,
        outputDir: File,
        targetShotMs: Long = DEFAULT_TARGET_SHOT_MS,
        maxShotMs: Long = DEFAULT_MAX_SHOT_MS,
        minShotMs: Long = DEFAULT_SILENCE_MIN_SHOT_MS,
        windowMs: Long = DEFAULT_RMS_WINDOW_MS,
        silenceRmsThreshold: Double = DEFAULT_SILENCE_RMS_THRESHOLD,
        minSilenceMs: Long = DEFAULT_MIN_SILENCE_MS,
        defaultProviderId: String = "local_demo"
    ): AudioFirstSplitResult {
        val parseOutcome = parsePcmWavWithDiagnostic(sourceWavFile)
        val parsedWav = parseOutcome.header
        if (parsedWav == null) {
            return AudioFirstSplitResult(
                totalDurationMs = 0L,
                mode = MODE_SILENCE,
                segments = emptyList(),
                shots = emptyList(),
                diagnosticMessage = parseOutcome.diagnosticMessage
                    ?: "音频文件不是合法的 16-bit PCM WAV，无法执行静音能量切镜"
            )
        }
        if (parsedWav.bitsPerSample != 16) {
            return AudioFirstSplitResult(
                totalDurationMs = parsedWav.durationMs,
                mode = MODE_SILENCE,
                segments = emptyList(),
                shots = emptyList(),
                diagnosticMessage = "静音切镜仅支持 16-bit PCM WAV，当前输入为 ${parsedWav.bitsPerSample}-bit PCM WAV（${parsedWav.sampleRate}Hz/${parsedWav.channels}ch），请先转码为 16-bit PCM WAV"
            )
        }
        if (parsedWav.durationMs <= 0L) {
            return AudioFirstSplitResult(
                totalDurationMs = 0L,
                mode = MODE_SILENCE,
                segments = emptyList(),
                shots = emptyList(),
                diagnosticMessage = "WAV 音频数据区有效时长为 0ms，无法执行静音能量切镜"
            )
        }

        val safeWindowMs = windowMs.coerceIn(10L, 500L)
        val safeMinSilenceMs = minSilenceMs.coerceAtLeast(safeWindowMs)
        val safeThreshold = if (silenceRmsThreshold.isFinite()) {
            silenceRmsThreshold.coerceIn(0.0, 1.0)
        } else {
            DEFAULT_SILENCE_RMS_THRESHOLD
        }
        val safeMinShotMs = minShotMs.coerceAtLeast(safeWindowMs * 2L)
        val safeTargetShotMs = targetShotMs.coerceAtLeast(safeMinShotMs)
        val safeMaxShotMs = maxShotMs.coerceAtLeast(safeTargetShotMs)

        val windowRmsList = computeWindowRms16Bit(parsedWav, safeWindowMs)
        val totalDurationMs = parsedWav.durationMs

        val silenceRuns = detectSilenceRuns(
            windowRmsList = windowRmsList,
            windowMs = safeWindowMs,
            totalDurationMs = totalDurationMs,
            silenceRmsThreshold = safeThreshold,
            minSilenceMs = safeMinSilenceMs
        )

        val cutPointsMs = chooseCutPoints(
            totalDurationMs = totalDurationMs,
            silenceRuns = silenceRuns,
            windowRmsList = windowRmsList,
            windowMs = safeWindowMs,
            minShotMs = safeMinShotMs,
            targetShotMs = safeTargetShotMs,
            maxShotMs = safeMaxShotMs
        )

        val canSlice = ensureOutputDir(outputDir)
        val boundaries = buildList {
            add(0L)
            addAll(cutPointsMs)
            add(totalDurationMs)
        }

        val segments = ArrayList<AudioFirstSegment>(boundaries.size - 1)
        var segIndex = 1
        for (i in 0 until boundaries.lastIndex) {
            val startMs = boundaries[i].coerceIn(0L, totalDurationMs)
            val endMs = boundaries[i + 1].coerceIn(startMs, totalDurationMs)
            val durationMs = endMs - startMs
            if (durationMs <= 0L) continue

            val clippedFile = if (canSlice) {
                val targetFile = File(
                    outputDir,
                    String.format(Locale.US, "shot_%03d_%d_%d.wav", segIndex, startMs, endMs)
                )
                val sliced = sliceParsedWav(parsedWav, startMs, endMs, targetFile)
                if (sliced) targetFile else null
            } else {
                null
            }

            segments.add(
                AudioFirstSegment(
                    index = segIndex,
                    startMs = startMs,
                    endMs = endMs,
                    durationMs = durationMs,
                    text = "",
                    clippedWavFile = clippedFile
                )
            )
            segIndex++
        }

        val shots = buildStoryboardShots(
            projectId = projectId,
            episodeId = episodeId,
            segments = segments,
            defaultProviderId = defaultProviderId
        )

        return AudioFirstSplitResult(
            totalDurationMs = totalDurationMs,
            mode = MODE_SILENCE,
            segments = segments,
            shots = shots
        )
    }

    /**
     * 解析标准 LRC 时间轴文本（支持 `[mm:ss.xx]`、`[mm:ss.xxx]`、`[mm:ss]` 及同行多时间戳、可选 `[offset:ms]`）。
     */
    fun parseLrcEntries(
        lrcContent: String,
        fallbackTotalDurationMs: Long = 0L
    ): List<ParsedSrtEntry> {
        val normalized = lrcContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        if (normalized.isBlank()) return emptyList()

        var offsetMs = 0L
        val rawTimedLines = mutableListOf<Pair<Long, String>>()

        for (rawLine in normalized.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            val offsetMatch = LRC_OFFSET_REGEX.matchEntire(line)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                continue
            }

            val matches = LRC_TIMESTAMP_REGEX.findAll(line).toList()
            if (matches.isEmpty()) {
                if (LRC_META_TAG_REGEX.matches(line)) continue
                continue
            }

            val text = line.replace(LRC_TIMESTAMP_REGEX, "").trim()
            for (match in matches) {
                val minutes = match.groupValues[1].toLongOrNull() ?: 0L
                val seconds = match.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = match.groupValues[3]
                val millis = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val tsMs = (minutes * 60_000L + seconds * 1_000L + millis - offsetMs).coerceAtLeast(0L)
                rawTimedLines.add(tsMs to text)
            }
        }

        if (rawTimedLines.isEmpty()) return emptyList()
        rawTimedLines.sortBy { it.first }

        val entries = mutableListOf<ParsedSrtEntry>()
        for (i in rawTimedLines.indices) {
            val (startMs, text) = rawTimedLines[i]
            if (text.isBlank()) continue

            val nextTimestampMs = if (i + 1 < rawTimedLines.size) {
                rawTimedLines[i + 1].first
            } else {
                null
            }
            val endMs = when {
                nextTimestampMs != null && nextTimestampMs > startMs -> nextTimestampMs
                fallbackTotalDurationMs > startMs -> fallbackTotalDurationMs
                else -> startMs + DEFAULT_TRAILING_LRC_DURATION_MS
            }

            entries.add(
                ParsedSrtEntry(
                    index = entries.size + 1,
                    startMs = startMs,
                    endMs = endMs,
                    text = text
                )
            )
        }

        return entries
    }

    /**
     * 按采样精确裁切 PCM WAV 文件的 `[startMs, endMs]` 区间并经 `.tmp` 原子落盘到 [outputWav]。
     *
     * 若输入非合法 PCM WAV、时间区间无效或落盘失败，安全返回 `false`。
     */
    fun slicePcmWav(
        sourceWav: File,
        startMs: Long,
        endMs: Long,
        outputWav: File
    ): Boolean {
        val parsed = parsePcmWav(sourceWav) ?: return false
        return sliceParsedWav(parsed, startMs, endMs, outputWav)
    }

    private fun parseSubtitlesAuto(
        subtitleContent: String,
        subtitleFormat: String?,
        fallbackTotalDurationMs: Long
    ): Pair<String, List<ParsedSrtEntry>> {
        if (subtitleContent.isBlank()) {
            return MODE_EMPTY to emptyList()
        }
        val normalizedFormat = subtitleFormat?.trim()?.lowercase(Locale.US).orEmpty()
        return when (normalizedFormat) {
            "srt" -> MODE_SRT to SrtSubtitleExporter.parseSrtEntries(subtitleContent)
            "lrc" -> MODE_LRC to parseLrcEntries(subtitleContent, fallbackTotalDurationMs)
            else -> {
                if (subtitleContent.contains("-->")) {
                    val srtEntries = SrtSubtitleExporter.parseSrtEntries(subtitleContent)
                    if (srtEntries.isNotEmpty()) {
                        MODE_SRT to srtEntries
                    } else {
                        val lrcEntries = parseLrcEntries(subtitleContent, fallbackTotalDurationMs)
                        if (lrcEntries.isNotEmpty()) MODE_LRC to lrcEntries else MODE_SRT to emptyList()
                    }
                } else {
                    val lrcEntries = parseLrcEntries(subtitleContent, fallbackTotalDurationMs)
                    if (lrcEntries.isNotEmpty()) {
                        MODE_LRC to lrcEntries
                    } else {
                        val srtEntries = SrtSubtitleExporter.parseSrtEntries(subtitleContent)
                        if (srtEntries.isNotEmpty()) MODE_SRT to srtEntries else MODE_LRC to emptyList()
                    }
                }
            }
        }
    }

    private fun mergeShortSubtitleEntries(
        entries: List<ParsedSrtEntry>,
        minShotMs: Long,
        maxShotMs: Long
    ): List<ParsedSrtEntry> {
        val sorted = entries
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy<ParsedSrtEntry> { it.startMs }.thenBy { it.endMs })
        if (sorted.isEmpty()) return emptyList()

        val merged = mutableListOf<ParsedSrtEntry>()
        var currentStart = sorted.first().startMs.coerceAtLeast(0L)
        var currentEnd = sorted.first().endMs.coerceAtLeast(currentStart)
        val currentTexts = mutableListOf(sorted.first().text.trim())

        for (i in 1 until sorted.size) {
            val next = sorted[i]
            val nextStart = next.startMs.coerceAtLeast(0L)
            val nextEnd = next.endMs.coerceAtLeast(nextStart)
            val currentDuration = (currentEnd - currentStart).coerceAtLeast(0L)
            val candidateEnd = maxOf(currentEnd, nextEnd)
            val candidateDuration = (candidateEnd - currentStart).coerceAtLeast(0L)

            val shouldMerge = currentDuration < minShotMs && candidateDuration <= maxShotMs
            if (shouldMerge) {
                currentEnd = candidateEnd
                currentTexts.add(next.text.trim())
            } else {
                merged.add(
                    ParsedSrtEntry(
                        index = merged.size + 1,
                        startMs = currentStart,
                        endMs = currentEnd,
                        text = joinSegmentTexts(currentTexts)
                    )
                )
                currentStart = nextStart
                currentEnd = nextEnd
                currentTexts.clear()
                currentTexts.add(next.text.trim())
            }
        }

        merged.add(
            ParsedSrtEntry(
                index = merged.size + 1,
                startMs = currentStart,
                endMs = currentEnd,
                text = joinSegmentTexts(currentTexts)
            )
        )

        // 若最后一段过短且合并回前一段不超过 maxShotMs，则向前吸收避免孤立碎镜
        if (merged.size >= 2) {
            val last = merged.last()
            val prev = merged[merged.size - 2]
            val lastDuration = (last.endMs - last.startMs).coerceAtLeast(0L)
            val combinedDuration = (maxOf(prev.endMs, last.endMs) - prev.startMs).coerceAtLeast(0L)
            if (lastDuration < minShotMs && combinedDuration <= maxShotMs) {
                merged.removeAt(merged.lastIndex)
                merged[merged.lastIndex] = ParsedSrtEntry(
                    index = merged.size,
                    startMs = prev.startMs,
                    endMs = maxOf(prev.endMs, last.endMs),
                    text = joinSegmentTexts(listOf(prev.text, last.text))
                )
            }
        }

        return merged
    }

    private fun joinSegmentTexts(parts: List<String>): String {
        val cleaned = parts.map { it.replace("\n", " ").trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return ""
        val builder = StringBuilder()
        for (part in cleaned) {
            if (builder.isNotEmpty()) {
                val lastChar = builder[builder.length - 1]
                val needsSeparator = lastChar !in setOf('。', '！', '？', '，', '；', '.', '!', '?', ',', ';', ' ')
                if (needsSeparator) {
                    builder.append(' ')
                }
            }
            builder.append(part)
        }
        return builder.toString()
    }

    private fun computeWindowRms16Bit(wav: ParsedWavHeader, windowMs: Long): DoubleArray {
        val framesPerWindow = ((wav.sampleRate.toLong() * windowMs) / 1000L).coerceAtLeast(1L)
        val totalFrames = wav.totalFrames.coerceAtLeast(0L)
        if (totalFrames <= 0L) return DoubleArray(0)

        val windowCountLong = ((totalFrames + framesPerWindow - 1L) / framesPerWindow).coerceAtLeast(1L)
        if (windowCountLong > Int.MAX_VALUE.toLong()) return DoubleArray(0)
        val windowCount = windowCountLong.toInt()
        val rmsArray = DoubleArray(windowCount)
        val channels = wav.channels
        val blockAlign = wav.blockAlign
        if (blockAlign <= 0 || channels <= 0) return DoubleArray(0)

        val bufferBytes = (STREAM_BUFFER_BYTES / blockAlign).coerceAtLeast(1) * blockAlign
        val buffer = ByteArray(bufferBytes)

        try {
            RandomAccessFile(wav.sourceFile, "r").use { raf ->
                raf.seek(wav.dataOffset)
                var remainingBytes = wav.dataSize
                var carryover = 0
                var currentWindowIndex = 0
                var framesInCurrentWindow = 0L
                var sumSquares = 0.0
                var sampleCount = 0L

                while (remainingBytes > 0L && currentWindowIndex < windowCount) {
                    val maxRead = (buffer.size - carryover).toLong()
                    val toRead = minOf(remainingBytes, maxRead).toInt()
                    val bytesRead = raf.read(buffer, carryover, toRead)
                    if (bytesRead <= 0) break

                    remainingBytes -= bytesRead.toLong()
                    val validBytes = carryover + bytesRead
                    val completeFrames = validBytes / blockAlign
                    val consumedBytes = completeFrames * blockAlign

                    for (f in 0 until completeFrames) {
                        val frameOffset = f * blockAlign
                        for (ch in 0 until channels) {
                            val sampleOffset = frameOffset + ch * 2
                            if (sampleOffset + 1 >= consumedBytes) break
                            val low = buffer[sampleOffset].toInt() and 0xFF
                            val high = buffer[sampleOffset + 1].toInt()
                            val sample = ((high shl 8) or low).toShort().toDouble()
                            val normalized = sample / FULL_SCALE_16BIT
                            sumSquares += normalized * normalized
                            sampleCount++
                        }

                        framesInCurrentWindow++
                        if (framesInCurrentWindow >= framesPerWindow) {
                            if (currentWindowIndex < windowCount) {
                                rmsArray[currentWindowIndex] =
                                    if (sampleCount > 0L) sqrt(sumSquares / sampleCount.toDouble()) else 0.0
                                currentWindowIndex++
                            }
                            framesInCurrentWindow = 0L
                            sumSquares = 0.0
                            sampleCount = 0L
                        }
                    }

                    carryover = validBytes - consumedBytes
                    if (carryover > 0) {
                        System.arraycopy(buffer, consumedBytes, buffer, 0, carryover)
                    }
                }

                if (framesInCurrentWindow > 0L && currentWindowIndex < windowCount) {
                    rmsArray[currentWindowIndex] =
                        if (sampleCount > 0L) sqrt(sumSquares / sampleCount.toDouble()) else 0.0
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return DoubleArray(0)
        }

        return rmsArray
    }

    private fun detectSilenceRuns(
        windowRmsList: DoubleArray,
        windowMs: Long,
        totalDurationMs: Long,
        silenceRmsThreshold: Double,
        minSilenceMs: Long
    ): List<SilenceRun> {
        if (windowRmsList.isEmpty()) return emptyList()

        val runs = mutableListOf<SilenceRun>()
        var runStartWindow = -1

        for (i in windowRmsList.indices) {
            val isSilent = windowRmsList[i] < silenceRmsThreshold
            if (isSilent) {
                if (runStartWindow < 0) {
                    runStartWindow = i
                }
            } else if (runStartWindow >= 0) {
                val startMs = (runStartWindow.toLong() * windowMs).coerceAtMost(totalDurationMs)
                val endMs = (i.toLong() * windowMs).coerceAtMost(totalDurationMs)
                if (endMs - startMs >= minSilenceMs) {
                    runs.add(SilenceRun(startMs = startMs, endMs = endMs))
                }
                runStartWindow = -1
            }
        }

        if (runStartWindow >= 0) {
            val startMs = (runStartWindow.toLong() * windowMs).coerceAtMost(totalDurationMs)
            val endMs = totalDurationMs
            if (endMs - startMs >= minSilenceMs) {
                runs.add(SilenceRun(startMs = startMs, endMs = endMs))
            }
        }

        return runs
    }

    private fun chooseCutPoints(
        totalDurationMs: Long,
        silenceRuns: List<SilenceRun>,
        windowRmsList: DoubleArray,
        windowMs: Long,
        minShotMs: Long,
        targetShotMs: Long,
        maxShotMs: Long
    ): List<Long> {
        if (totalDurationMs <= minShotMs) return emptyList()

        // 过滤片头与片尾的边界静音，只保留内部气口作为候选切点
        val internalMidpoints = silenceRuns
            .filter { it.startMs > 0L && it.endMs < totalDurationMs }
            .map { it.midpointMs }
            .filter { it in 1L until totalDurationMs }
            .distinct()
            .sorted()

        val cutPoints = mutableListOf<Long>()
        var cursorMs = 0L

        while (cursorMs < totalDurationMs) {
            val remainingMs = totalDurationMs - cursorMs
            if (remainingMs <= targetShotMs) {
                break
            }

            val minCutMs = cursorMs + minShotMs
            val maxCutMs = minOf(cursorMs + maxShotMs, totalDurationMs - 1L)
            val idealCutMs = cursorMs + targetShotMs

            val candidates = internalMidpoints.filter { it in minCutMs..maxCutMs }
            val chosenCutMs = if (candidates.isNotEmpty()) {
                // 选择最接近 targetShotMs 且不会让尾段过短的静音切点
                candidates.minWithOrNull(
                    compareBy<Long> { abs(it - idealCutMs) }.thenBy { it }
                )
            } else if (remainingMs <= maxShotMs) {
                // 区间内无静音气口但剩余时长未超过 maxShotMs，保持完整镜头
                null
            } else {
                // 超长无静音段：在 [minCutMs, maxCutMs] 内挑选 RMS 最低的窗口中心切分
                findLowestEnergyCutMs(
                    windowRmsList = windowRmsList,
                    windowMs = windowMs,
                    minCutMs = minCutMs,
                    maxCutMs = maxCutMs,
                    idealCutMs = idealCutMs
                )
            }

            if (chosenCutMs == null || chosenCutMs <= cursorMs || chosenCutMs >= totalDurationMs) {
                break
            }
            if (totalDurationMs - chosenCutMs < minShotMs && remainingMs <= maxShotMs) {
                break
            }

            cutPoints.add(chosenCutMs)
            cursorMs = chosenCutMs
        }

        return cutPoints
    }

    private fun findLowestEnergyCutMs(
        windowRmsList: DoubleArray,
        windowMs: Long,
        minCutMs: Long,
        maxCutMs: Long,
        idealCutMs: Long
    ): Long {
        if (windowRmsList.isEmpty() || windowMs <= 0L) {
            return idealCutMs.coerceIn(minCutMs, maxCutMs)
        }
        val startIdx = (minCutMs / windowMs).toInt().coerceIn(0, windowRmsList.lastIndex)
        val endIdx = (maxCutMs / windowMs).toInt().coerceIn(startIdx, windowRmsList.lastIndex)
        var bestIdx = startIdx
        var bestRms = Double.POSITIVE_INFINITY
        var bestDist = Long.MAX_VALUE

        for (idx in startIdx..endIdx) {
            val rms = windowRmsList[idx]
            val centerMs = idx.toLong() * windowMs + windowMs / 2L
            val dist = abs(centerMs - idealCutMs)
            if (rms < bestRms - 1e-6 || (abs(rms - bestRms) <= 1e-6 && dist < bestDist)) {
                bestRms = rms
                bestDist = dist
                bestIdx = idx
            }
        }

        val chosen = bestIdx.toLong() * windowMs + windowMs / 2L
        return chosen.coerceIn(minCutMs, maxCutMs)
    }

    private fun buildStoryboardShots(
        projectId: String,
        episodeId: String,
        segments: List<AudioFirstSegment>,
        defaultProviderId: String
    ): List<StoryboardShot> {
        val now = System.currentTimeMillis()
        return segments.mapIndexed { idx, segment ->
            val scale = SHOT_SCALE_PATTERN[idx % SHOT_SCALE_PATTERN.size]
            val movement = CAMERA_MOVEMENT_PATTERN[idx % CAMERA_MOVEMENT_PATTERN.size]
            val durationSeconds = ((segment.durationMs + 500L) / 1000L).toInt().coerceAtLeast(1)
            val (narration, dialogue) = classifyTextTrack(segment.text)
            val timeRangeLabel = "${formatCompactTimestamp(segment.startMs)}-${formatCompactTimestamp(segment.endMs)}"
            val visualPrompt = if (segment.text.isNotBlank()) {
                val preview = segment.text.replace("\n", " ").trim().take(80)
                "[待AI补全画面] 音频片段#${segment.index}（$timeRangeLabel，${scale.label}/${movement.label}）：$preview"
            } else {
                "[待AI补全画面] 纯音频静音切镜片段#${segment.index}（$timeRangeLabel，${durationSeconds}秒，${scale.label}/${movement.label}）"
            }
            val emotionMood = inferEmotionMood(segment.text)

            StoryboardShot(
                id = "shot_${episodeId}_${segment.index}_${UUID.randomUUID().toString().take(8)}",
                episodeId = episodeId,
                projectId = projectId,
                shotIndex = segment.index,
                scale = scale,
                cameraMovement = movement,
                visualPrompt = visualPrompt,
                dialogue = dialogue,
                emotionMood = emotionMood,
                durationSeconds = durationSeconds,
                providerId = defaultProviderId,
                status = ShotStatus.DRAFT,
                updatedAt = now,
                localAudioPath = segment.clippedWavFile?.absolutePath.orEmpty(),
                audioDurationMs = segment.durationMs.coerceAtLeast(0L),
                narration = narration
            )
        }
    }

    private fun classifyTextTrack(rawText: String): Pair<String, String> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return "" to ""

        for (prefix in NARRATION_PREFIXES) {
            if (trimmed.startsWith(prefix)) {
                val cleaned = trimmed.removePrefix(prefix).trim()
                return (cleaned.ifEmpty { trimmed }) to ""
            }
        }

        val looksLikeDialogue = trimmed.contains('“') ||
            trimmed.contains('”') ||
            trimmed.contains('「') ||
            trimmed.contains('」') ||
            trimmed.contains('"') ||
            (trimmed.startsWith("【") && trimmed.indexOf('】') in 2..12) ||
            (trimmed.indexOfFirst { it == '：' || it == ':' } in 1..10)

        return if (looksLikeDialogue) {
            "" to trimmed
        } else {
            trimmed to ""
        }
    }

    private fun inferEmotionMood(text: String): String {
        return when {
            text.contains('！') || text.contains('!') -> "高潮冲突"
            text.contains('？') || text.contains('?') -> "紧张悬念"
            else -> "叙事推进"
        }
    }

    private fun formatCompactTimestamp(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val minutes = safeMs / 60_000L
        val seconds = (safeMs % 60_000L) / 1_000L
        val tenths = (safeMs % 1_000L) / 100L
        return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
    }

    @OptIn(UnstableApi::class)
    private fun safeReadWavDurationMs(file: File): Long {
        return try {
            GainAndFadeAudioProcessor.readWavDurationMs(file)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0L
        }
    }

    private fun parsePcmWav(file: File): ParsedWavHeader? = parsePcmWavWithDiagnostic(file).header

    private fun parsePcmWavWithDiagnostic(file: File): WavParseOutcome {
        if (!file.exists() || !file.isFile || !file.canRead()) {
            return WavParseOutcome(
                header = null,
                diagnosticMessage = "音频文件不存在或不可读：${file.name}"
            )
        }
        val fileLength = file.length()
        if (fileLength < WAV_HEADER_SIZE.toLong()) {
            return WavParseOutcome(
                header = null,
                diagnosticMessage = "音频文件体积不足 44 字节（实际 $fileLength 字节），不是合法的 16-bit PCM WAV"
            )
        }

        return try {
            RandomAccessFile(file, "r").use { raf ->
                val riffHeader = ByteArray(12)
                raf.readFully(riffHeader)
                if (String(riffHeader, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                    String(riffHeader, 8, 4, Charsets.US_ASCII) != "WAVE"
                ) {
                    return@use WavParseOutcome(
                        header = null,
                        diagnosticMessage = "音频文件不是标准 RIFF/WAVE 格式，静音切镜仅支持 16-bit PCM WAV"
                    )
                }

                var fmtFound = false
                var isPcmFormat = false
                var audioFormat = -1
                var channels = 0
                var sampleRate = 0
                var byteRate = 0L
                var blockAlign = 0
                var bitsPerSample = 0
                var dataChunkOffset = -1L
                var dataChunkSize = 0L

                val chunkHeader = ByteArray(8)
                var cursor = 12L
                while (cursor + 8L <= fileLength) {
                    raf.seek(cursor)
                    raf.readFully(chunkHeader)
                    val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                    val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .int.toLong() and 0xFFFFFFFFL
                    val chunkDataStart = cursor + 8L

                    when (chunkId) {
                        "fmt " -> {
                            fmtFound = true
                            if (chunkSize >= 16L && chunkDataStart + 16L <= fileLength) {
                                val fmtReadLen = minOf(chunkSize, 40L, fileLength - chunkDataStart).toInt()
                                val fmtBytes = ByteArray(fmtReadLen)
                                raf.readFully(fmtBytes)
                                val fmtBuf = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                                audioFormat = fmtBuf.getShort(0).toInt() and 0xFFFF
                                channels = fmtBuf.getShort(2).toInt() and 0xFFFF
                                sampleRate = fmtBuf.getInt(4)
                                byteRate = fmtBuf.getInt(8).toLong() and 0xFFFFFFFFL
                                blockAlign = fmtBuf.getShort(12).toInt() and 0xFFFF
                                bitsPerSample = fmtBuf.getShort(14).toInt() and 0xFFFF
                                isPcmFormat = when (audioFormat) {
                                    PCM_FORMAT_TAG -> true
                                    EXTENSIBLE_FORMAT_TAG -> {
                                        chunkSize >= 40L &&
                                            fmtReadLen >= 26 &&
                                            (fmtBuf.getShort(24).toInt() and 0xFFFF) == PCM_FORMAT_TAG
                                    }
                                    else -> false
                                }
                            }
                        }
                        "data" -> {
                            dataChunkOffset = cursor
                            dataChunkSize = chunkSize
                        }
                    }

                    if (fmtFound && dataChunkOffset >= 0L) break
                    val paddedSize = chunkSize + (chunkSize and 1L)
                    val nextCursor = chunkDataStart + paddedSize
                    if (nextCursor <= cursor || nextCursor > fileLength) break
                    cursor = nextCursor
                }

                if (!fmtFound) {
                    return@use WavParseOutcome(
                        header = null,
                        diagnosticMessage = "WAV 文件缺少 fmt 格式块，无法识别是否为 16-bit PCM WAV"
                    )
                }
                if (!isPcmFormat) {
                    return@use WavParseOutcome(
                        header = null,
                        diagnosticMessage = "不支持的 WAV 编码格式（audioFormat=$audioFormat），仅支持线性 PCM（16-bit PCM WAV），请先转码"
                    )
                }
                if (channels !in 1..MAX_SUPPORTED_CHANNELS ||
                    sampleRate !in 1..MAX_SUPPORTED_SAMPLE_RATE ||
                    bitsPerSample <= 0 ||
                    bitsPerSample % 8 != 0
                ) {
                    return@use WavParseOutcome(
                        header = null,
                        diagnosticMessage = "不支持的 WAV 参数（sampleRate=$sampleRate, channels=$channels, bitsPerSample=$bitsPerSample），需要标准 16-bit PCM WAV"
                    )
                }
                if (dataChunkOffset < 0L) {
                    return@use WavParseOutcome(
                        header = null,
                        diagnosticMessage = "WAV 文件缺少 data 音频数据块，无法切镜"
                    )
                }

                val effectiveBlockAlign = if (blockAlign > 0) blockAlign else channels * (bitsPerSample / 8)
                if (effectiveBlockAlign <= 0) {
                    return@use WavParseOutcome(
                        header = null,
                        diagnosticMessage = "WAV 帧对齐参数 blockAlign 无效"
                    )
                }

                val pcmStart = dataChunkOffset + 8L
                val availableDataBytes = minOf(dataChunkSize, (fileLength - pcmStart).coerceAtLeast(0L))
                val alignedDataBytes = availableDataBytes - (availableDataBytes % effectiveBlockAlign.toLong())
                if (alignedDataBytes <= 0L) {
                    return@use WavParseOutcome(
                        header = null,
                        diagnosticMessage = "WAV data 音频数据区为空，无法执行切镜"
                    )
                }

                val effectiveByteRate = if (byteRate > 0L) {
                    byteRate
                } else {
                    sampleRate.toLong() * effectiveBlockAlign.toLong()
                }

                WavParseOutcome(
                    header = ParsedWavHeader(
                        sampleRate = sampleRate,
                        channels = channels,
                        bitsPerSample = bitsPerSample,
                        byteRate = effectiveByteRate,
                        blockAlign = effectiveBlockAlign,
                        dataOffset = pcmStart,
                        dataSize = alignedDataBytes,
                        sourceFile = file
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WavParseOutcome(
                header = null,
                diagnosticMessage = "读取 WAV 文件头失败：${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    private fun sliceParsedWav(
        parsed: ParsedWavHeader,
        startMs: Long,
        endMs: Long,
        outputWav: File
    ): Boolean {
        if (outputWav.name.isBlank()) return false
        if (outputWav.exists() && outputWav.isDirectory) return false
        val parentDir = outputWav.parentFile
        if (parentDir != null && parentDir.exists() && !parentDir.isDirectory) return false

        val safeStartMs = startMs.coerceAtLeast(0L)
        val safeEndMs = endMs.coerceAtLeast(safeStartMs)
        if (safeEndMs <= safeStartMs) return false

        val totalFrames = parsed.totalFrames
        if (totalFrames <= 0L) return false

        val startFrame = ((safeStartMs * parsed.sampleRate.toLong()) / 1000L).coerceIn(0L, totalFrames)
        val endFrame = ((safeEndMs * parsed.sampleRate.toLong()) / 1000L).coerceIn(startFrame, totalFrames)
        val sliceFrames = endFrame - startFrame
        if (sliceFrames <= 0L) return false

        val sliceDataBytesLong = sliceFrames * parsed.blockAlign.toLong()
        if (sliceDataBytesLong <= 0L || sliceDataBytesLong > Int.MAX_VALUE.toLong() - WAV_HEADER_SIZE.toLong()) {
            return false
        }
        val sliceDataBytes = sliceDataBytesLong.toInt()
        val srcOffset = parsed.dataOffset + startFrame * parsed.blockAlign.toLong()
        val dataEndOffset = parsed.dataOffset + parsed.dataSize
        if (srcOffset < parsed.dataOffset || srcOffset + sliceDataBytesLong > dataEndOffset) {
            return false
        }

        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            return false
        }

        val tempOut = File(
            parentDir ?: File("."),
            ".${outputWav.name}.${System.nanoTime()}.tmp"
        )
        return try {
            RandomAccessFile(parsed.sourceFile, "r").use { raf ->
                val inChannel = raf.channel
                FileOutputStream(tempOut).use { fos ->
                    val outChannel = fos.channel
                    val headerBuf = ByteBuffer.wrap(
                        buildPcmWavHeader(
                            sampleRate = parsed.sampleRate,
                            channels = parsed.channels,
                            bitsPerSample = parsed.bitsPerSample,
                            dataSizeBytes = sliceDataBytes
                        )
                    )
                    while (headerBuf.hasRemaining()) {
                        outChannel.write(headerBuf)
                    }

                    var position = srcOffset
                    var remaining = sliceDataBytesLong
                    var fallbackBuf: ByteBuffer? = null
                    while (remaining > 0L) {
                        val transferred = inChannel.transferTo(position, remaining, outChannel)
                        if (transferred > 0L) {
                            position += transferred
                            remaining -= transferred
                        } else {
                            val buf = fallbackBuf ?: ByteBuffer.allocate(STREAM_BUFFER_BYTES).also {
                                fallbackBuf = it
                            }
                            buf.clear()
                            if (remaining < buf.capacity().toLong()) {
                                buf.limit(remaining.toInt())
                            }
                            val read = inChannel.read(buf, position)
                            if (read <= 0) {
                                throw IOException("读取源 WAV 数据提前结束（offset=$position）")
                            }
                            buf.flip()
                            while (buf.hasRemaining()) {
                                outChannel.write(buf)
                            }
                            position += read.toLong()
                            remaining -= read.toLong()
                        }
                    }
                }
            }
            moveFileAtomically(tempOut, outputWav)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        } finally {
            if (tempOut.exists()) {
                runCatching { tempOut.delete() }
            }
        }
    }

    private fun buildPcmWavHeader(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        dataSizeBytes: Int
    ): ByteArray {
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        return ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSizeBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(PCM_FORMAT_TAG.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSizeBytes)
        }.array()
    }

    private fun ensureOutputDir(dir: File): Boolean {
        if (dir.exists()) return dir.isDirectory
        return try {
            dir.mkdirs() || dir.isDirectory
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun moveFileAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            return
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // 部分文件系统不支持 ATOMIC_MOVE，回退到标准覆盖移动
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // 回退到传统文件重命名 / 拷贝
        }

        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            runCatching { source.delete() }
        }
    }
}
