package com.huangguo.drama.media

import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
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
import org.w3c.dom.Element
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class Wave7ProExportersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // region 1. FcpXmlTimelineExporter

    @Test
    fun fcpxml_removesDeprecatedAssetSrcEliminates24fpsDriftAndMapsNegativeAudioOffset() {
        val mediaDir = tempFolder.newFolder("fcp_media")
        val video1 = File(mediaDir, "v1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val voice1 = File(mediaDir, "voice1.mp3").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

        val project = sampleProjectEntity("proj_fcp", "帧对齐测试")
        val episode = sampleEpisodeEntity("ep_fcp", project.id, 1, "第一集")
        // 1350ms at 24fps = 32.4 frames -> rounds to 32 frames.
        // Without frame accumulator: 2700ms * 24 / 1000 = 64.8 -> 65 frames (1-frame drift!).
        // With integer frame accumulator: offsets must be 0, 32/24 (4/3s), 64/24 (8/3s), total = 96/24 (4s).
        val shots = listOf(
            sampleShotEntity(
                id = "s1",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                durationSeconds = 3,
                trimStartMs = 0L,
                trimEndMs = 1350L,
                localVideoPath = video1.absolutePath,
                localAudioPath = voice1.absolutePath,
                audioDurationMs = 2000L,
                audioOffsetMs = -500L,
                sfxCue = "none"
            ),
            sampleShotEntity(
                id = "s2",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                durationSeconds = 3,
                trimStartMs = 0L,
                trimEndMs = 1350L,
                localVideoPath = video1.absolutePath,
                sfxCue = "none"
            ),
            sampleShotEntity(
                id = "s3",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 3,
                durationSeconds = 3,
                trimStartMs = 0L,
                trimEndMs = 1350L,
                localVideoPath = video1.absolutePath,
                sfxCue = "none"
            )
        )

        val outFile = File(tempFolder.newFolder("fcp_out"), "drift_check.fcpxml")
        FcpXmlTimelineExporter().exportEpisodeFcpXml(
            project = project,
            episode = episode,
            shots = shots,
            reviewNotes = emptyList(),
            outputFile = outFile,
            options = FcpXmlExportOptions(
                frameRate = 24,
                includeReviewMarkers = false,
                includeBgmAndSfxTracks = false
            )
        )

        val doc = parseXml(outFile.readText(Charsets.UTF_8))
        val root = doc.documentElement

        // Verify <asset> does NOT have deprecated top-level src attribute, only <media-rep> has src
        val assets = root.getElementsByTagName("asset")
        assertTrue(assets.length >= 2)
        for (i in 0 until assets.length) {
            val assetEl = assets.item(i) as Element
            assertFalse(
                "Asset ${assetEl.getAttribute("id")} should not carry deprecated top-level src attribute",
                assetEl.hasAttribute("src")
            )
            val mediaReps = directChildElements(assetEl, "media-rep")
            assertEquals(1, mediaReps.size)
            assertEquals("original-media", mediaReps[0].getAttribute("kind"))
            assertTrue(mediaReps[0].getAttribute("src").startsWith("file:///"))
        }

        // Verify integer frame accumulator (no 1-frame drift at 24fps)
        val sequence = root.getElementsByTagName("sequence").item(0) as Element
        assertEquals("4s", sequence.getAttribute("duration"))

        val spine = root.getElementsByTagName("spine").item(0) as Element
        val clips = directChildElements(spine, "asset-clip")
        assertEquals(3, clips.size)
        assertEquals("0s", clips[0].getAttribute("offset"))
        assertEquals("4/3s", clips[0].getAttribute("duration"))
        assertEquals("4/3s", clips[1].getAttribute("offset"))
        assertEquals("4/3s", clips[1].getAttribute("duration"))
        assertEquals("8/3s", clips[2].getAttribute("offset"))
        assertEquals("4/3s", clips[2].getAttribute("duration"))

        // Verify negative audioOffsetMs (-500ms) maps to audio clip start="1/2s" and offset="0s"
        val attachedAudio = directChildElements(clips[0], "asset-clip")
        assertEquals(1, attachedAudio.size)
        assertEquals("dialogue", attachedAudio[0].getAttribute("audioRole"))
        assertEquals("0s", attachedAudio[0].getAttribute("offset"))
        assertEquals("1/2s", attachedAudio[0].getAttribute("start"))
    }

    @Test
    fun fcpxml_exportFcpXmlPackageZipBundlesMediaWithRelativePaths() {
        val mediaDir = tempFolder.newFolder("fcp_pkg_src")
        val video1 = File(mediaDir, "scene_01.mp4").apply { writeBytes("VIDEO_PAYLOAD".toByteArray()) }
        val voice1 = File(mediaDir, "dialog_01.mp3").apply { writeBytes("VOICE_PAYLOAD".toByteArray()) }
        val bgm1 = File(mediaDir, "bgm_theme.wav").apply { writeBytes("BGM_PAYLOAD".toByteArray()) }

        val project = sampleProjectEntity("proj_pkg", "自包含工程")
        val episode = sampleEpisodeEntity("ep_pkg", project.id, 1, "雨夜")
        val shots = listOf(
            sampleShotEntity(
                id = "s_pkg_1",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                durationSeconds = 4,
                localVideoPath = video1.absolutePath,
                localAudioPath = voice1.absolutePath,
                audioDurationMs = 3000L,
                sfxCue = "none"
            )
        )

        val outDir = tempFolder.newFolder("fcp_pkg_out")
        val outZip = File(outDir, "project_pack.zip")
        val result = FcpXmlTimelineExporter().exportFcpXmlPackageZip(
            project = project,
            episode = episode,
            shots = shots,
            reviewNotes = emptyList(),
            outputZipFile = outZip,
            options = FcpXmlExportOptions(frameRate = 24, includeBgmAndSfxTracks = true),
            bgmFile = bgm1
        )

        assertEquals(outZip, result.xmlFile)
        assertTrue(outZip.exists() && outZip.length() > 0L)
        assertEquals(0, result.missingMediaCount)

        val entries = readZipEntries(outZip)
        assertTrue("XML entry should exist", entries.containsKey("project_pack.fcpxml"))
        assertTrue("Video should be packaged in media/", entries.containsKey("media/scene_01.mp4"))
        assertTrue("Voice should be packaged in media/", entries.containsKey("media/dialog_01.mp3"))
        assertTrue("BGM should be packaged in media/", entries.containsKey("media/bgm_theme.wav"))
        assertEquals("VIDEO_PAYLOAD", String(entries["media/scene_01.mp4"]!!))
        assertEquals("VOICE_PAYLOAD", String(entries["media/dialog_01.mp3"]!!))
        assertEquals("BGM_PAYLOAD", String(entries["media/bgm_theme.wav"]!!))

        val xmlText = String(entries["project_pack.fcpxml"]!!, Charsets.UTF_8)
        assertTrue(xmlText.contains("src=\"file://./media/scene_01.mp4\""))
        assertTrue(xmlText.contains("src=\"file://./media/dialog_01.mp3\""))
        assertTrue(xmlText.contains("src=\"file://./media/bgm_theme.wav\""))

        val leftoverTmp = outDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue("No .tmp files should remain", leftoverTmp.isEmpty())
    }

    // endregion

    // region 2. JianyingDraftExporter

    @Test
    fun jianying_exportsTransitionsRichTextSubtitlesCleanMetaPathsAndMultiChapterBgm() {
        val mediaDir = tempFolder.newFolder("jy_src")
        val v1 = File(mediaDir, "v1.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val v2 = File(mediaDir, "v2.mp4").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        val bgm1 = File(mediaDir, "ch1_bgm.wav").apply { writeBytes(byteArrayOf(9, 10, 11, 12)) }

        val project = DramaProject(
            id = "proj_jy",
            title = "剪映加固测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "测试转场与富文本字幕",
            aspectRatio = "16:9"
        )
        val ep1 = Episode(
            id = "ep_jy_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "初章",
            synopsis = "第一章"
        )
        val shots = listOf(
            StoryboardShot(
                id = "jy_s1",
                episodeId = ep1.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "开场",
                dialogue = "风起云涌。",
                sfxCue = "none",
                transitionType = "flash_white",
                durationSeconds = 4,
                localVideoPath = v1.absolutePath
            ),
            StoryboardShot(
                id = "jy_s2",
                episodeId = ep1.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "收尾",
                dialogue = "一切才刚开始。",
                sfxCue = "none",
                transitionType = "cut",
                durationSeconds = 3,
                localVideoPath = v2.absolutePath
            )
        )

        val exporter = JianyingDraftExporter()

        // Single-episode bundle checks
        val bundleDir = exporter.exportDraftBundle(project, ep1, shots, tempFolder.newFolder("jy_single"))
        val singleContent = Json.parseToJsonElement(
            File(bundleDir, "draft_content.json").readText(Charsets.UTF_8)
        ).jsonObject
        val singleMeta = Json.parseToJsonElement(
            File(bundleDir, "draft_meta_info.json").readText(Charsets.UTF_8)
        ).jsonObject

        // Clean sandbox paths in draft_meta_info.json
        assertEquals("", singleMeta["draft_root_path"]!!.jsonPrimitive.content)
        assertEquals("", singleMeta["draft_fold_path"]!!.jsonPrimitive.content)

        // Transitions in materials.transitions and extra_material_refs
        val transitions = singleContent["materials"]!!.jsonObject["transitions"]!!.jsonArray
        assertEquals(1, transitions.size)
        val trnObj = transitions[0].jsonObject
        val trnId = trnObj["id"]!!.jsonPrimitive.content
        assertEquals("transition", trnObj["type"]!!.jsonPrimitive.content)
        assertEquals("flash_white", trnObj["transition_type"]!!.jsonPrimitive.content)

        val videoSegments = singleContent["tracks"]!!.jsonArray[0].jsonObject["segments"]!!.jsonArray
        val firstRefs = videoSegments[0].jsonObject["extra_material_refs"]!!.jsonArray
        assertEquals(1, firstRefs.size)
        assertEquals(trnId, firstRefs[0].jsonPrimitive.content)
        assertFalse(videoSegments[1].jsonObject.containsKey("extra_material_refs"))

        // Rich-text JSON string in materials.texts[].content
        val texts = singleContent["materials"]!!.jsonObject["texts"]!!.jsonArray
        assertEquals(2, texts.size)
        val rawRichText = texts[0].jsonObject["content"]!!.jsonPrimitive.content
        val parsedRichText = Json.parseToJsonElement(rawRichText).jsonObject
        assertEquals("风起云涌。", parsedRichText["text"]!!.jsonPrimitive.content)
        assertTrue(parsedRichText["styles"]!!.jsonArray.isNotEmpty())

        // Multi-chapter export with bgmFilesByEpisodeId
        val multiZip = File(tempFolder.newFolder("jy_multi"), "multi_bgm.zip")
        exporter.exportMultiChapterJianyingDraft(
            project = project,
            chapters = listOf(ep1 to shots),
            outputZipFile = multiZip,
            bgmFilesByEpisodeId = mapOf(ep1.id to bgm1)
        )
        val zipEntries = readZipEntries(multiZip)
        val multiContent = Json.parseToJsonElement(
            String(zipEntries["draft_content.json"]!!, Charsets.UTF_8)
        ).jsonObject
        val multiMeta = Json.parseToJsonElement(
            String(zipEntries["draft_meta_info.json"]!!, Charsets.UTF_8)
        ).jsonObject

        assertEquals("", multiMeta["draft_root_path"]!!.jsonPrimitive.content)
        assertEquals("", multiMeta["draft_fold_path"]!!.jsonPrimitive.content)

        val trackIds = multiContent["tracks"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertTrue("Multi-chapter draft should include track_bgm_0", "track_bgm_0" in trackIds)
        val bgmTrack = multiContent["tracks"]!!.jsonArray.first { it.jsonObject["id"]!!.jsonPrimitive.content == "track_bgm_0" }.jsonObject
        assertEquals(1, bgmTrack["segments"]!!.jsonArray.size)
        assertEquals(7_000_000L, bgmTrack["segments"]!!.jsonArray[0].jsonObject["target_timerange"]!!.jsonObject["duration"]!!.jsonPrimitive.long)
    }

    // endregion

    // region 3. StoryboardPdfExporter

    @Test
    fun storyboardPdf_dynamicFlowPaginationAndFallbackFontResources() {
        val project = sampleProjectEntity("proj_pdf", "动态分页测试")
        val episode = sampleEpisodeEntity("ep_pdf", project.id, 1, "长文本分镜")
        val longText = "暴雨倾盆的霓虹长街上，主角独自迎向重重包围，镜头从雨水滴落的刀尖缓缓拉升至全景。".repeat(12)
        val shots = (1..3).map { idx ->
            sampleShotEntity(
                id = "pdf_s$idx",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = idx,
                visualPrompt = longText,
                dialogue = "第 $idx 镜长台词：$longText",
                narration = "第 $idx 镜长旁白：$longText",
                durationSeconds = 5,
                sfxCue = "暴雨与雷鸣"
            )
        }
        val notes = shots.flatMap { s ->
            (1..5).map { n ->
                ShotReviewNote(
                    id = "note_${s.id}_$n",
                    shotId = s.id,
                    episodeId = episode.id,
                    projectId = project.id,
                    tagId = ReviewIssueTag.COMPOSITION.id,
                    comment = "批注 $n：需要调整画面构图与光影层次并保持人物视线一致。",
                    resolved = false
                )
            }
        }
        val notesByShot = notes.groupBy { it.shotId }

        val dynamicOpts = StoryboardPdfOptions(
            shotsPerPage = 3,
            includeVisualPrompt = true,
            includeDialogue = true,
            includeNarration = true,
            includeCameraMeta = true,
            dynamicFlowPagination = true
        )
        val fixedOpts = dynamicOpts.copy(dynamicFlowPagination = false)

        val dynamicPages = StoryboardPdfExporter.buildPaginatedPages(shots, notesByShot, dynamicOpts)
        val fixedPages = StoryboardPdfExporter.buildPaginatedPages(shots, notesByShot, fixedOpts)

        assertEquals(1, fixedPages.size)
        assertTrue(
            "Dynamic flow pagination should spill long cards to >1 page, got ${dynamicPages.size}",
            dynamicPages.size > fixedPages.size
        )

        // Verify fallback PDF declares /Type /Font and /Resources << /Font << /F1 3 0 R >> >>
        val pdfFile = File(tempFolder.newFolder("pdf_fallback"), "fallback.pdf")
        val strippedOpts = StoryboardPdfOptions(
            shotsPerPage = 3,
            includeVisualPrompt = false,
            includeDialogue = false,
            includeNarration = false,
            includeCameraMeta = false,
            dynamicFlowPagination = true
        )
        StoryboardPdfExporter.writeFallbackPdfAtomically(
            project = project,
            episode = episode,
            orderedShots = shots,
            pages = StoryboardPdfExporter.buildPaginatedPages(shots, emptyMap(), strippedOpts),
            options = strippedOpts,
            outputFile = pdfFile
        )

        val pdfText = pdfFile.readText(Charsets.ISO_8859_1)
        assertTrue(pdfText.startsWith("%PDF-1.4"))
        assertTrue(pdfText.contains("/Type /Font /Subtype /Type1 /BaseFont /Helvetica"))
        assertTrue(pdfText.contains("/Resources << /Font << /F1 3 0 R >> >>"))
        assertFalse("Dialogue switch off should omit D: in fallback stream", pdfText.contains("D:"))
        assertFalse("VisualPrompt switch off should omit V: in fallback stream", pdfText.contains("V:"))
    }

    // endregion

    // region 4. PublishPackageGenerator

    @Test
    fun publishPackage_centerCropsCoverAndStreamsVideoAsStoredWithoutDuplicateCopy() {
        val srcDir = tempFolder.newFolder("pub_src")
        val videoBytes = ByteArray(4096) { (it % 251).toByte() }
        val videoFile = File(srcDir, "master_1080p.mp4").apply { writeBytes(videoBytes) }

        // Create a real 160x90 (16:9) PNG cover image via JVM ImageIO reflection (Android SDK jar safe)
        val coverFile = File(srcDir, "cover_16x9.png")
        run {
            val bufImgCls = Class.forName("java.awt.image.BufferedImage")
            val typeIntArgb = bufImgCls.getField("TYPE_INT_ARGB").getInt(null)
            val srcImage = bufImgCls.getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .newInstance(160, 90, typeIntArgb)
            val imageIoCls = Class.forName("javax.imageio.ImageIO")
            val renderedImgCls = Class.forName("java.awt.image.RenderedImage")
            val writeMethod = imageIoCls.getMethod("write", renderedImgCls, String::class.java, File::class.java)
            writeMethod.invoke(null, srcImage, "png", coverFile)
        }

        val project = sampleProjectEntity("proj_pub", "发行包加固")
        val episode = sampleEpisodeEntity("ep_pub", project.id, 1, "高能首集")
        val shots = listOf(sampleShotEntity("pub_s1", episode.id, project.id, 1, durationSeconds = 10))

        val outRoot = tempFolder.newFolder("pub_out")
        val result = PublishPackageGenerator.generatePublishPackage(
            request = PublishPackageRequest(
                project = project,
                episodes = listOf(episode),
                shotsByEpisode = mapOf(episode.id to shots),
                videoFile = videoFile,
                coverFile = coverFile,
                platform = PublishPlatformPreset.XIAOHONGSHU_PORTRAIT
            ),
            outputRootDir = outRoot,
            createZip = true
        )

        assertNotNull(result.zipFile)
        val zipFile = result.zipFile!!

        // 1. Verify cover was center-cropped from 160x90 (16:9) to 3:4 -> 67x90
        val adaptedCover = File(result.packageDir, "cover/cover_16x9.png")
        assertTrue(adaptedCover.exists())
        val imageIoCls = Class.forName("javax.imageio.ImageIO")
        val croppedImg = imageIoCls.getMethod("read", File::class.java).invoke(null, adaptedCover)
        assertNotNull(croppedImg)
        val croppedW = croppedImg!!.javaClass.getMethod("getWidth").invoke(croppedImg) as Int
        val croppedH = croppedImg.javaClass.getMethod("getHeight").invoke(croppedImg) as Int
        assertEquals(67, croppedW)
        assertEquals(90, croppedH)

        // 2. Verify videoFile was NOT duplicated into packageDir/video/ when createZip = true
        val duplicatedVideo = File(result.packageDir, "video/master_1080p.mp4")
        assertFalse("Video should be streamed directly to ZIP without duplicate disk copy", duplicatedVideo.exists())

        // 3. Verify ZIP entry for video uses ZipEntry.STORED and matches exact bytes
        ZipFile(zipFile).use { zf ->
            val videoEntry = zf.getEntry("video/master_1080p.mp4")
            assertNotNull("ZIP must contain video/master_1080p.mp4", videoEntry)
            assertEquals(ZipEntry.STORED, videoEntry.method)
            assertEquals(videoBytes.size.toLong(), videoEntry.size)
            assertEquals(videoBytes.size.toLong(), videoEntry.compressedSize)
            val extractedBytes = zf.getInputStream(videoEntry).use { it.readBytes() }
            assertArrayEquals(videoBytes, extractedBytes)
        }
    }

    // endregion

    // region Helpers

    private fun parseXml(xml: String) =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
        }.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))

    private fun directChildElements(parent: Element, tagName: String): List<Element> {
        val result = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.tagName == tagName) {
                result += node
            }
        }
        return result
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

    private fun sampleProjectEntity(id: String, title: String) = DramaProjectEntity(
        id = id,
        title = title,
        genreName = "GOD_OF_WAR",
        logline = "测试简介",
        visualStyle = "电影写实",
        aspectRatio = "16:9",
        defaultProviderId = "mock",
        coverColorStart = 0xFF111111,
        coverColorEnd = 0xFF222222,
        isPublishedToTheater = false,
        updatedAt = 1_700_000_000_000L
    )

    private fun sampleEpisodeEntity(id: String, projectId: String, number: Int, title: String) = EpisodeEntity(
        id = id,
        projectId = projectId,
        episodeNumber = number,
        title = title,
        synopsis = "第${number}集简介",
        hookEnding = "悬念结尾",
        exportedVideoPath = "",
        exportedAt = 0L,
        bgmStyle = "none"
    )

    private fun sampleShotEntity(
        id: String,
        episodeId: String,
        projectId: String,
        shotIndex: Int,
        visualPrompt: String = "镜头画面",
        dialogue: String = "",
        narration: String = "",
        durationSeconds: Int = 4,
        trimStartMs: Long = 0L,
        trimEndMs: Long = 0L,
        localVideoPath: String = "",
        localAudioPath: String = "",
        audioDurationMs: Long = 0L,
        audioOffsetMs: Long = 0L,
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
        providerId = "mock",
        modelName = "mock-v1",
        statusName = "COMPLETED",
        progressPercent = 100,
        remoteTaskId = "",
        remoteVideoUrl = "",
        localVideoPath = localVideoPath,
        errorMessage = "",
        updatedAt = 1_700_000_000_000L,
        localAudioPath = localAudioPath,
        audioDurationMs = audioDurationMs,
        audioOffsetMs = audioOffsetMs,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        sfxCue = sfxCue,
        narration = narration
    )

    // endregion
}
