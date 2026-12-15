package com.huangguo.drama.ui.workbench

import java.io.File
import java.io.Reader
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot

// 草稿还会进入 rememberSaveable；读取与粘贴共用上限，禁止截断后回填半份时间轴。
const val MAX_ASSEMBLE_SRT_CHARS = 128 * 1024
internal const val SRT_TOO_LARGE = "SRT 超过 $MAX_ASSEMBLE_SRT_CHARS 字符，请按集拆分后导入"
fun readAssembleSrt(reader: Reader): String {
    val text = StringBuilder()
    val buffer = CharArray(4096)
    while (true) {
        val read = reader.read(buffer, 0, minOf(buffer.size, MAX_ASSEMBLE_SRT_CHARS + 1 - text.length))
        if (read == -1) break
        require(read > 0) { "读取 SRT 文件失败" }
        require(text.length + read <= MAX_ASSEMBLE_SRT_CHARS) { SRT_TOO_LARGE }
        text.append(buffer, 0, read)
    }
    return text.toString().removePrefix("\uFEFF")
}

private fun readableClip(path: String): Boolean = File(path).let { it.isFile && it.canRead() && it.length() > 0L }

fun missingVoiceoverIndexes(shots: List<StoryboardShot>): List<Int> = shots.mapNotNull { shot ->
    if ((shot.dialogue.isNotBlank() || shot.narration.isNotBlank()) &&
        (shot.localAudioPath.isBlank() || !readableClip(shot.localAudioPath))
    ) shot.shotIndex else null
}

data class AssembleMediaReadinessSnapshot(
    val readyClipShotIds: Set<String> = emptySet(),
    val audioReadyCount: Int = 0
)

data class AssembleExportArtifactsSnapshot(
    val hasExportedMp4: Boolean = false,
    val hasExportedSrt: Boolean = false,
    val hasCoverPoster: Boolean = false,
    val hasJianyingZip: Boolean = false
)

fun computeAssembleMediaReadiness(
    shots: List<StoryboardShot>,
    fileExists: (String) -> Boolean = ::readableClip
): AssembleMediaReadinessSnapshot {
    val readyIds = LinkedHashSet<String>()
    var audioCount = 0
    for (shot in shots) {
        if (shot.status == ShotStatus.COMPLETED &&
            ((shot.lipSyncedVideoPath.isNotBlank() && fileExists(shot.lipSyncedVideoPath)) ||
                (shot.localVideoPath.isNotBlank() && fileExists(shot.localVideoPath)))
        ) {
            readyIds.add(shot.id)
        }
        if (shot.localAudioPath.isNotBlank() && fileExists(shot.localAudioPath)) {
            audioCount++
        }
    }
    return AssembleMediaReadinessSnapshot(
        readyClipShotIds = readyIds,
        audioReadyCount = audioCount
    )
}

fun computeAssembleExportArtifactsSnapshot(
    exportedVideoPath: String,
    lastExportedSrtFile: File?,
    lastCoverPosterFile: File?,
    lastJianyingZipFile: File?,
    fileNonEmptyExists: (File) -> Boolean = { f -> f.exists() && f.length() > 0L }
): AssembleExportArtifactsSnapshot {
    val exportedMp4 = exportedVideoPath.takeIf { it.isNotBlank() }?.let { File(it) }
    return AssembleExportArtifactsSnapshot(
        hasExportedMp4 = exportedMp4 != null && fileNonEmptyExists(exportedMp4),
        hasExportedSrt = lastExportedSrtFile != null && fileNonEmptyExists(lastExportedSrtFile),
        hasCoverPoster = lastCoverPosterFile != null && fileNonEmptyExists(lastCoverPosterFile),
        hasJianyingZip = lastJianyingZipFile != null && fileNonEmptyExists(lastJianyingZipFile)
    )
}
