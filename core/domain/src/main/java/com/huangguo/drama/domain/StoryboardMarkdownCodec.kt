package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import java.util.Locale
import java.util.UUID

data class ParsedMarkdownShotRow(
    val shotId: String? = null,
    val shotIndex: Int? = null,
    val scaleRaw: String = "",
    val characterNames: List<String> = emptyList(),
    val sceneName: String = "",
    val emotionMood: String = "",
    val visualPrompt: String = "",
    val narration: String = "",
    val dialogue: String = "",
    /** 旧版紧凑表（5/6 列，无角色/场景/情绪列）导入时保留原有绑定，不覆盖。 */
    val isLegacySixColumn: Boolean = false,
    /** 源表列数，便于上层提示"导入的是旧版表格"。 */
    val columnCount: Int = 8
)

data class ParsedMarkdownEpisodeBlock(
    val episodeId: String? = null,
    val episodeNumber: Int? = null,
    val title: String = "",
    val rows: List<ParsedMarkdownShotRow> = emptyList(),
    val malformedLine: Int? = null
) {
    fun requireCompleteRows(): List<ParsedMarkdownShotRow> {
        require(malformedLine == null) { "Markdown 第${malformedLine}行分镜列数不正确，请修正后再导入" }
        return rows
    }
}

data class MarkdownImportPreview(
    val updatedShots: List<StoryboardShot>,
    val addedCount: Int,
    val updatedCount: Int,
    val skippedLockedCount: Int,
    val unresolvedAssetNames: List<String> = emptyList()
)

/**
 * 双向分镜脚本 Markdown 编解码器（纯 Kotlin，无 Android 依赖）。
 *
 * [encode] 导出 8 列分镜表，并在章节标题和镜号列嵌入 HTML 注释锚点。
 * [decode] 兼容旧版 9 列、6 列以及生产导出曾手写的 5 列表格，忽略漫画分镜不使用的运镜和时长。
 * [mergeIntoExistingShots] 优先按 `shotId` 锚点对齐，回退按 `shotIndex` 对齐，保留状态并跳过锁定分镜。
 */
object StoryboardMarkdownCodec {

    /** 旧版紧凑表：镜号 | 景别 | 画面描述 | 旁白 | 对白（可选第 6 列时长）。 */
    private val COMPACT_WIDTHS = setOf(5, 6)
    private val SUPPORTED_WIDTHS = setOf(5, 6, 8, 9)

    private val EPISODE_ANCHOR_REGEX = Regex("""<!--\s*ep:([^\s>]+)\s*-->""", RegexOption.IGNORE_CASE)
    private val SHOT_ANCHOR_REGEX = Regex("""<!--\s*shot:([^\s>]+)\s*-->""", RegexOption.IGNORE_CASE)
    private val ANY_HTML_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val EPISODE_HEADING_REGEX = Regex("""^##\s+第\s*(\d+)\s*[章集][：:\s]*(.*)$""")
    private val SHOT_INDEX_REGEX = Regex("""#?\s*(\d+)""")
    private val SEPARATOR_CELL_REGEX = Regex("""^:?-{2,}:?$""")
    private val BR_TAG_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val ASSET_SPLIT_REGEX = Regex("""[、,，/；;]+""")
    private val NAME_ESCAPE = Regex("""[&、,，/；;]""")
    private val NAME_ENTITY = Regex("""&#(\d{1,5});""")
    private val EMPTY_PLACEHOLDERS = setOf("", "-", "—", "–", "无", "（无）", "(无)", "N/A", "n/a")

    fun encode(
        project: DramaProject,
        episodes: List<Episode>,
        shotsByEpisodeId: Map<String, List<StoryboardShot>>,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        storyBibleNotes: String = project.storyBibleNotes
    ): String {
        val characterNameById = characters.associate { it.id to it.name.trim() }
        val sceneNameById = scenes.associate { it.id to it.name.trim() }
        val orderedEpisodes = episodes.sortedBy { it.episodeNumber }

        return buildString {
            appendLine("# ${project.title} — 分镜脚本文档")
            appendLine()
            appendLine("## 项目元信息")
            appendLine("- **项目 ID**：`${project.id}`")
            appendLine("- **题材类型**：${project.genre.label}")
            appendLine("- **画幅比例**：${project.aspectRatio}")
            appendLine("- **视觉风格**：${project.visualStyle}")
            appendLine("- **核心梗概**：${project.logline}")
            appendLine()
            appendLine("## Story Bible 摘要")
            if (storyBibleNotes.isNotBlank()) {
                appendLine(storyBibleNotes.trim())
            } else {
                appendLine("（暂无全书圣经备注）")
            }
            appendLine()

            if (characters.isNotEmpty()) {
                appendLine("### 角色卡（${characters.size}）")
                characters.forEach { c ->
                    val aliasSuffix = c.aliases.takeIf { it.isNotEmpty() }?.joinToString("、")
                        ?.let { "，别名「$it」" }.orEmpty()
                    appendLine("- **${c.name}**（${c.roleTag}）：外貌「${c.appearancePrompt}」，服装「${c.wardrobePrompt}」$aliasSuffix")
                }
                appendLine()
            }
            if (scenes.isNotEmpty()) {
                appendLine("### 场景卡（${scenes.size}）")
                scenes.forEach { s ->
                    appendLine("- **${s.name}**：环境「${s.environmentPrompt}」，光影「${s.lightingStyle}」")
                }
                appendLine()
            }

            orderedEpisodes.forEach { ep ->
                val epTitle = ep.title.trim().ifBlank { "第${ep.episodeNumber}章" }
                appendLine("<!-- ep:${ep.id} -->")
                appendLine("## 第${ep.episodeNumber}章：$epTitle")
                if (ep.synopsis.isNotBlank()) {
                    appendLine("> 剧情梗概：${ep.synopsis.trim()}")
                    appendLine()
                }
                if (ep.hookEnding.isNotBlank()) {
                    appendLine("> 尾钩悬念：${ep.hookEnding.trim()}")
                    appendLine()
                }
                appendLine("| 镜号 | 景别 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 |")
                appendLine("| --- | --- | --- | --- | --- | --- | --- | --- |")

                val shots = shotsByEpisodeId[ep.id].orEmpty().sortedBy { it.shotIndex }
                if (shots.isEmpty()) {
                    appendLine("| - | - | - | - | - | （本章节暂无分镜） | - | - |")
                } else {
                    shots.forEach { shot ->
                        val shotNumCell = "#${shot.shotIndex} <!-- shot:${shot.id} -->"
                        val scaleCell = shot.scale.label
                        val charCell = shot.characterIds
                            .mapNotNull { id -> characterNameById[id]?.takeIf { it.isNotBlank() } }
                            .distinct()
                            .joinToString("、") { name -> NAME_ESCAPE.replace(name) { "&#${it.value.single().code};" } }
                            .ifBlank { "-" }
                        val sceneCell = sceneNameById[shot.sceneId]
                            ?.takeIf { it.isNotBlank() }
                            ?: "-"
                        val moodCell = shot.emotionMood.trim().ifBlank { "-" }
                        val visualCell = escapeCell(shot.visualPrompt)
                        val narrationCell = escapeScriptText(shot.narration)
                        val dialogueCell = escapeScriptText(shot.dialogue)
                        appendLine(
                            "| $shotNumCell | ${escapeCell(scaleCell)} | ${escapeCell(charCell)} | " +
                                "${escapeCell(sceneCell)} | ${escapeCell(moodCell)} | $visualCell | " +
                                "$narrationCell | $dialogueCell |"
                        )
                    }
                }
                appendLine()
            }
        }
    }

    fun encodeEpisode(
        project: DramaProject,
        episode: Episode,
        shots: List<StoryboardShot>,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        storyBibleNotes: String = project.storyBibleNotes
    ): String = encode(
        project = project,
        episodes = listOf(episode),
        shotsByEpisodeId = mapOf(episode.id to shots),
        characters = characters,
        scenes = scenes,
        storyBibleNotes = storyBibleNotes
    )

    fun decode(markdown: String): List<ParsedMarkdownEpisodeBlock> {
        if (markdown.isBlank()) return emptyList()

        val blocks = mutableListOf<ParsedMarkdownEpisodeBlock>()
        var currentEpisodeId: String? = null
        var currentEpisodeNumber: Int? = null
        var currentEpisodeTitle = ""
        var currentRows = mutableListOf<ParsedMarkdownShotRow>()
        var pendingEpisodeId: String? = null
        var tableColumnMode = 0
        var malformedLine: Int? = null
        var hasStartedBlock = false

        fun flushCurrentBlock() {
            if (hasStartedBlock && (currentRows.isNotEmpty() || malformedLine != null ||
                    currentEpisodeId != null || currentEpisodeNumber != null)) {
                blocks.add(
                    ParsedMarkdownEpisodeBlock(
                        episodeId = currentEpisodeId,
                        episodeNumber = currentEpisodeNumber,
                        title = currentEpisodeTitle,
                        rows = currentRows.toList(),
                        malformedLine = malformedLine
                    )
                )
            }
            currentEpisodeId = null
            currentEpisodeNumber = null
            currentEpisodeTitle = ""
            currentRows = mutableListOf()
            malformedLine = null
            hasStartedBlock = false
            tableColumnMode = 0
        }

        val lines = markdown.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        for ((index, rawLine) in lines.withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                tableColumnMode = 0
                continue
            }

            // Detect standalone or inline episode anchor
            val epAnchorMatch = EPISODE_ANCHOR_REGEX.find(line)
            val headingClean = ANY_HTML_COMMENT_REGEX.replace(line, "").trim()
            val headingMatch = EPISODE_HEADING_REGEX.matchEntire(headingClean)

            if (headingMatch != null) {
                flushCurrentBlock()
                hasStartedBlock = true
                currentEpisodeId = epAnchorMatch?.groupValues?.getOrNull(1)?.trim()
                    ?: pendingEpisodeId
                pendingEpisodeId = null
                currentEpisodeNumber = headingMatch.groupValues[1].toIntOrNull()
                currentEpisodeTitle = headingMatch.groupValues[2].trim()
                continue
            }

            if (epAnchorMatch != null && !line.startsWith("|")) {
                if (hasStartedBlock) flushCurrentBlock()
                pendingEpisodeId = epAnchorMatch.groupValues[1].trim()
                continue
            }

            if (!line.startsWith("|")) {
                if (tableColumnMode != 0) {
                    tableColumnMode = 0
                }
                continue
            }

            val rawCells = splitMarkdownRow(line)
            if (rawCells.isNotEmpty() && rawCells.all { SEPARATOR_CELL_REGEX.matches(it) }) continue
            val firstCellPlain = ANY_HTML_COMMENT_REGEX.replace(rawCells.firstOrNull().orEmpty(), "").trim()
            val header = isHeaderRow(firstCellPlain, rawCells)
            val hasShotAnchor = SHOT_ANCHOR_REGEX.containsMatchIn(line)
            if (tableColumnMode == 0 && !header && rawCells.size < 6 &&
                !SHOT_INDEX_REGEX.matches(firstCellPlain) && !hasShotAnchor) {
                continue
            }

            if (!hasStartedBlock) {
                hasStartedBlock = true
                currentEpisodeId = pendingEpisodeId
                pendingEpisodeId = null
            }
            val width = rawCells.size
            val modeBeforeRow = tableColumnMode
            // 8 列富表被截断成 5/6 列时，表头仍保留"角色"列，必须判为残缺而不是旧版紧凑表。
            val truncatedHeader = header && width in COMPACT_WIDTHS && rawCells.getOrNull(2)?.trim() == "角色"
            // 无表头又无锚点的 5 列行无法与"被截断的 8 列行"区分，继续判为残缺以保护现有分镜。
            val ambiguousFiveColumn = width == 5 && !header && modeBeforeRow == 0 && !hasShotAnchor
            if (truncatedHeader || ambiguousFiveColumn || width !in SUPPORTED_WIDTHS ||
                (tableColumnMode != 0 && width != tableColumnMode)) {
                if (truncatedHeader) tableColumnMode = -1
                malformedLine = malformedLine ?: (index + 1)
                continue
            }
            if (header) {
                tableColumnMode = width
                continue
            }
            tableColumnMode = width
            val parsedRow = if (width in COMPACT_WIDTHS) {
                parseLegacyCompactRow(rawCells, width)
            } else {
                parseEightColumnRow(rawCells, width)
            }
            if (parsedRow != null) currentRows.add(parsedRow)
        }

        flushCurrentBlock()
        return blocks
    }

    fun resolveTargetEpisodeBlock(
        blocks: List<ParsedMarkdownEpisodeBlock>,
        episodeId: String,
        episodeNumber: Int? = null
    ): ParsedMarkdownEpisodeBlock? {
        val nonEmptyBlocks = blocks.filter { it.rows.isNotEmpty() || it.malformedLine != null }
        nonEmptyBlocks.firstOrNull { it.episodeId == episodeId }?.let { return it }
        // If the Markdown explicitly declares episode IDs, never silently fall back to another episode (e.g. Episode 1).
        if (blocks.any { !it.episodeId.isNullOrBlank() }) return null
        if (episodeNumber != null) {
            nonEmptyBlocks.firstOrNull { it.episodeNumber == episodeNumber }?.let { return it }
            if (nonEmptyBlocks.any { it.episodeNumber != null }) return null
        }
        return if (nonEmptyBlocks.size == 1) nonEmptyBlocks.first() else null
    }

    fun mergeIntoExistingShots(
        projectId: String,
        episodeId: String,
        existingShots: List<StoryboardShot>,
        markdown: String,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        lockedShotIds: Set<String> = emptySet(),
        foreignShotIds: Set<String> = emptySet(),
        defaultProviderId: String = "local_keyframe",
        nowMs: Long = System.currentTimeMillis()
    ): MarkdownImportPreview {
        val blocks = decode(markdown)
        val targetBlock = resolveTargetEpisodeBlock(blocks, episodeId)
        val rows = targetBlock?.requireCompleteRows().orEmpty()
        return mergeIntoExistingShots(
            projectId = projectId,
            episodeId = episodeId,
            existingShots = existingShots,
            parsedRows = rows,
            characters = characters,
            scenes = scenes,
            lockedShotIds = lockedShotIds,
            foreignShotIds = foreignShotIds,
            defaultProviderId = defaultProviderId,
            nowMs = nowMs
        )
    }

    fun mergeIntoExistingShots(
        projectId: String,
        episodeId: String,
        existingShots: List<StoryboardShot>,
        parsedRows: List<ParsedMarkdownShotRow>,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        lockedShotIds: Set<String> = emptySet(),
        foreignShotIds: Set<String> = emptySet(),
        defaultProviderId: String = "local_keyframe",
        nowMs: Long = System.currentTimeMillis()
    ): MarkdownImportPreview {
        val sortedExisting = existingShots.sortedBy { it.shotIndex }
        if (parsedRows.isEmpty()) {
            return MarkdownImportPreview(
                updatedShots = sortedExisting,
                addedCount = 0,
                updatedCount = 0,
                skippedLockedCount = 0,
                unresolvedAssetNames = emptyList()
            )
        }
        val existingById = sortedExisting.associateBy { it.id }
        val existingByIndex = sortedExisting.associateBy { it.shotIndex }

        val characterIdByName = CharacterNameMatcher.buildUniqueNameIndex(characters)
        val sceneIdByName = scenes
            .filter { it.name.trim().isNotEmpty() }
            .associate { it.name.trim().lowercase(Locale.ROOT) to it.id }

        val consumedExistingIds = mutableSetOf<String>()
        val unresolvedAssets = linkedSetOf<String>()
        val mergedList = mutableListOf<StoryboardShot>()

        var addedCount = 0
        var updatedCount = 0
        var skippedLockedCount = 0

        for (row in parsedRows) {
            val matchedExisting = resolveMatchedShot(
                row = row,
                existingById = existingById,
                existingByIndex = existingByIndex,
                consumedIds = consumedExistingIds
            )

            if (matchedExisting != null) {
                consumedExistingIds.add(matchedExisting.id)
                if (matchedExisting.id in lockedShotIds) {
                    skippedLockedCount++
                    mergedList.add(matchedExisting)
                    continue
                }

                val newScale = parseShotScale(row.scaleRaw) ?: matchedExisting.scale
                val newCharacterIds = if (!row.isLegacySixColumn) {
                    if (row.characterNames.isEmpty()) {
                        emptyList()
                    } else {
                        val resolved = mutableListOf<String>()
                        for (name in row.characterNames) {
                            val id = characterIdByName[CharacterNameMatcher.normalizeDedupKey(name)]
                            if (id != null) {
                                resolved.add(id)
                            } else {
                                unresolvedAssets.add(name)
                            }
                        }
                        // Keep resolved character edits even if one name on the row is unresolved;
                        // only preserve existing bindings when none of the names resolve.
                        if (resolved.isNotEmpty()) resolved.distinct() else matchedExisting.characterIds
                    }
                } else {
                    matchedExisting.characterIds
                }

                val newSceneId = if (!row.isLegacySixColumn) {
                    if (row.sceneName.isBlank()) {
                        ""
                    } else {
                        val resolvedScene = sceneIdByName[row.sceneName.lowercase(Locale.ROOT)]
                        if (resolvedScene != null) {
                            resolvedScene
                        } else {
                            unresolvedAssets.add(row.sceneName)
                            matchedExisting.sceneId
                        }
                    }
                } else {
                    matchedExisting.sceneId
                }

                val newEmotion = if (!row.isLegacySixColumn && row.emotionMood.isNotBlank()) {
                    row.emotionMood
                } else {
                    matchedExisting.emotionMood
                }
                val newVisualPrompt = row.visualPrompt.ifBlank { matchedExisting.visualPrompt }
                val newNarration = row.narration
                val newDialogue = row.dialogue

                val hasEditorialChange = newScale != matchedExisting.scale ||
                    newCharacterIds != matchedExisting.characterIds ||
                    newSceneId != matchedExisting.sceneId ||
                    newEmotion != matchedExisting.emotionMood ||
                    newVisualPrompt != matchedExisting.visualPrompt ||
                    newNarration != matchedExisting.narration ||
                    newDialogue != matchedExisting.dialogue

                val updatedShot = if (hasEditorialChange) {
                    updatedCount++
                    matchedExisting.copy(
                        scale = newScale,
                        characterIds = newCharacterIds,
                        sceneId = newSceneId,
                        emotionMood = newEmotion,
                        visualPrompt = newVisualPrompt,
                        narration = newNarration,
                        dialogue = newDialogue,
                        updatedAt = nowMs
                    )
                } else {
                    matchedExisting
                }
                mergedList.add(updatedShot)
            } else {
                val resolvedCharacterIds = mutableListOf<String>()
                if (!row.isLegacySixColumn) {
                    for (name in row.characterNames) {
                        val id = characterIdByName[CharacterNameMatcher.normalizeDedupKey(name)]
                        if (id != null) {
                            resolvedCharacterIds.add(id)
                        } else {
                            unresolvedAssets.add(name)
                        }
                    }
                }
                val resolvedSceneId = if (!row.isLegacySixColumn && row.sceneName.isNotBlank()) {
                    val id = sceneIdByName[row.sceneName.lowercase(Locale.ROOT)]
                    if (id == null) {
                        unresolvedAssets.add(row.sceneName)
                        ""
                    } else {
                        id
                    }
                } else {
                    ""
                }

                // 锚点里的 shotId 可能属于其他章节（或已删除后被复用）。
                // 复用它会把别的章节的分镜行搬到本章节，造成跨章节数据串号，因此必须回退为新 ID。
                val candidateId = row.shotId
                    ?.trim()
                    ?.takeIf {
                        it.isNotEmpty() &&
                            it !in existingById &&
                            it !in foreignShotIds &&
                            mergedList.none { s -> s.id == it }
                    }
                    ?: "shot_${UUID.randomUUID().toString().take(8)}"

                addedCount++
                mergedList.add(
                    StoryboardShot(
                        id = candidateId,
                        episodeId = episodeId,
                        projectId = projectId,
                        shotIndex = mergedList.size + 1,
                        scale = parseShotScale(row.scaleRaw) ?: ShotScale.MS,
                        characterIds = resolvedCharacterIds.distinct(),
                        visualPrompt = row.visualPrompt,
                        dialogue = row.dialogue,
                        emotionMood = row.emotionMood.ifBlank { "紧张悬念" },
                        providerId = defaultProviderId,
                        status = ShotStatus.DRAFT,
                        updatedAt = nowMs,
                        sceneId = resolvedSceneId,
                        narration = row.narration
                    )
                )
            }
        }

        // Preserve any locked shots that were omitted from the imported Markdown
        for (existing in sortedExisting) {
            if (existing.id !in consumedExistingIds && existing.id in lockedShotIds) {
                skippedLockedCount++
                mergedList.add(existing)
            }
        }

        val reserved = mergedList.filter { it.id in lockedShotIds }.mapTo(hashSetOf()) { it.shotIndex }
        var nextIndex = 1
        val renumbered = mergedList.map { shot ->
            if (shot.id in lockedShotIds) return@map shot
            while (nextIndex in reserved) nextIndex++
            val targetIndex = nextIndex++
            if (shot.shotIndex == targetIndex) shot else shot.copy(shotIndex = targetIndex)
        }.sortedBy { it.shotIndex }

        return MarkdownImportPreview(
            updatedShots = renumbered,
            addedCount = addedCount,
            updatedCount = updatedCount,
            skippedLockedCount = skippedLockedCount,
            unresolvedAssetNames = unresolvedAssets.toList()
        )
    }

    private fun resolveMatchedShot(
        row: ParsedMarkdownShotRow,
        existingById: Map<String, StoryboardShot>,
        existingByIndex: Map<Int, StoryboardShot>,
        consumedIds: Set<String>
    ): StoryboardShot? {
        val byId = row.shotId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { existingById[it] }
            ?.takeIf { it.id !in consumedIds }
        if (byId != null) return byId

        return row.shotIndex
            ?.let { existingByIndex[it] }
            ?.takeIf { it.id !in consumedIds }
    }

    private fun isHeaderRow(firstCellPlain: String, cells: List<String>): Boolean {
        if (SHOT_INDEX_REGEX.matches(firstCellPlain)) return false
        val normalizedCells = cells.map { ANY_HTML_COMMENT_REGEX.replace(it, "").trim() }
        return firstCellPlain.contains("镜号") ||
            (normalizedCells.any { it == "画面描述" } && normalizedCells.any { it == "时长" || it == "对白" })
    }

    private fun parseEightColumnRow(cells: List<String>, width: Int = 8): ParsedMarkdownShotRow? {
        val shotCellRaw = cells[0]
        val shotId = SHOT_ANCHOR_REGEX.find(shotCellRaw)?.groupValues?.getOrNull(1)?.trim()
        val shotCellPlain = ANY_HTML_COMMENT_REGEX.replace(shotCellRaw, "").trim()
        val shotIndex = SHOT_INDEX_REGEX.find(shotCellPlain)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val visualPrompt = unescapeCell(cells[5]).let { if (it == "-") "" else it }
        if (shotId == null && shotIndex == null && visualPrompt.contains("本章节暂无分镜")) {
            return null
        }

        val scaleRaw = parseScaleCell(unescapeCell(cells[1]))
        val charCell = normalizeOptionalCell(unescapeCell(cells[2]))
        val characterNames = if (charCell.isEmpty()) {
            emptyList()
        } else {
            // Numeric entities contain a semicolon, so split only outside encoded names.
            val names = mutableListOf<String>()
            val name = StringBuilder()
            var i = 0
            while (i < charCell.length) {
                val entity = if (charCell[i] == '&') NAME_ENTITY.matchAt(charCell, i) else null
                val decoded = entity?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it <= Char.MAX_VALUE.code }?.toChar()
                if (entity != null && decoded != null && NAME_ESCAPE.matches(decoded.toString())) {
                    name.append(decoded)
                    i = entity.range.last + 1
                } else {
                    val ch = charCell[i++]
                    if (ASSET_SPLIT_REGEX.matches(ch.toString())) {
                        names.add(name.toString().trim())
                        name.clear()
                    } else name.append(ch)
                }
            }
            names.add(name.toString().trim())
            names.filter { it !in EMPTY_PLACEHOLDERS }
        }
        val sceneName = normalizeOptionalCell(unescapeCell(cells[3]))
        val emotionMood = normalizeOptionalCell(unescapeCell(cells[4]))
        val narration = readScriptText(cells[6])
        val dialogue = readScriptText(cells[7])

        return ParsedMarkdownShotRow(
            shotId = shotId,
            shotIndex = shotIndex,
            scaleRaw = scaleRaw,
            characterNames = characterNames,
            sceneName = sceneName,
            emotionMood = emotionMood,
            visualPrompt = visualPrompt,
            narration = narration,
            dialogue = dialogue,
            isLegacySixColumn = false,
            columnCount = width
        )
    }

    /** 5/6 列紧凑表：镜号 | 景别 | 画面描述 | 旁白 | 对白 | [时长]。 */
    private fun parseLegacyCompactRow(cells: List<String>, width: Int): ParsedMarkdownShotRow? {
        val shotCellRaw = cells[0]
        val shotId = SHOT_ANCHOR_REGEX.find(shotCellRaw)?.groupValues?.getOrNull(1)?.trim()
        val shotCellPlain = ANY_HTML_COMMENT_REGEX.replace(shotCellRaw, "").trim()
        val shotIndex = SHOT_INDEX_REGEX.find(shotCellPlain)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val visualPrompt = unescapeCell(cells[2]).let { if (it == "-") "" else it }
        if (shotId == null && shotIndex == null && visualPrompt.contains("本章节暂无分镜")) {
            return null
        }

        val scaleRaw = parseScaleCell(unescapeCell(cells[1]))
        val narration = normalizeOptionalCell(unescapeCell(cells[3]))
        val dialogue = normalizeOptionalCell(unescapeCell(cells[4]))

        return ParsedMarkdownShotRow(
            shotId = shotId,
            shotIndex = shotIndex,
            scaleRaw = scaleRaw,
            visualPrompt = visualPrompt,
            narration = narration,
            dialogue = dialogue,
            isLegacySixColumn = true,
            columnCount = width
        )
    }

    private fun parseScaleCell(raw: String): String = normalizeOptionalCell(raw)
        .split('/', '／', '|', '｜').firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    private fun parseShotScale(raw: String): ShotScale? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        return ShotScale.entries.firstOrNull {
            it.label.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true)
        }
    }

    private fun splitMarkdownRow(line: String): List<String> {
        var trimmed = line.trim()
        if (trimmed.startsWith("|")) trimmed = trimmed.substring(1)
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var escaped = false
        for (ch in trimmed) {
            if (escaped) {
                if (ch == '|' || ch == '\\') {
                    current.append(ch)
                } else {
                    current.append('\\').append(ch)
                }
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '|') {
                cells.add(current.toString().trim())
                current.clear()
            } else {
                current.append(ch)
            }
        }
        if (escaped) current.append('\\')
        if (current.isNotEmpty()) cells.add(current.toString().trim())
        return cells
    }

    // Mark escaped cells so legacy Markdown keeps its placeholder and entity semantics.
    private const val EXACT_TEXT = "<!--exact-->"
    private fun escapeScriptText(raw: String): String {
        if (raw.isEmpty()) return "-"
        val first = raw.indexOfFirst { !it.isWhitespace() }
        val last = raw.indexOfLast { !it.isWhitespace() }
        val placeholder = raw in EMPTY_PLACEHOLDERS
        val encoded = buildString {
            raw.forEachIndexed { index, c ->
                if (index < first || index > last || c == '\r' || c == '<' || c == '&' || (placeholder && index == 0)) {
                    append("&#${c.code};")
                } else append(c)
            }
        }
        return escapeCell(encoded) + if (encoded == raw) "" else EXACT_TEXT
    }

    private fun readScriptText(cell: String): String {
        val text = normalizeOptionalCell(unescapeCell(cell))
        if (!cell.endsWith(EXACT_TEXT)) return text
        return NAME_ENTITY.replace(text) { match ->
            val code = match.groupValues[1].toInt()
            if (code <= Char.MAX_VALUE.code) code.toChar().toString() else match.value
        }
    }

    private fun escapeCell(raw: String): String {
        val normalized = raw
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()
            .replace("\\", "\\\\")
            .replace("|", "\\|")
            .replace("\n", "<br>")
        return normalized.ifEmpty { "-" }
    }

    private fun unescapeCell(raw: String): String {
        val withoutComments = ANY_HTML_COMMENT_REGEX.replace(raw, "").trim()
        return BR_TAG_REGEX.replace(withoutComments, "\n")
            .trim()
    }

    private fun normalizeOptionalCell(value: String): String =
        if (value.trim() in EMPTY_PLACEHOLDERS) "" else value.trim()
}
