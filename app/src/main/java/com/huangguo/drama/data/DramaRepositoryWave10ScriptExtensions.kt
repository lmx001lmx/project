package com.huangguo.drama.data

import com.huangguo.drama.data.local.ProjectArcStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.MarkdownImportPreview
import com.huangguo.drama.domain.StoryboardMarkdownCodec
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private val projectArcStoreCache = ConcurrentHashMap<String, ProjectArcStore>()
private val WAVE10_DIALOGUE_DEDUP_REGEX = Regex(
    """[\s\p{P}\p{S}，。！？；：、“”‘’「」『』（）()【】\[\]《》—…·~～\-]+"""
)

private fun normalizeWave10DialogueForDedup(raw: String): String =
    WAVE10_DIALOGUE_DEDUP_REGEX.replace(raw, "").lowercase()

/**
 * 获取当前仓库对应的项目分卷/故事弧侧车存储（`sidecarRootDir/project_arcs/`）。
 */
fun DramaRepository.projectArcStore(): ProjectArcStore {
    val cacheKey = runCatching { sidecarRootDir.canonicalPath }.getOrElse { sidecarRootDir.absolutePath }
    return projectArcStoreCache.computeIfAbsent(cacheKey) {
        ProjectArcStore(sidecarRootDir)
    }
}

/**
 * 零 LLM 成本自动补绑原著忠实度漏绑角色：
 * 扫描当前章节所有未锁定分镜，若 `visualPrompt` / `dialogue` / `narration` 中出现
 * `analyzeEpisodeNovelFidelity(episodeId)` 检出的漏绑角色名，则仅更新 `characterIds` 并通过
 * 事务校验后使依赖旧角色的媒体版本失效。
 *
 * @return 本次实际更新的分镜数量
 */
suspend fun DramaRepository.autoBindMissingCharactersFromFidelity(
    episodeId: String
): Result<Int> = runWave10Catching {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val episode = dao.getEpisode(cleanEpisodeId)?.toDomain()
        ?: error("剧集不存在: $cleanEpisodeId")
    val fidelity = analyzeEpisodeNovelFidelity(cleanEpisodeId).getOrThrow()
    val missingIds = fidelity.missingCharacterIds.toSet()
    if (missingIds.isEmpty()) return@runWave10Catching 0

    val characters = dao.getCharacters(episode.projectId).map { it.toDomain() }
    val missingCharacters = characters.filter { it.id in missingIds && it.name.trim().isNotEmpty() }
    if (missingCharacters.isEmpty()) return@runWave10Catching 0

    val shots = dao.getEpisodeShots(cleanEpisodeId)
        .map { it.toDomain() }
        .sortedBy { it.shotIndex }
    if (shots.isEmpty()) return@runWave10Catching 0

    val now = System.currentTimeMillis()
    val updatedShots = mutableListOf<StoryboardShot>()
    for (shot in shots) {
        if (isShotLocked(shot.id) || scriptShotBusy(shot)) continue
        val corpus = "${shot.visualPrompt}\n${shot.dialogue}\n${shot.narration}"
        val matchedIds = missingCharacters
            .asSequence()
            .filter { character ->
                character.id !in shot.characterIds && corpus.contains(character.name.trim())
            }
            .map { it.id }
            .toList()
        if (matchedIds.isNotEmpty()) {
            updatedShots.add(
                shot.copy(
                    characterIds = (shot.characterIds + matchedIds).distinct(),
                    updatedAt = now
                )
            )
        }
    }

    if (updatedShots.isNotEmpty()) {
        withScriptEditTransaction {
            check(dao.getEpisode(cleanEpisodeId)?.toDomain() == episode &&
                dao.getCharacters(episode.projectId).map { it.toDomain() } == characters &&
                dao.getEpisodeShots(cleanEpisodeId).map { it.toDomain() } == shots &&
                updatedShots.none { isShotLocked(it.id) || scriptShotBusy(it) }) { "补绑期间分镜已变更，请重试" }
            updatedShots.forEach { checkNotNull(saveShotEditableFields(it)) }
        }
    }
    updatedShots.size
}

/**
 * 一键修复章节缺失的原著对白：
 * 生成补丁后核对输入版本，提交前备份原分镜及历史版本，跳过已锁定和生成中的分镜。
 *
 * @return 实际应用的补丁条数
 */
suspend fun DramaRepository.repairEpisodeFidelityDialogues(
    episodeId: String
): Result<Int> = runWave10Catching {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val episode = dao.getEpisode(cleanEpisodeId)?.toDomain()
        ?: error("剧集不存在: $cleanEpisodeId")
    val project = dao.getProject(episode.projectId)?.toDomain()
        ?: error("项目不存在: ${episode.projectId}")
    val fidelity = analyzeEpisodeNovelFidelity(cleanEpisodeId).getOrThrow()
    if (fidelity.missingDialogues.isEmpty()) return@runWave10Catching 0

    val existingShots = dao.getEpisodeShots(cleanEpisodeId)
        .map { it.toDomain() }
        .sortedBy { it.shotIndex }
    val characters = dao.getCharacters(episode.projectId).map { it.toDomain() }
    val scenes = dao.getScenes(episode.projectId).map { it.toDomain() }
    val lockedShotIds = existingShots
        .filter { isShotLocked(it.id) || scriptShotBusy(it) }
        .map { it.id }
        .toSet()

    val llmConfig = resolveLlmConfigForProject(episode.projectId)
    val patches = withScriptBilling(episode.projectId) { scriptGenerator.repairMissingFidelityDialogues(
        config = llmConfig,
        project = project,
        episode = episode,
        existingShots = existingShots,
        missingDialogues = fidelity.missingDialogues,
        characters = characters,
        scenes = scenes,
        lockedShotIds = lockedShotIds,
        budgetGate = { est, label -> assertWithinBudget(episode.projectId, est, label) }
    ) }
    if (patches.isEmpty()) return@runWave10Catching 0

    var appliedCount = 0
    episodeShotMutationLock(cleanEpisodeId).withLock {
        withScriptEditTransaction {
            checkScriptInputs(project, characters, scenes, sourceEpisodes = listOf(episode))
            // Re-read latest shots & lock state inside lock + transaction to eliminate TOCTOU races
            val latestShots = dao.getEpisodeShots(cleanEpisodeId)
                .map { it.toDomain() }
                .sortedBy { it.shotIndex }
            check(latestShots == existingShots && latestShots.all { it.projectId == project.id }) {
                "修复期间分镜已变更，请重新分析"
            }
            val latestLockedShotIds = latestShots
                .filter { isShotLocked(it.id) || scriptShotBusy(it) }
                .map { it.id }
                .toSet()

            check(latestLockedShotIds == lockedShotIds) { "分镜锁定或生成状态已变化，请重新分析" }
            val validCharacters = characters.mapTo(hashSetOf()) { it.id }
            val working = latestShots.toMutableList()
            val existingNormalizedDialogues = working
                .map { normalizeWave10DialogueForDedup(it.dialogue) }
                .filter { it.isNotEmpty() }
                .toMutableList()
            val lastInsertedAfterAnchor = mutableMapOf<String, String>()
            val now = System.currentTimeMillis()

            for (patch in patches) {
                require(validCharacters.containsAll(patch.characterIds)) { "对白修复引用了其他项目或不存在的角色" }
                val cleanDialogue = patch.dialogue.trim()
                if (cleanDialogue.isEmpty()) continue
                val normalizedPatchDialogue = normalizeWave10DialogueForDedup(cleanDialogue)

                when (patch.action.trim().uppercase()) {
                    "UPDATE_SHOT" -> {
                        val idx = working.indexOfFirst { it.id == patch.targetShotId }
                        if (idx >= 0) {
                            val target = working[idx]
                            if (target.id in latestLockedShotIds) continue
                            val targetNorm = normalizeWave10DialogueForDedup(target.dialogue)
                            val alreadyPresent = normalizedPatchDialogue.isNotEmpty() &&
                                (target.dialogue.contains(cleanDialogue) || targetNorm.contains(normalizedPatchDialogue))
                            val mergedDialogue = when {
                                target.dialogue.isBlank() -> cleanDialogue
                                alreadyPresent -> target.dialogue
                                else -> "${target.dialogue.trim()}\n$cleanDialogue"
                            }
                            val mergedVisual = if (target.visualPrompt.isBlank() && patch.visualPrompt.isNotBlank()) {
                                patch.visualPrompt.trim()
                            } else {
                                target.visualPrompt
                            }
                            val mergedNarration = if (target.narration.isBlank() && patch.narration.isNotBlank()) {
                                patch.narration.trim()
                            } else {
                                target.narration
                            }
                            val mergedCharacters = (target.characterIds + patch.characterIds).distinct()
                            working[idx] = target.copy(
                                dialogue = mergedDialogue,
                                visualPrompt = mergedVisual,
                                narration = mergedNarration,
                                characterIds = mergedCharacters,
                                updatedAt = now
                            ).invalidateChangedMedia(target)
                            if (normalizedPatchDialogue.isNotEmpty()) {
                                existingNormalizedDialogues.add(normalizedPatchDialogue)
                            }
                            appliedCount++
                        }
                    }

                    else -> {
                        // Deduplicate INSERT_AFTER against existing normalized dialogue text
                        if (normalizedPatchDialogue.isNotEmpty() &&
                            existingNormalizedDialogues.any { existingNorm ->
                                existingNorm.contains(normalizedPatchDialogue) ||
                                    (existingNorm.length >= 6 && normalizedPatchDialogue.contains(existingNorm))
                            }
                        ) {
                            continue
                        }
                        // INSERT_AFTER: preserve chronological order when multiple patches target the same anchor shot
                        val rawAnchorId = patch.targetShotId.trim()
                        val anchorIdx = if (rawAnchorId.isNotEmpty()) {
                            val effectiveAnchorId = lastInsertedAfterAnchor[rawAnchorId] ?: rawAnchorId
                            val idxByEffective = working.indexOfFirst { it.id == effectiveAnchorId }
                            if (idxByEffective >= 0) idxByEffective else working.indexOfFirst { it.id == rawAnchorId }
                        } else {
                            -1
                        }
                        val anchorShot = if (anchorIdx >= 0) working[anchorIdx] else working.lastOrNull()
                        val newShotId = "shot_${UUID.randomUUID().toString().take(8)}"
                        val newShot = StoryboardShot(
                            id = newShotId,
                            episodeId = cleanEpisodeId,
                            projectId = episode.projectId,
                            shotIndex = working.size + 1,
                            scale = ShotScale.CU,
                            cameraMovement = CameraMovement.PUSH_IN,
                            characterIds = patch.characterIds.ifEmpty { anchorShot?.characterIds.orEmpty() }.distinct(),
                            visualPrompt = patch.visualPrompt.trim().ifBlank { "人物特写镜头，清晰承接原著关键对白与情绪氛围" },
                            dialogue = cleanDialogue,
                            emotionMood = anchorShot?.emotionMood?.ifBlank { "人物对白" } ?: "人物对白",
                            durationSeconds = 5,
                            providerId = project.defaultProviderId,
                            status = ShotStatus.DRAFT,
                            updatedAt = now,
                            sceneId = anchorShot?.sceneId.orEmpty(),
                            narration = patch.narration.trim()
                        )
                        val insertPos = if (anchorIdx >= 0) anchorIdx + 1 else working.size
                        working.add(insertPos, newShot)
                        if (rawAnchorId.isNotEmpty()) {
                            lastInsertedAfterAnchor[rawAnchorId] = newShotId
                        }
                        if (normalizedPatchDialogue.isNotEmpty()) {
                            existingNormalizedDialogues.add(normalizedPatchDialogue)
                        }
                        appliedCount++
                    }
                }
            }

            if (appliedCount > 0) {
                val renumbered = working.mapIndexed { idx, shot ->
                    val targetIdx = idx + 1
                    if (shot.shotIndex == targetIdx) shot else shot.copy(shotIndex = targetIdx)
                }
                saveSnapshotWithTakes(project.id, cleanEpisodeId, "原著对白修复前备份", existingShots)
                replaceEpisodeShotsAtomicallyLocked(cleanEpisodeId, renumbered, existingShots)
            }
        }
    }

    appliedCount
}

/**
 * 双向导入分镜脚本 Markdown（兼容新版 9 列与旧版 6 列）：
 * 导入前自动创建章节快照，按 `shotId` 锚点优先、`shotIndex` 回退对齐，按创作字段变化使媒体失效并跳过已锁定分镜，
 * 随后原子持久化。
 */
suspend fun DramaRepository.importStoryboardScriptMarkdown(
    projectId: String,
    episodeId: String,
    markdown: String
): Result<MarkdownImportPreview> = runWave10Catching {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }
    require(markdown.isNotBlank()) { "Markdown 分镜脚本内容不能为空" }

    val project = dao.getProject(cleanProjectId)?.toDomain()
        ?: error("项目不存在: $cleanProjectId")
    val episode = dao.getEpisode(cleanEpisodeId)?.toDomain()
        ?: error("剧集不存在: $cleanEpisodeId")
    require(episode.projectId == cleanProjectId) { "章节不属于指定项目" }

    val characters = dao.getCharacters(cleanProjectId).map { it.toDomain() }
    val scenes = dao.getScenes(cleanProjectId).map { it.toDomain() }

    val decodedBlocks = StoryboardMarkdownCodec.decode(markdown)
    val targetBlock = decodedBlocks.firstOrNull { it.episodeId == cleanEpisodeId && it.rows.isNotEmpty() }
        ?: decodedBlocks.firstOrNull { it.rows.isNotEmpty() }
    val parsedRows = targetBlock?.rows.orEmpty()
    require(parsedRows.isNotEmpty()) {
        "未能从 Markdown 中解析出有效分镜行，已中止导入以保护现有分镜"
    }

    // 章节锁协调结构编辑，Room 事务同时隔离后台生成的媒体写回与其他章节的 ID 变动。
    episodeShotMutationLock(cleanEpisodeId).withLock {
        withScriptEditTransaction {
            checkScriptInputs(project, characters, scenes, sourceEpisodes = listOf(episode))
            val existingShots = dao.getEpisodeShots(cleanEpisodeId)
                .map { it.toDomain() }
                .sortedBy { it.shotIndex }
            val lockedShotIds = getLockedShotIds() + existingShots.filter { scriptShotBusy(it) }.map { it.id }
            val foreignShotIds = dao.getAllShotProjectRefs()
                .filter { it.episodeId != cleanEpisodeId }
                .mapTo(hashSetOf()) { it.id }

            val preview = StoryboardMarkdownCodec.mergeIntoExistingShots(
                projectId = cleanProjectId,
                episodeId = cleanEpisodeId,
                existingShots = existingShots,
                parsedRows = parsedRows,
                characters = characters,
                scenes = scenes,
                lockedShotIds = lockedShotIds,
                foreignShotIds = foreignShotIds,
                defaultProviderId = project.defaultProviderId
            )

            require(preview.updatedShots.isNotEmpty()) {
                "Markdown 导入未产生任何有效分镜，已中止写入以保护现有分镜"
            }

            val byId = existingShots.associateBy { it.id }
            val updated = preview.updatedShots.map { shot ->
                byId[shot.id]?.let { shot.invalidateChangedMedia(it) } ?: shot
            }
            if (updated != existingShots) {
                saveEpisodeSnapshot(cleanProjectId, cleanEpisodeId, "Markdown脚本导入前备份").getOrThrow()
                replaceEpisodeShotsAtomicallyLocked(cleanEpisodeId, updated, existingShots)
            }
            preview.copy(updatedShots = updated)
        }
    }
}

/**
 * 按给定完整章节 ID 顺序重排项目章节，校验 ID 集合完全一致后重新连续编号 `episodeNumber = 1..N`
 * 仅更新序号变动的章节，编号变化时由 DAO 使旧成片失效。
 */
suspend fun DramaRepository.reorderEpisodes(
    projectId: String,
    orderedEpisodeIds: List<String>
): Result<Unit> = runWave10Catching {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    val existingEpisodes = dao.getEpisodeSummaries(cleanProjectId)
    val cleanOrderedIds = orderedEpisodeIds.map { it.trim() }
    require(cleanOrderedIds.size == existingEpisodes.size) {
        "重排章节数量不匹配: expected=${existingEpisodes.size}, actual=${cleanOrderedIds.size}"
    }
    require(cleanOrderedIds.distinct().size == cleanOrderedIds.size) {
        "重排章节列表中存在重复 ID"
    }

    val episodeById = existingEpisodes.associateBy { it.id }
    require(cleanOrderedIds.all { it in episodeById }) {
        "重排章节列表包含未知章节 ID，与项目现有章节集合不一致"
    }

    requireRoomTransaction {
        check(dao.getEpisodeSummaries(cleanProjectId).map { it.id to it.episodeNumber } ==
            existingEpisodes.map { it.id to it.episodeNumber }) {
            "重排期间章节已变更，请刷新重试"
        }
        cleanOrderedIds.forEachIndexed { idx, epId ->
            if (episodeById.getValue(epId).episodeNumber != idx + 1) {
                check(dao.renumberEpisode(cleanProjectId, epId, idx + 1) == 1)
            }
        }
    }
}

/**
 * 将项目内按 `episodeNumber` 排序后的第 [fromIndex] 个章节移动至 [toIndex]（0-based），
 * 委托 [reorderEpisodes] 重新连续编号并持久化。
 */
suspend fun DramaRepository.moveEpisode(
    projectId: String,
    fromIndex: Int,
    toIndex: Int
): Result<Unit> = runWave10Catching {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    val orderedEpisodes = dao.getEpisodeSummaries(cleanProjectId)
        .sortedBy { it.episodeNumber }
    require(orderedEpisodes.isNotEmpty()) { "当前项目暂无可重排的章节" }
    require(fromIndex in orderedEpisodes.indices) {
        "源位置索引越界: fromIndex=$fromIndex, total=${orderedEpisodes.size}"
    }
    require(toIndex in orderedEpisodes.indices) {
        "目标位置索引越界: toIndex=$toIndex, total=${orderedEpisodes.size}"
    }

    if (fromIndex == toIndex) return@runWave10Catching

    val mutableIds = orderedEpisodes.map { it.id }.toMutableList()
    val movedId = mutableIds.removeAt(fromIndex)
    mutableIds.add(toIndex, movedId)
    reorderEpisodes(cleanProjectId, mutableIds).getOrThrow()
}

private inline fun <T> runWave10Catching(block: () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
