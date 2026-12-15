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
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.ParsedNovelChapter
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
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
class NovelProductionWorkflowTest {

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
        testRootDir = File(context.cacheDir, "novel_workflow_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
        testRootDir.deleteRecursively()
    }

    private fun buildRepository(): DramaRepository {
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }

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
            roomDatabase = db
        )
    }

    @Test
    fun `adaptImportedChapterFaithfully adapts novel text into narration and dialogue shots and updates storyMemorySummary`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "长夜归舟",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "旧城暴雨夜的档案真相",
            visualStyle = "电影级写实16:9",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val chapterText = buildString {
            appendLine("深秋的雨一直下到子夜，青石板街在煤油灯的微光下泛着潮湿的冷意。")
            appendLine("沈砚舟撑着黑伞走进老宅书房，将一只沾满泥点的铜锁木匣轻轻放在红木书桌上。")
            appendLine("林清音从窗边转过身，目光落在木匣封口的火漆印上，低声问道：「你真的从江边码头把三年前的卷宗找回来了？」")
            appendLine("沈砚舟摘下湿透的手套，指腹缓缓拂过火漆裂痕，沉声说道：「不仅找回来了，里面还有顾明轩当年亲手签下的货单。」")
            appendLine("窗外一阵惊雷滚过，烛火微微一晃，两人沉默地望向书房紧闭的雕花木门，仿佛门外正有人悄然靠近。")
            appendLine("林清音深吸一口气，将铜钥匙推到沈砚舟面前，开口道：「既然已经开弓，今晚就必须把账目核对清楚。」")
        }

        val book = ParsedNovelBook(
            bookTitle = "长夜归舟",
            totalWordCount = chapterText.length,
            chapters = listOf(
                ParsedNovelChapter(
                    chapterNumber = 1,
                    title = "第一章 雨夜归卷",
                    content = chapterText,
                    wordCount = chapterText.length
                )
            )
        )
        val importedEpisodes = repo.importNovelBook(project.id, book).getOrThrow()
        assertEquals(1, importedEpisodes.size)
        val ep1 = importedEpisodes.first()

        // Pre-seed an old draft shot to verify it gets cleanly replaced
        val staleDraftShot = StoryboardShot(
            id = "shot_stale_draft_1",
            episodeId = ep1.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "旧草稿镜头",
            dialogue = "旧草稿台词",
            status = ShotStatus.DRAFT
        )
        repo.saveShot(staleDraftShot)

        val result = repo.adaptImportedChapterFaithfully(ep1.id, targetShotCount = 6)
        assertTrue("Expected success but got ${result.exceptionOrNull()}", result.isSuccess)

        val shots = result.getOrThrow()
        assertTrue("Expected at least 4 shots, actual=${shots.size}", shots.size >= 4)
        assertTrue(shots.all { it.episodeId == ep1.id && it.projectId == project.id })
        assertTrue("Should contain narration from source text", shots.any { it.narration.isNotBlank() })
        assertTrue("Should contain dialogue from source text", shots.any { it.dialogue.isNotBlank() })

        val persistedShots = db.dramaDao().getEpisodeShots(ep1.id).map { it.toDomain() }
        assertEquals(shots.size, persistedShots.size)
        assertFalse("Old draft shot should be cleared", persistedShots.any { it.id == staleDraftShot.id })

        val updatedEpisode = db.dramaDao().getEpisode(ep1.id)?.toDomain()
        assertTrue("storyMemorySummary should be updated", !updatedEpisode?.storyMemorySummary.isNullOrBlank())

        // Verify failure when episode has neither sourceNovelText nor synopsis
        val emptyEp = Episode(
            id = "ep_empty_text",
            projectId = project.id,
            episodeNumber = 2,
            title = "第二章 空白",
            synopsis = "",
            sourceNovelText = ""
        )
        db.dramaDao().upsertEpisode(emptyEp.toEntity())
        val emptyRes = repo.adaptImportedChapterFaithfully(emptyEp.id)
        assertTrue(emptyRes.isFailure)
    }

    @Test
    fun `extractStoryBibleFromNovel extracts new characters and scenes and appends to storyBibleNotes`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "雾港档案",
            genre = DramaGenre.ANCIENT_MYSTERY,
            logline = "雾港旧案追踪",
            visualStyle = "写实电影质感",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val initialNotes = "既有设定：故事发生在民国二十六年的江南雾港。"
        repo.updateProjectProductionSettings(
            projectId = project.id,
            aspectRatio = "16:9",
            narratorVoiceId = "zh_male_calm",
            storyBibleNotes = initialNotes
        )

        // Existing character should not be duplicated
        repo.saveCharacter(
            CharacterAsset(
                id = "char_existing_syz",
                projectId = project.id,
                name = "沈砚舟",
                roleTag = "男主",
                appearancePrompt = "冷峻青年",
                wardrobePrompt = "黑色长风衣"
            )
        )

        val chapterContent = buildString {
            appendLine("夜色笼罩着天穹宴会厅，沈砚舟推开雕花大门，独自走进灯火微暗的老宅书房。")
            appendLine("林清音抬头看着来人，轻声说道：「你终于赶在子时前回到老宅书房了。」")
            appendLine("顾明轩冷笑一声，转身望向天穹宴会厅外的暴雨，开口问道：「凭你们两个人，也想翻出当年的旧账？」")
            appendLine("林清音沉默片刻，低声说道：「证据已经藏在江边码头，明天黎明前就会公之于众。」")
        }
        val book = ParsedNovelBook(
            bookTitle = "雾港档案",
            totalWordCount = chapterContent.length,
            chapters = listOf(
                ParsedNovelChapter(
                    chapterNumber = 1,
                    title = "第一章 雾港夜宴",
                    content = chapterContent,
                    wordCount = chapterContent.length
                )
            )
        )
        repo.importNovelBook(project.id, book).getOrThrow()

        val result = repo.extractStoryBibleFromNovel(project.id)
        assertTrue("Expected success but got ${result.exceptionOrNull()}", result.isSuccess)
        val (addedChars, addedScenes) = result.getOrThrow()
        assertTrue("Should extract at least 1 new character, actual=$addedChars", addedChars >= 1)
        assertTrue("Should extract at least 1 new scene, actual=$addedScenes", addedScenes >= 1)

        val allChars = db.dramaDao().getCharacters(project.id).map { it.toDomain() }
        assertEquals(1, allChars.count { it.name == "沈砚舟" })
        assertTrue("实际提取角色：${allChars.map { it.name }}", allChars.map { it.name }.containsAll(listOf("林清音", "顾明轩")))
        val extractedChars = allChars.filterNot { it.id == "char_existing_syz" }
        assertEquals(2, extractedChars.size)
        assertTrue(extractedChars.all { it.roleTag == "待确认" })
        assertTrue(extractedChars.all { it.voiceId.isEmpty() && it.voiceStyle.isEmpty() })

        val allScenes = db.dramaDao().getScenes(project.id).map { it.toDomain() }
        assertTrue(allScenes.any { it.name.contains("书房") || it.name.contains("宴会厅") || it.name.contains("码头") })

        val updatedProject = db.dramaDao().getProject(project.id)?.toDomain()
        val notes = updatedProject?.storyBibleNotes.orEmpty()
        assertTrue("Original storyBibleNotes must be preserved", notes.contains(initialNotes))
        assertTrue("Extracted digest should be appended", notes.length > initialNotes.length)
    }

    @Test
    fun `mergeChaptersToLongFilm validates inputs and fails clearly when exported chapter videos are missing`() = runTest {
        val repo = buildRepository()

        val blankProjectResult = repo.mergeChaptersToLongFilm("", emptyList())
        assertTrue(blankProjectResult.isFailure)

        val missingProjectResult = repo.mergeChaptersToLongFilm("proj_non_existent", emptyList())
        assertTrue(missingProjectResult.isFailure)

        val project = repo.createProject(
            title = "长片合片校验",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "验证合片前置条件",
            visualStyle = "16:9电影质感",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )
        val ep1 = Episode(
            id = "ep_merge_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 未导出",
            synopsis = "尚未导出成片",
            exportedVideoPath = ""
        )
        val ep2 = Episode(
            id = "ep_merge_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2章 路径失效",
            synopsis = "导出文件已不存在",
            exportedVideoPath = File(testRootDir, "exports/does_not_exist.mp4").absolutePath
        )
        db.dramaDao().upsertEpisodes(listOf(ep1.toEntity(), ep2.toEntity()))

        for (ids in listOf(listOf(ep1.id, ep2.id), emptyList())) {
            val result = repo.mergeChaptersToLongFilm(project.id, ids)
            assertTrue(result.isFailure)
            val message = result.exceptionOrNull()?.message.orEmpty()
            assertTrue(message, message.contains("第1章 ${ep1.title}（没有已导出的成片）"))
            assertTrue(message, message.contains("第2章 ${ep2.title}（成片文件不存在）"))
            assertFalse(repo.exportsDir.walkTopDown().any { it.name.startsWith("longfilm_") })
        }
    }

    @Test
    fun sourceChangesInvalidateFilmAndPreserveOtherEpisodeFields() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("校对", DramaGenre.CYBER_SCI_FI, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("proof", project.id, 1, "原名", "梗概", exportedVideoPath = "film.mp4", exportedAt = 123L,
            sourceNovelText = "原文", storyMemorySummary = "角色关系")
        db.dramaDao().upsertEpisode(ep.toEntity())
        assertEquals(ep, repo.updateEpisodeNovelSource(ep.id, ep.title, ep.sourceNovelText))
        for ((title, source) in listOf("新标题" to ep.sourceNovelText, ep.title to "新正文")) {
            db.dramaDao().upsertEpisode(ep.toEntity())
            assertEquals(ep.copy(title = title, sourceNovelText = source, exportedAt = 0L, exportedVideoPath = ""),
                repo.updateEpisodeNovelSource(ep.id, title, source))
        }
    }

    @Test
    fun `episode transition changes are atomic and preserve sound cues`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("转场", DramaGenre.CYBER_SCI_FI, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val episode = Episode("transition_ep", project.id, 1, "第一章", "梗概", exportedVideoPath = "done.mp4", exportedAt = 123L)
        val first = StoryboardShot("transition_a", episode.id, project.id, 1, visualPrompt = "远景", dialogue = "", sfxCue = "rain")
        val second = first.copy(id = "transition_b", shotIndex = 2, sfxCue = "wind", status = ShotStatus.POLLING, remoteTaskId = "accepted")
        val dao = db.dramaDao()
        dao.upsertEpisode(episode.toEntity())
        dao.upsertShots(listOf(first.toEntity(), second.toEntity()))
        assertTrue(runCatching { repo.updateEpisodeTransitions(project.id, episode.id, "fade") }.isFailure)
        assertEquals(first.toEntity(), dao.getShot(first.id))
        assertEquals(second.toEntity(), dao.getShot(second.id))
        assertEquals("done.mp4", dao.getEpisode(episode.id)?.exportedVideoPath)

        dao.upsertShot(second.copy(status = ShotStatus.DRAFT, remoteTaskId = "").toEntity())
        repo.updateEpisodeTransitions(project.id, episode.id, "fade")
        val rows = dao.getEpisodeShots(episode.id).sortedBy { it.shotIndex }
        assertEquals(listOf("fade", "fade"), rows.map { it.transitionType })
        assertEquals(listOf("rain", "wind"), rows.map { it.sfxCue })
        assertEquals("", dao.getEpisode(episode.id)?.exportedVideoPath)
    }

    @Test
    fun `cleanupCompletedEpisodeTempCache only removes stale unreferenced temporary files`() = runTest {
        val repo = buildRepository()
        val project = repo.createProject(
            title = "缓存清理测试",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "精准释放中间临时文件",
            visualStyle = "电影宽屏写实",
            providerId = VideoProviderType.LOCAL_DEMO.id
        )

        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val backupsDir = File(exportsDir, "backups").apply { mkdirs() }

        // Protected assets: exported MP4, character portrait & voice ref, scene concept, backup JSON
        val exportedEp1Mp4 = File(exportsDir, "episode_done_1.mp4").apply { writeBytes(ByteArray(4096) { 1 }) }
        val charPortrait = File(keyframesDir, "char_portrait.png").apply { writeBytes(ByteArray(1024) { 2 }) }
        val charVoiceRef = File(audioDir, "voice_ref_char1.wav").apply { writeBytes(ByteArray(1024) { 3 }) }
        val sceneConcept = File(keyframesDir, "scene_concept.png").apply { writeBytes(ByteArray(1024) { 4 }) }
        val backupJson = File(backupsDir, "project_backup.json").apply { writeText("""{"project":"ok"}""") }

        repo.saveCharacter(
            CharacterAsset(
                id = "char_keep_1",
                projectId = project.id,
                name = "主角",
                roleTag = "男主",
                appearancePrompt = "写实人物",
                wardrobePrompt = "风衣",
                referenceImageUrl = charPortrait.absolutePath,
                voiceReferencePath = charVoiceRef.absolutePath
            )
        )
        repo.saveScene(
            SceneAsset(
                id = "scene_keep_1",
                projectId = project.id,
                name = "主场景",
                environmentPrompt = "电影大厅",
                localImagePath = sceneConcept.absolutePath
            )
        )

        // Both source clips and the published movie remain available for future edits.
        val epDone = Episode(
            id = "ep_done_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章 已成片",
            synopsis = "已导出成片",
            exportedVideoPath = exportedEp1Mp4.absolutePath
        )
        val sourceShotClip = File(shotsDir, "shot_done_1a.mp4").apply { writeBytes(ByteArray(2048) { 5 }) }
        val shotDone1a = StoryboardShot(
            id = "shot_done_1a",
            episodeId = epDone.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "分镜1A",
            dialogue = "台词1A",
            status = ShotStatus.COMPLETED,
            localVideoPath = sourceShotClip.absolutePath
        )
        val shotDone1b = StoryboardShot(
            id = "shot_done_1b",
            episodeId = epDone.id,
            projectId = project.id,
            shotIndex = 2,
            visualPrompt = "分镜1B",
            dialogue = "台词1B",
            status = ShotStatus.COMPLETED,
            localVideoPath = exportedEp1Mp4.absolutePath
        )

        // Uncompleted episode 2 + its shot clip (must be preserved!)
        val epPending = Episode(
            id = "ep_pending_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2章 未成片",
            synopsis = "尚未导出",
            exportedVideoPath = ""
        )
        val pendingShotClip = File(shotsDir, "shot_pending_2a.mp4").apply { writeBytes(ByteArray(3072) { 6 }) }
        val shotPending2a = StoryboardShot(
            id = "shot_pending_2a",
            episodeId = epPending.id,
            projectId = project.id,
            shotIndex = 1,
            visualPrompt = "分镜2A",
            dialogue = "台词2A",
            status = ShotStatus.COMPLETED,
            localVideoPath = pendingShotClip.absolutePath
        )

        db.dramaDao().upsertEpisodes(listOf(epDone.toEntity(), epPending.toEntity()))
        db.dramaDao().upsertShots(listOf(shotDone1a.toEntity(), shotDone1b.toEntity(), shotPending2a.toEntity()))

        // Orphan .tmp files across shotsDir / audioDir / keyframesDir
        val tmpShot = File(shotsDir, "orphan_render.tmp").apply { writeBytes(ByteArray(512) { 7 }) }
        val tmpAudio = File(audioDir, "tts_orphan.tmp").apply { writeBytes(ByteArray(256) { 8 }) }
        val tmpKeyframe = File(keyframesDir, "kf_orphan.tmp").apply { writeBytes(ByteArray(128) { 9 }) }

        val fresh = File(shotsDir, "ongoing.tmp").apply { writeText("rendering") }
        val referenced = File(audioDir, "still_in_use.tmp").apply { writeText("audio") }
        db.dramaDao().upsertShot(shotPending2a.copy(localAudioPath = referenced.absolutePath).toEntity())
        val stale = System.currentTimeMillis() - 25 * 60 * 60 * 1000L
        listOf(tmpShot, tmpAudio, tmpKeyframe, referenced).forEach { assertTrue(it.setLastModified(stale)) }
        val expectedFreed = tmpShot.length() + tmpAudio.length() + tmpKeyframe.length()

        val result = repo.cleanupCompletedEpisodeTempCache(project.id)
        assertTrue("Expected success but got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(expectedFreed, result.getOrThrow())

        assertTrue(sourceShotClip.exists())
        assertTrue(fresh.exists())
        assertTrue(referenced.exists())
        assertFalse(tmpShot.exists())
        assertFalse(tmpAudio.exists())
        assertFalse(tmpKeyframe.exists())

        // Verify final exported MP4, uncompleted shot clip, character/scene assets, and backup JSON are preserved
        assertTrue(exportedEp1Mp4.exists())
        assertTrue(pendingShotClip.exists())
        assertTrue(charPortrait.exists())
        assertTrue(charVoiceRef.exists())
        assertTrue(sceneConcept.exists())
        assertTrue(backupJson.exists())
    }
}
