package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.StoryboardShot

enum class PromptRiskSeverity {
    HIGH,
    MEDIUM,
    LOW
}

enum class PromptRiskCategory(val label: String) {
    EXPLICIT_SEXUAL("露骨色情/裸露词"),
    SEVERE_VIOLENCE("重度暴力/血腥"),
    SUGGESTIVE_RISK("高张力擦边词"),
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

    private data class LintRule(
        val category: PromptRiskCategory,
        val severity: PromptRiskSeverity,
        val regex: Regex,
        val replacement: String,
        val reason: String
    )

    private val CONTENT_RULES = listOf(
        LintRule(
            category = PromptRiskCategory.EXPLICIT_SEXUAL,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("捆绑|强暴|强奸|侵犯|迷药|催情|凌辱|舔舐下身|强制占有"),
            replacement = "压迫对峙的借位构图与阴影特写",
            reason = "含非自愿/强刺激敏感词，极易触发云端生图拒画，建议改写为戏剧张力对峙与光影构图"
        ),
        LintRule(
            category = PromptRiskCategory.EXPLICIT_SEXUAL,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("全裸|赤裸|赤身裸体|光着身子|一丝不挂|裸体|露点|脱光|脱得精光"),
            replacement = "肩颈微露、前景衣褶与柔光遮掩",
            reason = "含直白裸露词，易被云端模型拦截，建议改用肩颈微露、织物遮掩或逆光剪影表达"
        ),
        LintRule(
            category = PromptRiskCategory.EXPLICIT_SEXUAL,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("胸部暴露|胸口暴露|乳房|乳头|乳晕|乳沟|私处|隐私部位|性器|肉棒|阴部|阴茎|阴道|花穴|密处|露臀|臀部裸露|下体"),
            replacement = "精致锁骨、微敞领口与前景织物遮挡",
            reason = "含直白敏感部位词，易触发风控拦截，建议改用锁骨线条、局部裁切或前景遮挡借位"
        ),
        LintRule(
            category = PromptRiskCategory.EXPLICIT_SEXUAL,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("性交|做爱|交合|抽插|精液|爱液|淫水|口交|深喉|指交|高潮迭起|淫荡|骚货"),
            replacement = "暗室逆光下紧拥交叠的剪影与微红呼吸",
            reason = "含直白露骨行为词，易触发云端审核拒画，建议改写为逆光剪影、水雾或情绪特写"
        ),
        LintRule(
            category = PromptRiskCategory.EXPLICIT_SEXUAL,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("""(?<![A-Za-z])(?:non-consensual|sexual\s+assault|fetish\s+restraint|coerced\s+intimacy|bondage|rape)(?![A-Za-z])""", RegexOption.IGNORE_CASE),
            replacement = "dramatic tense webtoon confrontation in moody shadow",
            reason = "Contains high-risk non-consensual/restraint term likely blocked by cloud image moderation"
        ),
        LintRule(
            category = PromptRiskCategory.EXPLICIT_SEXUAL,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("""(?<![A-Za-z])(?:fully\s+nude|completely\s+naked|explicit\s+nudity|erotic\s+nudity|nude|naked|topless|bottomless|nsfw)(?![A-Za-z])""", RegexOption.IGNORE_CASE),
            replacement = "tastefully draped fabric and partial off-screen framing with soft rim light",
            reason = "Contains explicit nudity token likely blocked by cloud image moderation; use draped framing or silhouette"
        ),
        LintRule(
            category = PromptRiskCategory.EXPLICIT_SEXUAL,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("""(?<![A-Za-z])(?:bare\s+breasts?|breasts?|cleavage|nipples?|areolae?|genitals?|genitalia|penis|vagina|pussy|dick|cock|bare\s+butt(?:ocks)?)(?![A-Za-z])""", RegexOption.IGNORE_CASE),
            replacement = "upper torso silhouette framed with draped fabric and shallow depth of field",
            reason = "Contains explicit anatomical term likely blocked by cloud image moderation; switch to silhouette or collarbone crop"
        ),
        LintRule(
            category = PromptRiskCategory.EXPLICIT_SEXUAL,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("""(?<![A-Za-z])(?:explicit\s+sex|sex\s+scene|oral\s+sex|intercourse|penetration|orgasm|climaxing|blowjob|fingering|semen|cum)(?![A-Za-z])""", RegexOption.IGNORE_CASE),
            replacement = "implied intimate framing with overlapping shoulders and warm backlight",
            reason = "Contains explicit sexual act term likely blocked by cloud image moderation; switch to implied romantic framing"
        ),
        LintRule(
            category = PromptRiskCategory.SEVERE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("斩首|断肢|分尸|开膛|爆头|喷血|血泊|捅刺|尸体|虐杀|割腕|自残"),
            replacement = "冷峻对峙与戏剧性暗影剪影",
            reason = "含重度血腥/暴力词，易触发云端安全拦截，建议改用暗影剪影或动作起势隐喻构图"
        ),
        LintRule(
            category = PromptRiskCategory.SEVERE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            regex = Regex("""(?<![A-Za-z])(?:decapitat(?:e|ed|ion)|dismember(?:ed|ment)|severed\s+limbs?|blood\s+pool|gore|corpse|self[- ]?harm)(?![A-Za-z])""", RegexOption.IGNORE_CASE),
            replacement = "dramatic tense confrontation in deep shadow",
            reason = "Contains severe violence/gore term likely blocked by cloud image moderation; use shadow silhouette instead"
        ),
        LintRule(
            category = PromptRiskCategory.SUGGESTIVE_RISK,
            severity = PromptRiskSeverity.MEDIUM,
            regex = Regex("透视装|情趣内衣|蕾丝内衣|透视内衣|半透明内衣|丁字裤|掀裙|撩起裙摆|裙底"),
            replacement = "轻薄丝绸居家服与柔焦垂坠褶皱",
            reason = "含高张力擦边服饰/动作词，部分云端模型可能误拦，建议改用丝绸居家服或局部光影描写"
        ),
        LintRule(
            category = PromptRiskCategory.SUGGESTIVE_RISK,
            severity = PromptRiskSeverity.MEDIUM,
            regex = Regex("酥胸|双峰|肉体纠缠|床戏|欢好|褪尽衣物?|褪尽|衣衫尽褪|吮吸|摩挲|娇喘连连|娇喘|喘息|呻吟浪叫|呻吟|骑乘|跨坐在身上"),
            replacement = "微红双颊、轻启唇瓣与含蓄光影氛围",
            reason = "含高张力暧昧擦边词，易触发较严格云端风控，建议转译为微表情、眼神与柔光氛围"
        ),
        LintRule(
            category = PromptRiskCategory.SUGGESTIVE_RISK,
            severity = PromptRiskSeverity.MEDIUM,
            regex = Regex("""(?<![A-Za-z])(?:see[- ]?through\s+underwear|sheer\s+underwear|lingerie|panties|thong|upskirt|straddling|moaning|groaning|panting\s+heavily|erotic|lewd|lustful)(?![A-Za-z])""", RegexOption.IGNORE_CASE),
            replacement = "implied romantic framing with warm rim light and soft focus",
            reason = "Contains suggestive term that may trigger stricter cloud filters; use romantic lighting and partial crop"
        )
    )

    fun lintPrompt(
        prompt: String,
        shotId: String = "",
        shotIndex: Int = 0,
        maxPromptLength: Int = 800
    ): ShotPromptLintReport {
        val effectiveMaxLength = maxPromptLength.coerceAtLeast(1)
        val hits = mutableListOf<PromptRiskHit>()
        var replaced = prompt
        for (rule in CONTENT_RULES) {
            val matchedTerms = rule.regex.findAll(replaced)
                .map { it.value }
                .distinctBy { it.lowercase() }
                .toList()
            if (matchedTerms.isNotEmpty()) {
                for (term in matchedTerms) {
                    hits += PromptRiskHit(
                        category = rule.category,
                        severity = rule.severity,
                        matchedTerm = term,
                        suggestedReplacement = rule.replacement,
                        reason = rule.reason
                    )
                }
                replaced = rule.regex.replace(replaced, rule.replacement)
            }
        }
        if (replaced.length > effectiveMaxLength) {
            hits += PromptRiskHit(
                category = PromptRiskCategory.LENGTH_OVERFLOW,
                severity = PromptRiskSeverity.MEDIUM,
                matchedTerm = "长度 ${replaced.length}/$effectiveMaxLength",
                suggestedReplacement = "可手动缩短至 $effectiveMaxLength 字符以内",
                reason = "提示词超过建议长度（${effectiveMaxLength}字符），可检查尾部描述并按需缩短"
            )
        }

        return ShotPromptLintReport(
            shotId = shotId,
            shotIndex = shotIndex,
            originalPrompt = prompt,
            hits = hits,
            sanitizedPrompt = truncateSafely(replaced, effectiveMaxLength),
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
        val riskyShotCount = reports.count { !it.isSafe }
        val highRiskCount = reports.count { report ->
            report.hits.any { it.severity == PromptRiskSeverity.HIGH }
        }
        val mediumRiskCount = reports.count { report ->
            report.hits.none { it.severity == PromptRiskSeverity.HIGH } &&
                report.hits.any { it.severity == PromptRiskSeverity.MEDIUM }
        }
        val overflowShotCount = reports.count { report ->
            report.hits.any { it.category == PromptRiskCategory.LENGTH_OVERFLOW }
        }
        val summaryText = when {
            totalShots == 0 -> "暂无分镜提示词需要检查。"
            riskyShotCount == 0 -> "共检测 $totalShots 个镜头，未发现内容风险或超长提示词。"
            else -> buildString {
                append("共检测 $totalShots 个镜头，发现 $riskyShotCount 个风险镜头（高风险 $highRiskCount 个，中风险 $mediumRiskCount 个")
                if (overflowShotCount > 0) {
                    append("，含 $overflowShotCount 个超长提示词")
                }
                append("），建议一键转译/缩短或手动调整。")
            }
        }

        return EpisodePromptLintSummary(
            totalShots = totalShots,
            riskyShotCount = riskyShotCount,
            highRiskCount = highRiskCount,
            mediumRiskCount = mediumRiskCount,
            reports = reports,
            summaryText = summaryText
        )
    }

    private val HARD_LOCK_REGEX = Regex(
        """wardrobe state|着装状态|no text|无文字|no watermark|无水印|spatial identity lock|第\s*\d+\s*张图用于""",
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
