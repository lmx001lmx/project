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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

private const val CREATION_STEP_SOURCE = 1
private const val CREATION_STEP_STYLE = 2
private const val CREATION_STEP_CONFIRM = 3

/**
 * 「小说生成漫画」创建配置弹窗（暖纸书卷风格）：
 * 三步分步创建：1 选择剧情 → 2 漫画样式 → 3 生成方式/确认。
 * - 顶部固定显示步骤进度与当前选择摘要（成本/格数同屏），底部固定提供上一步/下一步。
 * - 默认先审分镜（draftOnly = true，0 生图费）；第三步明确区分先生成分镜与直接生图。
 * - 画质门禁、画幅、Seed、预算熔断与后台队列等高级项默认收起。
 * - 恢复旧任务、回收站与工程包备份独立收纳在顶栏「恢复/备份」面板，不打断新任务流程。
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

    var currentStep by remember { mutableStateOf(CREATION_STEP_SOURCE) }
    var furthestStep by remember { mutableStateOf(CREATION_STEP_SOURCE) }
    var showRecovery by remember { mutableStateOf(false) }
    // Set synchronously on tap so a second tap before recomposition cannot start a duplicate submit.
    var submissionLocked by remember { mutableStateOf(false) }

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
    // 默认优先先审分镜：只出文字分镜草稿，不生图、0 生图费。
    var draftOnly by remember { mutableStateOf(true) }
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
    // 旧 onConfirm 回调无法承载 draftOnly 草稿语义，旧入口始终按直接生成处理。
    val effectiveDraftOnly = draftOnly && onConfirmRequest != null
    val estimatedCreationCostCny = if (effectiveDraftOnly) 0.0 else
        estimatedCreationPanels.coerceAtLeast(0) * estimatedImageCostPerPanelCny.coerceAtLeast(0.0)
    val legacyMultiSelection = onConfirmRequest == null && sortedSelectedChapters.size > 1
    val invalidSeed = currentStep == CREATION_STEP_CONFIRM && seedInput.isNotEmpty() && seedInput.toLongOrNull() == null
    val isConfirmEnabled = when (sourceMode) {
        ComicSourceMode.EXISTING_CHAPTERS -> sortedSelectedChapters.isNotEmpty() && !missingText && !legacyMultiSelection
        ComicSourceMode.CUSTOM_STORY -> customText.trim().isNotEmpty() && onConfirmRequest != null
    } && !invalidSeed
    val isSubmitting = submission.busy || submissionLocked

    val selectedChapterCount = when {
        sourceMode == ComicSourceMode.EXISTING_CHAPTERS -> sortedSelectedChapters.size
        customText.trim().isNotEmpty() -> 1
        else -> 0
    }
    val imageCostConfigured = estimatedImageCostPerPanelCny > 0.0
    val formattedCost = String.format(Locale.US, "%.2f", estimatedCreationCostCny)
    val formattedDirectCost = String.format(
        Locale.US,
        "%.2f",
        estimatedCreationPanels.coerceAtLeast(0) * estimatedImageCostPerPanelCny.coerceAtLeast(0.0)
    )

    val validationMessage = when {
        sourceMode == ComicSourceMode.EXISTING_CHAPTERS && sortedSelectedChapters.isEmpty() -> "请至少选择 1 章"
        sourceMode == ComicSourceMode.EXISTING_CHAPTERS && legacyMultiSelection -> "当前入口仅支持单章生成，请只选择 1 章"
        sourceMode == ComicSourceMode.EXISTING_CHAPTERS && missingText -> "所选章节缺少正文或摘要，请返回「1 选择剧情」重新选择"
        sourceMode == ComicSourceMode.CUSTOM_STORY && onConfirmRequest == null -> "当前入口未接入新版生成接口，暂不支持自定义剧情；请改用已有章节"
        sourceMode == ComicSourceMode.CUSTOM_STORY && customText.trim().isEmpty() -> "请在「1 选择剧情」粘贴自定义剧情正文"
        invalidSeed -> "Seed 超出有效范围，请在高级设置中修改或清空"
        else -> null
    }

    val sourceSummary = when (sourceMode) {
        ComicSourceMode.EXISTING_CHAPTERS -> when {
            sortedSelectedChapters.isEmpty() -> "尚未选择章节"
            sortedSelectedChapters.size == 1 -> "已选第 ${sortedSelectedChapters.first()} 章"
            else -> buildString {
                append("已选 ${sortedSelectedChapters.size} 章：")
                append(sortedSelectedChapters.take(3).joinToString("、") { "第 $it 章" })
                if (sortedSelectedChapters.size > 3) append(" 等")
            }
        }
        ComicSourceMode.CUSTOM_STORY -> {
            val titlePart = customTitle.trim().takeIf { it.isNotEmpty() }?.let { "「$it」" }.orEmpty()
            val textLength = customText.trim().length
            if (textLength == 0) "自定义剧情$titlePart（未填写正文）" else "自定义剧情$titlePart · $textLength 字"
        }
    }
    val panelRuleLabel = targetPanelCount?.let { "每章约 $it 格" } ?: "自动分格"
    val directionLabel = if (selectedFormat == ComicFormat.MANGA_PAGE) {
        " · ${if (rightToLeft) "RTL" else "LTR"}"
    } else {
        ""
    }
    val characterSummary = if (characterOptions.isNotEmpty()) {
        " · 锁脸 ${selectedCharacterSet.size}/${characterOptions.size}"
    } else {
        ""
    }
    val styleSummary = "${selectedFormat.label} · ${selectedStyle.label} · $panelRuleLabel$directionLabel$characterSummary"

    val costSummary = when {
        missingText -> "正文待补全"
        effectiveDraftOnly -> "生图 ¥0"
        !imageCostConfigured -> "生图价格待核价"
        else -> "生图约 ¥$formattedCost"
    }
    val costDetail = when {
        missingText -> "正文不全，暂不估价"
        effectiveDraftOnly -> "¥0 生图费（仅生成文字分镜，不调用绘图模型；AI 改编费用另计）"
        !imageCostConfigured -> "暂未取得绘图单价，提交时将核价并请求预算确认"
        else -> "预计生图约 ¥$formattedCost（AI 改编/编剧模型费用另计）"
    }
    val panelSummary = if (estimatedCreationPanels <= 0) "格数待定" else "约 $estimatedCreationPanels 格"

    val confirmTitleText = when {
        isSubmitting -> "正在准备漫画…"
        validationMessage != null -> when {
            sourceMode == ComicSourceMode.EXISTING_CHAPTERS && sortedSelectedChapters.isEmpty() -> "请选择章节"
            sourceMode == ComicSourceMode.EXISTING_CHAPTERS && legacyMultiSelection -> "请只选择 1 章"
            sourceMode == ComicSourceMode.CUSTOM_STORY && onConfirmRequest == null -> "当前入口不支持自定义剧情"
            missingText -> "所选章节缺少正文或摘要"
            invalidSeed -> "请修正 Seed"
            else -> "请先补全剧情内容"
        }
        effectiveDraftOnly -> if (runInBackground) "后台 · 先生成分镜（不生图）" else "先生成分镜（不生图）"
        else -> if (runInBackground) "后台 · 直接生成漫画" else "直接生成漫画"
    }
    val confirmMetaText = when {
        validationMessage != null -> if (invalidSeed) "Seed 需为 0–${Long.MAX_VALUE}，或留空随机" else "请在「1 选择剧情」完成剧情选择"
        effectiveDraftOnly -> "$selectedChapterCount 章 · 约 $estimatedCreationPanels 格 · 0 生图费"
        !imageCostConfigured -> "$selectedChapterCount 章 · 约 $estimatedCreationPanels 格 · 生图价格待核价"
        else -> "$selectedChapterCount 章 · 约 $estimatedCreationPanels 格 · 预计 ¥$formattedCost"
    }

    val qualityGateStep = if (characterOptions.isNotEmpty()) "6" else "5"

    val recoveryBadgeCount = incompleteBatches.size + trash.size
    val hasRecoveryContent = onImportEditableBundle != null ||
        onBackupEditableBundle != null ||
        trash.isNotEmpty() ||
        incompleteBatches.isNotEmpty() ||
        trashError != null
    val recoveryButtonText = when {
        showRecovery -> "返回创建"
        recoveryBadgeCount > 0 -> "恢复/备份($recoveryBadgeCount)"
        else -> "恢复/备份"
    }

    val stepsScrollState = rememberScrollState()
    LaunchedEffect(currentStep) {
        stepsScrollState.scrollTo(0)
    }

    val submitCreation: () -> Unit = submit@{
        if (!isConfirmEnabled || submission.busy || submissionLocked) return@submit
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
            draftOnly = effectiveDraftOnly,
            maxBudgetCny = maxBudgetCny,
            seed = seedInput.toLongOrNull(),
            aspectOverride = aspectOverride,
            splitUltraLongChapters = splitUltraLongChapters
        )
        if (onConfirmRequest != null) {
            submissionLocked = true
            scope.launch {
                submission.submit("无法准备漫画任务", { onConfirmRequest(request) }, {})
                if (submission.error != null) submissionLocked = false
            }
        } else {
            val chapterNumber = request.chapterNumbers.firstOrNull()
            if (chapterNumber == null) {
                submissionLocked = false
            } else {
                submissionLocked = true
                onConfirm(chapterNumber, request.format, request.artStyle)
            }
        }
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
                // 顶栏标题 + 独立的「恢复/备份」入口（不占用新建任务步骤）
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
                    if (showRecovery || hasRecoveryContent) {
                        TextButton(
                            onClick = { showRecovery = !showRecovery },
                            enabled = !isSubmitting,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = recoveryButtonText,
                                color = when {
                                    !isSubmitting && (showRecovery || recoveryBadgeCount > 0) -> HuangguoColors.MangoGold
                                    else -> HuangguoColors.TextSecondary
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                if (showRecovery) {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "恢复旧任务 / 回收站 / 工程包备份",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "与新建任务隔离；返回后当前步骤与已填写内容都会保留。",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp,
                            lineHeight = 15.5.sp
                        )
                        trashError?.let {
                            Text(
                                text = it,
                                color = HuangguoColors.ErrorInk,
                                fontSize = 12.sp
                            )
                        }
                        ComicCreationRecoverySection(
                            onImportEditableBundle = onImportEditableBundle,
                            onBackupEditableBundle = onBackupEditableBundle,
                            trash = trash,
                            onRestoreBatch = onRestoreBatch,
                            incompleteBatches = incompleteBatches,
                            onResumeIncompleteBatch = onResumeIncompleteBatch,
                            onDiscardIncompleteBatch = onDiscardIncompleteBatch
                        )
                    }
                    HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { showRecovery = false }) {
                            Text(
                                text = "返回创建流程",
                                color = HuangguoColors.MangoGold,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                    // 顶部固定步骤进度与当前选择摘要：进度、成本、下一步同屏可见
                    ComicCreationStepProgress(
                        currentStep = currentStep,
                        furthestStep = furthestStep,
                        canJumpForward = isConfirmEnabled,
                        onStepClick = { target ->
                            if (target in CREATION_STEP_SOURCE..CREATION_STEP_CONFIRM &&
                                target != currentStep &&
                                target <= furthestStep &&
                                (target < currentStep || isConfirmEnabled)
                            ) {
                                currentStep = target
                            }
                        }
                    )
                    ComicCreationSummaryStrip(
                        sourceSummary = sourceSummary,
                        styleSummary = styleSummary,
                        costSummary = costSummary,
                        panelSummary = panelSummary,
                        highlightCost = isConfirmEnabled
                    )

                    HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                    // 当前步骤内容滚动区
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(stepsScrollState)
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        when (currentStep) {
                            CREATION_STEP_SOURCE -> {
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
                            }

                            CREATION_STEP_STYLE -> {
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
                            }

                            else -> {
                                // 生成方式：明确区分「先生成分镜（不生图）」与直接生图
                                Text(
                                    text = "选择生成方式",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                ComicCreationModeCard(
                                    title = "先生成分镜（不生图）",
                                    badge = if (onConfirmRequest != null) "默认 · 0 生图费" else "当前不可用",
                                    subtitle = if (onConfirmRequest != null) {
                                        "只编排文字分镜与对白供审阅，确认后再挑选分格出图，不调用绘图模型。"
                                    } else {
                                        "当前入口仅支持直接生成；使用新版生成入口可先审分镜再出图。"
                                    },
                                    selected = effectiveDraftOnly,
                                    enabled = onConfirmRequest != null,
                                    onClick = { draftOnly = true }
                                )
                                ComicCreationModeCard(
                                    title = "直接生成漫画",
                                    badge = if (imageCostConfigured) "生图约 ¥$formattedDirectCost" else "提交时核价",
                                    subtitle = if (runInBackground) {
                                        "按当前样式直接生成全部分格图片，并交由后台队列继续执行（支持断点续跑）。"
                                    } else {
                                        "按当前样式直接生成全部分格图片，适合一次成稿；生成后仍可在阅读器继续精修。"
                                    },
                                    selected = !effectiveDraftOnly,
                                    enabled = true,
                                    onClick = { draftOnly = false }
                                )
                                if (onConfirmRequest == null) {
                                    Text(
                                        text = "当前入口使用旧版章节接口，无法保存「先审分镜」草稿；确认后会直接生成。",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp
                                    )
                                }

                                // 确认摘要：所选剧情、样式、格数、成本与执行方式一屏核对
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(HuangguoColors.InsetSurface)
                                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Text(
                                        text = "确认摘要",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    ComicCreationSummaryRow(label = "剧情", value = sourceSummary)
                                    ComicCreationSummaryRow(label = "样式", value = styleSummary)
                                    if (characterOptions.isNotEmpty()) {
                                        ComicCreationSummaryRow(
                                            label = "角色锁脸",
                                            value = "已选 ${selectedCharacterSet.size}/${characterOptions.size} 位角色"
                                        )
                                    }
                                    ComicCreationSummaryRow(
                                        label = "分镜计划",
                                        value = if (effectiveDraftOnly) {
                                            "先生成分镜（不生图） · 约 $estimatedCreationPanels 格"
                                        } else {
                                            "直接生图 · 约 $estimatedCreationPanels 格"
                                        }
                                    )
                                    if (onConfirmRequest != null && splitPreviewParts.isNotEmpty()) {
                                        ComicCreationSummaryRow(
                                            label = "超长拆分",
                                            value = "检测到超长章节，自动无损拆分为 ${splitPreviewParts.size} 个分段（零截断）"
                                        )
                                    }
                                    ComicCreationSummaryRow(
                                        label = "预计成本",
                                        value = costDetail,
                                        highlight = true
                                    )
                                    if (maxBudgetCny > 0.0) {
                                        ComicCreationSummaryRow(
                                            label = "预算熔断",
                                            value = "达到 ¥${maxBudgetCny.toString().removeSuffix(".0")} 时暂停并等待确认"
                                        )
                                    }
                                    if (runInBackground) {
                                        ComicCreationSummaryRow(
                                            label = "执行方式",
                                            value = "后台队列（可切出，支持断点续跑与队列管理）"
                                        )
                                    }
                                }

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
                                    draftOnly = effectiveDraftOnly,
                                    onDraftOnlyChange = { draftOnly = it },
                                    estimatedCreationCostCny = estimatedCreationCostCny,
                                    estimatedImageCostPerPanelCny = estimatedImageCostPerPanelCny,
                                    runInBackground = runInBackground,
                                    onRunInBackgroundChange = { runInBackground = it },
                                    characterOptions = characterOptions,
                                    selectedCharacterSet = selectedCharacterSet,
                                    onSelectedCharacterSetChange = { selectedCharacterSet = it },
                                    splitUltraLongChapters = splitUltraLongChapters,
                                    onSplitUltraLongChaptersChange = { splitUltraLongChapters = it },
                                    showGenerationControls = false
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                    submission.error?.let {
                        Text(
                            text = it,
                            color = HuangguoColors.ErrorInk,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)
                        )
                    }
                    validationMessage?.let { hint ->
                        Text(
                            text = hint,
                            color = if (missingText) HuangguoColors.ErrorInk else HuangguoColors.TextMuted,
                            fontSize = 11.5.sp,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = if (submission.error != null) 4.dp else 8.dp)
                        )
                    }

                    // 底部操作条：上一步 / 下一步 / 确认（主按钮显示章节数、格数与成本）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (currentStep > CREATION_STEP_SOURCE) {
                            TextButton(
                                onClick = { if (currentStep > CREATION_STEP_SOURCE) currentStep -= 1 },
                                enabled = !isSubmitting
                            ) {
                                Text(
                                    text = "上一步",
                                    color = if (isSubmitting) HuangguoColors.TextMuted else HuangguoColors.TextSecondary,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        } else {
                            TextButton(onClick = onDismiss) {
                                Text(
                                    text = "取消",
                                    color = HuangguoColors.TextSecondary,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        when (currentStep) {
                            CREATION_STEP_SOURCE -> {
                                Button(
                                    onClick = {
                                        if (isConfirmEnabled) {
                                            currentStep = CREATION_STEP_STYLE
                                            if (furthestStep < CREATION_STEP_STYLE) furthestStep = CREATION_STEP_STYLE
                                        }
                                    },
                                    enabled = isConfirmEnabled,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(999.dp),
                                    colors = creationPrimaryButtonColors(),
                                    contentPadding = PaddingValues(vertical = 11.dp)
                                ) {
                                    Text(
                                        text = "下一步：漫画样式",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            CREATION_STEP_STYLE -> {
                                Button(
                                    onClick = {
                                        if (isConfirmEnabled) {
                                            currentStep = CREATION_STEP_CONFIRM
                                            if (furthestStep < CREATION_STEP_CONFIRM) furthestStep = CREATION_STEP_CONFIRM
                                        }
                                    },
                                    enabled = isConfirmEnabled,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(999.dp),
                                    colors = creationPrimaryButtonColors(),
                                    contentPadding = PaddingValues(vertical = 11.dp)
                                ) {
                                    Text(
                                        text = "下一步：生成方式与确认",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            else -> {
                                Button(
                                    onClick = submitCreation,
                                    enabled = isConfirmEnabled && !isSubmitting,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(999.dp),
                                    colors = creationPrimaryButtonColors(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(1.dp)
                                    ) {
                                        Text(
                                            text = confirmTitleText,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = confirmMetaText,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (isConfirmEnabled && !isSubmitting) {
                                                Color.White.copy(alpha = 0.92f)
                                            } else {
                                                HuangguoColors.TextMuted
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun creationPrimaryButtonColors() = ButtonDefaults.buttonColors(
    containerColor = HuangguoColors.MangoGold,
    contentColor = Color.White,
    disabledContainerColor = HuangguoColors.SandContainer,
    disabledContentColor = HuangguoColors.TextMuted
)

@Composable
private fun ComicCreationStepProgress(
    currentStep: Int,
    furthestStep: Int,
    canJumpForward: Boolean,
    onStepClick: (Int) -> Unit
) {
    val steps = listOf(
        CREATION_STEP_SOURCE to "1 选择剧情",
        CREATION_STEP_STYLE to "2 漫画样式",
        CREATION_STEP_CONFIRM to "3 生成方式/确认"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        steps.forEach { (step, label) ->
            val active = step == currentStep
            val completed = step < currentStep
            val reachable = step <= furthestStep && (step <= currentStep || canJumpForward)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (active) HuangguoColors.AccentSoftBg else Color.Transparent)
                    .border(
                        width = if (active) 1.dp else 0.dp,
                        color = if (active) HuangguoColors.MangoGold else Color.Transparent,
                        shape = RoundedCornerShape(999.dp)
                    )
                    .clickable(enabled = step != currentStep && reachable) { onStepClick(step) }
                    .padding(horizontal = 4.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = when {
                        active -> HuangguoColors.MangoGold
                        completed -> HuangguoColors.EmeraldDone
                        else -> HuangguoColors.TextMuted
                    },
                    fontSize = 10.5.sp,
                    fontWeight = when {
                        active -> FontWeight.Bold
                        completed -> FontWeight.SemiBold
                        else -> FontWeight.Medium
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun ComicCreationSummaryStrip(
    sourceSummary: String,
    styleSummary: String,
    costSummary: String,
    panelSummary: String,
    highlightCost: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = "当前选择",
                        color = HuangguoColors.MangoGold,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                Text(
                    text = sourceSummary,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                text = styleSummary,
                color = HuangguoColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = costSummary,
                color = if (highlightCost) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Text(
                text = panelSummary,
                color = HuangguoColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ComicCreationModeCard(
    title: String,
    badge: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(16.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = title,
                    color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (selected) HuangguoColors.SurfaceCard else HuangguoColors.SandContainer)
                        .border(
                            width = 1.dp,
                            color = if (selected) HuangguoColors.DecisionStroke else HuangguoColors.BorderSubtle,
                            shape = RoundedCornerShape(999.dp)
                        )
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = badge,
                        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
            Text(
                text = subtitle,
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                lineHeight = 15.5.sp
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "已选中",
                tint = HuangguoColors.MangoGold,
                modifier = Modifier.size(20.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, HuangguoColors.BorderSubtle, CircleShape)
            )
        }
    }
}

@Composable
private fun ComicCreationSummaryRow(
    label: String,
    value: String,
    highlight: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(0.28f)
        )
        Text(
            text = value,
            color = if (highlight) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = if (highlight) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.weight(0.72f)
        )
    }
}
