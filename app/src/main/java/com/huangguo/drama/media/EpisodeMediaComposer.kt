package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ShotRenderSegment(
    val videoFile: File,
    val audioFile: File? = null,
    val dialogue: String = "",
    val durationMs: Long = 5000L
)

class EpisodeMediaComposer(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun composeEpisode(
        segments: List<ShotRenderSegment>,
        outputFile: File,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        onProgress: (Int) -> Unit = {}
    ): File = withContext(Dispatchers.Main) {
        val validSegments = segments.filter { it.videoFile.exists() && it.videoFile.length() > 0L }
        require(validSegments.isNotEmpty()) { "没有可用的分镜视频文件，请先生成至少一个镜头" }

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) {
            outputFile.delete()
        }

        val hasAudioTrack = validSegments.any { seg ->
            val audio = seg.audioFile
            audio != null && audio.exists() && audio.length() > 0L
        }
        val hasSubtitles = burnSubtitles && validSegments.any { it.dialogue.isNotBlank() }
        val hasBgmTrack = bgmFile != null && bgmFile.exists() && bgmFile.length() > 0L

        if (validSegments.size == 1 && !hasAudioTrack && !hasSubtitles && !hasBgmTrack) {
            withContext(Dispatchers.IO) {
                validSegments.first().videoFile.copyTo(outputFile, overwrite = true)
            }
            onProgress(100)
            return@withContext outputFile
        }

        val generatedGapFiles = mutableListOf<File>()

        val (segmentDurationsMs, audioEditedItems) = withContext(Dispatchers.IO) {
            val durations = validSegments.map { segment ->
                readMediaDurationMs(
                    file = segment.videoFile,
                    fallbackMs = segment.durationMs.coerceAtLeast(1000L)
                )
            }

            val audioItems = mutableListOf<EditedMediaItem>()
            if (hasAudioTrack) {
                val gapDir = File(context.cacheDir, "composer_gaps").apply { mkdirs() }
                validSegments.forEachIndexed { index, segment ->
                    val videoDurMs = durations[index]
                    val audio = segment.audioFile
                    if (audio != null && audio.exists() && audio.length() > 0L) {
                        val audioDurMs = readMediaDurationMs(audio, fallbackMs = videoDurMs)
                        val audioMediaItem = if (audioDurMs > videoDurMs) {
                            MediaItem.Builder()
                                .setUri(Uri.fromFile(audio))
                                .setClippingConfiguration(
                                    MediaItem.ClippingConfiguration.Builder()
                                        .setEndPositionMs(videoDurMs)
                                        .build()
                                )
                                .build()
                        } else {
                            MediaItem.fromUri(Uri.fromFile(audio))
                        }
                        audioItems += EditedMediaItem.Builder(audioMediaItem)
                            .setRemoveVideo(true)
                            .build()

                        if (videoDurMs > audioDurMs + 80L) {
                            val gapMs = videoDurMs - audioDurMs
                            val gapFile = File(gapDir, "gap_${index}_tail_${System.nanoTime()}.wav")
                            writeSilenceWav(gapFile, gapMs)
                            generatedGapFiles += gapFile
                            audioItems += EditedMediaItem.Builder(
                                MediaItem.fromUri(Uri.fromFile(gapFile))
                            )
                                .setRemoveVideo(true)
                                .build()
                        }
                    } else {
                        val gapFile = File(gapDir, "gap_${index}_full_${System.nanoTime()}.wav")
                        writeSilenceWav(gapFile, videoDurMs)
                        generatedGapFiles += gapFile
                        audioItems += EditedMediaItem.Builder(
                            MediaItem.fromUri(Uri.fromFile(gapFile))
                        )
                            .setRemoveVideo(true)
                            .build()
                    }
                }
            }
            durations to audioItems
        }

        val totalVideoDurationMs = segmentDurationsMs.sum().coerceAtLeast(1000L)

        val subtitleOverlaySettings = StaticOverlaySettings.Builder()
            .setOverlayFrameAnchor(0f, -1f)
            .setBackgroundFrameAnchor(0f, -0.78f)
            .build()

        val videoEditedItems = validSegments.map { segment ->
            val itemBuilder = EditedMediaItem.Builder(
                MediaItem.fromUri(Uri.fromFile(segment.videoFile))
            )
            if (hasAudioTrack) {
                itemBuilder.setRemoveAudio(true)
            }
            if (burnSubtitles && segment.dialogue.isNotBlank()) {
                val subtitleBitmap = renderSubtitleBitmap(segment.dialogue.trim())
                val overlay = BitmapOverlay.createStaticBitmapOverlay(
                    subtitleBitmap,
                    subtitleOverlaySettings
                )
                val overlayEffect = OverlayEffect(listOf(overlay))
                itemBuilder.setEffects(Effects(emptyList(), listOf(overlayEffect)))
            }
            itemBuilder.build()
        }

        val sequences = mutableListOf<EditedMediaItemSequence>()
        sequences += EditedMediaItemSequence.Builder(videoEditedItems).build()

        if (hasAudioTrack) {
            sequences += EditedMediaItemSequence.Builder(audioEditedItems).build()
        }

        if (hasBgmTrack) {
            val bgmMediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(bgmFile!!))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setEndPositionMs(totalVideoDurationMs)
                        .build()
                )
                .build()
            val bgmEditedItem = EditedMediaItem.Builder(bgmMediaItem)
                .setRemoveVideo(true)
                .build()
            sequences += EditedMediaItemSequence.Builder(listOf(bgmEditedItem)).build()
        }

        val composition = Composition.Builder(sequences).build()

        val cleanupGaps = {
            generatedGapFiles.forEach { file -> runCatching { file.delete() } }
        }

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
                        cleanupGaps()
                        onProgress(100)
                        if (cont.isActive) cont.resume(outputFile)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        handler.removeCallbacks(progressPoller)
                        cleanupGaps()
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()

            cont.invokeOnCancellation {
                handler.removeCallbacks(progressPoller)
                transformer.cancel()
                cleanupGaps()
            }

            transformer.start(composition, outputFile.absolutePath)
            handler.postDelayed(progressPoller, 200L)
        }
    }

    private fun readMediaDurationMs(file: File, fallbackMs: Long): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val raw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            raw?.toLongOrNull()?.takeIf { it > 0L } ?: fallbackMs
        } catch (_: Exception) {
            fallbackMs
        } finally {
            runCatching { retriever.release() }
        }
    }

    internal fun writeSilenceWav(file: File, durationMs: Long) {
        val sampleRate = 16000
        val channels = 1
        val bitsPerSample = 16
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val safeDurationMs = durationMs.coerceAtLeast(1L)
        val numSamples = ((sampleRate.toLong() * safeDurationMs) / 1000L).coerceAtLeast(1L)
        val dataSize = (numSamples * blockAlign).toInt()
        val riffChunkSize = 36 + dataSize

        file.parentFile?.mkdirs()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk1 size
            putShort(1) // AudioFormat = 1 (PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        FileOutputStream(file).use { out ->
            out.write(header)
            val zeros = ByteArray(4096)
            var remaining = dataSize
            while (remaining > 0) {
                val toWrite = minOf(remaining, zeros.size)
                out.write(zeros, 0, toWrite)
                remaining -= toWrite
            }
        }
    }

    internal fun renderSubtitleBitmap(dialogue: String): Bitmap {
        val canvasWidth = 1080
        val canvasHeight = 260
        val bitmap = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)

        val text = dialogue.trim().ifEmpty { " " }
        val maxTextWidth = (canvasWidth * 0.82f).toInt()

        val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFD54F")
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSubpixelText = true
        }

        val strokePaint = TextPaint(fillPaint).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#141210")
        }

        val fillLayout = StaticLayout.Builder
            .obtain(text, 0, text.length, fillPaint, maxTextWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(10f, 1.0f)
            .setIncludePad(false)
            .setMaxLines(3)
            .build()

        val strokeLayout = StaticLayout.Builder
            .obtain(text, 0, text.length, strokePaint, maxTextWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(10f, 1.0f)
            .setIncludePad(false)
            .setMaxLines(3)
            .build()

        var maxLineWidth = 0f
        for (i in 0 until fillLayout.lineCount) {
            maxLineWidth = maxOf(maxLineWidth, fillLayout.getLineWidth(i))
        }

        val horizontalPadding = 44f
        val verticalPadding = 22f
        val pillWidth = (maxLineWidth + horizontalPadding * 2f).coerceIn(220f, canvasWidth - 64f)
        val pillHeight = (fillLayout.height + verticalPadding * 2f).coerceAtMost(canvasHeight - 16f)

        val pillLeft = (canvasWidth - pillWidth) / 2f
        val pillBottom = canvasHeight - 8f
        val pillTop = (pillBottom - pillHeight).coerceAtLeast(8f)
        val pillRect = RectF(pillLeft, pillTop, pillLeft + pillWidth, pillBottom)
        val cornerRadius = (pillHeight / 2f).coerceAtMost(44f)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 16, 16, 20)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 255, 184, 0)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }

        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgPaint)
        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, borderPaint)

        val textTranslateX = (canvasWidth - maxTextWidth) / 2f
        val textTranslateY = pillTop + ((pillBottom - pillTop) - fillLayout.height) / 2f

        canvas.save()
        canvas.translate(textTranslateX, textTranslateY)
        strokeLayout.draw(canvas)
        fillLayout.draw(canvas)
        canvas.restore()

        return bitmap
    }
}
