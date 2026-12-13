package com.huangguo.drama.media

import com.huangguo.drama.data.local.ShotSfxMixSpec
import com.huangguo.drama.data.local.ShotSfxMixStore
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.sqrt

class Wave10SegmentedBgmAndSfxOffsetTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- 1. ShotSfxMixStore CRUD, atomic persistence, corruption resilience & concurrency ---

    @Test
    fun shotSfxMixStore_crudAtomicPersistenceAndNormalization() {
        val sidecarDir = tempFolder.newFolder("sidecar_root")
        val store = ShotSfxMixStore(sidecarDir)

        // Default returned when absent or blank
        assertEquals(ShotSfxMixSpec(0L, 0.85f), store.getSpec("shot_missing"))
        assertEquals(ShotSfxMixSpec(0L, 0.85f), store.getSpec("   "))
        assertTrue(store.getAllSpecs().isEmpty())

        // Create & normalize values
        val saved1 = store.setSpec("shot_1", ShotSfxMixSpec(sfxOffsetMs = 450L, sfxGain = 1.25f))
        val saved2 = store.setSpec("shot_2", ShotSfxMixSpec(sfxOffsetMs = -200L, sfxGain = 3.5f))
        val saved3 = store.setSpec("shot_3", ShotSfxMixSpec(sfxOffsetMs = 900L, sfxGain = Float.NaN))

        assertEquals(ShotSfxMixSpec(450L, 1.25f), saved1)
        assertEquals(ShotSfxMixSpec(-200L, 2.0f), saved2)
        assertEquals(ShotSfxMixSpec(900L, 0.85f), saved3)

        val storageFile = File(sidecarDir, ShotSfxMixStore.DEFAULT_FILE_NAME)
        assertTrue("shot_sfx_mix.json should exist", storageFile.exists())
        val leftoverTmps = sidecarDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("No temp files should remain after atomic writes", leftoverTmps.isEmpty())

        // Reload from fresh store instance to verify disk persistence
        val reloadedStore = ShotSfxMixStore(sidecarDir)
        assertEquals(3, reloadedStore.getAllSpecs().size)
        assertEquals(ShotSfxMixSpec(450L, 1.25f), reloadedStore.getSpec("shot_1"))
        assertEquals(ShotSfxMixSpec(-200L, 2.0f), reloadedStore.getSpec("shot_2"))
        assertEquals(ShotSfxMixSpec(900L, 0.85f), reloadedStore.getSpec("shot_3"))

        // Remove subset of shots
        val removedCount = reloadedStore.removeShots(listOf("shot_2", "non_existent"))
        assertEquals(1, removedCount)
        assertEquals(2, reloadedStore.getAllSpecs().size)
        assertEquals(ShotSfxMixSpec(0L, 0.85f), reloadedStore.getSpec("shot_2"))
        assertEquals(ShotSfxMixSpec(450L, 1.25f), reloadedStore.getSpec("shot_1"))

        // Corrupt JSON degrades gracefully to empty map
        storageFile.writeText("{corrupt_json_payload", Charsets.UTF_8)
        assertTrue(reloadedStore.getAllSpecs().isEmpty())
        assertEquals(ShotSfxMixSpec(0L, 0.85f), reloadedStore.getSpec("shot_1"))
    }

    @Test
    fun shotSfxMixStore_handlesConcurrentWritesSafely() {
        val sidecarDir = tempFolder.newFolder("sidecar_concurrent")
        val store = ShotSfxMixStore(sidecarDir)
        val threads = 6
        val perThread = 5
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        try {
            for (t in 0 until threads) {
                pool.submit {
                    try {
                        for (i in 0 until perThread) {
                            store.setSpec(
                                "shot_${t}_$i",
                                ShotSfxMixSpec(sfxOffsetMs = (t * 100 + i * 10).toLong(), sfxGain = 0.75f)
                            )
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        val all = ShotSfxMixStore(sidecarDir).getAllSpecs()
        assertEquals(threads * perThread, all.size)
        assertEquals(240L, all["shot_2_4"]?.sfxOffsetMs)
    }

    // --- 2. BuiltInSfxSynthesizer.mixSfxIntoWav with sfxOffsetMs ---

    @Test
    fun mixSfxIntoWav_respectsOffsetMsLeavesEarlySamplesUntouchedAndClampsOverflow() {
        val outDir = tempFolder.newFolder("sfx_offset_test")
        val sampleRate = 16_000
        val baseSilence = File(outDir, "base_2000ms.wav")
        writeSilencePcm16Wav(baseSilence, durationMs = 2_000L, sampleRate = sampleRate)

        val sfxWav = File(outDir, "sfx_slap.wav")
        assertNotNull(BuiltInSfxSynthesizer.generateSfxWav(SfxCueType.SLAP, sfxWav))

        // Offset = 600ms -> first 600ms (9600 samples) must stay exactly 0; 600ms..1080ms has SFX energy
        val mixedOffset = File(outDir, "mixed_offset_600.wav")
        BuiltInSfxSynthesizer.mixSfxIntoWav(
            baseWav = baseSilence,
            sfxWav = sfxWav,
            outputFile = mixedOffset,
            sfxGain = 0.9f,
            sfxOffsetMs = 600L
        )

        val samples = readPcm16MonoSamples(mixedOffset)
        assertEquals(sampleRate * 2, samples.size)

        val offsetFrame = (600L * sampleRate / 1000L).toInt()
        for (i in 0 until offsetFrame) {
            assertEquals("Sample $i before sfxOffsetMs should remain untouched", 0, samples[i].toInt())
        }

        var sumSq = 0.0
        var peak = 0
        val sfxWindowEnd = (offsetFrame + (480L * sampleRate / 1000L).toInt()).coerceAtMost(samples.size)
        for (i in offsetFrame until sfxWindowEnd) {
            val v = samples[i].toInt()
            val a = abs(v)
            if (a > peak) peak = a
            sumSq += v.toDouble() * v.toDouble()
        }
        val rms = sqrt(sumSq / (sfxWindowEnd - offsetFrame).toDouble())
        assertTrue("Offset region RMS should contain significant SFX energy (got $rms)", rms > 400.0)
        assertTrue("Offset region peak should be strong (got $peak)", peak > 3_000)

        // Tail beyond base length: offset = 1850ms on 2000ms base must clamp cleanly without OOB
        val mixedNearEnd = File(outDir, "mixed_near_end.wav")
        BuiltInSfxSynthesizer.mixSfxIntoWav(
            baseWav = baseSilence,
            sfxWav = sfxWav,
            outputFile = mixedNearEnd,
            sfxGain = 0.85f,
            sfxOffsetMs = 1_850L
        )
        val nearEndSamples = readPcm16MonoSamples(mixedNearEnd)
        assertEquals(sampleRate * 2, nearEndSamples.size)
        val nearEndStart = (1_850L * sampleRate / 1000L).toInt()
        for (i in 0 until nearEndStart) {
            assertEquals(0, nearEndSamples[i].toInt())
        }
        var nearEndPeak = 0
        for (i in nearEndStart until nearEndSamples.size) {
            val a = abs(nearEndSamples[i].toInt())
            if (a > nearEndPeak) nearEndPeak = a
        }
        assertTrue("Clamped tail window should still contain SFX energy", nearEndPeak > 2_000)

        // Offset exceeding base duration must also clamp cleanly without throwing
        val mixedPastEnd = File(outDir, "mixed_past_end.wav")
        BuiltInSfxSynthesizer.mixSfxIntoWav(
            baseWav = baseSilence,
            sfxWav = sfxWav,
            outputFile = mixedPastEnd,
            sfxGain = 0.85f,
            sfxOffsetMs = 10_000L
        )
        assertTrue(readPcm16MonoSamples(mixedPastEnd).all { it.toInt() == 0 })
        val trimmed = File(outDir, "trimmed.wav")
        BuiltInSfxSynthesizer.mixSfxIntoWav(baseSilence, sfxWav, trimmed, sfxGain = 0.9f, sfxOffsetMs = -100L)
        val skip = sampleRate / 10
        assertTrue(readPcm16MonoSamples(trimmed).take(skip) == samples.drop(offsetFrame + skip).take(skip))
    }

    // --- 3. BuiltInBgmSynthesizer emotion mapping & segmented crossfade WAV ---

    @Test
    fun mapEmotionMoodToBgmPreset_mapsChineseAndEnglishKeywordsAndFallbacks() {
        assertEquals(BgmMoodPreset.TENSE_SUSPENSE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("紧张对峙"))
        assertEquals(BgmMoodPreset.TENSE_SUSPENSE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("悬疑诡异"))
        assertEquals(BgmMoodPreset.TENSE_SUSPENSE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("dark suspense"))

        assertEquals(BgmMoodPreset.EPIC_REVENGE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("愤怒爆发"))
        assertEquals(BgmMoodPreset.EPIC_REVENGE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("热血复仇"))
        assertEquals(BgmMoodPreset.EPIC_REVENGE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("heroic revenge climax"))

        assertEquals(BgmMoodPreset.SWEET_ROMANCE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("甜蜜温柔"))
        assertEquals(BgmMoodPreset.SWEET_ROMANCE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("沉静抒情"))
        assertEquals(BgmMoodPreset.SWEET_ROMANCE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("gentle romantic"))

        assertEquals(BgmMoodPreset.CYBER_PULSE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("赛博科技未来"))
        assertEquals(BgmMoodPreset.CYBER_PULSE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("futuristic neon synth"))

        // Direct ID and fallback
        assertEquals(BgmMoodPreset.EPIC_REVENGE, BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("epic"))
        assertEquals(
            BgmMoodPreset.SWEET_ROMANCE,
            BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("   ", fallback = BgmMoodPreset.SWEET_ROMANCE)
        )
        assertEquals(
            BgmMoodPreset.CYBER_PULSE,
            BuiltInBgmSynthesizer.mapEmotionMoodToBgmPreset("unknown_mood", fallback = BgmMoodPreset.CYBER_PULSE)
        )
    }

    @Test
    fun generateSegmentedMoodWav_mergesConsecutivePresetsAndAppliesSmoothCrossfade() {
        val outDir = tempFolder.newFolder("bgm_segmented_test")
        val outFile = File(outDir, "segmented_bgm.wav")

        // Consecutive TENSE_SUSPENSE segments (1500ms + 1500ms = 3000ms) -> EPIC_REVENGE (3000ms) -> SWEET_ROMANCE (2000ms)
        val segments = listOf(
            BgmMoodSegment(BgmMoodPreset.TENSE_SUSPENSE, 1_500L),
            BgmMoodSegment(BgmMoodPreset.TENSE_SUSPENSE, 1_500L),
            BgmMoodSegment(BgmMoodPreset.EPIC_REVENGE, 3_000L),
            BgmMoodSegment(BgmMoodPreset.SWEET_ROMANCE, 2_000L)
        )

        val result = BuiltInBgmSynthesizer.generateSegmentedMoodWav(
            segments = segments,
            crossfadeMs = 1_200L,
            outputFile = outFile
        )
        assertEquals(outFile.absolutePath, result.absolutePath)
        assertTrue(outFile.exists())

        val bytes = outFile.readBytes()
        assertTrue(bytes.size > 44)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

        val header = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val sampleRate = header.getInt(24)
        val byteRate = header.getInt(28)
        val dataSize = header.getInt(40)
        assertEquals(16_000, sampleRate)
        assertEquals(32_000, byteRate)
        assertEquals(44 + dataSize, bytes.size)
        assertEquals(36 + dataSize, header.getInt(4))

        val durationMs = (dataSize.toLong() * 1000L) / byteRate.toLong()
        assertEquals("Total duration should equal sum of segments (8000ms)", 8_000L, durationMs)

        val samples = readPcm16MonoSamples(outFile)
        // Verify each segment region has real synthesized audio energy
        assertTrue("Segment 1 RMS > 500", computeRms(samples, 8_000, 32_000) > 500.0)
        assertTrue("Segment 2 RMS > 500", computeRms(samples, 56_000, 80_000) > 500.0)
        assertTrue("Segment 3 RMS > 500", computeRms(samples, 104_000, 120_000) > 500.0)

        // Verify smooth equal-power crossfade around boundary at 3000ms (sample 48_000):
        // no abrupt full-scale step/click discontinuity right across the boundary
        val boundary = 48_000
        var maxBoundaryStep = 0
        for (i in (boundary - 32) until (boundary + 32)) {
            val step = abs(samples[i].toInt() - samples[i - 1].toInt())
            if (step > maxBoundaryStep) maxBoundaryStep = step
        }
        assertTrue(
            "Crossfade boundary should transition smoothly without harsh click (maxStep=$maxBoundaryStep)",
            maxBoundaryStep < 12_000
        )
    }

    @Test
    fun generateSegmentedMoodWav_supportsLongEpisodeBeyond120Seconds() {
        val outDir = tempFolder.newFolder("bgm_long_test")
        val outFile = File(outDir, "long_episode_bgm.wav")

        val segments = listOf(
            BgmMoodSegment(BgmMoodPreset.TENSE_SUSPENSE, 70_000L),
            BgmMoodSegment(BgmMoodPreset.EPIC_REVENGE, 80_000L)
        )
        BuiltInBgmSynthesizer.generateSegmentedMoodWav(
            segments = segments,
            crossfadeMs = 1_200L,
            outputFile = outFile
        )

        val header = ByteBuffer.wrap(outFile.readBytes(), 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val byteRate = header.getInt(28).toLong()
        val dataSize = header.getInt(40).toLong()
        val durationMs = (dataSize * 1000L) / byteRate
        assertEquals(150_000L, durationMs)
    }

    // --- 4. JianyingDraftExporter SFX offset/volume & multi-speaker subtitle prefix ---

    @Test
    fun jianyingDraftExporter_appliesSfxOffsetVolumeAndPreservesMultiSpeakerDialoguePrefix() {
        val project = DramaProject(
            id = "proj_w10",
            title = "风起云涌",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "双人对峙",
            aspectRatio = "16:9"
        )
        val episode = Episode(
            id = "ep_w10",
            projectId = project.id,
            episodeNumber = 1,
            title = "暗夜交锋",
            synopsis = "主角与反派对峙"
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_hero",
                projectId = project.id,
                name = "林渊",
                roleTag = "男主",
                appearancePrompt = "黑风衣",
                wardrobePrompt = "长风衣"
            ),
            CharacterAsset(
                id = "char_rival",
                projectId = project.id,
                name = "苏清月",
                roleTag = "女主",
                appearancePrompt = "红裙",
                wardrobePrompt = "礼服"
            )
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_multi_speaker",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                characterIds = listOf("char_hero", "char_rival"),
                visualPrompt = "雨夜拔剑对峙",
                dialogue = "苏清月：你终于来了！\n林渊：我一直都在。",
                sfxCue = SfxCueType.SLAP.id,
                durationSeconds = 4
            ),
            StoryboardShot(
                id = "shot_plain_dialogue",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                characterIds = listOf("char_hero"),
                visualPrompt = "特写转身",
                dialogue = "真相就在今夜揭晓。",
                sfxCue = SfxCueType.NONE.id,
                durationSeconds = 3
            )
        )

        val sfxMixSpecs = mapOf(
            "shot_multi_speaker" to ShotSfxMixSpec(sfxOffsetMs = 650L, sfxGain = 1.35f)
        )

        val exporter = JianyingDraftExporter()

        // 1) Single-episode bundle check
        val bundleOutDir = tempFolder.newFolder("jy_bundle_out")
        val draftDir = exporter.exportDraftBundle(
            project = project,
            episode = episode,
            shots = shots,
            outputDir = bundleOutDir,
            sfxMixSpecs = sfxMixSpecs
        )
        val bundleContent = Json.parseToJsonElement(
            File(draftDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject
        val bundleSfxTrack = bundleContent["tracks"]!!.jsonArray
            .first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_sfx_0" }
            .jsonObject
        val bundleSfxSeg = bundleSfxTrack["segments"]!!.jsonArray.first().jsonObject
        assertEquals(650_000L, bundleSfxSeg["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(1.35, bundleSfxSeg["volume"]!!.jsonPrimitive.double, 0.001)

        // 2) Multi-chapter ZIP check (SFX offset/volume + multi-speaker prefix preservation)
        val multiZip = File(tempFolder.newFolder("jy_multi_out"), "multi_w10.zip")
        exporter.exportMultiChapterJianyingDraft(
            project = project,
            chapters = listOf(episode to shots),
            outputZipFile = multiZip,
            characters = characters,
            sfxMixSpecs = sfxMixSpecs
        )
        assertTrue(multiZip.exists())

        val multiContentText = ZipFile(multiZip).use { zip ->
            val entry = zip.getEntry("draft_content.json")
            assertNotNull(entry)
            zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).readText()
        }
        val multiContent = Json.parseToJsonElement(multiContentText).jsonObject
        val multiSfxTrack = multiContent["tracks"]!!.jsonArray
            .first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_sfx_0" }
            .jsonObject
        val multiSfxSeg = multiSfxTrack["segments"]!!.jsonArray.first().jsonObject
        assertEquals(650_000L, multiSfxSeg["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(1.35, multiSfxSeg["volume"]!!.jsonPrimitive.double, 0.001)

        val textMaterials = multiContent["materials"]!!.jsonObject["texts"]!!.jsonArray
        assertEquals(2, textMaterials.size)

        val multiSpeakerRichText = Json.parseToJsonElement(
            textMaterials[0].jsonObject["content"]!!.jsonPrimitive.content
        ).jsonObject["text"]!!.jsonPrimitive.content
        assertEquals("苏清月：你终于来了！\n林渊：我一直都在。", multiSpeakerRichText)
        assertFalse(
            "Should not double-prepend speakerPrefix when dialogue already starts with a speaker prefix",
            multiSpeakerRichText.startsWith("林渊：苏清月：")
        )

        val plainDialogueRichText = Json.parseToJsonElement(
            textMaterials[1].jsonObject["content"]!!.jsonPrimitive.content
        ).jsonObject["text"]!!.jsonPrimitive.content
        assertEquals("林渊：真相就在今夜揭晓。", plainDialogueRichText)
    }

    // --- Helpers ---

    private fun writeSilencePcm16Wav(file: File, durationMs: Long, sampleRate: Int = 16_000) {
        val totalSamples = ((sampleRate.toLong() * durationMs) / 1000L).toInt()
        val dataSize = totalSamples * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        FileOutputStream(file).use { fos ->
            fos.write(header)
            fos.write(ByteArray(dataSize))
        }
    }

    private fun readPcm16MonoSamples(wavFile: File): ShortArray {
        val bytes = wavFile.readBytes()
        val header = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val dataSize = header.getInt(40)
        val sampleCount = dataSize / 2
        val pcm = ByteBuffer.wrap(bytes, 44, dataSize).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(sampleCount) { pcm.short }
    }

    private fun computeRms(samples: ShortArray, start: Int, end: Int): Double {
        var sumSq = 0.0
        val count = (end - start).coerceAtLeast(1)
        for (i in start until end) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / count.toDouble())
    }
}
