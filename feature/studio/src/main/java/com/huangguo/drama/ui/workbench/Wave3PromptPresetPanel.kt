package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PromptPresetLibraryPanel(
    presets: List<PromptPresetUiItem>,
    episodeId: String,
    shots: List<StoryboardShot>,
    lockedShotIds: Set<String>,
    initiallyExpanded: Boolean = true,
    onApplyToSelectedShot: (shotId: String, preset: PromptPresetUiItem) -> Unit,
    onApplyToUnlockedShots: (preset: PromptPresetUiItem) -> Unit,
    onSaveCustomPreset: (name: String, category: String, promptSnippet: String) -> Unit,
    onDeleteCustomPreset: ((presetId: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var activeTab by remember { mutableIntStateOf(0) } // 0 = 内置预设, 1 = 自定义预设
    var showSaveForm by remember { mutableStateOf(false) }
    var presetNameInput by remember { mutableStateOf("") }
    var presetCategoryInput by remember { mutableStateOf("") }
    var presetPromptInput by remember { mutableStateOf("") }

    val builtInPresets = remember(presets) { presets.filter { it.isBuiltIn } }
    val customPresets = remember(presets) { presets.filter { !it.isBuiltIn } }
    val displayedPresets = if (activeTab == 0) builtInPresets else customPresets
    var selectedShotId by remember(episodeId) { mutableStateOf<String?>(null) }
    var deleteTarget by remember(episodeId) { mutableStateOf<PromptPresetUiItem?>(null) }
    var applyUnlockedTarget by remember(episodeId) { mutableStateOf<PromptPresetUiItem?>(null) }
    val availableShots = shots.filter { it.episodeId == episodeId && it.id !in lockedShotIds }
    val selectedShot = availableShots.firstOrNull { it.id == selectedShotId }
    val selectedLabel = selectedShot?.let { "第 ${it.shotIndex} 格" }.orEmpty()

    deleteTarget?.let { preset ->
        DestructiveActionDialog(
            title = "删除自定义预设？",
            message = "将删除自定义预设「${preset.name.ifBlank { "未命名预设" }}」。此操作无法撤销。",
            onDismiss = { deleteTarget = null },
            onConfirm = {
                deleteTarget = null
                if (customPresets.any { it.id == preset.id }) {
                    onDeleteCustomPreset?.invoke(preset.id)
                }
            }
        )
    }

    applyUnlockedTarget?.let { preset ->
        DestructiveActionDialog(
            title = "批量套用预设？",
            message = "将把预设「${preset.name.ifBlank { "未命名预设" }}」套用到本章未锁定的 ${availableShots.size} 格分镜。",
            onDismiss = { applyUnlockedTarget = null },
            onConfirm = {
                applyUnlockedTarget = null
                if (availableShots.isNotEmpty()) {
                    onApplyToUnlockedShots(preset)
                }
            },
            confirmLabel = "确认套用"
        )
    }

    Wave3CollapsiblePanelCard(
        title = "漫画画面预设库",
        subtitle = "将构图、光影与配色预设应用到单格或整章",
        icon = HuangguoIcons.Tune,
        countBadgeText = "${presets.size} 套预设",
        expanded = expanded,
        onToggleExpanded = { expanded = !expanded },
        cardTestTag = Wave3TestTags.PRESET_PANEL,
        headerTestTag = Wave3TestTags.PRESET_HEADER,
        contentTestTag = Wave3TestTags.PRESET_CONTENT,
        modifier = modifier
    ) {
        // 标签切换 + 保存自定义预设入口
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Wave3TabButton(
                label = "内置预设 (${builtInPresets.size})",
                selected = activeTab == 0,
                onClick = { activeTab = 0 },
                modifier = Modifier
                    .weight(1f)
                    .testTag(Wave3TestTags.PRESET_TAB_BUILTIN)
            )
            Wave3TabButton(
                label = "自定义预设 (${customPresets.size})",
                selected = activeTab == 1,
                onClick = { activeTab = 1 },
                modifier = Modifier
                    .weight(1f)
                    .testTag(Wave3TestTags.PRESET_TAB_CUSTOM)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        if (availableShots.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(availableShots, key = { it.id }) { shot ->
                    Wave3TabButton(
                        label = "第 ${shot.shotIndex} 格",
                        selected = selectedShot?.id == shot.id,
                        onClick = { selectedShotId = shot.id }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = when {
                    selectedShot != null -> "已选中$selectedLabel · ${selectedShot.visualPrompt}"
                    availableShots.isEmpty() -> "本章暂无未锁定的分镜"
                    else -> "请选择单格 · 本章未锁定 ${availableShots.size} 格"
                },
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = { showSaveForm = !showSaveForm },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = HuangguoColors.AccentSoftBg,
                    contentColor = HuangguoColors.MangoGold
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag(Wave3TestTags.PRESET_TOGGLE_SAVE_BTN)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (showSaveForm) "收起保存框" else "保存自定义预设",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // 保存自定义预设行内表单
        if (showSaveForm) {
            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(12.dp)
                    .testTag(Wave3TestTags.PRESET_SAVE_FORM),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "新建画面预设",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )

                OutlinedTextField(
                    value = presetNameInput,
                    onValueChange = { presetNameInput = it },
                    label = { Text("预设名称", fontSize = 12.sp) },
                    placeholder = { Text("水墨远山", fontSize = 12.sp) },
                    singleLine = true,
                    colors = wave3TextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(Wave3TestTags.PRESET_INPUT_NAME)
                )

                OutlinedTextField(
                    value = presetCategoryInput,
                    onValueChange = { presetCategoryInput = it },
                    label = { Text("分类标签", fontSize = 12.sp) },
                    placeholder = { Text("自定义预设", fontSize = 12.sp) },
                    singleLine = true,
                    colors = wave3TextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(Wave3TestTags.PRESET_INPUT_CATEGORY)
                )

                OutlinedTextField(
                    value = presetPromptInput,
                    onValueChange = { presetPromptInput = it },
                    label = { Text("画面提示词片段", fontSize = 12.sp) },
                    placeholder = { Text("近景浓墨，远山淡墨，云雾处留白", fontSize = 12.sp) },
                    maxLines = 3,
                    colors = wave3TextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(Wave3TestTags.PRESET_INPUT_PROMPT)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = {
                            val cleanName = presetNameInput.trim()
                            val cleanCategory = presetCategoryInput.trim().ifBlank { "自定义预设" }
                            val cleanPrompt = presetPromptInput.trim()
                            if (cleanName.isNotEmpty() && cleanPrompt.isNotEmpty()) {
                                onSaveCustomPreset(cleanName, cleanCategory, cleanPrompt)
                                presetNameInput = ""
                                presetCategoryInput = ""
                                presetPromptInput = ""
                                showSaveForm = false
                                activeTab = 1
                            }
                        },
                        enabled = presetNameInput.isNotBlank() && presetPromptInput.isNotBlank(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White,
                            disabledContainerColor = HuangguoColors.SurfaceElevated,
                            disabledContentColor = HuangguoColors.TextMuted
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier.testTag(Wave3TestTags.PRESET_CONFIRM_SAVE_BTN)
                    ) {
                        Text(
                            text = "确认保存预设",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 预设卡片列表（无嵌套 LazyColumn）
        if (displayedPresets.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(
                    text = if (activeTab == 0) {
                        "暂无内置画面预设。"
                    } else {
                        "暂无自定义预设，点击上方「保存自定义预设」添加常用的画面提示词。"
                    },
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                displayedPresets.forEach { preset ->
                    PromptPresetCard(
                        preset = preset,
                        selectedShotLabel = selectedLabel,
                        unlockedShotCount = availableShots.size,
                        onApplyToSelectedShot = { selectedShot?.let { onApplyToSelectedShot(it.id, preset) } },
                        onApplyToUnlockedShots = { if (availableShots.isNotEmpty()) applyUnlockedTarget = preset },
                        onDeleteCustomPreset = if (!preset.isBuiltIn && onDeleteCustomPreset != null) {
                            { deleteTarget = preset }
                        } else {
                            null
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PromptPresetCard(
    preset: PromptPresetUiItem,
    selectedShotLabel: String,
    unlockedShotCount: Int,
    onApplyToSelectedShot: () -> Unit,
    onApplyToUnlockedShots: () -> Unit,
    onDeleteCustomPreset: (() -> Unit)?
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(11.dp)
            .testTag("${Wave3TestTags.PRESET_ITEM_PREFIX}${preset.id}"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = preset.name.ifBlank { "未命名预设" },
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = preset.category.ifBlank { if (preset.isBuiltIn) "画面预设" else "自定义预设" },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                if (preset.cameraSpec.isNotBlank()) {
                    Text(
                        text = preset.cameraSpec,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            if (onDeleteCustomPreset != null) {
                OutlinedButton(
                    onClick = onDeleteCustomPreset,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = HuangguoColors.SurfaceCard,
                        contentColor = HuangguoColors.ErrorInk
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("${Wave3TestTags.PRESET_DELETE_PREFIX}${preset.id}")
                ) {
                    Text(text = "删除", fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        Text(
            text = preset.promptSnippet,
            color = HuangguoColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(
                onClick = onApplyToSelectedShot,
                enabled = selectedShotLabel.isNotBlank(),
                shape = RoundedCornerShape(9.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White,
                    disabledContainerColor = HuangguoColors.SurfaceElevated,
                    disabledContentColor = HuangguoColors.TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("${Wave3TestTags.PRESET_APPLY_SELECTED_PREFIX}${preset.id}")
            ) {
                Text(
                    text = if (selectedShotLabel.isNotBlank()) {
                        "套用到$selectedShotLabel"
                    } else {
                        "请选择单格"
                    },
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onApplyToUnlockedShots,
                enabled = unlockedShotCount > 0,
                shape = RoundedCornerShape(9.dp),
                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextPrimary,
                    disabledContainerColor = HuangguoColors.SurfaceElevated,
                    disabledContentColor = HuangguoColors.TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("${Wave3TestTags.PRESET_APPLY_UNLOCKED_PREFIX}${preset.id}")
            ) {
                Text(
                    text = "套用到本章未锁定的 $unlockedShotCount 格",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
