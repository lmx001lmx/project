package com.huangguo.drama.ui.agent

import android.net.Uri
import android.widget.Toast
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicImportConflictPolicy
import com.huangguo.drama.comic.ComicPublishExporter
import com.huangguo.drama.comic.ComicPublishManifest
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicRenderReferenceContext
import com.huangguo.drama.comic.ComicShareHelper
import com.huangguo.drama.comic.canInspectDrawing
import com.huangguo.drama.comic.withComicCancellation
import com.huangguo.drama.describeExternalDocument
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.comic.comicBundleImportMessage
import com.huangguo.drama.withExternalFile
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun AgentComicRuntime.onBundlePickerResult(uri: Uri?) {
    if (!pickingBundle) return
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
        return
    }
    if (store == null || tasks[pid] != null) {
        settleImport(Result.failure(IllegalStateException(
            if (store == null) "漫画存储不可用" else "请等待当前漫画任务完成或取消"
        )))
        return
    }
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
            Toast.makeText(context, comicBundleImportMessage(count), Toast.LENGTH_LONG).show()
            settleImport(Result.success(count))
        } catch (ce: CancellationException) {
            settleImport(Result.failure(IllegalStateException("导入已取消")))
            throw ce
        } catch (err: Exception) {
            settleImport(Result.failure(err))
            throw err
        }
    }
    val started = tasks[pid]
    if (started == null) {
        settleImport(Result.failure(IllegalStateException("无法启动导入任务，请稍后重试")))
    } else {
        started.job.invokeOnCompletion { cause ->
            if (!settled.get()) {
                scope.launch(Dispatchers.Main.immediate) {
                    settleImport(Result.failure(IllegalStateException(
                        if (cause is CancellationException) "导入已取消" else "导入任务未完成"
                    )))
                }
            }
        }
    }
}

internal fun AgentComicRuntime.startBundleImport(
    policy: ComicImportConflictPolicy,
    onResult: ((Result<Int>) -> Unit)?
) {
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
                launchBundlePicker(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            } catch (err: Exception) {
                pickingBundle = false
                pendingBundleResult = null
                Toast.makeText(context, "无法打开文件选择器：${err.message.orEmpty()}", Toast.LENGTH_LONG).show()
                onResult?.invoke(Result.failure(err))
            }
        }
    }
}

// Back up the stored project, not a publication selection or an unsaved creation form.
internal fun AgentComicRuntime.backupComicProject(title: String, publication: Boolean = false) {
    val store = comicBookStore
    if (store == null) {
        if (publication) state.publicationExport = com.huangguo.drama.ui.comic.ComicPublicationExportState(error = "漫画存储不可用")
        else Toast.makeText(context, "漫画存储不可用", Toast.LENGTH_SHORT).show()
        return
    }
    runWithLegacyStoragePermission {
        launchComicTask("备份漫画工程包", publication = publication) { progress ->
            require(ComicPublishManifest.isSafeProjectId(pid)) { "工程 ID 无效，无法备份" }
            val dir = File(context.filesDir, "agent_comics/$pid/exports_center")
            val name = ComicPublishManifest.sanitizeZipFileName(title, "comic").take(60)
            val file = File(dir, "${name}_${System.currentTimeMillis()}.hgcomic.zip")
            var completed = false
            try {
                progress("正在打包已保存的漫画稿件、视觉设定和制作偏好…")
                withContext(Dispatchers.IO) {
                    withComicCancellation { ComicPublishExporter.exportEditableProjectBundle(pid, store, file) }
                }
                progress("正在校验并保存到下载目录…")
                val message = withContext(Dispatchers.IO) {
                    check(ComicShareHelper.isSafeExportFile(file)) { "漫画工程已变化或备份校验失败，请重新导出" }
                    val ctx = coroutineContext
                    val saved = ComicShareHelper.saveDocumentToDownloads(context, file) { ctx.ensureActive() }
                    formatComicDocumentDelivery("漫画工程包", file, saved)
                }
                if (publication) completePublicationExport(listOf(file), message)
                else Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                completed = true
            } finally {
                if (!completed) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    file.delete()
                    ComicPublishManifest.manifestFileFor(file).delete()
                }
            }
        }
    }
}

internal fun AgentComicRuntime.onGalleryPickerResult(pickedUri: Uri?) {
    val target = pendingImageReplaceTarget?.also { pendingImageReplaceTarget = null } ?: return
    if (pickedUri == null) return
    val (expectedChapter, panelId, _) = target
    val store = comicBookStore ?: return
    launchComicTask("替换分格配图") {
        var tempPng: File? = null
        try {
            val updated = withContext(Dispatchers.IO) {
                val createdTemp = File.createTempFile("comic_panel_replace_", ".png", context.cacheDir)
                tempPng = createdTemp
                check(decodeBoundedGalleryPng(pickedUri, createdTemp)) { "所选图片无效或无法读取" }
                checkNotNull(
                    store.replacePanelImageFromFile(
                        projectId = pid,
                        chapterId = expectedChapter.id,
                        panelId = panelId,
                        imageFile = createdTemp,
                        expectedChapter = expectedChapter
                    )
                ) { "分格已删除，无法替换配图" }
            }
            currentCoroutineContext()[ComicCallBudget]?.verify()
            activeComicChapter = updated
            refreshComicSummaries(store)
            if (updated.enableQualityGate) {
                val pipeline = comicGenerationPipeline
                val vision = if (comicRequiresVision) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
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
                                sceneConsistencyAnchors = ctx.sceneConsistencyAnchors,
                                referenceContext = ComicRenderReferenceContext.from(ctx),
                                seed = updated.seed,
                                qualityGate = gate,
                                qualityLlmProfile = vision.first,
                                qualityApiKey = vision.second,
                                autoHealFailedPanels = false,
                                inspectExistingOnly = true,
                                maxConcurrency = configuredImageGenerationConcurrency(),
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
            tempPng?.let { file ->
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    runCatching { file.delete() }
                }
            }
        }
    }
}

internal fun AgentComicRuntime.onAssetPickerResult(pickedUri: Uri?) {
    val cb = pendingAssetPickCallback?.also { pendingAssetPickCallback = null } ?: return
    if (pickedUri == null) return
    val safePid = pid.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }
    scope.launch {
        val assetDir = File(context.filesDir, "agent_comics/$safePid/assets")
        val targetFile = File(assetDir, "asset_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.png")
        val savedPath = runCatchingCancellable {
            withContext(Dispatchers.IO) {
                if (!assetDir.isDirectory) assetDir.mkdirs()
                check(decodeBoundedGalleryPng(pickedUri, targetFile)) { "所选图片无效" }
                targetFile.absolutePath
            }
        }.getOrElse {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { targetFile.delete() } }
            null
        }
        if (!isCurrent()) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { targetFile.delete() } }
            return@launch
        }
        if (savedPath != null) {
            cb(savedPath)
            Toast.makeText(context, "已载入视觉参考图片", Toast.LENGTH_SHORT).show()
        } else {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { targetFile.delete() } }
            Toast.makeText(context, "无法读取所选图片", Toast.LENGTH_SHORT).show()
        }
    }
}

