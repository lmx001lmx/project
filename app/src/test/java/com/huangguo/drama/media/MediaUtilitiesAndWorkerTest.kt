package com.huangguo.drama.media

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.BatchGenerationWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MediaUtilitiesAndWorkerTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun frameExtractorReturnsNullForMissingEmptyAndDirectoryInputs() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outImage = File(context.cacheDir, "frame_out.jpg")

        val missing = File(context.cacheDir, "no_such_video.mp4")
        assertNull(FrameExtractorHelper.extractLastFrame(missing, outImage))

        val emptyFile = File(context.cacheDir, "empty_video.mp4").apply { writeBytes(ByteArray(0)) }
        assertNull(FrameExtractorHelper.extractLastFrame(emptyFile, outImage))

        assertNull(FrameExtractorHelper.extractLastFrame(context.cacheDir, outImage))

        val corrupted = File(context.cacheDir, "corrupted_video.mp4").apply { writeText("not a video") }
        assertNull(FrameExtractorHelper.extractLastFrame(corrupted, outImage))
        assertFalse("Corrupted extraction must not leave stale output file", outImage.exists())

        emptyFile.delete()
        corrupted.delete()
    }

    @Test
    fun episodeVideoAssemblerValidatesInputsAndSanitizesDisplayName() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val assembler = EpisodeVideoAssembler(context)

        assertEquals("Huangguo_ep_1", assembler.sanitizeDisplayName("Huangguo/ep:1.mp4"))
        assertEquals("ep_02", assembler.sanitizeDisplayName("  ep 02.MP4  "))
        assertTrue(assembler.sanitizeDisplayName("   ").startsWith("Huangguo_"))

        val payload = byteArrayOf(11, 22, 33, 44)
        val src = File(context.cacheDir, "assembler_src.mp4").apply { writeBytes(payload) }
        val dst = File(context.cacheDir, "assembler_dst.mp4").apply { if (exists()) delete() }

        var progress = 0
        val merged = assembler.mergeShotsToEpisodeMp4(listOf(src), dst) { progress = it }
        assertEquals(dst.absolutePath, merged.absolutePath)
        assertEquals(100, progress)
        assertArrayEquals(payload, dst.readBytes())

        // Same-path merge must not delete the source file
        assembler.mergeShotsToEpisodeMp4(listOf(src), src)
        assertArrayEquals(payload, src.readBytes())

        try {
            assembler.mergeShotsToEpisodeMp4(emptyList(), dst)
            fail("Expected IllegalArgumentException for empty shot list")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            assembler.saveToPublicMovies(File(context.cacheDir, "missing_export.mp4"), "test")
            fail("Expected IllegalArgumentException for missing source file")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        src.delete()
        dst.delete()
    }

    @Test
    fun dramaTtsHelperCleansTextAndReleasesSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = DramaTtsHelper(context)

        assertEquals("现在开始", helper.cleanDialogueText("「现在开始」"))
        assertEquals("", helper.cleanDialogueText("「  」"))

        // Calling speakDialogue with blank or bracket-only text must not throw
        helper.speakDialogue("")
        helper.speakDialogue("「   」")
        helper.stop()
        helper.release()
        // Repeated release/stop/speak after release must remain safe
        helper.speakDialogue("释放后的台词")
        helper.stop()
        helper.release()
    }

    @Test
    fun localDramaVideoSynthesizerValidatesArgsAndEncodesYuv420Correctly() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val synthesizer = LocalDramaVideoSynthesizer()
        val outFile = File(context.cacheDir, "synth_invalid.mp4")

        try {
            synthesizer.synthesizeVerticalClip(outFile, "t", "p", "d", width = 0, height = 960)
            fail("Expected IllegalArgumentException for width <= 0")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            synthesizer.synthesizeVerticalClip(outFile, "t", "p", "d", fps = 0)
            fail("Expected IllegalArgumentException for fps <= 0")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // Verify YUV420 encoding for pure white (255,255,255) -> Y=235, U=128, V=128
        val width = 4
        val height = 4
        val stride = 8
        val sliceHeight = 4
        val whitePixels = IntArray(width * height) { Color.WHITE }

        val nv12 = ByteArray(stride * sliceHeight * 3 / 2)
        synthesizer.encodeArgbToYuv420(
            argb = whitePixels,
            width = width,
            height = height,
            stride = stride,
            sliceHeight = sliceHeight,
            out = nv12,
            semiPlanar = true
        )
        assertEquals(235, nv12[0].toInt() and 0xFF)
        assertEquals(235, nv12[stride + 3].toInt() and 0xFF)
        val yPlaneSize = stride * sliceHeight
        assertEquals(128, nv12[yPlaneSize].toInt() and 0xFF)
        assertEquals(128, nv12[yPlaneSize + 1].toInt() and 0xFF)

        val i420 = ByteArray(stride * sliceHeight * 3 / 2)
        synthesizer.encodeArgbToYuv420(
            argb = whitePixels,
            width = width,
            height = height,
            stride = stride,
            sliceHeight = sliceHeight,
            out = i420,
            semiPlanar = false
        )
        assertEquals(235, i420[0].toInt() and 0xFF)
        val uPlaneSize = (stride / 2) * (sliceHeight / 2)
        assertEquals(128, i420[yPlaneSize].toInt() and 0xFF)
        assertEquals(128, i420[yPlaneSize + uPlaneSize].toInt() and 0xFF)
    }

    @Test
    fun batchGenerationWorkerHandlesSuccessRetryFailureAndCancellation() = runTest {
        val progressEvents = mutableListOf<Data>()

        // 1. Blank episodeId -> failure
        val blankResult = BatchGenerationWorker.executeBatchWork(
            episodeId = "   ",
            runAttemptCount = 0,
            generator = { 1 to 0 }
        )
        assertTrue(blankResult is ListenableWorker.Result.Failure)

        // 2. Full success -> progress reported + success; partial failure -> Failure with partial_shot_failure
        val successResult = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_100",
            runAttemptCount = 0,
            onProgress = { progressEvents += it },
            generator = { 3 to 0 }
        )
        assertTrue(successResult is ListenableWorker.Result.Success)
        val successData = (successResult as ListenableWorker.Result.Success).outputData
        assertEquals(3, successData.getInt(BatchGenerationWorker.KEY_OK_COUNT, -1))
        assertEquals(0, successData.getInt(BatchGenerationWorker.KEY_FAIL_COUNT, -1))
        assertEquals(1, progressEvents.size)
        assertEquals(
            BatchGenerationWorker.STAGE_RUNNING,
            progressEvents.first().getString(BatchGenerationWorker.KEY_STAGE)
        )

        val partialFailResult = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_100",
            runAttemptCount = 0,
            generator = { 3 to 1 }
        )
        assertTrue(partialFailResult is ListenableWorker.Result.Failure)
        val partialData = (partialFailResult as ListenableWorker.Result.Failure).outputData
        assertEquals(3, partialData.getInt(BatchGenerationWorker.KEY_OK_COUNT, -1))
        assertEquals(1, partialData.getInt(BatchGenerationWorker.KEY_FAIL_COUNT, -1))
        assertEquals("partial_shot_failure", partialData.getString(BatchGenerationWorker.KEY_ERROR_MESSAGE))

        // 3. All shots failed -> retry when below max attempts, failure when at max attempts
        val allFailRetry = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_100",
            runAttemptCount = 0,
            generator = { 0 to 4 }
        )
        assertTrue(allFailRetry is ListenableWorker.Result.Retry)

        val allFailFinal = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_100",
            runAttemptCount = BatchGenerationWorker.MAX_RETRY_ATTEMPTS,
            generator = { 0 to 4 }
        )
        assertTrue(allFailFinal is ListenableWorker.Result.Failure)

        // 4. Exception -> retry below max, failure at max
        val exceptionRetry = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_100",
            runAttemptCount = 1,
            generator = { throw IllegalStateException("network timeout") }
        )
        assertTrue(exceptionRetry is ListenableWorker.Result.Retry)

        val exceptionFail = BatchGenerationWorker.executeBatchWork(
            episodeId = "ep_100",
            runAttemptCount = BatchGenerationWorker.MAX_RETRY_ATTEMPTS,
            generator = { throw IllegalStateException("network timeout") }
        )
        assertTrue(exceptionFail is ListenableWorker.Result.Failure)
        assertEquals(
            "network timeout",
            (exceptionFail as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        // 5. CancellationException must be rethrown, never swallowed
        try {
            BatchGenerationWorker.executeBatchWork(
                episodeId = "ep_100",
                runAttemptCount = 0,
                generator = { throw CancellationException("worker cancelled") }
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }

        // 6. Scheduler rejects blank episodeId
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            BatchGenerationScheduler.enqueueEpisode(context, "  ")
            fail("Expected IllegalArgumentException for blank episodeId")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    @Config(sdk = [34])
    fun saveToPublicMoviesCancelsMidCopyWithoutPublishingAndCleansPendingEntry() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val backingDir = File(context.cacheDir, "media_provider_backing").apply {
            deleteRecursively()
            mkdirs()
        }
        val provider = RecordingMediaProvider(backingDir)
        provider.attachInfo(context, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)

        val src = File(context.cacheDir, "blocking_video.mp4").apply {
            writeBytes(ByteArray(128 * 1024) { idx -> (idx % 127).toByte() })
        }
        val assembler = EpisodeVideoAssembler(context)
        val firstChunkRead = CountDownLatch(1)
        val gateSecondChunk = CountDownLatch(1)
        val extraChunksRead = AtomicInteger(0)

        var caught: Throwable? = null
        val job = launch(Dispatchers.Main) {
            try {
                assembler.saveToPublicMoviesWithInput(src, "cancel_mid_copy") { _ ->
                    var callCount = 0
                    object : InputStream() {
                        override fun read(): Int = -1
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            callCount++
                            if (callCount == 1) {
                                java.util.Arrays.fill(b, off, off + minOf(64 * 1024, len), 7.toByte())
                                firstChunkRead.countDown()
                                return 64 * 1024
                            }
                            if (callCount == 2) {
                                gateSecondChunk.await(5, TimeUnit.SECONDS)
                                extraChunksRead.incrementAndGet()
                                return -1
                            }
                            extraChunksRead.incrementAndGet()
                            return -1
                        }
                    }
                }
            } catch (t: Throwable) {
                caught = t
            }
        }

        assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
        job.cancel()
        gateSecondChunk.countDown()
        job.join()

        assertTrue("Expected CancellationException, got $caught", caught is CancellationException)
        assertEquals(1, provider.insertedCount.get())
        assertEquals(0, provider.publishedCount.get())
        assertEquals(1, provider.deletedCount.get())
        assertTrue(provider.activeUris.isEmpty())
        assertTrue(extraChunksRead.get() <= 1)

        // Publishing boundary cancellation: if cancel triggers right as publish runs, pending item is cleaned up.
        val boundaryProvider = RecordingMediaProvider(backingDir)
        boundaryProvider.attachInfo(context, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, boundaryProvider)

        var boundaryCaught: Throwable? = null
        var boundaryJob: Job? = null
        boundaryProvider.onBeforeUpdate = { boundaryJob?.cancel() }
        val activeBoundaryJob = launch(Dispatchers.Main, start = CoroutineStart.LAZY) {
            try {
                assembler.saveToPublicMovies(src, "cancel_at_publish")
            } catch (t: Throwable) {
                boundaryCaught = t
            }
        }
        boundaryJob = activeBoundaryJob
        activeBoundaryJob.start()
        activeBoundaryJob.join()

        assertTrue("Expected CancellationException at publish boundary, got $boundaryCaught", boundaryCaught is CancellationException)
        assertEquals(1, boundaryProvider.insertedCount.get())
        assertEquals(1, boundaryProvider.deletedCount.get())
        assertTrue(boundaryProvider.activeUris.isEmpty())

        src.delete()
        backingDir.deleteRecursively()
    }

    @Test
    @Config(sdk = [28])
    fun saveToPublicMoviesLegacyPreQCancelsMidCopyAndCleansTempFile() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val src = File(context.cacheDir, "legacy_blocking_video.mp4").apply {
            writeBytes(ByteArray(128 * 1024) { 3 })
        }
        val assembler = EpisodeVideoAssembler(context)
        val firstChunkRead = CountDownLatch(1)
        val gateSecondChunk = CountDownLatch(1)

        var caught: Throwable? = null
        val job = launch(Dispatchers.Main) {
            try {
                assembler.saveToPublicMoviesWithInput(src, "legacy_cancel") { _ ->
                    var callCount = 0
                    object : InputStream() {
                        override fun read(): Int = -1
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            callCount++
                            if (callCount == 1) {
                                firstChunkRead.countDown()
                                return 64 * 1024
                            }
                            gateSecondChunk.await(5, TimeUnit.SECONDS)
                            return 64 * 1024
                        }
                    }
                }
            } catch (t: Throwable) {
                caught = t
            }
        }

        assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
        job.cancel()
        gateSecondChunk.countDown()
        job.join()

        assertTrue(caught is CancellationException)
        val moviesDir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(context.filesDir, Environment.DIRECTORY_MOVIES),
            "HuangguoDrama"
        )
        assertFalse(File(moviesDir, "legacy_cancel.mp4").exists())
        assertTrue(moviesDir.listFiles()?.none { it.name.startsWith(".tmp_") } ?: true)
        src.delete()
    }

    private class RecordingMediaProvider(private val backingDir: File) : ContentProvider() {
        val insertedCount = AtomicInteger(0)
        val publishedCount = AtomicInteger(0)
        val deletedCount = AtomicInteger(0)
        val activeUris = linkedMapOf<Uri, File>()
        var onBeforeUpdate: ((Uri) -> Unit)? = null

        override fun onCreate(): Boolean = true
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null

        override fun getType(uri: Uri): String? = "video/mp4"

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = insertedCount.incrementAndGet()
            val target = Uri.parse("content://${MediaStore.AUTHORITY}/external/video/media/$id")
            val backing = File(backingDir, "media_$id.mp4").apply { createNewFile() }
            synchronized(activeUris) { activeUris[target] = backing }
            return target
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
            val backing = synchronized(activeUris) { activeUris[uri] } ?: return null
            val pfd = ParcelFileDescriptor.open(
                backing,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
            )
            return AssetFileDescriptor(pfd, 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int {
            onBeforeUpdate?.invoke(uri)
            val present = synchronized(activeUris) { uri in activeUris }
            if (!present) return 0
            if (values?.getAsInteger(MediaStore.Video.Media.IS_PENDING) == 0) {
                publishedCount.incrementAndGet()
            }
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val removed = synchronized(activeUris) { activeUris.remove(uri) }
            if (removed != null) {
                deletedCount.incrementAndGet()
                removed.delete()
                return 1
            }
            return 0
        }
    }
}
