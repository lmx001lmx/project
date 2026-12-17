package com.huangguo.drama.data

import com.huangguo.drama.domain.EpisodePacingReport
import com.huangguo.drama.domain.EpisodePromptLintSummary
import com.huangguo.drama.domain.PacingOptimizeResult
import com.huangguo.drama.domain.PromptSafetyLintChecker
import com.huangguo.drama.domain.ShotPacingAndVarietyAnalyzer
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Wave-5 仓库扩展协调层。
 *
 * 通过同包 Kotlin 扩展函数组合 [DramaRepository] 已公开的响应式查询与持久化接口，
 * 在零修改 `DramaRepository.kt` 的前提下统一编排：
 * - 单集分镜提示词云端过审自检与一键安全改写（自动跳过锁定镜头并在写回前创建回滚快照）
 * - 单集分镜节奏与景别多样性评估与一键去单调优化（自动跳过锁定镜头并在写回前创建回滚快照）
 * - 基于剧集风格模板 [ProjectStyleTemplate] 一键创建新项目（自动套用画风/Moodboard/Seed/自定义预设）
 * - 将当前项目配置与自定义导演预设一键导出为可复用模板文件
 */

private const val MOODBOARD_NOTE_PREFIX = "[Moodboard]"

internal suspend fun DramaRepository.commitAutomaticShotEdits(
    projectId: String, episodeId: String, original: List<StoryboardShot>,
    modified: List<StoryboardShot>, label: String
): List<StoryboardShot> = lockedShotsMutex.withLock {
    runInRoomTransaction {
        check(dao.getEpisode(episodeId)?.projectId == projectId &&
            dao.getEpisodeShots(episodeId).map { it.toDomain() } == original) { "章节已变更，请重新分析" }
        val locked = getLockedShotIds()
        check(modified.none { it.id in locked }) { "分镜已锁定，请重新分析" }
        val previous = original.associateBy { it.id }
        val now = System.currentTimeMillis()
        val changes = modified.associate { shot ->
            val before = previous.getValue(shot.id)
            requireShotEditable(before)
            shot.id to shot.copy(updatedAt = now).invalidateChangedMedia(before)
        }
        saveSnapshotWithTakes(projectId, episodeId, label, original)
        dao.upsertShots(changes.values.map { it.toEntity() })
        dao.invalidateEpisodeExport(episodeId)
        original.map { changes[it.id] ?: it }
    }
}

/**
 * 对指定剧集的所有分镜执行提示词云端过审自检（按 [shotIndex] 排序）。
 */
suspend fun DramaRepository.lintEpisodePrompts(
    episodeId: String
): EpisodePromptLintSummary {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    val episode = dao.getEpisode(cleanEpisodeId)?.toDomain()
    val projectId = episode?.projectId ?: shots.firstOrNull()?.projectId.orEmpty()
    val project = if (projectId.isNotBlank()) observeProject(projectId).first() else null
    val characters = if (projectId.isNotBlank()) dao.getCharacters(projectId).map { it.toDomain() } else emptyList()
    val scenes = if (projectId.isNotBlank()) dao.getScenes(projectId).map { it.toDomain() } else emptyList()
    return PromptSafetyLintChecker.lintEpisodeShots(
        shots = shots,
        characters = characters,
        scenes = scenes,
        storyBibleNotes = project?.storyBibleNotes.orEmpty()
    )
}

/**
 * 对指定剧集的未锁定分镜执行提示词一键安全改写并落库。
 *
 * - 严格跳过已锁定镜头（通过 [DramaRepository.getLockedShotIds] 校验）。
 * - 存在实际待改写镜头时，在写回前自动调用 [DramaRepository.saveEpisodeSnapshot] 创建回滚快照。
 * - 返回实际被改写并落库的镜头数量。
 */
suspend fun DramaRepository.autoSanitizeEpisodePrompts(
    projectId: String,
    episodeId: String,
    onCommitted: (StoryboardEditStep) -> Unit = {}
): Int {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    if (shots.isEmpty()) return 0

    val lockedShotIds = getLockedShotIds()
    val modifiedShots = shots.mapNotNull { shot ->
        if (shot.id in lockedShotIds) {
            null
        } else {
            val sanitized = PromptSafetyLintChecker.sanitizePrompt(shot.visualPrompt)
            if (sanitized != shot.visualPrompt) {
                shot.copy(visualPrompt = sanitized)
            } else {
                null
            }
        }
    }

    if (modifiedShots.isEmpty()) return 0

    val saved = commitAutomaticShotEdits(cleanProjectId, cleanEpisodeId, shots, modifiedShots, "提示词安全改写前自动备份")
    onCommitted(StoryboardEditStep("一键过审改写（${modifiedShots.size} 镜）", shots, saved))
    return modifiedShots.size
}

/**
 * 对指定剧集的分镜序列执行节奏、景别与运镜多样性分析（按 [shotIndex] 排序）。
 */
suspend fun DramaRepository.analyzeEpisodePacing(
    episodeId: String
): EpisodePacingReport {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    return ShotPacingAndVarietyAnalyzer.analyze(shots)
}

/**
 * 对指定剧集的单调连续镜头执行一键节奏与景别/运镜优化并落库。
 *
 * - 严格跳过已锁定镜头（通过 [DramaRepository.getLockedShotIds] 传入优化器并做二次校验）。
 * - 存在实际待修改镜头时，在写回前自动调用 [DramaRepository.saveEpisodeSnapshot] 创建回滚快照。
 * - 返回包含优化前后评分与修改统计的 [PacingOptimizeResult]。
 */
suspend fun DramaRepository.autoOptimizeEpisodePacing(
    projectId: String,
    episodeId: String,
    onCommitted: (StoryboardEditStep) -> Unit = {}
): PacingOptimizeResult {
    val cleanProjectId = projectId.trim()
    val cleanEpisodeId = episodeId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    require(cleanEpisodeId.isNotEmpty()) { "剧集 ID 不能为空" }

    val shots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    val lockedShotIds = getLockedShotIds()

    val result = ShotPacingAndVarietyAnalyzer.optimizeMonotonousShots(
        shots = shots,
        lockedShotIds = lockedShotIds
    )

    val originalById = shots.associateBy { it.id }
    val modifiedShots = result.updatedShots.filter { updated ->
        if (updated.id in lockedShotIds) {
            false
        } else {
            val original = originalById[updated.id]
            original == null || updated != original
        }
    }

    if (modifiedShots.isEmpty()) return result
    val saved = commitAutomaticShotEdits(
        cleanProjectId, cleanEpisodeId, shots, modifiedShots, "镜头节奏优化前自动备份"
    )
    onCommitted(StoryboardEditStep("一键节奏优化（${modifiedShots.size} 镜）", shots, saved))
    return result.copy(updatedShots = saved)
}

/**
 * 基于风格模板 [template] 创建新项目，并自动套用模板的视觉风格、Moodboard、全局随机种子及自定义导演预设。
 */
suspend fun DramaRepository.createProjectFromStyleTemplate(
    title: String,
    template: ProjectStyleTemplate,
    baseDir: File,
    providerId: String = "local_demo"
): DramaProject {
    val cleanTitle = title.trim().ifEmpty {
        template.name.trim().ifEmpty { "未命名短剧" }
    }
    val visualStyle = template.visualStyleTag.trim()
        .ifEmpty { "精致国漫厚涂质感，35mm自然光影" }
    val logline = template.description.trim()
        .ifEmpty { "基于风格模板「${template.name.trim().ifEmpty { template.templateId }}」创建" }
    val inferredGenre = inferGenreFromTemplate(template)

    val created = createProject(
        title = cleanTitle,
        genre = inferredGenre,
        logline = logline,
        visualStyle = visualStyle,
        providerId = providerId
    )

    val moodboardPrompt = template.moodboardPrompt.trim()
    val matchedPlatform: String? = template.defaultPlatformName.trim().ifBlank { null }

    var persistedProject = created
    val nextStoryBibleNotes = if (moodboardPrompt.isNotEmpty()) {
        "$MOODBOARD_NOTE_PREFIX $moodboardPrompt"
    } else {
        created.storyBibleNotes
    }
    val nextAspectRatio = when (matchedPlatform?.uppercase()) {
        "COMIC_STRIP", "9:16" -> ComicAspectRatio.PORTRAIT_9_16.ratio
        "LANDSCAPE", "16:9" -> ComicAspectRatio.LANDSCAPE_16_9.ratio
        "COMIC_PAGE", "3:4" -> ComicAspectRatio.PORTRAIT_3_4.ratio
        null -> created.aspectRatio
        else -> ComicAspectRatio.PORTRAIT_3_4.ratio
    }
    if (nextStoryBibleNotes != created.storyBibleNotes || nextAspectRatio != created.aspectRatio) {
        persistedProject = created.copy(
            storyBibleNotes = nextStoryBibleNotes,
            aspectRatio = nextAspectRatio
        )
        updateProject(persistedProject)
    }

    val moodboardUrl = if (
        moodboardPrompt.startsWith("http://", ignoreCase = true) ||
        moodboardPrompt.startsWith("https://", ignoreCase = true)
    ) {
        moodboardPrompt
    } else {
        ""
    }
    val moodboardLocalPath = if (moodboardUrl.isEmpty() && moodboardPrompt.isNotEmpty()) {
        val candidateFile = File(moodboardPrompt)
        if (candidateFile.exists() && candidateFile.isFile) candidateFile.absolutePath else ""
    } else {
        ""
    }

    if (moodboardLocalPath.isNotEmpty() || moodboardUrl.isNotEmpty() || template.globalSeed != null) {
        updateProjectStyleControls(
            projectId = created.id,
            moodboardLocalPath = moodboardLocalPath,
            moodboardUrl = moodboardUrl,
            globalSeed = template.globalSeed
        )
    }

    val presetsJson = template.customPresetsJson.trim()
    if (presetsJson.isNotEmpty() && presetsJson != "[]") {
        withContext(Dispatchers.IO) {
            presetStore(baseDir).importCustomPresetsJson(presetsJson)
        }
    }

    return observeProject(created.id).first() ?: persistedProject
}

/**
 * 将指定项目的视觉风格、Moodboard、全局随机种子及 [baseDir] 中的自定义导演预设导出为模板 JSON 文件，
 * 并原子落盘至 [templatesDir] 目录。
 */
suspend fun DramaRepository.exportCurrentProjectAsTemplate(
    projectId: String,
    templateName: String,
    templatesDir: File,
    baseDir: File
): File {
    val cleanProjectId = projectId.trim()
    val cleanTemplateName = templateName.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    require(cleanTemplateName.isNotEmpty()) { "模板名称不能为空" }

    val project = observeProject(cleanProjectId).first()
        ?: error("未找到指定项目: $cleanProjectId")
    val styleControls = getProjectStyleControls(cleanProjectId)
    val customPresetsJson = withContext(Dispatchers.IO) {
        presetStore(baseDir).exportCustomPresetsJson()
    }

    val moodboardPrompt = extractMoodboardPrompt(project.storyBibleNotes)
        .ifEmpty { styleControls.moodboardUrl.trim() }
        .ifEmpty { styleControls.moodboardLocalPath.trim() }

    val defaultPlatformName = when (project.aspectRatio.trim()) {
        "9:16" -> "COMIC_STRIP"
        else -> "COMIC_PAGE"
    }

    val templateId = "tpl_${UUID.randomUUID().toString().take(8)}"
    val template = ProjectStyleTemplate(
        templateId = templateId,
        name = cleanTemplateName,
        description = project.logline.trim(),
        visualStyleTag = project.visualStyle.trim(),
        moodboardPrompt = moodboardPrompt,
        globalSeed = styleControls.globalSeed,
        customPresetsJson = customPresetsJson,
        defaultPlatformName = defaultPlatformName
    )

    val safeSlug = sanitizeTemplateFileSlug(cleanTemplateName).ifEmpty { templateId }
    val outputFile = File(templatesDir, "${safeSlug}_${templateId}.json")

    return withContext(Dispatchers.IO) {
        ProjectTemplateManager.saveTemplateToFile(template, outputFile)
    }
}

private fun inferGenreFromTemplate(template: ProjectStyleTemplate): DramaGenre {
    val text = "${template.name} ${template.visualStyleTag} ${template.description}"
    return when {
        listOf("古装", "武侠", "仙侠", "玄幻", "权谋", "长安").any { text.contains(it) } ->
            DramaGenre.ANCIENT_MYSTERY
        listOf("赛博", "科幻", "末世", "霓虹", "机甲").any { text.contains(it) } ->
            DramaGenre.CYBER_SCI_FI
        listOf("漫剧", "二次元", "国漫", "动漫").any { text.contains(it) } ->
            DramaGenre.AI_COMIC
        listOf("战神", "逆袭", "热血").any { text.contains(it) } ->
            DramaGenre.GOD_OF_WAR
        else -> DramaGenre.DOMINEERING_CEO
    }
}

private fun extractMoodboardPrompt(storyBibleNotes: String): String {
    if (storyBibleNotes.isBlank()) return ""
    val matchedLine = storyBibleNotes.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith(MOODBOARD_NOTE_PREFIX, ignoreCase = true) }
        ?: return ""
    return matchedLine.removePrefix(MOODBOARD_NOTE_PREFIX).trim()
}

private fun sanitizeTemplateFileSlug(name: String): String {
    val cleaned = buildString {
        for (ch in name.trim()) {
            if (ch.isLetterOrDigit() || ch == '_' || ch == '-') {
                append(ch)
            } else if (ch.isWhitespace()) {
                append('_')
            }
        }
    }.trim('_', '-')
    return cleaned.take(40)
}
