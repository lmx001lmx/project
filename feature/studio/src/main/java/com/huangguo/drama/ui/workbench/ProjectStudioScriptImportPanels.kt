package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ChapterScriptMode
import com.huangguo.drama.domain.model.ComicAspectRatio
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.MAX_BATCH_ADAPT_CONCURRENCY
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch


internal fun parseShotTarget(text: String, allowAuto: Boolean = false): Int? {
    if (allowAuto && text.isEmpty()) return 0
    if (text.any { it !in '0'..'9' }) return null
    return text.toIntOrNull()?.takeIf { it in 1..LlmScriptGenerator.MAX_SHOTS_PER_CHAPTER }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShotTargetField(
    text: String,
    onChange: (String) -> Unit,
    enabled: Boolean,
    label: String,
    allowAuto: Boolean = false,
    presets: List<Int> = listOf(8, 12, 20)
) {
    val target = parseShotTarget(text, allowAuto)
    val range = "1～${LlmScriptGenerator.MAX_SHOTS_PER_CHAPTER}"
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text("$label（$range 镜）") },
        placeholder = { Text(if (allowAuto) "留空按正文长度估算" else "输入镜数") },
        isError = target == null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth(),
        colors = studioFieldColors()
    )
    if (target == null) Text("请输入 $range 的整数", color = HuangguoColors.WarningInk, fontSize = 11.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (allowAuto) ChipButton("自动", selected = target == 0, enabled = enabled) { onChange("") }
        presets.forEach { count ->
            ChipButton("${count}镜", selected = target == count, enabled = enabled) { onChange(count.toString()) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NovelImportAndSettingsCard(
    project: DramaProject,
    episodes: List<Episode>,
    targets: ChapterAdaptationTargets,
    checkedIds: Set<String>,
    onToggleChapter: (String) -> Unit,
    onClearSelection: () -> Unit,
    editingChapters: Boolean,
    activeAspectRatio: ComicAspectRatio,
    isGenerating: Boolean,
    isImportingNovel: Boolean,
    isImportingNovelFile: Boolean,
    isCopyingNovelFile: Boolean,
    isReadingMarkdownFile: Boolean,
    isAdaptingFaithfully: Boolean,
    isBatchAdaptingFaithfully: Boolean,
    shotCountText: String,
    onShotCountChange: (String) -> Unit,
    splitConcurrency: Int = 1,
    onSplitConcurrencyChange: (Int) -> Unit = {},
    onLaunchNovelFilePicker: () -> Unit,
    onLaunchMarkdownFilePicker: () -> Unit,
    onUpdateProjectSettings: suspend (String, String, String) -> Unit = { _, _, _ -> },
    onStatusMessage: (String) -> Unit,
    onAdaptChapterFaithfully: (episodeId: String, targetShotCount: Int, mode: ChapterScriptMode) -> Unit,
    onBatchAdaptChaptersFaithfully: (episodeIds: List<String>, targetShotCount: Int, maxConcurrency: Int) -> Unit,
    onEnqueueBackgroundBatchAdapt: ((episodeIds: List<String>, targetShotCount: Int, maxConcurrency: Int) -> Unit)?,
    onImportStoryboardMarkdown: ((String) -> Unit)?,
    onOpenQueue: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val controlsEnabled = !isAdaptingFaithfully && !editingChapters &&
        !isGenerating && !isImportingNovel && !isImportingNovelFile
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "整本小说导入 (.txt / .md / .docx / .epub)",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "自动识别章节结构，保留原著文本用于对照出片",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ChipButton(
                label = if (isImportingNovelFile || isCopyingNovelFile) "导入中..." else "导入小说文件",
                selected = true,
                enabled = !isImportingNovelFile && !isCopyingNovelFile && !isImportingNovel
            ) {
                onLaunchNovelFilePicker()
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "全书画幅",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            ComicAspectRatio.entries.forEach { ratio ->
                ChipButton(
                    label = ratio.displayName,
                    selected = activeAspectRatio == ratio
                ) {
                    scope.launch {
                        try {
                            onUpdateProjectSettings(project.id, ratio.ratio, project.storyBibleNotes)
                            onStatusMessage("已切换全书画幅：${ratio.displayName}")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onStatusMessage("切换全书画幅失败：${e.message ?: "未知错误"}")
                        }
                    }
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val safeConcurrency = splitConcurrency.coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)
            var concurrencyDraft by remember { mutableStateOf(safeConcurrency.toString()) }
            var concurrencyFocused by remember { mutableStateOf(false) }
            LaunchedEffect(safeConcurrency, concurrencyFocused) {
                if (!concurrencyFocused) concurrencyDraft = safeConcurrency.toString()
            }
            Text(
                text = "拆解线程",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp)
            )
            listOf(1, 2, 4, 6, 8).forEach { count ->
                ChipButton(
                    label = "$count",
                    selected = safeConcurrency == count,
                    enabled = controlsEnabled
                ) {
                    concurrencyDraft = count.toString()
                    onSplitConcurrencyChange(count)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ChipButton(
                    label = "−",
                    selected = false,
                    enabled = controlsEnabled && safeConcurrency > 1
                ) {
                    val next = (safeConcurrency - 1).coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)
                    concurrencyDraft = next.toString()
                    onSplitConcurrencyChange(next)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(44.dp)
                        .height(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.SurfaceElevated)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .padding(horizontal = 4.dp)
                ) {
                    BasicTextField(
                        value = concurrencyDraft,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(2)
                            if (digits.isEmpty()) {
                                concurrencyDraft = ""
                            } else {
                                val parsed = digits.toIntOrNull() ?: safeConcurrency
                                val clamped = parsed.coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)
                                concurrencyDraft = clamped.toString()
                                onSplitConcurrencyChange(clamped)
                            }
                        },
                        enabled = controlsEnabled,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        ),
                        cursorBrush = SolidColor(HuangguoColors.MangoGold),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                concurrencyDraft = safeConcurrency.toString()
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { focusState ->
                                concurrencyFocused = focusState.isFocused
                                if (!focusState.isFocused) {
                                    concurrencyDraft = safeConcurrency.toString()
                                }
                            }
                    )
                }
                ChipButton(
                    label = "+",
                    selected = false,
                    enabled = controlsEnabled && safeConcurrency < MAX_BATCH_ADAPT_CONCURRENCY
                ) {
                    val next = (safeConcurrency + 1).coerceIn(1, MAX_BATCH_ADAPT_CONCURRENCY)
                    concurrencyDraft = next.toString()
                    onSplitConcurrencyChange(next)
                }
            }
            Text(
                text = "1~$MAX_BATCH_ADAPT_CONCURRENCY",
                color = HuangguoColors.TextMuted,
                fontSize = 10.sp,
                modifier = Modifier.padding(top = 7.dp)
            )
        }
        Text(
            text = if (splitConcurrency == 1) "按章节顺序拆解，逐章承接记忆与角色状态。"
                else "并行拆解可能缺少前章最新记忆和角色状态。重视连贯性时请选择 1 线程。",
            color = if (splitConcurrency == 1) HuangguoColors.TextSecondary else HuangguoColors.WarningInk,
            fontSize = 11.sp
        )
        val single = targets.single
        val ids = targets.pendingIds
        val range = if (checkedIds.isEmpty()) "全书" else "所选"
        if (episodes.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when {
                        targets.stale -> "所选章节已变更，请清空后重新勾选"
                        checkedIds.isEmpty() -> "指定章节（可多选）· 未勾选时批量处理全书"
                        else -> "已勾选 ${checkedIds.size} 章，待拆解 ${ids.size} 章"
                    },
                    color = if (targets.stale) HuangguoColors.WarningInk else HuangguoColors.TextSecondary,
                    fontSize = 11.sp, modifier = Modifier.weight(1f)
                )
                if (checkedIds.isNotEmpty()) {
                    ChipButton("清空勾选", selected = false, enabled = controlsEnabled, onClick = onClearSelection)
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(episodes, key = { it.id }) { episode ->
                    ChipButton(
                        label = formatEpisodeDisplayTitle(episode.episodeNumber, episode.title),
                        selected = episode.id in checkedIds, enabled = controlsEnabled
                    ) { onToggleChapter(episode.id) }
                }
            }
        }
        var mode by remember(single?.id) { mutableStateOf(ChapterScriptMode.LOCKED) }
        if (single != null) {
            Text("单章拆解方式", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChapterScriptMode.entries.forEach { option ->
                    ChipButton(option.label, selected = mode == option, enabled = controlsEnabled) { mode = option }
                }
            }
            Text(when (mode) {
                ChapterScriptMode.LOCKED -> "模型只规划画面。对白和旁白逐字取自原文，漏段时停止保存。"
                ChapterScriptMode.FAITHFUL -> "保留原文对白，允许省略画面已表达的旁白。"
                ChapterScriptMode.TOPTOON_VISUAL -> "保留剧情顺序并压缩书面过渡，允许口语化对白与静音呼吸格，强化话末钩子。"
                ChapterScriptMode.CREATIVE -> "允许模型改写本章对白和旁白。导入的原文仍保留。"
                ChapterScriptMode.LOCAL -> "不调用模型，按原文生成分镜草稿。请核对画面和说话人。"
            }, color = HuangguoColors.TextSecondary, fontSize = 11.sp)
        }
        Text("批量拆解固定使用原著锁定，跳过已有分镜或缺少原文的章节。未配置编剧模型时生成本地草稿。",
            color = HuangguoColors.TextMuted, fontSize = 11.sp)
        if (editingChapters) {
            Text("请先完成章节编辑或保存，再进行拆解。", color = HuangguoColors.WarningInk, fontSize = 11.sp)
        } else if (single != null && single.sourceNovelText.isBlank()) {
            Text("第${single.episodeNumber}章缺少原著正文，请先保存。", color = HuangguoColors.WarningInk, fontSize = 11.sp)
        }
        val target = parseShotTarget(shotCountText)
        val canBatch = controlsEnabled && !isBatchAdaptingFaithfully && target != null && ids.isNotEmpty()
        ShotTargetField(shotCountText, onShotCountChange, controlsEnabled, "每章目标分镜数")
        Text("单章和批量拆解均使用此目标。优先保留完整原文，实际镜数可能不同。",
            color = HuangguoColors.TextMuted, fontSize = 11.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (single != null) {
                ChipButton(
                    label = if (isAdaptingFaithfully) "拆解中..." else "${mode.label} · 第${single.episodeNumber}章",
                    selected = true,
                    enabled = controlsEnabled && target != null && single.sourceNovelText.isNotBlank() &&
                        single.id !in targets.batchEpisodeIds
                ) { target?.let { onAdaptChapterFaithfully(single.id, it, mode) } }
            }
            ChipButton(
                label = if (isBatchAdaptingFaithfully) "批量拆解中..." else "批量拆解${range}未拆章节（${ids.size}）",
                selected = false, enabled = canBatch
            ) { target?.let { onBatchAdaptChaptersFaithfully(ids, it, splitConcurrency) } }
            if (onEnqueueBackgroundBatchAdapt != null) {
                ChipButton(
                    label = "后台拆解${range}未拆章节（${ids.size}）",
                    selected = false, enabled = canBatch
                ) { target?.let { onEnqueueBackgroundBatchAdapt(ids, it, splitConcurrency) } }
            }
            if (onImportStoryboardMarkdown != null) {
                ChipButton(
                    label = if (isReadingMarkdownFile) "读取脚本中..." else "回导分镜脚本 (.md)",
                    selected = false,
                    enabled = !isReadingMarkdownFile
                ) {
                    onLaunchMarkdownFilePicker()
                }
            }
            ChipButton(label = "查看后台队列", selected = false, onClick = onOpenQueue)
        }
    }
}

@Composable
internal fun LongNovelSplitSubPanel(
    longNovelText: String,
    onLongNovelTextChange: (String) -> Unit,
    splitEpisodeCount: Int,
    onSplitEpisodeCountChange: (Int) -> Unit,
    isImportingNovel: Boolean,
    targetShots: Int?,
    onImportNovelSplit: (novelText: String, episodeCount: Int, targetShots: Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceDark)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = longNovelText,
            onValueChange = onLongNovelTextChange,
            label = { Text("粘贴小说或长剧本正文") },
            minLines = 4,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("拆分集数：${splitEpisodeCount}集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(2, 3, 5).forEach { count ->
                    ChipButton(
                        label = "${count}集",
                        selected = splitEpisodeCount == count,
                        enabled = !isImportingNovel
                    ) { onSplitEpisodeCountChange(count) }
                }
            }
        }
        Text("在线拆集会按章依次请求模型，每章至少一次，长章节可能分段计费。", color = HuangguoColors.TextMuted, fontSize = 11.sp)
        MangoGradientButton(
            text = if (isImportingNovel) "正在拆分为多集..." else "一键拆分为多集",
            enabled = !isImportingNovel && targetShots != null && longNovelText.isNotBlank(),
            onClick = { targetShots?.let { onImportNovelSplit(longNovelText, splitEpisodeCount, it) } },
            modifier = Modifier.fillMaxWidth()
        )
    }
}
