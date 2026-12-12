package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimelineAndSubtitleStyleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- 1. SubtitleStylePreset rendering tests ---

    @Test
    fun renderSubtitleBitmapSupportsAllFourPresetsWithValidDimensionsAndStyleColors() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val dialogue = "「今晚彻底变天！」"

        assertEquals(4, SubtitleStylePreset.entries.size)

        val bgBoxPixelCounts = mutableMapOf<SubtitleStylePreset, Int>()
        val distinctBgColors = mutableSetOf<Int>()

        for (preset in SubtitleStylePreset.entries) {
            val bitmap = composer.renderSubtitleBitmap(dialogue, preset)
            try {
                assertFalse("Bitmap should not be recycled for ${preset.id}", bitmap.isRecycled)
                assertEquals(1080, bitmap.width)
                assertEquals(260, bitmap.height)
                assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)

                // Sample horizontal strip near bottom center where the rounded background box sits
                var nonTransparentBgSamples = 0
                val sampleY = bitmap.height - 20
                for (x in 380..700 step 8) {
                    val px = bitmap.getPixel(x, sampleY)
                    if (Color.alpha(px) > 0) {
                        nonTransparentBgSamples++
                    }
                }
                bgBoxPixelCounts[preset] = nonTransparentBgSamples

                val expectedBgAlpha = Color.alpha(preset.bgColorHex.toInt())
                if (expectedBgAlpha > 0) {
                    assertTrue(
                        "Preset ${preset.id} has bgColorHex alpha=$expectedBgAlpha and should draw background box",
                        nonTransparentBgSamples > 0
                    )
                    // Inspect a pill-edge pixel inside the rounded box (away from centered text glyph)
                    val edgePixel = bitmap.getPixel(540, bitmap.height - 14)
                    assertTrue(
                        "Preset ${preset.id} should render visible background alpha at bottom pill edge",
                        Color.alpha(edgePixel) > 0
                    )
                    distinctBgColors += edgePixel
                } else {
                    // HONGGUO_GOLD has bgColorHex alpha == 0 (transparent background, yellow fill + black stroke)
                    assertEquals(0, Color.alpha(bitmap.getPixel(540, bitmap.height - 14)))
                }
            } finally {
                bitmap.recycle()
            }
        }

        // Default parameter overload remains backward-compatible and matches HONGGUO_GOLD
        val defaultBitmap = composer.renderSubtitleBitmap(dialogue)
        try {
            assertEquals(1080, defaultBitmap.width)
            assertEquals(260, defaultBitmap.height)
            assertEquals(0, Color.alpha(defaultBitmap.getPixel(540, defaultBitmap.height - 14)))
        } finally {
            defaultBitmap.recycle()
        }

        // The three presets with backgrounds (SUSPENSE_RED, ANCIENT_AMBER, CLEAN_WHITE) produce distinct background colors
        assertEquals(3, distinctBgColors.size)
        assertEquals(0, bgBoxPixelCounts[SubtitleStylePreset.HONGGUO_GOLD])
    }

    // --- 2. computeEffectiveTrimRange boundary tests ---

    @Test
    fun computeEffectiveTrimRangeHandlesAllBoundaryCases() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // Default (0, 0) preserves full clip duration
        assertEquals(0L to 5000L, composer.computeEffectiveTrimRange(0L, 0L, 5000L))

        // Standard valid trim
        assertEquals(500L to 3500L, composer.computeEffectiveTrimRange(500L, 3500L, 5000L))

        // Start-only trim (trimEndMs == 0 means clip end)
        assertEquals(1200L to 5000L, composer.computeEffectiveTrimRange(1200L, 0L, 5000L))

        // End-only trim
        assertEquals(0L to 2800L, composer.computeEffectiveTrimRange(0L, 2800L, 5000L))

        // Inverted illegal range (trimStartMs > trimEndMs) clamps to retain at least 200ms
        val inverted = composer.computeEffectiveTrimRange(3500L, 1000L, 5000L)
        assertEquals(3500L to 3700L, inverted)
        assertTrue(inverted.second - inverted.first >= 200L)

        // Equal start/end retains at least 200ms
        assertEquals(2000L to 2200L, composer.computeEffectiveTrimRange(2000L, 2000L, 5000L))

        // Too-narrow window (< 200ms) expands to 200ms
        assertEquals(1000L to 1200L, composer.computeEffectiveTrimRange(1000L, 1050L, 5000L))

        // Out-of-bounds end clamps to clipDurationMs
        assertEquals(800L to 5000L, composer.computeEffectiveTrimRange(800L, 12000L, 5000L))

        // Out-of-bounds start (past clipDurationMs - 200) shifts back to retain last 200ms
        assertEquals(4800L to 5000L, composer.computeEffectiveTrimRange(4950L, 5000L, 5000L))
        assertEquals(4800L to 5000L, composer.computeEffectiveTrimRange(9000L, 10000L, 5000L))

        // Negative values safely clamped
        assertEquals(0L to 3000L, composer.computeEffectiveTrimRange(-500L, 3000L, 5000L))
        assertEquals(0L to 5000L, composer.computeEffectiveTrimRange(-500L, -100L, 5000L))

        // Very short clip (< 200ms) and zero/negative clip duration
        assertEquals(0L to 150L, composer.computeEffectiveTrimRange(50L, 100L, 150L))
        assertEquals(0L to 0L, composer.computeEffectiveTrimRange(0L, 500L, 0L))
    }

    // --- 3. applyAudioOffsetToWav tests ---

    @Test
    fun applyAudioOffsetToWavHandlesZeroPositiveNegativeAndHeaderIntegrity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val workDir = tempFolder.newFolder("wav_offset_test")

        // Create a 1000ms 16kHz 16-bit mono WAV (32000 PCM bytes) with deterministic non-zero samples
        val sampleRate = 16_000
        val durationMs = 1000L
        val originalPcm = createDeterministicPcm16Mono(sampleRate = sampleRate, durationMs = durationMs)
        val inputWav = File(workDir, "input.wav")
        writePcm16MonoWav(inputWav, sampleRate, originalPcm)

        // 3a. Zero offset returns inputWav directly without creating output file
        val zeroOut = File(workDir, "zero_out.wav")
        val zeroResult = composer.applyAudioOffsetToWav(inputWav, zeroOut, 0L)
        assertSame(inputWav, zeroResult)
        assertFalse("Zero offset should not write a new file", zeroOut.exists())

        // 3b. Positive offset (+250ms -> prepend 8000 bytes of silence)
        val posOut = File(workDir, "pos_250ms.wav")
        val posResult = composer.applyAudioOffsetToWav(inputWav, posOut, 250L)
        assertEquals(posOut.absolutePath, posResult.absolutePath)
        assertTrue(posOut.exists())

        val posBytes = posOut.readBytes()
        val expectedPrependBytes = ((sampleRate.toLong() * 250L) / 1000L * 2L).toInt() // 8000
        val expectedPosDataSize = originalPcm.size + expectedPrependBytes
        assertValidWavHeader(posBytes, expectedPosDataSize)
        // Leading silence bytes must all be zero
        for (i in 44 until 44 + expectedPrependBytes) {
            assertEquals("Expected silence at offset $i", 0.toByte(), posBytes[i])
        }
        // Original PCM follows immediately after silence
        assertArrayEquals(
            originalPcm,
            posBytes.copyOfRange(44 + expectedPrependBytes, posBytes.size)
        )

        // 3c. Negative offset (-250ms -> trim first 8000 bytes of PCM)
        val negOut = File(workDir, "neg_250ms.wav")
        val negResult = composer.applyAudioOffsetToWav(inputWav, negOut, -250L)
        assertEquals(negOut.absolutePath, negResult.absolutePath)
        assertTrue(negOut.exists())

        val negBytes = negOut.readBytes()
        val expectedNegDataSize = originalPcm.size - expectedPrependBytes
        assertValidWavHeader(negBytes, expectedNegDataSize)
        assertArrayEquals(
            originalPcm.copyOfRange(expectedPrependBytes, originalPcm.size),
            negBytes.copyOfRange(44, negBytes.size)
        )

        // 3d. Clamping beyond +1000ms (e.g., +2500ms clamped to +1000ms = 32000 bytes)
        val clampedPosOut = File(workDir, "pos_clamped.wav")
        composer.applyAudioOffsetToWav(inputWav, clampedPosOut, 2500L)
        val clampedPosBytes = clampedPosOut.readBytes()
        val maxOffsetBytes = ((sampleRate.toLong() * 1000L) / 1000L * 2L).toInt()
        assertValidWavHeader(clampedPosBytes, originalPcm.size + maxOffsetBytes)

        // 3e. Negative offset exceeding short clip duration retains at least 1 frame (2 bytes)
        val shortPcm = createDeterministicPcm16Mono(sampleRate = sampleRate, durationMs = 200L)
        val shortWav = File(workDir, "short_200ms.wav")
        writePcm16MonoWav(shortWav, sampleRate, shortPcm)

        val overTrimOut = File(workDir, "short_over_trim.wav")
        composer.applyAudioOffsetToWav(shortWav, overTrimOut, -900L)
        val overTrimBytes = overTrimOut.readBytes()
        assertValidWavHeader(overTrimBytes, 2)
        // Retained frame is the final frame of shortPcm
        assertArrayEquals(
            shortPcm.copyOfRange(shortPcm.size - 2, shortPcm.size),
            overTrimBytes.copyOfRange(44, 46)
        )
    }

    // --- 4. JianyingDraftExporter trim, audioOffset, and subtitleStyleId tests ---

    @Test
    fun jianyingDraftExporterReflectsTrimRangeAudioOffsetAndSubtitleStylePreset() {
        val sourcesDir = tempFolder.newFolder("jianying_sources")
        val video1 = File(sourcesDir, "v1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val audio1 = File(sourcesDir, "a1.wav").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        val video2 = File(sourcesDir, "v2.mp4").apply { writeBytes(byteArrayOf(9, 10, 11, 12)) }
        val audio2 = File(sourcesDir, "a2.wav").apply { writeBytes(byteArrayOf(13, 14, 15, 16)) }
        val video3 = File(sourcesDir, "v3.mp4").apply { writeBytes(byteArrayOf(17, 18, 19, 20)) }
        val audio3 = File(sourcesDir, "a3.wav").apply { writeBytes(byteArrayOf(21, 22, 23, 24)) }

        val project = DramaProject(
            id = "proj_timeline",
            title = "精调测试剧",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "分镜精调与字幕模板验证"
        )
        val episode = Episode(
            id = "ep_timeline",
            projectId = project.id,
            episodeNumber = 1,
            title = "精准卡点",
            synopsis = "测试裁剪与音画偏移",
            subtitleStyleId = SubtitleStylePreset.SUSPENSE_RED.id
        )
        val shots = listOf(
            // Shot 1: raw 5000ms, trimmed [500..3000] -> effective 2500ms; audioOffset=-400ms -> clamped to 0us
            StoryboardShot(
                id = "shot_1",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "烛火摇曳",
                dialogue = "门外有人！",
                durationSeconds = 5,
                localVideoPath = video1.absolutePath,
                localAudioPath = audio1.absolutePath,
                audioDurationMs = 2000L,
                trimStartMs = 500L,
                trimEndMs = 3000L,
                audioOffsetMs = -400L
            ),
            // Shot 2: raw 4000ms, trimmed [1000..4000] -> effective 3000ms; cursor=2_500_000us, audioOffset=+350ms -> 2_850_000us
            StoryboardShot(
                id = "shot_2",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "推门瞬间",
                dialogue = "你终于来了。",
                durationSeconds = 4,
                localVideoPath = video2.absolutePath,
                localAudioPath = audio2.absolutePath,
                audioDurationMs = 2500L,
                trimStartMs = 1000L,
                trimEndMs = 0L,
                audioOffsetMs = 350L
            ),
            // Shot 3: raw 3000ms, trimmed [0..2000] -> effective 2000ms; cursor=5_500_000us.
            // Negative audio offset trims its source range while keeping the clip's target start.
            StoryboardShot(
                id = "shot_3",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 3,
                visualPrompt = "特写冷笑",
                dialogue = "好戏才刚开始。",
                durationSeconds = 3,
                localVideoPath = video3.absolutePath,
                localAudioPath = audio3.absolutePath,
                audioDurationMs = 1800L,
                trimStartMs = 0L,
                trimEndMs = 2000L,
                audioOffsetMs = -200L
            )
        )

        val outputDir = tempFolder.newFolder("jianying_out")
        val exporter = JianyingDraftExporter()
        val draftDir = exporter.exportDraftBundle(project, episode, shots, outputDir)

        val contentJson = Json.parseToJsonElement(
            File(draftDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject
        val metaJson = Json.parseToJsonElement(
            File(draftDir, "draft_meta_info.json").readText(Charsets.UTF_8)
        ).jsonObject

        // Cumulative trimmed duration: 2500ms + 3000ms + 2000ms = 7500ms = 7_500_000us
        assertEquals(7_500_000L, contentJson["duration"]!!.jsonPrimitive.long)
        assertEquals(7_500_000L, metaJson["tm_duration"]!!.jsonPrimitive.long)

        val tracks = contentJson["tracks"]!!.jsonArray
        val videoSegments = tracks.first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_video_0" }
            .jsonObject["segments"]!!.jsonArray
        val audioSegments = tracks.first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_audio_0" }
            .jsonObject["segments"]!!.jsonArray
        val textSegments = tracks.first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_text_0" }
            .jsonObject["segments"]!!.jsonArray

        assertEquals(3, videoSegments.size)
        // Video 1
        assertEquals(500_000L, videoSegments[0].jsonObject["source_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(2_500_000L, videoSegments[0].jsonObject["source_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)
        assertEquals(0L, videoSegments[0].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(2_500_000L, videoSegments[0].jsonObject["target_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)
        // Video 2
        assertEquals(1_000_000L, videoSegments[1].jsonObject["source_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(3_000_000L, videoSegments[1].jsonObject["source_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)
        assertEquals(2_500_000L, videoSegments[1].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(3_000_000L, videoSegments[1].jsonObject["target_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)
        // Video 3
        assertEquals(0L, videoSegments[2].jsonObject["source_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(2_000_000L, videoSegments[2].jsonObject["source_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)
        assertEquals(5_500_000L, videoSegments[2].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(2_000_000L, videoSegments[2].jsonObject["target_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)

        // Positive offsets delay audio; negative offsets trim the source range within each shot.
        assertEquals(3, audioSegments.size)
        assertEquals(0L, audioSegments[0].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(2_850_000L, audioSegments[1].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(5_500_000L, audioSegments[2].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(200_000L, audioSegments[2].jsonObject["source_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)

        // Text segments align with trimmed timeline cursor
        assertEquals(0L, textSegments[0].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(2_500_000L, textSegments[0].jsonObject["target_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)
        assertEquals(2_500_000L, textSegments[1].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(5_500_000L, textSegments[2].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)

        // Text materials reflect SUSPENSE_RED preset
        val textMaterials = contentJson["materials"]!!.jsonObject["texts"]!!.jsonArray
        assertEquals(3, textMaterials.size)
        for (mat in textMaterials) {
            assertEquals(SubtitleStylePreset.SUSPENSE_RED.id, mat.jsonObject["style_preset"]!!.jsonPrimitive.content)
            assertEquals("#FFFFFF", mat.jsonObject["fill_color"]!!.jsonPrimitive.content)
        }

        // Verify ANCIENT_AMBER preset export as well
        val amberEpisode = episode.copy(id = "ep_amber", subtitleStyleId = SubtitleStylePreset.ANCIENT_AMBER.id)
        val amberDir = exporter.exportDraftBundle(project, amberEpisode, shots.take(1), outputDir)
        val amberContent = Json.parseToJsonElement(
            File(amberDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject
        val amberText = amberContent["materials"]!!.jsonObject["texts"]!!.jsonArray.first().jsonObject
        assertEquals(SubtitleStylePreset.ANCIENT_AMBER.id, amberText["style_preset"]!!.jsonPrimitive.content)
        assertEquals("#FDE68A", amberText["fill_color"]!!.jsonPrimitive.content)
    }

    // --- Test WAV helpers ---

    private fun createDeterministicPcm16Mono(sampleRate: Int, durationMs: Long): ByteArray {
        val sampleCount = ((sampleRate.toLong() * durationMs) / 1000L).toInt()
        val buf = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            val sample = (((i % 200) - 100) * 120 + 7).toShort()
            buf.putShort(sample)
        }
        return buf.array()
    }

    private fun writePcm16MonoWav(file: File, sampleRate: Int, pcmData: ByteArray) {
        val channels = 1
        val bitsPerSample = 16
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val dataSize = pcmData.size
        val riffChunkSize = 36 + dataSize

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

    private fun assertValidWavHeader(bytes: ByteArray, expectedDataSize: Int) {
        assertTrue("WAV file should be at least 44 bytes", bytes.size >= 44)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

        val header = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + expectedDataSize, header.getInt(4))
        assertEquals(expectedDataSize, header.getInt(40))
        assertEquals(44 + expectedDataSize, bytes.size)
    }
}
