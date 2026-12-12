package com.huangguo.drama.agent

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.autoBindMissingCharactersFromFidelity
import com.huangguo.drama.data.repairEpisodeFidelityDialogues
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.round

data class AgentToolSpec(
    val name: String,
    val displayTitle: String,
    val description: String,
    val parametersSchemaJson: String
)

data class AgentToolExecutionResult(
    val ok: Boolean,
    val summary: String,
    val payloadJson: String,
    val artifactPaths: List<String> = emptyList(),
    val approvalRequest: AgentApprovalRequest? = null,
    val previewVideoPath: String? = null,
    val costDeltaCny: Double = 0.0
)

data class ToolExecutionContext(
    val sessionId: String,
    val projectId: String,
    val approvalPolicy: AgentApprovalPolicy,
    val spentCny: Double,
    val approvedPortraitProjectId: String? = null,
    val approvedBudgetEpisodeId: String? = null,
    val approvedBudgetToolName: String? = null,
    val approvedStoryboardEpisodeId: String? = null,
    val attachedNovelFilePath: String? = null,
    val attachedNovelTitle: String? = null,
    val onConsumePortraitApproval: () -> Unit = {},
    val onConsumeBudgetApproval: () -> Unit = {},
    val onConsumeStoryboardApproval: () -> Unit = {},
    val onStatusUpdate: (String) -> Unit = {}
)

interface NovelToolExecutor {
    fun toolSpecs(): List<AgentToolSpec>
    suspend fun execute(
        toolName: String,
        argsJson: String,
        context: ToolExecutionContext
    ): AgentToolExecutionResult
}

/**
 * 基于真实 [DramaRepository] 与 6 槽位 [AgentModelSlotStore] 的核心小说影视化工具执行器。
 */
class RepositoryNovelToolExecutor(
    private val repository: DramaRepository,
    private val modelSlotStore: AgentModelSlotStore,
    private val agentClient: AgentLlmBackend,
    private val skillAndCheckTools: NovelAgentSkillAndCheckTools? = null,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) : NovelToolExecutor {

    override fun toolSpecs(): List<AgentToolSpec> =
        DEFAULT_TOOL_SPECS + skillAndCheckTools?.toolSpecs().orEmpty()

    override suspend fun execute(
        toolName: String,
        argsJson: String,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val args = try {
            parseArgsObject(argsJson)
        } catch (err: IllegalArgumentException) {
            return errorResult("工具 $toolName 参数 JSON 无效：${err.message.orEmpty()}")
        }
        return try {
            when (toolName) {
                TOOL_GET_PROJECT_STATUS -> handleGetProjectStatus(args, context)
                TOOL_IMPORT_NOVEL_TEXT -> handleImportNovelText(args, context)
                TOOL_READ_CHAPTER_SOURCE -> handleReadChapterSource(args, context)
                TOOL_BUILD_STORY_BIBLE -> handleBuildStoryBible(args, context)
                TOOL_GENERATE_CHARACTER_PORTRAITS -> handleGenerateCharacterPortraits(args, context)
                TOOL_ADAPT_CHAPTER_STORYBOARD -> handleAdaptChapterStoryboard(args, context)
                TOOL_CHECK_AND_REPAIR_FIDELITY -> handleCheckAndRepairFidelity(args, context)
                TOOL_GENERATE_CHAPTER_KEYFRAMES -> handleGenerateChapterKeyframes(args, context)
                TOOL_INSPECT_VISUAL_CONSISTENCY -> handleInspectVisualConsistency(args, context)
                TOOL_GENERATE_CHAPTER_VIDEOS -> handleGenerateChapterVideos(args, context)
                TOOL_GENERATE_CHAPTER_VOICEOVER -> handleGenerateChapterVoiceover(args, context)
                TOOL_COMPOSE_CHAPTER_VIDEO -> handleComposeChapterVideo(args, context)
                TOOL_MERGE_LONG_FILM -> handleMergeLongFilm(args, context)
                else -> if (skillAndCheckTools != null && skillAndCheckTools.handlesTool(toolName)) {
                    skillAndCheckTools.executeTool(
                        toolName = toolName,
                        arguments = args,
                        projectId = resolveProjectId(args, context)
                    ).toAgentToolExecutionResult()
                } else AgentToolExecutionResult(
                    ok = false,
                    summary = "未知工具: $toolName",
                    payloadJson = buildJsonObject { put("error", "unknown_tool:$toolName") }.toString()
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            val msg = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
            AgentToolExecutionResult(
                ok = false,
                summary = "执行 $toolName 失败：$msg",
                payloadJson = buildJsonObject { put("error", msg) }.toString()
            )
        }
    }

    private suspend fun handleGetProjectStatus(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank()) {
            val allProjects = repository.projectsFlow.first()
            val payload = buildJsonObject {
                put("has_active_project", false)
                put("project_count", allProjects.size)
                put(
                    "projects",
                    buildJsonArray {
                        allProjects.take(10).forEach { p ->
                            add(
                                buildJsonObject {
                                    put("id", p.id)
                                    put("title", p.title)
                                    put("aspect_ratio", p.aspectRatio)
                                }
                            )
                        }
                    }
                )
            }
            return AgentToolExecutionResult(
                ok = true,
                summary = "当前会话尚未绑定项目（工作台共 ${allProjects.size} 个项目）",
                payloadJson = payload.toString()
            )
        }

        val project = repository.observeProject(projectId).first()
            ?: return errorResult("未找到项目: $projectId")
        val episodes = repository.observeEpisodes(projectId).first().sortedBy { it.episodeNumber }
        val characters = repository.observeCharacters(projectId).first()
        val scenes = repository.observeScenes(projectId).first()
        val progressMap = repository.getProjectEpisodeProgress(projectId)
        val actualCost = repository.getProjectActualCostCny(projectId)

        val payload = buildJsonObject {
            put("project_id", project.id)
            put("project_title", project.title)
            put("title", project.title)
            put("aspect_ratio", project.aspectRatio)
            put("visual_style", project.visualStyle)
            put("character_count", characters.size)
            put("portraits_ready_count", characters.count { it.referenceImageUrl.isNotBlank() })
            put("scene_count", scenes.size)
            put("episode_count", episodes.size)
            put("actual_cost_cny", actualCost)
            put(
                "episodes",
                buildJsonArray {
                    episodes.forEach { ep ->
                        val row = progressMap[ep.id]
                        add(
                            buildJsonObject {
                                put("episode_id", ep.id)
                                put("chapter_number", ep.episodeNumber)
                                put("title", ep.title)
                                put("source_chars", ep.sourceNovelText.length)
                                put("total_shots", row?.totalShots ?: 0)
                                put("completed_shots", row?.completedShots ?: 0)
                                put("exported_video_path", ep.exportedVideoPath)
                            }
                        )
                    }
                }
            )
        }
        val exportedCount = episodes.count { it.exportedVideoPath.isNotBlank() }
        return AgentToolExecutionResult(
            ok = true,
            summary = "项目《${project.title}》共 ${episodes.size} 章（已成片 $exportedCount 章），角色 ${characters.size} 名，场景 ${scenes.size} 个",
            payloadJson = payload.toString(),
            previewVideoPath = episodes.lastOrNull { it.exportedVideoPath.isNotBlank() }?.exportedVideoPath
        )
    }

    private suspend fun handleImportNovelText(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val inlineNovelText = args.str("novel_text").trim()
        val attachedNovelFile = context.attachedNovelFilePath?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.isFile && it.length() > 0L }

        val novelText = when {
            attachedNovelFile != null && (inlineNovelText.isEmpty() || inlineNovelText.length < 2000) -> {
                val fileText = withContext(Dispatchers.IO) {
                    attachedNovelFile.readText(Charsets.UTF_8).trim()
                }
                if (fileText.length >= inlineNovelText.length) fileText else inlineNovelText
            }
            else -> inlineNovelText
        }
        if (novelText.isEmpty()) {
            return errorResult("novel_text 不能为空（且当前会话无已附带的小说文件）")
        }

        val requestedTitle = args.str("title").trim()
            .ifBlank { context.attachedNovelTitle?.trim().orEmpty() }
        val visualStyle = args.str("visual_style").trim()
            .ifBlank { DEFAULT_CINEMA_VISUAL_STYLE }

        val parsedBook = NovelChapterParser.parseRawText(
            rawText = novelText,
            fallbackTitle = requestedTitle.ifBlank { "长篇小说影视化项目" }
        )
        if (parsedBook.chapters.isEmpty()) {
            return errorResult("未能从文本中解析出有效章节内容")
        }

        val existingProjectId = resolveProjectId(args, context)
        val project = if (existingProjectId.isNotBlank()) {
            repository.observeProject(existingProjectId).first()
                ?: createCinemaProject(parsedBook.bookTitle, visualStyle)
        } else {
            createCinemaProject(parsedBook.bookTitle, visualStyle)
        }

        context.onStatusUpdate("正在无损导入《${project.title}》共 ${parsedBook.chapters.size} 章原著...")
        val importedEpisodes = repository.importNovelBook(project.id, parsedBook).getOrThrow()

        val payload = buildJsonObject {
            put("project_id", project.id)
            put("project_title", project.title)
            put("total_word_count", parsedBook.totalWordCount)
            put("chapter_count", importedEpisodes.size)
            put(
                "episodes",
                buildJsonArray {
                    importedEpisodes.forEach { ep ->
                        add(
                            buildJsonObject {
                                put("episode_id", ep.id)
                                put("chapter_number", ep.episodeNumber)
                                put("title", ep.title)
                                put("char_count", ep.sourceNovelText.length)
                            }
                        )
                    }
                }
            )
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = "已无损导入《${project.title}》，共 ${importedEpisodes.size} 章（约 ${parsedBook.totalWordCount} 字）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleReadChapterSource(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节，请提供有效的 episode_id 或 chapter_number")
        val shots = repository.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        val payload = buildJsonObject {
            put("project_id", episode.projectId)
            put("episode_id", episode.id)
            put("chapter_number", episode.episodeNumber)
            put("title", episode.title)
            put("shot_count", shots.size)
            put("source_novel_text", episode.sourceNovelText)
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = "已读取第 ${episode.episodeNumber} 章《${episode.title}》原文（${episode.sourceNovelText.length} 字，当前 ${shots.size} 个分镜）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleBuildStoryBible(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank()) return errorResult("缺少 project_id")

        syncModelSlotsToLegacyStore()
        context.onStatusUpdate("正在分析原著并构建全书故事圣经（角色与核心场景）...")
        val (charCount, sceneCount) = repository.extractStoryBibleFromNovel(projectId).getOrThrow()
        val characters = repository.observeCharacters(projectId).first()
        val scenes = repository.observeScenes(projectId).first()

        val payload = buildJsonObject {
            put("project_id", projectId)
            put("new_characters", charCount)
            put("new_scenes", sceneCount)
            put("total_characters", characters.size)
            put("total_scenes", scenes.size)
            put(
                "characters",
                buildJsonArray {
                    characters.forEach { c ->
                        add(
                            buildJsonObject {
                                put("id", c.id)
                                put("name", c.name)
                                put("role_tag", c.roleTag)
                                put("appearance_prompt", c.appearancePrompt)
                                put("wardrobe_prompt", c.wardrobePrompt)
                            }
                        )
                    }
                }
            )
            put(
                "scenes",
                buildJsonArray {
                    scenes.forEach { s ->
                        add(
                            buildJsonObject {
                                put("id", s.id)
                                put("name", s.name)
                                put("lighting_style", s.lightingStyle)
                            }
                        )
                    }
                }
            )
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = "故事圣经已构建完成：共 ${characters.size} 名角色、${scenes.size} 个核心场景",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleGenerateCharacterPortraits(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank()) return errorResult("缺少 project_id")

        syncModelSlotsToLegacyStore()
        val targetCharId = args.str("character_id").trim()
        val targetCharName = args.str("character_name").trim()
        val appearanceFeedback = args.str("appearance_feedback").trim()

        val allCharacters = repository.observeCharacters(projectId).first()
        if (allCharacters.isEmpty()) {
            return errorResult("当前项目尚无角色卡，请先调用 build_story_bible")
        }

        val hasExplicitCharacterFilter = targetCharId.isNotEmpty() || targetCharName.isNotEmpty()
        val specificCharacter = when {
            targetCharId.isNotEmpty() -> allCharacters.firstOrNull { it.id == targetCharId }
            targetCharName.isNotEmpty() -> allCharacters.firstOrNull { it.name.equals(targetCharName, ignoreCase = true) }
            else -> null
        }

        if (hasExplicitCharacterFilter && specificCharacter == null) {
            val validNames = allCharacters.joinToString("、") { "${it.name}(${it.id})" }
            return errorResult(
                "未找到指定角色（character_id='$targetCharId', character_name='$targetCharName'）。当前项目有效角色：$validNames"
            )
        }

        val allScenes = repository.observeScenes(projectId).first()
        val pendingImageCalls = when {
            specificCharacter != null -> 1
            appearanceFeedback.isNotEmpty() -> allCharacters.size
            else -> {
                val missingChars = allCharacters.count { it.referenceImageUrl.isBlank() }
                val missingScenes = allScenes.count {
                    it.localImagePath.isBlank() && it.referenceImageUrl.isBlank()
                }
                missingChars + missingScenes
            }
        }

        val imageProvider = repository.configStore.getImageConfig().providerType
        val estimatedCost = roundToCents(pendingImageCalls * imagePricePerCallCny(imageProvider))
        checkBudgetGateOrNull(
            projectId = projectId,
            targetScopeId = projectId,
            toolName = TOOL_GENERATE_CHARACTER_PORTRAITS,
            scopeLabel = "角色定妆照与场景概念图（预计 $pendingImageCalls 张）",
            estimatedCostCny = estimatedCost,
            context = context
        )?.let { return it }

        val costBefore = repository.getProjectActualCostCny(projectId)
        val generatedCharsCount: Int
        val generatedScenesCount: Int

        if (specificCharacter != null) {
            val updatedChar = if (appearanceFeedback.isNotEmpty()) {
                val mergedPrompt = "${specificCharacter.appearancePrompt}；用户指定调整：$appearanceFeedback"
                val edited = specificCharacter.copy(appearancePrompt = mergedPrompt)
                repository.saveCharacter(edited)
                edited
            } else {
                specificCharacter
            }
            context.onStatusUpdate("正在重绘角色定妆照：${updatedChar.name}...")
            repository.generateCharacterPortrait(updatedChar.id).getOrThrow()
            generatedCharsCount = 1
            generatedScenesCount = 0
        } else if (appearanceFeedback.isNotEmpty()) {
            // 全局风格驳回：必须逐个角色调用 generateCharacterPortrait 强制重绘已有定妆照
            var regenerated = 0
            allCharacters.forEachIndexed { idx, ch ->
                val edited = ch.copy(
                    appearancePrompt = "${ch.appearancePrompt}；统一风格调整：$appearanceFeedback"
                )
                repository.saveCharacter(edited)
                context.onStatusUpdate("正在按统一反馈强制重绘角色定妆照 (${idx + 1}/${allCharacters.size})：${ch.name}...")
                repository.generateCharacterPortrait(ch.id).getOrThrow()
                regenerated++
            }
            generatedCharsCount = regenerated
            generatedScenesCount = 0
        } else {
            context.onStatusUpdate("正在批量生成角色定妆照与核心场景概念图...")
            val pair = repository.generateAllProjectCharacterPortraitsAndScenes(projectId) { status ->
                context.onStatusUpdate(status)
            }.getOrThrow()
            generatedCharsCount = pair.first
            generatedScenesCount = pair.second
        }

        val costAfter = repository.getProjectActualCostCny(projectId)
        val deltaCost = (costAfter - costBefore).coerceAtLeast(0.0)

        val refreshedCharacters = repository.observeCharacters(projectId).first()
        val refreshedScenes = repository.observeScenes(projectId).first()
        val portraitPaths = refreshedCharacters.mapNotNull { it.referenceImageUrl.trim().takeIf { p -> p.isNotEmpty() } }
        val scenePaths = refreshedScenes.mapNotNull {
            it.localImagePath.trim().ifBlank { it.referenceImageUrl.trim() }.takeIf { p -> p.isNotEmpty() }
        }
        val allArtifacts = (portraitPaths + scenePaths).distinct()

        val hasPortraitGrant = context.approvedPortraitProjectId != null &&
            (context.approvedPortraitProjectId == projectId || context.approvedPortraitProjectId == "*")
        if (hasPortraitGrant) {
            context.onConsumePortraitApproval()
        }
        val shouldPause = context.approvalPolicy.pauseAfterCharacterPortraits && !hasPortraitGrant
        val approval = if (shouldPause) {
            AgentApprovalRequest(
                id = "appr_portraits_${UUID.randomUUID().toString().take(8)}",
                kind = ApprovalKind.CHARACTER_PORTRAITS,
                title = "请确认角色定妆照",
                description = "已生成 ${refreshedCharacters.size} 名角色定妆照（本次新生成 $generatedCharsCount 张角色图、$generatedScenesCount 张场景图）。确认通过后将继续自动改编分镜并渲染成片；如需调整造型可直接输入反馈。",
                previewPaths = portraitPaths.ifEmpty { allArtifacts },
                metadataJson = buildJsonObject {
                    put("project_id", projectId)
                    put("character_count", refreshedCharacters.size)
                }.toString()
            )
        } else {
            null
        }

        val payload = buildJsonObject {
            put("project_id", projectId)
            put("generated_characters", generatedCharsCount)
            put("generated_scenes", generatedScenesCount)
            put("total_portraits_ready", portraitPaths.size)
            put("cost_delta_cny", deltaCost)
            put("awaiting_approval", approval != null)
            put(
                "portraits",
                buildJsonArray {
                    refreshedCharacters.forEach { c ->
                        add(
                            buildJsonObject {
                                put("character_id", c.id)
                                put("name", c.name)
                                put("image_path", c.referenceImageUrl)
                            }
                        )
                    }
                }
            )
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = if (approval != null) {
                "角色定妆照已生成（共 ${portraitPaths.size} 张），等待你确认后继续制作"
            } else {
                "角色定妆照与场景概念图已就绪（共 ${allArtifacts.size} 张）"
            },
            payloadJson = payload.toString(),
            artifactPaths = allArtifacts,
            approvalRequest = approval,
            costDeltaCny = deltaCost
        )
    }

    private suspend fun handleAdaptChapterStoryboard(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")
        val targetShots = (args.int("target_shot_count") ?: 8).coerceIn(4, 40)
        val revisionFeedback = args.str("revision_feedback").trim()

        syncModelSlotsToLegacyStore()
        context.onStatusUpdate("正在忠实改编第 ${episode.episodeNumber} 章《${episode.title}》分镜脚本...")

        val projectBefore = if (revisionFeedback.isNotEmpty()) {
            repository.observeProject(episode.projectId).first()
        } else {
            null
        }
        val shots = if (projectBefore != null && revisionFeedback.isNotEmpty()) {
            val injectedNotes = buildString {
                if (projectBefore.storyBibleNotes.isNotBlank()) {
                    append(projectBefore.storyBibleNotes.trim())
                    append("\n")
                }
                append("【第 ${episode.episodeNumber} 章分镜修订意见】")
                append(revisionFeedback)
            }
            repository.updateProjectProductionSettings(
                projectId = projectBefore.id,
                aspectRatio = projectBefore.aspectRatio,
                narratorVoiceId = projectBefore.narratorVoiceId,
                storyBibleNotes = injectedNotes
            )
            try {
                repository.adaptImportedChapterFaithfully(episode.id, targetShots).getOrThrow()
            } finally {
                withContext(NonCancellable) {
                    runCatching {
                        repository.updateProjectProductionSettings(
                            projectId = projectBefore.id,
                            aspectRatio = projectBefore.aspectRatio,
                            narratorVoiceId = projectBefore.narratorVoiceId,
                            storyBibleNotes = projectBefore.storyBibleNotes
                        )
                    }
                }
            }
        } else {
            repository.adaptImportedChapterFaithfully(episode.id, targetShots).getOrThrow()
        }

        val hasStoryboardGrant = context.approvedStoryboardEpisodeId != null &&
            (context.approvedStoryboardEpisodeId == episode.id || context.approvedStoryboardEpisodeId == "*")
        if (hasStoryboardGrant) {
            context.onConsumeStoryboardApproval()
        }

        val approval = if (context.approvalPolicy.pauseAfterChapterStoryboard && !hasStoryboardGrant) {
            AgentApprovalRequest(
                id = "appr_storyboard_${UUID.randomUUID().toString().take(8)}",
                kind = ApprovalKind.STORYBOARD_REVIEW,
                title = "请审阅第 ${episode.episodeNumber} 章分镜脚本",
                description = "第 ${episode.episodeNumber} 章《${episode.title}》已改编为 ${shots.size} 个 16:9 电影分镜，确认后将继续生图与渲染。",
                metadataJson = buildJsonObject {
                    put("project_id", episode.projectId)
                    put("episode_id", episode.id)
                    put("shot_count", shots.size)
                }.toString()
            )
        } else {
            null
        }

        val payload = buildJsonObject {
            put("project_id", episode.projectId)
            put("episode_id", episode.id)
            put("chapter_number", episode.episodeNumber)
            put("shot_count", shots.size)
            put("revision_feedback_applied", revisionFeedback.isNotEmpty())
            put("awaiting_approval", approval != null)
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = "第 ${episode.episodeNumber} 章已忠实改编为 ${shots.size} 个分镜",
            payloadJson = payload.toString(),
            approvalRequest = approval
        )
    }

    private suspend fun handleCheckAndRepairFidelity(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")

        syncModelSlotsToLegacyStore()
        context.onStatusUpdate("正在核验第 ${episode.episodeNumber} 章原著忠实度...")
        val before = repository.analyzeEpisodeNovelFidelity(episode.id).getOrThrow()

        var boundCharacters = 0
        if (before.missingCharacterIds.isNotEmpty()) {
            boundCharacters = repository.autoBindMissingCharactersFromFidelity(episode.id).getOrDefault(0)
        }

        var repairedDialogues = 0
        if (before.missingDialogues.isNotEmpty()) {
            context.onStatusUpdate("检测到 ${before.missingDialogues.size} 处原著对白遗漏，正在自动修复...")
            repairedDialogues = repository.repairEpisodeFidelityDialogues(episode.id).getOrDefault(0)
        }

        val after = repository.analyzeEpisodeNovelFidelity(episode.id).getOrThrow()
        val payload = buildJsonObject {
            put("episode_id", episode.id)
            put("chapter_number", episode.episodeNumber)
            put("before_overall_fidelity_percent", before.overallFidelityPercent)
            put("after_overall_fidelity_percent", after.overallFidelityPercent)
            put("dialogue_coverage_percent", after.dialogueCoveragePercent)
            put("narration_coverage_percent", after.narrationCoveragePercent)
            put("auto_bound_character_shots", boundCharacters)
            put("repaired_dialogue_patches", repairedDialogues)
            put("remaining_missing_dialogues", after.missingDialogues.size)
            put("remaining_missing_characters", after.missingCharacterNames.size)
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = "第 ${episode.episodeNumber} 章原著忠实度：${before.overallFidelityPercent}% → ${after.overallFidelityPercent}%（补绑角色 $boundCharacters 处，修复对白 $repairedDialogues 处）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleGenerateChapterKeyframes(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")

        syncModelSlotsToLegacyStore()
        val shots = repository.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        if (shots.isEmpty()) {
            return errorResult("第 ${episode.episodeNumber} 章尚无分镜，请先调用 adapt_chapter_storyboard")
        }

        val pendingShotsCount = shots.count { shot ->
            shot.keyframeLocalPath.isBlank() || !File(shot.keyframeLocalPath).exists()
        }
        val imageProvider = repository.configStore.getImageConfig().providerType
        val estimatedCost = roundToCents(pendingShotsCount * imagePricePerCallCny(imageProvider))
        checkBudgetGateOrNull(
            projectId = episode.projectId,
            targetScopeId = episode.id,
            toolName = TOOL_GENERATE_CHAPTER_KEYFRAMES,
            scopeLabel = "第 ${episode.episodeNumber} 章分镜关键首帧（$pendingShotsCount 镜）",
            estimatedCostCny = estimatedCost,
            context = context,
            chapterNumber = episode.episodeNumber
        )?.let { return it }

        val costBefore = repository.getProjectActualCostCny(episode.projectId)
        var successCount = 0
        val generatedPaths = mutableListOf<String>()
        for ((index, shot) in shots.withIndex()) {
            if (shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()) {
                generatedPaths.add(shot.keyframeLocalPath)
                successCount++
                continue
            }
            context.onStatusUpdate("正在生成第 ${episode.episodeNumber} 章分镜首帧 (${index + 1}/${shots.size})...")
            val res = repository.generateShotKeyframe(shot.id)
            res.onSuccess { updated ->
                successCount++
                if (updated.keyframeLocalPath.isNotBlank()) {
                    generatedPaths.add(updated.keyframeLocalPath)
                }
            }
        }
        val costAfter = repository.getProjectActualCostCny(episode.projectId)
        val deltaCost = (costAfter - costBefore).coerceAtLeast(0.0)

        val payload = buildJsonObject {
            put("episode_id", episode.id)
            put("chapter_number", episode.episodeNumber)
            put("total_shots", shots.size)
            put("keyframes_ready", successCount)
            put("cost_delta_cny", deltaCost)
        }
        return AgentToolExecutionResult(
            ok = successCount > 0,
            summary = "第 ${episode.episodeNumber} 章分镜首帧已就绪：$successCount/${shots.size} 镜",
            payloadJson = payload.toString(),
            artifactPaths = generatedPaths.distinct(),
            costDeltaCny = deltaCost
        )
    }

    private suspend fun handleInspectVisualConsistency(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val imagePath = args.str("image_path").trim()
        val expectedDesc = args.str("expected_description").trim()
        if (imagePath.isEmpty() || expectedDesc.isEmpty()) {
            return errorResult("inspect_visual_consistency 需要提供 image_path 与 expected_description")
        }

        val visionPair = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION)
        if (visionPair == null || (visionPair.first.requiresApiKey && visionPair.second.isBlank())) {
            val payload = buildJsonObject {
                put("skipped", true)
                put("reason", "vision_slot_not_configured")
                put("image_path", imagePath)
            }
            return AgentToolExecutionResult(
                ok = true,
                summary = "未配置视觉质检模型（Vision 槽位），已跳过自动视觉审核",
                payloadJson = payload.toString()
            )
        }

        context.onStatusUpdate("正在调用视觉质检模型审核画面一致性...")
        val result = agentClient.inspectImage(
            profile = visionPair.first,
            apiKey = visionPair.second,
            imagePath = imagePath,
            expectedDescription = expectedDesc
        )
        val payload = buildJsonObject {
            put("passed", result.passed)
            put("score", result.score)
            put("summary", result.summary)
            put(
                "issues",
                buildJsonArray {
                    result.issues.forEach { add(JsonPrimitive(it)) }
                }
            )
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = "视觉质检${if (result.passed) "通过" else "未通过"}（${result.score} 分）：${result.summary}",
            payloadJson = payload.toString(),
            artifactPaths = listOf(imagePath)
        )
    }

    private suspend fun handleGenerateChapterVideos(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")
        val enableTailChaining = args.bool("enable_tail_frame_chaining") ?: true

        syncModelSlotsToLegacyStore()
        val estimate = repository.estimateEpisodeProductionCost(
            episodeId = episode.id,
            enableAutoLipSync = false
        )
        val estimatedCost = estimate.estimatedCostCny

        checkBudgetGateOrNull(
            projectId = episode.projectId,
            targetScopeId = episode.id,
            toolName = TOOL_GENERATE_CHAPTER_VIDEOS,
            scopeLabel = "第 ${episode.episodeNumber} 章视频镜头渲染",
            estimatedCostCny = estimatedCost,
            context = context,
            chapterNumber = episode.episodeNumber
        )?.let { return it }

        val costBefore = repository.getProjectActualCostCny(episode.projectId)
        context.onStatusUpdate("正在渲染第 ${episode.episodeNumber} 章视频镜头（共 ${estimate.pendingVideoShots} 个待渲染镜头）...")
        val (succeeded, failed) = repository.generateAllShotsInEpisode(
            episodeId = episode.id,
            enableTailFrameChaining = enableTailChaining
        )
        val costAfter = repository.getProjectActualCostCny(episode.projectId)
        val deltaCost = (costAfter - costBefore).coerceAtLeast(0.0)

        val shots = repository.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        val completedCount = shots.count { it.status == ShotStatus.COMPLETED && it.localVideoPath.isNotBlank() }
        val videoPaths = shots.mapNotNull { it.localVideoPath.trim().takeIf { p -> p.isNotEmpty() } }

        val payload = buildJsonObject {
            put("episode_id", episode.id)
            put("chapter_number", episode.episodeNumber)
            put("newly_succeeded", succeeded)
            put("failed_count", failed)
            put("completed_shots", completedCount)
            put("total_shots", shots.size)
            put("cost_delta_cny", deltaCost)
        }
        return AgentToolExecutionResult(
            ok = completedCount > 0,
            summary = "第 ${episode.episodeNumber} 章视频渲染完成：本次成功 $succeeded 镜，失败 $failed 镜（总计完成 $completedCount/${shots.size} 镜）",
            payloadJson = payload.toString(),
            artifactPaths = videoPaths,
            previewVideoPath = videoPaths.firstOrNull(),
            costDeltaCny = deltaCost
        )
    }

    private suspend fun handleGenerateChapterVoiceover(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")

        syncModelSlotsToLegacyStore()
        val shots = repository.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        val speakableShots = shots.filter { it.dialogue.isNotBlank() || it.narration.isNotBlank() }
        if (speakableShots.isEmpty()) {
            return AgentToolExecutionResult(
                ok = true,
                summary = "第 ${episode.episodeNumber} 章无台词/旁白需要配音",
                payloadJson = buildJsonObject {
                    put("episode_id", episode.id)
                    put("generated_audio_count", 0)
                    put("cost_delta_cny", 0.0)
                }.toString()
            )
        }

        val pendingSpeakable = speakableShots.filter { shot ->
            shot.localAudioPath.isBlank() || !File(shot.localAudioPath).exists()
        }
        val pendingChars = pendingSpeakable.sumOf { it.dialogue.length + it.narration.length }
        val ttsProvider = repository.configStore.getTtsConfig().providerType
        val ttsRate = ttsPricePerThousandCharsCny(ttsProvider)
        val estimatedCost = if (pendingChars > 0 && ttsRate > 0.0) {
            roundToCents((pendingChars / 1000.0) * ttsRate).coerceAtLeast(0.01)
        } else {
            0.0
        }

        checkBudgetGateOrNull(
            projectId = episode.projectId,
            targetScopeId = episode.id,
            toolName = TOOL_GENERATE_CHAPTER_VOICEOVER,
            scopeLabel = "第 ${episode.episodeNumber} 章角色配音与旁白合成（${pendingSpeakable.size} 镜）",
            estimatedCostCny = estimatedCost,
            context = context,
            chapterNumber = episode.episodeNumber
        )?.let { return it }

        val costBefore = repository.getProjectActualCostCny(episode.projectId)
        var successCount = 0
        val audioPaths = mutableListOf<String>()
        for ((index, shot) in speakableShots.withIndex()) {
            if (shot.localAudioPath.isNotBlank() && File(shot.localAudioPath).exists()) {
                audioPaths.add(shot.localAudioPath)
                successCount++
                continue
            }
            context.onStatusUpdate("正在合成第 ${episode.episodeNumber} 章配音 (${index + 1}/${speakableShots.size})...")
            repository.generateShotAudio(shot.id).onSuccess { updated ->
                successCount++
                if (updated.localAudioPath.isNotBlank()) {
                    audioPaths.add(updated.localAudioPath)
                }
            }
        }
        val costAfter = repository.getProjectActualCostCny(episode.projectId)
        val deltaCost = (costAfter - costBefore).coerceAtLeast(0.0)

        val payload = buildJsonObject {
            put("episode_id", episode.id)
            put("chapter_number", episode.episodeNumber)
            put("speakable_shots", speakableShots.size)
            put("generated_audio_count", successCount)
            put("cost_delta_cny", deltaCost)
        }
        return AgentToolExecutionResult(
            ok = successCount > 0,
            summary = "第 ${episode.episodeNumber} 章配音合成完成：$successCount/${speakableShots.size} 镜",
            payloadJson = payload.toString(),
            artifactPaths = audioPaths.distinct(),
            costDeltaCny = deltaCost
        )
    }

    private suspend fun handleComposeChapterVideo(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")
        val burnSubtitles = args.bool("burn_subtitles") ?: true

        context.onStatusUpdate("正在合成第 ${episode.episodeNumber} 章完整电影 MP4...")
        val outputPath = repository.assembleEpisodeVideo(
            episodeId = episode.id,
            exportToGallery = false,
            burnSubtitles = burnSubtitles,
            onProgress = { pct ->
                context.onStatusUpdate("正在合成第 ${episode.episodeNumber} 章 MP4 ($pct%)...")
            }
        ).getOrThrow()

        val payload = buildJsonObject {
            put("project_id", episode.projectId)
            put("episode_id", episode.id)
            put("chapter_number", episode.episodeNumber)
            put("output_mp4_path", outputPath)
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = "第 ${episode.episodeNumber} 章《${episode.title}》成片已合成：$outputPath",
            payloadJson = payload.toString(),
            artifactPaths = listOf(outputPath),
            previewVideoPath = outputPath
        )
    }

    private suspend fun handleMergeLongFilm(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank()) return errorResult("缺少 project_id")

        val requestedIds = (args["episode_ids"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .orEmpty()

        val targetIds = if (requestedIds.isNotEmpty()) {
            requestedIds
        } else {
            repository.observeEpisodes(projectId).first()
                .sortedBy { it.episodeNumber }
                .filter { it.exportedVideoPath.isNotBlank() }
                .map { it.id }
        }
        if (targetIds.isEmpty()) {
            return errorResult("当前项目尚无已合成的章节成片可供合并")
        }

        context.onStatusUpdate("正在将 ${targetIds.size} 个章节合成完整长篇电影...")
        val (filmFile, srtFile) = repository.mergeChaptersToLongFilm(
            projectId = projectId,
            episodeIds = targetIds,
            onProgress = { pct ->
                context.onStatusUpdate("正在合成长篇总电影 ($pct%)...")
            }
        ).getOrThrow()

        val payload = buildJsonObject {
            put("project_id", projectId)
            put("merged_episode_count", targetIds.size)
            put("long_film_path", filmFile.absolutePath)
            put("subtitle_path", srtFile.absolutePath)
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = "长篇总电影已合成（共 ${targetIds.size} 章）：${filmFile.absolutePath}",
            payloadJson = payload.toString(),
            artifactPaths = listOf(filmFile.absolutePath, srtFile.absolutePath),
            previewVideoPath = filmFile.absolutePath
        )
    }

    private suspend fun checkBudgetGateOrNull(
        projectId: String,
        targetScopeId: String,
        toolName: String,
        scopeLabel: String,
        estimatedCostCny: Double,
        context: ToolExecutionContext,
        chapterNumber: Int? = null
    ): AgentToolExecutionResult? {
        if (estimatedCostCny <= 0.0) return null

        val hasBudgetGrant = context.approvedBudgetEpisodeId != null &&
            (context.approvedBudgetEpisodeId == targetScopeId || context.approvedBudgetEpisodeId == "*") &&
            (context.approvedBudgetToolName.isNullOrBlank() || context.approvedBudgetToolName == toolName)
        if (hasBudgetGrant) {
            context.onConsumeBudgetApproval()
            return null
        }

        val realSpent = maxOf(context.spentCny, repository.getProjectActualCostCny(projectId))
        val cap = context.approvalPolicy.budgetCapCny
        if (!shouldTriggerBudgetGate(context.approvalPolicy, realSpent, estimatedCostCny)) {
            return null
        }

        val approval = AgentApprovalRequest(
            id = "appr_budget_${UUID.randomUUID().toString().take(8)}",
            kind = ApprovalKind.BUDGET_LIMIT,
            title = "预计费用超出预算上限",
            description = String.format(
                Locale.ROOT,
                "%s预计费用 ¥%.2f，加上当前实际已花费 ¥%.2f 将超过预算上限 ¥%.2f。请确认是否放行本次执行或提高预算上限。",
                scopeLabel,
                estimatedCostCny,
                realSpent,
                cap
            ),
            estimatedCostCny = estimatedCostCny,
            currentSpentCny = realSpent,
            budgetCapCny = cap,
            metadataJson = buildJsonObject {
                put("project_id", projectId)
                put("episode_id", targetScopeId)
                put("tool_name", toolName)
                if (chapterNumber != null) {
                    put("chapter_number", chapterNumber)
                }
                put("estimated_cost_cny", estimatedCostCny)
            }.toString()
        )
        val payload = buildJsonObject {
            put("project_id", projectId)
            put("episode_id", targetScopeId)
            put("tool_name", toolName)
            put("paused_for_budget", true)
            put("estimated_cost_cny", estimatedCostCny)
            put("spent_cny", realSpent)
            put("budget_cap_cny", cap)
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = String.format(
                Locale.ROOT,
                "%s预计耗费 ¥%.2f（超预算上限 ¥%.2f），已暂停等待预算审批",
                scopeLabel,
                estimatedCostCny,
                cap
            ),
            payloadJson = payload.toString(),
            approvalRequest = approval
        )
    }

    private suspend fun createCinemaProject(title: String, visualStyle: String) =
        repository.createProject(
            title = title,
            genre = DramaGenre.NOVEL_GENERAL,
            logline = "《$title》原著忠实长篇影视化改编（16:9 电影级真人写实）",
            visualStyle = visualStyle,
            providerId = repository.configStore.activeProviderIdFlow.first()
        ).also { created ->
            repository.updateProjectProductionSettings(
                projectId = created.id,
                aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                narratorVoiceId = created.narratorVoiceId,
                storyBibleNotes = created.storyBibleNotes
            )
        }

    private suspend fun syncModelSlotsToLegacyStore() {
        runCatching {
            modelSlotStore.syncBackToLegacyConfig(repository.configStore)
        }
    }

    private fun resolveProjectId(args: JsonObject, context: ToolExecutionContext): String =
        args.str("project_id").trim().ifBlank { context.projectId.trim() }

    private suspend fun resolveEpisode(args: JsonObject, context: ToolExecutionContext): Episode? {
        val explicitId = args.str("episode_id").trim()
        val chapterNum = args.int("chapter_number")
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank() && explicitId.isEmpty()) return null

        if (projectId.isNotBlank()) {
            val episodes = repository.observeEpisodes(projectId).first().sortedBy { it.episodeNumber }
            if (explicitId.isNotEmpty()) {
                return episodes.firstOrNull { it.id == explicitId }
            }
            if (chapterNum != null) {
                return episodes.firstOrNull { it.episodeNumber == chapterNum }
            }
            return episodes.firstOrNull()
        }
        return null
    }

    private fun parseArgsObject(argsJson: String): JsonObject {
        val trimmed = argsJson.trim()
        if (trimmed.isEmpty()) return JsonObject(emptyMap())
        val element = try {
            json.parseToJsonElement(trimmed)
        } catch (err: Exception) {
            throw IllegalArgumentException(err.message ?: "无法解析 JSON", err)
        }
        return element as? JsonObject
            ?: throw IllegalArgumentException("工具参数必须是 JSON 对象")
    }

    private fun imagePricePerCallCny(provider: ImageProviderType): Double = when (provider) {
        ImageProviderType.LOCAL_KEYFRAME -> 0.0
        ImageProviderType.DASHSCOPE_WANX_IMG -> 0.12
        ImageProviderType.OPENAI_COMPAT -> 0.15
    }

    private fun ttsPricePerThousandCharsCny(provider: TtsProviderType): Double = when (provider) {
        TtsProviderType.LOCAL_SYNTH_TTS -> 0.0
        TtsProviderType.DASHSCOPE_COSYVOICE -> 0.10
        TtsProviderType.OPENAI_COMPAT_TTS -> 0.12
        TtsProviderType.FISH_SPEECH -> 0.15
        TtsProviderType.MINIMAX_TTS -> 0.18
    }

    private fun roundToCents(amount: Double): Double = round(amount * 100.0) / 100.0

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

    private fun JsonObject.int(key: String): Int? =
        this[key]?.jsonPrimitive?.intOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.jsonPrimitive?.booleanOrNull

    private fun errorResult(message: String): AgentToolExecutionResult = AgentToolExecutionResult(
        ok = false,
        summary = message,
        payloadJson = buildJsonObject { put("error", message) }.toString()
    )

    companion object {
        const val TOOL_GET_PROJECT_STATUS = "get_project_status"
        const val TOOL_IMPORT_NOVEL_TEXT = "import_novel_text"
        const val TOOL_READ_CHAPTER_SOURCE = "read_chapter_source"
        const val TOOL_BUILD_STORY_BIBLE = "build_story_bible"
        const val TOOL_GENERATE_CHARACTER_PORTRAITS = "generate_character_portraits"
        const val TOOL_ADAPT_CHAPTER_STORYBOARD = "adapt_chapter_storyboard"
        const val TOOL_CHECK_AND_REPAIR_FIDELITY = "check_and_repair_fidelity"
        const val TOOL_GENERATE_CHAPTER_KEYFRAMES = "generate_chapter_keyframes"
        const val TOOL_INSPECT_VISUAL_CONSISTENCY = "inspect_visual_consistency"
        const val TOOL_GENERATE_CHAPTER_VIDEOS = "generate_chapter_videos"
        const val TOOL_GENERATE_CHAPTER_VOICEOVER = "generate_chapter_voiceover"
        const val TOOL_COMPOSE_CHAPTER_VIDEO = "compose_chapter_video"
        const val TOOL_MERGE_LONG_FILM = "merge_long_film"

        private const val DEFAULT_CINEMA_VISUAL_STYLE =
            "电影级真人写实质感，35mm 自然光影，16:9 长篇小说忠实影视化构图，拒绝竖屏土味短剧感"

        /**
         * 预算门控判定：
         * - 仅当 `pauseOnBudgetLimit == false` 时跳过；
         * - 当 `pauseOnBudgetLimit == true` 且 `budgetCapCny <= 0.0` 时，任何 `estimatedCostCny > 0.0` 均触发预算审批；
         * - 否则当 `realSpentCny + estimatedCostCny > budgetCapCny` 时触发预算审批。
         */
        internal fun shouldTriggerBudgetGate(
            policy: AgentApprovalPolicy,
            realSpentCny: Double,
            estimatedCostCny: Double
        ): Boolean {
            if (!policy.pauseOnBudgetLimit) return false
            if (estimatedCostCny <= 0.0) return false
            val cap = policy.sanitized().budgetCapCny
            if (cap <= 0.0) return true
            return (realSpentCny.coerceAtLeast(0.0) + estimatedCostCny) > cap
        }

        internal val DEFAULT_TOOL_SPECS: List<AgentToolSpec> = listOf(
            AgentToolSpec(
                name = TOOL_GET_PROJECT_STATUS,
                displayTitle = "查询项目进度",
                description = "读取当前项目的章节、角色、场景、分镜进度与成片路径，用于了解全片当前状态。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string", "description": "项目 ID，留空则使用当前会话绑定的项目" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_IMPORT_NOVEL_TEXT,
                displayTitle = "导入小说正文",
                description = "将完整小说文本按原著章节无损解析并导入项目（若无项目则自动创建 16:9 真人电影级项目），绝不截断章节。若会话已附带大篇幅原著文件，可省略 novel_text 直接导入。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string", "description": "已有项目 ID，留空则新建项目" },
                        "title": { "type": "string", "description": "小说书名或项目标题" },
                        "novel_text": { "type": "string", "description": "完整原著小说正文（若会话已附带大文件可留空自动读取）" },
                        "visual_style": { "type": "string", "description": "视觉画风，默认 16:9 电影级真人写实质感" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_READ_CHAPTER_SOURCE,
                displayTitle = "读取章节原文",
                description = "读取指定章节（按 episode_id 或 chapter_number）的完整原著正文与当前分镜数量。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_id": { "type": "string" },
                        "chapter_number": { "type": "integer", "description": "章节号（从 1 开始）" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_BUILD_STORY_BIBLE,
                displayTitle = "构建故事圣经",
                description = "从已导入的原著小说中提取全书主要角色卡与核心场景卡，统一外貌、服装与环境光影锚点。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_GENERATE_CHARACTER_PORTRAITS,
                displayTitle = "生成角色定妆照",
                description = "为项目全部角色与场景生成定妆照/概念图，或按 character_id/character_name 单独重绘指定角色。若开启定妆审批策略将由内核自动暂停等待用户确认。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "character_id": { "type": "string", "description": "可选，仅重绘单个角色 ID" },
                        "character_name": { "type": "string", "description": "可选，按角色名重绘" },
                        "appearance_feedback": { "type": "string", "description": "可选，用户反馈的造型修改要求，会更新角色外貌提示词并强制重绘" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_ADAPT_CHAPTER_STORYBOARD,
                displayTitle = "原著忠实改编分镜",
                description = "将指定章节的原著正文 100% 忠实改编为 16:9 真人电影分镜脚本，保留全部核心情节与原著对白。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_id": { "type": "string" },
                        "chapter_number": { "type": "integer" },
                        "target_shot_count": { "type": "integer", "description": "目标分镜数，默认 8" },
                        "revision_feedback": { "type": "string", "description": "可选，用户或导演提出的分镜修订意见，将注入本次改编提示词" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_CHECK_AND_REPAIR_FIDELITY,
                displayTitle = "原著忠实度核验与修复",
                description = "检测指定章节分镜对原著对白、旁白与出场角色的覆盖率，自动补绑漏绑角色并修复缺失原著对白。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_id": { "type": "string" },
                        "chapter_number": { "type": "integer" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_GENERATE_CHAPTER_KEYFRAMES,
                displayTitle = "生成章节分镜首帧",
                description = "为指定章节尚未生成关键首帧的分镜批量绘制 16:9 电影关键帧。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_id": { "type": "string" },
                        "chapter_number": { "type": "integer" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_INSPECT_VISUAL_CONSISTENCY,
                displayTitle = "多模态视觉质检",
                description = "调用 Vision 视觉模型审核指定图片（本地路径或 http/https URL）的画质、写实感与人物一致性。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "image_path": { "type": "string", "description": "本地图片绝对路径或 http/https 图片 URL" },
                        "expected_description": { "type": "string", "description": "预期的角色外貌或分镜画面描述" }
                      },
                      "required": ["image_path", "expected_description"]
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_GENERATE_CHAPTER_VIDEOS,
                displayTitle = "生成章节视频镜头",
                description = "先估算本章视频生成费用，若超出预算上限且开启预算拦截则暂停请求用户审批；用户批准后直接重新调用本工具即可放行并自动串联首尾帧生成全章视频镜头。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_id": { "type": "string" },
                        "chapter_number": { "type": "integer" },
                        "enable_tail_frame_chaining": { "type": "boolean", "description": "是否启用尾帧衔接，默认 true" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_GENERATE_CHAPTER_VOICEOVER,
                displayTitle = "生成章节配音",
                description = "为指定章节包含对白或旁白的分镜批量合成角色情感配音与旁白音频。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_id": { "type": "string" },
                        "chapter_number": { "type": "integer" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_COMPOSE_CHAPTER_VIDEO,
                displayTitle = "合成章节电影 MP4",
                description = "将指定章节全部镜头视频、配音与字幕合成为完整章节电影 MP4 并返回预览路径。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_id": { "type": "string" },
                        "chapter_number": { "type": "integer" },
                        "burn_subtitles": { "type": "boolean", "description": "是否烧录原著中文字幕，默认 true" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_MERGE_LONG_FILM,
                displayTitle = "合成长篇总电影",
                description = "将项目内多个已成片章节按顺序无缝拼接为完整长篇电影 MP4 与章节时间戳。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_ids": {
                          "type": "array",
                          "items": { "type": "string" },
                          "description": "可选，指定要合并的章节 ID 列表；留空则自动合并所有已成片章节"
                        }
                      }
                    }
                """.trimIndent()
            )
        )
    }
}
