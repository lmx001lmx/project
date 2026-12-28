package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterEndSnapshot
import com.huangguo.drama.comic.ComicCharacterStateSnapshot
import com.huangguo.drama.comic.ComicContinuity
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class EditableCharacterState(
    val uid: Int,
    val characterName: String = "",
    val outfitName: String = "",
    val outfitId: String = "",
    val wardrobeState: String = "",
    val injuryState: String = "",
    val emotionState: String = "",
    val heldItemsText: String = "",
    val notes: String = ""
) {
    fun toSnapshot(): ComicCharacterStateSnapshot = ComicCharacterStateSnapshot(
        characterName = characterName.trim(),
        outfitName = outfitName.trim(),
        outfitId = outfitId.trim(),
        wardrobeState = wardrobeState.trim(),
        injuryState = injuryState.trim(),
        emotionState = emotionState.trim(),
        heldItems = heldItemsText
            .split('、', ',', '，', ';', '；')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct(),
        notes = notes.trim()
    )

    companion object {
        fun fromSnapshot(uid: Int, snap: ComicCharacterStateSnapshot): EditableCharacterState =
            EditableCharacterState(
                uid = uid,
                characterName = snap.characterName,
                outfitName = snap.outfitName,
                outfitId = snap.outfitId,
                wardrobeState = snap.wardrobeState,
                injuryState = snap.injuryState,
                emotionState = snap.emotionState,
                heldItemsText = snap.heldItems.joinToString("、"),
                notes = snap.notes
            )
    }
}

private fun ComicChapterEndSnapshot?.comparable(): ComicChapterEndSnapshot? =
    this?.normalized()?.copy(updatedAtMs = 0L, manuallyEdited = false)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComicContinuityDialog(
    chapter: ComicChapter,
    isBusy: Boolean,
    loadBible: suspend () -> ComicBibleState?,
    onDismiss: () -> Unit,
    onSave: (notes: String, snapshot: ComicChapterEndSnapshot?, snapshotChanged: Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    val initialSnap = chapter.endSnapshot
    var notesDraft by remember(chapter.id, chapter.contentVersion) { mutableStateOf(chapter.continuityNotes) }
    var sceneName by remember(chapter.id, chapter.contentVersion) { mutableStateOf(initialSnap?.sceneName.orEmpty()) }
    var lightingOrWeather by remember(chapter.id, chapter.contentVersion) {
        mutableStateOf(initialSnap?.lightingOrWeather.orEmpty())
    }
    var locationNotes by remember(chapter.id, chapter.contentVersion) {
        mutableStateOf(initialSnap?.locationNotes.orEmpty())
    }
    var anchorPanelId by remember(chapter.id, chapter.contentVersion) {
        mutableStateOf(initialSnap?.anchorPanelId.orEmpty())
    }
    var anchorImagePath by remember(chapter.id, chapter.contentVersion) {
        mutableStateOf(initialSnap?.anchorImagePath.orEmpty())
    }
    var clearedSnapshot by remember(chapter.id, chapter.contentVersion) { mutableStateOf(false) }
    var nextUid by remember(chapter.id, chapter.contentVersion) {
        mutableIntStateOf((initialSnap?.characterStates?.size ?: 0) + 1)
    }
    var characterStates by remember(chapter.id, chapter.contentVersion) {
        mutableStateOf(
            initialSnap?.characterStates.orEmpty().mapIndexed { idx, state ->
                EditableCharacterState.fromSnapshot(idx + 1, state)
            }
        )
    }
    var extracting by remember(chapter.id, chapter.contentVersion) { mutableStateOf(false) }
    var extractHint by remember(chapter.id, chapter.contentVersion) { mutableStateOf("") }

    val overLimit = notesDraft.length > 200
    val fieldColors = warmPaperFieldColors()

    val candidateSnapshot = remember(
        sceneName,
        lightingOrWeather,
        locationNotes,
        anchorPanelId,
        anchorImagePath,
        characterStates,
        clearedSnapshot
    ) {
        if (clearedSnapshot) {
            null
        } else {
            val built = ComicChapterEndSnapshot(
                sceneName = sceneName,
                lightingOrWeather = lightingOrWeather,
                locationNotes = locationNotes,
                characterStates = characterStates.map { it.toSnapshot() },
                anchorPanelId = anchorPanelId,
                anchorImagePath = anchorImagePath,
                updatedAtMs = 0L,
                manuallyEdited = true
            ).normalized()
            built.takeIf { it.hasContent() }
        }
    }

    val snapshotChanged = candidateSnapshot.comparable() != initialSnap.comparable()

    AlertDialog(
        onDismissRequest = { if (!isBusy && !extracting) onDismiss() },
        containerColor = HuangguoColors.SurfaceCard,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("章节承接与话末快照", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                val badge = when {
                    clearedSnapshot -> "将清空"
                    initialSnap == null -> "未生成"
                    initialSnap.manuallyEdited -> "手动修订"
                    else -> "自动提取"
                }
                Text(
                    text = badge,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        clearedSnapshot -> HuangguoColors.ErrorInk
                        initialSnap?.manuallyEdited == true -> HuangguoColors.MangoGold
                        else -> HuangguoColors.TextMuted
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.InsetSurface)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "记录本章结束时的文字承接备注（限 200 字），供下一话脚本与分格生成衔接。",
                    fontSize = 12.sp,
                    color = HuangguoColors.TextMuted
                )
                OutlinedTextField(
                    value = notesDraft,
                    onValueChange = { notesDraft = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("章末承接备注") },
                    minLines = 2,
                    maxLines = 5,
                    isError = overLimit,
                    colors = fieldColors,
                    supportingText = {
                        Text(
                            text = "${notesDraft.length}/200",
                            fontSize = 11.sp,
                            color = if (overLimit) HuangguoColors.ErrorInk else HuangguoColors.TextMuted
                        )
                    }
                )

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "话末状态快照",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = HuangguoColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        enabled = !isBusy && !extracting,
                        onClick = {
                            extracting = true
                            extractHint = ""
                            scope.launch {
                                val result = runCatchingCancellable {
                                    withContext(Dispatchers.IO) {
                                        ComicContinuity.buildChapterEndSnapshot(
                                            chapter = chapter,
                                            bible = loadBible(),
                                            existing = null
                                        )
                                    }
                                }
                                result.onSuccess { snap ->
                                    clearedSnapshot = false
                                    sceneName = snap.sceneName
                                    lightingOrWeather = snap.lightingOrWeather
                                    locationNotes = snap.locationNotes
                                    anchorPanelId = snap.anchorPanelId
                                    anchorImagePath = snap.anchorImagePath
                                    var uid = nextUid
                                    characterStates = snap.characterStates.map {
                                        EditableCharacterState.fromSnapshot(uid++, it)
                                    }
                                    nextUid = uid
                                    extractHint = if (snap.hasContent()) {
                                        "已从本话提取 ${snap.characterStates.size} 位角色状态，确认后点击保存。"
                                    } else {
                                        "本话暂无可用分格内容可供提取。"
                                    }
                                }.onFailure {
                                    extractHint = "提取失败，请手动填写。"
                                }
                                extracting = false
                            }
                        }
                    ) { Text(if (extracting) "提取中…" else "从本话自动提取", fontSize = 12.sp) }
                }

                if (extractHint.isNotBlank()) {
                    Text(extractHint, fontSize = 11.5.sp, color = HuangguoColors.MangoGold)
                }

                if (anchorImagePath.isNotBlank()) {
                    val name = remember(anchorImagePath) { File(anchorImagePath).name.ifBlank { anchorImagePath } }
                    Text(
                        text = "跨话尾格锚点：$name${anchorPanelId.takeIf(String::isNotBlank)?.let { "（#$it）" }.orEmpty()}",
                        fontSize = 11.5.sp,
                        color = HuangguoColors.TextMuted
                    )
                } else {
                    Text(
                        text = "跨话尾格锚点：暂无（生成可用底图后自动绑定）",
                        fontSize = 11.5.sp,
                        color = HuangguoColors.TextMuted
                    )
                }

                OutlinedTextField(
                    value = sceneName,
                    onValueChange = {
                        clearedSnapshot = false
                        sceneName = it
                    },
                    label = { Text("话末场景") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = lightingOrWeather,
                    onValueChange = {
                        clearedSnapshot = false
                        lightingOrWeather = it
                    },
                    label = { Text("光影 / 天气（如 暴雨、霓虹、黄昏）") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = locationNotes,
                    onValueChange = {
                        clearedSnapshot = false
                        locationNotes = it
                    },
                    label = { Text("场景延续备注") },
                    minLines = 1,
                    maxLines = 3,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "角色状态（${characterStates.size}）",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        enabled = !isBusy && characterStates.size < 12,
                        onClick = {
                            clearedSnapshot = false
                            val uid = nextUid++
                            characterStates = characterStates + EditableCharacterState(uid = uid)
                        }
                    ) { Text("+ 添加角色状态", fontSize = 12.sp) }
                }

                characterStates.forEachIndexed { index, item ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = item.characterName,
                                onValueChange = { next ->
                                    clearedSnapshot = false
                                    characterStates = characterStates.toMutableList().also {
                                        it[index] = item.copy(characterName = next)
                                    }
                                },
                                label = { Text("角色名") },
                                singleLine = true,
                                colors = fieldColors,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    clearedSnapshot = false
                                    characterStates = characterStates.filterNot { it.uid == item.uid }
                                }
                            ) { Text("移除", color = HuangguoColors.ErrorInk, fontSize = 12.sp) }
                        }
                        OutlinedTextField(
                            value = item.outfitName,
                            onValueChange = { next ->
                                clearedSnapshot = false
                                characterStates = characterStates.toMutableList().also {
                                    it[index] = item.copy(outfitName = next)
                                }
                            },
                            label = { Text("服装名称") },
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = item.wardrobeState,
                            onValueChange = { next ->
                                clearedSnapshot = false
                                characterStates = characterStates.toMutableList().also {
                                    it[index] = item.copy(wardrobeState = next)
                                }
                            },
                            label = { Text("服装/外观细节（如 湿透破损）") },
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = item.injuryState,
                            onValueChange = { next ->
                                clearedSnapshot = false
                                characterStates = characterStates.toMutableList().also {
                                    it[index] = item.copy(injuryState = next)
                                }
                            },
                            label = { Text("伤势状态（如 左臂绷带、轻伤）") },
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = item.emotionState,
                            onValueChange = { next ->
                                clearedSnapshot = false
                                characterStates = characterStates.toMutableList().also {
                                    it[index] = item.copy(emotionState = next)
                                }
                            },
                            label = { Text("话末情绪（如 警惕、疲惫、决绝）") },
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = item.heldItemsText,
                            onValueChange = { next ->
                                clearedSnapshot = false
                                characterStates = characterStates.toMutableList().also {
                                    it[index] = item.copy(heldItemsText = next)
                                }
                            },
                            label = { Text("持物/道具（顿号或逗号分隔）") },
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = item.notes,
                            onValueChange = { next ->
                                clearedSnapshot = false
                                characterStates = characterStates.toMutableList().also {
                                    it[index] = item.copy(notes = next)
                                }
                            },
                            label = { Text("补充备注") },
                            singleLine = true,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (initialSnap != null || candidateSnapshot != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = !isBusy && !extracting,
                            onClick = {
                                clearedSnapshot = true
                                sceneName = ""
                                lightingOrWeather = ""
                                locationNotes = ""
                                anchorPanelId = ""
                                anchorImagePath = ""
                                characterStates = emptyList()
                                extractHint = "已清空草稿，保存后将清除手动修订并允许下次生成自动提取。"
                            }
                        ) { Text("清空快照", color = HuangguoColors.ErrorInk, fontSize = 12.sp) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isBusy && !extracting && !overLimit,
                onClick = {
                    onSave(notesDraft, candidateSnapshot, snapshotChanged)
                }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(
                enabled = !isBusy && !extracting,
                onClick = onDismiss
            ) { Text("取消") }
        }
    )
}
