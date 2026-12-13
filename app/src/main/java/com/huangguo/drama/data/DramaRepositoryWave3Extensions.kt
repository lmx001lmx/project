package com.huangguo.drama.data

import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.media.AssStyleConfig
import com.huangguo.drama.media.AssSubtitleExporter
import com.huangguo.drama.media.FcpXmlExportOptions
import com.huangguo.drama.media.FcpXmlExportResult
import com.huangguo.drama.media.FcpXmlTimelineExporter
import com.huangguo.drama.media.PublishPackageGenerator
import com.huangguo.drama.media.PublishPackageRequest
import com.huangguo.drama.media.PublishPackageResult
import com.huangguo.drama.media.PublishPlatformPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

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

/**
 * 导出单集 FCPXML 1.10 工程文件，自动收集审片批注与单集 BGM 音轨。
 */
suspend fun DramaRepository.exportEpisodeFcpXmlBundle(
    projectId: String,
    episodeId: String,
    outputFile: File,
    options: FcpXmlExportOptions = FcpXmlExportOptions()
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
    val timeline = buildEpisodeTimeline(cleanEpisodeId, shots)

    return withContext(Dispatchers.IO) {
        FcpXmlTimelineExporter().exportEpisodeFcpXml(
            project = project.toEntity(),
            episode = episode.toEntity(),
            shots = timeline.selectShots(shots).map { it.toEntity() },
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = options,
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
    options: FcpXmlExportOptions = FcpXmlExportOptions()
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
        episode.id to buildEpisodeTimeline(episode.id, shotsByEpisode[episode.id].orEmpty())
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
            options = options,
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
            outputFile = outputFile,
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
    preset: PromptPreset
): Int {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    if (shots.isEmpty()) return 0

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
    try {
        saveEpisodeSnapshot(
            projectId = cleanProjectId,
            episodeId = cleanEpisodeId,
            label = "应用预设前自动备份: $presetLabel"
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // 快照失败不阻断主流程
    }

    for (updatedShot in modifiedShots) {
        saveShot(updatedShot)
    }
    return modifiedShots.size
}

/**
 * 构建指定项目面向目标平台 [platform] 的多平台发行包（含元数据 JSON、发布文案、媒体拷贝及 ZIP 包）。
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
    createZip: Boolean = true
): PublishPackageResult {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    val project = observeProject(cleanProjectId).first()
        ?: error("未找到指定项目: $cleanProjectId")
    val episodes = observeEpisodes(cleanProjectId).first()
        .sortedBy { it.episodeNumber }
    val shotsByEpisode = observeProjectShots(cleanProjectId).first()
        .groupBy { it.episodeId }
        .mapValues { (_, list) ->
            list.sortedBy { it.shotIndex }.map { it.toEntity() }
        }

    val request = PublishPackageRequest(
        project = project.toEntity(),
        episodes = episodes.map { it.toEntity() },
        shotsByEpisode = shotsByEpisode,
        videoFile = videoFile,
        coverFile = coverFile,
        subtitleFiles = subtitleFiles,
        platform = platform,
        includeAiDisclosure = includeAiDisclosure,
        customTags = customTags
    )

    return withContext(Dispatchers.IO) {
        PublishPackageGenerator.generatePublishPackage(
            request = request,
            outputRootDir = outputRootDir,
            createZip = createZip
        )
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
