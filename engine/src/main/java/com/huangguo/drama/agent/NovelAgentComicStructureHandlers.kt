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

import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.SAFE_ID_PATTERN
import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.MODEL_OVERRIDE_PATTERN
import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.sanitizeMessage
import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.parseComicFormat
import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.parseComicArtStyle
import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.parseReadingDirection
import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.parseBubbleType
import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.parseBubbleAnchor
import com.huangguo.drama.agent.NovelAgentComicToolExecutor.Companion.parsePageLayoutTemplate

internal suspend fun NovelAgentComicToolExecutor.handleEditComicStructure(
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

private fun NovelAgentComicToolExecutor.resolveDirectorPanelTargets(chapter: ComicChapter, args: JsonObject): List<ComicPanel> {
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

private fun NovelAgentComicToolExecutor.normalizeDirectorEnumValue(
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

private fun NovelAgentComicToolExecutor.isValidModelOverride(value: String): Boolean =
    value.isEmpty() || (value.length <= 120 && MODEL_OVERRIDE_PATTERN.matches(value))

private suspend fun NovelAgentComicToolExecutor.handleUpdatePanelDirector(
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

private suspend fun NovelAgentComicToolExecutor.handleUpdateProjectRenderPolicy(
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

internal fun JsonObjectBuilder.putPanelFollowUp(chapter: ComicChapter, freshCandidatePanelId: String? = null) {
    put("pending_candidate_panel_ids", buildJsonArray {
        chapter.panels.filter { it.id == freshCandidatePanelId || (it.candidates.isNotEmpty() && !it.hasReadableImage()) }
            .forEach { add(JsonPrimitive(it.id)) }
    })
    put("chapter_pending_review_panel_ids", buildJsonArray {
        chapter.panels.filter { !it.needsRedraw && it.needsVisionReview() && it.hasReadableImage() }
            .forEach { add(JsonPrimitive(it.id)) }
    })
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

private fun NovelAgentComicToolExecutor.structureResult(chapter: ComicChapter, action: String, summary: String, panelId: String = "") =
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

internal suspend fun NovelAgentComicToolExecutor.handleExportComicOmnibus(args: JsonObject, context: ToolExecutionContext): AgentToolExecutionResult {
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

private fun NovelAgentComicToolExecutor.handleRenameChapterStructure(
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

private fun NovelAgentComicToolExecutor.handleDeletePanelStructure(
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

private fun NovelAgentComicToolExecutor.handleReorderPanelsStructure(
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

private fun NovelAgentComicToolExecutor.handleUpdatePageLayoutStructure(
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

internal suspend fun NovelAgentComicToolExecutor.handleDeleteComicChapter(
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

internal suspend fun NovelAgentComicToolExecutor.handleExportComicChapter(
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
