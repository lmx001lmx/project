package com.huangguo.drama.ui.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentSkillStore
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.agent.ComicStyleExtractionDraft
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBatchDeleteResult
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.comic.ComicBatchRestoreResult
import com.huangguo.drama.comic.ComicBookRetryPlan
import com.huangguo.drama.comic.ComicBookRetryReport
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicCreationContextMaps
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicImportConflictPolicy
import com.huangguo.drama.comic.ComicIncompleteBatch
import com.huangguo.drama.comic.ComicShareHelper
import com.huangguo.drama.copyBounded
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.media.StorageSpaceGuard
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.comic.ComicPublicationExportState
import com.huangguo.drama.ui.comic.ComicReadingProgressWriter
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.WorkerCheckpointStore
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 导演路由中漫画工作流的运行时上下文。
 * 每次重组重新构建轻量 Facade，状态本身仍保存在按 (pid, sessionId) 记忆的 [AgentComicRouteState] 中。
 */
internal class AgentComicRuntime(
    val context: Context,
    val repository: DramaRepository,
    val agentCore: NovelAgentCore,
    val modelSlotStore: AgentModelSlotStore,
    val skillStore: AgentSkillStore?,
    val agentClient: NovelAgentClient?,
    val comicBookStore: ComicBookStore?,
    val comicGenerationPipeline: ComicGenerationPipeline?,
    val pid: String,
    val resolvedProjectId: String,
    val activeProjectId: String,
    val activeProject: DramaProject?,
    val sessionId: String,
    val sessionEpoch: Long,
    val episodes: List<Episode>,
    val characters: List<CharacterAsset>,
    val scenes: List<SceneAsset>,
    val comicRequiresVision: Boolean,
    val comicImagePrice: Double,
    val scope: CoroutineScope,
    val comicScope: CoroutineScope,
    val state: AgentComicRouteState,
    val legacyStorageState: AgentLegacyStorageState,
    val tasks: MutableMap<String, ComicUiTask>,
    val batchCoordinators: MutableMap<String, ComicBatchCoordinator>,
    private val latestProjectProvider: () -> String
) {
    var launchLegacyStoragePermission: (String) -> Unit = {}
    var launchBundlePicker: (Array<String>) -> Unit = {}
    var launchGalleryPicker: (String) -> Unit = {}
    var launchAssetPicker: (String) -> Unit = {}

    var comicChapters: List<ComicChapterSummary>
        get() = state.comicChapters
        set(value) { state.comicChapters = value }
    var activeComicChapter: ComicChapter?
        get() = state.activeComicChapter
        set(value) { state.activeComicChapter = value }
    var comicBatchDeleteResult: ComicBatchDeleteResult?
        get() = state.comicBatchDeleteResult
        set(value) { state.comicBatchDeleteResult = value }
    var comicBatchRestoreResult: ComicBatchRestoreResult?
        get() = state.comicBatchRestoreResult
        set(value) { state.comicBatchRestoreResult = value }
    var comicBookRetryReport: ComicBookRetryReport?
        get() = state.comicBookRetryReport
        set(value) { state.comicBookRetryReport = value }
    val progressWriter: ComicReadingProgressWriter
        get() = state.progressWriter
    var comicStatusMessage: String
        get() = state.comicStatusMessage
        set(value) { state.comicStatusMessage = value }
    var comicReloadJob: Job?
        get() = state.comicReloadJob
        set(value) { state.comicReloadJob = value }
    var shareChapter: ComicChapter?
        get() = state.shareChapter
        set(value) { state.shareChapter = value }
    var omnibusFiles: List<File>
        get() = state.omnibusFiles
        set(value) { state.omnibusFiles = value }
    var incompleteComicBatches: List<ComicIncompleteBatch>
        get() = state.incompleteComicBatches
        set(value) { state.incompleteComicBatches = value }
    var pendingImageReplaceTarget: Triple<ComicChapter, String, Long>?
        get() = state.pendingImageReplaceTarget
        set(value) { state.pendingImageReplaceTarget = value }
    var pendingAssetPickCallback: ((String) -> Unit)?
        get() = state.pendingAssetPickCallback
        set(value) { state.pendingAssetPickCallback = value }
    var pickingBundle: Boolean
        get() = state.pickingBundle
        set(value) { state.pickingBundle = value }
    var pendingBundlePolicy: ComicImportConflictPolicy
        get() = state.pendingBundlePolicy
        set(value) { state.pendingBundlePolicy = value }
    var pendingBundleResult: ((Result<Int>) -> Unit)?
        get() = state.pendingBundleResult
        set(value) { state.pendingBundleResult = value }
    var pendingLegacyStorageAction: (() -> Unit)?
        get() = legacyStorageState.pendingAction
        set(value) { legacyStorageState.pendingAction = value }

    val isComicBusy: Boolean
        get() = tasks[pid] != null

    fun runWithLegacyStoragePermission(action: () -> Unit) {
        if (ComicShareHelper.hasLegacyPublicStoragePermission(context)) {
            action()
        } else {
            pendingLegacyStorageAction = action
            launchLegacyStoragePermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    fun isCurrent() = agentCore.currentSessionEpoch == sessionEpoch &&
        latestProjectProvider() == resolvedProjectId &&
        agentCore.sessionState.value.let {
            it.sessionId == sessionId && it.projectId == resolvedProjectId
        }

    fun reloadIncompleteComicBatches() {
        state.incompleteBatchesReloadJob?.cancel()
        state.incompleteBatchesReloadJob = comicScope.launch {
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
                store.listChapterSummaries(pid, comicRequiresVision)
            }
        }.getOrElse { err ->
            if (isCurrent()) comicStatusMessage = "刷新漫画列表失败：${err.message.orEmpty()}"
            return
        }
        if (isCurrent()) comicChapters = summaries
    }

    fun reloadComicChapters(preferredChapterId: String? = null) {
        if (pid.isBlank() || pid != resolvedProjectId || pid != activeProjectId) {
            comicChapters = emptyList()
            activeComicChapter = null
            return
        }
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
            val avail = StorageSpaceGuard.getAvailableBytes(context.cacheDir) - 8L * 1024L * 1024L
            require(avail > 0L) { "缓存空间不足，请清理后再选择图片" }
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
            val tmpPng = File(targetPng.parentFile ?: context.cacheDir, "${targetPng.name}.${UUID.randomUUID()}.tmp")
            try {
                FileOutputStream(tmpPng).use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "图片编码失败" }
                    out.flush()
                    out.fd.sync()
                }
                com.huangguo.drama.media.moveFileAtomically(tmpPng, targetPng)
                true
            } catch (err: Exception) {
                tmpPng.delete()
                throw err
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

    fun launchComicTask(
        type: String,
        paid: Boolean = false,
        publication: Boolean = false,
        onFinally: () -> Unit = {},
        action: suspend (progress: (String) -> Unit) -> Unit
    ) {
        if (tasks[pid] != null || !isCurrent() || !agentCore.isSessionReady(sessionEpoch)) {
            runCatching { onFinally() }
            val message = "请等待当前漫画任务完成或取消"
            if (publication && isCurrent() && !state.publicationExport.running) {
                state.publicationExport = state.publicationExport.copy(error = message)
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            return
        }
        comicReloadJob?.cancel()
        val id = UUID.randomUUID()
        fun current() = isCurrent() && agentCore.isSessionReady(sessionEpoch) &&
            tasks[pid]?.let { it.id == id && it.job.isActive } == true
        val live = ComicCallBudget(repository, pid, ::current)
        val job = comicScope.launch(start = CoroutineStart.LAZY) {
            try {
                val owner = checkNotNull(coroutineContext[Job])
                withContext(Dispatchers.IO) { comicBookStore?.trackProjectJob(pid, owner) }
                withContext(live) {
                    live.verify()
                    val execute: suspend () -> Unit = {
                        action { text ->
                            comicScope.launch {
                                if (current()) {
                                    comicStatusMessage = text
                                    if (publication && state.publicationExport.running) {
                                        state.publicationExport = state.publicationExport.copy(message = text)
                                    }
                                }
                            }
                        }
                        live.verify()
                    }
                    if (!paid) execute() else modelSlotStore.withExecutionConfig(repository.configStore) { execute() }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (oom: OutOfMemoryError) {
                if (current()) {
                    val message = "$type 失败：内存不足，请稍后重试"
                    if (publication) state.publicationExport = ComicPublicationExportState(error = message)
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            } catch (err: Exception) {
                if (current()) {
                    val message = "$type 失败：${err.message.orEmpty()}"
                    if (publication) state.publicationExport = ComicPublicationExportState(error = message)
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    runCatching { onFinally() }
                }
            }
        }
        tasks[pid] = ComicUiTask(id, type, job)
        comicStatusMessage = type
        if (publication) state.publicationExport = ComicPublicationExportState(running = true, message = type)
        job.invokeOnCompletion { cause ->
            scope.launch(Dispatchers.Main.immediate) {
                if (tasks[pid]?.id == id) {
                    tasks.remove(pid)
                    if (isCurrent()) {
                        if (publication) {
                            state.publicationExport = if (cause is CancellationException) {
                                ComicPublicationExportState(message = "已取消导出")
                            } else state.publicationExport.copy(running = false)
                        }
                        comicStatusMessage = ""
                        reloadComicChapters(activeComicChapter?.id)
                    }
                }
            }
        }
        job.start()
    }

    fun completePublicationExport(files: List<File>, message: String) {
        state.publicationExport = ComicPublicationExportState(message = message, files = files.map { it.absolutePath })
    }

    fun openPublicationExport(path: String, share: Boolean) {
        if (!isCurrent() || path !in state.publicationExport.files) return
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) {
                    val file = File(path)
                    if (share) ComicShareHelper.buildShareIntent(context, listOf(file)).getOrThrow()
                    else ComicShareHelper.buildViewIntent(context, file).getOrThrow()
                }
                if (isCurrent()) context.startActivity(intent)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (isCurrent()) state.publicationExport = state.publicationExport.copy(
                    error = "无法${if (share) "分享" else "打开"}产物：${err.message.orEmpty()}"
                )
            }
        }
    }

    suspend fun loadExact(chapterId: String): ComicChapter = withContext(Dispatchers.IO) {
        currentCoroutineContext()[ComicCallBudget]?.verify()
        checkNotNull(comicBookStore?.loadChapter(pid, chapterId)?.takeIf { it.id == chapterId && it.projectId == pid }) {
            "目标漫画已删除或不可用"
        }
    }

    suspend fun extractStyleDraft(images: List<String>): String =
        extractStyleProfileDraft(images).prompt

    suspend fun extractStyleProfileDraft(images: List<String>): ComicStyleExtractionDraft {
        val pipeline = checkNotNull(comicGenerationPipeline) { "漫画服务不可用" }
        check(!isComicBusy && isCurrent() && agentCore.isSessionReady(sessionEpoch)) { "请等待当前任务完成" }
        val guard = ComicCallBudget(repository, pid, ::isCurrent)
        return modelSlotStore.withExecutionConfig(repository.configStore) {
            withContext(Dispatchers.IO + guard) {
                guard.verify()
                comicBookStore?.trackProjectJob(pid, checkNotNull(currentCoroutineContext()[Job]))
                val vision = checkNotNull(modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION)) {
                    "请先设置支持图片的视觉质检模型"
                }
                val estimate = ComicGenerationPipeline.estimateStyleCost(images.distinct().size)
                val result = agentCore.runComicUiOperation(pid, "extract_comic_style", "提取漫画画风", estimate) {
                    guard.verify()
                    check(modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) == vision) { "视觉模型已变更，请重新提取" }
                    pipeline.extractStyleProfile(pid, images, vision.first, vision.second)
                }
                guard.verify()
                result
            }
        }
    }

    suspend fun paidChapter(
        tool: String,
        label: String,
        estimate: Double,
        expected: ComicChapter? = null,
        block: suspend () -> ComicChapter
    ): ComicChapter {
        val image = repository.resolveImageConfigForProject(pid)
        val guard = checkNotNull(currentCoroutineContext()[ComicCallBudget]).withSnapshot {
            check(repository.resolveImageConfigForProject(pid).sameBillingRoute(image)) { "绘图模型已变更，请重新确认" }
        }
        return agentCore.runComicUiOperation(pid, tool, label, estimate) {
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
                val vision = if (chapter.enableQualityGate && comicRequiresVision) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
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
                (meta.batchId.isBlank() || meta.batchId == saved.batchId)) {
                "漫画断点已变化，请重新确认"
            }
            file to saved
        }

    suspend fun comicImageConfig() = modelSlotStore.withExecutionConfig(repository.configStore) {
        repository.resolveImageConfigForProject(pid)
    }
}
