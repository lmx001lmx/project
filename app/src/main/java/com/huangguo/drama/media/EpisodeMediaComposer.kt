package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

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
    val sfxGain: Float = 0.85f
)

class EpisodeMediaComposer(private val context: Context) {

    private data class MediaProbeInfo(
        val durationMs: Long,
        val displayWidth: Int,
        val hasVideo: Boolean?,
        val hasAudio: Boolean? = null
    )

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
        val voiceDurationsMs: List<Long> = emptyList()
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
    ): File = withContext(Dispatchers.Main) {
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

        val hasSfx = validSegments.any { SfxCueType.fromId(it.sfxCue) != SfxCueType.NONE }
        val hasTransition = validSegments.size > 1 && validSegments.drop(1).any {
            resolveEffectiveTransitionKind(it.transitionType, defaultTransitionType) != ResolvedTransitionKind.CUT
        }
        val hasAudioTrack = hasVoiceoverTrack || hasSfx
        val hasSubtitles = burnSubtitles && validSegments.any { it.dialogue.isNotBlank() || it.narration.isNotBlank() }
        val hasBgmCandidate = bgmFile != null && bgmFile.exists() && bgmFile.isFile && bgmFile.canRead() && bgmFile.length() > 0L
        val hasEpisodeBadge = episodeBadgeText.isNotBlank()
        val hasHookBanner = hookBannerText.isNotBlank()
        val hasColdOpenTitle = chapterCardEnabled && resolvedColdOpenTitle.isNotBlank()
        val hasTrim = validSegments.any { it.trimStartMs > 0L || it.trimEndMs > 0L }
        val hasCliffhangerEndCard = includeCliffhangerEndCard && hasHookBanner
        val hasFilmColorGrade = filmColorGrade != FilmColorGrade.NATURAL
        val hasWatermark = resolvedWatermarkText.isNotBlank()
        val validIntroVideoFile = introVideoFile?.takeIf { it.exists() && it.isFile && it.canRead() && it.length() > 0L }
        val validOutroVideoFile = outroVideoFile?.takeIf { it.exists() && it.isFile && it.canRead() && it.length() > 0L }

        val watermarkSig = if (hasWatermark) {
            "${resolvedWatermarkText}|${resolvedWatermarkCorner.name}|${resolvedWatermarkOpacity.toRawBits()}"
        } else {
            ""
        }
        val chapterCardSig = if (hasColdOpenTitle) {
            "${resolvedColdOpenTitle}|${resolvedColdOpenSubtitle}|${resolvedChapterCardDurationMs}"
        } else if (!chapterCardEnabled) {
            "disabled"
        } else {
            ""
        }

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
                    val parentDir = outputFile.parentFile ?: context.cacheDir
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
                            reusable.copyTo(outputFile, overwrite = true)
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
                return@withContext outputFile
            }
        }

        if (validSegments.size == 1 && !hasAudioTrack && !hasSubtitles && !hasBgmCandidate && !hasEpisodeBadge && !normalizeResolution && !hasSfx && !hasTransition && !hasHookBanner && !hasColdOpenTitle && !hasTrim && !hasCliffhangerEndCard && !hasFilmColorGrade && !hasWatermark && introVideoFile == null && outroVideoFile == null) {
            val singleSource = validSegments.first().videoFile
            val sameFile = runCatching { singleSource.canonicalFile == outputFile.canonicalFile }.getOrDefault(false)
            if (!sameFile) {
                withContext(Dispatchers.IO) {
                    singleSource.copyTo(outputFile, overwrite = true)
                }
            }
            if (reuseCachedIfUnchanged && renderFingerprint != null) {
                withContext(Dispatchers.IO) {
                    RenderFingerprintCache.recordRenderedOutput(renderFingerprint, outputFile)
                }
            }
            onProgress(100)
            return@withContext outputFile
        }

        val generatedGapFiles = mutableListOf<File>()
        val subtitleBitmaps = mutableListOf<Bitmap>()
        val workingOutputFile = File(
            outputFile.parentFile ?: context.cacheDir,
            ".tmp_compose_${System.nanoTime()}_${outputFile.name}"
        )

        fun cleanupResources(deleteWorkingOutput: Boolean) {
            generatedGapFiles.forEach { file -> runCatching { if (file.exists()) file.delete() } }
            generatedGapFiles.clear()
            subtitleBitmaps.forEach { bmp ->
                runCatching {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
            subtitleBitmaps.clear()
            if (deleteWorkingOutput) {
                runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
            }
        }

        val composition: Composition
        val totalVideoDurationMs: Long
        try {
            val prepared = withContext(Dispatchers.IO) {
                val probes = validSegments.map { segment ->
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

                val audioItems = mutableListOf<EditedMediaItem>()
                val voiceDurationsMs = MutableList(validSegments.size) { 0L }
                if (hasAudioTrack) {
                    val gapDir = File(context.cacheDir, "composer_gaps").apply { mkdirs() }
                    if (validIntroVideoFile != null && probedIntroDurationMs > 0L) {
                        if (introHasAudio) {
                            audioItems += EditedMediaItem.Builder(
                                MediaItem.fromUri(Uri.fromFile(validIntroVideoFile))
                            )
                                .setRemoveVideo(true)
                                .build()
                        } else {
                            val introGapFile = File(gapDir, "gap_intro_${System.nanoTime()}.wav")
                            generatedGapFiles += introGapFile
                            writeSilenceWav(introGapFile, probedIntroDurationMs)
                            audioItems += EditedMediaItem.Builder(
                                MediaItem.fromUri(Uri.fromFile(introGapFile))
                            )
                                .setRemoveVideo(true)
                                .build()
                        }
                    }
                    validSegments.forEachIndexed { index, segment ->
                        val videoDurMs = effectiveDurationsMs[index]
                        val audio = segment.audioFile
                        val hasReadableAudio = audio != null && audio.exists() && audio.isFile && audio.canRead() && audio.length() > 0L
                        val sfxCue = SfxCueType.fromId(segment.sfxCue)
                        val generatedSfxFile = if (sfxCue != SfxCueType.NONE) {
                            val rawSfxFile = File(gapDir, "sfx_${index}_${sfxCue.id}_${System.nanoTime()}.wav")
                            generatedGapFiles += rawSfxFile
                            BuiltInSfxSynthesizer.generateSfxWav(sfxCue, rawSfxFile)
                        } else {
                            null
                        }

                        val effectiveAudioFile: File? = when {
                            hasReadableAudio && audio != null -> {
                                val decodedTmpWav = File(gapDir, "decoded_${index}_${System.nanoTime()}.wav")
                                val workingAudio = prepareSegmentAudioForWavPipeline(
                                    audio = audio,
                                    tmpWav = decodedTmpWav
                                )
                                if (workingAudio == decodedTmpWav) {
                                    generatedGapFiles += decodedTmpWav
                                }
                                val isWorkingWav = workingAudio.extension.equals("wav", ignoreCase = true)
                                val rawVoiceMs = segment.audioDurationMs.takeIf { it > 0L }
                                    ?: if (isWorkingWav) {
                                        GainAndFadeAudioProcessor.readWavDurationMs(workingAudio).takeIf { it > 0L }
                                    } else {
                                        null
                                    }
                                    ?: probeMediaInfo(workingAudio, fallbackMs = videoDurMs).durationMs
                                voiceDurationsMs[index] = rawVoiceMs
                                val normalizedAudio = if (isWorkingWav) {
                                    val normFile = File(gapDir, "norm_${index}_${System.nanoTime()}.wav")
                                    generatedGapFiles += normFile
                                    WavLoudnessNormalizer.normalizeWavRms(
                                        inputWav = workingAudio,
                                        outputWav = normFile
                                    )
                                } else {
                                    workingAudio
                                }
                                val offsetAdjustedAudio = if (segment.audioOffsetMs != 0L && normalizedAudio.extension.equals("wav", ignoreCase = true)) {
                                    val offsetFile = File(gapDir, "offset_${index}_${System.nanoTime()}.wav")
                                    generatedGapFiles += offsetFile
                                    applyAudioOffsetToWav(
                                        inputWav = normalizedAudio,
                                        outputWav = offsetFile,
                                        offsetMs = segment.audioOffsetMs
                                    )
                                } else {
                                    normalizedAudio
                                }
                                if (generatedSfxFile != null && offsetAdjustedAudio.extension.equals("wav", ignoreCase = true)) {
                                    val mixedFile = File(gapDir, "sfx_mix_${index}_${System.nanoTime()}.wav")
                                    generatedGapFiles += mixedFile
                                    BuiltInSfxSynthesizer.mixSfxIntoWav(
                                        baseWav = offsetAdjustedAudio,
                                        sfxWav = generatedSfxFile,
                                        outputFile = mixedFile,
                                        sfxGain = segment.sfxGain,
                                        sfxOffsetMs = segment.sfxOffsetMs
                                    )
                                    mixedFile
                                } else {
                                    offsetAdjustedAudio
                                }
                            }
                            generatedSfxFile != null -> {
                                if (segment.sfxOffsetMs != 0L || abs(segment.sfxGain - 1.0f) > 0.001f) {
                                    val silenceBase = File(gapDir, "sfx_base_${index}_${System.nanoTime()}.wav")
                                    val mixedFile = File(gapDir, "sfx_only_mix_${index}_${System.nanoTime()}.wav")
                                    generatedGapFiles += silenceBase
                                    generatedGapFiles += mixedFile
                                    writeSilenceWav(silenceBase, videoDurMs)
                                    BuiltInSfxSynthesizer.mixSfxIntoWav(
                                        baseWav = silenceBase,
                                        sfxWav = generatedSfxFile,
                                        outputFile = mixedFile,
                                        sfxGain = segment.sfxGain,
                                        sfxOffsetMs = segment.sfxOffsetMs
                                    )
                                    mixedFile
                                } else {
                                    generatedSfxFile
                                }
                            }
                            else -> null
                        }

                        if (effectiveAudioFile != null) {
                            val fallbackAudioMs = if (effectiveAudioFile == generatedSfxFile) {
                                ((effectiveAudioFile.length() - 44L).coerceAtLeast(32L) * 1000L) / 32_000L
                            } else {
                                videoDurMs
                            }
                            val audioDurMs = probeMediaInfo(effectiveAudioFile, fallbackMs = fallbackAudioMs).durationMs
                            val audioMediaItem = if (audioDurMs > videoDurMs) {
                                MediaItem.Builder()
                                    .setUri(Uri.fromFile(effectiveAudioFile))
                                    .setClippingConfiguration(
                                        MediaItem.ClippingConfiguration.Builder()
                                            .setEndPositionMs(videoDurMs)
                                            .build()
                                    )
                                    .build()
                            } else {
                                MediaItem.fromUri(Uri.fromFile(effectiveAudioFile))
                            }
                            audioItems += EditedMediaItem.Builder(audioMediaItem)
                                .setRemoveVideo(true)
                                .build()

                            if (videoDurMs > audioDurMs + 80L) {
                                val gapMs = videoDurMs - audioDurMs
                                val gapFile = File(gapDir, "gap_${index}_tail_${System.nanoTime()}.wav")
                                generatedGapFiles += gapFile
                                writeSilenceWav(gapFile, gapMs)
                                audioItems += EditedMediaItem.Builder(
                                    MediaItem.fromUri(Uri.fromFile(gapFile))
                                )
                                    .setRemoveVideo(true)
                                    .build()
                            }
                        } else {
                            val gapFile = File(gapDir, "gap_${index}_full_${System.nanoTime()}.wav")
                            generatedGapFiles += gapFile
                            writeSilenceWav(gapFile, videoDurMs)
                            audioItems += EditedMediaItem.Builder(
                                MediaItem.fromUri(Uri.fromFile(gapFile))
                            )
                                .setRemoveVideo(true)
                                .build()
                        }
                    }
                    if (validOutroVideoFile != null && probedOutroDurationMs > 0L) {
                        if (outroHasAudio) {
                            audioItems += EditedMediaItem.Builder(
                                MediaItem.fromUri(Uri.fromFile(validOutroVideoFile))
                            )
                                .setRemoveVideo(true)
                                .build()
                        } else {
                            val outroGapFile = File(gapDir, "gap_outro_${System.nanoTime()}.wav")
                            generatedGapFiles += outroGapFile
                            writeSilenceWav(outroGapFile, probedOutroDurationMs)
                            audioItems += EditedMediaItem.Builder(
                                MediaItem.fromUri(Uri.fromFile(outroGapFile))
                            )
                                .setRemoveVideo(true)
                                .build()
                        }
                    }
                }

                val probedBgmDurationMs = if (hasBgmCandidate && bgmFile != null) {
                    probeMediaInfo(bgmFile, fallbackMs = 0L).durationMs
                } else {
                    0L
                }

                PreparedMediaData(
                    probes = probes,
                    trimRanges = trimRanges,
                    effectiveDurationsMs = effectiveDurationsMs,
                    audioItems = audioItems,
                    bgmDurationMs = probedBgmDurationMs,
                    introDurationMs = probedIntroDurationMs,
                    outroDurationMs = probedOutroDurationMs,
                    introHasAudio = introHasAudio,
                    outroHasAudio = outroHasAudio,
                    voiceDurationsMs = voiceDurationsMs
                )
            }

            val probeResults = prepared.probes
            val trimRanges = prepared.trimRanges
            val effectiveDurationsMs = prepared.effectiveDurationsMs
            val audioEditedItems = prepared.audioItems
            val bgmDurationMs = prepared.bgmDurationMs

            totalVideoDurationMs = (prepared.introDurationMs + effectiveDurationsMs.sum() + prepared.outroDurationMs).coerceAtLeast(1000L)

            val targetAspectRatio = VideoAspectRatio.fromRatio(aspectRatio)
            val safeExportSpec = resolveCodecSafeExportSpec(
                aspectRatio = aspectRatio,
                qualityPreset = qualityPreset
            )
            val targetWidth = safeExportSpec.recommendedWidth
            val targetHeight = safeExportSpec.recommendedHeight
            val shouldClampResolution = normalizeResolution || safeExportSpec.downgraded
            val shouldClampFps = safeExportSpec.recommendedFps < safeExportSpec.requestedFps
            val isLandscape = targetAspectRatio.isLandscape
            val subtitleCanvasWidth = if (isLandscape) LANDSCAPE_SUBTITLE_CANVAS_WIDTH else SUBTITLE_CANVAS_WIDTH
            val referenceWidth = if (shouldClampResolution) {
                targetWidth
            } else {
                probeResults.firstOrNull { it.displayWidth > 0 }?.displayWidth ?: subtitleCanvasWidth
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
            val badgeOverlaySettings = OverlaySettings.Builder()
                .setOverlayFrameAnchor(-1f, 1f)
                .setBackgroundFrameAnchor(-0.92f, 0.92f)
                .setScale(overlayScale, overlayScale)
                .build()
            val hookBannerOverlaySettings = OverlaySettings.Builder()
                .setOverlayFrameAnchor(0f, -1f)
                .setBackgroundFrameAnchor(0f, -0.52f)
                .setScale(overlayScale, overlayScale)
                .build()
            val transitionOverlaySettings = OverlaySettings.Builder()
                .setScale(40f, 40f)
                .build()
            val (wmOverlayAnchor, wmBgAnchor) = resolveWatermarkAnchors(resolvedWatermarkCorner)
            val watermarkOverlaySettings = OverlaySettings.Builder()
                .setOverlayFrameAnchor(wmOverlayAnchor.first, wmOverlayAnchor.second)
                .setBackgroundFrameAnchor(wmBgAnchor.first, wmBgAnchor.second)
                .setScale(overlayScale, overlayScale)
                .setAlphaScale(resolvedWatermarkOpacity)
                .build()
            val watermarkBitmap = if (hasWatermark) {
                renderWatermarkBitmap(resolvedWatermarkText).also { subtitleBitmaps += it }
            } else {
                null
            }

            val videoEditedItems = validSegments.mapIndexed { index, segment ->
                val rawVideoDurMs = probeResults[index].durationMs
                val (trimStartMs, trimEndMs) = trimRanges[index]
                val hasEffectiveTrim = trimStartMs > 0L || trimEndMs < rawVideoDurMs
                val videoMediaItem = if (hasEffectiveTrim) {
                    MediaItem.Builder()
                        .setUri(Uri.fromFile(segment.videoFile))
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(trimStartMs)
                                .setEndPositionMs(trimEndMs)
                                .build()
                        )
                        .build()
                } else {
                    MediaItem.fromUri(Uri.fromFile(segment.videoFile))
                }
                val itemBuilder = EditedMediaItem.Builder(videoMediaItem)
                if (hasAudioTrack) {
                    itemBuilder.setRemoveAudio(true)
                }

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
                if (burnSubtitles && (segment.dialogue.isNotBlank() || segment.narration.isNotBlank())) {
                    val segDurationMs = effectiveDurationsMs[index].coerceAtLeast(1L)
                    val cues = buildSegmentSubtitleCues(
                        narration = segment.narration,
                        dialogue = segment.dialogue,
                        durationMs = segDurationMs
                    )
                    if (cues.size == 1) {
                        val cue = cues.first()
                        val subtitleBitmap = renderSubtitleBitmap(
                            dialogue = cue.text,
                            subtitleStyle = subtitleStyle,
                            speakerName = if (cue.isNarration) "" else segment.speakerName,
                            speakerColorHex = if (cue.isNarration) 0L else segment.speakerColorHex,
                            isLandscape = isLandscape,
                            isNarration = cue.isNarration,
                            burnInConfig = effectiveBurnInConfig
                        )
                        subtitleBitmaps += subtitleBitmap
                        overlays += BitmapOverlay.createStaticBitmapOverlay(
                            subtitleBitmap,
                            subtitleOverlaySettings
                        )
                    } else if (cues.size > 1) {
                        val cueWindows = cues.map { cue ->
                            val bmp = renderSubtitleBitmap(
                                dialogue = cue.text,
                                subtitleStyle = subtitleStyle,
                                speakerName = if (cue.isNarration) "" else segment.speakerName,
                                speakerColorHex = if (cue.isNarration) 0L else segment.speakerColorHex,
                                isLandscape = isLandscape,
                                isNarration = cue.isNarration,
                                burnInConfig = effectiveBurnInConfig
                            )
                            subtitleBitmaps += bmp
                            Triple(bmp, cue.startMs * 1000L, cue.endMs * 1000L)
                        }
                        overlays += object : BitmapOverlay() {
                            override fun getBitmap(presentationTimeUs: Long): Bitmap {
                                val matched = cueWindows.firstOrNull { (_, startUs, endUs) ->
                                    presentationTimeUs in startUs until endUs
                                }
                                return matched?.first ?: cueWindows.last().first
                            }

                            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                                return subtitleOverlaySettings
                            }
                        }
                    }
                }
                if (index == 0 && hasEpisodeBadge) {
                    val badgeBitmap = renderEpisodeBadgeBitmap(episodeBadgeText.trim())
                    subtitleBitmaps += badgeBitmap
                    overlays += BitmapOverlay.createStaticBitmapOverlay(
                        badgeBitmap,
                        badgeOverlaySettings
                    )
                }
                if (index == 0 && hasColdOpenTitle) {
                    val coldOpenBitmap = renderColdOpenTitleBitmap(
                        titleText = resolvedColdOpenTitle,
                        isLandscape = isLandscape,
                        customSubtitle = resolvedColdOpenSubtitle
                    )
                    subtitleBitmaps += coldOpenBitmap
                    if (chapterTitleCardConfig != null) {
                        val transparentCardBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(Color.TRANSPARENT)
                        }
                        subtitleBitmaps += transparentCardBitmap
                        overlays += object : BitmapOverlay() {
                            override fun getBitmap(presentationTimeUs: Long): Bitmap {
                                val alpha = computeChapterCardAlpha(
                                    presentationTimeUs = presentationTimeUs,
                                    displayDurationMs = resolvedChapterCardDurationMs
                                )
                                return if (alpha > 0f) coldOpenBitmap else transparentCardBitmap
                            }

                            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                                val alpha = computeChapterCardAlpha(
                                    presentationTimeUs = presentationTimeUs,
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
                if (hasHookBanner && index == validSegments.lastIndex) {
                    val hookBitmap = renderHookBannerBitmap(hookBannerText.trim())
                    subtitleBitmaps += hookBitmap
                    overlays += BitmapOverlay.createStaticBitmapOverlay(
                        hookBitmap,
                        hookBannerOverlaySettings
                    )
                }
                if (hasCliffhangerEndCard && index == validSegments.lastIndex) {
                    val lastSegDurUs = effectiveDurationsMs[index].coerceAtLeast(1000L) * 1000L
                    val endCardStartUs = (lastSegDurUs - CLIFFHANGER_END_CARD_DURATION_US).coerceAtLeast(0L)
                    val (endCardWidth, endCardHeight) = resolveEndCardCanvasSize(targetAspectRatio)
                    val endCardBitmap = renderCliffhangerEndCardBitmap(
                        hookText = hookBannerText.trim(),
                        width = endCardWidth,
                        height = endCardHeight
                    )
                    val transparentBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.TRANSPARENT)
                    }
                    subtitleBitmaps += endCardBitmap
                    subtitleBitmaps += transparentBitmap

                    val endCardScale = (referenceWidth.toFloat() / endCardWidth.toFloat())
                        .coerceIn(0.5f, 3.0f)
                    val endCardOverlaySettings = OverlaySettings.Builder()
                        .setOverlayFrameAnchor(0f, 0f)
                        .setBackgroundFrameAnchor(0f, 0f)
                        .setScale(endCardScale, endCardScale)
                        .build()

                    overlays += object : BitmapOverlay() {
                        override fun getBitmap(presentationTimeUs: Long): Bitmap {
                            return if (presentationTimeUs >= endCardStartUs) {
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
                val incomingTransition = if (index > 0) {
                    resolveEffectiveTransitionKind(segment.transitionType, defaultTransitionType)
                } else {
                    ResolvedTransitionKind.CUT
                }
                val outgoingTransition = if (index < validSegments.lastIndex) {
                    resolveEffectiveTransitionKind(validSegments[index + 1].transitionType, defaultTransitionType)
                } else {
                    ResolvedTransitionKind.CUT
                }
                val segDurationUs = effectiveDurationsMs[index].coerceAtLeast(1000L) * 1000L
                val transitionHalfDurUs = minOf(transitionDurationPreset.halfDurationUs, segDurationUs / 3L).coerceAtLeast(1L)

                val hasMotionTransition = incomingTransition == ResolvedTransitionKind.SLIDE_LEFT ||
                    outgoingTransition == ResolvedTransitionKind.SLIDE_LEFT ||
                    incomingTransition == ResolvedTransitionKind.WIPE_LEFT ||
                    outgoingTransition == ResolvedTransitionKind.WIPE_LEFT
                if (hasMotionTransition) {
                    videoEffects += createTransitionMatrixTransformation(
                        clipDurationUs = segDurationUs,
                        incomingKind = incomingTransition,
                        outgoingKind = outgoingTransition,
                        transitionHalfDurationUs = transitionHalfDurUs
                    )
                }

                val hasWipeCurtain = incomingTransition == ResolvedTransitionKind.WIPE_LEFT ||
                    outgoingTransition == ResolvedTransitionKind.WIPE_LEFT
                if (hasWipeCurtain) {
                    val wipeCurtainBitmap = renderWipeCurtainBitmap()
                    val wipeTransparentBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.TRANSPARENT)
                    }
                    subtitleBitmaps += wipeCurtainBitmap
                    subtitleBitmaps += wipeTransparentBitmap

                    overlays += object : BitmapOverlay() {
                        override fun getBitmap(presentationTimeUs: Long): Bitmap {
                            val anchorX = computeWipeCurtainAnchorX(
                                presentationTimeUs = presentationTimeUs,
                                clipDurationUs = segDurationUs,
                                incomingKind = incomingTransition,
                                outgoingKind = outgoingTransition,
                                transitionHalfDurationUs = transitionHalfDurUs
                            )
                            return if (anchorX != null) wipeCurtainBitmap else wipeTransparentBitmap
                        }

                        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                            val anchorX = computeWipeCurtainAnchorX(
                                presentationTimeUs = presentationTimeUs,
                                clipDurationUs = segDurationUs,
                                incomingKind = incomingTransition,
                                outgoingKind = outgoingTransition,
                                transitionHalfDurationUs = transitionHalfDurUs
                            )
                            return if (anchorX != null) {
                                OverlaySettings.Builder()
                                    .setOverlayFrameAnchor(0f, 0f)
                                    .setBackgroundFrameAnchor(anchorX, 0f)
                                    .setScale(40f, 40f)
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
                        renderTransitionFlashBitmap(ShotTransitionType.FLASH_WHITE, 255).also {
                            subtitleBitmaps += it
                        }
                    } else {
                        null
                    }
                    val blackSolidBitmap = if (
                        incomingTransition == ResolvedTransitionKind.FADE_BLACK ||
                        outgoingTransition == ResolvedTransitionKind.FADE_BLACK
                    ) {
                        renderTransitionFlashBitmap(ShotTransitionType.FADE_BLACK, 255).also {
                            subtitleBitmaps += it
                        }
                    } else {
                        null
                    }
                    val transparentBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.TRANSPARENT)
                    }
                    subtitleBitmaps += transparentBitmap

                    overlays += object : BitmapOverlay() {
                        override fun getBitmap(presentationTimeUs: Long): Bitmap {
                            val activeKind = resolveActiveFadeTransitionKind(
                                presentationTimeUs = presentationTimeUs,
                                clipDurationUs = segDurationUs,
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
                                clipDurationUs = segDurationUs,
                                incomingKind = incomingTransition,
                                outgoingKind = outgoingTransition,
                                transitionHalfDurationUs = transitionHalfDurUs
                            )
                            return OverlaySettings.Builder()
                                .setScale(40f, 40f)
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
                if (videoEffects.isNotEmpty()) {
                    itemBuilder.setEffects(Effects(emptyList(), videoEffects))
                }
                itemBuilder.build()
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

            if (hasBgmCandidate && bgmFile != null) {
                val bgmClips = buildBgmClipDurationsMs(
                    bgmDurationMs = bgmDurationMs,
                    totalVideoDurationMs = totalVideoDurationMs
                )
                if (bgmClips.isNotEmpty()) {
                    val duckIntervals = buildVoiceDuckingIntervalsMs(
                        segments = validSegments,
                        effectiveDurationsMs = effectiveDurationsMs,
                        voiceDurationsMs = prepared.voiceDurationsMs,
                        introDurationMs = prepared.introDurationMs
                    )
                    val resolvedBaseGain = bgmVolume.coerceIn(0.05f, 1.0f)
                    val resolvedDuckedGain = resolveVoiceDuckedBgmGain(bgmVolume)
                    val resolvedDuckedGainRatio = (resolvedDuckedGain / resolvedBaseGain).coerceIn(0.05f, 1.0f)

                    var clipOffsetMs = 0L
                    val bgmEditedItems = bgmClips.mapIndexed { index, clipMs ->
                        val bgmMediaItem = if (clipMs < bgmDurationMs) {
                            MediaItem.Builder()
                                .setUri(Uri.fromFile(bgmFile))
                                .setClippingConfiguration(
                                    MediaItem.ClippingConfiguration.Builder()
                                        .setEndPositionMs(clipMs)
                                        .build()
                                )
                                .build()
                        } else {
                            MediaItem.fromUri(Uri.fromFile(bgmFile))
                        }

                        val clipDuckIntervals = if (bgmClips.size == 1) {
                            duckIntervals
                        } else {
                            val clipEndMs = clipOffsetMs + clipMs
                            duckIntervals.mapNotNull { interval ->
                                if (interval.endMs <= clipOffsetMs || interval.startMs >= clipEndMs) {
                                    null
                                } else {
                                    val localStart = (interval.startMs - clipOffsetMs).coerceAtLeast(0L)
                                    val localEnd = (interval.endMs - clipOffsetMs).coerceAtMost(clipMs)
                                    if (localEnd > localStart) DuckingInterval(localStart, localEnd) else null
                                }
                            }
                        }

                        val bgmProcessor = GainAndFadeAudioProcessor(
                            baseGain = resolvedBaseGain,
                            duckedGain = resolvedDuckedGain,
                            fadeInMs = if (index == 0) 800L else 0L,
                            fadeOutMs = if (index == bgmClips.lastIndex) 1000L else 0L,
                            totalDurationMs = if (bgmClips.size == 1) totalVideoDurationMs else clipMs,
                            duckReleaseMs = BgmDucking.DEFAULT_RELEASE_MS,
                            duckIntervalsMs = clipDuckIntervals,
                            duckedGainRatio = resolvedDuckedGainRatio,
                            duckAttackMs = BgmDucking.DEFAULT_ATTACK_MS
                        )
                        clipOffsetMs += clipMs

                        EditedMediaItem.Builder(bgmMediaItem)
                            .setRemoveVideo(true)
                            .setEffects(Effects(listOf(bgmProcessor), emptyList()))
                            .build()
                    }
                    sequences += EditedMediaItemSequence.Builder(bgmEditedItems).build()
                }
            }

            val masterEffects = Effects(
                listOf(TruePeakLimiterAudioProcessor(ceilingDbtp = -1.0f)),
                emptyList()
            )
            composition = Composition.Builder(sequences)
                .setEffects(masterEffects)
                .build()
        } catch (t: Throwable) {
            cleanupResources(deleteWorkingOutput = true)
            throw t
        }

        val timeoutMs = (totalVideoDurationMs * 6L).coerceIn(MIN_EXPORT_TIMEOUT_MS, MAX_EXPORT_TIMEOUT_MS)
        val resultFile = withTimeoutOrNull(timeoutMs) {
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

                fun finalizeOnMain(deleteWorkingOutput: Boolean) {
                    handler.removeCallbacks(progressPoller)
                    runCatching { transformer.removeListener(listener) }
                    cleanupResources(deleteWorkingOutput = deleteWorkingOutput)
                }

                listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (!settled.compareAndSet(false, true)) return
                        finalizeOnMain(deleteWorkingOutput = false)
                        try {
                            check(workingOutputFile.exists() && workingOutputFile.length() > 0L) {
                                "视频合成输出文件缺失或为空: ${workingOutputFile.absolutePath}"
                            }
                            if (outputFile.exists()) {
                                outputFile.delete()
                            }
                            if (!workingOutputFile.renameTo(outputFile)) {
                                workingOutputFile.copyTo(outputFile, overwrite = true)
                                runCatching { workingOutputFile.delete() }
                            }
                            onProgress(100)
                            if (cont.isActive) cont.resume(outputFile)
                        } catch (e: CancellationException) {
                            runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                            if (cont.isActive) cont.cancel(e)
                            throw e
                        } catch (e: Exception) {
                            runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                            if (cont.isActive) cont.resumeWithException(e)
                        }
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        if (!settled.compareAndSet(false, true)) return
                        finalizeOnMain(deleteWorkingOutput = true)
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

                cont.invokeOnCancellation {
                    if (!settled.compareAndSet(false, true)) return@invokeOnCancellation
                    handler.removeCallbacks(progressPoller)
                    val cancelAction = Runnable {
                        runCatching { transformer.removeListener(listener) }
                        runCatching { transformer.cancel() }
                        cleanupResources(deleteWorkingOutput = true)
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        cancelAction.run()
                    } else {
                        handler.post(cancelAction)
                    }
                }

                try {
                    transformer.start(composition, workingOutputFile.absolutePath)
                    handler.postDelayed(progressPoller, 200L)
                } catch (t: Throwable) {
                    if (settled.compareAndSet(false, true)) {
                        finalizeOnMain(deleteWorkingOutput = true)
                    }
                    if (cont.isActive) cont.resumeWithException(t)
                }
            }
        }

        val completedFile = resultFile
            ?: throw IllegalStateException("视频合成超时（超过 ${timeoutMs / 1000L} 秒）")
        if (reuseCachedIfUnchanged && renderFingerprint != null) {
            withContext(Dispatchers.IO) {
                RenderFingerprintCache.recordRenderedOutput(renderFingerprint, completedFile)
            }
        }
        completedFile
    }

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
            val hasVideo = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                ?.equals("yes", ignoreCase = true)
            val hasAudio = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                ?.equals("yes", ignoreCase = true)
            MediaProbeInfo(
                durationMs = durationMs,
                displayWidth = displayWidth,
                hasVideo = hasVideo,
                hasAudio = hasAudio
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MediaProbeInfo(durationMs = fallbackMs, displayWidth = 0, hasVideo = null, hasAudio = null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    internal fun buildBgmClipDurationsMs(
        bgmDurationMs: Long,
        totalVideoDurationMs: Long
    ): List<Long> {
        if (bgmDurationMs <= 0L || totalVideoDurationMs <= 0L) return emptyList()
        if (bgmDurationMs >= totalVideoDurationMs) return listOf(totalVideoDurationMs)

        val clips = mutableListOf<Long>()
        var remaining = totalVideoDurationMs
        while (remaining > 0L && clips.size < MAX_BGM_LOOP_SEGMENTS) {
            val clip = minOf(bgmDurationMs, remaining)
            clips += clip
            remaining -= clip
        }
        return clips
    }

    internal fun computeDialogueDuckingIntervalsMs(
        durationsMs: List<Long>,
        hasVoiceover: List<Boolean>
    ): List<LongRange> {
        val count = minOf(durationsMs.size, hasVoiceover.size)
        if (count == 0) return emptyList()

        val intervals = mutableListOf<LongRange>()
        var cursorMs = 0L
        for (i in 0 until count) {
            val dur = durationsMs[i].coerceAtLeast(0L)
            val start = cursorMs
            val end = cursorMs + dur
            if (hasVoiceover[i] && dur > 0L) {
                val previous = intervals.lastOrNull()
                if (previous != null && previous.last == start) {
                    intervals[intervals.lastIndex] = previous.first..end
                } else {
                    intervals += start..end
                }
            }
            cursorMs = end
        }
        return intervals
    }

    internal fun buildVoiceDuckingIntervalsMs(
        segments: List<ShotRenderSegment>,
        effectiveDurationsMs: List<Long>,
        voiceDurationsMs: List<Long> = emptyList(),
        introDurationMs: Long = 0L
    ): List<DuckingInterval> {
        if (segments.isEmpty()) return emptyList()

        val rawIntervals = mutableListOf<DuckingInterval>()
        var cursorMs = introDurationMs.coerceAtLeast(0L)
        segments.forEachIndexed { index, segment ->
            val segDurMs = effectiveDurationsMs.getOrElse(index) { segment.durationMs }.coerceAtLeast(0L)
            val segStartMs = cursorMs
            val segEndMs = cursorMs + segDurMs
            val audio = segment.audioFile
            val hasVoice = audio != null && audio.exists() && audio.isFile && audio.canRead() && audio.length() > 0L
            if (hasVoice && segDurMs > 0L && audio != null) {
                val rawVoiceDurMs = voiceDurationsMs.getOrNull(index)?.takeIf { it > 0L }
                    ?: segment.audioDurationMs.takeIf { it > 0L }
                    ?: if (audio.extension.equals("wav", ignoreCase = true)) {
                        GainAndFadeAudioProcessor.readWavDurationMs(audio).takeIf { it > 0L }
                    } else {
                        null
                    }
                    ?: segDurMs

                val clampedOffsetMs = segment.audioOffsetMs.coerceIn(-MAX_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
                val duckStart: Long
                val duckEnd: Long
                if (clampedOffsetMs >= 0L) {
                    duckStart = (segStartMs + clampedOffsetMs).coerceAtMost(segEndMs)
                    duckEnd = (duckStart + rawVoiceDurMs).coerceAtMost(segEndMs)
                } else {
                    duckStart = segStartMs
                    val remainingVoiceMs = (rawVoiceDurMs + clampedOffsetMs).coerceAtLeast(0L)
                    duckEnd = (segStartMs + remainingVoiceMs).coerceAtMost(segEndMs)
                }
                if (duckEnd > duckStart) {
                    rawIntervals += DuckingInterval(startMs = duckStart, endMs = duckEnd)
                }
            }
            cursorMs = segEndMs
        }
        return BgmDucking.mergeDuckingIntervals(rawIntervals)
    }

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

    internal fun probeHasAudioTrack(file: File): Boolean {
        if (!file.exists() || !file.isFile || !file.canRead() || file.length() <= 0L) return false
        return probeMediaInfo(file, fallbackMs = 1000L).hasAudio == true
    }

    internal fun prepareSegmentAudioForWavPipeline(
        audio: File,
        tmpWav: File,
        decoder: (File, File) -> File = ::ensurePcm16MonoWav
    ): File {
        if (audio.extension.equals("wav", ignoreCase = true)) {
            return audio
        }
        return runCatching { decoder(audio, tmpWav) }
            .getOrNull()
            ?.takeIf { it.exists() && it.isFile && it.length() >= 44L }
            ?: audio
    }

    internal fun ensurePcm16MonoWav(inputAudio: File, outputWav: File): File {
        require(inputAudio.exists() && inputAudio.isFile && inputAudio.canRead() && inputAudio.length() > 0L) {
            "音频文件不可读: ${inputAudio.absolutePath}"
        }
        if (inputAudio.extension.equals("wav", ignoreCase = true)) {
            return inputAudio
        }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(inputAudio.absolutePath)
            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            require(audioTrackIndex >= 0 && trackFormat != null) { "未找到有效音频轨" }
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("音频轨缺少 MIME 类型")
            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            } else {
                16000
            }
            var channelCount = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }

            extractor.selectTrack(audioTrackIndex)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(trackFormat, null, null, 0)
            decoder.start()

            val pcmOut = ByteArrayOutputStream()
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val maxPcmBytes = 32 * 1024 * 1024 // 上限 32MB 防止异常音频导致 OOM

            while (!outputDone && pcmOut.size() < maxPcmBytes) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    sampleSize,
                                    extractor.sampleTime.coerceAtLeast(0L),
                                    0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = decoder.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            outBuf.get(chunk)
                            if (channelCount <= 1) {
                                pcmOut.write(chunk)
                            } else {
                                val frameBytes = channelCount * 2
                                val frameCount = chunk.size / frameBytes
                                val monoChunk = ByteArray(frameCount * 2)
                                val srcBb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
                                val dstBb = ByteBuffer.wrap(monoChunk).order(ByteOrder.LITTLE_ENDIAN)
                                for (f in 0 until frameCount) {
                                    var sum = 0
                                    for (c in 0 until channelCount) {
                                        sum += srcBb.short.toInt()
                                    }
                                    val avg = (sum / channelCount).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                                    dstBb.putShort(avg.toShort())
                                }
                                pcmOut.write(monoChunk)
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            val pcmBytes = pcmOut.toByteArray()
            check(pcmBytes.isNotEmpty()) { "解码音频未产出有效 PCM 数据" }
            writePcm16MonoWav(outputWav, sampleRate, pcmBytes)
            return outputWav
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun writePcm16MonoWav(file: File, sampleRate: Int, pcmData: ByteArray) {
        val channels = 1
        val bitsPerSample = 16
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val dataSize = pcmData.size
        val riffChunkSize = 36 + dataSize

        file.parentFile?.mkdirs()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcmData)
        }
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

    internal data class TimedSubtitleCue(
        val text: String,
        val startMs: Long,
        val endMs: Long,
        val isNarration: Boolean
    )

    internal fun buildSegmentSubtitleCues(
        narration: String,
        dialogue: String,
        durationMs: Long
    ): List<TimedSubtitleCue> {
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

        return when {
            cleanNarration.isEmpty() && cleanDialogue.isEmpty() -> emptyList()
            cleanNarration.isEmpty() -> {
                splitDialogueIntoSubtitleBeats(dialogue, safeDurationMs).map { (text, startMs, endMs) ->
                    TimedSubtitleCue(text = text, startMs = startMs, endMs = endMs, isNarration = false)
                }
            }
            cleanDialogue.isEmpty() -> {
                splitDialogueIntoSubtitleBeats(cleanNarration, safeDurationMs).map { (text, startMs, endMs) ->
                    TimedSubtitleCue(text = text, startMs = startMs, endMs = endMs, isNarration = true)
                }
            }
            safeDurationMs < 2L -> {
                listOf(
                    TimedSubtitleCue(
                        text = "$cleanNarration\n$cleanDialogue",
                        startMs = 0L,
                        endMs = safeDurationMs,
                        isNarration = false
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
                        TimedSubtitleCue(
                            text = text,
                            startMs = startMs,
                            endMs = endMs.coerceAtMost(narrationMs),
                            isNarration = true
                        )
                    }
                val dialogueCues = splitDialogueIntoSubtitleBeats(dialogue, dialogueMs)
                    .map { (text, startMs, endMs) ->
                        TimedSubtitleCue(
                            text = text,
                            startMs = narrationMs + startMs,
                            endMs = (narrationMs + endMs).coerceAtMost(safeDurationMs),
                            isNarration = false
                        )
                    }
                narrationCues + dialogueCues
            }
        }
    }

    internal fun writeSilenceWav(file: File, durationMs: Long) {
        val sampleRate = 16000
        val channels = 1
        val bitsPerSample = 16
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val safeDurationMs = durationMs.coerceIn(1L, MAX_SILENCE_DURATION_MS)
        val numSamples = ((sampleRate.toLong() * safeDurationMs) / 1000L).coerceAtLeast(1L)
        val dataSizeLong = numSamples * blockAlign.toLong()
        val dataSize = dataSizeLong.coerceAtMost(Int.MAX_VALUE.toLong() - 36L).toInt()
        val riffChunkSize = 36 + dataSize

        file.parentFile?.mkdirs()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk1 size
            putShort(1) // AudioFormat = 1 (PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        FileOutputStream(file).use { out ->
            out.write(header)
            val zeros = ByteArray(4096)
            var remaining = dataSize
            while (remaining > 0) {
                val toWrite = minOf(remaining, zeros.size)
                out.write(zeros, 0, toWrite)
                remaining -= toWrite
            }
        }
    }

    internal fun computeEffectiveTrimRange(
        trimStartMs: Long,
        trimEndMs: Long,
        clipDurationMs: Long
    ): Pair<Long, Long> {
        if (clipDurationMs <= 0L) return 0L to 0L
        if (clipDurationMs <= MIN_TRIM_DURATION_MS) return 0L to clipDurationMs

        val safeStart = trimStartMs.coerceIn(0L, clipDurationMs)
        val rawEnd = if (trimEndMs <= 0L) {
            clipDurationMs
        } else {
            trimEndMs.coerceAtMost(clipDurationMs)
        }

        if (rawEnd - safeStart >= MIN_TRIM_DURATION_MS) {
            return safeStart to rawEnd
        }

        return if (safeStart + MIN_TRIM_DURATION_MS <= clipDurationMs) {
            safeStart to (safeStart + MIN_TRIM_DURATION_MS)
        } else {
            (clipDurationMs - MIN_TRIM_DURATION_MS) to clipDurationMs
        }
    }

    internal fun applyAudioOffsetToWav(
        inputWav: File,
        outputWav: File,
        offsetMs: Long
    ): File {
        val clampedOffsetMs = offsetMs.coerceIn(-MAX_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
        if (clampedOffsetMs == 0L) return inputWav
        if (!inputWav.exists() || !inputWav.isFile || inputWav.length() < 44L) return inputWav

        val bytes = inputWav.readBytes()
        if (bytes.size < 44) return inputWav
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) {
            return inputWav
        }

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var sampleRate = 0
        var channels = 0
        var bitsPerSample = 0
        var blockAlign = 0
        var dataChunkOffset = -1
        var dataChunkSize = 0

        var cursor = 12
        while (cursor + 8 <= bytes.size) {
            val chunkId = String(bytes, cursor, 4, Charsets.US_ASCII)
            val chunkSize = buf.getInt(cursor + 4)
            if (chunkSize < 0) break
            val chunkDataStart = cursor + 8
            when (chunkId) {
                "fmt " -> {
                    if (chunkDataStart + 16 <= bytes.size) {
                        channels = buf.getShort(chunkDataStart + 2).toInt() and 0xFFFF
                        sampleRate = buf.getInt(chunkDataStart + 4)
                        blockAlign = buf.getShort(chunkDataStart + 12).toInt() and 0xFFFF
                        bitsPerSample = buf.getShort(chunkDataStart + 14).toInt() and 0xFFFF
                    }
                }
                "data" -> {
                    dataChunkOffset = cursor
                    dataChunkSize = chunkSize
                    break
                }
            }
            val paddedSize = chunkSize + (chunkSize and 1)
            val nextCursor = chunkDataStart.toLong() + paddedSize.toLong()
            if (nextCursor > bytes.size.toLong()) break
            cursor = nextCursor.toInt()
        }

        if (dataChunkOffset < 0 || sampleRate <= 0) return inputWav
        val frameSize = if (blockAlign > 0) {
            blockAlign
        } else {
            (channels * (bitsPerSample / 8)).coerceAtLeast(1)
        }
        if (frameSize <= 0) return inputWav

        val pcmStart = dataChunkOffset + 8
        val availablePcmBytes = minOf(dataChunkSize, bytes.size - pcmStart).coerceAtLeast(0)
        val trailingStart = pcmStart + availablePcmBytes
        val trailingSize = (bytes.size - trailingStart).coerceAtLeast(0)

        val absOffsetMs = abs(clampedOffsetMs)
        val offsetFrames = (sampleRate.toLong() * absOffsetMs) / 1000L
        val maxAdditionalBytes = (Int.MAX_VALUE.toLong() - dataChunkOffset.toLong() - 8L - availablePcmBytes.toLong() - trailingSize.toLong())
            .coerceAtLeast(0L)
        val offsetBytes = (offsetFrames * frameSize.toLong())
            .coerceIn(0L, maxAdditionalBytes)
            .toInt()

        val prefixHeader = bytes.copyOfRange(0, dataChunkOffset)
        outputWav.parentFile?.mkdirs()

        if (clampedOffsetMs > 0L) {
            val newDataSize = availablePcmBytes + offsetBytes
            val newRiffSize = dataChunkOffset + newDataSize + trailingSize
            ByteBuffer.wrap(prefixHeader).order(ByteOrder.LITTLE_ENDIAN).putInt(4, newRiffSize)
            val dataHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(newDataSize)
            }.array()

            FileOutputStream(outputWav).use { out ->
                out.write(prefixHeader)
                out.write(dataHeader)
                val zeros = ByteArray(4096)
                var remaining = offsetBytes
                while (remaining > 0) {
                    val toWrite = minOf(remaining, zeros.size)
                    out.write(zeros, 0, toWrite)
                    remaining -= toWrite
                }
                if (availablePcmBytes > 0) {
                    out.write(bytes, pcmStart, availablePcmBytes)
                }
                if (trailingSize > 0) {
                    out.write(bytes, trailingStart, trailingSize)
                }
            }
        } else {
            val minRetainedBytes = minOf(availablePcmBytes, frameSize)
            val maxTrimBytes = (availablePcmBytes - minRetainedBytes).coerceAtLeast(0)
            val actualTrimBytes = offsetBytes.coerceAtMost(maxTrimBytes)
            val newDataSize = availablePcmBytes - actualTrimBytes
            val newRiffSize = dataChunkOffset + newDataSize + trailingSize
            ByteBuffer.wrap(prefixHeader).order(ByteOrder.LITTLE_ENDIAN).putInt(4, newRiffSize)
            val dataHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(newDataSize)
            }.array()

            FileOutputStream(outputWav).use { out ->
                out.write(prefixHeader)
                out.write(dataHeader)
                if (newDataSize > 0) {
                    out.write(bytes, pcmStart + actualTrimBytes, newDataSize)
                }
                if (trailingSize > 0) {
                    out.write(bytes, trailingStart, trailingSize)
                }
            }
        }

        return outputWav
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

    fun renderSubtitleBitmap(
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
            isLandscape && isNarration -> floatArrayOf(34f, 30f, 26f)
            isLandscape && hasSpeaker -> floatArrayOf(34f, 30f, 26f)
            isLandscape -> floatArrayOf(38f, 34f, 30f)
            hasSpeaker -> floatArrayOf(48f, 42f, 36f)
            else -> floatArrayOf(54f, 46f, 40f)
        }
        val candidateSizes = FloatArray(baseCandidateSizes.size) { i ->
            (baseCandidateSizes[i] * safeBurnIn.fontScale).coerceAtLeast(16f)
        }
        var chosenTextSize = candidateSizes.first()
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
            chosenTextSize = size
            fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = fillColor
                textSize = chosenTextSize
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
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            strokeLayout = StaticLayout.Builder
                .obtain(text, 0, text.length, strokePaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(lineSpacingPx, 1.0f)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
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

    fun renderCliffhangerEndCardBitmap(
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

    internal fun renderWatermarkBitmap(watermarkText: String): Bitmap {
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
        val pillRight = canvasWidth - 4f
        val pillLeft = (pillRight - pillWidth).coerceAtLeast(4f)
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
                val pillarboxBitmap = if (mode == ReframeMode.BLUR_PILLARBOX) {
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
                if (sampleFrame != null && !sampleFrame.isRecycled) {
                    runCatching { sampleFrame.recycle() }
                }

                val workingOutputFile = File(
                    targetDir,
                    ".tmp_reframe_${System.nanoTime()}_${outputFile.name}"
                )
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
                    val reframed = withContext(Dispatchers.Main) {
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
                                        try {
                                            check(workingOutputFile.exists() && workingOutputFile.length() > 0L) {
                                                "跨画幅重构图输出文件缺失或为空: ${workingOutputFile.absolutePath}"
                                            }
                                            if (outputFile.exists()) {
                                                outputFile.delete()
                                            }
                                            if (!workingOutputFile.renameTo(outputFile)) {
                                                workingOutputFile.copyTo(outputFile, overwrite = true)
                                                cleanupWorking()
                                            }
                                            onProgress(100)
                                            if (cont.isActive) cont.resume(outputFile)
                                        } catch (e: CancellationException) {
                                            cleanupWorking()
                                            if (cont.isActive) cont.cancel(e)
                                            throw e
                                        } catch (e: Exception) {
                                            cleanupWorking()
                                            if (cont.isActive) cont.resumeWithException(e)
                                        }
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

                                cont.invokeOnCancellation {
                                    if (!settled.compareAndSet(false, true)) return@invokeOnCancellation
                                    handler.removeCallbacks(progressPoller)
                                    val cancelAction = Runnable {
                                        runCatching { transformer.removeListener(listener) }
                                        runCatching { transformer.cancel() }
                                        cleanupWorking()
                                    }
                                    if (Looper.myLooper() == Looper.getMainLooper()) {
                                        cancelAction.run()
                                    } else {
                                        handler.post(cancelAction)
                                    }
                                }

                                try {
                                    transformer.start(composition, workingOutputFile.absolutePath)
                                    handler.postDelayed(progressPoller, 250L)
                                } catch (t: Throwable) {
                                    if (settled.compareAndSet(false, true)) {
                                        handler.removeCallbacks(progressPoller)
                                        runCatching { transformer.removeListener(listener) }
                                        cleanupWorking()
                                    }
                                    if (cont.isActive) cont.resumeWithException(t)
                                }
                            }
                        }
                    } ?: throw IllegalStateException("跨画幅重构图超时（超过 ${timeoutMs / 1000L} 秒）")

                    Result.success(reframed)
                } finally {
                    if (pillarboxBitmap != null && !pillarboxBitmap.isRecycled) {
                        runCatching { pillarboxBitmap.recycle() }
                    }
                    runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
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
    ): RectF {
        val safeSrcW = sourceWidth.coerceAtLeast(1).toFloat()
        val safeSrcH = sourceHeight.coerceAtLeast(1).toFloat()
        val safeDstW = targetWidth.coerceAtLeast(1).toFloat()
        val safeDstH = targetHeight.coerceAtLeast(1).toFloat()
        val scale = minOf(safeDstW / safeSrcW, safeDstH / safeSrcH)
        val fittedW = safeSrcW * scale
        val fittedH = safeSrcH * scale
        val left = (safeDstW - fittedW) / 2f
        val top = (safeDstH - fittedH) / 2f
        return RectF(left, top, left + fittedW, top + fittedH)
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

    internal fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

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

    companion object {
        private const val WATERMARK_CANVAS_WIDTH = 420
        private const val WATERMARK_CANVAS_HEIGHT = 64
        private const val SUBTITLE_CANVAS_WIDTH = 1080
        private const val LANDSCAPE_SUBTITLE_CANVAS_WIDTH = 1280
        private const val LANDSCAPE_SUBTITLE_CANVAS_HEIGHT = 180
        private const val END_CARD_CANVAS_WIDTH = 720
        private const val END_CARD_CANVAS_HEIGHT = 1280
        private const val LANDSCAPE_END_CARD_CANVAS_WIDTH = 1280
        private const val LANDSCAPE_END_CARD_CANVAS_HEIGHT = 720
        private const val DEFAULT_EXPORT_FPS = 30
        internal const val PORTRAIT_COLD_OPEN_SUBTITLE = "高能短剧 · 竖屏直拍"
        internal const val LANDSCAPE_COLD_OPEN_SUBTITLE = "长篇影视 · 宽屏影院"
        private const val CLIFFHANGER_END_CARD_DURATION_US = 1_800_000L
        private const val TRANSITION_BITMAP_SIZE = 64
        private const val TRANSITION_DURATION_US = 220_000L
        internal const val TRANSITION_HALF_DURATION_US = 250_000L
        private const val TRANSITION_ALPHA_STEPS = 8
        private const val SUBTITLE_CANVAS_HEIGHT = 260
        private const val NORMALIZED_VIDEO_WIDTH = 1080
        private const val NORMALIZED_VIDEO_HEIGHT = 1920
        private const val LANDSCAPE_VIDEO_WIDTH = 1280
        private const val LANDSCAPE_VIDEO_HEIGHT = 720
        private const val CINEMA_VIDEO_WIDTH = 1280
        private const val CINEMA_VIDEO_HEIGHT = 540
        private const val BADGE_CANVAS_WIDTH = 420
        private const val BADGE_CANVAS_HEIGHT = 92
        private const val HOOK_BANNER_WIDTH = 920
        private const val HOOK_BANNER_HEIGHT = 112
        private const val COLD_OPEN_TITLE_WIDTH = 760
        private const val COLD_OPEN_TITLE_HEIGHT = 130
        private const val SUBTITLE_SAFE_AREA_ANCHOR_Y = -0.58f
        private const val SUBTITLE_DEFAULT_ANCHOR_Y = -0.78f
        private const val LANDSCAPE_SUBTITLE_ANCHOR_Y = -0.84f
        private const val MAX_SILENCE_DURATION_MS = 600_000L
        private const val MAX_BGM_LOOP_SEGMENTS = 120
        private const val MIN_TRIM_DURATION_MS = 200L
        private const val MAX_AUDIO_OFFSET_MS = 1000L
        private const val MIN_EXPORT_TIMEOUT_MS = 180_000L
        private const val MAX_EXPORT_TIMEOUT_MS = 900_000L
        private const val MAX_SUBTITLE_BEAT_CHARS = 16
        private const val MIN_SUBTITLE_BEAT_CHARS = 6
        private const val MIN_SUBTITLE_BEAT_MS = 450L
        private const val DEFAULT_SPEAKER_BADGE_COLOR = 0xFFFFB800.toInt()
        private const val NARRATION_FILL_COLOR = 0xFFF5F0E1.toInt()
        private const val NARRATION_BG_COLOR = 0x8C10141A.toInt()
        private val STRONG_PAUSE_REGEX = Regex("[。！？!?；;]")
        private val SUBTITLE_SPLIT_PUNCTUATION = setOf('。', '！', '？', '!', '?', '；', ';', '，', ',')
    }
}
