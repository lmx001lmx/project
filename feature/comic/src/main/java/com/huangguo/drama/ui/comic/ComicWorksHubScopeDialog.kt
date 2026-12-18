package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.comicReadingOrder
import com.huangguo.drama.ui.theme.HuangguoColors

data class ComicWorksHubPublishScope(
    val chapters: List<ComicChapter>,
    val allPrimaries: Boolean,
    val title: String,
    val scopeLabel: String,
    val scopeNote: String
)

internal fun comicWorksPublishScopeForSingle(chapter: ComicChapter): ComicWorksHubPublishScope =
    ComicWorksHubPublishScope(
        chapters = listOf(chapter),
        allPrimaries = false,
        title = "导出 / 分享本话",
        scopeLabel = "单话",
        scopeNote = "仅包含第 ${chapter.chapterNumber} 话《${chapter.title}》，其他话次不会进入后续发布与导出。"
    )

fun comicWorksPublishScopeForSelected(chapters: List<ComicChapter>): ComicWorksHubPublishScope {
    val ordered = chapters.sortedWith(comicReadingOrder)
    if (ordered.size <= 1) {
        return ordered.firstOrNull()?.let { single ->
            comicWorksPublishScopeForSingle(single).copy(
                title = "导出 / 分享本话",
                scopeNote = "仅包含当前勾选的 1 话（第 ${single.chapterNumber} 话《${single.title}》），其他话次不会进入后续发布与导出。"
            )
        } ?: ComicWorksHubPublishScope(
            chapters = emptyList(),
            allPrimaries = false,
            title = "导出 / 分享",
            scopeLabel = "未选话次",
            scopeNote = "尚未勾选话次。"
        )
    }
    return ComicWorksHubPublishScope(
        chapters = ordered,
        allPrimaries = false,
        title = "合集导出所选话次",
        scopeLabel = "多话合集",
        scopeNote = "仅包含已勾选的 ${ordered.size} 话（按阅读顺序），未勾选的话次不会进入后续合集导出。"
    )
}

fun comicWorksPublishScopeForAllPrimaries(chapters: List<ComicChapter>): ComicWorksHubPublishScope {
    val primaries = chapters.filter { it.isPrimaryEdition }.sortedWith(comicReadingOrder)
    return ComicWorksHubPublishScope(
        chapters = primaries,
        allPrimaries = true,
        title = "发布全书主稿",
        scopeLabel = "全书主稿",
        scopeNote = "每个版本组仅取唯一主稿，共 ${primaries.size} 话；分支与旧版本不会包含；导出前仍会逐项预检。"
    )
}

/**
 * 导出/分享前先说明选择范围：单话、多话合集或全书主稿，列出所选话次与就绪状态。
 */
@Composable
internal fun ComicWorksHubPublishScopeDialog(
    scope: ComicWorksHubPublishScope,
    snapshots: Map<String, ComicWorksChapterSnapshot>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val ordered = remember(scope.chapters) { scope.chapters.sortedWith(comicReadingOrder) }
    val totalPanels = ordered.sumOf { it.panels.size }
    val incomplete = ordered.filter { snapshots[it.id]?.stage != ComicWorksChapterStage.READY }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text(scope.title, color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(scope.scopeNote, color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.InsetSurface)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "选择范围：${scope.scopeLabel} · ${ordered.size} 话 · $totalPanels 格",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (scope.allPrimaries) "范围为全书唯一主稿，不含分支" else "范围仅为当前选定话次，不含未选话次",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.5.sp
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 170.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ordered.forEach { chapter ->
                        val snapshot = snapshots[chapter.id]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "· 第 ${chapter.chapterNumber} 话《${chapter.title}》" +
                                    if (chapter.editionLabel.isNotBlank()) " · ${chapter.editionLabel}" else "",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = snapshot?.let { "${it.stage.label} ${it.readyCount}/${it.totalPanels}" } ?: "—",
                                color = snapshot?.stage?.accent ?: HuangguoColors.TextMuted,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
                if (incomplete.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "其中 ${incomplete.size} 话尚未全部就绪",
                            color = HuangguoColors.WarningInk,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "进入发布与导出中心后会先做发布预检并逐项提示；可继续核对，或返回点「审分镜」补图。",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
                Text(
                    text = "下一步：核对预检后，在发布与导出中心选择格式（PDF / CBZ / 原图包 / 工程包）并导出。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("进入发布中心", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("返回调整", color = HuangguoColors.TextSecondary)
            }
        }
    )
}
