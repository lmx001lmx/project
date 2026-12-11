package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.ProjectEpisodeProgressRow
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toEntity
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
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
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
import okhttp3.OkHttpClient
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
class Wave6RepositoryClosureTest {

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
        testRootDir = File(context.cacheDir, "wave6_repo_closure_${UUID.randomUUID().toString().take(8)}").apply {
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
        val coordinator: VideoGenerationCoordinator,
        val deviceRoot: File,
        val exportsDir: File,
        val shotsDir: File,
        val keyframesDir: File,
        val audioDir: File
    )

    private fun buildFixture(subDirName: String = "repo_w6"): RepoFixture {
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
            cloudTtsService = CloudTtsService(okHttpClient, audioDir, context),
            keyframesDir = keyframesDir,
            audioDir = audioDir,
            httpSupport = httpSupport,
            appContext = null
        )
        return RepoFixture(
            repository = repository,
            coordinator = coordinator,
            deviceRoot = deviceRoot,
            exportsDir = exportsDir,
            shotsDir = shotsDir,
            keyframesDir = keyframesDir,
            audioDir = audioDir
        )
    }

    @Test
    fun observeAllProjectEpisodeProgress_aggregatesCompletedAndTotalEpisodesAccurately() = runTest {
        val fixture = buildFixture("ep_progress")
        val dao = db.dramaDao()

        dao.upsertProject(makeProject("proj_a", "项目甲"))
        dao.upsertProject(makeProject("proj_b", "项目乙"))
        dao.upsertProject(makeProject("proj_empty", "空项目"))

        dao.upsertEpisodes(
            listOf(
                makeEpisode("ep_a1", "proj_a", 1, exportedVideoPath = "/tmp/ep_a1.mp4"),
                makeEpisode("ep_a2", "proj_a", 2, exportedVideoPath = "   "),
                makeEpisode("ep_a3", "proj_a", 3, exportedVideoPath = "/tmp/ep_a3.mp4"),
                makeEpisode("ep_b1", "proj_b", 1, exportedVideoPath = ""),
                makeEpisode("ep_b2", "proj_b", 2, exportedVideoPath = "")
            )
        )

        val daoRows = dao.observeAllProjectEpisodeProgress().first().associateBy { it.projectId }
        assertEquals(ProjectEpisodeProgressRow("proj_a", totalEpisodes = 3, completedEpisodes = 2), daoRows["proj_a"])
        assertEquals(ProjectEpisodeProgressRow("proj_b", totalEpisodes = 2, completedEpisodes = 0), daoRows["proj_b"])
        assertNull(daoRows["proj_empty"])

        val repoProgress = fixture.repository.observeAllProjectEpisodeProgress().first()
        assertEquals(2 to 3, repoProgress["proj_a"])
        assertEquals(0 to 2, repoProgress["proj_b"])
        assertFalse(repoProgress.containsKey("proj_empty"))
    }

    @Test
    fun replaceEpisodeShotsAtomically_deletesObsoleteShotsAndUpsertsTargetSnapshot() = runTest {
        val fixture = buildFixture("atomic_shots")
        val dao = db.dramaDao()
        val projectId = "proj_undo"
        val episodeId = "ep_undo_1"

        dao.upsertProject(makeProject(projectId, "回滚测试剧"))
        dao.upsertEpisode(makeEpisode(episodeId, projectId, 1))
        dao.upsertShots(
            listOf(
                makeShot("shot_1", projectId, episodeId, 1, visualPrompt = "旧镜头一"),
                makeShot("shot_2", projectId, episodeId, 2, visualPrompt = "待删除镜头二"),
                makeShot("shot_3", projectId, episodeId, 3, visualPrompt = "旧镜头三")
            ).map { it.toEntity() }
        )

        val snapshot = listOf(
            makeShot("shot_1", projectId, episodeId, 1, visualPrompt = "新镜头一"),
            makeShot("shot_3", projectId, episodeId, 2, visualPrompt = "重排镜头三"),
            makeShot("shot_4", projectId, episodeId, 3, visualPrompt = "恢复镜头四")
        )

        fixture.repository.replaceEpisodeShotsAtomically(episodeId, snapshot)

        val current = dao.getEpisodeShots(episodeId)
        assertEquals(listOf("shot_1", "shot_3", "shot_4"), current.map { it.id })
        assertEquals(listOf("新镜头一", "重排镜头三", "恢复镜头四"), current.map { it.visualPrompt })
        assertEquals(listOf(1, 2, 3), current.map { it.shotIndex })
        assertNull(dao.getShot("shot_2"))
    }

    @Test
    fun resolveContinuityDirectivesForShot_matchesSceneNameAndStrippedParentheses_andWiresCoordinatorProvider() = runTest {
        val fixture = buildFixture("scene_continuity")
        val dao = db.dramaDao()
        val projectId = "proj_loc"
        val episodeId = "ep_loc_1"
        val sceneId = "scene_rooftop"

        dao.upsertProject(makeProject(projectId, "雨夜天台"))
        dao.upsertEpisode(makeEpisode(episodeId, projectId, 1))
        val scene = SceneAsset(
            id = sceneId,
            projectId = projectId,
            name = "天台（夜景）",
            environmentPrompt = "暴雨中的摩天楼天台",
            lightingStyle = "霓虹冷蓝逆光"
        )
        dao.upsertScene(scene.toEntity())
        val hero = CharacterAsset(
            id = "char_hero",
            projectId = projectId,
            name = "沈砚",
            roleTag = "男主",
            appearancePrompt = "冷峻青年",
            wardrobePrompt = "黑色风衣"
        )
        dao.upsertCharacter(hero.toEntity())
        val shot = makeShot(
            shotId = "shot_loc_1",
            projectId = projectId,
            episodeId = episodeId,
            shotIndex = 1,
            sceneId = sceneId,
            characterIds = listOf(hero.id)
        )
        dao.upsertShot(shot.toEntity())

        val continuityStore = ContinuityStateStore(fixture.deviceRoot)
        continuityStore.upsertEntry(
            ContinuityEntry(
                id = "cont_loc_1",
                projectId = projectId,
                category = ContinuityCategory.LOCATION_STATE,
                subjectName = "天台",
                description = "铁门已被踹裂，地面满是积水倒影",
                startEpisodeIndex = 1
            )
        )
        fixture.repository.saveProjectGlossary(
            projectId = projectId,
            config = ProjectGlossaryConfig(customNegativePrompt = "禁止穿帮现代电线杆")
        )
        fixture.repository.updateProjectStyleControls(
            projectId = projectId,
            moodboardUrl = "https://cdn.example.com/moodboard.jpg",
            globalSeed = 424242L
        )

        val directives = fixture.repository.resolveContinuityDirectivesForShot(
            projectId = projectId,
            shot = shot,
            characters = listOf(hero)
        )
        assertTrue("应命中剥离括号后缀后的天台场景连续性条目，实际: $directives", directives.contains("铁门已被踹裂"))

        val provider = fixture.coordinator.shotPromptContextProvider
        assertNotNull("init 块应自动挂载 coordinator.shotPromptContextProvider", provider)
        val ctx = provider!!.invoke(projectId, shot, listOf(hero), scene)
        assertTrue(ctx.continuityDirectives.contains("铁门已被踹裂"))
        assertEquals("禁止穿帮现代电线杆", ctx.customNegativePrompt)
        assertEquals("https://cdn.example.com/moodboard.jpg", ctx.moodboardUrl)
        assertTrue(ctx.effectiveProject?.visualStyle?.contains("424242") == true)
    }

    @Test
    fun findLatestProjectCoverFile_andFindEpisodeSubtitleFiles_resolveRealExportsFiles() = runTest {
        val fixture = buildFixture("exports_lookup")
        val projectId = "proj_media"
        val episodeId = "ep_media_1"

        val ep1Cover = File(fixture.exportsDir, "cover_${projectId}_ep1.png").apply {
            writeBytes(ByteArray(32) { 1 })
            setLastModified(1_000L)
        }
        val customCover = File(fixture.exportsDir, "cover_custom_${projectId}_2000.png").apply {
            writeBytes(ByteArray(48) { 2 })
            setLastModified(2_000L)
        }
        // 0-byte file should be ignored
        File(fixture.exportsDir, "cover_custom_${projectId}_3000.png").apply {
            writeBytes(ByteArray(0))
            setLastModified(3_000L)
        }

        assertEquals(customCover.absolutePath, fixture.repository.findLatestProjectCoverFile(projectId)?.absolutePath)
        assertEquals(ep1Cover.absolutePath, fixture.repository.findLatestProjectCoverFile(projectId, episodeNumber = 1)?.absolutePath)
        assertEquals(customCover.absolutePath, fixture.repository.findLatestProjectCoverFile(projectId, episodeNumber = 9)?.absolutePath)

        val srtFile = File(fixture.exportsDir, "Huangguo_${episodeId}.srt").apply {
            writeText("1\n00:00:00,000 --> 00:00:02,000\n台词\n")
        }
        val assFile = File(fixture.exportsDir, "Huangguo_${episodeId}.ass").apply {
            writeText("[Script Info]\nTitle: Test\n")
        }
        val vttFile = File(fixture.exportsDir, "Huangguo_${episodeId}.vtt").apply {
            writeText("WEBVTT\n\n00:00.000 --> 00:02.000\n台词\n")
        }
        val unrelated = File(fixture.exportsDir, "Huangguo_other_ep.srt").apply {
            writeText("1\n00:00:00,000 --> 00:00:01,000\n无关\n")
        }

        val foundSubtitles = fixture.repository.findEpisodeSubtitleFiles(projectId, episodeId)
            .map { it.absolutePath }
            .toSet()
        assertEquals(setOf(srtFile.absolutePath, assFile.absolutePath, vttFile.absolutePath), foundSubtitles)
        assertFalse(unrelated.absolutePath in foundSubtitles)
    }

    @Test
    fun deleteProject_cascadesSidecarsAndShotTakesDir_withoutAffectingOtherProjects() = runTest {
        val fixture = buildFixture("cascade_delete")
        val dao = db.dramaDao()

        val targetProjectId = "proj_del"
        val keepProjectId = "proj_keep"
        val targetEpisodeId = "ep_del_1"
        val keepEpisodeId = "ep_keep_1"
        val targetShotId = "shot_del_1"
        val keepShotId = "shot_keep_1"

        dao.upsertProject(makeProject(targetProjectId, "待删项目"))
        dao.upsertProject(makeProject(keepProjectId, "保留项目"))
        dao.upsertEpisode(makeEpisode(targetEpisodeId, targetProjectId, 1))
        dao.upsertEpisode(makeEpisode(keepEpisodeId, keepProjectId, 1))
        dao.upsertShot(makeShot(targetShotId, targetProjectId, targetEpisodeId, 1).toEntity())
        dao.upsertShot(makeShot(keepShotId, keepProjectId, keepEpisodeId, 1).toEntity())

        // Populate sidecars for both projects
        val targetTakeDir = File(fixture.deviceRoot, "shot_takes/$targetShotId").apply { mkdirs() }
        val targetTakeFile = File(targetTakeDir, "take_1000_abcd.mp4").apply { writeBytes(ByteArray(16) { 7 }) }
        val keepTakeDir = File(fixture.deviceRoot, "shot_takes/$keepShotId").apply { mkdirs() }
        val keepTakeFile = File(keepTakeDir, "take_1000_efgh.mp4").apply { writeBytes(ByteArray(16) { 8 }) }

        val contStore = ContinuityStateStore(File(fixture.deviceRoot, ContinuityStateStore.DEFAULT_SUBDIR))
        contStore.upsertEntry(
            ContinuityEntry(
                id = "c_del",
                projectId = targetProjectId,
                category = ContinuityCategory.PROP,
                subjectName = "主角",
                description = "持有玉佩",
                startEpisodeIndex = 1
            )
        )
        contStore.upsertEntry(
            ContinuityEntry(
                id = "c_keep",
                projectId = keepProjectId,
                category = ContinuityCategory.PROP,
                subjectName = "配角",
                description = "手持长剑",
                startEpisodeIndex = 1
            )
        )
        val contDir = File(fixture.deviceRoot, ContinuityStateStore.DEFAULT_SUBDIR)
        val targetContFile = File(contDir, "continuity_$targetProjectId.json")
        val keepContFile = File(contDir, "continuity_$keepProjectId.json")
        assertTrue(targetContFile.exists())
        assertTrue(keepContFile.exists())

        fixture.repository.saveProjectGlossary(targetProjectId, ProjectGlossaryConfig(customNegativePrompt = "del"))
        fixture.repository.saveProjectGlossary(keepProjectId, ProjectGlossaryConfig(customNegativePrompt = "keep"))
        val targetGlossaryFile = File(fixture.deviceRoot, "project_glossary_$targetProjectId.json")
        val keepGlossaryFile = File(fixture.deviceRoot, "project_glossary_$keepProjectId.json")
        assertTrue(targetGlossaryFile.exists())
        assertTrue(keepGlossaryFile.exists())

        fixture.repository.toggleShotLocked(targetShotId)
        fixture.repository.toggleShotLocked(keepShotId)
        fixture.repository.saveLastActiveEpisodeId(targetProjectId, targetEpisodeId)
        fixture.repository.saveLastActiveEpisodeId(keepProjectId, keepEpisodeId)

        fixture.repository.deleteProject(targetProjectId)

        assertFalse("shot_takes/<shotId>/ 应被级联清理", targetTakeDir.exists())
        assertFalse(targetTakeFile.exists())
        assertFalse("continuity_<projectId>.json 应被级联清理", targetContFile.exists())
        assertFalse("project_glossary_<projectId>.json 应被级联清理", targetGlossaryFile.exists())
        assertFalse("locked_shots.json 中目标项目分镜应被清理", targetShotId in fixture.repository.getLockedShotIds())
        assertNull("last_active_episodes.json 中目标项目记录应被清理", fixture.repository.getLastActiveEpisodeId(targetProjectId))

        // Other project's sidecars must remain intact
        assertTrue(keepTakeFile.exists())
        assertTrue(keepContFile.exists())
        assertTrue(keepGlossaryFile.exists())
        assertTrue(keepShotId in fixture.repository.getLockedShotIds())
        assertEquals(keepEpisodeId, fixture.repository.getLastActiveEpisodeId(keepProjectId))
    }

    @Test
    fun duplicateProject_copiesLocalMediaIndependently_andDeleteObsoleteShotTakesKeepsTarget() = runTest {
        val fixture = buildFixture("clone_isolation")
        val dao = db.dramaDao()

        val origProjectId = "proj_orig"
        val origEpId = "ep_orig_1"
        val origShotId = "shot_orig_1"

        val origVideo = File(fixture.shotsDir, "orig_shot.mp4").apply { writeBytes(ByteArray(32) { 3 }) }
        val origAudio = File(fixture.audioDir, "orig_audio.wav").apply { writeBytes(ByteArray(32) { 4 }) }
        val origKeyframe = File(fixture.keyframesDir, "orig_kf.png").apply { writeBytes(ByteArray(32) { 5 }) }

        dao.upsertProject(makeProject(origProjectId, "原版工程"))
        dao.upsertEpisode(makeEpisode(origEpId, origProjectId, 1))
        dao.upsertShot(
            makeShot(origShotId, origProjectId, origEpId, 1).copy(
                localVideoPath = origVideo.absolutePath,
                localAudioPath = origAudio.absolutePath,
                keyframeLocalPath = origKeyframe.absolutePath,
                status = ShotStatus.COMPLETED
            ).toEntity()
        )
        dao.upsertShotTake(
            ShotTake(
                id = "take_keep",
                shotId = origShotId,
                projectId = origProjectId,
                providerId = VideoProviderType.LOCAL_DEMO.id,
                modelName = "demo",
                remoteVideoUrl = "",
                localVideoPath = origVideo.absolutePath,
                isSelected = true,
                createdAt = 100L,
                note = "selected"
            ).toEntity()
        )
        dao.upsertShotTake(
            ShotTake(
                id = "take_old",
                shotId = origShotId,
                projectId = origProjectId,
                providerId = VideoProviderType.LOCAL_DEMO.id,
                modelName = "demo",
                remoteVideoUrl = "",
                localVideoPath = origVideo.absolutePath,
                isSelected = false,
                createdAt = 50L,
                note = "obsolete"
            ).toEntity()
        )

        dao.deleteObsoleteShotTakes(origShotId, "take_keep")
        assertEquals(listOf("take_keep"), dao.getShotTakes(origShotId).map { it.id })

        val cloned = fixture.repository.duplicateProject(origProjectId).getOrThrow()
        val clonedShots = dao.getProjectShots(cloned.id)
        assertEquals(1, clonedShots.size)
        val clonedShot = clonedShots.first()
        assertNotEquals(origVideo.absolutePath, clonedShot.localVideoPath)
        assertNotEquals(origAudio.absolutePath, clonedShot.localAudioPath)
        assertNotEquals(origKeyframe.absolutePath, clonedShot.keyframeLocalPath)

        // Delete original project: cloned project's media files must survive!
        fixture.repository.deleteProject(origProjectId)
        assertFalse(origVideo.exists())
        assertTrue(File(clonedShot.localVideoPath).exists())
        assertTrue(File(clonedShot.localAudioPath).exists())
        assertTrue(File(clonedShot.keyframeLocalPath).exists())
    }

    private fun makeProject(id: String, title: String) = DramaProject(
        id = id,
        title = title,
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "测试梗概",
        visualStyle = "电影写实"
    ).toEntity()

    private fun makeEpisode(
        id: String,
        projectId: String,
        number: Int,
        exportedVideoPath: String = ""
    ) = Episode(
        id = id,
        projectId = projectId,
        episodeNumber = number,
        title = "第${number}集",
        synopsis = "剧情概要",
        hookEnding = "悬念钩子",
        exportedVideoPath = exportedVideoPath
    ).toEntity()

    private fun makeShot(
        shotId: String,
        projectId: String,
        episodeId: String,
        shotIndex: Int,
        visualPrompt: String = "电影感镜头",
        sceneId: String = "",
        characterIds: List<String> = emptyList()
    ) = StoryboardShot(
        id = shotId,
        episodeId = episodeId,
        projectId = projectId,
        shotIndex = shotIndex,
        scale = ShotScale.MS,
        cameraMovement = CameraMovement.PUSH_IN,
        characterIds = characterIds,
        visualPrompt = visualPrompt,
        dialogue = "测试台词",
        emotionMood = "紧张",
        durationSeconds = 5,
        providerId = VideoProviderType.LOCAL_DEMO.id,
        modelName = "local_demo",
        status = ShotStatus.DRAFT,
        sceneId = sceneId
    )
}
