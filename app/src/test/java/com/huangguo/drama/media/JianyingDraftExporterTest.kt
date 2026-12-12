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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class JianyingDraftExporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun dialogueOffsetsTrimSourceAndTargetInsideEachShotInBothDraftFormats() {
        val project = DramaProject("p", "测试", DramaGenre.GOD_OF_WAR, "")
        val episode = Episode("e", project.id, 1, "第一章", "")
        val voice = tempFolder.newFile("voice.mp3").apply { writeText("audio") }
        val shots = listOf(500L, -750L, 2000L, -2000L).mapIndexed { index, offset ->
            StoryboardShot(
                id = "s$index", episodeId = episode.id, projectId = project.id, shotIndex = index + 1,
                visualPrompt = "", dialogue = "", sfxCue = "none", durationSeconds = 4,
                trimStartMs = 1000L, trimEndMs = 3000L,
                localAudioPath = voice.path, audioDurationMs = 2000L, audioOffsetMs = offset
            )
        }
        val exporter = JianyingDraftExporter()
        val bundle = exporter.exportDraftBundle(project, episode, shots, tempFolder.root)
        val zip = exporter.exportMultiChapterJianyingDraft(
            project, listOf(episode to shots), File(tempFolder.root, "chapters.zip")
        )
        val multi = ZipFile(zip).use { archive ->
            archive.getInputStream(archive.getEntry("draft_content.json")).bufferedReader().use { it.readText() }
        }
        for (content in listOf(File(bundle, "draft_content.json").readText(), multi)) {
            val tracks = Json.parseToJsonElement(content).jsonObject.getValue("tracks").jsonArray
            val segments = tracks[1].jsonObject.getValue("segments").jsonArray
            assertEquals(2, segments.size)
            fun ranges(key: String) = segments.map { segment ->
                val range = segment.jsonObject.getValue(key).jsonObject
                range.getValue("start").jsonPrimitive.long to range.getValue("duration").jsonPrimitive.long
            }
            assertEquals(listOf(500_000L to 1_500_000L, 2_000_000L to 1_250_000L), ranges("target_timerange"))
            assertEquals(listOf(0L to 1_500_000L, 750_000L to 1_250_000L), ranges("source_timerange"))
        }
    }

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
            logline = "暴雨夜归来，执掌全局",
            aspectRatio = "9:16"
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
                sfxCue = "none",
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
                sfxCue = "none",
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

    @Test
    fun exportDraftBundle_skipsMissingVideoMaterialWhilePreservingTimeline() {
        val mediaSourceDir = tempFolder.newFolder("sources_missing")
        val video2 = File(mediaSourceDir, "shot2.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val project = DramaProject(
            id = "proj_002",
            title = "测试剧",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "悬疑测试"
        )
        val episode = Episode(
            id = "ep_002",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "测试缺失视频"
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_missing",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "缺失视频分镜",
                dialogue = "这句台词还在。",
                durationSeconds = 3,
                localVideoPath = File(mediaSourceDir, "does_not_exist.mp4").absolutePath
            ),
            StoryboardShot(
                id = "shot_valid",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "有效视频分镜",
                dialogue = "第二句台词。",
                durationSeconds = 4,
                localVideoPath = video2.absolutePath
            )
        )

        val outputDir = tempFolder.newFolder("export_missing")
        val draftDir = JianyingDraftExporter().exportDraftBundle(project, episode, shots, outputDir)
        val contentJson = Json.parseToJsonElement(
            File(draftDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject

        val videos = contentJson["materials"]!!.jsonObject["videos"]!!.jsonArray
        assertEquals(1, videos.size)
        assertTrue(videos[0].jsonObject["path"]!!.jsonPrimitive.content.startsWith("media/"))

        val videoSegments = contentJson["tracks"]!!.jsonArray[0].jsonObject["segments"]!!.jsonArray
        assertEquals(1, videoSegments.size)
        assertEquals(3_000_000L, videoSegments[0].jsonObject["target_timerange"]!!.jsonObject["start"]!!.jsonPrimitive.long)

        // Total duration still accounts for both shots (3s + 4s = 7s)
        assertEquals(7_000_000L, contentJson["duration"]!!.jsonPrimitive.long)
    }

    @Test
    fun exportDraftBundle_sanitizesPathTokensCleansStaleMediaAndAdaptsAspectRatio() {
        val mediaSourceDir = tempFolder.newFolder("sources_sanitize")
        val video1 = File(mediaSourceDir, "v1.mp4").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val video2 = File(mediaSourceDir, "v2.mp4").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        val project = DramaProject(
            id = "proj_16_9",
            title = "横屏测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "横屏",
            aspectRatio = "16:9"
        )
        val episode = Episode(
            id = "../ep/unsafe",
            projectId = project.id,
            episodeNumber = 1,
            title = "安全路径",
            synopsis = "路径转义测试"
        )
        val shot1 = StoryboardShot(
            id = "dup/id",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "镜头1",
            dialogue = "A",
            durationSeconds = 2,
            localVideoPath = video1.absolutePath
        )
        val shot2 = StoryboardShot(
            id = "dup/id",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "镜头2",
            dialogue = "B",
            durationSeconds = 2,
            localVideoPath = video2.absolutePath
        )

        val outputDir = tempFolder.newFolder("export_sanitize")
        val exporter = JianyingDraftExporter()

        // First export with 2 shots (duplicate unsafe IDs)
        val draftDir = exporter.exportDraftBundle(project, episode, listOf(shot1, shot2), outputDir)
        assertEquals(outputDir.canonicalFile, draftDir.parentFile?.canonicalFile)
        assertFalse(draftDir.name.contains(".."))

        val content1 = Json.parseToJsonElement(
            File(draftDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject
        val canvas = content1["canvas_config"]!!.jsonObject
        assertEquals(1920L, canvas["width"]!!.jsonPrimitive.long)
        assertEquals(1080L, canvas["height"]!!.jsonPrimitive.long)

        val videoIds = content1["materials"]!!.jsonObject["videos"]!!.jsonArray
            .map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertEquals(2, videoIds.toSet().size)
        assertEquals(2, File(draftDir, "media").listFiles()?.size ?: 0)

        // Second export with only 1 shot must prune the stale second media file
        exporter.exportDraftBundle(project, episode, listOf(shot1), outputDir)
        assertEquals(1, File(draftDir, "media").listFiles()?.size ?: 0)
    }
}
