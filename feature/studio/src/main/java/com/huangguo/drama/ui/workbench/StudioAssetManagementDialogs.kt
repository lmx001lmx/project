package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.globalAssetLibrary
import com.huangguo.drama.data.importGlobalCharacter
import com.huangguo.drama.data.importGlobalScene
import com.huangguo.drama.data.saveCharacterVariant
import com.huangguo.drama.data.deleteCharacterVariant
import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.CharacterVariantType
import com.huangguo.drama.data.local.CharacterVisualVariant
import com.huangguo.drama.data.local.GlobalActorAsset
import com.huangguo.drama.data.local.GlobalSceneAsset
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun StudioGlobalAssetLibraryDialog(repository: DramaRepository, projectId: String, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var actors by remember(projectId) { mutableStateOf(emptyList<GlobalActorAsset>()) }
    var scenes by remember(projectId) { mutableStateOf(emptyList<GlobalSceneAsset>()) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var deletion by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val store = remember(repository) { repository.globalAssetLibrary() }
    suspend fun reload() {
        val loaded = withContext(Dispatchers.IO) { store.listActors() to store.listScenes() }
        actors = loaded.first
        scenes = loaded.second
    }
    fun perform(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                runCatchingCancellable {
                    val result = withContext(Dispatchers.IO) { action() }
                    reload()
                    result
                }.fold(onSuccess = { message = it }, onFailure = { message = it.message ?: "资产操作失败" })
            } finally { busy = false }
        }
    }
    LaunchedEffect(repository, projectId) {
        try {
            runCatchingCancellable { reload() }.onFailure { message = it.message ?: "全局资产库读取失败" }
        } finally { busy = false }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("全局资产库") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("导入后会生成独立的角色、场景和图片副本。")
                OutlinedTextField(query, { query = it }, label = { Text("搜索名称或标签") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (busy) CircularProgressIndicator()
                message?.let { Text(it) }
                if (!busy && actors.isEmpty() && scenes.isEmpty()) Text("暂无资产，可从工作台角色或场景卡片保存到全局库。")
                actors.filter {
                    it.displayName.contains(query, true) ||
                        it.aliases.any { alias -> alias.contains(query, true) } ||
                        it.tags.any { tag -> tag.contains(query, true) }
                }.forEach { actor ->
                    HorizontalDivider()
                    Text("角色 · ${actor.displayName}")
                    Text(actor.roleTag.ifBlank { actor.appearancePrompt }.take(160))
                    Button(enabled = !busy, onClick = { perform { repository.importGlobalCharacter(projectId, actor.id); "已导入角色「${actor.displayName}」" } }) { Text("导入当前项目") }
                    TextButton(enabled = !busy, onClick = { deletion = true to actor.id }) { Text("从全局库删除") }
                }
                scenes.filter { it.displayName.contains(query, true) || it.tags.any { tag -> tag.contains(query, true) } }.forEach { scene ->
                    HorizontalDivider()
                    Text("场景 · ${scene.displayName}")
                    Text(scene.environmentPrompt.take(160))
                    Button(enabled = !busy, onClick = { perform { repository.importGlobalScene(projectId, scene.id); "已导入场景「${scene.displayName}」" } }) { Text("导入当前项目") }
                    TextButton(enabled = !busy, onClick = { deletion = false to scene.id }) { Text("从全局库删除") }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") } },
        dismissButton = { TextButton(enabled = !busy, onClick = { perform { "资产库已刷新" } }) { Text("刷新") } }
    )
    deletion?.let { target ->
        AlertDialog(
            onDismissRequest = { deletion = null },
            title = { Text("删除全局资产？") },
            text = { Text("会永久删除库中的资产及图片副本，已导入项目的独立副本会保留。") },
            confirmButton = { TextButton(onClick = {
                deletion = null
                perform {
                    if (target.first) store.deleteActor(target.second) else store.deleteScene(target.second)
                    "已删除全局资产"
                }
            }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deletion = null }) { Text("取消") } }
        )
    }
}

@Composable
fun StudioCharacterVariantsDialog(repository: DramaRepository, character: CharacterAsset, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val store = remember(repository) { CharacterVariantStore(repository.sidecarRootDir) }
    var variants by remember(character.id) { mutableStateOf(emptyList<CharacterVisualVariant>()) }
    var busy by remember(character.id) { mutableStateOf(true) }
    var message by remember(character.id) { mutableStateOf<String?>(null) }
    var editing by remember(character.id) { mutableStateOf<CharacterVisualVariant?>(null) }
    var deletion by remember(character.id) { mutableStateOf<CharacterVisualVariant?>(null) }
    suspend fun reload() { variants = withContext(Dispatchers.IO) { store.listVariants(character.projectId, character.id) } }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                runCatchingCancellable {
                    withContext(Dispatchers.IO) { action() }
                    reload()
                    message = null
                }.onFailure { message = it.message ?: "变体操作失败" }
            } finally { busy = false }
        }
    }
    LaunchedEffect(repository, character.id) {
        try { runCatchingCancellable { reload() }.onFailure { message = it.message ?: "变体读取失败" } }
        finally { busy = false }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("${character.name} · 视觉变体") },
        text = {
            Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("按话数叠加换装、伤妆与年龄状态；已有单格绑定会保留。")
                if (busy) CircularProgressIndicator()
                message?.let { Text(it) }
                if (!busy && variants.isEmpty()) Text("暂无变体，添加后会应用到对应话数的生图提示词。")
                variants.forEach { variant ->
                    HorizontalDivider()
                    Text("${variant.label} · ${variant.variantType.label} · ${if (variant.isActive) "启用" else "停用"}")
                    Text("第 ${variant.startEpisodeIndex}–${variant.endEpisodeIndex?.toString() ?: "最后"} 话")
                    Text((variant.appearanceDelta + "\n" + variant.wardrobeOverride).trim())
                    TextButton(enabled = !busy, onClick = { editing = variant }) { Text("编辑") }
                    TextButton(enabled = !busy, onClick = { perform { repository.saveCharacterVariant(variant.copy(isActive = !variant.isActive, updatedAtMs = System.currentTimeMillis())) } }) { Text(if (variant.isActive) "停用" else "启用") }
                    TextButton(enabled = !busy, onClick = { deletion = variant }) { Text("删除") }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") } },
        dismissButton = { TextButton(enabled = !busy, onClick = {
            editing = CharacterVisualVariant(UUID.randomUUID().toString(), character.projectId, character.id, label = "")
        }) { Text("新增变体") } }
    )
    editing?.let { variant ->
        CharacterVariantEditor(variant, busy, message, onDismiss = { if (!busy) editing = null }, onSave = { updated ->
            perform {
                repository.saveCharacterVariant(updated)
                withContext(Dispatchers.Main) { editing = null }
            }
        })
    }
    deletion?.let { variant ->
        AlertDialog(
            onDismissRequest = { deletion = null },
            title = { Text("删除「${variant.label}」？") },
            text = { Text("该变体将不再用于后续生图，已生成的图片会保留。") },
            confirmButton = { TextButton(onClick = { deletion = null; perform { repository.deleteCharacterVariant(character.projectId, character.id, variant.id) } }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deletion = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun CharacterVariantEditor(variant: CharacterVisualVariant, busy: Boolean, error: String?, onDismiss: () -> Unit, onSave: (CharacterVisualVariant) -> Unit) {
    var label by remember(variant.id) { mutableStateOf(variant.label) }
    var type by remember(variant.id) { mutableStateOf(variant.variantType) }
    var appearance by remember(variant.id) { mutableStateOf(variant.appearanceDelta) }
    var wardrobe by remember(variant.id) { mutableStateOf(variant.wardrobeOverride) }
    var start by remember(variant.id) { mutableStateOf(variant.startEpisodeIndex.toString()) }
    var end by remember(variant.id) { mutableStateOf(variant.endEpisodeIndex?.toString().orEmpty()) }
    val startIndex = start.toIntOrNull()
    val endIndex = end.toIntOrNull()
    val valid = label.isNotBlank() && startIndex != null && startIndex > 0 &&
        (end.isBlank() || (endIndex != null && endIndex >= startIndex))
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("编辑视觉变体") },
        text = {
            Column(Modifier.heightIn(max = 550.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { Text(it) }
                OutlinedTextField(label, { label = it }, enabled = !busy, label = { Text("变体名称") })
                CharacterVariantType.entries.forEach { value ->
                    OutlinedButton(enabled = !busy, onClick = { type = value }) { Text("${if (type == value) "已选 · " else ""}${value.label}") }
                }
                OutlinedTextField(appearance, { appearance = it }, enabled = !busy, label = { Text("外观变化") })
                OutlinedTextField(wardrobe, { wardrobe = it }, enabled = !busy, label = { Text("服装覆盖") })
                OutlinedTextField(start, { start = it }, enabled = !busy, label = { Text("起始话数（正整数）") }, singleLine = true)
                OutlinedTextField(end, { end = it }, enabled = !busy, label = { Text("结束话数（留空至最后）") }, singleLine = true)
                if (!valid) Text("请填写名称及有效的话数范围。")
            }
        },
        confirmButton = { TextButton(enabled = !busy && valid, onClick = {
            onSave(variant.copy(label = label.trim(), variantType = type, appearanceDelta = appearance.trim(),
                wardrobeOverride = wardrobe.trim(), startEpisodeIndex = checkNotNull(startIndex),
                endEpisodeIndex = endIndex, updatedAtMs = System.currentTimeMillis()))
        }) { Text(if (busy) "保存中…" else "保存") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") } }
    )
}
