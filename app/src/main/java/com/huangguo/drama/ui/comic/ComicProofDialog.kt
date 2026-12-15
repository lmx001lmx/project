package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicPageRenderer
import com.huangguo.drama.comic.withComicCancellation
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Render in a disposable directory. Proofs never update export paths or the source manifest. */
@Composable
internal fun ComicProofDialog(chapter: ComicChapter, onDismiss: () -> Unit) {
    val cache = LocalContext.current.cacheDir
    var strips by remember { mutableStateOf(chapter.format == ComicFormat.WEBTOON_STRIP) }
    var paired by remember { mutableStateOf(false) }
    var binding by remember { mutableStateOf(true) }
    var group by remember(chapter, strips, paired) { mutableIntStateOf(0) }
    var files by remember(chapter, strips) { mutableStateOf(emptyList<File>()) }
    var error by remember(chapter, strips) { mutableStateOf<String?>(null) }
    LaunchedEffect(chapter, strips) {
        val directory = File(cache, "comic-proof-${UUID.randomUUID()}")
        try {
            files = withContext(Dispatchers.IO) {
                val renderer = ComicPageRenderer()
                withComicCancellation(chapter.rightToLeft) {
                    if (strips) renderer.renderWebtoonStrips(chapter, directory,
                        includeCoverPage = chapter.includeCoverPage, authorWatermark = chapter.authorName)
                    else renderer.renderMangaPages(chapter, directory,
                        includeCoverPage = chapter.includeCoverPage, authorWatermark = chapter.authorName)
                }
            }
            check(files.isNotEmpty()) { "本话没有可校样的页面" }
            awaitCancellation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "校样失败，请检查图片与分页"
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
        }
    }
    val spreads = remember(chapter.pages, chapter.includeCoverPage) {
        buildList {
            if (chapter.includeCoverPage) add(false)
            chapter.pages.sortedBy { it.pageIndex }.forEach { add(it.isDoubleSpread) }
        }
    }
    val groups = remember(files, strips, paired, spreads, chapter.includeCoverPage) {
        buildList<IntRange> {
            var i = 0
            while (i < files.size) {
                val pair = paired && !strips && !(i == 0 && chapter.includeCoverPage) && i + 1 < files.size &&
                    spreads.getOrNull(i) != true && spreads.getOrNull(i + 1) != true
                add(i..(if (pair) i + 1 else i))
                i += if (pair) 2 else 1
            }
        }
    }
    val indices = groups.getOrNull(group) ?: IntRange.EMPTY
    val visible = indices.map { files[it] }.let { if (chapter.rightToLeft) it.reversed() else it }
    val spread = !strips && (visible.size > 1 || spreads.getOrNull(indices.first) == true)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(HuangguoColors.SurfaceCard).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (strips) "切条校样" else "整页校样", modifier = Modifier.weight(1f))
                TextButton(onClick = { strips = !strips }) { Text(if (strips) "看分页" else "看切条") }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
            if (!strips) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(paired, { paired = it })
                Text("双页")
                Checkbox(binding, { binding = it })
                Text("装订线")
            }
            Text("双指缩放检查裁切与气泡。缺图时显示占位图，校样不会发布。", color = HuangguoColors.TextMuted)
            Box(Modifier.fillMaxWidth().weight(1f).graphicsLayer { clip = true }, contentAlignment = Alignment.Center) {
                if (error != null) Text(error.orEmpty())
                else if (visible.isEmpty()) CircularProgressIndicator()
                else {
                    var scale by remember(visible) { mutableFloatStateOf(1f) }
                    var pan by remember(visible) { mutableStateOf(Offset.Zero) }
                    Box(Modifier.fillMaxSize().pointerInput(visible) {
                        detectTransformGestures { _, move, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 8f)
                            val dx = size.width * (scale - 1f) / 2f
                            val dy = size.height * (scale - 1f) / 2f
                            pan = Offset((pan.x + move.x).coerceIn(-dx, dx), (pan.y + move.y).coerceIn(-dy, dy))
                        }
                    }.graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = pan.x
                        translationY = pan.y
                    }, contentAlignment = Alignment.Center) {
                        Row(Modifier.fillMaxSize()) {
                            visible.forEachIndexed { position, file ->
                                AsyncImage(file, "校样 ${file.name}", modifier = Modifier.weight(1f).fillMaxHeight(),
                                    alignment = when {
                                        visible.size == 1 -> Alignment.Center
                                        position == 0 -> Alignment.CenterEnd
                                        else -> Alignment.CenterStart
                                    }, contentScale = ContentScale.Fit)
                            }
                        }
                        if (binding && spread) Box(Modifier.width(2.dp).fillMaxHeight().background(HuangguoColors.MangoGold.copy(alpha = .7f)))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { group-- }, enabled = group > 0) { Text("上一组") }
                if (files.isNotEmpty()) {
                    val coverCount = if (chapter.includeCoverPage) 1 else 0
                    val first = indices.first + 1 - coverCount
                    val last = indices.last + 1 - coverCount
                    val count = files.size - coverCount
                    Text(when {
                        first == 0 -> "封面"
                        first != last -> "$first–$last / $count"
                        else -> "$first / $count"
                    })
                }
                TextButton(onClick = { group++ }, enabled = group < groups.lastIndex) { Text("下一组") }
            }
        }
    }
}
