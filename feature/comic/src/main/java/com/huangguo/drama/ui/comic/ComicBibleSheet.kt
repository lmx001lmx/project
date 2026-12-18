package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicCharacterBibleEntry
import com.huangguo.drama.comic.ComicCharacterOutfit
import com.huangguo.drama.comic.ComicSceneBibleEntry
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.workbench.DestructiveActionDialog
import java.io.File
import java.util.UUID

/**
 * 漫画角色与场景视觉圣经管理面板（Stage 1 Feature 04）：
 * 管理全书统一种子、角色多角度三视图、多套服装预设、常用表情、发型瞳色特征及场景空间/道具锚点。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComicBibleSheet(
    initialState: ComicBibleState,
    onDismiss: () -> Unit,
    onSave: suspend (ComicBibleState) -> ComicBibleState,
    onPickImageForTarget: ((onPickedPath: (String) -> Unit) -> Unit)? = null
) {
    var state by remember(initialState) { mutableStateOf(initialState) }
    var tabIndex by remember { mutableIntStateOf(0) } // 0: 角色档案, 1: 场景档案
    var seriesSeedText by remember(initialState) { mutableStateOf(initialState.seriesSeed?.toString().orEmpty()) }
    val newOutfitNames = remember(initialState) { mutableStateMapOf<String, String>() }
    val pinnedSeedTexts = remember(initialState) { mutableStateMapOf<String, String>() }
    val newNames = remember(initialState) { mutableStateMapOf<Int, String>() }
    val invalidSeed = (seriesSeedText.isNotEmpty() && seriesSeedText.toLongOrNull() == null) ||
        pinnedSeedTexts.values.any { it.isNotEmpty() && it.toLongOrNull() == null }

    val scope = rememberCoroutineScope()
    val submission = remember(initialState) { ComicFormSubmission() }
    var showDiscardConfirm by remember(initialState) { mutableStateOf(false) }
    val hasUnsavedChanges = state != initialState ||
        seriesSeedText != initialState.seriesSeed?.toString().orEmpty() ||
        pinnedSeedTexts.any { (charKey, text) ->
            val initialSeedText = initialState.characters
                .firstOrNull { it.characterName.trim().lowercase() == charKey }
                ?.pinnedSeed?.toString().orEmpty()
            text != initialSeedText
        } ||
        newOutfitNames.values.any { it.isNotBlank() } ||
        newNames.values.any { it.isNotBlank() }
    fun requestDismiss() {
        if (submission.busy) return
        if (hasUnsavedChanges) showDiscardConfirm = true else onDismiss()
    }
    if (showDiscardConfirm) {
        DestructiveActionDialog(
            title = "放弃未保存的修改？",
            message = "视觉圣经中还有未保存的更改，关闭后这些修改将丢失。",
            onDismiss = { showDiscardConfirm = false },
            onConfirm = {
                showDiscardConfirm = false
                onDismiss()
            },
            confirmLabel = "放弃修改",
            dismissLabel = "继续编辑"
        )
    }
    StudioBottomSheet(onDismiss = { requestDismiss() }) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .imePadding(),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("角色与场景视觉圣经", color = HuangguoColors.MangoGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = "跨章节三视图 · 多服装态 · 统一种子锁定",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(onClick = { requestDismiss() }, enabled = !submission.busy) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = HuangguoColors.TextSecondary)
                    }
                }

                // 标签切换
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SandContainer)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("角色圣经 (${state.characters.size})", "场景圣经 (${state.scenes.size})").forEachIndexed { idx, label ->
                        val active = tabIndex == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                                .clickable { tabIndex = idx }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        val seriesSeedOverflow = seriesSeedText.isNotEmpty() && seriesSeedText.toLongOrNull() == null
                        OutlinedTextField(
                            value = seriesSeedText,
                            onValueChange = { raw ->
                                val filtered = raw.filter { it.isDigit() }
                                seriesSeedText = filtered
                                val parsed = filtered.toLongOrNull()
                                if (filtered.isEmpty()) {
                                    state = state.copy(seriesSeed = null)
                                } else if (parsed != null) {
                                    state = state.copy(seriesSeed = parsed)
                                }
                            },
                            label = { Text("全系列全局固定种子（Seed，可留空）") },
                            placeholder = { Text("例如 420888") },
                            isError = seriesSeedOverflow,
                            supportingText = if (seriesSeedOverflow) {
                                { Text("Seed 超出最大值（${Long.MAX_VALUE}），请缩短数字", color = HuangguoColors.ErrorInk, fontSize = 11.sp) }
                            } else {
                                null
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = HuangguoColors.MangoGold,
                                unfocusedBorderColor = HuangguoColors.BorderSubtle
                            )
                        )
                    }

                    item(key = "new_entry_$tabIndex") {
                        val isCharacter = tabIndex == 0
                        val type = if (isCharacter) "角色" else "场景"
                        val raw = newNames[tabIndex].orEmpty()
                        val name = raw.trim()
                        val key = name.lowercase()
                        val duplicate = if (isCharacter) state.characters.any { it.characterName.trim().lowercase() == key }
                            else state.scenes.any { it.sceneName.trim().lowercase() == key }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = raw, onValueChange = { newNames[tabIndex] = it },
                                label = { Text(if (duplicate) "${type}已存在" else "${type}名称") },
                                singleLine = true, isError = duplicate, modifier = Modifier.weight(1f)
                            )
                            TextButton(enabled = !submission.busy && name.isNotEmpty() && !duplicate, onClick = {
                                state = if (isCharacter) state.copy(
                                    characters = listOf(ComicCharacterBibleEntry(name)) + state.characters,
                                    excludedCharacterNames = state.excludedCharacterNames - key
                                ) else state.copy(
                                    scenes = listOf(ComicSceneBibleEntry(name)) + state.scenes,
                                    excludedSceneNames = state.excludedSceneNames - key
                                )
                                newNames.remove(tabIndex)
                            }) { Text("新增$type") }
                        }
                    }
                    if (tabIndex == 0) {
                        items(state.characters, key = { "char_${it.characterName.trim().lowercase()}" }) { entry ->
                            val charKey = entry.characterName.trim().lowercase()
                            fun updateEntry(next: ComicCharacterBibleEntry) {
                                state = state.copy(
                                    characters = state.characters.map {
                                        if (it.characterName.trim().lowercase() == charKey) next else it
                                    }
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = entry.characterName,
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(enabled = !submission.busy, onClick = {
                                        pinnedSeedTexts.remove(charKey)
                                        newOutfitNames.remove(charKey)
                                        state = state.withoutCharacter(charKey)
                                    }) { Text("删除角色", color = HuangguoColors.ErrorInk) }
                                    Text("启用锚定", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                    Switch(
                                        checked = entry.locked,
                                        onCheckedChange = { updateEntry(entry.copy(locked = it)) },
                                        colors = SwitchDefaults.colors(checkedTrackColor = HuangguoColors.MangoGold)
                                    )
                                }

                                OutlinedTextField(
                                    value = entry.hairSpec,
                                    onValueChange = { updateEntry(entry.copy(hairSpec = it)) },
                                    label = { Text("发型发色锚点") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = entry.eyeSpec,
                                    onValueChange = { updateEntry(entry.copy(eyeSpec = it)) },
                                    label = { Text("瞳色眼神与面部特征") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = entry.bodyAndFeatures,
                                    onValueChange = { updateEntry(entry.copy(bodyAndFeatures = it)) },
                                    label = { Text("体型疤痕/饰品等固定标识") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                val pinnedSeedText = pinnedSeedTexts[charKey] ?: entry.pinnedSeed?.toString().orEmpty()
                                val pinnedSeedOverflow = pinnedSeedText.isNotEmpty() && pinnedSeedText.toLongOrNull() == null
                                OutlinedTextField(
                                    value = pinnedSeedText,
                                    onValueChange = { s ->
                                        val filtered = s.filter { it.isDigit() }
                                        pinnedSeedTexts[charKey] = filtered
                                        val parsed = filtered.toLongOrNull()
                                        if (filtered.isEmpty()) {
                                            updateEntry(entry.copy(pinnedSeed = null))
                                        } else if (parsed != null) {
                                            updateEntry(entry.copy(pinnedSeed = parsed))
                                        }
                                    },
                                    label = { Text("角色专属 Seed（优先于全局）") },
                                    isError = pinnedSeedOverflow,
                                    supportingText = if (pinnedSeedOverflow) {
                                        { Text("Seed 超出最大值（${Long.MAX_VALUE}），请缩短数字", color = HuangguoColors.ErrorInk, fontSize = 11.sp) }
                                    } else {
                                        null
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                BibleTagField("常用表情", entry.expressionTags) { updateEntry(entry.copy(expressionTags = it)) }
                                BibleReferenceField("正面", entry.frontPortraitPath, onPickImageForTarget) {
                                    updateEntry(entry.copy(frontPortraitPath = it))
                                }
                                BibleReferenceField("侧面", entry.sidePortraitPath, onPickImageForTarget) {
                                    updateEntry(entry.copy(sidePortraitPath = it))
                                }
                                BibleReferenceField("背面", entry.backPortraitPath, onPickImageForTarget) {
                                    updateEntry(entry.copy(backPortraitPath = it))
                                }

                                // 多服装态切换
                                Text("多服装态（当前激活将自动注入分镜提示词，绘制时仅引用当前造型图）：", fontSize = 11.5.sp, color = HuangguoColors.TextMuted)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    entry.outfits.forEach { outfit ->
                                        val active = entry.activeOutfit()?.id == outfit.id
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                                .clickable { updateEntry(entry.copy(activeOutfitId = outfit.id)) }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                text = outfit.name,
                                                color = if (active) Color.White else HuangguoColors.TextPrimary,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                entry.activeOutfit()?.let { outfit ->
                                    fun updateOutfit(next: ComicCharacterOutfit) {
                                        updateEntry(entry.copy(outfits = entry.outfits.map { if (it.id == outfit.id) next else it }))
                                    }
                                    OutlinedTextField(
                                        value = outfit.wardrobePrompt,
                                        onValueChange = { updateOutfit(outfit.copy(wardrobePrompt = it)) },
                                        label = { Text("${outfit.name} · 服装提示词") },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    BibleReferenceField("服装参考图", outfit.referenceImagePath, onPickImageForTarget) {
                                        updateOutfit(outfit.copy(referenceImagePath = it))
                                    }
                                    TextButton(enabled = !submission.busy, onClick = {
                                        val remaining = entry.outfits.filterNot { it.id == outfit.id }
                                        updateEntry(entry.copy(outfits = remaining, activeOutfitId = remaining.firstOrNull()?.id.orEmpty()))
                                    }) { Text("删除当前服装", color = HuangguoColors.ErrorInk) }
                                }
                                val newOutfitName = newOutfitNames[charKey].orEmpty()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = newOutfitName,
                                        onValueChange = { newOutfitNames[charKey] = it },
                                        placeholder = { Text("新服装预设名（如 战损玄衣）") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = {
                                            val clean = newOutfitName.trim()
                                            if (clean.isNotEmpty()) {
                                                val created = ComicCharacterOutfit(
                                                    id = "outfit_${UUID.randomUUID().toString().take(6)}",
                                                    name = clean,
                                                    wardrobePrompt = clean
                                                )
                                                updateEntry(
                                                    entry.copy(
                                                        outfits = entry.outfits + created,
                                                        activeOutfitId = created.id
                                                    )
                                                )
                                                newOutfitNames[charKey] = ""
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Text("加预设", fontSize = 11.5.sp)
                                    }
                                }
                            }
                        }
                    } else {
                        items(state.scenes, key = { "scene_${it.sceneName.trim().lowercase()}" }) { scene ->
                            val sceneKey = scene.sceneName.trim().lowercase()
                            fun updateScene(next: ComicSceneBibleEntry) {
                                state = state.copy(
                                    scenes = state.scenes.map {
                                        if (it.sceneName.trim().lowercase() == sceneKey) next else it
                                    }
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = scene.sceneName,
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(enabled = !submission.busy, onClick = {
                                        state = state.withoutScene(sceneKey)
                                    }) { Text("删除场景", color = HuangguoColors.ErrorInk) }
                                    Switch(
                                        checked = scene.locked,
                                        onCheckedChange = { updateScene(scene.copy(locked = it)) },
                                        colors = SwitchDefaults.colors(checkedTrackColor = HuangguoColors.MangoGold)
                                    )
                                }
                                OutlinedTextField(
                                    value = scene.layoutSpec,
                                    onValueChange = { updateScene(scene.copy(layoutSpec = it)) },
                                    label = { Text("空间布局与建筑特征") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = scene.timeAndWeather,
                                    onValueChange = { updateScene(scene.copy(timeAndWeather = it)) },
                                    label = { Text("时段与气候氛围（如 暴雨深夜/黄昏）") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = scene.lightingAnchors,
                                    onValueChange = { updateScene(scene.copy(lightingAnchors = it)) },
                                    label = { Text("光影和色彩") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                BibleTagField("关键道具清单", scene.propsList) { updateScene(scene.copy(propsList = it)) }
                                BibleReferenceField("场景参考图", scene.primaryRefPath, onPickImageForTarget) {
                                    updateScene(scene.copy(primaryRefPath = it))
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                submission.error?.let { Text(it, color = HuangguoColors.ErrorInk, modifier = Modifier.padding(horizontal = 16.dp)) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { requestDismiss() }, enabled = !submission.busy) { Text("取消", color = HuangguoColors.TextSecondary) }
                    Button(
                        enabled = !submission.busy && !invalidSeed,
                        onClick = {
                            val draft = state
                            scope.launch {
                                submission.submit("保存视觉设定失败", { onSave(draft) }) { saved ->
                                    if (state == draft) onDismiss()
                                    else state = state.copy(updatedAtMs = saved.updatedAtMs)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(if (submission.busy) " 保存中…" else " 保存视觉圣经", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun BibleTagField(label: String, tags: List<String>, onChange: (List<String>) -> Unit) {
    var raw by remember { mutableStateOf(tags.joinToString("，")) }
    var lastEmitted by remember { mutableStateOf(tags) }
    // 外部标签变化（重新载入、切换条目等）时同步回输入框；
    // 自己输入触发的回写不覆盖 raw，否则正在输入的分隔符会被吞掉。
    LaunchedEffect(tags) {
        if (tags != lastEmitted) {
            lastEmitted = tags
            raw = tags.joinToString("，")
        }
    }
    OutlinedTextField(
        value = raw,
        onValueChange = { text ->
            raw = text
            val parsed = text.split('，', ',', '、').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            lastEmitted = parsed
            onChange(parsed)
        },
        label = { Text("$label（逗号分隔）") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun BibleReferenceField(
    label: String,
    path: String,
    pick: (((String) -> Unit) -> Unit)?,
    onChange: (String) -> Unit
) {
    if (pick == null && path.isBlank()) return
    val local = path.trim().removePrefix("file://")
    var available by remember(local) { mutableStateOf<Boolean?>(null) }
    var cacheKey by remember(local) { mutableStateOf<String?>(null) }
    LaunchedEffect(local) {
        if (local.isNotEmpty()) {
            val meta = withContext(Dispatchers.IO) {
                val f = File(local)
                if (f.isFile) "bible_ref:${f.absolutePath}:${f.lastModified()}:${f.length()}" else null
            }
            available = meta != null
            cacheKey = meta
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (available == true && local.isNotEmpty()) {
            val context = LocalContext.current
            val file = remember(local) { File(local) }
            val request = remember(local, cacheKey) {
                ImageRequest.Builder(context)
                    .data(file)
                    .apply {
                        cacheKey?.let {
                            memoryCacheKey(it)
                            diskCacheKey(it)
                        }
                    }
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = label,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
            )
        }
        OutlinedButton(enabled = pick != null, onClick = {
            pick?.invoke { onChange(it.trim().removePrefix("file://")) }
        }) {
            Text(when {
                local.isEmpty() -> "选择$label"
                available == null -> "$label · 检查中"
                available == true -> "$label · 已绑定"
                else -> "$label · 本地文件不可用"
            }, fontSize = 12.sp)
        }
        if (local.isNotEmpty()) TextButton(onClick = { onChange("") }) { Text("清除") }
    }
}
