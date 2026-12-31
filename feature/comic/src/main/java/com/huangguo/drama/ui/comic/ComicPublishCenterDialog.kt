package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.io.File
import com.huangguo.drama.comic.ComicBookPublishConfig
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicExportFormat
import com.huangguo.drama.comic.ComicImportConflictPolicy
import com.huangguo.drama.comic.ComicPreflightSeverity
import com.huangguo.drama.comic.ComicPreflightFinding
import com.huangguo.drama.comic.ComicPublishPreflightChecker
import com.huangguo.drama.comic.ComicPublishPreferencesStore
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import androidx.compose.material3.Checkbox

enum class ComicPublishBundleAction(val label: String, val subtitle: String) {
    STANDARD_PDF_CBZ("标准成品合集 (PDF / CBZ)", "带封面与完整气泡排版，兼容阅读器与发行平台"),
    WEBTOON_ZIP("导出拼接长条图 (ZIP)", "按话次和分格顺序拼接，保留气泡，按所选高度切片"),
    UNLETTERED_RAW_ZIP("无字原图包 (Unlettered ZIP)", "导出不含文字气泡的纯粹分格原图，便于后期外包嵌字"),
    LAYERED_EXPORT_ZIP("可后期分层包 (原图+气泡JSON+成品)", "内含 raw_panels/、pages/ 与 bubbles_and_chapters.json"),
    RENAMED_FLAT_ZIP("平台规范按章分格命名包", "按 ch001_p001 等标准流水号扁平命名，一键批量上传"),
    OFFLINE_HTML("离线网页包 (单文件 HTML)", "内嵌全部漫画图片，零外链浏览器直接离线阅读，支持条漫与翻页"),
    EDITABLE_PROJECT_BUNDLE("可迁移工程包 (.hgcomic.zip)", "备份全部话次和分支，含原文、草稿、候选、历史图、视觉设定与制作偏好")
}

fun comicBundleImportMessage(count: Int): String = if (count == 0) {
    "工程包不含章节，已合并可用设定并保留已有制作偏好，未启动任务"
} else "已导入 $count 话，可在作品库中查看"

/** 发行中心表单状态需在预检异步重算期间保持，避免切换旧底图授权时丢失元数据输入。 */
private class ComicPublicationFormState(projectTitle: String, chapters: List<ComicChapter>) {
    var seriesTitle by mutableStateOf(projectTitle)
    var authorName by mutableStateOf(chapters.firstOrNull { it.authorName.isNotBlank() }?.authorName.orEmpty())
    var publisher by mutableStateOf("黄果漫画工作室")
    var volumeText by mutableStateOf("1")
    var synopsis by mutableStateOf("")
    var copyrightNotice by mutableStateOf("")
    var customCoverPath by mutableStateOf("")
    var exportWidthPx by mutableIntStateOf(1080)
    var maxStripHeightPx by mutableIntStateOf(8192)
    var maxSliceBytes by mutableLongStateOf(0L)
    var compressionQuality by mutableIntStateOf(95)
    var exportFormat by mutableStateOf(ComicExportFormat.PNG)
    var allowOldImages by mutableStateOf(false)
    var exportPdf by mutableStateOf(true)
    var exportCbz by mutableStateOf(true)
    var includeCoverAndToc by mutableStateOf(true)
    var orderedChapterIds by mutableStateOf(chapters.map { it.id })
    fun moveChapter(index: Int, offset: Int) {
        val destination = index + offset
        if (destination in orderedChapterIds.indices) {
            orderedChapterIds = orderedChapterIds.toMutableList().apply { add(destination, removeAt(index)) }
        }
    }

    fun applySavedPreferences(saved: ComicBookPublishConfig) {
        if (saved.authorName.isNotBlank()) authorName = saved.authorName
        if (saved.publisher.isNotBlank()) publisher = saved.publisher
        if (saved.copyrightNotice.isNotBlank()) copyrightNotice = saved.copyrightNotice
        exportWidthPx = saved.exportWidthPx.coerceIn(480, 4096)
        maxStripHeightPx = saved.maxStripHeightPx.coerceIn(1280, 16384)
        maxSliceBytes = saved.maxSliceBytes.coerceAtLeast(0L)
        compressionQuality = saved.compressionQuality.coerceIn(50, 100)
        exportFormat = saved.exportFormat
        exportPdf = saved.exportPdf
        exportCbz = saved.exportCbz
        includeCoverAndToc = saved.includeCoverAndToc
    }

    fun publishConfig(): ComicBookPublishConfig = ComicBookPublishConfig(
        seriesTitle = seriesTitle.trim(),
        authorName = authorName.trim(),
        publisher = publisher.trim(),
        volumeNumber = volumeText.toIntOrNull()?.coerceAtLeast(1) ?: 1,
        synopsis = synopsis.trim(),
        copyrightNotice = copyrightNotice.trim(),
        customCoverPath = customCoverPath.trim(),
        exportWidthPx = exportWidthPx,
        maxStripHeightPx = maxStripHeightPx,
        maxSliceBytes = maxSliceBytes.coerceAtLeast(0L),
        compressionQuality = compressionQuality.coerceIn(50, 100),
        exportFormat = exportFormat,
        allowOldImages = allowOldImages,
        exportPdf = exportPdf,
        exportCbz = exportCbz,
        includeCoverAndToc = includeCoverAndToc,
        orderedChapterIds = orderedChapterIds
    )
}

/**
 * 发布前预检与多平台导出发行中心（Stage 3 Feature 12）。
 */
@Composable
fun ComicPublishCenterDialog(
    projectTitle: String,
    chapters: List<ComicChapter>,
    isBusy: Boolean = false,
    onDismiss: () -> Unit,
    onPickCustomCover: ((onPicked: (String) -> Unit) -> Unit)? = null,
    requireVision: () -> Boolean = { false },
    onImportEditableBundle: ((ComicImportConflictPolicy, (Result<Int>) -> Unit) -> Unit)? = null,
    exportState: ComicPublicationExportState = ComicPublicationExportState(),
    onCancelExport: () -> Unit = {},
    onOpenExport: (String) -> Unit = {},
    onShareExport: (String) -> Unit = {},
    onExportBundle: (ComicPublishBundleAction, ComicBookPublishConfig) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val projectKey = chapters.firstOrNull()?.projectId.orEmpty()
    val selectionKey = chapters.map { it.projectId to it.id }
    val formState = remember(projectTitle, selectionKey) {
        ComicPublicationFormState(projectTitle, chapters)
    }
    androidx.compose.runtime.LaunchedEffect(projectKey, formState) {
        if (projectKey.isNotBlank()) {
            val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ComicPublishPreferencesStore.load(context.filesDir, projectKey)
            }
            saved?.let(formState::applySavedPreferences)
        }
    }
    var importPolicy by remember(projectTitle, selectionKey) { mutableStateOf(ComicImportConflictPolicy.SAVE_AS_NEW_VERSION) }
    var importInProgress by remember(projectTitle, selectionKey) { mutableStateOf(false) }
    var importMessage by remember(projectTitle, selectionKey) { mutableStateOf<String?>(null) }
    var importError by remember(projectTitle, selectionKey) { mutableStateOf<String?>(null) }
    val allowOldImages = formState.allowOldImages
    val customCoverPath = formState.customCoverPath
    val exportWidthPx = formState.exportWidthPx
    val visionRequired = requireVision()
    val busy = isBusy || importInProgress || exportState.running
    ComicLibraryData(chapters, allowOldImages, visionRequired, customCoverPath, exportWidthPx, onDismiss = { if (!isBusy && !importInProgress) onDismiss() }, load = {
        ComicPublishPreflightChecker.checkChapters(
            chapters = chapters,
            allowOldImages = allowOldImages,
            requireVision = visionRequired,
            customCoverPath = customCoverPath,
            exportWidthPx = exportWidthPx
        )
    }) { findings ->
        val triggerImport: (() -> Unit)? = onImportEditableBundle?.let { callback ->
            {
                importMessage = null
                importError = null
                importInProgress = true
                try {
                    callback(importPolicy) { result ->
                        importInProgress = false
                        result.onSuccess { count ->
                            importMessage = comicBundleImportMessage(count)
                            importError = null
                        }.onFailure { err ->
                            importMessage = null
                            importError = err.message?.takeIf { it.isNotBlank() } ?: "导入工程包失败"
                        }
                    }
                } catch (err: Exception) {
                    importInProgress = false
                    importError = err.message?.takeIf { it.isNotBlank() } ?: "导入工程包失败"
                }
            }
        }
        ComicPublicationOptions(
            projectTitle = projectTitle,
            chapters = chapters,
            findings = findings,
            isBusy = isBusy,
            onDismiss = onDismiss,
            onPickCustomCover = onPickCustomCover,
            onExportBundle = { action, config ->
                if (projectKey.isNotBlank()) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { ComicPublishPreferencesStore.save(context.filesDir, projectKey, config) }
                    }
                }
                onExportBundle(action, config)
            },
            formState = formState,
            importPolicy = importPolicy,
            onImportPolicyChange = { importPolicy = it },
            importInProgress = importInProgress,
            importMessage = importMessage,
            importError = importError,
            onImportEditableBundle = triggerImport,
            exportState = exportState,
            onCancelExport = onCancelExport,
            onOpenExport = onOpenExport,
            onShareExport = onShareExport
        )
    }
}

@Composable
private fun ComicPublicationOptions(
    projectTitle: String,
    chapters: List<ComicChapter>,
    findings: List<ComicPreflightFinding>,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onPickCustomCover: ((onPicked: (String) -> Unit) -> Unit)?,
    onExportBundle: (ComicPublishBundleAction, ComicBookPublishConfig) -> Unit,
    formState: ComicPublicationFormState,
    importPolicy: ComicImportConflictPolicy,
    onImportPolicyChange: (ComicImportConflictPolicy) -> Unit,
    importInProgress: Boolean,
    importMessage: String?,
    importError: String?,
    onImportEditableBundle: (() -> Unit)?,
    exportState: ComicPublicationExportState,
    onCancelExport: () -> Unit,
    onOpenExport: (String) -> Unit,
    onShareExport: (String) -> Unit
) {
    val busy = isBusy || importInProgress || exportState.running
    val allowOldImages = formState.allowOldImages
    val hasBlockingErrors = findings.any { it.severity == ComicPreflightSeverity.ERROR }
    val publishConfig = formState.publishConfig()

    StudioBottomSheet(onDismiss = { if (!isBusy && !importInProgress) onDismiss() }) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 690.dp)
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
                            text = "发布预检与多平台导出中心",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "已选 ${chapters.size} 话 · ${chapters.sumOf { it.panels.size }} 格",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(enabled = !isBusy && !importInProgress, onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = HuangguoColors.TextSecondary)
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (exportState.running || exportState.message.isNotBlank() || exportState.error != null || exportState.files.isNotEmpty()) {
                        item {
                            Column(
                                modifier = Modifier.fillMaxWidth().testTag("comic_publication_status")
                                    .background(HuangguoColors.SurfaceCard, RoundedCornerShape(14.dp)).padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (exportState.running) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                if (exportState.message.isNotBlank()) {
                                    Text(exportState.message, color = HuangguoColors.TextPrimary, fontSize = 12.sp)
                                }
                                exportState.error?.let { error ->
                                    Text(error, color = HuangguoColors.ErrorInk, fontSize = 12.sp)
                                }
                                if (exportState.running) {
                                    TextButton(onClick = onCancelExport, modifier = Modifier.testTag("comic_publication_cancel")) {
                                        Text("取消导出")
                                    }
                                }
                                exportState.files.forEach { path ->
                                    Text(File(path).name, color = HuangguoColors.TextPrimary, fontSize = 12.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(enabled = !busy, onClick = { onOpenExport(path) }) { Text("打开产物") }
                                        OutlinedButton(enabled = !busy, onClick = { onShareExport(path) }) { Text("分享产物") }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("标准合集格式与装订顺序", fontWeight = FontWeight.Bold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(modifier = Modifier.testTag("comic_publish_pdf"), checked = formState.exportPdf, enabled = !busy,
                                    onCheckedChange = { formState.exportPdf = it })
                                Text("PDF")
                                Checkbox(modifier = Modifier.testTag("comic_publish_cbz"), checked = formState.exportCbz, enabled = !busy,
                                    onCheckedChange = { formState.exportCbz = it })
                                Text("CBZ")
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(modifier = Modifier.testTag("comic_publish_cover_toc"), checked = formState.includeCoverAndToc, enabled = !busy,
                                    onCheckedChange = { formState.includeCoverAndToc = it })
                                Text("附带单行本封面与目录页")
                            }
                            if (!formState.exportPdf && !formState.exportCbz) {
                                Text("请至少选择 PDF 或 CBZ", color = HuangguoColors.ErrorInk)
                            }
                            formState.orderedChapterIds.forEachIndexed { index, id ->
                                val selectedChapter = chapters.firstOrNull { it.id == id } ?: return@forEachIndexed
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("第 ${selectedChapter.chapterNumber} 话 · ${selectedChapter.title}",
                                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    TextButton(modifier = Modifier.testTag("comic_publish_up_$id"), enabled = !busy && index > 0,
                                        onClick = { formState.moveChapter(index, -1) }) { Text("上移") }
                                    TextButton(modifier = Modifier.testTag("comic_publish_down_$id"), enabled = !busy && index < formState.orderedChapterIds.lastIndex,
                                        onClick = { formState.moveChapter(index, 1) }) { Text("下移") }
                                }
                            }
                        }
                    }
                    // 1. 发布前质检结果
                    item {
                        if (findings.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(HuangguoColors.SuccessSoftBg)
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = HuangguoColors.EmeraldDone)
                                Text("全部发行前校验均已通过（无缺图、重复图或方向冲突）！", color = HuangguoColors.EmeraldDone, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (hasBlockingErrors) HuangguoColors.ErrorSoftBg else HuangguoColors.WarningSoftBg)
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(
                                        Icons.Rounded.Warning,
                                        contentDescription = null,
                                        tint = if (hasBlockingErrors) HuangguoColors.ErrorInk else HuangguoColors.MangoGold,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "发布预检发现 ${findings.size} 项提示：",
                                        color = if (hasBlockingErrors) HuangguoColors.ErrorInk else HuangguoColors.MangoGold,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                findings.forEach { finding ->
                                    Text(
                                        text = "[${finding.severity.label}] ${finding.message}",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 11.5.sp
                                    )
                                }
                                if (findings.any { it.code == "PENDING_REDRAW_PROMPT" }) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        androidx.compose.material3.Checkbox(checked = allowOldImages, onCheckedChange = { formState.allowOldImages = it }, enabled = !busy)
                                        Text("本次允许待重绘分格沿用旧底图，仍须通过其他检查", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    // 2. 书籍元数据
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("发行元数据与 ComicInfo.xml", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = HuangguoColors.TextPrimary)
                            OutlinedTextField(value = formState.seriesTitle, onValueChange = { formState.seriesTitle = it }, label = { Text("系列名 / 书名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedTextField(value = formState.authorName, onValueChange = { formState.authorName = it }, label = { Text("作者署名") }, singleLine = true, modifier = Modifier.weight(1f))
                                OutlinedTextField(value = formState.volumeText, onValueChange = { formState.volumeText = it.filter { c -> c.isDigit() } }, label = { Text("卷号") }, singleLine = true, modifier = Modifier.weight(0.5f))
                            }
                            OutlinedTextField(value = formState.publisher, onValueChange = { formState.publisher = it }, label = { Text("出品方 / 工作室") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(value = formState.synopsis, onValueChange = { formState.synopsis = it }, label = { Text("作品简介（写入 ComicInfo）") }, maxLines = 3, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(value = formState.copyrightNotice, onValueChange = { formState.copyrightNotice = it }, label = { Text("版权声明") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            if (formState.customCoverPath.isNotBlank()) {
                                ComicAsyncImage(
                                    model = resolveComicImageModel(formState.customCoverPath),
                                    contentDescription = "自定义封面预览",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(96.dp, 128.dp).clip(RoundedCornerShape(8.dp))
                                )
                            }
                            if (onPickCustomCover != null) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(enabled = !busy, onClick = { onPickCustomCover { formState.customCoverPath = it.trim().removePrefix("file://") } }) {
                                        Text(if (formState.customCoverPath.isBlank()) "选择相册独立封面" else "更换封面图 ✓", fontSize = 12.sp)
                                    }
                                    if (formState.customCoverPath.isNotBlank()) {
                                        TextButton(enabled = !busy, onClick = { formState.customCoverPath = "" }) {
                                            Text("清除封面", color = HuangguoColors.CrimsonHot, fontSize = 11.5.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 3. 分辨率与切片配置
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("平台规格参数", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = HuangguoColors.TextPrimary)
                                Spacer(modifier = Modifier.weight(1f))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(HuangguoColors.AccentSoftBg)
                                        .border(1.dp, HuangguoColors.MangoGold, RoundedCornerShape(999.dp))
                                        .clickable(enabled = !busy) {
                                            formState.exportWidthPx = 800
                                            formState.exportFormat = ComicExportFormat.JPEG
                                            formState.maxStripHeightPx = 8192
                                            formState.maxSliceBytes = 2_000_000L
                                            formState.compressionQuality = 90
                                        }
                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                ) {
                                    Text("顶通预设", color = HuangguoColors.MangoGold, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("宽度:", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                listOf(800, 1080, 1280, 1440).forEach { w ->
                                    val active = formState.exportWidthPx == w
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                            .clickable(enabled = !busy) { formState.exportWidthPx = w }
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    ) {
                                        Text("${w}px", color = if (active) Color.White else HuangguoColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                ComicExportFormat.entries.forEach { fmt ->
                                    val active = formState.exportFormat == fmt
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                            .clickable(enabled = !busy) { formState.exportFormat = fmt }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(fmt.extension.uppercase(), color = if (active) Color.White else HuangguoColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("条漫长图单段限高:", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                listOf(listOf(1280, 2048, 4096, 6144), listOf(8192, 12288, 16384)).forEach { rowHeights ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        rowHeights.forEach { h ->
                                            val active = formState.maxStripHeightPx == h
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                                    .clickable(enabled = !busy) { formState.maxStripHeightPx = h }
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                            ) {
                                                Text("${h}px", color = if (active) Color.White else HuangguoColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("图片压缩质量:", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                listOf(80, 90, 95, 100).forEach { q ->
                                    val active = formState.compressionQuality == q
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                            .clickable(enabled = !busy) { formState.compressionQuality = q }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text("${q}%", color = if (active) Color.White else HuangguoColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                Text(
                                    "仅影响 JPG/WebP 导出体积",
                                    fontSize = 10.5.sp,
                                    color = HuangguoColors.TextMuted
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("切片上限:", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                listOf(0L to "不限", 2_000_000L to "2MB", 5_000_000L to "5MB").forEach { (limitBytes, label) ->
                                    val active = formState.maxSliceBytes == limitBytes
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                            .clickable(enabled = !busy) { formState.maxSliceBytes = limitBytes }
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    ) {
                                        Text(label, color = if (active) Color.White else HuangguoColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                Text(
                                    "超限自动压质量",
                                    fontSize = 10.5.sp,
                                    color = HuangguoColors.TextMuted
                                )
                            }
                        }
                    }

                    // 4. 多形态导出按钮组
                    val hasMixedDirections = findings.any { it.code == "MIXED_READING_DIRECTION" }
                    items(ComicPublishBundleAction.entries) { action ->
                        val allowAction = !busy &&
                            (action == ComicPublishBundleAction.EDITABLE_PROJECT_BUNDLE ||
                                (!hasBlockingErrors && !(action == ComicPublishBundleAction.STANDARD_PDF_CBZ && hasMixedDirections) &&
                                    (action != ComicPublishBundleAction.STANDARD_PDF_CBZ || formState.exportPdf || formState.exportCbz)))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(20.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(action.label, color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                val subtitle = if (action == ComicPublishBundleAction.STANDARD_PDF_CBZ && hasMixedDirections) {
                                    "当前选中话次混用 LTR/RTL 阅读方向，合集导出需先统一阅读方向"
                                } else {
                                    action.subtitle
                                }
                                Text(subtitle, color = if (action == ComicPublishBundleAction.STANDARD_PDF_CBZ && hasMixedDirections) HuangguoColors.ErrorInk else HuangguoColors.TextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Button(
                                modifier = Modifier.testTag("comic_publish_export_${action.name}"),
                                onClick = { onExportBundle(action, publishConfig) },
                                enabled = allowAction,
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("导出", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // 5. 真实可迁移工程包导入入口（冲突策略与结果状态在预检重算期间保持）
                    if (onImportEditableBundle != null) {
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("导入可迁移工程包 (.hgcomic.zip)", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = HuangguoColors.TextPrimary)
                                Text(
                                    "导入到当前项目，保留已有角色、场景和制作偏好。导入不会启动生成任务。",
                                    fontSize = 11.sp,
                                    color = HuangguoColors.TextMuted
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ComicImportConflictPolicy.entries.forEach { policy ->
                                        val active = importPolicy == policy
                                        val label = when (policy) {
                                            ComicImportConflictPolicy.SAVE_AS_NEW_VERSION -> "冲突另存新版本"
                                            ComicImportConflictPolicy.FAIL -> "冲突立即中止"
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                                .clickable(enabled = !busy) { onImportPolicyChange(policy) }
                                                .padding(horizontal = 9.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                label,
                                                color = if (active) Color.White else HuangguoColors.TextPrimary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                                Text(
                                    when (importPolicy) {
                                        ComicImportConflictPolicy.SAVE_AS_NEW_VERSION ->
                                            "遇到同话次或同槽位时保留现有稿件，导入稿自动另存为独立非主版本。"
                                        ComicImportConflictPolicy.FAIL ->
                                            "遇到同话次或同槽位时立即中止，不写入任何章节或素材。"
                                    },
                                    fontSize = 11.sp,
                                    color = HuangguoColors.TextMuted
                                )
                                importMessage?.let { msg ->
                                    Text(msg, color = HuangguoColors.EmeraldDone, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                                importError?.let { err ->
                                    Text(err, color = HuangguoColors.ErrorInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                                Button(
                                    onClick = onImportEditableBundle,
                                    enabled = !busy,
                                    shape = RoundedCornerShape(999.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        if (importInProgress) "正在导入工程包…" else "选择工程包导入当前工程",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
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
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(enabled = !isBusy && !importInProgress, onClick = onDismiss) { Text("关闭", color = HuangguoColors.TextSecondary) }
                }
            }
        }
    }
}
