package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryMaintenanceDisclosureCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    activeLifecycleTab: ProjectLifecycleFilterTab,
    lifecycleCounts: ProjectLifecycleCounts,
    activeTags: List<String>,
    effectiveSelectedTag: String?,
    hasSearchQuery: Boolean,
    isImportingBackup: Boolean,
    isImportingPortableZip: Boolean,
    onSelectLifecycleTab: (ProjectLifecycleFilterTab) -> Unit,
    onSelectTag: (String?) -> Unit,
    onResetFilters: () -> Unit,
    onTriggerImportBackup: () -> Unit,
    onTriggerImportPortableZip: () -> Unit
) {
    val hasNonDefaultView = activeLifecycleTab != ProjectLifecycleFilterTab.ACTIVE || effectiveSelectedTag != null
    val summaryText = buildString {
        if (activeLifecycleTab != ProjectLifecycleFilterTab.ACTIVE) {
            append("当前：${activeLifecycleTab.label}")
            if (effectiveSelectedTag != null) {
                append(" · #$effectiveSelectedTag")
            }
        } else if (effectiveSelectedTag != null) {
            append("标签：#$effectiveSelectedTag")
        } else {
            append("置顶 ${lifecycleCounts.pinnedCount} · 归档 ${lifecycleCounts.archivedCount} · 回收站 ${lifecycleCounts.trashCount}")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(
                1.dp,
                if (expanded || hasNonDefaultView) {
                    HuangguoColors.MangoGold.copy(alpha = 0.4f)
                } else {
                    HuangguoColors.BorderSubtle
                },
                RoundedCornerShape(12.dp)
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleExpanded() }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "项目库维护与归档",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = summaryText,
                    color = if (hasNonDefaultView) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = if (expanded) "收起" else "展开",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起项目库维护与归档" else "展开项目库维护与归档",
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HuangguoColors.InsetSurface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Lifecycle view filter tabs (活跃 / 置顶 / 归档 / 回收站)
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(ProjectLifecycleFilterTab.entries, key = { it.name }) { tab ->
                        val selected = activeLifecycleTab == tab
                        val tabCount = lifecycleCounts.countFor(tab)
                        val isTrashTab = tab == ProjectLifecycleFilterTab.TRASH
                        val selectedBg = if (isTrashTab) HuangguoColors.CrimsonHot else HuangguoColors.MangoGold
                        val unselectedBorder = if (isTrashTab && tabCount > 0) {
                            HuangguoColors.CrimsonHot.copy(alpha = 0.45f)
                        } else {
                            HuangguoColors.BorderSubtle
                        }
                        val unselectedText = if (isTrashTab && tabCount > 0) {
                            HuangguoColors.CrimsonHot
                        } else {
                            HuangguoColors.TextSecondary
                        }
                        Text(
                            text = "${tab.label} ($tabCount)",
                            color = if (selected) Color.White else unselectedText,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) selectedBg else HuangguoColors.SurfaceCard)
                                .border(
                                    1.dp,
                                    if (selected) selectedBg else unselectedBorder,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectLifecycleTab(tab) }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                }

                // Tag filter chip row derived from all active tags across lifecycleRecords
                if (activeTags.isNotEmpty() && activeLifecycleTab != ProjectLifecycleFilterTab.TRASH) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "标签",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item(key = "all_tags_chip") {
                                val allSelected = effectiveSelectedTag == null
                                Text(
                                    text = "全部",
                                    color = if (allSelected) Color.White else HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (allSelected) HuangguoColors.SkyProcessing else HuangguoColors.SurfaceCard)
                                        .border(
                                            1.dp,
                                            if (allSelected) HuangguoColors.SkyProcessing else HuangguoColors.BorderSubtle,
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable { onSelectTag(null) }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                            items(activeTags, key = { it.lowercase() }) { tag ->
                                val isSelected = effectiveSelectedTag?.equals(tag, ignoreCase = true) == true
                                Text(
                                    text = "#$tag",
                                    color = if (isSelected) Color.White else HuangguoColors.SkyProcessing,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSelected) HuangguoColors.SkyProcessing else HuangguoColors.InfoSoftBg)
                                        .border(
                                            1.dp,
                                            HuangguoColors.SkyProcessing.copy(alpha = if (isSelected) 1f else 0.35f),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable { onSelectTag(if (isSelected) null else tag) }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                // Quick portable backup & library maintenance utilities
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (isImportingBackup) "备份导入中..." else "导入 JSON 备份",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.InfoSoftBg)
                            .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .clickable(enabled = !isImportingBackup) { onTriggerImportBackup() }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                    Text(
                        text = if (isImportingPortableZip) "工程包解包中..." else "导入便携工程包",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .clickable(enabled = !isImportingPortableZip) { onTriggerImportPortableZip() }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                    if (hasNonDefaultView || hasSearchQuery) {
                        Text(
                            text = "重置视图筛选",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                                .clickable { onResetFilters() }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun WorkbenchEmptyProjectsCard() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "还没有小说项目",
            color = HuangguoColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "点击右上角「新建小说项目」、上方长篇题材模板或「导入备份」即可一键立项",
            color = HuangguoColors.TextMuted,
            fontSize = 12.sp
        )
    }
}

@Composable
internal fun WorkbenchEmptyFilteredCard(
    trimmedSearchQuery: String,
    effectiveSelectedTag: String?,
    activeLifecycleTab: ProjectLifecycleFilterTab,
    onClearFilters: () -> Unit
) {
    val hasActiveFilters = trimmedSearchQuery.isNotEmpty() || effectiveSelectedTag != null
    val emptyTitle = when {
        trimmedSearchQuery.isNotEmpty() -> "未找到匹配「$trimmedSearchQuery」的书架项目"
        effectiveSelectedTag != null -> "「${activeLifecycleTab.label}」下暂无标签 #$effectiveSelectedTag 的项目"
        activeLifecycleTab == ProjectLifecycleFilterTab.PINNED -> "暂无已置顶项目"
        activeLifecycleTab == ProjectLifecycleFilterTab.ARCHIVED -> "暂无已归档项目"
        activeLifecycleTab == ProjectLifecycleFilterTab.TRASH -> "回收站为空"
        else -> "当前暂无活跃项目"
    }
    val emptyHint = when {
        hasActiveFilters -> null
        activeLifecycleTab == ProjectLifecycleFilterTab.PINNED -> "可在项目卡片右上角菜单中将常用项目置顶"
        activeLifecycleTab == ProjectLifecycleFilterTab.ARCHIVED -> "完结或暂存的项目可在菜单中归档收纳"
        activeLifecycleTab == ProjectLifecycleFilterTab.TRASH -> "移入回收站的项目会暂存于此，支持一键恢复或彻底删除"
        else -> "可切换到「已归档」或「回收站」查看历史项目"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = emptyTitle,
            color = HuangguoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!emptyHint.isNullOrBlank()) {
            Text(
                text = emptyHint,
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp
            )
        }
        if (hasActiveFilters) {
            Text(
                text = "清空筛选条件",
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .clickable { onClearFilters() }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}
