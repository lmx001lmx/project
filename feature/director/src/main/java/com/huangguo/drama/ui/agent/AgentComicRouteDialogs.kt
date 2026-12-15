package com.huangguo.drama.ui.agent

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicShareHelper
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun AgentComicRuntime.AgentComicRouteDialogs(payment: ComicPaymentGate.Prompt?) {
    if (omnibusFiles.isNotEmpty()) {
        val files = omnibusFiles
        AlertDialog(onDismissRequest = { omnibusFiles = emptyList() }, title = { Text("漫画合集已导出") },
            text = { Column {
                Text("选择 PDF 或 CBZ 保存、分享。来源话次变化后请重新导出合集。")
                files.forEach { file ->
                    TextButton(onClick = {
                        runWithLegacyStoragePermission {
                            omnibusFiles = emptyList()
                            launchComicTask("保存漫画合集") {
                                val saved = withContext(Dispatchers.IO) {
                                    val ctx = coroutineContext
                                    ComicShareHelper.saveDocumentToDownloads(context, file) { ctx.ensureActive() }
                                }
                                currentCoroutineContext()[ComicCallBudget]?.verify()
                                Toast.makeText(context, formatComicDocumentDelivery(file.extension.uppercase(java.util.Locale.ROOT), file, saved),
                                    Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text("保存 ${file.extension.uppercase(java.util.Locale.ROOT)} 到下载目录") }
                    TextButton(onClick = {
                        omnibusFiles = emptyList()
                        launchComicTask("分享漫画合集") {
                            val intent = withContext(Dispatchers.IO) {
                                ComicShareHelper.buildShareIntent(context, listOf(file), "分享漫画合集").getOrThrow()
                            }
                            currentCoroutineContext()[ComicCallBudget]?.verify()
                            context.startActivity(intent)
                        }
                    }) { Text("分享 ${file.extension.uppercase(java.util.Locale.ROOT)} 合集") }
                }
            } }, confirmButton = { TextButton(onClick = { omnibusFiles = emptyList() }) { Text("完成") } })
    }
    payment?.let { prompt ->
        key(prompt) {
            AlertDialog(onDismissRequest = { prompt.respond(false) }, title = { Text(prompt.request.title) },
                text = { Text(prompt.request.description) },
                confirmButton = { TextButton(onClick = { prompt.respond(true) }) { Text("仅批准本次操作") } },
                dismissButton = { TextButton(onClick = { prompt.respond(false) }) { Text("取消") } })
        }
    }
    motionRequest?.let { request ->
        val stalePanels = request.chapter.panels.count { it.needsRedraw }
        val canConfirm = stalePanels == 0 || request.allowStaleArtwork
        AlertDialog(onDismissRequest = { motionRequest = null }, title = { Text("转为动态漫 · ${request.chapter.title}") },
            text = {
                Column {
                    Text("新建独立分集可保留已有视频和分镜。")
                    if (stalePanels > 0) {
                        Text("注意：有 $stalePanels 格修改了分镜描述但尚未重绘，建议先重绘后再转。")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = request.allowStaleArtwork,
                                onCheckedChange = { motionRequest = request.copy(allowStaleArtwork = it) }
                            )
                            Text("明确确认沿用未重绘旧底图转动态漫")
                        }
                    }
                    request.conflict?.let { (ep, shots, takes) ->
                        Text("覆盖第 ${ep.episodeNumber} 集《${ep.title}》将删除原有 ${shots.size} 个分镜、${takes.size} 条拍摄素材，并使原导出失效。")
                        TextButton(enabled = canConfirm, onClick = { convertMotionRequest(request, true) }) { Text("确认覆盖第 ${ep.episodeNumber} 集") }
                    }
                }
            }, confirmButton = { TextButton(enabled = canConfirm, onClick = { convertMotionRequest(request, false) }) { Text("新建独立分集") } },
            dismissButton = { TextButton(onClick = { motionRequest = null }) { Text("取消") } })
    }
    shareChapter?.let { chapter ->
        AlertDialog(onDismissRequest = { shareChapter = null }, title = { Text("选择分享格式") },
            text = { Column {
                chapter.shareFormats().keys.forEach { format ->
                    TextButton(onClick = {
                        shareChapter = null
                        launchComicTask("准备分享") {
                            val intent = withContext(Dispatchers.IO) {
                                val live = loadExact(chapter.id)
                                check(live.createdAtMs == chapter.createdAtMs && live.contentVersion == chapter.contentVersion) { "漫画已修改，请重新导出" }
                                val files = live.shareFormats().getValue(format).map { File(it) }
                                check(files.all { ComicShareHelper.isSafeExportFile(it) }) { "漫画成品不完整，请重新导出" }
                                ComicShareHelper.buildShareIntent(context = context, files = files, chooserTitle = "分享漫画 · $format").getOrThrow()
                            }
                            currentCoroutineContext()[ComicCallBudget]?.verify()
                            context.startActivity(intent)
                        }
                    }) { Text(format) }
                }
            } }, confirmButton = { TextButton(onClick = { shareChapter = null }) { Text("取消") } })
    }
}
