package com.huangguo.drama.ui.workbench

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.domain.model.ShotTake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val TAKE_PREVIEW_MAX_DIMENSION = 480

suspend fun resolveTakeFileStatusOnIo(videoPath: String): String {
    val trimmed = videoPath.trim()
    return when {
        trimmed.isEmpty() -> "路径为空"
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> "云端视频"
        else -> withContext(Dispatchers.IO) {
            val file = File(trimmed)
            if (file.exists() && file.isFile) "本地就绪" else "本地文件缺失"
        }
    }
}

fun computeDownscaledDimensions(
    width: Int,
    height: Int,
    maxDimension: Int = TAKE_PREVIEW_MAX_DIMENSION
): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxDimension <= 0) return width to height
    val maxSide = maxOf(width, height)
    if (maxSide <= maxDimension) return width to height
    val scale = maxDimension.toFloat() / maxSide.toFloat()
    val targetW = (width * scale).toInt().coerceAtLeast(1)
    val targetH = (height * scale).toInt().coerceAtLeast(1)
    return targetW to targetH
}

internal suspend fun extractTakeFirstFrameBitmap(localVideoPath: String): Bitmap? {
    val trimmed = localVideoPath.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        return null
    }
    return withContext(Dispatchers.IO) {
        val file = File(trimmed)
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return@withContext null
        }
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        TAKE_PREVIEW_MAX_DIMENSION,
                        TAKE_PREVIEW_MAX_DIMENSION
                    ) ?: retriever.getScaledFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        TAKE_PREVIEW_MAX_DIMENSION,
                        TAKE_PREVIEW_MAX_DIMENSION
                    )
                } else {
                    val raw = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L)
                    if (raw != null) {
                        val (targetW, targetH) = computeDownscaledDimensions(
                            width = raw.width,
                            height = raw.height,
                            maxDimension = TAKE_PREVIEW_MAX_DIMENSION
                        )
                        if (targetW < raw.width || targetH < raw.height) {
                            val scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true)
                            if (scaled !== raw) {
                                raw.recycle()
                            }
                            scaled
                        } else {
                            raw
                        }
                    } else {
                        null
                    }
                }
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
    }
}

internal fun TakeCandidateInfo.toShotTake(): ShotTake {
    val trimmed = videoPath.trim()
    val isRemote = trimmed.startsWith("http://") || trimmed.startsWith("https://")
    return ShotTake(
        id = takeId,
        shotId = "",
        projectId = "",
        providerId = providerName,
        modelName = providerName,
        remoteVideoUrl = if (isRemote) trimmed else "",
        localVideoPath = if (isRemote) "" else trimmed,
        isSelected = isCurrentFinal,
        createdAt = createdAtMs
    )
}
