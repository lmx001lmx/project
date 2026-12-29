package com.huangguo.drama.domain.model

import kotlinx.serialization.Serializable

/**
 * 条漫两格之间的竖向留白宽度与黑白渐变转场带预设。
 * 既用于分镜页竖屏预演，也用于长条成稿导出 `renderWebtoonStrips`。
 */
@Serializable
enum class WebtoonGutterTransition(
    val label: String,
    val shortBadge: String,
    val heightMultiplier: Float,
    val topColorHex: Long,
    val bottomColorHex: Long
) {
    DEFAULT("跟随节奏", "默认格距", 1.0f, 0xFFFFFFFFL, 0xFFFFFFFFL),
    COMPACT("紧凑连切", "紧凑", 0.45f, 0xFFFFFFFFL, 0xFFFFFFFFL),
    BREATHING_WHITE("拉长白留白", "长白留白", 2.2f, 0xFFFFFFFFL, 0xFFFFFFFFL),
    SILENT_PAUSE_WHITE("静默停顿", "静默停顿", 3.2f, 0xFFFFFFFFL, 0xFFFFFFFFL),
    FADE_TO_DARK("白→黑渐暗", "渐暗切暗场", 2.4f, 0xFFFFFFFFL, 0xFF0E0E12L),
    DARK_SOLID("纯黑暗场", "暗场黑底", 2.0f, 0xFF0E0E12L, 0xFF0E0E12L),
    FADE_FROM_DARK("黑→白渐亮", "渐亮出戏", 2.4f, 0xFF0E0E12L, 0xFFFFFFFFL),
    SOFT_MIST_FLASHBACK("雾边柔光回忆", "雾边回忆", 2.6f, 0xFFEAECEFL, 0xFF1F2430L);

    val hasGradient: Boolean get() = topColorHex != bottomColorHex
    val isDarkOrMist: Boolean get() = topColorHex != 0xFFFFFFFFL || bottomColorHex != 0xFFFFFFFFL
}

/**
 * 顶通高频复合分格排版：画中画叠画小插格 / 左右及斜切对峙分格。
 */
@Serializable
enum class WebtoonCompositeLayout(
    val label: String,
    val shortBadge: String,
    val promptDirective: String
) {
    NONE("标准单格", "单格", ""),
    INSET_BOTTOM_RIGHT(
        label = "叠画插格·右下",
        shortBadge = "右下插格",
        promptDirective = "复合画中画构图：主画幅保留双人中景或压迫互动，右下角预留并绘制带清晰细白边框的小方框局部特写（聚焦眼神微动、咬唇或紧攥手指）"
    ),
    INSET_BOTTOM_LEFT(
        label = "叠画插格·左下",
        shortBadge = "左下插格",
        promptDirective = "复合画中画构图：主画幅保留主体构图，左下角叠加带清晰细白边框的小方框局部特写（聚焦指尖、耳尖、衣领或眼眸高光）"
    ),
    SPLIT_VERTICAL_LR(
        label = "左右对切分格",
        shortBadge = "左右对切",
        promptDirective = "左右双格对峙复合构图：同一横幅内以清晰竖向白边分格，左右两侧分别特写两人对峙反应与眼神交锋"
    ),
    DIAGONAL_SPLIT_LR(
        label = "斜切对峙分格",
        shortBadge = "斜切对峙",
        promptDirective = "韩漫斜切对峙复合构图：同一横幅内以锐利斜向分格线对切两人近景反应，强化冲突节奏与呼吸压迫感"
    )
}

/**
 * 归一化语义框选区域（0f..1f 相对原图宽高）。
 */
@Serializable
data class NormalizedMaskBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun toPixelBounds(imageWidth: Int, imageHeight: Int): IntArray {
        val w = imageWidth.coerceAtLeast(1)
        val h = imageHeight.coerceAtLeast(1)
        val l = (left.coerceIn(0f, 1f) * w).toInt().coerceIn(0, w - 1)
        val t = (top.coerceIn(0f, 1f) * h).toInt().coerceIn(0, h - 1)
        val r = (right.coerceIn(0f, 1f) * w).toInt().coerceIn(l + 1, w)
        val b = (bottom.coerceIn(0f, 1f) * h).toInt().coerceIn(t + 1, h)
        return intArrayOf(l, t, r, b)
    }
}

/**
 * 局部重绘自动人物区域语义框选快捷模板（修脸 / 修眼神 / 修手 / 修领口锁骨 / 修衣褶 / 绯红微汗）。
 */
@Serializable
enum class WebtoonRepairSemanticPreset(
    val label: String,
    val recommendedDenoise: Float,
    val defaultBox: NormalizedMaskBox,
    val instruction: String
) {
    FACE_EYES(
        label = "修脸/眼神",
        recommendedDenoise = 0.32f,
        defaultBox = NormalizedMaskBox(0.24f, 0.08f, 0.76f, 0.44f),
        instruction = "ADetailer face and eyes refinement: crisp expressive glossy webtoon eyes, delicate eyelashes, balanced facial symmetry, refined lips and soft luminous shading; strictly preserve original composition, pose, camera angle, clothing, lighting and background"
    ),
    EYES_ONLY(
        label = "修眼神/瞳光",
        recommendedDenoise = 0.28f,
        defaultBox = NormalizedMaskBox(0.28f, 0.14f, 0.72f, 0.32f),
        instruction = "精细修复人物双眼高光、瞳孔聚焦与眼神情绪张力，保持眉形、脸型、构图、姿势与整体光影完全不变"
    ),
    HANDS(
        label = "修手/指节",
        recommendedDenoise = 0.38f,
        defaultBox = NormalizedMaskBox(0.15f, 0.45f, 0.85f, 0.88f),
        instruction = "修正人物手部交叠结构与指节比例，确保每只手五指清晰自然不粘连穿模，其余构图、五官、服装和光影完全不变"
    ),
    COLLAR_CLAVICLE(
        label = "修领口/锁骨",
        recommendedDenoise = 0.34f,
        defaultBox = NormalizedMaskBox(0.24f, 0.28f, 0.76f, 0.60f),
        instruction = "精修人物领口贴合度、肩颈线条与锁骨光影过渡，消除颈肩连接僵硬或衣领穿模，保持脸部表情与整体构图不变"
    ),
    DRAPERY_FOLDS(
        label = "修衣褶/穿模",
        recommendedDenoise = 0.40f,
        defaultBox = NormalizedMaskBox(0.18f, 0.38f, 0.82f, 0.90f),
        instruction = "重构人物衣物褶皱走向与布料贴合层次，修复袖口、腰线与织物穿模瑕疵，保持人物姿势、五官与场景光影完全不变"
    ),
    BLUSH_SWEAT(
        label = "绯红/微汗",
        recommendedDenoise = 0.30f,
        defaultBox = NormalizedMaskBox(0.26f, 0.12f, 0.74f, 0.56f),
        instruction = "增强人物双颊绯红、耳尖与锁骨红晕及细腻微汗高光质感，保持五官结构、构图与动作完全不变"
    )
}

/**
 * 场景核心陈设锚点：固定左右家具位置、桌角道具与主光源方位，防中景/特写来回切时背景漂移。
 */
@Serializable
data class SceneSpatialAnchor(
    val sceneId: String,
    val sceneName: String = "",
    val leftAnchorProps: String = "",
    val rightAnchorProps: String = "",
    val centerOrTableProps: String = "",
    val fixedLightSource: String = "",
    val updatedAtMs: Long = 0L
) {
    fun hasContent(): Boolean =
        leftAnchorProps.isNotBlank() ||
            rightAnchorProps.isNotBlank() ||
            centerOrTableProps.isNotBlank() ||
            fixedLightSource.isNotBlank()

    fun formatPromptHint(): String {
        val parts = buildList {
            leftAnchorProps.trim().takeIf { it.isNotEmpty() }?.let { add("左侧固定陈设：$it") }
            rightAnchorProps.trim().takeIf { it.isNotEmpty() }?.let { add("右侧固定陈设：$it") }
            centerOrTableProps.trim().takeIf { it.isNotEmpty() }?.let { add("中景/桌角道具：$it") }
            fixedLightSource.trim().takeIf { it.isNotEmpty() }?.let { add("锁定主光源：$it") }
        }
        return if (parts.isEmpty()) "" else "场景空间陈设锚定（严禁漂移或镜像翻转）：${parts.joinToString("；")}"
    }
}

/**
 * 内置角色说话指纹预设，一键消除多话连载「同一种 AI 腔」。
 */
@Serializable
enum class SpeechFingerprintPreset(
    val label: String,
    val selfPronoun: String,
    val sentenceStyle: String,
    val voiceCard: String,
    val catchphrases: List<String>,
    val neverSayExamples: List<String>
) {
    COLD_DOMINANT_CEO(
        label = "霸总冷淡祈使短句",
        selfPronoun = "我",
        sentenceStyle = "冷淡祈使短句，极少解释与修饰词，停顿克制",
        voiceCard = "上位者语气，用简短命令或反问压迫对手；情绪波动时句子反而更短更低。",
        catchphrases = listOf("过来", "闭嘴", "我准了吗"),
        neverSayExamples = listOf("求你了", "拜托啦", "呜呜")
    ),
    YOUNGER_EARNEST_HONORIFIC(
        label = "年下直球敬语反差",
        selfPronoun = "我",
        sentenceStyle = "表面礼貌克制带敬语，关键时刻直球越界",
        voiceCard = "前期常带敬称与试探尾音，动情或吃醋时语速收紧、用敬语说越界的话。",
        catchphrases = listOf("您", "别躲我", "可以吗"),
        neverSayExamples = listOf("老子", "滚开")
    ),
    SISTER_LAZY_RHETORICAL(
        label = "御姐慵懒反问",
        selfPronoun = "我",
        sentenceStyle = "松弛从容，爱用轻笑反问与留白调侃",
        voiceCard = "语调慵懒带掌控感，常把主动权抛回对方；绝不急躁辩解。",
        catchphrases = listOf("哦？", "急什么", "你确定"),
        neverSayExamples = listOf("人家好怕", "我不知道怎么办")
    ),
    TSUNDERE_SUBTEXT(
        label = "傲娇口是心非",
        selfPronoun = "我",
        sentenceStyle = "嘴硬反话、略显急促，末尾带停顿或别扭转折",
        voiceCard = "表层台词强硬撇清，真实慌乱与在意藏在动作和内心独白中。",
        catchphrases = listOf("谁在意了", "少自作多情", "只是顺手"),
        neverSayExamples = listOf("我好爱你", "谢谢你一直在")
    ),
    ALOOF_ANCIENT_RESTRAINED(
        label = "清冷克制古风",
        selfPronoun = "本座",
        sentenceStyle = "言简意赅，文白相间，情绪不外露",
        voiceCard = "古风尊位或高岭之花，自称克制，少用现代口语感叹词。",
        catchphrases = listOf("退下", "无妨", "休得放肆"),
        neverSayExamples = listOf("OK", "卧槽", "随便啦")
    ),
    GENTLE_OBSESSIVE_WHISPER(
        label = "偏执温柔低语",
        selfPronoun = "我",
        sentenceStyle = "柔和轻缓、逻辑严密，温柔措辞里透出占有欲",
        voiceCard = "表面礼貌体贴，实则滴水不漏地收紧退路，常用低声安抚句式。",
        catchphrases = listOf("乖", "别怕", "你只能看我"),
        neverSayExamples = listOf("滚", "爱去哪去哪")
    )
}
