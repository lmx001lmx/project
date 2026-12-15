package com.huangguo.drama.data

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.hasPendingRemoteTask
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.data.remote.HttpCallResult
import com.huangguo.drama.data.remote.videoInputDigest
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.BudgetReservation
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okio.HashingSource
import okio.blackholeSink
import okio.buffer
import okio.source
import java.io.File
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Only the rows and model configurations used to price this agent operation may be dispatched. */
internal class MediaGenerationPlan(
    val shots: List<StoryboardShot> = emptyList(),
    val image: ImageModelConfig? = null,
    val voice: TtsModelConfig? = null,
    val videos: List<VideoModelConfig>? = null,
    val routing: ProjectModelRoutingConfig? = null,
    val verifyInputs: suspend () -> Unit
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<MediaGenerationPlan>

    fun requireOriginal(shot: StoryboardShot) = check(shot in shots) { "分镜已变化，请重新核价" }
}

/** Narrow the plan to the result of our own conditional prompt or tail-frame write. */
internal suspend fun <T> withCommittedShot(original: StoryboardShot, saved: StoryboardShot, block: suspend () -> T): T {
    val plan = currentCoroutineContext()[MediaGenerationPlan] ?: return block()
    plan.requireOriginal(original)
    check(original.id == saved.id && original.episodeId == saved.episodeId && original.projectId == saved.projectId)
    if (original == saved) return block()
    return withContext(MediaGenerationPlan(listOf(saved), plan.image, plan.voice, plan.videos, plan.routing, plan.verifyInputs)) {
        block()
    }
}

internal suspend fun DramaRepository.verifyMediaPlanImage(config: ImageModelConfig) {
    currentCoroutineContext()[MediaGenerationPlan]?.let { plan ->
        check(plan.image == config) { "生图模型已变化，请重新核价" }
        plan.verifyInputs()
    }
}

internal suspend fun DramaRepository.verifyMediaPlanTts(config: TtsModelConfig) {
    currentCoroutineContext()[MediaGenerationPlan]?.let { plan ->
        check(plan.voice == config) { "配音模型已变化，请重新核价" }
        plan.verifyInputs()
    }
}

/** Child calls inherit this operation; unrelated work against the same ledger does not. */
internal class OperationCosts(
    val id: String = UUID.randomUUID().toString(),
    val maxCostCny: Double? = null,
    val projectCapCny: Double? = null
) : AbstractCoroutineContextElement(Key) {
    init {
        require(id.isNotBlank() && (maxCostCny == null || (maxCostCny.isFinite() && maxCostCny >= 0.0)))
        require(projectCapCny == null || (projectCapCny.isFinite() && projectCapCny >= 0.0))
    }
    companion object Key : CoroutineContext.Key<OperationCosts>

    private var total = 0.0

    @Synchronized fun record(amount: Double) {
        if (amount.isFinite() && amount > 0.0) total += amount
    }

    @Synchronized fun amountCny(): Double = total
}

/** A resumed worker retains the batch's ledger identity, including unsettled requests. */
internal class BatchCostLimit(val operationId: String, val cap: Double, val carriedCost: Double = 0.0) :
    AbstractCoroutineContextElement(Key) {
    init {
        require(operationId.isNotBlank() && cap.isFinite() && cap >= 0 && carriedCost.isFinite() && carriedCost >= 0) {
            "批次预算或累计费用无效"
        }
    }
    companion object Key : CoroutineContext.Key<BatchCostLimit>
    @Volatile var paused = false

    suspend fun checkNext(repository: DramaRepository, estimate: Double, label: String) {
        if (cap == 0.0) return
        if (paused || !estimate.isFinite() || estimate < 0.0 ||
            carriedCost + repository.batchCostCny(operationId) + estimate > cap + 1e-9) {
            paused = true
            throw BudgetExceededException("已触达批次预算熔断上限（$label）")
        }
    }
}

internal fun List<BudgetReservation>.outstandingAfter(entries: List<ActualCostLedgerEntry>): List<BudgetReservation> {
    val payments = entries.filter { !it.historicalCopy && it.reservationId.isNotBlank() }.groupBy { it.reservationId }
    return map { item ->
        val linked = payments[item.id].orEmpty().filter { it.projectId.trim() == item.projectId }
        val released = (BudgetLedgerCoordinator.canReconcileModel(item) || BudgetLedgerCoordinator.canReconcileVideo(item)) && linked.any {
            it.id == "model_resolution_${item.id}" && it.action == "MODEL_CONFIRMED_UNCHARGED"
        }
        item.copy(amountCny = if (released) 0.0 else (item.amountCny - linked.sumOf { it.amountCny }).coerceAtLeast(0.0))
    }
}

/** A durable receipt wins over a stranded journal file after an interrupted cleanup. */
suspend fun DramaRepository.pendingModelCharges(): List<BudgetReservation> = BudgetLedgerCoordinator.withLedgerLock {
    val pending = BudgetLedgerCoordinator.pendingReservations(costLedgerFile)
        .filter { BudgetLedgerCoordinator.canReconcileModel(it) ||
            (BudgetLedgerCoordinator.canReconcileVideo(it) && !isVideoGenerating(it.videoShotId)) }
    if (pending.isEmpty()) return@withLedgerLock emptyList()
    pending.outstandingAfter(readActualCostLedgerEntriesImpl(strict = true)).filter { item ->
        if (item.amountCny <= 1e-9) BudgetLedgerCoordinator.releaseReservation(item)
        item.amountCny > 1e-9
    }.map { item ->
        if (item.videoShotId.isBlank() || item.acceptedTaskId.isNotBlank()) return@map item
        val shot = dao.getShot(item.videoShotId)?.toDomain()
        val resolvedTaskId = when {
            shot != null && shot.projectId == item.projectId && (shot.hasPendingRemoteTask() ||
                (item.videoProviderId.isBlank() && shot.remoteTaskId.isNotBlank())) -> shot.remoteTaskId
            else -> BudgetLedgerCoordinator.findAcceptedVideoTask(costLedgerFile, item.projectId, item.videoShotId)?.taskId.orEmpty()
        }
        if (resolvedTaskId.isNotBlank()) {
            item.copy(acceptedTaskId = resolvedTaskId)
        } else item
    }.sortedByDescending { it.createdAtMs }
}

/** A supplied ID binds the existing task for polling. This path never submits a new job. */
suspend fun DramaRepository.reconcileModelCharge(
    reservationId: String, charged: Boolean, originalTaskId: String = ""
): Result<Unit> = runSuspendCatching {
    require(reservationId.isNotBlank())
    check(currentCoroutineContext()[OperationCosts] == null) { "请在模型操作结束后核销" }
    withContext(NonCancellable) {
        BudgetLedgerCoordinator.withLedgerLock {
            val item = pendingModelCharges().singleOrNull { it.id == reservationId }
                ?: error("该预留正在执行、已核销或不属于可核销的模型请求")
            val video = item.videoShotId.isNotBlank()
            val supplied = originalTaskId.trim()
            require(supplied.isEmpty() || (video && charged && supplied.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9._:-]{0,255}")))) {
                "请填写原视频任务 ID，而非查询地址"
            }
            val taskId = item.acceptedTaskId.ifBlank { supplied }
            if (video) {
                check(charged || taskId.isBlank()) { "服务商已接单，请续接原任务，不能按未接单释放" }
                check(supplied.isBlank() || supplied == taskId) { "原任务 ID 已变化，请刷新核对" }
                if (supplied.isNotEmpty()) bindOriginalVideoTask(item, supplied)
            }
            val stage = when {
                video -> "VIDEO"
                item.label.contains("配音") -> "TTS"
                item.label.startsWith("对口型") -> "LIP_SYNC"
                item.label in setOf("DIRECTOR", "SCRIPT", "VISION") -> item.label
                item.label.contains("图") || item.label.contains("帧") -> "IMAGE"
                else -> "MODEL"
            }
            val receipt = ActualCostLedgerEntry(
                id = "model_resolution_${item.id}", timestamp = item.createdAtMs, projectId = item.projectId,
                shotId = item.videoShotId, providerId = item.videoProviderId.ifBlank { stage.lowercase() },
                providerName = item.label, modelName = item.videoModel,
                action = if (charged) "MODEL_CONFIRMED_CHARGED" else "MODEL_CONFIRMED_UNCHARGED",
                outcome = if (charged) "SUCCEEDED" else "NOT_CHARGED", stage = stage,
                durationSeconds = 0, quantity = 1.0, unit = "request", amountCny = if (charged) item.amountCny else 0.0,
                reservationId = item.id, operationId = item.operationId, taskId = if (video) taskId else item.requestFingerprint,
                batchOperationId = item.batchOperationId, costBasis = "manual_reservation_reconciliation"
            )
            check(actualCostLedger.appendWithStatus(receipt)) { "费用记录写入失败，已保留预算预留" }
            BudgetLedgerCoordinator.releaseReservation(item)
        }
    }
}

private suspend fun DramaRepository.bindOriginalVideoTask(item: BudgetReservation, taskId: String) {
    val row = checkNotNull(dao.getShot(item.videoShotId)) { "原分镜不存在" }
    val shot = row.toDomain()
    check(shot.projectId == item.projectId && !isShotLocked(shot.id)) { "原分镜已变更或锁定" }
    if (shot.hasPendingRemoteTask() && shot.remoteTaskId == taskId) return
    check(!shot.hasPendingRemoteTask() && shot.status != ShotStatus.COMPLETED) { "已存在任务或成片，请勿覆盖" }
    check(item.videoInputDigest == shot.videoInputDigest()) { "原分镜内容已变更，无法绑定旧任务" }
    val provider = VideoProviderType.entries.singleOrNull { it.id == item.videoProviderId && it != VideoProviderType.LOCAL_DEMO }
        ?: error("缺少原供应商信息，无法绑定任务")
    val resumed = shot.copy(providerId = provider.id, modelName = item.videoModel, status = ShotStatus.POLLING,
        remoteTaskId = taskId, remotePollEndpoint = "", remoteVideoUrl = "", progressPercent = 25,
        errorMessage = "", updatedAt = System.currentTimeMillis())
    check(dao.updateShotGeneration(resumed.toEntity(), expected = row) != null) { "分镜已变更，请刷新核对" }
    runCatching { BudgetLedgerCoordinator.clearAcceptedVideoTask(costLedgerFile, shot.id, taskId) }
}

/** Approval checks include outstanding calls across operations. The actual-cost view stays settled-only. */
internal suspend fun DramaRepository.projectBudgetUsageCny(projectId: String): Double = BudgetLedgerCoordinator.withLedgerLock {
    val id = projectId.trim()
    val actual = getProjectActualCostCny(id, strict = true)
    val pending = BudgetLedgerCoordinator.pendingReservations(costLedgerFile).filter { it.projectId == id }
    actual + pending.outstandingAfter(readActualCostLedgerEntriesImpl(strict = true)).sumOf { it.amountCny }
}

internal suspend fun DramaRepository.batchCostCny(operationId: String): Double = BudgetLedgerCoordinator.withLedgerLock {
    require(operationId.isNotBlank())
    val entries = readBudgetEntries().filter {
        it.operationId == operationId || it.batchOperationId == operationId
    }
    check(entries.all { it.amountCny.isFinite() && it.amountCny >= 0.0 }) { "批次账本金额无效" }
    val pending = BudgetLedgerCoordinator.pendingReservations(costLedgerFile)
        .filter { it.operationId == operationId || it.batchOperationId == operationId }
        .outstandingAfter(entries).sumOf { it.amountCny }
    entries.sumOf { it.amountCny } + pending
}

/** A fresh file-host URL must not turn a replay of the same local audio into a new paid job. */
internal class LocalLipSyncInput(val videoUrl: String, val audioHash: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LocalLipSyncInput>
}

internal suspend fun <T> withLipSyncInputIdentity(shot: StoryboardShot, audioPublicUrl: String, block: suspend () -> T): T {
    // Explicit URLs are themselves part of the original model request, independent of any local file.
    if (audioPublicUrl.isNotBlank()) return block()
    val hash = withContext(Dispatchers.IO) {
        val digest = HashingSource.sha256(File(shot.localAudioPath).source())
        digest.buffer().use { check(it.readAll(blackholeSink()) > 0L) { "本地配音文件为空" } }
        digest.hash.hex()
    }
    return withContext(LocalLipSyncInput(shot.remoteVideoUrl.trim(), hash)) { block() }
}

internal class ScriptRequestBudget(
    val checkpointDir: File? = null,
    val post: suspend (Double, String, String, suspend () -> HttpCallResult) -> HttpCallResult
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ScriptRequestBudget>
}

internal fun estimateModelRequestCny(chars: Int): Double = (chars.coerceAtLeast(0) * 0.000015).coerceAtLeast(0.02)

/** Agent tools install a stricter request gate. Other callers still settle every HTTP response. */
internal suspend fun <T> DramaRepository.withScriptBilling(projectId: String, block: suspend () -> T): T {
    val root = scriptCheckpointRoot()
    currentCoroutineContext()[ScriptRequestBudget]?.let { inherited ->
        return withContext(ScriptRequestBudget(root, inherited.post)) { block() }
    }
    val budget = ScriptRequestBudget(root) { amount, model, _, send ->
        withModelCallBudget(projectId, amount, "SCRIPT", model,
            accepted = { it.isSuccessful }, request = send)
    }
    return withContext(budget) { block() }
}

/** Use the same atomic reservations as media. Record an estimate only for a successful remote response. */
internal suspend fun <T> DramaRepository.withModelCallBudget(
    projectId: String,
    estimate: Double,
    stage: String,
    modelName: String,
    accepted: (T) -> Boolean = { true },
    beforeReserve: suspend () -> Unit = {},
    request: suspend () -> T
): T = withMediaBudgetReservation(projectId, estimate, stage, beforeReserve) { charge ->
    val response = request()
    if (accepted(response)) {
        charge(ActualCostLedgerEntry(
            id = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis(),
            projectId = projectId, shotId = "", providerId = "llm", providerName = stage,
            modelName = modelName, stage = stage, action = "MODEL_REQUEST",
            durationSeconds = 0, quantity = 1.0, unit = "request", amountCny = estimate,
            costBasis = "payload_size_estimate"
        ))
    }
    response
}
