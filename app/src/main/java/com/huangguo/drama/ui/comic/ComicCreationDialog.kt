package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * 漫画创建完整请求参数（支持批量章节、自定义剧情、分格数、阅读方向、角色锁脸与画质门禁）。
 */
data class ComicCreationRequest(
    val chapterNumbers: List<Int>,
    val customTitle: String = "",
    val customText: String = "",
    val format: ComicFormat,
    val artStyle: ComicArtStyle,
    val targetPanelCount: Int? = null,
    val rightToLeft: Boolean = false,
    val enableQualityGate: Boolean = false,
    val selectedCharacterNames: List<String> = emptyList()
)

private enum class ComicSourceMode(val label: String) {
    EXISTING_CHAPTERS("已有章节"),
    CUSTOM_STORY("粘贴自定义剧情")
}

private val TargetPanelCountOptions: List<Pair<Int?, String>> = listOf(
    null to "自动",
    6 to "6格",
    8 to "8格",
    12 to "12格",
    16 to "16格"
)

/**
 * 「小说生成漫画」创建配置弹窗（暖纸书卷风格）：
 * 1. 剧情来源切换（已有章节单选/多选批量勾选 vs 粘贴自定义剧情）
 * 2. 漫画形态（竖屏条漫 / 传统页漫，页漫支持 LTR/RTL 阅读方向切换）
 * 3. 漫画画风（2 列暖纸卡片网格）
 * 4. 目标分格数（自动 / 6格 / 8格 / 12格 / 16格）
 * 5. 出场参考角色锁脸（有可用角色时展示，默认全选）
 * 6. AI 画质门禁自动质检开关
 */
@Composable
fun ComicCreationDialog(
    projectTitle: String,
    availableChapterNumbers: List<Int>,
    onDismiss: () -> Unit,
    onConfirm: (chapterNumber: Int, format: ComicFormat, artStyle: ComicArtStyle) -> Unit,
    availableCharacterNames: List<String> = emptyList(),
    onConfirmRequest: ((ComicCreationRequest) -> Unit)? = null
) {
    val chapterOptions = remember(availableChapterNumbers) {
        availableChapterNumbers.distinct().sorted().ifEmpty { listOf(1) }
    }
    val characterOptions = remember(availableCharacterNames) {
        availableCharacterNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    var sourceMode by remember { mutableStateOf(ComicSourceMode.EXISTING_CHAPTERS) }
    var selectedChapters by remember(chapterOptions) { mutableStateOf(setOf(chapterOptions.first())) }
    var customTitle by remember { mutableStateOf("") }
    var customText by remember { mutableStateOf("") }
    var selectedFormat by remember { mutableStateOf(ComicFormat.WEBTOON_STRIP) }
    var rightToLeft by remember { mutableStateOf(false) }
    var selectedStyle by remember { mutableStateOf(ComicArtStyle.entries.first()) }
    var targetPanelCount by remember { mutableStateOf<Int?>(null) }
    var selectedCharacterSet by remember(characterOptions) { mutableStateOf(characterOptions.toSet()) }
    var enableQualityGate by remember { mutableStateOf(false) }

    val sortedSelectedChapters = remember(selectedChapters) { selectedChapters.sorted() }
    val isConfirmEnabled = when (sourceMode) {
        ComicSourceMode.EXISTING_CHAPTERS -> sortedSelectedChapters.isNotEmpty()
        ComicSourceMode.CUSTOM_STORY -> customText.trim().isNotEmpty()
    }

    val confirmButtonText = when {
        sourceMode == ComicSourceMode.CUSTOM_STORY -> "确认生成自定义剧情漫画"
        sortedSelectedChapters.size > 1 -> "批量生成 ${sortedSelectedChapters.size} 章漫画"
        else -> "确认生成第 ${sortedSelectedChapters.firstOrNull() ?: chapterOptions.first()} 章漫画"
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .imePadding()
                .navigationBarsPadding()
                .padding(vertical = 16.dp),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 顶栏标题
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "小说生成漫画",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = projectTitle.ifBlank { "新建漫画章节" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 中间配置滚动区
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // 1. 剧情来源切换（已有章节 / 粘贴自定义剧情）
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionHeading(
                            step = "1",
                            title = "剧情来源",
                            hint = if (sourceMode == ComicSourceMode.EXISTING_CHAPTERS) {
                                "已选 ${sortedSelectedChapters.size}/${chapterOptions.size} 章"
                            } else {
                                "支持直接粘贴小说段落"
                            }
                        )

                        // 分段胶囊切换条
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.SandContainer)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ComicSourceMode.entries.forEach { mode ->
                                val active = sourceMode == mode
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(11.dp))
                                        .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                                        .border(
                                            width = if (active) 1.dp else 0.dp,
                                            color = if (active) HuangguoColors.MangoGold else Color.Transparent,
                                            shape = RoundedCornerShape(11.dp)
                                        )
                                        .clickable { sourceMode = mode }
                                        .padding(vertical = 8.dp, horizontal = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = mode.label,
                                        color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        if (sourceMode == ComicSourceMode.EXISTING_CHAPTERS) {
                            if (chapterOptions.size > 1) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "点击章节可单选或多选批量生成",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.5.sp
                                    )
                                    val allSelected = selectedChapters.size == chapterOptions.size
                                    Text(
                                        text = if (allSelected) "仅选首章" else "全选全部",
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .clickable {
                                                selectedChapters = if (allSelected) {
                                                    setOf(chapterOptions.first())
                                                } else {
                                                    chapterOptions.toSet()
                                                }
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(chapterOptions, key = { it }) { chapterNum ->
                                    val selected = chapterNum in selectedChapters
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                            .border(
                                                width = 1.dp,
                                                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                                shape = RoundedCornerShape(999.dp)
                                            )
                                            .clickable {
                                                selectedChapters = if (selected) {
                                                    if (selectedChapters.size > 1) {
                                                        selectedChapters - chapterNum
                                                    } else {
                                                        selectedChapters
                                                    }
                                                } else {
                                                    selectedChapters + chapterNum
                                                }
                                            }
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (selected && selectedChapters.size > 1) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                        Text(
                                            text = "第 $chapterNum 章",
                                            color = if (selected) Color.White else HuangguoColors.TextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        } else {
                            val textFieldColors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = HuangguoColors.MangoGold,
                                unfocusedBorderColor = HuangguoColors.BorderSubtle,
                                focusedContainerColor = HuangguoColors.SurfaceCard,
                                unfocusedContainerColor = HuangguoColors.SurfaceCard,
                                focusedTextColor = HuangguoColors.TextPrimary,
                                unfocusedTextColor = HuangguoColors.TextPrimary,
                                cursorColor = HuangguoColors.MangoGold,
                                focusedPlaceholderColor = HuangguoColors.TextMuted,
                                unfocusedPlaceholderColor = HuangguoColors.TextMuted
                            )
                            OutlinedTextField(
                                value = customTitle,
                                onValueChange = { customTitle = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = textFieldColors,
                                placeholder = {
                                    Text(
                                        text = "自定义标题（选填，例如：雨夜决战）",
                                        fontSize = 13.sp
                                    )
                                }
                            )
                            OutlinedTextField(
                                value = customText,
                                onValueChange = { customText = it },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 4,
                                maxLines = 7,
                                shape = RoundedCornerShape(14.dp),
                                colors = textFieldColors,
                                placeholder = {
                                    Text(
                                        text = "在此粘贴小说正文、场景片段或对话脚本...",
                                        fontSize = 13.sp
                                    )
                                }
                            )
                        }
                    }

                    // 2. 漫画形态（竖屏条漫 / 传统页漫 + 页漫阅读方向）
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeading(
                            step = "2",
                            title = "漫画形态",
                            hint = "生成后仍可在阅读器内切换"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            listOf(ComicFormat.WEBTOON_STRIP, ComicFormat.MANGA_PAGE).forEach { format ->
                                val selected = format == selectedFormat
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                        .border(
                                            width = if (selected) 1.5.dp else 1.dp,
                                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                            shape = RoundedCornerShape(16.dp)
                                        )
                                        .clickable { selectedFormat = format }
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = format.label,
                                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = "已选中",
                                                tint = HuangguoColors.MangoGold,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = format.subtitle,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // 日漫阅读方向（仅在选择传统页漫 MANGA_PAGE 时展示）
                        if (selectedFormat == ComicFormat.MANGA_PAGE) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "日漫阅读方向",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (rightToLeft) "日式传统翻页" else "国漫通用顺序",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    DirectionOptionPill(
                                        label = "从左到右 (LTR)",
                                        selected = !rightToLeft,
                                        onClick = { rightToLeft = false },
                                        modifier = Modifier.weight(1f)
                                    )
                                    DirectionOptionPill(
                                        label = "日漫从右到左 (RTL)",
                                        selected = rightToLeft,
                                        onClick = { rightToLeft = true },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    // 3. 漫画画风（2 列暖纸卡片网格）
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeading(
                            step = "3",
                            title = "漫画画风",
                            hint = "${ComicArtStyle.entries.size} 种内置风格"
                        )
                        val styleRows = remember { ComicArtStyle.entries.chunked(2) }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            styleRows.forEach { rowStyles ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowStyles.forEach { style ->
                                        ArtStyleGridCard(
                                            style = style,
                                            selected = style == selectedStyle,
                                            onClick = { selectedStyle = style },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (rowStyles.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    // 4. 目标分格数（自动 / 6格 / 8格 / 12格 / 16格）
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeading(
                            step = "4",
                            title = "目标分格数",
                            hint = targetPanelCount?.let { "每章约 $it 格" } ?: "按剧情密度自动拆分"
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(TargetPanelCountOptions, key = { it.second }) { (count, label) ->
                                val selected = targetPanelCount == count
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                        .border(
                                            width = 1.dp,
                                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                            shape = RoundedCornerShape(999.dp)
                                        )
                                        .clickable { targetPanelCount = count }
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) Color.White else HuangguoColors.TextPrimary,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    // 5. 出场参考角色锁脸（仅在有可用角色时展示，默认全选）
                    if (characterOptions.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeading(
                                step = "5",
                                title = "出场参考角色锁脸",
                                hint = "已锁 ${selectedCharacterSet.size}/${characterOptions.size} 位角色"
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "勾选需要注入形象参考的角色",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp
                                )
                                val allCharsSelected = selectedCharacterSet.size == characterOptions.size
                                Text(
                                    text = if (allCharsSelected) "全部取消" else "全选角色",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable {
                                            selectedCharacterSet = if (allCharsSelected) {
                                                emptySet()
                                            } else {
                                                characterOptions.toSet()
                                            }
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(characterOptions, key = { it }) { name ->
                                    val selected = name in selectedCharacterSet
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                            .border(
                                                width = if (selected) 1.5.dp else 1.dp,
                                                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                                shape = RoundedCornerShape(999.dp)
                                            )
                                            .clickable {
                                                selectedCharacterSet = if (selected) {
                                                    selectedCharacterSet - name
                                                } else {
                                                    selectedCharacterSet + name
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = HuangguoColors.MangoGold,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                        Text(
                                            text = name,
                                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                            fontSize = 12.5.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 6 (或 5). AI 画质门禁自动质检开关
                    val qualityGateStep = if (characterOptions.isNotEmpty()) "6" else "5"
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeading(
                            step = qualityGateStep,
                            title = "画质质检",
                            hint = if (enableQualityGate) "已开启自动门禁" else "快速直出模式"
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (enableQualityGate) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                .border(
                                    width = if (enableQualityGate) 1.5.dp else 1.dp,
                                    color = if (enableQualityGate) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                    shape = RoundedCornerShape(16.dp)
                                )
                                .clickable { enableQualityGate = !enableQualityGate }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "AI 画质门禁自动质检",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "出图后自动检测人物崩脸、构图畸变与乱码并重绘",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    lineHeight = 15.5.sp
                                )
                            }
                            Switch(
                                checked = enableQualityGate,
                                onCheckedChange = { enableQualityGate = it },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = HuangguoColors.MangoGold,
                                    uncheckedThumbColor = HuangguoColors.TextMuted,
                                    uncheckedTrackColor = HuangguoColors.SandContainer,
                                    uncheckedBorderColor = HuangguoColors.BorderSubtle
                                )
                            )
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 底部确认生成操作条
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = "取消",
                            color = HuangguoColors.TextSecondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Button(
                        onClick = {
                            val chaptersForRequest = if (sourceMode == ComicSourceMode.EXISTING_CHAPTERS) {
                                sortedSelectedChapters.ifEmpty { listOf(chapterOptions.first()) }
                            } else {
                                emptyList()
                            }
                            val request = ComicCreationRequest(
                                chapterNumbers = chaptersForRequest,
                                customTitle = if (sourceMode == ComicSourceMode.CUSTOM_STORY) customTitle.trim() else "",
                                customText = if (sourceMode == ComicSourceMode.CUSTOM_STORY) customText.trim() else "",
                                format = selectedFormat,
                                artStyle = selectedStyle,
                                targetPanelCount = targetPanelCount,
                                rightToLeft = selectedFormat == ComicFormat.MANGA_PAGE && rightToLeft,
                                enableQualityGate = enableQualityGate,
                                selectedCharacterNames = characterOptions.filter { it in selectedCharacterSet }
                            )
                            if (onConfirmRequest != null) {
                                onConfirmRequest(request)
                            } else {
                                val fallbackChapter = request.chapterNumbers.firstOrNull()
                                    ?: sortedSelectedChapters.firstOrNull()
                                    ?: chapterOptions.first()
                                onConfirm(fallbackChapter, request.format, request.artStyle)
                            }
                        },
                        enabled = isConfirmEnabled,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White,
                            disabledContainerColor = HuangguoColors.SandContainer,
                            disabledContentColor = HuangguoColors.TextMuted
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Text(
                            text = confirmButtonText,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DirectionOptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
            .border(
                width = 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else HuangguoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SectionHeading(
    step: String,
    title: String,
    hint: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(HuangguoColors.SandContainer),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = step,
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = hint,
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp
        )
    }
}

@Composable
private fun ArtStyleGridCard(
    style: ComicArtStyle,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = style.label,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (style.isMonochrome) HuangguoColors.SandContainer else HuangguoColors.SuccessSoftBg)
                    .padding(horizontal = 6.dp, vertical = 1.dp)
            ) {
                Text(
                    text = if (style.isMonochrome) "黑白" else "全彩",
                    color = if (style.isMonochrome) HuangguoColors.TextSecondary else HuangguoColors.EmeraldDone,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(modifier = Modifier.height(1.dp))
        Text(
            text = style.subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            lineHeight = 15.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
