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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class EpisodeVideoAssembler(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun mergeShotsToEpisodeMp4(
        shotFiles: List<File>,
        outputFile: File,
        onProgress: (Int) -> Unit = {}
    ): File = withContext(Dispatchers.Main) {
        val validFiles = shotFiles.filter { it.exists() && it.length() > 0L }
        require(validFiles.isNotEmpty()) { "没有可用的分镜视频文件，请先生成至少一个镜头" }

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        if (validFiles.size == 1) {
            withContext(Dispatchers.IO) {
                validFiles.first().copyTo(outputFile, overwrite = true)
            }
            onProgress(100)
            return@withContext outputFile
        }

        val editedItems = validFiles.map { file ->
            EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(file))).build()
        }
        val sequence = EditedMediaItemSequence.Builder(editedItems).build()
        val composition = Composition.Builder(sequence).build()

        suspendCancellableCoroutine<File> { cont ->
            val handler = Handler(Looper.getMainLooper())
            val progressHolder = ProgressHolder()
            lateinit var transformer: Transformer

            val progressPoller = object : Runnable {
                override fun run() {
                    if (!cont.isActive) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(progressHolder.progress.coerceIn(5, 99))
                    }
                    handler.postDelayed(this, 250L)
                }
            }

            transformer = Transformer.Builder(context)
                .setLooper(Looper.getMainLooper())
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        handler.removeCallbacks(progressPoller)
                        onProgress(100)
                        if (cont.isActive) cont.resume(outputFile)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        handler.removeCallbacks(progressPoller)
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()

            cont.invokeOnCancellation {
                handler.removeCallbacks(progressPoller)
                transformer.cancel()
            }

            transformer.start(composition, outputFile.absolutePath)
            handler.postDelayed(progressPoller, 200L)
        }
    }

    suspend fun saveToPublicMovies(sourceFile: File, displayName: String): String = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$displayName.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/HuangguoDrama")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext sourceFile.absolutePath
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri.toString()
        } else {
            val moviesDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "HuangguoDrama")
            moviesDir.mkdirs()
            val dest = File(moviesDir, "$displayName.mp4")
            sourceFile.copyTo(dest, overwrite = true)
            dest.absolutePath
        }
    }
}
