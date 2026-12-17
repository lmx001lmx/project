package com.huangguo.drama.data

import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.BudgetReservation
import com.huangguo.drama.data.remote.ModelSubmission
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import androidx.annotation.OptIn
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

// TTS audio, lip-sync, keyframes, frame extraction, video assembly/takes, and cost estimation/ledger.

internal suspend fun DramaRepository.generateShotKeyframeImpl(
    shotId: String,
    expected: StoryboardShot? = null
): Result<StoryboardShot> = runSuspendCatching {
    val svc = imageService ?: error("文生图服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    check(expected == null || expected == shot) { "分镜已变化，已取消关键帧生成" }
    currentCoroutineContext()[MediaGenerationPlan]?.requireOriginal(shot)
    requireShotEditable(shot)
    val project = dao.getProject(shot.projectId)?.toDomain() ?: error("项目不存在")
    val chars = dao.getCharacters(project.id).map { it.toDomain() }
    val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }
    val imgCfg = resolveImageConfigForProject(project.id)
    verifyMediaPlanImage(imgCfg)
    val turnaroundCharacterIds = getTurnaroundCharacterIds(project.id)
    val styleControls = getProjectStyleControls(project.id)
    val glossary = withContext(Dispatchers.IO) { getProjectGlossary(project.id) }
    val effectiveProject = applyStyleControlsToProject(project, styleControls)
    val continuityDirectives = resolveContinuityDirectivesForShot(
        projectId = project.id,
        shot = shot,
        characters = chars,
        scene = scene
    )
    val episodeNumber = dao.getEpisode(shot.episodeId)?.episodeNumber ?: 1
    val resolvedVariantsByCharId = withContext(Dispatchers.IO) {
        val variantStore = CharacterVariantStore(sidecarRootDir)
        shot.characterIds.mapNotNull { charId ->
            variantStore.resolveForShot(
                projectId = project.id,
                characterId = charId,
                episodeNumber = episodeNumber,
                shotId = shot.id
            )?.let { charId to it }
        }.toMap()
    }
    val effectiveChars = chars.map { ch ->
        val variant = resolvedVariantsByCharId[ch.id] ?: return@map ch
        val mergedAppearance = listOf(ch.appearancePrompt, variant.appearanceDelta)
            .filter { it.isNotBlank() }
            .joinToString("，")
        val mergedWardrobe = variant.wardrobeOverride.ifBlank { ch.wardrobePrompt }
        ch.copy(
            appearancePrompt = mergedAppearance,
            wardrobePrompt = mergedWardrobe
        )
    }
    val prompt = PromptCompiler.compileKeyframePrompt(
        project = effectiveProject,
        shot = shot,
        characters = effectiveChars,
        scene = scene,
        turnaroundCharacterIds = turnaroundCharacterIds,
        continuityDirectives = continuityDirectives,
        resolvedCharacterVariants = resolvedVariantsByCharId,
        customNegativePrompt = glossary.customNegativePrompt
    )
    val hostCfg = configStore.getImageHostConfig()
    val activeUploader = imageHostUploader?.takeIf { isImageHostReady(hostCfg) }
    val refUrls = buildList {
        for (ch in chars.filter { it.id in shot.characterIds }) {
            val variant = resolvedVariantsByCharId[ch.id]
            val variantRemoteUrl = variant?.preferredImageUrl?.trim().orEmpty()
            val variantLocalFile = variant?.preferredImagePath?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let(::File)
                ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
            val resolvedRef = when {
                variantRemoteUrl.isNotBlank() -> variantRemoteUrl
                variantLocalFile != null -> {
                    if (activeUploader != null) {
                        runSuspendCatching { activeUploader.uploadImage(hostCfg, variantLocalFile) }
                            .getOrDefault("")
                            .ifBlank { variantLocalFile.absolutePath }
                    } else {
                        variantLocalFile.absolutePath
                    }
                }
                ch.referenceImageUrl.isNotBlank() -> ch.referenceImageUrl
                else -> {
                    val turnaroundFile = withContext(Dispatchers.IO) {
                        getCharacterTurnaroundFile(ch.id)
                            ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
                    }
                    when {
                        turnaroundFile == null -> ""
                        activeUploader != null -> {
                            runSuspendCatching { activeUploader.uploadImage(hostCfg, turnaroundFile) }
                                .getOrDefault("")
                                .ifBlank { turnaroundFile.absolutePath }
                        }
                        else -> turnaroundFile.absolutePath
                    }
                }
            }
            if (resolvedRef.isNotBlank()) {
                add(resolvedRef)
            }
        }
        scene?.referenceImageUrl?.takeIf { it.isNotBlank() }?.let { add(it) }
        styleControls.moodboardUrl.trim().takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }?.let { add(it) }
    }.distinct()
    val estImageCost = estimateImageCallCostCny(imgCfg)
    val generated = withMediaBudgetReservation(
        projectId = project.id,
        estimatedCostCny = estImageCost,
        stageLabel = "分镜关键帧生图(${imgCfg.providerType.displayName})",
        beforeDispatch = {
            verifyMediaPlanImage(imgCfg)
            check(dao.getShot(shotId)?.toDomain() == shot && !isShotLocked(shotId) && !isVideoGenerating(shotId)) {
                "分镜已变化或锁定，已取消关键帧生成"
            }
        }
    ) { charge ->
        val result = svc.generateKeyframe(
            config = imgCfg,
            prompt = prompt,
            shotLabel = "镜#${shot.shotIndex} · ${shot.scale.label}",
            outputName = "kf_${shot.id}_${System.currentTimeMillis()}",
            accentColor = project.coverColorStart,
            secondaryColor = project.coverColorEnd,
            referenceImageUrls = refUrls,
            aspectRatio = effectiveProject.aspectRatio,
            seed = styleControls.globalSeed,
            negativePrompt = glossary.customNegativePrompt
        )
        if (result.usedRemote && estImageCost > 0.0) {
            charge(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = shot.id,
                    providerId = imgCfg.providerType.id,
                    providerName = imgCfg.providerType.displayName,
                    modelName = imgCfg.modelName,
                    action = "IMAGE_KEYFRAME",
                    durationSeconds = 0,
                    amountCny = estImageCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "IMAGE",
                    projectId = project.id,
                    episodeId = shot.episodeId,
                    quantity = 1.0,
                    unit = "image"
                )
            )
        }
        result
    }
    var publicUrl = generated.remoteUrl
    if (publicUrl.isBlank()) {
        val hostCfg = configStore.getImageHostConfig()
        val uploader = imageHostUploader
        if (isImageHostReady(hostCfg) && uploader != null) {
            publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, generated.localFile) }.getOrDefault("")
        }
    }
    saveProducedMedia(generated.localFile, "分镜 $shotId 已删除或变更，已放弃写入关键帧结果") {
        val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latest != shot || isShotLocked(shotId) || latest.hasActiveVideoWork() || isVideoGenerating(shotId)) return@saveProducedMedia null
        val updated = latest.copy(
            keyframeLocalPath = generated.localFile.absolutePath,
            updatedAt = System.currentTimeMillis()
        ).invalidateChangedMedia(latest)
        dao.invalidateEpisodeExport(latest.episodeId)
        dao.upsertShot(updated.toEntity())
        updated
    }
}

private const val BUDGET_CARRY = "budget_carry"

private data class LedgerCacheKey(
    val canonicalPath: String,
    val lastModified: Long,
    val length: Long,
    val ledgerVersion: Long,
    val strict: Boolean
)

private data class CachedLedgerSnapshot(
    val key: LedgerCacheKey,
    val entries: List<ActualCostLedgerEntry>
)

private val actualCostLedgerCache = java.util.concurrent.ConcurrentHashMap<String, CachedLedgerSnapshot>()

internal suspend fun DramaRepository.readActualCostLedgerEntriesImpl(strict: Boolean = false): List<ActualCostLedgerEntry> =
    readBudgetEntries(strict).filterNot { it.action == BUDGET_CARRY }

suspend fun DramaRepository.readBudgetEntries(strict: Boolean = true): List<ActualCostLedgerEntry> =
    BudgetLedgerCoordinator.withLedgerLock {
        if (strict) mergePendingPortableLedgers()
        withContext(Dispatchers.IO) {
            try {
                val path = BudgetLedgerCoordinator.ledgerKey(costLedgerFile)
                if (java.nio.file.Files.notExists(costLedgerFile.toPath())) {
                    actualCostLedgerCache.remove(path)
                    return@withContext emptyList()
                }
                val key = LedgerCacheKey(
                    canonicalPath = path,
                    lastModified = costLedgerFile.lastModified(),
                    length = costLedgerFile.length(),
                    ledgerVersion = BudgetLedgerCoordinator.currentLedgerVersion(costLedgerFile),
                    strict = strict
                )
                actualCostLedgerCache[path]?.takeIf { it.key == key }?.let { cached ->
                    return@withContext cached.entries
                }
                val parsed = ActualCostLedgerAnalyzer.parseLines(costLedgerFile.readLines(Charsets.UTF_8), strict)
                actualCostLedgerCache[path] = CachedLedgerSnapshot(key = key, entries = parsed)
                parsed
            } catch (e: CancellationException) {
                throw e
            } catch (error: Exception) {
                if (strict) throw error
                emptyList()
            }
        }
    }

internal suspend fun DramaRepository.buildLedgerShotContext(strict: Boolean = false): Map<String, LedgerShotContext> =
    buildLedgerContext(strict, emptyList()).shots

private data class LedgerContext(val shots: Map<String, LedgerShotContext>, val chapters: List<LedgerShotContext>)

private suspend fun DramaRepository.buildLedgerContext(strict: Boolean, entries: List<ActualCostLedgerEntry>): LedgerContext {
    val projects = try {
        dao.observeProjects().first()
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        if (strict) throw e
        emptyList()
    }
    val requested = entries.filter { it.projectId.isNotBlank() && !it.historicalCopy }
        .groupBy({ it.projectId.trim() }, { it.episodeId.trim() })
    val chapterLabels = mutableListOf<LedgerShotContext>()
    val context = HashMap<String, LedgerShotContext>()
    for (project in projects) {
        val projectLabel = project.title.ifBlank { "未命名项目" }
        val episodes = try {
            dao.getProjectEpisodes(project.id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (strict) throw e
            emptyList()
        }
        val episodeLabels = episodes.associate { ep ->
            ep.id to "第${ep.episodeNumber}集 ${ep.title}".trim()
        }
        val shots = try {
            dao.getProjectShots(project.id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (strict) throw e
            emptyList()
        }
        for (shot in shots) {
            context[shot.id] = LedgerShotContext(
                episodeId = shot.episodeId,
                episodeLabel = episodeLabels[shot.episodeId].orEmpty(),
                projectId = project.id,
                projectLabel = projectLabel
            )
        }
        val ids = requested[project.id]?.toSet() ?: continue
        chapterLabels += LedgerShotContext(projectId = project.id, projectLabel = projectLabel)
        if (ids.none { it.isNotEmpty() }) continue
        val chapters = try {
            withContext(Dispatchers.IO) { comicBookStore.listChapters(project.id) }
        } catch (_: java.io.IOException) {
            continue
        }
        for (chapter in chapters) {
            if (chapter.id in ids) chapterLabels += LedgerShotContext(
                chapter.id, "第${chapter.chapterNumber}章 ${chapter.title}".trim(), project.id, projectLabel
            )
        }
    }
    return LedgerContext(context, chapterLabels)
}

internal suspend fun DramaRepository.summarizeActualCostLedgerImpl(recentLimit: Int): ActualCostLedgerSummary {
    val entries = readActualCostLedgerEntries()
    if (entries.isEmpty()) return ActualCostLedgerSummary.EMPTY
    val context = buildLedgerContext(false, entries)
    return ActualCostLedgerAnalyzer.summarize(entries.filterNot { it.historicalCopy }, context.shots, recentLimit, context.chapters)
}

internal suspend fun DramaRepository.getProjectActualCostCnyImpl(projectId: String, strict: Boolean = false): Double {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty()) return 0.0
    val entries = readBudgetEntries(strict)
    if (entries.isEmpty()) return 0.0
    val needsShotContext = entries.any { entry ->
        entry.projectId.isBlank() &&
            entry.shotId.isNotBlank() &&
            entry.amountCny.isFinite() &&
            entry.amountCny > 0.0
    }
    val context = if (needsShotContext) buildLedgerShotContext(strict) else emptyMap()
    return entries.sumOf { entry ->
        val belongs = entry.projectId.trim().ifBlank { context[entry.shotId]?.projectId.orEmpty() } == cleanId
        if (belongs && entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
    }
}


fun DramaRepository.estimateImageCallCostCny(config: ImageModelConfig): Double {
    if (config.providerType == ImageProviderType.LOCAL_KEYFRAME || config.apiKey.isBlank()) return 0.0
    return when (config.providerType) {
        ImageProviderType.LOCAL_KEYFRAME -> 0.0
        ImageProviderType.DASHSCOPE_WANX_IMG -> 0.12
        ImageProviderType.OPENAI_COMPAT -> 0.15
    }
}



/**
 * 为一次可能产生费用的远端调用做原子“校验 + 在途预留”。
 *
 * 在账本锁内登记请求，避免并发操作重复记账。
 *
 * 结束时：
 * - 本地合成、缓存命中或明确拒单：释放预留；传输中断时保留待核对金额；
 * - 产生费用且账本落账成功：释放预留（费用已入账）；
 * - 产生费用但账本写入失败：保留预留作为待结算负债，禁止按零费用继续放行。
 *
 * @param reserveOnFirstPost 仅用于所有远端调用均经过 HttpAdapterSupport 的配音服务，缓存命中无需预留。
 */
suspend fun <T> DramaRepository.withMediaBudgetReservation(
    projectId: String,
    estimatedCostCny: Double,
    stageLabel: String,
    beforeReserve: suspend () -> Unit = {},
    beforeDispatch: suspend () -> Unit = {},
    reserveOnFirstPost: Boolean = false,
    block: suspend (charge: suspend (ActualCostLedgerEntry) -> Unit) -> T
): T {
    require(estimatedCostCny.isFinite() && estimatedCostCny >= 0.0) { "调用估价无效（$stageLabel）" }
    val safeCost = estimatedCostCny
    suspend fun reserve(): BudgetReservation? = if (safeCost > 0.0) {
        BudgetLedgerCoordinator.reserveBudget(
            ledgerFile = costLedgerFile,
            projectId = projectId,
            estimatedCostCny = safeCost,
            label = stageLabel
        ) {
            assertWithinBudget(
                projectId = projectId,
                estimatedNextCostCny = safeCost,
                stageLabel = stageLabel
            )
            beforeReserve()
        }
    } else {
        beforeReserve()
        null
    }

    val deferred = reserveOnFirstPost && safeCost > 0.0
    var reservation = if (deferred) null else reserve()
    var chargeAttempted = false
    var appendFailed = false
    val charge: suspend (ActualCostLedgerEntry) -> Unit = { entry ->
        chargeAttempted = true
        withContext(NonCancellable) {
            val linkedEntry = entry.copy(
                reservationId = reservation?.id.orEmpty(),
                operationId = currentCoroutineContext()[OperationCosts]?.id ?: entry.operationId,
                batchOperationId = currentCoroutineContext()[BatchCostLimit]?.operationId?.takeIf { it.isNotBlank() }
                    ?: entry.batchOperationId
            )
            if (!actualCostLedger.appendWithStatus(linkedEntry)) appendFailed = true
        }
    }

    val submission = ModelSubmission(beforeBackoff = {
        reservation?.let { BudgetLedgerCoordinator.markRejected(it) }
    }) { retry ->
        if (deferred && !retry) reservation = reserve()
        if (retry || deferred) beforeDispatch()
        requireProductionAllowed(projectId)
        reservation?.let { BudgetLedgerCoordinator.beginDispatch(it) }
    }
    try {
        beforeDispatch()
        requireProductionAllowed(projectId)
        return withContext(submission) { block(charge) }
    } finally {
        val toRelease = reservation
        if (toRelease != null) {
            withContext(NonCancellable) {
                // Only the submission response can release a rejected charge. A later GET cannot.
                if (appendFailed || (submission.unresolved && !chargeAttempted)) {
                    BudgetLedgerCoordinator.markAwaitingReconciliation(toRelease)
                    // 写入失败时保留预留以便对账。
                    runCatching {
                        dao.insertTaskLog(
                            TaskLogEntry(
                                id = UUID.randomUUID().toString(),
                                timestamp = System.currentTimeMillis(),
                                providerName = stageLabel,
                                shotId = "",
                                action = if (appendFailed) "LEDGER_WRITE_FAILED" else "BUDGET_RECONCILE",
                                httpCode = 0,
                                success = false,
                                message = "请求费用待核实，已保留 ¥${String.format(Locale.US, "%.2f", toRelease.amountCny)} 预留（$stageLabel，${toRelease.id}）"
                            ).toEntity()
                        )
                    }
                } else {
                    BudgetLedgerCoordinator.releaseReservation(toRelease)
                }
            }
        }
    }
}

internal suspend fun DramaRepository.assertWithinBudgetImpl(
    projectId: String,
    estimatedNextCostCny: Double,
    stageLabel: String
) {
    requireProductionAllowed(projectId)
    if (!estimatedNextCostCny.isFinite() || estimatedNextCostCny < 0.0) {
        throw BudgetExceededException("无法核实请求费用，已暂停远端调用（$stageLabel）")
    }
    if (estimatedNextCostCny > 0.0) {
        try {
            BudgetLedgerCoordinator.withLedgerLock { mergePendingPortableLedgers() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw BudgetExceededException("导入费用账本尚未恢复，已暂停远端调用（$stageLabel）")
        }
    }
}

internal suspend fun DramaRepository.exportActualCostLedgerCsvImpl(): Result<File> = runSuspendCatching {
    val entries = readActualCostLedgerEntries()
    require(entries.isNotEmpty()) { "账本暂无记录，无需导出" }
    val context = buildLedgerContext(false, entries)
    val csv = ActualCostLedgerAnalyzer.toCsv(entries.filterNot { it.historicalCopy }, context.shots, context.chapters)
    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outFile = File(exportsDir, "actual_cost_ledger_${System.currentTimeMillis()}.csv")
        val tmp = File(exportsDir, ".${outFile.name}.tmp")
        tmp.writeText(csv, Charsets.UTF_8)
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            runCatching { tmp.delete() }
        }
        outFile
    }
}

internal suspend fun DramaRepository.clearActualCostLedgerImpl(): Int =
    BudgetLedgerCoordinator.withLedgerLock {
        check(BudgetLedgerCoordinator.pendingReservations(costLedgerFile).isEmpty()) {
            "存在执行中或待核销的费用预留，请结算后再清空账本"
        }
        val entries = readBudgetEntries()
        val removed = entries.count { it.action != BUDGET_CARRY }
        if (removed == 0) return@withLedgerLock 0
        // One atomic replacement: an interrupted clear can neither lose nor double the spend.
        // Keep original timestamps (local month boundaries), operation IDs and copy semantics.
        val context = if (entries.any { it.projectId.isBlank() && it.shotId.isNotBlank() && it.amountCny > 0 })
            buildLedgerShotContext(strict = true) else emptyMap()
        withContext(Dispatchers.IO) {
            val path = BudgetLedgerCoordinator.ledgerKey(costLedgerFile)
            val carry = buildString {
                entries.filter { it.amountCny > 0 }.forEach { entry ->
                    val project = entry.projectId.ifBlank { context[entry.shotId]?.projectId.orEmpty() }
                    val row = ActualCostLedgerEntry(
                        id = entry.id, timestamp = entry.timestamp, projectId = project,
                        shotId = if (project.isBlank()) entry.shotId else "", providerId = "", providerName = "",
                        modelName = "", action = BUDGET_CARRY, durationSeconds = 0, amountCny = entry.amountCny,
                        operationId = entry.operationId, batchOperationId = entry.batchOperationId,
                        historicalCopy = entry.historicalCopy
                    )
                    appendLine(kotlinx.serialization.json.Json.encodeToString(ActualCostLedgerEntry.serializer(), row))
                }
            }
            atomicWriteText(costLedgerFile, carry)
            actualCostLedgerCache.remove(path)
            BudgetLedgerCoordinator.bumpLedgerVersion(costLedgerFile)
            removed
        }
    }

