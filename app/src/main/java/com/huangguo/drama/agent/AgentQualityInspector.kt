package com.huangguo.drama.agent

import com.huangguo.drama.LanOnlyCleartextInterceptor
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.util.Locale

@Serializable
data class InspectionIssue(
    val severity: String,
    val code: String,
    val targetId: String = "",
    val message: String,
    val suggestedAction: String
)

@Serializable
data class ProductionPreflightReport(
    val ready: Boolean,
    val readySlotCount: Int,
    val totalSlots: Int,
    val issues: List<InspectionIssue>,
    val summary: String
)

@Serializable
data class EpisodeQualityReport(
    val episodeId: String,
    val episodeNumber: Int,
    val readyToAssemble: Boolean,
    val totalShots: Int,
    val shotsWithKeyframe: Int,
    val shotsWithVideo: Int,
    val shotsWithAudio: Int,
    val missingKeyframeShotIds: List<String>,
    val missingVideoShotIds: List<String>,
    val failedShotIds: List<String>,
    val issues: List<InspectionIssue>,
    val summary: String,
    val missingAudioShotIds: List<String> = emptyList()
) {
    val score: Int get() {
        if (totalShots == 0) return 0
        val blocked = (missingAudioShotIds + missingVideoShotIds + failedShotIds).distinct().size
        return ((totalShots - blocked) * 100 / totalShots).coerceIn(0, if (readyToAssemble) 100 else 99)
    }
}

internal fun currentAgentExports(
    projectId: String, episodes: List<Episode>, shots: List<StoryboardShot>
): List<Episode> {
    if (projectId.isBlank()) return emptyList()
    val byEpisode = shots.groupBy { it.episodeId }
    return episodes.filter { ep ->
        ep.projectId == projectId && ep.exportedAt > 0L && ep.exportedVideoPath.endsWith(".mp4", true) &&
            byEpisode[ep.id].orEmpty().none { it.updatedAt > ep.exportedAt || it.localVideoPath == ep.exportedVideoPath ||
                it.lipSyncedVideoPath == ep.exportedVideoPath } && AgentQualityInspector.validMedia(ep.exportedVideoPath)
    }
}

object AgentQualityInspector {

    const val SEVERITY_BLOCKER = "BLOCKER"
    const val SEVERITY_WARNING = "WARNING"
    const val SEVERITY_INFO = "INFO"

    const val MIN_VALID_MEDIA_BYTES = 1024L
    const val STORAGE_BLOCKER_MB = 150L
    const val STORAGE_WARNING_MB = 500L
    const val MAX_RECOMMENDED_SHOT_DURATION_SEC = 30
    const val STUCK_SHOT_TIMEOUT_MS = 10L * 60L * 1000L

    private const val HEADER_PEEK_BYTES = 512

    private val IN_PROGRESS_STATUSES = setOf(
        ShotStatus.QUEUED,
        ShotStatus.SUBMITTING,
        ShotStatus.POLLING,
        ShotStatus.DOWNLOADING
    )

    private data class FileValidationResult(
        val isValid: Boolean,
        val reason: String = ""
    )

    fun inspectProductionPreflight(
        registry: AgentModelRegistryState,
        configuredKeyAliases: Set<String>,
        project: DramaProject?,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        availableStorageMb: Long? = null,
        budgetIssues: List<InspectionIssue> = emptyList()
    ): ProductionPreflightReport {
        val issues = budgetIssues.toMutableList()
        val normalizedAliases = configuredKeyAliases
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val allSlots = AgentModelSlot.entries
        var readySlotCount = 0

        for (slot in allSlots) {
            val profile = registry.profileFor(slot)
            if (profile == null) {
                val severity = when {
                    slot.isRequired -> SEVERITY_BLOCKER
                    slot == AgentModelSlot.VISION -> SEVERITY_INFO
                    else -> SEVERITY_WARNING
                }
                issues += InspectionIssue(
                    severity = severity,
                    code = if (slot.isRequired) "SLOT_UNBOUND" else "OPTIONAL_SLOT_UNBOUND",
                    targetId = slot.name,
                    message = if (slot.isRequired) {
                        "必填槽位 ${slot.label}（${slot.name}）尚未绑定模型配置。"
                    } else {
                        "可选生产槽位 ${slot.label}（${slot.name}）尚未绑定模型，对应环节可能降级或跳过。"
                    },
                    suggestedAction = if (slot.isRequired) {
                        "请在模型槽位配置中为 ${slot.label}（${slot.name}）绑定可用模型后再启动生产。"
                    } else {
                        "如需启用${slot.label}自动化生产，请在模型配置中心为 ${slot.name} 槽位绑定对应模型。"
                    }
                )
                continue
            }

            var slotReady = true

            if (profile.modelName.isBlank()) {
                slotReady = false
                issues += InspectionIssue(
                    severity = if (slot.isRequired) SEVERITY_BLOCKER else SEVERITY_WARNING,
                    code = "SLOT_MODEL_NAME_BLANK",
                    targetId = slot.name,
                    message = "槽位 ${slot.label}（${slot.name}）绑定的配置「${profile.name}」未填写模型名称。",
                    suggestedAction = "请在模型配置「${profile.name}」中补全 modelName 后重试。"
                )
            }

            val localFish = slot == AgentModelSlot.VOICE && profile.voiceProvider == TtsProviderType.FISH_SPEECH &&
                LanOnlyCleartextInterceptor.isLanOrLocalUrl(profile.baseUrl)
            if (profile.requiresApiKey && !localFish) {
                val alias = profile.apiKeyAlias.trim()
                if (alias.isEmpty() || alias !in normalizedAliases) {
                    slotReady = false
                    val aliasLabel = alias.ifEmpty { "未指定" }
                    issues += InspectionIssue(
                        severity = if (slot.isRequired) SEVERITY_BLOCKER else SEVERITY_WARNING,
                        code = "SLOT_KEY_MISSING",
                        targetId = slot.name,
                        message = "槽位 ${slot.label}（${slot.name}）已绑定「${profile.name}」，但 API Key（别名：$aliasLabel）未配置或不可用。",
                        suggestedAction = "请先在密钥管理中配置「${alias.ifEmpty { profile.id }}」的 API Key，或为 ${slot.name} 切换已就绪模型。"
                    )
                }
            }

            if (slotReady) {
                readySlotCount++
            }
        }

        if (availableStorageMb != null) {
            when {
                availableStorageMb < STORAGE_BLOCKER_MB -> {
                    issues += InspectionIssue(
                        severity = SEVERITY_BLOCKER,
                        code = "STORAGE_CRITICAL",
                        targetId = "storage",
                        message = "本地可用存储空间仅剩 ${availableStorageMb}MB，低于最低安全线 ${STORAGE_BLOCKER_MB}MB，视频渲染与合成极易失败。",
                        suggestedAction = "请立即清理本地缓存或释放至少 ${STORAGE_WARNING_MB}MB 存储空间后再启动生产。"
                    )
                }

                availableStorageMb < STORAGE_WARNING_MB -> {
                    issues += InspectionIssue(
                        severity = SEVERITY_WARNING,
                        code = "STORAGE_LOW",
                        targetId = "storage",
                        message = "本地可用存储空间仅剩 ${availableStorageMb}MB，低于建议阈值 ${STORAGE_WARNING_MB}MB，多集并发渲染可能受限。",
                        suggestedAction = "建议清理历史临时素材或释放更多本地存储空间。"
                    )
                }
            }
        }

        if (project == null) {
            issues += InspectionIssue(
                severity = SEVERITY_BLOCKER,
                code = "PROJECT_MISSING",
                targetId = "",
                message = "当前未加载目标剧集项目，无法执行后续分镜与素材生产。",
                suggestedAction = "请先在工作台创建项目或切换到已有项目。"
            )
        } else if (project.title.isBlank()) {
            issues += InspectionIssue(
                severity = SEVERITY_WARNING,
                code = "PROJECT_TITLE_BLANK",
                targetId = project.id,
                message = "当前项目标题为空，可能影响成片命名与剧场展示。",
                suggestedAction = "请先完善项目标题与故事简介后再继续生产。"
            )
        }

        for (character in characters) {
            val portraitRef = character.referenceImageUrl.trim()
            if (portraitRef.isEmpty()) {
                issues += InspectionIssue(
                    severity = SEVERITY_WARNING,
                    code = "CHARACTER_PORTRAIT_MISSING",
                    targetId = character.id,
                    message = "角色「${character.name}」缺少定妆照，分镜生图可能出现人物外观不一致。",
                    suggestedAction = "请先调用 generate_character_portraits 为缺失定妆照的角色生图"
                )
            } else if (!portraitRef.isRemoteUrl()) {
                val check = validateLocalMediaFile(portraitRef)
                if (!check.isValid) {
                    issues += InspectionIssue(
                        severity = SEVERITY_WARNING,
                        code = "CHARACTER_PORTRAIT_INVALID",
                        targetId = character.id,
                        message = "角色「${character.name}」的本地定妆照文件无效（${check.reason}）。",
                        suggestedAction = "请先调用 generate_character_portraits 为缺失定妆照的角色生图"
                    )
                }
            }
        }

        for (scene in scenes) {
            val localPath = scene.localImagePath.trim()
            val remoteRef = scene.referenceImageUrl.trim()
            when {
                localPath.isNotEmpty() -> {
                    val check = validateLocalMediaFile(localPath)
                    if (!check.isValid) {
                        issues += InspectionIssue(
                            severity = SEVERITY_WARNING,
                            code = "SCENE_ANCHOR_INVALID",
                            targetId = scene.id,
                            message = "场景「${scene.name}」的本地锚点图文件无效（${check.reason}）。",
                            suggestedAction = "请先在工作台 重新生成场景「${scene.name}」的锚点概念图。"
                        )
                    }
                }

                remoteRef.isNotEmpty() -> {
                    if (!remoteRef.isRemoteUrl()) {
                        val check = validateLocalMediaFile(remoteRef)
                        if (!check.isValid) {
                            issues += InspectionIssue(
                                severity = SEVERITY_WARNING,
                                code = "SCENE_ANCHOR_INVALID",
                                targetId = scene.id,
                                message = "场景「${scene.name}」的锚点图路径无效（${check.reason}）。",
                                suggestedAction = "请先在工作台 重新生成场景「${scene.name}」的锚点概念图。"
                            )
                        }
                    }
                }

                else -> {
                    issues += InspectionIssue(
                        severity = SEVERITY_WARNING,
                        code = "SCENE_ANCHOR_MISSING",
                        targetId = scene.id,
                        message = "场景「${scene.name}」缺少场景锚点概念图，跨镜头环境风格可能漂移。",
                        suggestedAction = "请先在工作台 为缺失锚点图的场景生图。"
                    )
                }
            }
        }

        val blockerCount = issues.count { it.severity == SEVERITY_BLOCKER }
        val warningCount = issues.count { it.severity == SEVERITY_WARNING }
        val ready = blockerCount == 0
        val summary = if (ready) {
            "生产前检查通过：$readySlotCount/${allSlots.size} 个模型槽位就绪，0 项阻断问题，$warningCount 项提醒。"
        } else {
            "生产前检查未通过：$readySlotCount/${allSlots.size} 个模型槽位就绪，发现 $blockerCount 项阻断问题与 $warningCount 项提醒，请先处理阻断项。"
        }

        return ProductionPreflightReport(
            ready = ready,
            readySlotCount = readySlotCount,
            totalSlots = allSlots.size,
            issues = issues,
            summary = summary + budgetIssues.joinToString(" ") { it.message }
        )
    }

    private fun repair(shot: StoryboardShot, kind: String): String {
        val args = buildJsonObject {
            put("project_id", shot.projectId)
            put("shot_id", shot.id)
            put("media_type", kind)
        }
        return "${NovelAgentSkillAndCheckTools.TOOL_REGENERATE_SHOT_MEDIA} $args"
    }

    fun inspectEpisodeQuality(
        episode: Episode,
        shots: List<StoryboardShot>,
        verifyLocalFiles: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): EpisodeQualityReport {
        val issues = mutableListOf<InspectionIssue>()

        if (shots.isEmpty()) {
            issues += InspectionIssue(
                severity = SEVERITY_BLOCKER,
                code = "EPISODE_NO_SHOTS",
                targetId = episode.id,
                message = "第 ${episode.episodeNumber} 集《${episode.title}》分镜数量为 0，无法开展生图、生视频或成片合成。",
                suggestedAction = "请先调用 adapt_chapter_storyboard（chapter_number=${episode.episodeNumber}）为第 ${episode.episodeNumber} 集生成分镜脚本。"
            )
            return EpisodeQualityReport(
                episodeId = episode.id,
                episodeNumber = episode.episodeNumber,
                readyToAssemble = false,
                totalShots = 0,
                shotsWithKeyframe = 0,
                shotsWithVideo = 0,
                shotsWithAudio = 0,
                missingKeyframeShotIds = emptyList(),
                missingVideoShotIds = emptyList(),
                failedShotIds = emptyList(),
                issues = issues,
                summary = "第 ${episode.episodeNumber} 集暂无分镜，无法合成成片，请先生成分镜脚本。"
            )
        }

        val orderedShots = shots.sortedBy { it.shotIndex }
        var shotsWithKeyframe = 0
        var shotsWithVideo = 0
        var shotsWithAudio = 0
        val missingKeyframeShotIds = mutableListOf<String>()
        val missingVideoShotIds = mutableListOf<String>()
        val missingAudioShotIds = mutableListOf<String>()
        val failedShotIds = mutableListOf<String>()

        for (shot in orderedShots) {
            // 1. Duration check
            when {
                shot.durationSeconds <= 0 -> {
                    issues += InspectionIssue(
                        severity = SEVERITY_BLOCKER,
                        code = "SHOT_DURATION_INVALID",
                        targetId = shot.id,
                        message = "镜头 #${shot.shotIndex}（${shot.id}）时长异常（${shot.durationSeconds}s），必须大于 0 秒。",
                        suggestedAction = "请修正镜头 ${shot.id} 的时长为 2~15 秒后再渲染或合成。"
                    )
                }

                shot.durationSeconds > MAX_RECOMMENDED_SHOT_DURATION_SEC -> {
                    issues += InspectionIssue(
                        severity = SEVERITY_WARNING,
                        code = "SHOT_DURATION_EXCESSIVE",
                        targetId = shot.id,
                        message = "镜头 #${shot.shotIndex}（${shot.id}）时长达到 ${shot.durationSeconds}s，超过 ${MAX_RECOMMENDED_SHOT_DURATION_SEC}s 建议上限。",
                        suggestedAction = "建议将镜头 ${shot.id} 拆分为多个短镜头或将时长调整至 ${MAX_RECOMMENDED_SHOT_DURATION_SEC} 秒以内。"
                    )
                }
            }

            // 2. Generation status check (failed or stuck/in-progress)
            if (shot.status == ShotStatus.FAILED) {
                failedShotIds += shot.id
                val errorSuffix = if (shot.errorMessage.isNotBlank()) "：${shot.errorMessage.trim()}" else ""
                issues += InspectionIssue(
                    severity = SEVERITY_BLOCKER,
                    code = "SHOT_GENERATION_FAILED",
                    targetId = shot.id,
                    message = "镜头 #${shot.shotIndex}（${shot.id}）处于生成失败状态$errorSuffix。",
                    suggestedAction = "请调用 ${repair(shot, "video")} 重新生成镜头 ${shot.id}，必要时切换备用视频模型。"
                )
            } else if (shot.status in IN_PROGRESS_STATUSES) {
                val elapsedMs = if (shot.updatedAt > 0L) nowMs - shot.updatedAt else 0L
                if (elapsedMs > STUCK_SHOT_TIMEOUT_MS) {
                    val stuckMinutes = elapsedMs / 60_000L
                    issues += InspectionIssue(
                        severity = SEVERITY_BLOCKER,
                        code = "SHOT_STUCK_TIMEOUT",
                        targetId = shot.id,
                        message = "镜头 #${shot.shotIndex}（${shot.id}）在「${shot.status.label}」状态停留超过 ${stuckMinutes} 分钟，疑似任务超时卡住。",
                        suggestedAction = "请先取消或重置卡住的镜头 ${shot.id}，并调用 ${repair(shot, "video")} 重新提交渲染。"
                    )
                } else {
                    issues += InspectionIssue(
                        severity = SEVERITY_BLOCKER,
                        code = "SHOT_IN_PROGRESS",
                        targetId = shot.id,
                        message = "镜头 #${shot.shotIndex}（${shot.id}）仍在「${shot.status.label}」中，尚未完成。",
                        suggestedAction = "请等待镜头 ${shot.id} 渲染完成后再执行成片合成。"
                    )
                }
            }

            // 3. Keyframe check
            val keyframeLocal = shot.keyframeLocalPath.trim()
            val firstFrameRef = shot.firstFrameUrl.trim()
            var hasValidKeyframe = false
            when {
                keyframeLocal.isNotEmpty() -> {
                    if (!verifyLocalFiles) {
                        hasValidKeyframe = true
                    } else {
                        val check = validateLocalMediaFile(keyframeLocal)
                        if (check.isValid) {
                            hasValidKeyframe = true
                        } else {
                            missingKeyframeShotIds += shot.id
                            issues += InspectionIssue(
                                severity = SEVERITY_WARNING,
                                code = "SHOT_KEYFRAME_INVALID",
                                targetId = shot.id,
                                message = "镜头 #${shot.shotIndex}（${shot.id}）本地首帧图无效（${check.reason}）。",
                                suggestedAction = "请调用 ${repair(shot, "image")} 为镜头 ${shot.id} 重新生成关键首帧图。"
                            )
                        }
                    }
                }

                firstFrameRef.isNotEmpty() -> {
                    if (firstFrameRef.isRemoteUrl() || !verifyLocalFiles) {
                        hasValidKeyframe = true
                    } else {
                        val check = validateLocalMediaFile(firstFrameRef)
                        if (check.isValid) {
                            hasValidKeyframe = true
                        } else {
                            missingKeyframeShotIds += shot.id
                            issues += InspectionIssue(
                                severity = SEVERITY_WARNING,
                                code = "SHOT_KEYFRAME_INVALID",
                                targetId = shot.id,
                                message = "镜头 #${shot.shotIndex}（${shot.id}）首帧图文件无效（${check.reason}）。",
                                suggestedAction = "请调用 ${repair(shot, "image")} 为镜头 ${shot.id} 重新生成关键首帧图。"
                            )
                        }
                    }
                }

                else -> {
                    missingKeyframeShotIds += shot.id
                    issues += InspectionIssue(
                        severity = SEVERITY_WARNING,
                        code = "SHOT_KEYFRAME_MISSING",
                        targetId = shot.id,
                        message = "镜头 #${shot.shotIndex}（${shot.id}）缺少关键首帧图。",
                        suggestedAction = "请先调用 ${repair(shot, "image")} 为镜头 ${shot.id} 生成首帧图。"
                    )
                }
            }
            if (hasValidKeyframe) {
                shotsWithKeyframe++
            }

            // 4. Video check (prefer lip-synced video if present, fallback to localVideoPath)
            val effectiveLocalVideo = shot.lipSyncedVideoPath.trim().ifEmpty { shot.localVideoPath.trim() }
            val remoteVideo = shot.remoteVideoUrl.trim()
            var hasValidVideo = false
            when {
                effectiveLocalVideo.isNotEmpty() -> {
                    if (!verifyLocalFiles) {
                        hasValidVideo = true
                    } else {
                        val check = validateLocalMediaFile(effectiveLocalVideo)
                        if (check.isValid) {
                            hasValidVideo = true
                        } else {
                            missingVideoShotIds += shot.id
                            issues += InspectionIssue(
                                severity = SEVERITY_BLOCKER,
                                code = "SHOT_VIDEO_INVALID",
                                targetId = shot.id,
                                message = "镜头 #${shot.shotIndex}（${shot.id}）本地视频文件无效（${check.reason}）。",
                                suggestedAction = "请调用 ${repair(shot, "video")} 重新渲染并下载镜头 ${shot.id} 的视频文件。"
                            )
                        }
                    }
                }

                !verifyLocalFiles && remoteVideo.isRemoteUrl() -> {
                    hasValidVideo = true
                }

                remoteVideo.isRemoteUrl() -> {
                    missingVideoShotIds += shot.id
                    issues += InspectionIssue(
                        severity = SEVERITY_BLOCKER,
                        code = "SHOT_VIDEO_NOT_DOWNLOADED",
                        targetId = shot.id,
                        message = "镜头 #${shot.shotIndex}（${shot.id}）仅有远端视频地址，尚未下载到本地。",
                        suggestedAction = "请先下载镜头 ${shot.id} 的远端视频到本地，或重新调用 ${repair(shot, "video")}。"
                    )
                }

                else -> {
                    missingVideoShotIds += shot.id
                    val action = if (!hasValidKeyframe) {
                        "请先调用 ${repair(shot, "image")} 为镜头 ${shot.id} 生成首帧，再调用 ${repair(shot, "video")} 渲染视频。"
                    } else {
                        "请调用 ${repair(shot, "video")} 为镜头 ${shot.id} 渲染视频。"
                    }
                    issues += InspectionIssue(
                        severity = SEVERITY_BLOCKER,
                        code = "SHOT_VIDEO_MISSING",
                        targetId = shot.id,
                        message = "镜头 #${shot.shotIndex}（${shot.id}）尚未生成视频成片。",
                        suggestedAction = action
                    )
                }
            }
            if (hasValidVideo) {
                shotsWithVideo++
            }

            // 5. Audio check
            val audioLocal = shot.localAudioPath.trim()
            val needsAudio = shot.dialogue.isNotBlank() || shot.narration.isNotBlank()
            if (!needsAudio && audioLocal.isEmpty()) continue
            if (audioLocal.isNotEmpty()) {
                if (!verifyLocalFiles) {
                    shotsWithAudio++
                } else {
                    val check = validateLocalMediaFile(audioLocal)
                    if (check.isValid) {
                        shotsWithAudio++
                    } else {
                        if (needsAudio) missingAudioShotIds += shot.id
                        issues += InspectionIssue(
                            severity = if (needsAudio) SEVERITY_BLOCKER else SEVERITY_WARNING,
                            code = "SHOT_AUDIO_INVALID",
                            targetId = shot.id,
                            message = "镜头 #${shot.shotIndex}（${shot.id}）本地配音文件无效（${check.reason}）。",
                            suggestedAction = if (needsAudio) "请重新调用 ${repair(shot, "voiceover")} 为镜头 ${shot.id} 合成配音。" else "请移除失效的空镜音轨。"
                        )
                    }
                }
            } else if (needsAudio) {
                missingAudioShotIds += shot.id
                issues += InspectionIssue(
                    severity = SEVERITY_BLOCKER,
                    code = "SHOT_AUDIO_MISSING",
                    targetId = shot.id,
                    message = "镜头 #${shot.shotIndex}（${shot.id}）包含对白或旁白，但尚未生成本地配音。",
                    suggestedAction = "请调用 ${repair(shot, "voiceover")} 为镜头 ${shot.id} 生成配音后再合成成片。"
                )
            }
        }

        val blockerCount = issues.count { it.severity == SEVERITY_BLOCKER }
        val warningCount = issues.count { it.severity == SEVERITY_WARNING }
        val readyToAssemble = blockerCount == 0 &&
            missingVideoShotIds.isEmpty() &&
            failedShotIds.isEmpty()

        val summary = if (readyToAssemble) {
            "第 ${episode.episodeNumber} 集质检通过：共 ${orderedShots.size} 个分镜（首帧 $shotsWithKeyframe、视频 $shotsWithVideo、配音 $shotsWithAudio），已满足成片合成条件，$warningCount 项提醒。"
        } else {
            "第 ${episode.episodeNumber} 集暂不可合成：共 ${orderedShots.size} 个分镜，缺首帧 ${missingKeyframeShotIds.size} 个、缺视频 ${missingVideoShotIds.size} 个、缺音 ${missingAudioShotIds.size} 个、失败 ${failedShotIds.size} 个，存在 $blockerCount 项阻断问题。"
        }

        return EpisodeQualityReport(
            episodeId = episode.id,
            episodeNumber = episode.episodeNumber,
            readyToAssemble = readyToAssemble,
            totalShots = orderedShots.size,
            shotsWithKeyframe = shotsWithKeyframe,
            shotsWithVideo = shotsWithVideo,
            shotsWithAudio = shotsWithAudio,
            missingKeyframeShotIds = missingKeyframeShotIds,
            missingVideoShotIds = missingVideoShotIds,
            missingAudioShotIds = missingAudioShotIds,
            failedShotIds = failedShotIds,
            issues = issues,
            summary = summary
        )
    }

    internal fun validMedia(path: String) = validateLocalMediaFile(path).isValid

    private fun validateLocalMediaFile(rawPath: String): FileValidationResult {
        val file = resolveLocalFile(rawPath)
            ?: return FileValidationResult(isValid = false, reason = "文件路径格式非法")
        if (!file.exists()) {
            return FileValidationResult(isValid = false, reason = "文件不存在")
        }
        if (!file.isFile) {
            return FileValidationResult(isValid = false, reason = "目标路径不是普通文件")
        }
        val sizeBytes = file.length()
        if (sizeBytes <= 0L) {
            return FileValidationResult(isValid = false, reason = "文件为空（0 字节）")
        }
        if (sizeBytes <= MIN_VALID_MEDIA_BYTES) {
            return FileValidationResult(
                isValid = false,
                reason = "文件体积过小（$sizeBytes 字节，需大于 $MIN_VALID_MEDIA_BYTES 字节）"
            )
        }
        val headerResult = runCatching {
            val buffer = ByteArray(HEADER_PEEK_BYTES)
            val bytesRead = FileInputStream(file).use { input ->
                input.read(buffer)
            }
            if (bytesRead <= 0) {
                return@runCatching FileValidationResult(isValid = false, reason = "文件无法读取")
            }
            val headText = String(buffer, 0, bytesRead, Charsets.UTF_8)
                .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                .lowercase(Locale.ROOT)
            if (looksLikeHtmlOrErrorPage(headText)) {
                FileValidationResult(isValid = false, reason = "文件内容为 HTML/XML 错误页而非有效媒体")
            } else {
                FileValidationResult(isValid = true)
            }
        }
        return headerResult.getOrElse { error ->
            FileValidationResult(
                isValid = false,
                reason = "读取文件失败：${error.message.orEmpty().ifBlank { error.javaClass.simpleName }}"
            )
        }
    }

    private fun resolveLocalFile(rawPath: String): File? {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("file://", ignoreCase = true)) {
            runCatching { File(URI(trimmed)) }.getOrNull()
        } else {
            File(trimmed)
        }
    }

    private fun looksLikeHtmlOrErrorPage(lowerTrimmedHead: String): Boolean {
        if (lowerTrimmedHead.startsWith("<!doctype html")) return true
        if (lowerTrimmedHead.startsWith("<html")) return true
        if (lowerTrimmedHead.startsWith("<head")) return true
        if (lowerTrimmedHead.startsWith("<body")) return true
        if (lowerTrimmedHead.startsWith("<!--") && lowerTrimmedHead.contains("<html")) return true
        if (lowerTrimmedHead.startsWith("<?xml") && lowerTrimmedHead.contains("<error")) return true
        return false
    }

    private fun String.isRemoteUrl(): Boolean {
        val lower = trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }
}
