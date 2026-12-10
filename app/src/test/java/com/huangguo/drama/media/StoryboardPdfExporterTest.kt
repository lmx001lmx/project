package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
class StoryboardPdfExporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test(expected = IllegalArgumentException::class)
    fun exportEpisodeStoryboardPdf_emptyShotsThrowsIllegalArgumentException() {
        val outDir = tempFolder.newFolder("pdf_empty")
        val outputFile = File(outDir, "empty_storyboard.pdf")

        StoryboardPdfExporter.exportEpisodeStoryboardPdf(
            project = sampleProject(),
            episode = sampleEpisode(),
            shots = emptyList(),
            reviewNotes = emptyList(),
            outputFile = outputFile
        )
    }

    @Test
    fun exportEpisodeStoryboardPdf_sevenShotsPaginatedToThreePagesWithValidPdfAndNoTmpResidue() {
        val outDir = tempFolder.newFolder("pdf_seven_shots")
        val outputFile = File(outDir, "ep1_storyboard.pdf")

        // 准备一张真实本地缩略图与一张损坏文件，验证安全解码与占位降级
        val validThumb = File(outDir, "shot1_thumb.png")
        val bmp = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bmp).drawColor(Color.rgb(24, 96, 168))
            FileOutputStream(validThumb).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bmp.recycle()
        }
        val corruptThumb = File(outDir, "shot2_corrupt.png").apply {
            writeText("not-a-valid-png")
        }

        val shots = (1..7).map { index ->
            sampleShot(
                index = index,
                keyframeLocalPath = when (index) {
                    1 -> validThumb.absolutePath
                    2 -> corruptThumb.absolutePath
                    3 -> File(outDir, "nonexistent_$index.png").absolutePath
                    else -> ""
                }
            )
        }

        val notes = listOf(
            ShotReviewNote(
                id = "note_1",
                shotId = "shot_1",
                episodeId = "ep_1",
                projectId = "proj_1",
                tagId = ReviewIssueTag.COMPOSITION.id,
                comment = "主角偏左，建议微调构图中心",
                resolved = false
            ),
            ShotReviewNote(
                id = "note_2",
                shotId = "shot_1",
                episodeId = "ep_1",
                projectId = "proj_1",
                tagId = ReviewIssueTag.DIALOGUE.id,
                comment = "台词重音已修正",
                resolved = true
            )
        )

        val result = StoryboardPdfExporter.exportEpisodeStoryboardPdf(
            project = sampleProject(),
            episode = sampleEpisode(),
            shots = shots,
            reviewNotes = notes,
            outputFile = outputFile,
            options = StoryboardPdfOptions(
                shotsPerPage = 3,
                includeThumbnails = true,
                includeReviewNotes = true
            )
        )

        assertEquals(outputFile.absolutePath, result.pdfFile.absolutePath)
        assertEquals(3, result.pageCount)
        assertEquals(7, result.shotCount)
        assertTrue("PDF 文件应存在", outputFile.exists())
        assertTrue("PDF 文件应非空", outputFile.length() > 100L)

        val header = outputFile.inputStream().use { input ->
            val bytes = ByteArray(5)
            val read = input.read(bytes)
            if (read > 0) String(bytes, 0, read, Charsets.US_ASCII) else ""
        }
        assertEquals("%PDF-", header)

        val leftoverTmp = outDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue("不应存在 .tmp 临时文件残留: $leftoverTmp", leftoverTmp.isEmpty())
    }

    private fun sampleProject() = DramaProjectEntity(
        id = "proj_1",
        title = "暗夜追光者",
        genreName = "ANCIENT_MYSTERY",
        logline = "暴雨夜的一场真相逆转",
        visualStyle = "电影写实暗调",
        aspectRatio = "16:9",
        defaultProviderId = "mock",
        coverColorStart = 0xFF1E293B,
        coverColorEnd = 0xFF0F172A,
        isPublishedToTheater = false,
        updatedAt = 1_700_000_000_000L
    )

    private fun sampleEpisode() = EpisodeEntity(
        id = "ep_1",
        projectId = "proj_1",
        episodeNumber = 1,
        title = "雨夜证词",
        synopsis = "主角在雨夜码头与线人接头，揭开第一层谜团。",
        hookEnding = "黑衣人转身亮出徽章",
        exportedVideoPath = "",
        exportedAt = 0L
    )

    private fun sampleShot(
        index: Int,
        keyframeLocalPath: String = ""
    ) = StoryboardShotEntity(
        id = "shot_$index",
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = index,
        scaleName = if (index % 2 == 0) "CU" else "WS",
        cameraMovementName = if (index % 2 == 0) "PUSH_IN" else "FOLLOW",
        characterIdsJson = "[]",
        visualPrompt = "暴雨夜霓虹码头，人物神色凝重，电影级光影对比第 $index 镜",
        dialogue = "第 $index 镜台词：你确定今晚不会有人追踪？",
        emotionMood = "紧张",
        durationSeconds = 4,
        firstFrameUrl = "",
        lastFrameUrl = "",
        providerId = "mock",
        modelName = "mock-v1",
        statusName = "COMPLETED",
        progressPercent = 100,
        remoteTaskId = "",
        remoteVideoUrl = "",
        localVideoPath = "",
        errorMessage = "",
        updatedAt = 1_700_000_000_000L,
        keyframeLocalPath = keyframeLocalPath,
        sfxCue = "雨声、远处雷鸣",
        narration = "第 $index 镜旁白：雨水冲刷着码头的旧痕迹。"
    )
}
