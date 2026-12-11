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
import com.huangguo.drama.data.remote.GeneratedStoryboardBundle
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.SplitNovelBundle
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.StoryboardMarkdownCodec
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave13ScriptAndLlmResilienceTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File
    private lateinit var generator: LlmScriptGenerator

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        ProviderCircuitBreaker.shared.resetAll()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "wave13_script_llm_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient()))
    }

    @After
    fun tearDown() {
        ProviderCircuitBreaker.shared.resetAll()
        db.close()
        testRootDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private data class RepoFixture(
        val repository: DramaRepository,
        val configStore: SecureConfigStore
    )

    private fun buildFixture(subDir: String = "repo"): RepoFixture {
        val root = File(testRootDir, subDir).apply { mkdirs() }
        val exportsDir = File(root, "exports").apply { mkdirs() }
        val shotsDir = File(root, "shots").apply { mkdirs() }
        val keyframesDir = File(root, "keyframes").apply { mkdirs() }
        val audioDir = File(root, "audio").apply { mkdirs() }
        val theaterCacheDir = File(root, "theater").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val synthesizer = LocalDramaVideoSynthesizer()

        val fakeAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO
            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission = VideoTaskSubmission(
                taskId = "task_${request.shotId}",
                immediateVideoUrl = ""
            )

            override suspend fun pollStatus(
                config: VideoModelConfig,
                submission: VideoTaskSubmission
            ): VideoTaskStatusResult = VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100
            )

            override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
                ConnectionTestResult(true, 200, "ok", 10L)
        }

        val registry = VideoModelAdapterRegistry(listOf(fakeAdapter))
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )
        val repository = DramaRepository(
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
            cloudTtsService = CloudTtsService(okHttpClient, audioDir),
            lipSyncService = LipSyncService(httpSupport, shotsDir),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport
        )
        return RepoFixture(repository = repository, configStore = configStore)
    }

    private fun wrapOpenAiCompletion(content: String): String = buildJsonObject {
        put("id", "chatcmpl-wave13")
        put("choices", buildJsonArray {
            add(buildJsonObject {
                put("index", 0)
                put("message", buildJsonObject {
                    put("role", "assistant")
                    put("content", content)
                })
            })
        })
    }.toString()

    // -------------------------------------------------------------------------
    // 1. [P0 #1] Malformed / table-less Markdown import must fail & preserve shots
    // -------------------------------------------------------------------------

    @Test
    fun `importStoryboardScriptMarkdown rejects table-less and placeholder-only markdown without wiping unlocked shots`() = runTest {
        val (repo, _) = buildFixture("md_guard")
        val project = repo.createProject(
            title = "风起青萍",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "雨夜古宅暗藏密卷",
            visualStyle = "电影质感写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val episode = Episode(
            id = "ep_md_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集：夜探密室",
            synopsis = "主角潜入古宅",
            hookEnding = "黑影现身"
        )
        db.dramaDao().upsertEpisodes(listOf(episode.toEntity()))

        val unlockedShot1 = StoryboardShot(
            id = "shot_unlocked_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.PUSH_IN,
            visualPrompt = "暴雨倾盆，林渊推开朱红木门",
            dialogue = "「谁在里面？」",
            emotionMood = "紧张悬念",
            durationSeconds = 5,
            providerId = project.defaultProviderId,
            status = ShotStatus.DRAFT
        )
        val unlockedShot2 = StoryboardShot(
            id = "shot_unlocked_2",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.ORBIT,
            visualPrompt = "烛火摇曳，墙上密卷缓缓展开",
            dialogue = "「终于找到了。」",
            emotionMood = "强反转",
            durationSeconds = 6,
            providerId = project.defaultProviderId,
            status = ShotStatus.DRAFT
        )
        db.dramaDao().upsertShots(listOf(unlockedShot1.toEntity(), unlockedShot2.toEntity()))

        // Case A: table-less prose markdown
        val proseOnlyMarkdown = """
            # 第1集：夜探密室
            这里只有普通段落说明，没有任何 Markdown 分镜表格。
        """.trimIndent()
        val proseResult = repo.importStoryboardScriptMarkdown(project.id, episode.id, proseOnlyMarkdown)
        assertTrue("Expected failure on table-less markdown", proseResult.isFailure)
        assertTrue(
            "Expected IllegalArgumentException, got ${proseResult.exceptionOrNull()}",
            proseResult.exceptionOrNull() is IllegalArgumentException
        )

        val shotsAfterProse = db.dramaDao().getEpisodeShots(episode.id).map { it.toDomain() }.sortedBy { it.shotIndex }
        assertEquals(2, shotsAfterProse.size)
        assertEquals(listOf("shot_unlocked_1", "shot_unlocked_2"), shotsAfterProse.map { it.id })

        // Case B: header + placeholder row only ("本章节暂无分镜")
        val placeholderTableMarkdown = """
            | 镜号 | 景别/运镜 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 | 时长 |
            | --- | --- | --- | --- | --- | --- | --- | --- | --- |
            | - | - | - | - | - | 本章节暂无分镜 | - | - | - |
        """.trimIndent()
        val placeholderResult = repo.importStoryboardScriptMarkdown(project.id, episode.id, placeholderTableMarkdown)
        assertTrue("Expected failure on placeholder-only markdown table", placeholderResult.isFailure)
        assertTrue(placeholderResult.exceptionOrNull() is IllegalArgumentException)

        val shotsAfterPlaceholder = db.dramaDao().getEpisodeShots(episode.id).map { it.toDomain() }.sortedBy { it.shotIndex }
        assertEquals(2, shotsAfterPlaceholder.size)
        assertEquals(listOf("shot_unlocked_1", "shot_unlocked_2"), shotsAfterPlaceholder.map { it.id })

        // Direct codec call with malformed markdown also preserves existing unlocked shots
        val directPreview = StoryboardMarkdownCodec.mergeIntoExistingShots(
            projectId = project.id,
            episodeId = episode.id,
            existingShots = listOf(unlockedShot1, unlockedShot2),
            markdown = proseOnlyMarkdown
        )
        assertEquals(2, directPreview.updatedShots.size)
        assertEquals(0, directPreview.addedCount)
        assertEquals(0, directPreview.updatedCount)
        assertEquals(0, directPreview.skippedLockedCount)
    }

    // -------------------------------------------------------------------------
    // 2. [P1 #2] generateNextEpisode persists new continuation chars/scenes & remaps refs
    // -------------------------------------------------------------------------

    @Test
    fun `generateNextEpisode persists new continuation characters and scenes and remaps shot references`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val (repo, configStore) = buildFixture("next_ep_assets")
            val llmBaseUrl = server.url("/v1").toString().removeSuffix("/")
            configStore.saveLlmConfig(
                LlmModelConfig(
                    baseUrl = llmBaseUrl,
                    apiKey = "test-wave13-key",
                    modelName = "deepseek-chat",
                    temperature = 0.7f
                )
            )

            val project = repo.createProject(
                title = "霓虹追凶",
                genre = DramaGenre.DOMINEERING_CEO,
                logline = "商战与悬疑交织的顶层对决",
                visualStyle = "冷青霓虹电影感",
                providerId = VideoProviderType.LOCAL_DEMO.id
            )
            val existingChar = CharacterAsset(
                id = "char_existing_lin",
                projectId = project.id,
                name = "林渊",
                roleTag = "男主",
                appearancePrompt = "冷峻青年",
                wardrobePrompt = "黑色风衣",
                voiceStyle = "低沉磁性",
                accentColor = 0xFFFFB800L
            )
            val existingScene = SceneAsset(
                id = "scene_existing_street",
                projectId = project.id,
                name = "雨夜长街",
                environmentPrompt = "霓虹倒映湿滑柏油路",
                lightingStyle = "冷青霓虹"
            )
            val ep1 = Episode(
                id = "ep_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集：暴雨伏笔",
                synopsis = "林渊在雨夜长街截获加密U盘",
                hookEnding = "天台传来直升机轰鸣"
            )
            db.dramaDao().upsertCharacters(listOf(existingChar.toEntity()))
            db.dramaDao().upsertScene(existingScene.toEntity())
            db.dramaDao().upsertEpisodes(listOf(ep1.toEntity()))

            val continuationPayload = """
                {
                  "characters": [
                    {"name": " 林渊 ", "roleTag": "男主", "appearancePrompt": "重复角色"},
                    {"name": "陆沉", "roleTag": "反派", "appearancePrompt": "金丝眼镜冷笑", "wardrobePrompt": "深灰双排扣西装"}
                  ],
                  "scenes": [
                    {"name": "雨夜长街", "environmentPrompt": "重复场景"},
                    {"name": "天台停机坪", "environmentPrompt": "暴雨狂风中的高楼停机坪", "lightingStyle": "探照灯强逆光"}
                  ],
                  "episodes": [
                    {
                      "episodeNumber": "2",
                      "title": "第2集：天台对峙",
                      "synopsis": "林渊与陆沉在天台停机坪展开正面对决",
                      "hookEnding": "陆沉亮出真正底牌",
                      "storyMemorySummary": "林渊与陆沉在天台停机坪正面对峙",
                      "shots": [
                        {
                          "scale": "MS",
                          "camera": "PUSH_IN",
                          "characterName": "林渊",
                          "sceneName": "雨夜长街",
                          "visualPrompt": "林渊冲出雨夜长街奔向电梯间",
                          "dialogue": "「不能让他起飞！」",
                          "emotionMood": "紧迫",
                          "durationSeconds": 5.0
                        },
                        {
                          "scale": "CU",
                          "camera": "ORBIT",
                          "characterName": "陆沉",
                          "sceneName": "天台停机坪",
                          "visualPrompt": "陆沉站在天台停机坪边缘回头冷笑",
                          "dialogue": "「林渊，你来晚了一步。」",
                          "emotionMood": "强反转",
                          "durationSeconds": "6"
                        }
                      ]
                    }
                  ]
                }
            """.trimIndent()
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(wrapOpenAiCompletion(continuationPayload))
            )

            val result = repo.generateNextEpisode(project.id)
            assertTrue("Expected generateNextEpisode success, got ${result.exceptionOrNull()}", result.isSuccess)
            val ep2 = result.getOrThrow()
            assertEquals(2, ep2.episodeNumber)

            val allChars = db.dramaDao().getCharacters(project.id).map { it.toDomain() }
            assertEquals(2, allChars.size)
            assertEquals(1, allChars.count { it.name.trim() == "林渊" })
            val persistedLuChen = allChars.firstOrNull { it.name.trim() == "陆沉" }
            assertTrue("Expected new character 陆沉 to be persisted", persistedLuChen != null)

            val allScenes = db.dramaDao().getScenes(project.id).map { it.toDomain() }
            assertEquals(2, allScenes.size)
            assertEquals(1, allScenes.count { it.name.trim() == "雨夜长街" })
            val persistedHelipad = allScenes.firstOrNull { it.name.trim() == "天台停机坪" }
            assertTrue("Expected new scene 天台停机坪 to be persisted", persistedHelipad != null)

            val ep2Shots = db.dramaDao().getEpisodeShots(ep2.id).map { it.toDomain() }.sortedBy { it.shotIndex }
            assertEquals(2, ep2Shots.size)
            assertTrue("Shot 1 should reference existing 林渊", existingChar.id in ep2Shots[0].characterIds)
            assertEquals(existingScene.id, ep2Shots[0].sceneId)
            assertTrue("Shot 2 should reference persisted 陆沉", persistedLuChen!!.id in ep2Shots[1].characterIds)
            assertEquals(persistedHelipad!!.id, ep2Shots[1].sceneId)
            assertEquals(5, ep2Shots[0].durationSeconds)
            assertEquals(6, ep2Shots[1].durationSeconds)
        } finally {
            server.shutdown()
        }
    }

    // -------------------------------------------------------------------------
    // 3. [P1 #3] FlexibleIntSerializer & truncated JSON extraction resilience
    // -------------------------------------------------------------------------

    @Test
    fun `lenientJson decodes float and quoted integer fields in storyboard and split novel items`() {
        val storyboardJson = """
            {
              "episodes": [
                {
                  "episodeNumber": "3",
                  "title": "第3集",
                  "shots": [
                    {"scale": "CU", "camera": "PUSH_IN", "visualPrompt": "画面A", "durationSeconds": 5.0},
                    {"scale": "MS", "camera": "ORBIT", "visualPrompt": "画面B", "durationSeconds": "7"},
                    {"scale": "WS", "camera": "FIXED", "visualPrompt": "画面C", "durationSeconds": "6.6"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val bundle = generator.lenientJson.decodeFromString<GeneratedStoryboardBundle>(storyboardJson)
        assertEquals(1, bundle.episodes.size)
        assertEquals(3, bundle.episodes[0].episodeNumber)
        assertEquals(listOf(5, 7, 7), bundle.episodes[0].shots.map { it.durationSeconds })

        val splitNovelJson = """
            {
              "episodes": [
                {"episodeNumber": 1.0, "title": "第1集", "shots": [{"durationSeconds": "5.0"}]},
                {"episodeNumber": "2", "title": "第2集", "shots": [{"durationSeconds": 8.0}]}
              ]
            }
        """.trimIndent()
        val splitBundle = generator.lenientJson.decodeFromString<SplitNovelBundle>(splitNovelJson)
        assertEquals(listOf(1, 2), splitBundle.episodes.map { it.episodeNumber })
        assertEquals(listOf(5, 8), splitBundle.episodes.map { it.shots.first().durationSeconds })
    }

    @Test
    fun `extractJsonPayload repairs truncated mid-stream JSON payloads cleanly`() {
        // Case 1: Truncated mid-string inside second shot inside unclosed markdown fence
        val truncatedInString = """
            ```json
            {
              "episodes": [
                {
                  "episodeNumber": 1,
                  "title": "第1集：惊变",
                  "shots": [
                    {"scale": "CU", "camera": "PUSH_IN", "visualPrompt": "暴雨中林渊回眸", "durationSeconds": 5.0},
                    {"scale": "MS", "camera": "ORBIT", "visualPrompt": "他推开铁门看到一封沾血的
        """.trimIndent()
        val repaired1 = generator.extractJsonPayload(truncatedInString)
        val parsed1 = generator.lenientJson.decodeFromString<GeneratedStoryboardBundle>(repaired1)
        assertEquals(1, parsed1.episodes.size)
        assertTrue("Expected at least 1 recovered shot", parsed1.episodes[0].shots.isNotEmpty())
        assertEquals("暴雨中林渊回眸", parsed1.episodes[0].shots[0].visualPrompt)

        // Case 2: Truncated mid-key in second shot
        val truncatedMidKey = """
            {"episodes":[{"episodeNumber":1,"title":"第1集","shots":[{"scale":"CU","visualPrompt":"镜1","durationSeconds":5},{"scale":"MS","visualPr
        """.trimIndent()
        val repaired2 = generator.extractJsonPayload(truncatedMidKey)
        val parsed2 = generator.lenientJson.decodeFromString<GeneratedStoryboardBundle>(repaired2)
        assertEquals(1, parsed2.episodes.size)
        assertEquals("镜1", parsed2.episodes[0].shots[0].visualPrompt)

        // Case 3: Truncated right after colon
        val truncatedAfterColon = """
            {"episodes":[{"episodeNumber":2,"title":"第2集","shots":[{"scale":"WS","visualPrompt":"长镜头","durationSeconds":6},{"scale":"CU","durationSeconds":
        """.trimIndent()
        val repaired3 = generator.extractJsonPayload(truncatedAfterColon)
        val parsed3 = generator.lenientJson.decodeFromString<GeneratedStoryboardBundle>(repaired3)
        assertEquals(2, parsed3.episodes[0].episodeNumber)
        assertEquals("长镜头", parsed3.episodes[0].shots[0].visualPrompt)
    }

    // -------------------------------------------------------------------------
    // 4. [P2 #7] Avoid 1-char false character bindings
    // -------------------------------------------------------------------------

    @Test
    fun `resolveShotCharacterIds matches exact or delimited tokens first and skips 1-char visualPrompt matches`() {
        val charLinOneChar = CharacterAsset(
            id = "char_lin_1",
            projectId = "p1",
            name = "林",
            roleTag = "配角",
            appearancePrompt = "神秘老者",
            wardrobePrompt = "灰袍",
            voiceStyle = "沧桑",
            accentColor = 0xFFFFB800L
        )
        val charBaiOneChar = CharacterAsset(
            id = "char_bai_1",
            projectId = "p1",
            name = "白",
            roleTag = "配角",
            appearancePrompt = "白衣刺客",
            wardrobePrompt = "白袍",
            voiceStyle = "清冷",
            accentColor = 0xFF06B6D4L
        )
        val charLinYuan = CharacterAsset(
            id = "char_linyuan",
            projectId = "p1",
            name = "林渊",
            roleTag = "男主",
            appearancePrompt = "青年主角",
            wardrobePrompt = "黑色风衣",
            voiceStyle = "低沉",
            accentColor = 0xFF8B5CF6L
        )
        val roster = listOf(charLinOneChar, charBaiOneChar, charLinYuan)

        // "林渊" in characterName + "白色风衣穿过树林" in visualPrompt must NOT match 1-char "林" or "白"
        val bound1 = generator.resolveShotCharacterIds(
            characterName = "林渊",
            visualPrompt = "林渊身穿白色风衣穿过树林，神情冷峻",
            characters = roster
        )
        assertEquals(listOf("char_linyuan"), bound1)
        assertFalse("1-char character 林 must not falsely bind", "char_lin_1" in bound1)
        assertFalse("1-char character 白 must not falsely bind from 白色", "char_bai_1" in bound1)

        // Explicit delimited tokens in characterName STILL bind valid 1-char characters accurately
        val bound2 = generator.resolveShotCharacterIds(
            characterName = "林、白",
            visualPrompt = "两人在长廊尽头对峙",
            characters = roster
        )
        assertEquals(listOf("char_lin_1", "char_bai_1"), bound2)
    }
}
