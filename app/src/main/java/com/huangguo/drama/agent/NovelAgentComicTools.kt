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
                      "description": "可选，自定义漫画话次 ID（仅字母数字与._-）；留空则自动生成 comic_ch_<chapter_number>"
                    },
                    "format": {
                      "type": "string",
                      "description": "漫画形态，支持 webtoon_strip / manga_page 或中文别名「条漫」「页漫」，默认 webtoon_strip"
                    },
                    "art_style": {
                      "type": "string",
                      "description": "漫画画风，支持 ANIME_CEL / MANHWA_PAINTED / GUOFENG_INK / BW_MANGA_TONE / AMERICAN_COMIC / CINEMATIC_REALISM 及中文别名（韩漫/日漫/国风/黑白/美漫/写实），默认 MANHWA_PAINTED"
                    },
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
            description = "校验标识安全性后彻底删除指定漫画话次及其本地媒体与导出文件。",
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
        context: ToolExecutionContext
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

        val repoProjectId = args.optionalStr("project_id").trim().ifBlank { context.projectId.trim() }
        if (repoProjectId.isNotBlank() && repository?.isProjectTrashed(repoProjectId) == true) {
            return errorResult("该项目已在回收站中，无法执行漫画工具操作")
        }

        return try {
            when (toolName) {
                NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS ->
                    handleListComicChapters(args, context)

                NovelAgentComicTools.TOOL_GET_COMIC_CHAPTER ->
                    handleGetComicChapter(args, context)

                NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER ->
                    handleAdaptComicChapter(args, context)

                NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS ->
                    handleRenderComicPanels(args, context)

                NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES ->
                    handleEditComicPanelBubbles(args, context)

                NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL ->
                    handleRegenerateComicPanel(args, context)

                NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY ->
                    handleInspectComicQuality(args, context)

                NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE ->
                    handleEditComicStructure(args, context)

                NovelAgentComicTools.TOOL_DELETE_COMIC_CHAPTER ->
                    handleDeleteComicChapter(args, context)

                NovelAgentComicTools.TOOL_EXPORT_COMIC_CHAPTER ->
                    handleExportComicChapter(args, context)

                else -> errorResult("未知漫画工具: $toolName")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: IllegalArgumentException) {
            errorResult("参数校验失败：${sanitizeMessage(err.message.orEmpty())}")
        } catch (err: Exception) {
            val msg = sanitizeMessage(err.message.orEmpty().ifBlank { err.javaClass.simpleName })
            errorResult("执行 $toolName 失败：$msg")
        }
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
        val totalReady = chapters.sumOf { ch -> ch.panels.count { it.status == ComicPanelStatus.READY } }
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
        val readyCount = orderedPanels.count { it.status == ComicPanelStatus.READY }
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
        context: ToolExecutionContext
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

        var matchedEpisode: Episode? = null
        var characters: List<CharacterAsset> = emptyList()
        var scenes: List<SceneAsset> = emptyList()

        val repoProjectId = args.optionalStr("project_id").trim().ifBlank { context.projectId.trim() }
        if (repository != null && repoProjectId.isNotBlank()) {
            val episodes = repository.observeEpisodes(repoProjectId).first()
            matchedEpisode = episodes.firstOrNull { it.episodeNumber == chapterNumber }
            characters = repository.observeCharacters(repoProjectId).first()
            scenes = repository.observeScenes(repoProjectId).first()
        }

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
        val resolvedChapterId = explicitChapterId.ifBlank { "comic_ch_$chapterNumber" }
        validateSafeIdentifier(projectId, "project_id")
        validateSafeIdentifier(resolvedChapterId, "chapter_id")

        val resolvedLlm = resolveComicLlmSlot()

        context.onStatusUpdate(
            "正在将第 $chapterNumber 话《$resolvedTitle》改编为${artStyle.label}${format.label}分镜..."
        )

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
            chapterNumber = chapterNumber
        )

        val previewPanels = chapter.panels.sortedBy { it.panelIndex }.take(3)
        val payload = buildJsonObject {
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

        return AgentToolExecutionResult(
            ok = true,
            summary = "已将第 ${chapter.chapterNumber} 话《${chapter.title}》改编为${chapter.artStyle.label}${chapter.format.label}分镜（共 ${chapter.panels.size} 格）",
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
        val readyPanels = orderedPanels.filter { it.status == ComicPanelStatus.READY }
        val failedPanels = orderedPanels.filter { it.status == ComicPanelStatus.FAILED }
        val previewArtifacts = readyPanels
            .mapNotNull { it.imagePath.trim().takeIf(String::isNotEmpty) }
            .take(4)

        val payload = buildJsonObject {
            put("project_id", rendered.projectId)
            put("chapter_id", rendered.id)
            put("chapter_number", rendered.chapterNumber)
            put("title", rendered.title)
            put("total_panels", orderedPanels.size)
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

        val allFailed = orderedPanels.isNotEmpty() && readyPanels.isEmpty()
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
            bubbles = parsedBubbles
        ) ?: return errorResult("更新分格气泡失败：未找到章节 ${chapter.id} 或分格 ${panel.id}")

        // 清理包含已编辑分格的页漫缓存路径，使页漫阅读器立即重新合成最新气泡
        val needsPageCacheClear = bubblesUpdated.pages.any { page ->
            panel.id in page.panelIds && page.renderedPagePath.isNotBlank()
        }
        val updatedChapter = if (needsPageCacheClear) {
            val refreshedPages = bubblesUpdated.pages.map { page ->
                if (panel.id in page.panelIds && page.renderedPagePath.isNotBlank()) {
                    page.copy(renderedPagePath = "")
                } else {
                    page
                }
            }
            comicBookStore.saveChapter(
                bubblesUpdated.copy(
                    pages = refreshedPages,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        } else {
            bubblesUpdated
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
        context: ToolExecutionContext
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
        val succeeded = updatedPanel.status == ComicPanelStatus.READY && updatedPanel.imagePath.isNotBlank()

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
            put("prompt_override_applied", promptOverride != null)
            if (updatedPanel.errorMessage.isNotBlank()) {
                put("error", sanitizeMessage(updatedPanel.errorMessage))
            }
        }

        val summaryText = if (succeeded) {
            "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格重绘完成（revision=${updatedPanel.revision}）"
        } else {
            val reason = sanitizeMessage(updatedPanel.errorMessage.ifBlank { "单格重绘失败" })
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
        context: ToolExecutionContext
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
        val visionSlot = resolveComicVisionSlot()
        val visionProfile = visionSlot?.first
        val visionApiKey = visionSlot?.second.orEmpty()

        context.onStatusUpdate("正在对《${chapter.title}》执行漫画分格质量门禁检查（共 ${targetPanels.size} 格）...")

        val reportByPanelId = linkedMapOf<String, ComicPanelQualityReport>()
        for (panel in targetPanels) {
            val report = gate.inspectPanel(
                panel = panel,
                artStyle = chapter.artStyle,
                visionProfile = visionProfile,
                apiKey = visionApiKey
            )
            reportByPanelId[panel.id] = report
        }

        // 先将初检得分持久化至 ComicChapter
        chapter = persistQualityScores(chapter, reportByPanelId)

        val regeneratedPanelIds = mutableListOf<String>()
        val regeneratedArtifacts = mutableListOf<String>()

        if (autoRegenerate) {
            val failedInitial = reportByPanelId.values.filterNot { it.passed }
            if (failedInitial.isNotEmpty()) {
                val portraitMap = loadCharacterPortraitMap(args, context)
                val retriedPanelIds = HashSet<String>()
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
                    chapter = comicGenerationPipeline.regenerateSinglePanel(
                        projectId = projectId,
                        chapterId = chapter.id,
                        panelId = currentPanel.id,
                        promptOverride = promptOverride,
                        characterPortraitMap = portraitMap
                    )
                    regeneratedPanelIds += currentPanel.id
                    val regeneratedPanel = chapter.panels.firstOrNull { it.id == currentPanel.id }
                    if (regeneratedPanel != null) {
                        if (regeneratedPanel.status == ComicPanelStatus.READY &&
                            regeneratedPanel.imagePath.isNotBlank()
                        ) {
                            regeneratedArtifacts += regeneratedPanel.imagePath
                        }
                        val recheckReport = gate.inspectPanel(
                            panel = regeneratedPanel,
                            artStyle = chapter.artStyle,
                            visionProfile = visionProfile,
                            apiKey = visionApiKey
                        )
                        reportByPanelId[regeneratedPanel.id] = recheckReport
                    }
                }
                chapter = persistQualityScores(chapter, reportByPanelId)
            }
        }

        val finalReports = targetPanels.mapNotNull { reportByPanelId[it.id] }
        val passedCount = finalReports.count { it.passed }
        val failedReports = finalReports.filterNot { it.passed }
        val allPassed = finalReports.isNotEmpty() && failedReports.isEmpty()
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
            put("failed_panel_count", failedReports.size)
            put("average_score", averageScore)
            put("auto_regenerate", autoRegenerate)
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

        val regenSuffix = if (regeneratedPanelIds.isNotEmpty()) {
            "，已自动返修 ${regeneratedPanelIds.size} 格"
        } else {
            ""
        }
        val summaryText = if (allPassed) {
            "《${chapter.title}》漫画质检通过（${passedCount}/${finalReports.size} 格通过，平均分 $averageScore$regenSuffix）"
        } else {
            "《${chapter.title}》漫画质检完成：通过 ${passedCount}/${finalReports.size} 格，未通过 ${failedReports.size} 格（平均分 $averageScore$regenSuffix）"
        }

        return AgentToolExecutionResult(
            ok = true,
            summary = summaryText,
            payloadJson = payload.toString(),
            artifactPaths = regeneratedArtifacts.distinct()
        )
    }

    private fun handleEditComicStructure(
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
            "delete_panel" -> handleDeletePanelStructure(chapter, args)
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

        val updated = comicBookStore.saveChapter(
            chapter.copy(
                title = newTitle,
                updatedAtMs = System.currentTimeMillis()
            )
        )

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

        val remainingPanels = chapter.panels
            .sortedBy { it.panelIndex }
            .filterNot { it.id == targetPanel.id }
            .mapIndexed { idx, panel -> panel.copy(panelIndex = idx) }

        val updatedPages = if (chapter.pages.isEmpty()) {
            ComicScriptAdapter.autoAssignPages(remainingPanels, chapter.format)
        } else {
            val pruned = chapter.pages
                .sortedBy { it.pageIndex }
                .mapNotNull { page ->
                    val filteredIds = page.panelIds.filterNot { it == targetPanel.id }
                    if (filteredIds.isEmpty()) {
                        null
                    } else {
                        val modified = filteredIds.size != page.panelIds.size
                        page.copy(
                            panelIds = filteredIds,
                            renderedPagePath = if (modified) "" else page.renderedPagePath
                        )
                    }
                }
                .mapIndexed { newIdx, page ->
                    val shifted = newIdx != page.pageIndex
                    page.copy(
                        pageIndex = newIdx,
                        renderedPagePath = if (shifted) "" else page.renderedPagePath
                    )
                }
            pruned
        }

        val syncedPanels = syncPanelsWithPages(remainingPanels, updatedPages)
        val updated = comicBookStore.saveChapter(
            chapter.copy(
                panels = syncedPanels,
                pages = updatedPages,
                exportedStripPaths = emptyList(),
                exportedPdfPath = "",
                exportedCbzPath = "",
                updatedAtMs = System.currentTimeMillis()
            )
        )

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

        val panelById = chapter.panels.associateBy { it.id }
        val reorderedPanels = requestedOrder.mapIndexed { idx, id ->
            panelById.getValue(id).copy(panelIndex = idx)
        }

        val existingPages = chapter.pages.sortedBy { it.pageIndex }
        val totalIdsInPages = existingPages.sumOf { it.panelIds.size }
        val updatedPages = if (existingPages.isNotEmpty() && totalIdsInPages == reorderedPanels.size) {
            var cursor = 0
            existingPages.mapIndexed { idx, page ->
                val count = page.panelIds.size
                val sliceIds = reorderedPanels.subList(cursor, cursor + count).map { it.id }
                cursor += count
                page.copy(
                    pageIndex = idx,
                    panelIds = sliceIds,
                    renderedPagePath = ""
                )
            }
        } else {
            ComicScriptAdapter.autoAssignPages(reorderedPanels, chapter.format)
        }

        val syncedPanels = syncPanelsWithPages(reorderedPanels, updatedPages)
        val updated = comicBookStore.saveChapter(
            chapter.copy(
                panels = syncedPanels,
                pages = updatedPages,
                exportedStripPaths = emptyList(),
                exportedPdfPath = "",
                exportedCbzPath = "",
                updatedAtMs = System.currentTimeMillis()
            )
        )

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
        val updatedPages = basePages.mapIndexed { idx, page ->
            if (idx == targetIdx) {
                page.copy(
                    layoutTemplate = template,
                    renderedPagePath = ""
                )
            } else {
                page
            }
        }

        val updated = comicBookStore.saveChapter(
            chapter.copy(
                pages = updatedPages,
                exportedPdfPath = "",
                exportedCbzPath = "",
                updatedAtMs = System.currentTimeMillis()
            )
        )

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

    private fun handleDeleteComicChapter(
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

        val deleted = comicBookStore.deleteChapter(projectId, existing.id)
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

        val stripPaths = exported.exportedStripPaths.map { it.trim() }.filter { it.isNotEmpty() }
        val pagePaths = exported.pages.mapNotNull { it.renderedPagePath.trim().takeIf(String::isNotEmpty) }
        val pdfPath = exported.exportedPdfPath.trim()
        val cbzPath = exported.exportedCbzPath.trim()

        val allArtifactPaths = buildList {
            addAll(stripPaths)
            addAll(pagePaths)
            if (pdfPath.isNotEmpty()) add(pdfPath)
            if (cbzPath.isNotEmpty()) add(cbzPath)
        }.distinct()

        val payload = buildJsonObject {
            put("project_id", exported.projectId)
            put("chapter_id", exported.id)
            put("chapter_number", exported.chapterNumber)
            put("title", exported.title)
            put("format", exported.format.name)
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

    private fun persistQualityScores(
        chapter: ComicChapter,
        reportByPanelId: Map<String, ComicPanelQualityReport>
    ): ComicChapter {
        if (reportByPanelId.isEmpty()) return chapter
        val updatedPanels = chapter.panels.map { panel ->
            val report = reportByPanelId[panel.id] ?: return@map panel
            panel.copy(qualityScore = report.score)
        }
        return comicBookStore.saveChapter(
            chapter.copy(
                panels = updatedPanels,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    private fun syncPanelsWithPages(
        panels: List<ComicPanel>,
        pages: List<com.huangguo.drama.comic.ComicPage>
    ): List<ComicPanel> {
        val pageIndexByPanelId = HashMap<String, Int>(panels.size)
        pages.forEach { page ->
            page.panelIds.forEach { panelId ->
                pageIndexByPanelId[panelId] = page.pageIndex
            }
        }
        return panels.map { panel ->
            val assignedPage = pageIndexByPanelId[panel.id] ?: panel.pageIndex
            if (assignedPage == panel.pageIndex) panel else panel.copy(pageIndex = assignedPage)
        }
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

    private fun resolveProjectId(args: JsonObject, context: ToolExecutionContext): String =
        args.optionalStr("project_id").trim()
            .ifBlank { context.projectId.trim() }
            .ifBlank { NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID }

    private fun resolveChapter(projectId: String, args: JsonObject): ComicChapter? {
        val chapterId = args.optionalStr("chapter_id").trim()
        val chapterNumber = args.int("chapter_number")
        if (chapterNumber != null && chapterNumber < 1) {
            throw IllegalArgumentException("chapter_number 必须是大于等于 1 的整数")
        }
        if (chapterId.isNotEmpty()) {
            return comicBookStore.loadChapter(projectId, chapterId)
        }
        if (chapterNumber != null) {
            return comicBookStore.listChapters(projectId)
                .lastOrNull { it.chapterNumber == chapterNumber }
        }
        return null
    }

    private fun resolvePanel(chapter: ComicChapter, args: JsonObject): Result<ComicPanel> {
        val panelId = args.optionalStr("panel_id").trim()
        val panelIndex = args.int("panel_index")

        if (panelId.isNotEmpty()) {
            val found = chapter.panels.firstOrNull { it.id == panelId }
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
                .filter { it.name.isNotBlank() && it.referenceImageUrl.isNotBlank() }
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
        val vision = store.resolveProfileWithApiKey(AgentModelSlot.VISION)
        if (vision != null && (!vision.first.requiresApiKey || vision.second.isNotBlank())) {
            return vision
        }
        return null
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
