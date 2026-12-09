package com.huangguo.drama.media

import com.huangguo.drama.domain.model.StoryboardShot
import java.io.File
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

    private val BREAK_PUNCTUATION = setOf(
        '，', '。', '！', '？', '；', '、', '：',
        ',', '.', '!', '?', ';', ':', ' '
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
            val endMs = cursorMs + durationMs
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

        val parentDir = outputFile.parentFile
        parentDir?.mkdirs()

        val tmpFile = File(
            parentDir ?: File("."),
            ".${outputFile.name}.${System.nanoTime()}.tmp"
        )
        try {
            tmpFile.writeText(builder.toString(), Charsets.UTF_8)
            moveAtomically(tmpFile, outputFile)
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
        return outputFile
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
        val cleaned = text
            .replace("「", "")
            .replace("」", "")
            .replace(Regex("\\s+"), " ")
            .trim()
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

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            return
        } catch (_: Exception) {
            // 某些文件系统不支持 ATOMIC_MOVE，回退到标准覆盖移动
        }

        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            return
        } catch (_: Exception) {
            // 回退到传统文件重命名 / 拷贝
        }

        if (target.exists()) {
            target.delete()
        }
        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            runCatching { source.delete() }
        }
    }
}
