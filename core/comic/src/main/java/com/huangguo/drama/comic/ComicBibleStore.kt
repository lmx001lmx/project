package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.withLock

@Serializable
data class ComicCharacterOutfit(
    val id: String,
    val name: String,
    val wardrobePrompt: String = "",
    val referenceImagePath: String = "",
    val scope: String = ""
)

@Serializable
data class ComicCharacterBibleEntry(
    val characterName: String,
    val hairSpec: String = "",
    val eyeSpec: String = "",
    val bodyAndFeatures: String = "",
    val activeOutfitId: String = "",
    val outfits: List<ComicCharacterOutfit> = emptyList(),
    val expressionTags: List<String> = emptyList(),
    val frontPortraitPath: String = "",
    val sidePortraitPath: String = "",
    val backPortraitPath: String = "",
    val pinnedSeed: Long? = null,
    val locked: Boolean = true,
    /** 独立头部肖像槽位（专供半褪/全褪镜头防全身穿衣定妆照压过提示词）。 */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val headshotImagePath: String = "",
    /** 独立居家/睡衣参考槽位（供 OUTERWEAR_REMOVED / 居家亲密场次优先匹配）。 */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val loungewearPortraitPath: String = ""
) {
    fun activeOutfit(): ComicCharacterOutfit? =
        outfits.firstOrNull { it.id == activeOutfitId } ?: outfits.firstOrNull()

    fun defaultOutfit(): ComicCharacterOutfit? = activeOutfit()?.takeIf { it.scope.isBlank() }
        ?: outfits.firstOrNull { it.scope.isBlank() }

    fun primaryPortraitPath(): String =
        activeOutfit()?.referenceImagePath?.trim()?.takeIf { it.isNotEmpty() }
            ?: frontPortraitPath.trim().takeIf { it.isNotEmpty() }
            ?: sidePortraitPath.trim().takeIf { it.isNotEmpty() }
            ?: backPortraitPath.trim()

    /**
     * Drawing references: include the currently active outfit image alongside front/side/back
     * turnaround portraits. Non-active outfits must never leak into generation references.
     */
    fun allReferencePaths(): List<String> = buildList {
        activeOutfit()?.referenceImagePath?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
        frontPortraitPath.trim().takeIf { it.isNotEmpty() }?.let(::add)
        sidePortraitPath.trim().takeIf { it.isNotEmpty() }?.let(::add)
        backPortraitPath.trim().takeIf { it.isNotEmpty() }?.let(::add)
    }.distinct()

    /**
     * 按褪衣/居家状态智能优选参考图槽位：
     * - 半褪/全褪优先返回独立 headshotImagePath，阻断穿衣全身立绘污染；
     * - OUTERWEAR_REMOVED / 居家场次优先返回 loungewearPortraitPath。
     */
    fun preferredReferencePaths(
        wardrobeState: String = "",
        isLoungewearContext: Boolean = false
    ): List<String> {
        val ws = wardrobeState.trim().uppercase()
        val head = headshotImagePath.trim()
        val lounge = loungewearPortraitPath.trim()
        if (ws == "INNERWEAR_HALF_OFF" || ws == "FULLY_UNDRESSED_DRAPED" || ws == "FULLY_UNDRESSED") {
            if (head.isNotEmpty()) return listOf(head)
        }
        if ((ws == "OUTERWEAR_REMOVED" || isLoungewearContext) && lounge.isNotEmpty()) {
            return buildList {
                add(lounge)
                if (head.isNotEmpty()) add(head)
            }.distinct()
        }
        return allReferencePaths()
    }

    /**
     * All stored media paths used for retention/protection, including every outfit and portrait.
     */
    fun allStoredReferencePaths(): List<String> = buildList {
        headshotImagePath.trim().takeIf { it.isNotEmpty() }?.let(::add)
        loungewearPortraitPath.trim().takeIf { it.isNotEmpty() }?.let(::add)
        activeOutfit()?.referenceImagePath?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
        frontPortraitPath.trim().takeIf { it.isNotEmpty() }?.let(::add)
        sidePortraitPath.trim().takeIf { it.isNotEmpty() }?.let(::add)
        backPortraitPath.trim().takeIf { it.isNotEmpty() }?.let(::add)
        outfits.forEach { it.referenceImagePath.trim().takeIf { p -> p.isNotEmpty() }?.let(::add) }
    }.distinct()

    fun buildConsistencyAnchor(includeWardrobe: Boolean = true): String = buildList {
        hairSpec.trim().takeIf { it.isNotEmpty() }?.let { add("发型：$it") }
        eyeSpec.trim().takeIf { it.isNotEmpty() }?.let { add("瞳色：$it") }
        bodyAndFeatures.trim().takeIf { it.isNotEmpty() }?.let { add("特征：$it") }
        if (includeWardrobe) {
            activeOutfit()?.let { outfit ->
                val desc = outfit.wardrobePrompt.trim().ifBlank { outfit.name.trim() }
                if (desc.isNotEmpty()) add("当前造型[$desc]")
            }
        }
        if (expressionTags.isNotEmpty()) {
            add("常见神态：${expressionTags.take(3).joinToString("、")}")
        }
    }.joinToString("，")
}

@Serializable
data class ComicSceneBibleEntry(
    val sceneName: String,
    val layoutSpec: String = "",
    val timeAndWeather: String = "",
    val propsList: List<String> = emptyList(),
    val lightingAnchors: String = "",
    val primaryRefPath: String = "",
    val alternateAnglePaths: List<String> = emptyList(),
    val locked: Boolean = true
) {
    fun allReferencePaths(): List<String> = buildList {
        primaryRefPath.trim().takeIf { it.isNotEmpty() }?.let(::add)
        alternateAnglePaths.forEach { it.trim().takeIf { p -> p.isNotEmpty() }?.let(::add) }
    }.distinct()

    fun buildSceneAnchor(): String = buildList {
        layoutSpec.trim().takeIf { it.isNotEmpty() }?.let { add("空间布局：$it") }
        timeAndWeather.trim().takeIf { it.isNotEmpty() }?.let { add("时段气候：$it") }
        lightingAnchors.trim().takeIf { it.isNotEmpty() }?.let { add("光影色彩：$it") }
        if (propsList.isNotEmpty()) add("关键道具：${propsList.joinToString("、")}")
    }.joinToString("，")
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ComicBibleState(
    val projectId: String,
    val seriesSeed: Long? = null,
    val characters: List<ComicCharacterBibleEntry> = emptyList(),
    val scenes: List<ComicSceneBibleEntry> = emptyList(),
    val updatedAtMs: Long = 0L,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val excludedCharacterNames: Set<String> = emptySet(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val excludedSceneNames: Set<String> = emptySet(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val props: List<ComicProp> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val stylePacks: List<ComicStylePack> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val usePreviousPanel: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val compareVisionReferences: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val useCrossChapterReference: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val maxReferenceImages: Int = DEFAULT_MAX_REFERENCE_IMAGES,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val harmonizeSameSceneTone: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cloudSafetyTier: com.huangguo.drama.domain.model.WebtoonCloudSafetyTier? = null
) {
    companion object {
        /** 默认 6 张以容纳「画风(1) + 双人/三人角色(2–3) + 上一格(1) + 场景(1)」，避免双人戏静默裁掉场景图。 */
        const val DEFAULT_MAX_REFERENCE_IMAGES: Int = 6
        const val MAX_REFERENCE_IMAGES_LIMIT: Int = 10
    }

    fun effectiveMaxReferenceImages(): Int = maxReferenceImages.coerceIn(0, MAX_REFERENCE_IMAGES_LIMIT)
    fun withoutCharacter(name: String): ComicBibleState {
        val key = name.trim().lowercase(Locale.ROOT)
        return copy(
            characters = characters.filterNot { it.characterName.trim().lowercase(Locale.ROOT) == key },
            excludedCharacterNames = excludedCharacterNames + key
        )
    }

    fun withoutScene(name: String): ComicBibleState {
        val key = name.trim().lowercase(Locale.ROOT)
        return copy(
            scenes = scenes.filterNot { it.sceneName.trim().lowercase(Locale.ROOT) == key },
            excludedSceneNames = excludedSceneNames + key
        )
    }

    fun allMediaPaths(): Set<String> = buildSet {
        props.map { it.referenceImagePath.trim() }.filter(String::isNotEmpty).forEach(::add)
        stylePacks.flatMap { it.images }.map(String::trim).filter(String::isNotEmpty).forEach(::add)
        characters.forEach { entry -> entry.allStoredReferencePaths().forEach(::add) }
        scenes.forEach { entry -> entry.allReferencePaths().forEach(::add) }
    }
}

class CorruptedComicBibleException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * 项目级漫画角色/场景一致性视觉圣经文件存储。
 * 保存在 `agent_comics/<projectId>/comic_bible.json`。
 */
class ComicBibleStore(private val rootFilesDir: File) {

    private val comicsRootDir = File(rootFilesDir, "agent_comics")
    // An editable bundle installs chapter files and the reference library as one transaction.
    private val lock = ComicBookStore.rootLock(comicsRootDir)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
        prettyPrint = true
    }

    fun loadBible(projectId: String): ComicBibleState? = archiveBible(projectId)

    /** A damaged reference library must not silently produce an incomplete backup. */
    fun archiveBible(projectId: String): ComicBibleState? = lock.withLock {
        val file = bibleFile(projectId)
        if (java.nio.file.Files.notExists(file.toPath())) return@withLock null
        try {
            json.decodeFromString(ComicBibleState.serializer(), file.readText()).also {
                require(it.projectId == projectId) { "视觉设定与当前项目不匹配" }
            }
        } catch (err: Exception) {
            throw CorruptedComicBibleException(
                "角色与场景视觉圣经文件已损坏，已阻止读取与覆盖：$projectId",
                err
            )
        }
    }

    fun loadOrSeedFromAssets(
        projectId: String,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>
    ): ComicBibleState = lock.withLock {
        val existing = archiveBible(projectId) ?: ComicBibleState(projectId = projectId)
        val existingCharsByName = existing.excludedCharacterNames.mapTo(mutableSetOf()) { it.trim().lowercase(Locale.ROOT) }.apply {
            existing.characters.forEach { add(it.characterName.trim().lowercase(Locale.ROOT)) }
        }
        val existingScenesByName = existing.excludedSceneNames.mapTo(mutableSetOf()) { it.trim().lowercase(Locale.ROOT) }.apply {
            existing.scenes.forEach { add(it.sceneName.trim().lowercase(Locale.ROOT)) }
        }

        val mergedChars = existing.characters.toMutableList()
        characters.filter { it.projectId == projectId }.forEach { asset ->
            val key = asset.name.trim().lowercase(Locale.ROOT)
            if (key.isEmpty()) return@forEach
            if (existingCharsByName.add(key)) {
                val defaultOutfit = if (asset.wardrobePrompt.isNotBlank() || asset.outfitState.isNotBlank()) {
                    listOf(
                        ComicCharacterOutfit(
                            id = "default_${UUID.randomUUID().toString().take(8)}",
                            name = asset.outfitState.trim().ifBlank { "默认常服" },
                            wardrobePrompt = listOf(asset.wardrobePrompt.trim(), asset.outfitState.trim())
                                .filter { it.isNotEmpty() }.joinToString("，"),
                            referenceImagePath = asset.referenceImageUrl.trim()
                        )
                    )
                } else emptyList()
                mergedChars += ComicCharacterBibleEntry(
                    characterName = asset.name.trim(),
                    hairSpec = asset.appearancePrompt.trim(),
                    activeOutfitId = defaultOutfit.firstOrNull()?.id.orEmpty(),
                    outfits = defaultOutfit,
                    frontPortraitPath = asset.referenceImageUrl.trim()
                )
            }
        }

        val mergedScenes = existing.scenes.toMutableList()
        scenes.filter { it.projectId == projectId }.forEach { asset ->
            val key = asset.name.trim().lowercase(Locale.ROOT)
            if (key.isEmpty()) return@forEach
            if (existingScenesByName.add(key)) {
                mergedScenes += ComicSceneBibleEntry(
                    sceneName = asset.name.trim(),
                    layoutSpec = asset.environmentPrompt.trim(),
                    lightingAnchors = asset.lightingStyle.trim(),
                    primaryRefPath = asset.localImagePath.trim().ifBlank { asset.referenceImageUrl.trim() }
                )
            }
        }

        existing.copy(
            projectId = projectId,
            characters = mergedChars,
            scenes = mergedScenes
        )
    }

    fun saveEditedBible(state: ComicBibleState): ComicBibleState {
        val saved = lock.withLock {
            val stored = archiveBible(state.projectId)
            check((stored?.updatedAtMs ?: 0L) == state.updatedAtMs) { "视觉设定已变化，请重新打开并核对" }
            saveBibleLocked(state)
        }
        ComicStoreEventBus.emit(comicsRootDir, ComicStoreEvent(saved.projectId, ComicStoreEvent.Kind.BIBLE_SAVED))
        return saved
    }

    fun saveBible(state: ComicBibleState): ComicBibleState {
        val saved = lock.withLock { saveBibleLocked(state) }
        ComicStoreEventBus.emit(comicsRootDir, ComicStoreEvent(saved.projectId, ComicStoreEvent.Kind.BIBLE_SAVED))
        return saved
    }

    private fun saveBibleLocked(state: ComicBibleState): ComicBibleState {
        state.validateVisualSettings()
        check(state.updatedAtMs < Long.MAX_VALUE) { "视觉设定版本无效" }
        val normalized = state.copy(updatedAtMs = maxOf(System.currentTimeMillis(), state.updatedAtMs + 1))
        val file = bibleFile(state.projectId)
        writeAtomically(file, json.encodeToString(ComicBibleState.serializer(), normalized))
        return normalized
    }

    /** Import new references without silently replacing the target project's locked designs. */
    internal fun mergeImportedBible(incoming: ComicBibleState) {
        val merged = lock.withLock {
            val existing = archiveBible(incoming.projectId)
            saveBibleLocked(if (existing == null) incoming else existing.copy(
                seriesSeed = existing.seriesSeed ?: incoming.seriesSeed,
                props = (existing.props + incoming.props).distinctBy { it.name.trim().lowercase(Locale.ROOT) },
                stylePacks = (existing.stylePacks + incoming.stylePacks).distinctBy { it.name.trim().lowercase(Locale.ROOT) },
                characters = (existing.characters + incoming.characters).distinctBy { it.characterName.trim().lowercase(Locale.ROOT) },
                scenes = (existing.scenes + incoming.scenes).distinctBy { it.sceneName.trim().lowercase(Locale.ROOT) }
            ))
        }
        ComicStoreEventBus.emit(comicsRootDir, ComicStoreEvent(merged.projectId, ComicStoreEvent.Kind.BIBLE_SAVED))
    }

    fun allProtectedCanonicalPaths(projectId: String): Set<String> = lock.withLock {
        val bible = archiveBible(projectId) ?: return@withLock emptySet()
        bible.allMediaPaths().mapNotNullTo(mutableSetOf()) { rawPath ->
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty() ||
                trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("content://", ignoreCase = true)
            ) {
                return@mapNotNullTo null
            }
            runCatching { File(trimmed.removePrefix("file://")).canonicalPath }.getOrNull()
        }
    }

    fun allProtectedCanonicalPathsForAllProjects(excludedProjectId: String? = null): Set<String> = lock.withLock {
        if (java.nio.file.Files.notExists(comicsRootDir.toPath())) return@withLock emptySet()
        val dirs = comicsRootDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?: throw IOException("无法扫描角色视觉圣经目录：$comicsRootDir")
        val excluded = excludedProjectId?.trim()?.takeIf { it.isNotEmpty() }
        val paths = mutableSetOf<String>()
        for (dir in dirs) {
            val pid = dir.name
            if (pid == excluded) continue
            if (!java.nio.file.Files.notExists(File(dir, BIBLE_FILE_NAME).toPath())) {
                paths += allProtectedCanonicalPaths(pid)
            }
        }
        paths
    }

    fun deleteBible(projectId: String) {
        val clean = projectId.trim()
        val deleted = lock.withLock {
            if (clean.isEmpty() || clean.contains("..") || clean.contains('/') || clean.contains('\\')) return@withLock false
            val file = bibleFile(clean)
            java.nio.file.Files.deleteIfExists(file.toPath())
        }
        if (deleted) {
            ComicStoreEventBus.emit(comicsRootDir, ComicStoreEvent(clean, ComicStoreEvent.Kind.BIBLE_DELETED))
        }
    }

    private fun bibleFile(projectId: String): File {
        val clean = projectId.trim()
        require(clean.isNotEmpty() && !clean.contains("..") && !clean.contains('/') && !clean.contains('\\')) {
            "Invalid projectId for ComicBibleStore: $projectId"
        }
        val projectDir = File(comicsRootDir, clean)
        val rootPath = comicsRootDir.canonicalFile.toPath()
        val projectPath = projectDir.canonicalFile.toPath()
        require(projectPath.startsWith(rootPath) && projectPath != rootPath) {
            "Resolved ComicBible path escapes root"
        }
        if (!java.nio.file.Files.notExists(File(comicsRootDir, ".bundle_imports").toPath())) {
            ComicBookStore(rootFilesDir).recoverBundleInstalls(clean)
        }
        return File(projectDir, BIBLE_FILE_NAME)
    }

    private fun writeAtomically(target: File, content: String) {
        com.huangguo.drama.media.writeTextAtomically(target, content)
    }

    companion object {
        private const val BIBLE_FILE_NAME = "comic_bible.json"

        fun mergeCreationContext(
            base: ComicCreationContextMaps,
            bible: ComicBibleState?,
            selectedCharacterNames: List<String>? = null
        ): ComicCreationContextMaps {
            val allowedCharacterKeys: Set<String>? = selectedCharacterNames
                ?.map { it.trim().lowercase(Locale.ROOT) }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
            fun characterAllowed(name: String): Boolean {
                val clean = name.trim()
                if (clean.isEmpty()) return allowedCharacterKeys == null
                return allowedCharacterKeys == null || clean.lowercase(Locale.ROOT) in allowedCharacterKeys
            }
            fun <V> filterCharacterMap(map: Map<String, V>): Map<String, V> =
                if (allowedCharacterKeys == null) map else map.filterKeys(::characterAllowed)

            fun <V> MutableMap<String, V>.putAuthoritative(key: String, value: V) {
                val normalizedKey = key.lowercase(Locale.ROOT)
                keys.removeAll { it.trim().lowercase(Locale.ROOT) == normalizedKey }
                put(key, value)
            }

            val portraits = filterCharacterMap(base.characterPortraitMap).toMutableMap()
            val anchors = filterCharacterMap(base.characterAppearanceAnchors).toMutableMap()
            val charMultiRefs = filterCharacterMap(base.characterMultiAngleRefs).toMutableMap()
            val charSeeds = filterCharacterMap(base.characterSeedMap).toMutableMap()

            if (bible != null) {
                bible.characters.forEach { entry ->
                    val name = entry.characterName.trim()
                    if (name.isEmpty()) return@forEach
                    if (!characterAllowed(name)) return@forEach
                    // Unlocked bible entries must not override project/base context or add anchors/seeds.
                    if (!entry.locked) return@forEach

                    // Chapter-specific outfits must not enter the fallback maps for every panel.
                    val baseEntry = entry.copy(outfits = listOfNotNull(entry.defaultOutfit()))
                    val refs = baseEntry.allReferencePaths()
                    if (refs.isNotEmpty()) {
                        charMultiRefs.putAuthoritative(name, refs)
                        portraits.putAuthoritative(name, refs.first())
                    }
                    val bibleAnchor = baseEntry.buildConsistencyAnchor()
                    if (bibleAnchor.isNotEmpty()) {
                        // A locked character bible entry is authoritative for the current look/outfit.
                        anchors.putAuthoritative(name, bibleAnchor)
                    }
                    entry.pinnedSeed?.let { seed -> charSeeds.putAuthoritative(name, seed) }
                }
            }

            val sceneRefs = base.sceneReferenceMap.toMutableMap()
            val sceneMultiRefs = base.sceneMultiAngleRefs.toMutableMap()
            val sceneAnchors = base.sceneConsistencyAnchors.toMutableMap()
            if (bible != null) {
                bible.scenes.forEach { scene ->
                    val name = scene.sceneName.trim()
                    if (name.isEmpty() || !scene.locked) return@forEach
                    val refs = scene.allReferencePaths()
                    if (refs.isNotEmpty()) {
                        sceneMultiRefs.putAuthoritative(name, refs)
                        sceneRefs.putAuthoritative(name, refs.first())
                    }
                    val anchor = scene.buildSceneAnchor()
                    if (anchor.isNotEmpty()) {
                        sceneAnchors.putAuthoritative(name, anchor)
                    }
                }
            }

            return base.copy(
                characterPortraitMap = portraits,
                sceneReferenceMap = sceneRefs,
                characterAppearanceAnchors = anchors,
                characterMultiAngleRefs = charMultiRefs,
                sceneMultiAngleRefs = sceneMultiRefs,
                sceneConsistencyAnchors = sceneAnchors,
                characterSeedMap = charSeeds,
                seriesSeed = bible?.seriesSeed ?: base.seriesSeed
            )
        }
    }
}
