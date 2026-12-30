package com.huangguo.drama.data

import android.content.Context
import com.huangguo.drama.data.local.EpisodeEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 跨集服化道与状态连续性台账分类。
 */
enum class ContinuityCategory(
    val displayName: String,
    val promptLabel: String
) {
    COSTUME("服装", "Costume"),
    INJURY_MAKEUP("伤妆", "Injury/Makeup"),
    PROP("道具", "Prop"),
    WEATHER_TIME("天气时间", "Weather/Time"),
    LOCATION_STATE("场景状态", "Location State"),
    AGE_STAGE("年龄阶段", "Age/Stage");

    companion object {
        fun fromName(raw: String?): ContinuityCategory =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: COSTUME
    }
}

enum class ContinuityOrigin { MANUAL, AUTO, LEGACY }

/**
 * 单条跨集连续性状态台账记录。
 */
data class ContinuityEntry(
    val id: String,
    val projectId: String,
    val category: ContinuityCategory,
    val subjectName: String,
    val description: String,
    val startEpisodeIndex: Int,
    val endEpisodeIndex: Int? = null,
    val isActive: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val origin: ContinuityOrigin = ContinuityOrigin.MANUAL
)

/**
 * 跨集连续性冲突或配置异常预警。
 */
data class ContinuityWarning(
    val severity: String,
    val title: String,
    val detail: String,
    val episodeIndex: Int,
    val entryId: String? = null,
    val category: ContinuityCategory? = null,
    val subjectName: String? = null
)

/**
 * 「跨集服化道与状态连续性台账（Continuity Tracker）」端侧 sidecar 存储引擎。
 *
 * 按项目隔离存储为 `continuity_<projectId>.json`，使用 `org.json.JSONObject` / `JSONArray`
 * 进行零额外依赖序列化，并通过同目录 `.tmp` + `fsync` + 原子替换保障落盘一致性。
 */
class ContinuityStateStore(private val baseDir: File) {

    constructor(context: Context) : this(File(context.filesDir, DEFAULT_SUBDIR))

    private data class CachedEntries(
        val lastModified: Long,
        val fileLength: Long,
        val entries: List<ContinuityEntry>
    )

    private val lock = Any()
    private val memoryCache = HashMap<String, CachedEntries>()

    fun listEntries(projectId: String): List<ContinuityEntry> = synchronized(lock) {
        val file = storeFileFor(projectId)
        readEntriesLocked(file, projectId.trim())
    }

    fun entriesForArchive(projectId: String): List<ContinuityEntry> = synchronized(lock) {
        val file = (listOf(storeFileFor(projectId)) + legacyCandidateFilesFor(projectId))
            .firstOrNull { !Files.notExists(it.toPath()) } ?: return@synchronized emptyList()
        parseArchiveEntries(file.readText(), projectId)
    }

    /** Preserve membership by episode, not just the two endpoints of a possibly split range. */
    private fun ContinuityEntry.inNewOrder(
        oldNumbersInNewOrder: List<Int>, previousLast: Int, reorderId: UUID
    ): List<ContinuityEntry> {
        val end = endEpisodeIndex
        if (startEpisodeIndex > previousLast || startEpisodeIndex <= 0 || (end != null && end < startEpisodeIndex)) {
            return listOf(this)
        }
        val ranges = mutableListOf<ContinuityEntry>()
        var start = 0
        fun finish(until: Int?) {
            // The same entry can exist in both storage roots. Its fragments must still
            // deduplicate by ID when generating a prompt or making a backup.
            val pieceId = if (ranges.isEmpty()) id else
                UUID.nameUUIDFromBytes("$reorderId:$id:$start:$until".toByteArray()).toString()
            ranges += copy(id = pieceId, startEpisodeIndex = start, endEpisodeIndex = until)
            start = 0
        }
        oldNumbersInNewOrder.forEachIndexed { index, old ->
            val included = old >= startEpisodeIndex && (end == null || old <= end)
            if (included && start == 0) start = index + 1
            if (!included && start != 0) finish(index)
        }
        // Future episodes must still inherit an open rule even if its last covered chapter
        // moved to the middle. Do not extend a finite rule past its original end.
        if (end == null || end > previousLast) {
            if (start == 0) start = oldNumbersInNewOrder.size + 1
            finish(end)
        } else if (start != 0) finish(oldNumbersInNewOrder.size)
        // A finite interval can fall entirely into a hole in legacy episode numbering.
        // Compaction must not silently attach it to an unrelated episode.
        return ranges.ifEmpty { listOf(copy(isActive = false)) }
    }

    /** One strict read and one atomic write. The caller registers the undo with its Room edit. */
    fun reorderRanges(
        projectId: String, oldNumbersInNewOrder: List<Int>, reorderId: UUID = UUID.randomUUID()
    ): () -> Unit = synchronized(lock) {
        val last = oldNumbersInNewOrder.maxOrNull() ?: return@synchronized {}
        val before = entriesForArchive(projectId)
        val changes = before.mapNotNull { original ->
            val pieces = original.inNewOrder(oldNumbersInNewOrder, last, reorderId)
            if (pieces.singleOrNull() == original) null else original to pieces
        }.toMap()
        if (changes.isEmpty()) return@synchronized {}
        fun write(entries: List<ContinuityEntry>) {
            writeEntriesAtomicallyLocked(storeFileFor(projectId), projectId, sortEntries(entries))
            deleteLegacyFilesQuietly(projectId)
        }
        write(before.flatMap { changes[it] ?: listOf(it) })
        val rollback: () -> Unit = {
            synchronized(lock) {
                val live = entriesForArchive(projectId).associateBy { it.id }.toMutableMap()
                var restored = false
                for ((original, pieces) in changes) {
                    // Do not undo a newer user edit or recreate a deleted fragment.
                    if (pieces.any { live[it.id] != it }) continue
                    pieces.forEach { live.remove(it.id) }
                    live[original.id] = original
                    restored = true
                }
                if (restored) write(live.values.toList())
            }
        }
        rollback
    }

    fun upsertEntry(entry: ContinuityEntry): List<ContinuityEntry> = synchronized(lock) {
        val normalizedProjectId = entry.projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val normalizedDescription = entry.description.trim()
        require(normalizedDescription.isNotEmpty()) { "连续性状态描述不能为空" }

        val file = storeFileFor(normalizedProjectId)
        val existing = readEntriesLocked(file, normalizedProjectId)
        val normalizedId = entry.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val normalizedSubject = entry.subjectName.trim().ifEmpty { defaultSubjectFor(entry.category) }
        val normalizedEntry = entry.copy(
            id = normalizedId,
            projectId = normalizedProjectId,
            subjectName = normalizedSubject,
            description = normalizedDescription,
            updatedAtMs = if (entry.updatedAtMs > 0L) entry.updatedAtMs else System.currentTimeMillis()
        )

        val updated = existing.filterNot { it.id == normalizedId } + normalizedEntry
        val sorted = sortEntries(updated)
        writeEntriesAtomicallyLocked(file, normalizedProjectId, sorted)
        deleteLegacyFilesQuietly(normalizedProjectId)
        sorted
    }

    fun upsertEntriesBatch(entries: List<ContinuityEntry>): List<ContinuityEntry> = synchronized(lock) {
        if (entries.isEmpty()) return@synchronized emptyList()
        val grouped = LinkedHashMap<String, MutableList<ContinuityEntry>>()
        for (entry in entries) {
            val normalizedProjectId = entry.projectId.trim()
            val normalizedDescription = entry.description.trim()
            if (normalizedProjectId.isEmpty() || normalizedDescription.isEmpty()) continue
            grouped.getOrPut(normalizedProjectId) { mutableListOf() }.add(entry)
        }
        if (grouped.isEmpty()) return@synchronized emptyList()

        var lastSorted: List<ContinuityEntry> = emptyList()
        val now = System.currentTimeMillis()
        for ((projectId, projectEntries) in grouped) {
            val file = storeFileFor(projectId)
            val existing = readEntriesLocked(file, projectId)
            val merged = LinkedHashMap<String, ContinuityEntry>(existing.size + projectEntries.size)
            for (item in existing) {
                merged[item.id] = item
            }
            for (entry in projectEntries) {
                val normalizedId = entry.id.trim().ifEmpty { UUID.randomUUID().toString() }
                val normalizedSubject = entry.subjectName.trim().ifEmpty { defaultSubjectFor(entry.category) }
                val normalizedDescription = entry.description.trim()
                merged[normalizedId] = entry.copy(
                    id = normalizedId,
                    projectId = projectId,
                    subjectName = normalizedSubject,
                    description = normalizedDescription,
                    updatedAtMs = if (entry.updatedAtMs > 0L) entry.updatedAtMs else now
                )
            }
            val sorted = sortEntries(merged.values.toList())
            writeEntriesAtomicallyLocked(file, projectId, sorted)
            deleteLegacyFilesQuietly(projectId)
            lastSorted = sorted
        }
        lastSorted
    }

    // One person can carry multiple props. Other categories represent one state per subject.
    private data class Slot(val category: ContinuityCategory, val subject: String, val prop: String?)

    private fun ContinuityEntry.slot(): Slot = Slot(
        category, subjectName.trim().lowercase(),
        if (category == ContinuityCategory.PROP) description.trim().lowercase() else null
    )

    private fun ContinuityEntry.covers(episode: Int): Boolean =
        startEpisodeIndex <= episode && (endEpisodeIndex == null || episode <= endEpisodeIndex)

    /** Keep each observation, including a return to an earlier state. Only auto ranges may shrink. */
    private fun reconcileAutoRanges(
        entries: List<ContinuityEntry>,
        affectedSlots: Set<Slot>? = null
    ): List<ContinuityEntry> {
        val sorted = sortEntries(entries)
        val starts = mutableMapOf<Slot, java.util.TreeSet<Int>>()
        for (entry in sorted) {
            if (!entry.isActive || entry.startEpisodeIndex <= 0 || !entry.covers(entry.startEpisodeIndex)) continue
            val slot = entry.slot()
            if (affectedSlots == null || slot in affectedSlots) {
                starts.getOrPut(slot) { java.util.TreeSet() }.add(entry.startEpisodeIndex)
            }
        }
        return sorted.map { entry ->
            if (entry.origin != ContinuityOrigin.AUTO || !entry.isActive || entry.startEpisodeIndex <= 0 ||
                !entry.covers(entry.startEpisodeIndex)) return@map entry
            // Imported records can share a start. They all have the same next distinct boundary.
            val boundaries = starts[entry.slot()] ?: return@map entry
            val next = boundaries.higher(entry.startEpisodeIndex)
            when {
                entry.category.isEphemeralAutoScope() -> entry.copy(endEpisodeIndex = entry.startEpisodeIndex)
                next != null && entry.covers(next) -> entry.copy(endEpisodeIndex = next - 1)
                else -> entry
            }
        }
    }

    fun upsertAutoExtractedEntries(
        projectId: String,
        episodeIndex: Int,
        candidates: List<ContinuityEntry>
    ): Int = synchronized(lock) {
        val owner = projectId.trim()
        if (owner.isEmpty() || episodeIndex <= 0 || candidates.isEmpty()) return@synchronized 0
        val file = storeFileFor(owner)
        val existing = readEntriesLocked(file, owner).toMutableList()
        val ids = existing.mapTo(hashSetOf()) { it.id }
        val observations = candidates.filter { it.description.isNotBlank() }.map { candidate ->
            val cleanSubject = candidate.subjectName.trim().ifEmpty { defaultSubjectFor(candidate.category) }
            val cleanDesc = candidate.description.trim()
            val isModifierOnlyCostume = !GARMENT_NOUN_EXTRACT_REGEX.containsMatchIn(cleanDesc) ||
                STOCKING_DAMAGE_REGEX.containsMatchIn(cleanDesc)
            val mergedDesc = if (candidate.category == ContinuityCategory.COSTUME &&
                cleanDesc.isNotEmpty() && isModifierOnlyCostume
            ) {
                val slot = Slot(ContinuityCategory.COSTUME, cleanSubject.lowercase(), null)
                val baseEntry = existing
                    .filter {
                        it.isActive && it.category == ContinuityCategory.COSTUME && it.slot() == slot &&
                            GARMENT_NOUN_EXTRACT_REGEX.containsMatchIn(it.description) &&
                            !STOCKING_DAMAGE_REGEX.containsMatchIn(it.description) &&
                            (it.startEpisodeIndex < episodeIndex || (it.startEpisodeIndex == episodeIndex && it.covers(episodeIndex)))
                    }
                    .maxByOrNull { it.startEpisodeIndex }
                if (baseEntry != null) {
                    val basePart = baseEntry.description.substringBefore('（').trim().ifEmpty { baseEntry.description }
                    val existingMod = baseEntry.description.substringAfter('（', "").substringBefore('）').trim()
                    val newMod = COSTUME_MODIFIER_CUE_REGEX.find(cleanDesc)?.value ?: cleanDesc.take(18)
                    val mergedMod = if (existingMod.isNotEmpty() && !existingMod.contains(newMod)) {
                        "$existingMod，$newMod"
                    } else {
                        existingMod.ifEmpty { newMod }
                    }
                    "${basePart}（${mergedMod.take(28)}）".take(MAX_EXTRACTED_DESCRIPTION_LEN)
                } else cleanDesc
            } else cleanDesc
            candidate.copy(
                projectId = owner,
                subjectName = cleanSubject,
                description = mergedDesc,
                startEpisodeIndex = episodeIndex,
                endEpisodeIndex = if (candidate.category.isEphemeralAutoScope()) episodeIndex else candidate.endEpisodeIndex,
                isActive = true,
                origin = ContinuityOrigin.AUTO
            )
        }.associateBy { it.slot() }
        val changedSlots = mutableSetOf<Slot>()
        for ((slot, candidate) in observations) {
            val matching = existing.withIndex().filter { (_, item) -> item.slot() == slot && item.covers(episodeIndex) }
            // Never edit a user rule, infer ownership of an old record, or undo a user's disable action.
            if (matching.any { (_, item) ->
                    (item.isActive && item.origin != ContinuityOrigin.AUTO) ||
                        (!item.isActive && item.description.trim().equals(candidate.description, ignoreCase = true))
                }) continue
            val previous = matching.firstOrNull { (_, item) -> item.isActive && item.startEpisodeIndex == episodeIndex }
            if (previous != null) {
                if (previous.value.description.equals(candidate.description, ignoreCase = true)) continue
                existing[previous.index] = candidate.copy(id = previous.value.id)
            } else {
                val id = candidate.id.trim().takeIf { it.isNotEmpty() && ids.add(it) } ?: UUID.randomUUID().toString()
                existing += candidate.copy(id = id)
            }
            changedSlots += slot
        }
        if (changedSlots.isNotEmpty()) {
            writeEntriesAtomicallyLocked(file, owner, reconcileAutoRanges(existing, changedSlots))
            deleteLegacyFilesQuietly(owner)
        }
        changedSlots.size
    }

    /** Only collapse identical observations in the same episode. Never merge distinct chapter facts. */
    fun compactRedundantEntries(projectId: String): Int = synchronized(lock) {
        val owner = projectId.trim()
        if (owner.isEmpty()) return@synchronized 0
        val file = storeFileFor(owner)
        val existing = readEntriesLocked(file, owner)
        val seen = hashSetOf<ContinuityEntry>()
        val compacted = reconcileAutoRanges(existing).filter { entry ->
            !entry.isActive || entry.origin == ContinuityOrigin.MANUAL || entry.startEpisodeIndex <= 0 ||
                !entry.covers(entry.startEpisodeIndex) || seen.add(entry.copy(id = "", updatedAtMs = 0L))
        }
        val byId = existing.associateBy { it.id }
        val changes = existing.size - compacted.size + compacted.count { it != byId[it.id] }
        if (changes > 0) {
            writeEntriesAtomicallyLocked(file, owner, compacted)
            deleteLegacyFilesQuietly(owner)
        }
        changes
    }

    /** Remove all auto-extracted entries while preserving manual and legacy user records. */
    fun clearAutoExtractedEntries(projectId: String): Int = synchronized(lock) {
        val owner = projectId.trim()
        if (owner.isEmpty()) return@synchronized 0
        val file = storeFileFor(owner)
        val existing = readEntriesLocked(file, owner)
        val remaining = sortEntries(existing.filterNot { it.origin == ContinuityOrigin.AUTO })
        val removed = existing.size - remaining.size
        if (removed > 0) {
            writeEntriesAtomicallyLocked(file, owner, remaining)
            deleteLegacyFilesQuietly(owner)
        }
        removed
    }

    fun setEntryActive(projectId: String, entryId: String, active: Boolean): Boolean = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val normalizedEntryId = entryId.trim()
        val file = storeFileFor(normalizedProjectId)
        val existing = readEntriesLocked(file, normalizedProjectId)
        val entry = existing.firstOrNull { it.id == normalizedEntryId } ?: return@synchronized false
        if (entry.isActive != active) {
            val updated = entry.copy(isActive = active, updatedAtMs = System.currentTimeMillis())
            val toggled = existing.map { if (it.id == normalizedEntryId) updated else it }
            // Other chapters may have been extracted while this rule was disabled.
            val entries = if (active) reconcileAutoRanges(toggled, setOf(updated.slot())) else sortEntries(toggled)
            writeEntriesAtomicallyLocked(file, normalizedProjectId, entries)
            deleteLegacyFilesQuietly(normalizedProjectId)
        }
        true
    }

    fun deleteEntry(projectId: String, entryId: String): List<ContinuityEntry> = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        val normalizedEntryId = entryId.trim()
        val file = storeFileFor(normalizedProjectId)
        val existing = readEntriesLocked(file, normalizedProjectId)
        val remaining = sortEntries(existing.filterNot { it.id == normalizedEntryId })
        if (remaining.size != existing.size) {
            writeEntriesAtomicallyLocked(file, normalizedProjectId, remaining)
        }
        deleteLegacyFilesQuietly(normalizedProjectId)
        remaining
    }

    fun replaceAll(projectId: String, entries: List<ContinuityEntry>) = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val file = storeFileFor(normalizedProjectId)
        val deduplicated = LinkedHashMap<String, ContinuityEntry>()
        for (item in entries) {
            val desc = item.description.trim()
            if (desc.isEmpty()) continue
            val normalizedId = item.id.trim().ifEmpty { UUID.randomUUID().toString() }
            deduplicated[normalizedId] = item.copy(
                id = normalizedId,
                projectId = normalizedProjectId,
                subjectName = item.subjectName.trim().ifEmpty { defaultSubjectFor(item.category) },
                description = desc,
                updatedAtMs = if (item.updatedAtMs > 0L) item.updatedAtMs else System.currentTimeMillis()
            )
        }
        val sorted = sortEntries(deduplicated.values.toList())
        writeEntriesAtomicallyLocked(file, normalizedProjectId, sorted)
        deleteLegacyFilesQuietly(normalizedProjectId)
    }

    fun exportJson(projectId: String): String = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        val entries = sortEntries(readEntriesLocked(storeFileFor(normalizedProjectId), normalizedProjectId))
        encodePayloadJson(normalizedProjectId, entries)
    }

    fun importJson(projectId: String, json: String): List<ContinuityEntry> = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val parsed = parseEntriesJsonOrNull(json, normalizedProjectId) ?: return@synchronized emptyList()
        val deduplicated = LinkedHashMap<String, ContinuityEntry>()
        for (item in parsed) {
            val desc = item.description.trim()
            if (desc.isEmpty()) continue
            val normalizedId = item.id.trim().ifEmpty { UUID.randomUUID().toString() }
            deduplicated[normalizedId] = item.copy(
                id = normalizedId,
                projectId = normalizedProjectId,
                subjectName = item.subjectName.trim().ifEmpty { defaultSubjectFor(item.category) },
                description = desc,
                updatedAtMs = if (item.updatedAtMs > 0L) item.updatedAtMs else System.currentTimeMillis()
            )
        }
        val sorted = sortEntries(deduplicated.values.toList())
        writeEntriesAtomicallyLocked(storeFileFor(normalizedProjectId), normalizedProjectId, sorted)
        deleteLegacyFilesQuietly(normalizedProjectId)
        sorted
    }

    fun resolveActiveForEpisode(
        projectId: String,
        episodeIndex: Int,
        involvedSubjects: Set<String> = emptySet()
    ): List<ContinuityEntry> {
        val activeInEpisode = listEntries(projectId).filter { entry ->
            entry.isActive &&
                entry.startEpisodeIndex <= episodeIndex &&
                (entry.endEpisodeIndex == null || episodeIndex <= entry.endEpisodeIndex)
        }

        val normalizedSubjects = involvedSubjects
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        if (normalizedSubjects.isEmpty()) {
            return activeInEpisode
        }

        val prioritizedMatched = mutableListOf<ContinuityEntry>()
        val generalOrWeather = mutableListOf<ContinuityEntry>()

        for (entry in activeInEpisode) {
            when {
                matchesAnySubject(entry.subjectName, normalizedSubjects) -> prioritizedMatched += entry
                entry.category == ContinuityCategory.WEATHER_TIME || isUniversalSubject(entry.subjectName) -> {
                    generalOrWeather += entry
                }
            }
        }

        return prioritizedMatched + generalOrWeather
    }

    fun formatPromptDirectives(
        entries: List<ContinuityEntry>,
        maxEntries: Int = MAX_PROMPT_DIRECTIVE_ENTRIES
    ): String {
        if (entries.isEmpty()) return ""

        val prioritizedEntries = entries.sortedWith(
            compareBy<ContinuityEntry> { it.origin == ContinuityOrigin.AUTO }
                .thenByDescending { it.startEpisodeIndex }
                .thenByDescending { it.updatedAtMs }
                .thenBy { it.category.ordinal }
                .thenBy { it.subjectName.lowercase() }
                .thenBy { it.id }
        )
        val seenSlots = HashSet<Slot>()
        val selected = mutableListOf<ContinuityEntry>()
        val limit = maxEntries.coerceAtLeast(1)
        for (entry in prioritizedEntries) {
            if (seenSlots.add(entry.slot())) {
                selected += entry
                if (selected.size >= limit) break
            }
        }
        if (selected.isEmpty()) return ""

        val lines = mutableListOf<String>()
        lines += "[CONTINUITY LOCK / 跨集连续性约束]"
        for (entry in selected) {
            val rangeTag = formatEpisodeRange(entry.startEpisodeIndex, entry.endEpisodeIndex)
            val subject = entry.subjectName.trim().ifEmpty { defaultSubjectFor(entry.category) }
            lines += "- ${entry.category.promptLabel} (${entry.category.displayName}) | $subject: ${entry.description.trim()} ($rangeTag)"
        }
        lines += "Strictly preserve the above wardrobe, injury/makeup, props, weather/time, and location continuity across shots."
        return lines.joinToString("\n")
    }

    fun detectContinuityWarnings(
        projectId: String,
        episodes: List<EpisodeEntity>
    ): List<ContinuityWarning> {
        val entries = listEntries(projectId)
        if (entries.isEmpty()) return emptyList()

        val warnings = mutableListOf<ContinuityWarning>()
        val maxEpisodeNumber = episodes.maxOfOrNull { it.episodeNumber }

        for (entry in entries) {
            if (entry.startEpisodeIndex <= 0) {
                warnings += ContinuityWarning(
                    severity = SEVERITY_ERROR,
                    title = "起始集数无效",
                    detail = "「${entry.subjectName} - ${entry.category.displayName}」的起始集数 (${entry.startEpisodeIndex}) 必须大于 0。",
                    episodeIndex = entry.startEpisodeIndex,
                    entryId = entry.id,
                    category = entry.category,
                    subjectName = entry.subjectName
                )
            }
            if (entry.endEpisodeIndex != null && entry.startEpisodeIndex > entry.endEpisodeIndex) {
                warnings += ContinuityWarning(
                    severity = SEVERITY_ERROR,
                    title = "集数区间倒置",
                    detail = "「${entry.subjectName} - ${entry.category.displayName}」起始集数 (第${entry.startEpisodeIndex}集) 大于结束集数 (第${entry.endEpisodeIndex}集)，该条目不会在任何集数生效。",
                    episodeIndex = entry.startEpisodeIndex,
                    entryId = entry.id,
                    category = entry.category,
                    subjectName = entry.subjectName
                )
            }
            if (maxEpisodeNumber != null && maxEpisodeNumber > 0) {
                if (entry.startEpisodeIndex > maxEpisodeNumber) {
                    warnings += ContinuityWarning(
                        severity = SEVERITY_WARNING,
                        title = "起始集数超出当前剧集范围",
                        detail = "「${entry.subjectName} - ${entry.category.displayName}」起始于第${entry.startEpisodeIndex}集，但当前项目仅有 $maxEpisodeNumber 集。",
                        episodeIndex = entry.startEpisodeIndex,
                        entryId = entry.id,
                        category = entry.category,
                        subjectName = entry.subjectName
                    )
                } else if (entry.endEpisodeIndex != null && entry.endEpisodeIndex > maxEpisodeNumber) {
                    warnings += ContinuityWarning(
                        severity = SEVERITY_WARNING,
                        title = "结束集数超出当前剧集范围",
                        detail = "「${entry.subjectName} - ${entry.category.displayName}」结束于第${entry.endEpisodeIndex}集，超过当前项目总集数 ($maxEpisodeNumber)。",
                        episodeIndex = entry.endEpisodeIndex,
                        entryId = entry.id,
                        category = entry.category,
                        subjectName = entry.subjectName
                    )
                }
            }
        }

        val validActiveEntries = entries.filter { entry ->
            entry.isActive &&
                entry.startEpisodeIndex > 0 &&
                (entry.endEpisodeIndex == null || entry.startEpisodeIndex <= entry.endEpisodeIndex)
        }
        if (validActiveEntries.size < 2) {
            return warnings
        }

        val episodeIndicesToCheck = buildSet {
            episodes.forEach { if (it.episodeNumber > 0) add(it.episodeNumber) }
            if (isEmpty()) {
                validActiveEntries.forEach { entry ->
                    add(entry.startEpisodeIndex)
                    entry.endEpisodeIndex?.let { add(it) }
                }
            }
        }.sorted()

        data class ConflictSignature(
            val category: ContinuityCategory,
            val subjectKey: String,
            val descriptions: List<String>
        )
        data class ConflictRun(
            val category: ContinuityCategory,
            val subjectLabel: String,
            val descriptions: List<String>,
            val startEpisode: Int,
            var endEpisode: Int,
            var count: Int
        )

        val activeRuns = LinkedHashMap<ConflictSignature, ConflictRun>()
        val completedRuns = mutableListOf<ConflictRun>()

        for (epIndex in episodeIndicesToCheck) {
            val activeAtEpisode = validActiveEntries.filter { entry ->
                entry.category != ContinuityCategory.PROP && entry.startEpisodeIndex <= epIndex &&
                    (entry.endEpisodeIndex == null || epIndex <= entry.endEpisodeIndex)
            }

            val grouped = activeAtEpisode.groupBy { entry ->
                entry.category to entry.subjectName.trim().lowercase()
            }

            val seenThisEpisode = HashSet<ConflictSignature>()
            for ((key, group) in grouped) {
                val distinctDescriptions = group.map { it.description.trim() }.distinct()
                if (distinctDescriptions.size > 1) {
                    val (category, subjectKey) = key
                    val subjectLabel = group.first().subjectName.trim()
                    val signature = ConflictSignature(category, subjectKey, distinctDescriptions)
                    seenThisEpisode += signature
                    val existingRun = activeRuns[signature]
                    if (existingRun != null) {
                        existingRun.endEpisode = epIndex
                        existingRun.count += 1
                    } else {
                        activeRuns[signature] = ConflictRun(
                            category = category,
                            subjectLabel = subjectLabel,
                            descriptions = distinctDescriptions,
                            startEpisode = epIndex,
                            endEpisode = epIndex,
                            count = 1
                        )
                    }
                }
            }

            val endedKeys = activeRuns.keys.filter { it !in seenThisEpisode }
            for (ended in endedKeys) {
                activeRuns.remove(ended)?.let { completedRuns += it }
            }
        }
        completedRuns += activeRuns.values

        for (run in completedRuns.sortedWith(compareBy<ConflictRun> { it.startEpisode }.thenBy { it.category.ordinal }.thenBy { it.subjectLabel })) {
            val joinedStates = run.descriptions.take(3).joinToString(" / ") { "「$it」" } +
                if (run.descriptions.size > 3) " 等 ${run.descriptions.size} 项" else ""
            val episodeSpan = if (run.startEpisode == run.endEpisode) {
                "第${run.startEpisode}集"
            } else {
                "第${run.startEpisode}~${run.endEpisode}集"
            }
            val spanDetail = if (run.startEpisode == run.endEpisode) {
                "在第${run.startEpisode}集"
            } else {
                "在第${run.startEpisode}~${run.endEpisode}集（共${run.count}集）"
            }
            warnings += ContinuityWarning(
                severity = SEVERITY_WARNING,
                title = "${episodeSpan}存在${run.category.displayName}状态冲突",
                detail = "主体「${run.subjectLabel}」${spanDetail}同时命中 ${run.descriptions.size} 条有效${run.category.displayName}状态：$joinedStates，请检查集数区间、清理冗余或停用旧状态。",
                episodeIndex = run.startEpisode,
                category = run.category,
                subjectName = run.subjectLabel
            )
        }

        return warnings
    }

    fun extractRuleBasedCandidates(
        projectId: String,
        episodeIndex: Int,
        chapterText: String,
        characterNames: List<String>
    ): List<ContinuityEntry> {
        val cleanedText = chapterText.trim()
        if (cleanedText.isEmpty()) return emptyList()

        val normalizedCharacters = characterNames
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedByDescending { it.length }
            .toList()

        // Strip balanced quoted dialogue so spoken lines are never misread as visual state.
        val narrativeText = QUOTED_DIALOGUE_REGEX.replace(cleanedText, "\n")
        val sentences = SENTENCE_SPLIT_REGEX.split(narrativeText)
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 3 && !BROKEN_QUOTE_REGEX.containsMatchIn(it) }
            .toList()

        val now = System.currentTimeMillis()
        val bySlot = LinkedHashMap<String, ContinuityEntry>()
        val chapterInjuryBySubject = LinkedHashMap<String, MutableList<String>>()
        var lastMentionedCharacter: String? = null

        for (sentence in sentences) {
            val sentenceDirectChar = normalizedCharacters.firstOrNull { sentence.contains(it) }
            val sentenceLeadingPronoun = LEADING_THIRD_PERSON_REGEX.containsMatchIn(sentence)
            val sentenceCharacter = when {
                sentenceDirectChar != null -> {
                    lastMentionedCharacter = sentenceDirectChar
                    sentenceDirectChar
                }
                sentenceLeadingPronoun && lastMentionedCharacter != null -> lastMentionedCharacter
                else -> null
            }

            val clauses = CLAUSE_SPLIT_REGEX.split(sentence)
                .asSequence()
                .map { it.trim() }
                .filter { it.length >= 2 }
                .toList()

            val locationClauses = mutableListOf<String>()
            val weatherClauses = mutableListOf<String>()

            for (clause in clauses) {
                val clauseDirectChar = normalizedCharacters.firstOrNull { clause.contains(it) }
                val isFirstPerson = clauseDirectChar == null && FIRST_PERSON_CLAUSE_REGEX.containsMatchIn(clause)
                val resolvedCharacter = when {
                    clauseDirectChar != null -> {
                        lastMentionedCharacter = clauseDirectChar
                        clauseDirectChar
                    }
                    isFirstPerson -> null
                    else -> sentenceCharacter
                }
                val excerpt = clause.take(MAX_EXTRACTED_DESCRIPTION_LEN)

                if (resolvedCharacter != null &&
                    COSTUME_RULE_REGEX.containsMatchIn(clause) &&
                    !COSTUME_IDIOM_EXCLUDE_REGEX.containsMatchIn(clause)
                ) {
                    putCandidateForSlot(
                        bySlot = bySlot,
                        projectId = projectId,
                        episodeIndex = episodeIndex,
                        category = ContinuityCategory.COSTUME,
                        subjectName = resolvedCharacter,
                        description = excerpt,
                        updatedAtMs = now
                    )
                }

                if (resolvedCharacter != null && INJURY_RULE_REGEX.containsMatchIn(clause)) {
                    chapterInjuryBySubject.getOrPut(resolvedCharacter) { mutableListOf() }.add(excerpt)
                }

                // 体表汗液/潮红/发丝凌乱归入身体妆面状态槽（INJURY_MAKEUP），不占用 COSTUME 服装槽；可多子句累积合并。
                if (resolvedCharacter != null && BODY_SURFACE_STATE_REGEX.containsMatchIn(clause) &&
                    !BODY_SURFACE_EXCLUDE_REGEX.containsMatchIn(clause)
                ) {
                    chapterInjuryBySubject.getOrPut(resolvedCharacter) { mutableListOf() }.add(excerpt)
                }

                val propMatch = if (resolvedCharacter != null) PROP_RULE_REGEX.find(clause) else null
                if (resolvedCharacter != null && propMatch != null) {
                    val propNoun = propMatch.groupValues.getOrNull(1)?.trim().orEmpty().lowercase()
                    putCandidateForSlot(
                        bySlot = bySlot,
                        projectId = projectId,
                        episodeIndex = episodeIndex,
                        category = ContinuityCategory.PROP,
                        subjectName = resolvedCharacter,
                        description = excerpt,
                        updatedAtMs = now,
                        slotSuffix = propNoun.ifEmpty { excerpt.lowercase() }
                    )
                }

                if (WEATHER_TIME_RULE_REGEX.containsMatchIn(clause)) {
                    weatherClauses += excerpt
                }

                if (LOCATION_STATE_RULE_REGEX.containsMatchIn(clause)) {
                    locationClauses += excerpt
                }
            }

            if (weatherClauses.isNotEmpty()) {
                putCandidateForSlot(
                    bySlot = bySlot,
                    projectId = projectId,
                    episodeIndex = episodeIndex,
                    category = ContinuityCategory.WEATHER_TIME,
                    subjectName = SUBJECT_GLOBAL,
                    description = weatherClauses.distinct().joinToString("，").take(MAX_EXTRACTED_DESCRIPTION_LEN),
                    updatedAtMs = now
                )
            }
            if (locationClauses.isNotEmpty()) {
                putCandidateForSlot(
                    bySlot = bySlot,
                    projectId = projectId,
                    episodeIndex = episodeIndex,
                    category = ContinuityCategory.LOCATION_STATE,
                    subjectName = SUBJECT_SCENE,
                    description = locationClauses.distinct().joinToString("，").take(MAX_EXTRACTED_DESCRIPTION_LEN),
                    updatedAtMs = now
                )
            }
        }

        for ((subject, parts) in chapterInjuryBySubject) {
            putCandidateForSlot(
                bySlot = bySlot,
                projectId = projectId,
                episodeIndex = episodeIndex,
                category = ContinuityCategory.INJURY_MAKEUP,
                subjectName = subject,
                description = parts.distinct().joinToString("，").take(MAX_EXTRACTED_DESCRIPTION_LEN),
                updatedAtMs = now
            )
        }

        return bySlot.values.take(MAX_AUTO_EXTRACTED_PER_EPISODE)
    }

    private fun ContinuityCategory.isEphemeralAutoScope(): Boolean =
        this == ContinuityCategory.WEATHER_TIME ||
            this == ContinuityCategory.LOCATION_STATE ||
            this == ContinuityCategory.PROP

    private fun putCandidateForSlot(
        bySlot: LinkedHashMap<String, ContinuityEntry>,
        projectId: String,
        episodeIndex: Int,
        category: ContinuityCategory,
        subjectName: String,
        description: String,
        updatedAtMs: Long,
        slotSuffix: String = ""
    ) {
        val slotKey = "${category.name}|${subjectName.lowercase()}" +
            if (category == ContinuityCategory.PROP) "|${slotSuffix.ifEmpty { description.trim().lowercase() }}" else ""
        val endEpisode = if (category.isEphemeralAutoScope()) episodeIndex else null
        val mergedDescription = if (category == ContinuityCategory.COSTUME) {
            mergeCostumeCandidateDescription(bySlot[slotKey]?.description, description)
        } else {
            description
        }
        bySlot[slotKey] = ContinuityEntry(
            id = UUID.randomUUID().toString(),
            projectId = projectId.trim(),
            category = category,
            subjectName = subjectName,
            description = mergedDescription,
            startEpisodeIndex = episodeIndex,
            endEpisodeIndex = endEpisode,
            isActive = true,
            updatedAtMs = updatedAtMs,
            origin = ContinuityOrigin.AUTO
        )
    }

    /**
     * COSTUME 单槽保护基础服装锚点：当新候选只是「衣衫凌乱/湿透/破损」等状态词而无服装名词时，
     * 与前序已识别的服装合并为「基础衣物（状态修饰）」，避免把黑色风衣覆盖成裸的「衣服湿透」。
     */
    private fun mergeCostumeCandidateDescription(existingDesc: String?, newDesc: String): String {
        val cleanNew = newDesc.trim()
        val newIsStockingDamage = STOCKING_DAMAGE_REGEX.containsMatchIn(cleanNew)
        if (existingDesc.isNullOrBlank() ||
            (GARMENT_NOUN_EXTRACT_REGEX.containsMatchIn(cleanNew) && !newIsStockingDamage)
        ) {
            return cleanNew
        }
        val cleanExisting = existingDesc.trim()
        if (!GARMENT_NOUN_EXTRACT_REGEX.containsMatchIn(cleanExisting)) return cleanNew
        val modifierCue = COSTUME_MODIFIER_CUE_REGEX.find(cleanNew)?.value ?: cleanNew.take(18)
        val basePart = cleanExisting.substringBefore('（').trim().ifEmpty { cleanExisting }
        val existingMod = cleanExisting.substringAfter('（', "").substringBefore('）').trim()
        val mergedMod = if (existingMod.isNotEmpty() && !existingMod.contains(modifierCue)) {
            "$existingMod，$modifierCue"
        } else {
            existingMod.ifEmpty { modifierCue }
        }
        return "${basePart}（${mergedMod.take(28)}）".take(MAX_EXTRACTED_DESCRIPTION_LEN)
    }

    private fun storeFileFor(projectId: String): File =
        File(baseDir, "$FILE_PREFIX${toSafeProjectId(projectId)}$FILE_SUFFIX")

    private fun legacyCandidateFilesFor(projectId: String): List<File> {
        if (baseDir.name != DEFAULT_SUBDIR && baseDir.name != LEGACY_STATE_SUBDIR) {
            return emptyList()
        }
        val parent = baseDir.parentFile ?: return emptyList()
        val fileName = "$FILE_PREFIX${toSafeProjectId(projectId)}$FILE_SUFFIX"
        val candidates = mutableListOf<File>()
        if (baseDir.name == DEFAULT_SUBDIR) {
            candidates += File(File(parent, LEGACY_STATE_SUBDIR), fileName)
        }
        candidates += File(parent, fileName)
        return candidates.distinctBy { file -> runCatching { file.canonicalPath }.getOrElse { file.absolutePath } }
    }

    private fun deleteLegacyFilesQuietly(projectId: String) {
        for (legacyFile in legacyCandidateFilesFor(projectId)) {
            try {
                if (legacyFile.exists() && legacyFile.isFile) {
                    legacyFile.delete()
                }
                val legacyTmp = File(legacyFile.parentFile ?: File("."), "${legacyFile.name}.tmp")
                if (legacyTmp.exists() && legacyTmp.isFile) {
                    legacyTmp.delete()
                }
            } catch (_: Exception) {
                // ignore cleanup failure
            }
        }
    }

    private fun quarantineCorruptFileQuietly(file: File) {
        if (!file.exists() || !file.isFile) return
        val quarantineTarget = File(
            file.parentFile ?: File("."),
            "${file.name}.corrupt.${System.currentTimeMillis()}"
        )
        try {
            try {
                Files.move(
                    file.toPath(),
                    quarantineTarget.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    file.toPath(),
                    quarantineTarget.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (_: Exception) {
            runCatching { file.renameTo(quarantineTarget) }
        }
    }

    private fun readEntriesLocked(file: File, fallbackProjectId: String): List<ContinuityEntry> {
        val cacheKey = file.absolutePath
        if (!file.exists() || !file.isFile) {
            val legacyFile = legacyCandidateFilesFor(fallbackProjectId)
                .firstOrNull { it.exists() && it.isFile }
            if (legacyFile != null) {
                val raw = try {
                    legacyFile.readText(Charsets.UTF_8)
                } catch (_: Exception) {
                    memoryCache.remove(cacheKey)
                    return emptyList()
                }
                val migrated = parseEntriesJsonOrNull(raw, fallbackProjectId)
                if (migrated == null) {
                    // Never overwrite canonical store with empty list or delete corrupt legacy data; quarantine instead
                    quarantineCorruptFileQuietly(legacyFile)
                    memoryCache.remove(cacheKey)
                    return emptyList()
                }
                val sorted = sortEntries(migrated)
                try {
                    writeEntriesAtomicallyLocked(file, fallbackProjectId, sorted)
                    deleteLegacyFilesQuietly(fallbackProjectId)
                } catch (_: Exception) {
                    // Migration write failure falls back to returning parsed entries without deleting legacy file
                }
                return sorted
            }
            memoryCache.remove(cacheKey)
            return emptyList()
        }
        val currentLastModified = file.lastModified()
        val currentLength = file.length()
        val cached = memoryCache[cacheKey]
        if (cached != null &&
            cached.lastModified == currentLastModified &&
            cached.fileLength == currentLength
        ) {
            return cached.entries
        }
        val raw = try {
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return cached?.entries ?: emptyList()
        }
        val parsed = parseEntriesJsonOrNull(raw, fallbackProjectId)
        if (parsed == null) {
            // Quarantine corrupt file instead of silently overwriting with an empty list
            quarantineCorruptFileQuietly(file)
            memoryCache.remove(cacheKey)
            return emptyList()
        }
        val sorted = sortEntries(parsed)
        memoryCache[cacheKey] = CachedEntries(
            lastModified = currentLastModified,
            fileLength = currentLength,
            entries = sorted
        )
        return sorted
    }

    private fun writeEntriesAtomicallyLocked(
        targetFile: File,
        projectId: String,
        entries: List<ContinuityEntry>
    ) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(
            parent ?: File("."),
            "${targetFile.name}.${System.nanoTime()}.${UUID.randomUUID().toString().take(8)}.tmp"
        )
        val encodedBytes = encodePayloadJson(projectId, entries).toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encodedBytes)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                    // 某些虚拟文件系统不支持 fsync，忽略即可
                }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            val sorted = sortEntries(entries)
            memoryCache[targetFile.absolutePath] = CachedEntries(
                lastModified = targetFile.lastModified(),
                fileLength = targetFile.length(),
                entries = sorted
            )
        } catch (e: Exception) {
            try {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            } catch (_: Exception) {
                // ignore cleanup failure
            }
            throw e
        }
    }

    private fun sortEntries(entries: List<ContinuityEntry>): List<ContinuityEntry> =
        entries.sortedWith(
            compareBy<ContinuityEntry>(
                { it.startEpisodeIndex },
                { it.category.ordinal },
                { it.subjectName.lowercase() },
                { -it.updatedAtMs },
                { it.id }
            )
        )

    private fun matchesAnySubject(entrySubject: String, involvedSubjects: List<String>): Boolean {
        val normalizedEntry = entrySubject.trim()
        if (normalizedEntry.isEmpty()) return false
        return involvedSubjects.any { target ->
            normalizedEntry.equals(target, ignoreCase = true) ||
                normalizedEntry.contains(target, ignoreCase = true) ||
                target.contains(normalizedEntry, ignoreCase = true)
        }
    }

    private fun isUniversalSubject(subjectName: String): Boolean {
        val normalized = subjectName.trim()
        if (normalized.isEmpty()) return true
        return UNIVERSAL_SUBJECTS.any { it.equals(normalized, ignoreCase = true) }
    }

    private fun defaultSubjectFor(category: ContinuityCategory): String = when (category) {
        ContinuityCategory.WEATHER_TIME -> SUBJECT_GLOBAL
        ContinuityCategory.LOCATION_STATE -> SUBJECT_SCENE
        else -> SUBJECT_GLOBAL
    }

    private fun formatEpisodeRange(start: Int, end: Int?): String = when {
        end == null -> "Ep.$start+"
        end == start -> "Ep.$start"
        else -> "Ep.$start-$end"
    }

    companion object {
        const val DEFAULT_SUBDIR = "continuity_ledger"
        private const val LEGACY_STATE_SUBDIR = "continuity_state"
        private val sharedInstances = ConcurrentHashMap<String, ContinuityStateStore>()

        fun shared(baseDir: File): ContinuityStateStore {
            val canonicalKey = runCatching { baseDir.canonicalPath }.getOrElse { baseDir.absolutePath }
            return sharedInstances.computeIfAbsent(canonicalKey) {
                ContinuityStateStore(baseDir)
            }
        }

        fun shared(context: Context): ContinuityStateStore =
            shared(File(context.filesDir, DEFAULT_SUBDIR))
        const val SEVERITY_ERROR = "ERROR"
        const val SEVERITY_WARNING = "WARNING"

        private const val SCHEMA_VERSION = 1
        private const val FILE_PREFIX = "continuity_"
        private const val FILE_SUFFIX = ".json"
        private const val SUBJECT_GLOBAL = "全局"
        private const val SUBJECT_SCENE = "当前场景"
        private const val MAX_EXTRACTED_DESCRIPTION_LEN = 72
        private const val MAX_AUTO_EXTRACTED_PER_EPISODE = 12
        private const val MAX_PROMPT_DIRECTIVE_ENTRIES = 20

        private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_-]")
        private val QUOTED_DIALOGUE_REGEX = Regex("""[“「『"][^”」』"]*[”」』"]""")
        private val BROKEN_QUOTE_REGEX = Regex("""[“”「」『』]""")
        private val SENTENCE_SPLIT_REGEX = Regex("[。！？!?\n；;]+")
        private val CLAUSE_SPLIT_REGEX = Regex("[，,]+")
        private val FIRST_PERSON_CLAUSE_REGEX = Regex("""^我(?!们)""")
        private val LEADING_THIRD_PERSON_REGEX = Regex("""^(?:他|她)(?!们)""")

        private const val GARMENT_NOUNS =
            "风衣|西装|西服|礼服|长袍|战甲|铠甲|校服|白裙|黑裙|红裙|长裙|短裙|裙子|连衣裙|雨衣|外套|斗篷|大衣|夹克|衬衫|卫衣|毛衣|制服|睡衣|道袍|汉服|旗袍|婚纱|婚服|工装|丝袜|裤袜|睡裙|衬裙|吊带裙"
        private const val PROP_NOUNS =
            "长剑|短刀|匕首|宝剑|佩剑|飞刀|长枪|手枪|步枪|弩箭|玉佩|戒指|婚戒|项链|手链|耳环|发簪|发钗|信封|密信|钥匙|U盘|文件袋|档案袋|黑伞|雨伞|手电筒|怀表|折扇|罗盘|令牌|印章|合同|证件|护照|手提箱|行李箱|背包|拐杖|轮椅|眼镜|墨镜|面具|护身符|平安符|锦囊|木匣|铁盒|药瓶|酒壶|古籍|相框|照片"

        private val COSTUME_RULE_REGEX = Regex(
            "(?:换上|换了|穿上|披上|身穿|身着|穿着|脱下)[^。！？；，、]{0,10}(?:$GARMENT_NOUNS)|" +
                "衣衫破损|衣服湿透|浑身湿透|衣衫湿透|衣物湿透|衣衫凌乱|衣衫不整|衣襟敞开|领口敞开|衣摆撕裂|裙摆破损|丝袜破损|丝袜勾丝|裤袜破损|裤袜勾丝|染血的衣|带血的衣"
        )
        private val COSTUME_IDIOM_EXCLUDE_REGEX = Regex(
            "鸡皮疙瘩|一身轻松|一身毛病"
        )
        private val GARMENT_NOUN_EXTRACT_REGEX = Regex("(?:$GARMENT_NOUNS)")
        private val STOCKING_DAMAGE_REGEX = Regex("(?:丝袜|裤袜)(?:破损|勾丝|撕裂|破洞|扯破)")
        private val COSTUME_MODIFIER_CUE_REGEX = Regex(
            "衣衫湿透|衣物湿透|衣服湿透|浑身湿透|湿透|衣衫凌乱|衣衫不整|衣襟敞开|领口敞开|衣摆撕裂|裙摆破损|衣衫破损|" +
                "丝袜破损|丝袜勾丝|裤袜破损|裤袜勾丝|破损|勾丝"
        )
        private val INJURY_RULE_REGEX = Regex(
            "(受伤|负伤|流血|鲜血|渗血|血迹|擦伤|割伤|划伤|刺伤|骨折|脱臼|包扎|绷带|纱布|创可贴|淤青|青紫|伤疤|疤痕|脸色苍白|中毒|泪痕|哭红|鼻青脸肿|嘴角出血)"
        )
        private val BODY_SURFACE_STATE_REGEX = Regex(
            "一身冷汗|一身热汗|一身汗|香汗淋漓|香汗|汗湿|薄汗|微汗|汗流浃背|大汗淋漓|额角渗汗|鬓角汗珠|" +
                "潮红未退|红潮未退|潮红|绯红|红晕未退|耳尖泛红|发丝凌乱|头发凌乱|乱发披散|碎发凌乱|鬓发凌乱"
        )
        private val BODY_SURFACE_EXCLUDE_REGEX = Regex("鸡皮疙瘩")
        private val PROP_RULE_REGEX = Regex(
            "(?:手持|紧握着|紧握|握着|握紧|拿着|取出(?!来)|掏出|拔出|戴上|戴着|佩戴|拎着|抱着|背着|揣着|藏着|带着|挂着|系着|撑着|打着|提着|拖着|推着|别着)[^。！？；，、]{0,10}($PROP_NOUNS)"
        )
        private val WEATHER_TIME_RULE_REGEX = Regex(
            "(暴雨|大雨|倾盆大雨|细雨|小雨|雨夜|雷雨|电闪雷鸣|大雪|暴雪|风雪|浓雾|大雾|烈日|晴空|夕阳|黄昏|傍晚|黎明|清晨|深夜|午夜|黑夜|月光如水|天色阴沉)"
        )
        private val LOCATION_STATE_RULE_REGEX = Regex(
            "(起火|大火|燃烧|火光冲天|废墟|坍塌|倒塌|玻璃碎|碎裂|停电|断电|漆黑一片|积水|封锁|警戒线|一片狼藉|翻倒|爆炸)"
        )

        private val UNIVERSAL_SUBJECTS = setOf(
            "全局", "全员", "通用", "全部", "当前场景", "ALL", "GLOBAL", "SCENE", "GENERAL"
        )

        fun toSafeProjectId(projectId: String): String {
            val trimmed = projectId.trim()
            if (trimmed.isEmpty()) return "unknown"
            val sanitized = SAFE_ID_REGEX.replace(trimmed, "_").take(64)
            return if (sanitized == trimmed) {
                sanitized
            } else {
                val suffix = trimmed.hashCode().toUInt().toString(16)
                "${sanitized.ifEmpty { "proj" }}_$suffix"
            }
        }

        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }

        fun encodePayloadJson(projectId: String, entries: List<ContinuityEntry>): String {
            val root = buildJsonObject {
                put("version", SCHEMA_VERSION)
                put("projectId", projectId)
                put(
                    "entries",
                    buildJsonArray {
                        for (entry in entries) {
                            add(
                                buildJsonObject {
                                    put("id", entry.id)
                                    put("projectId", entry.projectId)
                                    put("category", entry.category.name)
                                    put("subjectName", entry.subjectName)
                                    put("description", entry.description)
                                    put("startEpisodeIndex", entry.startEpisodeIndex)
                                    if (entry.endEpisodeIndex != null) {
                                        put("endEpisodeIndex", entry.endEpisodeIndex)
                                    } else {
                                        put("endEpisodeIndex", JsonNull)
                                    }
                                    put("isActive", entry.isActive)
                                    put("origin", entry.origin.name)
                                    put("updatedAtMs", entry.updatedAtMs)
                                }
                            )
                        }
                    }
                )
            }
            return prettyJson.encodeToString(JsonObject.serializer(), root)
        }

        /** Portable imports must not silently skip malformed entries or change their owner. */
        internal fun parseArchiveEntries(json: String, projectId: String): List<ContinuityEntry> {
            val root = prettyJson.parseToJsonElement(json)
            val items = when (root) {
                is JsonArray -> root
                is JsonObject -> {
                    val owner = root["projectId"]?.jsonPrimitive?.contentOrNull
                    require(owner.isNullOrBlank() || owner == projectId) { "连续性台账不属于导入项目" }
                    root["entries"] as? JsonArray ?: error("连续性台账缺少记录列表")
                }
                else -> error("连续性台账格式无效")
            }
            require(items.all { item ->
                val description = (item as? JsonObject)?.get("description") as? JsonPrimitive
                description != null && description.isString && description.content.isNotBlank()
            }) { "连续性台账存在无效记录" }
            val parsed = requireNotNull(parseEntriesJsonOrNull(json, projectId)) { "连续性台账无法解码" }
            require(parsed.size == items.size && parsed.all { it.projectId == projectId } &&
                parsed.distinctBy { it.id }.size == parsed.size) { "连续性记录归属异常或编号重复" }
            return parsed
        }

        fun parseEntriesJsonOrNull(json: String, fallbackProjectId: String): List<ContinuityEntry>? {
            val trimmed = json.trim()
            if (trimmed.isEmpty()) return null
            return try {
                val element = prettyJson.parseToJsonElement(trimmed)
                val array: JsonArray = when (element) {
                    is JsonArray -> element
                    is JsonObject -> element["entries"]?.jsonArray ?: return null
                    else -> return null
                }
                val result = mutableListOf<ContinuityEntry>()
                for (item in array) {
                    val obj = item as? JsonObject ?: continue
                    val description = obj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (description.isEmpty()) continue
                    val category = ContinuityCategory.fromName(
                        obj["category"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                    val endElem = obj["endEpisodeIndex"]
                    val endEpisodeIndex = if (endElem != null && endElem !is JsonNull) {
                        endElem.jsonPrimitive.intOrNull
                    } else {
                        null
                    }
                    result += ContinuityEntry(
                        id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            .ifEmpty { UUID.randomUUID().toString() },
                        projectId = obj["projectId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            .ifEmpty { fallbackProjectId },
                        category = category,
                        subjectName = obj["subjectName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                        description = description,
                        startEpisodeIndex = obj["startEpisodeIndex"]?.jsonPrimitive?.intOrNull ?: 1,
                        endEpisodeIndex = endEpisodeIndex,
                        isActive = obj["isActive"]?.jsonPrimitive?.booleanOrNull
                            ?: obj["active"]?.jsonPrimitive?.booleanOrNull ?: true,
                        updatedAtMs = obj["updatedAtMs"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis(),
                        origin = ContinuityOrigin.entries.firstOrNull { it.name == obj["origin"]?.jsonPrimitive?.contentOrNull }
                            ?: ContinuityOrigin.LEGACY
                    )
                }
                result
            } catch (_: Exception) {
                null
            }
        }
    }
}
