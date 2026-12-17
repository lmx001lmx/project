package com.huangguo.drama.data

import kotlinx.coroutines.flow.first
import java.io.File

/**
 * 将导演镜头语言与光影预设 [preset] 批量应用至指定章节的未锁定镜头。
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
    require(cleanEpisodeId.isNotEmpty()) { "章节 ID 不能为空" }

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
    onCommitted(StoryboardEditStep("整章套用预设「$presetLabel」", shots, saved))
    return modifiedShots.size
}

/**
 * 获取基于 [baseDir] 的跨章服化道与状态连续性台账存储实例。
 */
fun DramaRepository.continuityStore(baseDir: File): ContinuityStateStore =
    ContinuityStateStore.shared(baseDir)

/**
 * 获取基于 [baseDir] 的导演镜头语言与光影预设模板库存储实例。
 */
fun DramaRepository.presetStore(baseDir: File): PromptPresetStore =
    PromptPresetStore(baseDir)
