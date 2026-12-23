package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors

private data class TropeTemplate(
    val tagLabel: String,
    val title: String,
    val genre: DramaGenre,
    val logline: String,
    val style: String
)

private val QUICK_TROPES = listOf(
    TropeTemplate(
        tagLabel = "历史正剧",
        title = "大明风华：万历变法",
        genre = DramaGenre.HISTORICAL_EPIC,
        logline = "万历初年国库空虚，内阁首辅力排众议推行一条鞭法，朝堂与地方暗流汹涌。",
        style = "历史写实漫画，烛光映照朝堂，细密线稿刻画官服纹样与殿内纵深"
    ),
    TropeTemplate(
        tagLabel = "都市悬疑",
        title = "长夜难明：江城旧案",
        genre = DramaGenre.SUSPENSE_MYSTERY,
        logline = "十年前尘封的地铁站失踪案再现证物，检察官与刑警联手抽丝剥茧追寻真相。",
        style = "都市悬疑漫画，冷灰色雨夜街景，明暗对比突出证物细节"
    ),
    TropeTemplate(
        tagLabel = "硬核科幻",
        title = "深空回响：红岸纪元",
        genre = DramaGenre.SCI_FI_EPIC,
        logline = "射电天文台深夜截获四光年外的异常信号，人类文明命运就此转折。",
        style = "硬科幻漫画，精细机械线稿，冷色工业设施与深空星云形成强烈对比"
    ),
    TropeTemplate(
        tagLabel = "民国谍战",
        title = "孤城暗战：1941上海",
        genre = DramaGenre.SUSPENSE_MYSTERY,
        logline = "租界风雨欲来，潜伏于密码破译科的双面特工必须在72小时内传递绝密情报。",
        style = "民国谍战漫画，雨后石库门巷弄，低角度特写与浓重墨色阴影"
    )
)

@Composable
internal fun WorkbenchProjectsTopBar(
    projectCount: Int,
    onCreateProjectClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "小说 AI 漫画工作台",
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
                Text(
                    text = "项目总数 $projectCount",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "小说漫画工作台",
                color = HuangguoColors.TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "整本小说导入 · 原著忠实还原 · 长篇小说 AI 漫画创作",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        MangoGradientButton(
            text = "新建小说项目",
            onClick = onCreateProjectClick,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        )
    }
}

@Composable
internal fun WorkbenchProjectQuickAccessPanel(
    readyRemoteCount: Int,
    onGoToModelHub: () -> Unit,
    onOpenDirector: (() -> Unit)? = null,
    isImportingBackup: Boolean,
    onImportBackupClick: () -> Unit,
    isImportingPortableZip: Boolean,
    onImportPortableZipClick: () -> Unit,
    isImportingNovel: Boolean,
    onImportNovelClick: () -> Unit,
    availableTemplates: List<Pair<String, String>>,
    selectedTemplateId: String?,
    onTemplateClick: (String, String) -> Unit,
    statusBanner: String?,
    onDismissStatusBanner: () -> Unit
) {
    // Quick Workbench Action Bar (Model Engine + Import Backup / Portable Zip + Novel Import)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (onOpenDirector != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .clickable { onOpenDirector() }
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = HuangguoIcons.AutoAwesome,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "AI 导演 · 对话式漫改",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "与工作台共享当前作品会话，继续拆解、分镜与漫画生成",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = "进入 >",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                .clickable { onGoToModelHub() }
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    imageVector = HuangguoIcons.Tune,
                    contentDescription = null,
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = if (readyRemoteCount > 0) {
                            "模型引擎 · 已接入 $readyRemoteCount 路云端"
                        } else {
                            "模型引擎 · 本地演练模式"
                        },
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "配置漫画生图与视觉模型",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = "配置 >",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .clickable(enabled = !isImportingBackup) {
                        onImportBackupClick()
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = HuangguoIcons.Publish,
                    contentDescription = null,
                    tint = HuangguoColors.SkyProcessing,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (isImportingBackup) "导入中..." else "导入备份",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .clickable(enabled = !isImportingPortableZip) {
                        onImportPortableZipClick()
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = HuangguoIcons.Publish,
                    contentDescription = null,
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (isImportingPortableZip) "解包中..." else "导入工程包 (.zip)",
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(HuangguoColors.AccentSoftBg)
                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                .clickable(enabled = !isImportingNovel) {
                    onImportNovelClick()
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = HuangguoIcons.AutoAwesome,
                contentDescription = null,
                tint = HuangguoColors.MangoGold,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (isImportingNovel) "小说解析导入中..." else "导入整本小说 (.txt / .epub / .docx / .md)",
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (availableTemplates.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "风格模板",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(availableTemplates, key = { it.first }) { (templateId, templateName) ->
                        val isSelected = selectedTemplateId == templateId
                        Text(
                            text = templateName,
                            color = if (isSelected) Color.White else HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) HuangguoColors.MangoGold else HuangguoColors.AccentSoftBg)
                                .border(
                                    1.dp,
                                    HuangguoColors.MangoGold.copy(alpha = if (isSelected) 1f else 0.35f),
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { onTemplateClick(templateId, templateName) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }

    if (!statusBanner.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(HuangguoColors.AccentSoftBg)
                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = statusBanner.orEmpty(),
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "关闭",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier.clickable { onDismissStatusBanner() }
            )
        }
    }
}

@Composable
internal fun WorkbenchQuickTropeTemplatesSection(
    onTropeClick: (title: String, genre: DramaGenre, logline: String, style: String) -> Unit
) {
    Column(modifier = Modifier.padding(bottom = 10.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = HuangguoIcons.AutoAwesome,
                contentDescription = null,
                tint = HuangguoColors.MangoGold,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "小说改编漫画模板",
                color = HuangguoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(QUICK_TROPES, key = { it.title }) { tpl ->
                Column(
                    modifier = Modifier
                        .width(205.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .clickable { onTropeClick(tpl.title, tpl.genre, tpl.logline, tpl.style) }
                        .padding(12.dp)
                ) {
                    Text(
                        text = tpl.tagLabel,
                        color = HuangguoColors.MangoGold,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = tpl.title,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = tpl.logline,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 15.sp
                    )
                }
            }
        }
    }
}
