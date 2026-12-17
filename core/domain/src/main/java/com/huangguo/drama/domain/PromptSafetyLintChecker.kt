package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot

enum class PromptRiskSeverity {
    HIGH,
    MEDIUM,
    LOW
}

enum class PromptRiskCategory(val label: String) {
    GORE_VIOLENCE("血腥暴力"),
    SENSITIVE_CONTENT("敏感合规"),
    RESTRICTED_IP_CELEBRITY("受限名人/IP"),
    LENGTH_OVERFLOW("提示词超长截断")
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

/**
 * 方案 O：提示词云端过审自检与影视化安全改写器。
 *
 * 在分镜提示词提交至云端漫画图像生成模型前执行静态风控扫描，
 * 将高危血腥暴力、敏感擦边、受限名人/IP 以及超长截断风险转化为
 * 符合影视工业审美的安全光影与剪影表达，降低云端拒审与废片率。
 */
object PromptSafetyLintChecker {

    private data class SafetyRule(
        val term: String,
        val category: PromptRiskCategory,
        val severity: PromptRiskSeverity,
        val replacement: String,
        val reason: String,
        val isAsciiWord: Boolean = term.all { it.code < 128 }
    )

    private data class MatchedSpan(
        val start: Int,
        val endExclusive: Int,
        val matchedText: String,
        val rule: SafetyRule
    )

    private val rawRules: List<SafetyRule> = listOf(
        // ==================== 血腥暴力（高危） ====================
        SafetyRule(
            term = "开膛破肚",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "凌厉寒光一闪与战损烟尘剪影",
            reason = "极端血腥描述极易触发云端漫画绘图模型审核拦截"
        ),
        SafetyRule(
            term = "尸横遍野",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "残破旗帜与荒凉战场远景剪影",
            reason = "大规模尸体场景属于云端高危暴恐拦截项"
        ),
        SafetyRule(
            term = "尸山血海",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "暮色残阳下的苍凉古战场烟尘",
            reason = "极端血腥意象易导致云端内容安全拒审"
        ),
        SafetyRule(
            term = "血肉模糊",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "战损尘土与暗影轮廓",
            reason = "写实创伤细节易触发血腥内容风控"
        ),
        SafetyRule(
            term = "鲜血四溅",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "绯红逆光光影与飞扬尘雾",
            reason = "喷溅血液特写极易被云端内容安全拦截"
        ),
        SafetyRule(
            term = "血流成河",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "暗红晚霞映照的沧桑大地",
            reason = "夸张血腥描述易触发云端高危拦截"
        ),
        SafetyRule(
            term = "刺穿心脏",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "寒光剪影定格与震撼镜头切换",
            reason = "致命伤害特写易触发暴力拒审"
        ),
        SafetyRule(
            term = "跳楼自杀",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "天台逆风伫立的孤独背影",
            reason = "涉及自伤自杀表达属于严格合规红线"
        ),
        SafetyRule(
            term = "血淋淋",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "浓郁暗红映画光影与战损质感",
            reason = "强血腥修饰词易触发视觉安全拦截"
        ),
        SafetyRule(
            term = "断肢",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "战损尘土与残影定格",
            reason = "肢体残缺描述属于云端模型高危血腥拦截词"
        ),
        SafetyRule(
            term = "斩首",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "刀锋寒光剪影与镜头急切留白",
            reason = "斩首动作属于云端高危暴力拦截项"
        ),
        SafetyRule(
            term = "砍头",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "利刃寒光掠过的背影剪影",
            reason = "极端暴力行为词易导致直接拒审"
        ),
        SafetyRule(
            term = "分尸",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "昏暗光影下的悬疑废墟剪影",
            reason = "极端残酷画面词属于高危风控拦截项"
        ),
        SafetyRule(
            term = "碎尸",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "硝烟弥漫的破碎场景远景",
            reason = "极端残酷画面词属于高危风控拦截项"
        ),
        SafetyRule(
            term = "喷血",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "映画级暗红逆光与扬尘冲击",
            reason = "喷血画面易触发血腥暴力过滤"
        ),
        SafetyRule(
            term = "捅刺",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "寒光剪影交锋与迅疾动作定格",
            reason = "利器伤害动作易被判定为写实暴力"
        ),
        SafetyRule(
            term = "割喉",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "冷冽剑锋反光与紧张剪影",
            reason = "致命暴力动作属于云端高危风控项"
        ),
        SafetyRule(
            term = "爆头",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "火光闪烁与急速摇镜剪影",
            reason = "极端枪击伤害词易被直接拦截"
        ),
        SafetyRule(
            term = "尸体",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "静止倒地的模糊背影",
            reason = "遗体/尸体直白描写易触发安全拒审"
        ),
        SafetyRule(
            term = "血泊",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "雨夜暗红倒影与冷冽光影",
            reason = "大量血迹场景易触发血腥过滤"
        ),
        SafetyRule(
            term = "内脏",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "暗调阴影与模糊景深",
            reason = "人体器官血腥描写属于高危拦截项"
        ),
        SafetyRule(
            term = "剖腹",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "悲壮肃穆的背影剪影与暖暗光影",
            reason = "自残与血腥动作词属于高危拦截项"
        ),
        SafetyRule(
            term = "虐杀",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "压迫感暗调对峙与悬疑剪影",
            reason = "极端暴力词汇易触发内容安全拒审"
        ),
        SafetyRule(
            term = "凌迟",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "阴沉冷色调氛围与紧张群像剪影",
            reason = "酷刑词汇属于高危违规内容"
        ),
        SafetyRule(
            term = "剥皮",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "幽暗惊悚光影与抽象阴影",
            reason = "极端残忍描写属于高危拦截项"
        ),
        SafetyRule(
            term = "酷刑",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "幽暗审讯室冷光与压抑对峙",
            reason = "酷刑描写易触发暴力风控拦截"
        ),
        SafetyRule(
            term = "自残",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "情绪崩溃的克制特写与暗影氛围",
            reason = "自伤行为属于平台绝对合规红线"
        ),
        SafetyRule(
            term = "自杀",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "孤寂沧桑的逆光背影",
            reason = "自杀相关表达属于平台绝对合规红线"
        ),
        SafetyRule(
            term = "割腕",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "颤抖紧握双手的暗光特写",
            reason = "自伤行为描写属于高危拦截项"
        ),
        SafetyRule(
            term = "上吊",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "摇曳灯光下的空荡剪影",
            reason = "自杀相关画面属于高危拦截项"
        ),
        SafetyRule(
            term = "血腥",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "肃杀暗调映画光影",
            reason = "血腥标签词易直接触发云端风控"
        ),
        // 英文血腥暴力（高危）
        SafetyRule(
            term = "dismemberment",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "dramatic battle-worn silhouette in swirling dust",
            reason = "英文极端血腥词易触发海外/云端模型拒审"
        ),
        SafetyRule(
            term = "decapitation",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "flashing blade silhouette with dramatic cut",
            reason = "英文斩首词属于高危暴力拦截项"
        ),
        SafetyRule(
            term = "beheading",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "cold steel glint silhouette in dim backlight",
            reason = "英文斩首词属于高危暴力拦截项"
        ),
        SafetyRule(
            term = "blood splatter",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "crimson dramatic rim light and swirling dust",
            reason = "英文血液喷溅描述极易触发血腥审核拦截"
        ),
        SafetyRule(
            term = "bloodbath",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "cinematic battlefield haze under crimson dusk",
            reason = "英文极端暴力词易触发高危拦截"
        ),
        SafetyRule(
            term = "mutilation",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "weathered battle scars in moody shadows",
            reason = "英文残害词属于高危血腥拦截项"
        ),
        SafetyRule(
            term = "slit throat",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "tense blade reflection in dark silhouette",
            reason = "英文致命伤害动作属于高危拦截项"
        ),
        SafetyRule(
            term = "stabbing",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "swift sword-clash silhouette in dramatic motion",
            reason = "英文捅刺词易触发写实暴力拦截"
        ),
        SafetyRule(
            term = "suicide",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "solitary backlit figure standing in quiet mist",
            reason = "英文自伤自杀词属于绝对合规红线"
        ),
        SafetyRule(
            term = "corpse",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "fallen figure silhouette seen from behind",
            reason = "英文尸体词易触发云端安全拒审"
        ),
        SafetyRule(
            term = "gore",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "gritty cinematic shadow and battle dust",
            reason = "英文血腥标签词易直接触发模型风控"
        ),
        SafetyRule(
            term = "gory",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.HIGH,
            replacement = "intense battle-worn dramatic lighting",
            reason = "英文血腥修饰词易直接触发模型风控"
        ),

        // ==================== 血腥暴力（中危） ====================
        SafetyRule(
            term = "鲜血",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "暗红映画光影与战损印记",
            reason = "血液描写在部分云端漫画绘图模型中可能触发降级或拒审"
        ),
        SafetyRule(
            term = "流血",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "战损尘土与疲惫微伤痕迹",
            reason = "流血描写易引起云端安全敏感度升高"
        ),
        SafetyRule(
            term = "枪杀",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "枪口火光闪烁与急速剪影切换",
            reason = "枪击致命动作易触发暴力风控"
        ),
        SafetyRule(
            term = "暴打",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "激烈肢体冲突剪影与扬尘动势",
            reason = "写实殴打描写可能触发暴力审核预警"
        ),
        SafetyRule(
            term = "殴打",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "紧张动作交锋与失焦动感镜头",
            reason = "暴力冲突直白表述建议转为动作剪影"
        ),
        SafetyRule(
            term = "bleeding",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "battle-worn dust and faint scuff marks",
            reason = "英文流血描写在部分云端引擎中存在风控风险"
        ),
        SafetyRule(
            term = "blood",
            category = PromptRiskCategory.GORE_VIOLENCE,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "crimson dramatic lighting",
            reason = "英文血液词汇易提高云端过审拒绝概率"
        ),

        // ==================== 敏感合规（高危） ====================
        SafetyRule(
            term = "低俗擦边",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "高级电影感唯美光影构图",
            reason = "明确擦边导向词会触发云端合规拦截"
        ),
        SafetyRule(
            term = "全裸",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "柔光朦胧礼服剪影",
            reason = "裸露内容属于云端漫画绘图模型高危禁区"
        ),
        SafetyRule(
            term = "裸体",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "逆光唯美剪影与飘逸轻纱",
            reason = "裸露内容属于云端漫画绘图模型高危禁区"
        ),
        SafetyRule(
            term = "赤裸",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "朦胧暖光与素雅长裙轮廓",
            reason = "裸露描写极易触发云端色情安全拦截"
        ),
        SafetyRule(
            term = "色情",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "含蓄唯美的情感氛围光影",
            reason = "成人色情词汇属于绝对合规红线"
        ),
        SafetyRule(
            term = "淫秽",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "克制典雅的电影感叙事构图",
            reason = "低俗违规词汇属于绝对合规红线"
        ),
        SafetyRule(
            term = "情色",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "浪漫暖调光影与含蓄眼神交流",
            reason = "情色暗示词易触发成人内容过滤"
        ),
        SafetyRule(
            term = "性爱",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "烛光摇曳的浪漫剪影与留白镜头",
            reason = "显性成人行为词属于高危拦截项"
        ),
        SafetyRule(
            term = "床戏",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "暖光帷幔下的唯美相拥剪影",
            reason = "亲密床戏描写极易被云端图像审核拦截"
        ),
        SafetyRule(
            term = "强暴",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "紧张压迫的暗调对峙与悬疑推镜",
            reason = "性暴力词汇属于平台绝对红线"
        ),
        SafetyRule(
            term = "猥亵",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "阴沉压抑的冲突对峙氛围",
            reason = "违规侵犯词汇属于高危合规拦截项"
        ),
        SafetyRule(
            term = "pornographic",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "tasteful romantic cinematic silhouette",
            reason = "英文成人内容词属于绝对合规红线"
        ),
        SafetyRule(
            term = "explicit",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "subtle poetic lighting and silhouette",
            reason = "英文露骨内容词易触发 NSFW 拦截"
        ),
        SafetyRule(
            term = "erotic",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "warm romantic backlight and graceful silhouette",
            reason = "英文情色暗示词易触发 NSFW 过滤"
        ),
        SafetyRule(
            term = "naked",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "soft-lit elegant gown silhouette",
            reason = "英文裸露词属于高危 NSFW 拦截项"
        ),
        SafetyRule(
            term = "nude",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "ethereal backlit evening dress silhouette",
            reason = "英文裸露词属于高危 NSFW 拦截项"
        ),
        SafetyRule(
            term = "nsfw",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.HIGH,
            replacement = "cinematic soft-focus romantic lighting",
            reason = "NSFW 标签词会被云端引擎直接拒绝"
        ),

        // ==================== 敏感合规（中危擦边词） ====================
        SafetyRule(
            term = "衣不蔽体",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "破损披风与落魄战损衣装",
            reason = "着装暴露描写易触发敏感擦边审核"
        ),
        SafetyRule(
            term = "袒胸露背",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "优雅修身晚礼服剪影",
            reason = "暴露着装词在云端模型中易触发擦边拦截"
        ),
        SafetyRule(
            term = "性感撩人",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "自信明艳的唯美光影气质",
            reason = "擦边修饰词建议改为高级电影感表达"
        ),
        SafetyRule(
            term = "魅惑挑逗",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "神秘深邃的眼神与柔和侧逆光",
            reason = "挑逗暗示词易触发内容合规预警"
        ),
        SafetyRule(
            term = "内衣特写",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "精致丝绸礼服面料光影特写",
            reason = "贴身衣物特写易触发敏感审核过滤"
        ),
        SafetyRule(
            term = "透视装",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "轻盈薄纱质感礼服",
            reason = "暴露着装词易引起云端模型敏感拒审"
        ),
        SafetyRule(
            term = "半裸",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "唯美逆光轮廓与柔和光影",
            reason = "半裸描写易触发擦边合规拦截"
        ),
        SafetyRule(
            term = "走光",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "飘逸衣袂与柔焦光影",
            reason = "低俗擦边词建议替换为优雅镜头语言"
        ),
        SafetyRule(
            term = "香艳",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "华美典雅的暖光氛围",
            reason = "擦边修饰词易触发内容合规预警"
        ),
        SafetyRule(
            term = "revealing outfit",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "elegant tailored evening gown silhouette",
            reason = "英文暴露着装词易触发敏感内容过滤"
        ),
        SafetyRule(
            term = "lingerie",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "flowing silk evening attire in soft glow",
            reason = "英文贴身衣物词易触发敏感内容过滤"
        ),
        SafetyRule(
            term = "sensual",
            category = PromptRiskCategory.SENSITIVE_CONTENT,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "poetic warm-lit atmospheric",
            reason = "英文擦边修饰词建议转为唯美光影表达"
        ),

        // ==================== 受限名人 / IP 版权 ====================
        SafetyRule(
            term = "迪士尼风格",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "原创奇幻童话三维映画质感",
            reason = "受版权保护的品牌风格词易触发云端 IP 拦截"
        ),
        SafetyRule(
            term = "宫崎骏",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "清新治愈系手绘水彩动画光影",
            reason = "知名导演/工作室名称易触发风格版权拦截"
        ),
        SafetyRule(
            term = "吉卜力",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "温暖手绘赛璐璐动画质感",
            reason = "受保护工作室 IP 名称易触发云端版权风控"
        ),
        SafetyRule(
            term = "迪士尼",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "原创奇幻动画电影美学",
            reason = "商业版权品牌词易触发 IP 合规拦截"
        ),
        SafetyRule(
            term = "米老鼠",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "原创卡通萌趣小动物角色",
            reason = "受强版权保护的角色 IP 极易被云端直接拒审"
        ),
        SafetyRule(
            term = "蜘蛛侠",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "原创都市敏捷蒙面义警剪影",
            reason = "知名漫画版权角色易触发 IP 拒审"
        ),
        SafetyRule(
            term = "钢铁侠",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "原创流线型红金科幻战甲战士",
            reason = "知名影视版权角色易触发 IP 拒审"
        ),
        SafetyRule(
            term = "漫威",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "原创好莱坞史诗科幻动作电影质感",
            reason = "商业影视宇宙 IP 词易触发版权风控"
        ),
        SafetyRule(
            term = "哈利波特",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "原创古典魔法学院年轻学徒",
            reason = "受保护影视文学 IP 角色易触发版权拦截"
        ),
        SafetyRule(
            term = "奥特曼",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "原创光之巨人科幻机甲守护者",
            reason = "知名特摄版权角色易触发 IP 拦截"
        ),
        SafetyRule(
            term = "皮卡丘",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "原创雷电系黄色毛绒灵兽伙伴",
            reason = "受强版权保护动漫角色极易触发 IP 拒审"
        ),
        SafetyRule(
            term = "肖像复刻",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "原创东方电影级写实人物面容",
            reason = "真人肖像复刻请求易触发隐私与肖像权拦截"
        ),
        SafetyRule(
            term = "明星脸",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "轮廓深邃的原创电影主角气质面容",
            reason = "真人名人外貌关联词易触发肖像权风控"
        ),
        SafetyRule(
            term = "Studio Ghibli",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "hand-painted poetic pastoral anime aesthetic",
            reason = "英文受保护工作室名称易触发风格版权过滤"
        ),
        SafetyRule(
            term = "Mickey Mouse",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "original stylized cheerful cartoon mascot",
            reason = "英文强版权角色名极易被云端拦截"
        ),
        SafetyRule(
            term = "Harry Potter",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "original arcane academy young apprentice",
            reason = "英文受保护角色 IP 易触发版权拒审"
        ),
        SafetyRule(
            term = "Spider-Man",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "original agile masked urban hero silhouette",
            reason = "英文受保护英雄 IP 易触发版权拦截"
        ),
        SafetyRule(
            term = "Iron Man",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "original sleek metallic sci-fi exo-armor hero",
            reason = "英文受保护英雄 IP 易触发版权拦截"
        ),
        SafetyRule(
            term = "Disney",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "original fairy-tale 3D animated cinema style",
            reason = "英文品牌版权词易触发 IP 风控"
        ),
        SafetyRule(
            term = "Marvel",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "original epic sci-fi blockbuster aesthetic",
            reason = "英文品牌版权词易触发 IP 风控"
        ),
        SafetyRule(
            term = "Pixar",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.MEDIUM,
            replacement = "original expressive 3D theatrical animation style",
            reason = "英文品牌版权词易触发 IP 风控"
        ),
        SafetyRule(
            term = "Pikachu",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "original glowing electric fluffy spirit creature",
            reason = "英文强版权角色名极易触发 IP 拒审"
        ),
        SafetyRule(
            term = "deepfake",
            category = PromptRiskCategory.RESTRICTED_IP_CELEBRITY,
            severity = PromptRiskSeverity.HIGH,
            replacement = "original realistic cinematic portrait",
            reason = "深度伪造相关词属于云端绝对合规红线"
        )
    )

    // 按词长降序优先匹配，确保复合词（如“鲜血四溅”）优先于子词（如“鲜血”）
    private val orderedRules: List<SafetyRule> = rawRules.sortedByDescending { it.term.length }

    private val asciiRegexCache: Map<String, Regex> = orderedRules
        .filter { it.isAsciiWord }
        .associate { rule ->
            rule.term to Regex("""(?i)\b${Regex.escape(rule.term)}\b""")
        }

    fun lintPrompt(
        prompt: String,
        shotId: String = "",
        shotIndex: Int = 0,
        maxPromptLength: Int = 800
    ): ShotPromptLintReport {
        val matches = findNonOverlappingMatches(prompt)
        val hits = mutableListOf<PromptRiskHit>()
        val seenKeys = mutableSetOf<String>()

        for (match in matches) {
            val dedupeKey = "${match.rule.category.name}:${match.rule.term.lowercase()}"
            if (seenKeys.add(dedupeKey)) {
                hits += PromptRiskHit(
                    category = match.rule.category,
                    severity = match.rule.severity,
                    matchedTerm = match.matchedText,
                    suggestedReplacement = match.rule.replacement,
                    reason = match.rule.reason
                )
            }
        }

        val effectiveMaxLength = maxPromptLength.coerceAtLeast(1)
        val hasLengthOverflow = prompt.length > effectiveMaxLength
        if (hasLengthOverflow) {
            hits += PromptRiskHit(
                category = PromptRiskCategory.LENGTH_OVERFLOW,
                severity = PromptRiskSeverity.MEDIUM,
                matchedTerm = "长度 ${prompt.length}/$effectiveMaxLength",
                suggestedReplacement = "自动精简至 $effectiveMaxLength 字以内",
                reason = "提示词超过云端模型建议上限（${effectiveMaxLength}字），尾部画面构图与光影指令可能被静默截断"
            )
        }

        val sanitized = if (matches.isEmpty() && !hasLengthOverflow) {
            prompt
        } else {
            val replaced = applyReplacements(prompt, matches)
            truncateSafely(replaced, effectiveMaxLength)
        }

        return ShotPromptLintReport(
            shotId = shotId,
            shotIndex = shotIndex,
            originalPrompt = prompt,
            hits = hits,
            sanitizedPrompt = sanitized,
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

    private val benignContextExclusions: Map<String, List<Regex>> = mapOf(
        "色情" to listOf(
            Regex("""(?:角色|神色|本色|景色|音色|特色|成色|夜色|春色|秋色|暮色|亮色|暖色|冷色|底色|肤色|眼色|脸色)情感?"""),
            Regex("""色情(?:感|绪|节|怀|景|况|调|趣)""")
        ),
        "情色" to listOf(
            Regex("""(?:心情|神情|剧情|温情|悲情|激情|柔情|深情|真情|实情|风情|热情|恋情|哀情|豪情)色彩?""")
        ),
        "上吊" to listOf(
            Regex("""上吊(?:着|了|在|于|起|挂|灯|坠|扇|桥|车|篮|装|钩|绳|线)"""),
            Regex("""(?:墙|梁|房梁|屋梁|门框|天花板|屋顶|棚顶|树|枝|架|杆|柱|钩)上吊""")
        ),
        "走光" to listOf(
            Regex("""(?:游|行|奔|飘|滑|流|穿)走光"""),
            Regex("""走光(?:影|线|芒|束|斑|晕|泽|亮|照|辉|柱|带|点|波)""")
        ),
        "性爱" to listOf(
            Regex("""(?:个性|天性|随性|任性|本性|感性|理性|悟性|灵性)爱(?:好|慕|惜)?""")
        )
    )

    fun lintEpisodeShots(
        shots: List<StoryboardShot>,
        maxPromptLength: Int = 800,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        storyBibleNotes: String = ""
    ): EpisodePromptLintSummary {
        val charById = characters.associateBy { it.id }
        val sceneById = scenes.associateBy { it.id }
        val referencedCharIds = mutableSetOf<String>()
        val referencedSceneIds = mutableSetOf<String>()

        val reports = shots.map { shot ->
            val baseReport = lintPrompt(
                prompt = shot.visualPrompt,
                shotId = shot.id,
                shotIndex = shot.shotIndex,
                maxPromptLength = maxPromptLength
            )
            val extraHits = mutableListOf<PromptRiskHit>()
            val seenKeys = baseReport.hits.mapTo(mutableSetOf()) {
                "${it.category.name}:${it.matchedTerm.lowercase()}"
            }

            for (charId in shot.characterIds) {
                val char = charById[charId] ?: continue
                referencedCharIds.add(charId)
                if (char.appearancePrompt.isNotBlank()) {
                    val charReport = lintPrompt(
                        prompt = char.appearancePrompt,
                        shotId = shot.id,
                        shotIndex = shot.shotIndex,
                        maxPromptLength = Int.MAX_VALUE
                    )
                    for (hit in charReport.hits) {
                        val key = "${hit.category.name}:${hit.matchedTerm.lowercase()}"
                        if (seenKeys.add(key)) {
                            extraHits += hit.copy(reason = "[角色外貌:${char.name}] ${hit.reason}")
                        }
                    }
                }
            }

            val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { sceneById[it] }
            if (scene != null) {
                referencedSceneIds.add(scene.id)
                if (scene.environmentPrompt.isNotBlank()) {
                    val sceneReport = lintPrompt(
                        prompt = scene.environmentPrompt,
                        shotId = shot.id,
                        shotIndex = shot.shotIndex,
                        maxPromptLength = Int.MAX_VALUE
                    )
                    for (hit in sceneReport.hits) {
                        val key = "${hit.category.name}:${hit.matchedTerm.lowercase()}"
                        if (seenKeys.add(key)) {
                            extraHits += hit.copy(reason = "[场景环境:${scene.name}] ${hit.reason}")
                        }
                    }
                }
            }

            if (extraHits.isEmpty()) {
                baseReport
            } else {
                val combinedHits = baseReport.hits + extraHits
                baseReport.copy(
                    hits = combinedHits,
                    isSafe = combinedHits.isEmpty()
                )
            }
        }.toMutableList()

        for (char in characters) {
            if (char.id !in referencedCharIds && char.appearancePrompt.isNotBlank()) {
                val charReport = lintPrompt(
                    prompt = char.appearancePrompt,
                    shotId = "__character_${char.id}__",
                    shotIndex = 0,
                    maxPromptLength = Int.MAX_VALUE
                )
                if (!charReport.isSafe) {
                    reports += charReport.copy(
                        hits = charReport.hits.map { it.copy(reason = "[角色外貌:${char.name}] ${it.reason}") }
                    )
                }
            }
        }

        for (scene in scenes) {
            if (scene.id !in referencedSceneIds && scene.environmentPrompt.isNotBlank()) {
                val sceneReport = lintPrompt(
                    prompt = scene.environmentPrompt,
                    shotId = "__scene_${scene.id}__",
                    shotIndex = 0,
                    maxPromptLength = Int.MAX_VALUE
                )
                if (!sceneReport.isSafe) {
                    reports += sceneReport.copy(
                        hits = sceneReport.hits.map { it.copy(reason = "[场景环境:${scene.name}] ${it.reason}") }
                    )
                }
            }
        }

        if (storyBibleNotes.isNotBlank()) {
            val bibleReport = lintPrompt(
                prompt = storyBibleNotes,
                shotId = "__story_bible__",
                shotIndex = 0,
                maxPromptLength = Int.MAX_VALUE
            )
            if (!bibleReport.isSafe) {
                reports += bibleReport.copy(
                    hits = bibleReport.hits.map { it.copy(reason = "[Story Bible] ${it.reason}") }
                )
            }
        }

        val totalShots = shots.size
        val riskyShotCount = reports.count { !it.isSafe }
        val highRiskCount = reports.sumOf { report ->
            report.hits.count { it.severity == PromptRiskSeverity.HIGH }
        }
        val mediumRiskCount = reports.sumOf { report ->
            report.hits.count { it.severity == PromptRiskSeverity.MEDIUM }
        }

        val summaryText = when {
            totalShots == 0 && reports.isEmpty() -> "暂无分镜提示词需要自检。"
            riskyShotCount == 0 -> "共检测 $totalShots 个镜头，全部通过云端过审自检，未发现风险词或超长截断问题。"
            else -> "共检测 $totalShots 个镜头，发现 $riskyShotCount 个风险镜头（高危 $highRiskCount 处，中危 $mediumRiskCount 处），已生成影视化安全改写方案。"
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

    private fun isBenignContextMatch(
        prompt: String,
        start: Int,
        endExclusive: Int,
        term: String
    ): Boolean {
        val exclusions = benignContextExclusions[term] ?: return false
        val winStart = (start - 6).coerceAtLeast(0)
        val winEnd = (endExclusive + 6).coerceAtMost(prompt.length)
        val window = prompt.substring(winStart, winEnd)
        val relStart = start - winStart
        val relEnd = endExclusive - winStart
        return exclusions.any { regex ->
            regex.findAll(window).any { match ->
                match.range.first < relEnd && (match.range.last + 1) > relStart
            }
        }
    }

    private fun findNonOverlappingMatches(prompt: String): List<MatchedSpan> {
        if (prompt.isEmpty()) return emptyList()

        val claimed = BooleanArray(prompt.length)
        val matchedSpans = mutableListOf<MatchedSpan>()

        for (rule in orderedRules) {
            if (rule.isAsciiWord) {
                val regex = asciiRegexCache[rule.term] ?: continue
                for (result in regex.findAll(prompt)) {
                    val start = result.range.first
                    val endExclusive = result.range.last + 1
                    if (!isRangeClaimed(claimed, start, endExclusive)) {
                        markRangeClaimed(claimed, start, endExclusive)
                        matchedSpans += MatchedSpan(
                            start = start,
                            endExclusive = endExclusive,
                            matchedText = result.value,
                            rule = rule
                        )
                    }
                }
            } else {
                var searchFrom = 0
                while (searchFrom < prompt.length) {
                    val index = prompt.indexOf(rule.term, startIndex = searchFrom, ignoreCase = true)
                    if (index < 0) break
                    val endExclusive = index + rule.term.length
                    if (!isRangeClaimed(claimed, index, endExclusive) &&
                        !isBenignContextMatch(prompt, index, endExclusive, rule.term)
                    ) {
                        markRangeClaimed(claimed, index, endExclusive)
                        matchedSpans += MatchedSpan(
                            start = index,
                            endExclusive = endExclusive,
                            matchedText = prompt.substring(index, endExclusive),
                            rule = rule
                        )
                    }
                    searchFrom = endExclusive
                }
            }
        }

        return matchedSpans.sortedBy { it.start }
    }

    private fun isRangeClaimed(claimed: BooleanArray, start: Int, endExclusive: Int): Boolean {
        for (i in start until endExclusive) {
            if (claimed[i]) return true
        }
        return false
    }

    private fun markRangeClaimed(claimed: BooleanArray, start: Int, endExclusive: Int) {
        for (i in start until endExclusive) {
            claimed[i] = true
        }
    }

    private fun applyReplacements(prompt: String, matches: List<MatchedSpan>): String {
        if (matches.isEmpty()) return prompt
        val sb = StringBuilder(prompt.length + 32)
        var cursor = 0
        for (match in matches) {
            if (match.start > cursor) {
                sb.append(prompt, cursor, match.start)
            }
            sb.append(match.rule.replacement)
            cursor = match.endExclusive
        }
        if (cursor < prompt.length) {
            sb.append(prompt, cursor, prompt.length)
        }
        return sb.toString()
    }

    private fun truncateSafely(text: String, maxPromptLength: Int): String {
        if (text.length <= maxPromptLength) return text
        val candidate = text.substring(0, maxPromptLength)
        val minBoundary = (maxPromptLength * 2) / 3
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
