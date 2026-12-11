package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Wave-3 工作室可插拔面板统一测试标签，便于 Robolectric Compose UI 测试与主代理集成验收。
 */
object Wave3TestTags {
    // 面板 1：跨集连续性追踪
    const val CONTINUITY_PANEL = "wave3_continuity_panel"
    const val CONTINUITY_HEADER = "wave3_continuity_header"
    const val CONTINUITY_CONTENT = "wave3_continuity_content"
    const val CONTINUITY_WARNING_BADGE = "wave3_continuity_warning_badge"
    const val CONTINUITY_AUTO_EXTRACT_BTN = "wave3_continuity_auto_extract_btn"
    const val CONTINUITY_TOGGLE_ADD_BTN = "wave3_continuity_toggle_add_btn"
    const val CONTINUITY_ADD_FORM = "wave3_continuity_add_form"
    const val CONTINUITY_INPUT_SUBJECT = "wave3_continuity_input_subject"
    const val CONTINUITY_INPUT_DESC = "wave3_continuity_input_desc"
    const val CONTINUITY_INPUT_END_EPISODE = "wave3_continuity_input_end_episode"
    const val CONTINUITY_CONFIRM_ADD_BTN = "wave3_continuity_confirm_add_btn"
    const val CONTINUITY_CATEGORY_PREFIX = "wave3_continuity_cat_"
    const val CONTINUITY_ITEM_PREFIX = "wave3_continuity_item_"
    const val CONTINUITY_DELETE_PREFIX = "wave3_continuity_delete_"
    const val CONTINUITY_TOGGLE_ACTIVE_PREFIX = "wave3_continuity_toggle_active_"
    const val CONTINUITY_INACTIVE_BADGE_PREFIX = "wave3_continuity_inactive_badge_"

    // 面板 2：导演镜头光影预设库
    const val PRESET_PANEL = "wave3_preset_panel"
    const val PRESET_HEADER = "wave3_preset_header"
    const val PRESET_CONTENT = "wave3_preset_content"
    const val PRESET_TAB_BUILTIN = "wave3_preset_tab_builtin"
    const val PRESET_TAB_CUSTOM = "wave3_preset_tab_custom"
    const val PRESET_TOGGLE_SAVE_BTN = "wave3_preset_toggle_save_btn"
    const val PRESET_SAVE_FORM = "wave3_preset_save_form"
    const val PRESET_INPUT_NAME = "wave3_preset_input_name"
    const val PRESET_INPUT_CATEGORY = "wave3_preset_input_category"
    const val PRESET_INPUT_PROMPT = "wave3_preset_input_prompt"
    const val PRESET_CONFIRM_SAVE_BTN = "wave3_preset_confirm_save_btn"
    const val PRESET_ITEM_PREFIX = "wave3_preset_item_"
    const val PRESET_APPLY_SELECTED_PREFIX = "wave3_preset_apply_selected_"
    const val PRESET_APPLY_UNLOCKED_PREFIX = "wave3_preset_apply_unlocked_"
    const val PRESET_DELETE_PREFIX = "wave3_preset_delete_"

    // 面板 3：专业后期导出与多平台发行
    const val EXPORT_PANEL = "wave3_export_panel"
    const val EXPORT_HEADER = "wave3_export_header"
    const val EXPORT_CONTENT = "wave3_export_content"
    const val EXPORT_FCPXML_BTN = "wave3_export_fcpxml_btn"
    const val EXPORT_PROJECT_FCPXML_BTN = "wave3_export_project_fcpxml_btn"
    const val EXPORT_ASS_BTN = "wave3_export_ass_btn"
    const val EXPORT_BILINGUAL_BTN = "wave3_export_bilingual_btn"
    const val EXPORT_PUBLISH_PACK_BTN = "wave3_export_publish_pack_btn"
    const val EXPORT_STATUS_BANNER = "wave3_export_status_banner"
    const val EXPORT_PLATFORM_PREFIX = "wave5_platform_"
}

enum class ContinuityCategoryUi(val label: String) {
    COSTUME("服装"),
    INJURY("伤痕"),
    PROP("道具"),
    WEATHER("天气"),
    OTHER("其他")
}

data class ContinuityStateUiItem(
    val id: String,
    val category: ContinuityCategoryUi,
    val subject: String,
    val description: String,
    val startEpisodeIndex: Int = 1,
    val endEpisodeIndex: Int? = null,
    val isWarning: Boolean = false,
    val warningMessage: String = "",
    val isActive: Boolean = true
)

data class PromptPresetUiItem(
    val id: String,
    val name: String,
    val category: String = "电影光影",
    val promptSnippet: String,
    val cameraSpec: String = "",
    val isBuiltIn: Boolean = true
)

enum class ProExportActionUi(val label: String) {
    FCPXML_1_10("导出 FCPXML 1.10（达芬奇/FCP）"),
    FCPXML_MULTI_CHAPTER("全项目多章 FCPXML 1.10"),
    ASS_SUBTITLE("导出 ASS 样式字幕"),
    BILINGUAL_SRT_VTT("导出双语 SRT/VTT"),
    MULTI_PLATFORM_PUBLISH_PACK("生成多平台发行包（B站/YouTube/抖音/小红书）")
}

data class ProExportStatusUi(
    val isBusy: Boolean = false,
    val activeAction: ProExportActionUi? = null,
    val lastMessage: String = "",
    val lastOutputPath: String = "",
    val isError: Boolean = false
)

/**
 * 面板 1：跨集服化道 / 伤痕 / 道具 / 天气连续性追踪面板。
 * 采用纯 Column + FlowRow 排版，无内部纵向滚动容器，可安全嵌入任意 LazyColumn / 纵向滚动工作台。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContinuityTrackerPanel(
    currentEpisodeIndex: Int,
    activeStates: List<ContinuityStateUiItem>,
    warningCount: Int = activeStates.count { it.isWarning && it.isActive },
    warningSummary: String = "",
    isExtracting: Boolean = false,
    initiallyExpanded: Boolean = true,
    onAddState: (category: ContinuityCategoryUi, subject: String, description: String) -> Unit,
    onDeleteState: (stateId: String) -> Unit,
    onAutoExtractFromChapter: () -> Unit,
    onAddStateWithEndEpisode: ((category: ContinuityCategoryUi, subject: String, description: String, endEpisodeIndex: Int?) -> Unit)? = null,
    onToggleStateActive: ((stateId: String, nextActive: Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var showAddForm by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf(ContinuityCategoryUi.COSTUME) }
    var subjectInput by remember { mutableStateOf("") }
    var descriptionInput by remember { mutableStateOf("") }
    var endEpisodeInput by remember { mutableStateOf("") }
    val safeEpisodeIndex = currentEpisodeIndex.coerceAtLeast(1)
    val effectiveWarningCount = warningCount.coerceAtLeast(0)
    val activeEnabledCount = activeStates.count { it.isActive }

    Wave3CollapsiblePanelCard(
        title = "跨集连续性追踪",
        subtitle = "第 ${safeEpisodeIndex} 集生效状态 · 服化道 / 伤痕 / 道具 / 天气",
        icon = HuangguoIcons.History,
        countBadgeText = "${activeEnabledCount} 项生效",
        warningBadgeText = if (effectiveWarningCount > 0) "预警 $effectiveWarningCount" else null,
        warningBadgeTestTag = Wave3TestTags.CONTINUITY_WARNING_BADGE,
        expanded = expanded,
        onToggleExpanded = { expanded = !expanded },
        cardTestTag = Wave3TestTags.CONTINUITY_PANEL,
        headerTestTag = Wave3TestTags.CONTINUITY_HEADER,
        contentTestTag = Wave3TestTags.CONTINUITY_CONTENT,
        modifier = modifier
    ) {
        if (effectiveWarningCount > 0 && warningSummary.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.WarningSoftBg)
                    .border(
                        width = 1.dp,
                        color = HuangguoColors.FlameOrange.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = "连续性预警",
                    tint = HuangguoColors.WarningInk,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = warningSummary,
                    color = HuangguoColors.WarningInk,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        // 操作栏：自动抽取 + 手工新增切换
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onAutoExtractFromChapter,
                enabled = !isExtracting,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White,
                    disabledContainerColor = HuangguoColors.SurfaceElevated,
                    disabledContentColor = HuangguoColors.TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.testTag(Wave3TestTags.CONTINUITY_AUTO_EXTRACT_BTN)
            ) {
                Icon(
                    imageVector = HuangguoIcons.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isExtracting) "正在抽取正文状态..." else "从章节正文自动抽取",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = { showAddForm = !showAddForm },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextPrimary
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.testTag(Wave3TestTags.CONTINUITY_TOGGLE_ADD_BTN)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (showAddForm) "收起新增表单" else "新增状态",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // 行内折叠式新增表单
        if (showAddForm) {
            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(12.dp)
                    .testTag(Wave3TestTags.CONTINUITY_ADD_FORM),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "新增跨集连续性状态（自第 ${safeEpisodeIndex} 集起生效）",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ContinuityCategoryUi.entries.forEach { category ->
                        val selected = selectedCategory == category
                        Wave3SelectableChip(
                            text = category.label,
                            selected = selected,
                            onClick = { selectedCategory = category },
                            modifier = Modifier.testTag("${Wave3TestTags.CONTINUITY_CATEGORY_PREFIX}${category.name}")
                        )
                    }
                }

                OutlinedTextField(
                    value = subjectInput,
                    onValueChange = { subjectInput = it },
                    label = { Text("角色或场景主体", fontSize = 12.sp) },
                    placeholder = { Text("例如：林渊 / 雨夜古寺", fontSize = 12.sp) },
                    singleLine = true,
                    colors = wave3TextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(Wave3TestTags.CONTINUITY_INPUT_SUBJECT)
                )

                OutlinedTextField(
                    value = descriptionInput,
                    onValueChange = { descriptionInput = it },
                    label = { Text("状态详情（服化道/伤痕/道具/天气）", fontSize = 12.sp) },
                    placeholder = { Text("例如：左肩缠着渗血白绷带，手持玄铁断剑", fontSize = 12.sp) },
                    maxLines = 2,
                    colors = wave3TextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(Wave3TestTags.CONTINUITY_INPUT_DESC)
                )

                OutlinedTextField(
                    value = endEpisodeInput,
                    onValueChange = { raw ->
                        endEpisodeInput = raw.filter { it.isDigit() }.take(4)
                    },
                    label = { Text("结束集数（可选，留空表示持续生效）", fontSize = 12.sp) },
                    placeholder = { Text("例如：${safeEpisodeIndex + 2}（不小于第 ${safeEpisodeIndex} 集）", fontSize = 12.sp) },
                    singleLine = true,
                    colors = wave3TextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(Wave3TestTags.CONTINUITY_INPUT_END_EPISODE)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = {
                            val cleanSubject = subjectInput.trim()
                            val cleanDesc = descriptionInput.trim()
                            val parsedEndEpisode = endEpisodeInput.trim()
                                .toIntOrNull()
                                ?.takeIf { it >= safeEpisodeIndex }
                            if (cleanSubject.isNotEmpty() && cleanDesc.isNotEmpty()) {
                                if (onAddStateWithEndEpisode != null) {
                                    onAddStateWithEndEpisode(selectedCategory, cleanSubject, cleanDesc, parsedEndEpisode)
                                } else {
                                    onAddState(selectedCategory, cleanSubject, cleanDesc)
                                }
                                subjectInput = ""
                                descriptionInput = ""
                                endEpisodeInput = ""
                                showAddForm = false
                            }
                        },
                        enabled = subjectInput.isNotBlank() && descriptionInput.isNotBlank(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White,
                            disabledContainerColor = HuangguoColors.SurfaceElevated,
                            disabledContentColor = HuangguoColors.TextMuted
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier.testTag(Wave3TestTags.CONTINUITY_CONFIRM_ADD_BTN)
                    ) {
                        Text(
                            text = "保存连续性状态",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 当前集生效状态列表（无嵌套 LazyColumn）
        if (activeStates.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(
                    text = "当前第 ${safeEpisodeIndex} 集暂无生效的跨集连续性状态，可点击「从章节正文自动抽取」或「新增状态」建立追踪。",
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
                activeStates.forEach { item ->
                    ContinuityStateRowCard(
                        item = item,
                        onToggleActive = onToggleStateActive?.let { callback ->
                            { callback(item.id, !item.isActive) }
                        },
                        onDelete = { onDeleteState(item.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ContinuityStateRowCard(
    item: ContinuityStateUiItem,
    onToggleActive: (() -> Unit)? = null,
    onDelete: () -> Unit
) {
    val (pillBg, pillFg) = when (item.category) {
        ContinuityCategoryUi.COSTUME -> HuangguoColors.AccentSoftBg to HuangguoColors.MangoGold
        ContinuityCategoryUi.INJURY -> HuangguoColors.ErrorSoftBg to HuangguoColors.ErrorInk
        ContinuityCategoryUi.PROP -> HuangguoColors.InfoSoftBg to HuangguoColors.SkyProcessing
        ContinuityCategoryUi.WEATHER -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
        ContinuityCategoryUi.OTHER -> HuangguoColors.SurfaceElevated to HuangguoColors.TextSecondary
    }
    val spanLabel = if (item.endEpisodeIndex != null && item.endEpisodeIndex >= item.startEpisodeIndex) {
        "第${item.startEpisodeIndex}-${item.endEpisodeIndex}集"
    } else {
        "第${item.startEpisodeIndex}集起"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(
                width = 1.dp,
                color = if (item.isWarning) {
                    HuangguoColors.FlameOrange.copy(alpha = 0.45f)
                } else {
                    HuangguoColors.BorderSubtle
                },
                shape = RoundedCornerShape(12.dp)
            )
            .padding(10.dp)
            .testTag("${Wave3TestTags.CONTINUITY_ITEM_PREFIX}${item.id}"),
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
                    text = item.category.label,
                    color = pillFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(pillBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
                Text(
                    text = item.subject.ifBlank { "未命名主体" },
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = spanLabel,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1
                )
                if (!item.isActive) {
                    Text(
                        text = "已停用",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(5.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                            .testTag("${Wave3TestTags.CONTINUITY_INACTIVE_BADGE_PREFIX}${item.id}")
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (onToggleActive != null) {
                    OutlinedButton(
                        onClick = onToggleActive,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(
                            1.dp,
                            if (item.isActive) HuangguoColors.BorderSubtle else HuangguoColors.MangoGold.copy(alpha = 0.5f)
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (item.isActive) HuangguoColors.SurfaceCard else HuangguoColors.AccentSoftBg,
                            contentColor = if (item.isActive) HuangguoColors.TextSecondary else HuangguoColors.MangoGold
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("${Wave3TestTags.CONTINUITY_TOGGLE_ACTIVE_PREFIX}${item.id}")
                    ) {
                        Text(
                            text = if (item.isActive) "停用" else "重新启用",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                OutlinedButton(
                    onClick = onDelete,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = HuangguoColors.SurfaceCard,
                        contentColor = HuangguoColors.ErrorInk
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("${Wave3TestTags.CONTINUITY_DELETE_PREFIX}${item.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "删除状态",
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(text = "删除", fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        Text(
            text = item.description,
            color = if (item.isActive) HuangguoColors.TextSecondary else HuangguoColors.TextMuted,
            fontSize = 12.5.sp,
            lineHeight = 18.sp
        )

        if (item.isWarning) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(HuangguoColors.WarningSoftBg)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = HuangguoColors.WarningInk,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = item.warningMessage.ifBlank { "检测到跨集连续性潜在冲突，建议核对分镜提示词" },
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/**
 * 面板 2：导演镜头光影预设库面板。
 * 支持内置预设 / 自定义预设切换、一键套用到当前选中镜头或本集未锁定镜头，以及保存自定义预设。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PromptPresetLibraryPanel(
    presets: List<PromptPresetUiItem>,
    selectedShotLabel: String? = null,
    unlockedShotCount: Int = 0,
    initiallyExpanded: Boolean = true,
    onApplyToSelectedShot: (preset: PromptPresetUiItem) -> Unit,
    onApplyToUnlockedShots: (preset: PromptPresetUiItem) -> Unit,
    onSaveCustomPreset: (name: String, category: String, promptSnippet: String) -> Unit,
    onDeleteCustomPreset: ((presetId: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var activeTab by remember { mutableIntStateOf(0) } // 0 = 内置预设, 1 = 自定义预设
    var showSaveForm by remember { mutableStateOf(false) }
    var presetNameInput by remember { mutableStateOf("") }
    var presetCategoryInput by remember { mutableStateOf("自定义光影") }
    var presetPromptInput by remember { mutableStateOf("") }

    val builtInPresets = remember(presets) { presets.filter { it.isBuiltIn } }
    val customPresets = remember(presets) { presets.filter { !it.isBuiltIn } }
    val displayedPresets = if (activeTab == 0) builtInPresets else customPresets
    val safeUnlockedCount = unlockedShotCount.coerceAtLeast(0)
    val cleanSelectedLabel = selectedShotLabel?.trim().orEmpty()

    Wave3CollapsiblePanelCard(
        title = "导演镜头光影预设库",
        subtitle = "一键套用电影级景别、运镜与光影词组至单镜或全集",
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (cleanSelectedLabel.isNotEmpty()) {
                    "当前选中：$cleanSelectedLabel · 未锁定 $safeUnlockedCount 镜"
                } else {
                    "未选中单镜 · 本集未锁定 $safeUnlockedCount 镜"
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
                    text = "新建自定义镜头光影预设",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )

                OutlinedTextField(
                    value = presetNameInput,
                    onValueChange = { presetNameInput = it },
                    label = { Text("预设名称", fontSize = 12.sp) },
                    placeholder = { Text("例如：霓虹雨夜慢推", fontSize = 12.sp) },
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
                    singleLine = true,
                    colors = wave3TextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(Wave3TestTags.PRESET_INPUT_CATEGORY)
                )

                OutlinedTextField(
                    value = presetPromptInput,
                    onValueChange = { presetPromptInput = it },
                    label = { Text("镜头与光影提示词片段", fontSize = 12.sp) },
                    placeholder = { Text("例如：35mm 变形镜头，冷蓝顶光与暖琥珀逆光，缓慢推近特写", fontSize = 12.sp) },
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
                            val cleanCategory = presetCategoryInput.trim().ifBlank { "自定义光影" }
                            val cleanPrompt = presetPromptInput.trim()
                            if (cleanName.isNotEmpty() && cleanPrompt.isNotEmpty()) {
                                onSaveCustomPreset(cleanName, cleanCategory, cleanPrompt)
                                presetNameInput = ""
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
                        "暂无内置镜头光影预设。"
                    } else {
                        "暂无自定义预设，点击上方「保存自定义预设」即可沉淀专属导演光影模板。"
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
                        selectedShotLabel = cleanSelectedLabel,
                        unlockedShotCount = safeUnlockedCount,
                        onApplyToSelectedShot = { onApplyToSelectedShot(preset) },
                        onApplyToUnlockedShots = { onApplyToUnlockedShots(preset) },
                        onDeleteCustomPreset = if (!preset.isBuiltIn && onDeleteCustomPreset != null) {
                            { onDeleteCustomPreset(preset.id) }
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
                    text = preset.category.ifBlank { "光影" },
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
                        "套用到选中镜头（$selectedShotLabel）"
                    } else {
                        "套用到当前选中镜头"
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
                    text = "套用到本集未锁定镜头 ($unlockedShotCount)",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * 面板 3：专业后期导出与多平台发行面板。
 * 提供 FCPXML 1.10、ASS 样式字幕、双语 SRT/VTT 与多平台发行包四大入口与状态回显。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProExportAndPublishPanel(
    status: ProExportStatusUi = ProExportStatusUi(),
    canExport: Boolean = true,
    initiallyExpanded: Boolean = true,
    onExportFcpxml: () -> Unit,
    onExportAssSubtitle: () -> Unit,
    onExportBilingualSubtitles: () -> Unit,
    onGeneratePublishPack: () -> Unit,
    modifier: Modifier = Modifier,
    selectedPlatform: PublishPlatformPreset = PublishPlatformPreset.BILIBILI_1080P,
    onSelectPlatform: ((PublishPlatformPreset) -> Unit)? = null,
    onExportProjectFcpxml: (() -> Unit)? = null
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var deliveryFeedback by remember(status.lastOutputPath) { mutableStateOf<String?>(null) }
    var existingOutputFile by remember(status.lastOutputPath) { mutableStateOf<File?>(null) }
    LaunchedEffect(status.lastOutputPath) {
        existingOutputFile = resolveExistingOutputFileOnIo(status.lastOutputPath)
    }
    val actionsEnabled = canExport && !status.isBusy
    val statusBadge = when {
        status.isBusy -> "导出中..."
        status.isError -> "导出异常"
        status.lastMessage.isNotBlank() -> "已生成"
        else -> if (onExportProjectFcpxml != null) "5 项交付" else "4 项交付"
    }

    Wave3CollapsiblePanelCard(
        title = "专业后期导出与多平台发行",
        subtitle = "面向 DaVinci Resolve / Final Cut Pro 精剪与全平台宣发交付",
        icon = HuangguoIcons.Publish,
        countBadgeText = statusBadge,
        expanded = expanded,
        onToggleExpanded = { expanded = !expanded },
        cardTestTag = Wave3TestTags.EXPORT_PANEL,
        headerTestTag = Wave3TestTags.EXPORT_HEADER,
        contentTestTag = Wave3TestTags.EXPORT_CONTENT,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ProExportActionRow(
                title = ProExportActionUi.FCPXML_1_10.label,
                description = "输出含多轨时间码、分镜片段与音频对齐信息的 FCPXML 1.10 工程文件",
                icon = HuangguoIcons.MovieCreation,
                isPrimary = true,
                enabled = actionsEnabled,
                isActive = status.isBusy && status.activeAction == ProExportActionUi.FCPXML_1_10,
                onClick = onExportFcpxml,
                testTag = Wave3TestTags.EXPORT_FCPXML_BTN
            )

            if (onExportProjectFcpxml != null) {
                ProExportActionRow(
                    title = ProExportActionUi.FCPXML_MULTI_CHAPTER.label,
                    description = "将全项目已成片多章节按时间码顺序打包为单一 FCPXML 1.10 精剪工程",
                    icon = HuangguoIcons.MovieCreation,
                    isPrimary = false,
                    enabled = actionsEnabled,
                    isActive = status.isBusy && status.activeAction == ProExportActionUi.FCPXML_MULTI_CHAPTER,
                    onClick = onExportProjectFcpxml,
                    testTag = Wave3TestTags.EXPORT_PROJECT_FCPXML_BTN
                )
            }

            ProExportActionRow(
                title = ProExportActionUi.ASS_SUBTITLE.label,
                description = "按角色色标、描边阴影与电影安全区生成高级 ASS 样式字幕",
                icon = HuangguoIcons.Subtitles,
                isPrimary = false,
                enabled = actionsEnabled,
                isActive = status.isBusy && status.activeAction == ProExportActionUi.ASS_SUBTITLE,
                onClick = onExportAssSubtitle,
                testTag = Wave3TestTags.EXPORT_ASS_BTN
            )

            ProExportActionRow(
                title = ProExportActionUi.BILINGUAL_SRT_VTT.label,
                description = "同步导出中英双语 SRT 与 WebVTT (.vtt) 字幕文件，适配海外分发",
                icon = HuangguoIcons.Subtitles,
                isPrimary = false,
                enabled = actionsEnabled,
                isActive = status.isBusy && status.activeAction == ProExportActionUi.BILINGUAL_SRT_VTT,
                onClick = onExportBilingualSubtitles,
                testTag = Wave3TestTags.EXPORT_BILINGUAL_BTN
            )

            // Wave-5：多平台发行规格预设切换（紧贴发行包按钮上方）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "目标发行平台：${selectedPlatform.displayName}（${selectedPlatform.aspectRatio}）",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PublishPlatformPreset.entries.forEach { preset ->
                        val chipLabel = when (preset) {
                            PublishPlatformPreset.BILIBILI_1080P -> "B站 16:9"
                            PublishPlatformPreset.YOUTUBE_4K_READY -> "YouTube"
                            PublishPlatformPreset.DOUYIN_VERTICAL -> "抖音 9:16"
                            PublishPlatformPreset.XIAOHONGSHU_PORTRAIT -> "小红书 3:4"
                            PublishPlatformPreset.UNIVERSAL_ARCHIVE -> "通用归档"
                        }
                        Wave3SelectableChip(
                            text = chipLabel,
                            selected = selectedPlatform == preset,
                            onClick = { onSelectPlatform?.invoke(preset) },
                            modifier = Modifier.testTag("${Wave3TestTags.EXPORT_PLATFORM_PREFIX}${preset.name}")
                        )
                    }
                }
            }

            ProExportActionRow(
                title = ProExportActionUi.MULTI_PLATFORM_PUBLISH_PACK.label,
                description = "一键生成各平台标题、简介、标签话题、章节时间码与封面文案包",
                icon = HuangguoIcons.Publish,
                isPrimary = false,
                enabled = actionsEnabled,
                isActive = status.isBusy && status.activeAction == ProExportActionUi.MULTI_PLATFORM_PUBLISH_PACK,
                onClick = onGeneratePublishPack,
                testTag = Wave3TestTags.EXPORT_PUBLISH_PACK_BTN
            )
        }

        if (status.isBusy || status.lastMessage.isNotBlank() || status.lastOutputPath.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            val (bannerBg, bannerFg) = when {
                status.isBusy -> HuangguoColors.InfoSoftBg to HuangguoColors.SkyProcessing
                status.isError -> HuangguoColors.ErrorSoftBg to HuangguoColors.ErrorInk
                else -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(bannerBg)
                    .border(1.dp, bannerFg.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .testTag(Wave3TestTags.EXPORT_STATUS_BANNER),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val headline = when {
                    status.isBusy -> "正在执行：${status.activeAction?.label ?: "专业导出任务"}..."
                    status.lastMessage.isNotBlank() -> status.lastMessage
                    else -> "导出已完成"
                }
                Text(
                    text = headline,
                    color = bannerFg,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 17.sp
                )
                if (status.lastOutputPath.isNotBlank()) {
                    Text(
                        text = "输出位置：${status.lastOutputPath}",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val readyOutputFile = existingOutputFile
                if (!status.isBusy && readyOutputFile != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                ExportDeliveryHelper.shareFile(
                                    context = context,
                                    file = readyOutputFile,
                                    chooserTitle = "分享 ${readyOutputFile.name}"
                                ).onFailure { err ->
                                    deliveryFeedback = "系统分享失败：${err.message ?: "未知错误"}"
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = HuangguoColors.SurfaceCard,
                                contentColor = HuangguoColors.MangoGold
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(text = "系统分享", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val savedResult = withContext(Dispatchers.IO) {
                                        ExportDeliveryHelper.saveFileToPublicDownloads(context, readyOutputFile)
                                    }
                                    deliveryFeedback = savedResult.fold(
                                        onSuccess = { "已保存到下载目录：${readyOutputFile.name}" },
                                        onFailure = { err -> "保存到下载失败：${err.message ?: "未知错误"}" }
                                    )
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = HuangguoColors.SurfaceCard,
                                contentColor = HuangguoColors.TextPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(text = "保存到下载", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (!deliveryFeedback.isNullOrBlank()) {
                        Text(
                            text = deliveryFeedback.orEmpty(),
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProExportActionRow(
    title: String,
    description: String,
    icon: ImageVector,
    isPrimary: Boolean,
    enabled: Boolean,
    isActive: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val bgColor = when {
        !enabled -> HuangguoColors.SurfaceElevated
        isPrimary -> HuangguoColors.MangoGold
        else -> HuangguoColors.InsetSurface
    }
    val borderColor = when {
        isPrimary && enabled -> HuangguoColors.MangoGold
        else -> HuangguoColors.BorderSubtle
    }
    val titleColor = when {
        !enabled -> HuangguoColors.TextMuted
        isPrimary -> Color.White
        else -> HuangguoColors.TextPrimary
    }
    val descColor = when {
        !enabled -> HuangguoColors.TextMuted
        isPrimary -> Color.White.copy(alpha = 0.88f)
        else -> HuangguoColors.TextSecondary
    }
    val iconTint = when {
        !enabled -> HuangguoColors.TextMuted
        isPrimary -> Color.White
        else -> HuangguoColors.MangoGold
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (isPrimary && enabled) Color.White.copy(alpha = 0.16f)
                    else HuangguoColors.AccentSoftBg
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(17.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = if (isActive) "$title（处理中...）" else title,
                color = titleColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = description,
                color = descColor,
                fontSize = 11.5.sp,
                lineHeight = 15.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun Wave3CollapsiblePanelCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    countBadgeText: String,
    warningBadgeText: String? = null,
    warningBadgeTestTag: String? = null,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    cardTestTag: String,
    headerTestTag: String,
    contentTestTag: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp)
            .testTag(cardTestTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggleExpanded)
                .padding(vertical = 2.dp)
                .testTag(headerTestTag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.AccentSoftBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = title,
                            color = HuangguoColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = countBadgeText,
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = subtitle,
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!warningBadgeText.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .border(
                                width = 1.dp,
                                color = HuangguoColors.FlameOrange.copy(alpha = 0.35f),
                                shape = RoundedCornerShape(8.dp)
                            )
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                            .then(
                                if (warningBadgeTestTag != null) {
                                    Modifier.testTag(warningBadgeTestTag)
                                } else {
                                    Modifier
                                }
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = "连续性预警徽标",
                            tint = HuangguoColors.WarningInk,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = warningBadgeText,
                            color = HuangguoColors.WarningInk,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowUp
                    } else {
                        Icons.Rounded.KeyboardArrowDown
                    },
                    contentDescription = if (expanded) "收起面板" else "展开面板",
                    tint = HuangguoColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (expanded) {
            Spacer(modifier = Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(contentTestTag),
                content = content
            )
        }
    }
}

@Composable
private fun Wave3SelectableChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        color = if (selected) Color.White else HuangguoColors.TextSecondary,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
            .border(
                width = 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
private fun Wave3TabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.InsetSurface)
            .border(
                width = 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else HuangguoColors.TextSecondary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun wave3TextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    cursorColor = HuangguoColors.MangoGold,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    focusedContainerColor = HuangguoColors.SurfaceCard,
    unfocusedContainerColor = HuangguoColors.SurfaceCard
)

internal suspend fun resolveExistingOutputFileOnIo(outputPath: String): File? {
    val trimmed = outputPath.trim()
    if (trimmed.isEmpty()) return null
    return withContext(Dispatchers.IO) {
        File(trimmed).takeIf { it.exists() && it.isFile }
    }
}
