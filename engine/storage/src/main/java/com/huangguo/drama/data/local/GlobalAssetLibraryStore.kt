package com.huangguo.drama.data.local

import android.content.Context
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.CharacterRoleTier
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** 跨项目角色视觉资产。语音字段仅用于兼容历史资产。 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GlobalActorAsset(
    val id: String,
    val displayName: String,
    val roleTag: String = "",
    val tags: List<String> = emptyList(),
    val appearancePrompt: String = "",
    val wardrobePrompt: String = "",
    val portraitLocalPath: String = "",
    val portraitRemoteUrl: String = "",
    val turnaroundLocalPath: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val voiceId: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val voiceStyle: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val voiceSpeed: Float = 1.0f,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val voiceRefLocalPath: String = "",
    val defaultVariants: List<CharacterVisualVariant> = emptyList(),
    val sourceProjectId: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val aliases: List<String> = emptyList(),
    val roleTier: CharacterRoleTier = CharacterRoleTier.SUPPORTING
)

/**
 * 全局跨项目场景资产。
 */
@Serializable
data class GlobalSceneAsset(
    val id: String,
    val displayName: String,
    val tags: List<String> = emptyList(),
    val environmentPrompt: String = "",
    val lightingStyle: String = "",
    val localImagePath: String = "",
    val referenceImageUrl: String = "",
    val sourceProjectId: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
private data class GlobalAssetLibraryIndex(
    val version: Int = 1,
    val actors: List<GlobalActorAsset> = emptyList(),
    val scenes: List<GlobalSceneAsset> = emptyList()
)

/**
 * 全局角色与场景资产库端侧 sidecar 存储引擎（`sidecarRootDir/global_asset_library/`）。
 *
 * - 索引原子持久化至 `library_index.json`（`.tmp` + `fsync` + 原子替换）。
 * - 媒体文件深拷贝隔离至 `actors/<id>/` 与 `scenes/<id>/`，删除来源项目不会破坏全局资产库媒体。
 */
class GlobalAssetLibraryStore(private val rootDir: File) {

    constructor(context: Context) : this(File(context.filesDir, DEFAULT_SUBDIR))

    private val libraryDir: File =
        if (rootDir.name == DEFAULT_SUBDIR) rootDir else File(rootDir, DEFAULT_SUBDIR)

    private val indexFile: File = File(libraryDir, INDEX_FILE_NAME)
    private val actorsMediaRoot: File = File(libraryDir, ACTORS_DIR_NAME)
    private val scenesMediaRoot: File = File(libraryDir, SCENES_DIR_NAME)

    fun getLibraryDir(): File = libraryDir

    fun getIndexFile(): File = indexFile

    fun actorMediaDir(actorId: String): File =
        File(actorsMediaRoot, toSafeAssetId(actorId))

    fun sceneMediaDir(sceneId: String): File =
        File(scenesMediaRoot, toSafeAssetId(sceneId))

    fun saveActor(actor: GlobalActorAsset): GlobalActorAsset = ProjectSidecarRegistry.withCanonicalPathLock(indexFile) {
        val normalizedName = actor.displayName.trim()
        require(normalizedName.isNotEmpty()) { "角色名称不能为空" }

        val normalizedId = actor.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val targetDir = actorMediaDir(normalizedId)

        val copiedPortrait = copyMediaToIsolatedDir(
            sourcePath = actor.portraitLocalPath,
            targetDir = targetDir,
            baseName = "portrait"
        )
        val copiedTurnaround = copyMediaToIsolatedDir(
            sourcePath = actor.turnaroundLocalPath,
            targetDir = targetDir,
            baseName = "turnaround"
        )
        val copiedVoiceRef = copyMediaToIsolatedDir(
            sourcePath = actor.voiceRefLocalPath,
            targetDir = targetDir,
            baseName = "voice_ref"
        )
        val copiedVariants = actor.defaultVariants.mapIndexed { idx, variant ->
            val safeVarId = toSafeAssetId(variant.id.ifBlank { "v_$idx" })
            val copiedVariantImg = copyMediaToIsolatedDir(
                sourcePath = variant.localImagePath,
                targetDir = targetDir,
                baseName = "variant_$safeVarId"
            )
            variant.copy(localImagePath = copiedVariantImg)
        }

        val normalizedActor = actor.copy(
            id = normalizedId,
            displayName = normalizedName,
            roleTag = actor.roleTag.trim(),
            tags = normalizeTags(actor.tags),
            appearancePrompt = actor.appearancePrompt.trim(),
            wardrobePrompt = actor.wardrobePrompt.trim(),
            portraitLocalPath = copiedPortrait,
            portraitRemoteUrl = actor.portraitRemoteUrl.trim(),
            turnaroundLocalPath = copiedTurnaround,
            voiceId = actor.voiceId.trim(),
            voiceStyle = actor.voiceStyle.trim(),
            voiceRefLocalPath = copiedVoiceRef,
            defaultVariants = copiedVariants,
            sourceProjectId = actor.sourceProjectId.trim(),
            updatedAtMs = if (actor.updatedAtMs > 0L) actor.updatedAtMs else System.currentTimeMillis(),
            aliases = CharacterNameMatcher.normalizeAliases(normalizedName, actor.aliases),
            roleTier = actor.roleTier
        )

        val current = readIndexLocked(failOnIoError = true)
        val updatedActors = sortActors(current.actors.filterNot { it.id == normalizedId } + normalizedActor)
        writeIndexAtomicallyLocked(current.copy(actors = updatedActors))
        normalizedActor
    }

    fun getActor(actorId: String): GlobalActorAsset? = ProjectSidecarRegistry.withCanonicalPathLock(indexFile) {
        val normalizedId = actorId.trim()
        if (normalizedId.isEmpty()) return@withCanonicalPathLock null
        readIndexLocked().actors.firstOrNull { it.id == normalizedId }
    }

    fun listActors(
        query: String = "",
        tag: String? = null
    ): List<GlobalActorAsset> = ProjectSidecarRegistry.withCanonicalPathLock(indexFile) {
        val normalizedQuery = query.trim().lowercase()
        val normalizedTag = tag?.trim().orEmpty().lowercase()

        sortActors(readIndexLocked().actors).filter { actor ->
            val tagMatched = normalizedTag.isEmpty() ||
                actor.tags.any { it.lowercase() == normalizedTag } ||
                actor.roleTag.lowercase() == normalizedTag
            if (!tagMatched) return@filter false

            if (normalizedQuery.isEmpty()) return@filter true

            actor.displayName.lowercase().contains(normalizedQuery) ||
                actor.aliases.any { it.lowercase().contains(normalizedQuery) } ||
                actor.roleTag.lowercase().contains(normalizedQuery) ||
                actor.appearancePrompt.lowercase().contains(normalizedQuery) ||
                actor.wardrobePrompt.lowercase().contains(normalizedQuery) ||
                actor.defaultVariants.any { variant ->
                    variant.label.lowercase().contains(normalizedQuery) ||
                        variant.appearanceDelta.lowercase().contains(normalizedQuery) ||
                        variant.wardrobeOverride.lowercase().contains(normalizedQuery)
                } ||
                actor.tags.any { it.lowercase().contains(normalizedQuery) }
        }
    }

    fun deleteActor(actorId: String): Boolean = ProjectSidecarRegistry.withCanonicalPathLock(indexFile) {
        val normalizedId = actorId.trim()
        if (normalizedId.isEmpty()) return@withCanonicalPathLock false
        val current = readIndexLocked(failOnIoError = true)
        val remaining = current.actors.filterNot { it.id == normalizedId }
        val removed = remaining.size != current.actors.size
        if (removed) {
            writeIndexAtomicallyLocked(current.copy(actors = sortActors(remaining)))
        }
        val mediaDir = actorMediaDir(normalizedId)
        if (mediaDir.exists()) {
            mediaDir.deleteRecursively()
        }
        removed
    }

    fun saveScene(scene: GlobalSceneAsset): GlobalSceneAsset = ProjectSidecarRegistry.withCanonicalPathLock(indexFile) {
        val normalizedName = scene.displayName.trim()
        require(normalizedName.isNotEmpty()) { "场景名称不能为空" }

        val normalizedId = scene.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val targetDir = sceneMediaDir(normalizedId)

        val copiedImage = copyMediaToIsolatedDir(
            sourcePath = scene.localImagePath,
            targetDir = targetDir,
            baseName = "scene"
        )

        val normalizedScene = scene.copy(
            id = normalizedId,
            displayName = normalizedName,
            tags = normalizeTags(scene.tags),
            environmentPrompt = scene.environmentPrompt.trim(),
            lightingStyle = scene.lightingStyle.trim(),
            localImagePath = copiedImage,
            referenceImageUrl = scene.referenceImageUrl.trim(),
            sourceProjectId = scene.sourceProjectId.trim(),
            updatedAtMs = if (scene.updatedAtMs > 0L) scene.updatedAtMs else System.currentTimeMillis()
        )

        val current = readIndexLocked(failOnIoError = true)
        val updatedScenes = sortScenes(current.scenes.filterNot { it.id == normalizedId } + normalizedScene)
        writeIndexAtomicallyLocked(current.copy(scenes = updatedScenes))
        normalizedScene
    }

    fun getScene(sceneId: String): GlobalSceneAsset? = ProjectSidecarRegistry.withCanonicalPathLock(indexFile) {
        val normalizedId = sceneId.trim()
        if (normalizedId.isEmpty()) return@withCanonicalPathLock null
        readIndexLocked().scenes.firstOrNull { it.id == normalizedId }
    }

    fun listScenes(
        query: String = "",
        tag: String? = null
    ): List<GlobalSceneAsset> = ProjectSidecarRegistry.withCanonicalPathLock(indexFile) {
        val normalizedQuery = query.trim().lowercase()
        val normalizedTag = tag?.trim().orEmpty().lowercase()

        sortScenes(readIndexLocked().scenes).filter { scene ->
            val tagMatched = normalizedTag.isEmpty() ||
                scene.tags.any { it.lowercase() == normalizedTag }
            if (!tagMatched) return@filter false

            if (normalizedQuery.isEmpty()) return@filter true

            scene.displayName.lowercase().contains(normalizedQuery) ||
                scene.environmentPrompt.lowercase().contains(normalizedQuery) ||
                scene.lightingStyle.lowercase().contains(normalizedQuery) ||
                scene.tags.any { it.lowercase().contains(normalizedQuery) }
        }
    }

    fun deleteScene(sceneId: String): Boolean = ProjectSidecarRegistry.withCanonicalPathLock(indexFile) {
        val normalizedId = sceneId.trim()
        if (normalizedId.isEmpty()) return@withCanonicalPathLock false
        val current = readIndexLocked(failOnIoError = true)
        val remaining = current.scenes.filterNot { it.id == normalizedId }
        val removed = remaining.size != current.scenes.size
        if (removed) {
            writeIndexAtomicallyLocked(current.copy(scenes = sortScenes(remaining)))
        }
        val mediaDir = sceneMediaDir(normalizedId)
        if (mediaDir.exists()) {
            mediaDir.deleteRecursively()
        }
        removed
    }

    /**
     * 将本地媒体文件深拷贝至隔离目录，确保删除来源项目后全局资产媒体依然可用。
     * 若源文件不存在则返回空字符串或原非空路径（保留原值以避免丢失外部引用语义，仅当文件存在时执行深拷贝）。
     */
    fun copyMediaToIsolatedDir(
        sourcePath: String,
        targetDir: File,
        baseName: String
    ): String {
        val trimmed = sourcePath.trim()
        if (trimmed.isEmpty()) return ""
        val sourceFile = File(trimmed)
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return trimmed
        }

        val canonicalTargetDir = try {
            targetDir.canonicalFile
        } catch (_: Exception) {
            targetDir.absoluteFile
        }
        val canonicalSource = try {
            sourceFile.canonicalFile
        } catch (_: Exception) {
            sourceFile.absoluteFile
        }

        // 若已在目标隔离目录内，直接复用，避免重复拷贝覆盖自身
        if (canonicalSource.parentFile == canonicalTargetDir) {
            return canonicalSource.absolutePath
        }

        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val ext = sourceFile.extension.trim().lowercase().takeIf { it.isNotEmpty() && it.length <= 10 }
        val targetFileName = if (ext != null) "$baseName.$ext" else baseName
        val targetFile = File(targetDir, targetFileName)
        val tmpFile = File(targetDir, "${targetFile.name}.${UUID.randomUUID().toString().take(8)}.tmp")

        try {
            sourceFile.inputStream().use { input ->
                FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                    try {
                        output.fd.sync()
                    } catch (_: Exception) {
                        // ignore fsync unsupported
                    }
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
            return targetFile.absolutePath
        } catch (e: Exception) {
            try {
                if (tmpFile.exists()) tmpFile.delete()
            } catch (_: Exception) {
                // ignore
            }
            throw e
        }
    }

    private fun readIndexLocked(failOnIoError: Boolean = false): GlobalAssetLibraryIndex {
        if (!indexFile.exists() || !indexFile.isFile) return GlobalAssetLibraryIndex()
        return try {
            val raw = indexFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return GlobalAssetLibraryIndex()
            json.decodeFromString(GlobalAssetLibraryIndex.serializer(), raw)
        } catch (io: java.io.IOException) {
            if (failOnIoError) throw io
            GlobalAssetLibraryIndex()
        } catch (err: IllegalArgumentException) {
            backupCorruptIndexLocked()
            if (failOnIoError) {
                throw IllegalStateException("全局资产库索引损坏，已备份原文件并中止覆盖写入", err)
            }
            GlobalAssetLibraryIndex()
        }
    }

    private fun backupCorruptIndexLocked() {
        runCatching {
            if (indexFile.exists() && indexFile.isFile && indexFile.length() > 0L) {
                val parent = indexFile.parentFile ?: libraryDir
                val timestamp = System.currentTimeMillis()
                var backupFile = File(parent, "${indexFile.name}.corrupt.$timestamp")
                var suffix = 1
                while (backupFile.exists()) {
                    backupFile = File(parent, "${indexFile.name}.corrupt.$timestamp.$suffix")
                    suffix++
                }
                indexFile.copyTo(backupFile, overwrite = false)
            }
        }
    }

    private fun writeIndexAtomicallyLocked(index: GlobalAssetLibraryIndex) {
        if (!libraryDir.exists()) {
            libraryDir.mkdirs()
        }
        val tmpFile = File(libraryDir, "${indexFile.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        val encoded = json.encodeToString(
            GlobalAssetLibraryIndex.serializer(),
            index.copy(version = SCHEMA_VERSION)
        ).toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encoded)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                    // ignore fsync unsupported
                }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    indexFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    indexFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (e: Exception) {
            try {
                if (tmpFile.exists()) tmpFile.delete()
            } catch (_: Exception) {
                // ignore
            }
            throw e
        }
    }

    private fun normalizeTags(tags: List<String>): List<String> =
        tags.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .toList()

    private fun sortActors(actors: List<GlobalActorAsset>): List<GlobalActorAsset> =
        actors.sortedWith(
            compareByDescending<GlobalActorAsset> { it.updatedAtMs }
                .thenBy { it.displayName.lowercase() }
                .thenBy { it.id }
        )

    private fun sortScenes(scenes: List<GlobalSceneAsset>): List<GlobalSceneAsset> =
        scenes.sortedWith(
            compareByDescending<GlobalSceneAsset> { it.updatedAtMs }
                .thenBy { it.displayName.lowercase() }
                .thenBy { it.id }
        )

    companion object {
        const val DEFAULT_SUBDIR = "global_asset_library"

        private const val SCHEMA_VERSION = 1
        private const val INDEX_FILE_NAME = "library_index.json"
        private const val ACTORS_DIR_NAME = "actors"
        private const val SCENES_DIR_NAME = "scenes"

        private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_-]")

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        fun toSafeAssetId(assetId: String): String {
            val trimmed = assetId.trim()
            if (trimmed.isEmpty()) return "unknown"
            val sanitized = SAFE_ID_REGEX.replace(trimmed, "_").take(64)
            return if (sanitized == trimmed) {
                sanitized
            } else {
                val suffix = trimmed.hashCode().toUInt().toString(16)
                "${sanitized.ifEmpty { "asset" }}_$suffix"
            }
        }
    }
}
