package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 顶通韩漫构图/姿势参考模板：支持将成图极佳的镜头一键收藏并跨章复用。
 */
@Serializable
data class WebtoonPoseTemplate(
    val id: String,
    val name: String,
    val categoryTag: String = "双人互动",
    val imagePath: String,
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
    val twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
    val createdAt: Long = System.currentTimeMillis()
)

private val poseTemplateJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

private const val POSE_TEMPLATE_DIR = "webtoon_pose_templates"
private const val POSE_TEMPLATE_MANIFEST = "templates.json"
private const val MAX_POSE_TEMPLATES = 48

private fun DramaRepository.poseTemplateRootDir(): File =
    File(primarySidecarStoreDir(), POSE_TEMPLATE_DIR).apply { mkdirs() }

private fun DramaRepository.poseTemplateImagesDir(): File =
    File(poseTemplateRootDir(), "images").apply { mkdirs() }

internal fun DramaRepository.poseTemplateManifestFile(): File =
    File(poseTemplateRootDir(), POSE_TEMPLATE_MANIFEST)

internal fun readPoseTemplateList(manifestFile: File): List<WebtoonPoseTemplate> {
    if (!manifestFile.exists()) return emptyList()
    return runCatching {
        poseTemplateJson.decodeFromString<List<WebtoonPoseTemplate>>(manifestFile.readText(Charsets.UTF_8))
    }.getOrDefault(emptyList())
        .filter { it.id.isNotBlank() && it.imagePath.isNotBlank() && File(it.imagePath).exists() }
}

/**
 * 按分镜的 `poseTemplateTag` 或双人互动构图 `twoShotStaging` 自动匹配最贴合的已收藏姿势模板。
 */
internal fun findMatchingPoseTemplate(
    settings: ShotImageSettings,
    templates: List<WebtoonPoseTemplate>
): WebtoonPoseTemplate? {
    if (templates.isEmpty()) return null
    val tag = settings.poseTemplateTag.trim()
    if (tag.isNotEmpty()) {
        templates.firstOrNull {
            it.name.contains(tag, ignoreCase = true) ||
                it.categoryTag.contains(tag, ignoreCase = true) ||
                tag.contains(it.name, ignoreCase = true)
        }?.let { return it }
    }
    if (settings.twoShotStaging != TwoShotStaging.NONE) {
        templates.firstOrNull { it.twoShotStaging == settings.twoShotStaging }?.let { return it }
    }
    return null
}

internal fun writePoseTemplateList(manifestFile: File, items: List<WebtoonPoseTemplate>) {
    manifestFile.parentFile?.mkdirs()
    val tmp = File(manifestFile.parentFile, "${manifestFile.name}.tmp")
    tmp.writeText(poseTemplateJson.encodeToString(items.take(MAX_POSE_TEMPLATES)), Charsets.UTF_8)
    if (!tmp.renameTo(manifestFile)) {
        tmp.copyTo(manifestFile, overwrite = true)
        tmp.delete()
    }
}

suspend fun DramaRepository.listWebtoonPoseTemplates(): List<WebtoonPoseTemplate> =
    withContext(Dispatchers.IO) {
        readPoseTemplateList(poseTemplateManifestFile())
    }

/**
 * 将某镜的当前成图与导演构图一键收藏为可复用的姿势/构图模板。
 */
suspend fun DramaRepository.saveShotAsWebtoonPoseTemplate(
    shotId: String,
    name: String,
    categoryTag: String = "双人互动"
): Result<WebtoonPoseTemplate> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        val srcPath = shot.keyframeLocalPath.trim()
        require(srcPath.isNotEmpty()) { "当前分镜尚未生成成图，无法收藏为姿势模板" }
        val srcFile = File(srcPath)
        require(srcFile.exists() && ComicExporter.isDecodableImage(srcFile)) { "当前分镜成图无效或已丢失" }

        val settings = readShotImageSettings(shot)
        val templateId = "pose_${UUID.randomUUID().toString().take(8)}"
        val ext = srcFile.extension.lowercase().ifBlank { "png" }
        val copiedFile = File(poseTemplateImagesDir(), "$templateId.$ext")
        srcFile.copyTo(copiedFile, overwrite = true)

        val cleanName = name.trim().ifBlank {
            val stagingLabel = settings.twoShotStaging.takeIf { it != TwoShotStaging.NONE }?.label
            stagingLabel ?: "镜#${shot.shotIndex} 构图模板"
        }
        val cleanTag = categoryTag.trim().ifBlank {
            if (settings.twoShotStaging != TwoShotStaging.NONE) settings.twoShotStaging.label else "通用构图"
        }

        val entry = WebtoonPoseTemplate(
            id = templateId,
            name = cleanName,
            categoryTag = cleanTag,
            imagePath = copiedFile.absolutePath,
            cameraAngle = settings.cameraAngle,
            panelRhythm = settings.panelRhythm,
            twoShotStaging = settings.twoShotStaging,
            createdAt = System.currentTimeMillis()
        )
        val manifest = poseTemplateManifestFile()
        val existing = readPoseTemplateList(manifest)
        writePoseTemplateList(manifest, listOf(entry) + existing)
        entry
    }
}

/**
 * 将已收藏的姿势/构图模板一键挂载到目标分镜（绑定为 ControlNet 姿势参考 + 同步双人互动与机位）。
 */
suspend fun DramaRepository.applyWebtoonPoseTemplate(
    shotId: String,
    templateId: String
): Result<String> = withShotImageAction(shotId) {
    withContext(Dispatchers.IO) {
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        requireShotEditable(shot)
        val template = readPoseTemplateList(poseTemplateManifestFile())
            .firstOrNull { it.id == templateId }
            ?: error("姿势模板不存在或图片已丢失")
        val imgFile = File(template.imagePath)
        require(imgFile.exists()) { "姿势模板参考图已丢失" }

        val previous = readShotImageSettings(shot)
        val updated = previous.copy(
            cameraAngle = template.cameraAngle,
            panelRhythm = template.panelRhythm,
            twoShotStaging = template.twoShotStaging,
            controlNetOverride = ShotControlNetOverride(
                referenceImagePath = template.imagePath,
                preprocessor = ComfyUiControlNetPreprocessor.OPENPOSE,
                strength = previous.controlNetOverride?.strength ?: 0.72f,
                endPercent = previous.controlNetOverride?.endPercent ?: 0.85f,
                modelName = previous.controlNetOverride?.modelName.orEmpty()
            )
        )
        commitShotImageSettings(shot, previous, updated)
        "镜 #${shot.shotIndex} 已套用姿势模板「${template.name}」"
    }
}

suspend fun DramaRepository.deleteWebtoonPoseTemplate(templateId: String): Result<Unit> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val manifest = poseTemplateManifestFile()
        val existing = readPoseTemplateList(manifest)
        val target = existing.firstOrNull { it.id == templateId }
        val remaining = existing.filterNot { it.id == templateId }
        writePoseTemplateList(manifest, remaining)
        if (target != null) {
            runCatching { File(target.imagePath).delete() }
        }
    }
}
