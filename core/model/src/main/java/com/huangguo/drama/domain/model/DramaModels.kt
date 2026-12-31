package com.huangguo.drama.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class DramaGenre(val label: String) {
    ALL("全部"),
    NOVEL_GENERAL("长篇小说"),
    XIANXIA_FANTASY("仙侠玄幻"),
    HISTORICAL_EPIC("历史权谋"),
    SCI_FI_EPIC("科幻史诗"),
    SUSPENSE_MYSTERY("悬疑推理"),
    AI_COMIC("AI漫画"),
    DOMINEERING_CEO("霸总甜宠"),
    GOD_OF_WAR("战神逆袭"),
    ANCIENT_MYSTERY("古装悬疑"),
    CYBER_SCI_FI("末世脑洞"),
    MY_WORKS("我的作品")
}

@Serializable
enum class ShotScale(val label: String) {
    ECU("大特写"),
    CU("特写"),
    MS("中景"),
    WS("全景"),
    OTS("过肩构图")
}

@Serializable
enum class ShotStatus(val label: String) {
    DRAFT("待绘制"),
    QUEUED("排队中"),
    SUBMITTING("提交任务"),
    POLLING("云端绘图中"),
    DOWNLOADING("下载画稿"),
    COMPLETED("已出图"),
    FAILED("生成失败")
}

@Serializable
enum class ComicAspectRatio(
    val ratio: String,
    val displayName: String,
    val width: Int,
    val height: Int
) : AspectSpec {
    PORTRAIT_3_4("3:4", "3:4 页漫竖版", 960, 1280),
    PORTRAIT_4_5("4:5", "4:5 竖版特写", 896, 1120),
    PORTRAIT_9_16("9:16", "9:16 条漫长图", 720, 1280),
    TALL_1_2("1:2", "1:2 韩漫长竖格", 640, 1280),
    TALL_9_21("9:21", "9:21 极长竖格", 624, 1456),
    LANDSCAPE_16_9("16:9", "16:9 横版跨页", 1280, 720),
    LANDSCAPE_4_3("4:3", "4:3 页漫横版", 1024, 768),
    SQUARE_1_1("1:1", "1:1 正方形", 1024, 1024),
    LANDSCAPE_21_9("21:9", "21:9 超宽跨页", 1344, 576);

    override val ratioLabel: String get() = ratio
    override val widthRatio: Float get() = width.toFloat()
    override val heightRatio: Float get() = height.toFloat()
    val imageSize: String get() = "${width}x${height}"
    val isLandscape: Boolean get() = width >= height

    companion object {
        fun fromRatio(raw: String?): ComicAspectRatio {
            val cleaned = raw?.trim().orEmpty()
            return entries.firstOrNull { it.ratio == cleaned || it.name.equals(cleaned, ignoreCase = true) }
                ?: PORTRAIT_3_4
        }
    }
}

@Serializable
data class DramaProject(
    val id: String,
    val title: String,
    val genre: DramaGenre,
    val logline: String,
    val visualStyle: String = "精致国漫厚涂质感，清晰线稿与戏剧光影，忠实原著角色与分格构图",
    val aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio,
    val defaultProviderId: String = "local_keyframe",
    val coverColorStart: Long = 0xFFFFB800,
    val coverColorEnd: Long = 0xFFEA580C,
    val updatedAt: Long = System.currentTimeMillis(),
    val storyBibleNotes: String = ""
)

@Serializable
enum class CharacterRoleTier(val label: String, val priority: Int) {
    MAIN("主角", 3),
    SUPPORTING("配角", 2),
    MINOR("龙套", 1);

    companion object {
        fun fromRaw(raw: String?, fallback: CharacterRoleTier = SUPPORTING): CharacterRoleTier {
            val cleaned = raw?.trim().orEmpty().uppercase()
            return when (cleaned) {
                "MAIN", "PROTAGONIST", "LEAD", "核心", "主角", "男主", "女主", "主要" -> MAIN
                "SUPPORTING", "IMPORTANT", "SECONDARY", "配角", "重要配角", "反派" -> SUPPORTING
                "MINOR", "EXTRA", "BACKGROUND", "龙套", "路人", "次要", "背景" -> MINOR
                else -> entries.firstOrNull { it.name == cleaned } ?: fallback
            }
        }
    }
}

@Serializable
data class CharacterAsset(
    val id: String,
    val projectId: String,
    val name: String,
    val roleTag: String, // e.g., "男主", "反派千金"
    val appearancePrompt: String, // Consistency anchor injected into comic panel prompt
    val wardrobePrompt: String,
    val referenceImageUrl: String = "",
    val accentColor: Long = 0xFFFFB800,
    val outfitState: String = "",
    val aliases: List<String> = emptyList(),
    val roleTier: CharacterRoleTier = CharacterRoleTier.SUPPORTING
)

@Serializable
data class SceneAsset(
    val id: String,
    val projectId: String,
    val name: String, // e.g., "暴雨天穹大厦门口"
    val environmentPrompt: String,
    val lightingStyle: String = "霓虹冷青与暖金强对比",
    val referenceImageUrl: String = "",
    val localImagePath: String = ""
)

@Serializable
data class Episode(
    val id: String,
    val projectId: String,
    val episodeNumber: Int,
    val title: String,
    val synopsis: String,
    val hookEnding: String = "",
    val exportedComicPath: String = "",
    val exportedAt: Long = 0L,
    val storyMemorySummary: String = "",
    val sourceNovelText: String = ""
)

@Serializable
data class StoryboardShot(
    val id: String,
    val episodeId: String,
    val projectId: String,
    val shotIndex: Int,
    val scale: ShotScale = ShotScale.MS,
    val characterIds: List<String> = emptyList(),
    val visualPrompt: String,
    val dialogue: String,
    val emotionMood: String = "紧张悬念",
    val providerId: String = "local_keyframe",
    val modelName: String = "",
    val status: ShotStatus = ShotStatus.DRAFT,
    val progressPercent: Int = 0,
    val remoteTaskId: String = "",
    val errorMessage: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    val sceneId: String = "",
    val keyframeLocalPath: String = "",
    val remotePollEndpoint: String = "",
    val narration: String = ""
)
