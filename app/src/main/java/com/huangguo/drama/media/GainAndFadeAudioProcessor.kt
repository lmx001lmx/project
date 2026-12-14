package com.huangguo.drama.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan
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
        private const val DECODE_TIMEOUT_US = 10_000L
        private const val MAX_DECODE_IDLE_ITERATIONS = 200

        /** 仅扫描 RIFF 块头，跳过音频载荷和未知块。 */
        fun readWavDurationMs(file: File): Long {
            val wav = readPcmWav(file) ?: return 0L
            return wav.frameCount * 1000L / wav.sampleRate
        }

        /**
         * 确保输入音频为合法的 16-bit PCM WAV 文件。
         *
         * - 若 [inputFile] 本身已是合法的 RIFF/WAVE 16-bit PCM WAV，直接返回 [inputFile]（零额外开销）；
         * - 否则使用 Android [MediaExtractor] + [MediaCodec] 将 MP3/M4A/AAC 等音频解码为 16-bit 单声道 PCM，
         *   并通过 `.tmp` 临时文件 + 原子替换写入 [outputWavFile]；
         * - 若输入文件不存在/不可读/为空，或端侧解码器不可用（如 Robolectric 环境）或解码失败，
         *   自动清理临时文件并抛出清晰异常。
         */
        fun ensurePcm16MonoWav(
            inputFile: File,
            outputWavFile: File,
            checkCancelled: () -> Unit = {}
        ): File {
            checkAudioCancellation(checkCancelled)
            if (!inputFile.exists() || !inputFile.isFile || !inputFile.canRead() || inputFile.length() <= 0L) {
                throw IllegalArgumentException(
                    "Audio input file does not exist, is unreadable, or is empty: ${inputFile.path}"
                )
            }
            if (readPcmWav(inputFile, checkCancelled)?.bitsPerSample == 16) {
                return inputFile
            }

            require(outputWavFile.name.isNotBlank()) { "Output WAV file name must not be blank" }
            require(!outputWavFile.exists() || !outputWavFile.isDirectory) {
                "Output WAV path must not be a directory: ${outputWavFile.path}"
            }
            val parentDir = outputWavFile.parentFile
            require(parentDir == null || !parentDir.exists() || parentDir.isDirectory) {
                "Output WAV parent path is not a directory: ${parentDir?.path}"
            }
            if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
                throw IOException("Failed to create output directory: ${parentDir.path}")
            }

            val tempOut = File(
                parentDir ?: File("."),
                ".${outputWavFile.name}.${System.nanoTime()}.tmp"
            )
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null
            try {
                val ext = MediaExtractor().also { extractor = it }
                ext.setDataSource(inputFile.absolutePath)

                var audioTrackIndex = -1
                var trackFormat: MediaFormat? = null
                var audioMime: String? = null
                val trackCount = ext.trackCount
                for (i in 0 until trackCount) {
                    val fmt = ext.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME)
                    if (mime != null && mime.startsWith("audio/", ignoreCase = true)) {
                        audioTrackIndex = i
                        trackFormat = fmt
                        audioMime = mime
                        break
                    }
                }
                if (audioTrackIndex < 0 || trackFormat == null || audioMime.isNullOrBlank()) {
                    throw IOException("No decodable audio track found in input file: ${inputFile.name}")
                }

                ext.selectTrack(audioTrackIndex)
                var decodedSampleRate = 0
                var decodedChannelCount = 0
                val monoBuffer = ByteBuffer.allocate(AUDIO_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN)

                val decoder = MediaCodec.createDecoderByType(audioMime).also { codec = it }
                decoder.configure(trackFormat, null, null, 0)
                decoder.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var totalMonoBytesWritten = 0L
                var idleIterations = 0

                BufferedOutputStream(FileOutputStream(tempOut)).use { out ->
                    out.write(ByteArray(WAV_HEADER_SIZE))
                    while (!sawOutputEos) {
                        checkAudioCancellation(checkCancelled)
                        if (!sawInputEos) {
                            val inIndex = decoder.dequeueInputBuffer(DECODE_TIMEOUT_US)
                            if (inIndex >= 0) {
                                val inBuffer = decoder.getInputBuffer(inIndex)
                                if (inBuffer != null) {
                                    inBuffer.clear()
                                    val sampleSize = ext.readSampleData(inBuffer, 0)
                                    if (sampleSize < 0) {
                                        decoder.queueInputBuffer(
                                            inIndex,
                                            0,
                                            0,
                                            0L,
                                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                        )
                                        sawInputEos = true
                                    } else {
                                        val ptsUs = ext.sampleTime.coerceAtLeast(0L)
                                        decoder.queueInputBuffer(inIndex, 0, sampleSize, ptsUs, 0)
                                        ext.advance()
                                    }
                                }
                            }
                        }

                        val outIndex = decoder.dequeueOutputBuffer(bufferInfo, DECODE_TIMEOUT_US)
                        when {
                            outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val format = decoder.outputFormat
                                requirePcm16Output(format)
                                val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                require(rate in 1..MAX_SUPPORTED_SAMPLE_RATE && channels in 1..MAX_SUPPORTED_CHANNELS)
                                require(totalMonoBytesWritten == 0L || rate == decodedSampleRate) {
                                    "Decoder changed sample rate mid-stream"
                                }
                                decodedSampleRate = rate
                                decodedChannelCount = channels
                                idleIterations = 0
                            }
                            outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                idleIterations++
                                if (idleIterations > MAX_DECODE_IDLE_ITERATIONS) {
                                    throw IOException(
                                        "MediaCodec decode timed out without producing output: ${inputFile.name}"
                                    )
                                }
                            }
                            outIndex >= 0 -> {
                                idleIterations = 0
                                try {
                                    if (bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                        check(decodedChannelCount > 0) { "Missing PCM output format" }
                                        val pcm = checkNotNull(decoder.getOutputBuffer(outIndex))
                                        pcm.order(ByteOrder.LITTLE_ENDIAN)
                                        pcm.limit(bufferInfo.offset + bufferInfo.size)
                                        pcm.position(bufferInfo.offset)
                                        require(pcm.remaining() % (decodedChannelCount * 2) == 0) { "Incomplete PCM frame" }
                                        totalMonoBytesWritten += pcm.remaining() / decodedChannelCount
                                        if (totalMonoBytesWritten > MAX_WAV_DATA_BYTES) {
                                            throw IOException("Decoded audio exceeds RIFF size limit")
                                        }
                                        while (pcm.hasRemaining()) {
                                            checkAudioCancellation(checkCancelled)
                                            monoBuffer.clear()
                                            while (pcm.hasRemaining() && monoBuffer.hasRemaining()) {
                                                var sum = 0
                                                repeat(decodedChannelCount) { sum += pcm.short.toInt() }
                                                monoBuffer.putShort((sum / decodedChannelCount).toShort())
                                            }
                                            out.write(monoBuffer.array(), 0, monoBuffer.position())
                                        }
                                    }
                                } finally {
                                    decoder.releaseOutputBuffer(outIndex, false)
                                }
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    sawOutputEos = true
                                }
                            }
                        }
                    }
                    out.flush()
                }

                if (totalMonoBytesWritten <= 0L) {
                    throw IOException("Audio decoder produced empty PCM data for: ${inputFile.name}")
                }

                RandomAccessFile(tempOut, "rw").use { raf ->
                    raf.seek(0L)
                    raf.write(
                        buildMonoPcm16WavHeader(
                            sampleRate = decodedSampleRate,
                            dataSizeBytes = totalMonoBytesWritten
                        )
                    )
                }

                checkAudioCancellation(checkCancelled)
                moveFileAtomically(tempOut, outputWavFile)
                return outputWavFile
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                throw e
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: UnsatisfiedLinkError) {
                throw IOException(
                    "Android MediaExtractor/MediaCodec decoder unavailable for ${inputFile.name}",
                    e
                )
            } catch (e: Exception) {
                throw IOException(
                    "Failed to decode ${inputFile.name} to 16-bit mono PCM WAV: ${e.message ?: e::class.java.simpleName}",
                    e
                )
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor?.release() }
                if (tempOut.exists()) {
                    runCatching { tempOut.delete() }
                }
            }
        }

        internal fun requirePcm16Output(format: MediaFormat) {
            // Android 未提供 KEY_PCM_ENCODING 时默认输出有符号 16 位 PCM。
            require(!format.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT
            ) { "Unsupported decoder PCM encoding" }
        }

        /**
         * 将多段音频（PCM WAV 或 MP3/M4A/AAC 等可解码音频）按顺序拼接为单声道 16-bit PCM WAV，并在相邻段间插入静音间隔。
         *
         * - 对传入的非 WAV 音频先尝试调用 [ensurePcm16MonoWav] 转为临时 16-bit 单声道 WAV 再拼接，结束后自动清理临时文件；
         * - 自动统一至首个有效 WAV 的采样率与单声道 16-bit PCM（双声道/多声道取平均混为单声道，不同采样率线性重采样）；
         * - 仅 1 个有效 WAV 时直接原子复制输出；
         * - 全部为空或非法时抛出 [IllegalArgumentException]；
         * - [requireAllSegments] 开启时，任一片段缺失或无法解码都会在写入前停止；
         * - 经过安全 `.tmp` 原子落盘写入 [outputFile] 并返回 [outputFile]。
         */
        fun concatenateWavFilesWithSilence(
            wavFiles: List<File>,
            silenceGapMs: Int = 350,
            outputFile: File,
            requireAllSegments: Boolean = false,
            embedSpeechTiming: Boolean = false,
            checkCancelled: () -> Unit = {}
        ): File {
            val tempDecodedFiles = mutableListOf<File>()
            try {
                val segments = wavFiles.mapIndexedNotNull { index, file ->
                    checkAudioCancellation(checkCancelled)
                    val wav = readPcmWav(file, checkCancelled)
                    if (wav?.bitsPerSample == 16) return@mapIndexedNotNull wav
                    if (!file.isFile || !file.canRead() || file.length() == 0L) return@mapIndexedNotNull null
                    val temp = File(outputFile.parentFile, ".concat_decoded_${System.nanoTime()}_$index.wav")
                    tempDecodedFiles += temp
                    try {
                        val decoded = ensurePcm16MonoWav(file, temp, checkCancelled)
                        readPcmWav(decoded, checkCancelled)?.takeIf { it.bitsPerSample == 16 }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null // 跳过不可解码片段
                    }
                }
                require(!requireAllSegments || segments.size == wavFiles.size) {
                    "配音片段缺失或无法解码（${segments.size}/${wavFiles.size}），已停止合成"
                }
                require(segments.isNotEmpty()) { "No valid 16-bit PCM WAV files provided for concatenation" }
                if (segments.size == 1) {
                    return copyMediaFileAtomically(segments.first().file, outputFile, checkCancelled)
                }
                val rate = segments.first().sampleRate
                val silenceFrames = rate.toLong() * silenceGapMs.coerceAtLeast(0) / 1000L
                // A private RIFF chunk travels with the voice file across snapshots, ZIP imports and takes.
                val timing = if (embedSpeechTiming) ByteBuffer.allocate(8 + segments.size * 16)
                    .order(ByteOrder.LITTLE_ENDIAN).put("hgT1".toByteArray()).putInt(segments.size * 16) else null
                var totalFrames = 0L
                for ((index, wav) in segments.withIndex()) {
                    if (index != 0) totalFrames += silenceFrames
                    timing?.putLong(totalFrames)
                    totalFrames += wav.framesAt(rate)
                    timing?.putLong(totalFrames)
                    require(totalFrames <= MAX_WAV_DATA_BYTES / 2) { "Concatenated WAV exceeds RIFF size limit" }
                }
                return writeMediaFileAtomically(outputFile, checkCancelled) { out ->
                    val header = buildMonoPcm16WavHeader(rate, totalFrames * 2)
                    if (timing != null) {
                        val size = 36L + totalFrames * 2 + timing.capacity()
                        require(size <= 0xFFFF_FFFFL)
                        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(4, size.toInt())
                    }
                    out.write(header)
                    val buffer = ByteBuffer.allocate(AUDIO_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                    for ((index, wav) in segments.withIndex()) {
                        if (index != 0) writeSilenceBytes(out, silenceFrames * 2, checkCancelled)
                        RandomAccessFile(wav.file, "r").use { input ->
                            val reader = PcmFrameReader(input, wav, checkCancelled)
                            val frames = wav.framesAt(rate)
                            var frame = 0L
                            while (frame < frames) {
                                checkAudioCancellation(checkCancelled)
                                buffer.clear()
                                while (buffer.hasRemaining() && frame < frames) {
                                    // 用绝对帧序号计算相位，跨缓冲区保留相邻采样点和重采样精度。
                                    val position = frame * wav.sampleRate
                                    val left = position / rate
                                    val a = reader.sample(left, downmix = true)
                                    val remainder = position % rate
                                    val value = if (remainder == 0L || left == wav.frameCount - 1) a else {
                                        val b = reader.sample(left + 1, downmix = true)
                                        (a + (b - a) * (remainder.toDouble() / rate)).roundToInt()
                                    }
                                    buffer.putShort(value.toShort())
                                    frame++
                                }
                                out.write(buffer.array(), 0, buffer.position())
                            }
                        }
                    }
                    if (timing != null) out.write(timing.array())
                }
            } finally {
                tempDecodedFiles.forEach { it.delete() }
            }
        }

        private fun buildMonoPcm16WavHeader(sampleRate: Int, dataSizeBytes: Long): ByteArray {
            val channels = 1
            val bitsPerSample = 16
            val byteRate = sampleRate * channels * (bitsPerSample / 8)
            val blockAlign = channels * (bitsPerSample / 8)
            return ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt((36L + dataSizeBytes).toInt())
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
                putInt(dataSizeBytes.toInt())
            }.array()
        }
    }
}

private const val WAV_HEADER_SIZE = 44
private const val MAX_SUPPORTED_CHANNELS = 8
private const val MAX_SUPPORTED_SAMPLE_RATE = 384_000
private const val AUDIO_BUFFER_BYTES = 32 * 1024
private const val MAX_WAV_DATA_BYTES = 0xFFFF_FFFFL - 36L

internal fun checkAudioCancellation(checkCancelled: () -> Unit) {
    checkCancelled()
    if (Thread.currentThread().isInterrupted) throw CancellationException("音频处理已取消")
}

internal data class PcmWav(
    val file: File,
    val channels: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val dataOffset: Long,
    val dataBytes: Long
) {
    val frameBytes = channels * (bitsPerSample / 8)
    val frameCount = dataBytes / frameBytes
    fun framesAt(rate: Int) = (frameCount * rate / sampleRate).coerceAtLeast(1L)

    fun readBlocks(checkCancelled: () -> Unit, process: (ByteBuffer) -> Unit) {
        RandomAccessFile(file, "r").use { input ->
            input.seek(dataOffset)
            input.processBlocks(dataBytes, checkCancelled, process)
        }
    }

    // 保留所有非 PCM 字节，包括 data 之后的元数据。
    fun rewritePcm(output: File, checkCancelled: () -> Unit, process: (ByteBuffer) -> Unit): File =
        writeMediaFileAtomically(output, checkCancelled) { out ->
            RandomAccessFile(file, "r").use { input ->
                input.copyMediaBytes(out, dataOffset, checkCancelled)
                input.processBlocks(dataBytes, checkCancelled) { pcm ->
                    process(pcm)
                    out.write(pcm.array(), 0, pcm.limit())
                }
                input.copyMediaBytes(out, input.length() - input.filePointer, checkCancelled)
            }
        }

    private fun RandomAccessFile.processBlocks(
        count: Long,
        checkCancelled: () -> Unit,
        process: (ByteBuffer) -> Unit
    ) {
        val pcm = ByteBuffer.allocate(AUDIO_BUFFER_BYTES / frameBytes * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        var remaining = count
        while (remaining > 0) {
            checkAudioCancellation(checkCancelled)
            val bytes = minOf(remaining, pcm.capacity().toLong()).toInt()
            readFully(pcm.array(), 0, bytes)
            pcm.clear()
            pcm.limit(bytes)
            process(pcm)
            remaining -= bytes
        }
    }
}

/** RIFF 的长度为无符号 32 位数。只读取固定大小的块头和 fmt，未知块按偶数字节对齐跳过。 */
internal fun speechWindows(file: File?, offsetMs: Long): List<Pair<Long, Long>> {
    if (file == null) return emptyList()
    val wav = readPcmWav(file) ?: return emptyList()
    val start = wav.dataOffset + wav.dataBytes
    val size = file.length() - start
    if (size !in 24L..1_048_584L || (size - 8) % 16 != 0L) return emptyList()
    return try {
        val bytes = ByteArray(size.toInt())
        RandomAccessFile(file, "r").use { it.seek(start); it.readFully(bytes) }
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (data.int != 0x31546768 || data.int != bytes.size - 8) return emptyList()
        var last = 0L
        List(data.remaining() / 16) {
            val a = data.long
            val b = data.long
            if (a < last || b <= a || b > wav.frameCount) return emptyList()
            last = b
            (a * 1000 / wav.sampleRate + offsetMs) to (b * 1000 / wav.sampleRate + offsetMs)
        }
    } catch (_: IOException) { emptyList() }
}

internal fun readPcmWav(file: File, checkCancelled: () -> Unit = {}): PcmWav? {
    if (!file.isFile || !file.canRead() || file.length() < WAV_HEADER_SIZE) return null
    return try {
        RandomAccessFile(file, "r").use { input ->
            val bytes = ByteArray(40)
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            input.readFully(bytes, 0, 12)
            if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
            val end = (header.getInt(4).toLong() and 0xFFFF_FFFFL) + 8L
            if (end > input.length()) return null
            var channels = 0
            var rate = 0
            var bits = 0
            var offset = 0L
            var size = 0L
            var cursor = 12L
            while (cursor + 8 <= end) {
                checkAudioCancellation(checkCancelled)
                input.seek(cursor)
                input.readFully(bytes, 0, 8)
                val length = header.getInt(4).toLong() and 0xFFFF_FFFFL
                val start = cursor + 8
                if (start + length > end) return null
                when (String(bytes, 0, 4, Charsets.US_ASCII)) {
                    "fmt " -> {
                        if (length < 16) return null
                        input.readFully(bytes, 0, minOf(length, 40L).toInt())
                        channels = header.getShort(2).toInt() and 0xFFFF
                        rate = header.getInt(4)
                        bits = header.getShort(14).toInt() and 0xFFFF
                        if (channels !in 1..MAX_SUPPORTED_CHANNELS || rate !in 1..MAX_SUPPORTED_SAMPLE_RATE ||
                            bits !in 8..64 || bits % 8 != 0 || header.getShort(12).toInt() != channels * (bits / 8)
                        ) return null
                        when (header.getShort(0).toInt() and 0xFFFF) {
                            1 -> Unit
                            0xFFFE -> {
                                // KSDATAFORMAT_SUBTYPE_PCM = 00000001-0000-0010-8000-00aa00389b71
                                if (length < 40 || header.getShort(16).toInt() < 22 ||
                                    header.getInt(24) != 1 || header.getInt(28) != 0x00100000 ||
                                    header.getInt(32) != 0xAA000080.toInt() || header.getInt(36) != 0x719B3800
                                ) return null
                            }
                            else -> return null
                        }
                    }
                    "data" -> {
                        offset = start
                        size = length
                    }
                }
                if (channels > 0 && offset > 0) {
                    if (size == 0L || size % (channels * (bits / 8)) != 0L) return null
                    return PcmWav(file, channels, rate, bits, offset, size)
                }
                cursor = start + length + (length and 1L)
            }
            null
        }
    } catch (_: IOException) {
        null
    }
}

/** 重采样时仅缓存当前片段的一个窗口，保留跨窗口线性插值所需的前一帧。 */
internal class PcmFrameReader(
    private val input: RandomAccessFile,
    private val wav: PcmWav,
    private val checkCancelled: () -> Unit
) {
    private val pcm = ByteBuffer.allocate(AUDIO_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private var start = 0L
    private var end = 0L

    fun sample(index: Long, downmix: Boolean): Int {
        if (index < start || index >= end) {
            checkAudioCancellation(checkCancelled)
            start = (index - 1).coerceAtLeast(0L)
            end = minOf(wav.frameCount, start + pcm.capacity() / wav.frameBytes)
            input.seek(wav.dataOffset + start * wav.frameBytes)
            input.readFully(pcm.array(), 0, (end - start).toInt() * wav.frameBytes)
        }
        val offset = (index - start).toInt() * wav.frameBytes
        if (!downmix || wav.channels == 1) return pcm.getShort(offset).toInt()
        var sum = 0
        repeat(wav.channels) { sum += pcm.getShort(offset + it * 2).toInt() }
        return sum / wav.channels
    }
}

internal fun RandomAccessFile.copyMediaBytes(out: OutputStream, count: Long, checkCancelled: () -> Unit) {
    if (count == 0L) return
    val buffer = ByteArray(AUDIO_BUFFER_BYTES)
    var remaining = count
    while (remaining > 0L) {
        checkAudioCancellation(checkCancelled)
        val bytes = minOf(buffer.size.toLong(), remaining).toInt()
        readFully(buffer, 0, bytes)
        out.write(buffer, 0, bytes)
        remaining -= bytes
    }
}

internal fun writeSilenceBytes(out: OutputStream, count: Long, checkCancelled: () -> Unit) {
    if (count == 0L) return
    val zeros = ByteArray(AUDIO_BUFFER_BYTES)
    var remaining = count
    while (remaining > 0L) {
        checkAudioCancellation(checkCancelled)
        val bytes = minOf(zeros.size.toLong(), remaining).toInt()
        out.write(zeros, 0, bytes)
        remaining -= bytes
    }
}

internal fun copyMediaFileAtomically(source: File, target: File, checkCancelled: () -> Unit): File =
    writeMediaFileAtomically(target, checkCancelled) { out ->
        RandomAccessFile(source, "r").use { it.copyMediaBytes(out, it.length(), checkCancelled) }
    }

internal fun writeMediaFileAtomically(
    target: File,
    checkCancelled: () -> Unit = {},
    write: (OutputStream) -> Unit
): File {
    checkAudioCancellation(checkCancelled)
    require(target.name.isNotBlank() && !target.isDirectory) { "Invalid output path: $target" }
    val parent = target.absoluteFile.parentFile ?: File(".")
    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) throw IOException("Cannot create $parent")
    val temp = File.createTempFile(".media_", ".tmp", parent)
    try {
        BufferedOutputStream(FileOutputStream(temp)).use(write)
        checkAudioCancellation(checkCancelled)
        moveFileAtomically(temp, target)
        return target
    } finally {
        temp.delete()
    }
}

internal fun moveFileAtomically(source: File, target: File) {
    try {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: AtomicMoveNotSupportedException) {
        if (!source.renameTo(target)) throw e
    } catch (e: UnsupportedOperationException) {
        if (!source.renameTo(target)) throw IOException("Cannot replace $target", e)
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
    private const val SILENCE_RMS_THRESHOLD = 1e-4
    private const val FULL_SCALE_16BIT = 32768.0

    /**
     * 对 16-bit PCM WAV 文件执行全轨 RMS 响度归一化与防削波软限幅。
     *
     * 若输入文件不存在、非合法 RIFF/WAVE、非 16-bit PCM、声道/采样率异常、
     * 输出路径非法（如目录）或近似静音（RMS <= 1e-4），则安全透传直接返回 [inputWav]。
     */
    fun normalizeWavRms(
        inputWav: File,
        outputWav: File,
        targetRmsDbfs: Float = -16f,
        checkCancelled: () -> Unit = {}
    ): File {
        if (!targetRmsDbfs.isFinite()) return inputWav
        val wav = readPcmWav(inputWav, checkCancelled)?.takeIf { it.bitsPerSample == 16 } ?: return inputWav
        return try {
            var sumSquares = 0.0
            wav.readBlocks(checkCancelled) { pcm ->
                while (pcm.hasRemaining()) {
                    val normalized = pcm.short / FULL_SCALE_16BIT
                    sumSquares += normalized * normalized
                }
            }
            val rms = sqrt(sumSquares / (wav.dataBytes / 2))
            if (!rms.isFinite() || rms <= SILENCE_RMS_THRESHOLD) return inputWav
            val rawGain = 10.0.pow(targetRmsDbfs.toDouble() / 20.0) / rms
            if (!rawGain.isFinite()) return inputWav
            val gain = rawGain.toFloat().coerceIn(MIN_GAIN, MAX_GAIN)
            wav.rewritePcm(outputWav, checkCancelled) { pcm ->
                while (pcm.hasRemaining()) {
                    val offset = pcm.position()
                    pcm.putShort(offset, softLimitSample(pcm.short * gain).toShort())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            inputWav
        }
    }
}

/**
 * ITU-R BS.1770-4 响度分析器（K-Weighting 级联双二阶滤波 + 400ms 块门控 Integrated LUFS）。
 */
object LufsLoudnessAnalyzer {

    /** BS.1770-4 绝对门限（LUFS）。 */
    const val ABSOLUTE_GATE_LUFS: Double = -70.0

    /** BS.1770-4 相对门限偏移（LU）。 */
    const val RELATIVE_GATE_OFFSET_LU: Double = -10.0

    private const val BLOCK_DURATION_SECONDS: Double = 0.4
    private const val HOP_DURATION_SECONDS: Double = 0.1
    private const val FULL_SCALE_16BIT: Double = 32768.0
    private const val MIN_MEAN_SQUARE_ENERGY: Double = 1e-12

    private class BiquadFilter(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var z1: Double = 0.0
        private var z2: Double = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    /**
     * 计算交错 16-bit PCM 样本的 BS.1770-4 Integrated LUFS。
     * 静音或非法输入返回 [Double.NEGATIVE_INFINITY]。
     */
    fun measureIntegratedLufs(
        samples: ShortArray,
        sampleRate: Int,
        channelCount: Int = 1
    ): Double {
        return measure(sampleRate, channelCount) { meter ->
            for (sample in samples) meter.add(sample / FULL_SCALE_16BIT)
        }
    }

    fun measureIntegratedLufs(
        samples: FloatArray,
        sampleRate: Int,
        channelCount: Int = 1
    ): Double = measure(sampleRate, channelCount) { meter ->
        for (sample in samples) meter.add(if (sample.isFinite()) sample.toDouble() else 0.0)
    }

    fun measureWavIntegratedLufs(wavFile: File, checkCancelled: () -> Unit = {}): Double {
        val wav = readPcmWav(wavFile, checkCancelled)?.takeIf { it.bitsPerSample == 16 }
            ?: return Double.NEGATIVE_INFINITY
        return try {
            measure(wav.sampleRate, wav.channels) { meter ->
                wav.readBlocks(checkCancelled) { pcm ->
                    while (pcm.hasRemaining()) meter.add(pcm.short / FULL_SCALE_16BIT)
                }
            }
        } catch (_: IOException) {
            Double.NEGATIVE_INFINITY
        }
    }

    // 两次扫描使用相同的 K 加权和窗口位置，第二次根据第一次的均值设置相对门限。
    private inline fun measure(sampleRate: Int, channels: Int, feed: (GatedMeter) -> Unit): Double {
        if (sampleRate !in 8_000..MAX_SUPPORTED_SAMPLE_RATE || channels !in 1..MAX_SUPPORTED_CHANNELS) {
            return Double.NEGATIVE_INFINITY
        }
        val absolute = GatedMeter(sampleRate, channels, ABSOLUTE_GATE_LUFS)
        feed(absolute)
        val mean = absolute.finish()
        if (!mean.isFinite()) return Double.NEGATIVE_INFINITY
        val relative = GatedMeter(sampleRate, channels, maxOf(ABSOLUTE_GATE_LUFS, mean + RELATIVE_GATE_OFFSET_LU))
        feed(relative)
        return relative.finish()
    }

    private class GatedMeter(sampleRate: Int, private val channels: Int, private val threshold: Double) {
        private val pre = Array(channels) { createPreFilter(sampleRate) }
        private val highPass = Array(channels) { createRlbHighPassFilter(sampleRate) }
        private val weights = DoubleArray(channels) { channelWeight(it, channels) }
        private val window = DoubleArray((sampleRate * BLOCK_DURATION_SECONDS).roundToInt())
        private val hop = (sampleRate * HOP_DURATION_SECONDS).roundToInt()
        private var channel = 0
        private var frameEnergy = 0.0
        private var cursor = 0
        private var frames = 0L
        private var windowSum = 0.0
        private var nextBlock = window.size.toLong()
        private var acceptedSum = 0.0
        private var acceptedCount = 0L

        fun add(sample: Double) {
            val weighted = highPass[channel].process(pre[channel].process(sample))
            frameEnergy += weights[channel] * weighted * weighted
            if (++channel < channels) return
            channel = 0
            windowSum += frameEnergy - window[cursor]
            window[cursor] = frameEnergy
            frameEnergy = 0.0
            if (++cursor == window.size) cursor = 0
            if (++frames == nextBlock) {
                accept(windowSum / window.size)
                nextBlock += hop
            }
        }

        private fun accept(energy: Double) {
            if (energyToLufs(energy) > threshold) {
                acceptedSum += energy
                acceptedCount++
            }
        }

        fun finish(): Double {
            if (frames > 0 && frames < window.size) accept(windowSum / frames)
            return if (acceptedCount == 0L) Double.NEGATIVE_INFINITY else energyToLufs(acceptedSum / acceptedCount)
        }
    }

    private fun energyToLufs(energy: Double): Double =
        if (energy <= MIN_MEAN_SQUARE_ENERGY) Double.NEGATIVE_INFINITY else -0.691 + 10.0 * log10(energy)

    private fun channelWeight(channelIndex: Int, channelCount: Int): Double {
        if (channelCount < 6) return 1.0
        return when (channelIndex) {
            3 -> 0.0   // LFE 声道不计入 BS.1770-4 响度
            4, 5 -> 1.41 // 环绕声道 Ls / Rs 权重 +1.5 dB
            else -> 1.0
        }
    }

    /**
     * K-Weighting 第一级：高频搁架预滤波（模拟人头声学效应）。
     */
    private fun createPreFilter(sampleRate: Int): BiquadFilter {
        if (sampleRate == 48_000) {
            return BiquadFilter(
                b0 = 1.53512485958697,
                b1 = -2.69169618940638,
                b2 = 1.19839281085285,
                a1 = -1.69065929318241,
                a2 = 0.73248077421585
            )
        }
        val db = 3.999843853973347
        val f0 = minOf(1681.974450955533, sampleRate * 0.45)
        val q = 0.7071752369554196
        val k = tan(PI * f0 / sampleRate.toDouble())
        val vh = 10.0.pow(db / 20.0)
        val vb = vh.pow(0.4996667741545416)
        val a0 = 1.0 + k / q + k * k
        return BiquadFilter(
            b0 = (vh + vb * k / q + k * k) / a0,
            b1 = 2.0 * (k * k - vh) / a0,
            b2 = (vh - vb * k / q + k * k) / a0,
            a1 = 2.0 * (k * k - 1.0) / a0,
            a2 = (1.0 - k / q + k * k) / a0
        )
    }

    /**
     * K-Weighting 第二级：RLB（Revised Low-frequency B-curve）高通滤波。
     */
    private fun createRlbHighPassFilter(sampleRate: Int): BiquadFilter {
        if (sampleRate == 48_000) {
            return BiquadFilter(
                b0 = 1.0,
                b1 = -2.0,
                b2 = 1.0,
                a1 = -1.99004745483398,
                a2 = 0.99007225036621
            )
        }
        val f0 = minOf(38.13547087602444, sampleRate * 0.45)
        val q = 0.5003270373238773
        val k = tan(PI * f0 / sampleRate.toDouble())
        val a0 = 1.0 + k / q + k * k
        return BiquadFilter(
            b0 = 1.0 / a0,
            b1 = -2.0 / a0,
            b2 = 1.0 / a0,
            a1 = 2.0 * (k * k - 1.0) / a0,
            a2 = (1.0 - k / q + k * k) / a0
        )
    }
}

/**
 * Media3 16-bit PCM 真峰值安全限幅器（True Peak Limiter）。
 *
 * 将输出峰值严格安全限幅在 [ceilingDbtp]（默认 `-1.0 dBTP` ≈ `0.89125` 满幅），
 * 通过 4x 插值间样本峰值检测、即时起控与指数平滑释放避免爆音与硬削波失真，
 * 并保持 [BaseAudioProcessor] 完整生命周期。
 */
@UnstableApi
class TruePeakLimiterAudioProcessor(
    private val ceilingDbtp: Float = -1.0f
) : BaseAudioProcessor() {

    private val effectiveCeilingDbtp: Float =
        if (ceilingDbtp.isFinite()) ceilingDbtp.coerceIn(-24.0f, 0.0f) else -1.0f

    val ceilingLinear: Float = 10.0.pow(effectiveCeilingDbtp.toDouble() / 20.0).toFloat()

    private val maxOutputPcm16: Int =
        floor(ceilingLinear.toDouble() * FULL_SCALE_POSITIVE_16BIT).toInt().coerceIn(1, 32767)

    private var currentGain: Float = 1.0f
    private var releaseCoeff: Float = 0.999f
    private var prev1: FloatArray = FloatArray(0)
    private var prev2: FloatArray = FloatArray(0)
    private var prev3: FloatArray = FloatArray(0)
    private var frameScratch: FloatArray = FloatArray(0)

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat
    ): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        releaseCoeff = exp(-1.0 / (DEFAULT_RELEASE_SECONDS * sampleRate.toDouble())).toFloat()
        prev1 = FloatArray(channels)
        prev2 = FloatArray(channels)
        prev3 = FloatArray(channels)
        frameScratch = FloatArray(channels)
        currentGain = 1.0f
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val position = inputBuffer.position()
        val limit = inputBuffer.limit()
        val remainingBytes = limit - position
        if (remainingBytes <= 0) return

        val channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        val bytesPerFrame = channelCount * 2
        val frameCount = remainingBytes / bytesPerFrame
        val bytesToProcess = frameCount * bytesPerFrame
        if (bytesToProcess <= 0) {
            inputBuffer.position(limit)
            return
        }

        if (prev1.size != channelCount) {
            prev1 = FloatArray(channelCount)
            prev2 = FloatArray(channelCount)
            prev3 = FloatArray(channelCount)
            frameScratch = FloatArray(channelCount)
        }

        val outputBuffer = replaceOutputBuffer(bytesToProcess)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)

        for (frame in 0 until frameCount) {
            val frameOffset = position + frame * bytesPerFrame
            var framePeak = 0.0f

            for (ch in 0 until channelCount) {
                val sampleOffset = frameOffset + ch * 2
                val low = inputBuffer.get(sampleOffset).toInt() and 0xFF
                val high = inputBuffer.get(sampleOffset + 1).toInt()
                val sampleInt = ((high shl 8) or low).toShort().toInt()
                val normalized = sampleInt.toFloat() / FULL_SCALE_POSITIVE_16BIT_F
                frameScratch[ch] = normalized

                val channelPeak = estimateChannelTruePeak(
                    x0 = prev3[ch],
                    x1 = prev2[ch],
                    x2 = prev1[ch],
                    x3 = normalized
                )
                if (channelPeak > framePeak) {
                    framePeak = channelPeak
                }

                prev3[ch] = prev2[ch]
                prev2[ch] = prev1[ch]
                prev1[ch] = normalized
            }

            val targetGain = if (framePeak > ceilingLinear && framePeak > 0f) {
                (ceilingLinear / framePeak).coerceIn(0f, 1f)
            } else {
                1.0f
            }

            currentGain = if (targetGain < currentGain) {
                // 即时起控，严格拦截瞬态超限
                targetGain
            } else {
                // 指数平滑释放，避免增益突变产生爆音
                targetGain + (currentGain - targetGain) * releaseCoeff
            }.coerceIn(0f, 1f)

            for (ch in 0 until channelCount) {
                val limitedFloat = frameScratch[ch] * currentGain * FULL_SCALE_POSITIVE_16BIT_F
                val limitedInt = if (limitedFloat.isFinite()) {
                    limitedFloat.roundToInt().coerceIn(-maxOutputPcm16, maxOutputPcm16)
                } else {
                    0
                }
                outputBuffer.put((limitedInt and 0xFF).toByte())
                outputBuffer.put(((limitedInt ushr 8) and 0xFF).toByte())
            }
        }

        inputBuffer.position(position + bytesToProcess)
        outputBuffer.flip()
    }

    override fun onFlush() {
        currentGain = 1.0f
        prev1.fill(0f)
        prev2.fill(0f)
        prev3.fill(0f)
    }

    override fun onReset() {
        currentGain = 1.0f
        prev1 = FloatArray(0)
        prev2 = FloatArray(0)
        prev3 = FloatArray(0)
        frameScratch = FloatArray(0)
    }

    internal fun currentGainForTest(): Float = currentGain

    /**
     * 使用 4x Catmull-Rom 三次插值估算相邻样本间的真峰值（True Peak）。
     */
    private fun estimateChannelTruePeak(x0: Float, x1: Float, x2: Float, x3: Float): Float {
        var peak = maxOf(abs(x2), abs(x3))
        val p25 = abs(catmullRom(x0, x1, x2, x3, 0.25f))
        if (p25 > peak) peak = p25
        val p50 = abs(catmullRom(x0, x1, x2, x3, 0.50f))
        if (p50 > peak) peak = p50
        val p75 = abs(catmullRom(x0, x1, x2, x3, 0.75f))
        if (p75 > peak) peak = p75
        return peak
    }

    private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (
            (2f * p1) +
                (-p0 + p2) * t +
                (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                (-p0 + 3f * p1 - 3f * p2 + p3) * t3
            )
    }

    companion object {
        private const val DEFAULT_RELEASE_SECONDS: Double = 0.050
        private const val FULL_SCALE_POSITIVE_16BIT: Double = 32767.0
        private const val FULL_SCALE_POSITIVE_16BIT_F: Float = 32767.0f
    }
}
