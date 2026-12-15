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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicEpisodeSplitPart
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicIncompleteBatch
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicTrashBatchInfo
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 漫画创建完整请求参数（支持批量章节、自定义剧情、分格数、阅读方向、角色锁脸、先审分镜再出图与预算上限）。
 */
data class ComicCreationRequest(
    val chapterNumbers: List<Int>,
    val customTitle: String = "",
    val customText: String = "",
    val format: ComicFormat,
    val artStyle: ComicArtStyle,
    val targetPanelCount: Int? = null,
    val rightToLeft: Boolean = false,
    val enableQualityGate: Boolean = false,
    val selectedCharacterNames: List<String>? = null,
    val runInBackground: Boolean = false,
    val draftOnly: Boolean = false,
    val maxBudgetCny: Double = 0.0,
    val seed: Long? = null,
    val aspectOverride: ComicPanelAspect? = null,
    val splitUltraLongChapters: Boolean = true
)

/**
 * 纯函数：按创建页当前选择生成与提交任务完全一致的分话视图。
 * 已有章节与自定义剧情、超长拆分开关和目标格数都走同一套无损范围。
 */
fun buildComicCreationParts(
    customMode: Boolean,
    customTitle: String,
    customText: String,
    chapterTexts: List<Pair<Int, String>>,
    targetPanelCount: Int?,
    splitUltraLongChapters: Boolean
): List<ComicEpisodeSplitPart> = buildList {
    if (customMode) {
        val txt = customText.trim()
        if (txt.isNotEmpty()) {
            addAll(
                ComicScriptAdapter.splitChapterIntoEpisodes(
                    chapterNumber = 1,
                    chapterTitle = customTitle.trim().ifBlank { "自定义剧情" },
                    chapterText = txt,
                    targetPanelsPerEpisode = targetPanelCount,
                    splitUltraLongChapters = splitUltraLongChapters
                )
            )
        }
    } else {
        chapterTexts.forEach { (num, raw) ->
            val txt = raw.trim()
            if (txt.isNotEmpty()) {
                addAll(
                    ComicScriptAdapter.splitChapterIntoEpisodes(
                        chapterNumber = num,
                        chapterTitle = "第 $num 话",
                        chapterText = txt,
                        targetPanelsPerEpisode = targetPanelCount,
                        splitUltraLongChapters = splitUltraLongChapters
                    )
                )
            }
        }
    }
}

/**
 * 「小说生成漫画」创建配置弹窗（暖纸书卷风格）：
 * 1. 剧情来源切换（已有章节单选/多选批量勾选 vs 粘贴自定义剧情）
 * 2. 漫画形态（竖屏条漫 / 传统页漫，页漫支持 LTR/RTL 阅读方向切换）
 * 3. 漫画画风（2 列暖纸卡片网格）
 * 4. 目标分格数（自动 / 6格 / 8格 / 12格 / 16格）
 * 5. 出场参考角色锁脸（有可用角色时展示，默认全选）
 * 6. AI 画质门禁自动质检开关
 */
@Composable
fun ComicCreationDialog(
    projectTitle: String,
    availableChapterNumbers: List<Int>,
    onDismiss: () -> Unit,
    onConfirm: (chapterNumber: Int, format: ComicFormat, artStyle: ComicArtStyle) -> Unit,
    availableCharacterNames: List<String> = emptyList(),
    incompleteBatches: List<ComicIncompleteBatch> = emptyList(),
    loadTrash: () -> List<ComicTrashBatchInfo> = { emptyList() },
    onRestoreBatch: (String) -> Unit = {},
    onImportEditableBundle: (() -> Unit)? = null,
    onBackupEditableBundle: (() -> Unit)? = null,
    onResumeIncompleteBatch: ((ComicIncompleteBatch, Boolean) -> Unit)? = null,
    onDiscardIncompleteBatch: ((ComicIncompleteBatch) -> Unit)? = null,
    onConfirmRequest: (suspend (ComicCreationRequest) -> Unit)? = null,
    chapterTextPreviewProvider: (Int) -> String = { "" },
    estimatedImageCostPerPanelCny: Double = 0.15,
    onOpenComicBible: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val submission = remember { ComicFormSubmission() }
    // The caller keys the entire dialog by session and project, including same-title projects.
    var trashResult by remember { mutableStateOf<Result<List<ComicTrashBatchInfo>>?>(null) }
    LaunchedEffect(Unit) {
        trashResult = runCatchingCancellable { withContext(Dispatchers.IO) { loadTrash() } }
    }
    val trash = trashResult?.getOrNull().orEmpty()
    val trashError = trashResult?.exceptionOrNull()?.let { "读取漫画回收站失败：${it.message.orEmpty()}" }
    val chapterOptions = remember(availableChapterNumbers) {
        availableChapterNumbers.distinct().sorted()
    }
    val characterOptions = remember(availableCharacterNames) {
        availableCharacterNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    var sourceMode by remember(chapterOptions.isEmpty()) { mutableStateOf(if (chapterOptions.isEmpty()) ComicSourceMode.CUSTOM_STORY else ComicSourceMode.EXISTING_CHAPTERS) }
    var selectedChapters by remember(chapterOptions) { mutableStateOf(chapterOptions.take(1).toSet()) }
    var customTitle by remember { mutableStateOf("") }
    var customText by remember { mutableStateOf("") }
    var selectedFormat by remember { mutableStateOf(ComicFormat.WEBTOON_STRIP) }
    var rightToLeft by remember { mutableStateOf(false) }
    var selectedStyle by remember { mutableStateOf(ComicArtStyle.entries.first()) }
    var targetPanelCount by remember { mutableStateOf<Int?>(null) }
    var selectedCharacterSet by remember(characterOptions) { mutableStateOf(characterOptions.toSet()) }
    var enableQualityGate by remember { mutableStateOf(false) }
    var runInBackground by remember { mutableStateOf(false) }
    var draftOnly by remember { mutableStateOf(false) }
    var maxBudgetCny by remember { mutableDoubleStateOf(0.0) }
    var seedInput by remember { mutableStateOf("") }
    var aspectOverride by remember { mutableStateOf<ComicPanelAspect?>(ComicPanelAspect.WIDE_16_9) }
    var splitUltraLongChapters by remember { mutableStateOf(true) }

    val sortedSelectedChapters = remember(selectedChapters) { selectedChapters.sorted() }
    val previewTexts = remember(sourceMode, sortedSelectedChapters, chapterTextPreviewProvider) {
        if (sourceMode == ComicSourceMode.CUSTOM_STORY) {
            emptyList()
        } else {
            sortedSelectedChapters.map { num -> num to chapterTextPreviewProvider(num) }
        }
    }
    val creationParts = remember(
        sourceMode, customTitle, customText, previewTexts, targetPanelCount, splitUltraLongChapters
    ) {
        buildComicCreationParts(
            customMode = sourceMode == ComicSourceMode.CUSTOM_STORY,
            customTitle = customTitle,
            customText = customText,
            chapterTexts = previewTexts,
            targetPanelCount = targetPanelCount,
            splitUltraLongChapters = splitUltraLongChapters
        )
    }
    val splitPreviewParts = remember(creationParts) { creationParts.filter { it.subEpisodeTotal > 1 } }
    val estimatedCreationPanels = remember(creationParts) { creationParts.sumOf { it.estimatedPanels } }
    // The legacy single-chapter callback has no preview provider. For batch submission never
    // invent a fallback price or silently omit a selected chapter whose text is unavailable.
    val missingText = onConfirmRequest != null && previewTexts.any { (_, raw) -> raw.isBlank() }
    val estimatedCreationCostCny = if (draftOnly) 0.0 else
        estimatedCreationPanels.coerceAtLeast(0) * estimatedImageCostPerPanelCny.coerceAtLeast(0.0)
    val isConfirmEnabled = when (sourceMode) {
        ComicSourceMode.EXISTING_CHAPTERS -> sortedSelectedChapters.isNotEmpty() && !missingText
        ComicSourceMode.CUSTOM_STORY -> customText.trim().isNotEmpty() && onConfirmRequest != null
    }

    val confirmButtonText = when {
        missingText -> "所选章节缺少正文或摘要"
        draftOnly && isConfirmEnabled ->
            "仅编排分镜草稿（0生图费）"
        runInBackground && isConfirmEnabled ->
            if (sortedSelectedChapters.size > 1) "加入后台批量生成 (${sortedSelectedChapters.size} 章)" else "加入后台生成漫画队列"
        sourceMode == ComicSourceMode.CUSTOM_STORY -> "确认生成自定义剧情漫画"
        sortedSelectedChapters.size > 1 -> "批量生成 ${sortedSelectedChapters.size} 章漫画"
        sortedSelectedChapters.isEmpty() -> "请选择章节"
        else -> "确认生成第 ${sortedSelectedChapters.first()} 章漫画"
    }

    StudioBottomSheet(onDismiss = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth().imePadding(),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 顶栏标题
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "小说生成漫画",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = projectTitle.ifBlank { "新建漫画章节" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 中间配置滚动区
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    ComicCreationRecoverySection(
                        onImportEditableBundle = onImportEditableBundle,
                        onBackupEditableBundle = onBackupEditableBundle,
                        trash = trash,
                        onRestoreBatch = onRestoreBatch,
                        incompleteBatches = incompleteBatches,
                        onResumeIncompleteBatch = onResumeIncompleteBatch,
                        onDiscardIncompleteBatch = onDiscardIncompleteBatch
                    )

                    ComicCreationSourceSection(
                        sourceMode = sourceMode,
                        onSourceModeChange = { sourceMode = it },
                        chapterOptions = chapterOptions,
                        selectedChapters = selectedChapters,
                        onSelectedChaptersChange = { selectedChapters = it },
                        sortedSelectedChapters = sortedSelectedChapters,
                        customTitle = customTitle,
                        onCustomTitleChange = { customTitle = it },
                        customText = customText,
                        onCustomTextChange = { customText = it }
                    )

                    ComicCreationFormatSection(
                        selectedFormat = selectedFormat,
                        onSelectedFormatChange = { selectedFormat = it },
                        rightToLeft = rightToLeft,
                        onRightToLeftChange = { rightToLeft = it }
                    )

                    ComicCreationArtStyleSection(
                        selectedStyle = selectedStyle,
                        onSelectedStyleChange = { selectedStyle = it }
                    )

                    ComicCreationPanelCountSection(
                        targetPanelCount = targetPanelCount,
                        onTargetPanelCountChange = { targetPanelCount = it }
                    )

                    ComicCreationCharactersSection(
                        characterOptions = characterOptions,
                        selectedCharacterSet = selectedCharacterSet,
                        onSelectedCharacterSetChange = { selectedCharacterSet = it }
                    )

                    val qualityGateStep = if (characterOptions.isNotEmpty()) "6" else "5"
                    ComicCreationQualityAndAdvancedSection(
                        qualityGateStep = qualityGateStep,
                        enableQualityGate = enableQualityGate,
                        onEnableQualityGateChange = { enableQualityGate = it },
                        onConfirmRequestPresent = onConfirmRequest != null,
                        splitPreviewParts = splitPreviewParts,
                        aspectOverride = aspectOverride,
                        onAspectOverrideChange = { aspectOverride = it },
                        seedInput = seedInput,
                        onSeedInputChange = { seedInput = it },
                        onOpenComicBible = onOpenComicBible,
                        maxBudgetCny = maxBudgetCny,
                        onMaxBudgetCnyChange = { maxBudgetCny = it },
                        missingText = missingText,
                        draftOnly = draftOnly,
                        onDraftOnlyChange = { draftOnly = it },
                        estimatedCreationCostCny = estimatedCreationCostCny,
                        estimatedImageCostPerPanelCny = estimatedImageCostPerPanelCny,
                        runInBackground = runInBackground,
                        onRunInBackgroundChange = { runInBackground = it }
                    )
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                (submission.error ?: trashError)?.let {
                    Text(it, color = HuangguoColors.ErrorInk, modifier = Modifier.padding(horizontal = 16.dp))
                }
                // 底部确认生成操作条
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = "取消",
                            color = HuangguoColors.TextSecondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Button(
                        onClick = {
                            val chaptersForRequest = if (sourceMode == ComicSourceMode.EXISTING_CHAPTERS) {
                                sortedSelectedChapters
                            } else {
                                emptyList()
                            }
                            val request = ComicCreationRequest(
                                chapterNumbers = chaptersForRequest,
                                customTitle = if (sourceMode == ComicSourceMode.CUSTOM_STORY) customTitle.trim() else "",
                                customText = if (sourceMode == ComicSourceMode.CUSTOM_STORY) customText.trim() else "",
                                format = selectedFormat,
                                artStyle = selectedStyle,
                                targetPanelCount = targetPanelCount,
                                rightToLeft = selectedFormat == ComicFormat.MANGA_PAGE && rightToLeft,
                                enableQualityGate = enableQualityGate,
                                selectedCharacterNames = characterOptions.filter { it in selectedCharacterSet },
                                runInBackground = runInBackground,
                                draftOnly = draftOnly,
                                maxBudgetCny = maxBudgetCny,
                                seed = seedInput.toLongOrNull(),
                                aspectOverride = aspectOverride,
                                splitUltraLongChapters = splitUltraLongChapters
                            )
                            if (onConfirmRequest != null) {
                                scope.launch {
                                    submission.submit("无法准备漫画任务", { onConfirmRequest(request) }, {})
                                }
                            } else {
                                request.chapterNumbers.firstOrNull()?.let { onConfirm(it, request.format, request.artStyle) }
                            }
                        },
                        enabled = isConfirmEnabled && !submission.busy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White,
                            disabledContainerColor = HuangguoColors.SandContainer,
                            disabledContentColor = HuangguoColors.TextMuted
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Text(
                            text = if (submission.busy) "正在准备漫画…" else confirmButtonText,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
