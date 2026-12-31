package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.domain.model.ImageModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 批量漫画生成任务中的单章输入。
 */
@Serializable
data class ComicBatchChapterInput(
    val chapterNumber: Int,
    val title: String,
    val text: String,
    val chapterId: String = "",
    val parentChapterNumber: Int? = null,
    val subEpisodeIndex: Int? = null,
    val subEpisodeTotal: Int? = null,
    val sourceCharRangeLabel: String = "",
    val expectedCreatedAtMs: Long? = null,
    val expectedContentVersion: Long? = null
)

@Serializable
data class ComicBatchJobMetadata(
    val projectId: String = "",
    val projectTitle: String = "",
    val format: ComicFormat = ComicFormat.WEBTOON_STRIP,
    val artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
    val readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
    val targetPanelCount: Int? = null,
    val enableQualityGate: Boolean = false,
    val selectedCharacterNames: List<String>? = null,
    val maxBudgetCny: Double = 0.0,
    val draftOnly: Boolean = false,
    val seed: Long? = null,
    val aspectOverride: ComicPanelAspect? = null,
    val chapters: List<ComicBatchChapterInput> = emptyList(),
    val updatedAtMs: Long = 0L,
    val batchId: String = ""
)

fun ComicBatchJobMetadata.productionSettings() = ComicProductionSettings(
    format = format, artStyle = artStyle, readingDirection = readingDirection,
    targetPanelCount = targetPanelCount, enableQualityGate = enableQualityGate,
    selectedCharacterNames = selectedCharacterNames, seed = seed, aspectOverride = aspectOverride,
    draftOnly = draftOnly, maxBudgetCny = maxBudgetCny
)

fun comicRouteDigest(
    image: ImageModelConfig,
    script: Pair<AgentModelProfile, String>?, vision: Pair<AgentModelProfile, String>?
): String = routeDigest(image, "routes-v2", script, vision)

/** Older WorkManager requests included the unit price in this slot. */
fun legacyComicRouteDigest(
    image: ImageModelConfig, price: Double,
    script: Pair<AgentModelProfile, String>?, vision: Pair<AgentModelProfile, String>?
): String = routeDigest(image, price.toString(), script, vision)

private fun routeDigest(
    image: ImageModelConfig, version: String,
    script: Pair<AgentModelProfile, String>?, vision: Pair<AgentModelProfile, String>?
): String {
    fun profile(slot: Pair<AgentModelProfile, String>?) = slot?.let {
        Json.encodeToString(AgentModelProfile.serializer(), it.first) + ":" + it.second.isNotBlank()
    }.orEmpty()
    val routes = listOf(Json.encodeToString(ImageModelConfig.serializer(), image.copy(apiKey = "")),
        image.apiKey.isNotBlank(), version, profile(script), profile(vision)).joinToString("\u0000")
    return java.security.MessageDigest.getInstance("SHA-256").digest(routes.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

data class ComicIncompleteBatch(
    val manifestFile: File,
    val metadata: ComicBatchJobMetadata,
    val totalChapters: Int,
    val completedChapters: Int,
    val completedChapterNumbers: Set<Int>
)

/**
 * 多章漫画批量生成进度快照。
 */
data class ComicBatchProgress(
    val isRunning: Boolean = false,
    val totalChapters: Int = 0,
    val completedChapters: Int = 0,
    val currentChapterNumber: Int = 0,
    val currentStage: String = "",
    val failedChapterNumbers: List<Int> = emptyList(),
    val completedChapterIds: List<String> = emptyList(),
    val taskId: String = "",
    val skippedChapters: Int = 0,
    val chapterDurationsMs: Map<Int, Long> = emptyMap(),
    val startedAtMs: Long = 0L,
    val elapsedMs: Long = 0L
)

@Serializable
private data class ComicBatchManifest(val fingerprint: String, val chapterIds: List<String>,
                                      val completed: Map<Int, String> = emptyMap(),
                                      val revisions: Map<String, ComicBatchRevision> = emptyMap(),
                                      val carriedCostCny: Double? = null,
                                      val metadata: ComicBatchJobMetadata? = null,
                                      val legacyUnversioned: Boolean = false)

@Serializable
data class ComicBatchRevision(val createdAtMs: Long, val contentVersion: Long)

private fun ComicChapter.revision() = ComicBatchRevision(createdAtMs, contentVersion)

class ComicResumeConflict : IllegalStateException("漫画断点与当前稿件不一致，已暂停续作并保留原稿，请在漫画阅读器中继续编辑")

/** Updated under the chapter lock only by writes belonging to this batch. */
class ComicBatchGuard(val id: String, initial: ComicBatchRevision?, val batchId: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicBatchGuard>
    @Volatile var revision = initial
        private set

    fun verify(chapter: ComicChapter?) {
        if (chapter?.revision() != revision || (chapter != null && (chapter.id != id || chapter.panels.isEmpty()))) {
            throw ComicResumeConflict()
        }
    }

    fun saved(chapter: ComicChapter) { revision = chapter.revision() }
}

private fun legacyBatchFingerprint(chapters: List<ComicBatchChapterInput>) = UUID.nameUUIDFromBytes(
    chapters.joinToString("\u0000") { "${it.chapterNumber}:${it.chapterId}:${it.title.length}:${it.title}:${it.text}" }.toByteArray()
).toString()

private fun batchFingerprint(chapters: List<ComicBatchChapterInput>): String {
    val base = legacyBatchFingerprint(chapters)
    if (chapters.none { it.parentChapterNumber != null || it.subEpisodeIndex != null || it.subEpisodeTotal != null }) return base
    val positions = chapters.joinToString(";") { "${it.parentChapterNumber}:${it.subEpisodeIndex}:${it.subEpisodeTotal}" }
    return UUID.nameUUIDFromBytes("$base:$positions".toByteArray()).toString()
}

private fun ComicBatchManifest.matches(inputs: List<ComicBatchChapterInput>, key: String): Boolean =
    chapterIds.size == inputs.size && inputs.indices.all { inputs[it].chapterId.isBlank() || inputs[it].chapterId == chapterIds[it] } &&
        (fingerprint == key ||
        (metadata?.chapters == inputs && fingerprint == legacyBatchFingerprint(inputs)))

/** Check every approved draft before consuming a pause, and again when the batch takes ownership. */
private fun ComicBatchManifest.chapterGuards(
    inputs: List<ComicBatchChapterInput>, batchId: String, legacy: Boolean, load: (String) -> ComicChapter?
): Map<String, ComicBatchGuard> = chapterIds.mapIndexed { index, id ->
    val chapter = load(id)
    val input = inputs[index]
    if ((input.expectedCreatedAtMs == null) != (input.expectedContentVersion == null)) throw ComicResumeConflict()
    val approved = if (input.expectedCreatedAtMs != null && input.expectedContentVersion != null) {
        ComicBatchRevision(input.expectedCreatedAtMs, input.expectedContentVersion)
    } else null
    // A process can die between the chapter rename and the next manifest write.
    val expected = revisions[id] ?: approved
    val recovered = chapter?.takeIf { live ->
        live.lastProductionBatchId == batchId && (expected == null ||
            (expected.createdAtMs == live.createdAtMs && live.contentVersion > expected.contentVersion))
    }?.revision()
    // Only migrated manifests can adopt an existing unversioned drawing. A specified ID by
    // itself is not proof that this edition was approved, or that it may be recreated.
    val unversioned = if (legacyUnversioned || legacy) chapter?.revision() else null
    if (expected == null && recovered == null && unversioned == null &&
        (input.chapterId.isNotBlank() || index in completed)) throw ComicResumeConflict()
    id to ComicBatchGuard(id, recovered ?: expected ?: unversioned, batchId).also { it.verify(chapter) }
}.toMap()

private fun Map<String, ComicBatchGuard>.savedRevisions() =
    mapNotNull { (id, guard) -> guard.revision?.let { id to it } }.toMap()

private val BATCH_ID_REGEX = Regex("[a-f0-9]{32}")

fun normalizeComicBatchId(raw: String?): String? =
    raw?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { BATCH_ID_REGEX.matches(it) }

private fun resolveComicBatchId(vararg candidates: String?): String =
    candidates.asSequence().mapNotNull { normalizeComicBatchId(it) }.firstOrNull()
        ?: UUID.randomUUID().toString().replace("-", "")

private val checkpointJson = Json { ignoreUnknownKeys = true }

private fun readCheckpoint(file: File): ComicBatchManifest? {
    if (!file.isFile) return null
    // Never treat transient read failures as an empty batch. Keep damaged input for recovery.
    val raw = file.readText()
    return try {
        checkpointJson.decodeFromString(ComicBatchManifest.serializer(), raw).also { data ->
            require(data.chapterIds.none { it.isBlank() } && data.chapterIds.distinct().size == data.chapterIds.size)
            require(data.completed.all { (index, id) -> data.chapterIds.getOrNull(index) == id })
            require(data.carriedCostCny?.let { it.isFinite() && it >= 0.0 } != false)
            require(data.revisions.keys.all { it in data.chapterIds })
            require(data.metadata?.maxBudgetCny?.let { it.isFinite() && it >= 0.0 } != false)
        }
    } catch (_: IllegalArgumentException) {
        check(file.renameTo(File(file.parentFile, "${file.name}.${UUID.randomUUID()}.corrupt"))) {
            "无法隔离损坏的漫画批次断点"
        }
        null
    }
}

fun comicBatchFile(legacy: File, chapters: List<ComicBatchChapterInput>, activePaths: Set<String> = emptySet(),
                            checkpointPaths: Set<String> = emptySet()): File = synchronized(ComicBatchCoordinator) {
    val fingerprint = batchFingerprint(chapters)
    val file = File(legacy.parentFile, "${legacy.nameWithoutExtension}_$fingerprint.json")
    if (!file.exists()) {
        val oldFile = File(legacy.parentFile, "${legacy.nameWithoutExtension}_${legacyBatchFingerprint(chapters)}.json")
        val prior = listOf(oldFile, legacy).firstOrNull {
            check(it.canonicalPath !in activePaths && !ComicBatchCoordinator.isRunning(it)) { "漫画断点仍由后台任务使用" }
            it.isFile && readCheckpoint(it)?.matches(chapters, fingerprint) == true
        }
        // A paused worker stores the absolute path. Renaming its manifest would orphan the balance.
        if (prior != null && prior.canonicalPath in checkpointPaths) return@synchronized prior
        if (prior != null) check(prior.renameTo(file)) { "无法迁移漫画批次断点" }
    }
    file
}

/**
 * 管理多章漫画顺序批量生成与取消协调：
 * - 通过 [progress] ([StateFlow]) 实时汇报当前章节、阶段、成功列表与失败章号。
 * - 单章非取消异常会被捕获并记录到 [ComicBatchProgress.failedChapterNumbers]，不中断后续章节。
 * - 严格透传 [CancellationException]，支持通过 [cancelCurrentBatch] 随时干净中止当前批次。
 */
class ComicBatchCoordinator(
    private val manifestFile: File? = null,
    private val loadChapter: ((String) -> ComicChapter?)? = null,
    private val isChapterComplete: (String) -> Boolean = { true }
) {

    private val _progress = MutableStateFlow(ComicBatchProgress())
    val progress: StateFlow<ComicBatchProgress> = _progress.asStateFlow()

    private val jobLock = Any()

    @Volatile
    private var activeJob: Job? = null

    /**
     * 取消当前正在运行的批量生成任务。
     */
    fun cancelCurrentBatch(taskId: String? = null) {
        val jobToCancel = synchronized(jobLock) {
            if (taskId != null && taskId != _progress.value.taskId) return
            val current = activeJob
            if (current != null && _progress.value.isRunning) _progress.value = _progress.value.copy(currentStage = "正在取消")
            current
        }
        jobToCancel?.cancel(CancellationException("用户取消批量漫画生成"))
    }

    /**
     * 在给定 [scope] 中启动批量章节生成并返回可观察的 [Job]。
     */
    fun launchBatchChapters(
        scope: CoroutineScope,
        chapters: List<ComicBatchChapterInput>,
        metadata: ComicBatchJobMetadata? = null,
        onStageUpdate: (suspend (chapterNumber: Int, stage: String) -> Unit)? = null,
        processChapter: suspend (
            input: ComicBatchChapterInput,
            reportStage: suspend (String) -> Unit
        ) -> String
    ): Job = scope.launch {
        runBatchChapters(
            chapters = chapters,
            metadata = metadata,
            onStageUpdate = onStageUpdate,
            processChapter = processChapter
        )
    }

    /**
     * 顺序执行多章漫画生成任务。
     *
     * @param chapters 待生成的章节输入列表。
     * @param onStageUpdate 可选阶段回调，每次阶段切换时触发。
     * @param processChapter 单章执行体，接收章节输入与阶段上报函数，成功时返回生成的 `chapterId`，返回 null 时保留未完成状态供续跑。
     * @return 批次结束时的最终 [ComicBatchProgress] 状态。
     */
    suspend fun runBatchChapters(
        chapters: List<ComicBatchChapterInput>,
        metadata: ComicBatchJobMetadata? = null,
        onStageUpdate: (suspend (chapterNumber: Int, stage: String) -> Unit)? = null,
        processChapter: suspend (
            input: ComicBatchChapterInput,
            reportStage: suspend (String) -> Unit
        ) -> String?
    ): ComicBatchProgress {
        return coroutineScope {
            val job = checkNotNull(coroutineContext[Job])
            job.ensureActive()
            val taskId = UUID.randomUUID().toString()
            val startedAtMs = System.currentTimeMillis()
            val batchStartNs = System.nanoTime()
            fun elapsedNow(): Long = ((System.nanoTime() - batchStartNs) / 1_000_000L).coerceAtLeast(0L)
            val previous = synchronized(jobLock) {
                val old = activeJob
                activeJob = job
                _progress.value = ComicBatchProgress(isRunning = true, totalChapters = chapters.size,
                    currentStage = "准备批量生成", taskId = taskId, startedAtMs = startedAtMs)
                old
            }
            previous?.cancel(CancellationException("新批量任务已启动"))
            fun publish(update: (ComicBatchProgress) -> ComicBatchProgress) = synchronized(jobLock) {
                job.ensureActive()
                if (activeJob !== job || _progress.value.taskId != taskId) throw CancellationException("批次已替换")
                update(_progress.value).also { _progress.value = it }
            }
            var ownedPath: String? = null
            try {
                previous?.join()
                job.ensureActive()
                manifestFile?.canonicalPath?.let { path ->
                    synchronized(Companion) {
                        check(runningPaths.add(path)) { "该漫画批次正在执行，请稍后重试" }
                    }
                    ownedPath = path
                }
                val fingerprint = batchFingerprint(chapters)
                val prior = manifestFile?.let(::readCheckpoint)?.takeIf { it.matches(chapters, fingerprint) }
                if (manifestFile != null && metadata != null && metadata.batchId.isNotBlank()) {
                    val saved = prior?.metadata ?: throw ComicResumeConflict()
                    if (normalizeComicBatchId(metadata.batchId) == null ||
                        saved.copy(updatedAtMs = metadata.updatedAtMs) != metadata || metadata.chapters != chapters) {
                        throw ComicResumeConflict()
                    }
                }
                val persistentBatchId = resolveComicBatchId(prior?.metadata?.batchId, metadata?.batchId)
                val effectiveMetadata = (metadata ?: prior?.metadata)?.copy(
                    chapters = chapters,
                    batchId = persistentBatchId,
                    updatedAtMs = System.currentTimeMillis()
                )
                var manifest = prior?.copy(fingerprint = fingerprint, metadata = effectiveMetadata) ?: ComicBatchManifest(
                    fingerprint = fingerprint,
                    chapterIds = chapters.map { it.chapterId.ifBlank { "comic_${UUID.randomUUID()}" } },
                    metadata = effectiveMetadata
                )
                val guards = if (manifestFile == null || loadChapter == null) emptyMap() else
                    manifest.chapterGuards(chapters, persistentBatchId, prior != null && prior.metadata?.batchId.isNullOrBlank(), loadChapter)
                val completed = manifest.completed.filterValues(isChapterComplete).toMutableMap()
                val failed = mutableListOf<Int>()
                var skipped = 0
                val chapterDurationsMs = mutableMapOf<Int, Long>()
                fun persist() {
                    manifest = manifest.copy(
                        legacyUnversioned = manifest.legacyUnversioned && loadChapter == null,
                        completed = completed.toMap(),
                        revisions = manifest.revisions + guards.savedRevisions(),
                        metadata = (metadata ?: manifest.metadata)?.copy(
                            chapters = chapters,
                            batchId = persistentBatchId,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                    manifestFile?.let { file ->
                        if (metadata != null && metadata.batchId.isNotBlank()) {
                            val current = readCheckpoint(file) ?: throw ComicResumeConflict()
                            if (current.metadata?.copy(updatedAtMs = metadata.updatedAtMs) != metadata ||
                                current.chapterIds != manifest.chapterIds) throw ComicResumeConflict()
                        }
                        val bytes = Json.encodeToString(ComicBatchManifest.serializer(), manifest).toByteArray()
                        ComicExporter.writeFileAtomically(file) { it.write(bytes) }
                    }
                }
                fun checkpoint() = publish { state ->
                    persist()
                    state.copy(
                        completedChapters = completed.size,
                        completedChapterIds = completed.toSortedMap().values.toList(),
                        failedChapterNumbers = failed.toList(),
                        skippedChapters = skipped,
                        chapterDurationsMs = chapterDurationsMs.toMap(),
                        elapsedMs = elapsedNow()
                    )
                }
                checkpoint()
                chapters.forEachIndexed { index, raw ->
                    currentCoroutineContext().ensureActive()
                    if (index in completed) {
                        skipped += 1
                        publish { it.copy(skippedChapters = skipped, elapsedMs = elapsedNow()) }
                        return@forEachIndexed
                    }
                    val input = if (manifestFile == null) raw else raw.copy(chapterId = manifest.chapterIds[index])
                    suspend fun stage(message: String) {
                        publish {
                            it.copy(
                                currentChapterNumber = input.chapterNumber,
                                currentStage = message,
                                failedChapterNumbers = failed.toList(),
                                skippedChapters = skipped,
                                chapterDurationsMs = chapterDurationsMs.toMap(),
                                elapsedMs = elapsedNow()
                            )
                        }
                        onStageUpdate?.invoke(input.chapterNumber, message)
                    }
                    val label = input.subEpisodeIndex?.let { "第${input.parentChapterNumber ?: input.chapterNumber}章第${it}话" }
                        ?: "第${input.chapterNumber}章"
                    val chapterStartNs = System.nanoTime()
                    stage("开始处理$label")
                    try {
                        val guard = guards[input.chapterId]
                        val id = if (guard == null) processChapter(input, ::stage) else try {
                            withContext(guard) {
                                guard.verify(loadChapter?.invoke(input.chapterId))
                                processChapter(input, ::stage)
                            }
                        } finally {
                            // Cancellation after a partial render must checkpoint only our own successful commits.
                            persist()
                        }
                        currentCoroutineContext().ensureActive()
                        if (id == null) {
                            // A deferred chapter keeps its guard revision, but must not enter the completed manifest.
                            skipped += 1
                        } else {
                            require(id.isNotBlank()) { "批次返回空漫画 ID" }
                            if (manifestFile != null && id != input.chapterId) throw ComicResumeConflict()
                            completed[index] = id
                        }
                    } catch (error: Exception) {
                        error.rethrowComicStop()
                        failed += input.chapterNumber
                        stage("${label}失败：${error.message.orEmpty()}")
                    }
                    chapterDurationsMs[input.chapterNumber] = ((System.nanoTime() - chapterStartNs) / 1_000_000L).coerceAtLeast(0L)
                    checkpoint()
                }
                publish { it.copy(isRunning = false, currentChapterNumber = chapters.lastOrNull()?.chapterNumber ?: 0,
                    skippedChapters = skipped,
                    chapterDurationsMs = chapterDurationsMs.toMap(),
                    elapsedMs = elapsedNow(),
                    currentStage = when {
                        chapters.isEmpty() -> "无待生成章节"
                        failed.isEmpty() && completed.size < chapters.size -> "部分完成（待续跑 ${chapters.size - completed.size} 章）"
                        failed.isEmpty() -> "全部完成"
                        else -> "批量完成（失败 ${failed.size} 章）"
                    }) }
            } catch (error: Throwable) {
                synchronized(jobLock) {
                    if (activeJob === job) _progress.value = _progress.value.copy(isRunning = false,
                        elapsedMs = elapsedNow(),
                        currentStage = if (error is CancellationException) "已取消" else "已停止：${error.message.orEmpty()}")
                }
                throw error
            } finally {
                ownedPath?.let { runningPaths.remove(it) }
                synchronized(jobLock) {
                    if (activeJob === job) activeJob = null
                }
            }
        }
    }

    companion object {
        private const val BATCH_DIR_NAME = "comic_batches"
        private val runningPaths = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        fun isRunning(file: File) = file.canonicalPath in runningPaths

        fun hasRunningBatchIn(directory: File): Boolean {
            if (runningPaths.isEmpty()) return false
            val root = directory.canonicalFile
            return runningPaths.any { File(it).parentFile == root }
        }

        fun carriedCost(file: File, batchId: String): Double? = readCheckpoint(file)
            ?.takeIf { it.metadata?.batchId == batchId }?.carriedCostCny

        fun optionsKey(meta: ComicBatchJobMetadata): String {
            val charKey = meta.selectedCharacterNames?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?.distinct()?.sorted()?.joinToString(",") ?: "__ALL__"
            val raw = listOf(
                meta.artStyle.name,
                meta.format.name,
                meta.readingDirection.name,
                (meta.targetPanelCount ?: 0).toString(),
                meta.enableQualityGate.toString(),
                String.format(java.util.Locale.ROOT, "%.4f", meta.maxBudgetCny.coerceAtLeast(0.0)),
                meta.draftOnly.toString(),
                meta.seed?.toString().orEmpty(),
                meta.aspectOverride?.name.orEmpty(),
                charKey
            ).joinToString("\u0000")
            return UUID.nameUUIDFromBytes(raw.toByteArray()).toString()
        }

        fun prepareBatchManifestFile(
            filesDir: File,
            legacyFile: File,
            metadata: ComicBatchJobMetadata
        ): File {
            File(filesDir, BATCH_DIR_NAME).mkdirs()
            val resolvedFile = comicBatchFile(legacyFile, metadata.chapters)
            return prepareManifestAt(resolvedFile, metadata)
        }

        @Synchronized
        fun prepareManifestAt(
            manifestFile: File,
            metadata: ComicBatchJobMetadata
        ): File {
            check(!isRunning(manifestFile)) { "漫画批次正在执行" }
            require(metadata.maxBudgetCny.isFinite() && metadata.maxBudgetCny >= 0.0) { "漫画批次预算无效" }
            val existing = readCheckpoint(manifestFile)
            val fingerprint = batchFingerprint(metadata.chapters)
            val previous = existing?.takeIf { it.matches(metadata.chapters, fingerprint) }
            check(existing == null || previous != null) { "漫画断点内容已变化，请重新确认批次" }
            val old = previous?.metadata
            if (old != null) {
                check(old.copy(updatedAtMs = metadata.updatedAtMs, batchId = metadata.batchId,
                    maxBudgetCny = metadata.maxBudgetCny, projectTitle = metadata.projectTitle) == metadata &&
                    (metadata.batchId.isBlank() || old.batchId == metadata.batchId) &&
                    (old.batchId.isBlank() || normalizeComicBatchId(old.batchId) != null)) { "漫画断点归属已变化" }
            }
            val batchId = resolveComicBatchId(previous?.metadata?.batchId, metadata.batchId)
            val manifest = if (previous != null) {
                previous.copy(fingerprint = fingerprint, legacyUnversioned = previous.legacyUnversioned || old?.batchId.isNullOrBlank(),
                    metadata = metadata.copy(batchId = batchId, maxBudgetCny = old?.maxBudgetCny ?: metadata.maxBudgetCny,
                        updatedAtMs = System.currentTimeMillis()))
            } else {
                ComicBatchManifest(
                    fingerprint = fingerprint,
                    chapterIds = metadata.chapters.map { it.chapterId.ifBlank { "comic_${UUID.randomUUID()}" } },
                    metadata = metadata.copy(batchId = batchId, updatedAtMs = System.currentTimeMillis())
                )
            }
            manifestFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val bytes = Json.encodeToString(ComicBatchManifest.serializer(), manifest).toByteArray()
            ComicExporter.writeFileAtomically(manifestFile) { it.write(bytes) }
            return manifestFile
        }

        /** Fills and persists one stable ledger identity for manifests written before batch IDs existed. */
        @Synchronized
        fun ensureBatchIdentity(
            manifestFile: File,
            metadata: ComicBatchJobMetadata? = null
        ): ComicBatchJobMetadata? {
            if (isRunning(manifestFile)) return null
            val existing = readCheckpoint(manifestFile) ?: return null
            val existingMeta = existing.metadata
            val base = metadata ?: existingMeta ?: return null
            if (existingMeta != null && base.maxBudgetCny != existingMeta.maxBudgetCny) return null
            if (base.chapters.isEmpty() || !existing.matches(base.chapters, batchFingerprint(base.chapters)) ||
                !base.maxBudgetCny.isFinite() || base.maxBudgetCny < 0.0) return null
            if (existingMeta != null && (existingMeta.batchId.isNotBlank() && normalizeComicBatchId(existingMeta.batchId) == null ||
                base.batchId.isNotBlank() && base.batchId != existingMeta.batchId ||
                existingMeta.copy(updatedAtMs = base.updatedAtMs, batchId = base.batchId) != base)) return null
            val batchId = resolveComicBatchId(existingMeta?.batchId, metadata?.batchId)
            val resolvedBase = base.copy(batchId = batchId)
            if (existingMeta != null && existingMeta.copy(updatedAtMs = resolvedBase.updatedAtMs) == resolvedBase) return existingMeta
            val storedMeta = resolvedBase.copy(updatedAtMs = System.currentTimeMillis())
            val updated = existing.copy(metadata = storedMeta,
                legacyUnversioned = existing.legacyUnversioned || existingMeta?.batchId.isNullOrBlank())
            val bytes = Json.encodeToString(ComicBatchManifest.serializer(), updated).toByteArray()
            ComicExporter.writeFileAtomically(manifestFile) { it.write(bytes) }
            return storedMeta
        }

        /** Persist the carried balance together with the validated chapter revisions. */
        @Synchronized
        fun admitBudget(
            file: File, expected: ComicBatchJobMetadata, cap: Double, recorded: Double, legacyBalance: Double,
            loadChapter: ((String) -> ComicChapter?)? = null,
            validate: (Double) -> Unit
        ): Pair<ComicBatchJobMetadata, Double> {
            val saved = readCheckpoint(file) ?: throw ComicResumeConflict()
            if (isRunning(file) || saved.metadata != expected || normalizeComicBatchId(expected.batchId) == null ||
                !saved.matches(expected.chapters, batchFingerprint(expected.chapters))) throw ComicResumeConflict()
            val carry = saved.carriedCostCny ?: legacyBalance
            val spent = carry + recorded
            require(cap.isFinite() && cap >= 0.0 && recorded >= 0.0 && carry >= 0.0 && spent.isFinite()) {
                "漫画批次预算或账本无效"
            }
            val guards = loadChapter?.let { saved.chapterGuards(expected.chapters, expected.batchId, false, it) }
            val revisions = guards?.savedRevisions() ?: saved.revisions
            val legacy = saved.legacyUnversioned && guards == null
            validate(spent)
            if (saved.carriedCostCny == null || cap != expected.maxBudgetCny || revisions != saved.revisions ||
                legacy != saved.legacyUnversioned) {
                val approved = expected.copy(maxBudgetCny = cap, updatedAtMs = System.currentTimeMillis())
                val updated = saved.copy(metadata = approved, carriedCostCny = carry, revisions = revisions,
                    legacyUnversioned = legacy)
                val bytes = Json.encodeToString(ComicBatchManifest.serializer(), updated).toByteArray()
                ComicExporter.writeFileAtomically(file) { it.write(bytes) }
                return approved to carry
            }
            return expected to carry
        }

        /** Use assigned IDs for pricing a resumed batch, without changing its original fingerprint. */
        fun inputsForResumeQuote(file: File, requested: ComicBatchJobMetadata): List<ComicBatchChapterInput> {
            val manifest = readCheckpoint(file) ?: throw ComicResumeConflict()
            val saved = manifest.metadata ?: throw ComicResumeConflict()
            if (saved.copy(maxBudgetCny = requested.maxBudgetCny) != requested ||
                !manifest.matches(saved.chapters, batchFingerprint(saved.chapters))) {
                throw ComicResumeConflict()
            }
            return saved.chapters.mapIndexed { index, input -> input.copy(chapterId = manifest.chapterIds[index]) }
        }

        fun readJobPayload(manifestFile: File): ComicBatchJobMetadata? =
            readCheckpoint(manifestFile)?.metadata

        fun listIncompleteBatches(
            filesDir: File,
            projectId: String,
            activeManifestPaths: Set<String> = emptySet()
        ): List<ComicIncompleteBatch> {
            val dir = File(filesDir, BATCH_DIR_NAME)
            if (!dir.isDirectory) return emptyList()
            val canonicalActive = activeManifestPaths.mapNotNull { path ->
                path.trim().takeIf { it.isNotEmpty() }?.let { runCatching { File(it).canonicalPath }.getOrNull() }
            }.toSet()
            val safeProjectToken = projectId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }
            val files = dir.listFiles()?.filter {
                it.isFile && it.extension == "json" && it.name.startsWith("${safeProjectToken}_")
            }.orEmpty()
            return files.mapNotNull { file ->
                if (file.canonicalPath in canonicalActive || isRunning(file)) return@mapNotNull null
                val manifest = runCatching { readCheckpoint(file) }.getOrNull() ?: return@mapNotNull null
                val meta = manifest.metadata ?: return@mapNotNull null
                if (meta.projectId != projectId || meta.chapters.isEmpty()) return@mapNotNull null
                val completedIndices = manifest.completed.keys.filter { it in meta.chapters.indices }.toSet()
                if (completedIndices.size >= meta.chapters.size) return@mapNotNull null
                ComicIncompleteBatch(
                    manifestFile = file,
                    metadata = meta,
                    totalChapters = meta.chapters.size,
                    completedChapters = completedIndices.size,
                    completedChapterNumbers = completedIndices.map { meta.chapters[it].chapterNumber }.toSet()
                )
            }.sortedByDescending { it.metadata.updatedAtMs }
        }

        @Synchronized
        fun removeFinishedManifest(file: File, batchId: String): Boolean {
            if (isRunning(file)) return false
            val saved = readCheckpoint(file) ?: return false
            return saved.metadata?.batchId == batchId && saved.completed.size == saved.chapterIds.size && file.delete()
        }

        @Synchronized
        fun discardBatchManifest(
            filesDir: File,
            manifestFile: File,
            activeManifestPaths: Set<String> = emptySet(),
            expected: ComicBatchJobMetadata? = null
        ): Boolean {
            val dir = File(filesDir, BATCH_DIR_NAME).canonicalFile
            val target = manifestFile.canonicalFile
            if (target.parentFile != dir) return false
            val canonicalActive = activeManifestPaths.mapNotNull { path ->
                path.trim().takeIf { it.isNotEmpty() }?.let { runCatching { File(it).canonicalPath }.getOrNull() }
            }.toSet()
            if (target.canonicalPath in canonicalActive || isRunning(target)) return false
            if (expected != null && readJobPayload(target) != expected) return false
            return !target.exists() || target.delete()
        }
    }
}
