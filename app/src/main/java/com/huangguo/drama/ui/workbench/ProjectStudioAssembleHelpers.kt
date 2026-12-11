package com.huangguo.drama.ui.workbench

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.BgmMoodPreset
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal const val MAX_BATCH_ARCHIVE_EPISODES: Int = 50

internal data class BatchEpisodeSelectionValidation(
    val isValid: Boolean,
    val validEpisodeIds: List<String>,
    val missingEpisodeIds: List<String> = emptyList(),
    val errorMessage: String? = null
)

/**
 * 解析智能重构图的目标画幅：
 * - 竖屏画幅（如 "9:16"、"3:4"、"PORTRAIT_9_16"）返回 "16:9"；
 * - 横屏或默认画幅（如 "16:9"、"21:9"、"LANDSCAPE_16_9"、空白）返回 "9:16"。
 */
internal fun resolveOppositeReframeAspect(currentAspect: String?): String {
    val normalized = currentAspect
        ?.trim()
        ?.replace(" ", "")
        .orEmpty()
        .lowercase(Locale.US)
    if (normalized.isEmpty()) return VideoAspectRatio.PORTRAIT_9_16.ratio
    val ratioParts = normalized.split(":")
    if (ratioParts.size == 2) {
        val w = ratioParts[0].toDoubleOrNull()
        val h = ratioParts[1].toDoubleOrNull()
        if (w != null && h != null) {
            return if (w > 0.0 && h > 0.0 && h > w) {
                VideoAspectRatio.LANDSCAPE_16_9.ratio
            } else {
                VideoAspectRatio.PORTRAIT_9_16.ratio
            }
        }
    }
    if (normalized == "9:16" ||
        normalized.contains("9:16") ||
        normalized.contains("9x16") ||
        normalized.contains("portrait") ||
        normalized.contains("vertical") ||
        normalized.contains("竖")
    ) {
        return VideoAspectRatio.LANDSCAPE_16_9.ratio
    }
    if (normalized == "16:9" ||
        normalized.contains("16:9") ||
        normalized.contains("21:9") ||
        normalized.contains("landscape") ||
        normalized.contains("horizontal") ||
        normalized.contains("横")
    ) {
        return VideoAspectRatio.PORTRAIT_9_16.ratio
    }
    return VideoAspectRatio.PORTRAIT_9_16.ratio
}

/**
 * 构建多集批量成片与归档导出的安全 ZIP 文件名（UTC 时间戳，过滤路径非法字符）。
 */
internal fun buildBatchArchiveFileName(
    projectTitle: String?,
    episodeCount: Int,
    timestampMillis: Long = System.currentTimeMillis()
): String {
    val safeCount = episodeCount.coerceAtLeast(0)
    val sanitizedTitle = projectTitle
        ?.trim()
        ?.replace(Regex("""[\\/:*?"<>|\r\n\t\s]+"""), "_")
        ?.replace(Regex("""\.{2,}"""), "_")
        ?.replace(Regex("""_+"""), "_")
        ?.trim('_', '.')
        ?.take(40)
        ?.trim('_', '.')
        .orEmpty()
        .ifBlank { "huangguo_drama" }
    val safeTimestamp = timestampMillis.coerceAtLeast(0L)
    val formatter = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    val formattedTime = formatter.format(Date(safeTimestamp))
    return "${sanitizedTitle}_batch_${safeCount}ep_${formattedTime}.zip"
}

/**
 * 校验多集批量成片与归档导出的剧集勾选结果（去重、保序、过滤失效 ID、限制单批上限）。
 */
internal fun validateBatchEpisodeSelection(
    selectedEpisodeIds: List<String>,
    availableEpisodeIds: List<String>,
    maxBatchSize: Int = MAX_BATCH_ARCHIVE_EPISODES
): BatchEpisodeSelectionValidation {
    val availableSet = availableEpisodeIds
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
    if (availableSet.isEmpty()) {
        return BatchEpisodeSelectionValidation(
            isValid = false,
            validEpisodeIds = emptyList(),
            missingEpisodeIds = selectedEpisodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            errorMessage = "当前项目暂无可批量导出的剧集"
        )
    }
    val cleanedSelected = selectedEpisodeIds
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    if (cleanedSelected.isEmpty()) {
        return BatchEpisodeSelectionValidation(
            isValid = false,
            validEpisodeIds = emptyList(),
            missingEpisodeIds = emptyList(),
            errorMessage = "请至少选择 1 集进行批量成片与归档"
        )
    }
    val validIds = cleanedSelected.filter { it in availableSet }
    val missingIds = cleanedSelected.filter { it !in availableSet }
    if (validIds.isEmpty()) {
        return BatchEpisodeSelectionValidation(
            isValid = false,
            validEpisodeIds = emptyList(),
            missingEpisodeIds = missingIds,
            errorMessage = "所选剧集均不存在或已失效，请重新勾选"
        )
    }
    if (maxBatchSize > 0 && validIds.size > maxBatchSize) {
        return BatchEpisodeSelectionValidation(
            isValid = false,
            validEpisodeIds = validIds,
            missingEpisodeIds = missingIds,
            errorMessage = "单次批量归档最多支持 $maxBatchSize 集（当前已选 ${validIds.size} 集）"
        )
    }
    return BatchEpisodeSelectionValidation(
        isValid = true,
        validEpisodeIds = validIds,
        missingEpisodeIds = missingIds,
        errorMessage = null
    )
}

internal fun BgmMoodPreset.uiLabel(): String = when (this) {
    BgmMoodPreset.TENSE_SUSPENSE -> "悬疑紧张"
    BgmMoodPreset.EPIC_REVENGE -> "战神燃向"
    BgmMoodPreset.SWEET_ROMANCE -> "甜宠钢琴"
    BgmMoodPreset.CYBER_PULSE -> "赛博脉冲"
}

internal fun shareFileWithSystem(
    context: Context,
    file: File?,
    mimeType: String,
    chooserTitle: String,
    missingFileMessage: String,
    onStatusMessage: (String) -> Unit
) {
    if (file == null || !file.exists() || file.length() <= 0L) {
        onStatusMessage(missingFileMessage)
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(chooser)
    }.onFailure { err ->
        onStatusMessage("系统分享失败或暂无可用分享目标：${err.message ?: "未知错误"}")
    }
}

internal fun formatQaFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

internal fun resolveShotEffectiveDurationMs(shot: StoryboardShot): Long =
    effectiveShotDurationMs(shot)

internal fun resolveShotStartPositionMs(shots: List<StoryboardShot>, targetShotId: String): Long {
    var cumulativeMs = 0L
    for (shot in shots) {
        if (shot.id == targetShotId) return cumulativeMs
        cumulativeMs += resolveShotEffectiveDurationMs(shot)
    }
    return 0L
}

internal fun resolveShotIdAtPositionMs(
    shots: List<StoryboardShot>,
    positionMs: Long,
    fallbackShotId: String? = null
): String {
    if (shots.isEmpty()) return fallbackShotId.orEmpty()
    val clampedPosMs = positionMs.coerceAtLeast(0L)
    var cumulativeMs = 0L
    for (shot in shots) {
        val nextCumulativeMs = cumulativeMs + resolveShotEffectiveDurationMs(shot)
        if (clampedPosMs < nextCumulativeMs) {
            return shot.id
        }
        cumulativeMs = nextCumulativeMs
    }
    return fallbackShotId?.takeIf { id -> shots.any { it.id == id } } ?: shots.last().id
}
