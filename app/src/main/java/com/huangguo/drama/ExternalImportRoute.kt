package com.huangguo.drama

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.ui.agent.ExternalImportReview
import com.huangguo.drama.ui.agent.readNovelPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal data class NovelImporterHandle(
    val openPicker: () -> Unit,
    val isImporting: Boolean
)

private val ImportTargetStateSaver = Saver<MutableState<Triple<String, String, Long>?>, List<Any>>(
    save = { state -> state.value?.let { listOf(it.first, it.second, it.third) } ?: emptyList() },
    restore = { values ->
        mutableStateOf(if (values.isEmpty()) null else Triple(values[0] as String, values[1] as String, values[2] as Long))
    }
)

// The picker and review stay mounted across tab changes, including pending external intents.
@Composable
internal fun rememberNovelImporter(
    repository: DramaRepository,
    pendingExternalUri: Uri?,
    onExternalUriConsumed: (Uri) -> Unit,
    agentCore: NovelAgentCore?,
    agentEnabled: Boolean,
    currentRoute: String?,
    navController: NavHostController,
    scope: CoroutineScope,
    banner: MutableState<String?>
): NovelImporterHandle {
    val context = LocalContext.current.applicationContext
    var externalImportBanner by banner
    var pickedUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pickerOriginDirectorTarget by rememberSaveable(saver = ImportTargetStateSaver) { mutableStateOf<Triple<String, String, Long>?>(null) }
    var activeImportCount by remember { mutableIntStateOf(0) }
    fun directorTarget() = agentCore?.let { core ->
        core.captureMessageTarget().takeIf { core.isSessionReady(it.third) }
    }
    val novelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            pickerOriginDirectorTarget = null
        } else {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        pickedUri = uri
    }
    val reviewUri = pendingExternalUri ?: pickedUri
    if (reviewUri != null) key(reviewUri, pendingExternalUri != null) {
        val originalTarget by rememberSaveable(saver = ImportTargetStateSaver) {
            mutableStateOf(if (pendingExternalUri != null) directorTarget() else pickerOriginDirectorTarget)
        }
        fun consume() {
            if (pendingExternalUri != null) onExternalUriConsumed(reviewUri) else {
                pickerOriginDirectorTarget = null
                pickedUri = null
            }
        }
        ExternalImportReview(
            uri = reviewUri,
            agentEnabled = agentEnabled,
            describe = { describeExternalDocument(context, it) },
            preview = { readNovelPreview(context, it) },
            onDismiss = {
                consume()
                scope.launch {
                    withContext(NonCancellable + Dispatchers.IO) {
                        discardPendingExternalDocument(context, reviewUri)
                    }
                }
            },
            onImportProject = { document ->
                consume()
                scope.launch {
                    activeImportCount++
                    try {
                        externalImportBanner = "正在导入外部文件..."
                        runCatchingCancellable {
                            importExternalDocument(
                                context = context,
                                repository = repository,
                                document = document,
                                activeProviderId = ""
                            )
                        }.onSuccess { imported ->
                            externalImportBanner = "已导入外部项目：${imported.title}"
                            navController.navigate(buildStudioRoute(imported.id))
                        }.onFailure { err ->
                            externalImportBanner = "外部文件导入失败：${err.message ?: "格式无效"}"
                        }
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) {
                            discardPendingExternalDocument(context, reviewUri)
                        }
                        activeImportCount = (activeImportCount - 1).coerceAtLeast(0)
                    }
                }
            },
            onSend = { novel, onFinished ->
                val reviewTarget = originalTarget ?: directorTarget()
                val core = agentCore
                if (reviewTarget == null || core == null) {
                    onFinished("导演会话尚未就绪，请稍后重试，或选择导入本地项目")
                } else {
                    scope.launch {
                        activeImportCount++
                        var queued = false
                        try {
                            runCatchingCancellable {
                                core.sendUserMessage(
                                    text = "我导入了长篇小说《${novel.title}》（约 ${novel.text.length} 字）。请严格按原著解析章节、建立世界观与角色设定，先生成主要角色的角色设定图等我确认，确认后再按项目画幅全自动生成漫画。",
                                    attachedNovelTitle = novel.title,
                                    attachedNovelText = novel.text,
                                    attachedBook = novel.book,
                                    expectedSessionId = reviewTarget.first,
                                    expectedProjectId = reviewTarget.second,
                                    expectedSessionEpoch = reviewTarget.third,
                                    onQueued = {
                                        queued = true
                                        onFinished(null)
                                        consume()
                                        scope.launch(Dispatchers.IO) {
                                            discardPendingExternalDocument(context, reviewUri)
                                        }
                                        val liveRoute = navController.currentBackStackEntry?.destination?.route
                                        if (liveRoute != TopTab.DIRECTOR.route) {
                                            if (!navController.popBackStack(TopTab.DIRECTOR.route, inclusive = false)) {
                                                navController.navigate(TopTab.DIRECTOR.route) { launchSingleTop = true }
                                            }
                                        }
                                    }
                                )
                            }.onFailure { err ->
                                val message = err.message ?: "发送小说失败，请重试"
                                if (queued) externalImportBanner = message else onFinished(message)
                            }
                        } catch (ce: CancellationException) {
                            if (!queued) onFinished("发送已中断，请重试")
                            throw ce
                        } finally {
                            activeImportCount = (activeImportCount - 1).coerceAtLeast(0)
                        }
                    }
                }
            }
        )
    }

    return NovelImporterHandle(
        openPicker = {
            pickerOriginDirectorTarget = directorTarget()
            runCatchingCancellable { novelPicker.launch(arrayOf("*/*")) }
                .onFailure {
                    pickerOriginDirectorTarget = null
                    externalImportBanner = "无法打开文件选择器"
                }
        },
        isImporting = activeImportCount > 0
    )
}
