package com.huangguo.drama.data

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.CharacterCastAnalytics
import com.huangguo.drama.domain.CharacterRelationAnalyzer
import com.huangguo.drama.domain.model.StoryboardShot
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
 * 并将分配后的 `voiceId` 与语速写回数据库及角色语速配置。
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
fun DramaRepository.exportActualCostLedgerCsv(
    ledgerFile: File,
    outputCsvFile: File
): File {
    val entries = if (Files.notExists(ledgerFile.toPath())) emptyList() else ledgerFile.useLines { lines ->
        ActualCostLedgerAnalyzer.parseLines(lines.asIterable()).filterNot { it.historicalCopy }
    }
    val parent = checkNotNull(outputCsvFile.absoluteFile.parentFile)
    Files.createDirectories(parent.toPath())
    val tempFile = File.createTempFile(".ledger_", ".tmp", parent)
    try {
        FileOutputStream(tempFile).use { fos ->
            fos.bufferedWriter(Charsets.UTF_8).use { writer ->
                ActualCostLedgerAnalyzer.writeCsv(writer, entries)
                writer.flush()
                fos.fd.sync()
            }
        }
        try {
            Files.move(tempFile.toPath(), outputCsvFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tempFile.toPath(), outputCsvFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(tempFile.toPath())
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

