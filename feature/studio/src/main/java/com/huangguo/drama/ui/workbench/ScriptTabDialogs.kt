package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.huangguo.drama.data.ChapterCutRequired
import com.huangguo.drama.data.ChapterMusicRequired

@Composable
internal fun ChapterMusicMergeDialog(
    request: ChapterMusicRequired,
    onDismiss: () -> Unit,
    onMerge: (useNext: Boolean) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择合章后保留的氛围设定") },
        text = {
            Column {
                TextButton(onClick = { onMerge(false) }) { Text("本章：${request.first}") }
                TextButton(onClick = { onMerge(true) }) { Text("下章：${request.second}") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
internal fun BatchSplitDetailsDialog(
    details: String,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("批量拆解未全部完成") },
        text = { Text(details, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } }
    )
}

@Composable
internal fun ChapterCutRequiredDialog(
    request: ChapterCutRequired,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var count by remember(request) { mutableStateOf("") }
    val cut = count.toIntOrNull()?.takeIf { it in 0..request.shots.size }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认分镜切点") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(request.boundary)
                OutlinedTextField(
                    value = count,
                    onValueChange = { count = it },
                    singleLine = true,
                    label = { Text("上章保留的镜头数（0 至 ${request.shots.size}）") }
                )
                if (cut != null) {
                    Text(
                        "上章末镜：${previewCutBoundaryShot(request, cut - 1)}\n" +
                            "下章首镜：${previewCutBoundaryShot(request, cut)}"
                    )
                }
                Text("若单镜跨越正文切点，请取消并先拆分该镜头。")
            }
        },
        confirmButton = {
            TextButton(
                enabled = cut != null,
                onClick = {
                    if (cut != null) onConfirm(cut)
                }
            ) { Text("确认拆章") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
