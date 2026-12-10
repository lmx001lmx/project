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
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object FrameExtractorHelper {

    private val LAST_FRAME_BACKOFF_OFFSETS_MS = longArrayOf(80L, 250L, 500L)

    suspend fun extractLastFrame(videoFile: File, outputImageFile: File): File? =
        withContext(Dispatchers.IO) {
            if (!videoFile.exists() || !videoFile.isFile || !videoFile.canRead() || videoFile.length() <= 0L) {
                return@withContext null
            }

            val retriever = MediaMetadataRetriever()
            var frameBitmap: Bitmap? = null
            val tmpFile = File(outputImageFile.parentFile ?: File("."), "${outputImageFile.name}.tmp")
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
                if (durationMs <= 0L) {
                    return@withContext null
                }

                val candidateTimesUs = LAST_FRAME_BACKOFF_OFFSETS_MS
                    .map { offsetMs -> durationMs - offsetMs }
                    .filter { it > 0L }
                    .distinct()
                    .map { ms -> ms.coerceAtMost(Long.MAX_VALUE / 1000L) * 1000L }

                for (targetTimeUs in candidateTimesUs) {
                    currentCoroutineContext().ensureActive()
                    val decoded = retriever.getFrameAtTime(
                        targetTimeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST
                    ) ?: retriever.getFrameAtTime(
                        targetTimeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )
                    if (decoded != null && decoded.width > 0 && decoded.height > 0) {
                        frameBitmap = decoded
                        break
                    } else {
                        decoded?.let { bmp ->
                            if (!bmp.isRecycled) {
                                bmp.recycle()
                            }
                        }
                    }
                }

                val bitmap = frameBitmap?.takeIf { it.width > 0 && it.height > 0 } ?: return@withContext null

                currentCoroutineContext().ensureActive()
                outputImageFile.parentFile?.mkdirs()
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }

                val compressed = FileOutputStream(tmpFile).use { out ->
                    val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    out.flush()
                    ok
                }

                if (!compressed || !tmpFile.exists() || tmpFile.length() <= 0L) {
                    return@withContext null
                }

                replaceAtomically(tmpFile, outputImageFile)

                if (outputImageFile.exists() && outputImageFile.length() > 0L) {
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
                        if (tmpFile.exists()) {
                            tmpFile.delete()
                        }
                        if (outputImageFile.exists() && outputImageFile.isFile) {
                            outputImageFile.delete()
                        }
                    }
                }
                runCatching { retriever.release() }
            }
        }

    fun extractFrameAtMs(
        videoFile: File,
        timestampMs: Long,
        outputFile: File
    ): Result<File> {
        if (!videoFile.exists() || !videoFile.isFile || videoFile.length() <= 0L) {
            return Result.failure(
                IllegalArgumentException(
                    "Invalid video file for frame extraction: ${videoFile.absolutePath}"
                )
            )
        }
        if (outputFile.isDirectory) {
            return Result.failure(
                IllegalArgumentException(
                    "Output path must be a file, not a directory: ${outputFile.absolutePath}"
                )
            )
        }

        val retriever = MediaMetadataRetriever()
        var frameBitmap: Bitmap? = null
        val tmpFile = File(outputFile.parentFile ?: File("."), "${outputFile.name}.tmp")
        var succeeded = false

        return try {
            retriever.setDataSource(videoFile.absolutePath)

            var clampedMs = timestampMs.coerceAtLeast(0L)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            if (durationMs != null && durationMs >= 0L) {
                val maxMs = maxOf(0L, durationMs - 50L)
                clampedMs = clampedMs.coerceIn(0L, maxMs)
            }
            val targetUs = clampedMs.coerceAtMost(Long.MAX_VALUE / 1000L) * 1000L

            frameBitmap = retriever.getFrameAtTime(
                targetUs,
                MediaMetadataRetriever.OPTION_CLOSEST
            ) ?: retriever.getFrameAtTime(
                targetUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: retriever.getFrameAtTime(0L)

            val bitmap = frameBitmap?.takeIf { it.width > 0 && it.height > 0 }
                ?: return Result.failure(
                    IllegalStateException(
                        "Failed to decode video frame at ${clampedMs}ms from ${videoFile.name}"
                    )
                )

            outputFile.parentFile?.mkdirs()
            if (tmpFile.exists()) {
                tmpFile.delete()
            }

            val compressed = FileOutputStream(tmpFile).use { out ->
                val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
                ok
            }

            if (!compressed || !tmpFile.exists() || tmpFile.length() <= 0L) {
                return Result.failure(
                    IllegalStateException(
                        "Failed to encode extracted frame as PNG: ${outputFile.absolutePath}"
                    )
                )
            }

            replaceAtomically(tmpFile, outputFile)

            if (outputFile.exists() && outputFile.length() > 0L) {
                succeeded = true
                Result.success(outputFile)
            } else {
                Result.failure(
                    IllegalStateException(
                        "Extracted frame output missing after atomic replace: ${outputFile.absolutePath}"
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            frameBitmap?.let { bmp ->
                try {
                    if (!bmp.isRecycled) {
                        bmp.recycle()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            if (!succeeded) {
                try {
                    if (tmpFile.exists()) {
                        tmpFile.delete()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            try {
                retriever.release()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    private fun replaceAtomically(tmpFile: File, targetFile: File) {
        try {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }
}
