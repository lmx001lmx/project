package com.huangguo.drama.ui.agent

import android.widget.Toast
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBookPlanner
import com.huangguo.drama.comic.ComicBubblePlacement
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterEndSnapshot
import com.huangguo.drama.comic.ComicFidelityIssue
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicSpeechBubble
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun AgentComicRuntime.revisePanelSource(expected: ComicChapter, panelId: String, source: String) {
    val store = comicBookStore ?: return
    if (expected.projectId != pid || expected.id != activeComicChapter?.id) return
    launchComicTask("局部改编分镜") {
        val revised = withContext(Dispatchers.IO) { store.revisePanelSource(expected, panelId, source) }
        if (isCurrent()) {
            activeComicChapter = revised
            refreshComicSummaries(store)
            Toast.makeText(context, "已更新本格分镜与对白，请复核后再绘制", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.undoComic() {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("撤销操作") {
        val restored = withContext(Dispatchers.IO) { store.undoChapter(pid, current.id, current) }
        if (isCurrent() && restored != null) {
            activeComicChapter = restored
            refreshComicSummaries(store)
            Toast.makeText(context, "已撤销上一步修改", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.redoComic() {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("重做操作") {
        val restored = withContext(Dispatchers.IO) { store.redoChapter(pid, current.id, current) }
        if (isCurrent() && restored != null) {
            activeComicChapter = restored
            refreshComicSummaries(store)
            Toast.makeText(context, "已重做恢复", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.confirmPanelReplacement(expected: ComicChapter, panelId: String) {
    val store = comicBookStore ?: return
    if (expected.projectId != pid || activeComicChapter?.id != expected.id) return
    launchComicTask("确认替换图") {
        val updated = withContext(Dispatchers.IO) {
            store.confirmReplacement(expected, panelId)
        }
        if (isCurrent()) {
            activeComicChapter = updated
            refreshComicSummaries(store)
            Toast.makeText(context, "已确认底图，可仅补检此格，无需重绘", Toast.LENGTH_LONG).show()
        }
    }
}

internal fun AgentComicRuntime.restoreSnapshot(snapshotId: String) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("恢复快照") {
        val restored = withContext(Dispatchers.IO) { store.restoreSnapshot(pid, current.id, snapshotId, current) }
        if (isCurrent() && restored != null) {
            activeComicChapter = restored
            refreshComicSummaries(store)
            Toast.makeText(context, "已恢复至选中快照", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.splitPanel(panelId: String) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("拆格") {
        val updated = withContext(Dispatchers.IO) { store.splitPanel(pid, current.id, panelId, current) }
        val nonNull = checkNotNull(updated) { "分格已变化，请重新打开章节后再试" }
        if (isCurrent()) {
            activeComicChapter = nonNull
            refreshComicSummaries(store)
            Toast.makeText(context, "已拆分为相邻两格", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.mergeAdjacentPanels(firstPanelId: String, secondPanelId: String) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("合并分格") {
        val updated = withContext(Dispatchers.IO) { store.mergeAdjacentPanels(pid, current.id, firstPanelId, secondPanelId, current) }
        val nonNull = checkNotNull(updated) { "分格已变化，请重新打开章节后再试" }
        if (isCurrent()) {
            activeComicChapter = nonNull
            refreshComicSummaries(store)
            Toast.makeText(context, "已合并两格内容", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.fixFidelityIssue(issue: ComicFidelityIssue) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    val novelText = current.sourceNovelText.ifBlank {
        episodes.firstOrNull { it.projectId == pid && it.episodeNumber == (current.parentChapterNumber ?: current.chapterNumber) }
            ?.let(ComicBookPlanner::sourceText).orEmpty()
    }
    launchComicTask("修复对白") {
        val updated = withContext(Dispatchers.IO) {
            store.repairFidelityIssue(pid, current.id, issue, novelSourceText = novelText, expectedChapter = current)
        }
        if (isCurrent() && updated != null) {
            activeComicChapter = updated
            Toast.makeText(context, "已自动修复对白并更新覆盖率", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.recheckFidelity() {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    val novelText = current.sourceNovelText.ifBlank {
        episodes.firstOrNull { it.projectId == pid && it.episodeNumber == (current.parentChapterNumber ?: current.chapterNumber) }
            ?.let(ComicBookPlanner::sourceText).orEmpty()
    }
    launchComicTask("重算忠实度") {
        val updated = withContext(Dispatchers.IO) {
            store.recheckChapterFidelity(pid, current.id, novelText, expectedChapter = current)
        }
        if (isCurrent() && updated != null) {
            activeComicChapter = updated
            Toast.makeText(context, "对白与原著对比已更新", Toast.LENGTH_SHORT).show()
        }
    }
}

internal suspend fun AgentComicRuntime.loadComicBible(): ComicBibleState? {
    val store = comicBookStore ?: return null
    return withContext(Dispatchers.IO) {
        ComicBibleStore(store.rootFilesDir).loadOrSeedFromAssets(pid, characters, scenes)
    }
}

internal suspend fun AgentComicRuntime.saveComicBible(state: ComicBibleState): ComicBibleState {
    val store = checkNotNull(comicBookStore) { "漫画存储暂不可用" }
    check(state.projectId == pid) { "视觉设定与当前项目不匹配" }
    val saved = withContext(Dispatchers.IO) {
        ComicCallBudget(repository, pid, ::isCurrent).verify()
        ComicBibleStore(store.rootFilesDir).saveEditedBible(state)
    }
    if (!isCurrent()) throw CancellationException("漫画工程已切换")
    Toast.makeText(context, "已保存角色与场景视觉圣经", Toast.LENGTH_SHORT).show()
    return saved
}

internal fun AgentComicRuntime.pickAssetImage(callback: (String) -> Unit) {
    pendingAssetPickCallback = callback
    launchAssetPicker("image/*")
}

internal fun AgentComicRuntime.selectPanelCandidate(panelId: String, candidateId: String) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("选定候选") {
        val updated = withContext(Dispatchers.IO) {
            store.selectPanelCandidate(pid, current.id, panelId, candidateId, current)
        }
        if (isCurrent() && updated != null) {
            activeComicChapter = updated
            refreshComicSummaries(store)
            Toast.makeText(context, "已将该方案设为正式成图", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.updateChapterAspect(aspect: ComicPanelAspect, panelId: String?) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("切换画幅") {
        val updated = withContext(Dispatchers.IO) { store.updateChapterAspect(pid, current.id, aspect, panelId, current) }
        if (isCurrent() && updated != null) {
            activeComicChapter = updated
            Toast.makeText(context, "已切换画幅至 ${aspect.ratioLabel}", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.updatePageAdvancedLayout(
    pageIndex: Int,
    template: ComicPageLayoutTemplate,
    isDoubleSpread: Boolean,
    borderless: Boolean,
    bleedOut: Boolean,
    customPanelWeights: List<Float>,
    gutterScale: Float,
    marginScale: Float
) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("调整高级版式") {
        require(gutterScale.isFinite() && marginScale.isFinite() && customPanelWeights.all { it.isFinite() && it > 0f }) {
            "版式缩放或分格权重包含无效数值"
        }
        val updated = withContext(Dispatchers.IO) {
            store.updatePageAdvancedLayout(
                pid,
                current.id,
                pageIndex,
                template,
                isDoubleSpread,
                borderless,
                bleedOut,
                customPanelWeights,
                gutterScale,
                marginScale,
                current
            )
        }
        if (isCurrent() && updated != null) {
            activeComicChapter = updated
            Toast.makeText(context, "已更新第 ${pageIndex + 1} 页版式参数", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.placeChapterBubbles(expected: ComicChapter) {
    val store = comicBookStore ?: return
    if (expected.projectId != pid || expected.id != activeComicChapter?.id) return
    launchComicTask("整话气泡智能避让") {
        val plan = withContext(Dispatchers.Default) { ComicBubblePlacement.plan(expected) }
        val updated = withContext(Dispatchers.IO) { store.applyBubblePlacement(expected, plan) }
        if (isCurrent() && activeComicChapter?.id == expected.id) {
            activeComicChapter = updated
            refreshComicSummaries(store)
            val message = if (plan.isEmpty()) "未找到可排版的成图与气泡" else "已分析 ${plan.size} 格，请在整页校样中复核"
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.applyBubbleStyleToChapter(bubble: ComicSpeechBubble) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("同步气泡样式") {
        val updated = withContext(Dispatchers.IO) {
            store.applyBubbleStyleToChapter(
                projectId = pid,
                chapterId = current.id,
                fontScale = bubble.fontScale,
                verticalTextOverride = bubble.verticalTextOverride,
                onlySameType = bubble.type,
                expectedChapter = current,
                caption = bubble.caption,
                updateCaption = bubble.caption != null,
                captionStyle = bubble.captionStyle,
                sfxStyle = bubble.sfxStyle,
                placementZone = bubble.placementZone
            )
        }
        if (isCurrent() && updated != null) {
            activeComicChapter = updated
            Toast.makeText(context, "已同步字号、排版方向和描边文字样式到全话同类气泡", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.updateContinuity(expected: ComicChapter, notes: String) {
    val store = comicBookStore ?: return
    if (expected.projectId != pid || expected.id != activeComicChapter?.id) return
    launchComicTask("更新承接设定") {
        val updated = withContext(Dispatchers.IO) { store.updateContinuity(expected, notes) }
        if (isCurrent() && activeComicChapter?.id == expected.id) {
            activeComicChapter = updated
            refreshComicSummaries(store)
            Toast.makeText(context, "已保存章末承接设定", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.updateContinuityAndSnapshot(
    expected: ComicChapter,
    notes: String,
    snapshot: ComicChapterEndSnapshot?,
    snapshotChanged: Boolean
) {
    val store = comicBookStore ?: return
    if (expected.projectId != pid || expected.id != activeComicChapter?.id) return
    launchComicTask("更新承接与话末快照") {
        val updated = withContext(Dispatchers.IO) {
            val afterNotes = if (notes.trim() != expected.continuityNotes) {
                store.updateContinuity(expected, notes)
            } else {
                expected
            }
            if (snapshotChanged) {
                store.updateEndSnapshot(
                    expected = afterNotes,
                    snapshot = snapshot,
                    manuallyEdited = snapshot != null
                )
            } else {
                afterNotes
            }
        }
        if (isCurrent() && activeComicChapter?.id == expected.id) {
            activeComicChapter = updated
            refreshComicSummaries(store)
            Toast.makeText(
                context,
                when {
                    snapshotChanged && snapshot == null -> "已清空话末快照，后续生成将重新自动提取"
                    snapshotChanged -> "已保存承接设定与话末状态快照"
                    else -> "已保存章末承接设定"
                },
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

internal fun AgentComicRuntime.cleanupOldPanelRevisions(chapterId: String, keepLatestCount: Int = 2) {
    val store = comicBookStore ?: return
    launchComicTask("清理旧修订图") {
        val protectedPaths = repository.comicDeletionProtectedPaths()
        val deletedCount = withContext(Dispatchers.IO) {
            store.cleanupOldPanelRevisions(pid, chapterId, keepLatestCount, protectedPaths)
        }
        if (isCurrent()) {
            if (deletedCount > 0) {
                if (activeComicChapter?.id == chapterId) {
                    activeComicChapter = withContext(Dispatchers.IO) { store.loadChapter(pid, chapterId) }
                }
                refreshComicSummaries(store)
                Toast.makeText(context, "已清理 $deletedCount 份旧修订图", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "暂无可清理的旧修订图", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
