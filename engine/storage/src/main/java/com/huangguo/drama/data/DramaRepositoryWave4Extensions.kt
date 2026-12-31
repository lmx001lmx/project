package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.domain.CharacterCastAnalytics
import com.huangguo.drama.domain.CharacterRelationAnalyzer
import com.huangguo.drama.domain.ComicPanelCast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

suspend fun DramaRepository.analyzeProjectCharacterRelations(
    projectId: String
): CharacterCastAnalytics {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    observeProject(cleanProjectId).first()
        ?: error("未找到指定项目: $cleanProjectId")
    val characters = observeCharacters(cleanProjectId).first()
    val comicReport = withContext(Dispatchers.IO) {
        val chapters = comicBookStore.archiveChapters(cleanProjectId).filter { it.isPrimaryEdition }
        if (chapters.isEmpty()) return@withContext null
        val panels = chapters.flatMap { chapter ->
            chapter.panels.map { panel ->
                val speakers = panel.bubbles.filterNot {
                    it.type == ComicBubbleType.NARRATION || it.type == ComicBubbleType.SFX
                }.map { it.speaker }
                ComicPanelCast(chapter.id, panel.characterNames + speakers)
            }
        }
        CharacterRelationAnalyzer.analyzeComic(characters, panels)
    }
    if (comicReport != null) return comicReport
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

fun DramaRepository.exportActualCostLedgerCsv(
    ledgerFile: File,
    outputCsvFile: File
): File {
    val entries = if (Files.notExists(ledgerFile.toPath())) emptyList() else ledgerFile.useLines { lines ->
        ActualCostLedgerAnalyzer.parseLines(lines.asIterable()).filter { it.isVisibleCostDetail }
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
 * 将漫画风格模板 [template] 一键复刻应用到指定项目：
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

