package com.huangguo.drama.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class EpisodeVideoAssembler(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun mergeShotsToEpisodeMp4(
        shotFiles: List<File>,
        outputFile: File,
        onProgress: (Int) -> Unit = {}
    ): File = withContext(Dispatchers.Main) {
        val validFiles = shotFiles.filter { it.exists() && it.isFile && it.canRead() && it.length() > 0L }
        require(validFiles.isNotEmpty()) { "没有可用的分镜视频文件，请先生成至少一个镜头" }

        outputFile.parentFile?.mkdirs()

        if (validFiles.size == 1) {
            val singleSource = validFiles.first()
            val sameFile = runCatching { singleSource.canonicalFile == outputFile.canonicalFile }.getOrDefault(false)
            if (!sameFile) {
                withContext(Dispatchers.IO) {
                    singleSource.copyTo(outputFile, overwrite = true)
                }
            }
            onProgress(100)
            return@withContext outputFile
        }

        val workingOutputFile = File(
            outputFile.parentFile ?: context.cacheDir,
            ".tmp_merge_${System.nanoTime()}_${outputFile.name}"
        )

        val editedItems = validFiles.map { file ->
            EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(file))).build()
        }
        val sequence = EditedMediaItemSequence.Builder(editedItems).build()
        val composition = Composition.Builder(sequence).build()

        val timeoutMs = (validFiles.size * 60_000L).coerceIn(MIN_MERGE_TIMEOUT_MS, MAX_MERGE_TIMEOUT_MS)
        val mergedFile = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<File> { cont ->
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
                        try {
                            check(workingOutputFile.exists() && workingOutputFile.length() > 0L) {
                                "视频拼接输出文件缺失或为空: ${workingOutputFile.absolutePath}"
                            }
                            if (outputFile.exists()) {
                                outputFile.delete()
                            }
                            if (!workingOutputFile.renameTo(outputFile)) {
                                workingOutputFile.copyTo(outputFile, overwrite = true)
                                cleanupWorkingOutput()
                            }
                            onProgress(100)
                            if (cont.isActive) cont.resume(outputFile)
                        } catch (e: CancellationException) {
                            cleanupWorkingOutput()
                            if (cont.isActive) cont.cancel(e)
                            throw e
                        } catch (e: Exception) {
                            cleanupWorkingOutput()
                            if (cont.isActive) cont.resumeWithException(e)
                        }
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
                    .addListener(listener)
                    .build()

                cont.invokeOnCancellation {
                    if (!settled.compareAndSet(false, true)) return@invokeOnCancellation
                    handler.removeCallbacks(progressPoller)
                    val cancelAction = Runnable {
                        runCatching { transformer.removeListener(listener) }
                        runCatching { transformer.cancel() }
                        cleanupWorkingOutput()
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        cancelAction.run()
                    } else {
                        handler.post(cancelAction)
                    }
                }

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

        mergedFile ?: throw IllegalStateException("视频拼接超时（超过 ${timeoutMs / 1000L} 秒）")
    }

    suspend fun saveToPublicMovies(sourceFile: File, displayName: String): String = withContext(Dispatchers.IO) {
        require(sourceFile.exists() && sourceFile.isFile && sourceFile.length() > 0L) {
            "源视频文件不存在或为空: ${sourceFile.absolutePath}"
        }
        val safeBaseName = sanitizeDisplayName(displayName)
        val fileName = "$safeBaseName.mp4"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/HuangguoDrama")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext sourceFile.absolutePath
            try {
                val outStream = resolver.openOutputStream(uri)
                if (outStream == null) {
                    runCatching { resolver.delete(uri, null, null) }
                    return@withContext sourceFile.absolutePath
                }
                outStream.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri.toString()
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        } else {
            val baseMoviesDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                ?: File(context.filesDir, Environment.DIRECTORY_MOVIES)
            val moviesDir = File(baseMoviesDir, "HuangguoDrama")
            moviesDir.mkdirs()
            val dest = File(moviesDir, fileName)
            val sameFile = runCatching { sourceFile.canonicalFile == dest.canonicalFile }.getOrDefault(false)
            if (!sameFile) {
                sourceFile.copyTo(dest, overwrite = true)
            }
            dest.absolutePath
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

    companion object {
        private const val MIN_MERGE_TIMEOUT_MS = 180_000L
        private const val MAX_MERGE_TIMEOUT_MS = 900_000L
    }
}
