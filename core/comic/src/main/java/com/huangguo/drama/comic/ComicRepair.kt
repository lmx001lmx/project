package com.huangguo.drama.comic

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
        BODY(Regex("肢体|畸变|扭曲|解剖|比例|腿|limb|anatomy|deform|malformed"),
            "人体比例自然，四肢关节连续，遮挡关系清晰", "extra limbs, distorted anatomy"),
        SCENE(Regex("背景|场景|环境|布景|background|scenery"),
            "背景保留原场景的地标、空间层次和光源方向", "missing background, inconsistent scenery"),
        STYLE(Regex("画风|风格|上色|网点|色彩|style|shading|color"),
            "线条粗细、色板与阴影笔触统一延续本话画风", "inconsistent art style")
    }

    fun prompt(panel: ComicPanel, report: ComicPanelQualityReport): String {
        val diagnosis = (report.issues + report.summary).joinToString(" ").lowercase()
        val names = panel.characterNames.filter { it.isNotBlank() && it.lowercase() in diagnosis }.distinct()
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

    // 固定的画面约束随分格保存，恢复任务和重算请求摘要时能得到相同的负向词。
    internal fun negatives(panel: ComicPanel): List<String> = Rule.entries
        .filter { it.positive in panel.visualPrompt }.map { it.negative }
}
