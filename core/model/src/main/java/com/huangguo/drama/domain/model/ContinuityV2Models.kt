package com.huangguo.drama.domain.model

import kotlinx.serialization.Serializable

/** 场次/章首转场类型（驱动状态衰减、端侧比例留白与视觉转场模板） */
@Serializable
enum class SceneTransitionType(
    val defaultGutterWidthRatio: Float // 相对画幅宽度 W 的留白比例（0.6W~3.75W）
) {
    SEAMLESS(0.6f),        // 无缝衔接：紧接上一格/上一话
    SAME_DAY_LATER(1.2f),  // 同日稍后：换场或过数小时
    NEXT_DAY(2.0f),        // 次日过夜：2~3屏静默留白 + 时间字幕条
    TIME_SKIP(2.5f),       // 大跨度时间跳跃：数日/数月/数年
    POV_SWITCH(1.5f),      // 多视角切换：原支线角色状态冻结，推荐 Match Cut
    FLASHBACK(2.5f)        // 回忆杀/梦境：进入黑底沙箱，绝不写回主时间线
}

/** 场内主光源方向（对应韩漫分镜每格光源箭头，防人物/背景光影打架） */
@Serializable
enum class LightDirection {
    AUTO, FRONT_SOFT, LEFT_TOP, RIGHT_TOP, BACK_RIM, OVERHEAD, LOW_DRAMATIC
}

/** 镜头制作分级（联动每镜独立选模型：核心镜重资产、过渡镜保效率） */
@Serializable
enum class ShotPriorityTier { KEY_SHOT, TRANSITION_SHOT }

/** 场次色彩脚本预设（对应韩漫 Color Script 与情绪色板） */
@Serializable
data class ColorScriptPreset(
    val id: String,
    val label: String,          // 如 "日常清透" / "冷青雨夜" / "低饱和回忆" / "高对比激战"
    val lightingTokens: String, // 注入 PromptCompiler 的主光影与色温词
    val gutterColorHex: Long = 0xFFFFFFFF // 现实时空白底，回忆杀自动切 0xFF0E0E12 黑底
)

/** 章内场次块：环境、光源、180°轴线与转场重置的基本单元 */
@Serializable
data class SceneBlock(
    val blockId: String,
    val sourceChapterId: String,
    val startShotIndex: Int,
    val endShotIndex: Int,
    val sceneId: String = "",
    val sceneName: String = "",
    val cameraPresetId: String = "",       // 命中高频场景多机位预设
    val bankEstablishingPath: String = "", // 可复用的“银行定场空镜”路径
    val transitionFromPrev: SceneTransitionType = SceneTransitionType.SEAMLESS,
    val lightDirection: LightDirection = LightDirection.AUTO,
    val colorScriptId: String = "",
    val stageLeftCharacterIds: List<String> = emptyList(),  // 180°轴线：场内固定在左侧朝右的角色
    val stageRightCharacterIds: List<String> = emptyList(), // 180°轴线：场内固定在右侧朝左的角色
    val isFlashback: Boolean = false
)

@Serializable
enum class ContinuityDeltaOp { SET, UPDATE, CLEAR }

@Serializable
enum class SalienceLevel { HIGH, MEDIUM, LOW }

@Serializable
enum class PersistenceScope { PERMANENT, ARC, DAY, SCENE }

@Serializable
enum class ReviewStatus { AUTO_ACCEPTED, PENDING_REVIEW, CONFIRMED, DISMISSED }

/** 扩展连续性类别：在原有6类基础上补齐称呼关系、战斗战损与场地破损阶梯 */
@Serializable
enum class ContinuityV2Category {
    COSTUME,
    INJURY_MAKEUP,
    DAMAGE_TIER,          // 战斗题材单调递增战损阶梯（0完好 -> 1轻损 -> 2破甲血迹 -> 3重创）
    PROP,
    WEATHER_TIME,
    LOCATION_STATE,
    ARENA_DESTRUCTION,    // 长线Boss战场地破损阶梯（0完好 -> 1龟裂 -> 2坍塌废墟）
    AGE_STAGE,
    RELATIONSHIP_ADDRESS, // 二维称呼矩阵（slotSuffix = "targetCharId"）
    INTIMATE_RESIDUE      // 亲密残留态（湿发/微汗/红痕/咬痕/余韵绯红，slotSuffix = 部位或类型）
}

@Serializable
data class ContinuityDeltaEvent(
    val id: String,
    val sourceChapterId: String,
    val episodeNumber: Int,
    val shotIndex: Int,
    val op: ContinuityDeltaOp,
    val category: ContinuityV2Category,
    val subjectId: String,            // CharacterAsset.id / SceneAsset.id / "GLOBAL"
    val subjectName: String,
    val slotSuffix: String = "",      // 道具名 / 伤势部位 / 称呼对象ID；单槽位类别置空 ""
    val visualTag: String = "",       // ≤32字面向生图的规范视觉短语（或称呼文本）
    val numericTier: Int? = null,     // DAMAGE_TIER / ARENA_DESTRUCTION 的单调递增值
    val variantId: String? = null,    // 强绑定 CharacterVisualVariant.id
    val scope: PersistenceScope = PersistenceScope.SCENE,
    val salience: SalienceLevel = SalienceLevel.HIGH,
    val evidenceQuote: String = "",
    val confidence: Float = 0.85f,
    val reviewStatus: ReviewStatus = ReviewStatus.AUTO_ACCEPTED
)

/** 单章并行产出的局部连续性事件包 */
@Serializable
data class ChapterContinuityEvents(
    val projectId: String,
    val episodeId: String,
    val sourceChapterId: String,
    val episodeNumber: Int,
    val openingTransition: SceneTransitionType = SceneTransitionType.SEAMLESS,
    val sceneBlocks: List<SceneBlock> = emptyList(),
    val events: List<ContinuityDeltaEvent> = emptyList(),
    val shotPriorities: Map<Int, ShotPriorityTier> = emptyMap(), // key = shotIndex
    val tailAnchorImagePath: String = "",
    val hookEndingSummary: String = "", // 联动 Episode.hookEnding 供下话首镜回钩
    val generatedByLlm: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/** 伏笔与改编偏移账本（防第25话删减在第90话引爆逻辑雷） */
@Serializable
enum class ForeshadowingStatus { OPEN, RESOLVED, CUT_IN_ADAPTATION }

@Serializable
data class ForeshadowingEntry(
    val id: String,
    val projectId: String,
    val plantedEpisode: Int,
    val resolvedEpisode: Int? = null,
    val relatedEntityIds: List<String> = emptyList(), // 关联角色/道具/场景ID
    val visualCue: String,                            // 需保留的视觉伏笔（如"银戒内侧蛇纹"）
    val adaptationNote: String = "",                  // 相对原著的删改说明
    val status: ForeshadowingStatus = ForeshadowingStatus.OPEN
)

/** 角色扩展侧车：不变量/变量分层、禁止项、惯用手与语气卡 */
@Serializable
data class CharacterContinuityProfile(
    val characterId: String,
    val immutableIdentityAnchor: String, // 跨年龄绝对不变量（瞳色/发色/眉眼/永久特征），零改写逐字注入
    val negativeAnchor: String = "",     // 角色专属禁止项（如"禁止掀开刘海、禁止摘掉眼镜"）
    val dominantHand: String = "RIGHT",  // 动作戏武器惯用手（LEFT / RIGHT）
    val signatureVfxColor: String = "",  // 招牌特效/魔力色（可由 CharacterAsset.accentColor 映射）
    val voiceCard: String = "",          // 5~6行语气卡（含第一人称、句长、情绪变化与1~2句禁说台词）
    val neverSayExamples: List<String> = emptyList(),
    val speechFingerprint: String = "",  // 综合说话指纹/腔调约束
    val selfPronoun: String = "",        // 固定第一人称自称（如 本座/朕/在下/我）
    val catchphrases: List<String> = emptyList(), // 常用口癖/高频尾音
    val sentenceStyle: String = "",      // 句式特征（如 冷淡祈使短句/慵懒反问）
    val voicePresetId: String = ""       // 绑定的 SpeechFingerprintPreset.name
)

/** 高频场景的多机位参考图预设与银行空镜（对应 SketchUp Scene Tab + Bank Cut） */
@Serializable
data class SceneCameraPreset(
    val presetId: String,
    val sceneId: String,
    val label: String,           // "定场全景" / "正反打左" / "正反打右" / "仰拍门口"
    val lightingVariant: String, // "DAY" / "NIGHT" / "RAIN" / "DUSK"
    val isBankCut: Boolean = false,
    val referenceImagePath: String
)

/** 项目级世界观考据锁 + 平台级矢量气泡全局样式锁 */
@Serializable
data class ProjectVisualStandards(
    val projectId: String,
    val worldStyleLock: String = "",      // 时代建筑与器物白名单（≤60字）
    val worldForbiddenTokens: String = "",// 时代黑名单（如古风/西幻自动屏蔽现代拉链/电器/英文招牌）
    val bubbleStrokeWidthDp: Float = 1.6f,
    val bubbleTailWidthDp: Float = 8f,
    val bubbleInnerPaddingChars: Float = 1.5f, // 守恒1~2字符内边距
    val maxBubblesPerShot: Int = 3,            // 单格红线：不超过3个气泡
    val preferOvalBubbleForLocalization: Boolean = true,
    val exportTargetWidthPx: Int = 800,        // 690 / 720 / 800px 平台规格
    val maxSliceHeightPx: Int = 1280,          // 智能留白切片单张限高
    val forceSrgbOutput: Boolean = true        // 多后端统一 sRGB IEC61966-2.1
)

/** 状态来源追溯（供 UI 显示来源角标，并辅助排查哪一章触发了当前状态） */
@Serializable
enum class StateProvenanceKind {
    SHOT_OVERRIDE_PIN,      // 单镜微操作锁定
    LEGACY_MANUAL_ENTRY,    // 旧台账 ContinuityOrigin.MANUAL 升格
    CURRENT_EPISODE_EVENT,  // 本话前置镜头事件触发
    INHERITED_PREV_EPISODE, // 承接自前序话数
    ARC_BASELINE            // 源自 Season Rebase 阶段基线
}

@Serializable
data class StateProvenance(
    val kind: StateProvenanceKind,
    val sourceEpisodeNumber: Int,
    val sourceShotIndex: Int? = null,
    val sourceEventId: String = "",
    val badgeLabel: String = "" // 如 "承接第4话" / "第3镜触发" / "手动锁" / "第20话基线"
)

/** Fold 后的单条生效状态（对应唯一 slotKey） */
@Serializable
data class ActiveContinuityState(
    val slotKey: String,               // 格式: "${category.name}|${subjectId}|${normalizedSlotSuffix}"
    val category: ContinuityV2Category,
    val subjectId: String,
    val subjectName: String,
    val slotSuffix: String = "",
    val visualTag: String,
    val numericTier: Int? = null,
    val variantId: String? = null,
    val scope: PersistenceScope,
    val salience: SalienceLevel,
    val reviewStatus: ReviewStatus = ReviewStatus.AUTO_ACCEPTED,
    val provenance: StateProvenance
)

/** 每 20~30 章固化一次的阶段基线（Season Rebase，截断 Fold 链长度） */
@Serializable
data class ArcBaselineCheckpoint(
    val id: String,
    val projectId: String,
    val effectiveFromEpisode: Int,          // 从该话起（含）以此基线为起点计算
    val sourceChapterId: String = "",
    val label: String = "",                 // 如 "第一季完结·成年线基线"
    val baselineStates: List<ActiveContinuityState> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

/** 单镜级人工微操作动作 */
@Serializable
enum class ShotOverrideAction {
    SUPPRESS_THIS_SHOT,   // 仅本镜忽略该 slotKey，不影响下一镜继承
    CLEAR_FROM_THIS_SHOT, // 从本镜起永久解除该 slotKey（等价于注入高优 CLEAR）
    PIN_FROM_THIS_SHOT    // 从本镜起强制锁定该 slotKey 为指定状态（等价于高优 SET）
}

/** 单镜级微操作记录 */
@Serializable
data class ShotContinuityOverride(
    val id: String,
    val projectId: String,
    val episodeId: String,
    val episodeNumber: Int,
    val shotIndex: Int,
    val slotKey: String,
    val action: ShotOverrideAction,
    val pinnedCategory: ContinuityV2Category? = null,
    val pinnedSubjectId: String = "",
    val pinnedSubjectName: String = "",
    val pinnedSlotSuffix: String = "",
    val pinnedVisualTag: String = "",
    val pinnedNumericTier: Int? = null,
    val pinnedVariantId: String? = null,
    val pinnedScope: PersistenceScope = PersistenceScope.ARC,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/** 单个分镜的最终归约态：PromptCompiler、ComicGenerationPipeline 与 UI 的唯一消费对象 */
@Serializable
data class ResolvedShotContinuity(
    val episodeId: String,
    val episodeNumber: Int,
    val shotIndex: Int,
    val sceneBlock: SceneBlock? = null,
    val activeStates: List<ActiveContinuityState> = emptyList(),
    /** 强绑定角色变体映射：characterId -> CharacterVisualVariant.id，直接压制基础 wardrobePrompt */
    val activeCostumeVariantByChar: Map<String, String> = emptyMap(),
    /** 仅相对上镜/参考图发生变化的增量状态（I2I 专用，防重复堆词引发重绘漂移） */
    val deltaOnlyForI2I: List<ActiveContinuityState> = emptyList(),
    /** 当前生效的二维称呼映射："speakerCharId->targetCharId" -> 称呼文本 */
    val activeAddresses: Map<String, String> = emptyMap(),
    val lightDirection: LightDirection = LightDirection.AUTO,
    val colorScriptId: String = "",
    val stageLeftCharacterIds: List<String> = emptyList(),
    val stageRightCharacterIds: List<String> = emptyList(),
    val shotPriorityTier: ShotPriorityTier = ShotPriorityTier.TRANSITION_SHOT,
    val recommendedAnchorImagePath: String = "", // 优先推荐银行空镜 / 场景机位图 / 上章尾锚点图
    val isFlashback: Boolean = false
)

/** ContinuityV2Store 单个项目落盘的完整侧车根对象 */
@Serializable
data class ContinuityV2ProjectSnapshot(
    val schemaVersion: Int = 1,
    val projectId: String,
    val visualStandards: ProjectVisualStandards = ProjectVisualStandards(projectId = projectId),
    val colorScripts: List<ColorScriptPreset> = emptyList(),
    val characterProfiles: List<CharacterContinuityProfile> = emptyList(),
    val sceneCameraPresets: List<SceneCameraPreset> = emptyList(),
    val sceneSpatialAnchors: List<SceneSpatialAnchor> = emptyList(),
    val chapters: List<ChapterContinuityEvents> = emptyList(),
    val baselines: List<ArcBaselineCheckpoint> = emptyList(),
    val shotOverrides: List<ShotContinuityOverride> = emptyList(),
    val foreshadowings: List<ForeshadowingEntry> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)
