package com.huangguo.drama.ui.agent

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.huangguo.drama.ExternalDocument
import com.huangguo.drama.describeExternalDocument
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.withExternalFile
import kotlinx.coroutines.launch

data class ReviewedNovel(val title: String, val text: String, val book: ParsedNovelBook? = null)

suspend fun readNovelPreview(context: android.content.Context, document: ExternalDocument): ReviewedNovel {
    require(!document.isArchive)
    return withExternalFile(context, document) { file ->
        val book = NovelChapterParser.parseFile(file)
        val characters = book.chapters.sumOf { it.title.length.toLong() + it.content.length + 3 }
        require(characters <= NovelChapterParser.MAX_PLAIN_TEXT_FILE_BYTES) { "小说正文过长，请分卷导入" }
        val text = book.chapters.joinToString("\n\n") { "${it.title}\n${it.content}" }
        require(text.isNotBlank()) { "未读取到有效小说正文" }
        val tempStem = file.nameWithoutExtension.trim()
        val resolvedTitle = book.bookTitle.trim()
            .takeIf { it.isNotBlank() && it != tempStem && it != "未命名小说" }
            ?: document.title
        ReviewedNovel(resolvedTitle.take(120).ifBlank { document.title }, text, book)
    }
}

/** Keep the reviewed text only in memory. Reading the URI again on Send could change the attachment. */
@Composable
fun ExternalImportReview(
    uri: Uri,
    agentEnabled: Boolean,
    onDismiss: () -> Unit,
    onImportProject: (ExternalDocument) -> Unit,
    onSend: (ReviewedNovel, (String) -> Unit) -> Unit,
    describe: suspend (Uri) -> ExternalDocument,
    preview: suspend (ExternalDocument) -> ReviewedNovel
) {
    val scope = rememberCoroutineScope()
    var document by remember(uri) { mutableStateOf<ExternalDocument?>(null) }
    var reviewed by remember(uri) { mutableStateOf<ReviewedNovel?>(null) }
    var failure by remember(uri) { mutableStateOf<String?>(null) }
    var sendFailure by remember(uri) { mutableStateOf<String?>(null) }
    var busy by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        runCatchingCancellable { describe(uri) }
            .onSuccess { document = it }
            .onFailure { failure = it.message ?: "无法读取文件信息" }
    }
    val source = document
    val novel = reviewed
    val importProject = !agentEnabled || source?.isArchive == true
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (novel == null) "确认导入文件" else "发送前预览") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    failure != null -> Text(failure.orEmpty().take(250))
                    source == null -> Text("正在读取文件信息…")
                    novel != null -> {
                        Text("《${novel.title}》共 ${novel.book?.chapters?.size ?: 1} 章，约 ${novel.text.length} 字。发送后，当前对话的导演可能将正文交给远程模型处理，并生成角色定妆照，可能产生费用。")
                        Text("\n正文节选\n${novel.text.take(1000)}")
                    }
                    else -> {
                        Text("${source.title}.${source.extension}\n来源：${uri.authority}")
                        Text(if (importProject) "将导入本地项目。" else "先在本地解析小说，预览后可选择发送给导演。")
                    }
                }
                sendFailure?.let { Text(it.take(250)) }
            }
        },
        dismissButton = {
            if (!importProject && source != null && failure == null) {
                TextButton(enabled = !busy, onClick = {
                    if (busy) return@TextButton
                    busy = true
                    onImportProject(source)
                }) { Text("导入本地项目") }
            }
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            if (source != null && failure == null) {
                TextButton(enabled = !busy, onClick = {
                    if (busy) return@TextButton
                    busy = true
                    when {
                        importProject -> onImportProject(source)
                        novel != null -> {
                            sendFailure = null
                            onSend(novel) { message ->
                                sendFailure = message
                                busy = false
                            }
                        }
                        else -> scope.launch {
                            try {
                                runCatchingCancellable { preview(source) }
                                    .onSuccess { reviewed = it }
                                    .onFailure { failure = it.message ?: "读取小说失败" }
                            } finally {
                                busy = false
                            }
                        }
                    }
                }) {
                    Text(when {
                        busy -> "处理中…"
                        importProject -> "导入项目"
                        novel != null -> "发送给导演"
                        else -> "本地预览"
                    })
                }
            }
        }
    )
}
