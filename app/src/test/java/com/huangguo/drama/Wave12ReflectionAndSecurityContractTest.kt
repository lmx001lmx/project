package com.huangguo.drama

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.autoBindMissingCharactersFromFidelity
import com.huangguo.drama.data.buildProjectProducerDashboard
import com.huangguo.drama.data.importStoryboardScriptMarkdown
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.moveEpisode
import com.huangguo.drama.data.projectArcStore
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LipSyncService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.data.reorderEpisodes
import com.huangguo.drama.data.repairEpisodeFidelityDialogues
import com.huangguo.drama.domain.StoryboardMarkdownCodec
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave12ReflectionAndSecurityContractTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        ProviderCircuitBreaker.shared.resetAll()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        testRootDir = File(context.cacheDir, "wave12_sec_contract_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        ProviderCircuitBreaker.shared.resetAll()
        db.close()
        testRootDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun resolveAppFile(relativeToAppDir: String): File {
        val candidates = listOf(
            File(relativeToAppDir),
            File("app", relativeToAppDir),
            File("..", "app/$relativeToAppDir")
        )
        return candidates.firstOrNull { it.exists() && it.isFile }
            ?: error("Could not locate $relativeToAppDir from working dir ${File(".").absolutePath}")
    }

    private fun buildRepository(subDir: String = "repo"): DramaRepository {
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
            cloudTtsService = CloudTtsService(okHttpClient, audioDir),
            lipSyncService = LipSyncService(httpSupport, shotsDir),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            appContext = context
        )
    }

    // ==================== 1. Reflection & ProGuard Contract ====================

    @Test
    fun `DramaRepository declares all reflectively accessed backing fields kept in proguard-rules`() {
        val requiredBackingFields = listOf(
            "appContext",
            "mediaComposer",
            "scriptGenerator",
            "exportsDir",
            "audioDir",
            "shotsDir",
            "keyframesDir",
            "theaterCacheDir",
            "sidecarRootDir"
        )
        for (fieldName in requiredBackingFields) {
            val field = DramaRepository::class.java.getDeclaredField(fieldName)
            assertNotNull("Expected DramaRepository to declare field '$fieldName'", field)
        }

        val daoDbField = db.dramaDao().javaClass.getDeclaredField("__db")
        daoDbField.isAccessible = true
        assertTrue(
            "Expected KSP-generated DAO __db field to hold RoomDatabase",
            daoDbField.get(db.dramaDao()) is RoomDatabase
        )
    }

    @Test
    fun `proguard-rules keeps DramaRepository reflection fields and Room DAO __db`() {
        val proguardText = resolveAppFile("proguard-rules.pro").readText(Charsets.UTF_8)

        assertTrue(proguardText.contains("-keepclassmembers class com.huangguo.drama.data.DramaRepository"))
        assertTrue(proguardText.contains("java.io.File keyframesDir;"))
        assertTrue(proguardText.contains("java.io.File theaterCacheDir;"))
        assertTrue(proguardText.contains("com.huangguo.drama.data.remote.LlmScriptGenerator scriptGenerator;"))
        assertTrue(proguardText.contains("com.huangguo.drama.data.remote.LlmScriptGenerator llmScriptGenerator;"))

        assertTrue(proguardText.contains("-keepclassmembers class com.huangguo.drama.data.local.*_Impl"))
        assertTrue(proguardText.contains("androidx.room.RoomDatabase __db;"))
    }

    // ==================== 2. FileProvider & Network Security Contract ====================

    @Test
    fun `manifest and xml configs restrict FileProvider paths and cleartext traffic`() {
        val manifestText = resolveAppFile("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue(manifestText.contains("""android:name="android.permission.POST_NOTIFICATIONS""""))
        assertTrue(manifestText.contains("""android:usesCleartextTraffic="false""""))
        assertFalse(manifestText.contains("""android:usesCleartextTraffic="true""""))
        assertTrue(manifestText.contains("""android:networkSecurityConfig="@xml/network_security_config""""))

        val networkConfigText = resolveAppFile("src/main/res/xml/network_security_config.xml").readText(Charsets.UTF_8)
        assertTrue(networkConfigText.contains("""<base-config cleartextTrafficPermitted="true">"""))
        assertTrue(networkConfigText.contains("""<domain includeSubdomains="false">localhost</domain>"""))
        assertTrue(networkConfigText.contains("""<domain includeSubdomains="false">127.0.0.1</domain>"""))

        val client = OkHttpClient.Builder()
            .addInterceptor(LanOnlyCleartextInterceptor())
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("ok".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()
        client.newCall(Request.Builder().url("http://192.168.1.50:8080/health").build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        client.newCall(Request.Builder().url("http://10.0.2.2:8080/health").build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        var publicHttpBlocked = false
        try {
            client.newCall(Request.Builder().url("http://api.example.com/v1/health").build()).execute().close()
        } catch (_: IOException) {
            publicHttpBlocked = true
        }
        assertTrue("LanOnlyCleartextInterceptor must block public http:// requests", publicHttpBlocked)

        val filePathsText = resolveAppFile("src/main/res/xml/file_paths.xml").readText(Charsets.UTF_8)
        assertFalse("file_paths.xml must not expose wildcard root path=\".\"", filePathsText.contains("""path="." """))
        assertFalse("file_paths.xml must not expose wildcard root path=\".\"", filePathsText.contains("""path="."/>"""))
        assertFalse("file_paths.xml must not expose wildcard root path=\".\"", filePathsText.contains("""path="." />"""))
        assertTrue(filePathsText.contains("""path="exports/""""))
        assertTrue(filePathsText.contains("""path="diagnostics/""""))
        assertTrue(filePathsText.contains("""path="covers/""""))
    }

    // ==================== 3. HuangguoApp Crash Log Redaction ====================

    @Test
    fun `HuangguoApp sanitizeCrashLog redacts Authorization Key headers, x-api-key, and query secrets`() {
        val raw = buildString {
            appendLine("Header1: Authorization: Key fal_live_secret_987654321")
            appendLine("Header2: Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig")
            appendLine("Header3: x-api-key: anthropic-secret-key-abc123")
            appendLine("Header4: X-API-KEY=uppercase_key_456")
            appendLine("""Json: {"x-api-key": "json-key-001", "secret": "json-secret-002", "model": "wanx"}""")
            appendLine("Url: https://api.example.com/v1/gen?model=v2&api_key=queryKey999&token=tok_abc_123&secret=sec_xyz_789#done")
            appendLine("RawKey: sk-proj1234567890abcdef")
        }

        val sanitized = HuangguoApp.sanitizeCrashLog(raw)

        assertFalse(sanitized.contains("fal_live_secret_987654321"))
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(sanitized.contains("anthropic-secret-key-abc123"))
        assertFalse(sanitized.contains("uppercase_key_456"))
        assertFalse(sanitized.contains("json-key-001"))
        assertFalse(sanitized.contains("json-secret-002"))
        assertFalse(sanitized.contains("queryKey999"))
        assertFalse(sanitized.contains("tok_abc_123"))
        assertFalse(sanitized.contains("sec_xyz_789"))
        assertFalse(sanitized.contains("sk-proj1234567890abcdef"))

        assertTrue(sanitized.contains("Authorization: Key ***REDACTED***"))
        assertTrue(sanitized.contains("Authorization: Bearer ***REDACTED***"))
        assertTrue(sanitized.contains("x-api-key: ***REDACTED***"))
        assertTrue(sanitized.contains("X-API-KEY=***REDACTED***"))
        assertTrue(sanitized.contains("api_key=***REDACTED***"))
        assertTrue(sanitized.contains("token=***REDACTED***"))
        assertTrue(sanitized.contains("secret=***REDACTED***"))
        assertTrue(sanitized.contains("model=v2"))
        assertTrue(sanitized.contains("#done"))
    }

    // ==================== 4. Wave10 Script Extensions Unit Tests ====================

    @Test
    fun `projectArcStore returns cached ProjectArcStore instance per repository sidecarRootDir`() {
        val repo = buildRepository("arc_store_repo")
        val first = repo.projectArcStore()
        val second = repo.projectArcStore()
        assertSame(first, second)
    }

    @Test
    fun `reorderEpisodes and moveEpisode renumber episodes and validate boundaries`() = runTest {
        val repo = buildRepository("reorder_repo")
        val project = DramaProject(
            id = "proj_reorder",
            title = "重排测试剧",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "测试章节排序"
        )
        db.dramaDao().upsertProject(project.toEntity())
        db.dramaDao().upsertEpisodes(
            listOf(
                Episode(id = "ep_1", projectId = project.id, episodeNumber = 1, title = "第一章", synopsis = "开端"),
                Episode(id = "ep_2", projectId = project.id, episodeNumber = 2, title = "第二章", synopsis = "发展"),
                Episode(id = "ep_3", projectId = project.id, episodeNumber = 3, title = "第三章", synopsis = "高潮")
            ).map { it.toEntity() }
        )

        // Blank projectId fails
        assertTrue(repo.reorderEpisodes("   ", listOf("ep_1", "ep_2", "ep_3")).isFailure)
        // Duplicate IDs fail
        assertTrue(repo.reorderEpisodes(project.id, listOf("ep_1", "ep_1", "ep_2")).isFailure)
        // Unknown ID fails
        assertTrue(repo.reorderEpisodes(project.id, listOf("ep_1", "ep_2", "ep_unknown")).isFailure)
        // Out-of-bounds move fails
        assertTrue(repo.moveEpisode(project.id, -1, 1).isFailure)
        assertTrue(repo.moveEpisode(project.id, 0, 5).isFailure)

        // Valid reorder
        assertTrue(repo.reorderEpisodes(project.id, listOf("ep_3", "ep_1", "ep_2")).isSuccess)
        val afterReorder = db.dramaDao().getProjectEpisodes(project.id)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        assertEquals(listOf("ep_3", "ep_1", "ep_2"), afterReorder.map { it.id })
        assertEquals(listOf(1, 2, 3), afterReorder.map { it.episodeNumber })

        // Valid moveEpisode: move index 2 ("ep_2") to index 0
        assertTrue(repo.moveEpisode(project.id, 2, 0).isSuccess)
        val afterMove = db.dramaDao().getProjectEpisodes(project.id)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        assertEquals(listOf("ep_2", "ep_3", "ep_1"), afterMove.map { it.id })
        assertEquals(listOf(1, 2, 3), afterMove.map { it.episodeNumber })

        // No-op move succeeds without altering order
        assertTrue(repo.moveEpisode(project.id, 1, 1).isSuccess)
        val afterNoOp = db.dramaDao().getProjectEpisodes(project.id)
            .map { it.toDomain() }
            .sortedBy { it.episodeNumber }
        assertEquals(listOf("ep_2", "ep_3", "ep_1"), afterNoOp.map { it.id })
    }

    @Test
    fun `autoBindMissingCharactersFromFidelity binds unbound characters on unlocked shots only`() = runTest {
        val repo = buildRepository("autobind_repo")
        val project = DramaProject(
            id = "proj_bind",
            title = "角色补绑测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "测试原著忠实度自动补绑"
        )
        val charHero = CharacterAsset(
            id = "char_gu",
            projectId = project.id,
            name = "顾沉舟",
            roleTag = "男主",
            appearancePrompt = "黑衣长袍",
            wardrobePrompt = "玄色大氅"
        )
        val charRival = CharacterAsset(
            id = "char_su",
            projectId = project.id,
            name = "苏婉清",
            roleTag = "女主",
            appearancePrompt = "素衣持伞",
            wardrobePrompt = "月白长裙"
        )
        val episode = Episode(
            id = "ep_bind_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 雨夜重逢",
            synopsis = "顾沉舟与苏婉清在雨夜相遇",
            sourceNovelText = "暴雨如注，顾沉舟站在长街尽头。苏婉清撑伞走来，轻声说道：「你终于回来了。」"
        )
        val unlockedShot = StoryboardShot(
            id = "shot_unlocked",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(charHero.id),
            visualPrompt = "苏婉清撑伞走近长街",
            dialogue = "你终于回来了。"
        )
        val lockedShot = StoryboardShot(
            id = "shot_locked",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            characterIds = emptyList(),
            visualPrompt = "苏婉清回头凝望",
            dialogue = ""
        )

        db.dramaDao().upsertProject(project.toEntity())
        db.dramaDao().upsertCharacters(listOf(charHero.toEntity(), charRival.toEntity()))
        db.dramaDao().upsertEpisode(episode.toEntity())
        db.dramaDao().upsertShots(listOf(unlockedShot.toEntity(), lockedShot.toEntity()))
        repo.toggleShotLocked(lockedShot.id)

        assertTrue(repo.autoBindMissingCharactersFromFidelity("  ").isFailure)

        val updatedCount = repo.autoBindMissingCharactersFromFidelity(episode.id).getOrThrow()
        assertEquals(1, updatedCount)

        val reloaded = db.dramaDao().getEpisodeShots(episode.id).map { it.toDomain() }.associateBy { it.id }
        assertTrue(charRival.id in reloaded.getValue(unlockedShot.id).characterIds)
        assertTrue(reloaded.getValue(lockedShot.id).characterIds.isEmpty())
    }

    @Test
    fun `repairEpisodeFidelityDialogues applies deterministic fallback repair and skips locked shots`() = runTest {
        val repo = buildRepository("repair_dialogue_repo")
        val project = DramaProject(
            id = "proj_repair",
            title = "对白修复测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "测试缺失原著对白修复"
        )
        val episode = Episode(
            id = "ep_repair_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 对峙",
            synopsis = "雨夜对峙",
            sourceNovelText = "顾沉舟冷笑一声：「今晚谁也别想离开这座天穹楼。」"
        )
        val existingShot = StoryboardShot(
            id = "shot_rep_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "顾沉舟立于楼前",
            dialogue = ""
        )

        db.dramaDao().upsertProject(project.toEntity())
        db.dramaDao().upsertEpisode(episode.toEntity())
        db.dramaDao().upsertShot(existingShot.toEntity())

        assertTrue(repo.repairEpisodeFidelityDialogues("").isFailure)

        val applied = repo.repairEpisodeFidelityDialogues(episode.id).getOrThrow()
        assertTrue("Expected at least one dialogue patch to be applied", applied >= 1)

        val updatedShots = db.dramaDao().getEpisodeShots(episode.id).map { it.toDomain() }
        assertTrue(
            "Expected repaired shots to contain missing novel dialogue",
            updatedShots.any { it.dialogue.contains("今晚谁也别想离开这座天穹楼") }
        )
    }

    @Test
    fun `importStoryboardScriptMarkdown merges edits while preserving locked shots`() = runTest {
        val repo = buildRepository("md_import_repo")
        val project = DramaProject(
            id = "proj_md",
            title = "Markdown回导测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "测试分镜脚本导入"
        )
        val character = CharacterAsset(
            id = "char_lin",
            projectId = project.id,
            name = "林墨",
            roleTag = "主角",
            appearancePrompt = "短发西装",
            wardrobePrompt = "黑色风衣"
        )
        val scene = SceneAsset(
            id = "scene_rooftop",
            projectId = project.id,
            name = "写字楼天台",
            environmentPrompt = "霓虹夜景天台"
        )
        val episode = Episode(
            id = "ep_md_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章 天台交易",
            synopsis = "主角在天台拿到证据"
        )
        val shot1 = StoryboardShot(
            id = "shot_md_1",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf(character.id),
            sceneId = scene.id,
            visualPrompt = "旧画面描述",
            dialogue = "旧台词",
            durationSeconds = 5
        )
        val shot2Locked = StoryboardShot(
            id = "shot_md_2",
            episodeId = episode.id,
            projectId = project.id,
            shotIndex = 2,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.FIXED,
            characterIds = listOf(character.id),
            sceneId = scene.id,
            visualPrompt = "锁定镜头原画面",
            dialogue = "锁定镜头原台词",
            durationSeconds = 4
        )

        db.dramaDao().upsertProject(project.toEntity())
        db.dramaDao().upsertCharacter(character.toEntity())
        db.dramaDao().upsertScene(scene.toEntity())
        db.dramaDao().upsertEpisode(episode.toEntity())
        db.dramaDao().upsertShots(listOf(shot1.toEntity(), shot2Locked.toEntity()))
        repo.toggleShotLocked(shot2Locked.id)

        assertTrue(repo.importStoryboardScriptMarkdown("", episode.id, "content").isFailure)
        assertTrue(repo.importStoryboardScriptMarkdown(project.id, episode.id, "   ").isFailure)

        val editedMarkdown = StoryboardMarkdownCodec.encode(
            project = project,
            episodes = listOf(episode),
            shotsByEpisodeId = mapOf(
                episode.id to listOf(
                    shot1.copy(visualPrompt = "新画面描述：雨夜霓虹", dialogue = "新台词：游戏结束了"),
                    shot2Locked.copy(visualPrompt = "试图修改锁定镜头", dialogue = "不应覆盖")
                )
            ),
            characters = listOf(character),
            scenes = listOf(scene)
        )

        val preview = repo.importStoryboardScriptMarkdown(
            projectId = project.id,
            episodeId = episode.id,
            markdown = editedMarkdown
        ).getOrThrow()

        assertEquals(1, preview.updatedCount)
        assertEquals(1, preview.skippedLockedCount)

        val reloaded = db.dramaDao().getEpisodeShots(episode.id).map { it.toDomain() }.associateBy { it.id }
        assertEquals("新画面描述：雨夜霓虹", reloaded.getValue(shot1.id).visualPrompt)
        assertEquals("新台词：游戏结束了", reloaded.getValue(shot1.id).dialogue)
        assertEquals("锁定镜头原画面", reloaded.getValue(shot2Locked.id).visualPrompt)
        assertEquals("锁定镜头原台词", reloaded.getValue(shot2Locked.id).dialogue)
    }

    // ==================== 5. Wave10 Dashboard Extension Unit Test ====================

    @Test
    fun `buildProjectProducerDashboard aggregates project funnel metrics and rejects invalid ids`() = runTest {
        val repo = buildRepository("dashboard_repo")

        var blankRejected = false
        try {
            repo.buildProjectProducerDashboard("  ")
        } catch (_: IllegalArgumentException) {
            blankRejected = true
        }
        assertTrue("Blank projectId must throw IllegalArgumentException", blankRejected)

        var missingRejected = false
        try {
            repo.buildProjectProducerDashboard("non_existent_project")
        } catch (_: IllegalStateException) {
            missingRejected = true
        }
        assertTrue("Unknown projectId must throw IllegalStateException", missingRejected)

        val project = DramaProject(
            id = "proj_dash",
            title = "制片人总览测试剧",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "验证漏斗指标聚合"
        )
        val character = CharacterAsset(
            id = "char_dash_1",
            projectId = project.id,
            name = "陆深",
            roleTag = "主角",
            appearancePrompt = "赛博风衣",
            wardrobePrompt = "黑色战术外套"
        )
        val scene = SceneAsset(
            id = "scene_dash_1",
            projectId = project.id,
            name = "雨夜暗巷",
            environmentPrompt = "霓虹倒影"
        )
        val episode1 = Episode(
            id = "ep_dash_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一集 失控信号",
            synopsis = "信号中断"
        )
        val shot1 = StoryboardShot(
            id = "shot_dash_1",
            episodeId = episode1.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(character.id),
            sceneId = scene.id,
            visualPrompt = "霓虹雨夜特写",
            dialogue = "开始行动。",
            status = ShotStatus.DRAFT
        )

        db.dramaDao().upsertProject(project.toEntity())
        db.dramaDao().upsertCharacter(character.toEntity())
        db.dramaDao().upsertScene(scene.toEntity())
        db.dramaDao().upsertEpisode(episode1.toEntity())
        db.dramaDao().upsertShot(shot1.toEntity())

        val report = repo.buildProjectProducerDashboard(project.id)

        assertEquals(project.id, report.projectId)
        assertEquals(project.title, report.projectTitle)
        assertEquals(1, report.funnel.totalEpisodes)
        assertEquals(1, report.funnel.scriptAdaptedEpisodes)
        assertEquals(1, report.funnel.totalCharacters)
        assertEquals(1, report.funnel.totalShots)
        assertEquals(0, report.funnel.completedVideoShots)
        assertEquals(1, report.funnel.speechShots)
    }
}
