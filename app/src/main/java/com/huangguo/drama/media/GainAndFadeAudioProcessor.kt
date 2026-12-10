package com.huangguo.drama.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 16-bit PCM 音频增益、人声闪避（Ducking）与淡入淡出处理器。
 *
 * 用于 Media3 Transformer 混音阶段对 BGM 音轨进行精细音量控制：
 * - 在配音人声区间（[duckingIntervalsMs]）自动将增益压低至 [duckedGain]
 * - 其余区间保持 [baseGain]
 * - 片头 [fadeInMs] 线性淡入，片尾 [fadeOutMs] 线性淡出至静音
 */
@UnstableApi
class GainAndFadeAudioProcessor(
    val baseGain: Float = 0.25f,
    val duckedGain: Float = 0.12f,
    val fadeInMs: Long = 800L,
    val fadeOutMs: Long = 1000L,
    val totalDurationMs: Long = 0L,
    val duckingIntervalsMs: List<LongRange> = emptyList(),
    val duckReleaseMs: Long = DEFAULT_DUCK_RELEASE_MS,
    val duckIntervalsMs: List<DuckingInterval> = emptyList(),
    val duckedGainRatio: Float = BgmDucking.DUCKED_GAIN_RATIO,
    val duckAttackMs: Long = BgmDucking.DEFAULT_ATTACK_MS
) : BaseAudioProcessor() {

    private val mergedDuckIntervals: List<DuckingInterval> =
        BgmDucking.mergeDuckingIntervals(duckIntervalsMs)

    private var processedFrames: Long = 0L

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat
    ): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val position = inputBuffer.position()
        val limit = inputBuffer.limit()
        val remainingBytes = limit - position
        if (remainingBytes <= 0) return

        val channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        val bytesPerFrame = channelCount * 2
        val frameCount = remainingBytes / bytesPerFrame
        val bytesToProcess = frameCount * bytesPerFrame
        if (bytesToProcess <= 0) {
            inputBuffer.position(limit)
            return
        }

        val outputBuffer = replaceOutputBuffer(bytesToProcess)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)

        for (frame in 0 until frameCount) {
            val currentMs = (processedFrames * 1000L) / sampleRate
            val gain = computeGainAtMs(currentMs)
            val frameOffset = position + frame * bytesPerFrame
            for (ch in 0 until channelCount) {
                val sampleOffset = frameOffset + ch * 2
                val low = inputBuffer.get(sampleOffset).toInt() and 0xFF
                val high = inputBuffer.get(sampleOffset + 1).toInt()
                val sample = (high shl 8) or low
                val product = sample * gain
                val scaled = if (product.isFinite()) {
                    product.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                } else {
                    0
                }
                outputBuffer.put((scaled and 0xFF).toByte())
                outputBuffer.put(((scaled ushr 8) and 0xFF).toByte())
            }
            processedFrames++
        }

        inputBuffer.position(position + bytesToProcess)
        outputBuffer.flip()
    }

    /**
     * 解析「原始」增益：人声区间内使用 [duckedGain]，人声结束后按 [duckReleaseMs] 线性回升到 [baseGain]。
     */
    private fun resolveRawGainAtMs(pos: Long): Float {
        if (duckingIntervalsMs.any { pos in it }) return duckedGain
        if (duckReleaseMs <= 0L) return baseGain

        var releaseGain: Float? = null
        for (range in duckingIntervalsMs) {
            val end = range.last
            if (pos <= end) continue
            val elapsed = pos - end
            if (elapsed > duckReleaseMs) continue
            val progress = (elapsed.toFloat() / duckReleaseMs.toFloat()).coerceIn(0f, 1f)
            val interpolated = duckedGain + (baseGain - duckedGain) * progress
            val current = releaseGain
            releaseGain = if (current == null) interpolated else minOf(current, interpolated)
        }
        return releaseGain ?: baseGain
    }

    internal fun computeGainAtMs(positionMs: Long): Float {
        val pos = positionMs.coerceAtLeast(0L)
        val rawGain = resolveRawGainAtMs(pos)
        val targetGain = if (rawGain.isNaN()) 0f else rawGain.coerceIn(0f, 2f)
        val envelopeGain = if (mergedDuckIntervals.isNotEmpty()) {
            BgmDucking.computeEnvelopeGain(
                positionMs = pos,
                intervals = mergedDuckIntervals,
                duckedGainRatio = duckedGainRatio,
                attackMs = duckAttackMs,
                releaseMs = duckReleaseMs
            )
        } else {
            1.0f
        }

        var fadeFactor = 1f
        if (fadeInMs > 0L && pos < fadeInMs) {
            fadeFactor *= (pos.toFloat() / fadeInMs.toFloat()).coerceIn(0f, 1f)
        }
        if (totalDurationMs > 0L && fadeOutMs > 0L) {
            val fadeOutStart = totalDurationMs - fadeOutMs
            if (pos > fadeOutStart) {
                val remainingMs = (totalDurationMs - pos).coerceAtLeast(0L)
                fadeFactor *= (remainingMs.toFloat() / fadeOutMs.toFloat()).coerceIn(0f, 1f)
            }
        }

        val combined = targetGain * envelopeGain * fadeFactor
        return if (!combined.isFinite()) 0f else combined.coerceIn(0f, 2f)
    }

    override fun onFlush() {
        processedFrames = 0L
    }

    override fun onReset() {
        processedFrames = 0L
    }

    companion object {

        /** 人声结束后 BGM 回升到基础增益的默认时长。 */
        const val DEFAULT_DUCK_RELEASE_MS = BgmDucking.DEFAULT_RELEASE_MS

        private const val PCM_FORMAT_TAG = 1
        private const val EXTENSIBLE_FORMAT_TAG = 0xFFFE
        private const val MAX_SUPPORTED_CHANNELS = 8
        private const val MAX_SUPPORTED_SAMPLE_RATE = 384_000
        private const val WAV_HEADER_SIZE = 44

        private data class ParsedPcm16Wav(
            val file: File,
            val sampleRate: Int,
            val channels: Int,
            val monoSamples: ShortArray
        )

        /**
         * 解析标准 PCM WAV 头（data chunk 大小与 byteRate），安全返回时长毫秒数。
         * 若文件不存在、不可读、非合法 PCM WAV 或头信息异常，安全返回 0L。
         */
        fun readWavDurationMs(file: File): Long {
            if (!file.exists() || !file.isFile || !file.canRead() || file.length() < WAV_HEADER_SIZE) {
                return 0L
            }
            val bytes = try {
                file.readBytes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return 0L
            }
            if (bytes.size < WAV_HEADER_SIZE) return 0L
            if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) {
                return 0L
            }

            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var isPcmFormat = false
            var channels = 0
            var sampleRate = 0
            var byteRate = 0L
            var bitsPerSample = 0
            var dataChunkOffset = -1
            var dataChunkSize = 0L

            var cursor = 12
            while (cursor + 8 <= bytes.size) {
                val chunkId = String(bytes, cursor, 4, Charsets.US_ASCII)
                val rawChunkSize = buf.getInt(cursor + 4)
                if (rawChunkSize < 0) break
                val chunkSize = rawChunkSize.toLong()
                val chunkDataStart = cursor + 8
                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize >= 16L && chunkDataStart + 16 <= bytes.size) {
                            val audioFormat = buf.getShort(chunkDataStart).toInt() and 0xFFFF
                            channels = buf.getShort(chunkDataStart + 2).toInt() and 0xFFFF
                            sampleRate = buf.getInt(chunkDataStart + 4)
                            byteRate = buf.getInt(chunkDataStart + 8).toLong() and 0xFFFFFFFFL
                            bitsPerSample = buf.getShort(chunkDataStart + 14).toInt() and 0xFFFF
                            isPcmFormat = when (audioFormat) {
                                PCM_FORMAT_TAG -> true
                                EXTENSIBLE_FORMAT_TAG -> {
                                    chunkSize >= 40L &&
                                        chunkDataStart + 26 <= bytes.size &&
                                        (buf.getShort(chunkDataStart + 24).toInt() and 0xFFFF) == PCM_FORMAT_TAG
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
                if (isPcmFormat && dataChunkOffset >= 0) break
                val paddedSize = chunkSize + (chunkSize and 1L)
                val nextCursor = chunkDataStart.toLong() + paddedSize
                if (nextCursor <= cursor.toLong() || nextCursor > bytes.size.toLong()) break
                cursor = nextCursor.toInt()
            }

            if (!isPcmFormat ||
                channels !in 1..MAX_SUPPORTED_CHANNELS ||
                sampleRate !in 1..MAX_SUPPORTED_SAMPLE_RATE ||
                bitsPerSample <= 0 ||
                bitsPerSample % 8 != 0 ||
                dataChunkOffset < 0
            ) {
                return 0L
            }

            val pcmStart = dataChunkOffset + 8
            val availableDataBytes = minOf(dataChunkSize, (bytes.size - pcmStart).toLong()).coerceAtLeast(0L)
            if (availableDataBytes <= 0L) return 0L

            val effectiveByteRate = if (byteRate > 0L) {
                byteRate
            } else {
                sampleRate.toLong() * channels.toLong() * (bitsPerSample / 8).toLong()
            }
            if (effectiveByteRate <= 0L) return 0L

            return (availableDataBytes * 1000L) / effectiveByteRate
        }

        /**
         * 将多段 PCM WAV 音频按顺序拼接为单声道 16-bit PCM WAV，并在相邻段间插入静音间隔。
         *
         * - 自动统一至首个有效 WAV 的采样率与单声道 16-bit PCM（双声道/多声道取平均混为单声道，不同采样率线性重采样）；
         * - 仅 1 个有效 WAV 时直接原子复制输出；
         * - 全部为空或非法时抛出 [IllegalArgumentException]；
         * - 经过安全 `.tmp` 原子落盘写入 [outputFile] 并返回 [outputFile]。
         */
        fun concatenateWavFilesWithSilence(
            wavFiles: List<File>,
            silenceGapMs: Int = 350,
            outputFile: File
        ): File {
            require(outputFile.name.isNotBlank()) { "Output file name must not be blank" }
            require(!outputFile.exists() || !outputFile.isDirectory) {
                "Output path must not be a directory: ${outputFile.path}"
            }
            val parentDir = outputFile.parentFile
            require(parentDir == null || !parentDir.exists() || parentDir.isDirectory) {
                "Output parent path is not a directory: ${parentDir?.path}"
            }

            val parsedWavs = wavFiles.mapNotNull { parsePcm16MonoWav(it) }
            if (parsedWavs.isEmpty()) {
                throw IllegalArgumentException("No valid 16-bit PCM WAV files provided for concatenation")
            }

            if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
                throw IOException("Failed to create output directory: ${parentDir.path}")
            }

            if (parsedWavs.size == 1) {
                val singleSource = parsedWavs.first().file
                val tempCopy = File(
                    parentDir ?: File("."),
                    ".${outputFile.name}.${System.nanoTime()}.tmp"
                )
                try {
                    singleSource.copyTo(tempCopy, overwrite = true)
                    moveFileAtomically(tempCopy, outputFile)
                    return outputFile
                } finally {
                    if (tempCopy.exists()) {
                        runCatching { tempCopy.delete() }
                    }
                }
            }

            val targetSampleRate = parsedWavs.first().sampleRate
            val normalizedSegments = parsedWavs.map { wav ->
                if (wav.sampleRate == targetSampleRate) {
                    wav.monoSamples
                } else {
                    resampleLinearMono(wav.monoSamples, wav.sampleRate, targetSampleRate)
                }
            }

            val safeSilenceMs = silenceGapMs.coerceAtLeast(0)
            val silenceSamples = ((targetSampleRate.toLong() * safeSilenceMs.toLong()) / 1000L).toInt()
            var totalSamples = 0L
            for (index in normalizedSegments.indices) {
                totalSamples += normalizedSegments[index].size.toLong()
                if (index < normalizedSegments.lastIndex) {
                    totalSamples += silenceSamples.toLong()
                }
            }

            val dataSizeBytes = totalSamples * 2L
            require(dataSizeBytes <= Int.MAX_VALUE.toLong() - WAV_HEADER_SIZE.toLong()) {
                "Concatenated WAV exceeds supported 32-bit RIFF size limit"
            }

            val tempOut = File(
                parentDir ?: File("."),
                ".${outputFile.name}.${System.nanoTime()}.tmp"
            )
            try {
                BufferedOutputStream(FileOutputStream(tempOut)).use { out ->
                    out.write(
                        buildMonoPcm16WavHeader(
                            sampleRate = targetSampleRate,
                            dataSizeBytes = dataSizeBytes.toInt()
                        )
                    )
                    val silenceBytes = if (silenceSamples > 0) ByteArray(silenceSamples * 2) else null
                    for (index in normalizedSegments.indices) {
                        val segment = normalizedSegments[index]
                        val pcmBytes = ByteArray(segment.size * 2)
                        for (i in segment.indices) {
                            val s = segment[i].toInt()
                            pcmBytes[i * 2] = (s and 0xFF).toByte()
                            pcmBytes[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
                        }
                        out.write(pcmBytes)
                        if (index < normalizedSegments.lastIndex && silenceBytes != null) {
                            out.write(silenceBytes)
                        }
                    }
                    out.flush()
                }
                moveFileAtomically(tempOut, outputFile)
                return outputFile
            } finally {
                if (tempOut.exists()) {
                    runCatching { tempOut.delete() }
                }
            }
        }

        private fun parsePcm16MonoWav(file: File): ParsedPcm16Wav? {
            if (!file.exists() || !file.isFile || !file.canRead() || file.length() < WAV_HEADER_SIZE) {
                return null
            }
            val bytes = try {
                file.readBytes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
            if (bytes.size < WAV_HEADER_SIZE) return null
            if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) {
                return null
            }

            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var isPcmFormat = false
            var channels = 0
            var sampleRate = 0
            var bitsPerSample = 0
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
                        if (chunkSize >= 16 && chunkDataStart + 16 <= bytes.size) {
                            val audioFormat = buf.getShort(chunkDataStart).toInt() and 0xFFFF
                            channels = buf.getShort(chunkDataStart + 2).toInt() and 0xFFFF
                            sampleRate = buf.getInt(chunkDataStart + 4)
                            bitsPerSample = buf.getShort(chunkDataStart + 14).toInt() and 0xFFFF
                            isPcmFormat = when (audioFormat) {
                                PCM_FORMAT_TAG -> true
                                EXTENSIBLE_FORMAT_TAG -> {
                                    chunkSize >= 40 &&
                                        chunkDataStart + 26 <= bytes.size &&
                                        (buf.getShort(chunkDataStart + 24).toInt() and 0xFFFF) == PCM_FORMAT_TAG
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
                if (isPcmFormat && dataChunkOffset >= 0) break
                val paddedSize = chunkSize.toLong() + (chunkSize.toLong() and 1L)
                val nextCursor = chunkDataStart.toLong() + paddedSize
                if (nextCursor <= cursor.toLong() || nextCursor > bytes.size.toLong()) break
                cursor = nextCursor.toInt()
            }

            if (!isPcmFormat ||
                channels !in 1..MAX_SUPPORTED_CHANNELS ||
                sampleRate !in 1..MAX_SUPPORTED_SAMPLE_RATE ||
                bitsPerSample != 16 ||
                dataChunkOffset < 0
            ) {
                return null
            }

            val pcmStart = dataChunkOffset + 8
            val availablePcmBytes = minOf(dataChunkSize, bytes.size - pcmStart).coerceAtLeast(0)
            val bytesPerFrame = channels * 2
            val frameCount = availablePcmBytes / bytesPerFrame
            if (frameCount <= 0) return null

            val mono = ShortArray(frameCount)
            if (channels == 1) {
                for (i in 0 until frameCount) {
                    val offset = pcmStart + i * 2
                    val low = bytes[offset].toInt() and 0xFF
                    val high = bytes[offset + 1].toInt()
                    mono[i] = ((high shl 8) or low).toShort()
                }
            } else {
                for (frame in 0 until frameCount) {
                    val frameOffset = pcmStart + frame * bytesPerFrame
                    var sum = 0
                    for (ch in 0 until channels) {
                        val offset = frameOffset + ch * 2
                        val low = bytes[offset].toInt() and 0xFF
                        val high = bytes[offset + 1].toInt()
                        sum += ((high shl 8) or low).toShort().toInt()
                    }
                    val avg = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    mono[frame] = avg.toShort()
                }
            }

            return ParsedPcm16Wav(
                file = file,
                sampleRate = sampleRate,
                channels = channels,
                monoSamples = mono
            )
        }

        private fun resampleLinearMono(
            samples: ShortArray,
            sourceRate: Int,
            targetRate: Int
        ): ShortArray {
            if (samples.isEmpty() || sourceRate <= 0 || targetRate <= 0 || sourceRate == targetRate) {
                return samples
            }
            val outputLength = ((samples.size.toLong() * targetRate.toLong()) / sourceRate.toLong())
                .toInt()
                .coerceAtLeast(1)
            if (samples.size == 1) {
                return ShortArray(outputLength) { samples[0] }
            }
            val ratio = sourceRate.toDouble() / targetRate.toDouble()
            val lastIndex = samples.lastIndex
            val resampled = ShortArray(outputLength)
            for (i in 0 until outputLength) {
                val srcPos = i * ratio
                val idx0 = srcPos.toInt().coerceIn(0, lastIndex)
                val idx1 = (idx0 + 1).coerceAtMost(lastIndex)
                val frac = (srcPos - idx0).coerceIn(0.0, 1.0)
                val value = samples[idx0] * (1.0 - frac) + samples[idx1] * frac
                resampled[i] = value.roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
            return resampled
        }

        private fun buildMonoPcm16WavHeader(sampleRate: Int, dataSizeBytes: Int): ByteArray {
            val channels = 1
            val bitsPerSample = 16
            val byteRate = sampleRate * channels * (bitsPerSample / 8)
            val blockAlign = channels * (bitsPerSample / 8)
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
    }
}

private const val MAX_PCM_16_AMPLITUDE = 32767f
private const val SOFT_LIMIT_KNEE = 0.85f * MAX_PCM_16_AMPLITUDE
private const val SOFT_LIMIT_HEADROOM = MAX_PCM_16_AMPLITUDE - SOFT_LIMIT_KNEE

/**
 * 16-bit PCM 采样点软限幅（Soft Clipper）。
 *
 * 在 `[-32767, 32767]` 范围内，对低于 `0.85 * 32767` 的采样点保持线性透传，
 * 对超过膝点的峰值使用平滑 `tanh` 软膝压缩，避免 BGM+SFX+人声混音时硬削波失真。
 */
internal fun softLimitSample(value: Float): Int {
    if (value.isNaN()) return 0
    if (value.isInfinite()) return if (value > 0f) 32767 else -32767
    val absVal = abs(value)
    if (absVal <= SOFT_LIMIT_KNEE) {
        return value.roundToInt().coerceIn(-32767, 32767)
    }
    val excess = ((absVal - SOFT_LIMIT_KNEE) / SOFT_LIMIT_HEADROOM).toDouble()
    val compressed = SOFT_LIMIT_KNEE + SOFT_LIMIT_HEADROOM * tanh(excess).toFloat()
    val signed = if (value < 0f) -compressed else compressed
    if (!signed.isFinite()) return if (value < 0f) -32767 else 32767
    return signed.roundToInt().coerceIn(-32767, 32767)
}

/**
 * 配音人声 WAV 响度归一化工具（RMS + 软限幅）。
 */
object WavLoudnessNormalizer {

    private const val MIN_GAIN = 0.5f
    private const val MAX_GAIN = 3.0f
    private const val MAX_SUPPORTED_CHANNELS = 8
    private const val MAX_SUPPORTED_SAMPLE_RATE = 384_000
    private const val SILENCE_RMS_THRESHOLD = 1e-4
    private const val FULL_SCALE_16BIT = 32768.0
    private const val PCM_FORMAT_TAG = 1
    private const val EXTENSIBLE_FORMAT_TAG = 0xFFFE

    /**
     * 对 16-bit PCM WAV 文件执行全轨 RMS 响度归一化与防削波软限幅。
     *
     * 若输入文件不存在、非合法 RIFF/WAVE、非 16-bit PCM、声道/采样率异常、
     * 输出路径非法（如目录）或近似静音（RMS <= 1e-4），则安全透传直接返回 [inputWav]。
     */
    fun normalizeWavRms(
        inputWav: File,
        outputWav: File,
        targetRmsDbfs: Float = -16f
    ): File {
        if (!inputWav.exists() || !inputWav.isFile || !inputWav.canRead() || inputWav.length() < 44L) {
            return inputWav
        }
        if (!targetRmsDbfs.isFinite()) return inputWav
        if (outputWav.name.isBlank()) return inputWav
        if (outputWav.exists() && outputWav.isDirectory) return inputWav
        val parentDir = outputWav.parentFile
        if (parentDir != null && parentDir.exists() && !parentDir.isDirectory) return inputWav

        val bytes = try {
            inputWav.readBytes()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return inputWav
        }
        if (bytes.size < 44) return inputWav
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) {
            return inputWav
        }

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var isPcmFormat = false
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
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
                    if (chunkSize >= 16 && chunkDataStart + 16 <= bytes.size) {
                        val audioFormat = buf.getShort(chunkDataStart).toInt() and 0xFFFF
                        channels = buf.getShort(chunkDataStart + 2).toInt() and 0xFFFF
                        sampleRate = buf.getInt(chunkDataStart + 4)
                        bitsPerSample = buf.getShort(chunkDataStart + 14).toInt() and 0xFFFF
                        isPcmFormat = when (audioFormat) {
                            PCM_FORMAT_TAG -> true
                            EXTENSIBLE_FORMAT_TAG -> {
                                chunkSize >= 40 &&
                                    chunkDataStart + 26 <= bytes.size &&
                                    (buf.getShort(chunkDataStart + 24).toInt() and 0xFFFF) == PCM_FORMAT_TAG
                            }
                            else -> false
                        }
                    }
                }
                "data" -> {
                    dataChunkOffset = cursor
                    dataChunkSize = chunkSize
                    break
                }
            }
            val paddedSize = chunkSize.toLong() + (chunkSize.toLong() and 1L)
            val nextCursor = chunkDataStart.toLong() + paddedSize
            if (nextCursor <= cursor.toLong() || nextCursor > bytes.size.toLong()) break
            cursor = nextCursor.toInt()
        }

        if (!isPcmFormat ||
            channels !in 1..MAX_SUPPORTED_CHANNELS ||
            sampleRate !in 1..MAX_SUPPORTED_SAMPLE_RATE ||
            bitsPerSample != 16 ||
            dataChunkOffset < 0
        ) {
            return inputWav
        }

        val pcmStart = dataChunkOffset + 8
        val availablePcmBytes = minOf(dataChunkSize, bytes.size - pcmStart).coerceAtLeast(0)
        val frameBytes = channels * 2
        val alignedPcmBytes = availablePcmBytes - (availablePcmBytes % frameBytes)
        val sampleCount = alignedPcmBytes / 2
        if (sampleCount <= 0) return inputWav

        var sumSquares = 0.0
        for (i in 0 until sampleCount) {
            val offset = pcmStart + i * 2
            val low = bytes[offset].toInt() and 0xFF
            val high = bytes[offset + 1].toInt()
            val sample = (high shl 8) or low
            val normalized = sample / FULL_SCALE_16BIT
            sumSquares += normalized * normalized
        }

        val rms = sqrt(sumSquares / sampleCount)
        if (!rms.isFinite() || rms <= SILENCE_RMS_THRESHOLD) {
            return inputWav
        }

        val targetRmsLinear = 10.0.pow(targetRmsDbfs.toDouble() / 20.0)
        val rawGain = targetRmsLinear / rms
        if (!rawGain.isFinite()) return inputWav
        val gain = rawGain.toFloat().coerceIn(MIN_GAIN, MAX_GAIN)

        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            return inputWav
        }
        val tempOut = File(
            parentDir ?: File("."),
            ".tmp_norm_${System.nanoTime()}_${outputWav.name}"
        )
        try {
            FileOutputStream(tempOut).use { out ->
                out.write(bytes, 0, pcmStart)
                val pcmOut = ByteArray(sampleCount * 2)
                for (i in 0 until sampleCount) {
                    val offset = pcmStart + i * 2
                    val low = bytes[offset].toInt() and 0xFF
                    val high = bytes[offset + 1].toInt()
                    val sample = (high shl 8) or low
                    val limited = softLimitSample(sample * gain)
                    pcmOut[i * 2] = (limited and 0xFF).toByte()
                    pcmOut[i * 2 + 1] = ((limited ushr 8) and 0xFF).toByte()
                }
                out.write(pcmOut)
                val processedEnd = pcmStart + sampleCount * 2
                if (processedEnd < bytes.size) {
                    out.write(bytes, processedEnd, bytes.size - processedEnd)
                }
                out.flush()
            }
            moveFileAtomically(tempOut, outputWav)
            return outputWav
        } catch (e: CancellationException) {
            throw e
        } catch (e: Error) {
            throw e
        } catch (_: Exception) {
            return inputWav
        } finally {
            if (tempOut.exists()) {
                runCatching { tempOut.delete() }
            }
        }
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
    } catch (_: IOException) {
        // 回退到传统文件重命名 / 拷贝
    }

    if (!source.renameTo(target)) {
        source.copyTo(target, overwrite = true)
        runCatching { source.delete() }
    }
}
