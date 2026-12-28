package com.huangguo.drama.data

import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.GlobalActorAsset
import com.huangguo.drama.data.local.GlobalAssetLibraryStore
import com.huangguo.drama.data.local.GlobalSceneAsset
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

fun DramaRepository.globalAssetLibrary(): GlobalAssetLibraryStore = GlobalAssetLibraryStore(sidecarRootDir)

suspend fun DramaRepository.saveCharacterToGlobalLibrary(projectId: String, characterId: String): GlobalActorAsset =
    withContext(Dispatchers.IO) {
        withCharacterVariantMutation(projectId) { saveCharacterToGlobalLibraryLocked(projectId, characterId) }
    }

private suspend fun DramaRepository.saveCharacterToGlobalLibraryLocked(projectId: String, characterId: String): GlobalActorAsset {
        val character = dao.getCharacter(characterId)?.takeIf { it.projectId == projectId }?.toDomain()
            ?: error("角色已删除或不属于当前项目")
        return globalAssetLibrary().saveActor(GlobalActorAsset(
            id = UUID.randomUUID().toString(),
            displayName = character.name,
            roleTag = character.roleTag,
            appearancePrompt = character.appearancePrompt,
            wardrobePrompt = character.wardrobePrompt,
            portraitLocalPath = character.referenceImageUrl.takeIf { File(it).isFile }.orEmpty(),
            portraitRemoteUrl = character.referenceImageUrl.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty(),
            turnaroundLocalPath = getCharacterTurnaroundFile(characterId)?.absolutePath.orEmpty(),
            defaultVariants = CharacterVariantStore(sidecarRootDir).variantsForMutation(projectId)
                .filter { it.characterId == characterId },
            sourceProjectId = projectId,
            aliases = character.aliases,
            roleTier = character.roleTier
        ))
    }

suspend fun DramaRepository.saveSceneToGlobalLibrary(projectId: String, sceneId: String): GlobalSceneAsset =
    withContext(Dispatchers.IO) {
        trashLock(projectId).withLock { saveSceneToGlobalLibraryLocked(projectId, sceneId) }
    }

private suspend fun DramaRepository.saveSceneToGlobalLibraryLocked(projectId: String, sceneId: String): GlobalSceneAsset {
        val scene = dao.getScene(sceneId)?.takeIf { it.projectId == projectId }
            ?: error("场景已删除或不属于当前项目")
        return globalAssetLibrary().saveScene(GlobalSceneAsset(
            id = UUID.randomUUID().toString(),
            displayName = scene.name,
            environmentPrompt = scene.environmentPrompt,
            lightingStyle = scene.lightingStyle,
            localImagePath = scene.localImagePath.ifBlank { scene.referenceImageUrl.takeIf { File(it).isFile }.orEmpty() },
            referenceImageUrl = scene.referenceImageUrl.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty(),
            sourceProjectId = projectId
        ))
    }

suspend fun DramaRepository.importGlobalCharacter(projectId: String, assetId: String): CharacterAsset = withContext(Dispatchers.IO) {
    withCharacterVariantMutation(projectId) { importGlobalCharacterLocked(projectId, assetId) }
}

private suspend fun DramaRepository.importGlobalCharacterLocked(projectId: String, assetId: String): CharacterAsset {
    val asset = globalAssetLibrary().getActor(assetId) ?: error("全局角色已删除")
    val id = UUID.randomUUID().toString()
    val created = mutableListOf<File>()
    val variants = CharacterVariantStore(sidecarRootDir)
    val variantIds = mutableListOf<String>()
    var committed = false
    try {
        val portrait = copyLibraryImage(asset.portraitLocalPath, created)
        if (asset.turnaroundLocalPath.isNotBlank()) {
            val turnaroundSource = File(asset.turnaroundLocalPath)
            require(turnaroundSource.isFile && turnaroundSource.length() > 0L) { "全局角色三视图缺失，请重新保存资产" }
            val target = turnaroundFileFor(id)
            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs()) { "无法创建三视图目录" }
            created += target
            atomicCopyFile(turnaroundSource, target)
        }
        val character = CharacterAsset(
            id = id,
            projectId = projectId,
            name = asset.displayName,
            roleTag = asset.roleTag,
            appearancePrompt = asset.appearancePrompt,
            wardrobePrompt = asset.wardrobePrompt,
            referenceImageUrl = portrait.ifBlank { asset.portraitRemoteUrl },
            aliases = asset.aliases,
            roleTier = asset.roleTier
        )
        val preparedVariants = asset.defaultVariants.map { template ->
            val variantId = UUID.randomUUID().toString()
            template.copy(
                id = variantId,
                projectId = projectId,
                characterId = id,
                boundShotIds = emptySet(),
                localImagePath = copyLibraryImage(template.localImagePath, created),
                updatedAtMs = System.currentTimeMillis()
            )
        }
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            runInRoomTransaction {
                check(dao.getProject(projectId) != null) { "项目已删除" }
                dao.upsertCharacter(character.toEntity())
            }
            try {
                preparedVariants.forEach { variant ->
                    variants.upsertVariant(variant)
                    variantIds += variant.id
                }
                committed = true
            } catch (variantError: Throwable) {
                runCatching {
                    runInRoomTransaction { dao.deleteCharacter(id) }
                }.exceptionOrNull()?.let(variantError::addSuppressed)
                throw variantError
            }
        }
        return character
    } catch (error: Throwable) {
        if (!committed) withContext(NonCancellable) {
            variantIds.forEach { variantId ->
                runCatching { variants.deleteVariant(projectId, variantId) }.exceptionOrNull()?.let(error::addSuppressed)
            }
            created.forEach { file ->
                runCatching { check(!file.exists() || file.delete()) { "无法清理导入图片：${file.name}" } }
                    .exceptionOrNull()?.let(error::addSuppressed)
            }
        }
        throw error
    }
}

suspend fun DramaRepository.importGlobalScene(projectId: String, assetId: String): SceneAsset = withContext(Dispatchers.IO) {
    trashLock(projectId).withLock {
        check(dao.getProject(projectId) != null) { "项目已删除" }
        importGlobalSceneLocked(projectId, assetId)
    }
}

private suspend fun DramaRepository.importGlobalSceneLocked(projectId: String, assetId: String): SceneAsset {
    val asset = globalAssetLibrary().getScene(assetId) ?: error("全局场景已删除")
    val created = mutableListOf<File>()
    var committed = false
    try {
        val scene = SceneAsset(UUID.randomUUID().toString(), projectId, asset.displayName,
            asset.environmentPrompt, asset.lightingStyle, asset.referenceImageUrl,
            copyLibraryImage(asset.localImagePath, created))
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            runInRoomTransaction {
                check(dao.getProject(projectId) != null) { "项目已删除" }
                dao.upsertScene(scene.toEntity())
            }
            committed = true
        }
        return scene
    } catch (error: Throwable) {
        if (!committed) withContext(NonCancellable) {
            created.forEach { file ->
                runCatching { check(!file.exists() || file.delete()) { "无法清理导入图片：${file.name}" } }
                    .exceptionOrNull()?.let(error::addSuppressed)
            }
        }
        throw error
    }
}

private fun DramaRepository.copyLibraryImage(path: String, created: MutableList<File>): String {
    if (path.isBlank()) return ""
    val source = File(path)
    require(source.isFile && source.length() > 0L) { "全局资产图片缺失，请重新保存资产" }
    check(keyframesDir.isDirectory || keyframesDir.mkdirs()) { "无法创建资产图片目录" }
    val extension = source.extension.lowercase().takeIf { it in setOf("png", "jpg", "jpeg", "webp") } ?: "png"
    val target = File(keyframesDir, "library_${UUID.randomUUID()}.$extension")
    created += target
    atomicCopyFile(source, target)
    return target.absolutePath
}
