package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.media.EpisodeMediaComposer
import com.huangguo.drama.media.EpisodeSubtitleWatermarkRenderer
import com.huangguo.drama.media.speechWindows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PreviewSubtitleOverlay(clip: PreviewClip, positionMs: Long) {
    var cues by remember(clip) { mutableStateOf<List<EpisodeMediaComposer.TimedSubtitleCue>?>(null) }
    LaunchedEffect(clip) {
        cues = withContext(Dispatchers.IO) {
            val windows = speechWindows(clip.audioFile, clip.audioOffsetMs)
            if (windows.isEmpty()) null else EpisodeSubtitleWatermarkRenderer.buildSegmentSubtitleCues(
                clip.narration, clip.dialogue, resolvePreviewClipDurationMs(clip), clip.speakerName, speech = windows)
        }
    }
    cues?.let { timed ->
        val cue = timed.firstOrNull { positionMs >= it.startMs && positionMs < it.endMs } ?: return
        PreviewSubtitleTextOverlay(listOf(cue.speakerName, cue.text).filter(String::isNotBlank).joinToString("："))
        return
    }
    val subtitle = listOf(clip.speakerName.trim(), clip.dialogue.trim(), clip.narration.trim())
        .filter { it.isNotBlank() }
        .joinToString("：")
    PreviewSubtitleTextOverlay(subtitleText = subtitle)
}

@Composable
internal fun PreviewSubtitleTextOverlay(subtitleText: String) {
    val normalized = subtitleText.trim()
    if (normalized.isBlank()) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 16.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        Text(
            text = normalized,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0x99000000))
                .padding(horizontal = 8.dp, vertical = 5.dp)
        )
    }
}
