package com.huangguo.drama.ui.workbench

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import com.huangguo.drama.ui.components.HuangguoIcons
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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

private fun resolveDocumentDisplayName(context: Context, uri: Uri): String {
    val queried = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()
    return queried?.trim()?.takeIf { it.isNotEmpty() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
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

@OptIn(ExperimentalLayoutApi::class)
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
    onUpdateProjectTags: (projectId: String, tags: List<String>) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCreateDialog by remember { mutableStateOf(false) }
    var selectedTemplateId by remember { mutableStateOf<String?>(null) }
    var draftTitle by remember { mutableStateOf("") }
    var draftGenre by remember { mutableStateOf(DramaGenre.GOD_OF_WAR) }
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
    var editingProjectId by remember { mutableStateOf<String?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editGenre by remember { mutableStateOf(DramaGenre.GOD_OF_WAR) }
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
            val tempFile = File(context.cacheDir, "project_backup_import_${System.currentTimeMillis()}.json")
            try {
                val copied = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tempFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                        true
                    } ?: false
                }
                if (!copied || !tempFile.exists() || tempFile.length() == 0L) {
                    statusBanner = "导入失败：无法读取所选备份文件"
                } else {
                    val result = importer(tempFile)
                    result.onSuccess { imported ->
                        statusBanner = "已成功导入项目备份：${imported.title}"
                    }.onFailure { err ->
                        statusBanner = "导入项目备份失败：${err.message ?: "JSON 格式无效"}"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                statusBanner = "导入项目备份异常：${e.message ?: "未知错误"}"
            } finally {
                runCatching { tempFile.delete() }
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
            val tempFile = File(context.cacheDir, "portable_project_import_${System.currentTimeMillis()}.zip")
            try {
                val copied = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tempFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                        true
                    } ?: false
                }
                if (!copied || !tempFile.exists() || tempFile.length() == 0L) {
                    statusBanner = "导入失败：无法读取所选工程包 (.zip)"
                } else {
                    val result = importer(tempFile)
                    result.onSuccess { imported ->
                        statusBanner = "已成功导入工程包：${imported.title}"
                    }.onFailure { err ->
                        statusBanner = "导入工程包失败：${err.message ?: "ZIP 格式或内容无效"}"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                statusBanner = "导入工程包异常：${e.message ?: "未知错误"}"
            } finally {
                runCatching { tempFile.delete() }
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
            val displayName = resolveDocumentDisplayName(context, uri)
            val ext = displayName.substringAfterLast('.', "").lowercase()
            val defaultTitle = displayName.substringBeforeLast('.').trim().ifBlank { "导入小说项目" }
            statusBanner = "正在解析小说文件${if (displayName.isNotBlank()) "「$displayName」" else ""}..."
            var tempFile: File? = null
            try {
                val result: Result<DramaProject> = when (ext) {
                    "docx" -> {
                        val importer = onImportNovelDocx
                        if (importer == null) {
                            Result.failure(IllegalStateException("当前环境暂未接入 .docx 小说导入服务"))
                        } else {
                            val cached = File(context.cacheDir, "novel_import_${System.currentTimeMillis()}.docx")
                            tempFile = cached
                            val copied = withContext(Dispatchers.IO) {
                                context.contentResolver.openInputStream(uri)?.use { input ->
                                    cached.outputStream().buffered().use { out ->
                                        input.copyTo(out)
                                    }
                                    true
                                } ?: false
                            }
                            if (!copied || !cached.exists() || cached.length() == 0L) {
                                Result.failure(IllegalStateException("无法读取所选 .docx 文件"))
                            } else {
                                cached.inputStream().buffered().use { stream ->
                                    importer(
                                        stream,
                                        defaultTitle,
                                        DramaGenre.GOD_OF_WAR,
                                        VideoAspectRatio.LANDSCAPE_16_9.ratio,
                                        "zh_male_narrator_warm"
                                    )
                                }
                            }
                        }
                    }
                    "md", "markdown" -> {
                        val importer = onImportNovelMarkdown
                        if (importer == null) {
                            Result.failure(IllegalStateException("当前环境暂未接入 .md 小说导入服务"))
                        } else {
                            val rawText = withContext(Dispatchers.IO) {
                                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                            }.orEmpty()
                            if (rawText.isBlank()) {
                                Result.failure(IllegalStateException("所选 Markdown 文件为空"))
                            } else {
                                importer(
                                    rawText,
                                    defaultTitle,
                                    DramaGenre.GOD_OF_WAR,
                                    VideoAspectRatio.LANDSCAPE_16_9.ratio,
                                    "zh_male_narrator_warm"
                                )
                            }
                        }
                    }
                    "epub", "txt", "" -> {
                        val fileImporter = onImportNovelFileAsProject
                        val mdImporter = onImportNovelMarkdown
                        when {
                            fileImporter != null -> {
                                val resolvedExt = ext.ifBlank { "txt" }
                                val cached = File(context.cacheDir, "novel_import_${System.currentTimeMillis()}.$resolvedExt")
                                tempFile = cached
                                val copied = withContext(Dispatchers.IO) {
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        cached.outputStream().use { output -> input.copyTo(output) }
                                        true
                                    } ?: false
                                }
                                if (!copied || !cached.exists() || cached.length() == 0L) {
                                    Result.failure(IllegalStateException("无法读取所选小说文件"))
                                } else {
                                    fileImporter(
                                        cached,
                                        defaultTitle,
                                        DramaGenre.GOD_OF_WAR,
                                        VideoAspectRatio.LANDSCAPE_16_9.ratio,
                                        "zh_male_narrator_warm"
                                    )
                                }
                            }
                            ext != "epub" && mdImporter != null -> {
                                val rawText = withContext(Dispatchers.IO) {
                                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                                }.orEmpty()
                                if (rawText.isBlank()) {
                                    Result.failure(IllegalStateException("所选小说文件为空"))
                                } else {
                                    mdImporter(
                                        rawText,
                                        defaultTitle,
                                        DramaGenre.GOD_OF_WAR,
                                        VideoAspectRatio.LANDSCAPE_16_9.ratio,
                                        "zh_male_narrator_warm"
                                    )
                                }
                            }
                            else -> Result.failure(IllegalStateException("当前环境暂未接入 .$ext 小说导入服务"))
                        }
                    }
                    else -> Result.failure(IllegalStateException("暂不支持 .$ext 格式，请选择 .txt / .epub / .docx / .md"))
                }
                result.onSuccess { imported ->
                    statusBanner = "已导入小说项目：${imported.title}"
                }.onFailure { err ->
                    statusBanner = "导入小说失败：${err.message ?: "文件解析异常"}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                statusBanner = "导入小说异常：${e.message ?: "未知错误"}"
            } finally {
                tempFile?.let { runCatching { it.delete() } }
                isImportingNovel = false
            }
        }
    }

    val readyRemoteCount = remember(videoConfigs) {
        videoConfigs.count { it.providerType != VideoProviderType.LOCAL_DEMO && it.isReadyForRemote() }
    }

    Box(modifier = modifier.fillMaxSize().background(HuangguoColors.ObsidianBg)) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        // Header
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(16.dp)
            ) {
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
                                text = "AI 短剧创作工作台",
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
                            text = "短剧创作工作台",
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
                        text = "新建短剧",
                        onClick = {
                            draftTitle = ""
                            draftGenre = DramaGenre.GOD_OF_WAR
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

                // Quick Workbench Action Bar (Model Engine + Import Backup / Portable Zip)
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

        // Projects Section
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

                // Lifecycle view filter tabs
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
                                .clickable {
                                    activeLifecycleTab = tab
                                    if (tab == ProjectLifecycleFilterTab.TRASH) {
                                        editingProjectId = null
                                    }
                                }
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
                                        .clickable { selectedTag = null }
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
                                        .clickable {
                                            selectedTag = if (isSelected) null else tag
                                        }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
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
                    colors = fieldColors(),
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
            }
        }

        if (projects.isEmpty()) {
            item(key = "empty_projects") {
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
                        text = "还没有短剧项目",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "点击右上角「新建短剧」、上方长篇题材模板或「导入备份」即可一键立项",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        } else if (filteredProjects.isEmpty()) {
            item(key = "empty_filtered_projects") {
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
                                .clickable {
                                    searchQuery = ""
                                    selectedTag = null
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        items(filteredProjects, key = { it.id }) { proj ->
            val providerName = VideoProviderType.entries
                .firstOrNull { it.id == proj.defaultProviderId }?.displayName ?: proj.defaultProviderId
            val aspectRatioPreset = VideoAspectRatio.fromRatio(proj.aspectRatio)
            val progressPair = projectProgressMap[proj.id]
            val doneChapters = progressPair?.first ?: 0
            val totalChapters = progressPair?.second ?: 0
            val shotProgressRow = projectShotProgress[proj.id]
            val totalShotCount = shotProgressRow?.totalShots ?: 0
            val completedShotCount = shotProgressRow?.completedShots ?: 0
            val failedShotCount = shotProgressRow?.failedShots ?: 0
            val progressRatio = computeProjectProgressRatio(
                doneChapters = doneChapters,
                totalChapters = totalChapters,
                shotProgress = shotProgressRow
            )
            val lifecycleRecord = lifecycleRecords[proj.id]
            val isTrashed = lifecycleRecord?.isTrashed == true
            val isArchived = lifecycleRecord?.isArchived == true && !isTrashed
            val isPinned = lifecycleRecord?.isPinned == true && !isTrashed
            val projectTags = lifecycleRecord?.tags.orEmpty()
            val isEditingThis = editingProjectId == proj.id && !isTrashed
            var showOverflowMenu by remember(proj.id) { mutableStateOf(false) }
            val cardBorderColor = when {
                isEditingThis -> HuangguoColors.MangoGold.copy(alpha = 0.55f)
                isTrashed -> HuangguoColors.CrimsonHot.copy(alpha = 0.35f)
                isPinned -> HuangguoColors.MangoGold.copy(alpha = 0.42f)
                else -> HuangguoColors.BorderSubtle
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(
                        1.dp,
                        cardBorderColor,
                        RoundedCornerShape(16.dp)
                    )
                    .clickable {
                        if (isTrashed) {
                            statusBanner = "项目「${proj.title}」在回收站中，请先点击「恢复项目」后再进入导演台"
                        } else {
                            onOpenProject(proj.id)
                        }
                    }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(66.dp)
                        .height(92.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(proj.coverColorStart), Color(proj.coverColorEnd))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HuangguoIcons.MovieCreation,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (isPinned) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(HuangguoColors.AccentSoftBg)
                                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = "已置顶",
                                    tint = HuangguoColors.MangoGold,
                                    modifier = Modifier.size(10.dp)
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Text(
                                    text = "置顶",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        if (isArchived) {
                            Text(
                                text = "已归档",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(HuangguoColors.SurfaceElevated)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        if (isTrashed) {
                            Text(
                                text = "回收站",
                                color = HuangguoColors.CrimsonHot,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(HuangguoColors.CrimsonHot.copy(alpha = 0.14f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = proj.genre.label,
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                        Text(
                            text = aspectRatioPreset.displayName,
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.InfoSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                        if (proj.isPublishedToTheater) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(HuangguoColors.SuccessSoftBg)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = HuangguoColors.EmeraldDone,
                                    modifier = Modifier.size(10.dp)
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Text(
                                    text = "已导出成片",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = proj.title,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = proj.logline,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "默认出片：$providerName · ${proj.aspectRatio}",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val shotSuffix = if (totalShotCount > 0) {
                            val failPart = if (failedShotCount > 0) " · 失败 $failedShotCount" else ""
                            " · 分镜 $completedShotCount/$totalShotCount$failPart"
                        } else {
                            ""
                        }
                        Text(
                            text = "已成片 $doneChapters / $totalChapters 章$shotSuffix",
                            color = if ((totalChapters > 0 && doneChapters >= totalChapters) || (totalChapters == 0 && totalShotCount > 0 && completedShotCount >= totalShotCount)) {
                                HuangguoColors.EmeraldDone
                            } else {
                                HuangguoColors.TextSecondary
                            },
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (totalChapters > 0 || totalShotCount > 0) {
                            Text(
                                text = "${(progressRatio * 100).toInt()}%",
                                color = HuangguoColors.MangoGold,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    LinearProgressIndicator(
                        progress = { progressRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = if (totalChapters > 0 && doneChapters >= totalChapters) {
                            HuangguoColors.EmeraldDone
                        } else {
                            HuangguoColors.MangoGold
                        },
                        trackColor = HuangguoColors.SurfaceElevated
                    )
                    if (projectTags.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            projectTags.forEach { tag ->
                                Text(
                                    text = "#$tag",
                                    color = HuangguoColors.SkyProcessing,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(HuangguoColors.InfoSoftBg)
                                        .border(
                                            1.dp,
                                            HuangguoColors.SkyProcessing.copy(alpha = 0.25f),
                                            RoundedCornerShape(6.dp)
                                        )
                                        .clickable(enabled = !isTrashed) {
                                            selectedTag = if (effectiveSelectedTag?.equals(tag, ignoreCase = true) == true) {
                                                null
                                            } else {
                                                tag
                                            }
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                if (isTrashed) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.SuccessSoftBg)
                                .border(1.dp, HuangguoColors.EmeraldDone.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                                .clickable {
                                    onRestoreProject(proj.id)
                                    statusBanner = "已从回收站恢复项目：${proj.title}"
                                }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = HuangguoColors.EmeraldDone,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "恢复项目",
                                color = HuangguoColors.EmeraldDone,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "彻底删除",
                            color = HuangguoColors.CrimsonHot,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.CrimsonHot.copy(alpha = 0.12f))
                                .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                                .clickable { pendingPurgeProject = proj }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (isEditingThis) "收起" else "编辑",
                        color = if (isEditingThis) Color.White else HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isEditingThis) HuangguoColors.MangoGold else HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .clickable {
                                if (isEditingThis) {
                                    editingProjectId = null
                                } else {
                                    editingProjectId = proj.id
                                    editTitle = proj.title
                                    editGenre = proj.genre
                                    editAspectRatio = proj.aspectRatio
                                }
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                    val isDuplicating = proj.id in duplicatingProjectIds
                    Text(
                        text = if (isDuplicating) "克隆中" else "克隆",
                        color = if (isDuplicating) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isDuplicating) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                            .border(
                                1.dp,
                                if (isDuplicating) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.35f),
                                RoundedCornerShape(8.dp)
                            )
                            .clickable(enabled = !isDuplicating) {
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
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                    Box {
                        IconButton(onClick = { showOverflowMenu = true }) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "项目更多操作",
                                tint = HuangguoColors.TextSecondary
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                            containerColor = HuangguoColors.SurfaceCard
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isPinned) "取消置顶" else "置顶项目",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onTogglePinProject(proj.id, !isPinned)
                                    statusBanner = if (isPinned) {
                                        "已取消置顶「${proj.title}」"
                                    } else {
                                        "已置顶项目「${proj.title}」"
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isArchived) "恢复活跃" else "归档项目",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onToggleArchiveProject(proj.id, !isArchived)
                                    statusBanner = if (isArchived) {
                                        "已将「${proj.title}」恢复至活跃书架"
                                    } else {
                                        "已将「${proj.title}」归档"
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "编辑标签",
                                        color = HuangguoColors.SkyProcessing,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    editingTagsProject = proj
                                    draftTagsList = projectTags
                                    draftTagInput = ""
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "移入回收站",
                                        color = HuangguoColors.CrimsonHot,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    if (editingProjectId == proj.id) {
                                        editingProjectId = null
                                    }
                                    onSoftDeleteProject(proj.id)
                                    statusBanner = "已将「${proj.title}」移入回收站"
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "直接永久删除",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 12.sp
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    pendingDeleteProject = proj
                                }
                            )
                        }
                    }
                }
                }
            }

            if (isEditingThis) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                        .padding(12.dp)
                        .imePadding(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "编辑项目元数据",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = editTitle,
                        onValueChange = { editTitle = it },
                        label = { Text("项目书名") },
                        singleLine = true,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("题材分类", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val selectableGenres = DramaGenre.entries.filter { it != DramaGenre.ALL && it != DramaGenre.MY_WORKS }
                        selectableGenres.forEach { g ->
                            val selected = g == editGenre
                            Text(
                                text = g.label,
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
                                    .clickable { editGenre = g }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Text("成片画幅", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VideoAspectRatio.entries.forEach { ratio ->
                            val selected = ratio.ratio == editAspectRatio
                            Text(
                                text = ratio.displayName,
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
                                    .clickable { editAspectRatio = ratio.ratio }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "取消编辑",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { editingProjectId = null }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isSavingMetadata) "保存中..." else "保存修改",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSavingMetadata) HuangguoColors.TextMuted else HuangguoColors.MangoGold)
                                .clickable(enabled = !isSavingMetadata) {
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
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            }
        }
    }

    if (showCreateDialog) {
        BackHandler { showCreateDialog = false }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xB8000000))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { showCreateDialog = false }
                .padding(horizontal = 18.dp, vertical = 24.dp)
                .imePadding(),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                color = HuangguoColors.SurfaceDark,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("立项新短剧", color = HuangguoColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = draftTitle,
                        onValueChange = { draftTitle = it },
                        label = { Text("短剧名称") },
                        singleLine = true,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (availableTemplates.isNotEmpty()) {
                        Text("可选风格模板", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item(key = "no_template") {
                                val selected = selectedTemplateId == null
                                Text(
                                    text = "自定义",
                                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                        .clickable { selectedTemplateId = null }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                            items(availableTemplates, key = { it.first }) { (templateId, templateName) ->
                                val selected = selectedTemplateId == templateId
                                Text(
                                    text = templateName,
                                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                        .clickable { selectedTemplateId = templateId }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                    Text("题材分类", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val selectable = DramaGenre.entries.filter { it != DramaGenre.ALL && it != DramaGenre.MY_WORKS }
                        selectable.forEach { g ->
                            val selected = g == draftGenre
                            Text(
                                text = g.label,
                                color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                    .clickable { draftGenre = g }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = draftLogline,
                        onValueChange = { draftLogline = it },
                        label = { Text("核心剧情梗概 / 故事主线") },
                        minLines = 2,
                        maxLines = 3,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("成片画幅比例", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VideoAspectRatio.entries.forEach { ratio ->
                            val selected = ratio == draftAspectRatio
                            Text(
                                text = ratio.displayName,
                                color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                    .clickable { draftAspectRatio = ratio }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    Text("默认第三方视频模型", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VideoProviderType.entries.forEach { p ->
                            val selected = p.id == draftProviderId
                            Text(
                                text = p.shortBadge,
                                color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                    .clickable { draftProviderId = p.id }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { showCreateDialog = false }) {
                            Text("取消", color = HuangguoColors.TextSecondary)
                        }
                        TextButton(
                            onClick = {
                                val chosenTemplateId = selectedTemplateId
                                val templateCreator = onCreateProjectWithTemplate
                                if (chosenTemplateId != null && templateCreator != null) {
                                    val chosenTemplateName = availableTemplates
                                        .firstOrNull { it.first == chosenTemplateId }
                                        ?.second
                                        .orEmpty()
                                    templateCreator(
                                        draftTitle.trim().ifBlank { chosenTemplateName.ifBlank { "未命名短剧" } },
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
                        ) {
                            Text("创建并进入工作台", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    pendingDeleteProject?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProject = null },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "确认删除项目「${target.title}」？",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "将永久删除该项目及本地音视频素材，此操作不可恢复。"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val deleteId = target.id
                        pendingDeleteProject = null
                        if (editingProjectId == deleteId) {
                            editingProjectId = null
                        }
                        onDeleteProject(deleteId)
                    }
                ) {
                    Text(
                        text = "确认删除",
                        color = HuangguoColors.CrimsonHot,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProject = null }) {
                    Text(
                        text = "取消",
                        color = HuangguoColors.TextSecondary
                    )
                }
            }
        )
    }

    pendingPurgeProject?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingPurgeProject = null },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "确认彻底删除「${target.title}」？",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "将永久清除该项目、本地音视频素材及回收站记录，此操作不可恢复。"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val purgeId = target.id
                        val purgeTitle = target.title
                        pendingPurgeProject = null
                        if (editingProjectId == purgeId) {
                            editingProjectId = null
                        }
                        onPurgeTrashedProject(purgeId)
                        statusBanner = "已彻底删除项目：$purgeTitle"
                    }
                ) {
                    Text(
                        text = "彻底删除",
                        color = HuangguoColors.CrimsonHot,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPurgeProject = null }) {
                    Text(
                        text = "取消",
                        color = HuangguoColors.TextSecondary
                    )
                }
            }
        )
    }

    editingTagsProject?.let { target ->
        val suggestedTags = activeTags.filter { candidate ->
            draftTagsList.none { it.equals(candidate, ignoreCase = true) }
        }
        AlertDialog(
            onDismissRequest = { editingTagsProject = null },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "编辑项目标签",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "项目：${target.title}（最多 ${ProjectLifecycleStore.MAX_TAGS_PER_PROJECT} 个标签）",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = draftTagInput,
                            onValueChange = { draftTagInput = it },
                            label = { Text("输入标签（逗号分隔）") },
                            placeholder = { Text("如：古装, 爆款, 优先制作", fontSize = 12.sp) },
                            singleLine = true,
                            colors = fieldColors(),
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "添加",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.MangoGold)
                                .clickable {
                                    val parsed = parseProjectTagsInput(draftTagInput)
                                    if (parsed.isNotEmpty()) {
                                        val merged = ArrayList(draftTagsList)
                                        for (t in parsed) {
                                            if (merged.size >= ProjectLifecycleStore.MAX_TAGS_PER_PROJECT) break
                                            if (merged.none { it.equals(t, ignoreCase = true) }) {
                                                merged += t
                                            }
                                        }
                                        draftTagsList = merged
                                        draftTagInput = ""
                                    }
                                }
                                .padding(horizontal = 11.dp, vertical = 9.dp)
                        )
                    }
                    if (draftTagsList.isNotEmpty()) {
                        Text(
                            text = "当前标签（点击 × 移除）",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            draftTagsList.forEach { tag ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(HuangguoColors.InfoSoftBg)
                                        .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                                        .clickable {
                                            draftTagsList = draftTagsList.filterNot { it.equals(tag, ignoreCase = true) }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "#$tag",
                                        color = HuangguoColors.SkyProcessing,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "移除标签 $tag",
                                        tint = HuangguoColors.SkyProcessing,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "暂无标签，可在上方输入或点击下方已有标签快速添加",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    if (suggestedTags.isNotEmpty()) {
                        Text(
                            text = "快捷复用已有标签",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            suggestedTags.take(10).forEach { tag ->
                                Text(
                                    text = "+ #$tag",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(HuangguoColors.SurfaceElevated)
                                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                                        .clickable {
                                            if (draftTagsList.size < ProjectLifecycleStore.MAX_TAGS_PER_PROJECT &&
                                                draftTagsList.none { it.equals(tag, ignoreCase = true) }
                                            ) {
                                                draftTagsList = draftTagsList + tag
                                            }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val extra = parseProjectTagsInput(draftTagInput)
                        val finalTags = ArrayList(draftTagsList)
                        for (t in extra) {
                            if (finalTags.size >= ProjectLifecycleStore.MAX_TAGS_PER_PROJECT) break
                            if (finalTags.none { it.equals(t, ignoreCase = true) }) {
                                finalTags += t
                            }
                        }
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
                ) {
                    Text(
                        text = "保存标签",
                        color = HuangguoColors.MangoGold,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { editingTagsProject = null }) {
                    Text(
                        text = "取消",
                        color = HuangguoColors.TextSecondary
                    )
                }
            }
        )
    }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)
