package com.huangguo.drama.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

object FrameExtractorHelper {

    suspend fun extractLastFrame(videoFile: File, outputImageFile: File): File? =
        withContext(Dispatchers.IO) {
            if (!videoFile.exists() || !videoFile.isFile || !videoFile.canRead() || videoFile.length() <= 0L) {
                return@withContext null
            }

            val retriever = MediaMetadataRetriever()
            var frameBitmap: Bitmap? = null
            var succeeded = false
            try {
                currentCoroutineContext().ensureActive()
                if (outputImageFile.isDirectory) {
                    return@withContext null
                }
                retriever.setDataSource(videoFile.absolutePath)
                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?: 0L
                val targetTimeUs = (durationMs - 100L).coerceIn(0L, Long.MAX_VALUE / 1000L) * 1000L

                currentCoroutineContext().ensureActive()
                frameBitmap = retriever.getFrameAtTime(
                    targetTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: retriever.getFrameAtTime(
                    targetTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: retriever.getFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )

                val bitmap = frameBitmap?.takeIf { it.width > 0 && it.height > 0 } ?: return@withContext null

                currentCoroutineContext().ensureActive()
                outputImageFile.parentFile?.mkdirs()
                if (outputImageFile.exists() && outputImageFile.isFile) {
                    outputImageFile.delete()
                }

                val compressed = FileOutputStream(outputImageFile).use { out ->
                    val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    out.flush()
                    ok
                }

                if (compressed && outputImageFile.exists() && outputImageFile.length() > 0L) {
                    succeeded = true
                    outputImageFile
                } else {
                    null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                frameBitmap?.let { bmp ->
                    if (!bmp.isRecycled) {
                        bmp.recycle()
                    }
                }
                if (!succeeded) {
                    runCatching {
                        if (outputImageFile.exists() && outputImageFile.isFile) {
                            outputImageFile.delete()
                        }
                    }
                }
                runCatching { retriever.release() }
            }
        }
}
