package com.huangguo.drama.media

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File

/** 以实际音轨为准。PCM 按帧数计算，避免每次循环累积毫秒取整误差。 */
internal fun probeTimelineAudioDurationUs(file: File): Long? {
    readPcmWav(file)?.let { wav ->
        return (wav.frameCount * 1_000_000L / wav.sampleRate).takeIf { it > 0L }
    }
    val trackDurationUs = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true &&
                    format.containsKey(MediaFormat.KEY_DURATION)
                ) format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0L } else null
            }
        } finally {
            extractor.release()
        }
    }.getOrNull()
    if (trackDurationUs != null) return trackDurationUs
    return runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it in 1L..(Long.MAX_VALUE / 1000L) }?.times(1000L)
        } finally {
            retriever.release()
        }
    }.getOrNull()
}
