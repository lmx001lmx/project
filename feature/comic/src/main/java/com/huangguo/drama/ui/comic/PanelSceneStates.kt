package com.huangguo.drama.ui.comic

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.domain.model.CharacterSceneState

internal fun ComicPanel.imageProvenance(): String {
    if (imagePath.isBlank()) return "当前尚无成图"
    val route = when (routeReason) {
        "PRIMARY" -> "主模型"
        "MANUAL_OVERRIDE" -> "手动指定"
        "SCENE_ADULT_DIRECT" -> "场景直连"
        "MODERATION_FALLBACK" -> "拒图回退"
        else -> "路由未记录"
    }
    return "当前成图：${actualModelName.ifBlank { "模型未记录" }} · $route"
}

@Composable
internal fun PanelSceneStates(
    names: List<String>,
    planned: List<CharacterSceneState>,
    observed: List<CharacterSceneState>,
    enabled: Boolean,
    onChange: (List<CharacterSceneState>) -> Unit
) {
    Text("上次质检实测（只读）")
    Text(observed.joinToString("\n") { it.toCompactPromptPhrase() }.ifBlank { "暂无实测记录" })
    Text("计划状态 · 保存修改后需重绘")
    planned.forEachIndexed { index, state ->
        Text(state.toCompactPromptPhrase())
        fun update(next: CharacterSceneState) = onChange(planned.toMutableList().apply { set(index, next) })
        StateField("${state.characterName} · 服装", state.currentOutfit, enabled) {
            update(state.copy(currentOutfit = it, wardrobeSource = CharacterSceneState.SOURCE_EXPLICIT_CHANGE))
        }
        StateField("表情", state.expressionCue, enabled) { update(state.copy(expressionCue = it)) }
        StateField("姿态", state.pose, enabled) { update(state.copy(pose = it)) }
        StateField("画面位置（LEFT / CENTER / RIGHT）", state.screenSlot, enabled) {
            update(state.copy(screenSlot = it.trim().uppercase()))
        }
        TextButton(enabled = enabled, onClick = { onChange(planned.filterIndexed { i, _ -> i != index }) }) {
            Text("移除 ${state.characterName} 的计划，恢复自动推断")
        }
    }
    names.distinctBy { it.lowercase() }.filterNot { name ->
        planned.any { it.characterName.equals(name, ignoreCase = true) }
    }.forEach { name ->
        TextButton(enabled = enabled, onClick = { onChange(planned + CharacterSceneState(name)) }) {
            Text("添加 $name 的计划状态")
        }
    }
}

@Composable
private fun StateField(title: String, value: String, enabled: Boolean, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, label = { Text(title) })
}
