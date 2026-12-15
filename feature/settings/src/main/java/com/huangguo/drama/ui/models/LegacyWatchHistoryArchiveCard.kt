package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun LegacyWatchHistoryArchiveCard(
    followedDramas: List<TheaterDramaItem>,
    validHistory: List<WatchHistoryEntity>,
    dramaMap: Map<String, TheaterDramaItem>,
    onPlayDrama: ((TheaterDramaItem) -> Unit)? = null,
    onResumeDrama: ((TheaterDramaItem, Int) -> Unit)? = null
) {
    var isLegacyHistoryExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { isLegacyHistoryExpanded = !isLegacyHistoryExpanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = HuangguoIcons.History,
                    contentDescription = null,
                    tint = HuangguoColors.TextMuted,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "历史播放归档 (${followedDramas.size + validHistory.size})",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = if (isLegacyHistoryExpanded) "收起" else "展开",
                color = HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (isLegacyHistoryExpanded) {
            followedDramas.forEach { drama ->
                val playHandler = onPlayDrama
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.SurfaceDark)
                        .then(
                            if (playHandler != null) {
                                Modifier.clickable { playHandler(drama) }
                            } else {
                                Modifier
                            }
                        )
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(drama.title, color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("${drama.modelBadge} · 共${drama.updatedEpisodes}集", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                    }
                    if (playHandler != null) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "预览", tint = HuangguoColors.MangoGold)
                    }
                }
            }
            validHistory.forEach { hist ->
                val drama = dramaMap[hist.dramaId]
                if (drama != null) {
                    val resumeHandler = onResumeDrama
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .then(
                                if (resumeHandler != null) {
                                    Modifier.clickable { resumeHandler(drama, hist.lastEpisodeNumber) }
                                } else {
                                    Modifier
                                }
                            )
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(drama.title, color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("上次预览至第 ${hist.lastEpisodeNumber} 集", color = HuangguoColors.MangoGold, fontSize = 11.sp)
                        }
                        if (resumeHandler != null) {
                            Text("续播 >", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
