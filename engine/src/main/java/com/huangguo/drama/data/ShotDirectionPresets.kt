package com.huangguo.drama.data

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
        promptDirective = "情绪局部插入特写，浅景深聚焦关键细节（如微颤手指、紧攥衣角、泛红耳尖、锁骨水珠、轻咬唇瓣或眼神微动），弱化背景以放大情绪张力"
    )
}

/**
 * 竖屏条漫格高与阅读节奏标签。
 */
@Serializable
enum class WebtoonPanelRhythm(
    val label: String,
    val shortBadge: String,
    val promptDirective: String
) {
    STANDARD(
        label = "标准竖格",
        shortBadge = "标准格",
        promptDirective = ""
    ),
    COMPACT_BEAT(
        label = "紧凑对话格",
        shortBadge = "紧凑格",
        promptDirective = "条漫紧凑快节奏分格构图，主体居中偏下紧凑排布，顶部预留干净对白气泡留白区，信息直给利落"
    ),
    LONG_EMOTION(
        label = "情绪长格",
        shortBadge = "情绪长格",
        promptDirective = "条漫纵向延伸情绪长格构图，上下保留舒展的呼吸留白与渐变光影过渡，引导读者竖屏下滑放慢节奏感受氛围"
    ),
    FULL_BLEED_HERO(
        label = "跨屏出血大格",
        shortBadge = "跨屏大格",
        promptDirective = "条漫高潮跨屏出血大格构图，满幅视觉冲击与纵深透视，弱化边框束缚，高密度刻画核心人物神态与光影层次"
    )
}

/**
 * 顶通系现代韩漫光影与防跑偏预设。
 */
@Serializable
enum class WebtoonLightingPreset(
    val label: String,
    val shortBadge: String,
    val positiveDirective: String,
    val antiDriftNegativeTokens: String
) {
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
    )
}
