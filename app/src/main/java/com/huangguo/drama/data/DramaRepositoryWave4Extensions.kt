package com.huangguo.drama.data

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.CharacterCastAnalytics
import com.huangguo.drama.domain.CharacterRelationAnalyzer
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.StoryboardPdfExporter
import com.huangguo.drama.media.StoryboardPdfOptions
import com.huangguo.drama.media.StoryboardPdfResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Wave-4 仓库扩展协调层（方案 H-1）。
 *
 * 通过同包 Kotlin 扩展函数组合 [DramaRepository] 已公开的响应式查询与持久化接口，
 * 在零修改 `DramaRepository.kt` 的前提下统一编排：
 * - 单集导演分镜故事板 PDF 导出（自动聚合项目、剧集、分镜与审片批注）
 * - 角色声线智能分角（自动分配音色与语速并写回数据库及语速侧车）
 * - 项目角色出场频次与共现关系图谱分析
 * - 分镜多版本 Take 候选列表解析、定稿切换与安全清理
 * - 实际花费 JSONL 账本导出为 CSV
 * - 剧集风格模板一键复刻应用（同步视觉风格、全局种子与自定义导演预设库）
 */

/**
 * 导出单集可打印导演分镜故事板 PDF，自动聚合项目、剧集、排序后的分镜列表与审片批注。
 */
suspend fun DramaRepository.exportEpisodeStoryboardPdfBundle(
    projectId: String,
    episodeId: String,
    outputFile: File,
    options: StoryboardPdfOptions = StoryboardPdfOptions()
): StoryboardPdfResult {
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

    return withContext(Dispatchers.IO) {
        StoryboardPdfExporter.exportEpisodeStoryboardPdf(
            project = project.toEntity(),
            episode = episode.toEntity(),
            shots = shots.map { it.toEntity() },
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = options
        )
    }
}

/**
 * 为指定项目的所有角色执行智能声线分角（[VoiceAutoCastingEngine]），
 * 并将分配后的 `voiceId` 与语速写回数据库及角色语速配置。
 */
suspend fun DramaRepository.autoCastProjectVoices(
    projectId: String,
    overwriteExisting: Boolean = false
): VoiceCastingResult {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    observeProject(cleanProjectId).first()
        ?: error("未找到指定项目: $cleanProjectId")
    val characters = observeCharacters(cleanProjectId).first()
    val result = VoiceAutoCastingEngine.autoCastCharacters(
        characters = characters,
        overwriteExisting = overwriteExisting
    )

    val originalById = characters.associateBy { it.id }
    val changes = result.updatedCharacters.filter { it.voiceId != originalById.getValue(it.id).voiceId }
    val speeds = result.decisions.filterNot { it.skipped }.associate { it.characterId to it.assignedSpeed }
    // Validate the entire cast before committing any of it. A locked speaker late in the
    // list must not leave earlier characters with partial assignments or sidecar updates.
    runInRoomTransaction {
        check(dao.getCharacters(cleanProjectId).map { it.toDomain() }.associateBy { it.id } == originalById) {
            "分配音色期间角色已变化，请重试"
        }
        applyVoiceAssignments(cleanProjectId, changes, speeds)
    }

    return result
}

/**
 * 统计指定项目的角色出场频次、跨集分布、高频对手戏共现关系及未出场角色列表。
 */
suspend fun DramaRepository.analyzeProjectCharacterRelations(
    projectId: String
): CharacterCastAnalytics {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    observeProject(cleanProjectId).first()
        ?: error("未找到指定项目: $cleanProjectId")
    val characters = observeCharacters(cleanProjectId).first()
    val episodes = observeEpisodes(cleanProjectId).first()
        .sortedBy { it.episodeNumber }
    val shots = observeProjectShots(cleanProjectId).first()
        .sortedBy { it.shotIndex }

    return CharacterRelationAnalyzer.analyze(
        characters = characters,
        episodes = episodes,
        shots = shots
    )
}

/**
 * 列出指定分镜的统一多版本候选 Take 列表（合并 Room Take 记录、磁盘历史归档与当前定稿）。
 */
suspend fun DramaRepository.listShotTakeCandidates(
    shotId: String
): List<TakeCandidateInfo> {
    val (shot, takes) = findShotAndProjectTakes(shotId) ?: return emptyList()
    val takeRecords = listShotTakes(shot.id)
    return TakeStorageCleaner.parseCandidates(
        shot = shot,
        takes = takes,
        takeRecords = takeRecords
    )
}

/**
 * 将指定分镜的候选版本 [takeId] 切换为最终定稿。
 * 支持 Room [ShotTake] 记录、磁盘归档 `disk_...` 候选以及当前定稿 `current_...`。
 */
suspend fun DramaRepository.selectShotFinalTake(
    shotId: String,
    takeId: String
): Boolean {
    val cleanShotId = shotId.trim()
    val cleanTakeId = takeId.trim()
    if (cleanShotId.isEmpty() || cleanTakeId.isEmpty()) return false

    val (shot, takes) = findShotAndProjectTakes(cleanShotId) ?: return false
    requireShotEditable(shot)
    val matchedTake = takes.firstOrNull { it.id == cleanTakeId }
    if (matchedTake != null) {
        selectShotTake(shot.id, matchedTake)
        return true
    }

    val takeRecords = listShotTakes(shot.id)
    val candidates = TakeStorageCleaner.parseCandidates(
        shot = shot,
        takes = takes,
        takeRecords = takeRecords
    )
    val matchedCandidate = candidates.firstOrNull { it.takeId == cleanTakeId } ?: return false

    if (matchedCandidate.isCurrentFinal && shot.localVideoPath.isNotBlank()) {
        return true
    }

    val videoPath = matchedCandidate.videoPath.trim()
    if (videoPath.isEmpty()) return false

    val localFile = File(videoPath)
    if (localFile.exists() && localFile.isFile) {
        return restoreShotTake(shot.id, localFile.absolutePath).isSuccess
    }

    // The remaining candidates are disk archives. A missing file cannot become a remote URL.
    return false
}

/**
 * 安全清理指定分镜除 [keepTakeId] 以外的废弃本地 Take 视频文件，
 * 自动保护当前定稿、口型同步成片、关键帧、音频及同项目其他分镜引用的文件。
 */
suspend fun DramaRepository.cleanupObsoleteShotTakes(
    shotId: String,
    keepTakeId: String
): TakeCleanupReport {
    val cleanShotId = shotId.trim()
    val cleanKeepTakeId = keepTakeId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }
    require(cleanKeepTakeId.isNotEmpty()) { "保留的 Take ID 不能为空" }

    val (shot, takes) = findShotAndProjectTakes(cleanShotId)
        ?: error("未找到指定分镜: $cleanShotId")
    requireShotEditable(shot)

    val takeRecords = listShotTakes(shot.id)
    val candidates = TakeStorageCleaner.parseCandidates(
        shot = shot,
        takes = takes,
        takeRecords = takeRecords
    )

    val kept = candidates.firstOrNull { it.takeId == cleanKeepTakeId }
        ?: return TakeCleanupReport(0, 0L, shot.localVideoPath.takeIf { it.isNotBlank() })
    check(kept.isCurrentFinal) { "当前分镜未定稿或定稿已变更，请先显式选择定稿再清理历史版本" }
    val keptTake = takes.firstOrNull { it.id == cleanKeepTakeId }
    val path = kept.videoPath.trim()
    check(withContext(Dispatchers.IO) { File(path).let { it.isFile && it.length() > 0L } } ||
        (keptTake != null && keptTake.localVideoPath.isBlank() && keptTake.remoteVideoUrl.isNotBlank())) {
        "保留的 Take 已丢失，未清理其他版本"
    }
    // Cleanup is never a selection action; it cannot promote a stale candidate or reset a task.
    runInRoomTransaction {
        check(findShotAndProjectTakes(shot.id) == (shot to takes)) { "分镜或历史版本已变更，请刷新重试" }
        requireShotEditable(shot)
        // The source of the current lip-sync is required to replace or invalidate its voice.
        val rollbackTakeId = originalBeforeLipSync(shot, takes)?.id.orEmpty()
        dao.deleteObsoleteShotTakes(shot.id, cleanKeepTakeId, rollbackTakeId)
    }
    val protectedPaths = collectAllReferencedCanonicalPathsWave7()
    return withContext(Dispatchers.IO) {
        TakeStorageCleaner.cleanupObsoleteTakes(
            shot = shot,
            candidates = candidates,
            keepTakeId = cleanKeepTakeId,
            protectedPaths = protectedPaths
        ).second
    }
}

/**
 * 从指定的 JSONL 账本文件 [ledgerFile] 解析实际花费记录，并导出为 RFC4180 兼容 CSV 文件 [outputCsvFile]。
 */
fun DramaRepository.exportActualCostLedgerCsv(
    ledgerFile: File,
    outputCsvFile: File
): File {
    val lines = if (ledgerFile.exists() && ledgerFile.isFile) {
        ledgerFile.readLines(Charsets.UTF_8)
    } else {
        emptyList()
    }
    val entries = ActualCostLedgerAnalyzer.parseLines(lines)
    val csvContent = ActualCostLedgerAnalyzer.toCsv(entries.filterNot { it.historicalCopy })

    val parent = outputCsvFile.parentFile
    if (parent != null && !parent.exists()) {
        parent.mkdirs()
    }
    val tempFile = File(parent ?: outputCsvFile.absoluteFile.parentFile, ".${outputCsvFile.name}.tmp")
    FileOutputStream(tempFile).use { fos ->
        fos.write(csvContent.toByteArray(Charsets.UTF_8))
        fos.flush()
        runCatching { fos.fd.sync() }
    }
    try {
        Files.move(
            tempFile.toPath(),
            outputCsvFile.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(
            tempFile.toPath(),
            outputCsvFile.toPath(),
            StandardCopyOption.REPLACE_EXISTING
        )
    }
    return outputCsvFile
}

/**
 * 将剧集风格模板 [template] 一键复刻应用到指定项目：
 * 1. 更新项目 `visualStyle`（若模板 `visualStyleTag` 非空）；
 * 2. 同步全局随机种子至项目风格控制（`updateProjectStyleControls`）；
 * 3. 若模板包含自定义导演预设 JSON，则导入至 [baseDir] 对应的 [PromptPresetStore]。
 */
suspend fun DramaRepository.applyProjectStyleTemplate(
    projectId: String,
    template: ProjectStyleTemplate,
    baseDir: File
): Boolean {
    val cleanProjectId = projectId.trim()
    if (cleanProjectId.isEmpty()) return false

    val project = observeProject(cleanProjectId).first() ?: return false

    val updatedVisualStyle = template.visualStyleTag.trim().ifEmpty { project.visualStyle }
    if (updatedVisualStyle != project.visualStyle) {
        updateProject(project.copy(visualStyle = updatedVisualStyle))
    }

    val currentControls = getProjectStyleControls(cleanProjectId)
    val nextSeed = template.globalSeed ?: currentControls.globalSeed
    if (nextSeed != currentControls.globalSeed) {
        updateProjectStyleControls(
            projectId = cleanProjectId,
            moodboardLocalPath = currentControls.moodboardLocalPath,
            moodboardUrl = currentControls.moodboardUrl,
            globalSeed = nextSeed
        )
    }

    val presetsJson = template.customPresetsJson.trim()
    if (presetsJson.isNotEmpty() && presetsJson != "[]") {
        presetStore(baseDir).importCustomPresetsJson(presetsJson)
    }

    return true
}

private suspend fun DramaRepository.findShotAndProjectTakes(
    shotId: String
): Pair<StoryboardShot, List<ShotTake>>? {
    val cleanShotId = shotId.trim()
    if (cleanShotId.isEmpty()) return null

    val shot = dao.getShot(cleanShotId)?.toDomain() ?: return null
    val takes = dao.getShotTakes(cleanShotId).map { it.toDomain() }
    return shot to takes
}
