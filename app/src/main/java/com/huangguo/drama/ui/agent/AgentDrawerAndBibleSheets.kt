package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import com.huangguo.drama.agent.AgentSessionSummary
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal fun resolveAgentImageModel(rawPathOrUrl: String?): Any? {
    val trimmed = rawPathOrUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return when {
        trimmed.startsWith("/") -> File(trimmed)
        trimmed.startsWith("file://", ignoreCase = true) -> {
            val decoded = runCatching { android.net.Uri.parse(trimmed).path }.getOrNull()
                ?: trimmed.removePrefix("file://")
            if (decoded.isNotBlank()) File(decoded) else null
        }
        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) -> trimmed
        else -> File(trimmed)
    }
}

private fun drawerCalendarDayDiff(epochMs: Long): Int {
    if (epochMs <= 0L) return 0
    fun startOfDay(millis: Long): Long = Calendar.getInstance().apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val diffMs = startOfDay(System.currentTimeMillis()) - startOfDay(epochMs)
    return (diffMs / 86_400_000.0).roundToInt()
}

private fun drawerGroupLabel(epochMs: Long): String {
    val dayDiff = drawerCalendarDayDiff(epochMs)
    return when {
        dayDiff <= 0 -> "今天"
        dayDiff == 1 -> "昨天"
        dayDiff <= 7 -> "7 天内"
        else -> "更早"
    }
}

private fun formatDrawerTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "刚刚"
    val now = System.currentTimeMillis()
    if (now >= epochMs && now - epochMs < 60_000L) return "刚刚"
    val dayDiff = drawerCalendarDayDiff(epochMs)
    return runCatching {
        when {
            dayDiff <= 0 -> SimpleDateFormat("HH:mm", Locale.US).format(Date(epochMs))
            dayDiff == 1 -> "昨天"
            else -> SimpleDateFormat("MM-dd", Locale.US).format(Date(epochMs))
        }
    }.getOrDefault("刚刚")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AgentBookshelfDrawerContent(
    projects: List<DramaProject>,
    activeProjectId: String?,
    episodes: List<Episode>,
    onSelectProject: (String) -> Unit,
    onCreateNewNovelChat: () -> Unit,
    onPlayVideo: (String) -> Unit,
    onMergeLongFilm: () -> Unit,
    onOpenLegacyStudio: (() -> Unit)? = null,
    onCloseDrawer: () -> Unit,
    modifier: Modifier = Modifier,
    validExports: List<Episode>,
    visible: Boolean,
    activeSessionId: String,
    historyRevision: Long,
    searchSessions: suspend (String) -> List<AgentSessionSummary>,
    onLoadSession: (String) -> Unit,
    onDeleteSessions: (List<String>) -> Unit,
    onNewProjectSession: () -> Unit,
    onOpenModelSettings: (() -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var pendingDeleteIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingDeleteLabel by remember { mutableStateOf("") }
    var showQuickCleanDialog by remember { mutableStateOf(false) }

    var history by remember { mutableStateOf<List<AgentSessionSummary>>(emptyList()) }
    var showBooks by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(searchQuery, activeSessionId, historyRevision, projects, showBooks, visible) {
        if (visible && !showBooks) {
            if (searchQuery.isNotEmpty()) kotlinx.coroutines.delay(180)
            history = searchSessions(searchQuery)
        }
    }
    val groupedSessions = remember(history) {
        val order = listOf("今天", "昨天", "7 天内", "更早")
        val map = history.groupBy { drawerGroupLabel(it.updatedAtMs) }
        order.mapNotNull { label -> map[label]?.let { label to it } }
    }
    val completedEpisodes = validExports.sortedBy { it.episodeNumber }

    ModalDrawerSheet(
        drawerContainerColor = HuangguoColors.ObsidianBg,
        drawerContentColor = HuangguoColors.TextPrimary,
        modifier = modifier.widthIn(max = 316.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            // 1. 顶部标题栏（对齐 NativeChatDrawer）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (showBooks) "小说书架" else "会话历史",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Text(
                        text = if (showBooks) "${projects.size} 部小说" else "${history.size} 段对话",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                }
                IconButton(onClick = onCloseDrawer, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭抽屉",
                        tint = HuangguoColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (!selectionMode) Row {
                TextButton(onClick = { showBooks = !showBooks; searchQuery = "" }) {
                    Text(if (showBooks) "返回会话" else "小说书架")
                }
                if (!activeProjectId.isNullOrBlank()) TextButton(onClick = { onNewProjectSession(); onCloseDrawer() }) {
                    Text("本书新对话")
                }
            }
            // 2. 暖纸搜索框
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = HuangguoColors.TextMuted,
                    modifier = Modifier.size(16.dp)
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = if (showBooks) "搜索小说…" else "搜索会话正文或标题…",
                            color = HuangguoColors.TextMuted,
                            fontSize = 13.sp,
                            maxLines = 1
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it; selectedIds = emptySet() },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.sp
                        ),
                        cursorBrush = SolidColor(HuangguoColors.MangoGold),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清除搜索",
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable { searchQuery = "" }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 3. 常规操作行 / 多选批量操作栏
            if (!selectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.MangoGold)
                            .clickable {
                                onCreateNewNovelChat()
                                onCloseDrawer()
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "新建对话",
                            color = Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (!showBooks && history.isNotEmpty()) {
                        Text(
                            text = "多选",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SandContainer)
                                .clickable {
                                    selectionMode = true
                                    selectedIds = emptySet()
                                }
                                .padding(horizontal = 11.dp, vertical = 8.dp)
                        )
                        Text(
                            text = "清理",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SandContainer)
                                .clickable { showQuickCleanDialog = true }
                                .padding(horizontal = 11.dp, vertical = 8.dp)
                        )
                    }
                }
            } else {
                val allVisibleIds = history.map { it.sessionId }.toSet()
                val allSelected = allVisibleIds.isNotEmpty() && allVisibleIds.all { it in selectedIds }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.SandContainer)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "已选 ${selectedIds.size}",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (allSelected) "取消全选" else "全选",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            selectedIds = if (allSelected) emptySet() else allVisibleIds
                        }
                    )
                    Text(
                        text = if (selectedIds.isNotEmpty()) "删除(${selectedIds.size})" else "删除",
                        color = if (selectedIds.isNotEmpty()) HuangguoColors.CrimsonHot else HuangguoColors.TextMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(enabled = selectedIds.isNotEmpty()) {
                            pendingDeleteIds = selectedIds.toList()
                            pendingDeleteLabel = "确定删除已选中的 ${selectedIds.size} 段会话吗？"
                        }
                    )
                    Text(
                        text = "完成",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable {
                            selectionMode = false
                            selectedIds = emptySet()
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = HuangguoColors.BorderSubtle)

            // 4. 分组会话列表（今天 / 昨天 / 7 天内 / 更早）
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (showBooks) {
                    items(projects.filter { it.title.contains(searchQuery.trim(), ignoreCase = true) ||
                        it.genre.label.contains(searchQuery.trim(), ignoreCase = true) }, key = { "book_${it.id}" }) { book ->
                        TextButton(onClick = { onSelectProject(book.id); onCloseDrawer() }) {
                            Text("${book.title} · ${book.aspectRatio}")
                        }
                    }
                } else if (history.isEmpty()) {
                    item(key = "empty_projects") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = if (searchQuery.isBlank()) "暂无会话" else "没有匹配的会话",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "点击「新建对话」或在底部点「+」导入 TXT / EPUB 小说即可开始创作。",
                                color = HuangguoColors.TextMuted,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                    }
                } else {
                    groupedSessions.forEach { (groupLabel, groupItems) ->
                        item(key = "group_$groupLabel") {
                            Text(
                                text = groupLabel,
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp)
                            )
                        }
                        items(groupItems, key = { it.sessionId }) { session ->
                            val isActive = session.sessionId == activeSessionId
                            val isChecked = session.sessionId in selectedIds
                            val cardBg = when {
                                selectionMode && isChecked -> HuangguoColors.AccentSoftBg
                                isActive -> HuangguoColors.AccentSoftBg
                                else -> HuangguoColors.SurfaceCard
                            }
                            val cardBorder = when {
                                selectionMode && isChecked -> HuangguoColors.MangoGold
                                isActive -> HuangguoColors.MangoGold.copy(alpha = 0.65f)
                                else -> HuangguoColors.BorderSubtle
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(cardBg)
                                    .border(1.dp, cardBorder, RoundedCornerShape(14.dp))
                                    .combinedClickable(
                                        onClick = {
                                            if (selectionMode) {
                                                selectedIds = if (isChecked) {
                                                    selectedIds - session.sessionId
                                                } else {
                                                    selectedIds + session.sessionId
                                                }
                                            } else {
                                                onLoadSession(session.sessionId)
                                                onCloseDrawer()
                                            }
                                        },
                                        onLongClick = {
                                            selectionMode = true
                                            selectedIds = selectedIds + session.sessionId
                                        }
                                    )
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (selectionMode) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = null,
                                            tint = if (isChecked) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Text(
                                        text = session.projectTitle.ifBlank { "未命名会话" },
                                        color = if (isActive) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (isActive && episodes.isNotEmpty()) {
                                        Text(
                                            text = "${episodes.size} 章",
                                            color = HuangguoColors.MangoGold,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(HuangguoColors.SurfaceCard)
                                                .padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (!selectionMode) {
                                        IconButton(
                                            onClick = {
                                                pendingDeleteIds = listOf(session.sessionId)
                                                pendingDeleteLabel = "确定要删除「${session.projectTitle.ifBlank { "未命名会话" }}」吗？仅删除此会话，保留作品及其素材。"
                                            },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Delete,
                                                contentDescription = "删除会话",
                                                tint = HuangguoColors.TextMuted,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    DrawerMetaPill(text = "${session.messageCount} 条消息")
                                    Text(session.lastMessagePreview, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(2f), fontSize = 11.sp)
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(
                                        text = formatDrawerTimestamp(session.updatedAtMs),
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }

                // 已成片章节快捷入口
                if (completedEpisodes.isNotEmpty()) {
                    item(key = "section_completed_videos") {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "已成片章节 (${completedEpisodes.size})",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }

                    items(completedEpisodes, key = { "video_${it.id}" }) { ep ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .clickable {
                                    onPlayVideo(ep.exportedVideoPath)
                                    onCloseDrawer()
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(HuangguoColors.SuccessSoftBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "播放",
                                    tint = HuangguoColors.EmeraldDone,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "第 ${ep.episodeNumber} 章 · ${ep.title.ifBlank { "未命名章节" }}",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "点击立即播放成片",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }

                    item(key = "merge_long_film_button") {
                        OutlinedButton(
                            onClick = {
                                onMergeLongFilm()
                                onCloseDrawer()
                            },
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, HuangguoColors.MangoGold),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = HuangguoColors.MangoGold,
                                containerColor = HuangguoColors.SurfaceCard
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.VideoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "合并整部长片 (${completedEpisodes.size} 章)",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // 5. 底部快捷入口条（模型 / 队列 / 工作台）
            if (onOpenModelSettings != null || onOpenQueue != null || onOpenLegacyStudio != null) {
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (onOpenModelSettings != null) {
                        DrawerFooterChip(
                            label = "模型",
                            onClick = {
                                onCloseDrawer()
                                onOpenModelSettings()
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (onOpenQueue != null) {
                        DrawerFooterChip(
                            label = "队列",
                            onClick = {
                                onCloseDrawer()
                                onOpenQueue()
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (onOpenLegacyStudio != null) {
                        DrawerFooterChip(
                            label = "工作台",
                            onClick = {
                                onCloseDrawer()
                                onOpenLegacyStudio()
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }

    if (showQuickCleanDialog) {
        val otherIds = history.filter { it.sessionId != activeSessionId }.map { it.sessionId }
        val oldIds = history.filter {
            it.sessionId != activeSessionId && it.updatedAtMs > 0L && drawerCalendarDayDiff(it.updatedAtMs) > 7
        }.map { it.sessionId }
        AlertDialog(
            onDismissRequest = { showQuickCleanDialog = false },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "一键清理会话",
                    color = HuangguoColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "保留当前正在编辑的会话，按条件快速清理其它历史会话：",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.5.sp
                    )
                    QuickCleanOptionCard(
                        title = "清理全部其它会话（${otherIds.size} 段）",
                        subtitle = "仅保留当前正在使用的会话",
                        enabled = otherIds.isNotEmpty(),
                        onClick = {
                            showQuickCleanDialog = false
                            pendingDeleteIds = otherIds
                            pendingDeleteLabel = "确定删除除当前会话外的全部 ${otherIds.size} 段会话吗？"
                        }
                    )
                    QuickCleanOptionCard(
                        title = "清理 7 天前旧会话（${oldIds.size} 段）",
                        subtitle = "最后更新时间超过 7 天的非当前会话",
                        enabled = oldIds.isNotEmpty(),
                        onClick = {
                            showQuickCleanDialog = false
                            pendingDeleteIds = oldIds
                            pendingDeleteLabel = "确定删除这 ${oldIds.size} 段 7 天前的旧会话吗？"
                        }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showQuickCleanDialog = false }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }

    if (pendingDeleteIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pendingDeleteIds = emptyList() },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = if (pendingDeleteIds.size > 1) "批量删除会话" else "删除会话",
                    color = HuangguoColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Text(
                    text = pendingDeleteLabel + "\n项目原文、角色和成片不受影响。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targets = pendingDeleteIds.toList()
                        pendingDeleteIds = emptyList()
                        selectedIds = selectedIds - targets.toSet()
                        if (selectedIds.isEmpty()) selectionMode = false
                        onDeleteSessions(targets)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.CrimsonHot,
                        contentColor = Color.White
                    )
                ) {
                    Text("确认删除 (${pendingDeleteIds.size})")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteIds = emptyList() }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun DrawerFooterChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.SandContainer)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun QuickCleanOptionCard(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (enabled) HuangguoColors.InsetSurface else HuangguoColors.SurfaceElevated.copy(alpha = 0.45f))
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = title,
            color = if (enabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp
        )
    }
}

@Composable
private fun DrawerMetaPill(text: String) {
    Text(
        text = text,
        color = HuangguoColors.TextSecondary,
        fontSize = 10.5.sp,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentNovelBibleSheet(
    activeProject: DramaProject?,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    episodes: List<Episode>,
    onPlayVideo: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = HuangguoColors.ObsidianBg,
        dragHandle = { BottomSheetDefaults.DragHandle(color = HuangguoColors.BorderSubtle) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Sheet header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeProject?.title?.ifBlank { "原著设定集" } ?: "原著设定集",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = activeProject?.visualStyle?.ifBlank { "全书角色定妆、场景资产与章节出片进度" }
                            ?: "全书角色定妆、场景资产与章节出片进度",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭设定集",
                        tint = HuangguoColors.TextSecondary
                    )
                }
            }

            // 3-tab segmented switcher
            val tabs = listOf(
                "角色定妆 (${characters.size})",
                "场景设定 (${scenes.size})",
                "章节进度 (${episodes.size})"
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabs.forEachIndexed { index, label ->
                    val active = selectedTab == index
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                            .clickable { selectedTab = index }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                            fontSize = 12.5.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Tab body
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 280.dp, max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                when (selectedTab) {
                    0 -> {
                        if (characters.isEmpty()) {
                            item(key = "empty_chars") {
                                BibleEmptyPlaceholder(
                                    title = "暂未提取角色定妆",
                                    subtitle = "可在对话中让总导演“提取全书角色并出定妆照”，锁定主角外貌与声线。"
                                )
                            }
                        } else {
                            items(characters, key = { it.id }) { character ->
                                CharacterBibleCard(character = character)
                            }
                        }
                    }

                    1 -> {
                        if (scenes.isEmpty()) {
                            item(key = "empty_scenes") {
                                BibleEmptyPlaceholder(
                                    title = "暂未建立场景资产",
                                    subtitle = "总导演在拆解章节时会自动沉淀核心场景的光影与环境锚点。"
                                )
                            }
                        } else {
                            items(scenes, key = { it.id }) { scene ->
                                SceneBibleCard(scene = scene)
                            }
                        }
                    }

                    else -> {
                        if (episodes.isEmpty()) {
                            item(key = "empty_episodes") {
                                BibleEmptyPlaceholder(
                                    title = "暂无章节进度",
                                    subtitle = "导入小说 TXT / EPUB 后，这里会展示每章的原著字数与成片状态。"
                                )
                            }
                        } else {
                            items(
                                episodes.sortedBy { it.episodeNumber },
                                key = { it.id }
                            ) { episode ->
                                EpisodeBibleCard(
                                    episode = episode,
                                    onPlayVideo = { path ->
                                        onDismiss()
                                        onPlayVideo(path)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CharacterBibleCard(character: CharacterAsset) {
    val portraitModel = remember(character.referenceImageUrl) {
        resolveAgentImageModel(character.referenceImageUrl)
    }
    val accentTint = remember(character.accentColor) {
        if (character.accentColor == 0L) HuangguoColors.MangoGold else Color(character.accentColor)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .width(68.dp)
                .height(88.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(accentTint.copy(alpha = 0.12f))
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (portraitModel != null) {
                AsyncImage(
                    model = portraitModel,
                    contentDescription = character.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = accentTint,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = "待定妆",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp
                    )
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = character.name.ifBlank { "未命名角色" },
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (character.roleTag.isNotBlank()) {
                    Text(
                        text = character.roleTag,
                        color = HuangguoColors.MangoGold,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            if (character.voiceStyle.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Icon(
                        imageVector = HuangguoIcons.RecordVoiceOver,
                        contentDescription = null,
                        tint = HuangguoColors.SkyProcessing,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = character.voiceStyle,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (character.appearancePrompt.isNotBlank()) {
                Text(
                    text = character.appearancePrompt,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (character.wardrobePrompt.isNotBlank()) {
                Text(
                    text = "服饰：${character.wardrobePrompt}",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SceneBibleCard(scene: SceneAsset) {
    val imageModel = remember(scene.localImagePath, scene.referenceImageUrl) {
        resolveAgentImageModel(scene.localImagePath.ifBlank { scene.referenceImageUrl })
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (imageModel != null) {
            AsyncImage(
                model = imageModel,
                contentDescription = scene.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Place,
                contentDescription = null,
                tint = HuangguoColors.MangoGold,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = scene.name.ifBlank { "未命名场景" },
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (scene.lightingStyle.isNotBlank()) {
                Text(
                    text = scene.lightingStyle,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.InsetSurface)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        if (scene.environmentPrompt.isNotBlank()) {
            Text(
                text = scene.environmentPrompt,
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EpisodeBibleCard(
    episode: Episode,
    onPlayVideo: (String) -> Unit
) {
    val isExported = episode.exportedVideoPath.isNotBlank()
    val hasSource = episode.sourceNovelText.isNotBlank()
    val (badgeBg, badgeFg, badgeText) = when {
        isExported -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已成片")
        hasSource -> Triple(HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold, "原著已载入")
        else -> Triple(HuangguoColors.SurfaceElevated, HuangguoColors.TextSecondary, "待编排")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "第 ${episode.episodeNumber} 章",
                color = HuangguoColors.MangoGold,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
            Text(
                text = episode.title.ifBlank { "未命名章节" },
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = badgeText,
                color = badgeFg,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }

        if (episode.synopsis.isNotBlank()) {
            Text(
                text = episode.synopsis,
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (hasSource) {
                    "原著 ${episode.sourceNovelText.length} 字 · 忠实校验就绪"
                } else {
                    "等待导入原著正文"
                },
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
            if (isExported) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.SuccessSoftBg)
                        .clickable { onPlayVideo(episode.exportedVideoPath) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = HuangguoColors.EmeraldDone,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "播放成片",
                        color = HuangguoColors.EmeraldDone,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun BibleEmptyPlaceholder(
    title: String,
    subtitle: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 12.5.sp,
            lineHeight = 18.sp
        )
    }
}
