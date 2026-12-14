package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FrameExtractorTimestampTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        ShadowMediaMetadataRetriever.reset()
    }

    @Test
    fun extractFrameAtMsFailsWithIllegalArgumentForMissingAndEmptyVideoFiles() {
        val missingVideo = File(tempFolder.root, "missing_video.mp4")
        val outputMissing = File(tempFolder.root, "out_missing.png")

        val missingResult = FrameExtractorHelper.extractFrameAtMs(
            videoFile = missingVideo,
            timestampMs = 1_000L,
            outputFile = outputMissing
        )
        assertTrue(missingResult.isFailure)
        assertTrue(missingResult.exceptionOrNull() is IllegalArgumentException)
        assertFalse(outputMissing.exists())
        assertFalse(File(tempFolder.root, "${outputMissing.name}.tmp").exists())

        val emptyVideo = tempFolder.newFile("empty_video.mp4")
        assertEquals(0L, emptyVideo.length())
        val outputEmpty = File(tempFolder.root, "out_empty.png")

        val emptyResult = FrameExtractorHelper.extractFrameAtMs(
            videoFile = emptyVideo,
            timestampMs = 500L,
            outputFile = outputEmpty
        )
        assertTrue(emptyResult.isFailure)
        assertTrue(emptyResult.exceptionOrNull() is IllegalArgumentException)
        assertFalse(outputEmpty.exists())
        assertFalse(File(tempFolder.root, "${outputEmpty.name}.tmp").exists())

        val dirAsVideo = tempFolder.newFolder("video_dir")
        val outputDirCase = File(tempFolder.root, "out_dir.png")
        val dirResult = FrameExtractorHelper.extractFrameAtMs(
            videoFile = dirAsVideo,
            timestampMs = 0L,
            outputFile = outputDirCase
        )
        assertTrue(dirResult.isFailure)
        assertTrue(dirResult.exceptionOrNull() is IllegalArgumentException)
        assertFalse(outputDirCase.exists())
    }

    @Test
    fun extractFrameAtMsHandlesInvalidMediaBytesAndNegativeTimestampWithoutCrashingOrTmpResidue() {
        val corruptVideo = tempFolder.newFile("corrupt_video.mp4").apply {
            writeBytes(byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77))
        }
        val outputFile = File(tempFolder.root, "corrupt_frame.png")

        val negativeTsResult = FrameExtractorHelper.extractFrameAtMs(
            videoFile = corruptVideo,
            timestampMs = -1_500L,
            outputFile = outputFile
        )
        assertTrue(negativeTsResult.isFailure)
        assertNotNull(negativeTsResult.exceptionOrNull())
        assertFalse(outputFile.exists())
        assertFalse(File(tempFolder.root, "${outputFile.name}.tmp").exists())

        val overflowTsResult = FrameExtractorHelper.extractFrameAtMs(
            videoFile = corruptVideo,
            timestampMs = Long.MAX_VALUE,
            outputFile = outputFile
        )
        assertTrue(overflowTsResult.isFailure)
        assertFalse(outputFile.exists())
        assertFalse(File(tempFolder.root, "${outputFile.name}.tmp").exists())

        val tmpFiles = tempFolder.root.listFiles { _, name -> name.endsWith(".tmp") }.orEmpty()
        assertTrue("No .tmp files should remain after failed extraction", tmpFiles.isEmpty())
    }

    @Test
    fun extractFrameAtMsClampsTimestampAndWritesPngAtomically() {
        val fakeVideo = tempFolder.newFile("mock_valid.mp4").apply {
            writeBytes(byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112))
        }
        ShadowMediaMetadataRetriever.addMetadata(
            fakeVideo.absolutePath,
            MediaMetadataRetriever.METADATA_KEY_DURATION,
            "2000"
        )
        val upperClampedBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.CYAN)
        }
        // Duration is 2000ms -> upper clamp is max(0L, 2000L - 50L) = 1950ms = 1_950_000us
        ShadowMediaMetadataRetriever.addFrame(fakeVideo.absolutePath, 1_950_000L, upperClampedBitmap)

        val upperOutput = File(tempFolder.root, "nested/frame_clamped_upper.png")
        val upperResult = FrameExtractorHelper.extractFrameAtMs(
            videoFile = fakeVideo,
            timestampMs = 5_000L,
            outputFile = upperOutput
        )
        assertTrue("Expected upper-clamped extraction to succeed", upperResult.isSuccess)
        assertEquals(upperOutput, upperResult.getOrNull())
        assertTrue(upperOutput.exists())
        assertTrue(upperOutput.length() > 0L)
        assertFalse(File(upperOutput.parentFile, "${upperOutput.name}.tmp").exists())

        val header = upperOutput.readBytes().take(4).toByteArray()
        assertEquals(0x89.toByte(), header[0])
        assertEquals('P'.code.toByte(), header[1])
        assertEquals('N'.code.toByte(), header[2])
        assertEquals('G'.code.toByte(), header[3])

        val zeroClampedBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.YELLOW)
        }
        ShadowMediaMetadataRetriever.addFrame(fakeVideo.absolutePath, 0L, zeroClampedBitmap)

        val negativeOutput = File(tempFolder.root, "nested/frame_clamped_zero.png")
        val negativeResult = FrameExtractorHelper.extractFrameAtMs(
            videoFile = fakeVideo,
            timestampMs = -250L,
            outputFile = negativeOutput
        )
        assertTrue("Expected negative timestamp clamped to 0ms to succeed", negativeResult.isSuccess)
        assertEquals(negativeOutput, negativeResult.getOrNull())
        assertTrue(negativeOutput.exists())
        assertTrue(negativeOutput.length() > 0L)
        assertFalse(File(negativeOutput.parentFile, "${negativeOutput.name}.tmp").exists())
    }

    @Test
    fun shortClipUsesOnlyAvailableFrameAndPreservesAnotherWritersTemporaryFile() = runTest {
        val clip = tempFolder.newFile("short.mp4").apply { writeBytes(byteArrayOf(1)) }
        ShadowMediaMetadataRetriever.addMetadata(clip.absolutePath, MediaMetadataRetriever.METADATA_KEY_DURATION, "40")
        ShadowMediaMetadataRetriever.addFrame(clip.absolutePath, 0L, Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        val output = File(tempFolder.root, "tail.jpg")
        val other = tempFolder.newFile("tail.jpg.tmp").apply { writeText("in use") }
        assertEquals(output, FrameExtractorHelper.extractLastFrame(clip, output))
        assertTrue(output.length() > 0L)
        assertEquals("in use", other.readText())
        assertEquals(setOf(clip, output, other), tempFolder.root.listFiles()!!.toSet())
    }

    @Test
    fun extractLastFrameRemainsBackwardCompatible() = runTest {
        val missingVideo = File(tempFolder.root, "last_missing.mp4")
        val missingOut = File(tempFolder.root, "last_missing.jpg")
        assertNull(FrameExtractorHelper.extractLastFrame(missingVideo, missingOut))
        assertFalse(missingOut.exists())

        val emptyVideo = tempFolder.newFile("last_empty.mp4")
        val emptyOut = File(tempFolder.root, "last_empty.jpg")
        assertNull(FrameExtractorHelper.extractLastFrame(emptyVideo, emptyOut))
        assertFalse(emptyOut.exists())

        val corruptVideo = tempFolder.newFile("last_corrupt.mp4").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        }
        val corruptOut = File(tempFolder.root, "last_corrupt.jpg")
        assertNull(FrameExtractorHelper.extractLastFrame(corruptVideo, corruptOut))
        assertFalse(corruptOut.exists())
    }
}
