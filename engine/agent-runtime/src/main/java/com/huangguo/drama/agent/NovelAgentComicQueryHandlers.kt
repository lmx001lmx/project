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

internal fun NovelAgentComicToolExecutor.handleListComicChapters(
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

internal fun NovelAgentComicToolExecutor.handleGetComicChapter(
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

internal suspend fun NovelAgentComicToolExecutor.handleAdaptComicChapter(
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

private fun NovelAgentComicToolExecutor.candidatePayload(candidate: ComicPanelCandidate) = buildJsonObject {
    put("candidate_id", candidate.id)
    put("image_path", candidate.imagePath)
    put("quality_status", candidate.qualityStatus.name)
    if (candidate.qualityStatus in setOf(ComicQualityStatus.VISION_PASSED, ComicQualityStatus.VISION_FAILED)) {
        put("quality_score", candidate.qualityScore)
    }
}

internal suspend fun NovelAgentComicToolExecutor.handleRenderComicPanels(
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
