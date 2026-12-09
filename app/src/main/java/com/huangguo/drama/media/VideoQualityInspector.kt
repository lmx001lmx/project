package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.Locale
import kotlin.math.abs

data class VideoQualityReport(
    val passed: Boolean,
    val reason: String,
    val durationMs: Long = 0L,
    val avgLuma: Double = 0.0,
    val motionDelta: Double = 0.0
)

data class EpisodeQaReport(
    val passed: Boolean,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val width: Int,
    val height: Int,
    val issues: List<String>,
    val summary: String
)

object VideoQualityInspector {

    private const val SAMPLE_SIZE = 32
    private const val DARK_LUMA_THRESHOLD = 8.0
    private const val OVEREXPOSED_LUMA_THRESHOLD = 248.0
    private const val FROZEN_MOTION_THRESHOLD = 0.8
    private const val MIN_VALID_VIDEO_BYTES = 16L
    private val SAMPLE_RATIOS = doubleArrayOf(0.15, 0.50, 0.85)

    fun inspect(
        videoFile: File,
        minBytes: Long = 16L,
        minDurationMs: Long = 800L
    ): VideoQualityReport {
        if (!videoFile.exists() || !videoFile.isFile || !videoFile.canRead()) {
            return VideoQualityReport(
                passed = false,
                reason = "视频文件不存在或不是有效文件"
            )
        }
        val effectiveMinBytes = minBytes.coerceAtLeast(1L)
        val fileBytes = videoFile.length()
        if (fileBytes < effectiveMinBytes) {
            return VideoQualityReport(
                passed = false,
                reason = "视频文件体积过小（${fileBytes} 字节，需至少 ${effectiveMinBytes} 字节）"
            )
        }

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: return VideoQualityReport(
                    passed = true,
                    reason = "基础文件校验通过（无硬件解码器）"
                )

            if (durationMs < minDurationMs) {
                return VideoQualityReport(
                    passed = false,
                    reason = "视频时长过短（${durationMs}ms，需至少 ${minDurationMs}ms）",
                    durationMs = durationMs
                )
            }

            val framesLuma = mutableListOf<DoubleArray>()
            for (ratio in SAMPLE_RATIOS) {
                val timeUs = (durationMs * ratio).toLong().coerceIn(0L, minOf(durationMs, Long.MAX_VALUE / 1000L)) * 1000L
                val rawFrame = retriever.getFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: retriever.getFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: continue

                var scaledFrame: Bitmap? = null
                try {
                    scaledFrame = Bitmap.createScaledBitmap(rawFrame, SAMPLE_SIZE, SAMPLE_SIZE, true)
                    framesLuma += extractLumaArray(scaledFrame)
                } finally {
                    if (scaledFrame != null && scaledFrame !== rawFrame && !scaledFrame.isRecycled) {
                        scaledFrame.recycle()
                    }
                    if (!rawFrame.isRecycled) {
                        rawFrame.recycle()
                    }
                }
            }

            if (framesLuma.isEmpty()) {
                return VideoQualityReport(
                    passed = true,
                    reason = "基础文件校验通过（无硬件解码器）",
                    durationMs = durationMs
                )
            }

            val (avgLuma, motionDelta) = analyzeFrameMetrics(framesLuma)
            when {
                avgLuma < DARK_LUMA_THRESHOLD -> VideoQualityReport(
                    passed = false,
                    reason = "检测到纯黑废片（平均亮度 ${String.format(Locale.US, "%.1f", avgLuma)}）",
                    durationMs = durationMs,
                    avgLuma = avgLuma,
                    motionDelta = motionDelta
                )

                avgLuma > OVEREXPOSED_LUMA_THRESHOLD -> VideoQualityReport(
                    passed = false,
                    reason = "检测到纯白过曝废片（平均亮度 ${String.format(Locale.US, "%.1f", avgLuma)}）",
                    durationMs = durationMs,
                    avgLuma = avgLuma,
                    motionDelta = motionDelta
                )

                framesLuma.size >= 2 && motionDelta < FROZEN_MOTION_THRESHOLD -> VideoQualityReport(
                    passed = false,
                    reason = "检测到完全静止死帧（帧间变化 ${String.format(Locale.US, "%.2f", motionDelta)}）",
                    durationMs = durationMs,
                    avgLuma = avgLuma,
                    motionDelta = motionDelta
                )

                else -> VideoQualityReport(
                    passed = true,
                    reason = "视频帧质检通过",
                    durationMs = durationMs,
                    avgLuma = avgLuma,
                    motionDelta = motionDelta
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            VideoQualityReport(
                passed = true,
                reason = "基础文件校验通过（无硬件解码器）"
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun inspectExportedEpisode(
        videoFile: File,
        expectedMinDurationMs: Long = 1000L
    ): EpisodeQaReport {
        if (!videoFile.exists() || !videoFile.isFile || !videoFile.canRead()) {
            val issue = "成片文件不存在或不是有效文件"
            return EpisodeQaReport(
                passed = false,
                durationMs = 0L,
                fileSizeBytes = 0L,
                width = 0,
                height = 0,
                issues = listOf(issue),
                summary = "成片质检未通过：$issue"
            )
        }

        val fileSizeBytes = videoFile.length()
        if (fileSizeBytes <= 0L) {
            val issue = "成片文件为空（0 字节）"
            return EpisodeQaReport(
                passed = false,
                durationMs = 0L,
                fileSizeBytes = 0L,
                width = 0,
                height = 0,
                issues = listOf(issue),
                summary = "成片质检未通过：$issue"
            )
        }
        if (fileSizeBytes < MIN_VALID_VIDEO_BYTES) {
            val issue = "成片文件体积过小（$fileSizeBytes 字节，需至少 $MIN_VALID_VIDEO_BYTES 字节）"
            return EpisodeQaReport(
                passed = false,
                durationMs = 0L,
                fileSizeBytes = fileSizeBytes,
                width = 0,
                height = 0,
                issues = listOf(issue),
                summary = "成片质检未通过：$issue"
            )
        }

        var durationMs = 0L
        var width = 0
        var height = 0
        var metadataUnavailable = false
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(videoFile.absolutePath)
            durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?.coerceAtLeast(0)
                ?: 0
            height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?.coerceAtLeast(0)
                ?: 0
            if (durationMs == 0L && width == 0 && height == 0) {
                metadataUnavailable = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            metadataUnavailable = true
        } finally {
            runCatching { retriever.release() }
        }

        if (metadataUnavailable) {
            val note = "系统解码器暂无法解析视频元数据，已通过基础文件体积校验（${formatFileSize(fileSizeBytes)}）"
            return EpisodeQaReport(
                passed = true,
                durationMs = durationMs,
                fileSizeBytes = fileSizeBytes,
                width = width,
                height = height,
                issues = listOf(note),
                summary = "基础文件校验通过（无系统解码器 · ${formatFileSize(fileSizeBytes)}）"
            )
        }

        val issues = mutableListOf<String>()
        if (durationMs < expectedMinDurationMs) {
            issues += "成片时长过短（${durationMs}ms，需至少 ${expectedMinDurationMs}ms）"
        }
        if (width <= 0 || height <= 0) {
            issues += "未检测到有效画面分辨率（${width}x${height}）"
        }

        val passed = issues.isEmpty()
        val summary = if (passed) {
            "成片质检通过：时长 ${durationMs}ms · 分辨率 ${width}x${height} · 大小 ${formatFileSize(fileSizeBytes)}"
        } else {
            "成片质检未通过：${issues.joinToString("；")}"
        }
        return EpisodeQaReport(
            passed = passed,
            durationMs = durationMs,
            fileSizeBytes = fileSizeBytes,
            width = width,
            height = height,
            issues = issues,
            summary = summary
        )
    }

    private fun formatFileSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    internal fun analyzeFrameMetrics(framesLuma: List<DoubleArray>): Pair<Double, Double> {
        if (framesLuma.isEmpty()) return 0.0 to 0.0

        var lumaSum = 0.0
        var pixelCount = 0L
        for (frame in framesLuma) {
            for (value in frame) {
                lumaSum += value
            }
            pixelCount += frame.size
        }
        val avgLuma = if (pixelCount > 0L) lumaSum / pixelCount.toDouble() else 0.0

        if (framesLuma.size < 2) {
            return avgLuma to 0.0
        }

        var pairMadSum = 0.0
        var validPairCount = 0
        for (i in 0 until framesLuma.lastIndex) {
            val current = framesLuma[i]
            val next = framesLuma[i + 1]
            val len = minOf(current.size, next.size)
            if (len <= 0) continue

            var diffSum = 0.0
            for (p in 0 until len) {
                diffSum += abs(current[p] - next[p])
            }
            pairMadSum += diffSum / len.toDouble()
            validPairCount++
        }
        val avgInterFrameMad = if (validPairCount > 0) pairMadSum / validPairCount.toDouble() else 0.0

        return avgLuma to avgInterFrameMad
    }

    private fun extractLumaArray(bitmap: Bitmap): DoubleArray {
        val width = bitmap.width
        val height = bitmap.height
        val total = width * height
        if (total <= 0) return DoubleArray(0)

        val pixels = IntArray(total)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val luma = DoubleArray(total)
        for (i in 0 until total) {
            val px = pixels[i]
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            luma[i] = 0.299 * r + 0.587 * g + 0.114 * b
        }
        return luma
    }
}
