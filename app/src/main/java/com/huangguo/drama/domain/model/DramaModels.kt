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
    AI_COMIC("AI漫剧"),
    DOMINEERING_CEO("霸总甜宠"),
    GOD_OF_WAR("战神逆袭"),
    ANCIENT_MYSTERY("古装悬疑"),
    CYBER_SCI_FI("末世脑洞"),
    MY_WORKS("我的作品")
}

@Serializable
enum class CameraMovement(val label: String, val promptHint: String) {
    PUSH_IN("推进特写", "slow dolly push in, dramatic close-up"),
    PULL_OUT("拉远全景", "cinematic pull back reveal wide shot"),
    ORBIT("环绕运镜", "smooth 360 orbital tracking shot"),
    FOLLOW("跟拍穿梭", "dynamic handheld follow shot"),
    PAN_UP("仰拍压迫", "low angle upward tilt, imposing presence"),
    FIXED("固定机位", "locked tripod steady cinematic frame")
}

@Serializable
enum class ShotScale(val label: String) {
    ECU("大特写"),
    CU("特写"),
    MS("中景"),
    WS("全景"),
    OTS("过肩镜")
}

@Serializable
enum class SubtitleStylePreset(
    val id: String,
    val label: String,
    val fillColorHex: Long,
    val strokeColorHex: Long,
    val bgColorHex: Long
) {
    HONGGUO_GOLD("hongguo_gold", "红果爆款黄", 0xFFFFD84D, 0xFF000000, 0x00000000),
    SUSPENSE_RED("suspense_red", "悬疑白字红底", 0xFFFFFFFF, 0xFF1A0000, 0xCC991B1B),
    ANCIENT_AMBER("ancient_amber", "古风鎏金影", 0xFFFDE68A, 0xFF291808, 0x991C1917),
    CLEAN_WHITE("clean_white", "电影极简白", 0xFFFFFFFF, 0xFF000000, 0x80000000);

    companion object {
        fun fromId(id: String): SubtitleStylePreset =
            entries.firstOrNull { it.id == id } ?: HONGGUO_GOLD
    }
}

@Serializable
enum class ShotStatus(val label: String) {
    DRAFT("待生成"),
    QUEUED("排队中"),
    SUBMITTING("提交任务"),
    POLLING("云端渲染中"),
    DOWNLOADING("下载视频"),
    COMPLETED("已成片"),
    FAILED("生成失败")
}

@Serializable
enum class VideoAspectRatio(
    val ratio: String,
    val displayName: String,
    val width: Int,
    val height: Int
) {
    LANDSCAPE_16_9("16:9", "16:9 电影宽屏", 1280, 720),
    CINEMA_21_9("21:9", "2.39:1 宽银幕", 1280, 540),
    PORTRAIT_9_16("9:16", "9:16 竖屏", 720, 1280);

    val imageSize: String get() = "${width}x${height}"
    val isLandscape: Boolean get() = width >= height

    companion object {
        fun fromRatio(raw: String?): VideoAspectRatio {
            val cleaned = raw?.trim().orEmpty()
            return entries.firstOrNull { it.ratio == cleaned || it.name.equals(cleaned, ignoreCase = true) }
                ?: LANDSCAPE_16_9
        }
    }
}

@Serializable
data class DramaProject(
    val id: String,
    val title: String,
    val genre: DramaGenre,
    val logline: String,
    val visualStyle: String = "电影级真人写实质感，35mm自然光影，16:9长篇小说影视化构图",
    val aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
    val defaultProviderId: String = "local_demo",
    val coverColorStart: Long = 0xFFFFB800,
    val coverColorEnd: Long = 0xFFEA580C,
    val isPublishedToTheater: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
    val narratorVoiceId: String = "zh_male_calm",
    val storyBibleNotes: String = ""
)

@Serializable
data class CharacterAsset(
    val id: String,
    val projectId: String,
    val name: String,
    val roleTag: String, // e.g., "男主", "反派千金"
    val appearancePrompt: String, // Consistency anchor injected into video prompt
    val wardrobePrompt: String,
    val referenceImageUrl: String = "",
    val voiceStyle: String = "磁性低沉青年音",
    val accentColor: Long = 0xFFFFB800,
    val voiceId: String = "zh_male_calm",
    val voiceReferencePath: String = "",
    val voiceReferenceUrl: String = "",
    val outfitState: String = ""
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
data class ShotTake(
    val id: String,
    val shotId: String,
    val projectId: String,
    val providerId: String,
    val modelName: String = "",
    val remoteVideoUrl: String = "",
    val localVideoPath: String,
    val isSelected: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val note: String = ""
)

@Serializable
data class Episode(
    val id: String,
    val projectId: String,
    val episodeNumber: Int,
    val title: String,
    val synopsis: String,
    val hookEnding: String = "",
    val exportedVideoPath: String = "",
    val exportedAt: Long = 0L,
    val bgmStyle: String = "悬疑燃向",
    val burnSubtitles: Boolean = true,
    val storyMemorySummary: String = "",
    val subtitleStyleId: String = SubtitleStylePreset.HONGGUO_GOLD.id,
    val sourceNovelText: String = ""
)

@Serializable
data class StoryboardShot(
    val id: String,
    val episodeId: String,
    val projectId: String,
    val shotIndex: Int,
    val scale: ShotScale = ShotScale.MS,
    val cameraMovement: CameraMovement = CameraMovement.PUSH_IN,
    val characterIds: List<String> = emptyList(),
    val visualPrompt: String,
    val dialogue: String,
    val emotionMood: String = "紧张悬念",
    val durationSeconds: Int = 5,
    val firstFrameUrl: String = "",
    val lastFrameUrl: String = "",
    val providerId: String = "local_demo",
    val modelName: String = "",
    val status: ShotStatus = ShotStatus.DRAFT,
    val progressPercent: Int = 0,
    val remoteTaskId: String = "",
    val remoteVideoUrl: String = "",
    val localVideoPath: String = "",
    val errorMessage: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    val sceneId: String = "",
    val keyframeLocalPath: String = "",
    val localAudioPath: String = "",
    val audioDurationMs: Long = 0L,
    val lipSyncedVideoPath: String = "",
    val remotePollEndpoint: String = "",
    val sfxCue: String = "",
    val transitionType: String = "cut",
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val audioOffsetMs: Long = 0L,
    val narration: String = ""
)

@Serializable
data class DanmakuComment(
    val id: String,
    val text: String,
    val timeOffsetMs: Long,
    val colorHex: Long = 0xFFFFFFFF,
    val isHighlight: Boolean = false
)

@Serializable
data class TheaterDramaItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val genre: DramaGenre,
    val totalEpisodes: Int,
    val updatedEpisodes: Int,
    val rating: Float,
    val hotScoreLabel: String, // e.g. "2840万热度"
    val modelBadge: String,    // e.g. "Seedance 2.0" / "可灵 v2"
    val rankNumber: Int? = null,
    val isFollowed: Boolean = false,
    val isUserCreated: Boolean = false,
    val sourceProjectId: String? = null,
    val coverPaletteStart: Long,
    val coverPaletteEnd: Long,
    val tags: List<String> = emptyList()
)

@Serializable
data class TheaterEpisodeItem(
    val id: String,
    val dramaId: String,
    val episodeNumber: Int,
    val title: String,
    val synopsis: String,
    val videoUri: String,
    val durationMs: Long = 8000L,
    val likesCount: Int = 12800,
    val isLiked: Boolean = false,
    val modelLabel: String = "本地演练引擎",
    val danmakuList: List<DanmakuComment> = emptyList()
)
