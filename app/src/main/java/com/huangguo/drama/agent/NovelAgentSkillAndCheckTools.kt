package com.huangguo.drama.agent

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.MediaGenerationPlan
import com.huangguo.drama.data.applyRegenerationPrompt
import com.huangguo.drama.data.generateShotKeyframeImpl
import com.huangguo.drama.data.generateShotAudioImpl
import com.huangguo.drama.data.hasActiveVideoWork
import com.huangguo.drama.data.withCommittedShot
import com.huangguo.drama.domain.hasPendingRemoteTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.Locale

data class ExtendedToolResult(
    val succeeded: Boolean,
    val summary: String,
    val payloadJson: String,
    val artifactPaths: List<String> = emptyList(),
    val previewVideoPath: String? = null
) {
    fun toAgentToolExecutionResult(): AgentToolExecutionResult = AgentToolExecutionResult(
        ok = succeeded,
        summary = summary,
        payloadJson = payloadJson,
        artifactPaths = artifactPaths,
        previewVideoPath = previewVideoPath
    )
}

data class SkillCatalogEntry(
    val name: String,
    val displayName: String,
    val description: String,
    val enabled: Boolean,
    val builtIn: Boolean = false,
    val tags: List<String> = emptyList()
)

data class SkillDocument(
    val name: String,
    val displayName: String,
    val description: String,
    val markdownContent: String,
    val enabled: Boolean = true,
    val builtIn: Boolean = false,
    val tags: List<String> = emptyList()
)

data class SkillSaveInput(
    val name: String,
    val displayName: String,
    val description: String,
    val markdownContent: String,
    val enabled: Boolean = true,
    val tags: List<String> = emptyList()
)

data class PreflightCheckEntry(
    val category: String,
    val name: String,
    val status: String,
    val detail: String,
    val blocking: Boolean = false
)

data class PreflightCheckSnapshot(
    val passed: Boolean,
    val summary: String,
    val items: List<PreflightCheckEntry>,
    val recommendations: List<String> = emptyList()
)

data class EpisodeQualitySnapshot(
    val episodeId: String,
    val chapterNumber: Int? = null,
    val episodeTitle: String = "",
    val passed: Boolean,
    val score: Int = 100,
    val totalShots: Int = 0,
    val completedShots: Int = 0,
    val missingKeyframeShotIds: List<String> = emptyList(),
    val missingVideoShotIds: List<String> = emptyList(),
    val missingAudioShotIds: List<String> = emptyList(),
    val failedShotIds: List<String> = emptyList(),
    val exportedVideoPath: String = "",
    val exportedVideoValid: Boolean = false,
    val summary: String = "",
    val issues: List<String> = emptyList(),
    val repairSuggestions: List<String> = emptyList()
)

data class ShotRegenerationOutcome(
    val succeeded: Boolean,
    val shotId: String,
    val mediaType: String,
    val outputPath: String = "",
    val summary: String = "",
    val errorMessage: String = "",
    val promptApplied: Boolean = false
)

interface AgentSkillBackend {
    suspend fun listSkills(includeDisabled: Boolean = true): List<SkillCatalogEntry>
    suspend fun loadSkill(name: String): SkillDocument?
    suspend fun saveSkill(input: SkillSaveInput): SkillDocument
}

interface AgentQualityBackend {
    suspend fun preflightCheck(projectId: String): PreflightCheckSnapshot
    suspend fun inspectEpisodeQuality(
        projectId: String,
        episodeId: String?,
        chapterNumber: Int?
    ): EpisodeQualitySnapshot
}

interface ShotMediaRegenerator {
    suspend fun regenerateShotMedia(
        projectId: String,
        shotId: String,
        mediaType: String,
        promptOverride: String?,
        forceNewSubmit: Boolean = true
    ): ShotRegenerationOutcome
}

/**
 * 基于 [DramaRepository] 的单镜定点重绘适配器，支持在首帧/视频重绘前覆写画面提示词。
 */
class RepositoryShotMediaRegenerator(
    private val repository: DramaRepository,
    private val onBeforeGenerate: (suspend () -> Unit)? = null
) : ShotMediaRegenerator {

    override suspend fun regenerateShotMedia(
        projectId: String,
        shotId: String,
        mediaType: String,
        promptOverride: String?,
        forceNewSubmit: Boolean
    ): ShotRegenerationOutcome {
        return try {
            val normalizedPrompt = promptOverride?.trim().orEmpty()
            val plan = currentCoroutineContext()[MediaGenerationPlan]
            val targetShot = if (plan == null) findShot(projectId, shotId) else plan.shots.singleOrNull {
                it.id == shotId && it.projectId == projectId
            }
            if (targetShot == null) {
                return ShotRegenerationOutcome(
                    succeeded = false,
                    shotId = shotId,
                    mediaType = mediaType,
                    errorMessage = "未找到指定分镜：$shotId"
                )
            }

            val video = mediaType == NovelAgentSkillAndCheckTools.MEDIA_TYPE_VIDEO
            val voice = mediaType == NovelAgentSkillAndCheckTools.MEDIA_TYPE_VOICEOVER
            require(!voice || (normalizedPrompt.isEmpty() && (targetShot.dialogue.isNotBlank() || targetShot.narration.isNotBlank()))) {
                "配音需有台词或旁白且不接受画面提示词"
            }
            require(video || voice || mediaType == NovelAgentSkillAndCheckTools.MEDIA_TYPE_IMAGE) { "不支持的 media_type：$mediaType" }
            val resumeOnly = video && !forceNewSubmit && normalizedPrompt.isEmpty() && targetShot.hasPendingRemoteTask()
            if (repository.isShotLocked(targetShot.id) || (!resumeOnly && targetShot.hasActiveVideoWork())) {
                return ShotRegenerationOutcome(
                    succeeded = false,
                    shotId = shotId,
                    mediaType = mediaType,
                    errorMessage = "分镜已锁定或已有云端任务，暂不能重绘"
                )
            }

            onBeforeGenerate?.invoke()
            plan?.verifyInputs?.invoke()
            val promptApplied = normalizedPrompt.isNotEmpty()
            val expected = if (promptApplied) repository.applyRegenerationPrompt(targetShot, normalizedPrompt) else targetShot

            when (mediaType) {
                NovelAgentSkillAndCheckTools.MEDIA_TYPE_VOICEOVER -> {
                    val updated = repository.generateShotAudioImpl(shotId, expected).getOrThrow()
                    check(AgentQualityInspector.validMedia(updated.localAudioPath)) { "配音文件无效" }
                    ShotRegenerationOutcome(true, shotId, mediaType, updated.localAudioPath, "分镜 $shotId 配音完成")
                }
                NovelAgentSkillAndCheckTools.MEDIA_TYPE_IMAGE -> {
                    val result = withCommittedShot(targetShot, expected) { repository.generateShotKeyframeImpl(shotId, expected) }
                    val updated = result.getOrElse { err ->
                        if (err is CancellationException) throw err
                        val msg = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
                        return ShotRegenerationOutcome(
                            succeeded = false,
                            shotId = shotId,
                            mediaType = mediaType,
                            errorMessage = "首帧图重绘失败：$msg",
                            promptApplied = promptApplied
                        )
                    }
                    val path = updated.keyframeLocalPath.trim()
                    ShotRegenerationOutcome(
                        succeeded = path.isNotEmpty(),
                        shotId = updated.id,
                        mediaType = mediaType,
                        outputPath = path,
                        summary = if (path.isNotEmpty()) {
                            "分镜 ${updated.id} 首帧图重绘完成"
                        } else {
                            "分镜 ${updated.id} 首帧图重绘完成但未返回有效文件路径"
                        },
                        errorMessage = if (path.isEmpty()) "未生成有效首帧图路径" else "",
                        promptApplied = promptApplied
                    )
                }

                NovelAgentSkillAndCheckTools.MEDIA_TYPE_VIDEO -> {
                    val result = withCommittedShot(targetShot, expected) {
                        repository.generateShotVideo(shotId, forceNewSubmit, expected)
                    }
                    val updated = result.getOrElse { err ->
                        if (err is CancellationException) throw err
                        val msg = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
                        return ShotRegenerationOutcome(
                            succeeded = false,
                            shotId = shotId,
                            mediaType = mediaType,
                            errorMessage = "分镜视频重绘失败：$msg",
                            promptApplied = promptApplied
                        )
                    }
                    val path = updated.localVideoPath.trim()
                    ShotRegenerationOutcome(
                        succeeded = path.isNotEmpty(),
                        shotId = updated.id,
                        mediaType = mediaType,
                        outputPath = path,
                        summary = if (path.isNotEmpty()) {
                            "分镜 ${updated.id} 视频重绘完成"
                        } else {
                            "分镜 ${updated.id} 视频重绘完成但未返回有效文件路径"
                        },
                        errorMessage = if (path.isEmpty()) "未生成有效视频路径" else "",
                        promptApplied = promptApplied
                    )
                }

                else -> ShotRegenerationOutcome(
                    succeeded = false,
                    shotId = shotId,
                    mediaType = mediaType,
                    errorMessage = "不支持的 media_type：$mediaType"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            val msg = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
            ShotRegenerationOutcome(
                succeeded = false,
                shotId = shotId,
                mediaType = mediaType,
                errorMessage = "单镜重绘异常：$msg"
            )
        }
    }

    private suspend fun findShot(projectId: String, shotId: String) =
        if (projectId.isNotBlank()) {
            repository.observeProjectShots(projectId).first().firstOrNull { it.id == shotId }
        } else {
            val projects = repository.projectsFlow.first()
            projects.firstNotNullOfOrNull { project ->
                repository.observeProjectShots(project.id).first().firstOrNull { it.id == shotId }
            }
        }
}

/**
 * Agent 技能管理、生产前体检、分集质检与单镜定点重绘扩展工具模块。
 *
 * 通过轻量后端接口与 `AgentSkillStore`、`AgentQualityInspector` 及 `DramaRepository` 解耦，
 * 可独立编译并在主脑集成阶段通过 3 行回调完成对接。
 */
class NovelAgentSkillAndCheckTools(
    private val skillBackend: AgentSkillBackend? = null,
    private val qualityBackend: AgentQualityBackend? = null,
    private val shotRegenerator: ShotMediaRegenerator? = null,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) {

    fun toolSpecs(): List<AgentToolSpec> = EXTENDED_TOOL_SPECS

    fun toolDeclarations(): List<JsonObject> = EXTENDED_TOOL_SPECS.map { spec ->
        val parametersElement = runCatching {
            json.parseToJsonElement(spec.parametersSchemaJson)
        }.getOrElse {
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            }
        }
        buildJsonObject {
            put("type", "function")
            put(
                "function",
                buildJsonObject {
                    put("name", spec.name)
                    put("description", spec.description)
                    put("parameters", parametersElement)
                }
            )
        }
    }

    fun handlesTool(toolName: String): Boolean = toolName in SUPPORTED_TOOL_NAMES

    suspend fun executeTool(
        toolName: String,
        arguments: JsonObject,
        projectId: String,
        pageBudgetChars: Int = 32_000
    ): ExtendedToolResult {
        return try {
            when (toolName) {
                TOOL_LIST_SKILLS -> handleListSkills(arguments)
                TOOL_LOAD_SKILL -> handleLoadSkill(arguments, pageBudgetChars)
                TOOL_SAVE_SKILL -> handleSaveSkill(arguments)
                TOOL_PREFLIGHT_CHECK_PRODUCTION -> handlePreflightCheck(arguments, projectId)
                TOOL_INSPECT_EPISODE_QUALITY -> handleInspectEpisodeQuality(arguments, projectId)
                TOOL_REGENERATE_SHOT_MEDIA -> handleRegenerateShotMedia(arguments, projectId)
                else -> ExtendedToolResult(
                    succeeded = false,
                    summary = "未知扩展工具：$toolName",
                    payloadJson = buildJsonObject { put("error", "unknown_tool:$toolName") }.toString()
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            val msg = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
            errorResult("执行 $toolName 失败：$msg")
        }
    }

    private suspend fun handleListSkills(arguments: JsonObject): ExtendedToolResult {
        val backend = skillBackend ?: return errorResult("技能存储后端未配置，无法列出技能目录")
        val includeDisabled = arguments.boolOrNull("include_disabled") ?: true
        val skills = backend.listSkills(includeDisabled = includeDisabled)
        val enabledCount = skills.count { it.enabled }

        val payload = buildJsonObject {
            put("count", skills.size)
            put("enabled_count", enabledCount)
            put("include_disabled", includeDisabled)
            put(
                "skills",
                buildJsonArray {
                    skills.forEach { skill ->
                        add(
                            buildJsonObject {
                                put("name", skill.name)
                                put("display_name", skill.displayName)
                                put("description", skill.description)
                                put("enabled", skill.enabled)
                                put("built_in", skill.builtIn)
                                put(
                                    "tags",
                                    buildJsonArray {
                                        skill.tags.forEach { tag -> add(JsonPrimitive(tag)) }
                                    }
                                )
                            }
                        )
                    }
                }
            )
        }
        return ExtendedToolResult(
            succeeded = true,
            summary = "已获取技能目录：共 ${skills.size} 项（已启用 $enabledCount 项）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleLoadSkill(arguments: JsonObject, pageBudgetChars: Int): ExtendedToolResult {
        val backend = skillBackend ?: return errorResult("技能存储后端未配置，无法加载技能")
        val name = arguments.str("name").trim().ifBlank { arguments.str("skill_name").trim() }
        if (name.isEmpty()) {
            return errorResult("参数校验失败：load_skill 需要非空的 name")
        }

        val skill = backend.loadSkill(name)
            ?: return errorResult("未找到指定技能：$name")

        val payload = buildJsonObject {
            put("name", skill.name)
            put("display_name", skill.displayName)
            put("description", skill.description)
            put("enabled", skill.enabled)
            put("built_in", skill.builtIn)
            putTextPage("markdown_content", skill.markdownContent, arguments.int("offset") ?: 0, pageBudgetChars)
            put(
                "tags",
                buildJsonArray {
                    skill.tags.forEach { tag -> add(JsonPrimitive(tag)) }
                }
            )
        }
        return ExtendedToolResult(
            succeeded = true,
            summary = "已加载技能《${skill.displayName}》（${skill.markdownContent.length} 字符）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleSaveSkill(arguments: JsonObject): ExtendedToolResult {
        val backend = skillBackend ?: return errorResult("技能存储后端未配置，无法保存技能")
        val name = arguments.str("name").trim()
        val description = arguments.str("description").trim()
        val markdownContent = arguments.str("markdown_content").trim()
            .ifBlank { arguments.str("content").trim() }
        val displayName = arguments.str("display_name").trim().ifBlank { name }
        val enabled = arguments.boolOrNull("enabled") ?: true
        val tags = arguments.strList("tags")

        if (name.isEmpty()) {
            return errorResult("参数校验失败：save_skill 需要非空的 name")
        }
        if (description.isEmpty()) {
            return errorResult("参数校验失败：save_skill 需要非空的 description")
        }
        if (markdownContent.isEmpty()) {
            return errorResult("参数校验失败：save_skill 需要非空的 markdown_content")
        }

        val saved = backend.saveSkill(
            SkillSaveInput(
                name = name,
                displayName = displayName,
                description = description,
                markdownContent = markdownContent,
                enabled = enabled,
                tags = tags
            )
        )

        val payload = buildJsonObject {
            put("saved", true)
            put("name", saved.name)
            put("display_name", saved.displayName)
            put("description", saved.description)
            put("enabled", saved.enabled)
            put("built_in", saved.builtIn)
            put("content_length", saved.markdownContent.length)
            put(
                "tags",
                buildJsonArray {
                    saved.tags.forEach { tag -> add(JsonPrimitive(tag)) }
                }
            )
        }
        return ExtendedToolResult(
            succeeded = true,
            summary = "已保存技能《${saved.displayName}》（name=${saved.name}，enabled=${saved.enabled}）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handlePreflightCheck(
        arguments: JsonObject,
        projectId: String
    ): ExtendedToolResult {
        val backend = qualityBackend ?: return errorResult("质量检查后端未配置，无法执行生产前体检")
        val resolvedProjectId = resolveProjectId(arguments, projectId)
        val report = backend.preflightCheck(resolvedProjectId)
        val blockingCount = report.items.count { it.blocking && !it.status.equals("PASS", ignoreCase = true) }

        val payload = buildJsonObject {
            put("project_id", resolvedProjectId)
            put("passed", report.passed)
            put("blocking_issue_count", blockingCount)
            put("summary", report.summary)
            put(
                "items",
                buildJsonArray {
                    report.items.forEach { item ->
                        add(
                            buildJsonObject {
                                put("category", item.category)
                                put("name", item.name)
                                put("status", item.status)
                                put("detail", item.detail)
                                put("blocking", item.blocking)
                            }
                        )
                    }
                }
            )
            put(
                "recommendations",
                buildJsonArray {
                    report.recommendations.forEach { rec -> add(JsonPrimitive(rec)) }
                }
            )
        }

        val summaryText = report.summary.trim().ifBlank {
            if (report.passed) {
                "生产前全链路体检通过（共检查 ${report.items.size} 项）"
            } else {
                "生产前体检发现阻塞项（阻塞 $blockingCount 项，共检查 ${report.items.size} 项）"
            }
        }
        return ExtendedToolResult(
            succeeded = true,
            summary = summaryText,
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleInspectEpisodeQuality(
        arguments: JsonObject,
        projectId: String
    ): ExtendedToolResult {
        val backend = qualityBackend ?: return errorResult("质量检查后端未配置，无法执行分集质检")
        val resolvedProjectId = resolveProjectId(arguments, projectId)
        if (resolvedProjectId.isEmpty()) {
            return errorResult("参数校验失败：inspect_episode_quality 缺少 project_id")
        }

        val episodeId = arguments.str("episode_id").trim().ifBlank { null }
        val hasChapterNumber = arguments.containsKey("chapter_number") && arguments["chapter_number"] !is JsonNull
        val chapterNumber = arguments.intOrNull("chapter_number")
        if (hasChapterNumber && (chapterNumber == null || chapterNumber < 1)) {
            return errorResult("参数校验失败：chapter_number 必须是大于等于 1 的整数")
        }
        if (episodeId == null && chapterNumber == null) {
            return errorResult("参数校验失败：请提供 episode_id 或 chapter_number 指定质检章节")
        }

        val report = backend.inspectEpisodeQuality(
            projectId = resolvedProjectId,
            episodeId = episodeId,
            chapterNumber = chapterNumber
        )

        val payload = buildJsonObject {
            put("project_id", resolvedProjectId)
            put("episode_id", report.episodeId)
            if (report.chapterNumber != null) {
                put("chapter_number", report.chapterNumber)
            }
            put("episode_title", report.episodeTitle)
            put("passed", report.passed)
            put("score", report.score)
            put("total_shots", report.totalShots)
            put("completed_shots", report.completedShots)
            put(
                "missing_keyframe_shot_ids",
                buildJsonArray { report.missingKeyframeShotIds.forEach { add(JsonPrimitive(it)) } }
            )
            put(
                "missing_video_shot_ids",
                buildJsonArray { report.missingVideoShotIds.forEach { add(JsonPrimitive(it)) } }
            )
            put(
                "missing_audio_shot_ids",
                buildJsonArray { report.missingAudioShotIds.forEach { add(JsonPrimitive(it)) } }
            )
            put(
                "failed_shot_ids",
                buildJsonArray { report.failedShotIds.forEach { add(JsonPrimitive(it)) } }
            )
            put("exported_video_path", report.exportedVideoPath)
            put("exported_video_valid", report.exportedVideoValid)
            put("summary", report.summary)
            put(
                "issues",
                buildJsonArray { report.issues.forEach { add(JsonPrimitive(it)) } }
            )
            put(
                "repair_suggestions",
                buildJsonArray { report.repairSuggestions.forEach { add(JsonPrimitive(it)) } }
            )
        }

        val summaryText = report.summary.trim().ifBlank {
            val statusLabel = if (report.passed) "通过" else "未通过"
            "分集质检$statusLabel（评分 ${report.score}，完成 ${report.completedShots}/${report.totalShots} 镜，失败 ${report.failedShotIds.size} 镜）"
        }
        val validPreviewPath = report.exportedVideoPath.trim()
            .takeIf { report.exportedVideoValid && it.isNotEmpty() }

        return ExtendedToolResult(
            succeeded = true,
            summary = summaryText,
            payloadJson = payload.toString(),
            artifactPaths = validPreviewPath?.let(::listOf).orEmpty(),
            previewVideoPath = validPreviewPath
        )
    }

    private suspend fun handleRegenerateShotMedia(
        arguments: JsonObject,
        projectId: String
    ): ExtendedToolResult {
        val regenerator = shotRegenerator ?: return errorResult("单镜重绘执行器未配置，无法执行定点重绘")
        val resolvedProjectId = resolveProjectId(arguments, projectId)
        val shotId = arguments.str("shot_id").trim()
        if (shotId.isEmpty()) {
            return errorResult("参数校验失败：regenerate_shot_media 需要非空的 shot_id")
        }

        val mediaType = arguments.str("media_type").trim().lowercase(Locale.ROOT)
        if (mediaType != MEDIA_TYPE_IMAGE && mediaType != MEDIA_TYPE_VIDEO && mediaType != MEDIA_TYPE_VOICEOVER) {
            return errorResult("参数校验失败：media_type 仅支持 image、video 或 voiceover，当前传入：'$mediaType'")
        }

        val promptOverride = arguments.str("prompt_override").trim().ifBlank { null }
        val forceNewSubmit = arguments.boolOrNull("force_new_submit") ?: true

        val outcome = regenerator.regenerateShotMedia(
            projectId = resolvedProjectId,
            shotId = shotId,
            mediaType = mediaType,
            promptOverride = promptOverride,
            forceNewSubmit = forceNewSubmit
        )

        val cleanPath = outcome.outputPath.trim()
        val payload = buildJsonObject {
            put("project_id", resolvedProjectId)
            put("shot_id", outcome.shotId.ifBlank { shotId })
            put("media_type", mediaType)
            put("succeeded", outcome.succeeded)
            put("prompt_applied", outcome.promptApplied)
            put("output_path", cleanPath)
            if (outcome.errorMessage.isNotBlank()) {
                put("error", outcome.errorMessage)
            }
        }

        if (!outcome.succeeded) {
            val errMsg = outcome.errorMessage.trim()
                .ifBlank { outcome.summary.trim() }
                .ifBlank { "分镜 $shotId 的 $mediaType 定点重绘失败" }
            return ExtendedToolResult(
                succeeded = false,
                summary = errMsg,
                payloadJson = payload.toString()
            )
        }

        val mediaLabel = when (mediaType) { MEDIA_TYPE_IMAGE -> "首帧图"; MEDIA_TYPE_VOICEOVER -> "配音"; else -> "视频" }
        val summaryText = outcome.summary.trim().ifBlank {
            "分镜 $shotId ${mediaLabel}定点重绘完成"
        }
        return ExtendedToolResult(
            succeeded = true,
            summary = summaryText,
            payloadJson = payload.toString(),
            artifactPaths = cleanPath.takeIf { it.isNotEmpty() }?.let(::listOf).orEmpty(),
            previewVideoPath = if (mediaType == MEDIA_TYPE_VIDEO) cleanPath.takeIf { it.isNotEmpty() } else null
        )
    }

    private fun resolveProjectId(arguments: JsonObject, fallbackProjectId: String): String =
        arguments.str("project_id").trim().ifBlank { fallbackProjectId.trim() }

    private fun errorResult(message: String): ExtendedToolResult = ExtendedToolResult(
        succeeded = false,
        summary = message,
        payloadJson = buildJsonObject { put("error", message) }.toString()
    )

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.intOrNull(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.boolOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.strList(key: String): List<String> =
        (this[key] as? JsonArray)
            ?.mapNotNull { elem -> (elem as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    companion object {
        const val TOOL_LIST_SKILLS = "list_skills"
        const val TOOL_LOAD_SKILL = "load_skill"
        const val TOOL_SAVE_SKILL = "save_skill"
        const val TOOL_PREFLIGHT_CHECK_PRODUCTION = "preflight_check_production"
        const val TOOL_INSPECT_EPISODE_QUALITY = "inspect_episode_quality"
        const val TOOL_REGENERATE_SHOT_MEDIA = "regenerate_shot_media"

        const val MEDIA_TYPE_IMAGE = "image"
        const val MEDIA_TYPE_VIDEO = "video"
        const val MEDIA_TYPE_VOICEOVER = "voiceover"

        val SUPPORTED_TOOL_NAMES: Set<String> = setOf(
            TOOL_LIST_SKILLS,
            TOOL_LOAD_SKILL,
            TOOL_SAVE_SKILL,
            TOOL_PREFLIGHT_CHECK_PRODUCTION,
            TOOL_INSPECT_EPISODE_QUALITY,
            TOOL_REGENERATE_SHOT_MEDIA
        )

        /**
         * 便捷工厂：通过函数式回调在集成层快速对接 `AgentSkillStore`、`AgentQualityInspector` 与 `DramaRepository`。
         */
        fun fromCallbacks(
            listSkills: (suspend (includeDisabled: Boolean) -> List<SkillCatalogEntry>)? = null,
            loadSkill: (suspend (name: String) -> SkillDocument?)? = null,
            saveSkill: (suspend (input: SkillSaveInput) -> SkillDocument)? = null,
            preflightCheck: (suspend (projectId: String) -> PreflightCheckSnapshot)? = null,
            inspectEpisodeQuality: (suspend (projectId: String, episodeId: String?, chapterNumber: Int?) -> EpisodeQualitySnapshot)? = null,
            regenerateShotMedia: (suspend (projectId: String, shotId: String, mediaType: String, promptOverride: String?, forceNewSubmit: Boolean) -> ShotRegenerationOutcome)? = null,
            repository: DramaRepository? = null,
            onBeforeMediaGenerate: (suspend () -> Unit)? = null
        ): NovelAgentSkillAndCheckTools {
            val resolvedSkillBackend = if (listSkills != null || loadSkill != null || saveSkill != null) {
                object : AgentSkillBackend {
                    override suspend fun listSkills(includeDisabled: Boolean): List<SkillCatalogEntry> =
                        listSkills?.invoke(includeDisabled) ?: error("listSkills 回调未配置")

                    override suspend fun loadSkill(name: String): SkillDocument? =
                        loadSkill?.invoke(name) ?: error("loadSkill 回调未配置")

                    override suspend fun saveSkill(input: SkillSaveInput): SkillDocument =
                        saveSkill?.invoke(input) ?: error("saveSkill 回调未配置")
                }
            } else {
                null
            }

            val resolvedQualityBackend = if (preflightCheck != null || inspectEpisodeQuality != null) {
                object : AgentQualityBackend {
                    override suspend fun preflightCheck(projectId: String): PreflightCheckSnapshot =
                        preflightCheck?.invoke(projectId) ?: error("preflightCheck 回调未配置")

                    override suspend fun inspectEpisodeQuality(
                        projectId: String,
                        episodeId: String?,
                        chapterNumber: Int?
                    ): EpisodeQualitySnapshot =
                        inspectEpisodeQuality?.invoke(projectId, episodeId, chapterNumber)
                            ?: error("inspectEpisodeQuality 回调未配置")
                }
            } else {
                null
            }

            val resolvedShotRegenerator: ShotMediaRegenerator? = when {
                regenerateShotMedia != null -> object : ShotMediaRegenerator {
                    override suspend fun regenerateShotMedia(
                        projectId: String,
                        shotId: String,
                        mediaType: String,
                        promptOverride: String?,
                        forceNewSubmit: Boolean
                    ): ShotRegenerationOutcome = regenerateShotMedia.invoke(
                        projectId,
                        shotId,
                        mediaType,
                        promptOverride,
                        forceNewSubmit
                    )
                }

                repository != null -> RepositoryShotMediaRegenerator(
                    repository = repository,
                    onBeforeGenerate = onBeforeMediaGenerate
                )

                else -> null
            }

            return NovelAgentSkillAndCheckTools(
                skillBackend = resolvedSkillBackend,
                qualityBackend = resolvedQualityBackend,
                shotRegenerator = resolvedShotRegenerator
            )
        }

        internal val EXTENDED_TOOL_SPECS: List<AgentToolSpec> = listOf(
            AgentToolSpec(
                name = TOOL_LIST_SKILLS,
                displayTitle = "列出技能目录",
                description = "列出当前可用的导演工作流技能目录及启用状态，便于按需加载专项指引。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "include_disabled": {
                          "type": "boolean",
                          "description": "是否包含已禁用的技能，默认 true"
                        }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_LOAD_SKILL,
                displayTitle = "加载工作流技能",
                description = "按名称加载导演技能的 Markdown 工作流与验收标准。has_more 为 true 时用 next_offset 续读。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "name": {
                          "type": "string",
                          "description": "技能唯一标识名称"
                        },
                        "offset": { "type": "integer", "minimum": 0, "description": "首段省略，续读时传入 next_offset" }
                      },
                      "required": ["name"]
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_SAVE_SKILL,
                displayTitle = "保存工作流技能",
                description = "保存或更新一条可复用的导演工作流技能（Markdown 格式），供后续项目复用。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "name": {
                          "type": "string",
                          "description": "技能唯一标识名称（小写英文、数字或下划线/短横线）"
                        },
                        "display_name": {
                          "type": "string",
                          "description": "可选，技能展示标题，留空则默认使用 name"
                        },
                        "description": {
                          "type": "string",
                          "description": "技能用途与触发场景简要说明"
                        },
                        "markdown_content": {
                          "type": "string",
                          "description": "完整技能工作流 Markdown 正文"
                        },
                        "enabled": {
                          "type": "boolean",
                          "description": "是否启用该技能，默认 true"
                        },
                        "tags": {
                          "type": "array",
                          "items": { "type": "string" },
                          "description": "可选，技能分类标签列表"
                        }
                      },
                      "required": ["name", "description", "markdown_content"]
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_PREFLIGHT_CHECK_PRODUCTION,
                displayTitle = "生产前全链路体检",
                description = "执行生产前全链路体检，核验模型槽位、密钥配置、角色定妆照、场景锚点与存储空间。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": {
                          "type": "string",
                          "description": "项目 ID，留空则使用当前会话绑定的项目"
                        }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_INSPECT_EPISODE_QUALITY,
                displayTitle = "分集深度质检",
                description = "对指定章节的分镜、首帧图、视频、配音与成片文件做深度质检，返回缺失/失败的镜头 ID 列表和修复建议。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": {
                          "type": "string",
                          "description": "项目 ID，留空则使用当前会话绑定的项目"
                        },
                        "episode_id": {
                          "type": "string",
                          "description": "章节 ID（与 chapter_number 二选一）"
                        },
                        "chapter_number": {
                          "type": "integer",
                          "description": "章节号，从 1 开始（与 episode_id 二选一）"
                        }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_REGENERATE_SHOT_MEDIA,
                displayTitle = "单镜定点重绘",
                description = "对指定 shot_id 定点重新生成配音（voiceover）、首帧图（media_type=\"image\"）或视频（media_type=\"video\"），支持传入 prompt_override 局部微调以实现质检不通过后的单镜自愈。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": {
                          "type": "string",
                          "description": "项目 ID，留空则使用当前会话绑定的项目"
                        },
                        "shot_id": {
                          "type": "string",
                          "description": "待重绘的分镜 ID"
                        },
                        "media_type": {
                          "type": "string",
                          "enum": ["image", "video", "voiceover"],
                          "description": "重绘媒体类型：image（首帧图）、video（视频镜头）或 voiceover（配音，不接受 prompt_override）"
                        },
                        "prompt_override": {
                          "type": "string",
                          "description": "可选，局部微调后的画面提示词，传入后会先更新该分镜提示词再重绘"
                        },
                        "force_new_submit": {
                          "type": "boolean",
                          "description": "视频重绘时是否强制重新提交任务，默认 true"
                        }
                      },
                      "required": ["shot_id", "media_type"]
                    }
                """.trimIndent()
            )
        )
    }
}
