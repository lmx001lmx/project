package com.huangguo.drama.media

import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class FcpXmlTimelineExporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exportEpisodeFcpXml_generatesValidFcpxml110WithTracksMarkersAndXmlEscaping() {
        val mediaDir = tempFolder.newFolder("sources")
        val video1 = File(mediaDir, "shot_01.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val voice1 = File(mediaDir, "voice_01.mp3").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        val bgmFile = File(mediaDir, "theme_bgm.wav").apply { writeBytes(byteArrayOf(9, 10, 11, 12)) }
        val sfxFile = File(mediaDir, "thunder_sfx.wav").apply { writeBytes(byteArrayOf(13, 14, 15, 16)) }

        val project = sampleProject(
            id = "proj_xml_1",
            title = "风雪&暗影 <第一季> \"终局\" '特别版'"
        )
        val episode = sampleEpisode(
            id = "ep_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "雨夜<归来> & 对决"
        )
        val shots = listOf(
            sampleShot(
                id = "shot_2",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "复用镜头素材",
                durationSeconds = 5,
                localVideoPath = video1.absolutePath,
                sfxCue = "none"
            ),
            sampleShot(
                id = "shot_1",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "主角<特写> & \"暴雨\"",
                dialogue = "今夜无人可退。",
                durationSeconds = 4,
                localVideoPath = video1.absolutePath,
                localAudioPath = voice1.absolutePath,
                audioDurationMs = 3500L,
                sfxCue = sfxFile.absolutePath
            ),
            sampleShot(
                id = "shot_3",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 3,
                visualPrompt = "缺失素材占位测试",
                durationSeconds = 3,
                localVideoPath = File(mediaDir, "does_not_exist.mp4").absolutePath,
                sfxCue = "none"
            )
        )

        val reviewNotes = listOf(
            ShotReviewNote(
                id = "note_1",
                shotId = "shot_1",
                episodeId = episode.id,
                projectId = project.id,
                tagId = ReviewIssueTag.ARTIFACT.id,
                comment = "左侧手部<穿帮> & '光影' \"异常\"",
                resolved = false,
                createdAt = 1000L
            ),
            ShotReviewNote(
                id = "note_2",
                shotId = "shot_1",
                episodeId = episode.id,
                projectId = project.id,
                tagId = ReviewIssueTag.LIP_SYNC.id,
                comment = "口型已重生成对齐",
                resolved = true,
                createdAt = 2000L,
                resolvedAt = 3000L
            )
        )

        val outputFile = File(tempFolder.newFolder("out"), "episode_1.fcpxml")
        val exporter = FcpXmlTimelineExporter()
        val result = exporter.exportEpisodeFcpXml(
            project = project,
            episode = episode,
            shots = shots,
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = FcpXmlExportOptions(
                frameRate = 24,
                width = 1920,
                height = 1080,
                includeReviewMarkers = true,
                includeBgmAndSfxTracks = true
            ),
            bgmFile = bgmFile
        )

        assertEquals(outputFile, result.xmlFile)
        assertTrue(outputFile.exists() && outputFile.length() > 0L)
        assertEquals(1, result.episodeCount)
        assertEquals(3, result.shotCount)
        assertEquals(1, result.markerCount)
        assertEquals(1, result.missingMediaCount)

        val rawXml = outputFile.readText(Charsets.UTF_8)
        assertTrue(rawXml.contains("<!DOCTYPE fcpxml>"))
        assertTrue(rawXml.contains("<fcpxml version=\"1.10\">"))
        assertTrue(rawXml.contains("FFVideoFormat1080p24"))
        assertTrue(rawXml.contains("&amp;"))
        assertTrue(rawXml.contains("&lt;"))
        assertTrue(rawXml.contains("&gt;"))
        assertTrue(rawXml.contains("&quot;"))
        assertTrue(rawXml.contains("&apos;"))
        assertTrue(rawXml.contains("hasVideo=\"0\""))

        // 使用 JDK 标准 DOM 解析器校验 XML 良构性与核心节点
        val doc = parseXml(rawXml)
        val root = doc.documentElement
        assertEquals("fcpxml", root.tagName)
        assertEquals("1.10", root.getAttribute("version"))

        val resources = root.getElementsByTagName("resources").item(0) as Element
        val formats = resources.getElementsByTagName("format")
        assertEquals(1, formats.length)
        val formatEl = formats.item(0) as Element
        assertEquals("FFVideoFormat1080p24", formatEl.getAttribute("name"))
        assertEquals("1/24s", formatEl.getAttribute("frameDuration"))

        // shot_1 和 shot_2 复用同一 video1 文件，应去重为 1 个有效视频 asset
        val assets = resources.getElementsByTagName("asset")
        val video1Uri = FcpXmlTimelineExporter.toFileUri(video1)
        var video1AssetCount = 0
        var missingPlaceholderCount = 0
        for (i in 0 until assets.length) {
            val el = assets.item(i) as Element
            val mediaReps = el.getElementsByTagName("media-rep")
            val assetSrc = el.getAttribute("src").ifBlank {
                if (mediaReps.length > 0) (mediaReps.item(0) as Element).getAttribute("src") else ""
            }
            if (assetSrc == video1Uri) {
                video1AssetCount++
                assertEquals("1", el.getAttribute("hasVideo"))
                assertEquals("1", el.getAttribute("hasAudio"))
            }
            if (el.getAttribute("hasVideo") == "0" && el.getAttribute("hasAudio") == "0") {
                missingPlaceholderCount++
            }
        }
        assertEquals("Duplicate local video path should be deduplicated", 1, video1AssetCount)
        assertEquals("Missing video should produce 1 placeholder asset", 1, missingPlaceholderCount)

        val spine = root.getElementsByTagName("spine").item(0) as Element
        val directClips = directChildElements(spine, "asset-clip")
        assertEquals(3, directClips.size)
        assertEquals("0s", directClips[0].getAttribute("offset"))
        assertEquals("4s", directClips[0].getAttribute("duration"))
        assertEquals("4s", directClips[1].getAttribute("offset"))
        assertEquals("5s", directClips[1].getAttribute("duration"))
        assertEquals("9s", directClips[2].getAttribute("offset"))
        assertEquals("3s", directClips[2].getAttribute("duration"))

        // 校验 shot_1 审片 marker 与 resolved note
        val markers = directChildElements(directClips[0], "marker")
        assertEquals(1, markers.size)
        assertEquals("1s", markers[0].getAttribute("duration"))
        assertEquals("[穿帮] 左侧手部<穿帮> & '光影' \"异常\"", markers[0].getAttribute("value"))

        val notes = directChildElements(directClips[0], "note")
        assertEquals(1, notes.size)
        assertTrue(notes[0].textContent.contains("[已解决][口型] 口型已重生成对齐"))

        // FCPXML 1.10 DTD requires notes before connected clips, then markers.
        assertEquals(
            listOf("note", "asset-clip", "asset-clip", "asset-clip", "marker"),
            directChildElements(directClips[0]).map { it.tagName }
        )
        val attachedClips = directChildElements(directClips[0], "asset-clip")
        assertTrue(attachedClips.none { it.hasAttribute("role") })
        val laneRoleMap = attachedClips.associate { it.getAttribute("lane") to it.getAttribute("audioRole") }
        assertEquals("dialogue", laneRoleMap["1"])
        assertEquals("music", laneRoleMap["2"])
        assertEquals("effects", laneRoleMap["3"])

        // 单集导出不应生成 chapter-marker
        assertEquals(0, root.getElementsByTagName("chapter-marker").length)
    }

    @Test
    fun exportMultiChapterFcpXml_insertsChapterMarkersWithCumulativeTimelineOffsets() {
        val mediaDir = tempFolder.newFolder("multi_sources")
        val v1 = File(mediaDir, "ch1_s1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val v2 = File(mediaDir, "ch1_s2.mp4").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val v3 = File(mediaDir, "ch2_s1.mp4").apply { writeBytes(byteArrayOf(7, 8, 9)) }

        val project = sampleProject(id = "proj_multi", title = "苍穹长歌")
        val ep1 = sampleEpisode(id = "ep_1", projectId = project.id, episodeNumber = 1, title = "初入江湖")
        val ep2 = sampleEpisode(id = "ep_2", projectId = project.id, episodeNumber = 2, title = "血战孤城")

        val ep1Shots = listOf(
            sampleShot(
                id = "c1_s1",
                episodeId = ep1.id,
                projectId = project.id,
                shotIndex = 1,
                durationSeconds = 4,
                localVideoPath = v1.absolutePath,
                sfxCue = "none"
            ),
            sampleShot(
                id = "c1_s2",
                episodeId = ep1.id,
                projectId = project.id,
                shotIndex = 2,
                durationSeconds = 6,
                localVideoPath = v2.absolutePath,
                sfxCue = "none"
            )
        )
        val ep2Shots = listOf(
            sampleShot(
                id = "c2_s1",
                episodeId = ep2.id,
                projectId = project.id,
                shotIndex = 1,
                durationSeconds = 5,
                localVideoPath = v3.absolutePath,
                sfxCue = "none"
            )
        )

        val outputFile = File(tempFolder.newFolder("multi_out"), "season_1.fcpxml")
        val exporter = FcpXmlTimelineExporter()
        val result = exporter.exportMultiChapterFcpXml(
            project = project,
            episodesWithShots = listOf(ep1 to ep1Shots, ep2 to ep2Shots),
            reviewNotes = emptyList(),
            outputFile = outputFile,
            options = FcpXmlExportOptions(
                frameRate = 30,
                width = 1920,
                height = 1080,
                includeReviewMarkers = false,
                includeBgmAndSfxTracks = false
            )
        )

        assertEquals(2, result.episodeCount)
        assertEquals(3, result.shotCount)
        assertEquals(2, result.markerCount)
        assertEquals(0, result.missingMediaCount)

        val rawXml = outputFile.readText(Charsets.UTF_8)
        val doc = parseXml(rawXml)
        val root = doc.documentElement

        val sequence = root.getElementsByTagName("sequence").item(0) as Element
        assertEquals("15s", sequence.getAttribute("duration"))

        val spine = root.getElementsByTagName("spine").item(0) as Element
        val clips = directChildElements(spine, "asset-clip")
        assertEquals(3, clips.size)
        assertEquals("0s", clips[0].getAttribute("offset"))
        assertEquals("4s", clips[1].getAttribute("offset"))
        assertEquals("10s", clips[2].getAttribute("offset"))

        val ch1Markers = directChildElements(clips[0], "chapter-marker")
        assertEquals(1, ch1Markers.size)
        assertEquals("第1章 初入江湖", ch1Markers[0].getAttribute("value"))

        assertEquals(0, directChildElements(clips[1], "chapter-marker").size)

        val ch2Markers = directChildElements(clips[2], "chapter-marker")
        assertEquals(1, ch2Markers.size)
        assertEquals("第2章 血战孤城", ch2Markers[0].getAttribute("value"))

        // includeBgmAndSfxTracks = false 时不应生成 music/effects 子轨
        assertFalse(rawXml.contains("audioRole=\"music\""))
        assertFalse(rawXml.contains("audioRole=\"effects\""))
    }

    @Test
    fun chapterAudioPrecedesMarkerAndXmlPreservesSupplementaryCharactersAtClipNameLimit() {
        val project = sampleProject("p", "🎬\u0000𠮷\uD800 & \uDC00剧")
        val episode = sampleEpisode("e", project.id, 1, "𠮷✨")
        val voice = tempFolder.newFile("voice.mp3").apply { writeText("voice") }
        val prefix = "镜".repeat(23)
        val shot = sampleShot("s", episode.id, project.id, 1, visualPrompt = "${prefix}🎬余",
            localAudioPath = voice.path, audioDurationMs = 1000L)
        val output = tempFolder.newFile("unicode.fcpxml")
        FcpXmlTimelineExporter().exportMultiChapterFcpXml(
            project, listOf(episode to listOf(shot)), emptyList(), output,
            options = FcpXmlExportOptions(includeBgmAndSfxTracks = false)
        )
        val doc = parseXml(output.readText())
        assertEquals("🎬𠮷 & 剧", (doc.getElementsByTagName("event").item(0) as Element).getAttribute("name"))
        val clip = doc.getElementsByTagName("asset-clip").item(0) as Element
        assertEquals("E1_S1_${prefix}🎬", clip.getAttribute("name"))
        assertEquals(listOf("asset-clip", "chapter-marker"), directChildElements(clip).map { it.tagName })
    }

    private fun parseXml(xml: String) =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
        }.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))

    private fun directChildElements(parent: Element, tagName: String? = null): List<Element> {
        val result = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && (tagName == null || node.tagName == tagName)) {
                result += node
            }
        }
        return result
    }

    @Test
    fun reviewMarkersUseEpisodeTimeAndMonoEffectKeepsItsRateWithoutDefaultMusic() {
        val project = sampleProject("project", "审片")
        val episode = sampleEpisode("chapter", project.id, 1, "初见")
        val video = tempFolder.newFile("clip.mp4").apply { writeText("video") }
        val effect = tempFolder.newFile("rain.wav")
        EpisodeAudioMixPipeline.writePcm16MonoWav(effect, 16_000, ByteArray(32_000))
        val first = sampleShot("one", episode.id, project.id, 1, localVideoPath = video.path)
        val second = sampleShot("two", episode.id, project.id, 2, localVideoPath = video.path, sfxCue = effect.path)
        val notes = listOf(4_500L, 6_000L).map { ms ->
            ShotReviewNote("note$ms", second.id, episode.id, project.id, comment = "修订$ms", timestampMs = ms)
        }
        val xml = tempFolder.newFile("review.fcpxml")
        FcpXmlTimelineExporter().exportEpisodeFcpXml(project, episode, listOf(first, second), notes, xml,
            FcpXmlExportOptions(frameRate = 24))
        val root = parseXml(xml.readText()).documentElement
        val spine = root.getElementsByTagName("spine").item(0) as Element
        val clip = directChildElements(spine, "asset-clip").last()
        assertEquals(setOf("1/2s", "2s"), directChildElements(clip, "marker").map { it.getAttribute("start") }.toSet())
        val resources = root.getElementsByTagName("resources").item(0) as Element
        val audio = directChildElements(resources, "asset").single { it.getAttribute("hasVideo") == "0" }
        assertEquals("16000", audio.getAttribute("audioRate"))
        assertEquals("1", audio.getAttribute("audioChannels"))
        assertFalse(xml.readText().contains("audioRole=\"music\""))
    }

    @Test
    fun effectsRespectSignedOffsetsGainAndMute() {
        val project = sampleProject("mix", "音效")
        val episode = sampleEpisode("ep", project.id, 1, "混音")
        val video = tempFolder.newFile("clip.mp4").apply { writeText("video") }
        val effect = tempFolder.newFile("effect.wav").apply { writeText("effect") }
        val shot = sampleShot("shot", episode.id, project.id, 1, localVideoPath = video.absolutePath, sfxCue = effect.absolutePath)
        fun effects(offset: Long, gain: Float): List<Element> {
            val file = tempFolder.newFile("mix_${offset}_$gain.fcpxml")
            val spec = com.huangguo.drama.data.local.ShotSfxMixSpec(offset, gain)
            FcpXmlTimelineExporter().exportEpisodeFcpXml(project, episode, listOf(shot), emptyList(), file,
                FcpXmlExportOptions(sfxMixSpecs = mapOf(shot.id to spec)))
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("asset-clip")
            return (0 until nodes.length).map { nodes.item(it) as Element }.filter { it.getAttribute("audioRole") == "effects" }
        }
        val delayed = effects(500, 0.5f).single()
        assertEquals("1/2s", delayed.getAttribute("offset"))
        assertEquals("0s", delayed.getAttribute("start"))
        assertEquals("-6.0206dB", (delayed.getElementsByTagName("adjust-volume").item(0) as Element).getAttribute("amount"))
        val advanced = effects(-250, 1f).single()
        assertEquals("0s", advanced.getAttribute("offset"))
        assertEquals("1/4s", advanced.getAttribute("start"))
        assertEquals("3/4s", advanced.getAttribute("duration"))
        assertTrue(effects(0, 0f).isEmpty())
    }

    private fun sampleProject(
        id: String,
        title: String
    ) = DramaProjectEntity(
        id = id,
        title = title,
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

    private fun sampleEpisode(
        id: String,
        projectId: String,
        episodeNumber: Int,
        title: String,
        bgmStyle: String = "悬疑燃向"
    ) = EpisodeEntity(
        id = id,
        projectId = projectId,
        episodeNumber = episodeNumber,
        title = title,
        synopsis = "第${episodeNumber}集剧情简介",
        hookEnding = "悬念结尾",
        exportedVideoPath = "",
        exportedAt = 0L,
        bgmStyle = bgmStyle
    )

    private fun sampleShot(
        id: String,
        episodeId: String,
        projectId: String,
        shotIndex: Int,
        visualPrompt: String = "镜头画面",
        dialogue: String = "",
        durationSeconds: Int = 4,
        localVideoPath: String = "",
        localAudioPath: String = "",
        audioDurationMs: Long = 0L,
        sfxCue: String = "none"
    ) = StoryboardShotEntity(
        id = id,
        episodeId = episodeId,
        projectId = projectId,
        shotIndex = shotIndex,
        scaleName = "MEDIUM",
        cameraMovementName = "STATIC",
        characterIdsJson = "[]",
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        emotionMood = "紧张",
        durationSeconds = durationSeconds,
        firstFrameUrl = "",
        lastFrameUrl = "",
        providerId = "default",
        modelName = "mock",
        statusName = "COMPLETED",
        progressPercent = 100,
        remoteTaskId = "",
        remoteVideoUrl = "",
        localVideoPath = localVideoPath,
        errorMessage = "",
        updatedAt = 1_700_000_000_000L,
        localAudioPath = localAudioPath,
        audioDurationMs = audioDurationMs,
        sfxCue = sfxCue
    )
}
