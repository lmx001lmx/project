package com.huangguo.drama.ui.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.comicCandidateQualityLabel
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
fun ComicInpaintAndCandidatesDialog(
    panel: ComicPanel,
    initialTab: Int = 0, // 0: 局部涂抹重绘, 1: 多候选抽卡对照
    isBusy: Boolean = false,
    onDismiss: () -> Unit,
    onSubmitRegionInpaint: (panelId: String, maskPngFile: File, instruction: String, regionSummary: String) -> Unit,
    onGenerateCandidates: (panelId: String, count: Int) -> Unit,
    onSelectCandidate: (panelId: String, candidateId: String) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var submittingMask by remember(panel.id) { mutableStateOf(false) }
    var tab by remember(panel.id, initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var brushRadiusDp by remember { mutableFloatStateOf(22f) }
    var instruction by remember { mutableStateOf("") }
    var candidateCount by remember { mutableIntStateOf(3) }
    val strokes = remember(panel.id) { mutableStateListOf<Pair<List<Offset>, Float>>() }
    var activeStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var canvasWidthPx by remember { mutableFloatStateOf(1f) }
    var canvasHeightPx by remember { mutableFloatStateOf(1f) }
    @Suppress("ProduceStateDoesNotAssignValue")
    val imageAspectRatio by produceState(
        initialValue = panel.aspect.aspectRatio.coerceIn(0.25f, 4.0f),
        panel.imagePath,
        panel.aspect
    ) {
        val cleanPath = panel.imagePath.trim().removePrefix("file://")
        val measured = withContext(Dispatchers.IO) {
            if (cleanPath.isEmpty()) return@withContext null
            val file = File(cleanPath)
            if (!file.isFile) return@withContext null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                opts.outWidth.toFloat() / opts.outHeight.toFloat()
            } else {
                null
            }
        }
        value = (measured ?: panel.aspect.aspectRatio).coerceIn(0.25f, 4.0f)
    }

    StudioBottomSheet(onDismiss = onDismiss) {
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
                    IconButton(onClick = onDismiss) {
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
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (tab == 0) {
                        Text(
                            text = "在下方画板上用手指涂抹需要局部修改的区域（如崩坏的手指、面部或杂物）：",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp
                        )

                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(imageAspectRatio)
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        ) {
                            canvasWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                            canvasHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                            val strokePx = with(density) { brushRadiusDp.dp.toPx() }

                            if (panel.imagePath.isNotBlank()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(resolveComicImageModel(panel.imagePath))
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
                                    .pointerInput(panel.id, strokePx) {
                                        detectDragGestures(
                                            onDragStart = { start -> activeStroke = listOf(start) },
                                            onDragEnd = {
                                                if (activeStroke.isNotEmpty()) {
                                                    strokes += (activeStroke to strokePx)
                                                    activeStroke = emptyList()
                                                }
                                            },
                                            onDragCancel = { activeStroke = emptyList() }
                                        ) { change, _ ->
                                            change.consume()
                                            activeStroke = activeStroke + change.position
                                        }
                                    }
                            ) {
                                fun drawStrokeList(points: List<Offset>, width: Float) {
                                    if (points.size == 1) {
                                        drawCircle(
                                            color = Color(0x99F59E0B),
                                            radius = width * 0.5f,
                                            center = points.first()
                                        )
                                        return
                                    }
                                    val path = Path().apply {
                                        moveTo(points.first().x, points.first().y)
                                        for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
                                    }
                                    drawPath(
                                        path = path,
                                        color = Color(0x99F59E0B),
                                        style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
                                    )
                                }
                                strokes.forEach { (pts, w) -> drawStrokeList(pts, w) }
                                if (activeStroke.isNotEmpty()) drawStrokeList(activeStroke, strokePx)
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
                            TextButton(
                                onClick = { strokes.clear() },
                                enabled = strokes.isNotEmpty()
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(15.dp))
                                Text(" 清空涂抹", fontSize = 12.sp)
                            }
                        }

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
                                enabled = !isBusy,
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(if (isBusy) "抽卡中…" else "开始抽卡", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text(
                            text = "评分来源按真实质检结果显示：未启用视觉模型时仅标记本地基础检查或未评分，不会显示虚构的 AI 分数。",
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
                                    AsyncImage(
                                        model = ImageRequest.Builder(context)
                                            .data(resolveComicImageModel(cand.imagePath))
                                            .build(),
                                        contentDescription = "候选图 ${idx + 1}",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(84.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(HuangguoColors.InsetSurface)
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
                                            Text("Seed: $seed", fontSize = 11.sp, color = HuangguoColors.TextMuted)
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
                                            enabled = !isBusy,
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

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("关闭", color = HuangguoColors.TextSecondary)
                    }
                    if (tab == 0) {
                        Button(
                            onClick = {
                                if (submittingMask) return@Button
                                submittingMask = true
                                val currentStrokes = strokes.map { (pts, width) -> pts.toList() to width }
                                val currentInstruction = instruction.trim()
                                val wPx = canvasWidthPx.coerceAtLeast(1f)
                                val hPx = canvasHeightPx.coerceAtLeast(1f)
                                val aspectRatio = imageAspectRatio
                                val panelId = panel.id
                                val cacheDir = context.cacheDir
                                scope.launch {
                                    try {
                                        val maskResult = withContext(Dispatchers.IO) {
                                            runCatchingCancellable {
                                                val outW = 512
                                                val outH = (outW / aspectRatio).roundToInt().coerceIn(128, 2048)
                                                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                                                val maskFile = File.createTempFile("comic_mask_${panelId}_", ".png", cacheDir)
                                                try {
                                                    val c = AndroidCanvas(bmp)
                                                    c.drawColor(android.graphics.Color.BLACK)
                                                    val scaleX = outW / wPx
                                                    val scaleY = outH / hPx
                                                    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                                                        color = android.graphics.Color.WHITE
                                                        style = AndroidPaint.Style.STROKE
                                                        strokeCap = AndroidPaint.Cap.ROUND
                                                        strokeJoin = AndroidPaint.Join.ROUND
                                                    }
                                                    currentStrokes.forEach { (pts, width) ->
                                                        paint.strokeWidth = (width * (scaleX + scaleY) * 0.5f).coerceAtLeast(8f)
                                                        if (pts.size == 1) {
                                                            c.drawCircle(pts.first().x * scaleX, pts.first().y * scaleY, paint.strokeWidth * 0.5f, paint)
                                                        } else {
                                                            for (k in 1 until pts.size) {
                                                                c.drawLine(
                                                                    pts[k - 1].x * scaleX, pts[k - 1].y * scaleY,
                                                                    pts[k].x * scaleX, pts[k].y * scaleY, paint
                                                                )
                                                            }
                                                        }
                                                    }
                                                    FileOutputStream(maskFile).use { fos ->
                                                        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                                                        fos.flush()
                                                    }
                                                } finally {
                                                    if (!bmp.isRecycled) bmp.recycle()
                                                }
                                                maskFile
                                            }
                                        }
                                        maskResult.getOrNull()?.let { maskFile ->
                                            val hint = if (currentStrokes.isEmpty()) "full-frame refinement" else "user painted mask (${currentStrokes.size} strokes)"
                                            onSubmitRegionInpaint(panelId, maskFile, currentInstruction, hint)
                                        }
                                    } finally {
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
}
