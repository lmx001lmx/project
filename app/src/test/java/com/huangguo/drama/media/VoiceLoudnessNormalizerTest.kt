package com.huangguo.drama.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class VoiceLoudnessNormalizerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun normalizeQuietSineWavBoostsRmsWithoutClippingAndPreservesValidWavHeader() {
        val sampleRate = 16_000
        val channels = 1
        val samples = generateSineSamples(sampleRate = sampleRate, durationMs = 400, amplitude = 2_000)
        val inputWav = tempFolder.newFile("quiet_voice.wav")
        val outputWav = File(tempFolder.root, "quiet_voice_norm.wav")
        writePcm16Wav(inputWav, sampleRate, channels, samples)

        val inputRms = computeRms(samples)
        val result = WavLoudnessNormalizer.normalizeWavRms(inputWav, outputWav)

        assertEquals(outputWav.canonicalPath, result.canonicalPath)
        assertTrue(outputWav.exists() && outputWav.length() == inputWav.length())

        val parsed = readPcm16Wav(outputWav)
        assertEquals(sampleRate, parsed.sampleRate)
        assertEquals(channels, parsed.channels)
        assertEquals(16, parsed.bitsPerSample)
        assertEquals(samples.size, parsed.samples.size)

        val outputRms = computeRms(parsed.samples)
        // 2000 振幅正弦波 RMS ≈ -27.3 dBFS，归一化至 -16 dBFS 会触发上限 3.0x 增益
        assertTrue("Expected output RMS ($outputRms) > 2.5 * input RMS ($inputRms)", outputRms > inputRms * 2.5)
        assertTrue("Expected output RMS ($outputRms) <= 3.05 * input RMS ($inputRms)", outputRms <= inputRms * 3.05)

        val maxPeak = parsed.samples.maxOf { abs(it.toInt()) }
        assertTrue("Peak $maxPeak should not clip", maxPeak <= 32767)
    }

    @Test
    fun normalizeVeryQuietSineWavClampsGainAtMax3x() {
        val sampleRate = 16_000
        val samples = generateSineSamples(sampleRate = sampleRate, durationMs = 300, amplitude = 600)
        val inputWav = tempFolder.newFile("very_quiet.wav")
        val outputWav = File(tempFolder.root, "very_quiet_norm.wav")
        writePcm16Wav(inputWav, sampleRate, 1, samples)

        val result = WavLoudnessNormalizer.normalizeWavRms(inputWav, outputWav)
        assertEquals(outputWav.canonicalPath, result.canonicalPath)

        val outSamples = readPcm16Wav(outputWav).samples
        val ratio = computeRms(outSamples) / computeRms(samples)
        assertEquals(3.0, ratio, 0.05)
    }

    @Test
    fun softLimitSampleKeepsLinearRegionExactAndCompressesPeaksSafely() {
        // 低于膝点 (0.85 * 32767 ≈ 27851.95) 保持线性透传
        assertEquals(0, softLimitSample(0f))
        assertEquals(12_345, softLimitSample(12_345f))
        assertEquals(-12_345, softLimitSample(-12_345f))
        assertEquals(27_800, softLimitSample(27_800f))

        // 超过膝点的极端峰值经 tanh 压缩后严格落在 [-32767, 32767]
        val atFullScale = softLimitSample(32_767f)
        assertTrue("Expected soft compression below 32767, got $atFullScale", atFullScale in 27_852 until 32_767)

        val overPositive = softLimitSample(80_000f)
        val overNegative = softLimitSample(-80_000f)
        assertTrue("Positive peak $overPositive out of bounds", overPositive in 27_852..32_767)
        assertTrue("Negative peak $overNegative out of bounds", overNegative in -32_767..-27_852)
        assertEquals(32_767, softLimitSample(Float.POSITIVE_INFINITY))
        assertEquals(-32_767, softLimitSample(Float.NEGATIVE_INFINITY))
        assertEquals(0, softLimitSample(Float.NaN))
    }

    @Test
    fun normalizeLoudWavAppliesSoftLimiterWithinSafePcmBounds() {
        val sampleRate = 16_000
        val samples = generateSineSamples(sampleRate = sampleRate, durationMs = 300, amplitude = 31_500)
        val inputWav = tempFolder.newFile("loud_voice.wav")
        val outputWav = File(tempFolder.root, "loud_voice_norm.wav")
        writePcm16Wav(inputWav, sampleRate, 1, samples)

        // 目标设高至 -3 dBFS，迫使采样乘以增益后超过 32767，验证软限幅安全兜底
        val result = WavLoudnessNormalizer.normalizeWavRms(inputWav, outputWav, targetRmsDbfs = -3f)
        assertEquals(outputWav.canonicalPath, result.canonicalPath)

        val parsed = readPcm16Wav(outputWav)
        assertEquals(samples.size, parsed.samples.size)
        for (sample in parsed.samples) {
            assertTrue("Sample $sample exceeds safe range [-32767, 32767]", sample.toInt() in -32767..32767)
        }
    }

    @Test
    fun normalizeSilentAndInvalidFilesPassThroughSafely() {
        // 1. 全静音 WAV
        val silentSamples = ShortArray(1600) { 0 }
        val silentWav = tempFolder.newFile("silent.wav")
        val silentOut = File(tempFolder.root, "silent_out.wav")
        writePcm16Wav(silentWav, 16_000, 1, silentSamples)
        assertSame(silentWav, WavLoudnessNormalizer.normalizeWavRms(silentWav, silentOut))

        // 2. 非 WAV 文件
        val nonWav = tempFolder.newFile("not_a_wav.mp3").apply {
            writeBytes("ID3\u0003\u0000\u0000not_a_real_wav_payload_12345678901234567890".toByteArray())
        }
        val nonWavOut = File(tempFolder.root, "not_a_wav_out.wav")
        assertSame(nonWav, WavLoudnessNormalizer.normalizeWavRms(nonWav, nonWavOut))

        // 3. 过短损坏文件
        val tinyFile = tempFolder.newFile("tiny.wav").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val tinyOut = File(tempFolder.root, "tiny_out.wav")
        assertSame(tinyFile, WavLoudnessNormalizer.normalizeWavRms(tinyFile, tinyOut))

        // 4. 不存在的文件
        val missing = File(tempFolder.root, "missing.wav")
        val missingOut = File(tempFolder.root, "missing_out.wav")
        assertSame(missing, WavLoudnessNormalizer.normalizeWavRms(missing, missingOut))
    }

    @Test
    fun normalizeWavWithExtendedJunkAndTrailingListChunksPreservesMetadata() {
        val sampleRate = 16_000
        val samples = generateSineSamples(sampleRate = sampleRate, durationMs = 200, amplitude = 2_500)
        val junkPayload = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66) // 6 bytes (even)
        val trailingListPayload = "INFOtest".toByteArray(Charsets.US_ASCII)

        val inputWav = tempFolder.newFile("extended_header.wav")
        val outputWav = File(tempFolder.root, "extended_header_norm.wav")

        val dataBytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            samples.forEach { putShort(it) }
        }.array()
        val riffPayloadSize = 4 + (8 + junkPayload.size) + (8 + 16) + (8 + dataBytes.size) + (8 + trailingListPayload.size)

        val fullBytes = ByteBuffer.allocate(8 + riffPayloadSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffPayloadSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("JUNK".toByteArray(Charsets.US_ASCII))
            putInt(junkPayload.size)
            put(junkPayload)
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(1) // mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.size)
            put(dataBytes)
            put("LIST".toByteArray(Charsets.US_ASCII))
            putInt(trailingListPayload.size)
            put(trailingListPayload)
        }.array()
        inputWav.writeBytes(fullBytes)

        val result = WavLoudnessNormalizer.normalizeWavRms(inputWav, outputWav)
        assertEquals(outputWav.canonicalPath, result.canonicalPath)

        val outBytes = outputWav.readBytes()
        assertEquals(fullBytes.size, outBytes.size)
        // 验证 data 之前的所有扩展头原样保留
        val dataHeaderPos = 12 + (8 + junkPayload.size) + (8 + 16)
        assertArrayEquals(
            fullBytes.copyOfRange(0, dataHeaderPos + 8),
            outBytes.copyOfRange(0, dataHeaderPos + 8)
        )
        // 验证 data 之后的 trailing LIST chunk 原样保留
        val trailingPos = dataHeaderPos + 8 + dataBytes.size
        assertArrayEquals(
            fullBytes.copyOfRange(trailingPos, fullBytes.size),
            outBytes.copyOfRange(trailingPos, outBytes.size)
        )
    }

    private data class ParsedWav(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val samples: ShortArray
    )

    private fun generateSineSamples(sampleRate: Int, durationMs: Int, amplitude: Int): ShortArray {
        val count = (sampleRate * durationMs) / 1000
        return ShortArray(count) { i ->
            val angle = 2.0 * PI * 440.0 * i / sampleRate
            (sin(angle) * amplitude).roundToInt().toShort()
        }
    }

    private fun computeRms(samples: ShortArray): Double {
        var sum = 0.0
        for (s in samples) {
            val norm = s / 32768.0
            sum += norm * norm
        }
        return sqrt(sum / samples.size)
    }

    private fun writePcm16Wav(file: File, sampleRate: Int, channels: Int, samples: ShortArray) {
        val dataSize = samples.size * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * 2)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
            samples.forEach { putShort(it) }
        }
        file.writeBytes(buf.array())
    }

    private fun readPcm16Wav(file: File): ParsedWav {
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        val channels = buf.getShort(22).toInt() and 0xFFFF
        val sampleRate = buf.getInt(24)
        val bitsPerSample = buf.getShort(34).toInt() and 0xFFFF
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        val dataSize = buf.getInt(40)
        val sampleCount = dataSize / 2
        val samples = ShortArray(sampleCount) { i ->
            buf.getShort(44 + i * 2)
        }
        return ParsedWav(sampleRate, channels, bitsPerSample, samples)
    }
}
