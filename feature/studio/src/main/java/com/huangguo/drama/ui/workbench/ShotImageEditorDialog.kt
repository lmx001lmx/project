package com.huangguo.drama.ui.workbench

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ShotImageMode
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotControlNetOverride
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.ShotLoraOverride
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.ShotPovMode
import com.huangguo.drama.data.DetailInsertFocus
import com.huangguo.drama.data.ToptoonNegativePreset
import com.huangguo.drama.data.TriadSceneLayering
import com.huangguo.drama.data.TwoShotHeightContrast
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.TwoShotSpatialAnchor
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonBubbleTailDirection
import com.huangguo.drama.data.WebtoonSfxStylePreset
import com.huangguo.drama.data.WebtoonBubblePlacement
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.inheritDirectionAndLoraFrom
import com.huangguo.drama.data.WebtoonExtraBubble
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import java.util.Locale
import kotlin.math.roundToInt
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun ShotImageEditorDialog(
    preview: CompiledPromptPreview,
    readOnly: Boolean,
    hasKeyframe: Boolean,
    previousShotIndex: Int? = null,
    previousShotKeyframePath: String? = null,
    previousShotSeed: Long? = null,
    previousShotSettings: ShotImageSettings? = null,
    onGenerateCandidates: (suspend (count: Int) -> Result<Int>)? = null,
    onRestoreVersion: (suspend (historyPath: String) -> Result<Unit>)? = null,
    onSave: (suspend (CompiledPromptPreview, ShotImageSettings) -> Result<Unit>)?,
    chapter: ChapterPromptTarget,
    chapterIdle: Boolean,
    onSetChapterPrompt: SetChapterImagePrompt?,
    loadChapterModes: (suspend (String) -> Result<Map<String, ShotImageMode>>)? = null,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
    onSaved: (generate: Boolean, mode: ShotImageMode) -> Unit
) {
    val shot = preview.shot
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember(shot.id) { mutableStateOf(preview.settings) }
    var showChapterPrompt by remember(shot.id) { mutableStateOf(false) }
    var chapterMessage by remember(shot.id) { mutableStateOf<String?>(null) }
    var draft by remember(shot.id) { mutableStateOf(preview.settings) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var discard by remember { mutableStateOf(false) }
    val enabled = !readOnly && onSave != null && !saving
    val activeMode = draft.effectiveMode
    val isI2I = activeMode == ShotImageMode.IMAGE_TO_IMAGE
    val promptOverride = draft.activePromptOverride(activeMode)
    val negativeOverride = draft.activeNegativeOverride(activeMode)
    val prompt = promptOverride ?: preview.automaticPrompt
    val negative = negativeOverride ?: preview.automaticNegativePrompt
    val limit = preview.referenceLimit
    val refs = draft.references
    val automaticCount = if (isI2I && draft.includeAutomatic) minOf(preview.automaticReferenceCount, (limit - refs.size).coerceAtLeast(0)) else 0
    val chainedRefCount = if (isI2I && draft.chainPreviousKeyframe && !previousShotKeyframePath.isNullOrBlank() && limit > 0) 1 else 0
    val effectiveRefCount = if (isI2I) refs.size + maxOf(automaticCount, chainedRefCount) else 0
    val modeChanged = activeMode != saved.effectiveMode
    val hasChanges = draft.effectiveMode != saved.effectiveMode || draft.copy(mode = saved.mode) != saved
    val refsOverLimit = isI2I && refs.size > limit
    val missingI2IRefs = isI2I && effectiveRefCount == 0
    val canSave = enabled && prompt.isNotBlank() && !refsOverLimit
    val canSaveAndGenerate = canSave && !missingI2IRefs
    val posePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (enabled && uri != null) {
            saving = true
            error = null
            scope.launch {
                try {
                    val persisted = persistStudioMedia(context, uri, "shot_pose_", ".jpg", StudioMediaLimit.IMAGE).absolutePath
                    val currentCn = draft.controlNetOverride ?: ShotControlNetOverride()
                    draft = draft.copy(controlNetOverride = currentCn.copy(referenceImagePath = persisted))
                    error = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = "姿势骨架参考图读取失败：${e.message ?: "未知错误"}"
                } finally {
                    saving = false
                }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (enabled && isI2I && uris.isNotEmpty()) {
            if (refs.size + uris.size > limit) {
                error = "本镜最多 $limit 张，还能添加 ${(limit - refs.size).coerceAtLeast(0)} 张，请重新选择"
                return@rememberLauncherForActivityResult
            }
            saving = true
            error = null
            scope.launch {
                try {
                    val persisted = uris.map { uri ->
                        persistStudioMedia(context, uri, "shot_ref_", ".jpg", StudioMediaLimit.IMAGE).absolutePath
                    }
                    val selected = (draft.references + persisted).distinct()
                    if (selected.size > limit) {
                        error = "本镜最多 $limit 张，请重新选择"
                    } else {
                        draft = draft.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, references = selected)
                        error = null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = "参考图读取失败：${e.message ?: "未知错误"}"
                } finally {
                    saving = false
                }
            }
        }
    }
    val isReadOnly = readOnly || onSave == null
    fun copyPrompt() {
        onCopy(if (preview.separateNegative && negative.isNotBlank()) "$prompt\n\nNegative: $negative" else prompt)
    }
    fun dismiss() {
        if (saving) return
        if (!hasChanges) onDismiss() else discard = true
    }
    fun save(generate: Boolean) {
        if (saving || !canSave || (generate && !canSaveAndGenerate)) return
        val toSave = draft.copy(mode = activeMode)
        saving = true
        error = null
        scope.launch {
            var succeeded = false
            try {
                onSave(preview.copy(settings = saved), toSave).fold(
                    onSuccess = {
                        succeeded = true
                        onSaved(generate, activeMode)
                    },
                    onFailure = { error = it.message ?: "本镜设置保存失败" }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "本镜设置保存失败"
            } finally {
                if (!succeeded) saving = false
            }
        }
    }
    Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .padding(12.dp),
            contentAlignment = Alignment.Center
        ) {
            val maxDialogHeight = (maxHeight * 0.92f)
                .coerceAtMost(maxHeight)
                .coerceAtLeast(0.dp)
            Surface(
                modifier = Modifier
                    .widthIn(max = 580.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxDialogHeight),
                shape = RoundedCornerShape(20.dp), color = HuangguoColors.SurfaceCard
            ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("镜 #${shot.shotIndex} · ${activeMode.label}", Modifier.weight(1f), color = HuangguoColors.TextPrimary,
                        fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    OutlinedButton(
                        onClick = ::copyPrompt,
                        modifier = Modifier.height(36.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = HuangguoColors.TextPrimary),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) { Text("复制", fontSize = 13.sp, fontWeight = FontWeight.Medium) }
                    IconButton(onClick = ::dismiss, enabled = !saving, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = HuangguoColors.TextSecondary)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    ShotImageMode.entries.forEach { mode ->
                        ChipButton(mode.label, activeMode == mode, enabled) {
                            draft = draft.copy(mode = mode)
                            error = null
                        }
                    }
                    Text("两模式独立保存，互不覆盖", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                }
                Column(Modifier.weight(1f, fill = false).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val hasUndressedLockNow = draft.wardrobeState.suppressesBaseWardrobe ||
                        draft.characterWardrobeStates.values.any { it.suppressesBaseWardrobe }
                    val routeBadgeText = "已设置角色着装约束。此处仅显示预览模型，实际路由以生成记录为准。"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("绘图模型 · ${preview.modelName.ifBlank { preview.providerType.displayName }}",
                            color = HuangguoColors.TextSecondary, fontSize = 12.sp,
                            modifier = Modifier.weight(1f, fill = false))
                        Text(
                            text = "预览模型",
                            color = if (hasUndressedLockNow) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.InsetSurface)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    val activeSummary = buildList {
                        if (draft.cameraAngle != ShotCameraAngle.EYE_LEVEL) add(draft.cameraAngle.label)
                        if (draft.panelRhythm != WebtoonPanelRhythm.STANDARD) add(draft.panelRhythm.shortBadge)
                        if (draft.lightingPreset != WebtoonLightingPreset.AUTO) add(draft.lightingPreset.shortBadge)
                        if (draft.wardrobeState != WardrobeDishevelment.NEAT) add(draft.wardrobeState.shortBadge)
                        if (draft.microExpression != WebtoonMicroExpression.NONE) add(draft.microExpression.shortBadge.ifBlank { draft.microExpression.label })
                        if (draft.detailInsertFocus != DetailInsertFocus.NONE) add(draft.detailInsertFocus.shortBadge)
                    }
                    if (activeSummary.isNotEmpty()) {
                        Text(
                            text = "已选：${activeSummary.joinToString(" · ")}",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                    if (hasUndressedLockNow && (draft.cameraAngle == ShotCameraAngle.DETAIL_INSERT || draft.detailInsertFocus != DetailInsertFocus.NONE)) {
                        Text(
                            text = "提示：当前为局部/无脸特写景别，生图时将自动跳过褪衣与面部微表情预设以避免冲突。",
                            color = HuangguoColors.WarningInk,
                            fontSize = 11.sp
                        )
                    }
                    if (hasUndressedLockNow) {
                        Text(routeBadgeText, color = HuangguoColors.MangoGold, fontSize = 11.sp)
                    }
                    if (!isI2I) {
                        Text("纯文生图模式：不会发送任何参考图，也与图生图提示词完全隔离。",
                            color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        if (draft.mode == null && draft.prompt != null) {
                            Text("检测到旧版共用提示词，已保留在「图生图」标签页中，不会用于文生图。",
                                color = HuangguoColors.WarningInk, fontSize = 12.sp)
                        }
                    } else {
                        if (refs.size > limit) Text("超出本镜上限，请移除 ${refs.size - limit} 张参考图或切换模型。",
                            color = HuangguoColors.ErrorInk, fontSize = 12.sp)
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (limit > 0) {
                                FilledTonalIconButton(onClick = { picker.launch("image/*") },
                                    enabled = enabled && refs.size < limit, modifier = Modifier.size(54.dp)) {
                                    Icon(Icons.Rounded.Add, contentDescription = "从相册添加参考图")
                                }
                            }
                            refs.forEachIndexed { index, source ->
                                Box(Modifier.size(88.dp).clip(RoundedCornerShape(12.dp)).background(HuangguoColors.InsetSurface)) {
                                    AsyncImage(
                                        model = if (source.startsWith("content://")) Uri.parse(source) else File(source.removePrefix("file://")),
                                        contentDescription = "参考图 ${index + 1}", contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Text("图 ${index + 1}", Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .65f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 11.sp, color = Color.White)
                                    if (enabled) IconButton(onClick = {
                                        draft = draft.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, references = refs - source)
                                        error = null
                                    }, modifier = Modifier.align(Alignment.TopEnd).size(36.dp).background(Color.Black.copy(alpha = .7f), CircleShape)) {
                                        Icon(Icons.Rounded.Close, "移除参考图 ${index + 1}", tint = Color.White, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                            if (!previousShotKeyframePath.isNullOrBlank() && limit > 0) {
                                val prevLabel = previousShotIndex?.let { "用上一镜(#$it)成图" } ?: "用上一镜成图"
                                ChipButton(
                                    prevLabel,
                                    false,
                                    enabled && refs.size < limit && previousShotKeyframePath !in refs
                                ) {
                                    draft = draft.copy(
                                        mode = ShotImageMode.IMAGE_TO_IMAGE,
                                        references = refs + previousShotKeyframePath
                                    )
                                    error = null
                                }
                            }
                            if (hasKeyframe && limit > 0) ChipButton("用当前成图", false,
                                enabled && refs.size < limit && shot.keyframeLocalPath !in refs) {
                                draft = draft.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, references = refs + shot.keyframeLocalPath)
                                error = null
                            }
                        }
                        if (limit > 0) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("自动补充角色、场景和画风图", Modifier.weight(1f), fontSize = 13.sp, color = HuangguoColors.TextPrimary)
                                Switch(checked = draft.includeAutomatic, enabled = enabled,
                                    onCheckedChange = { draft = draft.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, includeAutomatic = it) })
                            }
                            if (previousShotIndex != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text("链式承接上一镜(#$previousShotIndex)成图", fontSize = 13.sp, color = HuangguoColors.TextPrimary)
                                        Text("批量生成时自动串行出图，上一镜完成后立刻作为本镜底图参考", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                                    }
                                    Switch(
                                        checked = draft.chainPreviousKeyframe,
                                        enabled = enabled,
                                        onCheckedChange = {
                                            draft = draft.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, chainPreviousKeyframe = it)
                                            error = null
                                        }
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("重绘幅度 (Denoise / 参考强度)", Modifier.weight(1f), fontSize = 12.sp, color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = draft.denoiseStrength?.let { String.format(Locale.US, "%.2f", it) } ?: "默认",
                                        fontSize = 12.sp,
                                        color = HuangguoColors.MangoGold,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        "默认" to null,
                                        "微调 0.45" to 0.45f,
                                        "平衡 0.65" to 0.65f,
                                        "大改 0.82" to 0.82f
                                    ).forEach { (label, value) ->
                                        val isSelected = if (value == null) draft.denoiseStrength == null
                                        else draft.denoiseStrength != null && kotlin.math.abs(draft.denoiseStrength!! - value) < 0.015f
                                        ChipButton(label, isSelected, enabled) {
                                            draft = draft.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, denoiseStrength = value)
                                            error = null
                                        }
                                    }
                                }
                                Slider(
                                    value = draft.denoiseStrength ?: 0.65f,
                                    onValueChange = { raw ->
                                        val snapped = (raw * 20f).roundToInt() / 20f
                                        draft = draft.copy(mode = ShotImageMode.IMAGE_TO_IMAGE, denoiseStrength = snapped)
                                        error = null
                                    },
                                    valueRange = 0.25f..0.95f,
                                    enabled = enabled,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text("低值(0.40~0.55)保构图与人脸微调神态；高值(0.75~0.85)适合跨机位重绘。", fontSize = 10.5.sp, color = HuangguoColors.TextMuted)
                            }
                            val transfer = if (preview.directUpload) "直传模型" else "本地图将先上传图床"
                            Text("手选 ${refs.size} 张优先，自动 $automaticCount 张，上限 $limit 张 · $transfer。可在提示词中按图号说明用途。",
                                fontSize = 12.sp, color = HuangguoColors.TextMuted)
                        } else Text("当前模型参考图上限为 0，无法图生图，请切换模型或改用「文生图」。", fontSize = 12.sp, color = HuangguoColors.WarningInk)
                    }
                    ShotWardrobeDirectionCard(
                        draft = draft,
                        shotCharacterIds = preview.shot.characterIds,
                        isI2I = isI2I,
                        hasCustomPrompt = promptOverride != null,
                        enabled = enabled,
                        onDraftChange = { next ->
                            draft = next
                            error = null
                        },
                        onResetPromptOverride = {
                            draft = draft.withPromptOverride(activeMode, null)
                            error = null
                        }
                    )
                    // Korean webtoon direction tags: camera angle, panel rhythm, and Toptoon lighting preset
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "韩漫分镜机位 · 条漫格高 · 顶通光影预设",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (previousShotSettings != null && previousShotIndex != null) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ChipButton("继承上一镜(#$previousShotIndex)导演/LoRA", false, enabled) {
                                    draft = draft.inheritDirectionAndLoraFrom(previousShotSettings, advanceWardrobe = false)
                                    error = null
                                }
                                ChipButton("继承并推进仪态", false, enabled) {
                                    draft = draft.inheritDirectionAndLoraFrom(previousShotSettings, advanceWardrobe = true)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("机位", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            ShotCameraAngle.entries.forEach { angle ->
                                ChipButton(angle.label, draft.cameraAngle == angle, enabled) {
                                    draft = draft.copy(cameraAngle = angle)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("格高", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonPanelRhythm.entries.forEach { rhythm ->
                                ChipButton(rhythm.shortBadge, draft.panelRhythm == rhythm, enabled) {
                                    draft = draft.copy(panelRhythm = rhythm)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("格间", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonGutterTransition.entries.forEach { tr ->
                                ChipButton(tr.shortBadge, draft.gutterTransition == tr, enabled) {
                                    draft = draft.copy(gutterTransition = tr)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("留白", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            listOf("0.6x" to 0.6f, "1.0x" to 1.0f, "1.8x" to 1.8f, "2.8x" to 2.8f).forEach { (label, mult) ->
                                ChipButton(label, kotlin.math.abs(draft.gutterHeightMultiplier - mult) < 0.05f, enabled) {
                                    draft = draft.copy(gutterHeightMultiplier = mult)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("排版", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonCompositeLayout.entries.forEach { layout ->
                                ChipButton(layout.shortBadge, draft.compositeLayout == layout, enabled) {
                                    draft = draft.copy(compositeLayout = layout)
                                    error = null
                                }
                            }
                        }
                        if (draft.compositeLayout != WebtoonCompositeLayout.NONE) {
                            OutlinedTextField(
                                value = draft.insetFocusPrompt,
                                onValueChange = { draft = draft.copy(insetFocusPrompt = it); error = null },
                                label = { Text("插格/副格聚焦（如：咬唇眼神、紧攥手指）", fontSize = 11.sp) },
                                singleLine = true,
                                readOnly = !enabled,
                                colors = studioFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("节拍", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonActionBeat.entries.forEach { beat ->
                                ChipButton(beat.shortBadge.ifBlank { beat.label }, draft.actionBeat == beat, enabled) {
                                    draft = draft.copy(actionBeat = beat)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("视线", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonEyeLine.entries.forEach { eye ->
                                ChipButton(eye.shortBadge.ifBlank { eye.label }, draft.eyeLine == eye, enabled) {
                                    draft = draft.copy(eyeLine = eye)
                                    error = null
                                }
                            }
                        }
                        OutlinedTextField(
                            value = draft.poseTemplateTag,
                            onValueChange = { draft = draft.copy(poseTemplateTag = it); error = null },
                            label = { Text("姿势模板标签（用于自动匹配姿势库，如：壁咚、俯身压制）", fontSize = 11.sp) },
                            singleLine = true,
                            readOnly = !enabled,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = draft.sceneAnchorOverride,
                            onValueChange = { draft = draft.copy(sceneAnchorOverride = it); error = null },
                            label = { Text("本镜陈设/光源锚点覆盖（可选，防背景漂移）", fontSize = 11.sp) },
                            singleLine = true,
                            readOnly = !enabled,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("光影", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonLightingPreset.entries.forEach { preset ->
                                ChipButton(preset.shortBadge, draft.lightingPreset == preset, enabled) {
                                    draft = draft.copy(lightingPreset = preset)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("互动", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            TwoShotStaging.entries.forEach { staging ->
                                ChipButton(staging.shortBadge, draft.twoShotStaging == staging, enabled) {
                                    draft = draft.copy(twoShotStaging = staging)
                                    error = null
                                }
                            }
                        }
                        if (preview.shot.characterIds.size >= 2) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("槽位", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                                TwoShotSpatialAnchor.entries.forEach { anchorOpt ->
                                    ChipButton(anchorOpt.shortBadge, draft.spatialAnchor == anchorOpt, enabled) {
                                        draft = draft.copy(spatialAnchor = anchorOpt)
                                        error = null
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("身高差", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                                TwoShotHeightContrast.entries.forEach { hc ->
                                    ChipButton(hc.shortBadge.ifBlank { hc.label }, draft.heightContrast == hc, enabled) {
                                        draft = draft.copy(heightContrast = hc)
                                        error = null
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("主位", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                                ChipButton("默认顺序", draft.dominantCharacterId.isBlank(), enabled) {
                                    draft = draft.copy(dominantCharacterId = "")
                                    error = null
                                }
                                preview.shot.characterIds.take(2).forEachIndexed { cIdx, cid ->
                                    ChipButton("角色${cIdx + 1}主导", draft.dominantCharacterId == cid, enabled) {
                                        draft = draft.copy(dominantCharacterId = cid)
                                        error = null
                                    }
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("视角", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            ShotPovMode.entries.forEach { pov ->
                                ChipButton(pov.shortBadge, draft.povMode == pov, enabled) {
                                    draft = draft.copy(povMode = pov)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("防崩", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            ToptoonNegativePreset.entries.forEach { negPreset ->
                                ChipButton(negPreset.shortBadge, draft.negativePreset == negPreset, enabled) {
                                    draft = draft.copy(negativePreset = negPreset)
                                    error = null
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("微表情", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonMicroExpression.entries.forEach { expr ->
                                ChipButton(expr.shortBadge.ifBlank { expr.label }, draft.microExpression == expr, enabled) {
                                    draft = draft.copy(microExpression = expr)
                                    error = null
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("无脸特写", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            DetailInsertFocus.entries.forEach { focus ->
                                ChipButton(focus.shortBadge.ifBlank { focus.label }, draft.detailInsertFocus == focus, enabled) {
                                    draft = draft.copy(detailInsertFocus = focus)
                                    error = null
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("修罗场", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            TriadSceneLayering.entries.forEach { triad ->
                                ChipButton(triad.shortBadge.ifBlank { triad.label }, draft.triadLayering == triad, enabled) {
                                    draft = draft.copy(triadLayering = triad)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("气泡", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonBubbleStyle.entries.forEach { style ->
                                ChipButton(style.shortBadge, draft.bubbleStyle == style, enabled) {
                                    draft = draft.copy(bubbleStyle = style)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("停靠", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonBubblePlacement.entries.forEach { placement ->
                                ChipButton(placement.label, draft.bubblePlacement == placement, enabled) {
                                    draft = draft.copy(bubblePlacement = placement)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("尾向", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonBubbleTailDirection.entries.forEach { dir ->
                                ChipButton(dir.label, draft.primaryBubbleTailDirection == dir, enabled) {
                                    draft = draft.copy(primaryBubbleTailDirection = dir)
                                    error = null
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("字号", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            listOf("小 0.85x" to 0.85f, "标准 1.0x" to 1.0f, "大 1.15x" to 1.15f, "特大 1.3x" to 1.3f).forEach { (lbl, scaleVal) ->
                                ChipButton(lbl, kotlin.math.abs(draft.primaryBubbleFontScale - scaleVal) < 0.03f, enabled) {
                                    draft = draft.copy(primaryBubbleFontScale = scaleVal)
                                    error = null
                                }
                            }
                        }
                        OutlinedTextField(
                            value = draft.innerMonologue,
                            onValueChange = { draft = draft.copy(innerMonologue = it.take(140)); error = null },
                            label = { Text("角色内心独白（独立分层，导出自动套用渐变独白框）") },
                            modifier = Modifier.fillMaxWidth(),
                            readOnly = !enabled,
                            singleLine = true,
                            colors = studioFieldColors()
                        )
                        OutlinedTextField(
                            value = draft.sfxText,
                            onValueChange = { draft = draft.copy(sfxText = it.take(60)); error = null },
                            label = { Text("氛围音效字 / 多拟声词（可用 | 或 、 分隔，如：扑通… | 呼…）") },
                            modifier = Modifier.fillMaxWidth(),
                            readOnly = !enabled,
                            singleLine = true,
                            colors = studioFieldColors()
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("音效风", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            WebtoonSfxStylePreset.entries.forEach { sfxOpt ->
                                ChipButton(sfxOpt.shortBadge, draft.sfxStylePreset == sfxOpt, enabled) {
                                    draft = draft.copy(sfxStylePreset = sfxOpt)
                                    error = null
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "同格追加气泡（${draft.extraBubbles.size}/4 条 · 交替短对白/喘息/独白）",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            ChipButton("+ 添加气泡", false, enabled && draft.extraBubbles.size < 4) {
                                draft = draft.copy(extraBubbles = draft.extraBubbles + WebtoonExtraBubble())
                                error = null
                            }
                        }
                        draft.extraBubbles.forEachIndexed { idx, bubble ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ChipButton(bubble.style.shortBadge, true, enabled) {
                                        val entries = WebtoonBubbleStyle.entries
                                        val nextStyle = entries[(entries.indexOf(bubble.style) + 1) % entries.size]
                                        val updated = draft.extraBubbles.toMutableList().apply {
                                            this[idx] = bubble.copy(style = nextStyle)
                                        }
                                        draft = draft.copy(extraBubbles = updated)
                                        error = null
                                    }
                                    ChipButton("尾:${bubble.tailDirection.label}", bubble.tailDirection != WebtoonBubbleTailDirection.AUTO, enabled) {
                                        val dirs = WebtoonBubbleTailDirection.entries
                                        val nextDir = dirs[(dirs.indexOf(bubble.tailDirection) + 1) % dirs.size]
                                        val updated = draft.extraBubbles.toMutableList().apply {
                                            this[idx] = bubble.copy(tailDirection = nextDir)
                                        }
                                        draft = draft.copy(extraBubbles = updated)
                                        error = null
                                    }
                                    OutlinedTextField(
                                        value = bubble.speaker,
                                        onValueChange = { v ->
                                            val updated = draft.extraBubbles.toMutableList().apply {
                                                this[idx] = bubble.copy(speaker = v.take(16))
                                            }
                                            draft = draft.copy(extraBubbles = updated)
                                            error = null
                                        },
                                        label = { Text("说话人(选填)") },
                                        singleLine = true,
                                        readOnly = !enabled,
                                        colors = studioFieldColors(),
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (enabled) {
                                        IconButton(
                                            onClick = {
                                                val updated = draft.extraBubbles.toMutableList().apply { removeAt(idx) }
                                                draft = draft.copy(extraBubbles = updated)
                                                error = null
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Rounded.Close, contentDescription = "删除追加气泡", tint = HuangguoColors.TextMuted, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = bubble.text,
                                    onValueChange = { v ->
                                        val updated = draft.extraBubbles.toMutableList().apply {
                                            this[idx] = bubble.copy(text = v.take(120))
                                        }
                                        draft = draft.copy(extraBubbles = updated)
                                        error = null
                                    },
                                    label = { Text("第 ${idx + 2} 句交替对白 / 喘息 / 独白") },
                                    singleLine = true,
                                    readOnly = !enabled,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        val presetNote = when {
                            promptOverride != null ->
                                "当前为自定义提示词，服装/机位/格高/光影预设仅在「自动」模式下自动拼接（可点下方恢复自动）。"
                            draft.lightingPreset != WebtoonLightingPreset.AUTO ->
                                "已启用「${draft.lightingPreset.label}」：保存后将自动注入顶通系韩漫光影与防跑偏负向词。"
                            draft.cameraAngle != ShotCameraAngle.EYE_LEVEL || draft.panelRhythm != WebtoonPanelRhythm.STANDARD ->
                                "保存后将按所选机位与条漫格高重新编译最终提示词。"
                            else ->
                                "默认平视与标准竖格不额外注入冗余词；切换顶通光影后自动启用韩漫防跑偏约束。"
                        }
                        Text(
                            text = presetNote,
                            color = if (promptOverride != null) HuangguoColors.WarningInk else HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    // Per-shot Seed lock, Aspect Ratio override & Keyframe version rollback
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "画幅比例覆写 · Seed 种子锁定 · 历史成图回退",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("画幅", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            listOf(
                                "" to "跟随项目",
                                ShotImageSettings.ASPECT_RATIO_AUTO_BY_RHYTHM to "按格高自动",
                                "9:16" to "9:16 长条",
                                "2:3" to "2:3 竖格",
                                "3:4" to "3:4 标准",
                                "4:5" to "4:5 紧凑",
                                "1:1" to "1:1 方格",
                                "4:3" to "4:3 横格",
                                "16:9" to "16:9 宽条"
                            ).forEach { (value, label) ->
                                ChipButton(label, draft.aspectRatioOverride == value, enabled) {
                                    draft = draft.copy(aspectRatioOverride = value)
                                    error = null
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = draft.seed?.toString().orEmpty(),
                                onValueChange = { raw ->
                                    val digits = raw.filter { it.isDigit() }.take(15)
                                    draft = draft.copy(seed = digits.toLongOrNull())
                                    error = null
                                },
                                label = { Text("Seed 种子（留空则随机/跟随全局）") },
                                singleLine = true,
                                readOnly = !enabled,
                                colors = studioFieldColors(),
                                modifier = Modifier.weight(1f)
                            )
                            ChipButton("随机", false, enabled) {
                                val nextSeed = kotlin.math.abs(System.nanoTime() % 2_147_483_647L).coerceAtLeast(1L)
                                draft = draft.copy(seed = nextSeed)
                                error = null
                            }
                            if (draft.seed != null) {
                                ChipButton("清空", false, enabled) {
                                    draft = draft.copy(seed = null)
                                    error = null
                                }
                            }
                        }
                        if (previousShotSeed != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ChipButton(
                                    label = "沿用上一镜种子 ($previousShotSeed)",
                                    selected = draft.seed == previousShotSeed,
                                    enabled = enabled
                                ) {
                                    draft = draft.copy(seed = previousShotSeed)
                                    error = null
                                }
                            }
                        }
                        if (enabled && onGenerateCandidates != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("多图抽卡", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                                listOf(2, 4).forEach { count ->
                                    ChipButton("连抽 $count 张(递增Seed)", false, !saving && !missingI2IRefs) {
                                        saving = true
                                        error = null
                                        scope.launch {
                                            try {
                                                onGenerateCandidates(count).onSuccess {
                                                    onDismiss()
                                                }.onFailure { err ->
                                                    error = err.message ?: "连抽候选图失败"
                                                }
                                            } finally {
                                                saving = false
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        val validHistory = remember(draft.keyframeHistory) {
                            draft.keyframeHistory.filter { it.isNotBlank() && File(it).isFile }
                        }
                        if (validHistory.isNotEmpty()) {
                            Text(
                                text = "历史成图版本（点击即可一键回退/切换，当前图会自动保留进历史）",
                                color = HuangguoColors.TextMuted,
                                fontSize = 10.5.sp
                            )
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                validHistory.forEachIndexed { idx, path ->
                                    Box(
                                        modifier = Modifier
                                            .size(width = 72.dp, height = 96.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(HuangguoColors.SurfaceCard)
                                    ) {
                                        AsyncImage(
                                            model = File(path),
                                            contentDescription = "历史成图 ${idx + 1}",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        Text(
                                            text = if (idx == 0) "上一版" else "v-${idx + 1}",
                                            fontSize = 10.sp,
                                            color = Color.White,
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .background(Color.Black.copy(alpha = 0.65f))
                                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                        if (enabled && onRestoreVersion != null) {
                                            TextButton(
                                                onClick = {
                                                    saving = true
                                                    scope.launch {
                                                        try {
                                                            onRestoreVersion(path).onSuccess {
                                                                onDismiss()
                                                            }.onFailure { err ->
                                                                error = err.message ?: "回退历史版本失败"
                                                            }
                                                        } finally {
                                                            saving = false
                                                        }
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                                modifier = Modifier
                                                    .align(Alignment.BottomCenter)
                                                    .fillMaxWidth()
                                                    .height(26.dp)
                                                    .background(Color.Black.copy(alpha = 0.68f))
                                            ) {
                                                Text("用这版", color = HuangguoColors.MangoGold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // ControlNet pose skeleton + per-shot LoRA weight overrides (ComfyUI native)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "姿势骨架 (ControlNet) · 单镜角色 LoRA 权重（ComfyUI 原生生效）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val cn = draft.controlNetOverride
                        val hasPoseImg = !cn?.referenceImagePath.isNullOrBlank()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (hasPoseImg) {
                                Box(Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)).background(HuangguoColors.SurfaceCard)) {
                                    AsyncImage(
                                        model = File(cn!!.referenceImagePath.removePrefix("file://")),
                                        contentDescription = "姿势骨架参考图",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ChipButton(if (hasPoseImg) "更换骨架/姿态图" else "+ 选择姿势骨架参考图", hasPoseImg, enabled) {
                                        posePicker.launch("image/*")
                                    }
                                    if (hasPoseImg) {
                                        ChipButton("移除骨架", false, enabled) {
                                            draft = draft.copy(controlNetOverride = null)
                                            error = null
                                        }
                                    }
                                }
                                Text(
                                    text = if (hasPoseImg) "已挂载姿势图：双人体位/交叠动作将按骨架约束生成" else "可导入火柴人/OpenPose/实拍体位图防止双人穿模",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                        if (hasPoseImg && cn != null) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("预处理", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                                listOf(
                                    ComfyUiControlNetPreprocessor.OPENPOSE to "OpenPose姿态",
                                    ComfyUiControlNetPreprocessor.DEPTH to "Depth景深",
                                    ComfyUiControlNetPreprocessor.LINEART_ANIME to "动漫线稿",
                                    ComfyUiControlNetPreprocessor.CANNY to "Canny边缘",
                                    ComfyUiControlNetPreprocessor.NONE to "直连骨架图"
                                ).forEach { (prep, label) ->
                                    ChipButton(label, cn.preprocessor == prep, enabled) {
                                        draft = draft.copy(controlNetOverride = cn.copy(preprocessor = prep))
                                        error = null
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("ControlNet 权重", Modifier.weight(1f), fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                Text(String.format(Locale.US, "%.2f", cn.strength), fontSize = 11.5.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                            }
                            Slider(
                                value = cn.strength,
                                onValueChange = { v ->
                                    draft = draft.copy(controlNetOverride = cn.copy(strength = (v * 20f).roundToInt() / 20f))
                                    error = null
                                },
                                valueRange = 0.20f..1.20f,
                                enabled = enabled,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = cn.modelName,
                                onValueChange = { v ->
                                    draft = draft.copy(controlNetOverride = cn.copy(modelName = v.take(80)))
                                    error = null
                                },
                                label = { Text("ControlNet 模型文件名（留空则沿用全局配置）") },
                                singleLine = true,
                                readOnly = !enabled,
                                colors = studioFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "单镜 LoRA 权重覆写（${draft.loraOverrides.size}/4 个）",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            ChipButton("+ 添加 LoRA", false, enabled && draft.loraOverrides.size < 4) {
                                draft = draft.copy(loraOverrides = draft.loraOverrides + ShotLoraOverride())
                                error = null
                            }
                        }
                        draft.loraOverrides.forEachIndexed { idx, lora ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = lora.name,
                                        onValueChange = { v ->
                                            val updated = draft.loraOverrides.toMutableList().apply {
                                                this[idx] = lora.copy(name = v.take(80))
                                            }
                                            draft = draft.copy(loraOverrides = updated)
                                            error = null
                                        },
                                        label = { Text("LoRA 文件名（如 heroine_face.safetensors）") },
                                        singleLine = true,
                                        readOnly = !enabled,
                                        colors = studioFieldColors(),
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (enabled) {
                                        IconButton(
                                            onClick = {
                                                val updated = draft.loraOverrides.toMutableList().apply { removeAt(idx) }
                                                draft = draft.copy(loraOverrides = updated)
                                                error = null
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Rounded.Close, contentDescription = "删除 LoRA 覆写", tint = HuangguoColors.TextMuted, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("权重", Modifier.weight(1f), fontSize = 11.sp, color = HuangguoColors.TextMuted)
                                    Text(String.format(Locale.US, "%.2f", lora.modelWeight), fontSize = 11.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                                }
                                Slider(
                                    value = lora.modelWeight,
                                    onValueChange = { v ->
                                        val snapped = (v * 20f).roundToInt() / 20f
                                        val updated = draft.loraOverrides.toMutableList().apply {
                                            this[idx] = lora.copy(modelWeight = snapped, clipWeight = snapped)
                                        }
                                        draft = draft.copy(loraOverrides = updated)
                                        error = null
                                    },
                                    valueRange = 0.10f..1.50f,
                                    enabled = enabled,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { text ->
                            val override = text.takeUnless { it == preview.automaticPrompt }
                            draft = draft.withPromptOverride(activeMode, override)
                        },
                        label = { Text("${activeMode.label}最终提示词 · ${prompt.length} 字") }, modifier = Modifier.fillMaxWidth(),
                        readOnly = !enabled, minLines = 5, maxLines = 12, isError = prompt.isBlank(), colors = studioFieldColors()
                    )
                    if (preview.separateNegative) OutlinedTextField(
                        value = negative,
                        onValueChange = { text ->
                            val override = text.takeUnless { it == preview.automaticNegativePrompt }
                            draft = draft.withNegativeOverride(activeMode, override)
                        },
                        label = { Text("${activeMode.label}负向提示词（可留空）") }, modifier = Modifier.fillMaxWidth(),
                        readOnly = !enabled, maxLines = 5, colors = studioFieldColors()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val custom = promptOverride != null || (preview.separateNegative && negativeOverride != null)
                        Text(if (custom) "自定义 · 按原样发送，不再自动拼接" else "自动 · 跟随分镜与项目设定",
                            Modifier.weight(1f), fontSize = 12.sp, color = HuangguoColors.TextSecondary)
                        ChipButton("恢复自动", false, enabled && custom) {
                            draft = draft.withPromptOverride(activeMode, null).withNegativeOverride(activeMode, null)
                        }
                    }
                    if (!readOnly && onSetChapterPrompt != null) {
                        ChipButton("应用到整章${activeMode.label}", false, enabled && chapterIdle && !modeChanged) {
                            showChapterPrompt = true
                        }
                        if (modeChanged) {
                            Text("已切换模式，请先保存本镜后再应用到整章。", color = HuangguoColors.WarningInk, fontSize = 12.sp)
                        }
                        chapterMessage?.let {
                            Text(it, color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        }
                    }
                    val estimate = if (activeMode == preview.mode &&
                        promptOverride == preview.settings.activePromptOverride(activeMode) &&
                        negativeOverride == preview.settings.activeNegativeOverride(activeMode))
                        "约 ${preview.estimatedTokens} tokens · " else ""
                    Text("${estimate}下方保存按钮仅保存本镜设置。仅保存不会生图或修改剧本。",
                        color = HuangguoColors.TextMuted, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                }
                val warning = when {
                    isReadOnly -> "分镜已锁定或处理中，当前仅可查看"
                    refsOverLimit -> "请移除超出上限的手选图片"
                    prompt.isBlank() -> "${activeMode.label}最终提示词不能为空"
                    missingI2IRefs -> "图生图模式至少需要 1 张参考图，可仅保存草稿，或添加参考图/开启自动补图后再生成"
                    else -> error
                }
                val isErrorBanner = !isReadOnly && (error != null || refsOverLimit || prompt.isBlank())
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.InsetSurface),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(HuangguoColors.BorderSubtle))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (warning != null) {
                            val inkColor = if (isErrorBanner) HuangguoColors.ErrorInk else HuangguoColors.WarningInk
                            val bgColor = if (isErrorBanner) HuangguoColors.ErrorSoftBg else HuangguoColors.WarningSoftBg
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(bgColor)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (isReadOnly) Icons.Rounded.Lock else Icons.Rounded.Warning,
                                    contentDescription = null,
                                    tint = inkColor,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = warning,
                                    color = inkColor,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isReadOnly) {
                                OutlinedButton(
                                    onClick = ::copyPrompt,
                                    modifier = Modifier.weight(1f).height(48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = HuangguoColors.TextPrimary)
                                ) { Text("复制提示词", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                                Button(
                                    onClick = ::dismiss,
                                    modifier = Modifier.weight(1f).height(48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = HuangguoColors.SurfaceElevated,
                                        contentColor = HuangguoColors.TextPrimary
                                    )
                                ) { Text("关闭", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                            } else {
                                OutlinedButton(
                                    onClick = { save(false) },
                                    enabled = canSave && hasChanges,
                                    modifier = Modifier.weight(1f).height(48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = HuangguoColors.TextPrimary,
                                        disabledContentColor = HuangguoColors.TextMuted
                                    )
                                ) { Text("仅保存", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                                val actionLabel = when {
                                    saving -> "保存中…"
                                    hasKeyframe && hasChanges -> "保存并重绘"
                                    hasKeyframe -> "重新生成"
                                    hasChanges -> "保存并生成"
                                    else -> "直接生成"
                                }
                                Button(
                                    onClick = { save(true) },
                                    enabled = canSaveAndGenerate,
                                    modifier = Modifier.weight(1.5f).height(48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = HuangguoColors.MangoGold,
                                        contentColor = Color.White,
                                        disabledContainerColor = if (saving) HuangguoColors.MangoGold.copy(alpha = 0.8f)
                                            else HuangguoColors.SurfaceElevated,
                                        disabledContentColor = HuangguoColors.TextMuted
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp)
                                ) {
                                    if (saving) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = Color.White
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("保存中…", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                    } else {
                                        Text(actionLabel, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        if (hasChanges) {
                                            Spacer(Modifier.width(6.dp))
                                            Box(
                                                Modifier.size(6.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.White.copy(alpha = 0.92f))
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
    }
    if (showChapterPrompt && onSetChapterPrompt != null) {
        ChapterImagePromptDialog(
            title = "镜 #${shot.shotIndex} · 应用到整章${activeMode.label}", target = chapter,
            targetMode = activeMode, loadChapterModes = loadChapterModes,
            initialPrompt = prompt, source = preview.copy(settings = saved),
            enabled = enabled && chapterIdle && !modeChanged, onApply = onSetChapterPrompt,
            onDismiss = { showChapterPrompt = false },
            onSaved = { appliedMode, applied, message ->
                // Advance the save baseline without committing or discarding other local edits.
                val updatedSaved = saved.withPromptOverride(appliedMode, applied)
                val updatedDraft = draft.withPromptOverride(appliedMode, applied)
                saved = updatedSaved
                draft = updatedDraft
                error = null
                val stillDirty = updatedDraft.effectiveMode != updatedSaved.effectiveMode ||
                    updatedDraft.copy(mode = updatedSaved.mode) != updatedSaved
                chapterMessage = if (!stillDirty) message else "$message。本镜其他改动仍需单独保存。"
            }
        )
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false }, title = { Text("放弃本镜未保存的修改？") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("放弃修改") } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShotWardrobeDirectionCard(
    draft: ShotImageSettings,
    shotCharacterIds: List<String>,
    isI2I: Boolean,
    hasCustomPrompt: Boolean,
    enabled: Boolean,
    onDraftChange: (ShotImageSettings) -> Unit,
    onResetPromptOverride: () -> Unit
) {
    val suppressesAny = draft.wardrobeState.suppressesBaseWardrobe ||
        draft.characterWardrobeStates.values.any { it.suppressesBaseWardrobe }
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(HuangguoColors.InsetSurface).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "服装 / 仪态 · 当前：${draft.wardrobeState.label}",
            color = if (draft.wardrobeState == WardrobeDishevelment.NEAT) HuangguoColors.TextPrimary else HuangguoColors.MangoGold,
            fontSize = 12.sp, fontWeight = FontWeight.SemiBold
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WardrobeDishevelment.entries.forEach { state ->
                ChipButton(state.label, draft.wardrobeState == state, enabled) { onDraftChange(draft.copy(wardrobeState = state)) }
            }
        }
        if (shotCharacterIds.size >= 2) {
            shotCharacterIds.take(3).forEachIndexed { cIdx, cid ->
                val charState = draft.characterWardrobeStates[cid]
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("角${cIdx + 1}衣", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                    ChipButton("跟随整镜", charState == null, enabled) {
                        onDraftChange(draft.copy(characterWardrobeStates = draft.characterWardrobeStates - cid))
                    }
                    WardrobeDishevelment.entries.forEach { st ->
                        ChipButton(st.label, charState == st, enabled) {
                            onDraftChange(draft.copy(characterWardrobeStates = draft.characterWardrobeStates + (cid to st)))
                        }
                    }
                }
            }
        }
        if (suppressesAny) {
            Text("已启用褪衣防穿回锁：自动清空对应角色基础服饰、变体换装与连续性服饰锚点，防止跨格画回原衣物。", color = HuangguoColors.MangoGold, fontSize = 11.sp)
        }
        if (isI2I && draft.wardrobeState != WardrobeDishevelment.NEAT) {
            Text("图生图褪衣建议将上方「重绘幅度」调到 0.65 以上；0.45 微调档会优先保留原图衣物。", color = HuangguoColors.TextMuted, fontSize = 11.sp)
        }
        if (hasCustomPrompt) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("当前为自定义提示词，服装预设不会自动拼入。", color = HuangguoColors.WarningInk, fontSize = 11.sp, modifier = Modifier.weight(1f))
                ChipButton("恢复自动拼接", false, enabled, onResetPromptOverride)
            }
        }
    }
}
