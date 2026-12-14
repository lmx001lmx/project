package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
enum class FilmColorGrade(val id: String, val label: String) {
    NATURAL("natural", "自然原片"),
    WARM_GOLD("warm_gold", "暖金豪门"),
    COLD_NOIR("cold_noir", "冷青悬疑"),
    CINEMA_CONTRAST("cinema", "高对比胶片");

    companion object {
        fun fromId(id: String): FilmColorGrade =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) } ?: NATURAL
    }
}

@Serializable
enum class ExportQualityPreset(val id: String, val label: String, val targetShortSide: Int) {
    DRAFT_720P("720p", "720p 快速审片", 720),
    CINEMA_1080P("1080p", "1080p 电影正式版", 1080);

    companion object {
        fun fromId(id: String): ExportQualityPreset =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) } ?: CINEMA_1080P
    }
}

@Serializable
data class SubtitleBurnInConfig(
    val fontScale: Float = 1.0f,
    val strokeWidthScale: Float = 1.0f,
    val respectVerticalSafeArea: Boolean = true,
    val showSpeakerBadge: Boolean = true,
    val verticalOffsetNdc: Float = 0f
) {
    fun normalized(): SubtitleBurnInConfig {
        val safeFont = if (fontScale.isFinite()) fontScale.coerceIn(0.75f, 1.35f) else 1.0f
        val safeStroke = if (strokeWidthScale.isFinite()) strokeWidthScale.coerceIn(0.5f, 1.8f) else 1.0f
        val safeOffset = if (verticalOffsetNdc.isFinite()) verticalOffsetNdc.coerceIn(-0.18f, 0.25f) else 0f
        return copy(
            fontScale = safeFont,
            strokeWidthScale = safeStroke,
            verticalOffsetNdc = safeOffset
        )
    }
}

@Serializable
enum class TransitionDurationPreset(
    val id: String,
    val label: String,
    val halfDurationUs: Long
) {
    SNAPPY("snappy", "极速 0.24s", 120_000L),
    STANDARD("standard", "标准 0.50s", 250_000L),
    CINEMATIC("cinematic", "影院 0.80s", 400_000L);

    companion object {
        fun fromId(id: String): TransitionDurationPreset =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) } ?: STANDARD
    }
}

@Serializable
enum class WatermarkCorner(val label: String) {
    TOP_LEFT("左上"),
    TOP_RIGHT("右上"),
    BOTTOM_LEFT("左下"),
    BOTTOM_RIGHT("右下")
}

@Serializable
data class WatermarkConfig(
    val text: String = "",
    val corner: WatermarkCorner = WatermarkCorner.BOTTOM_RIGHT,
    val opacity: Float = 0.65f
)

@Serializable
data class ChapterTitleCardConfig(
    val enabled: Boolean = true,
    val customTitle: String = "",
    val customSubtitle: String = "",
    val displayDurationMs: Long = 3_000L
)

enum class ReframeMode {
    CENTER_CROP,
    BLUR_PILLARBOX,
    OFFSET_CROP
}

internal enum class ResolvedTransitionKind {
    CUT,
    FLASH_WHITE,
    FADE_BLACK,
    SLIDE_LEFT,
    WIPE_LEFT
}

internal data class CropRectNdc(
    val left: Float,
    val right: Float,
    val bottom: Float,
    val top: Float
)

internal fun buildFilmColorMatrix(grade: FilmColorGrade): FloatArray =
    EpisodeSubtitleWatermarkRenderer.buildFilmColorMatrix(grade)

data class ShotRenderSegment(
    val videoFile: File,
    val audioFile: File? = null,
    val dialogue: String = "",
    val durationMs: Long = 5000L,
    val sfxCue: String = "",
    val transitionType: String = "cut",
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val audioOffsetMs: Long = 0L,
    val speakerName: String = "",
    val speakerColorHex: Long = 0L,
    val narration: String = "",
    val audioDurationMs: Long = 0L,
    val sfxOffsetMs: Long = 0L,
    val sfxGain: Float = 0.85f,
    val speakerColorByName: Map<String, Long> = emptyMap()
)

class EpisodeMediaComposer(private val context: Context) {

    private data class MediaProbeInfo(
        val durationMs: Long,
        val displayWidth: Int,
        val displayHeight: Int = 0,
        val hasVideo: Boolean?,
        val hasAudio: Boolean? = null,
        val frameRate: Float = 0f
    )

    @androidx.annotation.OptIn(UnstableApi::class)
    private data class PreparedMediaData(
        val probes: List<MediaProbeInfo>,
        val trimRanges: List<Pair<Long, Long>>,
        val effectiveDurationsMs: List<Long>,
        val audioItems: List<EditedMediaItem>,
        val bgmDurationMs: Long,
        val introDurationMs: Long = 0L,
        val outroDurationMs: Long = 0L,
        val introHasAudio: Boolean = false,
        val outroHasAudio: Boolean = false,
        val voiceDurationsMs: List<Long> = emptyList(),
        val introProbe: MediaProbeInfo? = null,
        val outroProbe: MediaProbeInfo? = null
    )

    @OptIn(UnstableApi::class)
    suspend fun composeEpisode(
        segments: List<ShotRenderSegment>,
        outputFile: File,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        bgmVolume: Float = 0.25f,
        episodeBadgeText: String = "",
        normalizeResolution: Boolean = false,
        hookBannerText: String = "",
        subtitleStyle: SubtitleStylePreset = SubtitleStylePreset.HONGGUO_GOLD,
        respectVerticalSafeArea: Boolean = true,
        coldOpenTitleText: String = "",
        includeCliffhangerEndCard: Boolean = false,
        filmColorGrade: FilmColorGrade = FilmColorGrade.NATURAL,
        aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
        watermarkText: String = "",
        qualityPreset: ExportQualityPreset = ExportQualityPreset.CINEMA_1080P,
        introVideoFile: File? = null,
        outroVideoFile: File? = null,
        reuseCachedIfUnchanged: Boolean = false,
        onProgress: (Int) -> Unit = {},
        subtitleBurnInConfig: SubtitleBurnInConfig = SubtitleBurnInConfig(),
        defaultTransitionType: String = "cut",
        transitionDurationPreset: TransitionDurationPreset = TransitionDurationPreset.STANDARD,
        watermarkConfig: WatermarkConfig? = null,
        chapterTitleCardConfig: ChapterTitleCardConfig? = null
    ): File {
        val validSegments = segments.filter { seg ->
            val f = seg.videoFile
            f.exists() && f.isFile && f.canRead() && f.length() > 0L
        }
        require(validSegments.isNotEmpty()) { "没有可用的分镜视频文件，请先生成至少一个镜头" }

        outputFile.parentFile?.mkdirs()

        val hasVoiceoverTrack = validSegments.any { seg ->
            val audio = seg.audioFile
            audio != null && audio.exists() && audio.isFile && audio.canRead() && audio.length() > 0L
        }
        val effectiveBurnInConfig = subtitleBurnInConfig.normalized()
        val effectiveRespectSafeArea = respectVerticalSafeArea && effectiveBurnInConfig.respectVerticalSafeArea
        val chapterCardEnabled = chapterTitleCardConfig?.enabled ?: true
        val resolvedColdOpenTitle = if (chapterCardEnabled) {
            chapterTitleCardConfig?.customTitle?.trim()?.ifBlank { coldOpenTitleText.trim() }
                ?: coldOpenTitleText.trim()
        } else {
            ""
        }
        val resolvedColdOpenSubtitle = chapterTitleCardConfig?.customSubtitle?.trim().orEmpty()
        val resolvedChapterCardDurationMs = (chapterTitleCardConfig?.displayDurationMs ?: 3_000L)
            .coerceIn(500L, 10_000L)
        val resolvedWatermarkText = watermarkConfig?.text?.trim()?.ifBlank { watermarkText.trim() }
            ?: watermarkText.trim()
        val resolvedWatermarkCorner = watermarkConfig?.corner ?: WatermarkCorner.BOTTOM_RIGHT
        val resolvedWatermarkOpacity = (watermarkConfig?.opacity ?: 0.65f)
            .let { if (it.isFinite()) it.coerceIn(0.1f, 1.0f) else 0.65f }

        val hasSfx = validSegments.any { it.hasSoundEffect() }
        val hasTransition = validSegments.size > 1 && validSegments.drop(1).any {
            resolveEffectiveTransitionKind(it.transitionType, defaultTransitionType) != ResolvedTransitionKind.CUT
        }
        val hasAudioTrack = hasVoiceoverTrack || hasSfx
        val hasSubtitles = burnSubtitles && validSegments.any { it.dialogue.isNotBlank() || it.narration.isNotBlank() }
        val validBgmFile = bgmFile?.takeIf { it.exists() && it.isFile && it.canRead() && it.length() > 0L }
        val hasBgmCandidate = validBgmFile != null && bgmVolume > 0f
        val hasEpisodeBadge = episodeBadgeText.isNotBlank()
        val hasHookBanner = hookBannerText.isNotBlank()
        val hasColdOpenTitle = chapterCardEnabled && resolvedColdOpenTitle.isNotBlank()
        val hasTrim = validSegments.any { it.trimStartMs > 0L || it.trimEndMs > 0L }
        val hasCliffhangerEndCard = includeCliffhangerEndCard && hasHookBanner
        val hasFilmColorGrade = filmColorGrade != FilmColorGrade.NATURAL
        val hasWatermark = resolvedWatermarkText.isNotBlank()
        val validIntroVideoFile = introVideoFile?.takeIf { it.exists() && it.isFile && it.canRead() && it.length() > 0L }
        val validOutroVideoFile = outroVideoFile?.takeIf { it.exists() && it.isFile && it.canRead() && it.length() > 0L }

        val watermarkSig = buildWatermarkSignature(
            watermarkText = resolvedWatermarkText,
            corner = resolvedWatermarkCorner,
            opacity = resolvedWatermarkOpacity
        )
        // 同样的标题与 3 秒默认值，显式标题卡会淡入淡出，旧调用则在首镜静态展示。
        val chapterCardSig = buildChapterCardSignature(
            enabled = chapterCardEnabled,
            titleText = resolvedColdOpenTitle,
            subtitleText = resolvedColdOpenSubtitle,
            displayDurationMs = resolvedChapterCardDurationMs
        ) + if (hasColdOpenTitle && chapterTitleCardConfig != null) "|animated" else ""

        val renderFingerprint = if (reuseCachedIfUnchanged) {
            withContext(Dispatchers.IO) {
                RenderFingerprintCache.computeFingerprint(
                    segments = validSegments,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    episodeBadgeText = episodeBadgeText,
                    normalizeResolution = normalizeResolution,
                    hookBannerText = hookBannerText,
                    subtitleStyle = subtitleStyle,
                    respectVerticalSafeArea = effectiveRespectSafeArea,
                    coldOpenTitleText = resolvedColdOpenTitle,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    aspectRatio = aspectRatio,
                    watermarkText = resolvedWatermarkText,
                    qualityPreset = qualityPreset,
                    introVideoFile = validIntroVideoFile,
                    outroVideoFile = validOutroVideoFile,
                    subtitleBurnInConfig = effectiveBurnInConfig,
                    defaultTransitionType = defaultTransitionType,
                    transitionDurationPresetId = transitionDurationPreset.id,
                    watermarkSignature = watermarkSig,
                    chapterCardSignature = chapterCardSig
                )
            }
        } else {
            null
        }
        if (reuseCachedIfUnchanged && renderFingerprint != null) {
            val cacheHit = withContext(Dispatchers.IO) {
                if (RenderFingerprintCache.tryReuseCachedOutput(renderFingerprint, outputFile)) {
                    true
                } else {
                    val parentDir = outputFile.absoluteFile.parentFile ?: context.cacheDir
                    val reusable = RenderFingerprintCache.findReusableOutputByFingerprint(
                        dir = parentDir,
                        fingerprint = renderFingerprint
                    )
                    if (reusable != null) {
                        val sameFile = runCatching {
                            reusable.canonicalFile == outputFile.canonicalFile
                        }.getOrDefault(false)
                        if (!sameFile) {
                            StorageSpaceGuard.requireAvailableBytes(
                                targetDir = parentDir,
                                requiredBytes = reusable.length()
                            ).getOrThrow()
                            copyMediaFileAtomically(reusable, outputFile) { ensureActive() }
                        }
                        RenderFingerprintCache.recordRenderedOutput(renderFingerprint, outputFile)
                        true
                    } else {
                        false
                    }
                }
            }
            if (cacheHit) {
                onProgress(100)
                return outputFile
            }
        }

        if (validSegments.size == 1 && !hasAudioTrack && !hasSubtitles && !hasBgmCandidate && !hasEpisodeBadge && !normalizeResolution && !hasSfx && !hasTransition && !hasHookBanner && !hasColdOpenTitle && !hasTrim && !hasCliffhangerEndCard && !hasFilmColorGrade && !hasWatermark && introVideoFile == null && outroVideoFile == null) {
            val singleSource = validSegments.first().videoFile
            val sameFile = runCatching { singleSource.canonicalFile == outputFile.canonicalFile }.getOrDefault(false)
            if (!sameFile) {
                withContext(Dispatchers.IO) {
                    StorageSpaceGuard.requireAvailableBytes(
                        targetDir = outputFile.absoluteFile.parentFile ?: context.cacheDir,
                        requiredBytes = singleSource.length()
                    ).getOrThrow()
                    copyMediaFileAtomically(singleSource, outputFile) { ensureActive() }
                }
            }
            if (reuseCachedIfUnchanged && renderFingerprint != null) {
                withContext(Dispatchers.IO) {
                    RenderFingerprintCache.recordRenderedOutput(renderFingerprint, outputFile)
                }
            }
            onProgress(100)
            return outputFile
        }

        val resourceLock = Any()
        val generatedGapFiles = mutableListOf<File>()
        val allocatedBitmaps = mutableListOf<Bitmap>()
        val overlayCleanups = mutableListOf<() -> Unit>()
        val workingOutputFile = File(
            outputFile.absoluteFile.parentFile ?: context.cacheDir,
            ".tmp_compose_${System.nanoTime()}_${outputFile.name}"
        )

        fun trackBitmap(bitmap: Bitmap): Bitmap {
            synchronized(resourceLock) {
                allocatedBitmaps += bitmap
            }
            return bitmap
        }

        fun registerOverlayCleanup(cleanup: () -> Unit) {
            synchronized(resourceLock) {
                overlayCleanups += cleanup
            }
        }

        fun cleanupResources(
            deleteWorkingOutput: Boolean,
            recycleBitmaps: Boolean = true,
            runOverlayCleanups: Boolean = false
        ) {
            val filesToDelete: List<File>
            val bitmapsToRecycle: List<Bitmap>
            val cleanupsToRun: List<() -> Unit>
            synchronized(resourceLock) {
                filesToDelete = generatedGapFiles.toList()
                generatedGapFiles.clear()
                bitmapsToRecycle = allocatedBitmaps.toList()
                allocatedBitmaps.clear()
                cleanupsToRun = if (runOverlayCleanups) overlayCleanups.toList() else emptyList()
                overlayCleanups.clear()
            }
            filesToDelete.forEach { file -> runCatching { if (file.exists()) file.delete() } }
            cleanupsToRun.forEach { action -> runCatching { action() } }
            if (recycleBitmaps) {
                bitmapsToRecycle.forEach { bmp ->
                    runCatching {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
            }
            if (deleteWorkingOutput) {
                runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
            }
        }

        val transformerHandoff = AtomicBoolean(false)
        val transformerCompleted = AtomicBoolean(false)
        var timeoutMs = MIN_EXPORT_TIMEOUT_MS
        val work = ActiveMediaWork.acquire(workingOutputFile.parentFile!!, File(context.cacheDir, "composer_gaps"))
        try {
        val resultWorkingFile = try {
            val prepared = withContext(Dispatchers.IO) {
                val inputs = buildList {
                    validSegments.forEach { segment ->
                        add(segment.videoFile)
                        segment.audioFile?.let { add(it) }
                    }
                    validIntroVideoFile?.let { add(it) }
                    validOutroVideoFile?.let { add(it) }
                    validBgmFile?.let { add(it) }
                }
                StorageSpaceGuard.requireAvailableBytes(
                    targetDir = workingOutputFile.parentFile ?: context.cacheDir,
                    requiredBytes = StorageSpaceGuard.estimateRequiredBytes(inputs)
                ).getOrThrow()
                val probes = validSegments.map { segment ->
                    ensureActive()
                    probeMediaInfo(
                        file = segment.videoFile,
                        fallbackMs = segment.durationMs.coerceAtLeast(1000L)
                    )
                }
                val trimRanges = validSegments.mapIndexed { index, segment ->
                    computeEffectiveTrimRange(
                        trimStartMs = segment.trimStartMs,
                        trimEndMs = segment.trimEndMs,
                        clipDurationMs = probes[index].durationMs
                    )
                }
                val effectiveDurationsMs = trimRanges.mapIndexed { index, (trimStart, trimEnd) ->
                    (trimEnd - trimStart).takeIf { it > 0L } ?: probes[index].durationMs
                }

                val introProbe = if (validIntroVideoFile != null) {
                    probeMediaInfo(validIntroVideoFile, fallbackMs = 3000L)
                } else {
                    null
                }
                val probedIntroDurationMs = introProbe?.durationMs ?: 0L
                val introHasAudio = introProbe?.hasAudio == true

                val outroProbe = if (validOutroVideoFile != null) {
                    probeMediaInfo(validOutroVideoFile, fallbackMs = 3000L)
                } else {
                    null
                }
                val probedOutroDurationMs = outroProbe?.durationMs ?: 0L
                val outroHasAudio = outroProbe?.hasAudio == true

                val segmentAudioResult = if (hasAudioTrack) {
                    val gapDir = File(context.cacheDir, "composer_gaps").apply { mkdirs() }
                    val segmentGapFiles = mutableListOf<File>()
                    try {
                        EpisodeAudioMixPipeline.buildSegmentAudioTrack(
                            gapDir = gapDir,
                            validSegments = validSegments,
                            effectiveDurationsMs = effectiveDurationsMs,
                            validIntroVideoFile = validIntroVideoFile,
                            probedIntroDurationMs = probedIntroDurationMs,
                            introHasAudio = introHasAudio,
                            validOutroVideoFile = validOutroVideoFile,
                            probedOutroDurationMs = probedOutroDurationMs,
                            outroHasAudio = outroHasAudio,
                            generatedGapFiles = segmentGapFiles,
                            probeDurationMs = { file, fallbackMs ->
                                probeMediaInfo(file, fallbackMs = fallbackMs).durationMs
                            },
                            // 音频槽位必须与视频轨循环计划的可实现时长一致，否则音画时间线会分叉。
                            alignShotDurationMs = { index, baseVideoDurationMs, targetDurationMs ->
                                val (trimStart, trimEnd) = trimRanges.getOrNull(index)
                                    ?: (0L to baseVideoDurationMs)
                                resolveAchievableClipTargetMs(
                                    trimStartMs = trimStart,
                                    trimEndMs = trimEnd,
                                    targetDurationMs = targetDurationMs
                                )
                            },
                            checkCancelled = { ensureActive() }
                        )
                    } finally {
                        if (segmentGapFiles.isNotEmpty()) {
                            synchronized(resourceLock) {
                                generatedGapFiles += segmentGapFiles
                            }
                        }
                    }
                } else {
                    EpisodeAudioMixPipeline.SegmentAudioTrackResult(
                        audioItems = emptyList(),
                        voiceDurationsMs = List(validSegments.size) { 0L }
                    )
                }

                val probedBgmDurationMs = if (validBgmFile != null) {
                    probeMediaInfo(validBgmFile, fallbackMs = 0L).durationMs
                } else {
                    0L
                }

                val resolvedEffectiveDurationsMs = segmentAudioResult.effectiveShotDurationsMs
                    .takeIf { it.size == effectiveDurationsMs.size }
                    ?: effectiveDurationsMs

                PreparedMediaData(
                    probes = probes,
                    trimRanges = trimRanges,
                    effectiveDurationsMs = resolvedEffectiveDurationsMs,
                    audioItems = segmentAudioResult.audioItems,
                    bgmDurationMs = probedBgmDurationMs,
                    introDurationMs = probedIntroDurationMs,
                    outroDurationMs = probedOutroDurationMs,
                    introHasAudio = introHasAudio,
                    outroHasAudio = outroHasAudio,
                    voiceDurationsMs = segmentAudioResult.voiceDurationsMs,
                    introProbe = introProbe,
                    outroProbe = outroProbe
                )
            }

            val probeResults = prepared.probes
            val trimRanges = prepared.trimRanges
            val effectiveDurationsMs = prepared.effectiveDurationsMs
            val audioEditedItems = prepared.audioItems
            val bgmDurationMs = prepared.bgmDurationMs

            val totalVideoDurationMs = (prepared.introDurationMs + effectiveDurationsMs.sum() + prepared.outroDurationMs).coerceAtLeast(1000L)

            val composition = withContext(Dispatchers.Default) {
                val targetAspectRatio = VideoAspectRatio.fromRatio(aspectRatio)
                val safeExportSpec = resolveCodecSafeExportSpec(
                    aspectRatio = aspectRatio,
                    qualityPreset = qualityPreset
                )
                val targetWidth = safeExportSpec.recommendedWidth
                val targetHeight = safeExportSpec.recommendedHeight
                val allVideoProbes = buildList {
                    prepared.introProbe?.let { add(it) }
                    addAll(probeResults)
                    prepared.outroProbe?.let { add(it) }
                }
                val hasMultipleClips = validSegments.size > 1 || validIntroVideoFile != null || validOutroVideoFile != null
                val validDimensionProbes = allVideoProbes.filter { it.displayWidth > 0 && it.displayHeight > 0 }
                val hasMismatchedDimensions = hasMultipleClips && validDimensionProbes.size >= 2 && validDimensionProbes.any { p ->
                    val first = validDimensionProbes.first()
                    p.displayWidth != first.displayWidth || p.displayHeight != first.displayHeight
                }
                val hasMixedAspectRatio = hasMultipleClips && validDimensionProbes.any { p ->
                    val clipRatio = p.displayWidth.toFloat() / p.displayHeight.toFloat()
                    val targetRatio = targetWidth.toFloat() / targetHeight.toFloat()
                    kotlin.math.abs(clipRatio - targetRatio) > 0.05f
                }
                val validFpsValues = allVideoProbes.map { it.frameRate }.filter { it.isFinite() && it > 1f }
                val hasMixedFrameRates = hasMultipleClips && validFpsValues.size >= 2 &&
                    ((validFpsValues.maxOrNull() ?: 0f) - (validFpsValues.minOrNull() ?: 0f) > 1.5f)
                val shouldClampResolution = normalizeResolution || safeExportSpec.downgraded || hasMismatchedDimensions || hasMixedAspectRatio
                val shouldClampFps = safeExportSpec.recommendedFps < safeExportSpec.requestedFps || hasMixedFrameRates
                val isLandscape = targetAspectRatio.isLandscape
                val subtitleCanvasWidth = if (isLandscape) LANDSCAPE_SUBTITLE_CANVAS_WIDTH else SUBTITLE_CANVAS_WIDTH
                val referenceWidth = if (shouldClampResolution) {
                    targetWidth
                } else {
                    probeResults.firstOrNull { it.displayWidth > 0 }?.displayWidth ?: subtitleCanvasWidth
                }
                val referenceHeight = if (shouldClampResolution) {
                    targetHeight
                } else {
                    probeResults.firstOrNull { it.displayHeight > 0 }?.displayHeight ?: targetHeight
                }
                val overlayScale = computeSubtitleOverlayScale(referenceWidth, subtitleCanvasWidth)
                val subtitleOverlaySettings = OverlaySettings.Builder()
                    .setOverlayFrameAnchor(0f, -1f)
                    .setBackgroundFrameAnchor(
                        0f,
                        resolveSubtitleAnchorY(
                            respectVerticalSafeArea = effectiveRespectSafeArea,
                            aspectRatio = aspectRatio,
                            verticalOffsetNdc = effectiveBurnInConfig.verticalOffsetNdc
                        )
                    )
                    .setScale(overlayScale, overlayScale)
                    .build()
                val coldOpenTitleOverlaySettings = OverlaySettings.Builder()
                    .setOverlayFrameAnchor(0f, 0f)
                    .setBackgroundFrameAnchor(0f, 0.42f)
                    .setScale(overlayScale, overlayScale)
                    .build()
                val badgeSide = if (hasWatermark && resolvedWatermarkCorner == WatermarkCorner.TOP_LEFT) 1f else -1f
                val badgeOverlaySettings = OverlaySettings.Builder()
                    .setOverlayFrameAnchor(badgeSide, 1f)
                    .setBackgroundFrameAnchor(badgeSide * 0.92f, 0.92f)
                    .setScale(overlayScale, overlayScale)
                    .build()
                val hookBannerOverlaySettings = OverlaySettings.Builder()
                    .setOverlayFrameAnchor(0f, -1f)
                    .setBackgroundFrameAnchor(0f, -0.52f)
                    .setScale(overlayScale, overlayScale)
                    .build()
                val transitionSize = EpisodeSubtitleWatermarkRenderer.TRANSITION_BITMAP_SIZE.toFloat()
                val transitionScaleX = referenceWidth / transitionSize
                val transitionScaleY = referenceHeight / transitionSize
                val transitionOverlaySettings = OverlaySettings.Builder()
                    .setScale(transitionScaleX, transitionScaleY)
                    .build()
                val (wmOverlayAnchor, wmBgAnchor) = resolveWatermarkAnchors(resolvedWatermarkCorner)
                val watermarkOverlaySettings = OverlaySettings.Builder()
                    .setOverlayFrameAnchor(wmOverlayAnchor.first, wmOverlayAnchor.second)
                    .setBackgroundFrameAnchor(wmBgAnchor.first, wmBgAnchor.second)
                    .setScale(overlayScale, overlayScale)
                    .setAlphaScale(resolvedWatermarkOpacity)
                    .build()

                // 共享单实例叠层位图（在 Dispatchers.Default 渲染，避免在主线程或逐分镜重复分配）
                val watermarkBitmap = if (hasWatermark) {
                    trackBitmap(renderWatermarkBitmap(resolvedWatermarkText, resolvedWatermarkCorner))
                } else {
                    null
                }
                var sharedTransparentBitmap: Bitmap? = null
                fun getSharedTransparentBitmap(): Bitmap {
                    return sharedTransparentBitmap ?: trackBitmap(
                        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(Color.TRANSPARENT)
                        }
                    ).also { sharedTransparentBitmap = it }
                }
                var sharedWipeCurtainBitmap: Bitmap? = null
                fun getSharedWipeCurtainBitmap(): Bitmap {
                    return sharedWipeCurtainBitmap ?: trackBitmap(renderWipeCurtainBitmap())
                        .also { sharedWipeCurtainBitmap = it }
                }
                var sharedWhiteSolidBitmap: Bitmap? = null
                fun getSharedWhiteSolidBitmap(): Bitmap {
                    return sharedWhiteSolidBitmap ?: trackBitmap(
                        renderTransitionFlashBitmap(ShotTransitionType.FLASH_WHITE, 255)
                    ).also { sharedWhiteSolidBitmap = it }
                }
                var sharedBlackSolidBitmap: Bitmap? = null
                fun getSharedBlackSolidBitmap(): Bitmap {
                    return sharedBlackSolidBitmap ?: trackBitmap(
                        renderTransitionFlashBitmap(ShotTransitionType.FADE_BLACK, 255)
                    ).also { sharedBlackSolidBitmap = it }
                }

                val videoEditedItems = validSegments.flatMapIndexed { index, segment ->
                    ensureActive()
                    val rawVideoDurMs = probeResults[index].durationMs
                    val (trimStartMs, trimEndMs) = trimRanges[index]
                    val segDurationMs = effectiveDurationsMs[index].coerceAtLeast(1L)
                    val clipPlan = buildExtendedVideoClipPlan(
                        trimStartMs = trimStartMs,
                        trimEndMs = trimEndMs,
                        targetDurationMs = segDurationMs
                    )
                    val cues = if (burnSubtitles && (segment.dialogue.isNotBlank() || segment.narration.isNotBlank())) {
                        EpisodeSubtitleWatermarkRenderer.buildSegmentSubtitleCues(
                            speech = speechWindows(segment.audioFile, segment.audioOffsetMs),
                            narration = segment.narration,
                            dialogue = segment.dialogue,
                            durationMs = segDurationMs,
                            defaultSpeakerName = segment.speakerName,
                            defaultSpeakerColorHex = segment.speakerColorHex,
                            speakerColorByName = segment.speakerColorByName
                        )
                    } else {
                        emptyList()
                    }
                    val badgeBitmap = if (index == 0 && hasEpisodeBadge) {
                        trackBitmap(renderEpisodeBadgeBitmap(episodeBadgeText.trim()))
                    } else {
                        null
                    }
                    val coldOpenBitmap = if (index == 0 && hasColdOpenTitle) {
                        trackBitmap(
                            renderColdOpenTitleBitmap(
                                titleText = resolvedColdOpenTitle,
                                isLandscape = isLandscape,
                                customSubtitle = resolvedColdOpenSubtitle
                            )
                        )
                    } else {
                        null
                    }
                    val hookBitmap = if (hasHookBanner && index == validSegments.lastIndex) {
                        trackBitmap(renderHookBannerBitmap(hookBannerText.trim()))
                    } else {
                        null
                    }
                    val endCardData = if (hasCliffhangerEndCard && index == validSegments.lastIndex) {
                        val lastSegDurUs = segDurationMs.coerceAtLeast(1000L) * 1000L
                        val endCardStartUs = (lastSegDurUs - CLIFFHANGER_END_CARD_DURATION_US).coerceAtLeast(0L)
                        val (endCardWidth, endCardHeight) = resolveEndCardCanvasSize(targetAspectRatio)
                        val endCardBitmap = trackBitmap(
                            renderCliffhangerEndCardBitmap(
                                hookText = hookBannerText.trim(),
                                width = endCardWidth,
                                height = endCardHeight
                            )
                        )
                        val endCardScale = computeEndCardOverlayScale(
                            referenceWidth = referenceWidth,
                            referenceHeight = referenceHeight,
                            endCardWidth = endCardWidth,
                            endCardHeight = endCardHeight
                        )
                        val endCardOverlaySettings = OverlaySettings.Builder()
                            .setOverlayFrameAnchor(0f, 0f)
                            .setBackgroundFrameAnchor(0f, 0f)
                            .setScale(endCardScale, endCardScale)
                            .build()
                        Triple(endCardStartUs, endCardBitmap, endCardOverlaySettings)
                    } else {
                        null
                    }
                    val segIncomingTransition = if (index > 0) {
                        resolveEffectiveTransitionKind(segment.transitionType, defaultTransitionType)
                    } else {
                        ResolvedTransitionKind.CUT
                    }
                    val segOutgoingTransition = if (index < validSegments.lastIndex) {
                        resolveEffectiveTransitionKind(validSegments[index + 1].transitionType, defaultTransitionType)
                    } else {
                        ResolvedTransitionKind.CUT
                    }

                    var chunkOffsetMs = 0L
                    clipPlan.mapIndexed { chunkIdx, (chunkTrimStartMs, chunkTrimEndMs) ->
                        val currentChunkOffsetUs = chunkOffsetMs * 1000L
                        val chunkDurMs = (chunkTrimEndMs - chunkTrimStartMs).coerceAtLeast(1L)
                        chunkOffsetMs += chunkDurMs

                        val videoEffects = mutableListOf<Effect>()
                        if (shouldClampResolution) {
                            videoEffects += Presentation.createForWidthAndHeight(
                                targetWidth,
                                targetHeight,
                                Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                            )
                        }
                        if (shouldClampFps) {
                            videoEffects += FrameDropEffect.createDefaultFrameDropEffect(
                                safeExportSpec.recommendedFps.toFloat()
                            )
                        }
                        if (hasFilmColorGrade) {
                            videoEffects += RgbMatrix { _, _ -> buildFilmColorMatrix(filmColorGrade) }
                        }

                        val overlays = mutableListOf<TextureOverlay>()
                        if (cues.isNotEmpty()) {
                            val lazySubtitleOverlay = LazySubtitleBitmapOverlay(
                                cues = cues,
                                overlaySettings = subtitleOverlaySettings,
                                timeOffsetUs = currentChunkOffsetUs,
                                renderCueBitmap = { cue ->
                                    val resolvedCueSpeaker = if (cue.isNarration) {
                                        ""
                                    } else {
                                        cue.speakerName.ifBlank { segment.speakerName }
                                    }
                                    val resolvedCueColor = if (cue.isNarration) {
                                        0L
                                    } else {
                                        cue.speakerColorHex.takeIf { it != 0L } ?: segment.speakerColorHex
                                    }
                                    renderSubtitleBitmap(
                                        dialogue = cue.text,
                                        subtitleStyle = subtitleStyle,
                                        speakerName = resolvedCueSpeaker,
                                        speakerColorHex = resolvedCueColor,
                                        isLandscape = isLandscape,
                                        isNarration = cue.isNarration,
                                        burnInConfig = effectiveBurnInConfig
                                    )
                                }
                            )
                            registerOverlayCleanup(lazySubtitleOverlay::recycleCachedBitmap)
                            overlays += lazySubtitleOverlay
                        }
                        if (badgeBitmap != null) {
                            overlays += BitmapOverlay.createStaticBitmapOverlay(
                                badgeBitmap,
                                badgeOverlaySettings
                            )
                        }
                        if (coldOpenBitmap != null) {
                            if (chapterTitleCardConfig != null) {
                                val transparentCardBitmap = getSharedTransparentBitmap()
                                overlays += object : BitmapOverlay() {
                                    override fun getBitmap(presentationTimeUs: Long): Bitmap {
                                        val alpha = computeChapterCardAlpha(
                                            presentationTimeUs = presentationTimeUs + currentChunkOffsetUs,
                                            displayDurationMs = resolvedChapterCardDurationMs
                                        )
                                        return if (alpha > 0f) coldOpenBitmap else transparentCardBitmap
                                    }

                                    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                                        val alpha = computeChapterCardAlpha(
                                            presentationTimeUs = presentationTimeUs + currentChunkOffsetUs,
                                            displayDurationMs = resolvedChapterCardDurationMs
                                        )
                                        return OverlaySettings.Builder()
                                            .setOverlayFrameAnchor(0f, 0f)
                                            .setBackgroundFrameAnchor(0f, 0.42f)
                                            .setScale(overlayScale, overlayScale)
                                            .setAlphaScale(alpha)
                                            .build()
                                    }
                                }
                            } else {
                                overlays += BitmapOverlay.createStaticBitmapOverlay(
                                    coldOpenBitmap,
                                    coldOpenTitleOverlaySettings
                                )
                            }
                        }
                        if (hookBitmap != null) {
                            overlays += BitmapOverlay.createStaticBitmapOverlay(
                                hookBitmap,
                                hookBannerOverlaySettings
                            )
                        }
                        if (endCardData != null) {
                            val (endCardStartUs, endCardBitmap, endCardOverlaySettings) = endCardData
                            val transparentBitmap = getSharedTransparentBitmap()
                            overlays += object : BitmapOverlay() {
                                override fun getBitmap(presentationTimeUs: Long): Bitmap {
                                    return if (presentationTimeUs + currentChunkOffsetUs >= endCardStartUs) {
                                        endCardBitmap
                                    } else {
                                        transparentBitmap
                                    }
                                }

                                override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                                    return endCardOverlaySettings
                                }
                            }
                        }
                        val incomingTransition = if (chunkIdx == 0) segIncomingTransition else ResolvedTransitionKind.CUT
                        val outgoingTransition = if (chunkIdx == clipPlan.lastIndex) segOutgoingTransition else ResolvedTransitionKind.CUT
                        val realChunkDurationUs = chunkDurMs.coerceAtLeast(1L) * 1000L
                        val chunkDurationUs = realChunkDurationUs
                        val transitionHalfDurUs = minOf(transitionDurationPreset.halfDurationUs, realChunkDurationUs / 2L).coerceAtLeast(1L)

                        val hasMotionTransition = incomingTransition == ResolvedTransitionKind.SLIDE_LEFT ||
                            outgoingTransition == ResolvedTransitionKind.SLIDE_LEFT ||
                            incomingTransition == ResolvedTransitionKind.WIPE_LEFT ||
                            outgoingTransition == ResolvedTransitionKind.WIPE_LEFT
                        if (hasMotionTransition) {
                            videoEffects += createTransitionMatrixTransformation(
                                clipDurationUs = chunkDurationUs,
                                incomingKind = incomingTransition,
                                outgoingKind = outgoingTransition,
                                transitionHalfDurationUs = transitionHalfDurUs
                            )
                        }

                        val hasWipeCurtain = incomingTransition == ResolvedTransitionKind.WIPE_LEFT ||
                            outgoingTransition == ResolvedTransitionKind.WIPE_LEFT
                        if (hasWipeCurtain) {
                            val wipeCurtainBitmap = getSharedWipeCurtainBitmap()
                            val wipeTransparentBitmap = getSharedTransparentBitmap()

                            overlays += object : BitmapOverlay() {
                                override fun getBitmap(presentationTimeUs: Long): Bitmap {
                                    val anchorX = computeWipeCurtainAnchorX(
                                        presentationTimeUs = presentationTimeUs,
                                        clipDurationUs = chunkDurationUs,
                                        incomingKind = incomingTransition,
                                        outgoingKind = outgoingTransition,
                                        transitionHalfDurationUs = transitionHalfDurUs
                                    )
                                    return if (anchorX != null) wipeCurtainBitmap else wipeTransparentBitmap
                                }

                                override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                                    val anchorX = computeWipeCurtainAnchorX(
                                        presentationTimeUs = presentationTimeUs,
                                        clipDurationUs = chunkDurationUs,
                                        incomingKind = incomingTransition,
                                        outgoingKind = outgoingTransition,
                                        transitionHalfDurationUs = transitionHalfDurUs
                                    )
                                    return if (anchorX != null) {
                                        // Media3 的两个锚点各限于 [-1, 1]。满帧幕布用两者之差表示 ±2 的位移。
                                        val halfOffset = anchorX / 2f
                                        OverlaySettings.Builder()
                                            .setOverlayFrameAnchor(-halfOffset, 0f)
                                            .setBackgroundFrameAnchor(halfOffset, 0f)
                                            .setScale(transitionScaleX, transitionScaleY)
                                            .build()
                                    } else {
                                        transitionOverlaySettings
                                    }
                                }
                            }
                        }

                        val hasFadeTransition = incomingTransition == ResolvedTransitionKind.FADE_BLACK ||
                            incomingTransition == ResolvedTransitionKind.FLASH_WHITE ||
                            outgoingTransition == ResolvedTransitionKind.FADE_BLACK ||
                            outgoingTransition == ResolvedTransitionKind.FLASH_WHITE
                        if (hasFadeTransition) {
                            val whiteSolidBitmap = if (
                                incomingTransition == ResolvedTransitionKind.FLASH_WHITE ||
                                outgoingTransition == ResolvedTransitionKind.FLASH_WHITE
                            ) {
                                getSharedWhiteSolidBitmap()
                            } else {
                                null
                            }
                            val blackSolidBitmap = if (
                                incomingTransition == ResolvedTransitionKind.FADE_BLACK ||
                                outgoingTransition == ResolvedTransitionKind.FADE_BLACK
                            ) {
                                getSharedBlackSolidBitmap()
                            } else {
                                null
                            }
                            val transparentBitmap = getSharedTransparentBitmap()

                            overlays += object : BitmapOverlay() {
                                override fun getBitmap(presentationTimeUs: Long): Bitmap {
                                    val activeKind = resolveActiveFadeTransitionKind(
                                        presentationTimeUs = presentationTimeUs,
                                        clipDurationUs = chunkDurationUs,
                                        incomingKind = incomingTransition,
                                        outgoingKind = outgoingTransition,
                                        transitionHalfDurationUs = transitionHalfDurUs
                                    )
                                    return when (activeKind) {
                                        ResolvedTransitionKind.FLASH_WHITE -> whiteSolidBitmap ?: transparentBitmap
                                        ResolvedTransitionKind.FADE_BLACK -> blackSolidBitmap ?: transparentBitmap
                                        else -> transparentBitmap
                                    }
                                }

                                override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                                    val alpha = computeTransitionFadeAlpha(
                                        presentationTimeUs = presentationTimeUs,
                                        clipDurationUs = chunkDurationUs,
                                        incomingKind = incomingTransition,
                                        outgoingKind = outgoingTransition,
                                        transitionHalfDurationUs = transitionHalfDurUs
                                    )
                                    return OverlaySettings.Builder()
                                        .setScale(transitionScaleX, transitionScaleY)
                                        .setAlphaScale(alpha)
                                        .build()
                                }
                            }
                        }
                        if (watermarkBitmap != null) {
                            overlays += BitmapOverlay.createStaticBitmapOverlay(
                                watermarkBitmap,
                                watermarkOverlaySettings
                            )
                        }
                        if (overlays.isNotEmpty()) {
                            videoEffects += OverlayEffect(overlays)
                        }
                        buildShotVideoItem(segment, rawVideoDurMs, chunkTrimStartMs, chunkTrimEndMs, videoEffects)
                    }
                }

                fun buildBookendVideoItem(bookendFile: File, bookendHasAudio: Boolean): EditedMediaItem {
                    val builder = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(bookendFile)))
                    // 当存在独立音轨（Sequence 1）时，片头/片尾原声已通过 audioItems 保留并参与混音，
                    // 因此视频轨移除音频避免重复叠音；无独立音轨时仅对无音轨片头/片尾保持静默，有音轨则直接保留原声。
                    if (hasAudioTrack || !bookendHasAudio) {
                        builder.setRemoveAudio(true)
                    }
                    val effects = mutableListOf<Effect>()
                    if (shouldClampResolution) {
                        effects += Presentation.createForWidthAndHeight(
                            targetWidth,
                            targetHeight,
                            Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                        )
                    }
                    if (shouldClampFps) {
                        effects += FrameDropEffect.createDefaultFrameDropEffect(
                            safeExportSpec.recommendedFps.toFloat()
                        )
                    }
                    if (hasFilmColorGrade) {
                        effects += RgbMatrix { _, _ -> buildFilmColorMatrix(filmColorGrade) }
                    }
                    if (watermarkBitmap != null) {
                        effects += OverlayEffect(
                            listOf(
                                BitmapOverlay.createStaticBitmapOverlay(
                                    watermarkBitmap,
                                    watermarkOverlaySettings
                                )
                            )
                        )
                    }
                    if (effects.isNotEmpty()) {
                        builder.setEffects(Effects(emptyList(), effects))
                    }
                    return builder.build()
                }

                val allVideoEditedItems = buildList {
                    if (validIntroVideoFile != null) add(buildBookendVideoItem(validIntroVideoFile, prepared.introHasAudio))
                    addAll(videoEditedItems)
                    if (validOutroVideoFile != null) add(buildBookendVideoItem(validOutroVideoFile, prepared.outroHasAudio))
                }

                val sequences = mutableListOf<EditedMediaItemSequence>()
                sequences += EditedMediaItemSequence.Builder(allVideoEditedItems).build()

                if (hasAudioTrack && audioEditedItems.isNotEmpty()) {
                    sequences += EditedMediaItemSequence.Builder(audioEditedItems).build()
                }

                if (validBgmFile != null && hasBgmCandidate) {
                    val bgmEditedItems = EpisodeAudioMixPipeline.buildBgmEditedMediaItems(
                        bgmFile = validBgmFile,
                        bgmDurationMs = bgmDurationMs,
                        totalVideoDurationMs = totalVideoDurationMs,
                        bgmVolume = bgmVolume,
                        segments = validSegments,
                        effectiveDurationsMs = effectiveDurationsMs,
                        voiceDurationsMs = prepared.voiceDurationsMs,
                        introDurationMs = prepared.introDurationMs
                    )
                    if (bgmEditedItems.isNotEmpty()) {
                        sequences += EditedMediaItemSequence.Builder(bgmEditedItems).build()
                    }
                }

                buildEpisodeComposition(sequences)
            }
            timeoutMs = (totalVideoDurationMs * 6L).coerceIn(MIN_EXPORT_TIMEOUT_MS, MAX_EXPORT_TIMEOUT_MS)
            withContext(Dispatchers.Main) {
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<File> { cont ->
                        val handler = Handler(Looper.getMainLooper())
                        val progressHolder = ProgressHolder()
                        val settled = AtomicBoolean(false)
                        lateinit var transformer: Transformer
                        lateinit var listener: Transformer.Listener

                        val progressPoller = object : Runnable {
                            override fun run() {
                                if (!cont.isActive || settled.get()) return
                                val state = runCatching { transformer.getProgress(progressHolder) }
                                    .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                                    onProgress(progressHolder.progress.coerceIn(5, 99))
                                }
                                handler.postDelayed(this, 250L)
                            }
                        }

                        fun finalizeOnMain(
                            deleteWorkingOutput: Boolean,
                            runOverlayCleanups: Boolean = false
                        ) {
                            handler.removeCallbacks(progressPoller)
                            runCatching { transformer.removeListener(listener) }
                            cleanupResources(
                                deleteWorkingOutput = deleteWorkingOutput,
                                recycleBitmaps = true,
                                runOverlayCleanups = runOverlayCleanups
                            )
                        }

                        listener = object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                if (!settled.compareAndSet(false, true)) return
                                transformerCompleted.set(true)
                                finalizeOnMain(deleteWorkingOutput = false, runOverlayCleanups = true)
                                if (cont.isActive) cont.resume(workingOutputFile)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException
                            ) {
                                if (!settled.compareAndSet(false, true)) return
                                finalizeOnMain(deleteWorkingOutput = true, runOverlayCleanups = true)
                                if (cont.isActive) cont.resumeWithException(exportException)
                            }
                        }

                        transformer = Transformer.Builder(context)
                            .setLooper(Looper.getMainLooper())
                            .setVideoMimeType(MimeTypes.VIDEO_H264)
                            .setEncoderFactory(
                                DefaultEncoderFactory.Builder(context)
                                    .setEnableFallback(true)
                                    .build()
                            )
                            .addListener(listener)
                            .build()

                        transformerHandoff.set(true)
                        cont.invokeOnCancellation {
                            if (!settled.compareAndSet(false, true)) return@invokeOnCancellation
                            handler.removeCallbacks(progressPoller)
                            val cancelAction = Runnable {
                                runCatching { transformer.removeListener(listener) }
                                val cancelledCleanly = runCatching { transformer.cancel() }.isSuccess
                                cleanupResources(
                                    deleteWorkingOutput = true,
                                    recycleBitmaps = cancelledCleanly,
                                    runOverlayCleanups = cancelledCleanly
                                )
                            }
                            if (Looper.myLooper() == Looper.getMainLooper()) {
                                cancelAction.run()
                            } else {
                                handler.post(cancelAction)
                            }
                        }

                        if (!cont.isActive || settled.get()) return@suspendCancellableCoroutine
                        try {
                            transformer.start(composition, workingOutputFile.absolutePath)
                            handler.postDelayed(progressPoller, 200L)
                        } catch (t: Throwable) {
                            if (settled.compareAndSet(false, true)) {
                                finalizeOnMain(deleteWorkingOutput = true, runOverlayCleanups = true)
                            }
                            if (cont.isActive) cont.resumeWithException(t)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            if (transformerCompleted.get()) workingOutputFile.delete()
            throw e
        } finally {
            // 仅当尚未移交 Transformer 生命周期时在此兜底回收；
            // 移交后由 onCompleted/onError/cancelAction 负责回收，LazySubtitleBitmapOverlay.release() 负责其缓存位图。
            if (!transformerHandoff.get()) {
                cleanupResources(
                    deleteWorkingOutput = true,
                    recycleBitmaps = true,
                    runOverlayCleanups = true
                )
            }
        }

        val completedWorkingFile = resultWorkingFile ?: run {
            if (transformerCompleted.get()) workingOutputFile.delete()
            throw IllegalStateException("视频合成超时（超过 ${timeoutMs / 1000L} 秒）")
        }
        val completedFile = try {
            withContext(Dispatchers.IO) {
                finalizeOutputFile(
                    workingOutputFile = completedWorkingFile,
                    outputFile = outputFile,
                    missingErrorPrefix = "视频合成输出文件缺失或为空"
                )
            }
        } finally {
            completedWorkingFile.delete()
        }
        onProgress(100)
        if (reuseCachedIfUnchanged && renderFingerprint != null) {
            withContext(Dispatchers.IO) {
                RenderFingerprintCache.recordRenderedOutput(renderFingerprint, completedFile)
            }
        }
        return completedFile
        } finally {
            work.close()
        }
    }

    @OptIn(UnstableApi::class)
    internal fun buildShotVideoItem(
        segment: ShotRenderSegment,
        sourceDurationMs: Long,
        trimStartMs: Long,
        trimEndMs: Long,
        videoEffects: List<Effect> = emptyList()
    ): EditedMediaItem {
        val item = MediaItem.Builder().setUri(Uri.fromFile(segment.videoFile))
        if (trimStartMs > 0L || trimEndMs < sourceDurationMs) {
            item.setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(trimStartMs)
                .setEndPositionMs(trimEndMs)
                .build())
        }
        return EditedMediaItem.Builder(item.build())
            .setRemoveAudio(segment.hasReplacementAudio())
            .setEffects(Effects(emptyList(), videoEffects))
            .build()
    }

    @OptIn(UnstableApi::class)
    internal fun buildEpisodeComposition(sequences: List<EditedMediaItemSequence>): Composition =
        Composition.Builder(sequences)
            .setEffects(Effects(listOf(TruePeakLimiterAudioProcessor(ceilingDbtp = -1.0f)), emptyList()))
            // Media3 1.5.1 requires a forced track when audio first appears after a silent clip.
            .experimentalSetForceAudioTrack(true)
            .build()

    private fun probeMediaInfo(file: File, fallbackMs: Long): MediaProbeInfo {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: fallbackMs
            val rawWidth = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?: 0
            val rawHeight = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?: 0
            val rotation = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()
                ?: 0
            val displayWidth = if (rotation == 90 || rotation == 270) rawHeight else rawWidth
            val displayHeight = if (rotation == 90 || rotation == 270) rawWidth else rawHeight
            val hasVideo = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                ?.equals("yes", ignoreCase = true)
            val hasAudio = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                ?.equals("yes", ignoreCase = true)
            val captureFps = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()
                ?.takeIf { it.isFinite() && it > 1f }
                ?: 0f
            val derivedFps = if (captureFps > 1f) {
                captureFps
            } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P && durationMs > 0L) {
                val frameCount = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                    ?.toLongOrNull()
                    ?: 0L
                if (frameCount > 1L) {
                    (frameCount.toFloat() * 1000f / durationMs.toFloat()).takeIf { it.isFinite() && it > 1f } ?: 0f
                } else {
                    0f
                }
            } else {
                0f
            }
            MediaProbeInfo(
                durationMs = durationMs,
                displayWidth = displayWidth,
                displayHeight = displayHeight,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                frameRate = derivedFps
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MediaProbeInfo(durationMs = fallbackMs, displayWidth = 0, displayHeight = 0, hasVideo = null, hasAudio = null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    internal fun buildBgmClipDurationsMs(
        bgmDurationMs: Long,
        totalVideoDurationMs: Long
    ): List<Long> = EpisodeAudioMixPipeline.buildBgmClipDurationsMs(
        bgmDurationMs = bgmDurationMs,
        totalVideoDurationMs = totalVideoDurationMs
    )

    internal fun computeDialogueDuckingIntervalsMs(
        durationsMs: List<Long>,
        hasVoiceover: List<Boolean>
    ): List<LongRange> = EpisodeAudioMixPipeline.computeDialogueDuckingIntervalsMs(
        durationsMs = durationsMs,
        hasVoiceover = hasVoiceover
    )

    internal fun buildVoiceDuckingIntervalsMs(
        segments: List<ShotRenderSegment>,
        effectiveDurationsMs: List<Long>,
        voiceDurationsMs: List<Long> = emptyList(),
        introDurationMs: Long = 0L
    ): List<DuckingInterval> = EpisodeAudioMixPipeline.buildVoiceDuckingIntervalsMs(
        segments = segments,
        effectiveDurationsMs = effectiveDurationsMs,
        voiceDurationsMs = voiceDurationsMs,
        introDurationMs = introDurationMs
    )

    internal fun resolveTargetResolution(aspectRatio: String): Pair<Int, Int> {
        return when (VideoAspectRatio.fromRatio(aspectRatio)) {
            VideoAspectRatio.LANDSCAPE_16_9 -> LANDSCAPE_VIDEO_WIDTH to LANDSCAPE_VIDEO_HEIGHT
            VideoAspectRatio.CINEMA_21_9 -> CINEMA_VIDEO_WIDTH to CINEMA_VIDEO_HEIGHT
            VideoAspectRatio.PORTRAIT_9_16 -> NORMALIZED_VIDEO_WIDTH to NORMALIZED_VIDEO_HEIGHT
        }
    }

    internal fun resolveTargetResolution(
        aspectRatio: String,
        qualityPreset: ExportQualityPreset
    ): Pair<Int, Int> {
        val shortSide = qualityPreset.targetShortSide
        return when (VideoAspectRatio.fromRatio(aspectRatio)) {
            VideoAspectRatio.LANDSCAPE_16_9 -> (shortSide * 16 / 9) to shortSide
            VideoAspectRatio.CINEMA_21_9 -> if (qualityPreset == ExportQualityPreset.DRAFT_720P) {
                1680 to 720
            } else {
                2560 to 1080
            }
            VideoAspectRatio.PORTRAIT_9_16 -> shortSide to (shortSide * 16 / 9)
        }
    }

    internal fun resolveCodecSafeExportSpec(
        aspectRatio: String,
        qualityPreset: ExportQualityPreset,
        requestedFps: Int = DEFAULT_EXPORT_FPS,
        codecReport: DeviceCodecReport? = null
    ): ExportSafetyRecommendation {
        val (reqWidth, reqHeight) = resolveTargetResolution(aspectRatio, qualityPreset)
        val safeReqFps = requestedFps.coerceAtLeast(1)
        val report = codecReport
            ?: runCatching { DeviceCodecDiagnostics.probeDeviceCodecs() }.getOrNull()
            ?: DeviceCodecDiagnostics.buildReportFromCapabilities(
                h264 = emptyList(),
                hevc = emptyList(),
                aac = emptyList()
            )
        return DeviceCodecDiagnostics.recommendSafeExportSpec(
            report = report,
            requestedWidth = reqWidth,
            requestedHeight = reqHeight,
            requestedFps = safeReqFps
        )
    }

    internal fun resolveEndCardCanvasSize(aspectRatio: VideoAspectRatio): Pair<Int, Int> =
        EpisodeSubtitleWatermarkRenderer.resolveEndCardCanvasSize(aspectRatio)

    internal fun resolveEndCardCanvasSize(aspectRatio: String): Pair<Int, Int> =
        EpisodeSubtitleWatermarkRenderer.resolveEndCardCanvasSize(aspectRatio)

    internal fun resolveColdOpenSubtitleText(isLandscape: Boolean): String =
        EpisodeSubtitleWatermarkRenderer.resolveColdOpenSubtitleText(isLandscape)

    internal fun resolveColdOpenSubtitleText(aspectRatio: String): String =
        EpisodeSubtitleWatermarkRenderer.resolveColdOpenSubtitleText(aspectRatio)

    internal fun probeHasAudioTrack(file: File): Boolean {
        if (!file.exists() || !file.isFile || !file.canRead() || file.length() <= 0L) return false
        return probeMediaInfo(file, fallbackMs = 1000L).hasAudio == true
    }

    internal fun prepareSegmentAudioForWavPipeline(
        audio: File,
        tmpWav: File,
        decoder: (File, File) -> File = ::ensurePcm16MonoWav
    ): File = EpisodeAudioMixPipeline.prepareSegmentAudioForWavPipeline(
        audio = audio,
        tmpWav = tmpWav,
        decoder = decoder
    )

    internal fun ensurePcm16MonoWav(inputAudio: File, outputWav: File): File =
        EpisodeAudioMixPipeline.ensurePcm16MonoWav(
            inputAudio = inputAudio,
            outputWav = outputWav
        )

    internal fun computeSubtitleOverlayScale(
        videoWidthPx: Int,
        canvasWidth: Int = SUBTITLE_CANVAS_WIDTH
    ): Float = EpisodeSubtitleWatermarkRenderer.computeSubtitleOverlayScale(
        videoWidthPx = videoWidthPx,
        canvasWidth = canvasWidth
    )

    internal fun resolveSubtitleAnchorY(respectVerticalSafeArea: Boolean): Float =
        EpisodeSubtitleWatermarkRenderer.resolveSubtitleAnchorY(respectVerticalSafeArea)

    internal fun resolveSubtitleAnchorY(
        respectVerticalSafeArea: Boolean,
        aspectRatio: String,
        verticalOffsetNdc: Float = 0f
    ): Float = EpisodeSubtitleWatermarkRenderer.resolveSubtitleAnchorY(
        respectVerticalSafeArea = respectVerticalSafeArea,
        aspectRatio = aspectRatio,
        verticalOffsetNdc = verticalOffsetNdc
    )

    internal data class TimedSubtitleCue(
        val text: String,
        val startMs: Long,
        val endMs: Long,
        val isNarration: Boolean,
        val speakerName: String = "",
        val speakerColorHex: Long = 0L
    )

    internal fun buildSegmentSubtitleCues(
        narration: String,
        dialogue: String,
        durationMs: Long,
        defaultSpeakerName: String = "",
        defaultSpeakerColorHex: Long = 0L,
        speakerColorByName: Map<String, Long> = emptyMap()
    ): List<TimedSubtitleCue> = EpisodeSubtitleWatermarkRenderer.buildSegmentSubtitleCues(
        narration = narration,
        dialogue = dialogue,
        durationMs = durationMs,
        defaultSpeakerName = defaultSpeakerName,
        defaultSpeakerColorHex = defaultSpeakerColorHex,
        speakerColorByName = speakerColorByName
    )

    /**
     * 当有效分镜时长（因配音长于原视频而扩展）大于单次视频片段时长时，
     * 通过循环衔接原视频裁剪区间，使视频轨总时长等于可实现的目标时长。
     *
     * 时长规则集中在 [EpisodeTimelinePlanner]，字幕与剪辑工程导出复用同一套计算。
     */
    internal fun buildExtendedVideoClipPlan(
        trimStartMs: Long,
        trimEndMs: Long,
        targetDurationMs: Long
    ): List<Pair<Long, Long>> = EpisodeTimelinePlanner.buildClipPlan(
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        targetDurationMs = targetDurationMs
    )

    /**
     * 在“每段都不短于最小裁剪时长、且不超过源裁剪区间”的约束下，
     * 向上取整到可实现的视频轨时长。视频轨与音频轨必须使用同一个值。
     */
    internal fun resolveAchievableClipTargetMs(
        trimStartMs: Long,
        trimEndMs: Long,
        targetDurationMs: Long
    ): Long = EpisodeTimelinePlanner.resolveAchievableClipTargetMs(
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        targetDurationMs = targetDurationMs
    )

    /** 循环计划的实际总时长。 */
    internal fun plannedClipDurationMs(plan: List<Pair<Long, Long>>): Long =
        EpisodeTimelinePlanner.plannedDurationMs(plan)

    internal fun writeSilenceWav(file: File, durationMs: Long) =
        EpisodeAudioMixPipeline.writeSilenceWav(file = file, durationMs = durationMs)

    internal fun computeEffectiveTrimRange(
        trimStartMs: Long,
        trimEndMs: Long,
        clipDurationMs: Long
    ): Pair<Long, Long> = EpisodeTimelinePlanner.computeEffectiveTrimRange(
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        clipDurationMs = clipDurationMs
    )

    internal fun applyAudioOffsetToWav(
        inputWav: File,
        outputWav: File,
        offsetMs: Long
    ): File = EpisodeAudioMixPipeline.applyAudioOffsetToWav(
        inputWav = inputWav,
        outputWav = outputWav,
        offsetMs = offsetMs
    )

    internal fun splitDialogueIntoSubtitleBeats(
        dialogue: String,
        durationMs: Long
    ): List<Triple<String, Long, Long>> = EpisodeSubtitleWatermarkRenderer.splitDialogueIntoSubtitleBeats(
        dialogue = dialogue,
        durationMs = durationMs
    )

    fun renderSubtitleBitmap(
        dialogue: String,
        subtitleStyle: SubtitleStylePreset = SubtitleStylePreset.HONGGUO_GOLD,
        speakerName: String = "",
        speakerColorHex: Long = 0L,
        isLandscape: Boolean = false,
        isNarration: Boolean = false,
        burnInConfig: SubtitleBurnInConfig = SubtitleBurnInConfig()
    ): Bitmap = EpisodeSubtitleWatermarkRenderer.renderSubtitleBitmap(
        dialogue = dialogue,
        subtitleStyle = subtitleStyle,
        speakerName = speakerName,
        speakerColorHex = speakerColorHex,
        isLandscape = isLandscape,
        isNarration = isNarration,
        burnInConfig = burnInConfig
    )

    internal fun renderEpisodeBadgeBitmap(badgeText: String): Bitmap =
        EpisodeSubtitleWatermarkRenderer.renderEpisodeBadgeBitmap(badgeText)

    internal fun renderHookBannerBitmap(hookText: String): Bitmap =
        EpisodeSubtitleWatermarkRenderer.renderHookBannerBitmap(hookText)

    internal fun renderColdOpenTitleBitmap(
        titleText: String,
        isLandscape: Boolean = false,
        customSubtitle: String = ""
    ): Bitmap = EpisodeSubtitleWatermarkRenderer.renderColdOpenTitleBitmap(
        titleText = titleText,
        isLandscape = isLandscape,
        customSubtitle = customSubtitle
    )

    internal fun renderTransitionFlashBitmap(type: ShotTransitionType, alpha: Int): Bitmap =
        EpisodeSubtitleWatermarkRenderer.renderTransitionFlashBitmap(type = type, alpha = alpha)

    fun renderCliffhangerEndCardBitmap(
        hookText: String,
        nextEpisodeLabel: String = "下集更精彩 · 点击追更",
        width: Int = END_CARD_CANVAS_WIDTH,
        height: Int = END_CARD_CANVAS_HEIGHT
    ): Bitmap = EpisodeSubtitleWatermarkRenderer.renderCliffhangerEndCardBitmap(
        hookText = hookText,
        nextEpisodeLabel = nextEpisodeLabel,
        width = width,
        height = height
    )

    internal fun renderWatermarkBitmap(
        watermarkText: String,
        corner: WatermarkCorner = WatermarkCorner.BOTTOM_RIGHT
    ): Bitmap = EpisodeSubtitleWatermarkRenderer.renderWatermarkBitmap(watermarkText, corner)

    /**
     * 免重绘跨画幅重构图：将 [sourceFile] 转换为 [targetWidth] x [targetHeight] 输出至 [outputFile]。
     *
     * 支持：
     * - [ReframeMode.CENTER_CROP]：等比放大并居中裁剪填满目标画幅；
     * - [ReframeMode.BLUR_PILLARBOX]：等比完整保留原画面，两侧/上下黑边填充经高斯/双线性虚化压暗的原视频背景；
     * - [ReframeMode.OFFSET_CROP]：按 [horizontalOffsetFraction]（`[-1f, 1f]`）偏移水平裁剪窗口，保留人物/主体焦点。
     *
     * 启动 Media3 转码前自动调用 [StorageSpaceGuard.requireAvailableBytes] 执行磁盘空间预检。
     */
    @OptIn(UnstableApi::class)
    suspend fun reframeVideo(
        context: Context,
        sourceFile: File,
        outputFile: File,
        targetWidth: Int,
        targetHeight: Int,
        mode: ReframeMode = ReframeMode.BLUR_PILLARBOX,
        horizontalOffsetFraction: Float = 0f,
        onProgress: (Int) -> Unit = {}
    ): Result<File> = try {
        if (!sourceFile.exists() || !sourceFile.isFile || !sourceFile.canRead() || sourceFile.length() <= 0L) {
            Result.failure(IllegalArgumentException("源视频文件不存在或为空: ${sourceFile.absolutePath}"))
        } else if (targetWidth < 16 || targetHeight < 16) {
            Result.failure(IllegalArgumentException("目标分辨率无效: ${targetWidth}x${targetHeight}"))
        } else {
            val safeTargetWidth = (targetWidth and 1.inv()).coerceAtLeast(16)
            val safeTargetHeight = (targetHeight and 1.inv()).coerceAtLeast(16)
            outputFile.parentFile?.mkdirs()
            val targetDir = outputFile.parentFile ?: context.cacheDir

            val estimatedBytes = StorageSpaceGuard.estimateRequiredBytes(
                inputFiles = listOf(sourceFile),
                multiplier = 2.0,
                minBytes = 32L * 1024L * 1024L
            )
            val spaceCheck = withContext(Dispatchers.IO) {
                StorageSpaceGuard.requireAvailableBytes(
                    targetDir = targetDir,
                    requiredBytes = estimatedBytes
                )
            }
            if (spaceCheck.isFailure) {
                Result.failure(spaceCheck.exceptionOrNull() ?: IllegalStateException("存储空间不足"))
            } else {
                val (srcWidth, srcHeight, srcDurationMs, sampleFrame) = withContext(Dispatchers.IO) {
                    probeSourceVideoForReframe(sourceFile, extractFrame = (mode == ReframeMode.BLUR_PILLARBOX))
                }
                val pillarboxBitmap = withContext(Dispatchers.Default) {
                    try {
                        if (mode == ReframeMode.BLUR_PILLARBOX) {
                            val fitted = computeFittedVideoRect(srcWidth, srcHeight, safeTargetWidth, safeTargetHeight)
                            val needsBackdrop = fitted.left > 1f || fitted.top > 1f ||
                                fitted.right < safeTargetWidth - 1f || fitted.bottom < safeTargetHeight - 1f
                            if (needsBackdrop) {
                                renderBlurPillarboxOverlayBitmap(
                                    sourceFrame = sampleFrame,
                                    targetWidth = safeTargetWidth,
                                    targetHeight = safeTargetHeight,
                                    sourceWidth = srcWidth,
                                    sourceHeight = srcHeight
                                )
                            } else {
                                null
                            }
                        } else {
                            null
                        }
                    } finally {
                        if (sampleFrame != null && !sampleFrame.isRecycled) {
                            runCatching { sampleFrame.recycle() }
                        }
                    }
                }

                val workingOutputFile = File(
                    targetDir,
                    ".tmp_reframe_${System.nanoTime()}_${outputFile.name}"
                )
                val pillarboxRecycled = AtomicBoolean(false)
                fun recyclePillarboxBitmap() {
                    if (pillarboxBitmap != null && pillarboxRecycled.compareAndSet(false, true)) {
                        runCatching {
                            if (!pillarboxBitmap.isRecycled) {
                                pillarboxBitmap.recycle()
                            }
                        }
                    }
                }
                val transformerHandoff = AtomicBoolean(false)
                val work = ActiveMediaWork.acquire(targetDir)
                try {
                    val videoEffects = buildReframeVideoEffects(
                        sourceWidth = srcWidth,
                        sourceHeight = srcHeight,
                        targetWidth = safeTargetWidth,
                        targetHeight = safeTargetHeight,
                        mode = mode,
                        horizontalOffsetFraction = horizontalOffsetFraction,
                        pillarboxOverlayBitmap = pillarboxBitmap
                    )
                    val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(sourceFile)))
                        .setEffects(Effects(emptyList(), videoEffects))
                        .build()
                    val sequence = EditedMediaItemSequence.Builder(listOf(editedItem)).build()
                    val composition = Composition.Builder(listOf(sequence)).build()

                    val timeoutMs = (srcDurationMs * 6L).coerceIn(MIN_EXPORT_TIMEOUT_MS, MAX_EXPORT_TIMEOUT_MS)
                    val reframedWorking = withContext(Dispatchers.Main) {
                        withTimeoutOrNull(timeoutMs) {
                            suspendCancellableCoroutine<File> { cont ->
                                val handler = Handler(Looper.getMainLooper())
                                val progressHolder = ProgressHolder()
                                val settled = AtomicBoolean(false)
                                lateinit var transformer: Transformer
                                lateinit var listener: Transformer.Listener

                                val progressPoller = object : Runnable {
                                    override fun run() {
                                        if (!cont.isActive || settled.get()) return
                                        val state = runCatching { transformer.getProgress(progressHolder) }
                                            .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                                            onProgress(progressHolder.progress.coerceIn(5, 99))
                                        }
                                        handler.postDelayed(this, 250L)
                                    }
                                }

                                fun cleanupWorking() {
                                    runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                                }

                                listener = object : Transformer.Listener {
                                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                        if (!settled.compareAndSet(false, true)) return
                                        handler.removeCallbacks(progressPoller)
                                        runCatching { transformer.removeListener(listener) }
                                        recyclePillarboxBitmap()
                                        if (cont.isActive) cont.resume(workingOutputFile)
                                    }

                                    override fun onError(
                                        composition: Composition,
                                        exportResult: ExportResult,
                                        exportException: ExportException
                                    ) {
                                        if (!settled.compareAndSet(false, true)) return
                                        handler.removeCallbacks(progressPoller)
                                        runCatching { transformer.removeListener(listener) }
                                        cleanupWorking()
                                        recyclePillarboxBitmap()
                                        if (cont.isActive) cont.resumeWithException(exportException)
                                    }
                                }

                                transformer = Transformer.Builder(context)
                                    .setLooper(Looper.getMainLooper())
                                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                                    .setEncoderFactory(
                                        DefaultEncoderFactory.Builder(context)
                                            .setEnableFallback(true)
                                            .build()
                                    )
                                    .addListener(listener)
                                    .build()

                                transformerHandoff.set(true)
                                cont.invokeOnCancellation {
                                    if (!settled.compareAndSet(false, true)) return@invokeOnCancellation
                                    handler.removeCallbacks(progressPoller)
                                    val cancelAction = Runnable {
                                        runCatching { transformer.removeListener(listener) }
                                        val cancelledCleanly = runCatching { transformer.cancel() }.isSuccess
                                        cleanupWorking()
                                        if (cancelledCleanly) {
                                            recyclePillarboxBitmap()
                                        }
                                    }
                                    if (Looper.myLooper() == Looper.getMainLooper()) {
                                        cancelAction.run()
                                    } else {
                                        handler.post(cancelAction)
                                    }
                                }

                                if (!cont.isActive || settled.get()) return@suspendCancellableCoroutine
                                try {
                                    transformer.start(composition, workingOutputFile.absolutePath)
                                    handler.postDelayed(progressPoller, 250L)
                                } catch (t: Throwable) {
                                    if (settled.compareAndSet(false, true)) {
                                        handler.removeCallbacks(progressPoller)
                                        runCatching { transformer.removeListener(listener) }
                                        cleanupWorking()
                                        recyclePillarboxBitmap()
                                    }
                                    if (cont.isActive) cont.resumeWithException(t)
                                }
                            }
                        }
                    } ?: throw IllegalStateException("跨画幅重构图超时（超过 ${timeoutMs / 1000L} 秒）")

                    val reframed = withContext(Dispatchers.IO) {
                        ensureActive()
                        finalizeOutputFile(
                            workingOutputFile = reframedWorking,
                            outputFile = outputFile,
                            missingErrorPrefix = "跨画幅重构图输出文件缺失或为空"
                        )
                    }
                    onProgress(100)
                    Result.success(reframed)
                } finally {
                    // 仅当尚未移交 Transformer 生命周期时在此兜底回收；
                    // 移交后由 onCompleted/onError/cancelAction(主线程 cancel 之后) 负责回收，避免 GL 纹理上传期间提前 recycle。
                    if (!transformerHandoff.get()) recyclePillarboxBitmap()
                    runCatching { workingOutputFile.delete() }
                    work.close()
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private data class ReframeSourceProbe(
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val sampleFrame: Bitmap?
    )

    private fun probeSourceVideoForReframe(file: File, extractFrame: Boolean): ReframeSourceProbe {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val w = (if (rot == 90 || rot == 270) rawH else rawW).takeIf { it >= 16 } ?: LANDSCAPE_VIDEO_WIDTH
            val h = (if (rot == 90 || rot == 270) rawW else rawH).takeIf { it >= 16 } ?: LANDSCAPE_VIDEO_HEIGHT
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: 5_000L
            val frame = if (extractFrame) {
                runCatching {
                    retriever.getFrameAtTime((durationMs * 100L).coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L)
                }.getOrNull()
            } else {
                null
            }
            ReframeSourceProbe(width = w, height = h, durationMs = durationMs, sampleFrame = frame)
        } catch (_: Throwable) {
            ReframeSourceProbe(
                width = LANDSCAPE_VIDEO_WIDTH,
                height = LANDSCAPE_VIDEO_HEIGHT,
                durationMs = 5_000L,
                sampleFrame = null
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    @OptIn(UnstableApi::class)
    internal fun buildReframeVideoEffects(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        mode: ReframeMode,
        horizontalOffsetFraction: Float = 0f,
        pillarboxOverlayBitmap: Bitmap? = null
    ): List<Effect> {
        val safeW = (targetWidth and 1.inv()).coerceAtLeast(16)
        val safeH = (targetHeight and 1.inv()).coerceAtLeast(16)
        return when (mode) {
            ReframeMode.CENTER_CROP -> listOf(
                Presentation.createForWidthAndHeight(
                    safeW,
                    safeH,
                    Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                )
            )
            ReframeMode.OFFSET_CROP -> {
                val cropRect = computeOffsetCropNdc(
                    sourceWidth = sourceWidth,
                    sourceHeight = sourceHeight,
                    targetWidth = safeW,
                    targetHeight = safeH,
                    horizontalOffsetFraction = horizontalOffsetFraction
                )
                listOf(
                    Crop(cropRect.left, cropRect.right, cropRect.bottom, cropRect.top),
                    Presentation.createForWidthAndHeight(
                        safeW,
                        safeH,
                        Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                    )
                )
            }
            ReframeMode.BLUR_PILLARBOX -> buildList {
                add(
                    Presentation.createForWidthAndHeight(
                        safeW,
                        safeH,
                        Presentation.LAYOUT_SCALE_TO_FIT
                    )
                )
                if (pillarboxOverlayBitmap != null && !pillarboxOverlayBitmap.isRecycled) {
                    val overlaySettings = OverlaySettings.Builder()
                        .setOverlayFrameAnchor(0f, 0f)
                        .setBackgroundFrameAnchor(0f, 0f)
                        .build()
                    add(
                        OverlayEffect(
                            listOf(
                                BitmapOverlay.createStaticBitmapOverlay(
                                    pillarboxOverlayBitmap,
                                    overlaySettings
                                )
                            )
                        )
                    )
                }
            }
        }
    }

    internal fun computeOffsetCropNdc(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        horizontalOffsetFraction: Float
    ): CropRectNdc {
        val safeSrcW = sourceWidth.coerceAtLeast(1).toFloat()
        val safeSrcH = sourceHeight.coerceAtLeast(1).toFloat()
        val safeDstW = targetWidth.coerceAtLeast(1).toFloat()
        val safeDstH = targetHeight.coerceAtLeast(1).toFloat()
        val srcAspect = safeSrcW / safeSrcH
        val dstAspect = safeDstW / safeDstH
        val clampedOffset = if (horizontalOffsetFraction.isFinite()) {
            horizontalOffsetFraction.coerceIn(-1f, 1f)
        } else {
            0f
        }

        if (srcAspect > dstAspect + 1e-4f) {
            val cropWidthFraction = (dstAspect / srcAspect).coerceIn(0.05f, 1f)
            val cropWidthNdc = 2f * cropWidthFraction
            val maxShiftNdc = (2f - cropWidthNdc) / 2f
            val centerX = clampedOffset * maxShiftNdc
            val left = (centerX - cropWidthNdc / 2f).coerceIn(-1f, 1f - 0.02f)
            val right = (centerX + cropWidthNdc / 2f).coerceIn(left + 0.02f, 1f)
            return CropRectNdc(left = left, right = right, bottom = -1f, top = 1f)
        } else if (dstAspect > srcAspect + 1e-4f) {
            val cropHeightFraction = (srcAspect / dstAspect).coerceIn(0.05f, 1f)
            val cropHeightNdc = 2f * cropHeightFraction
            val halfH = cropHeightNdc / 2f
            return CropRectNdc(left = -1f, right = 1f, bottom = -halfH, top = halfH)
        }
        return CropRectNdc(left = -1f, right = 1f, bottom = -1f, top = 1f)
    }

    internal fun computeFittedVideoRect(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): RectF = EpisodeSubtitleWatermarkRenderer.computeFittedVideoRect(
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
        targetWidth = targetWidth,
        targetHeight = targetHeight
    )

    internal fun renderBlurPillarboxOverlayBitmap(
        sourceFrame: Bitmap?,
        targetWidth: Int,
        targetHeight: Int,
        sourceWidth: Int,
        sourceHeight: Int
    ): Bitmap = EpisodeSubtitleWatermarkRenderer.renderBlurPillarboxOverlayBitmap(
        sourceFrame = sourceFrame,
        targetWidth = targetWidth,
        targetHeight = targetHeight,
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight
    )

    internal fun resolveEffectiveTransitionKind(
        shotTransitionType: String,
        defaultTransitionType: String = "cut"
    ): ResolvedTransitionKind {
        val shotKind = resolveTransitionKind(shotTransitionType)
        if (shotKind != ResolvedTransitionKind.CUT) return shotKind
        val normalizedShot = shotTransitionType.trim().lowercase()
        if (normalizedShot.isEmpty() || normalizedShot == "cut") {
            val defaultKind = resolveTransitionKind(defaultTransitionType)
            if (defaultKind != ResolvedTransitionKind.CUT) {
                return defaultKind
            }
        }
        return ResolvedTransitionKind.CUT
    }

    internal fun resolveWatermarkAnchors(
        corner: WatermarkCorner
    ): Pair<Pair<Float, Float>, Pair<Float, Float>> =
        EpisodeSubtitleWatermarkRenderer.resolveWatermarkAnchors(corner)

    internal fun computeChapterCardAlpha(
        presentationTimeUs: Long,
        displayDurationMs: Long
    ): Float = EpisodeSubtitleWatermarkRenderer.computeChapterCardAlpha(
        presentationTimeUs = presentationTimeUs,
        displayDurationMs = displayDurationMs
    )

    internal fun resolveTransitionKind(transitionType: String): ResolvedTransitionKind {
        return when (transitionType.trim().lowercase()) {
            "flash_white", "flash" -> ResolvedTransitionKind.FLASH_WHITE
            "fade_black", "fade", "dissolve", "crossfade" -> ResolvedTransitionKind.FADE_BLACK
            "slide_left", "slide" -> ResolvedTransitionKind.SLIDE_LEFT
            "wipe_left", "wipe" -> ResolvedTransitionKind.WIPE_LEFT
            else -> when (ShotTransitionType.fromId(transitionType)) {
                ShotTransitionType.FLASH_WHITE -> ResolvedTransitionKind.FLASH_WHITE
                ShotTransitionType.FADE_BLACK -> ResolvedTransitionKind.FADE_BLACK
                ShotTransitionType.CUT -> ResolvedTransitionKind.CUT
            }
        }
    }

    internal fun smoothstep(edge0: Float, edge1: Float, x: Float): Float =
        EpisodeSubtitleWatermarkRenderer.smoothstep(edge0 = edge0, edge1 = edge1, x = x)

    internal fun resolveActiveFadeTransitionKind(
        presentationTimeUs: Long,
        clipDurationUs: Long,
        incomingKind: ResolvedTransitionKind,
        outgoingKind: ResolvedTransitionKind,
        transitionHalfDurationUs: Long = TRANSITION_HALF_DURATION_US
    ): ResolvedTransitionKind {
        val safeHalf = transitionHalfDurationUs.coerceAtLeast(1L)
        if ((incomingKind == ResolvedTransitionKind.FADE_BLACK || incomingKind == ResolvedTransitionKind.FLASH_WHITE) &&
            presentationTimeUs in 0L until safeHalf
        ) {
            return incomingKind
        }
        val tailStartUs = (clipDurationUs - safeHalf).coerceAtLeast(0L)
        if ((outgoingKind == ResolvedTransitionKind.FADE_BLACK || outgoingKind == ResolvedTransitionKind.FLASH_WHITE) &&
            presentationTimeUs in tailStartUs..clipDurationUs
        ) {
            return outgoingKind
        }
        return ResolvedTransitionKind.CUT
    }

    internal fun computeTransitionFadeAlpha(
        presentationTimeUs: Long,
        clipDurationUs: Long,
        incomingKind: ResolvedTransitionKind,
        outgoingKind: ResolvedTransitionKind,
        transitionHalfDurationUs: Long = TRANSITION_HALF_DURATION_US
    ): Float {
        val safeHalf = transitionHalfDurationUs.coerceAtLeast(1L)
        var alpha = 0f
        if ((incomingKind == ResolvedTransitionKind.FADE_BLACK || incomingKind == ResolvedTransitionKind.FLASH_WHITE) &&
            presentationTimeUs in 0L until safeHalf
        ) {
            val progress = (presentationTimeUs.toFloat() / safeHalf.toFloat()).coerceIn(0f, 1f)
            alpha = maxOf(alpha, 1f - smoothstep(0f, 1f, progress))
        }
        val tailStartUs = (clipDurationUs - safeHalf).coerceAtLeast(0L)
        if ((outgoingKind == ResolvedTransitionKind.FADE_BLACK || outgoingKind == ResolvedTransitionKind.FLASH_WHITE) &&
            presentationTimeUs in tailStartUs..clipDurationUs
        ) {
            val progress = ((presentationTimeUs - tailStartUs).toFloat() / safeHalf.toFloat()).coerceIn(0f, 1f)
            alpha = maxOf(alpha, smoothstep(0f, 1f, progress))
        }
        return alpha.coerceIn(0f, 1f)
    }

    internal fun computeTransitionTranslateX(
        presentationTimeUs: Long,
        clipDurationUs: Long,
        incomingKind: ResolvedTransitionKind,
        outgoingKind: ResolvedTransitionKind,
        transitionHalfDurationUs: Long = TRANSITION_HALF_DURATION_US
    ): Float {
        val safeHalf = transitionHalfDurationUs.coerceAtLeast(1L)
        if (incomingKind == ResolvedTransitionKind.SLIDE_LEFT && presentationTimeUs in 0L until safeHalf) {
            val eased = smoothstep(0f, 1f, presentationTimeUs.toFloat() / safeHalf.toFloat())
            return 2f * (1f - eased)
        }
        val tailStartUs = (clipDurationUs - safeHalf).coerceAtLeast(0L)
        if (outgoingKind == ResolvedTransitionKind.SLIDE_LEFT && presentationTimeUs in tailStartUs..clipDurationUs) {
            val eased = smoothstep(0f, 1f, (presentationTimeUs - tailStartUs).toFloat() / safeHalf.toFloat())
            return -2f * eased
        }
        if (incomingKind == ResolvedTransitionKind.WIPE_LEFT && presentationTimeUs in 0L until safeHalf) {
            val eased = smoothstep(0f, 1f, presentationTimeUs.toFloat() / safeHalf.toFloat())
            return 0.12f * (1f - eased)
        }
        if (outgoingKind == ResolvedTransitionKind.WIPE_LEFT && presentationTimeUs in tailStartUs..clipDurationUs) {
            val eased = smoothstep(0f, 1f, (presentationTimeUs - tailStartUs).toFloat() / safeHalf.toFloat())
            return -0.12f * eased
        }
        return 0f
    }

    internal fun computeWipeCurtainAnchorX(
        presentationTimeUs: Long,
        clipDurationUs: Long,
        incomingKind: ResolvedTransitionKind,
        outgoingKind: ResolvedTransitionKind,
        transitionHalfDurationUs: Long = TRANSITION_HALF_DURATION_US
    ): Float? {
        val safeHalf = transitionHalfDurationUs.coerceAtLeast(1L)
        if (incomingKind == ResolvedTransitionKind.WIPE_LEFT && presentationTimeUs in 0L until safeHalf) {
            val eased = smoothstep(0f, 1f, presentationTimeUs.toFloat() / safeHalf.toFloat())
            return -2f * eased
        }
        val tailStartUs = (clipDurationUs - safeHalf).coerceAtLeast(0L)
        if (outgoingKind == ResolvedTransitionKind.WIPE_LEFT && presentationTimeUs in tailStartUs..clipDurationUs) {
            val eased = smoothstep(0f, 1f, (presentationTimeUs - tailStartUs).toFloat() / safeHalf.toFloat())
            return 2f * (1f - eased)
        }
        return null
    }

    @OptIn(UnstableApi::class)
    internal fun createTransitionMatrixTransformation(
        clipDurationUs: Long,
        incomingKind: ResolvedTransitionKind,
        outgoingKind: ResolvedTransitionKind,
        transitionHalfDurationUs: Long = TRANSITION_HALF_DURATION_US
    ): MatrixTransformation = MatrixTransformation { presentationTimeUs ->
        val tx = computeTransitionTranslateX(
            presentationTimeUs = presentationTimeUs,
            clipDurationUs = clipDurationUs,
            incomingKind = incomingKind,
            outgoingKind = outgoingKind,
            transitionHalfDurationUs = transitionHalfDurationUs
        )
        Matrix().apply {
            if (tx != 0f) {
                postTranslate(tx, 0f)
            }
        }
    }

    internal fun renderWipeCurtainBitmap(): Bitmap =
        EpisodeSubtitleWatermarkRenderer.renderWipeCurtainBitmap()

    @OptIn(UnstableApi::class)
    private class LazySubtitleBitmapOverlay(
        private val cues: List<TimedSubtitleCue>,
        private val overlaySettings: OverlaySettings,
        private val timeOffsetUs: Long = 0L,
        private val renderCueBitmap: (TimedSubtitleCue) -> Bitmap
    ) : BitmapOverlay() {
        private val lock = Any()
        private var currentCueIndex: Int = -1
        private var currentBitmap: Bitmap? = null

        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            val targetIndex = resolveSubtitleCueIndex(cues, presentationTimeUs + timeOffsetUs)
            synchronized(lock) {
                val existing = currentBitmap
                if (targetIndex == currentCueIndex && existing != null && !existing.isRecycled) {
                    return existing
                }
                val rendered = renderCueBitmap(cues[targetIndex])
                if (existing != null && existing !== rendered && !existing.isRecycled) {
                    runCatching { existing.recycle() }
                }
                currentCueIndex = targetIndex
                currentBitmap = rendered
                return rendered
            }
        }

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = overlaySettings

        override fun release() {
            try {
                super.release()
            } finally {
                recycleCachedBitmap()
            }
        }

        fun recycleCachedBitmap() {
            synchronized(lock) {
                val existing = currentBitmap
                currentBitmap = null
                currentCueIndex = -1
                if (existing != null && !existing.isRecycled) {
                    runCatching { existing.recycle() }
                }
            }
        }
    }

    companion object {
        private const val SUBTITLE_CANVAS_WIDTH = EpisodeSubtitleWatermarkRenderer.SUBTITLE_CANVAS_WIDTH
        private const val LANDSCAPE_SUBTITLE_CANVAS_WIDTH = EpisodeSubtitleWatermarkRenderer.LANDSCAPE_SUBTITLE_CANVAS_WIDTH
        private const val END_CARD_CANVAS_WIDTH = EpisodeSubtitleWatermarkRenderer.END_CARD_CANVAS_WIDTH
        private const val END_CARD_CANVAS_HEIGHT = EpisodeSubtitleWatermarkRenderer.END_CARD_CANVAS_HEIGHT
        private const val DEFAULT_EXPORT_FPS = 30
        internal const val PORTRAIT_COLD_OPEN_SUBTITLE = EpisodeSubtitleWatermarkRenderer.PORTRAIT_COLD_OPEN_SUBTITLE
        internal const val LANDSCAPE_COLD_OPEN_SUBTITLE = EpisodeSubtitleWatermarkRenderer.LANDSCAPE_COLD_OPEN_SUBTITLE
        private const val CLIFFHANGER_END_CARD_DURATION_US = 1_800_000L
        internal const val TRANSITION_HALF_DURATION_US = 250_000L
        private const val NORMALIZED_VIDEO_WIDTH = 1080
        private const val NORMALIZED_VIDEO_HEIGHT = 1920
        private const val LANDSCAPE_VIDEO_WIDTH = 1280
        private const val LANDSCAPE_VIDEO_HEIGHT = 720
        private const val CINEMA_VIDEO_WIDTH = 1280
        private const val CINEMA_VIDEO_HEIGHT = 540
        private const val MIN_EXPORT_TIMEOUT_MS = 180_000L
        private const val MAX_EXPORT_TIMEOUT_MS = 900_000L

        internal fun resolveSubtitleCueIndex(
            cues: List<TimedSubtitleCue>,
            presentationTimeUs: Long
        ): Int {
            if (cues.size <= 1) return 0
            for (i in cues.indices) {
                val startUs = cues[i].startMs * 1000L
                val endUs = cues[i].endMs * 1000L
                if (presentationTimeUs in startUs until endUs) {
                    return i
                }
            }
            val firstStartUs = cues.first().startMs * 1000L
            return if (presentationTimeUs < firstStartUs) 0 else cues.lastIndex
        }

        internal fun computeEndCardOverlayScale(
            referenceWidth: Int,
            referenceHeight: Int,
            endCardWidth: Int,
            endCardHeight: Int
        ): Float {
            val safeEndW = endCardWidth.coerceAtLeast(1).toFloat()
            val safeEndH = endCardHeight.coerceAtLeast(1).toFloat()
            return minOf(
                referenceWidth.coerceAtLeast(1).toFloat() / safeEndW,
                referenceHeight.coerceAtLeast(1).toFloat() / safeEndH
            ).coerceIn(0.5f, 3.0f)
        }

        internal fun buildWatermarkSignature(
            watermarkText: String,
            corner: WatermarkCorner = WatermarkCorner.BOTTOM_RIGHT,
            opacity: Float = 0.65f
        ): String {
            val resolvedText = watermarkText.trim()
            if (resolvedText.isBlank()) return ""
            val safeOpacity = if (opacity.isFinite()) opacity.coerceIn(0.1f, 1.0f) else 0.65f
            return "$resolvedText|${corner.name}|${safeOpacity.toRawBits()}"
        }

        internal fun buildChapterCardSignature(
            enabled: Boolean = true,
            titleText: String,
            subtitleText: String = "",
            displayDurationMs: Long = 3_000L
        ): String {
            if (!enabled) return "disabled"
            val resolvedTitle = titleText.trim()
            if (resolvedTitle.isBlank()) return ""
            val safeDuration = displayDurationMs.coerceIn(500L, 10_000L)
            return "$resolvedTitle|${subtitleText.trim()}|$safeDuration"
        }

        internal fun finalizeOutputFile(
            workingOutputFile: File,
            outputFile: File,
            missingErrorPrefix: String = "输出文件缺失或为空",
            renameAction: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
            copyAction: (File, File) -> Unit = { src, dst -> src.copyTo(dst, overwrite = true) }
        ): File {
            var stagedFile: File? = null
            try {
                check(workingOutputFile.exists() && workingOutputFile.length() > 0L) {
                    "$missingErrorPrefix: ${workingOutputFile.absolutePath}"
                }
                val sameFile = runCatching {
                    workingOutputFile.canonicalFile == outputFile.canonicalFile
                }.getOrDefault(false)
                if (!sameFile) {
                    val parentDir = outputFile.parentFile
                    parentDir?.mkdirs()
                    if (!renameAction(workingOutputFile, outputFile)) {
                        val candidateStage = File(
                            parentDir ?: workingOutputFile.parentFile ?: File("."),
                            ".tmp_stage_${System.nanoTime()}_${outputFile.name}"
                        )
                        stagedFile = candidateStage
                        copyAction(workingOutputFile, candidateStage)
                        check(candidateStage.isFile && candidateStage.length() == workingOutputFile.length()) {
                            "$missingErrorPrefix: ${candidateStage.absolutePath}"
                        }
                        moveFileAtomically(candidateStage, outputFile)
                        stagedFile = null
                        runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                    }
                }
                return outputFile
            } catch (e: CancellationException) {
                runCatching { stagedFile?.takeIf { it.exists() }?.delete() }
                runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                throw e
            } catch (t: Throwable) {
                runCatching { stagedFile?.takeIf { it.exists() }?.delete() }
                runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                throw t
            }
        }
    }
}
