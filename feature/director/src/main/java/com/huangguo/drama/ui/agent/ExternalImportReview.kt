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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.huangguo.drama.ExternalDocument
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

internal class ExternalImportReviewState(val uri: Uri) {
    var document by mutableStateOf<ExternalDocument?>(null)
    var reviewed by mutableStateOf<ReviewedNovel?>(null)
    var failure by mutableStateOf<String?>(null)
    var sendFailure by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
}

internal class ExternalImportReviewMemory : ViewModel() {
    private var activeReview: ExternalImportReviewState? = null
    private var readJob: kotlinx.coroutines.Job? = null

    fun reviewFor(uri: Uri): ExternalImportReviewState {
        if (activeReview?.uri != uri) {
            readJob?.cancel()
            activeReview = ExternalImportReviewState(uri)
        }
        return checkNotNull(activeReview)
    }

    fun describe(state: ExternalImportReviewState, describe: suspend (Uri) -> ExternalDocument) {
        if (state.document != null || state.failure != null) return
        read(state) {
            runCatchingCancellable { describe(state.uri) }
                .onSuccess { state.document = it }
                .onFailure { state.failure = it.message ?: "无法读取文件信息" }
        }
    }

    fun preview(state: ExternalImportReviewState, preview: suspend (ExternalDocument) -> ReviewedNovel) {
        val document = state.document ?: return
        state.failure = null
        read(state) {
            runCatchingCancellable { preview(document) }
                .onSuccess { state.reviewed = it }
                .onFailure { state.failure = it.message ?: "读取小说失败" }
        }
    }

    private fun read(state: ExternalImportReviewState, action: suspend () -> Unit) {
        if (activeReview !== state || state.busy) return
        state.busy = true
        readJob = viewModelScope.launch {
            try {
                action()
            } finally {
                state.busy = false
            }
        }
    }

    fun clear(state: ExternalImportReviewState) {
        if (activeReview !== state) return
        readJob?.cancel()
        readJob = null
        activeReview = null
    }
}

/** Reviewed text stays in memory across configuration changes; Send uses this exact snapshot. */
@Composable
fun ExternalImportReview(
    uri: Uri,
    agentEnabled: Boolean,
    onDismiss: () -> Unit,
    onImportProject: (ExternalDocument) -> Unit,
    onSend: (ReviewedNovel, (String?) -> Unit) -> Unit,
    describe: suspend (Uri) -> ExternalDocument,
    preview: suspend (ExternalDocument) -> ReviewedNovel
) {
    val memory: ExternalImportReviewMemory = androidx.lifecycle.viewmodel.compose.viewModel()
    val review = memory.reviewFor(uri)
    LaunchedEffect(uri) { memory.describe(review, describe) }
    val source = review.document
    val novel = review.reviewed
    val importProject = !agentEnabled || source?.isArchive == true
    AlertDialog(
        onDismissRequest = {
            if (!review.busy) {
                memory.clear(review)
                onDismiss()
            }
        },
        title = { Text(if (novel == null) "确认导入文件" else "发送前预览") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    review.failure != null -> Text(review.failure.orEmpty().take(250))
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
                review.sendFailure?.let { Text(it.take(250)) }
            }
        },
        dismissButton = {
            if (!importProject && source != null && review.failure == null) {
                TextButton(enabled = !review.busy, onClick = {
                    if (review.busy) return@TextButton
                    memory.clear(review)
                    onImportProject(source)
                }) { Text("导入本地项目") }
            }
            TextButton(enabled = !review.busy, onClick = {
                memory.clear(review)
                onDismiss()
            }) { Text("取消") }
        },
        confirmButton = {
            if (review.failure != null) {
                TextButton(enabled = !review.busy, onClick = {
                    review.failure = null
                    if (review.document == null) memory.describe(review, describe)
                    else memory.preview(review, preview)
                }) { Text("重试") }
            }
            if (source != null && review.failure == null) {
                TextButton(enabled = !review.busy, onClick = {
                    if (review.busy) return@TextButton
                    when {
                        importProject -> {
                            memory.clear(review)
                            onImportProject(source)
                        }
                        novel != null -> {
                            review.busy = true
                            review.sendFailure = null
                            onSend(novel) { message ->
                                review.sendFailure = message
                                review.busy = false
                                if (message == null) memory.clear(review)
                            }
                        }
                        else -> memory.preview(review, preview)
                    }
                }) {
                    Text(when {
                        review.busy -> "处理中…"
                        importProject -> "导入项目"
                        novel != null -> "发送给导演"
                        else -> "本地预览"
                    })
                }
            }
        }
    )
}
