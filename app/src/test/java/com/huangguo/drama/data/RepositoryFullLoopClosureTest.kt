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
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
class RepositoryFullLoopClosureTest {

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
        testRootDir = File(context.cacheDir, "repo_full_loop_${UUID.randomUUID().toString().take(8)}").apply {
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
        okHttpClient: OkHttpClient = OkHttpClient()
    ): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }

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
                    writeBytes(ByteArray(128) { idx -> (idx + 1).toByte() })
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
            appContext = context
        )
    }

    @Test
    fun deleteProject_cleansOnlyTargetLongFilmArtifactsInExportsDir() = runTest {
        val exportsDir = File(testRootDir, "exports_delete_test").apply { mkdirs() }
        val repo = buildRepository(exportsDir = exportsDir)

        val targetProject = repo.createProject(
            title = "待删除长篇项目",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "测试删除磁盘泄漏修复",
            visualStyle = "电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val otherProject = repo.createProject(
            title = "保留的长篇项目",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "不应被误删",
            visualStyle = "电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val targetMp4 = File(exportsDir, "longfilm_${targetProject.id}_17000001.mp4").apply { writeText("mp4") }
        val targetSrt = File(exportsDir, "longfilm_${targetProject.id}_17000001.srt").apply { writeText("srt") }
        val targetChapters = File(exportsDir, "longfilm_${targetProject.id}_17000001.chapters.txt").apply {
            writeText("00:00 第1章")
        }
        val otherMp4 = File(exportsDir, "longfilm_${otherProject.id}_17000002.mp4").apply { writeText("keep-mp4") }
        val similarPrefixFile = File(exportsDir, "longfilm_${targetProject.id}extra_17000003.mp4").apply {
            writeText("keep-similar")
        }
        val unrelatedFile = File(exportsDir, "episode_keep.mp4").apply { writeText("keep-unrelated") }

        repo.deleteProject(targetProject.id)

        assertNull(db.dramaDao().getProject(targetProject.id))
        assertFalse("目标项目 longfilm mp4 应被删除", targetMp4.exists())
        assertFalse("目标项目 longfilm srt 应被删除", targetSrt.exists())
        assertFalse("目标项目 longfilm chapters 应被删除", targetChapters.exists())
        assertTrue("其他项目 longfilm mp4 不应被误删", otherMp4.exists())
        assertTrue("相似前缀项目文件不应被误删", similarPrefixFile.exists())
        assertTrue("无关导出文件不应被误删", unrelatedFile.exists())
        assertNotNull(db.dramaDao().getProject(otherProject.id))
    }

    @Test
    fun updateEpisodeNovelSource_persistsValidUpdateAndRejectsBlankInput() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "长篇原著测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "原著正文修改",
            visualStyle = "写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val ep = Episode(
            id = "ep_source_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 旧标题",
            synopsis = "旧梗概",
            sourceNovelText = "旧原著正文"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())

        assertNull(repo.updateEpisodeNovelSource(ep.id, "   ", "正文"))
        assertNull(repo.updateEpisodeNovelSource(ep.id, "新标题", "   "))
        assertNull(repo.updateEpisodeNovelSource("missing_ep", "新标题", "新正文"))

        val updated = repo.updateEpisodeNovelSource(
            episodeId = ep.id,
            title = "  第一章 暴雨归来  ",
            sourceNovelText = "  雨夜里，林峰推开沉重的铁门。  "
        )
        assertNotNull(updated)
        assertEquals("第一章 暴雨归来", updated!!.title)
        assertEquals("雨夜里，林峰推开沉重的铁门。", updated.sourceNovelText)

        val stored = db.dramaDao().getEpisode(ep.id)?.toDomain()
        assertNotNull(stored)
        assertEquals("第一章 暴雨归来", stored!!.title)
        assertEquals("雨夜里，林峰推开沉重的铁门。", stored.sourceNovelText)
    }

    @Test
    fun bindCharacterAndSceneReferenceImage_copiesAtomicallyAndClearsStaleRemoteUrl() = runTest {
        val keyframesDir = File(testRootDir, "kf_bind_test").apply { mkdirs() }
        val repo = buildRepository(keyframesDir = keyframesDir)
        val project = repo.createProject(
            title = "定妆绑定测试",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "角色与场景图绑定",
            visualStyle = "写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val character = CharacterAsset(
            id = "char_bind_1",
            projectId = project.id,
            name = "沈清秋",
            roleTag = "女主",
            appearancePrompt = "东亚女性",
            wardrobePrompt = "黑色风衣",
            referenceImageUrl = "https://stale.cdn.example.com/old_char.png"
        )
        val scene = SceneAsset(
            id = "scene_bind_1",
            projectId = project.id,
            name = "雨夜天台",
            environmentPrompt = "高楼天台暴雨",
            referenceImageUrl = "https://stale.cdn.example.com/old_scene.png",
            localImagePath = ""
        )
        repo.saveCharacter(character)
        repo.saveScene(scene)

        val missingFile = File(testRootDir, "does_not_exist.png")
        assertTrue(repo.bindCharacterReferenceImage(project.id, character.id, missingFile).isFailure)
        assertTrue(repo.bindSceneReferenceImage(project.id, scene.id, missingFile).isFailure)

        val srcCharImg = File(testRootDir, "picked_char.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        }
        val srcSceneImg = File(testRootDir, "picked_scene.png").apply {
            writeBytes(byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2))
        }

        val charRes = repo.bindCharacterReferenceImage(project.id, character.id, srcCharImg)
        assertTrue(charRes.isSuccess)
        val updatedChar = charRes.getOrThrow()
        assertNotEquals("https://stale.cdn.example.com/old_char.png", updatedChar.referenceImageUrl)
        val copiedCharFile = File(updatedChar.referenceImageUrl)
        assertTrue(copiedCharFile.exists() && copiedCharFile.length() == 8L)
        assertEquals(keyframesDir.canonicalPath, copiedCharFile.parentFile?.canonicalPath)

        val sceneRes = repo.bindSceneReferenceImage(project.id, scene.id, srcSceneImg)
        assertTrue(sceneRes.isSuccess)
        val updatedScene = sceneRes.getOrThrow()
        assertEquals("", updatedScene.referenceImageUrl)
        val copiedSceneFile = File(updatedScene.localImagePath)
        assertTrue(copiedSceneFile.exists() && copiedSceneFile.length() == 8L)
        assertEquals(keyframesDir.canonicalPath, copiedSceneFile.parentFile?.canonicalPath)

        val persistedScene = db.dramaDao().getScene(scene.id)?.toDomain()
        assertNotNull(persistedScene)
        assertEquals("", persistedScene!!.referenceImageUrl)
        assertEquals(copiedSceneFile.absolutePath, persistedScene.localImagePath)
    }

    @Test
    fun insertStoryboardShot_insertsAndRenumbersShotsContiguously() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "分镜插入测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "连续编号测试",
            visualStyle = "写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val ep = Episode(
            id = "ep_insert_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章",
            synopsis = "梗概"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())
        val s1 = StoryboardShot(
            id = "shot_a",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "镜头一",
            dialogue = "台词一"
        )
        val s2 = StoryboardShot(
            id = "shot_b",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "镜头二",
            dialogue = "台词二"
        )
        db.dramaDao().upsertShots(listOf(s1.toEntity(), s2.toEntity()))

        val insertedMiddle = repo.insertStoryboardShot(
            episodeId = ep.id,
            afterShotNumber = 1,
            narration = "旁白插镜",
            dialogue = "新台词",
            visualPrompt = "中景插入镜头"
        ).getOrThrow()

        assertEquals(2, insertedMiddle.shotIndex)
        assertEquals("旁白插镜", insertedMiddle.narration)
        assertEquals("新台词", insertedMiddle.dialogue)

        val afterMiddle = db.dramaDao().getEpisodeShots(ep.id).map { it.toDomain() }.sortedBy { it.shotIndex }
        assertEquals(listOf(1, 2, 3), afterMiddle.map { it.shotIndex })
        assertEquals(listOf("shot_a", insertedMiddle.id, "shot_b"), afterMiddle.map { it.id })

        val appendedTail = repo.insertStoryboardShot(
            episodeId = ep.id,
            afterShotNumber = null,
            visualPrompt = "尾部补镜"
        ).getOrThrow()
        assertEquals(4, appendedTail.shotIndex)

        val allShots = db.dramaDao().getEpisodeShots(ep.id).map { it.toDomain() }.sortedBy { it.shotIndex }
        assertEquals(listOf(1, 2, 3, 4), allShots.map { it.shotIndex })
        assertEquals(appendedTail.id, allShots.last().id)
    }

    @Test
    fun updateShotAssetBindings_updatesCharactersAndSceneInRoom() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "资产绑定测试",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "分镜绑定角色与场景",
            visualStyle = "写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val ep = Episode(
            id = "ep_bind_shot",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章",
            synopsis = "梗概"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())
        val shot = StoryboardShot(
            id = "shot_bind_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "实验室对峙",
            dialogue = "你终于来了"
        )
        db.dramaDao().upsertShot(shot.toEntity())

        val updated = repo.updateShotAssetBindings(
            shotId = shot.id,
            characterIds = listOf("char_1", " char_2 ", "char_1", "  "),
            sceneId = " scene_lab "
        )
        assertNotNull(updated)
        assertEquals(listOf("char_1", "char_2"), updated!!.characterIds)
        assertEquals("scene_lab", updated.sceneId)

        val stored = db.dramaDao().getShot(shot.id)?.toDomain()
        assertNotNull(stored)
        assertEquals(listOf("char_1", "char_2"), stored!!.characterIds)
        assertEquals("scene_lab", stored.sceneId)
    }

    @Test
    fun exportStoryboardScriptMarkdown_writesAtomicMarkdownWithStoryBibleAndTable() = runTest {
        val exportsDir = File(testRootDir, "exports_md_test").apply { mkdirs() }
        val repo = buildRepository(exportsDir = exportsDir)
        val project = repo.createProject(
            title = "风起长夜",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "一桩十年前的旧案在雨夜重启",
            visualStyle = "16:9 电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        repo.updateProjectProductionSettings(
            projectId = project.id,
            aspectRatio = "16:9",
            narratorVoiceId = "zh_male_calm",
            storyBibleNotes = "全书核心线索：青铜钥匙与暴雨旧宅。"
        )
        repo.saveCharacter(
            CharacterAsset(
                id = "char_md_1",
                projectId = project.id,
                name = "顾沉",
                roleTag = "男主",
                appearancePrompt = "冷峻青年",
                wardrobePrompt = "深灰大衣"
            )
        )
        repo.saveScene(
            SceneAsset(
                id = "scene_md_1",
                projectId = project.id,
                name = "青石古巷",
                environmentPrompt = "潮湿古巷灯笼微光"
            )
        )
        val ep = Episode(
            id = "ep_md_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "雨夜来客",
            synopsis = "顾沉重返古巷旧宅",
            hookEnding = "门后传来脚步声"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())
        db.dramaDao().upsertShot(
            StoryboardShot(
                id = "shot_md_1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.WS,
                visualPrompt = "暴雨倾盆 | 青石古巷全景",
                narration = "十年前的那个夜晚，也是这样的大雨。",
                dialogue = "把钥匙交出来。",
                durationSeconds = 6
            ).toEntity()
        )

        val mdFile = repo.exportStoryboardScriptMarkdown(project.id).getOrThrow()
        assertTrue(mdFile.exists() && mdFile.length() > 0L)
        assertTrue(mdFile.name.startsWith("storyboard_${project.id}_"))
        assertTrue(mdFile.name.endsWith(".md"))
        assertFalse(exportsDir.listFiles().orEmpty().any { it.name.startsWith(".tmp_") })

        val content = mdFile.readText(Charsets.UTF_8)
        assertTrue(content.contains("# 风起长夜 — 分镜脚本文档"))
        assertTrue(content.contains("Story Bible 摘要"))
        assertTrue(content.contains("青铜钥匙与暴雨旧宅"))
        assertTrue(content.contains("| 镜号 | 景别 | 画面描述 | 旁白 | 对白 | 时长 |"))
        assertTrue(content.contains("暴雨倾盆 \\| 青石古巷全景"))
        assertTrue(content.contains("十年前的那个夜晚，也是这样的大雨。"))
        assertTrue(content.contains("把钥匙交出来。"))
        assertTrue(content.contains("6s"))
    }

    @Test
    fun clearModelCallLogs_clearsAllLogsAndReturnsDeletedCount() = runTest {
        val repo = buildRepository()
        val now = System.currentTimeMillis()
        db.dramaDao().insertTaskLog(
            TaskLogEntry(
                id = "log_1",
                timestamp = now,
                providerName = "DeepSeek",
                shotId = "shot_1",
                action = "TEST",
                httpCode = 200,
                success = true,
                message = "OK"
            ).toEntity()
        )
        db.dramaDao().insertTaskLog(
            TaskLogEntry(
                id = "log_2",
                timestamp = now + 1,
                providerName = "Seedance",
                shotId = "shot_2",
                action = "SUBMIT",
                httpCode = 200,
                success = true,
                message = "Queued"
            ).toEntity()
        )

        assertEquals(2, repo.taskLogsFlow.first().size)
        val deleted = repo.clearModelCallLogs()
        assertEquals(2, deleted)
        assertTrue(repo.taskLogsFlow.first().isEmpty())
    }

    @Test
    fun probeLlmAndImageConnectivity_handlesLocalFallbackAndRemoteDiagnostics() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val repo = buildRepository()

            // Default LLM config (empty API Key) -> local fallback succeeds
            repo.saveLlmConfig(LlmModelConfig(baseUrl = "https://api.deepseek.com/v1", apiKey = ""))
            val localLlmRes = repo.probeLlmConnectivity()
            assertTrue(localLlmRes.isSuccess)
            assertTrue(localLlmRes.getOrThrow().contains("本地"))

            // Remote LLM 200 OK
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"deepseek-chat"}]}"""))
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            repo.saveLlmConfig(
                LlmModelConfig(
                    baseUrl = baseUrl,
                    modelName = "deepseek-chat",
                    apiKey = "sk-valid-key"
                )
            )
            val remoteOk = repo.probeLlmConnectivity()
            assertTrue(remoteOk.isSuccess)
            assertTrue(remoteOk.getOrThrow().contains("LLM 连通正常"))

            // Remote LLM 401 Unauthorized -> clear Chinese error
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"invalid key"}}"""))
            val remoteAuthFail = repo.probeLlmConnectivity()
            assertTrue(remoteAuthFail.isFailure)
            val errMsg = remoteAuthFail.exceptionOrNull()?.message.orEmpty()
            assertTrue(errMsg.contains("401") || errMsg.contains("鉴权"))

            // Local image fallback succeeds
            repo.saveImageConfig(ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME))
            val localImgRes = repo.probeImageConnectivity()
            assertTrue(localImgRes.isSuccess)
            assertTrue(localImgRes.getOrThrow().contains("本地"))

            // Remote image missing API Key -> clear Chinese failure
            repo.saveImageConfig(
                ImageModelConfig(
                    providerType = ImageProviderType.OPENAI_COMPAT,
                    baseUrl = baseUrl,
                    apiKey = ""
                )
            )
            val missingKeyImgRes = repo.probeImageConnectivity()
            assertTrue(missingKeyImgRes.isFailure)
            assertTrue(missingKeyImgRes.exceptionOrNull()?.message.orEmpty().contains("API Key"))
        } finally {
            server.shutdown()
        }
    }
}
