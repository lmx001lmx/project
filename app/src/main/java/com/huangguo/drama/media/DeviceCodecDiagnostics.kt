package com.huangguo.drama.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CodecCapabilityInfo(
    val mimeType: String,
    val codecName: String,
    val isHardwareAccelerated: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFrameRate: Int,
    val maxBitrateBps: Int
)

data class ExportSafetyRecommendation(
    val requestedWidth: Int,
    val requestedHeight: Int,
    val requestedFps: Int,
    val recommendedWidth: Int,
    val recommendedHeight: Int,
    val recommendedFps: Int,
    val downgraded: Boolean,
    val reason: String
)

data class DeviceCodecReport(
    val h264Encoders: List<CodecCapabilityInfo>,
    val hevcEncoders: List<CodecCapabilityInfo>,
    val aacEncoders: List<CodecCapabilityInfo>,
    val hasHardwareH264: Boolean,
    val hasHardwareHevc: Boolean,
    val maxSafeWidth: Int,
    val maxSafeHeight: Int,
    val maxSafeFps: Int,
    val summaryText: String
)

/**
 * 端侧硬件编解码能力体检与合片降级保护。
 *
 * 在合片/导出前检测设备可用的 H.264 / HEVC / AAC 编码器能力，
 * 当请求的分辨率或帧率超出端侧硬件/软编安全上限时，按 1080p→720p→540p
 * 与 60fps→30fps 阶梯自动降级，避免 MediaCodec 配置失败或 OOM 崩溃。
 */
object DeviceCodecDiagnostics {

    const val MIME_H264 = "video/avc"
    const val MIME_HEVC = "video/hevc"
    const val MIME_AAC = "audio/mp4a-latm"

    const val FALLBACK_SAFE_WIDTH = 1280
    const val FALLBACK_SAFE_HEIGHT = 720
    const val FALLBACK_SAFE_FPS = 30
    const val FALLBACK_VIDEO_BITRATE_BPS = 4_000_000
    const val FALLBACK_AUDIO_BITRATE_BPS = 128_000

    private val RESOLUTION_SHORT_SIDE_LADDER = listOf(1080, 720, 540)
    private val FPS_LADDER = listOf(60, 30)

    /**
     * 安全探测当前设备的 H.264 / HEVC / AAC 编码器能力。
     * 在 Robolectric 或 MediaCodecList 异常/空返回时自动降级为兜底软编报告（1280x720@30fps），绝不崩溃。
     */
    fun probeDeviceCodecs(): DeviceCodecReport {
        return try {
            val codecInfos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            if (codecInfos.isNullOrEmpty()) {
                return buildFallbackSoftwareReport("未枚举到可用媒体编码器，已启用兜底软编配置")
            }

            val h264 = mutableListOf<CodecCapabilityInfo>()
            val hevc = mutableListOf<CodecCapabilityInfo>()
            val aac = mutableListOf<CodecCapabilityInfo>()

            for (info in codecInfos) {
                if (!info.isEncoder) continue
                val supportedTypes = runCatching { info.supportedTypes }.getOrNull() ?: continue
                for (type in supportedTypes) {
                    val normalizedType = type.lowercase()
                    when (normalizedType) {
                        MIME_H264 -> extractVideoCapability(info, type, MIME_H264)?.let(h264::add)
                        MIME_HEVC -> extractVideoCapability(info, type, MIME_HEVC)?.let(hevc::add)
                        MIME_AAC -> extractAudioCapability(info, type, MIME_AAC)?.let(aac::add)
                    }
                }
            }

            if (h264.isEmpty() && hevc.isEmpty()) {
                buildFallbackSoftwareReport("未检测到视频编码器，已启用兜底软编配置")
            } else {
                buildReportFromCapabilities(h264 = h264, hevc = hevc, aac = aac)
            }
        } catch (_: Throwable) {
            buildFallbackSoftwareReport("设备编解码能力探测异常，已启用兜底软编配置")
        }
    }

    /**
     * 根据给定的编码器能力列表构建标准体检报告（纯函数，便于单元测试）。
     */
    fun buildReportFromCapabilities(
        h264: List<CodecCapabilityInfo>,
        hevc: List<CodecCapabilityInfo>,
        aac: List<CodecCapabilityInfo>
    ): DeviceCodecReport {
        val hasHardwareH264 = h264.any { it.isHardwareAccelerated }
        val hasHardwareHevc = hevc.any { it.isHardwareAccelerated }

        val candidateVideoEncoders = when {
            hasHardwareH264 -> h264.filter { it.isHardwareAccelerated }
            hasHardwareHevc -> hevc.filter { it.isHardwareAccelerated }
            else -> h264 + hevc
        }

        val bestVideo = candidateVideoEncoders.maxWithOrNull(
            compareBy<CodecCapabilityInfo>(
                { it.maxWidth.toLong() * it.maxHeight.toLong() },
                { it.maxFrameRate },
                { it.maxBitrateBps }
            )
        )

        val maxSafeWidth = bestVideo?.maxWidth?.takeIf { it > 0 } ?: FALLBACK_SAFE_WIDTH
        val maxSafeHeight = bestVideo?.maxHeight?.takeIf { it > 0 } ?: FALLBACK_SAFE_HEIGHT
        val maxSafeFps = bestVideo?.maxFrameRate?.takeIf { it > 0 } ?: FALLBACK_SAFE_FPS

        val modeLabel = when {
            hasHardwareH264 && hasHardwareHevc -> "H.264/HEVC 双硬编可用"
            hasHardwareH264 -> "H.264 硬编可用"
            hasHardwareHevc -> "HEVC 硬编可用"
            else -> "仅软件编码兜底"
        }
        val summaryText = buildString {
            append(modeLabel)
            append(" | H.264(${h264.size}) HEVC(${hevc.size}) AAC(${aac.size})")
            append(" | 安全上限 ${maxSafeWidth}x${maxSafeHeight}@${maxSafeFps}fps")
        }

        return DeviceCodecReport(
            h264Encoders = h264.toList(),
            hevcEncoders = hevc.toList(),
            aacEncoders = aac.toList(),
            hasHardwareH264 = hasHardwareH264,
            hasHardwareHevc = hasHardwareHevc,
            maxSafeWidth = maxSafeWidth,
            maxSafeHeight = maxSafeHeight,
            maxSafeFps = maxSafeFps,
            summaryText = summaryText
        )
    }

    /**
     * 基于端侧能力报告为请求导出规格给出安全建议。
     * 当请求分辨率或帧率超出设备支持上限时，自动按 1080p→720p→540p 与 60fps→30fps 降级。
     */
    fun recommendSafeExportSpec(
        report: DeviceCodecReport,
        requestedWidth: Int,
        requestedHeight: Int,
        requestedFps: Int = 30
    ): ExportSafetyRecommendation {
        val reqW = requestedWidth.coerceAtLeast(16)
        val reqH = requestedHeight.coerceAtLeast(16)
        val reqFps = requestedFps.coerceAtLeast(1)

        val safeLong = max(report.maxSafeWidth, report.maxSafeHeight).coerceAtLeast(16)
        val safeShort = min(report.maxSafeWidth, report.maxSafeHeight).coerceAtLeast(16)
        val safeFps = report.maxSafeFps.coerceAtLeast(1)

        val (recW, recH) = resolveSafeResolution(
            reqW = reqW,
            reqH = reqH,
            safeLong = safeLong,
            safeShort = safeShort
        )
        val recFps = resolveSafeFps(reqFps = reqFps, safeFps = safeFps)

        val resolutionDowngraded = recW != reqW || recH != reqH
        val fpsDowngraded = recFps != reqFps
        val downgraded = resolutionDowngraded || fpsDowngraded

        val reason = if (!downgraded) {
            "设备编码上限 ${report.maxSafeWidth}x${report.maxSafeHeight}@${safeFps}fps 满足请求规格 ${reqW}x${reqH}@${reqFps}fps，无需降级"
        } else {
            val reasons = mutableListOf<String>()
            if (resolutionDowngraded) {
                reasons += "分辨率超出设备安全上限(${report.maxSafeWidth}x${report.maxSafeHeight})，已从 ${reqW}x${reqH} 降级至 ${recW}x${recH}"
            }
            if (fpsDowngraded) {
                reasons += "帧率超出设备安全上限(${safeFps}fps)，已从 ${reqFps}fps 降级至 ${recFps}fps"
            }
            reasons.joinToString("；")
        }

        return ExportSafetyRecommendation(
            requestedWidth = reqW,
            requestedHeight = reqH,
            requestedFps = reqFps,
            recommendedWidth = recW,
            recommendedHeight = recH,
            recommendedFps = recFps,
            downgraded = downgraded,
            reason = reason
        )
    }

    private fun resolveSafeResolution(
        reqW: Int,
        reqH: Int,
        safeLong: Int,
        safeShort: Int
    ): Pair<Int, Int> {
        if (fitsWithin(reqW, reqH, safeLong, safeShort)) {
            return reqW to reqH
        }

        val reqShort = min(reqW, reqH)
        for (targetShort in RESOLUTION_SHORT_SIDE_LADDER) {
            if (targetShort >= reqShort) continue
            val scale = targetShort.toDouble() / reqShort.toDouble()
            val candidateW = alignEven((reqW * scale).roundToInt())
            val candidateH = alignEven((reqH * scale).roundToInt())
            if (fitsWithin(candidateW, candidateH, safeLong, safeShort)) {
                return candidateW to candidateH
            }
        }

        val reqLong = max(reqW, reqH)
        val scale = min(
            safeLong.toDouble() / reqLong.toDouble(),
            safeShort.toDouble() / reqShort.toDouble()
        ).coerceAtMost(1.0)
        val fallbackW = alignEven((reqW * scale).roundToInt())
        val fallbackH = alignEven((reqH * scale).roundToInt())
        return fallbackW to fallbackH
    }

    private fun resolveSafeFps(reqFps: Int, safeFps: Int): Int {
        if (reqFps <= safeFps) return reqFps
        for (tierFps in FPS_LADDER) {
            if (tierFps < reqFps && tierFps <= safeFps) {
                return tierFps
            }
        }
        return safeFps
    }

    private fun fitsWithin(width: Int, height: Int, safeLong: Int, safeShort: Int): Boolean {
        val longSide = max(width, height)
        val shortSide = min(width, height)
        return longSide <= safeLong && shortSide <= safeShort
    }

    private fun alignEven(value: Int): Int {
        val clamped = value.coerceAtLeast(16)
        return if (clamped % 2 == 0) clamped else clamped - 1
    }

    private fun extractVideoCapability(
        info: MediaCodecInfo,
        rawType: String,
        canonicalMime: String
    ): CodecCapabilityInfo? {
        val caps = runCatching { info.getCapabilitiesForType(rawType) }.getOrNull() ?: return null
        val videoCaps = caps.videoCapabilities ?: return null
        val maxWidth = runCatching { videoCaps.supportedWidths.upper }.getOrDefault(0)
        val maxHeight = runCatching { videoCaps.supportedHeights.upper }.getOrDefault(0)
        if (maxWidth <= 0 || maxHeight <= 0) return null
        val maxFrameRate = runCatching { videoCaps.supportedFrameRates.upper }
            .getOrDefault(FALLBACK_SAFE_FPS)
            .takeIf { it > 0 } ?: FALLBACK_SAFE_FPS
        val maxBitrate = runCatching { videoCaps.bitrateRange.upper }
            .getOrDefault(FALLBACK_VIDEO_BITRATE_BPS)
            .takeIf { it > 0 } ?: FALLBACK_VIDEO_BITRATE_BPS

        return CodecCapabilityInfo(
            mimeType = canonicalMime,
            codecName = info.name,
            isHardwareAccelerated = isHardwareCodec(info),
            maxWidth = maxWidth,
            maxHeight = maxHeight,
            maxFrameRate = maxFrameRate,
            maxBitrateBps = maxBitrate
        )
    }

    private fun extractAudioCapability(
        info: MediaCodecInfo,
        rawType: String,
        canonicalMime: String
    ): CodecCapabilityInfo? {
        val caps = runCatching { info.getCapabilitiesForType(rawType) }.getOrNull() ?: return null
        val audioCaps = caps.audioCapabilities
        val maxBitrate = runCatching { audioCaps?.bitrateRange?.upper ?: FALLBACK_AUDIO_BITRATE_BPS }
            .getOrDefault(FALLBACK_AUDIO_BITRATE_BPS)
            .takeIf { it > 0 } ?: FALLBACK_AUDIO_BITRATE_BPS

        return CodecCapabilityInfo(
            mimeType = canonicalMime,
            codecName = info.name,
            isHardwareAccelerated = isHardwareCodec(info),
            maxWidth = 0,
            maxHeight = 0,
            maxFrameRate = 0,
            maxBitrateBps = maxBitrate
        )
    }

    private fun isHardwareCodec(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return runCatching { info.isHardwareAccelerated }.getOrDefault(false)
        }
        val name = info.name.lowercase()
        val isSoftware = name.startsWith("omx.google.") ||
            name.startsWith("c2.android.") ||
            name.startsWith("omx.ffmpeg.") ||
            name.contains(".sw.") ||
            name.contains("software")
        return !isSoftware
    }

    private fun buildFallbackSoftwareReport(reasonPrefix: String): DeviceCodecReport {
        val fallbackH264 = listOf(
            CodecCapabilityInfo(
                mimeType = MIME_H264,
                codecName = "c2.android.avc.encoder.fallback",
                isHardwareAccelerated = false,
                maxWidth = FALLBACK_SAFE_WIDTH,
                maxHeight = FALLBACK_SAFE_HEIGHT,
                maxFrameRate = FALLBACK_SAFE_FPS,
                maxBitrateBps = FALLBACK_VIDEO_BITRATE_BPS
            )
        )
        val fallbackAac = listOf(
            CodecCapabilityInfo(
                mimeType = MIME_AAC,
                codecName = "c2.android.aac.encoder.fallback",
                isHardwareAccelerated = false,
                maxWidth = 0,
                maxHeight = 0,
                maxFrameRate = 0,
                maxBitrateBps = FALLBACK_AUDIO_BITRATE_BPS
            )
        )
        val base = buildReportFromCapabilities(
            h264 = fallbackH264,
            hevc = emptyList(),
            aac = fallbackAac
        )
        return base.copy(summaryText = "$reasonPrefix（${FALLBACK_SAFE_WIDTH}x${FALLBACK_SAFE_HEIGHT}@${FALLBACK_SAFE_FPS}fps）")
    }
}
