package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPage
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.CircuitState
import com.huangguo.drama.data.remote.CloudTtsService
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapter
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
class Wave2DirectorToolsIntegrationTest {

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
        testRootDir = File(context.cacheDir, "wave2_director_tools_${UUID.randomUUID().toString().take(8)}").apply {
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

    private fun buildRepository(subDirName: String = "device_a"): DramaRepository {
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

    private suspend fun seedProjectFixture(
        projectId: String = "proj_w2_${UUID.randomUUID().toString().take(6)}"
    ): SeedFixture {
        val dao = db.dramaDao()
        val project = DramaProject(
            id = projectId,
            title = "长夜行歌",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "Wave-2 导演工具集成测试项目",
            visualStyle = "电影级真人写实，冷青暖金布光",
            storyBibleNotes = "盛唐长安夜色，青石长街与油纸灯笼"
        )
        val char1 = CharacterAsset(
            id = "char_shenyan",
            projectId = projectId,
            name = "沈砚",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，束发玉冠",
            wardrobePrompt = "玄色织金暗纹长袍",
            outfitState = "雨夜湿衣"
        )
        val char2 = CharacterAsset(
            id = "char_linshu",
            projectId = projectId,
            name = "林殊",
            roleTag = "女主",
            appearancePrompt = "清冷眸光，青丝挽髻",
            wardrobePrompt = "素白刺绣披风"
        )
        val ep1 = Episode(
            id = "ep_1_$projectId",
            projectId = projectId,
            episodeNumber = 1,
            title = "雨夜长安",
            synopsis = "沈砚在青石长街查案"
        )
        val ep2 = Episode(
            id = "ep_2_$projectId",
            projectId = projectId,
            episodeNumber = 2,
            title = "古刹密会",
            synopsis = "沈砚与林殊在破庙交锋"
        )
        val shot1 = StoryboardShot(
            id = "shot_1_$projectId",
            episodeId = ep1.id,
            projectId = projectId,
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf(char1.id),
            visualPrompt = "沈砚持灯走在青石长街，雨水打湿玄色长袍",
            dialogue = "沈砚低声说：今夜风急，务必小心。",
            narration = "长安雨夜，沈砚独自前行。",
            durationSeconds = 5,
            status = ShotStatus.DRAFT
        )
        val shot2 = StoryboardShot(
            id = "shot_2_$projectId",
            episodeId = ep1.id,
            projectId = projectId,
            shotIndex = 2,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.FIXED,
            characterIds = listOf(char1.id, char2.id),
            visualPrompt = "沈砚回头看向暗巷深处的林殊",
            dialogue = "沈砚问道：你为何跟踪我？",
            narration = "暗巷中寒光一闪。",
            durationSeconds = 4,
            status = ShotStatus.DRAFT
        )
        val shot3 = StoryboardShot(
            id = "shot_3_$projectId",
            episodeId = ep2.id,
            projectId = projectId,
            shotIndex = 1,
            scale = ShotScale.WS,
            cameraMovement = CameraMovement.FOLLOW,
            characterIds = listOf(char1.id),
            visualPrompt = "沈砚推开破庙木门，尘埃在月光中浮沉",
            dialogue = "沈砚冷笑：出来吧。",
            narration = "沈砚早已察觉埋伏。",
            durationSeconds = 6,
            status = ShotStatus.DRAFT
        )

        dao.upsertProject(project.toEntity())
        dao.upsertCharacters(listOf(char1.toEntity(), char2.toEntity()))
        dao.upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))
        dao.upsertShots(listOf(shot1.toEntity(), shot2.toEntity(), shot3.toEntity()))

        return SeedFixture(project, char1, char2, ep1, ep2, shot1, shot2, shot3)
    }

    private data class SeedFixture(
        val project: DramaProject,
        val char1: CharacterAsset,
        val char2: CharacterAsset,
        val ep1: Episode,
        val ep2: Episode,
        val shot1: StoryboardShot,
        val shot2: StoryboardShot,
        val shot3: StoryboardShot
    )

    @Test
    fun `portable zip restores editable comic and earlier images independently from deleted source`() = runTest {
        val repo = buildRepository("comic_src")
        val pid = seedProjectFixture().project.id
        val store = ComicBookStore(repo.primarySidecarStoreDir())
        val old = store.panelImageFile(pid, "book", "p", 1)
        val current = store.panelImageFile(pid, "book", "p", 2)
        val first = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAD0lEQVR4nGPQwgEYhpYEAE98H4GdMRWAAAAAAElFTkSuQmCC")
        old.writeBytes(first)
        current.writeBytes(java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAD0lEQVR4nGOIxAEYhpYEABVOQsG1ZU+AAAAAAElFTkSuQmCC"))
        val published = current.copyTo(File(store.exportsDir(pid, "book"), "page.png"))
        val panel = ComicPanel("p", 0, visualPrompt = "灯下", revision = 2,
            imagePath = current.absolutePath, historyImagePaths = listOf(old.absolutePath), status = ComicPanelStatus.READY,
            bubbles = listOf(ComicSpeechBubble("bubble", speaker = "沈砚", text = "等我。")))
        store.saveChapter(ComicChapter("book", pid, 1, "长安", panels = listOf(panel), pages = listOf(
            ComicPage(0, panelIds = listOf("p"))), exportedStripPaths = listOf(published.absolutePath),
            exportedVersion = 3, contentVersion = 3, bookmarkedPageIndices = listOf(0)))
        val zip = repo.exportPortableProjectArchive(pid, File(testRootDir, "comic.zip")).getOrThrow()
        java.util.zip.ZipFile(zip).use { archive ->
            val text = archive.getInputStream(archive.getEntry("sidecar/comic_chapters.json")).bufferedReader().use { it.readText() }
            assertFalse(text.contains(repo.primarySidecarStoreDir().absolutePath))
        }
        val originalZip = zip.readBytes()
        assertTrue(old.delete())
        assertTrue(repo.exportPortableProjectArchive(pid, zip).isFailure)
        assertArrayEquals(originalZip, zip.readBytes())
        repo.deleteProject(pid)
        assertFalse(current.exists())
        assertFalse(published.exists())

        val target = buildRepository("comic_dst")
        val newId = target.importPortableProjectArchive(zip).getOrThrow().id
        val targetStore = ComicBookStore(target.primarySidecarStoreDir())
        val chapter = checkNotNull(targetStore.loadChapter(newId, "book"))
        val restored = chapter.panels.single()
        assertNotEquals(pid, newId)
        assertEquals(panel.bubbles, restored.bubbles)
        assertEquals(listOf("p"), chapter.pages.single().panelIds)
        assertEquals(listOf(0), chapter.bookmarkedPageIndices)
        assertTrue(File(chapter.exportPaths().single()).isFile)
        assertEquals(targetStore.chapterMediaDir(newId, "book"), File(restored.imagePath).parentFile)
        val earlier = restored.historyImagePaths.single()
        assertArrayEquals(first, File(earlier).readBytes())
        val reverted = checkNotNull(targetStore.revertPanelRevision(newId, "book", "p", earlier))
        assertEquals(earlier, reverted.panels.single().imagePath)
        assertTrue(reverted.exportPaths().isEmpty())
        target.deleteProject(newId)
        assertFalse(File(earlier).exists())
    }

    @Test
    fun `corrupt survivor delays physical cleanup while valid comics and shared files survive`() = runTest {
        val repo = buildRepository("comic_cleanup")
        val deleted = seedProjectFixture().project.id
        val survivor = repo.createProject("留存", DramaGenre.ANCIENT_MYSTERY, "故事", "写实", VideoProviderType.LOCAL_DEMO.id).id
        val root = repo.primarySidecarStoreDir()
        val store = ComicBookStore(root)
        val shared = store.panelImageFile(deleted, "book", "p").apply { writeText("shared") }
        val orphan = store.panelImageFile(deleted, "book", "unused").apply { writeText("unused") }
        val chapter = ComicChapter("book", deleted, 1, "原稿", panels = listOf(
            ComicPanel("p", 0, visualPrompt = "夜", imagePath = shared.absolutePath)))
        store.saveChapter(chapter)
        store.saveChapter(chapter.copy(projectId = survivor))
        store.saveChapter(ComicChapter("bad", survivor, 2, "损坏话"))
        val broken = File(root, "agent_comics/$survivor/bad/chapter.json")
        val original = broken.readText()
        broken.writeText("{")
        val batches = File(root, "comic_batches").apply { mkdirs() }
        val key = UUID.randomUUID()
        val legacy = File(batches, "${deleted}_$key.json").apply { writeText("{}") }
        val resumed = File(batches, "${deleted}_${key}_${UUID.randomUUID()}.json").apply { writeText("{}") }
        val unrelated = File(batches, "${deleted}_other_$key.json").apply { writeText("{}") }
        assertEquals(listOf("book"), store.listChapters(survivor).map { it.id })
        assertTrue(repo.exportPortableProjectArchive(survivor, File(testRootDir, "bad.zip")).isFailure)
        repo.deleteProject(deleted)
        assertNull(db.dramaDao().getProject(deleted))
        assertTrue(repo.pendingDeletionCleanup.value)
        assertNull(store.loadChapter(deleted, "book"))
        assertFalse(legacy.exists() || resumed.exists())
        assertTrue(unrelated.exists() && shared.exists() && orphan.exists())
        broken.writeText(original)
        repo.retryDeletionCleanup()
        assertFalse(repo.pendingDeletionCleanup.value)
        assertTrue(shared.isFile)
        assertFalse(orphan.exists())
        assertEquals(2, store.listChapters(survivor).size)
    }

    @Test
    fun `review notes CRUD unresolved filter HTML export and v2 archive round-trip`() = runTest {
        val repo = buildRepository("review_src")
        val f = seedProjectFixture("proj_review")

        // 1. Add notes
        val note1 = repo.addShotReviewNote(
            projectId = f.project.id,
            episodeId = f.ep1.id,
            shotId = f.shot1.id,
            tag = ReviewIssueTag.ARTIFACT,
            comment = "左手手指轻微畸变，需重抽"
        )
        val note2 = repo.addShotReviewNote(
            projectId = f.project.id,
            episodeId = f.ep1.id,
            shotId = f.shot2.id,
            tag = ReviewIssueTag.LIP_SYNC,
            comment = "对白尾音口型略滞后"
        )

        assertEquals(2, repo.getShotReviewNotesForEpisode(f.ep1.id).size)
        assertEquals(2, repo.getShotReviewNotesForProject(f.project.id).size)
        assertEquals(setOf(f.shot1.id, f.shot2.id), repo.getUnresolvedReviewShotIds(f.ep1.id))

        // 2. Toggle resolved
        val toggled = repo.toggleShotReviewNoteResolved(note1.id, true)
        assertNotNull(toggled)
        assertTrue(toggled!!.resolved)
        assertEquals(setOf(f.shot2.id), repo.getUnresolvedReviewShotIds(f.ep1.id))

        // 3. HTML storyboard export contains review note tags and comments
        val htmlFile = repo.exportStoryboardHtml(f.ep1.id).getOrThrow()
        val htmlContent = htmlFile.readText(Charsets.UTF_8)
        assertTrue(htmlContent.contains("导演审片批注"))
        assertTrue(htmlContent.contains("穿帮"))
        assertTrue(htmlContent.contains("左手手指轻微畸变"))
        assertTrue(htmlContent.contains("口型"))

        // 4. Portable archive v2 export & import round-trip preserves review notes with remapped IDs
        val zipFile = File(testRootDir, "review_roundtrip.zip")
        repo.exportPortableProjectArchive(f.project.id, zipFile).getOrThrow()
        assertTrue(zipFile.exists() && zipFile.length() > 0L)

        val repo2 = buildRepository("review_dst")
        val importedProject = repo2.importPortableProjectArchive(zipFile).getOrThrow()
        assertNotEquals(f.project.id, importedProject.id)

        val importedNotes = repo2.getShotReviewNotesForProject(importedProject.id)
        assertEquals(2, importedNotes.size)
        assertTrue(importedNotes.any { it.comment.contains("左手手指轻微畸变") && it.resolved })
        assertTrue(importedNotes.any { it.comment.contains("对白尾音口型略滞后") && !it.resolved })

        // 5. Delete note
        assertTrue(repo.deleteShotReviewNote(note2.id))
        assertEquals(1, repo.getShotReviewNotesForEpisode(f.ep1.id).size)
        assertTrue(repo.getUnresolvedReviewShotIds(f.ep1.id).isEmpty())
    }

    @Test
    fun `character turnaround offline generation prompt anchoring and v2 archive migration`() = runTest {
        val repo = buildRepository("turnaround_src")
        val f = seedProjectFixture("proj_turnaround")

        // Ensure local offline keyframe mode
        val configStore = SecureConfigStore(context)
        configStore.saveImageConfig(ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME))

        // Initially no turnaround
        assertNull(repo.getCharacterTurnaroundFile(f.char1.id))
        assertTrue(repo.getTurnaroundCharacterIds(f.project.id).isEmpty())

        // Generate turnaround sheet offline
        val sheetFile = repo.generateCharacterTurnaroundSheet(f.project.id, f.char1.id).getOrThrow()
        assertTrue(sheetFile.exists() && sheetFile.length() > 0L)
        assertEquals(sheetFile.canonicalPath, repo.getCharacterTurnaroundFile(f.char1.id)?.canonicalPath)
        assertEquals(setOf(f.char1.id), repo.getTurnaroundCharacterIds(f.project.id))

        // Prompt preview automatically includes multi-angle turnaround anchor
        val preview = repo.previewCompiledShotPrompt(f.project.id, f.shot1.id).getOrThrow()
        assertTrue(
            "Expected turnaround consistency anchor in compiled prompt: ${preview.positivePrompt}",
            preview.positivePrompt.contains("多角度三视图一致性锚定")
        )

        // Portable archive v2 migration preserves turnaround PNG bytes under remapped character ID
        val expectedBytes = sheetFile.readBytes()
        val zipFile = File(testRootDir, "turnaround_roundtrip.zip")
        repo.exportPortableProjectArchive(f.project.id, zipFile).getOrThrow()

        val repo2 = buildRepository("turnaround_dst")
        val importedProject = repo2.importPortableProjectArchive(zipFile).getOrThrow()
        val importedChars = db.dramaDao().getCharacters(importedProject.id).map { it.toDomain() }
        val importedShenYan = importedChars.first { it.name == "沈砚" }

        val migratedIds = repo2.getTurnaroundCharacterIds(importedProject.id)
        assertEquals(setOf(importedShenYan.id), migratedIds)
        val migratedFile = repo2.getCharacterTurnaroundFile(importedShenYan.id)
        assertNotNull(migratedFile)
        assertArrayEquals(expectedBytes, migratedFile!!.readBytes())
    }

    @Test
    fun `episode snapshot save modify and restore creates auto backup before rollback`() = runTest {
        val repo = buildRepository("snapshot_dev")
        val f = seedProjectFixture("proj_snapshot")

        // 1. Save initial snapshot
        val snapV1 = repo.saveEpisodeSnapshot(f.project.id, f.ep1.id, "初版定稿").getOrThrow()
        assertEquals(2, snapV1.shotCount)
        assertEquals(1, repo.listEpisodeSnapshots(f.ep1.id).size)

        // 2. Modify episode shots in Room
        val mutatedShot = f.shot1.copy(
            visualPrompt = "完全改写后的新版镜头描述",
            dialogue = "新版台词"
        )
        db.dramaDao().upsertShot(mutatedShot.toEntity())
        assertEquals("完全改写后的新版镜头描述", db.dramaDao().getShot(f.shot1.id)?.visualPrompt)

        // 3. Restore v1 snapshot
        val restored = repo.restoreEpisodeSnapshot(f.ep1.id, snapV1.id).getOrThrow()
        assertEquals(2, restored.size)
        assertEquals(f.shot1.visualPrompt, db.dramaDao().getShot(f.shot1.id)?.visualPrompt)
        assertEquals(f.shot1.dialogue, db.dramaDao().getShot(f.shot1.id)?.dialogue)

        // 4. Verify auto-backup snapshot was created before rollback
        val snapshots = repo.listEpisodeSnapshots(f.ep1.id)
        assertEquals(2, snapshots.size)
        assertTrue(snapshots.any { it.label == "回滚前自动备份" })

        // 5. Delete snapshot
        assertTrue(repo.deleteEpisodeSnapshot(f.ep1.id, snapV1.id))
        assertEquals(1, repo.listEpisodeSnapshots(f.ep1.id).size)
    }

    @Test
    fun corruptHistoryInOneChapterStopsTheWholeReplacement() = runTest {
        val repo = buildRepository("replace_broken")
        val f = seedProjectFixture("proj_broken")
        val history = File(repo.sidecarRootDir, "episode_snapshots/snapshot_${f.ep2.id}.json")
        history.parentFile!!.mkdirs()
        history.writeText("{")
        val before = db.dramaDao().getProjectShots(f.project.id)
        assertTrue(repo.applyBatchReplaceShots(f.project.id, null, "沈砚", "顾淮安").isFailure)
        assertEquals(before, db.dramaDao().getProjectShots(f.project.id))
        assertEquals("{", history.readText())
        assertTrue(repo.applyBatchReplaceShots("other", f.ep1.id, "沈砚", "顾淮安").isFailure)
    }

    @Test
    fun `cross-episode batch find and replace skips locked shots and saves pre-replace snapshots`() = runTest {
        val repo = buildRepository("batch_replace_dev")
        val f = seedProjectFixture("proj_replace")

        // Lock shot2 so it must NOT be modified
        assertTrue(repo.toggleShotLocked(f.shot2.id))

        // Empty findText guard
        val emptyPreview = repo.previewBatchReplaceShots(f.project.id, null, "", "X")
        assertEquals(0, emptyPreview.matchedShotCount)
        assertTrue(repo.applyBatchReplaceShots(f.project.id, null, "", "X").isFailure)

        // Preview across entire project (ep1 + ep2): shot1 (3 hits), shot2 (locked, skipped), shot3 (3 hits)
        val preview = repo.previewBatchReplaceShots(
            projectId = f.project.id,
            episodeId = null,
            findText = "沈砚",
            replaceText = "顾淮安",
            scope = BatchReplaceFieldScope.ALL
        )
        assertEquals(2, preview.matchedShotCount)
        assertEquals(1, preview.skippedLockedShotCount)
        assertEquals(6, preview.totalOccurrences)
        assertTrue(preview.samplePreviews.isNotEmpty())

        // Apply replacement
        val applied = repo.applyBatchReplaceShots(
            projectId = f.project.id,
            episodeId = null,
            findText = "沈砚",
            replaceText = "顾淮安",
            scope = BatchReplaceFieldScope.ALL
        ).getOrThrow()
        assertEquals(2, applied.matchedShotCount)
        assertEquals(1, applied.skippedLockedShotCount)
        assertEquals(6, applied.totalOccurrences)

        // Unlocked shots updated across both episodes
        val afterShot1 = db.dramaDao().getShot(f.shot1.id)!!.toDomain()
        val afterShot2 = db.dramaDao().getShot(f.shot2.id)!!.toDomain()
        val afterShot3 = db.dramaDao().getShot(f.shot3.id)!!.toDomain()

        assertTrue(afterShot1.visualPrompt.contains("顾淮安"))
        assertTrue(afterShot1.dialogue.contains("顾淮安"))
        assertTrue(afterShot1.narration.contains("顾淮安"))
        assertFalse(afterShot1.visualPrompt.contains("沈砚"))

        assertTrue(afterShot3.visualPrompt.contains("顾淮安"))
        assertTrue(afterShot3.dialogue.contains("顾淮安"))
        assertTrue(afterShot3.narration.contains("顾淮安"))

        // Locked shot2 remains untouched
        assertEquals(f.shot2.visualPrompt, afterShot2.visualPrompt)
        assertEquals(f.shot2.dialogue, afterShot2.dialogue)

        // Automatic pre-replace snapshots saved for both affected episodes
        val ep1Snaps = repo.listEpisodeSnapshots(f.ep1.id)
        val ep2Snaps = repo.listEpisodeSnapshots(f.ep2.id)
        assertTrue(ep1Snaps.any { it.label.contains("批量替换前自动备份") && it.label.contains("沈砚") })
        assertTrue(ep2Snaps.any { it.label.contains("批量替换前自动备份") && it.label.contains("沈砚") })
    }

    @Test
    fun `project style controls persist moodboard and global seed and inject into prompt`() = runTest {
        val repo = buildRepository("style_controls_dev")
        val f = seedProjectFixture("proj_style")

        // Defaults
        val initial = repo.getProjectStyleControls(f.project.id)
        assertEquals("", initial.moodboardLocalPath)
        assertEquals("", initial.moodboardUrl)
        assertNull(initial.globalSeed)

        // Update & reload
        val saved = repo.updateProjectStyleControls(
            projectId = f.project.id,
            moodboardLocalPath = "/tmp/moodboard_tang.png",
            moodboardUrl = "https://cdn.example.com/moodboard_tang.png",
            globalSeed = 20261210L
        )
        assertEquals("/tmp/moodboard_tang.png", saved.moodboardLocalPath)
        assertEquals("https://cdn.example.com/moodboard_tang.png", saved.moodboardUrl)
        assertEquals(20261210L, saved.globalSeed)

        val reloaded = repo.getProjectStyleControls(f.project.id)
        assertEquals(saved, reloaded)

        // Verify prompt pass-through
        val compiled = repo.previewCompiledShotPrompt(f.project.id, f.shot1.id).getOrThrow()
        assertTrue(compiled.positivePrompt.contains("[Style Anchor Seed: 20261210]"))
        assertTrue(compiled.positivePrompt.contains("全书风格情绪板视觉锁定"))
    }

    @Test
    fun `video provider circuit breaker health status query and reset`() {
        val repo = buildRepository("circuit_dev")

        // Initial statuses exclude LOCAL_DEMO and are all CLOSED
        val initialStatuses = repo.getVideoProviderHealthStatuses()
        assertTrue(initialStatuses.isNotEmpty())
        assertTrue(initialStatuses.none { it.providerId == VideoProviderType.LOCAL_DEMO.id })
        assertTrue(initialStatuses.all { it.state == CircuitState.CLOSED })

        // Trip SEEDANCE and KLING circuits
        val seedanceId = VideoProviderType.SEEDANCE.id
        val klingId = VideoProviderType.KLING.id
        repeat(ProviderCircuitBreaker.DEFAULT_FAILURE_THRESHOLD) {
            ProviderCircuitBreaker.shared.recordFatalFailure(seedanceId, "HTTP 429 rate limit")
            ProviderCircuitBreaker.shared.recordFatalFailure(klingId, "HTTP 503 unavailable")
        }

        val trippedStatuses = repo.getVideoProviderHealthStatuses().associateBy { it.providerId }
        assertEquals(CircuitState.OPEN, trippedStatuses.getValue(seedanceId).state)
        assertEquals(CircuitState.OPEN, trippedStatuses.getValue(klingId).state)

        // Reset single provider
        repo.resetVideoProviderCircuit(seedanceId)
        val afterSingleReset = repo.getVideoProviderHealthStatuses().associateBy { it.providerId }
        assertEquals(CircuitState.CLOSED, afterSingleReset.getValue(seedanceId).state)
        assertEquals(CircuitState.OPEN, afterSingleReset.getValue(klingId).state)

        // Reset all providers
        repo.resetVideoProviderCircuit(null)
        val afterResetAll = repo.getVideoProviderHealthStatuses()
        assertTrue(afterResetAll.all { it.state == CircuitState.CLOSED && it.consecutiveFailures == 0 })
    }

    @Test
    fun `character voice speed clamping persistence and extractShotFrameAtMs missing video tolerance`() = runTest {
        val repo = buildRepository("voice_frame_dev")
        val f = seedProjectFixture("proj_voice_frame")

        // Default speed is 1.0f
        assertEquals(1.0f, repo.getCharacterVoiceSpeed(f.char1.id), 0.0001f)

        // Lower bound clamping (0.2f -> 0.75f)
        val low = repo.updateCharacterVoiceSpeed(f.char1.id, 0.2f)
        assertEquals(0.75f, low, 0.0001f)
        assertEquals(0.75f, repo.getCharacterVoiceSpeed(f.char1.id), 0.0001f)

        // Upper bound clamping (2.5f -> 1.35f)
        val high = repo.updateCharacterVoiceSpeed(f.char2.id, 2.5f)
        assertEquals(1.35f, high, 0.0001f)

        // Normal value persistence
        val mid = repo.updateCharacterVoiceSpeed(f.char1.id, 1.15f)
        assertEquals(1.15f, mid, 0.0001f)

        val speedMap = repo.getCharacterVoiceSpeedMap()
        assertEquals(1.15f, speedMap.getValue(f.char1.id), 0.0001f)
        assertEquals(1.35f, speedMap.getValue(f.char2.id), 0.0001f)

        // extractShotFrameAtMs fails gracefully when shot has no localVideoPath
        val missingPathResult = repo.extractShotFrameAtMs(f.shot1.id, 1500L)
        assertTrue(missingPathResult.isFailure)

        // extractShotFrameAtMs fails gracefully when localVideoPath points to a nonexistent file
        val missingFileShot = f.shot1.copy(
            localVideoPath = File(testRootDir, "does_not_exist.mp4").absolutePath
        )
        db.dramaDao().upsertShot(missingFileShot.toEntity())
        val missingFileResult = repo.extractShotFrameAtMs(f.shot1.id, 1500L)
        assertTrue(missingFileResult.isFailure)
    }
}
