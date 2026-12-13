package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * 对话流中「漫画产物内联预览卡片」的数据模型。
 */
data class ComicChatCardModel(
    val chapterId: String,
    val chapterNumber: Int,
    val title: String,
    val formatLabel: String,
    val artStyleLabel: String,
    val panelCount: Int,
    val readyPanelCount: Int,
    val previewImagePaths: List<String> = emptyList(),
    val exportedPdfPath: String = "",
    val exportedCbzPath: String = ""
)

private val COMIC_TOOL_NAMES: Set<String> = setOf(
    "adapt_comic_chapter",
    "render_comic_panels",
    "edit_comic_panel_bubbles",
    "regenerate_comic_panel",
    "export_comic_chapter"
)

private val SUPPORTED_IMAGE_EXTENSIONS: Set<String> = setOf(
    "png",
    "jpg",
    "jpeg",
    "webp"
)

private const val MAX_PREVIEW_IMAGES = 4

private val lenientComicCardJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * 从漫画相关工具调用的 JSON 负载与产物路径列表中宽容解析 [ComicChatCardModel]。
 *
 * - 仅识别 5 个漫画工具名，非漫画工具直接返回 `null`。
 * - 非法 JSON 或无法解析为 JSON 对象时优雅返回 `null`。
 * - 合并 JSON 内图片路径与 `artifactPaths` 中的图片文件（`.png`/`.jpg`/`.jpeg`/`.webp`），去重后取前 4 张。
 * - 若 JSON 未显式给出 `exported_pdf_path` / `exported_cbz_path`，则从 `artifactPaths` 中自动补全。
 */
fun parseComicCardSummaryFromToolPayload(
    toolName: String,
    payloadJson: String,
    artifactPaths: List<String> = emptyList()
): ComicChatCardModel? {
    val normalizedToolName = toolName.trim().lowercase()
    if (normalizedToolName !in COMIC_TOOL_NAMES) {
        return null
    }
    if (payloadJson.isBlank()) {
        return null
    }

    val rootObj = runCatching {
        lenientComicCardJson.parseToJsonElement(payloadJson)
    }.getOrNull() as? JsonObject ?: return null

    val nestedObj = rootObj.firstNestedObject("chapter", "data", "result")
    val lookupChain = listOfNotNull(rootObj, nestedObj)

    val chapterId = lookupChain.firstNonBlankString("chapter_id", "chapterId", "id")
    val chapterNumber = lookupChain.firstInt("chapter_number", "chapterNumber", "chapter_no") ?: 0
    val rawTitle = lookupChain.firstNonBlankString("title", "chapter_title", "chapterTitle", "name")
    val rawFormat = lookupChain.firstNonBlankString("format", "format_label", "formatLabel")
    val rawArtStyle = lookupChain.firstNonBlankString(
        "art_style",
        "artStyle",
        "art_style_label",
        "artStyleLabel",
        "style"
    )

    val panelsArray = lookupChain.firstArray("panels")
    val parsedPanelCount = lookupChain.firstInt(
        "panel_count",
        "panelCount",
        "total_panels",
        "totalPanels"
    ) ?: panelsArray?.size ?: 0
    val panelCount = parsedPanelCount.coerceAtLeast(0)

    val parsedReadyCount = lookupChain.firstInt(
        "ready_panel_count",
        "readyPanelCount",
        "rendered_panel_count",
        "renderedPanelCount",
        "completed_panels",
        "completedPanels"
    ) ?: panelsArray?.countReadyPanels() ?: 0
    val readyPanelCount = parsedReadyCount.coerceAtLeast(0)

    val jsonImageCandidates = buildList {
        addAll(
            lookupChain.collectStringList(
                "preview_image_paths",
                "previewImagePaths",
                "preview_artifact_paths",
                "previewArtifactPaths",
                "image_paths",
                "imagePaths",
                "rendered_image_paths",
                "renderedImagePaths",
                "exported_strip_paths",
                "exportedStripPaths",
                "exported_page_paths",
                "exportedPagePaths"
            )
        )
        val singleImage = lookupChain.firstNonBlankString(
            "image_path",
            "imagePath",
            "panel_image_path",
            "panelImagePath"
        )
        if (singleImage.isNotBlank()) {
            add(singleImage)
        }
        panelsArray?.forEach { element ->
            val panelObj = element as? JsonObject ?: return@forEach
            val path = listOf(panelObj).firstNonBlankString("image_path", "imagePath")
            if (path.isNotBlank()) {
                add(path)
            }
        }
    }

    val cleanedArtifactPaths = artifactPaths
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    val previewImagePaths = (jsonImageCandidates + cleanedArtifactPaths)
        .map { it.trim() }
        .filter { it.isSupportedComicImagePath() }
        .distinct()
        .take(MAX_PREVIEW_IMAGES)

    val exportedPdfPath = lookupChain
        .firstNonBlankString("exported_pdf_path", "exportedPdfPath", "pdf_path", "pdfPath")
        .ifBlank {
            cleanedArtifactPaths.firstOrNull { it.hasFileExtension("pdf") }.orEmpty()
        }

    val exportedCbzPath = lookupChain
        .firstNonBlankString("exported_cbz_path", "exportedCbzPath", "cbz_path", "cbzPath")
        .ifBlank {
            cleanedArtifactPaths.firstOrNull { it.hasFileExtension("cbz") }.orEmpty()
        }

    val hasAnyMeaningfulField = chapterId.isNotBlank() ||
        rawTitle.isNotBlank() ||
        chapterNumber > 0 ||
        panelCount > 0 ||
        readyPanelCount > 0 ||
        previewImagePaths.isNotEmpty() ||
        exportedPdfPath.isNotBlank() ||
        exportedCbzPath.isNotBlank()

    if (!hasAnyMeaningfulField) {
        return null
    }

    val resolvedTitle = when {
        rawTitle.isNotBlank() -> rawTitle
        chapterNumber > 0 -> "第${chapterNumber}话"
        else -> "未命名漫画"
    }

    return ComicChatCardModel(
        chapterId = chapterId,
        chapterNumber = chapterNumber,
        title = resolvedTitle,
        formatLabel = normalizeFormatLabel(rawFormat),
        artStyleLabel = normalizeArtStyleLabel(rawArtStyle),
        panelCount = panelCount,
        readyPanelCount = readyPanelCount,
        previewImagePaths = previewImagePaths,
        exportedPdfPath = exportedPdfPath,
        exportedCbzPath = exportedCbzPath
    )
}

/**
 * 暖纸书卷风格的对话流「漫画产物内联预览卡片」。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComicChatResultCard(
    model: ComicChatCardModel,
    onOpenReader: (chapterId: String) -> Unit,
    onExportPdf: ((chapterId: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val cardShape = RoundedCornerShape(16.dp)
    val displayTitle = remember(model.chapterNumber, model.title) {
        val baseTitle = model.title.ifBlank { "未命名漫画" }
        if (model.chapterNumber > 0 && !baseTitle.startsWith("第${model.chapterNumber}话")) {
            "第${model.chapterNumber}话 · $baseTitle"
        } else {
            baseTitle
        }
    }
    val previews = remember(model.previewImagePaths) {
        model.previewImagePaths
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_PREVIEW_IMAGES)
    }
    val isAllReady = model.panelCount > 0 && model.readyPanelCount >= model.panelCount
    val canOpenReader = model.chapterId.isNotBlank()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, cardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 顶部：漫画标题 + 形态/画风暖沙胶囊 + 就绪进度
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = displayTitle,
                color = HuangguoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (model.formatLabel.isNotBlank()) {
                    ComicMetaCapsule(
                        text = model.formatLabel,
                        backgroundColor = HuangguoColors.SandContainer,
                        contentColor = HuangguoColors.TextSecondary
                    )
                }
                if (model.artStyleLabel.isNotBlank()) {
                    ComicMetaCapsule(
                        text = model.artStyleLabel,
                        backgroundColor = HuangguoColors.AccentSoftBg,
                        contentColor = HuangguoColors.MangoGold
                    )
                }
                if (model.panelCount > 0) {
                    ComicMetaCapsule(
                        text = "${model.readyPanelCount}/${model.panelCount} 格就绪",
                        backgroundColor = if (isAllReady) {
                            HuangguoColors.SuccessSoftBg
                        } else {
                            HuangguoColors.InsetSurface
                        },
                        contentColor = if (isAllReady) {
                            HuangguoColors.EmeraldDone
                        } else {
                            HuangguoColors.TextMuted
                        },
                        showCheckIcon = isAllReady
                    )
                }
                if (model.exportedPdfPath.isNotBlank()) {
                    ComicMetaCapsule(
                        text = "PDF 已生成",
                        backgroundColor = HuangguoColors.SuccessSoftBg,
                        contentColor = HuangguoColors.EmeraldDone,
                        showCheckIcon = true
                    )
                }
                if (model.exportedCbzPath.isNotBlank()) {
                    ComicMetaCapsule(
                        text = "CBZ 已生成",
                        backgroundColor = HuangguoColors.SuccessSoftBg,
                        contentColor = HuangguoColors.EmeraldDone,
                        showCheckIcon = true
                    )
                }
            }
        }

        // 中间：最多 4 张横向圆角缩略图
        if (previews.isNotEmpty()) {
            val thumbShape = RoundedCornerShape(10.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                previews.forEachIndexed { index, path ->
                    val imageModel = remember(path) { resolveChatCardImageModel(path) }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(0.75f)
                            .clip(thumbShape)
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, thumbShape)
                            .clickable(enabled = canOpenReader) {
                                onOpenReader(model.chapterId)
                            }
                    ) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(imageModel)
                                .crossfade(true)
                                .build(),
                            contentDescription = "漫画预览图 ${index + 1}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                // 当不足 4 张且超过 1 张时保持均衡视觉比例，单张或 2-3 张均自然铺展
            }
        }

        // 底部：陶土棕主按钮「打开漫画阅读器」+ 可选次按钮「导出 PDF」
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { onOpenReader(model.chapterId) },
                enabled = canOpenReader,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White,
                    disabledContainerColor = HuangguoColors.SandContainer,
                    disabledContentColor = HuangguoColors.TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "打开漫画阅读器",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }

            if (onExportPdf != null) {
                OutlinedButton(
                    onClick = { onExportPdf(model.chapterId) },
                    enabled = canOpenReader,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = HuangguoColors.SurfaceCard,
                        contentColor = HuangguoColors.TextPrimary,
                        disabledContentColor = HuangguoColors.TextMuted
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = "导出 PDF",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun ComicMetaCapsule(
    text: String,
    backgroundColor: Color,
    contentColor: Color,
    showCheckIcon: Boolean = false
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(backgroundColor)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        if (showCheckIcon) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(11.dp)
            )
        }
        Text(
            text = text,
            color = contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun resolveChatCardImageModel(path: String): Any {
    val trimmed = path.trim()
    return if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true) ||
        trimmed.startsWith("file://", ignoreCase = true)
    ) {
        trimmed
    } else {
        File(trimmed)
    }
}

private fun normalizeFormatLabel(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val upper = trimmed.uppercase()
    ComicFormat.entries.firstOrNull { it.name == upper || it.label == trimmed }?.let {
        return it.label
    }
    return when (upper) {
        "WEBTOON", "STRIP", "条漫" -> ComicFormat.WEBTOON_STRIP.label
        "MANGA", "PAGE", "页漫" -> ComicFormat.MANGA_PAGE.label
        else -> trimmed
    }
}

private fun normalizeArtStyleLabel(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val upper = trimmed.uppercase()
    ComicArtStyle.entries.firstOrNull { it.name == upper || it.label == trimmed }?.let {
        return it.label
    }
    return trimmed
}

private fun JsonObject.firstNestedObject(vararg keys: String): JsonObject? {
    for (key in keys) {
        val obj = this[key] as? JsonObject
        if (obj != null) return obj
    }
    return null
}

private fun List<JsonObject>.firstNonBlankString(vararg keys: String): String {
    for (obj in this) {
        for (key in keys) {
            val value = obj[key].asCleanString()
            if (value.isNotBlank()) return value
        }
    }
    return ""
}

private fun List<JsonObject>.firstInt(vararg keys: String): Int? {
    for (obj in this) {
        for (key in keys) {
            val element = obj[key]
            val parsed = element.asCleanInt()
            if (parsed != null) return parsed
        }
    }
    return null
}

private fun List<JsonObject>.firstArray(vararg keys: String): JsonArray? {
    for (obj in this) {
        for (key in keys) {
            val array = obj[key] as? JsonArray
            if (array != null) return array
        }
    }
    return null
}

private fun List<JsonObject>.collectStringList(vararg keys: String): List<String> {
    val result = mutableListOf<String>()
    for (obj in this) {
        for (key in keys) {
            when (val elem = obj[key]) {
                is JsonArray -> {
                    elem.forEach { item ->
                        val str = item.asCleanString()
                        if (str.isNotBlank()) result += str
                    }
                }

                is JsonPrimitive -> {
                    val str = elem.asCleanString()
                    if (str.isNotBlank()) result += str
                }

                else -> Unit
            }
        }
    }
    return result
}

private fun JsonArray.countReadyPanels(): Int {
    return count { item ->
        val obj = item as? JsonObject ?: return@count false
        val status = listOf(obj).firstNonBlankString("status").uppercase()
        val imagePath = listOf(obj).firstNonBlankString("image_path", "imagePath")
        status == "READY" || imagePath.isSupportedComicImagePath()
    }
}

private fun JsonElement?.asCleanString(): String {
    if (this == null || this is JsonNull) return ""
    val primitive = this as? JsonPrimitive ?: return ""
    return primitive.content.trim()
}

private fun JsonElement?.asCleanInt(): Int? {
    if (this == null || this is JsonNull) return null
    val primitive = this as? JsonPrimitive ?: return null
    return primitive.intOrNull ?: primitive.content.trim().toIntOrNull()
}

private fun String.extractNormalizedExtension(): String {
    val cleaned = trim()
        .substringBefore('?')
        .substringBefore('#')
    val lastSegment = cleaned.substringAfterLast('/').substringAfterLast('\\')
    val dotIndex = lastSegment.lastIndexOf('.')
    if (dotIndex <= 0 || dotIndex >= lastSegment.lastIndex) return ""
    return lastSegment.substring(dotIndex + 1).lowercase()
}

private fun String.isSupportedComicImagePath(): Boolean {
    if (isBlank()) return false
    return extractNormalizedExtension() in SUPPORTED_IMAGE_EXTENSIONS
}

private fun String.hasFileExtension(expectedExt: String): Boolean {
    if (isBlank()) return false
    return extractNormalizedExtension() == expectedExt.lowercase()
}
