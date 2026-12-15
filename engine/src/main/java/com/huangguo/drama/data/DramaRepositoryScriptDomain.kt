package com.huangguo.drama.data

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.EpisodeSummaryRow
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.PromptCompiler
import kotlinx.serialization.encodeToString
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.NovelCharacterNameExtractor
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.AudioFirstChapterSplitter
import com.huangguo.drama.media.GainAndFadeAudioProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger
import kotlin.math.ceil

// Script & novel import, chapter splitting, glossary, batch-replace, and snapshot helpers.

private val scriptDomainLogger: Logger = Logger.getLogger("DramaRepositoryScriptDomain")
private val chapterFidelityReportCache = ConcurrentHashMap<String, NovelFidelityReport>()
private val adaptationFallbacks = ConcurrentHashMap<String, String>()

fun DramaRepository.getLastChapterAdaptationFallback(episodeId: String): String? = adaptationFallbacks[episodeId]

private val adaptingChapters = ConcurrentHashMap.newKeySet<Pair<DramaRepository, String>>()
private val ASSET_PARENTHETICAL_SUFFIX_REGEX = Regex("""[（(][^）)]{1,12}[）)]$""")
private val ASSET_SEPARATOR_REGEX = Regex("""[\s·•・\-—_]+""")

fun DramaRepository.getLastChapterFidelityReport(episodeId: String): NovelFidelityReport? =
    chapterFidelityReportCache[episodeId]

internal fun normalizeAssetDedupKey(raw: String): String {
    val stripped = raw
        .replace(ASSET_PARENTHETICAL_SUFFIX_REGEX, "")
        .replace(ASSET_SEPARATOR_REGEX, "")
        .trim()
        .lowercase()
    return stripped.ifBlank { raw.trim().lowercase() }
}

private val QUOTED_SPOKEN_BODY_REGEX = Regex("""[“「『"]([^”」』"\r\n]+)[”」』"]""")

private fun extractDialogueSpeakerContext(dialogue: String): String {
    val trimmed = dialogue.trim()
    if (trimmed.isEmpty()) return ""
    // If dialogue contains quoted speech, strip quoted spoken bodies so characters merely mentioned
    // inside another character's line are not falsely bound as on-screen participants.
    if (QUOTED_SPOKEN_BODY_REGEX.containsMatchIn(trimmed)) {
        return QUOTED_SPOKEN_BODY_REGEX.replace(trimmed, " ").trim()
    }
    // For unquoted "Speaker：line" format, only inspect the speaker prefix before the colon.
    val colonIdx = trimmed.indexOfFirst { it == '：' || it == ':' }
    if (colonIdx in 1..16) {
        return trimmed.substring(0, colonIdx).trim()
    }
    return ""
}

fun enrichShotCharacterIds(
    shot: StoryboardShot,
    allCharacters: List<CharacterAsset>
): List<String> {
    if (allCharacters.isEmpty()) return shot.characterIds.distinct()
    val merged = LinkedHashSet<String>(shot.characterIds)
    val speakerContext = extractDialogueSpeakerContext(shot.dialogue)
    val combinedText = buildString {
        if (speakerContext.isNotBlank()) append(speakerContext).append('\n')
        if (shot.narration.isNotBlank()) append(shot.narration).append('\n')
        if (shot.visualPrompt.isNotBlank()) append(shot.visualPrompt)
    }
    if (combinedText.isNotBlank()) {
        allCharacters.forEach { ch ->
            val cleanName = ch.name.trim()
            if (cleanName.length >= 2 && combinedText.contains(cleanName, ignoreCase = true)) {
                merged.add(ch.id)
            }
        }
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
    return entry.copy(startEpisodeIndex = mappedStart, endEpisodeIndex = mappedEnd?.coerceAtLeast(mappedStart),
        isActive = entry.isActive && (mappedEnd == null || mappedEnd >= mappedStart))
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

private fun EpisodeSnapshot.rebind(episodeId: String, records: List<SnapshotShotRecord>): EpisodeSnapshot {
    val ids = records.mapTo(hashSetOf()) { it.id }
    return copy(episodeId = episodeId, shotCount = records.size,
        shots = records.mapIndexed { index, shot -> shot.copy(episodeId = episodeId, shotIndex = index + 1) },
        totalDurationSeconds = records.sumOf { it.durationSeconds }, takes = takes?.filter { it.shotId in ids })
}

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
        shots.size, shots.sumOf { it.durationSeconds }, shots = shots.map { SnapshotShotRecord.fromShot(it) },
        takes = shots.flatMap { shot -> dao.getShotTakes(shot.id).map { it.toDomain() } }
    )
    val left = checkpoint(current, first)
    val right = checkpoint(next, second)
    fun combined(base: EpisodeSnapshot, a: EpisodeSnapshot, b: EpisodeSnapshot): EpisodeSnapshot {
        val takes = if (a.takes == null || b.takes == null) null else a.takes + b.takes
        return base.copy(takes = takes).rebind(current.id, a.shots + b.shots)
    }
    val remaining = secondHistory.associateBy { it.id }.toMutableMap()
    val restored = firstHistory.map {
        combined(it, it, remaining.remove(lowerSnapshotId(it.id, next.id)) ?: right)
    } + remaining.values.map {
        combined(it.copy(label = "${next.title} · ${it.label}"), left, it)
    }
    val live = combined(left.copy(label = "合章前：${current.title} + ${next.title}"), left, right)
    val merged = if (live.shots.isEmpty() || restored.any { history ->
        history.takes == live.takes && history.shots.size == live.shots.size &&
            history.shots.zip(live.shots).all { (a, b) -> a.copy(updatedAt = b.updatedAt) == b }
    }) restored else restored + live
    if (merged.isEmpty()) return
    files.history(current.projectId, current.id, firstHistory, merged)
    if (secondHistory.isNotEmpty()) files.history(current.projectId, next.id, secondHistory, emptyList())
}

internal suspend fun DramaRepository.splitEpisodeInHalfImpl(
    episodeId: String, confirmedCut: Int? = null, expected: Pair<Episode, List<StoryboardShot>>? = null
): Result<Pair<Episode, Episode>> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val rawText = episode.sourceNovelText.ifBlank { episode.synopsis }
    require(rawText.isNotBlank()) { "章节正文与梗概均为空，无法拆分" }

    val (firstHalf, secondHalf) = splitTextAtParagraphMidpoint(rawText)
    require(firstHalf.isNotBlank() && secondHalf.isNotBlank()) { "章节内容过短，无法对半拆分" }

    val baseTitle = episode.title.trim().ifBlank { "第${episode.episodeNumber}章" }
    val firstEpisode = episode.copy(
        title = "${baseTitle}(上)",
        synopsis = firstHalf.trim().take(120),
        storyMemorySummary = firstHalf.trim().takeLast(240),
        hookEnding = firstHalf.trim().takeLast(60),
        sourceNovelText = firstHalf,
        exportedVideoPath = "",
        exportedAt = 0L
    )
    val secondEpisode = Episode(
        id = "ep_${UUID.randomUUID().toString().take(8)}",
        projectId = episode.projectId,
        episodeNumber = episode.episodeNumber + 1,
        title = "${baseTitle}(下)",
        synopsis = secondHalf.trim().take(120),
        storyMemorySummary = secondHalf.trim().takeLast(240),
        hookEnding = secondHalf.trim().takeLast(60),
        bgmStyle = episode.bgmStyle,
        burnSubtitles = episode.burnSubtitles,
        subtitleStyleId = episode.subtitleStyleId,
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
        check(existingShots.none { it.projectId != project.id || isShotLocked(it.id) || scriptShotBusy(it) }) {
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

internal suspend fun DramaRepository.mergeEpisodeWithNextImpl(
    episodeId: String, expectedMusic: Pair<String, String>? = null, useNextMusic: Boolean = false,
    expectedEpisodes: Pair<Episode, Episode>? = null
): Result<Episode> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val current = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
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
        check((currentShots + nextShots).none { it.projectId != current.projectId || isShotLocked(it.id) || scriptShotBusy(it) }) {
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
        val combinedShots = (currentShots + nextShots).mapIndexed { index, shot ->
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
            exportedVideoPath = "",
            exportedAt = 0L
        )

        dao.deleteEpisode(next.id)
        dao.deleteTheaterEpisode("te_user_${next.id}")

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
    val llmCfg = resolveLlmConfigForProject(projectId)
    val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
    val rawResult = withContext(checkpointCommit) {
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
            budgetGate = { est, label -> assertWithinBudget(projectId, est, label) }
        ) }
    }

    val charNameToId = mutableMapOf<String, String>()
    chars.forEach { existing ->
        val key = normalizeAssetDedupKey(existing.name)
        if (key.isNotBlank()) {
            charNameToId.putIfAbsent(key, existing.id)
        }
    }
    val charIdRemap = mutableMapOf<String, String>()
    val newCharactersToInsert = mutableListOf<CharacterAsset>()
    rawResult.characters.forEach { genChar ->
        val key = normalizeAssetDedupKey(genChar.name)
        if (key.isBlank()) return@forEach
        val existingId = charNameToId[key]
        if (existingId != null) {
            if (genChar.id != existingId) {
                charIdRemap[genChar.id] = existingId
            }
        } else {
            val normalizedChar = if (genChar.projectId == projectId) genChar else genChar.copy(projectId = projectId)
            charNameToId[key] = normalizedChar.id
            newCharactersToInsert.add(normalizedChar)
        }
    }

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

    val allCharactersAfterGen = (chars + newCharactersToInsert).distinctBy { it.id }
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

    val maxExistingNumber = existingSummaries.maxOfOrNull { it.episodeNumber } ?: 0
    val normalizedEpisodes = if (maxExistingNumber > 0 && rawResult.episodes.any { it.episodeNumber <= maxExistingNumber }) {
        rawResult.episodes.sortedBy { it.episodeNumber }.mapIndexed { idx, ep ->
            ep.copy(
                episodeNumber = maxExistingNumber + idx + 1,
                storyMemorySummary = memorySummary
            )
        }
    } else {
        rawResult.episodes.map { it.copy(storyMemorySummary = memorySummary) }
    }

    appendScript(project, existingSummaries, normalizedEpisodes, normalizedShots, chars, existingScenes,
        newCharactersToInsert, newScenesToInsert, recentEpisodes)
    checkpointCommit.markCommitted()
    return rawResult.copy(episodes = normalizedEpisodes, shots = normalizedShots)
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
    val llmCfg = resolveLlmConfigForProject(projectId)
    val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
    val continuation = withContext(checkpointCommit) {
        withScriptBilling(projectId) { scriptGenerator.generateNextEpisodeContinuation(
            config = llmCfg,
            project = project,
            previousEpisodes = previousEpisodes,
            characters = characters,
            scenes = scenes,
            previousLastShot = previousLastShot,
            budgetGate = { est, label -> assertWithinBudget(projectId, est, label) }
        ) }
    }
    val maxExistingNumber = episodeSummaries.maxOfOrNull { it.episodeNumber } ?: 0
    val rawEpisodes = listOf(continuation.episode)
    require(rawEpisodes.isNotEmpty()) { "续写失败：未生成新剧集" }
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
    val charNameToId = mutableMapOf<String, String>()
    characters.forEach { existing ->
        val key = normalizeAssetDedupKey(existing.name)
        if (key.isNotBlank()) {
            charNameToId.putIfAbsent(key, existing.id)
        }
    }
    val charIdRemap = mutableMapOf<String, String>()
    val newCharactersToInsert = mutableListOf<CharacterAsset>()
    continuation.characters.forEach { genChar ->
        val key = normalizeAssetDedupKey(genChar.name)
        if (key.isBlank()) return@forEach
        val existingId = charNameToId[key]
        if (existingId != null) {
            if (genChar.id != existingId) {
                charIdRemap[genChar.id] = existingId
            }
        } else {
            val normalizedChar = if (genChar.projectId == projectId) genChar else genChar.copy(projectId = projectId)
            charNameToId[key] = normalizedChar.id
            newCharactersToInsert.add(normalizedChar)
        }
    }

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
        shot.copy(
            projectId = projectId,
            episodeId = if (shot.episodeId in validEpisodeIds) shot.episodeId else primaryNewEpisode.id,
            shotIndex = if (shot.shotIndex > 0) shot.shotIndex else idx + 1,
            characterIds = remappedCharIds,
            sceneId = remappedSceneId
        )
    }
    appendScript(project, episodeSummaries, normalizedEpisodes, normalizedShots, characters, scenes,
        newCharactersToInsert, newScenesToInsert, previousEpisodes, previousShots)
    checkpointCommit.markCommitted()
    primaryNewEpisode
}

internal suspend fun DramaRepository.importNovelAndSplitEpisodesImpl(
    projectId: String,
    novelText: String,
    targetEpisodeCount: Int): Result<List<Episode>> = runSuspendCatching {
    val cleanNovel = novelText.trim()
    require(cleanNovel.isNotEmpty()) { "小说文本不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val existingSummaries = dao.getEpisodeSummaries(projectId)
    val existingChars = dao.getCharacters(projectId).map { it.toDomain() }
    val existingScenes = dao.getScenes(projectId).map { it.toDomain() }
    val startEpisodeNumber = (existingSummaries.maxOfOrNull { it.episodeNumber } ?: 0) + 1
    val safeTargetCount = targetEpisodeCount.coerceAtLeast(1)

    val llmCfg = resolveLlmConfigForProject(projectId)
    val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
    val generatedResults = withContext(checkpointCommit) {
        withScriptBilling(projectId) { scriptGenerator.splitNovelIntoEpisodes(
            config = llmCfg,
            project = project,
            novelText = cleanNovel,
            targetEpisodeCount = safeTargetCount,
            characters = existingChars,
            scenes = existingScenes,
            budgetGate = { est, label -> assertWithinBudget(projectId, est, label) }
        ) }
    }
    require(generatedResults.isNotEmpty()) { "小说拆解失败：未生成任何剧集" }

    val charNameToId = mutableMapOf<String, String>()
    existingChars.forEach { existing ->
        val key = normalizeAssetDedupKey(existing.name)
        if (key.isNotBlank()) {
            charNameToId.putIfAbsent(key, existing.id)
        }
    }
    val charIdRemap = mutableMapOf<String, String>()
    val newCharactersToInsert = mutableListOf<CharacterAsset>()
    generatedResults.flatMap { it.characters }.forEach { genChar ->
        val key = normalizeAssetDedupKey(genChar.name)
        if (key.isBlank()) return@forEach
        val existingId = charNameToId[key]
        if (existingId != null) {
            if (genChar.id != existingId) {
                charIdRemap[genChar.id] = existingId
            }
        } else {
            val normalizedChar = if (genChar.projectId == projectId) genChar else genChar.copy(projectId = projectId)
            charNameToId[key] = normalizedChar.id
            newCharactersToInsert.add(normalizedChar)
        }
    }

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

    val allCharsForSplit = (existingChars + newCharactersToInsert).distinctBy { it.id }
    val normalizedEpisodes = mutableListOf<Episode>()
    val normalizedShots = mutableListOf<StoryboardShot>()
    generatedResults.forEachIndexed { idx, res ->
        val epNumber = startEpisodeNumber + idx
        val fallbackSegment = if (generatedResults.size == 1) {
            cleanNovel
        } else {
            val segStart = (idx * cleanNovel.length) / generatedResults.size
            val segEnd = ((idx + 1) * cleanNovel.length) / generatedResults.size
            cleanNovel.substring(segStart.coerceIn(0, cleanNovel.length), segEnd.coerceIn(0, cleanNovel.length)).trim()
        }
        val normalizedEp = res.episode.copy(
            projectId = projectId,
            episodeNumber = epNumber,
            storyMemorySummary = res.storyMemorySummary.ifBlank { res.episode.storyMemorySummary },
            sourceNovelText = res.episode.sourceNovelText.ifBlank { fallbackSegment }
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
        newCharactersToInsert, newScenesToInsert)
    checkpointCommit.markCommitted()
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

internal suspend fun DramaRepository.adaptImportedChapterFaithfullyImpl(
    episodeId: String,
    targetShotCount: Int,
    revisionFeedback: String = "",
    onlyIfEmpty: Boolean = false,
    expectedProjectId: String? = null
): Result<List<StoryboardShot>> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val claim = this to episodeId
    check(adaptingChapters.add(claim)) { "本章正在拆解，请勿重复提交" }
    try {
        adaptClaimedChapter(episodeId, targetShotCount, revisionFeedback, onlyIfEmpty, expectedProjectId)
    } finally {
        adaptingChapters.remove(claim)
    }
}

suspend fun DramaRepository.adaptChapterIfEmpty(episodeId: String): Result<List<StoryboardShot>> =
    runSuspendCatching {
        adaptImportedChapterFaithfullyImpl(episodeId, 0, onlyIfEmpty = true).getOrThrow()
            .ifEmpty { dao.getEpisodeShots(episodeId).map { it.toDomain() } }
    }

private suspend fun DramaRepository.adaptClaimedChapter(
    episodeId: String, targetShotCount: Int, revisionFeedback: String,
    onlyIfEmpty: Boolean, expectedProjectId: String?
): List<StoryboardShot> {
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    require(expectedProjectId == null || episode.projectId == expectedProjectId) { "章节归属已变化" }
    val shotsAtStart = dao.getEpisodeShots(episode.id)
    if (onlyIfEmpty && shotsAtStart.isNotEmpty()) return emptyList()
    val originalShots = shotsAtStart.map { it.toDomain() }
    require(originalShots.none { it.projectId != episode.projectId || isShotLocked(it.id) || scriptShotBusy(it) }) {
        "章节包含已锁定、生成中或归属异常的分镜，请先检查后重试"
    }
    val project = dao.getProject(episode.projectId)?.toDomain() ?: error("项目不存在")
    val existingChars = dao.getCharacters(project.id).map { it.toDomain() }
    val existingScenes = dao.getScenes(project.id).map { it.toDomain() }

    // Find the nearest preceding episode with a non-empty storyMemorySummary (CursorWindow-safe)
    val summaries = dao.getEpisodeSummaries(project.id)
    val precedingSummaries = summaries
        .filter { it.episodeNumber < episode.episodeNumber }
        .sortedByDescending { it.episodeNumber }
    suspend fun previousMemory(): String {
        for (prevRow in precedingSummaries) {
            val previous = dao.getEpisode(prevRow.id) ?: error("前章已删除，请重试")
            check(previous.projectId == project.id) { "前章归属已变更" }
            if (previous.storyMemorySummary.isNotBlank()) return previous.storyMemorySummary.trim()
        }
        return ""
    }
    val previousSummary = previousMemory()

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
        continuityStateStore.formatPromptDirectives(activeEntries)
    }.getOrDefault("")

    val chapterText = episode.sourceNovelText.trim().ifBlank { episode.synopsis.trim() }
    require(chapterText.isNotBlank()) { "当前章节缺少原著正文与剧情梗概，无法忠实拆解" }

    val resolvedTargetShotCount = if (targetShotCount <= 0) 0 else targetShotCount.coerceIn(4, 120)
    val llmConfig = resolveLlmConfigForProject(project.id)
    // Resolving the preceding memory and project context can take time on long novels.
    val beforeRequest = dao.getEpisodeShots(episode.id)
    if (onlyIfEmpty && beforeRequest.isNotEmpty()) return emptyList()
    check(beforeRequest == shotsAtStart && dao.getEpisode(episode.id)?.toDomain() == episode &&
        originalShots.none { isShotLocked(it.id) || scriptShotBusy(it) }) { "章节或分镜已变更，已取消拆解" }
    val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
    val bundle = withContext(checkpointCommit) {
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
            targetShotCount = resolvedTargetShotCount,
            budgetGate = { est, label -> assertWithinBudget(project.id, est, label) },
            arcContextBlock = arcContextBlock,
            continuityDirectiveBlock = continuityDirectiveBlock
        ) }
    }
    require(bundle.shots.isNotEmpty()) { "章节忠实拆解失败：未生成任何分镜" }

    val charNameToId = mutableMapOf<String, String>()
    existingChars.forEach { existing ->
        val key = normalizeAssetDedupKey(existing.name)
        if (key.isNotBlank()) {
            charNameToId.putIfAbsent(key, existing.id)
        }
    }
    val charIdRemap = mutableMapOf<String, String>()
    val newCharactersToInsert = mutableListOf<CharacterAsset>()
    bundle.characters.forEach { genChar ->
        val key = normalizeAssetDedupKey(genChar.name)
        if (key.isBlank()) return@forEach
        val existingId = charNameToId[key]
        if (existingId != null) {
            if (genChar.id != existingId) {
                charIdRemap[genChar.id] = existingId
            }
        } else {
            val normalizedChar = if (genChar.projectId == project.id) genChar else genChar.copy(projectId = project.id)
            charNameToId[key] = normalizedChar.id
            newCharactersToInsert.add(normalizedChar)
        }
    }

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

    // Automatically voice-cast newly discovered characters for ALL chapters (never skip later chapters)
    val voiceCastResult = if (newCharactersToInsert.isNotEmpty()) {
        VoiceAutoCastingEngine.autoCastCharacters(
            characters = newCharactersToInsert,
            overwriteExisting = false
        )
    } else {
        null
    }
    val finalNewCharacters = voiceCastResult?.updatedCharacters ?: newCharactersToInsert
    val allCharactersAfterAdapt = (existingChars + finalNewCharacters).distinctBy { it.id }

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
        exportedVideoPath = "", exportedAt = 0L,
        synopsis = bundle.episode.synopsis.trim().ifBlank { episode.synopsis },
        hookEnding = bundle.episode.hookEnding.trim().ifBlank { episode.hookEnding },
        storyMemorySummary = resolvedSummary
    )

    val committed = episodeShotMutationLock(episode.id).withLock {
        withScriptEditTransaction {
            val latestShots = dao.getEpisodeShots(episode.id)
            check(dao.getEpisode(episode.id)?.projectId == project.id) { "章节已删除或归属已变更" }
            if (onlyIfEmpty && latestShots.isNotEmpty()) return@withScriptEditTransaction false
            checkScriptInputs(project, existingChars, existingScenes, summaries, listOf(episode))
            val latestProject = dao.getProject(project.id) ?: error("项目已删除，取消提交改编结果")
            check(previousMemory() == previousSummary && latestShots == shotsAtStart &&
                originalShots.none { isShotLocked(it.id) || scriptShotBusy(it) }) { "改编期间分镜或章节已变更，已取消提交" }
            checkGeneratedShots(project.id, listOf(episode), normalizedShots, allCharactersAfterAdapt,
                existingScenes + newScenesToInsert)
            if (originalShots.isNotEmpty()) {
                saveSnapshotWithTakes(project.id, episode.id, "改写前自动备份", originalShots)
            }
            insertScriptAssets(project.id, finalNewCharacters, newScenesToInsert)
            if (!onlyIfEmpty) {
                dao.deleteTakesByEpisode(episode.id)
                dao.deleteShotsByEpisode(episode.id)
            }
            dao.insertImportedShots(normalizedShots.map { it.toEntity() })
            dao.upsertEpisode(updatedEpisode.toEntity())
            dao.upsertProject(latestProject.copy(updatedAt = System.currentTimeMillis()))
            true
        }
    }
    if (!committed) {
        checkpointCommit.markCommitted()
        return emptyList()
    }
    checkpointCommit.markCommitted()
    if (!bundle.usedRemoteLlm || "本地兜底" in bundle.note) {
        adaptationFallbacks[episode.id] = bundle.note.ifBlank { "本章使用本地拆解" }
    } else {
        adaptationFallbacks.remove(episode.id)
    }

    voiceCastResult?.decisions?.filterNot { it.skipped }?.forEach { decision ->
        runSuspendCatching { updateCharacterVoiceSpeed(decision.characterId, decision.assignedSpeed) }
    }

    // Auto-run NovelFidelityChecker after chapter adaptation and record result
    try {
        val fidelityReport = NovelFidelityChecker.analyze(
            episode = updatedEpisode,
            shots = normalizedShots,
            projectCharacters = allCharactersAfterAdapt
        )
        chapterFidelityReportCache[episode.id] = fidelityReport
        scriptDomainLogger.info(
            "Chapter ${episode.episodeNumber} fidelity: overall=${fidelityReport.overallFidelityPercent}%, " +
                "dialogue=${fidelityReport.dialogueCoveragePercent}%, " +
                "narration=${fidelityReport.narrationCoveragePercent}%, " +
                "missingDialogues=${fidelityReport.missingDialogues.size}, " +
                "missingNarrations=${fidelityReport.missingNarrationSentences.size}"
        )
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
    }

    // Auto-extract and record new continuity states from adapted shots & chapter text
    try {
        val shotCorpus = normalizedShots.joinToString("\n") { shot ->
            listOf(shot.visualPrompt, shot.narration, shot.dialogue)
                .filter { it.isNotBlank() }
                .joinToString(" ")
        }
        val combinedContinuityText = buildString {
            append(chapterText)
            if (shotCorpus.isNotBlank()) {
                append("\n")
                append(shotCorpus)
            }
        }
        val candidates = continuityStateStore.extractRuleBasedCandidates(
            projectId = project.id,
            episodeIndex = episode.episodeNumber,
            chapterText = combinedContinuityText,
            characterNames = allCharactersAfterAdapt.map { it.name }
        )
        if (candidates.isNotEmpty()) {
            val existingKeys = continuityStateStore.listEntries(project.id)
                .map { Triple(it.category, it.subjectName.trim().lowercase(), it.description.trim().lowercase()) }
                .toMutableSet()
            val newCandidates = candidates.filter { candidate ->
                val dedupKey = Triple(
                    candidate.category,
                    candidate.subjectName.trim().lowercase(),
                    candidate.description.trim().lowercase()
                )
                existingKeys.add(dedupKey)
            }
            if (newCandidates.isNotEmpty()) {
                continuityStateStore.upsertEntriesBatch(newCandidates)
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
    }

    return normalizedShots
}

internal suspend fun DramaRepository.batchAdaptChaptersFaithfullyImpl(
    projectId: String,
    episodeIds: List<String>,
    targetShotCount: Int,
    onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
): Result<Int> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val allSummaries = dao.getEpisodeSummaries(projectId)
        .sortedBy { it.episodeNumber }
    val selection = episodeIds.toSet()
    val populated = dao.getProjectEpisodeProgress(projectId).filter { it.totalShots > 0 }.mapTo(hashSetOf()) { it.episodeId }
    val targetEpisodes = allSummaries.filter { ep ->
        (selection.isEmpty() || ep.id in selection) && ep.id !in populated
    }
    if (targetEpisodes.isEmpty()) return@runSuspendCatching 0

    val skipped = allSummaries.filter { (selection.isEmpty() || it.id in selection) && it.id in populated }
        .map { "第${it.episodeNumber}章（已有分镜）" }
    runFaithfulBatch(targetEpisodes, skipped, onProgress) { id ->
        adaptImportedChapterFaithfullyImpl(id, targetShotCount, onlyIfEmpty = true, expectedProjectId = projectId)
    }
}

suspend fun runFaithfulBatch(
    targetEpisodes: List<EpisodeSummaryRow>, alreadyPopulated: List<String>,
    onProgress: (Int, Int, String) -> Unit, adapt: suspend (String) -> Result<List<StoryboardShot>>
): Int {
    val total = targetEpisodes.size
    val skipped = alreadyPopulated.toMutableList()
    val succeeded = mutableListOf<String>()
    val failures = mutableListOf<String>()
    val pending = mutableListOf<String>()
    var paused: BudgetExceededException? = null
    targetEpisodes.forEachIndexed { index, ep ->
        currentCoroutineContext().ensureActive()
        val label = "第${ep.episodeNumber}章 ${ep.title.trim()}".trimEnd()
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
                pending += "$label（预算暂停：${err.message}）"
            }
            null -> if (result.getOrThrow().isEmpty()) skipped += "$label（已有分镜）" else succeeded += label
            else -> failures += "$label（${err.message ?: "未知错误"}）"
        }
    }
    if (failures.isNotEmpty() || pending.isNotEmpty()) {
        val summary = listOf("成功" to succeeded, "跳过" to skipped, "失败" to failures, "未开始或暂停" to pending)
            .joinToString("\n") { (state, labels) -> "$state ${labels.size}：${labels.joinToString("、").ifEmpty { "无" }}" }
        if (paused != null) throw BudgetExceededException("预算暂停，后续章节未请求。\n$summary")
        throw IllegalStateException(summary)
    }
    return succeeded.size
}

internal data class BiblePart(val label: String, val marker: String, val text: String)

// Content-addressed checkpoints live with the notes, so backup/restore also preserves progress.
internal fun bibleParts(number: Int, text: String, kind: String): Sequence<BiblePart> = sequence {
    if (text.isBlank()) return@sequence
    var start = 0
    while (start < text.length) {
        var end = minOf(start + 11_900, text.length)
        if (end < text.length && text[end - 1].isHighSurrogate()) end--
        val chunk = text.substring(start, end)
        val label = "第${number}章$kind[$start,$end)"
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(chunk.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }
        if (chunk.isNotBlank()) yield(BiblePart(label, "【来源：$label · $digest】", chunk))
        start = end
    }
}

private fun Episode.bibleParts() = if (sourceNovelText.isNotBlank()) {
    bibleParts(episodeNumber, sourceNovelText, "正文")
} else bibleParts(episodeNumber, synopsis, "梗概")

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
        episode.bibleParts().forEach(::record)
    }
    if (covered.isEmpty() && pending.isEmpty()) {
        bibleParts(0, project.logline, "项目简介").forEach(::record)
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
        for (part in episode.bibleParts()) {
            hasText = true
            if (!accept(part, episode)) break@chapters
        }
    }
    if (!hasText) {
        require(project.logline.isNotBlank()) { "项目暂无小说正文或剧情简介" }
        for (part in bibleParts(0, project.logline, "项目简介")) {
            if (!accept(part)) break
        }
    }
    if (parts.isEmpty()) return@runSuspendCatching 0 to 0
    val combinedText = parts.joinToString("\n\n") { "【${it.label}】\n${it.text}" }

    val existingChars = dao.getCharacters(projectId).map { it.toDomain() }
    val existingScenes = dao.getScenes(projectId).map { it.toDomain() }
    val llmConfig = if (refreshLocal) null else resolveLlmConfigForProject(projectId)
    val extraction = withContext(Dispatchers.Default) {
        withScriptBilling(projectId) {
            scriptGenerator.extractStoryBibleWithNames(
                config = llmConfig,
                title = project.title,
                genre = project.genre,
                sampledNovelText = combinedText,
                sourceText = parts.joinToString("\n\n") { it.text },
                budgetGate = { est, label -> assertWithinBudget(projectId, est, label) }
            ).getOrThrow()
        }
    }
    val storyBibleText = extraction.text.trim()
    val candidateScenes = parts.flatMap { extractOfflineScenesFromNovel(projectId, project.aspectRatio, it.text) }

    val existingCharNames = existingChars.mapTo(mutableSetOf()) { normalizeAssetDedupKey(it.name) }
    val newCharacters = extraction.names.filter { existingCharNames.add(normalizeAssetDedupKey(it)) }
        .map { pendingCharacter(projectId, it) }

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
            refreshLocal -> refreshLocalDigest(currentNotes, extractedDigest, parts, scriptGenerator.localStoryExcerpt(combinedText))
            else -> "$currentNotes\n\n$extractedDigest"
        }
        requireRoomTransaction {
            checkScriptInputs(project, existingChars, existingScenes, episodeSummaries, episodes)
            insertScriptAssets(project.id, newCharacters, newScenes)
            val latest = checkNotNull(dao.getProject(projectId))
            dao.upsertProject(latest.copy(storyBibleNotes = mergedNotes, updatedAt = System.currentTimeMillis()))
        }
    }

    newCharacters.size to newScenes.size
}

/** Replace a recognizable generated block only. Keep edited or partial blocks intact. */
private fun refreshLocalDigest(notes: String, digest: String, parts: List<BiblePart>, oldExcerpt: String): String {
    val sources = parts.joinToString("\n") { it.marker + LEGACY_LOCAL_BIBLE }
    val header = digest.substringBefore("【核心人物】")
    val end = notes.indexOf(sources)
    val start = notes.lastIndexOf(header, end)
    fun preserveNotes() = "$digest\n\n$notes"
    if (end < 0 || start < 0 || (start > 0 && notes[start - 1] != '\n')) return preserveNotes()
    val after = end + sources.length
    if (after < notes.length && (notes[after] != '\n' || notes.startsWith("\n【来源：", after))) return preserveNotes()
    val fields = notes.substring(start + header.length, end).trimEnd().lines()
    if (fields.size !in 2..4 || fields[1] != "【核心设定与主线】$oldExcerpt") return preserveNotes()
    val currentNames = digest.lineSequence().filter { it.startsWith("【核心人物】") || it.startsWith("【提取人物】") }
        .flatMap { it.substringAfter('】').split('、') }.toSet()
    fun generatedList(line: String, label: String): Boolean = line.startsWith(label) &&
        line.removePrefix(label).split('、').all { name ->
            name.length in 2..11 && parts.any { name in it.text } &&
                (label == "【提取场景】" || name in currentNames || NovelCharacterNameExtractor.isNarrativeFragment(name))
        }
    if (fields[0] != "【核心人物】此段未识别到明确角色，请核对原文" && !generatedList(fields[0], "【核心人物】")) return preserveNotes()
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

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun DramaRepository.importAudioFirstChapterImpl(
    projectId: String,
    title: String,
    audioFile: File?,
    subtitleText: String?,
    subtitleFormat: String?,
    targetShotMs: Long,
    enrichPromptsWithLlm: Boolean): Result<Episode> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val existingSummaries = dao.getEpisodeSummaries(projectId)
    val nextEpisodeNumber = (existingSummaries.maxOfOrNull { it.episodeNumber } ?: 0) + 1
    val episodeId = "ep_${UUID.randomUUID().toString().replace("-", "").take(12)}"
    val resolvedTitle = title.trim().ifBlank { "第${nextEpisodeNumber}章 · 有声书切镜" }
    val trimmedSubtitle = subtitleText?.trim().orEmpty()

    val chapterAudioDir = File(audioDir, "audio_first_${sanitizeToken(episodeId, "ep")}")
    var created = false
    suspend fun prepareSegments() = withContext(Dispatchers.IO) {
        check(chapterAudioDir.mkdirs()) { "无法创建本章音频目录" }
        created = true
        val tempDecodedWav = File(chapterAudioDir, ".decoded_${sanitizeToken(episodeId, "ep")}.wav")
        val preparedAudioFile = audioFile?.let {
            GainAndFadeAudioProcessor.ensurePcm16MonoWav(it, tempDecodedWav) { ensureActive() }
        }
        try {
            AudioFirstChapterSplitter.splitChapterAudio(
                projectId = project.id,
                episodeId = episodeId,
                sourceAudioFile = preparedAudioFile,
                outputDir = chapterAudioDir,
                subtitleContent = subtitleText,
                subtitleFormat = subtitleFormat,
                targetShotMs = targetShotMs,
                requireCompleteAudio = preparedAudioFile != null,
                defaultProviderId = project.defaultProviderId.ifBlank { VideoProviderType.LOCAL_DEMO.id }
            ).also { result ->
                if (preparedAudioFile != null) {
                    val sourceMs = GainAndFadeAudioProcessor.readWavDurationMs(preparedAudioFile)
                    val invalid = result.segments.filter { segment ->
                        ensureActive()
                        val clip = segment.clippedWavFile
                        segment.startMs < 0L || segment.endMs > sourceMs || segment.durationMs <= 0L ||
                            clip == null || !clip.isFile || !clip.canRead() ||
                            GainAndFadeAudioProcessor.readWavDurationMs(clip).let { duration ->
                                duration <= 0L || kotlin.math.abs(duration - segment.durationMs) > 1L
                            }
                    }
                    require(invalid.isEmpty() && result.shots.size == result.segments.size) {
                        "音频片段 ${invalid.joinToString { it.index.toString() }} 裁切失败或时长无效，未导入章节"
                    }
                }
            }
        } finally {
            if (preparedAudioFile != audioFile && tempDecodedWav.exists()) {
                runCatching { tempDecodedWav.delete() }
            }
        }
    }

    try {
        val splitResult = prepareSegments()
        require(splitResult.shots.isNotEmpty()) {
            "未能从音频或字幕中切分出有效分镜，请确认音频为合法 16-bit PCM WAV 或提供有效 SRT/LRC 字幕"
        }

        val characters = if (enrichPromptsWithLlm) dao.getCharacters(projectId).map { it.toDomain() } else null
        val scenes = if (enrichPromptsWithLlm) dao.getScenes(projectId).map { it.toDomain() } else null
        val checkpointCommit = com.huangguo.drama.data.remote.ScriptCheckpointCommit()
        val finalShots = if (enrichPromptsWithLlm) {
            withContext(checkpointCommit) {
                tryEnrichAudioFirstShotPrompts(
                    project = project,
                    episodeNumber = nextEpisodeNumber,
                    episodeTitle = resolvedTitle,
                    shots = splitResult.shots,
                    characters = characters.orEmpty(),
                    scenes = scenes.orEmpty()
                )
            }
        } else {
            splitResult.shots
        }

        val episode = Episode(
            id = episodeId,
            projectId = project.id,
            episodeNumber = nextEpisodeNumber,
            title = resolvedTitle,
            synopsis = "Audio-First 自动切镜（${splitResult.mode}，共 ${finalShots.size} 镜）",
            sourceNovelText = trimmedSubtitle
        )

        appendScript(project, existingSummaries, listOf(episode), finalShots, characters, scenes)
        checkpointCommit.markCommitted()
        episode
    } catch (failure: Throwable) {
        // Cancellation can arrive just after Room committed. Never remove that chapter's media.
        if (created) withContext(NonCancellable + Dispatchers.IO) {
            runCatching { if (dao.getEpisode(episodeId) == null) chapterAudioDir.deleteRecursively() }
        }
        throw failure
    }
}

internal suspend fun DramaRepository.tryEnrichAudioFirstShotPrompts(
    project: DramaProject,
    episodeNumber: Int,
    episodeTitle: String,
    shots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>
): List<StoryboardShot> {
    val llmConfig = resolveLlmConfigForProject(project.id)
    return try {
        if (llmConfig.apiKey.isBlank() || llmConfig.baseUrl.isBlank()) {
            return shots
        }
        val scriptText = shots.mapNotNull { shot ->
            val text = shot.narration.ifBlank { shot.dialogue }.trim()
            text.takeIf { it.isNotEmpty() }
        }.joinToString("\n")
        if (scriptText.isBlank()) {
            return shots
        }
        val bundle = withScriptBilling(project.id) { scriptGenerator.adaptNovelChapterFaithfully(
            config = llmConfig,
            project = project,
            chapterNumber = episodeNumber,
            chapterTitle = episodeTitle,
            chapterText = scriptText,
            existingCharacters = characters,
            existingScenes = scenes,
            targetShotCount = shots.size.coerceIn(1, 120),
            budgetGate = { est, label -> assertWithinBudget(project.id, est, label) }
        ) }
        val generatedPrompts = bundle.shots.map { it.visualPrompt.trim() }
        if (generatedPrompts.isEmpty()) {
            return shots
        }
        val now = System.currentTimeMillis()
        shots.mapIndexed { idx, shot ->
            val enrichedPrompt = generatedPrompts.getOrNull(idx)?.takeIf { it.isNotEmpty() }
            if (enrichedPrompt != null) {
                shot.copy(visualPrompt = enrichedPrompt, updatedAt = now)
            } else {
                shot
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: BudgetExceededException) {
        throw e
    } catch (_: Exception) {
        shots
    }
}

internal suspend fun DramaRepository.importNovelDocxAsProjectImpl(
    inputStream: InputStream,
    defaultTitle: String,
    genre: DramaGenre,
    aspectRatio: String,
    narratorVoiceId: String): Result<DramaProject> = runSuspendCatching {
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
        aspectRatio = aspectRatio,
        narratorVoiceId = narratorVoiceId
    )
}

internal suspend fun DramaRepository.importNovelMarkdownAsProjectImpl(
    rawText: String,
    defaultTitle: String,
    genre: DramaGenre,
    aspectRatio: String,
    narratorVoiceId: String): Result<DramaProject> = runSuspendCatching {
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
        aspectRatio = aspectRatio,
        narratorVoiceId = narratorVoiceId
    )
}

suspend fun DramaRepository.persistParsedNovelAsProject(
    parsed: ParsedNovelBook,
    fallbackTitle: String,
    genre: DramaGenre,
    aspectRatio: String,
    narratorVoiceId: String
): DramaProject {
    require(parsed.chapters.isNotEmpty()) { "小说未解析出有效章节" }
    val resolvedTitle = parsed.bookTitle.trim().ifBlank { fallbackTitle }
    val resolvedRatio = VideoAspectRatio.fromRatio(aspectRatio).ratio
    val resolvedVoice = narratorVoiceId.trim().ifBlank { "zh_male_narrator_warm" }
    val previewLogline = parsed.chapters.firstOrNull()?.content
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        ?.take(120)
        .orEmpty()
        .ifBlank { "基于《$resolvedTitle》原著章节改编（共${parsed.chapters.size}章）" }

    val activeProvider = runSuspendCatching { configStore.activeProviderIdFlow.first() }
        .getOrDefault(VideoProviderType.LOCAL_DEMO.id)
    val created = createProject(
        title = resolvedTitle,
        genre = genre,
        logline = previewLogline,
        visualStyle = "电影级真人写实质感，35mm自然光影，${resolvedRatio}长篇小说影视化构图",
        providerId = activeProvider
    )
    val configuredProject = created.copy(
        aspectRatio = resolvedRatio,
        narratorVoiceId = resolvedVoice,
        updatedAt = System.currentTimeMillis()
    )
    try {
        dao.upsertProject(configuredProject.toEntity())
        importNovelBook(configuredProject.id, parsed).getOrThrow()
        return configuredProject
    } catch (t: Throwable) {
        withContext(NonCancellable) {
            runCatching { dao.deleteProjectCascadeAll(configuredProject.id, emptyList()) }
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
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }
    val glossary = getProjectGlossary(projectId)
    val providerType = VideoProviderType.entries.firstOrNull { it.id == shot.providerId }
        ?: VideoProviderType.entries.firstOrNull { it.id == project.defaultProviderId }
        ?: VideoProviderType.SEEDANCE

    val turnaroundCharacterIds = getTurnaroundCharacterIds(projectId)
    val styleControls = getProjectStyleControls(projectId)
    val effectiveProject = applyStyleControlsToProject(project, styleControls)
    val continuityDirectives = resolveContinuityDirectivesForShot(
        projectId = projectId,
        shot = shot,
        characters = characters,
        scene = scene
    )
    val compiled = PromptCompiler.compileShotPrompt(
        providerType = providerType,
        project = effectiveProject,
        shot = shot,
        characters = characters,
        scene = scene,
        customNegativePrompt = glossary.customNegativePrompt,
        turnaroundCharacterIds = turnaroundCharacterIds,
        continuityDirectives = continuityDirectives
    )
    val estimatedTokens = estimatePromptTokens(compiled.prompt, compiled.negativePrompt)
    CompiledPromptPreview(
        positivePrompt = compiled.prompt,
        negativePrompt = compiled.negativePrompt,
        estimatedTokens = estimatedTokens
    )
}

private fun pendingCharacter(projectId: String, name: String) = CharacterAsset(
    id = "char_${UUID.randomUUID().toString().take(8)}",
    projectId = projectId,
    name = name,
    roleTag = "待确认",
    appearancePrompt = "原著真人写实人物形象（$name），自然神态与真实肤质",
    wardrobePrompt = "契合原著时代与身份的写实服装",
    voiceStyle = "",
    voiceId = ""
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
                environmentPrompt = "原著实景空间：$name，${aspectRatio.ifBlank { "16:9" }}电影级真人实拍美术陈设",
                lightingStyle = "自然写实电影光影"
            )
        }
}

internal fun DramaRepository.splitTextAtParagraphMidpoint(rawText: String): Pair<String, String> {
    val mid = rawText.length / 2
    val first = rawText.indexOfFirst { !it.isWhitespace() }
    val last = rawText.indexOfLast { !it.isWhitespace() }
    if (first >= last) return rawText to ""
    fun nearest(regex: Regex) = regex.findAll(rawText).map { it.range.last + 1 }
        .filter { it > first && it <= last }.minByOrNull { kotlin.math.abs(it - mid) }
    var cut = nearest(Regex("""[\r\n]+""")) ?: nearest(Regex("""[。！？!?；;][”」』"]?"""))
        ?: mid.coerceIn(first + 1, last)
    if (rawText[cut - 1].isHighSurrogate()) cut++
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
            requireRoomTransaction {
                check(modifiedShots.none { isShotLocked(it.id) || scriptShotBusy(it) }) { "批量替换期间分镜已锁定或生成中，请重试" }
                for (epId in affectedEpisodeIds) {
                    val before = originals.getValue(epId).sortedBy { it.shotIndex }
                    check(dao.getEpisode(epId)?.projectId == projectId &&
                        dao.getEpisodeShots(epId).map { it.toDomain() } == before) { "批量替换期间章节已变更，请重试" }
                    saveSnapshotWithTakes(projectId, epId, "批量替换前自动备份: $findText", before)
                }
                val beforeById = targetShots.associateBy { it.id }
                dao.upsertShots(modifiedShots.map { it.invalidateChangedMedia(beforeById.getValue(it.id)).toEntity() })
                affectedEpisodeIds.forEach { dao.invalidateEpisodeExport(it) }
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
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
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
    val takes = shots.flatMap { shot -> dao.getShotTakes(shot.id).map { it.toDomain() } }
    return episodeSnapshotStore.saveSnapshot(projectId, episodeId, label, shots,
        preserveHistory = true, takes = takes)
}

internal suspend fun DramaRepository.restoreEpisodeSnapshotImpl(
    episodeId: String,
    snapshotId: String
): Result<List<StoryboardShot>> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    require(snapshotId.isNotBlank()) { "快照 ID 不能为空" }
    val snapshot = episodeSnapshotStore.getSnapshot(episodeId, snapshotId)
        ?: error("未找到指定的分镜快照")
    require(snapshot.episodeId == episodeId && snapshot.shotCount == snapshot.shots.size &&
        snapshot.shots.all { it.episodeId == episodeId && it.id.isNotBlank() } && snapshot.hasValidTakes()) {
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
                val validLocalVideo = validateExistingMediaPath(shot.localVideoPath)
                val validLipSynced = validateExistingMediaPath(shot.lipSyncedVideoPath)
                val validKeyframe = validateExistingMediaPath(shot.keyframeLocalPath)
                val validAudio = validateExistingMediaPath(shot.localAudioPath)
                val remoteOnly = shot.localVideoPath.isBlank() && shot.lipSyncedVideoPath.isBlank() &&
                    shot.remoteVideoUrl.isNotBlank()
                val missingVideo = validLocalVideo.isBlank() && validLipSynced.isBlank() && !remoteOnly
                // A historical queue state is not a live remote job and must never start polling.
                val staleJob = shot.hasActiveVideoWork()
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
                    localVideoPath = validLocalVideo,
                    lipSyncedVideoPath = validLipSynced,
                    keyframeLocalPath = validKeyframe,
                    localAudioPath = validAudio,
                    audioDurationMs = if (validAudio.isBlank()) 0L else shot.audioDurationMs,
                    status = nextStatus,
                    remoteTaskId = if (staleJob) "" else shot.remoteTaskId,
                    remotePollEndpoint = if (staleJob) "" else shot.remotePollEndpoint,
                    progressPercent = nextProgress,
                    updatedAt = now
                )
            }
    }
    val restoredIds = normalized.mapTo(hashSetOf()) { it.id }
    requireRoomTransaction {
        val ownerProjectId = dao.getEpisode(episodeId)?.projectId ?: error("章节已删除")
        check(dao.getEpisodeShots(episodeId).map { it.toDomain() } == currentShots &&
            (currentShots + normalized).none { isShotLocked(it.id) || scriptShotBusy(it) }) { "分镜已修改、锁定或生成中，请重试" }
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
        val currentTakes = currentShots.flatMap { dao.getShotTakes(it.id) }
        val previousOwners = currentTakes.associateBy { it.id }
        require(snapshot.takes.orEmpty().all { take ->
            val existing = previousOwners[take.id]
            existing == null || (existing.shotId == take.shotId && existing.projectId == ownerProjectId)
        }) {
            "快照中的版本已被其他分镜占用"
        }
        if (currentShots.isNotEmpty()) {
            episodeSnapshotStore.saveSnapshot(ownerProjectId, episodeId, "回滚前自动备份", currentShots,
                preserveHistory = true, takes = currentTakes.map { it.toDomain() })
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
        val takesByShot = snapshot.takes?.groupBy { it.shotId }
        val currentByShot = currentTakes.groupBy { it.shotId }
        for (shot in restored) {
            val activePath = shot.lipSyncedVideoPath.ifBlank { shot.localVideoPath }
            fun matchesPlayback(localPath: String, remoteUrl: String): Boolean = when {
                activePath.isNotBlank() -> localPath.isNotBlank() && canonicalOrAbsolute(localPath) == canonicalOrAbsolute(activePath)
                else -> shot.status == ShotStatus.COMPLETED && localPath.isBlank() &&
                    remoteUrl.isNotBlank() && remoteUrl == shot.remoteVideoUrl
            }
            dao.clearSelectedTakes(shot.id)
            if (takesByShot == null) {
                // Legacy snapshots only have the playback path. Keep the pool and match that path.
                currentByShot[shot.id].orEmpty().firstOrNull {
                    matchesPlayback(it.localVideoPath, it.remoteVideoUrl)
                }?.let { dao.markTakeSelected(it.id) }
                continue
            }
            for (take in takesByShot[shot.id].orEmpty()) {
                val path = validateExistingMediaPath(take.localVideoPath)
                val record = take.copy(localVideoPath = path,
                    isSelected = take.isSelected && matchesPlayback(path, take.remoteVideoUrl)).toEntity()
                if (record.id in previousOwners) dao.upsertShotTake(record)
                else dao.insertImportedTake(record) // ABORT on a foreign ID, rolling back the whole restore.
            }
        }
        restored
    }
}
