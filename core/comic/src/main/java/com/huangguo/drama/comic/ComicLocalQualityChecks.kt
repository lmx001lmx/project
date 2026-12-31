package com.huangguo.drama.comic

internal fun List<String>.hasAspectFailure(): Boolean = any { it.startsWith("成图纵横比偏差过大") }

internal fun ComicPanelQualityReport.withLocalChecks(
    warnings: List<String>,
    threshold: Int,
    prefix: String
): ComicPanelQualityReport {
    if (warnings.isEmpty()) return copy(summary = prefix + summary)
    val distorted = warnings.hasAspectFailure()
    val penalty = if (distorted) warnings.size * 15 + 15 else warnings.size * 8
    val adjusted = (score - penalty).coerceAtLeast(0)
    val accepted = passed && !distorted && adjusted >= threshold
    val details = warnings.joinToString("；")
    val outcome = if (accepted) "通过" else "未通过"
    return copy(
        passed = accepted,
        score = adjusted,
        status = if (accepted) ComicQualityStatus.VISION_PASSED else ComicQualityStatus.VISION_FAILED,
        summary = "$prefix 综合质检$outcome（$adjusted 分）· $details".trimStart(),
        issues = (issues + warnings).distinct(),
        suggestedPromptFix = if (passed && !accepted) "修正画幅、构图与色调：$details" else suggestedPromptFix,
        recommendedRepairAction = if (distorted || (passed && !accepted)) ComicRepairAction.STANDARD_REDRAW
            else recommendedRepairAction
    )
}
