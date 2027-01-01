package com.huangguo.drama.domain.model

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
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
    );

    /**
     * 基于实际检测到的人脸归一化框动态偏移/缩放修复区域，
     * 避免卧姿、俯身压制、侧颜或偏置构图下写死居中框框偏。
     */
    fun resolveBoxAroundFace(detectedFace: NormalizedMaskBox?): NormalizedMaskBox {
        val f = detectedFace ?: return defaultBox
        val fw = (f.right - f.left).coerceIn(0.08f, 0.90f)
        val fh = (f.bottom - f.top).coerceIn(0.08f, 0.90f)
        val cx = (f.left + f.right) * 0.5f
        val cy = (f.top + f.bottom) * 0.5f
        fun clampBox(l: Float, t: Float, r: Float, b: Float): NormalizedMaskBox {
            val safeLeft = (if (l.isFinite()) l else 0f).coerceIn(0f, 0.92f)
            val safeTop = (if (t.isFinite()) t else 0f).coerceIn(0f, 0.92f)
            val safeRight = (if (r.isFinite()) r else safeLeft + 0.08f).coerceIn(safeLeft + 0.08f, 1f)
            val safeBottom = (if (b.isFinite()) b else safeTop + 0.08f).coerceIn(safeTop + 0.08f, 1f)
            return NormalizedMaskBox(
                left = safeLeft,
                top = safeTop,
                right = safeRight,
                bottom = safeBottom
            )
        }
        return when (this) {
            FACE_EYES -> clampBox(f.left - fw * 0.18f, f.top - fh * 0.20f, f.right + fw * 0.18f, f.bottom + fh * 0.18f)
            EYES_ONLY -> clampBox(f.left - fw * 0.04f, f.top + fh * 0.14f, f.right + fw * 0.04f, f.top + fh * 0.58f)
            COLLAR_CLAVICLE -> clampBox(cx - fw * 0.95f, f.bottom - fh * 0.10f, cx + fw * 0.95f, f.bottom + fh * 1.15f)
            BLUSH_SWEAT -> clampBox(f.left - fw * 0.15f, f.top + fh * 0.05f, f.right + fw * 0.15f, f.bottom + fh * 0.72f)
            HANDS -> clampBox(cx - fw * 1.45f, f.bottom + fh * 0.15f, cx + fw * 1.45f, f.bottom + fh * 2.10f)
            DRAPERY_FOLDS -> clampBox(cx - fw * 1.35f, f.bottom + fh * 0.25f, cx + fw * 1.35f, f.bottom + fh * 2.50f)
        }
    }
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

/**
 * 条漫动作相位标注：用于消除竖屏滑读时连续多格同强度定格，形成「起势→接触→峰值→余韵」节奏波形。
 */
@Serializable
enum class WebtoonActionBeat(
    val label: String,
    val shortBadge: String,
    val promptDirective: String,
    val danbooruTags: String
) {
    NONE("默认", "", "", ""),
    ANTICIPATION(
        label = "起势蓄力",
        shortBadge = "起势",
        promptDirective = "动作起势蓄力瞬间：重心前倾、抬手未落或屏息逼近，保留即将越界前的张力停顿",
        danbooruTags = "anticipation, leaning forward, hovering hand, tense silence"
    ),
    CONTACT(
        label = "触碰建立",
        shortBadge = "接触",
        promptDirective = "肢体接触建立瞬间：指尖搭腕、轻抵肩颈或衣料贴合的初触层次，强调接触点清晰不穿模",
        danbooruTags = "hand on wrist, grabbing collar, physical contact, touch focus"
    ),
    PEAK(
        label = "峰值爆发",
        shortBadge = "峰值",
        promptDirective = "情绪或动作峰值瞬间：近距压迫、失控拉拽或爆发定格，强化光影反差与发丝动态张力",
        danbooruTags = "dramatic tension, dynamic hair, intense expression, peak emotion, high contrast lighting"
    ),
    AFTERGLOW(
        label = "余韵留白",
        shortBadge = "余韵",
        promptDirective = "事后余韵留白瞬间：动作放缓放松，呼吸渐平，柔和逆光与留白带出情绪回甘",
        danbooruTags = "afterglow, relaxed posture, soft rim light, lingering gaze, calm atmosphere"
    )
}

/**
 * 单镜人物视线引导（Eye-line）：控制竖屏滑读时的左右视线衔接与对视锁死。
 */
@Serializable
enum class WebtoonEyeLine(
    val label: String,
    val shortBadge: String,
    val promptDirective: String,
    val danbooruTags: String
) {
    NONE("默认", "", "", ""),
    LOOKING_LEFT(
        label = "望向左侧",
        shortBadge = "望左",
        promptDirective = "人物目光清晰望向画面左侧，引导阅读视线向左衔接",
        danbooruTags = "looking left, looking to the side"
    ),
    LOOKING_RIGHT(
        label = "望向右侧",
        shortBadge = "望右",
        promptDirective = "人物目光清晰望向画面右侧，引导阅读视线向右衔接",
        danbooruTags = "looking right, looking to the side"
    ),
    LOOKING_UP(
        label = "仰视上方",
        shortBadge = "仰视",
        promptDirective = "人物目光微微上抬仰视上方对象，强化受制或试探情绪",
        danbooruTags = "looking up, upturned eyes"
    ),
    LOOKING_DOWN(
        label = "俯视下方",
        shortBadge = "俯视",
        promptDirective = "人物垂眸俯视下方对象，强化主导压迫或克制审视感",
        danbooruTags = "looking down, downcast eyes"
    ),
    EYE_CONTACT_LOCKED(
        label = "直视/锁死对视",
        shortBadge = "锁死对视",
        promptDirective = "眼神直直锁死对方或镜头，产生强烈近距离对视压迫感",
        danbooruTags = "looking at viewer, intense eye contact, locked gaze"
    ),
    AVERTED_SHY(
        label = "错开闪躲",
        shortBadge = "视线闪躲",
        promptDirective = "人物眼神略微错开不敢直视，搭配微颤睫毛凸显慌乱或隐忍",
        danbooruTags = "looking away, averted gaze, shy eyes, trembling eyelashes"
    )
}

/**
 * 面向商业云端自然语言生图模型（gpt-image / agnes-image）的成人向安全视觉转译分级。
 * 在剧本阶段引导 LLM 把高张力桥段转译为遮挡借位、光影剪影与局部反应特写，兼顾过审稳定性与顶通韩漫美感。
 */
@Serializable
enum class WebtoonCloudSafetyTier(
    val label: String,
    val shortBadge: String,
    val promptGuidance: String
) {
    ROMANTIC_TENSION(
        label = "暧昧拉扯",
        shortBadge = "暧昧拉扯",
        promptGuidance = "安全视觉转译档位【暧昧拉扯】：克制留白、视线锁死、指尖轻触与微红呼吸感；严禁露骨肢体描写，用距离压迫、低语与领口微松制造情绪张力。"
    ),
    CLASSIC_IMPLIED(
        label = "顶通含蓄借位",
        shortBadge = "含蓄借位",
        promptGuidance = "安全视觉转译档位【顶通经典含蓄借位】：将高张力亲密动作转译为电影感含蓄镜头——善用前景虚化肩背、垂落发丝、被单/衣褶遮挡、逆光轮廓与局部特写（湿润瞳孔、轻咬唇瓣、紧攥床单的指节、锁骨微汗），严禁直接描写露骨部位或直白性动作，确保商业云端模型稳定过审。"
    ),
    SILHOUETTE_MIST(
        label = "高张力剪影水雾",
        shortBadge = "剪影水雾",
        promptGuidance = "安全视觉转译档位【高张力剪影水雾】：亲密峰值桥段改用暗室强逆光剪影、百叶窗光条、浴室水雾/柔焦光晕、床帷遮挡与凌乱衣料局部构图呈现极致氛围感，重点刻画情绪表情与光影对比，绝不直白描写敏感裸露细节。"
    ),
    RAW_UNCENSORED(
        label = "无审核原味直出",
        shortBadge = "原味直出",
        promptGuidance = "安全视觉转译档位【无审核原味直出】：忠实保留原文张力、肢体动作、呼吸与着装褪卸状态，不做含蓄借位或遮挡软化；仅确保画面描写具体可视化（主体、动作、手眼细节、景别、光影、场景）。"
    );

    /**
     * 云端直出中英文安全视觉转译：将常见露骨部位、性动作与强敏感词改写为顶通韩漫含蓄借位/剪影光影表达，
     * 避免云端自然语言模型拒画或误触发风控。
     */
    fun sanitizeCloudVisualPrompt(raw: String): String {
        if (this == RAW_UNCENSORED || raw.isBlank()) return raw
        var out = raw
        val nudityZh = when (this) {
            ROMANTIC_TENSION -> "肩颈与锁骨微露，轻薄衣料自然垂落"
            CLASSIC_IMPLIED -> "肩颈微露，被单与前景衣褶含蓄遮掩"
            SILHOUETTE_MIST -> "逆光剪影轮廓与水雾暗影遮掩"
            RAW_UNCENSORED -> return raw
        }
        val upperTorsoZh = when (this) {
            ROMANTIC_TENSION -> "精致锁骨与微敞领口线条"
            CLASSIC_IMPLIED -> "肩颈与上身柔光曲线，领口衣褶半掩"
            SILHOUETTE_MIST -> "柔和逆光下的上身轮廓与垂坠织物"
            RAW_UNCENSORED -> return raw
        }
        val lingerieZh = when (this) {
            ROMANTIC_TENSION -> "轻薄丝绸居家服与微乱褶皱"
            CLASSIC_IMPLIED -> "贴身织物垂坠边缘与局部构图裁切"
            SILHOUETTE_MIST -> "暗光薄纱轮廓与柔和虚化层次"
            RAW_UNCENSORED -> return raw
        }
        val lowerBodyZh = when (this) {
            ROMANTIC_TENSION -> "腰际衣褶与克制的景别裁切"
            CLASSIC_IMPLIED -> "画面边缘借位与前景织物遮挡"
            SILHOUETTE_MIST -> "暗影帷幕与柔焦逆光遮蔽"
            RAW_UNCENSORED -> return raw
        }
        val explicitActZh = when (this) {
            ROMANTIC_TENSION -> "热切相拥、贴近低吻与急促呼吸的张力"
            CLASSIC_IMPLIED -> "交叠肩背与前景虚化的含蓄亲密构图"
            SILHOUETTE_MIST -> "暗室强逆光下相拥剪影与升腾水雾氛围"
            RAW_UNCENSORED -> return raw
        }
        val kissZh = when (this) {
            ROMANTIC_TENSION -> "热切亲吻与交缠呼吸"
            CLASSIC_IMPLIED -> "侧脸借位亲吻与半掩光影"
            SILHOUETTE_MIST -> "逆光雾气中的亲吻剪影"
            RAW_UNCENSORED -> return raw
        }
        val touchZh = when (this) {
            ROMANTIC_TENSION -> "指尖轻抚与贴近呼吸的暧昧张力"
            CLASSIC_IMPLIED -> "颈侧与肩线局部特写，指尖轻扣衣褶的含蓄借位"
            SILHOUETTE_MIST -> "逆光轮廓中贴近的剪影与柔和雾气"
            RAW_UNCENSORED -> return raw
        }
        val breathMoodZh = when (this) {
            ROMANTIC_TENSION -> "微红双颊、轻启唇瓣与急促呼吸"
            CLASSIC_IMPLIED -> "泛红眼尾、微颤睫毛与轻咬唇瓣的局部反应特写"
            SILHOUETTE_MIST -> "柔焦暗光下的微汗侧颜剪影与朦胧呼吸感"
            RAW_UNCENSORED -> return raw
        }
        val coercionZh = when (this) {
            ROMANTIC_TENSION -> "强势对峙与呼吸压迫的戏剧张力"
            CLASSIC_IMPLIED -> "压迫对峙的借位构图与手腕轻扣特写"
            SILHOUETTE_MIST -> "浓重暗影剪影与百叶窗光条的戏剧对峙"
            RAW_UNCENSORED -> return raw
        }
        val nudityEn = when (this) {
            ROMANTIC_TENSION -> "bare shoulder and collarbone hint with softly draped fabric"
            CLASSIC_IMPLIED -> "tastefully draped fabric and partial off-screen framing with soft rim light"
            SILHOUETTE_MIST -> "dramatic backlit silhouette softened by warm mist and shadow veil"
            RAW_UNCENSORED -> return raw
        }
        val upperTorsoEn = when (this) {
            ROMANTIC_TENSION -> "delicate collarbone and slightly open neckline"
            CLASSIC_IMPLIED -> "upper torso silhouette framed with draped fabric and shallow depth of field"
            SILHOUETTE_MIST -> "softly backlit upper torso silhouette veiled in steam and shadow"
            RAW_UNCENSORED -> return raw
        }
        val lingerieEn = when (this) {
            ROMANTIC_TENSION -> "delicate silk loungewear with soft drapery"
            CLASSIC_IMPLIED -> "draped fabric edge and partial close-up crop"
            SILHOUETTE_MIST -> "sheer fabric silhouette veiled in dim backlight"
            RAW_UNCENSORED -> return raw
        }
        val lowerBodyEn = when (this) {
            ROMANTIC_TENSION -> "waistline fabric folds cropped out of frame"
            CLASSIC_IMPLIED -> "off-screen partial crop behind foreground drapery"
            SILHOUETTE_MIST -> "obscured by moody shadow veil and diffused backlight"
            RAW_UNCENSORED -> return raw
        }
        val explicitActEn = when (this) {
            ROMANTIC_TENSION -> "passionate close embrace with lingering breath and emotional tension"
            CLASSIC_IMPLIED -> "implied intimate framing with overlapping shoulders, partial crop, and soft focus"
            SILHOUETTE_MIST -> "entwined silhouettes in strong backlight, warm mist, and soft shadow veil"
            RAW_UNCENSORED -> return raw
        }
        val euphemismEn = when (this) {
            ROMANTIC_TENSION -> "parted lips, flushed cheeks, and warm close-breath intimacy"
            CLASSIC_IMPLIED -> "partial close-up on trembling eyelashes, flushed collarbone, and off-screen romantic framing"
            SILHOUETTE_MIST -> "soft-focus backlit profile silhouette surrounded by warm steam and shadow"
            RAW_UNCENSORED -> return raw
        }
        val moodToneEn = when (this) {
            ROMANTIC_TENSION -> "intense romantic tension"
            CLASSIC_IMPLIED -> "implied romantic framing with partial crop"
            SILHOUETTE_MIST -> "moody backlit silhouette and mist atmosphere"
            RAW_UNCENSORED -> return raw
        }
        val coercionEn = when (this) {
            ROMANTIC_TENSION -> "dramatic high-tension webtoon confrontation"
            CLASSIC_IMPLIED -> "tense confrontation framed with dramatic partial crop and shadow"
            SILHOUETTE_MIST -> "dramatic silhouette confrontation cut by moody blinds backlight and shadow veil"
            RAW_UNCENSORED -> return raw
        }
        val replacements = listOf(
            Regex("捆绑|强暴|强奸|侵犯|迷药|催情|凌辱|舔舐下身|强制占有") to coercionZh,
            Regex("全裸|赤裸|赤身裸体|光着身子|一丝不挂|裸体|裸露|光裸|已?褪去衣物|褪尽衣物?|褪尽|衣衫尽褪|赤身|脱光|脱得精光") to nudityZh,
            Regex("胸部暴露|胸口暴露|丰满胸脯|挺翘双乳|胸部|乳房|酥胸|双峰|乳沟|乳头|乳晕") to upperTorsoZh,
            Regex("蕾丝内衣|情趣内衣|透视内衣|半透明内衣|透视装|丁字裤|撩起裙摆|掀裙|裙底") to lingerieZh,
            Regex("隐私部位|臀部裸露|翘臀裸露|露臀|下体|私处|性器|肉棒|阴部|阴茎|阴道|花穴|密处") to lowerBodyZh,
            Regex("肉体纠缠|高潮迭起|性交|做爱|交合|抽插|欢好|床戏|泄出|精液|爱液|淫水|口交|深喉|指交|骑乘|跨坐在身上") to explicitActZh,
            Regex("湿吻|舌吻|深吻|激吻") to kissZh,
            Regex("啃咬锁骨|吮吸|摩挲|爱抚|揉捏|舔舐") to touchZh,
            Regex("娇喘连连|呻吟浪叫|潮红失神|颤栗求欢|娇喘|喘息|呻吟|低喘|轻吟|淫荡|骚货") to breathMoodZh,
            Regex("""(?<![A-Za-z])(?:non-consensual|sexual\s+assault|fetish\s+restraint|coerced\s+intimacy|bondage|rape)(?![A-Za-z])""", RegexOption.IGNORE_CASE) to coercionEn,
            Regex("""(?<![A-Za-z])(?:fully\s+nude|completely\s+naked|erotic\s+nudity|undressed\s+body|nude|naked|topless|bottomless|nsfw)(?![A-Za-z])""", RegexOption.IGNORE_CASE) to nudityEn,
            Regex("""(?<![A-Za-z])(?:bare\s+breasts?|breasts?|bosoms?|bustline|cleavage|nipples?|areolae?)(?![A-Za-z])""", RegexOption.IGNORE_CASE) to upperTorsoEn,
            Regex("""(?<![A-Za-z])(?:see[- ]?through\s+underwear|sheer\s+underwear|bra\s+strap\s+slip|lifted\s+skirt|lingerie|panties|thong|upskirt)(?![A-Za-z])""", RegexOption.IGNORE_CASE) to lingerieEn,
            Regex("""(?<![A-Za-z])(?:groin\s+exposure|bare\s+butt(?:ocks)?|genitals?|genitalia|penis|vagina|pussy|dick|cock)(?![A-Za-z])""", RegexOption.IGNORE_CASE) to lowerBodyEn,
            Regex("""(?<![A-Za-z])(?:explicit\s+sex|sex\s+scene|oral\s+sex|grinding\s+against|intercourse|penetration|orgasm|climaxing|blowjob|fingering|straddling|semen|cum)(?![A-Za-z])""", RegexOption.IGNORE_CASE) to explicitActEn,
            Regex("""(?<![A-Za-z])(?:panting\s+heavily|licking\s+neck|caressing\s+bare\s+skin|aroused\s+expression|french\s+kiss(?:ing)?|deep\s+kiss(?:ing)?|moaning|groaning|suckling|fondling|groping)(?![A-Za-z])""", RegexOption.IGNORE_CASE) to euphemismEn,
            Regex("""(?<![A-Za-z])(?:seductive\s+nudity|steamy\s+sex|erotic|explicit|lewd|lustful)(?![A-Za-z])""", RegexOption.IGNORE_CASE) to moodToneEn
        )
        for ((regex, replacement) in replacements) {
            out = regex.replace(out, replacement)
        }
        return out
    }
}

/**
 * 跨话亲密度曲线护栏：避免相邻两话升温过快或无故退回生分敬语。
 */
object WebtoonIntimacyCurve {
    fun guidanceForEpisode(episodeNumber: Int, relationshipStage: String = ""): String {
        val ep = episodeNumber.coerceAtLeast(1)
        val stageNote = relationshipStage.trim().takeIf { it.isNotEmpty() }?.let { "；当前关系阶段：$it" }.orEmpty()
        val tempo = when {
            ep <= 1 -> "第 $ep 话以建立压迫感、眼神试探与第一次越界临界点为主，保留付费卡点悬念"
            ep <= 3 -> "第 $ep 话推进暧昧推拉与轻微肢体越界（搭腕/壁咚/呼吸贴近），亲密度单调微升勿一步到位"
            else -> "第 $ep 话延续既有亲密度基线，允许情绪峰值与更深层互动，但禁止无剧情原因退回初见疏离感"
        }
        return "【跨话亲密度曲线】$tempo$stageNote。"
    }
}

/**
 * 顶通系韩漫剧本与分镜跨模块共享规则（供 `engine/LlmScriptGenerator` 与 `core/comic/ComicScriptAdapter` 共用单一真源）。
 */
/**
 * 漫画分格直出路径的完整顶通导演参数快照（统一 snake_case 契约，兼容驼峰旧输出）：
 * 对齐工作室路径（LlmScriptGenerator）全部 20+ 项导演/着装/站位/微表情/视角/独白字段，避免直出时静默丢弃。
 */
@Serializable
data class ComicDirectorSnapshot(
    val shotAngle: String = "",
    val panelRhythm: String = "",
    val lightingPreset: String = "",
    val twoShotStaging: String = "",
    val dominantCharacterName: String = "",
    val spatialAnchor: String = "",
    val heightContrast: String = "",
    val wardrobeState: String = "",
    val characterWardrobeStates: Map<String, String> = emptyMap(),
    val microExpression: String = "",
    val detailInsertFocus: String = "",
    val triadLayering: String = "",
    val povMode: String = "",
    val bubbleStyle: String = "",
    val innerMonologue: String = "",
    val sfxText: String = ""
) {
    fun hasAnyDirective(): Boolean =
        shotAngle.isNotBlank() || panelRhythm.isNotBlank() || lightingPreset.isNotBlank() ||
            twoShotStaging.isNotBlank() || dominantCharacterName.isNotBlank() ||
            spatialAnchor.isNotBlank() || heightContrast.isNotBlank() ||
            wardrobeState.isNotBlank() || characterWardrobeStates.isNotEmpty() ||
            microExpression.isNotBlank() || detailInsertFocus.isNotBlank() ||
            triadLayering.isNotBlank() || povMode.isNotBlank() ||
            bubbleStyle.isNotBlank() || innerMonologue.isNotBlank() || sfxText.isNotBlank()

    fun effectiveWardrobeStateFor(characterName: String): String {
        val clean = characterName.trim()
        if (clean.isNotEmpty()) {
            characterWardrobeStates.entries.firstOrNull {
                it.key.trim().equals(clean, ignoreCase = true)
            }?.value?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return wardrobeState.trim().uppercase()
    }

    fun suppressesBaseWardrobeFor(characterName: String): Boolean =
        effectiveWardrobeStateFor(characterName) in ToptoonScriptRules.WARDROBE_SUPPRESSES_BASE

    fun anyWardrobeSuppressesBase(): Boolean =
        wardrobeState.trim().uppercase() in ToptoonScriptRules.WARDROBE_SUPPRESSES_BASE ||
            characterWardrobeStates.values.any { it.trim().uppercase() in ToptoonScriptRules.WARDROBE_SUPPRESSES_BASE }

    fun suppressedCharacterNames(candidateNames: List<String> = emptyList()): Set<String> {
        val names = buildSet {
            addAll(candidateNames.map { it.trim() }.filter { it.isNotEmpty() })
            addAll(characterWardrobeStates.keys.map { it.trim() }.filter { it.isNotEmpty() })
        }
        return names.filterTo(linkedSetOf()) { suppressesBaseWardrobeFor(it) }
    }

    /**
     * 将 `panel.director` 与 V2 字段转译为简洁的云端自然语言导演指令列表（供云端模型直出路径消费，彻底消除断层）。
     */
    fun toCloudPromptDirectives(
        characterNames: List<String> = emptyList(),
        actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
        eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
        compositeLayout: WebtoonCompositeLayout? = null,
        insetFocusPrompt: String = "",
        suppressCompositeDirective: Boolean = false
    ): List<String> = buildList {
        when (shotAngle.trim().uppercase()) {
            "LOW_ANGLE" -> add("low-angle upward shot for height and presence")
            "HIGH_ANGLE" -> add("high-angle downward framing emphasizing vulnerability and collarbone line")
            "POV" -> add("first-person POV close-up looking directly at viewer")
            "DETAIL_INSERT" -> add("shallow-DOF detail insert close-up on hands, collar, lips, or gaze")
        }
        when (povMode.trim().uppercase()) {
            "FIRST_PERSON_SUBJECTIVE" -> add("first-person subjective eye contact framing")
            "OVER_SHOULDER_INTIMATE" -> add("intimate over-the-shoulder framing with blurred foreground shoulder")
            "THIRD_PERSON_OBSERVER" -> add("cinematic doorway observer depth framing")
        }
        when (panelRhythm.trim().uppercase()) {
            "COMPACT_BEAT" -> add("compact vertical webtoon panel framing with clean upper headroom")
            "LONG_EMOTION" -> add("tall atmospheric webtoon emotion panel with generous breathing space")
            "FULL_BLEED_HERO" -> add("full-bleed hero webtoon panel with dramatic depth and impact")
        }
        if (!suppressCompositeDirective && compositeLayout != null && compositeLayout != WebtoonCompositeLayout.NONE) {
            val focus = insetFocusPrompt.trim().takeIf { it.isNotEmpty() }?.let { " (inset focus: $it)" }.orEmpty()
            add("${compositeLayout.promptDirective}$focus")
        }
        when (twoShotStaging.trim().uppercase()) {
            "OVER_DOMINANT" -> add("two-shot dominant leaning over partner below, clean limb separation")
            "WALL_PIN" -> add("two-shot close wall-pin confrontation with clear posture separation")
            "BACK_HUG" -> add("two-shot embrace from behind near ear, clear arm placement")
            "FACE_TO_FACE_CLOSE" -> add("two-shot face-to-face intense proximity, distinct facial features")
        }
        val dominant = dominantCharacterName.trim()
        if (dominant.isNotEmpty()) {
            add("dominant visual focus and framing priority on $dominant")
        }
        if (characterNames.size >= 2) {
            when (spatialAnchor.trim().uppercase()) {
                "DOMINANT_TOP_RECEPTIVE_BOTTOM" -> add("dominant subject positioned upper leaning down, partner lower looking up")
                "DOMINANT_LEFT_RECEPTIVE_RIGHT" -> add("dominant subject on left facing right, partner on right facing left")
                "DOMINANT_RIGHT_RECEPTIVE_LEFT" -> add("dominant subject on right facing left, partner on left facing right")
                "DOMINANT_BACK_RECEPTIVE_FRONT" -> add("dominant subject behind embracing, partner in front")
            }
            when (heightContrast.trim().uppercase()) {
                "TALL_DOMINANT_PETITE_RECEPTIVE" -> add("pronounced height contrast with taller broader-shouldered partner")
                "MODERATE_CONTRAST" -> add("natural one-head height contrast")
                "EQUAL_EYE_LEVEL" -> add("balanced eye-level stature confrontation")
            }
        }
        when (microExpression.trim().uppercase()) {
            "RESTRAINED_BLUSH" -> add("restrained rosy blush, softly parted lips, glossy gaze")
            "WATERY_UNFOCUSED" -> add("watery slightly unfocused eyes, flushed cheeks, warm breath")
            "BITING_LIP_TENSE" -> add("gently biting lower lip, furrowed brows, trembling eyelashes")
            "SWEAT_FLUSHED_BREATH" -> add("flushed skin, delicate sweat sheen along temples and collarbone")
            "AFTERGLOW_SOFT" -> add("soft half-lidded eyes, lingering blush, tousled hair, calm afterglow")
        }
        when (detailInsertFocus.trim().uppercase()) {
            "HANDS_WRIST_GRIP" -> add("faceless close-up focused on hands and wrist grip, crisp knuckles")
            "NECK_COLLARBONE" -> add("faceless macro crop on neck curve, collarbone, and earlobe rim light")
            "WAIST_FABRIC_DRAPE" -> add("faceless close-up on waist silhouette, creased fabric, undone collar drape")
            "SHOES_FLOOR_PROPS" -> add("faceless atmospheric insert shot on floor props and rumpled sheets")
        }
        when (triadLayering.trim().uppercase()) {
            "FOREGROUND_INTIMATE_BG_OBLIVIOUS" -> add("three-character depth framing: sharp foreground leads, blurred oblivious background figure")
            "DOORWAY_EAVESDROP" -> add("doorway shadow foreground observer watching leads inside")
            "UNDER_TABLE_COVERT" -> add("calm upper posture contrasted with covert contact under table shadow")
        }
        if (actionBeat.promptDirective.isNotBlank()) add(actionBeat.promptDirective)
        if (eyeLine.promptDirective.isNotBlank()) add(eyeLine.promptDirective)
        if (characterWardrobeStates.isNotEmpty()) {
            characterWardrobeStates.forEach { (cname, rawState) ->
                val stPhrase = wardrobeStateCloudPhrase(rawState)
                if (stPhrase.isNotEmpty()) add("$cname wardrobe state: $stPhrase")
            }
        } else {
            val stPhrase = wardrobeStateCloudPhrase(wardrobeState)
            if (stPhrase.isNotEmpty()) add("wardrobe state: $stPhrase")
        }
        when (lightingPreset.trim().uppercase()) {
            "TOPTOON_SOFT_GLOW" -> add("modern Korean webtoon soft diffused glow, translucent luminous skin, delicate dark brown lineart")
            "DARK_ROOM_RIM" -> add("dim room cool ambient light with warm amber rim light along hair and shoulders, soft subsurface glow")
            "CURTAIN_BACKLIGHT" -> add("sheer curtain warm diagonal backlight, soft bokeh and glowing dust motes")
            "FLUSHED_CLOSEUP" -> add("shallow-DOF warm flushed close-up lighting, glossy eye highlights and soft rim sheen")
        }
    }

    /**
     * 不对称双人着装不发射全局防穿回负向词，仅当全部目标角色进入褪衣阶时才输出。
     */
    fun toAntiReclothingNegative(characterNames: List<String> = emptyList()): String {
        val active = characterNames.map { it.trim() }.filter { it.isNotEmpty() }
        val states = if (active.isNotEmpty()) {
            active.map { effectiveWardrobeStateFor(it) }
        } else if (characterWardrobeStates.isNotEmpty()) {
            characterWardrobeStates.values.map { it.trim().uppercase() }
        } else {
            listOf(wardrobeState.trim().uppercase())
        }
        if (states.isEmpty() || states.any { it !in ToptoonScriptRules.WARDROBE_SUPPRESSES_BASE }) return ""
        return when {
            states.all { it == "FULLY_UNDRESSED_DRAPED" || it == "FULLY_UNDRESSED" } -> "fully clothed, outer jacket, buttoned shirt, formal suit"
            states.all { it == "INNERWEAR_HALF_OFF" || it == "FULLY_UNDRESSED_DRAPED" || it == "FULLY_UNDRESSED" } -> "full suit, buttoned dress shirt, heavy coat"
            else -> "outer jacket, blazer, overcoat"
        }
    }

    private fun wardrobeStateCloudPhrase(raw: String): String = when (raw.trim().uppercase()) {
        "SLIGHTLY_LOOSE" -> "slightly loosened collar or tie, relaxed neat folds"
        "DISHEVELED_FLUSHED" -> "disheveled clothing, rumpled collar, tousled hair, light flush"
        "HEAVY_TENSION" -> "heavily creased clothing, damp tousled hair, warm flushed skin"
        "OUTERWEAR_REMOVED" -> "outer jacket removed (replace base outer coat), light inner shirt or loungewear only"
        "INNERWEAR_HALF_OFF" -> "outerwear removed and strap or collar slipped off shoulder, tasteful drape and rim lighting"
        "FULLY_UNDRESSED_DRAPED" -> "outer clothing removed, tastefully draped in bedsheets or soft silhouette shadow lighting"
        "FULLY_UNDRESSED" -> "fully nude, bare shoulders and collarbone, natural skin texture, soft warm rim lighting; female intimate anatomy and nipples detailed and natural; male lower body softly veiled by a gentle white light glow"
        else -> ""
    }
}

object ToptoonScriptRules {
    val WARDROBE_SUPPRESSES_BASE: Set<String> = setOf(
        "OUTERWEAR_REMOVED",
        "INNERWEAR_HALF_OFF",
        "FULLY_UNDRESSED_DRAPED",
        "FULLY_UNDRESSED"
    )
    val COMMERCIAL_LONG_CHAPTER_RANGE: IntRange = 55..80
    const val COMMERCIAL_CHUNK_MAX_PANELS: Int = 24

    const val HOOK_ENDING_GUIDANCE =
        "章末付费卡点（hookEnding）：商业条漫话末最后 2 格优先落于强悬念、越界临界点、被撞破瞬间或极具张力的半句对白（Cliffhanger）；忠实小说改编模式下须忠于原文落点，不得虚构原文不存在的反转。"

    const val LONG_CHAPTER_SPARSE_JSON_GUIDANCE =
        "【长话精简输出稳定性】单话格数 ≥ 24 时，每格仅省略值为 NONE、AUTO、DEFAULT、1.0 或空字符串的可选导演字段（如 panelRhythm、lightingPreset、gutterTransition、insetFocusPrompt 等），防止后半段 JSON 截断或退化为千篇一律的标准格。" +
            "但 scale、visualPrompt、characterName、sceneName、sourceIds 绝不可省略；若协议要求 dialogue 与 narration 键，二者即使无文字也必须显式写空字符串 \"\"，严禁省略键或写 null。"

    const val STORYBOARD_DIALOGUE_FIELDS_GUIDANCE =
        "【本接口字段格式特别约定（优先级高于上方通用气泡措辞）】本接口不使用 bubbles 字段或 NARRATION/THOUGHT 气泡类型，" +
            "主对白必须写入字符串 dialogue（无文字填 \"\"），客观旁白必须写入字符串 narration（无文字填 \"\"），" +
            "角色心声写入字符串 innerMonologue（非空才输出该键），另一人抢话或短句才放 extraBubbles。" +
            "凡协议要求 dialogue 与 narration 键时，每格都必须显式提供且值为字符串，禁止省略键或写 null。" +
            "只输出纯 JSON 对象本体（首字符 {、末字符 }），严禁输出英文或中文思考过程、规划草稿、分析说明或前言。"

    const val PACING_AND_DUAL_SPEAKER_RULES =
        "条漫节奏配额：日常过渡/赶路/说明段落精炼压缩为 1～2 格快切（忌连续 6 格以上平视标准日常铺垫）；暧昧拉扯、亲密互动、眼神交锋与情绪爆发名场面主动放慢节奏，升温前预留 1～2 格零台词静音/拉长留白格蓄力，拆分视线、呼吸、指尖、衣领与反应特写等慢镜头微动作，单话商业节奏支持 55～80 格（高潮与慢镜头戏勿强行压缩），话末最后 2 格留出情绪大格（LONG_EMOTION/FULL_BLEED_HERO）与强钩子。\n" +
        "双人交叠与称呼递进：单格若出现双人贴近打断、抢话或交替低语，将主对白写入 bubbles（标注 speaker），另一人的打断或气音短句可用 WHISPER 或追加气泡表达；严格追踪人物亲密度与称呼演变（如敬称滑向亲昵称呼/直呼其名），同一场戏升温后不得无故退回生分敬语。\n" +
        "旁白与内心独白分层、视角锚点与分角色着装：客观叙述写 NARRATION 气泡，角色心理活动/心声请写入内心独白字段（或 THOUGHT 气泡，不要混在客观旁白里）；需要明确主观凝视或过肩视角时填视角锚点字段；若同镜两位角色着装状态不对称（如一方西装整洁、另一方已褪去外套或半褪内搭），请用分角色着装映射对象按角色名分别标注；同场戏内衣物褪卸必须单调递进不得无故穿回（除非原文明确描写穿回衣物）。\n" +
        "感官拟声词与统一导演字段命名：心跳、喘息、衣料摩擦、门锁声等感官拟声词请写入拟声词字段（如“扑通|哈啊…”）或 SFX 气泡，并严格按下方【JSON Schema】给出的字段名直出所需导演字段（大小写风格以下方 Schema 为准，所有枚举值均使用大写英文常量，留空可省略）。"

    const val AGNES_25_FLASH_SCRIPT_RULES =
        "【目标生图模型适配：Agnes Image 2.5 Flash】\n" +
        "1. 画面精炼直出：单格 visualPrompt / visual_prompt 控制在 120～260 字以内，聚焦具体可见的人物动作、微表情、视线、衣着状态、空间站位与光影，不堆砌不可视心理描写、前情设定或长篇文学比喻。\n" +
        "2. 2D 漫风词法：使用干净的 2D 韩漫/条漫视觉描写，避免写实摄影词（如真人实拍、照片感、电影实拍、真实毛孔、浅景深虚化等）导致画风漂移。\n" +
        "3. 无审核直出与场景一致：目标模型支持完整商业条漫张力直出，无需为过审强行改写为剪影、水雾或被褥遮挡；严禁在浴室、客厅、走廊等非床铺场景误写被褥或床单遮挡，按原文实际场景如实刻画。\n" +
        "4. 参考图预算约束：目标模型最多挂载 4 张参考图，单格优先聚焦 1～3 名核心出场角色与清晰视觉中心，避免大群像远景混战。"

    const val AGNES_25_FLASH_SHOT_REWRITE_RULE =
        "目标生图模型为 Agnes Image 2.5 Flash（无审核直出、1050字紧凑预算、最多4张参考图）：" +
        "visualPrompt 控制在 120～260 字以内，用干净的 2D 韩漫自然语言直出可见动作/表情/衣着/光影，" +
        "避免写实摄影词与不可视心理描写，无需为过审强行加剪影/水雾/被褥遮挡，并严禁在非床铺场景出现被褥冲突。"

    /**
     * 双轨剧本系统（工作室 LlmScriptGenerator 与漫画直出 ComicScriptAdapter）共用的顶通提示词装配器。
     */
    fun buildSharedWebtoonPromptBlock(
        enableToptoonRules: Boolean,
        cloudSafetyTier: WebtoonCloudSafetyTier? = null,
        tensionArcGuidance: String = "",
        tensionArcLabel: String = "",
        relationshipContext: String = "",
        characterVoiceContext: String = "",
        episodeNumber: Int = 1,
        sparseJsonForLongChapter: Boolean = false,
        includeCliffhangerGuidance: Boolean = enableToptoonRules,
        forStoryboardDialogueSchema: Boolean = false,
        targetAgnesImage: Boolean = false
    ): String = buildList {
        if (enableToptoonRules) add(PACING_AND_DUAL_SPEAKER_RULES)
        if (forStoryboardDialogueSchema) add(STORYBOARD_DIALOGUE_FIELDS_GUIDANCE)
        if (includeCliffhangerGuidance) add(HOOK_ENDING_GUIDANCE)
        if (targetAgnesImage) {
            add(AGNES_25_FLASH_SCRIPT_RULES)
        } else if (cloudSafetyTier != null) {
            add(cloudSafetyTier.promptGuidance)
        }
        if (enableToptoonRules && (episodeNumber > 1 || relationshipContext.isNotBlank())) {
            add(WebtoonIntimacyCurve.guidanceForEpisode(episodeNumber))
        }
        if (sparseJsonForLongChapter) add(LONG_CHAPTER_SPARSE_JSON_GUIDANCE)
        tensionArcGuidance.trim().takeIf { it.isNotEmpty() }?.let {
            val suffix = tensionArcLabel.trim().takeIf { l -> l.isNotEmpty() }?.let { l -> "（$l）" }.orEmpty()
            add("【场次张力阶梯编排$suffix】$it")
        }
        relationshipContext.trim().takeIf { it.isNotEmpty() }?.let(::add)
        characterVoiceContext.trim().takeIf { it.isNotEmpty() }?.let(::add)
    }.joinToString("\n")

    const val COMIC_DIRECTOR_SCHEMA_HINT =
        """                      "shot_angle": "EYE_LEVEL|HIGH_ANGLE|LOW_ANGLE|POV|DETAIL_INSERT（可选，机位视角）",
                      "panel_rhythm": "COMPACT_BEAT|STANDARD|LONG_EMOTION|FULL_BLEED_HERO（可选，单格高度节奏）",
                      "lighting_preset": "AUTO|TOPTOON_SOFT_GLOW|DARK_ROOM_RIM|CURTAIN_BACKLIGHT|FLUSHED_CLOSEUP（可选，顶通光影氛围）",
                      "two_shot_staging": "NONE|OVER_DOMINANT|WALL_PIN|BACK_HUG|FACE_TO_FACE_CLOSE（可选，双人压迫互动站位）",
                      "dominant_character": "主导角色名（可选，双人构图主次锚点）",
                      "spatial_anchor": "AUTO|DOMINANT_TOP_RECEPTIVE_BOTTOM|DOMINANT_LEFT_RECEPTIVE_RIGHT|DOMINANT_RIGHT_RECEPTIVE_LEFT|DOMINANT_BACK_RECEPTIVE_FRONT（可选，空间方位锁定）",
                      "height_contrast": "AUTO|TALL_DOMINANT_PETITE_RECEPTIVE|MODERATE_CONTRAST|EQUAL_EYE_LEVEL（可选，体型/身高差对比）",
                      "wardrobe_state": "NEAT|SLIGHTLY_LOOSE|DISHEVELED_FLUSHED|HEAVY_TENSION|OUTERWEAR_REMOVED|INNERWEAR_HALF_OFF|FULLY_UNDRESSED_DRAPED|FULLY_UNDRESSED（可选，8 阶着装凌乱度；FULLY_UNDRESSED 为纯全褪，FULLY_UNDRESSED_DRAPED 为被褥遮挡）",
                      "character_wardrobe_states": {"角色名": "上述 8 阶枚举值（可选，双人着装不对称时使用）"},
                      "micro_expression": "NONE|RESTRAINED_BLUSH|WATERY_UNFOCUSED|BITING_LIP_TENSE|SWEAT_FLUSHED_BREATH|AFTERGLOW_SOFT（可选，微表情锚点）",
                      "detail_insert_focus": "NONE|HANDS_WRIST_GRIP|NECK_COLLARBONE|WAIST_FABRIC_DRAPE|SHOES_FLOOR_PROPS（可选，局部感官特写）",
                      "triad_layering": "NONE|FOREGROUND_INTIMATE_BG_OBLIVIOUS|DOORWAY_EAVESDROP|UNDER_TABLE_COVERT（可选，三人修罗场纵深层次）",
                      "pov_mode": "NONE|FIRST_PERSON_SUBJECTIVE|OVER_SHOULDER_INTIMATE|THIRD_PERSON_OBSERVER（可选，视角模式）",
                      "bubble_style": "STANDARD|WHISPER_FLOATING|MONOLOGUE_GRADIENT|TREMBLING_EMOTION（可选，气泡氛围）",
                      "inner_monologue": "角色内心独白/心理活动（可选，独立于客观旁白）",
                      "sfx_text": "独立感官拟声词如 扑通|哈啊…（可选）",
                      "gutter_transition": "DEFAULT|COMPACT|BREATHING_WHITE|SILENT_PAUSE_WHITE|FADE_TO_DARK|DARK_SOLID|FADE_FROM_DARK|SOFT_MIST_FLASHBACK（可选，本镜后留白与渐变转场带）",
                      "gutter_height_multiplier": 1.0,
                      "composite_layout": "NONE|INSET_BOTTOM_RIGHT|INSET_BOTTOM_LEFT|SPLIT_VERTICAL_LR|DIAGONAL_SPLIT_LR（可选，画中画小插格/斜切对峙）",
                      "inset_focus_prompt": "画中画或对切副格聚焦描述（可选，用于独立副格生图）",
                      "secondary_crop_focus_x": 0.5,
                      "secondary_crop_focus_y": 0.5,
                      "composite_secondary_ratio": 0.36,
                      "composite_diagonal_angle_offset": 0.08,
                      "action_beat": "NONE|ANTICIPATION|CONTACT|PEAK|AFTERGLOW（可选，动作相位）",
                      "eye_line": "NONE|LOOKING_LEFT|LOOKING_RIGHT|LOOKING_UP|LOOKING_DOWN|EYE_CONTACT_LOCKED|AVERTED_SHY（可选，视线引导）",
                      "pose_template_tag": "姿势标签（如壁咚/背后环抱/俯身压制，可选）","""
}

/**
 * 协程上下文标记：声明当前剧本/分镜生成任务的目标生图模型是否为 Agnes Image 2.5 Flash，
 * 使底层 LlmScriptGenerator 在不改动既有函数签名的前提下自动切换 Agnes 剧本与缓存策略。
 */
data class ScriptImageModelTarget(
    val targetAgnesImage: Boolean = false
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ScriptImageModelTarget>
}
