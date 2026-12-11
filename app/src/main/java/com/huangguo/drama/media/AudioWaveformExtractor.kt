package com.huangguo.drama.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.CancellationException
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * 音频真实波形提取器（支持 PCM16 WAV 流式提取 + 压缩音频 MediaExtractor/MediaCodec 降级 + 线程安全 LRU 缓存）。
 *
 * - WAV 路径全程使用固定缓冲区流式读取，避免 `file.readBytes()` 引发的大文件 OOM；
 * - 压缩音频（MP3/M4A/AAC 等）直接解码至分桶统计数组，不落盘临时 WAV；
 * - 在 Robolectric / 纯 JVM 单元测试环境中安全捕获 `UnsatisfiedLinkError` 等异常并返回 `null`。
 */
object AudioWaveformExtractor {

    const val DEFAULT_BUCKET_COUNT: Int = 64

    private const val MAX_CACHE_ENTRIES: Int = 64
    private const val STREAM_BUFFER_BYTES: Int = 16 * 1024
    private const val WAV_HEADER_MIN_BYTES: Int = 44
    private const val PCM_FORMAT_TAG: Int = 1
    private const val EXTENSIBLE_FORMAT_TAG: Int = 0xFFFE
    private const val MAX_SUPPORTED_CHANNELS: Int = 8
    private const val DECODE_TIMEOUT_US: Long = 10_000L
    private const val MAX_DECODE_IDLE_ITERATIONS: Int = 5_000
    private const val MAX_UNKNOWN_DURATION_CHUNKS: Int = 4_096

    private data class CacheKey(
        val absolutePath: String,
        val length: Long,
        val lastModified: Long,
        val bucketCount: Int
    )

    private val cacheLock = Any()
    private val lruCache = object : LinkedHashMap<CacheKey, FloatArray>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, FloatArray>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    /**
     * 线程安全带缓存的振幅分桶提取入口。
     *
     * 缓存键为 `(absolutePath, length, lastModified, bucketCount)`，文件修改后自动失效。
     */
    fun extractAmplitudesCached(
        file: File,
        bucketCount: Int = DEFAULT_BUCKET_COUNT
    ): FloatArray? {
        if (bucketCount <= 0) return null
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        val fileLength = file.length()
        if (fileLength <= 0L) return null

        val key = CacheKey(
            absolutePath = file.absolutePath,
            length = fileLength,
            lastModified = file.lastModified(),
            bucketCount = bucketCount
        )

        synchronized(cacheLock) {
            lruCache[key]?.let { return it.copyOf() }
        }

        val extracted = extractWavAmplitudes(file, bucketCount)
            ?: extractCompressedAmplitudes(file, bucketCount)
            ?: return null

        synchronized(cacheLock) {
            lruCache[key] = extracted.copyOf()
        }
        return extracted
    }

    /**
     * 流式提取 16-bit PCM WAV 波形振幅分桶（归一化至 `0f..1f`）。
     *
     * 使用固定大小 `BufferedInputStream` 顺序扫描，绝不调用 `file.readBytes()`。
     */
    fun extractWavAmplitudes(
        file: File,
        bucketCount: Int = DEFAULT_BUCKET_COUNT
    ): FloatArray? {
        if (bucketCount <= 0) return null
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        val fileLength = file.length()
        if (fileLength < WAV_HEADER_MIN_BYTES) return null

        return try {
            BufferedInputStream(FileInputStream(file), STREAM_BUFFER_BYTES).use { input ->
                val riffHeader = ByteArray(12)
                if (!readFully(input, riffHeader, 0, 12)) return null
                if (!matchesAscii(riffHeader, 0, "RIFF") || !matchesAscii(riffHeader, 8, "WAVE")) {
                    return null
                }

                var streamOffset = 12L
                var isPcm16 = false
                var channels = 0
                var dataChunkSize = -1L
                val chunkHeader = ByteArray(8)

                while (streamOffset + 8L <= fileLength) {
                    if (!readFully(input, chunkHeader, 0, 8)) break
                    streamOffset += 8L

                    val rawChunkSize = readLeInt32(chunkHeader, 4)
                    if (rawChunkSize < 0) break
                    val chunkSize = rawChunkSize.toLong()
                    val remainingFileBytes = (fileLength - streamOffset).coerceAtLeast(0L)

                    when {
                        matchesAscii(chunkHeader, 0, "fmt ") -> {
                            val toRead = minOf(chunkSize, remainingFileBytes).toInt()
                            if (toRead < 16) return null
                            val fmtBytes = ByteArray(minOf(toRead, 64))
                            if (!readFully(input, fmtBytes, 0, fmtBytes.size)) return null
                            streamOffset += fmtBytes.size
                            val extraFmtBytes = toRead - fmtBytes.size
                            if (extraFmtBytes > 0) {
                                if (!skipFully(input, extraFmtBytes.toLong())) return null
                                streamOffset += extraFmtBytes
                            }

                            val audioFormat = readLeUInt16(fmtBytes, 0)
                            val parsedChannels = readLeUInt16(fmtBytes, 2)
                            val sampleRate = readLeInt32(fmtBytes, 4)
                            val bitsPerSample = readLeUInt16(fmtBytes, 14)

                            val formatIsPcm = when (audioFormat) {
                                PCM_FORMAT_TAG -> true
                                EXTENSIBLE_FORMAT_TAG -> fmtBytes.size >= 26 && readLeUInt16(fmtBytes, 24) == PCM_FORMAT_TAG
                                else -> false
                            }

                            if (formatIsPcm &&
                                bitsPerSample == 16 &&
                                parsedChannels in 1..MAX_SUPPORTED_CHANNELS &&
                                sampleRate > 0
                            ) {
                                isPcm16 = true
                                channels = parsedChannels
                            } else {
                                return null
                            }

                            if ((chunkSize and 1L) != 0L && streamOffset < fileLength) {
                                if (skipFully(input, 1L)) streamOffset += 1L
                            }
                        }

                        matchesAscii(chunkHeader, 0, "data") -> {
                            dataChunkSize = minOf(chunkSize, remainingFileBytes)
                            break
                        }

                        else -> {
                            val skipCount = minOf(chunkSize + (chunkSize and 1L), remainingFileBytes)
                            if (skipCount > 0L) {
                                if (!skipFully(input, skipCount)) break
                                streamOffset += skipCount
                            }
                        }
                    }
                }

                if (!isPcm16 || channels <= 0 || dataChunkSize <= 0L) return null

                val bytesPerFrame = channels * 2
                val totalFrames = dataChunkSize / bytesPerFrame
                if (totalFrames <= 0L) return null

                val sumSq = DoubleArray(bucketCount)
                val peak = DoubleArray(bucketCount)
                val counts = LongArray(bucketCount)

                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                var leftoverCount = 0
                var remainingBytes = totalFrames * bytesPerFrame
                var frameIndex = 0L

                while (remainingBytes > 0L) {
                    val maxRead = minOf((buffer.size - leftoverCount).toLong(), remainingBytes).toInt()
                    val bytesRead = input.read(buffer, leftoverCount, maxRead)
                    if (bytesRead <= 0) break
                    remainingBytes -= bytesRead

                    val totalAvailable = leftoverCount + bytesRead
                    val completeFrames = totalAvailable / bytesPerFrame
                    val consumedBytes = completeFrames * bytesPerFrame

                    var bytePos = 0
                    for (f in 0 until completeFrames) {
                        val bucket = ((frameIndex * bucketCount) / totalFrames).toInt()
                            .coerceIn(0, bucketCount - 1)
                        var sumAbs = 0.0
                        for (ch in 0 until channels) {
                            val lo = buffer[bytePos].toInt() and 0xFF
                            val hi = buffer[bytePos + 1].toInt()
                            val sample = (hi shl 8) or lo
                            sumAbs += abs(sample) / 32768.0
                            bytePos += 2
                        }
                        val mono = (sumAbs / channels).coerceIn(0.0, 1.0)
                        sumSq[bucket] += mono * mono
                        if (mono > peak[bucket]) peak[bucket] = mono
                        counts[bucket]++
                        frameIndex++
                    }

                    leftoverCount = totalAvailable - consumedBytes
                    if (leftoverCount > 0) {
                        System.arraycopy(buffer, consumedBytes, buffer, 0, leftoverCount)
                    }
                }

                if (frameIndex <= 0L) return null
                finalizeBuckets(sumSq, peak, counts, bucketCount)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 压缩音频（MP3/M4A/AAC 等）流式解码波形提取：
     * 使用 `MediaExtractor` + `MediaCodec` 直接将解码出的 PCM16 统计进分桶，不落盘临时 WAV。
     */
    fun extractCompressedAmplitudes(
        file: File,
        bucketCount: Int = DEFAULT_BUCKET_COUNT
    ): FloatArray? {
        if (bucketCount <= 0) return null
        if (!file.exists() || !file.isFile || !file.canRead() || file.length() <= 0L) return null

        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        return try {
            extractor = MediaExtractor()
            extractor.setDataSource(file.absolutePath)

            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/", ignoreCase = true)) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return null

            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val durationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                audioFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
            } else {
                0L
            }
            var channels = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, MAX_SUPPORTED_CHANNELS)
            } else {
                1
            }
            var sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
            } else {
                44_100
            }
            var pcmEncoding = if (audioFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                audioFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }

            extractor.selectTrack(audioTrackIndex)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val useDirectBuckets = durationUs > 0L
            val sumSq = DoubleArray(bucketCount)
            val peak = DoubleArray(bucketCount)
            val counts = LongArray(bucketCount)
            val fallbackChunks = if (useDirectBuckets) null else ArrayList<Float>(128)

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleIterations = 0
            var totalDecodedFrames = 0L

            while (!outputDone && idleIterations < MAX_DECODE_IDLE_ITERATIONS) {
                var progressed = false

                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(DECODE_TIMEOUT_US)
                    if (inIndex >= 0) {
                        progressed = true
                        val inBuf = codec.getInputBuffer(inIndex)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIndex, 0, sampleSize, ptsUs, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, DECODE_TIMEOUT_US)
                when {
                    outIndex >= 0 -> {
                        progressed = true
                        val outBuf = codec.getOutputBuffer(outIndex)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            val startPos = bufferInfo.offset
                            val availableBytes = minOf(
                                bufferInfo.size,
                                (outBuf.limit() - startPos).coerceAtLeast(0)
                            )
                            val bytesPerSample = bytesPerSampleForPcmEncoding(pcmEncoding)
                            val bytesPerFrame = channels * bytesPerSample
                            val frameCount = if (bytesPerFrame > 0) availableBytes / bytesPerFrame else 0
                            if (frameCount > 0) {
                                totalDecodedFrames += frameCount
                                if (useDirectBuckets) {
                                    val basePtsUs = bufferInfo.presentationTimeUs.coerceAtLeast(0L)
                                    for (f in 0 until frameCount) {
                                        val frameUs = basePtsUs + (f.toLong() * 1_000_000L) / sampleRate
                                        val bucket = ((frameUs * bucketCount) / durationUs).toInt()
                                            .coerceIn(0, bucketCount - 1)
                                        val frameOffset = startPos + f * bytesPerFrame
                                        var sumAbs = 0.0
                                        for (ch in 0 until channels) {
                                            sumAbs += readNormalizedPcmSampleAbs(
                                                buffer = outBuf,
                                                byteOffset = frameOffset + ch * bytesPerSample,
                                                pcmEncoding = pcmEncoding
                                            )
                                        }
                                        val mono = (sumAbs / channels).coerceIn(0.0, 1.0)
                                        sumSq[bucket] += mono * mono
                                        if (mono > peak[bucket]) peak[bucket] = mono
                                        counts[bucket]++
                                    }
                                } else if (fallbackChunks != null && fallbackChunks.size < MAX_UNKNOWN_DURATION_CHUNKS) {
                                    var chunkSumSq = 0.0
                                    var chunkPeak = 0.0
                                    for (f in 0 until frameCount) {
                                        val frameOffset = startPos + f * bytesPerFrame
                                        var sumAbs = 0.0
                                        for (ch in 0 until channels) {
                                            sumAbs += readNormalizedPcmSampleAbs(
                                                buffer = outBuf,
                                                byteOffset = frameOffset + ch * bytesPerSample,
                                                pcmEncoding = pcmEncoding
                                            )
                                        }
                                        val mono = (sumAbs / channels).coerceIn(0.0, 1.0)
                                        chunkSumSq += mono * mono
                                        if (mono > chunkPeak) chunkPeak = mono
                                    }
                                    val rms = sqrt(chunkSumSq / frameCount.toDouble())
                                    fallbackChunks += ((0.5 * rms + 0.5 * chunkPeak).toFloat()).coerceIn(0f, 1f)
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }

                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                .coerceIn(1, MAX_SUPPORTED_CHANNELS)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                }

                if (progressed) {
                    idleIterations = 0
                } else {
                    idleIterations++
                }
            }

            if (totalDecodedFrames <= 0L) return null
            if (useDirectBuckets) {
                finalizeBuckets(sumSq, peak, counts, bucketCount)
            } else {
                val raw = fallbackChunks?.toFloatArray() ?: return null
                if (raw.isEmpty()) null else sliceAmplitudesForRange(raw, 0f, 1f, bucketCount)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }

    /**
     * 按 `[startRatio, endRatio]` 比例区间重采样振幅数组至指定桶数（输出值严格落在 `0f..1f`）。
     */
    fun sliceAmplitudesForRange(
        amplitudes: FloatArray,
        startRatio: Float,
        endRatio: Float,
        targetBuckets: Int = DEFAULT_BUCKET_COUNT
    ): FloatArray {
        if (targetBuckets <= 0) return FloatArray(0)
        if (amplitudes.isEmpty()) return FloatArray(targetBuckets)

        val safeStart = startRatio.coerceIn(0f, 1f)
        val safeEnd = endRatio.coerceIn(0f, 1f)
        val effectiveEnd = if (safeEnd <= safeStart) safeStart else safeEnd
        val n = amplitudes.size
        val result = FloatArray(targetBuckets)

        if (n == 1) {
            val v = amplitudes[0].coerceIn(0f, 1f)
            result.fill(v)
            return result
        }

        val span = effectiveEnd - safeStart
        for (i in 0 until targetBuckets) {
            val r0 = safeStart + span * (i.toFloat() / targetBuckets.toFloat())
            val r1 = safeStart + span * ((i + 1).toFloat() / targetBuckets.toFloat())
            val f0 = r0 * (n - 1)
            val f1 = r1 * (n - 1)
            val idx0 = floor(f0).toInt().coerceIn(0, n - 1)
            val idx1 = floor(f1).toInt().coerceIn(idx0, n - 1)

            val value = if (idx1 <= idx0) {
                val frac = (f0 - idx0).coerceIn(0f, 1f)
                val nextIdx = (idx0 + 1).coerceAtMost(n - 1)
                val a = amplitudes[idx0].coerceIn(0f, 1f)
                val b = amplitudes[nextIdx].coerceIn(0f, 1f)
                a + (b - a) * frac
            } else {
                var sum = 0f
                var maxVal = 0f
                var count = 0
                for (j in idx0..idx1) {
                    val v = amplitudes[j].coerceIn(0f, 1f)
                    sum += v
                    if (v > maxVal) maxVal = v
                    count++
                }
                val avg = if (count > 0) sum / count else 0f
                0.5f * avg + 0.5f * maxVal
            }
            result[i] = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        }
        return result
    }

    internal fun clearCache() {
        synchronized(cacheLock) {
            lruCache.clear()
        }
    }

    internal fun cacheSize(): Int = synchronized(cacheLock) { lruCache.size }

    internal fun bytesPerSampleForPcmEncoding(pcmEncoding: Int): Int = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> 4
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_16BIT -> 2
        else -> 2
    }

    internal fun readNormalizedPcmSampleAbs(
        buffer: ByteBuffer,
        byteOffset: Int,
        pcmEncoding: Int
    ): Double = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> {
            val sample = buffer.getFloat(byteOffset)
            if (sample.isFinite()) abs(sample.toDouble()).coerceIn(0.0, 1.0) else 0.0
        }
        AudioFormat.ENCODING_PCM_8BIT -> {
            val unsigned = buffer.get(byteOffset).toInt() and 0xFF
            (abs(unsigned - 128) / 128.0).coerceIn(0.0, 1.0)
        }
        else -> {
            val sample = buffer.getShort(byteOffset).toInt()
            (abs(sample) / 32768.0).coerceIn(0.0, 1.0)
        }
    }

    private fun finalizeBuckets(
        sumSq: DoubleArray,
        peak: DoubleArray,
        counts: LongArray,
        bucketCount: Int
    ): FloatArray {
        val result = FloatArray(bucketCount)
        for (i in 0 until bucketCount) {
            val count = counts[i]
            if (count <= 0L) {
                result[i] = 0f
            } else {
                val rms = sqrt(sumSq[i] / count.toDouble())
                val combined = (0.5 * rms + 0.5 * peak[i]).toFloat()
                result[i] = if (combined.isFinite()) combined.coerceIn(0f, 1f) else 0f
            }
        }
        return result
    }

    private fun readFully(input: InputStream, dest: ByteArray, offset: Int, length: Int): Boolean {
        var total = 0
        while (total < length) {
            val read = input.read(dest, offset + total, length - total)
            if (read <= 0) return false
            total += read
        }
        return true
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long): Boolean {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) return false
                remaining -= 1L
            }
        }
        return true
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, expected: String): Boolean {
        if (offset + expected.length > bytes.size) return false
        for (i in expected.indices) {
            if ((bytes[offset + i].toInt() and 0xFF) != expected[i].code) return false
        }
        return true
    }

    private fun readLeUInt16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readLeInt32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
