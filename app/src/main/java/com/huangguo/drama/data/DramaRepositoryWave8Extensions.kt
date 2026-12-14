package com.huangguo.drama.data

import android.content.Context
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.EpisodeMediaComposer
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.media.FcpXmlExportOptions
import com.huangguo.drama.media.FcpXmlTimelineExporter
import com.huangguo.drama.media.GainAndFadeAudioProcessor
import com.huangguo.drama.media.ReframeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * 自定义分镜音频导入类型。
 */
enum class ShotAudioImportKind(
    val label: String,
    val filePrefix: String
) {
    VOICEOVER("配音/旁白", "custom_voice"),
    SFX("自定义音效", "custom_sfx")
}

/**
 * 批量归档单集成功条目。
 */
data class ArchivedEpisodeEntry(
    val episodeId: String,
    val episodeNumber: Int,
    val episodeTitle: String,
    val sourceFilePath: String,
    val archivedFilePath: String,
    val bytesCopied: Long
)

/**
 * 批量归档已合成剧集报告。
 */
data class BatchArchiveEpisodeReport(
    val projectId: String,
    val projectTitle: String,
    val outputDirPath: String,
    val requestedCount: Int,
    val succeededEpisodes: List<ArchivedEpisodeEntry>,
    val missingEpisodeIds: List<String>,
    val failedEpisodes: Map<String, String>,
    val totalBytesCopied: Long,
    val archiveZipPath: String = ""
) {
    val succeededCount: Int get() = succeededEpisodes.size
    val missingCount: Int get() = missingEpisodeIds.size
    val failedCount: Int get() = failedEpisodes.size
}

/**
 * Wave-8 仓库扩展协调层。
 *
 * 在严禁修改 `DramaRepository.kt` 与 Room Schema (`version = 5`) 的前提下，提供：
 * - 分镜拖拽重排（[reorderStoryboardShot]）
 * - 分镜自定义配音/音效导入（[importCustomAudioForShot]）
 * - 单分镜 AI 改写提案应用（[applySingleShotRewrite]）
 * - 单集跨画幅重构图（[reframeEpisodeVideo]）与 FCPXML 自包含工程包 ZIP 导出（[exportEpisodeFcpXmlZip]）
 * - 多集已成片批量归档（[batchArchiveAssembledEpisodes]）
 */

/**
 * 将指定剧集内索引为 [fromIndex] 的分镜移动至 [toIndex]（均基于当前按 `shotIndex` 排序后的 0-based 位置），
 * 重新连续编排 1-based `shotIndex` 并原子持久化。
 */
suspend fun DramaRepository.reorderStoryboardShot(
    episodeId: String,
    fromIndex: Int,
    toIndex: Int
): Result<List<StoryboardShot>> = runWave8Catching {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val orderedShots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    require(orderedShots.isNotEmpty()) { "当前剧集暂无可重排的分镜" }
    require(fromIndex in orderedShots.indices) {
        "源位置索引越界: fromIndex=$fromIndex, total=${orderedShots.size}"
    }
    require(toIndex in orderedShots.indices) {
        "目标位置索引越界: toIndex=$toIndex, total=${orderedShots.size}"
    }

    val reordered = computeReorderedShots(
        shots = orderedShots,
        fromIndex = fromIndex,
        toIndex = toIndex,
        updatedAt = System.currentTimeMillis()
    )
    if (reordered != orderedShots) {
        replaceEpisodeShotsAtomically(cleanEpisodeId, reordered, orderedShots)
    }
    reordered
}

/**
 * 校验并导入本地自定义音频文件到分镜托管音频目录，同时更新对应分镜的配音或音效字段：
 * - [ShotAudioImportKind.VOICEOVER] -> 更新 `localAudioPath`（若为 WAV 则同步更新 `audioDurationMs`）
 * - [ShotAudioImportKind.SFX] -> 更新 `sfxCue` 为本地托管音效路径（兼容 FCPXML 导出识别）
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
suspend fun DramaRepository.importCustomAudioForShot(
    shotId: String,
    sourceFile: File,
    targetKind: ShotAudioImportKind
): Result<File> = runWave8Catching {
    val cleanShotId = shotId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }

    val ext = withContext(Dispatchers.IO) {
        validateCustomAudioFile(sourceFile).getOrThrow()
    }

    val shot = dao.getShot(cleanShotId)?.toDomain()
        ?: error("未找到指定分镜: $cleanShotId")
    require(!isShotLocked(shot.id)) { "已锁定的分镜不支持导入自定义音频，请先解锁" }
    requireNoVideoWork(shot)

    val baseAudioDir = readPrivateFileFieldWave8("audioDir")
        ?: File(
            readPrivateFileFieldWave8("sidecarRootDir")
                ?: readPrivateFileFieldWave8("exportsDir")?.parentFile
                ?: sourceFile.parentFile
                ?: File("."),
            "audio"
        )
    val managedDir = File(baseAudioDir, "custom_shots")
    val safeShotToken = sanitizeWave8FilenameToken(cleanShotId, "shot")
    val destFile = File(managedDir, "${targetKind.filePrefix}_${safeShotToken}_${java.util.UUID.randomUUID()}.$ext")

    val copiedFile = withContext(Dispatchers.IO) {
        if (!managedDir.exists()) {
            managedDir.mkdirs()
        }
        val sameFile = runCatching {
            sourceFile.canonicalFile == destFile.canonicalFile
        }.getOrDefault(false)
        if (!sameFile) {
            val tmpFile = File(managedDir, ".tmp_${System.nanoTime()}_${destFile.name}")
            try {
                sourceFile.copyTo(tmpFile, overwrite = true)
                check(tmpFile.exists() && tmpFile.length() > 0L) { "复制音频文件失败，目标文件为空" }
                if (destFile.exists()) {
                    destFile.delete()
                }
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    runCatching { tmpFile.delete() }
                }
            } finally {
                if (tmpFile.exists()) {
                    runCatching { tmpFile.delete() }
                }
            }
        }
        check(destFile.exists() && destFile.isFile && destFile.length() > 0L) {
            "导入后的音频文件缺失或为空: ${destFile.absolutePath}"
        }
        destFile
    }

    val now = System.currentTimeMillis()
    val updatedShot = when (targetKind) {
        ShotAudioImportKind.VOICEOVER -> {
            val durationMs = if (ext == "wav") {
                withContext(Dispatchers.IO) {
                    runCatching { GainAndFadeAudioProcessor.readWavDurationMs(copiedFile) }
                        .getOrDefault(0L)
                        .coerceAtLeast(0L)
                }
            } else {
                0L
            }
            shot.copy(
                localAudioPath = copiedFile.absolutePath,
                audioDurationMs = durationMs,
                updatedAt = now
            )
        }
        ShotAudioImportKind.SFX -> {
            shot.copy(
                sfxCue = copiedFile.absolutePath,
                updatedAt = now
            )
        }
    }

    saveProducedMedia(copiedFile, "导入期间分镜已修改或锁定，请刷新后重试") {
        if (dao.getShot(shot.id)?.toDomain() != shot || isShotLocked(shot.id) ||
            shot.hasActiveVideoWork() || isVideoGenerating(shot.id)) return@saveProducedMedia null
        if (targetKind == ShotAudioImportKind.VOICEOVER) {
            persistReplacementVoice(shot, copiedFile, updatedShot.audioDurationMs)
        } else {
            dao.updateShotSfxAtomic(shot.id, updatedShot.sfxCue, now)
            dao.invalidateEpisodeExport(shot.episodeId)
        }
        copiedFile
    }
}

/**
 * 将 AI 单分镜改写提案应用至指定未锁定分镜并持久化。
 */
suspend fun DramaRepository.applySingleShotRewrite(
    shotId: String,
    visualPrompt: String,
    cameraMovement: String,
    dialogue: String,
    expectedShot: StoryboardShot? = null
): Result<StoryboardShot> = runWave8Catching {
    val cleanShotId = shotId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }

    val existing = dao.getShot(cleanShotId)?.toDomain()
        ?: error("未找到指定分镜: $cleanShotId")
    check(expectedShot == null || expectedShot == existing) { "改写期间分镜已变更，请重新生成提案" }
    require(!isShotLocked(existing.id)) { "已锁定的分镜不支持改写，请先解锁" }

    val resolvedVisualPrompt = visualPrompt.trim().ifEmpty { existing.visualPrompt }
    val resolvedCameraMovement = resolveCameraMovementOrFallback(cameraMovement, existing.cameraMovement)
    val resolvedDialogue = dialogue.trim()

    val updated = existing.copy(
        visualPrompt = resolvedVisualPrompt,
        cameraMovement = resolvedCameraMovement,
        dialogue = resolvedDialogue,
        updatedAt = System.currentTimeMillis()
    )
    runInRoomTransaction {
        check(dao.getShot(existing.id)?.toDomain() == existing && !isShotLocked(existing.id)) { "分镜已修改，请刷新后重试" }
        checkNotNull(saveShotEditableFields(updated))
    }
}

/**
 * 调用 [EpisodeMediaComposer.reframeVideo] 对已合成的单集成片执行免重绘跨画幅重构图。
 */
suspend fun DramaRepository.reframeEpisodeVideo(
    episodeId: String,
    targetAspectRatio: String,
    mode: ReframeMode = ReframeMode.BLUR_PILLARBOX,
    horizontalOffsetFraction: Float = 0f,
    onProgress: (Int) -> Unit = {}
): Result<File> = runWave8Catching {
    val cleanEpisodeId = episodeId.trim()
    val cleanRatio = targetAspectRatio.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }
    require(cleanRatio.isNotEmpty()) { "目标画幅比例不能为空" }

    val episode = dao.getEpisode(cleanEpisodeId)?.toDomain()
        ?: error("未找到指定剧集: $cleanEpisodeId")
    val sourcePath = episode.exportedVideoPath.trim()
    require(sourcePath.isNotEmpty()) { "该剧集尚未合成成片，无法进行画幅转换" }

    val sourceFile = File(sourcePath)
    val sourceValid = withContext(Dispatchers.IO) {
        sourceFile.exists() && sourceFile.isFile && sourceFile.canRead() && sourceFile.length() > 0L
    }
    require(sourceValid) { "该剧集成片文件不存在或为空: $sourcePath" }

    val appContext = readPrivateFieldWave8<Context>("appContext")
        ?: error("缺少 Android Context，无法执行跨画幅重构图")
    val composer = readPrivateFieldWave8<EpisodeMediaComposer>("mediaComposer")
        ?: EpisodeMediaComposer(appContext)

    val (targetWidth, targetHeight) = resolveReframeTargetDimensions(cleanRatio)
    val exportsRoot = readPrivateFileFieldWave8("exportsDir")
        ?: sourceFile.parentFile
        ?: appContext.cacheDir
    val ratioToken = sanitizeWave8FilenameToken(cleanRatio.replace(':', 'x'), "reframe")
    val epToken = sanitizeWave8FilenameToken(cleanEpisodeId, "episode")
    val outputFile = File(exportsRoot, "reframe_${epToken}_${ratioToken}_${System.currentTimeMillis()}.mp4")

    composer.reframeVideo(
        context = appContext,
        sourceFile = sourceFile,
        outputFile = outputFile,
        targetWidth = targetWidth,
        targetHeight = targetHeight,
        mode = mode,
        horizontalOffsetFraction = horizontalOffsetFraction,
        onProgress = onProgress
    ).getOrThrow()
}

/**
 * 调用 [FcpXmlTimelineExporter.exportFcpXmlPackageZip] 导出单集自包含 FCPXML 1.10 工程 ZIP 包。
 */
suspend fun DramaRepository.exportEpisodeFcpXmlZip(
    episodeId: String
): Result<File> = runWave8Catching {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val episode = dao.getEpisode(cleanEpisodeId)?.toDomain()
        ?: error("未找到指定剧集: $cleanEpisodeId")
    val project = dao.getProject(episode.projectId)?.toDomain()
        ?: error("未找到所属项目: ${episode.projectId}")
    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    val reviewNotes = getShotReviewNotesForEpisode(cleanEpisodeId)
    val bgmFile = deliveryBgm(cleanEpisodeId)

    val aspect = VideoAspectRatio.fromRatio(project.aspectRatio)
    val options = FcpXmlExportOptions(
        width = aspect.width,
        height = aspect.height,
        sfxMixSpecs = loadShotSfxMixSpecs(shots.mapTo(hashSetOf()) { it.id })
    )
    val exportsRoot = readPrivateFileFieldWave8("exportsDir")
        ?: File(readPrivateFileFieldWave8("sidecarRootDir") ?: File("."), "exports")
    val safeProjectName = sanitizeArchiveFilenameSegment(project.title, fallback = "project")
    val epCode = formatEpisodeCode(episode.episodeNumber)
    val outputZipFile = File(fcpPackageDirectory(exportsRoot, project.id, episode.id), "${safeProjectName}_${epCode}_fcpxml.zip")
    val timeline = buildEpisodeTimeline(cleanEpisodeId, shots, editing = true)

    withContext(Dispatchers.IO) {
        FcpXmlTimelineExporter().exportFcpXmlPackageZip(
            project = project.toEntity(),
            episode = episode.toEntity(),
            shots = timeline.selectShots(shots).map { it.toEntity() },
            reviewNotes = reviewNotes,
            outputZipFile = outputZipFile,
            options = options,
            bgmFile = bgmFile,
            shotPlans = timeline.shotPlans,
            boundaries = timeline.boundaries
        ).also { check(it.missingMediaCount == 0) { "自包含包有 ${it.missingMediaCount} 项素材缺失" } }.xmlFile
    }
}

internal fun fcpPackageDirectory(root: File, projectId: String, episodeId: String): File {
    fun key(id: String) = java.util.UUID.nameUUIDFromBytes(id.toByteArray(Charsets.UTF_8))
    return File(root, "fcpxml/${key(projectId)}/${key(episodeId)}")
}

/**
 * 自动合成未就绪的剧集，完整收集所有选中成片后才打包。按消毒后的 `项目名_EP01.mp4` 命名归档复制至 [outputDir]，
 * 并返回包含成功、缺失、失败统计的 [BatchArchiveEpisodeReport]。
 */
suspend fun DramaRepository.batchArchiveAssembledEpisodes(
    projectId: String,
    episodeIds: List<String>,
    outputDir: File
): Result<BatchArchiveEpisodeReport> = runWave8Catching {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    val project = dao.getProject(cleanProjectId)?.toDomain()
        ?: error("未找到指定项目: $cleanProjectId")

    val requestedIds = episodeIds.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()

    require(requestedIds.isNotEmpty()) { "请选择待归档剧集" }

    val episodesById = observeEpisodes(cleanProjectId).first()
        .associateBy { it.id }

    withContext(Dispatchers.IO) {
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }
        check(outputDir.exists() && outputDir.isDirectory) {
            "归档输出目录不可用: ${outputDir.absolutePath}"
        }

        val succeeded = mutableListOf<ArchivedEpisodeEntry>()
        val missing = mutableListOf<String>()
        val failed = LinkedHashMap<String, String>()
        val usedFileNames = HashSet<String>()
        val archivedVersions = mutableMapOf<String, com.huangguo.drama.domain.model.Episode>()

        for (epId in requestedIds) {
            currentCoroutineContext().ensureActive()
            var episode = episodesById[epId]
            if (episode == null) {
                missing += epId
                continue
            }
            val originalFile = File(episode.exportedVideoPath)
            val originalTime = episode.exportedAt
            if (!originalFile.isFile || originalFile.length() == 0L ||
                (originalTime > 0L && dao.getEpisodeShots(epId).any { it.updatedAt > originalTime })) {
                val rendered = assembleEpisodeVideo(epId, exportToGallery = false,
                    burnSubtitles = episode.burnSubtitles, requireVoiceover = true)
                if (rendered.isFailure) {
                    failed[epId] = "第${episode.episodeNumber}集：${rendered.exceptionOrNull()?.message ?: "自动成片失败"}"
                    continue
                }
                episode = dao.getEpisode(epId)?.toDomain()?.takeIf { it.projectId == project.id }
                if (episode == null) {
                    missing += epId
                    continue
                }
            }
            val rawVideoPath = episode.exportedVideoPath.trim()
            if (rawVideoPath.isEmpty()) {
                missing += epId
                continue
            }
            val sourceFile = File(rawVideoPath)
            if (!sourceFile.exists() || !sourceFile.isFile || !sourceFile.canRead() || sourceFile.length() <= 0L) {
                missing += epId
                continue
            }

            val ext = sourceFile.extension.lowercase(Locale.ROOT).ifBlank { "mp4" }
            val uniqueFileName = allocateUniqueArchiveFileName(
                projectTitle = project.title,
                episodeNumber = episode.episodeNumber,
                extension = ext,
                usedNames = usedFileNames
            )
            val destFile = File(outputDir, uniqueFileName)

            try {
                val sameFile = runCatching {
                    sourceFile.canonicalFile == destFile.canonicalFile
                }.getOrDefault(false)
                if (!sameFile) {
                    val tmpFile = File(outputDir, ".tmp_${System.nanoTime()}_$uniqueFileName")
                    try {
                        sourceFile.copyTo(tmpFile, overwrite = true)
                        check(tmpFile.exists() && tmpFile.length() > 0L) { "归档文件写入为空" }
                        if (destFile.exists()) {
                            destFile.delete()
                        }
                        if (!tmpFile.renameTo(destFile)) {
                            tmpFile.copyTo(destFile, overwrite = true)
                            runCatching { tmpFile.delete() }
                        }
                    } finally {
                        if (tmpFile.exists()) {
                            runCatching { tmpFile.delete() }
                        }
                    }
                }
                check(sourceFile.length() == destFile.length() && dao.getEpisode(epId)?.toDomain() == episode) {
                    "归档期间成片版本已变更"
                }
                archivedVersions[epId] = episode
                succeeded += ArchivedEpisodeEntry(
                    episodeId = episode.id,
                    episodeNumber = episode.episodeNumber,
                    episodeTitle = episode.title,
                    sourceFilePath = sourceFile.absolutePath,
                    archivedFilePath = destFile.absolutePath,
                    bytesCopied = destFile.length().coerceAtLeast(0L)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                failed[epId] = t.message?.takeIf { it.isNotBlank() } ?: "归档复制失败"
            }
        }

        check(succeeded.isNotEmpty()) {
            (failed.map { (id, reason) -> "$id：$reason" } + missing.map { "$it：剧集或成片缺失" })
                .joinToString("；", prefix = "没有可归档成片：")
        }
        val archivedFiles = succeeded.map { File(it.archivedFilePath) }
            .filter { it.exists() && it.isFile && it.canRead() && it.length() > 0L }
        val archiveZipPath = if (succeeded.size == requestedIds.size) {
            check(archivedFiles.size == requestedIds.size) { "部分归档文件已丢失" }
            val safeProject = sanitizeArchiveFilenameSegment(project.title, fallback = "project")
            val outputZip = File(outputDir, "${safeProject}_archive_${archivedFiles.size}ep.zip")
            ExportDeliveryHelper.streamPackFilesToStoredZip(
                files = archivedFiles,
                outputZip = outputZip
            ).getOrThrow()
            try {
                java.util.zip.ZipFile(outputZip).use { zip ->
                    val expected = succeeded.associate { File(it.archivedFilePath).name to it.bytesCopied }
                    check(zip.size() == requestedIds.size && expected.size == requestedIds.size &&
                        expected.all { (name, bytes) -> bytes > 0L && zip.getEntry(name)?.size == bytes }) { "ZIP 清单与所选剧集不一致" }
                }
                val current = dao.getProjectEpisodes(project.id).associateBy { it.id }
                check(archivedVersions.all { (id, version) -> current[id]?.toDomain() == version }) { "打包期间成片已变更" }
                outputZip.absolutePath
            } catch (e: Exception) {
                outputZip.delete()
                throw e
            }
        } else {
            ""
        }

        aggregateBatchArchiveReport(
            projectId = project.id,
            projectTitle = project.title,
            outputDir = outputDir,
            requestedCount = requestedIds.size,
            succeeded = succeeded,
            missing = missing,
            failed = failed,
            archiveZipPath = archiveZipPath
        )
    }
}

// ==================== Internal pure helpers (unit-tested) ====================

internal val SUPPORTED_CUSTOM_AUDIO_EXTENSIONS: Set<String> =
    setOf("wav", "mp3", "m4a", "aac", "ogg", "opus", "flac")

internal fun computeReorderedShots(
    shots: List<StoryboardShot>,
    fromIndex: Int,
    toIndex: Int,
    updatedAt: Long = System.currentTimeMillis()
): List<StoryboardShot> {
    require(shots.isNotEmpty()) { "分镜列表不能为空" }
    require(fromIndex in shots.indices) {
        "源位置索引越界: fromIndex=$fromIndex, size=${shots.size}"
    }
    require(toIndex in shots.indices) {
        "目标位置索引越界: toIndex=$toIndex, size=${shots.size}"
    }

    val mutable = shots.toMutableList()
    if (fromIndex != toIndex) {
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
    }
    return mutable.mapIndexed { idx, shot ->
        val expectedShotIndex = idx + 1
        if (shot.shotIndex == expectedShotIndex && (fromIndex == toIndex || idx != toIndex)) {
            shot
        } else {
            shot.copy(shotIndex = expectedShotIndex, updatedAt = updatedAt)
        }
    }
}

internal fun isSupportedAudioExtension(extension: String): Boolean {
    val normalized = extension.trim().trimStart('.').lowercase(Locale.ROOT)
    return normalized.isNotEmpty() && normalized in SUPPORTED_CUSTOM_AUDIO_EXTENSIONS
}

internal fun validateCustomAudioFile(file: File): Result<String> {
    if (!file.exists() || !file.isFile) {
        return Result.failure(IllegalArgumentException("音频文件不存在: ${file.absolutePath}"))
    }
    if (!file.canRead()) {
        return Result.failure(IllegalArgumentException("音频文件不可读: ${file.absolutePath}"))
    }
    if (file.length() <= 0L) {
        return Result.failure(IllegalArgumentException("音频文件为空: ${file.name}"))
    }
    val ext = file.extension.trim().lowercase(Locale.ROOT)
    if (!isSupportedAudioExtension(ext)) {
        return Result.failure(
            IllegalArgumentException(
                "不支持的音频格式: .$ext（支持 ${SUPPORTED_CUSTOM_AUDIO_EXTENSIONS.sorted().joinToString(", ")}）"
            )
        )
    }
    return Result.success(ext)
}

internal fun resolveCameraMovementOrFallback(
    raw: String,
    fallback: CameraMovement
): CameraMovement {
    val cleaned = raw.trim()
    if (cleaned.isEmpty()) return fallback

    val normalizedEnumName = cleaned
        .replace('-', '_')
        .replace(' ', '_')
        .uppercase(Locale.ROOT)

    CameraMovement.entries.firstOrNull {
        it.name.equals(normalizedEnumName, ignoreCase = true) ||
            it.label.equals(cleaned, ignoreCase = true)
    }?.let { return it }

    return when {
        cleaned.contains("推进") || cleaned.contains("push", ignoreCase = true) -> CameraMovement.PUSH_IN
        cleaned.contains("拉远") || cleaned.contains("pull", ignoreCase = true) -> CameraMovement.PULL_OUT
        cleaned.contains("环绕") || cleaned.contains("orbit", ignoreCase = true) -> CameraMovement.ORBIT
        cleaned.contains("跟拍") || cleaned.contains("follow", ignoreCase = true) -> CameraMovement.FOLLOW
        cleaned.contains("仰拍") || cleaned.contains("pan", ignoreCase = true) -> CameraMovement.PAN_UP
        cleaned.contains("固定") || cleaned.contains("fixed", ignoreCase = true) -> CameraMovement.FIXED
        else -> fallback
    }
}

internal fun resolveReframeTargetDimensions(targetAspectRatio: String): Pair<Int, Int> {
    val cleaned = targetAspectRatio.trim().lowercase(Locale.ROOT)
    return when (cleaned) {
        "1:1", "square" -> 1080 to 1080
        "4:3" -> 1280 to 960
        "3:4" -> 960 to 1280
        "4:5" -> 1080 to 1350
        else -> {
            val preset = VideoAspectRatio.fromRatio(targetAspectRatio)
            preset.width to preset.height
        }
    }
}

internal fun sanitizeArchiveFilenameSegment(
    raw: String,
    fallback: String = "project",
    maxLength: Int = 48
): String {
    val replaced = raw.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F\\x7F\\s]+"), "_")
        .replace(Regex("[^\\u3400-\\u9FFFA-Za-z0-9._-]"), "_")
        .replace(Regex("_+"), "_")
        .trim('_', '.')
    val clipped = if (maxLength > 0 && replaced.length > maxLength) {
        replaced.take(maxLength).trim('_', '.')
    } else {
        replaced
    }
    return clipped.ifEmpty { fallback }
}

internal fun formatEpisodeCode(episodeNumber: Int): String =
    "EP${episodeNumber.coerceAtLeast(1).toString().padStart(2, '0')}"

internal fun buildArchiveEpisodeFileName(
    projectTitle: String,
    episodeNumber: Int,
    extension: String = "mp4"
): String {
    val safeProject = sanitizeArchiveFilenameSegment(projectTitle, fallback = "project")
    val safeExt = extension.trim().trimStart('.').lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]"), "")
        .ifEmpty { "mp4" }
    return "${safeProject}_${formatEpisodeCode(episodeNumber)}.$safeExt"
}

internal fun allocateUniqueArchiveFileName(
    projectTitle: String,
    episodeNumber: Int,
    extension: String = "mp4",
    usedNames: MutableSet<String>
): String {
    val baseFileName = buildArchiveEpisodeFileName(projectTitle, episodeNumber, extension)
    if (usedNames.add(baseFileName.lowercase(Locale.ROOT))) {
        return baseFileName
    }
    val dotIdx = baseFileName.lastIndexOf('.')
    val stem = if (dotIdx > 0) baseFileName.substring(0, dotIdx) else baseFileName
    val ext = if (dotIdx > 0) baseFileName.substring(dotIdx) else ""
    var suffix = 2
    while (true) {
        val candidate = "${stem}_${suffix}$ext"
        if (usedNames.add(candidate.lowercase(Locale.ROOT))) {
            return candidate
        }
        suffix++
    }
}

internal fun aggregateBatchArchiveReport(
    projectId: String,
    projectTitle: String,
    outputDir: File,
    requestedCount: Int,
    succeeded: List<ArchivedEpisodeEntry>,
    missing: List<String>,
    failed: Map<String, String>,
    archiveZipPath: String = ""
): BatchArchiveEpisodeReport {
    val totalBytes = succeeded.sumOf { it.bytesCopied.coerceAtLeast(0L) }
    return BatchArchiveEpisodeReport(
        projectId = projectId,
        projectTitle = projectTitle,
        outputDirPath = outputDir.absolutePath,
        requestedCount = requestedCount.coerceAtLeast(0),
        succeededEpisodes = succeeded.toList(),
        missingEpisodeIds = missing.toList(),
        failedEpisodes = LinkedHashMap(failed),
        totalBytesCopied = totalBytes,
        archiveZipPath = archiveZipPath
    )
}

private fun sanitizeWave8FilenameToken(raw: String, fallback: String): String {
    val cleaned = raw.trim()
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .replace(Regex("_+"), "_")
        .trim('_', '.')
    return cleaned.ifEmpty { fallback }
}

private fun DramaRepository.readPrivateFileFieldWave8(fieldName: String): File? =
    readPrivateFieldWave8<File>(fieldName)

@Suppress("UNCHECKED_CAST")
private fun <T> DramaRepository.readPrivateFieldWave8(fieldName: String): T? =
    runCatching {
        val field = DramaRepository::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.get(this) as? T
    }.getOrNull()

private inline fun <T> runWave8Catching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
