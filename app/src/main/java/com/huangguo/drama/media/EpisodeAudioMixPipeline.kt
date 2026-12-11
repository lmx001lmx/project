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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * 剧集合成音频混音管线：PCM/WAV 解码与单声道重采样、人声闪避包络计算、
 * 分段循环 BGM 淡入淡出混音、SFX 音效叠混与音画偏移微调。
 *
 * 从 [EpisodeMediaComposer] 拆分，供其委托调用，保持对外 API 100% 兼容。
 */
internal object EpisodeAudioMixPipeline {

    private const val MAX_SILENCE_DURATION_MS = 600_000L
    private const val MAX_BGM_LOOP_SEGMENTS = 120
    private const val MAX_AUDIO_OFFSET_MS = 1000L

    internal data class SegmentAudioTrackResult(
        val audioItems: List<EditedMediaItem>,
        val voiceDurationsMs: List<Long>
    )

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
        probeDurationMs: (File, Long) -> Long
    ): SegmentAudioTrackResult {
        val audioItems = mutableListOf<EditedMediaItem>()
        val voiceDurationsMs = MutableList(validSegments.size) { 0L }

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
            val readableAudio = segment.audioFile?.takeIf {
                it.exists() && it.isFile && it.canRead() && it.length() > 0L
            }
            val sfxCue = SfxCueType.fromId(segment.sfxCue)
            val generatedSfxFile = if (sfxCue != SfxCueType.NONE) {
                val rawSfxFile = File(gapDir, "sfx_${index}_${sfxCue.id}_${System.nanoTime()}.wav")
                generatedGapFiles += rawSfxFile
                BuiltInSfxSynthesizer.generateSfxWav(sfxCue, rawSfxFile)
            } else {
                null
            }

            val effectiveAudioFile: File? = when {
                readableAudio != null -> {
                    val decodedTmpWav = File(gapDir, "decoded_${index}_${System.nanoTime()}.wav")
                    val workingAudio = prepareSegmentAudioForWavPipeline(
                        audio = readableAudio,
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
                        ?: probeDurationMs(workingAudio, videoDurMs)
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
                val audioDurMs = probeDurationMs(effectiveAudioFile, fallbackAudioMs)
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

        return SegmentAudioTrackResult(
            audioItems = audioItems,
            voiceDurationsMs = voiceDurationsMs
        )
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

    internal fun writePcm16MonoWav(file: File, sampleRate: Int, pcmData: ByteArray) {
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
}
