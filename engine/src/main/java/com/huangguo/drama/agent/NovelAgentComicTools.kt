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
    internal val repository: DramaRepository,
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
    internal val repository: DramaRepository?,
    internal val modelSlotStore: AgentModelSlotStore?,
    internal val comicBookStore: ComicBookStore,
    internal val comicGenerationPipeline: ComicGenerationPipeline,
    internal val qualityGate: ComicQualityGate? = null,
    internal val json: Json = Json {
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

    internal fun comicScope(vararg fields: Any?): String = UUID.nameUUIDFromBytes(
        JsonArray(fields.map { JsonPrimitive(it?.toString()) }).toString().toByteArray()
    ).toString()

    internal fun mutationPause(chapter: ComicChapter, scope: String, title: String): AgentToolExecutionResult {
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

    internal fun JsonObjectBuilder.putChapterProgress(
        chapter: ComicChapter,
        requireVision: Boolean = chapter.enableQualityGate && resolveComicVisionSlot() != null,
        freshCandidatePanelId: String? = null
    ) {
        put("panel_count", chapter.panels.size)
        put("ready_panel_count", chapter.panels.count { it.isProductionReady(chapter.enableQualityGate, requireVision) })
        putPanelFollowUp(chapter, freshCandidatePanelId)
    }

    companion object {
        internal val SAFE_ID_PATTERN = Regex("^[A-Za-z0-9._-]+$")
        internal val MODEL_OVERRIDE_PATTERN = Regex("^[A-Za-z0-9._\\-/:]{1,120}$")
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
