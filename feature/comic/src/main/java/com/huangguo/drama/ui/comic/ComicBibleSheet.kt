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
import androidx.compose.material3.Slider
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
import com.huangguo.drama.agent.ComicStyleExtractionDraft
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.comic.ComicCharacterBibleEntry
import com.huangguo.drama.comic.ComicCharacterOutfit
import com.huangguo.drama.comic.ComicSceneBibleEntry
import com.huangguo.drama.comic.ComicProp
import com.huangguo.drama.comic.ComicStylePack
import com.huangguo.drama.comic.ComicToneMode
import com.huangguo.drama.comic.ComicTonePostProcess
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.normalizeAccentHexes
import com.huangguo.drama.comic.validVisualScope
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.workbench.DestructiveActionDialog
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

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
    onExtractStyle: (suspend (List<String>) -> String)? = null,
    onExtractStyleProfile: (suspend (List<String>) -> ComicStyleExtractionDraft)? = null,
    onPickImageForTarget: ((onPickedPath: (String) -> Unit) -> Unit)? = null,
    initialTab: Int = 0,
    defaultGlobalStylePrompt: String = ""
) {
    var state by remember(initialState) { mutableStateOf(initialState) }
    var tabIndex by remember(initialState, initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 3)) }
    var seriesSeedText by remember(initialState) { mutableStateOf(initialState.seriesSeed?.toString().orEmpty()) }
    val newOutfitNames = remember(initialState) { mutableStateMapOf<String, String>() }
    val pinnedSeedTexts = remember(initialState) { mutableStateMapOf<String, String>() }
    val newNames = remember(initialState) { mutableStateMapOf<Int, String>() }
    val invalidSeed = (seriesSeedText.isNotEmpty() && seriesSeedText.toLongOrNull() == null) ||
        pinnedSeedTexts.values.any { it.isNotEmpty() && it.toLongOrNull() == null }

    val scope = rememberCoroutineScope()
    val submission = remember(initialState) { ComicFormSubmission() }
    var extracting by remember(initialState) { mutableStateOf<ComicStylePack?>(null) }
    val proposals = remember(initialState) { mutableStateMapOf<String, Pair<List<String>, ComicStyleExtractionDraft>>() }
    var extractionJob by remember(initialState) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var showDiscardConfirm by remember(initialState) { mutableStateOf(false) }
    val hasUnsavedChanges = state != initialState || proposals.isNotEmpty() ||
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
    StudioBottomSheet(onDismiss = { requestDismiss() }, expandedWidth = true) {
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
                            text = "角色变体 · 场景道具 · 画风与跨格参考",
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
                    listOf("角色 (${state.characters.size})", "场景 (${state.scenes.size})", "道具 (${state.props.size})", "画风锁").forEachIndexed { idx, label ->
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

                val editorList = androidx.compose.foundation.lazy.rememberLazyListState()
                androidx.compose.runtime.LaunchedEffect(tabIndex) { editorList.scrollToItem(0) }
                com.huangguo.drama.ui.components.StudioColumns(Modifier.weight(1f, fill = false), rail = {
                    val labels = when (tabIndex) {
                        0 -> state.characters.map { it.characterName }
                        1 -> state.scenes.map { it.sceneName }
                        2 -> state.props.map { it.name }
                        else -> state.stylePacks.map { it.name }
                    }
                    LazyColumn(contentPadding = PaddingValues(10.dp)) {
                        item {
                            TextButton(onClick = { scope.launch { editorList.scrollToItem(0) } }) { Text("全书设置与新增") }
                        }
                        items(labels.size) { index ->
                            TextButton(onClick = {
                                scope.launch { editorList.scrollToItem(index + if (tabIndex == 3) 7 else 6) }
                            }, modifier = Modifier.fillMaxWidth()) { Text(labels[index]) }
                        }
                    }
                }) {
                LazyColumn(
                    state = editorList,
                    modifier = Modifier.fillMaxWidth(),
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

                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("携带上一格成图作为参考", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            Switch(checked = state.usePreviousPanel, onCheckedChange = { state = state.copy(usePreviousPanel = it) })
                        }
                        Text("启用后，整话生图和补绘将按格串行，使用同话上一格的底图。参考图上限为 0 时仍按模型配置并发。",
                            fontSize = 12.sp, color = HuangguoColors.TextMuted)
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("跨话衔接上一话尾格与状态快照", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            Switch(
                                checked = state.useCrossChapterReference,
                                onCheckedChange = { state = state.copy(useCrossChapterReference = it) }
                            )
                        }
                        Text("新话开篇自动参考上一话尾格锚点图，并注入角色服装/伤势/情绪/持物与场景光影快照，避免跨话断裂。",
                            fontSize = 12.sp, color = HuangguoColors.TextMuted)
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("同场景温和统一色调", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            Switch(
                                checked = state.harmonizeSameSceneTone,
                                onCheckedChange = { state = state.copy(harmonizeSameSceneTone = it) }
                            )
                        }
                        Text("混用 gpt-image 与 agnes-image 时自动对齐同场景同光影基准格的肤色冷暖与亮度（保留原图备份，不改动暗室/逆光预设）。",
                            fontSize = 12.sp, color = HuangguoColors.TextMuted)
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("云端安全视觉转译档位", fontWeight = FontWeight.Bold)
                            Text("编剧与生图分别应用转译规则。支持转译的云端模型可使用借位、剪影等表达；Agnes 生图不应用此档位，也不会还原已转译的剧本。",
                                fontSize = 12.sp, color = HuangguoColors.TextMuted)
                            val options = listOf<WebtoonCloudSafetyTier?>(null) + WebtoonCloudSafetyTier.entries
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                options.forEach { tier ->
                                    val selected = state.cloudSafetyTier == tier
                                    val label = tier?.shortBadge ?: "关闭"
                                    OutlinedButton(
                                        onClick = { state = state.copy(cloudSafetyTier = tier) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = if (selected) HuangguoColors.MangoGold.copy(alpha = 0.2f) else Color.Transparent,
                                            contentColor = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextMuted
                                        )
                                    ) {
                                        Text(label, fontSize = 11.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                    item {
                        val currentLimit = state.effectiveMaxReferenceImages()
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("单格参考图上限（Agnes 最多 4 张）", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                Text(
                                    text = "${currentLimit} 张",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(0, 1, 2, 3, 4, 5, 6, 8, 10).forEach { count ->
                                    val selected = currentLimit == count
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.InsetSurface)
                                            .border(
                                                1.dp,
                                                if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                                RoundedCornerShape(8.dp)
                                            )
                                            .clickable { state = state.copy(maxReferenceImages = count) }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = if (count == 0) "关闭" else "${count} 张",
                                            color = if (selected) Color.White else HuangguoColors.TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    }
                                }
                            }
                            Text(
                                "超限时按优先级自动去重裁剪：强制锚点 > 主画风 > 主角色 > 上一格 > 跨话尾格 > 道具 > 场景（实际还会受生图后端上限约束，云端默认最多 4 张，ComfyUI 最高 8 张，/images/edits 直传最高 10 张）。",
                                fontSize = 11.5.sp,
                                color = HuangguoColors.TextMuted
                            )
                        }
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("视觉质检时对照参考图", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            Switch(checked = state.compareVisionReferences, onCheckedChange = {
                                state = state.copy(compareVisionReferences = it)
                            })
                        }
                        Text("需启用视觉质检。每次审核会将底图及最多 4 张画风、角色、上一格或场景参考图发给视觉模型，可能增加费用。无参考图时只检底图。",
                            fontSize = 12.sp, color = HuangguoColors.TextMuted)
                    }
                    item(key = "new_entry_$tabIndex") {
                        val type = listOf("角色", "场景", "道具", "画风包")[tabIndex]
                        val raw = newNames[tabIndex].orEmpty()
                        val name = raw.trim()
                        val key = name.lowercase()
                        val duplicate = when (tabIndex) {
                            0 -> state.characters.any { it.characterName.trim().lowercase() == key }
                            1 -> state.scenes.any { it.sceneName.trim().lowercase() == key }
                            2 -> state.props.any { it.name.trim().lowercase() == key }
                            else -> state.stylePacks.any { it.name.trim().lowercase() == key }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = raw, onValueChange = { newNames[tabIndex] = it },
                                label = { Text(if (duplicate) "${type}已存在" else "${type}名称") },
                                singleLine = true, isError = duplicate, modifier = Modifier.weight(1f)
                            )
                            TextButton(enabled = !submission.busy && name.isNotEmpty() && !duplicate, onClick = {
                                state = when (tabIndex) {
                                    0 -> state.copy(characters = listOf(ComicCharacterBibleEntry(name)) + state.characters,
                                        excludedCharacterNames = state.excludedCharacterNames - key)
                                    1 -> state.copy(scenes = listOf(ComicSceneBibleEntry(name)) + state.scenes,
                                        excludedSceneNames = state.excludedSceneNames - key)
                                    2 -> state.copy(props = listOf(ComicProp(name)) + state.props)
                                    else -> state.copy(stylePacks = listOf(ComicStylePack(name)) + state.stylePacks)
                                }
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
                                BibleReferenceField("纯头部肖像（半褪/全褪防回穿）", entry.headshotImagePath, onPickImageForTarget) {
                                    updateEntry(entry.copy(headshotImagePath = it))
                                }
                                BibleReferenceField("居家/睡衣参考（脱外套优先）", entry.loungewearPortraitPath, onPickImageForTarget) {
                                    updateEntry(entry.copy(loungewearPortraitPath = it))
                                }

                                // 多服装态切换
                                Text("状态 / 服装变体 · 选中无范围的造型作为默认。分格优先于章节，同级优先使用列表靠前的造型。", fontSize = 11.5.sp, color = HuangguoColors.TextMuted)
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
                                        label = { Text("${outfit.name} · 服装、年龄、伤势等") },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    VisualScopeField(outfit.scope, "留空作为常用造型") {
                                        updateOutfit(outfit.copy(scope = it))
                                    }
                                    BibleReferenceField("造型参考图", outfit.referenceImagePath, onPickImageForTarget) {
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
                    } else if (tabIndex == 1) {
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
                    } else if (tabIndex == 2) {
                        items(state.props, key = { "prop_${it.name.trim().lowercase()}" }) { prop ->
                            val propKey = prop.name.trim().lowercase()
                            fun update(next: ComicProp) {
                                state = state.copy(props = state.props.map { if (it.name.trim().lowercase() == propKey) next else it })
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(prop.name, fontWeight = FontWeight.Bold)
                                OutlinedTextField(prop.prompt, { update(prop.copy(prompt = it)) }, Modifier.fillMaxWidth(),
                                    label = { Text("材质、纹样、形状等特征") })
                                VisualScopeField(prop.scope, "留空时按画面描述或场景道具清单中的名称匹配") {
                                    update(prop.copy(scope = it))
                                }
                                BibleReferenceField("道具参考图", prop.referenceImagePath, onPickImageForTarget) {
                                    update(prop.copy(referenceImagePath = it))
                                }
                                TextButton(onClick = { state = state.copy(props = state.props - prop) }) { Text("移除道具") }
                            }
                        }
                    } else {
                        item {
                            Text("角色定妆、四视图和场景共用第一个已开启的全书画风包。分格优先采用指定范围的画风，同级取最靠前的包。云端生图会上传绑定的本地图，输入图片可能单独计费。",
                                fontSize = 12.sp, color = HuangguoColors.TextMuted)
                            if (state.stylePacks.none { it.enabled && it.scope.isBlank() }) {
                                OutlinedButton(
                                    enabled = !submission.busy,
                                    onClick = {
                                        val occupiedNames = state.stylePacks.map { it.name.lowercase() }.toSet()
                                        val uniqueName = generateSequence(1) { it + 1 }
                                            .map { suffix -> if (suffix == 1) "全书画风" else "全书画风_$suffix" }
                                            .first { candidate -> candidate.lowercase() !in occupiedNames }
                                        val starter = ComicStylePack(
                                            name = uniqueName,
                                            scope = "",
                                            prompt = defaultGlobalStylePrompt.trim().ifBlank { ComicArtStyle.ANIME_CEL.promptPrefix },
                                            enabled = true
                                        )
                                        state = state.copy(stylePacks = listOf(starter) + state.stylePacks)
                                    }
                                ) { Text("一键创建全书画风包（沿用当前项目画风）") }
                            }
                        }
                        items(state.stylePacks, key = { "style_${it.name.trim().lowercase()}" }) { pack ->
                            val packKey = pack.name.trim().lowercase()
                            fun update(next: ComicStylePack) {
                                state = state.copy(stylePacks = state.stylePacks.map { if (it.name.trim().lowercase() == packKey) next else it })
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(pack.name, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                    Switch(pack.enabled, { update(pack.copy(enabled = it)) })
                                }
                                VisualScopeField(pack.scope, "留空应用到全书") { update(pack.copy(scope = it)) }
                                OutlinedTextField(pack.prompt, { update(pack.copy(prompt = it)) }, Modifier.fillMaxWidth(),
                                    label = { Text("画风提示词（可仅绑定 1–3 张图）") })
                                OutlinedTextField(pack.negativePrompt, { update(pack.copy(negativePrompt = it)) }, Modifier.fillMaxWidth(),
                                    label = { Text("反向提示词（可选，避免杂质/崩坏）") })
                                if (pack.prompt.isBlank()) {
                                    Text("填入内置画风描述", fontSize = 12.sp, color = HuangguoColors.TextMuted)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ComicArtStyle.entries.forEach { preset ->
                                            WarmSelectablePill(preset.label, false) {
                                                update(pack.copy(prompt = preset.promptPrefix, negativePrompt = preset.negativePrompt))
                                            }
                                        }
                                    }
                                }
                                StyleAccentField(
                                    label = "限定点缀色板（逗号分隔 #RRGGBB，最多 6 个）",
                                    hexes = pack.accentPaletteHex,
                                    onChange = { update(pack.copy(accentPaletteHex = it)) }
                                )
                                Text(String.format(Locale.US, "画风权重：%.2f", pack.styleWeight.coerceIn(0f, 2f)),
                                    fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                Slider(
                                    value = pack.styleWeight.takeIf { it.isFinite() }?.coerceIn(0f, 2f) ?: 0.7f,
                                    valueRange = 0f..2f,
                                    onValueChange = { update(pack.copy(styleWeight = ((it * 20f).roundToInt() / 20f))) }
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    var loraWeightText by remember(pack.name, pack.loraWeight) {
                                        mutableStateOf(String.format(Locale.US, "%.2f", pack.loraWeight.takeIf { it.isFinite() } ?: 0.75f))
                                    }
                                    OutlinedTextField(
                                        value = pack.loraName,
                                        onValueChange = { update(pack.copy(loraName = it)) },
                                        modifier = Modifier.weight(1.7f),
                                        singleLine = true,
                                        label = { Text("画风 LoRA（ComfyUI 可选）") }
                                    )
                                    OutlinedTextField(
                                        value = loraWeightText,
                                        onValueChange = { raw ->
                                            loraWeightText = raw
                                            raw.toFloatOrNull()?.takeIf { it.isFinite() }?.let {
                                                update(pack.copy(loraWeight = it.coerceIn(-2f, 2f)))
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true,
                                        label = { Text("LoRA权重") }
                                    )
                                }
                                Text("默认后处理（灰阶 / 局部点缀色 / 暗角 / 纸纹）", fontSize = 12.sp, color = HuangguoColors.TextMuted)
                                val packPost = pack.tonePostProcess
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    WarmSelectablePill("不预设", packPost == null) { update(pack.copy(tonePostProcess = null)) }
                                    WarmSelectablePill("柔和灰阶", packPost?.mode == ComicToneMode.SOFT_GRAYSCALE) {
                                        update(pack.copy(tonePostProcess = ComicTonePostProcess(mode = ComicToneMode.SOFT_GRAYSCALE, contrast = 1.04f)))
                                    }
                                    WarmSelectablePill("灰阶点缀", packPost == ComicTonePostProcess.ILLUSTRATION_SPOT_COLOR) {
                                        update(pack.copy(tonePostProcess = ComicTonePostProcess.ILLUSTRATION_SPOT_COLOR))
                                    }
                                    WarmSelectablePill("暗调情绪", packPost == ComicTonePostProcess.DARK_EMOTIONAL) {
                                        update(pack.copy(tonePostProcess = ComicTonePostProcess.DARK_EMOTIONAL))
                                    }
                                    WarmSelectablePill("高反差黑白", packPost?.mode == ComicToneMode.MONO_HIGH_CONTRAST) {
                                        update(pack.copy(tonePostProcess = ComicTonePostProcess(mode = ComicToneMode.MONO_HIGH_CONTRAST, contrast = 1.32f)))
                                    }
                                }
                                if (packPost != null) {
                                    Text(
                                        String.format(
                                            Locale.US,
                                            "暗角 %.2f · 底端渐暗 %.2f · 纸纹 %.2f",
                                            packPost.vignetteStrength,
                                            packPost.bottomFadeDarkness,
                                            packPost.grainStrength
                                        ),
                                        fontSize = 11.sp,
                                        color = HuangguoColors.TextMuted
                                    )
                                    Slider(
                                        value = packPost.vignetteStrength.coerceIn(0f, 1f),
                                        valueRange = 0f..0.8f,
                                        onValueChange = { update(pack.copy(tonePostProcess = packPost.copy(vignetteStrength = it))) }
                                    )
                                    Slider(
                                        value = packPost.bottomFadeDarkness.coerceIn(0f, 1f),
                                        valueRange = 0f..0.8f,
                                        onValueChange = { update(pack.copy(tonePostProcess = packPost.copy(bottomFadeDarkness = it))) }
                                    )
                                    Slider(
                                        value = packPost.grainStrength.coerceIn(0f, 0.2f),
                                        valueRange = 0f..0.2f,
                                        onValueChange = { update(pack.copy(tonePostProcess = packPost.copy(grainStrength = it))) }
                                    )
                                }
                                repeat((pack.images.size + 1).coerceAtMost(3)) { index ->
                                    BibleReferenceField("画风图 ${index + 1}", pack.images.getOrNull(index).orEmpty(), onPickImageForTarget) { path ->
                                        val current = state.stylePacks.firstOrNull { it.name == pack.name } ?: return@BibleReferenceField
                                        if (current.images != pack.images) return@BibleReferenceField
                                        val images = current.images.toMutableList()
                                        when {
                                            path.isBlank() -> if (index in images.indices) images.removeAt(index)
                                            index == images.size -> images.add(path)
                                            else -> images[index] = path
                                        }
                                        proposals.remove(pack.name)
                                        update(current.copy(images = images.distinct()))
                                    }
                                }
                                val hasExtractor = onExtractStyleProfile != null || onExtractStyle != null
                                if (hasExtractor && pack.images.isNotEmpty()) {
                                    Text("提取会把这 ${pack.images.size} 张图发送给视觉质检模型，可能产生费用。结果可先编辑再采用。",
                                        fontSize = 12.sp, color = HuangguoColors.TextMuted)
                                    OutlinedButton(enabled = !submission.busy && proposals[pack.name] == null, onClick = {
                                        if (!submission.busy && extracting == null && proposals[pack.name] == null) {
                                            extracting = pack
                                            extractionJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                                try {
                                                    submission.submit("画风提取失败", {
                                                        val legacyExtract = onExtractStyle
                                                        if (onExtractStyleProfile != null) onExtractStyleProfile(pack.images)
                                                        else if (legacyExtract != null) ComicStyleExtractionDraft(prompt = legacyExtract(pack.images))
                                                        else error("未配置画风提取回调")
                                                    }) { result ->
                                                        if (state.stylePacks.any { it.name == pack.name && it.images == pack.images }) {
                                                            proposals[pack.name] = pack.images to result
                                                        }
                                                    }
                                                } finally { extracting = null }
                                            }
                                        }
                                    }) { Text("AI 提取画风") }
                                    val proposal = proposals[pack.name]?.takeIf { it.first == pack.images }
                                    if (proposal != null) {
                                        val draft = proposal.second
                                        OutlinedTextField(draft.prompt, { proposals[pack.name] = pack.images to draft.copy(prompt = it) },
                                            Modifier.fillMaxWidth(), label = { Text("提取画风提示词（尚未采用）") })
                                        OutlinedTextField(draft.negativePrompt, { proposals[pack.name] = pack.images to draft.copy(negativePrompt = it) },
                                            Modifier.fillMaxWidth(), label = { Text("提取反向提示词（可选）") })
                                        if (draft.toneProfile.isNotBlank() || draft.accentPaletteHex.isNotEmpty()) {
                                            Text(
                                                "建议色调：${draft.toneProfile.ifBlank { "未指定" }} · 权重 ${String.format(Locale.US, "%.2f", draft.suggestedStyleWeight)} · 点缀色 ${draft.accentPaletteHex.joinToString(" ").ifBlank { "无" }} · 纸纹 ${String.format(Locale.US, "%.2f", draft.suggestedGrain)} · 暗角 ${String.format(Locale.US, "%.2f", draft.suggestedVignette)}",
                                                fontSize = 11.5.sp,
                                                color = HuangguoColors.TextSecondary
                                            )
                                        }
                                        Row {
                                            TextButton(enabled = !submission.busy && draft.prompt.isNotBlank(), onClick = {
                                                val adoptedPost = tonePostProcessFromDraft(draft) ?: pack.tonePostProcess
                                                val adoptedPalette = if (draft.accentPaletteHex.isNotEmpty()) normalizeAccentHexes(draft.accentPaletteHex) else pack.accentPaletteHex
                                                update(
                                                    pack.copy(
                                                        prompt = draft.prompt.trim(),
                                                        negativePrompt = draft.negativePrompt.trim().ifBlank { pack.negativePrompt },
                                                        accentPaletteHex = adoptedPalette,
                                                        styleWeight = draft.suggestedStyleWeight.takeIf { it.isFinite() }?.coerceIn(0f, 2f) ?: pack.styleWeight,
                                                        tonePostProcess = adoptedPost
                                                    )
                                                )
                                                proposals.remove(pack.name)
                                            }) { Text(if (pack.prompt.isBlank()) "采用到草稿" else "覆盖草稿画风") }
                                            TextButton(onClick = { proposals.remove(pack.name) }) { Text("丢弃结果") }
                                        }
                                    }
                                }
                                TextButton(enabled = !submission.busy, onClick = {
                                    proposals.remove(pack.name)
                                    state = state.copy(stylePacks = state.stylePacks - pack)
                                }) { Text("移除画风包") }
                            }
                        }
                    }
                }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                extracting?.let { active ->
                    TextButton(onClick = { extractionJob?.cancel() }) { Text("正在提取「${active.name}」 · 取消提取") }
                }
                if (proposals.isNotEmpty()) Text("请先在画风锁中采用或丢弃提取结果：${proposals.keys.joinToString("、")}",
                    fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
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
                        enabled = !submission.busy && extracting == null && !invalidSeed && proposals.isEmpty(),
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
                        Text(if (extracting != null) "提取中…" else if (submission.busy) "保存中…" else "保存视觉圣经", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun tonePostProcessFromDraft(draft: ComicStyleExtractionDraft): ComicTonePostProcess? {
    val mode = when (draft.toneProfile.trim().lowercase(Locale.ROOT)) {
        "soft_grayscale" -> ComicToneMode.SOFT_GRAYSCALE
        "grayscale_spot_color" -> ComicToneMode.GRAYSCALE_SPOT_COLOR
        "mono_high_contrast" -> ComicToneMode.MONO_HIGH_CONTRAST
        else -> ComicToneMode.NONE
    }
    val grain = draft.suggestedGrain.takeIf { it.isFinite() }?.coerceIn(0f, 0.25f) ?: 0f
    val vignette = draft.suggestedVignette.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    return ComicTonePostProcess(
        mode = mode,
        vignetteStrength = vignette,
        grainStrength = grain
    ).takeIf { it.hasEffect() }
}

@Composable
private fun StyleAccentField(label: String, hexes: List<String>, onChange: (List<String>) -> Unit) {
    var raw by remember { mutableStateOf(hexes.joinToString(", ")) }
    var lastEmitted by remember { mutableStateOf(hexes) }
    LaunchedEffect(hexes) {
        if (hexes != lastEmitted) {
            lastEmitted = hexes
            raw = hexes.joinToString(", ")
        }
    }
    OutlinedTextField(
        value = raw,
        onValueChange = { input ->
            raw = input
            val parsed = normalizeAccentHexes(input.split(',', '，', ' '))
            lastEmitted = parsed
            onChange(parsed)
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label) }
    )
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
            ComicAsyncImage(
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

@Composable
private fun VisualScopeField(value: String, hint: String, onChange: (String) -> Unit) {
    val valid = validVisualScope(value)
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true, isError = !valid,
        label = { Text("生效范围") },
        supportingText = { Text(if (valid) "$hint。示例 1-3,5:2-4 表示第 1 至 3 章及第 5 章第 2 至 4 格。分话按原章号匹配。"
            else "请用章号或章号:格号，范围从 1 开始，例如 5:2-4") })
}
