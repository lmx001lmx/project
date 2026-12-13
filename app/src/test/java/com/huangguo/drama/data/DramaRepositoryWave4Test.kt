package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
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
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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
class DramaRepositoryWave4Test {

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
        testRootDir = File(context.cacheDir, "wave4_repo_ext_${UUID.randomUUID().toString().take(8)}").apply {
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

    private fun buildRepository(subDirName: String = "repo_w4"): DramaRepository {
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
            appContext = context
        )
    }

    private data class SeedFixture(
        val project: DramaProject,
        val ep1: Episode,
        val ep2: Episode,
        val charLead: CharacterAsset,
        val charHeroine: CharacterAsset,
        val charUnused: CharacterAsset,
        val shot1: StoryboardShot,
        val shot2: StoryboardShot,
        val shot3: StoryboardShot
    )

    private suspend fun seedFixture(
        projectId: String = "proj_w4_${UUID.randomUUID().toString().take(6)}"
    ): SeedFixture {
        val dao = db.dramaDao()
        val project = DramaProject(
            id = projectId,
            title = "雪夜长安行",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "雪夜刺杀案牵出朝堂秘闻",
            visualStyle = "电影级真人写实，胶片颗粒"
        )
        val charLead = CharacterAsset(
            id = "char_lead_$projectId",
            projectId = projectId,
            name = "陆沉",
            roleTag = "男主",
            appearancePrompt = "剑眉冷峻，玄铁佩刀",
            wardrobePrompt = "玄色暗纹大氅",
            voiceStyle = "霸总低沉磁性",
            voiceId = ""
        )
        val charHeroine = CharacterAsset(
            id = "char_heroine_$projectId",
            projectId = projectId,
            name = "苏晚",
            roleTag = "女主",
            appearancePrompt = "清冷眉眼，白衣执伞",
            wardrobePrompt = "素白织锦长裙",
            voiceStyle = "御姐清冷果断",
            voiceId = "zh_male_calm"
        )
        val charUnused = CharacterAsset(
            id = "char_unused_$projectId",
            projectId = projectId,
            name = "老管家",
            roleTag = "老年长者",
            appearancePrompt = "须发皆白，沧桑稳重",
            wardrobePrompt = "灰布长衫",
            voiceStyle = "老年长者沧桑",
            voiceId = ""
        )
        val ep1 = Episode(
            id = "ep_1_$projectId",
            projectId = projectId,
            episodeNumber = 1,
            title = "风雪朱雀街",
            synopsis = "陆沉与苏晚在风雪中遭遇伏击",
            hookEnding = "密信落在雪地"
        )
        val ep2 = Episode(
            id = "ep_2_$projectId",
            projectId = projectId,
            episodeNumber = 2,
            title = "寒山古渡",
            synopsis = "二人顺着密信线索追至古渡口",
            hookEnding = "渡船悄然靠岸"
        )
        val clip1 = File(testRootDir, "clip_1_${projectId}.mp4").apply { writeBytes(ByteArray(128) { 1 }) }
        val clip2 = File(testRootDir, "clip_2_${projectId}.mp4").apply { writeBytes(ByteArray(256) { 2 }) }
        val shot1 = StoryboardShot(
            id = "shot_1_$projectId",
            episodeId = ep1.id,
            projectId = projectId,
            shotIndex = 1,
            scale = ShotScale.WS,
            cameraMovement = CameraMovement.FIXED,
            characterIds = listOf(charLead.id, charHeroine.id),
            visualPrompt = "风雪夜朱雀大街，陆沉与苏晚并肩对峙刺客",
            dialogue = "跟紧我，别离开三步之外。",
            narration = "长安大雪封街。",
            durationSeconds = 5,
            status = ShotStatus.COMPLETED,
            localVideoPath = clip1.absolutePath
        )
        val shot2 = StoryboardShot(
            id = "shot_2_$projectId",
            episodeId = ep1.id,
            projectId = projectId,
            shotIndex = 2,
            scale = ShotScale.CU,
            cameraMovement = CameraMovement.PUSH_IN,
            characterIds = listOf(charLead.id),
            visualPrompt = "陆沉特写，雪花落在眉梢",
            dialogue = "这枚令牌是东宫之物。",
            durationSeconds = 4,
            status = ShotStatus.COMPLETED,
            localVideoPath = clip2.absolutePath
        )
        val shot3 = StoryboardShot(
            id = "shot_3_$projectId",
            episodeId = ep2.id,
            projectId = projectId,
            shotIndex = 1,
            scale = ShotScale.MS,
            cameraMovement = CameraMovement.ORBIT,
            characterIds = listOf(charLead.id, charHeroine.id),
            visualPrompt = "寒山古渡口迷雾重重，二人登船",
            dialogue = "天亮前必须渡江。",
            durationSeconds = 6,
            status = ShotStatus.DRAFT
        )

        dao.upsertProject(project.toEntity())
        dao.upsertCharacters(listOf(charLead.toEntity(), charHeroine.toEntity(), charUnused.toEntity()))
        dao.upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))
        dao.upsertShots(listOf(shot1.toEntity(), shot2.toEntity(), shot3.toEntity()))

        return SeedFixture(project, ep1, ep2, charLead, charHeroine, charUnused, shot1, shot2, shot3)
    }

    @Test
    fun exportEpisodeStoryboardPdfBundle_generatesPdfWithReviewNotes() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        repo.addShotReviewNote(
            projectId = fixture.project.id,
            episodeId = fixture.ep1.id,
            shotId = fixture.shot1.id,
            tag = ReviewIssueTag.COMPOSITION,
            comment = "加强雪夜逆光轮廓"
        )

        val pdfFile = File(testRootDir, "storyboard_ep1.pdf")
        val result = repo.exportEpisodeStoryboardPdfBundle(
            projectId = fixture.project.id,
            episodeId = fixture.ep1.id,
            outputFile = pdfFile
        )

        assertTrue(result.pdfFile.exists())
        assertTrue(result.pdfFile.length() > 0L)
        assertEquals(2, result.shotCount)
        assertEquals(1, result.pageCount)
    }

    @Test
    fun autoCastProjectVoices_assignsVoicesAndPersistsToDatabaseAndSpeedSidecar() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        val result = repo.autoCastProjectVoices(
            projectId = fixture.project.id,
            overwriteExisting = false
        )

        assertEquals(3, result.assignedCount)
        assertEquals(0, result.skippedCount)

        val savedChars = repo.observeCharacters(fixture.project.id).first().associateBy { it.id }
        val lead = savedChars[fixture.charLead.id]!!
        val heroine = savedChars[fixture.charHeroine.id]!!
        val unused = savedChars[fixture.charUnused.id]!!

        assertTrue(lead.voiceId.isNotBlank())
        assertTrue(heroine.voiceId.isNotBlank() && heroine.voiceId != "zh_male_calm")
        assertTrue(unused.voiceId.isNotBlank())

        val decisionById = result.decisions.associateBy { it.characterId }
        assertEquals(
            decisionById[fixture.charLead.id]!!.assignedSpeed,
            repo.getCharacterVoiceSpeed(fixture.charLead.id),
            0.001f
        )
        assertEquals(
            decisionById[fixture.charUnused.id]!!.assignedSpeed,
            repo.getCharacterVoiceSpeed(fixture.charUnused.id),
            0.001f
        )
    }

    @Test
    fun analyzeProjectCharacterRelations_computesRankingsCoOccurrenceAndUnusedCast() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        val analytics = repo.analyzeProjectCharacterRelations(fixture.project.id)

        assertEquals(3, analytics.totalShots)
        assertEquals(fixture.charLead.id, analytics.rankedCharacters.first().characterId)
        assertEquals(3, analytics.rankedCharacters.first().shotCount)
        assertEquals(2, analytics.rankedCharacters.first().episodeCount)
        assertEquals(fixture.charHeroine.id, analytics.rankedCharacters.first().topPartners.first().partnerId)
        assertEquals(2, analytics.rankedCharacters.first().topPartners.first().sharedShotCount)
        assertEquals(listOf(fixture.charUnused.id), analytics.unusedCharacterIds)
        assertTrue(analytics.summaryText.contains("陆沉"))
    }

    @Test
    fun listAndSelectAndCleanupShotTakes_switchesFinalTakeAndReclaimsObsoleteBytes() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        val take1File = File(testRootDir, "take_v1.mp4").apply { writeBytes(ByteArray(300) { 3 }) }
        val take2File = File(testRootDir, "take_v2.mp4").apply { writeBytes(ByteArray(500) { 4 }) }

        val take1 = ShotTake(
            id = "take_1",
            shotId = fixture.shot1.id,
            projectId = fixture.project.id,
            providerId = "kling",
            modelName = "可灵 1.6",
            localVideoPath = take1File.absolutePath,
            isSelected = true,
            createdAt = 1000L,
            note = """{"seed":111,"qaScore":82,"costCny":1.2}"""
        )
        val take2 = ShotTake(
            id = "take_2",
            shotId = fixture.shot1.id,
            projectId = fixture.project.id,
            providerId = "seedance",
            modelName = "Seedance 2.0",
            localVideoPath = take2File.absolutePath,
            isSelected = false,
            createdAt = 2000L,
            note = """{"seed":222,"qaScore":95,"costCny":1.8}"""
        )
        db.dramaDao().upsertShotTake(take1.toEntity())
        db.dramaDao().upsertShotTake(take2.toEntity())

        val candidates = repo.listShotTakeCandidates(fixture.shot1.id)
        assertTrue(candidates.any { it.takeId == "take_1" })
        assertTrue(candidates.any { it.takeId == "take_2" })

        val switched = repo.selectShotFinalTake(fixture.shot1.id, "take_2")
        assertTrue(switched)

        val updatedShot = repo.observeEpisodeShots(fixture.ep1.id).first()
            .first { it.id == fixture.shot1.id }
        assertEquals(take2File.absolutePath, updatedShot.localVideoPath)
        assertEquals("Seedance 2.0", updatedShot.modelName)

        val temporary = File(take2File.parentFile, "temporarily_missing.mp4")
        assertTrue(take2File.renameTo(temporary))
        val rejected = runCatching { repo.cleanupObsoleteShotTakes(fixture.shot1.id, keepTakeId = "take_2") }
        assertTrue(rejected.isFailure)
        assertTrue(take1File.exists())
        assertEquals(2, db.dramaDao().getShotTakes(fixture.shot1.id).size)
        assertTrue(temporary.renameTo(take2File))

        val report = repo.cleanupObsoleteShotTakes(fixture.shot1.id, keepTakeId = "take_2")
        assertTrue(report.deletedCount >= 1)
        assertTrue(report.reclaimedBytes >= 300L)
        assertEquals(take2File.absolutePath, report.keptVideoPath)
        assertFalse(take1File.exists())
        assertTrue(take2File.exists())
    }

    @Test
    fun exportActualCostLedgerCsv_parsesJsonlAndWritesValidCsv() {
        val repo = buildRepository()
        val entry = ActualCostLedgerEntry(
            id = "ledger_1",
            timestamp = 1_700_000_000_000L,
            shotId = "shot_1",
            providerId = "kling",
            providerName = "可灵",
            modelName = "kling-v1.6",
            action = "SUBMIT",
            durationSeconds = 5,
            amountCny = 1.25,
            attempt = 1,
            outcome = "SUCCEEDED",
            httpCode = 200,
            taskId = "task_abc"
        )
        val ledgerFile = File(testRootDir, "actual_cost_ledger.jsonl").apply {
            writeText(Json.encodeToString(entry) + "\n", Charsets.UTF_8)
        }
        val outputCsv = File(testRootDir, "out/cost_ledger.csv")

        val exported = repo.exportActualCostLedgerCsv(ledgerFile, outputCsv)
        assertTrue(exported.exists())
        val csvText = exported.readText(Charsets.UTF_8)
        assertTrue(csvText.contains("timestamp,time_iso,project,episode,shot_id"))
        assertTrue(csvText.contains("shot_1"))
        assertTrue(csvText.contains("1.2500"))
        assertTrue(csvText.contains("task_abc"))
    }

    @Test
    fun applyProjectStyleTemplate_updatesVisualStyleSeedAndImportsPresets() = runTest {
        val repo = buildRepository()
        val fixture = seedFixture()

        val customPreset = PromptPreset(
            id = "tpl_preset_noir",
            name = "风雪冷调预设",
            category = PresetCategory.CINEMA_LIGHTING,
            lensSpec = "85mm f/1.4",
            lightingSpec = "cold moonlight rim",
            colorGradeSpec = "desaturated teal",
            promptSuffix = "cinematic snow"
        )
        val presetsJson = PromptPresetStore.encodePresetsJson(listOf(customPreset))
        val template = ProjectTemplateManager.builtInTemplates().first().copy(
            customPresetsJson = presetsJson
        )
        val presetDir = File(testRootDir, "tpl_presets").apply { mkdirs() }

        val applied = repo.applyProjectStyleTemplate(
            projectId = fixture.project.id,
            template = template,
            baseDir = presetDir
        )
        assertTrue(applied)

        val updatedProject = repo.observeProject(fixture.project.id).first()!!
        assertEquals(template.visualStyleTag, updatedProject.visualStyle)

        val styleControls = repo.getProjectStyleControls(fixture.project.id)
        assertEquals(template.globalSeed, styleControls.globalSeed)

        val importedPresets = repo.presetStore(presetDir).listCustomPresets()
        assertEquals(1, importedPresets.size)
        assertEquals("tpl_preset_noir", importedPresets.first().id)
    }
}
