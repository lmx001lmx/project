package com.huangguo.drama.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
                retriever.setDataSource(videoFile.absolutePath)
                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?: 0L
                val targetTimeUs = (durationMs - 100L).coerceAtLeast(0L) * 1000L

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

                val bitmap = frameBitmap ?: return@withContext null

                outputImageFile.parentFile?.mkdirs()
                if (outputImageFile.exists()) {
                    outputImageFile.delete()
                }

                val compressed = FileOutputStream(outputImageFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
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
                        if (outputImageFile.exists()) {
                            outputImageFile.delete()
                        }
                    }
                }
                runCatching { retriever.release() }
            }
        }
}
