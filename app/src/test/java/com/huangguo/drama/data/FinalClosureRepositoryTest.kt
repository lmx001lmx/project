package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class FinalClosureRepositoryTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "final_closure_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun buildRepository(
        exportsDir: File = File(testRootDir, "exports").apply { mkdirs() },
        keyframesDir: File = File(testRootDir, "keyframes").apply { mkdirs() },
        audioDir: File = File(testRootDir, "audio").apply { mkdirs() },
        okHttpClient: OkHttpClient = OkHttpClient()
    ): DramaRepository {
        val shotsDir = File(exportsDir.parentFile ?: testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val synthesizer = LocalDramaVideoSynthesizer()

        val fakeAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                val outFile = File(shotsDir, "fake_${request.shotId}.mp4").apply {
                    writeBytes(ByteArray(64) { idx -> (idx + 1).toByte() })
                }
                return VideoTaskSubmission(
                    taskId = "fake_task_${request.shotId}",
                    immediateVideoUrl = outFile.absolutePath
                )
            }

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = submission.immediateVideoUrl
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "OK", 1L)
        }

        val registry = VideoModelAdapterRegistry(listOf(fakeAdapter))
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )

        return DramaRepository(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            coordinator = coordinator,
            scriptGenerator = LlmScriptGenerator(httpSupport),
            synthesizer = synthesizer,
            episodeAssembler = EpisodeVideoAssembler(context),
            theaterCacheDir = theaterCacheDir,
            exportsDir = exportsDir,
            imageService = ImageGenerationService(httpSupport, keyframesDir),
            cloudTtsService = CloudTtsService(okHttpClient, audioDir, context),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport,
            appContext = context,
            roomDatabase = db
        )
    }

    @Test
    fun splitEpisodeInHalf_splitsParagraphsAndShiftsFollowingEpisodes() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "长夜破晓",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "悬疑古装长篇",
            visualStyle = "电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val ep1 = Episode(
            id = "ep_split_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 雨夜惊变",
            synopsis = "旧梗概",
            sourceNovelText = "第一段：暴雨倾盆，沈墨独自站在城楼之上。\n\n第二段：城门外火光冲天，铁骑逼近。\n\n第三段：林清瑶推门而入，递出一封密信。\n\n第四段：真相终于浮出水面，全城震动。"
        )
        val ep2 = Episode(
            id = "ep_split_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第二章 暗潮涌动",
            synopsis = "次章梗概",
            sourceNovelText = "第二章正文内容"
        )
        db.dramaDao().upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))

        val splitResult = repo.splitEpisodeInHalf(ep1.id)
        assertTrue(splitResult.isSuccess)
        val (first, second) = splitResult.getOrThrow()

        assertEquals("第一章 雨夜惊变(上)", first.title)
        assertEquals("第一章 雨夜惊变(下)", second.title)
        assertEquals(1, first.episodeNumber)
        assertEquals(2, second.episodeNumber)
        assertTrue(first.sourceNovelText.contains("第一段"))
        assertTrue(second.sourceNovelText.contains("第四段"))

        val persisted = db.dramaDao().getProjectEpisodes(project.id)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        assertEquals(3, persisted.size)
        assertEquals(listOf(1, 2, 3), persisted.map { it.episodeNumber })
        assertEquals("ep_split_2", persisted[2].id)
    }

    @Test
    fun mergeEpisodeWithNext_mergesTextRebindsShotsAndRenumbersEpisodes() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "合章测试剧",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "商战反转",
            visualStyle = "电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val ep1 = Episode(
            id = "ep_m1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章",
            synopsis = "第一章梗概",
            sourceNovelText = "第一章正文"
        )
        val ep2 = Episode(
            id = "ep_m2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2章",
            synopsis = "第二章梗概",
            hookEnding = "终极反转钩子",
            sourceNovelText = "第二章正文"
        )
        val ep3 = Episode(
            id = "ep_m3",
            projectId = project.id,
            episodeNumber = 3,
            title = "第3章",
            synopsis = "第三章梗概",
            sourceNovelText = "第三章正文"
        )
        db.dramaDao().upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity(), ep3.toEntity()))

        val s1 = StoryboardShot(
            id = "shot_m1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "镜头1",
            dialogue = "台词1"
        )
        val s2 = StoryboardShot(
            id = "shot_m2",
            episodeId = ep2.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "镜头2",
            dialogue = "台词2"
        )
        val s3 = StoryboardShot(
            id = "shot_m3",
            episodeId = ep2.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "镜头3",
            dialogue = "台词3"
        )
        db.dramaDao().upsertShots(listOf(s1.toEntity(), s2.toEntity(), s3.toEntity()))

        val mergeResult = repo.mergeEpisodeWithNext(ep1.id)
        assertTrue(mergeResult.isSuccess)
        val merged = mergeResult.getOrThrow()

        assertTrue(merged.sourceNovelText.contains("第一章正文"))
        assertTrue(merged.sourceNovelText.contains("第二章正文"))
        assertTrue(merged.synopsis.contains("第一章梗概"))
        assertTrue(merged.synopsis.contains("第二章梗概"))
        assertEquals("终极反转钩子", merged.hookEnding)

        assertNull(db.dramaDao().getEpisode(ep2.id))
        val remainingEpisodes = db.dramaDao().getProjectEpisodes(project.id)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        assertEquals(2, remainingEpisodes.size)
        assertEquals(listOf(1, 2), remainingEpisodes.map { it.episodeNumber })
        assertEquals(ep3.id, remainingEpisodes[1].id)

        val mergedShots = db.dramaDao().getEpisodeShots(ep1.id)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        assertEquals(listOf("shot_m1", "shot_m2", "shot_m3"), mergedShots.map { it.id })
        assertEquals(listOf(1, 2, 3), mergedShots.map { it.shotIndex })
    }

    @Test
    fun mergeCharacters_rewritesShotBindingsMergesPromptsAndDeletesSource() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "角色合并测试",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "重名角色合并",
            visualStyle = "写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val target = CharacterAsset(
            id = "char_target",
            projectId = project.id,
            name = "沈墨",
            roleTag = "男主",
            appearancePrompt = "剑眉星目",
            wardrobePrompt = "黑色风衣"
        )
        val source = CharacterAsset(
            id = "char_source",
            projectId = project.id,
            name = "墨哥",
            roleTag = "别名",
            appearancePrompt = "左眉有细疤",
            wardrobePrompt = "银色袖扣"
        )
        val other = CharacterAsset(
            id = "char_other",
            projectId = project.id,
            name = "林清瑶",
            roleTag = "女主",
            appearancePrompt = "清冷气质",
            wardrobePrompt = "白色礼服"
        )
        db.dramaDao().upsertCharacters(listOf(target.toEntity(), source.toEntity(), other.toEntity()))

        val ep = Episode(
            id = "ep_c1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "测试"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())

        val shot1 = StoryboardShot(
            id = "shot_c1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(source.id, target.id, other.id),
            visualPrompt = "两人同框",
            dialogue = "你好"
        )
        val shot2 = StoryboardShot(
            id = "shot_c2",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 2,
            characterIds = listOf(source.id),
            visualPrompt = "单人特写",
            dialogue = "走吧"
        )
        db.dramaDao().upsertShots(listOf(shot1.toEntity(), shot2.toEntity()))

        val result = repo.mergeCharacters(project.id, source.id, target.id)
        assertTrue(result.isSuccess)
        val merged = result.getOrThrow()

        assertTrue(merged.appearancePrompt.contains("剑眉星目"))
        assertTrue(merged.appearancePrompt.contains("左眉有细疤"))
        assertTrue(merged.wardrobePrompt.contains("黑色风衣"))
        assertTrue(merged.wardrobePrompt.contains("银色袖扣"))
        assertNull(db.dramaDao().getCharacter(source.id))

        val reloadedShot1 = db.dramaDao().getShot(shot1.id)!!.toDomain()
        val reloadedShot2 = db.dramaDao().getShot(shot2.id)!!.toDomain()
        assertEquals(listOf(target.id, other.id), reloadedShot1.characterIds)
        assertEquals(listOf(target.id), reloadedShot2.characterIds)
    }

    @Test
    fun autoAssignCharacterVoices_avoidsNarratorVoiceAndDifferentiatesCharacters() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "分音色测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "群像配音",
            visualStyle = "电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        repo.updateProjectProductionSettings(
            projectId = project.id,
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            narratorVoiceId = "zh_male_calm",
            storyBibleNotes = "全书设定圣经内容，足够长度用于测试验证与跨章锁定。"
        )
        val c1 = CharacterAsset(
            id = "char_v1",
            projectId = project.id,
            name = "顾沉舟",
            roleTag = "霸总男主",
            appearancePrompt = "威严沉稳",
            wardrobePrompt = "西装",
            voiceId = "zh_male_calm"
        )
        val c2 = CharacterAsset(
            id = "char_v2",
            projectId = project.id,
            name = "苏清婉",
            roleTag = "清亮少女",
            appearancePrompt = "灵动甜美",
            wardrobePrompt = "长裙",
            voiceId = "zh_male_calm"
        )
        val c3 = CharacterAsset(
            id = "char_v3",
            projectId = project.id,
            name = "周老太爷",
            roleTag = "沉稳长老",
            appearancePrompt = "白发老者",
            wardrobePrompt = "长袍",
            voiceId = "zh_male_calm"
        )
        db.dramaDao().upsertCharacters(listOf(c1.toEntity(), c2.toEntity(), c3.toEntity()))

        val assignedResult = repo.autoAssignCharacterVoices(project.id)
        assertTrue(assignedResult.isSuccess)
        assertEquals(3, assignedResult.getOrThrow())

        val reloaded = db.dramaDao().getCharacters(project.id).map { it.toDomain() }
        assertTrue(reloaded.all { it.voiceId != "zh_male_calm" })
        assertEquals(3, reloaded.map { it.voiceId }.distinct().size)
    }

    @Test
    fun toggleShotLocked_persistsAtomicallyAcrossRepositoryInstances() = runTest {
        val exportsDir = File(testRootDir, "lock_env/exports").apply { mkdirs() }
        val repo = buildRepository(exportsDir = exportsDir)

        assertFalse(repo.isShotLocked("shot_lock_1"))
        assertTrue(repo.toggleShotLocked("shot_lock_1"))
        assertTrue(repo.isShotLocked("shot_lock_1"))
        assertTrue(repo.toggleShotLocked("shot_lock_2"))
        assertEquals(setOf("shot_lock_1", "shot_lock_2"), repo.getLockedShotIds())

        val lockFile = File(exportsDir.parentFile, "locked_shots.json")
        assertTrue(lockFile.exists())

        val anotherRepo = buildRepository(exportsDir = exportsDir)
        assertEquals(setOf("shot_lock_1", "shot_lock_2"), anotherRepo.getLockedShotIds())

        assertFalse(anotherRepo.toggleShotLocked("shot_lock_1"))
        assertFalse(anotherRepo.isShotLocked("shot_lock_1"))
        assertEquals(setOf("shot_lock_2"), anotherRepo.getLockedShotIds())
    }

    @Test
    fun estimateBookRemainingCost_and_checkProjectLongFormReadiness_workCorrectly() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "长篇预算与体检",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "科幻巨制",
            visualStyle = "电影写实",
            providerId = VideoProviderType.WANX.id
        )
        repo.updateProjectProductionSettings(
            projectId = project.id,
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            narratorVoiceId = "zh_male_calm",
            storyBibleNotes = "近未来赛博都市背景，主角林渊与反派组织博弈，全书采用冷青暖金电影写实色调。"
        )
        repo.saveLlmConfig(
            LlmModelConfig(
                baseUrl = "https://api.deepseek.com/v1",
                apiKey = "sk-test-key",
                modelName = "deepseek-chat"
            )
        )
        repo.saveTtsConfig(
            TtsModelConfig(
                providerType = TtsProviderType.LOCAL_SYNTH_TTS
            )
        )

        val ep1 = Episode(
            id = "ep_cost_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章",
            synopsis = "待拆镜",
            sourceNovelText = "这是一段用于预算估算的小说正文内容，包含足够的文字长度来计算配音字数与镜头时长。"
        )
        db.dramaDao().upsertEpisode(ep1.toEntity())

        val estimate = repo.estimateBookRemainingCost(project.id, targetShotsPerUnadaptedChapter = 6)
        assertEquals(1, estimate.episodeCount)
        assertEquals(6, estimate.shotCount)
        assertTrue(estimate.estimatedCostCny > 0.0)

        val readiness = repo.checkProjectLongFormReadiness(project.id)
        assertEquals(4, readiness.size)
        assertTrue(readiness.any { it.status == PreflightStatus.READY })
    }

    @Test
    fun inspectStorageUsage_and_cleanupOrphanedTempFiles_onlyRemoveTempFiles() = runTest {
        val envRoot = File(testRootDir, "storage_env").apply { mkdirs() }
        val exportsDir = File(envRoot, "exports").apply { mkdirs() }
        val shotsDir = File(envRoot, "shots").apply { mkdirs() }
        val keyframesDir = File(envRoot, "keyframes").apply { mkdirs() }
        val audioDir = File(envRoot, "audio").apply { mkdirs() }
        val repo = buildRepository(
            exportsDir = exportsDir,
            keyframesDir = keyframesDir,
            audioDir = audioDir
        )

        val exportVideo = File(exportsDir, "ep1_final.mp4").apply { writeBytes(ByteArray(100)) }
        val shotClip = File(shotsDir, "shot_1.mp4").apply { writeBytes(ByteArray(200)) }
        val keyframe = File(keyframesDir, "kf_1.png").apply { writeBytes(ByteArray(300)) }
        val audio = File(audioDir, "voice_1.wav").apply { writeBytes(ByteArray(400)) }
        val tmp1 = File(shotsDir, "broken_clip.mp4.tmp").apply { writeBytes(ByteArray(50)) }
        val tmp2 = File(exportsDir, ".tmp_999_ep.mp4").apply { writeBytes(ByteArray(70)) }
        listOf(tmp1, tmp2).forEach { assertTrue(it.setLastModified(System.currentTimeMillis() - 86_500_000L)) }
        val lockFile = File(envRoot, "locked_shots.json").apply { writeText("[\"shot_1\"]") }

        val before = repo.inspectStorageUsage()
        assertEquals(100L, before.exportedVideosBytes)
        assertEquals(200L, before.shotClipsBytes)
        assertEquals(300L, before.visualAssetsBytes)
        assertEquals(400L, before.audioBytes)
        assertEquals(120L, before.tempFilesBytes)
        assertEquals(1120L, before.totalBytes)
        assertEquals(6, before.fileCount)

        val cleanupResult = repo.cleanupOrphanedTempFiles()
        assertTrue(cleanupResult.isSuccess)
        assertEquals(120L, cleanupResult.getOrThrow())

        assertFalse(tmp1.exists())
        assertFalse(tmp2.exists())
        assertTrue(exportVideo.exists())
        assertTrue(shotClip.exists())
        assertTrue(keyframe.exists())
        assertTrue(audio.exists())
        assertTrue(lockFile.exists())

        val after = repo.inspectStorageUsage()
        assertEquals(0L, after.tempFilesBytes)
        assertEquals(1000L, after.totalBytes)
        assertEquals(4, after.fileCount)
    }

    @Test
    fun duplicateProject_deepCopiesWithNewIdsAndSuffixTitle() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "原版微短剧",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "仙侠逆袭",
            visualStyle = "写实国风",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val char = CharacterAsset(
            id = "char_dup_1",
            projectId = project.id,
            name = "叶尘",
            roleTag = "男主",
            appearancePrompt = "俊朗青年",
            wardrobePrompt = "青衫"
        )
        val scene = SceneAsset(
            id = "scene_dup_1",
            projectId = project.id,
            name = "青云峰",
            environmentPrompt = "云海仙山"
        )
        val ep = Episode(
            id = "ep_dup_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 拜师",
            synopsis = "开篇",
            sourceNovelText = "青云峰上云雾缭绕。"
        )
        val shot = StoryboardShot(
            id = "shot_dup_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(char.id),
            sceneId = scene.id,
            visualPrompt = "远景仙山",
            dialogue = "今日起，我入青云。"
        )
        db.dramaDao().upsertCharacter(char.toEntity())
        db.dramaDao().upsertScene(scene.toEntity())
        db.dramaDao().upsertEpisode(ep.toEntity())
        db.dramaDao().upsertShot(shot.toEntity())

        val dupResult = repo.duplicateProject(project.id)
        assertTrue(dupResult.isSuccess)
        val cloned = dupResult.getOrThrow()

        assertNotEquals(project.id, cloned.id)
        assertEquals("原版微短剧 (副本)", cloned.title)

        val clonedChars = db.dramaDao().getCharacters(cloned.id).map { it.toDomain() }
        val clonedScenes = db.dramaDao().getScenes(cloned.id).map { it.toDomain() }
        val clonedEps = db.dramaDao().getProjectEpisodes(cloned.id).map { it.toDomain() }
        val clonedShots = db.dramaDao().getProjectShots(cloned.id).map { it.toDomain() }

        assertEquals(1, clonedChars.size)
        assertEquals(1, clonedScenes.size)
        assertEquals(1, clonedEps.size)
        assertEquals(1, clonedShots.size)
        assertNotEquals(char.id, clonedChars[0].id)
        assertNotEquals(scene.id, clonedScenes[0].id)
        assertNotEquals(ep.id, clonedEps[0].id)
        assertNotEquals(shot.id, clonedShots[0].id)
        assertEquals(listOf(clonedChars[0].id), clonedShots[0].characterIds)
        assertEquals(clonedScenes[0].id, clonedShots[0].sceneId)
        assertEquals(clonedEps[0].id, clonedShots[0].episodeId)
    }

    @Test
    fun probeTtsConnectivity_and_probeImageHostConnectivity_coverLocalAndRemoteModes() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val repo = buildRepository()

            // 1. Local TTS fallback
            repo.saveTtsConfig(TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS))
            val localTtsRes = repo.probeTtsConnectivity()
            assertTrue(localTtsRes.isSuccess)
            assertTrue(localTtsRes.getOrThrow().contains("本地"))

            // 2. Cloud TTS with MockWebServer
            server.enqueue(MockResponse().setResponseCode(200).setBody("{\"data\":[]}"))
            repo.saveTtsConfig(
                TtsModelConfig(
                    providerType = TtsProviderType.OPENAI_COMPAT_TTS,
                    baseUrl = server.url("/v1").toString(),
                    apiKey = "sk-tts-valid"
                )
            )
            val cloudTtsRes = repo.probeTtsConnectivity()
            assertTrue(cloudTtsRes.isSuccess)
            assertTrue(cloudTtsRes.getOrThrow().contains("连通正常"))

            // 3. Free image host mode
            repo.saveImageHostConfig(ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE))
            val freeHostRes = repo.probeImageHostConnectivity()
            assertTrue(freeHostRes.isSuccess)
            assertTrue(freeHostRes.getOrThrow().contains("免配置"))

            // 4. Custom multipart image host with MockWebServer
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            repo.saveImageHostConfig(
                ImageHostConfig(
                    mode = ImageHostMode.CUSTOM_MULTIPART,
                    uploadUrl = server.url("/upload").toString(),
                    apiKey = "host-token-123"
                )
            )
            val customHostRes = repo.probeImageHostConnectivity()
            assertTrue(customHostRes.isSuccess)
            assertTrue(customHostRes.getOrThrow().contains("连通正常"))
            val recorded = server.takeRequest()
            assertNotNull(recorded)
        } finally {
            server.shutdown()
        }
    }
}
