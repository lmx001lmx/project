package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EndCardAndFilmGradeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun filmColorGradeFromIdResolvesAllPresetsAndFallsBackToNatural() {
        for (grade in FilmColorGrade.entries) {
            assertEquals(grade, FilmColorGrade.fromId(grade.id))
            assertEquals(grade, FilmColorGrade.fromId("  ${grade.id.uppercase()}  "))
        }

        assertEquals(FilmColorGrade.NATURAL, FilmColorGrade.fromId(""))
        assertEquals(FilmColorGrade.NATURAL, FilmColorGrade.fromId("   \t\n  "))
        assertEquals(FilmColorGrade.NATURAL, FilmColorGrade.fromId("unknown_grade"))
    }

    @Test
    fun buildFilmColorMatrixReturnsFinite16ElementMatrixWithIdentityForNatural() {
        val expectedIdentity = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )

        val naturalMatrix = buildFilmColorMatrix(FilmColorGrade.NATURAL)
        assertEquals(16, naturalMatrix.size)
        assertArrayEquals(expectedIdentity, naturalMatrix, 0.0001f)

        for (grade in FilmColorGrade.entries) {
            val matrix = buildFilmColorMatrix(grade)
            assertEquals("Matrix for $grade should have 16 elements", 16, matrix.size)
            assertTrue(
                "All elements in $grade matrix should be finite",
                matrix.all { it.isFinite() }
            )
            assertEquals(1f, matrix[15], 0.0001f)
        }

        val warmGold = buildFilmColorMatrix(FilmColorGrade.WARM_GOLD)
        assertTrue("WARM_GOLD should boost R over B", warmGold[0] > warmGold[10])

        val coldNoir = buildFilmColorMatrix(FilmColorGrade.COLD_NOIR)
        assertTrue("COLD_NOIR should boost B over R", coldNoir[10] > coldNoir[0])

        val cinema = buildFilmColorMatrix(FilmColorGrade.CINEMA_CONTRAST)
        assertTrue("CINEMA_CONTRAST should increase contrast gain", cinema[0] > 1f && cinema[5] > 1f && cinema[10] > 1f)
    }

    @Test
    fun renderCliffhangerEndCardBitmapProduces720x1280WithDarkBackdropAndGoldHighlights() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val cases = listOf(
            "她推开总裁办公室的门，里面站着的竟然是失踪三年的亲妹妹！" to "下集更精彩 · 点击追更",
            "" to "立即追更下一集",
            "三年之约已到，今晚十点整天穹集团董事会将彻底洗牌，所有背叛过她的人一个都逃不掉！" to "下集高能继续"
        )

        for ((hook, cta) in cases) {
            val bitmap = composer.renderCliffhangerEndCardBitmap(
                hookText = hook,
                nextEpisodeLabel = cta
            )
            try {
                assertNotNull(bitmap)
                assertEquals(720, bitmap.width)
                assertEquals(1280, bitmap.height)
                assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
                assertFalse(bitmap.isRecycled)

                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)

                val hasDarkBackgroundPixel = pixels.any { px ->
                    Color.alpha(px) > 200 &&
                        Color.red(px) < 40 &&
                        Color.green(px) < 35 &&
                        Color.blue(px) < 40
                }
                val hasGoldenHighlightPixel = pixels.any { px ->
                    Color.alpha(px) > 200 &&
                        Color.red(px) >= 210 &&
                        Color.green(px) >= 165 &&
                        Color.blue(px) in 30..150 &&
                        Color.red(px) > Color.blue(px) + 60
                }

                assertTrue("End card should contain dark background pixels", hasDarkBackgroundPixel)
                assertTrue("End card should contain golden highlight pixels", hasGoldenHighlightPixel)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test
    fun composeEpisodeWithDefaultEndCardAndNaturalGradeKeepsFastPathCompatibility() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val payload = byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112)
        val source = File(tempFolder.root, "fast_path_src.mp4").apply { writeBytes(payload) }
        val output = File(tempFolder.root, "fast_path_out.mp4")

        var progress = 0
        val result = composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source, dialogue = "")),
            outputFile = output,
            burnSubtitles = false,
            includeCliffhangerEndCard = false,
            filmColorGrade = FilmColorGrade.NATURAL,
            onProgress = { progress = it }
        )

        assertEquals(output.absolutePath, result.absolutePath)
        assertEquals(100, progress)
        assertArrayEquals(payload, output.readBytes())
    }
}
