package com.huangguo.drama.ui.comic

import com.huangguo.drama.comic.ComicQualityGate

enum class ComicChatResultStage {
    InProgress,
    NeedsReview,
    Ready
}

data class ComicChatResultPresentation(
    val stage: ComicChatResultStage,
    val statusLabel: String,
    val progressLabel: String,
    val nextStepLabel: String,
    val qualityNote: String,
    val primaryActionLabel: String,
    val primaryEnabled: Boolean,
    val showPrimaryAction: Boolean
)

/**
 * 仅依据 [ComicChatCardModel] 已有字段推导「当前进度 + 下一步」，不推断未上报的成功状态。
 */
fun buildComicChatResultPresentation(model: ComicChatCardModel): ComicChatResultPresentation {
    if (model.isOmnibus) {
        return buildOmnibusPresentation(model)
    }

    val canOpenReader = model.chapterId.isNotBlank()
    val panelCount = model.panelCount.coerceAtLeast(0)
    val readyRaw = model.readyPanelCount.coerceAtLeast(0)
    val readyShown = if (panelCount > 0) readyRaw.coerceAtMost(panelCount) else readyRaw
    val progressLabel = when {
        panelCount > 0 -> "已出图 $readyShown/$panelCount 格"
        readyShown > 0 -> "已出图 $readyShown 格"
        else -> "分镜进度待确认"
    }

    val pendingReview = model.pendingReviewCount.coerceAtLeast(0)
    val failed = model.failedPanelCount.coerceAtLeast(0)
    val visionErrors = model.visionErrorCount.coerceAtLeast(0)
    val unchecked = model.uncheckedCount.coerceAtLeast(0)
    val localOnly = model.localOnlyCount.coerceAtLeast(0)
    val score = model.qualityScore
    val belowThreshold = score != null && score < ComicQualityGate.DEFAULT_PASS_THRESHOLD
    val qualityFailed = model.qualityPassed == false || belowThreshold
    val panelsComplete = panelCount > 0 && readyRaw >= panelCount
    val hasQualityFollowUp = failed > 0 || pendingReview > 0 || visionErrors > 0 ||
        unchecked > 0 || localOnly > 0 || qualityFailed
    val qualityConfirmedPass = model.qualityPassed == true && !qualityFailed &&
        failed == 0 && pendingReview == 0 && visionErrors == 0 &&
        unchecked == 0 && localOnly == 0

    val issueParts = buildList {
        if (failed > 0) add("待修 $failed 格")
        if (pendingReview > 0) add("已留底图，待补检 $pendingReview 格")
        if (visionErrors > 0) add("待视觉复核 $visionErrors 格")
        if (unchecked > 0) add("未完成质检 $unchecked 格")
        if (localOnly > 0) add("仅本地检查 $localOnly 格")
    }
    val failedScoreNote = if (qualityFailed) {
        if (score != null) "质检未通过（$score 分）" else "质检未通过"
    } else {
        ""
    }
    val qualityNote = when {
        issueParts.isNotEmpty() && failedScoreNote.isNotBlank() ->
            issueParts.joinToString(" · ") + " · " + failedScoreNote
        issueParts.isNotEmpty() -> issueParts.joinToString(" · ")
        failedScoreNote.isNotBlank() -> failedScoreNote
        panelsComplete && qualityConfirmedPass && score != null && model.retainedVisualCount > 0 ->
            "沿用视觉评分 $score 分"
        panelsComplete && qualityConfirmedPass && score != null -> "质检通过 · $score 分"
        panelsComplete && qualityConfirmedPass -> "质检通过"
        panelsComplete && score != null -> "质检 $score 分"
        else -> ""
    }

    if (model.pendingCandidateCount > 0) {
        val count = model.pendingCandidateCount
        return ComicChatResultPresentation(
            stage = ComicChatResultStage.NeedsReview,
            statusLabel = "待选图",
            progressLabel = progressLabel,
            nextStepLabel = if (canOpenReader) {
                "下一步：打开阅读器选定候选图（$count 格待选择）"
            } else {
                "缺少章节标识，暂无法打开阅读器"
            },
            qualityNote = qualityNote,
            primaryActionLabel = "去阅读器选定候选图",
            primaryEnabled = canOpenReader,
            showPrimaryAction = true
        )
    }

    val missing = (panelCount - readyShown).coerceAtLeast(0)
    if (!panelsComplete && (pendingReview == 0 || pendingReview < missing)) {
        val statusLabel = when {
            panelCount <= 0 && readyRaw > 0 -> "进度待确认"
            panelCount <= 0 -> "分镜待确认"
            readyRaw <= 0 -> "待继续出图"
            else -> "出图中"
        }
        val primaryLabel = if (missing > 0) {
            "去阅读器继续完成 $missing 格"
        } else {
            "去阅读器检查分镜并继续出图"
        }
        val nextStepLabel = when {
            !canOpenReader -> "缺少章节标识，暂无法打开阅读器"
            pendingReview > 0 -> "下一步：打开阅读器继续完成分镜（还差 $missing 格，其中 $pendingReview 格只需补检）"
            missing > 0 -> "下一步：打开阅读器检查分镜并继续出图（还差 $missing 格）"
            else -> "下一步：打开阅读器检查分镜并继续出图"
        }
        return ComicChatResultPresentation(
            stage = ComicChatResultStage.InProgress,
            statusLabel = statusLabel,
            progressLabel = progressLabel,
            nextStepLabel = nextStepLabel,
            qualityNote = qualityNote,
            primaryActionLabel = primaryLabel,
            primaryEnabled = canOpenReader,
            showPrimaryAction = true
        )
    }

    if (hasQualityFollowUp) {
        val statusLabel = when {
            pendingReview > 0 -> "待补检"
            failed > 0 -> "待修复"
            visionErrors > 0 -> "待视觉复核"
            unchecked > 0 -> "待质检"
            localOnly > 0 -> "待复核"
            else -> "质检待处理"
        }
        val actionAndNext = when {
            pendingReview > 0 -> "去阅读器补检 $pendingReview 格" to
                "下一步：打开阅读器补检已保留底图（待补检 $pendingReview 格），无需重绘"
            failed > 0 -> "去阅读器修复 $failed 格" to
                "下一步：打开阅读器修复未通过分镜（$failed 格）"
            visionErrors > 0 -> "去阅读器复核 $visionErrors 格" to
                "下一步：打开阅读器完成视觉复核（$visionErrors 格）"
            unchecked > 0 -> "去阅读器质检 $unchecked 格" to
                "下一步：打开阅读器完成剩余分镜质检（$unchecked 格）"
            localOnly > 0 -> "去阅读器复核 $localOnly 格" to
                "下一步：打开阅读器复核仅本地检查的分镜（$localOnly 格）"
            else -> "去阅读器处理质检" to
                "下一步：打开阅读器查看质检结果并继续处理"
        }
        return ComicChatResultPresentation(
            stage = ComicChatResultStage.NeedsReview,
            statusLabel = statusLabel,
            progressLabel = progressLabel,
            nextStepLabel = if (canOpenReader) actionAndNext.second else "缺少章节标识，暂无法打开阅读器",
            qualityNote = qualityNote,
            primaryActionLabel = actionAndNext.first,
            primaryEnabled = canOpenReader,
            showPrimaryAction = true
        )
    }

    return ComicChatResultPresentation(
        stage = ComicChatResultStage.Ready,
        statusLabel = "全部就绪",
        progressLabel = progressLabel,
        nextStepLabel = if (canOpenReader) "下一步：阅读漫画" else "缺少章节标识，暂无法打开阅读器",
        qualityNote = qualityNote,
        primaryActionLabel = "阅读漫画",
        primaryEnabled = canOpenReader,
        showPrimaryAction = true
    )
}

private fun buildOmnibusPresentation(model: ComicChatCardModel): ComicChatResultPresentation {
    val hasExportFile = model.exportedPdfPath.isNotBlank() || model.exportedCbzPath.isNotBlank()
    val hasShareable = model.shareablePaths.isNotEmpty()
    val statusLabel = when {
        hasExportFile -> "合集已导出"
        hasShareable -> "合集可分享"
        else -> "全集结果"
    }
    val progressLabel = buildList {
        if (model.omnibusChapterIds.isNotEmpty()) add("${model.omnibusChapterIds.size} 话")
        if (model.pageCount > 0) add("${model.pageCount} 页")
    }.joinToString(" · ").ifBlank { "全集合集" }
    val nextStepLabel = when {
        hasShareable -> "下一步：展开「导出与分享」，保存或发送合集"
        hasExportFile -> "下一步：按需保存已导出的合集文件"
        else -> "暂无可分享的合集文件"
    }
    return ComicChatResultPresentation(
        stage = if (hasExportFile || hasShareable) {
            ComicChatResultStage.Ready
        } else {
            ComicChatResultStage.InProgress
        },
        statusLabel = statusLabel,
        progressLabel = progressLabel,
        nextStepLabel = nextStepLabel,
        qualityNote = "",
        primaryActionLabel = "",
        primaryEnabled = false,
        showPrimaryAction = false
    )
}

fun buildComicChatResultExportSummary(model: ComicChatCardModel): String {
    val parts = buildList {
        if (model.exportedPdfPath.isNotBlank()) add("PDF 已生成")
        if (model.exportedCbzPath.isNotBlank()) add("CBZ 已生成")
    }
    if (parts.isNotEmpty()) return parts.joinToString(" · ")
    if (model.shareablePaths.isNotEmpty()) return "含 ${model.shareablePaths.size} 个可分享文件"
    return ""
}
