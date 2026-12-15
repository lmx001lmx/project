package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectLifecycleStore
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CreateDramaProjectDialog(
    draftTitle: String,
    draftGenre: DramaGenre,
    draftLogline: String,
    draftAspectRatio: VideoAspectRatio,
    draftProviderId: String,
    selectedTemplateId: String?,
    availableTemplates: List<Pair<String, String>>,
    onDraftTitleChange: (String) -> Unit,
    onDraftGenreChange: (DramaGenre) -> Unit,
    onDraftLoglineChange: (String) -> Unit,
    onDraftAspectRatioChange: (VideoAspectRatio) -> Unit,
    onDraftProviderIdChange: (String) -> Unit,
    onSelectedTemplateIdChange: (String?) -> Unit,
    onDismiss: () -> Unit,
    onConfirmCreate: () -> Unit
) {
    StudioBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding().verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("立项新小说项目", color = HuangguoColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = draftTitle,
                onValueChange = onDraftTitleChange,
                label = { Text("小说项目名称") },
                singleLine = true,
                colors = workbenchFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            if (availableTemplates.isNotEmpty()) {
                Text("可选风格模板", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item(key = "no_template") {
                        val selected = selectedTemplateId == null
                        Text(
                            text = "自定义",
                            color = if (selected) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                .clickable { onSelectedTemplateIdChange(null) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                    items(availableTemplates, key = { it.first }) { (templateId, templateName) ->
                        val selected = selectedTemplateId == templateId
                        Text(
                            text = templateName,
                            color = if (selected) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                .clickable { onSelectedTemplateIdChange(templateId) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
            Text("题材分类", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val selectable = DramaGenre.entries.filter { it != DramaGenre.ALL && it != DramaGenre.MY_WORKS }
                selectable.forEach { g ->
                    val selected = g == draftGenre
                    Text(
                        text = g.label,
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                            .clickable { onDraftGenreChange(g) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            OutlinedTextField(
                value = draftLogline,
                onValueChange = onDraftLoglineChange,
                label = { Text("核心剧情梗概 / 故事主线") },
                minLines = 2,
                maxLines = 3,
                colors = workbenchFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Text("成片画幅比例", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VideoAspectRatio.entries.forEach { ratio ->
                    val selected = ratio == draftAspectRatio
                    Text(
                        text = ratio.displayName,
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable { onDraftAspectRatioChange(ratio) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            Text("默认第三方视频模型", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VideoProviderType.entries.forEach { p ->
                    val selected = p.id == draftProviderId
                    Text(
                        text = p.shortBadge,
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                            .clickable { onDraftProviderIdChange(p.id) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
                TextButton(onClick = onConfirmCreate) {
                    Text("创建并进入工作台", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
internal fun ProjectPermanentDeleteDialog(
    target: DramaProject,
    onDismiss: () -> Unit,
    onConfirmDelete: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        titleContentColor = HuangguoColors.TextPrimary,
        textContentColor = HuangguoColors.TextSecondary,
        title = {
            Text(
                text = "确认删除项目「${target.title}」？",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(text = "将永久删除该项目及本地音视频素材，此操作不可恢复。")
        },
        confirmButton = {
            TextButton(onClick = { onConfirmDelete(target.id) }) {
                Text(
                    text = "确认删除",
                    color = HuangguoColors.CrimsonHot,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "取消",
                    color = HuangguoColors.TextSecondary
                )
            }
        }
    )
}

@Composable
internal fun ProjectPurgeTrashDialog(
    target: DramaProject,
    onDismiss: () -> Unit,
    onConfirmPurge: (DramaProject) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        titleContentColor = HuangguoColors.TextPrimary,
        textContentColor = HuangguoColors.TextSecondary,
        title = {
            Text(
                text = "确认彻底删除「${target.title}」？",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(text = "将永久清除该项目、本地音视频素材及回收站记录，此操作不可恢复。")
        },
        confirmButton = {
            TextButton(onClick = { onConfirmPurge(target) }) {
                Text(
                    text = "彻底删除",
                    color = HuangguoColors.CrimsonHot,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "取消",
                    color = HuangguoColors.TextSecondary
                )
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProjectTagsEditorDialog(
    target: DramaProject,
    activeTags: List<String>,
    draftTagsList: List<String>,
    draftTagInput: String,
    onDraftTagsListChange: (List<String>) -> Unit,
    onDraftTagInputChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSaveTags: (List<String>) -> Unit
) {
    val suggestedTags = activeTags.filter { candidate ->
        draftTagsList.none { it.equals(candidate, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        titleContentColor = HuangguoColors.TextPrimary,
        textContentColor = HuangguoColors.TextSecondary,
        title = {
            Text(
                text = "编辑项目标签",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "项目：${target.title}（最多 ${ProjectLifecycleStore.MAX_TAGS_PER_PROJECT} 个标签）",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = draftTagInput,
                        onValueChange = onDraftTagInputChange,
                        label = { Text("输入标签（逗号分隔）") },
                        placeholder = { Text("如：古装, 爆款, 优先制作", fontSize = 12.sp) },
                        singleLine = true,
                        colors = workbenchFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "添加",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.MangoGold)
                            .clickable {
                                val parsed = parseProjectTagsInput(draftTagInput)
                                if (parsed.isNotEmpty()) {
                                    val merged = ArrayList(draftTagsList)
                                    for (t in parsed) {
                                        if (merged.size >= ProjectLifecycleStore.MAX_TAGS_PER_PROJECT) break
                                        if (merged.none { it.equals(t, ignoreCase = true) }) {
                                            merged += t
                                        }
                                    }
                                    onDraftTagsListChange(merged)
                                    onDraftTagInputChange("")
                                }
                            }
                            .padding(horizontal = 11.dp, vertical = 9.dp)
                    )
                }
                if (draftTagsList.isNotEmpty()) {
                    Text(
                        text = "当前标签（点击 × 移除）",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        draftTagsList.forEach { tag ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(HuangguoColors.InfoSoftBg)
                                    .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                                    .clickable {
                                        onDraftTagsListChange(draftTagsList.filterNot { it.equals(tag, ignoreCase = true) })
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "#$tag",
                                    color = HuangguoColors.SkyProcessing,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "移除标签 $tag",
                                    tint = HuangguoColors.SkyProcessing,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = "暂无标签，可在上方输入或点击下方已有标签快速添加",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                if (suggestedTags.isNotEmpty()) {
                    Text(
                        text = "快捷复用已有标签",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        suggestedTags.take(10).forEach { tag ->
                            Text(
                                text = "+ #$tag",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(HuangguoColors.SurfaceElevated)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                                    .clickable {
                                        if (draftTagsList.size < ProjectLifecycleStore.MAX_TAGS_PER_PROJECT &&
                                            draftTagsList.none { it.equals(tag, ignoreCase = true) }
                                        ) {
                                            onDraftTagsListChange(draftTagsList + tag)
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val extra = parseProjectTagsInput(draftTagInput)
                    val finalTags = ArrayList(draftTagsList)
                    for (t in extra) {
                        if (finalTags.size >= ProjectLifecycleStore.MAX_TAGS_PER_PROJECT) break
                        if (finalTags.none { it.equals(t, ignoreCase = true) }) {
                            finalTags += t
                        }
                    }
                    onSaveTags(finalTags)
                }
            ) {
                Text(
                    text = "保存标签",
                    color = HuangguoColors.MangoGold,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "取消",
                    color = HuangguoColors.TextSecondary
                )
            }
        }
    )
}

@Composable
internal fun workbenchFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)
