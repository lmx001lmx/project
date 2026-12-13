package com.huangguo.drama.data

import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.AssStyleConfig
import com.huangguo.drama.media.AssSubtitleExporter
import com.huangguo.drama.media.FcpXmlExportOptions
import com.huangguo.drama.media.FcpXmlExportResult
import com.huangguo.drama.media.FcpXmlTimelineExporter
import com.huangguo.drama.media.PublishPackageGenerator
import com.huangguo.drama.media.PublishPackageRequest
import com.huangguo.drama.media.PublishPackageResult
import com.huangguo.drama.media.PublishPlatformPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Wave-3 仓库扩展协调层（方案 G-2）。
 *
 * 通过同包 Kotlin 扩展函数组合 [DramaRepository] 已公开的响应式查询与持久化接口，
 * 在零修改 `DramaRepository.kt` 的前提下统一编排：
 * - 单集与全项目多章 FCPXML 1.10 专业剪辑工程导出（含审片批注与 BGM 音轨）
 * - 影视级 ASS（含双语字幕与角色配色）字幕导出
 * - 导演光影/镜头语言预设批量应用（自动触发应用前快照，并严格跳过已锁定镜头）
 * - 多平台发行包（Publish Pack）生成
 * - 跨集连续性台账 [ContinuityStateStore] 与导演预设库 [PromptPresetStore] 工厂入口
 */

private fun projectFcpOptions(aspectRatio: String): FcpXmlExportOptions {
    val aspect = VideoAspectRatio.fromRatio(aspectRatio)
    return FcpXmlExportOptions(width = aspect.width, height = aspect.height)
}

/** 导出单集 FCPXML 1.10 工程文件，自动收集审片批注与单集 BGM 音轨。 */
suspend fun DramaRepository.exportEpisodeFcpXmlBundle(
    projectId: String,
    episodeId: String,
    outputFile: File,
    options: FcpXmlExportOptions? = null
): FcpXmlExportResult {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val project = observeProject(cleanProjectId).first()
        ?: error("未找到指定项目: $cleanProjectId")
    val episode = observeEpisodes(cleanProjectId).first()
        .firstOrNull { it.id == cleanEpisodeId }
        ?: error("未找到指定剧集: $cleanEpisodeId")
    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    val reviewNotes = getShotReviewNotesForEpisode(cleanEpisodeId)
    val bgmFile = resolveExistingFile(getEpisodeBgmPath(cleanEpisodeId))
    val timeline = buildEpisodeTimeline(cleanEpisodeId, shots, editing = true)

    return withContext(Dispatchers.IO) {
        FcpXmlTimelineExporter().exportEpisodeFcpXml(
            project = project.toEntity(),
            episode = episode.toEntity(),
            shots = timeline.selectShots(shots).map { it.toEntity() },
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = (options ?: projectFcpOptions(project.aspectRatio)).copy(
                sfxMixSpecs = loadShotSfxMixSpecs(shots.mapTo(hashSetOf()) { it.id }) + options?.sfxMixSpecs.orEmpty()
            ),
            bgmFile = bgmFile,
            shotPlans = timeline.shotPlans,
            boundaries = timeline.boundaries
        )
    }
}

/**
 * 导出全项目多章合集 FCPXML 1.10 工程文件（按集数顺序串联并插入章节标记）。
 */
suspend fun DramaRepository.exportProjectFcpXmlBundle(
    projectId: String,
    outputFile: File,
    options: FcpXmlExportOptions? = null
): FcpXmlExportResult {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    val project = observeProject(cleanProjectId).first()
        ?: error("未找到指定项目: $cleanProjectId")
    val episodes = observeEpisodes(cleanProjectId).first()
        .sortedBy { it.episodeNumber }
    require(episodes.isNotEmpty()) { "当前项目暂无剧集，无法导出多章 FCPXML 工程" }

    val shotsByEpisode = observeProjectShots(cleanProjectId).first()
        .groupBy { it.episodeId }
    val timelines = episodes.associate { episode ->
        episode.id to buildEpisodeTimeline(episode.id, shotsByEpisode[episode.id].orEmpty(), editing = true)
    }
    val episodesWithShots = episodes.map { episode ->
        val epShots = timelines.getValue(episode.id).selectShots(shotsByEpisode[episode.id].orEmpty())
            .sortedBy { it.shotIndex }
            .map { it.toEntity() }
        episode.toEntity() to epShots
    }
    val reviewNotes = getShotReviewNotesForProject(cleanProjectId)

    val bgmFilesByEpisodeId = LinkedHashMap<String, File>()
    for (episode in episodes) {
        val bgmFile = resolveExistingFile(getEpisodeBgmPath(episode.id))
        if (bgmFile != null) {
            bgmFilesByEpisodeId[episode.id] = bgmFile
        }
    }

    return withContext(Dispatchers.IO) {
        FcpXmlTimelineExporter().exportMultiChapterFcpXml(
            project = project.toEntity(),
            episodesWithShots = episodesWithShots,
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = (options ?: projectFcpOptions(project.aspectRatio)).copy(
                sfxMixSpecs = loadShotSfxMixSpecs(shotsByEpisode.values.flatten().mapTo(hashSetOf()) { it.id }) + options?.sfxMixSpecs.orEmpty()
            ),
            bgmFilesByEpisodeId = bgmFilesByEpisodeId,
            shotPlans = timelines.values.flatMap { it.entries }.associateBy { it.shotId },
            boundariesByEpisode = timelines.mapValues { it.value.boundaries }
        )
    }
}

/**
 * 导出单集影视级 ASS (v4+) 字幕文件，自动关联项目角色名称表以支持按角色稳定配色，
 * 并可选附带 `shotId -> 译文` 的双语副字幕映射。
 */
suspend fun DramaRepository.exportEpisodeAssSubtitles(
    projectId: String,
    episodeId: String,
    outputFile: File,
    translations: Map<String, String> = emptyMap(),
    config: AssStyleConfig = AssStyleConfig()
): File {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val episode = observeEpisodes(cleanProjectId).first()
        .firstOrNull { it.id == cleanEpisodeId }
        ?: error("未找到指定剧集: $cleanEpisodeId")
    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    val characters = observeCharacters(cleanProjectId).first()
    val characterNameById = characters.associate { it.id to it.name }
    val episodeTitle = episode.title.trim().ifEmpty { "第${episode.episodeNumber}集" }

    // 有成片时严格对齐成片时间线（只导出进成片的镜头、计入片头、复用成片时长）
    val timeline = buildEpisodeTimeline(cleanEpisodeId, shots)
    val timelineShots = timeline.selectShots(shots)
    require(timelineShots.isNotEmpty()) { "当前剧集暂无可导出的分镜，无法导出字幕" }

    return withContext(Dispatchers.IO) {
        AssSubtitleExporter.exportAss(
            episodeTitle = episodeTitle,
            shots = timelineShots.map { it.toEntity() },
            translations = translations,
            outputFile = if (timeline.isDraft && outputFile.parentFile == exportsDir) {
                File(timeline.subtitleDir(exportsDir), outputFile.name)
            } else outputFile,
            config = config,
            characterNameById = characterNameById,
            plannedShotDurationsMs = timeline.entries.associate { it.shotId to it.durationMs },
            introDurationMs = if (timeline.hasFilmShots) timeline.introDurationMs else 0L
        )
    }
}

/**
 * 将导演镜头语言与光影预设 [preset] 批量应用至指定分集的未锁定镜头。
 *
 * - 严格跳过已锁定镜头（通过 [DramaRepository.getLockedShotIds] 校验）。
 * - 存在实际待修改镜头时，在写回前自动调用 [DramaRepository.saveEpisodeSnapshot] 创建回滚快照。
 * - 返回实际被修改并落库的镜头数量。
 */
suspend fun DramaRepository.applyPromptPresetToEpisodeShots(
    projectId: String,
    episodeId: String,
    preset: PromptPreset,
    onCommitted: (StoryboardEditStep) -> Unit = {}
): Int {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    if (shots.isEmpty()) return 0
    require(dao.getEpisode(cleanEpisodeId)?.projectId == cleanProjectId) { "章节不属于当前项目" }

    val lockedShotIds = getLockedShotIds()
    val tmpDirPath = System.getProperty("java.io.tmpdir")?.takeIf { it.isNotBlank() } ?: "."
    val presetHelper = presetStore(File(tmpDirPath))
    val modifiedShots = shots.mapNotNull { shot ->
        val isLocked = shot.id in lockedShotIds
        if (isLocked) {
            null
        } else {
            val updated = presetHelper.applyPresetToShot(
                shot = shot,
                preset = preset,
                isLocked = false
            )
            if (updated.visualPrompt != shot.visualPrompt || updated.cameraMovement != shot.cameraMovement) {
                updated
            } else {
                null
            }
        }
    }

    if (modifiedShots.isEmpty()) return 0

    val presetLabel = preset.name.trim().ifEmpty { preset.id }
    val saved = commitAutomaticShotEdits(cleanProjectId, cleanEpisodeId, shots, modifiedShots, "应用预设前自动备份: $presetLabel")
    onCommitted(StoryboardEditStep("全集套用预设「$presetLabel」", shots, saved))
    return modifiedShots.size
}

/**
 * 构建面向目标平台 [platform] 的发行包。传入 [episodeId] 时只交付该集当前版本；
 * 省略时保留项目级文案、合集或可选媒体的归档接口。
 */
suspend fun DramaRepository.buildProjectPublishPackage(
    projectId: String,
    platform: PublishPlatformPreset,
    videoFile: File?,
    coverFile: File?,
    outputRootDir: File,
    subtitleFiles: List<File> = emptyList(),
    includeAiDisclosure: Boolean = true,
    customTags: List<String> = emptyList(),
    createZip: Boolean = true,
    episodeId: String? = null
): PublishPackageResult {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    val target = episodeId?.trim()
    require(target == null || target.isNotEmpty()) { "剧集 ID 不能为空" }
    suspend fun snapshot() = runInRoomTransaction {
        val project = dao.getProject(cleanProjectId) ?: error("未找到指定项目: $cleanProjectId")
        val episodes = if (target == null) dao.getProjectEpisodes(cleanProjectId).sortedBy { it.episodeNumber } else {
            val episode = dao.getEpisode(target) ?: error("未找到指定剧集: $target")
            require(episode.projectId == cleanProjectId) { "剧集不属于当前项目" }
            listOf(episode)
        }
        val shots = if (target == null) dao.getProjectShots(cleanProjectId) else dao.getEpisodeShots(target)
        val nativeCover = if (target != null && coverFile != null) {
            val supported = platform.coverAspectRatio.split('/').map { it.trim() }
            val ratio = com.huangguo.drama.media.CoverAspectPreset.entries.map { it.ratio }.firstOrNull {
                (it in supported || "ORIGINAL" in supported) && episodeCoverFile(exportsDir, cleanProjectId, target, it) == coverFile
            }
            require(ratio != null && coverFile.isFile && coverFile.canRead() && coverFile.length() > 0L) {
                "请先生成本集对应画幅的封面"
            }
            mapOf(ratio to coverFile)
        } else emptyMap()
        if (target != null) {
            require(subtitleFiles.none { it.parentFile == File(exportsDir, "drafts") || it.lastModified() < episodes.single().exportedAt }) {
                "字幕早于当前成片或为草稿，请重新导出后再打包"
            }
        }
        PublishPackageRequest(
            project = project,
            coverFilesByAspect = nativeCover,
            episodes = episodes,
            shotsByEpisode = shots.groupBy { it.episodeId }.mapValues { (_, list) -> list.sortedBy { it.shotIndex } },
            videoFile = videoFile,
            coverFile = coverFile,
            subtitleFiles = subtitleFiles,
            platform = platform,
            includeAiDisclosure = includeAiDisclosure,
            customTags = customTags,
            episodeId = target
        )
    }

    return withContext(Dispatchers.IO) {
        val request = snapshot()
        if (target == null) return@withContext PublishPackageGenerator.generatePublishPackage(request, outputRootDir, createZip)
        val film = requireNotNull(videoFile) { "请先导出当前集成片" }
        require(film.isFile && film.canRead() && film.length() > 0L) { "当前集成片缺失、为空或不可读，请重新导出" }
        fun filmVersion() = Files.readAttributes(film.toPath(), BasicFileAttributes::class.java).let {
            Triple(it.fileKey()?.toString(), it.size(), it.lastModifiedTime())
        }
        val before = filmVersion()
        // 发行包可能很大。写包期间不持有数据库事务；完成时复核版本，失败只清理本次生成物。
        Files.createDirectories(outputRootDir.toPath())
        val delivery = Files.createTempDirectory(outputRootDir.toPath(), "delivery_").toFile()
        try {
            val result = PublishPackageGenerator.generatePublishPackage(request, delivery, createZip)
            ensureActive()
            check(snapshot() == request && filmVersion() == before) { "发行打包期间章节或成片已变化，请重新打包" }
            result
        } catch (failure: Throwable) {
            delivery.deleteRecursively()
            throw failure
        }
    }
}

/**
 * 获取基于 [baseDir] 的跨集服化道与状态连续性台账存储实例。
 */
fun DramaRepository.continuityStore(baseDir: File): ContinuityStateStore =
    ContinuityStateStore.shared(baseDir)

/**
 * 获取基于 [baseDir] 的导演镜头语言与光影预设模板库存储实例。
 */
fun DramaRepository.presetStore(baseDir: File): PromptPresetStore =
    PromptPresetStore(baseDir)

private fun resolveExistingFile(path: String): File? {
    val trimmed = path.trim()
    if (trimmed.isEmpty()) return null
    val file = File(trimmed)
    return if (file.exists() && file.isFile) file else null
}
