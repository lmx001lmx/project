package com.huangguo.drama.ui.workbench

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class TropeTemplate(
    val title: String,
    val genre: DramaGenre,
    val logline: String,
    val style: String
)

private val QUICK_TROPES = listOf(
    TropeTemplate(
        title = "外卖小哥：千亿继承者",
        genre = DramaGenre.GOD_OF_WAR,
        logline = "暴雨夜送外卖被豪门刁难，手机弹出瑞士百亿信托继承人身份验证通过。",
        style = "强反差都市短剧，暖金豪门大厅与冷蓝暴雨街景对比，9:16竖屏节奏"
    ),
    TropeTemplate(
        title = "契约闪婚：总裁她听见我心声",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "协议结婚当晚，高冷女总裁突然发现自己能听见呆萌老公的心里吐槽。",
        style = "唯美柔光都市甜宠风，轻喜剧节奏，特写微表情捕捉"
    ),
    TropeTemplate(
        title = "御剑长生：AI国风漫剧",
        genre = DramaGenre.AI_COMIC,
        logline = "废柴杂役觉醒上古剑匣，一剑斩开十万大山魔雾。",
        style = "新国风玄幻厚涂漫剧质感，金色剑气粒子特效，强仰拍冲击"
    ),
    TropeTemplate(
        title = "诡雾列车404号",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "午夜末班车驶入不存在的站台，乘客必须在三分钟内找出冒充者。",
        style = "中式微恐悬疑氛围，高对比暗调光影，快速推拉运镜"
    )
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkbenchProjectsScreen(
    projects: List<DramaProject>,
    videoConfigs: List<VideoModelConfig>,
    activeDefaultProviderId: String,
    onOpenProject: (String) -> Unit,
    onCreateProject: (title: String, genre: DramaGenre, logline: String, style: String, providerId: String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onImportProjectBackup: (suspend (File) -> Result<DramaProject>)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCreateDialog by remember { mutableStateOf(false) }
    var draftTitle by remember { mutableStateOf("") }
    var draftGenre by remember { mutableStateOf(DramaGenre.GOD_OF_WAR) }
    var draftLogline by remember { mutableStateOf("") }
    var draftStyle by remember { mutableStateOf("电影级写实质感，高对比暖金冷青布光，竖屏9:16微短剧构图") }
    var draftProviderId by remember(activeDefaultProviderId) { mutableStateOf(activeDefaultProviderId) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isImportingBackup by remember { mutableStateOf(false) }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val importer = onImportProjectBackup
        if (importer == null) {
            statusBanner = "当前环境暂未接入项目备份导入服务"
            return@rememberLauncherForActivityResult
        }
        if (isImportingBackup) return@rememberLauncherForActivityResult
        scope.launch {
            isImportingBackup = true
            statusBanner = "正在解析并导入项目备份 JSON..."
            val tempFile = File(context.cacheDir, "project_backup_import_${System.currentTimeMillis()}.json")
            try {
                val copied = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tempFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                        true
                    } ?: false
                }
                if (!copied || !tempFile.exists() || tempFile.length() == 0L) {
                    statusBanner = "导入失败：无法读取所选备份文件"
                } else {
                    val result = importer(tempFile)
                    result.onSuccess { imported ->
                        statusBanner = "已成功导入项目备份：${imported.title}"
                    }.onFailure { err ->
                        statusBanner = "导入项目备份失败：${err.message ?: "JSON 格式无效"}"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                statusBanner = "导入项目备份异常：${e.message ?: "未知错误"}"
            } finally {
                runCatching { tempFile.delete() }
                isImportingBackup = false
            }
        }
    }

    val readyRemoteCount = remember(videoConfigs) {
        videoConfigs.count { it.providerType != VideoProviderType.LOCAL_DEMO && it.isReadyForRemote() }
    }

    Box(modifier = modifier.fillMaxSize().background(HuangguoColors.ObsidianBg)) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        // Header
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(16.dp)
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
                                text = "AI 短剧创作工作台",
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
                                text = "项目总数 ${projects.size}",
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
                            text = "短剧创作工作台",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "剧本拆解 · 角色锁定 · 第三方视频模型出片 · 批量生产",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    MangoGradientButton(
                        text = "新建短剧",
                        onClick = {
                            draftTitle = ""
                            draftGenre = DramaGenre.GOD_OF_WAR
                            draftLogline = ""
                            draftStyle = "电影级写实质感，高对比暖金冷青布光，竖屏9:16微短剧构图"
                            draftProviderId = activeDefaultProviderId
                            showCreateDialog = true
                        },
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

                Spacer(modifier = Modifier.height(12.dp))

                // Quick Workbench Action Bar (Model Engine + Import Backup)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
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
                                    text = "配置 Seedance / 可灵 / 海螺 / 万相",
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
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .clickable(enabled = !isImportingBackup) {
                                importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            }
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = HuangguoIcons.Publish,
                            contentDescription = null,
                            tint = HuangguoColors.SkyProcessing,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (isImportingBackup) "导入中..." else "导入备份",
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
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
                            modifier = Modifier.clickable { statusBanner = null }
                        )
                    }
                }
            }
        }

        // Quick Trope Templates
        item {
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
                        text = "爆款短剧一键立项模板",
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
                                .clickable {
                                    draftTitle = tpl.title
                                    draftGenre = tpl.genre
                                    draftLogline = tpl.logline
                                    draftStyle = tpl.style
                                    draftProviderId = activeDefaultProviderId
                                    showCreateDialog = true
                                }
                                .padding(12.dp)
                        ) {
                            Text(
                                text = tpl.genre.label,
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

        // Projects Section
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "我的短剧项目 (${projects.size})",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "点击项目进入分镜导演台",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        }

        if (projects.isEmpty()) {
            item(key = "empty_projects") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 20.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "还没有短剧项目",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "点击右上角「新建短剧」、上方爆款模板或「导入备份」即可一键开拍",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        }

        items(projects, key = { it.id }) { proj ->
            val providerName = VideoProviderType.entries
                .firstOrNull { it.id == proj.defaultProviderId }?.displayName ?: proj.defaultProviderId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .clickable { onOpenProject(proj.id) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(66.dp)
                        .height(92.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(proj.coverColorStart), Color(proj.coverColorEnd))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HuangguoIcons.MovieCreation,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = proj.genre.label,
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                        if (proj.isPublishedToTheater) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(HuangguoColors.SuccessSoftBg)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = HuangguoColors.EmeraldDone,
                                    modifier = Modifier.size(10.dp)
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Text(
                                    text = "已导出成片",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = proj.title,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = proj.logline,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "默认出片：$providerName · ${proj.aspectRatio}",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(onClick = { onDeleteProject(proj.id) }) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "删除项目",
                        tint = HuangguoColors.TextMuted
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        BackHandler { showCreateDialog = false }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xB8000000))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { showCreateDialog = false }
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
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("立项新短剧", color = HuangguoColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = draftTitle,
                        onValueChange = { draftTitle = it },
                        label = { Text("短剧名称") },
                        singleLine = true,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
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
                                    .clickable { draftGenre = g }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = draftLogline,
                        onValueChange = { draftLogline = it },
                        label = { Text("核心爽点 / 剧情梗概") },
                        minLines = 2,
                        maxLines = 3,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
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
                                    .clickable { draftProviderId = p.id }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { showCreateDialog = false }) {
                            Text("取消", color = HuangguoColors.TextSecondary)
                        }
                        TextButton(
                            onClick = {
                                onCreateProject(
                                    draftTitle.trim(),
                                    draftGenre,
                                    draftLogline.trim(),
                                    draftStyle.trim(),
                                    draftProviderId
                                )
                                showCreateDialog = false
                            }
                        ) {
                            Text("创建并进入工作台", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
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
