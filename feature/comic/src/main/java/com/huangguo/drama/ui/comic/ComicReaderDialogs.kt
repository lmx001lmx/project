package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@Composable
internal fun RenameChapterDialog(
    initialTitle: String,
    chapterNumber: Int,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var titleDraft by remember(initialTitle) { mutableStateOf(initialTitle) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        titleContentColor = HuangguoColors.TextPrimary,
        textContentColor = HuangguoColors.TextSecondary,
        title = {
            Text(
                text = "重命名第${chapterNumber}话",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            OutlinedTextField(
                value = titleDraft,
                onValueChange = { titleDraft = it },
                singleLine = true,
                label = { Text("章节标题") },
                shape = RoundedCornerShape(12.dp),
                colors = warmPaperFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = titleDraft.trim()
                    if (trimmed.isNotEmpty()) {
                        onConfirm(trimmed)
                    }
                },
                enabled = titleDraft.trim().isNotEmpty(),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White
                )
            ) {
                Text(text = "保存", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = HuangguoColors.TextSecondary)
            }
        }
    )
}
@Composable
internal fun ExportMenuRow(
    title: String,
    exported: Boolean
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium
        )
        if (exported) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "已导出",
                tint = HuangguoColors.EmeraldDone,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * 单格大图灯箱：
 * 支持双指捏合缩放（1f..3f）、拖动平移及双击缩放重置（2f <-> 1f），
 * 让用户先清晰审阅画面与气泡，再一键进入「编辑此格」或「分享此格」。
 */
@Composable
internal fun ComicPanelLightboxDialog(
    panel: ComicPanel,
    onDismiss: () -> Unit,
    onEditPanel: () -> Unit,
    onSharePanel: () -> Unit
) {
    val context = LocalContext.current
    var zoomScale by remember(panel.id) { mutableFloatStateOf(1f) }
    var panOffset by remember(panel.id) { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val aspectRatio = remember(panel.aspect) {
        val w = panel.aspect.widthRatio.coerceAtLeast(1f)
        val h = panel.aspect.heightRatio.coerceAtLeast(1f)
        (w / h).coerceIn(0.45f, 2.2f)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(HuangguoColors.TextPrimary.copy(alpha = 0.94f))
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // 中央可缩放画布
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(panel.id) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (zoomScale > ZOOM_THRESHOLD) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2f
                                }
                            }
                        )
                    }
                    .pointerInput(panel.id) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (zoomScale * zoom).coerceIn(1f, 3f)
                            zoomScale = nextScale
                            if (nextScale <= ZOOM_THRESHOLD) {
                                panOffset = Offset.Zero
                            } else {
                                val maxX = (canvasSize.width * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                val maxY = (canvasSize.height * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                panOffset = Offset(
                                    x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                    y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                                )
                            }
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 64.dp),
                contentAlignment = Alignment.Center
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspectRatio)
                        .graphicsLayer(
                            scaleX = zoomScale,
                            scaleY = zoomScale,
                            translationX = panOffset.x,
                            translationY = panOffset.y
                        )
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.InsetSurface)
                ) {
                    val containerWidth = maxWidth
                    val containerHeight = maxHeight

                    if (panel.imagePath.isNotBlank()) {
                        val model = remember(panel.imagePath, panel.revision) {
                            resolveComicImageModel(panel.imagePath)
                        }
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(model)
                                .memoryCacheKey("${panel.id}_lightbox_r${panel.revision}_${panel.imagePath}")
                                .crossfade(true)
                                .build(),
                            contentDescription = "第${panel.panelIndex + 1}格大图预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    panel.bubbles.forEach { bubble ->
                        if (bubble.text.isNotBlank()) {
                            BubblePreviewOverlay(
                                bubble = bubble,
                                containerWidth = containerWidth,
                                containerHeight = containerHeight
                            )
                        }
                    }
                }
            }

            // 顶部信息与关闭栏
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "第 ${panel.panelIndex + 1} 格 · 大图审阅",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    val subtitle = buildList {
                        if (panel.cameraAngle.isNotBlank()) add(panel.cameraAngle)
                        add(panel.aspect.ratioLabel)
                        add(String.format(Locale.US, "%.1fx", zoomScale))
                    }.joinToString(" · ")
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.5.sp
                    )
                }

                if (zoomScale > ZOOM_THRESHOLD) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .clickable {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "重置缩放",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭大图",
                        tint = Color.White
                    )
                }
            }

            // 底部动作条：分享此格 / 编辑此格
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onSharePanel,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color.White.copy(alpha = 0.10f),
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "分享此格",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Button(
                    onClick = onEditPanel,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.MangoGold,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(vertical = 11.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "编辑此格",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
