package com.huangguo.drama.ui.agent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.huangguo.drama.comic.ComicBatchDeleteResult
import com.huangguo.drama.comic.ComicBatchRestoreResult
import com.huangguo.drama.comic.ComicBookRetryReport
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicImportConflictPolicy
import com.huangguo.drama.comic.ComicIncompleteBatch
import com.huangguo.drama.ui.comic.ComicReadingProgressWriter
import java.io.File
import kotlinx.coroutines.Job

/** 漫画项目/会话级状态容器；与原先按 (pid, sessionId) 分组的 remember 生命周期一致。 */
internal class AgentComicRouteState {
    var comicChapters by mutableStateOf<List<ComicChapterSummary>>(emptyList())
    var activeComicChapter by mutableStateOf<ComicChapter?>(null)
    var comicBatchDeleteResult by mutableStateOf<ComicBatchDeleteResult?>(null)
    var comicBatchRestoreResult by mutableStateOf<ComicBatchRestoreResult?>(null)
    var comicBookRetryReport by mutableStateOf<ComicBookRetryReport?>(null)
    val progressWriter = ComicReadingProgressWriter()
    var publicationExport by mutableStateOf(com.huangguo.drama.ui.comic.ComicPublicationExportState())
    var comicStatusMessage by mutableStateOf("")
    var comicReloadJob by mutableStateOf<Job?>(null)
    var incompleteBatchesReloadJob: Job? = null
    var shareChapter by mutableStateOf<ComicChapter?>(null)
    var omnibusFiles by mutableStateOf<List<File>>(emptyList())
    var incompleteComicBatches by mutableStateOf<List<ComicIncompleteBatch>>(emptyList())
    var pendingImageReplaceTarget by mutableStateOf<Triple<ComicChapter, String, Long>?>(null)
    var pendingAssetPickCallback by mutableStateOf<((String) -> Unit)?>(null)
    var pickingBundle by mutableStateOf(false)
    var pendingBundlePolicy by mutableStateOf(ComicImportConflictPolicy.SAVE_AS_NEW_VERSION)
    var pendingBundleResult by mutableStateOf<((Result<Int>) -> Unit)?>(null)
    val discardingBatchPaths: MutableSet<String> = mutableSetOf()
}

/** 旧版公共存储权限请求只保留最近一次待执行动作，切换会话/epoch 时失效。 */
internal class AgentLegacyStorageState {
    var pendingAction by mutableStateOf<(() -> Unit)?>(null)
}
