package com.huangguo.drama.ui.workbench

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun ShotImageEditorDialog(
    preview: CompiledPromptPreview,
    readOnly: Boolean,
    hasKeyframe: Boolean,
    onSave: (suspend (CompiledPromptPreview, ShotImageSettings) -> Result<Unit>)?,
    chapter: ChapterPromptTarget,
    chapterIdle: Boolean,
    onSetChapterPrompt: SetChapterImagePrompt?,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
    onSaved: (generate: Boolean) -> Unit
) {
    val shot = preview.shot
    val scope = rememberCoroutineScope()
    var saved by remember(preview) { mutableStateOf(preview.settings) }
    var showChapterPrompt by remember(preview) { mutableStateOf(false) }
    var chapterMessage by remember(preview) { mutableStateOf<String?>(null) }
    var draft by remember(preview) { mutableStateOf(preview.settings) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var discard by remember { mutableStateOf(false) }
    val enabled = !readOnly && onSave != null && !saving
    val prompt = draft.prompt ?: preview.automaticPrompt
    val negative = draft.negativePrompt ?: preview.automaticNegativePrompt
    val limit = preview.referenceLimit
    val refs = draft.references
    val canSave = enabled && prompt.isNotBlank() && refs.size <= limit
    val automaticCount = if (draft.includeAutomatic) minOf(preview.automaticReferenceCount, (limit - refs.size).coerceAtLeast(0)) else 0
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (enabled && uris.isNotEmpty()) {
            val selected = (refs + uris.map { it.toString() }).distinct()
            if (selected.size > limit) error = "本镜最多 $limit 张，还能添加 ${limit - refs.size} 张，请重新选择"
            else {
                draft = draft.copy(references = selected)
                error = null
            }
        }
    }
    fun dismiss() {
        if (saving) return
        if (draft == saved) onDismiss() else discard = true
    }
    fun save(generate: Boolean) {
        if (!canSave || saving) return
        saving = true
        error = null
        scope.launch {
            try {
                onSave(preview.copy(settings = saved), draft).fold(
                    onSuccess = { onSaved(generate) },
                    onFailure = { error = it.message ?: "本镜设置保存失败" }
                )
            } finally { saving = false }
        }
    }
    Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.imePadding().padding(12.dp).widthIn(max = 580.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp), color = HuangguoColors.SurfaceCard
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("镜 #${shot.shotIndex} · 图生图", Modifier.weight(1f), color = HuangguoColors.TextPrimary,
                        fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    ChipButton("复制提示词", false) {
                        onCopy(if (preview.separateNegative && negative.isNotBlank()) "$prompt\n\nNegative: $negative" else prompt)
                    }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("绘图模型 · ${preview.modelName.ifBlank { preview.providerType.displayName }}",
                        color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    if (refs.size > limit) Text("超出本镜上限，请移除 ${refs.size - limit} 张参考图或切换模型。",
                        color = HuangguoColors.ErrorInk, fontSize = 12.sp)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (limit > 0) {
                            FilledTonalIconButton(onClick = { picker.launch("image/*") },
                                enabled = enabled && refs.size < limit, modifier = Modifier.size(54.dp)) {
                                Icon(Icons.Rounded.Add, contentDescription = "从相册添加参考图")
                            }
                        }
                        refs.forEachIndexed { index, source ->
                            Box(Modifier.size(88.dp).clip(RoundedCornerShape(12.dp)).background(HuangguoColors.InsetSurface)) {
                                AsyncImage(
                                    model = if (source.startsWith("content://")) Uri.parse(source) else File(source.removePrefix("file://")),
                                    contentDescription = "参考图 ${index + 1}", contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Text("图 ${index + 1}", Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .65f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 11.sp, color = Color.White)
                                if (enabled) IconButton(onClick = {
                                    draft = draft.copy(references = refs - source)
                                    error = null
                                }, modifier = Modifier.align(Alignment.TopEnd).size(36.dp).background(Color.Black.copy(alpha = .7f), CircleShape)) {
                                    Icon(Icons.Rounded.Close, "移除参考图 ${index + 1}", tint = Color.White, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        if (hasKeyframe && limit > 0) ChipButton("用当前成图", false,
                            enabled && refs.size < limit && shot.keyframeLocalPath !in refs) {
                            draft = draft.copy(references = refs + shot.keyframeLocalPath)
                            error = null
                        }
                    }
                    if (limit > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("自动补充角色、场景和画风图", Modifier.weight(1f), fontSize = 13.sp, color = HuangguoColors.TextPrimary)
                            Switch(checked = draft.includeAutomatic, enabled = enabled,
                                onCheckedChange = { draft = draft.copy(includeAutomatic = it) })
                        }
                        val transfer = if (preview.directUpload) "直传模型" else "本地图将先上传图床"
                        Text("手选 ${refs.size} 张优先，自动 $automaticCount 张，上限 $limit 张 · $transfer。可在提示词中按图号说明用途。",
                            fontSize = 12.sp, color = HuangguoColors.TextMuted)
                    } else Text("当前模型参考图上限为 0，可在绘图模型设置中调整。", fontSize = 12.sp, color = HuangguoColors.WarningInk)
                    OutlinedTextField(
                        value = prompt, onValueChange = { draft = draft.copy(prompt = it.takeUnless { text -> text == preview.automaticPrompt }) },
                        label = { Text("最终提示词 · ${prompt.length} 字") }, modifier = Modifier.fillMaxWidth(),
                        readOnly = !enabled, minLines = 5, maxLines = 12, isError = prompt.isBlank(), colors = studioFieldColors()
                    )
                    if (preview.separateNegative) OutlinedTextField(
                        value = negative, onValueChange = { draft = draft.copy(negativePrompt = it.takeUnless { text -> text == preview.automaticNegativePrompt }) },
                        label = { Text("负向提示词（可留空）") }, modifier = Modifier.fillMaxWidth(),
                        readOnly = !enabled, maxLines = 5, colors = studioFieldColors()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val custom = draft.prompt != null || (preview.separateNegative && draft.negativePrompt != null)
                        Text(if (custom) "自定义 · 按原样发送，不再自动拼接" else "自动 · 跟随分镜与项目设定",
                            Modifier.weight(1f), fontSize = 12.sp, color = HuangguoColors.TextSecondary)
                        ChipButton("恢复自动", false, enabled && custom) {
                            draft = draft.copy(prompt = null, negativePrompt = null)
                        }
                    }
                    if (!readOnly && onSetChapterPrompt != null) {
                        ChipButton("应用到整章", false, enabled && chapterIdle) { showChapterPrompt = true }
                        chapterMessage?.let {
                            Text(it, color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        }
                    }
                    val estimate = if (draft.prompt == preview.settings.prompt && draft.negativePrompt == preview.settings.negativePrompt)
                        "约 ${preview.estimatedTokens} tokens · " else ""
                    Text("${estimate}下方保存按钮仅保存本镜设置。仅保存不会生图或修改剧本。",
                        color = HuangguoColors.TextMuted, fontSize = 12.sp)
                }
                val warning = when {
                    readOnly || onSave == null -> "当前分镜已锁定、已变化或正在处理，仅可查看"
                    refs.size > limit -> "请移除超出上限的手选图片"
                    prompt.isBlank() -> "最终提示词不能为空"
                    else -> error
                }
                if (warning != null) Text(warning, color = HuangguoColors.WarningInk, fontSize = 12.sp, maxLines = 3)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    ChipButton(if (readOnly) "关闭" else "取消", false, !saving, ::dismiss)
                    if (!readOnly && onSave != null) {
                        ChipButton("仅保存", false, canSave) { save(false) }
                        ChipButton(if (saving) "保存中…" else if (hasKeyframe) "保存并重绘" else "保存并生成", true, canSave) { save(true) }
                    }
                }
            }
        }
    }
    if (showChapterPrompt && onSetChapterPrompt != null) {
        ChapterImagePromptDialog(
            title = "镜 #${shot.shotIndex} · 应用到整章", target = chapter,
            initialPrompt = prompt, source = preview.copy(settings = saved),
            enabled = enabled && chapterIdle, onApply = onSetChapterPrompt,
            onDismiss = { showChapterPrompt = false },
            onSaved = { applied, message ->
                // Advance the save baseline without committing or discarding other local edits.
                saved = saved.copy(prompt = applied)
                draft = draft.copy(prompt = applied)
                error = null
                chapterMessage = if (draft == saved) message else "$message。本镜其他改动仍需单独保存。"
            }
        )
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false }, title = { Text("放弃本镜未保存的修改？") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("放弃修改") } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } }
    )
}
