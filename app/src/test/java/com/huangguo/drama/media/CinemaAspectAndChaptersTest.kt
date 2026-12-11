package com.huangguo.drama.media

import android.graphics.BitmapFactory
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoProviderType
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CinemaAspectAndChaptersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val pngSignature = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    @Test
    fun promptCompilerInjectsSanitizedStoryBibleAnchorAcrossVideoAndKeyframePrompts() {
        val longStoryBible = buildString {
            append("北宋末年风雪边关，\n\n冷冽青灰胶片色调，")
            append("全书服化道严格采用麻布粗衣与暗纹玄铁甲胄，")
            append("杜绝现代荧光配色与塑料质感。")
            append("细节补充：".repeat(35))
        }
        val project = DramaProject(
            id = "proj_bible_1",
            title = "雪夜长安行",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "风雪边关疑云重重，少年孤身入局",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            storyBibleNotes = longStoryBible
        )
        val shot = StoryboardShot(
            id = "shot_bible_1",
            episodeId = "ep_bible_1",
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "城门风雪漫天，火把在城头摇曳",
            dialogue = "今晚谁也别想离开这座城。"
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_1",
                projectId = project.id,
                name = "顾清晏",
                roleTag = "男主",
                appearancePrompt = "剑眉星目，面容冷峻",
                wardrobePrompt = "玄色暗纹披风"
            )
        )

        val chinesePrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = project,
            shot = shot,
            characters = characters
        )
        assertTrue(chinesePrompt.contains("【全书美术与时代设定锚点（Story Bible）】"))
        assertTrue(chinesePrompt.contains("北宋末年风雪边关， 冷冽青灰胶片色调"))
        val chineseAnchorLine = chinesePrompt.lines()
            .first { it.startsWith("【全书美术与时代设定锚点（Story Bible）】") }
        val chineseAnchorContent = chineseAnchorLine.removePrefix("【全书美术与时代设定锚点（Story Bible）】")
        assertTrue("Story Bible anchor should be capped at 600 chars", chineseAnchorContent.length <= 600)
        assertFalse("Story Bible anchor should not contain raw newlines", chineseAnchorContent.contains("\n"))

        val runwayPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = project,
            shot = shot,
            characters = characters
        )
        assertTrue(runwayPrompt.contains("Story Bible (Art & Era Anchor):"))
        assertTrue(runwayPrompt.contains("北宋末年风雪边关， 冷冽青灰胶片色调"))

        val keyframePrompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = characters
        )
        assertTrue(keyframePrompt.contains("全书美术与时代设定锚点（Story Bible）："))
        assertTrue(keyframePrompt.contains("北宋末年风雪边关， 冷冽青灰胶片色调"))

        val blankBibleProject = project.copy(storyBibleNotes = "   \n\t  ")
        val promptWithoutBible = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = blankBibleProject,
            shot = shot,
            characters = characters
        )
        assertFalse(promptWithoutBible.contains("Story Bible"))
    }

    @Test
    fun dramaCoverPosterGeneratorSupportsLandscape16x9AndPreservesPortraitDefault() {
        val outDir = tempFolder.newFolder("cinema_posters")
        val project = DramaProject(
            id = "proj_poster_cinema",
            title = "雪中悍刀行",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "千里江湖路，一剑入长安",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio
        )
        val episode = Episode(
            id = "ep_poster_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "风雪初逢",
            synopsis = "少年携刀踏雪入北凉。",
            hookEnding = "一剑出鞘，漫天风雪骤停！"
        )

        val landscapeOut = File(outDir, "poster_16_9.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = landscapeOut,
            aspectRatio = "16:9"
        )
        assertTrue(landscapeOut.exists() && landscapeOut.length() > 100L)
        assertValidPngHeader(landscapeOut)
        val landscapeBitmap = BitmapFactory.decodeFile(landscapeOut.absolutePath)
        assertNotNull("16:9 poster should decode cleanly", landscapeBitmap)
        try {
            assertEquals(1920, landscapeBitmap!!.width)
            assertEquals(1080, landscapeBitmap.height)
        } finally {
            landscapeBitmap?.recycle()
        }

        val cinema21x9Out = File(outDir, "poster_21_9.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = cinema21x9Out,
            aspectRatio = "21:9"
        )
        assertValidPngHeader(cinema21x9Out)
        val cinemaBitmap = BitmapFactory.decodeFile(cinema21x9Out.absolutePath)
        assertNotNull("21:9 poster should decode cleanly", cinemaBitmap)
        try {
            assertEquals(1920, cinemaBitmap!!.width)
            assertEquals(1080, cinemaBitmap.height)
        } finally {
            cinemaBitmap?.recycle()
        }

        val defaultPortraitOut = File(outDir, "poster_default.png")
        DramaCoverPosterGenerator.generateCoverPoster(
            project = project,
            episode = episode,
            outputFile = defaultPortraitOut
        )
        assertValidPngHeader(defaultPortraitOut)
        val portraitBitmap = BitmapFactory.decodeFile(defaultPortraitOut.absolutePath)
        assertNotNull("Default portrait poster should decode cleanly", portraitBitmap)
        try {
            assertEquals(1080, portraitBitmap!!.width)
            assertEquals(1920, portraitBitmap.height)
        } finally {
            portraitBitmap?.recycle()
        }

        val leftoverTmp = outDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("No temporary .tmp files should remain", leftoverTmp.isEmpty())
    }

    @Test
    fun srtSubtitleExporterExportsChapterTimestampsWithMmSsAndHhMmSsAndNoDuplicatePrefix() {
        val outDir = tempFolder.newFolder("chapter_timestamps")
        val outputFile = File(outDir, "chapters.txt")

        val ep1 = Episode(
            id = "ep_1",
            projectId = "proj_long",
            episodeNumber = 1,
            title = "风雪初逢",
            synopsis = "第一章"
        )
        val ep2 = Episode(
            id = "ep_2",
            projectId = "proj_long",
            episodeNumber = 2,
            title = "第2章 暗夜来客",
            synopsis = "第二章"
        )
        val ep3 = Episode(
            id = "ep_3",
            projectId = "proj_long",
            episodeNumber = 3,
            title = "决战长安城",
            synopsis = "第三章"
        )
        val ep4 = Episode(
            id = "ep_4",
            projectId = "proj_long",
            episodeNumber = 4,
            title = "   ",
            synopsis = "第四章"
        )

        val fallbackShots = listOf(
            StoryboardShot(
                id = "s_fallback_1",
                episodeId = ep3.id,
                projectId = "proj_long",
                shotIndex = 1,
                visualPrompt = "城楼对峙",
                dialogue = "开始吧",
                durationSeconds = 30
            ),
            StoryboardShot(
                id = "s_fallback_2",
                episodeId = ep3.id,
                projectId = "proj_long",
                shotIndex = 2,
                visualPrompt = "剑影交错",
                dialogue = "胜负已分",
                durationSeconds = 35
            )
        )

        val chapterItems = listOf(
            Triple(ep1, emptyList<StoryboardShot>(), 125_000L),      // 00:00 -> +2m05s
            Triple(ep2, emptyList<StoryboardShot>(), 3_540_000L),    // 02:05 -> +59m00s => 01:01:05
            Triple(ep3, fallbackShots, 0L),                          // 01:01:05 -> +65s (estimated) => 01:02:10
            Triple(ep4, emptyList<StoryboardShot>(), 60_000L)        // 01:02:10
        )

        val content = SrtSubtitleExporter.exportChapterTimestamps(
            chapterItems = chapterItems,
            outputFile = outputFile
        )

        val expected = listOf(
            "00:00 第1章 风雪初逢",
            "02:05 第2章 暗夜来客",
            "01:01:05 第3章 决战长安城",
            "01:02:10 第4章"
        ).joinToString("\n")

        assertEquals(expected, content)
        assertTrue("Timestamp directory file should exist", outputFile.exists())
        assertEquals(expected, outputFile.readText(Charsets.UTF_8))

        val leftoverTmp = outDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("No temporary .tmp files should remain", leftoverTmp.isEmpty())
    }

    private fun assertValidPngHeader(file: File) {
        val bytes = file.readBytes()
        assertTrue("PNG file too short: ${bytes.size}", bytes.size >= pngSignature.size)
        assertArrayEquals(pngSignature, bytes.copyOfRange(0, pngSignature.size))
    }
}
