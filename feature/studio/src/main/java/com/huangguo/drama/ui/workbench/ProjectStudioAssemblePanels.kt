package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.QaVerdict
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun AssembleAudioVideoSyncDiagnosticsCard(
    episodeId: String,
    syncIssues: List<AudioVideoSyncIssue>,
    isCalibratingDurations: Boolean,
    onCalibrateShotDurations: (episodeId: String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (syncIssues.isEmpty()) {
            Text(
                text = "音画时长自检通过：所有分镜音画时长匹配良好",
                color = HuangguoColors.EmeraldDone,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "发现 ${syncIssues.size} 个音画时长偏差分镜",
                    color = HuangguoColors.WarningInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                ChipButton(
                    label = if (isCalibratingDurations) "校准中..." else "一键校准时长",
                    selected = true,
                    enabled = !isCalibratingDurations
                ) {
                    onCalibrateShotDurations(episodeId)
                }
            }
            syncIssues.forEach { issue ->
                Text(
                    text = "• 镜 #${issue.shotIndex}：视频 ${issue.videoDurationSec}s / 配音 ${String.format(Locale.US, "%.1f", issue.audioDurationSec)}s（偏差 ${String.format(Locale.US, "%+.1f", issue.deltaSec)}s）",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
        }
    }
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleBgmAndVolumePanel(
    episodeId: String,
    scope: CoroutineScope,
    selectedBgmFile: File?,
    selectedBgmPreset: BgmMoodPreset?,
    bgmVolume: Float,
    isCopyingBgm: Boolean,
    isGeneratingBgm: Boolean,
    onGeneratingBgmChange: (Boolean) -> Unit,
    onBgmSelected: (File, BgmMoodPreset) -> Unit,
    onBgmVolumeChange: (Float) -> Unit,
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File>,
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = if (isGeneratingBgm) "内置情绪 BGM（生成中...）" else "内置情绪 BGM（免版权）",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(BgmMoodPreset.entries, key = { it.name }) { preset ->
                ChipButton(
                    label = preset.uiLabel(),
                    selected = selectedBgmPreset == preset && selectedBgmFile != null,
                    enabled = !isGeneratingBgm && !isCopyingBgm
                ) {
                    if (!isGeneratingBgm) {
                        scope.launch {
                            onGeneratingBgmChange(true)
                            onStatusMessage("正在生成内置情绪 BGM：${preset.uiLabel()}...")
                            try {
                                val res = onGenerateBuiltInBgm(episodeId, preset)
                                res.fold(
                                    onSuccess = { file ->
                                        onUpdateEpisodeBgmPath(episodeId, file.absolutePath)
                                        onBgmSelected(file, preset)
                                        onStatusMessage("已选用内置情绪 BGM：${preset.uiLabel()}（支持人声闪避）")
                                    },
                                    onFailure = { err ->
                                        onStatusMessage("内置情绪 BGM 生成失败：${err.message}")
                                    }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onStatusMessage("生成或保存内置情绪 BGM 失败：${e.message}")
                            } finally {
                                onGeneratingBgmChange(false)
                            }
                        }
                    }
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "BGM音量(人声闪避)",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "静音 0%" to 0.00f,
                "轻柔 15%" to 0.15f,
                "轻柔 20%" to 0.20f,
                "标准 25%" to 0.25f,
                "标准 30%" to 0.30f,
                "浓郁 45%" to 0.45f
            ).forEach { (label, level) ->
                ChipButton(
                    label = label,
                    selected = abs(bgmVolume - level) < 0.01f
                ) { onBgmVolumeChange(level) }
            }
        }
    }
}

@Composable
internal fun AssembleQaReportCard(
    qaReport: EpisodeQaReport
) {
    val qaIsVerified = qaReport.verdict == QaVerdict.PASSED
    val qaIsUnknown = qaReport.verdict == QaVerdict.UNKNOWN
    val qaAccent = when {
        qaIsVerified -> HuangguoColors.EmeraldDone
        qaIsUnknown -> HuangguoColors.TextMuted
        else -> Color(0xFFF59E0B)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceDark)
            .border(
                1.dp,
                qaAccent.copy(alpha = 0.6f),
                RoundedCornerShape(12.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                // 只有已验证通过才显示“质检通过”；无法解析时必须显示“未验证”
                text = when {
                    qaIsVerified -> "质检通过"
                    qaIsUnknown -> "质检未验证"
                    else -> "质检警告"
                },
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(qaAccent)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
            val resText = if (qaReport.width > 0 && qaReport.height > 0) {
                "${qaReport.width}x${qaReport.height}"
            } else {
                "未知分辨率"
            }
            Text(
                text = "时长 ${qaReport.durationMs}ms · $resText · ${formatQaFileSize(qaReport.fileSizeBytes)}",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        Text(
            text = qaReport.summary,
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp
        )
        qaReport.issues.forEach { issue ->
            Text(
                text = "• $issue",
                color = if (qaIsVerified) HuangguoColors.TextMuted else HuangguoColors.WarningInk,
                fontSize = 11.sp
            )
        }
    }
}


@Composable
internal fun MissingVoiceoverDialog(indexes: List<Int>, onDismiss: () -> Unit, onKeepOriginal: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceDark,
        title = { Text("有 ${indexes.size} 个分镜缺少配音", color = HuangguoColors.TextPrimary) },
        text = {
            Text(
                "分镜 ${indexes.joinToString("、", limit = 8, truncated = "…")} 的对白或旁白没有可用配音。" +
                    "继续将保留这些镜头的视频原声；若素材无原声，台词将无声。也可取消并先补配音。",
                color = HuangguoColors.TextSecondary
            )
        },
        confirmButton = {
            TextButton(onClick = onKeepOriginal) { Text("使用原声继续", color = HuangguoColors.MangoGold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = HuangguoColors.TextSecondary) }
        }
    )
}
