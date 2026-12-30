package com.huangguo.drama.ui.comic

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.comicCandidateQualityLabel
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class InpaintStroke(
    val points: List<Offset>,
    val widthPx: Float,
    val isEraser: Boolean,
    val shape: String = "brush"
)

private val INPAINT_PRESETS = listOf(
    "重绘人脸" to "Fix face anatomy, clean sharp eyes and natural anime expression",
    "重绘手部" to "Fix hands and fingers anatomy with accurate 5-finger pose",
    "更换服饰" to "Change outfit costume texture cleanly while preserving pose",
    "更换背景" to "Replace background environment lighting while keeping foreground character",
    "去除杂字" to "Remove unwanted artifacts, distorted text and clean painterly texture"
)

/**
 * 局部区域涂抹重绘（Inpainting）+ 一键多方案抽卡对比台（Stage 2 Features 05 & 06）。
 */
@Composable
internal fun ComicInpaintAndCandidatesDialog(
    panel: ComicPanel,
    initialInstruction: String = "",
    initialTab: Int = 0, // 0: 局部涂抹重绘, 1: 多候选抽卡对照
    isBusy: Boolean = false,
    activeModelLabel: String = "",
    supportsNativeMask: Boolean? = null,
    onDismiss: () -> Unit,
    onCancel: () -> Unit = {},
    onSubmitRegionInpaint: (panelId: String, maskPngFile: File, instruction: String, regionSummary: String) -> Unit,
    onGenerateCandidates: (panelId: String, count: Int) -> Unit,
    onSelectCandidate: (panelId: String, candidateId: String) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var maskJob by remember(panel.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var shape by remember(panel.id) { mutableStateOf("brush") }
    var submittingMask by remember(panel.id) { mutableStateOf(false) }
    // 提交蒙版或抽卡/选用进行中时禁止关闭，避免任务半途丢失结果或状态错乱。
    val closeLocked = isBusy || submittingMask
    var tab by remember(panel.id, initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var brushRadiusDp by remember { mutableFloatStateOf(22f) }
    var instruction by remember(panel.id) { mutableStateOf(initialInstruction) }
    var candidateCount by remember { mutableIntStateOf(3) }
    var isErasing by remember(panel.id) { mutableStateOf(false) }
    val strokes = remember(panel.id) { mutableStateListOf<InpaintStroke>() }
    var activeStroke by remember(panel.id) { mutableStateOf<InpaintStroke?>(null) }
    var previewCandidateId by remember(panel.id) { mutableStateOf<String?>(null) }
    var compareMode by remember(panel.id) { mutableStateOf(false) }
    var selectedCompareCandidateId by remember(panel.id) { mutableStateOf<String?>(null) }
    var canvasWidthPx by remember(panel.id) { mutableFloatStateOf(1f) }
    var canvasHeightPx by remember(panel.id) { mutableFloatStateOf(1f) }
    @Suppress("ProduceStateDoesNotAssignValue")
    val imageAspectRatio by produceState(
        initialValue = panel.aspect.aspectRatio.coerceIn(0.25f, 4.0f),
        panel.imagePath,
        panel.aspect
    ) {
        val rawPath = panel.imagePath.trim()
        val measured = withContext(Dispatchers.IO) {
            val dims = decodeOrientedImageDimensions(rawPath, context.contentResolver) ?: return@withContext null
            dims.first.toFloat() / dims.second.toFloat()
        }
        value = (measured ?: panel.aspect.aspectRatio).coerceIn(0.25f, 4.0f)
    }

    LaunchedEffect(panel.id, panel.candidates, previewCandidateId) {
        if (previewCandidateId != null && panel.candidates.none { it.id == previewCandidateId }) {
            previewCandidateId = null
        }
    }

    StudioBottomSheet(onDismiss = { if (!closeLocked) onDismiss() }) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .imePadding(),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "第 ${panel.panelIndex + 1} 格精修工坊",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (tab == 0) "局部涂抹重绘（保留满意区域）" else "多方案抽卡择优（2~4张候选对照）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (activeModelLabel.isNotBlank() || supportsNativeMask != null) {
                        val modeLabel = when (supportsNativeMask) {
                            true -> "蒙版原生"
                            false -> "参考重绘"
                            null -> "自动模式"
                        }
                        val badgeText = listOfNotNull(activeModelLabel.takeIf { it.isNotBlank() }, modeLabel)
                            .joinToString(" · ")
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = badgeText,
                                color = HuangguoColors.MangoGold,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(onClick = { if (!closeLocked) onDismiss() }, enabled = !closeLocked) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = HuangguoColors.TextSecondary)
                    }
                }

                // 标签页切换
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SandContainer)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("局部涂抹重绘" to Icons.Rounded.Edit, "多候选抽卡(${panel.candidates.size})" to Icons.Rounded.Star)
                        .forEachIndexed { idx, (label, icon) ->
                            val active = tab == idx
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                                    .clickable { tab = idx }
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = " $label",
                                    color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState(), enabled = activeStroke == null)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (tab == 0) {
                        Text(
                            text = "在下方画板上用手指涂抹需要局部修改的区域（如崩坏的手指、面部或杂物）：",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                                .aspectRatio(imageAspectRatio, matchHeightConstraintsFirst = true)
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .onSizeChanged { size ->
                                    canvasWidthPx = size.width.toFloat().coerceAtLeast(1f)
                                    canvasHeightPx = size.height.toFloat().coerceAtLeast(1f)
                                }
                        ) {
                            val strokePx = with(density) { brushRadiusDp.dp.toPx() }

                            if (panel.imagePath.isNotBlank()) {
                                ComicAsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(resolveComicImageModel(panel.imagePath))
                                        .memoryCacheKey("${panel.id}_r${panel.revision}_${panel.imagePath}")
                                        .crossfade(false)
                                        .build(),
                                    contentDescription = "局部重绘底图",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                    .pointerInput(panel.id, strokePx, isErasing, shape, closeLocked) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown()
                                            if (closeLocked) return@awaitEachGesture
                                            down.consume()
                                            activeStroke = InpaintStroke(
                                                points = listOf(down.position),
                                                widthPx = strokePx,
                                                isEraser = isErasing,
                                                shape = shape
                                            )
                                            try {
                                                var finished = false
                                                while (!finished) {
                                                    val event = awaitPointerEvent()
                                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                    val current = activeStroke
                                                    if (current != null) {
                                                        val points = if (current.points.lastOrNull() == change.position || (current.shape != "rectangle" && current.points.size >= 4096)) {
                                                            current.points
                                                        } else {
                                                            if (current.shape == "rectangle") listOf(current.points.first(), change.position) else current.points + change.position
                                                        }
                                                        activeStroke = current.copy(points = points)
                                                    }
                                                    if (change.changedToUp()) {
                                                        change.consume()
                                                        finished = true
                                                    } else {
                                                        change.consume()
                                                    }
                                                }
                                                if (finished) {
                                                    activeStroke?.let { stroke ->
                                                        if (stroke.points.isNotEmpty()) strokes += stroke
                                                    }
                                                }
                                            } finally {
                                                activeStroke = null
                                            }
                                        }
                                    }
                            ) {
                                fun drawStrokeList(stroke: InpaintStroke) {
                                    val points = stroke.points
                                    if (points.isEmpty()) return
                                    val color = if (stroke.isEraser) Color.Black else Color(0x99F59E0B)
                                    val blendMode = if (stroke.isEraser) BlendMode.Clear else BlendMode.SrcOver
                                    if (stroke.shape == "rectangle" && points.size > 1) {
                                        val first = points.first(); val last = points.last()
                                        drawRect(color, Offset(minOf(first.x, last.x), minOf(first.y, last.y)),
                                            androidx.compose.ui.geometry.Size(kotlin.math.abs(last.x-first.x), kotlin.math.abs(last.y-first.y)), blendMode = blendMode)
                                        return
                                    }
                                    if (points.size == 1) {
                                        drawCircle(
                                            color = color,
                                            radius = stroke.widthPx * 0.5f,
                                            center = points.first(),
                                            blendMode = blendMode
                                        )
                                        return
                                    }
                                    val isClosedLasso = stroke.shape == "lasso" && points.size > 2
                                    val path = Path().apply {
                                        moveTo(points.first().x, points.first().y)
                                        for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
                                        if (isClosedLasso) close()
                                    }
                                    drawPath(
                                        path = path,
                                        color = color,
                                        style = if (isClosedLasso) androidx.compose.ui.graphics.drawscope.Fill else Stroke(width = stroke.widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                        blendMode = blendMode
                                    )
                                }
                                strokes.forEach { drawStrokeList(it) }
                                activeStroke?.let { drawStrokeList(it) }
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth()) {
                            listOf("brush" to "画笔", "rectangle" to "矩形", "lasso" to "套索").forEach { (value, label) ->
                                TextButton(enabled = !closeLocked, onClick = { shape = value }) { Text(if (shape == value) "✓$label" else label) }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("画笔大小", fontSize = 12.sp, color = HuangguoColors.TextSecondary)
                            Slider(
                                value = brushRadiusDp,
                                onValueChange = { brushRadiusDp = it },
                                valueRange = 10f..48f,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(thumbColor = HuangguoColors.MangoGold, activeTrackColor = HuangguoColors.MangoGold)
                            )
                            Text("${brushRadiusDp.roundToInt()}", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            TextButton(onClick = { isErasing = !isErasing }) {
                                Text(if (isErasing) "橡皮擦：开" else "橡皮擦：关", fontSize = 12.sp)
                            }
                            TextButton(
                                onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) },
                                enabled = strokes.isNotEmpty() && activeStroke == null
                            ) {
                                Text("撤销", fontSize = 12.sp)
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = { strokes.clear() },
                                enabled = strokes.isNotEmpty() && activeStroke == null
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(15.dp))
                                Text(" 清空", fontSize = 12.sp)
                            }
                        }
                        Text(
                            text = if (isErasing) "点画或拖动可擦除已涂抹区域" else "点画或拖动可标记需要重绘的区域",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )

                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(INPAINT_PRESETS) { (label, presetPrompt) ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(HuangguoColors.SandContainer)
                                        .clickable { instruction = presetPrompt }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(label, fontSize = 11.5.sp, color = HuangguoColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        OutlinedTextField(
                            value = instruction,
                            onValueChange = { instruction = it },
                            label = { Text("局部修改指令") },
                            placeholder = { Text("例如：把右手手指修正为自然握剑姿势，保持服装与背景不变") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = HuangguoColors.MangoGold,
                                unfocusedBorderColor = HuangguoColors.BorderSubtle
                            )
                        )
                        Text(
                            text = "执行时按当前模型能力选择蒙版原生编辑或参考重绘；不支持蒙版原生编辑的模型会回退参考重绘，并尝试在本地按蒙版合成保留选区外像素。未涂抹选区时按整图重绘处理。",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                    } else {
                        // Tab 1: 多候选方案抽卡
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("候选数量：", fontSize = 12.5.sp, color = HuangguoColors.TextSecondary)
                            listOf(2, 3, 4).forEach { count ->
                                val active = candidateCount == count
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                        .clickable { candidateCount = count }
                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "${count} 张",
                                        color = if (active) Color.White else HuangguoColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            Button(
                                onClick = { onGenerateCandidates(panel.id, candidateCount) },
                                enabled = !closeLocked,
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(if (isBusy) "抽卡中…" else "开始抽卡", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text(
                            text = "评分来源按真实质检结果显示：未启用视觉模型时仅标记本地基础检查或未评分，不会显示虚构的 AI 分数。点击缩略图可打开大图，双指缩放并拖动对比。",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )

                        if (panel.candidates.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .padding(20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "暂无候选图，点击右上「开始抽卡」生成多版构图对比并择优选用",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 12.sp
                                )
                            }
                        } else {
                            val canCompare = panel.imagePath.isNotBlank() && panel.candidates.isNotEmpty()
                            if (canCompare) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("对比视图：", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                    listOf(false to "列表", true to "并排对比").forEach { (isCompare, label) ->
                                        val active = compareMode == isCompare
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                                .clickable { compareMode = isCompare }
                                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = label,
                                                color = if (active) Color.White else HuangguoColors.TextPrimary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                            if (canCompare && compareMode) {
                                val compareCandidate = panel.candidates.firstOrNull { it.id == selectedCompareCandidateId }
                                    ?: panel.candidates.firstOrNull { it.imagePath != panel.imagePath }
                                    ?: panel.candidates.first()
                                val compareIndex = panel.candidates.indexOfFirst { it.id == compareCandidate.id }.coerceAtLeast(0)
                                val compareIsCurrent = compareCandidate.imagePath == panel.imagePath
                                val frameRatio = imageAspectRatio.coerceIn(0.45f, 1.8f)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(HuangguoColors.SurfaceCard)
                                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                            .padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "当前正稿（初稿/在用）",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = HuangguoColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        ComicAsyncImage(
                                            model = ImageRequest.Builder(context)
                                                .data(resolveComicImageModel(panel.imagePath))
                                                .build(),
                                            contentDescription = "当前正稿",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(frameRatio)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(HuangguoColors.InsetSurface)
                                        )
                                        Text(
                                            text = comicCandidateQualityLabel(panel.qualityStatus, panel.qualityScore),
                                            fontSize = 10.5.sp,
                                            color = HuangguoColors.TextMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (compareIsCurrent) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                            .border(
                                                width = if (compareIsCurrent) 1.5.dp else 1.dp,
                                                color = if (compareIsCurrent) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                            .padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "候选 #${compareIndex + 1}${if (compareIsCurrent) " · 在用" else ""}",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = HuangguoColors.MangoGold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        ComicAsyncImage(
                                            model = ImageRequest.Builder(context)
                                                .data(resolveComicImageModel(compareCandidate.imagePath))
                                                .build(),
                                            contentDescription = "候选图 #${compareIndex + 1}，点击放大",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(frameRatio)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(HuangguoColors.InsetSurface)
                                                .clickable { previewCandidateId = compareCandidate.id }
                                        )
                                        Text(
                                            text = buildString {
                                                append(comicCandidateQualityLabel(compareCandidate.qualityStatus, compareCandidate.qualityScore))
                                                compareCandidate.seed?.let { append(" · Seed $it") }
                                            },
                                            fontSize = 10.5.sp,
                                            color = HuangguoColors.TextMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!compareIsCurrent) {
                                            OutlinedButton(
                                                onClick = { onSelectCandidate(panel.id, compareCandidate.id) },
                                                enabled = !closeLocked,
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(999.dp),
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                            ) {
                                                Text("选用此候选", fontSize = 11.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(panel.candidates) { cand ->
                                        val idx = panel.candidates.indexOfFirst { it.id == cand.id }.coerceAtLeast(0)
                                        val selected = cand.id == compareCandidate.id
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .border(
                                                    width = if (selected) 2.dp else 1.dp,
                                                    color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                                    shape = RoundedCornerShape(10.dp)
                                                )
                                                .clickable { selectedCompareCandidateId = cand.id }
                                                .padding(2.dp)
                                        ) {
                                            ComicAsyncImage(
                                                model = ImageRequest.Builder(context)
                                                    .data(resolveComicImageModel(cand.imagePath))
                                                    .build(),
                                                contentDescription = "切换对比候选 #${idx + 1}",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(52.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(HuangguoColors.InsetSurface)
                                            )
                                        }
                                    }
                                }
                            } else {
                            panel.candidates.forEachIndexed { idx, cand ->
                                val isCurrent = cand.imagePath == panel.imagePath
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (isCurrent) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                        .border(
                                            width = if (isCurrent) 1.5.dp else 1.dp,
                                            color = if (isCurrent) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                            shape = RoundedCornerShape(14.dp)
                                        )
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ComicAsyncImage(
                                        model = ImageRequest.Builder(context)
                                            .data(resolveComicImageModel(cand.imagePath))
                                            .build(),
                                        contentDescription = "候选图 ${idx + 1}，点击查看大图",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(84.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(HuangguoColors.InsetSurface)
                                            .clickable { previewCandidateId = cand.id }
                                    )
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = "方案 #${idx + 1} · ${comicCandidateQualityLabel(cand.qualityStatus, cand.qualityScore)}",
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        val seed = cand.seed
                                        if (seed != null) {
                                            Text("本地种子: $seed", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                                        }
                                        if (cand.summary.isNotBlank()) {
                                            Text(
                                                text = cand.summary,
                                                fontSize = 11.5.sp,
                                                color = HuangguoColors.TextSecondary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (isCurrent) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "当前正选",
                                            tint = HuangguoColors.EmeraldDone
                                        )
                                    } else {
                                        OutlinedButton(
                                            onClick = { onSelectCandidate(panel.id, cand.id) },
                                            enabled = !closeLocked,
                                            shape = RoundedCornerShape(999.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Text("选用", fontSize = 12.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = {
                        if (closeLocked) { maskJob?.cancel(); onCancel() } else onDismiss()
                    }) {
                        Text(if (closeLocked) "取消请求" else "关闭", color = HuangguoColors.TextSecondary)
                    }
                    if (tab == 0) {
                        Button(
                            onClick = {
                                if (submittingMask) return@Button
                                submittingMask = true
                                val currentStrokes = strokes.map { stroke ->
                                    stroke.copy(points = stroke.points.toList())
                                }.filter { it.points.isNotEmpty() }
                                val currentInstruction = instruction.trim()
                                val wPx = canvasWidthPx.coerceAtLeast(1f)
                                val hPx = canvasHeightPx.coerceAtLeast(1f)
                                val aspectRatio = imageAspectRatio
                                val panelId = panel.id
                                val sourceImagePath = panel.imagePath
                                val cacheDir = context.cacheDir
                                maskJob = scope.launch {
                                    var generatedMask: File? = null
                                    var maskHandedOff = false
                                    try {
                                        val maskResult = withContext(Dispatchers.IO) {
                                            runCatchingCancellable {
                                                writeInpaintMask(
                                                    strokes = currentStrokes,
                                                    canvasWidthPx = wPx,
                                                    canvasHeightPx = hPx,
                                                    aspectRatio = aspectRatio,
                                                    panelId = panelId,
                                                    cacheDir = cacheDir,
                                                    sourceImagePath = sourceImagePath,
                                                    contentResolver = context.contentResolver
                                                ).also { generatedMask = it }
                                            }
                                        }
                                        maskResult.fold(
                                            onSuccess = { maskFile ->
                                                val hint = if (currentStrokes.isEmpty()) {
                                                    "full-frame refinement"
                                                } else {
                                                    "user painted mask (${currentStrokes.size} strokes)"
                                                }
                                                onSubmitRegionInpaint(panelId, maskFile, currentInstruction, hint)
                                                maskHandedOff = true
                                            },
                                            onFailure = { error ->
                                                val message = if (error is OutOfMemoryError) {
                                                    "内存不足，无法生成局部重绘蒙版，请减少涂抹后重试"
                                                } else {
                                                    "蒙版写出失败：${error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName}"
                                                }
                                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                            }
                                        )
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (oom: OutOfMemoryError) {
                                        Toast.makeText(context, "局部重绘失败：内存不足，请稍后重试", Toast.LENGTH_LONG).show()
                                    } catch (err: Throwable) {
                                        Toast.makeText(
                                            context,
                                            "局部重绘失败：${err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    } finally {
                                        if (!maskHandedOff) runCatching { generatedMask?.delete() }
                                        submittingMask = false
                                    }
                                }
                            },
                            enabled = !isBusy && !submittingMask && instruction.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(if (isBusy || submittingMask) " 局部重绘中…" else " 执行局部重绘", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    previewCandidateId?.let { candidateId ->
        ComicCandidateLightboxDialog(
            panel = panel,
            candidateId = candidateId,
            isBusy = closeLocked,
            onDismiss = { previewCandidateId = null },
            onCandidateChange = { previewCandidateId = it },
            onSelectCandidate = onSelectCandidate
        )
    }
}

fun resolveInpaintMaskDimensions(
    sourceWidth: Int,
    aspectRatio: Float,
    minWidth: Int = 512,
    maxWidth: Int = 1024,
    maxHeight: Int = 2048
): Pair<Int, Int> {
    val safeAspect = if (aspectRatio.isFinite() && aspectRatio > 0f) aspectRatio else 1f
    val targetW = (if (sourceWidth > 0) sourceWidth else 768).coerceIn(minWidth, maxWidth)
    val rawH = (targetW / safeAspect).roundToInt().coerceAtLeast(128)
    return if (rawH <= maxHeight) {
        targetW to rawH
    } else {
        val scaledW = (maxHeight * safeAspect).roundToInt().coerceIn(256, maxWidth)
        scaledW to maxHeight
    }
}

private fun decodeOrientedImageDimensions(
    rawPath: String,
    contentResolver: android.content.ContentResolver?
): Pair<Int, Int>? {
    val trimmed = rawPath.trim()
    if (trimmed.isEmpty()) return null
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    var orientation = ExifInterface.ORIENTATION_NORMAL
    if (trimmed.startsWith("content://")) {
        val resolver = contentResolver ?: return null
        val uri = android.net.Uri.parse(trimmed)
        runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
        orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    } else {
        val file = File(trimmed.removePrefix("file://"))
        if (!file.isFile) return null
        BitmapFactory.decodeFile(file.absolutePath, opts)
        orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    }
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
    val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
        orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
        orientation == ExifInterface.ORIENTATION_TRANSVERSE
    return if (swapped) opts.outHeight to opts.outWidth else opts.outWidth to opts.outHeight
}

private fun writeInpaintMask(
    strokes: List<InpaintStroke>,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    aspectRatio: Float,
    panelId: String,
    cacheDir: File,
    sourceImagePath: String = "",
    contentResolver: android.content.ContentResolver? = null
): File {
    val sourceW = decodeOrientedImageDimensions(sourceImagePath, contentResolver)?.first ?: 0
    val (outW, outH) = resolveInpaintMaskDimensions(sourceW, aspectRatio)
    var bitmap: Bitmap? = null
    var maskFile: File? = null
    try {
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        bitmap = bmp
        val output = File.createTempFile("comic_mask_${panelId}_", ".png", cacheDir)
        maskFile = output
        val canvas = AndroidCanvas(bmp)
        canvas.drawColor(android.graphics.Color.BLACK)
        val scaleX = outW / canvasWidthPx.coerceAtLeast(1f)
        val scaleY = outH / canvasHeightPx.coerceAtLeast(1f)
        val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            style = AndroidPaint.Style.STROKE
            strokeCap = AndroidPaint.Cap.ROUND
            strokeJoin = AndroidPaint.Join.ROUND
        }
        strokes.forEach { stroke ->
            val points = stroke.points
            if (points.isEmpty()) return@forEach
            paint.color = if (stroke.isEraser) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            paint.strokeWidth = (stroke.widthPx * (scaleX + scaleY) * 0.5f).coerceAtLeast(8f)
            if (stroke.shape == "rectangle" && points.size > 1) {
                paint.style = AndroidPaint.Style.FILL
                val first = points.first(); val last = points.last()
                canvas.drawRect(minOf(first.x, last.x) * scaleX, minOf(first.y, last.y) * scaleY,
                    maxOf(first.x, last.x) * scaleX, maxOf(first.y, last.y) * scaleY, paint)
            } else if (stroke.shape == "lasso" && points.size > 2) {
                paint.style = AndroidPaint.Style.FILL
                val path = android.graphics.Path().apply {
                    moveTo(points.first().x * scaleX, points.first().y * scaleY)
                    points.drop(1).forEach { lineTo(it.x * scaleX, it.y * scaleY) }
                    close()
                }
                canvas.drawPath(path, paint)
            } else if (points.size == 1) {
                paint.style = AndroidPaint.Style.FILL
                canvas.drawCircle(
                    points.first().x * scaleX,
                    points.first().y * scaleY,
                    paint.strokeWidth * 0.5f,
                    paint
                )
            } else {
                paint.style = AndroidPaint.Style.STROKE
                for (index in 1 until points.size) {
                    canvas.drawLine(
                        points[index - 1].x * scaleX,
                        points[index - 1].y * scaleY,
                        points[index].x * scaleX,
                        points[index].y * scaleY,
                        paint
                    )
                }
            }
        }
        FileOutputStream(output).use { stream ->
            check(bmp.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "蒙版 PNG 编码失败" }
            stream.flush()
            stream.fd.sync()
        }
        check(output.isFile && output.length() > 0L) { "蒙版文件为空或写入失败" }
        return output
    } catch (t: Throwable) {
        runCatching { maskFile?.delete() }
        throw t
    } finally {
        bitmap?.let { if (!it.isRecycled) it.recycle() }
    }
}

@Composable
private fun ComicCandidateLightboxDialog(
    panel: ComicPanel,
    candidateId: String,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onCandidateChange: (String) -> Unit,
    onSelectCandidate: (String, String) -> Unit
) {
    val context = LocalContext.current
    val candidateIndex = panel.candidates.indexOfFirst { it.id == candidateId }
    val candidate = panel.candidates.getOrNull(candidateIndex) ?: return
    val zoomState = remember(candidate.id, candidate.imagePath) { ComicZoomState(maxScale = 4f) }
    val aspectRatio = panel.aspect.aspectRatio.coerceIn(0.25f, 4.0f)

    Dialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.96f))
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .comicZoomGestures(zoomState, trackViewport = false)
                    .padding(horizontal = 14.dp, vertical = 94.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspectRatio)
                        .onSizeChanged { zoomState.updateViewport(it) }
                        .graphicsLayer(
                            scaleX = zoomState.scale,
                            scaleY = zoomState.scale,
                            translationX = zoomState.pan.x,
                            translationY = zoomState.pan.y
                        )
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.InsetSurface),
                    contentAlignment = Alignment.Center
                ) {
                    if (candidate.imagePath.isNotBlank()) {
                        ComicAsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(resolveComicImageModel(candidate.imagePath))
                                .crossfade(false)
                                .build(),
                            contentDescription = "候选方案 ${candidateIndex + 1} 大图",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("候选图不可用", color = HuangguoColors.TextMuted, fontSize = 13.sp)
                    }
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "方案 #${candidateIndex + 1} / ${panel.candidates.size}",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${comicCandidateQualityLabel(candidate.qualityStatus, candidate.qualityScore)} · ${(zoomState.scale * 10).roundToInt() / 10f}x",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.5.sp
                    )
                }
                if (zoomState.scale > 1.01f) {
                    TextButton(
                        onClick = {
                            zoomState.reset()
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                    ) {
                        Text("重置缩放", fontSize = 12.sp)
                    }
                }
                IconButton(onClick = { if (!isBusy) onDismiss() }, enabled = !isBusy) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭候选大图", tint = Color.White)
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (candidate.summary.isNotBlank()) {
                    Text(
                        text = candidate.summary,
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TextButton(
                        onClick = { onCandidateChange(panel.candidates[candidateIndex - 1].id) },
                        enabled = candidateIndex > 0,
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                    ) {
                        Text("上一张", fontSize = 12.sp)
                    }
                    TextButton(
                        onClick = { onCandidateChange(panel.candidates[candidateIndex + 1].id) },
                        enabled = candidateIndex < panel.candidates.lastIndex,
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                    ) {
                        Text("下一张", fontSize = 12.sp)
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (candidate.imagePath == panel.imagePath) {
                        Text(
                            text = "当前正选",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Button(
                            onClick = { onSelectCandidate(panel.id, candidate.id) },
                            enabled = !isBusy,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HuangguoColors.MangoGold,
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Text("选用", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
