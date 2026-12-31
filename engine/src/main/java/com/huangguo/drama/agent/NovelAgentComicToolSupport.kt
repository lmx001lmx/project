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

internal fun NovelAgentComicToolExecutor.serializeBubble(b: ComicSpeechBubble): JsonObject = buildJsonObject {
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

internal fun NovelAgentComicToolExecutor.serializeQualityReport(report: ComicPanelQualityReport): JsonObject = buildJsonObject {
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

internal fun NovelAgentComicToolExecutor.resolveProjectId(args: JsonObject, context: ToolExecutionContext): String {
    val bound = context.projectId.trim()
    // Bound sessions are authoritative. An unbound session may target only a project ID
    // explicitly supplied by the user/model from current project-query results.
    val target = bound.ifBlank { args.optionalStr("project_id").trim() }
    require(target.isNotEmpty()) { "当前会话尚未绑定项目；请先选择项目，或明确指定有效的 project_id" }
    validateSafeIdentifier(target, "project_id")
    return target
}

internal fun NovelAgentComicToolExecutor.resolveChapter(projectId: String, args: JsonObject): ComicChapter? {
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

internal fun NovelAgentComicToolExecutor.resolvePanel(chapter: ComicChapter, args: JsonObject): Result<ComicPanel> {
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

internal suspend fun NovelAgentComicToolExecutor.loadCreationContextMaps(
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

internal fun NovelAgentComicToolExecutor.resolveComicLlmSlot(): Pair<AgentModelProfile, String>? {
    val store = modelSlotStore ?: return null
    return store.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)
        ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
}

internal fun NovelAgentComicToolExecutor.resolveComicVisionSlot(): Pair<AgentModelProfile, String>? {
    val store = modelSlotStore ?: return null
    return store.resolveProfileWithApiKey(AgentModelSlot.VISION)
        ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
}

internal fun NovelAgentComicToolExecutor.validateSafeIdentifier(value: String, fieldName: String) {
    require(value.isNotBlank() && !value.contains("..") && SAFE_ID_PATTERN.matches(value)) {
        "$fieldName 包含非法字符（仅允许字母、数字、点、下划线、连字符，且不允许 ..）"
    }
}

internal fun NovelAgentComicToolExecutor.parseArgsObject(argsJson: String): JsonObject {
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

internal fun JsonObject.optionalStr(key: String): String {
    val value = this[key] ?: return ""
    if (value is JsonNull) return ""
    return str(key)
}

internal fun JsonObject.optionalDouble(key: String): Double? {
    val value = this[key] ?: return null
    if (value is JsonNull) return null
    require(value is JsonPrimitive && !value.isString && value.doubleOrNull != null) {
        "$key 必须是数字"
    }
    return value.doubleOrNull
}

internal fun JsonObject.optionalUnitCoord(key: String, label: String): Float? {
    val d = optionalDouble(key) ?: return null
    require(d.isFinite() && d in 0.0..1.0) {
        "$label 必须在 0.0 到 1.0 之间"
    }
    return d.toFloat()
}

internal fun NovelAgentComicToolExecutor.errorResult(message: String): AgentToolExecutionResult = AgentToolExecutionResult(
    ok = false,
    summary = message,
    payloadJson = buildJsonObject { put("error", message) }.toString()
)
