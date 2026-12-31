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

internal fun NovelAgentComicToolExecutor.handleEditComicPanelBubbles(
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

internal suspend fun NovelAgentComicToolExecutor.handleRegenerateComicPanel(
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

internal suspend fun NovelAgentComicToolExecutor.handleInpaintComicPanel(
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

internal suspend fun NovelAgentComicToolExecutor.handleInspectComicQuality(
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

private fun NovelAgentComicToolExecutor.comicTextAdvice(panels: List<ComicPanel>): List<JsonObject> = buildList {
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

internal fun NovelAgentComicToolExecutor.currentFidelityIssues(chapter: ComicChapter) = if (chapter.sourceNovelText.isBlank()) {
    chapter.fidelityReport?.issues.orEmpty()
} else ComicScriptAdapter.evaluateDialogueCoverage(chapter.sourceNovelText, chapter).issues
