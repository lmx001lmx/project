package com.huangguo.drama.ui.comic

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import com.huangguo.drama.comic.ComicCaptionStyle
import com.huangguo.drama.comic.ComicBubblePlacementZone
import com.huangguo.drama.comic.ComicBubbleSubPanel
import com.huangguo.drama.comic.ComicPageRenderStyle
import com.huangguo.drama.comic.ComicToneMode
import com.huangguo.drama.comic.ComicTonePostProcess
import com.huangguo.drama.comic.ComicTypographyConfig
import com.huangguo.drama.comic.withComicCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.huangguo.drama.runCatchingCancellable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicPageRenderer
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.comic.ComicCaption
import com.huangguo.drama.comic.ComicPanelEffects
import com.huangguo.drama.comic.ComicSfxFont
import com.huangguo.drama.comic.ComicSfxStyle
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.comic.ComicLayoutEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private data class BubbleTailPreset(
    val label: String,
    val x: Float?,
    val y: Float?
)

private val BUBBLE_TAIL_PRESETS = listOf(
    BubbleTailPreset("无尾针", null, null),
    BubbleTailPreset("左下", 0.20f, 0.85f),
    BubbleTailPreset("中下", 0.50f, 0.88f),
    BubbleTailPreset("右下", 0.80f, 0.85f),
    BubbleTailPreset("左中", 0.12f, 0.50f),
    BubbleTailPreset("右中", 0.88f, 0.50f)
)

private fun matchesTailPreset(bubble: ComicSpeechBubble, preset: BubbleTailPreset): Boolean {
    if (preset.x == null || preset.y == null) {
        return bubble.tailTowardX == null || bubble.tailTowardY == null
    }
    val bx = bubble.tailTowardX ?: return false
    val by = bubble.tailTowardY ?: return false
    return abs(bx - preset.x) <= 0.08f && abs(by - preset.y) <= 0.08f
}
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BubbleEditorCard(
    index: Int,
    bubble: ComicSpeechBubble,
    anchors: List<ComicBubbleAnchor>,
    isSelected: Boolean = false,
    onSelect: () -> Unit = {},
    onUpdate: (ComicSpeechBubble) -> Unit,
    onDelete: () -> Unit,
    onApplyStyleToChapter: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = if (isSelected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onSelect)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "气泡 ${index + 1}",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = "删除气泡",
                    tint = HuangguoColors.CrimsonHot,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        OutlinedTextField(
            value = bubble.speaker,
            onValueChange = { onUpdate(bubble.copy(speaker = it)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("说话人（旁白/拟声可留空）") },
            shape = RoundedCornerShape(12.dp),
            colors = warmPaperFieldColors()
        )

        OutlinedTextField(
            value = bubble.text,
            onValueChange = { onUpdate(bubble.copy(text = it)) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
            label = { Text("对白文本") },
            shape = RoundedCornerShape(12.dp),
            colors = warmPaperFieldColors()
        )

        // 气泡类型胶囊
        Text(
            text = "气泡类型",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ComicBubbleType.entries.forEach { type ->
                val selected = bubble.type == type
                WarmSelectablePill(
                    label = type.label,
                    selected = selected,
                    onClick = { onUpdate(bubble.copy(type = type)) }
                )
            }
        }

        Text("透明底描边文字", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WarmSelectablePill("原样式", bubble.caption == null && bubble.captionStyle == null) {
                onUpdate(bubble.copy(caption = null, captionStyle = null))
            }
            ComicCaption.entries.forEach { caption ->
                WarmSelectablePill(caption.label, bubble.caption == caption) { onUpdate(bubble.copy(caption = caption)) }
            }
            WarmSelectablePill("自定义特效字", bubble.captionStyle != null) {
                onUpdate(
                    bubble.copy(
                        captionStyle = if (bubble.captionStyle == null) ComicCaptionStyle() else null
                    )
                )
            }
        }
        val captionStyle = bubble.captionStyle
        if (captionStyle != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("自定义描边 / 双重描边 / 发光 / 渐变（#RRGGBB，留空沿用预设）", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = captionStyle.fillHex,
                        onValueChange = { onUpdate(bubble.copy(captionStyle = captionStyle.copy(fillHex = it.trim()))) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("字色") },
                        colors = warmPaperFieldColors()
                    )
                    OutlinedTextField(
                        value = captionStyle.gradientEndHex,
                        onValueChange = { onUpdate(bubble.copy(captionStyle = captionStyle.copy(gradientEndHex = it.trim()))) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("渐变终色") },
                        colors = warmPaperFieldColors()
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = captionStyle.outlineHex,
                        onValueChange = { onUpdate(bubble.copy(captionStyle = captionStyle.copy(outlineHex = it.trim()))) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("主描边") },
                        colors = warmPaperFieldColors()
                    )
                    OutlinedTextField(
                        value = captionStyle.secondaryOutlineHex,
                        onValueChange = { onUpdate(bubble.copy(captionStyle = captionStyle.copy(secondaryOutlineHex = it.trim()))) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("外层描边") },
                        colors = warmPaperFieldColors()
                    )
                    OutlinedTextField(
                        value = captionStyle.glowColorHex,
                        onValueChange = { onUpdate(bubble.copy(captionStyle = captionStyle.copy(glowColorHex = it.trim()))) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("发光色") },
                        colors = warmPaperFieldColors()
                    )
                }
                val strokeScale = captionStyle.strokeScale.coerceIn(0.2f, 2.5f)
                Text("描边粗细：${(strokeScale * 100).roundToInt()}%", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                Slider(
                    value = strokeScale,
                    valueRange = 0.2f..2.5f,
                    onValueChange = { onUpdate(bubble.copy(captionStyle = captionStyle.copy(strokeScale = it))) },
                    colors = warmPaperSliderColors()
                )
                val glowScale = captionStyle.glowRadiusScale.coerceIn(0f, 1.5f)
                Text("发光半径：${(glowScale * 100).roundToInt()}%", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                Slider(
                    value = glowScale,
                    valueRange = 0f..1.5f,
                    onValueChange = { onUpdate(bubble.copy(captionStyle = captionStyle.copy(glowRadiusScale = it))) },
                    colors = warmPaperSliderColors()
                )
            }
        }
        if (bubble.type == ComicBubbleType.SFX && bubble.caption == null && bubble.captionStyle == null) {
            val lettering = bubble.sfxStyle ?: ComicSfxStyle()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ComicSfxFont.entries.forEach { font ->
                    WarmSelectablePill(font.label, lettering.font == font) {
                        onUpdate(bubble.copy(sfxStyle = lettering.copy(font = font)))
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                WarmSelectablePill("常规复位", lettering.jitterPx <= 0.1f && kotlin.math.abs(lettering.arcCurvature) < 0.04f && lettering.mistBlurAlpha >= 0.99f) {
                    onUpdate(bubble.copy(sfxStyle = lettering.copy(rotation = -11f, outlineScale = 1f, jitterPx = 0f, arcCurvature = 0f, mistBlurAlpha = 1f)))
                }
                WarmSelectablePill("手写颤抖", lettering.font == ComicSfxFont.HANDWRITTEN && lettering.jitterPx > 0.5f) {
                    onUpdate(bubble.copy(sfxStyle = lettering.copy(font = ComicSfxFont.HANDWRITTEN, jitterPx = 6f, arcCurvature = 0f, mistBlurAlpha = 1f)))
                }
                WarmSelectablePill("弧线拟声", kotlin.math.abs(lettering.arcCurvature) >= 0.1f) {
                    onUpdate(bubble.copy(sfxStyle = lettering.copy(arcCurvature = 0.45f, jitterPx = 0f)))
                }
                WarmSelectablePill("喘息水雾", lettering.font == ComicSfxFont.WHISPER_MIST && lettering.mistBlurAlpha < 0.95f) {
                    onUpdate(bubble.copy(sfxStyle = lettering.copy(font = ComicSfxFont.WHISPER_MIST, mistBlurAlpha = 0.72f, outlineScale = 0.75f)))
                }
            }
            Text("倾角 ${lettering.rotation.roundToInt()}°", fontSize = 12.sp)
            Slider(value = lettering.rotation, valueRange = -45f..45f,
                onValueChange = { onUpdate(bubble.copy(sfxStyle = lettering.copy(rotation = it))) },
                colors = warmPaperSliderColors())
            Text("描边 ${(lettering.outlineScale * 100).roundToInt()}%", fontSize = 12.sp)
            Slider(value = lettering.outlineScale, valueRange = 0.2f..2f,
                onValueChange = { onUpdate(bubble.copy(sfxStyle = lettering.copy(outlineScale = it))) },
                colors = warmPaperSliderColors())
            val safeJitter = lettering.jitterPx.coerceIn(0f, 18f)
            Text("手写颤抖 ${safeJitter.roundToInt()}px", fontSize = 12.sp)
            Slider(value = safeJitter, valueRange = 0f..18f,
                onValueChange = { onUpdate(bubble.copy(sfxStyle = lettering.copy(jitterPx = it))) },
                colors = warmPaperSliderColors())
            val safeArc = lettering.arcCurvature.coerceIn(-1f, 1f)
            Text("弧线弯曲 ${(safeArc * 100).roundToInt()}%", fontSize = 12.sp)
            Slider(value = safeArc, valueRange = -1f..1f,
                onValueChange = { onUpdate(bubble.copy(sfxStyle = lettering.copy(arcCurvature = it))) },
                colors = warmPaperSliderColors())
            val safeMist = lettering.mistBlurAlpha.coerceIn(0.25f, 1f)
            Text("水雾透明 ${(safeMist * 100).roundToInt()}%", fontSize = 12.sp)
            Slider(value = safeMist, valueRange = 0.25f..1f,
                onValueChange = { onUpdate(bubble.copy(sfxStyle = lettering.copy(mistBlurAlpha = it))) },
                colors = warmPaperSliderColors())
        }

        // 停靠方位胶囊（含 CUSTOM 自定义坐标）
        Text(
            text = "停靠方位",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            anchors.forEach { anchor ->
                val selected = bubble.anchor == anchor
                WarmSelectablePill(
                    label = anchor.label,
                    selected = selected,
                    onClick = {
                        if (anchor == ComicBubbleAnchor.CUSTOM) {
                            onUpdate(
                                bubble.copy(
                                    anchor = anchor,
                                    normalizedX = bubble.normalizedX.coerceIn(0.1f, 0.9f),
                                    normalizedY = bubble.normalizedY.coerceIn(0.1f, 0.9f)
                                )
                            )
                        } else {
                            onUpdate(
                                bubble.copy(
                                    anchor = anchor,
                                    normalizedX = anchor.defaultX,
                                    normalizedY = anchor.defaultY
                                )
                            )
                        }
                    }
                )
            }
        }

        // CUSTOM 坐标滑块（X / Y：0.1f..0.9f）
        if (bubble.anchor == ComicBubbleAnchor.CUSTOM) {
            val clampedX = bubble.normalizedX.coerceIn(0.1f, 0.9f)
            val clampedY = bubble.normalizedY.coerceIn(0.1f, 0.9f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "水平位置 X：${(clampedX * 100).roundToInt()}%",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = clampedX,
                    onValueChange = { onUpdate(bubble.copy(normalizedX = it.coerceIn(0.1f, 0.9f))) },
                    valueRange = 0.1f..0.9f,
                    colors = warmPaperSliderColors()
                )
                Text(
                    text = "垂直位置 Y：${(clampedY * 100).roundToInt()}%",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = clampedY,
                    onValueChange = { onUpdate(bubble.copy(normalizedY = it.coerceIn(0.1f, 0.9f))) },
                    valueRange = 0.1f..0.9f,
                    colors = warmPaperSliderColors()
                )
            }
        }

        // 字号缩放滑块（0.75f..1.5f）与文字排版方向
        val clampedFontScale = bubble.fontScale.coerceIn(0.75f, 1.5f)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = String.format(Locale.US, "字号缩放：%.2fx", clampedFontScale),
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (onApplyStyleToChapter != null) {
                    TextButton(
                        onClick = onApplyStyleToChapter,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("文字样式同步全话", fontSize = 11.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Slider(
                value = clampedFontScale,
                onValueChange = { onUpdate(bubble.copy(fontScale = it.coerceIn(0.75f, 1.5f))) },
                valueRange = 0.75f..1.5f,
                colors = warmPaperSliderColors()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                WarmSelectablePill(label = "横排文字", selected = bubble.verticalTextOverride == false,
                    onClick = { onUpdate(bubble.copy(verticalTextOverride = false)) })
                WarmSelectablePill(label = "日漫竖排", selected = bubble.verticalTextOverride == true,
                    onClick = { onUpdate(bubble.copy(verticalTextOverride = true)) })
                WarmSelectablePill(label = "随话设置", selected = bubble.verticalTextOverride == null,
                    onClick = { onUpdate(bubble.copy(verticalTextOverride = null)) })
            }
        }

        // 气泡落位区（格内 / 上留白带 / 下留白带 / 跨上边线 / 跨下边线）与副格归属
        Text(
            text = "气泡落位区域",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ComicBubblePlacementZone.entries.forEach { zone ->
                WarmSelectablePill(
                    label = zone.label,
                    selected = bubble.placementZone == zone,
                    onClick = {
                        val syncedAnchor = when (zone) {
                            ComicBubblePlacementZone.GUTTER_ABOVE -> ComicBubbleAnchor.GUTTER_TOP
                            ComicBubblePlacementZone.GUTTER_BELOW -> ComicBubbleAnchor.GUTTER_BOTTOM
                            else -> if (bubble.anchor == ComicBubbleAnchor.GUTTER_TOP || bubble.anchor == ComicBubbleAnchor.GUTTER_BOTTOM) {
                                ComicBubbleAnchor.TOP_LEFT
                            } else {
                                bubble.anchor
                            }
                        }
                        onUpdate(bubble.copy(placementZone = zone, anchor = syncedAnchor))
                    }
                )
            }
        }
        Text(
            text = "归属画格",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ComicBubbleSubPanel.entries.forEach { sub ->
                WarmSelectablePill(
                    label = sub.label,
                    selected = bubble.targetSubPanel == sub,
                    onClick = { onUpdate(bubble.copy(targetSubPanel = sub)) }
                )
            }
        }

        // 尾针方向预设胶囊（无尾针 / 左下 / 中下 / 右下 / 左中 / 右中）
        Text(
            text = "气泡尾针方向",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BUBBLE_TAIL_PRESETS.forEach { preset ->
                WarmSelectablePill(
                    label = preset.label,
                    selected = matchesTailPreset(bubble, preset),
                    onClick = {
                        onUpdate(
                            bubble.copy(
                                tailTowardX = preset.x,
                                tailTowardY = preset.y
                            )
                        )
                    }
                )
            }
        }
    }
}
@Composable
internal fun InteractiveBubbleCanvas(
    panel: ComicPanel,
    aspect: ComicPanelAspect,
    bubbles: List<ComicSpeechBubble>,
    selectedIndex: Int,
    dragTailMode: Boolean,
    artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
    verticalTextDefault: Boolean = false,
    liveRender: Boolean = false,
    fullPage: Boolean = false,
    chapterPostProcess: ComicTonePostProcess? = null,
    typography: ComicTypographyConfig? = null,
    onToggleDragTailMode: (Boolean) -> Unit,
    onSelectBubble: (Int) -> Unit,
    onUpdateBubble: (Int, ComicSpeechBubble) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val safeSelectedIdx = selectedIndex.coerceIn(0, (bubbles.size - 1).coerceAtLeast(0))
    val selectedBubble = bubbles.getOrNull(safeSelectedIdx)
    var showRenderedProof by remember(panel.id) { mutableStateOf(false) }
    var proofBitmap by remember(panel.id) { mutableStateOf<ImageBitmap?>(null) }
    val renderMutex = remember { Mutex() }
    val proofPanel = panel.copy(aspect = aspect, bubbles = bubbles.toList())
    val renderStyle = remember(typography) { ComicPageRenderStyle.fromTypography(typography) }

    LaunchedEffect(showRenderedProof, liveRender, fullPage, proofPanel, artStyle, verticalTextDefault, chapterPostProcess, renderStyle) {
        if (!showRenderedProof && !liveRender) {
            proofBitmap = null
            return@LaunchedEffect
        }
        delay(if (liveRender) 100L else 250L)
        proofBitmap = renderMutex.withLock {
            withContext(Dispatchers.Default) {
                withComicCancellation {
                    runCatchingCancellable {
                        ComicPageRenderer().renderPanelWithBubbles(
                            panel = proofPanel,
                            fullPage = fullPage,
                            targetWidth = 720,
                            monochrome = artStyle.isMonochrome,
                            artStyle = artStyle,
                            verticalText = verticalTextDefault,
                            style = renderStyle,
                            chapterPostProcess = chapterPostProcess
                        ).asImageBitmap()
                    }.getOrNull()
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = when {
                    showRenderedProof -> "真实成图合成样张（1:1 对齐导出）"
                    dragTailMode -> "点击/拖动设置尾针指向"
                    else -> "画板直接拖动调整气泡"
                },
                color = HuangguoColors.TextPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                WarmSelectablePill(
                    label = if (showRenderedProof) "交互编辑" else "真图样张",
                    selected = showRenderedProof,
                    onClick = { showRenderedProof = !showRenderedProof }
                )
                if (!showRenderedProof && selectedBubble != null) {
                    WarmSelectablePill(
                        label = "移气泡",
                        selected = !dragTailMode,
                        onClick = { onToggleDragTailMode(false) }
                    )
                    WarmSelectablePill(
                        label = "指尾针",
                        selected = dragTailMode,
                        onClick = { onToggleDragTailMode(true) }
                    )
                }
            }
        }

        if (bubbles.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(bubbles.indices.toList(), key = { bubbles[it].id }) { idx ->
                    WarmSelectablePill(
                        label = "气泡 ${idx + 1}",
                        selected = idx == safeSelectedIdx,
                        onClick = { onSelectBubble(idx) }
                    )
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (liveRender) 370.dp else 200.dp),
            contentAlignment = Alignment.Center
        ) {
            val ratio = aspect.aspectRatio.coerceIn(0.45f, 2.35f)
            val fittedW = minOf(maxWidth, maxHeight * ratio)
            val fittedH = fittedW / ratio

            BoxWithConstraints(
                modifier = Modifier
                    .width(fittedW)
                    .height(fittedH)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            ) {
                val canvasW = maxWidth
                val canvasH = maxHeight
                val wPx = with(density) { canvasW.toPx() }.coerceAtLeast(1f)
                val hPx = with(density) { canvasH.toPx() }.coerceAtLeast(1f)
                val latestBubbles by rememberUpdatedState(bubbles)
                val latestIdx by rememberUpdatedState(safeSelectedIdx)
                val latestTailMode by rememberUpdatedState(dragTailMode)

                val preview = proofBitmap
                val interactiveProof = liveRender && preview != null && !showRenderedProof
                if ((showRenderedProof || liveRender) && preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = "真实渲染样张",
                        contentScale = if (fullPage) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (panel.imagePath.isNotBlank()) {
                    ComicAsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(resolveComicImageModel(panel.imagePath))
                            .memoryCacheKey("${panel.id}_r${panel.revision}_${panel.imagePath}")
                            .crossfade(false)
                            .build(),
                        contentDescription = "分格画板预览",
                        contentScale = if (fullPage) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // 尾针交互层（处于“指尾针”模式时生效）
                if (!showRenderedProof && dragTailMode && selectedBubble != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(panel.id, selectedBubble.id, dragTailMode, wPx, hPx) {
                                detectTapGestures { offset ->
                                    val live = latestBubbles.getOrNull(latestIdx) ?: return@detectTapGestures
                                    onUpdateBubble(
                                        latestIdx,
                                        live.copy(
                                            tailTowardX = (offset.x / wPx).coerceIn(0.05f, 0.95f),
                                            tailTowardY = (offset.y / hPx).coerceIn(0.05f, 0.95f)
                                        )
                                    )
                                }
                            }
                            .pointerInput(panel.id, selectedBubble.id, dragTailMode, wPx, hPx, "drag_tail") {
                                detectDragGestures { change, _ ->
                                    change.consume()
                                    val live = latestBubbles.getOrNull(latestIdx) ?: return@detectDragGestures
                                    onUpdateBubble(
                                        latestIdx,
                                        live.copy(
                                            tailTowardX = (change.position.x / wPx).coerceIn(0.05f, 0.95f),
                                            tailTowardY = (change.position.y / hPx).coerceIn(0.05f, 0.95f)
                                        )
                                    )
                                }
                            }
                    )
                }

                // Match the native renderer's font limits and padding, then map hit boxes using the same Fit/Crop transform as Image.
                val resolvedRects = remember(proofPanel.bubbles, wPx, hPx, fullPage, interactiveProof, preview?.width, preview?.height) {
                    if (!interactiveProof) ComicLayoutEngine.resolveBubbleRects(proofPanel.bubbles, wPx, hPx)
                    else {
                        val pw = preview.width.toFloat().coerceAtLeast(1f)
                        val ph = preview.height.toFloat().coerceAtLeast(1f)
                        val scale = if (fullPage) minOf(wPx / pw, hPx / ph) else maxOf(wPx / pw, hPx / ph)
                        val dx = (wPx - pw * scale) / 2f
                        val dy = (hPx - ph * scale) / 2f
                        ComicLayoutEngine.resolveBubbleRects(proofPanel.bubbles, pw, ph).map {
                            ComicLayoutEngine.PanelRectF(
                                left = it.left * scale + dx,
                                top = it.top * scale + dy,
                                right = it.right * scale + dx,
                                bottom = it.bottom * scale + dy
                            )
                        }
                    }
                }
                val latestRects by rememberUpdatedState(resolvedRects)
                if (!showRenderedProof) bubbles.forEachIndexed { idx, bubble ->
                    val rect = resolvedRects.getOrNull(idx)
                    val isSelected = idx == safeSelectedIdx
                    val (xOff, yOff, boxW) = if (rect != null) {
                        Triple(
                            with(density) { rect.left.toDp() },
                            with(density) { rect.top.toDp() },
                            with(density) { rect.width.coerceAtLeast(36f).toDp() }
                        )
                    } else {
                        val bx = if (bubble.anchor == ComicBubbleAnchor.CUSTOM) bubble.normalizedX else bubble.anchor.defaultX
                        val by = if (bubble.anchor == ComicBubbleAnchor.CUSTOM) bubble.normalizedY else bubble.anchor.defaultY
                        val bw = (canvasW * 0.42f).coerceIn(72.dp, canvasW * 0.65f)
                        Triple(
                            (canvasW * bx.coerceIn(0.1f, 0.9f) - bw / 2f).coerceIn(2.dp, (canvasW - bw - 2.dp).coerceAtLeast(2.dp)),
                            (canvasH * by.coerceIn(0.1f, 0.9f) - 18.dp).coerceIn(2.dp, (canvasH - 36.dp).coerceAtLeast(2.dp)),
                            bw
                        )
                    }

                    Box(
                        modifier = Modifier
                            .offset(x = xOff, y = yOff)
                            .then(if (interactiveProof && rect != null) Modifier.size(boxW, with(density) { rect.height.toDp() })
                                else Modifier.widthIn(max = boxW))
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (interactiveProof) Color.Transparent else if (isSelected) HuangguoColors.SurfaceCard.copy(alpha = 0.96f)
                                else HuangguoColors.SurfaceCard.copy(alpha = 0.85f)
                            )
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) HuangguoColors.MangoGold else if (interactiveProof) Color.Transparent else HuangguoColors.BorderSubtle,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .then(
                                if (dragTailMode) Modifier else Modifier
                                    .pointerInput(panel.id, bubble.id, idx, wPx, hPx) {
                                        detectTapGestures(onTap = { onSelectBubble(idx) })
                                    }
                                    .pointerInput(panel.id, bubble.id, idx, wPx, hPx, "drag_bubble") {
                                        detectDragGestures(
                                    onDragStart = { onSelectBubble(idx) }
                                ) { change, dragAmount ->
                                    if (latestTailMode) return@detectDragGestures
                                    change.consume()
                                    val live = latestBubbles.getOrNull(idx) ?: return@detectDragGestures
                                    val liveRect = latestRects.getOrNull(idx)
                                    val startX = if (live.anchor == ComicBubbleAnchor.CUSTOM) {
                                        live.normalizedX
                                    } else if (liveRect != null) {
                                        ((liveRect.left + liveRect.width * 0.5f) / wPx).coerceIn(0.1f, 0.9f)
                                    } else {
                                        live.anchor.defaultX
                                    }
                                    val startY = if (live.anchor == ComicBubbleAnchor.CUSTOM) {
                                        live.normalizedY
                                    } else if (liveRect != null) {
                                        ((liveRect.top + liveRect.height * 0.5f) / hPx).coerceIn(0.1f, 0.9f)
                                    } else {
                                        live.anchor.defaultY
                                    }
                                    val nx = (startX + dragAmount.x / wPx).coerceIn(0.1f, 0.9f)
                                    val ny = (startY + dragAmount.y / hPx).coerceIn(0.1f, 0.9f)
                                    onUpdateBubble(
                                        idx,
                                        live.copy(
                                            anchor = ComicBubbleAnchor.CUSTOM,
                                            normalizedX = nx,
                                            normalizedY = ny
                                        )
                                    )
                                }
                            }
                            )
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        if (!interactiveProof) Text(
                            text = bubble.text.ifBlank { "气泡 ${idx + 1}" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 10.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // 尾针目标落点标记
                val tx = selectedBubble?.tailTowardX
                val ty = selectedBubble?.tailTowardY
                if (!showRenderedProof && tx != null && ty != null) {
                    val txDp = canvasW * tx.coerceIn(0.05f, 0.95f)
                    val tyDp = canvasH * ty.coerceIn(0.05f, 0.95f)
                    Box(
                        modifier = Modifier
                            .offset(
                                x = (txDp - 9.dp).coerceIn(0.dp, (canvasW - 18.dp).coerceAtLeast(0.dp)),
                                y = (tyDp - 9.dp).coerceIn(0.dp, (canvasH - 18.dp).coerceAtLeast(0.dp))
                            )
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(HuangguoColors.MangoGold.copy(alpha = 0.92f))
                            .border(2.dp, Color.White, CircleShape)
                    )
                }
            }
        }

        if (selectedBubble?.tailTowardX != null || selectedBubble?.tailTowardY != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "尾针指向：X=%.0f%%  Y=%.0f%%",
                        (selectedBubble.tailTowardX ?: 0.5f) * 100f,
                        (selectedBubble.tailTowardY ?: 0.5f) * 100f
                    ),
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
                Text(
                    text = "清除尾针",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable {
                            onUpdateBubble(
                                safeSelectedIdx,
                                selectedBubble.copy(tailTowardX = null, tailTowardY = null)
                            )
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComicEffectControls(artStyle: ComicArtStyle, draft: ComicPanelEffects?, autoPreserve: Boolean, onChange: (ComicPanelEffects?) -> Unit) {
    val effects = draft ?: if (autoPreserve) ComicPanelEffects() else ComicPanelEffects.forStyle(artStyle)
    Text("分格特效 · 点击真图样张预览", fontWeight = FontWeight.Bold, fontSize = 12.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (autoPreserve) {
            Text("已保留原图明暗", fontSize = 12.sp, color = HuangguoColors.TextSecondary)
        } else if (artStyle.isMonochrome) {
            WarmSelectablePill("保留原图明暗", effects.preserveOriginal) {
                onChange(if (draft == null) ComicPanelEffects(preserveOriginal = true)
                    else effects.copy(preserveOriginal = !effects.preserveOriginal))
            }
        }
        WarmSelectablePill("速度线", effects.speedLines) { onChange(effects.copy(speedLines = !effects.speedLines)) }
        WarmSelectablePill("集中线", effects.focusLines) { onChange(effects.copy(focusLines = !effects.focusLines)) }
        WarmSelectablePill("网点", effects.screentone) { onChange(effects.copy(screentone = !effects.screentone)) }
        WarmSelectablePill("随画风", draft == null) { onChange(null) }
    }
    Text("灰阶与局部点缀色后处理", fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp, color = HuangguoColors.TextMuted)
    val post = draft?.postProcess
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WarmSelectablePill("随章节", post == null) { onChange(effects.copy(postProcess = null)) }
        WarmSelectablePill("原图直出", post != null && !post.hasEffect()) {
            onChange(effects.copy(postProcess = ComicTonePostProcess(mode = ComicToneMode.NONE, contrast = 1f)))
        }
        WarmSelectablePill("柔和灰阶", post?.mode == ComicToneMode.SOFT_GRAYSCALE) {
            onChange(effects.copy(postProcess = ComicTonePostProcess(mode = ComicToneMode.SOFT_GRAYSCALE, contrast = 1.04f)))
        }
        WarmSelectablePill("灰阶点缀", post == ComicTonePostProcess.ILLUSTRATION_SPOT_COLOR) {
            onChange(effects.copy(postProcess = ComicTonePostProcess.ILLUSTRATION_SPOT_COLOR))
        }
        WarmSelectablePill("暗调情绪", post == ComicTonePostProcess.DARK_EMOTIONAL) {
            onChange(effects.copy(postProcess = ComicTonePostProcess.DARK_EMOTIONAL))
        }
        WarmSelectablePill("高反差黑白", post?.mode == ComicToneMode.MONO_HIGH_CONTRAST) {
            onChange(effects.copy(postProcess = ComicTonePostProcess(mode = ComicToneMode.MONO_HIGH_CONTRAST, contrast = 1.32f)))
        }
    }
}
