package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors

internal data class ShotSceneGroup(
    val key: String,
    val sceneId: String,
    val sceneName: String,
    val shots: List<StoryboardShot>,
    val startShotIndex: Int,
    val endShotIndex: Int,
    val completedCount: Int,
    val failedCount: Int,
    val lockedCount: Int
) {
    val rangeLabel: String
        get() = if (startShotIndex == endShotIndex) "#$startShotIndex" else "#$startShotIndex-#$endShotIndex"

    val progressFraction: Float
        get() = if (shots.isEmpty()) 0f else (completedCount.toFloat() / shots.size.toFloat()).coerceIn(0f, 1f)
}

internal fun groupShotsByConsecutiveScene(
    shots: List<StoryboardShot>,
    scenes: List<SceneAsset>,
    lockedShotIds: Set<String>
): List<ShotSceneGroup> {
    if (shots.isEmpty()) return emptyList()
    val sceneNamesById = scenes.associate { it.id.trim() to it.name.trim() }
    val groups = mutableListOf<ShotSceneGroup>()
    var runStart = 0
    while (runStart < shots.size) {
        val currentSceneId = shots[runStart].sceneId.trim()
        var runEnd = runStart + 1
        while (runEnd < shots.size && shots[runEnd].sceneId.trim() == currentSceneId) {
            runEnd++
        }
        val runSlice = shots.subList(runStart, runEnd)
        val sceneName = when {
            currentSceneId.isEmpty() -> "未指定场景"
            else -> sceneNamesById[currentSceneId]?.takeIf { it.isNotEmpty() } ?: "未知场景"
        }
        val segments = if (runSlice.size > 20) runSlice.chunked(15) else listOf(runSlice)
        segments.forEachIndexed { segIdx, slice ->
            val runIndex = groups.size
            val segmentLabel = if (segments.size > 1) "$sceneName · 第${segIdx + 1}段" else sceneName
            groups.add(
                ShotSceneGroup(
                    key = "scene_group_${runIndex}_${currentSceneId.ifEmpty { "none" }}_${slice.first().id}",
                    sceneId = currentSceneId,
                    sceneName = segmentLabel,
                    shots = slice,
                    startShotIndex = slice.first().shotIndex,
                    endShotIndex = slice.last().shotIndex,
                    completedCount = slice.count { it.status == ShotStatus.COMPLETED },
                    failedCount = slice.count { it.status == ShotStatus.FAILED },
                    lockedCount = slice.count { it.id in lockedShotIds }
                )
            )
        }
        runStart = runEnd
    }
    return groups
}

@Composable
internal fun SceneGroupToolbar(
    groupCount: Int,
    shotCount: Int,
    allCollapsed: Boolean,
    hasActiveGroup: Boolean,
    onCollapseAll: () -> Unit,
    onExpandAll: () -> Unit,
    onFocusActiveGroup: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "共 $groupCount 个场次 · $shotCount 镜",
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (hasActiveGroup) {
            ChipButton(
                label = "仅展当前",
                selected = false,
                onClick = onFocusActiveGroup
            )
        }
        ChipButton(
            label = if (allCollapsed) "全部展开" else "全部折叠",
            selected = allCollapsed,
            onClick = if (allCollapsed) onExpandAll else onCollapseAll
        )
    }
}

@Composable
internal fun SceneGroupHeaderCard(
    group: ShotSceneGroup,
    isExpanded: Boolean,
    onToggle: () -> Unit
) {
    val allDone = group.completedCount == group.shots.size && group.shots.isNotEmpty()
    val hasFailed = group.failedCount > 0
    val borderColor = when {
        hasFailed -> HuangguoColors.CrimsonHot.copy(alpha = 0.4f)
        allDone -> HuangguoColors.EmeraldDone.copy(alpha = 0.35f)
        isExpanded -> HuangguoColors.MangoGold.copy(alpha = 0.3f)
        else -> HuangguoColors.BorderSubtle
    }
    val bgColor = if (isExpanded) HuangguoColors.SurfaceElevated else HuangguoColors.SurfaceCard

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${group.sceneName} · ${group.rangeLabel}",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val metaText = buildString {
                    append("已完成 ${group.completedCount}/${group.shots.size}")
                    if (hasFailed) append(" · 失败 ${group.failedCount}")
                    if (group.lockedCount > 0) append(" · 已锁 ${group.lockedCount}")
                }
                Text(
                    text = metaText,
                    color = when {
                        hasFailed -> HuangguoColors.CrimsonHot
                        allDone -> HuangguoColors.EmeraldDone
                        else -> HuangguoColors.TextMuted
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (isExpanded) "收起" else "展开",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            Icon(
                imageVector = if (isExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (isExpanded) "收起场次" else "展开场次",
                tint = HuangguoColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(HuangguoColors.BorderSubtle)
        ) {
            if (group.progressFraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(group.progressFraction)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            when {
                                hasFailed -> HuangguoColors.CrimsonHot
                                allDone -> HuangguoColors.EmeraldDone
                                else -> HuangguoColors.MangoGold
                            }
                        )
                )
            }
        }
    }
}
