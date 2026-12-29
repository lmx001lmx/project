package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.WebtoonPoseTemplate
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File

internal enum class StoryboardReviewQuickFilter(val label: String) {
    ALL("全部"),
    UNRENDERED("未出图"),
    FAILED("失败镜"),
    HAS_CANDIDATES("有候选图"),
    CHAINED_I2I("链式图生图"),
    CLOSEUP_EMOTION("特写/情绪格")
}

internal fun filterShotsForReview(
    shots: List<StoryboardShot>,
    quickFilter: StoryboardReviewQuickFilter,
    sceneFilterId: String?,
    directions: Map<String, ShotImageSettings>
): List<StoryboardShot> {
    val byScene = if (sceneFilterId.isNullOrBlank()) shots else shots.filter { it.sceneId == sceneFilterId }
    return when (quickFilter) {
        StoryboardReviewQuickFilter.ALL -> byScene
        StoryboardReviewQuickFilter.UNRENDERED -> byScene.filter { it.keyframeLocalPath.isBlank() }
        StoryboardReviewQuickFilter.FAILED -> byScene.filter { it.status == ShotStatus.FAILED }
        StoryboardReviewQuickFilter.HAS_CANDIDATES -> byScene.filter {
            directions[it.id]?.keyframeHistory.orEmpty().isNotEmpty()
        }
        StoryboardReviewQuickFilter.CHAINED_I2I -> byScene.filter {
            directions[it.id]?.chainPreviousKeyframe == true
        }
        StoryboardReviewQuickFilter.CLOSEUP_EMOTION -> byScene.filter {
            val rhythm = directions[it.id]?.panelRhythm
            it.scale == ShotScale.CU || it.scale == ShotScale.ECU ||
                rhythm == WebtoonPanelRhythm.LONG_EMOTION || rhythm == WebtoonPanelRhythm.FULL_BLEED_HERO
        }
    }
}

/**
 * 分镜审片快捷筛选栏 + 同场批量导演快捷入口。
 */
@Composable
internal fun StoryboardReviewFilterBar(
    shots: List<StoryboardShot>,
    scenes: List<SceneAsset>,
    directions: Map<String, ShotImageSettings>,
    activeQuickFilter: StoryboardReviewQuickFilter,
    onSelectQuickFilter: (StoryboardReviewQuickFilter) -> Unit,
    activeSceneFilterId: String?,
    onSelectSceneFilterId: (String?) -> Unit,
    canBatchDirector: Boolean,
    selectedCount: Int,
    onOpenBatchDirector: () -> Unit
) {
    val unrenderedCount = remember(shots) { shots.count { it.keyframeLocalPath.isBlank() } }
    val failedCount = remember(shots) { shots.count { it.status == ShotStatus.FAILED } }
    val candidatesCount = remember(shots, directions) {
        shots.count { directions[it.id]?.keyframeHistory.orEmpty().isNotEmpty() }
    }
    val chainedCount = remember(shots, directions) {
        shots.count { directions[it.id]?.chainPreviousKeyframe == true }
    }
    val closeupCount = remember(shots, directions) {
        shots.count {
            val r = directions[it.id]?.panelRhythm
            it.scale == ShotScale.CU || it.scale == ShotScale.ECU ||
                r == WebtoonPanelRhythm.LONG_EMOTION || r == WebtoonPanelRhythm.FULL_BLEED_HERO
        }
    }
    val episodeSceneIds = remember(shots) {
        shots.map { it.sceneId }.filter { it.isNotBlank() }.distinct()
    }
    val sceneById = remember(scenes) { scenes.associateBy { it.id } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChipButton(
                label = "全部(${shots.size})",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.ALL
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.ALL) }
            ChipButton(
                label = "未出图($unrenderedCount)",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.UNRENDERED
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.UNRENDERED) }
            if (failedCount > 0 || activeQuickFilter == StoryboardReviewQuickFilter.FAILED) {
                ChipButton(
                    label = "失败($failedCount)",
                    selected = activeQuickFilter == StoryboardReviewQuickFilter.FAILED
                ) { onSelectQuickFilter(StoryboardReviewQuickFilter.FAILED) }
            }
            ChipButton(
                label = "有候选($candidatesCount)",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.HAS_CANDIDATES
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.HAS_CANDIDATES) }
            ChipButton(
                label = "链式I2I($chainedCount)",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.CHAINED_I2I
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.CHAINED_I2I) }
            ChipButton(
                label = "特写/情绪($closeupCount)",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.CLOSEUP_EMOTION
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.CLOSEUP_EMOTION) }
            if (canBatchDirector) {
                ChipButton(
                    label = if (selectedCount > 0) "同场批量导演($selectedCount)" else "同场批量导演",
                    selected = selectedCount > 0
                ) { onOpenBatchDirector() }
            }
        }

        if (episodeSceneIds.size >= 2) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "场次：",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
                ChipButton(
                    label = "全部场次",
                    selected = activeSceneFilterId == null
                ) { onSelectSceneFilterId(null) }
                episodeSceneIds.forEach { sceneId ->
                    val sceneName = sceneById[sceneId]?.name?.takeIf { it.isNotBlank() } ?: "场景"
                    val count = shots.count { it.sceneId == sceneId }
                    ChipButton(
                        label = "$sceneName($count)",
                        selected = activeSceneFilterId == sceneId
                    ) { onSelectSceneFilterId(if (activeSceneFilterId == sceneId) null else sceneId) }
                }
            }
        }
    }
}

/**
 * 同场戏多镜批量导演与仪态阶梯递进对话框。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BatchSceneDirectorDialog(
    targetShots: List<StoryboardShot>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onApply: (
        copyFromShotId: String?,
        lightingPreset: WebtoonLightingPreset?,
        aspectRatioOverride: String?,
        chainPreviousKeyframe: Boolean?,
        applyWardrobeProgression: Boolean
    ) -> Unit,
    onBatchRefineFaces: (() -> Unit)? = null,
    onApplyWithUndressing: ((
        copyFromShotId: String?,
        lightingPreset: WebtoonLightingPreset?,
        aspectRatioOverride: String?,
        chainPreviousKeyframe: Boolean?,
        applyWardrobeProgression: Boolean,
        includeUndressing: Boolean
    ) -> Unit)? = null,
    lockedShotIds: Set<String> = emptySet()
) {
    val ordered = remember(targetShots) { targetShots.sortedBy { it.shotIndex } }
    val editableShots = remember(ordered, lockedShotIds) { ordered.filter { it.id !in lockedShotIds } }
    val skippedLockedShots = remember(ordered, lockedShotIds) { ordered.filter { it.id in lockedShotIds } }
    val affectedPreviewText = remember(editableShots) {
        if (editableShots.isEmpty()) "无（当前所选镜头均已锁定）"
        else {
            val head = editableShots.take(16).joinToString("、") { "#${it.shotIndex}" }
            if (editableShots.size > 16) "$head …等 ${editableShots.size} 镜" else "$head（共 ${editableShots.size} 镜）"
        }
    }
    val skippedPreviewText = remember(skippedLockedShots) {
        if (skippedLockedShots.isEmpty()) ""
        else {
            val head = skippedLockedShots.take(8).joinToString("、") { "#${it.shotIndex}" }
            val tail = if (skippedLockedShots.size > 8) " 等" else ""
            "将跳过已锁定 ${skippedLockedShots.size} 镜：$head$tail"
        }
    }
    val firstShot = ordered.firstOrNull()
    var copyFromFirst by remember(ordered) { mutableStateOf(false) }
    var selectedLighting by remember { mutableStateOf<WebtoonLightingPreset?>(null) }
    var selectedAspect by remember { mutableStateOf<String?>(null) }
    var enableChainI2I by remember { mutableStateOf(false) }
    var applyWardrobeStepUp by remember { mutableStateOf(true) }
    var includeUndressing by remember { mutableStateOf(false) }

    val aspectChoices = listOf(
        null to "不改动",
        ShotImageSettings.ASPECT_RATIO_AUTO_BY_RHYTHM to "按格高自动",
        "3:4" to "3:4 标准竖格",
        "9:16" to "9:16 情绪长格",
        "16:9" to "16:9 宽条特写"
    )

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("同场戏批量导演（共 ${ordered.size} 镜）", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (firstShot != null) {
                    Text(
                        text = "范围：镜 #${firstShot.shotIndex} ～ 镜 #${ordered.last().shotIndex}",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "受影响镜号：$affectedPreviewText",
                            fontSize = 11.5.sp,
                            color = if (editableShots.isEmpty()) Color(0xFFFF8A80) else HuangguoColors.MangoGold
                        )
                        if (skippedPreviewText.isNotEmpty()) {
                            Text(
                                text = skippedPreviewText,
                                fontSize = 10.5.sp,
                                color = HuangguoColors.TextMuted
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("复制首镜 #${firstShot.shotIndex} 导演/LoRA/骨架", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("同步机位、双人互动、LoRA 与 ControlNet 到整组", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                        }
                        Switch(checked = copyFromFirst, onCheckedChange = { copyFromFirst = it })
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("自动套用仪态阶梯递进", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            if (includeUndressing) "7 阶：整洁 → 领口微散 → … → 褪去外套 → 半褪内搭 → 被褥遮挡"
                            else "4 阶：整理完好 → 领口松散 → 微乱泛红 → 汗湿凌乱",
                            fontSize = 11.sp,
                            color = HuangguoColors.TextMuted
                        )
                    }
                    Switch(checked = applyWardrobeStepUp, onCheckedChange = { applyWardrobeStepUp = it })
                }
                if (applyWardrobeStepUp && onApplyWithUndressing != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("启用褪衣防穿回递进（后 3 阶）", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = HuangguoColors.MangoGold)
                            Text("到达褪衣阶后自动清空基础服饰锚点，防跨格画回原衣物", fontSize = 10.5.sp, color = HuangguoColors.TextMuted)
                        }
                        Switch(checked = includeUndressing, onCheckedChange = { includeUndressing = it })
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("开启链式图生图（从第 2 镜起）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("后续镜头自动衔接上一镜成图，稳定画风与服化", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                    }
                    Switch(checked = enableChainI2I, onCheckedChange = { enableChainI2I = it })
                }

                Text("统一光影预设（可选）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(label = "不改动", selected = selectedLighting == null) { selectedLighting = null }
                    WebtoonLightingPreset.entries.forEach { preset ->
                        ChipButton(
                            label = preset.label,
                            selected = selectedLighting == preset
                        ) { selectedLighting = preset }
                    }
                }

                Text("统一画幅比例（可选）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    aspectChoices.forEach { (value, label) ->
                        ChipButton(
                            label = label,
                            selected = selectedAspect == value
                        ) { selectedAspect = value }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && editableShots.isNotEmpty(),
                onClick = {
                    val undressHandler = onApplyWithUndressing
                    if (undressHandler != null) {
                        undressHandler(
                            if (copyFromFirst) firstShot?.id else null,
                            selectedLighting,
                            selectedAspect,
                            if (enableChainI2I) true else null,
                            applyWardrobeStepUp,
                            applyWardrobeStepUp && includeUndressing
                        )
                    } else {
                        onApply(
                            if (copyFromFirst) firstShot?.id else null,
                            selectedLighting,
                            selectedAspect,
                            if (enableChainI2I) true else null,
                            applyWardrobeStepUp
                        )
                    }
                }
            ) {
                Text(if (busy) "应用中..." else "批量应用")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val renderedCount = ordered.count { it.keyframeLocalPath.isNotBlank() }
                if (onBatchRefineFaces != null && renderedCount > 0) {
                    TextButton(enabled = !busy, onClick = onBatchRefineFaces) {
                        Text("批量修脸($renderedCount)")
                    }
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

/**
 * 收藏当前分镜成图为可复用构图/姿势模板对话框。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SavePoseTemplateDialog(
    shotIndex: Int,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (name: String, categoryTag: String) -> Unit
) {
    var nameDraft by remember { mutableStateOf("镜#$shotIndex 构图模板") }
    val presetTags = listOf("壁咚", "背后环抱", "俯身压制", "咫尺对视", "仰视特写", "通用构图")
    var selectedTag by remember { mutableStateOf(presetTags.first()) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("收藏为姿势/构图模板", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = { Text("模板名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("分类标签", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presetTags.forEach { tag ->
                        ChipButton(label = tag, selected = selectedTag == tag) { selectedTag = tag }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = { onConfirm(nameDraft, selectedTag) }) {
                Text(if (busy) "保存中..." else "收藏模板")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        }
    )
}

/**
 * 构图/姿势参考模板库选择对话框：一键挂载 ControlNet 姿势参考与双人互动标签。
 */
@Composable
internal fun WebtoonPoseTemplatePickerDialog(
    shotIndex: Int,
    loadTemplates: suspend () -> Result<List<WebtoonPoseTemplate>>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onApplyTemplate: (WebtoonPoseTemplate) -> Unit,
    onDeleteTemplate: ((WebtoonPoseTemplate) -> Unit)? = null,
    onApplyTemplateWithPreprocessor: ((WebtoonPoseTemplate, com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor) -> Unit)? = null,
    onApplyTemplateWithOptions: ((WebtoonPoseTemplate, com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor, Boolean) -> Unit)? = null,
    onRenameTemplate: ((WebtoonPoseTemplate, String, String) -> Unit)? = null
) {
    var templates by remember { mutableStateOf<List<WebtoonPoseTemplate>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableStateOf(0) }
    var selectedCategory by remember { mutableStateOf("全部") }
    var selectedPreprocessor by remember { mutableStateOf(com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.OPENPOSE) }
    var poseImageOnly by remember { mutableStateOf(false) }
    var previewTemplate by remember { mutableStateOf<WebtoonPoseTemplate?>(null) }
    var editingTemplate by remember { mutableStateOf<WebtoonPoseTemplate?>(null) }
    var editNameDraft by remember { mutableStateOf("") }
    var editTagDraft by remember { mutableStateOf("") }

    fun applySelected(tpl: WebtoonPoseTemplate) {
        when {
            onApplyTemplateWithOptions != null -> onApplyTemplateWithOptions(tpl, selectedPreprocessor, poseImageOnly)
            onApplyTemplateWithPreprocessor != null -> onApplyTemplateWithPreprocessor(tpl, selectedPreprocessor)
            else -> onApplyTemplate(tpl)
        }
    }

    LaunchedEffect(refreshKey) {
        loading = true
        loadTemplates().onSuccess { templates = it }
        loading = false
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("镜 #$shotIndex · 姿势/构图模板库", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (loading) {
                    Text("正在加载模板库...", color = HuangguoColors.TextMuted, fontSize = 12.sp)
                } else if (templates.isEmpty()) {
                    Text(
                        text = "还没有收藏的姿势模板。\n在任意已出图分镜上点击「藏姿势」，即可把构图极佳的成图存为跨章复用模板。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                } else {
                    val categories = remember(templates) {
                        listOf("全部") + templates.map { it.categoryTag }.filter { it.isNotBlank() }.distinct()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("预处理器", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        listOf(
                            com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.OPENPOSE to "OpenPose",
                            com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.DEPTH to "Depth",
                            com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.LINEART to "Lineart",
                            com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.CANNY to "Canny"
                        ).forEach { (prep, label) ->
                            ChipButton(label = label, selected = selectedPreprocessor == prep) {
                                selectedPreprocessor = prep
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("仅挂姿势图（不覆写机位/格高/双人站位）", fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                            Text("适合仅参考骨架轮廓，保留本镜已有导演设定", fontSize = 10.sp, color = HuangguoColors.TextMuted)
                        }
                        Switch(checked = poseImageOnly, onCheckedChange = { poseImageOnly = it })
                    }
                    if (categories.size > 2) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            categories.forEach { cat ->
                                ChipButton(label = cat, selected = selectedCategory == cat) {
                                    selectedCategory = cat
                                }
                            }
                        }
                    }
                    val visibleTemplates = if (selectedCategory == "全部") templates else templates.filter { it.categoryTag == selectedCategory }
                    visibleTemplates.forEach { tpl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .border(0.5.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                                .clickable(enabled = !busy) { applySelected(tpl) }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF1A1920))
                                    .clickable { previewTemplate = tpl }
                            ) {
                                AsyncImage(
                                    model = File(tpl.imagePath),
                                    contentDescription = tpl.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(56.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tpl.name,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${tpl.categoryTag} · ${tpl.cameraAngle.label} · ${tpl.panelRhythm.shortBadge}",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (onRenameTemplate != null) {
                                TextButton(
                                    enabled = !busy,
                                    onClick = {
                                        editingTemplate = tpl
                                        editNameDraft = tpl.name
                                        editTagDraft = tpl.categoryTag
                                    }
                                ) { Text("改", fontSize = 11.sp) }
                            }
                            if (onDeleteTemplate != null) {
                                TextButton(
                                    enabled = !busy,
                                    onClick = {
                                        onDeleteTemplate(tpl)
                                        refreshKey++
                                    }
                                ) { Text("删", fontSize = 11.sp, color = Color(0xFFFF7A7A)) }
                            }
                            TextButton(
                                enabled = !busy,
                                onClick = { applySelected(tpl) }
                            ) { Text("套用", fontSize = 12.sp) }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") }
        }
    )

    previewTemplate?.let { tpl ->
        Dialog(
            onDismissRequest = { previewTemplate = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF14131A))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "${tpl.name} · ${tpl.categoryTag}",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                AsyncImage(
                    model = File(tpl.imagePath),
                    contentDescription = tpl.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 460.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black)
                )
                Text(
                    text = "${tpl.cameraAngle.label} · ${tpl.panelRhythm.shortBadge} · ${tpl.twoShotStaging.label}",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = { previewTemplate = null }) { Text("关闭预览") }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            previewTemplate = null
                            applySelected(tpl)
                        }
                    ) { Text(if (poseImageOnly) "仅挂此姿势图" else "套用此模板", color = HuangguoColors.MangoGold) }
                }
            }
        }
    }

    editingTemplate?.let { tpl ->
        AlertDialog(
            onDismissRequest = { editingTemplate = null },
            title = { Text("编辑姿势模板", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editNameDraft,
                        onValueChange = { editNameDraft = it },
                        label = { Text("模板名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = editTagDraft,
                        onValueChange = { editTagDraft = it },
                        label = { Text("分类标签（如：壁咚、俯身压制）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && editNameDraft.trim().isNotEmpty(),
                    onClick = {
                        val cleanName = editNameDraft.trim()
                        val cleanTag = editTagDraft.trim().ifBlank { "通用构图" }
                        onRenameTemplate?.invoke(tpl, cleanName, cleanTag)
                        templates = templates.map {
                            if (it.id == tpl.id) it.copy(name = cleanName, categoryTag = cleanTag) else it
                        }
                        editingTemplate = null
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingTemplate = null }) { Text("取消") }
            }
        )
    }
}
