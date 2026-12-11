package com.huangguo.drama.ui.workbench

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectLifecycleRecord
import com.huangguo.drama.data.ProjectLifecycleStore
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

internal fun resolveDocumentDisplayName(context: Context, uri: Uri): String {
    val queried = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()
    return queried?.trim()?.takeIf { it.isNotEmpty() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
}

internal suspend fun executeProjectBackupImport(
    context: Context,
    uri: Uri,
    importer: suspend (File) -> Result<DramaProject>
): String {
    var tempFile: File? = null
    return try {
        val stagedFile = withContext(Dispatchers.IO) {
            val file = File(context.cacheDir, "project_backup_import_${System.currentTimeMillis()}.json")
            tempFile = file
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output ->
                    input.copyTo(output)
                }
                true
            } ?: false
            if (copied && file.exists() && file.length() > 0L) file else null
        }
        if (stagedFile == null) {
            "导入失败：无法读取所选备份文件"
        } else {
            importer(stagedFile).fold(
                onSuccess = { imported -> "已成功导入项目备份：${imported.title}" },
                onFailure = { err -> "导入项目备份失败：${err.message ?: "JSON 格式无效"}" }
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "导入项目备份异常：${e.message ?: "未知错误"}"
    } finally {
        tempFile?.let { file ->
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { file.delete() }
            }
        }
    }
}

internal suspend fun executePortableZipImport(
    context: Context,
    uri: Uri,
    importer: suspend (File) -> Result<DramaProject>
): String {
    var tempFile: File? = null
    return try {
        val stagedFile = withContext(Dispatchers.IO) {
            val file = File(context.cacheDir, "portable_project_import_${System.currentTimeMillis()}.zip")
            tempFile = file
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output ->
                    input.copyTo(output)
                }
                true
            } ?: false
            if (copied && file.exists() && file.length() > 0L) file else null
        }
        if (stagedFile == null) {
            "导入失败：无法读取所选工程包 (.zip)"
        } else {
            importer(stagedFile).fold(
                onSuccess = { imported -> "已成功导入工程包：${imported.title}" },
                onFailure = { err -> "导入工程包失败：${err.message ?: "ZIP 格式或内容无效"}" }
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "导入工程包异常：${e.message ?: "未知错误"}"
    } finally {
        tempFile?.let { file ->
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { file.delete() }
            }
        }
    }
}

internal suspend fun executeNovelFileImport(
    context: Context,
    uri: Uri,
    displayName: String,
    onImportNovelDocx: (suspend (InputStream, String, DramaGenre, String, String) -> Result<DramaProject>)?,
    onImportNovelMarkdown: (suspend (String, String, DramaGenre, String, String) -> Result<DramaProject>)?,
    onImportNovelFileAsProject: (suspend (File, String, DramaGenre, String, String) -> Result<DramaProject>)?
): String {
    val ext = displayName.substringAfterLast('.', "").lowercase()
    val defaultTitle = displayName.substringBeforeLast('.').trim().ifBlank { "导入小说项目" }
    var tempFile: File? = null
    return try {
        val result: Result<DramaProject> = when (ext) {
            "docx" -> {
                if (onImportNovelDocx == null) {
                    Result.failure(IllegalStateException("当前环境暂未接入 .docx 小说导入服务"))
                } else {
                    val stagedFile = withContext(Dispatchers.IO) {
                        val cached = File(context.cacheDir, "novel_import_${System.currentTimeMillis()}.docx")
                        tempFile = cached
                        val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                            cached.outputStream().buffered().use { out ->
                                input.copyTo(out)
                            }
                            true
                        } ?: false
                        if (copied && cached.exists() && cached.length() > 0L) cached else null
                    }
                    if (stagedFile == null) {
                        Result.failure(IllegalStateException("无法读取所选 .docx 文件"))
                    } else {
                        withContext(Dispatchers.IO) {
                            stagedFile.inputStream().buffered().use { stream ->
                                onImportNovelDocx(
                                    stream,
                                    defaultTitle,
                                    DramaGenre.NOVEL_GENERAL,
                                    VideoAspectRatio.LANDSCAPE_16_9.ratio,
                                    "zh_male_narrator_warm"
                                )
                            }
                        }
                    }
                }
            }
            "md", "markdown" -> {
                if (onImportNovelMarkdown == null) {
                    Result.failure(IllegalStateException("当前环境暂未接入 .md 小说导入服务"))
                } else {
                    val rawText = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    }.orEmpty()
                    if (rawText.isBlank()) {
                        Result.failure(IllegalStateException("所选 Markdown 文件为空"))
                    } else {
                        onImportNovelMarkdown(
                            rawText,
                            defaultTitle,
                            DramaGenre.NOVEL_GENERAL,
                            VideoAspectRatio.LANDSCAPE_16_9.ratio,
                            "zh_male_narrator_warm"
                        )
                    }
                }
            }
            "epub", "txt", "" -> {
                when {
                    onImportNovelFileAsProject != null -> {
                        val resolvedExt = ext.ifBlank { "txt" }
                        val stagedFile = withContext(Dispatchers.IO) {
                            val cached = File(context.cacheDir, "novel_import_${System.currentTimeMillis()}.$resolvedExt")
                            tempFile = cached
                            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                                cached.outputStream().use { output -> input.copyTo(output) }
                                true
                            } ?: false
                            if (copied && cached.exists() && cached.length() > 0L) cached else null
                        }
                        if (stagedFile == null) {
                            Result.failure(IllegalStateException("无法读取所选小说文件"))
                        } else {
                            onImportNovelFileAsProject(
                                stagedFile,
                                defaultTitle,
                                DramaGenre.NOVEL_GENERAL,
                                VideoAspectRatio.LANDSCAPE_16_9.ratio,
                                "zh_male_narrator_warm"
                            )
                        }
                    }
                    ext != "epub" && onImportNovelMarkdown != null -> {
                        val rawText = withContext(Dispatchers.IO) {
                            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        }.orEmpty()
                        if (rawText.isBlank()) {
                            Result.failure(IllegalStateException("所选小说文件为空"))
                        } else {
                            onImportNovelMarkdown(
                                rawText,
                                defaultTitle,
                                DramaGenre.NOVEL_GENERAL,
                                VideoAspectRatio.LANDSCAPE_16_9.ratio,
                                "zh_male_narrator_warm"
                            )
                        }
                    }
                    else -> Result.failure(IllegalStateException("当前环境暂未接入 .$ext 小说导入服务"))
                }
            }
            else -> Result.failure(IllegalStateException("暂不支持 .$ext 格式，请选择 .txt / .epub / .docx / .md"))
        }
        result.fold(
            onSuccess = { imported -> "已导入小说项目：${imported.title}" },
            onFailure = { err -> "导入小说失败：${err.message ?: "文件解析异常"}" }
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "导入小说异常：${e.message ?: "未知错误"}"
    } finally {
        tempFile?.let { file ->
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { file.delete() }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryMaintenanceDisclosureCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    activeLifecycleTab: ProjectLifecycleFilterTab,
    lifecycleCounts: ProjectLifecycleCounts,
    activeTags: List<String>,
    effectiveSelectedTag: String?,
    hasSearchQuery: Boolean,
    isImportingBackup: Boolean,
    isImportingPortableZip: Boolean,
    onSelectLifecycleTab: (ProjectLifecycleFilterTab) -> Unit,
    onSelectTag: (String?) -> Unit,
    onResetFilters: () -> Unit,
    onTriggerImportBackup: () -> Unit,
    onTriggerImportPortableZip: () -> Unit
) {
    val hasNonDefaultView = activeLifecycleTab != ProjectLifecycleFilterTab.ACTIVE || effectiveSelectedTag != null
    val summaryText = buildString {
        if (activeLifecycleTab != ProjectLifecycleFilterTab.ACTIVE) {
            append("当前：${activeLifecycleTab.label}")
            if (effectiveSelectedTag != null) {
                append(" · #$effectiveSelectedTag")
            }
        } else if (effectiveSelectedTag != null) {
            append("标签：#$effectiveSelectedTag")
        } else {
            append("置顶 ${lifecycleCounts.pinnedCount} · 归档 ${lifecycleCounts.archivedCount} · 回收站 ${lifecycleCounts.trashCount}")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(
                1.dp,
                if (expanded || hasNonDefaultView) {
                    HuangguoColors.MangoGold.copy(alpha = 0.4f)
                } else {
                    HuangguoColors.BorderSubtle
                },
                RoundedCornerShape(12.dp)
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleExpanded() }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "项目库维护与归档",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = summaryText,
                    color = if (hasNonDefaultView) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = if (expanded) "收起" else "展开",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起项目库维护与归档" else "展开项目库维护与归档",
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HuangguoColors.InsetSurface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Lifecycle view filter tabs (活跃 / 置顶 / 归档 / 回收站)
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(ProjectLifecycleFilterTab.entries, key = { it.name }) { tab ->
                        val selected = activeLifecycleTab == tab
                        val tabCount = lifecycleCounts.countFor(tab)
                        val isTrashTab = tab == ProjectLifecycleFilterTab.TRASH
                        val selectedBg = if (isTrashTab) HuangguoColors.CrimsonHot else HuangguoColors.MangoGold
                        val unselectedBorder = if (isTrashTab && tabCount > 0) {
                            HuangguoColors.CrimsonHot.copy(alpha = 0.45f)
                        } else {
                            HuangguoColors.BorderSubtle
                        }
                        val unselectedText = if (isTrashTab && tabCount > 0) {
                            HuangguoColors.CrimsonHot
                        } else {
                            HuangguoColors.TextSecondary
                        }
                        Text(
                            text = "${tab.label} ($tabCount)",
                            color = if (selected) Color.White else unselectedText,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) selectedBg else HuangguoColors.SurfaceCard)
                                .border(
                                    1.dp,
                                    if (selected) selectedBg else unselectedBorder,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectLifecycleTab(tab) }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                }

                // Tag filter chip row derived from all active tags across lifecycleRecords
                if (activeTags.isNotEmpty() && activeLifecycleTab != ProjectLifecycleFilterTab.TRASH) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "标签",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item(key = "all_tags_chip") {
                                val allSelected = effectiveSelectedTag == null
                                Text(
                                    text = "全部",
                                    color = if (allSelected) Color.White else HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (allSelected) HuangguoColors.SkyProcessing else HuangguoColors.SurfaceCard)
                                        .border(
                                            1.dp,
                                            if (allSelected) HuangguoColors.SkyProcessing else HuangguoColors.BorderSubtle,
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable { onSelectTag(null) }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                            items(activeTags, key = { it.lowercase() }) { tag ->
                                val isSelected = effectiveSelectedTag?.equals(tag, ignoreCase = true) == true
                                Text(
                                    text = "#$tag",
                                    color = if (isSelected) Color.White else HuangguoColors.SkyProcessing,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSelected) HuangguoColors.SkyProcessing else HuangguoColors.InfoSoftBg)
                                        .border(
                                            1.dp,
                                            HuangguoColors.SkyProcessing.copy(alpha = if (isSelected) 1f else 0.35f),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .clickable { onSelectTag(if (isSelected) null else tag) }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                // Quick portable backup & library maintenance utilities
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (isImportingBackup) "备份导入中..." else "导入 JSON 备份",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.InfoSoftBg)
                            .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .clickable(enabled = !isImportingBackup) { onTriggerImportBackup() }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                    Text(
                        text = if (isImportingPortableZip) "工程包解包中..." else "导入便携工程包",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .clickable(enabled = !isImportingPortableZip) { onTriggerImportPortableZip() }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                    if (hasNonDefaultView || hasSearchQuery) {
                        Text(
                            text = "重置视图筛选",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                                .clickable { onResetFilters() }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun WorkbenchEmptyProjectsCard() {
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
            text = "还没有小说项目",
            color = HuangguoColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "点击右上角「新建小说项目」、上方长篇题材模板或「导入备份」即可一键立项",
            color = HuangguoColors.TextMuted,
            fontSize = 12.sp
        )
    }
}

@Composable
internal fun WorkbenchEmptyFilteredCard(
    trimmedSearchQuery: String,
    effectiveSelectedTag: String?,
    activeLifecycleTab: ProjectLifecycleFilterTab,
    onClearFilters: () -> Unit
) {
    val hasActiveFilters = trimmedSearchQuery.isNotEmpty() || effectiveSelectedTag != null
    val emptyTitle = when {
        trimmedSearchQuery.isNotEmpty() -> "未找到匹配「$trimmedSearchQuery」的书架项目"
        effectiveSelectedTag != null -> "「${activeLifecycleTab.label}」下暂无标签 #$effectiveSelectedTag 的项目"
        activeLifecycleTab == ProjectLifecycleFilterTab.PINNED -> "暂无已置顶项目"
        activeLifecycleTab == ProjectLifecycleFilterTab.ARCHIVED -> "暂无已归档项目"
        activeLifecycleTab == ProjectLifecycleFilterTab.TRASH -> "回收站为空"
        else -> "当前暂无活跃项目"
    }
    val emptyHint = when {
        hasActiveFilters -> null
        activeLifecycleTab == ProjectLifecycleFilterTab.PINNED -> "可在项目卡片右上角菜单中将常用项目置顶"
        activeLifecycleTab == ProjectLifecycleFilterTab.ARCHIVED -> "完结或暂存的项目可在菜单中归档收纳"
        activeLifecycleTab == ProjectLifecycleFilterTab.TRASH -> "移入回收站的项目会暂存于此，支持一键恢复或彻底删除"
        else -> "可切换到「已归档」或「回收站」查看历史项目"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = emptyTitle,
            color = HuangguoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!emptyHint.isNullOrBlank()) {
            Text(
                text = emptyHint,
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp
            )
        }
        if (hasActiveFilters) {
            Text(
                text = "清空筛选条件",
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .clickable { onClearFilters() }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkbenchProjectCard(
    proj: DramaProject,
    progressPair: Pair<Int, Int>?,
    shotProgressRow: ProjectShotProgressRow?,
    lifecycleRecord: ProjectLifecycleRecord?,
    effectiveSelectedTag: String?,
    isEditingThis: Boolean,
    isDuplicating: Boolean,
    editTitle: String,
    editGenre: DramaGenre,
    editAspectRatio: String,
    isSavingMetadata: Boolean,
    onEditTitleChange: (String) -> Unit,
    onEditGenreChange: (DramaGenre) -> Unit,
    onEditAspectRatioChange: (String) -> Unit,
    onOpenProject: () -> Unit,
    onTrashedCardClick: () -> Unit,
    onToggleTagFilter: (String) -> Unit,
    onRestoreProject: () -> Unit,
    onRequestPurgeProject: () -> Unit,
    onToggleEdit: () -> Unit,
    onDuplicateClick: () -> Unit,
    onTogglePin: (Boolean) -> Unit,
    onToggleArchive: (Boolean) -> Unit,
    onOpenTagsEditor: (List<String>) -> Unit,
    onSoftDelete: () -> Unit,
    onRequestPermanentDelete: () -> Unit,
    onCancelEdit: () -> Unit,
    onSaveMetadata: () -> Unit
) {
    val providerName = VideoProviderType.entries
        .firstOrNull { it.id == proj.defaultProviderId }?.displayName ?: proj.defaultProviderId
    val aspectRatioPreset = VideoAspectRatio.fromRatio(proj.aspectRatio)
    val doneChapters = progressPair?.first ?: 0
    val totalChapters = progressPair?.second ?: 0
    val totalShotCount = shotProgressRow?.totalShots ?: 0
    val completedShotCount = shotProgressRow?.completedShots ?: 0
    val failedShotCount = shotProgressRow?.failedShots ?: 0
    val progressRatio = computeProjectProgressRatio(
        doneChapters = doneChapters,
        totalChapters = totalChapters,
        shotProgress = shotProgressRow
    )
    val isTrashed = lifecycleRecord?.isTrashed == true
    val isArchived = lifecycleRecord?.isArchived == true && !isTrashed
    val isPinned = lifecycleRecord?.isPinned == true && !isTrashed
    val projectTags = lifecycleRecord?.tags.orEmpty()
    val cardBorderColor = when {
        isEditingThis -> HuangguoColors.MangoGold.copy(alpha = 0.55f)
        isTrashed -> HuangguoColors.CrimsonHot.copy(alpha = 0.35f)
        isPinned -> HuangguoColors.MangoGold.copy(alpha = 0.42f)
        else -> HuangguoColors.BorderSubtle
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, cardBorderColor, RoundedCornerShape(16.dp))
            .clickable {
                if (isTrashed) onTrashedCardClick() else onOpenProject()
            }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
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
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (isPinned) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = "已置顶",
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(10.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = "置顶",
                                color = HuangguoColors.MangoGold,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (isArchived) {
                        Text(
                            text = "已归档",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.SurfaceElevated)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    if (isTrashed) {
                        Text(
                            text = "回收站",
                            color = HuangguoColors.CrimsonHot,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.CrimsonHot.copy(alpha = 0.14f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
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
                    Text(
                        text = aspectRatioPreset.displayName,
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.InfoSoftBg)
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
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val shotSuffix = if (totalShotCount > 0) {
                        val failPart = if (failedShotCount > 0) " · 失败 $failedShotCount" else ""
                        " · 分镜 $completedShotCount/$totalShotCount$failPart"
                    } else {
                        ""
                    }
                    Text(
                        text = "已成片 $doneChapters / $totalChapters 章$shotSuffix",
                        color = if ((totalChapters > 0 && doneChapters >= totalChapters) ||
                            (totalChapters == 0 && totalShotCount > 0 && completedShotCount >= totalShotCount)
                        ) {
                            HuangguoColors.EmeraldDone
                        } else {
                            HuangguoColors.TextSecondary
                        },
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (totalChapters > 0 || totalShotCount > 0) {
                        Text(
                            text = "${(progressRatio * 100).toInt()}%",
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                LinearProgressIndicator(
                    progress = { progressRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = if (totalChapters > 0 && doneChapters >= totalChapters) {
                        HuangguoColors.EmeraldDone
                    } else {
                        HuangguoColors.MangoGold
                    },
                    trackColor = HuangguoColors.SurfaceElevated
                )
                if (projectTags.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        projectTags.forEach { tag ->
                            val isTagActive = effectiveSelectedTag?.equals(tag, ignoreCase = true) == true
                            Text(
                                text = "#$tag",
                                color = if (isTagActive) Color.White else HuangguoColors.SkyProcessing,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isTagActive) HuangguoColors.SkyProcessing else HuangguoColors.InfoSoftBg)
                                    .border(
                                        1.dp,
                                        HuangguoColors.SkyProcessing.copy(alpha = if (isTagActive) 1f else 0.25f),
                                        RoundedCornerShape(6.dp)
                                    )
                                    .clickable(enabled = !isTrashed) { onToggleTagFilter(tag) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            ProjectCardActionColumn(
                projectId = proj.id,
                isTrashed = isTrashed,
                isArchived = isArchived,
                isPinned = isPinned,
                isEditingThis = isEditingThis,
                isDuplicating = isDuplicating,
                projectTags = projectTags,
                onRestoreProject = onRestoreProject,
                onRequestPurgeProject = onRequestPurgeProject,
                onToggleEdit = onToggleEdit,
                onDuplicateClick = onDuplicateClick,
                onTogglePin = onTogglePin,
                onToggleArchive = onToggleArchive,
                onOpenTagsEditor = onOpenTagsEditor,
                onSoftDelete = onSoftDelete,
                onRequestPermanentDelete = onRequestPermanentDelete
            )
        }

        if (isEditingThis) {
            ProjectInlineMetadataEditor(
                editTitle = editTitle,
                editGenre = editGenre,
                editAspectRatio = editAspectRatio,
                isSavingMetadata = isSavingMetadata,
                onEditTitleChange = onEditTitleChange,
                onEditGenreChange = onEditGenreChange,
                onEditAspectRatioChange = onEditAspectRatioChange,
                onCancelEdit = onCancelEdit,
                onSaveMetadata = onSaveMetadata
            )
        }
    }
}

@Composable
internal fun ProjectCardActionColumn(
    projectId: String,
    isTrashed: Boolean,
    isArchived: Boolean,
    isPinned: Boolean,
    isEditingThis: Boolean,
    isDuplicating: Boolean,
    projectTags: List<String>,
    onRestoreProject: () -> Unit,
    onRequestPurgeProject: () -> Unit,
    onToggleEdit: () -> Unit,
    onDuplicateClick: () -> Unit,
    onTogglePin: (Boolean) -> Unit,
    onToggleArchive: (Boolean) -> Unit,
    onOpenTagsEditor: (List<String>) -> Unit,
    onSoftDelete: () -> Unit,
    onRequestPermanentDelete: () -> Unit
) {
    var showOverflowMenu by remember(projectId) { mutableStateOf(false) }

    if (isTrashed) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.SuccessSoftBg)
                    .border(1.dp, HuangguoColors.EmeraldDone.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable { onRestoreProject() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = HuangguoColors.EmeraldDone,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "恢复项目",
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "彻底删除",
                color = HuangguoColors.CrimsonHot,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.CrimsonHot.copy(alpha = 0.12f))
                    .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable { onRequestPurgeProject() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            )
        }
    } else {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = if (isEditingThis) "收起" else "编辑",
                color = if (isEditingThis) Color.White else HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isEditingThis) HuangguoColors.MangoGold else HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .clickable { onToggleEdit() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            )
            Text(
                text = if (isDuplicating) "克隆中" else "克隆",
                color = if (isDuplicating) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isDuplicating) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                    .border(
                        1.dp,
                        if (isDuplicating) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.35f),
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(enabled = !isDuplicating) { onDuplicateClick() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            )
            Box {
                IconButton(onClick = { showOverflowMenu = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "项目更多操作",
                        tint = HuangguoColors.TextSecondary
                    )
                }
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = { showOverflowMenu = false },
                    containerColor = HuangguoColors.SurfaceCard
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isPinned) "取消置顶" else "置顶项目",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onTogglePin(!isPinned)
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isArchived) "恢复活跃" else "归档项目",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onToggleArchive(!isArchived)
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "编辑标签",
                                color = HuangguoColors.SkyProcessing,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onOpenTagsEditor(projectTags)
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "移入回收站",
                                color = HuangguoColors.CrimsonHot,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onSoftDelete()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "直接永久删除",
                                color = HuangguoColors.TextMuted,
                                fontSize = 12.sp
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onRequestPermanentDelete()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProjectInlineMetadataEditor(
    editTitle: String,
    editGenre: DramaGenre,
    editAspectRatio: String,
    isSavingMetadata: Boolean,
    onEditTitleChange: (String) -> Unit,
    onEditGenreChange: (DramaGenre) -> Unit,
    onEditAspectRatioChange: (String) -> Unit,
    onCancelEdit: () -> Unit,
    onSaveMetadata: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(12.dp)
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "编辑项目元数据",
            color = HuangguoColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        OutlinedTextField(
            value = editTitle,
            onValueChange = onEditTitleChange,
            label = { Text("项目书名") },
            singleLine = true,
            colors = workbenchFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Text("题材分类", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val selectableGenres = DramaGenre.entries.filter { it != DramaGenre.ALL && it != DramaGenre.MY_WORKS }
            selectableGenres.forEach { g ->
                val selected = g == editGenre
                Text(
                    text = g.label,
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                        .border(
                            1.dp,
                            if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onEditGenreChange(g) }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
        Text("成片画幅", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VideoAspectRatio.entries.forEach { ratio ->
                val selected = ratio.ratio == editAspectRatio
                Text(
                    text = ratio.displayName,
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                        .border(
                            1.dp,
                            if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onEditAspectRatioChange(ratio.ratio) }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "取消编辑",
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onCancelEdit() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isSavingMetadata) "保存中..." else "保存修改",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSavingMetadata) HuangguoColors.TextMuted else HuangguoColors.MangoGold)
                    .clickable(enabled = !isSavingMetadata) { onSaveMetadata() }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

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
                    .verticalScroll(rememberScrollState())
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
