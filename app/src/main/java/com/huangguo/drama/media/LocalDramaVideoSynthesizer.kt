package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

data class KenBurnsFrame(
    val scale: Float,
    val translateX: Float,
    val translateY: Float
)

class LocalDramaVideoSynthesizer {

    suspend fun synthesizeVerticalClip(
        outputFile: File,
        titleLabel: String,
        scenePrompt: String,
        dialogue: String,
        durationSeconds: Int = 5,
        accentColor: Long = 0xFFFFB800,
        secondaryColor: Long = 0xFFEA580C,
        width: Int = UNSET_DIMENSION,
        height: Int = UNSET_DIMENSION,
        fps: Int = 24,
        keyframeLocalPath: String = "",
        cameraMovement: String = "PUSH_IN",
        aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio
    ): File = withContext(Dispatchers.Default) {
        val (resolvedWidth, resolvedHeight) = resolveDimensions(width, height, aspectRatio)
        require(resolvedWidth > 0 && resolvedHeight > 0) { "视频宽高必须为正整数: ${resolvedWidth}x${resolvedHeight}" }
        require(fps > 0) { "帧率必须为正整数: $fps" }

        val safeWidth = (resolvedWidth.coerceAtLeast(16) and 1.inv())
        val safeHeight = (resolvedHeight.coerceAtLeast(16) and 1.inv())
        val safeFps = fps.coerceIn(1, 60)

        val parentDir = outputFile.parentFile
        parentDir?.mkdirs()
        val tempOutputFile = File(parentDir ?: File("."), ".${outputFile.name}.${System.nanoTime()}.tmp.mp4")

        var codec: MediaCodec? = null
        var codecStarted = false
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var bitmap: Bitmap? = null
        var keyframeBitmap: Bitmap? = null
        var completedSuccessfully = false

        try {
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = encoder
            val caps = encoder.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val supportedColors = caps.colorFormats.toSet()

            val useFlexible = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible in supportedColors
            @Suppress("DEPRECATION")
            val useSemiPlanar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar in supportedColors
            @Suppress("DEPRECATION")
            val usePlanar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar in supportedColors
            @Suppress("DEPRECATION")
            val chosenColorFormat = when {
                useSemiPlanar -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                usePlanar -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                useFlexible -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                else -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            }

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, safeWidth, safeHeight).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, chosenColorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, safeFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            val frameBitmap = Bitmap.createBitmap(safeWidth, safeHeight, Bitmap.Config.ARGB_8888)
            bitmap = frameBitmap
            val canvas = Canvas(frameBitmap)
            val argbPixels = IntArray(safeWidth * safeHeight)

            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            codecStarted = true

            // Respect hardware encoder stride and sliceHeight alignment when using raw YUV buffers
            val inputFormat = runCatching { encoder.inputFormat }.getOrNull()
            val stride = inputFormat
                ?.takeIf { it.containsKey(MediaFormat.KEY_STRIDE) }
                ?.getInteger(MediaFormat.KEY_STRIDE)
                ?.coerceAtLeast(safeWidth)
                ?: safeWidth
            val sliceHeight = inputFormat
                ?.takeIf { it.containsKey(MediaFormat.KEY_SLICE_HEIGHT) }
                ?.getInteger(MediaFormat.KEY_SLICE_HEIGHT)
                ?.coerceAtLeast(safeHeight)
                ?: safeHeight
            val yuvBuffer = ByteArray(stride * sliceHeight * 3 / 2)
            var tightYuvBuffer: ByteArray? = null

            val outputMuxer = MediaMuxer(tempOutputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = outputMuxer
            val bufferInfo = MediaCodec.BufferInfo()
            val totalFrames = (durationSeconds.coerceIn(2, 10)) * safeFps
            val frameDurationUs = 1_000_000L / safeFps

            keyframeBitmap = if (keyframeLocalPath.isNotBlank()) {
                decodeSampledKeyframe(keyframeLocalPath, safeWidth, safeHeight)
            } else {
                null
            }

            val painter = DramaticFramePainter(
                width = safeWidth,
                height = safeHeight,
                titleLabel = titleLabel,
                scenePrompt = scenePrompt,
                dialogue = dialogue,
                accentInt = accentColor.toInt(),
                secondaryInt = secondaryColor.toInt(),
                keyframeBitmap = keyframeBitmap,
                cameraMovement = cameraMovement
            )

            for (frameIdx in 0 until totalFrames) {
                currentCoroutineContext().ensureActive()

                val progress = frameIdx.toFloat() / totalFrames.coerceAtLeast(1)
                painter.drawFrame(canvas, progress, frameIdx)
                frameBitmap.getPixels(argbPixels, 0, safeWidth, 0, 0, safeWidth, safeHeight)

                // Retry dequeue while draining output buffers so frames are neither dropped nor deadlocked
                var inputIdx = -1
                var dequeueAttempts = 0
                while (inputIdx < 0 && dequeueAttempts < MAX_DEQUEUE_ATTEMPTS) {
                    currentCoroutineContext().ensureActive()
                    inputIdx = encoder.dequeueInputBuffer(10_000L)
                    if (inputIdx < 0) {
                        drainEncoder(
                            codec = encoder,
                            muxer = outputMuxer,
                            bufferInfo = bufferInfo,
                            endOfStream = false,
                            trackIndexState = { idx, started ->
                                trackIndex = idx
                                muxerStarted = started
                            },
                            currentTrackIndex = trackIndex,
                            isMuxerStarted = muxerStarted
                        )
                    }
                    dequeueAttempts++
                }

                check(inputIdx >= 0) { "本地视频编码输入超时（第 ${frameIdx + 1} 帧）" }
                run {
                    val ptsUs = frameIdx * frameDurationUs
                    if (chosenColorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) {
                        // Do NOT call getInputBuffer() when using getInputImage(), as it invalidates the Image
                        val image = encoder.getInputImage(inputIdx)
                        if (image != null) {
                            try {
                                fillImageFromArgb(argbPixels, safeWidth, safeHeight, image)
                            } finally {
                                runCatching { image.close() }
                            }
                            encoder.queueInputBuffer(inputIdx, 0, safeWidth * safeHeight * 3 / 2, ptsUs, 0)
                        } else {
                            error("本地视频编码器未提供图像输入")
                        }
                    } else {
                        val inputBuf: ByteBuffer? = encoder.getInputBuffer(inputIdx)
                        if (inputBuf != null) {
                            inputBuf.clear()
                            val useAligned = inputBuf.remaining() >= yuvBuffer.size
                            val targetBuf = if (useAligned) {
                                encodeArgbToYuv420(
                                    argb = argbPixels,
                                    width = safeWidth,
                                    height = safeHeight,
                                    stride = stride,
                                    sliceHeight = sliceHeight,
                                    out = yuvBuffer,
                                    semiPlanar = useSemiPlanar
                                )
                                yuvBuffer
                            } else {
                                val tight = tightYuvBuffer ?: ByteArray(safeWidth * safeHeight * 3 / 2).also {
                                    tightYuvBuffer = it
                                }
                                encodeArgbToYuv420(
                                    argb = argbPixels,
                                    width = safeWidth,
                                    height = safeHeight,
                                    stride = safeWidth,
                                    sliceHeight = safeHeight,
                                    out = tight,
                                    semiPlanar = useSemiPlanar
                                )
                                tight
                            }
                            check(inputBuf.remaining() >= targetBuf.size) { "视频编码输入缓冲区不足" }
                            val copyLen = targetBuf.size
                            inputBuf.put(targetBuf, 0, copyLen)
                            encoder.queueInputBuffer(inputIdx, 0, copyLen, ptsUs, 0)
                        } else {
                            error("本地视频编码器未提供输入缓冲区")
                        }
                    }
                }

                drainEncoder(
                    codec = encoder,
                    muxer = outputMuxer,
                    bufferInfo = bufferInfo,
                    endOfStream = false,
                    trackIndexState = { idx, started ->
                        trackIndex = idx
                        muxerStarted = started
                    },
                    currentTrackIndex = trackIndex,
                    isMuxerStarted = muxerStarted
                )
            }

            // Signal EOS cleanly while draining encoder outputs to prevent input/output buffer deadlock
            var eosSent = false
            var eosAttempts = 0
            while (!eosSent && eosAttempts < MAX_EOS_ATTEMPTS) {
                currentCoroutineContext().ensureActive()
                val inputIdx = encoder.dequeueInputBuffer(10_000L)
                if (inputIdx >= 0) {
                    encoder.queueInputBuffer(
                        inputIdx,
                        0,
                        0,
                        totalFrames * frameDurationUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    eosSent = true
                } else {
                    drainEncoder(
                        codec = encoder,
                        muxer = outputMuxer,
                        bufferInfo = bufferInfo,
                        endOfStream = false,
                        trackIndexState = { idx, started ->
                            trackIndex = idx
                            muxerStarted = started
                        },
                        currentTrackIndex = trackIndex,
                        isMuxerStarted = muxerStarted
                    )
                }
                eosAttempts++
            }
            check(eosSent) { "本地视频编码结束信号发送超时" }

            drainEncoder(
                codec = encoder,
                muxer = outputMuxer,
                bufferInfo = bufferInfo,
                endOfStream = true,
                trackIndexState = { idx, started ->
                    trackIndex = idx
                    muxerStarted = started
                },
                currentTrackIndex = trackIndex,
                isMuxerStarted = muxerStarted
            )

            check(muxerStarted) { "本地视频合成失败：编码器未输出有效视频轨" }
            outputMuxer.stop()
            muxerStarted = false
            runCatching { outputMuxer.release() }
            muxer = null
            check(tempOutputFile.exists() && tempOutputFile.length() > 0L) {
                "本地视频合成失败：临时输出文件为空"
            }
            currentCoroutineContext().ensureActive()
            java.nio.file.Files.move(tempOutputFile.toPath(), outputFile.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            completedSuccessfully = true
        } finally {
            bitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            keyframeBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            if (codecStarted) {
                runCatching { codec?.stop() }
            }
            runCatching { codec?.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            if (!completedSuccessfully || tempOutputFile.exists()) {
                runCatching { if (tempOutputFile.exists()) tempOutputFile.delete() }
            }
        }
        outputFile
    }

    internal fun encodeArgbToYuv420(
        argb: IntArray,
        width: Int,
        height: Int,
        stride: Int,
        sliceHeight: Int,
        out: ByteArray,
        semiPlanar: Boolean
    ) {
        val yPlaneSize = stride * sliceHeight
        val uvStride = stride / 2
        val uPlaneSize = uvStride * (sliceHeight / 2)

        for (j in 0 until height) {
            val yRowOffset = j * stride
            val srcRowOffset = j * width
            for (i in 0 until width) {
                val px = argb[srcRowOffset + i]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF

                val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                if (yRowOffset + i < out.size) {
                    out[yRowOffset + i] = y.toByte()
                }

                if ((j and 1) == 0 && (i and 1) == 0) {
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val cj = j / 2
                    val ci = i / 2
                    if (semiPlanar) {
                        val uvPos = yPlaneSize + cj * stride + ci * 2
                        if (uvPos + 1 < out.size) {
                            out[uvPos] = u.toByte()
                            out[uvPos + 1] = v.toByte()
                        }
                    } else {
                        val chromaIdx = cj * uvStride + ci
                        if (yPlaneSize + uPlaneSize + chromaIdx < out.size) {
                            out[yPlaneSize + chromaIdx] = u.toByte()
                            out[yPlaneSize + uPlaneSize + chromaIdx] = v.toByte()
                        }
                    }
                }
            }
        }
    }

    private fun fillImageFromArgb(
        argb: IntArray,
        width: Int,
        height: Int,
        image: android.media.Image
    ) {
        val planes = image.planes
        if (planes.size < 3) return

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        for (j in 0 until height) {
            for (i in 0 until width) {
                val px = argb[j * width + i]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                val yPos = j * yRowStride + i * yPixelStride
                if (yPos in 0 until yLimit) {
                    yBuf.put(yPos, y.toByte())
                }

                if ((j and 1) == 0 && (i and 1) == 0) {
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val cj = j / 2
                    val ci = i / 2
                    val uPos = cj * uRowStride + ci * uPixelStride
                    val vPos = cj * vRowStride + ci * vPixelStride
                    if (uPos in 0 until uLimit) {
                        uBuf.put(uPos, u.toByte())
                    }
                    if (vPos in 0 until vLimit) {
                        vBuf.put(vPos, v.toByte())
                    }
                }
            }
        }
    }

    private fun drainEncoder(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        endOfStream: Boolean,
        trackIndexState: (Int, Boolean) -> Unit,
        currentTrackIndex: Int,
        isMuxerStarted: Boolean
    ) {
        var trackIdx = currentTrackIndex
        var started = isMuxerStarted
        val timeoutUs = if (endOfStream) 10_000L else 0L
        var emptyRetries = 0
        while (true) {
            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                    check(++emptyRetries < MAX_EOS_DRAIN_RETRIES) { "本地视频编码未收到输出结束信号" }
                }

                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    emptyRetries = 0
                    if (!started) {
                        trackIdx = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                        trackIndexState(trackIdx, true)
                    }
                }

                outputIndex >= 0 -> {
                    emptyRetries = 0
                    val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    try {
                        val encodedData = codec.getOutputBuffer(outputIndex)
                        if (bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            check(started && encodedData != null) { "本地视频编码器输出帧不完整" }
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIdx, encodedData, bufferInfo)
                        }
                    } finally {
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                    if (isEos) {
                        break
                    }
                }
            }
        }
    }

    internal fun computeKenBurnsTransform(
        progress: Float,
        cameraMovement: String,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int
    ): KenBurnsFrame {
        val t = progress.coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        val safeSrcW = srcWidth.coerceAtLeast(1).toFloat()
        val safeSrcH = srcHeight.coerceAtLeast(1).toFloat()
        val safeDstW = dstWidth.coerceAtLeast(1).toFloat()
        val safeDstH = dstHeight.coerceAtLeast(1).toFloat()

        val baseScale = max(safeDstW / safeSrcW, safeDstH / safeSrcH)
        val movement = cameraMovement.trim().uppercase()

        val zoomFactor = when (movement) {
            "PUSH_IN" -> 1.0f + 0.16f * smooth
            "PULL_OUT" -> 1.16f - 0.16f * smooth
            "PAN_UP" -> 1.12f
            "ORBIT", "FOLLOW" -> 1.08f + 0.04f * sin(t * Math.PI).toFloat()
            "FIXED" -> 1.0f
            else -> 1.0f
        }

        val scale = baseScale * zoomFactor
        val scaledW = safeSrcW * scale
        val scaledH = safeSrcH * scale
        val centerX = (safeDstW - scaledW) / 2f
        val centerY = (safeDstH - scaledH) / 2f
        val slackX = ((scaledW - safeDstW) / 2f).coerceAtLeast(0f)
        val slackY = ((scaledH - safeDstH) / 2f).coerceAtLeast(0f)

        val (offsetX, offsetY) = when (movement) {
            "PAN_UP" -> 0f to (-slackY + 2f * slackY * smooth)
            "ORBIT" -> (sin(t * Math.PI * 2.0).toFloat() * slackX * 0.7f) to
                (cos(t * Math.PI * 2.0).toFloat() * slackY * 0.4f)
            "FOLLOW" -> (sin(t * Math.PI * 2.0).toFloat() * slackX * 0.85f) to
                (sin(t * Math.PI * 4.0).toFloat() * slackY * 0.35f)
            else -> 0f to 0f
        }

        return KenBurnsFrame(
            scale = scale,
            translateX = centerX + offsetX,
            translateY = centerY + offsetY
        )
    }

    internal fun decodeSampledKeyframe(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        val trimmed = path.trim()
        if (trimmed.isBlank()) return null
        val normalized = if (trimmed.startsWith("file://", ignoreCase = true)) {
            trimmed.removePrefix("file://")
        } else {
            trimmed
        }
        val file = File(normalized)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null

        val targetW = reqWidth.coerceAtLeast(1)
        val targetH = reqHeight.coerceAtLeast(1)

        return runCatching {
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return@runCatching null
            }

            var inSampleSize = 1
            if (boundsOpts.outHeight > targetH || boundsOpts.outWidth > targetW) {
                val halfHeight = boundsOpts.outHeight / 2
                val halfWidth = boundsOpts.outWidth / 2
                while (halfHeight / inSampleSize >= targetH && halfWidth / inSampleSize >= targetW) {
                    inSampleSize *= 2
                }
            }

            val decodeOpts = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                ?.takeIf { it.width > 0 && it.height > 0 }
        }.getOrNull()
    }

    private inner class DramaticFramePainter(
        private val width: Int,
        private val height: Int,
        private val titleLabel: String,
        private val scenePrompt: String,
        private val dialogue: String,
        private val accentInt: Int,
        private val secondaryInt: Int,
        private val keyframeBitmap: Bitmap? = null,
        private val cameraMovement: String = "PUSH_IN"
    ) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val keyframePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val keyframeMatrix = Matrix()
        private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(35, 255, 210, 120)
            strokeWidth = 1.5f
        }
        private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 14, 16, 24)
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(140, 255, 184, 0)
        }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 255, 184, 0)
        }
        private val progressBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 255, 184, 0)
        }
        private val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(18, 16, 12)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        }
        private val promptTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, 235, 240, 250)
            textSize = 24f
        }
        private val subtitleStrokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val subtitleFillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 224, 110)
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
        }
        private val timecodePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 255, 255, 255)
            textSize = 20f
            typeface = Typeface.MONOSPACE
        }

        fun drawFrame(canvas: Canvas, progress: Float, frameIdx: Int) {
            if (keyframeBitmap != null && !keyframeBitmap.isRecycled) {
                canvas.drawColor(Color.BLACK)
                val kb = computeKenBurnsTransform(
                    progress = progress,
                    cameraMovement = cameraMovement,
                    srcWidth = keyframeBitmap.width,
                    srcHeight = keyframeBitmap.height,
                    dstWidth = width,
                    dstHeight = height
                )
                keyframeMatrix.reset()
                keyframeMatrix.postScale(kb.scale, kb.scale)
                keyframeMatrix.postTranslate(kb.translateX, kb.translateY)
                canvas.drawBitmap(keyframeBitmap, keyframeMatrix, keyframePaint)

                vignettePaint.shader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    intArrayOf(
                        Color.argb(120, 8, 10, 16),
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                        Color.argb(185, 8, 10, 16)
                    ),
                    floatArrayOf(0f, 0.22f, 0.68f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vignettePaint)

                strokePaint.color = Color.argb(170, Color.red(accentInt), Color.green(accentInt), Color.blue(accentInt))
                canvas.drawRoundRect(28f, 54f, width - 28f, 122f, 18f, 18f, cardPaint)
                canvas.drawRoundRect(28f, 54f, width - 28f, 122f, 18f, 18f, strokePaint)
                canvas.drawRoundRect(42f, 68f, 194f, 108f, 10f, 10f, badgePaint)
                canvas.drawText("黄果AI剧场", 56f, 96f, badgeTextPaint)
                canvas.drawText(titleLabel.take(18), 210f, 96f, timecodePaint)
            } else {
                val zoom = 1.0f + 0.08f * progress
                val panX = sin(progress * Math.PI * 2).toFloat() * 18f

                bgPaint.shader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(Color.rgb(10, 12, 20), blendDark(secondaryInt), Color.rgb(8, 9, 14)),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

                canvas.save()
                canvas.translate(width / 2f + panX, height * 0.42f)
                canvas.scale(zoom, zoom)

                val cx = cos(progress * 3.14f).toFloat() * 60f
                val cy = sin(progress * 3.14f).toFloat() * 40f
                glowPaint.shader = RadialGradient(
                    cx, cy, (width * 0.65f).coerceAtLeast(1f),
                    intArrayOf(
                        Color.argb(130, Color.red(accentInt), Color.green(accentInt), Color.blue(accentInt)),
                        Color.TRANSPARENT
                    ),
                    null,
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, width * 0.65f, glowPaint)

                for (i in -6..6) {
                    val x = i * 48f
                    canvas.drawLine(x * 0.4f, -height * 0.25f, x * 2.1f, height * 0.45f, gridPaint)
                }
                for (j in 0..8) {
                    val y = -120f + j * 55f
                    canvas.drawLine(-width.toFloat(), y, width.toFloat(), y, gridPaint)
                }

                particlePaint.color = Color.argb(190, 22, 24, 34)
                canvas.drawCircle(0f, -55f, 52f, particlePaint)
                canvas.drawRoundRect(-85f, 6f, 85f, 210f, 44f, 44f, particlePaint)
                strokePaint.color = Color.argb(170, Color.red(accentInt), Color.green(accentInt), Color.blue(accentInt))
                canvas.drawCircle(0f, -55f, 52f, strokePaint)

                for (p in 0 until 14) {
                    val angle = p * 0.75f + progress * 4.2f
                    val px = cos(angle) * (90f + p * 14f)
                    val py = -180f + ((p * 47f + frameIdx * 4f) % 440f)
                    val alpha = (110 + (sin(progress * 6f + p) * 90)).toInt().coerceIn(40, 220)
                    particlePaint.color = Color.argb(alpha, 255, 200, 90)
                    canvas.drawCircle(px, py, (3 + (p % 4)).toFloat(), particlePaint)
                }
                canvas.restore()

                canvas.drawRoundRect(28f, 54f, width - 28f, 122f, 18f, 18f, cardPaint)
                canvas.drawRoundRect(28f, 54f, width - 28f, 122f, 18f, 18f, strokePaint)
                canvas.drawRoundRect(42f, 68f, 194f, 108f, 10f, 10f, badgePaint)
                canvas.drawText("黄果AI剧场", 56f, 96f, badgeTextPaint)
                canvas.drawText(titleLabel.take(18), 210f, 96f, timecodePaint)

                canvas.drawRoundRect(28f, height * 0.59f, width - 28f, height * 0.73f, 20f, 20f, cardPaint)
                val snippet = scenePrompt.take(72)
                val promptLayout = StaticLayout.Builder.obtain(
                    snippet, 0, snippet.length, promptTextPaint, (width - 96).coerceAtLeast(1)
                ).setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(3).build()
                canvas.save()
                canvas.translate(48f, height * 0.61f)
                promptLayout.draw(canvas)
                canvas.restore()
            }

            if (dialogue.isNotBlank()) {
                val cleanSub = dialogue.take(40)
                val subMaxWidth = (width - 64).coerceAtLeast(1)
                val subStroke = StaticLayout.Builder.obtain(
                    cleanSub, 0, cleanSub.length, subtitleStrokePaint, subMaxWidth
                ).setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build()
                val subFill = StaticLayout.Builder.obtain(
                    cleanSub, 0, cleanSub.length, subtitleFillPaint, subMaxWidth
                ).setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build()
                canvas.save()
                canvas.translate(32f, height * 0.78f)
                subStroke.draw(canvas)
                subFill.draw(canvas)
                canvas.restore()
            }

            val barWidth = ((width - 56f).coerceAtLeast(12f)) * progress
            canvas.drawRoundRect(
                28f,
                height - 38f,
                28f + barWidth.coerceAtLeast(12f),
                height - 30f,
                4f,
                4f,
                progressBarPaint
            )
        }

        private fun blendDark(c: Int): Int {
            val r = (Color.red(c) * 0.25f).toInt().coerceIn(0, 255)
            val g = (Color.green(c) * 0.22f).toInt().coerceIn(0, 255)
            val b = (Color.blue(c) * 0.28f).toInt().coerceIn(0, 255)
            return Color.rgb(r, g, b)
        }
    }

    internal fun resolveDimensions(
        width: Int,
        height: Int,
        aspectRatio: String
    ): Pair<Int, Int> {
        val resolvedAspect = VideoAspectRatio.fromRatio(aspectRatio)
        val effectiveWidth = if (width == UNSET_DIMENSION) resolvedAspect.width else width
        val effectiveHeight = if (height == UNSET_DIMENSION) resolvedAspect.height else height
        return effectiveWidth to effectiveHeight
    }

    companion object {
        const val UNSET_DIMENSION = Int.MIN_VALUE
        private const val MAX_DEQUEUE_ATTEMPTS = 50
        private const val MAX_EOS_ATTEMPTS = 100
        private const val MAX_EOS_DRAIN_RETRIES = 100
    }
}
