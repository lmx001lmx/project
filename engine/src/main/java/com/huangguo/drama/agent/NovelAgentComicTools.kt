package com.huangguo.drama.agent

import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBookPlanner
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicRenderReferenceContext
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubblePlacement
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicCreationContextMaps
import com.huangguo.drama.comic.ComicEpisodeSplitPart
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicRepair
import com.huangguo.drama.comic.ComicRegionEditReport
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelCandidate
import com.huangguo.drama.comic.ComicPanelQualityReport
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.data.DetailInsertFocus
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotPovMode
import com.huangguo.drama.data.TriadSceneLayering
import com.huangguo.drama.data.TwoShotHeightContrast
import com.huangguo.drama.data.TwoShotSpatialAnchor
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.isUsable
import com.huangguo.drama.comic.isProductionReady
import com.huangguo.drama.comic.canInspectDrawing
import com.huangguo.drama.comic.hasReadableImage
import com.huangguo.drama.comic.needsVisionReview
import com.huangguo.drama.comic.meetsQuality
import com.huangguo.drama.comic.comicReadingOrder
import com.huangguo.drama.comic.comicRequestDigest
import com.huangguo.drama.comic.resumeAgentDraft
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import com.huangguo.drama.domain.PromptSafetyLintChecker
import com.huangguo.drama.domain.ShotPacingAndVarietyAnalyzer
import com.huangguo.drama.domain.V2PacingFrame
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.domain.model.WebtoonRepairSemanticPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 「小说生成漫画」标准化总脑 Agent 工具声明与元数据定义。
 */
object NovelAgentComicTools {

    const val TOOL_LIST_COMIC_CHAPTERS = "list_comic_chapters"
    const val TOOL_GET_COMIC_CHAPTER = "get_comic_chapter"
    const val TOOL_ADAPT_COMIC_CHAPTER = "adapt_comic_chapter"
    const val TOOL_RENDER_COMIC_PANELS = "render_comic_panels"
    const val TOOL_EDIT_COMIC_PANEL_BUBBLES = "edit_comic_panel_bubbles"
    const val TOOL_REGENERATE_COMIC_PANEL = "regenerate_comic_panel"
    const val TOOL_INPAINT_COMIC_PANEL = "inpaint_comic_panel"
    const val TOOL_INSPECT_COMIC_QUALITY = "inspect_comic_quality"
    const val TOOL_EDIT_COMIC_STRUCTURE = "edit_comic_structure"
    const val TOOL_DELETE_COMIC_CHAPTER = "delete_comic_chapter"
    const val TOOL_EXPORT_COMIC_CHAPTER = "export_comic_chapter"
    const val TOOL_EXPORT_COMIC_OMNIBUS = "export_comic_omnibus"

    const val DEFAULT_COMIC_PROJECT_ID = "default_comic_project"

    val PAID_TOOLS = setOf(TOOL_ADAPT_COMIC_CHAPTER, TOOL_RENDER_COMIC_PANELS,
        TOOL_REGENERATE_COMIC_PANEL, TOOL_INPAINT_COMIC_PANEL, TOOL_INSPECT_COMIC_QUALITY)

    val TOOL_NAMES: Set<String> = setOf(
        TOOL_LIST_COMIC_CHAPTERS,
        TOOL_GET_COMIC_CHAPTER,
        TOOL_ADAPT_COMIC_CHAPTER,
        TOOL_RENDER_COMIC_PANELS,
        TOOL_EDIT_COMIC_PANEL_BUBBLES,
        TOOL_REGENERATE_COMIC_PANEL,
        TOOL_INPAINT_COMIC_PANEL,
        TOOL_INSPECT_COMIC_QUALITY,
        TOOL_EDIT_COMIC_STRUCTURE,
        TOOL_DELETE_COMIC_CHAPTER,
        TOOL_EXPORT_COMIC_CHAPTER,
        TOOL_EXPORT_COMIC_OMNIBUS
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
                      "description": "有绑定项目时始终使用当前会话项目，请省略此字段；未绑定时仅可传入经当前项目查询确认且用户明确指定的项目 ID。"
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
                    },
                    "panel_offset": {
                      "type": "integer",
                      "minimum": 0,
                      "description": "可选，分页读取分格起始偏移（从 0 开始，默认 0）"
                    },
                    "panel_limit": {
                      "type": "integer",
                      "minimum": 1,
                      "maximum": 120,
                      "description": "可选，分页读取返回的最大分格数；省略则返回全部"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_ADAPT_COMIC_CHAPTER,
            displayTitle = "小说改编漫画分镜",
            description = "将原著或 custom_text 改编为分镜草稿，暂不生图。长章自动分话，返回按阅读顺序排列的 chapter_ids。后续编辑、绘制请用具体 chapter_id。",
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
                      "description": "可选，自定义漫画话次 ID（仅字母数字与._-）；新建或长章分话请留空，同会话同参数重试优先恢复未完成的付费改编，完成后再调用会新建版本。覆盖已有版本须用户审批"
                    },
                    "format": {
                      "type": "string",
                      "description": "漫画形态，支持 webtoon_strip / manga_page / illustration_page 或「条漫」「页漫」「插画页漫」，默认 webtoon_strip"
                    },
                    "art_style": {
                      "type": "string",
                      "description": "漫画画风，支持 ANIME_CEL / MANHWA_PAINTED / GUOFENG_INK / BW_MANGA_TONE / AMERICAN_COMIC / CINEMATIC_REALISM / FINE_GRAYSCALE 及中文别名（韩漫/日漫/国风/黑白/美漫/写实），插画页漫默认 FINE_GRAYSCALE，其他格式默认 MANHWA_PAINTED"
                    },
                    "reading_direction": {
                      "type": "string",
                      "description": "可选，阅读方向：LTR（从左到右，默认）或 RTL（日漫从右到左）"
                    },
                    "enable_quality_gate": {
                      "type": "boolean",
                      "description": "可选，是否默认开启 AI 画质门禁与自动返修（将在后续生图/重绘时继承），默认 false"
                    },
                    "previous_chapter_context": {
                      "type": "string",
                      "description": "可选，前章视觉/服装/情绪承接摘要；留空时将自动读取项目上一话收尾状态"
                    },
                    "target_panel_count": { "type": "integer", "minimum": 4, "maximum": 80, "description": "可选，目标总分格数（4–80，默认自动估算）；商业长话支持超过 24 格时自动分批生成，超过 80 格的章节请拆分子话或分次改编" },
                    "selected_character_names": { "type": "array", "items": { "type": "string" }, "description": "省略使用项目角色，空数组禁用角色参考" },
                    "aspect": { "type": "string", "enum": ["2:3", "3:4", "4:5", "4:3", "1:1", "9:16", "1:2", "9:21", "16:9", "21:9"], "description": "统一画幅" },
                    "seed": { "type": "integer", "description": "后续绘图使用的固定种子" },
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
            description = "绘制指定话次中待绘制的分格。用户只要求部分分格时必须传 panel_indices 或 panel_ids。为单格生成多个候选时传 candidate_count，保留原图等待用户选择。",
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
                    "panel_index": { "type": "integer", "minimum": 1, "description": "仅画一格，从 1 开始，四种分格选择方式只能使用一种" },
                    "panel_id": { "type": "string", "minLength": 1 },
                    "panel_indices": { "type": "array", "minItems": 1, "uniqueItems": true, "items": { "type": "integer", "minimum": 1 }, "description": "只画这些格，从 1 开始，与 panel_ids 二选一" },
                    "panel_ids": { "type": "array", "minItems": 1, "uniqueItems": true, "items": { "type": "string" } },
                    "candidate_count": { "type": "integer", "minimum": 2, "maximum": 4, "description": "必须同时指定且只指定一格" },
                    "max_concurrency": {
                      "type": "integer",
                      "minimum": 1,
                      "maximum": 50,
                      "description": "可选，最大并发出图数量（1-50）；实际并发不会超过绘图模型配置的 maxConcurrency，省略时使用该配置"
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
            name = TOOL_INPAINT_COMIC_PANEL,
            displayTitle = "局部重绘漫画分格（修脸/修手/局部修改）",
            description = "对指定已有底图的分格执行付费局部重绘（inpainting），只修改语义选区并尽量保留选区外像素；自动将原图收入历史成图、递增 revision，不进入候选列表。需指定 panel_id 或 1-based panel_index；所属版本会经用户审批确认。",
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
                    "repair_preset": {
                      "type": "string",
                      "description": "可选，语义修补预设：${WebtoonRepairSemanticPreset.entries.joinToString(" / ") { it.name }} 或中文 label，默认 FACE_EYES"
                    },
                    "instruction": {
                      "type": "string",
                      "description": "可选，自定义局部修改要求；若提供非空值则优先使用，否则使用 repair_preset 对应的默认修复指令"
                    },
                    "use_auto_mask": {
                      "type": "boolean",
                      "description": "可选，是否根据人脸/预设自动渲染语义蒙版，默认 true；无可读原图或蒙版渲染失败时回退为整图参考局部重绘并在结果中说明"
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
                      "description": "可选，仅质检指定分格 ID；整话质检请省略 panel_id 和 panel_index，待审、待选和待重绘分格会跳过"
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
            description = "本地编辑漫画。split_panel 拆格，merge_with_next 合并指定格与下一格，undo/redo 撤销或重做，repair_fidelity 修复指定对白，select_candidate 选定候选。先用 get_comic_chapter 读取编号。另可改名、增删、排序、调整版式、恢复历史图、设置封面署名及阅读方向。",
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
                      "enum": ["rename_chapter", "delete_panel", "reorder_panels", "update_page_layout", "insert_panel", "restore_panel_image", "update_publication", "update_reading_direction", "split_panel", "merge_with_next", "undo", "redo", "repair_fidelity", "select_candidate", "update_continuity", "revise_panel_source", "set_primary_edition", "update_panel_director", "update_project_render_policy", "prepare_panel_repair"],
                      "description": "结构编辑动作。set_primary_edition 必须指定准确的 chapter_id，将此版本设为同话主稿，保留其他版本；update_panel_director 可 0 费用批量或单格更新分格 V2 导演/转场/复合排版与 model_override 字段（仅修改分格，不改项目/章节级设置）；update_project_render_policy 专门更新项目级 cloud_safety_tier、harmonize_same_scene_tone 与可选章节级 warm_glow_strength；prepare_panel_repair 按语义预设返回局部重绘推荐框（0–1 归一化坐标）与参数模板，真正执行局部重绘请用 inpaint_comic_panel。"
                    },
                    "reading_direction": { "type": "string", "description": "update_reading_direction 时必填，LTR（从左到右）或 RTL（日漫从右到左）" },
                    "insert_at": { "type": "integer", "minimum": 1, "description": "insert_panel 的插入格序号（1-based）；省略则追加到末尾" },
                    "visual_prompt": { "type": "string", "description": "insert_panel 必填，纯视觉描述，不能包含对白文字" },
                    "character_names": { "type": "array", "items": { "type": "string" } },
                    "scene_name": { "type": "string" },
                    "aspect": { "type": "string", "enum": ["2:3", "3:4", "4:5", "4:3", "1:1", "9:16", "1:2", "9:21", "16:9", "21:9"] },
                    "issue_id": { "type": "string", "description": "repair_fidelity 必填，取自 fidelity_issues" },
                    "continuity_notes": { "type": "string", "maxLength": 200, "description": "update_continuity 使用，记录章末服装、伤势、道具和场景变化，供下一话承接" },
                    "source_text": { "type": "string", "description": "revise_panel_source 使用用户提供的原文片段，只重写指定格提示词和对白。已有图保留待重绘。" },
                    "content_version": { "type": "integer", "description": "revise_panel_source 必填，从 get_comic_chapter 获取" },
                    "candidate_id": { "type": "string", "description": "select_candidate 需同时指定目标分格和候选 ID" },
                    "history_index": { "type": "integer", "minimum": 1, "description": "restore_panel_image 必填；get_comic_chapter 返回的历史成图编号，从 1 开始" },
                    "author_name": { "type": "string", "maxLength": 100, "description": "update_publication 的作者署名，空串清除，省略保留" },
                    "include_cover_page": { "type": "boolean", "description": "update_publication 是否添加封面扉页，省略保留" },
                    "new_title": {
                      "type": "string",
                      "description": "rename_chapter 时必填，新的漫画话次标题"
                    },
                    "panel_id": {
                      "type": "string",
                      "description": "delete_panel / update_panel_director 等单格动作可选，目标分格 ID（与 1-based panel_index 二选一）"
                    },
                    "panel_index": {
                      "type": "integer",
                      "minimum": 1,
                      "description": "delete_panel / update_panel_director 等单格动作可选，目标分格 1-based 序号（与 panel_id 二选一）"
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
                      "description": "update_page_layout 时必填，页面布局模板：${ComicPageLayoutTemplate.entries.joinToString(" / ") { it.name }} 或中文别名"
                    },
                    "gutter_transition": { "type": "string", "description": "update_panel_director 可选，格间转场：${WebtoonGutterTransition.entries.joinToString(" / ") { it.name }}" },
                    "gutter_height_multiplier": { "type": "number", "minimum": 0.2, "maximum": 5.0, "description": "update_panel_director 可选，格间留白高度倍率" },
                    "composite_layout": { "type": "string", "description": "update_panel_director 可选，复合分格排版：${WebtoonCompositeLayout.entries.joinToString(" / ") { it.name }}" },
                    "inset_focus_prompt": { "type": "string", "description": "update_panel_director 可选，画中画插格/副格聚焦描述" },
                    "action_beat": { "type": "string", "description": "update_panel_director 可选，动作节拍：${WebtoonActionBeat.entries.joinToString(" / ") { it.name }}" },
                    "eye_line": { "type": "string", "description": "update_panel_director 可选，视线引导：${WebtoonEyeLine.entries.joinToString(" / ") { it.name }}" },
                    "pose_template_tag": { "type": "string", "description": "update_panel_director 可选，姿势模板匹配标签" },
                    "accent_color_hint": { "type": "string", "description": "update_panel_director 可选，强调色氛围提示" },
                    "panel_ids": {
                      "type": "array",
                      "items": { "type": "string", "minLength": 1 },
                      "description": "update_panel_director 批量更新可选，目标分格 ID 数组（非空时优先于 panel_id/panel_index）"
                    },
                    "panel_indexes": {
                      "type": "array",
                      "items": { "type": "integer", "minimum": 1 },
                      "description": "update_panel_director 批量更新可选，目标分格 1-based 序号数组（与 resolvePanel 的 panel_index 同一约定，从 1 开始；非空时优先于 panel_id/panel_index）"
                    },
                    "shot_angle": { "type": "string", "description": "update_panel_director 可选，机位视角（支持枚举 name 或中文 label）：${ShotCameraAngle.entries.joinToString(" / ") { it.name }}" },
                    "panel_rhythm": { "type": "string", "description": "update_panel_director 可选，单格高度节奏：${WebtoonPanelRhythm.entries.joinToString(" / ") { it.name }}" },
                    "lighting_preset": { "type": "string", "description": "update_panel_director 可选，顶通光影预设：${WebtoonLightingPreset.entries.joinToString(" / ") { it.name }}" },
                    "two_shot_staging": { "type": "string", "description": "update_panel_director 可选，双人压迫互动站位：${TwoShotStaging.entries.joinToString(" / ") { it.name }}" },
                    "dominant_character": { "type": "string", "description": "update_panel_director 可选，双人构图主导角色名" },
                    "spatial_anchor": { "type": "string", "description": "update_panel_director 可选，空间方位锁定：${TwoShotSpatialAnchor.entries.joinToString(" / ") { it.name }}" },
                    "height_contrast": { "type": "string", "description": "update_panel_director 可选，体型身高差：${TwoShotHeightContrast.entries.joinToString(" / ") { it.name }}" },
                    "wardrobe_state": { "type": "string", "description": "update_panel_director 可选，7 阶着装凌乱度：${WardrobeDishevelment.entries.joinToString(" / ") { it.name }}" },
                    "character_wardrobe_states": { "type": "object", "additionalProperties": { "type": "string" }, "description": "update_panel_director 可选，双人着装不对称时按角色名映射上述 7 阶着装枚举 name 或中文 label（空对象 {} 可清空映射）" },
                    "micro_expression": { "type": "string", "description": "update_panel_director 可选，微表情：${WebtoonMicroExpression.entries.joinToString(" / ") { it.name }}" },
                    "detail_insert_focus": { "type": "string", "description": "update_panel_director 可选，局部特写聚焦：${DetailInsertFocus.entries.joinToString(" / ") { it.name }}" },
                    "triad_layering": { "type": "string", "description": "update_panel_director 可选，三人修罗场层次：${TriadSceneLayering.entries.joinToString(" / ") { it.name }}" },
                    "pov_mode": { "type": "string", "description": "update_panel_director 可选，视角模式：${ShotPovMode.entries.joinToString(" / ") { it.name }}" },
                    "bubble_style": { "type": "string", "description": "update_panel_director 可选，气泡氛围：${WebtoonBubbleStyle.entries.joinToString(" / ") { it.name }}" },
                    "cloud_safety_tier": { "type": "string", "description": "仅 update_project_render_policy 使用：更新项目级云端安全视觉转译档位（NONE/空串清除，或 ${WebtoonCloudSafetyTier.entries.joinToString(" / ") { it.name }}）。已迁移，update_panel_director 会忽略并在 summary 提示" },
                    "harmonize_same_scene_tone": { "type": "boolean", "description": "仅 update_project_render_policy 使用：开关项目级同场景温和色调统一。已迁移，update_panel_director 会忽略并在 summary 提示" },
                    "model_override": { "type": "string", "maxLength": 120, "pattern": "^$|^[A-Za-z0-9._\\-/:]+$", "description": "update_panel_director 可选，分格生图模型覆写（空串清除覆盖跟随全局；可填模型 ID 如 gpt-image-2.6-sunburst / agnes-image-2.5-flash，或绘图模型库中 IMAGE 档案的 ID/名称）" },
                    "warm_glow_strength": { "type": "number", "minimum": 0.0, "maximum": 0.6, "description": "仅 update_project_render_policy 使用（可选）：基于最新章节状态更新章节级空间柔光 Bloom 强度（0.0–0.6）。update_panel_director 会忽略并在 summary 提示" },
                    "repair_preset": { "type": "string", "description": "prepare_panel_repair 可选，语义修补预设：${WebtoonRepairSemanticPreset.entries.joinToString(" / ") { it.name }} 或中文别名，默认 FACE_EYES" }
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
                    "export_strips": { "type": "boolean", "description": "交付拼接条漫长图。两种图片选项都省略时按原版式交付，否则仅交付指定图片。" },
                    "export_pages": { "type": "boolean", "description": "交付单页图。条漫自动分页，保留原稿版式，PDF 与 CBZ 始终使用原版式。" },
                    "export_pdf": {
                        "type": "boolean",
                        "description": "是否同时导出 PDF 漫画书，默认 false"
                    },
                    "allow_old_images": { "type": "boolean", "description": "仅在用户明确同意沿用待重绘旧图时设为 true，默认 false，仍检查质检与完整性" },
                    "export_cbz": {
                      "type": "boolean",
                      "description": "是否同时导出 CBZ 漫画归档包，默认 false"
                    }
                  }
                }
            """.trimIndent()
        ),
        AgentToolSpec(
            name = TOOL_EXPORT_COMIC_OMNIBUS,
            displayTitle = "导出多话漫画合集",
            description = "按指定 chapter_ids 顺序将已完成出图且阅读方向相同的话次装订为 PDF/CBZ 单行本。自动复用或本地重排页面，不调用生图模型；同一话的不同版本必须使用准确 ID。",
            parametersSchemaJson = """
                {
                  "type": "object",
                  "properties": {
                    "project_id": { "type": "string" },
                    "chapter_ids": { "type": "array", "minItems": 1, "uniqueItems": true, "items": { "type": "string" } },
                    "primary_only": { "type": "boolean", "description": "整书按阅读顺序仅装订主稿，与 chapter_ids 互斥。主稿缺失或冲突时停止。" },
                    "allow_old_images": { "type": "boolean", "description": "仅在用户明确同意沿用待重绘旧图时设为 true，默认 false，仍检查质检与完整性" },
                    "title": { "type": "string", "minLength": 1, "maxLength": 100 },
                    "export_pdf": { "type": "boolean", "description": "默认 true" },
                    "export_cbz": { "type": "boolean", "description": "默认 false" },
                    "include_cover_and_toc": { "type": "boolean", "description": "可选，是否在合集开头生成单行本定制封面与目录页，默认 false" },
                    "author_name": { "type": "string", "maxLength": 100, "description": "可选，单行本封面作者署名" }
                  },
                  "required": ["title"]
                }
            """.trimIndent()
        )
    )
}

/** Inherited by every concurrent panel, repair and vision request. */
class ComicCallBudget(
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

    suspend fun ensureCurrent() {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw CancellationException("漫画工程已切换")
    }

    suspend fun verify() {
        ensureCurrent()
        verifySnapshot()
        if (projectId != NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID) {
            check(repository.observeProject(projectId).first()?.id == projectId && !repository.isProjectTrashed(projectId)) {
                "漫画工程已删除或移入回收站"
            }
        }
    }

}

/**
 * 「小说生成漫画」标准化工具执行器。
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
        runCatching { comicBookStore.listChapterSummaries(projectId, resolveComicVisionSlot() != null) }.getOrDefault(emptyList())

    suspend fun execute(
        toolName: String,
        argumentsJson: String,
        context: ToolExecutionContext,
        budgetOwner: RepositoryNovelToolExecutor? = null
    ): AgentToolExecutionResult {
        if (!supports(toolName)) {
            return AgentToolExecutionResult(
                ok = false,
                summary = "未知漫画工具: $toolName。本应用没有工具发现功能；请只使用本轮提供的漫画工具定义，不要重试该名称。",
                payloadJson = buildJsonObject {
                    put("error", "unknown_tool:$toolName")
                    put("hint", "本应用没有工具发现功能；请只使用本轮提供的漫画工具定义，不要重试该名称。")
                }.toString()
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

                NovelAgentComicTools.TOOL_EXPORT_COMIC_OMNIBUS ->
                    handleExportComicOmnibus(args, context)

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

    /** Resolve selectors once, before approval. An invalid subset must never widen to a whole chapter. */
    private fun renderSelection(args: JsonObject, chapter: ComicChapter): List<ComicPanel> {
        val keys = listOf("panel_indices", "panel_ids", "panel_index", "panel_id").filter { it in args }
        if (keys.isEmpty()) return chapter.panels
        val key = keys.singleOrNull() ?: throw IllegalArgumentException("请只使用一种分格选择方式")
        if (key == "panel_index" || key == "panel_id") return listOf(resolvePanel(chapter, args).getOrThrow())
        val values = args[key] as? JsonArray ?: throw IllegalArgumentException("$key 必须是数组")
        require(values.isNotEmpty()) { "请选择至少一格" }
        val selected = values.map { value ->
            require(value is JsonPrimitive) { "分格编号无效" }
            val panel = if (key == "panel_ids") {
                require(value.isString && value.content.isNotBlank()) { "panel_ids 必须是非空字符串列表" }
                chapter.panels.singleOrNull { it.id == value.content.trim() }
            } else {
                val index = value.intOrNull
                require(!value.isString && index != null && index > 0) { "分格序号从 1 开始" }
                chapter.panels.singleOrNull { it.panelIndex + 1 == index }
            }
            requireNotNull(panel) { "找不到分格 $value，请重新查询话次" }
        }
        require(selected.distinctBy { it.id }.size == selected.size) { "分格选择重复" }
        return selected.sortedBy { it.panelIndex }
    }

    private fun adaptationParts(args: JsonObject, number: Int, episode: Episode?): List<ComicEpisodeSplitPart> {
        require(number >= 1) { "chapter_number 必须是大于等于 1 的整数" }
        val source = args.optionalStr("custom_text").trim().ifBlank {
            episode?.let(ComicBookPlanner::sourceText).orEmpty()
        }
        require(source.isNotBlank()) { "未找到可用于改编的第 $number 章小说正文；请传入 custom_text 或先导入对应章节原著" }
        val title = args.optionalStr("title").trim().ifBlank { episode?.title.orEmpty().trim() }
        return ComicScriptAdapter.splitChapterIntoEpisodes(number, title, source,
            targetPanelsPerEpisode = args.int("target_panel_count")).also { parts ->
            parts.forEach { ComicScriptAdapter.completeChunks(it.text) }
        }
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
        val inspect = tool == NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY
        val inpaint = tool == NovelAgentComicTools.TOOL_INPAINT_COMIC_PANEL
        val singlePanelTool = inspect || tool == NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL || inpaint
        if (singlePanelTool) {
            require("panel_ids" !in args && "panel_indices" !in args) { "单格操作请提供 panel_id 或 panel_index" }
            require("panel_id" !in args || "panel_index" !in args) { "分格 ID 和序号只能提供一种" }
        }
        val target = if (tool == NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL || inpaint ||
            (inspect && ("panel_id" in args || "panel_index" in args))) {
            resolvePanel(requireNotNull(chapter), args).getOrThrow()
        } else null
        val render = tool == NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS
        val requested = if (render) renderSelection(args, requireNotNull(chapter))
            else target?.let { listOf(it) } ?: chapter?.panels.orEmpty()
        val panels = if (tool == NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY) {
            requested.filter { it.canInspectDrawing() }.also {
                require(it.isNotEmpty()) { "暂无可检查的成图，待审、待选候选和待重绘分格已跳过" }
            }
        } else requested
        if (inpaint) {
            val targetPanel = requireNotNull(target)
            require(targetPanel.hasReadableImage()) { "目标分格原图缺失或损坏，无法执行局部重绘；请先用 render_comic_panels 绘制底图" }
        }
        val candidates = if (render && "candidate_count" in args) {
            require(panels.size == 1 && listOf("panel_id", "panel_index", "panel_ids", "panel_indices").any { it in args }) {
                "生成候选时请指定一格"
            }
            val count = (args["candidate_count"] as? JsonPrimitive)?.intOrNull
            require(count != null && count in 2..4) { "候选数量须为 2 到 4 张" }
            count
        } else null
        fun imageVersions(items: List<ComicPanel>) = items.map { listOf(it.id, it.revision, it.imagePath, it.visualPrompt) }
        val version = imageVersions(panels)
        val chapterKey = chapter?.id ?: explicitId.ifBlank { "new:$number" }
        val canonical = JsonObject(args.toSortedMap())
        // Resolve selectors before billing. The first successful draw changes the image revision
        // even if a second call in the same turn addresses the same panel by a different selector.
        val targetKey = comicScope(pid, tool, chapterKey, target?.id, if (adapt) canonical else null,
            if (render) panels.map { it.id } else null, candidates)
        if (!context.claimComicTarget(targetKey)) return errorResult("该漫画操作已提交，已阻止重复调用")
        val image = repository?.resolveImageConfigForProject(pid)
        val script = if (adapt) resolveComicLlmSlot() else null
        val useVision = tool == NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY ||
            ((tool == NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS || tool == NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL ||
                inpaint) && chapter?.enableQualityGate == true)
        val visionSlot = if (useVision) resolveComicVisionSlot() else null
        val sourceNumber = chapter?.parentChapterNumber ?: number
        val sourceEpisode = if (adapt && args.optionalStr("custom_text").isBlank() && chapter?.subEpisodeIndex == null) {
            repository?.observeEpisodes(pid)?.first()?.singleOrNull { it.episodeNumber == sourceNumber }
        } else null
        val adaptationArgs = if (adapt && chapter?.subEpisodeIndex != null && args.optionalStr("custom_text").isBlank()) {
            JsonObject(args + ("custom_text" to JsonPrimitive(chapter.sourceNovelText)) +
                ("title" to JsonPrimitive(args.optionalStr("title").ifBlank { chapter.title })))
        } else args
        val parts = if (adapt) adaptationParts(adaptationArgs, sourceNumber, sourceEpisode) else emptyList()
        require(chapter?.subEpisodeIndex == null || parts.size <= 1) { "改编现有子话时正文过长，请另建分话版本" }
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
        var expectedChapter = chapter
        fun verifyChapter() {
            val expected = expectedChapter
            if (expected == null && explicitId.isBlank()) return
            val current = comicBookStore.loadChapter(pid, expected?.id ?: explicitId)
            check(if (expected == null) current == null else current != null &&
                current.createdAtMs == expected.createdAtMs && current.contentVersion == expected.contentVersion &&
                current.panels == expected.panels) { "漫画版本已变化，请重新确认" }
        }
        suspend fun perform(): AgentToolExecutionResult {
            live?.verify()
            verifyChapter()
            check(repository == null || repository.resolveImageConfigForProject(pid).sameBillingRoute(image)) { "绘图模型已变更，请重新核对模型" }
            if (adapt) check(resolveComicLlmSlot() == script) { "编剧模型已变更，请重新核对模型" }
            if (useVision) {
                check(resolveComicVisionSlot() == visionSlot) { "视觉模型已变更，请重新核对模型" }
            }
            val redraw = tool == NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL
            val prompt = if (redraw) {
                args.optionalStr("prompt_override").trim().ifBlank { target?.visualPrompt.orEmpty().trim() }
            } else if (inpaint) {
                args.optionalStr("instruction").trim()
            } else null
            val identity = comicScope(targetKey, chapter?.createdAtMs, version, prompt)
            if (!context.claimComicOperation(identity)) return errorResult("该漫画版本已提交，已阻止重复调用")
            return when (tool) {
                NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER -> handleAdaptComicChapter(resolvedArgs, context, parts, script, chapter, characters, scenes) { expectedChapter = it }
                NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS -> handleRenderComicPanels(resolvedArgs, context, requireNotNull(chapter), visionSlot, panels, candidates)
                NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL -> handleRegenerateComicPanel(resolvedArgs, context, requireNotNull(chapter), visionSlot) { output ->
                    // The same request in the next planning turn sees the revision it just produced.
                    context.claimComicOperation(comicScope(targetKey, chapter?.createdAtMs, imageVersions(listOf(output)), output.visualPrompt.trim()))
                }
                NovelAgentComicTools.TOOL_INPAINT_COMIC_PANEL -> handleInpaintComicPanel(resolvedArgs, context, requireNotNull(chapter), visionSlot) { output ->
                    context.claimComicOperation(comicScope(targetKey, chapter?.createdAtMs, imageVersions(listOf(output)), output.visualPrompt.trim()))
                }
                else -> handleInspectComicQuality(resolvedArgs, context, requireNotNull(chapter), visionSlot, panels)
            }
        }
        val repo = repository ?: return perform()
        requireNotNull(owner) { "漫画付费操作需要预算执行器" }
        val imageCost = repo.estimateImageCallCostCny(checkNotNull(image))
        val estimate = when (tool) {
            NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER -> {
                if (script == null || (script.first.requiresApiKey && script.second.isBlank()) ||
                    (!script.first.requiresApiKey && !script.first.baseUrl.startsWith("http", ignoreCase = true))) 0.0 else {
                    parts.sumOf { part ->
                        val chunks = ComicScriptAdapter.completeChunks(part.text)
                        val targets = ComicScriptAdapter.panelTargets(chunks, args.int("target_panel_count"))
                        chunks.indices.sumOf { index ->
                            val messages = ComicScriptAdapter.buildComicScriptMessages(part.title, chunks[index],
                                artStyle = parseComicArtStyle(args.optionalStr("art_style")) ?:
                                    if (parseComicFormat(args.optionalStr("format")) == ComicFormat.ILLUSTRATION_PAGE)
                                        ComicArtStyle.FINE_GRAYSCALE else ComicArtStyle.MANHWA_PAINTED,
                                format = parseComicFormat(args.optionalStr("format")) ?: ComicFormat.WEBTOON_STRIP,
                                characters = characters, scenes = scenes, targetPanelCount = targets[index], chunkAllocation = true,
                                isLastChunk = (index == chunks.lastIndex))
                            val continuity = maxOf(320, args.optionalStr("previous_chapter_context").length)
                            estimateModelRequestCny(messages.sumOf { it.content.orEmpty().length } + continuity + 128)
                        }
                    }
                }
            }
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS -> {
                if (candidates != null) {
                    val visionCost = ComicGenerationPipeline.estimateVisionCheckCny(panels.single(), visionSlot)
                    candidates * (imageCost + visionCost)
                } else ComicGenerationPipeline.estimateChapterRenderAndRepairCostCny(
                    panels = panels,
                    imageCostCny = imageCost,
                    enableQualityGate = useVision,
                    visionProfile = visionSlot?.first,
                    visionApiKey = visionSlot?.second.orEmpty()
                )
            }
            NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL -> {
                val panel = requireNotNull(target)
                val visionEst = 2 * ComicGenerationPipeline.estimateVisionCheckCny(panel, visionSlot,
                    args.optionalStr("prompt_override").ifBlank { panel.visualPrompt })
                val drawMultiplier = if (useVision) 4 else 2
                imageCost * drawMultiplier + visionEst
            }
            NovelAgentComicTools.TOOL_INPAINT_COMIC_PANEL -> {
                val panel = requireNotNull(target)
                val instruction = args.optionalStr("instruction").trim()
                val visionEst = 2 * ComicGenerationPipeline.estimateVisionCheckCny(panel, visionSlot,
                    (if (instruction.isNotBlank()) instruction else panel.visualPrompt) + " local inpaint")
                val drawMultiplier = if (useVision) 4 else 2
                imageCost * drawMultiplier + visionEst
            }
            else -> {
                val heal = args.bool("auto_regenerate") == true
                panels.sumOf { panel ->
                    val readable = panel.hasReadableImage()
                    val vision = ComicGenerationPipeline.estimateVisionCheckCny(panel, visionSlot)
                    val inspection = if (readable) vision else 0.0
                    val repair = if (heal && (!readable || visionSlot != null ||
                            panel.qualityStatus == ComicQualityStatus.VISION_FAILED)) imageCost + vision else 0.0
                    inspection + repair
                }
            }
        }
        val label = when {
            candidates != null -> "第 $number 话第 ${panels.single().panelIndex + 1} 格生成 $candidates 张候选图"
            render -> "第 $number 话绘制 ${panels.size} 格（含重试上限）"
            adapt -> "第 $sourceNumber 章改编为 ${parts.size} 话分镜草稿"
            else -> "第 $number 话 ${target?.let { "第 ${it.panelIndex + 1} 格" }.orEmpty()} $tool（含重试上限）"
        }
        val result = owner.runBudgeted(pid, scope, tool, label, estimate, context, number) {
            val guard = requireNotNull(live).withSnapshot {
                if (adapt) verifyChapter()
                else check(repo.resolveImageConfigForProject(pid).sameBillingRoute(image)) { "绘图模型已变更，请重新核对模型" }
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
        val chapters = comicBookStore.listChapters(projectId).sortedWith(comicReadingOrder)
        val requireVision = resolveComicVisionSlot() != null
        val summaries = chapters.map { it.toSummary(requireVision) }

        val payload = buildJsonObject {
            put("project_id", projectId)
            put("chapter_count", chapters.size)
            put(
                "chapters",
                buildJsonArray {
                    chapters.forEachIndexed { index, chapter ->
                        val summary = summaries[index]
                        val pagePaths = chapter.pages.mapNotNull {
                            it.renderedPagePath.trim().takeIf(String::isNotEmpty)
                        }
                        add(
                            buildJsonObject {
                                put("chapter_id", summary.id)
                                put("chapter_number", summary.chapterNumber)
                                put("source_chapter_number", chapter.parentChapterNumber ?: chapter.chapterNumber)
                                chapter.subEpisodeIndex?.let { put("sub_episode_index", it) }
                                chapter.subEpisodeTotal?.let { put("sub_episode_total", it) }
                                put("primary_edition", chapter.isPrimaryEdition)
                                put("edition_label", chapter.editionLabel)
                                put("source_range", chapter.sourceCharRangeLabel)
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
        val totalReady = summaries.sumOf { it.readyPanelCount }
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
        val panelOffset = (args.int("panel_offset") ?: 0).coerceAtLeast(0)
        val panelLimit = args.int("panel_limit")?.coerceIn(1, 120)
        val pagedPanels = if (panelLimit == null) {
            orderedPanels.drop(panelOffset)
        } else {
            orderedPanels.drop(panelOffset).take(panelLimit)
        }
        val nextOffset = panelOffset + pagedPanels.size
        val hasMorePanels = nextOffset < orderedPanels.size
        val requireVision = resolveComicVisionSlot() != null
        val readyCount = orderedPanels.count { it.isProductionReady(chapter.enableQualityGate, requireVision) }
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
            put("panel_offset", panelOffset)
            put("returned_panel_count", pagedPanels.size)
            put("has_more_panels", hasMorePanels)
            if (hasMorePanels) put("next_panel_offset", nextOffset)
            put("ready_panel_count", readyCount)
            putPanelFollowUp(chapter)
            put("failed_panel_count", failedCount)
            put("page_count", orderedPages.size)
            put("warm_glow_strength", chapter.tonePostProcess?.warmGlowStrength ?: 0f)
            put("hook_ending", chapter.hookEnding)
            put("can_undo", comicBookStore.canUndo(projectId, chapter.id))
            put("content_version", chapter.contentVersion)
            put("continuity_notes", chapter.continuityNotes)
            put("primary_edition", chapter.isPrimaryEdition)
            put("can_redo", comicBookStore.canRedo(projectId, chapter.id))
            put("fidelity_issues", buildJsonArray {
                currentFidelityIssues(chapter).forEach { issue ->
                    add(buildJsonObject {
                        put("issue_id", issue.id)
                        put("kind", issue.kind.name)
                        put("speaker", issue.speaker)
                        put("dialogue", issue.dialogueText)
                        issue.matchedPanelId?.let { put("panel_id", it) }
                    })
                }
            })
            put("author_name", chapter.authorName)
            put("include_cover_page", chapter.includeCoverPage)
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
                    pagedPanels.forEach { panel ->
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
                                put("history_images", buildJsonArray {
                                    panel.historyImagePaths.forEachIndexed { index, path ->
                                        add(buildJsonObject {
                                            put("history_index", index + 1)
                                            put("image_path", path)
                                        })
                                    }
                                })
                                put("quality_score", panel.qualityScore)
                                put("quality_status", panel.qualityStatus.name)
                                put("needs_redraw", panel.needsRedraw)
                                panel.sourceRange?.let { range ->
                                    put("source_start", range.start + 1)
                                    put("source_end", range.endExclusive)
                                    put("source_matched", range.matchedText)
                                    put("source_excerpt", range.excerpt(chapter.sourceNovelText).take(240))
                                }
                                put("candidates", JsonArray(panel.candidates.map(::candidatePayload)))
                                put("model_override", panel.modelOverride)
                                put("gutter_transition", panel.gutterTransition?.name.orEmpty())
                                put("action_beat", panel.actionBeat.name)
                                put("eye_line", panel.eyeLine.name)
                                panel.director?.let { d ->
                                    put("spatial_anchor", d.spatialAnchor)
                                    put("dominant_character", d.dominantCharacterName)
                                    put("wardrobe_state", d.wardrobeState)
                                    put("lighting_preset", d.lightingPreset)
                                }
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
        parts: List<ComicEpisodeSplitPart>,
        resolvedLlm: Pair<AgentModelProfile, String>?,
        replaced: ComicChapter?,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        onFirstSaved: (ComicChapter) -> Unit
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val chapterNumber = args.int("chapter_number") ?: 1
        if (chapterNumber < 1) {
            return errorResult("参数校验失败：chapter_number 必须是大于等于 1 的整数")
        }

        val rawFormat = args.optionalStr("format")
        val format = if (rawFormat.isBlank()) {
            replaced?.format ?: ComicFormat.WEBTOON_STRIP
        } else {
            parseComicFormat(rawFormat)
                ?: return errorResult("参数校验失败：不支持的漫画形态 '$rawFormat'，可选 webtoon_strip/条漫、manga_page/页漫 或 illustration_page/插画页漫")
        }

        val rawStyle = args.optionalStr("art_style")
        val artStyle = if (rawStyle.isBlank()) {
            replaced?.artStyle ?: if (format == ComicFormat.ILLUSTRATION_PAGE) ComicArtStyle.FINE_GRAYSCALE else ComicArtStyle.MANHWA_PAINTED
        } else {
            parseComicArtStyle(rawStyle)
                ?: return errorResult(
                    "参数校验失败：不支持的漫画画风 '$rawStyle'，可选 ANIME_CEL(日漫)/MANHWA_PAINTED(韩漫)/" +
                        "GUOFENG_INK(国风)/BW_MANGA_TONE(黑白)/AMERICAN_COMIC(美漫)/CINEMATIC_REALISM(写实)/FINE_GRAYSCALE(精细灰阶插画)"
                )
        }

        val explicitChapterId = args.optionalStr("chapter_id").trim()
        val resolvedTitle = parts.first().title
        validateSafeIdentifier(projectId, "project_id")
        if (explicitChapterId.isNotBlank()) validateSafeIdentifier(explicitChapterId, "chapter_id")

        args.int("target_panel_count")?.let {
            require(it in 4..ComicScriptAdapter.MAX_LLM_PANELS) {
                "target_panel_count 必须为 4 到 ${ComicScriptAdapter.MAX_LLM_PANELS}（商业长话超 24 格自动分批，单话上限 ${ComicScriptAdapter.MAX_LLM_PANELS} 格）"
            }
        }
        val rawDirection = args.optionalStr("reading_direction")
        val readingDirection = if (rawDirection.isBlank()) replaced?.readingDirection ?: ComicReadingDirection.LTR else
            parseReadingDirection(rawDirection) ?: return errorResult("参数校验失败：不支持的 reading_direction '$rawDirection'，可选 LTR 或 RTL")
        val selected = if ("selected_character_names" in args) {
            val names = args["selected_character_names"] as? JsonArray ?: return errorResult("角色列表必须是数组")
            names.map {
                require(it is JsonPrimitive && it.isString && it.content.isNotBlank()) { "角色名不能为空" }
                it.content.trim()
            }.distinct()
        } else replaced?.selectedCharacterNames
        val seed = if ("seed" in args) {
            val rawSeed = args["seed"]
            if (rawSeed == null || rawSeed is JsonNull) null
            else requireNotNull((rawSeed as? JsonPrimitive)?.longOrNull) { "seed 必须是整数或 null" }
        } else replaced?.seed
        val aspect = when (val raw = args.optionalStr("aspect").trim()) {
            "" -> replaced?.defaultAspect ?: if (format == ComicFormat.ILLUSTRATION_PAGE) ComicPanelAspect.PORTRAIT_2_3 else run {
                val ratio = repository?.observeProject(projectId)?.first()?.aspectRatio
                ComicPanelAspect.entries.firstOrNull { it.ratioLabel == ratio || it.name == ratio }
                    ?: ComicPanelAspect.PORTRAIT_3_4
            }
            else -> ComicPanelAspect.entries.singleOrNull { it.ratioLabel == raw || it.name == raw }
                ?: return errorResult("不支持的画幅 $raw")
        }

        context.onStatusUpdate(
            "正在将第 $chapterNumber 话《$resolvedTitle》改编为${artStyle.label}${format.label}分镜..."
        )

        currentCoroutineContext()[ComicCallBudget]?.verify()
        var backup: ComicChapter? = null
        val enableQualityGate = args.bool("enable_quality_gate") ?: replaced?.enableQualityGate ?: false
        val split = parts.size > 1
        val firstContinuity = args.optionalStr("previous_chapter_context").trim().ifBlank {
            ComicGenerationPipeline.resolvePreviousChapterContinuity(comicBookStore, projectId,
                replaced?.parentChapterNumber ?: chapterNumber, if (split) parts.first().subEpisodeIndex else replaced?.subEpisodeIndex)
        }
        val targetCount = args.int("target_panel_count") ?: 0
        suspend fun adaptPart(index: Int, id: String, firstId: String, previous: ComicChapter?): ComicChapter {
            currentCoroutineContext().ensureActive()
            val part = parts[index]
            val continuity = if (previous == null) firstContinuity else ComicScriptAdapter.summarizePreviousChapterContinuity(previous)
            if (split) context.onStatusUpdate("正在改编${part.displayLabel}（${index + 1}/${parts.size}）")
            return comicGenerationPipeline.adaptChapter(
                projectId = projectId,
                chapterId = id,
                chapterTitle = part.title,
                chapterText = part.text,
                artStyle = artStyle,
                format = format,
                characters = characters,
                scenes = scenes,
                llmProfile = resolvedLlm?.first,
                apiKey = resolvedLlm?.second.orEmpty(),
                chapterNumber = if (split) part.chapterNumber else chapterNumber,
                targetPanelCount = targetCount,
                readingDirection = readingDirection,
                previousChapterContext = continuity,
                enableQualityGate = enableQualityGate,
                selectedCharacterNames = selected,
                seed = seed,
                aspectOverride = aspect,
                sourceCharRangeLabel = if (split) part.charRangeLabel else replaced?.sourceCharRangeLabel.orEmpty(),
                parentChapterNumber = if (split) part.parentChapterNumber else replaced?.parentChapterNumber,
                subEpisodeIndex = if (split) part.subEpisodeIndex else replaced?.subEpisodeIndex,
                subEpisodeTotal = if (split) part.subEpisodeTotal else replaced?.subEpisodeTotal,
                groupId = if (split) firstId else replaced?.groupId.orEmpty(),
                editionLabel = replaced?.editionLabel.orEmpty(),
                verifyInitial = { initial ->
                    check(initial == if (index == 0) replaced else null) { "原稿已变化，请重新确认改编" }
                    // The edition is still locked here. Never back up a deleted or superseded draft.
                    if (initial != null) backup = comicBookStore.saveChapter(initial.copy(
                        id = "backup_${UUID.randomUUID()}", title = "${initial.title}（改编前备份）", isPrimaryEdition = false,
                        panels = initial.panels.map { it.copy(renderedPath = "") },
                        pages = initial.pages.map { it.copy(renderedPagePath = "") },
                        exportedStripPaths = emptyList(), exportedPdfPath = "", exportedCbzPath = "", exportedCoverPath = "", exportedVersion = null
                    ))
                }
            )
        }
        val adapted = if (explicitChapterId.isBlank() && resolvedLlm != null &&
            ComicGenerationPipeline.billableScript(resolvedLlm.first, resolvedLlm.second)) {
            // Scope the temporary identity to this chat and the resolved script inputs, not the
            // planner's changing call ID or unrelated image settings. Never store credentials.
            val prompt = ComicScriptAdapter.buildComicScriptMessages(resolvedTitle, "", artStyle, format,
                ComicGenerationPipeline.filterCharactersForComic(characters, selected), scenes,
                targetPanelCount = targetCount, previousChapterContext = firstContinuity)
            val model = resolvedLlm.first
            // Keep the original draft key even when the preview's panel estimate changes.
            val sourceDigest = comicRequestDigest(*parts.map { part ->
                val legacy = if (targetCount > 0) part else part.copy(
                    estimatedPanels = ComicScriptAdapter.legacyDraftPanelEstimate(part.text))
                comicRequestDigest(Json.encodeToString(legacy))
            }.toTypedArray())
            val digest = comicRequestDigest(context.sessionId, projectId, sourceDigest,
                artStyle.name, format.name, readingDirection.name, aspect.name, targetCount.toString(),
                Json.encodeToString(selected), seed?.toString(), enableQualityGate.toString(),
                model.providerKind.name, model.baseUrl, model.modelName, model.temperature.toString(),
                model.maxTokens.toString(), model.thinkingEnabled.toString(), model.thinkingEffort.name,
                *prompt.map { it.content }.toTypedArray())
            comicBookStore.resumeAgentDraft(projectId, digest, parts, onFirstSaved, ::adaptPart)
        } else {
            // An explicit ID already locates its checkpoint and must keep the overwrite approval path.
            fun newId() = "comic_ch_${chapterNumber}_${UUID.randomUUID()}"
            val firstId = explicitChapterId.ifBlank { newId() }
            buildList<ComicChapter> {
                for (index in parts.indices) {
                    val saved = adaptPart(index, if (index == 0) firstId else newId(), firstId, lastOrNull())
                    if (index == 0) onFirstSaved(saved)
                    add(saved)
                }
            }
        }
        val chapter = adapted.first()

        val previewPanels = chapter.panels.sortedBy { it.panelIndex }.take(3)
        val payload = buildJsonObject {
            backup?.let { put("backup_chapter_id", it.id) }
            put("chapter_ids", JsonArray(adapted.map { JsonPrimitive(it.id) }))
            put("chapter_count", adapted.size)
            put("total_panels", adapted.sumOf { it.panels.size })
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
            put("truncated", adapted.any { it.truncated })
            put("processed_chars", adapted.sumOf { it.processedChars })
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
            backup?.let { add("原稿已保存为《${it.title}》") }
            if (adapted.any { it.truncated }) add("部分原文未完成改编，请检查分话范围")
            val reports = adapted.mapNotNull { it.fidelityReport }
            val missing = reports.sumOf { it.missingSnippets.size }
            if (missing > 0) add("对白覆盖 ${reports.sumOf { it.coveredDialogues }}/${reports.sumOf { it.totalNovelDialogues }}，$missing 条对白待补充")
        }
        return AgentToolExecutionResult(
            ok = true,
            summary = buildString {
                if (split) append("已将第 $chapterNumber 章拆为 ${adapted.size} 话分镜草稿，共 ${adapted.sumOf { it.panels.size }} 格")
                else append("已将第 ${chapter.chapterNumber} 话《${chapter.title}》改编为${chapter.artStyle.label}${chapter.format.label}分镜（共 ${chapter.panels.size} 格）")
                if (adaptationNotes.isNotEmpty()) {
                    append("；")
                    append(adaptationNotes.joinToString("，"))
                }
            },
            payloadJson = payload.toString()
        )
    }

    private fun candidatePayload(candidate: ComicPanelCandidate) = buildJsonObject {
        put("candidate_id", candidate.id)
        put("image_path", candidate.imagePath)
        put("quality_status", candidate.qualityStatus.name)
        if (candidate.qualityStatus in setOf(ComicQualityStatus.VISION_PASSED, ComicQualityStatus.VISION_FAILED)) {
            put("quality_score", candidate.qualityScore)
        }
    }

    private suspend fun handleRenderComicPanels(
        args: JsonObject,
        context: ToolExecutionContext,
        chapter: ComicChapter,
        visionSlot: Pair<AgentModelProfile, String>?,
        selected: List<ComicPanel>,
        candidateCount: Int?
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val requestedConcurrency = args.int("max_concurrency")
        if (requestedConcurrency != null && requestedConcurrency < 1) {
            return errorResult("参数校验失败：max_concurrency 必须是大于等于 1 的整数")
        }
        val configuredLimit = modelSlotStore?.resolveProfile(AgentModelSlot.IMAGE)
            ?.maxConcurrency?.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT)
            ?: repository?.resolveImageGenerationConcurrency()?.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT)
            ?: 2
        val maxConcurrency = (requestedConcurrency ?: configuredLimit).coerceIn(1, configuredLimit)

        val creationContext = loadCreationContextMaps(args, context, chapter.selectedCharacterNames)
        val effectiveGate = if (chapter.enableQualityGate) qualityGate ?: ComicQualityGate(llmBackend = null) else null
        val panelIds = selected.map { it.id }.toSet()
        check(chapter.panels.filter { it.id in panelIds }.sortedBy { it.panelIndex } == selected.sortedBy { it.panelIndex }) {
            "待绘制分格已发生变化，请重新选择"
        }
        if (candidateCount != null) {
            val target = selected.single()
            context.onStatusUpdate("正在为第 ${target.panelIndex + 1} 格绘制 $candidateCount 张候选图…")
            val updated = comicGenerationPipeline.generatePanelCandidates(
                projectId, chapter.id, target.id, candidateCount,
                expectedChapter = chapter,
                characterPortraitMap = creationContext.characterPortraitMap,
                sceneReferenceMap = creationContext.sceneReferenceMap,
                characterAppearanceAnchors = creationContext.characterAppearanceAnchors,
                sceneConsistencyAnchors = creationContext.sceneConsistencyAnchors,
                qualityGate = effectiveGate, qualityLlmProfile = visionSlot?.first, qualityApiKey = visionSlot?.second.orEmpty(),
                referenceContext = ComicRenderReferenceContext.from(creationContext),
                maxConcurrency = maxConcurrency
            )
            val oldIds = target.candidates.map { it.id }.toSet()
            val fresh = updated.panels.single { it.id == target.id }.candidates.filterNot { it.id in oldIds }
            val succeededCount = fresh.size.coerceAtMost(candidateCount)
            val failedCount = (candidateCount - succeededCount).coerceAtLeast(0)
            return AgentToolExecutionResult(succeededCount == candidateCount,
                if (failedCount == 0) "已生成 ${fresh.size} 张候选图，原图保留，等待选择"
                else "候选图批次结束：成功 $succeededCount/$candidateCount 张，失败或跳过 $failedCount 张；已生成的候选图已保留",
                buildJsonObject {
                    put("project_id", projectId)
                    put("chapter_id", chapter.id)
                    put("chapter_number", chapter.chapterNumber)
                    put("title", chapter.title)
                    putChapterProgress(updated, visionSlot != null, freshCandidatePanelId = target.id)
                    put("panel_index", target.panelIndex + 1)
                    put("panel_id", target.id)
                    put("requested_candidate_count", candidateCount)
                    put("generated_candidate_count", succeededCount)
                    put("failed_candidate_count", failedCount)
                    put("candidates", JsonArray(fresh.map(::candidatePayload)))
                }.toString(), artifactPaths = fresh.map { it.imagePath })
        }
        context.onStatusUpdate("正在绘制《${chapter.title}》漫画分格（共 ${selected.size} 格）...")

        val rendered = comicGenerationPipeline.renderChapterPanels(
            projectId = projectId,
            chapterId = chapter.id,
            expectedChapter = chapter,
            characterPortraitMap = creationContext.characterPortraitMap,
            onProgress = { completed, total, _ ->
                context.onStatusUpdate("正在绘制《${chapter.title}》漫画分格 ($completed/$total)...")
            },
            maxConcurrency = maxConcurrency,
            sceneReferenceMap = creationContext.sceneReferenceMap,
            characterAppearanceAnchors = creationContext.characterAppearanceAnchors,
            sceneConsistencyAnchors = creationContext.sceneConsistencyAnchors,
            seed = chapter.seed,
            qualityGate = effectiveGate,
            qualityLlmProfile = visionSlot?.first,
            qualityApiKey = visionSlot?.second.orEmpty(),
            autoHealFailedPanels = effectiveGate != null,
            panelIds = panelIds,
            referenceContext = ComicRenderReferenceContext.from(creationContext)
        )

        val orderedPanels = rendered.panels.filter { it.id in panelIds }.sortedBy { it.panelIndex }
        val (readyPanels, unfinished) = orderedPanels.partition { !it.needsRedraw && it.meetsQuality(effectiveGate, visionSlot?.first) }
        val (awaitingReview, failedPanels) = unfinished.partition { !it.needsRedraw && it.needsVisionReview() && it.hasReadableImage() }
        val previewArtifacts = readyPanels
            .mapNotNull { it.imagePath.trim().takeIf(String::isNotEmpty) }
            .take(4)

        val payload = buildJsonObject {
            put("project_id", rendered.projectId)
            put("chapter_id", rendered.id)
            put("chapter_number", rendered.chapterNumber)
            put("title", rendered.title)
            put("total_panels", orderedPanels.size)
            put("chapter_panel_count", rendered.panels.size)
            put("selected_panel_ids", JsonArray(orderedPanels.map { JsonPrimitive(it.id) }))
            put("preview_panels", buildJsonArray {
                readyPanels.take(4).forEach { panel -> add(buildJsonObject {
                    put("panel_id", panel.id)
                    put("panel_index", panel.panelIndex + 1)
                    put("image_path", panel.imagePath)
                }) }
            })
            put("ready_panel_count", readyPanels.size)
            put("chapter_ready_panel_count", readyPanels.size + rendered.panels.count {
                it.id !in panelIds && it.isProductionReady(rendered.enableQualityGate, visionSlot != null)
            })
            putPanelFollowUp(rendered)
            put("pending_review_panel_ids", JsonArray(awaitingReview.map { JsonPrimitive(it.id) }))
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

        val summaryText = if (unfinished.isEmpty()) {
            "《${rendered.title}》漫画分格绘制完成：已就绪 ${readyPanels.size}/${orderedPanels.size} 格"
        } else {
            "《${rendered.title}》漫画分格绘制结束：已就绪 ${readyPanels.size}/${orderedPanels.size} 格，失败 ${failedPanels.size} 格" +
                if (awaitingReview.isEmpty()) "" else "，${awaitingReview.size} 格已保留底图，请仅补做视觉质检"
        }

        return AgentToolExecutionResult(
            // A retained image awaiting review is recoverable without another draw, but a real
            // failure makes this a partial failure even when sibling panels succeeded.
            ok = failedPanels.isEmpty(),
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
            if (!fontScaleDouble.isFinite() || fontScaleDouble < 0.5 || fontScaleDouble > 2.0) {
                return errorResult("参数校验失败：bubbles[$idx].font_scale 必须在 0.5 到 2.0 之间")
            }
            val fontScale = fontScaleDouble.toFloat()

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
            putChapterProgress(updatedChapter)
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
        chapter: ComicChapter,
        visionSlot: Pair<AgentModelProfile, String>? = null,
        onRedrawn: (ComicPanel) -> Unit
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val panel = resolvePanel(chapter, args).getOrElse { err ->
            return errorResult(err.message.orEmpty().ifBlank { "未找到目标分格" })
        }

        val promptOverride = args.optionalStr("prompt_override").trim().ifBlank { null }
        val creationContext = loadCreationContextMaps(args, context, chapter.selectedCharacterNames)
        val effectiveGate = if (chapter.enableQualityGate) qualityGate ?: ComicQualityGate(llmBackend = null) else null

        context.onStatusUpdate("正在定点重绘《${chapter.title}》第 ${panel.panelIndex + 1} 格...")

        val updatedChapter = comicGenerationPipeline.regenerateSinglePanel(
            projectId = projectId,
            chapterId = chapter.id,
            expectedChapter = chapter,
            panelId = panel.id,
            promptOverride = promptOverride,
            characterPortraitMap = creationContext.characterPortraitMap,
            sceneReferenceMap = creationContext.sceneReferenceMap,
            characterAppearanceAnchors = creationContext.characterAppearanceAnchors,
            sceneConsistencyAnchors = creationContext.sceneConsistencyAnchors,
            seed = chapter.seed,
            qualityGate = effectiveGate,
            qualityLlmProfile = visionSlot?.first,
            qualityApiKey = visionSlot?.second.orEmpty(),
            autoHealFailedPanels = effectiveGate != null,
            referenceContext = ComicRenderReferenceContext.from(creationContext)
        )

        val updatedPanel = updatedChapter.panels.first { it.id == panel.id }
        val produced = updatedPanel.revision > panel.revision && updatedPanel.hasReadableImage()
        val awaitingReview = produced && updatedPanel.needsVisionReview()
        val succeeded = produced && updatedPanel.isUsable() && updatedPanel.failureReason.isBlank()
        if (succeeded || awaitingReview) onRedrawn(updatedPanel)

        val payload = buildJsonObject {
            put("project_id", updatedChapter.projectId)
            put("chapter_id", updatedChapter.id)
            put("chapter_number", updatedChapter.chapterNumber)
            put("title", updatedChapter.title)
            put("panel_id", updatedPanel.id)
            put("panel_index", updatedPanel.panelIndex + 1)
            putChapterProgress(updatedChapter, visionSlot != null)
            put("revision", updatedPanel.revision)
            put("status", updatedPanel.status.name)
            put("visual_prompt", updatedPanel.visualPrompt)
            if (awaitingReview) put("pending_review_panel_ids", JsonArray(listOf(JsonPrimitive(updatedPanel.id))))
            else put("image_path", updatedPanel.imagePath)
            put("redraw_succeeded", succeeded)
            put("prompt_override_applied", produced && promptOverride != null)
            if (!produced) put("error", sanitizeMessage(updatedPanel.failureReason.ifBlank { updatedPanel.errorMessage }.ifBlank { "未生成新图片" }))
        }

        val summaryText = if (succeeded) {
            "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格重绘完成（revision=${updatedPanel.revision}）"
        } else if (awaitingReview) {
            "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格已保留底图，请仅补做视觉质检，无需重绘"
        } else {
            val reason = sanitizeMessage(updatedPanel.failureReason.ifBlank { updatedPanel.errorMessage }.ifBlank { "单格重绘失败" })
            "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格重绘失败：$reason"
        }

        return AgentToolExecutionResult(
            ok = succeeded || awaitingReview,
            summary = summaryText,
            payloadJson = payload.toString(),
            artifactPaths = if (succeeded) listOf(updatedPanel.imagePath) else emptyList()
        )
    }

    private suspend fun handleInpaintComicPanel(
        args: JsonObject,
        context: ToolExecutionContext,
        chapter: ComicChapter,
        visionSlot: Pair<AgentModelProfile, String>? = null,
        onEdited: (ComicPanel) -> Unit
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val panel = resolvePanel(chapter, args).getOrElse { err ->
            return errorResult(err.message.orEmpty().ifBlank { "未找到目标分格" })
        }

        val rawPreset = args.optionalStr("repair_preset").trim()
        val preset = if (rawPreset.isEmpty()) WebtoonRepairSemanticPreset.FACE_EYES else {
            WebtoonRepairSemanticPreset.entries.firstOrNull {
                it.name.equals(rawPreset, ignoreCase = true) || it.label == rawPreset
            } ?: return errorResult(
                "参数校验失败：不支持的 repair_preset：$rawPreset（可选 ${WebtoonRepairSemanticPreset.entries.joinToString("/") { it.name }} 或中文 label）"
            )
        }
        val customInstruction = args.optionalStr("instruction").trim()
        val instruction = customInstruction.ifEmpty { preset.instruction }
        val useAutoMask = args.bool("use_auto_mask") ?: true

        val creationContext = loadCreationContextMaps(args, context, chapter.selectedCharacterNames)
        val effectiveGate = if (chapter.enableQualityGate) qualityGate ?: ComicQualityGate(llmBackend = null) else null

        context.onStatusUpdate("正在局部重绘《${chapter.title}》第 ${panel.panelIndex + 1} 格（${preset.label}）...")

        var tempMaskFile: File? = null
        var usedAutoMask = false
        var maskSource = "disabled"
        var maskFallbackNote = ""
        var regionReport: ComicRegionEditReport? = null
        var updatedChapter: ComicChapter
        try {
            var maskFileToUse: File? = null
            if (useAutoMask) {
                val srcFile = panel.imagePath.trim().takeIf { it.isNotEmpty() }?.let(::File)
                if (panel.hasReadableImage() && srcFile != null && srcFile.isFile && srcFile.length() > 0L) {
                    try {
                        val detectedFace = ComicBubblePlacement.detectPrimaryFaceBox(srcFile)
                        val targetBox = preset.resolveBoxAroundFace(detectedFace)
                        val outMask = File.createTempFile("agent_inpaint_mask_", ".png", srcFile.parentFile)
                        val rendered = ComicBubblePlacement.renderSemanticMaskPng(srcFile, targetBox, outMask) &&
                            outMask.isFile && outMask.length() > 0L
                        if (rendered) {
                            tempMaskFile = outMask
                            maskFileToUse = outMask
                            usedAutoMask = true
                            maskSource = if (detectedFace != null) "dynamic_face_or_skin" else "default_fallback"
                        } else {
                            runCatching { outMask.delete() }
                            maskSource = "fallback_full_frame"
                            maskFallbackNote = "语义蒙版渲染失败，已回退为不带蒙版的局部参考重绘"
                        }
                    } catch (err: CancellationException) {
                        throw err
                    } catch (err: Exception) {
                        maskSource = "fallback_full_frame"
                        maskFallbackNote = "生成自动蒙版异常（${sanitizeMessage(err.message.orEmpty().ifBlank { err.javaClass.simpleName })}），已回退为不带蒙版的局部参考重绘"
                    }
                } else {
                    maskSource = "fallback_full_frame"
                    maskFallbackNote = "分格原图不可读，无法生成自动蒙版，已回退为不带蒙版的局部参考重绘"
                }
            }

            updatedChapter = comicGenerationPipeline.generatePanelRegionEdit(
                projectId = projectId,
                chapterId = chapter.id,
                panelId = panel.id,
                editInstruction = instruction,
                maskPngFile = maskFileToUse,
                maskCoverageDescription = if (maskFileToUse != null) {
                    "${preset.label} (${preset.name}) semantic mask region"
                } else {
                    "full-frame targeted refinement (auto mask unavailable): ${preset.label}"
                },
                characterPortraitMap = creationContext.characterPortraitMap,
                sceneReferenceMap = creationContext.sceneReferenceMap,
                characterAppearanceAnchors = creationContext.characterAppearanceAnchors,
                seed = chapter.seed,
                qualityGate = effectiveGate,
                qualityLlmProfile = visionSlot?.first,
                qualityApiKey = visionSlot?.second.orEmpty(),
                expectedChapter = chapter,
                sceneConsistencyAnchors = creationContext.sceneConsistencyAnchors,
                referenceContext = ComicRenderReferenceContext.from(creationContext),
                onRegionEditResolved = { regionReport = it }
            )
        } finally {
            tempMaskFile?.let { runCatching { it.delete() } }
        }

        val updatedPanel = updatedChapter.panels.firstOrNull { it.id == panel.id }
            ?: return errorResult("局部重绘后未找到分格 ${panel.id}")
        val produced = updatedPanel.revision > panel.revision && updatedPanel.hasReadableImage() &&
            updatedPanel.imagePath != panel.imagePath
        val awaitingReview = produced && updatedPanel.needsVisionReview()
        val succeeded = produced && updatedPanel.isUsable() && updatedPanel.failureReason.isBlank() &&
            regionReport?.succeeded != false
        if (succeeded || awaitingReview) onEdited(updatedPanel)

        val report = regionReport
        val reportMessage = report?.message.orEmpty()
        val payload = buildJsonObject {
            put("project_id", updatedChapter.projectId)
            put("chapter_id", updatedChapter.id)
            put("chapter_number", updatedChapter.chapterNumber)
            put("title", updatedChapter.title)
            put("panel_id", updatedPanel.id)
            put("panel_index", updatedPanel.panelIndex + 1)
            putChapterProgress(updatedChapter, visionSlot != null)
            put("repair_preset", preset.name)
            put("instruction", instruction)
            put("use_auto_mask", useAutoMask)
            put("mask_source", maskSource)
            put("used_auto_mask", usedAutoMask)
            put("mask_coverage_description", if (usedAutoMask) {
                "${preset.label} semantic mask"
            } else "full_frame_fallback")
            put("applied_to_image_path", true)
            put("used_candidate", false)
            if (updatedPanel.historyImagePaths.isNotEmpty()) {
                put("previous_image_preserved_in_history", true)
            }
            put("revision", updatedPanel.revision)
            put("previous_revision", panel.revision)
            put("status", updatedPanel.status.name)
            put("quality_status", updatedPanel.qualityStatus.name)
            put("visual_prompt", updatedPanel.visualPrompt)
            put("region_report", buildJsonObject {
                put("succeeded", report?.succeeded ?: succeeded)
                put("mode", report?.mode?.name.orEmpty())
                put("composite_applied", report?.compositeApplied ?: false)
                put("outside_mask_preserved", report?.outsideMaskPreserved ?: false)
                put("full_frame_refinement", report?.fullFrameRefinement ?: !usedAutoMask)
                put("masked_pixel_ratio", report?.maskedPixelRatio ?: 0f)
                put("message", reportMessage)
            })
            if (awaitingReview) put("pending_review_panel_ids", JsonArray(listOf(JsonPrimitive(updatedPanel.id))))
            else put("image_path", updatedPanel.imagePath)
            put("inpaint_succeeded", succeeded)
            if (maskFallbackNote.isNotEmpty()) put("mask_note", maskFallbackNote)
            if (!succeeded && !awaitingReview) {
                val errText = updatedPanel.failureReason.ifBlank { updatedPanel.errorMessage }
                    .ifBlank { reportMessage.ifBlank { "局部重绘未生成新图，原图已保留" } }
                put("error", sanitizeMessage(errText))
            }
        }

        val maskNoteSuffix = if (maskFallbackNote.isNotEmpty()) "（$maskFallbackNote）" else ""
        val summaryText = when {
            succeeded -> "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格局部重绘完成（${preset.label}，revision=${updatedPanel.revision}），新图已作为当前底图，旧图已保留在历史成图$maskNoteSuffix"
            awaitingReview -> "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格局部重绘已生成底图并保留，请补做视觉质检（inspect_comic_quality）$maskNoteSuffix"
            else -> {
                val reason = sanitizeMessage(updatedPanel.failureReason.ifBlank { updatedPanel.errorMessage }
                    .ifBlank { reportMessage.ifBlank { "局部重绘失败" } })
                "《${updatedChapter.title}》第 ${updatedPanel.panelIndex + 1} 格局部重绘未成功（已保留原图）：$reason$maskNoteSuffix"
            }
        }

        return AgentToolExecutionResult(
            ok = succeeded || awaitingReview,
            summary = summaryText,
            payloadJson = payload.toString(),
            artifactPaths = if (succeeded && !awaitingReview && updatedPanel.imagePath.isNotBlank()) {
                listOf(updatedPanel.imagePath)
            } else emptyList()
        )
    }

    private suspend fun handleInspectComicQuality(
        args: JsonObject,
        context: ToolExecutionContext,
        expectedChapter: ComicChapter,
        visionSlot: Pair<AgentModelProfile, String>?,
        selected: List<ComicPanel>
    ): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        var chapter = expectedChapter

        val targetPanels = selected.sortedBy { it.panelIndex }
        val livePanels = chapter.panels.associateBy { it.id }
        check(targetPanels.isNotEmpty() && targetPanels.all { livePanels[it.id] == it && it.canInspectDrawing() }) {
            "质检目标已变化，请重新确认"
        }

        val autoRegenerate = args.bool("auto_regenerate") ?: false
        val gate = qualityGate ?: ComicQualityGate(llmBackend = null)
        val visionProfile = visionSlot?.first
        val visionApiKey = visionSlot?.second.orEmpty()

        context.onStatusUpdate("正在对《${chapter.title}》执行漫画分格质量门禁检查（共 ${targetPanels.size} 格）...")

        val reviewBible = if (visionProfile != null) ComicBibleStore(comicBookStore.rootFilesDir).loadBible(projectId) else null
        val reviewMaps = if (reviewBible?.compareVisionReferences == true)
            loadCreationContextMaps(args, context, chapter.selectedCharacterNames) else ComicCreationContextMaps()
        val reportByPanelId = linkedMapOf<String, ComicPanelQualityReport>()
        val retained = mutableSetOf<String>()
        for (panel in targetPanels) {
            if (visionProfile == null && panel.qualityStatus != ComicQualityStatus.NOT_CHECKED &&
                panel.qualityStatus != ComicQualityStatus.LOCAL_ONLY && panel.hasReadableImage()) retained += panel.id
            val report = if (panel.id in retained && panel.needsVisionReview()) {
                ComicPanelQualityReport(panel.id, panel.panelIndex, false, panel.qualityScore,
                    "请恢复视觉模型后补检，已保留原图和评分", status = ComicQualityStatus.VISION_ERROR)
            } else if (panel.id in retained && panel.qualityStatus == ComicQualityStatus.VISION_FAILED) {
                ComicPanelQualityReport(panel.id, panel.panelIndex, false, panel.qualityScore,
                    panel.failureReason.ifBlank { panel.qualityStatus.label }, status = panel.qualityStatus,
                    suggestedPromptFix = panel.recheckResult?.suggestedPromptFix.orEmpty().ifBlank { "请按原画面要求重新绘制" })
            } else if (panel.id in retained) {
                ComicPanelQualityReport(panel.id, panel.panelIndex, true, panel.qualityScore,
                    "本次仅核对底图，沿用此前通过的视觉评分", status = panel.qualityStatus)
            } else gate.inspectPanel(
                panel = panel,
                artStyle = chapter.artStyle,
                visionProfile = visionProfile,
                apiKey = visionApiKey,
                references = comicGenerationPipeline.reviewImages(chapter, panel, reviewBible, reviewMaps),
                visionCall = comicGenerationPipeline.visionCall(projectId, chapter.id) {
                    val live = comicBookStore.loadChapter(projectId, chapter.id)
                    if (live == null || live.createdAtMs != chapter.createdAtMs || live.contentVersion != chapter.contentVersion ||
                        live.artStyle != chapter.artStyle ||
                        live.panels.singleOrNull { it.id == panel.id } != panel) throw CancellationException("质检前分格已变更")
                }
            )
            reportByPanelId[panel.id] = report
        }

        // 先将初检得分持久化至 ComicChapter
        currentCoroutineContext()[ComicCallBudget]?.verify()
        chapter = comicBookStore.saveQualityReports(chapter, reportByPanelId - retained)

        val retriedPanelIds = linkedSetOf<String>()
        val regeneratedPanelIds = mutableListOf<String>()
        val regeneratedArtifacts = mutableListOf<String>()
        val pendingReviewIds = mutableListOf<String>()

        if (autoRegenerate) {
            val failedInitial = reportByPanelId.values.filter {
                !it.passed && it.status != ComicQualityStatus.VISION_ERROR &&
                    (it.status == ComicQualityStatus.VISION_FAILED || it.suggestedPromptFix.isNotBlank())
            }
            if (failedInitial.isNotEmpty()) {
                val creationContext = loadCreationContextMaps(args, context, chapter.selectedCharacterNames)
                for (failedReport in failedInitial) {
                    // 每格严格上限 1 次自动重绘
                    if (!retriedPanelIds.add(failedReport.panelId)) continue
                    val currentPanel = chapter.panels.firstOrNull { it.id == failedReport.panelId } ?: continue
                    val promptOverride = ComicRepair.prompt(currentPanel, failedReport)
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
                        characterPortraitMap = creationContext.characterPortraitMap,
                        sceneReferenceMap = creationContext.sceneReferenceMap,
                        characterAppearanceAnchors = creationContext.characterAppearanceAnchors,
                        sceneConsistencyAnchors = creationContext.sceneConsistencyAnchors,
                        seed = chapter.seed,
                        qualityGate = gate, qualityLlmProfile = visionProfile, qualityApiKey = visionApiKey,
                        repairOf = currentPanel,
                        expectedChapter = chapter,
                        maxRetriesPerPanel = 0,
                        referenceContext = ComicRenderReferenceContext.from(creationContext)
                    )
                    val regeneratedPanel = chapter.panels.firstOrNull { it.id == currentPanel.id }
                    if (regeneratedPanel != null && regeneratedPanel.revision > currentPanel.revision &&
                        regeneratedPanel.needsVisionReview() && regeneratedPanel.hasReadableImage()) {
                        // A missing drawing was repaired, but its inspection did not finish. The old
                        // missing-file report must not invite another billed image request.
                        regeneratedPanel.recheckResult?.let { reportByPanelId[currentPanel.id] = it }
                        retained.remove(currentPanel.id)
                        pendingReviewIds += currentPanel.id
                    } else if (regeneratedPanel != null && regeneratedPanel.revision > currentPanel.revision &&
                        regeneratedPanel.failureReason.isBlank() && regeneratedPanel.isUsable()) {
                        regeneratedPanel.recheckResult?.let { reportByPanelId[currentPanel.id] = it }
                        retained.remove(currentPanel.id)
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

        val inspectedIds = reportByPanelId.keys
        val textAdvice = comicTextAdvice(chapter.panels.filter { it.id in inspectedIds })
        val pacing = ShotPacingAndVarietyAnalyzer.analyzeV2(
            chapter.panels.sortedBy { it.panelIndex }.map { p ->
                V2PacingFrame(
                    shotIndex = p.panelIndex,
                    cameraAngle = p.cameraAngle,
                    sceneKey = p.sceneName,
                    textCue = p.visualPrompt + " " + p.bubbles.joinToString(" ") { it.text },
                    hasDialogue = p.bubbles.any { it.type != ComicBubbleType.SFX && it.text.isNotBlank() },
                    actionBeat = p.actionBeat,
                    eyeLine = p.eyeLine,
                    gutterTransition = p.gutterTransition ?: WebtoonGutterTransition.DEFAULT,
                    panelRhythm = p.director?.panelRhythm.orEmpty(),
                    wardrobeState = p.director?.wardrobeState.orEmpty(),
                    characterKey = p.characterNames.firstOrNull().orEmpty(),
                    spatialAnchor = p.director?.spatialAnchor.orEmpty(),
                    dominantCharacterName = p.director?.dominantCharacterName.orEmpty()
                )
            }
        )
        val payload = buildJsonObject {
            put("project_id", chapter.projectId)
            put("chapter_id", chapter.id)
            put("chapter_number", chapter.chapterNumber)
            put("title", chapter.title)
            putChapterProgress(chapter, visionSlot != null)
            put("passed", allPassed)
            put("text_advice", JsonArray(textAdvice.take(24)))
            put("text_advice_count", textAdvice.size)
            put("chapter_pacing_advice", buildJsonArray {
                pacing.issues.forEach { issue ->
                    add(buildJsonObject {
                        put("message", issue.message)
                        put("suggestion", issue.suggestion)
                        put("panel_indexes", JsonArray(issue.affectedShotIndexes.map { JsonPrimitive(it) }))
                    })
                }
            })
            put("inspected_panels", finalReports.size)
            put("retained_visual_panel_ids", JsonArray(retained.map { JsonPrimitive(it) }))
            put("pending_review_panel_ids", JsonArray(pendingReviewIds.map { JsonPrimitive(it) }))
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

        val regenSuffix = buildString {
            if (textAdvice.isNotEmpty()) append("，文字建议 ${textAdvice.size} 项")
            if (pacing.issues.isNotEmpty()) append("，整话构图建议 ${pacing.issues.size} 项")
            if (retained.isNotEmpty()) append("，沿用 ${retained.size} 格历史视觉结果")
            if (retriedPanelIds.isNotEmpty()) append("，尝试返修 ${retriedPanelIds.size} 格，生成新图 ${regeneratedArtifacts.size + pendingReviewIds.size} 格")
            if (pendingReviewIds.isNotEmpty()) append("，其中 ${pendingReviewIds.size} 格已保留底图，请仅补检，无需重绘")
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

    private fun comicTextAdvice(panels: List<ComicPanel>): List<JsonObject> = buildList {
        panels.forEach { panel ->
            fun inspect(text: String, bubbleId: String? = null) {
                if (text.isBlank()) return
                val hits = PromptSafetyLintChecker.lintPrompt(
                    text, panel.id, panel.panelIndex, maxPromptLength = if (bubbleId == null) 800 else Int.MAX_VALUE
                ).hits
                hits.distinctBy { it.category }.forEach { hit ->
                    add(buildJsonObject {
                        put("panel_id", panel.id)
                        put("panel_index", panel.panelIndex)
                        put("field", if (bubbleId == null) "visual_prompt" else "bubble")
                        if (bubbleId != null) put("bubble_id", bubbleId)
                        put("category", hit.category.label)
                        put("severity", hit.severity.name)
                        put("suggestion", hit.suggestedReplacement)
                    })
                }
            }
            inspect(panel.visualPrompt)
            panel.bubbles.forEach { inspect(it.text, it.id) }
        }
    }

    private fun currentFidelityIssues(chapter: ComicChapter) = if (chapter.sourceNovelText.isBlank()) {
        chapter.fidelityReport?.issues.orEmpty()
    } else ComicScriptAdapter.evaluateDialogueCoverage(chapter.sourceNovelText, chapter).issues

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
                "参数校验失败：edit_comic_structure 需要 action，请使用工具声明中的结构编辑动作"
            )
        }

        return when (action) {
            "set_primary_edition" -> {
                require(args.optionalStr("chapter_id").trim() == chapter.id && chapter.id.isNotBlank()) {
                    "指定主稿需要准确的 chapter_id，请先查阅话次版本列表"
                }
                currentCoroutineContext()[ComicCallBudget]?.verify()
                val updated = comicBookStore.setPrimaryEdition(projectId, chapter.id, expectedChapter = chapter)
                    ?: return errorResult("目标版本已移除，请刷新话次列表")
                structureResult(updated, action, "已将《${updated.title}》设为主稿，其他版本已保留")
            }
            "update_continuity" -> {
                require("continuity_notes" in args) { "请提供章末承接设定" }
                val updated = comicBookStore.updateContinuity(chapter, args.optionalStr("continuity_notes"))
                structureResult(updated, action, "已保存本话承接设定")
            }
            "revise_panel_source" -> {
                val panel = resolvePanel(chapter, args).getOrThrow()
                require((args["content_version"] as? JsonPrimitive)?.longOrNull == chapter.contentVersion) {
                    "请先核对当前话次版本与原文范围"
                }
                val source = args.optionalStr("source_text").trim()
                require(source.isNotEmpty()) { "请提供修订原文" }
                val updated = comicBookStore.revisePanelSource(chapter, panel.id, source)
                structureResult(updated, action, "已按修订原文重新改编本格分镜和对白，尚未生图", panel.id)
            }
            "undo", "redo" -> {
                val updated = if (action == "undo") comicBookStore.undoChapter(projectId, chapter.id, chapter)
                    else comicBookStore.redoChapter(projectId, chapter.id, chapter)
                if (updated == null) return errorResult("没有可${if (action == "undo") "撤销" else "重做"}的编辑")
                structureResult(updated, action, if (action == "undo") "已撤销上一步编辑" else "已重做上一步编辑")
            }
            "split_panel", "merge_with_next" -> {
                val panel = resolvePanel(chapter, args).getOrThrow()
                val split = action == "split_panel"
                val updated = if (split) comicBookStore.splitPanel(projectId, chapter.id, panel.id, chapter) else {
                    val next = chapter.panels.filter { it.panelIndex > panel.panelIndex }.minByOrNull { it.panelIndex }
                        ?: return errorResult("最后一格没有可合并的下一格")
                    comicBookStore.mergeAdjacentPanels(projectId, chapter.id, panel.id, next.id, chapter)
                }
                structureResult(checkNotNull(updated) { "分格已经变化" }, action,
                    if (split) "已拆分第 ${panel.panelIndex + 1} 格，新增格待绘制" else "已与下一格合并，请复核画面与对白", panel.id)
            }
            "select_candidate" -> {
                val panel = resolvePanel(chapter, args).getOrThrow()
                val candidate = args.optionalStr("candidate_id").trim()
                require(candidate.isNotEmpty()) { "请提供候选图 ID" }
                val updated = comicBookStore.selectPanelCandidate(projectId, chapter.id, panel.id, candidate, chapter)
                    ?: return errorResult("未找到目标候选，请重新读取分格")
                structureResult(updated, action, "已选定第 ${panel.panelIndex + 1} 格候选图", panel.id)
            }
            "repair_fidelity" -> {
                val issueId = args.optionalStr("issue_id").trim()
                val issue = currentFidelityIssues(chapter).singleOrNull { it.id == issueId }
                    ?: return errorResult("请用 get_comic_chapter 查询当前待修复的 issue_id")
                val updated = comicBookStore.repairFidelityIssue(projectId, chapter.id, issue, expectedChapter = chapter)
                    ?: return errorResult("找不到目标话次")
                if (currentFidelityIssues(updated).any { it.id == issueId }) return errorResult("该对白仍需手动核对")
                structureResult(updated, action, "已修复${issue.kind.label}，请复核对白布局")
            }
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
            "insert_panel" -> {
                val prompt = args.optionalStr("visual_prompt").trim()
                require(prompt.isNotEmpty()) { "insert_panel 需要 visual_prompt" }
                val index = (args.int("insert_at") ?: (chapter.panels.size + 1)) - 1
                require(index in 0..chapter.panels.size) { "insert_at 越界" }
                val rawAspect = args.optionalStr("aspect").trim()
                val aspect = if (rawAspect.isEmpty()) chapter.defaultAspect else
                    ComicPanelAspect.entries.singleOrNull { it.ratioLabel == rawAspect || it.name.equals(rawAspect, ignoreCase = true) }
                        ?: throw IllegalArgumentException("不支持的 aspect")
                val names = args.strList("character_names").distinct()
                val panel = ComicPanel(id = "panel_${UUID.randomUUID()}", panelIndex = index,
                    visualPrompt = prompt, aspect = aspect, characterNames = names, sceneName = args.optionalStr("scene_name").trim())
                val updated = checkNotNull(comicBookStore.addPanel(projectId, chapter.id, panel, index, chapter))
                structureResult(updated, action, "已插入第 ${index + 1} 格；可编辑气泡后单独生图", panel.id)
            }
            "restore_panel_image" -> {
                val panel = resolvePanel(chapter, args).getOrThrow()
                val index = args.int("history_index") ?: throw IllegalArgumentException("需要 history_index")
                val path = panel.historyImagePaths.getOrNull(index - 1) ?: throw IllegalArgumentException("历史成图编号越界")
                val updated = checkNotNull(comicBookStore.revertPanelRevision(projectId, chapter.id, panel.id, path, chapter)) {
                    "历史成图不存在或已损坏"
                }
                structureResult(updated, action, "已恢复历史底图，保留当前气泡；请重新质检后导出", panel.id)
            }
            "update_publication" -> {
                require("author_name" in args || "include_cover_page" in args) { "请提供 author_name 或 include_cover_page" }
                val updated = checkNotNull(comicBookStore.updatePublicationSettings(projectId, chapter.id,
                    if ("author_name" in args) args.optionalStr("author_name") else chapter.authorName,
                    args.bool("include_cover_page") ?: chapter.includeCoverPage, chapter))
                structureResult(updated, action, "已更新封面与署名设置，重新导出即可生效")
            }
            "update_panel_director" -> handleUpdatePanelDirector(projectId, chapter, args, action)
            "update_project_render_policy" -> handleUpdateProjectRenderPolicy(projectId, chapter, args, action)
            "prepare_panel_repair" -> {
                val panel = resolvePanel(chapter, args).getOrThrow()
                val rawPreset = args.optionalStr("repair_preset").trim()
                val preset = if (rawPreset.isEmpty()) WebtoonRepairSemanticPreset.FACE_EYES else {
                    WebtoonRepairSemanticPreset.entries.firstOrNull {
                        it.name.equals(rawPreset, ignoreCase = true) || it.label == rawPreset
                    } ?: throw IllegalArgumentException("不支持的 repair_preset：$rawPreset")
                }
                val detectedFace = if (panel.hasReadableImage()) {
                    com.huangguo.drama.comic.ComicBubblePlacement.detectPrimaryFaceBox(java.io.File(panel.imagePath))
                } else null
                val targetBox = preset.resolveBoxAroundFace(detectedFace)
                val detectionSource = if (detectedFace != null) "dynamic_face_or_skin" else "default_fallback"
                AgentToolExecutionResult(
                    ok = true,
                    summary = "已生成第 ${panel.panelIndex + 1} 格「${preset.label}」语义局部修复参数模板（denoise=${preset.recommendedDenoise}，框选=$detectionSource）",
                    payloadJson = buildJsonObject {
                        put("project_id", chapter.projectId)
                        put("chapter_id", chapter.id)
                        put("chapter_number", chapter.chapterNumber)
                        put("action", action)
                        put("panel_id", panel.id)
                        put("repair_preset", preset.name)
                        put("label", preset.label)
                        put("recommended_denoise", preset.recommendedDenoise)
                        put("detection_source", detectionSource)
                        put("instruction", preset.instruction)
                        put("mask_box", buildJsonObject {
                            put("left", targetBox.left)
                            put("top", targetBox.top)
                            put("right", targetBox.right)
                            put("bottom", targetBox.bottom)
                        })
                    }.toString()
                )
            }
            "update_reading_direction" -> {
                val rawDir = args.optionalStr("reading_direction")
                val dir = parseReadingDirection(rawDir)
                    ?: return errorResult("参数校验失败：update_reading_direction 需要有效的 reading_direction（LTR 或 RTL）")
                val updated = checkNotNull(comicBookStore.updateReadingDirection(projectId, chapter.id, dir, chapter)) {
                    "漫画或分格已删除"
                }
                val label = if (dir == ComicReadingDirection.RTL) "从右到左（日漫）" else "从左到右"
                structureResult(updated, action, "已将《${updated.title}》阅读方向切换为$label，旧导出已自动失效")
            }
            else -> errorResult(
                "参数校验失败：不支持的 action '$action'，请使用工具声明中的结构编辑动作"
            )
        }
    }

    private fun resolveDirectorPanelTargets(chapter: ComicChapter, args: JsonObject): List<ComicPanel> {
        val idsElement = args["panel_ids"]
        if (idsElement != null && idsElement !is JsonNull) {
            val arr = idsElement as? JsonArray ?: throw IllegalArgumentException("panel_ids 必须是字符串数组")
            val ids = arr.map { el ->
                require(el is JsonPrimitive && el.isString && el.content.isNotBlank()) { "panel_ids 必须是非空字符串数组" }
                el.content.trim()
            }.distinct()
            if (ids.isNotEmpty()) {
                val resolved = ids.map { id ->
                    chapter.panels.singleOrNull { it.id == id }
                        ?: throw IllegalArgumentException("章节 ${chapter.id} 中未找到分格 panel_id=$id")
                }
                return resolved.sortedBy { it.panelIndex }
            }
        }
        val indexesElement = args["panel_indexes"]
        if (indexesElement != null && indexesElement !is JsonNull) {
            val arr = indexesElement as? JsonArray ?: throw IllegalArgumentException("panel_indexes 必须是整数数组")
            val indexes = arr.map { el ->
                require(el is JsonPrimitive && !el.isString && el.intOrNull != null && el.intOrNull!! >= 1) {
                    "panel_indexes 必须是大于等于 1 的整数数组（1-based）"
                }
                el.intOrNull!!
            }.distinct()
            if (indexes.isNotEmpty()) {
                return indexes.map { idx -> resolvePanel(chapter, buildJsonObject { put("panel_index", idx) }).getOrThrow() }
                    .sortedBy { it.panelIndex }
            }
        }
        return listOf(resolvePanel(chapter, args).getOrThrow())
    }

    private fun normalizeDirectorEnumValue(
        key: String,
        raw: String,
        allowedNames: List<String>,
        labelToName: Map<String, String>
    ): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val upper = trimmed.uppercase(Locale.ROOT)
        val matched = allowedNames.firstOrNull { it.equals(upper, ignoreCase = true) }
            ?: labelToName[trimmed]
        require(matched != null) {
            "$key 取值 '$raw' 不合法，可选：${allowedNames.joinToString(" / ")}" +
                labelToName.entries.joinToString("") { (label, name) -> "$name=$label " }.let { hints -> if (hints.isBlank()) "" else "；中文别名：${hints.trim()}" }
        }
        return matched
    }

    private fun isValidModelOverride(value: String): Boolean =
        value.isEmpty() || (value.length <= 120 && MODEL_OVERRIDE_PATTERN.matches(value))

    private suspend fun handleUpdatePanelDirector(
        projectId: String,
        chapter: ComicChapter,
        args: JsonObject,
        action: String
    ): AgentToolExecutionResult {
        return try {
            val targetPanels = resolveDirectorPanelTargets(chapter, args)

            val parsedGutter = if ("gutter_transition" !in args) null else {
                val rawGutter = args.optionalStr("gutter_transition").trim()
                if (rawGutter.isEmpty()) WebtoonGutterTransition.DEFAULT else {
                    WebtoonGutterTransition.entries.firstOrNull {
                        it.name.equals(rawGutter, ignoreCase = true) || it.label == rawGutter || it.shortBadge == rawGutter
                    } ?: throw IllegalArgumentException("不支持的 gutter_transition：$rawGutter")
                }
            }
            val parsedComposite = if ("composite_layout" !in args) null else {
                val rawComposite = args.optionalStr("composite_layout").trim()
                if (rawComposite.isEmpty()) WebtoonCompositeLayout.NONE else {
                    WebtoonCompositeLayout.entries.firstOrNull {
                        it.name.equals(rawComposite, ignoreCase = true) || it.label == rawComposite || it.shortBadge == rawComposite
                    } ?: throw IllegalArgumentException("不支持的 composite_layout：$rawComposite")
                }
            }
            val parsedActionBeat = if ("action_beat" !in args) null else {
                val rawActionBeat = args.optionalStr("action_beat").trim()
                if (rawActionBeat.isEmpty()) WebtoonActionBeat.NONE else {
                    WebtoonActionBeat.entries.firstOrNull {
                        it.name.equals(rawActionBeat, ignoreCase = true) || it.label == rawActionBeat || it.shortBadge == rawActionBeat
                    } ?: throw IllegalArgumentException("不支持的 action_beat：$rawActionBeat")
                }
            }
            val parsedEyeLine = if ("eye_line" !in args) null else {
                val rawEyeLine = args.optionalStr("eye_line").trim()
                if (rawEyeLine.isEmpty()) WebtoonEyeLine.NONE else {
                    WebtoonEyeLine.entries.firstOrNull {
                        it.name.equals(rawEyeLine, ignoreCase = true) || it.label == rawEyeLine || it.shortBadge == rawEyeLine
                    } ?: throw IllegalArgumentException("不支持的 eye_line：$rawEyeLine")
                }
            }
            val gutterMult = if ("gutter_height_multiplier" in args && args["gutter_height_multiplier"] !is JsonNull) {
                val raw = args.optionalDouble("gutter_height_multiplier")
                    ?: throw IllegalArgumentException("gutter_height_multiplier 必须是数字")
                require(raw.isFinite() && raw in 0.2..5.0) { "gutter_height_multiplier 必须在 0.2 到 5.0 之间" }
                raw.toFloat()
            } else null

            // Pre-validate every enum-like director field BEFORE writing any panel (atomic batch guarantee).
            val directorOverrides = linkedMapOf<String, String?>()
            fun validateEnumField(key: String, entries: List<Enum<*>>, labels: List<String>, extraLabels: Map<String, String> = emptyMap()) {
                if (key !in args) return
                val labelMap = labels.zip(entries.map { it.name }).toMap() + extraLabels
                directorOverrides[key] = normalizeDirectorEnumValue(key, args.optionalStr(key), entries.map { it.name }, labelMap)
            }
            validateEnumField("shot_angle", ShotCameraAngle.entries, ShotCameraAngle.entries.map { it.label })
            validateEnumField("panel_rhythm", WebtoonPanelRhythm.entries, WebtoonPanelRhythm.entries.map { it.label })
            validateEnumField("lighting_preset", WebtoonLightingPreset.entries, WebtoonLightingPreset.entries.map { it.label })
            validateEnumField("two_shot_staging", TwoShotStaging.entries, TwoShotStaging.entries.map { it.label })
            validateEnumField("spatial_anchor", TwoShotSpatialAnchor.entries, TwoShotSpatialAnchor.entries.map { it.label })
            validateEnumField("height_contrast", TwoShotHeightContrast.entries, TwoShotHeightContrast.entries.map { it.label })
            validateEnumField("wardrobe_state", WardrobeDishevelment.entries, WardrobeDishevelment.entries.map { it.label })
            validateEnumField("micro_expression", WebtoonMicroExpression.entries, WebtoonMicroExpression.entries.map { it.label })
            validateEnumField("detail_insert_focus", DetailInsertFocus.entries, DetailInsertFocus.entries.map { it.label })
            validateEnumField("triad_layering", TriadSceneLayering.entries, TriadSceneLayering.entries.map { it.label })
            validateEnumField("pov_mode", ShotPovMode.entries, ShotPovMode.entries.map { it.label })
            validateEnumField("bubble_style", WebtoonBubbleStyle.entries, WebtoonBubbleStyle.entries.map { it.label })

            val wardrobeLabels = WardrobeDishevelment.entries.map { it.label }
            val wardrobeNames = WardrobeDishevelment.entries.map { it.name }
            val wardrobeLabelMap = wardrobeLabels.zip(wardrobeNames).toMap()
            val hasCharWardrobePatch = "character_wardrobe_states" in args
            var clearAllCharWardrobes = false
            val charWardrobeUpdates = linkedMapOf<String, String>()
            val charWardrobeRemovals = linkedSetOf<String>()
            if (hasCharWardrobePatch) {
                val obj = args["character_wardrobe_states"]
                if (obj == null || obj is JsonNull) {
                    clearAllCharWardrobes = true
                } else {
                    val jsonObj = obj as? JsonObject ?: throw IllegalArgumentException("character_wardrobe_states 必须是对象（角色名 -> 着装枚举）")
                    if (jsonObj.isEmpty()) {
                        clearAllCharWardrobes = true
                    } else {
                        jsonObj.forEach { (k, v) ->
                            val name = k.trim()
                            if (name.isEmpty()) return@forEach
                            require(v is JsonPrimitive && v.isString) { "character_wardrobe_states[$name] 必须是字符串" }
                            val stRaw = v.content.trim()
                            if (stRaw.isEmpty()) {
                                charWardrobeRemovals += name
                            } else {
                                val normalized = normalizeDirectorEnumValue(
                                    "character_wardrobe_states[$name]", stRaw, wardrobeNames, wardrobeLabelMap
                                )
                                charWardrobeUpdates[name] = normalized
                            }
                        }
                    }
                }
            }

            val modelOverride: String? = if ("model_override" in args) {
                val ov = args.optionalStr("model_override").trim()
                require(isValidModelOverride(ov)) {
                    "model_override 不合法：须为空串（清除覆盖）或长度 ≤120 且仅含字母、数字、. _ - / : 的模型 ID（如 gpt-image-2.6-sunburst / agnes-image-2.5-flash）"
                }
                ov
            } else null

            currentCoroutineContext()[ComicCallBudget]?.verify()
            var updated: ComicChapter? = null
            for (target in targetPanels) {
                val saved = comicBookStore.updatePanel(projectId, chapter.id, target.id, chapter.createdAtMs) { cur ->
                    val baseDir = cur.director ?: ComicDirectorSnapshot()
                    val nextDir = baseDir.copy(
                        shotAngle = directorOverrides["shot_angle"] ?: baseDir.shotAngle,
                        panelRhythm = directorOverrides["panel_rhythm"] ?: baseDir.panelRhythm,
                        lightingPreset = directorOverrides["lighting_preset"] ?: baseDir.lightingPreset,
                        twoShotStaging = directorOverrides["two_shot_staging"] ?: baseDir.twoShotStaging,
                        dominantCharacterName = if ("dominant_character" in args) args.optionalStr("dominant_character").trim() else baseDir.dominantCharacterName,
                        spatialAnchor = directorOverrides["spatial_anchor"] ?: baseDir.spatialAnchor,
                        heightContrast = directorOverrides["height_contrast"] ?: baseDir.heightContrast,
                        wardrobeState = directorOverrides["wardrobe_state"] ?: baseDir.wardrobeState,
                        characterWardrobeStates = when {
                            !hasCharWardrobePatch -> baseDir.characterWardrobeStates
                            clearAllCharWardrobes -> emptyMap()
                            else -> LinkedHashMap(baseDir.characterWardrobeStates).apply {
                                charWardrobeRemovals.forEach { remove(it) }
                                putAll(charWardrobeUpdates)
                            }
                        },
                        microExpression = directorOverrides["micro_expression"] ?: baseDir.microExpression,
                        detailInsertFocus = directorOverrides["detail_insert_focus"] ?: baseDir.detailInsertFocus,
                        triadLayering = directorOverrides["triad_layering"] ?: baseDir.triadLayering,
                        povMode = directorOverrides["pov_mode"] ?: baseDir.povMode,
                        bubbleStyle = directorOverrides["bubble_style"] ?: baseDir.bubbleStyle
                    ).takeIf { it.hasAnyDirective() }
                    cur.copy(
                        gutterTransition = parsedGutter ?: cur.gutterTransition,
                        gutterHeightMultiplier = gutterMult ?: cur.gutterHeightMultiplier,
                        compositeLayout = parsedComposite ?: cur.compositeLayout,
                        insetFocusPrompt = if ("inset_focus_prompt" in args) args.optionalStr("inset_focus_prompt").trim() else cur.insetFocusPrompt,
                        actionBeat = parsedActionBeat ?: cur.actionBeat,
                        eyeLine = parsedEyeLine ?: cur.eyeLine,
                        poseTemplateTag = if ("pose_template_tag" in args) args.optionalStr("pose_template_tag").trim() else cur.poseTemplateTag,
                        accentColorHint = if ("accent_color_hint" in args) args.optionalStr("accent_color_hint").trim() else cur.accentColorHint,
                        modelOverride = modelOverride ?: cur.modelOverride,
                        director = nextDir
                    )
                }
                updated = saved ?: throw IllegalStateException("漫画或分格 ${target.id} 已删除，批量更新中止")
            }
            val finalChapter = comicBookStore.loadChapter(projectId, chapter.id) ?: updated!!
            val updatedIds = targetPanels.map { it.id }
            val firstUpdated = finalChapter.panels.firstOrNull { it.id == updatedIds.first() } ?: targetPanels.first()

            val ignoredGlobalParams = listOf("cloud_safety_tier", "harmonize_same_scene_tone", "warm_glow_strength")
                .filter { it in args && args[it] !is JsonNull }
            val ignoreNotice = if (ignoredGlobalParams.isNotEmpty()) {
                "；注意：全局/章节级色调与安全档位（${ignoredGlobalParams.joinToString("、")}）请使用 update_project_render_policy（本次未修改）"
            } else ""

            val panelSummary = if (updatedIds.size == 1) {
                "第 ${firstUpdated.panelIndex + 1} 格"
            } else {
                "共 ${updatedIds.size} 格（panel_index=${targetPanels.joinToString(",") { (it.panelIndex + 1).toString() }}）"
            }

            AgentToolExecutionResult(
                ok = true,
                summary = "已成功更新 ${updatedIds.size} 格（$panelSummary）V2 导演参数（0 API 费用）$ignoreNotice",
                payloadJson = buildJsonObject {
                    put("project_id", finalChapter.projectId)
                    put("chapter_id", finalChapter.id)
                    put("chapter_number", finalChapter.chapterNumber)
                    put("action", action)
                    put("panel_id", firstUpdated.id)
                    put("updated_panel_ids", JsonArray(updatedIds.map { JsonPrimitive(it) }))
                    put("updated_count", updatedIds.size)
                    put("gutter_transition", firstUpdated.gutterTransition?.name.orEmpty())
                    put("gutter_height_multiplier", firstUpdated.gutterHeightMultiplier)
                    put("composite_layout", firstUpdated.compositeLayout?.name.orEmpty())
                    put("inset_focus_prompt", firstUpdated.insetFocusPrompt)
                    put("action_beat", firstUpdated.actionBeat.name)
                    put("eye_line", firstUpdated.eyeLine.name)
                    put("pose_template_tag", firstUpdated.poseTemplateTag)
                    put("accent_color_hint", firstUpdated.accentColorHint)
                    put("model_override", firstUpdated.modelOverride)
                    put("warm_glow_strength", finalChapter.tonePostProcess?.warmGlowStrength ?: 0f)
                    put("wardrobe_state", firstUpdated.director?.wardrobeState.orEmpty())
                    put("two_shot_staging", firstUpdated.director?.twoShotStaging.orEmpty())
                    put("lighting_preset", firstUpdated.director?.lightingPreset.orEmpty())
                    put("micro_expression", firstUpdated.director?.microExpression.orEmpty())
                    put("spatial_anchor", firstUpdated.director?.spatialAnchor.orEmpty())
                    put("height_contrast", firstUpdated.director?.heightContrast.orEmpty())
                    put("dominant_character", firstUpdated.director?.dominantCharacterName.orEmpty())
                }.toString()
            )
        } catch (err: IllegalArgumentException) {
            errorResult("参数校验失败：${sanitizeMessage(err.message.orEmpty())}")
        } catch (err: IllegalStateException) {
            errorResult("更新分格导演参数失败：${sanitizeMessage(err.message.orEmpty())}")
        }
    }

    private suspend fun handleUpdateProjectRenderPolicy(
        projectId: String,
        chapter: ComicChapter,
        args: JsonObject,
        action: String
    ): AgentToolExecutionResult {
        return try {
            val hasSafety = args["cloud_safety_tier"] != null && args["cloud_safety_tier"] !is JsonNull
            val hasHarmonize = args["harmonize_same_scene_tone"] != null && args["harmonize_same_scene_tone"] !is JsonNull
            val hasWarmGlow = args["warm_glow_strength"] != null && args["warm_glow_strength"] !is JsonNull
            if (!hasSafety && !hasHarmonize && !hasWarmGlow) {
                return errorResult("参数校验失败：update_project_render_policy 需要至少提供 cloud_safety_tier、harmonize_same_scene_tone 或 warm_glow_strength 之一")
            }

            val rawSafety = if (hasSafety) args.optionalStr("cloud_safety_tier").trim() else null
            val nextTier: WebtoonCloudSafetyTier? = when {
                !hasSafety -> null
                rawSafety.isNullOrBlank() || rawSafety.equals("NONE", ignoreCase = true) || rawSafety.equals("OFF", ignoreCase = true) -> null
                else -> WebtoonCloudSafetyTier.entries.firstOrNull {
                    it.name.equals(rawSafety, ignoreCase = true) || it.label == rawSafety || it.shortBadge == rawSafety
                } ?: return errorResult(
                    "参数校验失败：不支持的 cloud_safety_tier：$rawSafety（可选 NONE / ${WebtoonCloudSafetyTier.entries.joinToString(" / ") { it.name }} 或中文 label）"
                )
            }
            val harmonizeToggle = if (hasHarmonize) args.bool("harmonize_same_scene_tone") else null
            val warmGlowArg = if (hasWarmGlow) {
                val w = args.optionalDouble("warm_glow_strength")
                if (w != null) require(w.isFinite() && w in 0.0..0.6) { "warm_glow_strength 必须在 0.0 到 0.6 之间" }
                w?.toFloat()
            } else null

            var savedBible: com.huangguo.drama.comic.ComicBibleState? = null
            if (hasSafety || hasHarmonize) {
                val bibleStore = ComicBibleStore(comicBookStore.rootFilesDir)
                val curBible = bibleStore.loadBible(projectId) ?: com.huangguo.drama.comic.ComicBibleState(projectId)
                savedBible = bibleStore.saveBible(
                    curBible.copy(
                        cloudSafetyTier = if (hasSafety) nextTier else curBible.cloudSafetyTier,
                        harmonizeSameSceneTone = harmonizeToggle ?: curBible.harmonizeSameSceneTone
                    )
                )
            }

            var finalChapter = comicBookStore.loadChapter(projectId, chapter.id) ?: chapter
            if (warmGlowArg != null) {
                // Always base tone changes on the latest chapter read from disk, never a stale snapshot.
                val liveChapter = comicBookStore.loadChapter(projectId, chapter.id)
                    ?: return errorResult("章节 ${chapter.id} 已删除，无法更新色调")
                val baseTone = liveChapter.tonePostProcess ?: com.huangguo.drama.comic.ComicTonePostProcess(contrast = 1.0f)
                finalChapter = runCatching {
                    comicBookStore.saveChapter(liveChapter.copy(tonePostProcess = baseTone.copy(warmGlowStrength = warmGlowArg)))
                }.getOrElse { err ->
                    return errorResult("更新章节柔光强度失败（章节可能已被并发修改）：${sanitizeMessage(err.message.orEmpty())}")
                }
            }

            val effectiveBible = savedBible ?: ComicBibleStore(comicBookStore.rootFilesDir).loadBible(projectId)
            val tierName = effectiveBible?.cloudSafetyTier?.name ?: "NONE"
            val harmonize = effectiveBible?.harmonizeSameSceneTone ?: false
            val warm = finalChapter.tonePostProcess?.warmGlowStrength ?: 0f
            AgentToolExecutionResult(
                ok = true,
                summary = "已更新项目级渲染策略：cloud_safety_tier=$tierName，harmonize_same_scene_tone=$harmonize，章节 warm_glow_strength=$warm（0 API 费用）",
                payloadJson = buildJsonObject {
                    put("project_id", projectId)
                    put("chapter_id", finalChapter.id)
                    put("chapter_number", finalChapter.chapterNumber)
                    put("action", action)
                    put("cloud_safety_tier", if (effectiveBible?.cloudSafetyTier != null) tierName else "NONE")
                    put("harmonize_same_scene_tone", harmonize)
                    put("warm_glow_strength", warm)
                }.toString()
            )
        } catch (err: IllegalArgumentException) {
            errorResult("参数校验失败：${sanitizeMessage(err.message.orEmpty())}")
        }
    }

    private fun JsonObjectBuilder.putPanelFollowUp(chapter: ComicChapter, freshCandidatePanelId: String? = null) {
        put("pending_candidate_panel_ids", buildJsonArray {
            chapter.panels.filter { it.id == freshCandidatePanelId || (it.candidates.isNotEmpty() && !it.hasReadableImage()) }
                .forEach { add(JsonPrimitive(it.id)) }
        })
        put("chapter_pending_review_panel_ids", buildJsonArray {
            chapter.panels.filter { !it.needsRedraw && it.needsVisionReview() && it.hasReadableImage() }
                .forEach { add(JsonPrimitive(it.id)) }
        })
    }

    private fun JsonObjectBuilder.putChapterProgress(
        chapter: ComicChapter,
        requireVision: Boolean = chapter.enableQualityGate && resolveComicVisionSlot() != null,
        freshCandidatePanelId: String? = null
    ) {
        put("panel_count", chapter.panels.size)
        put("ready_panel_count", chapter.panels.count { it.isProductionReady(chapter.enableQualityGate, requireVision) })
        putPanelFollowUp(chapter, freshCandidatePanelId)
    }

    private fun structureResult(chapter: ComicChapter, action: String, summary: String, panelId: String = "") =
        AgentToolExecutionResult(ok = true, summary = summary, payloadJson = buildJsonObject {
            put("project_id", chapter.projectId)
            put("chapter_id", chapter.id)
            put("chapter_number", chapter.chapterNumber)
            put("title", chapter.title)
            put("action", action)
            put("primary_edition", chapter.isPrimaryEdition)
            put("panel_id", panelId)
            putChapterProgress(chapter)
            put("page_count", chapter.pages.size)
            put("author_name", chapter.authorName)
            put("include_cover_page", chapter.includeCoverPage)
        }.toString())

    private suspend fun handleExportComicOmnibus(args: JsonObject, context: ToolExecutionContext): AgentToolExecutionResult {
        val projectId = resolveProjectId(args, context)
        val allPrimaries = args.bool("primary_only") == true
        val selected = if (allPrimaries) {
            require("chapter_ids" !in args) { "只导出主稿时请省略 chapter_ids" }
            val chapters = comicBookStore.archiveChapters(projectId)
            require(chapters.isNotEmpty()) { "没有可装订的漫画主稿" }
            chapters.groupBy { (it.parentChapterNumber ?: it.chapterNumber) to it.subEpisodeIndex }
                .values.map { editions ->
                    requireNotNull(editions.singleOrNull { it.isPrimaryEdition }) {
                        "《${editions.first().title}》需要先在作品架指定唯一主稿"
                    }
                }.sortedWith(comicReadingOrder)
        } else (args["chapter_ids"] as? JsonArray)?.map { element ->
            require(element is JsonPrimitive && element.isString && element.content.isNotBlank()) { "chapter_ids 必须是非空 ID 数组" }
            val id = element.content.trim().also { validateSafeIdentifier(it, "chapter_id") }
            requireNotNull(comicBookStore.loadChapter(projectId, id)) { "找不到待装订的漫画章节：$id" }
        } ?: throw IllegalArgumentException("请提供 chapter_ids")
        val ids = selected.map { it.id }
        require(ids.isNotEmpty()) { "chapter_ids 至少需要包含 1 个有效章节" }
        require(ids.size == ids.distinct().size) { "chapter_ids 不能包含重复的章节 ID" }
        val title = args.optionalStr("title").trim()
        require(title.isNotEmpty() && title.length <= 100) { "合集标题须为 1–100 字" }
        context.onStatusUpdate("正在装订 ${ids.size} 话漫画合集《$title》…")
        val result = comicGenerationPipeline.composeOmnibusExport(
            projectId = projectId,
            chapterIds = ids,
            expectedChapters = selected,
            allPrimaries = allPrimaries,
            omnibusTitle = title,
            exportPdf = args.bool("export_pdf") ?: true,
            exportCbz = args.bool("export_cbz") ?: false,
            includeCoverAndToc = args.bool("include_cover_and_toc") ?: false,
            authorWatermark = args.optionalStr("author_name").trim(),
            requireVision = resolveComicVisionSlot() != null,
            allowOldImages = args.bool("allow_old_images") == true
        )
        val artifacts = listOf(result.exportedPdfPath, result.exportedCbzPath).filter(String::isNotBlank)
        return AgentToolExecutionResult(ok = true, summary = "《$title》合集导出完成：${ids.size} 话，共 ${result.totalPageCount} 页",
            payloadJson = buildJsonObject {
                put("project_id", projectId)
                put("title", title)
                put("chapter_ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
                put("page_count", result.totalPageCount)
                put("exported_pdf_path", result.exportedPdfPath)
                put("exported_cbz_path", result.exportedCbzPath)
            }.toString(), artifactPaths = artifacts)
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
            putChapterProgress(updated)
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
            putChapterProgress(updated)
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
            putChapterProgress(updated)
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
            putChapterProgress(updated)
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
        val webtoon = chapter.format == ComicFormat.WEBTOON_STRIP
        val defaultLayout = "export_strips" !in args && "export_pages" !in args
        val exportStrips = args.bool("export_strips") ?: (defaultLayout && webtoon)
        val exportPages = args.bool("export_pages") ?: (defaultLayout && !webtoon)
        require(exportPdf || exportCbz || exportStrips || exportPages) { "请至少选择一种交付格式" }

        context.onStatusUpdate("正在排版合成《${chapter.title}》漫画成品...")

        val result = comicGenerationPipeline.composeChapterArtifacts(
            includeAlternateLayout = if (webtoon) exportPages else exportStrips,
            projectId = projectId,
            chapterId = chapter.id,
            exportPdf = exportPdf,
            exportCbz = exportCbz,
            requireVision = resolveComicVisionSlot() != null,
            allowOldImages = args.bool("allow_old_images") == true,
            expectedChapter = chapter
        )

        val exported = result.chapter
        check(exported.contentVersion == exported.exportedVersion && (!exportPdf || exported.exportedPdfPath.isNotBlank()) &&
            (!exportCbz || exported.exportedCbzPath.isNotBlank())) { "未生成所请求的当前版本成品" }
        val stripPaths = when {
            !exportStrips -> emptyList()
            webtoon -> exported.exportedStripPaths
            else -> result.alternateImages
        }
        val pagePaths = when {
            !exportPages -> emptyList()
            webtoon -> result.alternateImages
            else -> exported.pages.sortedBy { it.pageIndex }.map { it.renderedPagePath }
        }
        val pdfPath = if (exportPdf) exported.exportedPdfPath else ""
        val cbzPath = if (exportCbz) exported.exportedCbzPath else ""
        val coverPath = if (exportStrips || exportPages) exported.exportedCoverPath else ""
        val allArtifactPaths = (listOf(coverPath) + stripPaths + pagePaths + listOf(pdfPath, cbzPath))
            .filter(String::isNotBlank).distinct()

        val payload = buildJsonObject {
            put("project_id", exported.projectId)
            put("chapter_id", exported.id)
            put("chapter_number", exported.chapterNumber)
            put("title", exported.title)
            put("format", exported.format.name)
            put("panel_count", exported.panels.size)
            put("ready_panel_count", exported.panels.size)
            put("exported_cover_path", coverPath)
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

    private fun resolveProjectId(args: JsonObject, context: ToolExecutionContext): String {
        val bound = context.projectId.trim()
        // Bound sessions are authoritative. An unbound session may target only a project ID
        // explicitly supplied by the user/model from current project-query results.
        val target = bound.ifBlank { args.optionalStr("project_id").trim() }
        require(target.isNotEmpty()) { "当前会话尚未绑定项目；请先选择项目，或明确指定有效的 project_id" }
        validateSafeIdentifier(target, "project_id")
        return target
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
            val matches = comicBookStore.listChapters(projectId).filter { (it.parentChapterNumber ?: it.chapterNumber) == chapterNumber }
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

    private suspend fun loadCreationContextMaps(
        args: JsonObject,
        context: ToolExecutionContext,
        selectedCharacterNames: List<String>? = null
    ): ComicCreationContextMaps {
        val repo = repository ?: return ComicCreationContextMaps()
        val repoProjectId = runCatching { resolveProjectId(args, context) }.getOrNull() ?: return ComicCreationContextMaps()
        if (repoProjectId.isBlank()) return ComicCreationContextMaps()
        val chars = repo.observeCharacters(repoProjectId).first().filter { it.projectId == repoProjectId }
        val scenes = repo.observeScenes(repoProjectId).first().filter { it.projectId == repoProjectId }
        val bible = ComicBibleStore(comicBookStore.rootFilesDir).loadBible(repoProjectId)
        return ComicGenerationPipeline.buildCreationContextMaps(chars, scenes, selectedCharacterNames, bible)
    }

    private fun resolveComicLlmSlot(): Pair<AgentModelProfile, String>? {
        val store = modelSlotStore ?: return null
        return store.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)
            ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
    }

    private fun resolveComicVisionSlot(): Pair<AgentModelProfile, String>? {
        val store = modelSlotStore ?: return null
        return store.resolveProfileWithApiKey(AgentModelSlot.VISION)
            ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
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
        private val MODEL_OVERRIDE_PATTERN = Regex("^[A-Za-z0-9._\\-/:]{1,120}$")
        private val API_KEY_PATTERN = Regex(
            pattern = """(sk-[A-Za-z0-9_\-]{8,}|AIza[0-9A-Za-z_\-]{12,}|Bearer\s+[A-Za-z0-9._\-+/=]{8,}|(?:x-api-key|x-goog-api-key)\s*[:=]\s*[^\s,;"'&]+|[?&]key=[^\s&"']+|"(?:api[_-]?key|token|secret)"\s*:\s*"[^"]+")""",
            option = RegexOption.IGNORE_CASE
        )

        fun sanitizeMessage(raw: String): String =
            API_KEY_PATTERN.replace(raw, "[REDACTED]")

        internal fun parseReadingDirection(raw: String): ComicReadingDirection? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val norm = trimmed.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
            return when {
                norm in setOf("rtl", "right_to_left", "righttoleft") || trimmed.contains("右") ->
                    ComicReadingDirection.RTL
                norm in setOf("ltr", "left_to_right", "lefttoright") || trimmed.contains("左") ->
                    ComicReadingDirection.LTR
                else -> null
            }
        }

        fun parseComicFormat(raw: String): ComicFormat? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val normalized = trimmed.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
            return when {
                normalized in setOf("illustration_page", "illustration") || trimmed.contains("插画") -> ComicFormat.ILLUSTRATION_PAGE
                normalized in setOf("webtoon_strip", "webtoon", "strip", "vertical_strip") ||
                    trimmed.contains("条漫") || trimmed.contains("竖漫") -> ComicFormat.WEBTOON_STRIP

                normalized in setOf("manga_page", "manga", "page", "comic_page") ||
                    trimmed.contains("页漫") || trimmed.contains("翻页") || trimmed.contains("分页") -> ComicFormat.MANGA_PAGE

                else -> null
            }
        }

        fun parseComicArtStyle(raw: String): ComicArtStyle? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val normalized = trimmed.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')

            ComicArtStyle.entries.firstOrNull {
                it.name.lowercase(Locale.ROOT) == normalized || it.label == trimmed
            }?.let { return it }

            return when {
                trimmed.contains("灰阶") -> ComicArtStyle.FINE_GRAYSCALE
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
                trimmed.contains("双格") || trimmed.contains("两格") -> ComicPageLayoutTemplate.SPLIT_2
                trimmed.contains("顶跨") -> ComicPageLayoutTemplate.HERO_TOP_3
                trimmed.contains("底跨") -> ComicPageLayoutTemplate.HERO_BOTTOM_3
                trimmed.contains("错落") -> ComicPageLayoutTemplate.CLASSIC_4_UNEVEN
                trimmed.contains("五格") -> ComicPageLayoutTemplate.DYNAMIC_5
                else -> null
            }
        }
    }
}
