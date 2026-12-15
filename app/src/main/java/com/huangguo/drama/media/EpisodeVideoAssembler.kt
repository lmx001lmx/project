package com.huangguo.drama.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class VideoFileSpec(
    val width: Int,
    val height: Int,
    val fps: Int,
    val hasAudio: Boolean,
    val audioSampleRate: Int = 0,
    val audioChannelCount: Int = 0
)

internal data class UnifiedMergeSpec(
    val targetWidth: Int,
    val targetHeight: Int,
    val targetFps: Int,
    val hasHeterogeneousResolution: Boolean,
    val hasHeterogeneousFps: Boolean,
    val hasHeterogeneousAudio: Boolean,
    val anyHasAudio: Boolean,
    val allHaveAudio: Boolean,
    val probedSpecs: List<VideoFileSpec>
) {
    val requiresVideoNormalization: Boolean
        get() = hasHeterogeneousResolution || hasHeterogeneousFps
}

internal data class AudioTrackMergePolicy(
    val removeAudioOnItems: Boolean,
    val forceAudioTrack: Boolean,
    val transmuxAudio: Boolean
)

class EpisodeVideoAssembler(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun mergeShotsToEpisodeMp4(
        shotFiles: List<File>,
        outputFile: File,
        onProgress: (Int) -> Unit = {}
    ): File = withContext(Dispatchers.Main) {
        require(shotFiles.isNotEmpty()) { "没有提供分镜视频文件，无法合片" }
        val invalidFiles = shotFiles.withIndex().filter { (_, file) ->
            !file.exists() || !file.isFile || !file.canRead() || file.length() <= 0L
        }
        require(invalidFiles.isEmpty()) {
            "合片输入包含无效分镜视频（${invalidFiles.joinToString { (index, file) -> "第${index + 1}段: ${file.absolutePath}" }}）；拒绝跳过计划镜头"
        }
        val validFiles = shotFiles

        outputFile.parentFile?.mkdirs()
        val targetDir = outputFile.parentFile ?: context.cacheDir

        if (validFiles.size == 1) {
            val singleSource = validFiles.first()
            val sameFile = runCatching { singleSource.canonicalFile == outputFile.canonicalFile }.getOrDefault(false)
            if (!sameFile) {
                withContext(Dispatchers.IO) {
                    StorageSpaceGuard.requireAvailableBytes(
                        targetDir = targetDir,
                        requiredBytes = singleSource.length()
                    ).getOrThrow()
                    copyMediaFileAtomically(singleSource, outputFile) { ensureActive() }
                }
            }
            onProgress(100)
            return@withContext outputFile
        }

        withContext(Dispatchers.IO) {
            val estimatedBytes = StorageSpaceGuard.estimateRequiredBytes(
                inputFiles = validFiles,
                multiplier = 1.5,
                minBytes = 32L * 1024L * 1024L
            )
            StorageSpaceGuard.requireAvailableBytes(
                targetDir = targetDir,
                requiredBytes = estimatedBytes
            ).getOrThrow()
        }

        val totalTimeoutMs = computeMergeTimeoutMs(validFiles.size)
        val merged = mergeFilesInChunks(
            inputFiles = validFiles,
            outputFile = outputFile,
            chunkSize = MERGE_CHUNK_SIZE,
            tempDir = targetDir,
            onProgress = onProgress,
            singlePassMerge = { batchFiles, batchOut, batchProgress ->
                val batchTimeoutMs = maxOf(
                    computeMergeTimeoutMs(batchFiles.size),
                    totalTimeoutMs / maxOf(1, (validFiles.size + MERGE_CHUNK_SIZE - 1) / MERGE_CHUNK_SIZE)
                )
                mergeSinglePassMp4(
                    validFiles = batchFiles,
                    outputFile = batchOut,
                    timeoutMs = batchTimeoutMs,
                    onProgress = batchProgress
                )
            }
        )
        onProgress(100)
        merged
    }

    @OptIn(UnstableApi::class)
    private suspend fun mergeSinglePassMp4(
        validFiles: List<File>,
        outputFile: File,
        timeoutMs: Long,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.Main) {
        val targetDir = outputFile.parentFile ?: context.cacheDir
        val workingOutputFile = File(
            targetDir,
            ".tmp_merge_${System.nanoTime()}_${outputFile.name}"
        )

        val probedSpecs = withContext(Dispatchers.IO) {
            probeAllVideoSpecs(validFiles)
        }
        val unifiedSpec = unifyVideoSpecs(probedSpecs)
        val safeMergeSpec = resolveCodecSafeMergeSpec(
            requestedWidth = unifiedSpec.targetWidth,
            requestedHeight = unifiedSpec.targetHeight,
            requestedFps = unifiedSpec.targetFps
        )
        val needResolutionNormalize = unifiedSpec.hasHeterogeneousResolution ||
            safeMergeSpec.recommendedWidth != safeMergeSpec.requestedWidth ||
            safeMergeSpec.recommendedHeight != safeMergeSpec.requestedHeight
        val needFpsNormalize = unifiedSpec.hasHeterogeneousFps ||
            safeMergeSpec.recommendedFps < safeMergeSpec.requestedFps

        val mergeVideoEffects = buildList<Effect> {
            if (needResolutionNormalize) {
                add(
                    Presentation.createForWidthAndHeight(
                        safeMergeSpec.recommendedWidth,
                        safeMergeSpec.recommendedHeight,
                        Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                    )
                )
            }
            if (needFpsNormalize) {
                add(
                    FrameDropEffect.createDefaultFrameDropEffect(
                        safeMergeSpec.recommendedFps.toFloat()
                    )
                )
            }
        }
        val audioPolicy = resolveAudioTrackMergePolicy(unifiedSpec)
        val editedItems = validFiles.map { file ->
            val builder = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(file)))
            if (audioPolicy.removeAudioOnItems) {
                builder.setRemoveAudio(true)
            }
            if (mergeVideoEffects.isNotEmpty()) {
                builder.setEffects(Effects(emptyList(), mergeVideoEffects))
            }
            builder.build()
        }
        val sequence = EditedMediaItemSequence.Builder(editedItems).build()
        val compositionBuilder = Composition.Builder(sequence)
        if (audioPolicy.forceAudioTrack) {
            compositionBuilder.experimentalSetForceAudioTrack(true)
        }
        if (!audioPolicy.transmuxAudio) {
            // 存在有声/无声或采样率/声道异构片段时统一音频轨配置
            compositionBuilder.setTransmuxAudio(false)
        }
        val composition = compositionBuilder.build()

        try {
        val mergedFile = withTimeoutOrNull(timeoutMs) {
            awaitTransformer { cont, onStop ->
                val handler = Handler(Looper.getMainLooper())
                val progressHolder = ProgressHolder()
                val settled = AtomicBoolean(false)
                lateinit var transformer: Transformer
                lateinit var listener: Transformer.Listener

                val progressPoller = object : Runnable {
                    override fun run() {
                        if (!cont.isActive || settled.get()) return
                        val state = runCatching { transformer.getProgress(progressHolder) }
                            .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress(progressHolder.progress.coerceIn(5, 99))
                        }
                        handler.postDelayed(this, 250L)
                    }
                }

                fun cleanupWorkingOutput() {
                    runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                }

                listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (!settled.compareAndSet(false, true)) return
                        handler.removeCallbacks(progressPoller)
                        runCatching { transformer.removeListener(listener) }
                        if (cont.isActive) cont.resume(workingOutputFile)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        if (!settled.compareAndSet(false, true)) return
                        handler.removeCallbacks(progressPoller)
                        runCatching { transformer.removeListener(listener) }
                        cleanupWorkingOutput()
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                }

                transformer = Transformer.Builder(context)
                    .setLooper(Looper.getMainLooper())
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(context)
                            .setEnableFallback(true)
                            .build()
                    )
                    .addListener(listener)
                    .build()

                onStop(Runnable {
                    if (!settled.compareAndSet(false, true)) return@Runnable
                    handler.removeCallbacks(progressPoller)
                    runCatching { transformer.removeListener(listener) }
                    runCatching { transformer.cancel() }
                    cleanupWorkingOutput()
                })

                if (!cont.isActive || settled.get()) return@awaitTransformer
                try {
                    transformer.start(composition, workingOutputFile.absolutePath)
                    handler.postDelayed(progressPoller, 200L)
                } catch (t: Throwable) {
                    if (settled.compareAndSet(false, true)) {
                        handler.removeCallbacks(progressPoller)
                        runCatching { transformer.removeListener(listener) }
                        cleanupWorkingOutput()
                    }
                    if (cont.isActive) cont.resumeWithException(t)
                }
            }
        }

        val completedWorkingFile = mergedFile
            ?: throw IllegalStateException("视频拼接超时（超过 ${timeoutMs / 1000L} 秒）")
        withContext(Dispatchers.IO) {
            ensureActive()
            finalizeMergedOutputFile(
                workingOutputFile = completedWorkingFile,
                outputFile = outputFile
            )
        }
        } finally {
            runCatching { workingOutputFile.delete() }
        }
    }

    suspend fun saveToPublicMovies(sourceFile: File, displayName: String): String =
        saveToPublicMoviesWithInput(sourceFile, displayName, ::FileInputStream)

    internal suspend fun saveToPublicMoviesWithInput(
        sourceFile: File,
        displayName: String,
        openInputStream: (File) -> InputStream = ::FileInputStream
    ): String {
        val fileName = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            require(sourceFile.exists() && sourceFile.isFile && sourceFile.length() > 0L) {
                "源视频文件不存在或为空: ${sourceFile.absolutePath}"
            }
            val safeBaseName = sanitizeDisplayName(displayName)
            val spaceCheckDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                ?: context.filesDir
            StorageSpaceGuard.requireAvailableBytes(
                targetDir = spaceCheckDir,
                requiredBytes = sourceFile.length()
            ).getOrThrow()
            "$safeBaseName.mp4"
        }

        var pendingMediaUri: Uri? = null
        var tempDestFile: File? = null
        var createdDestFile: File? = null
        var delivered = false

        try {
            val result = withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                val expectedBytes = sourceFile.length()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/HuangguoDrama")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                        ?: error("保存到相册失败：MediaStore 未能创建视频记录")
                    pendingMediaUri = uri
                    val outStream = resolver.openOutputStream(uri)
                        ?: error("保存到相册失败：无法打开媒体库输出流（$uri）")
                    val copiedBytes = outStream.use { out ->
                        openInputStream(sourceFile).use { input ->
                            copyStreamCancellably(input, out)
                        }
                    }
                    check(copiedBytes == expectedBytes && copiedBytes > 0L) {
                        "保存到相册失败：视频写入不完整（$copiedBytes/$expectedBytes）"
                    }
                    currentCoroutineContext().ensureActive()
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    val updatedRows = resolver.update(uri, values, null, null)
                    check(updatedRows > 0) { "保存到相册失败：无法发布媒体库条目（$uri）" }
                    currentCoroutineContext().ensureActive()
                    uri.toString()
                } else {
                    val baseMoviesDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                        ?: File(context.filesDir, Environment.DIRECTORY_MOVIES)
                    val moviesDir = File(baseMoviesDir, "HuangguoDrama")
                    moviesDir.mkdirs()
                    val dest = File(moviesDir, fileName)
                    val sameFile = runCatching { sourceFile.canonicalFile == dest.canonicalFile }.getOrDefault(false)
                    if (!sameFile) {
                        val existedBefore = dest.exists()
                        val tempFile = File(moviesDir, ".tmp_${UUID.randomUUID().toString().take(8)}_$fileName")
                        tempDestFile = tempFile
                        val copiedBytes = tempFile.outputStream().use { out ->
                            openInputStream(sourceFile).use { input ->
                                copyStreamCancellably(input, out)
                            }
                        }
                        check(copiedBytes == expectedBytes && copiedBytes > 0L) {
                            "保存到相册失败：视频写入不完整（$copiedBytes/$expectedBytes）"
                        }
                        currentCoroutineContext().ensureActive()
                        try {
                            Files.move(
                                tempFile.toPath(),
                                dest.toPath(),
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE
                            )
                        } catch (_: AtomicMoveNotSupportedException) {
                            Files.move(
                                tempFile.toPath(),
                                dest.toPath(),
                                StandardCopyOption.REPLACE_EXISTING
                            )
                        }
                        tempDestFile = null
                        if (!existedBefore) createdDestFile = dest
                        currentCoroutineContext().ensureActive()
                    }
                    dest.absolutePath
                }
            }
            currentCoroutineContext().ensureActive()
            delivered = true
            return result
        } finally {
            if (!delivered) {
                withContext(NonCancellable + Dispatchers.IO) {
                    pendingMediaUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
                    tempDestFile?.let { file -> if (file.exists()) runCatching { file.delete() } }
                    createdDestFile?.let { file -> if (file.exists()) runCatching { file.delete() } }
                }
            }
        }
    }

    private suspend fun copyStreamCancellably(input: InputStream, output: OutputStream): Long = coroutineScope {
        val copyDone = AtomicBoolean(false)
        val closeOnCancel = launch(start = CoroutineStart.ATOMIC) {
            try {
                awaitCancellation()
            } finally {
                if (!copyDone.get()) {
                    runCatching { input.close() }
                    runCatching { output.close() }
                }
            }
        }
        try {
            val ctx = currentCoroutineContext()
            val buffer = ByteArray(64 * 1024)
            var totalBytes = 0L
            while (true) {
                ctx.ensureActive()
                val read = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    ctx.ensureActive()
                    throw e
                }
                if (read < 0) break
                ctx.ensureActive()
                if (read > 0) {
                    try {
                        output.write(buffer, 0, read)
                    } catch (e: IOException) {
                        ctx.ensureActive()
                        throw e
                    }
                    totalBytes += read
                }
            }
            ctx.ensureActive()
            output.flush()
            copyDone.set(true)
            totalBytes
        } finally {
            copyDone.set(true)
            closeOnCancel.cancel()
        }
    }

    internal fun resolveCodecSafeMergeSpec(
        requestedWidth: Int,
        requestedHeight: Int,
        requestedFps: Int = DeviceCodecDiagnostics.FALLBACK_SAFE_FPS,
        codecReport: DeviceCodecReport? = null
    ): ExportSafetyRecommendation {
        val safeW = requestedWidth.coerceAtLeast(16)
        val safeH = requestedHeight.coerceAtLeast(16)
        val safeFps = requestedFps.coerceAtLeast(1)
        val report = codecReport
            ?: runCatching { DeviceCodecDiagnostics.probeDeviceCodecs() }.getOrNull()
            ?: DeviceCodecDiagnostics.buildReportFromCapabilities(
                h264 = emptyList(),
                hevc = emptyList(),
                aac = emptyList()
            )
        return DeviceCodecDiagnostics.recommendSafeExportSpec(
            report = report,
            requestedWidth = safeW,
            requestedHeight = safeH,
            requestedFps = safeFps
        )
    }

    /**
     * 探测全部输入视频的分辨率、帧率及音频轨信息，逐个容错，避免仅探测首个文件遗漏后续异构片段。
     */
    internal fun probeAllVideoSpecs(files: List<File>): List<VideoFileSpec> {
        if (files.isEmpty()) return emptyList()
        return files.map { file -> probeSingleVideoSpec(file) }
    }

    /**
     * 对全部探测结果做异构检测与目标规格统一：
     * - 分辨率异构：取最常见分辨率（并列时取像素面积最大者，再按出现顺序），并标记需要统一缩放裁剪；
     * - 帧率异构：取全部有效帧率的最小值（保证 FrameDropEffect 仅做平滑降帧不插帧），并标记统一帧率；
     * - 音轨异构：存在部分有声部分无声，或采样率/声道数不一致时标记异构音轨，交由合片序列统一音轨。
     */
    internal fun unifyVideoSpecs(specs: List<VideoFileSpec>): UnifiedMergeSpec =
        Companion.unifyVideoSpecs(specs)

    private fun probeSingleVideoSpec(file: File): VideoFileSpec {
        var displayWidth = 0
        var displayHeight = 0
        var captureFps = 0
        var hasAudio = false
        var audioSampleRate = 0
        var audioChannelCount = 0

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val rawWidth = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?: 0
            val rawHeight = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?: 0
            val rotation = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()
                ?: 0
            displayWidth = if (rotation == 90 || rotation == 270) rawHeight else rawWidth
            displayHeight = if (rotation == 90 || rotation == 270) rawWidth else rawHeight
            captureFps = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()
                ?.toInt()
                ?.takeIf { it > 0 }
                ?: 0
            hasAudio = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                ?.equals("yes", ignoreCase = true)
                ?: false
        } catch (_: Throwable) {
            // Robolectric 或损坏样本回退安全默认值
        } finally {
            runCatching { retriever.release() }
        }

        // 补充探测精确音轨采样率、声道数与视频帧率（MetadataRetriever 在部分容器下缺失帧率/声道）
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && captureFps <= 0) {
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        captureFps = runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE) }
                            .getOrElse {
                                runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() }.getOrDefault(0)
                            }
                            .takeIf { it > 0 }
                            ?: 0
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        audioSampleRate = runCatching { fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                            .getOrDefault(0)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        audioChannelCount = runCatching { fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                            .getOrDefault(0)
                    }
                }
            }
        } catch (_: Throwable) {
            // 忽略 Extractor 探测失败，保留已有结果
        } finally {
            runCatching { extractor.release() }
        }

        return VideoFileSpec(
            width = displayWidth.takeIf { it >= 16 } ?: DeviceCodecDiagnostics.FALLBACK_SAFE_WIDTH,
            height = displayHeight.takeIf { it >= 16 } ?: DeviceCodecDiagnostics.FALLBACK_SAFE_HEIGHT,
            fps = captureFps.takeIf { it > 0 } ?: DeviceCodecDiagnostics.FALLBACK_SAFE_FPS,
            hasAudio = hasAudio,
            audioSampleRate = audioSampleRate,
            audioChannelCount = audioChannelCount
        )
    }

    internal fun sanitizeDisplayName(rawName: String): String =
        Companion.sanitizeDisplayName(rawName)

    companion object {
        internal const val MERGE_CHUNK_SIZE = 10
        internal const val MIN_MERGE_TIMEOUT_MS = 180_000L
        internal const val LONG_FILM_MIN_TIMEOUT_MS = 1_800_000L
        internal const val MAX_MERGE_TIMEOUT_MS = 7_200_000L

        /**
         * 按输入片段总数动态计算合片超时：
         * - 常规短片（<=10 段）：按每段 60 秒伸缩，下限 3 分钟；
         * - 长片多章合片（>10 段）：下限至少 30 分钟，按每段 90 秒动态扩容，上限 2 小时。
         */
        internal fun computeMergeTimeoutMs(clipCount: Int): Long {
            val safeCount = clipCount.coerceAtLeast(1).toLong()
            return if (safeCount > MERGE_CHUNK_SIZE.toLong()) {
                maxOf(LONG_FILM_MIN_TIMEOUT_MS, safeCount * 90_000L).coerceAtMost(MAX_MERGE_TIMEOUT_MS)
            } else {
                (safeCount * 60_000L).coerceIn(MIN_MERGE_TIMEOUT_MS, LONG_FILM_MIN_TIMEOUT_MS)
            }
        }

        internal fun <T> partitionMergeChunks(
            items: List<T>,
            chunkSize: Int = MERGE_CHUNK_SIZE
        ): List<List<T>> {
            val safeChunk = chunkSize.coerceAtLeast(2)
            if (items.isEmpty()) return emptyList()
            return items.chunked(safeChunk)
        }

        /**
         * 分批树状合片：当片段数超过 [chunkSize] 时，按每组 [chunkSize] 章先合并为中间断点文件，
         * 再逐层合并为最终成片，并在完成后自动清理全部中间文件，避免长片单次 Transformer 句柄/内存溢出。
         */
        internal suspend fun mergeFilesInChunks(
            inputFiles: List<File>,
            outputFile: File,
            chunkSize: Int = MERGE_CHUNK_SIZE,
            tempDir: File = outputFile.parentFile ?: File("."),
            onProgress: (Int) -> Unit = {},
            singlePassMerge: suspend (List<File>, File, (Int) -> Unit) -> File
        ): File {
            val work = ActiveMediaWork.acquire(tempDir, outputFile.absoluteFile.parentFile ?: tempDir)
            try {
            val safeChunkSize = chunkSize.coerceAtLeast(2)
            if (inputFiles.size <= safeChunkSize) {
                return singlePassMerge(inputFiles, outputFile, onProgress)
            }

            // 预估总批次数用于平滑进度映射
            var totalBatches = 0
            var remainingCount = inputFiles.size
            while (remainingCount > safeChunkSize) {
                val groups = (remainingCount + safeChunkSize - 1) / safeChunkSize
                totalBatches += groups
                remainingCount = groups
            }
            totalBatches += 1 // 最终一轮合并

            val intermediateFiles = mutableListOf<File>()
            var completedBatches = 0
            var currentRound = inputFiles
            var roundIndex = 0

            try {
                while (currentRound.size > safeChunkSize) {
                    val chunks = partitionMergeChunks(currentRound, safeChunkSize)
                    val nextRound = mutableListOf<File>()
                    for ((chunkIdx, chunk) in chunks.withIndex()) {
                        if (chunk.size == 1) {
                            nextRound += chunk.first()
                            completedBatches++
                            val pct = ((completedBatches * 99) / totalBatches).coerceIn(1, 99)
                            onProgress(pct)
                            continue
                        }
                        val chunkOut = File(
                            tempDir,
                            ".tmp_chunk_r${roundIndex}_g${chunkIdx}_${System.nanoTime()}_${outputFile.name}"
                        )
                        intermediateFiles += chunkOut
                        val batchBase = completedBatches
                        val produced = singlePassMerge(chunk, chunkOut) { subPct ->
                            val overall = (((batchBase + subPct.coerceIn(0, 100) / 100.0) / totalBatches) * 99.0)
                                .toInt()
                                .coerceIn(1, 99)
                            onProgress(overall)
                        }
                        nextRound += produced
                        completedBatches++
                    }
                    currentRound = nextRound
                    roundIndex++
                }

                val finalBatchBase = completedBatches
                return singlePassMerge(currentRound, outputFile) { subPct ->
                    val overall = (((finalBatchBase + subPct.coerceIn(0, 100) / 100.0) / totalBatches) * 99.0)
                        .toInt()
                        .coerceIn(1, 99)
                    onProgress(overall)
                }
            } finally {
                intermediateFiles.forEach { tmp ->
                    runCatching {
                        if (tmp.exists() && tmp.canonicalFile != outputFile.canonicalFile) {
                            tmp.delete()
                        }
                    }
                }
            }
            } finally {
                work.close()
            }
        }

        internal fun resolveAudioTrackMergePolicy(spec: UnifiedMergeSpec): AudioTrackMergePolicy {
            val forceAudioTrack = spec.anyHasAudio && !spec.allHaveAudio
            return AudioTrackMergePolicy(
                removeAudioOnItems = !spec.anyHasAudio,
                forceAudioTrack = forceAudioTrack,
                transmuxAudio = !forceAudioTrack && !(spec.anyHasAudio && spec.hasHeterogeneousAudio)
            )
        }

        internal fun unifyVideoSpecs(specs: List<VideoFileSpec>): UnifiedMergeSpec {
            if (specs.isEmpty()) {
                return UnifiedMergeSpec(
                    targetWidth = DeviceCodecDiagnostics.FALLBACK_SAFE_WIDTH,
                    targetHeight = DeviceCodecDiagnostics.FALLBACK_SAFE_HEIGHT,
                    targetFps = DeviceCodecDiagnostics.FALLBACK_SAFE_FPS,
                    hasHeterogeneousResolution = false,
                    hasHeterogeneousFps = false,
                    hasHeterogeneousAudio = false,
                    anyHasAudio = false,
                    allHaveAudio = false,
                    probedSpecs = emptyList()
                )
            }

            val normalizedSpecs = specs.map { spec ->
                spec.copy(
                    width = spec.width.takeIf { it >= 16 } ?: DeviceCodecDiagnostics.FALLBACK_SAFE_WIDTH,
                    height = spec.height.takeIf { it >= 16 } ?: DeviceCodecDiagnostics.FALLBACK_SAFE_HEIGHT,
                    fps = spec.fps.takeIf { it > 0 } ?: DeviceCodecDiagnostics.FALLBACK_SAFE_FPS
                )
            }

            val resolutionGroups = linkedMapOf<Pair<Int, Int>, Int>()
            normalizedSpecs.forEach { spec ->
                val key = spec.width to spec.height
                resolutionGroups[key] = (resolutionGroups[key] ?: 0) + 1
            }
            val hasHeterogeneousResolution = resolutionGroups.size > 1
            val chosenResolution = resolutionGroups.entries
                .maxWithOrNull(
                    compareBy<Map.Entry<Pair<Int, Int>, Int>> { it.value }
                        .thenBy { it.key.first.toLong() * it.key.second.toLong() }
                )?.key
                ?: (DeviceCodecDiagnostics.FALLBACK_SAFE_WIDTH to DeviceCodecDiagnostics.FALLBACK_SAFE_HEIGHT)

            val distinctFps = normalizedSpecs.map { it.fps }.distinct()
            val hasHeterogeneousFps = distinctFps.size > 1
            val chosenFps = distinctFps.minOrNull()?.coerceAtLeast(1) ?: DeviceCodecDiagnostics.FALLBACK_SAFE_FPS

            val anyHasAudio = normalizedSpecs.any { it.hasAudio }
            val allHaveAudio = normalizedSpecs.all { it.hasAudio }
            val audioProfiles = normalizedSpecs
                .filter { it.hasAudio && (it.audioSampleRate > 0 || it.audioChannelCount > 0) }
                .map { it.audioSampleRate to it.audioChannelCount }
                .distinct()
            val hasHeterogeneousAudio = (anyHasAudio && !allHaveAudio) || audioProfiles.size > 1

            return UnifiedMergeSpec(
                targetWidth = chosenResolution.first,
                targetHeight = chosenResolution.second,
                targetFps = chosenFps,
                hasHeterogeneousResolution = hasHeterogeneousResolution,
                hasHeterogeneousFps = hasHeterogeneousFps,
                hasHeterogeneousAudio = hasHeterogeneousAudio,
                anyHasAudio = anyHasAudio,
                allHaveAudio = allHaveAudio,
                probedSpecs = normalizedSpecs
            )
        }

        internal fun finalizeMergedOutputFile(
            workingOutputFile: File,
            outputFile: File,
            renameAction: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
            copyAction: (File, File) -> Unit = { src, dst -> src.copyTo(dst, overwrite = true) }
        ): File {
            var stagedFile: File? = null
            try {
                check(workingOutputFile.exists() && workingOutputFile.length() > 0L) {
                    "视频拼接输出文件缺失或为空: ${workingOutputFile.absolutePath}"
                }
                val sameFile = runCatching {
                    workingOutputFile.canonicalFile == outputFile.canonicalFile
                }.getOrDefault(false)
                if (!sameFile) {
                    val parentDir = outputFile.parentFile
                    parentDir?.mkdirs()
                    if (!renameAction(workingOutputFile, outputFile)) {
                        val candidateStage = File(
                            parentDir ?: workingOutputFile.parentFile ?: File("."),
                            ".tmp_stage_${System.nanoTime()}_${outputFile.name}"
                        )
                        stagedFile = candidateStage
                        copyAction(workingOutputFile, candidateStage)
                        check(candidateStage.exists() && candidateStage.length() > 0L) {
                            "视频拼接输出文件缺失或为空: ${candidateStage.absolutePath}"
                        }
                        try {
                            Files.move(
                                candidateStage.toPath(),
                                outputFile.toPath(),
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE
                            )
                        } catch (_: AtomicMoveNotSupportedException) {
                            Files.move(
                                candidateStage.toPath(),
                                outputFile.toPath(),
                                StandardCopyOption.REPLACE_EXISTING
                            )
                        }
                        stagedFile = null
                        runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                    }
                }
                return outputFile
            } catch (e: CancellationException) {
                runCatching { stagedFile?.takeIf { it.exists() }?.delete() }
                runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                throw e
            } catch (t: Throwable) {
                runCatching { stagedFile?.takeIf { it.exists() }?.delete() }
                runCatching { if (workingOutputFile.exists()) workingOutputFile.delete() }
                throw t
            }
        }

        internal fun sanitizeDisplayName(rawName: String): String {
            val strippedExt = rawName.trim().removeSuffix(".mp4").removeSuffix(".MP4")
            val cleaned = strippedExt
                .replace("..", "_")
                .replace(Regex("[\\x00-\\x1F\\\\/:*?\"<>|\\s]+"), "_")
                .trim('.', '_')
                .take(120)
                .trim('.', '_')
            return cleaned.ifBlank { "Huangguo_${System.currentTimeMillis()}" }
        }
    }
}
