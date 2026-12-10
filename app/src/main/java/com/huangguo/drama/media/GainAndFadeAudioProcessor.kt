package com.huangguo.drama.media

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
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        private const val EXTENSIBLE_FORMAT_TAG = 0xFFFE
        private const val MAX_SUPPORTED_CHANNELS = 8
        private const val MAX_SUPPORTED_SAMPLE_RATE = 384_000
        private const val WAV_HEADER_SIZE = 44
        private const val DECODE_TIMEOUT_US = 10_000L
        private const val MAX_DECODE_IDLE_ITERATIONS = 5_000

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
         * 确保输入音频为合法的 16-bit PCM WAV 文件。
         *
         * - 若 [inputFile] 本身已是合法的 RIFF/WAVE 16-bit PCM WAV，直接返回 [inputFile]（零额外开销）；
         * - 否则使用 Android [MediaExtractor] + [MediaCodec] 将 MP3/M4A/AAC 等音频解码为 16-bit 单声道 PCM，
         *   并通过 `.tmp` 临时文件 + 原子替换写入 [outputWavFile]；
         * - 若输入文件不存在/不可读/为空，或端侧解码器不可用（如 Robolectric 环境）或解码失败，
         *   自动清理临时文件并抛出清晰异常。
         */
        fun ensurePcm16MonoWav(inputFile: File, outputWavFile: File): File {
            if (!inputFile.exists() || !inputFile.isFile || !inputFile.canRead() || inputFile.length() <= 0L) {
                throw IllegalArgumentException(
                    "Audio input file does not exist, is unreadable, or is empty: ${inputFile.path}"
                )
            }
            if (isValidPcm16Wav(inputFile)) {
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
                var decodedSampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        .takeIf { it in 1..MAX_SUPPORTED_SAMPLE_RATE } ?: 44_100
                } else {
                    44_100
                }
                var decodedChannelCount = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        .takeIf { it in 1..MAX_SUPPORTED_CHANNELS } ?: 1
                } else {
                    1
                }

                val decoder = MediaCodec.createDecoderByType(audioMime).also { codec = it }
                decoder.configure(trackFormat, null, null, 0)
                decoder.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var totalMonoBytesWritten = 0L
                var idleIterations = 0

                BufferedOutputStream(FileOutputStream(tempOut)).use { out ->
                    out.write(buildMonoPcm16WavHeader(decodedSampleRate, 0))
                    while (!sawOutputEos) {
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
                                val outFmt = decoder.outputFormat
                                if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                    val sr = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                    if (sr in 1..MAX_SUPPORTED_SAMPLE_RATE) {
                                        decodedSampleRate = sr
                                    }
                                }
                                if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    val ch = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                    if (ch in 1..MAX_SUPPORTED_CHANNELS) {
                                        decodedChannelCount = ch
                                    }
                                }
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
                                val outBuffer = decoder.getOutputBuffer(outIndex)
                                if (outBuffer != null && bufferInfo.size > 0) {
                                    outBuffer.position(bufferInfo.offset)
                                    outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                    val chunk = ByteArray(bufferInfo.size)
                                    outBuffer.get(chunk)
                                    val monoChunk = downmixPcm16ToMonoBytes(chunk, decodedChannelCount)
                                    if (monoChunk.isNotEmpty()) {
                                        if (totalMonoBytesWritten + monoChunk.size.toLong() >
                                            Int.MAX_VALUE.toLong() - WAV_HEADER_SIZE.toLong()
                                        ) {
                                            throw IOException(
                                                "Decoded WAV exceeds supported 32-bit RIFF size limit: ${inputFile.name}"
                                            )
                                        }
                                        out.write(monoChunk)
                                        totalMonoBytesWritten += monoChunk.size.toLong()
                                    }
                                }
                                decoder.releaseOutputBuffer(outIndex, false)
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
                            dataSizeBytes = totalMonoBytesWritten.toInt()
                        )
                    )
                }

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

        private fun isValidPcm16Wav(file: File): Boolean {
            if (!file.exists() || !file.isFile || !file.canRead()) return false
            val fileLength = file.length()
            if (fileLength < WAV_HEADER_SIZE.toLong()) return false
            return try {
                RandomAccessFile(file, "r").use { raf ->
                    val riffHeader = ByteArray(12)
                    if (raf.read(riffHeader) != 12) return false
                    if (String(riffHeader, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                        String(riffHeader, 8, 4, Charsets.US_ASCII) != "WAVE"
                    ) {
                        return false
                    }

                    var isPcmFormat = false
                    var channels = 0
                    var sampleRate = 0
                    var bitsPerSample = 0
                    var dataChunkOffset = -1L
                    var dataChunkSize = 0L

                    val chunkHeader = ByteArray(8)
                    val chunkHeaderBuf = ByteBuffer.wrap(chunkHeader).order(ByteOrder.LITTLE_ENDIAN)
                    var cursor = 12L
                    while (cursor + 8L <= fileLength) {
                        raf.seek(cursor)
                        if (raf.read(chunkHeader) != 8) break
                        val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                        val rawChunkSize = chunkHeaderBuf.getInt(4)
                        if (rawChunkSize < 0) break
                        val chunkSize = rawChunkSize.toLong()
                        val chunkDataStart = cursor + 8L

                        when (chunkId) {
                            "fmt " -> {
                                if (chunkSize >= 16L && chunkDataStart + 16L <= fileLength) {
                                    val toRead = minOf(chunkSize, 40L).toInt()
                                    val fmtBytes = ByteArray(toRead)
                                    if (raf.read(fmtBytes) == toRead) {
                                        val fmtBuf = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                                        val audioFormat = fmtBuf.getShort(0).toInt() and 0xFFFF
                                        channels = fmtBuf.getShort(2).toInt() and 0xFFFF
                                        sampleRate = fmtBuf.getInt(4)
                                        bitsPerSample = fmtBuf.getShort(14).toInt() and 0xFFFF
                                        isPcmFormat = when (audioFormat) {
                                            PCM_FORMAT_TAG -> true
                                            EXTENSIBLE_FORMAT_TAG -> {
                                                chunkSize >= 40L &&
                                                    toRead >= 26 &&
                                                    (fmtBuf.getShort(24).toInt() and 0xFFFF) == PCM_FORMAT_TAG
                                            }
                                            else -> false
                                        }
                                    }
                                }
                            }
                            "data" -> {
                                dataChunkOffset = cursor
                                dataChunkSize = chunkSize
                            }
                        }

                        if (isPcmFormat && dataChunkOffset >= 0L) break
                        val paddedSize = chunkSize + (chunkSize and 1L)
                        val nextCursor = chunkDataStart + paddedSize
                        if (nextCursor <= cursor || nextCursor > fileLength) break
                        cursor = nextCursor
                    }

                    if (!isPcmFormat ||
                        channels !in 1..MAX_SUPPORTED_CHANNELS ||
                        sampleRate !in 1..MAX_SUPPORTED_SAMPLE_RATE ||
                        bitsPerSample != 16 ||
                        dataChunkOffset < 0L
                    ) {
                        return false
                    }

                    val pcmStart = dataChunkOffset + 8L
                    val availablePcmBytes = minOf(dataChunkSize, fileLength - pcmStart).coerceAtLeast(0L)
                    availablePcmBytes >= channels.toLong() * 2L
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }

        private fun downmixPcm16ToMonoBytes(pcmBytes: ByteArray, channels: Int): ByteArray {
            if (pcmBytes.size < 2) return ByteArray(0)
            if (channels <= 1) {
                val aligned = pcmBytes.size - (pcmBytes.size % 2)
                return if (aligned == pcmBytes.size) pcmBytes else pcmBytes.copyOf(aligned)
            }
            val bytesPerFrame = channels * 2
            val frameCount = pcmBytes.size / bytesPerFrame
            if (frameCount <= 0) return ByteArray(0)
            val mono = ByteArray(frameCount * 2)
            for (frame in 0 until frameCount) {
                val frameOffset = frame * bytesPerFrame
                var sum = 0
                for (ch in 0 until channels) {
                    val offset = frameOffset + ch * 2
                    val low = pcmBytes[offset].toInt() and 0xFF
                    val high = pcmBytes[offset + 1].toInt()
                    sum += ((high shl 8) or low).toShort().toInt()
                }
                val avg = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                mono[frame * 2] = (avg and 0xFF).toByte()
                mono[frame * 2 + 1] = ((avg ushr 8) and 0xFF).toByte()
            }
            return mono
        }

        /**
         * 将多段音频（PCM WAV 或 MP3/M4A/AAC 等可解码音频）按顺序拼接为单声道 16-bit PCM WAV，并在相邻段间插入静音间隔。
         *
         * - 对传入的非 WAV 音频先尝试调用 [ensurePcm16MonoWav] 转为临时 16-bit 单声道 WAV 再拼接，结束后自动清理临时文件；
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

            val tempDecodedFiles = mutableListOf<File>()
            try {
                val parsedWavs = wavFiles.mapIndexedNotNull { index, inputFile ->
                    parsePcm16MonoWav(inputFile) ?: run {
                        if (!inputFile.exists() || !inputFile.isFile || !inputFile.canRead() || inputFile.length() <= 0L) {
                            return@run null
                        }
                        val tempBaseDir = inputFile.parentFile ?: parentDir ?: File(".")
                        val tempDecoded = File(
                            tempBaseDir,
                            ".concat_decoded_${System.nanoTime()}_${index}.wav"
                        )
                        tempDecodedFiles.add(tempDecoded)
                        val converted = try {
                            ensurePcm16MonoWav(inputFile, tempDecoded)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        } catch (_: UnsatisfiedLinkError) {
                            null
                        }
                        converted?.let { parsePcm16MonoWav(it) }
                    }
                }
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
            } finally {
                tempDecodedFiles.forEach { tempFile ->
                    if (tempFile.exists()) {
                        runCatching { tempFile.delete() }
                    }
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
    private const val PCM_FORMAT_TAG: Int = 1
    private const val EXTENSIBLE_FORMAT_TAG: Int = 0xFFFE
    private const val MAX_SUPPORTED_CHANNELS: Int = 8
    private const val MAX_SUPPORTED_SAMPLE_RATE: Int = 384_000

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
        if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
        val floatSamples = FloatArray(samples.size) { idx ->
            (samples[idx].toDouble() / FULL_SCALE_16BIT).toFloat()
        }
        return measureIntegratedLufs(floatSamples, sampleRate, channelCount)
    }

    /**
     * 计算交错归一化浮点 PCM（`[-1.0, 1.0]`）样本的 BS.1770-4 Integrated LUFS。
     * 静音或非法输入返回 [Double.NEGATIVE_INFINITY]。
     */
    fun measureIntegratedLufs(
        samples: FloatArray,
        sampleRate: Int,
        channelCount: Int = 1
    ): Double {
        if (samples.isEmpty() ||
            sampleRate !in 8_000..MAX_SUPPORTED_SAMPLE_RATE ||
            channelCount !in 1..MAX_SUPPORTED_CHANNELS
        ) {
            return Double.NEGATIVE_INFINITY
        }
        val frameCount = samples.size / channelCount
        if (frameCount <= 0) return Double.NEGATIVE_INFINITY

        val preFilters = Array(channelCount) { createPreFilter(sampleRate) }
        val rlbFilters = Array(channelCount) { createRlbHighPassFilter(sampleRate) }
        val weights = DoubleArray(channelCount) { ch -> channelWeight(ch, channelCount) }

        // 计算每帧 K 加权后的多声道加权平方和前缀和，便于 O(1) 计算任意 400ms 块能量
        val prefixWeightedEnergy = DoubleArray(frameCount + 1)
        var runningSum = 0.0
        for (frame in 0 until frameCount) {
            val baseOffset = frame * channelCount
            var frameEnergy = 0.0
            for (ch in 0 until channelCount) {
                val weight = weights[ch]
                val raw = samples[baseOffset + ch].toDouble()
                val finiteSample = if (raw.isFinite()) raw else 0.0
                val stage1 = preFilters[ch].process(finiteSample)
                val stage2 = rlbFilters[ch].process(stage1)
                if (weight > 0.0) {
                    frameEnergy += weight * stage2 * stage2
                }
            }
            runningSum += frameEnergy
            prefixWeightedEnergy[frame + 1] = runningSum
        }

        val blockFrames = (sampleRate * BLOCK_DURATION_SECONDS).roundToInt().coerceAtLeast(1)
        val hopFrames = (sampleRate * HOP_DURATION_SECONDS).roundToInt().coerceAtLeast(1)

        val blockEnergies = ArrayList<Double>()
        if (frameCount < blockFrames) {
            blockEnergies.add(prefixWeightedEnergy[frameCount] / frameCount.toDouble())
        } else {
            var start = 0
            while (start + blockFrames <= frameCount) {
                val energy = (prefixWeightedEnergy[start + blockFrames] - prefixWeightedEnergy[start]) /
                    blockFrames.toDouble()
                blockEnergies.add(energy)
                start += hopFrames
            }
        }
        if (blockEnergies.isEmpty()) return Double.NEGATIVE_INFINITY

        // 第一级门控：绝对门限 -70.0 LUFS
        val absGated = ArrayList<Double>(blockEnergies.size)
        var absSum = 0.0
        for (energy in blockEnergies) {
            if (energy <= MIN_MEAN_SQUARE_ENERGY) continue
            val blockLufs = energyToLufs(energy)
            if (blockLufs > ABSOLUTE_GATE_LUFS) {
                absGated.add(energy)
                absSum += energy
            }
        }
        if (absGated.isEmpty()) return Double.NEGATIVE_INFINITY

        // 第二级门控：相对门限（绝对门控均值 - 10.0 LU）
        val absMeanEnergy = absSum / absGated.size.toDouble()
        val relativeThresholdLufs = energyToLufs(absMeanEnergy) + RELATIVE_GATE_OFFSET_LU

        var relSum = 0.0
        var relCount = 0
        for (energy in absGated) {
            if (energyToLufs(energy) > relativeThresholdLufs) {
                relSum += energy
                relCount++
            }
        }
        if (relCount == 0) return Double.NEGATIVE_INFINITY

        val integratedEnergy = relSum / relCount.toDouble()
        return energyToLufs(integratedEnergy)
    }

    /**
     * 读取 16-bit PCM WAV 文件并计算 BS.1770-4 Integrated LUFS。
     * 文件不存在、格式不合法或近似静音时返回 [Double.NEGATIVE_INFINITY]。
     */
    fun measureWavIntegratedLufs(wavFile: File): Double {
        if (!wavFile.exists() || !wavFile.isFile || !wavFile.canRead() || wavFile.length() < 44L) {
            return Double.NEGATIVE_INFINITY
        }
        val bytes = try {
            wavFile.readBytes()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Double.NEGATIVE_INFINITY
        }
        if (bytes.size < 44) return Double.NEGATIVE_INFINITY
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) {
            return Double.NEGATIVE_INFINITY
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
            sampleRate !in 8_000..MAX_SUPPORTED_SAMPLE_RATE ||
            bitsPerSample != 16 ||
            dataChunkOffset < 0
        ) {
            return Double.NEGATIVE_INFINITY
        }

        val pcmStart = dataChunkOffset + 8
        val availablePcmBytes = minOf(dataChunkSize, bytes.size - pcmStart).coerceAtLeast(0)
        val bytesPerFrame = channels * 2
        val alignedBytes = availablePcmBytes - (availablePcmBytes % bytesPerFrame)
        val sampleCount = alignedBytes / 2
        if (sampleCount <= 0) return Double.NEGATIVE_INFINITY

        val samples = ShortArray(sampleCount)
        for (i in 0 until sampleCount) {
            val offset = pcmStart + i * 2
            val low = bytes[offset].toInt() and 0xFF
            val high = bytes[offset + 1].toInt()
            samples[i] = ((high shl 8) or low).toShort()
        }
        return measureIntegratedLufs(samples, sampleRate, channels)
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
