package com.huangguo.drama.media

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

enum class SfxCueType(val id: String, val label: String) {
    NONE("none", "无音效"),
    SLAP("slap", "耳光脆响"),
    SHATTER("shatter", "碎裂冲击"),
    HEARTBEAT("heartbeat", "紧张心跳"),
    REVERSAL_BOOM("boom", "反转重低音"),
    WHOOSH("whoosh", "转场呼啸");

    companion object {
        fun fromId(id: String): SfxCueType =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) } ?: NONE
    }
}

enum class ShotTransitionType(val id: String, val label: String) {
    CUT("cut", "硬切"),
    FLASH_WHITE("flash_white", "闪白冲击"),
    FADE_BLACK("fade_black", "黑场淡入");

    companion object {
        fun fromId(id: String): ShotTransitionType =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) } ?: CUT
    }
}

object BuiltInSfxSynthesizer {

    private const val SAMPLE_RATE = 16_000
    private const val CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16
    private const val BLOCK_ALIGN = CHANNELS * (BITS_PER_SAMPLE / 8)
    private const val BYTE_RATE = SAMPLE_RATE * BLOCK_ALIGN
    private const val WAV_HEADER_SIZE = 44
    private const val MAX_SUPPORTED_SAMPLE_RATE = 384_000
    private const val TWO_PI = 2.0 * PI

    private val SLAP_KEYWORDS = listOf("耳光", "巴掌", "打脸", "扇")
    private val SHATTER_KEYWORDS = listOf("碎", "炸", "摔", "撞", "崩裂")
    private val HEARTBEAT_KEYWORDS = listOf("心跳", "窒息", "逼近", "紧张", "颤抖")
    private val REVERSAL_KEYWORDS = listOf("反转", "真相", "不可能", "竟然", "跪下", "身份")
    private val WHOOSH_KEYWORDS = listOf("闪回", "切换", "疾驰", "呼啸", "转场")

    fun inferSfxCue(visualPrompt: String, dialogue: String): SfxCueType {
        val text = "$visualPrompt $dialogue".trim()
        if (text.isEmpty()) return SfxCueType.NONE

        return when {
            SLAP_KEYWORDS.any { text.contains(it) } -> SfxCueType.SLAP
            SHATTER_KEYWORDS.any { text.contains(it) } -> SfxCueType.SHATTER
            HEARTBEAT_KEYWORDS.any { text.contains(it) } -> SfxCueType.HEARTBEAT
            REVERSAL_KEYWORDS.any { text.contains(it) } -> SfxCueType.REVERSAL_BOOM
            WHOOSH_KEYWORDS.any { text.contains(it) } -> SfxCueType.WHOOSH
            else -> SfxCueType.NONE
        }
    }

    fun generateSfxWav(cue: SfxCueType, outputFile: File): File? {
        if (cue == SfxCueType.NONE) return null
        validateOutputFile(outputFile)

        val samples = when (cue) {
            SfxCueType.SLAP -> synthesizeSlap()
            SfxCueType.SHATTER -> synthesizeSfxShatter()
            SfxCueType.HEARTBEAT -> synthesizeHeartbeat()
            SfxCueType.REVERSAL_BOOM -> synthesizeReversalBoom()
            SfxCueType.WHOOSH -> synthesizeWhoosh()
            SfxCueType.NONE -> return null
        }

        writePcm16WavAtomic(samples, outputFile)
        return outputFile
    }

    fun mixSfxIntoWav(
        baseWav: File,
        sfxWav: File,
        outputFile: File,
        sfxGain: Float = 0.85f
    ): File {
        validateOutputFile(outputFile)

        if (!baseWav.exists() || !baseWav.isFile || !baseWav.canRead()) {
            throw IllegalArgumentException("Base WAV file is not readable: ${baseWav.absolutePath}")
        }

        val baseBytes = baseWav.readBytes()
        val baseHeader = parseStandardPcm16Header(baseBytes)
        val sfxBytes = if (sfxWav.exists() && sfxWav.isFile && sfxWav.canRead()) {
            sfxWav.readBytes()
        } else {
            null
        }
        val sfxHeader = sfxBytes?.let { parseStandardPcm16Header(it) }

        if (baseHeader == null || sfxBytes == null || sfxHeader == null) {
            copyBytesAtomic(baseBytes, outputFile)
            return outputFile
        }

        val mixedBytes = baseBytes.copyOf()
        val gain = if (sfxGain.isNaN()) 0.0 else sfxGain.coerceIn(0f, 2.0f).toDouble()
        val baseFrameCount = baseHeader.dataSize / (baseHeader.channels * 2)
        val sfxFrameCount = sfxHeader.dataSize / (sfxHeader.channels * 2)

        if (baseFrameCount > 0 && sfxFrameCount > 0 && gain > 0.0) {
            val basePcm = ByteBuffer.wrap(mixedBytes, WAV_HEADER_SIZE, baseHeader.dataSize)
                .slice()
                .order(ByteOrder.LITTLE_ENDIAN)
            val sfxPcm = ByteBuffer.wrap(sfxBytes, WAV_HEADER_SIZE, sfxHeader.dataSize)
                .slice()
                .order(ByteOrder.LITTLE_ENDIAN)

            val rateRatio = sfxHeader.sampleRate.toDouble() / baseHeader.sampleRate.toDouble()
            val mappedSfxFrames = (sfxFrameCount.toDouble() / rateRatio)
                .toLong()
                .coerceIn(1L, baseFrameCount.toLong())
            val mixFrames = mappedSfxFrames.toInt()

            for (frame in 0 until mixFrames) {
                val sfxFrameIdx = (frame * rateRatio).toLong()
                    .coerceIn(0L, (sfxFrameCount - 1).toLong())
                    .toInt()
                val sfxByteOffset = sfxFrameIdx * sfxHeader.channels * 2
                val sfxSample = sfxPcm.getShort(sfxByteOffset).toInt()
                val scaledSfx = (sfxSample * gain).roundToInt()

                for (ch in 0 until baseHeader.channels) {
                    val baseByteOffset = (frame * baseHeader.channels + ch) * 2
                    val baseSample = basePcm.getShort(baseByteOffset).toInt()
                    val clamped = (baseSample + scaledSfx)
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    basePcm.putShort(baseByteOffset, clamped.toShort())
                }
            }
        }

        copyBytesAtomic(mixedBytes, outputFile)
        return outputFile
    }

    private data class WavPcm16Header(
        val channels: Int,
        val sampleRate: Int,
        val dataSize: Int
    )

    private fun parseStandardPcm16Header(bytes: ByteArray): WavPcm16Header? {
        if (bytes.size < WAV_HEADER_SIZE) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        if (String(bytes, 12, 4, Charsets.US_ASCII) != "fmt ") return null
        if (String(bytes, 36, 4, Charsets.US_ASCII) != "data") return null

        val buf = ByteBuffer.wrap(bytes, 0, WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val fmtChunkSize = buf.getInt(16)
        val audioFormat = buf.getShort(20).toInt() and 0xFFFF
        val channels = buf.getShort(22).toInt() and 0xFFFF
        val sampleRate = buf.getInt(24)
        val bitsPerSample = buf.getShort(34).toInt() and 0xFFFF
        val declaredDataSize = buf.getInt(40)

        if (fmtChunkSize != 16 || audioFormat != 1 || bitsPerSample != 16) return null
        if (channels !in 1..2 || sampleRate !in 1..MAX_SUPPORTED_SAMPLE_RATE) return null

        val availableDataSize = (bytes.size - WAV_HEADER_SIZE).coerceAtLeast(0)
        val frameBytes = channels * 2
        val safeDataSize = minOf(declaredDataSize.coerceAtLeast(0), availableDataSize)
        val alignedDataSize = safeDataSize - (safeDataSize % frameBytes)
        return WavPcm16Header(channels = channels, sampleRate = sampleRate, dataSize = alignedDataSize)
    }

    /**
     * SLAP (~480ms): Sharp high-passed noise transient + crisp mid-high crack + brief palm thump.
     */
    private fun synthesizeSlap(): ShortArray {
        val durationMs = 480
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0x51A9_0001L)
        val out = ShortArray(totalSamples)
        var prevNoise = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val white = rng.nextDouble(-1.0, 1.0)
            // First-order high-pass emphasis for crisp slap transient
            val highPassedNoise = white - 0.72 * prevNoise
            prevNoise = white

            val attack = (t / 0.0025).coerceAtMost(1.0)
            val snapEnv = attack * exp(-t * 34.0)
            val bodyEnv = attack * exp(-t * 20.0)
            val tailEnv = exp(-t * 9.5)

            val crack = highPassedNoise * snapEnv * 1.15
            val midResonance = (0.55 * sin(TWO_PI * 1150.0 * t) + 0.35 * sin(TWO_PI * 2450.0 * t)) * bodyEnv
            val palmThump = sin(TWO_PI * 185.0 * t) * exp(-t * 42.0) * 0.45
            val roomSlapback = if (t > 0.045) {
                highPassedNoise * exp(-(t - 0.045) * 18.0) * 0.22
            } else {
                0.0
            }

            val raw = (crack + midResonance * 0.65 + palmThump + roomSlapback) * tailEnv
            out[i] = floatToPcm16(tanh(raw * 1.15) * 0.92 * edgeFade(i, totalSamples, fadeOutSamples = 160))
        }
        return out
    }

    /**
     * SHATTER (~760ms): Initial impact burst + scattered high-frequency metallic/glass shard pings.
     */
    private fun synthesizeSfxShatter(): ShortArray {
        val durationMs = 760
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0x54A7_7E20L)
        val out = ShortArray(totalSamples)

        // Pre-generate 14 discrete high-frequency shard bursts across the first 520ms
        val shardCount = 14
        val shardStartSec = DoubleArray(shardCount) { idx ->
            if (idx == 0) 0.0 else 0.015 + idx * 0.036 + rng.nextDouble(0.0, 0.014)
        }
        val shardFreqHz = DoubleArray(shardCount) {
            rng.nextDouble(2_600.0, 6_600.0)
        }
        val shardDecay = DoubleArray(shardCount) {
            rng.nextDouble(22.0, 48.0)
        }
        val shardAmp = DoubleArray(shardCount) { idx ->
            if (idx < 3) 0.55 else rng.nextDouble(0.18, 0.42)
        }

        var prevWhite = 0.0
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val white = rng.nextDouble(-1.0, 1.0)
            val hpNoise = white - 0.85 * prevWhite
            prevWhite = white

            val impactNoise = hpNoise * exp(-t * 24.0) * 0.95
            val impactLow = sin(TWO_PI * 140.0 * t) * exp(-t * 30.0) * 0.35

            var shards = 0.0
            for (s in 0 until shardCount) {
                val dt = t - shardStartSec[s]
                if (dt >= 0.0 && dt < 0.22) {
                    val env = exp(-dt * shardDecay[s])
                    val ping = sin(TWO_PI * shardFreqHz[s] * dt) +
                        0.4 * sin(TWO_PI * shardFreqHz[s] * 1.47 * dt)
                    shards += (ping * 0.55 + hpNoise * 0.35) * env * shardAmp[s]
                }
            }

            val raw = impactNoise + impactLow + shards * 0.65
            out[i] = floatToPcm16(tanh(raw * 1.05) * 0.90 * edgeFade(i, totalSamples, fadeOutSamples = 240))
        }
        return out
    }

    /**
     * HEARTBEAT (~1050ms): Double-pulse ~55Hz sub-bass lub-dub cardiac thump for high suspense.
     */
    private fun synthesizeHeartbeat(): ShortArray {
        val durationMs = 1050
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(totalSamples)

        // Primary lub-dub pair + secondary fainter echo pulse
        val pulseStarts = doubleArrayOf(0.03, 0.27, 0.68, 0.89)
        val pulseBaseHz = doubleArrayOf(58.0, 64.0, 54.0, 60.0)
        val pulseEndHz = doubleArrayOf(42.0, 48.0, 40.0, 46.0)
        val pulseAmp = doubleArrayOf(1.00, 0.72, 0.68, 0.46)
        val pulseDecay = doubleArrayOf(15.0, 20.0, 16.0, 22.0)

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            var sample = 0.0
            for (p in pulseStarts.indices) {
                val dt = t - pulseStarts[p]
                if (dt >= 0.0 && dt < 0.24) {
                    val attack = (dt / 0.012).coerceAtMost(1.0)
                    val env = attack * exp(-dt * pulseDecay[p])
                    val freq = pulseEndHz[p] + (pulseBaseHz[p] - pulseEndHz[p]) * exp(-dt * 18.0)
                    val fundamental = sin(TWO_PI * freq * dt)
                    val secondHarmonic = 0.28 * sin(TWO_PI * freq * 2.0 * dt)
                    sample += (fundamental + secondHarmonic) * env * pulseAmp[p]
                }
            }
            out[i] = floatToPcm16(tanh(sample * 1.1) * 0.90 * edgeFade(i, totalSamples, fadeOutSamples = 240))
        }
        return out
    }

    /**
     * REVERSAL_BOOM (~960ms): Dramatic sub-drop pitch glide 95Hz -> 35Hz with transient punch.
     */
    private fun synthesizeReversalBoom(): ShortArray {
        val durationMs = 960
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0xB00D_1234L)
        val out = ShortArray(totalSamples)

        var phase = 0.0
        var subPhase = 0.0
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val progress = i.toDouble() / totalSamples.toDouble()

            // Exponential pitch glide from 95Hz down to 35Hz using phase accumulation
            val instFreq = 35.0 + 60.0 * exp(-t * 4.8)
            phase += TWO_PI * instFreq / SAMPLE_RATE.toDouble()
            subPhase += TWO_PI * (instFreq * 2.0) / SAMPLE_RATE.toDouble()

            val attack = (t / 0.008).coerceAtMost(1.0)
            val boomEnv = attack * exp(-t * 2.9)
            val punchNoise = rng.nextDouble(-1.0, 1.0) * exp(-t * 45.0) * 0.55

            val subBody = sin(phase) * 0.90 + 0.30 * sin(subPhase) * exp(-t * 5.5)
            val tailFade = (1.0 - progress.pow(3.0)).coerceAtLeast(0.0)
            val raw = (subBody * boomEnv + punchNoise) * tailFade
            out[i] = floatToPcm16(tanh(raw * 1.25) * 0.92 * edgeFade(i, totalSamples, fadeOutSamples = 320))
        }
        return out
    }

    /**
     * WHOOSH (~640ms): Frequency-swept bandpass filtered noise with smooth bell-shaped air swell.
     */
    private fun synthesizeWhoosh(): ShortArray {
        val durationMs = 640
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0xF005_4321L)
        val out = ShortArray(totalSamples)

        // State-variable bandpass filter state
        var low = 0.0
        var band = 0.0
        var airPhase = 0.0

        for (i in 0 until totalSamples) {
            val progress = i.toDouble() / totalSamples.toDouble()
            val bell = sin(PI * progress)
            val swell = bell.pow(1.4)

            // Sweep center frequency 320Hz -> 3000Hz -> 420Hz
            val centerHz = 320.0 + 2_680.0 * bell.pow(1.6)
            val f = (2.0 * sin(PI * centerHz / SAMPLE_RATE.toDouble())).coerceIn(0.02, 1.15)
            val qDamp = 0.42

            val noise = rng.nextDouble(-1.0, 1.0)
            val high = noise - low - qDamp * band
            band += f * high
            low += f * band

            airPhase += TWO_PI * (centerHz * 0.35) / SAMPLE_RATE.toDouble()
            val airTone = sin(airPhase) * 0.14 * swell

            val raw = (band * 1.45 * swell) + airTone
            out[i] = floatToPcm16(tanh(raw * 1.1) * 0.88 * edgeFade(i, totalSamples, fadeOutSamples = 200))
        }
        return out
    }

    private fun edgeFade(index: Int, totalSamples: Int, fadeOutSamples: Int): Double {
        val remaining = totalSamples - 1 - index
        return if (fadeOutSamples > 0 && remaining < fadeOutSamples) {
            (remaining.toDouble() / fadeOutSamples.toDouble()).coerceIn(0.0, 1.0)
        } else {
            1.0
        }
    }

    private fun floatToPcm16(normalized: Double): Short {
        if (normalized.isNaN()) return 0
        if (normalized.isInfinite()) return if (normalized > 0.0) Short.MAX_VALUE else Short.MIN_VALUE
        return (normalized * Short.MAX_VALUE.toDouble())
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }

    private fun validateOutputFile(outputFile: File) {
        require(outputFile.name.isNotBlank()) { "Output file name must not be blank" }
        require(!outputFile.exists() || !outputFile.isDirectory) {
            "Output path must not be a directory: ${outputFile.path}"
        }
        val parent = outputFile.parentFile
        require(parent == null || !parent.exists() || parent.isDirectory) {
            "Output parent path is not a directory: ${parent?.path}"
        }
    }

    private fun writePcm16WavAtomic(samples: ShortArray, outputFile: File) {
        val dataSize = samples.size * BLOCK_ALIGN
        val riffChunkSize = 36 + dataSize

        val parentDir = outputFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw IOException("Failed to create output directory: ${parentDir.path}")
        }
        val tmpFile = File(
            parentDir ?: File("."),
            ".${outputFile.name}.${System.nanoTime()}.tmp"
        )

        val header = ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(CHANNELS.toShort())
            putInt(SAMPLE_RATE)
            putInt(BYTE_RATE)
            putShort(BLOCK_ALIGN.toShort())
            putShort(BITS_PER_SAMPLE.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 8_192).use { out ->
                out.write(header)
                val chunk = ByteArray(4096)
                var pos = 0
                for (sample in samples) {
                    val v = sample.toInt()
                    chunk[pos++] = (v and 0xFF).toByte()
                    chunk[pos++] = ((v ushr 8) and 0xFF).toByte()
                    if (pos == chunk.size) {
                        out.write(chunk, 0, pos)
                        pos = 0
                    }
                }
                if (pos > 0) {
                    out.write(chunk, 0, pos)
                }
                out.flush()
            }
            replaceAtomically(tmpFile, outputFile)
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun copyBytesAtomic(bytes: ByteArray, outputFile: File) {
        val parentDir = outputFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw IOException("Failed to create output directory: ${parentDir.path}")
        }
        val tmpFile = File(
            parentDir ?: File("."),
            ".${outputFile.name}.${System.nanoTime()}.tmp"
        )
        try {
            FileOutputStream(tmpFile).use { out ->
                out.write(bytes)
                out.flush()
            }
            replaceAtomically(tmpFile, outputFile)
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun replaceAtomically(tmpFile: File, outputFile: File) {
        try {
            Files.move(
                tmpFile.toPath(),
                outputFile.toPath(),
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
                tmpFile.toPath(),
                outputFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            return
        } catch (_: IOException) {
            // 回退到传统文件重命名 / 拷贝
        }

        if (!tmpFile.renameTo(outputFile)) {
            tmpFile.copyTo(outputFile, overwrite = true)
            runCatching { tmpFile.delete() }
        }
    }
}
