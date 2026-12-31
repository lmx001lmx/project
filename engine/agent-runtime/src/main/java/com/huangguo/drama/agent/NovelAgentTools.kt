package com.huangguo.drama.agent

import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.readShotImageSettings
import com.huangguo.drama.data.resolveShotImageConfig
import com.huangguo.drama.data.MediaGenerationPlan
import com.huangguo.drama.data.characterVariantStores
import com.huangguo.drama.data.continuityCandidateDirs
import com.huangguo.drama.data.ContinuityStateStore
import com.huangguo.drama.data.generateCharacterPortraitImpl
import com.huangguo.drama.data.generateSceneConceptArtImpl
import com.huangguo.drama.data.generateShotKeyframeImpl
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
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.ImageFailureThresholdExceeded
import com.huangguo.drama.data.remote.ImageGenerationFailureGate
import com.huangguo.drama.data.repairEpisodeFidelityDialogues
import com.huangguo.drama.data.withModelCallBudget
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.ComicAspectRatio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okio.ByteString.Companion.encodeUtf8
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
import kotlinx.serialization.json.put
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okio.HashingSource
import okio.blackholeSink
import okio.buffer
import okio.source
import kotlin.math.round

data class AgentToolExecutionResult(
    val ok: Boolean,
    val summary: String,
    val payloadJson: String,
    val artifactPaths: List<String> = emptyList(),
    val approvalRequest: AgentApprovalRequest? = null,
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
    val approvedStoryboards: Map<String, String> = emptyMap(),
    val attachedNovelFilePath: String? = null,
    val attachedNovelTitle: String? = null,
    val onConsumePortraitApproval: () -> Unit = {},
    val approvedComicScope: String? = null,
    val approvedSkillScope: String? = null,
    val onConsumeSkillApproval: () -> Unit = {},
    val onConsumeComicApproval: () -> Unit = {},
    val onOperationSettled: suspend (String, Double) -> Unit = { _, _ -> },
    val claimComicTarget: (String) -> Boolean = { true },
    val claimComicOperation: (String) -> Boolean = { true },
    val isCurrentProject: () -> Boolean = { true },
    val pageBudgetChars: Int = 32_000,
    val onStatusUpdate: (String) -> Unit = {}
) {
    private val comicConsumed = AtomicBoolean()

    fun consumeComicApproval(scope: String): Boolean {
        if (scope != approvedComicScope || !comicConsumed.compareAndSet(false, true)) return false
        onConsumeComicApproval()
        return true
    }
}

fun JsonObject.str(key: String): String {
    val value = this[key] ?: return ""
    if (value is JsonNull) return ""
    require(value is JsonPrimitive && value.isString) { "$key 必须是字符串" }
    return value.content
}

fun JsonObject.int(key: String): Int? {
    val value = this[key] ?: return null
    if (value is JsonNull) return null
    require(value is JsonPrimitive && !value.isString && value.intOrNull != null) { "$key 必须是整数" }
    return value.intOrNull
}

fun JsonObject.bool(key: String): Boolean? {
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

private data class PortraitImageGenerationResult(
    val character: CharacterAsset? = null,
    val scene: SceneAsset? = null
)

private data class KeyframeImageGenerationResult(
    val shotId: String,
    val imagePath: String? = null,
    val error: String? = null
)

fun portraitVersion(projectId: String, characters: List<CharacterAsset>, scenes: List<SceneAsset>): String {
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

fun selectSceneForConceptArt(projectId: String, scenes: List<SceneAsset>, id: String, name: String): SceneAsset {
    require(id.isNotBlank() || name.isNotBlank()) { "请指定 scene_id 或 scene_name" }
    return requireNotNull(scenes.singleOrNull {
        it.projectId == projectId && (id.isBlank() || it.id == id) &&
            (name.isBlank() || it.name.trim().equals(name, ignoreCase = true))
    }) { "未找到唯一匹配的场景，请核对本项目的 scene_id" }
}

fun authorizedVisionPath(path: String, assets: Collection<String>): String? {
    if (path.isBlank() || assets.none { it.trim() == path }) return null
    if (path.startsWith("https://", true) || path.startsWith("http://", true)) return path
    val file = File(path.removePrefix("file://"))
    if (!file.isAbsolute || !file.isFile || !file.canRead() || file.length() == 0L) return null
    return file.canonicalPath.takeIf { it == file.absolutePath }
}

/** Keep both indexes in one status response below the current tool-turn budget. */
fun <T> JsonObjectBuilder.putChapterIndex(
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

fun chapterSourcePage(episode: Episode, shotCount: Int, offset: Int, budget: Int = 32_000) = buildJsonObject {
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
 * 基于真实 [DramaRepository] 与 4 槽位 [AgentModelSlotStore] 的核心小说漫改工具执行器。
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

    override fun toolSpecs(): List<AgentToolSpec> {
        val base = DEFAULT_TOOL_SPECS + skillAndCheckTools?.toolSpecs().orEmpty()
        if (comicToolExecutor == null) return base
        return base.filterNot { it.name in LEGACY_STORYBOARD_TOOL_NAMES } +
            NovelAgentComicTools.toolSpecs()
    }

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
            val projectId = if (toolName == TOOL_IMPORT_NOVEL_TEXT || toolName == TOOL_BIND_PROJECT) {
                // 导入和显式绑定均校验参数中的目标项目，而不是旧会话绑定。
                args.str("project_id").trim()
            } else {
                resolveProjectId(args, context)
            }
            if (projectId.isNotBlank() && repository.isProjectTrashed(projectId)) {
                return errorResult("项目已移入回收站，请恢复后再继续")
            }
            modelSlotStore.withExecutionConfig(repository.configStore) {
                when (toolName) {
                    TOOL_GET_PROJECT_STATUS -> handleGetProjectStatus(args, context)
                    TOOL_BIND_PROJECT -> handleBindProject(args, context)
                    TOOL_IMPORT_NOVEL_TEXT -> handleImportNovelText(args, context)
                    TOOL_READ_CHAPTER_SOURCE -> handleReadChapterSource(args, context)
                    TOOL_BUILD_STORY_BIBLE -> runBudgeted(
                        resolveProjectId(args, context), resolveProjectId(args, context), toolName,
                        "故事圣经提炼", 0.0, context
                    ) { handleBuildStoryBible(args, context) }
                    TOOL_GENERATE_CHARACTER_PORTRAITS -> handleGenerateCharacterPortraits(args, context)
                    TOOL_GENERATE_SCENE_CONCEPT_ART -> handleGenerateSceneConceptArt(args, context)
                    TOOL_ADAPT_CHAPTER_STORYBOARD -> handleAdaptChapterStoryboard(args, context)
                    TOOL_GENERATE_CHAPTER_KEYFRAMES -> handleGenerateChapterKeyframes(args, context)
                    TOOL_INSPECT_VISUAL_CONSISTENCY -> handleInspectVisualConsistency(args, context)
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
                            pageBudgetChars = context.pageBudgetChars,
                            context = context
                        ).toAgentToolExecutionResult()
                    } else {
                        val unsupportedDelegation = toolName.equals("Task", ignoreCase = true) ||
                            toolName.equals("Agent", ignoreCase = true) ||
                            toolName.equals("delegate_task", ignoreCase = true)
                        val hint = if (unsupportedDelegation) {
                            "本应用不支持子 Agent/Task 派发。请直接调用 $TOOL_BUILD_STORY_BIBLE，并依据 sample_coverage 继续提取。"
                        } else {
                            "本应用没有工具发现功能（包括 ToolSearch/MCP）。请勿重试该工具名；只能选择本轮工具定义中精确列出的工具，或说明当前缺少对应能力。"
                        }
                        AgentToolExecutionResult(
                            ok = false,
                            summary = if (unsupportedDelegation) hint else "未知工具: $toolName。$hint",
                            payloadJson = buildJsonObject {
                                put("error", "unknown_tool:$toolName")
                                put("hint", hint)
                            }.toString()
                        )
                    }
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

    private suspend fun handleBindProject(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = args.str("project_id").trim()
        if (projectId.isBlank()) return errorResult("绑定项目需要非空 project_id")
        if (projectId == NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID) {
            return errorResult("不能绑定历史默认漫画目录，请选择工作台中有效的项目；绑定不会迁移历史漫画")
        }
        val project = repository.observeProject(projectId).first()
            ?: return errorResult("未找到项目: $projectId")
        if (repository.isProjectTrashed(projectId)) return errorResult("项目已移入回收站，请恢复后再绑定")
        if (!context.isCurrentProject()) return errorResult("会话已切换，请在当前会话重新绑定")
        return AgentToolExecutionResult(
            ok = true,
            summary = "已绑定当前会话到项目《${project.title}》（不迁移或重新生成已有漫画）",
            payloadJson = buildJsonObject {
                put("session_id", context.sessionId)
                put("has_active_project", true)
                put("active_project_id", project.id)
                put("previous_project_id", context.projectId.trim())
                put("project_id", project.id)
                put("project_title", project.title)
                put("aspect_ratio", project.aspectRatio)
                put("binding_changed", context.projectId.trim() != project.id)
            }.toString()
        )
    }

    private suspend fun handleGetProjectStatus(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank()) {
            val allProjects = repository.projectsFlow.first().filterNot { repository.isProjectTrashed(it.id) }
            val payload = buildJsonObject {
                put("session_id", context.sessionId)
                put("has_active_project", false)
                put("active_project_id", "")
                put("requested_project_id", args.str("project_id").trim())
                put("resolved_project_id", "")
                put("binding_required", true)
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
        val exports = episodes.filter { it.exportedAt > 0L && it.exportedComicPath.isNotBlank() &&
            AgentQualityInspector.validMedia(it.exportedComicPath) }
        val exportedIds = exports.mapTo(hashSetOf()) { it.id }
        val comicSummaries = comicToolExecutor?.listChapterSummaries(project.id).orEmpty()

        val payload = buildJsonObject {
            // A read may target an explicit project without binding the session. Report both.
            put("session_id", context.sessionId)
            put("has_active_project", context.projectId.isNotBlank())
            put("active_project_id", context.projectId.trim())
            put("requested_project_id", args.str("project_id").trim())
            put("resolved_project_id", project.id)
            put("binding_required", context.projectId.isBlank())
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
                    put("exported_comic_path", ep.exportedComicPath.takeIf { ep.id in exportedIds }.orEmpty())
                }
            }
        }
        val exportedCount = exports.size
        return AgentToolExecutionResult(
            ok = true,
            summary = "项目《${project.title}》共 ${episodes.size} 章（已成片 $exportedCount 章），角色 ${characters.size} 名，场景 ${scenes.size} 个",
            payloadJson = payload.toString(),
        )
    }

    private suspend fun handleImportNovelText(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val requestedTitle = args.str("title").trim().ifBlank { context.attachedNovelTitle.orEmpty() }
        val visualStyle = args.str("visual_style").trim().ifBlank { DEFAULT_COMIC_VISUAL_STYLE }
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
                createComicProject(parsedBook.bookTitle, visualStyle, providerId)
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
            ?: return errorResult("未找到目标章节，请提供有效的 episode_id、chapter_id 或 chapter_number")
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
                                put("role_tier", c.roleTier.name)
                                put("aliases", buildJsonArray { c.aliases.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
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

    private suspend fun handleGenerateSceneConceptArt(
        args: JsonObject, context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        require(projectId.isNotBlank() && projectId == context.projectId.trim()) { "请先打开目标项目" }
        val scene = selectSceneForConceptArt(projectId, repository.observeScenes(projectId).first(),
            args.str("scene_id").trim(), args.str("scene_name").trim())
        fun version(asset: SceneAsset) = portraitVersion(projectId, emptyList(), listOf(asset))
        fun path(asset: SceneAsset): String? {
            val paths = listOf(asset.localImagePath.trim(), asset.referenceImageUrl.trim())
            return paths.firstOrNull { authorizedVisionPath(it, paths) != null }
        }
        suspend fun result(asset: SceneAsset, reused: Boolean) = withContext(Dispatchers.IO) {
            val imagePath = checkNotNull(path(asset)) { "未能读取场景概念图" }
            AgentToolExecutionResult(
                ok = true,
                summary = "${if (reused) "复用" else "生成"}场景概念图：${asset.name}",
                payloadJson = buildJsonObject {
                    put("project_id", projectId)
                    put("scene_id", asset.id)
                    put("scene_name", asset.name)
                    put("scene_version", version(asset))
                    put("image_path", imagePath)
                    put("reused", reused)
                }.toString(),
                artifactPaths = listOf(imagePath)
            )
        }
        if (args.bool("redraw") != true && withContext(Dispatchers.IO) { path(scene) != null }) {
            return result(scene, true)
        }
        val expected = withContext(Dispatchers.IO) { version(scene) }
        if (args.bool("redraw") == true) {
            require(args.str("scene_version") == expected) { "重绘前请先查询当前场景图，核对 scene_version" }
        }
        val image = repository.resolveImageConfigForProject(projectId)
        val (scope, plan) = mediaPlan(projectId, emptyList(), image, portraits = true) {
            val latest = repository.observeScenes(projectId).first().singleOrNull { it.id == scene.id }
            check(latest == scene && version(scene) == expected) { "场景或参考图已变化，请重新查询" }
        }
        return runBudgeted(projectId, operationScope(scope, expected), TOOL_GENERATE_SCENE_CONCEPT_ART,
            "场景概念图", repository.estimateImageCallCostCny(image), context) {
            context.onStatusUpdate("正在生成场景概念图：${scene.name}")
            val updated = withContext(plan) { repository.generateSceneConceptArtImpl(scene.id, scene).getOrThrow() }
            result(updated, false)
        }
    }

    private suspend fun handleGenerateCharacterPortraits(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        if (projectId.isBlank()) return errorResult("缺少 project_id")
        val requestedConcurrency = args.int("max_concurrency")
        if (requestedConcurrency != null && requestedConcurrency < 1) {
            return errorResult("max_concurrency 必须大于等于 1")
        }
        val maxConcurrency = resolveImageGenerationConcurrency(requestedConcurrency)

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
                "角色或场景生成输入已变化，请重新核对生成任务"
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
                generatePortraits(
                    projectId, context, specificCharacter != null, appearanceFeedback,
                    expectedCharacters, expectedScenes, maxConcurrency, image.effectiveMaxConsecutiveFailures()
                )
            }
        }
    }

    private suspend fun generatePortraits(
        projectId: String,
        context: ToolExecutionContext,
        singleCharacter: Boolean,
        appearanceFeedback: String,
        characters: MutableMap<String, CharacterAsset>,
        scenes: MutableMap<String, SceneAsset>,
        maxConcurrency: Int,
        maxConsecutiveFailures: Int
    ): AgentToolExecutionResult {
        val pendingImageCalls = characters.size + scenes.size
        val adjustment = if (singleCharacter) "用户指定调整" else "统一风格调整"
        val semaphore = Semaphore(maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT))
        val failureGate = ImageGenerationFailureGate(maxConsecutiveFailures)
        val started = AtomicInteger()
        val completedSuccesses = AtomicInteger()
        val failedCount = AtomicInteger()
        val fatalFailure = AtomicReference<Throwable?>()
        val outcomes = coroutineScope {
            val tasks = mutableListOf<kotlinx.coroutines.Deferred<PortraitImageGenerationResult>>()
            characters.values.toList().forEach { character ->
                tasks += async {
                    semaphore.withPermit {
                        if (fatalFailure.get() != null || failureGate.isTripped()) {
                            return@withPermit PortraitImageGenerationResult()
                        }
                        val appearance = appearanceFeedback.takeIf { it.isNotEmpty() }?.let {
                            "${character.appearancePrompt}；$adjustment：$it"
                        }
                        val ordinal = started.incrementAndGet()
                        context.onStatusUpdate("正在并发生成角色定妆照 ($ordinal/$pendingImageCalls)：${character.name}...")
                        val result = try {
                            repository.generateCharacterPortraitImpl(character.id, character, appearance)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (err: BudgetExceededException) {
                            fatalFailure.compareAndSet(null, err)
                            return@withPermit PortraitImageGenerationResult()
                        } catch (err: Exception) {
                            Result.failure<CharacterAsset>(err)
                        }
                        val failure = result.exceptionOrNull()
                        if (result.isSuccess) {
                            completedSuccesses.incrementAndGet()
                            failureGate.recordSuccess()
                        } else {
                            failedCount.incrementAndGet()
                            if (failure is BudgetExceededException || singleCharacter) {
                                fatalFailure.compareAndSet(null, failure ?: IllegalStateException("角色定妆失败"))
                            } else if (failureGate.recordFailure()) {
                                fatalFailure.compareAndSet(
                                    null,
                                    ImageFailureThresholdExceeded(
                                        maxConsecutiveFailures,
                                        completedCount = completedSuccesses.get(),
                                        failedCount = failedCount.get(),
                                        lastError = failure
                                    )
                                )
                            }
                        }
                        PortraitImageGenerationResult(character = result.getOrNull())
                    }
                }
            }
            scenes.values.toList().forEach { scene ->
                tasks += async {
                    semaphore.withPermit {
                        if (fatalFailure.get() != null || failureGate.isTripped()) {
                            return@withPermit PortraitImageGenerationResult()
                        }
                        val ordinal = started.incrementAndGet()
                        context.onStatusUpdate("正在并发生成场景概念图 ($ordinal/$pendingImageCalls)：${scene.name}...")
                        val result = try {
                            repository.generateSceneConceptArtImpl(scene.id, scene)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (err: BudgetExceededException) {
                            fatalFailure.compareAndSet(null, err)
                            return@withPermit PortraitImageGenerationResult()
                        } catch (err: Exception) {
                            Result.failure<SceneAsset>(err)
                        }
                        val failure = result.exceptionOrNull()
                        if (result.isSuccess) {
                            completedSuccesses.incrementAndGet()
                            failureGate.recordSuccess()
                        } else {
                            failedCount.incrementAndGet()
                            if (failure is BudgetExceededException) {
                                fatalFailure.compareAndSet(null, failure)
                            } else if (failureGate.recordFailure()) {
                                fatalFailure.compareAndSet(
                                    null,
                                    ImageFailureThresholdExceeded(
                                        maxConsecutiveFailures,
                                        completedCount = completedSuccesses.get(),
                                        failedCount = failedCount.get(),
                                        lastError = failure
                                    )
                                )
                            }
                        }
                        PortraitImageGenerationResult(scene = result.getOrNull())
                    }
                }
            }
            tasks.awaitAll()
        }
        fatalFailure.get()?.let { throw it }
        outcomes.forEach { outcome ->
            outcome.character?.let { characters[it.id] = it }
            outcome.scene?.let { scenes[it.id] = it }
        }
        val generatedCharsCount = outcomes.count { it.character != null }
        val generatedScenesCount = outcomes.count { it.scene != null }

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
        val targetShots = args.int("target_shot_count") ?: 8
        if (targetShots !in 1..LlmScriptGenerator.MAX_SHOTS_PER_CHAPTER) {
            return errorResult("每章目标分镜数应为 1～${LlmScriptGenerator.MAX_SHOTS_PER_CHAPTER}")
        }
        val revisionFeedback = args.str("revision_feedback").trim()

        val existingShots = repository.observeEpisodeShots(episode.id).first()
        if (revisionFeedback.isEmpty() && existingShots.isNotEmpty()) {
            return AgentToolExecutionResult(true, "复用已有分镜，不重复改编", buildJsonObject {
                put("episode_id", episode.id)
                put("shot_count", existingShots.size)
            }.toString())
        }
        context.onStatusUpdate("正在忠实改编第 ${episode.episodeNumber} 章《${episode.title}》分镜脚本...")

        val sourceText = episode.sourceNovelText.trim()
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
            estimatedCostCny = 0.0, // 分块请求分别记账。
            context = context,
            chapterNumber = episode.episodeNumber
        ) {
            val shots = repository.adaptImportedChapterFaithfully(
                episode.id, targetShots, revisionFeedback,
                expectedInput = com.huangguo.drama.data.ChapterAdaptationInput(episode, existingShots)
            ).getOrThrow()
            check(shots.isNotEmpty()) { "改编未生成分镜" }
            val fallback = repository.getLastChapterAdaptationFallback(episode.id)
            val summaryText = buildString {
                if (fallback != null) append("$fallback；")
                append("第 ${episode.episodeNumber} 章分镜改编完成，共 ${shots.size} 格")
            }
            AgentToolExecutionResult(
                ok = true,
                summary = summaryText,
                payloadJson = buildJsonObject {
                    put("episode_id", episode.id)
                    put("chapter_number", episode.episodeNumber)
                    put("shot_count", shots.size)
                    if (fallback != null) put("adaptation_fallback", fallback)
                }.toString()
            )
        }
    }
    private suspend fun handleGenerateChapterKeyframes(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val episode = resolveEpisode(args, context)
            ?: return errorResult("未找到目标章节")

        val requestedConcurrency = args.int("max_concurrency")
        if (requestedConcurrency != null && requestedConcurrency < 1) {
            return errorResult("max_concurrency 必须大于等于 1")
        }
        val maxConcurrency = resolveImageGenerationConcurrency(requestedConcurrency)
        val shots = repository.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        val pendingShots = shots.filter { !hasMedia(it.keyframeLocalPath) && !repository.isShotLocked(it.id) }
        val pendingShotsCount = pendingShots.size
        val image = repository.resolveImageConfigForProject(episode.projectId)
        val (scope, plan) = mediaPlan(episode.projectId, pendingShots, image = image, approval = context)
        val configs = pendingShots.map { plan.imageFor(it.id) }
        val estimatedCost = roundToCents(configs.sumOf { repository.estimateImageCallCostCny(it) })
        return runBudgeted(
            projectId = episode.projectId,
            targetScopeId = operationScope(episode.id, scope),
            toolName = TOOL_GENERATE_CHAPTER_KEYFRAMES,
            scopeLabel = "第 ${episode.episodeNumber} 章分镜关键首帧（$pendingShotsCount 镜）",
            estimatedCostCny = estimatedCost,
            context = context,
            chapterNumber = episode.episodeNumber
        ) {
            withContext(plan) {
                generateShotAssets(
                    episode = episode,
                    shots = shots,
                    context = context,
                    maxConcurrency = minOf(maxConcurrency, configs.minOfOrNull { it.effectiveMaxConcurrency() } ?: maxConcurrency),
                    maxConsecutiveFailures = configs.minOfOrNull { it.effectiveMaxConsecutiveFailures() }
                        ?: image.effectiveMaxConsecutiveFailures()
                )
            }
        }
    }

    private fun hasMedia(path: String): Boolean = path.isNotBlank() && File(path).let { it.isFile && it.canRead() && it.length() > 0L }

    private suspend fun generateShotAssets(
        episode: Episode,
        shots: List<StoryboardShot>,
        context: ToolExecutionContext,
        maxConcurrency: Int,
        maxConsecutiveFailures: Int
    ): AgentToolExecutionResult {
        fun pathOf(shot: StoryboardShot) = shot.keyframeLocalPath
        val approved = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[MediaGenerationPlan]).shots.toSet()
        val label = "分镜首帧"
        val semaphore = Semaphore(maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT))
        val failureGate = ImageGenerationFailureGate(maxConsecutiveFailures)
        val started = AtomicInteger()
        val budgetFailure = AtomicReference<BudgetExceededException?>()
        val outcomes = coroutineScope {
            shots.map { shot ->
                async {
                    val currentPath = pathOf(shot)
                    when {
                        hasMedia(currentPath) -> KeyframeImageGenerationResult(shot.id, imagePath = currentPath)
                        repository.isShotLocked(shot.id) -> KeyframeImageGenerationResult(shot.id, error = "分镜已锁定")
                        shot !in approved -> KeyframeImageGenerationResult(
                            shot.id, error = "分镜已有任务或不在本次生成计划内"
                        )
                        else -> semaphore.withPermit {
                            budgetFailure.get()?.let {
                                return@withPermit KeyframeImageGenerationResult(
                                    shot.id, error = "费用上限已触发，跳过排队任务"
                                )
                            }
                            if (failureGate.isTripped()) {
                                return@withPermit KeyframeImageGenerationResult(
                                    shot.id, error = "连续生图失败达到 ${maxConsecutiveFailures} 次，跳过排队任务"
                                )
                            }
                            val ordinal = started.incrementAndGet()
                            context.onStatusUpdate(
                                "正在并发生成第 ${episode.episodeNumber} 章$label ($ordinal/${shots.size})..."
                            )
                            try {
                                val generated = pathOf(repository.generateShotKeyframeImpl(shot.id, shot).getOrThrow())
                                if (hasMedia(generated)) {
                                    failureGate.recordSuccess()
                                    KeyframeImageGenerationResult(shot.id, imagePath = generated)
                                } else {
                                    failureGate.recordFailure()
                                    KeyframeImageGenerationResult(shot.id, error = "未生成有效文件")
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (stop: BudgetExceededException) {
                                budgetFailure.compareAndSet(null, stop)
                                KeyframeImageGenerationResult(
                                    shot.id, error = stop.message.orEmpty().ifBlank { "费用额度不足" }
                                )
                            } catch (err: Exception) {
                                failureGate.recordFailure()
                                KeyframeImageGenerationResult(
                                    shot.id, error = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
                                )
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        budgetFailure.get()?.let { throw it }
        val paths = outcomes.mapNotNull { it.imagePath }
        val failures = outcomes.filter { it.error != null }.associate { it.shotId to it.error.orEmpty() }
        val stoppedNote = if (failureGate.isTripped()) {
            "；连续生图失败达到 ${maxConsecutiveFailures} 次，已停止排队任务"
        } else ""
        return AgentToolExecutionResult(
            ok = failures.isEmpty(),
            summary = "第 ${episode.episodeNumber} 章${label}就绪 ${paths.size}/${shots.size} 镜，失败 ${failures.size} 镜$stoppedNote",
            payloadJson = buildJsonObject {
                put("episode_id", episode.id)
                put("chapter_number", episode.episodeNumber)
                put("total_shots", shots.size)
                put("keyframes_ready", paths.size)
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
        val explicitChapterId = args.str("chapter_id").trim()
        val explicitEpisodeId = args.str("episode_id").trim()
        if (explicitChapterId.isNotEmpty() && explicitEpisodeId.isNotEmpty() && explicitChapterId != explicitEpisodeId) {
            return errorResult("chapter_id 与 episode_id 不一致")
        }
        val requestedChapterId = explicitChapterId.ifEmpty { explicitEpisodeId }
        val boundEpisode: Episode? = if (requestedChapterId.isNotEmpty()) {
            val episode = repository.dao.getEpisode(requestedChapterId)?.takeIf { it.projectId == projectId }?.toDomain()
            val comicChapter = withContext(Dispatchers.IO) {
                repository.comicBookStore.loadChapter(projectId, requestedChapterId)
            }
            if (episode == null && comicChapter == null) {
                return errorResult("章节不属于当前项目或不存在")
            }
            episode
        } else {
            null
        }
        suspend fun authorizedPath(): String? {
            val assets = repository.observeCharacters(projectId).first().map { it.referenceImageUrl } +
                repository.observeScenes(projectId).first().flatMap { listOf(it.localImagePath, it.referenceImageUrl) } +
                repository.observeProjectShots(projectId).first()
                    .filter { boundEpisode == null || it.episodeId == boundEpisode.id }
                    .map { it.keyframeLocalPath }
            return withContext(Dispatchers.IO) {
                val chapters = repository.comicBookStore.listChapters(projectId)
                    .filter { requestedChapterId.isEmpty() || it.id == requestedChapterId }
                val comics = chapters.flatMap { chapter ->
                    chapter.panels.flatMap { panel -> listOf(panel.imagePath) + panel.candidates.map { it.imagePath } }
                }
                authorizedVisionPath(imagePath, assets + comics)
            }
        }
        val authorized = authorizedPath() ?: return errorResult("图片不属于当前项目或已失效")
        val profile = visionPair.first
        val estimate = estimateModelRequestCny(expectedDesc.length)
        return runBudgeted(
            projectId, operationScope(
                projectId, requestedChapterId, imagePath, expectedDesc, profile.providerKind.name, profile.baseUrl,
                profile.modelName, profile.maxTokens.toString(),
                if (profile.thinkingEnabled) profile.thinkingEffort.wireValue else "off"
            ),
            TOOL_INSPECT_VISUAL_CONSISTENCY, "视觉质检", estimate, context
        ) {
            context.onStatusUpdate("正在调用视觉质检模型审核画面一致性...")
            check(context.isCurrentProject() && authorizedPath() == authorized) { "待检图片已变化，请重新选择" }
            val result = repository.withModelCallBudget(
                projectId, estimate, "VISION", profile.modelName,
                accepted = { response -> response.rawResponse.isNotEmpty() }
            ) { agentClient.inspectImage(profile, visionPair.second, authorized, expectedDesc) }
            visualInspectionResult(result, imagePath, projectId, requestedChapterId)
        }
    }

    private fun visualInspectionResult(
        result: VisionInspectionResult,
        imagePath: String,
        projectId: String = "",
        chapterId: String = ""
    ): AgentToolExecutionResult {
        if (result.reviewError) return errorResult(result.summary)
        val payload = buildJsonObject {
            put("passed", result.passed)
            put("score", result.score)
            put("summary", result.summary)
            if (projectId.isNotBlank()) put("project_id", projectId)
            if (chapterId.isNotBlank()) put("chapter_id", chapterId)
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

    private fun operationScope(vararg parts: String): String =
        parts.joinToString("").encodeUtf8().sha256().hex()

    private suspend fun mediaPlan(
        projectId: String, shots: List<StoryboardShot>, image: ImageModelConfig? = null,
        portraits: Boolean = false,
        approval: ToolExecutionContext? = null,
        verifyAssets: suspend () -> Unit = {}
    ): Pair<String, MediaGenerationPlan> = withContext(Dispatchers.IO) {
        require(shots.all { it.projectId == projectId }) { "分镜不属于当前项目" }
        val routing: com.huangguo.drama.data.ProjectModelRoutingConfig? = null
        val episodeIds = shots.mapTo(hashSetOf()) { it.episodeId }
        val shotIds = shots.mapTo(hashSetOf()) { it.id }
        fun shotOverrides() = shots.associate { it.id to repository.readShotImageSettings(it) }
            .filterValues { it != ShotImageSettings() }
        val overrides = shotOverrides()
        val configs = shots.associate { shot ->
            shot.id to repository.resolveShotImageConfig(shot, overrides[shot.id] ?: ShotImageSettings())
        }
        // Keep paid task identities stable when every shot still uses the project default.
        val shotImages = configs.filterValues { it != image }
        suspend fun inputs(): String {
            check(!repository.isProjectTrashed(projectId)) { "项目已移入回收站，已取消生成" }
            val project = checkNotNull(repository.observeProject(projectId).first()) { "项目已删除" }
            if (portraits) return operationScope(json.encodeToString(project),
                json.encodeToString(repository.getProjectGlossary(projectId)),
                json.encodeToString(repository.getProjectStyleControls(projectId)))
            val characters = repository.observeCharacters(projectId).first().sortedBy { it.id }
            val episodes = episodeIds.map { currentEpisode(projectId, it) }
            val shared = operationScope(json.encodeToString(project), json.encodeToString(characters),
                json.encodeToString(episodes.associate { it.id to it.episodeNumber }.toSortedMap().toMap()),
                json.encodeToString(repository.getProjectGlossary(projectId)),
                json.encodeToString(repository.getLockedShotIds().filter { it in shotIds }.sorted()))
            // Preserve existing paid operation IDs when no per-shot override is present.
            val imageInputs = if (overrides.isEmpty()) shared else operationScope(shared, json.encodeToString(overrides))
            return operationScope(imageInputs, json.encodeToString(repository.observeScenes(projectId).first().sortedBy { it.id }),
                json.encodeToString(repository.getProjectStyleControls(projectId)),
                json.encodeToString(repository.getTurnaroundCharacterIds(projectId).sorted()),
                json.encodeToString(repository.characterVariantStores().flatMap { it.variantsForMutation(projectId) }),
                repository.continuityCandidateDirs().flatMap { ContinuityStateStore.shared(it).entriesForArchive(projectId) }
                    .map { it.copy(id = "", updatedAtMs = 0L) }.toString())
        }
        val original = inputs()
        val defaultImage = image.takeIf { shots.isEmpty() || shotImages.size < shots.size }
        val baseScope = operationScope(projectId, json.encodeToString(shots), original, routing.toString(),
            json.encodeToString(defaultImage?.copy(apiKey = "")))
        val scope = if (shotImages.isEmpty()) baseScope else operationScope(baseScope,
            json.encodeToString(shotImages.mapValues { it.value.copy(apiKey = "") }))
        val shotsById = shots.associateBy { it.id }
        scope to MediaGenerationPlan(shots, defaultImage, routing, shotImages) {
            withContext(Dispatchers.IO) {
                verifyAssets()
                check((defaultImage == null || repository.resolveImageConfigForProject(projectId).sameBillingRoute(defaultImage)) &&
                    shotOverrides() == overrides && configs.all { (id, config) ->
                        repository.resolveShotImageConfig(shotsById.getValue(id), overrides[id] ?: ShotImageSettings())
                            .sameBillingRoute(config)
                    } && inputs() == original) {
                    "生成输入、锁定状态或绘图模型已变化，请重新核对生成任务"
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
        if (mediaType != NovelAgentSkillAndCheckTools.MEDIA_TYPE_IMAGE) {
            return errorResult("当前仅支持 media_type=image（分镜关键图重绘）：$mediaType")
        }
        val shot = repository.dao.getShot(shotId)?.takeIf { it.projectId == projectId }?.toDomain()
            ?: return errorResult("未找到指定分镜：$shotId")
        if (repository.isShotLocked(shotId)) return errorResult("分镜已锁定：$shotId")
        val image = repository.resolveImageConfigForProject(projectId)
        val (scope, plan) = mediaPlan(projectId, listOf(shot), image = image, approval = context)
        val estimate = repository.estimateImageCallCostCny(plan.imageFor(shot.id))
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

    suspend fun runBudgeted(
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
        val operationCosts = OperationCosts()
        val requestBudget = ScriptRequestBudget(repository.appContext?.cacheDir) { amount, model, _, send ->
            repository.withModelCallBudget(
                projectId = projectId,
                estimate = amount,
                stage = "SCRIPT",
                modelName = model,
                accepted = { response -> response.isSuccessful },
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
            if (err is BudgetExceededException || operationCosts.amountCny() == 0.0) {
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
        val result = completed
        val delta = operationCosts.amountCny()
        val payload = try {
            json.parseToJsonElement(result.payloadJson) as? JsonObject
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } ?: JsonObject(emptyMap())
        result.copy(
            operationId = operationCosts.id,
            costDeltaCny = delta,
            payloadJson = JsonObject(payload + ("cost_delta_cny" to JsonPrimitive(delta))).toString()
        )
    }

    private suspend fun createComicProject(title: String, visualStyle: String, providerId: String) =
        repository.createProject(
            title = title,
            genre = DramaGenre.NOVEL_GENERAL,
            logline = "《$title》原著忠实长篇漫画改编（3:4 竖版国漫分格）",
            visualStyle = visualStyle,
            providerId = providerId,
            aspectRatio = ComicAspectRatio.PORTRAIT_3_4.ratio
        )

    private suspend fun resolveImageGenerationConcurrency(requested: Int? = null): Int {
        val configuredLimit = repository.resolveImageGenerationConcurrency()
            .coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT)
        return (requested ?: configuredLimit).coerceIn(1, configuredLimit)
    }

    private fun resolveProjectId(args: JsonObject, context: ToolExecutionContext): String {
        val bound = context.projectId.trim()
        if (bound.isNotEmpty()) return bound
        return args.str("project_id").trim()
    }

    private suspend fun currentEpisode(projectId: String, id: String): Episode =
        checkNotNull(repository.dao.getEpisode(id)?.takeIf { it.projectId == projectId }) { "分镜所属章节已变化" }.toDomain()

    private suspend fun resolveEpisode(args: JsonObject, context: ToolExecutionContext): Episode? {
        val explicitEpisodeId = args.str("episode_id").trim()
        val explicitChapterId = args.str("chapter_id").trim()
        require(explicitEpisodeId.isEmpty() || explicitChapterId.isEmpty() || explicitEpisodeId == explicitChapterId) {
            "chapter_id 与 episode_id 不一致"
        }
        val explicitId = explicitEpisodeId.ifEmpty { explicitChapterId }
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
        const val TOOL_BIND_PROJECT = "bind_project"
        const val TOOL_IMPORT_NOVEL_TEXT = "import_novel_text"
        const val TOOL_READ_CHAPTER_SOURCE = "read_chapter_source"
        const val TOOL_BUILD_STORY_BIBLE = "build_story_bible"
        const val TOOL_GENERATE_CHARACTER_PORTRAITS = "generate_character_portraits"
        const val TOOL_GENERATE_SCENE_CONCEPT_ART = "generate_scene_concept_art"
        const val TOOL_ADAPT_CHAPTER_STORYBOARD = "adapt_chapter_storyboard"
        const val TOOL_GENERATE_CHAPTER_KEYFRAMES = "generate_chapter_keyframes"
        const val TOOL_INSPECT_VISUAL_CONSISTENCY = "inspect_visual_consistency"

        private val LEGACY_STORYBOARD_TOOL_NAMES = setOf(
            TOOL_ADAPT_CHAPTER_STORYBOARD,
            TOOL_GENERATE_CHAPTER_KEYFRAMES,
            NovelAgentSkillAndCheckTools.TOOL_REGENERATE_SHOT_MEDIA
        )

        internal const val DEFAULT_COMIC_VISUAL_STYLE =
            "精致国漫厚涂质感，细腻光影与线条表现，3:4 竖版漫画分格忠实原著构图"

        val DEFAULT_TOOL_SPECS: List<AgentToolSpec> = listOf(
            AgentToolSpec(
                name = TOOL_GET_PROJECT_STATUS,
                displayTitle = "查询项目进度",
                description = "读取会话绑定信息、实际查询项目的进度和漫画导出路径，不会建立或切换绑定；用户选定项目后用 bind_project。进度或导入结果含 next_episode_offset 时，传给本工具的 episode_offset 续列章节；漫画同理使用 next_comic_offset。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string", "description": "未绑定时可显式指定查询目标；已绑定时始终查询当前绑定项目，切换须用 bind_project；省略且未绑定时列出可选项目" },
                        "episode_offset": { "type": "integer", "minimum": 0 },
                        "comic_offset": { "type": "integer", "minimum": 0 }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_BIND_PROJECT,
                displayTitle = "绑定当前项目",
                description = "将 Agent 当前会话切换并绑定到用户明确选择的已有项目；先查询项目，再传入精确 project_id。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string", "minLength": 1, "description": "从当前项目查询中确认、且由用户明确选中的项目 ID" }
                      },
                      "required": ["project_id"]
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_IMPORT_NOVEL_TEXT,
                displayTitle = "导入小说正文",
                description = "将完整小说文本按原著章节无损解析并导入项目（若无项目则自动创建 3:4 漫画项目），绝不截断章节。会话附件始终优先，请省略 novel_text 直接导入。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "project_id": { "type": "string", "description": "已有项目 ID，留空则新建项目" },
                        "title": { "type": "string", "description": "小说书名或项目标题" },
                        "novel_text": { "type": "string", "description": "完整原著小说正文（若会话已附带大文件可留空自动读取）" },
                        "visual_style": { "type": "string", "description": "视觉画风，新建项目默认 3:4 精致国漫厚涂质感" }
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
                        "chapter_id": { "type": "string", "description": "可选，章节 ID 别名（与 episode_id 等价，不可同时给出不同值）" },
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
                        "appearance_feedback": { "type": "string", "description": "可选，用户反馈的造型修改要求，会更新角色外貌提示词并强制重绘" },
                        "max_concurrency": { "type": "integer", "minimum": 1, "maximum": 50, "description": "可选，并发生图数；受绘图模型配置中的最大并发限制，省略使用该配置" }
                      }
                    }
                """.trimIndent()
            ),
            AgentToolSpec(
                name = TOOL_GENERATE_SCENE_CONCEPT_ART,
                displayTitle = "生成场景概念图",
                description = "仅为当前项目中指定 ID 或唯一同名场景补图，已有图时返回图片和版本。仅在用户要求重绘后传 redraw=true 及上次返回的 scene_version。",
                parametersSchemaJson = """
                    {
                      "type": "object",
                      "properties": {
                        "scene_id": { "type": "string" },
                        "scene_name": { "type": "string" },
                        "redraw": { "type": "boolean" },
                        "scene_version": { "type": "string" }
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
                        "chapter_id": { "type": "string", "description": "可选，章节 ID 别名（与 episode_id 等价，不可同时给出不同值）" },
                        "chapter_number": { "type": "integer" },
                        "target_shot_count": { "type": "integer", "minimum": 1, "maximum": ${LlmScriptGenerator.MAX_SHOTS_PER_CHAPTER}, "description": "每章目标分镜数，默认 8" },
                        "revision_feedback": { "type": "string", "description": "可选，用户或导演提出的分镜修订意见，将注入本次改编提示词" }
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
                        "chapter_id": { "type": "string", "description": "可选，章节 ID 别名（与 episode_id 等价，不可同时给出不同值）" },
                        "chapter_number": { "type": "integer" },
                        "max_concurrency": { "type": "integer", "minimum": 1, "maximum": 50, "description": "可选，并发生图数；受绘图模型配置中的最大并发限制，省略使用该配置" }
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
                        "project_id": { "type": "string", "description": "可选，仅允许当前会话绑定项目；留空使用当前项目" },
                        "episode_id": { "type": "string", "description": "可选，限定仅审核该章节分镜关联图片" },
                        "chapter_id": { "type": "string", "description": "可选，限定仅审核该章节（小说章节或漫画章节）关联图片" },
                        "image_path": { "type": "string", "description": "本地图片绝对路径或 http/https 图片 URL" },
                        "expected_description": { "type": "string", "description": "预期的角色外貌或分镜画面描述" }
                      },
                      "required": ["image_path", "expected_description"]
                    }
                """.trimIndent()
            )
        )
    }
}
