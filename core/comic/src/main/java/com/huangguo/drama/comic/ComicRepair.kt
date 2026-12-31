package com.huangguo.drama.comic

import java.util.Locale

/** 诊断只用于选择约束，不把模型回复或给编辑的操作说明复制到绘图请求。 */
object ComicRepair {
    private enum class Rule(val keywords: Regex, val positive: String, val negative: String) {
        TEXT(Regex("文字|乱码|字幕|气泡|水印|签名|标语|logo|text|watermark|caption|bubble|gibberish"),
            "纯净画面，招牌与留白区域保持空白", "gibberish, lettering, logos, signatures, speech bubbles, watermark"),
        ANTI_RECLOTHING(Regex("穿回|穿衣|自动穿|画回衣服|多穿|自主和谐|完整西装|完整外衣|reclothed|clothed again|fully clothed|put clothes back|censored outfit"),
            "保持当前褪衣/半褪状态，仅依据头部特征锁定五官与发型，严禁画回外套/西装/完整衬衫", "fully clothed, suit jacket, buttoned shirt, outerwear"),
        FACE_HAIR(Regex("发色|发型|撞脸|五官|外貌|串脸|换脸|人物漂移|角色漂移|identity|face|hair"),
            "面部标记、五官神态与发型和各自角色设定一致", "face swap, merged identities"),
        WARDROBE(Regex("服饰|衣着|服装|outfit|costume|clothing"),
            "服饰款式和主色与各自角色当前设定一致", "inconsistent clothing"),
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
        val segments = (report.issues + report.summary).map { it.lowercase(Locale.ROOT) }.filter { it.isNotBlank() }
        val diagnosis = segments.joinToString(" ")
        val names = panel.characterNames.filter { it.isNotBlank() && it.lowercase(Locale.ROOT) in diagnosis }.distinct()
        val suppressesWardrobe = panel.director?.anyWardrobeSuppressesBase() == true
        val parts = mutableListOf(panel.visualPrompt.substringBefore(". Quality fix: ").trim())
        for (rule in Rule.entries) {
            // 褪衣态严禁在返修时强注“服饰款式与设定一致”，防止云端模型把衣服穿回去。
            if (rule == Rule.WARDROBE && suppressesWardrobe) continue
            val matched = ComicQualityGate.hasUnnegatedRegexMatch(segments, rule.keywords) ||
                (rule == Rule.ANTI_RECLOTHING && suppressesWardrobe && ComicDefectCategory.RECLOTHED_REGRESSION in report.defectCategories)
            if (!matched || rule.positive in parts.first()) continue
            val subject = when (rule) {
                Rule.ANTI_RECLOTHING, Rule.FACE_HAIR, Rule.WARDROBE, Rule.ARMS, Rule.HANDS, Rule.BODY -> names.joinToString("、")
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

    /** 仅当失败属于 1~3 项局部穿帮（文字/五官/手部/肢体/背景细节）时路由至局部重绘，保留构图与 180° 轴线。 */
    fun isLocalizedDefect(report: ComicPanelQualityReport, panel: ComicPanel? = null): Boolean {
        if (report.passed || report.status == ComicQualityStatus.VISION_ERROR || report.status == ComicQualityStatus.NOT_CHECKED) {
            return false
        }
        if (report.recommendedRepairAction == ComicRepairAction.REDRAW_HEAD_ONLY_REF) {
            return false
        }
        if (report.issues.size > 3) return false
        val segments = (report.issues + report.summary).map { it.lowercase(Locale.ROOT) }.filter { it.isNotBlank() }
        val diagnosis = segments.joinToString(" ")
        if (diagnosis.isBlank() || GLOBAL_FAILURE_KEYWORDS.containsMatchIn(diagnosis)) return false
        if (ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.STYLE.keywords)) return false
        val suppressesWardrobe = panel?.director?.anyWardrobeSuppressesBase() == true
        return ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.TEXT.keywords) ||
            ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.FACE_HAIR.keywords) ||
            (!suppressesWardrobe && ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.WARDROBE.keywords)) ||
            ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.ARMS.keywords) ||
            ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.HANDS.keywords) ||
            ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.BODY.keywords) ||
            ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.SCENE.keywords)
    }

    /**
     * 生成用于局部遮罩重绘的聚焦修补指令：
     * 不再把整格 `panel.visualPrompt` 塞进遮罩编辑请求（避免诱导模型重画人物或溢出遮罩边界），
     * 仅输出针对性的修复指令与边缘保持约束。
     */
    fun localizedRegionEditInstruction(panel: ComicPanel, report: ComicPanelQualityReport): String {
        val segments = (report.issues + report.summary).map { it.lowercase(Locale.ROOT) }.filter { it.isNotBlank() }
        val suppressesWardrobe = panel.director?.anyWardrobeSuppressesBase() == true
        val fixes = buildList {
            if (ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.TEXT.keywords) || report.recommendedRepairAction == ComicRepairAction.REDRAW_STRICT_NO_TEXT) {
                add("彻底移除遮罩区域内的对白/乱码文字/水印，并用周围干净背景纹理自然无缝补全")
            }
            if (ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.HANDS.keywords)) {
                add("仅修正遮罩内手部指节数量与自然握姿，确保五指清晰不粘连")
            }
            if (ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.ARMS.keywords) ||
                ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.BODY.keywords) ||
                report.recommendedRepairAction == ComicRepairAction.INPAINT_HANDS_OR_BODY
            ) {
                add("仅修正遮罩内肢体关节与双人穿模遮挡层次，消除多余肢体")
            }
            if (ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.FACE_HAIR.keywords)) {
                add("仅精修遮罩内五官比例、眼神高光与发型细节，严禁改动画风与构图")
            }
            if (ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.WARDROBE.keywords) && !suppressesWardrobe) {
                add(Rule.WARDROBE.positive)
            }
            if (ComicQualityGate.hasUnnegatedRegexMatch(segments, Rule.SCENE.keywords)) {
                add(Rule.SCENE.positive)
            }
        }.distinct()
        val core = if (fixes.isNotEmpty()) fixes.joinToString("；") else "仅修复遮罩区域内存在的局部画面瑕疵"
        val preserveClause = "严格保持原有构图（遮罩外区域完全不动）、人物表情、动作姿态、光影与180°轴线不变，不新增无关肢体或衣物"
        return "$core。$preserveClause"
    }

    // 固定的画面约束随分格保存，恢复任务和重算请求摘要时能得到相同的负向词。
    internal fun negatives(panel: ComicPanel): List<String> = Rule.entries
        .filter { !(it == Rule.WARDROBE && panel.director?.anyWardrobeSuppressesBase() == true) }
        .filter { it.positive in panel.visualPrompt }
        .map { it.negative }
}
