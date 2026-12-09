package com.huangguo.drama.media

import com.huangguo.drama.domain.model.StoryboardShot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * 标准 UTF-8 SRT 字幕文件导出器。
 *
 * 按分镜序号累加时间轴，自动跳过空台词镜头但保留其时长推进，
 * 清理全角引号并对超长中文台词做最多两行的智能折行。
 */
object SrtSubtitleExporter {

    private const val MAX_BEAT_CHARS = 16
    private const val MIN_BEAT_CHARS = 6
    private const val MIN_BEAT_DURATION_MS = 450L

    private val BREAK_PUNCTUATION = setOf(
        '，', '。', '！', '？', '；', '、', '：',
        ',', '.', '!', '?', ';', ':', ' '
    )

    private val BEAT_SPLIT_PUNCTUATION = setOf('。', '！', '？', '!', '?', '；', ';', '，', ',')
    private val STRONG_PAUSE_REGEX = Regex("[。！？!?；;]")
    private val INVISIBLE_CHARS_REGEX = Regex("[\u200B-\u200D\uFEFF]")
    private val UNICODE_WHITESPACE_REGEX = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")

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

            val subtitleText = wrapCjkSubtitle(shot.dialogue)
            if (subtitleText.isEmpty()) continue

            builder.append(cueIndex)
                .append('\n')
                .append(formatSrtTimestamp(startMs))
                .append(" --> ")
                .append(formatSrtTimestamp(endMs))
                .append('\n')
                .append(subtitleText)
                .append("\n\n")
            cueIndex++
        }

        return writeAtomically(builder.toString(), outputFile)
    }

    fun exportEpisodeToSrt(
        shots: List<StoryboardShot>,
        durationResolverMs: (StoryboardShot) -> Long = { it.durationSeconds.coerceAtLeast(1) * 1000L },
        speakerResolver: (StoryboardShot) -> String = { "" },
        outputFile: File
    ): File {
        val sortedShots = shots.sortedBy { it.shotIndex }
        val builder = StringBuilder()
        var cursorMs = 0L
        var cueIndex = 1

        for (shot in sortedShots) {
            val durationMs = durationResolverMs(shot).coerceAtLeast(1L)
            val shotStartMs = cursorMs
            val shotEndMs = safeAddDuration(cursorMs, durationMs)
            cursorMs = shotEndMs

            val effectiveDurationMs = (shotEndMs - shotStartMs).coerceAtLeast(1L)
            val beats = splitDialogueForSrt(shot.dialogue, effectiveDurationMs)
            if (beats.isEmpty()) continue

            val speaker = sanitizeSubtitleText(speakerResolver(shot))
            for ((beatText, startOffsetMs, endOffsetMs) in beats) {
                val cueStartMs = safeAddDuration(shotStartMs, startOffsetMs)
                val cueEndMs = safeAddDuration(shotStartMs, endOffsetMs).coerceAtLeast(cueStartMs + 1L)
                val lineText = if (speaker.isNotEmpty()) "【$speaker】$beatText" else beatText

                builder.append(cueIndex)
                    .append('\n')
                    .append(formatSrtTimestamp(cueStartMs))
                    .append(" --> ")
                    .append(formatSrtTimestamp(cueEndMs))
                    .append('\n')
                    .append(lineText)
                    .append("\n\n")
                cueIndex++
            }
        }

        return writeAtomically(builder.toString(), outputFile)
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
