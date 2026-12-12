package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.ResolvedCharacterVariant
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.VideoQualityInspector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

data class ShotPromptContext(
    val effectiveProject: DramaProject? = null,
    val continuityDirectives: String = "",
    val turnaroundCharacterIds: Set<String> = emptySet(),
    val customNegativePrompt: String = "",
    val moodboardUrl: String = "",
    val globalSeed: Long? = null,
    val resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap()
)

class BudgetExceededException(message: String) : IllegalStateException(message)

data class BudgetReservation(
    val id: String,
    val ledgerKey: String,
    val projectId: String,
    val amountCny: Double,
    val label: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * 统一的 `actual_cost_ledger.jsonl` 并发互斥锁与在途预算预留协调器。
 * 统一 VideoGenerationCoordinator 与 DramaRepositoryMediaDomain 的账本读写/清理锁，
 * 并通过原子化“校验+在途预留”消除并发预算硬熔断 TOCTOU 竞态。
 */
object BudgetLedgerCoordinator {
    val ledgerMutex: Mutex = Mutex()

    private object LockHeldKey : CoroutineContext.Key<LockHeldElement>
    private class LockHeldElement : AbstractCoroutineContextElement(LockHeldKey)

    private val activeReservations = LinkedHashMap<String, BudgetReservation>()
    private val ledgerVersions = ConcurrentHashMap<String, AtomicLong>()

    fun ledgerKey(file: File): String = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

    fun currentLedgerVersion(file: File): Long = ledgerVersions[ledgerKey(file)]?.get() ?: 0L

    fun bumpLedgerVersion(file: File): Long =
        ledgerVersions.computeIfAbsent(ledgerKey(file)) { AtomicLong(0L) }.incrementAndGet()

    suspend fun <T> withLedgerLock(block: suspend () -> T): T {
        if (coroutineContext[LockHeldKey] != null) {
            return block()
        }
        return ledgerMutex.withLock {
            withContext(LockHeldElement()) {
                block()
            }
        }
    }

    fun inFlightMonthlyCny(ledgerFile: File): Double {
        val key = ledgerKey(ledgerFile)
        return activeReservations.values.sumOf { reservation ->
            if (reservation.ledgerKey == key && reservation.amountCny.isFinite() && reservation.amountCny > 0.0) {
                reservation.amountCny
            } else {
                0.0
            }
        }
    }

    fun inFlightProjectCny(ledgerFile: File, projectId: String): Double {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty()) return 0.0
        val key = ledgerKey(ledgerFile)
        return activeReservations.values.sumOf { reservation ->
            if (reservation.ledgerKey == key &&
                reservation.projectId == cleanProjectId &&
                reservation.amountCny.isFinite() &&
                reservation.amountCny > 0.0
            ) {
                reservation.amountCny
            } else {
                0.0
            }
        }
    }

    suspend fun reserveBudget(
        ledgerFile: File,
        projectId: String,
        estimatedCostCny: Double,
        label: String,
        checkBudget: suspend () -> Unit
    ): BudgetReservation = withLedgerLock {
        checkBudget()
        val safeAmount = if (estimatedCostCny.isFinite() && estimatedCostCny > 0.0) {
            estimatedCostCny
        } else {
            0.0
        }
        val reservation = BudgetReservation(
            id = UUID.randomUUID().toString(),
            ledgerKey = ledgerKey(ledgerFile),
            projectId = projectId.trim(),
            amountCny = safeAmount,
            label = label
        )
        if (safeAmount > 0.0) {
            activeReservations[reservation.id] = reservation
        }
        reservation
    }

    suspend fun releaseReservation(reservationId: String) {
        if (reservationId.isBlank()) return
        withLedgerLock {
            activeReservations.remove(reservationId)
        }
    }

    internal fun settleReservationLocked(ledgerFile: File, reservationId: String?) {
        if (!reservationId.isNullOrBlank()) {
            activeReservations.remove(reservationId)
        }
        bumpLedgerVersion(ledgerFile)
    }

    internal suspend fun clearAllReservationsForTest(ledgerFile: File? = null) {
        withLedgerLock {
            if (ledgerFile == null) {
                activeReservations.clear()
            } else {
                val key = ledgerKey(ledgerFile)
                activeReservations.entries.removeAll { it.value.ledgerKey == key }
            }
        }
    }
}

class VideoGenerationCoordinator(
    private val dao: DramaDao,
    private val configStore: SecureConfigStore,
    private val adapterRegistry: VideoModelAdapterRegistry,
    private val httpClient: OkHttpClient,
    private val shotsDir: File,
    private val imageHostUploader: ImageHostUploader? = ImageHostUploader(httpClient),
    private val circuitBreaker: ProviderCircuitBreaker = ProviderCircuitBreaker.shared
) {

    var shotPromptContextProvider: (suspend (projectId: String, shot: StoryboardShot, characters: List<CharacterAsset>, scene: SceneAsset?) -> ShotPromptContext)? = null
    var shotBudgetGuard: (suspend (projectId: String, providerType: VideoProviderType, durationSeconds: Int) -> Unit)? = null
    var projectVideoRoutingProvider: (suspend (String) -> ProjectModelRoutingConfig?)? = null

    internal var retryDelayAction: suspend (Long) -> Unit = { delay(it) }
    internal var retryJitterProvider: (Long) -> Long = { baseDelayMs ->
        val maxJitterMs = (baseDelayMs * RATE_LIMIT_JITTER_RATIO)
            .toLong()
            .coerceIn(MIN_RATE_LIMIT_JITTER_MS, MAX_RATE_LIMIT_JITTER_MS)
        Random.nextLong(0L, maxJitterMs + 1L)
    }

    private class VideoQualityException(
        val reportReason: String
    ) : IOException("下载视频质检失败：$reportReason")

    private class ImageHostConfigCache {
        var loaded: Boolean = false
        var config: ImageHostConfig? = null
    }

    private data class ResolvedFrameUrls(
        val shot: StoryboardShot,
        val firstFrameUrl: String,
        val lastFrameUrl: String
    )

    private class DynamicConcurrencyGate(initialLimit: Int) {
        private val lock = Any()
        private var limit: Int = initialLimit
        private var activeCount: Int = 0
        private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

        fun getLimit(): Int = synchronized(lock) { limit }

        fun getActiveCount(): Int = synchronized(lock) { activeCount }

        fun setLimit(newLimit: Int) {
            val toComplete = mutableListOf<CompletableDeferred<Unit>>()
            synchronized(lock) {
                limit = newLimit
                while (activeCount < limit && waiters.isNotEmpty()) {
                    val waiter = waiters.removeFirst()
                    if (waiter.isActive) {
                        activeCount++
                        toComplete.add(waiter)
                    }
                }
            }
            toComplete.forEach { it.complete(Unit) }
        }

        suspend fun <T> withPermit(block: suspend () -> T): T {
            acquire()
            return try {
                block()
            } finally {
                release()
            }
        }

        private suspend fun acquire() {
            val waiter: CompletableDeferred<Unit> = synchronized(lock) {
                if (activeCount < limit && waiters.isEmpty()) {
                    activeCount++
                    return
                }
                CompletableDeferred<Unit>().also { waiters.addLast(it) }
            }
            try {
                waiter.await()
            } catch (ce: CancellationException) {
                val wasGranted = synchronized(lock) {
                    if (waiters.remove(waiter)) {
                        false
                    } else {
                        true
                    }
                }
                if (wasGranted) {
                    release()
                }
                throw ce
            }
        }

        private fun release() {
            var nextToComplete: CompletableDeferred<Unit>? = null
            synchronized(lock) {
                if (activeCount > 0) {
                    activeCount--
                }
                while (activeCount < limit && waiters.isNotEmpty()) {
                    val candidate = waiters.removeFirst()
                    if (candidate.isActive) {
                        activeCount++
                        nextToComplete = candidate
                        break
                    }
                }
            }
            nextToComplete?.complete(Unit)
        }
    }

    private val concurrencyGate = DynamicConcurrencyGate(DEFAULT_MAX_CONCURRENCY)

    internal val downloadClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .readTimeout(180, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS)
            .build()
    }

    private val sidecarRootDir: File = shotsDir.parentFile ?: shotsDir
    private val characterVariantStore: CharacterVariantStore = CharacterVariantStore(sidecarRootDir)
    private val characterTurnaroundsDir: File = File(sidecarRootDir, "character_turnarounds")
    private val costLedgerFile = File(sidecarRootDir, "actual_cost_ledger.jsonl")
    private val costLedgerJson = Json { encodeDefaults = true }

    fun setMaxConcurrency(limit: Int) {
        val clamped = limit.coerceIn(MIN_MAX_CONCURRENCY, MAX_MAX_CONCURRENCY)
        concurrencyGate.setLimit(clamped)
    }

    fun getMaxConcurrency(): Int = concurrencyGate.getLimit()

    internal fun activeConcurrencyCount(): Int = concurrencyGate.getActiveCount()

    fun composeConsistencyPrompt(
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null,
        providerType: VideoProviderType = VideoProviderType.SEEDANCE
    ): String {
        return PromptCompiler.compileVideoPrompt(
            providerType = providerType,
            project = project,
            shot = shot,
            characters = characters,
            scene = scene
        )
    }

    suspend fun generateShot(
        shotId: String,
        forceNewSubmit: Boolean = false,
        enableFailover: Boolean = true
    ): Result<StoryboardShot> {
        val shotEntity = dao.getShot(shotId)
            ?: return Result.failure(IllegalArgumentException("未找到分镜 $shotId"))
        val shot = shotEntity.toDomain()
        val project = dao.getProject(shot.projectId)?.toDomain()
            ?: return Result.failure(IllegalArgumentException("未找到所属短剧项目"))
        val characters = dao.getCharacters(project.id).map { it.toDomain() }
        val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }

        val projectRouting = projectVideoRoutingProvider?.let { provider ->
            try {
                provider(shot.projectId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }
        val routedProviderId = projectRouting?.videoProviderId?.trim()?.takeIf { it.isNotBlank() }
            ?: shot.providerId
        val basePrimaryConfig = configStore.getProviderConfig(routedProviderId)
        val primaryConfig = basePrimaryConfig.copy(
            modelName = projectRouting?.videoModelName?.trim()?.takeIf { it.isNotBlank() }
                ?: basePrimaryConfig.modelName,
            defaultResolution = projectRouting?.videoResolution?.trim()?.takeIf { it.isNotBlank() }
                ?: basePrimaryConfig.defaultResolution
        )
        if (!primaryConfig.isReadyForRemote()) {
            val errMsg = "${primaryConfig.providerType.displayName} 未配置 API Key，请前往「模型与我」填写或切换为本地演练引擎"
            val failed = shot.copy(status = ShotStatus.FAILED, errorMessage = errMsg, updatedAt = System.currentTimeMillis())
            dao.upsertShot(failed.toEntity())
            logEvent(primaryConfig.providerType.displayName, shotId, "VALIDATE", 0, false, errMsg)
            return Result.failure(IllegalStateException(errMsg))
        }

        val rawPromptContext = shotPromptContextProvider?.let { provider ->
            try {
                provider(project.id, shot, characters, scene)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }
        val resolvedCharacterVariants = resolveCharacterVariantsForShot(
            projectId = project.id,
            shot = shot,
            characters = characters,
            preResolved = rawPromptContext?.resolvedCharacterVariants.orEmpty()
        )
        val effectiveTurnaroundIds = buildSet {
            addAll(rawPromptContext?.turnaroundCharacterIds.orEmpty())
            characters.forEach { char ->
                if (resolveCharacterTurnaroundFile(char.id) != null) {
                    add(char.id)
                }
            }
        }
        val promptContext = when {
            rawPromptContext != null -> rawPromptContext.copy(
                turnaroundCharacterIds = effectiveTurnaroundIds,
                resolvedCharacterVariants = resolvedCharacterVariants
            )
            resolvedCharacterVariants.isNotEmpty() || effectiveTurnaroundIds.isNotEmpty() -> ShotPromptContext(
                turnaroundCharacterIds = effectiveTurnaroundIds,
                resolvedCharacterVariants = resolvedCharacterVariants
            )
            else -> null
        }
        val hostConfigCache = ImageHostConfigCache()
        val baseReferenceImageUrls = collectReferenceImageUrls(
            shot = shot,
            characters = characters,
            scene = scene,
            hostConfigCache = hostConfigCache,
            resolvedCharacterVariants = resolvedCharacterVariants
        )
        val moodboardUrl = promptContext?.moodboardUrl?.trim().orEmpty()
        val referenceImageUrls = if (
            moodboardUrl.isNotEmpty() &&
            isHttpUrl(moodboardUrl) &&
            moodboardUrl !in baseReferenceImageUrls
        ) {
            (baseReferenceImageUrls + moodboardUrl).take(MAX_REFERENCE_IMAGES)
        } else {
            baseReferenceImageUrls
        }

        return concurrencyGate.withPermit {
            val preRoutedFallback = if (
                enableFailover &&
                primaryConfig.providerType != VideoProviderType.LOCAL_DEMO &&
                !circuitBreaker.isAllowingRequest(primaryConfig.providerType.id)
            ) {
                selectFallbackConfig(primaryConfig, requireHealthy = true)
            } else {
                null
            }

            val activeConfig = preRoutedFallback ?: primaryConfig
            val activeForceNewSubmit = if (preRoutedFallback != null) true else forceNewSubmit
            val activeSubmissionAction = if (preRoutedFallback != null) "CIRCUIT_FAILOVER_SUBMIT" else "SUBMIT"

            if (preRoutedFallback != null) {
                logEvent(
                    providerName = preRoutedFallback.providerType.displayName,
                    shotId = shotId,
                    action = "CIRCUIT_ROUTING",
                    httpCode = 0,
                    success = true,
                    message = "主引擎 ${primaryConfig.providerType.displayName} 处于冷却熔断，直接路由至健康备用引擎 ${preRoutedFallback.providerType.displayName}"
                )
            }

            var effectiveShot = shot
            var firstFrame = shot.firstFrameUrl.trim()
            var lastFrame = shot.lastFrameUrl.trim()
            var shotForPrompt = effectiveShot.copy(
                firstFrameUrl = firstFrame,
                lastFrameUrl = lastFrame
            )

            try {
                val resolvedFrames = if (activeConfig.providerType != VideoProviderType.LOCAL_DEMO) {
                    prepareRemoteFrameUrls(
                        shot = shot,
                        providerName = activeConfig.providerType.displayName,
                        hostConfigCache = hostConfigCache
                    )
                } else {
                    ResolvedFrameUrls(
                        shot = shot,
                        firstFrameUrl = firstFrame,
                        lastFrameUrl = lastFrame
                    )
                }
                effectiveShot = resolvedFrames.shot
                firstFrame = resolvedFrames.firstFrameUrl
                lastFrame = resolvedFrames.lastFrameUrl
                shotForPrompt = effectiveShot.copy(
                    firstFrameUrl = firstFrame,
                    lastFrameUrl = lastFrame
                )
                val done = executeWithConfig(
                    project = project,
                    shot = effectiveShot,
                    shotForPrompt = shotForPrompt,
                    characters = characters,
                    scene = scene,
                    firstFrame = firstFrame,
                    lastFrame = lastFrame,
                    referenceImageUrls = referenceImageUrls,
                    config = activeConfig,
                    forceNewSubmit = activeForceNewSubmit,
                    submissionAction = activeSubmissionAction,
                    promptContext = promptContext
                )
                Result.success(done)
            } catch (e: CancellationException) {
                circuitBreaker.releaseHalfOpenProbe(activeConfig.providerType.id)
                throw e
            } catch (e: BudgetExceededException) {
                circuitBreaker.releaseHalfOpenProbe(activeConfig.providerType.id)
                val msg = sanitizeErrorMessage(e.message ?: "已超出项目预算上限，停止提交云端视频任务")
                val latestShot = dao.getShot(shotId)?.toDomain() ?: effectiveShot
                val failed = latestShot.copy(
                    status = ShotStatus.FAILED,
                    progressPercent = 0,
                    errorMessage = msg,
                    updatedAt = System.currentTimeMillis()
                )
                dao.upsertShot(failed.toEntity())
                logEvent(activeConfig.providerType.displayName, shotId, "BUDGET_GUARD", 0, false, msg)
                Result.failure(e)
            } catch (primaryError: Exception) {
                val httpCode = (primaryError as? AdapterException)?.httpCode ?: 0
                val raw = (primaryError as? AdapterException)?.rawBody.orEmpty()
                val msg = primaryError.message ?: "视频生成异常"
                recordFatalCircuitFailureIfNeeded(activeConfig, primaryError)
                logEvent(activeConfig.providerType.displayName, shotId, "ERROR", httpCode, false, msg, raw)

                val shouldFailover = primaryError is IOException ||
                    httpCode == 408 ||
                    circuitBreaker.isFatalCircuitFailure(httpCode.takeIf { it > 0 }, msg)
                val excludedIds = if (preRoutedFallback != null) {
                    setOf(primaryConfig.providerType.id, activeConfig.providerType.id)
                } else {
                    setOf(activeConfig.providerType.id)
                }
                val fallbackConfig = if (enableFailover && shouldFailover && activeConfig.providerType != VideoProviderType.LOCAL_DEMO) {
                    selectFallbackConfig(
                        primaryConfig = activeConfig,
                        requireHealthy = true,
                        excludedProviderIds = excludedIds
                    )
                } else {
                    null
                }

                if (fallbackConfig != null) {
                    logEvent(
                        providerName = fallbackConfig.providerType.displayName,
                        shotId = shotId,
                        action = "FAILOVER",
                        httpCode = 0,
                        success = true,
                        message = "主引擎 ${activeConfig.providerType.displayName} 失败，自动切换至 ${fallbackConfig.providerType.displayName}"
                    )
                    return@withPermit try {
                        val latestShot = dao.getShot(shotId)?.toDomain() ?: effectiveShot
                        val fallbackDone = executeWithConfig(
                            project = project,
                            shot = latestShot,
                            shotForPrompt = shotForPrompt,
                            characters = characters,
                            scene = scene,
                            firstFrame = firstFrame,
                            lastFrame = lastFrame,
                            referenceImageUrls = referenceImageUrls,
                            config = fallbackConfig,
                            forceNewSubmit = true,
                            submissionAction = "FAILOVER_SUBMIT",
                            promptContext = promptContext
                        )
                        Result.success(fallbackDone)
                    } catch (ce: CancellationException) {
                        circuitBreaker.releaseHalfOpenProbe(fallbackConfig.providerType.id)
                        throw ce
                    } catch (e: BudgetExceededException) {
                        circuitBreaker.releaseHalfOpenProbe(fallbackConfig.providerType.id)
                        val budgetMsg = sanitizeErrorMessage(e.message ?: "已超出项目预算上限，停止提交云端视频任务")
                        val latestShot = dao.getShot(shotId)?.toDomain() ?: effectiveShot
                        val failed = latestShot.copy(
                            status = ShotStatus.FAILED,
                            progressPercent = 0,
                            errorMessage = budgetMsg,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.upsertShot(failed.toEntity())
                        logEvent(fallbackConfig.providerType.displayName, shotId, "BUDGET_GUARD", 0, false, budgetMsg)
                        Result.failure(e)
                    } catch (fallbackError: Exception) {
                        val fbHttpCode = (fallbackError as? AdapterException)?.httpCode ?: 0
                        val fbRaw = (fallbackError as? AdapterException)?.rawBody.orEmpty()
                        val fbMsg = sanitizeErrorMessage(fallbackError.message ?: "备用引擎视频生成异常")
                        recordFatalCircuitFailureIfNeeded(fallbackConfig, fallbackError)
                        val latestShot = dao.getShot(shotId)?.toDomain() ?: effectiveShot
                        val failed = latestShot.copy(
                            status = ShotStatus.FAILED,
                            progressPercent = 0,
                            errorMessage = fbMsg,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.upsertShot(failed.toEntity())
                        logEvent(fallbackConfig.providerType.displayName, shotId, "ERROR", fbHttpCode, false, fbMsg, fbRaw)
                        Result.failure(fallbackError)
                    }
                }

                if (primaryError is VideoQualityException) {
                    logEvent(
                        providerName = activeConfig.providerType.displayName,
                        shotId = shotId,
                        action = "QUALITY_RETRY",
                        httpCode = 0,
                        success = true,
                        message = "无可用备用引擎，同引擎重新生成一次：${primaryError.reportReason}"
                    )
                    return@withPermit try {
                        val latestShot = dao.getShot(shotId)?.toDomain() ?: effectiveShot
                        val retryDone = executeWithConfig(
                            project = project,
                            shot = latestShot,
                            shotForPrompt = shotForPrompt,
                            characters = characters,
                            scene = scene,
                            firstFrame = firstFrame,
                            lastFrame = lastFrame,
                            referenceImageUrls = referenceImageUrls,
                            config = activeConfig,
                            forceNewSubmit = true,
                            submissionAction = "QUALITY_RETRY_SUBMIT",
                            promptContext = promptContext
                        )
                        Result.success(retryDone)
                    } catch (ce: CancellationException) {
                        circuitBreaker.releaseHalfOpenProbe(activeConfig.providerType.id)
                        throw ce
                    } catch (e: BudgetExceededException) {
                        circuitBreaker.releaseHalfOpenProbe(activeConfig.providerType.id)
                        val budgetMsg = sanitizeErrorMessage(e.message ?: "已超出项目预算上限，停止提交云端视频任务")
                        val latestShot = dao.getShot(shotId)?.toDomain() ?: effectiveShot
                        val failed = latestShot.copy(
                            status = ShotStatus.FAILED,
                            progressPercent = 0,
                            errorMessage = budgetMsg,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.upsertShot(failed.toEntity())
                        logEvent(activeConfig.providerType.displayName, shotId, "BUDGET_GUARD", 0, false, budgetMsg)
                        Result.failure(e)
                    } catch (retryError: Exception) {
                        val retryHttpCode = (retryError as? AdapterException)?.httpCode ?: 0
                        val retryRaw = (retryError as? AdapterException)?.rawBody.orEmpty()
                        val retryMsg = sanitizeErrorMessage(retryError.message ?: "同引擎质检重试失败")
                        recordFatalCircuitFailureIfNeeded(activeConfig, retryError)
                        val latestShot = dao.getShot(shotId)?.toDomain() ?: effectiveShot
                        val failed = latestShot.copy(
                            status = ShotStatus.FAILED,
                            progressPercent = 0,
                            errorMessage = retryMsg,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.upsertShot(failed.toEntity())
                        logEvent(activeConfig.providerType.displayName, shotId, "ERROR", retryHttpCode, false, retryMsg, retryRaw)
                        Result.failure(retryError)
                    }
                }

                val latestShot = dao.getShot(shotId)?.toDomain() ?: effectiveShot
                val failed = latestShot.copy(
                    status = ShotStatus.FAILED,
                    progressPercent = 0,
                    errorMessage = sanitizeErrorMessage(msg),
                    updatedAt = System.currentTimeMillis()
                )
                dao.upsertShot(failed.toEntity())
                Result.failure(primaryError)
            }
        }
    }

    private suspend fun resolveCharacterVariantsForShot(
        projectId: String,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        preResolved: Map<String, ResolvedCharacterVariant>
    ): Map<String, ResolvedCharacterVariant> {
        if (characters.isEmpty()) return preResolved
        val episodeNumber = try {
            dao.getEpisode(shot.episodeId)?.episodeNumber ?: 1
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            1
        }
        val merged = LinkedHashMap<String, ResolvedCharacterVariant>(preResolved)
        for (character in characters) {
            if (character.id in merged || character.id.trim() in merged) continue
            val resolved = try {
                withContext(Dispatchers.IO) {
                    characterVariantStore.resolveForShot(
                        projectId = projectId,
                        characterId = character.id,
                        episodeNumber = episodeNumber,
                        shotId = shot.id
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            if (resolved != null) {
                merged[character.id] = resolved
            }
        }
        return merged
    }

    private fun resolveCharacterTurnaroundFile(characterId: String): File? {
        if (characterId.isBlank()) return null
        val safeCharId = characterId.trim()
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .ifBlank { "character" }
        val file = File(characterTurnaroundsDir, "$safeCharId.png")
        return file.takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    internal suspend fun collectReferenceImageUrls(
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?
    ): List<String> = collectReferenceImageUrls(
        shot = shot,
        characters = characters,
        scene = scene,
        hostConfigCache = ImageHostConfigCache(),
        resolvedCharacterVariants = resolveCharacterVariantsForShot(
            projectId = shot.projectId,
            shot = shot,
            characters = characters,
            preResolved = emptyMap()
        )
    )

    private suspend fun collectReferenceImageUrls(
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?,
        hostConfigCache: ImageHostConfigCache,
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap()
    ): List<String> {
        val sceneUrl = if (scene != null) {
            (resolvePublicUrl(scene.referenceImageUrl, hostConfigCache)
                ?: resolvePublicUrl(scene.localImagePath, hostConfigCache))
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val maxCharacterSlots = if (sceneUrl != null) {
            (MAX_REFERENCE_IMAGES - 1).coerceAtLeast(0)
        } else {
            MAX_REFERENCE_IMAGES
        }

        val collected = LinkedHashSet<String>()
        val charById = characters.associateBy { it.id }
        val shotCharacters = shot.characterIds.distinct().mapNotNull { charById[it] }
        for (character in shotCharacters) {
            if (collected.size >= maxCharacterSlots) break
            val variant = resolvedCharacterVariants[character.id]
                ?: resolvedCharacterVariants[character.id.trim()]
            val turnaroundPath = resolveCharacterTurnaroundFile(character.id)?.absolutePath.orEmpty()
            val resolved = (
                variant?.preferredImageUrl?.takeIf { it.isNotBlank() }
                    ?.let { resolvePublicUrl(it, hostConfigCache) }
                    ?: variant?.preferredImagePath?.takeIf { it.isNotBlank() }
                        ?.let { resolvePublicUrl(it, hostConfigCache) }
                    ?: resolvePublicUrl(character.referenceImageUrl, hostConfigCache)
                    ?: turnaroundPath.takeIf { it.isNotBlank() }
                        ?.let { resolvePublicUrl(it, hostConfigCache) }
                )
            if (!resolved.isNullOrBlank()) {
                collected.add(resolved)
            }
        }

        if (sceneUrl != null && collected.size < MAX_REFERENCE_IMAGES) {
            collected.add(sceneUrl)
        }

        return collected.take(MAX_REFERENCE_IMAGES)
    }

    private suspend fun resolvePublicUrl(
        rawCandidate: String,
        hostConfigCache: ImageHostConfigCache
    ): String? {
        val trimmed = rawCandidate.trim()
        if (trimmed.isBlank()) return null
        if (isHttpUrl(trimmed)) return trimmed
        val uploader = imageHostUploader ?: return null
        val localFile = resolveExistingLocalFile(trimmed) ?: return null
        if (!hostConfigCache.loaded) {
            hostConfigCache.config = try {
                configStore.getImageHostConfig()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            hostConfigCache.loaded = true
        }
        val hostCfg = hostConfigCache.config ?: return null
        if (!isImageHostReady(hostCfg)) return null
        return try {
            val uploaded = uploader.uploadImage(hostCfg, localFile).trim()
            uploaded.takeIf { isHttpUrl(it) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun prepareRemoteFrameUrls(
        shot: StoryboardShot,
        providerName: String,
        hostConfigCache: ImageHostConfigCache
    ): ResolvedFrameUrls {
        val rawFirst = shot.firstFrameUrl.trim()
        val rawKeyframe = shot.keyframeLocalPath.trim()
        val rawLast = shot.lastFrameUrl.trim()

        var uploadedFirstFrameUrl: String? = null
        val resolvedFirstFrame = when {
            rawFirst.isNotBlank() && isHttpUrl(rawFirst) -> rawFirst
            rawFirst.isNotBlank() -> {
                val uploaded = resolvePublicUrl(rawFirst, hostConfigCache)
                    ?: if (rawKeyframe.isNotBlank() && rawKeyframe != rawFirst) {
                        resolvePublicUrl(rawKeyframe, hostConfigCache)
                    } else {
                        null
                    }
                if (!uploaded.isNullOrBlank()) {
                    uploadedFirstFrameUrl = uploaded
                    uploaded
                } else {
                    logEvent(
                        providerName = providerName,
                        shotId = shot.id,
                        action = "FRAME_UPLOAD",
                        httpCode = 0,
                        success = false,
                        message = "本地首帧无法自动上传至公网图床，已置空避免透传本地路径"
                    )
                    ""
                }
            }
            rawKeyframe.isNotBlank() -> {
                val uploaded = resolvePublicUrl(rawKeyframe, hostConfigCache)
                if (!uploaded.isNullOrBlank()) {
                    uploadedFirstFrameUrl = uploaded
                    uploaded
                } else {
                    logEvent(
                        providerName = providerName,
                        shotId = shot.id,
                        action = "FRAME_UPLOAD",
                        httpCode = 0,
                        success = false,
                        message = "本地关键帧无法自动上传至公网图床，已置空避免透传本地路径"
                    )
                    ""
                }
            }
            else -> ""
        }

        var uploadedLastFrameUrl: String? = null
        val resolvedLastFrame = when {
            rawLast.isNotBlank() && isHttpUrl(rawLast) -> rawLast
            rawLast.isNotBlank() -> {
                val uploaded = resolvePublicUrl(rawLast, hostConfigCache)
                if (!uploaded.isNullOrBlank()) {
                    uploadedLastFrameUrl = uploaded
                    uploaded
                } else {
                    logEvent(
                        providerName = providerName,
                        shotId = shot.id,
                        action = "FRAME_UPLOAD",
                        httpCode = 0,
                        success = false,
                        message = "本地尾帧无法自动上传至公网图床，已置空避免透传本地路径"
                    )
                    ""
                }
            }
            else -> ""
        }

        val updatedShot = if (uploadedFirstFrameUrl != null || uploadedLastFrameUrl != null) {
            val persisted = shot.copy(
                firstFrameUrl = uploadedFirstFrameUrl ?: shot.firstFrameUrl,
                lastFrameUrl = uploadedLastFrameUrl ?: shot.lastFrameUrl,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertShot(persisted.toEntity())
            logEvent(
                providerName = providerName,
                shotId = shot.id,
                action = "FRAME_UPLOAD",
                httpCode = 200,
                success = true,
                message = "已自动上传本地首尾帧至公网图床并回写分镜"
            )
            persisted
        } else {
            shot
        }

        return ResolvedFrameUrls(
            shot = updatedShot,
            firstFrameUrl = resolvedFirstFrame,
            lastFrameUrl = resolvedLastFrame
        )
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun isImageHostReady(hostCfg: ImageHostConfig): Boolean =
        hostCfg.mode == ImageHostMode.LITTERBOX_FREE || hostCfg.uploadUrl.isNotBlank()

    private fun resolveExistingLocalFile(path: String): File? {
        val trimmed = path.trim()
        if (trimmed.isBlank() || isHttpUrl(trimmed)) return null
        val normalized = if (trimmed.startsWith("file://", ignoreCase = true)) {
            trimmed.removePrefix("file://")
        } else {
            trimmed
        }
        val file = File(normalized)
        return file.takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    private suspend fun selectFallbackConfig(
        primaryConfig: VideoModelConfig,
        requireHealthy: Boolean = false,
        excludedProviderIds: Set<String> = emptySet()
    ): VideoModelConfig? {
        val candidates = configStore.getVideoConfigs().filter { candidate ->
            candidate.enabled &&
                candidate.isReadyForRemote() &&
                candidate.providerType != VideoProviderType.LOCAL_DEMO &&
                candidate.providerType != primaryConfig.providerType &&
                candidate.providerType.id !in excludedProviderIds &&
                runCatching { adapterRegistry.get(candidate.providerType) }.isSuccess
        }
        val healthy = candidates.firstOrNull { candidate ->
            circuitBreaker.isAllowingRequest(candidate.providerType.id)
        }
        return if (requireHealthy) healthy else (healthy ?: candidates.firstOrNull())
    }

    private fun recordFatalCircuitFailureIfNeeded(config: VideoModelConfig, error: Throwable) {
        if (error is BudgetExceededException) return
        if (config.providerType == VideoProviderType.LOCAL_DEMO) return
        val httpCode = (error as? AdapterException)?.httpCode
        val errorMsg = error.message.orEmpty()
        if (circuitBreaker.isFatalCircuitFailure(httpCode, errorMsg)) {
            circuitBreaker.recordFatalFailure(
                providerId = config.providerType.id,
                reason = sanitizeErrorMessage(errorMsg.ifBlank { error.javaClass.simpleName })
            )
        } else {
            circuitBreaker.releaseHalfOpenProbe(config.providerType.id)
        }
    }

    private suspend fun executeWithConfig(
        project: DramaProject,
        shot: StoryboardShot,
        shotForPrompt: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?,
        firstFrame: String,
        lastFrame: String,
        referenceImageUrls: List<String>,
        config: VideoModelConfig,
        forceNewSubmit: Boolean,
        submissionAction: String = "SUBMIT",
        promptContext: ShotPromptContext? = null
    ): StoryboardShot {
        val shotId = shot.id
        val adapter = adapterRegistry.get(config.providerType)
        val effectiveProject = promptContext?.effectiveProject ?: project
        val compiled = PromptCompiler.compileShotPrompt(
            providerType = config.providerType,
            project = effectiveProject,
            shot = shotForPrompt,
            characters = characters,
            scene = scene,
            customNegativePrompt = promptContext?.customNegativePrompt.orEmpty(),
            turnaroundCharacterIds = promptContext?.turnaroundCharacterIds.orEmpty(),
            continuityDirectives = promptContext?.continuityDirectives.orEmpty(),
            resolvedCharacterVariants = promptContext?.resolvedCharacterVariants.orEmpty()
        )
        val safeFirstFrame = if (config.providerType == VideoProviderType.LOCAL_DEMO) {
            firstFrame
        } else {
            firstFrame.takeIf { isHttpUrl(it) }.orEmpty()
        }
        val safeLastFrame = if (config.providerType == VideoProviderType.LOCAL_DEMO) {
            lastFrame
        } else {
            lastFrame.takeIf { isHttpUrl(it) }.orEmpty()
        }
        val request = VideoGenerationRequest(
            shotId = shot.id,
            prompt = compiled.prompt,
            negativePrompt = compiled.negativePrompt,
            aspectRatio = effectiveProject.aspectRatio,
            durationSeconds = shot.durationSeconds,
            resolution = config.defaultResolution,
            firstFrameUrl = safeFirstFrame,
            lastFrameUrl = safeLastFrame,
            dialogueOverlay = shot.dialogue,
            shotLabel = "镜${shot.shotIndex} · ${shot.scale.label} · ${shot.cameraMovement.label}",
            accentColor = effectiveProject.coverColorStart,
            secondaryColor = effectiveProject.coverColorEnd,
            generateAudio = config.providerType == VideoProviderType.SEEDANCE && shot.localAudioPath.isBlank(),
            referenceImageUrls = referenceImageUrls,
            keyframeLocalPath = shot.keyframeLocalPath,
            cameraMovement = shot.cameraMovement.name,
            seed = promptContext?.globalSeed
        )

        val canResumePolling = !forceNewSubmit &&
            shot.status in setOf(ShotStatus.POLLING, ShotStatus.DOWNLOADING) &&
            shot.remoteTaskId.isNotBlank() &&
            config.providerType != VideoProviderType.LOCAL_DEMO

        var current = shot.copy(
            status = if (canResumePolling) ShotStatus.POLLING else ShotStatus.SUBMITTING,
            progressPercent = if (canResumePolling) shot.progressPercent.coerceAtLeast(25) else 10,
            errorMessage = "",
            providerId = config.providerType.id,
            modelName = config.modelName,
            remoteTaskId = if (canResumePolling) shot.remoteTaskId else "",
            remotePollEndpoint = if (canResumePolling) shot.remotePollEndpoint else "",
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(current.toEntity())

        try {
            val submission = if (canResumePolling) {
                logEvent(
                    providerName = config.providerType.displayName,
                    shotId = shotId,
                    action = "RESUME",
                    httpCode = 200,
                    success = true,
                    message = "断点续接轮询 taskId=${shot.remoteTaskId}"
                )
                VideoTaskSubmission(
                    taskId = shot.remoteTaskId,
                    pollEndpointHint = shot.remotePollEndpoint
                )
            } else {
                val estimatedCost = shotCostCny(config.providerType, shot.durationSeconds)
                val guard = shotBudgetGuard
                var budgetReservation: BudgetReservation? = if (guard != null) {
                    BudgetLedgerCoordinator.reserveBudget(
                        ledgerFile = costLedgerFile,
                        projectId = project.id,
                        estimatedCostCny = estimatedCost,
                        label = "视频生成(${config.providerType.shortBadge})"
                    ) {
                        guard.invoke(
                            project.id,
                            config.providerType,
                            billableDurationSeconds(config.providerType, shot.durationSeconds)
                        )
                    }
                } else {
                    null
                }
                val sub = try {
                    executeWithRateLimitRetry(
                        providerName = config.providerType.displayName,
                        shotId = shotId,
                        action = "SUBMIT",
                        onAttemptSuccess = { attempt, acceptedSubmission ->
                            recordActualCost(
                                shot = shot,
                                config = config,
                                action = if (attempt == 1) submissionAction else "${submissionAction}_RETRY",
                                attempt = attempt,
                                outcome = "SUCCEEDED",
                                httpCode = 200,
                                taskId = acceptedSubmission.taskId,
                                reservationIdToSettle = budgetReservation?.id
                            )
                        },
                        onAttemptFailure = { attempt, error ->
                            val rateLimited = isRateLimitOrTransientOverload(error)
                            recordActualCost(
                                shot = shot,
                                config = config,
                                action = if (attempt == 1) submissionAction else "${submissionAction}_RETRY",
                                attempt = attempt,
                                outcome = if (rateLimited) "RATE_LIMITED" else "FAILED",
                                httpCode = (error as? AdapterException)?.httpCode ?: 0,
                                errorMessage = error.message.orEmpty()
                            )
                        }
                    ) {
                        adapter.submitTask(config, request)
                    }
                } finally {
                    val toRelease = budgetReservation
                    budgetReservation = null
                    if (toRelease != null) {
                        withContext(NonCancellable) {
                            BudgetLedgerCoordinator.releaseReservation(toRelease.id)
                        }
                    }
                }
                logEvent(
                    providerName = config.providerType.displayName,
                    shotId = shotId,
                    action = "SUBMIT",
                    httpCode = 200,
                    success = true,
                    message = "任务已提交 taskId=${sub.taskId}",
                    rawSnippet = sub.rawResponse
                )
                current = current.copy(
                    status = ShotStatus.POLLING,
                    progressPercent = 25,
                    remoteTaskId = sub.taskId,
                    remotePollEndpoint = sub.pollEndpointHint,
                    updatedAt = System.currentTimeMillis()
                )
                dao.upsertShot(current.toEntity())
                sub
            }

            var finalVideoUrl = submission.immediateVideoUrl
            if (finalVideoUrl.isBlank()) {
                val maxAttempts = config.maxPollAttempts.coerceIn(1, MAX_POLL_ATTEMPTS)
                var attempt = 0
                while (attempt < maxAttempts) {
                    coroutineContext.ensureActive()
                    attempt++
                    val pollResult = executeWithRateLimitRetry(
                        providerName = config.providerType.displayName,
                        shotId = shotId,
                        action = "POLL"
                    ) {
                        adapter.pollStatus(config, submission)
                    }
                    when (pollResult.phase) {
                        RemoteTaskPhase.SUCCEEDED -> {
                            if (pollResult.videoUrl.isBlank()) {
                                throw AdapterException(
                                    200,
                                    "云端渲染完成但未返回视频下载地址",
                                    pollResult.rawResponse
                                )
                            }
                            finalVideoUrl = pollResult.videoUrl
                            logEvent(
                                providerName = config.providerType.displayName,
                                shotId = shotId,
                                action = "POLL",
                                httpCode = 200,
                                success = true,
                                message = "云端渲染完成(第${attempt}次轮询)",
                                rawSnippet = pollResult.rawResponse
                            )
                            break
                        }

                        RemoteTaskPhase.FAILED -> {
                            throw AdapterException(422, pollResult.errorMessage, pollResult.rawResponse)
                        }

                        RemoteTaskPhase.PENDING, RemoteTaskPhase.PROCESSING -> {
                            current = current.copy(
                                progressPercent = pollResult.progressPercent.coerceIn(25, 90),
                                updatedAt = System.currentTimeMillis()
                            )
                            dao.upsertShot(current.toEntity())
                            if (attempt < maxAttempts) {
                                delay(config.pollIntervalMs.coerceIn(MIN_POLL_INTERVAL_MS, MAX_POLL_INTERVAL_MS))
                            }
                        }
                    }
                }
            }

            if (finalVideoUrl.isBlank()) {
                throw IllegalStateException("轮询超时或未返回视频地址")
            }

            val isLocalUri = config.providerType == VideoProviderType.LOCAL_DEMO ||
                finalVideoUrl.startsWith("/") ||
                finalVideoUrl.startsWith("file://")
            val localFile = if (isLocalUri) {
                File(finalVideoUrl.removePrefix("file://"))
            } else {
                current = current.copy(
                    status = ShotStatus.DOWNLOADING,
                    progressPercent = 92,
                    remoteVideoUrl = finalVideoUrl,
                    updatedAt = System.currentTimeMillis()
                )
                dao.upsertShot(current.toEntity())
                downloadMp4ToLocal(finalVideoUrl, shot.id)
            }

            val qualityReport = withContext(Dispatchers.IO) {
                VideoQualityInspector.inspect(
                    videoFile = localFile,
                    minBytes = if (config.providerType == VideoProviderType.LOCAL_DEMO) 1L else 16L
                )
            }
            logEvent(
                providerName = config.providerType.displayName,
                shotId = shotId,
                action = "QUALITY_CHECK",
                httpCode = 200,
                success = qualityReport.passed,
                message = qualityReport.reason
            )
            if (!qualityReport.passed) {
                runCatching { if (localFile.exists()) localFile.delete() }
                throw VideoQualityException(qualityReport.reason)
            }

            circuitBreaker.recordSuccess(config.providerType.id)

            val done = current.copy(
                status = ShotStatus.COMPLETED,
                progressPercent = 100,
                remoteVideoUrl = finalVideoUrl,
                localVideoPath = localFile.absolutePath,
                errorMessage = "",
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertShot(done.toEntity())

            // Record into multi-version gacha takes pool
            val takeNoteParts = mutableListOf(
                "${config.providerType.shortBadge} · ${shot.scale.label}",
                "qaScore=${qualityReport.qaScore}",
                "costCny=${formatShotCostCny(config.providerType, shot.durationSeconds)}",
                "durationSec=${billableDurationSeconds(config.providerType, shot.durationSeconds)}"
            )
            promptContext?.globalSeed?.let { seedValue ->
                takeNoteParts += "seed=$seedValue"
            }
            dao.clearSelectedTakes(shot.id)
            dao.upsertShotTake(
                ShotTake(
                    id = "take_${UUID.randomUUID().toString().take(8)}",
                    shotId = shot.id,
                    projectId = project.id,
                    providerId = config.providerType.id,
                    modelName = config.modelName,
                    remoteVideoUrl = finalVideoUrl,
                    localVideoPath = localFile.absolutePath,
                    isSelected = true,
                    createdAt = System.currentTimeMillis(),
                    note = takeNoteParts.joinToString(" · ")
                ).toEntity()
            )

            logEvent(
                providerName = config.providerType.displayName,
                shotId = shotId,
                action = "COMPLETE",
                httpCode = 200,
                success = true,
                message = "已缓存成片 ${localFile.name} (${localFile.length() / 1024}KB) · 实际计费估算 ¥${formatShotCostCny(config.providerType, shot.durationSeconds)}"
            )
            return done
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                when (current.status) {
                    ShotStatus.SUBMITTING -> {
                        val restoredStatus = if (shot.status == ShotStatus.COMPLETED) {
                            ShotStatus.COMPLETED
                        } else {
                            ShotStatus.DRAFT
                        }
                        dao.upsertShot(
                            current.copy(
                                status = restoredStatus,
                                progressPercent = if (restoredStatus == ShotStatus.COMPLETED) 100 else 0,
                                updatedAt = System.currentTimeMillis()
                            ).toEntity()
                        )
                    }

                    ShotStatus.DOWNLOADING -> {
                        val fallbackStatus = if (current.remoteTaskId.isNotBlank()) {
                            ShotStatus.POLLING
                        } else {
                            ShotStatus.DRAFT
                        }
                        dao.upsertShot(
                            current.copy(
                                status = fallbackStatus,
                                progressPercent = if (fallbackStatus == ShotStatus.POLLING) 90 else 0,
                                updatedAt = System.currentTimeMillis()
                            ).toEntity()
                        )
                    }

                    else -> Unit
                }
            }
            throw e
        }
    }

    private suspend fun downloadMp4ToLocal(url: String, shotId: String): File = withContext(Dispatchers.IO) {
        val parsedUrl = url.trim().toHttpUrlOrNull()
            ?: throw AdapterException(200, "视频下载地址无效: $url")
        if (!shotsDir.exists()) shotsDir.mkdirs()
        val safeShotId = shotId.trim().replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "shot" }
        val dest = File(shotsDir, "shot_${safeShotId}_${System.currentTimeMillis()}.mp4")
        val req = Request.Builder().url(parsedUrl).get().build()
        val call = downloadClient.newCall(req)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw AdapterException(resp.code, "下载视频失败 HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IllegalStateException("视频响应体为空")
                FileOutputStream(dest).use { out ->
                    body.byteStream().use { input ->
                        input.copyTo(out)
                    }
                }
            }
            if (!dest.exists() || dest.length() == 0L) {
                throw IllegalStateException("下载的视频文件为空")
            }
            dest
        } catch (e: IOException) {
            runCatching { if (dest.exists()) dest.delete() }
            if (!coroutineContext.isActive) {
                throw CancellationException("Video download cancelled", e)
            }
            throw e
        } catch (t: Throwable) {
            runCatching { if (dest.exists()) dest.delete() }
            throw t
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun logEvent(
        providerName: String,
        shotId: String,
        action: String,
        httpCode: Int,
        success: Boolean,
        message: String,
        rawSnippet: String = ""
    ) {
        dao.insertTaskLog(
            TaskLogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                providerName = providerName,
                shotId = shotId,
                action = action,
                httpCode = httpCode,
                success = success,
                message = redactSensitiveText(message),
                rawSnippet = redactSensitiveText(rawSnippet).take(500)
            ).toEntity()
        )
    }

    private fun formatShotCostCny(provider: VideoProviderType, durationSeconds: Int): String {
        return String.format(
            java.util.Locale.US,
            "%.2f",
            shotCostCny(provider, durationSeconds)
        )
    }

    private fun billableDurationSeconds(provider: VideoProviderType, durationSeconds: Int): Int {
        val safe = durationSeconds.coerceAtLeast(1)
        return if (provider == VideoProviderType.LOCAL_DEMO) {
            safe
        } else {
            safe.coerceAtMost(MAX_PROVIDER_BILLABLE_DURATION_SECONDS)
        }
    }

    private fun shotCostCny(provider: VideoProviderType, durationSeconds: Int): Double {
        val pricePerSecond = when (provider) {
            VideoProviderType.LOCAL_DEMO -> 0.0
            VideoProviderType.WANX -> 0.24
            VideoProviderType.CUSTOM_REST -> 0.30
            VideoProviderType.SEEDANCE -> 0.36
            VideoProviderType.HAILUO -> 0.40
            VideoProviderType.KLING -> 0.48
            VideoProviderType.RUNWAY -> 0.56
        }
        return pricePerSecond * billableDurationSeconds(provider, durationSeconds)
    }

    private suspend fun recordActualCost(
        shot: StoryboardShot,
        config: VideoModelConfig,
        action: String,
        attempt: Int,
        outcome: String,
        httpCode: Int = 0,
        taskId: String = "",
        errorMessage: String = "",
        reservationIdToSettle: String? = null
    ) {
        val succeeded = outcome == "SUCCEEDED"
        val entry = ActualCostLedgerEntry(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            shotId = shot.id,
            providerId = config.providerType.id,
            providerName = config.providerType.displayName,
            modelName = config.modelName,
            action = action,
            durationSeconds = billableDurationSeconds(config.providerType, shot.durationSeconds),
            amountCny = if (succeeded) shotCostCny(config.providerType, shot.durationSeconds) else 0.0,
            attempt = attempt,
            outcome = outcome,
            httpCode = httpCode,
            taskId = taskId,
            errorMessage = sanitizeErrorMessage(errorMessage).take(240),
            costBasis = if (succeeded) "provider_rate_estimate" else "rejected_before_task_acceptance",
            stage = "VIDEO",
            projectId = shot.projectId,
            episodeId = shot.episodeId
        )
        try {
            BudgetLedgerCoordinator.withLedgerLock {
                withContext(Dispatchers.IO) {
                    costLedgerFile.parentFile?.mkdirs()
                    costLedgerFile.appendText(costLedgerJson.encodeToString(entry) + "\n")
                }
                BudgetLedgerCoordinator.settleReservationLocked(costLedgerFile, reservationIdToSettle)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // 账本写入失败不阻断已接受的云端任务；COMPLETE 日志仍保留费率估算。
        }
    }

    internal fun isRateLimitOrTransientOverload(error: Throwable): Boolean {
        if (error is AdapterException && (error.httpCode == 429 || error.httpCode == 503)) {
            return true
        }
        val msg = error.message.orEmpty().lowercase()
        return msg.contains("429") ||
            msg.contains("503") ||
            msg.contains("rate limit") ||
            msg.contains("too many requests")
    }

    internal suspend fun <T> executeWithRateLimitRetry(
        providerName: String,
        shotId: String,
        action: String,
        maxRetries: Int = RATE_LIMIT_MAX_RETRIES,
        initialDelayMs: Long = RATE_LIMIT_INITIAL_DELAY_MS,
        onAttemptSuccess: suspend (attempt: Int, value: T) -> Unit = { _, _ -> },
        onAttemptFailure: suspend (attempt: Int, error: Exception) -> Unit = { _, _ -> },
        block: suspend () -> T
    ): T {
        var retryCount = 0
        var backoffMs = initialDelayMs
        while (true) {
            val attempt = retryCount + 1
            try {
                val value = block()
                onAttemptSuccess(attempt, value)
                return value
            } catch (ce: CancellationException) {
                throw ce
            } catch (be: BudgetExceededException) {
                throw be
            } catch (err: Exception) {
                onAttemptFailure(attempt, err)
                if (retryCount >= maxRetries || !isRateLimitOrTransientOverload(err)) {
                    throw err
                }
                retryCount++
                val retryAfterMs = (err as? AdapterException)?.retryAfterMs
                val baseDelayMs = if (retryAfterMs != null && retryAfterMs > 0L) {
                    retryAfterMs.coerceIn(
                        HttpAdapterSupport.MIN_RETRY_AFTER_MS,
                        HttpAdapterSupport.MAX_RETRY_AFTER_MS
                    )
                } else {
                    backoffMs
                }
                val jitterMs = retryJitterProvider(baseDelayMs).coerceAtLeast(0L)
                val waitMs = baseDelayMs + jitterMs
                logEvent(
                    providerName = providerName,
                    shotId = shotId,
                    action = "RETRY_$action",
                    httpCode = (err as? AdapterException)?.httpCode ?: 429,
                    success = false,
                    message = "触发限流/过载退避重试(第${retryCount}/${maxRetries}次，等待${waitMs}ms): ${err.message?.take(120).orEmpty()}"
                )
                retryDelayAction(waitMs)
                backoffMs = (backoffMs * 2).coerceAtMost(RATE_LIMIT_MAX_DELAY_MS)
            }
        }
    }

    companion object {
        private const val MAX_REFERENCE_IMAGES = 4
        private const val MAX_PROVIDER_BILLABLE_DURATION_SECONDS = 10
        private const val MIN_MAX_CONCURRENCY = 1
        private const val MAX_MAX_CONCURRENCY = 3
        private const val DEFAULT_MAX_CONCURRENCY = 2
        private const val RATE_LIMIT_MAX_RETRIES = 2
        private const val RATE_LIMIT_INITIAL_DELAY_MS = 1_000L
        private const val RATE_LIMIT_MAX_DELAY_MS = 4_000L
        private const val RATE_LIMIT_JITTER_RATIO = 0.25
        private const val MIN_RATE_LIMIT_JITTER_MS = 50L
        private const val MAX_RATE_LIMIT_JITTER_MS = 1_000L
        internal const val MAX_POLL_ATTEMPTS = 120
        internal const val MIN_POLL_INTERVAL_MS = 800L
        internal const val MAX_POLL_INTERVAL_MS = 30_000L

        private const val REDACTED = "[REDACTED]"
        private val AUTH_HEADER_REGEX = Regex(
            """(?i)\b(Authorization|X-Api-Key|Api-Key|X-Auth-Token)\s*:\s*([^\r\n,;"]+)"""
        )
        private val BEARER_TOKEN_REGEX = Regex(
            """(?i)\b(Bearer)\s+([A-Za-z0-9._~+/:=-]{4,})"""
        )
        private val KEY_SCHEME_REGEX = Regex(
            """\b(Key)\s+([A-Za-z0-9._~+/:=-]{4,})"""
        )
        private val INLINE_SECRET_KV_REGEX = Regex(
            """(?i)\b((?:api[_-]?key|access[_-]?token|secret[_-]?key|auth[_-]?token|secret|token)\s*=\s*)([^\s&;,"'\]\)]+)"""
        )

        internal fun sanitizeErrorMessage(raw: String): String {
            if (raw.isEmpty()) return raw
            var sanitized = SecretRedactor.redact(raw)
            sanitized = AUTH_HEADER_REGEX.replace(sanitized) { match ->
                "${match.groupValues[1]}: $REDACTED"
            }
            sanitized = BEARER_TOKEN_REGEX.replace(sanitized) { match ->
                "${match.groupValues[1]} $REDACTED"
            }
            sanitized = KEY_SCHEME_REGEX.replace(sanitized) { match ->
                "${match.groupValues[1]} $REDACTED"
            }
            sanitized = INLINE_SECRET_KV_REGEX.replace(sanitized) { match ->
                "${match.groupValues[1]}$REDACTED"
            }
            return sanitized
        }
    }
}
