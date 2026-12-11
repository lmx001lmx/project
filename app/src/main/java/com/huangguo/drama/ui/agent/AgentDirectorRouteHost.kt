package com.huangguo.drama.ui.agent

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.media.ExportDeliveryHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AgentDirectorRouteHost(
    repository: DramaRepository,
    agentCore: NovelAgentCore,
    modelSlotStore: AgentModelSlotStore,
    projects: List<DramaProject>,
    pendingExternalUri: Uri? = null,
    onExternalUriConsumed: (Uri) -> Unit = {},
    onOpenLegacyStudio: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionState by agentCore.sessionState.collectAsState()
    val registryState by modelSlotStore.registryState.collectAsState()
    val secureConfigStore = remember(context) { SecureConfigStore(context) }

    val activeProjectId = sessionState.projectId.orEmpty()
    val activeProject = remember(projects, activeProjectId) {
        projects.firstOrNull { it.id == activeProjectId }
            ?: projects.firstOrNull()
    }
    val resolvedProjectId = activeProject?.id.orEmpty()

    val episodes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeEpisodes(resolvedProjectId) else flowOf(emptyList<Episode>())
    }.collectAsState(initial = emptyList())

    val characters by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeCharacters(resolvedProjectId) else flowOf(emptyList<CharacterAsset>())
    }.collectAsState(initial = emptyList())

    val scenes by remember(resolvedProjectId) {
        if (resolvedProjectId.isNotBlank()) repository.observeScenes(resolvedProjectId) else flowOf(emptyList<SceneAsset>())
    }.collectAsState(initial = emptyList())

    var pendingImportError by remember { mutableStateOf<String?>(null) }

    fun importNovelFromUri(uri: Uri) {
        scope.launch {
            try {
                val (title, text) = withContext(Dispatchers.IO) {
                    val tempFile = copyUriToTempNovelFile(context, uri)
                    try {
                        val parsedBook = NovelChapterParser.parseFile(tempFile)
                        val rawText = parsedBook.chapters.joinToString("\n\n") { chapter ->
                            "${chapter.title}\n${chapter.content}"
                        }
                        val cleanTitle = parsedBook.bookTitle
                            .removePrefix("agent_import_")
                            .ifBlank { "导入小说" }
                        cleanTitle to rawText
                    } finally {
                        runCatching { tempFile.delete() }
                    }
                }
                if (text.isBlank()) {
                    Toast.makeText(context, "未能从文件中读取到有效小说正文", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                agentCore.sendUserMessage(
                    text = "我导入了长篇小说《$title》（约 ${text.length} 字）。请严格按原著解析章节、建立世界观与角色设定，先生成主要角色的真人定妆照等我确认，确认后再全自动按 16:9 影视标准出片。",
                    attachedNovelTitle = title,
                    attachedNovelText = text
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pendingImportError = e.message ?: "读取小说文件失败"
                Toast.makeText(context, "导入失败：${pendingImportError}", Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(pendingExternalUri) {
        val uri = pendingExternalUri ?: return@LaunchedEffect
        importNovelFromUri(uri)
        onExternalUriConsumed(uri)
    }

    val novelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importNovelFromUri(uri)
        }
    }

    AgentDirectorScreen(
        sessionState = sessionState,
        projects = projects,
        activeProject = activeProject,
        episodes = episodes,
        characters = characters,
        scenes = scenes,
        registryState = registryState,
        onSendMessage = { text ->
            scope.launch {
                agentCore.sendUserMessage(text = text)
            }
        },
        onImportNovelFile = {
            novelPickerLauncher.launch(arrayOf("text/plain", "application/epub+zip", "*/*"))
        },
        onRespondApproval = { requestId, approved, feedback ->
            scope.launch {
                agentCore.respondToApproval(
                    requestId = requestId,
                    approved = approved,
                    userFeedback = feedback
                )
            }
        },
        onPauseRun = {
            agentCore.pauseRun()
        },
        onSelectProject = { projectId ->
            val targetTitle = projects.firstOrNull { it.id == projectId }?.title.orEmpty()
            scope.launch {
                agentCore.switchProjectSession(projectId = projectId, title = targetTitle)
            }
        },
        onCreateNewNovelChat = {
            scope.launch {
                agentCore.createNewSession(projectId = "", projectTitle = "")
            }
        },
        onOpenModelSettings = {
            // Handled inline by AgentDirectorScreen's Scheme A dual-tab settings view
        },
        onOpenLegacyStudio = onOpenLegacyStudio,
        onPlayVideo = { path ->
            val file = File(path)
            if (!file.exists()) {
                Toast.makeText(context, "成片文件不存在或尚未生成", Toast.LENGTH_SHORT).show()
            } else {
                runCatching {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "video/mp4")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "播放成片"))
                }.onFailure { err ->
                    Toast.makeText(context, "无法打开播放器：${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        },
        onExportVideo = { path ->
            val file = File(path)
            if (!file.exists()) {
                Toast.makeText(context, "成片文件不存在", Toast.LENGTH_SHORT).show()
            } else {
                scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        ExportDeliveryHelper.saveFileToPublicDownloads(context, file)
                    }
                    val msg = saved.fold(
                        onSuccess = { "已保存到系统下载：$it" },
                        onFailure = { "导出失败：${it.message}" }
                    )
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        },
        onMergeLongFilm = {
            val title = activeProject?.title?.ifBlank { "当前小说" } ?: "当前小说"
            scope.launch {
                agentCore.sendUserMessage(
                    text = "请把《$title》所有已完成章节按顺序分段合并为一部完整的 16:9 长片 MP4，并回报输出路径。"
                )
            }
        },
        onSaveProfile = { profile, apiKey ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.upsertProfile(profile = profile, apiKey = apiKey)
                modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
            }
        },
        onDeleteProfile = { profileId ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.deleteProfile(profileId)
                modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
            }
        },
        onAssignSlot = { slot, profileId ->
            scope.launch(Dispatchers.IO) {
                modelSlotStore.assignSlot(slot, profileId)
                modelSlotStore.syncBackToLegacyConfig(secureConfigStore)
            }
        },
        onUpdateApprovalPolicy = { policy ->
            scope.launch {
                agentCore.updateApprovalPolicy(policy)
            }
        }
    )
}

private fun copyUriToTempNovelFile(context: android.content.Context, uri: Uri): File {
    val displayName = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull().orEmpty().ifBlank { "novel.txt" }
    val safeName = displayName.replace(Regex("""[^a-zA-Z0-9._\u4e00-\u9fa5-]"""), "_")
    val tempFile = File(context.cacheDir, "agent_import_$safeName")
    context.contentResolver.openInputStream(uri)?.use { input ->
        tempFile.outputStream().use { output ->
            input.copyTo(output)
        }
    } ?: error("无法打开所选文件")
    return tempFile
}
