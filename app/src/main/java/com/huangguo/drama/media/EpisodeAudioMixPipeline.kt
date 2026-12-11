package com.huangguo.drama.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import kotlinx.coroutines.CancellationException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * 剧集合成音频混音管线：PCM/WAV 解码与单声道重采样、人声闪避包络计算、
 * 分段循环 BGM 淡入淡出混音、SFX 音效叠混与音画偏移微调。
 *
 * 从 [EpisodeMediaComposer] 拆分，供其委托调用，保持对外 API 100% 兼容。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object EpisodeAudioMixPipeline {

    private const val MAX_SILENCE_DURATION_MS = 600_000L
    internal const val MAX_BGM_LOOP_SEGMENTS = 2000
    private const val MAX_AUDIO_OFFSET_MS = 1000L
    internal const val MIN_AUDIO_GAP_PADDING_MS = 10L
    internal const val VOICEOVER_TAIL_PADDING_MS = 250L
    private const val MAX_DECODE_EMPTY_POLLS = 200
    private const val MAX_DECODE_WALL_CLOCK_MS = 30_000L
    private const val MAX_DECODED_PCM_BYTES = 32L * 1024L * 1024L
    private const val STREAM_BUFFER_BYTES = 8 * 1024
    private const val MAX_WAV_PREFIX_HEADER_BYTES = 1024 * 1024

    internal data class SegmentAudioTrackResult(
        val audioItems: List<EditedMediaItem>,
        val voiceDurationsMs: List<Long>,
        val effectiveShotDurationsMs: List<Long> = emptyList()
    )

    /**
     * 计算单镜有效时长：当人声/配音时长超过视频原时长时，不截断配音，
     * 而是扩展分镜目标时长至 `maxOf(videoDurationMs, audioDurationMs + tailPaddingMs)`，
     * 由视频轨补齐时长以保证小说原句完整播完。
     */
    internal fun computeEffectiveShotDurationMs(
        videoDurationMs: Long,
        audioDurationMs: Long,
        tailPaddingMs: Long = VOICEOVER_TAIL_PADDING_MS
    ): Long {
        val safeVideoMs = videoDurationMs.coerceAtLeast(1L)
        val safeAudioMs = audioDurationMs.coerceAtLeast(0L)
        return if (safeAudioMs > safeVideoMs) {
            maxOf(safeVideoMs, safeAudioMs + tailPaddingMs.coerceAtLeast(0L))
        } else {
            safeVideoMs
        }
    }

    /**
     * 计算单段音频尾部的静音补齐时长与残留漂移量。
     *
     * 将原先 80ms 阈值收紧为 [MIN_AUDIO_GAP_PADDING_MS] (10ms)，并跨镜累计不足 10ms 的余数，
     * 避免 40-60 镜长剧集出现 2-4.8 秒的累计音画漂移。
     *
     * @return Pair(本次应补齐的静音毫秒数, 留给下一段继续累计的残留漂移毫秒数)
     */
    internal fun resolveTailSilenceGapMs(
        videoDurationMs: Long,
        audioDurationMs: Long,
        accumulatedDriftMs: Long = 0L
    ): Pair<Long, Long> {
        val rawGapMs = (videoDurationMs - audioDurationMs).coerceAtLeast(0L)
        val totalGapMs = rawGapMs + accumulatedDriftMs.coerceAtLeast(0L)
        return if (totalGapMs >= MIN_AUDIO_GAP_PADDING_MS) {
            totalGapMs to 0L
        } else {
            0L to totalGapMs
        }
    }

    internal fun resolveMaxBgmLoopSegments(
        bgmDurationMs: Long,
        totalVideoDurationMs: Long
    ): Int {
        if (bgmDurationMs <= 0L || totalVideoDurationMs <= 0L) return 0
        val fullLoops = totalVideoDurationMs / bgmDurationMs
        val hasRemainder = (totalVideoDurationMs % bgmDurationMs) > 0L
        return (fullLoops + if (hasRemainder) 1L else 0L)
            .coerceIn(1L, MAX_BGM_LOOP_SEGMENTS.toLong())
            .toInt()
    }

    internal fun buildBgmClipDurationsMs(
        bgmDurationMs: Long,
        totalVideoDurationMs: Long
    ): List<Long> {
        if (bgmDurationMs <= 0L || totalVideoDurationMs <= 0L) return emptyList()
        if (bgmDurationMs >= totalVideoDurationMs) return listOf(totalVideoDurationMs)

        val maxSegments = resolveMaxBgmLoopSegments(bgmDurationMs, totalVideoDurationMs)
        val clips = ArrayList<Long>(maxSegments)
        var remaining = totalVideoDurationMs
        while (remaining > 0L && clips.size < maxSegments) {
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
            val readableAudio = segment.audioFile?.takeIf {
                it.exists() && it.isFile && it.canRead() && it.length() > 0L
            }
            if (readableAudio != null && segDurMs > 0L) {
                val rawVoiceDurMs = voiceDurationsMs.getOrNull(index)?.takeIf { it > 0L }
                    ?: segment.audioDurationMs.takeIf { it > 0L }
                    ?: if (readableAudio.extension.equals("wav", ignoreCase = true)) {
                        GainAndFadeAudioProcessor.readWavDurationMs(readableAudio).takeIf { it > 0L }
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

    @OptIn(UnstableApi::class)
    internal fun buildSegmentAudioTrack(
        gapDir: File,
        validSegments: List<ShotRenderSegment>,
        effectiveDurationsMs: List<Long>,
        validIntroVideoFile: File?,
        probedIntroDurationMs: Long,
        introHasAudio: Boolean,
        validOutroVideoFile: File?,
        probedOutroDurationMs: Long,
        outroHasAudio: Boolean,
        generatedGapFiles: MutableList<File>,
        probeDurationMs: (File, Long) -> Long,
        checkCancelled: () -> Unit = {}
    ): SegmentAudioTrackResult {
        val audioItems = mutableListOf<EditedMediaItem>()
        val voiceDurationsMs = MutableList(validSegments.size) { 0L }
        val effectiveShotDurationsMs = effectiveDurationsMs.toMutableList()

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

        var accumulatedAudioDriftMs = 0L
        validSegments.forEachIndexed { index, segment ->
            checkCancelled()
            val videoDurMs = effectiveDurationsMs[index]
            val readableAudio = segment.audioFile?.takeIf {
                it.exists() && it.isFile && it.canRead() && it.length() > 0L
            }
            val sfxCue = SfxCueType.fromId(segment.sfxCue)
            val generatedSfxFile = if (sfxCue != SfxCueType.NONE) {
                val rawSfxFile = File(gapDir, "sfx_${index}_${sfxCue.id}_${System.nanoTime()}.wav")
                generatedGapFiles += rawSfxFile
                val producedSfx = BuiltInSfxSynthesizer.generateSfxWav(sfxCue, rawSfxFile)
                cleanupSupersededTempWav(
                    candidate = rawSfxFile,
                    retainedFile = producedSfx,
                    originalAudio = readableAudio,
                    generatedGapFiles = generatedGapFiles
                )
                producedSfx
            } else {
                null
            }

            val effectiveAudioFile: File? = when {
                readableAudio != null -> {
                    val decodedTmpWav = File(gapDir, "decoded_${index}_${System.nanoTime()}.wav")
                    val workingAudio = prepareSegmentAudioForWavPipeline(
                        audio = readableAudio,
                        tmpWav = decodedTmpWav,
                        decoder = { src, dst -> ensurePcm16MonoWav(src, dst, checkCancelled) }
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
                        ?: probeDurationMs(workingAudio, videoDurMs)
                    voiceDurationsMs[index] = rawVoiceMs
                    val normalizedAudio = if (isWorkingWav) {
                        val normFile = File(gapDir, "norm_${index}_${System.nanoTime()}.wav")
                        generatedGapFiles += normFile
                        val producedNorm = WavLoudnessNormalizer.normalizeWavRms(
                            inputWav = workingAudio,
                            outputWav = normFile
                        )
                        cleanupSupersededTempWav(
                            candidate = workingAudio,
                            retainedFile = producedNorm,
                            originalAudio = readableAudio,
                            generatedGapFiles = generatedGapFiles
                        )
                        cleanupSupersededTempWav(
                            candidate = normFile,
                            retainedFile = producedNorm,
                            originalAudio = readableAudio,
                            generatedGapFiles = generatedGapFiles
                        )
                        producedNorm
                    } else {
                        workingAudio
                    }
                    val offsetAdjustedAudio = if (segment.audioOffsetMs != 0L && normalizedAudio.extension.equals("wav", ignoreCase = true)) {
                        val offsetFile = File(gapDir, "offset_${index}_${System.nanoTime()}.wav")
                        generatedGapFiles += offsetFile
                        val producedOffset = applyAudioOffsetToWav(
                            inputWav = normalizedAudio,
                            outputWav = offsetFile,
                            offsetMs = segment.audioOffsetMs
                        )
                        cleanupSupersededTempWav(
                            candidate = normalizedAudio,
                            retainedFile = producedOffset,
                            originalAudio = readableAudio,
                            generatedGapFiles = generatedGapFiles
                        )
                        cleanupSupersededTempWav(
                            candidate = offsetFile,
                            retainedFile = producedOffset,
                            originalAudio = readableAudio,
                            generatedGapFiles = generatedGapFiles
                        )
                        producedOffset
                    } else {
                        normalizedAudio
                    }
                    if (generatedSfxFile != null && offsetAdjustedAudio.extension.equals("wav", ignoreCase = true)) {
                        val mixedFile = File(gapDir, "sfx_mix_${index}_${System.nanoTime()}.wav")
                        generatedGapFiles += mixedFile
                        val producedMix = BuiltInSfxSynthesizer.mixSfxIntoWav(
                            baseWav = offsetAdjustedAudio,
                            sfxWav = generatedSfxFile,
                            outputFile = mixedFile,
                            sfxGain = segment.sfxGain,
                            sfxOffsetMs = segment.sfxOffsetMs
                        )
                        cleanupSupersededTempWav(
                            candidate = offsetAdjustedAudio,
                            retainedFile = producedMix,
                            originalAudio = readableAudio,
                            generatedGapFiles = generatedGapFiles
                        )
                        cleanupSupersededTempWav(
                            candidate = generatedSfxFile,
                            retainedFile = producedMix,
                            originalAudio = readableAudio,
                            generatedGapFiles = generatedGapFiles
                        )
                        cleanupSupersededTempWav(
                            candidate = mixedFile,
                            retainedFile = producedMix,
                            originalAudio = readableAudio,
                            generatedGapFiles = generatedGapFiles
                        )
                        producedMix
                    } else {
                        cleanupSupersededTempWav(
                            candidate = generatedSfxFile,
                            retainedFile = offsetAdjustedAudio,
                            originalAudio = readableAudio,
                            generatedGapFiles = generatedGapFiles
                        )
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
                        val producedMix = BuiltInSfxSynthesizer.mixSfxIntoWav(
                            baseWav = silenceBase,
                            sfxWav = generatedSfxFile,
                            outputFile = mixedFile,
                            sfxGain = segment.sfxGain,
                            sfxOffsetMs = segment.sfxOffsetMs
                        )
                        cleanupSupersededTempWav(
                            candidate = silenceBase,
                            retainedFile = producedMix,
                            originalAudio = null,
                            generatedGapFiles = generatedGapFiles
                        )
                        cleanupSupersededTempWav(
                            candidate = generatedSfxFile,
                            retainedFile = producedMix,
                            originalAudio = null,
                            generatedGapFiles = generatedGapFiles
                        )
                        cleanupSupersededTempWav(
                            candidate = mixedFile,
                            retainedFile = producedMix,
                            originalAudio = null,
                            generatedGapFiles = generatedGapFiles
                        )
                        producedMix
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
                val audioDurMs = if (effectiveAudioFile.extension.equals("wav", ignoreCase = true)) {
                    GainAndFadeAudioProcessor.readWavDurationMs(effectiveAudioFile).takeIf { it > 0L }
                } else {
                    null
                } ?: probeDurationMs(effectiveAudioFile, fallbackAudioMs)
                val effectiveShotDurMs = computeEffectiveShotDurationMs(
                    videoDurationMs = videoDurMs,
                    audioDurationMs = audioDurMs
                )
                effectiveShotDurationsMs[index] = effectiveShotDurMs
                val audioMediaItem = MediaItem.fromUri(Uri.fromFile(effectiveAudioFile))
                audioItems += EditedMediaItem.Builder(audioMediaItem)
                    .setRemoveVideo(true)
                    .build()

                val (gapMs, nextDriftMs) = resolveTailSilenceGapMs(
                    videoDurationMs = effectiveShotDurMs,
                    audioDurationMs = audioDurMs,
                    accumulatedDriftMs = accumulatedAudioDriftMs
                )
                accumulatedAudioDriftMs = nextDriftMs
                if (gapMs > 0L) {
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
                writeSilenceWav(gapFile, videoDurMs + accumulatedAudioDriftMs)
                accumulatedAudioDriftMs = 0L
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

        return SegmentAudioTrackResult(
            audioItems = audioItems,
            voiceDurationsMs = voiceDurationsMs,
            effectiveShotDurationsMs = effectiveShotDurationsMs
        )
    }

    internal fun cleanupSupersededTempWav(
        candidate: File?,
        retainedFile: File?,
        originalAudio: File?,
        generatedGapFiles: MutableList<File>
    ) {
        if (candidate == null) return
        if (candidate == retainedFile || candidate == originalAudio) return
        if (generatedGapFiles.remove(candidate)) {
            runCatching {
                if (candidate.exists()) candidate.delete()
            }
        }
    }

    @OptIn(UnstableApi::class)
    internal fun buildBgmEditedMediaItems(
        bgmFile: File,
        bgmDurationMs: Long,
        totalVideoDurationMs: Long,
        bgmVolume: Float,
        segments: List<ShotRenderSegment>,
        effectiveDurationsMs: List<Long>,
        voiceDurationsMs: List<Long>,
        introDurationMs: Long
    ): List<EditedMediaItem> {
        val bgmClips = buildBgmClipDurationsMs(
            bgmDurationMs = bgmDurationMs,
            totalVideoDurationMs = totalVideoDurationMs
        )
        if (bgmClips.isEmpty()) return emptyList()

        val duckIntervals = buildVoiceDuckingIntervalsMs(
            segments = segments,
            effectiveDurationsMs = effectiveDurationsMs,
            voiceDurationsMs = voiceDurationsMs,
            introDurationMs = introDurationMs
        )
        val resolvedBaseGain = bgmVolume.coerceIn(0.05f, 1.0f)
        val resolvedDuckedGain = resolveVoiceDuckedBgmGain(bgmVolume)
        val resolvedDuckedGainRatio = (resolvedDuckedGain / resolvedBaseGain).coerceIn(0.05f, 1.0f)

        var clipOffsetMs = 0L
        return bgmClips.mapIndexed { index, clipMs ->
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
    }

    internal fun prepareSegmentAudioForWavPipeline(
        audio: File,
        tmpWav: File,
        decoder: (File, File) -> File = { src, dst -> ensurePcm16MonoWav(src, dst) }
    ): File {
        if (audio.extension.equals("wav", ignoreCase = true)) {
            return audio
        }
        return try {
            decoder(audio, tmpWav)
                .takeIf { it.exists() && it.isFile && it.length() >= 44L }
                ?: audio
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            audio
        }
    }

    internal fun ensurePcm16MonoWav(
        inputAudio: File,
        outputWav: File,
        checkCancelled: () -> Unit = {}
    ): File {
        checkCancelled()
        require(inputAudio.exists() && inputAudio.isFile && inputAudio.canRead() && inputAudio.length() > 0L) {
            "音频文件不可读: ${inputAudio.absolutePath}"
        }
        if (inputAudio.extension.equals("wav", ignoreCase = true)) {
            return inputAudio
        }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        outputWav.parentFile?.mkdirs()
        val tempWav = File(outputWav.parentFile, ".${outputWav.name}.${System.nanoTime()}.tmp")
        var succeeded = false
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

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var totalPcmBytes = 0L
            var consecutiveEmptyPolls = 0
            val decodeStartNanos = System.nanoTime()

            BufferedOutputStream(FileOutputStream(tempWav), STREAM_BUFFER_BYTES * 2).use { pcmOut ->
                // 预留 44 字节 WAV 文件头，流式解码完成后回写精确采样率与数据字节数
                pcmOut.write(ByteArray(44))

                while (!outputDone && totalPcmBytes < MAX_DECODED_PCM_BYTES) {
                    checkCancelled()
                    if (Thread.currentThread().isInterrupted) {
                        throw CancellationException("音频解码已取消")
                    }
                    val elapsedMs = (System.nanoTime() - decodeStartNanos) / 1_000_000L
                    if (elapsedMs > MAX_DECODE_WALL_CLOCK_MS) {
                        throw IllegalStateException("音频解码超时 (${elapsedMs}ms)")
                    }

                    var madeProgress = false
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            madeProgress = true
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
                            madeProgress = true
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                        }
                        outIdx >= 0 -> {
                            madeProgress = true
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                val chunk = ByteArray(bufferInfo.size)
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                outBuf.get(chunk)
                                val remainingBudget = (MAX_DECODED_PCM_BYTES - totalPcmBytes).coerceAtLeast(0L)
                                if (channelCount <= 1) {
                                    val writable = (minOf(chunk.size.toLong(), remainingBudget).toInt()) and 0x7FFFFFFE
                                    if (writable > 0) {
                                        pcmOut.write(chunk, 0, writable)
                                        totalPcmBytes += writable.toLong()
                                    }
                                } else {
                                    val frameBytes = channelCount * 2
                                    val frameCount = chunk.size / frameBytes
                                    val maxFrames = (remainingBudget / 2L).toInt().coerceAtLeast(0)
                                    val writeFrames = minOf(frameCount, maxFrames)
                                    if (writeFrames > 0) {
                                        val monoChunk = ByteArray(writeFrames * 2)
                                        val srcBb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
                                        val dstBb = ByteBuffer.wrap(monoChunk).order(ByteOrder.LITTLE_ENDIAN)
                                        for (f in 0 until writeFrames) {
                                            var sum = 0
                                            for (c in 0 until channelCount) {
                                                sum += srcBb.short.toInt()
                                            }
                                            val avg = (sum / channelCount).coerceIn(
                                                Short.MIN_VALUE.toInt(),
                                                Short.MAX_VALUE.toInt()
                                            )
                                            dstBb.putShort(avg.toShort())
                                        }
                                        pcmOut.write(monoChunk)
                                        totalPcmBytes += monoChunk.size.toLong()
                                    }
                                }
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }

                    if (madeProgress) {
                        consecutiveEmptyPolls = 0
                    } else {
                        consecutiveEmptyPolls++
                        if (consecutiveEmptyPolls >= MAX_DECODE_EMPTY_POLLS) {
                            throw IllegalStateException("音频解码停滞，超过最大空轮询次数 ($MAX_DECODE_EMPTY_POLLS)")
                        }
                    }
                }
                pcmOut.flush()
            }

            check(totalPcmBytes > 0L) { "解码音频未产出有效 PCM 数据" }
            val finalDataSize = totalPcmBytes.coerceAtMost(Int.MAX_VALUE.toLong() - 36L).toInt()
            RandomAccessFile(tempWav, "rw").use { raf ->
                raf.seek(0L)
                raf.write(buildPcm16MonoWavHeader(sampleRate = sampleRate, dataSize = finalDataSize))
            }
            replaceFileAtomically(tempWav, outputWav)
            succeeded = true
            return outputWav
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            if (!succeeded) {
                runCatching { tempWav.delete() }
            }
        }
    }

    internal fun writePcm16MonoWav(file: File, sampleRate: Int, pcmData: ByteArray) {
        file.parentFile?.mkdirs()
        val header = buildPcm16MonoWavHeader(sampleRate = sampleRate, dataSize = pcmData.size)
        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcmData)
        }
    }

    private fun buildPcm16MonoWavHeader(sampleRate: Int, dataSize: Int): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val riffChunkSize = 36 + dataSize

        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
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
    }

    internal fun writeSilenceWav(file: File, durationMs: Long) {
        val sampleRate = 16000
        val channels = 1
        val bitsPerSample = 16
        val blockAlign = channels * (bitsPerSample / 8)
        val safeDurationMs = durationMs.coerceIn(1L, MAX_SILENCE_DURATION_MS)
        val numSamples = ((sampleRate.toLong() * safeDurationMs) / 1000L).coerceAtLeast(1L)
        val dataSizeLong = numSamples * blockAlign.toLong()
        val dataSize = dataSizeLong.coerceAtMost(Int.MAX_VALUE.toLong() - 36L).toInt()

        file.parentFile?.mkdirs()
        val header = buildPcm16MonoWavHeader(sampleRate = sampleRate, dataSize = dataSize)

        FileOutputStream(file).use { out ->
            out.write(header)
            writeZeroBytes(out, dataSize.toLong())
        }
    }

    internal fun applyAudioOffsetToWav(
        inputWav: File,
        outputWav: File,
        offsetMs: Long
    ): File {
        val clampedOffsetMs = offsetMs.coerceIn(-MAX_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
        if (clampedOffsetMs == 0L) return inputWav
        val fileLength = inputWav.length()
        if (!inputWav.exists() || !inputWav.isFile || fileLength < 44L) return inputWav

        var pendingAtomicRename: File? = null
        RandomAccessFile(inputWav, "r").use { raf ->
            val riffHeader = ByteArray(12)
            raf.readFully(riffHeader)
            if (String(riffHeader, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(riffHeader, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) {
                return inputWav
            }

            var sampleRate = 0
            var channels = 0
            var bitsPerSample = 0
            var blockAlign = 0
            var dataChunkOffset = -1L
            var dataChunkSize = 0L

            val chunkHeader = ByteArray(8)
            val fmtBytes = ByteArray(16)
            var cursor = 12L
            while (cursor + 8L <= fileLength) {
                raf.seek(cursor)
                raf.readFully(chunkHeader)
                val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (chunkSize < 0) break
                val chunkDataStart = cursor + 8L
                when (chunkId) {
                    "fmt " -> {
                        if (chunkDataStart + 16L <= fileLength) {
                            raf.readFully(fmtBytes)
                            val fmtBuf = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                            channels = fmtBuf.getShort(2).toInt() and 0xFFFF
                            sampleRate = fmtBuf.getInt(4)
                            blockAlign = fmtBuf.getShort(12).toInt() and 0xFFFF
                            bitsPerSample = fmtBuf.getShort(14).toInt() and 0xFFFF
                        }
                    }
                    "data" -> {
                        dataChunkOffset = cursor
                        dataChunkSize = chunkSize.toLong()
                        break
                    }
                }
                val paddedSize = chunkSize.toLong() + (chunkSize and 1).toLong()
                val nextCursor = chunkDataStart + paddedSize
                if (nextCursor > fileLength) break
                cursor = nextCursor
            }

            if (dataChunkOffset < 12L || dataChunkOffset > MAX_WAV_PREFIX_HEADER_BYTES.toLong() || sampleRate <= 0) {
                return inputWav
            }
            val frameSize = if (blockAlign > 0) {
                blockAlign
            } else {
                (channels * (bitsPerSample / 8)).coerceAtLeast(1)
            }
            if (frameSize <= 0) return inputWav

            val pcmStart = dataChunkOffset + 8L
            val availablePcmBytes = minOf(dataChunkSize, fileLength - pcmStart).coerceAtLeast(0L)
            val trailingStart = pcmStart + availablePcmBytes
            val trailingSize = (fileLength - trailingStart).coerceAtLeast(0L)

            val absOffsetMs = abs(clampedOffsetMs)
            val offsetFrames = (sampleRate.toLong() * absOffsetMs) / 1000L
            val maxAdditionalBytes = (Int.MAX_VALUE.toLong() - dataChunkOffset - 8L - availablePcmBytes - trailingSize)
                .coerceAtLeast(0L)
            val rawOffsetBytes = (offsetFrames * frameSize.toLong()).coerceIn(0L, maxAdditionalBytes)
            val offsetBytes = (rawOffsetBytes / frameSize.toLong()) * frameSize.toLong()

            val prefixHeader = ByteArray(dataChunkOffset.toInt())
            raf.seek(0L)
            raf.readFully(prefixHeader)

            outputWav.parentFile?.mkdirs()
            val sameFile = runCatching { inputWav.canonicalFile == outputWav.canonicalFile }.getOrDefault(false)
            val writeTarget = if (sameFile) {
                File(outputWav.parentFile, ".${outputWav.name}.${System.nanoTime()}.tmp")
            } else {
                outputWav
            }

            var writeSucceeded = false
            try {
                if (clampedOffsetMs > 0L) {
                    val newDataSize = (availablePcmBytes + offsetBytes).toInt()
                    val newRiffSize = (dataChunkOffset + newDataSize.toLong() + trailingSize).toInt()
                    ByteBuffer.wrap(prefixHeader).order(ByteOrder.LITTLE_ENDIAN).putInt(4, newRiffSize)
                    val dataHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                        put("data".toByteArray(Charsets.US_ASCII))
                        putInt(newDataSize)
                    }.array()

                    BufferedOutputStream(FileOutputStream(writeTarget), STREAM_BUFFER_BYTES * 2).use { out ->
                        out.write(prefixHeader)
                        out.write(dataHeader)
                        writeZeroBytes(out, offsetBytes)
                        if (availablePcmBytes > 0L) {
                            copyRange(raf, out, pcmStart, availablePcmBytes)
                        }
                        if (trailingSize > 0L) {
                            copyRange(raf, out, trailingStart, trailingSize)
                        }
                    }
                } else {
                    val minRetainedBytes = minOf(availablePcmBytes, frameSize.toLong())
                    val maxTrimBytes = (availablePcmBytes - minRetainedBytes).coerceAtLeast(0L)
                    val actualTrimBytes = offsetBytes.coerceAtMost(maxTrimBytes)
                    val newDataSize = (availablePcmBytes - actualTrimBytes).toInt()
                    val newRiffSize = (dataChunkOffset + newDataSize.toLong() + trailingSize).toInt()
                    ByteBuffer.wrap(prefixHeader).order(ByteOrder.LITTLE_ENDIAN).putInt(4, newRiffSize)
                    val dataHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                        put("data".toByteArray(Charsets.US_ASCII))
                        putInt(newDataSize)
                    }.array()

                    BufferedOutputStream(FileOutputStream(writeTarget), STREAM_BUFFER_BYTES * 2).use { out ->
                        out.write(prefixHeader)
                        out.write(dataHeader)
                        if (newDataSize > 0) {
                            copyRange(raf, out, pcmStart + actualTrimBytes, newDataSize.toLong())
                        }
                        if (trailingSize > 0L) {
                            copyRange(raf, out, trailingStart, trailingSize)
                        }
                    }
                }
                writeSucceeded = true
            } finally {
                if (!writeSucceeded) {
                    runCatching { writeTarget.delete() }
                }
            }

            if (sameFile) {
                pendingAtomicRename = writeTarget
            }
        }
        pendingAtomicRename?.let { replaceFileAtomically(it, outputWav) }

        return outputWav
    }

    private fun writeZeroBytes(out: OutputStream, byteCount: Long) {
        if (byteCount <= 0L) return
        val zeros = ByteArray(STREAM_BUFFER_BYTES)
        var remaining = byteCount
        while (remaining > 0L) {
            val toWrite = minOf(remaining, zeros.size.toLong()).toInt()
            out.write(zeros, 0, toWrite)
            remaining -= toWrite.toLong()
        }
    }

    private fun copyRange(
        raf: RandomAccessFile,
        out: OutputStream,
        startOffset: Long,
        byteCount: Long
    ) {
        if (byteCount <= 0L) return
        raf.seek(startOffset)
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var remaining = byteCount
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = raf.read(buffer, 0, toRead)
            if (read <= 0) break
            out.write(buffer, 0, read)
            remaining -= read.toLong()
        }
    }

    private fun replaceFileAtomically(source: File, target: File) {
        if (target.exists()) {
            target.delete()
        }
        if (!source.renameTo(target)) {
            FileInputStream(source).use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(STREAM_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            source.delete()
        }
    }
}
