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

internal suspend fun DramaRepository.buildLedgerShotContext(strict: Boolean = false): Map<String, LedgerShotContext> {
    val projects = try {
        dao.observeProjects().first()
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        if (strict) throw e
        emptyList()
    }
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
    }
    return context
}

internal suspend fun DramaRepository.summarizeActualCostLedgerImpl(recentLimit: Int): ActualCostLedgerSummary {
    val entries = readActualCostLedgerEntries()
    if (entries.isEmpty()) return ActualCostLedgerSummary.EMPTY
    val context = buildLedgerShotContext()
    return ActualCostLedgerAnalyzer.summarize(entries.filterNot { it.historicalCopy }, context, recentLimit)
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
 * 仅做预算校验存在 TOCTOU 竞态：并发调用会同时通过校验，随后一起超额消费。
 * 这里在账本锁内完成校验并登记预留，预留期间并发调用会把这笔金额计入硬预算。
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
                    // 费用已发生但账本没写进去：保留预留，避免硬预算把这笔消费当作零。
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
        currentCoroutineContext()[BatchCostLimit]?.checkNext(this, estimatedNextCostCny, stageLabel)
        val operation = currentCoroutineContext()[OperationCosts]
        if (operation != null && operation.maxCostCny != null &&
            batchCostCny(operation.id) + estimatedNextCostCny > operation.maxCostCny + 1e-9) {
            throw BudgetExceededException("已超出本次智能体操作的费用上限，请重新核价（$stageLabel）")
        }
        // Another entry point may have used project funds since the tool was priced.
        if (operation?.projectCapCny != null &&
            projectBudgetUsageCny(projectId) + estimatedNextCostCny > operation.projectCapCny + 1e-9) {
            throw BudgetExceededException("项目可用预算已变化，请重新核价（$stageLabel）")
        }
    }
    val governance = if (estimatedNextCostCny > 0.0) configStore.requireCostGovernanceConfig().sanitized()
        else configStore.getCostGovernanceConfig().sanitized()
    // Agent 审批只影响会话策略，不能豁免用户单独配置的任一硬限额。
    if (!governance.hardStopEnabled) return
    val hasMonthlyCap = governance.monthlyBudgetCapCny > 0.0
    val hasProjectCap = governance.projectBudgetCapCny > 0.0
    if (!hasMonthlyCap && !hasProjectCap) return

    val nextCost = estimatedNextCostCny
    BudgetLedgerCoordinator.withLedgerLock {
        val (entries, reservations) = try {
            readBudgetEntries() to BudgetLedgerCoordinator.pendingReservations(costLedgerFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            throw BudgetExceededException("无法核实费用账本或预算预留，已暂停远端调用（$stageLabel）")
        }
        val pending = reservations.outstandingAfter(entries)
        val nowMs = System.currentTimeMillis()
        val monthStartMs = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        if (hasMonthlyCap) {
            val monthlySpent = entries.sumOf { entry ->
                val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
                if (!entry.historicalCopy && entry.timestamp >= monthStartMs) amount else 0.0
            }
            val inFlightMonthly = pending.filter { it.createdAtMs >= monthStartMs }.sumOf { it.amountCny }
            val effectiveMonthlySpent = monthlySpent + inFlightMonthly
            if (effectiveMonthlySpent + nextCost > governance.monthlyBudgetCapCny + 1e-9) {
                throw BudgetExceededException(
                    "已触发月度预算硬熔断（$stageLabel）：本月累计 ¥${String.format(Locale.US, "%.2f", effectiveMonthlySpent)} + 预计 ¥${String.format(Locale.US, "%.2f", nextCost)} 超过月度上限 ¥${String.format(Locale.US, "%.2f", governance.monthlyBudgetCapCny)}"
                )
            }
        }

        val cleanProjectId = projectId.trim()
        if (hasProjectCap && cleanProjectId.isNotEmpty()) {
            val needsShotContext = entries.any { entry ->
                entry.projectId.isBlank() &&
                    entry.shotId.isNotBlank() &&
                    entry.amountCny.isFinite() &&
                    entry.amountCny > 0.0
            }
            val context = if (needsShotContext) buildLedgerShotContext(strict = true) else emptyMap()
            val projectSpent = entries.sumOf { entry ->
                val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
                val belongs = entry.projectId.trim().ifBlank { context[entry.shotId]?.projectId.orEmpty() } == cleanProjectId
                if (belongs) amount else 0.0
            }
            val inFlightProject = pending.filter { it.projectId == cleanProjectId }.sumOf { it.amountCny }
            val effectiveProjectSpent = projectSpent + inFlightProject
            if (effectiveProjectSpent + nextCost > governance.projectBudgetCapCny + 1e-9) {
                throw BudgetExceededException(
                    "已触发项目预算硬熔断（$stageLabel）：该项目累计 ¥${String.format(Locale.US, "%.2f", effectiveProjectSpent)} + 预计 ¥${String.format(Locale.US, "%.2f", nextCost)} 超过项目上限 ¥${String.format(Locale.US, "%.2f", governance.projectBudgetCapCny)}"
                )
            }
        }
    }
}

internal suspend fun DramaRepository.exportActualCostLedgerCsvImpl(): Result<File> = runSuspendCatching {
    val entries = readActualCostLedgerEntries()
    require(entries.isNotEmpty()) { "账本暂无记录，无需导出" }
    val context = buildLedgerShotContext()
    val csv = ActualCostLedgerAnalyzer.toCsv(entries.filterNot { it.historicalCopy }, context)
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

