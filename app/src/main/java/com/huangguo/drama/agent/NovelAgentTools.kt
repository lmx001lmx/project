package com.huangguo.drama.agent

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.MediaGenerationPlan
import com.huangguo.drama.data.characterVariantStores
import com.huangguo.drama.data.continuityCandidateDirs
import com.huangguo.drama.data.ContinuityStateStore
import com.huangguo.drama.data.generateCharacterPortraitImpl
import com.huangguo.drama.data.generateSceneConceptArtImpl
import com.huangguo.drama.data.generateShotAudioImpl
import com.huangguo.drama.data.generateShotKeyframeImpl
import com.huangguo.drama.data.hasActiveVideoWork
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.ScriptRequestBudget
import com.huangguo.drama.data.autoBindMissingCharactersFromFidelity
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.storyBibleCoverage
import com.huangguo.drama.data.getLastChapterAdaptationFallback
import com.huangguo.drama.data.batchCostCny
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.data.estimateShotSpeechCostCny
import com.huangguo.drama.data.estimateVideoShotCostCny
import com.huangguo.drama.data.projectBudgetUsageCny
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.repairEpisodeFidelityDialogues
import com.huangguo.drama.data.withModelCallBudget
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.hasPendingRemoteTask
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import okio.HashingSource
import okio.blackholeSink
import okio.buffer
import okio.source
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
    val costDeltaCny: Double = 0.0,
    val operationId: String? = null
)

data class ToolExecutionContext(
    val sessionId: String,
    val projectId: String,
    val approvalPolicy: AgentApprovalPolicy,
    val spentCny: Double,
    val approvedPortraitProjectId: String? = null,
    val approvedPortraitVersion: String? = null,
    val approvedBudgetEpisodeId: String? = null,
    val approvedBudgetToolName: String? = null,
    val approvedBudgetEstimatedCostCny: Double? = null,
    val approvedStoryboards: Map<String, String> = emptyMap(),
    val attachedNovelFilePath: String? = null,
    val attachedNovelTitle: String? = null,
    val onConsumePortraitApproval: () -> Unit = {},
    val onConsumeBudgetApproval: () -> Unit = {},
    val approvedComicScope: String? = null,
    val onConsumeComicApproval: () -> Unit = {},
    val onOperationSettled: suspend (String, Double) -> Unit = { _, _ -> },
    val claimComicTarget: (String) -> Boolean = { true },
    val claimComicOperation: (String) -> Boolean = { true },
    val isCurrentProject: () -> Boolean = { true },
    val pageBudgetChars: Int = 32_000,
    val onStatusUpdate: (String) -> Unit = {}
) {
    private val budgetConsumed = AtomicBoolean()
    private val comicConsumed = AtomicBoolean()

    internal fun consumeComicApproval(scope: String): Boolean {
        if (scope != approvedComicScope || !comicConsumed.compareAndSet(false, true)) return false
        onConsumeComicApproval()
        return true
    }

    internal fun consumeBudgetApproval(scopeId: String, tool: String, estimatedCostCny: Double): Boolean {
        val approvedAmount = approvedBudgetEstimatedCostCny ?: return false
        if (scopeId.isBlank() || scopeId == "*" || approvedBudgetEpisodeId != scopeId ||
            approvedBudgetToolName != tool || !approvedAmount.isFinite() ||
            kotlin.math.abs(approvedAmount - estimatedCostCny) > 0.000001 ||
            !budgetConsumed.compareAndSet(false, true)
        ) return false
        onConsumeBudgetApproval()
        return true
    }
}

internal fun JsonObject.str(key: String): String {
    val value = this[key] ?: return ""
    if (value is JsonNull) return ""
    require(value is JsonPrimitive && value.isString) { "$key 必须是字符串" }
    return value.content
}

internal fun JsonObject.int(key: String): Int? {
    val value = this[key] ?: return null
    if (value is JsonNull) return null
    require(value is JsonPrimitive && !value.isString && value.intOrNull != null) { "$key 必须是整数" }
    return value.intOrNull
}

internal fun JsonObject.bool(key: String): Boolean? {
    val value = this[key] ?: return null
    if (value is JsonNull) return null
    require(value is JsonPrimitive && !value.isString && value.booleanOrNull != null) { "$key 必须是布尔值" }
    return value.booleanOrNull
}

internal fun JsonObject.strList(key: String): List<String> {
    val array = this[key] ?: return emptyList()
    require(array is JsonArray) { "$key 必须是字符串数组" }
    return array.map { value ->
        require(value is JsonPrimitive && value.isString && value.content.isNotBlank()) { "$key 需要非空字符串" }
        value.content.trim()
    }
}

interface NovelToolExecutor {
    fun toolSpecs(): List<AgentToolSpec>
    suspend fun execute(
        toolName: String,
        argsJson: String,
        context: ToolExecutionContext
    ): AgentToolExecutionResult
}

internal fun portraitVersion(projectId: String, characters: List<CharacterAsset>, scenes: List<SceneAsset>): String {
    val sortedCharacters = characters.sortedBy { it.id }
    val sortedScenes = scenes.sortedBy { it.id }
    val paths = sortedCharacters.map { it.referenceImageUrl } + sortedScenes.map { it.localImagePath.ifBlank { it.referenceImageUrl } }
    val versions = paths.map { path ->
        val file = File(path.removePrefix("file://"))
        if (!file.isAbsolute || !file.isFile) path else {
            val digest = HashingSource.sha256(file.source())
            digest.buffer().use { it.readAll(blackholeSink()) }
            digest.hash.hex()
        }
    }
    return okio.ByteString.of(*Json.encodeToString(listOf(projectId, Json.encodeToString(sortedCharacters),
        Json.encodeToString(sortedScenes), Json.encodeToString(versions))).toByteArray()).sha256().hex()
}

internal fun authorizedVisionPath(path: String, assets: Collection<String>): String? {
    if (path.isBlank() || assets.none { it.trim() == path }) return null
    if (path.startsWith("https://", true) || path.startsWith("http://", true)) return path
    val file = File(path.removePrefix("file://"))
    if (!file.isAbsolute || !file.isFile || !file.canRead() || file.length() == 0L) return null
    return file.canonicalPath.takeIf { it == file.absolutePath }
}

/** Keep both indexes in one status response below the current tool-turn budget. */
internal fun <T> JsonObjectBuilder.putChapterIndex(
    entries: List<T>, offset: Int, comics: Boolean = false, budget: Int = 12_000,
    projectOffset: Int = 0, row: (T) -> JsonObject
) {
    require(offset in 0..entries.size) { "清单起点无效，请从头查询项目进度" }
    val page = mutableListOf<JsonObject>()
    var remaining = minOf(budget, 12_000)
    for (index in offset until entries.size) {
        val item = row(entries[index])
        val size = item.toString().length + 1
        if (size > remaining && page.isNotEmpty()) break
        page += item
        remaining -= size
    }
    put(if (comics) "comic_chapters" else "episodes", JsonArray(page))
    val next = offset + page.size
    if (next < entries.size) put(if (comics) "next_comic_offset" else "next_episode_offset", projectOffset + next)
}

/** Page offsets are UTF-16 indices; never end a page inside a surrogate pair. */
internal fun JsonObjectBuilder.putTextPage(key: String, source: String, offset: Int, budget: Int) {
    require(offset in 0..source.length && source.getOrNull(offset)?.isLowSurrogate() != true) {
        "正文起点无效，请使用上次返回的 next_offset"
    }
    // Bound the serialized value too: escaped controls and quotes expand in a JSON tool result.
    val limit = budget.coerceIn(64, 32_000)
    var end = offset + minOf(source.length - offset, 24_000, limit - 2)
    while (true) {
        if (end < source.length && end > offset && source[end - 1].isHighSurrogate()) end--
        val text = source.substring(offset, end)
        if (JsonPrimitive(text).toString().length <= limit) {
            put(key, text)
            put("offset", offset)
            put("has_more", end < source.length)
            if (end < source.length) put("next_offset", end)
            return
        }
        end = offset + (end - offset) / 2
    }
}

internal fun chapterSourcePage(episode: Episode, shotCount: Int, offset: Int, budget: Int = 32_000) = buildJsonObject {
    put("project_id", episode.projectId)
    put("episode_id", episode.id)
    put("chapter_number", episode.episodeNumber)
    put("title", AgentContextCompactor.safeHeadSlice(episode.title, 512))
    put("shot_count", shotCount)
    put("source_chars", episode.sourceNovelText.length)
    put("source_chars_unit", "utf16_code_units")
    putTextPage("source_novel_text", episode.sourceNovelText, offset, budget)
}

/**
 * 基于真实 [DramaRepository] 与 6 槽位 [AgentModelSlotStore] 的核心小说影视化工具执行器。
 */
class RepositoryNovelToolExecutor(
    private val repository: DramaRepository,
    private val modelSlotStore: AgentModelSlotStore,
    private val agentClient: AgentLlmBackend,
    private val skillAndCheckTools: NovelAgentSkillAndCheckTools? = null,
    private val comicToolExecutor: NovelAgentComicToolExecutor? = null,
    private val json: Json = Json {
        ignoreUnknownKeys = true
    }
) : NovelToolExecutor {

    override fun toolSpecs(): List<AgentToolSpec> =
        DEFAULT_TOOL_SPECS +
            skillAndCheckTools?.toolSpecs().orEmpty() +
            if (comicToolExecutor != null) NovelAgentComicTools.toolSpecs() else emptyList()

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
            val projectId = resolveProjectId(args, context)
            if (projectId.isNotBlank() && repository.isProjectTrashed(projectId)) {
                return errorResult("项目已移入回收站，请恢复后再继续")
            }
            modelSlotStore.withExecutionConfig(repository.configStore) {
                when (toolName) {
                    TOOL_GET_PROJECT_STATUS -> handleGetProjectStatus(args, context)
                    TOOL_IMPORT_NOVEL_TEXT -> handleImportNovelText(args, context)
                    TOOL_READ_CHAPTER_SOURCE -> handleReadChapterSource(args, context)
                    TOOL_BUILD_STORY_BIBLE -> runBudgeted(
                        resolveProjectId(args, context), resolveProjectId(args, context), toolName,
                        "故事圣经提炼", 0.0, context
                    ) { handleBuildStoryBible(args, context) }
                    TOOL_GENERATE_CHARACTER_PORTRAITS -> handleGenerateCharacterPortraits(args, context)
                    TOOL_ADAPT_CHAPTER_STORYBOARD -> handleAdaptChapterStoryboard(args, context)
                    TOOL_CHECK_AND_REPAIR_FIDELITY -> handleCheckAndRepairFidelity(args, context)
                    TOOL_GENERATE_CHAPTER_KEYFRAMES -> handleGenerateChapterKeyframes(args, context)
                    TOOL_INSPECT_VISUAL_CONSISTENCY -> handleInspectVisualConsistency(args, context)
                    TOOL_GENERATE_CHAPTER_VIDEOS -> handleGenerateChapterVideos(args, context)
                    TOOL_GENERATE_CHAPTER_VOICEOVER -> handleGenerateChapterVoiceover(args, context)
                    TOOL_COMPOSE_CHAPTER_VIDEO -> handleComposeChapterVideo(args, context)
                    TOOL_MERGE_LONG_FILM -> handleMergeLongFilm(args, context)
                    NovelAgentSkillAndCheckTools.TOOL_REGENERATE_SHOT_MEDIA -> handleRegenerateShotMedia(args, context)
                    else -> if (comicToolExecutor != null && comicToolExecutor.supports(toolName)) {
                        comicToolExecutor.execute(
                            toolName = toolName,
                            argumentsJson = argsJson,
                            context = context,
                            budgetOwner = this@RepositoryNovelToolExecutor
                        )
                    } else if (skillAndCheckTools != null && skillAndCheckTools.handlesTool(toolName)) {
                        skillAndCheckTools.executeTool(
                            toolName = toolName,
                            arguments = args,
                            projectId = resolveProjectId(args, context),
                            pageBudgetChars = context.pageBudgetChars
                        ).toAgentToolExecutionResult()
                    } else AgentToolExecutionResult(
                        ok = false,
                        summary = "未知工具: $toolName",
                        payloadJson = buildJsonObject { put("error", "unknown_tool:$toolName") }.toString()
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (stop: BudgetExceededException) {
            throw stop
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
            val allProjects = repository.projectsFlow.first().filterNot { repository.isProjectTrashed(it.id) }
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
        val episodes = repository.dao.getEpisodeIndex(projectId)
        val characters = repository.observeCharacters(projectId).first()
        val scenes = repository.observeScenes(projectId).first()
        val actualCost = repository.getProjectActualCostCny(projectId)
        val exports = episodes.filter { it.exportedAt > 0L && it.exportedVideoPath.endsWith(".mp4", true) &&
            AgentQualityInspector.validMedia(it.exportedVideoPath) }
        val exportedIds = exports.mapTo(hashSetOf()) { it.id }
        val comicSummaries = comicToolExecutor?.listChapterSummaries(project.id).orEmpty()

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
            put("comic_chapter_count", comicSummaries.size)
            putChapterIndex(comicSummaries, args.int("comic_offset") ?: 0, comics = true, budget = context.pageBudgetChars / 2) { ch ->
                buildJsonObject {
                    put("chapter_id", ch.id)
                    put("chapter_number", ch.chapterNumber)
                    put("title", AgentContextCompactor.safeHeadSlice(ch.title, 512))
                    put("panel_count", ch.panelCount)
                    put("ready_panel_count", ch.readyPanelCount)
                }
            }
            put("actual_cost_cny", actualCost)
            put("source_chars_unit", "unicode_code_points")
            putChapterIndex(episodes, args.int("episode_offset") ?: 0, budget = context.pageBudgetChars / 2) { ep ->
                buildJsonObject {
                    put("episode_id", ep.id)
                    put("chapter_number", ep.episodeNumber)
                    put("title", AgentContextCompactor.safeHeadSlice(ep.title, 512))
                    put("source_chars", ep.sourceCodePoints)
                    put("total_shots", ep.totalShots)
                    put("completed_shots", ep.completedShots)
                    put("exported_video_path", ep.exportedVideoPath.takeIf { ep.id in exportedIds }.orEmpty())
                }
            }
        }
        val exportedCount = exports.size
        return AgentToolExecutionResult(
            ok = true,
            summary = "项目《${project.title}》共 ${episodes.size} 章（已成片 $exportedCount 章），角色 ${characters.size} 名，场景 ${scenes.size} 个",
            payloadJson = payload.toString(),
            previewVideoPath = exports.maxByOrNull { it.exportedAt }?.exportedVideoPath
        )
    }

    private suspend fun handleImportNovelText(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val requestedTitle = args.str("title").trim().ifBlank { context.attachedNovelTitle.orEmpty() }
        val visualStyle = args.str("visual_style").trim().ifBlank { DEFAULT_CINEMA_VISUAL_STYLE }
        val parsedBook = withContext(Dispatchers.IO) {
            resolveNovelImport(context.attachedNovelFilePath, args.str("novel_text"), requestedTitle)
        }
        if (parsedBook.chapters.isEmpty()) {
            return errorResult("未能从文本中解析出有效章节内容")
        }

        // 工具契约：project_id 留空则新建项目。这里不能回退到当前会话绑定的项目，
        // 否则在绑定小说 A 的会话里导入小说 B 会把 B 的章节追加进 A，并继续为 A 付费制作。
        val explicitProjectId = args.str("project_id").trim()
        val providerId = if (explicitProjectId.isBlank()) repository.configStore.activeProviderIdFlow.first() else ""
        context.onStatusUpdate("正在无损导入《${parsedBook.bookTitle}》共 ${parsedBook.chapters.size} 章原著...")
        // Project creation, chapter writes and verification must commit together. A failed
        // verification must not leave an empty project for the next import to duplicate.
        val (project, importedEpisodes, start) = repository.requireRoomTransaction {
            val target = if (explicitProjectId.isBlank()) {
                createCinemaProject(parsedBook.bookTitle, visualStyle, providerId)
            } else {
                repository.dao.getProject(explicitProjectId)?.toDomain()
                    ?: error("指定的 project_id=$explicitProjectId 不存在；如需新建项目请省略 project_id")
            }
            val rows = repository.importNovelBook(target.id, parsedBook).getOrThrow()
            verifyImportedBook(parsedBook, rows)
            check(rows.all { ep -> repository.dao.matchesImportedChapter(
                ep.id, target.id, ep.episodeNumber, ep.title, ep.sourceNovelText
            ) }) { "章节写入校验失败，已回滚本次导入并保留附件" }
            Triple(target, rows, repository.dao.countEarlierEpisodes(target.id, rows.first().episodeNumber))
        }

        val payload = buildJsonObject {
            put("project_id", project.id)
            put("project_title", project.title)
            put("total_word_count", parsedBook.totalWordCount)
            put("chapter_count", importedEpisodes.size)
            // The continuation belongs to get_project_status, including when appending to an existing book.
            putChapterIndex(importedEpisodes, 0, budget = context.pageBudgetChars, projectOffset = start) { ep ->
                buildJsonObject {
                    put("episode_id", ep.id)
                    put("chapter_number", ep.episodeNumber)
                    put("title", AgentContextCompactor.safeHeadSlice(ep.title, 512))
                    put("char_count", ep.sourceNovelText.length)
                }
            }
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
        val shotCount = repository.dao.episodeShotCount(episode.id)
        val payload = chapterSourcePage(episode, shotCount, args.int("offset") ?: 0, context.pageBudgetChars)
        val continuation = payload.int("next_offset")?.let { "，请从 offset=$it 继续读取" }.orEmpty()
        return AgentToolExecutionResult(
            ok = true,
            summary = "已读取第 ${episode.episodeNumber} 章《${episode.title}》原文（全章 ${episode.sourceNovelText.length} 字，当前 $shotCount 个分镜）$continuation",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleBuildStoryBible(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank()) return errorResult("缺少 project_id")

        context.onStatusUpdate("正在增量采样原著并构建故事圣经（角色与核心场景）...")
        val (charCount, sceneCount) = repository.extractStoryBibleFromNovel(projectId).getOrThrow()
        val coverage = repository.storyBibleCoverage(projectId)
        val characters = repository.observeCharacters(projectId).first()
        val scenes = repository.observeScenes(projectId).first()

        val payload = buildJsonObject {
            put("project_id", projectId)
            put("sample_coverage", coverage)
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
            summary = "故事圣经增量更新：$coverage；共 ${characters.size} 名角色、${scenes.size} 个核心场景",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleGenerateCharacterPortraits(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank()) return errorResult("缺少 project_id")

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
        val characters = when {
            specificCharacter != null -> listOf(specificCharacter)
            appearanceFeedback.isNotEmpty() -> allCharacters
            else -> allCharacters.filter { it.referenceImageUrl.isBlank() }
        }
        val scenes = if (specificCharacter == null && appearanceFeedback.isEmpty()) {
            allScenes.filter { it.localImagePath.isBlank() && it.referenceImageUrl.isBlank() }
        } else emptyList()
        val pendingImageCalls = characters.size + scenes.size

        val image = repository.resolveImageConfigForProject(projectId)
        val estimatedCost = roundToCents(pendingImageCalls * repository.estimateImageCallCostCny(image))
        val expectedCharacters = characters.associateBy { it.id }.toMutableMap()
        val expectedScenes = scenes.associateBy { it.id }.toMutableMap()
        val (scope, plan) = mediaPlan(projectId, emptyList(), image = image, portraits = true, verifyAssets = {
            val latestCharacters = repository.observeCharacters(projectId).first()
                .filter { it.id in expectedCharacters }.associateBy { it.id }
            val latestScenes = repository.observeScenes(projectId).first()
                .filter { it.id in expectedScenes }.associateBy { it.id }
            check(latestCharacters == expectedCharacters && latestScenes == expectedScenes) {
                "角色或场景生成输入已变化，请重新核价"
            }
        })
        val scopeId = operationScope(scope, specificCharacter?.id.orEmpty(), appearanceFeedback,
            json.encodeToString(characters), json.encodeToString(scenes))
        return runBudgeted(
            projectId = projectId,
            targetScopeId = scopeId,
            toolName = TOOL_GENERATE_CHARACTER_PORTRAITS,
            scopeLabel = "角色定妆照与场景概念图（预计 $pendingImageCalls 张）",
            estimatedCostCny = estimatedCost,
            context = context
        ) {
            withContext(plan) {
                generatePortraits(projectId, context, specificCharacter != null, appearanceFeedback, expectedCharacters, expectedScenes)
            }
        }
    }

    private suspend fun generatePortraits(
        projectId: String,
        context: ToolExecutionContext,
        singleCharacter: Boolean,
        appearanceFeedback: String,
        characters: MutableMap<String, CharacterAsset>,
        scenes: MutableMap<String, SceneAsset>
    ): AgentToolExecutionResult {
        val pendingImageCalls = characters.size + scenes.size
        var generatedCharsCount = 0
        var generatedScenesCount = 0
        val adjustment = if (singleCharacter) "用户指定调整" else "统一风格调整"
        characters.values.toList().forEachIndexed { idx, character ->
            val appearance = appearanceFeedback.takeIf { it.isNotEmpty() }?.let {
                "${character.appearancePrompt}；$adjustment：$it"
            }
            context.onStatusUpdate("正在生成角色定妆照 (${idx + 1}/$pendingImageCalls)：${character.name}...")
            val result = repository.generateCharacterPortraitImpl(character.id, character, appearance)
            if (result.isSuccess) {
                characters[character.id] = result.getOrThrow()
                generatedCharsCount++
            } else if (singleCharacter || appearance != null || result.exceptionOrNull() is BudgetExceededException) {
                result.getOrThrow()
            }
        }
        scenes.values.toList().forEachIndexed { idx, scene ->
            context.onStatusUpdate("正在生成场景概念图 (${characters.size + idx + 1}/$pendingImageCalls)：${scene.name}...")
            val result = repository.generateSceneConceptArtImpl(scene.id, scene)
            if (result.isSuccess) {
                scenes[scene.id] = result.getOrThrow()
                generatedScenesCount++
            } else if (result.exceptionOrNull() is BudgetExceededException) result.getOrThrow()
        }

        val refreshedCharacters = repository.observeCharacters(projectId).first()
        val refreshedScenes = repository.observeScenes(projectId).first()
        val portraitPaths = refreshedCharacters.mapNotNull { it.referenceImageUrl.trim().takeIf { p -> p.isNotEmpty() } }
        val scenePaths = refreshedScenes.mapNotNull {
            it.localImagePath.trim().ifBlank { it.referenceImageUrl.trim() }.takeIf { p -> p.isNotEmpty() }
        }
        val allArtifacts = (portraitPaths + scenePaths).distinct()
        if (generatedCharsCount + generatedScenesCount < pendingImageCalls) {
            return AgentToolExecutionResult(
                ok = false,
                summary = "角色与场景生图未完成：成功 ${generatedCharsCount + generatedScenesCount}/$pendingImageCalls 张",
                payloadJson = buildJsonObject {
                    put("project_id", projectId)
                    put("generated_characters", generatedCharsCount)
                    put("generated_scenes", generatedScenesCount)
                    put("failed_character_ids", JsonArray(refreshedCharacters.filter { it.referenceImageUrl.isBlank() }.map { JsonPrimitive(it.id) }))
                    put("failed_scene_ids", JsonArray(refreshedScenes.filter { it.referenceImageUrl.isBlank() && it.localImagePath.isBlank() }.map { JsonPrimitive(it.id) }))
                }.toString(),
                artifactPaths = allArtifacts
            )
        }

        val version = withContext(Dispatchers.IO) { portraitVersion(projectId, refreshedCharacters, refreshedScenes) }
        val hasPortraitGrant = pendingImageCalls == 0 && !singleCharacter && appearanceFeedback.isEmpty() &&
            context.approvedPortraitProjectId == projectId && context.approvedPortraitVersion == version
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
                    put("portrait_version", version)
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
            approvalRequest = approval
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

        if (revisionFeedback.isEmpty() && repository.observeEpisodeShots(episode.id).first().isNotEmpty()) {
            val existing = review(episode)
            if (context.approvedStoryboards[episode.id] == existing.version()) {
                return AgentToolExecutionResult(true, "复用已审分镜，不重复改编", buildJsonObject {
                    put("episode_id", episode.id)
                    put("shot_count", existing.shots.size)
                }.toString())
            }
            return handleCheckAndRepairFidelity(args, context)
        }
        context.onStatusUpdate("正在忠实改编第 ${episode.episodeNumber} 章《${episode.title}》分镜脚本...")

        val sourceText = episode.sourceNovelText.trim().ifBlank { episode.synopsis.trim() }
        val callScope = operationScope(
            episode.projectId,
            episode.id,
            targetShots.toString(),
            revisionFeedback,
            sourceText
        )
        return runBudgeted(
            projectId = episode.projectId,
            targetScopeId = callScope,
            toolName = TOOL_ADAPT_CHAPTER_STORYBOARD,
            scopeLabel = "第 ${episode.episodeNumber} 章编剧改编（目标 $targetShots 镜）",
            estimatedCostCny = 0.0, // 按实际发出的各分块请求审批，离线改编不产生费用。
            context = context,
            chapterNumber = episode.episodeNumber
        ) {
            val shots = repository.adaptImportedChapterFaithfully(
                episode.id, targetShots, revisionFeedback
            ).getOrThrow()
            check(shots.isNotEmpty()) { "改编未生成分镜" }
            val fallback = repository.getLastChapterAdaptationFallback(episode.id)
            val adapted = currentEpisode(episode.projectId, episode.id)
            val checked = repairFidelity(adapted, context)
            if (fallback == null) checked else checked.copy(
                summary = "$fallback；${checked.summary}",
                payloadJson = buildJsonObject {
                    json.parseToJsonElement(checked.payloadJson).jsonObject.forEach { (key, value) -> put(key, value) }
                    put("adaptation_fallback", fallback)
                }.toString()
            )
        }
    }

    private suspend fun review(episode: Episode): StoryboardReview {
        val ratio = checkNotNull(repository.observeProject(episode.projectId).first()).aspectRatio
        val current = currentEpisode(episode.projectId, episode.id)
        return storyboardReview(current, ratio, repository.observeEpisodeShots(episode.id).first())
    }

    private suspend fun reviewGate(
        episode: Episode, context: ToolExecutionContext, shots: List<StoryboardShot>,
        verified: AgentToolExecutionResult? = null
    ): AgentToolExecutionResult? {
        if (shots.isEmpty()) return errorResult("尚无分镜，请先改编章节")
        val current = review(episode)
        if (current != storyboardReview(episode, current.ratio, shots)) return errorResult("分镜或原文已变化，请重新核验")
        if (current.source.isNotBlank()) {
            val missing = repository.analyzeEpisodeNovelFidelity(episode.id).getOrThrow().missingDialogues
            if (missing.isNotEmpty()) return errorResult("严格忠实模式：仍有 ${missing.size} 处原著对白未解决，请先核验修复，暂停渲染")
        }
        if (!context.approvalPolicy.pauseAfterChapterStoryboard ||
            context.approvedStoryboards[episode.id] == current.version()) return null
        val request = AgentApprovalRequest(
            id = "appr_storyboard_${UUID.randomUUID()}", kind = ApprovalKind.STORYBOARD_REVIEW,
            title = "请审阅第 ${episode.episodeNumber} 章分镜脚本",
            description = "《${episode.title}》共 ${shots.size} 个 ${current.ratio} 分镜，确认仅适用于此稿。",
            storyboard = current,
            metadataJson = buildJsonObject {
                put("episode_id", episode.id)
                put("project_id", episode.projectId)
                put("shot_count", shots.size)
                put("version", current.version())
            }.toString()
        )
        return (verified ?: AgentToolExecutionResult(true, request.title, request.metadataJson))
            .copy(approvalRequest = request)
    }

    private suspend fun handleCheckAndRepairFidelity(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")

        context.onStatusUpdate("正在核验第 ${episode.episodeNumber} 章原著忠实度...")
        return runBudgeted(
            episode.projectId, episode.id, TOOL_CHECK_AND_REPAIR_FIDELITY,
            "原著对白修复", 0.0, context, episode.episodeNumber
        ) { repairFidelity(episode, context) }
    }

    private suspend fun repairFidelity(episode: Episode, context: ToolExecutionContext): AgentToolExecutionResult {
        val before = repository.analyzeEpisodeNovelFidelity(episode.id).getOrThrow()

        var boundCharacters = 0
        if (before.missingCharacterIds.isNotEmpty()) {
            boundCharacters = repository.autoBindMissingCharactersFromFidelity(episode.id).getOrThrow()
        }

        var repairedDialogues = 0
        var repairFailure: String? = null
        if (before.missingDialogues.isNotEmpty()) {
            context.onStatusUpdate("检测到 ${before.missingDialogues.size} 处原著对白遗漏，正在自动修复...")
            repairedDialogues = repository.repairEpisodeFidelityDialogues(episode.id).getOrElse { error ->
                if (error is CancellationException) throw error
                repairFailure = error.message ?: "对白修复失败"
                0
            }
        }

        val finalShots = repository.observeEpisodeShots(episode.id).first()
        val after = repository.analyzeEpisodeNovelFidelity(episode.id).getOrThrow()
        val payload = buildJsonObject {
            put("episode_id", episode.id)
            put("chapter_number", episode.episodeNumber)
            put("project_id", episode.projectId)
            put("shot_count", finalShots.size)
            put("unresolved_dialogues", buildJsonArray {
                after.dialogueChecks.filter { it.status != DialogueStatus.MATCHED }.take(30).forEach { line ->
                    add(buildJsonObject {
                        put("text", line.text)
                        put("start", line.start)
                        put("end_exclusive", line.endExclusive)
                        put("status", line.status.name)
                    })
                }
            })
            put("before_overall_fidelity_percent", before.overallFidelityPercent)
            put("after_overall_fidelity_percent", after.overallFidelityPercent)
            put("dialogue_coverage_percent", after.dialogueCoveragePercent)
            put("narration_coverage_percent", after.narrationCoveragePercent)
            put("auto_bound_character_shots", boundCharacters)
            put("repaired_dialogue_patches", repairedDialogues)
            put("remaining_missing_dialogues", after.missingDialogues.size)
            repairFailure?.let { put("repair_error", it) }
            put("requires_manual_review", repairFailure != null || after.missingDialogues.isNotEmpty())
            put("remaining_missing_characters", after.missingCharacterNames.size)
        }
        val result = AgentToolExecutionResult(
            ok = repairFailure == null && after.missingDialogues.isEmpty(),
            summary = "第 ${episode.episodeNumber} 章原著忠实度：${before.overallFidelityPercent}% → ${after.overallFidelityPercent}%（补绑角色 $boundCharacters 处，修复对白 $repairedDialogues 处）" +
                repairFailure?.let { "；$it" }.orEmpty() +
                if (after.missingDialogues.isEmpty()) "" else "；仍有 ${after.missingDialogues.size} 处对白待复核，已暂停渲染",
            payloadJson = payload.toString()
        )
        if (!result.ok) return result
        return reviewGate(episode, context, finalShots, result) ?: result
    }

    private suspend fun handleGenerateChapterKeyframes(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")

        val shots = repository.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        reviewGate(episode, context, shots)?.let { return it }

        val pendingShots = shots.filter { !hasMedia(it.keyframeLocalPath) && !repository.isShotLocked(it.id) && !it.hasActiveVideoWork() }
        val pendingShotsCount = pendingShots.size
        val image = repository.resolveImageConfigForProject(episode.projectId)
        val estimatedCost = roundToCents(pendingShotsCount * repository.estimateImageCallCostCny(image))
        val (scope, plan) = mediaPlan(episode.projectId, pendingShots, image = image, approval = context)
        return runBudgeted(
            projectId = episode.projectId,
            targetScopeId = operationScope(episode.id, scope),
            toolName = TOOL_GENERATE_CHAPTER_KEYFRAMES,
            scopeLabel = "第 ${episode.episodeNumber} 章分镜关键首帧（$pendingShotsCount 镜）",
            estimatedCostCny = estimatedCost,
            context = context,
            chapterNumber = episode.episodeNumber
        ) {
            withContext(plan) { generateShotAssets(episode, shots, context, audio = false) }
        }
    }

    private fun hasMedia(path: String): Boolean = path.isNotBlank() && File(path).let { it.isFile && it.canRead() && it.length() > 0L }

    private suspend fun generateShotAssets(
        episode: Episode, shots: List<StoryboardShot>, context: ToolExecutionContext, audio: Boolean
    ): AgentToolExecutionResult {
        fun pathOf(shot: StoryboardShot) = if (audio) shot.localAudioPath else shot.keyframeLocalPath
        val approved = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[MediaGenerationPlan]).shots.toSet()
        val label = if (audio) "配音" else "分镜首帧"
        val paths = mutableListOf<String>()
        val failures = linkedMapOf<String, String>()
        for ((index, shot) in shots.withIndex()) {
            val path = pathOf(shot)
            when {
                hasMedia(path) -> paths += path
                repository.isShotLocked(shot.id) -> failures[shot.id] = "分镜已锁定"
                shot !in approved -> failures[shot.id] = "分镜已有任务或不在本次生成计划内"
                else -> {
                    context.onStatusUpdate("正在生成第 ${episode.episodeNumber} 章$label (${index + 1}/${shots.size})...")
                    try {
                        val result = if (audio) repository.generateShotAudioImpl(shot.id, shot)
                            else repository.generateShotKeyframeImpl(shot.id, shot)
                        val generated = pathOf(result.getOrThrow())
                        if (hasMedia(generated)) paths += generated else failures[shot.id] = "未生成有效文件"
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (stop: BudgetExceededException) {
                        throw stop
                    } catch (err: Exception) {
                        failures[shot.id] = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
                    }
                }
            }
        }
        return AgentToolExecutionResult(
            ok = failures.isEmpty(),
            summary = "第 ${episode.episodeNumber} 章${label}就绪 ${paths.size}/${shots.size} 镜，失败 ${failures.size} 镜",
            payloadJson = buildJsonObject {
                put("episode_id", episode.id)
                put("chapter_number", episode.episodeNumber)
                put(if (audio) "speakable_shots" else "total_shots", shots.size)
                put(if (audio) "generated_audio_count" else "keyframes_ready", paths.size)
                put("failed_count", failures.size)
                put("failed_shot_ids", JsonArray(failures.keys.map { JsonPrimitive(it) }))
                put("failures", JsonObject(failures.mapValues { JsonPrimitive(it.value) }))
            }.toString(),
            artifactPaths = paths.distinct()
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

        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank() || projectId != context.projectId || !context.isCurrentProject()) {
            return errorResult("视觉审核仅允许使用当前项目的图片")
        }
        suspend fun authorizedPath(): String? {
            val assets = repository.observeCharacters(projectId).first().map { it.referenceImageUrl } +
                repository.observeScenes(projectId).first().flatMap { listOf(it.localImagePath, it.referenceImageUrl) } +
                repository.observeProjectShots(projectId).first().flatMap { listOf(it.keyframeLocalPath, it.firstFrameUrl, it.lastFrameUrl) }
            return withContext(Dispatchers.IO) { authorizedVisionPath(imagePath, assets) }
        }
        val authorized = authorizedPath() ?: return errorResult("图片不属于当前项目或已失效")
        val profile = visionPair.first
        val estimate = estimateModelRequestCny(expectedDesc.length)
        return runBudgeted(
            projectId, operationScope(projectId, imagePath, expectedDesc, profile.baseUrl, profile.modelName),
            TOOL_INSPECT_VISUAL_CONSISTENCY, "视觉质检", estimate, context
        ) {
            context.onStatusUpdate("正在调用视觉质检模型审核画面一致性...")
            check(context.isCurrentProject() && authorizedPath() == authorized) { "待检图片已变化，请重新选择" }
            val result = repository.withModelCallBudget(
                projectId, estimate, "VISION", profile.modelName,
                accepted = { response -> response.rawResponse.isNotEmpty() }
            ) { agentClient.inspectImage(profile, visionPair.second, authorized, expectedDesc) }
            visualInspectionResult(result, imagePath)
        }
    }

    private fun visualInspectionResult(result: VisionInspectionResult, imagePath: String): AgentToolExecutionResult {
        if (result.reviewError) return errorResult(result.summary)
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

        val planned = repository.observeEpisodeShots(episode.id).first()
        reviewGate(episode, context, planned)?.let { return it }
        val (scope, plan) = mediaPlan(episode.projectId, planned, video = true, approval = context)
        // This tool only renders video. A resumed download incurs no new image, speech or video charge.
        val pending = planned.filterNot { hasReadyVideo(it) || repository.isShotLocked(it.id) }
        val estimatedCost = roundToCents(pending.filterNot { it.hasPendingRemoteTask() }.sumOf { shot ->
            val providerId = plan.routing?.videoProviderId?.trim().orEmpty().ifBlank { shot.providerId }
            val provider = plan.videos?.singleOrNull()?.providerType
                ?: plan.videos?.firstOrNull { it.providerType.id == providerId.trim() }?.providerType
                ?: VideoProviderType.LOCAL_DEMO
            repository.estimateVideoShotCostCny(provider, shot.durationSeconds)
        })

        return runBudgeted(
            projectId = episode.projectId,
            targetScopeId = operationScope(episode.id, enableTailChaining.toString(), scope),
            toolName = TOOL_GENERATE_CHAPTER_VIDEOS,
            scopeLabel = "第 ${episode.episodeNumber} 章视频镜头渲染",
            estimatedCostCny = estimatedCost,
            context = context,
            chapterNumber = episode.episodeNumber
        ) {
            context.onStatusUpdate("正在渲染第 ${episode.episodeNumber} 章视频镜头（共 ${pending.size} 个待渲染镜头）...")
            val (_, failed) = withContext(plan) { repository.generateAllShotsInEpisode(episode.id, enableTailChaining) }
            val shots = repository.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
            val failures = linkedMapOf<String, String>()
            val videoPaths = shots.mapNotNull { shot ->
                val file = repository.resolveShotVideoFile(shot)?.takeIf { hasReadyVideo(shot) }
                if (file == null) failures[shot.id] = shot.errorMessage.ifBlank {
                    if (repository.isShotLocked(shot.id)) "分镜已锁定" else "未生成有效视频"
                }
                file?.absolutePath
            }
            val failedCount = maxOf(failed, failures.size)
            AgentToolExecutionResult(
                ok = shots.isNotEmpty() && failedCount == 0,
                summary = "第 ${episode.episodeNumber} 章视频就绪 ${videoPaths.size}/${shots.size} 镜，失败 $failedCount 镜",
                payloadJson = buildJsonObject {
                    put("episode_id", episode.id)
                    put("chapter_number", episode.episodeNumber)
                    put("newly_succeeded", pending.count { original -> shots.any { it.id == original.id && it.id !in failures } })
                    put("failed_count", failedCount)
                    put("failed_shot_ids", JsonArray(failures.keys.map { JsonPrimitive(it) }))
                    put("failures", JsonObject(failures.mapValues { JsonPrimitive(it.value) }))
                    put("completed_shots", videoPaths.size)
                    put("total_shots", shots.size)
                }.toString(),
                artifactPaths = videoPaths
            )
        }
    }

    private suspend fun handleGenerateChapterVoiceover(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")

        val shots = repository.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        reviewGate(episode, context, shots)?.let { return it }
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
            !hasMedia(shot.localAudioPath) && !repository.isShotLocked(shot.id) && !shot.hasActiveVideoWork()
        }
        if (pendingSpeakable.isEmpty()) {
            // Report cached files and blocked shots without resolving credentials or approving new work.
            return withContext(MediaGenerationPlan(verifyInputs = {})) {
                generateShotAssets(episode, speakableShots, context, audio = true)
            }
        }
        val tts = repository.resolveTtsConfigForProject(episode.projectId)
        val (scope, plan) = mediaPlan(episode.projectId, pendingSpeakable, voice = tts, approval = context)
        val speechCost = pendingSpeakable.sumOf { repository.estimateShotSpeechCostCny(it, tts) }
        val estimatedCost = kotlin.math.ceil(speechCost * 100.0 - 1e-9).coerceAtLeast(0.0) / 100.0

        return runBudgeted(
            projectId = episode.projectId,
            targetScopeId = operationScope(episode.id, scope),
            toolName = TOOL_GENERATE_CHAPTER_VOICEOVER,
            scopeLabel = "第 ${episode.episodeNumber} 章角色配音与旁白合成（${pendingSpeakable.size} 镜）",
            estimatedCostCny = estimatedCost,
            context = context,
            chapterNumber = episode.episodeNumber
        ) {
            withContext(plan) { generateShotAssets(episode, speakableShots, context, audio = true) }
        }
    }

    private suspend fun handleComposeChapterVideo(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")
        val shots = repository.observeEpisodeShots(episode.id).first()
        reviewGate(episode, context, shots)?.let { return it }
        val missingAudio = AgentQualityInspector.inspectEpisodeQuality(episode, shots).missingAudioShotIds
        if (missingAudio.isNotEmpty()) return errorResult("缺少有效配音：${missingAudio.joinToString()}，请先修复")
        val burnSubtitles = args.bool("burn_subtitles") ?: true

        context.onStatusUpdate("正在合成第 ${episode.episodeNumber} 章完整电影 MP4...")
        val outputPath = repository.assembleEpisodeVideo(
            episodeId = episode.id,
            exportToGallery = false,
            requireVoiceover = true,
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

        val requestedIds = args.strList("episode_ids")
        val projectShots = repository.observeProjectShots(projectId).first()
        val exportedEpisodes = currentAgentExports(projectId, repository.observeEpisodes(projectId).first(), projectShots)

        val targetIds = if (requestedIds.isNotEmpty()) {
            val availableIds = exportedEpisodes.map { it.id }.toSet()
            if (requestedIds.any { it !in availableIds }) return errorResult("指定章节不存在或尚未合成成片")
            requestedIds
        } else {
            exportedEpisodes
                .sortedBy { it.episodeNumber }
                .map { it.id }
        }
        if (targetIds.isEmpty()) {
            return errorResult("当前项目尚无已合成的章节成片可供合并")
        }

        val selected = targetIds.toSet()
        val byEpisode = projectShots.groupBy { it.episodeId }
        for (episode in exportedEpisodes.filter { it.id in selected }) {
            val shots = byEpisode[episode.id].orEmpty()
            reviewGate(episode, context, shots)?.let { return it }
            val missing = AgentQualityInspector.inspectEpisodeQuality(episode, shots).missingAudioShotIds
            if (missing.isNotEmpty()) return errorResult("第 ${episode.episodeNumber} 章缺少有效配音：${missing.joinToString()}，请先修复并重新合成")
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

    // The core round-trips this opaque scope in the approval's episode_id field.
    private fun operationScope(vararg parts: String): String = UUID.nameUUIDFromBytes(
        JsonArray(parts.map { JsonPrimitive(it) }).toString().toByteArray(Charsets.UTF_8)
    ).toString()

    private fun hasReadyVideo(shot: StoryboardShot): Boolean = shot.status == ShotStatus.COMPLETED &&
        repository.resolveShotVideoFile(shot)?.let { it.isFile && it.canRead() && it.length() >= AutoEpisodeDirector.MIN_VALID_VIDEO_BYTES } == true

    private suspend fun mediaPlan(
        projectId: String, shots: List<StoryboardShot>, image: ImageModelConfig? = null,
        voice: TtsModelConfig? = null, video: Boolean = false, portraits: Boolean = false,
        approval: ToolExecutionContext? = null,
        verifyAssets: suspend () -> Unit = {}
    ): Pair<String, MediaGenerationPlan> = withContext(Dispatchers.IO) {
        require(shots.all { it.projectId == projectId }) { "分镜不属于当前项目" }
        val routing = repository.projectModelRoutingStore.getRouting(projectId)
        val videos = if (video) repository.configStore.getVideoConfigs() else null
        val episodeIds = shots.mapTo(hashSetOf()) { it.episodeId }
        val shotIds = shots.mapTo(hashSetOf()) { it.id }
        suspend fun inputs(): String {
            check(!repository.isProjectTrashed(projectId)) { "项目已移入回收站，已取消生成" }
            val project = checkNotNull(repository.observeProject(projectId).first()) { "项目已删除" }
            // Each selected asset is checked separately so earlier outputs do not invalidate the batch.
            if (portraits) return operationScope(json.encodeToString(project),
                json.encodeToString(repository.getProjectGlossary(projectId)),
                json.encodeToString(repository.getProjectStyleControls(projectId)))
            val characters = repository.observeCharacters(projectId).first().sortedBy { it.id }
            val characterIds = characters.mapTo(hashSetOf()) { it.id }
            val episodes = episodeIds.map { currentEpisode(projectId, it) }
            if (approval != null && approval.approvalPolicy.pauseAfterChapterStoryboard) {
                for (episode in episodes) {
                    val current = storyboardReview(episode, project.aspectRatio, repository.observeEpisodeShots(episode.id).first())
                    check(approval.approvedStoryboards[episode.id] == current.version()) { "已审分镜发生变化，请重新审批" }
                }
            }
            val shared = operationScope(json.encodeToString(project), json.encodeToString(characters),
                json.encodeToString(episodes.associate { it.id to it.episodeNumber }.toSortedMap().toMap()),
                json.encodeToString(repository.getProjectGlossary(projectId)),
                json.encodeToString(repository.getLockedShotIds().filter { it in shotIds }.sorted()))
            if (voice != null) {
                val speeds = repository.getCharacterVoiceSpeedMap().filterKeys { it in characterIds }.toSortedMap().toMap()
                return operationScope(shared, json.encodeToString(speeds))
            }
            return operationScope(shared, json.encodeToString(repository.observeScenes(projectId).first().sortedBy { it.id }),
                json.encodeToString(repository.getProjectStyleControls(projectId)),
                json.encodeToString(repository.getTurnaroundCharacterIds(projectId).sorted()),
                json.encodeToString(repository.characterVariantStores().flatMap { it.variantsForMutation(projectId) }),
                repository.continuityCandidateDirs().flatMap { ContinuityStateStore.shared(it).entriesForArchive(projectId) }
                    .map { it.copy(id = "", updatedAtMs = 0L) }.toString())
        }
        val original = inputs()
        val scope = operationScope(projectId, json.encodeToString(shots), original, routing.toString(),
            json.encodeToString(image?.copy(apiKey = "")), json.encodeToString(voice?.copy(apiKey = "")),
            json.encodeToString(videos?.map { it.copy(apiKey = "", secondaryKey = "") }),
            videos?.map { it.isReadyForRemote() }.toString())
        scope to MediaGenerationPlan(shots, image, voice, videos, routing) {
            withContext(Dispatchers.IO) {
                verifyAssets()
                check(repository.projectModelRoutingStore.getRouting(projectId) == routing &&
                    (image == null || repository.resolveImageConfigForProject(projectId) == image) &&
                    (voice == null || repository.resolveTtsConfigForProject(projectId) == voice) &&
                    (videos == null || repository.configStore.getVideoConfigs() == videos) && inputs() == original) {
                    "生成输入、锁定状态或模型路由已变化，请重新核价"
                }
            }
        }
    }

    private suspend fun handleRegenerateShotMedia(
        args: JsonObject, context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val tools = skillAndCheckTools ?: return errorResult("单镜重绘执行器未配置")
        val projectId = resolveProjectId(args, context)
        val shotId = args.str("shot_id").trim()
        val mediaType = args.str("media_type").trim().lowercase(Locale.ROOT)
        val prompt = args.str("prompt_override").trim()
        val force = args.bool("force_new_submit") ?: true
        if (projectId.isBlank() || shotId.isBlank()) return errorResult("单镜重绘需要 project_id 和 shot_id")
        if (mediaType != NovelAgentSkillAndCheckTools.MEDIA_TYPE_IMAGE &&
            mediaType != NovelAgentSkillAndCheckTools.MEDIA_TYPE_VIDEO &&
            mediaType != NovelAgentSkillAndCheckTools.MEDIA_TYPE_VOICEOVER
        ) return errorResult("不支持的 media_type：$mediaType")
        val shot = repository.dao.getShot(shotId)?.takeIf { it.projectId == projectId }?.toDomain()
            ?: return errorResult("未找到指定分镜：$shotId")
        val episode = currentEpisode(projectId, shot.episodeId)
        if (prompt.isNotEmpty() && context.approvalPolicy.pauseAfterChapterStoryboard) {
            return errorResult("分镜审批已开启，请先修订分镜并重新审批，不能在渲染时替换提示词")
        }
        reviewGate(episode, context, repository.observeEpisodeShots(episode.id).first())?.let { return it }
        if (repository.isShotLocked(shotId)) return errorResult("分镜已锁定：$shotId")
        val video = mediaType == NovelAgentSkillAndCheckTools.MEDIA_TYPE_VIDEO
        val resumeOnly = video && !force && prompt.isEmpty() && shot.hasPendingRemoteTask()
        if (!resumeOnly && shot.hasActiveVideoWork()) return errorResult("分镜已有云端任务，请先续接原任务")
        val voice = mediaType == NovelAgentSkillAndCheckTools.MEDIA_TYPE_VOICEOVER
        if (voice && (prompt.isNotEmpty() || (shot.dialogue.isBlank() && shot.narration.isBlank()))) {
            return errorResult("配音需有台词或旁白且不接受画面提示词")
        }
        val image = if (video || voice) null else repository.resolveImageConfigForProject(projectId)
        val tts = if (voice) repository.resolveTtsConfigForProject(projectId) else null
        val (scope, plan) = mediaPlan(projectId, listOf(shot), image = image, video = video, voice = tts, approval = context)
        val estimate = if (tts != null) {
            kotlin.math.ceil(repository.estimateShotSpeechCostCny(shot, tts) * 100.0 - 1e-9).coerceAtLeast(0.0) / 100.0
        } else if (image != null) {
            repository.estimateImageCallCostCny(image)
        } else if (resumeOnly || (!force && prompt.isEmpty() && hasReadyVideo(shot))) {
            0.0
        } else {
            val providerId = plan.routing?.videoProviderId?.trim().orEmpty().ifBlank { shot.providerId }
            val provider = repository.configStore.getProviderConfig(providerId).providerType
            repository.estimateVideoShotCostCny(provider, shot.durationSeconds)
        }
        val toolName = NovelAgentSkillAndCheckTools.TOOL_REGENERATE_SHOT_MEDIA
        return runBudgeted(
            projectId = projectId,
            targetScopeId = operationScope(scope, mediaType, prompt, force.toString()),
            toolName = toolName,
            scopeLabel = "分镜 $shotId 定点重绘（$mediaType）",
            estimatedCostCny = estimate,
            context = context
        ) {
            withContext(plan) { tools.executeTool(toolName, args, projectId).toAgentToolExecutionResult() }
        }
    }

    internal suspend fun runBudgeted(
        projectId: String,
        targetScopeId: String,
        toolName: String,
        scopeLabel: String,
        estimatedCostCny: Double,
        context: ToolExecutionContext,
        chapterNumber: Int? = null,
        operation: suspend () -> AgentToolExecutionResult
    ): AgentToolExecutionResult = modelSlotStore.mediaOperationMutex.withLock {
        require(estimatedCostCny.isFinite() && estimatedCostCny >= 0) { "预计费用无效" }
        val realSpent = maxOf(context.spentCny, repository.projectBudgetUsageCny(projectId))
        require(realSpent.isFinite()) { "已用费用无效" }
        val needsApproval = shouldTriggerBudgetGate(context.approvalPolicy, realSpent, estimatedCostCny)
        val approved = needsApproval && context.consumeBudgetApproval(targetScopeId, toolName, estimatedCostCny)
        if (needsApproval && !approved) return@withLock budgetPause(
                projectId, targetScopeId, toolName, scopeLabel, estimatedCostCny, realSpent,
                context.approvalPolicy.sanitized().budgetCapCny, chapterNumber
            )
        val perRequestApproval = toolName in setOf(TOOL_BUILD_STORY_BIBLE,
            TOOL_ADAPT_CHAPTER_STORYBOARD, TOOL_CHECK_AND_REPAIR_FIDELITY)
        val projectCap = context.approvalPolicy.sanitized().budgetCapCny.takeIf {
            context.approvalPolicy.pauseOnBudgetLimit && !approved && !perRequestApproval
        }
        val operationCosts = OperationCosts(
            maxCostCny = if (approved) estimatedCostCny else projectCap?.let { (it - realSpent).coerceAtLeast(0.0) },
            projectCapCny = projectCap
        )
        var paused: AgentToolExecutionResult? = null
        val requestBudget = ScriptRequestBudget(repository.appContext?.cacheDir) { amount, model, body, send ->
            val scope = operationScope(targetScopeId, model, body)
            repository.withModelCallBudget(
                projectId = projectId,
                estimate = amount,
                stage = "SCRIPT",
                modelName = model,
                accepted = { response -> response.isSuccessful },
                // Run inside the ledger lock. Parallel chunks must see one another's reservations.
                beforeReserve = {
                    if (paused != null) throw BudgetExceededException("$scopeLabel 等待预算审批")
                    val spent = maxOf(realSpent + repository.batchCostCny(operationCosts.id),
                        repository.projectBudgetUsageCny(projectId))
                    if (shouldTriggerBudgetGate(context.approvalPolicy, spent, amount) &&
                        !context.consumeBudgetApproval(scope, toolName, amount)) {
                        paused = budgetPause(projectId, scope, toolName, scopeLabel, amount, spent,
                            context.approvalPolicy.sanitized().budgetCapCny, chapterNumber)
                        throw BudgetExceededException("$scopeLabel 等待预算审批")
                    }
                },
                request = send
            )
        }
        var interrupted: Throwable? = null
        val completed = try {
            withContext(operationCosts + requestBudget) { operation() }
        } catch (ce: CancellationException) {
            interrupted = ce
            throw ce
        } catch (err: Exception) {
            if (paused == null && (err is BudgetExceededException || operationCosts.amountCny() == 0.0)) {
                interrupted = err
                throw err
            }
            errorResult(err.message.orEmpty().ifBlank { "执行 $toolName 失败" })
        } finally {
            // Children have joined. Only committed ledger rows are reflected in OperationCosts.
            val paid = operationCosts.amountCny()
            if (paid > 0.0) withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    context.onOperationSettled(operationCosts.id, paid)
                } catch (failure: Exception) {
                    interrupted?.addSuppressed(failure) ?: throw failure
                }
            }
        }
        val result = paused ?: completed
        val delta = operationCosts.amountCny()
        val payload = json.parseToJsonElement(result.payloadJson).jsonObject
        result.copy(
            operationId = operationCosts.id,
            costDeltaCny = delta,
            payloadJson = JsonObject(payload + ("cost_delta_cny" to JsonPrimitive(delta))).toString()
        )
    }

    private fun budgetPause(
        projectId: String, targetScopeId: String, toolName: String, scopeLabel: String,
        estimatedCostCny: Double, realSpent: Double, cap: Double, chapterNumber: Int?
    ): AgentToolExecutionResult {
        val approval = AgentApprovalRequest(
            id = "appr_budget_${UUID.randomUUID().toString().take(8)}",
            kind = ApprovalKind.BUDGET_LIMIT,
            title = if (cap > 0.0) "预计费用超过项目审批阈值" else "本次付费需要审批",
            description = if (cap <= 0.0) {
                String.format(Locale.ROOT, "%s预计费用 ¥%.2f。当前设置为每次付费前审批。", scopeLabel, estimatedCostCny)
            } else String.format(
                Locale.ROOT,
                "%s预计费用 ¥%.2f，加上当前计入审批的 ¥%.2f 将超过项目累计审批阈值 ¥%.2f。",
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
            summary = String.format(Locale.ROOT, "%s预计耗费 ¥%.2f，已暂停等待预算审批", scopeLabel, estimatedCostCny),
            payloadJson = payload.toString(),
            approvalRequest = approval
        )
    }

    private suspend fun createCinemaProject(title: String, visualStyle: String, providerId: String) =
        repository.createProject(
            title = title,
            genre = DramaGenre.NOVEL_GENERAL,
            logline = "《$title》原著忠实长篇影视化改编（16:9 电影级真人写实）",
            visualStyle = visualStyle,
            providerId = providerId
        ).also { created ->
            repository.updateProjectProductionSettings(
                projectId = created.id,
                aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
                narratorVoiceId = created.narratorVoiceId,
                storyBibleNotes = created.storyBibleNotes
            )
        }

    private fun resolveProjectId(args: JsonObject, context: ToolExecutionContext): String =
        args.str("project_id").trim().ifBlank { context.projectId.trim() }

    private suspend fun currentEpisode(projectId: String, id: String): Episode =
        checkNotNull(repository.dao.getEpisode(id)?.takeIf { it.projectId == projectId }) { "分镜所属章节已变化" }.toDomain()

    private suspend fun resolveEpisode(args: JsonObject, context: ToolExecutionContext): Episode? {
        val explicitId = args.str("episode_id").trim()
        val chapterNum = args.int("chapter_number")
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank() || (explicitId.isEmpty() && chapterNum == null)) return null
        if (chapterNum != null && chapterNum < 1) return null
        val id = explicitId.ifEmpty {
            repository.dao.episodeIdsAtNumber(projectId, requireNotNull(chapterNum)).singleOrNull() ?: return null
        }
        return repository.dao.getEpisode(id)?.takeIf { episode ->
            episode.projectId == projectId && (chapterNum == null || episode.episodeNumber == chapterNum)
        }?.toDomain()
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

    private fun roundToCents(amount: Double): Double = round(amount * 100.0) / 100.0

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

        internal const val DEFAULT_CINEMA_VISUAL_STYLE =
            "电影级真人写实质感，35mm 自然光影，16:9 长篇小说忠实影视化构图"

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
            return (realSpentCny.coerceAtLeast(0.0) + estimatedCostCny) > cap + 1e-9
        }

        internal val DEFAULT_TOOL_SPECS: List<AgentToolSpec> = listOf(
            AgentToolSpec(
                name = TOOL_GET_PROJECT_STATUS,
                displayTitle = "查询项目进度",
                description = "读取项目进度和成片路径。进度或导入结果含 next_episode_offset 时，传给本工具的 episode_offset 续列章节；漫画同理使用 next_comic_offset。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string", "description": "项目 ID，留空则使用当前会话绑定的项目" },
                        "episode_offset": { "type": "integer", "minimum": 0 },
                        "comic_offset": { "type": "integer", "minimum": 0 }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_IMPORT_NOVEL_TEXT,
                displayTitle = "导入小说正文",
                description = "将完整小说文本按原著章节无损解析并导入项目（若无项目则自动创建 16:9 真人电影级项目），绝不截断章节。会话附件始终优先，请省略 novel_text 直接导入。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string", "description": "已有项目 ID，留空则新建项目" },
                        "title": { "type": "string", "description": "小说书名或项目标题" },
                        "novel_text": { "type": "string", "description": "完整原著小说正文（若会话已附带大文件可留空自动读取）" },
                        "visual_style": { "type": "string", "description": "视觉画风，新建项目默认 16:9 电影级真人写实质感" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_READ_CHAPTER_SOURCE,
                displayTitle = "读取章节原文",
                description = "读取指定章节原文与分镜数量。长章每轮只读一段；has_more 为 true 时用 next_offset 续读同一章，直到读完。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string" },
                        "episode_id": { "type": "string" },
                        "chapter_number": { "type": "integer", "description": "章节号（从 1 开始）" },
                        "offset": { "type": "integer", "minimum": 0, "description": "首段省略，后续原样传入上次返回的 next_offset" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_BUILD_STORY_BIBLE,
                displayTitle = "构建故事圣经",
                description = "每次从原著增量采样最多约 12000 字，检查 sample_coverage，未覆盖章节需继续提取。提取主要角色卡与核心场景卡，统一外貌、服装与环境光影锚点。",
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
                description = "将指定章节的原著正文 100% 忠实按项目实际画幅改编为真人电影分镜脚本，保留全部核心情节与原著对白。",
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
                description = "为指定章节尚未生成关键首帧的分镜批量按项目实际画幅绘制电影关键帧。",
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
