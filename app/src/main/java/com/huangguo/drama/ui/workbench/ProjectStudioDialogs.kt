package com.huangguo.drama.ui.workbench

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun DestructiveActionDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    confirmLabel: String = "确认删除",
    dismissLabel: String = "取消"
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text(title, color = HuangguoColors.TextPrimary) },
        text = { Text(message, color = HuangguoColors.TextSecondary) },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel, color = HuangguoColors.TextSecondary) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmLabel, color = HuangguoColors.CrimsonHot) }
        }
    )
}

@Composable
internal fun StudioDeleteButton(
    targetId: String,
    targetType: String,
    targetName: String,
    onDelete: (String) -> Unit
) {
    var confirming by remember(targetType, targetId) { mutableStateOf(false) }
    IconButton(onClick = { confirming = true }) {
        Icon(Icons.Rounded.Delete, contentDescription = "删除$targetType", tint = HuangguoColors.TextMuted)
    }
    if (confirming) {
        DestructiveActionDialog(
            title = "确认删除$targetType？",
            message = "将删除$targetType「$targetName」。此操作无法撤销。",
            onDismiss = { confirming = false },
            onConfirm = {
                confirming = false
                onDelete(targetId)
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditShotDialog(
    shot: StoryboardShot,
    errorMessage: String? = null,
    saving: Boolean = false,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    onUploadLocalImage: suspend (File) -> Result<String>,
    onDismiss: () -> Unit,
    onSave: (StoryboardShot) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var visualPrompt by remember(shot.id) { mutableStateOf(shot.visualPrompt) }
    var dialogue by remember(shot.id) { mutableStateOf(shot.dialogue) }
    var narration by remember(shot.id) { mutableStateOf(shot.narration) }
    var firstFrameUrl by remember(shot.id) { mutableStateOf(shot.firstFrameUrl) }
    var keyframeLocalPath by remember(shot.id) { mutableStateOf(shot.keyframeLocalPath) }
    var uploadNotice by remember(shot.id) { mutableStateOf<String?>(null) }
    var isUploadingImage by remember(shot.id) { mutableStateOf(false) }
    var camera by remember(shot.id) { mutableStateOf(shot.cameraMovement) }
    var scale by remember(shot.id) { mutableStateOf(shot.scale) }
    var duration by remember(shot.id) { mutableIntStateOf(shot.durationSeconds) }
    var selectedCharIds by remember(shot.id) { mutableStateOf(shot.characterIds.toSet()) }
    var selectedSceneId by remember(shot.id) { mutableStateOf(shot.sceneId) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !isUploadingImage) {
            scope.launch {
                isUploadingImage = true
                uploadNotice = "正在读取相册图片..."
                try {
                    val copied = cacheStudioMedia(context, uri, "picked_frame_", ".jpg", StudioMediaLimit.IMAGE)
                    keyframeLocalPath = copied.absolutePath
                    uploadNotice = "已选相册图片，正在上传图床..."
                    uploadNotice = onUploadLocalImage(copied).fold(
                        onSuccess = { url ->
                            firstFrameUrl = url
                            "图床上传成功，已填入首帧 URL"
                        },
                        onFailure = { "已保存本地预览（${it.message}）" }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    uploadNotice = "图片处理失败：${e.message}"
                } finally {
                    isUploadingImage = false
                }
            }
        }
    }

    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismiss() }
            .padding(horizontal = 18.dp, vertical = 24.dp)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = HuangguoColors.SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("编辑镜 #${shot.shotIndex}", color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                OutlinedTextField(value = visualPrompt, onValueChange = { visualPrompt = it }, label = { Text("画面 Prompt 描述") }, minLines = 2, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = dialogue, onValueChange = { dialogue = it }, label = { Text("角色台词 (Dialogue)") }, singleLine = true, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = narration, onValueChange = { narration = it }, label = { Text("旁白 (Narration)") }, minLines = 2, maxLines = 4, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = firstFrameUrl, onValueChange = { firstFrameUrl = it }, label = { Text("首帧参考图 URL (图生视频选填)") }, singleLine = true, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChipButton(
                        label = if (isUploadingImage) "上传中..." else "从相册选首帧图并上传",
                        selected = false,
                        enabled = !isUploadingImage
                    ) {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    if (!uploadNotice.isNullOrBlank()) {
                        Text(uploadNotice.orEmpty(), color = HuangguoColors.MangoGold, fontSize = 10.sp)
                    }
                }
                Text("景别与运镜", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ShotScale.entries.forEach { s ->
                        ChipButton(s.label, scale == s) { scale = s }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CameraMovement.entries.forEach { c ->
                        ChipButton(c.label, camera == c) { camera = c }
                    }
                }
                if (characters.isNotEmpty()) {
                    Text("出场角色一致性绑定", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        characters.forEach { ch ->
                            val picked = ch.id in selectedCharIds
                            ChipButton(ch.name, picked) {
                                selectedCharIds = if (picked) selectedCharIds - ch.id else selectedCharIds + ch.id
                            }
                        }
                    }
                }
                if (scenes.isNotEmpty()) {
                    Text("绑定场景一致性资产", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton("不绑定", selectedSceneId.isBlank()) { selectedSceneId = "" }
                        scenes.forEach { sc ->
                            ChipButton(sc.name, selectedSceneId == sc.id) { selectedSceneId = sc.id }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("时长：", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    listOf(5, 6, 8, 10).forEach { sec ->
                        ChipButton("${sec}s", duration == sec) { duration = sec }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (errorMessage != null) Text(errorMessage, color = HuangguoColors.MangoGold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss, enabled = !saving) { Text("取消", color = HuangguoColors.TextSecondary) }
                TextButton(enabled = !saving && !isUploadingImage, onClick = {
                onSave(
                    shot.copy(
                        visualPrompt = visualPrompt,
                        dialogue = dialogue,
                        narration = narration,
                        firstFrameUrl = firstFrameUrl,
                        keyframeLocalPath = keyframeLocalPath,
                        sceneId = selectedSceneId,
                        cameraMovement = camera,
                        scale = scale,
                        durationSeconds = duration,
                        characterIds = selectedCharIds.toList()
                    )
                )
                }) {
                    Text("保存", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            }
        }
        }
    }
}

@Composable
internal fun ProjectTheaterDialog(
    episodes: List<com.huangguo.drama.domain.model.TheaterEpisodeItem>,
    initialId: String,
    aspectRatio: String,
    onDismiss: () -> Unit
) {
    var selected by androidx.compose.runtime.saveable.rememberSaveable(initialId) { mutableStateOf(initialId) }
    val current = episodes.firstOrNull { it.id == selected } ?: episodes.firstOrNull()
    Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(HuangguoColors.SurfaceCard).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("本机影视剧场", color = HuangguoColors.TextPrimary, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("返回工作台", color = HuangguoColors.MangoGold) }
            }
            if (current == null) {
                Text("本项目还没有发布的剧集。请先合成并发布一集。", color = HuangguoColors.TextSecondary)
            } else {
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(episodes.size, key = { episodes[it].id }) { index ->
                        val episode = episodes[index]
                        ChipButton("第 ${episode.episodeNumber} 集", current.id == episode.id) { selected = episode.id }
                    }
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    androidx.compose.runtime.key(current.id, current.videoUri) {
                        InlineCinemaPreviewPlayer(current.videoUri, aspectRatio, "第 ${current.episodeNumber} 集 · ${current.title}")
                    }
                    Text(current.synopsis, color = HuangguoColors.TextSecondary)
                }
            }
        }
    }
}

@Composable
internal fun VideoSequencePreviewDialog(
    preview: StudioPreview,
    aspectRatio: String,
    onAddQuickReviewNote: ((shotId: String, tag: ReviewIssueTag, comment: String) -> Unit)? = null,
    reviewNotes: List<ShotReviewNote> = emptyList(),
    onAddQuickReviewNoteWithTimestamp: ((shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> Unit)? = null,
    onCaptureCurrentFrameAsNextFirstFrame: ((shotId: String, sourceTimestampMs: Long) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(HuangguoColors.SurfaceDark)
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (preview.renderedVideoPath != null) {
                InlineCinemaPreviewPlayer(
                    videoPath = preview.renderedVideoPath,
                    film = preview.film,
                    aspectRatio = aspectRatio,
                    title = "成片审片台",
                    clips = preview.clips,
                    onAddQuickReviewNote = onAddQuickReviewNote,
                    onAddQuickReviewNoteWithTimestamp = onAddQuickReviewNoteWithTimestamp,
                    reviewNotes = reviewNotes,
                    onCaptureFilmFrame = preview.captureFilmFrame
                )
            } else {
                InlineCinemaPreviewPlaylist(
                    clips = preview.clips,
                    aspectRatio = aspectRatio,
                    title = "未渲染整集预演",
                    bgmPath = preview.bgmPath,
                    bgmVolume = preview.bgmVolume,
                    onAddQuickReviewNote = onAddQuickReviewNote,
                    onAddQuickReviewNoteWithTimestamp = onAddQuickReviewNoteWithTimestamp,
                    reviewNotes = reviewNotes,
                    onCaptureCurrentFrameAsNextFirstFrame = onCaptureCurrentFrameAsNextFirstFrame,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onDismiss) {
                Text("关闭预演", color = HuangguoColors.TextPrimary)
            }
        }
    }
}

@Composable
fun ProjectStyleTemplateDialog(
    templates: List<Pair<String, String>>,
    currentProjectTitle: String = "",
    selectedTemplateId: String? = null,
    onApplyTemplate: (templateId: String, templateName: String) -> Unit,
    onExportCurrentTemplate: ((templateName: String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var activeId by remember(selectedTemplateId, templates) {
        mutableStateOf(selectedTemplateId ?: templates.firstOrNull()?.first)
    }
    var exportName by remember(currentProjectTitle) {
        mutableStateOf(
            if (currentProjectTitle.isNotBlank()) "${currentProjectTitle}风格模板" else "我的风格模板"
        )
    }
    val activeTemplate = templates.firstOrNull { it.first == activeId }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = HuangguoColors.SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "项目风格模板",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "选择内置或已保存模板一键套用，或将当前项目配置导出为新模板",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp
                )
                if (templates.isEmpty()) {
                    Text(
                        text = "暂无可用风格模板",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        templates.forEach { (templateId, templateName) ->
                            val selected = activeId == templateId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                    .border(
                                        1.dp,
                                        if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable { activeId = templateId }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = templateName,
                                        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = templateId,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (selected) "已选中" else "选择",
                                    color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
                if (onExportCurrentTemplate != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = exportName,
                            onValueChange = { exportName = it },
                            label = { Text("导出模板名称") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            ChipButton(
                                label = "导出当前项目模板",
                                selected = true
                            ) {
                                onExportCurrentTemplate(exportName.trim().ifBlank { "自定义风格模板" })
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("关闭", color = HuangguoColors.TextSecondary)
                    }
                    TextButton(
                        enabled = activeTemplate != null,
                        onClick = {
                            activeTemplate?.let { (id, name) ->
                                onApplyTemplate(id, name)
                            }
                        }
                    ) {
                        Text(
                            text = "一键套用",
                            color = if (activeTemplate != null) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
