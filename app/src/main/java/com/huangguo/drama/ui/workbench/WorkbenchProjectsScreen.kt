package com.huangguo.drama.ui.workbench

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectLifecycleRecord
import com.huangguo.drama.data.ProjectLifecycleStore
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

private data class TropeTemplate(
    val tagLabel: String,
    val title: String,
    val genre: DramaGenre,
    val logline: String,
    val style: String
)

private val QUICK_TROPES = listOf(
    TropeTemplate(
        tagLabel = "历史正剧",
        title = "大明风华：万历变法",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "万历初年国库空虚，内阁首辅力排众议推行一条鞭法，朝堂与地方暗流汹涌。",
        style = "历史正剧电影质感，35mm自然烛光与朝堂纵深构图，16:9长篇小说影视化写实风格"
    ),
    TropeTemplate(
        tagLabel = "都市悬疑",
        title = "长夜难明：江城旧案",
        genre = DramaGenre.GOD_OF_WAR,
        logline = "十年前尘封的地铁站失踪案再现证物，检察官与刑警联手抽丝剥茧追寻真相。",
        style = "冷峻都市悬疑电影风，雨夜街景与低饱和冷灰光影，16:9电影宽屏叙事"
    ),
    TropeTemplate(
        tagLabel = "硬核科幻",
        title = "深空回响：红岸纪元",
        genre = DramaGenre.CYBER_SCI_FI,
        logline = "射电天文台深夜截获四光年外的异常信号，人类文明命运就此转折。",
        style = "硬核科幻史诗写实，冷峻工业美学与宏大太空视效，16:9宽银幕构图"
    ),
    TropeTemplate(
        tagLabel = "民国谍战",
        title = "孤城暗战：1941上海",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "租界风雨欲来，潜伏于密码破译科的双面特工必须在72小时内传递绝密情报。",
        style = "民国谍战胶片质感，湿润石库门光影与低角度特写张力，16:9电影宽屏"
    )
)

enum class BookshelfSortMode(val label: String) {
    RECENT("最近更新"),
    TITLE("书名"),
    PROGRESS("完片进度")
}

enum class ProjectLifecycleFilterTab(val label: String) {
    ACTIVE("全部活跃"),
    PINNED("已置顶"),
    ARCHIVED("已归档"),
    TRASH("回收站")
}

data class ProjectLifecycleCounts(
    val activeCount: Int = 0,
    val pinnedCount: Int = 0,
    val archivedCount: Int = 0,
    val trashCount: Int = 0
) {
    fun countFor(tab: ProjectLifecycleFilterTab): Int = when (tab) {
        ProjectLifecycleFilterTab.ACTIVE -> activeCount
        ProjectLifecycleFilterTab.PINNED -> pinnedCount
        ProjectLifecycleFilterTab.ARCHIVED -> archivedCount
        ProjectLifecycleFilterTab.TRASH -> trashCount
    }
}

fun computeProjectLifecycleCounts(
    projects: List<DramaProject>,
    lifecycleRecords: Map<String, ProjectLifecycleRecord>
): ProjectLifecycleCounts {
    var active = 0
    var pinned = 0
    var archived = 0
    var trash = 0
    for (proj in projects) {
        val rec = lifecycleRecords[proj.id]
        when {
            rec?.isTrashed == true -> trash++
            rec?.isArchived == true -> archived++
            else -> {
                active++
                if (rec?.isPinned == true) pinned++
            }
        }
    }
    return ProjectLifecycleCounts(
        activeCount = active,
        pinnedCount = pinned,
        archivedCount = archived,
        trashCount = trash
    )
}

fun collectActiveLifecycleTags(
    projects: List<DramaProject>,
    lifecycleRecords: Map<String, ProjectLifecycleRecord>
): List<String> {
    val validProjectIds = projects.asSequence().map { it.id }.toHashSet()
    val displayByLower = LinkedHashMap<String, String>()
    val countByLower = LinkedHashMap<String, Int>()
    for ((projectId, record) in lifecycleRecords) {
        if (validProjectIds.isNotEmpty() && projectId !in validProjectIds) continue
        if (record.isTrashed) continue
        val seenInProject = HashSet<String>()
        for (rawTag in record.tags) {
            val clean = rawTag.trim()
            if (clean.isEmpty()) continue
            val lower = clean.lowercase()
            if (!seenInProject.add(lower)) continue
            if (lower !in displayByLower) {
                displayByLower[lower] = clean
            }
            countByLower[lower] = (countByLower[lower] ?: 0) + 1
        }
    }
    return displayByLower.entries
        .sortedWith(
            compareByDescending<Map.Entry<String, String>> { countByLower[it.key] ?: 0 }
                .thenBy { it.key }
        )
        .map { it.value }
}

fun parseProjectTagsInput(
    raw: String,
    maxTags: Int = ProjectLifecycleStore.MAX_TAGS_PER_PROJECT
): List<String> {
    if (raw.isBlank() || maxTags <= 0) return emptyList()
    val seen = HashSet<String>()
    val result = ArrayList<String>()
    val tokens = raw.split(',', '，', '、', ';', '；', '\n', '\r')
    for (token in tokens) {
        val clean = token.trim().removePrefix("#").trim()
        if (clean.isEmpty()) continue
        if (seen.add(clean.lowercase())) {
            result += clean
            if (result.size >= maxTags) break
        }
    }
    return result
}

fun filterAndSortProjectsByLifecycle(
    projects: List<DramaProject>,
    lifecycleRecords: Map<String, ProjectLifecycleRecord> = emptyMap(),
    activeTab: ProjectLifecycleFilterTab = ProjectLifecycleFilterTab.ACTIVE,
    selectedTag: String? = null,
    searchQuery: String = "",
    sortMode: BookshelfSortMode = BookshelfSortMode.RECENT,
    projectProgressMap: Map<String, Pair<Int, Int>> = emptyMap(),
    projectShotProgress: Map<String, ProjectShotProgressRow> = emptyMap()
): List<DramaProject> {
    val cleanQuery = searchQuery.trim()
    val cleanTag = selectedTag?.trim().orEmpty()

    val filtered = projects.filter { proj ->
        val rec = lifecycleRecords[proj.id]
        val matchesTab = when (activeTab) {
            ProjectLifecycleFilterTab.ACTIVE -> rec?.isTrashed != true && rec?.isArchived != true
            ProjectLifecycleFilterTab.PINNED -> rec?.isTrashed != true && rec?.isArchived != true && rec?.isPinned == true
            ProjectLifecycleFilterTab.ARCHIVED -> rec?.isTrashed != true && rec?.isArchived == true
            ProjectLifecycleFilterTab.TRASH -> rec?.isTrashed == true
        }
        if (!matchesTab) return@filter false

        if (cleanTag.isNotEmpty()) {
            val hasTag = rec?.tags.orEmpty().any { it.trim().equals(cleanTag, ignoreCase = true) }
            if (!hasTag) return@filter false
        }

        if (cleanQuery.isNotEmpty()) {
            val matchesText = proj.title.contains(cleanQuery, ignoreCase = true) ||
                proj.logline.contains(cleanQuery, ignoreCase = true) ||
                rec?.tags.orEmpty().any { it.contains(cleanQuery, ignoreCase = true) }
            if (!matchesText) return@filter false
        }

        true
    }

    fun progressKey(proj: DramaProject): Float {
        val shotRow = projectShotProgress[proj.id]
        val (done, total) = projectProgressMap[proj.id] ?: (0 to 0)
        val hasProgress = total > 0 || (shotRow?.totalShots ?: 0) > 0
        return if (hasProgress) {
            computeProjectProgressRatio(
                doneChapters = done,
                totalChapters = total,
                shotProgress = shotRow
            )
        } else {
            -1f
        }
    }

    val secondaryComparator: Comparator<DramaProject> = when (sortMode) {
        BookshelfSortMode.RECENT -> compareByDescending<DramaProject> { it.updatedAt }
            .thenByDescending { lifecycleRecords[it.id]?.pinnedAtMs ?: 0L }
            .thenBy { it.title.lowercase() }
        BookshelfSortMode.TITLE -> compareBy<DramaProject> { it.title.lowercase() }
            .thenByDescending { it.updatedAt }
        BookshelfSortMode.PROGRESS -> compareByDescending<DramaProject> { progressKey(it) }
            .thenByDescending { it.updatedAt }
            .thenBy { it.title.lowercase() }
    }

    val finalComparator: Comparator<DramaProject> = if (activeTab == ProjectLifecycleFilterTab.TRASH) {
        compareByDescending<DramaProject> { lifecycleRecords[it.id]?.deletedAtMs ?: 0L }
            .then(secondaryComparator)
    } else {
        compareByDescending<DramaProject> { proj ->
            val rec = lifecycleRecords[proj.id]
            rec?.isPinned == true && !rec.isTrashed
        }.then(secondaryComparator)
    }

    return filtered.sortedWith(finalComparator)
}

internal fun computeProjectProgressRatio(
    doneChapters: Int,
    totalChapters: Int,
    shotProgress: ProjectShotProgressRow?
): Float {
    val totalShots = shotProgress?.totalShots ?: 0
    val completedShots = shotProgress?.completedShots ?: 0
    return when {
        totalChapters > 0 -> (doneChapters.toFloat() / totalChapters.toFloat()).coerceIn(0f, 1f)
        totalShots > 0 -> (completedShots.toFloat() / totalShots.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }
}

@Composable
fun WorkbenchProjectsScreen(
    projects: List<DramaProject>,
    videoConfigs: List<VideoModelConfig>,
    activeDefaultProviderId: String,
    onOpenProject: (String) -> Unit,
    onCreateProject: (title: String, genre: DramaGenre, logline: String, style: String, providerId: String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onImportProjectBackup: (suspend (File) -> Result<DramaProject>)? = null,
    onCreateProjectWithAspectRatio: ((title: String, genre: DramaGenre, logline: String, style: String, providerId: String, aspectRatio: String) -> Unit)? = null,
    onDuplicateProject: (suspend (projectId: String) -> Result<DramaProject>)? = null,
    onImportPortableZip: (suspend (zipFile: File) -> Result<DramaProject>)? = null,
    projectProgressMap: Map<String, Pair<Int, Int>> = emptyMap(),
    onUpdateProjectMetadata: (suspend (projectId: String, title: String, genre: DramaGenre, aspectRatio: String) -> Result<DramaProject>)? = null,
    onImportNovelDocx: (suspend (inputStream: InputStream, defaultTitle: String, genre: DramaGenre, aspectRatio: String, narratorVoiceId: String) -> Result<DramaProject>)? = null,
    onImportNovelMarkdown: (suspend (rawText: String, defaultTitle: String, genre: DramaGenre, aspectRatio: String, narratorVoiceId: String) -> Result<DramaProject>)? = null,
    onImportNovelFileAsProject: (suspend (file: File, defaultTitle: String, genre: DramaGenre, aspectRatio: String, narratorVoiceId: String) -> Result<DramaProject>)? = null,
    projectShotProgress: Map<String, ProjectShotProgressRow> = emptyMap(),
    modifier: Modifier = Modifier,
    availableTemplates: List<Pair<String, String>> = emptyList(),
    onCreateProjectWithTemplate: ((title: String, templateId: String) -> Unit)? = null,
    lifecycleRecords: Map<String, ProjectLifecycleRecord> = emptyMap(),
    onTogglePinProject: (projectId: String, pinned: Boolean) -> Unit = { _, _ -> },
    onToggleArchiveProject: (projectId: String, archived: Boolean) -> Unit = { _, _ -> },
    onSoftDeleteProject: (projectId: String) -> Unit = {},
    onRestoreProject: (projectId: String) -> Unit = {},
    onPurgeTrashedProject: (projectId: String) -> Unit = {},
    onUpdateProjectTags: (projectId: String, tags: List<String>) -> Unit = { _, _ -> },
    onBackToAgentDirector: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCreateDialog by remember { mutableStateOf(false) }
    var selectedTemplateId by remember { mutableStateOf<String?>(null) }
    var draftTitle by remember { mutableStateOf("") }
    var draftGenre by remember { mutableStateOf(DramaGenre.NOVEL_GENERAL) }
    var draftLogline by remember { mutableStateOf("") }
    var draftStyle by remember { mutableStateOf("电影级真人写实质感，35mm自然光影，16:9长篇小说影视化构图") }
    var draftAspectRatio by remember { mutableStateOf(VideoAspectRatio.LANDSCAPE_16_9) }
    var draftProviderId by remember(activeDefaultProviderId) { mutableStateOf(activeDefaultProviderId) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isImportingBackup by remember { mutableStateOf(false) }
    var isImportingPortableZip by remember { mutableStateOf(false) }
    var isImportingNovel by remember { mutableStateOf(false) }
    var duplicatingProjectIds by remember { mutableStateOf(emptySet<String>()) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(BookshelfSortMode.RECENT) }
    var showLibraryMaintenance by remember { mutableStateOf(false) }
    var editingProjectId by remember { mutableStateOf<String?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editGenre by remember { mutableStateOf(DramaGenre.NOVEL_GENERAL) }
    var editAspectRatio by remember { mutableStateOf(VideoAspectRatio.LANDSCAPE_16_9.ratio) }
    var isSavingMetadata by remember { mutableStateOf(false) }
    var pendingDeleteProject by remember { mutableStateOf<DramaProject?>(null) }
    var pendingPurgeProject by remember { mutableStateOf<DramaProject?>(null) }
    var activeLifecycleTab by remember { mutableStateOf(ProjectLifecycleFilterTab.ACTIVE) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var editingTagsProject by remember { mutableStateOf<DramaProject?>(null) }
    var draftTagsList by remember { mutableStateOf<List<String>>(emptyList()) }
    var draftTagInput by remember { mutableStateOf("") }

    val lifecycleCounts = remember(projects, lifecycleRecords) {
        computeProjectLifecycleCounts(projects, lifecycleRecords)
    }
    val activeTags = remember(projects, lifecycleRecords) {
        collectActiveLifecycleTags(projects, lifecycleRecords)
    }
    val effectiveSelectedTag = remember(selectedTag, activeTags, activeLifecycleTab) {
        if (activeLifecycleTab == ProjectLifecycleFilterTab.TRASH) {
            null
        } else {
            selectedTag?.takeIf { sel -> activeTags.any { it.equals(sel, ignoreCase = true) } }
        }
    }
    val trimmedSearchQuery = searchQuery.trim()
    val currentTabTotal = lifecycleCounts.countFor(activeLifecycleTab)
    val filteredProjects = remember(
        projects,
        lifecycleRecords,
        activeLifecycleTab,
        effectiveSelectedTag,
        trimmedSearchQuery,
        sortMode,
        projectProgressMap,
        projectShotProgress
    ) {
        filterAndSortProjectsByLifecycle(
            projects = projects,
            lifecycleRecords = lifecycleRecords,
            activeTab = activeLifecycleTab,
            selectedTag = effectiveSelectedTag,
            searchQuery = trimmedSearchQuery,
            sortMode = sortMode,
            projectProgressMap = projectProgressMap,
            projectShotProgress = projectShotProgress
        )
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val importer = onImportProjectBackup
        if (importer == null) {
            statusBanner = "当前环境暂未接入项目备份导入服务"
            return@rememberLauncherForActivityResult
        }
        if (isImportingBackup) return@rememberLauncherForActivityResult
        scope.launch {
            isImportingBackup = true
            statusBanner = "正在解析并导入项目备份 JSON..."
            try {
                statusBanner = executeProjectBackupImport(context, uri, importer)
            } finally {
                isImportingBackup = false
            }
        }
    }

    val importPortableZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val importer = onImportPortableZip
        if (importer == null) {
            statusBanner = "当前环境暂未接入便携工程包 (.zip) 导入服务"
            return@rememberLauncherForActivityResult
        }
        if (isImportingPortableZip) return@rememberLauncherForActivityResult
        scope.launch {
            isImportingPortableZip = true
            statusBanner = "正在解包并导入便携工程包 (.zip)..."
            try {
                statusBanner = executePortableZipImport(context, uri, importer)
            } finally {
                isImportingPortableZip = false
            }
        }
    }

    val importNovelLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || isImportingNovel) return@rememberLauncherForActivityResult
        scope.launch {
            isImportingNovel = true
            val displayName = withContext(Dispatchers.IO) {
                resolveDocumentDisplayName(context, uri)
            }
            statusBanner = "正在解析小说文件${if (displayName.isNotBlank()) "「$displayName」" else ""}..."
            try {
                statusBanner = executeNovelFileImport(
                    context = context,
                    uri = uri,
                    displayName = displayName,
                    onImportNovelDocx = onImportNovelDocx,
                    onImportNovelMarkdown = onImportNovelMarkdown,
                    onImportNovelFileAsProject = onImportNovelFileAsProject
                )
            } finally {
                isImportingNovel = false
            }
        }
    }

    val readyRemoteCount = remember(videoConfigs) {
        videoConfigs.count { it.providerType != VideoProviderType.LOCAL_DEMO && it.isReadyForRemote() }
    }

    Box(modifier = modifier.fillMaxSize().background(HuangguoColors.ObsidianBg)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {
            // Header & Quick Entry Bar
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(16.dp)
                ) {
                    if (onBackToAgentDirector != null) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .border(
                                    1.dp,
                                    HuangguoColors.MangoGold.copy(alpha = 0.4f),
                                    RoundedCornerShape(999.dp)
                                )
                                .clickable(onClick = onBackToAgentDirector)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回 AI 总导演",
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "返回 AI 总导演",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "小说 AI 影视工作台",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(HuangguoColors.AccentSoftBg)
                                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                                Text(
                                    text = "项目总数 ${projects.size}",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(HuangguoColors.SurfaceCard)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "小说影视工作台",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "整本小说导入 · 原著忠实还原 · 16:9 真人电影级 AI 长视频制作",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        MangoGradientButton(
                            text = "新建小说项目",
                            onClick = {
                                draftTitle = ""
                                draftGenre = DramaGenre.NOVEL_GENERAL
                                draftLogline = ""
                                draftStyle = "电影级真人写实质感，35mm自然光影，16:9长篇小说影视化构图"
                                draftAspectRatio = VideoAspectRatio.LANDSCAPE_16_9
                                draftProviderId = activeDefaultProviderId
                                selectedTemplateId = null
                                showCreateDialog = true
                            },
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Quick Workbench Action Bar (Model Engine + Import Backup / Portable Zip + Novel Import)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .clickable { onGoToModelHub() }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Icon(
                                    imageVector = HuangguoIcons.Tune,
                                    contentDescription = null,
                                    tint = HuangguoColors.MangoGold,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = if (readyRemoteCount > 0) {
                                            "模型引擎 · 已接入 $readyRemoteCount 路云端"
                                        } else {
                                            "模型引擎 · 本地演练模式"
                                        },
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "配置 Seedance / 可灵 / 海螺 / 万相",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Text(
                                text = "配置 >",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                    .clickable(enabled = !isImportingBackup) {
                                        importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = HuangguoIcons.Publish,
                                    contentDescription = null,
                                    tint = HuangguoColors.SkyProcessing,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = if (isImportingBackup) "导入中..." else "导入备份",
                                    color = HuangguoColors.SkyProcessing,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                    .clickable(enabled = !isImportingPortableZip) {
                                        importPortableZipLauncher.launch(
                                            arrayOf(
                                                "application/zip",
                                                "application/x-zip-compressed",
                                                "application/octet-stream",
                                                "*/*"
                                            )
                                        )
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = HuangguoIcons.Publish,
                                    contentDescription = null,
                                    tint = HuangguoColors.MangoGold,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = if (isImportingPortableZip) "解包中..." else "导入工程包 (.zip)",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .clickable(enabled = !isImportingNovel) {
                                    importNovelLauncher.launch(
                                        arrayOf(
                                            "text/plain",
                                            "text/markdown",
                                            "application/epub+zip",
                                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                            "application/octet-stream",
                                            "*/*"
                                        )
                                    )
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.AutoAwesome,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isImportingNovel) "小说解析导入中..." else "导入整本小说 (.txt / .epub / .docx / .md)",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (availableTemplates.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "风格模板",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                LazyRow(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(availableTemplates, key = { it.first }) { (templateId, templateName) ->
                                        val isSelected = selectedTemplateId == templateId
                                        Text(
                                            text = templateName,
                                            color = if (isSelected) Color.White else HuangguoColors.MangoGold,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (isSelected) HuangguoColors.MangoGold else HuangguoColors.AccentSoftBg)
                                                .border(
                                                    1.dp,
                                                    HuangguoColors.MangoGold.copy(alpha = if (isSelected) 1f else 0.35f),
                                                    RoundedCornerShape(8.dp)
                                                )
                                                .clickable {
                                                    selectedTemplateId = templateId
                                                    if (draftTitle.isBlank()) {
                                                        draftTitle = templateName
                                                    }
                                                    showCreateDialog = true
                                                }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (!statusBanner.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = statusBanner.orEmpty(),
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "关闭",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.clickable { statusBanner = null }
                            )
                        }
                    }
                }
            }

            // Quick Trope Templates
            item {
                Column(modifier = Modifier.padding(bottom = 10.dp)) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = HuangguoIcons.AutoAwesome,
                            contentDescription = null,
                            tint = HuangguoColors.MangoGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "长篇小说影视化立项模板",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(QUICK_TROPES, key = { it.title }) { tpl ->
                            Column(
                                modifier = Modifier
                                    .width(205.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                    .clickable {
                                        draftTitle = tpl.title
                                        draftGenre = tpl.genre
                                        draftLogline = tpl.logline
                                        draftStyle = tpl.style
                                        draftAspectRatio = VideoAspectRatio.LANDSCAPE_16_9
                                        draftProviderId = activeDefaultProviderId
                                        selectedTemplateId = null
                                        showCreateDialog = true
                                    }
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = tpl.tagLabel,
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(HuangguoColors.AccentSoftBg)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = tpl.title,
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = tpl.logline,
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                }
            }

            // Projects Section Header (Search + Sort + Collapsible Library Maintenance)
            item(key = "projects_section_header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val hasInlineFilter = trimmedSearchQuery.isNotEmpty() || effectiveSelectedTag != null
                        Text(
                            text = if (!hasInlineFilter) {
                                "我的影视项目 ($currentTabTotal)"
                            } else {
                                "我的影视项目 (${filteredProjects.size}/$currentTabTotal)"
                            },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (activeLifecycleTab == ProjectLifecycleFilterTab.TRASH) {
                                "回收站项目可恢复或彻底删除"
                            } else {
                                "点击项目进入分镜导演台"
                            },
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }

                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("搜索书架项目") },
                        placeholder = {
                            Text(
                                text = "输入书名或简介关键词实时过滤",
                                color = HuangguoColors.TextMuted,
                                fontSize = 12.sp
                            )
                        },
                        singleLine = true,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = HuangguoColors.TextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = if (searchQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "清空搜索",
                                        tint = HuangguoColors.TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else null,
                        shape = RoundedCornerShape(12.dp),
                        colors = workbenchFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "排序",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        BookshelfSortMode.entries.forEach { mode ->
                            val selected = sortMode == mode
                            Text(
                                text = mode.label,
                                color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                    .border(
                                        1.dp,
                                        if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable { sortMode = mode }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }

                    // P2 Progressive Disclosure: Collapsible secondary bookshelf maintenance & archive/trash tools
                    LibraryMaintenanceDisclosureCard(
                        expanded = showLibraryMaintenance,
                        onToggleExpanded = { showLibraryMaintenance = !showLibraryMaintenance },
                        activeLifecycleTab = activeLifecycleTab,
                        lifecycleCounts = lifecycleCounts,
                        activeTags = activeTags,
                        effectiveSelectedTag = effectiveSelectedTag,
                        hasSearchQuery = trimmedSearchQuery.isNotEmpty(),
                        isImportingBackup = isImportingBackup,
                        isImportingPortableZip = isImportingPortableZip,
                        onSelectLifecycleTab = { tab ->
                            activeLifecycleTab = tab
                            if (tab == ProjectLifecycleFilterTab.TRASH) {
                                editingProjectId = null
                            }
                        },
                        onSelectTag = { tag -> selectedTag = tag },
                        onResetFilters = {
                            activeLifecycleTab = ProjectLifecycleFilterTab.ACTIVE
                            selectedTag = null
                            searchQuery = ""
                        },
                        onTriggerImportBackup = {
                            importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        onTriggerImportPortableZip = {
                            importPortableZipLauncher.launch(
                                arrayOf(
                                    "application/zip",
                                    "application/x-zip-compressed",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        }
                    )
                }
            }

            if (projects.isEmpty()) {
                item(key = "empty_projects") {
                    WorkbenchEmptyProjectsCard()
                }
            } else if (filteredProjects.isEmpty()) {
                item(key = "empty_filtered_projects") {
                    WorkbenchEmptyFilteredCard(
                        trimmedSearchQuery = trimmedSearchQuery,
                        effectiveSelectedTag = effectiveSelectedTag,
                        activeLifecycleTab = activeLifecycleTab,
                        onClearFilters = {
                            searchQuery = ""
                            selectedTag = null
                        }
                    )
                }
            }

            items(filteredProjects, key = { it.id }) { proj ->
                val lifecycleRecord = lifecycleRecords[proj.id]
                val isTrashed = lifecycleRecord?.isTrashed == true
                val isEditingThis = editingProjectId == proj.id && !isTrashed
                WorkbenchProjectCard(
                    proj = proj,
                    progressPair = projectProgressMap[proj.id],
                    shotProgressRow = projectShotProgress[proj.id],
                    lifecycleRecord = lifecycleRecord,
                    effectiveSelectedTag = effectiveSelectedTag,
                    isEditingThis = isEditingThis,
                    isDuplicating = proj.id in duplicatingProjectIds,
                    editTitle = editTitle,
                    editGenre = editGenre,
                    editAspectRatio = editAspectRatio,
                    isSavingMetadata = isSavingMetadata,
                    onEditTitleChange = { editTitle = it },
                    onEditGenreChange = { editGenre = it },
                    onEditAspectRatioChange = { editAspectRatio = it },
                    onOpenProject = { onOpenProject(proj.id) },
                    onTrashedCardClick = {
                        statusBanner = "项目「${proj.title}」在回收站中，请先点击「恢复项目」后再进入导演台"
                    },
                    onToggleTagFilter = { tag ->
                        selectedTag = if (effectiveSelectedTag?.equals(tag, ignoreCase = true) == true) {
                            null
                        } else {
                            tag
                        }
                    },
                    onRestoreProject = {
                        onRestoreProject(proj.id)
                        statusBanner = "已从回收站恢复项目：${proj.title}"
                    },
                    onRequestPurgeProject = { pendingPurgeProject = proj },
                    onToggleEdit = {
                        if (isEditingThis) {
                            editingProjectId = null
                        } else {
                            editingProjectId = proj.id
                            editTitle = proj.title
                            editGenre = proj.genre
                            editAspectRatio = proj.aspectRatio
                        }
                    },
                    onDuplicateClick = {
                        val duplicator = onDuplicateProject
                        if (duplicator == null) {
                            statusBanner = "当前环境暂未接入项目克隆服务"
                        } else {
                            scope.launch {
                                duplicatingProjectIds = duplicatingProjectIds + proj.id
                                statusBanner = "正在克隆项目「${proj.title}」..."
                                try {
                                    duplicator(proj.id).onSuccess { cloned ->
                                        statusBanner = "已克隆项目：${cloned.title}"
                                    }.onFailure { err ->
                                        statusBanner = "克隆项目失败：${err.message ?: "未知错误"}"
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    statusBanner = "克隆项目异常：${e.message ?: "未知错误"}"
                                } finally {
                                    duplicatingProjectIds = duplicatingProjectIds - proj.id
                                }
                            }
                        }
                    },
                    onTogglePin = { newPinned ->
                        onTogglePinProject(proj.id, newPinned)
                        statusBanner = if (newPinned) {
                            "已置顶项目「${proj.title}」"
                        } else {
                            "已取消置顶「${proj.title}」"
                        }
                    },
                    onToggleArchive = { newArchived ->
                        onToggleArchiveProject(proj.id, newArchived)
                        statusBanner = if (newArchived) {
                            "已将「${proj.title}」归档"
                        } else {
                            "已将「${proj.title}」恢复至活跃书架"
                        }
                    },
                    onOpenTagsEditor = { tags ->
                        editingTagsProject = proj
                        draftTagsList = tags
                        draftTagInput = ""
                    },
                    onSoftDelete = {
                        if (editingProjectId == proj.id) {
                            editingProjectId = null
                        }
                        onSoftDeleteProject(proj.id)
                        statusBanner = "已将「${proj.title}」移入回收站"
                    },
                    onRequestPermanentDelete = { pendingDeleteProject = proj },
                    onCancelEdit = { editingProjectId = null },
                    onSaveMetadata = {
                        val cleanTitle = editTitle.trim()
                        val updater = onUpdateProjectMetadata
                        if (cleanTitle.isBlank()) {
                            statusBanner = "项目书名不能为空"
                        } else if (updater == null) {
                            statusBanner = "当前环境暂未接入项目元数据编辑服务"
                        } else {
                            scope.launch {
                                isSavingMetadata = true
                                try {
                                    updater(proj.id, cleanTitle, editGenre, editAspectRatio)
                                        .onSuccess { updated ->
                                            statusBanner = "已更新项目：${updated.title}"
                                            editingProjectId = null
                                        }
                                        .onFailure { err ->
                                            statusBanner = "更新项目失败：${err.message ?: "未知错误"}"
                                        }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    statusBanner = "更新项目异常：${e.message ?: "未知错误"}"
                                } finally {
                                    isSavingMetadata = false
                                }
                            }
                        }
                    }
                )
            }
        }

        if (showCreateDialog) {
            CreateDramaProjectDialog(
                draftTitle = draftTitle,
                draftGenre = draftGenre,
                draftLogline = draftLogline,
                draftAspectRatio = draftAspectRatio,
                draftProviderId = draftProviderId,
                selectedTemplateId = selectedTemplateId,
                availableTemplates = availableTemplates,
                onDraftTitleChange = { draftTitle = it },
                onDraftGenreChange = { draftGenre = it },
                onDraftLoglineChange = { draftLogline = it },
                onDraftAspectRatioChange = { draftAspectRatio = it },
                onDraftProviderIdChange = { draftProviderId = it },
                onSelectedTemplateIdChange = { selectedTemplateId = it },
                onDismiss = { showCreateDialog = false },
                onConfirmCreate = {
                    val chosenTemplateId = selectedTemplateId
                    val templateCreator = onCreateProjectWithTemplate
                    if (chosenTemplateId != null && templateCreator != null) {
                        val chosenTemplateName = availableTemplates
                            .firstOrNull { it.first == chosenTemplateId }
                            ?.second
                            .orEmpty()
                        templateCreator(
                            draftTitle.trim().ifBlank { chosenTemplateName.ifBlank { "未命名小说项目" } },
                            chosenTemplateId
                        )
                    } else if (onCreateProjectWithAspectRatio != null) {
                        onCreateProjectWithAspectRatio(
                            draftTitle.trim(),
                            draftGenre,
                            draftLogline.trim(),
                            draftStyle.trim(),
                            draftProviderId,
                            draftAspectRatio.ratio
                        )
                    } else {
                        onCreateProject(
                            draftTitle.trim(),
                            draftGenre,
                            draftLogline.trim(),
                            draftStyle.trim(),
                            draftProviderId
                        )
                    }
                    selectedTemplateId = null
                    showCreateDialog = false
                }
            )
        }

        pendingDeleteProject?.let { target ->
            ProjectPermanentDeleteDialog(
                target = target,
                onDismiss = { pendingDeleteProject = null },
                onConfirmDelete = { deleteId ->
                    pendingDeleteProject = null
                    if (editingProjectId == deleteId) {
                        editingProjectId = null
                    }
                    onDeleteProject(deleteId)
                }
            )
        }

        pendingPurgeProject?.let { target ->
            ProjectPurgeTrashDialog(
                target = target,
                onDismiss = { pendingPurgeProject = null },
                onConfirmPurge = { purged ->
                    pendingPurgeProject = null
                    if (editingProjectId == purged.id) {
                        editingProjectId = null
                    }
                    onPurgeTrashedProject(purged.id)
                    statusBanner = "已彻底删除项目：${purged.title}"
                }
            )
        }

        editingTagsProject?.let { target ->
            ProjectTagsEditorDialog(
                target = target,
                activeTags = activeTags,
                draftTagsList = draftTagsList,
                draftTagInput = draftTagInput,
                onDraftTagsListChange = { draftTagsList = it },
                onDraftTagInputChange = { draftTagInput = it },
                onDismiss = { editingTagsProject = null },
                onSaveTags = { finalTags ->
                    val targetId = target.id
                    val targetTitle = target.title
                    editingTagsProject = null
                    draftTagInput = ""
                    onUpdateProjectTags(targetId, finalTags)
                    statusBanner = if (finalTags.isEmpty()) {
                        "已清空「$targetTitle」的标签"
                    } else {
                        "已更新「$targetTitle」标签 (${finalTags.size})"
                    }
                }
            )
        }
    }
}
