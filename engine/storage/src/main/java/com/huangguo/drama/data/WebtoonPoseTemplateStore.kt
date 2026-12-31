package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 顶通韩漫构图/姿势参考模板：支持将成图极佳的镜头一键收藏并按项目隔离复用。
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class WebtoonPoseTemplate(
    val id: String,
    val name: String,
    val categoryTag: String = "双人互动",
    val imagePath: String,
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
    val twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
    val createdAt: Long = System.currentTimeMillis(),
    val projectId: String = "",
    val preferredPreprocessor: ComfyUiControlNetPreprocessor = ComfyUiControlNetPreprocessor.OPENPOSE,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val posePromptZh: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val posePromptEn: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val occlusionHint: String = ""
)

/**
 * 为云端自然语言生图模型（gpt-image-2.6-sunburst / agnes-image-2.5-flash 等）输出无 ControlNet/OpenPose 的姿势构图描述。
 */
fun WebtoonPoseTemplate.formatCloudPoseDirective(): String = buildList {
    val zh = posePromptZh.trim()
    val en = posePromptEn.trim()
    val occlusion = occlusionHint.trim()
    if (zh.isNotEmpty()) {
        add("构图姿态：$zh")
    } else if (en.isEmpty() && twoShotStaging != TwoShotStaging.NONE) {
        add("构图姿态：${twoShotStaging.label}")
    }
    if (en.isNotEmpty()) {
        add("pose directive: $en")
    }
    if (zh.isEmpty() && en.isEmpty() && cameraAngle != ShotCameraAngle.EYE_LEVEL) {
        add("机位角度：${cameraAngle.label}")
    }
    if (occlusion.isNotEmpty()) {
        add("前景遮挡/层次：$occlusion")
    }
}.joinToString("；")

private val poseTemplateJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

internal const val POSE_TEMPLATE_DIR = "webtoon_pose_templates"
internal const val POSE_TEMPLATE_PROJECTS_DIR = "projects"
internal const val POSE_TEMPLATE_MANIFEST = "templates.json"
private const val MAX_POSE_TEMPLATES = 48

internal fun sanitizePoseTemplateProjectId(projectId: String): String =
    projectId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }

internal fun poseTemplateProjectDir(baseDir: File, projectId: String): File {
    val root = File(baseDir, POSE_TEMPLATE_DIR)
    val clean = projectId.trim()
    return if (clean.isEmpty()) root else File(File(root, POSE_TEMPLATE_PROJECTS_DIR), sanitizePoseTemplateProjectId(clean))
}

fun poseTemplateImagesDir(baseDir: File, projectId: String): File =
    File(poseTemplateProjectDir(baseDir, projectId), "images")

fun poseTemplateManifestFile(baseDir: File, projectId: String): File =
    File(poseTemplateProjectDir(baseDir, projectId), POSE_TEMPLATE_MANIFEST)

private fun DramaRepository.poseTemplateRootDir(): File =
    File(primarySidecarStoreDir(), POSE_TEMPLATE_DIR).apply { mkdirs() }

private fun DramaRepository.poseTemplateImagesDir(projectId: String = ""): File =
    poseTemplateImagesDir(primarySidecarStoreDir(), projectId).apply { mkdirs() }

fun DramaRepository.poseTemplateManifestFile(projectId: String = ""): File =
    poseTemplateManifestFile(primarySidecarStoreDir(), projectId)

internal fun backupCorruptSidecarFile(file: File): File {
    val backup = File(file.parentFile, "${file.name}.corrupt.${System.currentTimeMillis()}.bak")
    runCatching { file.copyTo(backup, overwrite = true) }
    return backup
}

private fun deleteOwnedPoseImageIfSafe(manifestFile: File, imagePath: String) {
    if (imagePath.isBlank()) return
    val imagesDir = File(manifestFile.parentFile, "images")
    val canonicalImages = runCatching { imagesDir.canonicalFile }.getOrNull() ?: return
    val candidate = runCatching { File(imagePath).canonicalFile }.getOrNull() ?: return
    val prefix = canonicalImages.path.trimEnd(File.separatorChar) + File.separator
    if (candidate.path.startsWith(prefix) && candidate.isFile) {
        runCatching { candidate.delete() }
    }
}

private fun readPoseTemplateListUnlocked(manifestFile: File): List<WebtoonPoseTemplate> {
    if (!manifestFile.exists()) return emptyList()
    val raw = manifestFile.readText(Charsets.UTF_8)
    val decoded = try {
        poseTemplateJson.decodeFromString<List<WebtoonPoseTemplate>>(raw)
    } catch (err: Exception) {
        val bak = backupCorruptSidecarFile(manifestFile)
        throw IllegalStateException("姿势模板清单损坏（已备份至 ${bak.name}）：${err.message}", err)
    }
    return decoded.filter { it.id.isNotBlank() && it.imagePath.isNotBlank() && File(it.imagePath).exists() }
}

fun readPoseTemplateList(manifestFile: File): List<WebtoonPoseTemplate> =
    ProjectSidecarRegistry.withCanonicalPathLock(manifestFile) {
        readPoseTemplateListUnlocked(manifestFile)
    }

internal fun readPoseTemplateListIncludingRaw(manifestFile: File): List<WebtoonPoseTemplate> =
    ProjectSidecarRegistry.withCanonicalPathLock(manifestFile) {
        if (!manifestFile.exists()) return@withCanonicalPathLock emptyList()
        val raw = manifestFile.readText(Charsets.UTF_8)
        try {
            poseTemplateJson.decodeFromString<List<WebtoonPoseTemplate>>(raw)
        } catch (err: Exception) {
            val bak = backupCorruptSidecarFile(manifestFile)
            throw IllegalStateException("姿势模板清单损坏（已备份至 ${bak.name}）：${err.message}", err)
        }
    }

fun writePoseTemplateList(manifestFile: File, items: List<WebtoonPoseTemplate>) {
    ProjectSidecarRegistry.withCanonicalPathLock(manifestFile) {
        manifestFile.parentFile?.mkdirs()
        val previous = if (manifestFile.exists()) {
            runCatching {
                poseTemplateJson.decodeFromString<List<WebtoonPoseTemplate>>(manifestFile.readText(Charsets.UTF_8))
            }.getOrDefault(emptyList())
        } else emptyList()

        val kept = items.take(MAX_POSE_TEMPLATES)
        val keptPaths = kept.mapNotNull { runCatching { File(it.imagePath).canonicalPath }.getOrNull() }.toSet()

        val tmp = File(manifestFile.parentFile, ".${manifestFile.name}.${java.util.UUID.randomUUID()}.tmp")
        try {
            java.io.FileOutputStream(tmp).use { fos ->
                fos.write(poseTemplateJson.encodeToString(kept).toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                java.nio.file.Files.move(tmp.toPath(), manifestFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(tmp.toPath(), manifestFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        }

        // 清单原子替换成功后再清理被截断或移出的旧图片，避免写入失败导致数据损坏
        (items.drop(MAX_POSE_TEMPLATES) + previous).forEach { entry ->
            val canon = runCatching { File(entry.imagePath).canonicalPath }.getOrNull()
            if (canon != null && canon !in keptPaths) {
                deleteOwnedPoseImageIfSafe(manifestFile, entry.imagePath)
            }
        }
    }
}

/** 级联清理指定项目隔离目录下的姿势模板与参考图。 */
internal fun purgePoseTemplatesForProject(baseDir: File, projectId: String): Pair<Int, Long> {
    if (projectId.trim().isEmpty()) return 0 to 0L
    val projDir = poseTemplateProjectDir(baseDir, projectId)
    if (!projDir.exists()) return 0 to 0L
    val manifest = File(projDir, POSE_TEMPLATE_MANIFEST)
    return ProjectSidecarRegistry.withCanonicalPathLock(manifest) {
        var count = 0
        var bytes = 0L
        projDir.walkBottomUp().forEach { f ->
            if (f.isFile) {
                val len = f.length().coerceAtLeast(0L)
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    count++
                    bytes += len
                }
            } else if (f.isDirectory) {
                runCatching { f.delete() }
            }
        }
        count to bytes
    }
}

/**
 * 按分镜的 `poseTemplateTag` 或双人互动构图 `twoShotStaging` 自动匹配最贴合的已收藏姿势模板。
 */
fun findMatchingPoseTemplate(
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

suspend fun DramaRepository.listWebtoonPoseTemplates(projectId: String = ""): List<WebtoonPoseTemplate> =
    withContext(Dispatchers.IO) {
        val cleanPid = projectId.trim()
        if (cleanPid.isEmpty()) {
            readPoseTemplateList(poseTemplateManifestFile(""))
        } else {
            val scopedManifest = poseTemplateManifestFile(cleanPid)
            val scoped = readPoseTemplateList(scopedManifest)
            val legacyManifest = poseTemplateManifestFile("")
            val legacy = if (legacyManifest.exists()) {
                readPoseTemplateList(legacyManifest).filter { it.projectId.isBlank() || it.projectId == cleanPid }
            } else emptyList()
            (scoped + legacy).distinctBy { it.id }
        }
    }

/**
 * 将某镜的当前成图与导演构图一键收藏为项目隔离的可复用姿势/构图模板。
 */
suspend fun DramaRepository.saveShotAsWebtoonPoseTemplate(
    shotId: String,
    name: String,
    categoryTag: String = "双人互动",
    preferredPreprocessor: ComfyUiControlNetPreprocessor = ComfyUiControlNetPreprocessor.OPENPOSE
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
        val copiedFile = File(poseTemplateImagesDir(shot.projectId), "$templateId.$ext")
        srcFile.copyTo(copiedFile, overwrite = true)

        val cleanName = name.trim().ifBlank {
            val stagingLabel = settings.twoShotStaging.takeIf { it != TwoShotStaging.NONE }?.label
            stagingLabel ?: "镜#${shot.shotIndex} 构图模板"
        }
        val cleanTag = categoryTag.trim().ifBlank {
            if (settings.twoShotStaging != TwoShotStaging.NONE) settings.twoShotStaging.label else "通用构图"
        }

        val derivedPoseZh = buildList {
            if (settings.twoShotStaging != TwoShotStaging.NONE) add(settings.twoShotStaging.label)
            if (settings.cameraAngle != ShotCameraAngle.EYE_LEVEL) add(settings.cameraAngle.label)
            if (settings.panelRhythm != WebtoonPanelRhythm.STANDARD) add(settings.panelRhythm.label)
        }.joinToString("，").ifBlank { cleanName }
        val entry = WebtoonPoseTemplate(
            id = templateId,
            name = cleanName,
            categoryTag = cleanTag,
            imagePath = copiedFile.absolutePath,
            cameraAngle = settings.cameraAngle,
            panelRhythm = settings.panelRhythm,
            twoShotStaging = settings.twoShotStaging,
            createdAt = System.currentTimeMillis(),
            projectId = shot.projectId,
            preferredPreprocessor = preferredPreprocessor,
            posePromptZh = derivedPoseZh
        )
        val manifest = poseTemplateManifestFile(shot.projectId)
        var committed = false
        try {
            ProjectSidecarRegistry.withCanonicalPathLock(manifest) {
                val existing = readPoseTemplateListUnlocked(manifest)
                writePoseTemplateList(manifest, listOf(entry) + existing)
            }
            committed = true
        } finally {
            if (!committed) {
                runCatching { copiedFile.delete() }
            }
        }
        entry
    }
}

/**
 * 将已收藏的姿势/构图模板一键挂载到目标分镜（绑定为 ControlNet 姿势参考 + 同步双人互动与机位）。
 */
suspend fun DramaRepository.applyWebtoonPoseTemplate(
    shotId: String,
    templateId: String,
    preprocessorOverride: ComfyUiControlNetPreprocessor? = null,
    poseImageOnly: Boolean = false
): Result<String> = withShotImageAction(shotId) {
    withContext(Dispatchers.IO) {
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        requireShotEditable(shot)
        val scoped = readPoseTemplateList(poseTemplateManifestFile(shot.projectId))
        val template = scoped.firstOrNull { it.id == templateId }
            ?: run {
                val legacyFile = poseTemplateManifestFile("")
                if (legacyFile.exists()) {
                    readPoseTemplateList(legacyFile)
                        .firstOrNull { it.id == templateId && (it.projectId.isBlank() || it.projectId == shot.projectId) }
                } else null
            }
            ?: error("姿势模板不存在、不属于当前项目或图片已丢失")
        val imgFile = File(template.imagePath)
        require(imgFile.exists()) { "姿势模板参考图已丢失" }

        val previous = readShotImageSettings(shot)
        val effectivePreprocessor = preprocessorOverride ?: template.preferredPreprocessor
        val cnOverride = ShotControlNetOverride(
            referenceImagePath = template.imagePath,
            preprocessor = effectivePreprocessor,
            strength = previous.controlNetOverride?.strength ?: 0.72f,
            endPercent = previous.controlNetOverride?.endPercent ?: 0.85f,
            modelName = previous.controlNetOverride?.modelName.orEmpty()
        )
        val updated = if (poseImageOnly) {
            previous.copy(
                poseTemplateTag = previous.poseTemplateTag.ifBlank { template.name },
                controlNetOverride = cnOverride
            )
        } else {
            previous.copy(
                cameraAngle = template.cameraAngle,
                panelRhythm = template.panelRhythm,
                twoShotStaging = template.twoShotStaging,
                poseTemplateTag = template.name,
                controlNetOverride = cnOverride
            )
        }
        commitShotImageSettings(shot, previous, updated)
        val modeSuffix = if (poseImageOnly) "，仅挂载姿势图" else ""
        "镜 #${shot.shotIndex} 已套用姿势模板「${template.name}」（${effectivePreprocessor.label}$modeSuffix）"
    }
}

suspend fun DramaRepository.updateWebtoonPoseTemplateMeta(
    templateId: String,
    newName: String,
    newCategoryTag: String,
    projectId: String = ""
): Result<WebtoonPoseTemplate> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val cleanName = newName.trim()
        require(cleanName.isNotEmpty()) { "模板名称不能为空" }
        val cleanTag = newCategoryTag.trim().ifBlank { "通用构图" }
        val candidates = buildList {
            if (projectId.isNotBlank()) add(poseTemplateManifestFile(projectId))
            add(poseTemplateManifestFile(""))
        }.distinctBy { it.absolutePath }
        for (manifest in candidates) {
            if (!manifest.exists()) continue
            val updated = ProjectSidecarRegistry.withCanonicalPathLock(manifest) {
                val existing = readPoseTemplateListUnlocked(manifest)
                val idx = existing.indexOfFirst { it.id == templateId }
                if (idx < 0) return@withCanonicalPathLock null
                val next = existing[idx].copy(name = cleanName, categoryTag = cleanTag)
                val replaced = existing.toMutableList().apply { set(idx, next) }
                writePoseTemplateList(manifest, replaced)
                next
            }
            if (updated != null) return@withContext updated
        }
        error("未找到要编辑的姿势模板")
    }
}

suspend fun DramaRepository.deleteWebtoonPoseTemplate(
    templateId: String,
    projectId: String = ""
): Result<Unit> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val candidates = buildList {
            if (projectId.isNotBlank()) add(poseTemplateManifestFile(projectId))
            add(poseTemplateManifestFile(""))
        }.distinctBy { it.absolutePath }
        for (manifest in candidates) {
            if (!manifest.exists()) continue
            ProjectSidecarRegistry.withCanonicalPathLock(manifest) {
                val existing = readPoseTemplateListUnlocked(manifest)
                val target = existing.firstOrNull { it.id == templateId } ?: return@withCanonicalPathLock
                val remaining = existing.filterNot { it.id == templateId }
                writePoseTemplateList(manifest, remaining)
                deleteOwnedPoseImageIfSafe(manifest, target.imagePath)
            }
        }
    }
}
