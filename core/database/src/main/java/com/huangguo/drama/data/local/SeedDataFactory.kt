package com.huangguo.drama.data.local

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot

data class SeedDataBundle(
    val projects: List<DramaProject>,
    val characters: List<CharacterAsset>,
    val scenes: List<SceneAsset>,
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>
)

object SeedDataFactory {

    suspend fun seedIfEmpty(dao: DramaDao) {
        if (dao.countProjects() > 0) return
        val bundle = createSeedBundle()
        dao.seedInitialDataAtomic(
            projects = bundle.projects.map { it.toEntity() },
            characters = bundle.characters.map { it.toEntity() },
            scenes = bundle.scenes.map { it.toEntity() },
            episodes = bundle.episodes.map { it.toEntity() },
            shots = bundle.shots.map { it.toEntity() }
        )
    }

    fun createSeedBundle(now: Long = System.currentTimeMillis()): SeedDataBundle {
        val projectId = "proj_comic_starter"
        val project = DramaProject(
            id = projectId,
            title = "雨夜青锋·漫改示例",
            genre = DramaGenre.AI_COMIC,
            logline = "暴雨倾盆的古城阁楼上，失忆剑客与神秘画师重逢，揭开被封印的画卷秘辛。",
            visualStyle = "精致国漫厚涂质感，清晰墨线与戏剧光影，3:4 漫画竖版构图",
            aspectRatio = ComicAspectRatio.PORTRAIT_3_4.ratio,
            defaultProviderId = "local_keyframe",
            coverColorStart = 0xFFC05A3B,
            coverColorEnd = 0xFF231F1B,
            updatedAt = now,
            storyBibleNotes = "世界观：古风奇幻画境；主角：沈砚（失忆剑客）、林微（秘境画师）。"
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_shen_yan",
                projectId = projectId,
                name = "沈砚",
                roleTag = "男主·剑客",
                appearancePrompt = "黑发高束，剑眉星目，右颊有浅淡旧疤，冷峻坚毅，国漫精致线稿",
                wardrobePrompt = "玄色织暗纹劲装，披深灰防雨斗篷，腰佩青铜长剑",
                accentColor = 0xFFC05A3B,
                roleTier = CharacterRoleTier.MAIN
            ),
            CharacterAsset(
                id = "char_lin_wei",
                projectId = projectId,
                name = "林微",
                roleTag = "女主·画师",
                appearancePrompt = "乌黑长发半挽木簪，清冷杏眼，手持朱砂画笔，国漫水墨厚涂质感",
                wardrobePrompt = "月白交领长裙，外罩靛青薄纱披帛，袖口沾有淡淡墨渍",
                accentColor = 0xFF2E7D6B,
                roleTier = CharacterRoleTier.MAIN
            )
        )
        val scenes = listOf(
            SceneAsset(
                id = "scene_rain_pavilion_exterior",
                projectId = projectId,
                name = "古城阁楼·雨夜外景",
                environmentPrompt = "暴雨倾盆的古城木质阁楼外景，飞檐滴水，青石长街积水倒映灯火，阁楼木门半掩",
                lightingStyle = "冷青雨夜环境光与门缝暖黄灯火对比"
            ),
            SceneAsset(
                id = "scene_rain_pavilion_interior",
                projectId = projectId,
                name = "阁楼画室·烛火内景",
                environmentPrompt = "古旧木质阁楼画室，案上长卷墨迹未干，窗外暴雨敲打窗棂，烛火摇曳",
                lightingStyle = "暖黄烛火主光与窗外冷青雨夜轮廓光"
            )
        )
        val ep1Id = "ep_comic_starter_1"
        val episodes = listOf(
            Episode(
                id = ep1Id,
                projectId = projectId,
                episodeNumber = 1,
                title = "第1话：雨夜画阁",
                synopsis = "暴雨之夜，沈砚推开阁楼木门，见林微正以朱砂落笔，画中人影竟与他一模一样。",
                hookEnding = "画卷突然泛起金光，门外传来急促的铁甲脚步声。",
                sourceNovelText = "暴雨如注，沈砚推开吱呀作响的阁楼木门。灯火摇曳间，林微执笔而立，案上长卷墨迹未干。\n“你终于来了。”林微抬眸，目光落在他腰间青锋之上。\n“这幅画里的人，为何是我？”沈砚沉声问道。"
            )
        )
        val shots = listOf(
            StoryboardShot(
                id = "shot_comic_1",
                episodeId = ep1Id,
                projectId = projectId,
                shotIndex = 1,
                scale = ShotScale.WS,
                characterIds = listOf("char_shen_yan"),
                sceneId = "scene_rain_pavilion_exterior",
                visualPrompt = "暴雨倾盆的古城阁楼外景，玄衣剑客沈砚推开木门，暖黄灯火从门缝洒出，国漫厚涂",
                dialogue = "",
                narration = "暴雨如注，沈砚推开吱呀作响的阁楼木门。",
                emotionMood = "悬疑沉静",
                status = ShotStatus.DRAFT,
                updatedAt = now
            ),
            StoryboardShot(
                id = "shot_comic_2",
                episodeId = ep1Id,
                projectId = projectId,
                shotIndex = 2,
                scale = ShotScale.CU,
                characterIds = listOf("char_lin_wei"),
                sceneId = "scene_rain_pavilion_interior",
                visualPrompt = "暖黄烛火映照下，月白长裙画师林微抬眸回望，手执朱砂画笔，国漫精致特写",
                dialogue = "你终于来了。",
                narration = "",
                emotionMood = "神秘克制",
                status = ShotStatus.DRAFT,
                updatedAt = now
            )
        )
        return SeedDataBundle(
            projects = listOf(project),
            characters = characters,
            scenes = scenes,
            episodes = episodes,
            shots = shots
        )
    }
}
