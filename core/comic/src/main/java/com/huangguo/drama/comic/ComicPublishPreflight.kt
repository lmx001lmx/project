package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

// -----------------------------------------------------------------------------
// Feature 12: 发布前规范预检 & 多平台打包导出中心
// -----------------------------------------------------------------------------

@Serializable
enum class ComicPreflightSeverity(val label: String) {
    ERROR("阻断错误"),
    WARNING("建议检查")
}

@Serializable
data class ComicPreflightFinding(
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val severity: ComicPreflightSeverity,
    val code: String,
    val message: String
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ComicBookPublishConfig(
    val seriesTitle: String = "",
    val authorName: String = "",
    val publisher: String = "黄果漫画工作室",
    val volumeNumber: Int = 1,
    val synopsis: String = "",
    val copyrightNotice: String = "",
    val customCoverPath: String = "",
    val exportWidthPx: Int = 1080,
    val maxStripHeightPx: Int = 8192,
    val exportFormat: ComicExportFormat = ComicExportFormat.PNG,
    val compressionQuality: Int = 95,
    val allowOldImages: Boolean = false,
    val exportPdf: Boolean = true,
    val exportCbz: Boolean = true,
    val includeCoverAndToc: Boolean = true,
    val orderedChapterIds: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val maxSliceBytes: Long = 0L
)

/**
 * 轻量级发行中心偏好记忆（按项目落盘到 `filesDir/comic_publish_prefs/`，零 Room DB 迁移）。
 * 仅保存可复用的导出规格与署名字段，不缓存 `customCoverPath`、`orderedChapterIds` 与 `allowOldImages`。
 */
object ComicPublishPreferencesStore {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private fun prefsFile(rootFilesDir: File, projectId: String): File {
        val key = projectId.trim().ifBlank { "default" }
        val safeName = key.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            .take(12)
        return File(File(rootFilesDir, "comic_publish_prefs"), "${safeName}_$digest.json")
    }

    fun load(rootFilesDir: File, projectId: String): ComicBookPublishConfig? {
        if (projectId.isBlank()) return null
        val file = prefsFile(rootFilesDir, projectId)
        if (!file.isFile || file.length() !in 2L..65_536L) return null
        return runCatching {
            json.decodeFromString(ComicBookPublishConfig.serializer(), file.readText(StandardCharsets.UTF_8))
        }.getOrNull()
    }

    fun save(rootFilesDir: File, projectId: String, config: ComicBookPublishConfig) {
        if (projectId.isBlank()) return
        val sanitized = config.copy(
            seriesTitle = "",
            customCoverPath = "",
            allowOldImages = false,
            orderedChapterIds = emptyList()
        )
        val target = prefsFile(rootFilesDir, projectId)
        target.parentFile?.mkdirs()
        val encoded = json.encodeToString(ComicBookPublishConfig.serializer(), sanitized)
            .toByteArray(StandardCharsets.UTF_8)
        ComicExporter.writeFileAtomically(target) { out -> out.write(encoded) }
    }
}

object ComicPublishPreflightChecker {

    fun requireReady(
        chapters: List<ComicChapter>, allowOldImages: Boolean = false,
        requireVision: Boolean = false, completeSelection: Boolean = true,
        customCoverPath: String = "",
        requireUniformReadingDirection: Boolean = false
    ) {
        val error = checkChapters(
            chapters, allowOldImages, requireVision, completeSelection,
            checkDuplicates = false, customCoverPath = customCoverPath,
            requireUniformReadingDirection = requireUniformReadingDirection
        ).firstOrNull { it.severity == ComicPreflightSeverity.ERROR }
        if (error != null) throw IllegalStateException(error.message)
    }

    fun checkChapters(
        chapters: List<ComicChapter>,
        allowOldImages: Boolean = false,
        requireVision: Boolean = false,
        completeSelection: Boolean = true,
        checkDuplicates: Boolean = true,
        customCoverPath: String = "",
        requireUniformReadingDirection: Boolean = false,
        exportWidthPx: Int = 0
    ): List<ComicPreflightFinding> {
        if (chapters.isEmpty()) {
            return listOf(
                ComicPreflightFinding(
                    chapterId = "",
                    chapterNumber = 0,
                    chapterTitle = "",
                    severity = ComicPreflightSeverity.ERROR,
                    code = "EMPTY_SELECTION",
                    message = "未选择任何待发布章节"
                )
            )
        }
        val findings = mutableListOf<ComicPreflightFinding>()
        val ordered = chapters.sortedWith(comicReadingOrder)
        require(ordered.all { it.projectId == ordered.first().projectId }) { "不能合并不同项目的漫画" }
        ordered.groupBy { it.parentChapterNumber ?: it.chapterNumber }.forEach { (number, siblings) ->
            if (siblings.any { it.subEpisodeIndex != null || it.subEpisodeTotal != null }) {
                val total = siblings.map { it.subEpisodeTotal }.distinct().singleOrNull()
                val indices = siblings.mapNotNull { it.subEpisodeIndex }.toSet()
                if (total == null || total < 1 || siblings.any { it.subEpisodeIndex == null } ||
                    indices.any { it !in 1..total } || (completeSelection && indices.size != total)) {
                    findings += ComicPreflightFinding(siblings.first().id, number, siblings.first().title,
                        ComicPreflightSeverity.ERROR, "MISSING_SUB_EPISODES",
                        "第 $number 章子话不全或编号冲突，请核对分话和主稿后再发布")
                }
            }
        }
        val directions = ordered.map { it.readingDirection }.distinct()
        if (directions.size > 1) {
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = if (requireUniformReadingDirection) ComicPreflightSeverity.ERROR else ComicPreflightSeverity.WARNING,
                code = "MIXED_READING_DIRECTION",
                message = if (requireUniformReadingDirection) {
                    "合集各话阅读方向必须一致：${
                        ordered.joinToString("、") { "第 ${it.chapterNumber} 话 ${it.readingDirection}" }
                    }"
                } else {
                    "所选话次同时包含左向右(LTR)与日漫右向左(RTL)，建议统一后再合并出版"
                }
            )
        }
        if (ordered.map { it.includeCoverPage }.distinct().size > 1) {
            val withCover = ordered.filter { it.includeCoverPage }
                .joinToString("、") { "第 ${it.chapterNumber} 话" }
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = ComicPreflightSeverity.WARNING,
                code = "MIXED_CHAPTER_COVER_PAGE",
                message = "所选话次的单话封面设置不一致（$withCover 含单话封面页，其余不含），合集导出会按各话设置混排单话封面"
            )
        }
        if (ordered.map { it.format }.distinct().size > 1) {
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = ComicPreflightSeverity.WARNING,
                code = "MIXED_COMIC_FORMAT",
                message = "所选话次同时包含条漫与页漫两种排版格式，合集导出可能出现版式割裂"
            )
        }
        if (ordered.map { it.artStyle.isMonochrome }.distinct().size > 1) {
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = ComicPreflightSeverity.WARNING,
                code = "MIXED_MONOCHROME_STYLE",
                message = "所选话次同时包含黑白漫画与彩色漫画风格，合集视觉风格可能不统一"
            )
        }
        val duplicateSlots = ordered
            .groupBy { (it.parentChapterNumber ?: it.chapterNumber) to (it.subEpisodeIndex ?: 0) }
            .filterValues { it.size > 1 }
        if (duplicateSlots.isNotEmpty()) {
            val dupNumbers = duplicateSlots.keys.map { it.first }.distinct().sorted()
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = dupNumbers.first(),
                chapterTitle = "",
                severity = ComicPreflightSeverity.ERROR,
                code = "DUPLICATE_CHAPTER_NUMBER",
                message = "存在重复话次/版本槽位（第 ${dupNumbers.joinToString("、")} 话），请先指定唯一主稿或取消同槽位分支版本"
            )
        }

        ordered.forEach { ch ->
            if (ch.truncated) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "TRUNCATED_CHAPTER",
                    "第 ${ch.chapterNumber} 话原文改编被截断（仅处理 ${ch.processedChars} 字），请重新改编完整章节后再导出"
                )
            }
            if (ch.panels.isEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "EMPTY_PANELS", "第 ${ch.chapterNumber} 话没有任何分格"
                )
                return@forEach
            }
            val unready = ch.panels.filterNot { it.hasReadableImage() }
            if (unready.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "MISSING_PANEL_IMAGE",
                    "第 ${ch.chapterNumber} 话有 ${unready.size} 格尚未成图或文件损坏（如第 ${unready.take(3).joinToString("、") { (it.panelIndex + 1).toString() }} 格）"
                )
            }
            if (ch.format.isPaged) {
                val pagesError = runCatching { ch.checkedPages() }.exceptionOrNull()
                if (pagesError != null) {
                    findings += ComicPreflightFinding(
                        ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                        "INVALID_PAGE_LAYOUT",
                        "第 ${ch.chapterNumber} 话分页缺格或超出模板容量，请重新排版后再导出"
                    )
                }
            }
            val needsRedraw = ch.panels.filter { it.needsRedraw }
            if (needsRedraw.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title,
                    if (allowOldImages) ComicPreflightSeverity.WARNING else ComicPreflightSeverity.ERROR,
                    "PENDING_REDRAW_PROMPT",
                    if (allowOldImages) {
                        "第 ${ch.chapterNumber} 话有 ${needsRedraw.size} 格提示词已改但尚未重绘（已明确选择沿用旧底图）"
                    } else {
                        "第 ${ch.chapterNumber} 话有 ${needsRedraw.size} 格提示词已改但尚未重绘；请先重绘，或明确允许沿用旧底图"
                    }
                )
            }
            val staleQuality = ch.panels.filter {
                it.needsVisionReview() || it.qualityStatus == ComicQualityStatus.VISION_FAILED ||
                    (ch.enableQualityGate && !it.hasPassingScore(requireVision))
            }
            if (staleQuality.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "UNCHECKED_QUALITY",
                    "第 ${ch.chapterNumber} 话仍有 ${staleQuality.size} 格未完成或未通过质检（如第 ${staleQuality.take(3).joinToString("、") { (it.panelIndex + 1).toString() }} 格），请先复核后再导出"
                )
            }
            val orderedPanels = if (checkDuplicates) ch.panels.sortedBy { it.panelIndex } else emptyList()
            var prevDigest: String? = null
            var prevPanelIndex: Int? = null
            orderedPanels.forEach { panel ->
                val file = panel.imagePath.takeIf { it.isNotBlank() }?.let(::File)
                val digest = file?.takeIf { it.isFile }?.let(::sha1Hex)
                if (digest != null && digest == prevDigest) {
                    val prevDisplay = (prevPanelIndex ?: panel.panelIndex) + 1
                    findings += ComicPreflightFinding(
                        ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                        "CONSECUTIVE_DUPLICATE_IMAGE",
                        "第 ${ch.chapterNumber} 话第 $prevDisplay 格与第 ${panel.panelIndex + 1} 格原图内容完全一致，疑似重复图"
                    )
                }
                prevDigest = digest
                prevPanelIndex = panel.panelIndex
            }
            val lowResPanels = mutableListOf<Int>()
            val upscaledPanels = mutableListOf<Int>()
            val aspectMismatchPanels = mutableListOf<Int>()
            val bubbleOverflowPanels = mutableListOf<Int>()
            val bubbleCollisionPanels = mutableListOf<Int>()
            val missingSecondaryPanels = mutableListOf<Int>()
            val invalidSecondaryPanels = mutableListOf<Int>()
            val secondaryAspectMismatchPanels = mutableListOf<Int>()
            ch.panels.sortedBy { it.panelIndex }.forEach { panel ->
                val file = panel.imagePath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                if (file != null) {
                    val dims = probeImageDimensions(file)
                    if (dims != null) {
                        val (w, h) = dims
                        if (minOf(w, h) < 480 || maxOf(w, h) < 640) {
                            lowResPanels += panel.panelIndex + 1
                        }
                        if (exportWidthPx > 0 && w > 0 && w < (exportWidthPx * 0.72f)) {
                            upscaledPanels += panel.panelIndex + 1
                        }
                        val expectedRatio = panel.aspect.aspectRatio
                        val actualRatio = w.toFloat() / h.toFloat()
                        if (expectedRatio > 0f && abs(actualRatio - expectedRatio) / expectedRatio > 0.35f) {
                            aspectMismatchPanels += panel.panelIndex + 1
                        }
                    }
                }
                val activeComposite = panel.compositeLayout?.takeIf {
                    it != com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE
                }
                if (activeComposite != null) {
                    val secPath = panel.secondaryImagePath.trim()
                    if (secPath.isEmpty()) {
                        missingSecondaryPanels += panel.panelIndex + 1
                    } else {
                        val secFile = File(secPath)
                        if (!secFile.isFile || !ComicExporter.isDecodableImage(secFile)) {
                            invalidSecondaryPanels += panel.panelIndex + 1
                        } else {
                            val secDims = probeImageDimensions(secFile)
                            if (secDims != null) {
                                val (sw, sh) = secDims
                                val secRatio = sw.toFloat() / sh.toFloat()
                                val targetRatio = when (activeComposite) {
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.INSET_BOTTOM_RIGHT,
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.INSET_BOTTOM_LEFT ->
                                        (panel.aspect.aspectRatio * (0.36f / 0.30f))
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.SPLIT_VERTICAL_LR ->
                                        panel.aspect.aspectRatio * 0.5f
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.DIAGONAL_SPLIT_LR ->
                                        panel.aspect.aspectRatio
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE -> panel.aspect.aspectRatio
                                }
                                if (targetRatio > 0f && abs(secRatio - targetRatio) / targetRatio > 0.50f) {
                                    secondaryAspectMismatchPanels += panel.panelIndex + 1
                                }
                            }
                        }
                    }
                }
                val activeBubbles = panel.bubbles.filter { it.text.isNotBlank() }
                if (activeBubbles.isNotEmpty()) {
                    val inPanelBubbles = activeBubbles.filter { it.placementZone == ComicBubblePlacementZone.IN_PANEL }
                    val hasOverflow = inPanelBubbles.any { b ->
                        val len = b.text.trim().length
                        val scale = b.fontScale.coerceIn(0.6f, 2.0f)
                        val halfW = ((0.08f + len.coerceAtMost(40) * 0.009f) * scale).coerceAtMost(0.45f)
                        val halfH = ((0.06f + (len / 12) * 0.035f) * scale).coerceAtMost(0.35f)
                        b.normalizedX < 0.03f || b.normalizedX > 0.97f ||
                            b.normalizedY < 0.03f || b.normalizedY > 0.97f ||
                            b.normalizedX - halfW < -0.05f || b.normalizedX + halfW > 1.05f ||
                            b.normalizedY - halfH < -0.05f || b.normalizedY + halfH > 1.05f
                    }
                    if (hasOverflow) bubbleOverflowPanels += panel.panelIndex + 1
                    var hasCollision = false
                    val collisionGroups = activeBubbles.groupBy { it.placementZone to it.targetSubPanel }
                    outer@ for (group in collisionGroups.values) {
                        for (i in group.indices) {
                            for (j in i + 1 until group.size) {
                                val a = group[i]
                                val b = group[j]
                                if (abs(a.normalizedX - b.normalizedX) < 0.14f &&
                                    abs(a.normalizedY - b.normalizedY) < 0.10f) {
                                    hasCollision = true
                                    break@outer
                                }
                            }
                        }
                    }
                    if (hasCollision) bubbleCollisionPanels += panel.panelIndex + 1
                }
            }
            if (lowResPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "LOW_PANEL_RESOLUTION",
                    "第 ${ch.chapterNumber} 话有 ${lowResPanels.size} 格分辨率偏低（如第 ${lowResPanels.take(3).joinToString("、")} 格），放大或高清导出可能模糊"
                )
            }
            if (upscaledPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "PANEL_UPSCALED_FOR_EXPORT",
                    "第 ${ch.chapterNumber} 话有 ${upscaledPanels.size} 格原图宽度显著低于导出宽度 ${exportWidthPx}px（如第 ${upscaledPanels.take(3).joinToString("、")} 格），放大导出可能模糊"
                )
            }
            if (aspectMismatchPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "PANEL_ASPECT_MISMATCH",
                    "第 ${ch.chapterNumber} 话有 ${aspectMismatchPanels.size} 格成图画幅与分格比例偏差较大（如第 ${aspectMismatchPanels.take(3).joinToString("、")} 格），排版裁切可能损失主体"
                )
            }
            if (bubbleOverflowPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "BUBBLE_OVERFLOW",
                    "第 ${ch.chapterNumber} 话有 ${bubbleOverflowPanels.size} 格对白气泡靠近边缘或字数过多可能溢出（如第 ${bubbleOverflowPanels.take(3).joinToString("、")} 格）"
                )
            }
            if (bubbleCollisionPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "BUBBLE_COLLISION",
                    "第 ${ch.chapterNumber} 话有 ${bubbleCollisionPanels.size} 格存在多个气泡位置过近可能重叠（如第 ${bubbleCollisionPanels.take(3).joinToString("、")} 格）"
                )
            }
            if (invalidSecondaryPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "INVALID_SECONDARY_IMAGE",
                    "第 ${ch.chapterNumber} 话有 ${invalidSecondaryPanels.size} 格复合副格图缺失或无法解码（如第 ${invalidSecondaryPanels.take(3).joinToString("、")} 格）"
                )
            }
            if (missingSecondaryPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "MISSING_SECONDARY_IMAGE",
                    "第 ${ch.chapterNumber} 话有 ${missingSecondaryPanels.size} 格复合分镜尚未绑定副格图（如第 ${missingSecondaryPanels.take(3).joinToString("、")} 格），导出时将绘制占位框"
                )
            }
            if (secondaryAspectMismatchPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "SECONDARY_ASPECT_MISMATCH",
                    "第 ${ch.chapterNumber} 话有 ${secondaryAspectMismatchPanels.size} 格复合副格图宽高比与插格/分屏槽位偏差较大（如第 ${secondaryAspectMismatchPanels.take(3).joinToString("、")} 格），CenterCrop 裁切可能损失细节"
                )
            }
            ch.fidelityReport?.let { fid ->
                if (fid.missingSnippets.isNotEmpty() || fid.issues.isNotEmpty()) {
                    findings += ComicPreflightFinding(
                        ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                        "UNREPAIRED_DIALOGUE",
                        "第 ${ch.chapterNumber} 话尚有 ${maxOf(fid.missingSnippets.size, fid.issues.size)} 条原著对白未修复"
                    )
                }
            }
            checkPanelConsistencyAndTone(ch, checkDuplicates, findings)
        }
        val cover = customCoverPath.trim()
        if (cover.isNotEmpty() && !ComicExporter.isDecodableImage(File(cover))) {
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = ComicPreflightSeverity.ERROR,
                code = "INVALID_CUSTOM_COVER",
                message = "独立封面不可用或已损坏，请重新选择"
            )
        }
        return findings
    }

    /**
     * 出版级分格一致性增强预检（全部为非阻断 WARNING）：
     * 1. `panelIndex` 断号/跳号与重复编号；
     * 2. 相邻 READY 成格分辨率突变（双模型 sunburst / flash 混排清晰度跳变）；
     * 3. 非相邻重复成图（相同路径或内容 SHA-256 相同，避开紧邻回指）；
     * 4. 同场相邻分格色调/肤色均值突变粗筛（≤128px 缩略采样 + 异常兜底）。
     */
    private fun checkPanelConsistencyAndTone(
        ch: ComicChapter,
        checkDuplicates: Boolean,
        findings: MutableList<ComicPreflightFinding>
    ) {
        val sorted = ch.panels.sortedBy { it.panelIndex }
        if (sorted.isEmpty()) return

        // 1. panelIndex gaps and duplicates
        val indices = sorted.map { it.panelIndex }
        val counts = indices.groupingBy { it }.eachCount()
        val duplicated = counts.filterValues { it > 1 }.keys.sorted()
        if (duplicated.isNotEmpty()) {
            findings += ComicPreflightFinding(
                ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                "DUPLICATE_PANEL_INDEX",
                "第 ${ch.chapterNumber} 话存在重复的分格编号 panelIndex=${duplicated.joinToString("、")}（共 ${duplicated.size} 组），导出排序或分页可能出现错乱，请检查分格顺序"
            )
        }
        val distinctSorted = indices.distinct().sorted()
        val expectedStart = distinctSorted.first()
        val expectedEnd = distinctSorted.last()
        val missing = if (expectedEnd - expectedStart < 100_000) {
            val present = distinctSorted.toHashSet()
            (expectedStart..expectedEnd).filterNot { it in present }
        } else emptyList()
        val nonZeroStartGap = expectedStart > 1
        if (missing.isNotEmpty() || nonZeroStartGap) {
            val missingText = when {
                nonZeroStartGap && missing.isEmpty() -> "起始编号从 $expectedStart 开始（非 0/1）"
                nonZeroStartGap -> "起始编号从 $expectedStart 开始，且缺少 ${missing.take(8).joinToString("、")}"
                else -> "缺少编号 ${missing.take(8).joinToString("、")}${if (missing.size > 8) " 等" else ""}"
            }
            findings += ComicPreflightFinding(
                ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                "PANEL_INDEX_GAP",
                "第 ${ch.chapterNumber} 话分格编号 panelIndex 不连续：$missingText（共 ${sorted.size} 格，编号范围 $expectedStart..$expectedEnd），请确认是否有分格被误删或调换了顺序"
            )
        }

        // Cache image dimensions per path for O(N) lookups across resolution/tone checks.
        val dimsCache = HashMap<String, Pair<Int, Int>?>()
        fun dimsOf(path: String): Pair<Int, Int>? = dimsCache.getOrPut(path) {
            val f = File(path)
            if (!f.isFile) null else probeImageDimensions(f)
        }

        val readyPanels = sorted.filter { it.status == ComicPanelStatus.READY && it.imagePath.isNotBlank() }

        // 2. Adjacent resolution jump (dual-model sunburst vs flash mixing).
        val resolutionJumpPairs = mutableListOf<Pair<ComicPanel, String>>()
        for (i in 0 until readyPanels.size - 1) {
            val a = readyPanels[i]
            val b = readyPanels[i + 1]
            val da = dimsOf(a.imagePath)
            val db = dimsOf(b.imagePath)
            if (da == null || db == null) continue
            val wDiffRatio = abs(da.first - db.first).toDouble() / minOf(da.first, db.first).coerceAtLeast(1)
            val areaA = da.first.toDouble() * da.second
            val areaB = db.first.toDouble() * db.second
            val areaRatio = maxOf(areaA, areaB) / minOf(areaA, areaB).coerceAtLeast(1.0)
            if (areaRatio > 2.5 || wDiffRatio > 0.40) {
                resolutionJumpPairs += a to "${da.first}x${da.second}"
                resolutionJumpPairs += b to "${db.first}x${db.second}"
            }
        }
        if (resolutionJumpPairs.isNotEmpty()) {
            val sample = resolutionJumpPairs.distinctBy { it.first.id }.take(4)
                .joinToString("、") { "panelIndex ${it.first.panelIndex}(${it.second})" }
            findings += ComicPreflightFinding(
                ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                "PANEL_RESOLUTION_JUMP",
                "第 ${ch.chapterNumber} 话相邻分格像素分辨率跳变较大（$sample 等 ${resolutionJumpPairs.distinctBy { it.first.id }.size} 格），疑似 sunburst 高清格与 flash 标准格双模型混排导致清晰度或条漫宽度不一致，建议统一模型或重绘低清格"
            )
        }

        // 3. Non-adjacent duplicate images (path equality + size-prefiltered SHA-256 cache).
        if (checkDuplicates) {
            val byPath = readyPanels.filter { it.imagePath.isNotBlank() }
                .groupBy { runCatching { File(it.imagePath).canonicalPath }.getOrDefault(it.imagePath) }
            val nonAdjPairs = linkedSetOf<String>()
            val reportedIndices = sortedSetOf<Int>()
            // Identical paths first (cheap, no hashing).
            byPath.values.filter { it.size > 1 }.forEach { group ->
                reportNonAdjacentGroup(group) { a, b ->
                    if (nonAdjPairs.add("${minOf(a.panelIndex, b.panelIndex)}:${maxOf(a.panelIndex, b.panelIndex)}")) {
                        reportedIndices += a.panelIndex
                        reportedIndices += b.panelIndex
                    }
                    nonAdjPairs.size < 32
                }
            }
            // Same file length candidates -> SHA-256 hash cache (avoids O(N^2) large-file reads).
            val sizeBuckets = readyPanels.mapNotNull { p ->
                val f = File(p.imagePath)
                if (f.isFile && f.length() > 0L) Triple(p, f, f.length()) else null
            }.groupBy { it.third }.filterValues { it.size > 1 }
            val hashCache = HashMap<String, String?>()
            fun cachedDigest(path: String): String? = hashCache.getOrPut(path) { sha256Hex(File(path)) }
            for (bucket in sizeBuckets.values) {
                val byHash = HashMap<String, MutableList<ComicPanel>>()
                for (entry in bucket) {
                    val digest = cachedDigest(entry.second.absolutePath) ?: continue
                    byHash.getOrPut(digest) { mutableListOf() } += entry.first
                }
                for ((hash, panelsInGroup) in byHash) {
                    if (hash.isBlank() || panelsInGroup.size < 2) continue
                    reportNonAdjacentGroup(panelsInGroup) { a, b ->
                        if (nonAdjPairs.add("${minOf(a.panelIndex, b.panelIndex)}:${maxOf(a.panelIndex, b.panelIndex)}")) {
                            reportedIndices += a.panelIndex
                            reportedIndices += b.panelIndex
                        }
                        nonAdjPairs.size < 32
                    }
                }
            }
            if (reportedIndices.isNotEmpty()) {
                val preview = reportedIndices.take(8).joinToString("、")
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "NON_ADJACENT_DUPLICATE_IMAGE",
                    "第 ${ch.chapterNumber} 话有 ${reportedIndices.size} 格非相邻分格（panelIndex $preview${if (reportedIndices.size > 8) " 等" else ""}）使用了完全相同的成图，可能误复用了其他格的图片，请核对分镜画面"
                )
            }
        }

        // 4. Same-scene tone / skin saturation shift coarse screen (<=128px thumbnail, exception-safe).
        val toneShiftPairs = mutableListOf<String>()
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (a.status != ComicPanelStatus.READY || b.status != ComicPanelStatus.READY) continue
            if (!ComicToneHarmonizer.canHarmonizePair(a, b)) continue
            val delta = runCatching {
                val sa = thumbnailToneStats(File(a.imagePath))
                val sb = thumbnailToneStats(File(b.imagePath))
                if (sa == null || sb == null) null else {
                    val meanDelta = (abs(sa.meanR - sb.meanR) + abs(sa.meanG - sb.meanG) + abs(sa.meanB - sb.meanB)) / 3f
                    val satA = saturationOf(sa)
                    val satB = saturationOf(sb)
                    Pair(meanDelta, abs(satA - satB))
                }
            }.getOrNull() ?: continue
            if (delta.first >= 36f || (delta.first >= 24f && delta.second >= 0.20f)) {
                toneShiftPairs += "${a.panelIndex}/${b.panelIndex}(Δ${delta.first.toInt()})"
            }
        }
        if (toneShiftPairs.isNotEmpty()) {
            findings += ComicPreflightFinding(
                ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                "PANEL_TONE_SHIFT",
                "第 ${ch.chapterNumber} 话同场景相邻分格存在色调/肤色冷暖或饱和度突变（如 panelIndex ${toneShiftPairs.take(4).joinToString("、")} 格），建议开启色调统一或复核跨模型偏色"
            )
        }
    }

    private inline fun reportNonAdjacentGroup(
        group: List<ComicPanel>,
        onPair: (ComicPanel, ComicPanel) -> Boolean
    ) {
        outer@ for (i in group.indices) {
            for (j in i + 1 until group.size) {
                val a = group[i]
                val b = group[j]
                if (abs(a.panelIndex - b.panelIndex) <= 1) continue
                if (!onPair(a, b)) break@outer
            }
        }
    }

    private fun saturationOf(stats: ComicToneHarmonizer.ChannelStats): Float {
        val maxC = maxOf(stats.meanR, maxOf(stats.meanG, stats.meanB))
        val minC = minOf(stats.meanR, minOf(stats.meanG, stats.meanB))
        return if (maxC <= 1f) 0f else ((maxC - minC) / maxC).coerceIn(0f, 1f)
    }

    private fun thumbnailToneStats(file: File): ComicToneHarmonizer.ChannelStats? = runCatching {
        if (!file.isFile || file.length() <= 0L) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val bw = bounds.outWidth
        val bh = bounds.outHeight
        if (bw <= 0 || bh <= 0 || bw > 131072 || bh > 131072) return@runCatching null
        var sample = 1
        while (maxOf(bw, bh) / sample > 128) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return@runCatching null
        try {
            val scale = minOf(1f, 128f / maxOf(bmp.width, bmp.height).toFloat())
            val targetW = (bmp.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = if (targetW != bmp.width || targetH != bmp.height) {
                runCatching { Bitmap.createScaledBitmap(bmp, targetW, targetH, true) }.getOrNull() ?: bmp
            } else bmp
            try {
                val pixels = IntArray(scaled.width * scaled.height)
                scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
                ComicToneHarmonizer.computeStats(pixels)
            } finally {
                if (scaled !== bmp) scaled.recycle()
            }
        } finally {
            bmp.recycle()
        }
    }.getOrNull()

    private fun sha256Hex(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }.getOrNull()

    private fun sha1Hex(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-1")
        FileInputStream(file).use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun probeImageDimensions(file: File): Pair<Int, Int>? {
        val androidDims = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
        }.getOrNull()
        if (androidDims != null) return androidDims
        return runCatching {
            val imageIo = Class.forName("javax.imageio.ImageIO")
            val read = imageIo.getMethod("read", File::class.java)
            val img = read.invoke(null, file) ?: return@runCatching null
            val w = (img.javaClass.getMethod("getWidth").invoke(img) as? Number)?.toInt() ?: 0
            val h = (img.javaClass.getMethod("getHeight").invoke(img) as? Number)?.toInt() ?: 0
            if (w > 0 && h > 0) w to h else null
        }.getOrNull()
    }
}
