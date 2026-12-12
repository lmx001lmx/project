package com.huangguo.drama.media

import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.xml.parsers.DocumentBuilderFactory

class Wave13MediaExportAndPosterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun finalizeOutputFile_preservesExistingOutputWhenCopyFails() {
        val originalBytes = "EXISTING_GOOD_EPISODE_MP4".toByteArray()
        val existingOut = File(tempFolder.root, "episode_existing.mp4").apply {
            writeBytes(originalBytes)
        }
        val workingTmp = File(tempFolder.root, ".tmp_compose_new.mp4").apply {
            writeBytes("NEW_EPISODE_PAYLOAD".toByteArray())
        }

        try {
            EpisodeMediaComposer.finalizeOutputFile(
                workingOutputFile = workingTmp,
                outputFile = existingOut,
                renameAction = { _, _ -> false },
                copyAction = { _, dst ->
                    dst.writeBytes("PARTIAL".toByteArray())
                    throw IOException("Simulated ENOSPC during staging copy")
                }
            )
            fail("Expected IOException when staging copy fails")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("Simulated ENOSPC"))
        }

        assertTrue("Existing outputFile must survive copy failure", existingOut.exists())
        assertArrayEquals(
            "Existing outputFile content must remain untouched",
            originalBytes,
            existingOut.readBytes()
        )
        assertFalse("Working temp file must be cleaned up on failure", workingTmp.exists())
        val leftoverStages = tempFolder.root.listFiles().orEmpty()
            .filter { it.name.startsWith(".tmp_stage_") }
        assertTrue("Staged temp file must be cleaned up on failure", leftoverStages.isEmpty())
    }

    @Test
    fun finalizeMergedOutputFile_preservesExistingOutputWhenCopyFailsAndReplacesAtomicallyOnSuccess() {
        val originalBytes = "OLD_MERGED_VIDEO".toByteArray()
        val existingOut = File(tempFolder.root, "merged_existing.mp4").apply {
            writeBytes(originalBytes)
        }
        val failingTmp = File(tempFolder.root, ".tmp_merge_fail.mp4").apply {
            writeBytes("BROKEN_REPLACEMENT".toByteArray())
        }

        try {
            EpisodeVideoAssembler.finalizeMergedOutputFile(
                workingOutputFile = failingTmp,
                outputFile = existingOut,
                renameAction = { _, _ -> false },
                copyAction = { _, _ -> throw IOException("Disk full") }
            )
            fail("Expected IOException on copy failure")
        } catch (_: IOException) {
            // expected
        }
        assertArrayEquals(originalBytes, existingOut.readBytes())
        assertFalse(failingTmp.exists())

        val goodTmp = File(tempFolder.root, ".tmp_merge_ok.mp4").apply {
            writeBytes("NEW_MERGED_VIDEO".toByteArray())
        }
        val replaced = EpisodeVideoAssembler.finalizeMergedOutputFile(
            workingOutputFile = goodTmp,
            outputFile = existingOut,
            renameAction = { _, _ -> false }
        )
        assertEquals(existingOut.absolutePath, replaced.absolutePath)
        assertEquals("NEW_MERGED_VIDEO", existingOut.readText())
        assertFalse(goodTmp.exists())
    }

    @Test
    fun computeEndCardOverlayScale_fitsBothWidthAndHeightFor21By9WithoutClipping() {
        // 21:9 1280x540 canvas with 1280x720 end card: height ratio 540/720 = 0.75 prevents top/bottom clipping
        val cinema720Scale = EpisodeMediaComposer.computeEndCardOverlayScale(
            referenceWidth = 1280,
            referenceHeight = 540,
            endCardWidth = 1280,
            endCardHeight = 720
        )
        assertEquals(0.75f, cinema720Scale, 0.0001f)

        // 21:9 2560x1080 canvas with 1920x1080 end card: height ratio 1.0 < width ratio 1.333
        val cinema1080Scale = EpisodeMediaComposer.computeEndCardOverlayScale(
            referenceWidth = 2560,
            referenceHeight = 1080,
            endCardWidth = 1920,
            endCardHeight = 1080
        )
        assertEquals(1.0f, cinema1080Scale, 0.0001f)

        // Extreme ratios stay within [0.5f, 3.0f]
        val clampedLow = EpisodeMediaComposer.computeEndCardOverlayScale(
            referenceWidth = 400,
            referenceHeight = 200,
            endCardWidth = 1920,
            endCardHeight = 1080
        )
        assertEquals(0.5f, clampedLow, 0.0001f)

        val clampedHigh = EpisodeMediaComposer.computeEndCardOverlayScale(
            referenceWidth = 7680,
            referenceHeight = 4320,
            endCardWidth = 1280,
            endCardHeight = 720
        )
        assertEquals(3.0f, clampedHigh, 0.0001f)
    }

    @Test
    fun renderFingerprintCache_repoAndComposerSignaturesMatch() {
        val videoFile = File(tempFolder.root, "seg1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val segments = listOf(ShotRenderSegment(videoFile = videoFile, durationMs = 3000L))
        val watermarkSig = EpisodeMediaComposer.buildWatermarkSignature("黄果影业")
        val chapterCardSig = EpisodeMediaComposer.buildChapterCardSignature(titleText = "第一集 · 惊雷")

        val fpRepo = RenderFingerprintCache.computeFingerprint(
            segments = segments,
            coldOpenTitleText = "第一集 · 惊雷",
            watermarkText = "黄果影业",
            watermarkSignature = watermarkSig,
            chapterCardSignature = chapterCardSig
        )
        val fpComposer = RenderFingerprintCache.computeFingerprint(
            segments = segments,
            coldOpenTitleText = "第一集 · 惊雷",
            watermarkText = "黄果影业",
            watermarkSignature = "黄果影业|BOTTOM_RIGHT|${0.65f.toRawBits()}",
            chapterCardSignature = "第一集 · 惊雷||3000"
        )
        assertEquals(fpComposer, fpRepo)
    }

    @Test
    fun fcpxml_probesSilentVideoVoiceoverWavDurationAndLoopsShortBgm() {
        val mediaDir = tempFolder.newFolder("fcp_w13_media")
        val silentVideo = File(mediaDir, "silent_shot.mp4").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        }
        // 2-second 16kHz mono 16-bit PCM WAV for voiceover (shot.audioDurationMs = 0L -> must probe WAV!)
        val voiceWav = createPcmWavFile(File(mediaDir, "voice_2s.wav"), durationMs = 2000L)
        // 4-second PCM WAV for BGM across a 10-second chapter -> must loop 4s + 4s + 2s
        val shortBgmWav = createPcmWavFile(File(mediaDir, "bgm_4s.wav"), durationMs = 4000L)

        val project = DramaProjectEntity(
            id = "proj_w13",
            title = "Wave13 测试剧",
            genreName = "GOD_OF_WAR",
            logline = "测试简介",
            visualStyle = "电影质感",
            aspectRatio = "16:9",
            defaultProviderId = "default",
            coverColorStart = 0xFF111111,
            coverColorEnd = 0xFF222222,
            isPublishedToTheater = false,
            updatedAt = 1_700_000_000_000L
        )
        val episode = EpisodeEntity(
            id = "ep_w13",
            projectId = project.id,
            episodeNumber = 1,
            title = "无声与循环",
            synopsis = "第1集剧情简介",
            hookEnding = "",
            exportedVideoPath = "",
            exportedAt = 0L,
            bgmStyle = "none"
        )
        val shots = listOf(
            StoryboardShotEntity(
                id = "shot_1",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                scaleName = "CLOSE_UP",
                cameraMovementName = "PUSH_IN",
                characterIdsJson = "[]",
                visualPrompt = "雨夜街头",
                dialogue = "两秒台词",
                emotionMood = "紧张",
                durationSeconds = 5,
                firstFrameUrl = "",
                lastFrameUrl = "",
                providerId = "default",
                modelName = "mock",
                statusName = "COMPLETED",
                progressPercent = 100,
                remoteTaskId = "",
                remoteVideoUrl = "",
                localVideoPath = silentVideo.absolutePath,
                errorMessage = "",
                updatedAt = 1_700_000_000_000L,
                localAudioPath = voiceWav.absolutePath,
                audioDurationMs = 0L,
                sfxCue = "none"
            ),
            StoryboardShotEntity(
                id = "shot_2",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                scaleName = "WIDE",
                cameraMovementName = "STATIC",
                characterIdsJson = "[]",
                visualPrompt = "霓虹天台",
                dialogue = "",
                emotionMood = "平静",
                durationSeconds = 6,
                trimStartMs = 1000L,
                firstFrameUrl = "",
                lastFrameUrl = "",
                providerId = "default",
                modelName = "mock",
                statusName = "COMPLETED",
                progressPercent = 100,
                remoteTaskId = "",
                remoteVideoUrl = "",
                localVideoPath = silentVideo.absolutePath,
                errorMessage = "",
                updatedAt = 1_700_000_000_000L,
                localAudioPath = "",
                audioDurationMs = 0L,
                sfxCue = "none"
            )
        )

        val outFile = File(tempFolder.newFolder("fcp_w13_out"), "wave13.fcpxml")
        val exporter = FcpXmlTimelineExporter(videoHasAudioProbe = { false })
        exporter.exportEpisodeFcpXml(
            project = project,
            episode = episode,
            shots = shots,
            reviewNotes = emptyList(),
            outputFile = outFile,
            options = FcpXmlExportOptions(
                frameRate = 24,
                width = 1920,
                height = 1080,
                includeReviewMarkers = false,
                includeBgmAndSfxTracks = true
            ),
            bgmFile = shortBgmWav
        )

        val doc = parseXml(outFile.readText(Charsets.UTF_8))
        val root = doc.documentElement
        val resources = root.getElementsByTagName("resources").item(0) as Element
        val assets = directChildElements(resources, "asset")

        // 1. Silent video asset must have hasVideo="1" and hasAudio="0" (no audioSources attr)
        val videoAsset = assets.first { it.getAttribute("name") == silentVideo.name }
        assertEquals("1", videoAsset.getAttribute("hasVideo"))
        assertEquals("0", videoAsset.getAttribute("hasAudio"))
        assertFalse(videoAsset.hasAttribute("audioSources"))

        // 2. Voiceover WAV asset must use probed 2s duration instead of 5s shot duration
        val voiceAsset = assets.first { it.getAttribute("name") == voiceWav.name }
        assertEquals("2s", voiceAsset.getAttribute("duration"))

        // 3. BGM asset must have real 4s duration (not stretched 10s)
        val bgmAsset = assets.first { it.getAttribute("name") == shortBgmWav.name }
        assertEquals("4s", bgmAsset.getAttribute("duration"))

        // 4. Loops start at timeline 0s, 4s, 8s. The last starts 3s into the trimmed second shot.
        val spine = root.getElementsByTagName("spine").item(0) as Element
        val spineClips = directChildElements(spine, "asset-clip")
        assertEquals(2, spineClips.size)

        val attached = directChildElements(spineClips[0], "asset-clip")
        val dialogueClips = attached.filter { it.getAttribute("lane") == "1" && it.getAttribute("audioRole") == "dialogue" }
        assertEquals(1, dialogueClips.size)
        assertEquals("2s", dialogueClips[0].getAttribute("duration"))

        val bgmClips = attached.filter { it.getAttribute("lane") == "2" && it.getAttribute("audioRole") == "music" }
        assertEquals(2, bgmClips.size)
        assertEquals("0s", bgmClips[0].getAttribute("offset"))
        assertEquals("4s", bgmClips[0].getAttribute("duration"))
        assertEquals("4s", bgmClips[1].getAttribute("offset"))
        assertEquals("4s", bgmClips[1].getAttribute("duration"))
        val lastLoop = directChildElements(spineClips[1], "asset-clip").single()
        assertEquals("music", lastLoop.getAttribute("audioRole"))
        assertEquals("4s", lastLoop.getAttribute("offset"))
        assertEquals("2s", lastLoop.getAttribute("duration"))
    }

    private fun createPcmWavFile(
        target: File,
        durationMs: Long,
        sampleRate: Int = 16_000,
        channels: Int = 1,
        bitsPerSample: Int = 16
    ): File {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val dataSize = ((byteRate.toLong() * durationMs) / 1000L).toInt()
        val chunkSize = 36 + dataSize
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * (bitsPerSample / 8)).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        target.outputStream().use { out ->
            out.write(header)
            out.write(ByteArray(dataSize))
        }
        return target
    }

    private fun parseXml(xml: String) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
    }.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))

    private fun directChildElements(parent: Element, tagName: String): List<Element> {
        val list = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.tagName == tagName) {
                list += node
            }
        }
        return list
    }
}
