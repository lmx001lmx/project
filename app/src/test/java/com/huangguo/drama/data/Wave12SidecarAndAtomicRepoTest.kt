package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.CharacterVariantType
import com.huangguo.drama.data.local.CharacterVisualVariant
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.GlobalActorAsset
import com.huangguo.drama.data.local.GlobalAssetLibraryStore
import com.huangguo.drama.data.local.ProjectArcStore
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.ShotSfxMixSpec
import com.huangguo.drama.data.local.ShotSfxMixStore
import com.huangguo.drama.data.local.StoryArcGroup
import com.huangguo.drama.data.local.toEntity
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
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.ParsedNovelChapter
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class Wave12SidecarAndAtomicRepoTest {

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
        testRootDir = File(context.cacheDir, "wave12_sidecar_atomic_${UUID.randomUUID().toString().take(8)}").apply {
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

    private data class RepoFixture(
        val repository: DramaRepository,
        val sidecarRootDir: File,
        val exportsDir: File,
        val shotsDir: File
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
        return RepoFixture(
            repository = repository,
            sidecarRootDir = root,
            exportsDir = exportsDir,
            shotsDir = shotsDir
        )
    }

    @Test
    fun `purgeProjectSidecars cleans all 8 project-scoped sidecars including 5 previously leaked stores`() = runTest {
        val baseDir = File(testRootDir, "registry_purge_all8").apply { mkdirs() }
        val targetProject = "proj_target_8"
        val keepProject = "proj_keep_8"
        val targetShotId = "shot_target_1"
        val keepShotId = "shot_keep_1"

        populateAll8ProjectSidecars(baseDir, targetProject, episodeId = "ep_t1", shotId = targetShotId)
        populateAll8ProjectSidecars(baseDir, keepProject, episodeId = "ep_k1", shotId = keepShotId)
        val globalFiles = populateGlobalSidecars(baseDir)

        val report = ProjectSidecarRegistry.purgeProjectSidecars(
            baseDir = baseDir,
            projectId = targetProject,
            shotIds = listOf(targetShotId)
        )

        assertFalse("Unexpected purge errors: ${report.errors}", report.hasErrors)
        assertEquals(5, report.deletedCount)
        assertEquals(3, report.prunedSharedRecordCount)

        // All 5 per-project / per-episode files for targetProject are deleted
        assertTrue(ProjectSidecarRegistry.listProjectSidecarFiles(baseDir, targetProject).isEmpty())
        assertFalse(CharacterVariantStore(baseDir).storeFileFor(targetProject).exists())
        assertFalse(ProjectArcStore(baseDir).getArcFile(targetProject).exists())
        assertFalse(ProjectModelRoutingStore(baseDir).routingFileFor(targetProject).exists())

        // All 3 shared multi-project stores have targetProject's records pruned, while keepProject remains
        val lifecycleStore = ProjectLifecycleStore.inDirectory(baseDir)
        assertNull(lifecycleStore.getRecord(targetProject))
        assertNotNull(lifecycleStore.getRecord(keepProject))

        val sfxStore = ShotSfxMixStore(baseDir)
        assertFalse(sfxStore.getAllSpecs().containsKey(targetShotId))
        assertTrue(sfxStore.getAllSpecs().containsKey(keepShotId))

        val reviewStore = ShotReviewNoteStore(File(baseDir, "shot_review_notes.json"))
        assertTrue(reviewStore.getNotesForProject(targetProject).isEmpty())
        assertEquals(1, reviewStore.getNotesForProject(keepProject).size)

        // keepProject's 5 per-project / per-episode files and all 3 global stores remain intact
        assertEquals(5, ProjectSidecarRegistry.listProjectSidecarFiles(baseDir, keepProject).size)
        globalFiles.forEach { file ->
            assertTrue("Global file should remain intact: ${file.path}", file.exists())
        }
    }

    @Test
    fun `deleteProject invokes ProjectSidecarRegistry and cleans all 8 project-scoped sidecars`() = runTest {
        val fx = buildFixture("delete_project_sidecars")
        val target = fx.repository.createProject(
            title = "待删除项目",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "测试清理",
            visualStyle = "电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val survivor = fx.repository.createProject(
            title = "保留项目",
            genre = DramaGenre.DOMINEERING_CEO,
            logline = "测试保留",
            visualStyle = "电影写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val targetEp = Episode(id = "ep_del_w12", projectId = target.id, episodeNumber = 1, title = "第1集", synopsis = "测试")
        val targetShot = StoryboardShot(
            id = "shot_del_w12",
            episodeId = targetEp.id,
            projectId = target.id,
            shotIndex = 1,
            visualPrompt = "夜景镜头",
            dialogue = "",
            status = ShotStatus.COMPLETED
        )
        db.dramaDao().upsertEpisode(targetEp.toEntity())
        db.dramaDao().upsertShot(targetShot.toEntity())

        val survivorEp = Episode(id = "ep_keep_w12", projectId = survivor.id, episodeNumber = 1, title = "第1集", synopsis = "测试")
        val survivorShot = StoryboardShot(
            id = "shot_keep_w12",
            episodeId = survivorEp.id,
            projectId = survivor.id,
            shotIndex = 1,
            visualPrompt = "晨景镜头",
            dialogue = "",
            status = ShotStatus.COMPLETED
        )
        db.dramaDao().upsertEpisode(survivorEp.toEntity())
        db.dramaDao().upsertShot(survivorShot.toEntity())

        populateAll8ProjectSidecars(fx.sidecarRootDir, target.id, targetEp.id, targetShot.id)
        populateAll8ProjectSidecars(fx.sidecarRootDir, survivor.id, survivorEp.id, survivorShot.id)

        fx.repository.deleteProject(target.id)

        // All 5 per-project / per-episode files deleted for target
        assertFalse(CharacterVariantStore(fx.sidecarRootDir).storeFileFor(target.id).exists())
        assertFalse(ProjectArcStore(fx.sidecarRootDir).getArcFile(target.id).exists())
        assertFalse(ProjectModelRoutingStore(fx.sidecarRootDir).routingFileFor(target.id).exists())
        assertTrue(ProjectSidecarRegistry.listProjectSidecarFiles(fx.sidecarRootDir, target.id).isEmpty())

        // All 3 shared stores pruned for target while keeping survivor
        val lifecycleStore = ProjectLifecycleStore.inDirectory(fx.sidecarRootDir)
        assertNull(lifecycleStore.getRecord(target.id))
        assertNotNull(lifecycleStore.getRecord(survivor.id))

        val sfxStore = ShotSfxMixStore(fx.sidecarRootDir)
        assertFalse(sfxStore.getAllSpecs().containsKey(targetShot.id))
        assertTrue(sfxStore.getAllSpecs().containsKey(survivorShot.id))

        assertTrue(fx.repository.getShotReviewNotesForProject(target.id).isEmpty())
        assertEquals(1, fx.repository.getShotReviewNotesForProject(survivor.id).size)

        // Survivor's 5 per-project / per-episode files remain intact
        assertEquals(5, ProjectSidecarRegistry.listProjectSidecarFiles(fx.sidecarRootDir, survivor.id).size)
    }

    @Test
    fun corruptSurvivorBlocksDeletesAndPostCommitFailureIsRetried() = runTest {
        val fx = buildFixture("deletion_recovery")
        val repo = fx.repository
        val dao = db.dramaDao()
        val project = repo.createProject("目标", DramaGenre.ANCIENT_MYSTERY, "故事", "写实", VideoProviderType.LOCAL_DEMO.id)
        val other = repo.createProject("保留", DramaGenre.ANCIENT_MYSTERY, "故事", "写实", VideoProviderType.LOCAL_DEMO.id)
        val episode = Episode("to_delete", project.id, 1, "删除", "故事")
        val survivor = Episode("kept", other.id, 1, "保留", "故事")
        dao.upsertEpisodes(listOf(episode.toEntity(), survivor.toEntity()))
        val media = File(fx.shotsDir, "clip.mp4").apply { writeText("media") }
        val shot = StoryboardShot("clip", episode.id, project.id, 1, visualPrompt = "清晨", dialogue = "早", localVideoPath = media.absolutePath)
        dao.upsertShot(shot.toEntity())
        repo.undoRedoManager.recordEdit(episode.id, "新增", emptyList(), listOf(shot))
        val bad = File(fx.sidecarRootDir, "episode_snapshots/snapshot_kept.json")
        bad.parentFile!!.mkdirs()
        bad.writeText("""[{"id":"bad","projectId":"${other.id}","episodeId":"kept","label":"bad","shotCount":1,"totalDurationSeconds":5,"shots":[]}]""")
        for (failure in listOf(runCatching { repo.deleteProject(project.id) }.exceptionOrNull(),
            runCatching { repo.deleteEpisode(episode.id) }.exceptionOrNull(),
            repo.batchDeleteEpisodes(project.id, listOf(episode.id)).exceptionOrNull(),
            runCatching { repo.deleteShot(shot.id) }.exceptionOrNull())) {
            assertTrue(failure?.message.orEmpty().contains("快照"))
        }
        assertNotNull(dao.getProject(project.id))
        assertEquals(episode.toEntity(), dao.getEpisode(episode.id))
        assertEquals(shot.toEntity(), dao.getShot(shot.id))
        assertTrue(repo.undoRedoManager.getState(episode.id).canUndo)
        assertTrue(media.isFile)
        assertFalse(repo.pendingDeletionCleanup.value)
        bad.delete()
        // A nonempty directory at a file path makes delete() fail even on a privileged test runner.
        media.delete()
        media.mkdir()
        val child = File(media, "block").apply { writeText("busy") }
        repo.deleteProject(project.id)
        assertNull(dao.getProject(project.id))
        assertFalse(repo.undoRedoManager.getState(episode.id).canUndo)
        assertTrue(repo.pendingDeletionCleanup.value)
        child.delete()
        val restarted = buildFixture("deletion_recovery").repository
        restarted.retryDeletionCleanup()
        assertFalse(media.exists())
        assertFalse(restarted.pendingDeletionCleanup.value)
        assertNotNull(dao.getProject(other.id))
    }

    @Test
    fun `atomicWriteText and atomicCopyFile replace cleanly on success and preserve target on failure`() {
        val fx = buildFixture("atomic_write")
        val targetFile = File(fx.sidecarRootDir, "config_atomic.json")
        targetFile.writeText("""{"version":1,"status":"original"}""", Charsets.UTF_8)

        // 1. atomicWriteText replaces cleanly and leaves no .tmp / .bak files
        fx.repository.atomicWriteText(targetFile, """{"version":2,"status":"updated"}""")
        assertEquals("""{"version":2,"status":"updated"}""", targetFile.readText(Charsets.UTF_8))
        val leftoverAfterWrite = fx.sidecarRootDir.listFiles().orEmpty()
            .filter { it.name.startsWith(".tmp_") || it.name.startsWith(".bak_") }
        assertTrue("Expected no leftover temp/backup files, found: $leftoverAfterWrite", leftoverAfterWrite.isEmpty())

        // 2. atomicCopyFile replaces cleanly on success
        val sourceFile = File(fx.sidecarRootDir, "source_payload.json").apply {
            writeText("""{"version":3,"status":"copied"}""", Charsets.UTF_8)
        }
        fx.repository.atomicCopyFile(sourceFile, targetFile)
        assertEquals("""{"version":3,"status":"copied"}""", targetFile.readText(Charsets.UTF_8))

        // 3. atomicCopyFile preserves existing target untouched when source does not exist
        val missingSource = File(fx.sidecarRootDir, "does_not_exist.json")
        try {
            fx.repository.atomicCopyFile(missingSource, targetFile)
            fail("Expected exception when copying from missing source")
        } catch (_: Exception) {
            // Expected
        }
        assertTrue("Existing target file must still exist after failed copy", targetFile.exists())
        assertEquals("""{"version":3,"status":"copied"}""", targetFile.readText(Charsets.UTF_8))

        // 4. replaceFileAtomically preserves existing target if temp file is missing
        val missingTmp = File(fx.sidecarRootDir, ".tmp_nonexistent_${System.nanoTime()}.json")
        try {
            fx.repository.replaceFileAtomically(missingTmp, targetFile)
            fail("Expected exception when moving nonexistent temp file")
        } catch (_: Exception) {
            // Expected
        }
        assertTrue("Existing target file must be preserved on failed move", targetFile.exists())
        assertEquals("""{"version":3,"status":"copied"}""", targetFile.readText(Charsets.UTF_8))
    }

    @Test
    fun `CancellationException propagates through runSuspendCatching and persistParsedNovelAsProject`() = runTest {
        val fx = buildFixture("cancellation_propagation")

        // 1. Direct runSuspendCatching rethrows CancellationException
        try {
            fx.repository.runSuspendCatching<String> {
                throw CancellationException("simulated cancel")
            }
            fail("runSuspendCatching must rethrow CancellationException")
        } catch (ce: CancellationException) {
            assertEquals("simulated cancel", ce.message)
        }

        // 2. persistParsedNovelAsProject propagates CancellationException instead of swallowing it
        val cancelledJob = Job().apply { cancel(CancellationException("cancelled before persist")) }
        val parsed = ParsedNovelBook(
            bookTitle = "取消传播测试",
            totalWordCount = 24,
            chapters = listOf(
                ParsedNovelChapter(
                    chapterNumber = 1,
                    title = "第一章",
                    content = "夜色如墨，主人公踏入古镇。",
                    wordCount = 24
                )
            )
        )
        try {
            withContext(cancelledJob) {
                fx.repository.persistParsedNovelAsProject(
                    parsed = parsed,
                    fallbackTitle = "测试",
                    genre = DramaGenre.ANCIENT_MYSTERY,
                    aspectRatio = "9:16",
                    narratorVoiceId = "zh_male_narrator_warm"
                )
            }
            fail("persistParsedNovelAsProject must propagate CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }

        // 3. getBackgroundWorkPolicy propagates CancellationException
        val cancelledPolicyJob = Job().apply { cancel(CancellationException("cancelled policy read")) }
        try {
            withContext(cancelledPolicyJob) {
                fx.repository.getBackgroundWorkPolicy()
            }
            fail("getBackgroundWorkPolicy must propagate CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }
    }

    @Test
    fun `concurrent multi-instance sidecar writes preserve all updates without tmp collisions`() {
        val baseDir = File(testRootDir, "concurrent_multi_instance").apply { mkdirs() }
        val threadCount = 8
        val itemsPerThread = 4
        val totalExpected = threadCount * itemsPerThread
        val executor = Executors.newFixedThreadPool(threadCount)

        try {
            // 1. CharacterVariantStore: separate instances writing same project file concurrently
            run {
                val startLatch = CountDownLatch(1)
                val doneLatch = CountDownLatch(threadCount)
                val errors = CopyOnWriteArrayList<Throwable>()
                val projectId = "proj_concurrent_variants"
                for (t in 0 until threadCount) {
                    executor.submit {
                        try {
                            startLatch.await()
                            for (i in 0 until itemsPerThread) {
                                CharacterVariantStore(baseDir).upsertVariant(
                                    CharacterVisualVariant(
                                        id = "var_${t}_${i}",
                                        projectId = projectId,
                                        characterId = "char_1",
                                        variantType = CharacterVariantType.COSTUME,
                                        label = "服装_${t}_${i}"
                                    )
                                )
                            }
                        } catch (e: Throwable) {
                            errors.add(e)
                        } finally {
                            doneLatch.countDown()
                        }
                    }
                }
                startLatch.countDown()
                assertTrue("CharacterVariantStore tasks timed out", doneLatch.await(30, TimeUnit.SECONDS))
                assertTrue("CharacterVariantStore concurrent errors: $errors", errors.isEmpty())
                val stored = CharacterVariantStore(baseDir).listVariants(projectId)
                assertEquals(totalExpected, stored.size)
                val leftoverTmp = CharacterVariantStore(baseDir).getStoreDir().listFiles().orEmpty()
                    .filter { it.name.endsWith(".tmp") }
                assertTrue("Leftover CharacterVariantStore .tmp files: $leftoverTmp", leftoverTmp.isEmpty())
            }

            // 2. GlobalAssetLibraryStore: separate instances writing library_index.json concurrently
            run {
                val startLatch = CountDownLatch(1)
                val doneLatch = CountDownLatch(threadCount)
                val errors = CopyOnWriteArrayList<Throwable>()
                for (t in 0 until threadCount) {
                    executor.submit {
                        try {
                            startLatch.await()
                            for (i in 0 until itemsPerThread) {
                                GlobalAssetLibraryStore(baseDir).saveActor(
                                    GlobalActorAsset(
                                        id = "actor_${t}_${i}",
                                        displayName = "演员_${t}_${i}",
                                        roleTag = "主角"
                                    )
                                )
                            }
                        } catch (e: Throwable) {
                            errors.add(e)
                        } finally {
                            doneLatch.countDown()
                        }
                    }
                }
                startLatch.countDown()
                assertTrue("GlobalAssetLibraryStore tasks timed out", doneLatch.await(30, TimeUnit.SECONDS))
                assertTrue("GlobalAssetLibraryStore concurrent errors: $errors", errors.isEmpty())
                val stored = GlobalAssetLibraryStore(baseDir).listActors()
                assertEquals(totalExpected, stored.size)
                val leftoverTmp = GlobalAssetLibraryStore(baseDir).getLibraryDir().listFiles().orEmpty()
                    .filter { it.name.endsWith(".tmp") }
                assertTrue("Leftover GlobalAssetLibraryStore .tmp files: $leftoverTmp", leftoverTmp.isEmpty())
            }

            // 3. ProjectLifecycleStore & ShotSfxMixStore: separate instances writing shared files concurrently
            run {
                val startLatch = CountDownLatch(1)
                val doneLatch = CountDownLatch(threadCount)
                val errors = CopyOnWriteArrayList<Throwable>()
                for (t in 0 until threadCount) {
                    executor.submit {
                        try {
                            startLatch.await()
                            for (i in 0 until itemsPerThread) {
                                ProjectLifecycleStore.inDirectory(baseDir).setPinned("proj_${t}_${i}", pinned = true)
                                ShotSfxMixStore(baseDir).setSpec(
                                    "shot_${t}_${i}",
                                    ShotSfxMixSpec(sfxOffsetMs = (t * 10 + i).toLong(), sfxGain = 1.0f)
                                )
                            }
                        } catch (e: Throwable) {
                            errors.add(e)
                        } finally {
                            doneLatch.countDown()
                        }
                    }
                }
                startLatch.countDown()
                assertTrue("Shared store tasks timed out", doneLatch.await(30, TimeUnit.SECONDS))
                assertTrue("Shared store concurrent errors: $errors", errors.isEmpty())
                assertEquals(totalExpected, ProjectLifecycleStore.inDirectory(baseDir).loadAll().size)
                assertEquals(totalExpected, ShotSfxMixStore(baseDir).getAllSpecs().size)
                val leftoverTmp = baseDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
                assertTrue("Leftover shared store .tmp files: $leftoverTmp", leftoverTmp.isEmpty())
            }

            // 4. EpisodeSnapshotStore: separate instances saving snapshots for same episode concurrently
            runBlocking {
                val snapshotsDir = File(baseDir, "episode_snapshots").apply { mkdirs() }
                val episodeId = "ep_concurrent_snap"
                val jobs = (0 until threadCount).map { t ->
                    async(Dispatchers.IO) {
                        for (i in 0 until itemsPerThread) {
                            EpisodeSnapshotStore(snapshotsDir, maxSnapshotsPerEpisode = totalExpected + 5)
                                .saveSnapshot(
                                    projectId = "proj_snap",
                                    episodeId = episodeId,
                                    label = "snap_${t}_${i}",
                                    shots = emptyList()
                                )
                        }
                    }
                }
                jobs.awaitAll()
                val stored = EpisodeSnapshotStore(snapshotsDir, maxSnapshotsPerEpisode = totalExpected + 5)
                    .listSnapshots(episodeId)
                assertEquals(totalExpected, stored.size)
                val leftoverTmp = snapshotsDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
                assertTrue("Leftover EpisodeSnapshotStore .tmp files: $leftoverTmp", leftoverTmp.isEmpty())
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `GlobalAssetLibraryStore copies corrupt library index before fallback`() {
        val baseDir = File(testRootDir, "corrupt_global_lib").apply { mkdirs() }
        val store = GlobalAssetLibraryStore(baseDir)
        val indexFile = store.getIndexFile()
        indexFile.parentFile?.mkdirs()
        val corruptContent = "{not-valid-json!!!"
        indexFile.writeText(corruptContent, Charsets.UTF_8)

        assertTrue(store.listActors().isEmpty())

        val corruptBackups = store.getLibraryDir().listFiles().orEmpty()
            .filter { it.name.startsWith("library_index.json.corrupt.") }
        assertTrue("Expected corrupt backup file in ${store.getLibraryDir()}", corruptBackups.isNotEmpty())
        assertEquals(corruptContent, corruptBackups.first().readText(Charsets.UTF_8))

        store.saveActor(GlobalActorAsset(id = "actor_recovered", displayName = "恢复演员"))
        assertEquals(1, store.listActors().size)
        assertTrue("Corrupt backup must still exist after subsequent write", corruptBackups.first().exists())
    }

    @Test
    fun `concurrent purgeProjectSidecars and sibling writes do not lose sibling updates`() {
        val baseDir = File(testRootDir, "concurrent_purge_shared").apply { mkdirs() }
        val purgeCount = 6
        val keepCount = 12
        for (i in 0 until purgeCount) {
            ProjectLifecycleStore.inDirectory(baseDir).setPinned("proj_purge_$i", pinned = true)
            ShotSfxMixStore(baseDir).setSpec("shot_purge_$i", ShotSfxMixSpec(sfxOffsetMs = 100L, sfxGain = 0.9f))
        }

        val executor = Executors.newFixedThreadPool(8)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(purgeCount + keepCount)
        val errors = CopyOnWriteArrayList<Throwable>()

        try {
            for (i in 0 until purgeCount) {
                executor.submit {
                    try {
                        startLatch.await()
                        val report = ProjectSidecarRegistry.purgeProjectSidecars(
                            baseDir = baseDir,
                            projectId = "proj_purge_$i",
                            shotIds = listOf("shot_purge_$i")
                        )
                        if (report.hasErrors) {
                            errors.add(AssertionError("Purge errors: ${report.errors}"))
                        }
                    } catch (e: Throwable) {
                        errors.add(e)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            for (j in 0 until keepCount) {
                executor.submit {
                    try {
                        startLatch.await()
                        ProjectLifecycleStore.inDirectory(baseDir).setPinned("proj_keep_$j", pinned = true)
                        ShotSfxMixStore(baseDir).setSpec(
                            "shot_keep_$j",
                            ShotSfxMixSpec(sfxOffsetMs = (j * 20).toLong(), sfxGain = 1.1f)
                        )
                    } catch (e: Throwable) {
                        errors.add(e)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            startLatch.countDown()
            assertTrue("Concurrent purge/write tasks timed out", doneLatch.await(30, TimeUnit.SECONDS))
            assertTrue("Concurrent purge/write errors: $errors", errors.isEmpty())

            val lifecycleAll = ProjectLifecycleStore.inDirectory(baseDir).loadAll()
            val sfxAll = ShotSfxMixStore(baseDir).getAllSpecs()
            for (i in 0 until purgeCount) {
                assertFalse("Purged project should be removed: proj_purge_$i", lifecycleAll.containsKey("proj_purge_$i"))
                assertFalse("Purged shot should be removed: shot_purge_$i", sfxAll.containsKey("shot_purge_$i"))
            }
            for (j in 0 until keepCount) {
                assertTrue("Sibling project update lost: proj_keep_$j", lifecycleAll.containsKey("proj_keep_$j"))
                assertTrue("Sibling shot update lost: shot_keep_$j", sfxAll.containsKey("shot_keep_$j"))
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private suspend fun populateAll8ProjectSidecars(
        baseDir: File,
        projectId: String,
        episodeId: String,
        shotId: String
    ) {
        // 1. CharacterVariantStore (previously leaked)
        CharacterVariantStore(baseDir).upsertVariant(
            CharacterVisualVariant(
                id = "var_$projectId",
                projectId = projectId,
                characterId = "char_1",
                variantType = CharacterVariantType.COSTUME,
                label = "雨夜斗篷"
            )
        )

        // 2. ContinuityStateStore
        val continuityFile = ProjectSidecarRegistry.resolveProjectSidecarFile(
            baseDir,
            ProjectSidecarRegistry.ID_CONTINUITY_STATE,
            projectId
        )!!
        continuityFile.parentFile?.mkdirs()
        continuityFile.writeText(
            """{"version":1,"projectId":"$projectId","entries":[{"id":"c1","projectId":"$projectId","category":"COSTUME","subjectName":"主角","description":"黑衣","startEpisodeIndex":1,"isActive":true}]}"""
        )

        // 3. EpisodeSnapshotStore
        val snapshotsDir = File(baseDir, "episode_snapshots").apply { mkdirs() }
        val snapshotFile = File(snapshotsDir, "snapshot_${EpisodeSnapshotStore.toSafeEpisodeId(episodeId)}.json")
        snapshotFile.writeText(
            """[{"id":"snap_$episodeId","projectId":"$projectId","episodeId":"$episodeId","label":"v1","shotCount":1,"totalDurationSeconds":5,"createdAt":1000,"shots":[{"id":"$shotId","episodeId":"$episodeId","projectId":"$projectId","shotIndex":1}]}]"""
        )

        // 4. ProjectArcStore (previously leaked)
        ProjectArcStore(baseDir).upsertArc(
            projectId,
            StoryArcGroup(
                id = "arc_$projectId",
                title = "第一卷",
                episodeIds = listOf(episodeId)
            )
        )

        // 5. ProjectModelRoutingStore (previously leaked)
        ProjectModelRoutingStore(baseDir).saveRouting(
            ProjectModelRoutingConfig(
                projectId = projectId,
                videoProviderId = "kling",
                videoModelName = "kling-v2"
            )
        )

        // 6. ProjectLifecycleStore (shared multi-project file, previously leaked)
        ProjectLifecycleStore.inDirectory(baseDir).setPinned(projectId, pinned = true)

        // 7. ShotReviewNoteStore (shared multi-project file)
        ShotReviewNoteStore(File(baseDir, "shot_review_notes.json")).addNote(
            projectId = projectId,
            episodeId = episodeId,
            shotId = shotId,
            tag = ReviewIssueTag.ARTIFACT,
            comment = "需要返修"
        )

        // 8. ShotSfxMixStore (shared multi-project file, previously leaked)
        ShotSfxMixStore(baseDir).setSpec(
            shotId,
            ShotSfxMixSpec(sfxOffsetMs = 250L, sfxGain = 1.1f)
        )
    }

    private fun populateGlobalSidecars(baseDir: File): List<File> {
        val presetsFile = File(baseDir, PromptPresetStore.PRESETS_FILE_NAME).apply {
            writeText("""[]""")
        }
        val globalLibIndex = File(File(baseDir, GlobalAssetLibraryStore.DEFAULT_SUBDIR), "library_index.json").apply {
            parentFile?.mkdirs()
            writeText("""{"version":1,"actors":[],"scenes":[]}""")
        }
        val secureConfigPb = File(File(baseDir, "datastore"), "huangguo_model_configs.preferences_pb").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        return listOf(presetsFile, globalLibIndex, secureConfigPb)
    }
}
