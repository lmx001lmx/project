package com.huangguo.drama.ui.agent

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.agent.AgentApprovalRequest
import com.huangguo.drama.data.BatchCostLimit
import com.huangguo.drama.data.batchCostCny
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.requireProductionAllowed
import com.huangguo.drama.comic.normalizeComicBatchId
import com.huangguo.drama.comic.comicRouteDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.UUID
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentSkillStore
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBatchDeleteResult
import com.huangguo.drama.comic.ComicBatchRestoreResult
import com.huangguo.drama.comic.ComicBookRetryPlan
import com.huangguo.drama.comic.rethrowComicStop
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBookPlanner
import com.huangguo.drama.comic.ComicBookPublishConfig
import com.huangguo.drama.comic.ComicBookRetryReport
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicRetryCategory
import com.huangguo.drama.comic.buildComicBookRetryPlan
import com.huangguo.drama.comic.comicReadingOrder
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.ComicFidelityIssue
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicIncompleteBatch
import com.huangguo.drama.comic.ComicCreationContextMaps
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicImportConflictPolicy
import com.huangguo.drama.comic.ComicPublishExporter
import com.huangguo.drama.comic.ComicPublishManifest
import com.huangguo.drama.comic.ComicPublishPreflightChecker
import com.huangguo.drama.ui.comic.ComicPublishBundleAction
import com.huangguo.drama.ui.comic.ComicStudioCallbacks
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.WorkerCheckpointStore
import java.io.FileOutputStream
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.comic.ComicMotionConflict
import com.huangguo.drama.comic.isUsable
import com.huangguo.drama.comic.isProductionReady
import com.huangguo.drama.comic.mergeEditorDraft
import com.huangguo.drama.ui.comic.ComicReadingProgressWriter
import com.huangguo.drama.comic.meetsQuality
import com.huangguo.drama.comic.canInspectDrawing
import com.huangguo.drama.comic.needsVisionReview
import com.huangguo.drama.comic.hasReadableImage
import com.huangguo.drama.comic.ComicResumeConflict
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPageRenderer
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicProductionSettings
import com.huangguo.drama.comic.ComicShareHelper
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.copyBounded
import com.huangguo.drama.describeExternalDocument
import com.huangguo.drama.withExternalFile
import com.huangguo.drama.resolveUriDisplayName
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.media.EpisodeVideoAssembler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import com.huangguo.drama.agent.currentAgentExports
import com.huangguo.drama.data.isProjectTrashed
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class ComicUiTask(val id: UUID, val type: String, val job: Job)
private data class MotionRequest(
    val chapter: ComicChapter,
    val conflict: ComicMotionConflict?,
    val allowStaleArtwork: Boolean = false
)

private fun formatComicDocumentDelivery(
    label: String,
    file: File,
    saved: Result<String>
): String {
    val dest = saved.getOrNull()
    return when {
        dest == null -> "${label}已导出到应用内目录 ${file.absolutePath}（系统下载保存失败：${saved.exceptionOrNull()?.message.orEmpty()}）"
        dest.startsWith("content://") -> "${label}已保存到下载目录 Download/HuangguoComic"
        else -> "${label}已保存到 $dest"
    }
}

private fun qualitySummary(results: List<ComicPanel>): String = results.groupingBy {
    if (it.needsVisionReview()) "待视觉补检" else it.qualityStatus.label
}.eachCount().entries.joinToString("，") { (label, count) ->
    "$label $count 格"
}

private fun ComicChapter.shareFormats(): Map<String, List<String>> {
    if (exportedVersion != contentVersion) return emptyMap()
    return buildMap {
        if (exportedPdfPath.isNotBlank()) put("PDF", listOf(exportedPdfPath))
        if (exportedCbzPath.isNotBlank()) put("CBZ", listOf(exportedCbzPath))
        val images = renderedImagePaths()
        if (images.size > (if (exportedCoverPath.isBlank()) 0 else 1) && images.all { it.isNotBlank() })
            put(if (format == ComicFormat.WEBTOON_STRIP) "条漫长图" else "分页图", images)
    }
}

@Composable
internal fun rememberAgentDirectorRoute(
    repository: DramaRepository,
    agentCore: NovelAgentCore,
    modelSlotStore: AgentModelSlotStore,
    skillStore: AgentSkillStore? = null,
    agentClient: NovelAgentClient? = null,
    comicBookStore: ComicBookStore? = null,
    comicGenerationPipeline: ComicGenerationPipeline? = null,
    projects: List<DramaProject>,
    onImportNovelFile: () -> Unit,
    onOpenLegacyStudio: (projectId: String?) -> Unit,
    onOpenQueue: (() -> Unit)? = null,
    onOpenModelSettings: () -> Unit,
    bottomNavigation: @Composable () -> Unit
): @Composable () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionState by agentCore.sessionState.collectAsState()
    val registryState by modelSlotStore.registryState.collectAsState()
    val comicRequiresVision = registryState.profileFor(AgentModelSlot.VISION) != null
    val configuredKeyAliases by modelSlotStore.configuredKeyAliasesState.collectAsState()
    val episodeVideoAssembler = remember(context) { EpisodeVideoAssembler(context.applicationContext) }

    val activeProjectId = sessionState.projectId
    val activeProject = remember(projects, activeProjectId) {
        if (activeProjectId.isBlank()) {
            null
        } else {
            projects.firstOrNull { it.id == activeProjectId }
        }
    }
    val resolvedProjectId = activeProject?.id.orEmpty()
    LaunchedEffect(activeProjectId, resolvedProjectId) {
        val isTrashed = runCatchingCancellable {
            activeProjectId.isNotBlank() && activeProject == null && repository.isProjectTrashed(activeProjectId)
        }.getOrDefault(false)
        if (isTrashed && agentCore.sessionState.value.projectId == activeProjectId) {
            agentCore.createNewSession()
        }
    }

    val episodes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeEpisodes(resolvedProjectId) else flowOf(emptyList<Episode>())
    }.collectAsState(initial = emptyList())

    val exportFlow = remember(resolvedProjectId) {
        if (resolvedProjectId.isBlank()) flowOf(emptyList<Episode>()) else combine(
            repository.observeEpisodes(resolvedProjectId), repository.observeProjectShots(resolvedProjectId)
        ) { rows, shots -> currentAgentExports(resolvedProjectId, rows, shots) }.flowOn(Dispatchers.IO)
    }
    val validExports by exportFlow.collectAsState(initial = emptyList())
    var historyRevision by remember { mutableStateOf(0L) }

    val characters by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeCharacters(resolvedProjectId) else flowOf(emptyList<CharacterAsset>())
    }.collectAsState(initial = emptyList())

    val scenes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeScenes(resolvedProjectId) else flowOf(emptyList<SceneAsset>())
    }.collectAsState(initial = emptyList())

    var isExportingVideo by remember { mutableStateOf(false) }
    var skillItems by remember { mutableStateOf<List<AgentSkillUiItem>>(emptyList()) }
    val pid = resolvedProjectId.ifBlank { NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID }
    val globalImageConfig by repository.imageConfigFlow.collectAsState(initial = null)
    var comicImagePrice by remember(pid) { mutableStateOf(0.0) }
    suspend fun comicImageConfig() = modelSlotStore.withExecutionConfig(repository.configStore) {
        repository.resolveImageConfigForProject(pid)
    }
    LaunchedEffect(pid, globalImageConfig, registryState) {
        comicImagePrice = runCatchingCancellable {
            val routed = withContext(Dispatchers.IO) { comicImageConfig() }
            repository.estimateImageCallCostCny(routed)
        }.getOrDefault(0.0)
    }
    val sessionId = sessionState.sessionId
    val latestProject by rememberUpdatedState(resolvedProjectId)
    val comicScope = key(pid, sessionId) { rememberCoroutineScope() }
    val tasks = remember { mutableStateMapOf<String, ComicUiTask>() }
    val batchCoordinators = remember { mutableStateMapOf<String, ComicBatchCoordinator>() }
    val isComicBusy = tasks[pid] != null
    var comicChapters by remember(pid, sessionId) { mutableStateOf<List<ComicChapterSummary>>(emptyList()) }
    var activeComicChapter by remember(pid, sessionId) { mutableStateOf<ComicChapter?>(null) }
    var comicBatchDeleteResult by remember(pid, sessionId) { mutableStateOf<ComicBatchDeleteResult?>(null) }
    var comicBatchRestoreResult by remember(pid, sessionId) { mutableStateOf<ComicBatchRestoreResult?>(null) }
    var comicBookRetryReport by remember(pid, sessionId) { mutableStateOf<ComicBookRetryReport?>(null) }
    val progressWriter = remember(pid, sessionId) { ComicReadingProgressWriter() }
    var comicStatusMessage by remember(pid, sessionId) { mutableStateOf("") }
    var comicReloadJob by remember(pid, sessionId) { mutableStateOf<Job?>(null) }
    var shareChapter by remember(pid, sessionId) { mutableStateOf<ComicChapter?>(null) }
    var motionRequest by remember(pid, sessionId) { mutableStateOf<MotionRequest?>(null) }
    var omnibusFiles by remember(pid, sessionId) { mutableStateOf<List<File>>(emptyList()) }
    var incompleteComicBatches by remember(pid, sessionId) { mutableStateOf<List<ComicIncompleteBatch>>(emptyList()) }
    var pendingImageReplaceTarget by remember(pid, sessionId) { mutableStateOf<Triple<ComicChapter, String, Long>?>(null) }
    var pendingAssetPickCallback by remember(pid, sessionId) { mutableStateOf<((String) -> Unit)?>(null) }
    var pendingLegacyStorageAction by remember(pid, sessionId) { mutableStateOf<(() -> Unit)?>(null) }
    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingLegacyStorageAction
        pendingLegacyStorageAction = null
        if (granted) {
            action?.invoke()
        } else {
            Toast.makeText(context, "未授予存储写入权限，无法保存到公共相册/下载目录", Toast.LENGTH_LONG).show()
        }
    }
    fun runWithLegacyStoragePermission(action: () -> Unit) {
        if (ComicShareHelper.hasLegacyPublicStoragePermission(context)) {
            action()
        } else {
            pendingLegacyStorageAction = action
            legacyStoragePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    fun isCurrent() = latestProject == resolvedProjectId && agentCore.sessionState.value.let {
        it.sessionId == sessionId && it.projectId == resolvedProjectId
    }
    DisposableEffect(pid, sessionId) {
        onDispose { tasks[pid]?.job?.cancel() }
    }

    fun reloadIncompleteComicBatches() {
        comicScope.launch {
            val loaded = runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    val activePaths = BatchGenerationScheduler.activeComicManifestPaths(context, pid)
                    ComicBatchCoordinator.listIncompleteBatches(context.filesDir, pid, activePaths)
                }
            }.getOrElse { error ->
                if (isCurrent()) comicStatusMessage = "未能刷新漫画断点：${error.message.orEmpty()}"
                return@launch
            }
            if (isCurrent()) incompleteComicBatches = loaded
        }
    }

    suspend fun refreshComicSummaries(store: ComicBookStore) {
        val summaries = runCatchingCancellable {
            withContext(Dispatchers.IO) {
                store.listChapterSummaries(pid, modelSlotStore.resolveProfile(AgentModelSlot.VISION) != null)
            }
        }.getOrElse { err ->
            if (isCurrent()) comicStatusMessage = "刷新漫画列表失败：${err.message.orEmpty()}"
            return
        }
        if (isCurrent()) comicChapters = summaries
    }

    fun reloadComicChapters(preferredChapterId: String? = null) {
        reloadIncompleteComicBatches()
        val store = comicBookStore ?: return
        comicReloadJob?.cancel()
        comicReloadJob = comicScope.launch {
            val damaged = mutableListOf<String>()
            val loadedSummaries = runCatchingCancellable {
                withContext(Dispatchers.IO) { store.listChapterSummaries(pid, comicRequiresVision) { id, _ -> damaged += id } }
            }.getOrElse {
                if (isCurrent()) comicStatusMessage = "漫画目录读取失败：${it.message.orEmpty()}"
                return@launch
            }
            if (!isCurrent()) return@launch
            if (damaged.isNotEmpty()) {
                comicStatusMessage = "漫画读取异常：${damaged.take(3).joinToString()}。已保留原文件，请从备份恢复。"
            }
            val targetId = preferredChapterId
                ?: activeComicChapter?.id?.takeIf { id -> loadedSummaries.any { it.id == id } }
                ?: loadedSummaries.lastOrNull()?.id
            val loadedChapter = if (targetId != null) {
                runCatchingCancellable { withContext(Dispatchers.IO) { store.loadChapter(pid, targetId) } }.getOrElse {
                    if (isCurrent()) comicStatusMessage = "漫画章节读取失败：${it.message.orEmpty()}"
                    return@launch
                }
            } else {
                null
            }
            if (!isCurrent()) return@launch
            comicChapters = loadedSummaries
            activeComicChapter = loadedChapter
            if (preferredChapterId != null && loadedChapter == null) comicStatusMessage = "该漫画话次已删除或不可用"
        }
    }

    suspend fun decodeBoundedGalleryPng(uri: Uri, targetPng: File): Boolean {
        val resolver = context.contentResolver
        val rawTemp = File.createTempFile("comic_pick_raw_", ".tmp", context.cacheDir)
        return try {
            val avail = (context.cacheDir.usableSpace - 8L * 1024L * 1024L).coerceAtLeast(1024L * 1024L)
            val maxPickBytes = minOf(25L * 1024L * 1024L, avail)
            resolver.openInputStream(uri)?.use { input ->
                rawTemp.outputStream().use { out ->
                    copyBounded(input, out, maxPickBytes)
                }
            } ?: return false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(rawTemp.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > 2048 || bounds.outHeight / sampleSize > 2048) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = BitmapFactory.decodeFile(rawTemp.absolutePath, decodeOpts) ?: return false
            try {
                FileOutputStream(targetPng).use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "图片编码失败" }
                    out.flush()
                    out.fd.sync()
                }
                true
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } finally {
            rawTemp.delete()
        }
    }

    fun currentComicContext(chapter: ComicChapter? = null): ComicCreationContextMaps {
        val projectChars = characters.filter { it.projectId == resolvedProjectId }
        val projectScenes = scenes.filter { it.projectId == resolvedProjectId }
        return ComicGenerationPipeline.buildCreationContextMaps(
            characters = projectChars,
            scenes = projectScenes,
            selectedCharacterNames = chapter?.selectedCharacterNames
        )
    }

    fun launchComicTask(type: String, paid: Boolean = false, action: suspend (progress: (String) -> Unit) -> Unit) {
        if (tasks[pid] != null || !isCurrent()) {
            Toast.makeText(context, "请等待当前漫画任务完成或取消", Toast.LENGTH_SHORT).show()
            return
        }
        comicReloadJob?.cancel()
        val id = UUID.randomUUID()
        fun current() = isCurrent() && tasks[pid]?.let { it.id == id && it.job.isActive } == true
        val live = ComicCallBudget(repository, pid, ::current)
        val job = comicScope.launch(start = CoroutineStart.LAZY) {
            try {
                val owner = checkNotNull(coroutineContext[Job])
                withContext(Dispatchers.IO) { comicBookStore?.trackProjectJob(pid, owner) }
                withContext(live) {
                    live.verify()
                    val execute: suspend () -> Unit = {
                        action { text -> comicScope.launch { if (current()) comicStatusMessage = text } }
                        live.verify()
                    }
                    if (!paid) execute() else modelSlotStore.withExecutionConfig(repository.configStore) { execute() }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (current()) Toast.makeText(context, "$type 失败：${err.message.orEmpty()}", Toast.LENGTH_LONG).show()
            }
        }
        tasks[pid] = ComicUiTask(id, type, job)
        comicStatusMessage = type
        job.invokeOnCompletion {
            scope.launch {
                if (tasks[pid]?.id == id) {
                    tasks.remove(pid)
                    if (isCurrent()) {
                        comicStatusMessage = ""
                        reloadComicChapters(activeComicChapter?.id)
                    }
                }
            }
        }
        job.start()
    }

    suspend fun loadExact(chapterId: String): ComicChapter = withContext(Dispatchers.IO) {
        currentCoroutineContext()[ComicCallBudget]?.verify()
        checkNotNull(comicBookStore?.loadChapter(pid, chapterId)?.takeIf { it.id == chapterId && it.projectId == pid }) {
            "目标漫画已删除或不可用"
        }
    }

    var payment by remember(pid, sessionId) { mutableStateOf<Pair<AgentApprovalRequest, CompletableDeferred<Boolean>>?>(null) }
    suspend fun paidChapter(tool: String, label: String, estimate: Double, expected: ComicChapter? = null,
                            block: suspend () -> ComicChapter): ComicChapter {
        val image = repository.resolveImageConfigForProject(pid)
        val guard = checkNotNull(currentCoroutineContext()[ComicCallBudget]).withSnapshot {
            check(repository.resolveImageConfigForProject(pid) == image) { "绘图模型已变更，请重新确认" }
        }
        return agentCore.runComicUiOperation(pid, tool, label, estimate, confirm = { request ->
            val answer = CompletableDeferred<Boolean>()
            payment = request to answer
            try { answer.await() } finally { payment = null }
        }) {
            withContext(Dispatchers.IO + guard) {
                guard.verify()
                if (expected != null) {
                    val current = loadExact(expected.id)
                    check(current.createdAtMs == expected.createdAtMs && current.contentVersion == expected.contentVersion &&
                        current.panels == expected.panels) { "漫画已变更，请重新确认" }
                }
                block()
            }
        }
    }

    suspend fun retryEstimates(plan: ComicBookRetryPlan, chapters: List<ComicChapter>, imageCost: Double) =
        withContext(Dispatchers.IO) {
            val byId = chapters.associateBy { it.id }
            plan.defaultTargetPanelIdsByChapter().mapValues { (id, ids) ->
                val chapter = checkNotNull(byId[id]) { "待重试话次已删除" }
                check(plan.versions[id] == (chapter.createdAtMs to chapter.contentVersion)) { "待重试话次已变化" }
                val subset = chapter.panels.filter { it.id in ids }
                check(subset.size == ids.size) { "待重试分格已变化" }
                val vision = if (chapter.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
                ComicGenerationPipeline.estimateChapterRenderAndRepairCostCny(subset, imageCost,
                    chapter.enableQualityGate, vision?.first, vision?.second.orEmpty())
            }
        }

    suspend fun prepareComicBatch(meta: ComicBatchJobMetadata, resumeFile: File?): Pair<File, ComicBatchJobMetadata> =
        withContext(Dispatchers.IO) {
            val active = BatchGenerationScheduler.activeComicManifestPaths(context, pid)
            val safePid = pid.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val dir = File(context.filesDir, "comic_batches").canonicalFile
            val legacy = File(dir, "${safePid}_${ComicBatchCoordinator.optionsKey(meta)}.json")
            val file = resumeFile?.canonicalFile ?: com.huangguo.drama.comic.comicBatchFile(legacy, meta.chapters, active,
                WorkerCheckpointStore(context).listAll().filter { it.projectId == pid && it.comicManifestPath.isNotBlank() }
                    .mapTo(mutableSetOf()) { File(it.comicManifestPath).canonicalPath })
            check(file.canonicalFile.parentFile == dir && file.canonicalPath !in active) { "该漫画任务仍在后台队列中，请到队列查看进度" }
            if (resumeFile == null) {
                ComicBatchCoordinator.prepareManifestAt(file, meta)
            } else {
                check(meta.projectId == pid) { "漫画断点不属于当前项目" }
                ComicBatchCoordinator.inputsForResumeQuote(file, meta)
            }
            val saved = checkNotNull(ComicBatchCoordinator.ensureBatchIdentity(file)) { "无法核实批次身份" }
            check(saved.copy(maxBudgetCny = meta.maxBudgetCny, updatedAtMs = meta.updatedAtMs, batchId = meta.batchId) == meta &&
                (meta.batchId.isBlank() || meta.batchId == saved.batchId) && meta.maxBudgetCny >= saved.maxBudgetCny) {
                "漫画断点已变化，请重新确认"
            }
            file to saved
        }

    fun launchForegroundComicBatch(
        meta: ComicBatchJobMetadata,
        overrideManifestFile: File? = null
    ) {
        val pipeline = comicGenerationPipeline ?: return
        val store = comicBookStore ?: return
        launchComicTask("生成漫画", paid = true) { progress ->
            val inputs = meta.chapters
            require(inputs.isNotEmpty()) { "请选择有正文的章节或填写自定义剧情" }
            val readingDirection = meta.readingDirection
            val projectChars = characters.filter { it.projectId == pid }
            val sceneSnapshot = scenes.filter { it.projectId == pid }
            val creationCtx = ComicGenerationPipeline.buildCreationContextMaps(
                characters = projectChars,
                scenes = sceneSnapshot,
                selectedCharacterNames = meta.selectedCharacterNames
            )
            val slot = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)?.takeIf {
                !it.first.requiresApiKey || it.second.isNotBlank()
            } ?: modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
            val vision = if (meta.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
            val gate = if (meta.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
            val imageConfig = repository.resolveImageConfigForProject(pid)
            val model = imageConfig.modelName
            val imageCost = repository.estimateImageCallCostCny(imageConfig)
            val (manifestFile, savedMeta) = prepareComicBatch(meta, overrideManifestFile)
            val batchId = normalizeComicBatchId(savedMeta.batchId)
                ?: error("漫画批次身份无效")
            val checkpoints = WorkerCheckpointStore(context)
            val (workerCheckpoint, carried, effectiveMeta) = withContext(Dispatchers.IO) {
                val checkpoint = checkpoints.comicCheckpoint(manifestFile, savedMeta)
                val recorded = repository.batchCostCny(batchId)
                val balance = checkpoint?.carriedCostCny ?: ((checkpoint?.accumulatedCostCny ?: 0.0) - recorded).coerceAtLeast(0.0)
                val (approved, frozen) = ComicBatchCoordinator.admitBudget(manifestFile, savedMeta,
                    meta.maxBudgetCny, recorded, balance, loadChapter = { store.loadChapter(pid, it) }) { spent ->
                    check(checkpoints.comicCheckpoint(manifestFile, savedMeta) == checkpoint) { "漫画队列断点已变化，请重新确认" }
                    checkpoint?.requireComicResumeBudget(meta.maxBudgetCny, spent)
                }
                Triple(checkpoint, frozen, approved)
            }
            val batchLimit = BatchCostLimit(batchId, effectiveMeta.maxBudgetCny, carried)
            val batchCosts = OperationCosts(batchId)
            val coordinator = ComicBatchCoordinator(
                manifestFile = manifestFile,
                loadChapter = { id -> store.loadChapter(pid, id) },
                isChapterComplete = { id ->
                    ComicGenerationPipeline.isBatchChapterComplete(
                        chapter = store.loadChapter(pid, id),
                        meta = effectiveMeta,
                        gate = gate,
                        visionProfile = vision?.first
                    )
                }
            )
            batchCoordinators[pid] = coordinator
            var previousContinuity = ""
            val batchResult = try {
                withContext(Dispatchers.IO + batchCosts + batchLimit) {
                    coordinator.runBatchChapters(
                        chapters = inputs,
                        metadata = effectiveMeta,
                        onStageUpdate = { _, stage -> progress(stage) }
                    ) { input, reportStage ->
                        val composed = pipeline.executeBatchChapterLifecycle(
                            projectId = pid,
                            input = input,
                            meta = effectiveMeta,
                            characters = projectChars,
                            scenes = sceneSnapshot,
                            creationCtx = creationCtx,
                            scriptSlot = slot,
                            visionSlot = vision,
                            gate = gate,
                            imageCostCny = imageCost,
                            modelDisplayLabel = model,
                            previousContinuity = previousContinuity,
                            reportStage = reportStage,
                            onRenderProgress = { done, total -> progress("$model · 第 ${input.chapterNumber} 话绘制分格 ($done/$total)") },
                            onChapterUpdated = { updated ->
                                withContext(Dispatchers.Main.immediate) {
                                    if (!isCurrent()) throw CancellationException()
                                    activeComicChapter = updated
                                }
                            }
                        ) { tool, label, estimate, expected, block ->
                            withContext(Dispatchers.Main.immediate) {
                                if (!isCurrent()) throw CancellationException()
                                paidChapter(tool, label, estimate, expected) {
                                    check(repository.resolveImageConfigForProject(pid) == imageConfig) { "绘图模型已改变" }
                                    block()
                                }
                            }
                        }
                        previousContinuity = ComicScriptAdapter.summarizePreviousChapterContinuity(composed)
                        composed.id
                    }
                }
            } finally {
                if (batchCoordinators[pid] === coordinator) batchCoordinators.remove(pid)
                reloadIncompleteComicBatches()
            }
            if (!isCurrent()) throw CancellationException()
            val completedChapters = withContext(Dispatchers.IO) {
                batchResult.completedChapterIds.mapNotNull { cid -> store.loadChapter(pid, cid) }
            }
            completedChapters.lastOrNull()?.let { lastChapter ->
                if (activeComicChapter?.id != lastChapter.id) {
                    activeComicChapter = lastChapter
                }
            }
            check(batchResult.failedChapterNumbers.isEmpty()) {
                "第 ${batchResult.failedChapterNumbers.joinToString("、")} 话未完成，再次提交可断点续作"
            }
            withContext(Dispatchers.IO) {
                if (ComicBatchCoordinator.removeFinishedManifest(manifestFile, batchId)) {
                    workerCheckpoint?.let { checkpoints.removeCompletedComicCheckpoint(it) }
                }
            }
            reloadIncompleteComicBatches()
            val quality = completedChapters.flatMap { it.panels }
            val notices = buildList {
                completedChapters.forEach { ch ->
                    if (ch.truncated) add("第 ${ch.chapterNumber} 话原文截断至 ${ch.processedChars} 字")
                    ch.fidelityReport?.let { report ->
                        if (report.missingSnippets.isNotEmpty()) {
                            add("第 ${ch.chapterNumber} 话 ${report.missingSnippets.size} 条对白待补充")
                        }
                    } ?: add("第 ${ch.chapterNumber} 话对白覆盖率待复核")
                }
            }
            val suffix = buildList {
                if (meta.enableQualityGate && quality.isNotEmpty()) add(qualitySummary(quality))
                if (notices.isNotEmpty()) add(notices.joinToString("；"))
            }.joinToString("；")
            Toast.makeText(
                context,
                if (meta.draftOnly) {
                    "已编排 ${inputs.size} 话分镜草稿（0 生图费用），可在「分镜预审工作台」挑选分格绘制"
                } else {
                    "漫画生成完成（共 ${inputs.size} 话）${if (suffix.isNotEmpty()) "：$suffix" else ""}"
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun enqueueBackgroundComicBatch(
        meta: ComicBatchJobMetadata,
        overrideManifestFile: File? = null
    ) {
        scope.launch {
            runCatchingCancellable {
                val live = ComicCallBudget(repository, pid, ::isCurrent)
                val targetFile = withContext(live) {
                    live.verify()
                    repository.requireProductionAllowed(pid)
                    val projectChars = characters.filter { it.projectId == pid }
                    val sceneSnapshot = scenes.filter { it.projectId == pid }
                    val scriptSlot = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)
                        ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
                        ?: modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
                            ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
                    val visionSlot = if (meta.enableQualityGate) {
                        modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION)
                    } else null
                    val imageConfig = withContext(Dispatchers.IO) {
                        comicImageConfig()
                    }
                    val imageCost = repository.estimateImageCallCostCny(imageConfig)
                    val quoteInputs = withContext(Dispatchers.IO) {
                        overrideManifestFile?.let { ComicBatchCoordinator.inputsForResumeQuote(it, meta) } ?: meta.chapters
                    }
                    val existingById: Map<String, ComicChapter> = withContext(Dispatchers.IO) {
                        val store = comicBookStore
                        if (store == null) {
                            emptyMap()
                        } else {
                            quoteInputs.mapNotNull { input ->
                                val id = input.chapterId
                                if (id.isBlank()) {
                                    null
                                } else {
                                    store.loadChapter(pid, id)?.takeIf { it.projectId == pid }?.let { id to it }
                                }
                            }.toMap()
                        }
                    }
                    val estimate = withContext(Dispatchers.IO) { ComicGenerationPipeline.estimateBatchComicCostCny(
                        chapters = quoteInputs,
                        meta = meta,
                        characters = projectChars,
                        scenes = sceneSnapshot,
                        scriptProfile = scriptSlot?.first,
                        scriptApiKey = scriptSlot?.second.orEmpty(),
                        imageCostCny = imageCost,
                        visionProfile = visionSlot?.first,
                        visionApiKey = visionSlot?.second.orEmpty(),
                        existingChapters = existingById
                    ) }
                    val priorBatchCost = withContext(Dispatchers.IO) {
                        val existingBatchId = overrideManifestFile?.let {
                            ComicBatchCoordinator.readJobPayload(it)?.batchId
                        }?.trim().orEmpty()
                        if (existingBatchId.isEmpty()) 0.0 else repository.batchCostCny(existingBatchId)
                    }
                    val budgetAuth = agentCore.requestComicBatchApproval(
                        projectId = pid,
                        label = "后台批量漫画 ${meta.chapters.size} 话（预计上限）",
                        estimate = estimate
                    ) { request ->
                        val answer = CompletableDeferred<Boolean>()
                        payment = request to answer
                        try { answer.await() } finally { payment = null }
                    }
                    withContext(Dispatchers.IO) {
                        check(comicImageConfig() == imageConfig) { "绘图模型已变化，请重新核价" }
                        val currentScript = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)
                            ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
                            ?: modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
                                ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
                        check(scriptSlot == currentScript && (!meta.enableQualityGate ||
                            visionSlot == modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION))) {
                            "编剧或视觉模型已变化，请重新核价"
                        }
                        val (file, saved) = prepareComicBatch(meta, overrideManifestFile)
                        val policy = repository.getBackgroundWorkPolicy()
                        val effectiveAuthOpCap = budgetAuth.operationCapCny?.let { remainingCap ->
                            (priorBatchCost + remainingCap).coerceAtLeast(0.0)
                        }
                        BatchGenerationScheduler.enqueueBatchComicGeneration(
                            context = context,
                            projectId = pid,
                            manifestFile = file,
                            policy = policy,
                            maxBudgetCny = meta.maxBudgetCny,
                            expectedBatchId = saved.batchId,
                            routeDigest = comicRouteDigest(imageConfig, imageCost, scriptSlot, visionSlot),
                            authorizedOperationCapCny = effectiveAuthOpCap,
                            authorizedProjectCapCny = budgetAuth.projectCapCny,
                            approvedByUser = budgetAuth.approvedByUser
                        )
                        file
                    }
                }
                reloadIncompleteComicBatches()
                Toast.makeText(
                    context,
                    "已将 ${meta.chapters.size} 话加入后台漫画队列（${targetFile.name.take(18)}），可在任务队列查看进度",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { err ->
                Toast.makeText(context, "入队后台漫画失败：${err.message.orEmpty()}", Toast.LENGTH_LONG).show()
            }
        }
    }

    var pickingBundle by remember(pid, sessionId) { mutableStateOf(false) }
    var pendingBundlePolicy by remember(pid, sessionId) {
        mutableStateOf(ComicImportConflictPolicy.SAVE_AS_NEW_VERSION)
    }
    var pendingBundleResult by remember(pid, sessionId) {
        mutableStateOf<((Result<Int>) -> Unit)?>(null)
    }
    val bundlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!pickingBundle) return@rememberLauncherForActivityResult
        pickingBundle = false
        val policy = pendingBundlePolicy
        val onResult = pendingBundleResult
        pendingBundleResult = null
        val store = comicBookStore
        val settled = java.util.concurrent.atomic.AtomicBoolean(false)
        fun settleImport(result: Result<Int>) {
            if (settled.compareAndSet(false, true)) onResult?.invoke(result)
        }
        if (uri == null || !isCurrent()) {
            settleImport(Result.failure(IllegalStateException("已取消选择工程包")))
            return@rememberLauncherForActivityResult
        }
        if (store == null || tasks[pid] != null) {
            settleImport(Result.failure(IllegalStateException(
                if (store == null) "漫画存储不可用" else "请等待当前漫画任务完成或取消"
            )))
            return@rememberLauncherForActivityResult
        }
        val previousTask = tasks[pid]
        launchComicTask("导入漫画工程包") { progress ->
            try {
                val count = withContext(Dispatchers.IO) {
                    val document = describeExternalDocument(context, uri)
                    require(document.extension == "zip") { "请选择 .hgcomic.zip 漫画工程包" }
                    withExternalFile(context, document) { archive ->
                        progress("正在核对章节、候选图和视觉设定…")
                        currentCoroutineContext()[ComicCallBudget]?.verify()
                        val job = currentCoroutineContext()[Job]
                        ComicPublishExporter.importEditableProjectBundle(
                            bundleZip = archive,
                            targetProjectId = pid,
                            comicStore = store,
                            conflictPolicy = policy,
                            checkActive = { job?.ensureActive() }
                        )
                    }
                }
                currentCoroutineContext()[ComicCallBudget]?.verify()
                Toast.makeText(context, "已导入 $count 话，可在作品库中查看", Toast.LENGTH_LONG).show()
                settleImport(Result.success(count))
            } catch (ce: CancellationException) {
                settleImport(Result.failure(IllegalStateException("导入已取消")))
                throw ce
            } catch (err: Exception) {
                settleImport(Result.failure(err))
                throw err
            }
        }
        val started = tasks[pid]?.takeIf { it !== previousTask }
        if (started == null) {
            settleImport(Result.failure(IllegalStateException("无法启动导入任务，请稍后重试")))
        } else {
            started.job.invokeOnCompletion { cause ->
                if (!settled.get()) {
                    comicScope.launch {
                        settleImport(Result.failure(IllegalStateException(
                            if (cause is CancellationException) "导入已取消" else "导入任务未完成"
                        )))
                    }
                }
            }
        }
    }
    val startBundleImport: (ComicImportConflictPolicy, ((Result<Int>) -> Unit)?) -> Unit =
        { policy, onResult ->
            val store = comicBookStore
            when {
                store == null -> {
                    Toast.makeText(context, "漫画存储不可用", Toast.LENGTH_SHORT).show()
                    onResult?.invoke(Result.failure(IllegalStateException("漫画存储不可用")))
                }
                tasks[pid] != null -> {
                    Toast.makeText(context, "请等待当前漫画任务完成或取消", Toast.LENGTH_SHORT).show()
                    onResult?.invoke(Result.failure(IllegalStateException("请等待当前漫画任务完成或取消")))
                }
                pickingBundle -> {
                    onResult?.invoke(Result.failure(IllegalStateException("正在选择工程包")))
                }
                else -> {
                    pendingBundlePolicy = policy
                    pendingBundleResult = onResult
                    pickingBundle = true
                    try {
                        bundlePicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    } catch (err: Exception) {
                        pickingBundle = false
                        pendingBundleResult = null
                        Toast.makeText(context, "无法打开文件选择器：${err.message.orEmpty()}", Toast.LENGTH_LONG).show()
                        onResult?.invoke(Result.failure(err))
                    }
                }
            }
        }

    val comicGalleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { pickedUri ->
        val target = pendingImageReplaceTarget?.also { pendingImageReplaceTarget = null } ?: return@rememberLauncherForActivityResult
        if (pickedUri == null) return@rememberLauncherForActivityResult
        val (expectedChapter, panelId, _) = target
        val store = comicBookStore ?: return@rememberLauncherForActivityResult
        launchComicTask("替换分格配图") {
            val tempPng = File.createTempFile("comic_panel_replace_", ".png", context.cacheDir)
            try {
                val updated = withContext(Dispatchers.IO) {
                    check(decodeBoundedGalleryPng(pickedUri, tempPng)) { "所选图片无效或无法读取" }
                    checkNotNull(
                        store.replacePanelImageFromFile(
                            projectId = pid,
                            chapterId = expectedChapter.id,
                            panelId = panelId,
                            imageFile = tempPng,
                            expectedChapter = expectedChapter
                        )
                    ) { "分格已删除，无法替换配图" }
                }
                currentCoroutineContext()[ComicCallBudget]?.verify()
                activeComicChapter = updated
                refreshComicSummaries(store)
                if (updated.enableQualityGate) {
                    val pipeline = comicGenerationPipeline
                    val vision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION)
                    val replacedPanel = updated.panels.singleOrNull { it.id == panelId }
                    if (pipeline != null && vision != null && replacedPanel != null && replacedPanel.canInspectDrawing()) {
                        val gate = ComicQualityGate(llmBackend = agentClient)
                        val ctx = currentComicContext(updated)
                        val est = ComicGenerationPipeline.estimateVisionCheckCny(replacedPanel, vision)
                        val inspected = runCatchingCancellable {
                            paidChapter(
                                NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
                                "《${updated.title}》第 ${replacedPanel.panelIndex + 1} 格替换图视觉质检",
                                est,
                                updated
                            ) {
                                pipeline.renderChapterPanels(
                                    projectId = pid,
                                    chapterId = updated.id,
                                    expectedChapter = updated,
                                    characterPortraitMap = ctx.characterPortraitMap,
                                    sceneReferenceMap = ctx.sceneReferenceMap,
                                    characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                                    seed = updated.seed,
                                    qualityGate = gate,
                                    qualityLlmProfile = vision.first,
                                    qualityApiKey = vision.second,
                                    autoHealFailedPanels = false,
                                    inspectExistingOnly = true,
                                    panelIds = setOf(panelId)
                                )
                            }
                        }
                        if (inspected.isSuccess) {
                            val postInspect = inspected.getOrThrow()
                            activeComicChapter = postInspect
                            refreshComicSummaries(store)
                            val score = postInspect.panels.singleOrNull { it.id == panelId }?.qualityScore ?: 0
                            Toast.makeText(context, "已替换底图并完成视觉质检（$score 分）", Toast.LENGTH_SHORT).show()
                        } else {
                            val reason = inspected.exceptionOrNull()?.message.orEmpty()
                            Toast.makeText(context, "已替换分格底图，可在编辑页补做视觉质检${if (reason.isNotBlank()) "：$reason" else ""}", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        Toast.makeText(context, "已从相册替换分格底图，待补做视觉质检后发布", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(context, "已从相册替换分格底图，保留原气泡", Toast.LENGTH_SHORT).show()
                }
            } finally {
                tempPng.delete()
            }
        }
    }

    val comicAssetPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { pickedUri ->
        val cb = pendingAssetPickCallback?.also { pendingAssetPickCallback = null } ?: return@rememberLauncherForActivityResult
        if (pickedUri == null) return@rememberLauncherForActivityResult
        val safePid = pid.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }
        val assetDir = File(context.filesDir, "agent_comics/$safePid/assets").apply { mkdirs() }
        val targetFile = File(assetDir, "asset_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.png")
        scope.launch {
            val savedPath = runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    check(decodeBoundedGalleryPng(pickedUri, targetFile)) { "所选图片无效" }
                    targetFile.absolutePath
                }
            }.getOrElse {
                targetFile.delete()
                null
            }
            if (savedPath != null) {
                cb(savedPath)
                Toast.makeText(context, "已载入视觉参考图片", Toast.LENGTH_SHORT).show()
            } else {
                targetFile.delete()
                Toast.makeText(context, "无法读取所选图片", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun convert(request: MotionRequest, overwrite: Boolean) {
        motionRequest = null
        launchComicTask("转换动态漫") {
            val conflict = if (overwrite) checkNotNull(request.conflict) else null
            repository.importComicMotion(
                chapter = request.chapter,
                overwrite = conflict,
                allowStaleArtwork = request.allowStaleArtwork
            ) {
                checkNotNull(currentCoroutineContext()[ComicCallBudget]).verify()
            }
            Toast.makeText(context, "已导入动态漫分镜", Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(resolvedProjectId, sessionId, comicBookStore, comicRequiresVision) {
        reloadComicChapters()
    }

    val latestComicToolSuccessKey = remember(sessionState.messages) {
        sessionState.messages
            .asReversed()
            .firstNotNullOfOrNull { msg ->
                msg.toolInvocations
                    .asReversed()
                    .firstOrNull { inv ->
                        inv.status == ToolCallStatus.SUCCEEDED &&
                            inv.toolName in NovelAgentComicTools.TOOL_NAMES
                    }
                    ?.let { inv -> "${msg.id}:${inv.id}:${inv.finishedAtMs}" }
            }
    }
    LaunchedEffect(latestComicToolSuccessKey) {
        if (latestComicToolSuccessKey != null) {
            reloadComicChapters()
        }
    }

    fun reloadSkills() {
        val store = skillStore ?: return
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    store.listSkills().map { s ->
                        AgentSkillUiItem(
                            name = s.name,
                            title = s.title,
                            description = s.description,
                            body = s.body,
                            enabled = s.enabled,
                            builtIn = s.builtIn
                        )
                    }
                }.getOrDefault(emptyList())
            }
            skillItems = loaded
        }
    }

    LaunchedEffect(skillStore) {
        reloadSkills()
    }

    fun launchAgentAction(block: suspend () -> Unit) {
        scope.launch {
            runCatchingCancellable { block() }.onFailure {
                Toast.makeText(context, "操作失败，请重试", Toast.LENGTH_LONG).show()
            }
        }
    }

    // The card may scroll out of composition or disappear while the director resumes work.
    var submittingApproval by remember(sessionState.sessionId, sessionState.pendingApproval?.id) {
        mutableStateOf(false)
    }
    fun submitApproval(action: suspend () -> Unit) {
        if (submittingApproval) return
        submittingApproval = true
        scope.launch {
            try {
                runCatchingCancellable { action() }.onFailure {
                    Toast.makeText(context, "提交审批失败，请重试", Toast.LENGTH_LONG).show()
                }
            } finally {
                submittingApproval = false
            }
        }
    }

    return {
        if (omnibusFiles.isNotEmpty()) {
            val files = omnibusFiles
            AlertDialog(onDismissRequest = { omnibusFiles = emptyList() }, title = { Text("漫画合集已导出") },
                text = { Column {
                    Text("选择 PDF 或 CBZ 保存、分享。来源话次变化后请重新导出合集。")
                    files.forEach { file ->
                        TextButton(onClick = {
                            omnibusFiles = emptyList()
                            runWithLegacyStoragePermission {
                                launchComicTask("保存漫画合集") {
                                    val saved = withContext(Dispatchers.IO) {
                                        val ctx = coroutineContext
                                        ComicShareHelper.saveDocumentToDownloads(context, file) { ctx.ensureActive() }
                                    }
                                    currentCoroutineContext()[ComicCallBudget]?.verify()
                                    Toast.makeText(context, formatComicDocumentDelivery(file.extension.uppercase(java.util.Locale.ROOT), file, saved),
                                        Toast.LENGTH_LONG).show()
                                }
                            }
                        }) { Text("保存 ${file.extension.uppercase(java.util.Locale.ROOT)} 到下载目录") }
                        TextButton(onClick = {
                            omnibusFiles = emptyList()
                            launchComicTask("分享漫画合集") {
                                val intent = withContext(Dispatchers.IO) {
                                    ComicShareHelper.buildShareIntent(context, listOf(file), "分享漫画合集").getOrThrow()
                                }
                                currentCoroutineContext()[ComicCallBudget]?.verify()
                                context.startActivity(intent)
                            }
                        }) { Text("分享 ${file.extension.uppercase(java.util.Locale.ROOT)} 合集") }
                    }
                } }, confirmButton = { TextButton(onClick = { omnibusFiles = emptyList() }) { Text("完成") } })
        }
        payment?.let { (request, answer) ->
            AlertDialog(onDismissRequest = { answer.complete(false) }, title = { Text(request.title) },
                text = { Text(request.description) },
                confirmButton = { TextButton(onClick = { answer.complete(true) }) { Text("仅批准本次操作") } },
                dismissButton = { TextButton(onClick = { answer.complete(false) }) { Text("取消") } })
        }
        motionRequest?.let { request ->
            val stalePanels = request.chapter.panels.count { it.needsRedraw }
            val canConfirm = stalePanels == 0 || request.allowStaleArtwork
            AlertDialog(onDismissRequest = { motionRequest = null }, title = { Text("转为动态漫 · ${request.chapter.title}") },
                text = {
                    Column {
                        Text("新建独立分集可保留已有视频和分镜。")
                        if (stalePanels > 0) {
                            Text("注意：有 $stalePanels 格修改了分镜描述但尚未重绘，建议先重绘后再转。")
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = request.allowStaleArtwork,
                                    onCheckedChange = { motionRequest = request.copy(allowStaleArtwork = it) }
                                )
                                Text("明确确认沿用未重绘旧底图转动态漫")
                            }
                        }
                        request.conflict?.let { (ep, shots, takes) ->
                            Text("覆盖第 ${ep.episodeNumber} 集《${ep.title}》将删除原有 ${shots.size} 个分镜、${takes.size} 条拍摄素材，并使原导出失效。")
                            TextButton(enabled = canConfirm, onClick = { convert(request, true) }) { Text("确认覆盖第 ${ep.episodeNumber} 集") }
                        }
                    }
                }, confirmButton = { TextButton(enabled = canConfirm, onClick = { convert(request, false) }) { Text("新建独立分集") } },
                dismissButton = { TextButton(onClick = { motionRequest = null }) { Text("取消") } })
        }
        shareChapter?.let { chapter ->
            AlertDialog(onDismissRequest = { shareChapter = null }, title = { Text("选择分享格式") },
                text = { Column {
                    chapter.shareFormats().keys.forEach { format ->
                        TextButton(onClick = {
                            shareChapter = null
                            launchComicTask("准备分享") {
                                val intent = withContext(Dispatchers.IO) {
                                    val live = loadExact(chapter.id)
                                    check(live.createdAtMs == chapter.createdAtMs && live.contentVersion == chapter.contentVersion) { "漫画已修改，请重新导出" }
                                    val files = live.shareFormats().getValue(format).map { File(it) }
                                    check(files.all { ComicShareHelper.isSafeExportFile(it) }) { "漫画成品不完整，请重新导出" }
                                    ComicShareHelper.buildShareIntent(context = context, files = files, chooserTitle = "分享漫画 · $format").getOrThrow()
                                }
                                currentCoroutineContext()[ComicCallBudget]?.verify()
                                context.startActivity(intent)
                            }
                        }) { Text(format) }
                    }
                } }, confirmButton = { TextButton(onClick = { shareChapter = null }) { Text("取消") } })
        }

        AgentDirectorScreen(
            sessionState = sessionState,
            projects = projects,
            activeProject = activeProject,
            episodes = episodes.filter { it.projectId == resolvedProjectId },
            validExports = validExports.filter { it.projectId == resolvedProjectId && it in episodes },
            verifyExport = { ep ->
                agentCore.sessionState.value.projectId == ep.projectId && !repository.isProjectTrashed(ep.projectId) &&
                    ep in exportFlow.first()
            },
            characters = characters,
            scenes = scenes,
            registryState = registryState,
            configuredKeyAliases = configuredKeyAliases,
            onSendMessage = { text, onQueued ->
                val epoch = agentCore.currentSessionEpoch
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    runCatchingCancellable {
                        agentCore.sendUserMessage(
                            text = text,
                            expectedSessionId = sessionId,
                            expectedProjectId = activeProjectId,
                            expectedSessionEpoch = epoch,
                            onQueued = onQueued
                        )
                    }.onFailure {
                        Toast.makeText(context, "发送失败，请确认当前会话后重试", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onImportNovelFile = onImportNovelFile,
            submittingApproval = submittingApproval,
            onRespondApproval = { requestId, approved, feedback ->
                submitApproval { agentCore.respondToApproval(requestId, approved, feedback) }
            },
            onUpdatePolicyAndRespondApproval = { newPolicy, approvalId, approved, feedback ->
                submitApproval { agentCore.updatePolicyAndRespondApproval(newPolicy, approvalId, approved, feedback) }
            },
            onPauseRun = {
                agentCore.pauseRun()
            },
            onSelectProject = { projectId ->
                val targetTitle = projects.firstOrNull { it.id == projectId }?.title.orEmpty()
                launchAgentAction {
                    agentCore.switchProjectSession(projectId = projectId, title = targetTitle)
                }
            },
            historyRevision = historyRevision,
            searchSessions = agentCore::sessionHistory,
            onLoadSession = { id -> launchAgentAction { check(agentCore.loadSession(id)) } },
            onDeleteSessions = { ids ->
                launchAgentAction {
                    try { agentCore.deleteSessions(ids) } finally { historyRevision++ }
                }
            },
            onNewProjectSession = {
                activeProject?.let { project -> launchAgentAction { agentCore.createNewSession(project.id, project.title) } }
            },
            onCreateNewNovelChat = {
                scope.launch {
                    agentCore.createNewSession(projectId = "", projectTitle = "")
                }
            },
            onOpenModelSettings = onOpenModelSettings,
            bottomNavigation = bottomNavigation,
            onOpenLegacyStudio = {
                onOpenLegacyStudio(activeProject?.id)
            },
            onOpenQueue = onOpenQueue,
            onPlayVideo = { rawPath ->
                val trimmed = rawPath.trim()
                val resolvedUri: Uri? = when {
                    trimmed.startsWith("content://", ignoreCase = true) -> {
                        runCatching { Uri.parse(trimmed) }.getOrNull()
                    }
                    trimmed.startsWith("file://", ignoreCase = true) -> {
                        val parsedPath = runCatching { Uri.parse(trimmed).path }.getOrNull()
                            ?: trimmed.removePrefix("file://")
                        val file = File(parsedPath)
                        if (file.exists()) {
                            runCatching {
                                FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                            }.getOrNull()
                        } else {
                            null
                        }
                    }
                    else -> {
                        val file = File(trimmed)
                        if (file.exists()) {
                            runCatching {
                                FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                            }.getOrNull()
                        } else {
                            null
                        }
                    }
                }
                if (resolvedUri == null) {
                    Toast.makeText(context, "成片文件不存在或尚未生成", Toast.LENGTH_SHORT).show()
                } else {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(resolvedUri, "video/mp4")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            clipData = ClipData.newRawUri("成片视频", resolvedUri)
                        }
                        val chooserIntent = Intent.createChooser(intent, "播放成片").apply {
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            clipData = ClipData.newRawUri("成片视频", resolvedUri)
                        }
                        context.startActivity(chooserIntent)
                    }.onFailure { err ->
                        Toast.makeText(context, "无法打开播放器：${err.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onExportVideo = { path ->
                if (isExportingVideo) {
                    Toast.makeText(context, "正在导出相册，请稍候", Toast.LENGTH_SHORT).show()
                } else {
                    isExportingVideo = true
                    scope.launch {
                        try {
                            val destination = withVideoExportSource(context, path) { file, name ->
                                val result = episodeVideoAssembler.saveToPublicMovies(file, name)
                                check(Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || result.startsWith("content://")) {
                                    "系统相册不可写"
                                }
                                result
                            }
                            val message = if (destination.startsWith("content://")) {
                                "已导出至系统相册（Movies/HuangguoDrama）"
                            } else "已保存至 $destination"
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toast.makeText(context, "导出相册失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                        } finally {
                            isExportingVideo = false
                        }
                    }
                }
            },
            onMergeLongFilm = {
                val epoch = agentCore.currentSessionEpoch
                val title = activeProject?.title?.ifBlank { "当前小说" } ?: "当前小说"
                launchAgentAction {
                    agentCore.sendUserMessage(
                        text = "请把《$title》所有已完成章节按顺序分段合并为一部完整的 ${activeProject?.aspectRatio ?: "16:9"} 长片 MP4，并回报输出路径。",
                        expectedSessionId = sessionId,
                        expectedProjectId = activeProjectId,
                        expectedSessionEpoch = epoch
                    )
                }
            },
            onUpdateApprovalPolicy = { policy ->
                scope.launch {
                    runCatchingCancellable { agentCore.updateApprovalPolicy(policy) }
                        .onFailure { Toast.makeText(context, "保存审批策略失败：${it.message.orEmpty()}", Toast.LENGTH_LONG).show() }
                }
            },
            comicChapters = comicChapters,
            activeComicChapter = activeComicChapter,
            isComicBusy = isComicBusy,
            comicStatusMessage = comicStatusMessage,
            onCreateComicRequest = { request ->
                val store = checkNotNull(comicBookStore) { "漫画存储暂不可用" }
                val custom = request.customText.isNotBlank()
                val readingDirection = if (request.rightToLeft) ComicReadingDirection.RTL else ComicReadingDirection.LTR
                val meta = withContext(Dispatchers.IO) {
                    val live = ComicCallBudget(repository, pid, ::isCurrent)
                    live.verify()
                    val existing = store.archiveChapters(pid)
                    val targets = if (custom) {
                        val last = existing.maxOfOrNull { it.parentChapterNumber ?: it.chapterNumber } ?: 0
                        listOf(maxOf(last, episodes.filter { it.projectId == pid }.maxOfOrNull { it.episodeNumber } ?: 0) + 1)
                    } else request.chapterNumbers.distinct()
                    require(targets.isNotEmpty()) { "请选择有正文的章节或填写自定义剧情" }
                    val settings = ComicProductionSettings(
                        format = request.format,
                        artStyle = request.artStyle,
                        readingDirection = readingDirection,
                        targetPanelCount = request.targetPanelCount,
                        enableQualityGate = request.enableQualityGate,
                        selectedCharacterNames = request.selectedCharacterNames,
                        seed = request.seed,
                        aspectOverride = request.aspectOverride,
                        draftOnly = request.draftOnly,
                        maxBudgetCny = request.maxBudgetCny,
                        splitUltraLongChapters = request.splitUltraLongChapters
                    )
                    val inputs = targets.sorted().flatMap { number ->
                        val episode = if (custom) null else episodes.singleOrNull { it.projectId == pid && it.episodeNumber == number }
                        val text = request.customText.trim().ifBlank { episode?.sourceNovelText.orEmpty().trim().ifBlank { episode?.synopsis.orEmpty().trim() } }
                        require(text.isNotBlank()) { "第 $number 章没有正文或摘要，请填写自定义剧情" }
                        val title = request.customTitle.trim().ifBlank { episode?.title.orEmpty().ifBlank { "第 $number 话" } }
                        ComicScriptAdapter.splitChapterIntoEpisodes(number, title, text,
                            targetPanelsPerEpisode = settings.targetPanelCount,
                            splitUltraLongChapters = settings.splitUltraLongChapters).map { part ->
                            val matched = ComicBookPlanner.findExistingChapterForPart(part, existing, pid)
                            ComicBookPlanner.batchInput(part, matched, settings)
                        }
                    }
                    live.verify()
                    store.saveProductionSettings(pid, settings)
                    ComicBookPlanner.rememberProductionSettings(pid, settings)
                    ComicBatchJobMetadata(
                        projectId = pid,
                        projectTitle = activeProject?.title.orEmpty(),
                        format = request.format,
                        artStyle = request.artStyle,
                        readingDirection = readingDirection,
                        targetPanelCount = request.targetPanelCount,
                        enableQualityGate = request.enableQualityGate,
                        selectedCharacterNames = request.selectedCharacterNames,
                        maxBudgetCny = request.maxBudgetCny,
                        draftOnly = request.draftOnly,
                        seed = request.seed,
                        aspectOverride = request.aspectOverride,
                        chapters = inputs
                    )
                }
                if (!isCurrent()) throw CancellationException("漫画工程已切换")
                check(tasks[pid] == null) { "请等待当前漫画任务完成或取消" }
                if (request.runInBackground) enqueueBackgroundComicBatch(meta) else launchForegroundComicBatch(meta)
            },
            onSelectComicChapter = { chapterId ->
                if (tasks[pid] == null) reloadComicChapters(preferredChapterId = chapterId)
            },
            onSaveComicPanel = { expected, draft ->
                runCatchingCancellable {
                    val store = checkNotNull(comicBookStore)
                    val current = checkNotNull(activeComicChapter)
                    check(tasks[pid] == null && current.projectId == pid && expected.id == draft.id) { "漫画任务正在运行" }
                    val updated = withContext(Dispatchers.IO) {
                        ComicCallBudget(repository, pid, ::isCurrent).verify()
                        checkNotNull(store.updatePanel(pid, current.id, expected.id, current.createdAtMs) { panel ->
                            panel.mergeEditorDraft(expected, draft)
                        }) { "分格已删除" }
                    }
                    check(isCurrent() && activeComicChapter?.id == current.id && activeComicChapter?.createdAtMs == current.createdAtMs)
                    activeComicChapter = updated
                    reloadComicChapters(current.id)
                }
            },
            onComicReadingProgress = { chapterId, index ->
                val chapter = activeComicChapter
                if (isCurrent() && chapter?.id == chapterId) {
                    comicScope.launch {
                        fun sameChapter() = isCurrent() && activeComicChapter?.let {
                            it.id == chapter.id && it.createdAtMs == chapter.createdAtMs && it.contentVersion == chapter.contentVersion
                        } == true
                        progressWriter.save(chapter, write = {
                            withContext(Dispatchers.IO) {
                                if (!isCurrent()) throw CancellationException("漫画工程已切换")
                                comicBookStore?.updateReadingProgress(pid, chapterId, index, expectedChapter = chapter)
                            }
                        }, onSaved = { saved ->
                            if (sameChapter()) {
                                activeComicChapter = activeComicChapter?.copy(lastReadPageIndex = saved.lastReadPageIndex)
                                if (comicStatusMessage.startsWith("保存阅读进度失败")) comicStatusMessage = ""
                            }
                        }, onFailure = { err ->
                            if (sameChapter()) comicStatusMessage = "保存阅读进度失败：${err.message.orEmpty()}"
                        })
                    }
                }
            },
            onMoveComicPanelUp = { panelId ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    val ids = current.panels.sortedBy { it.panelIndex }.map { it.id }.toMutableList()
                    val idx = ids.indexOf(panelId)
                    if (idx > 0) {
                        ids.removeAt(idx)
                        ids.add(idx - 1, panelId)
                        launchComicTask("更新漫画") {
                            val updated = withContext(Dispatchers.IO) {
                                store.reorderPanels(current.projectId, current.id, ids, current)
                            }
                            if (updated != null) activeComicChapter = updated
                        }
                    }
                }
            },
            onMoveComicPanelDown = { panelId ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    val ids = current.panels.sortedBy { it.panelIndex }.map { it.id }.toMutableList()
                    val idx = ids.indexOf(panelId)
                    if (idx in 0 until ids.lastIndex) {
                        ids.removeAt(idx)
                        ids.add(idx + 1, panelId)
                        launchComicTask("更新漫画") {
                            val updated = withContext(Dispatchers.IO) {
                                store.reorderPanels(current.projectId, current.id, ids, current)
                            }
                            if (updated != null) activeComicChapter = updated
                        }
                    }
                }
            },
            onDeleteComicPanel = { current, panelId ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    launchComicTask("删除分格") {
                        val updated = withContext(Dispatchers.IO) {
                            store.deletePanel(pid, current.id, panelId, expectedChapter = current)
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            refreshComicSummaries(store)
                            Toast.makeText(context, "已删除该分格", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onChangeComicPageLayout = { pageIndex, template ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    launchComicTask("更新漫画") {
                        val updated = withContext(Dispatchers.IO) {
                            store.updatePageLayout(current.projectId, current.id, pageIndex, template, current)
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            Toast.makeText(context, "已切换为「${template.label}」", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onToggleComicBookmark = { pageIndex ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("更新漫画") {
                    val updatedBookmarks = current.bookmarkedPageIndices.toMutableSet().apply {
                        if (!add(pageIndex)) remove(pageIndex)
                    }.sorted()
                    val updated = withContext(Dispatchers.IO) {
                        store.updateReadingProgress(current.projectId, current.id, pageIndex, updatedBookmarks, current)
                    }
                    if (updated != null) activeComicChapter = updated
                }
            },
            onRenameComicChapter = { newTitle ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("更新漫画") {
                    val updated = withContext(Dispatchers.IO) {
                        store.renameChapter(current.projectId, current.id, newTitle, current)
                    }
                    if (updated != null) {
                        activeComicChapter = updated
                        refreshComicSummaries(store)
                        Toast.makeText(context, "已重命名为《${updated.title}》", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDeleteComicChapter = { expected ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val chapterId = expected.id
                launchComicTask("删除漫画") {
                    val deleted = withContext(Dispatchers.IO) {
                        val paths = repository.comicDeletionProtectedPaths()
                        store.deleteChapter(pid, chapterId, paths, expectedChapter = expected)
                    }
                    if (deleted) {
                        if (activeComicChapter?.id == chapterId) activeComicChapter = null
                        reloadComicChapters()
                        Toast.makeText(context, "已删除该漫画章节", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onCancelComicBusy = {
                batchCoordinators.remove(pid)?.let { coordinator ->
                    coordinator.cancelCurrentBatch(coordinator.progress.value.taskId.ifBlank { null })
                }
                tasks[pid]?.let { task ->
                    comicStatusMessage = "正在取消${task.type}…"
                    comicScope.launch { task.job.cancelAndJoin() }
                }
            },
            onShareComic = { chapterId, paths ->
                launchComicTask("检查漫画成品") {
                    if (chapterId.isBlank()) {
                        val files = withContext(Dispatchers.IO) {
                            val directory = File(context.filesDir, "agent_comics/$pid/omnibus").canonicalFile
                            check(paths.isNotEmpty()) { "请先导出漫画合集" }
                            paths.distinct().map { File(it).canonicalFile }.onEach {
                                check(it.parentFile == directory && ComicShareHelper.isSafeExportFile(it)) {
                                    "合集来源已变更或文件不可用，请重新导出"
                                }
                            }
                        }
                        currentCoroutineContext()[ComicCallBudget]?.verify()
                        omnibusFiles = files
                    } else {
                        val chapter = loadExact(chapterId)
                        check(chapter.shareFormats().isNotEmpty()) { "请先导出当前版本的 PDF、CBZ 或图片" }
                        shareChapter = chapter
                    }
                }
            },
            onShareComicPanel = { panelId ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("分享分格") {
                    val intent = withContext(Dispatchers.IO) {
                        val chapter = loadExact(current.id)
                        val panel = chapter.panels.single { it.id == panelId }
                        check(panel.isProductionReady(chapter.enableQualityGate, modelSlotStore.resolveProfile(AgentModelSlot.VISION) != null)) {
                            "请先完成该分格的绘制和质检再分享"
                        }
                        val out = File(store.exportsDir(pid, chapter.id), "share_${panel.id}_${chapter.contentVersion}.png")
                        val file = ComicPageRenderer().renderSinglePanelWithBubbles(panel = panel, artStyle = chapter.artStyle,
                            outputFile = out, verticalText = chapter.readingDirection == ComicReadingDirection.RTL)
                        check(ComicShareHelper.isSafeExportFile(file)) { "分格尚未生成" }
                        ComicShareHelper.buildShareIntent(context = context, files = listOf(file), chooserTitle = "分享第 ${panel.panelIndex + 1} 格").getOrThrow()
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    context.startActivity(intent)
                }
            },
            onConvertComicToMotion = { chapterId ->
                launchComicTask("读取动态漫目标") {
                    check(resolvedProjectId.isNotBlank()) { "请先绑定作品工程" }
                    val chapter = loadExact(chapterId)
                    val episode = repository.observeEpisodes(pid).first().singleOrNull { it.episodeNumber == chapter.chapterNumber }
                    val conflict = episode?.let { repository.inspectComicMotionConflict(pid, it.id) }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    motionRequest = MotionRequest(chapter, conflict)
                }
            },
            onToggleComicFormat = { newFormat ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    launchComicTask("切换漫画格式") {
                        val updated = withContext(Dispatchers.IO) {
                            val live = loadExact(current.id)
                            check(live.contentVersion == current.contentVersion && live.createdAtMs == current.createdAtMs)
                            val pages = ComicScriptAdapter.autoAssignPages(live.panels, newFormat)
                            val pageByPanel = pages.flatMap { page -> page.panelIds.map { it to page.pageIndex } }.toMap()
                            val panels = live.panels.map { it.copy(pageIndex = pageByPanel.getValue(it.id)) }
                            val newPageByOld = live.panels.sortedBy { it.panelIndex }.groupBy { it.pageIndex }
                                .mapValues { (_, group) -> pageByPanel.getValue(group.first().id) }
                            val changed = live.copy(format = newFormat, panels = panels, pages = pages,
                                lastReadPageIndex = newPageByOld[live.lastReadPageIndex] ?: 0,
                                bookmarkedPageIndices = live.bookmarkedPageIndices.mapNotNull(newPageByOld::get).distinct().sorted(),
                                updatedAtMs = System.currentTimeMillis())
                            currentCoroutineContext()[ComicCallBudget]?.verify()
                            val task = store.beginTask(pid, current.id, job = currentCoroutineContext()[Job]) { initial ->
                                check(initial == live) { "漫画已更新，请重新切换格式" }
                            }
                            try {
                                store.commitAdaptation(task, changed)
                            } finally {
                                store.finishTask(task)
                            }
                        }
                        activeComicChapter = updated
                        refreshComicSummaries(store)
                    }
                }
            },
            onRegenerateComicPanel = { panelId, promptOverride ->
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("单格重绘", paid = true) { progress ->
                    val expected = current.panels.single { it.id == panelId }
                    val config = repository.resolveImageConfigForProject(pid)
                    val ctx = currentComicContext(current)
                    val suggested = ComicGenerationPipeline.suggestedRepairPromptFor(expected)
                    val useGate = current.enableQualityGate || (promptOverride != null && promptOverride == suggested)
                    val vision = if (useGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
                    val gate = if (useGate) ComicQualityGate(llmBackend = agentClient) else null
                    val visionCost = ComicGenerationPipeline.estimateVisionCheckCny(expected, vision,
                        promptOverride?.takeIf { it.isNotBlank() } ?: expected.visualPrompt)
                    val attempts = if (current.enableQualityGate) 2 else 1
                    val label = "${config.modelName} · 《${current.title}》第 ${expected.panelIndex + 1} 格重绘"
                    progress(label)
                    val updated = paidChapter(
                        NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL,
                        label,
                        attempts * (2 * repository.estimateImageCallCostCny(config) + visionCost),
                        current
                    ) {
                        pipeline.regenerateSinglePanel(
                            projectId = pid,
                            chapterId = current.id,
                            expectedChapter = current,
                            panelId = panelId,
                            promptOverride = promptOverride,
                            characterPortraitMap = ctx.characterPortraitMap,
                            sceneReferenceMap = ctx.sceneReferenceMap,
                            characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                            seed = current.seed,
                            qualityGate = gate,
                            qualityLlmProfile = vision?.first,
                            qualityApiKey = vision?.second.orEmpty(),
                            autoHealFailedPanels = current.enableQualityGate
                        )
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    activeComicChapter = updated
                    refreshComicSummaries(store)
                    val result = updated.panels.single { it.id == panelId }
                    if (result.revision > expected.revision && result.needsVisionReview() &&
                        withContext(Dispatchers.IO) { result.hasReadableImage() }) {
                        Toast.makeText(context, "已保留底图，请仅补做视觉质检，无需重绘", Toast.LENGTH_LONG).show()
                        return@launchComicTask
                    }
                    check(withContext(Dispatchers.IO) { result.isUsable() } && result.revision > expected.revision &&
                        result.imagePath.isNotBlank() && result.failureReason.isBlank()) {
                        result.failureReason.ifBlank { result.errorMessage.ifBlank { "未生成新图片" } }
                    }
                    Toast.makeText(context, "该分格已重绘完成", Toast.LENGTH_SHORT).show()
                }
            },
            onRenderMissingComicPanels = {
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask("补绘分格", paid = true) { progress ->
                    val config = repository.resolveImageConfigForProject(pid)
                    val ctx = currentComicContext(current)
                    val vision = if (current.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
                    val gate = if (current.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
                    val missingPanels = withContext(Dispatchers.IO) { current.panels.filter { it.needsRedraw || !it.meetsQuality(gate, vision?.first) } }
                    val estimate = withContext(Dispatchers.IO) { ComicGenerationPipeline.estimateChapterRenderAndRepairCostCny(
                        panels = current.panels,
                        imageCostCny = repository.estimateImageCallCostCny(config),
                        enableQualityGate = current.enableQualityGate,
                        visionProfile = vision?.first,
                        visionApiKey = vision?.second.orEmpty()
                    ) }
                    val label = "${config.modelName} · 《${current.title}》补绘/重绘 ${missingPanels.size} 格"
                    progress(label)
                    val composed = paidChapter(
                        NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
                        label,
                        estimate,
                        current
                    ) {
                        val rendered = pipeline.renderChapterPanels(
                            projectId = pid,
                            chapterId = current.id,
                            expectedChapter = current,
                            characterPortraitMap = ctx.characterPortraitMap,
                            onProgress = { done, total, _ -> progress("$label ($done/$total)…") },
                            sceneReferenceMap = ctx.sceneReferenceMap,
                            characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                            seed = current.seed,
                            qualityGate = gate,
                            qualityLlmProfile = vision?.first,
                            qualityApiKey = vision?.second.orEmpty(),
                            autoHealFailedPanels = current.enableQualityGate
                        )
                        if (rendered.panels.all { !it.needsRedraw && it.meetsQuality(gate, vision?.first) }) {
                            pipeline.composeAndExportChapter(pid, rendered.id, requireVision = vision != null, expectedChapter = rendered)
                        } else rendered
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    activeComicChapter = composed
                    refreshComicSummaries(store)
                    val unfinished = withContext(Dispatchers.IO) {
                        composed.panels.filter { it.needsRedraw || !it.meetsQuality(gate, vision?.first) }
                    }
                    val review = unfinished.count { !it.needsRedraw && it.status == ComicPanelStatus.READY && it.needsVisionReview() }
                    val message = when {
                        unfinished.isEmpty() -> "漫画页面合成完成"
                        review > 0 -> "仍有 ${unfinished.size} 格未完成，其中 $review 格已留底图，请仅补做视觉质检"
                        else -> "仍有 ${unfinished.size} 格未完成，请检查失败原因"
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            },
            onInspectComicQuality = { autoHeal, panelId ->
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                launchComicTask(if (autoHeal) "视觉质检并自愈" else "画质体检", paid = true) { progress ->
                    val ctx = currentComicContext(current)
                    val vision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION)
                    val gate = ComicQualityGate(llmBackend = agentClient)
                    val config = repository.resolveImageConfigForProject(pid)
                    val selected = withContext(Dispatchers.IO) {
                        current.panels.filter { (panelId == null || it.id == panelId) && it.canInspectDrawing() }
                    }
                    check(selected.isNotEmpty()) { "暂无可检查的成图，待审、待选候选和待重绘分格已跳过" }
                    if (panelId != null) {
                        val panel = selected.single()
                        check(!autoHeal && (panel.needsVisionReview() || panel.qualityStatus == ComicQualityStatus.NOT_CHECKED)) {
                            "分格已变化，请刷新后重新选择"
                        }
                        check(withContext(Dispatchers.IO) { panel.hasReadableImage() }) { "底图缺失或损坏，请先恢复图片" }
                        check(vision != null) { "请先配置视觉模型，补检会沿用现有底图" }
                        gate.requireAvailableForDrawing(vision.first, vision.second)
                    }
                    val ids = selected.mapTo(mutableSetOf()) { it.id }
                    val inspectEstimate = withContext(Dispatchers.IO) {
                        selected.filter { it.hasReadableImage() && !gate.accepts(it, vision?.first) &&
                            it.qualityStatus != ComicQualityStatus.VISION_FAILED }
                            .sumOf { ComicGenerationPipeline.estimateVisionCheckCny(it, vision) }
                    }
                    val healEstimate = if (!autoHeal) 0.0 else {
                        withContext(Dispatchers.IO) {
                            ComicGenerationPipeline.estimateChapterRenderAndRepairCostCny(selected,
                                repository.estimateImageCallCostCny(config), true, vision?.first, vision?.second.orEmpty())
                        }
                    }
                    val label = if (panelId != null) "《${current.title}》第 ${selected.single().panelIndex + 1} 格仅补检，不重绘"
                        else "《${current.title}》${if (autoHeal) "视觉质检并自愈" else "画质体检"} · ${ids.size} 格"
                    progress(label)
                    val updated = paidChapter(
                        NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
                        label,
                        if (autoHeal) healEstimate else inspectEstimate,
                        current
                    ) {
                        val res = pipeline.renderChapterPanels(
                            projectId = pid,
                            chapterId = current.id,
                            expectedChapter = current,
                            characterPortraitMap = ctx.characterPortraitMap,
                            onProgress = { done, total, _ -> progress("$label ($done/$total)…") },
                            sceneReferenceMap = ctx.sceneReferenceMap,
                            characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                            seed = current.seed,
                            qualityGate = gate,
                            qualityLlmProfile = vision?.first,
                            qualityApiKey = vision?.second.orEmpty(),
                            autoHealFailedPanels = autoHeal,
                            inspectExistingOnly = !autoHeal,
                            panelIds = ids
                        )
                        if (autoHeal && res.panels.all { !it.needsRedraw && it.meetsQuality(gate, vision?.first) } && res.contentVersion != current.contentVersion) {
                            pipeline.composeAndExportChapter(pid, res.id, requireVision = vision != null, expectedChapter = res)
                        } else {
                            res
                        }
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    activeComicChapter = updated
                    refreshComicSummaries(store)
                    val summary = qualitySummary(updated.panels.filter { it.id in ids })
                    Toast.makeText(context, summary.ifBlank { "质检完成" }, Toast.LENGTH_LONG).show()
                }
            },
            onToggleComicReadingDirection = { direction ->
                val store = comicBookStore ?: return@AgentDirectorScreen
                val current = activeComicChapter ?: return@AgentDirectorScreen
                if (!isComicBusy) {
                    launchComicTask("切换阅读方向") {
                        val updated = withContext(Dispatchers.IO) {
                            val live = loadExact(current.id)
                            checkNotNull(store.updateReadingDirection(pid, live.id, direction, expectedChapter = live))
                        }
                        activeComicChapter = updated
                        refreshComicSummaries(store)
                        val dirLabel = if (direction == ComicReadingDirection.RTL) "从右到左（日漫）" else "从左到右"
                        Toast.makeText(context, "已切换阅读方向：$dirLabel", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onReplaceComicPanelImage = { panelId ->
                val current = activeComicChapter
                if (!isComicBusy && current != null) {
                    pendingImageReplaceTarget = Triple(current, panelId, current.createdAtMs)
                    comicGalleryPicker.launch("image/*")
                }
            },
            incompleteComicBatches = incompleteComicBatches,
            onResumeIncompleteComicBatch = { batch, background ->
                if (background) {
                    enqueueBackgroundComicBatch(batch.metadata, batch.manifestFile)
                } else {
                    launchForegroundComicBatch(batch.metadata, batch.manifestFile)
                }
            },
            onDiscardIncompleteComicBatch = { batch ->
                scope.launch {
                    val removed = withContext(Dispatchers.IO) {
                        val activePaths = runCatchingCancellable {
                            BatchGenerationScheduler.activeComicManifestPaths(context, pid)
                        }.getOrElse { return@withContext false }
                        runCatchingCancellable {
                            val checkpoints = WorkerCheckpointStore(context)
                            val checkpoint = if (batch.metadata.batchId.isBlank()) null else
                                checkpoints.comicCheckpoint(batch.manifestFile, batch.metadata)
                            val removed = ComicBatchCoordinator.discardBatchManifest(context.filesDir,
                                batch.manifestFile, activePaths, batch.metadata)
                            if (removed && checkpoint != null) checkpoints.removeCompletedComicCheckpoint(checkpoint)
                            removed
                        }.getOrDefault(false)
                    }
                    reloadIncompleteComicBatches()
                    val msg = if (removed) "已放弃该未完成漫画断点" else "该后台漫画任务仍在队列或运行中，请先取消后再删除断点"
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
            comicStudioCallbacks = ComicStudioCallbacks(
                onImportEditableBundle = if (comicBookStore == null || tasks[pid] != null) null else ({
                    startBundleImport(ComicImportConflictPolicy.SAVE_AS_NEW_VERSION, null)
                }),
                onImportEditableBundleWithPolicy = if (comicBookStore == null) null else ({ policy, onResult ->
                    startBundleImport(policy, onResult)
                }),
                estimatedCostPerPanelCny = comicImagePrice,
                chapterTextProvider = { chapterNum ->
                    episodes.firstOrNull { it.projectId == pid && it.episodeNumber == chapterNum }
                        ?.let { it.sourceNovelText.ifBlank { it.synopsis } }
                        .orEmpty()
                },
                onRevisePanelSource = { expected, panelId, source ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    if (expected.projectId != pid || expected.id != activeComicChapter?.id) return@ComicStudioCallbacks
                    launchComicTask("局部改编分镜") {
                        val revised = withContext(Dispatchers.IO) { store.revisePanelSource(expected, panelId, source) }
                        if (isCurrent()) {
                            activeComicChapter = revised
                            refreshComicSummaries(store)
                            Toast.makeText(context, "已更新本格分镜与对白，请复核后再绘制", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                canUndo = { cid -> comicBookStore?.canUndo(pid, cid) == true },
                canRedo = { cid -> comicBookStore?.canRedo(pid, cid) == true },
                loadSnapshots = { cid -> comicBookStore?.listSnapshots(pid, cid).orEmpty() },
                onUndo = {
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("撤销操作") {
                        val restored = withContext(Dispatchers.IO) { store.undoChapter(pid, current.id, current) }
                        if (restored != null) {
                            activeComicChapter = restored
                            refreshComicSummaries(store)
                            Toast.makeText(context, "已撤销上一步修改", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onRedo = {
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("重做操作") {
                        val restored = withContext(Dispatchers.IO) { store.redoChapter(pid, current.id, current) }
                        if (restored != null) {
                            activeComicChapter = restored
                            refreshComicSummaries(store)
                            Toast.makeText(context, "已重做恢复", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onConfirmReplacement = { expected, panelId ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    if (expected.projectId != pid || activeComicChapter?.id != expected.id) return@ComicStudioCallbacks
                    launchComicTask("确认替换图") {
                        activeComicChapter = withContext(Dispatchers.IO) {
                            store.confirmReplacement(expected, panelId)
                        }
                        refreshComicSummaries(store)
                        Toast.makeText(context, "已确认底图，可仅补检此格，无需重绘", Toast.LENGTH_LONG).show()
                    }
                },
                onRestoreSnapshot = { snapId ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("恢复快照") {
                        val restored = withContext(Dispatchers.IO) { store.restoreSnapshot(pid, current.id, snapId, current) }
                        if (restored != null) {
                            activeComicChapter = restored
                            refreshComicSummaries(store)
                            Toast.makeText(context, "已恢复至选中快照", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onRenderSelectedPanels = { selectedIds ->
                    val pipeline = comicGenerationPipeline ?: return@ComicStudioCallbacks
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("选格渲染", paid = true) { progress ->
                        val config = repository.resolveImageConfigForProject(pid)
                        val ctx = currentComicContext(current)
                        val vision = if (current.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
                        val gate = if (current.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
                        val subset = current.panels.filter { it.id in selectedIds }
                        require(subset.isNotEmpty() && subset.size == selectedIds.size) { "所选分格已变化，请重新选择" }
                        val estimate = withContext(Dispatchers.IO) { ComicGenerationPipeline.estimateChapterRenderAndRepairCostCny(
                            subset, repository.estimateImageCallCostCny(config),
                            current.enableQualityGate, vision?.first, vision?.second.orEmpty()
                        ) }
                        val updated = paidChapter(
                            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
                            "${config.modelName} · 《${current.title}》渲染勾选 ${selectedIds.size} 格",
                            estimate, current
                        ) {
                            val rendered = pipeline.renderChapterPanels(
                                projectId = pid,
                                chapterId = current.id,
                                expectedChapter = current,
                                characterPortraitMap = ctx.characterPortraitMap,
                                onProgress = { done, total, _ -> progress("已绘制 $done/$total 格…") },
                                sceneReferenceMap = ctx.sceneReferenceMap,
                                characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                                seed = current.seed,
                                qualityGate = gate,
                                qualityLlmProfile = vision?.first,
                                qualityApiKey = vision?.second.orEmpty(),
                                autoHealFailedPanels = current.enableQualityGate,
                                panelIds = selectedIds
                            )
                            if (rendered.panels.all { it.meetsQuality(gate, vision?.first) && !it.needsRedraw }) {
                                pipeline.composeAndExportChapter(pid, rendered.id, requireVision = vision != null, expectedChapter = rendered)
                            } else rendered
                        }
                        activeComicChapter = updated
                        refreshComicSummaries(store)
                        val done = withContext(Dispatchers.IO) {
                            updated.panels.count { it.id in selectedIds && !it.needsRedraw && it.meetsQuality(gate, vision?.first) }
                        }
                        val message = if (done == selectedIds.size) "已完成选定 $done 格绘制"
                            else "选定 ${selectedIds.size} 格，完成 $done 格，仍有 ${selectedIds.size - done} 格待处理"
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                },
                onSplitPanel = { panelId ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("拆格") {
                        val updated = withContext(Dispatchers.IO) { store.splitPanel(pid, current.id, panelId, current) }
                        if (updated != null) {
                            activeComicChapter = updated
                            refreshComicSummaries(store)
                            Toast.makeText(context, "已拆分为相邻两格", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onMergeAdjacentPanels = { firstId, secondId ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("合并分格") {
                        val updated = withContext(Dispatchers.IO) { store.mergeAdjacentPanels(pid, current.id, firstId, secondId, current) }
                        if (updated != null) {
                            activeComicChapter = updated
                            refreshComicSummaries(store)
                            Toast.makeText(context, "已合并两格内容", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onFixFidelityIssue = { issue ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    val novelText = current.sourceNovelText.ifBlank {
                        episodes.firstOrNull { it.projectId == pid && it.episodeNumber == (current.parentChapterNumber ?: current.chapterNumber) }
                            ?.let { it.sourceNovelText.ifBlank { it.synopsis } }.orEmpty()
                    }
                    launchComicTask("修复对白") {
                        val updated = withContext(Dispatchers.IO) {
                            store.repairFidelityIssue(pid, current.id, issue, novelSourceText = novelText, expectedChapter = current)
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            Toast.makeText(context, "已自动修复对白并更新覆盖率", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onRecheckFidelity = {
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    val novelText = current.sourceNovelText.ifBlank {
                        episodes.firstOrNull { it.projectId == pid && it.episodeNumber == (current.parentChapterNumber ?: current.chapterNumber) }
                            ?.let { it.sourceNovelText.ifBlank { it.synopsis } }.orEmpty()
                    }
                    launchComicTask("重算忠实度") {
                        val updated = withContext(Dispatchers.IO) {
                            store.recheckChapterFidelity(pid, current.id, novelText, expectedChapter = current)
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            Toast.makeText(context, "对白与原著对比已更新", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                loadComicBible = {
                    val store = comicBookStore ?: return@ComicStudioCallbacks null
                    ComicBibleStore(store.rootFilesDir).loadOrSeedFromAssets(pid, characters, scenes)
                },
                onSaveComicBible = { state ->
                    val store = checkNotNull(comicBookStore) { "漫画存储暂不可用" }
                    check(state.projectId == pid) { "视觉设定与当前项目不匹配" }
                    val saved = withContext(Dispatchers.IO) {
                        ComicCallBudget(repository, pid, ::isCurrent).verify()
                        ComicBibleStore(store.rootFilesDir).saveEditedBible(state)
                    }
                    if (!isCurrent()) throw CancellationException("漫画工程已切换")
                    Toast.makeText(context, "已保存角色与场景视觉圣经", Toast.LENGTH_SHORT).show()
                    saved
                },
                onPickAssetImage = { callback ->
                    pendingAssetPickCallback = callback
                    comicAssetPicker.launch("image/*")
                },
                onSubmitRegionInpaint = { panelId, maskPng, instruction, regionSummary ->
                    val pipeline = comicGenerationPipeline ?: return@ComicStudioCallbacks
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("局部涂抹重绘", paid = true) { progress ->
                        val expected = current.panels.single { it.id == panelId }
                        val config = repository.resolveImageConfigForProject(pid)
                        val ctx = currentComicContext(current)
                        val vision = if (current.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
                        val gate = if (current.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
                        val est = 2 * repository.estimateImageCallCostCny(config) +
                            ComicGenerationPipeline.estimateVisionCheckCny(expected, vision, expected.visualPrompt + instruction + regionSummary)
                        progress("正在局部精修第 ${panelId.takeLast(6)} 格…")
                        var regionReport: com.huangguo.drama.comic.ComicRegionEditReport? = null
                        val updated = try {
                            paidChapter(NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL,
                                "${config.modelName} · 局部重绘分格", est, current) {
                                pipeline.generatePanelRegionEdit(
                                    projectId = pid,
                                    chapterId = current.id,
                                    expectedChapter = current,
                                    panelId = panelId,
                                    editInstruction = instruction,
                                    maskPngFile = maskPng,
                                    maskCoverageDescription = regionSummary,
                                    characterPortraitMap = ctx.characterPortraitMap,
                                    sceneReferenceMap = ctx.sceneReferenceMap,
                                    characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                                    seed = null,
                                    qualityGate = gate,
                                    qualityLlmProfile = vision?.first,
                                    qualityApiKey = vision?.second.orEmpty(),
                                    onRegionEditResolved = { regionReport = it }
                                )
                            }
                        } finally {
                            runCatching { maskPng.delete() }
                        }
                        currentCoroutineContext()[ComicCallBudget]?.verify()
                        activeComicChapter = updated
                        refreshComicSummaries(store)
                        val result = updated.panels.single { it.id == panelId }
                        val succeeded = withContext(Dispatchers.IO) { result.isUsable() } &&
                            result.revision > expected.revision &&
                            result.imagePath.isNotBlank() &&
                            result.imagePath != expected.imagePath &&
                            result.failureReason.isBlank() &&
                            regionReport?.succeeded != false
                        check(succeeded) {
                            val reason = result.failureReason.ifBlank {
                                result.errorMessage.ifBlank {
                                    regionReport?.message?.takeIf { it.isNotBlank() } ?: "未生成新的局部重绘版本，原图已保留"
                                }
                            }
                            "局部重绘未成功：$reason"
                        }
                        val report = regionReport
                        val successNotice = if (report != null) {
                            val base = report.message.ifBlank {
                                when {
                                    report.fullFrameRefinement -> "未检测到有效涂抹选区，已按整图重绘"
                                    report.mode == com.huangguo.drama.comic.ComicRegionEditMode.MASK_NATIVE -> "蒙版原生编辑完成"
                                    else -> "参考重绘完成"
                                }
                            }
                            "$base（旧图已保留在历史记录）"
                        } else {
                            "局部重绘已完成（旧图已保留在历史记录）"
                        }
                        Toast.makeText(context, successNotice, Toast.LENGTH_LONG).show()
                    }
                },
                onGeneratePanelCandidates = { panelId, count ->
                    val pipeline = comicGenerationPipeline ?: return@ComicStudioCallbacks
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("多方案抽卡", paid = true) { progress ->
                        val expectedPanel = current.panels.single { it.id == panelId }
                        val oldCandidateIds = expectedPanel.candidates.map { it.id }.toSet()
                        val config = repository.resolveImageConfigForProject(pid)
                        val ctx = currentComicContext(current)
                        val vision = if (current.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
                        val gate = if (current.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
                        val est = count * (repository.estimateImageCallCostCny(config) +
                            ComicGenerationPipeline.estimateVisionCheckCny(expectedPanel, vision))
                        progress("正在绘制 ${count} 套候选方案…")
                        val updated = paidChapter(
                            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
                            "${config.modelName} · 抽卡 ${count} 张候选方案",
                            est, current
                        ) {
                            pipeline.generatePanelCandidates(
                                projectId = pid,
                                chapterId = current.id,
                                expectedChapter = current,
                                panelId = panelId,
                                candidateCount = count,
                                characterPortraitMap = ctx.characterPortraitMap,
                                sceneReferenceMap = ctx.sceneReferenceMap,
                                characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                                baseSeed = null,
                                qualityGate = gate,
                                qualityLlmProfile = vision?.first,
                                qualityApiKey = vision?.second.orEmpty()
                            )
                        }
                        currentCoroutineContext()[ComicCallBudget]?.verify()
                        activeComicChapter = updated
                        refreshComicSummaries(store)
                        val updatedPanel = updated.panels.single { it.id == panelId }
                        val fresh = updatedPanel.candidates.filter { it.id !in oldCandidateIds }
                        val succeeded = fresh.size == count && withContext(Dispatchers.IO) {
                            fresh.all { it.imagePath.isNotBlank() && ComicExporter.isDecodableImage(File(it.imagePath)) }
                        }
                        check(succeeded) {
                            "候选图未全部保存（期望 $count 张，实际 ${fresh.size} 张），请检查候选列表"
                        }
                        val visionScored = fresh.count {
                            it.qualityStatus == ComicQualityStatus.VISION_PASSED ||
                                it.qualityStatus == ComicQualityStatus.VISION_FAILED
                        }
                        val localOnly = fresh.count { it.qualityStatus == ComicQualityStatus.LOCAL_ONLY }
                        val errors = fresh.count { it.qualityStatus == ComicQualityStatus.VISION_ERROR }
                        val scoreNote = buildList {
                            if (visionScored > 0) add("视觉评分 $visionScored 张")
                            if (localOnly > 0) add("仅本地基础检查 $localOnly 张")
                            if (errors > 0) add("视觉检查异常，$errors 张未评分")
                            if (isEmpty()) add("未评分（未启用视觉检查）")
                        }.joinToString("，")
                        Toast.makeText(
                            context,
                            "已生成 ${fresh.size} 张候选图（$scoreNote），请在对比框挑选正式版本",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                },
                onSelectPanelCandidate = { panelId, candidateId ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("选定候选") {
                        val updated = withContext(Dispatchers.IO) {
                            store.selectPanelCandidate(pid, current.id, panelId, candidateId, current)
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            refreshComicSummaries(store)
                            Toast.makeText(context, "已将该方案设为正式成图", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onUpdateChapterAspect = { aspect, panelId ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("切换画幅") {
                        val updated = withContext(Dispatchers.IO) { store.updateChapterAspect(pid, current.id, aspect, panelId, current) }
                        if (updated != null) {
                            activeComicChapter = updated
                            Toast.makeText(context, "已切换画幅至 ${aspect.ratioLabel}", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onUpdatePageAdvancedLayout = { pageIdx, tpl, doubleSpread, borderless, bleedOut, weights, gutterScale, marginScale ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("调整高级版式") {
                        val updated = withContext(Dispatchers.IO) {
                            store.updatePageAdvancedLayout(
                                pid, current.id, pageIdx, tpl, doubleSpread, borderless, bleedOut,
                                weights, gutterScale, marginScale, current
                            )
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            Toast.makeText(context, "已更新第 ${pageIdx + 1} 页版式参数", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onApplyBubbleStyleToChapter = { bubble ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val current = activeComicChapter ?: return@ComicStudioCallbacks
                    launchComicTask("同步气泡样式") {
                        val updated = withContext(Dispatchers.IO) {
                            store.applyBubbleStyleToChapter(pid, current.id, bubble.fontScale, bubble.verticalTextOverride, bubble.type, current)
                        }
                        if (updated != null) {
                            activeComicChapter = updated
                            Toast.makeText(context, "已同步字号与竖排设定到全话同类气泡", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                loadAllProjectChapters = { comicBookStore?.archiveChapters(pid).orEmpty() },
                loadBookProductionPlan = { chs ->
                    val remembered = comicBookStore?.loadProductionSettings(pid) ?: ComicBookPlanner.rememberedProductionSettings(pid)
                    val costPerPanel = repository.estimateImageCallCostCny(comicImageConfig())
                    val plan = ComicBookPlanner.buildBookProductionPlan(
                        projectId = pid,
                        episodes = episodes,
                        existingChapters = chs,
                        costPerPanelCny = costPerPanel,
                        productionSettings = remembered,
                        maxBudgetCny = remembered?.maxBudgetCny ?: 0.0,
                        requireVision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) != null
                    )
                    ComicBookPlanner.rememberProductionSettings(pid, plan.productionSettings)
                    plan
                },
                loadProjectQualityReport = { chs ->
                    ComicBookPlanner.buildProjectQualityReport(pid, chs, comicRequiresVision)
                },
                onDeleteChaptersRecoverably = { targetIds, expectedChapters ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    launchComicTask("批量删除漫画话次") {
                        val protectedPaths = repository.comicDeletionProtectedPaths()
                        val result = withContext(Dispatchers.IO) {
                            store.deleteChaptersRecoverably(pid, targetIds, protectedPaths, expectedChapters)
                        }
                        comicBatchDeleteResult = result
                        val activeId = activeComicChapter?.id
                        if (activeId != null && activeId in result.succeededIds) activeComicChapter = null
                        reloadComicChapters(activeComicChapter?.id)
                        val msg = if (result.failures.isEmpty()) {
                            "已将 ${result.successCount} 话移入回收站，可随时恢复"
                        } else {
                            "已移入回收站 ${result.successCount} 话，${result.failureCount} 话未删除"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                },
                loadRecoverableDeleteBatches = { comicBookStore?.listRecoverableBatches(pid).orEmpty() },
                onRestoreDeletedChapters = { batchId ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    launchComicTask("恢复回收站漫画话次") {
                        val result = withContext(Dispatchers.IO) { store.restoreDeletedChapters(pid, batchId) }
                        comicBatchRestoreResult = result
                        reloadComicChapters(activeComicChapter?.id)
                        val msg = if (result.failures.isEmpty()) {
                            "已恢复 ${result.restoredCount} 话"
                        } else {
                            "已恢复 ${result.restoredCount} 话，${result.failureCount} 话失败"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                },
                batchDeleteResult = comicBatchDeleteResult,
                onClearBatchDeleteResult = { comicBatchDeleteResult = null },
                batchRestoreResult = comicBatchRestoreResult,
                onClearBatchRestoreResult = { comicBatchRestoreResult = null },
                onBranchEdition = { original ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    launchComicTask("创建漫画分支稿") {
                        check(original.projectId == pid) { "漫画项目已切换" }
                        val branch = withContext(Dispatchers.IO) { store.branchEdition(original) }
                        reloadComicChapters(branch.id)
                        Toast.makeText(context, "已复制分支稿，可单独编辑", Toast.LENGTH_SHORT).show()
                    }
                },
                onSetPrimaryEdition = { chapterId, expectedChapter ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    launchComicTask("设置主版本") {
                        val updated = withContext(Dispatchers.IO) {
                            store.setPrimaryEdition(pid, chapterId, expectedChapter = expectedChapter)
                        }
                        if (activeComicChapter?.id == chapterId && updated != null) activeComicChapter = updated
                        reloadComicChapters(activeComicChapter?.id)
                        Toast.makeText(context, "已更新主版本标记", Toast.LENGTH_SHORT).show()
                    }
                },
                onUpdateEditionLabel = { chapterId, label, expectedChapter ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    launchComicTask("修改版本名称") {
                        val updated = withContext(Dispatchers.IO) {
                            store.updateEditionLabel(pid, chapterId, label, expectedChapter = expectedChapter)
                        }
                        if (activeComicChapter?.id == chapterId && updated != null) activeComicChapter = updated
                        reloadComicChapters(activeComicChapter?.id)
                        Toast.makeText(context, "已保存版本名称", Toast.LENGTH_SHORT).show()
                    }
                },
                onNormalizePrimaryEditions = {
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    launchComicTask("整理唯一主版本") {
                        val changed = withContext(Dispatchers.IO) { store.normalizePrimaryEditions(pid) }
                        reloadComicChapters(activeComicChapter?.id)
                        Toast.makeText(
                            context,
                            if (changed > 0) "已整理 $changed 个版本的主稿标记" else "各版本组主稿标记已唯一",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onStartPlannedBatch = { chapterNumbers, runInBg, confirmed ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    comicScope.launch {
                        val (settings, inputs) = runCatchingCancellable {
                            withContext(Dispatchers.IO) {
                                val existing = store.archiveChapters(pid)
                                val options = store.loadProductionSettings(pid) ?: ComicBookPlanner.rememberedProductionSettings(pid)
                                    ?: ComicBookPlanner.buildBookProductionPlan(pid, episodes, existing, comicImagePrice).productionSettings
                                val price = repository.estimateImageCallCostCny(comicImageConfig())
                                val selectedEpisodes = episodes.filter { it.episodeNumber in chapterNumbers }
                                val requireVision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) != null
                                val latest = ComicBookPlanner.buildBookProductionPlan(pid, selectedEpisodes, existing, price,
                                    productionSettings = options, requireVision = requireVision)
                                check(confirmed.projectId == pid && confirmed.productionSettings == options &&
                                    latest.items == confirmed.items.filter { it.episodeNumber in chapterNumbers }) {
                                    "制作设置、费用或稿件已变化，请重新打开制作计划核对"
                                }
                                options to ComicBookPlanner.buildPendingBatchInputs(pid, selectedEpisodes, existing, chapterNumbers,
                                    options, requireVision = requireVision)
                            }
                        }.getOrElse {
                            Toast.makeText(context, "无法读取制作计划：${it.message}", Toast.LENGTH_LONG).show()
                            return@launch
                        }
                        if (inputs.isEmpty()) {
                            Toast.makeText(context, "所选章节没有待生成的子话", Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        val meta = ComicBatchJobMetadata(
                            projectId = pid,
                            projectTitle = activeProject?.title.orEmpty(),
                            format = settings.format,
                            artStyle = settings.artStyle,
                            readingDirection = settings.readingDirection,
                            targetPanelCount = settings.targetPanelCount,
                            enableQualityGate = settings.enableQualityGate,
                            selectedCharacterNames = settings.selectedCharacterNames,
                            maxBudgetCny = settings.maxBudgetCny,
                            draftOnly = settings.draftOnly,
                            seed = settings.seed,
                            aspectOverride = settings.aspectOverride,
                            chapters = inputs
                        )
                        if (runInBg) enqueueBackgroundComicBatch(meta) else launchForegroundComicBatch(meta)
                    }
                },
                onRetryAllBookFailedPanels = { confirmed, quoted ->
                    val pipeline = comicGenerationPipeline ?: return@ComicStudioCallbacks
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    launchComicTask("重试全书实际失败分格", paid = true) { progress ->
                        val (all, plan) = withContext(Dispatchers.IO) {
                            val current = store.archiveChapters(pid)
                            current to buildComicBookRetryPlan(current, comicRequiresVision)
                        }
                        check(plan.versions == confirmed.versions && plan.failedItems == confirmed.failedItems) {
                            "失败分格或稿件已变化，请重新核对费用"
                        }
                        val skippedByCategory = plan.items
                            .filter { it.category != ComicRetryCategory.FAILED }
                            .groupingBy { it.category }
                            .eachCount()
                        val skippedPanels = plan.items.count { it.category != ComicRetryCategory.FAILED }
                        val failedItems = plan.failedItems
                        if (failedItems.isEmpty()) {
                            val skippedCategories = plan.items.groupingBy { it.category }.eachCount()
                            comicBookRetryReport = ComicBookRetryReport(
                                attemptedPanels = 0,
                                succeededPanels = 0,
                                failedPanels = 0,
                                skippedPanels = plan.items.size,
                                skippedByCategory = skippedCategories,
                                failureMessages = if (plan.items.isNotEmpty()) {
                                    listOf("没有实际失败分格；待审/未选/待重绘分格已跳过")
                                } else emptyList(),
                                remainingFailedPanels = 0
                            )
                            Toast.makeText(context, "当前没有实际失败的分格可重试", Toast.LENGTH_LONG).show()
                            return@launchComicTask
                        }
                        val targetsByChapter = plan.defaultTargetPanelIdsByChapter()
                        val targetChapters = all
                            .filter { ch -> targetsByChapter[ch.id]?.isNotEmpty() == true }
                            .sortedWith(comicReadingOrder)
                        val config = repository.resolveImageConfigForProject(pid)
                        val imageCost = repository.estimateImageCallCostCny(config)
                        val estimates = retryEstimates(plan, all, imageCost)
                        check(estimates.values.sum() == quoted) { "模型计价已变化，请重新核对费用" }
                        val succeededIds = mutableListOf<String>()
                        val failedIds = mutableListOf<String>()
                        val failureMessages = mutableListOf<String>()
                        for (ch in targetChapters) {
                            val targetIds = targetsByChapter[ch.id].orEmpty()
                            if (targetIds.isEmpty()) continue
                            val ctx = currentComicContext(ch)
                            val vision = if (ch.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
                            val gate = if (ch.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
                            val est = estimates.getValue(ch.id)
                            suspend fun isPanelFixed(panel: ComicPanel?): Boolean = withContext(Dispatchers.IO) {
                                panel != null && panel.status == ComicPanelStatus.READY && !panel.needsRedraw &&
                                    panel.failureReason.isBlank() && panel.meetsQuality(gate, vision?.first)
                            }
                            try {
                                val rendered = paidChapter(
                                    NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
                                    "重试第 ${ch.chapterNumber} 话实际失败分格（${targetIds.size}格）",
                                    est,
                                    ch
                                ) {
                                    check(repository.resolveImageConfigForProject(pid) == config) { "绘图模型已变化，请重新核对费用" }
                                    progress("正在重试第 ${ch.chapterNumber} 话 ${targetIds.size} 格实际失败分格…")
                                    pipeline.renderChapterPanels(
                                        projectId = pid,
                                        chapterId = ch.id,
                                        expectedChapter = ch,
                                        characterPortraitMap = ctx.characterPortraitMap,
                                        sceneReferenceMap = ctx.sceneReferenceMap,
                                        characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                                        seed = ch.seed,
                                        qualityGate = gate,
                                        qualityLlmProfile = vision?.first,
                                        qualityApiKey = vision?.second.orEmpty(),
                                        autoHealFailedPanels = ch.enableQualityGate,
                                        panelIds = targetIds
                                    )
                                }
                                val panelById = rendered.panels.associateBy { it.id }
                                targetIds.forEach { panelId ->
                                    val panel = panelById[panelId]
                                    if (isPanelFixed(panel)) {
                                        succeededIds += panelId
                                    } else {
                                        failedIds += panelId
                                        val reason = panel?.failureReason?.takeIf { it.isNotBlank() }
                                            ?: panel?.errorMessage?.takeIf { it.isNotBlank() }
                                            ?: "重试后仍未生成可用成图"
                                        failureMessages += "第 ${ch.chapterNumber} 话第 ${(panel?.panelIndex ?: 0) + 1} 格：$reason"
                                    }
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Exception) {
                                err.rethrowComicStop()
                                val latestById = try {
                                    withContext(Dispatchers.IO) { store.loadChapter(pid, ch.id) }
                                        ?.panels?.associateBy { it.id }.orEmpty()
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                    emptyMap()
                                }
                                targetIds.forEach { panelId ->
                                    val panel = latestById[panelId]
                                    if (isPanelFixed(panel)) {
                                        succeededIds += panelId
                                    } else {
                                        failedIds += panelId
                                        val panelNo = (panel?.panelIndex
                                            ?: ch.panels.firstOrNull { it.id == panelId }?.panelIndex)?.let { it + 1 }
                                        failureMessages += "第 ${ch.chapterNumber} 话《${ch.title}》" +
                                            (panelNo?.let { "第 $it 格" } ?: panelId) +
                                            "：${err.message ?: "重试失败"}"
                                    }
                                }
                            }
                        }
                        val remainingFailed = withContext(Dispatchers.IO) {
                            buildComicBookRetryPlan(store.archiveChapters(pid)).count(ComicRetryCategory.FAILED)
                        }
                        val report = ComicBookRetryReport(
                            attemptedPanels = failedItems.size,
                            succeededPanels = succeededIds.size,
                            failedPanels = failedIds.size,
                            skippedPanels = skippedPanels,
                            skippedByCategory = skippedByCategory,
                            failureMessages = failureMessages,
                            succeededPanelIds = succeededIds,
                            failedPanelIds = failedIds,
                            remainingFailedPanels = remainingFailed
                        )
                        comicBookRetryReport = report
                        reloadComicChapters(activeComicChapter?.id)
                        Toast.makeText(context, "重试完成：${report.summaryText()}", Toast.LENGTH_LONG).show()
                    }
                },
                estimateBookRetryCostCny = estimate@{ plan ->
                    val store = comicBookStore ?: return@estimate null
                    withContext(Dispatchers.IO) {
                        val config = comicImageConfig()
                        retryEstimates(plan, store.archiveChapters(pid), repository.estimateImageCallCostCny(config)).values.sum()
                    }
                },
                bookRetryReport = comicBookRetryReport,
                onClearBookRetryReport = { comicBookRetryReport = null },
                requireVisionForPublication = { comicRequiresVision },
                onExportPublishBundle = { expected, action, config ->
                    val store = comicBookStore ?: return@ComicStudioCallbacks
                    val pipeline = comicGenerationPipeline ?: return@ComicStudioCallbacks
                    if (!ComicPublishManifest.isSafeProjectId(pid)) {
                        Toast.makeText(context, "工程 ID 含有不支持的文件名字符，无法导出", Toast.LENGTH_LONG).show()
                        return@ComicStudioCallbacks
                    }
                    fun startBundleExport() {
                        launchComicTask("发行打包导出") { progress ->
                            val requireVision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) != null
                            val chapters = withContext(Dispatchers.IO) {
                                val current = expected.reload(store, pid)
                                if (action != ComicPublishBundleAction.EDITABLE_PROJECT_BUNDLE) {
                                    ComicPublishPreflightChecker.requireReady(
                                        current, config.allowOldImages, requireVision,
                                        customCoverPath = config.customCoverPath
                                    )
                                }
                                current
                            }
                            if (chapters.isEmpty()) return@launchComicTask
                            val exportDir = File(context.filesDir, "agent_comics/$pid/exports_center").apply { mkdirs() }
                            val safeName = ComicPublishManifest.sanitizeZipFileName(
                                config.seriesTitle.ifBlank { activeProject?.title ?: "comic" },
                                "comic"
                            ).take(60)
                            if (action == ComicPublishBundleAction.STANDARD_PDF_CBZ) {
                                progress("正在合成标准合集 PDF / CBZ…")
                                val result = withContext(Dispatchers.IO) {
                                    pipeline.composeOmnibusExport(
                                        projectId = pid,
                                        chapterIds = chapters.map { it.id },
                                        omnibusTitle = config.seriesTitle.ifBlank { activeProject?.title.orEmpty() },
                                        exportPdf = true,
                                        exportCbz = true,
                                        includeCoverAndToc = true,
                                        authorWatermark = config.authorName,
                                        publishConfig = config,
                                        requireVision = requireVision,
                                        expectedChapters = chapters,
                                        allPrimaries = expected.allPrimaries
                                    )
                                }
                                omnibusFiles = listOf(result.exportedPdfPath, result.exportedCbzPath)
                                    .filter { it.isNotBlank() }.map(::File)
                                check(omnibusFiles.isNotEmpty() && omnibusFiles.all(ComicShareHelper::isSafeExportFile)) {
                                    "标准合集导出校验失败，请重新导出"
                                }
                                Toast.makeText(context, "标准发行包已合成，可在合集交付栏查看或分享", Toast.LENGTH_LONG).show()
                            } else {
                                val renderer = ComicPageRenderer()
                                progress("正在打包 ${action.label}…")
                                val outZip = File(exportDir, "${safeName}_${action.name.lowercase()}_${System.currentTimeMillis()}.zip")
                                withContext(Dispatchers.IO) {
                                    when (action) {
                                        ComicPublishBundleAction.UNLETTERED_RAW_ZIP ->
                                            ComicPublishExporter.exportUnletteredZip(chapters, renderer, outZip, config)
                                        ComicPublishBundleAction.LAYERED_EXPORT_ZIP ->
                                            ComicPublishExporter.exportLayeredZip(chapters, renderer, outZip, config)
                                        ComicPublishBundleAction.RENAMED_FLAT_ZIP ->
                                            ComicPublishExporter.exportPlatformRenamedPanelsZip(chapters, renderer, outZip, config)
                                        ComicPublishBundleAction.EDITABLE_PROJECT_BUNDLE ->
                                            ComicPublishExporter.exportEditableProjectBundle(
                                                pid, store,
                                                File(exportDir, "${safeName}_${System.currentTimeMillis()}.hgcomic.zip")
                                            )
                                        ComicPublishBundleAction.STANDARD_PDF_CBZ -> outZip
                                    }
                                }.let { producedFile ->
                                    val dlName = producedFile.name
                                    val saved = withContext(Dispatchers.IO) {
                                        val ctx = coroutineContext
                                        try {
                                            if (action != ComicPublishBundleAction.EDITABLE_PROJECT_BUNDLE) {
                                                expected.reload(store, pid)
                                            }
                                            check(ComicShareHelper.isSafeExportFile(producedFile)) { "导出产物校验失败，请重新导出" }
                                        } catch (t: Throwable) {
                                            producedFile.delete()
                                            ComicPublishManifest.manifestFileFor(producedFile).delete()
                                            throw t
                                        }
                                        ComicShareHelper.saveDocumentToDownloads(context, producedFile, displayName = dlName) {
                                            ctx.ensureActive()
                                        }
                                    }
                                    val msg = formatComicDocumentDelivery(action.label, producedFile, saved)
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                    if (action == ComicPublishBundleAction.STANDARD_PDF_CBZ) {
                        startBundleExport()
                    } else {
                        runWithLegacyStoragePermission { startBundleExport() }
                    }
                }
            ),
            onComicPublicationSettings = { expected, author, cover ->
                launchComicTask("保存出版设置") {
                    activeComicChapter = withContext(Dispatchers.IO) {
                        checkNotNull(comicBookStore?.updatePublicationSettings(pid, expected.id, author, cover, expected))
                    }
                    Toast.makeText(context, "已保存，重新导出即可应用封面与署名", Toast.LENGTH_SHORT).show()
                }
            },
            onInsertComicPanel = { expected, panel, index ->
                launchComicTask("插入分格") {
                    activeComicChapter = withContext(Dispatchers.IO) {
                        checkNotNull(comicBookStore?.addPanel(pid, expected.id, panel, index, expected))
                    }
                    Toast.makeText(context, "已插入待绘制分格，可编辑气泡并单独生成图片", Toast.LENGTH_LONG).show()
                }
            },
            onRestoreComicPanelImage = { expected, panelId, path ->
                launchComicTask("恢复历史成图") {
                    activeComicChapter = withContext(Dispatchers.IO) {
                        checkNotNull(comicBookStore?.revertPanelRevision(pid, expected.id, panelId, path, expected)) {
                            "历史成图不存在或已损坏"
                        }
                    }
                    Toast.makeText(context, "已恢复历史底图，请重新质检后导出", Toast.LENGTH_LONG).show()
                }
            },
            onExportComicOmnibus = { ids, title, pdf, cbz, includeCoverAndToc ->
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                launchComicTask("导出漫画合集") { progress ->
                    progress("正在按所选顺序装订 ${ids.size} 话…")
                    val authorWatermark = activeComicChapter?.authorName?.trim().orEmpty()
                    val (files, messages) = withContext(Dispatchers.IO) {
                        val result = pipeline.composeOmnibusExport(
                            projectId = pid,
                            chapterIds = ids,
                            omnibusTitle = title,
                            exportPdf = pdf,
                            exportCbz = cbz,
                            includeCoverAndToc = includeCoverAndToc,
                            authorWatermark = authorWatermark,
                            requireVision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) != null
                        )
                        val documents = listOf("PDF" to result.exportedPdfPath, "CBZ" to result.exportedCbzPath)
                            .filter { it.second.isNotBlank() }
                        val saved = documents
                            .map { (format, path) ->
                                val file = File(path)
                                val name = ComicShareHelper.buildComicExportFileName(title, 1, "合集", file.extension)
                                val ctx = coroutineContext
                                formatComicDocumentDelivery(format, file,
                                    ComicShareHelper.saveDocumentToDownloads(context, file, displayName = name) {
                                        ctx.ensureActive()
                                    })
                            }
                        documents.map { File(it.second) } to saved
                    }
                    currentCoroutineContext()[ComicCallBudget]?.verify()
                    omnibusFiles = files
                    Toast.makeText(context, messages.joinToString("\n"), Toast.LENGTH_LONG).show()
                }
            },
            onExportComic = { requestedChapterId, exportPdf, exportCbz ->
                val pipeline = comicGenerationPipeline ?: return@AgentDirectorScreen
                runWithLegacyStoragePermission {
                    launchComicTask("导出漫画") {
                        val target = loadExact(requestedChapterId ?: checkNotNull(activeComicChapter).id)
                        val exported = withContext(Dispatchers.IO) {
                            pipeline.composeAndExportChapter(pid, target.id, exportPdf = exportPdf, exportCbz = exportCbz,
                                requireVision = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) != null,
                                expectedChapter = target)
                        }
                        check(exported.exportedVersion == exported.contentVersion && exported.exportPaths().isNotEmpty()) { "漫画成品无效" }
                        check(!exportPdf || exported.exportedPdfPath.isNotBlank()) { "未生成 PDF" }
                        check(!exportCbz || exported.exportedCbzPath.isNotBlank()) { "未生成 CBZ" }
                        val projectTitle = activeProject?.title?.ifBlank { exported.title } ?: exported.title
                        val chapterTag = ComicShareHelper.buildChapterExportTag(exported)
                        val deliveryMsg = withContext(Dispatchers.IO) {
                            val ctx = coroutineContext
                            when {
                                exportPdf && exported.exportedPdfPath.isNotBlank() -> {
                                    val pdfFile = File(exported.exportedPdfPath)
                                    val displayName = ComicShareHelper.buildComicExportFileName(
                                        projectTitle = projectTitle,
                                        chapterNumber = exported.chapterNumber,
                                        suffix = "漫画书",
                                        extension = "pdf",
                                        chapterTagOverride = chapterTag
                                    )
                                    val saved = ComicShareHelper.saveDocumentToDownloads(
                                        context = context,
                                        docFile = pdfFile,
                                        displayName = displayName,
                                        checkActive = { ctx.ensureActive() }
                                    )
                                    formatComicDocumentDelivery("PDF", pdfFile, saved)
                                }
                                exportCbz && exported.exportedCbzPath.isNotBlank() -> {
                                    val cbzFile = File(exported.exportedCbzPath)
                                    val displayName = ComicShareHelper.buildComicExportFileName(
                                        projectTitle = projectTitle,
                                        chapterNumber = exported.chapterNumber,
                                        suffix = "漫画包",
                                        extension = "cbz",
                                        chapterTagOverride = chapterTag
                                    )
                                    val saved = ComicShareHelper.saveDocumentToDownloads(
                                        context = context,
                                        docFile = cbzFile,
                                        displayName = displayName,
                                        checkActive = { ctx.ensureActive() }
                                    )
                                    formatComicDocumentDelivery("CBZ 漫画包", cbzFile, saved)
                                }
                                else -> {
                                    val imagePaths = exported.renderedImagePaths()
                                    var savedCount = 0
                                    val savedTargets = mutableListOf<String>()
                                    var lastError = ""
                                    imagePaths.forEachIndexed { idx, path ->
                                        ctx.ensureActive()
                                        val imgFile = File(path)
                                        if (ComicShareHelper.isSafeExportFile(imgFile)) {
                                            val displayName = ComicShareHelper.buildComicExportFileName(
                                                projectTitle = projectTitle,
                                                chapterNumber = exported.chapterNumber,
                                                suffix = String.format(java.util.Locale.ROOT, "P%02d", idx + 1),
                                                extension = "png",
                                                chapterTagOverride = chapterTag
                                            )
                                            val result = ComicShareHelper.saveImageToGallery(
                                                context, imgFile, displayName = displayName,
                                                checkActive = { ctx.ensureActive() }
                                            )
                                            val targetUri = result.getOrNull()
                                            if (targetUri != null) {
                                                savedCount++
                                                savedTargets += targetUri
                                            } else {
                                                lastError = result.exceptionOrNull()?.message.orEmpty()
                                            }
                                        }
                                    }
                                    when {
                                        savedCount == imagePaths.size && savedCount > 0 && savedTargets.all { it.startsWith("content://") } ->
                                            "已保存 $savedCount 张高清漫画图到系统相册 Pictures/HuangguoComic"
                                        savedCount == imagePaths.size && savedCount > 0 -> {
                                            val dir = File(savedTargets.first()).parent ?: savedTargets.first()
                                            "已保存 $savedCount 张高清漫画图到 $dir"
                                        }
                                        savedCount > 0 ->
                                            "应用内已合成 ${imagePaths.size} 张，已保存 $savedCount 张"
                                        else ->
                                            "应用内已合成 ${imagePaths.size} 张，未保存到系统相册" +
                                                if (lastError.isNotBlank()) "（$lastError）" else ""
                                    }
                                }
                            }
                        }
                        currentCoroutineContext()[ComicCallBudget]?.verify()
                        activeComicChapter = exported
                        Toast.makeText(context, deliveryMsg, Toast.LENGTH_LONG).show()
                    }
                }
            },
            skills = skillItems,
            onSaveSkill = { item ->
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        store.saveSkill(
                            name = item.name,
                            title = item.title,
                            description = item.description,
                            body = item.body,
                            enabled = item.enabled
                        )
                    }
                    res.onSuccess {
                        reloadSkills()
                        Toast.makeText(context, "已保存技能：${item.title.ifBlank { item.name }}", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, "保存技能失败：${err.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onToggleSkillEnabled = { name, enabled ->
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val res = withContext(Dispatchers.IO) { store.setSkillEnabled(name, enabled) }
                    res.onSuccess { reloadSkills() }
                        .onFailure { err ->
                            Toast.makeText(context, "切换技能失败：${err.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                        }
                }
            },
            onDeleteSkill = { name ->
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val res = withContext(Dispatchers.IO) { store.deleteSkill(name) }
                    res.onSuccess {
                        reloadSkills()
                        Toast.makeText(context, "已删除技能：$name", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "删除失败", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onResetBuiltInSkill = { name ->
                val store = skillStore ?: return@AgentDirectorScreen
                scope.launch {
                    val res = withContext(Dispatchers.IO) { store.resetBuiltInSkill(name) }
                    res.onSuccess {
                        reloadSkills()
                        Toast.makeText(context, "已恢复默认技能：$name", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "恢复失败", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onCompactContext = {
                scope.launch {
                    val compacted = agentCore.compactContextNow()
                    Toast.makeText(
                        context,
                        if (compacted) "已压缩历史上下文，节省 Token" else "当前上下文较精简，无需压缩",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}

internal suspend fun <T> withVideoExportSource(
    context: Context,
    rawPath: String,
    export: suspend (File, String) -> T
): T = withContext(Dispatchers.IO) {
    val path = rawPath.trim()
    val uri = Uri.parse(path).normalizeScheme()
    if (uri.scheme == "content") {
        val name = resolveUriDisplayName(context, uri).substringBeforeLast('.').take(100).ifBlank { "HuangguoDrama" }
        val temp = File.createTempFile("agent_video_", ".mp4", context.cacheDir)
        try {
            val available = (context.cacheDir.usableSpace - 32L * 1024 * 1024).coerceAtLeast(0)
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { copyBounded(input, it, available) }
            } ?: error("无法读取成片视频")
            export(temp, name)
        } finally {
            temp.delete()
        }
    } else {
        val file = when (uri.scheme) {
            null -> File(path)
            "file" -> File(requireNotNull(uri.path))
            else -> error("不支持的视频地址")
        }
        require(file.isFile && file.length() > 0) { "成片文件不存在或为空" }
        export(file, file.nameWithoutExtension.ifBlank { "HuangguoDrama" })
    }
}

@Composable
internal fun AgentModelRoutingRoute(
    modelSlotStore: AgentModelSlotStore,
    agentClient: NovelAgentClient?,
    onBack: () -> Unit
) {
    val registry by modelSlotStore.registryState.collectAsState()
    val aliases by modelSlotStore.configuredKeyAliasesState.collectAsState()
    AgentModelSettingsScreen(
        registryState = registry,
        configuredKeyAliases = aliases,
        onBack = onBack,
        onSaveProfile = { profile, apiKey ->
            runCatchingCancellable { modelSlotStore.upsertProfile(profile, apiKey); Unit }
        },
        onDeleteProfile = { profileId ->
            runCatchingCancellable { modelSlotStore.deleteProfile(profileId); Unit }
        },
        onAssignSlot = { slot, profileId ->
            runCatchingCancellable { modelSlotStore.assignSlot(slot, profileId); Unit }
        },
        onProbeProvider = agentClient?.let { client ->
            { providerKind, baseUrl, rawKey, fallbackAlias ->
                withContext(Dispatchers.IO) {
                    val effectiveKey = rawKey?.trim()?.takeIf { it.isNotBlank() }
                        ?: fallbackAlias?.trim()?.takeIf { alias ->
                            alias.isNotBlank() && modelSlotStore.registryState.value.profiles.any {
                                it.apiKeyAlias == alias && it.sameConnection(providerKind, baseUrl)
                            }
                        }?.let { modelSlotStore.getApiKey(it) }
                        ?: ""
                    client.probeProviderModels(
                        providerKind = providerKind,
                        baseUrl = baseUrl,
                        apiKey = effectiveKey
                    )
                }
            }
        },
    )
}
