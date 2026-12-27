package com.huangguo.drama.data

import android.net.Uri
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.copyBounded
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.remote.IMAGE_LIMIT
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Null follows the compiler; an explicitly cleared negative prompt stays empty. */
@Serializable
data class ShotImageSettings(
    val prompt: String? = null,
    val negativePrompt: String? = null,
    val references: List<String> = emptyList(),
    val includeAutomatic: Boolean = true,
    // Empty follows the default image slot. Never persist a connection or credentials here.
    val profileId: String = ""
) {
    internal fun validate(limit: Int) {
        require(prompt == null || prompt.isNotBlank()) { "最终提示词不能为空" }
        require(references.size <= limit) { "本镜有 ${references.size} 张手选图，当前模型上限 $limit 张，请调整后再生成" }
        require(references.distinct().size == references.size) { "请移除重复参考图" }
    }

    internal fun selectReferences(automatic: List<String>, limit: Int): List<String> {
        validate(limit)
        references.forEachIndexed { index, path ->
            check(ComicExporter.isDecodableImage(File(path))) { "手选参考图 ${index + 1} 缺失或损坏，请移除后重新选择" }
        }
        return (references + if (includeAutomatic) automatic else emptyList()).distinct().take(limit)
    }
}

private fun directoryKey(id: String) = UUID.nameUUIDFromBytes(id.toByteArray()).toString()
private fun DramaRepository.imageSettingsDir(projectId: String) =
    File(sidecarRootDir, "shot_image_inputs/${directoryKey(projectId)}")
private fun DramaRepository.imageSettingsDir(shot: StoryboardShot) =
    File(imageSettingsDir(shot.projectId), directoryKey(shot.id))

internal fun DramaRepository.deleteShotImageInputs(projectId: String, ids: List<String>, wholeProject: Boolean) {
    val root = imageSettingsDir(projectId)
    val dirs = if (wholeProject) listOf(root) else ids.map { File(root, directoryKey(it)) }
    for (dir in dirs) check(!dir.exists() || dir.deleteRecursively()) { "分镜参考图清理失败" }
}

private val referenceName = Regex("""[0-9a-f-]{36}\.(png|jpg|webp)""")

internal fun DramaRepository.readShotImageSettings(shot: StoryboardShot): ShotImageSettings {
    val dir = imageSettingsDir(shot)
    val manifest = File(dir, "settings.json")
    if (!manifest.exists()) return ShotImageSettings()
    // Never interpret a missing/corrupt paid input as a request to generate without references.
    val stored = Json.decodeFromString<ShotImageSettings>(manifest.readText())
    return stored.copy(references = stored.references.map { name ->
        require(referenceName.matches(name)) { "分镜参考图记录无效" }
        File(dir, name).absolutePath
    })
}

internal suspend fun <T> DramaRepository.withShotImageAction(shotId: String, block: suspend () -> T): Result<T> =
    runSuspendCatching {
        check(activeShotImageActions.add(shotId)) { "本镜正在保存或生图，请稍后再试" }
        try { block() } finally { activeShotImageActions.remove(shotId) }
    }

private suspend fun DramaRepository.importShotReference(shot: StoryboardShot, source: String, dir: File): File {
    dir.mkdirs()
    val temp = File.createTempFile(".import-", ".tmp", dir)
    try {
        val input = when {
            source.isNotBlank() && source == shot.keyframeLocalPath -> resolveExistingLocalFile(source)?.inputStream()
            source.startsWith("content://") -> appContext?.contentResolver?.openInputStream(Uri.parse(source))
            else -> null
        } ?: error("无法读取参考图，请重新选择")
        input.use { stream -> temp.outputStream().use { copyBounded(stream, it, IMAGE_LIMIT) } }
        val ext = ComicExporter.imageExtension(temp)
        require(ext != null && ComicExporter.isDecodableImage(temp)) { "参考图无效，请选择 PNG、JPEG 或 WebP 图片" }
        val file = File(dir, "${UUID.randomUUID()}.$ext")
        replaceFileAtomically(temp, file)
        return file
    } finally {
        temp.delete()
    }
}

/** Stage private copies first. Publish the new list only after the shot and its lock are rechecked. */
internal suspend fun DramaRepository.saveShotImageInputs(
    shot: StoryboardShot, previous: ShotImageSettings, edited: ShotImageSettings, limit: Int
) = withContext(Dispatchers.IO) {
    edited.validate(limit)
    val dir = imageSettingsDir(shot)
    val created = mutableListOf<File>()
    var committed = false
    try {
        val files = edited.references.map { source ->
            if (source in previous.references) File(source)
            else importShotReference(shot, source, dir).also(created::add)
        }
        val saved = edited.copy(references = files.map { it.absolutePath })
        saved.selectReferences(emptyList(), limit)
        commitShotImageSettings(shot, previous, saved) { committed = true }
        (previous.references - saved.references.toSet()).forEach { File(it).delete() }
    } finally {
        if (!committed) created.forEach { it.delete() }
    }
}

suspend fun DramaRepository.saveShotImageSettings(
    preview: CompiledPromptPreview, edited: ShotImageSettings
): Result<Unit> = withShotImageAction(preview.shot.id) {
    val shot = preview.shot
    requireShotEditable(shot)
    require(edited.profileId == preview.settings.profileId) { "请在分镜卡片中切换模型" }
    val config = configStore.imageConfigForShot(edited.profileId)
    check(config.modelName == preview.modelName && config.effectiveReferenceLimit() == preview.referenceLimit &&
        config.usesLocalAssetUpload() == preview.directUpload && config.providerType == preview.providerType) { "绘图模型已变化，请重新打开编辑器" }
    saveShotImageInputs(shot, preview.settings, edited, preview.referenceLimit)
}

private suspend fun DramaRepository.commitShotImageSettings(
    shot: StoryboardShot, previous: ShotImageSettings, saved: ShotImageSettings, onCommit: () -> Unit = {}
) = lockedShotsMutex.withLock {
    runInRoomTransaction {
        check(dao.getShot(shot.id)?.toDomain() == shot) { "分镜已变化，请重新打开编辑器" }
        requireShotEditable(shot)
        check(readShotImageSettings(shot) == previous) { "本镜生图设置已更新，请重新打开编辑器" }
        if (saved != previous) {
            val stored = saved.copy(references = saved.references.map { File(it).name })
            atomicWriteText(File(imageSettingsDir(shot), "settings.json"), Json.encodeToString(stored))
        }
        onCommit()
    }
}

suspend fun DramaRepository.shotImageProfileId(shot: StoryboardShot): String =
    withContext(Dispatchers.IO) { readShotImageSettings(shot).profileId }

/** A route change never drops references, rewrites the prompt or submits a paid request. */
suspend fun DramaRepository.selectShotImageProfile(shot: StoryboardShot, profileId: String): Result<String> =
    withShotImageAction(shot.id) {
        withContext(Dispatchers.IO) {
            val previous = readShotImageSettings(shot)
            val config = configStore.imageConfigForShot(profileId)
            commitShotImageSettings(shot, previous, previous.copy(profileId = profileId))
            val limit = config.effectiveReferenceLimit()
            if (previous.references.size > limit) "已切换，当前模型最多支持 $limit 张参考图，请在图生图中移除多余图片"
            else "镜 #${shot.shotIndex} 已切换为 ${config.modelName.ifBlank { config.providerType.displayName }}"
        }
    }
