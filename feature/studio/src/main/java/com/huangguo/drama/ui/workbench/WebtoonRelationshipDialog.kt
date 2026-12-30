package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectWebtoonScriptState
import com.huangguo.drama.data.RelationshipIntimacyStage
import com.huangguo.drama.data.RelationshipPowerDynamic
import com.huangguo.drama.data.RelationshipUpdateProposal
import com.huangguo.drama.data.WebtoonRelationshipCard
import com.huangguo.drama.data.WebtoonTensionArcPreset
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 剧本页顶通增强工具条：一键切换整场戏张力阶梯预设，并管理跨章双人关系状态卡。
 */
@Composable
internal fun WebtoonScriptTensionAndRelationshipBar(
    projectId: String,
    characters: List<CharacterAsset>,
    wave8Actions: StudioWave8Actions,
    scope: CoroutineScope,
    onStatus: (String) -> Unit
) {
    val loadState = wave8Actions.onLoadWebtoonScriptState ?: return
    var scriptState by remember(projectId) {
        mutableStateOf(ProjectWebtoonScriptState(projectId = projectId))
    }
    var showRelDialog by remember(projectId) { mutableStateOf(false) }
    var showVoiceDialog by remember(projectId) { mutableStateOf(false) }
    var charProfiles by remember(projectId) { mutableStateOf<List<CharacterContinuityProfile>>(emptyList()) }

    LaunchedEffect(projectId) {
        loadState(projectId).onSuccess { scriptState = it }
        wave8Actions.continuityV2?.loadCharacterProfiles?.invoke(projectId)?.onSuccess { charProfiles = it }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "顶通张力阶梯 & 跨章关系卡",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (wave8Actions.onUpdateAutoLockRelationships != null) {
                        ChipButton(
                            label = if (scriptState.autoLockProposals) "自动锁死" else "手动审阅",
                            selected = scriptState.autoLockProposals,
                            enabled = true
                        ) {
                            val nextEnabled = !scriptState.autoLockProposals
                            val toggleFn = wave8Actions.onUpdateAutoLockRelationships ?: return@ChipButton
                            scope.launch {
                                toggleFn(projectId, nextEnabled).onSuccess { updated ->
                                    scriptState = updated
                                    onStatus(
                                        if (nextEnabled) "已开启跨章关系自动锁死（批量连载将自动升级阶段并写入新称呼）"
                                        else "已切回手动审阅关系更新提案"
                                    )
                                }.onFailure { err ->
                                    onStatus("更新自动锁死开关失败：${err.message ?: "未知错误"}")
                                }
                            }
                        }
                    }
                    if (wave8Actions.continuityV2?.onSaveCharacterProfile != null && characters.isNotEmpty()) {
                        TextButton(onClick = { showVoiceDialog = true }) {
                            Text(
                                "说话指纹",
                                fontSize = 11.sp,
                                color = HuangguoColors.TextSecondary
                            )
                        }
                    }
                    TextButton(onClick = { showRelDialog = true }) {
                        val badgeSuffix = if (scriptState.pendingProposals.isNotEmpty()) "·待审${scriptState.pendingProposals.size}" else ""
                        Text(
                            "关系卡 (${scriptState.relationships.size})$badgeSuffix",
                            fontSize = 11.sp,
                            color = HuangguoColors.MangoGold
                        )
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
                Text("张力", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                WebtoonTensionArcPreset.entries.forEach { preset ->
                    ChipButton(
                        label = preset.shortBadge,
                        selected = scriptState.tensionArcPreset == preset,
                        enabled = true
                    ) {
                        val updater = wave8Actions.onUpdateTensionArcPreset ?: return@ChipButton
                        scope.launch {
                            updater(projectId, preset).onSuccess { updated ->
                                scriptState = updated
                                onStatus("已切换拆镜张力阶梯：${preset.label}")
                            }.onFailure { err ->
                                onStatus("切换拆镜张力阶梯失败：${err.message ?: "未知错误"}")
                            }
                        }
                    }
                }
            }
            if (scriptState.relationships.isNotEmpty()) {
                val preview = scriptState.relationships.take(2).joinToString(" ｜ ") {
                    "${it.characterAName}×${it.characterBName}·${it.intimacyStage.label}"
                }
                Text(
                    "当前生效关系：$preview",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            if (scriptState.pendingProposals.isNotEmpty()) {
                Text(
                    "话末新提炼 ${scriptState.pendingProposals.size} 条关系更新建议，点右上角「关系卡」审阅采纳。",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp
                )
            }
        }
    }

    val saveVoiceProfile = wave8Actions.continuityV2?.onSaveCharacterProfile
    if (showVoiceDialog && saveVoiceProfile != null) {
        CharacterVoiceFingerprintDialog(
            characters = characters,
            profiles = charProfiles,
            onSave = { profile ->
                scope.launch {
                    saveVoiceProfile(projectId, profile).onSuccess { next ->
                        charProfiles = next
                        val name = characters.firstOrNull { it.id == profile.characterId }?.name.orEmpty()
                        onStatus("已保存「$name」说话指纹与口癖约束")
                    }.onFailure {
                        onStatus("保存说话指纹失败：${it.message ?: "未知错误"}")
                    }
                }
            },
            onDismiss = { showVoiceDialog = false }
        )
    }

    if (showRelDialog) {
        WebtoonRelationshipCardsDialog(
            projectId = projectId,
            characters = characters,
            cards = scriptState.relationships,
            pendingProposals = scriptState.pendingProposals,
            onAcceptProposal = { proposalId ->
                val fn = wave8Actions.onAcceptRelationshipProposal ?: return@WebtoonRelationshipCardsDialog
                scope.launch {
                    fn(projectId, proposalId).onSuccess { next ->
                        scriptState = next
                        onStatus("已采纳关系更新提案并写回关系卡")
                    }.onFailure { err ->
                        onStatus("采纳关系更新提案失败：${err.message ?: "未知错误"}")
                    }
                }
            },
            onDismissProposal = { proposalId ->
                val fn = wave8Actions.onDismissRelationshipProposal ?: return@WebtoonRelationshipCardsDialog
                scope.launch {
                    fn(projectId, proposalId).onSuccess { next ->
                        scriptState = next
                        onStatus("已忽略该条关系更新建议")
                    }.onFailure { err ->
                        onStatus("忽略关系更新建议失败：${err.message ?: "未知错误"}")
                    }
                }
            },
            onUpsert = { card ->
                val fn = wave8Actions.onUpsertRelationshipCard ?: return@WebtoonRelationshipCardsDialog
                scope.launch {
                    fn(projectId, card).onSuccess { next ->
                        scriptState = scriptState.copy(relationships = next)
                        onStatus("已保存跨章关系卡：${card.characterAName} × ${card.characterBName}")
                    }.onFailure { err ->
                        onStatus("保存跨章关系卡失败：${err.message ?: "未知错误"}")
                    }
                }
            },
            onDelete = { cardId ->
                val fn = wave8Actions.onDeleteRelationshipCard ?: return@WebtoonRelationshipCardsDialog
                scope.launch {
                    fn(projectId, cardId).onSuccess { next ->
                        scriptState = scriptState.copy(relationships = next)
                        onStatus("已删除关系状态卡")
                    }.onFailure { err ->
                        onStatus("删除关系状态卡失败：${err.message ?: "未知错误"}")
                    }
                }
            },
            onDismiss = { showRelDialog = false }
        )
    }
}

@Composable
private fun WebtoonRelationshipCardsDialog(
    projectId: String,
    characters: List<CharacterAsset>,
    cards: List<WebtoonRelationshipCard>,
    pendingProposals: List<RelationshipUpdateProposal> = emptyList(),
    onAcceptProposal: (String) -> Unit = {},
    onDismissProposal: (String) -> Unit = {},
    onUpsert: (WebtoonRelationshipCard) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var charAName by remember { mutableStateOf(characters.getOrNull(0)?.name.orEmpty()) }
    var charBName by remember { mutableStateOf(characters.getOrNull(1)?.name.orEmpty()) }
    var stage by remember { mutableStateOf(RelationshipIntimacyStage.AMBIGUOUS_HEAT) }
    var power by remember { mutableStateOf(RelationshipPowerDynamic.A_DOMINANT) }
    var addrAToB by remember { mutableStateOf("") }
    var addrBToA by remember { mutableStateOf("") }
    var boundaryNote by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跨章双人关系状态卡", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "拆新章与单镜改写时自动注入，防止多话连载时称呼与位势退回初见状态。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
                if (pendingProposals.isNotEmpty()) {
                    Text(
                        "话末自动提炼更新建议 (${pendingProposals.size})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.MangoGold
                    )
                    pendingProposals.forEach { proposal ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = HuangguoColors.InsetSurface,
                            border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.55f))
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    "第${proposal.sourceEpisodeNumber}话 · ${proposal.characterAName} × ${proposal.characterBName}",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = HuangguoColors.TextPrimary
                                )
                                Text(
                                    proposal.reason,
                                    fontSize = 11.sp,
                                    color = HuangguoColors.TextSecondary
                                )
                                if (proposal.evidenceQuote.isNotBlank()) {
                                    Text(
                                        "依据：「${proposal.evidenceQuote}」",
                                        fontSize = 10.5.sp,
                                        color = HuangguoColors.TextMuted
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ChipButton("采纳更新", true, true) { onAcceptProposal(proposal.id) }
                                    ChipButton("忽略", false, true) { onDismissProposal(proposal.id) }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                }
                if (cards.isNotEmpty()) {
                    cards.forEach { card ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = HuangguoColors.InsetSurface,
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "${card.characterAName} × ${card.characterBName} · ${card.intimacyStage.label}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = HuangguoColors.TextPrimary
                                    )
                                    TextButton(onClick = { onDelete(card.id) }) {
                                        Text("删除", fontSize = 11.sp, color = HuangguoColors.ErrorInk)
                                    }
                                }
                                Text(
                                    "位势：${card.powerDynamic.label}" +
                                        (if (card.addressAToB.isNotBlank() || card.addressBToA.isNotBlank()) {
                                            "｜互称：${card.addressAToB.ifBlank { "-" }} / ${card.addressBToA.ifBlank { "-" }}"
                                        } else ""),
                                    fontSize = 11.sp,
                                    color = HuangguoColors.TextSecondary
                                )
                                if (card.crossedBoundariesNote.isNotBlank()) {
                                    Text(
                                        "已突破边界：${card.crossedBoundariesNote}",
                                        fontSize = 11.sp,
                                        color = HuangguoColors.TextMuted
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                }
                Text("新增 / 更新关系卡", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = charAName,
                        onValueChange = { charAName = it },
                        label = { Text("角色A", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = charBName,
                        onValueChange = { charBName = it },
                        label = { Text("角色B", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RelationshipIntimacyStage.entries.forEach { s ->
                        ChipButton(s.label, stage == s, true) { stage = s }
                    }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RelationshipPowerDynamic.entries.forEach { p ->
                        ChipButton(p.label, power == p, true) { power = p }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = addrAToB,
                        onValueChange = { addrAToB = it },
                        label = { Text("A称呼B", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = addrBToA,
                        onValueChange = { addrBToA = it },
                        label = { Text("B称呼A", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = boundaryNote,
                    onValueChange = { boundaryNote = it },
                    label = { Text("已突破边界/秘密备注", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = charAName.isNotBlank() && charBName.isNotBlank(),
                onClick = {
                    onUpsert(
                        WebtoonRelationshipCard(
                            projectId = projectId,
                            characterAId = characters.firstOrNull { it.name.trim() == charAName.trim() }?.id.orEmpty(),
                            characterAName = charAName.trim(),
                            characterBId = characters.firstOrNull { it.name.trim() == charBName.trim() }?.id.orEmpty(),
                            characterBName = charBName.trim(),
                            intimacyStage = stage,
                            powerDynamic = power,
                            addressAToB = addrAToB.trim(),
                            addressBToA = addrBToA.trim(),
                            crossedBoundariesNote = boundaryNote.trim()
                        )
                    )
                    addrAToB = ""
                    addrBToA = ""
                    boundaryNote = ""
                }
            ) {
                Text("保存关系卡")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}
