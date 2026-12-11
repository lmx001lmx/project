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
    WHOOSH("whoosh", "转场呼啸"),
    RAIN_AMBIENT("rain", "雨夜环境声"),
    THUNDER_RUMBLE("thunder", "远方闷雷"),
    SWORD_CLASH("sword", "拔剑金铁"),
    FOOTSTEPS("footsteps", "脚步声"),
    DOOR_CREAK("door", "推门声"),
    WIND_HOWL("wind", "夜风呼啸");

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
    private val RAIN_KEYWORDS = listOf("雨夜", "暴雨", "大雨", "下雨", "雨声", "淋雨")
    private val THUNDER_KEYWORDS = listOf("闷雷", "惊雷", "雷声", "打雷", "雷鸣")
    private val SWORD_KEYWORDS = listOf("拔剑", "剑鸣", "刀剑", "兵器", "金铁", "出鞘")
    private val FOOTSTEPS_KEYWORDS = listOf("脚步", "踏步", "皮鞋声", "走近")
    private val DOOR_KEYWORDS = listOf("推门", "开门", "门轴", "木门", "吱呀")
    private val WIND_KEYWORDS = listOf("夜风", "寒风", "狂风", "朔风", "风雪")

    fun inferSfxCue(visualPrompt: String, dialogue: String): SfxCueType {
        val text = "$visualPrompt $dialogue".trim()
        if (text.isEmpty()) return SfxCueType.NONE

        return when {
            SLAP_KEYWORDS.any { text.contains(it) } -> SfxCueType.SLAP
            SHATTER_KEYWORDS.any { text.contains(it) } -> SfxCueType.SHATTER
            HEARTBEAT_KEYWORDS.any { text.contains(it) } -> SfxCueType.HEARTBEAT
            REVERSAL_KEYWORDS.any { text.contains(it) } -> SfxCueType.REVERSAL_BOOM
            WHOOSH_KEYWORDS.any { text.contains(it) } -> SfxCueType.WHOOSH
            SWORD_KEYWORDS.any { text.contains(it) } -> SfxCueType.SWORD_CLASH
            THUNDER_KEYWORDS.any { text.contains(it) } -> SfxCueType.THUNDER_RUMBLE
            RAIN_KEYWORDS.any { text.contains(it) } -> SfxCueType.RAIN_AMBIENT
            DOOR_KEYWORDS.any { text.contains(it) } -> SfxCueType.DOOR_CREAK
            FOOTSTEPS_KEYWORDS.any { text.contains(it) } -> SfxCueType.FOOTSTEPS
            WIND_KEYWORDS.any { text.contains(it) } -> SfxCueType.WIND_HOWL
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
            SfxCueType.RAIN_AMBIENT -> synthesizeRainAmbient()
            SfxCueType.THUNDER_RUMBLE -> synthesizeThunderRumble()
            SfxCueType.SWORD_CLASH -> synthesizeSwordClash()
            SfxCueType.FOOTSTEPS -> synthesizeFootsteps()
            SfxCueType.DOOR_CREAK -> synthesizeDoorCreak()
            SfxCueType.WIND_HOWL -> synthesizeWindHowl()
            SfxCueType.NONE -> return null
        }

        writePcm16WavAtomic(samples, outputFile)
        return outputFile
    }

    fun mixSfxIntoWav(
        baseWav: File,
        sfxWav: File,
        outputFile: File,
        sfxGain: Float = 0.85f,
        sfxOffsetMs: Long = 0L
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

            val safeOffsetMs = sfxOffsetMs.coerceAtLeast(0L)
            val rawStartFrame = if (safeOffsetMs > Long.MAX_VALUE / baseHeader.sampleRate.toLong()) {
                baseFrameCount.toLong()
            } else {
                (safeOffsetMs * baseHeader.sampleRate.toLong()) / 1000L
            }
            val startFrame = rawStartFrame.coerceIn(0L, (baseFrameCount.toLong() - 1L).coerceAtLeast(0L))
            val remainingBaseFrames = (baseFrameCount.toLong() - startFrame).coerceAtLeast(0L)

            if (remainingBaseFrames > 0L) {
                val rateRatio = sfxHeader.sampleRate.toDouble() / baseHeader.sampleRate.toDouble()
                val mappedSfxFrames = (sfxFrameCount.toDouble() / rateRatio)
                    .toLong()
                    .coerceIn(1L, remainingBaseFrames)
                val mixFrames = mappedSfxFrames.toInt()
                val startFrameInt = startFrame.toInt()

                for (frame in 0 until mixFrames) {
                    val sfxFrameIdx = (frame * rateRatio).toLong()
                        .coerceIn(0L, (sfxFrameCount - 1).toLong())
                        .toInt()
                    val sfxByteOffset = sfxFrameIdx * sfxHeader.channels * 2
                    val sfxSample = sfxPcm.getShort(sfxByteOffset).toInt()
                    val scaledSfx = (sfxSample * gain).roundToInt()

                    val targetFrame = startFrameInt + frame
                    for (ch in 0 until baseHeader.channels) {
                        val baseByteOffset = (targetFrame * baseHeader.channels + ch) * 2
                        val baseSample = basePcm.getShort(baseByteOffset).toInt()
                        val clamped = (baseSample + scaledSfx)
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        basePcm.putShort(baseByteOffset, clamped.toShort())
                    }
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

    /**
     * RAIN_AMBIENT (~1000ms): Bandpass-filtered pink noise bed with sparse raindrop splash transients.
     */
    private fun synthesizeRainAmbient(): ShortArray {
        val durationMs = 1000
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0x2A14_8801L)
        val out = ShortArray(totalSamples)

        // Paul Kellet pink-noise approximation filter state
        var b0 = 0.0
        var b1 = 0.0
        var b2 = 0.0
        // State-variable bandpass filter state for crisp rain sheen
        var svLow = 0.0
        var svBand = 0.0
        var dropletEnv = 0.0
        var dropletFreq = 2_400.0
        var dropletPhase = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val white = rng.nextDouble(-1.0, 1.0)
            b0 = 0.99765 * b0 + white * 0.0990460
            b1 = 0.96300 * b1 + white * 0.2965164
            b2 = 0.57000 * b2 + white * 1.0526913
            val pink = (b0 + b1 + b2 + white * 0.1848) * 0.24

            // Bandpass around ~1.9kHz with gentle LFO sway
            val centerHz = 1_850.0 + 320.0 * sin(TWO_PI * 0.85 * t)
            val f = (2.0 * sin(PI * centerHz / SAMPLE_RATE.toDouble())).coerceIn(0.05, 1.15)
            val high = pink - svLow - 0.65 * svBand
            svBand += f * high
            svLow += f * svBand

            // Occasional discrete raindrop splash hits
            if (dropletEnv < 0.02 && rng.nextDouble() < 0.0028) {
                dropletEnv = rng.nextDouble(0.28, 0.58)
                dropletFreq = rng.nextDouble(1_900.0, 4_200.0)
                dropletPhase = 0.0
            }
            var droplet = 0.0
            if (dropletEnv > 0.001) {
                dropletPhase += TWO_PI * dropletFreq / SAMPLE_RATE.toDouble()
                droplet = (sin(dropletPhase) * 0.55 + white * 0.45) * dropletEnv
                dropletEnv *= 0.992
            }

            val fadeIn = (i.toDouble() / 960.0).coerceAtMost(1.0)
            val densityMod = 0.86 + 0.14 * sin(TWO_PI * 1.3 * t)
            val raw = (svBand * 1.65 + pink * 0.42 + droplet * 0.72) * densityMod * fadeIn
            out[i] = floatToPcm16(tanh(raw * 1.15) * 0.85 * edgeFade(i, totalSamples, fadeOutSamples = 960))
        }
        return out
    }

    /**
     * THUNDER_RUMBLE (~1050ms): Distant low-frequency rolling rumble with decaying sub-bass swells.
     */
    private fun synthesizeThunderRumble(): ShortArray {
        val durationMs = 1050
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0x7404_D321L)
        val out = ShortArray(totalSamples)

        // Cascaded 2-pole low-pass filter for deep distant rumble
        var lp1 = 0.0
        var lp2 = 0.0
        var subPhase = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val white = rng.nextDouble(-1.0, 1.0)

            // Cutoff drifts downward from ~170Hz to ~65Hz as the distant rumble decays
            val cutoffHz = 65.0 + 105.0 * exp(-t * 2.2)
            val alpha = (TWO_PI * cutoffHz / SAMPLE_RATE.toDouble()).coerceIn(0.01, 0.45)
            lp1 += alpha * (white - lp1)
            lp2 += alpha * (lp1 - lp2)

            // Two rolling thunder peaks (distant crack + secondary low roll)
            val roll1 = (t / 0.06).coerceAtMost(1.0) * exp(-t * 2.4)
            val roll2 = if (t > 0.28) {
                ((t - 0.28) / 0.09).coerceAtMost(1.0) * exp(-(t - 0.28) * 2.8) * 0.78
            } else {
                0.0
            }
            val env = (roll1 + roll2).coerceAtMost(1.25)

            val subHz = 44.0 + 18.0 * exp(-t * 3.0)
            subPhase += TWO_PI * subHz / SAMPLE_RATE.toDouble()
            val subTone = sin(subPhase) * 0.36 * env

            val raw = lp2 * 3.6 * env + subTone
            out[i] = floatToPcm16(tanh(raw * 1.25) * 0.90 * edgeFade(i, totalSamples, fadeOutSamples = 640))
        }
        return out
    }

    /**
     * SWORD_CLASH (~820ms): Steel blade draw & clash with crisp transient and inharmonic metallic harmonics.
     */
    private fun synthesizeSwordClash(): ShortArray {
        val durationMs = 820
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0x5B02_D911L)
        val out = ShortArray(totalSamples)

        val partialFreqs = doubleArrayOf(1_680.0, 2_590.0, 3_470.0, 4_680.0, 5_840.0)
        val partialDecays = doubleArrayOf(5.2, 6.8, 8.5, 11.2, 14.5)
        val partialAmps = doubleArrayOf(0.46, 0.38, 0.30, 0.22, 0.16)

        var prevWhite = 0.0
        var scrapePhase = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val white = rng.nextDouble(-1.0, 1.0)
            val hpNoise = white - 0.88 * prevWhite
            prevWhite = white

            // Sharp steel strike transient
            val attack = (t / 0.002).coerceAtMost(1.0)
            val strikeNoise = hpNoise * attack * exp(-t * 38.0) * 0.95

            // Ringing inharmonic metallic partials with slight shimmer beat
            var metalRing = 0.0
            for (p in partialFreqs.indices) {
                val mod = 1.0 + 0.004 * sin(TWO_PI * (11.0 + p * 3.7) * t)
                val env = attack * exp(-t * partialDecays[p])
                metalRing += sin(TWO_PI * partialFreqs[p] * mod * t) * env * partialAmps[p]
            }

            // Upward metallic unsheathe sheen in first 220ms
            val scrapeFreq = 2_200.0 + 2_400.0 * (t / 0.22).coerceAtMost(1.0)
            scrapePhase += TWO_PI * scrapeFreq / SAMPLE_RATE.toDouble()
            val scrapeEnv = if (t < 0.24) sin(PI * (t / 0.24)) * 0.24 else 0.0
            val scrape = (sin(scrapePhase) * 0.6 + hpNoise * 0.4) * scrapeEnv

            val raw = strikeNoise + metalRing + scrape
            out[i] = floatToPcm16(tanh(raw * 1.12) * 0.90 * edgeFade(i, totalSamples, fadeOutSamples = 360))
        }
        return out
    }

    /**
     * FOOTSTEPS (~960ms): Rhythmic 3-step sequence combining heel thump and gritty sole scuff.
     */
    private fun synthesizeFootsteps(): ShortArray {
        val durationMs = 960
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0xF007_57E9L)
        val out = ShortArray(totalSamples)

        val stepStarts = doubleArrayOf(0.04, 0.36, 0.68)
        val stepGains = doubleArrayOf(1.00, 0.86, 0.94)
        var bpLow = 0.0
        var bpBand = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val white = rng.nextDouble(-1.0, 1.0)

            // Bandpass filter around 1100Hz for shoe-grit scuff
            val f = (2.0 * sin(PI * 1_100.0 / SAMPLE_RATE.toDouble())).coerceIn(0.05, 1.0)
            val high = white - bpLow - 0.55 * bpBand
            bpBand += f * high
            bpLow += f * bpBand

            var sum = 0.0
            for (s in stepStarts.indices) {
                val dt = t - stepStarts[s]
                if (dt >= 0.0 && dt < 0.18) {
                    val heelAttack = (dt / 0.006).coerceAtMost(1.0)
                    val heelEnv = heelAttack * exp(-dt * 28.0)
                    val heelFreq = 58.0 + 48.0 * exp(-dt * 35.0)
                    val heelThump = sin(TWO_PI * heelFreq * dt) * heelEnv * 0.88

                    val scuffEnv = (dt / 0.012).coerceAtMost(1.0) * exp(-dt * 36.0)
                    val scuff = bpBand * scuffEnv * 0.95

                    sum += (heelThump + scuff) * stepGains[s]
                }
            }

            out[i] = floatToPcm16(tanh(sum * 1.15) * 0.90 * edgeFade(i, totalSamples, fadeOutSamples = 240))
        }
        return out
    }

    /**
     * DOOR_CREAK (~880ms): Frequency-swept wooden hinge stick-slip friction with resonant body.
     */
    private fun synthesizeDoorCreak(): ShortArray {
        val durationMs = 880
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0xD002_C2EAL)
        val out = ShortArray(totalSamples)

        var phase = 0.0
        var woodLow = 0.0
        var woodBand = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val progress = i.toDouble() / totalSamples.toDouble()

            // Non-linear hinge pitch contour: rises then sags with stick-slip micro-chatter
            val baseSweepHz = 290.0 + 340.0 * sin(PI * progress.pow(0.85)) - 65.0 * sin(TWO_PI * 2.1 * progress)
            val stickSlipRate = 20.0 + 14.0 * progress
            val stickSlipMod = 0.62 + 0.38 * sin(TWO_PI * stickSlipRate * t)
            val instFreq = (baseSweepHz * (1.0 + 0.045 * sin(TWO_PI * stickSlipRate * t))).coerceIn(160.0, 950.0)

            phase += TWO_PI * instFreq / SAMPLE_RATE.toDouble()
            // Rich harmonic friction tone (sawtooth-like partials)
            val harmonic = sin(phase) * 0.65 +
                sin(phase * 2.0) * 0.38 +
                sin(phase * 3.0) * 0.24 +
                sin(phase * 4.0) * 0.14

            // Pass through woody resonant bandpass (~680Hz)
            val excitation = harmonic * stickSlipMod + rng.nextDouble(-1.0, 1.0) * 0.08
            val f = (2.0 * sin(PI * 680.0 / SAMPLE_RATE.toDouble())).coerceIn(0.05, 1.0)
            val high = excitation - woodLow - 0.38 * woodBand
            woodBand += f * high
            woodLow += f * woodBand

            val env = sin(PI * progress).pow(0.65)
            val raw = (woodBand * 0.95 + harmonic * stickSlipMod * 0.32) * env
            out[i] = floatToPcm16(tanh(raw * 1.15) * 0.88 * edgeFade(i, totalSamples, fadeOutSamples = 280))
        }
        return out
    }

    /**
     * WIND_HOWL (~1040ms): Dual resonant bandpass-modulated night wind with eerie whistling formant.
     */
    private fun synthesizeWindHowl(): ShortArray {
        val durationMs = 1040
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val rng = Random(0x814D_4041L)
        val out = ShortArray(totalSamples)

        var low1 = 0.0
        var band1 = 0.0
        var low2 = 0.0
        var band2 = 0.0
        var whistlePhase = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val progress = i.toDouble() / totalSamples.toDouble()
            val swell = sin(PI * progress).pow(0.9)
            val white = rng.nextDouble(-1.0, 1.0)

            // Primary howling formant sweeps 360Hz -> 920Hz -> 410Hz
            val f1Hz = 360.0 + 560.0 * sin(PI * progress).pow(1.2) + 45.0 * sin(TWO_PI * 2.2 * t)
            val coeff1 = (2.0 * sin(PI * f1Hz / SAMPLE_RATE.toDouble())).coerceIn(0.03, 1.0)
            val high1 = white - low1 - 0.18 * band1
            band1 += coeff1 * high1
            low1 += coeff1 * band1

            // Secondary air gust formant sweeps 780Hz -> 1580Hz
            val f2Hz = 780.0 + 800.0 * sin(PI * progress * 0.92).pow(1.5)
            val coeff2 = (2.0 * sin(PI * f2Hz / SAMPLE_RATE.toDouble())).coerceIn(0.05, 1.1)
            val high2 = white - low2 - 0.28 * band2
            band2 += coeff2 * high2
            low2 += coeff2 * band2

            whistlePhase += TWO_PI * f1Hz / SAMPLE_RATE.toDouble()
            val whistle = sin(whistlePhase) * 0.16 * swell

            val raw = (band1 * 0.95 + band2 * 0.55 + whistle) * swell
            out[i] = floatToPcm16(tanh(raw * 1.1) * 0.86 * edgeFade(i, totalSamples, fadeOutSamples = 480))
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
