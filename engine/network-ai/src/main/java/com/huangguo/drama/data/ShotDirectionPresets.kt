package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicSfxFont
import com.huangguo.drama.domain.model.PromptDirectiveSpec
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.ComfyUiLoraEntry
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.serialization.Serializable

/**
 * 顶通系韩漫防跑偏负向词：抑制日漫平涂、粗黑线稿、低幼比例、塑料3D、真人实拍与脏污暗部。
 */
const val TOPTOON_ANTI_DRIFT_NEGATIVE =
    "廉价日漫平涂赛璐璐, 粗黑死板外轮廓线, 低幼Q版大头比例, 塑料感3D建模, 真人实拍照片感, 僵硬站桩姿势, 五官崩坏, 眼距过宽, 过度曝光死白, 脏污暗部噪点, 网点纸黑白漫画"

/**
 * 单镜机位角度标签。默认平视不额外注入冗余词，避免干扰常规分镜。
 */
@Serializable
enum class ShotCameraAngle(
    val label: String,
    val promptDirective: String
) {
    EYE_LEVEL(
        label = "平视",
        promptDirective = ""
    ),
    LOW_ANGLE(
        label = "仰拍",
        promptDirective = "低角度仰拍机位，镜头自下而上微仰，拉长人物身形比例与气场压迫感，突出下颌线与居高临下的眼神张力"
    ),
    HIGH_ANGLE(
        label = "俯拍",
        promptDirective = "高角度俯拍机位，镜头自上而下俯视，呈现人物被包围或仰望的脆弱感与空间纵深，突出仰视眼神与锁骨肩颈线条"
    ),
    POV(
        label = "主观POV",
        promptDirective = "第一人称主观POV视角，近距离贴近视线高度，主体正视镜头产生强烈眼神交互与沉浸代入感，前景边缘可带轻微虚化"
    ),
    DETAIL_INSERT(
        label = "局部特写",
        promptDirective = "无脸局部插入特写，浅景深聚焦画面关键细节（如手部动作、衣角褶皱或道具局部），弱化背景并避免自动拉远景别"
    )
}

/**
 * 竖屏条漫格高与阅读节奏标签。同时驱动生图构图提示词、条漫预演留白与成稿导出间距。
 */
@Serializable
enum class WebtoonPanelRhythm(
    val label: String,
    val shortBadge: String,
    val promptDirective: String,
    val stripGutterMultiplier: Float = 1.0f,
    val fullBleed: Boolean = false
) {
    STANDARD(
        label = "标准竖格",
        shortBadge = "标准格",
        promptDirective = "",
        stripGutterMultiplier = 1.0f,
        fullBleed = false
    ),
    COMPACT_BEAT(
        label = "紧凑对话格",
        shortBadge = "紧凑格",
        promptDirective = "条漫紧凑快节奏分格构图，主体居中偏下紧凑排布，顶部预留干净对白气泡留白区，信息直给利落",
        stripGutterMultiplier = 0.55f,
        fullBleed = false
    ),
    LONG_EMOTION(
        label = "情绪长格",
        shortBadge = "情绪长格",
        promptDirective = "条漫纵向延伸情绪长格构图，上下保留舒展的呼吸留白与渐变光影过渡，引导读者竖屏下滑放慢节奏感受氛围",
        stripGutterMultiplier = 2.8f,
        fullBleed = false
    ),
    FULL_BLEED_HERO(
        label = "跨屏出血大格",
        shortBadge = "跨屏大格",
        promptDirective = "条漫高潮跨屏出血大格构图，满幅视觉冲击与纵深透视，弱化边框束缚，高密度刻画核心人物神态与光影层次",
        stripGutterMultiplier = 1.8f,
        fullBleed = true
    )
}

/**
 * 顶通系现代韩漫光影与防跑偏预设。
 */
@Serializable
enum class WebtoonLightingPreset(
    override val label: String,
    val shortBadge: String,
    val positiveDirective: String,
    val antiDriftNegativeTokens: String
) : PromptDirectiveSpec {
    AUTO(
        label = "跟随场景",
        shortBadge = "默认光影",
        positiveDirective = "",
        antiDriftNegativeTokens = ""
    ),
    TOPTOON_SOFT_GLOW(
        label = "顶通柔光氛围",
        shortBadge = "顶通柔光",
        positiveDirective = "现代韩漫顶通系精细半写实画风，通透柔光空气感晕染，细腻肤质冷暖过渡与微润高光，精致修长成年人物比例，清晰纤细的深棕柔色线稿与丝滑发丝光泽",
        antiDriftNegativeTokens = TOPTOON_ANTI_DRIFT_NEGATIVE
    ),
    DARK_ROOM_RIM(
        label = "暗室冷暖逆光",
        shortBadge = "暗室逆光",
        positiveDirective = "现代韩漫顶通系暗室氛围布光，门缝或窗外透入冷青蓝环境微光，室内暖橘台灯侧逆光勾勒发丝与肩颈轮廓，高对比度暗部通透不死黑，皮肤保留柔和次表面散射与细腻光晕",
        antiDriftNegativeTokens = TOPTOON_ANTI_DRIFT_NEGATIVE
    ),
    CURTAIN_BACKLIGHT(
        label = "窗帘斜射柔光",
        shortBadge = "窗帘斜光",
        positiveDirective = "现代韩漫顶通系午后窗帘透光氛围，轻纱窗帘滤出暖白斜射丁达尔光斑，空气中浮动柔和光尘与柔焦散景，肌肤边缘泛起细腻暖色逆光晕染",
        antiDriftNegativeTokens = TOPTOON_ANTI_DRIFT_NEGATIVE
    ),
    FLUSHED_CLOSEUP(
        label = "微红柔焦特写",
        shortBadge = "微红特写",
        positiveDirective = "现代韩漫顶通系情绪张力特写光影，浅景深柔焦虚化背景，精细刻画双眸水光折射、微乱碎发、双颊与耳尖自然绯红红晕及锁骨微汗光泽，柔和漫反射凸显肌肤质感",
        antiDriftNegativeTokens = TOPTOON_ANTI_DRIFT_NEGATIVE
    );

    override val promptDirective: String get() = positiveDirective
}

/**
 * 双人亲密与压迫感空间构图标签，强化上下位/近距肢体层次，减少肢体穿模与手指融合。
 */
@Serializable
enum class TwoShotStaging(
    val label: String,
    val shortBadge: String,
    val promptDirective: String
) {
    NONE(
        label = "默认站位",
        shortBadge = "默认互动",
        promptDirective = ""
    ),
    OVER_DOMINANT(
        label = "上下位俯身压迫",
        shortBadge = "上下位压迫",
        promptDirective = "双人上下位俯身压迫构图，上位角色自上方俯身笼罩、双臂支撑位置清晰且指节分明，下位角色仰望呈受制张力，严格区分两人躯干与手臂遮挡关系，避免肢体穿模与手指粘连"
    ),
    WALL_PIN(
        label = "壁咚/近距逼近",
        shortBadge = "近距逼近",
        promptDirective = "双人近距离逼近壁咚构图，一方压低重心逼近形成强烈空间压迫感，另一方背靠墙面或床头微抬下颌，前景虚化肩臂与聚焦眼神形成纵深层次，人体比例与肢体清晰分离"
    ),
    BACK_HUG(
        label = "背后环抱贴近",
        shortBadge = "背后环抱",
        promptDirective = "双人背后环抱贴近构图，后方角色下颌轻靠前方角色肩颈耳畔低语，环抱手臂自然绕过腰侧或肩头且手掌指节清晰无穿模，突出颈侧与耳尖情绪张力"
    ),
    FACE_TO_FACE_CLOSE(
        label = "鼻尖相对近距",
        shortBadge = "鼻尖相对",
        promptDirective = "双人极近距离鼻尖相对构图，画面左右微斜切入，唇与鼻尖咫尺之距、双眸精准对焦，呼吸交错氛围浓郁，严格区分两人侧脸轮廓与发色，禁止串脸"
    )
}

/**
 * 角色衣着褪卸与神态微表情渐进状态机（8 阶），支持跨格防自动穿回强约束。
 * 前 4 阶（0..3）保留原枚举名与顺序，兼容历史 settings.json 与默认节奏递进；
 * 后 4 阶（4..7）会自动清空角色基础服饰锚点、变体换装覆盖及连续性服饰状态，防止画回原衣物。
 */
@Serializable
enum class WardrobeDishevelment(
    val label: String,
    val shortBadge: String,
    val promptDirective: String,
    val suppressesBaseWardrobe: Boolean = false,
    val antiReclothingNegativeTokens: String = ""
) {
    NEAT(
        label = "整洁常态",
        shortBadge = "常态仪态",
        promptDirective = ""
    ),
    SLIGHTLY_LOOSE(
        label = "领口微散/微红",
        shortBadge = "领口微散",
        promptDirective = "人物仪态略显松弛，衣领微微敞开或肩带轻滑，几缕碎发散落颊边，双颊与耳尖泛起淡淡红晕"
    ),
    DISHEVELED_FLUSHED(
        label = "衣衫微乱/绯红微汗",
        shortBadge = "衣衫微乱",
        promptDirective = "人物衣衫褶皱微乱、领口松散贴合肌肤，额角与锁骨泛起细腻微汗水光，双颊明显绯红，眼神微迷离带呼吸张力"
    ),
    HEAVY_TENSION(
        label = "发丝凌乱/水光喘息",
        shortBadge = "水光微喘",
        promptDirective = "人物发丝凌乱微湿贴于颈侧，双眸含水光微颤、双颊与耳根绯红晕染，衣褶凌乱紧贴身形轮廓，情绪张力拉满"
    ),
    OUTERWEAR_REMOVED(
        label = "外套/配饰褪去",
        shortBadge = "褪去外套",
        promptDirective = "人物仅保留内层贴身服饰，外层外套与领带/披风已置于一旁背景，肩颈与手臂线条清晰利落",
        suppressesBaseWardrobe = true,
        antiReclothingNegativeTokens = "穿回外套, 完整西装外套, 大衣, 披风, 领带已系好"
    ),
    INNERWEAR_HALF_OFF(
        label = "内衣/半褪状态",
        shortBadge = "半褪内搭",
        promptDirective = "人物仅着贴身内搭且肩带轻滑半褪，以碎发、柔光与构图自然遮挡保持韩漫高级感",
        suppressesBaseWardrobe = true,
        antiReclothingNegativeTokens = "穿回外衣, 完整西装, 扣紧衬衫, 完整连衣裙, 完整礼服, 穿戴整齐"
    ),
    FULLY_UNDRESSED_DRAPED(
        label = "被褥遮挡",
        shortBadge = "被褥遮挡",
        promptDirective = "人物褪去外衣与内搭，以柔软被褥褶皱、床单、水汽雾气或逆光剪影自然遮挡身体关键部位，肩颈与锁骨轮廓裸露，发丝微湿散落肩头",
        suppressesBaseWardrobe = true,
        antiReclothingNegativeTokens = "穿回衣服, 穿戴整齐, 完整西装, 衬衫, 连衣裙, 外套, 礼服, 完整着装"
    ),
    FULLY_UNDRESSED(
        label = "全褪",
        shortBadge = "全褪",
        promptDirective = "人物全身衣物已完全褪去，完全赤裸不着寸缕，女性角色$FULL_UNDRESS_FEMALE_PHRASE，男性角色$FULL_UNDRESS_MALE_PHRASE，肩颈与锁骨自然裸露，肌肤质感细腻真实，柔和光影勾勒身形曲线",
        suppressesBaseWardrobe = true,
        antiReclothingNegativeTokens = "穿回衣服, 穿戴整齐, 完整西装, 衬衫, 连衣裙, 外套, 礼服, 完整着装, 完整内搭"
    );

    companion object {
        /** 女性专属细节文案：刻意不含“男/他/阴茎”等男性线索词，便于按性别独立注入。 */
        const val FULL_UNDRESS_FEMALE_PHRASE = "胸部乳头与乳晕自然真实，下身生理结构清晰自然呈现、绝不光滑留白"

        /** 男性专属下身白光文案：刻意不含“女/她/阴部”等女性线索词，便于按性别独立注入。 */
        const val FULL_UNDRESS_MALE_PHRASE = "下身私密部位以柔和白色圣光自然遮挡覆盖、柔光自然包裹轮廓"

        val TENSION_PROGRESSION: List<WardrobeDishevelment> = listOf(
            NEAT, SLIGHTLY_LOOSE, DISHEVELED_FLUSHED, HEAVY_TENSION
        )
        val FULL_UNDRESS_PROGRESSION: List<WardrobeDishevelment> = entries
    }
}

/**
 * 韩漫氛围对白气泡样式，同时作用于分镜页「条漫预演」与漫画成稿导出。
 */
@Serializable
enum class WebtoonBubbleStyle(
    val label: String,
    val shortBadge: String
) {
    STANDARD("标准对白气泡", "标准气泡"),
    WHISPER_FLOATING("漂浮低语小字", "低语小字"),
    MONOLOGUE_GRADIENT("渐变内心独白", "内心独白"),
    TREMBLING_EMOTION("颤抖情绪气泡", "颤抖气泡")
}

/**
 * AI 拆镜自动打标器：根据分镜景别、画面描述、情绪氛围与项目画风，
 * 自动推断机位角度、条漫格高节奏、顶通光影、双人互动、衣着状态与韩漫气泡样式。
 */
object ShotDirectionAutoTagger {

    private val LOW_ANGLE_REGEX = Regex("仰拍|仰视|居高临下|压迫感|自下而上")
    private val HIGH_ANGLE_REGEX = Regex("俯拍|俯视|俯视着|仰望|跪|躺|蜷缩|自上而下|跨坐")
    private val POV_REGEX = Regex("第一人称|主观视角|\\bPOV\\b|直视镜头|正视镜头", RegexOption.IGNORE_CASE)
    private val DETAIL_REGEX = Regex("""(?:特写|微距|近拍|局部).{0,6}(?:手指|指尖|手腕|衣角|耳尖|锁骨|唇瓣|嘴唇|眼神|瞳孔|汗珠|泪珠)|(?:手指|指尖|手腕|衣角|耳尖|锁骨|唇瓣|嘴唇|眼神|瞳孔|汗珠|泪珠).{0,4}(?:特写|微距|局部)|紧攥衣角|无脸特写|局部插入""")

    private val FULL_BLEED_REGEX = Regex("全景|远景|建立|高潮|震撼|满幅|暴雨|落地窗|冲击")
    private val LONG_EMOTION_REGEX = Regex("沉默|停顿|凝视|呼吸|心跳|余韵|对视|氛围|绯红|颤抖|缓缓|久久")

    private val DARK_ROOM_REGEX = Regex("昏暗|暗室|卧室|门缝|微光|夜|台灯|床|关灯|阴影")
    private val CURTAIN_LIGHT_REGEX = Regex("窗帘|午后|斜射|阳光|窗边|纱帘|晨光")
    private val FLUSHED_REGEX = Regex("绯红|脸红|微红|耳红|汗珠|眼眶|水光|特写|微喘|迷离")
    private val WEBTOON_STYLE_REGEX = Regex("韩漫|顶通|条漫|toptoon|webtoon", RegexOption.IGNORE_CASE)

    private val OVER_DOMINANT_REGEX = Regex("跨坐|压在|俯身|按在|撑在两侧|上方|笼罩")
    private val WALL_PIN_REGEX = Regex("壁咚|抵在墙|按在墙|逼近|退无可退|靠墙")
    private val BACK_HUG_REGEX = Regex("背后|从后|环抱|搂住腰|耳畔|贴在背")
    private val FACE_TO_FACE_REGEX = Regex("鼻尖|咫尺|额头相抵|唇边|四目相对|呼吸交错")

    private val FULLY_UNDRESSED_DRAPED_REGEX = Regex("被褥遮挡|床单遮盖|只盖着被子|被单下|裹着被单|裹着床单|被褥|床单|被单|棉被|盖被子|裹被子")
    private val FULLY_UNDRESSED_REGEX = Regex("全褪|褪尽|赤裸|不着寸缕|一丝不挂")
    private val INNERWEAR_HALF_OFF_REGEX = Regex("内衣|半褪|褪去衬衫|褪去上衣|吊带滑落|贴身内搭|胸衣|衬裙|裸肩|赤膊")
    private val OUTERWEAR_REMOVED_REGEX = Regex("脱下外套|褪下外套|脱掉西装|扔掉外套|外套滑落|解开领带|解开皮带|摘下配饰|褪去配饰")
    private val HEAVY_TENSION_REGEX = Regex("凌乱|微湿|喘息|水光|汗湿|衣衫不整|失神")
    private val DISHEVELED_REGEX = Regex("微乱|绯红|汗珠|松散|滑落|潮红|泛红")
    private val LOOSE_REGEX = Regex("解扣|领口|微红|脸红|发丝微乱|吊带")

    /** 显式穿回/整理衣物的动作关键词，用于阻止粘性褪衣状态误覆盖。 */
    val REDRESS_REGEX = Regex(
        "穿回|穿上|换回|换好衣服|换好衣|整理好衣|整理衣领|穿戴整齐|重新穿上|重新穿回|系好领带|重新系好|裹上外套|披上外套|拉好拉链|拉上拉链|扣好衣扣"
    )

    // 以下微表情/局部特写/动作相位/视线/转场词表只匹配明确关键词，未命中保持 NONE / DEFAULT。
    private val AFTERGLOW_MICRO_REGEX = Regex("余韵慵懒|事后慵懒|事后温存|餍足|半阖眼|慵懒微阖|afterglow", RegexOption.IGNORE_CASE)
    private val BITING_LIP_REGEX = Regex("咬唇|咬住下唇|轻咬下唇|紧咬下唇|咬紧下唇|抿紧下唇|唇瓣紧咬")
    private val SWEAT_BREATH_MICRO_REGEX = Regex("微汗|薄汗|细汗|香汗|汗湿|额角渗汗|鬓角汗珠|汗珠滚落|汗珠沿")
    private val BLUSH_MICRO_REGEX = Regex("耳尖微红|耳尖泛红|耳根微红|耳根泛红|耳根通红|脸颊微红|双颊微红|两颊绯红|双颊绯红|脸颊发烫")
    private val WATERY_MICRO_REGEX = Regex("水光迷离|眼含水光|双眸含水|眸光含水|水雾氤氲|泪眼朦胧|眼神失焦|迷离失神|失神迷离")

    private val FOCUS_HANDS_REGEX = Regex(
        "(?:手部|手指|指尖|手腕|手掌|手背)(?:局部)?特写|特写[^。]{0,4}(?:手腕|手指|指尖)|紧扣手腕特写|攥紧手腕特写"
    )
    private val FOCUS_NECK_REGEX = Regex("(?:颈侧|锁骨|脖颈|颈部|耳垂|后颈)(?:局部)?特写|特写[^。]{0,3}(?:锁骨|颈侧|后颈)")
    private val FOCUS_WAIST_REGEX = Regex("(?:腰线|腰间|衣角|衣料|裙摆|衣摆|领口)(?:局部)?特写|特写[^。]{0,3}(?:腰线|衣角|裙摆)")
    private val FOCUS_PROP_REGEX = Regex("(?:高跟鞋|鞋跟|掉落的鞋|散落的鞋|床单褶皱|地板上的道具|地面道具)(?:局部)?特写")

    private val BEAT_AFTERGLOW_REGEX = Regex("余韵|事后慵懒|事后温存|缓缓平复|喘息渐平|相拥而眠|餍足|afterglow", RegexOption.IGNORE_CASE)
    private val BEAT_PEAK_REGEX = Regex("失控爆发|彻底爆发|情绪爆发|爆发|高潮|失控|巅峰|猛烈冲撞|狠狠撞|撕裂般|强吻|占有")
    private val BEAT_CONTACT_REGEX = Regex(
        "指尖相触|指尖触碰|手指交缠|十指相扣|扣住手腕|握住手腕|攥住手腕|覆上.{0,4}手|掌心相贴|肌肤相触|唇瓣相贴|吻上|亲吻|贴上唇|跌入怀|撞进怀"
    )
    private val BEAT_ANTICIPATION_REGEX = Regex(
        "蓄势|屏息凝神|屏住呼吸|抬手欲|即将落下|悬在半空|伸手欲|俯身逼近|缓缓靠近|一点点逼近|蓄势待发"
    )

    private val EYE_AVERTED_REGEX = Regex("移开视线|别开视线|别过视线|别过脸|撇开视线|错开视线|避开视线|躲开视线|躲闪目光|闪躲眼神|不敢直视|looking away", RegexOption.IGNORE_CASE)
    private val EYE_CONTACT_REGEX = Regex("四目相对|四目相接|目光相接|眼神交汇|直视对方|目光锁定|死死盯着对方|对视")
    private val EYE_LEFT_REGEX = Regex("望向左侧|看向左侧|朝左看|向左看|目光向左|视线向左|偏头向左|looking left", RegexOption.IGNORE_CASE)
    private val EYE_RIGHT_REGEX = Regex("望向右侧|看向右侧|朝右看|向右看|目光向右|视线向右|偏头向右|looking right", RegexOption.IGNORE_CASE)
    private val EYE_UP_REGEX = Regex("抬眸|抬眼望|抬眼看|抬头望|抬头看|仰起脸|向上望去|looking up", RegexOption.IGNORE_CASE)
    private val EYE_DOWN_REGEX = Regex("垂眸|低眸|垂下眼帘|垂下眼|低头看|低下头|垂眼看|向下看去|目光下垂|looking down", RegexOption.IGNORE_CASE)

    private val GUTTER_FLASHBACK_REGEX = Regex("闪回|回忆切入|切入回忆|往事浮现|记忆闪回")
    private val GUTTER_DARK_SOLID_REGEX = Regex("纯黑暗场|黑场切出|纯黑格|全黑画面")
    private val GUTTER_FADE_DARK_REGEX = Regex("渐暗|暗场|画面变暗|灯光熄灭|熄灯转场|白转黑")
    private val GUTTER_FADE_LIGHT_REGEX = Regex("渐亮|由暗转亮|黑转白|晨光渐亮|从黑暗中亮起")
    private val GUTTER_SILENT_PAUSE_REGEX = Regex("静默留白|长静默|死一般寂静|空气凝固|屏息静默")
    private val GUTTER_BREATHING_WHITE_REGEX = Regex("留白转场|呼吸留白|拉长留白|缓缓拉白")

    private val WHISPER_REGEX = Regex("低语|轻声|呢喃|耳语|气音|小声|哈…|呼…|嗯…")
    private val TREMBLING_REGEX = Regex("颤|抖|哽咽|哭腔|不要|住手|求|惊呼|喘")

    fun inferForShot(
        shot: StoryboardShot,
        projectVisualStyle: String = ""
    ): ShotImageSettings {
        val text = "${shot.visualPrompt} ${shot.emotionMood}"
        val fullText = "$text ${shot.dialogue} ${shot.narration}"

        val cameraAngle = when {
            POV_REGEX.containsMatchIn(text) -> ShotCameraAngle.POV
            shot.scale == ShotScale.ECU || DETAIL_REGEX.containsMatchIn(text) -> ShotCameraAngle.DETAIL_INSERT
            HIGH_ANGLE_REGEX.containsMatchIn(text) -> ShotCameraAngle.HIGH_ANGLE
            LOW_ANGLE_REGEX.containsMatchIn(text) -> ShotCameraAngle.LOW_ANGLE
            else -> ShotCameraAngle.EYE_LEVEL
        }

        val panelRhythm = when {
            shot.scale == ShotScale.WS && FULL_BLEED_REGEX.containsMatchIn(text) -> WebtoonPanelRhythm.FULL_BLEED_HERO
            shot.scale == ShotScale.ECU || LONG_EMOTION_REGEX.containsMatchIn(text) ||
                (shot.dialogue.isBlank() && shot.narration.isNotBlank()) -> WebtoonPanelRhythm.LONG_EMOTION
            shot.dialogue.isNotBlank() && shot.dialogue.length <= 36 -> WebtoonPanelRhythm.COMPACT_BEAT
            else -> WebtoonPanelRhythm.STANDARD
        }

        val isWebtoonProject = WEBTOON_STYLE_REGEX.containsMatchIn(projectVisualStyle) ||
            WEBTOON_STYLE_REGEX.containsMatchIn(text)
        val lightingPreset = when {
            CURTAIN_LIGHT_REGEX.containsMatchIn(text) -> WebtoonLightingPreset.CURTAIN_BACKLIGHT
            DARK_ROOM_REGEX.containsMatchIn(text) -> WebtoonLightingPreset.DARK_ROOM_RIM
            (shot.scale == ShotScale.CU || shot.scale == ShotScale.ECU) && FLUSHED_REGEX.containsMatchIn(text) ->
                WebtoonLightingPreset.FLUSHED_CLOSEUP
            isWebtoonProject -> WebtoonLightingPreset.TOPTOON_SOFT_GLOW
            else -> WebtoonLightingPreset.AUTO
        }

        val twoShotStaging = if (shot.characterIds.size >= 2 || OVER_DOMINANT_REGEX.containsMatchIn(text)) {
            when {
                OVER_DOMINANT_REGEX.containsMatchIn(text) -> TwoShotStaging.OVER_DOMINANT
                WALL_PIN_REGEX.containsMatchIn(text) -> TwoShotStaging.WALL_PIN
                BACK_HUG_REGEX.containsMatchIn(text) -> TwoShotStaging.BACK_HUG
                FACE_TO_FACE_REGEX.containsMatchIn(text) -> TwoShotStaging.FACE_TO_FACE_CLOSE
                else -> TwoShotStaging.NONE
            }
        } else {
            TwoShotStaging.NONE
        }

        val wardrobeState = when {
            FULLY_UNDRESSED_DRAPED_REGEX.containsMatchIn(text) -> WardrobeDishevelment.FULLY_UNDRESSED_DRAPED
            FULLY_UNDRESSED_REGEX.containsMatchIn(text) -> WardrobeDishevelment.FULLY_UNDRESSED
            INNERWEAR_HALF_OFF_REGEX.containsMatchIn(text) -> WardrobeDishevelment.INNERWEAR_HALF_OFF
            OUTERWEAR_REMOVED_REGEX.containsMatchIn(text) -> WardrobeDishevelment.OUTERWEAR_REMOVED
            HEAVY_TENSION_REGEX.containsMatchIn(text) -> WardrobeDishevelment.HEAVY_TENSION
            DISHEVELED_REGEX.containsMatchIn(text) -> WardrobeDishevelment.DISHEVELED_FLUSHED
            LOOSE_REGEX.containsMatchIn(text) -> WardrobeDishevelment.SLIGHTLY_LOOSE
            else -> WardrobeDishevelment.NEAT
        }

        val bubbleStyle = when {
            shot.dialogue.isBlank() && shot.narration.isNotBlank() -> WebtoonBubbleStyle.MONOLOGUE_GRADIENT
            WHISPER_REGEX.containsMatchIn(fullText) -> WebtoonBubbleStyle.WHISPER_FLOATING
            TREMBLING_REGEX.containsMatchIn(fullText) -> WebtoonBubbleStyle.TREMBLING_EMOTION
            else -> WebtoonBubbleStyle.STANDARD
        }

        val microExpression = when {
            AFTERGLOW_MICRO_REGEX.containsMatchIn(fullText) -> WebtoonMicroExpression.AFTERGLOW_SOFT
            BITING_LIP_REGEX.containsMatchIn(fullText) -> WebtoonMicroExpression.BITING_LIP_TENSE
            SWEAT_BREATH_MICRO_REGEX.containsMatchIn(fullText) -> WebtoonMicroExpression.SWEAT_FLUSHED_BREATH
            WATERY_MICRO_REGEX.containsMatchIn(fullText) -> WebtoonMicroExpression.WATERY_UNFOCUSED
            BLUSH_MICRO_REGEX.containsMatchIn(fullText) -> WebtoonMicroExpression.RESTRAINED_BLUSH
            else -> WebtoonMicroExpression.NONE
        }

        // DetailInsertFocus 会注入「排脸/去头」负向词，因此只在明确无脸局部特写词命中时才打标。
        val detailInsertFocus = when {
            FOCUS_HANDS_REGEX.containsMatchIn(fullText) -> DetailInsertFocus.HANDS_WRIST_GRIP
            FOCUS_NECK_REGEX.containsMatchIn(fullText) -> DetailInsertFocus.NECK_COLLARBONE
            FOCUS_WAIST_REGEX.containsMatchIn(fullText) -> DetailInsertFocus.WAIST_FABRIC_DRAPE
            FOCUS_PROP_REGEX.containsMatchIn(fullText) -> DetailInsertFocus.SHOES_FLOOR_PROPS
            else -> DetailInsertFocus.NONE
        }

        val actionBeat = when {
            BEAT_AFTERGLOW_REGEX.containsMatchIn(fullText) -> WebtoonActionBeat.AFTERGLOW
            BEAT_PEAK_REGEX.containsMatchIn(fullText) -> WebtoonActionBeat.PEAK
            BEAT_CONTACT_REGEX.containsMatchIn(fullText) -> WebtoonActionBeat.CONTACT
            BEAT_ANTICIPATION_REGEX.containsMatchIn(fullText) -> WebtoonActionBeat.ANTICIPATION
            else -> WebtoonActionBeat.NONE
        }

        val eyeLine = when {
            EYE_AVERTED_REGEX.containsMatchIn(fullText) -> WebtoonEyeLine.AVERTED_SHY
            EYE_CONTACT_REGEX.containsMatchIn(fullText) -> WebtoonEyeLine.EYE_CONTACT_LOCKED
            EYE_LEFT_REGEX.containsMatchIn(fullText) -> WebtoonEyeLine.LOOKING_LEFT
            EYE_RIGHT_REGEX.containsMatchIn(fullText) -> WebtoonEyeLine.LOOKING_RIGHT
            EYE_UP_REGEX.containsMatchIn(fullText) -> WebtoonEyeLine.LOOKING_UP
            EYE_DOWN_REGEX.containsMatchIn(fullText) -> WebtoonEyeLine.LOOKING_DOWN
            else -> WebtoonEyeLine.NONE
        }

        val gutterTransition = when {
            GUTTER_FLASHBACK_REGEX.containsMatchIn(fullText) -> WebtoonGutterTransition.SOFT_MIST_FLASHBACK
            GUTTER_DARK_SOLID_REGEX.containsMatchIn(fullText) -> WebtoonGutterTransition.DARK_SOLID
            GUTTER_FADE_DARK_REGEX.containsMatchIn(fullText) -> WebtoonGutterTransition.FADE_TO_DARK
            GUTTER_FADE_LIGHT_REGEX.containsMatchIn(fullText) -> WebtoonGutterTransition.FADE_FROM_DARK
            GUTTER_SILENT_PAUSE_REGEX.containsMatchIn(fullText) -> WebtoonGutterTransition.SILENT_PAUSE_WHITE
            GUTTER_BREATHING_WHITE_REGEX.containsMatchIn(fullText) -> WebtoonGutterTransition.BREATHING_WHITE
            else -> WebtoonGutterTransition.DEFAULT
        }

        return ShotImageSettings(
            cameraAngle = cameraAngle,
            panelRhythm = panelRhythm,
            lightingPreset = lightingPreset,
            twoShotStaging = twoShotStaging,
            wardrobeState = wardrobeState,
            bubbleStyle = bubbleStyle,
            microExpression = microExpression,
            detailInsertFocus = detailInsertFocus,
            gutterTransition = gutterTransition,
            actionBeat = actionBeat,
            eyeLine = eyeLine
        )
    }
}


/**
 * 同格追加气泡：用于顶通韩漫在一格内上下错落排布多句交替短对白、低语喘息或内心独白。
 */
/**
 * 单气泡尾巴朝向微调，用于在长条漫导出时精准指向对应说话人。
 */
@Serializable
enum class WebtoonBubbleTailDirection(
    val label: String,
    val tailTowardX: Float?,
    val tailTowardY: Float?
) {
    AUTO("自动", null, null),
    LEFT("向左", 0.12f, 0.50f),
    RIGHT("向右", 0.88f, 0.50f),
    TOP("向上", 0.50f, 0.12f),
    BOTTOM("向下", 0.50f, 0.88f),
    NONE("无尾巴", null, null)
}

/**
 * 顶通系高频崩坏一键负向提示词预设包。
 */
@Serializable
enum class ToptoonNegativePreset(
    val label: String,
    val shortBadge: String,
    val negativeTerms: String
) {
    NONE(
        label = "默认负向",
        shortBadge = "默认负向",
        negativeTerms = ""
    ),
    TWO_SHOT_ANATOMY(
        label = "双人防穿模/防串色",
        shortBadge = "防穿模",
        negativeTerms = "肢体融合, 多余手指, 手指粘连, 畸形手掌, 错位关节, 身体穿透, 串脸, 双人发色混淆, 服饰互换, 第三只手"
    ),
    SEMI_REALISTIC_PAINTERLY(
        label = "顶通厚涂防跑偏",
        shortBadge = "厚涂防偏",
        negativeTerms = "廉价日漫平涂赛璐璐, 粗黑死板外轮廓线, 塑料感3D建模, 油腻高光, 过度磨皮, 低幼Q版大头比例, 真人实拍照片感, 脏污暗部噪点"
    ),
    CLOSEUP_EXPRESSION(
        label = "特写眼神防崩坏",
        shortBadge = "眼神防崩",
        negativeTerms = "斗鸡眼, 眼距过宽, 不对称瞳孔, 僵硬死鱼眼, 牙齿畸形, 嘴唇模糊, 脸部崩坏, 过度曝光死白"
    ),
    FULL_TOPTOON_BUNDLE(
        label = "顶通全套防崩包",
        shortBadge = "全套防崩",
        negativeTerms = "肢体融合, 多余手指, 手指粘连, 畸形手掌, 串脸, 双人发色混淆, 服饰互换, 廉价日漫平涂赛璐璐, 粗黑死板外轮廓线, 塑料感3D建模, 油腻高光, 低幼Q版大头比例, 真人实拍照片感, 斗鸡眼, 不对称瞳孔, 脸部崩坏, 过度曝光死白, 脏污暗部噪点"
    )
}

/**
 * 双人同框主客位空间槽位锚定，防止双人贴近交叠时发色、服饰与主次位置串乱。
 */
@Serializable
enum class TwoShotSpatialAnchor(
    val label: String,
    val shortBadge: String,
    val dominantSlotDirective: String,
    val receptiveSlotDirective: String
) {
    AUTO("自动站位", "自动槽位", "", ""),
    DOMINANT_TOP_RECEPTIVE_BOTTOM(
        label = "上位压制 / 下位仰视",
        shortBadge = "上压/下仰",
        dominantSlotDirective = "画面上方主导俯身位（压迫侧）",
        receptiveSlotDirective = "画面下方受制仰视位（承接侧）"
    ),
    DOMINANT_LEFT_RECEPTIVE_RIGHT(
        label = "左侧主导 / 右侧贴近",
        shortBadge = "左主/右客",
        dominantSlotDirective = "画面左侧主导推进位（面向右）",
        receptiveSlotDirective = "画面右侧受迫贴近位（面向左）"
    ),
    DOMINANT_RIGHT_RECEPTIVE_LEFT(
        label = "右侧主导 / 左侧贴近",
        shortBadge = "右主/左客",
        dominantSlotDirective = "画面右侧主导推进位（面向左）",
        receptiveSlotDirective = "画面左侧受迫贴近位（面向右）"
    ),
    DOMINANT_BACK_RECEPTIVE_FRONT(
        label = "后方环抱 / 前方背靠",
        shortBadge = "后抱/前靠",
        dominantSlotDirective = "画面后方环抱贴耳位（主导侧）",
        receptiveSlotDirective = "画面前方背靠肩颈受制位（承接侧）"
    )
}

/**
 * 镜头叙事视角锚点：区分第一人称主观凝视、亲密过肩与第三人称旁观。
 */
@Serializable
enum class ShotPovMode(
    val label: String,
    val shortBadge: String,
    val promptDirective: String
) {
    NONE("默认机位视角", "默认视角", ""),
    FIRST_PERSON_SUBJECTIVE(
        label = "第一人称主观凝视",
        shortBadge = "主观凝视",
        promptDirective = "第一人称主观凝视视角，镜头即观察者双眼高度，画中人物直视镜头产生近距离眼神锁死与沉浸压迫感"
    ),
    OVER_SHOULDER_INTIMATE(
        label = "亲密过肩贴近",
        shortBadge = "亲密过肩",
        promptDirective = "近距离亲密过肩视角，前景虚化肩颈耳廓，焦点死锁对方微表情与呼吸起伏"
    ),
    THIRD_PERSON_OBSERVER(
        label = "第三人称旁观/窥视",
        shortBadge = "第三人称",
        promptDirective = "第三人称电影感旁观构图，借前景门框或帘幕遮挡营造私密空间纵深感"
    )
}

/**
 * 顶通条漫导出拟声词排版预设（半透明气音、心跳红晕、衣料摩擦斜体、重击粗字）。
 */
@Serializable
enum class WebtoonSfxStylePreset(
    val label: String,
    val shortBadge: String,
    val font: ComicSfxFont,
    val defaultRotationDeg: Float,
    val outlineScale: Float,
    val defaultFontScale: Float,
    val fillHex: String,
    val glowHex: String
) {
    AUTO("默认拟声", "默认音效", ComicSfxFont.DEFAULT, -11f, 1.0f, 1.0f, "", ""),
    BREATH_SOFT("柔和气音/喘息", "气音柔光", ComicSfxFont.SERIF, -6f, 0.45f, 0.88f, "#FFF4F7", "#F29BB2"),
    HEARTBEAT_GLOW("心跳红晕发光", "心跳发光", ComicSfxFont.HEAVY, -14f, 0.85f, 1.15f, "#E63956", "#FFB3C1"),
    FABRIC_WHISPER("衣料摩擦斜体", "摩擦斜体", ComicSfxFont.SERIF, 12f, 0.55f, 0.92f, "#DCE7F5", "#7B9ACC"),
    IMPACT_HEAVY("强冲击厚重字", "重击粗字", ComicSfxFont.HEAVY, -18f, 1.35f, 1.25f, "#D92638", "#FFFFFF")
}

@Serializable
data class WebtoonExtraBubble(
    val speaker: String = "",
    val text: String = "",
    val style: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
    val fontScale: Float = 1.0f,
    val tailDirection: WebtoonBubbleTailDirection = WebtoonBubbleTailDirection.AUTO
)

private val WEBTOON_SFX_SPLIT_REGEX = Regex("[|｜/、\n]+")

/** 将氛围音效字字符串拆分为多个独立拟声词（支持 | 、/ 或换行分隔）。 */
fun parseWebtoonSfxList(raw: String): List<String> =
    raw.split(WEBTOON_SFX_SPLIT_REGEX)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()


/**
 * 顶通韩漫微表情与生理反应梯度预设：控制耳根潮红、眼神水光、微汗与咬唇克制等细节。
 */
@Serializable
enum class WebtoonMicroExpression(
    val label: String,
    val shortBadge: String,
    val promptDirective: String
) {
    NONE("默认", "", ""),
    RESTRAINED_BLUSH(
        label = "克制耳红",
        shortBadge = "耳红",
        promptDirective = "subtle warm blush on ear tips and cheeks, restrained composure, slightly parted lips, tense guarded gaze"
    ),
    WATERY_UNFOCUSED(
        label = "迷离水光",
        shortBadge = "水光",
        promptDirective = "glossy watery eyes, slightly unfocused dreamy gaze, flushed rosy cheeks, soft parted lips with subtle warm breath"
    ),
    BITING_LIP_TENSE(
        label = "咬唇隐忍",
        shortBadge = "咬唇",
        promptDirective = "gently biting lower lip, slightly furrowed brows in restrained tension, flushed cheekbones, trembling eyelashes"
    ),
    SWEAT_FLUSHED_BREATH(
        label = "微汗潮红",
        shortBadge = "微汗",
        promptDirective = "warm flushed skin, delicate sheen of sweat along temples and collarbone, parted lips catching breath, intense glistening eyes"
    ),
    AFTERGLOW_SOFT(
        label = "余韵慵懒",
        shortBadge = "余韵",
        promptDirective = "soft relaxed half-lidded eyes, lingering rosy flush on cheeks and neck, tousled hair strands sticking lightly to warm skin, quiet afterglow expression"
    )
}

fun WebtoonMicroExpression.advanceOneStep(): WebtoonMicroExpression {
    val all = WebtoonMicroExpression.entries
    val nextIdx = (all.indexOf(this) + 1).coerceAtMost(all.lastIndex)
    return all[nextIdx]
}

/**
 * 双人同框身高/体型反差锁定：防止壁咚、俯身压制或背后环抱时画成身高相近削弱张力。
 */
@Serializable
enum class TwoShotHeightContrast(
    val label: String,
    val shortBadge: String,
    val promptDirective: String
) {
    AUTO("默认", "", ""),
    TALL_DOMINANT_PETITE_RECEPTIVE(
        label = "高大压迫/娇小仰视",
        shortBadge = "强身高差",
        promptDirective = "pronounced height and physique contrast: dominant character noticeably taller with broader shoulders towering slightly over a slimmer shorter partner looking upward"
    ),
    MODERATE_CONTRAST(
        label = "自然身高差",
        shortBadge = "身高差",
        promptDirective = "clear natural height difference with the dominant character about one head taller than the partner"
    ),
    EQUAL_EYE_LEVEL(
        label = "势均力敌/平齐",
        shortBadge = "势均力敌",
        promptDirective = "balanced similar stature and eye-level framing emphasizing mutual confrontation and tension"
    )
}

/**
 * 顶通高频无脸局部特写聚焦预设：注入严格裁剪构图与排脸负向词，防止模型硬塞半张崩坏的脸。
 */
@Serializable
enum class DetailInsertFocus(
    val label: String,
    val shortBadge: String,
    val promptDirective: String,
    val negativeDirective: String
) {
    NONE("默认", "", "", ""),
    HANDS_WRIST_GRIP(
        label = "手部/扣腕/指尖",
        shortBadge = "手部无脸",
        promptDirective = "faceless extreme close-up cropped tightly on hands and fingers gripping wrist or collar, expressive knuckle and vein detail, head and face completely out of frame",
        negativeDirective = "face, head, eyes, chin, half face, cut-off face, portrait"
    ),
    NECK_COLLARBONE(
        label = "颈侧/锁骨/耳垂",
        shortBadge = "颈锁无脸",
        promptDirective = "faceless intimate macro crop on neck curve, collarbone, and earlobe, soft skin highlights and warm rim lighting, cropped below lips with no eyes or full face",
        negativeDirective = "full face, eyes, forehead, eyebrows, distorted half face"
    ),
    WAIST_FABRIC_DRAPE(
        label = "腰线/衣料/裙摆",
        shortBadge = "衣料无脸",
        promptDirective = "faceless close-up focused on waist silhouette, creased fabric, undone collar buttons or hem drape, tactile cloth folds and shadow depth, head and face completely outside frame",
        negativeDirective = "face, head, eyes, floating face, portrait"
    ),
    SHOES_FLOOR_PROPS(
        label = "高跟鞋/床单/道具",
        shortBadge = "道具无脸",
        promptDirective = "faceless atmospheric insert shot on fallen heels, rumpled bedsheets, or key prop on floor, shallow depth of field, moody Toptoon lighting, no faces or heads",
        negativeDirective = "face, head, portrait, eyes"
    )
}

/**
 * 三人修罗场 / 暗度陈仓前后景分层预设。
 */
@Serializable
enum class TriadSceneLayering(
    val label: String,
    val shortBadge: String,
    val promptDirective: String
) {
    NONE("默认", "", ""),
    FOREGROUND_INTIMATE_BG_OBLIVIOUS(
        label = "前景暗涌/背景第三人无察觉",
        shortBadge = "前景暗流",
        promptDirective = "three-character depth staging: crisp foreground focus on the two leads in covert close proximity or hidden touch, while a third character sits softly out-of-focus in the background completely oblivious"
    ),
    DOORWAY_EAVESDROP(
        label = "室内双人/门缝第三人窥视",
        shortBadge = "门缝窥视",
        promptDirective = "dramatic doorway depth framing: partial door frame in foreground with a third observer peeking silently from shadow, revealing the two leads locked in tense proximity inside"
    ),
    UNDER_TABLE_COVERT(
        label = "桌下暗度陈仓/桌上表面镇定",
        shortBadge = "桌下暗涌",
        promptDirective = "vertical contrast composition: calm formal posture above the table in presence of a third person, juxtaposed with covert hand or leg contact hidden beneath the table shadow"
    )
}

/**
 * 整场戏张力阶梯编排预设：用于首次拆镜时控制「试探→接触→停顿→升温→余韵」节奏曲线。
 */
@Serializable
enum class WebtoonTensionArcPreset(
    val label: String,
    val shortBadge: String,
    val promptGuidance: String
) {
    AUTO("默认节奏", "默认", ""),
    SLOW_BURN_PULL(
        label = "慢热拉扯（试探→触碰→停顿→升温→余韵）",
        shortBadge = "慢热拉扯",
        promptGuidance = "整场戏严格遵循 5 阶段张力阶梯：①试探试压（中景平视，表面克制）→②意外肢体接触（手部/局部无脸特写）→③暧昧停顿（眼神定格+呼吸留白，极少台词）→④情绪与亲密升温（俯仰压迫+双人低语气泡+微红微汗）→⑤事后余韵留白（情绪长格+内心独白），严禁前两格一步到位。"
    ),
    SUDDEN_PRESSURE(
        label = "强势压迫（壁咚→对峙→失控爆发）",
        shortBadge = "强势压迫",
        promptGuidance = "整场戏遵循强势压迫阶梯：①突发逼近/壁咚建立身高体型压迫→②近距对峙与口是心非短句交锋（表面台词与内心独白反差）→③微表情松动与局部特写（领口/下巴/呼吸）→④失控爆发满屏大格。"
    ),
    FORBIDDEN_SECRET(
        label = "暗处偷情/三人修罗场",
        shortBadge = "修罗场暗流",
        promptGuidance = "整场戏遵循双线修罗场阶梯：①前景与背景建立三人空间关系（第三人在场或门外）→②前景暗处肢体试探（桌下/阴影局部特写，标 triadLayering）→③主角表面镇定应付第三人同时 innerMonologue 暴露慌乱→④第三人逼近制造险些撞破的屏息停顿。"
    ),
    COMEDY_TO_HEAT(
        label = "反差误会→突然升温",
        shortBadge = "反差升温",
        promptGuidance = "整场戏遵循轻松反差到突然失控的急转阶梯：①轻松拌嘴或意外误会（COMPACT_BEAT 快切+明快光影）→②物理失衡/意外贴近触发静音停顿（1~2 格零台词）→③对方气场骤变、低角度俯压或锁死对视→④心跳拟声+微红微汗升温大格。"
    ),
    LEVERAGE_EXCHANGE(
        label = "把柄/条件交换型压迫",
        shortBadge = "把柄交换",
        promptGuidance = "整场戏遵循权力筹码谈判阶梯：①冷调中景亮出筹码/把柄道具（手机/协议/照片）→②上位者缓慢逼近缩减距离（身高差+低语）→③下位者屈辱隐忍与咬唇特写（表面妥协，innerMonologue 剧烈挣扎）→④签署/让步后的越界触碰与话末悬念钩子。"
    ),
    MULTI_LINE_SHURABA(
        label = "双线/多角修罗场切线",
        shortBadge = "多角修罗场",
        promptGuidance = "整场戏遵循双线并行交叉剪辑：①使用斜切对峙或左右对切分格（DIAGONAL_SPLIT_LR/SPLIT_VERTICAL_LR）并置两条线索或两名竞争者→②电话/门锁/脚步声触发时空交错与视线引导（eyeLine 左右呼应）→③秘密接近曝光的连串短格快切→④话末撞破或门把手转动定格大格。"
    )
}

enum class WebtoonRhythmIssueKind(val label: String) {
    MONOTONOUS_STREAK("连续平视标准格"),
    CLOSEUP_OVERLOAD("连续特写缺空间交代"),
    MISSING_BREATHING_CLIMAX("缺少情绪长格/大格留白"),
    AXIS_FLIP("双人越轴/左右站位跳变"),
    WARDROBE_REGRESSION("同场着装状态倒退穿帮"),
    MISSING_SILENT_BREATHING("缺少无台词静音呼吸格"),
    DIALOGUE_PACKED_STREAK("连续多格台词过密"),
    DAILY_BUILDUP_TOO_LONG("日常铺垫偏长"),
    MISSING_PRE_ESCALATION_PAUSE("升温前缺少静音/留白蓄力"),
    WEAK_ENDING_HOOK("话末收尾缺少大格/钩子"),
    FLAT_ACTION_BEAT_STREAK("连续同相位动作定格"),
    EYELINE_JUMP("视线方向突跳")
}

data class SilentBreathingCandidate(
    val shotId: String,
    val shotIndex: Int,
    val reason: String,
    val clearDialogue: Boolean,
    val clearNarration: Boolean
)

data class WebtoonRhythmIssue(
    val kind: WebtoonRhythmIssueKind,
    val startShotIndex: Int,
    val endShotIndex: Int,
    val firstShotId: String,
    val summary: String,
    val suggestion: String
)

data class WebtoonRhythmAuditReport(
    val totalShots: Int,
    val issues: List<WebtoonRhythmIssue>,
    val silentShotCount: Int = 0,
    val silentShotRatio: Float = 0f
) {
    val hasIssues: Boolean get() = issues.isNotEmpty()
}

/**
 * 整章条漫视觉节奏体检与一键破局优化器。
 */
object WebtoonRhythmAuditor {

    private const val MONOTONOUS_THRESHOLD = 5
    private const val CLOSEUP_THRESHOLD = 4
    private const val LONG_CHAPTER_THRESHOLD = 12
    private const val SILENT_AUDIT_MIN_SHOTS = 8
    private const val MIN_SILENT_RATIO = 0.15f
    private const val DIALOGUE_PACKED_THRESHOLD = 6
    private val FILLER_INTERJECTION_REGEX = Regex("""^[….\s，。！？!?,~～—\-]*(?:嗯|啊|唔|嘶|呼|哈|呃|哦|喂)[….\s，。！？!?,~～—\-]*$""")
    private val ESTABLISHING_CUE_REGEX = Regex("establishing|建立镜头|建立环境|建立场景|定场镜头|定场|环境空镜|空镜", RegexOption.IGNORE_CASE)

    private fun isEstablishingShot(shot: StoryboardShot): Boolean =
        shot.scale == ShotScale.WS || ESTABLISHING_CUE_REGEX.containsMatchIn(shot.visualPrompt)

    fun audit(
        shots: List<StoryboardShot>,
        settingsByShotId: Map<String, ShotImageSettings>,
        characterNamesById: Map<String, Collection<String>> = emptyMap()
    ): WebtoonRhythmAuditReport {
        if (shots.isEmpty()) return WebtoonRhythmAuditReport(0, emptyList())
        val ordered = shots.sortedBy { it.shotIndex }
        val issues = mutableListOf<WebtoonRhythmIssue>()

        // 1. Detect >= 5 consecutive shots with EYE_LEVEL + STANDARD
        var runStart = 0
        while (runStart < ordered.size) {
            val s = settingsByShotId[ordered[runStart].id] ?: ShotImageSettings()
            if (s.cameraAngle == ShotCameraAngle.EYE_LEVEL && s.panelRhythm == WebtoonPanelRhythm.STANDARD) {
                var runEnd = runStart
                while (runEnd + 1 < ordered.size) {
                    val nextS = settingsByShotId[ordered[runEnd + 1].id] ?: ShotImageSettings()
                    if (nextS.cameraAngle == ShotCameraAngle.EYE_LEVEL && nextS.panelRhythm == WebtoonPanelRhythm.STANDARD) {
                        runEnd++
                    } else break
                }
                val len = runEnd - runStart + 1
                if (len >= MONOTONOUS_THRESHOLD) {
                    val first = ordered[runStart]
                    val last = ordered[runEnd]
                    issues += WebtoonRhythmIssue(
                        kind = WebtoonRhythmIssueKind.MONOTONOUS_STREAK,
                        startShotIndex = first.shotIndex,
                        endShotIndex = last.shotIndex,
                        firstShotId = first.id,
                        summary = "镜 #${first.shotIndex}–#${last.shotIndex} 连续 $len 格均为「平视 + 标准竖格」",
                        suggestion = "建议插入局部特写、俯/仰拍或情绪长格打破单调感"
                    )
                }
                runStart = runEnd + 1
            } else {
                runStart++
            }
        }

        // 2. Detect >= 4 consecutive close-up shots without a medium/wide spatial anchor
        var cuStart = 0
        while (cuStart < ordered.size) {
            val shot = ordered[cuStart]
            val s = settingsByShotId[shot.id] ?: ShotImageSettings()
            val isClose = shot.scale == ShotScale.CU || shot.scale == ShotScale.ECU || s.cameraAngle == ShotCameraAngle.DETAIL_INSERT
            if (isClose) {
                var cuEnd = cuStart
                while (cuEnd + 1 < ordered.size) {
                    val nextShot = ordered[cuEnd + 1]
                    val nextS = settingsByShotId[nextShot.id] ?: ShotImageSettings()
                    val nextClose = nextShot.scale == ShotScale.CU || nextShot.scale == ShotScale.ECU || nextS.cameraAngle == ShotCameraAngle.DETAIL_INSERT
                    if (nextClose) cuEnd++ else break
                }
                val len = cuEnd - cuStart + 1
                if (len >= CLOSEUP_THRESHOLD) {
                    val first = ordered[cuStart]
                    val last = ordered[cuEnd]
                    issues += WebtoonRhythmIssue(
                        kind = WebtoonRhythmIssueKind.CLOSEUP_OVERLOAD,
                        startShotIndex = first.shotIndex,
                        endShotIndex = last.shotIndex,
                        firstShotId = first.id,
                        summary = "镜 #${first.shotIndex}–#${last.shotIndex} 连续 $len 格特写，缺少空间关系交代",
                        suggestion = "建议在中间一格切为中景/全景或跨屏大格重置空间感"
                    )
                }
                cuStart = cuEnd + 1
            } else {
                cuStart++
            }
        }

        // 3. Detect long chapters with zero LONG_EMOTION or FULL_BLEED_HERO breathing panels
        if (ordered.size >= LONG_CHAPTER_THRESHOLD) {
            val hasBreathing = ordered.any { shot ->
                val r = (settingsByShotId[shot.id] ?: ShotImageSettings()).panelRhythm
                r == WebtoonPanelRhythm.LONG_EMOTION || r == WebtoonPanelRhythm.FULL_BLEED_HERO
            }
            if (!hasBreathing) {
                val climax = ordered[(ordered.size * 2) / 3]
                issues += WebtoonRhythmIssue(
                    kind = WebtoonRhythmIssueKind.MISSING_BREATHING_CLIMAX,
                    startShotIndex = ordered.first().shotIndex,
                    endShotIndex = ordered.last().shotIndex,
                    firstShotId = climax.id,
                    summary = "本章共 ${ordered.size} 镜，但全程缺少「情绪长格 / 跨屏出血大格」",
                    suggestion = "建议在情绪高潮（如镜 #${climax.shotIndex} 附近）加入情绪长格拉开呼吸感"
                )
            }
        }

        // 4. Detect 180-degree axis flips (left/right spatial anchor reversal between consecutive same-scene dual shots)
        for (i in 0 until ordered.lastIndex) {
            val prev = ordered[i]
            val cur = ordered[i + 1]
            val sameScene = prev.sceneId.isBlank() || cur.sceneId.isBlank() || prev.sceneId == cur.sceneId
            if (!sameScene) continue
            val prevS = settingsByShotId[prev.id] ?: ShotImageSettings()
            val curS = settingsByShotId[cur.id] ?: ShotImageSettings()
            val sharedChars = prev.characterIds.toSet().intersect(cur.characterIds.toSet())
            if (sharedChars.size >= 2) {
                val flipped = (prevS.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT &&
                    curS.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_RIGHT_RECEPTIVE_LEFT) ||
                    (prevS.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_RIGHT_RECEPTIVE_LEFT &&
                        curS.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT)
                if (flipped) {
                    issues += WebtoonRhythmIssue(
                        kind = WebtoonRhythmIssueKind.AXIS_FLIP,
                        startShotIndex = prev.shotIndex,
                        endShotIndex = cur.shotIndex,
                        firstShotId = cur.id,
                        summary = "镜 #${prev.shotIndex}→#${cur.shotIndex} 同场景双人左右站位突然对调（疑似越轴）",
                        suggestion = "建议保持与镜 #${prev.shotIndex} 相同的左右空间锚定，或插入过肩/特写过渡"
                    )
                }
            }
            // 5. Detect within-scene wardrobe state regression (e.g., undressed or DISHEVELED_FLUSHED dropping back)
            //    若当前镜文本显式包含穿回/整理衣物线索（REDRESS_REGEX），视为合理换装而非穿帮。
            val redressCueText = "${cur.visualPrompt} ${cur.emotionMood} ${cur.dialogue} ${cur.narration}"
            val hasRedressCue = ShotDirectionAutoTagger.REDRESS_REGEX.containsMatchIn(redressCueText)
            val checkedIds = sharedChars.ifEmpty { cur.characterIds.toSet() }
            if (checkedIds.isNotEmpty() && !hasRedressCue) {
                var regressedPair: Pair<WardrobeDishevelment, WardrobeDishevelment>? = null
                for (cid in checkedIds) {
                    val keys = listOf(cid) + characterNamesById[cid].orEmpty()
                    fun wardrobeFor(settings: ShotImageSettings): WardrobeDishevelment? =
                        settings.characterWardrobeStates.entries.firstOrNull { entry ->
                            keys.any { it.isNotBlank() && entry.key.trim().equals(it.trim(), ignoreCase = true) }
                        }?.value
                    val prevState = wardrobeFor(prevS) ?: prevS.wardrobeState
                    val curState = wardrobeFor(curS) ?: curS.wardrobeState
                    if (prevState.ordinal >= WardrobeDishevelment.DISHEVELED_FLUSHED.ordinal &&
                        curState.ordinal < prevState.ordinal) {
                        regressedPair = prevState to curState
                        break
                    }
                }
                if (regressedPair != null) {
                    val (prevSt, curSt) = regressedPair
                    val isReclothBug = prevSt.suppressesBaseWardrobe
                    issues += WebtoonRhythmIssue(
                        kind = WebtoonRhythmIssueKind.WARDROBE_REGRESSION,
                        startShotIndex = prev.shotIndex,
                        endShotIndex = cur.shotIndex,
                        firstShotId = cur.id,
                        summary = if (isReclothBug) {
                            "镜 #${prev.shotIndex}→#${cur.shotIndex} 同一场戏内已达「${prevSt.shortBadge}」却回退为「${curSt.shortBadge}」（自动穿回穿帮）"
                        } else {
                            "镜 #${prev.shotIndex}→#${cur.shotIndex} 同一场戏内着装凌乱度突然倒退（疑似穿帮）"
                        },
                        suggestion = if (isReclothBug) {
                            "建议在镜 #${cur.shotIndex} 承接「${prevSt.shortBadge}」（会自动清空基础服饰锚点），或显式注明穿回衣物动作"
                        } else {
                            "建议在镜 #${cur.shotIndex} 承接上一镜仪态阶段，或显式注明整理衣领动作"
                        }
                    )
                }
            }
        }

        // 6. Silent breathing panel ratio & long dialogue-packed streaks
        val silentShotCount = ordered.count { it.dialogue.isBlank() && it.narration.isBlank() }
        val silentShotRatio = if (ordered.isEmpty()) 0f else silentShotCount.toFloat() / ordered.size.toFloat()
        if (ordered.size >= SILENT_AUDIT_MIN_SHOTS && silentShotRatio < MIN_SILENT_RATIO) {
            val recommended = buildSilentBreathingSuggestions(ordered, settingsByShotId)
            val firstTarget = recommended.firstOrNull()?.let { c -> ordered.firstOrNull { it.id == c.shotId } } ?: ordered[ordered.size / 2]
            issues += WebtoonRhythmIssue(
                kind = WebtoonRhythmIssueKind.MISSING_SILENT_BREATHING,
                startShotIndex = ordered.first().shotIndex,
                endShotIndex = ordered.last().shotIndex,
                firstShotId = firstTarget.id,
                summary = "静音呼吸格仅 $silentShotCount/${ordered.size}（${(silentShotRatio * 100).toInt()}%），低于顶通推荐 15%",
                suggestion = "建议将纯旁白/轻叹词反应格精简为无台词静音格，保留 2~3 格眼神与动作停顿"
            )
        }
        var packedStart = 0
        while (packedStart < ordered.size) {
            val hasText = ordered[packedStart].dialogue.isNotBlank() || ordered[packedStart].narration.isNotBlank()
            if (hasText) {
                var packedEnd = packedStart
                while (packedEnd + 1 < ordered.size &&
                    (ordered[packedEnd + 1].dialogue.isNotBlank() || ordered[packedEnd + 1].narration.isNotBlank())
                ) {
                    packedEnd++
                }
                val len = packedEnd - packedStart + 1
                if (len >= DIALOGUE_PACKED_THRESHOLD) {
                    val first = ordered[packedStart]
                    val last = ordered[packedEnd]
                    issues += WebtoonRhythmIssue(
                        kind = WebtoonRhythmIssueKind.DIALOGUE_PACKED_STREAK,
                        startShotIndex = first.shotIndex,
                        endShotIndex = last.shotIndex,
                        firstShotId = first.id,
                        summary = "镜 #${first.shotIndex}–#${last.shotIndex} 连续 $len 格均塞满台词或旁白，缺少静音停顿",
                        suggestion = "建议在中间特写格一键静默化精简，用拉长留白带出情绪呼吸"
                    )
                }
                packedStart = packedEnd + 1
            } else {
                packedStart++
            }
        }

        // 7. Scroll-pacing waveform checks (daily buildup, pre-escalation pause, ending hook)
        if (ordered.size >= SILENT_AUDIT_MIN_SHOTS) {
            var dailyStart = 0
            while (dailyStart < ordered.size) {
                val cur = settingsByShotId[ordered[dailyStart].id] ?: ShotImageSettings()
                val isDaily = cur.wardrobeState == WardrobeDishevelment.NEAT &&
                    cur.cameraAngle == ShotCameraAngle.EYE_LEVEL &&
                    cur.panelRhythm == WebtoonPanelRhythm.STANDARD &&
                    cur.microExpression == WebtoonMicroExpression.NONE &&
                    cur.twoShotStaging == TwoShotStaging.NONE &&
                    cur.detailInsertFocus == DetailInsertFocus.NONE &&
                    cur.actionBeat != WebtoonActionBeat.PEAK
                if (isDaily) {
                    var dailyEnd = dailyStart
                    while (dailyEnd + 1 < ordered.size) {
                        val ns = settingsByShotId[ordered[dailyEnd + 1].id] ?: ShotImageSettings()
                        val nextDaily = ns.wardrobeState == WardrobeDishevelment.NEAT &&
                            ns.cameraAngle == ShotCameraAngle.EYE_LEVEL &&
                            ns.panelRhythm == WebtoonPanelRhythm.STANDARD &&
                            ns.microExpression == WebtoonMicroExpression.NONE &&
                            ns.twoShotStaging == TwoShotStaging.NONE &&
                            ns.detailInsertFocus == DetailInsertFocus.NONE &&
                            ns.actionBeat != WebtoonActionBeat.PEAK
                        if (nextDaily) dailyEnd++ else break
                    }
                    val dailyLen = dailyEnd - dailyStart + 1
                    if (dailyLen >= 6) {
                        val first = ordered[dailyStart]
                        val last = ordered[dailyEnd]
                        issues += WebtoonRhythmIssue(
                            kind = WebtoonRhythmIssueKind.DAILY_BUILDUP_TOO_LONG,
                            startShotIndex = first.shotIndex,
                            endShotIndex = last.shotIndex,
                            firstShotId = first.id,
                            summary = "镜 #${first.shotIndex}–#${last.shotIndex} 连续 $dailyLen 格平铺直叙日常，缺乏情绪起伏",
                            suggestion = "建议压缩过渡为 COMPACT_BEAT 快切，并提前插入眼神/局部微动作钩子"
                        )
                    }
                    dailyStart = dailyEnd + 1
                } else {
                    dailyStart++
                }
            }

            // 7b. Pre-escalation pause check
            for (idx in 3 until ordered.size) {
                val curShot = ordered[idx]
                val curS = settingsByShotId[curShot.id] ?: ShotImageSettings()
                val isEscalation = curS.panelRhythm == WebtoonPanelRhythm.FULL_BLEED_HERO ||
                    curS.actionBeat == WebtoonActionBeat.PEAK ||
                    curS.wardrobeState.suppressesBaseWardrobe
                if (!isEscalation) continue
                val prevS = settingsByShotId[ordered[idx - 1].id] ?: ShotImageSettings()
                val prevAlreadyEscalated = prevS.panelRhythm == WebtoonPanelRhythm.FULL_BLEED_HERO ||
                    prevS.actionBeat == WebtoonActionBeat.PEAK ||
                    prevS.wardrobeState.suppressesBaseWardrobe
                if (prevAlreadyEscalated) continue
                val priorThree = ordered.subList(idx - 3, idx)
                val allDialogueHeavy = priorThree.all { it.dialogue.isNotBlank() || it.narration.isNotBlank() }
                val hasPauseBefore = priorThree.takeLast(2).any { sh ->
                    val s = settingsByShotId[sh.id] ?: ShotImageSettings()
                    s.gutterTransition != WebtoonGutterTransition.DEFAULT && s.gutterTransition != WebtoonGutterTransition.COMPACT
                }
                if (allDialogueHeavy && !hasPauseBefore) {
                    issues += WebtoonRhythmIssue(
                        kind = WebtoonRhythmIssueKind.MISSING_PRE_ESCALATION_PAUSE,
                        startShotIndex = priorThree.last().shotIndex,
                        endShotIndex = curShot.shotIndex,
                        firstShotId = priorThree.last().id,
                        summary = "镜 #${curShot.shotIndex} 升温爆发前连续 3 格均带文字且无留白转场带蓄力",
                        suggestion = "建议在镜 #${priorThree.last().shotIndex} 清空旁白或拉长白/黑渐变转场带蓄势"
                    )
                    break
                }
            }

            // 7c. Ending hook check (last 2 shots)
            // 普通平视+标准格尾镜即便带「？/！/…」标点也不自动豁免，需具备大格/非紧凑格距/局部或主观视角/
            // 微表情/双人构图/动作峰值等画面张力，或明确的强剧情悬念钩子。
            val tailTwo = ordered.takeLast(2)
            val hasVisualTailHook = tailTwo.any { sh ->
                val s = settingsByShotId[sh.id] ?: ShotImageSettings()
                s.panelRhythm == WebtoonPanelRhythm.LONG_EMOTION ||
                    s.panelRhythm == WebtoonPanelRhythm.FULL_BLEED_HERO ||
                    (s.gutterTransition != WebtoonGutterTransition.DEFAULT && s.gutterTransition != WebtoonGutterTransition.COMPACT) ||
                    s.cameraAngle == ShotCameraAngle.DETAIL_INSERT ||
                    s.cameraAngle == ShotCameraAngle.POV ||
                    s.povMode != ShotPovMode.NONE ||
                    s.detailInsertFocus != DetailInsertFocus.NONE ||
                    s.microExpression != WebtoonMicroExpression.NONE ||
                    s.twoShotStaging != TwoShotStaging.NONE ||
                    s.actionBeat == WebtoonActionBeat.PEAK
            }
            val strongHookCueRegex = Regex(
                """回头|门外|门把手|撞破|别走|停下|反转|真相|秘密|身份|遗嘱|怀孕|背叛|不速之客|枪声|爆炸|尖叫|救命|尸体|竟然|居然|怎么是你|不许走"""
            )
            val hasStrongTextHook = tailTwo.any { sh ->
                val effectiveMood = sh.emotionMood.trim().takeUnless { it == "紧张悬念" || it == "沉静叙事" }.orEmpty()
                strongHookCueRegex.containsMatchIn("${sh.dialogue.trim()} ${sh.narration.trim()} $effectiveMood")
            }
            if (!hasVisualTailHook && !hasStrongTextHook) {
                val firstTail = tailTwo.first()
                val lastTail = tailTwo.last()
                issues += WebtoonRhythmIssue(
                    kind = WebtoonRhythmIssueKind.WEAK_ENDING_HOOK,
                    startShotIndex = firstTail.shotIndex,
                    endShotIndex = lastTail.shotIndex,
                    firstShotId = lastTail.id,
                    summary = "话末最后 2 格（#${firstTail.shotIndex}–#${lastTail.shotIndex}）为常规平视收尾，缺少画面张力格与强悬念钩子（单有标点不足）",
                    suggestion = "建议将末镜设为跨屏/情绪大格、局部/POV特写或强双人压迫构图，并搭配门外撞破/回头反转等悬念钩子"
                )
            }
        }

        // 8. Action beat stagnation (>= 3 consecutive identical non-NONE beats)
        var beatStart = 0
        while (beatStart < ordered.size) {
            val beat = (settingsByShotId[ordered[beatStart].id] ?: ShotImageSettings()).actionBeat
            if (beat != WebtoonActionBeat.NONE) {
                var beatEnd = beatStart
                while (beatEnd + 1 < ordered.size &&
                    (settingsByShotId[ordered[beatEnd + 1].id] ?: ShotImageSettings()).actionBeat == beat
                ) {
                    beatEnd++
                }
                val beatLen = beatEnd - beatStart + 1
                if (beatLen >= 3) {
                    issues += WebtoonRhythmIssue(
                        kind = WebtoonRhythmIssueKind.FLAT_ACTION_BEAT_STREAK,
                        startShotIndex = ordered[beatStart].shotIndex,
                        endShotIndex = ordered[beatEnd].shotIndex,
                        firstShotId = ordered[beatStart].id,
                        summary = "镜 #${ordered[beatStart].shotIndex}–#${ordered[beatEnd].shotIndex} 连续 $beatLen 格停留在「${beat.label}」相位",
                        suggestion = "建议按「起势→接触→峰值→余韵」交替推进动作强度"
                    )
                }
                beatStart = beatEnd + 1
            } else {
                beatStart++
            }
        }

        // 9. Eye-line flip across consecutive same-scene shots
        for (i in 0 until ordered.lastIndex) {
            val prev = ordered[i]
            val cur = ordered[i + 1]
            val sameScene = prev.sceneId.isBlank() || cur.sceneId.isBlank() || prev.sceneId == cur.sceneId
            if (!sameScene) continue
            val prevEye = (settingsByShotId[prev.id] ?: ShotImageSettings()).eyeLine
            val curEye = (settingsByShotId[cur.id] ?: ShotImageSettings()).eyeLine
            val isHardFlip = (prevEye == WebtoonEyeLine.LOOKING_LEFT && curEye == WebtoonEyeLine.LOOKING_RIGHT) ||
                (prevEye == WebtoonEyeLine.LOOKING_RIGHT && curEye == WebtoonEyeLine.LOOKING_LEFT)
            val prevCharSet = prev.characterIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            val curCharSet = cur.characterIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            if (isHardFlip && prevCharSet.isNotEmpty() && prevCharSet == curCharSet) {
                issues += WebtoonRhythmIssue(
                    kind = WebtoonRhythmIssueKind.EYELINE_JUMP,
                    startShotIndex = prev.shotIndex,
                    endShotIndex = cur.shotIndex,
                    firstShotId = cur.id,
                    summary = "镜 #${prev.shotIndex}→#${cur.shotIndex} 同人物视线从「${prevEye.shortBadge}」突跳至「${curEye.shortBadge}」",
                    suggestion = "建议保持一致视线方向，或插入直视/俯仰反应格过渡"
                )
            }
        }

        return WebtoonRhythmAuditReport(ordered.size, issues, silentShotCount, silentShotRatio)
    }

    /**
     * 安全筛选适合转为「静音呼吸格」的候选镜头：
     * 优先纯旁白格与短语气词特写反应格，绝不自动清空长段核心对白。
     */
    fun buildSilentBreathingSuggestions(
        shots: List<StoryboardShot>,
        settingsByShotId: Map<String, ShotImageSettings>
    ): List<SilentBreathingCandidate> {
        val ordered = shots.sortedBy { it.shotIndex }
        val candidates = mutableListOf<SilentBreathingCandidate>()
        for (shot in ordered) {
            val dlg = shot.dialogue.trim()
            val nar = shot.narration.trim()
            if (dlg.isEmpty() && nar.isEmpty()) continue
            val s = settingsByShotId[shot.id] ?: ShotImageSettings()
            val isReactionShot = shot.scale == ShotScale.ECU ||
                shot.scale == ShotScale.CU ||
                s.cameraAngle == ShotCameraAngle.DETAIL_INSERT ||
                s.panelRhythm == WebtoonPanelRhythm.LONG_EMOTION
            when {
                dlg.isEmpty() && nar.isNotEmpty() && nar.length <= 28 -> {
                    candidates += SilentBreathingCandidate(
                        shotId = shot.id,
                        shotIndex = shot.shotIndex,
                        reason = if (isReactionShot) "特写纯旁白格可转画面静音停顿" else "短旁白过场可转视觉留白",
                        clearDialogue = false,
                        clearNarration = true
                    )
                }
                isReactionShot && dlg.isNotEmpty() && FILLER_INTERJECTION_REGEX.matches(dlg) -> {
                    candidates += SilentBreathingCandidate(
                        shotId = shot.id,
                        shotIndex = shot.shotIndex,
                        reason = "短叹词反应格可改纯拟声/静音眼神格",
                        clearDialogue = true,
                        clearNarration = nar.isNotEmpty() && nar.length <= 24
                    )
                }
            }
        }
        return candidates
    }

    /**
     * 为单调连拍段落生成非破坏性的破局优化方案（仅调整仍为默认平视+标准格的分镜）。
     */
    fun buildAutoOptimizePatches(
        shots: List<StoryboardShot>,
        settingsByShotId: Map<String, ShotImageSettings>
    ): Map<String, ShotImageSettings> {
        val ordered = shots.sortedBy { it.shotIndex }
        val patches = linkedMapOf<String, ShotImageSettings>()
        val angleCycle = listOf(ShotCameraAngle.DETAIL_INSERT, ShotCameraAngle.HIGH_ANGLE, ShotCameraAngle.LOW_ANGLE)
        var cycleIdx = 0

        var runStart = 0
        while (runStart < ordered.size) {
            val s = settingsByShotId[ordered[runStart].id] ?: ShotImageSettings()
            if (s.cameraAngle == ShotCameraAngle.EYE_LEVEL && s.panelRhythm == WebtoonPanelRhythm.STANDARD) {
                var runEnd = runStart
                while (runEnd + 1 < ordered.size) {
                    val nextS = settingsByShotId[ordered[runEnd + 1].id] ?: ShotImageSettings()
                    if (nextS.cameraAngle == ShotCameraAngle.EYE_LEVEL && nextS.panelRhythm == WebtoonPanelRhythm.STANDARD) {
                        runEnd++
                    } else break
                }
                val len = runEnd - runStart + 1
                if (len >= MONOTONOUS_THRESHOLD) {
                    var offset = 2
                    while (runStart + offset <= runEnd) {
                        val target = ordered[runStart + offset]
                        if (!isEstablishingShot(target)) {
                            val cur = settingsByShotId[target.id] ?: ShotImageSettings()
                            val nextAngle = angleCycle[cycleIdx % angleCycle.size]
                            val nextRhythm = if (cycleIdx % 2 == 0) WebtoonPanelRhythm.LONG_EMOTION else WebtoonPanelRhythm.COMPACT_BEAT
                            patches[target.id] = cur.copy(cameraAngle = nextAngle, panelRhythm = nextRhythm)
                            cycleIdx++
                        }
                        offset += 3
                    }
                    // 若周期点位全部落在建立镜头上，退而在段尾非建立镜头补情绪长格以维持节奏体检闭环
                    val runPatched = (runStart..runEnd).any { ordered[it].id in patches }
                    if (!runPatched) {
                        val fallbackShot = (runStart + 1..runEnd).reversed()
                            .map { ordered[it] }
                            .firstOrNull { !isEstablishingShot(it) }
                        if (fallbackShot != null) {
                            val cur = settingsByShotId[fallbackShot.id] ?: ShotImageSettings()
                            patches[fallbackShot.id] = cur.copy(panelRhythm = WebtoonPanelRhythm.LONG_EMOTION)
                            cycleIdx++
                        }
                    }
                }
                runStart = runEnd + 1
            } else {
                runStart++
            }
        }

        if (ordered.size >= LONG_CHAPTER_THRESHOLD) {
            val hasBreathing = ordered.any { shot ->
                val effective = patches[shot.id] ?: settingsByShotId[shot.id] ?: ShotImageSettings()
                effective.panelRhythm == WebtoonPanelRhythm.LONG_EMOTION ||
                    effective.panelRhythm == WebtoonPanelRhythm.FULL_BLEED_HERO
            }
            if (!hasBreathing) {
                val preferredClimax = ordered[(ordered.size * 2) / 3]
                val climax = if (!isEstablishingShot(preferredClimax)) {
                    preferredClimax
                } else {
                    ordered.filterNot(::isEstablishingShot).let { candidates ->
                        candidates.minByOrNull { kotlin.math.abs(it.shotIndex - preferredClimax.shotIndex) }
                            ?: ordered[(ordered.size * 2) / 3]
                    }
                }
                val cur = patches[climax.id] ?: settingsByShotId[climax.id] ?: ShotImageSettings()
                patches[climax.id] = cur.copy(panelRhythm = WebtoonPanelRhythm.LONG_EMOTION)
            }
        }
        for (i in 0 until ordered.lastIndex) {
            val prev = ordered[i]
            val cur = ordered[i + 1]
            val sameScene = prev.sceneId.isBlank() || cur.sceneId.isBlank() || prev.sceneId == cur.sceneId
            if (!sameScene) continue
            val prevS = patches[prev.id] ?: settingsByShotId[prev.id] ?: ShotImageSettings()
            val curS = patches[cur.id] ?: settingsByShotId[cur.id] ?: ShotImageSettings()
            if (prev.characterIds.toSet().intersect(cur.characterIds.toSet()).size >= 2) {
                val flipped = (prevS.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT &&
                    curS.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_RIGHT_RECEPTIVE_LEFT) ||
                    (prevS.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_RIGHT_RECEPTIVE_LEFT &&
                        curS.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT)
                if (flipped) {
                    patches[cur.id] = curS.copy(spatialAnchor = prevS.spatialAnchor)
                }
            }
        }
        return patches
    }
}
/**
 * 单镜级 LoRA 权重覆写：可在特定分镜临时拉高角色脸模 LoRA 或调整画风/光影 LoRA 权重。
 */
@Serializable
data class ShotLoraOverride(
    val name: String = "",
    val modelWeight: Float = 0.85f,
    val clipWeight: Float = 0.85f,
    val enabled: Boolean = true
)

/**
 * 单镜级 ControlNet 姿势骨架 / 景深 / 线稿参考配置。
 */
@Serializable
data class ShotControlNetOverride(
    val referenceImagePath: String = "",
    val preprocessor: ComfyUiControlNetPreprocessor = ComfyUiControlNetPreprocessor.OPENPOSE,
    val strength: Float = 0.70f,
    val endPercent: Float = 0.85f,
    val modelName: String = ""
)

/**
 * 将单镜的 LoRA 权重微调与 ControlNet 姿势骨架配置合并到 ComfyUI 模型配置中。
 */
fun ShotImageSettings.applyComfyOverrides(base: ImageModelConfig): ImageModelConfig {
    if (base.providerType != ImageProviderType.COMFYUI) return base
    val activeLoraOverrides = loraOverrides.filter { it.name.isNotBlank() }
    val cn = controlNetOverride?.takeIf { it.referenceImagePath.isNotBlank() }
    if (activeLoraOverrides.isEmpty() && cn == null) return base

    val mergedLoras = if (activeLoraOverrides.isEmpty()) {
        base.comfyUi.loras
    } else {
        val byName = LinkedHashMap<String, ComfyUiLoraEntry>()
        base.comfyUi.loras.forEach { entry ->
            byName[entry.name.trim().lowercase()] = entry
        }
        activeLoraOverrides.forEach { override ->
            val cleanName = override.name.trim()
            val key = cleanName.lowercase()
            val wModel = override.modelWeight.coerceIn(0f, 2f)
            val wClip = override.clipWeight.coerceIn(0f, 2f)
            val existing = byName[key]
            byName[key] = existing?.copy(
                modelWeight = wModel,
                clipWeight = wClip,
                enabled = override.enabled
            ) ?: ComfyUiLoraEntry(
                name = cleanName,
                modelWeight = wModel,
                clipWeight = wClip,
                enabled = override.enabled
            )
        }
        byName.values.toList()
    }

    val mergedControlNet = if (cn == null) {
        base.comfyUi.controlNet
    } else {
        base.comfyUi.controlNet.copy(
            enabled = true,
            modelName = cn.modelName.trim().ifBlank { base.comfyUi.controlNet.modelName },
            strength = cn.strength.coerceIn(0.05f, 2.0f),
            endPercent = cn.endPercent.coerceIn(0.1f, 1.0f),
            preprocessor = cn.preprocessor
        )
    }

    return base.copy(
        comfyUi = base.comfyUi.copy(
            loras = mergedLoras,
            controlNet = mergedControlNet
        )
    )
}
/**
 * 韩漫条漫气泡停靠区：用于局部特写/亲密构图避开面部、嘴唇、锁骨与交叠手部。
 */
@Serializable
enum class WebtoonBubblePlacement(
    val label: String,
    val shortBadge: String
) {
    BOTTOM("底部停靠", "底停"),
    TOP("顶部避脸", "顶避"),
    EDGE_SPLIT("上下错落(避中心)", "避中")
}

/**
 * 推进一阶仪态凌乱度（到达最高阶后保持不变）。
 */
fun WardrobeDishevelment.advanceOneStep(): WardrobeDishevelment {
    val all = WardrobeDishevelment.entries
    val nextIdx = (all.indexOf(this) + 1).coerceAtMost(all.lastIndex)
    return all[nextIdx]
}

/**
 * 一键继承上一镜的导演参数、画幅比例覆写、ControlNet 骨架与 LoRA 权重（保留本镜提示词、对白气泡、参考图与历史成图）。
 */
fun ShotImageSettings.inheritDirectionAndLoraFrom(
    previous: ShotImageSettings,
    advanceWardrobe: Boolean = false
): ShotImageSettings = copy(
    cameraAngle = previous.cameraAngle,
    panelRhythm = previous.panelRhythm,
    lightingPreset = previous.lightingPreset,
    twoShotStaging = previous.twoShotStaging,
    wardrobeState = if (advanceWardrobe) previous.wardrobeState.advanceOneStep() else previous.wardrobeState,
    dominantCharacterId = previous.dominantCharacterId,
    spatialAnchor = previous.spatialAnchor,
    characterWardrobeStates = if (advanceWardrobe) {
        previous.characterWardrobeStates.mapValues { (_, state) -> state.advanceOneStep() }
    } else {
        previous.characterWardrobeStates
    },
    negativePreset = previous.negativePreset,
    povMode = previous.povMode,
    microExpression = if (advanceWardrobe) previous.microExpression.advanceOneStep() else previous.microExpression,
    heightContrast = previous.heightContrast,
    detailInsertFocus = previous.detailInsertFocus,
    triadLayering = previous.triadLayering,
    actionBeat = previous.actionBeat,
    eyeLine = previous.eyeLine,
    poseTemplateTag = previous.poseTemplateTag,
    sfxStylePreset = previous.sfxStylePreset,
    bubbleStyle = previous.bubbleStyle,
    bubblePlacement = previous.bubblePlacement,
    denoiseStrength = previous.denoiseStrength,
    aspectRatioOverride = previous.aspectRatioOverride,
    seed = previous.seed,
    loraOverrides = previous.loraOverrides,
    controlNetOverride = previous.controlNetOverride
)
