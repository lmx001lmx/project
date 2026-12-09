package com.huangguo.drama.media

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.BatchGenerationWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class AudioSubtitleAndWorkerAuditTest {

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

    // region GainAndFadeAudioProcessor & WavLoudnessNormalizer

    @Test
    fun gainProcessorAndSoftLimiterGuardNanInfinityAndExtremeGains() {
        assertEquals(0, softLimitSample(Float.NaN))
        assertEquals(32_767, softLimitSample(Float.POSITIVE_INFINITY))
        assertEquals(-32_767, softLimitSample(Float.NEGATIVE_INFINITY))
        assertTrue(softLimitSample(1_000_000f) in 27_852..32_767)
        assertTrue(softLimitSample(-1_000_000f) in -32_767..-27_852)

        val processor = GainAndFadeAudioProcessor(
            baseGain = Float.NaN,
            duckedGain = Float.POSITIVE_INFINITY,
            fadeInMs = 0L,
            fadeOutMs = 0L,
            totalDurationMs = 10L,
            duckingIntervalsMs = listOf(1L..1L)
        )
        assertEquals(0f, processor.computeGainAtMs(0L), 1e-6f)
        assertEquals(2f, processor.computeGainAtMs(1L), 1e-6f)

        val negInfProcessor = GainAndFadeAudioProcessor(
            baseGain = Float.NEGATIVE_INFINITY,
            duckedGain = Float.NaN,
            fadeInMs = 0L,
            fadeOutMs = 0L
        )
        assertEquals(0f, negInfProcessor.computeGainAtMs(0L), 1e-6f)

        processor.configure(AudioProcessor.AudioFormat(1000, 1, C.ENCODING_PCM_16BIT))
        processor.flush()
        val input = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(20_000)
            putShort(25_000)
            flip()
        }
        processor.queueInput(input)
        val out = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.toShort(), out.short) // frame 0: NaN baseGain -> 0f
        assertEquals(Short.MAX_VALUE, out.short) // frame 1: +Inf duckedGain clamped to 2f -> clamped to Short.MAX_VALUE
    }

    @Test
    fun wavLoudnessNormalizerDegradesSafelyOnCorruptHeadersInvalidRatesAndDirectoryOutputWithoutTmpLeftovers() {
        val workDir = tempFolder.newFolder("wav_norm_audit")

        // 1. 0 字节文件
        val zeroFile = File(workDir, "zero.wav").apply { writeBytes(ByteArray(0)) }
        val zeroOut = File(workDir, "zero_out.wav")
        assertSame(zeroFile, WavLoudnessNormalizer.normalizeWavRms(zeroFile, zeroOut))
        assertFalse(zeroOut.exists())

        // 2. 截断 WAV 头（不足 44 字节）
        val truncatedHeader = File(workDir, "trunc_hdr.wav").apply {
            writeBytes("RIFF\u0024\u0000\u0000\u0000WAVEfmt ".toByteArray(Charsets.US_ASCII))
        }
        val truncOut = File(workDir, "trunc_out.wav")
        assertSame(truncatedHeader, WavLoudnessNormalizer.normalizeWavRms(truncatedHeader, truncOut))

        // 3. 非 PCM 格式（audioFormat = 3 IEEE Float）
        val nonPcmFile = File(workDir, "ieee_float.wav")
        writeCustomWav(nonPcmFile, audioFormat = 3, channels = 1, sampleRate = 16_000, bitsPerSample = 16, samples = sineSamples(400))
        val nonPcmOut = File(workDir, "ieee_float_out.wav")
        assertSame(nonPcmFile, WavLoudnessNormalizer.normalizeWavRms(nonPcmFile, nonPcmOut))

        // 4. 异常声道数（channels = 0 和 channels = 32）
        val zeroChFile = File(workDir, "zero_ch.wav")
        writeCustomWav(zeroChFile, audioFormat = 1, channels = 0, sampleRate = 16_000, bitsPerSample = 16, samples = sineSamples(400))
        assertSame(zeroChFile, WavLoudnessNormalizer.normalizeWavRms(zeroChFile, File(workDir, "zero_ch_out.wav")))

        val hugeChFile = File(workDir, "huge_ch.wav")
        writeCustomWav(hugeChFile, audioFormat = 1, channels = 32, sampleRate = 16_000, bitsPerSample = 16, samples = sineSamples(400))
        assertSame(hugeChFile, WavLoudnessNormalizer.normalizeWavRms(hugeChFile, File(workDir, "huge_ch_out.wav")))

        // 5. 异常采样率（sampleRate = 0 / 负值 / 超大值）
        val zeroRateFile = File(workDir, "zero_rate.wav")
        writeCustomWav(zeroRateFile, audioFormat = 1, channels = 1, sampleRate = 0, bitsPerSample = 16, samples = sineSamples(400))
        assertSame(zeroRateFile, WavLoudnessNormalizer.normalizeWavRms(zeroRateFile, File(workDir, "zero_rate_out.wav")))

        val hugeRateFile = File(workDir, "huge_rate.wav")
        writeCustomWav(hugeRateFile, audioFormat = 1, channels = 1, sampleRate = 999_999, bitsPerSample = 16, samples = sineSamples(400))
        assertSame(hugeRateFile, WavLoudnessNormalizer.normalizeWavRms(hugeRateFile, File(workDir, "huge_rate_out.wav")))

        // 6. 合法 WAV 但输出路径为已存在目录 -> 安全退回 inputWav 且不删除目录
        val validWav = File(workDir, "valid.wav")
        writeCustomWav(validWav, audioFormat = 1, channels = 1, sampleRate = 16_000, bitsPerSample = 16, samples = sineSamples(800))
        val outputAsDir = File(workDir, "existing_dir").apply { mkdirs() }
        assertSame(validWav, WavLoudnessNormalizer.normalizeWavRms(validWav, outputAsDir))
        assertTrue("Output directory must not be deleted", outputAsDir.exists() && outputAsDir.isDirectory)

        // 7. 非法 targetRmsDbfs (NaN / Infinity)
        assertSame(validWav, WavLoudnessNormalizer.normalizeWavRms(validWav, File(workDir, "nan_out.wav"), Float.NaN))
        assertSame(validWav, WavLoudnessNormalizer.normalizeWavRms(validWav, File(workDir, "inf_out.wav"), Float.POSITIVE_INFINITY))

        // 8. 输出父路径是普通文件而非目录 -> 安全降级
        val fileAsParent = File(workDir, "parent_file").apply { writeText("not a dir") }
        assertSame(validWav, WavLoudnessNormalizer.normalizeWavRms(validWav, File(fileAsParent, "child.wav")))

        assertNoTempFiles(workDir)
    }

    // endregion

    // region BuiltInBgmSynthesizer & BuiltInSfxSynthesizer

    @Test
    fun builtInBgmSynthesizerClampsBoundaryDurationsValidatesWavHeaderAndRejectsIllegalPaths() {
        val outDir = tempFolder.newFolder("bgm_audit")

        // 1. 0ms 与负时长均钳制到 3000ms
        for (durationMs in listOf(0L, -5_000L, Long.MIN_VALUE)) {
            val outFile = File(outDir, "bgm_${durationMs}.wav")
            val produced = BuiltInBgmSynthesizer.generatePresetWav(
                preset = BgmMoodPreset.TENSE_SUSPENSE,
                durationMs = durationMs,
                outputFile = outFile
            )
            assertEquals(outFile.absolutePath, produced.absolutePath)
            assertValidPcm16Mono16kWav(outFile, expectedDataBytes = 16_000 * 3 * 2)
        }

        // 2. 超大时长钳制到 120_000ms
        val maxFile = File(outDir, "bgm_max.wav")
        BuiltInBgmSynthesizer.generatePresetWav(
            preset = BgmMoodPreset.EPIC_REVENGE,
            durationMs = Long.MAX_VALUE,
            outputFile = maxFile
        )
        assertValidPcm16Mono16kWav(maxFile, expectedDataBytes = 16_000 * 120 * 2)

        // 3. 输出路径为目录时直接拒绝且不删除目录
        val dirTarget = File(outDir, "dir_target").apply { mkdirs() }
        try {
            BuiltInBgmSynthesizer.generatePresetWav(BgmMoodPreset.CYBER_PULSE, 3_000L, dirTarget)
            fail("Expected IllegalArgumentException when outputFile is a directory")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertTrue(dirTarget.exists() && dirTarget.isDirectory)

        assertNoTempFiles(outDir)
    }

    @Test
    fun builtInSfxSynthesizerValidatesWavHeadersHandlesNanGainAndRejectsDirectoryOutput() {
        val outDir = tempFolder.newFolder("sfx_audit")

        assertNull(BuiltInSfxSynthesizer.generateSfxWav(SfxCueType.NONE, File(outDir, "none.wav")))

        val sfxFile = File(outDir, "slap.wav")
        val generated = BuiltInSfxSynthesizer.generateSfxWav(SfxCueType.SLAP, sfxFile)
        assertNotNull(generated)
        assertValidPcm16Mono16kWav(sfxFile)

        // 目录输出路径拒绝
        val dirTarget = File(outDir, "sfx_dir").apply { mkdirs() }
        try {
            BuiltInSfxSynthesizer.generateSfxWav(SfxCueType.WHOOSH, dirTarget)
            fail("Expected IllegalArgumentException for directory output in generateSfxWav")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertTrue(dirTarget.exists() && dirTarget.isDirectory)

        // mixSfxIntoWav 面对 NaN / 极大增益不崩溃，且拒绝目录输出
        val baseWav = File(outDir, "base.wav")
        writeCustomWav(baseWav, audioFormat = 1, channels = 1, sampleRate = 16_000, bitsPerSample = 16, samples = sineSamples(4_000))

        val nanMixOut = File(outDir, "mix_nan.wav")
        BuiltInSfxSynthesizer.mixSfxIntoWav(baseWav, sfxFile, nanMixOut, sfxGain = Float.NaN)
        assertValidPcm16Mono16kWav(nanMixOut, expectedDataBytes = 4_000 * 2)

        val highMixOut = File(outDir, "mix_high.wav")
        BuiltInSfxSynthesizer.mixSfxIntoWav(baseWav, sfxFile, highMixOut, sfxGain = 10f)
        assertValidPcm16Mono16kWav(highMixOut, expectedDataBytes = 4_000 * 2)

        try {
            BuiltInSfxSynthesizer.mixSfxIntoWav(baseWav, sfxFile, dirTarget, sfxGain = 0.8f)
            fail("Expected IllegalArgumentException for directory output in mixSfxIntoWav")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertTrue(dirTarget.exists() && dirTarget.isDirectory)

        assertNoTempFiles(outDir)
    }

    // endregion

    // region SrtSubtitleExporter

    @Test
    fun srtExporterHandlesSpecialWhitespaceMultilineDialogueUltraShortDurationsAndDirectoryOutput() {
        val outDir = tempFolder.newFolder("srt_audit")
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                visualPrompt = "v1",
                dialogue = "「\u3000\u00A0\u200B\uFEFF  \r\n」", // 仅含特殊空白与不可见字符 -> 应跳过
                durationSeconds = 0
            ),
            StoryboardShot(
                id = "s2",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 2,
                visualPrompt = "v2",
                dialogue = "第一句台词！\r\n\t第二句台词！\u3000第三句台词！",
                durationSeconds = -3
            ),
            StoryboardShot(
                id = "s3",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 3,
                visualPrompt = "v3",
                dialogue = "收尾台词。",
                durationSeconds = 1
            )
        )

        // 1. exportSrt 负/0/极短时长均钳制为 >= 1ms，跳过全空白镜头并规范化换行与特殊空白
        val srtFile = File(outDir, "audit_basic.srt")
        SrtSubtitleExporter.exportSrt(
            shots = shots,
            durationResolverMs = { shot ->
                when (shot.shotIndex) {
                    1 -> -500L
                    2 -> 0L
                    else -> 2L
                }
            },
            outputFile = srtFile
        )
        assertTrue(srtFile.exists())
        val basicContent = srtFile.readText(Charsets.UTF_8).trim()
        assertFalse(basicContent.contains("\r"))
        assertFalse(basicContent.contains("\u200B"))
        assertFalse(basicContent.contains("\u3000"))
        val basicBlocks = basicContent.split(Regex("\\n\\n+"))
        assertEquals(2, basicBlocks.size)
        assertSrtBlocksMonotonicAndPositiveDuration(basicBlocks)

        // 2. exportEpisodeToSrt 面对 1ms 极短时长 + 多句长台词，绝不生成 0ms 零宽字幕块
        val beatSrtFile = File(outDir, "audit_beats.srt")
        SrtSubtitleExporter.exportEpisodeToSrt(
            shots = shots,
            durationResolverMs = { shot ->
                when (shot.shotIndex) {
                    1 -> 0L
                    2 -> 1L // 极短时长：不足以拆分多条 >=1ms 的 beat，应合并为 1 条合法非零时长字幕
                    else -> 3L
                }
            },
            speakerResolver = { shot -> if (shot.shotIndex == 2) " \u3000林默\r\n " else "\u200B" },
            outputFile = beatSrtFile
        )
        assertTrue(beatSrtFile.exists())
        val beatContent = beatSrtFile.readText(Charsets.UTF_8).trim()
        assertTrue(beatContent.contains("【林默】"))
        assertFalse(beatContent.contains("\r"))
        val beatBlocks = beatContent.split(Regex("\\n\\n+"))
        assertEquals(2, beatBlocks.size)
        assertSrtBlocksMonotonicAndPositiveDuration(beatBlocks)

        // 3. 3ms 时长包含 3 个分句 -> 每条 beat 均严格满足 start < end
        val shortBeats = SrtSubtitleExporter.splitDialogueForSrt(
            dialogue = "第一句很长很长的台词！第二句很长很长的台词！第三句很长很长的台词！",
            durationMs = 3L
        )
        assertTrue(shortBeats.isNotEmpty())
        for ((_, start, end) in shortBeats) {
            assertTrue("Expected start ($start) < end ($end)", start < end)
        }

        // 4. 输出路径为目录时抛出异常且无临时文件残留
        val dirTarget = File(outDir, "srt_dir").apply { mkdirs() }
        try {
            SrtSubtitleExporter.exportSrt(shots = shots, outputFile = dirTarget)
            fail("Expected IllegalArgumentException for directory output in exportSrt")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertTrue(dirTarget.exists() && dirTarget.isDirectory)
        assertNoTempFiles(outDir)
    }

    // endregion

    // region DramaTtsHelper & HuangguoApp

    @Test
    fun dramaTtsHelperAndHuangguoAppHandleBlankTextAndRepeatedReleaseSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = DramaTtsHelper(context)

        assertEquals("", helper.cleanDialogueText("\u3000\u00A0\u200B\uFEFF"))
        assertEquals("你好 世界", helper.cleanDialogueText("「你好\r\n\u3000世界」"))

        helper.speakDialogue("")
        helper.speakDialogue("\u3000\u00A0\u200B")
        helper.stop()
        helper.release()
        helper.release()
        helper.stop()
        helper.speakDialogue("已释放后的台词")

        val app = ApplicationProvider.getApplicationContext<Context>() as? HuangguoApp
        if (app != null) {
            assertNotNull(app.getRepositoryOrNull())
        }
    }

    // endregion

    // region BatchGenerationWorker

    @Test
    fun batchGenerationWorkerHandlesInvalidModesMissingIdsProgressErrorsAndCancellation() = runTest {
        // 1. 模式解析校验
        assertEquals(BatchGenerationWorker.MODE_SHOTS_ONLY, BatchGenerationWorker.resolveWorkMode(null))
        assertEquals(BatchGenerationWorker.MODE_SHOTS_ONLY, BatchGenerationWorker.resolveWorkMode("   "))
        assertEquals(BatchGenerationWorker.MODE_SHOTS_ONLY, BatchGenerationWorker.resolveWorkMode("shots_only"))
        assertEquals(
            BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE,
            BatchGenerationWorker.resolveWorkMode(" auto_produce_episode ")
        )
        assertNull(BatchGenerationWorker.resolveWorkMode("unknown_mode"))

        // 2. 缺失 episodeId 安全失败
        val batchMissing = BatchGenerationWorker.executeBatchWork(
            episodeId = null,
            runAttemptCount = 0,
            generator = { fail("generator should not run"); 0 to 0 }
        )
        assertTrue(batchMissing is ListenableWorker.Result.Failure)
        assertEquals(
            "missing_episode_id",
            (batchMissing as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        val autoMissing = BatchGenerationWorker.executeAutoProduceWork(
            episodeId = "   ",
            runAttemptCount = 0,
            producer = { _, _, _, _ -> fail("producer should not run"); Result.failure(IllegalStateException()) }
        )
        assertTrue(autoMissing is ListenableWorker.Result.Failure)
        assertEquals(
            "missing_episode_id",
            (autoMissing as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        // 3. 负数 runAttemptCount 不会越界；空导出路径按重试/失败策略安全退出
        val emptyExportRetry = BatchGenerationWorker.executeAutoProduceWork(
            episodeId = "ep_empty_export",
            runAttemptCount = -1,
            producer = { _, _, _, _ ->
                Result.success(
                    AutoProductionSummary(
                        totalShots = 2,
                        audioGenerated = 2,
                        keyframesReady = 2,
                        videosSucceeded = 2,
                        videosFailed = 0,
                        exportedVideoPath = "   "
                    )
                )
            }
        )
        assertTrue(emptyExportRetry is ListenableWorker.Result.Retry)

        val emptyExportFail = BatchGenerationWorker.executeAutoProduceWork(
            episodeId = "ep_empty_export",
            runAttemptCount = BatchGenerationWorker.MAX_RETRY_ATTEMPTS,
            producer = { _, _, _, _ ->
                Result.success(
                    AutoProductionSummary(
                        totalShots = 2,
                        audioGenerated = 2,
                        keyframesReady = 2,
                        videosSucceeded = 0,
                        videosFailed = 2,
                        exportedVideoPath = null
                    )
                )
            }
        )
        assertTrue(emptyExportFail is ListenableWorker.Result.Failure)
        assertEquals(
            "auto_produce_no_exported_video",
            (emptyExportFail as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        // 4. onProgress 抛非取消异常不得阻断主生产链路
        val resilientSuccess = BatchGenerationWorker.executeAutoProduceWork(
            episodeId = "ep_progress_err",
            runAttemptCount = 0,
            onProgress = { throw IllegalStateException("progress db busy") },
            producer = { _, _, _, report ->
                report("合成阶段", 50)
                Result.success(
                    AutoProductionSummary(
                        totalShots = 1,
                        audioGenerated = 1,
                        keyframesReady = 1,
                        videosSucceeded = 1,
                        videosFailed = 0,
                        exportedVideoPath = "/tmp/ep_progress_err.mp4"
                    )
                )
            }
        )
        assertTrue(resilientSuccess is ListenableWorker.Result.Success)
        assertEquals(
            "/tmp/ep_progress_err.mp4",
            (resilientSuccess as ListenableWorker.Result.Success).outputData
                .getString(BatchGenerationWorker.KEY_EXPORTED_PATH)
        )

        // 5. CancellationException（无论是直接抛出还是包装在 Result.failure 中）都必须向上传播
        try {
            BatchGenerationWorker.executeAutoProduceWork(
                episodeId = "ep_cancel_result",
                runAttemptCount = 0,
                producer = { _, _, _, _ -> Result.failure(CancellationException("wrapped cancel")) }
            )
            fail("Expected wrapped CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        try {
            BatchGenerationWorker.executeBatchWork(
                episodeId = "ep_cancel_batch",
                runAttemptCount = 0,
                generator = { throw CancellationException("batch cancel") }
            )
            fail("Expected batch CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        // 6. Scheduler 拒绝空白 episodeId
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            BatchGenerationScheduler.enqueueEpisode(context, "  ")
            fail("Expected IllegalArgumentException for blank episodeId")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            BatchGenerationScheduler.enqueueAutoProduceEpisode(context, "")
            fail("Expected IllegalArgumentException for empty episodeId")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    // endregion

    // region Helpers

    private fun sineSamples(count: Int, amplitude: Int = 6_000): ShortArray =
        ShortArray(count) { i ->
            (sin(2.0 * PI * 440.0 * i / 16_000.0) * amplitude).roundToInt().toShort()
        }

    private fun writeCustomWav(
        file: File,
        audioFormat: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        samples: ShortArray
    ) {
        val dataSize = samples.size * 2
        val blockAlign = (channels.coerceAtLeast(1) * (bitsPerSample / 8)).coerceAtLeast(1)
        val byteRate = sampleRate.coerceAtLeast(0) * blockAlign
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(audioFormat.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
            samples.forEach { putShort(it) }
        }
        file.writeBytes(buf.array())
    }

    private fun assertValidPcm16Mono16kWav(file: File, expectedDataBytes: Int? = null) {
        assertTrue("WAV file missing: ${file.path}", file.exists() && file.isFile)
        val bytes = file.readBytes()
        assertTrue("WAV file too small: ${bytes.size}", bytes.size > 44)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

        val header = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val dataSize = header.getInt(40)
        assertEquals(44 + dataSize, bytes.size)
        assertEquals(36 + dataSize, header.getInt(4))
        assertEquals(16, header.getInt(16))
        assertEquals(1.toShort(), header.getShort(20))
        assertEquals(1.toShort(), header.getShort(22))
        assertEquals(16_000, header.getInt(24))
        assertEquals(32_000, header.getInt(28))
        assertEquals(2.toShort(), header.getShort(32))
        assertEquals(16.toShort(), header.getShort(34))
        if (expectedDataBytes != null) {
            assertEquals(expectedDataBytes, dataSize)
        }
    }

    private fun assertNoTempFiles(dir: File) {
        val leftovers = dir.listFiles()?.filter { it.name.contains(".tmp") }.orEmpty()
        assertTrue("Unexpected temporary files left behind: $leftovers", leftovers.isEmpty())
    }

    private fun assertSrtBlocksMonotonicAndPositiveDuration(blocks: List<String>) {
        var prevEnd = -1L
        for ((idx, block) in blocks.withIndex()) {
            val lines = block.lines()
            assertTrue("Expected at least 3 lines in SRT block: $block", lines.size >= 3)
            assertEquals((idx + 1).toString(), lines[0].trim())
            val parts = lines[1].split(" --> ")
            assertEquals(2, parts.size)
            val start = parseTimestampMs(parts[0].trim())
            val end = parseTimestampMs(parts[1].trim())
            assertTrue("Start ($start) must be < End ($end)", start < end)
            assertTrue("Start ($start) must be >= previous end ($prevEnd)", start >= prevEnd)
            prevEnd = end
        }
    }

    private fun parseTimestampMs(ts: String): Long {
        val match = Regex("^(\\d{2}):(\\d{2}):(\\d{2}),(\\d{3})$").matchEntire(ts)
            ?: error("Invalid SRT timestamp: $ts")
        val (h, m, s, ms) = match.destructured
        return h.toLong() * 3_600_000L + m.toLong() * 60_000L + s.toLong() * 1_000L + ms.toLong()
    }

    // endregion
}
