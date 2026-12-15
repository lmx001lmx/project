package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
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
    val cameraMovementRaw: String = "",
    val characterNames: List<String> = emptyList(),
    val sceneName: String = "",
    val emotionMood: String = "",
    val visualPrompt: String = "",
    val narration: String = "",
    val dialogue: String = "",
    val durationSeconds: Int? = null,
    val isLegacySixColumn: Boolean = false
)

data class ParsedMarkdownEpisodeBlock(
    val episodeId: String? = null,
    val episodeNumber: Int? = null,
    val title: String = "",
    val rows: List<ParsedMarkdownShotRow> = emptyList()
)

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
 * - [encode]：将项目/章节分镜导出为 9 列 Markdown 表格，并在章节标题与镜号列嵌入轻量 HTML 注释锚点
 *   （`<!-- ep:epId -->`、`<!-- shot:shotId -->`），保证渲染无干扰且回导精准对齐。
 * - [decode]：同时兼容新版 9 列与旧版 6 列分镜 Markdown 表格。
 * - [mergeIntoExistingShots]：优先按 `shotId` 锚点对齐，回退按 `shotIndex` 对齐；仅更新编辑类字段，
 *   严格保留视频、配音、口型、裁剪、状态等媒体资产字段，并自动跳过已锁定分镜。
 */
object StoryboardMarkdownCodec {

    private val EPISODE_ANCHOR_REGEX = Regex("""<!--\s*ep:([^\s>]+)\s*-->""", RegexOption.IGNORE_CASE)
    private val SHOT_ANCHOR_REGEX = Regex("""<!--\s*shot:([^\s>]+)\s*-->""", RegexOption.IGNORE_CASE)
    private val ANY_HTML_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val EPISODE_HEADING_REGEX = Regex("""^##\s+第\s*(\d+)\s*[章集][：:\s]*(.*)$""")
    private val SHOT_INDEX_REGEX = Regex("""#?\s*(\d+)""")
    private val DURATION_REGEX = Regex("""(\d+)""")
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
        scenes: List<SceneAsset> = emptyList()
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
            appendLine("- **旁白音色**：${project.narratorVoiceId}")
            appendLine("- **核心梗概**：${project.logline}")
            appendLine()

            if (characters.isNotEmpty()) {
                appendLine("### 角色卡（${characters.size}）")
                characters.forEach { c ->
                    appendLine("- **${c.name}**（${c.roleTag}）：外貌「${c.appearancePrompt}」，服装「${c.wardrobePrompt}」")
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
                appendLine("| 镜号 | 景别/运镜 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 | 时长 |")
                appendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- |")

                val shots = shotsByEpisodeId[ep.id].orEmpty().sortedBy { it.shotIndex }
                if (shots.isEmpty()) {
                    appendLine("| - | - | - | - | - | （本章节暂无分镜） | - | - | 0s |")
                } else {
                    shots.forEach { shot ->
                        val shotNumCell = "#${shot.shotIndex} <!-- shot:${shot.id} -->"
                        val scaleCamCell = "${shot.scale.label}/${shot.cameraMovement.label}"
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
                        val narrationCell = shot.narration.trim().ifBlank { "-" }.let {
                            if (it == "-") "-" else escapeCell(it)
                        }
                        val dialogueCell = shot.dialogue.trim().ifBlank { "-" }.let {
                            if (it == "-") "-" else escapeCell(it)
                        }
                        appendLine(
                            "| $shotNumCell | ${escapeCell(scaleCamCell)} | ${escapeCell(charCell)} | " +
                                "${escapeCell(sceneCell)} | ${escapeCell(moodCell)} | $visualCell | " +
                                "$narrationCell | $dialogueCell | ${shot.durationSeconds}s |"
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
        scenes: List<SceneAsset> = emptyList()
    ): String = encode(
        project = project,
        episodes = listOf(episode),
        shotsByEpisodeId = mapOf(episode.id to shots),
        characters = characters,
        scenes = scenes
    )

    fun decode(markdown: String): List<ParsedMarkdownEpisodeBlock> {
        if (markdown.isBlank()) return emptyList()

        val blocks = mutableListOf<ParsedMarkdownEpisodeBlock>()
        var currentEpisodeId: String? = null
        var currentEpisodeNumber: Int? = null
        var currentEpisodeTitle = ""
        var currentRows = mutableListOf<ParsedMarkdownShotRow>()
        var pendingEpisodeId: String? = null
        var tableColumnMode: Int = 0 // 0 = outside table, 9 = 9-col, 6 = legacy 6-col
        var hasStartedBlock = false

        fun flushCurrentBlock() {
            if (hasStartedBlock && (currentRows.isNotEmpty() || currentEpisodeId != null || currentEpisodeNumber != null)) {
                blocks.add(
                    ParsedMarkdownEpisodeBlock(
                        episodeId = currentEpisodeId,
                        episodeNumber = currentEpisodeNumber,
                        title = currentEpisodeTitle,
                        rows = currentRows.toList()
                    )
                )
            }
            currentEpisodeId = null
            currentEpisodeNumber = null
            currentEpisodeTitle = ""
            currentRows = mutableListOf()
            hasStartedBlock = false
            tableColumnMode = 0
        }

        val lines = markdown.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        for (rawLine in lines) {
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
                if (hasStartedBlock && currentRows.isNotEmpty()) {
                    flushCurrentBlock()
                }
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
            if (rawCells.size < 6) continue

            // Skip separator row (| --- | --- | ...)
            if (rawCells.all { SEPARATOR_CELL_REGEX.matches(it.trim()) }) {
                continue
            }

            // Detect header row
            val firstCellPlain = ANY_HTML_COMMENT_REGEX.replace(rawCells[0], "").trim()
            if (isHeaderRow(firstCellPlain, rawCells)) {
                tableColumnMode = if (rawCells.size >= 9) 9 else 6
                if (!hasStartedBlock) {
                    hasStartedBlock = true
                    currentEpisodeId = pendingEpisodeId
                    pendingEpisodeId = null
                }
                continue
            }

            // Data row
            if (!hasStartedBlock) {
                hasStartedBlock = true
                currentEpisodeId = pendingEpisodeId
                pendingEpisodeId = null
            }

            val effectiveMode = when {
                tableColumnMode == 9 || rawCells.size >= 9 -> 9
                else -> 6
            }

            val parsedRow = if (effectiveMode == 9) {
                parseNineColumnRow(rawCells)
            } else {
                parseLegacySixColumnRow(rawCells)
            }
            if (parsedRow != null) {
                currentRows.add(parsedRow)
            }
        }

        flushCurrentBlock()
        return blocks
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
        defaultProviderId: String = "local_demo",
        nowMs: Long = System.currentTimeMillis()
    ): MarkdownImportPreview {
        val blocks = decode(markdown)
        val targetBlock = blocks.firstOrNull { it.episodeId == episodeId && it.rows.isNotEmpty() }
            ?: blocks.firstOrNull { it.rows.isNotEmpty() }
        val rows = targetBlock?.rows.orEmpty()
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
        defaultProviderId: String = "local_demo",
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

        val characterIdByName = characters
            .filter { it.name.trim().isNotEmpty() }
            .associate { it.name.trim().lowercase(Locale.ROOT) to it.id }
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
                val newCamera = parseCameraMovement(row.cameraMovementRaw) ?: matchedExisting.cameraMovement
                val newCharacterIds = if (!row.isLegacySixColumn) {
                    if (row.characterNames.isEmpty()) {
                        emptyList()
                    } else {
                        val resolved = mutableListOf<String>()
                        for (name in row.characterNames) {
                            val id = characterIdByName[name.lowercase(Locale.ROOT)]
                            if (id != null) {
                                resolved.add(id)
                            } else {
                                unresolvedAssets.add(name)
                            }
                        }
                        // A misspelled asset is not an instruction to drop an existing binding.
                        if (resolved.size == row.characterNames.size) resolved.distinct() else matchedExisting.characterIds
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
                val newDuration = row.durationSeconds?.coerceIn(1, 60) ?: matchedExisting.durationSeconds

                val hasEditorialChange = newScale != matchedExisting.scale ||
                    newCamera != matchedExisting.cameraMovement ||
                    newCharacterIds != matchedExisting.characterIds ||
                    newSceneId != matchedExisting.sceneId ||
                    newEmotion != matchedExisting.emotionMood ||
                    newVisualPrompt != matchedExisting.visualPrompt ||
                    newNarration != matchedExisting.narration ||
                    newDialogue != matchedExisting.dialogue ||
                    newDuration != matchedExisting.durationSeconds

                val updatedShot = if (hasEditorialChange) {
                    updatedCount++
                    matchedExisting.copy(
                        scale = newScale,
                        cameraMovement = newCamera,
                        characterIds = newCharacterIds,
                        sceneId = newSceneId,
                        emotionMood = newEmotion,
                        visualPrompt = newVisualPrompt,
                        narration = newNarration,
                        dialogue = newDialogue,
                        durationSeconds = newDuration,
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
                        val id = characterIdByName[name.lowercase(Locale.ROOT)]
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
                        cameraMovement = parseCameraMovement(row.cameraMovementRaw) ?: CameraMovement.PUSH_IN,
                        characterIds = resolvedCharacterIds.distinct(),
                        visualPrompt = row.visualPrompt,
                        dialogue = row.dialogue,
                        emotionMood = row.emotionMood.ifBlank { "紧张悬念" },
                        durationSeconds = (row.durationSeconds ?: 5).coerceIn(1, 60),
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

    private fun parseNineColumnRow(cells: List<String>): ParsedMarkdownShotRow? {
        val shotCellRaw = cells[0]
        val shotId = SHOT_ANCHOR_REGEX.find(shotCellRaw)?.groupValues?.getOrNull(1)?.trim()
        val shotCellPlain = ANY_HTML_COMMENT_REGEX.replace(shotCellRaw, "").trim()
        val shotIndex = SHOT_INDEX_REGEX.find(shotCellPlain)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val visualPrompt = unescapeCell(cells[5]).let { if (it == "-") "" else it }
        if (shotId == null && shotIndex == null && visualPrompt.contains("本章节暂无分镜")) {
            return null
        }

        val (scaleRaw, cameraRaw) = splitScaleAndCamera(unescapeCell(cells[1]))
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
        val narration = normalizeOptionalCell(unescapeCell(cells[6]))
        val dialogue = normalizeOptionalCell(unescapeCell(cells[7]))
        val durationSec = DURATION_REGEX.find(unescapeCell(cells[8]))?.groupValues?.getOrNull(1)?.toIntOrNull()

        return ParsedMarkdownShotRow(
            shotId = shotId,
            shotIndex = shotIndex,
            scaleRaw = scaleRaw,
            cameraMovementRaw = cameraRaw,
            characterNames = characterNames,
            sceneName = sceneName,
            emotionMood = emotionMood,
            visualPrompt = visualPrompt,
            narration = narration,
            dialogue = dialogue,
            durationSeconds = durationSec,
            isLegacySixColumn = false
        )
    }

    private fun parseLegacySixColumnRow(cells: List<String>): ParsedMarkdownShotRow? {
        val shotCellRaw = cells[0]
        val shotId = SHOT_ANCHOR_REGEX.find(shotCellRaw)?.groupValues?.getOrNull(1)?.trim()
        val shotCellPlain = ANY_HTML_COMMENT_REGEX.replace(shotCellRaw, "").trim()
        val shotIndex = SHOT_INDEX_REGEX.find(shotCellPlain)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val visualPrompt = unescapeCell(cells[2]).let { if (it == "-") "" else it }
        if (shotId == null && shotIndex == null && visualPrompt.contains("本章节暂无分镜")) {
            return null
        }

        val (scaleRaw, cameraRaw) = splitScaleAndCamera(unescapeCell(cells[1]))
        val narration = normalizeOptionalCell(unescapeCell(cells[3]))
        val dialogue = normalizeOptionalCell(unescapeCell(cells[4]))
        val durationSec = DURATION_REGEX.find(unescapeCell(cells[5]))?.groupValues?.getOrNull(1)?.toIntOrNull()

        return ParsedMarkdownShotRow(
            shotId = shotId,
            shotIndex = shotIndex,
            scaleRaw = scaleRaw,
            cameraMovementRaw = cameraRaw,
            visualPrompt = visualPrompt,
            narration = narration,
            dialogue = dialogue,
            durationSeconds = durationSec,
            isLegacySixColumn = true
        )
    }

    private fun splitScaleAndCamera(raw: String): Pair<String, String> {
        val clean = raw.trim()
        if (clean.isEmpty() || clean in EMPTY_PLACEHOLDERS) return "" to ""
        val parts = clean.split("/", "／", "|", "｜").map { it.trim() }.filter { it.isNotEmpty() }
        return when (parts.size) {
            0 -> "" to ""
            1 -> parts[0] to ""
            else -> parts[0] to parts[1]
        }
    }

    private fun parseShotScale(raw: String): ShotScale? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        return ShotScale.entries.firstOrNull {
            it.label.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true)
        }
    }

    private fun parseCameraMovement(raw: String): CameraMovement? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        return CameraMovement.entries.firstOrNull {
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
