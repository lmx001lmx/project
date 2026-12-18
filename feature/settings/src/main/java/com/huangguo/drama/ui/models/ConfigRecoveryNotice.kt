package com.huangguo.drama.ui.models

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ConfigRecoveryNotice(message: String, onReset: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(message, color = HuangguoColors.ErrorInk)
        TextButton(onClick = { confirming = true }, enabled = !busy) { Text("重置损坏的模型配置") }
        error?.let { Text(it, color = HuangguoColors.ErrorInk) }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { if (!busy) confirming = false },
        title = { Text("重置损坏的模型配置？") },
        text = { Text("将清除无法读取的配置或 Agent 密钥文件，之后需要重新填写 API Key。可读取的配置和原共享密钥会保留。已有 .hgcfg 备份时，可取消并先尝试恢复。") },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        onReset()
                        confirming = false
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = "重置未完成，请检查存储状态后重试。"
                        confirming = false
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (busy) "正在重置…" else "确认重置") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { confirming = false }) { Text("取消") } }
    )
}
