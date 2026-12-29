package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ContinuityPill(
    text: String,
    highlighted: Boolean
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (highlighted) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceElevated,
        border = BorderStroke(
            1.dp,
            if (highlighted) HuangguoColors.MangoGold.copy(alpha = 0.25f) else HuangguoColors.BorderSubtle
        )
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            color = if (highlighted) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
internal fun RewriteComparisonCard(
    context: ShotRewriteContext,
    proposal: ShotRewriteProposal
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rewrite_comparison_card"),
        shape = RoundedCornerShape(14.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "改写前后对比",
                style = MaterialTheme.typography.titleMedium,
                color = HuangguoColors.TextPrimary,
                fontWeight = FontWeight.Bold
            )

            // AI Rationale
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = HuangguoColors.AccentSoftBg,
                border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.2f))
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "AI 改写思路",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.MangoGold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = proposal.rationale,
                        style = MaterialTheme.typography.bodyMedium,
                        color = HuangguoColors.TextPrimary
                    )
                }
            }

            BeforeAfterFieldBlock(
                fieldTitle = "画面描述 (Visual Prompt)",
                beforeText = context.currentShot.visualPrompt.ifBlank { "（空）" },
                afterText = proposal.visualPrompt.ifBlank { "（空）" }
            )

            HorizontalDivider(color = HuangguoColors.BorderSubtle)

            BeforeAfterFieldBlock(
                fieldTitle = "分镜台词 (Dialogue)",
                beforeText = context.currentShot.dialogue.ifBlank { "（无台词）" },
                afterText = proposal.dialogue.ifBlank { "（无台词）" }
            )

            if (proposal.narration.isNotBlank() && proposal.narration != context.currentShot.narration) {
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                BeforeAfterFieldBlock(
                    fieldTitle = "客观旁白 (Narration)",
                    beforeText = context.currentShot.narration.ifBlank { "（无旁白）" },
                    afterText = proposal.narration
                )
            }

            if (proposal.innerMonologue.isNotBlank()) {
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                BeforeAfterFieldBlock(
                    fieldTitle = "角色内心独白 (Inner Monologue)",
                    beforeText = "（新增/独立分层）",
                    afterText = proposal.innerMonologue
                )
            }

            if (proposal.sfxText.isNotBlank()) {
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                BeforeAfterFieldBlock(
                    fieldTitle = "感官拟声词 (SFX)",
                    beforeText = "（写入音效层）",
                    afterText = proposal.sfxText
                )
            }

            if (proposal.extraBubbles.isNotEmpty()) {
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                val formattedExtras = proposal.extraBubbles.joinToString("\n") { b ->
                    val prefix = b.speaker.takeIf { it.isNotBlank() }?.let { "$it：" }.orEmpty()
                    "【${b.style.shortBadge}】$prefix${b.text}"
                }
                BeforeAfterFieldBlock(
                    fieldTitle = "双人追加气泡 (${proposal.extraBubbles.size} 条)",
                    beforeText = "（同格错落排布）",
                    afterText = formattedExtras
                )
            }
        }
    }
}

@Composable
internal fun BeforeAfterFieldBlock(
    fieldTitle: String,
    beforeText: String,
    afterText: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = fieldTitle,
            style = MaterialTheme.typography.labelMedium,
            color = HuangguoColors.TextPrimary,
            fontWeight = FontWeight.SemiBold
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = HuangguoColors.InsetSurface,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = "改写前",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = HuangguoColors.TextMuted
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = beforeText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = HuangguoColors.TextSecondary
                )
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = HuangguoColors.SuccessSoftBg.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, HuangguoColors.EmeraldDone.copy(alpha = 0.3f))
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = "改写后",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.EmeraldDone
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = afterText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = HuangguoColors.TextPrimary
                )
            }
        }
    }
}
