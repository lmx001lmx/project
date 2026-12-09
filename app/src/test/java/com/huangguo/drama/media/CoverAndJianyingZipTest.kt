package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
class CoverAndJianyingZipTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val pngSignature = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    @Test
    fun generateCoverPoster_gradientModeProducesValidPngWithExactSizeAndNoTmpResidue() {
        val outDir = tempFolder.newFolder("poster_gradient")
        val outputFile = File(outDir, "cover_ep1.png")

        val project = DramaProject(
            id = "proj_cover_1",
            title = "龙王归来之绝地逆袭",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "隐忍三年，今夜全城权贵俯首称臣！",
            coverColorStart = 0xFFFFB800,
            coverColorEnd = 0xFFEA580C
        )
        val episode = Episode(
            id = "ep_cover_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "暴雨夜退婚，真身曝光",
            synopsis = "主角在暴雨夜被退婚，随后亮出绝密身份。",
            hookEnding = "下一秒，百辆黑车同时鸣笛致敬！"
        )

        val result = DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = outputFile,
            backdropImageFile = null
        )

        assertEquals(outputFile.absolutePath, result.absolutePath)
        assertTrue("Generated poster PNG should exist", outputFile.exists())
        assertTrue("Generated poster PNG should be non-empty", outputFile.length() > 100L)
        assertNoTmpFiles(outDir)
        assertValidPngHeader(outputFile)

        val decoded = BitmapFactory.decodeFile(outputFile.absolutePath)
        assertNotNull("Poster PNG should be decodable by BitmapFactory", decoded)
        try {
            assertEquals(1080, decoded!!.width)
            assertEquals(1920, decoded.height)
        } finally {
            decoded?.recycle()
        }

        // Also verify custom size & logline fallback when hookEnding is blank
        val customOut = File(outDir, "cover_ep1_small.png")
        val episodeNoHook = episode.copy(hookEnding = "")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episodeNoHook,
            outputFile = customOut,
            backdropImageFile = null,
            width = 540,
            height = 960
        )
        assertNoTmpFiles(outDir)
        assertValidPngHeader(customOut)

        val decodedSmall = BitmapFactory.decodeFile(customOut.absolutePath)
        assertNotNull(decodedSmall)
        try {
            assertEquals(540, decodedSmall!!.width)
            assertEquals(960, decodedSmall.height)
        } finally {
            decodedSmall?.recycle()
        }
    }

    @Test
    fun generateCoverPoster_customBackdropModeProducesValidPngAndFallsBackOnCorruptBackdrop() {
        val outDir = tempFolder.newFolder("poster_backdrop")
        val backdropFile = File(outDir, "backdrop_landscape.png")

        // Create a real landscape PNG backdrop to exercise centerCrop + vignette masking
        val srcBitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(srcBitmap)
            canvas.drawColor(Color.rgb(28, 72, 128))
            FileOutputStream(backdropFile).use { out ->
                assertTrue(srcBitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            srcBitmap.recycle()
        }

        val project = DramaProject(
            id = "proj_cover_2",
            title = "千金的致命反击",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "假千金步步紧逼，真千金一纸股权书逆转乾坤"
        )
        val episode = Episode(
            id = "ep_cover_2",
            projectId = project.id,
            episodeNumber = 8,
            title = "宴会厅当众打脸",
            synopsis = "女主在订婚宴上公开监控录像。",
            hookEnding = "她冷笑一声：这块地皮，其实早就姓林了！"
        )

        val posterOut = File(outDir, "cover_with_backdrop.png")
        val generated = DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = posterOut,
            backdropImageFile = backdropFile,
            width = 1080,
            height = 1920
        )

        assertEquals(posterOut.absolutePath, generated.absolutePath)
        assertTrue(posterOut.exists() && posterOut.length() > 100L)
        assertNoTmpFiles(outDir)
        assertValidPngHeader(posterOut)

        val decoded = BitmapFactory.decodeFile(posterOut.absolutePath)
        assertNotNull(decoded)
        try {
            assertEquals(1080, decoded!!.width)
            assertEquals(1920, decoded.height)
        } finally {
            decoded?.recycle()
        }

        // Corrupt backdrop file should gracefully fall back to gradient background
        val corruptBackdrop = File(outDir, "corrupt.png").apply {
            writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05))
        }
        val fallbackOut = File(outDir, "cover_corrupt_fallback.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = fallbackOut,
            backdropImageFile = corruptBackdrop,
            width = 720,
            height = 1280
        )
        assertNoTmpFiles(outDir)
        assertValidPngHeader(fallbackOut)
        val decodedFallback = BitmapFactory.decodeFile(fallbackOut.absolutePath)
        assertNotNull(decodedFallback)
        try {
            assertEquals(720, decodedFallback!!.width)
            assertEquals(1280, decodedFallback.height)
        } finally {
            decodedFallback?.recycle()
        }
    }

    @Test
    fun exportDraftBundle_withBgmAndSfxShotsIncludesBgmAndSfxTracksAndMediaFiles() {
        val sourcesDir = tempFolder.newFolder("draft_sources")
        val video1 = File(sourcesDir, "v1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val video2 = File(sourcesDir, "v2.mp4").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        val video3 = File(sourcesDir, "v3.mp4").apply { writeBytes(byteArrayOf(9, 10, 11, 12)) }
        val voice1 = File(sourcesDir, "a1.mp3").apply { writeBytes(byteArrayOf(21, 22, 23, 24)) }
        val bgmFile = File(sourcesDir, "theme_bgm.wav").apply {
            writeBytes("RIFF____WAVEfmt ".toByteArray(Charsets.US_ASCII) + ByteArray(64) { 1 })
        }

        val project = DramaProject(
            id = "proj_jy_1",
            title = "绝世战神",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "一朝苏醒，横扫八方"
        )
        val episode = Episode(
            id = "ep_jy_1",
            projectId = project.id,
            episodeNumber = 3,
            title = "当众打脸反转",
            synopsis = "主角在宴会厅反击并揭晓身份。"
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_slap",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "女主冷冷抬手",
                dialogue = "这一巴掌，是替我母亲还给你的！",
                durationSeconds = 4,
                localVideoPath = video1.absolutePath,
                localAudioPath = voice1.absolutePath,
                audioDurationMs = 3600L,
                sfxCue = "slap"
            ),
            StoryboardShot(
                id = "shot_reversal",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "镜头骤推，剧情惊天反转，众人震惊",
                dialogue = "不可能！你竟然就是传说中的龙王身份！",
                durationSeconds = 5,
                localVideoPath = video2.absolutePath,
                sfxCue = ""
            ),
            StoryboardShot(
                id = "shot_calm",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 3,
                visualPrompt = "午后阳光洒在窗台",
                dialogue = "一切都结束了。",
                durationSeconds = 3,
                localVideoPath = video3.absolutePath,
                sfxCue = ""
            )
        )

        val outputDir = tempFolder.newFolder("draft_out")
        val exporter = JianyingDraftExporter()
        val draftDir = exporter.exportDraftBundle(
            project = project,
            episode = episode,
            shots = shots,
            outputDir = outputDir,
            bgmFile = bgmFile
        )

        val mediaDir = File(draftDir, "media")
        val exportedBgm = File(mediaDir, "bgm_track.wav")
        val exportedSfx1 = File(mediaDir, "sfx_1_shot_slap.wav")
        val exportedSfx2 = File(mediaDir, "sfx_2_shot_reversal.wav")
        val nonExistentSfx3 = File(mediaDir, "sfx_3_shot_calm.wav")

        assertTrue("BGM file should be copied to media/bgm_track.wav", exportedBgm.exists() && exportedBgm.length() > 0L)
        assertTrue("Explicit SFX WAV should be generated", exportedSfx1.exists() && exportedSfx1.length() > 44L)
        assertTrue("Inferred SFX WAV should be generated", exportedSfx2.exists() && exportedSfx2.length() > 44L)
        assertFalse("Neutral shot should not generate an SFX WAV", nonExistentSfx3.exists())
        assertEquals("RIFF", String(exportedSfx1.readBytes(), 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(exportedSfx2.readBytes(), 8, 4, Charsets.US_ASCII))

        val contentJson = Json.parseToJsonElement(
            File(draftDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject

        val expectedTotalUs = 12_000_000L // 4s + 5s + 3s
        assertEquals(expectedTotalUs, contentJson["duration"]!!.jsonPrimitive.long)

        val audioMaterials = contentJson["materials"]!!.jsonObject["audios"]!!.jsonArray
        val audioPaths = audioMaterials.map { it.jsonObject["path"]!!.jsonPrimitive.content }
        assertTrue("Audio materials should include BGM", "media/bgm_track.wav" in audioPaths)
        assertTrue("Audio materials should include shot 1 SFX", "media/sfx_1_shot_slap.wav" in audioPaths)
        assertTrue("Audio materials should include shot 2 SFX", "media/sfx_2_shot_reversal.wav" in audioPaths)

        val tracks = contentJson["tracks"]!!.jsonArray
        assertEquals(5, tracks.size)

        val bgmTrack = tracks.firstOrNull { it.jsonObject["id"]!!.jsonPrimitive.content == "track_bgm_0" }?.jsonObject
        assertNotNull("Expected dedicated BGM track", bgmTrack)
        assertEquals("audio", bgmTrack!!["type"]!!.jsonPrimitive.content)
        val bgmSegments = bgmTrack["segments"]!!.jsonArray
        assertEquals(1, bgmSegments.size)
        val bgmRange = bgmSegments[0].jsonObject["target_timerange"]!!.jsonObject
        assertEquals(0L, bgmRange["start"]!!.jsonPrimitive.long)
        assertEquals(expectedTotalUs, bgmRange["duration"]!!.jsonPrimitive.long)

        val sfxTrack = tracks.firstOrNull { it.jsonObject["id"]!!.jsonPrimitive.content == "track_sfx_0" }?.jsonObject
        assertNotNull("Expected dedicated SFX track", sfxTrack)
        assertEquals("audio", sfxTrack!!["type"]!!.jsonPrimitive.content)
        val sfxSegments = sfxTrack["segments"]!!.jsonArray
        assertEquals(2, sfxSegments.size)
        assertEquals(0L, sfxSegments[0].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(4_000_000L, sfxSegments[1].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
    }

    @Test
    fun exportDraftZip_packagesCompleteDraftAndExtractsCleanlyWithZipInputStream() {
        val sourcesDir = tempFolder.newFolder("zip_sources")
        val video1 = File(sourcesDir, "clip1.mp4").apply { writeBytes(byteArrayOf(11, 22, 33, 44, 55)) }
        val audio1 = File(sourcesDir, "voice1.mp3").apply { writeBytes(byteArrayOf(66, 77, 88, 99)) }
        val bgmFile = File(sourcesDir, "score.mp3").apply { writeBytes(byteArrayOf(10, 20, 30, 40, 50, 60)) }

        val project = DramaProject(
            id = "proj_zip_1",
            title = "豪门反转夜",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "真相藏在最后一张底牌里"
        )
        val episode = Episode(
            id = "ep_zip_01",
            projectId = project.id,
            episodeNumber = 1,
            title = "密室惊雷",
            synopsis = "主角推开密室之门，发现惊天真相。"
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_boom",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "红酒杯摔碎在地面，剧情瞬间反转",
                dialogue = "真相终于大白了！",
                durationSeconds = 5,
                localVideoPath = video1.absolutePath,
                localAudioPath = audio1.absolutePath,
                audioDurationMs = 4200L,
                sfxCue = ""
            )
        )

        val outputDir = tempFolder.newFolder("zip_out")
        val exporter = JianyingDraftExporter()
        val zipFile = exporter.exportDraftZip(
            project = project,
            episode = episode,
            shots = shots,
            outputDir = outputDir,
            bgmFile = bgmFile
        )

        assertEquals("jianying_ep_zip_01.zip", zipFile.name)
        assertTrue("ZIP file should exist", zipFile.exists())
        assertTrue("ZIP file should be non-empty", zipFile.length() > 0L)
        assertNoTmpFiles(outputDir)

        val extractedEntries = mutableMapOf<String, ByteArray>()
        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val baos = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        val read = zis.read(buffer)
                        if (read <= 0) break
                        baos.write(buffer, 0, read)
                    }
                    extractedEntries[entry.name] = baos.toByteArray()
                }
                zis.closeEntry()
            }
        }

        assertTrue("ZIP must contain draft_content.json", "draft_content.json" in extractedEntries)
        assertTrue("ZIP must contain draft_meta_info.json", "draft_meta_info.json" in extractedEntries)
        assertTrue("ZIP must contain media/bgm_track.mp3", "media/bgm_track.mp3" in extractedEntries)
        assertTrue("ZIP must contain media/shot_1_shot_boom.mp4", "media/shot_1_shot_boom.mp4" in extractedEntries)
        assertTrue("ZIP must contain media/audio_1_shot_boom.mp3", "media/audio_1_shot_boom.mp3" in extractedEntries)
        assertTrue("ZIP must contain media/sfx_1_shot_boom.wav", "media/sfx_1_shot_boom.wav" in extractedEntries)

        assertArrayEquals(bgmFile.readBytes(), extractedEntries["media/bgm_track.mp3"])
        assertArrayEquals(video1.readBytes(), extractedEntries["media/shot_1_shot_boom.mp4"])
        assertTrue(extractedEntries["media/sfx_1_shot_boom.wav"]!!.size > 44)

        val unzippedContent = Json.parseToJsonElement(
            String(extractedEntries["draft_content.json"]!!, Charsets.UTF_8)
        ).jsonObject
        val unzippedMeta = Json.parseToJsonElement(
            String(extractedEntries["draft_meta_info.json"]!!, Charsets.UTF_8)
        ).jsonObject

        assertEquals(5_000_000L, unzippedContent["duration"]!!.jsonPrimitive.long)
        assertEquals(5_000_000L, unzippedMeta["tm_duration"]!!.jsonPrimitive.long)
        val trackIds = unzippedContent["tracks"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertTrue("track_bgm_0" in trackIds)
        assertTrue("track_sfx_0" in trackIds)
    }

    private fun assertValidPngHeader(file: File) {
        val bytes = file.readBytes()
        assertTrue("PNG file too short: ${bytes.size}", bytes.size >= pngSignature.size)
        assertArrayEquals(pngSignature, bytes.copyOfRange(0, pngSignature.size))
    }

    private fun assertNoTmpFiles(dir: File) {
        val leftoverTmp = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("Unexpected .tmp files left behind: $leftoverTmp", leftoverTmp.isEmpty())
    }
}
