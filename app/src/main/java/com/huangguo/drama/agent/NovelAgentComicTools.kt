package com.huangguo.drama.agent

import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelQualityReport
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.isUsable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 「小说生成漫画」10 项标准化总脑 Agent 工具声明与元数据定义。
 */
object NovelAgentComicTools {

    const val TOOL_LIST_COMIC_CHAPTERS = "list_comic_chapters"
    const val TOOL_GET_COMIC_CHAPTER = "get_comic_chapter"
    const val TOOL_ADAPT_COMIC_CHAPTER = "adapt_comic_chapter"
    const val TOOL_RENDER_COMIC_PANELS = "render_comic_panels"
    const val TOOL_EDIT_COMIC_PANEL_BUBBLES = "edit_comic_panel_bubbles"
    const val TOOL_REGENERATE_COMIC_PANEL = "regenerate_comic_panel"
    const val TOOL_INSPECT_COMIC_QUALITY = "inspect_comic_quality"
    const val TOOL_EDIT_COMIC_STRUCTURE = "edit_comic_structure"
    const val TOOL_DELETE_COMIC_CHAPTER = "delete_comic_chapter"
    const val TOOL_EXPORT_COMIC_CHAPTER = "export_comic_chapter"

    const val DEFAULT_COMIC_PROJECT_ID = "default_comic_project"

    val PAID_TOOLS = setOf(TOOL_ADAPT_COMIC_CHAPTER, TOOL_RENDER_COMIC_PANELS,
        TOOL_REGENERATE_COMIC_PANEL, TOOL_INSPECT_COMIC_QUALITY)

    val TOOL_NAMES: Set<String> = setOf(
        TOOL_LIST_COMIC_CHAPTERS,
        TOOL_GET_COMIC_CHAPTER,
        TOOL_ADAPT_COMIC_CHAPTER,
        TOOL_RENDER_COMIC_PANELS,
        TOOL_EDIT_COMIC_PANEL_BUBBLES,
        TOOL_REGENERATE_COMIC_PANEL,
        TOOL_INSPECT_COMIC_QUALITY,
        TOOL_EDIT_COMIC_STRUCTURE,
        TOOL_DELETE_COMIC_CHAPTER,
        TOOL_EXPORT_COMIC_CHAPTER
    )

    fun toolSpecs(): List<AgentToolSpec> = COMIC_TOOL_SPECS

    private val COMIC_TOOL_SPECS: List<AgentToolSpec> = listOf(
        AgentToolSpec(
            name = TOOL_LIST_COMIC_CHAPTERS,
            displayTitle = "查询漫画话次列表",
            description = "列出当前项目已创建的全部漫画话次摘要、总分格数、已就绪格数以及条漫/页漫/PDF/CBZ 导出路径。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目（未绑定时默认 default_comic_project）"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_GET_COMIC_CHAPTER,
            displayTitle = "查看漫画话次详情",
            description = "读取指定漫画话次的完整结构，包括每一格的 panel_id、panel_index、状态、画面提示词、镜头、出场角色、质检评分、错误信息、全部气泡详情以及分页布局。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "漫画话次 ID（与 chapter_number 二选一）"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "漫画话次号，从 1 开始（与 chapter_id 二选一）"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_ADAPT_COMIC_CHAPTER,
            displayTitle = "小说改编漫画分镜",
            description = "将指定章节的小说正文（或传入的 custom_text）按指定漫画形态与画风改编为多格漫画分镜脚本并持久化保存，支持自动关联项目角色与场景设定。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "话次/章节号（从 1 开始，默认 1）"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "可选，自定义漫画话次 ID（仅字母数字与._-）；留空新建唯一版本，覆盖已有版本须用户审批"
                    },
                    "format": {
                      "type": "string",
                      "description": "漫画形态，支持 webtoon_strip / manga_page 或中文别名「条漫」「页漫」，默认 webtoon_strip"
                    },
                    "art_style": {
                      "type": "string",
                      "description": "漫画画风，支持 ANIME_CEL / MANHWA_PAINTED / GUOFENG_INK / BW_MANGA_TONE / AMERICAN_COMIC / CINEMATIC_REALISM 及中文别名（韩漫/日漫/国风/黑白/美漫/写实），默认 MANHWA_PAINTED"
                    },
                    "target_panel_count": { "type": "integer", "minimum": 4, "maximum": 36 },
                    "custom_text": {
                      "type": "string",
                      "description": "可选，直接指定待改编的小说正文；留空时自动读取项目中对应章节的原著正文"
                    },
                    "title": {
                      "type": "string",
                      "description": "可选，自定义漫画话次标题；留空时自动使用章节标题"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_RENDER_COMIC_PANELS,
            displayTitle = "批量绘制漫画分格",
            description = "按 chapter_id 或 chapter_number 批量渲染漫画话次的所有待绘制分格图片（支持断点续跑与角色定妆照参考注入），返回就绪格数、失败格数及预览图路径。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "漫画话次 ID（与 chapter_number 二选一）"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "漫画话次号，从 1 开始（与 chapter_id 二选一）"
                    },
                    "max_concurrency": {
                      "type": "integer",
                      "minimum": 1,
                      "maximum": 4,
                      "description": "可选，最大并发出图数量（1-4，默认 2）"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_EDIT_COMIC_PANEL_BUBBLES,
            displayTitle = "编辑漫画分格气泡",
            description = "本地即时修改指定分格的对白/旁白/内心/拟声词气泡内容、类型、位置（支持归一化坐标与尾角指向说话人）与字号缩放（0 API 费用，不重新生图，并自动失效对应页漫缓存）。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "漫画话次 ID（与 chapter_number 二选一）"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "漫画话次号，从 1 开始（未提供 chapter_id 时使用）"
                    },
                    "panel_id": {
                      "type": "string",
                      "description": "目标分格 ID（与 1-based panel_index 二选一）"
                    },
                    "panel_index": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "目标分格序号，从 1 开始（与 panel_id 二选一）"
                    },
                    "bubbles": {
                      "type": "array",
                      "description": "替换后的气泡列表（传空数组可清空该格全部气泡）",
                      "items": {
                        "type": "object",
                        "properties": {
                          "id": { "type": "string", "description": "可选，气泡 ID" },
                          "speaker": { "type": "string", "description": "说话人名称，旁白或拟声词可留空" },
                          "text": { "type": "string", "description": "气泡台词或拟声词正文" },
                          "type": { "type": "string", "description": "气泡类型：SPEECH/SHOUT/THOUGHT/NARRATION/SFX 或中文别名，默认 SPEECH" },
                          "anchor": { "type": "string", "description": "气泡位置：TOP_LEFT/TOP_CENTER/TOP_RIGHT/BOTTOM_LEFT/BOTTOM_CENTER/BOTTOM_RIGHT/CUSTOM 或中文别名，默认 TOP_LEFT（传入 normalized_x/normalized_y 且未指定 anchor 时自动设为 CUSTOM）" },
                          "normalized_x": { "type": "number", "minimum": 0.0, "maximum": 1.0, "description": "可选，气泡中心水平归一化坐标（0.0-1.0）" },
                          "normalized_y": { "type": "number", "minimum": 0.0, "maximum": 1.0, "description": "可选，气泡中心垂直归一化坐标（0.0-1.0）" },
                          "tail_toward_x": { "type": "number", "minimum": 0.0, "maximum": 1.0, "description": "可选，气泡尾角指向目标（说话人）的水平归一化坐标（0.0-1.0）" },
                          "tail_toward_y": { "type": "number", "minimum": 0.0, "maximum": 1.0, "description": "可选，气泡尾角指向目标（说话人）的垂直归一化坐标（0.0-1.0）" },
                          "font_scale": { "type": "number", "minimum": 0.5, "maximum": 2.0, "description": "字号缩放倍率（0.5-2.0），默认 1.0" }
                        },
                        "required": ["text"]
                      }
                    }
                  },
                  "required": ["bubbles"]
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_REGENERATE_COMIC_PANEL,
            displayTitle = "单格定点重绘漫画",
            description = "对指定漫画分格进行单格定点重绘（自动递增 revision，支持通过 prompt_override 微调画面提示词并自动注入角色参考图）。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "漫画话次 ID（与 chapter_number 二选一）"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "漫画话次号，从 1 开始（未提供 chapter_id 时使用）"
                    },
                    "panel_id": {
                      "type": "string",
                      "description": "目标分格 ID（与 1-based panel_index 二选一）"
                    },
                    "panel_index": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "目标分格序号，从 1 开始（与 panel_id 二选一）"
                    },
                    "prompt_override": {
                      "type": "string",
                      "description": "可选，覆写该分格的画面提示词；留空则沿用原提示词重新抽卡"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_INSPECT_COMIC_QUALITY,
            displayTitle = "漫画分格质检与自动返修",
            description = "对整话或指定单格执行漫画质量门禁检查（优先使用视觉模型抽检，未配置视觉槽位时自动降级为本地图片体检），持久化各格 quality_score，返回平均分、未通过分格及提示词修复建议；可选开启 auto_regenerate 自动重绘未通过分格（每格最多重试 1 次）。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "漫画话次 ID（与 chapter_number 二选一）"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "漫画话次号，从 1 开始（与 chapter_id 二选一）"
                    },
                    "panel_id": {
                      "type": "string",
                      "description": "可选，仅质检指定分格 ID；留空且未传 panel_index 时质检整话全部分格"
                    },
                    "panel_index": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "可选，仅质检指定 1-based 分格序号"
                    },
                    "auto_regenerate": {
                      "type": "boolean",
                      "description": "可选，是否对未通过质检的分格按修复建议自动重绘（每格最多重试 1 次），默认 false"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_EDIT_COMIC_STRUCTURE,
            displayTitle = "编辑漫画章节结构",
            description = "修改漫画话次结构：支持 rename_chapter（重命名章节）、delete_panel（删除分格）、reorder_panels（重排分格顺序）、update_page_layout（切换页漫单页排版模板），并自动同步 pages 与清理过期页漫渲染缓存。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "漫画话次 ID（与 chapter_number 二选一）"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "漫画话次号，从 1 开始（与 chapter_id 二选一）"
                    },
                    "action": {
                      "type": "string",
                      "enum": ["rename_chapter", "delete_panel", "reorder_panels", "update_page_layout"],
                      "description": "结构编辑动作：rename_chapter / delete_panel / reorder_panels / update_page_layout"
                    },
                    "new_title": {
                      "type": "string",
                      "description": "rename_chapter 时必填，新的漫画话次标题"
                    },
                    "panel_id": {
                      "type": "string",
                      "description": "delete_panel 时可选，待删除分格 ID（与 1-based panel_index 二选一）"
                    },
                    "panel_index": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "delete_panel 时可选，待删除分格的 1-based 序号（与 panel_id 二选一）"
                    },
                    "panel_order": {
                      "type": "array",
                      "items": { "type": "string" },
                      "description": "reorder_panels 时必填，按新顺序排列的完整 panel_id 列表"
                    },
                    "page_index": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "update_page_layout 时必填，目标页码（从 1 开始）"
                    },
                    "layout_template": {
                      "type": "string",
                      "description": "update_page_layout 时必填，页面布局模板：STRIP_VERTICAL / GRID_2X2 / HERO_TOP_3 / HERO_BOTTOM_3 / CLASSIC_4_UNEVEN / DYNAMIC_5 或中文别名"
                    }
                  },
                  "required": ["action"]
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_DELETE_COMIC_CHAPTER,
            displayTitle = "删除漫画话次",
            description = "经用户审批后彻底删除指定漫画话次及其本地媒体与导出文件。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "待删除的漫画话次 ID（与 chapter_number 二选一）"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "待删除的漫画话次号，从 1 开始（与 chapter_id 二选一）"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_EXPORT_COMIC_CHAPTER,
            displayTitle = "排版合成并导出漫画",
            description = "将指定漫画话次按条漫长图或页漫分页排版并叠绘矢量对白气泡，按需导出 PDF 与 CBZ 漫画书文件，返回所有导出文件路径。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": {
                      "type": "string",
                      "description": "可选，项目 ID；留空则使用当前会话绑定的项目"
                    },
                    "chapter_id": {
                      "type": "string",
                      "description": "漫画话次 ID（与 chapter_number 二选一）"
                    },
                    "chapter_number": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "漫画话次号，从 1 开始（与 chapter_id 二选一）"
                    },
                    "export_pdf": {
                      "type": "boolean",
                      "description": "是否同时导出 PDF 漫画书，默认 false"
                    },
                    "export_cbz": {
                      "type": "boolean",
                      "description": "是否同时导出 CBZ 漫画归档包，默认 false"
                    }
                  }
                }
            """.trimIndent()
        )
    )
}

/** Inherited by every concurrent panel, repair and vision request. */
internal class ComicCallBudget(
    private val repository: DramaRepository,
    val projectId: String,
    private val isCurrent: () -> Boolean,
    private val verifySnapshot: suspend () -> Unit = {}
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicCallBudget>

    fun withSnapshot(check: suspend () -> Unit) = ComicCallBudget(repository, projectId, isCurrent) {
        verifySnapshot()
        check()
    }

    suspend fun verify() {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw CancellationException("漫画工程已切换")
        verifySnapshot()
        if (projectId != NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID) {
            check(repository.observeProject(projectId).first()?.id == projectId && !repository.isProjectTrashed(projectId)) {
                "漫画工程已删除或移入回收站"
            }
        }
    }

}

/**
 * 「小说生成漫画」10 项标准化工具执行器。
 */
class NovelAgentComicToolExecutor(
    private val repository: DramaRepository?,
    private val modelSlotStore: AgentModelSlotStore?,
    private val comicBookStore: ComicBookStore,
    private val comicGenerationPipeline: ComicGenerationPipeline,
    private val qualityGate: ComicQualityGate? = null,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) {

    fun supports(toolName: String): Boolean = toolName in NovelAgentComicTools.TOOL_NAMES

    fun listChapterSummaries(projectId: String): List<com.huangguo.drama.comic.ComicChapterSummary> =
        runCatching { comicBookStore.listChapterSummaries(projectId) }.getOrDefault(emptyList())

    suspend fun execute(
        toolName: String,
        argumentsJson: String,
        context: ToolExecutionContext,
        budgetOwner: RepositoryNovelToolExecutor? = null
    ): AgentToolExecutionResult {
        if (!supports(toolName)) {
            return AgentToolExecutionResult(
                ok = false,
                summary = "未知漫画工具: $toolName",
                payloadJson = buildJsonObject { put("error", "unknown_tool:$toolName") }.toString()
            )
        }

        val args = try {
            parseArgsObject(argumentsJson)
        } catch (err: IllegalArgumentException) {
            return errorResult("工具 $toolName 参数 JSON 无效：${sanitizeMessage(err.message.orEmpty())}")
        }

        return try {
            val pid = resolveProjectId(args, context)
            val live = repository?.let { ComicCallBudget(it, pid, context.isCurrentProject) }
            live?.verify()
            if (toolName in NovelAgentComicTools.PAID_TOOLS) {
                return executePaid(toolName, args, context, budgetOwner, live)
            }
            withContext(live ?: kotlin.coroutines.EmptyCoroutineContext) { when (toolName) {
                NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS ->
                    handleListComicChapters(args, context)

                NovelAgentComicTools.TOOL_GET_COMIC_CHAPTER ->
                    handleGetComicChapter(args, context)

                NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES ->
                    handleEditComicPanelBubbles(args, context)

                NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE ->
                    handleEditComicStructure(args, context)

                NovelAgentComicTools.TOOL_DELETE_COMIC_CHAPTER ->
                    handleDeleteComicChapter(args, context)

                NovelAgentComicTools.TOOL_EXPORT_COMIC_CHAPTER ->
                    handleExportComicChapter(args, context)

                else -> errorResult("未知漫画工具: $toolName")
            } }
        } catch (ce: CancellationException) {
            throw ce
        } catch (stop: com.huangguo.drama.data.remote.BudgetExceededException) {
            throw stop
        } catch (err: IllegalArgumentException) {
            errorResult("参数校验失败：${sanitizeMessage(err.message.orEmpty())}")
        } catch (err: Exception) {
            val msg = sanitizeMessage(err.message.orEmpty().ifBlank { err.javaClass.simpleName })
            errorResult("执行 $toolName 失败：$msg")
        }
    }

    private fun comicScope(vararg fields: Any?): String = UUID.nameUUIDFromBytes(
        JsonArray(fields.map { JsonPrimitive(it?.toString()) }).toString().toByteArray()
    ).toString()

    private fun mutationPause(chapter: ComicChapter, scope: String, title: String): AgentToolExecutionResult {
        val metadata = buildJsonObject {
            put("comic_scope", scope)
            put("project_id", chapter.projectId)
            put("chapter_id", chapter.id)
            put("updated_at_ms", chapter.updatedAtMs)
        }.toString()
        return AgentToolExecutionResult(true, "等待用户确认$title", metadata, approvalRequest = AgentApprovalRequest(
            id = "comic_${UUID.randomUUID()}", kind = ApprovalKind.COMIC_MUTATION, title = title,
            description = "第 ${chapter.chapterNumber} 话《${chapter.title}》（${chapter.id}），共 ${chapter.panels.size} 格。操作会永久移除当前版本，请确认。",
            metadataJson = metadata
        ))
    }

    private suspend fun executePaid(
        tool: String, args: JsonObject, context: ToolExecutionContext,
        owner: RepositoryNovelToolExecutor?, live: ComicCallBudget?
    ): AgentToolExecutionResult {
        val pid = resolveProjectId(args, context)
        val adapt = tool == NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER
        val explicitId = args.optionalStr("chapter_id").trim()
        val chapter = if (adapt && explicitId.isBlank()) null else resolveChapter(pid, args)
        if (adapt && chapter == null && context.approvedComicScope != null) {
            return errorResult("待覆盖的漫画话次已删除，原审批已失效")
        }
        if (!adapt && chapter == null) return errorResult("未找到目标漫画章节，请提供有效的 chapter_id 或 chapter_number")
        val number = chapter?.chapterNumber ?: args.int("chapter_number") ?: 1
        val target = if (tool == NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL ||
            (tool == NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY &&
                (args.optionalStr("panel_id").isNotBlank() || args.int("panel_index") != null))) {
            resolvePanel(requireNotNull(chapter), args).getOrThrow()
        } else null
        val panels = target?.let { listOf(it) } ?: chapter?.panels.orEmpty()
        fun imageVersions(items: List<ComicPanel>) = items.map { listOf(it.id, it.revision, it.imagePath, it.visualPrompt) }
        val version = imageVersions(panels)
        val chapterKey = chapter?.id ?: explicitId.ifBlank { "new:$number" }
        val canonical = JsonObject(args.toSortedMap())
        // Resolve selectors before billing. The first successful draw changes the image revision
        // even if a second call in the same turn addresses the same panel by a different selector.
        val targetKey = comicScope(pid, tool, chapterKey, target?.id, if (adapt) canonical else null)
        if (!context.claimComicTarget(targetKey)) return errorResult("该漫画操作已提交，已阻止重复调用")
        val image = repository?.resolveImageConfigForProject(pid)
        val script = if (adapt) resolveComicLlmSlot() else null
        val visionSlot = if (tool == NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY) resolveComicVisionSlot() else null
        val sourceEpisode = if (adapt && args.optionalStr("custom_text").isBlank()) {
            repository?.observeEpisodes(pid)?.first()?.singleOrNull { it.episodeNumber == number }
        } else null
        val characters = if (adapt) repository?.observeCharacters(pid)?.first().orEmpty().filter { it.projectId == pid } else emptyList()
        val scenes = if (adapt) repository?.observeScenes(pid)?.first().orEmpty().filter { it.projectId == pid } else emptyList()
        val scope = comicScope(pid, tool, chapterKey, chapter?.contentVersion, chapter?.createdAtMs, version, canonical,
            image?.modelName, image?.providerType, image?.baseUrl, script?.first, visionSlot?.first, sourceEpisode, characters, scenes)
        val mutation = adapt && chapter != null
        if (mutation && !context.consumeComicApproval(scope)) {
            return mutationPause(requireNotNull(chapter), scope, "覆盖漫画话次")
        }
        val resolvedArgs = if (chapter != null) JsonObject(args + buildJsonObject {
            put("chapter_id", chapter.id)
            put("chapter_number", number)
            if (target != null) put("panel_id", target.id)
        }) else args
        fun verifyChapter() {
            if (chapter == null && explicitId.isBlank()) return
            val current = comicBookStore.loadChapter(pid, chapter?.id ?: explicitId)
            check(if (chapter == null) current == null else current != null &&
                current.createdAtMs == chapter.createdAtMs && current.contentVersion == chapter.contentVersion &&
                current.panels == chapter.panels) { "漫画版本已变化，请重新确认" }
        }
        suspend fun perform(): AgentToolExecutionResult {
            live?.verify()
            verifyChapter()
            check(repository?.resolveImageConfigForProject(pid) == image) { "绘图模型已变更，请重新核价" }
            if (adapt) check(resolveComicLlmSlot() == script) { "编剧模型已变更，请重新核价" }
            if (tool == NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY) {
                check(resolveComicVisionSlot() == visionSlot) { "视觉模型已变更，请重新核价" }
            }
            val redraw = tool == NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL
            val prompt = if (redraw) {
                args.optionalStr("prompt_override").trim().ifBlank { target?.visualPrompt.orEmpty().trim() }
            } else null
            val identity = comicScope(targetKey, chapter?.createdAtMs, version, prompt)
            if (!context.claimComicOperation(identity)) return errorResult("该漫画版本已提交，已阻止重复调用")
            return when (tool) {
                NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER -> handleAdaptComicChapter(resolvedArgs, context, sourceEpisode, script, chapter, characters, scenes)
                NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS -> handleRenderComicPanels(resolvedArgs, context)
                NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL -> handleRegenerateComicPanel(resolvedArgs, context) { output ->
                    // The same request in the next planning turn sees the revision it just produced.
                    context.claimComicOperation(comicScope(targetKey, chapter?.createdAtMs, imageVersions(listOf(output)), output.visualPrompt.trim()))
                }
                else -> handleInspectComicQuality(resolvedArgs, context, visionSlot)
            }
        }
        val repo = repository ?: return perform()
        requireNotNull(owner) { "漫画付费操作需要预算执行器" }
        val imageCost = repo.estimateImageCallCostCny(checkNotNull(image))
        val estimate = when (tool) {
            NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER -> {
                val source = args.optionalStr("custom_text").ifBlank {
                    sourceEpisode?.sourceNovelText.orEmpty().ifBlank { sourceEpisode?.synopsis.orEmpty() }
                }
                if (script == null || !script.first.requiresApiKey || script.second.isBlank()) 0.0 else {
                    ComicScriptAdapter.splitLongChapterText(source).sumOf { text ->
                        val messages = ComicScriptAdapter.buildComicScriptMessages(args.optionalStr("title").ifBlank { sourceEpisode?.title.orEmpty() }, text,
                            characters = characters, scenes = scenes, targetPanelCount = args.int("target_panel_count"))
                        estimateModelRequestCny(messages.sumOf { it.content.orEmpty().length } + 256)
                    }
                }
            }
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS -> imageCost * 2 * panels.count { !it.isUsable() }
            NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL -> imageCost * 2
            else -> {
                val vision = if (visionSlot?.first?.requiresApiKey != true || visionSlot.second.isBlank()) 0.0 else panels.sumOf {
                    estimateModelRequestCny(it.visualPrompt.length + it.cameraAngle.length + it.sceneName.length + it.characterNames.sumOf { name -> name.length + 1 } + 512)
                }
                if (args.bool("auto_regenerate") == true) 2 * vision + imageCost * panels.size else vision
            }
        }
        val label = "第 $number 话 ${target?.let { "第 ${it.panelIndex + 1} 格" }.orEmpty()} $tool（含重试上限）"
        val result = owner.runBudgeted(pid, scope, tool, label, estimate, context, number) {
            val guard = requireNotNull(live).withSnapshot {
                if (adapt) verifyChapter()
                else check(repo.resolveImageConfigForProject(pid) == image) { "绘图模型已变更，请重新核价" }
            }
            withContext(guard) { perform() }
        }
        val approval = result.approvalRequest ?: return result
        val metadata = buildJsonObject {
            parseArgsObject(approval.metadataJson).forEach { (key, value) -> put(key, value) }
            put("chapter_id", chapterKey)
            target?.let { put("panel_id", it.id) }
            if (mutation) put("comic_scope", scope)
        }
        return result.copy(approvalRequest = approval.copy(metadataJson = metadata.toString()))
    }

    private fun handleListComicChapters(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapters = comicBookStore.listChapters(projectId)

        val payload = buildJsonObject {
            put("project_id", projectId)
            put("chapter_count", chapters.size)
            put(
                "chapters",
                buildJsonArray {
                    chapters.forEach { chapter ->
                        val summary = chapter.toSummary()
                        val pagePaths = chapter.pages.mapNotNull {
                            it.renderedPagePath.trim().takeIf(String::isNotEmpty)
                        }
                        add(
                            buildJsonObject {
                                put("chapter_id", summary.id)
                                put("chapter_number", summary.chapterNumber)
                                put("title", summary.title)
                                put("format", summary.format.name)
                                put("format_label", summary.format.label)
                                put("art_style", summary.artStyle.name)
                                put("art_style_label", summary.artStyle.label)
                                put("panel_count", summary.panelCount)
                                put("ready_panel_count", summary.readyPanelCount)
                                put(
                                    "failed_panel_count",
                                    chapter.panels.count { it.status == ComicPanelStatus.FAILED }
                                )
                                put(
                                    "exported_strip_paths",
                                    buildJsonArray {
                                        chapter.exportedStripPaths
                                            .filter { it.isNotBlank() }
                                            .forEach { add(JsonPrimitive(it)) }
                                    }
                                )
                                put(
                                    "exported_page_paths",
                                    buildJsonArray {
                                        pagePaths.forEach { add(JsonPrimitive(it)) }
                                    }
                                )
                                put("exported_pdf_path", chapter.exportedPdfPath)
                                put("exported_cbz_path", chapter.exportedCbzPath)
                                put("updated_at_ms", summary.updatedAtMs)
                            }
                        )
                    }
                }
            )
        }

        val totalPanels = chapters.sumOf { it.panels.size }
        val totalReady = chapters.sumOf { ch -> ch.panels.count { it.isUsable() } }
        val summaryText = if (chapters.isEmpty()) {
            "项目 $projectId 暂无已生成的漫画话次"
        } else {
            "项目 $projectId 共 ${chapters.size} 话漫画（已就绪 $totalReady/$totalPanels 格）"
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = summaryText,
            payloadJson = payload.toString()
        )
    }

    private fun handleGetComicChapter(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapter = resolveChapter(projectId, args)
            ?: return errorResult("未找到目标漫画章节，请提供有效的 chapter_id 或 chapter_number")

        val orderedPanels = chapter.panels.sortedBy { it.panelIndex }
        val orderedPages = chapter.pages.sortedBy { it.pageIndex }
        val readyCount = orderedPanels.count { it.isUsable() }
        val failedCount = orderedPanels.count { it.status == ComicPanelStatus.FAILED }

        val payload = buildJsonObject {
            put("project_id", chapter.projectId)
            put("chapter_id", chapter.id)
            put("chapter_number", chapter.chapterNumber)
            put("title", chapter.title)
            put("format", chapter.format.name)
            put("format_label", chapter.format.label)
            put("art_style", chapter.artStyle.name)
            put("art_style_label", chapter.artStyle.label)
            put("panel_count", orderedPanels.size)
            put("ready_panel_count", readyCount)
            put("failed_panel_count", failedCount)
            put("page_count", orderedPages.size)
            put(
                "exported_strip_paths",
                buildJsonArray {
                    chapter.exportedStripPaths
                        .filter { it.isNotBlank() }
                        .forEach { add(JsonPrimitive(it)) }
                }
            )
            put("exported_pdf_path", chapter.exportedPdfPath)
            put("exported_cbz_path", chapter.exportedCbzPath)
            put("created_at_ms", chapter.createdAtMs)
            put("updated_at_ms", chapter.updatedAtMs)
            put(
                "panels",
                buildJsonArray {
                    orderedPanels.forEach { panel ->
                        add(
                            buildJsonObject {
                                put("panel_id", panel.id)
                                put("panel_index", panel.panelIndex + 1)
                                put("page_index", panel.pageIndex + 1)
                                put("aspect", panel.aspect.name)
                                put("status", panel.status.name)
                                put("visual_prompt", panel.visualPrompt)
                                put("safe_zone_hint", panel.safeZoneHint)
                                put("camera_angle", panel.cameraAngle)
                                put("scene_name", panel.sceneName)
                                put(
                                    "character_names",
                                    buildJsonArray {
                                        panel.characterNames.forEach { add(JsonPrimitive(it)) }
                                    }
                                )
                                put("image_path", panel.imagePath)
                                put("rendered_path", panel.renderedPath)
                                put("revision", panel.revision)
                                put("quality_score", panel.qualityScore)
                                put("error_message", sanitizeMessage(panel.errorMessage))
                                put(
                                    "bubbles",
                                    buildJsonArray {
                                        panel.bubbles.forEach { b ->
                                            add(serializeBubble(b))
                                        }
                                    }
                                )
                            }
                        )
                    }
                }
            )
            put(
                "pages",
                buildJsonArray {
                    orderedPages.forEach { page ->
                        add(
                            buildJsonObject {
                                put("page_index", page.pageIndex + 1)
                                put("layout_template", page.layoutTemplate.name)
                                put("layout_template_label", page.layoutTemplate.label)
                                put(
                                    "panel_ids",
                                    buildJsonArray {
                                        page.panelIds.forEach { add(JsonPrimitive(it)) }
                                    }
                                )
                                put("rendered_page_path", page.renderedPagePath)
                            }
                        )
                    }
                }
            )
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = "已读取第 ${chapter.chapterNumber} 话《${chapter.title}》详情（共 ${orderedPanels.size} 格，已就绪 $readyCount 格，${orderedPages.size} 页）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleAdaptComicChapter(
        args: JsonObject,
        context: ToolExecutionContext,
        matchedEpisode: Episode?,
        resolvedLlm: Pair<AgentModelProfile, String>?,
        replaced: ComicChapter?,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapterNumber = args.int("chapter_number") ?: 1
        if (chapterNumber < 1) {
            return errorResult("参数校验失败：chapter_number 必须是大于等于 1 的整数")
        }

        val rawFormat = args.optionalStr("format")
        val format = if (rawFormat.isBlank()) {
            ComicFormat.WEBTOON_STRIP
        } else {
            parseComicFormat(rawFormat)
                ?: return errorResult("参数校验失败：不支持的漫画形态 '$rawFormat'，可选 webtoon_strip/条漫 或 manga_page/页漫")
        }

        val rawStyle = args.optionalStr("art_style")
        val artStyle = if (rawStyle.isBlank()) {
            ComicArtStyle.MANHWA_PAINTED
        } else {
            parseComicArtStyle(rawStyle)
                ?: return errorResult(
                    "参数校验失败：不支持的漫画画风 '$rawStyle'，可选 ANIME_CEL(日漫)/MANHWA_PAINTED(韩漫)/" +
                        "GUOFENG_INK(国风)/BW_MANGA_TONE(黑白)/AMERICAN_COMIC(美漫)/CINEMATIC_REALISM(写实)"
                )
        }

        val customText = args.optionalStr("custom_text").trim()
        val customTitle = args.optionalStr("title").trim()
        val explicitChapterId = args.optionalStr("chapter_id").trim()

        val chapterText = customText.ifBlank {
            val ep = matchedEpisode
            ep?.sourceNovelText?.trim().orEmpty().ifBlank { ep?.synopsis?.trim().orEmpty() }
        }
        if (chapterText.isBlank()) {
            return errorResult(
                "未找到可用于改编的第 $chapterNumber 章小说正文；请传入 custom_text 或先导入对应章节原著"
            )
        }

        val resolvedTitle = customTitle
            .ifBlank { matchedEpisode?.title?.trim().orEmpty() }
            .ifBlank { "第 $chapterNumber 话" }
        val resolvedChapterId = explicitChapterId.ifBlank { "comic_ch_${chapterNumber}_${UUID.randomUUID()}" }
        validateSafeIdentifier(projectId, "project_id")
        validateSafeIdentifier(resolvedChapterId, "chapter_id")

        args.int("target_panel_count")?.let { require(it in 4..36) { "target_panel_count 必须为 4 到 36" } }

        context.onStatusUpdate(
            "正在将第 $chapterNumber 话《$resolvedTitle》改编为${artStyle.label}${format.label}分镜..."
        )

        currentCoroutineContext()[ComicCallBudget]?.verify()
        // The store protects media referenced by another chapter when the original is removed.
        val backup = replaced?.let { previous ->
            comicBookStore.saveChapter(previous.copy(
                id = "backup_${UUID.randomUUID()}", title = "${previous.title}（改编前备份）",
                panels = previous.panels.map { it.copy(renderedPath = "") },
                pages = previous.pages.map { it.copy(renderedPagePath = "") },
                exportedStripPaths = emptyList(), exportedPdfPath = "", exportedCbzPath = "", exportedCoverPath = "", exportedVersion = null
            ))
        }
        val chapter = comicGenerationPipeline.adaptChapter(
            projectId = projectId,
            chapterId = resolvedChapterId,
            chapterTitle = resolvedTitle,
            chapterText = chapterText,
            artStyle = artStyle,
            format = format,
            characters = characters,
            scenes = scenes,
            llmProfile = resolvedLlm?.first,
            apiKey = resolvedLlm?.second.orEmpty(),
            chapterNumber = chapterNumber,
            targetPanelCount = args.int("target_panel_count") ?: 0
        )

        val previewPanels = chapter.panels.sortedBy { it.panelIndex }.take(3)
        val payload = buildJsonObject {
            if (backup != null) put("backup_chapter_id", backup.id)
            put("project_id", chapter.projectId)
            put("chapter_id", chapter.id)
            put("chapter_number", chapter.chapterNumber)
            put("title", chapter.title)
            put("format", chapter.format.name)
            put("format_label", chapter.format.label)
            put("art_style", chapter.artStyle.name)
            put("art_style_label", chapter.artStyle.label)
            put("panel_count", chapter.panels.size)
            put("page_count", chapter.pages.size)
            put("truncated", chapter.truncated)
            put("processed_chars", chapter.processedChars)
            chapter.fidelityReport?.let { fidelity ->
                put(
                    "fidelity_report",
                    buildJsonObject {
                        put("total_novel_dialogues", fidelity.totalNovelDialogues)
                        put("covered_dialogues", fidelity.coveredDialogues)
                        put("coverage_ratio", fidelity.coverageRatio)
                        put(
                            "missing_snippets",
                            buildJsonArray {
                                fidelity.missingSnippets.forEach { add(JsonPrimitive(it)) }
                            }
                        )
                    }
                )
            }
            put(
                "preview_panels",
                buildJsonArray {
                    previewPanels.forEach { panel ->
                        add(
                            buildJsonObject {
                                put("panel_id", panel.id)
                                put("panel_index", panel.panelIndex + 1)
                                put("aspect", panel.aspect.name)
                                put("camera_angle", panel.cameraAngle)
                                put("visual_prompt", panel.visualPrompt)
                                put("bubble_count", panel.bubbles.size)
                                put(
                                    "bubbles",
                                    buildJsonArray {
                                        panel.bubbles.forEach { bubble ->
                                            add(
                                                buildJsonObject {
                                                    put("speaker", bubble.speaker)
                                                    put("text", bubble.text)
                                                    put("type", bubble.type.name)
                                                    put("anchor", bubble.anchor.name)
                                                }
                                            )
                                        }
                                    }
                                )
                            }
                        )
                    }
                }
            )
        }

        val adaptationNotes = buildList {
            if (backup != null) add("原稿已保存为《${backup.title}》")
            if (chapter.truncated) add("原文过长已截断处理（前 ${chapter.processedChars} 字）")
            chapter.fidelityReport?.let { report ->
                if (report.missingSnippets.isNotEmpty()) {
                    add("对白覆盖 ${report.coveredDialogues}/${report.totalNovelDialogues}，${report.missingSnippets.size} 条对白待补充")
                }
            }
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = buildString {
                append("已将第 ${chapter.chapterNumber} 话《${chapter.title}》改编为${chapter.artStyle.label}${chapter.format.label}分镜（共 ${chapter.panels.size} 格）")
                if (adaptationNotes.isNotEmpty()) {
                    append("；")
                    append(adaptationNotes.joinToString("，"))
                }
            },
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleRenderComicPanels(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapter = resolveChapter(projectId, args)
            ?: return errorResult("未找到目标漫画章节，请提供有效的 chapter_id 或 chapter_number")

        val requestedConcurrency = args.int("max_concurrency")
        if (requestedConcurrency != null && requestedConcurrency < 1) {
            return errorResult("参数校验失败：max_concurrency 必须是大于等于 1 的整数")
        }
        val maxConcurrency = (requestedConcurrency ?: 2).coerceIn(1, 4)

        val portraitMap = loadCharacterPortraitMap(args, context)
        context.onStatusUpdate("正在绘制《${chapter.title}》漫画分格（共 ${chapter.panels.size} 格）...")

        val rendered = comicGenerationPipeline.renderChapterPanels(
            projectId = projectId,
            chapterId = chapter.id,
            characterPortraitMap = portraitMap,
            onProgress = { completed, total, _ ->
                context.onStatusUpdate("正在绘制《${chapter.title}》漫画分格 ($completed/$total)...")
            },
            maxConcurrency = maxConcurrency
        )

        val orderedPanels = rendered.panels.sortedBy { it.panelIndex }
        val (readyPanels, failedPanels) = orderedPanels.partition { it.isUsable() }
        val previewArtifacts = readyPanels
            .mapNotNull { it.imagePath.trim().takeIf(String::isNotEmpty) }
            .take(4)

        val payload = buildJsonObject {
            put("project_id", rendered.projectId)
            put("chapter_id", rendered.id)
            put("chapter_number", rendered.chapterNumber)
            put("title", rendered.title)
            put("total_panels", orderedPanels.size)
            put("preview_panels", buildJsonArray {
                readyPanels.take(4).forEach { panel -> add(buildJsonObject {
                    put("panel_id", panel.id)
                    put("panel_index", panel.panelIndex + 1)
                    put("image_path", panel.imagePath)
                }) }
            })
            put("ready_panel_count", readyPanels.size)
            put("failed_panel_count", failedPanels.size)
            put(
                "failed_panel_ids",
                buildJsonArray {
                    failedPanels.forEach { add(JsonPrimitive(it.id)) }
                }
            )
            put(
                "preview_artifact_paths",
                buildJsonArray {
                    previewArtifacts.forEach { add(JsonPrimitive(it)) }
                }
            )
        }

        val allFailed = readyPanels.isEmpty()
        val summaryText = if (failedPanels.isEmpty()) {
            "《${rendered.title}》漫画分格绘制完成：已就绪 ${readyPanels.size}/${orderedPanels.size} 格"
        } else {
            "《${rendered.title}》漫画分格绘制结束：已就绪 ${readyPanels.size}/${orderedPanels.size} 格，失败 ${failedPanels.size} 格"
        }

        return AgentToolExecutionResult(
            ok = !allFailed,
            summary = summaryText,
            payloadJson = payload.toString(),
            artifactPaths = previewArtifacts
        )
    }

    private fun handleEditComicPanelBubbles(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapter = resolveChapter(projectId, args)
            ?: return errorResult("未找到目标漫画章节，请提供有效的 chapter_id 或 chapter_number")

        val panel = resolvePanel(chapter, args).getOrElse { err ->
            return errorResult(err.message.orEmpty().ifBlank { "未找到目标分格" })
        }

        val bubblesElement = args["bubbles"]
            ?: return errorResult("参数校验失败：edit_comic_panel_bubbles 需要 bubbles 数组")
        val bubblesArray = bubblesElement as? JsonArray
            ?: return errorResult("参数校验失败：bubbles 必须是 JSON 数组")

        val parsedBubbles = bubblesArray.mapIndexed { idx, elem ->
            val obj = elem as? JsonObject
                ?: return errorResult("参数校验失败：bubbles[$idx] 必须是 JSON 对象")

            val text = obj.optionalStr("text").trim()
            if (text.isEmpty()) {
                return errorResult("参数校验失败：bubbles[$idx].text 不能为空")
            }
            val speaker = obj.optionalStr("speaker").trim()

            val rawType = obj.optionalStr("type").trim()
            val bubbleType = if (rawType.isEmpty()) {
                ComicBubbleType.SPEECH
            } else {
                parseBubbleType(rawType)
                    ?: return errorResult("参数校验失败：bubbles[$idx].type '$rawType' 无效")
            }

            val rawNormX = obj.optionalUnitCoord("normalized_x", "bubbles[$idx].normalized_x")
            val rawNormY = obj.optionalUnitCoord("normalized_y", "bubbles[$idx].normalized_y")
            val rawTailX = obj.optionalUnitCoord("tail_toward_x", "bubbles[$idx].tail_toward_x")
            val rawTailY = obj.optionalUnitCoord("tail_toward_y", "bubbles[$idx].tail_toward_y")

            val rawAnchor = obj.optionalStr("anchor").trim()
            val bubbleAnchor = if (rawAnchor.isEmpty()) {
                if (rawNormX != null || rawNormY != null) {
                    ComicBubbleAnchor.CUSTOM
                } else {
                    ComicBubbleAnchor.TOP_LEFT
                }
            } else {
                parseBubbleAnchor(rawAnchor)
                    ?: return errorResult("参数校验失败：bubbles[$idx].anchor '$rawAnchor' 无效")
            }

            val fontScaleDouble = obj.optionalDouble("font_scale") ?: 1.0
            if (!fontScaleDouble.isFinite() || fontScaleDouble <= 0.0) {
                return errorResult("参数校验失败：bubbles[$idx].font_scale 必须是正数")
            }
            val fontScale = fontScaleDouble.toFloat().coerceIn(0.5f, 2.0f)

            val bubbleId = obj.optionalStr("id").trim().ifBlank { "${panel.id}_b${idx + 1}" }
            ComicSpeechBubble(
                id = bubbleId,
                speaker = speaker,
                text = text,
                type = bubbleType,
                anchor = bubbleAnchor,
                normalizedX = rawNormX ?: bubbleAnchor.defaultX,
                normalizedY = rawNormY ?: bubbleAnchor.defaultY,
                tailTowardX = rawTailX,
                tailTowardY = rawTailY,
                fontScale = fontScale
            )
        }

        val bubblesUpdated = comicBookStore.updatePanelBubbles(
            projectId = projectId,
            chapterId = chapter.id,
            panelId = panel.id,
            bubbles = parsedBubbles, expectedChapter = chapter
        ) ?: return errorResult("更新分格气泡失败：未找到章节 ${chapter.id} 或分格 ${panel.id}")

        val updatedChapter = bubblesUpdated
        val needsPageCacheClear = chapter.pages.any { page ->
            panel.id in page.panelIds && page.renderedPagePath.isNotBlank() &&
                updatedChapter.pages.none { it.renderedPagePath == page.renderedPagePath }
        }

        val updatedPanel = updatedChapter.panels.first { it.id == panel.id }
        val payload = buildJsonObject {
            put("project_id", updatedChapter.projectId)
            put("chapter_id", updatedChapter.id)
            put("chapter_number", updatedChapter.chapterNumber)
            put("title", updatedChapter.title)
            put("panel_id", updatedPanel.id)
            put("panel_index", updatedPanel.panelIndex + 1)
            put("bubble_count", updatedPanel.bubbles.size)
            put("api_cost_cny", 0.0)
            put("page_cache_invalidated", needsPageCacheClear)
            put(
                "bubbles",
                buildJsonArray {
                    updatedPanel.bubbles.forEach { b ->
                        add(serializeBubble(b))
                    }
                }
            )
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = "已本地即时更新《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格气泡（共 ${updatedPanel.bubbles.size} 条，0 API 费用）",
            payloadJson = payload.toString(),
            costDeltaCny = 0.0
        )
    }

    private suspend fun handleRegenerateComicPanel(
        args: JsonObject,
        context: ToolExecutionContext,
        onRedrawn: (ComicPanel) -> Unit
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapter = resolveChapter(projectId, args)
            ?: return errorResult("未找到目标漫画章节，请提供有效的 chapter_id 或 chapter_number")

        val panel = resolvePanel(chapter, args).getOrElse { err ->
            return errorResult(err.message.orEmpty().ifBlank { "未找到目标分格" })
        }

        val promptOverride = args.optionalStr("prompt_override").trim().ifBlank { null }
        val portraitMap = loadCharacterPortraitMap(args, context)

        context.onStatusUpdate("正在定点重绘《${chapter.title}》第 ${panel.panelIndex + 1} 格...")

        val updatedChapter = comicGenerationPipeline.regenerateSinglePanel(
            projectId = projectId,
            chapterId = chapter.id,
            panelId = panel.id,
            promptOverride = promptOverride,
            characterPortraitMap = portraitMap
        )

        val updatedPanel = updatedChapter.panels.first { it.id == panel.id }
        val succeeded = updatedPanel.isUsable() && updatedPanel.revision > panel.revision && updatedPanel.failureReason.isBlank()
        if (succeeded) onRedrawn(updatedPanel)

        val payload = buildJsonObject {
            put("project_id", updatedChapter.projectId)
            put("chapter_id", updatedChapter.id)
            put("chapter_number", updatedChapter.chapterNumber)
            put("title", updatedChapter.title)
            put("panel_id", updatedPanel.id)
            put("panel_index", updatedPanel.panelIndex + 1)
            put("revision", updatedPanel.revision)
            put("status", updatedPanel.status.name)
            put("visual_prompt", updatedPanel.visualPrompt)
            put("image_path", updatedPanel.imagePath)
            put("redraw_succeeded", succeeded)
            put("prompt_override_applied", succeeded && promptOverride != null)
            if (!succeeded) put("error", sanitizeMessage(updatedPanel.failureReason.ifBlank { updatedPanel.errorMessage }.ifBlank { "未生成新图片" }))
        }

        val summaryText = if (succeeded) {
            "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格重绘完成（revision=${updatedPanel.revision}）"
        } else {
            val reason = sanitizeMessage(updatedPanel.failureReason.ifBlank { updatedPanel.errorMessage }.ifBlank { "单格重绘失败" })
            "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格重绘失败：$reason"
        }

        return AgentToolExecutionResult(
            ok = succeeded,
            summary = summaryText,
            payloadJson = payload.toString(),
            artifactPaths = if (succeeded) listOf(updatedPanel.imagePath) else emptyList()
        )
    }

    private suspend fun handleInspectComicQuality(
        args: JsonObject,
        context: ToolExecutionContext,
        visionSlot: Pair<AgentModelProfile, String>?
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        var chapter = resolveChapter(projectId, args)
            ?: return errorResult("未找到目标漫画章节，请提供有效的 chapter_id 或 chapter_number")

        val hasPanelFilter = args.optionalStr("panel_id").trim().isNotEmpty() || args.int("panel_index") != null
        val targetPanels = if (hasPanelFilter) {
            val panel = resolvePanel(chapter, args).getOrElse { err ->
                return errorResult(err.message.orEmpty().ifBlank { "未找到目标分格" })
            }
            listOf(panel)
        } else {
            chapter.panels.sortedBy { it.panelIndex }
        }

        if (targetPanels.isEmpty()) {
            return errorResult("章节《${chapter.title}》暂无可供质检的分格")
        }

        val autoRegenerate = args.bool("auto_regenerate") ?: false
        val gate = qualityGate ?: ComicQualityGate(llmBackend = null)
        val visionProfile = visionSlot?.first
        val visionApiKey = visionSlot?.second.orEmpty()

        context.onStatusUpdate("正在对《${chapter.title}》执行漫画分格质量门禁检查（共 ${targetPanels.size} 格）...")

        val reportByPanelId = linkedMapOf<String, ComicPanelQualityReport>()
        for (panel in targetPanels) {
            val report = gate.inspectPanel(
                panel = panel,
                artStyle = chapter.artStyle,
                visionProfile = visionProfile,
                apiKey = visionApiKey,
                visionCall = comicGenerationPipeline.visionCall(projectId, chapter.id) {
                    val live = comicBookStore.loadChapter(projectId, chapter.id)
                    if (live == null || live.createdAtMs != chapter.createdAtMs || live.artStyle != chapter.artStyle ||
                        live.panels.singleOrNull { it.id == panel.id } != panel) throw CancellationException("质检前分格已变更")
                }
            )
            reportByPanelId[panel.id] = report
        }

        // 先将初检得分持久化至 ComicChapter
        chapter = persistQualityScores(chapter, reportByPanelId)

        val retriedPanelIds = linkedSetOf<String>()
        val regeneratedPanelIds = mutableListOf<String>()
        val regeneratedArtifacts = mutableListOf<String>()

        if (autoRegenerate) {
            val failedInitial = reportByPanelId.values.filter {
                !it.passed && it.status != ComicQualityStatus.VISION_ERROR && it.suggestedPromptFix.isNotBlank()
            }
            if (failedInitial.isNotEmpty()) {
                val portraitMap = loadCharacterPortraitMap(args, context)
                for (failedReport in failedInitial) {
                    // 每格严格上限 1 次自动重绘
                    if (!retriedPanelIds.add(failedReport.panelId)) continue
                    val currentPanel = chapter.panels.firstOrNull { it.id == failedReport.panelId } ?: continue
                    val promptOverride = buildPromptOverrideWithFix(
                        originalPrompt = currentPanel.visualPrompt,
                        suggestedFix = failedReport.suggestedPromptFix
                    )
                    context.onStatusUpdate(
                        "正在自动返修《${chapter.title}》第 ${currentPanel.panelIndex + 1} 格..."
                    )
                    check(comicBookStore.loadChapter(projectId, chapter.id)?.panels?.singleOrNull { it.id == currentPanel.id } == currentPanel) {
                        "返修前分格已变更，请重新质检"
                    }
                    chapter = comicGenerationPipeline.regenerateSinglePanel(
                        projectId = projectId,
                        chapterId = chapter.id,
                        panelId = currentPanel.id,
                        promptOverride = promptOverride,
                        characterPortraitMap = portraitMap,
                        qualityGate = gate, qualityLlmProfile = visionProfile, qualityApiKey = visionApiKey,
                        repairOf = currentPanel,
                        maxRetriesPerPanel = 0
                    )
                    val regeneratedPanel = chapter.panels.firstOrNull { it.id == currentPanel.id }
                    regeneratedPanel?.recheckResult?.let { reportByPanelId[currentPanel.id] = it }
                    if (regeneratedPanel != null && regeneratedPanel.revision > currentPanel.revision &&
                        regeneratedPanel.failureReason.isBlank() && regeneratedPanel.isUsable()) {
                        regeneratedPanelIds += currentPanel.id
                        regeneratedArtifacts += regeneratedPanel.imagePath
                    }
                }
            }
        }

        val finalReports = targetPanels.mapNotNull { reportByPanelId[it.id] }
        val passedCount = finalReports.count { it.status == ComicQualityStatus.VISION_PASSED && it.passed }
        val localCount = finalReports.count { it.status == ComicQualityStatus.LOCAL_ONLY }
        val visionErrors = finalReports.count { it.status == ComicQualityStatus.VISION_ERROR }
        val failedReports = finalReports.filterNot { it.passed }
        val allPassed = finalReports.isNotEmpty() && passedCount == finalReports.size
        val averageScore = if (finalReports.isEmpty()) {
            0
        } else {
            (finalReports.sumOf { it.score }.toDouble() / finalReports.size).roundToInt()
        }

        val payload = buildJsonObject {
            put("project_id", chapter.projectId)
            put("chapter_id", chapter.id)
            put("chapter_number", chapter.chapterNumber)
            put("title", chapter.title)
            put("passed", allPassed)
            put("inspected_panels", finalReports.size)
            put("passed_panels", passedCount)
            put("local_only_count", localCount)
            put("vision_error_count", visionErrors)
            put("vision_failed_count", finalReports.count { it.status == ComicQualityStatus.VISION_FAILED })
            put("not_checked_count", finalReports.count { it.status == ComicQualityStatus.NOT_CHECKED })
            put("failed_panel_count", failedReports.size)
            put("average_score", averageScore)
            put("auto_regenerate", autoRegenerate)
            put("repair_attempted_panel_ids", buildJsonArray { retriedPanelIds.forEach { add(JsonPrimitive(it)) } })
            put(
                "regenerated_panel_ids",
                buildJsonArray {
                    regeneratedPanelIds.forEach { add(JsonPrimitive(it)) }
                }
            )
            put(
                "failed_panels",
                buildJsonArray {
                    failedReports.forEach { report ->
                        add(serializeQualityReport(report))
                    }
                }
            )
            put(
                "reports",
                buildJsonArray {
                    finalReports.forEach { report ->
                        add(serializeQualityReport(report))
                    }
                }
            )
        }

        val regenSuffix = if (retriedPanelIds.isNotEmpty()) {
            "，尝试返修 ${retriedPanelIds.size} 格，生成新图 ${regeneratedArtifacts.size} 格"
        } else {
            ""
        }
        val summaryText = if (allPassed) {
            "《${chapter.title}》漫画质检通过（${passedCount}/${finalReports.size} 格通过，平均分 $averageScore$regenSuffix）"
        } else {
            "《${chapter.title}》漫画质检完成：视觉通过 ${passedCount}/${finalReports.size} 格，仅本地 $localCount 格，视觉异常 $visionErrors 格，未通过 ${failedReports.size} 格（平均分 $averageScore$regenSuffix）"
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = summaryText,
            payloadJson = payload.toString(),
            artifactPaths = regeneratedArtifacts.distinct()
        )
    }

    private suspend fun handleEditComicStructure(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapter = resolveChapter(projectId, args)
            ?: return errorResult("未找到目标漫画章节，请提供有效的 chapter_id 或 chapter_number")

        val action = args.optionalStr("action").trim().lowercase(Locale.ROOT)
        if (action.isEmpty()) {
            return errorResult(
                "参数校验失败：edit_comic_structure 需要 action（rename_chapter / delete_panel / reorder_panels / update_page_layout）"
            )
        }

        return when (action) {
            "rename_chapter" -> handleRenameChapterStructure(chapter, args)
            "delete_panel" -> {
                val panel = resolvePanel(chapter, args).getOrThrow()
                val scope = comicScope(projectId, chapter.id, chapter.createdAtMs, chapter.contentVersion, action, panel)
                if (!context.consumeComicApproval(scope)) return mutationPause(chapter, scope, "删除第 ${panel.panelIndex + 1} 格")
                currentCoroutineContext()[ComicCallBudget]?.verify()
                handleDeletePanelStructure(chapter, args)
            }
            "reorder_panels" -> handleReorderPanelsStructure(chapter, args)
            "update_page_layout" -> handleUpdatePageLayoutStructure(chapter, args)
            else -> errorResult(
                "参数校验失败：不支持的 action '$action'，可选 rename_chapter / delete_panel / reorder_panels / update_page_layout"
            )
        }
    }

    private fun handleRenameChapterStructure(
        chapter: ComicChapter,
        args: JsonObject
    ): AgentToolExecutionResult {
        val newTitle = args.optionalStr("new_title").trim()
            .ifBlank { args.optionalStr("title").trim() }
        if (newTitle.isEmpty()) {
            return errorResult("参数校验失败：rename_chapter 需要非空的 new_title")
        }

        val updated = checkNotNull(comicBookStore.renameChapter(chapter.projectId, chapter.id, newTitle, chapter)) { "漫画或分格已删除" }

        val payload = buildJsonObject {
            put("project_id", updated.projectId)
            put("chapter_id", updated.id)
            put("chapter_number", updated.chapterNumber)
            put("action", "rename_chapter")
            put("old_title", chapter.title)
            put("title", updated.title)
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = "已将漫画话次 ${updated.id} 重命名为《${updated.title}》",
            payloadJson = payload.toString()
        )
    }

    private fun handleDeletePanelStructure(
        chapter: ComicChapter,
        args: JsonObject
    ): AgentToolExecutionResult {
        val targetPanel = resolvePanel(chapter, args).getOrElse { err ->
            return errorResult(err.message.orEmpty().ifBlank { "未找到待删除分格" })
        }

        val updated = checkNotNull(
            comicBookStore.deletePanel(
                chapter.projectId,
                chapter.id,
                targetPanel.id,
                expectedChapter = chapter
            )
        ) { "漫画或分格已删除" }

        val payload = buildJsonObject {
            put("project_id", updated.projectId)
            put("chapter_id", updated.id)
            put("action", "delete_panel")
            put("deleted_panel_id", targetPanel.id)
            put("remaining_panel_count", updated.panels.size)
            put("page_count", updated.pages.size)
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = "已删除《${updated.title}》分格 ${targetPanel.id}（剩余 ${updated.panels.size} 格，${updated.pages.size} 页）",
            payloadJson = payload.toString()
        )
    }

    private fun handleReorderPanelsStructure(
        chapter: ComicChapter,
        args: JsonObject
    ): AgentToolExecutionResult {
        val orderElem = args["panel_order"]
            ?: return errorResult("参数校验失败：reorder_panels 需要 panel_order 数组")
        val orderArray = orderElem as? JsonArray
            ?: return errorResult("参数校验失败：panel_order 必须是字符串数组")

        val requestedOrder = orderArray.mapIndexed { idx, elem ->
            val prim = elem as? JsonPrimitive
            if (prim == null || !prim.isString || prim.content.trim().isEmpty()) {
                return errorResult("参数校验失败：panel_order[$idx] 必须是非空字符串")
            }
            prim.content.trim()
        }

        val existingIds = chapter.panels.map { it.id }
        if (requestedOrder.size != existingIds.size ||
            requestedOrder.toSet() != existingIds.toSet()
        ) {
            return errorResult(
                "参数校验失败：panel_order 必须与当前章节全部分格 ID 一一对应（当前共 ${existingIds.size} 格）"
            )
        }

        val updated = checkNotNull(comicBookStore.reorderPanels(chapter.projectId, chapter.id, requestedOrder, chapter)) { "漫画或分格已删除" }

        val payload = buildJsonObject {
            put("project_id", updated.projectId)
            put("chapter_id", updated.id)
            put("action", "reorder_panels")
            put("panel_count", updated.panels.size)
            put(
                "panel_order",
                buildJsonArray {
                    updated.panels.sortedBy { it.panelIndex }.forEach { add(JsonPrimitive(it.id)) }
                }
            )
            put("page_count", updated.pages.size)
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = "已重排《${updated.title}》共 ${updated.panels.size} 格分镜顺序并清理过期页漫缓存",
            payloadJson = payload.toString()
        )
    }

    private fun handleUpdatePageLayoutStructure(
        chapter: ComicChapter,
        args: JsonObject
    ): AgentToolExecutionResult {
        val pageIndex1Based = args.int("page_index")
            ?: return errorResult("参数校验失败：update_page_layout 需要 1-based page_index")
        val rawTemplate = args.optionalStr("layout_template").trim()
        val template = parsePageLayoutTemplate(rawTemplate)
            ?: return errorResult(
                "参数校验失败：不支持的页面布局模板 '$rawTemplate'，可选 " +
                    ComicPageLayoutTemplate.entries.joinToString("/") { it.name }
            )

        val basePages = if (chapter.pages.isNotEmpty()) {
            chapter.pages.sortedBy { it.pageIndex }
        } else {
            ComicScriptAdapter.autoAssignPages(chapter.panels.sortedBy { it.panelIndex }, chapter.format)
        }
        if (pageIndex1Based !in 1..basePages.size) {
            return errorResult("参数校验失败：page_index=$pageIndex1Based 越界，当前章节共有 ${basePages.size} 页（1-based）")
        }

        val targetIdx = pageIndex1Based - 1
        val updated = checkNotNull(comicBookStore.updatePageLayout(chapter.projectId, chapter.id, basePages[targetIdx].pageIndex, template, chapter)) { "漫画或分格已删除" }

        val payload = buildJsonObject {
            put("project_id", updated.projectId)
            put("chapter_id", updated.id)
            put("action", "update_page_layout")
            put("page_index", pageIndex1Based)
            put("layout_template", template.name)
            put("layout_template_label", template.label)
            put("rendered_page_path", "")
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = "已将《${updated.title}》第 $pageIndex1Based 页布局更新为${template.label}（${template.name}）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleDeleteComicChapter(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        validateSafeIdentifier(projectId, "project_id")

        val explicitChapterId = args.optionalStr("chapter_id").trim()
        val chapterNumber = args.int("chapter_number")
        if (explicitChapterId.isEmpty() && chapterNumber == null) {
            return errorResult("参数校验失败：delete_comic_chapter 需要 chapter_id 或 chapter_number")
        }
        if (explicitChapterId.isNotEmpty()) {
            validateSafeIdentifier(explicitChapterId, "chapter_id")
        }
        if (chapterNumber != null && chapterNumber < 1) {
            return errorResult("参数校验失败：chapter_number 必须是大于等于 1 的整数")
        }

        val existing = resolveChapter(projectId, args)
            ?: return errorResult("未找到目标漫画章节，无法删除")
        validateSafeIdentifier(existing.id, "chapter_id")

        val scope = comicScope(projectId, NovelAgentComicTools.TOOL_DELETE_COMIC_CHAPTER, existing.id, existing.createdAtMs, existing.contentVersion, existing.panels)
        if (!context.consumeComicApproval(scope)) return mutationPause(existing, scope, "永久删除漫画话次")
        val protectedPaths = repository?.comicDeletionProtectedPaths().orEmpty()
        currentCoroutineContext()[ComicCallBudget]?.verify()
        val deleted = comicBookStore.deleteChapter(
            projectId = projectId,
            chapterId = existing.id,
            protectedPaths = protectedPaths,
            expectedChapter = existing
        )
        if (!deleted) {
            return errorResult("删除漫画章节失败：${existing.id}")
        }

        val payload = buildJsonObject {
            put("project_id", projectId)
            put("chapter_id", existing.id)
            put("chapter_number", existing.chapterNumber)
            put("title", existing.title)
            put("deleted", true)
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = "已删除第 ${existing.chapterNumber} 话《${existing.title}》（${existing.id}）",
            payloadJson = payload.toString()
        )
    }

    private suspend fun handleExportComicChapter(
        args: JsonObject,
        context: ToolExecutionContext
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapter = resolveChapter(projectId, args)
            ?: return errorResult("未找到目标漫画章节，请提供有效的 chapter_id 或 chapter_number")

        val exportPdf = args.bool("export_pdf") ?: false
        val exportCbz = args.bool("export_cbz") ?: false

        context.onStatusUpdate("正在排版合成《${chapter.title}》漫画成品...")

        val exported = comicGenerationPipeline.composeAndExportChapter(
            projectId = projectId,
            chapterId = chapter.id,
            exportPdf = exportPdf,
            exportCbz = exportCbz
        )

        check(exported.contentVersion == exported.exportedVersion && (!exportPdf || exported.exportedPdfPath.isNotBlank()) &&
            (!exportCbz || exported.exportedCbzPath.isNotBlank())) { "未生成所请求的当前版本成品" }
        val stripPaths = exported.exportedStripPaths.map { it.trim() }.filter { it.isNotEmpty() }
        val pagePaths = exported.pages.sortedBy { it.pageIndex }.mapNotNull { it.renderedPagePath.trim().takeIf(String::isNotEmpty) }
        val pdfPath = exported.exportedPdfPath.trim()
        val cbzPath = exported.exportedCbzPath.trim()

        val allArtifactPaths = exported.exportPaths().distinct()

        val payload = buildJsonObject {
            put("project_id", exported.projectId)
            put("chapter_id", exported.id)
            put("chapter_number", exported.chapterNumber)
            put("title", exported.title)
            put("format", exported.format.name)
            put("exported_cover_path", exported.exportedCoverPath)
            put(
                "exported_strip_paths",
                buildJsonArray { stripPaths.forEach { add(JsonPrimitive(it)) } }
            )
            put(
                "exported_page_paths",
                buildJsonArray { pagePaths.forEach { add(JsonPrimitive(it)) } }
            )
            put("exported_pdf_path", pdfPath)
            put("exported_cbz_path", cbzPath)
            put(
                "artifact_paths",
                buildJsonArray { allArtifactPaths.forEach { add(JsonPrimitive(it)) } }
            )
        }

        val summaryParts = mutableListOf<String>()
        if (stripPaths.isNotEmpty()) summaryParts += "${stripPaths.size} 张条漫长图"
        if (pagePaths.isNotEmpty()) summaryParts += "${pagePaths.size} 张页漫分页"
        if (pdfPath.isNotEmpty()) summaryParts += "PDF 漫画书"
        if (cbzPath.isNotEmpty()) summaryParts += "CBZ 漫画包"
        if (allArtifactPaths.isEmpty()) {
            return errorResult("《${exported.title}》暂无可导出的漫画产物，请先渲染分格后再导出")
        }

        val summaryDetail = summaryParts.joinToString("、")

        return AgentToolExecutionResult(
            ok = true,
            summary = "《${exported.title}》漫画排版导出完成：$summaryDetail",
            payloadJson = payload.toString(),
            artifactPaths = allArtifactPaths
        )
    }

    private suspend fun persistQualityScores(
        chapter: ComicChapter,
        reportByPanelId: Map<String, ComicPanelQualityReport>
    ): ComicChapter {
        var live = chapter
        for (expected in chapter.panels) {
            val report = reportByPanelId[expected.id] ?: continue
            currentCoroutineContext()[ComicCallBudget]?.verify()
            live = checkNotNull(comicBookStore.updatePanel(chapter.projectId, chapter.id, expected.id) { panel ->
                check(panel == expected) { "质检期间分格已修改，请重新质检" }
                panel.copy(qualityScore = report.score, qualityStatus = report.status, recheckResult = null)
            }) { "质检期间漫画或分格已删除" }
        }
        return live
    }

    private fun serializeBubble(b: ComicSpeechBubble): JsonObject = buildJsonObject {
        put("id", b.id)
        put("speaker", b.speaker)
        put("text", b.text)
        put("type", b.type.name)
        put("anchor", b.anchor.name)
        put("normalized_x", b.normalizedX.toDouble())
        put("normalized_y", b.normalizedY.toDouble())
        b.tailTowardX?.let { put("tail_toward_x", it.toDouble()) }
        b.tailTowardY?.let { put("tail_toward_y", it.toDouble()) }
        put("font_scale", b.fontScale.toDouble())
    }

    private fun serializeQualityReport(report: ComicPanelQualityReport): JsonObject = buildJsonObject {
        put("panel_id", report.panelId)
        put("panel_index", report.panelIndex + 1)
        put("passed", report.passed)
        put("quality_status", report.status.name)
        put("used_vision_backend", report.usedVisionBackend)
        put("score", report.score)
        put("summary", sanitizeMessage(report.summary))
        put(
            "issues",
            buildJsonArray {
                report.issues.forEach { add(JsonPrimitive(sanitizeMessage(it))) }
            }
        )
        put("suggested_prompt_fix", sanitizeMessage(report.suggestedPromptFix))
    }

    private fun buildPromptOverrideWithFix(
        originalPrompt: String,
        suggestedFix: String
    ): String? {
        val fix = suggestedFix.trim()
        val base = originalPrompt.trim()
        return when {
            fix.isEmpty() -> null
            base.isEmpty() -> fix
            base.contains(fix) -> base
            else -> "$base; $fix"
        }
    }

    private fun resolveProjectId(args: JsonObject, context: ToolExecutionContext): String {
        val bound = context.projectId.trim().ifBlank { NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID }
        val requested = args.optionalStr("project_id").trim().ifBlank { bound }
        require(requested == bound) { "project_id 与当前会话工程不一致" }
        validateSafeIdentifier(requested, "project_id")
        return requested
    }

    private fun resolveChapter(projectId: String, args: JsonObject): ComicChapter? {
        val chapterId = args.optionalStr("chapter_id").trim()
        val chapterNumber = args.int("chapter_number")
        if (chapterNumber != null && chapterNumber < 1) {
            throw IllegalArgumentException("chapter_number 必须是大于等于 1 的整数")
        }
        if (chapterId.isNotEmpty()) {
            return comicBookStore.loadChapter(projectId, chapterId)?.also {
                require(it.projectId == projectId && it.id == chapterId && (chapterNumber == null || it.chapterNumber == chapterNumber)) {
                    "章节归属或话号与请求不一致"
                }
            }
        }
        if (chapterNumber != null) {
            val matches = comicBookStore.listChapters(projectId).filter { it.chapterNumber == chapterNumber }
            require(matches.size <= 1) { "同一话存在多个版本，请指定准确的 chapter_id" }
            return matches.singleOrNull()?.also { require(it.projectId == projectId) }
        }
        return null
    }

    private fun resolvePanel(chapter: ComicChapter, args: JsonObject): Result<ComicPanel> {
        val panelId = args.optionalStr("panel_id").trim()
        val panelIndex = args.int("panel_index")

        if (panelId.isNotEmpty()) {
            val found = chapter.panels.singleOrNull { it.id == panelId }
            if (found != null && panelIndex != null && found.panelIndex + 1 != panelIndex) {
                return Result.failure(IllegalArgumentException("panel_id 与 panel_index 不匹配"))
            }
            return if (found != null) {
                Result.success(found)
            } else {
                Result.failure(IllegalArgumentException("章节 ${chapter.id} 中未找到分格 panel_id=$panelId"))
            }
        }
        if (panelIndex != null) {
            val ordered = chapter.panels.sortedBy { it.panelIndex }
            if (panelIndex !in 1..ordered.size) {
                return Result.failure(
                    IllegalArgumentException(
                        "panel_index=$panelIndex 越界，当前章节共有 ${ordered.size} 格（1-based）"
                    )
                )
            }
            return Result.success(ordered[panelIndex - 1])
        }
        return Result.failure(IllegalArgumentException("请提供 panel_id 或 1-based panel_index 指定目标分格"))
    }

    private suspend fun loadCharacterPortraitMap(
        args: JsonObject,
        context: ToolExecutionContext
    ): Map<String, String> {
        val repo = repository ?: return emptyMap()
        val repoProjectId = args.optionalStr("project_id").trim().ifBlank { context.projectId.trim() }
        if (repoProjectId.isBlank()) return emptyMap()
        return try {
            repo.observeCharacters(repoProjectId).first()
                .asSequence()
                .filter { it.projectId == repoProjectId && it.name.isNotBlank() && it.referenceImageUrl.isNotBlank() }
                .associate { it.name.trim() to it.referenceImageUrl.trim() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun resolveComicLlmSlot(): Pair<AgentModelProfile, String>? {
        val store = modelSlotStore ?: return null
        val script = store.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)
        if (script != null && (!script.first.requiresApiKey || script.second.isNotBlank())) {
            return script
        }
        val director = store.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
        if (director != null && (!director.first.requiresApiKey || director.second.isNotBlank())) {
            return director
        }
        return script ?: director
    }

    private fun resolveComicVisionSlot(): Pair<AgentModelProfile, String>? {
        val store = modelSlotStore ?: return null
        return store.resolveProfileWithApiKey(AgentModelSlot.VISION)
    }

    private fun validateSafeIdentifier(value: String, fieldName: String) {
        require(value.isNotBlank() && !value.contains("..") && SAFE_ID_PATTERN.matches(value)) {
            "$fieldName 包含非法字符（仅允许字母、数字、点、下划线、连字符，且不允许 ..）"
        }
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

    private fun JsonObject.optionalStr(key: String): String {
        val value = this[key] ?: return ""
        if (value is JsonNull) return ""
        return str(key)
    }

    private fun JsonObject.optionalDouble(key: String): Double? {
        val value = this[key] ?: return null
        if (value is JsonNull) return null
        require(value is JsonPrimitive && !value.isString && value.doubleOrNull != null) {
            "$key 必须是数字"
        }
        return value.doubleOrNull
    }

    private fun JsonObject.optionalUnitCoord(key: String, label: String): Float? {
        val d = optionalDouble(key) ?: return null
        require(d.isFinite() && d in 0.0..1.0) {
            "$label 必须在 0.0 到 1.0 之间"
        }
        return d.toFloat()
    }

    private fun errorResult(message: String): AgentToolExecutionResult = AgentToolExecutionResult(
        ok = false,
        summary = message,
        payloadJson = buildJsonObject { put("error", message) }.toString()
    )

    companion object {
        private val SAFE_ID_PATTERN = Regex("^[A-Za-z0-9._-]+$")
        private val API_KEY_PATTERN = Regex(
            pattern = """(sk-[A-Za-z0-9_\-]{8,}|AIza[0-9A-Za-z_\-]{12,}|Bearer\s+[A-Za-z0-9._\-+/=]{8,}|(?:x-api-key|x-goog-api-key)\s*[:=]\s*[^\s,;"'&]+|[?&]key=[^\s&"']+|"(?:api[_-]?key|token|secret)"\s*:\s*"[^"]+")""",
            option = RegexOption.IGNORE_CASE
        )

        internal fun sanitizeMessage(raw: String): String =
            API_KEY_PATTERN.replace(raw, "[REDACTED]")

        internal fun parseComicFormat(raw: String): ComicFormat? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val normalized = trimmed.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
            return when {
                normalized in setOf("webtoon_strip", "webtoon", "strip", "vertical_strip") ||
                    trimmed.contains("条漫") || trimmed.contains("竖漫") -> ComicFormat.WEBTOON_STRIP

                normalized in setOf("manga_page", "manga", "page", "comic_page") ||
                    trimmed.contains("页漫") || trimmed.contains("翻页") || trimmed.contains("分页") -> ComicFormat.MANGA_PAGE

                else -> null
            }
        }

        internal fun parseComicArtStyle(raw: String): ComicArtStyle? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val normalized = trimmed.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')

            ComicArtStyle.entries.firstOrNull {
                it.name.lowercase(Locale.ROOT) == normalized || it.label == trimmed
            }?.let { return it }

            return when {
                normalized in setOf("manhwa", "manhwa_painted", "korean", "korean_webtoon") ||
                    trimmed.contains("韩漫") || trimmed.contains("厚涂") -> ComicArtStyle.MANHWA_PAINTED

                normalized in setOf("bw", "bw_manga", "bw_manga_tone", "monochrome", "screentone") ||
                    trimmed.contains("黑白") || trimmed.contains("网点") -> ComicArtStyle.BW_MANGA_TONE

                normalized in setOf("anime", "anime_cel", "cel", "japanese", "jp_manga") ||
                    trimmed.contains("日漫") || trimmed.contains("赛璐璐") || trimmed.contains("日系") -> ComicArtStyle.ANIME_CEL

                normalized in setOf("guofeng", "guofeng_ink", "ink", "chinese_ink", "wuxia") ||
                    trimmed.contains("国风") || trimmed.contains("水墨") || trimmed.contains("古风") -> ComicArtStyle.GUOFENG_INK

                normalized in setOf("american", "american_comic", "western", "us_comic") ||
                    trimmed.contains("美漫") || trimmed.contains("硬派") -> ComicArtStyle.AMERICAN_COMIC

                normalized in setOf("cinematic", "cinematic_realism", "realism", "realistic") ||
                    trimmed.contains("写实") || trimmed.contains("电影") -> ComicArtStyle.CINEMATIC_REALISM

                else -> null
            }
        }

        internal fun parseBubbleType(raw: String): ComicBubbleType? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val normalized = trimmed.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
            ComicBubbleType.entries.firstOrNull {
                it.name.lowercase(Locale.ROOT) == normalized || it.label == trimmed
            }?.let { return it }
            return when {
                trimmed.contains("对白") || trimmed.contains("对话") || normalized == "dialogue" -> ComicBubbleType.SPEECH
                trimmed.contains("尖叫") || trimmed.contains("呐喊") || trimmed.contains("大喊") || normalized == "scream" -> ComicBubbleType.SHOUT
                trimmed.contains("内心") || trimmed.contains("独白") || trimmed.contains("心理") -> ComicBubbleType.THOUGHT
                trimmed.contains("旁白") || trimmed.contains("叙述") -> ComicBubbleType.NARRATION
                trimmed.contains("拟声") || trimmed.contains("音效") || normalized == "sound" -> ComicBubbleType.SFX
                else -> null
            }
        }

        internal fun parseBubbleAnchor(raw: String): ComicBubbleAnchor? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val normalized = trimmed.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
            ComicBubbleAnchor.entries.firstOrNull {
                it.name.lowercase(Locale.ROOT) == normalized || it.label == trimmed
            }?.let { return it }
            return when {
                trimmed.contains("左上") -> ComicBubbleAnchor.TOP_LEFT
                trimmed.contains("正上") || trimmed.contains("中上") || trimmed.contains("顶") -> ComicBubbleAnchor.TOP_CENTER
                trimmed.contains("右上") -> ComicBubbleAnchor.TOP_RIGHT
                trimmed.contains("左下") -> ComicBubbleAnchor.BOTTOM_LEFT
                trimmed.contains("正下") || trimmed.contains("中下") || trimmed.contains("底") -> ComicBubbleAnchor.BOTTOM_CENTER
                trimmed.contains("右下") -> ComicBubbleAnchor.BOTTOM_RIGHT
                trimmed.contains("自定义") -> ComicBubbleAnchor.CUSTOM
                else -> null
            }
        }

        internal fun parsePageLayoutTemplate(raw: String): ComicPageLayoutTemplate? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val normalized = trimmed.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
            ComicPageLayoutTemplate.entries.firstOrNull {
                it.name.lowercase(Locale.ROOT) == normalized || it.label == trimmed
            }?.let { return it }
            return when {
                trimmed.contains("条漫") || normalized == "strip" -> ComicPageLayoutTemplate.STRIP_VERTICAL
                trimmed.contains("四格均分") || normalized in setOf("grid", "2x2") -> ComicPageLayoutTemplate.GRID_2X2
                trimmed.contains("顶跨") -> ComicPageLayoutTemplate.HERO_TOP_3
                trimmed.contains("底跨") -> ComicPageLayoutTemplate.HERO_BOTTOM_3
                trimmed.contains("错落") -> ComicPageLayoutTemplate.CLASSIC_4_UNEVEN
                trimmed.contains("五格") -> ComicPageLayoutTemplate.DYNAMIC_5
                else -> null
            }
        }
    }
}
