package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch

internal data class ChapterPromptTarget(val episodeId: String, val ids: Set<String>, val locked: Set<String>)

@Composable
internal fun ChapterImagePromptDialog(
    title: String,
    target: ChapterPromptTarget,
    enabled: Boolean,
    initialPrompt: String = "",
    source: CompiledPromptPreview? = null,
    onApply: SetChapterImagePrompt,
    onDismiss: () -> Unit,
    onSaved: (String?, String) -> Unit
) {
    val original = remember { target }
    val count = original.ids.size - original.locked.size
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf(initialPrompt) }
    var reset by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val canApply = enabled && original == target && count > 0 && (reset || prompt.isNotBlank()) && !saving
    fun applyPrompt() {
        if (!canApply || saving) return
        val value = if (reset) null else prompt
        saving = true
        error = null
        scope.launch {
            try {
                onApply(original.episodeId, original.ids, original.locked, value, source).fold(
                    onSuccess = { affected ->
                        val action = if (value == null) "已恢复各自的自动提示词" else "已应用统一提示词"
                        onSaved(value, "本章 $affected 镜$action")
                        onDismiss()
                    },
                    onFailure = { error = it.message ?: "整章提示词保存失败" }
                )
            } finally { saving = false }
        }
    }
    Dialog(onDismissRequest = { if (!saving) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.imePadding().padding(12.dp).widthIn(max = 580.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp), color = HuangguoColors.SurfaceCard
        ) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("本章 $count 个未锁定分镜（含筛选隐藏的分镜），跳过 ${original.locked.size} 个已锁定分镜。",
                    color = HuangguoColors.TextSecondary, fontSize = 13.sp)
                if (reset) {
                    Text("将清除这些分镜的自定义正向提示词，恢复每镜各自的自动提示词。",
                        color = HuangguoColors.WarningInk, fontSize = 14.sp)
                } else {
                    OutlinedTextField(
                        value = prompt, onValueChange = { prompt = it }, readOnly = saving,
                        label = { Text("最终提示词 · ${prompt.length} 字") },
                        placeholder = { Text("输入要原样发送的完整提示词") },
                        modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10, colors = studioFieldColors()
                    )
                    Text("将完整替换每镜的正向提示词，不再自动拼接分镜描述。",
                        color = HuangguoColors.WarningInk, fontSize = 13.sp)
                }
                Text("保留各镜的模型、参考图、自动补图开关、负向提示词和成图。不会生图或修改剧本。",
                    color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                ChipButton(if (reset) "返回编辑" else "恢复整章自动", false, !saving) {
                    reset = !reset
                    error = null
                }
                val warning = when {
                    original != target -> "分镜或锁定状态已变化，请重新打开。"
                    !enabled -> "本章正在处理或不可编辑，请稍后再试。"
                    else -> error
                }
                if (warning != null) Text(warning, color = HuangguoColors.WarningInk, fontSize = 12.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                    ChipButton("取消", false, !saving, onDismiss)
                    ChipButton(if (saving) "保存中…" else if (reset) "确认恢复" else "应用到整章", true, canApply, ::applyPrompt)
                }
            }
        }
    }
}
