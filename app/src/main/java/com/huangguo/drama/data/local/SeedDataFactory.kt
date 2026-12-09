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
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
import com.huangguo.drama.domain.model.VideoAspectRatio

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
            title = "长安雨夜：零号协议",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "暴雨笼罩的新长安城，前系统架构师林渊在旧案重启之夜，重新接入沉睡三年的地下算力中枢，揭开天穹计划背后的真相。",
            visualStyle = "电影级真人写实质感，35mm变形宽银幕镜头，雨夜冷青霓虹与室内暖钨丝光影层次分明，16:9长篇小说影视化构图",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            defaultProviderId = "local_demo",
            coverColorStart = 0xFFFFB800,
            coverColorEnd = 0xFFEA580C,
            isPublishedToTheater = true,
            narratorVoiceId = "zh_male_calm",
            storyBibleNotes = "【世界观】近未来新长安，地下算力网络「零号协议」掌管全城能源调度与司法档案。【核心人物】林渊（前总架构师，三年前因数据泄密案隐退）、顾倾城（天穹集团继承人，暗中追查家族旧案与真正幕后主使）。【视觉基调】16:9电影宽屏实拍质感，克制长镜头配合双轨旁白与对白叙事，冷青雨幕与室内暖金光线交替推进。"
        )

        val charHero = CharacterAsset(
            id = "char_linyuan",
            projectId = starterProjectId,
            name = "林渊",
            roleTag = "男主 · 前零号协议总架构师",
            appearancePrompt = "28岁东亚青年男性，轮廓立体，眼神沉静克制，眉尾留有浅疤，自然皮肤纹理",
            wardrobePrompt = "深灰防水长风衣，内搭黑色高领针织衫，左手佩戴哑光金属密钥腕表",
            voiceStyle = "低沉克制 · 电影叙事质感",
            accentColor = 0xFFFFB800,
            voiceId = "zh_male_calm"
        )
        val charHeroine = CharacterAsset(
            id = "char_guqingcheng",
            projectId = starterProjectId,
            name = "顾倾城",
            roleTag = "女主 · 天穹集团调查继承人",
            appearancePrompt = "26岁东亚女性，黑色微卷长发，神情冷静锐利，眸底藏着克制的试探",
            wardrobePrompt = "香槟金真丝衬衫外搭剪裁利落的深驼色大衣，耳畔细长珍珠耳坠",
            voiceStyle = "清冷克制女声",
            accentColor = 0xFFFB7185,
            voiceId = "zh_female_cold"
        )

        val ep1 = Episode(
            id = "ep_cyber_1",
            projectId = starterProjectId,
            episodeNumber = 1,
            title = "第1章：暴雨档案夜，零号密钥重启",
            synopsis = "暴雨夜的新长安天穹大厦，顾倾城在旧档案交接现场当众宣布解除合作协议，林渊腕间沉睡三年的零号协议终端悄然亮起。",
            hookEnding = "落地窗外整片街区的算力灯塔依次点亮，旧案原始日志的加密锁正在逐层解开。",
            bgmStyle = "电影悬疑",
            subtitleStyleId = SubtitleStylePreset.CLEAN_WHITE.id,
            sourceNovelText = """
                十月的暴雨敲打着新长安的玻璃幕墙，街道积水映出冷青色霓虹。林渊收起雨伞，站在天穹大厦旋转门外的屋檐下，抬头望向顶层亮着暖光的会议厅。三年前那场算力事故之后，他第一次重新踏进这座建筑。
                “这三年沉默，也该在今晚有个交代了。”林渊低声自语，指尖轻轻按过左腕的金属表壳。
                推开宴会厅厚重的胡桃木门，水晶吊灯下的长桌尽头，顾倾城正指尖夹着一份泛黄的旧协议。大厅内宾客低声议论，她却连眼皮都未抬一下，将协议缓缓推过桌面。
                “林渊，当年的委托已经结束，这张协议今日作废。”她的声音平稳而疏离，却在目光交错的刹那微微一顿。
                几乎在同一秒，林渊左腕的哑光表盘亮起微弱的金色全息波纹，一行加密提示无声浮现——【零号算力档案库已恢复只读权限】。林渊抬眼看向她，语气平静却字字清晰：“作废之前，你最好先确认一下，三年前到底是谁改写了天穹的底层日志。”
            """.trimIndent()
        )
        val ep2 = Episode(
            id = "ep_cyber_2",
            projectId = starterProjectId,
            episodeNumber = 2,
            title = "第2章：天穹董事局的失踪日志",
            synopsis = "整片中轴线的算力灯塔同步切换至应急协议，林渊调出三年前被抹除的审计影像，揭露顾氏董事局内部的隐藏交易。",
            hookEnding = "大屏幕定格在一份签名日期早于事故发生前七十二小时的秘密授权书上。",
            bgmStyle = "电影悬疑",
            subtitleStyleId = SubtitleStylePreset.CLEAN_WHITE.id,
            sourceNovelText = """
                夜雨未歇，天穹大厦外的整条中轴线忽然同时暗了一瞬，紧接着所有高空全息标识依次切换为沉静的琥珀金色。停靠在广场外侧的应急车队缓缓熄灭远光灯，雨滴在积水上激起细密涟漪。
                顶层会议室内一片寂静。林渊走到落地窗前，将解密后的审计时间线投射到整面玻璃幕墙上。顾倾城凝视着光幕上跳动的旧日签名，神色终于彻底动摇。
                “三年前被删掉的七分钟日志，一直封存在离线节点里。”林渊转过身，目光落在长桌另一侧脸色骤变的董事们身上，“现在，该由真相来决定谁留在这张桌前。”
            """.trimIndent()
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
                visualPrompt = "16:9电影宽屏实拍远景，暴雨倾盆的新长安摩天大厦广场，湿地倒映冷青霓虹，身着深灰长风衣的林渊立于旋转门屋檐下抬头望向顶层暖光，35mm自然景深",
                narration = "十月的暴雨敲打着新长安的玻璃幕墙，三年前那场算力事故之后，林渊第一次重新踏进天穹大厦。",
                dialogue = "「这三年沉默，也该在今晚有个交代了。」",
                emotionMood = "克制沉静",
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
                visualPrompt = "16:9宽屏室内近景，暖钨丝吊灯照亮胡桃木长桌，顾倾城指尖按住泛黄旧协议缓缓推过桌面，侧脸光影克制锐利，浅景深背景虚化",
                narration = "水晶灯下的长桌尽头，顾倾城神色未动，只将那份封存三年的旧协议缓缓推到桌沿。",
                dialogue = "「林渊，当年的委托已经结束，这张协议今日作废。」",
                emotionMood = "冷静对峙",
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
                visualPrompt = "16:9电影特写，哑光金属腕表表面泛起细密金色全息数据波纹，镜头顺着袖口缓慢上摇至林渊平静而笃定的双眼，冷暖光影交错",
                narration = "几乎在同一秒，沉睡三年的零号算力档案库悄然亮起，重新接通了离线只读权限。",
                dialogue = "「作废之前，你最好先确认一下，三年前是谁改写了天穹的底层日志。」",
                emotionMood = "悬念反转",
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
                visualPrompt = "16:9电影宽屏大远景拉镜，雨夜高楼落地窗前林渊与顾倾城并肩望向玻璃幕墙上投影的审计时间线，窗外整片街区霓虹同步切换为琥珀金光",
                narration = "夜雨未歇，整条中轴线的算力灯塔依次亮起琥珀金光，被抹除的七分钟原始日志终于重见天日。",
                dialogue = "「现在，该由真相来决定谁留在这张桌前。」",
                emotionMood = "宏大揭秘",
                durationSeconds = 5,
                providerId = "local_demo",
                status = ShotStatus.DRAFT
            )
        )

        // Seed 6 Theater Showcase Works (keeping IDs & counts compatible with integrity tests)
        val dramas = listOf(
            TheaterDramaItem(
                id = "drama_cyber_1",
                title = "长安雨夜：零号协议",
                subtitle = "前总架构师雨夜重启地下算力档案库，逐章揭开新长安旧案真相",
                genre = DramaGenre.CYBER_SCI_FI,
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
                tags = listOf("长篇影视", "赛博悬疑", "16:9电影感")
            ),
            TheaterDramaItem(
                id = "drama_boss_2",
                title = "协议之外：双面继承人",
                subtitle = "一场商业并购案牵出十年前的旧日盟约，两位主角在迷局中并肩破局",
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
                tags = listOf("都市悬爱", "商战博弈", "双轨配音")
            ),
            TheaterDramaItem(
                id = "drama_comic_3",
                title = "山海纪：烛龙苏醒",
                subtitle = "东方奇幻长篇小说影视化，一卷残图引出远古星渊与人间守护之战",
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
                tags = listOf("东方奇幻", "国风长片", "山海异兽")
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
                subtitle = "太阳熄灭前72小时，工程师带着离线星图重建地下方舟",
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
                tags = listOf("末世求生", "硬核科幻", "电影宽屏")
            ),
            TheaterDramaItem(
                id = "drama_director_6",
                title = "胶片时代：独立制片人手记",
                subtitle = "失意剪辑师用移动端AI长视频工作台，把尘封长篇小说搬上银幕",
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
                tags = listOf("影视创作", "AI导演", "长篇连载")
            )
        )

        val sampleEpisodes = listOf(
            TheaterEpisodeItem(
                id = "te_cyber_1",
                dramaId = "drama_cyber_1",
                episodeNumber = 1,
                title = "第1章 · 暴雨档案夜",
                synopsis = "「这张协议今日作废。」话音未落，沉睡三年的零号算力档案库悄然亮起。",
                videoUri = mediaUri("drama_cyber_1_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 184200,
                modelLabel = "Seedance 2.0 · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d1", "开场雨夜宽屏构图太有电影感了", 400L, 0xFFFFB800, true),
                    DanmakuComment("d2", "旁白配着雨声切入对白，沉浸感很强", 1400L, 0xFFFFFFFF),
                    DanmakuComment("d3", "这运镜和景深衔接好自然", 2500L, 0xFF38BDF8),
                    DanmakuComment("d4", "零号协议终于重启了！", 3800L, 0xFFFFB800, true)
                )
            ),
            TheaterEpisodeItem(
                id = "te_cyber_2",
                dramaId = "drama_cyber_1",
                episodeNumber = 2,
                title = "第2章 · 天穹失踪日志",
                synopsis = "整条中轴线的算力灯塔同步切换为琥珀金光，三年前缺失的七分钟日志重现大屏。",
                videoUri = mediaUri("drama_cyber_1_ep2.mp4"),
                durationMs = 6000L,
                likesCount = 142900,
                modelLabel = "Seedance 2.0 · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d5", "落地窗外整片城市灯塔亮起来那镜绝了", 600L, 0xFFFFB800, true),
                    DanmakuComment("d6", "顾倾城表情微动好稳，人物一致性很棒", 1900L, 0xFFFFFFFF),
                    DanmakuComment("d7", "准备在工作台继续连制第三章！", 3200L, 0xFFFB7185)
                )
            ),
            TheaterEpisodeItem(
                id = "te_cyber_3",
                dramaId = "drama_cyber_1",
                episodeNumber = 3,
                title = "第3章 · 旧日授权书",
                synopsis = "董事局大屏定格在事故前七十二小时的秘密授权书上，真正的幕后人浮出水面。",
                videoUri = mediaUri("drama_cyber_1_ep3.mp4"),
                durationMs = 6000L,
                likesCount = 119500,
                modelLabel = "Seedance 2.0 · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d8", "草蛇灰线的伏笔全收束了！", 900L, 0xFFFFB800),
                    DanmakuComment("d9", "长篇连载质感拉满，已追更", 2600L, 0xFFFFFFFF)
                )
            ),
            TheaterEpisodeItem(
                id = "te_boss_1",
                dramaId = "drama_boss_2",
                episodeNumber = 1,
                title = "第1章 · 并购夜的旧盟约",
                synopsis = "「签字前先看清附件第三页。」沈念安没料到对方早已掌握十年前的原始契约。",
                videoUri = mediaUri("drama_boss_2_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 96400,
                modelLabel = "可灵 Kling v2 · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d10", "会议室双人对峙的台词张力很足", 500L, 0xFFFF4D6D, true),
                    DanmakuComment("d11", "可灵的角色一致性好稳", 2100L, 0xFFFFFFFF)
                )
            ),
            TheaterEpisodeItem(
                id = "te_boss_2",
                dramaId = "drama_boss_2",
                episodeNumber = 2,
                title = "第2章 · 董事会的暗流",
                synopsis = "匿名证据准时送达董事会，沈念安在众人注视下亮出真正底牌。",
                videoUri = mediaUri("drama_boss_2_ep2.mp4"),
                durationMs = 6000L,
                likesCount = 87300,
                modelLabel = "可灵 Kling v2 · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d12", "商战节奏干净利落", 1000L, 0xFFFFB800)
                )
            ),
            TheaterEpisodeItem(
                id = "te_comic_1",
                dramaId = "drama_comic_3",
                episodeNumber = 1,
                title = "第1章 · 笔落惊风雨",
                synopsis = "异兽破城之际，少年展开残卷，百丈烛龙自云雾间腾空而出。",
                videoUri = mediaUri("drama_comic_3_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 132000,
                modelLabel = "海螺 Hailuo · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d13", "国风大场景配色太震撼了！", 700L, 0xFF38BDF8, true),
                    DanmakuComment("d14", "求工作台同款视觉风格设定", 2300L, 0xFFFFFFFF)
                )
            ),
            TheaterEpisodeItem(
                id = "te_ancient_1",
                dramaId = "drama_ancient_4",
                episodeNumber = 1,
                title = "第1章 · 酉时红灯谜案",
                synopsis = "朱雀大街万盏灯笼同时熄灭，只有一顶无人抬的红轿逆风停在县衙门前。",
                videoUri = mediaUri("drama_ancient_4_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 74200,
                modelLabel = "通义万相 2.1 · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d15", "中式微恐悬疑氛围拉满了", 800L, 0xFFFFB800, true)
                )
            ),
            TheaterEpisodeItem(
                id = "te_scifi_1",
                dramaId = "drama_scifi_5",
                episodeNumber = 1,
                title = "第1章 · 倒计时72小时",
                synopsis = "红色预警响彻全球穹顶，林默打开离线终端，倒计时开始跳动。",
                videoUri = mediaUri("drama_scifi_5_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 61800,
                modelLabel = "Runway Gen-4 · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d16", "Runway这个运镜压迫感十足", 1100L, 0xFF10B981, true)
                )
            ),
            TheaterEpisodeItem(
                id = "te_director_1",
                dramaId = "drama_director_6",
                episodeNumber = 1,
                title = "第1章 · 银幕重启",
                synopsis = "他打开长篇小说影视化工作台，从第一章原著正文开始搭起整部电影的分镜。",
                videoUri = mediaUri("drama_director_6_ep1.mp4"),
                durationMs = 6000L,
                likesCount = 55300,
                modelLabel = "Seedance + 可灵 · 16:9",
                danmakuList = listOf(
                    DanmakuComment("d17", "这就去工作台导入小说试拍第一章", 1300L, 0xFFFFB800, true)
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
