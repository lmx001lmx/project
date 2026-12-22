package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.VisionInspectionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.huangguo.drama.data.remote.BudgetExceededException
import kotlinx.serialization.Serializable
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@Serializable
enum class ComicQualityStatus(val label: String) {
    NOT_CHECKED("未检查"), LOCAL_ONLY("仅本地检查"), VISION_PASSED("视觉通过"),
    VISION_FAILED("视觉未通过"), VISION_ERROR("视觉调用异常")
}

fun ComicPanel.hasReadableImage(): Boolean = status == ComicPanelStatus.READY && !isPlaceholder &&
    usedRemote != false && ComicExporter.isDecodableImage(File(imagePath))

fun ComicPanel.isUsable(threshold: Int = ComicQualityGate.DEFAULT_PASS_THRESHOLD): Boolean =
    !needsVisionReview(threshold) && qualityStatus != ComicQualityStatus.VISION_FAILED && hasReadableImage()

fun ComicPanel.meetsQuality(gate: ComicQualityGate?, vision: AgentModelProfile?): Boolean =
    if (gate != null) {
        gate.accepts(this, vision) && qualityStatus != ComicQualityStatus.VISION_FAILED && hasReadableImage()
    } else {
        isUsable()
    }

fun ComicPanel.hasPassingScore(requireVision: Boolean, threshold: Int = ComicQualityGate.DEFAULT_PASS_THRESHOLD) =
    qualityScore >= threshold && (qualityStatus == ComicQualityStatus.VISION_PASSED ||
        (!requireVision && qualityStatus == ComicQualityStatus.LOCAL_ONLY))

/** A local file check cannot supersede an unresolved visual review, even after a model is removed. */
fun ComicPanel.needsVisionReview(threshold: Int = ComicQualityGate.DEFAULT_PASS_THRESHOLD): Boolean =
    qualityStatus == ComicQualityStatus.VISION_ERROR ||
        (qualityStatus == ComicQualityStatus.VISION_PASSED && !hasPassingScore(requireVision = true, threshold = threshold))

fun ComicPanel.isProductionReady(
    enableQualityGate: Boolean,
    requireVision: Boolean,
    threshold: Int = ComicQualityGate.DEFAULT_PASS_THRESHOLD
): Boolean = !needsRedraw && (!enableQualityGate || hasPassingScore(requireVision, threshold)) && isUsable(threshold)

/** Inspection never authorizes the first draw of a draft or a changed brief. */
fun ComicPanel.canInspectDrawing(): Boolean = !needsRedraw &&
    status == ComicPanelStatus.READY && (candidates.isEmpty() || hasReadableImage())

typealias ComicVisionCall = suspend (AgentModelProfile, String, suspend () -> VisionInspectionResult) -> VisionInspectionResult

@Serializable
data class ComicPanelQualityReport(
    val panelId: String,
    val panelIndex: Int,
    val passed: Boolean,
    val score: Int,
    val summary: String,
    val issues: List<String> = emptyList(),
    val suggestedPromptFix: String = "",
    val status: ComicQualityStatus = ComicQualityStatus.NOT_CHECKED,
    val usedVisionBackend: Boolean = false
)

@Serializable
data class ComicChapterQualitySummary(
    val chapterId: String,
    val totalPanels: Int,
    val inspectedPanels: Int,
    val passedPanels: Int,
    val failedPanelIds: List<String>,
    val averageScore: Int,
    val reports: List<ComicPanelQualityReport>
)

class ComicQualityGate(
    private val llmBackend: AgentLlmBackend? = null,
    private val passThreshold: Int = DEFAULT_PASS_THRESHOLD
) {
    private val effectivePassThreshold: Int = passThreshold.coerceIn(0, 100)

    fun reviewDigest(panel: ComicPanel, style: ComicArtStyle, vision: AgentModelProfile?, key: String,
                     references: List<ComicImageBinding> = emptyList()): String {
        val digest = comicRequestDigest(effectivePassThreshold.toString(), buildExpectedDescription(panel, style),
            vision?.providerKind?.name, vision?.baseUrl, vision?.modelName, vision?.maxTokens?.toString(),
            (llmBackend != null && vision != null && (!vision.requiresApiKey || key.isNotBlank())).toString())
        // Keep previous review checkpoints valid when no thinking parameter is sent.
        val base = if (vision?.thinkingEnabled == true) comicRequestDigest(digest, vision.thinkingEffort.wireValue) else digest
        if (vision == null || references.isEmpty()) return base
        return comicRequestDigest(base, *references.flatMap { ref ->
            val file = File(ref.path.removePrefix("file://"))
            val stamp = try {
                if (file.isFile) ComicPublishManifest.sha256Hex(file) else ""
            } catch (_: java.io.IOException) { "unreadable" }
            listOf(ref.purpose, ref.path, stamp)
        }.toTypedArray())
    }

    fun accepts(panel: ComicPanel, vision: AgentModelProfile?): Boolean =
        !panel.needsVisionReview(effectivePassThreshold) && panel.hasPassingScore(vision != null, effectivePassThreshold)

    fun requireAvailableForDrawing(vision: AgentModelProfile?, key: String) {
        check(vision == null || (llmBackend != null && (!vision.requiresApiKey || key.isNotBlank()))) {
            "视觉审核不可用，请先检查视觉模型和 API Key，再开始绘制"
        }
    }

    suspend fun inspectPanel(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        visionProfile: AgentModelProfile? = null,
        apiKey: String = "",
        visionCall: ComicVisionCall? = null,
        references: List<ComicImageBinding> = emptyList()
    ): ComicPanelQualityReport {
        currentCoroutineContext().ensureActive()
        val localFailure = runLocalHardCheck(panel)
        if (localFailure != null) {
            return localFailure
        }

        val backend = llmBackend
        if (backend == null || visionProfile == null || (visionProfile.requiresApiKey && apiKey.isBlank())) {
            val local = visionProfile == null
            val reason = if (local) "仅本地图片检查，未启用视觉模型抽检" else "缺少视觉后端或 API Key，无法执行视觉审核"
            return ComicPanelQualityReport(
                panelId = panel.id,
                panelIndex = panel.panelIndex,
                passed = local && LOCAL_FALLBACK_SCORE >= effectivePassThreshold,
                score = if (local) LOCAL_FALLBACK_SCORE else 0,
                summary = reason,
                issues = if (local) emptyList() else listOf(reason),
                status = if (local) ComicQualityStatus.LOCAL_ONLY else ComicQualityStatus.VISION_ERROR
            )
        }

        val cleanPath = panel.imagePath.trim()
        val comparison = references.reviewReferences(cleanPath)
        val expectedDescription = buildString {
            append(buildExpectedDescription(panel, artStyle, comparison.any { it.kind == ComicReferenceKind.STYLE }))
            if (comparison.isNotEmpty()) {
                appendLine()
                appendLine("只给第1张待检底图打分。后面的图仅用于对照，忽略参考图自身的文字、水印和排版。")
                comparison.forEachIndexed { index, ref -> appendLine("第${index + 2}张图用于${ref.purpose}。") }
                append("按实际提供的参考检查五官发型、当前服装、线条灰阶、场景与动作衔接。允许构图、景别和剧情明确要求的变化。问题中标明参考图号、人物及具体差异。")
            }
        }

        val visionResult = try {
            val request: suspend () -> VisionInspectionResult = {
                if (comparison.isEmpty()) backend.inspectImage(visionProfile, apiKey, cleanPath, expectedDescription)
                else backend.compareComicImages(visionProfile, apiKey, cleanPath, expectedDescription, comparison.map { it.path })
            }
            visionCall?.invoke(visionProfile, expectedDescription, request) ?: request()
        } catch (ce: CancellationException) {
            throw ce
        } catch (stop: BudgetExceededException) {
            throw stop
        } catch (err: Exception) {
            val briefReason = err.message.orEmpty().trim().take(80)
                .ifBlank { err::class.simpleName ?: "未知异常" }
            return ComicPanelQualityReport(
                panelId = panel.id,
                panelIndex = panel.panelIndex,
                passed = false, score = 0, status = ComicQualityStatus.VISION_ERROR, usedVisionBackend = true,
                summary = "视觉审核调用异常：$briefReason", issues = listOf(briefReason)
            )
        }

        val report = buildReportFromVision(panel, artStyle, visionResult)
        return if (comparison.isEmpty() || report.status == ComicQualityStatus.VISION_ERROR) report
            else report.copy(summary = "对照 ${comparison.size} 张参考图 · ${report.summary}")
    }

    suspend fun inspectChapter(
        chapter: ComicChapter,
        visionProfile: AgentModelProfile? = null,
        apiKey: String = "",
        maxPanelsToInspect: Int = Int.MAX_VALUE,
        visionCall: ComicVisionCall? = null
    ): ComicChapterQualitySummary {
        val limit = maxPanelsToInspect.coerceAtLeast(0)
        val panelsToInspect = chapter.panels.take(limit)
        val reports = panelsToInspect.map { panel ->
            inspectPanel(
                panel = panel,
                artStyle = chapter.artStyle,
                visionProfile = visionProfile,
                apiKey = apiKey, visionCall = visionCall
            )
        }

        val passedPanels = reports.count { it.passed }
        val failedPanelIds = reports.filterNot { it.passed }.map { it.panelId }
        val averageScore = if (reports.isEmpty()) {
            0
        } else {
            (reports.sumOf { it.score }.toDouble() / reports.size).roundToInt()
        }

        return ComicChapterQualitySummary(
            chapterId = chapter.id,
            totalPanels = chapter.panels.size,
            inspectedPanels = reports.size,
            passedPanels = passedPanels,
            failedPanelIds = failedPanelIds,
            averageScore = averageScore,
            reports = reports
        )
    }

    private fun runLocalHardCheck(panel: ComicPanel): ComicPanelQualityReport? {
        val cleanPath = panel.imagePath.trim()
        if (cleanPath.isEmpty()) {
            return ComicPanelQualityReport(
                panelId = panel.id,
                panelIndex = panel.panelIndex,
                passed = false,
                score = 0,
                summary = "分格图片路径为空，无法通过本地体检",
                issues = listOf("图片路径为空"),
                suggestedPromptFix = "请重新生成该分格图像并确认输出文件路径已写入。"
            )
        }

        val imageFile = File(cleanPath)
        if (!imageFile.exists() || !imageFile.isFile) {
            return ComicPanelQualityReport(
                panelId = panel.id,
                panelIndex = panel.panelIndex,
                passed = false,
                score = 0,
                summary = "分格图片文件不存在：${imageFile.name}",
                issues = listOf("图片文件不存在"),
                suggestedPromptFix = "请重新生成该分格图像并检查本地存储路径权限。"
            )
        }

        val fileLength = imageFile.length()
        if (panel.status != ComicPanelStatus.READY || panel.isPlaceholder || panel.usedRemote == false ||
            !ComicExporter.isDecodableImage(imageFile)) {
            return ComicPanelQualityReport(
                panelId = panel.id,
                panelIndex = panel.panelIndex,
                passed = false,
                score = 0,
                summary = "分格尚未完成、为占位图或无法解码（${fileLength} 字节）",
                issues = listOf("图片不可用（${fileLength} 字节），请检查生成状态及图片内容"),
                suggestedPromptFix = "请重新生成该分格图像，避免下载中断或编码损坏。"
            )
        }

        return null
    }

    private fun buildExpectedDescription(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        hasStyleImage: Boolean = false
    ): String {
        val characters = panel.characterNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("、")
            .ifBlank { "无特定命名角色" }

        val scene = panel.sceneName.trim()
        val camera = panel.cameraAngle.trim()
        val visual = panel.visualPrompt.trim().ifBlank { "未提供详细画面描述" }

        return buildString {
            append("漫画分格视觉质检。")
            val custom = panel.drawnStyle
            if (custom != null) {
                append("目标画风为自定义画风包「${custom.name}」。")
                append(custom.prompt.ifBlank {
                    if (hasStyleImage) "画风以本次随附的画风参考图为准。" else "未提供画风描述，请只检查画面质量，不推断参考图内容。"
                })
            } else {
                append("目标画风：${artStyle.label}")
                if (artStyle.isMonochrome) append("（纯黑白单色网点风格，严禁混入彩色）")
                if (artStyle == ComicArtStyle.FINE_GRAYSCALE) append(artStyle.subtitle)
            }
            append("；出场角色：$characters")
            if (scene.isNotEmpty()) {
                append("；场景：$scene")
            }
            if (camera.isNotEmpty()) {
                append("；镜头：$camera")
            }
            append("；预期画面描述：$visual。")
            append("重点核查：严禁出现乱码文字/AI手绘气泡/多余肢体/水印，确保角色外貌与服饰一致、画风统一且构图干净。")
        }
    }

    private fun buildReportFromVision(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        result: VisionInspectionResult
    ): ComicPanelQualityReport {
        if (result.reviewError) return ComicPanelQualityReport(
            panelId = panel.id, panelIndex = panel.panelIndex, passed = false, score = 0,
            summary = result.summary, issues = result.issues, usedVisionBackend = true,
            status = ComicQualityStatus.VISION_ERROR
        )
        val normalizedScore = result.score.coerceIn(0, 100)
        val cleanedIssues = result.issues
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val passed = result.passed && normalizedScore >= effectivePassThreshold
        val summary = result.summary.trim().ifBlank {
            if (passed) {
                "视觉质检通过（${normalizedScore} 分）"
            } else {
                "视觉质检未通过（${normalizedScore} 分，低于阈值 ${effectivePassThreshold} 分）"
            }
        }
        val suggestedFix = if (passed && cleanedIssues.isEmpty()) {
            ""
        } else {
            buildSuggestedPromptFix(
                panel = panel,
                artStyle = artStyle,
                summary = summary,
                issues = cleanedIssues,
                passed = passed
            )
        }

        return ComicPanelQualityReport(
            panelId = panel.id,
            panelIndex = panel.panelIndex,
            passed = passed,
            score = normalizedScore,
            summary = summary,
            issues = cleanedIssues,
            suggestedPromptFix = suggestedFix, usedVisionBackend = true,
            status = if (passed) ComicQualityStatus.VISION_PASSED else ComicQualityStatus.VISION_FAILED
        )
    }

    private fun buildSuggestedPromptFix(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        summary: String,
        issues: List<String>,
        passed: Boolean
    ): String {
        val corpus = (issues + summary).joinToString(" ").lowercase(Locale.ROOT)
        val suggestions = mutableListOf<String>()

        if (containsAny(corpus, TEXT_OR_WATERMARK_KEYWORDS)) {
            suggestions += "加强无文字/无水印约束：在提示词末尾强调 \"${ComicArtStyle.MANDATORY_NO_TEXT_CONSTRAINT}, no gibberish text, no hand-drawn speech bubbles, no logos or signatures\"，并在负向提示词中提高 text, speech bubble, watermark 权重。"
        }

        if (containsAny(corpus, CHARACTER_DRIFT_KEYWORDS)) {
            val characterHint = panel.characterNames
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("、")
            val subject = if (characterHint.isNotEmpty()) "（$characterHint）" else ""
            suggestions += "锁定角色服饰与外貌特征$subject：在提示词中明确发色、发型、核心服装款式、主色调与面部标识，避免人物漂移。"
        }

        if (containsAny(corpus, ANATOMY_KEYWORDS)) {
            suggestions += "强化人体结构约束：追加 \"accurate human anatomy, natural hands with five fingers, no extra limbs, no deformed body\" 并降低极端透视复杂度。"
        }

        if (containsAny(corpus, STYLE_MISMATCH_KEYWORDS)) {
            if (panel.drawnStyle != null) suggestions += "延续当前画风包的笔触、配色和质感。"
            else suggestions += "强化画风一致性：在提示词开头固定「${artStyle.label}」风格前缀（${artStyle.promptPrefix}）并保留对应负向约束。"
        }

        if (suggestions.isEmpty() && !passed) {
            suggestions += "优化画面提示词以贴合「${panel.drawnStyle?.name ?: artStyle.label}」画风与预期剧情，同时保留 \"${ComicArtStyle.MANDATORY_NO_TEXT_CONSTRAINT}\" 约束后重新生图。"
        }

        return suggestions.joinToString(" ")
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean =
        keywords.any { keyword -> text.contains(keyword) }

    companion object {
        const val DEFAULT_PASS_THRESHOLD: Int = 72
        const val LOCAL_FALLBACK_SCORE: Int = 80

        private val TEXT_OR_WATERMARK_KEYWORDS = listOf(
            "文字", "乱码", "气泡", "水印", "字幕", "签名", "标语", "logo",
            "text", "garbled", "gibberish", "bubble", "watermark", "caption", "signature"
        )

        private val CHARACTER_DRIFT_KEYWORDS = listOf(
            "角色", "人物", "漂移", "走样", "撞脸", "服饰", "服装", "衣着", "发型", "外貌", "五官", "一致性",
            "character", "outfit", "costume", "clothing", "hair", "face", "identity", "drift", "inconsistent"
        )

        private val ANATOMY_KEYWORDS = listOf(
            "肢体", "手指", "手部", "多手", "多指", "畸变", "扭曲", "解剖", "比例",
            "limb", "finger", "hand", "anatomy", "deform", "malformed", "extra"
        )

        private val STYLE_MISMATCH_KEYWORDS = listOf(
            "画风", "风格", "色彩", "上色", "黑白", "网点", "写实", "3d",
            "style", "monochrome", "color", "shading", "photorealistic"
        )
    }
}
