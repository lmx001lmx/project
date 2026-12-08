package com.huangguo.drama.media

import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JianyingDraftExporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exportDraftBundle_generatesValidJsonWithThreeTracksAndCumulativeDuration() {
        val mediaSourceDir = tempFolder.newFolder("sources")
        val video1 = File(mediaSourceDir, "shot1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val audio1 = File(mediaSourceDir, "audio1.mp3").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        val video2 = File(mediaSourceDir, "shot2.mp4").apply { writeBytes(byteArrayOf(9, 10, 11, 12)) }
        val audio2 = File(mediaSourceDir, "audio2.mp3").apply { writeBytes(byteArrayOf(13, 14, 15, 16)) }

        val project = DramaProject(
            id = "proj_001",
            title = "天穹逆袭",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "暴雨夜归来，执掌全局"
        )
        val episode = Episode(
            id = "ep_001",
            projectId = project.id,
            episodeNumber = 1,
            title = "暴雨归来",
            synopsis = "主角推开天穹大厦大门"
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "暴雨夜特写",
                dialogue = "三年之期已到。",
                durationSeconds = 4,
                localVideoPath = video1.absolutePath,
                localAudioPath = audio1.absolutePath,
                audioDurationMs = 3500L
            ),
            StoryboardShot(
                id = "shot_2",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "大门缓缓打开",
                dialogue = "今晚，所有人都会记住这个名字。",
                durationSeconds = 5,
                localVideoPath = video2.absolutePath,
                localAudioPath = audio2.absolutePath,
                audioDurationMs = 6000L
            )
        )

        val outputDir = tempFolder.newFolder("export_out")
        val exporter = JianyingDraftExporter()
        val draftDir = exporter.exportDraftBundle(project, episode, shots, outputDir)

        assertEquals("jianying_ep_001", draftDir.name)
        assertTrue(draftDir.exists() && draftDir.isDirectory)

        val contentFile = File(draftDir, "draft_content.json")
        val metaFile = File(draftDir, "draft_meta_info.json")
        assertTrue("draft_content.json should exist", contentFile.exists())
        assertTrue("draft_meta_info.json should exist", metaFile.exists())

        val contentJson = Json.parseToJsonElement(contentFile.readText(Charsets.UTF_8)).jsonObject
        val metaJson = Json.parseToJsonElement(metaFile.readText(Charsets.UTF_8)).jsonObject

        // 4s (4_000_000us) + max(5s, 6000ms)=6s (6_000_000us) = 10_000_000us
        val expectedTotalDurationUs = 10_000_000L
        assertEquals(expectedTotalDurationUs, contentJson["duration"]!!.jsonPrimitive.long)
        assertEquals(expectedTotalDurationUs, metaJson["tm_duration"]!!.jsonPrimitive.long)

        val canvasConfig = contentJson["canvas_config"]!!.jsonObject
        assertEquals(1080L, canvasConfig["width"]!!.jsonPrimitive.long)
        assertEquals(1920L, canvasConfig["height"]!!.jsonPrimitive.long)

        val tracks = contentJson["tracks"]!!.jsonArray
        assertEquals(3, tracks.size)
        val trackTypes = tracks.map { it.jsonObject["type"]!!.jsonPrimitive.content }
        assertEquals(listOf("video", "audio", "text"), trackTypes)

        val videoSegments = tracks[0].jsonObject["segments"]!!.jsonArray
        assertEquals(2, videoSegments.size)
        val firstRange = videoSegments[0].jsonObject["target_timerange"]!!.jsonObject
        val secondRange = videoSegments[1].jsonObject["target_timerange"]!!.jsonObject
        assertEquals(0L, firstRange["start"]!!.jsonPrimitive.long)
        assertEquals(4_000_000L, firstRange["duration"]!!.jsonPrimitive.long)
        assertEquals(4_000_000L, secondRange["start"]!!.jsonPrimitive.long)
        assertEquals(6_000_000L, secondRange["duration"]!!.jsonPrimitive.long)

        val audioSegments = tracks[1].jsonObject["segments"]!!.jsonArray
        assertEquals(2, audioSegments.size)
        assertEquals(0L, audioSegments[0].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(3_500_000L, audioSegments[0].jsonObject["target_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)
        assertEquals(4_000_000L, audioSegments[1].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(6_000_000L, audioSegments[1].jsonObject["target_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)

        val textSegments = tracks[2].jsonObject["segments"]!!.jsonArray
        assertEquals(2, textSegments.size)
        assertEquals(4_000_000L, textSegments[1].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)

        val exportedMediaDir = File(draftDir, "media")
        assertTrue(exportedMediaDir.exists())
        assertEquals(4, exportedMediaDir.listFiles()?.size ?: 0)
    }
}
