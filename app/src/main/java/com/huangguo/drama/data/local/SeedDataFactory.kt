package com.huangguo.drama.data.local

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DanmakuComment
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem

data class SeedDataBundle(
    val project: DramaProject,
    val characters: List<CharacterAsset>,
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>,
    val dramas: List<TheaterDramaItem>,
    val theaterEpisodes: List<TheaterEpisodeItem>
)

object SeedDataFactory {

    suspend fun seedIfEmpty(dao: DramaDao, cacheDirPath: String) {
        if (dao.countTheaterDramas() > 0 && dao.countTheaterEpisodes() > 0) return
        val bundle = createSeedBundle(cacheDirPath)
        dao.seedInitialDataAtomic(
            project = bundle.project.toEntity(),
            characters = bundle.characters.map { it.toEntity() },
            episodes = bundle.episodes.map { it.toEntity() },
            shots = bundle.shots.map { it.toEntity() },
            dramas = bundle.dramas.map { it.toEntity() },
            theaterEpisodes = bundle.theaterEpisodes.map { it.toEntity() }
        )
    }

    fun createSeedBundle(cacheDirPath: String): SeedDataBundle {
        val normalizedCacheDir = cacheDirPath.trim().trimEnd('/')
        fun mediaUri(fileName: String): String =
            if (normalizedCacheDir.isBlank()) fileName else "$normalizedCacheDir/$fileName"

        val starterProjectId = "proj_cyber_son_in_law"
        val starterProject = DramaProject(
            id = starterProjectId,
            title = "赛博赘婿：零点逆袭",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "被顾家退婚当夜，外卖员林渊觉醒了新长安地下算力帝国的最高权限密钥。",
            visualStyle = "新中式赛博朋克短剧，霓虹雨夜冷青与豪门大厅暖金强烈对撞，9:16竖屏电影质感",
            aspectRatio = "9:16",
            defaultProviderId = "local_demo",
            coverColorStart = 0xFFFFB800,
            coverColorEnd = 0xFFEA580C,
            isPublishedToTheater = true
        )

        val charHero = CharacterAsset(
            id = "char_linyuan",
            projectId = starterProjectId,
            name = "林渊",
            roleTag = "男主 · 隐世算力之主",
            appearancePrompt = "25岁东亚青年男性，刀削般下颌线，冷峻眼神，眉尾微疤",
            wardrobePrompt = "初期湿透黄色外卖冲锋衣，反转后纯黑高领羊绒风衣配金边智能腕表",
            voiceStyle = "低沉克制 · 压迫感",
            accentColor = 0xFFFFB800
        )
        val charHeroine = CharacterAsset(
            id = "char_guqingcheng",
            projectId = starterProjectId,
            name = "顾倾城",
            roleTag = "女主 · 集团冷艳千金",
            appearancePrompt = "24岁高冷御姐，黑色大波浪长发，红唇，眼神疏离却微带动摇",
            wardrobePrompt = "香槟金真丝露肩晚礼服，耳畔流苏钻石耳坠",
            voiceStyle = "清冷御姐音",
            accentColor = 0xFFFB7185
        )

        val ep1 = Episode(
            id = "ep_cyber_1",
            projectId = starterProjectId,
            episodeNumber = 1,
            title = "第1集：暴雨退婚夜，千亿权限降临",
            synopsis = "豪门寿宴大厅内，顾家当众撕毁婚约，林渊手机忽然响起全球黑卡授权提示。",
            hookEnding = "门口十二辆黑金迈巴赫同时熄火，全城霓虹牌匾亮起：恭迎林先生归位！"
        )
        val ep2 = Episode(
            id = "ep_cyber_2",
            projectId = starterProjectId,
            episodeNumber = 2,
            title = "第2集：三分钟，买下整座天穹大厦",
            synopsis = "反派少爷冷笑林渊租不起车，林渊轻点腕表直接接管天穹集团董事局席位。",
            hookEnding = "大屏幕忽然切换成顾倾城当年签下的生死赌约……"
        )

        val shots = listOf(
            StoryboardShot(
                id = "shot_cyber_1_1",
                episodeId = ep1.id,
                projectId = starterProjectId,
                shotIndex = 1,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.PUSH_IN,
                characterIds = listOf(charHero.id),
                visualPrompt = "暴雨倾盆的摩天大厦门口，霓虹倒映湿地，外卖员林渊站在金碧辉煌旋转门外，抬头看向大厅水晶吊灯",
                dialogue = "「这三年隐忍，也该在今晚结束了。」",
                emotionMood = "孤傲隐忍",
                durationSeconds = 5,
                providerId = "local_demo",
                status = ShotStatus.DRAFT
            ),
            StoryboardShot(
                id = "shot_cyber_1_2",
                episodeId = ep1.id,
                projectId = starterProjectId,
                shotIndex = 2,
                scale = ShotScale.CU,
                cameraMovement = CameraMovement.ORBIT,
                characterIds = listOf(charHeroine.id),
                visualPrompt = "奢华宴会厅水晶灯下，顾倾城指尖夹着泛黄婚书，周围宾客举杯嘲笑，暖金色氛围灯打在她侧脸",
                dialogue = "「林渊，你我云泥之别，这张纸今日作废。」",
                emotionMood = "高冷对峙",
                durationSeconds = 5,
                providerId = "local_demo",
                status = ShotStatus.DRAFT
            ),
            StoryboardShot(
                id = "shot_cyber_1_3",
                episodeId = ep1.id,
                projectId = starterProjectId,
                shotIndex = 3,
                scale = ShotScale.ECU,
                cameraMovement = CameraMovement.PAN_UP,
                characterIds = listOf(charHero.id),
                visualPrompt = "特写黑色智能腕表忽然亮起金色全息投影【零号算力总控已解锁】，镜头急剧仰拍林渊嘴角微扬",
                dialogue = "「作废？你确定顾家承得起这笔违约金？」",
                emotionMood = "强反转爆发",
                durationSeconds = 5,
                providerId = "local_demo",
                status = ShotStatus.DRAFT
            ),
            StoryboardShot(
                id = "shot_cyber_2_1",
                episodeId = ep2.id,
                projectId = starterProjectId,
                shotIndex = 1,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.PULL_OUT,
                characterIds = listOf(charHero.id, charHeroine.id),
                visualPrompt = "全景俯瞰，大厦外所有全息广告屏同步闪烁金色流光，十二台黑金浮空车队整齐停靠红毯",
                dialogue = "「天穹集团，现在姓林了。」",
                emotionMood = "爽感拉满",
                durationSeconds = 5,
                providerId = "local_demo",
                status = ShotStatus.DRAFT
            )
        )

        // Seed 6 Theater Dramas (Huangguo Discovery Feed + Vertical Player)
        val dramas = listOf(
            TheaterDramaItem(
                id = "drama_cyber_1",
                title = "赛博赘婿：零点逆袭",
                subtitle = "外卖员雨夜解锁千亿算力密钥，全城霓虹为他亮灯",
                genre = DramaGenre.GOD_OF_WAR,
                totalEpisodes = 60,
                updatedEpisodes = 3,
                rating = 9.8f,
                hotScoreLabel = "3290万热度",
                modelBadge = "Seedance 2.0",
                rankNumber = 1,
                isFollowed = true,
                isUserCreated = true,
                sourceProjectId = starterProjectId,
                coverPaletteStart = 0xFFFFB800,
                coverPaletteEnd = 0xFFEA580C,
                tags = listOf("战神逆袭", "赛博都市", "黄金三秒")
            ),
            TheaterDramaItem(
                id = "drama_boss_2",
                title = "闪婚千亿女总裁：我的AI读心术",
                subtitle = "民政局门口临时抓壮丁，她却不知道他能听见弹幕级心声",
                genre = DramaGenre.DOMINEERING_CEO,
                totalEpisodes = 80,
                updatedEpisodes = 2,
                rating = 9.6f,
                hotScoreLabel = "2640万热度",
                modelBadge = "可灵 Kling v2",
                rankNumber = 2,
                isFollowed = false,
                coverPaletteStart = 0xFFFF4D6D,
                coverPaletteEnd = 0xFF9333EA,
                tags = listOf("甜宠闪婚", "读心反转", "高频爽剧")
            ),
            TheaterDramaItem(
                id = "drama_comic_3",
                title = "灵气复苏：我用工作台手搓神兽",
                subtitle = "全网首部AI国风漫剧，一笔画出上古烛龙镇压异界裂缝",
                genre = DramaGenre.AI_COMIC,
                totalEpisodes = 48,
                updatedEpisodes = 1,
                rating = 9.7f,
                hotScoreLabel = "2180万热度",
                modelBadge = "海螺 Hailuo",
                rankNumber = 3,
                isFollowed = true,
                coverPaletteStart = 0xFF06B6D4,
                coverPaletteEnd = 0xFF1D4ED8,
                tags = listOf("AI漫剧", "国风玄幻", "神兽觉醒")
            ),
            TheaterDramaItem(
                id = "drama_ancient_4",
                title = "长安诡事录·幻境十二时辰",
                subtitle = "不良帅误入镜像长安城，每个时辰都有一名角色记忆被篡改",
                genre = DramaGenre.ANCIENT_MYSTERY,
                totalEpisodes = 36,
                updatedEpisodes = 1,
                rating = 9.5f,
                hotScoreLabel = "1750万热度",
                modelBadge = "通义万相 2.1",
                rankNumber = 4,
                isFollowed = false,
                coverPaletteStart = 0xFFD97706,
                coverPaletteEnd = 0xFF7C2D12,
                tags = listOf("古装悬疑", "中式志怪", "烧脑循环")
            ),
            TheaterDramaItem(
                id = "drama_scifi_5",
                title = "末世避难所72小时",
                subtitle = "太阳熄灭前72小时，他带着未来分镜脚本重建地下方舟",
                genre = DramaGenre.CYBER_SCI_FI,
                totalEpisodes = 50,
                updatedEpisodes = 1,
                rating = 9.4f,
                hotScoreLabel = "1420万热度",
                modelBadge = "Runway Gen-4",
                rankNumber = 5,
                isFollowed = false,
                coverPaletteStart = 0xFF10B981,
                coverPaletteEnd = 0xFF0F172A,
                tags = listOf("末世求生", "硬核科幻", "极速剪辑")
            ),
            TheaterDramaItem(
                id = "drama_director_6",
                title = "重生之我在AI剧组当导演",
                subtitle = "负债百万的横店龙套，靠手机端短剧工作台逆袭春节档黑马",
                genre = DramaGenre.AI_COMIC,
                totalEpisodes = 40,
                updatedEpisodes = 1,
                rating = 9.3f,
                hotScoreLabel = "1190万热度",
                modelBadge = "Seedance + 可灵",
                rankNumber = 6,
                isFollowed = false,
                coverPaletteStart = 0xFFF59E0B,
                coverPaletteEnd = 0xFFBE123C,
                tags = listOf("剧组逆袭", "AI导演", "热血追梦")
            )
        )

        val sampleEpisodes = listOf(
            TheaterEpisodeItem(
                id = "te_cyber_1",
                dramaId = "drama_cyber_1",
                episodeNumber = 1,
                title = "第1集 · 暴雨退婚夜",
                synopsis = "「这张婚约今日作废！」话音未落，全城黑金算力灯塔瞬间为林渊点亮。",
                videoUri = mediaUri("drama_cyber_1_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 184200,
                modelLabel = "Seedance 2.0 · 9:16",
                danmakuList = listOf(
                    DanmakuComment("d1", "黄金三秒太顶了！雨夜光影质感绝了", 400L, 0xFFFFB800, true),
                    DanmakuComment("d2", "快亮黑卡！反派要被打脸了哈哈", 1400L, 0xFFFFFFFF),
                    DanmakuComment("d3", "这运镜真是AI生成的？好丝滑", 2500L, 0xFF38BDF8),
                    DanmakuComment("d4", "恭迎林先生归位！！", 3800L, 0xFFFFB800, true)
                )
            ),
            TheaterEpisodeItem(
                id = "te_cyber_2",
                dramaId = "drama_cyber_1",
                episodeNumber = 2,
                title = "第2集 · 接管天穹大厦",
                synopsis = "十二辆黑金浮空车同步列队，顾倾城终于看清了男主腕表上的绝密徽章。",
                videoUri = mediaUri("drama_cyber_1_ep2.mp4"),
                durationMs = 6000L,
                likesCount = 142900,
                modelLabel = "Seedance 2.0 · 9:16",
                danmakuList = listOf(
                    DanmakuComment("d5", "十二辆迈巴赫直接封路太爽了", 600L, 0xFFFFB800, true),
                    DanmakuComment("d6", "顾倾城表情微动好绝，人物没崩脸", 1900L, 0xFFFFFFFF),
                    DanmakuComment("d7", "我要用工作台二创第三集！", 3200L, 0xFFFB7185)
                )
            ),
            TheaterEpisodeItem(
                id = "te_cyber_3",
                dramaId = "drama_cyber_1",
                episodeNumber = 3,
                title = "第3集 · 生死赌约曝光",
                synopsis = "董事局大屏揭开三年前真相，原来林渊才是当年救下顾氏集团的幕后之人。",
                videoUri = mediaUri("drama_cyber_1_ep3.mp4"),
                durationMs = 6000L,
                likesCount = 119500,
                modelLabel = "Seedance 2.0 · 9:16",
                danmakuList = listOf(
                    DanmakuComment("d8", "反转又来了！短剧就爱看这个节奏", 900L, 0xFFFFB800),
                    DanmakuComment("d9", "追更追更，已加入追剧列表", 2600L, 0xFFFFFFFF)
                )
            ),
            TheaterEpisodeItem(
                id = "te_boss_1",
                dramaId = "drama_boss_2",
                episodeNumber = 1,
                title = "第1集 · 民政局门口捡个总裁",
                synopsis = "「今天之内必须领证，报酬一百万。」沈念安没料到面前这个程序员能听见她全部心声。",
                videoUri = mediaUri("drama_boss_2_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 96400,
                modelLabel = "可灵 Kling v2 · 9:16",
                danmakuList = listOf(
                    DanmakuComment("d10", "女总裁表面高冷内心全是颜文字哈哈哈", 500L, 0xFFFF4D6D, true),
                    DanmakuComment("d11", "可灵的角色一致性好稳", 2100L, 0xFFFFFFFF)
                )
            ),
            TheaterEpisodeItem(
                id = "te_boss_2",
                dramaId = "drama_boss_2",
                episodeNumber = 2,
                title = "第2集 · 家宴反杀前任",
                synopsis = "前男友带新欢上门羞辱，总裁直接挽住男主手臂：「介绍一下，我合法丈夫。」",
                videoUri = mediaUri("drama_boss_2_ep2.mp4"),
                durationMs = 6000L,
                likesCount = 87300,
                modelLabel = "可灵 Kling v2 · 9:16",
                danmakuList = listOf(
                    DanmakuComment("d12", "这打脸速度我给满分", 1000L, 0xFFFFB800)
                )
            ),
            TheaterEpisodeItem(
                id = "te_comic_1",
                dramaId = "drama_comic_3",
                episodeNumber = 1,
                title = "第1集 · 笔落惊风雨",
                synopsis = "异兽破城之际，少年指尖金墨凌空落笔，百丈烛龙自画卷腾空而出！",
                videoUri = mediaUri("drama_comic_3_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 132000,
                modelLabel = "海螺 Hailuo · AI漫剧",
                danmakuList = listOf(
                    DanmakuComment("d13", "国风漫剧配色太炸裂了！", 700L, 0xFF38BDF8, true),
                    DanmakuComment("d14", "求工作台同款提示词模板", 2300L, 0xFFFFFFFF)
                )
            ),
            TheaterEpisodeItem(
                id = "te_ancient_1",
                dramaId = "drama_ancient_4",
                episodeNumber = 1,
                title = "第1集 · 酉时红灯谜案",
                synopsis = "朱雀大街万盏灯笼同时熄灭，只有一顶无人抬的红轿逆风停在县衙门前。",
                videoUri = mediaUri("drama_ancient_4_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 74200,
                modelLabel = "通义万相 2.1 · 9:16",
                danmakuList = listOf(
                    DanmakuComment("d15", "中式微恐悬疑氛围拉满了", 800L, 0xFFFFB800, true)
                )
            ),
            TheaterEpisodeItem(
                id = "te_scifi_1",
                dramaId = "drama_scifi_5",
                episodeNumber = 1,
                title = "第1集 · 倒计时72小时",
                synopsis = "红色预警响彻全球穹顶，林默打开离线终端，倒计时开始跳动。",
                videoUri = mediaUri("drama_scifi_5_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 61800,
                modelLabel = "Runway Gen-4 · 9:16",
                danmakuList = listOf(
                    DanmakuComment("d16", "Runway这个运镜压迫感十足", 1100L, 0xFF10B981, true)
                )
            ),
            TheaterEpisodeItem(
                id = "te_director_1",
                dramaId = "drama_director_6",
                episodeNumber = 1,
                title = "第1集 · 手机里的亿元剧组",
                synopsis = "被剧组踢出当天，他打开黄果短剧工作台，十分钟搓出爆款先导片。",
                videoUri = mediaUri("drama_director_6_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 55300,
                modelLabel = "Seedance + 可灵",
                danmakuList = listOf(
                    DanmakuComment("d17", "剧组套娃哈哈，这就去工作台拍一集", 1300L, 0xFFFFB800, true)
                )
            )
        )

        return SeedDataBundle(
            project = starterProject,
            characters = listOf(charHero, charHeroine),
            episodes = listOf(ep1, ep2),
            shots = shots,
            dramas = dramas,
            theaterEpisodes = sampleEpisodes
        )
    }
}
