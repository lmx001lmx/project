package com.huangguo.drama.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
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
        onProgress: (Int) -> Unit = {}
    ): File = withContext(Dispatchers.Main) {
        val validSegments = segments.filter { it.videoFile.exists() && it.videoFile.length() > 0L }
        require(validSegments.isNotEmpty()) { "没有可用的分镜视频文件，请先生成至少一个镜头" }

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) {
            outputFile.delete()
        }

        val audioEditedItems = validSegments.mapNotNull { segment ->
            val audio = segment.audioFile
            if (audio != null && audio.exists() && audio.length() > 0L) {
                EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(audio)))
                    .setRemoveVideo(true)
                    .build()
            } else {
                null
            }
        }
        val hasAudioTrack = audioEditedItems.isNotEmpty()
        val hasSubtitles = burnSubtitles && validSegments.any { it.dialogue.isNotBlank() }

        if (validSegments.size == 1 && !hasAudioTrack && !hasSubtitles) {
            withContext(Dispatchers.IO) {
                validSegments.first().videoFile.copyTo(outputFile, overwrite = true)
            }
            onProgress(100)
            return@withContext outputFile
        }

        val videoEditedItems = validSegments.map { segment ->
            val itemBuilder = EditedMediaItem.Builder(
                MediaItem.fromUri(Uri.fromFile(segment.videoFile))
            )
            if (burnSubtitles && segment.dialogue.isNotBlank()) {
                val subtitleBitmap = renderSubtitleBitmap(segment.dialogue.trim())
                val overlay = BitmapOverlay.createStaticBitmapOverlay(subtitleBitmap)
                val overlayEffect = OverlayEffect(listOf(overlay))
                itemBuilder.setEffects(Effects(emptyList(), listOf(overlayEffect)))
            }
            itemBuilder.build()
        }

        val videoSequence = EditedMediaItemSequence.Builder(videoEditedItems).build()
        val composition = if (hasAudioTrack) {
            val audioSequence = EditedMediaItemSequence.Builder(audioEditedItems).build()
            Composition.Builder(listOf(videoSequence, audioSequence)).build()
        } else {
            Composition.Builder(listOf(videoSequence)).build()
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

    internal fun renderSubtitleBitmap(dialogue: String): Bitmap {
        val canvasWidth = 1080
        val canvasHeight = 1920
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
        val verticalPadding = 26f
        val pillWidth = (maxLineWidth + horizontalPadding * 2f).coerceIn(220f, canvasWidth - 64f)
        val pillHeight = fillLayout.height + verticalPadding * 2f

        val pillLeft = (canvasWidth - pillWidth) / 2f
        val pillBottom = canvasHeight * 0.86f
        val pillTop = pillBottom - pillHeight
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
        val textTranslateY = pillTop + verticalPadding

        canvas.save()
        canvas.translate(textTranslateX, textTranslateY)
        strokeLayout.draw(canvas)
        fillLayout.draw(canvas)
        canvas.restore()

        return bitmap
    }
}
