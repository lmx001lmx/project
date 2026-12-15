package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.ShotProjectRefRow
import com.huangguo.drama.data.local.ShotTakeEntity
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.RemoteTaskPhase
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave7LifecycleRoutingAndBatchTest {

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
        testRootDir = File(context.cacheDir, "wave7_lane8_${UUID.randomUUID().toString().take(8)}").apply {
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

    private fun buildRepository(
        subDirName: String = "repo_w7",
        repoContext: Context? = context
    ): Pair<DramaRepository, File> {
        val deviceRoot = File(testRootDir, subDirName).apply { mkdirs() }
        val exportsDir = File(deviceRoot, "exports").apply { mkdirs() }
        val keyframesDir = File(deviceRoot, "keyframes").apply { mkdirs() }
        val audioDir = File(deviceRoot, "audio").apply { mkdirs() }
        val shotsDir = File(deviceRoot, "shots").apply { mkdirs() }
        val theaterCacheDir = File(deviceRoot, "theater_cache").apply { mkdirs() }
        val okHttpClient = OkHttpClient()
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
                    taskId = "task_${request.shotId}",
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
                ConnectionTestResult(true, 200, "OK", 10L)
        }

        val registry = VideoModelAdapterRegistry(listOf(fakeAdapter))
        val coordinator = VideoGenerationCoordinator(
            dao = db.dramaDao(),
            configStore = configStore,
            adapterRegistry = registry,
            httpClient = okHttpClient,
            shotsDir = shotsDir
        )
        val repo = DramaRepository(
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
            appContext = repoContext
        )
        return repo to deviceRoot
    }

    private fun makeShot(
        id: String,
        projectId: String,
        episodeId: String,
        index: Int,
        dialogue: String = "台词$index",
        narration: String = "",
        visualPrompt: String = "画面提示词$index",
        durationSeconds: Int = 5,
        providerId: String = "local_demo",
        modelName: String = "demo-v1",
        characterIds: List<String> = emptyList(),
        localVideoPath: String = "",
        lipSyncedVideoPath: String = ""
    ) = StoryboardShot(
        id = id,
        episodeId = episodeId,
        projectId = projectId,
        shotIndex = index,
        scale = ShotScale.MS,
        cameraMovement = CameraMovement.PUSH_IN,
        characterIds = characterIds,
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        emotionMood = "紧张",
        durationSeconds = durationSeconds,
        providerId = providerId,
        modelName = modelName,
        status = if (localVideoPath.isNotBlank()) ShotStatus.COMPLETED else ShotStatus.DRAFT,
        progressPercent = if (localVideoPath.isNotBlank()) 100 else 0,
        localVideoPath = localVideoPath,
        lipSyncedVideoPath = lipSyncedVideoPath,
        narration = narration,
        updatedAt = 1_000L + index
    )

    // ==================== 1. DramaDatabase SQL Projections ====================

    @Test
    fun `dao episode summaries exclude sourceNovelText and observeEpisodeTakes and shotRefs work`() = runTest {
        val dao = db.dramaDao()
        val project = DramaProject(
            id = "proj_sql_1",
            title = "超长剧投影测试",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "百集长篇",
            visualStyle = "电影写实"
        )
        dao.upsertProject(project.toEntity())

        val hugeNovel = "正文内容".repeat(5_000)
        dao.upsertEpisodes(
            listOf(
                EpisodeEntity(
                    id = "ep_2",
                    projectId = project.id,
                    episodeNumber = 2,
                    title = "第二集 决战",
                    synopsis = "雨夜决战",
                    hookEnding = "黑影现身",
                    exportedVideoPath = "/exports/ep2.mp4",
                    exportedAt = 20_000L,
                    sourceNovelText = hugeNovel
                ),
                EpisodeEntity(
                    id = "ep_1",
                    projectId = project.id,
                    episodeNumber = 1,
                    title = "第一集 起风",
                    synopsis = "风起云涌",
                    hookEnding = "密信曝光",
                    exportedVideoPath = "",
                    exportedAt = 10_000L,
                    sourceNovelText = hugeNovel
                )
            )
        )

        val summaries = dao.observeEpisodeSummaries(project.id).first()
        assertEquals(listOf("ep_1", "ep_2"), summaries.map { it.id })
        assertEquals("DRAFT", summaries[0].status)
        assertEquals(10_000L, summaries[0].updatedAt)
        assertEquals("EXPORTED", summaries[1].status)
        assertEquals("/exports/ep2.mp4", summaries[1].exportedVideoPath)
        assertEquals(20_000L, summaries[1].updatedAt)
        assertEquals(summaries, dao.getEpisodeSummaries(project.id))

        dao.upsertShots(
            listOf(
                makeShot("shot_e1_1", project.id, "ep_1", 1).toEntity(),
                makeShot("shot_e1_2", project.id, "ep_1", 2).toEntity(),
                makeShot("shot_e2_1", project.id, "ep_2", 1).toEntity()
            )
        )

        dao.upsertShotTake(
            ShotTakeEntity(
                id = "take_old",
                shotId = "shot_e1_1",
                projectId = project.id,
                providerId = "seedance",
                modelName = "v1",
                remoteVideoUrl = "",
                localVideoPath = "/shots/old.mp4",
                isSelected = false,
                createdAt = 1_000L,
                note = "v1"
            )
        )
        dao.upsertShotTake(
            ShotTakeEntity(
                id = "take_new",
                shotId = "shot_e1_2",
                projectId = project.id,
                providerId = "seedance",
                modelName = "v2",
                remoteVideoUrl = "",
                localVideoPath = "/shots/new.mp4",
                isSelected = true,
                createdAt = 2_000L,
                note = "v2"
            )
        )
        dao.upsertShotTake(
            ShotTakeEntity(
                id = "take_ep2",
                shotId = "shot_e2_1",
                projectId = project.id,
                providerId = "kling",
                modelName = "v1",
                remoteVideoUrl = "",
                localVideoPath = "/shots/ep2.mp4",
                isSelected = true,
                createdAt = 3_000L,
                note = "ep2"
            )
        )

        val ep1Takes = dao.observeEpisodeTakes("ep_1").first()
        assertEquals(listOf("take_new", "take_old"), ep1Takes.map { it.id })

        val refs = dao.getShotProjectRefsByProject(project.id).associateBy { it.id }
        assertEquals(3, refs.size)
        assertEquals(ShotProjectRefRow("shot_e1_1", project.id, "ep_1"), refs["shot_e1_1"])
        assertEquals(ShotProjectRefRow("shot_e2_1", project.id, "ep_2"), dao.getShotProjectRef("shot_e2_1"))
        assertEquals(3, dao.getAllShotProjectRefs().size)
    }

    // ==================== 2. ActualCostLedgerAnalyzer ====================

    @Test
    fun `ledger summarize computes byStage and csv includes stage column with backward compatibility`() {
        val entries = listOf(
            ActualCostLedgerEntry(
                id = "e_video",
                timestamp = 1_000L,
                shotId = "shot_1",
                providerId = "seedance",
                providerName = "即梦 Seedance",
                modelName = "seedance-v1",
                action = "SUBMIT",
                durationSeconds = 5,
                amountCny = 2.5,
                outcome = "SUCCEEDED"
            ),
            ActualCostLedgerEntry(
                id = "e_tts",
                timestamp = 2_000L,
                shotId = "shot_1",
                providerId = "minimax_tts",
                providerName = "MiniMax TTS",
                modelName = "speech-02",
                action = "TTS_SYNTHESIS",
                durationSeconds = 5,
                amountCny = 0.35,
                outcome = "SUCCEEDED"
            ),
            ActualCostLedgerEntry(
                id = "e_llm",
                timestamp = 3_000L,
                shotId = "shot_2",
                providerId = "deepseek",
                providerName = "DeepSeek",
                modelName = "deepseek-chat",
                action = "LLM_SCRIPT",
                durationSeconds = 0,
                amountCny = 0.15,
                outcome = "SUCCEEDED"
            ),
            ActualCostLedgerEntry(
                id = "e_img",
                timestamp = 4_000L,
                shotId = "shot_2",
                providerId = "flux",
                providerName = "Flux",
                modelName = "flux-pro",
                action = "IMAGE_KEYFRAME",
                durationSeconds = 0,
                amountCny = 0.40,
                outcome = "SUCCEEDED"
            )
        )
        val contextMap = mapOf(
            "shot_1" to LedgerShotContext("ep_1", "第1集", "proj_1", "剧目A"),
            "shot_2" to LedgerShotContext("ep_2", "第2集", "proj_1", "剧目A")
        )

        val summary = ActualCostLedgerAnalyzer.summarize(entries, contextMap)
        assertEquals(3.40, summary.totalAmountCny, 0.0001)
        assertEquals(2.5, summary.byStage["video"] ?: 0.0, 0.0001)
        assertEquals(0.40, summary.byStage["image"] ?: 0.0, 0.0001)
        assertEquals(0.35, summary.byStage["tts"] ?: 0.0, 0.0001)
        assertEquals(0.15, summary.byStage["llm"] ?: 0.0, 0.0001)

        val csv = ActualCostLedgerAnalyzer.toCsv(entries, contextMap)
        val lines = csv.trim().lines()
        assertTrue(lines[0].startsWith("timestamp,time_iso,project,episode,shot_id"))
        assertTrue(lines[0].endsWith(",stage"))
        assertTrue(lines[1].endsWith(",video"))
        assertTrue(lines[2].endsWith(",tts"))
        assertTrue(lines[3].endsWith(",llm"))
        assertTrue(lines[4].endsWith(",image"))
    }

    // ==================== 3. ProjectLifecycleStore ====================

    @Test
    fun `stale trash scan cannot delete restored or newly trashed project`() = runTest {
        val (repo, root) = buildRepository()
        val dao = db.dramaDao()
        val project = DramaProject("book", "原著", DramaGenre.NOVEL_GENERAL, "简介")
        val episode = Episode("episode", project.id, 1, "第一章", "简介")
        val media = File(root, "shots/keep.mp4").apply { writeText("film") }
        val shot = makeShot("shot", project.id, episode.id, 1, localVideoPath = media.path).toEntity()
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot)
        val store = repo.projectLifecycleStore(root)
        store.softDeleteProject(project.id, nowMs = 1L)
        val candidate = store.expiredTrashRecords(14).single()
        repo.restoreTrashedProject(root, project.id)
        assertFalse(repo.purgeTrashedProjectIfUnchanged(root, candidate, 14))
        store.softDeleteProject(project.id, nowMs = 2L)
        assertFalse(repo.purgeTrashedProjectIfUnchanged(root, candidate, 14))
        assertEquals(project.toEntity(), dao.getProject(project.id))
        assertEquals(shot, dao.getShot(shot.id))
        assertEquals("film", media.readText())
    }

    @Test
    fun `strict budget read replays a pending import only once and refuses corrupted ledger export`() = runTest {
        val (repo, root) = buildRepository()
        val project = DramaProject("proj_123456789abc", "原著", DramaGenre.NOVEL_GENERAL, "简介")
        db.dramaDao().upsertProject(project.toEntity())
        val entry = ActualCostLedgerEntry("payment", 1L, "shot", "mock", "mock", "model", "SUBMIT", 4, 2.25, projectId = project.id)
        val journal = File(root, "portable_imports/${"a".repeat(32)}.json")
        journal.parentFile!!.mkdirs()
        journal.writeText(Json.encodeToString(PortableImportJournal(project.id, ledger = listOf(Json.encodeToString(entry)))))
        repeat(2) { assertEquals(listOf(entry), repo.readBudgetEntries()) }
        repo.recoverPortableImports()
        assertFalse(journal.exists())
        assertEquals(listOf(entry), repo.readBudgetEntries())
        repo.costLedgerFile.appendText("{broken\n")
        assertTrue(runCatching { repo.collectProjectCostLedgerLines(project.id, emptySet(), emptySet()) }.isFailure)
    }

    @Test
    fun `project lifecycle store supports trash expiration archive pin tags and recovery`() {
        val storeDir = File(testRootDir, "lifecycle_case")
        val store = ProjectLifecycleStore.inDirectory(storeDir)
        val dayMs = 24L * 60L * 60L * 1000L
        val baseNow = 1_750_000_000_000L

        store.setPinned("proj_a", true, nowMs = baseNow)
        store.setTags("proj_a", listOf("  古装 ", "爆款", "古装", ""))
        store.setArchived("proj_b", true, nowMs = baseNow)

        assertTrue(store.isPinned("proj_a"))
        assertEquals(listOf("古装", "爆款"), store.getTags("proj_a"))
        assertEquals(setOf("proj_a"), store.findProjectIdsByTag("爆款"))
        assertTrue(store.isArchived("proj_b"))
        assertEquals(setOf("proj_b"), store.listArchivedProjectIds())

        // 软删除会自动取消置顶
        store.softDeleteProject("proj_a", nowMs = baseNow - 15 * dayMs)
        store.softDeleteProject("proj_c", nowMs = baseNow - 10 * dayMs)

        assertFalse(store.isPinned("proj_a"))
        assertEquals(setOf("proj_c", "proj_a"), store.listTrashedProjectIds())
        assertEquals(
            listOf("proj_a"),
            store.listExpiredTrashProjectIds(retentionDays = 14, nowMs = baseNow)
        )

        // 恢复 proj_a
        val restored = store.restoreProject("proj_a", nowMs = baseNow)
        assertNotNull(restored)
        assertFalse(store.isTrashed("proj_a"))
        assertEquals(setOf("proj_c"), store.listTrashedProjectIds())

        // 重新加载实例验证落盘一致性
        val reloaded = ProjectLifecycleStore(File(storeDir, ProjectLifecycleStore.DEFAULT_FILE_NAME))
        assertEquals(listOf("古装", "爆款"), reloaded.getTags("proj_a"))
        assertTrue(reloaded.isTrashed("proj_c"))

        // 损坏 JSON 不可降级为空表或允许覆盖原文件
        val lifecycleFile = File(storeDir, ProjectLifecycleStore.DEFAULT_FILE_NAME)
        lifecycleFile.writeText("{corrupt json", Charsets.UTF_8)
        assertTrue(runCatching { reloaded.loadAll() }.exceptionOrNull() is CorruptedProjectLifecycleException)
        assertTrue(runCatching { reloaded.isTrashed("proj_c") }.exceptionOrNull() is CorruptedProjectLifecycleException)
        assertTrue(runCatching { reloaded.setPinned("proj_other", true) }.exceptionOrNull() is CorruptedProjectLifecycleException)
        assertTrue(runCatching { reloaded.setTags("proj_other", listOf("标签")) }.exceptionOrNull() is CorruptedProjectLifecycleException)
        assertTrue(runCatching { reloaded.softDeleteProject("proj_other") }.exceptionOrNull() is CorruptedProjectLifecycleException)
        assertEquals("{corrupt json", lifecycleFile.readText(Charsets.UTF_8))

        // 重建实例仍保持损坏拦截
        val restarted = ProjectLifecycleStore(lifecycleFile)
        assertTrue(runCatching { restarted.loadAll() }.exceptionOrNull() is CorruptedProjectLifecycleException)
    }

    @Test
    fun `corrupted lifecycle file blocks production and preserves file while corrupted routing refuses silent fallback`() = runTest {
        val (repo, deviceRoot) = buildRepository(subDirName = "repo_corrupt_sidecars", repoContext = null)
        val dao = db.dramaDao()
        val project = DramaProject(
            id = "proj_guard_01",
            title = "风控测试工程",
            genre = DramaGenre.NOVEL_GENERAL,
            logline = "校验侧车损坏拦截"
        )
        val episode = Episode(
            id = "ep_guard_01",
            projectId = project.id,
            episodeNumber = 1,
            title = "第一章",
            synopsis = "简介"
        )
        val shot = makeShot("shot_guard_01", project.id, episode.id, 1)
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(shot.toEntity())

        // 1. 生命周期文件不存在时可正常通过
        repo.requireProductionAllowed(project.id)
        val lifecycleStore = repo.projectLifecycleStore(deviceRoot)
        lifecycleStore.softDeleteProject("proj_trashed", nowMs = 1_000L)
        lifecycleStore.setPinned(project.id, pinned = true, nowMs = 2_000L)
        val lifecycleFile = lifecycleStore.getStorageFile()
        lifecycleFile.writeText("{broken_lifecycle", Charsets.UTF_8)

        assertTrue(runCatching { repo.requireProductionAllowed(project.id) }.exceptionOrNull() is BudgetExceededException)
        assertTrue(runCatching { repo.isProjectTrashed(project.id) }.exceptionOrNull() is CorruptedProjectLifecycleException)
        assertTrue(repo.generateShotVideo(shot.id).exceptionOrNull() is BudgetExceededException)
        assertTrue(runCatching { lifecycleStore.setTags(project.id, listOf("新标签")) }.exceptionOrNull() is CorruptedProjectLifecycleException)
        assertEquals("{broken_lifecycle", lifecycleFile.readText(Charsets.UTF_8))
        val archiveWithBadLifecycle = File(testRootDir, "bad_lifecycle_export.zip")
        assertTrue(repo.exportPortableProjectArchive(project.id, archiveWithBadLifecycle).exceptionOrNull() is CorruptedProjectLifecycleException)

        // 修复干净生命周期文件以便独立验证项目路由损坏拦截
        lifecycleStore.getStorageFile().delete()
        lifecycleStore.setPinned(project.id, pinned = true, nowMs = 3_000L)

        // 2. 路由文件不存在时使用全局默认配置
        repo.configStore.saveLlmConfig(LlmModelConfig(modelName = "global-llm"))
        repo.configStore.saveImageConfig(ImageModelConfig(modelName = "global-img"))
        assertNull(repo.projectModelRoutingStore.getRouting(project.id))
        assertEquals("global-llm", repo.resolveLlmConfigForProject(project.id).modelName)
        assertEquals("global-img", repo.resolveImageConfigForProject(project.id).modelName)

        // 配置与全局不同的项目路由后损坏文件：模型解析、成本估算、新视频提交和备份导出均需拒绝，且保留损坏文件
        repo.projectModelRoutingStore.saveRouting(
            ProjectModelRoutingConfig(
                projectId = project.id,
                videoProviderId = VideoProviderType.LOCAL_DEMO.id,
                llmModelName = "project-llm",
                imageModelName = "project-img"
            )
        )
        assertEquals("project-llm", repo.resolveLlmConfigForProject(project.id).modelName)
        assertEquals("project-img", repo.resolveImageConfigForProject(project.id).modelName)
        assertEquals("global-llm", repo.resolveLlmConfigForProject("other").modelName)
        assertEquals("global-img", repo.resolveImageConfigForProject("other").modelName)
        val routingFile = repo.projectModelRoutingStore.routingFileFor(project.id)
        assertTrue(routingFile.exists())
        routingFile.writeText("", Charsets.UTF_8)

        assertTrue(runCatching { repo.projectModelRoutingStore.getRouting(project.id) }.exceptionOrNull() is CorruptedProjectRoutingException)
        assertTrue(runCatching { repo.resolveLlmConfigForProject(project.id) }.exceptionOrNull() is CorruptedProjectRoutingException)
        assertTrue(runCatching { repo.resolveImageConfigForProject(project.id) }.exceptionOrNull() is CorruptedProjectRoutingException)
        assertTrue(runCatching { repo.estimateEpisodeProductionCost(episode.id, false) }.exceptionOrNull() is CorruptedProjectRoutingException)
        assertTrue(repo.generateShotVideo(shot.id).exceptionOrNull() is CorruptedProjectRoutingException)
        val archiveWithBadRouting = File(testRootDir, "bad_routing_export.zip")
        assertTrue(repo.exportPortableProjectArchive(project.id, archiveWithBadRouting).exceptionOrNull() is CorruptedProjectRoutingException)
        assertTrue(routingFile.exists())
        assertEquals("", routingFile.readText(Charsets.UTF_8))

        // 显式清除覆盖后恢复全局默认路由
        assertTrue(repo.projectModelRoutingStore.clearRouting(project.id))
        assertFalse(routingFile.exists())
        assertEquals("global-llm", repo.resolveLlmConfigForProject(project.id).modelName)
        assertEquals("global-img", repo.resolveImageConfigForProject(project.id).modelName)
    }

    // ==================== 4. ProjectModelRoutingStore ====================

    @Test
    fun `project model routing store persists per-project sidecar and rejects plaintext secrets`() {
        val store = ProjectModelRoutingStore(File(testRootDir, "routing_case"))
        val saved = store.saveRouting(
            ProjectModelRoutingConfig(
                projectId = "proj_001",
                videoProviderId = "seedance",
                videoModelName = "seedance-1-5-pro",
                videoResolution = "1080p",
                imageModelName = "flux-kontext-pro",
                llmModelName = "deepseek-v3",
                ttsProviderType = "minimax_t2a",
                lipSyncProviderType = "wav2lip_cloud"
            ),
            nowMs = 5_000L
        )

        val expectedFile = File(File(testRootDir, "routing_case/project_routing"), "routing_proj_001.json")
        assertTrue(expectedFile.exists())
        assertEquals(saved, store.getRouting("proj_001"))
        assertEquals(1, store.listAllRoutings().size)

        // 路径穿越字符自动消毒
        val traversalFile = store.routingFileFor("../evil/proj")
        assertEquals(store.getRoutingDir().canonicalPath, traversalFile.parentFile?.canonicalPath)
        assertTrue(traversalFile.name.startsWith("routing_"))

        // 严禁写入明文密钥
        try {
            store.saveRouting(
                ProjectModelRoutingConfig(
                    projectId = "proj_secret",
                    llmModelName = "sk-live-1234567890abcdef"
                )
            )
            fail("Expected IllegalArgumentException for plaintext secret")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("密钥"))
        }

        // 清除覆盖后侧车文件应被移除
        assertTrue(store.clearRouting("proj_001"))
        assertNull(store.getRouting("proj_001"))
        assertFalse(expectedFile.exists())
    }

    // ==================== 5. DramaRepositoryWave7Extensions ====================

    @Test
    fun `split and merge storyboard shots preserve order migrate notes and respect locks`() = runTest {
        val (repo, _) = buildRepository("repo_split_merge")
        val dao = db.dramaDao()
        val project = DramaProject(
            id = "proj_sm",
            title = "拆合测试剧",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "霓虹追击",
            visualStyle = "赛博写实"
        )
        val episode = Episode(
            id = "ep_sm_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "开场",
            hookEnding = "伏笔"
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShots(
            listOf(
                makeShot(
                    id = "s1",
                    projectId = project.id,
                    episodeId = episode.id,
                    index = 1,
                    dialogue = "你以为这就结束了吗？真正的游戏才刚刚开始！",
                    narration = "夜雨倾盆。霓虹闪烁。",
                    visualPrompt = "雨夜天台对峙",
                    durationSeconds = 5,
                    characterIds = listOf("char_1")
                ).toEntity(),
                makeShot(
                    id = "s2",
                    projectId = project.id,
                    episodeId = episode.id,
                    index = 2,
                    dialogue = "后退一步！",
                    visualPrompt = "特写拔枪",
                    durationSeconds = 4,
                    characterIds = listOf("char_2")
                ).toEntity()
            )
        )

        // 1. 拆分 s1：按问号拆台词、按 3+2 拆时长、重排 1..3
        val splitResult = repo.splitStoryboardShot("s1")
        assertTrue(splitResult.isSuccess)
        val (firstHalf, secondHalf) = splitResult.getOrThrow()
        assertEquals("你以为这就结束了吗？", firstHalf.dialogue)
        assertEquals("真正的游戏才刚刚开始！", secondHalf.dialogue)
        assertEquals(3, firstHalf.durationSeconds)
        assertEquals(2, secondHalf.durationSeconds)
        assertEquals(1, firstHalf.shotIndex)
        assertEquals(2, secondHalf.shotIndex)

        val afterSplit = repo.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        assertEquals(listOf(1, 2, 3), afterSplit.map { it.shotIndex })
        assertEquals(listOf("s1", secondHalf.id, "s2"), afterSplit.map { it.id })

        // 2. 给 secondHalf 添加一条已解决批注和一条未解决批注，再合并 s1 与 secondHalf
        val note1 = repo.addShotReviewNote(project.id, episode.id, secondHalf.id, ReviewIssueTag.PACING, "节奏偏慢")
        val note2 = repo.addShotReviewNote(project.id, episode.id, secondHalf.id, ReviewIssueTag.DIALOGUE, "重音调整")
        repo.toggleShotReviewNoteResolved(note2.id, true)

        // 校验非相邻不可合并
        assertTrue(repo.mergeAdjacentStoryboardShots("s1", "s2").isFailure)

        // 校验锁定不可合并
        repo.batchSetShotsLocked(listOf(secondHalf.id), locked = true)
        assertTrue(repo.mergeAdjacentStoryboardShots("s1", secondHalf.id).isFailure)
        repo.batchSetShotsLocked(listOf(secondHalf.id), locked = false)

        val mergeResult = repo.mergeAdjacentStoryboardShots("s1", secondHalf.id)
        assertTrue(mergeResult.isSuccess)
        val merged = mergeResult.getOrThrow()
        assertEquals("s1", merged.id)
        assertEquals(5, merged.durationSeconds)
        assertTrue(merged.dialogue.contains("你以为这就结束了吗？"))
        assertTrue(merged.dialogue.contains("真正的游戏才刚刚开始！"))

        val afterMerge = repo.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        assertEquals(listOf("s1", "s2"), afterMerge.map { it.id })
        assertEquals(listOf(1, 2), afterMerge.map { it.shotIndex })

        val migratedNotes = repo.getShotReviewNotesForEpisode(episode.id)
        assertEquals(2, migratedNotes.size)
        assertTrue(migratedNotes.all { it.shotId == "s1" })
        assertEquals(1, migratedNotes.count { it.resolved })
        assertEquals(1, migratedNotes.count { !it.resolved })
        assertTrue(migratedNotes.any { it.comment == note1.comment })
    }

    @Test
    fun `batch shot operations skip locked shots and renumber indices after batch delete`() = runTest {
        val (repo, _) = buildRepository("repo_batch_ops")
        val dao = db.dramaDao()
        val project = DramaProject(
            id = "proj_b",
            title = "批量操作测试",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "逆袭",
            visualStyle = "写实"
        )
        val episode = Episode(
            id = "ep_b_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "开篇",
            hookEnding = "悬念"
        )
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShots(
            listOf(
                makeShot("b1", project.id, episode.id, 1, durationSeconds = 5, providerId = "local_demo").toEntity(),
                makeShot("b2", project.id, episode.id, 2, durationSeconds = 5, providerId = "local_demo").toEntity(),
                makeShot("b3", project.id, episode.id, 3, durationSeconds = 5, providerId = "local_demo").toEntity(),
                makeShot("b4", project.id, episode.id, 4, durationSeconds = 5, providerId = "local_demo").toEntity()
            )
        )

        // 锁定 b2
        assertEquals(1, repo.batchSetShotsLocked(listOf("b2"), locked = true))
        assertEquals(0, repo.batchSetShotsLocked(listOf("b2"), locked = true))
        assertTrue(repo.isShotLocked("b2"))

        // 批量改引擎与时长：b2 应被自动跳过
        val providerUpdated = repo.batchUpdateShotsProvider(
            episodeId = episode.id,
            shotIds = listOf("b1", "b2", "b3"),
            providerId = "kling",
            modelName = "kling-v2"
        )
        assertEquals(2, providerUpdated)

        val durationUpdated = repo.batchUpdateShotsDuration(
            episodeId = episode.id,
            shotIds = listOf("b1", "b2", "b3"),
            durationSeconds = 8
        )
        assertEquals(2, durationUpdated)

        val shotsAfterUpdate = repo.observeEpisodeShots(episode.id).first().associateBy { it.id }
        assertEquals("kling", shotsAfterUpdate["b1"]?.providerId)
        assertEquals("kling-v2", shotsAfterUpdate["b1"]?.modelName)
        assertEquals(8, shotsAfterUpdate["b1"]?.durationSeconds)
        assertEquals("local_demo", shotsAfterUpdate["b2"]?.providerId)
        assertEquals(5, shotsAfterUpdate["b2"]?.durationSeconds)

        // 批量删除 b1, b2(已锁跳过), b3 -> 剩余 b2, b4 且重排为 1, 2
        val deletedCount = repo.batchDeleteShots(episode.id, listOf("b1", "b2", "b3"))
        assertEquals(2, deletedCount)

        val remaining = repo.observeEpisodeShots(episode.id).first().sortedBy { it.shotIndex }
        assertEquals(listOf("b2", "b4"), remaining.map { it.id })
        assertEquals(listOf(1, 2), remaining.map { it.shotIndex })
    }

    @Test
    fun `rollbackLipSyncToOriginal restores pre-lipsync video and clears lipSyncedVideoPath`() = runTest {
        val (repo, deviceRoot) = buildRepository("repo_lipsync_rb")
        val dao = db.dramaDao()
        val project = DramaProject(
            id = "proj_ls",
            title = "口型回滚测试",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "商战",
            visualStyle = "写实"
        )
        val episode = Episode(
            id = "ep_ls_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "谈判",
            hookEnding = "反转"
        )
        val shotsDir = File(deviceRoot, "shots").apply { mkdirs() }
        val originalVideo = File(shotsDir, "orig_ls1.mp4").apply { writeBytes(ByteArray(128) { 1 }) }
        val lipSyncedVideo = File(shotsDir, "synced_ls1.mp4").apply { writeBytes(ByteArray(128) { 2 }) }

        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(
            makeShot(
                id = "ls_1",
                projectId = project.id,
                episodeId = episode.id,
                index = 1,
                localVideoPath = lipSyncedVideo.absolutePath,
                lipSyncedVideoPath = lipSyncedVideo.absolutePath
            ).copy(remoteVideoUrl = "https://cdn.example.com/orig.mp4").toEntity()
        )
        dao.upsertShotTake(
            ShotTakeEntity(
                id = "take_pre_lipsync_001",
                shotId = "ls_1",
                projectId = project.id,
                providerId = "seedance",
                modelName = "v1",
                remoteVideoUrl = "https://cdn.example.com/orig.mp4",
                localVideoPath = originalVideo.absolutePath,
                isSelected = false,
                createdAt = 10_000L,
                note = "对口型前原视频备份"
            )
        )

        val rollbackResult = repo.rollbackLipSyncToOriginal("ls_1")
        assertTrue(rollbackResult.isSuccess)
        val restored = rollbackResult.getOrThrow()
        assertEquals(originalVideo.absolutePath, restored.localVideoPath)
        assertEquals("", restored.lipSyncedVideoPath)

        val persisted = repo.observeEpisodeShots(episode.id).first().first { it.id == "ls_1" }
        assertEquals(originalVideo.absolutePath, persisted.localVideoPath)
        assertEquals("", persisted.lipSyncedVideoPath)
    }

    @Test
    fun `inspect and cleanup orphaned storage removes unreferenced files while protecting active assets`() = runTest {
        val (repo, deviceRoot) = buildRepository("repo_orphan")
        val dao = db.dramaDao()
        val project = DramaProject(
            id = "proj_st",
            title = "存储巡检测试",
            genre = DramaGenre.AI_COMIC,
            logline = "测试",
            visualStyle = "国漫"
        )
        val episode = Episode(
            id = "ep_st_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集",
            synopsis = "开场",
            hookEnding = "悬念"
        )
        val shotsDir = File(deviceRoot, "shots").apply { mkdirs() }
        val exportsDir = File(deviceRoot, "exports").apply { mkdirs() }
        val theaterCacheDir = File(deviceRoot, "theater_cache").apply { mkdirs() }

        val activeShotFile = File(shotsDir, "active_shot.mp4").apply { writeBytes(ByteArray(100) { 7 }) }
        val orphanShotFile = File(shotsDir, "orphan_shot.mp4").apply { writeBytes(ByteArray(200) { 8 }) }
        val tempFile = File(exportsDir, ".export_partial.tmp").apply {
            writeBytes(ByteArray(50) { 9 })
            assertTrue(setLastModified(System.currentTimeMillis() - 3_600_000L))
        }
        val activeTemp = File(shotsDir, ".tmp_render.mp4").apply { writeText("writing") }
        val delivery = File(exportsDir, "long_film.mp4").apply { writeText("delivery") }
        val cacheFile = File(theaterCacheDir, "stale_preview.mp4").apply { writeBytes(ByteArray(300) { 6 }) }
        listOf(orphanShotFile, cacheFile, delivery).forEach {
            assertTrue(it.setLastModified(System.currentTimeMillis() - 3_600_000L))
        }
        val activeDownload = File(shotsDir, "shot_downloading.mp4").apply { writeText("pending") }
        val sidecarFile = File(deviceRoot, "project_lifecycle.json").apply { writeText("{}", Charsets.UTF_8) }

        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShot(
            makeShot(
                id = "st_1",
                projectId = project.id,
                episodeId = episode.id,
                index = 1,
                localVideoPath = activeShotFile.absolutePath
            ).toEntity()
        )

        val reportWithoutCache = repo.inspectOrphanedStorage(includeCacheDir = false)
        assertEquals(2, reportWithoutCache.orphanedFileCount)
        assertEquals(250L, reportWithoutCache.reclaimableBytes)
        assertEquals(0, reportWithoutCache.cacheFileCount)

        val reportWithCache = repo.inspectOrphanedStorage(includeCacheDir = true)
        assertEquals(3, reportWithCache.orphanedFileCount)
        assertEquals(550L, reportWithCache.reclaimableBytes)
        assertEquals(1, reportWithCache.cacheFileCount)
        assertEquals(300L, reportWithCache.cacheTotalBytes)

        val cleanup = repo.cleanupOrphanedStorage(includeCacheDir = true).getOrThrow()
        assertEquals(3, cleanup.deletedFileCount)
        assertEquals(550L, cleanup.freedBytes)
        assertTrue(cleanup.failedPaths.isEmpty())

        // 活跃媒体文件与 JSON 侧车必须完好无损
        assertTrue(activeShotFile.exists())
        assertTrue(sidecarFile.exists())
        assertFalse(orphanShotFile.exists())
        assertFalse(tempFile.exists())
        assertEquals("writing", activeTemp.readText())
        assertEquals("pending", activeDownload.readText())
        assertEquals("delivery", delivery.readText())
        assertFalse(cacheFile.exists())
    }
}
