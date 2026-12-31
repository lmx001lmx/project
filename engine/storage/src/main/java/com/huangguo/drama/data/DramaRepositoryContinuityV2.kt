package com.huangguo.drama.data

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.ArcBaselineCheckpoint
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.ContinuityV2ProjectSnapshot
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.SceneSpatialAnchor
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.ShotContinuityOverride
import com.huangguo.drama.domain.model.ShotOverrideAction
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 章首“承接上一章”确认条三键操作。 */
enum class ChapterOpeningContinuityChoice(val label: String) {
    KEEP_ALL("全部沿用"),
    KEEP_CHARACTER_APPEARANCE_ONLY("仅沿用角色外观"),
    RESET_TO_DEFAULT("重置为默认设定")
}

/** 单话连续性 V2 归约结果视图（供 UI 展示来源角标、章首承接条与基线固化）。 */
data class EpisodeContinuityV2Bundle(
    val resolvedByShotIndex: Map<Int, ResolvedShotContinuity> = emptyMap(),
    val previousEpisodeEndStates: List<ActiveContinuityState> = emptyList(),
    val currentEpisodeEndStates: List<ActiveContinuityState> = emptyList(),
    val hasV2Snapshot: Boolean = false
)

/** 提取 PD 速扫仅需重点核验的 1~3 个高显著硬锚点（服装/大伤/核心道具/天色）。 */
fun resolvePdHardAnchors(resolved: ResolvedShotContinuity?, maxCount: Int = 3): List<String> {
    if (resolved == null || maxCount <= 0) return emptyList()
    return resolved.activeStates
        .asSequence()
        .filter { state ->
            state.salience == SalienceLevel.HIGH &&
                state.reviewStatus != ReviewStatus.PENDING_REVIEW &&
                state.reviewStatus != ReviewStatus.DISMISSED &&
                state.category != ContinuityV2Category.RELATIONSHIP_ADDRESS &&
                state.visualTag.isNotBlank()
        }
        .map { state ->
            val subject = if (state.subjectId == ContinuitySlotKey.GLOBAL_SUBJECT) "" else "${state.subjectName}："
            val tier = state.numericTier?.let { "Lv.$it " }.orEmpty()
            "$subject$tier${state.visualTag}".trim()
        }
        .distinct()
        .take(maxCount)
        .toList()
}

internal fun DramaRepository.foldContinuityV2ForProject(
    projectId: String,
    genre: DramaGenre,
    upToEpisodeNumber: Int?,
    shotsByEpisode: Map<Int, List<FoldShotMeta>>,
    characters: List<CharacterAsset>
): Pair<ContinuityV2ProjectSnapshot, ContinuityFoldResult>? {
    if (!continuityV2Store.hasSnapshot(projectId)) return null
    val snapshot = continuityV2Store.loadSnapshot(projectId)
    val legacyManual = continuityStateStore.listEntries(projectId)
        .filter { it.origin == ContinuityOrigin.MANUAL && it.isActive }
    val nameToId = CharacterNameMatcher.buildUniqueNameIndex(characters)
    val result = ContinuityFoldEngine.foldProject(
        ContinuityFoldInput(
            projectId = projectId,
            genre = genre,
            chapters = snapshot.chapters,
            shotsByEpisode = shotsByEpisode,
            baselines = snapshot.baselines,
            shotOverrides = snapshot.shotOverrides,
            legacyManualEntries = legacyManual,
            sceneCameraPresets = snapshot.sceneCameraPresets,
            characterNameToId = nameToId,
            upToEpisodeNumber = upToEpisodeNumber
        )
    )
    return snapshot to result
}

suspend fun DramaRepository.loadEpisodeContinuityV2(
    projectId: String,
    episodeId: String
): EpisodeContinuityV2Bundle = withContext(Dispatchers.IO) {
    if (projectId.isBlank() || episodeId.isBlank() || !continuityV2Store.hasSnapshot(projectId)) {
        return@withContext EpisodeContinuityV2Bundle()
    }
    val project = dao.getProject(projectId)?.toDomain() ?: return@withContext EpisodeContinuityV2Bundle()
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: return@withContext EpisodeContinuityV2Bundle()
    val summariesById = dao.getEpisodeSummaries(projectId).associateBy({ it.id }, { it.episodeNumber })
    val chars = dao.getCharacters(projectId).map { it.toDomain() }
    val shotsByEp = dao.getProjectShots(projectId)
        .map { it.toDomain() }
        .groupBy { summariesById[it.episodeId] ?: 0 }
        .filterKeys { it in 1..episode.episodeNumber }
        .mapValues { (epNo, list) ->
            list.sortedBy { it.shotIndex }.map { shot ->
                FoldShotMeta(shot.episodeId, epNo, shot.shotIndex, shot.characterIds, shot.sceneId)
            }
        }
    val (_, foldResult) = foldContinuityV2ForProject(
        projectId = projectId,
        genre = project.genre,
        upToEpisodeNumber = episode.episodeNumber,
        shotsByEpisode = shotsByEp,
        characters = chars
    ) ?: return@withContext EpisodeContinuityV2Bundle()

    val resolvedByShotIndex = foldResult.resolvedByShot
        .filterKeys { it.first == episode.episodeNumber }
        .mapKeys { it.key.second }
    val prevEndStates = foldResult.episodeEndStates
        .filterKeys { it < episode.episodeNumber }
        .maxByOrNull { it.key }
        ?.value.orEmpty()
    val currEndStates = foldResult.episodeEndStates[episode.episodeNumber].orEmpty()
    EpisodeContinuityV2Bundle(
        resolvedByShotIndex = resolvedByShotIndex,
        previousEpisodeEndStates = prevEndStates,
        currentEpisodeEndStates = currEndStates,
        hasV2Snapshot = true
    )
}

suspend fun DramaRepository.applyShotContinuityOverride(
    override: ShotContinuityOverride
): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching {
        continuityV2Store.upsertShotOverride(override.projectId, override)
    }
}

suspend fun DramaRepository.removeShotContinuityOverride(
    projectId: String,
    overrideId: String
): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching {
        continuityV2Store.removeShotOverride(projectId, overrideId)
    }
}

suspend fun DramaRepository.applyChapterOpeningContinuityChoice(
    projectId: String,
    episodeId: String,
    choice: ChapterOpeningContinuityChoice
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("章节不存在")
        val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
        val firstShotIndex = shots.minOfOrNull { it.shotIndex } ?: 1
        val idPrefix = "opening_choice_${episodeId}_"

        val newClearOverrides = if (choice != ChapterOpeningContinuityChoice.KEEP_ALL && episode.episodeNumber > 1) {
            val chars = dao.getCharacters(projectId).map { it.toDomain() }
            val summariesById = dao.getEpisodeSummaries(projectId).associateBy({ it.id }, { it.episodeNumber })
            val priorShotsByEp = dao.getProjectShots(projectId)
                .map { it.toDomain() }
                .groupBy { summariesById[it.episodeId] ?: 0 }
                .filterKeys { it in 1 until episode.episodeNumber }
                .mapValues { (epNo, list) ->
                    list.sortedBy { it.shotIndex }.map { s ->
                        FoldShotMeta(s.episodeId, epNo, s.shotIndex, s.characterIds, s.sceneId)
                    }
                }
            val prevStates = foldContinuityV2ForProject(
                projectId = projectId,
                genre = project.genre,
                upToEpisodeNumber = episode.episodeNumber - 1,
                shotsByEpisode = priorShotsByEp,
                characters = chars
            )?.second?.episodeEndStates?.maxByOrNull { it.key }?.value.orEmpty()

            prevStates.filter { state ->
                when (choice) {
                    ChapterOpeningContinuityChoice.KEEP_ALL -> false
                    ChapterOpeningContinuityChoice.KEEP_CHARACTER_APPEARANCE_ONLY ->
                        state.category == ContinuityV2Category.WEATHER_TIME ||
                            state.category == ContinuityV2Category.LOCATION_STATE ||
                            state.category == ContinuityV2Category.ARENA_DESTRUCTION ||
                            state.category == ContinuityV2Category.PROP ||
                            state.category == ContinuityV2Category.DAMAGE_TIER
                    ChapterOpeningContinuityChoice.RESET_TO_DEFAULT ->
                        state.scope != PersistenceScope.PERMANENT &&
                            state.category != ContinuityV2Category.AGE_STAGE &&
                            state.category != ContinuityV2Category.RELATIONSHIP_ADDRESS
                }
            }.mapIndexed { idx, state ->
                ShotContinuityOverride(
                    id = "$idPrefix$idx",
                    projectId = projectId,
                    episodeId = episodeId,
                    episodeNumber = episode.episodeNumber,
                    shotIndex = firstShotIndex,
                    slotKey = state.slotKey,
                    action = ShotOverrideAction.CLEAR_FROM_THIS_SHOT
                )
            }
        } else {
            emptyList()
        }

        // 单次原子化落盘：清除旧章首覆盖 + 更新章首转场 + 写入新覆盖
        continuityV2Store.mutateSnapshot(projectId) { current ->
            val existingChapter = current.chapters.firstOrNull {
                it.episodeId == episodeId || it.episodeNumber == episode.episodeNumber
            }
            val targetChapter = (existingChapter ?: ChapterContinuityEvents(
                projectId = projectId,
                episodeId = episodeId,
                sourceChapterId = episodeId,
                episodeNumber = episode.episodeNumber,
                generatedByLlm = false
            )).let { ch ->
                if (choice == ChapterOpeningContinuityChoice.KEEP_ALL) {
                    ch.copy(openingTransition = SceneTransitionType.SEAMLESS, updatedAtMs = System.currentTimeMillis())
                } else {
                    ch
                }
            }
            val remainingChapters = current.chapters.filterNot { existing ->
                if (episodeId.isNotBlank() && existing.episodeId.isNotBlank()) {
                    existing.episodeId == episodeId
                } else {
                    existing.episodeNumber == episode.episodeNumber
                }
            }
            val sortedChapters = (remainingChapters + targetChapter).sortedWith(
                compareBy({ it.episodeNumber }, { it.sourceChapterId }, { it.episodeId })
            )
            val remainingOverrides = current.shotOverrides.filterNot { it.id.startsWith(idPrefix) }
            val sortedOverrides = (remainingOverrides + newClearOverrides).sortedWith(
                compareBy({ it.episodeNumber }, { it.shotIndex }, { it.updatedAtMs }, { it.id })
            )
            current.copy(
                chapters = sortedChapters,
                shotOverrides = sortedOverrides
            )
        }
        "已应用章首承接策略：${choice.label}"
    }
}

suspend fun DramaRepository.solidifyArcBaselineFromEpisode(
    projectId: String,
    episodeId: String,
    label: String = ""
): Result<ArcBaselineCheckpoint> = withContext(Dispatchers.IO) {
    runCatching {
        val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
        val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("章节不存在")
        val chars = dao.getCharacters(projectId).map { it.toDomain() }
        val summariesById = dao.getEpisodeSummaries(projectId).associateBy({ it.id }, { it.episodeNumber })
        val shotsByEp = dao.getProjectShots(projectId)
            .map { it.toDomain() }
            .groupBy { summariesById[it.episodeId] ?: 0 }
            .filterKeys { it in 1..episode.episodeNumber }
            .mapValues { (epNo, list) ->
                list.sortedBy { it.shotIndex }.map { shot: StoryboardShot ->
                    FoldShotMeta(shot.episodeId, epNo, shot.shotIndex, shot.characterIds, shot.sceneId)
                }
            }
        val (_, foldResult) = foldContinuityV2ForProject(
            projectId = projectId,
            genre = project.genre,
            upToEpisodeNumber = episode.episodeNumber,
            shotsByEpisode = shotsByEp,
            characters = chars
        ) ?: error("当前项目尚未启用 V2 连续性数据")
        val endStates = foldResult.episodeEndStates[episode.episodeNumber].orEmpty()
        val effectiveFrom = episode.episodeNumber + 1
        val checkpoint = ArcBaselineCheckpoint(
            id = "baseline_ep${episode.episodeNumber}_${System.currentTimeMillis()}",
            projectId = projectId,
            effectiveFromEpisode = effectiveFrom,
            sourceChapterId = episodeId,
            label = label.trim().ifBlank { "第${episode.episodeNumber}话末固化基线" },
            baselineStates = endStates,
            updatedAtMs = System.currentTimeMillis()
        )
        continuityV2Store.saveArcBaseline(projectId, checkpoint)
        checkpoint
    }
}

suspend fun DramaRepository.loadForeshadowings(projectId: String): List<ForeshadowingEntry> =
    withContext(Dispatchers.IO) {
        if (projectId.isBlank() || !continuityV2Store.hasSnapshot(projectId)) emptyList()
        else continuityV2Store.loadSnapshot(projectId).foreshadowings
    }

suspend fun DramaRepository.saveForeshadowing(
    projectId: String,
    entry: ForeshadowingEntry
): Result<List<ForeshadowingEntry>> = withContext(Dispatchers.IO) {
    runCatching {
        continuityV2Store.upsertForeshadowing(projectId, entry)
        continuityV2Store.loadSnapshot(projectId).foreshadowings
    }
}

suspend fun DramaRepository.proofreadEpisodeDialogue(
    projectId: String,
    episodeId: String
): List<ProofreadDialogueLine> = withContext(Dispatchers.IO) {
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: return@withContext emptyList()
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
    val chars = dao.getCharacters(projectId).map { it.toDomain() }
    val bundle = loadEpisodeContinuityV2(projectId, episodeId)
    val profiles = if (continuityV2Store.hasSnapshot(projectId)) {
        continuityV2Store.loadSnapshot(projectId).characterProfiles.associateBy { it.characterId }
    } else {
        emptyMap()
    }
    val extraBubblesByShotId = runCatching {
        loadChapterDirectionSettings(episodeId)
            .mapValues { it.value.extraBubbles }
            .filterValues { it.isNotEmpty() }
    }.getOrDefault(emptyMap())
    val priorCarryover = runCatching {
        val earlierEps = dao.getProjectEpisodes(projectId).map { it.toDomain() }
            .filter { it.episodeNumber < episode.episodeNumber }
            .sortedBy { it.episodeNumber }
        var acc: EpisodeContinuityCarryover? = null
        for (prevEp in earlierEps) {
            val prevShots = dao.getEpisodeShots(prevEp.id).map { it.toDomain() }
            acc = DialogueProofreader.extractEpisodeCarryover(prevShots, chars, priorCarryover = acc)
        }
        acc
    }.getOrNull()
    DialogueProofreader.proofreadChapter(
        episode = episode,
        shots = shots,
        characters = chars,
        characterProfiles = profiles,
        resolvedByShotIndex = bundle.resolvedByShotIndex,
        extraBubblesByShotId = extraBubblesByShotId,
        priorCarryover = priorCarryover
    )
}

suspend fun DramaRepository.loadSceneSpatialAnchors(projectId: String): List<SceneSpatialAnchor> =
    withContext(Dispatchers.IO) {
        if (projectId.isBlank() || !continuityV2Store.hasSnapshot(projectId)) emptyList()
        else continuityV2Store.loadSnapshot(projectId).sceneSpatialAnchors
    }

suspend fun DramaRepository.saveSceneSpatialAnchor(
    projectId: String,
    anchor: SceneSpatialAnchor
): Result<List<SceneSpatialAnchor>> = withContext(Dispatchers.IO) {
    runCatching {
        continuityV2Store.upsertSceneSpatialAnchor(projectId, anchor)
        continuityV2Store.loadSnapshot(projectId).sceneSpatialAnchors
    }
}

suspend fun DramaRepository.loadCharacterContinuityProfiles(projectId: String): List<CharacterContinuityProfile> =
    withContext(Dispatchers.IO) {
        if (projectId.isBlank() || !continuityV2Store.hasSnapshot(projectId)) emptyList()
        else continuityV2Store.loadSnapshot(projectId).characterProfiles
    }

suspend fun DramaRepository.saveCharacterContinuityProfile(
    projectId: String,
    profile: CharacterContinuityProfile
): Result<List<CharacterContinuityProfile>> = withContext(Dispatchers.IO) {
    runCatching {
        continuityV2Store.upsertCharacterProfile(projectId, profile)
        continuityV2Store.loadSnapshot(projectId).characterProfiles
    }
}

private data class SilentBreathingTrimPlan(
    val dbUpdates: List<StoryboardShot>,
    val sidecarUpdates: List<Pair<StoryboardShot, ShotImageSettings>>,
    val trimmedCount: Int
)

private fun applySilentBreathingSettings(prev: ShotImageSettings): ShotImageSettings =
    prev.copy(
        panelRhythm = if (prev.panelRhythm == WebtoonPanelRhythm.STANDARD) {
            WebtoonPanelRhythm.LONG_EMOTION
        } else {
            prev.panelRhythm
        },
        gutterTransition = if (prev.gutterTransition == WebtoonGutterTransition.DEFAULT) {
            WebtoonGutterTransition.BREATHING_WHITE
        } else {
            prev.gutterTransition
        }
    )

private fun buildSilentBreathingTrimPlan(
    shots: List<StoryboardShot>,
    suggestionById: Map<String, SilentBreathingCandidate>,
    settingsById: Map<String, ShotImageSettings>,
    now: Long
): SilentBreathingTrimPlan {
    val dbUpdates = mutableListOf<StoryboardShot>()
    val sidecarUpdates = mutableListOf<Pair<StoryboardShot, ShotImageSettings>>()
    var trimmedCount = 0
    for (shot in shots) {
        val cand = suggestionById[shot.id] ?: continue
        if (shot.hasActiveShotWork()) continue
        val nextDialogue = if (cand.clearDialogue) "" else shot.dialogue
        val nextNarration = if (cand.clearNarration) "" else shot.narration
        val updatedShot = shot.copy(
            dialogue = nextDialogue,
            narration = nextNarration,
            updatedAt = now
        )
        val prevSettings = settingsById[shot.id] ?: ShotImageSettings()
        val updatedSettings = applySilentBreathingSettings(prevSettings)
        if (updatedShot.dialogue != shot.dialogue || updatedShot.narration != shot.narration) {
            dbUpdates += updatedShot
        }
        if (updatedSettings != prevSettings) {
            sidecarUpdates += updatedShot to updatedSettings
        }
        trimmedCount++
    }
    return SilentBreathingTrimPlan(dbUpdates, sidecarUpdates, trimmedCount)
}

/**
 * 一键静默化精简呼吸格：仅清理 `WebtoonRhythmAuditor.buildSilentBreathingSuggestions`
 * 判定安全的短旁白/短叹词反应格，自动跳过已锁定分镜与长段核心对白，并将格高设为长留白。
 */
suspend fun DramaRepository.applySilentBreathingTrim(
    episodeId: String,
    candidateShotIds: Collection<String> = emptyList()
): Result<Int> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        episodeShotMutationLock(episodeId).withLock {
            lockedShotsMutex.withLock {
                val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
                if (shots.isEmpty()) return@withLock 0
                val lockedIds = getLockedShotIds()
                val settingsById = shots.associate { it.id to readShotImageSettings(it) }
                val allowFilter = candidateShotIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                val suggestions = WebtoonRhythmAuditor.buildSilentBreathingSuggestions(shots, settingsById)
                    .filter { cand ->
                        cand.shotId !in lockedIds && (allowFilter.isEmpty() || cand.shotId in allowFilter)
                    }
                if (suggestions.isEmpty()) return@withLock 0
                val plan = buildSilentBreathingTrimPlan(
                    shots = shots,
                    suggestionById = suggestions.associateBy { it.shotId },
                    settingsById = settingsById,
                    now = System.currentTimeMillis()
                )
                if (plan.trimmedCount == 0) return@withLock 0
                runInRoomTransaction {
                    if (plan.dbUpdates.isNotEmpty()) {
                        dao.upsertShots(plan.dbUpdates.map { it.toEntity() })
                    }
                    dao.invalidateEpisodeExport(episodeId)
                }
                plan.sidecarUpdates.forEach { (shot, updatedSettings) ->
                    writeShotImageSettings(shot, updatedSettings)
                }
                plan.trimmedCount
            }
        }
    }
}
