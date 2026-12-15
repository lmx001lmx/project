package com.huangguo.drama.comic

/**
 * Honest candidate quality label derived from the persisted status/score.
 * Never implies an AI/vision score when only local checks or no checks were performed.
 */
fun comicCandidateQualityLabel(status: ComicQualityStatus, score: Int): String = when (status) {
    ComicQualityStatus.VISION_PASSED -> if (score >= ComicQualityGate.DEFAULT_PASS_THRESHOLD)
        "来源：视觉模型 · 通过 · $score 分" else "来源：视觉模型 · 待复核 · $score 分"
    ComicQualityStatus.VISION_FAILED -> "来源：视觉模型 · 未通过 · $score 分"
    ComicQualityStatus.LOCAL_ONLY -> "来源：本地基础检查 · $score 分（未启用视觉模型）"
    ComicQualityStatus.VISION_ERROR -> "来源：视觉模型 · 质检异常 · 未评分"
    ComicQualityStatus.NOT_CHECKED -> "未评分 · 未启用视觉质量检查"
}
