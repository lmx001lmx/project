package com.huangguo.drama.ui.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
fun BackgroundTaskStrip(
    tasks: List<QueueTaskItem>,
    onPause: (String) -> Unit,
    onQueue: () -> Unit,
    onCancelTask: ((String) -> Unit)? = null,
    onOpenProject: ((String) -> Unit)? = null
) {
    val first = tasks.firstOrNull() ?: return
    var expanded by remember { mutableStateOf(false) }
    val firstStatus = first.waitingReason.ifBlank { first.stateLabel }
    val collapsedStatus = if (tasks.size > 1) "$firstStatus · 另有 ${tasks.size - 1} 项" else firstStatus
    Row(
        Modifier.fillMaxWidth().background(HuangguoColors.ObsidianBg).padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(16.dp)).background(HuangguoColors.SuccessSoftBg)
            .clickable(role = Role.Button, onClickLabel = "查看后台任务") { expanded = true }
            .heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(first.title, fontWeight = FontWeight.SemiBold, color = HuangguoColors.RunCardInk,
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
            Text(collapsedStatus, color = HuangguoColors.TextSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
        }
        Text("${first.progressPercent}%", color = HuangguoColors.RunCardInk, fontWeight = FontWeight.Bold)
        Text(if (tasks.size == 1) "详情 ›" else "共 ${tasks.size} 项 ›", color = HuangguoColors.RunCardInk, fontSize = 12.sp)
    }
    if (expanded) StudioBottomSheet(onDismiss = { expanded = false }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("后台任务 · ${tasks.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { expanded = false; onQueue() }) { Text("全部队列") }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(tasks, key = { it.id }) { task ->
                val taskKey = task.workName.ifBlank { task.id }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(task.title, style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(progress = { task.progressPercent / 100f }, modifier = Modifier.fillMaxWidth())
                    Text("${task.progressPercent}% · ${task.waitingReason.ifBlank { task.stateLabel }}",
                        style = MaterialTheme.typography.bodyMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)
                    ) {
                        if (onOpenProject != null && task.projectId.isNotBlank()) {
                            TextButton(
                                modifier = Modifier.testTag("background_task_open_project_${task.id}"),
                                onClick = {
                                    expanded = false
                                    onOpenProject(task.projectId)
                                }
                            ) { Text("打开项目") }
                        }
                        if (onCancelTask != null && task.isRunning) {
                            TextButton(
                                modifier = Modifier.testTag("background_task_cancel_${task.id}"),
                                onClick = {
                                    expanded = false
                                    onCancelTask(taskKey)
                                }
                            ) { Text("取消任务") }
                        }
                        if (task.isRunning) {
                            TextButton(onClick = {
                                expanded = false
                                onPause(taskKey)
                            }) { Text("暂停并保存断点") }
                        }
                    }
                }
            }
        }
    }
}
