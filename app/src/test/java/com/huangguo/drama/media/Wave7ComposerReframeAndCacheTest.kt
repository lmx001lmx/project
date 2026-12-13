package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Wave7ComposerReframeAndCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        StorageSpaceGuard.availableBytesProvider = null
        RenderFingerprintCache.currentTimeMillisProvider = { System.currentTimeMillis() }
    }

    @After
    fun tearDown() {
        StorageSpaceGuard.availableBytesProvider = null
        RenderFingerprintCache.currentTimeMillisProvider = { System.currentTimeMillis() }
        Dispatchers.resetMain()
    }

    // region StorageSpaceGuard

    @Test
    fun storageSpaceGuard_checksAvailableBytesAndFormatsChineseErrorWhenInsufficient() {
        val nestedDir = File(tempFolder.root, "not_created_yet/sub_dir")
        val resolved = StorageSpaceGuard.resolveExistingDirectory(nestedDir)
        assertTrue(resolved.exists() && resolved.isDirectory)

        StorageSpaceGuard.availableBytesProvider = { 512L * 1024L * 1024L }
        assertEquals(512L * 1024L * 1024L, StorageSpaceGuard.getAvailableBytes(nestedDir))

        val ok = StorageSpaceGuard.requireAvailableBytes(
            targetDir = nestedDir,
            requiredBytes = 100L * 1024L * 1024L,
            reserveBytes = 200L * 1024L * 1024L
        )
        assertTrue(ok.isSuccess)
        assertEquals(512L * 1024L * 1024L, ok.getOrNull())

        StorageSpaceGuard.availableBytesProvider = { 120L * 1024L * 1024L }
        val insufficient = StorageSpaceGuard.requireAvailableBytes(
            targetDir = nestedDir,
            requiredBytes = 150L * 1024L * 1024L,
            reserveBytes = 200L * 1024L * 1024L
        )
        assertTrue(insufficient.isFailure)
        val msg = insufficient.exceptionOrNull()?.message.orEmpty()
        assertTrue("提示应包含中文不足说明: $msg", msg.contains("存储空间不足"))
        assertTrue("提示应包含所需 MB (350.0): $msg", msg.contains("350.0"))
        assertTrue("提示应包含当前剩余 MB (120.0): $msg", msg.contains("120.0"))
    }

    // endregion

    // region RenderFingerprintCache (0% hit rate fix, mtime check, LRU 64, 30d TTL, dead-link cleanup, pipeline version)

    @Test
    fun renderFingerprintCache_reverseLookupFindsTimestampedMp4AndValidatesLastModified() {
        val cacheDir = tempFolder.newFolder("fp_reverse_lookup")
        val exportedMp4 = File(cacheDir, "episode_1_1700000001.mp4").apply {
            writeBytes(ByteArray(512) { 42 })
            setLastModified(1_700_000_000_000L)
        }
        val fp = "b".repeat(64)

        assertTrue(RenderFingerprintCache.recordRenderedOutput(fp, exportedMp4))

        // 按指纹反查可跨文件名命中
        val found = RenderFingerprintCache.findReusableOutputByFingerprint(cacheDir, fp)
        assertNotNull(found)
        assertEquals(exportedMp4.name, found!!.name)
        assertTrue(RenderFingerprintCache.tryReuseCachedOutput(fp, exportedMp4))

        // 保持文件大小不变但修改 outputLastModified 时，tryReuseCachedOutput 与反查均应失效
        assertTrue(exportedMp4.setLastModified(1_700_000_050_000L))
        assertFalse(RenderFingerprintCache.tryReuseCachedOutput(fp, exportedMp4))
        assertNull(RenderFingerprintCache.findReusableOutputByFingerprint(cacheDir, fp))
    }

    @Test
    fun renderFingerprintCache_enforcesLru64Cap30DayTtlDeadLinkPruningAndPipelineVersion() {
        val cacheDir = tempFolder.newFolder("fp_lru_ttl")
        var fakeNow = 1_750_000_000_000L
        RenderFingerprintCache.currentTimeMillisProvider = { fakeNow }

        // 1. 写入 70 条记录，LRU 上限应自动裁剪至 64 条，最旧的 6 条被淘汰
        val files = (1..70).map { i ->
            fakeNow += 1_000L
            val f = File(cacheDir, "ep_$i.mp4").apply {
                writeBytes(ByteArray(128) { i.toByte() })
                setLastModified(fakeNow)
            }
            assertTrue(RenderFingerprintCache.recordRenderedOutput("fp_${i.toString().padStart(60, '0')}", f))
            f
        }
        assertEquals(RenderFingerprintCache.MAX_CACHE_ENTRIES, RenderFingerprintCache.readCachedEntryCount(cacheDir))
        assertNull(
            RenderFingerprintCache.findReusableOutputByFingerprint(
                cacheDir,
                "fp_${1.toString().padStart(60, '0')}"
            )
        )
        assertNotNull(
            RenderFingerprintCache.findReusableOutputByFingerprint(
                cacheDir,
                "fp_${70.toString().padStart(60, '0')}"
            )
        )

        // 2. 删除第 70 个文件制造死链，反查时应自动清理死链
        assertTrue(files.last().delete())
        assertNull(
            RenderFingerprintCache.findReusableOutputByFingerprint(
                cacheDir,
                "fp_${70.toString().padStart(60, '0')}"
            )
        )
        assertEquals(RenderFingerprintCache.MAX_CACHE_ENTRIES - 1, RenderFingerprintCache.readCachedEntryCount(cacheDir))

        // 3. 快进超过 30 天 TTL，所有旧条目失效并自动清空
        fakeNow += RenderFingerprintCache.CACHE_TTL_MS + 60_000L
        assertNull(
            RenderFingerprintCache.findReusableOutputByFingerprint(
                cacheDir,
                "fp_${69.toString().padStart(60, '0')}"
            )
        )
        assertEquals(0, RenderFingerprintCache.readCachedEntryCount(cacheDir))

        // 4. RENDER_PIPELINE_VERSION 参与指纹计算，版本升级必产生不同指纹
        val segFile = File(cacheDir, "shot_v.mp4").apply { writeBytes(ByteArray(64) { 1 }) }
        val segs = listOf(ShotRenderSegment(videoFile = segFile))
        val version = RenderFingerprintCache.RENDER_PIPELINE_VERSION
        val previous = RenderFingerprintCache.computeFingerprint(segments = segs, pipelineVersion = version - 1)
        val current = RenderFingerprintCache.computeFingerprint(segments = segs, pipelineVersion = version)
        assertNotEquals(previous, current)
        assertEquals(RenderFingerprintCache.computeFingerprint(segments = segs), current)
    }

    @Test
    fun composeEpisode_reusesCachedMp4AcrossDifferentTimestampedOutputNames() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val workDir = tempFolder.newFolder("composer_cross_name_cache")
        val source = File(workDir, "shot_01.mp4").apply { writeBytes(byteArrayOf(10, 20, 30, 40, 50, 60)) }

        val firstOut = File(workDir, "ep1_10001.mp4")
        val firstRes = composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source)),
            outputFile = firstOut,
            reuseCachedIfUnchanged = true
        )
        assertEquals(firstOut.absolutePath, firstRes.absolutePath)
        assertTrue(firstOut.exists() && firstOut.length() == 6L)

        // 第二次传入全新的时间戳文件名，应通过指纹反查直接复用缓存并产出目标文件
        val secondOut = File(workDir, "ep1_10002.mp4")
        val secondProgress = mutableListOf<Int>()
        val secondRes = composer.composeEpisode(
            segments = listOf(ShotRenderSegment(videoFile = source)),
            outputFile = secondOut,
            reuseCachedIfUnchanged = true,
            onProgress = { secondProgress += it }
        )
        assertEquals(secondOut.absolutePath, secondRes.absolutePath)
        assertEquals(listOf(100), secondProgress)
        assertTrue(secondOut.exists() && secondOut.readBytes().contentEquals(firstOut.readBytes()))
    }

    // endregion

    // region Bidirectional Transitions & SLIDE_LEFT / WIPE_LEFT

    @Test
    fun bidirectionalFadeTransition_computesSmoothMonotonicAlphaForHeadAndTail() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val clipDurUs = 2_000_000L
        val halfDurUs = 250_000L

        // 前镜尾平滑淡出至黑场：1750ms -> 0.0，1875ms -> 0.5，2000ms -> 1.0
        val tailStartAlpha = composer.computeTransitionFadeAlpha(
            presentationTimeUs = 1_750_000L,
            clipDurationUs = clipDurUs,
            incomingKind = ResolvedTransitionKind.CUT,
            outgoingKind = ResolvedTransitionKind.FADE_BLACK,
            transitionHalfDurationUs = halfDurUs
        )
        val tailMidAlpha = composer.computeTransitionFadeAlpha(
            presentationTimeUs = 1_875_000L,
            clipDurationUs = clipDurUs,
            incomingKind = ResolvedTransitionKind.CUT,
            outgoingKind = ResolvedTransitionKind.FADE_BLACK,
            transitionHalfDurationUs = halfDurUs
        )
        val tailEndAlpha = composer.computeTransitionFadeAlpha(
            presentationTimeUs = 2_000_000L,
            clipDurationUs = clipDurUs,
            incomingKind = ResolvedTransitionKind.CUT,
            outgoingKind = ResolvedTransitionKind.FADE_BLACK,
            transitionHalfDurationUs = halfDurUs
        )
        assertEquals(0f, tailStartAlpha, 1e-4f)
        assertEquals(0.5f, tailMidAlpha, 1e-4f)
        assertEquals(1f, tailEndAlpha, 1e-4f)

        // 后镜首平滑淡入：0ms -> 1.0，125ms -> 0.5，250ms -> 0.0
        val headStartAlpha = composer.computeTransitionFadeAlpha(
            presentationTimeUs = 0L,
            clipDurationUs = clipDurUs,
            incomingKind = ResolvedTransitionKind.FADE_BLACK,
            outgoingKind = ResolvedTransitionKind.CUT,
            transitionHalfDurationUs = halfDurUs
        )
        val headMidAlpha = composer.computeTransitionFadeAlpha(
            presentationTimeUs = 125_000L,
            clipDurationUs = clipDurUs,
            incomingKind = ResolvedTransitionKind.FADE_BLACK,
            outgoingKind = ResolvedTransitionKind.CUT,
            transitionHalfDurationUs = halfDurUs
        )
        val midClipAlpha = composer.computeTransitionFadeAlpha(
            presentationTimeUs = 1_000_000L,
            clipDurationUs = clipDurUs,
            incomingKind = ResolvedTransitionKind.FADE_BLACK,
            outgoingKind = ResolvedTransitionKind.FLASH_WHITE,
            transitionHalfDurationUs = halfDurUs
        )
        assertEquals(1f, headStartAlpha, 1e-4f)
        assertEquals(0.5f, headMidAlpha, 1e-4f)
        assertEquals(0f, midClipAlpha, 1e-4f)
    }

    @Test
    fun slideLeftAndWipeLeft_produceSmoothMatrixTransformationsAndCurtainPositions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        assertEquals(ResolvedTransitionKind.SLIDE_LEFT, composer.resolveTransitionKind("SLIDE_LEFT"))
        assertEquals(ResolvedTransitionKind.WIPE_LEFT, composer.resolveTransitionKind("wipe_left"))

        val clipDurUs = 2_000_000L
        val halfDurUs = 250_000L
        val matrixTransform = composer.createTransitionMatrixTransformation(
            clipDurationUs = clipDurUs,
            incomingKind = ResolvedTransitionKind.SLIDE_LEFT,
            outgoingKind = ResolvedTransitionKind.SLIDE_LEFT,
            transitionHalfDurationUs = halfDurUs
        )

        val values = FloatArray(9)
        // 入场起点：在右侧画面外 tx = +2.0
        matrixTransform.getMatrix(0L).getValues(values)
        assertEquals(2.0f, values[android.graphics.Matrix.MTRANS_X], 1e-4f)
        // 入场中点：tx = +1.0
        matrixTransform.getMatrix(125_000L).getValues(values)
        assertEquals(1.0f, values[android.graphics.Matrix.MTRANS_X], 1e-4f)
        // 片段中间：无位移 tx = 0.0
        matrixTransform.getMatrix(1_000_000L).getValues(values)
        assertEquals(0.0f, values[android.graphics.Matrix.MTRANS_X], 1e-4f)
        // 出场终点：向左滑出 tx = -2.0
        matrixTransform.getMatrix(2_000_000L).getValues(values)
        assertEquals(-2.0f, values[android.graphics.Matrix.MTRANS_X], 1e-4f)

        // WIPE_LEFT 幕布平滑横扫
        val wipeOutMid = composer.computeWipeCurtainAnchorX(
            presentationTimeUs = 1_875_000L,
            clipDurationUs = clipDurUs,
            incomingKind = ResolvedTransitionKind.CUT,
            outgoingKind = ResolvedTransitionKind.WIPE_LEFT,
            transitionHalfDurationUs = halfDurUs
        )
        assertNotNull(wipeOutMid)
        assertEquals(1.0f, wipeOutMid!!, 1e-4f)
        assertNull(
            composer.computeWipeCurtainAnchorX(
                presentationTimeUs = 1_000_000L,
                clipDurationUs = clipDurUs,
                incomingKind = ResolvedTransitionKind.WIPE_LEFT,
                outgoingKind = ResolvedTransitionKind.WIPE_LEFT,
                transitionHalfDurationUs = halfDurUs
            )
        )
    }

    // endregion

    // region Cross-aspect Reframe (ReframeMode & reframeVideo)

    @Test
    fun reframeHelpers_computeOffsetCropBlurPillarboxAndEffectsCorrectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        // 16:9 (1920x1080) -> 9:16 (1080x1920) 偏移裁剪窗口
        val centerCrop = composer.computeOffsetCropNdc(1920, 1080, 1080, 1920, 0f)
        val leftCrop = composer.computeOffsetCropNdc(1920, 1080, 1080, 1920, -1f)
        val rightCrop = composer.computeOffsetCropNdc(1920, 1080, 1080, 1920, 1f)

        assertEquals(0f, (centerCrop.left + centerCrop.right) / 2f, 1e-4f)
        assertEquals(-1f, leftCrop.left, 1e-4f)
        assertEquals(1f, rightCrop.right, 1e-4f)
        assertTrue(leftCrop.right < centerCrop.right)
        assertTrue(rightCrop.left > centerCrop.left)

        // BLUR_PILLARBOX 蒙版：上下/左右边为不透明背景，中央视频区为全透明挖空
        val sourceFrame = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(200, 120, 60))
        }
        val overlayBmp = composer.renderBlurPillarboxOverlayBitmap(
            sourceFrame = sourceFrame,
            targetWidth = 360,
            targetHeight = 640,
            sourceWidth = 1920,
            sourceHeight = 1080
        )
        try {
            assertEquals(360, overlayBmp.width)
            assertEquals(640, overlayBmp.height)
            // 顶部背景边应不透明
            assertTrue(Color.alpha(overlayBmp.getPixel(180, 20)) > 200)
            // 中央主视频区应全透明
            assertEquals(0, Color.alpha(overlayBmp.getPixel(180, 320)))

            val centerEffects = composer.buildReframeVideoEffects(1920, 1080, 1080, 1920, ReframeMode.CENTER_CROP)
            assertEquals(1, centerEffects.size)
            assertTrue(centerEffects.first() is Presentation)

            val offsetEffects = composer.buildReframeVideoEffects(1920, 1080, 1080, 1920, ReframeMode.OFFSET_CROP, 0.5f)
            assertEquals(2, offsetEffects.size)
            assertTrue(offsetEffects[0] is Crop)
            assertTrue(offsetEffects[1] is Presentation)

            val blurEffects = composer.buildReframeVideoEffects(
                1920,
                1080,
                360,
                640,
                ReframeMode.BLUR_PILLARBOX,
                pillarboxOverlayBitmap = overlayBmp
            )
            assertEquals(2, blurEffects.size)
            assertTrue(blurEffects[0] is Presentation)
            assertTrue(blurEffects[1] is OverlayEffect)
        } finally {
            sourceFrame.recycle()
            overlayBmp.recycle()
        }
    }

    @Test
    fun reframeVideo_failsEarlyOnInsufficientStorageOrMissingSource() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)
        val outDir = tempFolder.newFolder("reframe_guard")
        val missingSrc = File(outDir, "missing.mp4")
        val outFile = File(outDir, "reframed.mp4")

        val missingResult = composer.reframeVideo(
            context = context,
            sourceFile = missingSrc,
            outputFile = outFile,
            targetWidth = 1080,
            targetHeight = 1920
        )
        assertTrue(missingResult.isFailure)

        val validSrc = File(outDir, "src.mp4").apply { writeBytes(ByteArray(1024) { 7 }) }
        StorageSpaceGuard.availableBytesProvider = { 10L * 1024L * 1024L }
        val lowSpaceResult = composer.reframeVideo(
            context = context,
            sourceFile = validSrc,
            outputFile = outFile,
            targetWidth = 1080,
            targetHeight = 1920,
            mode = ReframeMode.BLUR_PILLARBOX
        )
        assertTrue(lowSpaceResult.isFailure)
        assertTrue(lowSpaceResult.exceptionOrNull()?.message.orEmpty().contains("存储空间不足"))
    }

    // endregion

    // region EpisodeVideoAssembler (probe all + heterogeneous unification + storage guard)

    @Test
    fun assembler_unifiesHeterogeneousResolutionFpsAndAudioSpecsAcrossAllInputs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val assembler = EpisodeVideoAssembler(context)

        // 异构输入：2 个 1920x1080 + 1 个 1280x720；帧率 60/30/24；前 2 个有声，第 3 个无声
        val heterogeneous = assembler.unifyVideoSpecs(
            listOf(
                VideoFileSpec(1920, 1080, 60, hasAudio = true, audioSampleRate = 48_000, audioChannelCount = 2),
                VideoFileSpec(1920, 1080, 30, hasAudio = true, audioSampleRate = 44_100, audioChannelCount = 1),
                VideoFileSpec(1280, 720, 24, hasAudio = false)
            )
        )
        assertTrue(heterogeneous.hasHeterogeneousResolution)
        assertTrue(heterogeneous.hasHeterogeneousFps)
        assertTrue(heterogeneous.hasHeterogeneousAudio)
        assertTrue(heterogeneous.anyHasAudio)
        assertFalse(heterogeneous.allHaveAudio)
        assertEquals(1920, heterogeneous.targetWidth)
        assertEquals(1080, heterogeneous.targetHeight)
        assertEquals(24, heterogeneous.targetFps)

        // 同构输入不触发多余异构标记
        val homogeneous = assembler.unifyVideoSpecs(
            listOf(
                VideoFileSpec(1280, 720, 30, hasAudio = true, audioSampleRate = 48_000, audioChannelCount = 2),
                VideoFileSpec(1280, 720, 30, hasAudio = true, audioSampleRate = 48_000, audioChannelCount = 2)
            )
        )
        assertFalse(homogeneous.hasHeterogeneousResolution)
        assertFalse(homogeneous.hasHeterogeneousFps)
        assertFalse(homogeneous.hasHeterogeneousAudio)
        assertTrue(homogeneous.allHaveAudio)

        // probeAllVideoSpecs 探测全部文件而非只探测首个
        val dummyDir = tempFolder.newFolder("probe_all")
        val f1 = File(dummyDir, "s1.mp4").apply { writeBytes(ByteArray(32) { 1 }) }
        val f2 = File(dummyDir, "s2.mp4").apply { writeBytes(ByteArray(32) { 2 }) }
        val f3 = File(dummyDir, "s3.mp4").apply { writeBytes(ByteArray(32) { 3 }) }
        val probed = assembler.probeAllVideoSpecs(listOf(f1, f2, f3))
        assertEquals(3, probed.size)
    }

    @Test
    fun assembler_blocksMergeWhenStorageSpaceIsInsufficient() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val assembler = EpisodeVideoAssembler(context)
        val dir = tempFolder.newFolder("assembler_space")
        val shot1 = File(dir, "shot1.mp4").apply { writeBytes(ByteArray(256) { 1 }) }
        val shot2 = File(dir, "shot2.mp4").apply { writeBytes(ByteArray(256) { 2 }) }
        val out = File(dir, "merged.mp4")

        StorageSpaceGuard.availableBytesProvider = { 5L * 1024L * 1024L }
        var thrown: Throwable? = null
        try {
            assembler.mergeShotsToEpisodeMp4(listOf(shot1, shot2), out)
        } catch (t: Throwable) {
            thrown = t
        }
        assertNotNull("磁盘空间不足时应抛出异常阻断合片", thrown)
        assertTrue(thrown?.message.orEmpty().contains("存储空间不足"))
    }

    // endregion
}
