package com.huangguo.drama.ui.workbench

import android.media.MediaPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 分镜配音试听控制器：负责 MediaPlayer 生命周期、异步准备与防抖代次。
 */
internal class StoryboardShotAudioPlaybackController(
    private val scope: CoroutineScope
) {
    var playingAudioShotId by mutableStateOf<String?>(null)
        private set
    private var shotAudioPlayer by mutableStateOf<MediaPlayer?>(null)
    private var audioPlaybackGeneration by mutableLongStateOf(0L)

    fun stop() {
        val existing = shotAudioPlayer
        shotAudioPlayer = null
        playingAudioShotId = null
        if (existing != null) {
            runCatching { existing.setOnPreparedListener(null) }
            runCatching { existing.setOnCompletionListener(null) }
            runCatching { existing.setOnErrorListener(null) }
            runCatching {
                if (existing.isPlaying) {
                    existing.stop()
                }
            }
            runCatching { existing.reset() }
            runCatching { existing.release() }
        }
    }

    fun toggle(shot: StoryboardShot, onStatusMessage: (String) -> Unit) {
        if (playingAudioShotId == shot.id) {
            audioPlaybackGeneration++
            stop()
            return
        }
        val requestGen = ++audioPlaybackGeneration
        stop()
        val audioPath = shot.localAudioPath
        scope.launch {
            val audioFile = withContext(Dispatchers.IO) {
                audioPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isFile }
            }
            if (audioPlaybackGeneration != requestGen) return@launch
            if (audioFile == null) {
                val displayName = audioPath.substringAfterLast('/').ifBlank { "未知文件" }
                onStatusMessage("配音文件不存在：$displayName")
                return@launch
            }
            var createdPlayer: MediaPlayer? = null
            try {
                val player = MediaPlayer()
                createdPlayer = player
                shotAudioPlayer = player
                playingAudioShotId = shot.id
                player.setDataSource(audioFile.absolutePath)
                player.setOnPreparedListener { mp ->
                    if (shotAudioPlayer !== mp || audioPlaybackGeneration != requestGen) {
                        runCatching { mp.release() }
                        return@setOnPreparedListener
                    }
                    runCatching { mp.start() }.onFailure { err ->
                        runCatching { mp.release() }
                        if (shotAudioPlayer === mp) {
                            shotAudioPlayer = null
                            playingAudioShotId = null
                        }
                        onStatusMessage("播放配音失败：${err.message ?: "未知错误"}")
                    }
                }
                player.setOnCompletionListener { mp ->
                    if (shotAudioPlayer !== mp || audioPlaybackGeneration != requestGen) {
                        runCatching { mp.release() }
                        return@setOnCompletionListener
                    }
                    runCatching { mp.release() }
                    shotAudioPlayer = null
                    playingAudioShotId = null
                }
                player.setOnErrorListener { mp, what, extra ->
                    if (shotAudioPlayer !== mp || audioPlaybackGeneration != requestGen) {
                        runCatching { mp.release() }
                        return@setOnErrorListener true
                    }
                    runCatching { mp.release() }
                    shotAudioPlayer = null
                    playingAudioShotId = null
                    onStatusMessage("播放配音失败（错误码：$what/$extra）")
                    true
                }
                player.prepareAsync()
            } catch (e: CancellationException) {
                runCatching { createdPlayer?.release() }
                if (shotAudioPlayer === createdPlayer) {
                    shotAudioPlayer = null
                    playingAudioShotId = null
                }
                throw e
            } catch (err: Exception) {
                runCatching { createdPlayer?.release() }
                if (shotAudioPlayer === createdPlayer) {
                    shotAudioPlayer = null
                    playingAudioShotId = null
                }
                onStatusMessage("播放配音失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun dispose() {
        audioPlaybackGeneration++
        stop()
    }
}
