package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.ShotImageModel
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch

private fun ShotImageModel.description(includeName: Boolean = true): String = listOf(
    if (magpie) "Magpie" else provider, if (includeName) name else "", model
).filter { it.isNotBlank() }.distinct().joinToString(" · ")

@Composable
internal fun ShotImageModelRow(
    shot: StoryboardShot, actions: ShotModelActions?, profileId: String?, readFailed: Boolean,
    defaultModel: String, defaultProvider: String, enabled: Boolean,
    onSelected: (String) -> Unit, onStatusMessage: (String) -> Unit
) {
    var open by remember(shot.id) { mutableStateOf(false) }
    val current = actions?.models?.firstOrNull { it.id == profileId }
    val default = listOf(defaultProvider, defaultModel).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    val unavailable = readFailed || !profileId.isNullOrEmpty() && current?.configured != true
    val label = when {
        readFailed -> "无法读取本镜设置，请检查存储"
        profileId == null -> "正在读取绘图模型…"
        profileId.isEmpty() -> "跟随默认 · $default"
        current == null -> "本镜模型已删除或不兼容，请重新选择"
        !current.configured -> "${current.name} · 配置不可用"
        else -> "本镜指定 · ${current.description()}"
    }
    val canSelect = enabled && actions != null && profileId != null
    Row(Modifier.fillMaxWidth().clickable(enabled = canSelect, role = Role.Button) {
        open = true
    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("绘图模型 · $label", Modifier.weight(1f), fontSize = 12.sp,
            color = if (unavailable) HuangguoColors.ErrorInk else HuangguoColors.TextSecondary)
        if (actions != null) Text("切换模型", Modifier.padding(start = 8.dp), fontSize = 13.sp,
            color = if (canSelect) HuangguoColors.MangoGold else HuangguoColors.TextMuted)
    }
    if (!open || actions == null) return

    ImageModelPickerDialog(
        title = "镜 #${shot.shotIndex} · 切换绘图模型",
        description = "仅本镜生效，保留提示词、参考图和当前成图。请选择支持生图的配置。",
        actions = actions, defaultLabel = default, enabled = canSelect, profileId = profileId,
        warning = label.takeIf { unavailable }, onDismiss = { open = false },
        onSelect = { id, _ -> actions.select(shot, id) },
        onSaved = { id, message -> onSelected(id); onStatusMessage(message) }
    )
}

@Composable
internal fun ImageModelPickerDialog(
    title: String, description: String, actions: ShotModelActions, defaultLabel: String, enabled: Boolean,
    profileId: String? = null, warning: String? = null, onDismiss: () -> Unit,
    onSelect: suspend (String, Boolean) -> Result<String>, onSaved: (String, String) -> Unit
) {
    var preserveAgnes by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val canSelect = enabled && !saving
    fun select(id: String) {
        if (!enabled || saving) return
        if (id == profileId) {
            onDismiss()
            return
        }
        saving = true
        error = null
        scope.launch {
            try {
                onSelect(id, preserveAgnes).fold(
                    onSuccess = {
                        onSaved(id, it)
                        onDismiss()
                    },
                    onFailure = { error = it.message ?: "切换失败，请重试" }
                )
            } finally { saving = false }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(description, fontSize = 13.sp)
                // Only the chapter picker has no current profile. An empty ID means follow default.
                if (profileId == null && actions.models.any { it.isAgnes }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = preserveAgnes, enabled = canSelect, onCheckedChange = { preserveAgnes = it })
                        Text("保留单镜 Agnes 覆盖", fontSize = 13.sp)
                    }
                }
                warning?.let { Text(it, color = HuangguoColors.ErrorInk) }
                error?.let { Text(it, color = HuangguoColors.ErrorInk) }
                ModelChoice("跟随默认", defaultLabel, profileId == "", canSelect) { select("") }
                actions.models.forEach { model ->
                    val details = when {
                        !model.configured -> "请补全配置"
                        model.referenceLimit == 0 -> "不接收参考图"
                        model.directUpload -> "最多 ${model.referenceLimit} 张 · 直传"
                        else -> "最多 ${model.referenceLimit} 张 · 图床"
                    }
                    ModelChoice(model.name.ifBlank { model.model },
                        "${model.description(includeName = false)} · $details",
                        profileId == model.id, canSelect && model.configured) { select(model.id) }
                }
                if (actions.models.isEmpty()) Text("请先在模型中心添加绘图模型。", fontSize = 13.sp)
            }
        },
        confirmButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text(if (saving) "保存中…" else "取消") } },
        dismissButton = { TextButton(enabled = !saving, onClick = {
            onDismiss()
            actions.openModelHub()
        }) { Text("模型中心") } }
    )
}

@Composable
private fun ModelChoice(title: String, details: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton, onClick)
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, fontSize = 15.sp)
            Text(details, fontSize = 12.sp)
        }
    }
}
