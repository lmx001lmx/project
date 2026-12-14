package com.huangguo.drama.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal fun ShotRenderSegment.hasReplacementAudio(): Boolean =
    audioFile?.let { it.isFile && it.canRead() && it.length() > 0L } == true

internal fun soundEffectParts(raw: String): List<String> {
    val value = raw.trim()
    if (value.isEmpty()) return emptyList()
    if (value.startsWith('/') && File(value).isFile) return listOf(value)
    return value.split(" + ").map { it.trim() }.filter { it.isNotEmpty() }
}

internal fun ShotRenderSegment.hasSoundEffect(): Boolean = soundEffectParts(sfxCue).any { part ->
    SfxCueType.fromId(part) != SfxCueType.NONE ||
        File(part).let { it.isAbsolute && it.isFile && it.canRead() && it.length() > 0L }
}

/** Merged shots store simultaneous effects separated by ` + `. Mix at unity before applying shot gain/offset. */
@OptIn(UnstableApi::class)
internal fun renderMergedEffects(raw: String, output: File, checkCancelled: () -> Unit = {}): File? {
    val temp = java.nio.file.Files.createTempDirectory(output.parentFile!!.toPath(), "sfx_mix_").toFile()
    try {
        val files = soundEffectParts(raw).mapIndexedNotNull { index, part ->
            checkCancelled()
            val cue = SfxCueType.fromId(part)
            val wav = File(temp, "part_$index.wav")
            if (cue != SfxCueType.NONE) BuiltInSfxSynthesizer.generateSfxWav(cue, wav)
            else File(part).takeIf { it.isAbsolute }?.let {
                // Never render a partial mix if a referenced file disappears after preflight.
                EpisodeAudioMixPipeline.ensurePcm16MonoWav(it, wav, checkCancelled)
            }
        }.sortedByDescending { GainAndFadeAudioProcessor.readWavDurationMs(it) }
        var mixed = files.firstOrNull() ?: return null
        for (index in 1 until files.size) {
            mixed = BuiltInSfxSynthesizer.mixSfxIntoWav(mixed, files[index], File(temp, "mix_$index.wav"),
                sfxGain = 1f, checkCancelled = checkCancelled)
        }
        return copyMediaFileAtomically(mixed, output, checkCancelled)
    } finally {
        temp.deleteRecursively()
    }
}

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
        require(remaining == 0L) { "配乐过短，循环超过 $MAX_BGM_LOOP_SEGMENTS 段，请选择更长的配乐" }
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
        alignShotDurationMs: (index: Int, baseVideoDurationMs: Long, targetDurationMs: Long) -> Long =
            { _, _, targetDurationMs -> targetDurationMs },
        includeAudioItems: Boolean = true,
        checkCancelled: () -> Unit = {}
    ): SegmentAudioTrackResult {
        checkAudioCancellation(checkCancelled)
        val audioItems = mutableListOf<EditedMediaItem>()
        fun appendSilence(label: String, durationMs: Long) {
            for (ms in silenceChunks(durationMs)) {
                val file = File(gapDir, "gap_${label}_${System.nanoTime()}.wav")
                generatedGapFiles += file
                writeSilenceWav(file, ms, checkCancelled)
                check(file.length() == 44L + 32L * ms) { "静音轨写入不完整" }
                audioItems += EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(file))).setRemoveVideo(true).build()
            }
        }
        val voiceDurationsMs = MutableList(validSegments.size) { 0L }
        val effectiveShotDurationsMs = effectiveDurationsMs.toMutableList()

        if (includeAudioItems && validIntroVideoFile != null && probedIntroDurationMs > 0L) {
            if (introHasAudio) {
                audioItems += EditedMediaItem.Builder(
                    MediaItem.fromUri(Uri.fromFile(validIntroVideoFile))
                )
                    .setRemoveVideo(true)
                    .build()
            } else {
                appendSilence("intro", probedIntroDurationMs)
            }
        }

        var accumulatedAudioDriftMs = 0L
        validSegments.forEachIndexed { index, segment ->
            checkCancelled()
            val videoDurMs = effectiveDurationsMs[index]
            val readableAudio = segment.audioFile?.takeIf {
                it.exists() && it.isFile && it.canRead() && it.length() > 0L
            }
            val rawSfxCue = segment.sfxCue.trim()
            val sfxCue = SfxCueType.fromId(rawSfxCue)
            val customSfxFile = rawSfxCue.takeIf { sfxCue == SfxCueType.NONE }
                ?.let(::File)
                ?.takeIf { it.isAbsolute && it.exists() && it.isFile && it.canRead() && it.length() > 0L }
            val generatedSfxFile = if (soundEffectParts(rawSfxCue).size > 1) {
                val merged = File(gapDir, "sfx_merged_${index}_${System.nanoTime()}.wav")
                generatedGapFiles += merged
                renderMergedEffects(rawSfxCue, merged, checkCancelled)
            } else if (sfxCue != SfxCueType.NONE) {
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
            } else if (customSfxFile != null) {
                val normalizedSfx = File(gapDir, "custom_sfx_${index}_${System.nanoTime()}.wav")
                val preparedSfx = ensurePcm16MonoWav(customSfxFile, normalizedSfx, checkCancelled)
                if (preparedSfx == normalizedSfx) generatedGapFiles += normalizedSfx
                preparedSfx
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
                    val isWorkingWav = readPcmWav(workingAudio, checkCancelled)?.bitsPerSample == 16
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
                            outputWav = normFile,
                            checkCancelled = checkCancelled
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
                    val offsetAdjustedAudio = if ((segment.audioOffsetMs != 0L || generatedSfxFile != null) && isWorkingWav) {
                        val offsetFile = File(gapDir, "offset_${index}_${System.nanoTime()}.wav")
                        generatedGapFiles += offsetFile
                        val producedOffset = applyAudioOffsetToWav(
                            inputWav = normalizedAudio,
                            outputWav = offsetFile,
                            offsetMs = segment.audioOffsetMs,
                            minimumDurationMs = if (generatedSfxFile != null) videoDurMs else 0L,
                            checkCancelled = checkCancelled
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
                    if (generatedSfxFile != null && isWorkingWav) {
                        val mixedFile = File(gapDir, "sfx_mix_${index}_${System.nanoTime()}.wav")
                        generatedGapFiles += mixedFile
                        val producedMix = BuiltInSfxSynthesizer.mixSfxIntoWav(
                            baseWav = offsetAdjustedAudio,
                            sfxWav = generatedSfxFile,
                            outputFile = mixedFile,
                            sfxGain = segment.sfxGain,
                            sfxOffsetMs = segment.sfxOffsetMs,
                            checkCancelled = checkCancelled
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
                        writeSilenceWav(silenceBase, videoDurMs, checkCancelled)
                        val producedMix = BuiltInSfxSynthesizer.mixSfxIntoWav(
                            baseWav = silenceBase,
                            sfxWav = generatedSfxFile,
                            outputFile = mixedFile,
                            sfxGain = segment.sfxGain,
                            sfxOffsetMs = segment.sfxOffsetMs,
                            checkCancelled = checkCancelled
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
                // 视频轨循环计划可能无法精确落在目标时长（每段不得短于最小裁剪时长），
                // 这里把音频槽位对齐到视频轨实际可实现的时长，避免多镜累计后音画错位。
                val alignedShotDurMs = alignShotDurationMs(index, videoDurMs, effectiveShotDurMs)
                check(alignedShotDurMs >= effectiveShotDurMs) { "视频循环计划短于配音槽位" }
                effectiveShotDurationsMs[index] = alignedShotDurMs
                if (!includeAudioItems) return@forEachIndexed
                val audioMediaItem = MediaItem.fromUri(Uri.fromFile(effectiveAudioFile))
                audioItems += EditedMediaItem.Builder(audioMediaItem)
                    .setRemoveVideo(true)
                    .build()

                val (gapMs, nextDriftMs) = resolveTailSilenceGapMs(
                    videoDurationMs = alignedShotDurMs,
                    audioDurationMs = audioDurMs,
                    accumulatedDriftMs = accumulatedAudioDriftMs
                )
                accumulatedAudioDriftMs = nextDriftMs
                if (gapMs > 0L) appendSilence("${index}_tail", gapMs)
            } else if (includeAudioItems) {
                appendSilence("${index}_full", videoDurMs + accumulatedAudioDriftMs)
                accumulatedAudioDriftMs = 0L
            }
        }

        if (includeAudioItems && validOutroVideoFile != null && probedOutroDurationMs > 0L) {
            if (outroHasAudio) {
                audioItems += EditedMediaItem.Builder(
                    MediaItem.fromUri(Uri.fromFile(validOutroVideoFile))
                )
                    .setRemoveVideo(true)
                    .build()
            } else {
                appendSilence("outro", probedOutroDurationMs)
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
        if (!bgmVolume.isFinite() || bgmVolume <= 0f) return emptyList()
        require(bgmDurationMs > 0L) { "无法读取配乐时长，请重新选择配乐" }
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
        val resolvedBaseGain = bgmVolume.coerceAtMost(1.0f)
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
        if (readPcmWav(audio)?.bitsPerSample == 16) {
            return audio
        }
        return try {
            decoder(audio, tmpWav)
                .takeIf { readPcmWav(it)?.bitsPerSample == 16 }
                ?: audio
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            audio
        }
    }

    internal fun ensurePcm16MonoWav(
        inputAudio: File,
        outputWav: File,
        checkCancelled: () -> Unit = {}
    ): File = GainAndFadeAudioProcessor.ensurePcm16MonoWav(inputAudio, outputWav, checkCancelled)

    internal fun writePcm16MonoWav(file: File, sampleRate: Int, pcmData: ByteArray) {
        val header = buildPcm16MonoWavHeader(sampleRate = sampleRate, dataSize = pcmData.size)
        writeMediaFileAtomically(file) { out ->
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

    internal fun silenceChunks(durationMs: Long): List<Long> {
        require(durationMs in 1L..Int.MAX_VALUE.toLong()) { "静音间隔超出支持范围" }
        return List(((durationMs - 1) / MAX_SILENCE_DURATION_MS + 1).toInt()) { i ->
            minOf(MAX_SILENCE_DURATION_MS, durationMs - i * MAX_SILENCE_DURATION_MS)
        }.also { check(it.sum() == durationMs) }
    }

    internal fun writeSilenceWav(file: File, durationMs: Long, checkCancelled: () -> Unit = {}) {
        val sampleRate = 16000
        val channels = 1
        val bitsPerSample = 16
        val blockAlign = channels * (bitsPerSample / 8)
        val safeDurationMs = durationMs.coerceAtLeast(1L)
        require(safeDurationMs <= (Int.MAX_VALUE - 36L) / 32) { "静音底轨太长，请拆分镜头" }
        val numSamples = ((sampleRate.toLong() * safeDurationMs) / 1000L).coerceAtLeast(1L)
        val dataSizeLong = numSamples * blockAlign.toLong()
        val dataSize = dataSizeLong.coerceAtMost(Int.MAX_VALUE.toLong() - 36L).toInt()

        val header = buildPcm16MonoWavHeader(sampleRate = sampleRate, dataSize = dataSize)

        writeMediaFileAtomically(file, checkCancelled) { out ->
            out.write(header)
            writeSilenceBytes(out, dataSize.toLong(), checkCancelled)
        }
    }

    internal fun applyAudioOffsetToWav(
        inputWav: File,
        outputWav: File,
        offsetMs: Long,
        minimumDurationMs: Long = 0L,
        checkCancelled: () -> Unit = {}
    ): File {
        val offset = offsetMs.coerceIn(-MAX_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
        if (offset == 0L && minimumDurationMs <= 0L) return inputWav
        val wav = readPcmWav(inputWav, checkCancelled)?.takeIf { it.bitsPerSample == 16 } ?: return inputWav
        val bytes = (wav.sampleRate * abs(offset) / 1000L) * wav.frameBytes
        val trim = if (offset < 0) minOf(bytes, wav.dataBytes - wav.frameBytes) else 0L
        val padding = if (offset > 0) bytes else 0L
        val body = wav.dataBytes + padding - trim
        val tail = (minimumDurationMs * wav.sampleRate / 1000L * wav.frameBytes - body).coerceAtLeast(0L)
        val dataSize = body + tail
        val riffSize = inputWav.length() - 8 + padding - trim + tail
        require(riffSize <= 0xFFFF_FFFFL) { "Offset WAV exceeds RIFF size limit" }
        val length = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        return writeMediaFileAtomically(outputWav, checkCancelled) { out ->
            RandomAccessFile(inputWav, "r").use { input ->
                input.copyMediaBytes(out, 4L, checkCancelled)
                out.write(length.putInt(0, riffSize.toInt()).array())
                input.seek(8L)
                input.copyMediaBytes(out, wav.dataOffset - 12L, checkCancelled)
                out.write(length.putInt(0, dataSize.toInt()).array())
                writeSilenceBytes(out, padding, checkCancelled)
                input.seek(wav.dataOffset + trim)
                input.copyMediaBytes(out, wav.dataBytes - trim, checkCancelled)
                writeSilenceBytes(out, tail, checkCancelled)
                input.copyMediaBytes(out, input.length() - input.filePointer, checkCancelled)
            }
        }
    }
}
