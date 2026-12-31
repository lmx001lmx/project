@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package com.huangguo.drama.data

import com.huangguo.drama.data.ProjectBackupManager.IdentifierRemapResult
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.media.moveFileAtomically
import com.huangguo.drama.comic.COMIC_BIBLE_MEDIA_PREFIX
import com.huangguo.drama.comic.COMIC_MEDIA_PREFIX
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicProductionSettings
import com.huangguo.drama.comic.packComicBible
import com.huangguo.drama.comic.packComicChapters
import com.huangguo.drama.comic.restoreComicBible
import com.huangguo.drama.comic.restoreComicChapters

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal fun ProjectBackupManager.remapIdentifiersImpl(payload: ProjectBackupPayload): RemappedProjectBackup =
    remapIdentifiersInternal(payload).bundle

/** 任务归原工程所有；包括快照在内的副本不得恢复轮询或下载原任务。 */
private fun StoryboardShot.detachSourceTask(): StoryboardShot {
    val pending = hasActiveShotWork()
    return copy(
        status = if (pending) ShotStatus.DRAFT else status,
        progressPercent = if (pending) 0 else progressPercent,
        errorMessage = if (pending) "" else errorMessage,
        remoteTaskId = "",
        remotePollEndpoint = ""
    )
}

internal fun ProjectBackupManager.remapIdentifiersInternal(payload: ProjectBackupPayload): IdentifierRemapResult {
    payload.requireValidOwnership()
    val now = System.currentTimeMillis()
    val oldProjectId = payload.project.id
    val newProjectId = newId("proj")

    val characterIdMap = LinkedHashMap<String, String>(payload.characters.size)
    val remappedCharacters = payload.characters.map { character ->
        val mappedId = characterIdMap.getOrPut(character.id) { newId("char") }
        character.copy(
            id = mappedId,
            projectId = newProjectId
        )
    }

    val sceneIdMap = LinkedHashMap<String, String>(payload.scenes.size)
    val remappedScenes = payload.scenes.map { scene ->
        val mappedId = sceneIdMap.getOrPut(scene.id) { newId("scene") }
        scene.copy(
            id = mappedId,
            projectId = newProjectId
        )
    }

    val episodeIdMap = LinkedHashMap<String, String>(payload.episodes.size)
    val remappedEpisodes = payload.episodes.map { episode ->
        val mappedId = episodeIdMap.getOrPut(episode.id) { newId("ep") }
        episode.copy(
            id = mappedId,
            projectId = newProjectId,
            sourceNovelText = episode.sourceNovelText
        )
    }

    val shotIdMap = LinkedHashMap<String, String>(payload.shots.size)
    val remappedShots = payload.shots.map { shot ->
        val mappedEpisodeId = episodeIdMap.getValue(shot.episodeId)
        val mappedShotId = shotIdMap.getOrPut(shot.id) { newId("shot") }
        val mappedCharacterIds = shot.characterIds
            .mapNotNull { oldCharId -> characterIdMap[oldCharId] }
            .distinct()
        val mappedSceneId = if (shot.sceneId.isBlank()) {
            ""
        } else {
            sceneIdMap[shot.sceneId].orEmpty()
        }
        shot.detachSourceTask().copy(
            id = mappedShotId,
            projectId = newProjectId,
            episodeId = mappedEpisodeId,
            characterIds = mappedCharacterIds,
            sceneId = mappedSceneId,
            narration = shot.narration,
            updatedAt = shot.updatedAt
        )
    }

    val remappedProject = payload.project.copy(
        id = newProjectId,
        title = payload.project.title.ifBlank { "导入漫画" },
        aspectRatio = payload.project.aspectRatio.ifBlank { ComicAspectRatio.LANDSCAPE_16_9.ratio },
        storyBibleNotes = payload.project.storyBibleNotes,
        updatedAt = now
    )

    val bundle = RemappedProjectBackup(
        project = remappedProject,
        characters = remappedCharacters,
        scenes = remappedScenes,
        episodes = remappedEpisodes,
        shots = remappedShots,
        archiveVersion = payload.archiveVersion,
        sourceProjectId = oldProjectId,
        sidecar = SidecarRestorePayload(archiveVersion = payload.archiveVersion)
    )
    return IdentifierRemapResult(
        bundle = bundle,
        oldProjectId = oldProjectId,
        newProjectId = newProjectId,
        characterIdMap = characterIdMap,
        episodeIdMap = episodeIdMap,
        shotIdMap = shotIdMap,
        sceneIdMap = sceneIdMap
    )
}

internal fun ProjectBackupManager.rewriteMoodboardPath(raw: String, rewrite: (String) -> String): String {
    val obj = backupJson.parseToJsonElement(raw) as? JsonObject ?: error("工程包风格设置格式无效")
    val path = (obj["moodboardLocalPath"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return raw
    return JsonObject(obj + ("moodboardLocalPath" to JsonPrimitive(rewrite(path)))).toString()
}

internal fun ProjectBackupManager.rewriteGlossaryForExport(
    rawGlossaryJson: String,
    packIntro: (String) -> String?,
    packOutro: (String) -> String?
): String {
    val element = try {
        backupJson.parseToJsonElement(rawGlossaryJson)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return rawGlossaryJson
    }
    val obj = element as? JsonObject ?: return rawGlossaryJson
    val rewritten = buildJsonObject {
        for ((key, value) in obj) {
            val primitive = value as? JsonPrimitive
            val strVal = if (primitive != null && primitive.isString) primitive.content else null
            val updated = when (key) {
                "introVideoPath" -> {
                    val packed = strVal?.let { packIntro(it) }
                    if (packed != null) JsonPrimitive(packed) else value
                }
                "outroVideoPath" -> {
                    val packed = strVal?.let { packOutro(it) }
                    if (packed != null) JsonPrimitive(packed) else value
                }
                else -> value
            }
            put(key, updated)
        }
    }
    return backupJson.encodeToString(JsonObject.serializer(), rewritten)
}

internal fun ProjectBackupManager.rewriteGlossaryForImport(
    rawGlossaryJson: String,
    resolveSidecarFile: (String) -> File?,
    fallbackIntroFile: File?,
    fallbackOutroFile: File?
): String {
    val element = try {
        backupJson.parseToJsonElement(rawGlossaryJson)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return rawGlossaryJson
    }
    val obj = element as? JsonObject ?: return rawGlossaryJson
    val rewritten = buildJsonObject {
        for ((key, value) in obj) {
            val primitive = value as? JsonPrimitive
            val strVal = if (primitive != null && primitive.isString) primitive.content else null
            val updated = when (key) {
                "introVideoPath" -> {
                    val restored = strVal?.let { resolveSidecarFile(it) } ?: fallbackIntroFile
                    require(restored != null || strVal.isNullOrBlank() || strVal.startsWith("https://", true) ||
                        strVal.startsWith("http://", true)) { "工程包缺少片头或片尾：$strVal" }
                    if (restored != null) JsonPrimitive(restored.absolutePath) else value
                }
                "outroVideoPath" -> {
                    val restored = strVal?.let { resolveSidecarFile(it) } ?: fallbackOutroFile
                    require(restored != null || strVal.isNullOrBlank() || strVal.startsWith("https://", true) ||
                        strVal.startsWith("http://", true)) { "工程包缺少片头或片尾：$strVal" }
                    if (restored != null) JsonPrimitive(restored.absolutePath) else value
                }
                else -> value
            }
            put(key, updated)
        }
    }
    return backupJson.encodeToString(JsonObject.serializer(), rewritten)
}

internal fun ProjectBackupManager.remapCostLedgerLine(
    rawLine: String,
    oldProjectId: String,
    newProjectId: String,
    episodeIdMap: Map<String, String>,
    shotIdMap: Map<String, String>
): String? {
    val trimmed = rawLine.trim()
    if (trimmed.isEmpty()) return null
    val element = try {
        compactJson.parseToJsonElement(trimmed)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return trimmed
    }
    val obj = element as? JsonObject ?: return trimmed
    val remapped = buildJsonObject {
        val originalId = (obj["id"] as? JsonPrimitive)?.content.orEmpty()
        put("id", JsonPrimitive(originalId.ifBlank { legacyLedgerId(obj) }))
        for ((key, value) in obj) {
            if (key in setOf("id", "historicalCopy", "reservationId", "operationId")) continue
            val primitive = value as? JsonPrimitive
            val strVal = if (primitive != null && primitive.isString) primitive.content else null
            val updated = when (key) {
                "shotId" -> {
                    val mapped = strVal?.let { shotIdMap[it] }
                    if (mapped != null) JsonPrimitive(mapped) else value
                }
                "episodeId" -> {
                    val mapped = strVal?.let { episodeIdMap[it] }
                    if (mapped != null) JsonPrimitive(mapped) else value
                }
                "projectId" -> {
                    if (strVal != null && (strVal == oldProjectId || oldProjectId.isBlank())) {
                        JsonPrimitive(newProjectId)
                    } else {
                        value
                    }
                }
                else -> value
            }
            put(key, updated)
        }
    }
    return compactJson.encodeToString(JsonObject.serializer(), remapped)
}

internal fun ProjectBackupManager.remapReviewNotesJson(
    rawReviewNotesJson: String,
    newProjectId: String,
    episodeIdMap: Map<String, String>,
    shotIdMap: Map<String, String>
): String? {
    val trimmed = rawReviewNotesJson.trim()
    if (trimmed.isEmpty()) return null
    val array = backupJson.parseToJsonElement(trimmed) as? JsonArray ?: error("工程包分镜批注格式无效")
    val remappedItems = ArrayList<JsonObject>(array.size)
    for (item in array) {
        val obj = item as? JsonObject ?: error("工程包分镜批注格式无效")
        val oldShotId = (obj["shotId"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val mappedShotId = oldShotId?.let { shotIdMap[it] } ?: continue
        val remappedObj = buildJsonObject {
            for ((key, value) in obj) {
                val primitive = value as? JsonPrimitive
                val strVal = if (primitive != null && primitive.isString) primitive.content else null
                val updated = when (key) {
                    "id" -> JsonPrimitive(UUID.randomUUID().toString())
                    "shotId" -> JsonPrimitive(mappedShotId)
                    "episodeId" -> {
                        val mapped = strVal?.trim()?.let { episodeIdMap[it] }
                        if (mapped != null) JsonPrimitive(mapped) else value
                    }
                    "projectId" -> JsonPrimitive(newProjectId)
                    else -> value
                }
                put(key, updated)
            }
        }
        remappedItems.add(remappedObj)
    }
    if (remappedItems.isEmpty()) return null
    return backupJson.encodeToString(JsonArray.serializer(), JsonArray(remappedItems))
}

/**
 * 合并导入的自定义画面预设 JSON 与现有预设 JSON：
 * 保留全部现有预设，按 id（缺省按 name）去重后追加新导入预设。
 * 支持顶层 JsonArray 或包含 presets/items 数组的 JsonObject。
 */
internal fun ProjectBackupManager.mergePromptPresetsJsonImpl(existingJson: String?, importedJson: String?): String? {
    val cleanExisting = existingJson?.trim()?.takeIf { it.isNotEmpty() }
    val cleanImported = importedJson?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanImported == null) return cleanExisting
    if (cleanExisting == null) return cleanImported

    val existingElem = try {
        backupJson.parseToJsonElement(cleanExisting)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return cleanExisting
    }
    val importedElem = try {
        backupJson.parseToJsonElement(cleanImported)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return cleanExisting
    }

    fun extractPresetKey(element: JsonElement): String? {
        val obj = element as? JsonObject ?: return null
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (!id.isNullOrEmpty()) return "id:$id"
        val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (!name.isNullOrEmpty()) return "name:${name.lowercase(Locale.US)}"
        return null
    }

    fun mergeArrays(base: JsonArray, incoming: JsonArray): JsonArray {
        val merged = ArrayList<JsonElement>(base.size + incoming.size)
        val seenKeys = HashSet<String>()
        for (item in base) {
            merged.add(item)
            extractPresetKey(item)?.let { seenKeys.add(it) }
        }
        for (item in incoming) {
            val key = extractPresetKey(item)
            if (key == null || seenKeys.add(key)) {
                merged.add(item)
            }
        }
        return JsonArray(merged)
    }

    if (existingElem is JsonArray && importedElem is JsonArray) {
        return backupJson.encodeToString(JsonArray.serializer(), mergeArrays(existingElem, importedElem))
    }
    if (existingElem is JsonObject && importedElem is JsonObject) {
        val arrayKey = when {
            existingElem["presets"] is JsonArray && importedElem["presets"] is JsonArray -> "presets"
            existingElem["items"] is JsonArray && importedElem["items"] is JsonArray -> "items"
            else -> null
        }
        if (arrayKey != null) {
            val mergedArr = mergeArrays(
                existingElem[arrayKey] as JsonArray,
                importedElem[arrayKey] as JsonArray
            )
            val mergedObj = buildJsonObject {
                for ((k, v) in existingElem) {
                    put(k, if (k == arrayKey) mergedArr else v)
                }
            }
            return backupJson.encodeToString(JsonObject.serializer(), mergedObj)
        }
    }
    return cleanExisting
}

internal fun ProjectBackupManager.remapContinuityStateJson(
    rawContinuityJson: String,
    oldProjectId: String,
    newProjectId: String,
    characterIdMap: Map<String, String>,
    episodeIdMap: Map<String, String>,
    shotIdMap: Map<String, String>
): String? {
    ContinuityStateStore.parseArchiveEntries(rawContinuityJson, oldProjectId)
    val element = backupJson.parseToJsonElement(rawContinuityJson)
    val remapped = remapJsonElementIds(
        element = element,
        oldProjectId = oldProjectId,
        newProjectId = newProjectId,
        characterIdMap = characterIdMap,
        episodeIdMap = episodeIdMap,
        shotIdMap = shotIdMap,
        remapMapKeys = false
    )
    return backupJson.encodeToString(JsonElement.serializer(), remapped)
}

internal fun ProjectBackupManager.remapContinuityLedgerJson(
    rawLedgerJson: String,
    oldProjectId: String,
    newProjectId: String,
    characterIdMap: Map<String, String>,
    episodeIdMap: Map<String, String>,
    shotIdMap: Map<String, String>
): String? {
    ContinuityStateStore.parseArchiveEntries(rawLedgerJson, oldProjectId)
    val element = backupJson.parseToJsonElement(rawLedgerJson)
    val remapped = remapJsonElementIds(
        element = element,
        oldProjectId = oldProjectId,
        newProjectId = newProjectId,
        characterIdMap = characterIdMap,
        episodeIdMap = episodeIdMap,
        shotIdMap = shotIdMap,
        remapMapKeys = true
    )
    return backupJson.encodeToString(JsonElement.serializer(), remapped)
}

internal fun ProjectBackupManager.remapCharacterVoiceSpeedsJson(
    rawVoiceSpeedsJson: String,
    oldProjectId: String,
    newProjectId: String,
    characterIdMap: Map<String, String>
): String? {
    val trimmed = rawVoiceSpeedsJson.trim()
    if (trimmed.isEmpty()) return null
    val element = try {
        backupJson.parseToJsonElement(trimmed)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return trimmed
    }
    val remapped = remapJsonElementIds(
        element = element,
        oldProjectId = oldProjectId,
        newProjectId = newProjectId,
        characterIdMap = characterIdMap,
        episodeIdMap = emptyMap(),
        shotIdMap = emptyMap(),
        remapMapKeys = true
    )
    return backupJson.encodeToString(JsonElement.serializer(), remapped)
}

internal fun ProjectBackupManager.remapEpisodeSnapshotsJson(
    rawSnapshotsJson: String,
    oldProjectId: String,
    newProjectId: String,
    characterIdMap: Map<String, String>,
    episodeIdMap: Map<String, String>,
    shotIdMap: MutableMap<String, String>,
    sceneIdMap: Map<String, String> = emptyMap(),
    restoreAsset: (String) -> String = { it }
): String? {
    val trimmed = rawSnapshotsJson.trim()
    if (trimmed.isEmpty()) return null
    val element = try {
        backupJson.parseToJsonElement(trimmed)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return trimmed
    }
    val snapshots = if (element is JsonArray) element else listOf(element)
    val remapped = snapshots.map { raw ->
        val snapshot = backupJson.decodeFromJsonElement(EpisodeSnapshot.serializer(), raw)
        require(snapshot.projectId == oldProjectId) { "快照或镜头版本归属不符" }
        val episodeId = requireNotNull(episodeIdMap[snapshot.episodeId]) { "快照章节不存在" }
        // 先分配历史镜头 ID；快照里的版本可能已不在当前分镜表中。
        val shots = snapshot.shots.map { record ->
            require(record.id.isNotBlank() && record.projectId == oldProjectId && record.episodeId == snapshot.episodeId) {
                "快照镜头不属于当前章节"
            }
            val shot = record.toStoryboardShot().detachSourceTask()
            val restoredSfxCue = record.sfxCue
                .split("+")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" + ") { token -> restoreAsset(token).ifBlank { token } }
            SnapshotShotRecord.fromShot(shot.copy(
                id = shotIdMap.getOrPut(shot.id) { newId("shot") },
                projectId = newProjectId,
                episodeId = episodeId,
                characterIds = shot.characterIds.mapNotNull { characterIdMap[it] },
                sceneId = sceneIdMap[shot.sceneId].orEmpty(),
                keyframeLocalPath = restoreAsset(shot.keyframeLocalPath)
            )).copy(
                sfxCue = restoredSfxCue,
                transitionType = record.transitionType,
                trimStartMs = record.trimStartMs,
                trimEndMs = record.trimEndMs,
                audioOffsetMs = record.audioOffsetMs
            )
        }
        snapshot.copy(id = newId("snap"), projectId = newProjectId, episodeId = episodeId, shots = shots)
    }
    return EpisodeSnapshotStore.encodeSnapshotsJson(remapped)
}

internal fun ProjectBackupManager.rewriteSnapshotMediaPaths(
    rawSnapshotsJson: String,
    packAsset: (String, String) -> String
): String {
    val element = runCatching { backupJson.parseToJsonElement(rawSnapshotsJson) }.getOrNull() ?: return rawSnapshotsJson
    fun rewriteSnapshot(snapshot: JsonElement): JsonElement {
        val obj = snapshot as? JsonObject ?: return snapshot
        return buildJsonObject {
            for ((key, value) in obj) {
                if (key == "shots" && value is JsonArray) {
                    put(key, JsonArray(value.map { shot ->
                        val shotObj = shot as? JsonObject ?: return@map shot
                        val id = (shotObj["id"] as? JsonPrimitive)?.content.orEmpty()
                        buildJsonObject {
                            for ((shotKey, shotValue) in shotObj) {
                                if (shotKey == "sfxCue" && shotValue is JsonPrimitive && shotValue.isString) {
                                    put(shotKey, JsonPrimitive(shotValue.content.split("+").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" + ") {
                                        packAsset(it, "snapshot_${sanitizeFileSegment(id)}_sfx")
                                    }))
                                } else if (shotKey in SNAPSHOT_MEDIA_PATH_KEYS && shotValue is JsonPrimitive && shotValue.isString) {
                                    put(shotKey, JsonPrimitive(packAsset(shotValue.content, "snapshot_${sanitizeFileSegment(id)}_$shotKey")))
                                } else put(shotKey, shotValue)
                            }
                        }
                    }))
                } else put(key, value)
            }
        }
    }
    val rewritten = when (element) {
        is JsonArray -> JsonArray(element.map(::rewriteSnapshot))
        is JsonObject -> rewriteSnapshot(element)
        else -> element
    }
    return backupJson.encodeToString(JsonElement.serializer(), rewritten)
}

private val SNAPSHOT_MEDIA_PATH_KEYS = setOf(
    "keyframeLocalPath"
)

internal fun ProjectBackupManager.remapProjectScopedSidecarJson(
    rawJson: String,
    oldProjectId: String,
    newProjectId: String
): String? {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) return null
    val element = try {
        backupJson.parseToJsonElement(trimmed)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return trimmed
    }
    val remapped = remapJsonElementIds(
        element = element,
        oldProjectId = oldProjectId,
        newProjectId = newProjectId,
        characterIdMap = emptyMap(),
        episodeIdMap = emptyMap(),
        shotIdMap = emptyMap(),
        remapMapKeys = true
    )
    return backupJson.encodeToString(JsonElement.serializer(), remapped)
}

internal fun ProjectBackupManager.rewriteCharacterVariantsForExport(
    rawVariantsJson: String,
    packAsset: (rawPath: String, prefix: String) -> String
): String {
    val element = try {
        backupJson.parseToJsonElement(rawVariantsJson)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return rawVariantsJson
    }
    var variantIndex = 0
    fun rewriteElement(el: JsonElement): JsonElement = when (el) {
        is JsonObject -> {
            val idVal = (el["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
            val variantTag = sanitizeFileSegment(idVal).ifBlank { "v${variantIndex++}" }
            buildJsonObject {
                for ((key, value) in el) {
                    if (key == "localImagePath") {
                        val primitive = value as? JsonPrimitive
                        val strVal = if (primitive != null && primitive.isString) primitive.content else null
                        val packed = strVal?.takeIf { it.isNotBlank() }?.let {
                            packAsset(it, "char_variant_$variantTag")
                        }
                        put(key, if (packed != null) JsonPrimitive(packed) else value)
                    } else {
                        put(key, rewriteElement(value))
                    }
                }
            }
        }
        is JsonArray -> JsonArray(el.map { rewriteElement(it) })
        else -> el
    }
    return backupJson.encodeToString(JsonElement.serializer(), rewriteElement(element))
}

internal fun ProjectBackupManager.remapCharacterVariantsJson(
    rawVariantsJson: String,
    oldProjectId: String,
    newProjectId: String,
    characterIdMap: Map<String, String>,
    episodeIdMap: Map<String, String>,
    shotIdMap: Map<String, String>,
    restoreAsset: (String) -> String = { it }
): String? {
    val trimmed = rawVariantsJson.trim()
    if (trimmed.isEmpty()) return null
    val element = try {
        backupJson.parseToJsonElement(trimmed)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return trimmed
    }
    val remapped = remapJsonElementIds(
        element = element,
        oldProjectId = oldProjectId,
        newProjectId = newProjectId,
        characterIdMap = characterIdMap,
        episodeIdMap = episodeIdMap,
        shotIdMap = shotIdMap,
        remapMapKeys = true
    )
    fun restoreLocalImagePaths(el: JsonElement): JsonElement = when (el) {
        is JsonObject -> buildJsonObject {
            for ((key, value) in el) {
                if (key == "localImagePath") {
                    val primitive = value as? JsonPrimitive
                    val strVal = if (primitive != null && primitive.isString) primitive.content else null
                    val restored = strVal?.takeIf { it.isNotBlank() }?.let { restoreAsset(it) }
                    put(key, if (restored != null) JsonPrimitive(restored) else value)
                } else {
                    put(key, restoreLocalImagePaths(value))
                }
            }
        }
        is JsonArray -> JsonArray(el.map { restoreLocalImagePaths(it) })
        else -> el
    }
    return backupJson.encodeToString(JsonElement.serializer(), restoreLocalImagePaths(remapped))
}

internal fun ProjectBackupManager.remapProjectArcJson(
    rawArcJson: String,
    oldProjectId: String,
    newProjectId: String,
    episodeIdMap: Map<String, String>
): String? {
    val trimmed = rawArcJson.trim()
    if (trimmed.isEmpty()) return null
    val element = try {
        backupJson.parseToJsonElement(trimmed)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return trimmed
    }
    val remapped = remapJsonElementIds(
        element = element,
        oldProjectId = oldProjectId,
        newProjectId = newProjectId,
        characterIdMap = emptyMap(),
        episodeIdMap = episodeIdMap,
        shotIdMap = emptyMap(),
        remapMapKeys = true
    )
    return backupJson.encodeToString(JsonElement.serializer(), remapped)
}

internal fun ProjectBackupManager.remapShotSfxMixJson(
    rawSfxMixJson: String,
    oldProjectId: String,
    newProjectId: String,
    shotIdMap: Map<String, String>
): String? {
    val trimmed = rawSfxMixJson.trim()
    if (trimmed.isEmpty()) return null
    val element = try {
        backupJson.parseToJsonElement(trimmed)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return trimmed
    }
    val remapped = remapJsonElementIds(
        element = element,
        oldProjectId = oldProjectId,
        newProjectId = newProjectId,
        characterIdMap = emptyMap(),
        episodeIdMap = emptyMap(),
        shotIdMap = shotIdMap,
        remapMapKeys = true
    )
    return backupJson.encodeToString(JsonElement.serializer(), remapped)
}

private fun ProjectBackupManager.remapJsonElementIds(
    element: JsonElement,
    oldProjectId: String,
    newProjectId: String,
    characterIdMap: Map<String, String>,
    episodeIdMap: Map<String, String>,
    shotIdMap: Map<String, String>,
    remapMapKeys: Boolean,
    sceneIdMap: Map<String, String> = emptyMap()
): JsonElement = when (element) {
    is JsonObject -> buildJsonObject {
        for ((rawKey, value) in element) {
            val mappedKey = if (remapMapKeys) {
                characterIdMap[rawKey]
                    ?: characterIdMap[rawKey.trim()]
                    ?: episodeIdMap[rawKey]
                    ?: shotIdMap[rawKey]
                    ?: sceneIdMap[rawKey]
                    ?: if (rawKey == oldProjectId && oldProjectId.isNotBlank()) newProjectId else rawKey
            } else {
                rawKey
            }
            val primitive = value as? JsonPrimitive
            val strVal = if (primitive != null && primitive.isString) primitive.content else null
            val updatedValue = when (rawKey) {
                "projectId" -> JsonPrimitive(newProjectId)
                "episodeId" -> {
                    val mapped = strVal?.trim()?.let { episodeIdMap[it] }
                    if (mapped != null) JsonPrimitive(mapped) else value
                }
                "characterId" -> {
                    val mapped = strVal?.trim()?.let { characterIdMap[it] }
                    if (mapped != null) JsonPrimitive(mapped) else value
                }
                "characterIds" -> {
                    val arr = value as? JsonArray
                    if (arr != null && characterIdMap.isNotEmpty()) {
                        JsonArray(arr.map { item ->
                            val p = item as? JsonPrimitive
                            val s = if (p != null && p.isString) p.content.trim() else null
                            val mapped = s?.let { characterIdMap[it] }
                            if (mapped != null) JsonPrimitive(mapped) else item
                        })
                    } else {
                        value
                    }
                }
                "sceneId" -> {
                    val mapped = strVal?.trim()?.let { sceneIdMap[it] }
                    if (mapped != null) JsonPrimitive(mapped) else value
                }
                "shotId" -> {
                    val mapped = strVal?.trim()?.let { shotIdMap[it] }
                    if (mapped != null) JsonPrimitive(mapped) else value
                }
                "boundShotIds" -> {
                    val arr = value as? JsonArray
                    if (arr != null && shotIdMap.isNotEmpty()) {
                        JsonArray(arr.map { item ->
                            val p = item as? JsonPrimitive
                            val s = if (p != null && p.isString) p.content.trim() else null
                            val mapped = s?.let { shotIdMap[it] }
                            if (mapped != null) JsonPrimitive(mapped) else item
                        })
                    } else {
                        value
                    }
                }
                "episodeIds" -> {
                    val arr = value as? JsonArray
                    if (arr != null && episodeIdMap.isNotEmpty()) {
                        JsonArray(arr.map { item ->
                            val p = item as? JsonPrimitive
                            val s = if (p != null && p.isString) p.content.trim() else null
                            val mapped = s?.let { episodeIdMap[it] }
                            if (mapped != null) JsonPrimitive(mapped) else item
                        })
                    } else {
                        value
                    }
                }
                else -> remapJsonElementIds(
                    element = value,
                    oldProjectId = oldProjectId,
                    newProjectId = newProjectId,
                    characterIdMap = characterIdMap,
                    episodeIdMap = episodeIdMap,
                    shotIdMap = shotIdMap,
                    remapMapKeys = remapMapKeys,
                    sceneIdMap = sceneIdMap
                )
            }
            put(mappedKey, updatedValue)
        }
    }
    is JsonArray -> JsonArray(
        element.map { item ->
            remapJsonElementIds(
                element = item,
                oldProjectId = oldProjectId,
                newProjectId = newProjectId,
                characterIdMap = characterIdMap,
                episodeIdMap = episodeIdMap,
                shotIdMap = shotIdMap,
                remapMapKeys = remapMapKeys,
                sceneIdMap = sceneIdMap
            )
        }
    )
    else -> element
}
