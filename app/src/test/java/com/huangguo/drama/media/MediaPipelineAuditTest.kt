package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.QaVerdict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MediaPipelineAuditTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val pngSignature = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // 1. FrameExtractorHelper: 缺失 / 空 / 损坏 / 目录 / 取消传播
    // -------------------------------------------------------------------------

    @Test
    fun frameExtractor_handlesMissingEmptyCorruptedAndDirectoryTargetsSafely() = runTest {
        val workDir = tempFolder.newFolder("frame_audit")
        val outImage = File(workDir, "extracted_last.jpg")

        // 1) Missing video file
        val missingVideo = File(workDir, "does_not_exist.mp4")
        assertNull(FrameExtractorHelper.extractLastFrame(missingVideo, outImage))
        assertFalse(outImage.exists())

        // 2) 0-byte empty video file
        val emptyVideo = File(workDir, "empty.mp4").apply { writeBytes(ByteArray(0)) }
        assertNull(FrameExtractorHelper.extractLastFrame(emptyVideo, outImage))
        assertFalse(outImage.exists())

        // 3) Directory passed as video input
        assertNull(FrameExtractorHelper.extractLastFrame(workDir, outImage))

        // 4) Corrupted / forged bytes video file must return null and preserve existing output atomically without leaving .tmp
        outImage.writeBytes(byteArrayOf(1, 2, 3))
        val corruptedVideo = File(workDir, "corrupt.mp4").apply {
            writeBytes(byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77))
        }
        assertNull(FrameExtractorHelper.extractLastFrame(corruptedVideo, outImage))
        assertTrue("Existing output file should remain intact atomically on failed extraction", outImage.exists())
        assertTrue(outImage.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        assertFalse("No stale .tmp file should remain", File(workDir, "${outImage.name}.tmp").exists())

        // 5) Existing directory passed as outputImageFile must return null without deleting directory
        val dirAsOutput = File(workDir, "output_is_dir").apply { mkdirs() }
        assertNull(FrameExtractorHelper.extractLastFrame(corruptedVideo, dirAsOutput))
        assertTrue("Directory passed as output path must not be deleted", dirAsOutput.exists() && dirAsOutput.isDirectory)
    }

    @Test
    fun frameExtractor_propagatesCancellationExceptionWithoutSwallowing() = runTest {
        val workDir = tempFolder.newFolder("frame_cancel")
        val fakeVideo = File(workDir, "fake_video.mp4").apply {
            writeBytes(buildMinimalMp4HeaderBytes())
        }
        val outImage = File(workDir, "cancel_out.jpg")

        val cancelledJob = Job().apply { cancel(CancellationException("user cancelled")) }
        var caughtCancellation = false
        try {
            withContext(cancelledJob) {
                FrameExtractorHelper.extractLastFrame(fakeVideo, outImage)
            }
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must propagate out of FrameExtractorHelper", caughtCancellation)
    }

    // -------------------------------------------------------------------------
    // 2. VideoQualityInspector: inspect & inspectExportedEpisode 边界判定
    // -------------------------------------------------------------------------

    @Test
    fun videoQualityInspector_inspectRejectsMissingEmptyZeroMinBytesAndTinyCorruptFiles() {
        val workDir = tempFolder.newFolder("vqi_inspect_audit")

        // Missing file
        val missing = File(workDir, "missing.mp4")
        val missingReport = VideoQualityInspector.inspect(missing)
        assertFalse(missingReport.passed)
        assertTrue(missingReport.reason.contains("不存在"))

        // Directory
        val dirReport = VideoQualityInspector.inspect(workDir)
        assertFalse(dirReport.passed)

        // 0-byte file (default minBytes)
        val zeroFile = File(workDir, "zero.mp4").apply { writeBytes(ByteArray(0)) }
        val zeroReport = VideoQualityInspector.inspect(zeroFile)
        assertFalse(zeroReport.passed)
        assertTrue(zeroReport.reason.contains("体积过小"))

        // 0-byte file must STILL fail even if caller passes minBytes = 0L
        val zeroWithZeroMin = VideoQualityInspector.inspect(zeroFile, minBytes = 0L)
        assertFalse("0-byte file must never pass inspect even with minBytes=0", zeroWithZeroMin.passed)

        // Tiny corrupted file (< 16 bytes)
        val tinyCorrupt = File(workDir, "tiny_corrupt.mp4").apply {
            writeBytes(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte()))
        }
        val tinyReport = VideoQualityInspector.inspect(tinyCorrupt, minBytes = 16L)
        assertFalse(tinyReport.passed)
        assertTrue(tinyReport.reason.contains("体积过小"))

        // 体积足够但不是视频容器的文件必须判失败，不能再被当成“基础校验通过”
        val nonVideoFile = File(workDir, "not_a_video.mp4").apply {
            writeBytes(ByteArray(64) { idx -> (idx + 1).toByte() })
        }
        val nonVideoReport = VideoQualityInspector.inspect(nonVideoFile, minBytes = 16L, minDurationMs = 800L)
        assertFalse("非视频容器文件不得通过质检", nonVideoReport.passed)
        assertEquals(QaVerdict.FAILED, nonVideoReport.verdict)
        assertTrue(nonVideoReport.reason.contains("容器"))

        // Normal MP4 ftyp header (>= 16 bytes) cannot be decoded here: it must be UNKNOWN, not verified-pass
        val mp4HeaderFile = File(workDir, "valid_header.mp4").apply {
            writeBytes(buildMinimalMp4HeaderBytes())
        }
        val headerReport = VideoQualityInspector.inspect(mp4HeaderFile, minBytes = 16L, minDurationMs = 800L)
        assertFalse(headerReport.passed)
        assertEquals(QaVerdict.UNKNOWN, headerReport.verdict)
        assertFalse("UNKNOWN 不得被当作已验证通过", headerReport.verified)
        assertTrue(headerReport.reason.isNotBlank())
    }

    @Test
    @Config(shadows = [SingleKeyframeRetriever::class])
    fun motionCheckSamplesActualFramesInAClipWithOneKeyframe() {
        val video = tempFolder.newFile("sparse-keyframes.mp4").apply { writeBytes(buildMinimalMp4HeaderBytes()) }
        ShadowMediaMetadataRetriever.addMetadata(video.absolutePath, MediaMetadataRetriever.METADATA_KEY_DURATION, "2000")
        fun addFrame(timeUs: Long, gray: Int) {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.rgb(gray, gray, gray))
            ShadowMediaMetadataRetriever.addFrame(video.absolutePath, timeUs, bitmap)
        }
        addFrame(0L, 60)
        addFrame(300_000L, 60)
        addFrame(1_000_000L, 120)
        addFrame(1_700_000L, 180)

        val report = VideoQualityInspector.inspect(video)

        assertEquals(QaVerdict.PASSED, report.verdict)
        assertTrue(report.motionDelta > 3.0)
    }

    @Implements(MediaMetadataRetriever::class)
    class SingleKeyframeRetriever : ShadowMediaMetadataRetriever() {
        @Implementation
        override fun getFrameAtTime(timeUs: Long, option: Int): Bitmap? {
            val frame = super.getFrameAtTime(if (option == MediaMetadataRetriever.OPTION_CLOSEST_SYNC) 0L else timeUs, option)
            return frame?.copy(Bitmap.Config.ARGB_8888, false)
        }
    }

    @Test
    fun videoQualityInspector_inspectExportedEpisodeHandlesBoundaryFiles() {
        val workDir = tempFolder.newFolder("vqi_export_audit")

        // Missing file
        val missing = File(workDir, "missing_ep.mp4")
        val missingQa = VideoQualityInspector.inspectExportedEpisode(missing)
        assertFalse(missingQa.passed)
        assertEquals(0L, missingQa.fileSizeBytes)
        assertTrue(missingQa.issues.isNotEmpty())

        // Directory
        val dirQa = VideoQualityInspector.inspectExportedEpisode(workDir)
        assertFalse(dirQa.passed)

        // 0-byte file
        val empty = File(workDir, "empty_ep.mp4").apply { writeBytes(ByteArray(0)) }
        val emptyQa = VideoQualityInspector.inspectExportedEpisode(empty)
        assertFalse(emptyQa.passed)
        assertEquals(0L, emptyQa.fileSizeBytes)
        assertTrue(emptyQa.summary.contains("空"))

        // Tiny corrupted file (10 bytes < 16 bytes threshold)
        val tiny = File(workDir, "tiny_ep.mp4").apply { writeBytes(ByteArray(10) { 0x5A }) }
        val tinyQa = VideoQualityInspector.inspectExportedEpisode(tiny)
        assertFalse(tinyQa.passed)
        assertEquals(10L, tinyQa.fileSizeBytes)
        assertTrue(tinyQa.summary.contains("体积过小"))

        // 体积足够但不是视频容器的成片必须判失败
        val nonVideoEp = File(workDir, "not_a_video_ep.mp4").apply {
            writeBytes(ByteArray(64) { idx -> (idx + 1).toByte() })
        }
        val nonVideoQa = VideoQualityInspector.inspectExportedEpisode(nonVideoEp)
        assertFalse("非视频容器成片不得通过质检", nonVideoQa.passed)
        assertEquals(QaVerdict.FAILED, nonVideoQa.verdict)
        assertTrue(nonVideoQa.summary.contains("容器"))

        // Normal MP4 ftyp header file (>= 16 bytes): metadata unavailable => UNKNOWN
        val validHeader = File(workDir, "valid_ep.mp4").apply {
            writeBytes(buildMinimalMp4HeaderBytes())
        }
        val validQa = VideoQualityInspector.inspectExportedEpisode(validHeader, expectedMinDurationMs = 1000L)
        assertFalse(validQa.passed)
        assertEquals(QaVerdict.UNKNOWN, validQa.verdict)
        assertFalse(validQa.verified)
        assertEquals(validHeader.length(), validQa.fileSizeBytes)
        assertTrue(validQa.summary.isNotBlank())
    }

    // -------------------------------------------------------------------------
    // 3. DramaCoverPosterGenerator: 空标题 / 超长标题 / 特殊符号 / 异常背景图
    // -------------------------------------------------------------------------

    @Test
    fun coverPosterGenerator_handlesBlankLongAndSpecialCharInputsIntoValidVerticalPng() {
        val outDir = tempFolder.newFolder("poster_audit")

        // Case A: Blank / whitespace-only title, episode title, hook, logline
        val blankProject = DramaProject(
            id = "proj_blank",
            title = "   \n\t  ",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "   "
        )
        val blankEpisode = Episode(
            id = "ep_blank",
            projectId = blankProject.id,
            episodeNumber = 1,
            title = "   ",
            synopsis = "",
            hookEnding = "   "
        )
        val blankOut = File(outDir, "poster_blank.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = blankProject,
            episode = blankEpisode,
            outputFile = blankOut,
            width = 540,
            height = 960
        )
        assertValidVerticalPng(blankOut, expectedWidth = 540, expectedHeight = 960)

        // Case B: Ultra-long title, episode title, and hook copy
        val longTitle = "绝世龙王归来之豪门复仇记".repeat(12)
        val longProject = DramaProject(
            id = "proj_long",
            title = longTitle,
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "隐忍三年终成王，今夜全城权贵齐聚一堂见证真身！".repeat(8)
        )
        val longEpisode = Episode(
            id = "ep_long",
            projectId = longProject.id,
            episodeNumber = 999999,
            title = "第999999集超长副标题测试包含中英文MixedText1234567890".repeat(5),
            synopsis = "超长梗概",
            hookEnding = "下一秒全场寂静，所有人都没想到真正的幕后老板竟然是他！".repeat(6)
        )
        val longOut = File(outDir, "poster_long.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = longProject,
            episode = longEpisode,
            outputFile = longOut,
            width = 720,
            height = 1280
        )
        assertValidVerticalPng(longOut, expectedWidth = 720, expectedHeight = 1280)

        // Case C: Special symbols, quotes, newlines, path chars, and emoji surrogate pairs
        val specialProject = DramaProject(
            id = "proj_special",
            title = "🔥\"霸总\\归来\"/第1幕\n../:*?<>|💥👑",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "“真相”\t不止一个\r\n'谁在说谎'?"
        )
        val specialEpisode = Episode(
            id = "ep_special",
            projectId = specialProject.id,
            episodeNumber = 2,
            title = "「反转」\"暴雨夜\"\n\\path/to/secret?*",
            synopsis = "特殊符号测试",
            hookEnding = "💥他冷笑：\"这块地\\其实早就姓林！\"\n下一集更炸裂🔥🔥🔥"
        )
        val corruptBackdrop = File(outDir, "bad_backdrop.png").apply {
            writeBytes(byteArrayOf(0x10, 0x20, 0x30))
        }
        val specialOut = File(outDir, "poster_special.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = specialProject,
            episode = specialEpisode,
            outputFile = specialOut,
            backdropImageFile = corruptBackdrop,
            width = 540,
            height = 960
        )
        assertValidVerticalPng(specialOut, expectedWidth = 540, expectedHeight = 960)

        // Ensure no .tmp residue files exist
        val leftoverTmp = outDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("No temporary files should remain: $leftoverTmp", leftoverTmp.isEmpty())
    }

    @Test
    fun coverPosterGenerator_rejectsNonPositiveDimensions() {
        val outFile = File(tempFolder.newFolder("poster_invalid_dim"), "invalid.png")
        val project = DramaProject(id = "p", title = "标题", genre = DramaGenre.GOD_OF_WAR, logline = "简介")
        val episode = Episode(id = "e", projectId = "p", episodeNumber = 1, title = "第1集", synopsis = "")

        try {
            DramaCoverPosterGenerator.generateCoverPoster(project, episode, outFile, width = 0, height = 960)
            fail("Expected IllegalArgumentException for width <= 0")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            DramaCoverPosterGenerator.generateCoverPoster(project, episode, outFile, width = 540, height = -1)
            fail("Expected IllegalArgumentException for height <= 0")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    // -------------------------------------------------------------------------
    // 4. JianyingDraftExporter: 特殊字符 JSON 转义 / ZIP 完整性 / 空分镜 / ID 冲突
    // -------------------------------------------------------------------------

    @Test
    fun jianyingExporter_generatesValidJsonAndZipWithQuotesNewlinesAndPathChars() {
        val srcDir = tempFolder.newFolder("jy_special_src")
        val outDir = tempFolder.newFolder("jy_special_out")
        val video1 = File(srcDir, "clip1.mp4").apply { writeBytes(buildMinimalMp4HeaderBytes()) }
        val video2 = File(srcDir, "clip2.mp4").apply { writeBytes(buildMinimalMp4HeaderBytes()) }
        val audio1 = File(srcDir, "voice1.mp3").apply { writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00)) }

        val project = DramaProject(
            id = "proj_\"special\"/1",
            title = "霸总\"归来\"\\逆袭\n全城:*?<>|",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "双引号\"与换行\n测试"
        )
        val episode = Episode(
            id = "../../ep:unsafe*name?\"<>|\n" + "x".repeat(200),
            projectId = project.id,
            episodeNumber = 5,
            title = "第5集\"打脸\"\r\n反击/现场",
            synopsis = "包含特殊字符的剧集"
        )
        val dialogueWithSpecialChars = "她冷笑一声：\"你以为\\这就能赢我？\"\n下一秒，她掏出'绝密协议'\t——全场震惊！"
        val shots = listOf(
            StoryboardShot(
                id = "dup_id_3",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "宴会厅特写",
                dialogue = dialogueWithSpecialChars,
                durationSeconds = 4,
                localVideoPath = video1.absolutePath,
                localAudioPath = audio1.absolutePath,
                audioDurationMs = 3200L
            ),
            StoryboardShot(
                id = "dup/id",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "镜头推进",
                dialogue = "第二句\"台词\"\\测试",
                durationSeconds = 3,
                localVideoPath = video2.absolutePath
            ),
            StoryboardShot(
                id = "dup/id",
                episodeId = episode.id,
                projectId = project.id,
                shotIndex = 3,
                visualPrompt = "反打特写",
                dialogue = "第三句台词",
                durationSeconds = 3,
                localVideoPath = video2.absolutePath
            )
        )

        val exporter = JianyingDraftExporter()
        val zipFile = exporter.exportDraftZip(
            project = project,
            episode = episode,
            shots = shots,
            outputDir = outDir
        )

        assertTrue("ZIP bundle should exist and be non-empty", zipFile.exists() && zipFile.length() > 0L)
        assertFalse("ZIP filename must not contain path traversal", zipFile.name.contains(".."))
        assertTrue("ZIP filename length must stay safely bounded", zipFile.name.length < 120)

        // Verify no .tmp files left behind
        val tmpFiles = outDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("No temporary zip files should remain", tmpFiles.isEmpty())

        // Read all ZIP entries and parse both JSON files
        val entries = readZipEntries(zipFile)
        assertTrue("ZIP must contain draft_content.json", entries.containsKey("draft_content.json"))
        assertTrue("ZIP must contain draft_meta_info.json", entries.containsKey("draft_meta_info.json"))

        val contentText = entries.getValue("draft_content.json").toString(Charsets.UTF_8)
        val metaText = entries.getValue("draft_meta_info.json").toString(Charsets.UTF_8)

        val contentJson = Json.parseToJsonElement(contentText).jsonObject
        val metaJson = Json.parseToJsonElement(metaText).jsonObject

        // Draft name must be single-line (no raw CR/LF) and valid JSON
        val draftName = contentJson["name"]!!.jsonPrimitive.content
        assertFalse("Draft name should not contain raw newlines", draftName.contains('\n') || draftName.contains('\r'))
        assertEquals(draftName, metaJson["draft_name"]!!.jsonPrimitive.content)

        // Dialogue with quotes, backslashes, newlines, tabs must round-trip intact via JSON
        val textMaterials = contentJson["materials"]!!.jsonObject["texts"]!!.jsonArray
        assertEquals(3, textMaterials.size)
        assertEquals(dialogueWithSpecialChars, Json.parseToJsonElement(textMaterials[0].jsonObject["content"]!!.jsonPrimitive.content).jsonObject["text"]!!.jsonPrimitive.content)

        // All 3 video materials must have unique IDs even with pre-existing dup_id_3 + colliding dup/id
        val videoMaterials = contentJson["materials"]!!.jsonObject["videos"]!!.jsonArray
        assertEquals(3, videoMaterials.size)
        val videoIds = videoMaterials.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertEquals("Video material IDs must be strictly unique", 3, videoIds.toSet().size)

        // Every referenced media path inside draft_content.json must exist inside the ZIP
        for (mat in videoMaterials) {
            val relPath = mat.jsonObject["path"]!!.jsonPrimitive.content
            assertTrue("ZIP must contain referenced video $relPath", entries.containsKey(relPath))
        }
        val audioMaterials = contentJson["materials"]!!.jsonObject["audios"]!!.jsonArray
        for (mat in audioMaterials) {
            val relPath = mat.jsonObject["path"]!!.jsonPrimitive.content
            assertTrue("ZIP must contain referenced audio $relPath", entries.containsKey(relPath))
        }
    }

    @Test
    fun jianyingExporter_handlesEmptyShotListWithBgmGracefullyWithoutZeroDurationBgmTrack() {
        val srcDir = tempFolder.newFolder("jy_empty_src")
        val outDir = tempFolder.newFolder("jy_empty_out")
        val bgmFile = File(srcDir, "bgm.wav").apply {
            writeBytes("RIFF____WAVEfmt ".toByteArray(Charsets.US_ASCII) + ByteArray(64) { 1 })
        }

        val project = DramaProject(
            id = "proj_empty",
            title = "   ",
            genre = DramaGenre.GOD_OF_WAR,
            logline = ""
        )
        val episode = Episode(
            id = "   ",
            projectId = project.id,
            episodeNumber = 1,
            title = "   ",
            synopsis = ""
        )

        val exporter = JianyingDraftExporter()
        val zipFile = exporter.exportDraftZip(
            project = project,
            episode = episode,
            shots = emptyList(),
            outputDir = outDir,
            bgmFile = bgmFile
        )

        assertTrue(zipFile.exists() && zipFile.length() > 0L)
        val entries = readZipEntries(zipFile)
        assertTrue(entries.containsKey("draft_content.json"))
        assertTrue(entries.containsKey("draft_meta_info.json"))

        val contentJson = Json.parseToJsonElement(
            entries.getValue("draft_content.json").toString(Charsets.UTF_8)
        ).jsonObject
        assertEquals(0L, contentJson["duration"]!!.jsonPrimitive.long)

        val tracks = contentJson["tracks"]!!.jsonArray
        val trackIds = tracks.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertFalse(
            "Empty timeline must not emit a 0-duration BGM track",
            "track_bgm_0" in trackIds
        )
    }

    // -------------------------------------------------------------------------
    // 5. EpisodeVideoAssembler & EpisodeMediaComposer 边界容错
    // -------------------------------------------------------------------------

    @Test
    fun assemblerSanitizeDisplayName_stripsTraversalControlCharsAndBoundsLength() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val assembler = EpisodeVideoAssembler(context)

        val traversal = assembler.sanitizeDisplayName("../../../evil\u0000name:1.mp4")
        assertFalse(traversal.contains(".."))
        assertFalse(traversal.contains('/'))
        assertFalse(traversal.contains('\u0000'))
        assertTrue(traversal.isNotBlank())

        val superLong = assembler.sanitizeDisplayName("剧名".repeat(200) + ".mp4")
        assertTrue("Sanitized display name must be bounded", superLong.length <= 120)
    }

    @Test
    fun composer_rejectsOnlyEmptyOrMissingSegments() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val workDir = tempFolder.newFolder("composer_audit")
        val emptyFile = File(workDir, "zero.mp4").apply { writeBytes(ByteArray(0)) }
        val outFile = File(workDir, "out.mp4")

        try {
            composer.composeEpisode(
                segments = listOf(ShotRenderSegment(videoFile = emptyFile)),
                outputFile = outFile
            )
            fail("Expected IllegalArgumentException for 0-byte video segment")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun buildMinimalMp4HeaderBytes(): ByteArray {
        // 24-byte ISO BMFF ftyp box ("ftypisom")
        return byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            0x66, 0x74, 0x79, 0x70, // "ftyp"
            0x69, 0x73, 0x6F, 0x6D, // "isom"
            0x00, 0x00, 0x02, 0x00,
            0x69, 0x73, 0x6F, 0x6D,
            0x6D, 0x70, 0x34, 0x31  // "mp41"
        )
    }

    private fun assertValidVerticalPng(file: File, expectedWidth: Int, expectedHeight: Int) {
        assertTrue("Poster PNG must exist: ${file.name}", file.exists())
        assertTrue("Poster PNG must be non-empty: ${file.name}", file.length() > 100L)

        val header = ByteArray(8)
        FileInputStream(file).use { input ->
            assertEquals(8, input.read(header))
        }
        assertArrayEquals("File must start with valid PNG signature", pngSignature, header)

        val decoded = BitmapFactory.decodeFile(file.absolutePath)
        assertNotNull("Poster PNG must be decodable by BitmapFactory", decoded)
        try {
            assertEquals(expectedWidth, decoded!!.width)
            assertEquals(expectedHeight, decoded.height)
            assertTrue("Poster must be vertical (height > width)", decoded.height > decoded.width)
        } finally {
            decoded?.recycle()
        }
    }

    private fun readZipEntries(zipFile: File): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            val buffer = ByteArray(4096)
            while (true) {
                val entry = zis.nextEntry ?: break
                val baos = ByteArrayOutputStream()
                while (true) {
                    val read = zis.read(buffer)
                    if (read <= 0) break
                    baos.write(buffer, 0, read)
                }
                result[entry.name] = baos.toByteArray()
                zis.closeEntry()
            }
        }
        return result
    }
}
