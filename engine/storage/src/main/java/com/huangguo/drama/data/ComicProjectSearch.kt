package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.domain.ComicSearchPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun DramaRepository.loadComicSearchPanels(projectId: String) = withContext(Dispatchers.IO) {
    comicBookStore.archiveChapters(projectId).sortedBy { it.chapterNumber }.flatMap { chapter ->
        chapter.panels.mapIndexed { index, panel ->
            val failed = panel.status == ComicPanelStatus.FAILED || panel.qualityStatus == ComicQualityStatus.VISION_FAILED
            val pending = !failed && panel.status != ComicPanelStatus.RENDERING &&
                (panel.status == ComicPanelStatus.PENDING || panel.isPlaceholder || panel.imagePath.isBlank() || panel.needsRedraw)
            ComicSearchPanel(
                chapterId = chapter.id, chapterNumber = chapter.chapterNumber, chapterTitle = chapter.title,
                panelId = panel.id, panelNumber = index + 1,
                dialogue = panel.bubbles.joinToString(" · ") { bubble ->
                    if (bubble.speaker.isBlank()) bubble.text else "${bubble.speaker}：${bubble.text}"
                },
                visualPrompt = panel.visualPrompt,
                charactersAndScene = (panel.characterNames + panel.bubbles.map { it.speaker } + panel.sceneName)
                    .filter { it.isNotBlank() }.distinct().joinToString(" "),
                pending = pending, failed = failed,
                statusLabel = when {
                    failed -> "生成失败"
                    pending -> "待生成"
                    panel.status == ComicPanelStatus.RENDERING -> "生成中"
                    else -> "已生成"
                },
                cameraAngle = panel.cameraAngle,
                failureReason = panel.failureReason.ifBlank { panel.errorMessage }
            )
        }
    }
}
