package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.StoryboardShot

enum class PromptRiskSeverity {
    HIGH,
    MEDIUM,
    LOW
}

enum class PromptRiskCategory(val label: String) {
    LENGTH_OVERFLOW("提示词超长")
}

data class PromptRiskHit(
    val category: PromptRiskCategory,
    val severity: PromptRiskSeverity,
    val matchedTerm: String,
    val suggestedReplacement: String,
    val reason: String
)

data class ShotPromptLintReport(
    val shotId: String,
    val shotIndex: Int,
    val originalPrompt: String,
    val hits: List<PromptRiskHit>,
    val sanitizedPrompt: String,
    val isSafe: Boolean
)

data class EpisodePromptLintSummary(
    val totalShots: Int,
    val riskyShotCount: Int,
    val highRiskCount: Int,
    val mediumRiskCount: Int,
    val reports: List<ShotPromptLintReport>,
    val summaryText: String
)

object PromptSafetyLintChecker {

    fun lintPrompt(
        prompt: String,
        shotId: String = "",
        shotIndex: Int = 0,
        maxPromptLength: Int = 800
    ): ShotPromptLintReport {
        val effectiveMaxLength = maxPromptLength.coerceAtLeast(1)
        val hasLengthOverflow = prompt.length > effectiveMaxLength
        val hits = if (hasLengthOverflow) {
            listOf(
                PromptRiskHit(
                    category = PromptRiskCategory.LENGTH_OVERFLOW,
                    severity = PromptRiskSeverity.MEDIUM,
                    matchedTerm = "长度 ${prompt.length}/$effectiveMaxLength",
                    suggestedReplacement = "可手动缩短至 $effectiveMaxLength 字符以内",
                    reason = "提示词超过建议长度（${effectiveMaxLength}字符），可检查尾部描述并按需缩短"
                )
            )
        } else {
            emptyList()
        }

        return ShotPromptLintReport(
            shotId = shotId,
            shotIndex = shotIndex,
            originalPrompt = prompt,
            hits = hits,
            sanitizedPrompt = truncateSafely(prompt, effectiveMaxLength),
            isSafe = hits.isEmpty()
        )
    }

    fun sanitizePrompt(
        prompt: String,
        maxPromptLength: Int = 800
    ): String {
        return lintPrompt(
            prompt = prompt,
            maxPromptLength = maxPromptLength
        ).sanitizedPrompt
    }

    fun lintEpisodeShots(
        shots: List<StoryboardShot>,
        maxPromptLength: Int = 800
    ): EpisodePromptLintSummary {
        val reports = shots.map { shot ->
            lintPrompt(shot.visualPrompt, shot.id, shot.shotIndex, maxPromptLength)
        }
        val totalShots = shots.size
        val overlongShotCount = reports.count { !it.isSafe }
        val summaryText = when {
            totalShots == 0 -> "暂无分镜提示词需要检查长度。"
            overlongShotCount == 0 -> "共检测 $totalShots 个镜头，提示词均未超过建议长度。"
            else -> "共检测 $totalShots 个镜头，发现 $overlongShotCount 个超长提示词，可按需手动缩短。"
        }

        return EpisodePromptLintSummary(
            totalShots = totalShots,
            riskyShotCount = overlongShotCount,
            highRiskCount = 0,
            mediumRiskCount = overlongShotCount,
            reports = reports,
            summaryText = summaryText
        )
    }

    private val HARD_LOCK_REGEX = Regex(
        """wardrobe state|严禁画回|no text|无文字|no watermark|无水印|spatial identity lock|第\s*\d+\s*张图用于""",
        RegexOption.IGNORE_CASE
    )

    private fun truncateSafely(text: String, maxPromptLength: Int): String {
        if (text.length <= maxPromptLength) return text
        val segments = text.split(Regex("""(?<=[。；;])\s*|\n+|\s*\.\s+(?=[A-Za-z\u4e00-\u9fa5【])"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val hardLocks = segments.drop(1).filter { HARD_LOCK_REGEX.containsMatchIn(it) }
        if (hardLocks.isNotEmpty()) {
            val maxLockBudget = (maxPromptLength * 2 / 3).coerceAtLeast(32)
            val keptLocks = mutableListOf<String>()
            var lockLen = 0
            for (lk in hardLocks) {
                val addLen = lk.length + if (keptLocks.isEmpty()) 0 else 2
                if (lockLen + addLen <= maxLockBudget) {
                    keptLocks += lk
                    lockLen += addLen
                }
            }
            if (keptLocks.isNotEmpty()) {
                val lockSuffix = keptLocks.joinToString(". ")
                val leadBudget = (maxPromptLength - lockSuffix.length - 2).coerceAtLeast(maxPromptLength / 3)
                if (leadBudget > 20 && lockSuffix.length < maxPromptLength) {
                    val lead = truncateRawBoundary(segments.first(), leadBudget)
                    return "$lead. $lockSuffix"
                }
            }
        }
        return truncateRawBoundary(text, maxPromptLength)
    }

    private fun truncateRawBoundary(text: String, maxPromptLength: Int): String {
        if (text.length <= maxPromptLength) return text
        var endIndex = maxPromptLength
        if (text[endIndex - 1].isHighSurrogate() && text[endIndex].isLowSurrogate()) {
            endIndex--
        }
        val candidate = text.substring(0, endIndex)
        val minBoundary = (endIndex.toLong() * 2 / 3).toInt()
        val delimiters = charArrayOf('。', '！', '？', '；', '，', '、', '.', '!', '?', ';', ',', ' ')
        var cutIndex = -1
        for (i in candidate.length - 1 downTo minBoundary) {
            if (candidate[i] in delimiters) {
                cutIndex = if (candidate[i] == ' ' || candidate[i] == ',' || candidate[i] == '，' || candidate[i] == '、') {
                    i
                } else {
                    i + 1
                }
                break
            }
        }
        val trimmed = if (cutIndex > 0) candidate.substring(0, cutIndex) else candidate
        return trimmed.trimEnd()
    }
}
