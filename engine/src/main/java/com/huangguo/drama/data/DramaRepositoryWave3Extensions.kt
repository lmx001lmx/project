package com.huangguo.drama.data
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.data.local.toEntity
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

suspend fun DramaRepository.exportEpisodeAssSubtitles(
    projectId: String,
    episodeId: String,
    outputFile: File,
    translations: Map<String, String> = emptyMap(),
    styleName: String = "comic_default"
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
            if (updated.visualPrompt != shot.visualPrompt) {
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
