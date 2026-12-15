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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.domain.NovelCharacterNameExtractor
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlin.math.abs

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CharacterAssetCard(
    char: CharacterAsset,
    characters: List<CharacterAsset>,
    busyAssetActions: Set<String>,
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>>,
    turnaroundCharacterIds: Set<String>,
    characterVoiceSpeeds: Map<String, Float>,
    editingOutfitCharId: String?,
    outfitDraft: String,
    mergingSourceCharId: String?,
    isCopyingRefImage: Boolean,
    isCopyingVoice: Boolean,
    isMergingCharacters: Boolean,
    onGenerateCharacterPortrait: (String) -> Unit,
    onGenerateCharacterTurnaround: (String) -> Unit,
    onPickRefImage: (String) -> Unit,
    onToggleOutfitEditor: (CharacterAsset) -> Unit,
    onOutfitDraftChange: (String) -> Unit,
    onCancelOutfitEdit: () -> Unit,
    onSaveOutfitEdit: (CharacterAsset) -> Unit,
    onPickVoice: (String) -> Unit,
    onAuditionCharacterVoice: (String) -> Unit,
    onToggleMergeSource: (String) -> Unit,
    onMergeInto: (sourceId: String, targetId: String) -> Unit,
    onUpdateCharacterVoiceSpeed: (String, Float) -> Unit,
    onOpenTurnaroundPreview: (CharacterAsset) -> Unit,
    onSaveCharacterToGlobalLibrary: ((String) -> Unit)?,
    onOpenCharacterVariants: ((String) -> Unit)?,
    onDeleteCharacter: (String) -> Unit
) {
    val portraitModel = resolveImageModel(char.referenceImageUrl)
    val portraitBusy = "portrait:${char.id}" in busyAssetActions
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(if (portraitModel != null) RoundedCornerShape(10.dp) else CircleShape)
                .background(Color(char.accentColor))
                .then(
                    if (portraitModel != null) {
                        Modifier.border(
                            1.dp,
                            HuangguoColors.MangoGold.copy(alpha = 0.5f),
                            RoundedCornerShape(10.dp)
                        )
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = char.name.take(1),
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold
            )
            if (portraitModel != null) {
                AsyncImage(
                    model = portraitModel,
                    contentDescription = "${char.name}定妆照",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(char.name, color = HuangguoColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = char.roleTag,
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            if (char.roleTag == "待确认" && NovelCharacterNameExtractor.isNarrativeFragment(char.name)) {
                Text(
                    text = "疑似正文片段，请对照原著。确认误识别后可在本卡片删除。",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp
                )
            }
            val outfitBusy = "outfit:${char.id}" in busyAssetActions
            val voiceBusy = "voice:${char.id}" in busyAssetActions
            val hasVoiceRef = char.voiceReferencePath.isNotBlank() || char.voiceReferenceUrl.isNotBlank()
            val appearance = characterAppearanceIndex[char.id]
            if (appearance != null && (appearance.first.isNotEmpty() || appearance.second > 0)) {
                val chaptersText = if (appearance.first.isNotEmpty()) {
                    "第 ${appearance.first.joinToString("、")} 章"
                } else {
                    "未分配章"
                }
                Text(
                    text = "登场：$chaptersText · 共 ${appearance.second} 镜",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.InfoSoftBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text("外貌锚点：${char.appearancePrompt}", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            Text(
                text = "服饰造型：${char.wardrobePrompt} · ${if (char.voiceId.isBlank()) "音色待确认" else "音色ID：${char.voiceId}"}",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp
            )
            Text(
                text = "本集着装/状态：${char.outfitState.ifBlank { "默认造型" }}",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp
            )
            val hasTurnaround = char.id in turnaroundCharacterIds
            val turnaroundBusy = "turnaround:${char.id}" in busyAssetActions
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (hasVoiceRef) "已绑定参考干声" else "未绑定参考干声",
                    color = if (hasVoiceRef) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
                Text(
                    text = if (hasTurnaround) "已生成三视图" else "未生成三视图",
                    color = if (hasTurnaround) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (hasTurnaround) HuangguoColors.SuccessSoftBg else HuangguoColors.InsetSurface)
                        .then(
                            if (hasTurnaround) {
                                Modifier
                                    .border(
                                        1.dp,
                                        HuangguoColors.EmeraldDone.copy(alpha = 0.45f),
                                        RoundedCornerShape(6.dp)
                                    )
                                    .clickable { onOpenTurnaroundPreview(char) }
                            } else {
                                Modifier
                            }
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            val activeVoiceSpeed = characterVoiceSpeeds[char.id] ?: 1.0f
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                Text(
                    text = "语速：",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
                listOf(
                    0.85f to "0.85x",
                    1.0f to "1.0x",
                    1.15f to "1.15x",
                    1.25f to "1.25x"
                ).forEach { (speedVal, speedLabel) ->
                    ChipButton(
                        label = speedLabel,
                        selected = abs(activeVoiceSpeed - speedVal) < 0.01f
                    ) {
                        onUpdateCharacterVoiceSpeed(char.id, speedVal)
                    }
                }
            }
            if (char.referenceImageUrl.isNotBlank()) {
                Text("参考图：${char.referenceImageUrl}", color = HuangguoColors.SkyProcessing, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChipButton(
                    label = if (portraitBusy) "生成定妆照中..." else "一键定妆照",
                    selected = portraitModel != null,
                    enabled = !portraitBusy
                ) { onGenerateCharacterPortrait(char.id) }
                ChipButton(
                    label = if (turnaroundBusy) "生成三视图中..." else "生成三视图设定表",
                    selected = hasTurnaround,
                    enabled = !turnaroundBusy
                ) { onGenerateCharacterTurnaround(char.id) }
                val charRefImgBusy = "char_ref_img:${char.id}" in busyAssetActions
                ChipButton(
                    label = if (charRefImgBusy) "导入参考图中..." else "相册导入参考图",
                    selected = false,
                    enabled = !charRefImgBusy && !isCopyingRefImage
                ) {
                    onPickRefImage(char.id)
                }
                ChipButton(
                    label = if (outfitBusy) "更新着装中..." else "更新着装状态",
                    selected = editingOutfitCharId == char.id,
                    enabled = !outfitBusy
                ) {
                    onToggleOutfitEditor(char)
                }
                ChipButton(
                    label = if (voiceBusy) "绑定干声中..." else "绑定参考干声 (5-10s)",
                    selected = hasVoiceRef,
                    enabled = !voiceBusy && !isCopyingVoice
                ) {
                    onPickVoice(char.id)
                }
                val auditionBusy = "audition:${char.id}" in busyAssetActions
                ChipButton(
                    label = if (auditionBusy) "生成试听中..." else "试听声纹",
                    selected = false,
                    enabled = !auditionBusy
                ) {
                    onAuditionCharacterVoice(char.id)
                }
                if (characters.size >= 2) {
                    ChipButton(
                        label = if (mergingSourceCharId == char.id) "收起合并" else "合并重复角色",
                        selected = mergingSourceCharId == char.id,
                        enabled = !isMergingCharacters
                    ) {
                        onToggleMergeSource(char.id)
                    }
                }
                if (onSaveCharacterToGlobalLibrary != null) {
                    ChipButton(
                        label = "存入全局库",
                        selected = false,
                        enabled = true
                    ) {
                        onSaveCharacterToGlobalLibrary(char.id)
                    }
                }
                if (onOpenCharacterVariants != null) {
                    ChipButton(
                        label = "视觉变体",
                        selected = false,
                        enabled = true
                    ) {
                        onOpenCharacterVariants(char.id)
                    }
                }
            }
            if (characters.size >= 2 && mergingSourceCharId == char.id) {
                val otherChars = characters.filter { it.id != char.id }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "将「${char.name}」并入目标角色：",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        otherChars.forEach { target ->
                            ChipButton(
                                label = "并入 ${target.name}",
                                selected = false,
                                enabled = !isMergingCharacters
                            ) {
                                onMergeInto(char.id, target.id)
                            }
                        }
                    }
                }
            }
            if (editingOutfitCharId == char.id) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.SurfaceDark)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = outfitDraft,
                        onValueChange = onOutfitDraftChange,
                        label = { Text("本集服装/状态") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = onCancelOutfitEdit) {
                            Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        }
                        TextButton(
                            enabled = !outfitBusy,
                            onClick = { onSaveOutfitEdit(char) }
                        ) {
                            Text("保存", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        StudioDeleteButton(char.id, "角色", char.name, onDeleteCharacter)
    }
}
