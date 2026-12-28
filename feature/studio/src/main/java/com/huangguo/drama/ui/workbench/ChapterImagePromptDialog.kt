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
import com.huangguo.drama.data.ShotImageMode
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class ChapterPromptTarget(val episodeId: String, val ids: Set<String>, val locked: Set<String>)

@Composable
internal fun ChapterImagePromptDialog(
    title: String,
    target: ChapterPromptTarget,
    targetMode: ShotImageMode,
    loadChapterModes: (suspend (String) -> Result<Map<String, ShotImageMode>>)? = null,
    enabled: Boolean,
    initialPrompt: String = "",
    source: CompiledPromptPreview? = null,
    onApply: SetChapterImagePrompt,
    onDismiss: () -> Unit,
    onSaved: (ShotImageMode, String?, String) -> Unit
) {
    val original = remember { target }
    val editableIds = remember(original) { original.ids - original.locked }
    val scope = rememberCoroutineScope()
    var modeCounts by remember(original, targetMode) { mutableStateOf<Pair<Int, Int>?>(null) }
    var modeLoadError by remember(original, targetMode) { mutableStateOf<String?>(null) }
    LaunchedEffect(original, targetMode, loadChapterModes) {
        if (loadChapterModes == null) return@LaunchedEffect
        try {
            loadChapterModes(original.episodeId).fold(
                onSuccess = { modes ->
                    val matching = editableIds.count { (modes[it] ?: ShotImageMode.TEXT_TO_IMAGE) == targetMode }
                    modeCounts = matching to (editableIds.size - matching)
                    modeLoadError = null
                },
                onFailure = { modeLoadError = it.message ?: "读取分镜模式失败" }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            modeLoadError = e.message ?: "读取分镜模式失败"
        }
    }
    val matchingCount = modeCounts?.first ?: editableIds.size
    val otherModeCount = modeCounts?.second ?: 0
    val otherMode = if (targetMode == ShotImageMode.IMAGE_TO_IMAGE) ShotImageMode.TEXT_TO_IMAGE else ShotImageMode.IMAGE_TO_IMAGE
    var prompt by remember(original, targetMode) { mutableStateOf(initialPrompt) }
    var reset by remember(original, targetMode) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val canApply = enabled && original == target && matchingCount > 0 &&
        (loadChapterModes == null || modeCounts != null) && (reset || prompt.isNotBlank()) && !saving
    fun applyPrompt() {
        if (!canApply || saving) return
        val value = if (reset) null else prompt
        saving = true
        error = null
        scope.launch {
            var succeeded = false
            try {
                onApply(original.episodeId, original.ids, original.locked, value, source, targetMode).fold(
                    onSuccess = { affected ->
                        succeeded = true
                        val action = if (value == null) "已恢复各自的自动${targetMode.label}提示词" else "已应用统一${targetMode.label}提示词"
                        onSaved(targetMode, value, "本章 $affected 个${targetMode.label}分镜$action")
                        onDismiss()
                    },
                    onFailure = { error = it.message ?: "整章${targetMode.label}提示词保存失败" }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "整章${targetMode.label}提示词保存失败"
            } finally {
                if (!succeeded) saving = false
            }
        }
    }
    Dialog(onDismissRequest = { if (!saving) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.imePadding().padding(12.dp).widthIn(max = 580.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp), color = HuangguoColors.SurfaceCard
        ) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                val summary = when {
                    modeLoadError != null -> "未能统计本章${targetMode.label}分镜，请稍后重试。"
                    modeCounts == null && loadChapterModes != null -> "正在统计本章${targetMode.label}分镜…"
                    else -> buildString {
                        append("将作用于本章 $matchingCount 个未锁定的${targetMode.label}分镜（含筛选隐藏的分镜）")
                        if (otherModeCount > 0) append("，跳过 $otherModeCount 个${otherMode.label}分镜")
                        if (original.locked.isNotEmpty()) append("，跳过 ${original.locked.size} 个已锁定分镜")
                        append("。")
                    }
                }
                Text(summary, color = HuangguoColors.TextSecondary, fontSize = 13.sp)
                if (modeCounts != null && matchingCount == 0) {
                    Text(
                        "本章当前没有未锁定的${targetMode.label}分镜。请先在需要批量设置的卡片上切换为「${targetMode.label}」。",
                        color = HuangguoColors.WarningInk, fontSize = 13.sp
                    )
                }
                if (reset) {
                    Text("将清除这些${targetMode.label}分镜的自定义正向提示词，恢复各自编译的自动提示词。",
                        color = HuangguoColors.WarningInk, fontSize = 14.sp)
                } else {
                    OutlinedTextField(
                        value = prompt, onValueChange = { prompt = it }, readOnly = saving,
                        label = { Text("${targetMode.label}最终提示词 · ${prompt.length} 字") },
                        placeholder = { Text("输入要原样发送的完整${targetMode.label}提示词") },
                        modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10, colors = studioFieldColors()
                    )
                    Text("仅替换${targetMode.label}分镜的正向提示词，不会影响${otherMode.label}分镜。",
                        color = HuangguoColors.WarningInk, fontSize = 13.sp)
                }
                Text("保留各镜的模型、参考图、自动补图开关、负向提示词和成图。不会生图或修改剧本。",
                    color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                ChipButton(if (reset) "返回编辑" else "恢复整章${targetMode.label}自动", false, !saving) {
                    reset = !reset
                    error = null
                }
                val warning = when {
                    original != target -> "分镜或锁定状态已变化，请重新打开。"
                    !enabled -> "本章正在处理或不可编辑，请稍后再试。"
                    modeLoadError != null -> modeLoadError
                    else -> error
                }
                if (warning != null) Text(warning, color = HuangguoColors.WarningInk, fontSize = 12.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                    ChipButton("取消", false, !saving, onDismiss)
                    ChipButton(if (saving) "保存中…" else if (reset) "确认恢复" else "应用到${targetMode.label}分镜", true, canApply, ::applyPrompt)
                }
            }
        }
    }
}
