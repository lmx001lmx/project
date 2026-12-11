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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

enum class BgmMoodPreset(val id: String, val label: String) {
    TENSE_SUSPENSE("tense", "悬疑紧张"),
    EPIC_REVENGE("epic", "战神燃向"),
    SWEET_ROMANCE("romance", "甜宠钢琴"),
    CYBER_PULSE("cyber", "赛博脉冲")
}

data class BgmMoodSegment(
    val preset: BgmMoodPreset,
    val durationMs: Long
)

object BuiltInBgmSynthesizer {

    private const val SAMPLE_RATE = 16_000
    private const val CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16
    private const val BLOCK_ALIGN = CHANNELS * (BITS_PER_SAMPLE / 8)
    private const val BYTE_RATE = SAMPLE_RATE * BLOCK_ALIGN
    private const val MIN_DURATION_MS = 3_000L
    private const val MAX_DURATION_MS = 120_000L
    private const val MAX_SEGMENTED_DURATION_MS = 600_000L
    private const val TWO_PI = 2.0 * PI
    private const val HALF_PI = PI / 2.0

    private val CYBER_MOOD_KEYWORDS = listOf(
        "科技", "赛博", "未来", "科幻", "机甲", "脉冲", "霓虹", "电子", "末世",
        "cyber", "sci-fi", "scifi", "futuristic", "tech", "neon", "synth", "pulse", "electronic"
    )
    private val EPIC_MOOD_KEYWORDS = listOf(
        "愤怒", "爆发", "热血", "复仇", "战神", "打脸", "激昂", "高燃", "决战", "逆袭", "霸气", "震撼", "怒",
        "epic", "revenge", "angry", "anger", "rage", "fury", "heroic", "battle", "climax", "intense", "action", "triumph"
    )
    private val ROMANCE_MOOD_KEYWORDS = listOf(
        "甜蜜", "温柔", "沉静", "抒情", "甜宠", "浪漫", "温馨", "治愈", "深情", "悲伤", "伤感", "回忆", "感动", "平静", "钢琴",
        "sweet", "romance", "romantic", "tender", "gentle", "calm", "warm", "lyrical", "melancholy", "sad", "peaceful", "emotional", "soft"
    )
    private val TENSE_MOOD_KEYWORDS = listOf(
        "紧张", "悬疑", "诡异", "惊悚", "压抑", "阴沉", "危机", "恐惧", "不安", "对峙", "暗流", "神秘", "肃杀",
        "tense", "suspense", "thriller", "eerie", "creepy", "dark", "mystery", "mysterious", "fear", "dread", "anxious", "ominous", "horror"
    )

    private data class ChordProgressionSpec(
        val bpm: Double,
        val chordsHz: Array<DoubleArray>,
        val bassHz: DoubleArray
    )

    private val TENSE_SPEC = ChordProgressionSpec(
        bpm = 108.0,
        // Dm - Bb - Gm - A7 (suspenseful minor)
        chordsHz = arrayOf(
            doubleArrayOf(293.66, 349.23, 440.00),
            doubleArrayOf(233.08, 293.66, 349.23),
            doubleArrayOf(196.00, 233.08, 293.66),
            doubleArrayOf(220.00, 277.18, 329.63)
        ),
        bassHz = doubleArrayOf(73.42, 58.27, 98.00, 110.00)
    )

    private val EPIC_SPEC = ChordProgressionSpec(
        bpm = 124.0,
        // Cm - Eb - Ab - G (heroic revenge)
        chordsHz = arrayOf(
            doubleArrayOf(261.63, 311.13, 392.00),
            doubleArrayOf(311.13, 392.00, 466.16),
            doubleArrayOf(207.65, 261.63, 311.13),
            doubleArrayOf(196.00, 246.94, 293.66)
        ),
        bassHz = doubleArrayOf(65.41, 77.78, 103.83, 98.00)
    )

    private val ROMANCE_SPEC = ChordProgressionSpec(
        bpm = 84.0,
        // C - G - Am - F (warm piano ballad)
        chordsHz = arrayOf(
            doubleArrayOf(261.63, 329.63, 392.00, 523.25),
            doubleArrayOf(196.00, 246.94, 293.66, 392.00),
            doubleArrayOf(220.00, 261.63, 329.63, 440.00),
            doubleArrayOf(174.61, 220.00, 261.63, 349.23)
        ),
        bassHz = doubleArrayOf(130.81, 98.00, 110.00, 87.31)
    )

    private val CYBER_SPEC = ChordProgressionSpec(
        bpm = 128.0,
        // Am - F - G - Em (synthwave pulse)
        chordsHz = arrayOf(
            doubleArrayOf(220.00, 261.63, 329.63, 440.00),
            doubleArrayOf(174.61, 220.00, 261.63, 349.23),
            doubleArrayOf(196.00, 246.94, 293.66, 392.00),
            doubleArrayOf(164.81, 196.00, 246.94, 329.63)
        ),
        bassHz = doubleArrayOf(110.00, 87.31, 98.00, 82.41)
    )

    fun generatePresetWav(
        preset: BgmMoodPreset,
        durationMs: Long,
        outputFile: File
    ): File {
        validateOutputFile(outputFile)

        val clampedDurationMs = durationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val totalSamples = ((SAMPLE_RATE.toLong() * clampedDurationMs) / 1000L).toInt()
        val dataSize = totalSamples * BLOCK_ALIGN
        val riffChunkSize = 36 + dataSize

        val parentDir = outputFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw IOException("Failed to create output directory: ${parentDir.path}")
        }
        val tmpFile = File(
            parentDir ?: File("."),
            ".${outputFile.name}.${System.nanoTime()}.tmp"
        )

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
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

        val spec = when (preset) {
            BgmMoodPreset.TENSE_SUSPENSE -> TENSE_SPEC
            BgmMoodPreset.EPIC_REVENGE -> EPIC_SPEC
            BgmMoodPreset.SWEET_ROMANCE -> ROMANCE_SPEC
            BgmMoodPreset.CYBER_PULSE -> CYBER_SPEC
        }

        val beatDurationSec = 60.0 / spec.bpm
        val barDurationSec = beatDurationSec * 4.0
        val fadeInSamples = (SAMPLE_RATE * 0.15).toInt().coerceAtMost(totalSamples / 4)
        val fadeOutSamples = (SAMPLE_RATE * 0.25).toInt().coerceAtMost(totalSamples / 4)

        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 16_384).use { out ->
                out.write(header)

                val chunkBytes = ByteArray(4096)
                var chunkPos = 0
                for (i in 0 until totalSamples) {
                    val t = i.toDouble() / SAMPLE_RATE.toDouble()
                    val rawSample = synthesizeSample(preset, spec, t, beatDurationSec, barDurationSec)

                    var edgeEnv = 1.0
                    if (fadeInSamples > 0 && i < fadeInSamples) {
                        edgeEnv *= i.toDouble() / fadeInSamples.toDouble()
                    }
                    val samplesFromEnd = totalSamples - 1 - i
                    if (fadeOutSamples > 0 && samplesFromEnd < fadeOutSamples) {
                        edgeEnv *= samplesFromEnd.toDouble() / fadeOutSamples.toDouble()
                    }

                    // Soft saturation to prevent harsh clipping
                    val limited = tanh(rawSample * edgeEnv * 0.9) * 0.85
                    val pcm = if (limited.isFinite()) {
                        (limited * Short.MAX_VALUE.toDouble())
                            .roundToInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    } else {
                        0
                    }

                    chunkBytes[chunkPos++] = (pcm and 0xFF).toByte()
                    chunkBytes[chunkPos++] = ((pcm ushr 8) and 0xFF).toByte()
                    if (chunkPos == chunkBytes.size) {
                        out.write(chunkBytes, 0, chunkPos)
                        chunkPos = 0
                    }
                }
                if (chunkPos > 0) {
                    out.write(chunkBytes, 0, chunkPos)
                }
                out.flush()
            }

            moveAtomically(tmpFile, outputFile)
            return outputFile
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    fun mapEmotionMoodToBgmPreset(
        emotionMood: String,
        fallback: BgmMoodPreset = BgmMoodPreset.TENSE_SUSPENSE
    ): BgmMoodPreset {
        val normalized = emotionMood.trim().lowercase()
        if (normalized.isEmpty()) return fallback

        BgmMoodPreset.entries.firstOrNull {
            it.id.equals(normalized, ignoreCase = true) ||
                it.name.equals(normalized, ignoreCase = true) ||
                it.label.equals(normalized, ignoreCase = true)
        }?.let { return it }

        return when {
            CYBER_MOOD_KEYWORDS.any { normalized.contains(it) } -> BgmMoodPreset.CYBER_PULSE
            EPIC_MOOD_KEYWORDS.any { normalized.contains(it) } -> BgmMoodPreset.EPIC_REVENGE
            ROMANCE_MOOD_KEYWORDS.any { normalized.contains(it) } -> BgmMoodPreset.SWEET_ROMANCE
            TENSE_MOOD_KEYWORDS.any { normalized.contains(it) } -> BgmMoodPreset.TENSE_SUSPENSE
            else -> fallback
        }
    }

    fun generateSegmentedMoodWav(
        segments: List<BgmMoodSegment>,
        crossfadeMs: Long = 1200L,
        outputFile: File
    ): File {
        validateOutputFile(outputFile)

        // Filter positive-duration segments and merge consecutive identical presets
        val merged = mutableListOf<BgmMoodSegment>()
        var remainingMs = MAX_SEGMENTED_DURATION_MS
        for (seg in segments) {
            if (seg.durationMs <= 0L || remainingMs <= 0L) continue
            val clippedMs = seg.durationMs.coerceAtMost(remainingMs)
            remainingMs -= clippedMs
            val last = merged.lastOrNull()
            if (last != null && last.preset == seg.preset) {
                merged[merged.lastIndex] = last.copy(durationMs = last.durationMs + clippedMs)
            } else {
                merged += BgmMoodSegment(preset = seg.preset, durationMs = clippedMs)
            }
        }

        if (merged.isEmpty()) {
            return generatePresetWav(BgmMoodPreset.TENSE_SUSPENSE, MIN_DURATION_MS, outputFile)
        }

        val segCount = merged.size
        val segSampleCounts = IntArray(segCount)
        val segStarts = IntArray(segCount)
        val segEnds = IntArray(segCount)
        var cursorSamples = 0
        for (k in 0 until segCount) {
            val samples = ((SAMPLE_RATE.toLong() * merged[k].durationMs) / 1000L)
                .toInt()
                .coerceAtLeast(1)
            segStarts[k] = cursorSamples
            segSampleCounts[k] = samples
            cursorSamples += samples
            segEnds[k] = cursorSamples
        }

        val totalSamples = cursorSamples
        val dataSize = totalSamples * BLOCK_ALIGN
        val riffChunkSize = 36 + dataSize

        // Precompute non-overlapping equal-power crossfade windows centered on each boundary
        val requestedXfadeSamples = ((SAMPLE_RATE.toLong() * crossfadeMs.coerceAtLeast(0L)) / 1000L).toInt()
        val boundaryCount = (segCount - 1).coerceAtLeast(0)
        val xfStarts = IntArray(boundaryCount)
        val xfEnds = IntArray(boundaryCount)
        for (b in 0 until boundaryCount) {
            val boundarySample = segEnds[b]
            val maxHalf = minOf(
                requestedXfadeSamples / 2,
                segSampleCounts[b] / 2,
                segSampleCounts[b + 1] / 2
            ).coerceAtLeast(0)
            xfStarts[b] = boundarySample - maxHalf
            xfEnds[b] = boundarySample + maxHalf
        }

        val specs = Array(segCount) { idx -> specForPreset(merged[idx].preset) }
        val beatSecs = DoubleArray(segCount) { idx -> 60.0 / specs[idx].bpm }
        val barSecs = DoubleArray(segCount) { idx -> beatSecs[idx] * 4.0 }

        val parentDir = outputFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw IOException("Failed to create output directory: ${parentDir.path}")
        }
        val tmpFile = File(
            parentDir ?: File("."),
            ".${outputFile.name}.${System.nanoTime()}.tmp"
        )

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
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

        val fadeInSamples = (SAMPLE_RATE * 0.15).toInt().coerceAtMost(totalSamples / 4)
        val fadeOutSamples = (SAMPLE_RATE * 0.25).toInt().coerceAtMost(totalSamples / 4)

        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 16_384).use { out ->
                out.write(header)

                val chunkBytes = ByteArray(4096)
                var chunkPos = 0
                var segIdx = 0
                var xfadeIdx = 0

                for (i in 0 until totalSamples) {
                    while (segIdx + 1 < segCount && i >= segEnds[segIdx]) {
                        segIdx++
                    }
                    while (xfadeIdx < boundaryCount && i >= xfEnds[xfadeIdx]) {
                        xfadeIdx++
                    }

                    val t = i.toDouble() / SAMPLE_RATE.toDouble()
                    val rawSample = if (
                        xfadeIdx < boundaryCount &&
                        xfEnds[xfadeIdx] > xfStarts[xfadeIdx] &&
                        i >= xfStarts[xfadeIdx] &&
                        i < xfEnds[xfadeIdx]
                    ) {
                        val u = (i - xfStarts[xfadeIdx]).toDouble() /
                            (xfEnds[xfadeIdx] - xfStarts[xfadeIdx]).toDouble()
                        val angle = u * HALF_PI
                        val gainOut = cos(angle)
                        val gainIn = sin(angle)
                        val leftIdx = xfadeIdx
                        val rightIdx = xfadeIdx + 1
                        val leftSample = synthesizeSample(
                            merged[leftIdx].preset,
                            specs[leftIdx],
                            t,
                            beatSecs[leftIdx],
                            barSecs[leftIdx]
                        )
                        val rightSample = synthesizeSample(
                            merged[rightIdx].preset,
                            specs[rightIdx],
                            t,
                            beatSecs[rightIdx],
                            barSecs[rightIdx]
                        )
                        leftSample * gainOut + rightSample * gainIn
                    } else {
                        synthesizeSample(
                            merged[segIdx].preset,
                            specs[segIdx],
                            t,
                            beatSecs[segIdx],
                            barSecs[segIdx]
                        )
                    }

                    var edgeEnv = 1.0
                    if (fadeInSamples > 0 && i < fadeInSamples) {
                        edgeEnv *= i.toDouble() / fadeInSamples.toDouble()
                    }
                    val samplesFromEnd = totalSamples - 1 - i
                    if (fadeOutSamples > 0 && samplesFromEnd < fadeOutSamples) {
                        edgeEnv *= samplesFromEnd.toDouble() / fadeOutSamples.toDouble()
                    }

                    val limited = tanh(rawSample * edgeEnv * 0.9) * 0.85
                    val pcm = if (limited.isFinite()) {
                        (limited * Short.MAX_VALUE.toDouble())
                            .roundToInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    } else {
                        0
                    }

                    chunkBytes[chunkPos++] = (pcm and 0xFF).toByte()
                    chunkBytes[chunkPos++] = ((pcm ushr 8) and 0xFF).toByte()
                    if (chunkPos == chunkBytes.size) {
                        out.write(chunkBytes, 0, chunkPos)
                        chunkPos = 0
                    }
                }
                if (chunkPos > 0) {
                    out.write(chunkBytes, 0, chunkPos)
                }
                out.flush()
            }

            moveAtomically(tmpFile, outputFile)
            return outputFile
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun specForPreset(preset: BgmMoodPreset): ChordProgressionSpec = when (preset) {
        BgmMoodPreset.TENSE_SUSPENSE -> TENSE_SPEC
        BgmMoodPreset.EPIC_REVENGE -> EPIC_SPEC
        BgmMoodPreset.SWEET_ROMANCE -> ROMANCE_SPEC
        BgmMoodPreset.CYBER_PULSE -> CYBER_SPEC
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

    private fun moveAtomically(source: File, target: File) {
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

    private fun synthesizeSample(
        preset: BgmMoodPreset,
        spec: ChordProgressionSpec,
        t: Double,
        beatSec: Double,
        barSec: Double
    ): Double {
        val barIndex = (t / barSec).toInt()
        val chordIdx = barIndex % spec.chordsHz.size
        val chord = spec.chordsHz[chordIdx]
        val bassFreq = spec.bassHz[chordIdx]
        val posInBeat = (t % beatSec) / beatSec
        val beatInBar = ((t % barSec) / beatSec).toInt()

        return when (preset) {
            BgmMoodPreset.TENSE_SUSPENSE -> {
                // Heartbeat sub-bass pulse + tremolo minor pad + high tension shimmer
                val bassPulse = exp(-posInBeat * 6.5) *
                    (0.75 * sin(TWO_PI * bassFreq * t) + 0.25 * triangleWave(bassFreq * 2.0 * t))
                val tremolo = 0.65 + 0.35 * sin(TWO_PI * 4.5 * t)
                var pad = 0.0
                for (freq in chord) {
                    pad += sin(TWO_PI * freq * t)
                }
                pad = (pad / chord.size) * tremolo * 0.30
                val shimmer = sin(TWO_PI * chord.last() * 2.0 * t) *
                    exp(-((t % (beatSec * 2.0)) / (beatSec * 2.0)) * 3.5) * 0.14
                bassPulse * 0.55 + pad + shimmer
            }

            BgmMoodPreset.EPIC_REVENGE -> {
                // Driving eighth-note rhythmic bass + brassy triangle/sine chord swell + octave lead
                val eighthPos = (t % (beatSec * 0.5)) / (beatSec * 0.5)
                val bassEnv = exp(-eighthPos * 4.2)
                val bass = (0.65 * triangleWave(bassFreq * t) + 0.35 * sin(TWO_PI * bassFreq * 2.0 * t)) * bassEnv
                val barProgress = (t % barSec) / barSec
                val swell = 0.55 + 0.45 * sin(PI * barProgress)
                var brass = 0.0
                for (freq in chord) {
                    brass += 0.6 * triangleWave(freq * t) + 0.4 * sin(TWO_PI * freq * t)
                }
                brass = (brass / chord.size) * swell * 0.42
                val accentFreq = chord[beatInBar % chord.size] * 2.0
                val accent = sin(TWO_PI * accentFreq * t) * exp(-posInBeat * 3.0) * 0.20
                bass * 0.48 + brass + accent
            }

            BgmMoodPreset.SWEET_ROMANCE -> {
                // Warm piano-like arpeggio with gentle exponential decay + soft sine pad
                val arpStepSec = beatSec * 0.5
                val arpStepIdx = (t / arpStepSec).toInt()
                val arpPos = (t % arpStepSec) / arpStepSec
                val arpFreq = chord[arpStepIdx % chord.size]
                val attack = (arpPos * 20.0).coerceAtMost(1.0)
                val pianoEnv = attack * exp(-arpPos * 3.8)
                val pianoNote = (0.72 * sin(TWO_PI * arpFreq * t) +
                    0.20 * sin(TWO_PI * arpFreq * 2.0 * t) +
                    0.08 * triangleWave(arpFreq * 3.0 * t)) * pianoEnv

                val warmBass = sin(TWO_PI * bassFreq * t) * exp(-((t % barSec) / barSec) * 1.6) * 0.35
                var softPad = 0.0
                for (freq in chord) {
                    softPad += sin(TWO_PI * freq * 0.5 * t)
                }
                softPad = (softPad / chord.size) * 0.22
                pianoNote * 0.52 + warmBass + softPad
            }

            BgmMoodPreset.CYBER_PULSE -> {
                // Punchy 16th-note synth bass + bright arpeggiated triangle synth
                val sixteenthSec = beatSec * 0.25
                val stepIdx = (t / sixteenthSec).toInt()
                val stepPos = (t % sixteenthSec) / sixteenthSec
                val bassGate = exp(-stepPos * 5.0)
                val bass = (0.55 * triangleWave(bassFreq * t) + 0.45 * sin(TWO_PI * bassFreq * t)) * bassGate
                val arpFreq = chord[stepIdx % chord.size] * if (stepIdx % 8 >= 4) 2.0 else 1.0
                val arpEnv = exp(-stepPos * 4.5)
                val arp = (0.65 * triangleWave(arpFreq * t) + 0.35 * sin(TWO_PI * arpFreq * t)) * arpEnv
                val subPad = sin(TWO_PI * chord[0] * t) * 0.18
                bass * 0.45 + arp * 0.38 + subPad
            }
        }
    }

    private fun triangleWave(cycles: Double): Double {
        val frac = cycles - kotlin.math.floor(cycles)
        return 4.0 * abs(frac - 0.5) - 1.0
    }
}
