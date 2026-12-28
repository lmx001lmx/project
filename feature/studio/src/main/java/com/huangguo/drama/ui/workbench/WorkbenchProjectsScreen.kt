package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.ComicAspectRatio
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ComicProjectProgressSummary
import com.huangguo.drama.data.ProjectLifecycleRecord
import com.huangguo.drama.data.ProjectTemplateDraft
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream


@Composable
fun WorkbenchProjectsScreen(
    projects: List<DramaProject>,
    onOpenProject: (String) -> Unit,
    onCreateProject: (title: String, genre: DramaGenre, logline: String, style: String, providerId: String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onOpenDirector: (() -> Unit)? = null,
    onImportProjectBackup: (suspend (File) -> Result<DramaProject>)? = null,
    onCreateProjectWithAspectRatio: ((title: String, genre: DramaGenre, logline: String, style: String, providerId: String, aspectRatio: String) -> Unit)? = null,
    onDuplicateProject: (suspend (projectId: String) -> Result<DramaProject>)? = null,
    onImportPortableZip: (suspend (zipFile: File) -> Result<DramaProject>)? = null,
    projectProgressMap: Map<String, Pair<Int, Int>> = emptyMap(),
    onUpdateProjectMetadata: (suspend (projectId: String, title: String, genre: DramaGenre, aspectRatio: String) -> Result<DramaProject>)? = null,
    onUpdateProjectMetadataWithStyle: (suspend (projectId: String, title: String, genre: DramaGenre, aspectRatio: String, visualStyle: String) -> Result<DramaProject>)? = null,
    projectShotProgress: Map<String, ProjectShotProgressRow> = emptyMap(),
    modifier: Modifier = Modifier,
    templateDrafts: List<ProjectTemplateDraft> = emptyList(),
    onCreateProjectWithTemplate: ((title: String, draft: ProjectTemplateDraft) -> Unit)? = null,
    lifecycleRecords: Map<String, ProjectLifecycleRecord> = emptyMap(),
    onTogglePinProject: (projectId: String, pinned: Boolean) -> Unit = { _, _ -> },
    onToggleArchiveProject: (projectId: String, archived: Boolean) -> Unit = { _, _ -> },
    onSoftDeleteProject: (projectId: String) -> Unit = {},
    onRestoreProject: (projectId: String) -> Unit = {},
    onPurgeTrashedProject: (projectId: String) -> Unit = {},
    onUpdateProjectTags: (projectId: String, tags: List<String>) -> Unit = { _, _ -> },
    onImportNovelDocx: (suspend (InputStream, String, DramaGenre, String) -> Result<DramaProject>)? = null,
    onImportNovelMarkdown: (suspend (String, String, DramaGenre, String) -> Result<DramaProject>)? = null,
    onImportNovelFileAsProject: (suspend (File, String, DramaGenre, String) -> Result<DramaProject>)? = null,
    configuredImageProviderId: String = "",
    comicProgressByProject: Map<String, ComicProjectProgressSummary> = emptyMap(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCreateDialog by remember { mutableStateOf(false) }
    val availableTemplates = remember(templateDrafts, onCreateProjectWithTemplate != null) {
        if (onCreateProjectWithTemplate == null) emptyList() else templateDrafts.map { it.templateId to it.name }
    }
    var templateDraft by remember { mutableStateOf<ProjectTemplateDraft?>(null) }
    var draftTitle by remember { mutableStateOf("") }
    var draftGenre by remember { mutableStateOf(DramaGenre.NOVEL_GENERAL) }
    var draftLogline by remember { mutableStateOf("") }
    var draftStyle by remember { mutableStateOf("清晰的漫画线稿，细腻的光影，统一的角色造型") }
    var draftAspectRatio by remember { mutableStateOf(ComicAspectRatio.PORTRAIT_3_4) }
    var draftProviderId by remember(configuredImageProviderId, showCreateDialog) { mutableStateOf("") }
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
    var editAspectRatio by remember { mutableStateOf(ComicAspectRatio.PORTRAIT_3_4.ratio) }
    var editVisualStyle by remember { mutableStateOf("") }
    var isSavingMetadata by remember { mutableStateOf(false) }
    var pendingDeleteProject by remember { mutableStateOf<DramaProject?>(null) }
    var pendingPurgeProject by remember { mutableStateOf<DramaProject?>(null) }
    var activeLifecycleTab by remember { mutableStateOf(ProjectLifecycleFilterTab.ACTIVE) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var editingTagsProject by remember { mutableStateOf<DramaProject?>(null) }
    var draftTagsList by remember { mutableStateOf<List<String>>(emptyList()) }
    var draftTagInput by remember { mutableStateOf("") }

    fun openCreateDialog(
        template: ProjectTemplateDraft? = null,
        title: String = "",
        genre: DramaGenre = DramaGenre.NOVEL_GENERAL,
        logline: String = "",
        style: String = "清晰的漫画线稿，细腻的光影，统一的角色造型"
    ) {
        draftTitle = title
        draftGenre = genre
        draftLogline = logline
        draftStyle = style
        draftAspectRatio = ComicAspectRatio.PORTRAIT_3_4
        templateDraft = template
        showCreateDialog = true
    }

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
        isImportingBackup = true
        scope.launch {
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
        isImportingPortableZip = true
        scope.launch {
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
        isImportingNovel = true
        scope.launch {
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


    Box(modifier = modifier.fillMaxSize().background(HuangguoColors.ObsidianBg)) {
        val shortcuts: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
            // Header & Quick Entry Bar
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(16.dp)
                ) {
                    WorkbenchProjectsTopBar(
                        projectCount = projects.size,
                        onCreateProjectClick = { openCreateDialog() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    WorkbenchProjectQuickAccessPanel(
                        readyRemoteCount = if (configuredImageProviderId.isNotBlank()) 1 else 0,
                        onGoToModelHub = onGoToModelHub,
                        onOpenDirector = onOpenDirector,
                        isImportingBackup = isImportingBackup,
                        onImportBackupClick = {
                            importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        isImportingPortableZip = isImportingPortableZip,
                        onImportPortableZipClick = {
                            importPortableZipLauncher.launch(
                                arrayOf(
                                    "application/zip",
                                    "application/x-zip-compressed",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        },
                        isImportingNovel = isImportingNovel,
                        onImportNovelClick = {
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
                        },
                        availableTemplates = availableTemplates,
                        selectedTemplateId = templateDraft?.templateId,
                        onTemplateClick = { templateId, _ ->
                            templateDrafts.firstOrNull { it.templateId == templateId }?.let { openCreateDialog(it) }
                        },
                        statusBanner = statusBanner,
                        onDismissStatusBanner = { statusBanner = null }
                    )
                }
            }

            // Quick Trope Templates
            item {
                WorkbenchQuickTropeTemplatesSection(
                    onTropeClick = { title, genre, logline, style ->
                        openCreateDialog(title = title, genre = genre, logline = logline, style = style)
                    }
                )
            }

        }
        com.huangguo.drama.ui.components.StudioColumns(Modifier.fillMaxSize(), rail = {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp), content = shortcuts)
        }) { wide ->
            LazyColumn(
                modifier = if (wide) Modifier.fillMaxSize().statusBarsPadding() else Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 28.dp)
            ) {
                if (!wide) shortcuts()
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
                                "我的漫画项目 ($currentTabTotal)"
                            } else {
                                "我的漫画项目 (${filteredProjects.size}/$currentTabTotal)"
                            },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (activeLifecycleTab == ProjectLifecycleFilterTab.TRASH) {
                                "回收站项目可恢复或彻底删除"
                            } else {
                                "点击项目进入漫画工作台"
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
                    comicProgress = comicProgressByProject[proj.id],
                    effectiveSelectedTag = effectiveSelectedTag,
                    isEditingThis = isEditingThis,
                    isDuplicating = proj.id in duplicatingProjectIds,
                    editTitle = editTitle,
                    editGenre = editGenre,
                    editAspectRatio = editAspectRatio,
                    editVisualStyle = editVisualStyle,
                    isSavingMetadata = isSavingMetadata,
                    onEditTitleChange = { editTitle = it },
                    onEditGenreChange = { editGenre = it },
                    onEditAspectRatioChange = { editAspectRatio = it },
                    onEditVisualStyleChange = { editVisualStyle = it },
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
                            editVisualStyle = proj.visualStyle
                        }
                    },
                    onDuplicateClick = {
                        val duplicator = onDuplicateProject
                        if (duplicator == null) {
                            statusBanner = "当前环境暂未接入项目克隆服务"
                        } else if (proj.id !in duplicatingProjectIds) {
                            duplicatingProjectIds = duplicatingProjectIds + proj.id
                            scope.launch {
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
                    },
                    onRequestPermanentDelete = { pendingDeleteProject = proj },
                    onCancelEdit = { editingProjectId = null },
                    onSaveMetadata = save@{
                        if (isSavingMetadata) return@save
                        val cleanTitle = editTitle.trim()
                        val styleUpdater = onUpdateProjectMetadataWithStyle
                        val updater = onUpdateProjectMetadata
                        if (cleanTitle.isBlank()) {
                            statusBanner = "项目书名不能为空"
                        } else if (styleUpdater == null && updater == null) {
                            statusBanner = "当前环境暂未接入项目元数据编辑服务"
                        } else {
                            isSavingMetadata = true
                            scope.launch {
                                try {
                                    val result = when {
                                        styleUpdater != null -> styleUpdater(proj.id, cleanTitle, editGenre, editAspectRatio, editVisualStyle)
                                        updater != null -> updater(proj.id, cleanTitle, editGenre, editAspectRatio)
                                        else -> return@launch
                                    }
                                    result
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
        }

        if (showCreateDialog) {
            CreateDramaProjectDialog(
                draftTitle = draftTitle,
                draftGenre = templateDraft?.genre ?: draftGenre,
                draftLogline = templateDraft?.logline ?: draftLogline,
                draftAspectRatio = templateDraft?.aspectRatio ?: draftAspectRatio,
                draftProviderId = draftProviderId,
                configuredImageProviderId = configuredImageProviderId,
                selectedTemplateId = templateDraft?.templateId,
                availableTemplates = availableTemplates,
                onDraftTitleChange = { draftTitle = it },
                onDraftGenreChange = {
                    if (templateDraft == null) draftGenre = it else templateDraft = templateDraft?.copy(genre = it)
                },
                onDraftLoglineChange = {
                    if (templateDraft == null) draftLogline = it else templateDraft = templateDraft?.copy(logline = it)
                },
                onDraftAspectRatioChange = {
                    if (templateDraft == null) draftAspectRatio = it else templateDraft = templateDraft?.copy(aspectRatio = it)
                },
                onDraftProviderIdChange = { draftProviderId = it },
                onSelectedTemplateIdChange = { id ->
                    if (id != templateDraft?.templateId) {
                        if (id == null) templateDraft = null
                        else templateDrafts.firstOrNull { it.templateId == id }?.let { templateDraft = it }
                    }
                },
                onDismiss = {
                    templateDraft = null
                    showCreateDialog = false
                },
                onConfirmCreate = {
                    val selected = templateDraft
                    val templateCreator = onCreateProjectWithTemplate
                    if (selected != null && templateCreator != null) {
                        templateCreator(draftTitle.trim().ifBlank { selected.name }, selected)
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
                    templateDraft = null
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
            ProjectPermanentDeleteDialog(
                target = target,
                onDismiss = { pendingPurgeProject = null },
                fromTrash = true,
                onConfirmDelete = { purged ->
                    pendingPurgeProject = null
                    if (editingProjectId == purged) {
                        editingProjectId = null
                    }
                    onPurgeTrashedProject(purged)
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
