package com.huangguo.drama.comic

import java.util.Locale

/** 诊断只用于选择约束，不把模型回复或给编辑的操作说明复制到绘图请求。 */
object ComicRepair {
    private enum class Rule(val keywords: Regex, val positive: String, val negative: String) {
        TEXT(Regex("文字|乱码|字幕|气泡|水印|签名|标语|logo|text|watermark|caption|bubble|gibberish"),
            "纯净画面，招牌与留白区域保持空白", "gibberish, lettering, logos, signatures, speech bubbles, watermark"),
        IDENTITY(Regex("服饰|衣着|服装|发色|发型|撞脸|五官|外貌|串脸|换脸|人物漂移|角色漂移|outfit|costume|clothing|identity|face|hair"),
            "面部标记、发型、服饰款式和主色与各自角色设定一致", "face swap, inconsistent clothing, merged identities"),
        ARMS(Regex("手臂|胳膊|多手|多了?一只手|\\barms?\\b"),
            "肩、肘、腕自然相连，左右手臂各自归属清晰", "extra arms, duplicate hands, disconnected limbs"),
        HANDS(Regex("手指|多指|手部|手掌|finger|hand"),
            "手指与手掌自然连接，关节与握姿准确", "extra fingers, fused fingers, malformed hands"),
        BODY(Regex("肢体|畸变|扭曲|解剖|比例|腿|穿模|粘连|limb|anatomy|deform|malformed|clipping|fused"),
            "人体比例自然，四肢关节连续，遮挡关系清晰", "extra limbs, distorted anatomy"),
        SCENE(Regex("背景|场景|环境|布景|background|scenery"),
            "背景保留原场景的地标、空间层次和光源方向", "missing background, inconsistent scenery"),
        STYLE(Regex("画风|风格|上色|网点|色彩|style|shading|color"),
            "线条粗细、色板与阴影笔触统一延续本话画风", "inconsistent art style")
    }

    fun prompt(panel: ComicPanel, report: ComicPanelQualityReport): String {
        val diagnosis = (report.issues + report.summary).joinToString(" ").lowercase(Locale.ROOT)
        val names = panel.characterNames.filter { it.isNotBlank() && it.lowercase(Locale.ROOT) in diagnosis }.distinct()
        val parts = mutableListOf(panel.visualPrompt.substringBefore(". Quality fix: ").trim())
        for (rule in Rule.entries) {
            if (!rule.keywords.containsMatchIn(diagnosis) || rule.positive in parts.first()) continue
            val subject = when (rule) {
                Rule.IDENTITY, Rule.ARMS, Rule.HANDS, Rule.BODY -> names.joinToString("、")
                Rule.SCENE -> panel.sceneName
                else -> ""
            }
            parts += subject.takeIf { it.isNotBlank() }?.let { "$it：${rule.positive}" } ?: rule.positive
        }
        if (parts.size == 1 && Rule.entries.none { it.positive in parts.first() }) {
            parts += "主体轮廓清晰，动作、视线和前后景层次明确"
        }
        return parts.filter(String::isNotBlank).distinct().joinToString("。")
    }

    private val GLOBAL_FAILURE_KEYWORDS = Regex(
        "图片路径为空|图片文件不存在|无法解码|占位图|大面积死黑|过曝泛白|亮度跳变|反差跳变"
    )

    /** 仅当失败属于 1~3 项局部穿帮（文字/服化道/手部/肢体/背景细节）时路由至局部重绘，保留构图与 180° 轴线。 */
    fun isLocalizedDefect(report: ComicPanelQualityReport): Boolean {
        if (report.passed || report.status == ComicQualityStatus.VISION_ERROR || report.status == ComicQualityStatus.NOT_CHECKED) {
            return false
        }
        if (report.recommendedRepairAction == ComicRepairAction.REDRAW_HEAD_ONLY_REF) {
            return false
        }
        if (report.issues.size > 3) return false
        val diagnosis = (report.issues + report.summary).joinToString(" ").lowercase(Locale.ROOT)
        if (diagnosis.isBlank() || GLOBAL_FAILURE_KEYWORDS.containsMatchIn(diagnosis)) return false
        if (Rule.STYLE.keywords.containsMatchIn(diagnosis)) return false
        return Rule.TEXT.keywords.containsMatchIn(diagnosis) ||
            Rule.IDENTITY.keywords.containsMatchIn(diagnosis) ||
            Rule.ARMS.keywords.containsMatchIn(diagnosis) ||
            Rule.HANDS.keywords.containsMatchIn(diagnosis) ||
            Rule.BODY.keywords.containsMatchIn(diagnosis) ||
            Rule.SCENE.keywords.containsMatchIn(diagnosis)
    }

    /** 生成用于 `ComicRegionEditElement` 的局部修补指令，明确要求保持构图、表情与 180° 轴线。 */
    fun localizedRegionEditInstruction(panel: ComicPanel, report: ComicPanelQualityReport): String {
        val base = prompt(panel, report)
        val targeted = when (report.recommendedRepairAction) {
            ComicRepairAction.INPAINT_HANDS_OR_BODY -> "重点修正手部指节与双人肢体穿模遮挡层次"
            ComicRepairAction.REDRAW_STRICT_NO_TEXT -> "彻底移除底图中误绘的对白/乱码文字并还原干净背景"
            else -> ""
        }
        val preserveClause = "保持原有构图、人物表情、动作姿态与180°轴线不变，仅局部修正上述穿帮细节"
        val combined = listOf(base, targeted).filter { it.isNotBlank() }.joinToString("。")
        return if (preserveClause in combined) combined else "$combined。$preserveClause"
    }

    // 固定的画面约束随分格保存，恢复任务和重算请求摘要时能得到相同的负向词。
    internal fun negatives(panel: ComicPanel): List<String> = Rule.entries
        .filter { it.positive in panel.visualPrompt }.map { it.negative }
}
