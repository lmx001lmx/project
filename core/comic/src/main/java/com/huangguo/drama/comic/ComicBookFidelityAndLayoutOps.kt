package com.huangguo.drama.comic

import com.huangguo.drama.media.moveFileAtomically
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlin.concurrent.withLock

import com.huangguo.drama.comic.ComicBookStore.ComicSnapshotEntry
import com.huangguo.drama.comic.ComicBookStore.Task
import com.huangguo.drama.comic.ComicBookStore.Companion.activeBundleJournals
import com.huangguo.drama.comic.ComicBookStore.Companion.tasks
import com.huangguo.drama.comic.ComicBookStore.Companion.MAX_PANEL_CANDIDATES
import com.huangguo.drama.comic.ComicBookStore.Companion.MAX_SNAPSHOT_DEPTH
import com.huangguo.drama.comic.ComicBookStore.Companion.CHAPTER_FILE_NAME
import com.huangguo.drama.comic.ComicBookStore.Companion.MEDIA_DIR_NAME
import com.huangguo.drama.comic.ComicBookStore.Companion.EXPORTS_DIR_NAME
import com.huangguo.drama.comic.ComicBookStore.Companion.TRASH_DIR_NAME
import com.huangguo.drama.comic.ComicBookStore.Companion.FIDELITY_DIALOGUE_REGEX
import com.huangguo.drama.comic.ComicBookStore.Companion.FIDELITY_STRIP_REGEX
import com.huangguo.drama.comic.ComicBookStore.Companion.SAFE_SEGMENT_REGEX
import com.huangguo.drama.comic.ComicBookStore.Companion.REVISION_FILE_REGEX
import com.huangguo.drama.comic.ComicBookStore.Companion.CANDIDATE_FILE_REGEX

private data class FidelityExpectedDialogue(
    val dialogue: String,
    val speaker: String,
    val line: String
)

private data class FidelityRawNorm(
    val raw: String,
    val norm: String,
    val rawIndexAtNorm: List<Int>?,
    val fallbackOffset: Int
) {
    fun rawBoundary(offset: Int): Int {
        if (offset <= 0) return 0
        if (offset >= norm.length) return raw.length
        val map = rawIndexAtNorm
        if (map != null && offset < map.size) {
            return map[offset].coerceIn(1, (raw.length - 1).coerceAtLeast(1))
        }
        return (fallbackOffset + offset).coerceIn(1, (raw.length - 1).coerceAtLeast(1))
    }
}

private data class FidelitySlot(
    val panelId: String,
    val bubbleIndex: Int,
    val bubble: ComicSpeechBubble,
    val rawNorm: FidelityRawNorm
)

private class FidelityStream(
    val text: String,
    val speakers: List<String>,
    val panelIdsAt: List<String>,
    val slotStarts: IntArray,
    val slotEnds: IntArray,
    val slots: List<FidelitySlot>
)

private class FidelitySimulation(
    val matches: List<IntRange?>,
    val cursorBefore: List<Int>
)

private class FidelityWorkingBubble(
    val panelId: String,
    val bubble: ComicSpeechBubble,
    val origStart: Int?,
    val origEnd: Int?
)

/**
 * 将第 [panelId] 格一分为二（均分气泡到新格，并插入紧接在后的 PENDING 格），自动更新分格索引与页码。
 */
internal fun ComicBookStore.splitPanelImpl(
    projectId: String,
    chapterId: String,
    panelId: String,
    expectedChapter: ComicChapter? = null
): ComicChapter? = lock.withLock {
    val safePanelId = validateSegment(panelId, "panelId")
    val targetFile = chapterJsonFile(projectId, chapterId)
    val existing = readChapterLocked(targetFile) ?: return@withLock null
    check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
        "漫画分镜已变化，请刷新后再拆格"
    }
    val ordered = existing.panels.sortedBy { it.panelIndex }
    val targetIdx = ordered.indexOfFirst { it.id == safePanelId }
    if (targetIdx < 0) return@withLock null
    val target = ordered[targetIdx]

    val splitAt = (target.bubbles.size + 1) / 2
    val firstBubbles = target.bubbles.take(splitAt)
    val secondBubbles = target.bubbles.drop(splitAt)

    val secondId = "${safePanelId}_s${UUID.randomUUID().toString().replace("-", "").take(6)}"
    val sharedRange = target.sourceRange?.copy(matchedText = false)
    val firstUpdated = target.copy(bubbles = firstBubbles, renderedPath = "", sourceRange = sharedRange)
    val secondPanel = ComicPanel(
        id = secondId,
        sourceRange = sharedRange,
        panelIndex = target.panelIndex + 1,
        pageIndex = target.pageIndex,
        aspect = target.aspect,
        visualPrompt = target.visualPrompt,
        safeZoneHint = target.safeZoneHint,
        cameraAngle = target.cameraAngle,
        characterNames = target.characterNames,
        sceneName = target.sceneName,
        bubbles = secondBubbles.mapIndexed { idx, b -> b.copy(id = "${secondId}_b${idx + 1}") },
        status = ComicPanelStatus.PENDING,
        seed = target.seed
    )
    val rawPanels = ordered.toMutableList().apply {
        set(targetIdx, firstUpdated)
        add(targetIdx + 1, secondPanel)
    }
    val existingPages = existing.pages.sortedBy { it.pageIndex }
    val updatedPages: List<ComicPage> = if (existingPages.isEmpty()) {
        ComicScriptAdapter.autoAssignPages(rawPanels, existing.format)
    } else {
        val pagesMutable = existingPages.map { it.copy(renderedPagePath = "") }.toMutableList()
        val targetPageIdx = pagesMutable.indexOfFirst { safePanelId in it.panelIds }
        if (targetPageIdx < 0) {
            ComicScriptAdapter.autoAssignPages(rawPanels, existing.format)
        } else {
            val page = pagesMutable[targetPageIdx]
            val targetPos = page.panelIds.indexOf(safePanelId)
            if (existing.format == ComicFormat.WEBTOON_STRIP && page.panelIds.size == 1) {
                pagesMutable.add(
                    targetPageIdx + 1,
                    page.copy(panelIds = listOf(secondId), renderedPagePath = "")
                )
            } else {
                val ids = page.panelIds.toMutableList()
                ids.add(targetPos + 1, secondId)
                // Spill the last slot, never the newly inserted panel ahead of its neighbours.
                val capacity = page.layoutTemplate.panelCount
                pagesMutable[targetPageIdx] = page.copy(panelIds = ids.take(capacity), renderedPagePath = "")
                if (ids.size > capacity) pagesMutable.add(targetPageIdx + 1,
                    page.copy(panelIds = ids.drop(capacity), renderedPagePath = "", isDoubleSpread = false))
            }
            pagesMutable.mapIndexed { idx, p -> p.copy(pageIndex = idx) }
        }
    }
    val synced = syncPanelIndices(rawPanels, updatedPages)
    val updated = existing.copy(
        panels = synced,
        pages = updatedPages,
        updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
    )
    pushUndoAndWriteLocked(targetFile, existing, updated, "拆分第 ${targetIdx + 1} 格")
}

/**
 * 合并相邻两格（[firstPanelId] 与紧随其后的 [secondPanelId]），合并画面提示词与对白气泡并重排索引。
 */
internal fun ComicBookStore.mergeAdjacentPanelsImpl(
    projectId: String,
    chapterId: String,
    firstPanelId: String,
    secondPanelId: String,
    expectedChapter: ComicChapter? = null
): ComicChapter? = lock.withLock {
    val safeFirst = validateSegment(firstPanelId, "firstPanelId")
    val safeSecond = validateSegment(secondPanelId, "secondPanelId")
    require(safeFirst != safeSecond) { "不能合并同一分格" }
    val targetFile = chapterJsonFile(projectId, chapterId)
    val existing = readChapterLocked(targetFile) ?: return@withLock null
    check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
        "漫画分镜已变化，请刷新后再合并"
    }
    val ordered = existing.panels.sortedBy { it.panelIndex }
    val firstIdx = ordered.indexOfFirst { it.id == safeFirst }
    val secondIdx = ordered.indexOfFirst { it.id == safeSecond }
    if (firstIdx < 0 || secondIdx != firstIdx + 1) return@withLock null
    val first = ordered[firstIdx]
    val second = ordered[secondIdx]

    val combinedPrompt = listOf(first.visualPrompt.trim(), second.visualPrompt.trim())
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString("；")
    val combinedBubbles = (first.bubbles + second.bubbles).mapIndexed { idx, b ->
        b.copy(id = "${first.id}_m${idx + 1}")
    }
    val mergedHistory = (first.historyImagePaths + listOfNotNull(
        second.imagePath.takeIf { it.isNotBlank() }
    ) + second.historyImagePaths).distinct()

    val mergedPanel = first.copy(
        sourceRange = ComicSourceMap.mergeRanges(first.sourceRange, second.sourceRange),
        visualPrompt = combinedPrompt,
        characterNames = (first.characterNames + second.characterNames).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        bubbles = combinedBubbles,
        historyStyles = first.stylesForHistory(mergedHistory, second::styleForImage),
        historyImagePaths = mergedHistory,
        renderedPath = "",
        needsRedraw = first.needsRedraw || second.needsRedraw
    ).let { merged ->
        if (merged.visualPrompt != first.visualPrompt || merged.characterNames != first.characterNames) {
            merged.invalidateDrawing()
        } else merged
    }
    val rawPanels = ordered.toMutableList().apply {
        set(firstIdx, mergedPanel)
        removeAt(secondIdx)
    }
    val existingPages = existing.pages.sortedBy { it.pageIndex }
    val updatedPages: List<ComicPage> = if (existingPages.isEmpty()) {
        ComicScriptAdapter.autoAssignPages(rawPanels, existing.format)
    } else if (existingPages.none { safeFirst in it.panelIds }) {
        ComicScriptAdapter.autoAssignPages(rawPanels, existing.format)
    } else {
        existingPages
            .map { it.copy(renderedPagePath = "") }
            .mapNotNull { page ->
                if (safeSecond !in page.panelIds) page
                else {
                    val ids = page.panelIds.filterNot { it == safeSecond }
                    if (ids.isEmpty()) null else page.copy(panelIds = ids, renderedPagePath = "")
                }
            }
            .mapIndexed { idx, p -> p.copy(pageIndex = idx) }
    }
    val synced = syncPanelIndices(rawPanels, updatedPages)
    val updated = existing.copy(
        panels = synced,
        pages = updatedPages,
        updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
    )
    pushUndoAndWriteLocked(targetFile, existing, updated, "合并相邻分格")
}

private fun ComicBookStore.normalizeFidelityText(text: String): String =
    ComicDialogueRules.normalize(text)

private fun ComicBookStore.fidelityRawNorm(raw: String): FidelityRawNorm {
    val normalized = normalizeFidelityText(raw)
    if (normalized.isBlank()) {
        val trimmed = raw.trim()
        val offset = if (trimmed.isEmpty()) 0 else raw.indexOf(trimmed).coerceAtLeast(0)
        return FidelityRawNorm(raw, trimmed, null, offset)
    }
    val built = StringBuilder()
    val map = ArrayList<Int>(normalized.length)
    raw.forEachIndexed { rawIdx, ch ->
        val lower = ch.toString().lowercase(Locale.ROOT)
        for (c in lower) {
            if (FIDELITY_STRIP_REGEX.matches(c.toString())) continue
            built.append(c)
            map += rawIdx
        }
    }
    if (built.toString() == normalized) {
        return FidelityRawNorm(raw, normalized, map, 0)
    }
    return FidelityRawNorm(raw, normalized, null, raw.indexOf(normalized).coerceAtLeast(0))
}

private fun ComicBookStore.extractExpectedFidelity(sourceText: String): List<FidelityExpectedDialogue> =
    FIDELITY_DIALOGUE_REGEX.findAll(sourceText).mapNotNull { match ->
        val dialogue = match.groupValues[2].trim()
        if (dialogue.isEmpty()) return@mapNotNull null
        val end = match.range.first
        val prefix = sourceText.substring((end - 40).coerceAtLeast(0), end)
        val speaker = ComicDialogueRules.namedSpeaker(prefix)
        val line = normalizeFidelityText(dialogue).ifBlank { dialogue }
        FidelityExpectedDialogue(dialogue = dialogue, speaker = speaker, line = line)
    }.toList()

private fun ComicBookStore.buildFidelityStream(panels: List<ComicPanel>): FidelityStream {
    val ordered = panels.sortedBy { it.panelIndex }
    val text = StringBuilder()
    val speakers = ArrayList<String>()
    val panelIdsAt = ArrayList<String>()
    val slots = ArrayList<FidelitySlot>()
    val starts = ArrayList<Int>()
    val ends = ArrayList<Int>()
    for (panel in ordered) {
        panel.bubbles.forEachIndexed { bubbleIndex, bubble ->
            if (bubble.type == ComicBubbleType.NARRATION || bubble.type == ComicBubbleType.SFX) {
                return@forEachIndexed
            }
            val rawNorm = fidelityRawNorm(bubble.text)
            starts += text.length
            slots += FidelitySlot(panel.id, bubbleIndex, bubble, rawNorm)
            text.append(rawNorm.norm)
            val speaker = bubble.speaker.trim()
            repeat(rawNorm.norm.length) {
                speakers += speaker
                panelIdsAt += panel.id
            }
            ends += text.length
        }
    }
    return FidelityStream(
        text = text.toString(),
        speakers = speakers,
        panelIdsAt = panelIdsAt,
        slotStarts = starts.toIntArray(),
        slotEnds = ends.toIntArray(),
        slots = slots
    )
}

private fun ComicBookStore.simulateFidelity(
    expected: List<FidelityExpectedDialogue>,
    stream: FidelityStream
): FidelitySimulation {
    val matches = MutableList<IntRange?>(expected.size) { null }
    val cursorBefore = IntArray(expected.size)
    var cursor = 0
    for ((idx, exp) in expected.withIndex()) {
        cursorBefore[idx] = cursor
        val line = exp.line
        if (line.isEmpty()) continue
        var start = stream.text.indexOf(line, cursor)
        while (start >= 0) {
            var owner = exp.speaker
            var compatible = true
            var i = start
            val end = start + line.length
            while (i < end) {
                val sp = stream.speakers.getOrElse(i) { "" }
                if (owner.isBlank()) owner = sp
                if (sp.isNotBlank() && !sp.equals(owner, ignoreCase = true)) {
                    compatible = false
                    break
                }
                i++
            }
            if (compatible) break
            start = stream.text.indexOf(line, start + 1)
        }
        if (start >= 0) {
            matches[idx] = start until (start + line.length)
            cursor = start + line.length
        }
    }
    return FidelitySimulation(matches = matches, cursorBefore = cursorBefore.toList())
}

private fun ComicBookStore.resolveFidelityExpectedIndex(
    expected: List<FidelityExpectedDialogue>,
    issue: ComicFidelityIssue,
    simulation: FidelitySimulation
): Int? {
    val issueLine = normalizeFidelityText(issue.dialogueText).ifBlank { issue.dialogueText.trim() }
    val issueDialogue = issue.dialogueText.trim()
    val issueSpeaker = issue.speaker.trim()
    val sameLine = expected.indices.filter { idx ->
        expected[idx].line == issueLine || expected[idx].dialogue.trim() == issueDialogue
    }
    if (sameLine.isEmpty()) return null
    val sameSpeaker = sameLine.filter {
        expected[it].speaker.trim().equals(issueSpeaker, ignoreCase = true)
    }
    val pool = sameSpeaker.ifEmpty { sameLine }
    return pool.firstOrNull { simulation.matches[it] == null } ?: pool.first()
}

private fun ComicBookStore.fidelityOccurrences(
    stream: FidelityStream,
    line: String,
    excludeSpans: List<IntRange>
): List<IntRange> {
    if (line.isEmpty()) return emptyList()
    val result = ArrayList<IntRange>()
    var start = stream.text.indexOf(line, 0)
    while (start >= 0) {
        val range = start until (start + line.length)
        val overlaps = excludeSpans.any { other ->
            range.first < other.last + 1 && other.first < range.last + 1
        }
        if (!overlaps) result += range
        start = stream.text.indexOf(line, start + 1)
    }
    return result
}

private fun ComicBookStore.fidelitySpeakersCompatible(
    stream: FidelityStream,
    range: IntRange,
    expectedSpeaker: String
): Boolean {
    if (expectedSpeaker.isBlank()) return true
    var i = range.first
    val end = range.last + 1
    while (i < end) {
        val sp = stream.speakers.getOrElse(i) { "" }
        if (sp.isNotBlank() && !sp.equals(expectedSpeaker, ignoreCase = true)) return false
        i++
    }
    return true
}

private fun ComicBookStore.determineFidelityOccurrence(
    stream: FidelityStream,
    line: String,
    excludeSpans: List<IntRange>,
    expectedSpeaker: String,
    kind: ComicFidelityIssueKind,
    cursorBefore: Int,
    targetPanelId: String?
): IntRange? {
    val all = fidelityOccurrences(stream, line, emptyList())
    if (all.isEmpty()) return null
    fun prefersPanel(range: IntRange): Boolean {
        if (targetPanelId == null) return true
        var i = range.first
        val end = range.last + 1
        while (i < end) {
            if (stream.panelIdsAt.getOrNull(i) == targetPanelId) return true
            i++
        }
        return false
    }
    fun choose(pool: List<IntRange>): IntRange? {
        if (pool.isEmpty()) return null
        val scoped = if (targetPanelId != null) pool.filter(::prefersPanel).ifEmpty { pool } else pool
        val compatible = scoped.filter { fidelitySpeakersCompatible(stream, it, expectedSpeaker) }
        val mismatched = scoped.filterNot { fidelitySpeakersCompatible(stream, it, expectedSpeaker) }
        return when (kind) {
            ComicFidelityIssueKind.WRONG_SPEAKER ->
                mismatched.filter { it.first < cursorBefore }.firstOrNull()
                    ?: mismatched.firstOrNull()
                    ?: compatible.filter { it.first < cursorBefore }.firstOrNull()
                    ?: compatible.firstOrNull()
                    ?: scoped.first()
            ComicFidelityIssueKind.OUT_OF_ORDER ->
                compatible.filter { it.first < cursorBefore }.firstOrNull()
                    ?: mismatched.filter { it.first < cursorBefore }.firstOrNull()
                    ?: compatible.firstOrNull()
                    ?: mismatched.firstOrNull()
                    ?: scoped.first()
            ComicFidelityIssueKind.MISSING_DIALOGUE ->
                compatible.firstOrNull()
                    ?: mismatched.firstOrNull()
                    ?: scoped.first()
        }
    }
    val unused = fidelityOccurrences(stream, line, excludeSpans)
    return choose(unused)
}

private fun ComicBookStore.fidelityInsertionWindow(
    simulation: FidelitySimulation,
    targetIdx: Int
): Pair<Int?, Int?> {
    var prevEnd: Int? = null
    for (i in targetIdx - 1 downTo 0) {
        val match = simulation.matches[i] ?: continue
        prevEnd = match.last + 1
        break
    }
    var nextStart: Int? = null
    for (i in targetIdx + 1 until simulation.matches.size) {
        val match = simulation.matches[i] ?: continue
        nextStart = match.first
        break
    }
    return prevEnd to nextStart
}

private fun ComicBookStore.newFidelityBubbleId(): String =
    "fb_${UUID.randomUUID().toString().replace("-", "").take(8)}"

private fun ComicBookStore.fixFidelitySpeakers(
    orderedPanels: List<ComicPanel>,
    stream: FidelityStream,
    occurrence: IntRange,
    speaker: String
): Map<String, ComicPanel> {
    if (speaker.isBlank()) return emptyMap()
    val working = LinkedHashMap<String, MutableList<ComicSpeechBubble>>()
    orderedPanels.forEach { panel -> working[panel.id] = panel.bubbles.toMutableList() }
    var changed = false
    stream.slots.forEachIndexed { idx, slot ->
        val start = stream.slotStarts[idx]
        val end = stream.slotEnds[idx]
        if (end <= start) return@forEachIndexed
        val overlaps = start < occurrence.last + 1 && occurrence.first < end
        if (!overlaps) return@forEachIndexed
        val list = working[slot.panelId] ?: return@forEachIndexed
        val current = list.getOrNull(slot.bubbleIndex) ?: return@forEachIndexed
        if (current.speaker == speaker) return@forEachIndexed
        list[slot.bubbleIndex] = current.copy(speaker = speaker)
        changed = true
    }
    if (!changed) return emptyMap()
    val result = LinkedHashMap<String, ComicPanel>()
    orderedPanels.forEach { panel ->
        val nextBubbles = working[panel.id] ?: return@forEach
        if (nextBubbles != panel.bubbles) {
            result[panel.id] = panel.copy(bubbles = nextBubbles, renderedPath = "")
        }
    }
    return result
}

private fun ComicBookStore.editFidelityPanels(
    orderedPanels: List<ComicPanel>,
    stream: FidelityStream,
    occurrence: IntRange?,
    boundary: Int?,
    expectedSpeaker: String,
    appendText: String?,
    targetPanelId: String?,
    suggestedPanelIndex: Int
): Map<String, ComicPanel> {
    val cutOffsetsBySlot = mutableMapOf<Int, MutableSet<Int>>()
    fun registerCut(globalOffset: Int) {
        val idx = stream.slots.indices.firstOrNull { i ->
            stream.slotStarts[i] < globalOffset && globalOffset < stream.slotEnds[i]
        }
        if (idx != null) {
            cutOffsetsBySlot.getOrPut(idx) { mutableSetOf() }
                .add(globalOffset - stream.slotStarts[idx])
        }
    }
    if (occurrence != null) {
        registerCut(occurrence.first)
        registerCut(occurrence.last + 1)
    }
    if (boundary != null) registerCut(boundary)

    val slotByLocation = HashMap<Pair<String, Int>, Int>()
    stream.slots.forEachIndexed { idx, slot -> slotByLocation[slot.panelId to slot.bubbleIndex] = idx }

    val panelsWorking = LinkedHashMap<String, MutableList<FidelityWorkingBubble>>()
    val movedParts = ArrayList<String>()
    var movedTemplate: ComicSpeechBubble? = null
    var movedSourceCount = 0
    var movedReusableId: String? = null

    for (panel in orderedPanels) {
        val working = ArrayList<FidelityWorkingBubble>()
        panel.bubbles.forEachIndexed { bubbleIndex, bubble ->
            val slotIdx = slotByLocation[panel.id to bubbleIndex]
            if (slotIdx == null) {
                working += FidelityWorkingBubble(panel.id, bubble, null, null)
                return@forEachIndexed
            }
            val slot = stream.slots[slotIdx]
            val start = stream.slotStarts[slotIdx]
            val end = stream.slotEnds[slotIdx]
            val normLen = end - start
            val cuts = cutOffsetsBySlot[slotIdx].orEmpty()
            val offsets = (listOf(0) + cuts + listOf(normLen))
                .filter { it in 0..normLen }
                .distinct()
                .sorted()
            if (normLen <= 0 || offsets.size < 2) {
                working += FidelityWorkingBubble(panel.id, bubble, start, end)
                return@forEachIndexed
            }
            val rawBounds = offsets.map { slot.rawNorm.rawBoundary(it) }
            val kept = ArrayList<Triple<Int, Int, String>>()
            var removedCount = 0
            for (k in 0 until offsets.size - 1) {
                val a = offsets[k]
                val b = offsets[k + 1]
                if (b <= a) continue
                val gs = start + a
                val ge = start + b
                val rawText = slot.rawNorm.raw.substring(rawBounds[k], rawBounds[k + 1])
                val isRemoved = occurrence != null &&
                    gs >= occurrence.first && ge <= occurrence.last + 1
                if (isRemoved) {
                    if (rawText.isNotEmpty()) movedParts += rawText
                    if (movedTemplate == null) movedTemplate = bubble
                    removedCount++
                } else {
                    kept += Triple(a, b, rawText)
                }
            }
            if (removedCount > 0) {
                movedSourceCount++
                val fullSingle = removedCount == 1 && kept.isEmpty() && offsets.size == 2 &&
                    occurrence != null &&
                    start >= occurrence.first && end <= occurrence.last + 1
                if (movedSourceCount == 1 && fullSingle) {
                    movedReusableId = bubble.id
                } else {
                    movedReusableId = null
                }
            }
            when {
                kept.isEmpty() -> Unit
                kept.size == 1 && kept[0].first == 0 && kept[0].second == normLen &&
                    kept[0].third == bubble.text ->
                    working += FidelityWorkingBubble(panel.id, bubble, start, end)
                else -> kept.forEachIndexed { idx, seg ->
                    val id = if (idx == 0) bubble.id else newFidelityBubbleId()
                    val copy = bubble.copy(id = id, text = seg.third)
                    working += FidelityWorkingBubble(
                        panel.id,
                        copy,
                        start + seg.first,
                        start + seg.second
                    )
                }
            }
        }
        panelsWorking[panel.id] = working
    }

    val streamPieces = panelsWorking.values.flatten().filter {
        val s = it.origStart
        val e = it.origEnd
        s != null && e != null && e > s
    }
    fun fallbackPanelId(): String {
        val target = targetPanelId?.takeIf { id -> orderedPanels.any { it.id == id } }
        if (target != null) return target
        val idx = suggestedPanelIndex.coerceIn(0, orderedPanels.lastIndex)
        return orderedPanels[idx].id
    }
    var anchorPanelId: String? = null
    var insertAfter: FidelityWorkingBubble? = null
    var insertBefore: FidelityWorkingBubble? = null
    if (boundary != null) {
        val before = streamPieces.lastOrNull { (it.origEnd ?: -1) <= boundary }
        val after = streamPieces.firstOrNull { (it.origStart ?: Int.MAX_VALUE) >= boundary }
        if (before != null) {
            anchorPanelId = before.panelId
            insertAfter = before
        } else if (after != null) {
            anchorPanelId = after.panelId
            insertBefore = after
        }
    }
    val resolvedPanelId = anchorPanelId ?: fallbackPanelId()
    val targetList = panelsWorking.getOrPut(resolvedPanelId) { ArrayList<FidelityWorkingBubble>() }
    val insertIndex = when {
        insertAfter != null -> {
            val idx = targetList.indexOfFirst { it === insertAfter }
            if (idx >= 0) idx + 1 else targetList.size
        }
        insertBefore != null -> {
            val idx = targetList.indexOfFirst { it === insertBefore }
            if (idx >= 0) idx else targetList.size
        }
        else -> targetList.size
    }
    val insertedBubble: ComicSpeechBubble? = if (occurrence != null) {
        val rawText = movedParts.joinToString("")
        val template = movedTemplate
        if (rawText.isEmpty() || template == null) {
            null
        } else {
            val id = movedReusableId ?: newFidelityBubbleId()
            template.copy(
                id = id,
                text = rawText,
                speaker = expectedSpeaker.ifBlank { template.speaker }
            )
        }
    } else {
        val text = appendText.orEmpty()
        if (text.isBlank()) {
            null
        } else {
            val anchor = if (targetList.isEmpty()) ComicBubbleAnchor.TOP_LEFT
            else ComicBubbleAnchor.BOTTOM_CENTER
            ComicSpeechBubble(
                id = newFidelityBubbleId(),
                speaker = expectedSpeaker,
                text = text,
                type = ComicBubbleType.SPEECH,
                anchor = anchor
            )
        }
    }
    if (insertedBubble != null) {
        targetList.add(
            insertIndex.coerceIn(0, targetList.size),
            FidelityWorkingBubble(resolvedPanelId, insertedBubble, null, null)
        )
    }

    val changedPanels = LinkedHashMap<String, ComicPanel>()
    orderedPanels.forEach { panel ->
        val working = panelsWorking[panel.id] ?: return@forEach
        val nextBubbles = working.map { it.bubble }
        if (nextBubbles != panel.bubbles) {
            changedPanels[panel.id] = panel.copy(bubbles = nextBubbles, renderedPath = "")
        }
    }
    return changedPanels
}

private fun ComicBookStore.legacyRepairFidelityPanels(
    ordered: List<ComicPanel>,
    issue: ComicFidelityIssue,
    targetPanelId: String?
): List<ComicPanel> = when (issue.kind) {
    ComicFidelityIssueKind.WRONG_SPEAKER -> {
        val matchPanelId = targetPanelId ?: issue.matchedPanelId
        val normalizedTarget = issue.dialogueText.lowercase().replace(Regex("[\\s\\p{P}]"), "")
        ordered.map { panel ->
            if (matchPanelId != null && panel.id != matchPanelId) {
                panel
            } else {
                var fixed = false
                val nextBubbles = panel.bubbles.map { bubble ->
                    val normBubble = bubble.text.lowercase().replace(Regex("[\\s\\p{P}]"), "")
                    if (!fixed && normBubble == normalizedTarget && issue.speaker.isNotBlank()) {
                        fixed = true
                        bubble.copy(speaker = issue.speaker)
                    } else bubble
                }
                if (fixed) panel.copy(bubbles = nextBubbles, renderedPath = "") else panel
            }
        }
    }
    ComicFidelityIssueKind.MISSING_DIALOGUE, ComicFidelityIssueKind.OUT_OF_ORDER -> {
        val chosenPanel = (targetPanelId?.let { id -> ordered.firstOrNull { it.id == id } }
            ?: ordered.getOrNull(issue.suggestedInsertAfterPanelIndex.coerceIn(0, ordered.lastIndex))
            ?: ordered.last())
        ordered.map { panel ->
            if (panel.id != chosenPanel.id) panel else {
                val bubbleId = "${panel.id}_fix_${UUID.randomUUID().toString().replace("-", "").take(6)}"
                val anchor = if (panel.bubbles.isEmpty()) ComicBubbleAnchor.TOP_LEFT else ComicBubbleAnchor.BOTTOM_CENTER
                panel.copy(
                    bubbles = panel.bubbles + ComicSpeechBubble(
                        id = bubbleId,
                        speaker = issue.speaker,
                        text = issue.dialogueText,
                        type = ComicBubbleType.SPEECH,
                        anchor = anchor
                    ),
                    renderedPath = ""
                )
            }
        }
    }
}

/**
 * 一键修复原著对白核对问题（说话人错位 / 漏台词插入 / 顺序倒置移动）并自动重算忠实度报告。
 */
internal fun ComicBookStore.repairFidelityIssueImpl(
    projectId: String,
    chapterId: String,
    issue: ComicFidelityIssue,
    targetPanelId: String? = null,
    novelSourceText: String? = null,
    expectedChapter: ComicChapter? = null
): ComicChapter? = lock.withLock {
    val targetFile = chapterJsonFile(projectId, chapterId)
    val existing = readChapterLocked(targetFile) ?: return@withLock null
    check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
        "漫画章节已变化，请刷新后再修复对白"
    }
    val ordered = existing.panels.sortedBy { it.panelIndex }
    if (ordered.isEmpty()) return@withLock existing

    val sourceText = novelSourceText?.takeIf { it.isNotBlank() } ?: existing.sourceNovelText
    val expected = if (sourceText.isNotBlank()) extractExpectedFidelity(sourceText) else emptyList()
    val updatedPanels: List<ComicPanel> = if (sourceText.isBlank() || expected.isEmpty()) {
        legacyRepairFidelityPanels(ordered, issue, targetPanelId)
    } else {
        val stream = buildFidelityStream(ordered)
        val simulation = simulateFidelity(expected, stream)
        val targetIdx = resolveFidelityExpectedIndex(expected, issue, simulation)
        if (targetIdx == null) {
            legacyRepairFidelityPanels(ordered, issue, targetPanelId)
        } else if (simulation.matches[targetIdx] != null) {
            existing.panels
        } else {
            val exp = expected[targetIdx]
            val expectedSpeaker = exp.speaker.ifBlank { issue.speaker.trim() }
            val otherSpans = simulation.matches.mapIndexedNotNull { idx, range ->
                if (idx != targetIdx) range else null
            }
            val targetPanelIdValid = targetPanelId?.takeIf { id -> ordered.any { it.id == id } }
            val line = exp.line.ifBlank {
                normalizeFidelityText(issue.dialogueText).ifBlank { issue.dialogueText.trim() }
            }
            val chosen = determineFidelityOccurrence(
                stream = stream,
                line = line,
                excludeSpans = otherSpans,
                expectedSpeaker = expectedSpeaker,
                kind = issue.kind,
                cursorBefore = simulation.cursorBefore.getOrElse(targetIdx) { 0 },
                targetPanelId = targetPanelIdValid
            )
            val (prevEnd, nextStart) = fidelityInsertionWindow(simulation, targetIdx)
            val boundary = prevEnd ?: nextStart
            val fixedById: Map<String, ComicPanel> = when {
                issue.kind == ComicFidelityIssueKind.WRONG_SPEAKER &&
                    chosen != null && expectedSpeaker.isNotBlank() ->
                    fixFidelitySpeakers(ordered, stream, chosen, expectedSpeaker)
                issue.kind == ComicFidelityIssueKind.WRONG_SPEAKER -> editFidelityPanels(
                    orderedPanels = ordered,
                    stream = stream,
                    occurrence = null,
                    boundary = boundary,
                    expectedSpeaker = expectedSpeaker,
                    appendText = exp.dialogue.ifBlank { issue.dialogueText },
                    targetPanelId = targetPanelIdValid,
                    suggestedPanelIndex = issue.suggestedInsertAfterPanelIndex
                )
                chosen != null -> {
                    val placedInWindow = (prevEnd == null || chosen.first >= prevEnd) &&
                        (nextStart == null || chosen.last < nextStart)
                    if (placedInWindow) {
                        if (expectedSpeaker.isNotBlank() &&
                            !fidelitySpeakersCompatible(stream, chosen, expectedSpeaker)
                        ) {
                            fixFidelitySpeakers(ordered, stream, chosen, expectedSpeaker)
                        } else {
                            emptyMap()
                        }
                    } else {
                        editFidelityPanels(
                            orderedPanels = ordered,
                            stream = stream,
                            occurrence = chosen,
                            boundary = boundary,
                            expectedSpeaker = expectedSpeaker,
                            appendText = null,
                            targetPanelId = targetPanelIdValid,
                            suggestedPanelIndex = issue.suggestedInsertAfterPanelIndex
                        )
                    }
                }
                else -> editFidelityPanels(
                    orderedPanels = ordered,
                    stream = stream,
                    occurrence = null,
                    boundary = boundary,
                    expectedSpeaker = expectedSpeaker,
                    appendText = exp.dialogue.ifBlank { issue.dialogueText },
                    targetPanelId = targetPanelIdValid,
                    suggestedPanelIndex = issue.suggestedInsertAfterPanelIndex
                )
            }
            if (fixedById.isEmpty()) existing.panels
            else existing.panels.map { panel -> fixedById[panel.id] ?: panel }
        }
    }
    val draftChapter = existing.copy(panels = updatedPanels)
    val nextReport = if (sourceText.isNotBlank()) {
        ComicScriptAdapter.evaluateDialogueCoverage(sourceText, draftChapter)
    } else {
        existing.fidelityReport
    }
    if (updatedPanels == existing.panels &&
        nextReport == existing.fidelityReport &&
        sourceText == existing.sourceNovelText
    ) {
        return@withLock existing
    }
    val updated = draftChapter.copy(
        fidelityReport = nextReport,
        sourceNovelText = sourceText,
        updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
    )
    pushUndoAndWriteLocked(targetFile, existing, updated, "修复原著对白问题")
}

/** Feature 08: 全章或单格默认画幅更新（支持 16:9 / 21:9 / 9:16 等）。 */
internal fun ComicBookStore.updateChapterAspectImpl(
    projectId: String,
    chapterId: String,
    aspect: ComicPanelAspect,
    panelId: String? = null,
    expectedChapter: ComicChapter? = null
): ComicChapter? = lock.withLock {
    val targetFile = chapterJsonFile(projectId, chapterId)
    val existing = readChapterLocked(targetFile) ?: return@withLock null
    check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
        "漫画已变化，请刷新"
    }
    require(panelId == null || existing.panels.any { it.id == panelId }) { "找不到待修改画幅的分格" }
    val updatedPanels = existing.panels.map { p ->
        if ((panelId == null || p.id == panelId) && p.aspect != aspect) p.copy(aspect = aspect).invalidateDrawing() else p
    }
    if (updatedPanels == existing.panels && (panelId != null || existing.defaultAspect == aspect)) return@withLock existing
    val updated = existing.copy(
        panels = updatedPanels,
        defaultAspect = if (panelId == null) aspect else existing.defaultAspect,
        pages = existing.pages.map { it.copy(renderedPagePath = "") },
        updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
    )
    pushUndoAndWriteLocked(targetFile, existing, updated, "切换分格画幅至 ${aspect.ratioLabel}", invalidate = true)
}

/** Feature 08: 高级页漫排版参数（跨页跨幅 / 无边框出血 / 自定义分格权重 / 留白比例）。 */
internal fun ComicBookStore.updatePageAdvancedLayoutImpl(
    projectId: String,
    chapterId: String,
    pageIndex: Int,
    template: ComicPageLayoutTemplate,
    isDoubleSpread: Boolean = false,
    borderless: Boolean = false,
    bleedOut: Boolean = false,
    customPanelWeights: List<Float> = emptyList(),
    gutterScale: Float = 1.0f,
    marginScale: Float = 1.0f,
    expectedChapter: ComicChapter? = null
): ComicChapter? = lock.withLock {
    val targetFile = chapterJsonFile(projectId, chapterId)
    val existing = readChapterLocked(targetFile) ?: return@withLock null
    val targetIdx = existing.pages.indexOfFirst { it.pageIndex == pageIndex }
    if (targetIdx < 0) return@withLock null
    check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
        "漫画已变化，请刷新"
    }
    require(customPanelWeights.all { it.isFinite() }) { "分格权重无效" }
    val safeGutter = gutterScale.takeIf { it.isFinite() }?.coerceIn(0f, 2.5f) ?: 1.0f
    val safeMargin = marginScale.takeIf { it.isFinite() }?.coerceIn(0f, 2.5f) ?: 1.0f
    val updatedPages = existing.pages.toMutableList()
    updatedPages[targetIdx] = updatedPages[targetIdx].copy(
        layoutTemplate = template,
        isDoubleSpread = isDoubleSpread,
        borderless = borderless,
        bleedOut = bleedOut,
        customPanelWeights = customPanelWeights.map { it.coerceIn(0.25f, 4.0f) },
        gutterScale = safeGutter,
        marginScale = safeMargin,
        renderedPagePath = ""
    )
    if (updatedPages[targetIdx] == existing.pages[targetIdx].copy(renderedPagePath = "")) return@withLock existing
    val updated = existing.copy(
        pages = updatedPages,
        updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
    )
    pushUndoAndWriteLocked(targetFile, existing, updated, "调整第 ${pageIndex + 1} 页高级版式", invalidate = true)
}

internal fun ComicBookStore.applyBubblePlacementImpl(expected: ComicChapter, plan: Map<String, List<ComicSpeechBubble>>): ComicChapter = lock.withLock {
    val file = chapterJsonFile(expected.projectId, expected.id)
    val live = checkNotNull(readChapterLocked(file)) { "漫画已删除" }
    check(matchesExpectedChapter(live, expected)) { "排版过程中漫画已修改，请重新排版" }
    val panels = live.panels.map { panel ->
        val bubbles = plan[panel.id] ?: return@map panel
        if (panel.bubbles == bubbles) return@map panel
        require(bubbles.map { it.id } == panel.bubbles.map { it.id }) { "气泡已变化" }
        panel.copy(bubbles = bubbles, renderedPath = "")
    }
    if (panels == live.panels) return@withLock live
    pushUndoAndWriteLocked(file, live, live.copy(panels = panels, updatedAtMs = nextUpdatedAtMs(live.updatedAtMs)),
        "整话气泡智能避让", invalidate = true)
}

/** Feature 09: 将参考气泡的字号、竖排偏好及可选描边/音效/落位样式批量同步到全章同类型气泡。 */
internal fun ComicBookStore.applyBubbleStyleToChapterImpl(
    projectId: String,
    chapterId: String,
    fontScale: Float,
    verticalTextOverride: Boolean?,
    onlySameType: ComicBubbleType? = null,
    expectedChapter: ComicChapter? = null,
    caption: ComicCaption? = null,
    updateCaption: Boolean = caption != null,
    captionStyle: ComicCaptionStyle? = null,
    sfxStyle: ComicSfxStyle? = null,
    placementZone: ComicBubblePlacementZone? = null,
    updateCaptionStyle: Boolean = captionStyle != null,
    updateSfxStyle: Boolean = sfxStyle != null
): ComicChapter? = lock.withLock {
    val targetFile = chapterJsonFile(projectId, chapterId)
    val existing = readChapterLocked(targetFile) ?: return@withLock null
    check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) { "漫画已变化，请重新选择气泡样式" }
    require(fontScale.isFinite()) { "字号无效" }
    val clampedScale = fontScale.coerceIn(0.6f, 1.8f)
    val updatedPanels = existing.panels.map { panel ->
        val nextBubbles = panel.bubbles.map { bubble ->
            if (onlySameType != null && bubble.type != onlySameType) bubble else {
                val nextZone = placementZone ?: bubble.placementZone
                val syncedAnchor = when {
                    placementZone == null || placementZone == bubble.placementZone -> bubble.anchor
                    placementZone == ComicBubblePlacementZone.GUTTER_ABOVE -> ComicBubbleAnchor.GUTTER_TOP
                    placementZone == ComicBubblePlacementZone.GUTTER_BELOW -> ComicBubbleAnchor.GUTTER_BOTTOM
                    bubble.anchor == ComicBubbleAnchor.GUTTER_TOP || bubble.anchor == ComicBubbleAnchor.GUTTER_BOTTOM -> ComicBubbleAnchor.TOP_LEFT
                    else -> bubble.anchor
                }
                bubble.copy(
                    fontScale = clampedScale,
                    verticalTextOverride = verticalTextOverride,
                    caption = if (updateCaption) caption else bubble.caption,
                    captionStyle = if (updateCaptionStyle) captionStyle else bubble.captionStyle,
                    sfxStyle = if (updateSfxStyle) sfxStyle else bubble.sfxStyle,
                    placementZone = nextZone,
                    anchor = syncedAnchor
                )
            }
        }
        if (nextBubbles == panel.bubbles) panel else panel.copy(bubbles = nextBubbles, renderedPath = "")
    }
    if (updatedPanels == existing.panels) return@withLock existing
    val updated = existing.copy(
        panels = updatedPanels,
        pages = existing.pages.map { it.copy(renderedPagePath = "") },
        updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
    )
    pushUndoAndWriteLocked(targetFile, existing, updated, "批量应用气泡样式到全章", invalidate = true)
}

internal fun ComicBookStore.recheckChapterFidelityImpl(
    projectId: String,
    chapterId: String,
    novelSourceText: String? = null,
    expectedChapter: ComicChapter? = null
): ComicChapter? = lock.withLock {
    val targetFile = chapterJsonFile(projectId, chapterId)
    val existing = readChapterLocked(targetFile) ?: return@withLock null
    check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
        "漫画已修改，请刷新后再重新核对原著忠实度"
    }
    val sourceText = existing.sourceNovelText.ifBlank { novelSourceText?.trim().orEmpty() }
    if (sourceText.isBlank()) return@withLock existing
    val nextReport = ComicScriptAdapter.evaluateDialogueCoverage(sourceText, existing)
    if (nextReport == existing.fidelityReport && sourceText == existing.sourceNovelText) {
        return@withLock existing
    }
    val updated = existing.copy(
        fidelityReport = nextReport,
        sourceNovelText = sourceText,
        updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
    )
    pushUndoAndWriteLocked(targetFile, existing, updated, "重新核对原著忠实度")
}
