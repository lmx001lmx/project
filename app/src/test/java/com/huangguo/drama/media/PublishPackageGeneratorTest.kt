package com.huangguo.drama.media

import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

class PublishPackageGeneratorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun platformPresets_coverAllFivePlatformsWithExpectedSpecs() {
        val allPresets = PublishPlatformPreset.entries
        assertEquals(5, allPresets.size)

        val bilibili = PublishPlatformPreset.BILIBILI_1080P
        assertEquals("16:9", bilibili.aspectRatio)
        assertEquals(1920, bilibili.targetWidth)
        assertEquals(1080, bilibili.targetHeight)
        assertEquals(8, bilibili.recommendedBitrateMbps)
        assertTrue(bilibili.coverAspectRatio.contains("16:10"))
        assertTrue(bilibili.coverAspectRatio.contains("16:9"))
        assertTrue(bilibili.supportsChapters)
        assertTrue(bilibili.supportsMultiPart)

        val youtube = PublishPlatformPreset.YOUTUBE_4K_READY
        assertEquals("16:9", youtube.aspectRatio)
        assertEquals(3840, youtube.targetWidth)
        assertEquals(2160, youtube.targetHeight)
        assertTrue(youtube.supportedResolutions.contains("1920x1080"))
        assertTrue(youtube.supportedResolutions.contains("3840x2160"))
        assertTrue(youtube.supportsChapters)

        val douyin = PublishPlatformPreset.DOUYIN_VERTICAL
        assertEquals("9:16", douyin.aspectRatio)
        assertEquals(1080, douyin.targetWidth)
        assertEquals(1920, douyin.targetHeight)
        assertTrue(douyin.coverAspectRatio.contains("3:4"))
        assertTrue(douyin.coverAspectRatio.contains("9:16"))
        assertEquals(5, douyin.maxTagCount)

        val xiaohongshu = PublishPlatformPreset.XIAOHONGSHU_PORTRAIT
        assertEquals("3:4", xiaohongshu.aspectRatio)
        assertEquals(1080, xiaohongshu.targetWidth)
        assertEquals(1440, xiaohongshu.targetHeight)
        assertTrue(xiaohongshu.coverAspectRatio.contains("3:4"))
        assertEquals(20, xiaohongshu.maxTitleLength)

        val universal = PublishPlatformPreset.UNIVERSAL_ARCHIVE
        assertEquals("ORIGINAL", universal.aspectRatio)
        assertEquals(0, universal.targetWidth)
        assertEquals(0, universal.targetHeight)
        assertTrue(universal.supportsChapters)
        assertTrue(universal.supportsMultiPart)
    }

    @Test
    fun buildChapterTimestampsText_calculatesCumulativeOffsetsAndHourUpgrade() {
        val ep1 = makeEpisode(id = "ep_1", number = 1, title = "暴雨夜退婚")
        val ep2 = makeEpisode(id = "ep_2", number = 2, title = "第2章 龙王亮明身份")
        val ep3 = makeEpisode(id = "ep_3", number = 3, title = "决战紫禁之巅")

        // Intentionally pass episodes out of order to verify sorting
        val shotsByEpisode = mapOf(
            // ep1: 45s + 30s (audioDurationMs 35_000 wins over 30s) = 80s -> next starts at 01:20
            "ep_1" to listOf(
                makeShot(id = "s1_2", episodeId = "ep_1", index = 2, durationSec = 30, audioMs = 35_000L),
                makeShot(id = "s1_1", episodeId = "ep_1", index = 1, durationSec = 45, audioMs = 0L)
            ),
            // ep2: 3600s -> ep3 starts at 3680s = 01:01:20
            "ep_2" to listOf(
                makeShot(id = "s2_1", episodeId = "ep_2", index = 1, durationSec = 3600, audioMs = 0L)
            ),
            "ep_3" to listOf(
                makeShot(id = "s3_1", episodeId = "ep_3", index = 1, durationSec = 15, audioMs = 0L)
            )
        )

        val text = PublishPackageGenerator.buildChapterTimestampsText(
            episodes = listOf(ep3, ep1, ep2),
            shotsByEpisode = shotsByEpisode
        )

        val lines = text.lines()
        assertEquals(3, lines.size)
        assertEquals("00:00 第1章 暴雨夜退婚", lines[0])
        assertEquals("01:20 第2章 龙王亮明身份", lines[1])
        assertEquals("01:01:20 第3章 决战紫禁之巅", lines[2])

        assertEquals(
            "",
            PublishPackageGenerator.buildChapterTimestampsText(emptyList(), emptyMap())
        )
    }

    @Test
    fun buildPublishCopy_respectsAiDisclosureToggleAndPlatformSpecificFormatting() {
        val project = makeProject()
        val episodes = listOf(
            makeEpisode(id = "ep_1", number = 1, title = "夜雨初逢", hookEnding = "神秘黑卡曝光惊呆全场！"),
            makeEpisode(id = "ep_2", number = 2, title = "权贵俯首", hookEnding = "全城豪车同步鸣笛！")
        )
        val shotsByEpisode = mapOf(
            "ep_1" to listOf(makeShot("s1", "ep_1", 1, durationSec = 60)),
            "ep_2" to listOf(makeShot("s2", "ep_2", 1, durationSec = 90))
        )

        val bilibiliWithAi = PublishPackageGenerator.buildPublishCopy(
            PublishPackageRequest(
                project = project,
                episodes = episodes,
                shotsByEpisode = shotsByEpisode,
                videoFile = null,
                coverFile = null,
                platform = PublishPlatformPreset.BILIBILI_1080P,
                includeAiDisclosure = true,
                customTags = listOf("短剧推荐", "#爽剧")
            )
        )
        assertTrue(bilibiliWithAi.contains("【AI 创作合规声明】"))
        assertTrue(bilibiliWithAi.contains("哔哩哔哩"))
        assertTrue(bilibiliWithAi.contains("【分P目录建议】"))
        assertTrue(bilibiliWithAi.contains("P1 第1章 夜雨初逢"))
        assertTrue(bilibiliWithAi.contains("00:00 第1章 夜雨初逢"))
        assertTrue(bilibiliWithAi.contains("01:00 第2章 权贵俯首"))
        assertTrue(bilibiliWithAi.contains("#短剧推荐"))
        assertTrue(bilibiliWithAi.contains("#爽剧"))

        val bilibiliWithoutAi = PublishPackageGenerator.buildPublishCopy(
            PublishPackageRequest(
                project = project,
                episodes = episodes,
                shotsByEpisode = shotsByEpisode,
                videoFile = null,
                coverFile = null,
                platform = PublishPlatformPreset.BILIBILI_1080P,
                includeAiDisclosure = false
            )
        )
        assertFalse(bilibiliWithoutAi.contains("【AI 创作合规声明】"))
        assertFalse(bilibiliWithoutAi.contains("AI生成"))

        val xhsCopy = PublishPackageGenerator.buildPublishCopy(
            PublishPackageRequest(
                project = project,
                episodes = episodes,
                shotsByEpisode = shotsByEpisode,
                videoFile = null,
                coverFile = null,
                platform = PublishPlatformPreset.XIAOHONGSHU_PORTRAIT,
                includeAiDisclosure = true
            )
        )
        assertTrue(xhsCopy.contains("【首图吸睛文案】"))
        assertTrue(xhsCopy.contains("小红书"))
        assertFalse(xhsCopy.contains("【章节时间轴】"))

        val douyinCopy = PublishPackageGenerator.buildPublishCopy(
            PublishPackageRequest(
                project = project,
                episodes = episodes,
                shotsByEpisode = shotsByEpisode,
                videoFile = null,
                coverFile = null,
                platform = PublishPlatformPreset.DOUYIN_VERTICAL,
                includeAiDisclosure = true,
                customTags = listOf("标签一", "标签二", "标签三", "标签四", "标签五", "标签六")
            )
        )
        val tagLine = douyinCopy.lines().first { it.startsWith("#") }
        val tagCount = tagLine.split(" ").count { it.startsWith("#") }
        assertTrue("Douyin tag count should be capped at 5, got $tagCount", tagCount <= 5)
    }

    @Test
    fun buildMetadataJson_containsCompleteStructuredFields() {
        val workDir = tempFolder.newFolder("meta_assets")
        val videoFile = File(workDir, "final_4k.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val coverFile = File(workDir, "poster_16x9.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val srtFile = File(workDir, "episode_all.srt").apply { writeText("1\n00:00:00,000 --> 00:00:03,000\n你好\n") }

        val request = PublishPackageRequest(
            project = makeProject(),
            episodes = listOf(
                makeEpisode(id = "ep_1", number = 1, title = "初入风云"),
                makeEpisode(id = "ep_2", number = 2, title = "惊天反转")
            ),
            shotsByEpisode = mapOf(
                "ep_1" to listOf(
                    makeShot("s1", "ep_1", 1, durationSec = 20),
                    makeShot("s2", "ep_1", 2, durationSec = 25)
                ),
                "ep_2" to listOf(
                    makeShot("s3", "ep_2", 1, durationSec = 30)
                )
            ),
            videoFile = videoFile,
            coverFile = coverFile,
            subtitleFiles = listOf(srtFile),
            platform = PublishPlatformPreset.YOUTUBE_4K_READY,
            includeAiDisclosure = true,
            customTags = listOf("CyberDrama")
        )

        val jsonText = PublishPackageGenerator.buildMetadataJson(request)
        val root = Json.parseToJsonElement(jsonText).jsonObject

        assertEquals("1.0", root["schemaVersion"]!!.jsonPrimitive.content)
        assertTrue(root["generatedAt"]!!.jsonPrimitive.content.isNotBlank())

        val platformObj = root["platform"]!!.jsonObject
        assertEquals("YOUTUBE_4K_READY", platformObj["preset"]!!.jsonPrimitive.content)
        assertEquals("youtube_4k_ready", platformObj["id"]!!.jsonPrimitive.content)
        assertEquals(3840, platformObj["targetWidth"]!!.jsonPrimitive.int)
        assertEquals(2160, platformObj["targetHeight"]!!.jsonPrimitive.int)
        assertTrue(platformObj["supportsChapters"]!!.jsonPrimitive.boolean)

        val projectObj = root["project"]!!.jsonObject
        assertEquals("proj_001", projectObj["id"]!!.jsonPrimitive.content)
        assertEquals("龙王归来", projectObj["title"]!!.jsonPrimitive.content)
        assertEquals("战神逆袭", projectObj["genreLabel"]!!.jsonPrimitive.content)
        assertEquals(2, projectObj["episodeCount"]!!.jsonPrimitive.int)
        assertEquals(3, projectObj["totalShotCount"]!!.jsonPrimitive.int)
        assertEquals(75_000L, projectObj["estimatedTotalDurationMs"]!!.jsonPrimitive.long)

        val complianceObj = root["compliance"]!!.jsonObject
        assertTrue(complianceObj["includeAiDisclosure"]!!.jsonPrimitive.boolean)
        assertTrue(complianceObj["aiDisclosureText"]!!.jsonPrimitive.content.contains("YouTube"))

        val chapters = root["chapters"]!!.jsonArray
        assertEquals(2, chapters.size)
        assertEquals("00:00", chapters[0].jsonObject["timestamp"]!!.jsonPrimitive.content)
        assertEquals("00:45", chapters[1].jsonObject["timestamp"]!!.jsonPrimitive.content)
        assertEquals(45_000L, chapters[1].jsonObject["startMs"]!!.jsonPrimitive.long)

        val assetsObj = root["assets"]!!.jsonObject
        assertEquals("final_4k.mp4", assetsObj["video"]!!.jsonPrimitive.content)
        assertEquals("poster_16x9.png", assetsObj["cover"]!!.jsonPrimitive.content)
        assertEquals(1, assetsObj["subtitles"]!!.jsonArray.size)
        assertEquals("episode_all.srt", assetsObj["subtitles"]!!.jsonArray[0].jsonPrimitive.content)

        // Also verify includeAiDisclosure = false clears aiDisclosureText
        val noAiRoot = Json.parseToJsonElement(
            PublishPackageGenerator.buildMetadataJson(request.copy(includeAiDisclosure = false))
        ).jsonObject
        assertFalse(noAiRoot["compliance"]!!.jsonObject["includeAiDisclosure"]!!.jsonPrimitive.boolean)
        assertEquals("", noAiRoot["compliance"]!!.jsonObject["aiDisclosureText"]!!.jsonPrimitive.content)
    }

    @Test
    fun generatePublishPackage_copiesAssetsCreatesValidZipAndHandlesOptionalZipFlag() {
        val assetsDir = tempFolder.newFolder("input_assets")
        val videoFile = File(assetsDir, "master.mp4").apply { writeBytes("FAKE_MP4_DATA".toByteArray()) }
        val coverFile = File(assetsDir, "cover.png").apply { writeBytes("FAKE_PNG_DATA".toByteArray()) }
        val srtFile = File(assetsDir, "zh.srt").apply { writeText("1\n00:00:00,000 --> 00:00:02,000\n开场\n") }
        val vttFile = File(assetsDir, "zh.vtt").apply { writeText("WEBVTT\n\n00:00:00.000 --> 00:00:02.000\n开场\n") }
        val missingSubtitle = File(assetsDir, "does_not_exist.lrc")

        val outputRoot = tempFolder.newFolder("publish_output")
        val request = PublishPackageRequest(
            project = makeProject(),
            episodes = listOf(makeEpisode(id = "ep_1", number = 1, title = "风云再起")),
            shotsByEpisode = mapOf("ep_1" to listOf(makeShot("s1", "ep_1", 1, durationSec = 12))),
            videoFile = videoFile,
            coverFile = coverFile,
            subtitleFiles = listOf(srtFile, vttFile, missingSubtitle),
            platform = PublishPlatformPreset.UNIVERSAL_ARCHIVE,
            includeAiDisclosure = true,
            customTags = listOf("归档测试")
        )

        val result = PublishPackageGenerator.generatePublishPackage(
            request = request,
            outputRootDir = outputRoot,
            createZip = true
        )

        assertEquals(PublishPlatformPreset.UNIVERSAL_ARCHIVE, result.platform)
        assertEquals(4, result.copiedAssetCount)
        assertTrue(result.packageDir.isDirectory)
        assertTrue(result.metadataJsonFile.isFile)
        assertTrue(result.publishCopyFile.isFile)
        assertNotNull(result.zipFile)
        assertTrue(result.zipFile!!.isFile)
        assertTrue(result.zipFile!!.length() > 0L)

        // Verify no leftover .tmp files anywhere under outputRoot
        val tmpFiles = outputRoot.walkTopDown().filter { it.isFile && it.name.endsWith(".tmp") }.toList()
        assertTrue("Expected no .tmp residue, found $tmpFiles", tmpFiles.isEmpty())

        // Verify ZIP entry manifest
        val zipEntries = readZipEntries(result.zipFile!!)
        assertEquals(
            setOf(
                "cover/cover.png",
                "metadata.json",
                "publish_copy.txt",
                "subtitles/zh.srt",
                "subtitles/zh.vtt",
                "video/master.mp4"
            ),
            zipEntries.keys
        )
        assertEquals("FAKE_MP4_DATA", String(zipEntries["video/master.mp4"]!!))
        assertEquals("FAKE_PNG_DATA", String(zipEntries["cover/cover.png"]!!))
        assertTrue(String(zipEntries["publish_copy.txt"]!!).contains("【AI 创作合规声明】"))
        val zippedMeta = Json.parseToJsonElement(String(zipEntries["metadata.json"]!!)).jsonObject
        assertEquals("UNIVERSAL_ARCHIVE", zippedMeta["platform"]!!.jsonObject["preset"]!!.jsonPrimitive.content)

        // Verify createZip = false skips ZIP creation
        val noZipRoot = tempFolder.newFolder("publish_output_no_zip")
        val noZipResult = PublishPackageGenerator.generatePublishPackage(
            request = request.copy(videoFile = null, coverFile = null, subtitleFiles = emptyList()),
            outputRootDir = noZipRoot,
            createZip = false
        )
        assertNull(noZipResult.zipFile)
        assertEquals(0, noZipResult.copiedAssetCount)
        assertTrue(noZipResult.metadataJsonFile.isFile)
        assertTrue(noZipResult.publishCopyFile.isFile)
    }

    @Test
    fun repeatExportReplacesPriorAssetsAndNamesOnlyCurrentSubtitleCollisions() {
        val root = tempFolder.newFolder("repeat")
        val first = File(tempFolder.newFolder("one"), "zh.srt").apply { writeText("old") }
        val second = File(tempFolder.newFolder("two"), "zh.srt").apply { writeText("other") }
        val request = PublishPackageRequest(
            project = makeProject(), episodes = emptyList(), shotsByEpisode = emptyMap(),
            videoFile = tempFolder.newFile("old.mp4").apply { writeText("video") },
            coverFile = tempFolder.newFile("old.png").apply { writeText("cover") },
            subtitleFiles = listOf(first, first, second), platform = PublishPlatformPreset.UNIVERSAL_ARCHIVE
        )
        val old = PublishPackageGenerator.generatePublishPackage(request, root, createZip = false)
        val metadata = Json.parseToJsonElement(old.metadataJsonFile.readText()).jsonObject
        val names = metadata.getValue("assets").jsonObject.getValue("subtitles").jsonArray
        assertEquals(listOf("zh.srt", "zh_1.srt"), names.map { it.jsonPrimitive.content })
        assertEquals("other", File(old.packageDir, "subtitles/zh_1.srt").readText())

        first.writeText("new")
        val updated = request.copy(videoFile = null, coverFile = null, subtitleFiles = listOf(first))
        repeat(2) {
            val result = PublishPackageGenerator.generatePublishPackage(updated, root)
            assertEquals(old.packageDir, result.packageDir)
            assertEquals(1, result.copiedAssetCount)
            val zip = readZipEntries(requireNotNull(result.zipFile))
            assertEquals(setOf("metadata.json", "publish_copy.txt", "subtitles/zh.srt"), zip.keys)
            assertEquals("new", String(zip.getValue("subtitles/zh.srt")))
            val files = result.packageDir.walkTopDown().filter { it.isFile }
                .map { it.relativeTo(result.packageDir).invariantSeparatorsPath }.toSet()
            assertEquals(zip.keys, files)
        }
    }

    private fun readZipEntries(zipFile: File): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entries[entry.name] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return entries
    }

    private fun makeProject(): DramaProjectEntity = DramaProjectEntity(
        id = "proj_001",
        title = "龙王归来",
        genreName = "GOD_OF_WAR",
        logline = "隐忍三年，今夜全城权贵俯首称臣。",
        visualStyle = "国漫电影质感",
        aspectRatio = "16:9",
        defaultProviderId = "mock_provider",
        coverColorStart = 0xFFFFB800,
        coverColorEnd = 0xFFEA580C,
        isPublishedToTheater = false,
        updatedAt = 1_700_000_000_000L
    )

    private fun makeEpisode(
        id: String,
        number: Int,
        title: String,
        synopsis: String = "第${number}集高能剧情推进。",
        hookEnding: String = "下一秒全场寂静！"
    ): EpisodeEntity = EpisodeEntity(
        id = id,
        projectId = "proj_001",
        episodeNumber = number,
        title = title,
        synopsis = synopsis,
        hookEnding = hookEnding,
        exportedVideoPath = "",
        exportedAt = 0L
    )

    private fun makeShot(
        id: String,
        episodeId: String,
        index: Int,
        durationSec: Int,
        audioMs: Long = 0L
    ): StoryboardShotEntity = StoryboardShotEntity(
        id = id,
        episodeId = episodeId,
        projectId = "proj_001",
        shotIndex = index,
        scaleName = "MS",
        cameraMovementName = "PUSH_IN",
        characterIdsJson = "[]",
        visualPrompt = "dramatic scene",
        dialogue = "你终于来了。",
        emotionMood = "tense",
        durationSeconds = durationSec,
        firstFrameUrl = "",
        lastFrameUrl = "",
        providerId = "mock_provider",
        modelName = "mock-v1",
        statusName = "COMPLETED",
        progressPercent = 100,
        remoteTaskId = "",
        remoteVideoUrl = "",
        localVideoPath = "",
        errorMessage = "",
        updatedAt = 1_700_000_000_000L,
        audioDurationMs = audioMs
    )
}
