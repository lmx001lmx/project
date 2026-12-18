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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentSessionSummary
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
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
    onOpenComicFile: (String) -> Unit,
    onOpenOmnibus: (() -> Unit)?,
    panelProgress: String?,
    onOpenProjectStudio: (() -> Unit)? = null,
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
    onOpenQueue: (() -> Unit)? = null,
    onImportNovelFile: (() -> Unit)? = null,
    onDeleteProject: ((String) -> Unit)? = null
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.listSaver<Set<String>, String>(
        save = { it.toList() }, restore = { it.toSet() }
    )) { mutableStateOf(setOf<String>()) }
    var pendingDeleteIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var pendingDeleteLabel by rememberSaveable { mutableStateOf("") }
    var pendingDeleteProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteProjectTitle by rememberSaveable { mutableStateOf("") }
    var showQuickCleanDialog by rememberSaveable { mutableStateOf(false) }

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
                if (showBooks && onImportNovelFile != null) {
                    val importNovel = onImportNovelFile
                    TextButton(onClick = { importNovel(); onCloseDrawer() }) {
                        Text("导入小说")
                    }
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
                    val books = projects.filter { it.title.contains(searchQuery.trim(), ignoreCase = true) ||
                        it.genre.label.contains(searchQuery.trim(), ignoreCase = true) }
                    if (books.isEmpty()) {
                        item(key = "empty_books") {
                            Text(if (projects.isEmpty()) "书架暂无项目，导入小说后可在这里切换" else "没有匹配的项目")
                        }
                    }
                    items(books, key = { "book_${it.id}" }) { book ->
                        val isActive = book.id == activeProjectId
                        val chapterCount = episodes.count { it.projectId == book.id }
                        val progress = if (isActive && panelProgress != null) panelProgress else null
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isActive) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                .border(
                                    1.dp,
                                    if (isActive) HuangguoColors.MangoGold.copy(alpha = 0.65f) else HuangguoColors.BorderSubtle,
                                    RoundedCornerShape(14.dp)
                                )
                                .clickable {
                                    onSelectProject(book.id)
                                    onCloseDrawer()
                                }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(width = 38.dp, height = 50.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(book.coverColorStart), Color(book.coverColorEnd))
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = HuangguoIcons.Bookmark,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.9f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = book.title.ifBlank { "未命名作品" },
                                    color = if (isActive) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    DrawerMetaPill(text = book.aspectRatio)
                                    if (chapterCount > 0) DrawerMetaPill(text = "$chapterCount 章")
                                    if (progress != null) DrawerMetaPill(text = progress)
                                }
                            }
                            if (onDeleteProject != null) {
                                IconButton(
                                    onClick = {
                                        pendingDeleteProjectId = book.id
                                        pendingDeleteProjectTitle = book.title.ifBlank { "未命名作品" }
                                    },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "删除作品",
                                        tint = HuangguoColors.TextMuted,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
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
                                    Text(session.lastMessagePreview, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), fontSize = 11.sp)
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

                // 已导出漫画章节快捷入口
                if (completedEpisodes.isNotEmpty()) {
                    item(key = "section_exported_comics") {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "已导出漫画 (${completedEpisodes.size})",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }

                    items(completedEpisodes, key = { "exported_comic_${it.id}" }) { ep ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .clickable {
                                    onOpenComicFile(ep.exportedComicPath)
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
                                    imageVector = HuangguoIcons.Bookmark,
                                    contentDescription = "打开",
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
                                    text = "点击立即阅读漫画",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }

                }
                if (onOpenOmnibus != null) {
                    item(key = "export_comic_omnibus") {
                        OutlinedButton(
                            onClick = {
                                onOpenOmnibus()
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
                                imageVector = HuangguoIcons.Bookmark,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "选择话次导出合订本",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // 5. 底部快捷入口条（模型 / 队列 / 工作台）
            if (onOpenModelSettings != null || onOpenQueue != null || onOpenProjectStudio != null) {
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
                    if (onOpenProjectStudio != null) {
                        DrawerFooterChip(
                            label = "工作台",
                            onClick = {
                                onCloseDrawer()
                                onOpenProjectStudio()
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

    if (pendingDeleteProjectId != null) {
        val targetId = pendingDeleteProjectId
        AlertDialog(
            onDismissRequest = { pendingDeleteProjectId = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "删除作品",
                    color = HuangguoColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Text(
                    text = "确定要删除「$pendingDeleteProjectTitle」吗？\n将同时移除该作品的原文、角色设定与已生成内容，无法恢复。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteProjectId = null
                        if (targetId != null) onDeleteProject?.invoke(targetId)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.CrimsonHot,
                        contentColor = Color.White
                    )
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProjectId = null }) {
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
