package com.huangguo.drama.data

import com.huangguo.drama.data.local.EpisodeSummaryRow
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.withScriptDetails
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.sync.withLock

internal suspend fun <T> DramaRepository.withScriptEditTransaction(block: suspend () -> T): T =
    lockedShotsMutex.withLock { requireRoomTransaction(block) }

/** Only load full text for the chapters actually used to construct the prompt. */
internal suspend fun DramaRepository.checkScriptInputs(
    project: DramaProject,
    characters: List<CharacterAsset>?,
    scenes: List<SceneAsset>?,
    summaries: List<EpisodeSummaryRow>? = null,
    sourceEpisodes: List<Episode> = emptyList()
) {
    check(dao.getProject(project.id)?.toDomain() == project &&
        (summaries == null || dao.getEpisodeSummaries(project.id) == summaries) &&
        sourceEpisodes.all { it.projectId == project.id && dao.getEpisode(it.id)?.toDomain() == it } &&
        (characters == null || dao.getCharacters(project.id).map { it.toDomain() } == characters) &&
        (scenes == null || dao.getScenes(project.id).map { it.toDomain() } == scenes)) {
        "生成期间项目、章节或素材已变更，已取消写入，请刷新重试"
    }
}

internal suspend fun DramaRepository.insertScriptAssets(
    projectId: String,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>
) {
    require(characters.all { it.projectId == projectId && it.id.isNotBlank() } &&
        scenes.all { it.projectId == projectId && it.id.isNotBlank() }) { "生成素材归属异常" }
    if (characters.isNotEmpty()) dao.insertImportedCharacters(characters.map { it.toEntity() })
    if (scenes.isNotEmpty()) dao.insertImportedScenes(scenes.map { it.toEntity() })
}

/** Call only after validating or reloading the character list in the same Room transaction. */
internal suspend fun DramaRepository.saveScriptCharacterChanges(
    projectId: String, existing: List<CharacterAsset>, changes: List<CharacterAsset>, scenes: List<SceneAsset>
) {
    val current = existing.associateBy { it.id }
    val (updates, additions) = changes.partition { it.id in current }
    insertScriptAssets(projectId, additions, scenes)
    val enriched = updates.mapNotNull { incoming ->
        val before = current.getValue(incoming.id)
        require(before.projectId == projectId && incoming.projectId == projectId && incoming.name == before.name) {
            "生成角色与现有角色不匹配"
        }
        before.withScriptDetails(incoming).takeUnless { it == before }?.toEntity()
    }
    if (enriched.isNotEmpty()) dao.upsertCharacters(enriched)
}

internal fun checkGeneratedShots(
    projectId: String, episodes: List<Episode>, shots: List<StoryboardShot>,
    characters: List<CharacterAsset>, scenes: List<SceneAsset>
) {
    val episodeIds = episodes.mapTo(hashSetOf()) { it.id }
    val characterIds = characters.mapTo(hashSetOf()) { it.id }
    val sceneIds = scenes.mapTo(hashSetOf()) { it.id }
    require(episodeIds.size == episodes.size && shots.distinctBy { it.id }.size == shots.size &&
        episodes.all { it.id.isNotBlank() && it.projectId == projectId } && shots.all {
        it.id.isNotBlank() && it.visualPrompt.isNotBlank() && it.projectId == projectId && it.episodeId in episodeIds &&
            characterIds.containsAll(it.characterIds) && (it.sceneId.isBlank() || it.sceneId in sceneIds)
    }) { "生成章节、分镜或素材引用归属异常" }
}

/** Append only: a generated ID collision must never replace an existing row, even in another project. */
suspend fun DramaRepository.appendScript(
    project: DramaProject,
    summaries: List<EpisodeSummaryRow>,
    episodes: List<Episode>,
    shots: List<StoryboardShot> = emptyList(),
    characters: List<CharacterAsset>? = null,
    scenes: List<SceneAsset>? = null,
    newCharacters: List<CharacterAsset> = emptyList(),
    newScenes: List<SceneAsset> = emptyList(),
    sourceEpisodes: List<Episode> = emptyList(),
    previousShots: List<StoryboardShot>? = null
) = withScriptEditTransaction {
    checkScriptInputs(project, characters, scenes, summaries, sourceEpisodes)
    if (previousShots != null) {
        require(sourceEpisodes.isNotEmpty()) { "校验上章分镜时必须提供 sourceEpisodes" }
        check(dao.getEpisodeShots(sourceEpisodes.last().id).map { it.toDomain() } == previousShots) {
            "续写期间上章分镜已变更，请重新生成"
        }
    }
    val lastNumber = summaries.maxOfOrNull { it.episodeNumber } ?: 0
    require(episodes.isNotEmpty() && episodes.all { it.episodeNumber > lastNumber } &&
        episodes.distinctBy { it.episodeNumber }.size == episodes.size) { "生成章节序号冲突" }
    checkGeneratedShots(project.id, episodes, shots, characters.orEmpty() + newCharacters, scenes.orEmpty() + newScenes)
    saveScriptCharacterChanges(project.id, characters.orEmpty(), newCharacters, newScenes)
    dao.insertImportedEpisodes(episodes.map { it.toEntity() })
    if (shots.isNotEmpty()) dao.insertImportedShots(shots.map { it.toEntity() })
    val latest = checkNotNull(dao.getProject(project.id))
    dao.upsertProject(latest.copy(updatedAt = System.currentTimeMillis()))
}
