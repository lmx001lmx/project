package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.LedgerGroupSummary
import com.huangguo.drama.data.pendingModelCharges
import com.huangguo.drama.data.reconcileModelCharge
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.BudgetReservation
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ActualCostLedgerCard(
    summary: ActualCostLedgerSummary?,
    onRefresh: (suspend () -> ActualCostLedgerSummary)?,
    onExportCsv: (suspend () -> Result<File>)?,
    onClear: (suspend () -> Int)?,
    onNotice: (String) -> Unit,
    repository: DramaRepository? = null
) {
    val scope = rememberCoroutineScope()
    var localSummary by remember(summary) { mutableStateOf(summary) }
    var isBusy by remember { mutableStateOf(false) }
    var isClearing by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val ledgerVersion by BudgetLedgerCoordinator.ledgerChanges.collectAsState()
    if (repository != null) {
        LaunchedEffect(repository, ledgerVersion) {
            if (onRefresh != null) runCatchingCancellable { onRefresh() }
                .onSuccess { localSummary = it }
                .onFailure { onNotice("账本刷新失败：${it.message}") }
        }
    }
    val data = localSummary

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "入账费用（含费率估算）",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (isBusy) "处理中..." else "刷新",
                color = if (isBusy) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                    .clickable(enabled = !isBusy && onRefresh != null) {
                        val refresher = onRefresh ?: return@clickable
                        scope.launch {
                            isBusy = true
                            try {
                                refreshTick++
                                localSummary = refresher()
                                onNotice("账本已刷新")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("账本刷新失败：${e.message ?: "未知错误"}")
                            } finally {
                                isBusy = false
                            }
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }

        if (repository != null) PendingModelCharges(repository, ledgerVersion, refreshTick, onNotice)
        Text("清空仅移除展示和导出明细，月度、项目和批次费用统计会保留。",
            color = HuangguoColors.TextMuted, fontSize = 11.sp)
        if (data == null || data.entryCount == 0) {
            Text(
                text = "暂无入账记录。最终扣费以服务商账单为准。",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LedgerKpiCell(
                    value = formatLedgerCny(data.totalAmountCny),
                    label = "明细合计",
                    accent = HuangguoColors.MangoGold,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.succeededCount}",
                    label = "成功",
                    accent = HuangguoColors.EmeraldDone,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.rejectedCount}",
                    label = "未成功",
                    accent = HuangguoColors.CrimsonHot,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.entryCount}",
                    label = "记录数",
                    accent = HuangguoColors.SkyProcessing,
                    modifier = Modifier.weight(1f)
                )
            }

            if (data.byStage.isNotEmpty()) {
                Text("按阶段", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                data.byStage.forEach { (stage, amount) ->
                    val label = when (stage) {
                        "script" -> "脚本改编"
                        "vision" -> "视觉质检"
                        "image" -> "绘图"
                        "candidate" -> "候选图"
                        "inpaint" -> "局部重绘"
                        "redraw" -> "重绘与修复"
                        "director" -> "导演对话"
                        "llm" -> "语言模型"
                        else -> stage
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label, color = HuangguoColors.TextPrimary, fontSize = 11.sp)
                        Text(formatLedgerCny(amount, decimals = 4), color = HuangguoColors.MangoGold, fontSize = 11.sp)
                    }
                }
            }
            LedgerGroupSection(title = "按项目", groups = data.byProject.take(5))
            LedgerGroupSection(title = "按章节", groups = data.byEpisode.take(5))
            LedgerGroupSection(title = "按引擎", groups = data.byProvider.take(5))

            if (data.recentEntries.isNotEmpty()) {
                Text(
                    text = "最近提交",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
                val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
                data.recentEntries.take(5).forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${fmt.format(Date(entry.timestamp))} · ${entry.providerName.ifBlank { entry.providerId }} · ${entry.outcome}",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = formatLedgerCny(entry.amountCny),
                            color = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    entry.imageRequest?.let { request ->
                        val seed = request.submittedSeed?.let { "提交种子 $it" } ?: "未提交种子"
                        val mask = if (request.nativeMask) " + 蒙版" else ""
                        Text(
                            text = "${entry.modelName} · ${request.size} · 输入 ${request.referenceCount} 张$mask · $seed",
                            color = HuangguoColors.TextSecondary, fontSize = 10.5.sp
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "导出 CSV",
                color = if (isBusy || data == null || data.entryCount == 0) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable(enabled = !isBusy && data != null && data.entryCount > 0 && onExportCsv != null) {
                        val exporter = onExportCsv ?: return@clickable
                        scope.launch {
                            isBusy = true
                            try {
                                val result = exporter()
                                result.fold(
                                    onSuccess = { file -> onNotice("账本已导出：${file.name}") },
                                    onFailure = { err -> onNotice("账本导出失败：${err.message ?: "未知错误"}") }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("账本导出失败：${e.message ?: "未知错误"}")
                            } finally {
                                isBusy = false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
            Text(
                text = if (isClearing) "清空中..." else "清空明细",
                color = if (isClearing || data == null || data.entryCount == 0) HuangguoColors.TextMuted else HuangguoColors.CrimsonHot,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.ErrorSoftBg)
                    .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable(enabled = !isClearing && data != null && data.entryCount > 0 && onClear != null) {
                        val clearer = onClear ?: return@clickable
                        scope.launch {
                            isClearing = true
                            try {
                                val removed = clearer()
                                localSummary = ActualCostLedgerSummary.EMPTY
                                onNotice("已移除 $removed 条明细，累计费用已保留")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("清空账本失败：${e.message ?: "未知错误"}")
                            } finally {
                                isClearing = false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun PendingModelCharges(
    repository: DramaRepository, version: Long, refreshTick: Int, onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var charges by remember(repository) { mutableStateOf(emptyList<BudgetReservation>()) }
    var selected by remember(repository) { mutableStateOf<Pair<BudgetReservation, Boolean>?>(null) }
    var saving by remember(repository) { mutableStateOf(false) }
    var loadError by remember(repository) { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, version, refreshTick) {
        runCatchingCancellable { repository.pendingModelCharges() }
            .onSuccess { charges = it; loadError = null }
            .onFailure { charges = emptyList(); loadError = "待核销记录读取失败：${it.message}" }
    }
    loadError?.let { Text(it, color = HuangguoColors.ErrorInk, fontSize = 12.sp) }
    if (charges.isNotEmpty()) {
        var visibleCount by remember(repository) { mutableIntStateOf(10) }
        Text("待核销的模型请求（${charges.size}）· 请先查验服务商账单", color = HuangguoColors.WarningInk, fontSize = 12.sp)
        val date = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
        charges.take(visibleCount).forEach { item ->
            Text("${item.label} · 预估 ¥${item.amountCny}\n${date.format(Date(item.createdAtMs))} · 项目 ${item.projectId}\n请求 ${item.id}",
                color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            if (item.videoShotId.isNotBlank()) {
                Text("分镜 ${item.videoShotId} · " + if (item.acceptedTaskId.isBlank()) "无任务 ID，待查接单状态"
                    else "已接单 ${item.acceptedTaskId}，请在供应商侧核对原任务", fontSize = 12.sp)
            }
            Row {
                TextButton(enabled = !saving, onClick = { selected = item to true }) {
                    Text(if (item.videoShotId.isNotBlank()) "已扣费 / 记录原任务" else "已扣费")
                }
                if (item.acceptedTaskId.isBlank()) {
                    TextButton(enabled = !saving, onClick = { selected = item to false }) {
                        Text(if (item.videoShotId.isNotBlank()) "未接单且未扣费" else "未扣费")
                    }
                }
            }
        }
        if (visibleCount < charges.size) {
            TextButton(onClick = { visibleCount += 10 }) { Text("查看更多待核销请求（剩余 ${charges.size - visibleCount} 条）") }
        }
    }
    selected?.let { (item, charged) ->
        val video = item.videoShotId.isNotBlank()
        var taskId by remember(item.id, charged) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { if (!saving) selected = null },
            title = { Text(if (charged) "按预估金额补记费用？" else if (video) "确认服务商未接单且未扣费？" else "确认服务商未扣费？") },
            text = {
                val action = if (charged) "将按预估金额补账，不会再次调用模型。" else "确认后可重新提交该请求，本次不记费用。"
                Column {
                    Text("${item.label} · ¥${item.amountCny}\n请求 ${item.id}\n$action")
                    if (video && charged && item.videoProviderId.isNotBlank()) {
                        Text("旧版音视频请求仅保留账单核销。可填写供应商确认的原任务 ID，用于记录凭据。")
                        OutlinedTextField(value = taskId, onValueChange = { taskId = it }, enabled = !saving,
                            singleLine = true, label = { Text("原任务 ID（可选）") },
                            placeholder = { Text(item.acceptedTaskId) })
                    }
                }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { selected = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    scope.launch {
                        try {
                            runCatchingCancellable { repository.reconcileModelCharge(item.id, charged, taskId).getOrThrow() }
                                .onSuccess { onNotice("已核销该笔请求") }
                                .onFailure { onNotice("核销失败：${it.message}") }
                        } finally {
                            saving = false
                            selected = null
                        }
                    }
                }) { Text("确认核销") }
            }
        )
    }
}

@Composable
private fun LedgerKpiCell(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(label, color = HuangguoColors.TextSecondary, fontSize = 10.sp)
    }
}

@Composable
private fun LedgerGroupSection(title: String, groups: List<LedgerGroupSummary>) {
    if (groups.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            color = HuangguoColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        groups.forEach { group ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = group.label,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${group.succeededCount}笔 · ${formatLedgerCny(group.amountCny)}",
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

private fun formatLedgerCny(amount: Double, decimals: Int = 2): String =
    if (amount.isFinite()) String.format(Locale.US, "¥%.${decimals}f", amount) else "—"
