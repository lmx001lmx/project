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
    val updatedAtMs: Long = System.currentTimeMillis()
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

    /**
     * 幂等写入自动抽取的连续性候选：
     * - 同主体同类别在同章内覆盖更新而非堆叠；
     * - 跨章出现新状态时，自动将前序开放区间（endEpisodeIndex == null）截断至 episodeIndex - 1，
     *   避免自动抽取造成跨章无限累积与冲突爆炸。
     * 返回实际新增或更新的条目数。
     */
    fun upsertAutoExtractedEntries(
        projectId: String,
        episodeIndex: Int,
        candidates: List<ContinuityEntry>
    ): Int = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        if (normalizedProjectId.isEmpty() || episodeIndex <= 0 || candidates.isEmpty()) {
            return@synchronized 0
        }
        val file = storeFileFor(normalizedProjectId)
        val existing = readEntriesLocked(file, normalizedProjectId).toMutableList()
        val now = System.currentTimeMillis()
        var appliedCount = 0

        val uniqueBySlot = LinkedHashMap<Pair<ContinuityCategory, String>, ContinuityEntry>()
        for (candidate in candidates) {
            val desc = candidate.description.trim()
            if (desc.isEmpty()) continue
            val subject = candidate.subjectName.trim().ifEmpty { defaultSubjectFor(candidate.category) }
            val slotKey = candidate.category to subject.lowercase()
            uniqueBySlot[slotKey] = candidate.copy(
                projectId = normalizedProjectId,
                subjectName = subject,
                description = desc,
                startEpisodeIndex = episodeIndex,
                endEpisodeIndex = if (candidate.category.isEphemeralAutoScope()) episodeIndex else candidate.endEpisodeIndex,
                isActive = true,
                updatedAtMs = if (candidate.updatedAtMs > 0L) candidate.updatedAtMs else now
            )
        }
        if (uniqueBySlot.isEmpty()) return@synchronized 0

        for ((slotKey, candidate) in uniqueBySlot) {
            val (category, subjectLower) = slotKey
            val descLower = candidate.description.lowercase()
            val alreadyCovered = existing.any { item ->
                item.isActive &&
                    item.category == category &&
                    item.subjectName.trim().lowercase() == subjectLower &&
                    item.description.trim().lowercase() == descLower &&
                    item.startEpisodeIndex <= episodeIndex &&
                    (item.endEpisodeIndex == null || episodeIndex <= item.endEpisodeIndex)
            }
            if (alreadyCovered) continue

            // Close prior open-ended active states for the same (category, subject) so they hand off cleanly.
            for (i in existing.indices) {
                val item = existing[i]
                if (!item.isActive) continue
                if (item.category != category || item.subjectName.trim().lowercase() != subjectLower) continue
                if (item.startEpisodeIndex < episodeIndex && item.endEpisodeIndex == null) {
                    existing[i] = item.copy(
                        endEpisodeIndex = episodeIndex - 1,
                        updatedAtMs = now
                    )
                }
            }

            // Replace any active entry starting in the exact same episode for this slot.
            val sameEpisodeIdx = existing.indexOfFirst { item ->
                item.isActive &&
                    item.category == category &&
                    item.subjectName.trim().lowercase() == subjectLower &&
                    item.startEpisodeIndex == episodeIndex
            }
            if (sameEpisodeIdx >= 0) {
                val prev = existing[sameEpisodeIdx]
                existing[sameEpisodeIdx] = candidate.copy(id = prev.id)
            } else {
                val normalizedId = candidate.id.trim().ifEmpty { UUID.randomUUID().toString() }
                existing += candidate.copy(id = normalizedId)
            }
            appliedCount++
        }

        if (appliedCount > 0) {
            val sorted = sortEntries(existing)
            writeEntriesAtomicallyLocked(file, normalizedProjectId, sorted)
            deleteLegacyFilesQuietly(normalizedProjectId)
        }
        appliedCount
    }

    /**
     * 清理历史冗余与冲突的连续性条目：
     * - 合并同章同主体同类别的重复条目（保留最新一条）；
     * - 将天气时间、场景状态等瞬时类别的开放区间收口为单章生效；
     * - 将持久类别（服装/伤妆/道具/年龄）中连续出现的开放区间自动衔接到下一状态起始章之前。
     * 返回被清理或收口修正的条目数。
     */
    fun compactRedundantEntries(projectId: String): Int = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        if (normalizedProjectId.isEmpty()) return@synchronized 0
        val file = storeFileFor(normalizedProjectId)
        val existing = readEntriesLocked(file, normalizedProjectId)
        if (existing.isEmpty()) return@synchronized 0

        val now = System.currentTimeMillis()
        val preserved = mutableListOf<ContinuityEntry>()
        val validActive = mutableListOf<ContinuityEntry>()
        for (entry in existing) {
            val isValidRange = entry.startEpisodeIndex > 0 &&
                (entry.endEpisodeIndex == null || entry.startEpisodeIndex <= entry.endEpisodeIndex)
            if (entry.isActive && isValidRange) {
                validActive += entry
            } else {
                preserved += entry
            }
        }

        var removedCount = 0
        var adjustedCount = 0
        val compacted = mutableListOf<ContinuityEntry>()

        val grouped = validActive.groupBy { it.category to it.subjectName.trim().lowercase() }
        for ((key, group) in grouped) {
            val (category, _) = key
            // 1. Within the same startEpisodeIndex, keep only the latest entry.
            val byStartEpisode = group
                .groupBy { it.startEpisodeIndex }
                .toSortedMap()
            val perEpisode = mutableListOf<ContinuityEntry>()
            for ((_, epEntries) in byStartEpisode) {
                val winner = epEntries.maxBy { it.updatedAtMs }
                removedCount += (epEntries.size - 1)
                perEpisode += winner
            }

            // 2. Deduplicate consecutive identical descriptions across episodes.
            val deduped = mutableListOf<ContinuityEntry>()
            for (entry in perEpisode) {
                val prev = deduped.lastOrNull()
                if (prev != null &&
                    prev.description.trim().equals(entry.description.trim(), ignoreCase = true) &&
                    (prev.endEpisodeIndex == null || prev.endEpisodeIndex >= entry.startEpisodeIndex - 1)
                ) {
                    val mergedEnd = when {
                        prev.endEpisodeIndex == null || entry.endEpisodeIndex == null -> null
                        else -> maxOf(prev.endEpisodeIndex, entry.endEpisodeIndex)
                    }
                    if (mergedEnd != prev.endEpisodeIndex) {
                        deduped[deduped.lastIndex] = prev.copy(endEpisodeIndex = mergedEnd, updatedAtMs = now)
                        adjustedCount++
                    }
                    removedCount++
                } else {
                    deduped += entry
                }
            }

            // 3. Bound ephemeral open-ended entries and chain persistent open-ended entries.
            for (idx in deduped.indices) {
                var current = deduped[idx]
                if (category.isEphemeralAutoScope() && current.endEpisodeIndex == null) {
                    current = current.copy(endEpisodeIndex = current.startEpisodeIndex, updatedAtMs = now)
                    adjustedCount++
                } else if (idx + 1 < deduped.size) {
                    val nextStart = deduped[idx + 1].startEpisodeIndex
                    if (current.endEpisodeIndex == null && nextStart > current.startEpisodeIndex) {
                        current = current.copy(endEpisodeIndex = nextStart - 1, updatedAtMs = now)
                        adjustedCount++
                    }
                }
                compacted += current
            }
        }

        val totalChanges = removedCount + adjustedCount
        if (totalChanges > 0) {
            val sorted = sortEntries(preserved + compacted)
            writeEntriesAtomicallyLocked(file, normalizedProjectId, sorted)
            deleteLegacyFilesQuietly(normalizedProjectId)
        }
        totalChanges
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
            val entries = sortEntries(existing.map { if (it.id == normalizedEntryId) updated else it })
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
            compareByDescending<ContinuityEntry> { it.startEpisodeIndex }
                .thenByDescending { it.updatedAtMs }
                .thenBy { it.category.ordinal }
                .thenBy { it.subjectName.lowercase() }
                .thenBy { it.id }
        )
        val seenSlots = HashSet<Pair<ContinuityCategory, String>>()
        val selected = mutableListOf<ContinuityEntry>()
        val limit = maxEntries.coerceAtLeast(1)
        for (entry in prioritizedEntries) {
            val subject = entry.subjectName.trim().ifEmpty { defaultSubjectFor(entry.category) }
            val slot = entry.category to subject.lowercase()
            if (seenSlots.add(slot)) {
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
                entry.startEpisodeIndex <= epIndex &&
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

        val sentences = SENTENCE_SPLIT_REGEX.split(cleanedText)
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 3 }
            .toList()

        val now = System.currentTimeMillis()
        val bySlot = LinkedHashMap<String, ContinuityEntry>()
        var lastMentionedCharacter: String? = null

        for (sentence in sentences) {
            val directCharacter = normalizedCharacters.firstOrNull { sentence.contains(it) }
            val resolvedCharacter = when {
                directCharacter != null -> {
                    lastMentionedCharacter = directCharacter
                    directCharacter
                }
                PRONOUN_REGEX.containsMatchIn(sentence) && lastMentionedCharacter != null -> lastMentionedCharacter
                else -> null
            }

            val excerpt = sentence.take(MAX_EXTRACTED_DESCRIPTION_LEN)

            if (COSTUME_RULE_REGEX.containsMatchIn(sentence)) {
                val subject = resolvedCharacter ?: SUBJECT_GLOBAL
                putCandidateForSlot(
                    bySlot = bySlot,
                    projectId = projectId,
                    episodeIndex = episodeIndex,
                    category = ContinuityCategory.COSTUME,
                    subjectName = subject,
                    description = excerpt,
                    updatedAtMs = now
                )
            }

            if (INJURY_RULE_REGEX.containsMatchIn(sentence)) {
                val subject = resolvedCharacter ?: SUBJECT_GLOBAL
                putCandidateForSlot(
                    bySlot = bySlot,
                    projectId = projectId,
                    episodeIndex = episodeIndex,
                    category = ContinuityCategory.INJURY_MAKEUP,
                    subjectName = subject,
                    description = excerpt,
                    updatedAtMs = now
                )
            }

            if (PROP_RULE_REGEX.containsMatchIn(sentence)) {
                val subject = resolvedCharacter ?: SUBJECT_GLOBAL
                putCandidateForSlot(
                    bySlot = bySlot,
                    projectId = projectId,
                    episodeIndex = episodeIndex,
                    category = ContinuityCategory.PROP,
                    subjectName = subject,
                    description = excerpt,
                    updatedAtMs = now
                )
            }

            if (WEATHER_TIME_RULE_REGEX.containsMatchIn(sentence)) {
                putCandidateForSlot(
                    bySlot = bySlot,
                    projectId = projectId,
                    episodeIndex = episodeIndex,
                    category = ContinuityCategory.WEATHER_TIME,
                    subjectName = SUBJECT_GLOBAL,
                    description = excerpt,
                    updatedAtMs = now
                )
            }

            if (LOCATION_STATE_RULE_REGEX.containsMatchIn(sentence)) {
                putCandidateForSlot(
                    bySlot = bySlot,
                    projectId = projectId,
                    episodeIndex = episodeIndex,
                    category = ContinuityCategory.LOCATION_STATE,
                    subjectName = SUBJECT_SCENE,
                    description = excerpt,
                    updatedAtMs = now
                )
            }
        }

        return bySlot.values.take(MAX_AUTO_EXTRACTED_PER_EPISODE)
    }

    private fun ContinuityCategory.isEphemeralAutoScope(): Boolean =
        this == ContinuityCategory.WEATHER_TIME || this == ContinuityCategory.LOCATION_STATE

    private fun putCandidateForSlot(
        bySlot: LinkedHashMap<String, ContinuityEntry>,
        projectId: String,
        episodeIndex: Int,
        category: ContinuityCategory,
        subjectName: String,
        description: String,
        updatedAtMs: Long
    ) {
        val slotKey = "${category.name}|${subjectName.lowercase()}"
        val endEpisode = if (category.isEphemeralAutoScope()) episodeIndex else null
        bySlot[slotKey] = ContinuityEntry(
            id = UUID.randomUUID().toString(),
            projectId = projectId.trim(),
            category = category,
            subjectName = subjectName,
            description = description,
            startEpisodeIndex = episodeIndex,
            endEpisodeIndex = endEpisode,
            isActive = true,
            updatedAtMs = updatedAtMs
        )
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
        private val SENTENCE_SPLIT_REGEX = Regex("[。！？!?\n；;]+")
        private val PRONOUN_REGEX = Regex("(他|她|其|自己|本人)")

        private val COSTUME_RULE_REGEX = Regex(
            "(换上|换了|穿上|披上|身穿|身着|一身|脱下|衣衫破损|衣服湿透|染血的衣|西装|风衣|礼服|长袍|战甲|铠甲|校服|白裙|黑衣|雨衣|外套|斗篷)"
        )
        private val INJURY_RULE_REGEX = Regex(
            "(受伤|负伤|流血|鲜血|渗血|血迹|擦伤|割伤|划伤|刺伤|骨折|脱臼|包扎|绷带|纱布|创可贴|淤青|青紫|伤疤|疤痕|脸色苍白|中毒|泪痕|哭红)"
        )
        private val PROP_RULE_REGEX = Regex(
            "(手持|握着|握紧|拿着|取出|掏出|拔出|戴上|佩戴|拎着|抱着|背着|揣着|长剑|短刀|匕首|手枪|玉佩|戒指|信封|钥匙|U盘|文件袋|黑伞|雨伞|手电筒|怀表)"
        )
        private val WEATHER_TIME_RULE_REGEX = Regex(
            "(暴雨|大雨|倾盆大雨|细雨|小雨|雨夜|雷雨|电闪雷鸣|大雪|暴雪|风雪|浓雾|大雾|烈日|晴空|夕阳|黄昏|傍晚|黎明|清晨|深夜|午夜|黑夜|月光如水|阴沉)"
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
                        updatedAtMs = obj["updatedAtMs"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                    )
                }
                result
            } catch (_: Exception) {
                null
            }
        }
    }
}
