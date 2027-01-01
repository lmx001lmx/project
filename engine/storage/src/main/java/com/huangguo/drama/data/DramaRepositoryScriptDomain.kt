package com.huangguo.drama.data
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.EpisodeSummaryRow
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.ArcChapterDigest
import com.huangguo.drama.data.remote.ArcTreatmentPlanner
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.ContinuityDeltaParser
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.NovelHandoff
import com.huangguo.drama.data.remote.ChapterScriptMode
import com.huangguo.drama.data.remote.NovelSourcePassage
import kotlinx.serialization.encodeToString
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.data.remote.NovelSegments
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.NovelCharacterNameExtractor
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.withScriptDetails
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger
import kotlin.math.ceil

// Script & novel import, chapter splitting, glossary, batch-replace, and snapshot helpers.

internal suspend fun <T> DramaRepository.withScriptExecutionConfig(block: suspend () -> T): T {
    if (currentCoroutineContext()[com.huangguo.drama.agent.AgentExecutionConfig] != null) {
        return block()
    }
    val slots = ((appContext?.applicationContext as? EngineStorageHost) ?: EngineRuntimeBridge.storageHost)?.agentModelSlotStore
        ?: return block()
    return slots.withScriptExecutionConfig(configStore) { block() }
}

private const val MAX_SCRIPT_DOMAIN_CACHE_ENTRIES = 256

private val scriptDomainLogger: Logger = Logger.getLogger("DramaRepositoryScriptDomain")
private val chapterFidelityReportCache = ConcurrentHashMap<String, NovelFidelityReport>()
private val adaptationFallbacks = ConcurrentHashMap<String, String>()

private fun <V : Any> ConcurrentHashMap<String, V>.putBounded(key: String, value: V) {
    if (size >= MAX_SCRIPT_DOMAIN_CACHE_ENTRIES && !containsKey(key)) {
        clear()
    }
    this[key] = value
}

fun DramaRepository.getLastChapterAdaptationFallback(episodeId: String): String? = adaptationFallbacks[episodeId]

private val adaptingChapters = ConcurrentHashMap.newKeySet<Pair<DramaRepository, String>>()

fun DramaRepository.getLastChapterFidelityReport(episodeId: String): NovelFidelityReport? =
    chapterFidelityReportCache[episodeId]

internal fun normalizeAssetDedupKey(raw: String): String =
    CharacterNameMatcher.normalizeDedupKey(raw)

internal fun deduplicateGeneratedCharacters(
    projectId: String,
    existingCharacters: List<CharacterAsset>,
    generatedCharacters: List<CharacterAsset>
): Pair<List<CharacterAsset>, Map<String, String>> {
    val originals = existingCharacters.associateBy { it.id }
    val active = originals.toMutableMap()
    val idRemap = mutableMapOf<String, String>()
    for (generated in generatedCharacters) {
        val known = active[generated.id]
        if (known != null) {
            check(known.name == generated.name && known.projectId == projectId) { "生成角色 ID 与现有角色冲突，请重新核对" }
            active[generated.id] = known.withScriptDetails(generated)
            continue
        }
        val index = CharacterNameMatcher.buildUniqueNameIndex(active.values.toList())
        val key = normalizeAssetDedupKey(generated.name)
        if (key.isBlank()) continue
        val existingId = index[key] ?: generated.aliases.mapNotNull { index[normalizeAssetDedupKey(it)] }
            .distinct().singleOrNull()
        if (existingId == null) {
            active[generated.id] = generated.copy(projectId = projectId)
        } else {
            if (generated.id != existingId) idRemap[generated.id] = existingId
            val current = active.getValue(existingId)
            active[existingId] = current.withScriptDetails(generated)
        }
    }
    return active.values.filter { originals[it.id] != it } to idRemap
}

fun enrichShotCharacterIds(
    shot: StoryboardShot,
    allCharacters: List<CharacterAsset>
): List<String> {
    if (allCharacters.isEmpty()) return shot.characterIds.distinct()
    val merged = LinkedHashSet<String>(shot.characterIds)
    val combinedText = CharacterNameMatcher.visibleContext(shot.visualPrompt, shot.dialogue)
    if (combinedText.isNotBlank()) {
        merged.addAll(
            CharacterNameMatcher.matchCharacterIdsInText(
                text = combinedText,
                characters = allCharacters,
                minLength = 2,
                ignoreCase = true
            )
        )
    }
    return merged.toList()
}

class ChapterCutRequired(
    val boundary: String,
    val shots: List<StoryboardShot>,
    val confirm: suspend (Int) -> Result<Pair<Episode, Episode>>
) : IllegalStateException("无法唯一定位分镜，请确认上下章的分镜切点")

fun inferChapterCut(first: String, second: String, shots: List<StoryboardShot>): Int? {
    if (shots.isEmpty()) return 0
    fun core(text: String) = text.filter { it.isLetterOrDigit() }
    val upper = core(first)
    val lower = core(second)
    var min = 0
    var max = shots.size
    for ((i, shot) in shots.withIndex()) {
        val lines = listOf(shot.dialogue, shot.narration).flatMap { it.lines() }
            .map { core(it.replaceFirst(Regex("""^[^：:“「『"]{1,16}[：:]"""), "")) }
            .filter { it.isNotEmpty() }.ifEmpty { listOf(core(shot.visualPrompt)) }
        for (line in lines) {
            if (line.isEmpty()) continue
            val left = upper.contains(line)
            val right = lower.contains(line)
            if (left && !right) min = maxOf(min, i + 1)
            if (right && !left) max = minOf(max, i)
            if (!left && !right && line in upper + lower) return null // a single shot bridges the cut
        }
    }
    return min.takeIf { min == max }
}

fun remapContinuity(
    entry: ContinuityEntry, split: Int? = null, deleted: Set<Int> = emptySet(), mergeInto: Int? = null
): ContinuityEntry {
    val start = entry.startEpisodeIndex
    val end = entry.endEpisodeIndex
    if (split != null) return entry.copy(
        startEpisodeIndex = if (start > split) start + 1 else start,
        endEpisodeIndex = end?.let { if (it >= split) it + 1 else it }
    )
    val mappedStart = if (mergeInto != null && start == mergeInto + 1) mergeInto
        else start - deleted.count { it < start }
    val mappedEnd = end?.let { last -> last - deleted.count { it <= last } }
    val stillActive = entry.isActive && (mappedEnd == null || mappedEnd >= mappedStart)
    return entry.copy(
        startEpisodeIndex = mappedStart,
        endEpisodeIndex = if (stillActive) mappedEnd?.coerceAtLeast(mappedStart) else mappedEnd,
        isActive = stillActive
    )
}

/** Deletes snapshots created inside a failed Room transaction so sidecars do not outlive rollback. */
internal suspend fun <T> DramaRepository.withSnapshotRollback(
    block: suspend (trackSnapshot: (EpisodeSnapshot) -> Unit) -> T
): T {
    val created = mutableListOf<EpisodeSnapshot>()
    return try {
        block { created += it }
    } catch (failure: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) {
            for (snapshot in created.asReversed()) {
                runCatching { episodeSnapshotStore.deleteSnapshot(snapshot.episodeId, snapshot.id) }
                    .onFailure { failure.addSuppressed(it) }
            }
        }
        throw failure
    }
}

// Files do not participate in Room rollback. Compensate only our own writes, not later edits.
internal class ChapterSidecars(private val repository: DramaRepository) {
    private val undo = mutableListOf<suspend () -> Unit>()

    fun onRollback(action: suspend () -> Unit) { undo += action }

    suspend fun rollback(failure: Throwable) = withContext(NonCancellable + Dispatchers.IO) {
        for (action in undo.asReversed()) runCatching { action() }.onFailure { failure.addSuppressed(it) }
    }

    suspend fun history(projectId: String, episodeId: String, before: List<EpisodeSnapshot>, after: List<EpisodeSnapshot>) {
        val store = repository.episodeSnapshotStore
        onRollback { store.replaceChapterHistory(projectId, episodeId, after.sortedByDescending { it.createdAt }, before) }
        store.replaceChapterHistory(projectId, episodeId, before, after)
    }

    fun music(episodeId: String, path: String) {
        val pointer = File(repository.episodeBgmDir, "${repository.sanitizeEpisodeBgmId(episodeId)}.path")
        val previous = if (pointer.exists()) pointer.readText() else null
        onRollback {
            if (pointer.isFile && pointer.readText() == path) {
                if (previous == null) pointer.delete() else repository.atomicWriteText(pointer, previous)
            }
        }
        repository.atomicWriteText(pointer, path)
    }

    fun arcs(projectId: String, update: () -> Unit) {
        val store = repository.projectArcStore()
        val before = store.getArcConfig(projectId)
        update()
        val after = store.getArcConfig(projectId)
        if (after.arcs != before.arcs) onRollback {
            if (store.getArcConfig(projectId) == after) store.saveArcConfig(before)
        }
    }
}

internal suspend fun <T> DramaRepository.withChapterEdit(block: suspend (ChapterSidecars) -> T): T {
    val files = ChapterSidecars(this)
    return try {
        withScriptEditTransaction { block(files) }
    } catch (failure: Throwable) {
        files.rollback(failure)
        throw failure
    }
}

internal fun DramaRepository.shiftContinuity(
    projectId: String, files: ChapterSidecars? = null, remap: (ContinuityEntry) -> ContinuityEntry
) {
    val entries = continuityStateStore.entriesForArchive(projectId)
    val changed = entries.map(remap).filterIndexed { index, entry -> entry != entries[index] }
    if (changed.isEmpty()) return
    files?.onRollback {
        val current = continuityStateStore.entriesForArchive(projectId).associateBy { it.id }
        val changes = changed.associateBy { it.id }
        continuityStateStore.upsertEntriesBatch(entries.filter { it.id in changes && current[it.id] == changes[it.id] })
    }
    continuityStateStore.upsertEntriesBatch(changed)
}

/** Call after ownership checks and before deleting the rows, while their previous numbers are available. */
internal suspend fun DramaRepository.syncArcsAfterDeletion(projectId: String, episodeIds: List<String>) {
    val ids = episodeIds.toSet()
    val deleted = dao.getEpisodeSummaries(projectId).filter { it.id in ids }.mapTo(hashSetOf()) { it.episodeNumber }
    shiftContinuity(projectId) { remapContinuity(it, deleted = deleted) }
    projectArcStore().syncAfterEpisodesDeleted(projectId, ids)
}

private fun EpisodeSnapshot.rebind(episodeId: String, records: List<SnapshotShotRecord>): EpisodeSnapshot =
    copy(
        episodeId = episodeId,
        shotCount = records.size,
        shots = records.mapIndexed { index, shot -> shot.copy(episodeId = episodeId, shotIndex = index + 1) },
        totalDurationSeconds = 0
    )

private fun lowerSnapshotId(original: String, lowerId: String) =
    UUID.nameUUIDFromBytes("$original:$lowerId".toByteArray()).toString()

private suspend fun DramaRepository.splitHistory(files: ChapterSidecars, episode: Episode, lowerId: String, lowerIds: Set<String>) {
    val store = episodeSnapshotStore
    val prior = store.snapshotsForReferences(episode.projectId, episode.id)
    if (prior.isEmpty() || lowerIds.isEmpty()) return
    val upper = prior.map { it.rebind(episode.id, it.shots.filterNot { shot -> shot.id in lowerIds }) }
    val lower = prior.map { it.rebind(lowerId, it.shots.filter { shot -> shot.id in lowerIds }) }
        .filter { it.shots.isNotEmpty() }.map { it.copy(id = lowerSnapshotId(it.id, lowerId)) }
    files.history(episode.projectId, lowerId, emptyList(), lower)
    files.history(episode.projectId, episode.id, prior, upper)
}

private suspend fun DramaRepository.mergeHistory(
    files: ChapterSidecars, current: Episode, next: Episode, first: List<StoryboardShot>, second: List<StoryboardShot>
) {
    val store = episodeSnapshotStore
    val firstHistory = store.snapshotsForReferences(current.projectId, current.id)
    val secondHistory = store.snapshotsForReferences(current.projectId, next.id)
    suspend fun checkpoint(episode: Episode, shots: List<StoryboardShot>) = EpisodeSnapshot(
        UUID.randomUUID().toString(), current.projectId, episode.id, "合章前：${episode.title}",
        shots.size, 0, shots = shots.map { SnapshotShotRecord.fromShot(it) }
    )
    val left = checkpoint(current, first)
    val right = checkpoint(next, second)
    fun combined(base: EpisodeSnapshot, a: EpisodeSnapshot, b: EpisodeSnapshot): EpisodeSnapshot {
        return base.rebind(current.id, a.shots + b.shots)
    }
    val remaining = secondHistory.associateBy { it.id }.toMutableMap()
    val restored = firstHistory.map {
        combined(it, it, remaining.remove(lowerSnapshotId(it.id, next.id)) ?: right)
    } + remaining.values.map {
        combined(it.copy(label = "${next.title} · ${it.label}"), left, it)
    }
    val live = combined(left.copy(label = "合章前：${current.title} + ${next.title}"), left, right)
    val merged = if (live.shots.isEmpty() || restored.any { history ->
        history.shots.size == live.shots.size &&
            history.shots.zip(live.shots).all { (a, b) -> a.copy(updatedAt = b.updatedAt) == b }
    }) restored else restored + live
    if (merged.isEmpty()) return
    files.history(current.projectId, current.id, firstHistory, merged)
    if (secondHistory.isNotEmpty()) files.history(current.projectId, next.id, secondHistory, emptyList())
}

internal suspend fun DramaRepository.splitEpisodeInHalfImpl(
    episodeId: String, confirmedCut: Int? = null, expected: Pair<Episode, List<StoryboardShot>>? = null
): Result<Pair<Episode, Episode>> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "章节 ID 不能为空" }
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("章节不存在")
    val rawText = episode.sourceNovelText.ifBlank { episode.synopsis }
    require(rawText.isNotBlank()) { "章节正文与梗概均为空，无法拆分" }

    val (firstHalf, secondHalf) = splitTextAtParagraphMidpoint(rawText)
    require(firstHalf.isNotBlank() && secondHalf.isNotBlank()) { "章节内容过短，无法对半拆分" }

    val baseTitle = episode.title.trim().ifBlank { "第${episode.episodeNumber}章" }
    val firstEpisode = episode.copy(
        title = "${baseTitle}(上)",
        synopsis = firstHalf.trim().take(120),
        storyMemorySummary = firstHalf.trim().takeLast(240),
        hookEnding = NovelSegments.extractCliffhangerHook(firstHalf),
        sourceNovelText = firstHalf,
        exportedComicPath = "",
        exportedAt = 0L
    )
    val secondEpisode = Episode(
        id = "ep_${UUID.randomUUID().toString().take(8)}",
        projectId = episode.projectId,
        episodeNumber = episode.episodeNumber + 1,
        title = "${baseTitle}(下)",
        synopsis = secondHalf.trim().take(120),
        storyMemorySummary = secondHalf.trim().takeLast(240),
        hookEnding = NovelSegments.extractCliffhangerHook(secondHalf),
        sourceNovelText = secondHalf
    )

    val episodeSummaries = dao.getEpisodeSummaries(episode.projectId)
        .sortedBy { it.episodeNumber }
    val shiftedEpisodes = episodeSummaries.filter { it.id != episode.id && it.episodeNumber > episode.episodeNumber }

    val existingShots = dao.getEpisodeShots(episode.id)
        .map { it.toDomain() }
        .sortedBy { it.shotIndex }
    val now = System.currentTimeMillis()
    check(expected == null || expected == (episode to existingShots)) { "确认期间正文或分镜发生变化，请重新拆章" }
    val splitCount = confirmedCut ?: inferChapterCut(firstHalf, secondHalf, existingShots)
        ?: throw ChapterCutRequired("${firstHalf.trim().takeLast(60)}\n—— 下章 ——\n${secondHalf.trim().take(60)}", existingShots) { count ->
            splitEpisodeInHalfImpl(episodeId, count, episode to existingShots)
        }
    require(splitCount in 0..existingShots.size) { "无效的分镜切点" }
    val migratedShots = existingShots.mapIndexed { index, shot ->
        val lower = index >= splitCount
        shot.copy(episodeId = if (lower) secondEpisode.id else episode.id,
            shotIndex = if (lower) index - splitCount + 1 else index + 1, updatedAt = now)
    }
    val lowerIds = migratedShots.drop(splitCount).mapTo(hashSetOf()) { it.id }

    withChapterEdit { files ->
        val project = dao.getProject(episode.projectId) ?: error("项目已删除")
        check(dao.getEpisode(episode.id)?.toDomain() == episode &&
            dao.getEpisodeSummaries(episode.projectId) == episodeSummaries &&
            dao.getEpisodeShots(episode.id).map { it.toDomain() } == existingShots) { "拆章期间内容已修改，请重试" }
        check(existingShots.none { it.projectId != project.id || isShotLocked(it.id) || it.hasActiveShotWork() }) {
            "章节中有锁定、生成中或归属异常的分镜，无法拆章"
        }
        check(dao.getEpisode(secondEpisode.id) == null) { "新章节 ID 冲突，请重试" }
        shiftedEpisodes.forEach { check(dao.renumberEpisode(episode.projectId, it.id, it.episodeNumber + 1) == 1) }
        dao.saveGeneratedScriptAtomic(
            episodes = listOf(firstEpisode.toEntity(), secondEpisode.toEntity()),
            shots = migratedShots.map { it.toEntity() },
            project = project.copy(updatedAt = now)
        )
        val music = getEpisodeBgmPath(episode.id)
        if (music.isNotBlank()) files.music(secondEpisode.id, music)
        splitHistory(files, episode, secondEpisode.id, lowerIds)
        shiftContinuity(project.id, files) { remapContinuity(it, split = episode.episodeNumber) }
        files.arcs(project.id) { projectArcStore().syncAfterEpisodeSplit(project.id, episode.id, listOf(secondEpisode.id)) }
    }
    undoRedoManager.clearEpisode(episode.id)
    chapterFidelityReportCache.remove(episode.id)
    adaptationFallbacks.remove(episode.id)
    shotReviewNoteStore.moveNotes(episode.id, secondEpisode.id, lowerIds)
    firstEpisode to secondEpisode
}

class ChapterMusicRequired(
    val first: String, val second: String, val confirm: suspend (Boolean) -> Result<Episode>
) : IllegalStateException("两章使用不同配乐，请选择合章后保留的配乐")

/** Only assign the inserted separator when both chapters were already verbatim. */
fun joinChapterShots(
    left: String, leftShots: List<StoryboardShot>, right: String, rightShots: List<StoryboardShot>, merged: String
): List<StoryboardShot> {
    val joined = leftShots + rightShots
    if (leftShots.isEmpty() || rightShots.isEmpty() ||
        NovelSourcePassage.verifiedRanges(left, leftShots) == null ||
        NovelSourcePassage.verifiedRanges(right, rightShots) == null) return joined
    val result = if (merged == "$left\n\n$right") {
        val last = leftShots.last()
        leftShots.dropLast(1) + last.copy(narration = last.narration + "\n\n") + rightShots
    } else joined
    require(NovelSourcePassage.verifiedRanges(merged, result) != null) { "合章后对白边界发生变化，请检查章节引号" }
    return result
}

internal suspend fun DramaRepository.mergeEpisodeWithNextImpl(
    episodeId: String, expectedMusic: Pair<String, String>? = null, useNextMusic: Boolean = false,
    expectedEpisodes: Pair<Episode, Episode>? = null
): Result<Episode> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "章节 ID 不能为空" }
    val current = dao.getEpisode(episodeId)?.toDomain() ?: error("章节不存在")
    val episodeSummaries = dao.getEpisodeSummaries(current.projectId)
        .sortedBy { it.episodeNumber }
    val nextSummary = episodeSummaries.firstOrNull { it.episodeNumber == current.episodeNumber + 1 }
        ?: error("未找到可合并的下一章")
    val next = dao.getEpisode(nextSummary.id)?.toDomain()
        ?: error("未找到可合并的下一章")

    val mergedSource = if (current.title.endsWith("(上)") && next.title == current.title.dropLast(3) + "(下)") {
        current.sourceNovelText + next.sourceNovelText
    } else listOf(current.sourceNovelText.ifBlank { current.synopsis }, next.sourceNovelText.ifBlank { next.synopsis })
        .filter { it.isNotBlank() }.joinToString("\n\n")
    val mergedSynopsis = listOf(current.synopsis.trim(), next.synopsis.trim())
        .filter { it.isNotBlank() }
        .joinToString("\n")
    val mergedHook = next.hookEnding.trim().ifBlank { current.hookEnding.trim() }
    val mergedMemory = listOf(current.storyMemorySummary.trim(), next.storyMemorySummary.trim())
        .filter { it.isNotBlank() }
        .joinToString("\n")

    var updatedMergedCurrent = current
    val (beforeLeft, beforeRight, combined) = withChapterEdit { files ->
        val project = dao.getProject(current.projectId) ?: error("项目已删除")
        check(next.projectId == current.projectId) { "下一章归属已变更" }
        check(dao.getEpisode(current.id)?.toDomain() == current && dao.getEpisode(next.id)?.toDomain() == next &&
            dao.getEpisodeSummaries(current.projectId) == episodeSummaries) { "合章期间内容已修改，请重试" }
        val currentShots = dao.getEpisodeShots(current.id)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val nextShots = dao.getEpisodeShots(next.id)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val now = System.currentTimeMillis()
        check((currentShots + nextShots).none { it.projectId != current.projectId || isShotLocked(it.id) || it.hasActiveShotWork() }) {
            "章节中有锁定、生成中或归属异常的分镜，无法合章"
        }
        val leftMusic = getEpisodeBgmPath(current.id)
        val rightMusic = getEpisodeBgmPath(next.id)
        if (expectedMusic != null) {
            check(expectedMusic == (leftMusic to rightMusic) && expectedEpisodes == (current to next)) {
                "配乐或章节已变更，请重新确认"
            }
        } else if (leftMusic.isNotEmpty() && rightMusic.isNotEmpty() && leftMusic != rightMusic) {
            throw ChapterMusicRequired(File(leftMusic).name, File(rightMusic).name) { useNext ->
                mergeEpisodeWithNextImpl(episodeId, leftMusic to rightMusic, useNext, current to next)
            }
        }
        val joined = joinChapterShots(current.sourceNovelText, currentShots, next.sourceNovelText, nextShots, mergedSource)
        val combinedShots = joined.mapIndexed { index, shot ->
            shot.copy(
                episodeId = current.id,
                shotIndex = index + 1,
                updatedAt = now
            )
        }
        if (combinedShots.isNotEmpty()) {
            dao.upsertShots(combinedShots.map { it.toEntity() })
        }

        val mergedCurrent = current.copy(
            synopsis = mergedSynopsis,
            hookEnding = mergedHook,
            sourceNovelText = mergedSource,
            storyMemorySummary = mergedMemory,
            exportedComicPath = "",
            exportedAt = 0L
        )

        dao.deleteEpisode(next.id)

        val remainingSummaries = episodeSummaries
            .filter { it.id != next.id }
            .sortedBy { it.episodeNumber }
        remainingSummaries.forEachIndexed { idx, summary ->
            val expectedNum = idx + 1
            if (summary.id == current.id) {
                updatedMergedCurrent = mergedCurrent.copy(episodeNumber = expectedNum)
                dao.upsertEpisode(updatedMergedCurrent.toEntity())
            } else if (summary.episodeNumber != expectedNum) {
                check(dao.renumberEpisode(current.projectId, summary.id, expectedNum) == 1)
            }
        }

        dao.upsertProject(project.copy(updatedAt = now))
        if ((leftMusic.isEmpty() || useNextMusic) && rightMusic.isNotEmpty()) {
            files.music(current.id, rightMusic)
        }
        mergeHistory(files, current, next, currentShots, nextShots)
        shiftContinuity(project.id, files) {
            remapContinuity(it, deleted = setOf(next.episodeNumber), mergeInto = current.episodeNumber)
        }
        files.arcs(project.id) { projectArcStore().syncAfterEpisodeMerge(project.id, current.id, next.id) }
        Triple(currentShots, nextShots, combinedShots)
    }
    val movedIds = beforeRight.mapTo(hashSetOf()) { it.id }
    undoRedoManager.rebaseMergedHistory(current.id, next.id, beforeLeft, beforeRight, combined)
    File(episodeBgmDir, "${sanitizeEpisodeBgmId(next.id)}.path").delete()
    listOf(current.id, next.id).forEach {
        chapterFidelityReportCache.remove(it)
        adaptationFallbacks.remove(it)
    }
    shotReviewNoteStore.moveNotes(next.id, current.id, movedIds)
    updatedMergedCurrent
}

private suspend fun DramaRepository.resolveScriptAgnesAndSafety(
    projectId: String
): Pair<Boolean, com.huangguo.drama.domain.model.WebtoonCloudSafetyTier?> {
    val isAgnes = runCatching { resolveImageConfigForProject(projectId).isAgnesImage() }.getOrDefault(false)
    val safetyTier = if (isAgnes) {
        null
    } else {
        runCatching {
            com.huangguo.drama.comic.ComicBibleStore(sidecarRootDir).loadBible(projectId)?.cloudSafetyTier
        }.getOrNull()
    }
    return isAgnes to safetyTier
}

internal suspend fun DramaRepository.generateScriptAndStoryboardImpl(
    projectId: String,
    premise: String,
    episodeCount: Int,
    shotsPerEpisode: Int
): ScriptGenerationOutput {
    val project = dao.getProject(projectId)?.toDomain()
        ?: error("项目不存在")
    val safeEpCount = episodeCount.coerceAtLeast(1)
    val safeShotsPerEp = shotsPerEpisode.coerceAtLeast(1)
    val chars = dao.getCharacters(projectId).map { it.toDomain() }
    val existingScenes = dao.getScenes(projectId).map { it.toDomain() }
    val existingSummaries = dao.getEpisodeSummaries(projectId).sortedBy { it.episodeNumber }
    val recentEpisodes = existingSummaries.takeLast(5).mapNotNull { dao.getEpisode(it.id)?.toDomain() }
    val memorySummary = PromptCompiler.buildStoryMemorySummary(recentEpisodes)
    val webtoonScriptState = getProjectWebtoonScriptState(projectId)
    val relationshipBlock = formatRelationshipCardsForPrompt(webtoonScriptState.relationships)
    val voiceBlock = runCatching {
        if (continuityV2Store.hasSnapshot(projectId)) {
            val profiles = continuityV2Store.loadSnapshot(projectId).characterProfiles.associateBy { it.characterId }
            DialogueProofreader.formatCharacterVoiceFingerprintsForPrompt(chars, profiles)
        } else ""
    }.getOrDefault("")
    val (targetAgnesImage, scriptSafetyTier) = resolveScriptAgnesAndSafety(projectId)
    val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
    val rawResult = withScriptExecutionConfig {
        val llmCfg = resolveLlmConfigForProject(projectId)
        withContext(checkpointCommit + com.huangguo.drama.domain.model.ScriptImageModelTarget(targetAgnesImage)) {
            withScriptBilling(projectId) { scriptGenerator.generateEpisodesAndShots(
                projectId = projectId,
                title = project.title,
                genre = project.genre,
                premise = premise.ifBlank { project.logline },
                characters = chars,
                episodeCount = safeEpCount,
                shotsPerEpisode = safeShotsPerEp,
                defaultProviderId = project.defaultProviderId,
                llmConfig = llmCfg,
                storyMemorySummary = memorySummary,
                aspectRatio = project.aspectRatio,
                visualStyle = project.visualStyle,
                tensionArcPreset = webtoonScriptState.tensionArcPreset,
                relationshipContext = relationshipBlock,
                characterVoiceContext = voiceBlock,
                cloudSafetyTier = scriptSafetyTier,
                budgetGate = { est, label -> assertWithinBudget(projectId, est, label) }
            ) }
        }
    }

    val (characterChanges, charIdRemap) = deduplicateGeneratedCharacters(
        projectId = projectId,
        existingCharacters = chars,
        generatedCharacters = rawResult.characters
    )

    val sceneNameToId = mutableMapOf<String, String>()
    existingScenes.forEach { existing ->
        val key = normalizeAssetDedupKey(existing.name)
        if (key.isNotBlank()) {
            sceneNameToId.putIfAbsent(key, existing.id)
        }
    }
    val sceneIdRemap = mutableMapOf<String, String>()
    val newScenesToInsert = mutableListOf<SceneAsset>()
    rawResult.scenes.forEach { genScene ->
        val key = normalizeAssetDedupKey(genScene.name)
        if (key.isBlank()) return@forEach
        val existingId = sceneNameToId[key]
        if (existingId != null) {
            if (genScene.id != existingId) {
                sceneIdRemap[genScene.id] = existingId
            }
        } else {
            val normalizedScene = if (genScene.projectId == projectId) genScene else genScene.copy(projectId = projectId)
            sceneNameToId[key] = normalizedScene.id
            newScenesToInsert.add(normalizedScene)
        }
    }

    val allCharactersAfterGen = (characterChanges + chars).distinctBy { it.id }
    val normalizedShots = rawResult.shots.map { shot ->
        val remappedCharIds = shot.characterIds
            .map { cid -> charIdRemap[cid] ?: cid }
            .distinct()
        val remappedSceneId = if (shot.sceneId.isNotBlank()) {
            sceneIdRemap[shot.sceneId] ?: shot.sceneId
        } else {
            shot.sceneId
        }
        val baseShot = shot.copy(
            characterIds = remappedCharIds,
            sceneId = remappedSceneId
        )
        baseShot.copy(characterIds = enrichShotCharacterIds(baseShot, allCharactersAfterGen))
    }

    val normalizedEpisodes = normalizeGeneratedEpisodes(existingSummaries.maxOfOrNull { it.episodeNumber } ?: 0,
        recentEpisodes, rawResult.episodes)

    appendScript(project, existingSummaries, normalizedEpisodes, normalizedShots, chars, existingScenes,
        characterChanges, newScenesToInsert, recentEpisodes)
    checkpointCommit.markCommitted()
    runCatching {
        autoPopulateShotDirectionSettings(
            shots = normalizedShots,
            projectVisualStyle = project.visualStyle,
            extraBubblesByShotId = rawResult.shotExtraBubblesByShotId,
            directionHintsByShotId = rawResult.shotDirectionHintsByShotId
        )
    }
    return rawResult.copy(episodes = normalizedEpisodes, shots = normalizedShots)
}

fun normalizeGeneratedEpisodes(lastNumber: Int, recent: List<Episode>, generated: List<Episode>): List<Episode> {
    val renumber = lastNumber > 0 && generated.any { it.episodeNumber <= lastNumber }
    val history = recent.toMutableList()
    return generated.sortedBy { it.episodeNumber }.mapIndexed { index, episode ->
        val current = if (renumber) episode.copy(episodeNumber = lastNumber + index + 1) else episode
        history.add(current)
        current.copy(storyMemorySummary = current.storyMemorySummary.ifBlank {
            PromptCompiler.buildStoryMemorySummary(history.takeLast(5))
        })
    }
}

internal suspend fun DramaRepository.generateNextEpisodeImpl(projectId: String): Result<Episode> = runSuspendCatching {
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val episodeSummaries = dao.getEpisodeSummaries(projectId)
        .sortedBy { it.episodeNumber }
    val previousEpisodes = episodeSummaries
        .takeLast(3)
        .mapNotNull { dao.getEpisode(it.id)?.toDomain() }
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scenes = dao.getScenes(projectId).map { it.toDomain() }
    val previousShots = previousEpisodes.lastOrNull()?.let { lastEp ->
        dao.getEpisodeShots(lastEp.id).map { it.toDomain() }
    }
    val previousLastShot = previousShots?.maxByOrNull { it.shotIndex }
    val webtoonScriptState = runCatching { getProjectWebtoonScriptState(project.id) }
        .onFailure { err ->
            scriptDomainLogger.log(java.util.logging.Level.WARNING, "读取跨章关系状态失败（project=${project.id}）", err)
        }
        .getOrDefault(ProjectWebtoonScriptState(projectId = project.id))
    val relationshipBlock = formatRelationshipCardsForPrompt(webtoonScriptState.relationships)
    val characterVoiceBlock = runCatching {
        if (continuityV2Store.hasSnapshot(project.id)) {
            val profiles = continuityV2Store.loadSnapshot(project.id).characterProfiles.associateBy { it.characterId }
            DialogueProofreader.formatCharacterVoiceFingerprintsForPrompt(characters, profiles)
        } else ""
    }.getOrDefault("")
    val (targetAgnesImage, scriptSafetyTier) = resolveScriptAgnesAndSafety(projectId)
    val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
    val continuation = withScriptExecutionConfig {
        val llmCfg = resolveLlmConfigForProject(projectId)
        withContext(checkpointCommit + com.huangguo.drama.domain.model.ScriptImageModelTarget(targetAgnesImage)) {
            withScriptBilling(projectId) { scriptGenerator.generateNextEpisodeContinuation(
                config = llmCfg,
                project = project,
                previousEpisodes = previousEpisodes,
                characters = characters,
                scenes = scenes,
                previousLastShot = previousLastShot,
                budgetGate = { est, label -> assertWithinBudget(projectId, est, label) },
                tensionArcPreset = webtoonScriptState.tensionArcPreset,
                relationshipContext = relationshipBlock,
                characterVoiceContext = characterVoiceBlock,
                cloudSafetyTier = scriptSafetyTier
            ) }
        }
    }
    val maxExistingNumber = episodeSummaries.maxOfOrNull { it.episodeNumber } ?: 0
    val rawEpisodes = listOf(continuation.episode)
    require(rawEpisodes.isNotEmpty()) { "续写失败：未生成新章节" }
    val normalizedEpisodes = rawEpisodes.mapIndexed { idx, ep ->
        val epNumber = if (ep.episodeNumber <= maxExistingNumber) {
            maxExistingNumber + idx + 1
        } else {
            ep.episodeNumber
        }
        ep.copy(
            projectId = projectId,
            episodeNumber = epNumber
        )
    }
    val (characterChanges, charIdRemap) = deduplicateGeneratedCharacters(
        projectId = projectId,
        existingCharacters = characters,
        generatedCharacters = continuation.characters
    )

    val sceneNameToId = mutableMapOf<String, String>()
    scenes.forEach { existing ->
        val key = normalizeAssetDedupKey(existing.name)
        if (key.isNotBlank()) {
            sceneNameToId.putIfAbsent(key, existing.id)
        }
    }
    val sceneIdRemap = mutableMapOf<String, String>()
    val newScenesToInsert = mutableListOf<SceneAsset>()
    continuation.scenes.forEach { genScene ->
        val key = normalizeAssetDedupKey(genScene.name)
        if (key.isBlank()) return@forEach
        val existingId = sceneNameToId[key]
        if (existingId != null) {
            if (genScene.id != existingId) {
                sceneIdRemap[genScene.id] = existingId
            }
        } else {
            val normalizedScene = if (genScene.projectId == projectId) genScene else genScene.copy(projectId = projectId)
            sceneNameToId[key] = normalizedScene.id
            newScenesToInsert.add(normalizedScene)
        }
    }

    val primaryNewEpisode = normalizedEpisodes.first()
    val validEpisodeIds = normalizedEpisodes.map { it.id }.toSet()
    val allCharactersAfterNext = (characterChanges + characters).distinctBy { it.id }
    val normalizedShots = continuation.shots.mapIndexed { idx, shot ->
        val remappedCharIds = if (charIdRemap.isEmpty()) {
            shot.characterIds.distinct()
        } else {
            shot.characterIds
                .map { cid -> charIdRemap[cid] ?: cid }
                .distinct()
        }
        val remappedSceneId = if (sceneIdRemap.isEmpty() || shot.sceneId.isBlank()) {
            shot.sceneId
        } else {
            sceneIdRemap[shot.sceneId] ?: shot.sceneId
        }
        val baseShot = shot.copy(
            projectId = projectId,
            episodeId = if (shot.episodeId in validEpisodeIds) shot.episodeId else primaryNewEpisode.id,
            shotIndex = if (shot.shotIndex > 0) shot.shotIndex else idx + 1,
            characterIds = remappedCharIds,
            sceneId = remappedSceneId
        )
        baseShot.copy(characterIds = enrichShotCharacterIds(baseShot, allCharactersAfterNext))
    }
    appendScript(project, episodeSummaries, normalizedEpisodes, normalizedShots, characters, scenes,
        characterChanges, newScenesToInsert, previousEpisodes, previousShots)
    checkpointCommit.markCommitted()
    runCatching {
        autoPopulateShotDirectionSettings(
            shots = normalizedShots,
            projectVisualStyle = project.visualStyle,
            extraBubblesByShotId = continuation.shotExtraBubblesByShotId,
            directionHintsByShotId = continuation.shotDirectionHintsByShotId
        )
    }
    primaryNewEpisode
}

internal suspend fun DramaRepository.importNovelAndSplitEpisodesImpl(
    projectId: String,
    novelText: String,
    targetEpisodeCount: Int,
    targetShotCount: Int
): Result<List<Episode>> = runSuspendCatching {
    require(novelText.isNotBlank()) { "小说文本不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val existingSummaries = dao.getEpisodeSummaries(projectId)
    val existingChars = dao.getCharacters(projectId).map { it.toDomain() }
    val existingScenes = dao.getScenes(projectId).map { it.toDomain() }
    val startEpisodeNumber = (existingSummaries.maxOfOrNull { it.episodeNumber } ?: 0) + 1
    val safeTargetCount = targetEpisodeCount.coerceAtLeast(1)

    val (targetAgnesImage, scriptSafetyTier) = resolveScriptAgnesAndSafety(projectId)
    val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
    val generatedResults = withScriptExecutionConfig {
        val llmCfg = resolveLlmConfigForProject(projectId)
        withContext(checkpointCommit + com.huangguo.drama.domain.model.ScriptImageModelTarget(targetAgnesImage)) {
            withScriptBilling(projectId) { scriptGenerator.splitNovelIntoEpisodes(
                config = llmCfg,
                project = project,
                novelText = novelText,
                targetEpisodeCount = safeTargetCount,
                targetShotCount = targetShotCount,
                characters = existingChars,
                scenes = existingScenes,
                firstEpisodeNumber = startEpisodeNumber,
                previousChapterSummary = recentStoryMemory(projectId, existingSummaries.sortedByDescending { it.episodeNumber }.map { it.id }),
                cloudSafetyTier = scriptSafetyTier,
                budgetGate = { est, label -> assertWithinBudget(projectId, est, label) }
            ) }
        }
    }
    require(generatedResults.isNotEmpty()) { "小说拆解失败：未生成任何章节" }

    val (characterChanges, charIdRemap) = deduplicateGeneratedCharacters(
        projectId = projectId,
        existingCharacters = existingChars,
        generatedCharacters = generatedResults.flatMap { it.characters }
    )

    val sceneNameToId = mutableMapOf<String, String>()
    existingScenes.forEach { existing ->
        val key = normalizeAssetDedupKey(existing.name)
        if (key.isNotBlank()) {
            sceneNameToId.putIfAbsent(key, existing.id)
        }
    }
    val sceneIdRemap = mutableMapOf<String, String>()
    val newScenesToInsert = mutableListOf<SceneAsset>()
    generatedResults.flatMap { it.scenes }.forEach { genScene ->
        val key = normalizeAssetDedupKey(genScene.name)
        if (key.isBlank()) return@forEach
        val existingId = sceneNameToId[key]
        if (existingId != null) {
            if (genScene.id != existingId) {
                sceneIdRemap[genScene.id] = existingId
            }
        } else {
            val normalizedScene = if (genScene.projectId == projectId) genScene else genScene.copy(projectId = projectId)
            sceneNameToId[key] = normalizedScene.id
            newScenesToInsert.add(normalizedScene)
        }
    }

    val allCharsForSplit = (characterChanges + existingChars).distinctBy { it.id }
    val normalizedEpisodes = mutableListOf<Episode>()
    val normalizedShots = mutableListOf<StoryboardShot>()
    generatedResults.forEachIndexed { idx, res ->
        val epNumber = startEpisodeNumber + idx
        require(res.episode.sourceNovelText.isNotBlank() && res.shots.isNotEmpty()) { "拆集结果缺少原文或分镜" }
        require(NovelSourcePassage.verifiedRanges(res.episode.sourceNovelText, res.shots) != null) {
            "第${epNumber}章分镜与原文不一致，已取消导入"
        }
        val normalizedEp = res.episode.copy(
            projectId = projectId,
            episodeNumber = epNumber,
            storyMemorySummary = res.storyMemorySummary.ifBlank { res.episode.storyMemorySummary }
        )
        normalizedEpisodes.add(normalizedEp)
        res.shots.forEachIndexed { shotIdx, shot ->
            val remappedCharIds = shot.characterIds
                .map { cid -> charIdRemap[cid] ?: cid }
                .distinct()
            val remappedSceneId = if (shot.sceneId.isNotBlank()) {
                sceneIdRemap[shot.sceneId] ?: shot.sceneId
            } else {
                shot.sceneId
            }
            val baseShot = shot.copy(
                projectId = projectId,
                episodeId = normalizedEp.id,
                shotIndex = if (shot.shotIndex > 0) shot.shotIndex else shotIdx + 1,
                characterIds = remappedCharIds,
                sceneId = remappedSceneId
            )
            normalizedShots.add(
                baseShot.copy(characterIds = enrichShotCharacterIds(baseShot, allCharsForSplit))
            )
        }
    }

    appendScript(project, existingSummaries, normalizedEpisodes, normalizedShots, existingChars, existingScenes,
        characterChanges, newScenesToInsert)
    checkpointCommit.markCommitted()
    generatedResults.filterNot { it.usedRemoteLlm }.forEach { adaptationFallbacks.putBounded(it.episode.id, it.note) }
    normalizedEpisodes
}

internal suspend fun DramaRepository.importNovelBookImpl(
    projectId: String,
    book: ParsedNovelBook
): Result<List<Episode>> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(book.chapters.isNotEmpty()) { "小说未解析出有效章节" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val existingSummaries = dao.getEpisodeSummaries(projectId)
    val startEpisodeNumber = (existingSummaries.maxOfOrNull { it.episodeNumber } ?: 0) + 1

    val newEpisodes = book.chapters.mapIndexed { idx, chapter ->
        val episodeNumber = startEpisodeNumber + idx
        val chapterTitle = chapter.title.trim().ifBlank { "第${episodeNumber}章" }
        val previewSynopsis = chapter.content
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)
        Episode(
            id = "ep_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            projectId = projectId,
            episodeNumber = episodeNumber,
            title = chapterTitle,
            synopsis = previewSynopsis,
            sourceNovelText = chapter.content
        )
    }

    appendScript(project, existingSummaries, newEpisodes)
    newEpisodes
}

internal suspend fun DramaRepository.importNovelFileImpl(
    projectId: String,
    file: File
): Result<ParsedNovelBook> = runSuspendCatching {
    val book = withContext(Dispatchers.IO) {
        require(file.length() <= NovelChapterParser.MAX_EPUB_TOTAL_BYTES) { "小说文件超过 50 MB 上限" }
        NovelChapterParser.parseFile(file)
    }
    importNovelBook(projectId, book).getOrThrow()
    book
}

// Read single episode rows rather than a large Room cursor. Older projects may store only
// one terse chapter summary per row, rather than a rolling handoff.
private suspend fun DramaRepository.recentStoryMemory(projectId: String, newestFirst: List<String>): String {
    val history = mutableListOf<String>()
    for (id in newestFirst) {
        val previous = dao.getEpisode(id) ?: error("前章已删除，请重试")
        check(previous.projectId == projectId) { "前章归属已变更" }
        if (previous.storyMemorySummary.isNotBlank()) history += previous.storyMemorySummary
        if (history.size == 8) break
    }
    return NovelHandoff.memory(*history.asReversed().toTypedArray())
}

data class ChapterAdaptationInput(
    val episode: Episode,
    val shots: List<StoryboardShot>,
    val mode: ChapterScriptMode = ChapterScriptMode.LOCKED
) {
    fun requireUnchanged(current: Episode, currentShots: List<StoryboardShot>) {
        require(current == episode && shots.size == currentShots.size &&
            shots.associateBy { it.id } == currentShots.associateBy { it.id }) { "章节或分镜已变更，请重新确认拆解" }
    }
}

internal suspend fun DramaRepository.adaptImportedChapterFaithfullyImpl(
    episodeId: String,
    targetShotCount: Int,
    revisionFeedback: String = "",
    onlyIfEmpty: Boolean = false,
    expectedProjectId: String? = null,
    expectedInput: ChapterAdaptationInput? = null
): Result<List<StoryboardShot>> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "章节 ID 不能为空" }
    val claim = this to episodeId
    check(adaptingChapters.add(claim)) { "本章正在拆解，请勿重复提交" }
    try {
        adaptClaimedChapter(episodeId, targetShotCount, revisionFeedback, onlyIfEmpty, expectedProjectId, expectedInput)
    } finally {
        adaptingChapters.remove(claim)
    }
}

private suspend fun DramaRepository.adaptClaimedChapter(
    episodeId: String, targetShotCount: Int, revisionFeedback: String,
    onlyIfEmpty: Boolean, expectedProjectId: String?, expectedInput: ChapterAdaptationInput?
): List<StoryboardShot> {
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("章节不存在")
    require(expectedProjectId == null || episode.projectId == expectedProjectId) { "章节归属已变化" }
    val shotsAtStart = dao.getEpisodeShots(episode.id)
    if (onlyIfEmpty && shotsAtStart.isNotEmpty()) return emptyList()
    val originalShots = shotsAtStart.map { it.toDomain() }
    require(originalShots.isEmpty() || expectedInput != null) { "已有分镜，请先确认替换" }
    expectedInput?.requireUnchanged(episode, originalShots)
    require(originalShots.none { it.projectId != episode.projectId || isShotLocked(it.id) || it.hasActiveShotWork() }) {
        "章节包含已锁定、生成中或归属异常的分镜，请先检查后重试"
    }
    val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
    val existingChars = dao.getCharacters(project.id).map { it.toDomain() }
    val existingScenes = dao.getScenes(project.id).map { it.toDomain() }

    val previousSummary = recentStoryMemory(project.id, dao.getEpisodeSummaries(project.id)
        .filter { it.episodeNumber < episode.episodeNumber }.sortedByDescending { it.episodeNumber }.map { it.id })

    // Inject ProjectArcStore & ContinuityStateStore context for cross-chapter consistency
    val arcContextBlock = runCatching {
        val arcConfig = projectArcStore().getArcConfig(project.id)
        val matchingArc = arcConfig.arcs.firstOrNull { arc -> episode.id in arc.episodeIds }
        if (matchingArc != null) {
            val arcSummary = matchingArc.summary.trim()
            if (arcSummary.isNotBlank()) {
                "【所属卷/篇章：${matchingArc.title}】$arcSummary"
            } else {
                "【所属卷/篇章】${matchingArc.title}"
            }
        } else {
            ""
        }
    }.getOrDefault("")

    val continuityDirectiveBlock = runCatching {
        val activeEntries = continuityStateStore.resolveActiveForEpisode(
            projectId = project.id,
            episodeIndex = episode.episodeNumber
        )
        val legacyBlock = continuityStateStore.formatPromptDirectives(activeEntries)
        val v2SpoilerSafeBlock = if (continuityV2Store.hasSnapshot(project.id)) {
            val v2Snapshot = continuityV2Store.loadSnapshot(project.id)
            val prevEndStates = if (episode.episodeNumber > 1) {
                val priorChapters = v2Snapshot.chapters.filter { it.episodeNumber < episode.episodeNumber }
                val epNumById = dao.getEpisodeSummaries(project.id).associateBy({ it.id }, { it.episodeNumber })
                val priorShotsByEp = dao.getProjectShots(project.id)
                    .map { it.toDomain() }
                    .groupBy { epNumById[it.episodeId] ?: 0 }
                    .filterKeys { it in 1 until episode.episodeNumber }
                    .mapValues { (epNo, list) ->
                        list.sortedBy { it.shotIndex }.map { s ->
                            FoldShotMeta(s.episodeId, epNo, s.shotIndex, s.characterIds, s.sceneId)
                        }
                    }
                val foldResult = ContinuityFoldEngine.foldProject(
                    ContinuityFoldInput(
                        projectId = project.id,
                        genre = project.genre,
                        chapters = priorChapters,
                        shotsByEpisode = priorShotsByEp,
                        baselines = v2Snapshot.baselines,
                        shotOverrides = v2Snapshot.shotOverrides.filter { it.episodeNumber < episode.episodeNumber },
                        legacyManualEntries = continuityStateStore.listEntries(project.id)
                            .filter { it.origin == ContinuityOrigin.MANUAL && it.isActive },
                        sceneCameraPresets = v2Snapshot.sceneCameraPresets,
                        characterNameToId = CharacterNameMatcher.buildUniqueNameIndex(existingChars),
                        upToEpisodeNumber = episode.episodeNumber - 1
                    )
                )
                foldResult.episodeEndStates.entries.maxByOrNull { it.key }?.value.orEmpty()
            } else {
                emptyList()
            }
            val spoilerSafeBlock = ContinuityDeltaParser.buildSpoilerSafeContext(
                episodeNumber = episode.episodeNumber,
                previousEndStates = prevEndStates,
                openForeshadowings = v2Snapshot.foreshadowings,
                characterProfiles = v2Snapshot.characterProfiles,
                charactersById = existingChars.associateBy { it.id },
                includePendingReview = true
            )
            val arcTreatmentHint = runCatching {
                val windowSummaries = dao.getEpisodeSummaries(project.id)
                    .sortedBy { it.episodeNumber }
                    .filter { it.episodeNumber in (episode.episodeNumber - 2)..(episode.episodeNumber + 5) }
                    .take(20)
                val digests = windowSummaries.map { ArcChapterDigest(it.episodeNumber, it.title, it.synopsis) }
                val cacheKey = "${project.id}|${windowSummaries.firstOrNull()?.episodeNumber}-${windowSummaries.lastOrNull()?.episodeNumber}|$targetShotCount"
                val plan = arcTreatmentPlanCache[cacheKey] ?: run {
                    val requestedMode = expectedInput?.mode ?: ChapterScriptMode.LOCKED
                    val resolved = if (requestedMode != ChapterScriptMode.LOCAL && digests.size >= 3) {
                        try {
                            withScriptExecutionConfig {
                                val llmCfg = resolveLlmConfigForProject(project.id)
                                scriptGenerator.planArcTreatment(
                                    config = llmCfg,
                                    project = project,
                                    chapters = digests,
                                    defaultTargetShotCount = targetShotCount,
                                    budgetGate = { est, label -> assertWithinBudget(project.id, est, label) }
                                )
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            ArcTreatmentPlanner.buildLocalBaselinePlan(project.id, digests, targetShotCount)
                        }
                    } else {
                        ArcTreatmentPlanner.buildLocalBaselinePlan(project.id, digests, targetShotCount)
                    }
                    arcTreatmentPlanCache[cacheKey] = resolved
                    resolved
                }
                ArcTreatmentPlanner.formatChapterHint(plan, episode.episodeNumber)
            }.getOrDefault("")
            listOf(arcTreatmentHint, spoilerSafeBlock).filter { it.isNotBlank() }.joinToString("\n")
        } else {
            ""
        }
        listOf(legacyBlock, v2SpoilerSafeBlock).filter { it.isNotBlank() }.joinToString("\n")
    }.getOrDefault("")

    val mode = expectedInput?.mode ?: ChapterScriptMode.LOCKED
    val chapterText = episode.sourceNovelText
    require(chapterText.isNotBlank()) { "请先保存本章原著正文，再进行忠实拆解" }

    val webtoonScriptState = runCatching { getProjectWebtoonScriptState(project.id) }
        .onFailure { err ->
            scriptDomainLogger.log(java.util.logging.Level.WARNING, "读取跨章关系状态失败（project=${project.id}）", err)
        }
        .getOrDefault(ProjectWebtoonScriptState(projectId = project.id))
    val relationshipBlock = formatRelationshipCardsForPrompt(webtoonScriptState.relationships)
    val characterVoiceBlock = runCatching {
        if (continuityV2Store.hasSnapshot(project.id)) {
            val profiles = continuityV2Store.loadSnapshot(project.id).characterProfiles.associateBy { it.characterId }
            DialogueProofreader.formatCharacterVoiceFingerprintsForPrompt(existingChars, profiles)
        } else ""
    }.getOrDefault("")

    val prevEpisodeCarryOver = runCatching {
        val prevEp = dao.getEpisodeSummaries(project.id)
            .filter { it.episodeNumber < episode.episodeNumber }
            .maxByOrNull { it.episodeNumber }
        val lastShot = prevEp?.let { dao.getEpisodeShots(it.id).map { row -> row.toDomain() }.maxByOrNull { s -> s.shotIndex } }
        val lastSettings = lastShot?.let { readShotImageSettings(it) }
        if (lastShot != null && lastSettings != null) {
            CarryOverWardrobeState(
                sceneId = lastShot.sceneId,
                charIds = lastShot.characterIds.toSet(),
                wardrobe = lastSettings.wardrobeState,
                charWardrobes = lastSettings.characterWardrobeStates
            )
        } else CarryOverWardrobeState()
    }.getOrDefault(CarryOverWardrobeState())

    val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
    val bundle = if (mode == ChapterScriptMode.LOCAL) {
        scriptGenerator.adaptNovelChapterFaithfully(
            com.huangguo.drama.domain.model.LlmModelConfig(apiKey = ""), project,
            episode.episodeNumber, episode.title, chapterText, existingChars, existingScenes,
            previousSummary, targetShotCount, mode = mode,
            tensionArcPreset = webtoonScriptState.tensionArcPreset,
            relationshipContext = relationshipBlock,
            characterVoiceContext = characterVoiceBlock,
            initialWardrobe = prevEpisodeCarryOver.wardrobe,
            initialCharWardrobes = prevEpisodeCarryOver.charWardrobes
        )
    } else withScriptExecutionConfig {
        val llmConfig = resolveLlmConfigForProject(project.id)
        // Resolving the preceding memory and project context can take time on long novels.
        val beforeRequest = dao.getEpisodeShots(episode.id)
        if (onlyIfEmpty && beforeRequest.isNotEmpty()) return@withScriptExecutionConfig null
        check(beforeRequest == shotsAtStart && dao.getEpisode(episode.id)?.toDomain() == episode &&
            originalShots.none { isShotLocked(it.id) || it.hasActiveShotWork() }) { "章节或分镜已变更，已取消拆解" }
        val (targetAgnesImage, scriptSafetyTier) = resolveScriptAgnesAndSafety(project.id)
        withContext(checkpointCommit + com.huangguo.drama.domain.model.ScriptImageModelTarget(targetAgnesImage)) {
            withScriptBilling(project.id) { scriptGenerator.adaptNovelChapterFaithfully(
                config = llmConfig,
                project = if (revisionFeedback.isBlank()) project else project.copy(
                    storyBibleNotes = listOf(
                        project.storyBibleNotes.trim(),
                        "【第 ${episode.episodeNumber} 章分镜修订意见】${revisionFeedback.trim()}"
                    ).filter { it.isNotBlank() }.joinToString("\n")
                ),
                chapterNumber = episode.episodeNumber,
                chapterTitle = episode.title,
                chapterText = chapterText,
                existingCharacters = existingChars,
                existingScenes = existingScenes,
                previousChapterSummary = previousSummary,
                targetShotCount = targetShotCount,
                budgetGate = { est, label -> assertWithinBudget(project.id, est, label) },
                arcContextBlock = arcContextBlock,
                continuityDirectiveBlock = continuityDirectiveBlock,
                mode = mode,
                tensionArcPreset = webtoonScriptState.tensionArcPreset,
                relationshipContext = relationshipBlock,
                characterVoiceContext = characterVoiceBlock,
                cloudSafetyTier = scriptSafetyTier,
                initialWardrobe = prevEpisodeCarryOver.wardrobe,
                initialCharWardrobes = prevEpisodeCarryOver.charWardrobes
            ) }
        }
    } ?: return emptyList()
    require(bundle.shots.isNotEmpty()) { "章节忠实拆解失败：未生成任何分镜" }

    val (characterChanges, charIdRemap) = deduplicateGeneratedCharacters(
        projectId = project.id,
        existingCharacters = existingChars,
        generatedCharacters = bundle.characters
    )

    val sceneNameToId = mutableMapOf<String, String>()
    existingScenes.forEach { existing ->
        val key = normalizeAssetDedupKey(existing.name)
        if (key.isNotBlank()) {
            sceneNameToId.putIfAbsent(key, existing.id)
        }
    }
    val sceneIdRemap = mutableMapOf<String, String>()
    val newScenesToInsert = mutableListOf<SceneAsset>()
    bundle.scenes.forEach { genScene ->
        val key = normalizeAssetDedupKey(genScene.name)
        if (key.isBlank()) return@forEach
        val existingId = sceneNameToId[key]
        if (existingId != null) {
            if (genScene.id != existingId) {
                sceneIdRemap[genScene.id] = existingId
            }
        } else {
            val normalizedScene = if (genScene.projectId == project.id) genScene else genScene.copy(projectId = project.id)
            sceneNameToId[key] = normalizedScene.id
            newScenesToInsert.add(normalizedScene)
        }
    }

    val allCharactersAfterAdapt = (characterChanges + existingChars).distinctBy { it.id }

    val now = System.currentTimeMillis()
    val normalizedShots = bundle.shots.mapIndexed { idx, shot ->
        val remappedCharIds = shot.characterIds
            .map { cid -> charIdRemap[cid] ?: cid }
            .distinct()
        val remappedSceneId = if (shot.sceneId.isNotBlank()) {
            sceneIdRemap[shot.sceneId] ?: shot.sceneId
        } else {
            shot.sceneId
        }
        val baseShot = shot.copy(
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = idx + 1,
            characterIds = remappedCharIds,
            sceneId = remappedSceneId,
            providerId = shot.providerId.ifBlank { project.defaultProviderId },
            updatedAt = now
        )
        baseShot.copy(
            characterIds = enrichShotCharacterIds(baseShot, allCharactersAfterAdapt)
        )
    }

    val resolvedSummary = bundle.storyMemorySummary.trim()
        .ifBlank { bundle.episode.storyMemorySummary.trim() }
        .ifBlank { chapterText.replace(Regex("\\s+"), " ").trim().takeLast(160) }
    val updatedEpisode = episode.copy(
        exportedComicPath = "", exportedAt = 0L,
        synopsis = bundle.episode.synopsis.trim().ifBlank { episode.synopsis },
        hookEnding = bundle.episode.hookEnding.trim().ifBlank { episode.hookEnding },
        storyMemorySummary = resolvedSummary
    )

    var committedShots = normalizedShots
    var committedCharacters = allCharactersAfterAdapt
    var committedScenes = existingScenes
    var committedCharRemap = charIdRemap
    var committedSceneRemap = sceneIdRemap
    val committed = episodeShotMutationLock(episode.id).withLock {
        withScriptEditTransaction {
            val latestShots = dao.getEpisodeShots(episode.id)
            val latestEpisode = dao.getEpisode(episode.id)?.toDomain()
                ?: error("章节已删除或归属已变更")
            check(latestEpisode.projectId == project.id) { "章节已删除或归属已变更" }
            if (onlyIfEmpty && latestShots.isNotEmpty()) return@withScriptEditTransaction false
            val latestProject = dao.getProject(project.id) ?: error("项目已删除，取消提交改编结果")
            // Validate only target-episode invariants so concurrent sibling chapters never invalidate each other.
            check(latestEpisode == episode && latestShots == shotsAtStart &&
                originalShots.none { isShotLocked(it.id) || it.hasActiveShotWork() }) { "改编期间分镜或章节已变更，已取消提交" }
            val latestChars = dao.getCharacters(project.id).map { it.toDomain() }
            val latestScenes = dao.getScenes(project.id).map { it.toDomain() }
            val originalById = existingChars.associateBy { it.id }
            val latestById = latestChars.associateBy { it.id }
            val rebased = bundle.characters.map { generated ->
                val before = originalById[generated.id] ?: return@map generated
                val latest = checkNotNull(latestById[generated.id]) { "改编期间角色已删除，请重新核对" }
                latest.withScriptDetails(generated, baseline = before)
            }
            val (txCharacterChanges, txCharRemap) = deduplicateGeneratedCharacters(
                projectId = project.id,
                existingCharacters = latestChars,
                generatedCharacters = rebased
            )
            val txSceneNameToId = mutableMapOf<String, String>()
            latestScenes.forEach { existing ->
                val key = normalizeAssetDedupKey(existing.name)
                if (key.isNotBlank()) txSceneNameToId.putIfAbsent(key, existing.id)
            }
            val txSceneRemap = mutableMapOf<String, String>()
            val txNewScenes = mutableListOf<SceneAsset>()
            bundle.scenes.forEach { genScene ->
                val key = normalizeAssetDedupKey(genScene.name)
                if (key.isBlank()) return@forEach
                val existingId = txSceneNameToId[key]
                if (existingId != null) {
                    if (genScene.id != existingId) txSceneRemap[genScene.id] = existingId
                } else {
                    val norm = if (genScene.projectId == project.id) genScene else genScene.copy(projectId = project.id)
                    txSceneNameToId[key] = norm.id
                    txNewScenes.add(norm)
                }
            }
            val txAllChars = (txCharacterChanges + latestChars).distinctBy { it.id }
            val txAllScenes = (latestScenes + txNewScenes).distinctBy { it.id }
            val txShots = bundle.shots.mapIndexed { idx, shot ->
                val remappedCharIds = shot.characterIds
                    .map { cid -> txCharRemap[cid] ?: cid }
                    .distinct()
                val remappedSceneId = if (shot.sceneId.isNotBlank()) {
                    txSceneRemap[shot.sceneId] ?: shot.sceneId
                } else {
                    shot.sceneId
                }
                val baseShot = shot.copy(
                    episodeId = episode.id,
                    projectId = project.id,
                    shotIndex = idx + 1,
                    characterIds = remappedCharIds,
                    sceneId = remappedSceneId,
                    providerId = shot.providerId.ifBlank { project.defaultProviderId },
                    updatedAt = now
                )
                baseShot.copy(
                    characterIds = enrichShotCharacterIds(baseShot, txAllChars)
                )
            }
            checkGeneratedShots(project.id, listOf(episode), txShots, txAllChars, txAllScenes)
            if (!bundle.usedRemoteLlm || mode == ChapterScriptMode.LOCKED) {
                require(NovelSourcePassage.verifiedRanges(chapterText, txShots) != null) {
                    "分镜与原文不一致，已取消替换"
                }
            }
            withSnapshotRollback { trackSnapshot ->
                if (originalShots.isNotEmpty()) {
                    trackSnapshot(saveSnapshotWithTakes(project.id, episode.id, "改写前自动备份", originalShots))
                }
                saveScriptCharacterChanges(project.id, latestChars, txCharacterChanges, txNewScenes)
                if (!onlyIfEmpty) {
                    dao.deleteShotsByEpisode(episode.id)
                }
                dao.insertImportedShots(txShots.map { it.toEntity() })
                dao.upsertEpisode(updatedEpisode.toEntity())
                dao.upsertProject(latestProject.copy(updatedAt = System.currentTimeMillis()))
            }
            committedShots = txShots
            committedCharacters = txAllChars
            committedScenes = txAllScenes
            committedCharRemap = txCharRemap
            committedSceneRemap = txSceneRemap
            true
        }
    }
    if (!committed) {
        checkpointCommit.markCommitted()
        return emptyList()
    }
    checkpointCommit.markCommitted()
    if (!onlyIfEmpty && originalShots.isNotEmpty()) {
        val keptIds = committedShots.mapTo(hashSetOf()) { it.id }
        val staleIds = originalShots.map { it.id }.filterNot { it in keptIds }
        if (staleIds.isNotEmpty()) {
            runCatching { deleteShotImageInputs(project.id, staleIds, wholeProject = false) }
        }
    }
    runCatching {
        autoPopulateShotDirectionSettings(
            shots = committedShots,
            projectVisualStyle = project.visualStyle,
            extraBubblesByShotId = bundle.shotExtraBubblesByShotId,
            directionHintsByShotId = bundle.shotDirectionHintsByShotId,
            carryOver = prevEpisodeCarryOver
        )
    }
    if (!bundle.usedRemoteLlm) {
        adaptationFallbacks.putBounded(episode.id, bundle.note.ifBlank { "本章使用本地拆解" })
    } else {
        adaptationFallbacks.remove(episode.id)
    }

    // Auto-run NovelFidelityChecker after chapter adaptation and record result
    try {
        val fidelityReport = NovelFidelityChecker.analyze(
            episode = updatedEpisode,
            shots = committedShots,
            projectCharacters = committedCharacters
        )
        chapterFidelityReportCache.putBounded(episode.id, fidelityReport)
        scriptDomainLogger.info(
            "Chapter ${episode.episodeNumber} fidelity: overall=${fidelityReport.overallFidelityPercent}%, " +
                "dualTrack=${fidelityReport.dualTrackFidelityPercent}%, " +
                "visual=${fidelityReport.visualTranslationPercent}%, " +
                "dialogue=${fidelityReport.dialogueCoveragePercent}%, " +
                "narration=${fidelityReport.narrationCoveragePercent}%, " +
                "missingDialogues=${fidelityReport.missingDialogues.size}, " +
                "missingNarrations=${fidelityReport.missingNarrationSentences.size}"
        )
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
    }

    // Auto-extract and record continuity states (legacy rule-based + V2 delta / fallback)
    try {
        val candidates = continuityStateStore.extractRuleBasedCandidates(
            projectId = project.id,
            episodeIndex = episode.episodeNumber,
            chapterText = chapterText,
            characterNames = committedCharacters.map { it.name }
        )
        if (candidates.isNotEmpty()) {
            continuityStateStore.upsertAutoExtractedEntries(
                projectId = project.id,
                episodeIndex = episode.episodeNumber,
                candidates = candidates
            )
        }
        val parsedDelta = ContinuityDeltaParser.parse(
            rawJson = bundle.continuityDeltaJson,
            projectId = project.id,
            episodeId = episode.id,
            sourceChapterId = episode.id,
            episodeNumber = episode.episodeNumber,
            characters = committedCharacters,
            scenes = committedScenes,
            generatedByLlm = bundle.usedRemoteLlm,
            charIdRemap = committedCharRemap,
            sceneIdRemap = committedSceneRemap
        )
        var committedChapterEvents = parsedDelta?.chapterEvents
        if (parsedDelta != null) {
            continuityV2Store.mutateSnapshot(project.id) { current ->
                val normalizedChapter = parsedDelta.chapterEvents.copy(
                    projectId = project.id,
                    updatedAtMs = System.currentTimeMillis()
                )
                val remainingChapters = current.chapters.filterNot { existing ->
                    if (normalizedChapter.episodeId.isNotBlank() && existing.episodeId.isNotBlank()) {
                        existing.episodeId == normalizedChapter.episodeId
                    } else {
                        existing.sourceChapterId == normalizedChapter.sourceChapterId &&
                            existing.episodeNumber == normalizedChapter.episodeNumber
                    }
                }
                val sortedChapters = (remainingChapters + normalizedChapter).sortedWith(
                    compareBy({ it.episodeNumber }, { it.sourceChapterId }, { it.episodeId })
                )
                val mergedForeshadowings = if (parsedDelta.foreshadowingUpdates.isNotEmpty()) {
                    val upserts = ContinuityDeltaParser.resolveForeshadowingUpserts(
                        projectId = project.id,
                        episodeNumber = episode.episodeNumber,
                        existing = current.foreshadowings,
                        updates = parsedDelta.foreshadowingUpdates
                    )
                    val upsertIds = upserts.mapTo(HashSet()) { it.id }
                    (current.foreshadowings.filterNot { it.id in upsertIds } + upserts)
                        .sortedWith(compareBy({ it.plantedEpisode }, { it.id }))
                } else {
                    current.foreshadowings
                }
                current.copy(
                    chapters = sortedChapters,
                    foreshadowings = mergedForeshadowings
                )
            }
        } else if (continuityV2Store.hasSnapshot(project.id) && candidates.isNotEmpty()) {
            val fallbackEvents = ContinuityDeltaParser.buildFallbackChapterEvents(
                projectId = project.id,
                episodeId = episode.id,
                sourceChapterId = episode.id,
                episodeNumber = episode.episodeNumber,
                candidates = candidates,
                characters = committedCharacters
            )
            committedChapterEvents = fallbackEvents
            continuityV2Store.upsertChapterEvents(project.id, fallbackEvents)
        }
        // Re-read fresh relationship state after long LLM call so user edits or auto-lock toggles aren't stale.
        val freshWebtoonScriptState = runCatching { getProjectWebtoonScriptState(project.id) }
            .getOrDefault(webtoonScriptState)
        val proposals = WebtoonRelationshipProposalEngine.extractProposals(
            projectId = project.id,
            episodeNumber = episode.episodeNumber,
            existingCards = freshWebtoonScriptState.relationships,
            chapterEvents = committedChapterEvents,
            shots = committedShots,
            characterNameById = committedCharacters.associate { it.id to it.name }
        )
        if (proposals.isNotEmpty()) {
            if (freshWebtoonScriptState.autoLockProposals) {
                autoApplyHighConfidenceProposals(project.id, proposals)
            } else {
                appendRelationshipUpdateProposals(project.id, proposals)
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Exception) {
        scriptDomainLogger.log(
            java.util.logging.Level.WARNING,
            "话末连续性/关系更新提案提取失败（project=${project.id}, ep=${episode.episodeNumber}），不影响章节保存",
            err
        )
        chapterContinuityWarningCache.putBounded(
            episode.id,
            "第${episode.episodeNumber}话话末关系提案提取异常：${err.message ?: err.javaClass.simpleName}"
        )
    }

    return committedShots
}

private val chapterContinuityWarningCache = java.util.concurrent.ConcurrentHashMap<String, String>()

/** 读取某章最近一次非阻塞话末连续性/关系提案提取告警（无告警返回 null）。 */
fun DramaRepository.lastChapterContinuityWarning(episodeId: String): String? =
    chapterContinuityWarningCache[episodeId]

const val MAX_BATCH_ADAPT_CONCURRENCY = 16

private val arcTreatmentPlanCache = java.util.concurrent.ConcurrentHashMap<String, com.huangguo.drama.data.remote.ArcTreatmentPlan>()

internal suspend fun DramaRepository.batchAdaptChaptersFaithfullyImpl(
    projectId: String,
    episodeIds: List<String>,
    targetShotCount: Int,
    maxConcurrency: Int = 1,
    onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
): Result<Int> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val allSummaries = dao.getEpisodeSummaries(projectId)
        .sortedBy { it.episodeNumber }
    val selection = episodeIds.toSet()
    val index = dao.getEpisodeIndex(projectId)
    val populated = index.filter { it.totalShots > 0 }.mapTo(hashSetOf()) { it.id }
    val withSource = index.filter { it.sourceCodePoints > 0 }.mapTo(hashSetOf()) { it.id }
    val targetEpisodes = allSummaries.filter { ep ->
        (selection.isEmpty() || ep.id in selection) && ep.id in withSource && ep.id !in populated
    }
    if (targetEpisodes.isEmpty()) return@runSuspendCatching 0

    val skipped = allSummaries.filter { (selection.isEmpty() || it.id in selection) && it.id in populated }
        .map { "第${it.episodeNumber}章（已有分镜）" }
    runFaithfulBatch(
        targetEpisodes = targetEpisodes,
        alreadyPopulated = skipped,
        onProgress = onProgress,
        maxConcurrency = maxConcurrency,
        adapt = { id ->
            adaptImportedChapterFaithfullyImpl(id, targetShotCount, onlyIfEmpty = true, expectedProjectId = projectId)
        }
    )
}

suspend fun runFaithfulBatch(
    targetEpisodes: List<EpisodeSummaryRow>,
    alreadyPopulated: List<String>,
    onProgress: (Int, Int, String) -> Unit,
    maxConcurrency: Int = 1,
    adapt: suspend (String) -> Result<List<StoryboardShot>>
): Int {
    val total = targetEpisodes.size
    val concurrency = maxConcurrency.coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)
    val skipped = alreadyPopulated.toMutableList()
    val succeeded = mutableListOf<String>()
    val failures = mutableListOf<String>()
    val pending = mutableListOf<String>()
    var paused: BudgetExceededException? = null
    if (concurrency <= 1) {
        targetEpisodes.sortedBy { it.episodeNumber }.forEachIndexed { index, ep ->
            currentCoroutineContext().ensureActive()
            val label = chapterDisplayLabel(ep.episodeNumber, ep.title)
            if (paused != null) {
                pending += label
                return@forEachIndexed
            }
            onProgress(index + 1, total, "正在忠实拆解（${index + 1}/$total）：$label")
            val result = adapt(ep.id)
            when (val err = result.exceptionOrNull()) {
                is CancellationException -> throw err
                is BudgetExceededException -> {
                    paused = err
                    pending += "$label（请求已中止：${err.message}）"
                }
                null -> if (result.getOrThrow().isEmpty()) skipped += "$label（已有分镜）" else succeeded += label
                else -> failures += "$label（${err.message ?: "未知错误"}）"
            }
        }
    } else {
        val semaphore = Semaphore(concurrency)
        val stateMutex = Mutex()
        var completedCount = 0
        coroutineScope {
            for (ep in targetEpisodes) {
                launch {
                    val label = chapterDisplayLabel(ep.episodeNumber, ep.title)
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val alreadyPaused = stateMutex.withLock {
                            if (paused != null) {
                                pending += label
                                completedCount++
                                true
                            } else {
                                false
                            }
                        }
                        if (alreadyPaused) return@withPermit
                        val startDone = stateMutex.withLock { completedCount }
                        onProgress(startDone, total, "正在忠实拆解（$startDone/$total，${concurrency}线程）：$label")
                        val result = adapt(ep.id)
                        val (progressSnapshot, outcomeLabel) = stateMutex.withLock {
                            val outcome = when (val err = result.exceptionOrNull()) {
                                is CancellationException -> throw err
                                is BudgetExceededException -> {
                                    if (paused == null) paused = err
                                    pending += "$label（请求已中止：${err.message}）"
                                    "已暂停"
                                }
                                null -> if (result.getOrThrow().isEmpty()) {
                                    skipped += "$label（已有分镜）"
                                    "已跳过"
                                } else {
                                    succeeded += label
                                    "成功"
                                }
                                else -> {
                                    failures += "$label（${err.message ?: "未知错误"}）"
                                    "失败"
                                }
                            }
                            completedCount++
                            completedCount to outcome
                        }
                        onProgress(progressSnapshot, total, "$outcomeLabel（$progressSnapshot/$total，${concurrency}线程）：$label")
                    }
                }
            }
        }
    }
    if (failures.isNotEmpty() || pending.isNotEmpty()) {
        val summary = listOf("成功" to succeeded, "跳过" to skipped, "失败" to failures, "未开始或暂停" to pending)
            .joinToString("\n") { (state, labels) -> "$state ${labels.size}：${labels.joinToString("、").ifEmpty { "无" }}" }
        if (paused != null) throw BudgetExceededException("请求已中止，后续章节未请求。\n$summary")
        throw IllegalStateException(summary)
    }
    return succeeded.size
}

data class BiblePart(val label: String, val marker: String, val text: String)

private const val BIBLE_CHUNK_TARGET_CHARS = 11_500
private const val BIBLE_CHUNK_OVERLAP_CHARS = 400
private const val LEGACY_BIBLE_CHUNK_CHARS = 11_900
private val BIBLE_PARAGRAPH_BREAK = Regex("""\r?\n\s*\r?\n|\r?\n""")
private val BIBLE_SENTENCE_BREAK = Regex("""[。！？!?；;][”」』"'）)]?""")

private fun biblePartFromRange(number: Int, text: String, kind: String, start: Int, end: Int): BiblePart? {
    val chunk = text.substring(start, end)
    if (chunk.isBlank()) return null
    val label = "第${number}章$kind[$start,$end)"
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(chunk.toByteArray())
        .take(12).joinToString("") { "%02x".format(it) }
    return BiblePart(label, "【来源：$label · $digest】", chunk)
}

private fun legacyBibleParts(number: Int, text: String, kind: String): Sequence<BiblePart> = sequence {
    if (text.isBlank()) return@sequence
    var start = 0
    while (start < text.length) {
        var end = minOf(start + LEGACY_BIBLE_CHUNK_CHARS, text.length)
        if (end < text.length && text[end - 1].isHighSurrogate()) end--
        biblePartFromRange(number, text, kind, start, end)?.let { yield(it) }
        start = end
    }
}

// Content-addressed checkpoints live with the notes, so backup/restore also preserves progress.
// Long chapters split on paragraph/sentence boundaries with a ~400-char overlap window so characters
// spanning chunk boundaries are not severed in half.
fun bibleParts(number: Int, text: String, kind: String): Sequence<BiblePart> = sequence {
    if (text.isBlank()) return@sequence
    var start = 0
    while (start < text.length) {
        val rawEnd = minOf(start + BIBLE_CHUNK_TARGET_CHARS, text.length)
        var end = rawEnd
        if (rawEnd < text.length) {
            val minCut = maxOf(start + 1, rawEnd - 1_200)
            val window = text.substring(minCut, rawEnd)
            val paraCut = BIBLE_PARAGRAPH_BREAK.findAll(window).lastOrNull()?.let { minCut + it.range.last + 1 }
            val sentCut = BIBLE_SENTENCE_BREAK.findAll(window).lastOrNull()?.let { minCut + it.range.last + 1 }
            end = paraCut ?: sentCut ?: rawEnd
            if (end <= start) end = rawEnd
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
        }
        biblePartFromRange(number, text, kind, start, end)?.let { yield(it) }
        if (end >= text.length) break

        val overlapTarget = (end - BIBLE_CHUNK_OVERLAP_CHARS).coerceAtLeast(start + 1)
        val overlapSearchStart = (end - 600).coerceAtLeast(start + 1)
        val overlapSearchEnd = (end - 150).coerceAtLeast(overlapSearchStart)
        var nextStart = overlapTarget
        if (overlapSearchEnd > overlapSearchStart) {
            val overlapWindow = text.substring(overlapSearchStart, overlapSearchEnd)
            val snapped = BIBLE_PARAGRAPH_BREAK.findAll(overlapWindow)
                .map { overlapSearchStart + it.range.last + 1 }
                .minByOrNull { kotlin.math.abs(it - overlapTarget) }
                ?: BIBLE_SENTENCE_BREAK.findAll(overlapWindow)
                    .map { overlapSearchStart + it.range.last + 1 }
                    .minByOrNull { kotlin.math.abs(it - overlapTarget) }
            if (snapped != null && snapped in (start + 1) until end) {
                nextStart = snapped
            }
        }
        if (nextStart < text.length && nextStart > 0 && text[nextStart].isLowSurrogate()) nextStart--
        start = nextStart.coerceIn(start + 1, end)
    }
}

private fun biblePartsForMarkers(number: Int, text: String, kind: String, markers: Set<String>): Sequence<BiblePart> {
    if (text.length > BIBLE_CHUNK_TARGET_CHARS && markers.isNotEmpty()) {
        val legacy = legacyBibleParts(number, text, kind).toList()
        val hasLegacyProgress = legacy.any {
            it.marker in markers || it.marker + LOCAL_BIBLE in markers || it.marker + LEGACY_LOCAL_BIBLE in markers
        }
        if (hasLegacyProgress) return legacy.asSequence()
    }
    return bibleParts(number, text, kind)
}

private fun Episode.bibleParts(markers: Set<String> = emptySet()) = if (sourceNovelText.isNotBlank()) {
    biblePartsForMarkers(episodeNumber, sourceNovelText, "正文", markers)
} else biblePartsForMarkers(episodeNumber, synopsis, "梗概", markers)

private const val LEGACY_LOCAL_BIBLE = "（本地规则）"
private const val LOCAL_BIBLE = "（本地规则 v2）"

private fun String.bibleMarkers() = lineSequence().filter { it.startsWith("【来源：") }.toHashSet()

suspend fun DramaRepository.storyBibleCoverage(projectId: String): String {
    val project = checkNotNull(dao.getProject(projectId))
    val markers = project.storyBibleNotes.bibleMarkers()
    val rows = dao.getEpisodeSummaries(projectId).sortedBy { it.episodeNumber }
    val covered = mutableListOf<String>()
    val pending = mutableListOf<String>()
    val empty = mutableListOf<Int>()
    fun record(part: BiblePart) {
        when {
            part.marker in markers -> covered += part.label
            part.marker + LOCAL_BIBLE in markers -> covered += part.label + LOCAL_BIBLE
            part.marker + LEGACY_LOCAL_BIBLE in markers -> pending += "${part.label}（待本地重提）"
            else -> pending += part.label
        }
    }
    for (row in rows) {
        val episode = checkNotNull(dao.getEpisode(row.id)).toDomain()
        if (episode.sourceNovelText.isBlank() && episode.synopsis.isBlank()) empty += row.episodeNumber
        episode.bibleParts(markers).forEach(::record)
    }
    if (covered.isEmpty() && pending.isEmpty()) {
        biblePartsForMarkers(0, project.logline, "项目简介", markers).forEach(::record)
    }
    return buildString {
        append("已覆盖：").append(covered.joinToString("、").ifEmpty { "无" })
        append("；待补齐：").append(pending.joinToString("、").ifEmpty { "无" })
        if (pending.isNotEmpty()) append("（再次提取将从未覆盖处继续）")
        if (empty.isNotEmpty()) append("；缺少正文和梗概：第${empty.joinToString("、")}章")
    }
}

internal suspend fun DramaRepository.extractStoryBibleFromNovelImpl(projectId: String): Result<Pair<Int, Int>> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val episodeSummaries = dao.getEpisodeSummaries(projectId)
        .sortedBy { it.episodeNumber }
    val episodes = mutableListOf<Episode>()
    val parts = mutableListOf<BiblePart>()
    val markers = project.storyBibleNotes.bibleMarkers()
    var hasText = false
    var refreshLocal = false
    var remaining = 12_000
    fun accept(part: BiblePart, episode: Episode? = null): Boolean {
        if (part.marker in markers || part.marker + LOCAL_BIBLE in markers) return true
        // Never send previously processed local text to a model as a side effect of an upgrade.
        val legacy = part.marker + LEGACY_LOCAL_BIBLE in markers
        if (parts.isNotEmpty() && legacy != refreshLocal) return false
        val length = part.label.length + part.text.length + 5
        if (length > remaining) return false
        refreshLocal = legacy
        parts += part
        if (episode != null && episodes.lastOrNull()?.id != episode.id) episodes += episode
        remaining -= length
        return true
    }
    chapters@ for (row in episodeSummaries) {
        currentCoroutineContext().ensureActive()
        val episode = checkNotNull(dao.getEpisode(row.id)).toDomain()
        for (part in episode.bibleParts(markers)) {
            hasText = true
            if (!accept(part, episode)) break@chapters
        }
    }
    if (!hasText) {
        require(project.logline.isNotBlank()) { "项目暂无小说正文或剧情简介" }
        for (part in biblePartsForMarkers(0, project.logline, "项目简介", markers)) {
            if (!accept(part)) break
        }
    }
    if (parts.isEmpty()) return@runSuspendCatching 0 to 0
    val combinedText = parts.joinToString("\n\n") { "【${it.label}】\n${it.text}" }
    val sourceText = parts.joinToString("\n\n") { it.text }

    val existingChars = dao.getCharacters(projectId).map { it.toDomain() }
    val existingScenes = dao.getScenes(projectId).map { it.toDomain() }
    val extraction = withScriptExecutionConfig {
        val llmConfig = if (refreshLocal) null else resolveLlmConfigForProject(projectId)
        withContext(Dispatchers.Default) {
            withScriptBilling(projectId) {
                scriptGenerator.extractStoryBibleWithNames(
                    config = llmConfig,
                    title = project.title,
                    genre = project.genre,
                    sampledNovelText = combinedText,
                    sourceText = sourceText,
                    budgetGate = { est, label -> assertWithinBudget(projectId, est, label) },
                    existingCharacters = existingChars
                ).getOrThrow()
            }
        }
    }
    val storyBibleText = extraction.text.trim()
    val candidateScenes = if (extraction.scenes.isNotEmpty()) {
        extraction.scenes.map { sc ->
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = sc.name,
                environmentPrompt = sc.environmentPrompt.ifBlank {
                    "原著场景：${sc.name}，${ComicAspectRatio.fromRatio(project.aspectRatio).displayName}，符合原著的空间布局与陈设"
                },
                lightingStyle = sc.lightingStyle.ifBlank { "符合场景时间与氛围的光影" }
            )
        }
    } else {
        parts.flatMap { extractOfflineScenesFromNovel(projectId, project.aspectRatio, it.text) }
    }

    val existingById = existingChars.associateByTo(LinkedHashMap()) { it.id }
    val workingChars = existingChars.toMutableList()
    val modifiedExistingIds = LinkedHashSet<String>()
    val newCharacters = mutableListOf<CharacterAsset>()

    fun mergeEntryIntoExisting(
        targetId: String,
        entry: com.huangguo.drama.data.remote.LlmScriptGenerator.StoryBibleCharacterEntry
    ) {
        val current = existingById[targetId] ?: workingChars.firstOrNull { it.id == targetId } ?: return
        val entryName = entry.name.trim()
        val extraAliases = buildList {
            addAll(entry.aliases)
            if (entryName.isNotEmpty() && normalizeAssetDedupKey(entryName) != normalizeAssetDedupKey(current.name)) {
                add(entryName)
            }
        }
        val mergedAliases = CharacterNameMatcher.normalizeAliases(current.name, current.aliases + extraAliases)
        val incomingTier = CharacterRoleTier.fromRaw(entry.tier, fallback = current.roleTier)
        val mergedTier = if (incomingTier.priority > current.roleTier.priority) incomingTier else current.roleTier
        val mergedRoleTag = if ((current.roleTag.isBlank() || current.roleTag == "待确认") && entry.roleTag.isNotBlank()) {
            entry.roleTag.trim()
        } else {
            current.roleTag
        }
        val mergedAppearance = if (
            (current.appearancePrompt.isBlank() || current.appearancePrompt.startsWith("原著人物（")) &&
            entry.staticAppearance.isNotBlank()
        ) {
            entry.staticAppearance.trim()
        } else {
            current.appearancePrompt
        }
        val mergedWardrobe = if (
            (current.wardrobePrompt.isBlank() || current.wardrobePrompt == "契合原著时代与身份的服装") &&
            entry.dynamicWardrobe.isNotBlank()
        ) {
            entry.dynamicWardrobe.trim()
        } else {
            current.wardrobePrompt
        }
        val updated = current.copy(
            aliases = mergedAliases,
            roleTier = mergedTier,
            roleTag = mergedRoleTag,
            appearancePrompt = mergedAppearance,
            wardrobePrompt = mergedWardrobe
        )
        if (updated != current) {
            val idx = workingChars.indexOfFirst { it.id == targetId }
            if (idx >= 0) workingChars[idx] = updated
            if (targetId in existingById) {
                existingById[targetId] = updated
                modifiedExistingIds.add(targetId)
            }
        }
    }

    if (extraction.newCharacters.isNotEmpty() || extraction.updatedCharacters.isNotEmpty()) {
        extraction.updatedCharacters.forEach { entry ->
            val index = CharacterNameMatcher.buildUniqueNameIndex(workingChars)
            val matchId = index[normalizeAssetDedupKey(entry.name)]
                ?: entry.aliases.firstNotNullOfOrNull { index[normalizeAssetDedupKey(it)] }
            if (matchId != null) {
                mergeEntryIntoExisting(matchId, entry)
            }
        }
        extraction.newCharacters.forEach { entry ->
            val cleanName = entry.name.trim()
            val key = normalizeAssetDedupKey(cleanName)
            if (cleanName.isBlank() || key.isEmpty()) return@forEach
            val index = CharacterNameMatcher.buildUniqueNameIndex(workingChars)
            val existingMatchId = index[key]
                ?: workingChars.firstOrNull { normalizeAssetDedupKey(it.name) == key }?.id
                ?: entry.aliases.firstNotNullOfOrNull { index[normalizeAssetDedupKey(it)] }
            if (existingMatchId != null) {
                mergeEntryIntoExisting(existingMatchId, entry)
            } else {
                val tier = CharacterRoleTier.fromRaw(entry.tier, fallback = CharacterRoleTier.SUPPORTING)
                val roleTag = entry.roleTag.trim().ifBlank { tier.label }
                val appearance = entry.staticAppearance.trim()
                    .ifBlank { "原著人物（$cleanName），外貌与神态符合原著描写" }
                val wardrobe = entry.dynamicWardrobe.trim()
                    .ifBlank { "契合原著时代与身份的服装" }
                val created = CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = cleanName,
                    roleTag = roleTag,
                    appearancePrompt = appearance,
                    wardrobePrompt = wardrobe,
                    aliases = CharacterNameMatcher.normalizeAliases(cleanName, entry.aliases),
                    roleTier = tier
                )
                workingChars.add(created)
                newCharacters.add(created)
            }
        }
    } else {
        extraction.names.forEach { name ->
            val key = normalizeAssetDedupKey(name)
            if (key.isEmpty()) return@forEach
            val index = CharacterNameMatcher.buildUniqueNameIndex(workingChars)
            val exists = key in index || workingChars.any { normalizeAssetDedupKey(it.name) == key }
            if (!exists) {
                val created = pendingCharacter(projectId, name)
                workingChars.add(created)
                newCharacters.add(created)
            }
        }
    }
    val updatedExistingCharacters = modifiedExistingIds.mapNotNull { existingById[it] }

    val existingSceneNames = existingScenes
        .map { normalizeAssetDedupKey(it.name) }
        .filter { it.isNotBlank() }
        .toMutableSet()
    val newScenes = mutableListOf<SceneAsset>()
    candidateScenes.forEach { scene ->
        val key = normalizeAssetDedupKey(scene.name)
        if (key.isNotBlank() && existingSceneNames.add(key)) {
            newScenes.add(if (scene.projectId == projectId) scene else scene.copy(projectId = projectId))
        }
    }

    check(storyBibleText.isNotBlank()) { "未返回有效的设定摘要，请重试" }
    val extractedDigest = buildString {
        append(storyBibleText)
        if (newCharacters.isNotEmpty()) {
            if (isNotEmpty()) append("\n")
            append("【提取人物】").append(newCharacters.joinToString("、") { it.name })
        }
        if (updatedExistingCharacters.isNotEmpty()) {
            if (isNotEmpty()) append("\n")
            append("【补充人物】").append(updatedExistingCharacters.joinToString("、") { it.name })
        }
        if (newScenes.isNotEmpty()) {
            if (isNotEmpty()) append("\n")
            append("【提取场景】").append(newScenes.joinToString("、") { it.name })
        }
        parts.forEach {
            append('\n').append(it.marker)
            if (extraction.local) append(LOCAL_BIBLE)
        }
    }.trim()

    if (extractedDigest.isNotBlank()) {
        val currentNotes = project.storyBibleNotes.trim()
        val mergedNotes = when {
            currentNotes.isBlank() -> extractedDigest
            currentNotes.contains(extractedDigest) -> currentNotes
            refreshLocal -> refreshLocalDigest(
                notes = currentNotes,
                digest = extractedDigest,
                parts = parts,
                oldExcerpt = scriptGenerator.localStoryExcerpt(combinedText),
                legacyExcerpt = scriptGenerator.localStoryExcerpt(sourceText)
            )
            else -> "$currentNotes\n\n$extractedDigest"
        }
        withScriptEditTransaction {
            checkScriptInputs(project, existingChars, existingScenes, episodeSummaries, episodes)
            insertScriptAssets(project.id, newCharacters, newScenes)
            if (updatedExistingCharacters.isNotEmpty()) {
                dao.upsertCharacters(updatedExistingCharacters.map { it.toEntity() })
            }
            val latest = checkNotNull(dao.getProject(projectId))
            dao.upsertProject(latest.copy(storyBibleNotes = mergedNotes, updatedAt = System.currentTimeMillis()))
        }
    }

    newCharacters.size to newScenes.size
}

/** Replace a recognizable generated block only. Keep edited or partial blocks intact. */
private fun refreshLocalDigest(
    notes: String,
    digest: String,
    parts: List<BiblePart>,
    oldExcerpt: String,
    legacyExcerpt: String = oldExcerpt
): String {
    val sources = parts.joinToString("\n") { it.marker + LEGACY_LOCAL_BIBLE }
    val end = notes.indexOf(sources)
    val start = if (end >= 0) notes.lastIndexOf("【本地规则提取】", end) else -1
    fun preserveNotes() = "$digest\n\n$notes"
    if (end < 0 || start < 0 || (start > 0 && notes[start - 1] != '\n')) return preserveNotes()
    val after = end + sources.length
    if (after < notes.length && (notes[after] != '\n' || notes.startsWith("\n【来源：", after))) return preserveNotes()
    val coreCharMarkerIdx = notes.indexOf("\n【核心人物】", start)
    if (coreCharMarkerIdx !in start until end) return preserveNotes()
    val headerLines = notes.substring(start, coreCharMarkerIdx).lines()
    val validHeader = headerLines.size == 3 &&
        headerLines[0].startsWith("【本地规则提取】") &&
        headerLines[1].startsWith("【作品】") &&
        headerLines[2].startsWith("【题材风格参考")
    if (!validHeader) return preserveNotes()
    val fields = notes.substring(coreCharMarkerIdx + 1, end).trimEnd().lines()
    val validExcerpts = listOf(oldExcerpt, legacyExcerpt)
        .map { it.ifBlank { "原文暂无可摘录内容" } }
        .mapTo(hashSetOf()) { "【核心设定与主线】$it" }
    if (fields.size !in 2..4 || fields[1] !in validExcerpts) return preserveNotes()
    val currentNames = digest.lineSequence().filter { it.startsWith("【核心人物】") || it.startsWith("【提取人物】") }
        .flatMap { it.substringAfter('】').split('、') }.toSet()
    fun generatedList(line: String, label: String): Boolean = line.startsWith(label) &&
        line.removePrefix(label).split('、').all { name ->
            name.length in 2..11 && parts.any { name in it.text } &&
                (label == "【提取场景】" || name in currentNames || NovelCharacterNameExtractor.isNarrativeFragment(name))
        }
    val emptyCharacterLines = setOf(
        "【核心人物】此段未识别到明确角色，请核对原文",
        "【核心人物】本批未识别到明确姓名，可继续提取后续章节或手动添加角色"
    )
    if (fields[0] !in emptyCharacterLines && !generatedList(fields[0], "【核心人物】")) return preserveNotes()
    if (fields.drop(2).any { !generatedList(it, "【提取人物】") && !generatedList(it, "【提取场景】") }) return preserveNotes()
    return notes.replaceRange(start, after, digest)
}

internal fun DramaRepository.buildStratifiedNovelSampleImpl(
    episodes: List<Episode>,
    fallbackLogline: String,
    maxChars: Int): String {
    val chapters = episodes
        .sortedBy { it.episodeNumber }
        .map { it.sourceNovelText.trim() }
        .filter { it.isNotEmpty() }
    if (chapters.isEmpty()) {
        return buildList {
            episodes.sortedBy { it.episodeNumber }.forEach { ep ->
                val syn = ep.synopsis.trim()
                if (syn.isNotEmpty()) add(syn)
            }
            val logline = fallbackLogline.trim()
            if (logline.isNotEmpty()) add(logline)
        }.joinToString("\n\n").take(maxChars).trim()
    }
    val fullText = chapters.joinToString("\n\n")
    if (fullText.length <= maxChars) {
        return fullText
    }
    val segmentBudget = ((maxChars - 64).coerceAtLeast(3) / 3).coerceAtLeast(1)
    val headSlice = if (chapters.size >= 3) {
        chapters.first().take(segmentBudget)
    } else {
        fullText.take(segmentBudget)
    }
    val midSlice = if (chapters.size >= 3) {
        val midChapter = chapters[chapters.size / 2]
        if (midChapter.length <= segmentBudget) {
            midChapter
        } else {
            val start = ((midChapter.length - segmentBudget) / 2).coerceAtLeast(0)
            midChapter.substring(start, (start + segmentBudget).coerceAtMost(midChapter.length))
        }
    } else {
        val midStart = ((fullText.length - segmentBudget) / 2).coerceAtLeast(0)
        fullText.substring(midStart, (midStart + segmentBudget).coerceAtMost(fullText.length))
    }
    val tailSlice = if (chapters.size >= 3) {
        chapters.last().takeLast(segmentBudget)
    } else {
        fullText.takeLast(segmentBudget)
    }
    return listOf(
        "【开篇采样】\n$headSlice",
        "【中段采样】\n$midSlice",
        "【尾声采样】\n$tailSlice"
    ).joinToString("\n\n").take(maxChars).trim()
}

internal suspend fun DramaRepository.importNovelDocxAsProjectImpl(
    inputStream: InputStream,
    defaultTitle: String,
    genre: DramaGenre,
    aspectRatio: String
): Result<DramaProject> = runSuspendCatching {
    val safeTitle = defaultTitle.trim().ifBlank { "未命名小说" }
    val parsed = withContext(Dispatchers.IO) {
        NovelChapterParser.parseDocx(
            inputStream = inputStream,
            defaultTitle = safeTitle
        )
    }
    persistParsedNovelAsProject(
        parsed = parsed,
        fallbackTitle = safeTitle,
        genre = genre,
        aspectRatio = aspectRatio
    )
}

internal suspend fun DramaRepository.importNovelMarkdownAsProjectImpl(
    rawText: String,
    defaultTitle: String,
    genre: DramaGenre,
    aspectRatio: String
): Result<DramaProject> = runSuspendCatching {
    require(rawText.isNotBlank()) { "Markdown 小说正文不能为空" }
    val safeTitle = defaultTitle.trim().ifBlank { "未命名小说" }
    val parsed = withContext(Dispatchers.IO) {
        NovelChapterParser.parseMarkdown(
            rawText = rawText,
            defaultTitle = safeTitle
        )
    }
    persistParsedNovelAsProject(
        parsed = parsed,
        fallbackTitle = safeTitle,
        genre = genre,
        aspectRatio = aspectRatio
    )
}

suspend fun DramaRepository.persistParsedNovelAsProject(
    parsed: ParsedNovelBook,
    fallbackTitle: String,
    genre: DramaGenre,
    aspectRatio: String
): DramaProject {
    require(parsed.chapters.isNotEmpty()) { "小说未解析出有效章节" }
    val resolvedTitle = parsed.bookTitle.trim().ifBlank { fallbackTitle }
    val resolvedRatio = ComicAspectRatio.fromRatio(aspectRatio).ratio
    val previewLogline = parsed.chapters.firstOrNull()?.content
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        ?.take(120)
        .orEmpty()
        .ifBlank { "基于《$resolvedTitle》原著章节改编（共${parsed.chapters.size}章）" }

    val activeProvider = runSuspendCatching { configStore.activeProviderIdFlow.first() }.getOrDefault("local_keyframe")
    val created = createProject(
        title = resolvedTitle,
        genre = genre,
        logline = previewLogline,
        visualStyle = "漫画分格构图，人物造型统一，光影层次清晰",
        providerId = activeProvider,
        aspectRatio = resolvedRatio
    )
    try {
        importNovelBook(created.id, parsed).getOrThrow()
        return created
    } catch (t: Throwable) {
        withContext(NonCancellable) {
            runCatching { dao.deleteProjectCascade(created.id) }
        }
        throw t
    }
}

internal fun DramaRepository.getProjectGlossaryImpl(projectId: String): ProjectGlossaryConfig {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty()) return ProjectGlossaryConfig()
    val file = glossaryFile(cleanId)
    if (!file.exists() || !file.isFile) return ProjectGlossaryConfig()
    return runCatching {
        val raw = file.readText(Charsets.UTF_8).trim()
        if (raw.isEmpty()) {
            ProjectGlossaryConfig()
        } else {
            repoJson.decodeFromString<ProjectGlossaryConfig>(raw)
        }
    }.getOrDefault(ProjectGlossaryConfig())
}

internal suspend fun DramaRepository.saveProjectGlossaryImpl(projectId: String, config: ProjectGlossaryConfig) {
    val cleanId = projectId.trim()
    require(cleanId.isNotEmpty()) { "项目 ID 不能为空" }
    val sanitized = ProjectGlossaryConfig(
        pronunciationMap = config.pronunciationMap
            .entries
            .mapNotNull { (k, v) ->
                val cleanKey = k.trim()
                val cleanVal = v.trim()
                if (cleanKey.isNotEmpty() && cleanVal.isNotEmpty()) cleanKey to cleanVal else null
            }
            .toMap(),
        customNegativePrompt = config.customNegativePrompt.trim(),
        introVideoPath = config.introVideoPath.trim(),
        outroVideoPath = config.outroVideoPath.trim()
    )
    glossaryMutex.withLock {
        withContext(Dispatchers.IO) {
            val encoded = repoJson.encodeToString(sanitized)
            atomicWriteText(glossaryFile(cleanId), encoded)
        }
    }
}

internal fun DramaRepository.glossaryFile(projectId: String): File =
    File(exportsDir.parentFile ?: exportsDir, "project_glossary_${sanitizeToken(projectId, "proj")}.json")

internal fun DramaRepository.applyPronunciationGlossary(text: String, pronunciationMap: Map<String, String>): String {
    if (text.isBlank() || pronunciationMap.isEmpty()) return text
    var result = text
    pronunciationMap.entries
        .filter { it.key.isNotBlank() && it.value.isNotBlank() }
        .sortedByDescending { it.key.length }
        .forEach { (term, replacement) ->
            result = result.replace(term, replacement)
        }
    return result
}

internal fun DramaRepository.estimatePromptTokens(positive: String, negative: String): Int {
    val combined = "$positive $negative".trim()
    if (combined.isEmpty()) return 0
    var cjkCount = 0
    var nonCjkChars = 0
    for (ch in combined) {
        if (ch.code in 0x4E00..0x9FFF || ch.code in 0x3000..0x303F || ch.code in 0xFF00..0xFFEF) {
            cjkCount++
        } else if (!ch.isWhitespace()) {
            nonCjkChars++
        }
    }
    return (cjkCount + ceil(nonCjkChars / 4.0).toInt()).coerceAtLeast(1)
}

internal suspend fun DramaRepository.previewCompiledShotPromptImpl(
    projectId: String,
    shotId: String
): Result<CompiledPromptPreview> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    require(shot.projectId == projectId) { "分镜不属于当前项目" }
    prepareShotImage(shot).preview
}

private fun pendingCharacter(projectId: String, name: String) = CharacterAsset(
    id = "char_${UUID.randomUUID().toString().take(8)}",
    projectId = projectId,
    name = name,
    roleTag = "待确认",
    appearancePrompt = "原著人物（$name），外貌与神态符合原著描写",
    wardrobePrompt = "契合原著时代与身份的服装"
)

internal fun DramaRepository.extractOfflineScenesFromNovel(
    projectId: String,
    aspectRatio: String,
    novelText: String
): List<SceneAsset> {
    val pattern = Regex(
        "([\u4e00-\u9fa5]{0,8}?)(宴会厅|议事厅|会议室|办公室|大厅|书房|密室|天台|长廊|走廊|庭院|院落|花园|客栈|酒楼|茶馆|山洞|山谷|竹林|树林|大殿|宫殿|城门|街道|小巷|巷口|码头|车站|医院|病房|教室|宿舍|公寓|别墅|老宅|祠堂|茶室|咖啡馆|酒吧|餐厅|广场|江边|河畔|海边|荒野|营地|客厅|卧室|阳台|古镇|村口|山庄|阁楼|城楼|演武场|祭坛)"
    )
    val boundary = Regex("来到|走进|踏入|走出|回到|位于|推开|穿过|进入|[在从向往到的着了]|[一两几这那][条家间座个处栋]")
    val counts = linkedMapOf<String, Int>()
    pattern.findAll(novelText).forEach { match ->
        val prefix = boundary.split(match.groupValues[1]).last().takeIf { it.length in 2..4 }.orEmpty()
        val name = prefix + match.groupValues[2]
        counts[name] = (counts[name] ?: 0) + 1
    }
    return counts.entries
        .sortedByDescending { it.value }
        .take(5)
        .map { (name, _) ->
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = name,
                environmentPrompt = "原著场景：$name，${ComicAspectRatio.fromRatio(aspectRatio).displayName}，符合原著的空间布局与陈设",
                lightingStyle = "符合场景时间与氛围的光影"
            )
        }
}

internal fun DramaRepository.splitTextAtParagraphMidpoint(rawText: String): Pair<String, String> {
    val first = rawText.indexOfFirst { !it.isWhitespace() }
    val last = rawText.indexOfLast { !it.isWhitespace() }
    if (first < 0 || first >= last) return rawText to ""
    val cut = NovelSegments.findSmartEpisodeSplitCut(rawText).coerceIn(first + 1, rawText.length)
    return rawText.substring(0, cut) to rawText.substring(cut)
}

internal fun DramaRepository.mergeNonBlankText(primary: String, secondary: String): String {
    val p = primary.trim()
    val s = secondary.trim()
    return when {
        s.isEmpty() -> p
        p.isEmpty() -> s
        p.contains(s) -> p
        else -> "$p；$s"
    }
}

internal suspend fun DramaRepository.previewBatchReplaceShotsImpl(
    projectId: String,
    episodeId: String?,
    findText: String,
    replaceText: String,
    scope: BatchReplaceFieldScope,
    ignoreCase: Boolean): BatchReplacePreview {
    if (projectId.isBlank() || findText.isEmpty()) {
        return BatchReplacePreview(
            matchedShotCount = 0,
            skippedLockedShotCount = 0,
            totalOccurrences = 0,
            samplePreviews = emptyList()
        )
    }
    val targetShots = loadShotsForBatchReplace(projectId, episodeId)
    val lockedShotIds = getLockedShotIds()
    return evaluateBatchReplace(
        shots = targetShots,
        lockedShotIds = lockedShotIds,
        findText = findText,
        replaceText = replaceText,
        scope = scope,
        ignoreCase = ignoreCase
    ).first
}

internal suspend fun DramaRepository.applyBatchReplaceShotsImpl(
    projectId: String,
    episodeId: String?,
    findText: String,
    replaceText: String,
    scope: BatchReplaceFieldScope,
    ignoreCase: Boolean): Result<BatchReplacePreview> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(findText.isNotEmpty()) { "查找内容不能为空" }
    val targetShots = loadShotsForBatchReplace(projectId, episodeId)
    val lockedShotIds = getLockedShotIds()
    val (preview, modifiedShots) = evaluateBatchReplace(
        shots = targetShots,
        lockedShotIds = lockedShotIds,
        findText = findText,
        replaceText = replaceText,
        scope = scope,
        ignoreCase = ignoreCase
    )
    if (modifiedShots.isNotEmpty()) {
        val originals = targetShots.groupBy { it.episodeId }
        val affectedEpisodeIds = modifiedShots.map { it.episodeId }.distinct()
        lockedShotsMutex.withLock {
            withSnapshotRollback { trackSnapshot ->
                requireRoomTransaction {
                    check(modifiedShots.none { isShotLocked(it.id) || it.hasActiveShotWork() }) { "批量替换期间分镜已锁定或生成中，请重试" }
                    for (epId in affectedEpisodeIds) {
                        val before = originals.getValue(epId).sortedBy { it.shotIndex }
                        check(dao.getEpisode(epId)?.projectId == projectId &&
                            dao.getEpisodeShots(epId).map { it.toDomain() } == before) { "批量替换期间章节已变更，请重试" }
                        trackSnapshot(saveSnapshotWithTakes(projectId, epId, "批量替换前自动备份: $findText", before))
                    }
                    val beforeById = targetShots.associateBy { it.id }
                    dao.upsertShots(modifiedShots.map { it.invalidateChangedMedia(beforeById.getValue(it.id)).toEntity() })
                    affectedEpisodeIds.forEach { dao.invalidateEpisodeExport(it) }
                }
            }
        }
    }
    preview
}

internal suspend fun DramaRepository.loadShotsForBatchReplace(
    projectId: String,
    episodeId: String?
): List<StoryboardShot> {
    val cleanEpId = episodeId?.trim().orEmpty()
    return if (cleanEpId.isNotEmpty()) {
        require(dao.getEpisode(cleanEpId)?.projectId == projectId) { "章节不存在或不属于指定项目" }
        dao.getEpisodeShots(cleanEpId)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
    } else {
        dao.getProjectShots(projectId)
            .map { it.toDomain() }
            .sortedWith(compareBy<StoryboardShot> { it.episodeId }.thenBy { it.shotIndex })
    }
}

internal fun DramaRepository.evaluateBatchReplace(
    shots: List<StoryboardShot>,
    lockedShotIds: Set<String>,
    findText: String,
    replaceText: String,
    scope: BatchReplaceFieldScope,
    ignoreCase: Boolean
): Pair<BatchReplacePreview, List<StoryboardShot>> {
    var matchedShotCount = 0
    var skippedLockedShotCount = 0
    var totalOccurrences = 0
    val samplePreviews = mutableListOf<String>()
    val modifiedShots = mutableListOf<StoryboardShot>()
    val now = System.currentTimeMillis()

    val replaceVisual = scope == BatchReplaceFieldScope.VISUAL_PROMPT || scope == BatchReplaceFieldScope.ALL
    val replaceDialogue = scope == BatchReplaceFieldScope.DIALOGUE || scope == BatchReplaceFieldScope.ALL
    val replaceNarration = scope == BatchReplaceFieldScope.NARRATION || scope == BatchReplaceFieldScope.ALL

    for (shot in shots) {
        val visualHits = if (replaceVisual) countLiteralOccurrences(shot.visualPrompt, findText, ignoreCase) else 0
        val dialogueHits = if (replaceDialogue) countLiteralOccurrences(shot.dialogue, findText, ignoreCase) else 0
        val narrationHits = if (replaceNarration) countLiteralOccurrences(shot.narration, findText, ignoreCase) else 0
        val shotHits = visualHits + dialogueHits + narrationHits
        if (shotHits <= 0) continue

        if (shot.id in lockedShotIds) {
            skippedLockedShotCount++
            continue
        }

        matchedShotCount++
        totalOccurrences += shotHits

        val nextVisual = if (visualHits > 0) shot.visualPrompt.replace(findText, replaceText, ignoreCase = ignoreCase) else shot.visualPrompt
        val nextDialogue = if (dialogueHits > 0) shot.dialogue.replace(findText, replaceText, ignoreCase = ignoreCase) else shot.dialogue
        val nextNarration = if (narrationHits > 0) shot.narration.replace(findText, replaceText, ignoreCase = ignoreCase) else shot.narration

        if (samplePreviews.size < 5) {
            val sampleText = when {
                visualHits > 0 -> "镜#${shot.shotIndex}[画面]: ${nextVisual.take(40)}"
                dialogueHits > 0 -> "镜#${shot.shotIndex}[对白]: ${nextDialogue.take(40)}"
                else -> "镜#${shot.shotIndex}[旁白]: ${nextNarration.take(40)}"
            }
            samplePreviews.add(sampleText)
        }

        modifiedShots.add(
            shot.copy(
                visualPrompt = nextVisual,
                dialogue = nextDialogue,
                narration = nextNarration,
                updatedAt = now
            )
        )
    }

    val preview = BatchReplacePreview(
        matchedShotCount = matchedShotCount,
        skippedLockedShotCount = skippedLockedShotCount,
        totalOccurrences = totalOccurrences,
        samplePreviews = samplePreviews
    )
    return preview to modifiedShots
}

internal fun DramaRepository.countLiteralOccurrences(
    source: String,
    target: String,
    ignoreCase: Boolean
): Int {
    if (source.isEmpty() || target.isEmpty()) return 0
    var count = 0
    var startIndex = 0
    while (startIndex <= source.length - target.length) {
        val found = source.indexOf(target, startIndex = startIndex, ignoreCase = ignoreCase)
        if (found < 0) break
        count++
        startIndex = found + target.length
    }
    return count
}

internal suspend fun DramaRepository.saveEpisodeSnapshotImpl(
    projectId: String,
    episodeId: String,
    label: String
): Result<EpisodeSnapshot> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(episodeId.isNotBlank()) { "章节 ID 不能为空" }
    requireRoomTransaction {
        require(dao.getEpisode(episodeId)?.projectId == projectId) { "章节不存在或不属于指定项目" }
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
        saveSnapshotWithTakes(projectId, episodeId, label, shots)
    }
}

/** Call inside the transaction that read [shots], so selected Takes and video paths agree. */
internal suspend fun DramaRepository.saveSnapshotWithTakes(
    projectId: String, episodeId: String, label: String, shots: List<StoryboardShot>
): EpisodeSnapshot {
    return episodeSnapshotStore.saveSnapshot(projectId, episodeId, label, shots,
        preserveHistory = true)
}

internal suspend fun DramaRepository.restoreEpisodeSnapshotImpl(
    episodeId: String,
    snapshotId: String
): Result<List<StoryboardShot>> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "章节 ID 不能为空" }
    require(snapshotId.isNotBlank()) { "快照 ID 不能为空" }
    val snapshot = episodeSnapshotStore.getSnapshot(episodeId, snapshotId)
        ?: error("未找到指定的分镜快照")
    require(snapshot.episodeId == episodeId && snapshot.shotCount == snapshot.shots.size &&
        snapshot.shots.all { it.episodeId == episodeId && it.id.isNotBlank() }) {
        "快照不完整或归属异常"
    }
    val restoredShots = snapshot.shots.map { it.toStoryboardShot() }
    val currentShots = dao.getEpisodeShots(episodeId)
        .map { it.toDomain() }
        .sortedBy { it.shotIndex }
    val now = System.currentTimeMillis()
    val normalized = withContext(Dispatchers.IO) {
        restoredShots
            .sortedBy { it.shotIndex }
            .mapIndexed { idx, shot ->
                val validKeyframe = validateExistingMediaPath(shot.keyframeLocalPath)
                val missingVideo = validKeyframe.isBlank()
                // A historical queue state is not a live remote job and must never start polling.
                val staleJob = shot.hasActiveShotWork()
                val nextStatus = if (staleJob || (shot.status == ShotStatus.COMPLETED && missingVideo)) {
                    ShotStatus.DRAFT
                } else {
                    shot.status
                }
                val nextProgress = if (staleJob || (shot.status == ShotStatus.COMPLETED && missingVideo)) {
                    0
                } else {
                    shot.progressPercent
                }
                shot.copy(
                    episodeId = episodeId,
                    shotIndex = idx + 1,
                    keyframeLocalPath = validKeyframe,
                    status = nextStatus,
                    remoteTaskId = if (staleJob) "" else shot.remoteTaskId,
                    remotePollEndpoint = if (staleJob) "" else shot.remotePollEndpoint,
                    progressPercent = nextProgress,
                    updatedAt = now
                )
            }
    }
    val restoredIds = normalized.mapTo(hashSetOf()) { it.id }
    lockedShotsMutex.withLock {
        withSnapshotRollback { trackSnapshot ->
            requireRoomTransaction {
                val ownerProjectId = dao.getEpisode(episodeId)?.projectId ?: error("章节已删除")
                check(dao.getEpisodeShots(episodeId).map { it.toDomain() } == currentShots &&
                    (currentShots + normalized).none { isShotLocked(it.id) || it.hasActiveShotWork() }) { "分镜已修改、锁定或生成中，请重试" }
                require(dao.getProject(ownerProjectId) != null && snapshot.projectId == ownerProjectId && restoredIds.size == normalized.size &&
                    normalized.all { it.projectId == ownerProjectId }) { "快照分镜归属异常" }
                // 全局归属校验必须在事务内完成：快照里的分镜 ID 若已被其他章节（或其他项目）占用，
                // 直接 upsert 会把别的章节的分镜行改写到本章节。冲突时整体拒绝恢复。
                val conflictingIds = normalized.mapNotNull { shot ->
                    val owner = dao.getShot(shot.id)
                    owner?.takeIf { it.episodeId != episodeId || it.projectId != ownerProjectId }?.id
                }
                require(conflictingIds.isEmpty()) {
                    "快照中的分镜 ID 已被其他章节占用（${conflictingIds.joinToString("、")}），已拒绝恢复以避免跨章节数据串号"
                }
                if (currentShots.isNotEmpty()) {
                    trackSnapshot(
                        episodeSnapshotStore.saveSnapshot(
                            ownerProjectId, episodeId, "回滚前自动备份", currentShots,
                            preserveHistory = true
                        )
                    )
                }
                dao.invalidateEpisodeExport(episodeId)
                currentShots.filterNot { it.id in restoredIds }.forEach { dao.deleteShotCascade(it.id) }
                // Historical snapshots stay immutable. A deleted asset must not be resurrected as a dangling binding.
                val characters = dao.getCharacters(ownerProjectId).mapTo(hashSetOf()) { it.id }
                val scenes = dao.getScenes(ownerProjectId).mapTo(hashSetOf()) { it.id }
                val restored = normalized.map { shot ->
                    shot.copy(characterIds = shot.characterIds.filter { it in characters },
                        sceneId = shot.sceneId.takeIf { it in scenes }.orEmpty())
                }
                if (restored.isNotEmpty()) dao.upsertShots(restored.map { it.toEntity() })
                restored
            }
        }
    }
}
