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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Warning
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
import com.huangguo.drama.data.ChapterOpeningContinuityChoice
import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * 面板 1：跨章服化道 / 伤痕 / 道具 / 天气连续性追踪面板。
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
    onCompactRedundant: (() -> Unit)? = null,
    onClearAuto: (() -> Unit)? = null,
    previousEpisodeEndStates: List<ActiveContinuityState> = emptyList(),
    onApplyOpeningChoice: ((ChapterOpeningContinuityChoice) -> Unit)? = null,
    onSolidifyArcBaseline: ((label: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var showAddForm by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf(ContinuityCategoryUi.COSTUME) }
    var subjectInput by remember { mutableStateOf("") }
    var descriptionInput by remember { mutableStateOf("") }
    var endEpisodeInput by remember { mutableStateOf("") }
    val safeEpisodeIndex = currentEpisodeIndex.coerceAtLeast(1)
    val parsedEndEpisode = endEpisodeInput.trim().toIntOrNull()
    val invalidEndEpisode = endEpisodeInput.isNotBlank() &&
        (parsedEndEpisode == null || parsedEndEpisode < safeEpisodeIndex || onAddStateWithEndEpisode == null)
    val effectiveWarningCount = warningCount.coerceAtLeast(0)
    val scopedStates = remember(activeStates, safeEpisodeIndex) {
        activeStates.filter { item ->
            item.startEpisodeIndex <= safeEpisodeIndex &&
                (item.endEpisodeIndex == null || safeEpisodeIndex <= item.endEpisodeIndex)
        }
    }
    val activeEnabledCount = scopedStates.count { it.isActive }
    var showAll by remember(currentEpisodeIndex) { mutableStateOf(false) }
    val displayedStates = if (showAll) activeStates else scopedStates
    var visibleLimit by remember(currentEpisodeIndex, showAll) { mutableIntStateOf(30) }
    val autoCount = remember(activeStates) { activeStates.count { it.isAuto } }
    var confirmCleanup by remember(currentEpisodeIndex, activeStates) { mutableStateOf(false) }
    if (confirmCleanup && onCompactRedundant != null) {
        DestructiveActionDialog(
            title = "清理整个项目的连续性记录？",
            message = "将合并同章完全重复的自动或旧版记录，并把自动抽取的道具、天气和场景状态收敛为仅当章生效。手工记录、停用记录和不同描述会保留。",
            onDismiss = { confirmCleanup = false },
            onConfirm = {
                confirmCleanup = false
                if (!isExtracting) onCompactRedundant()
            }
        )
    }
    var confirmClearAuto by remember(currentEpisodeIndex, activeStates) { mutableStateOf(false) }
    if (confirmClearAuto && onClearAuto != null) {
        DestructiveActionDialog(
            title = "清空全部自动抽取记录？",
            message = "将删除整个项目中全部 $autoCount 条自动抽取记录，手工新增和旧版记录会完整保留。",
            onDismiss = { confirmClearAuto = false },
            onConfirm = {
                confirmClearAuto = false
                if (!isExtracting) onClearAuto()
            }
        )
    }
    var deleteTarget by remember(currentEpisodeIndex) { mutableStateOf<ContinuityStateUiItem?>(null) }
    deleteTarget?.let { item ->
        DestructiveActionDialog(
            title = "删除连续性状态？",
            message = "将删除「${item.subject}」的${item.category.label}记录。需要暂时停用时，可使用停用按钮保留记录。",
            onDismiss = { deleteTarget = null },
            onConfirm = {
                deleteTarget = null
                if (activeStates.any { it.id == item.id }) onDeleteState(item.id)
            }
        )
    }

    Wave3CollapsiblePanelCard(
        title = "跨章连续性追踪",
        subtitle = "第 ${safeEpisodeIndex} 章生效状态 · 服化道 / 伤痕 / 道具 / 天气",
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
        if (onApplyOpeningChoice != null && previousEpisodeEndStates.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "章首承接上一章（待承接 ${previousEpisodeEndStates.size} 项）",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChapterOpeningContinuityChoice.entries.forEach { choice ->
                        OutlinedButton(
                            onClick = { onApplyOpeningChoice(choice) },
                            enabled = !isExtracting,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = HuangguoColors.SurfaceCard,
                                contentColor = HuangguoColors.TextPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(text = choice.label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (onSolidifyArcBaseline != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = { onSolidifyArcBaseline("第${safeEpisodeIndex}话末固化基线") },
                    enabled = !isExtracting,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = HuangguoColors.SurfaceCard,
                        contentColor = HuangguoColors.TextPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "固化为新阶段基线（Season Rebase）",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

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

            if (onCompactRedundant != null && activeStates.isNotEmpty()) {
                OutlinedButton(
                    onClick = { confirmCleanup = true },
                    enabled = !isExtracting,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = HuangguoColors.WarningSoftBg,
                        contentColor = HuangguoColors.WarningInk
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "清理重复记录",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (onClearAuto != null && autoCount > 0) {
                OutlinedButton(
                    onClick = { confirmClearAuto = true },
                    enabled = !isExtracting,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, HuangguoColors.ErrorInk.copy(alpha = 0.35f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = HuangguoColors.ErrorSoftBg,
                        contentColor = HuangguoColors.ErrorInk
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "清空自动记录 ($autoCount)",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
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
                    text = "新增跨章连续性状态（自第 ${safeEpisodeIndex} 章起生效）",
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
                    label = { Text("结束章数（可选，留空表示持续生效）", fontSize = 12.sp) },
                    placeholder = { Text("例如：${safeEpisodeIndex + 2}（不小于第 ${safeEpisodeIndex} 章）", fontSize = 12.sp) },
                    enabled = onAddStateWithEndEpisode != null,
                    isError = invalidEndEpisode,
                    supportingText = if (invalidEndEpisode) {
                        { Text("结束章数不能早于第 ${safeEpisodeIndex} 章") }
                    } else null,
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
                            if (cleanSubject.isNotEmpty() && cleanDesc.isNotEmpty() && !invalidEndEpisode) {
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
                        enabled = subjectInput.isNotBlank() && descriptionInput.isNotBlank() && !invalidEndEpisode,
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

        // Inverted and out-of-range records may never match a selected episode.
        if (activeStates.size > scopedStates.size || showAll) {
            OutlinedButton(onClick = { showAll = !showAll }) {
                Text(if (showAll) "仅看第 ${safeEpisodeIndex} 章" else "管理全部记录（${activeStates.size}）")
            }
        }
        if (displayedStates.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(
                    text = "当前第 ${safeEpisodeIndex} 章暂无生效的跨章连续性状态，可点击「从章节正文自动抽取」或「新增状态」建立追踪。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
            }
        } else {
            val visibleStates = displayedStates.take(visibleLimit)
            val remainingCount = (displayedStates.size - visibleStates.size).coerceAtLeast(0)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                visibleStates.forEach { item ->
                    ContinuityStateRowCard(
                        item = item,
                        onToggleActive = onToggleStateActive?.let { callback ->
                            { callback(item.id, !item.isActive) }
                        },
                        onDelete = { deleteTarget = item }
                    )
                }
                if (remainingCount > 0) {
                    OutlinedButton(
                        onClick = { visibleLimit += 30 },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = HuangguoColors.SurfaceCard,
                            contentColor = HuangguoColors.TextSecondary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "展开更多（剩余 $remainingCount 条）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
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
        "第${item.startEpisodeIndex}-${item.endEpisodeIndex}章"
    } else {
        "第${item.startEpisodeIndex}章起"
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
                if (item.isAuto) {
                    Text(
                        text = "自动",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(5.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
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
                    text = item.warningMessage.ifBlank { "检测到跨章连续性潜在冲突，建议核对分镜提示词" },
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
