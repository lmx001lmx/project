package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.RepositoryNovelToolExecutor
import com.huangguo.drama.agent.ToolExecutionContext
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StoryboardMutationGuardTest {
    @get:Rule val files = TemporaryFolder()
    private lateinit var db: DramaDatabase
    private lateinit var repo: DramaRepository
    private val dao get() = db.dramaDao()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java).allowMainThreadQueries().build()
        val config = SecureConfigStore(context)
        val adapters = VideoModelAdapterRegistry(emptyList())
        val client = OkHttpClient()
        repo = DramaRepository(
            dao, config, adapters, VideoGenerationCoordinator(dao, config, adapters, client, files.newFolder("shots")),
            LlmScriptGenerator(HttpAdapterSupport(client)), LocalDramaVideoSynthesizer(), EpisodeVideoAssembler(context),
            files.newFolder("theater"), files.newFolder("exports"), roomDatabase = db
        )
    }

    @After fun close() = db.close()

    private suspend fun seed(): StoryboardShot {
        val project = repo.createProject("分镜", DramaGenre.GOD_OF_WAR, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val episode = Episode("ep", project.id, 1, "第一集", "梗概", exportedVideoPath = "/old.mp4", exportedAt = 13L)
        dao.upsertEpisode(episode.toEntity())
        val shot = StoryboardShot("shot", episode.id, project.id, 1, visualPrompt = "雨夜", dialogue = "")
        dao.upsertShot(shot.toEntity())
        return shot
    }

    @Test fun draftAppendSerializesIndicesAndStaleEditsNeverRecreateRows() = runTest {
        val shot = seed()
        val drafts = (1..3).map { shot.copy(id = "new$it", narration = "旁白$it", durationSeconds = 8) }
        val created = drafts.map { async { repo.createStoryboardShot(it).getOrThrow() } }.awaitAll()
        assertEquals(listOf(2, 3, 4), created.map { it.shotIndex }.sorted())
        assertEquals(drafts.map { it.narration }, created.map { it.narration })
        assertTrue(created.all { it.durationSeconds == 8 })
        assertEquals("", dao.getEpisode(shot.episodeId)?.exportedVideoPath)
        assertTrue(repo.createStoryboardShot(drafts.first()).isFailure)
        assertTrue(repo.createStoryboardShot(shot.copy(id = "foreign", projectId = "other")).isFailure)
        repo.deleteShot(shot.id)
        assertNull(repo.saveShotEditableFields(shot.copy(dialogue = "迟到的保存")))
        assertNull(dao.getShot(shot.id))
    }

    @Test fun pendingAndLockedShotsSurviveSingleBatchAndWholeEpisodeEdits() = runTest {
        val shot = seed()
        val locked = shot.copy(id = "locked", shotIndex = 2)
        val editable = shot.copy(id = "editable", shotIndex = 3)
        val pending = shot.copy(status = ShotStatus.POLLING, providerId = VideoProviderType.WANX.id,
            remoteTaskId = "accepted", remotePollEndpoint = "/task/accepted")
        dao.upsertShots(listOf(pending, locked, editable).map { it.toEntity() })
        repo.toggleShotLocked(locked.id)
        assertTrue(runCatching { repo.toggleShotLocked(pending.id) }.isFailure)
        assertEquals(0, repo.batchSetShotsLocked(listOf(pending.id), true))
        for (protected in listOf(pending, locked)) {
            assertTrue(runCatching { repo.saveShotEditableFields(protected.copy(dialogue = "覆盖")) }.isFailure)
            assertTrue(runCatching { repo.updateShotTimeline(protected.id, 110L, 4000L, 0L) }.isFailure)
            assertTrue(runCatching { repo.updateShotAssetBindings(protected.id, emptyList(), "scene") }.isFailure)
            assertTrue(runCatching { repo.deleteShot(protected.id) }.isFailure)
            assertTrue(repo.splitStoryboardShot(protected.id).isFailure)
        }
        assertTrue(runCatching { repo.replaceEpisodeShotsAtomically(shot.episodeId, emptyList()) }.isFailure)
        assertTrue(repo.batchDeleteEpisodes(shot.projectId, listOf(shot.episodeId)).isFailure)
        val ids = listOf(pending.id, locked.id, editable.id)
        assertEquals(1, repo.batchUpdateShotsDuration(shot.episodeId, ids, 8))
        assertEquals(1, repo.batchDeleteShots(shot.episodeId, ids))
        assertEquals(listOf(pending, locked), dao.getEpisodeShots(shot.episodeId).map { it.toDomain() })
    }

    @Test fun renumberOnlyInvalidatesChangedEpisodes() = runTest {
        val shot = seed()
        dao.renumberEpisode(shot.projectId, shot.episodeId, 1)
        assertEquals("/old.mp4", dao.getEpisode(shot.episodeId)?.exportedVideoPath)
        dao.renumberEpisode(shot.projectId, shot.episodeId, 2)
        val updated = checkNotNull(dao.getEpisode(shot.episodeId))
        assertEquals(2, updated.episodeNumber)
        assertEquals("", updated.exportedVideoPath)
        assertEquals(0L, updated.exportedAt)
    }

    @Test fun voiceEditsOnlyExpireAffectedSpeechAndRestorePreSyncVideo() = runTest {
        val shot = seed()
        val lead = CharacterAsset("lead", shot.projectId, "阿青", "主角", "短发", "白衣")
        val other = lead.copy(id = "other", name = "阿白")
        dao.upsertCharacters(listOf(lead.toEntity(), other.toEntity()))
        val original = files.newFile("before.mp4").apply { writeText("raw") }
        val take = ShotTake("take_pre_lipsync_1", shot.id, shot.projectId, shot.providerId, localVideoPath = original.path)
        val syncedVideo = files.newFile("sync.mp4").apply { writeText("synced") }
        val synced = shot.copy(dialogue = "阿青：走吧", characterIds = listOf(other.id), status = ShotStatus.COMPLETED,
            localVideoPath = syncedVideo.path, lipSyncedVideoPath = syncedVideo.path, localAudioPath = "/voice.wav", audioDurationMs = 371L)
        val narrator = shot.copy(id = "narration", shotIndex = 2, narration = "天亮了", localAudioPath = "/narrator.wav")
        dao.upsertShots(listOf(synced.toEntity(), narrator.toEntity()))
        dao.upsertShotTake(take.toEntity())
        val syncTake = take.copy(id = "take_lipsync_1", localVideoPath = syncedVideo.path, isSelected = true)
        dao.upsertShotTake(syncTake.toEntity())
        assertEquals(0, repo.cleanupObsoleteShotTakes(shot.id, syncTake.id).deletedCount)
        assertTrue(original.exists())
        repo.saveCharacter(lead.copy(voiceId = "different"))
        val cleared = checkNotNull(dao.getShot(shot.id)).toDomain()
        assertEquals("", cleared.localAudioPath)
        assertEquals(0L, cleared.audioDurationMs)
        assertEquals("", cleared.lipSyncedVideoPath)
        assertEquals(original.path, cleared.localVideoPath)
        assertEquals(ShotStatus.COMPLETED, cleared.status)
        val history = dao.getShotTakes(shot.id)
        assertEquals(setOf(take.id, syncTake.id), history.map { it.id }.toSet())
        assertEquals(take.id, history.single { it.isSelected }.id)
        assertEquals(0L, checkNotNull(dao.getEpisode(shot.episodeId)).exportedAt)
        assertEquals(narrator, dao.getShot(narrator.id)?.toDomain())
        dao.upsertShot(cleared.copy(localAudioPath = "/new.wav").toEntity())
        repo.updateCharacterVoiceSpeed(lead.id, 1.25f)
        assertEquals("", dao.getShot(shot.id)?.localAudioPath)
        repo.updateProjectProductionSettings(shot.projectId, "", "new-narrator", "")
        assertEquals("", dao.getShot(narrator.id)?.localAudioPath)
    }

    @Test fun replacingVoiceNeverSelectsUnrelatedHistoryWhenTheOriginalIsMissing() = runTest {
        val synced = files.newFile("sync.mp4").apply { writeText("synced") }
        val old = files.newFile("other.mp4").apply { writeText("different script") }
        val audio = files.newFile("new.wav").apply { writeText("voice") }
        val shot = seed().copy(status = ShotStatus.COMPLETED, progressPercent = 100, remoteTaskId = "done",
            remoteVideoUrl = "https://cdn.example.com/current", localVideoPath = synced.path, lipSyncedVideoPath = synced.path)
        dao.upsertShot(shot.toEntity())
        val take = ShotTake("take_pre_lipsync_other", shot.id, shot.projectId, shot.providerId,
            remoteVideoUrl = "https://cdn.example.com/other", localVideoPath = old.path)
        dao.upsertShotTake(take.toEntity())
        dao.upsertShotTake(take.copy(id = "ordinary", remoteVideoUrl = shot.remoteVideoUrl).toEntity())
        assertTrue(repo.rollbackLipSyncToOriginal(shot.id).isFailure)
        assertEquals(shot, dao.getShot(shot.id)?.toDomain())
        repo.runInRoomTransaction { repo.persistReplacementVoice(shot, audio, 500L) }
        val saved = checkNotNull(dao.getShot(shot.id)).toDomain()
        assertEquals(ShotStatus.DRAFT, saved.status)
        assertEquals(audio.absolutePath, saved.localAudioPath)
        assertEquals("", saved.localVideoPath)
        assertEquals("", saved.lipSyncedVideoPath)
        assertEquals("", saved.remoteTaskId)
        assertEquals("", saved.remoteVideoUrl)
        assertEquals(2, dao.getShotTakes(shot.id).size)
        assertTrue(old.exists())
    }

    @Test fun castingRejectsLockedVoiceChangesBeforeWritingAnyAssignments() = runTest {
        val shot = seed()
        val first = CharacterAsset("a", shot.projectId, "玉兰", "女主", "长发", "白衣", voiceId = "")
        val second = first.copy(id = "b", name = "青竹")
        dao.upsertCharacters(listOf(first.toEntity(), second.toEntity()))
        val voiced = shot.copy(dialogue = "青竹：别走", localAudioPath = "/old.wav", audioDurationMs = 340L)
        dao.upsertShot(voiced.toEntity())
        repo.toggleShotLocked(shot.id)
        assertTrue(runCatching { repo.autoCastProjectVoices(shot.projectId) }.isFailure)
        assertEquals(first, dao.getCharacter(first.id)?.toDomain())
        assertEquals(second, dao.getCharacter(second.id)?.toDomain())
        assertTrue(repo.getCharacterVoiceSpeedMap().isEmpty())
        assertEquals(voiced, dao.getShot(shot.id)?.toDomain())
        repo.toggleShotLocked(shot.id)
        repo.autoCastProjectVoices(shot.projectId)
        assertEquals("", dao.getShot(shot.id)?.localAudioPath)
        dao.upsertShot(voiced.toEntity())
        val reference = files.newFile("reference.wav").apply { writeText("new voice") }
        repo.bindCharacterVoiceReference(shot.projectId, second.id, reference).getOrThrow()
        assertEquals("", dao.getShot(shot.id)?.localAudioPath)
    }

    @Test fun obsoleteSelectionCannotReviveADraftAndCleanupKeepsUndoRedoAndSnapshotFiles() = runTest {
        val shot = seed()
        val filesById = listOf("final", "undo", "before", "after", "snapshot", "obsolete").associateWith { id ->
            files.newFile("$id.mp4").apply { writeText(id) }
        }
        val takes = filesById.mapValues { (id, file) ->
            ShotTake(id, shot.id, shot.projectId, shot.providerId, localVideoPath = file.path, isSelected = id == "obsolete")
        }
        for (take in takes.values) dao.upsertShotTake(take.toEntity())
        assertFalse(repo.listShotTakeCandidates(shot.id).any { it.isCurrentFinal })
        assertTrue(runCatching { repo.cleanupObsoleteShotTakes(shot.id, "obsolete") }.isFailure)
        assertEquals(shot, dao.getShot(shot.id)?.toDomain())
        assertEquals(takes.size, dao.getShotTakes(shot.id).size)
        val before = listOf(shot.copy(localVideoPath = filesById.getValue("before").path))
        repo.undoRedoManager.recordEdit(shot.episodeId, "选片", listOf(shot.copy(localVideoPath = filesById.getValue("undo").path)), before)
        repo.undoRedoManager.recordEdit(shot.episodeId, "替换", before, listOf(shot.copy(localVideoPath = filesById.getValue("after").path)))
        assertNotNull(repo.undoRedoManager.undo(shot.episodeId))
        repo.episodeSnapshotStore.saveSnapshot(shot.projectId, shot.episodeId, "旧稿", listOf(shot),
            takes = listOf(takes.getValue("snapshot")))
        repo.selectShotTake(shot.id, takes.getValue("final"))
        val completed = dao.getShot(shot.id)
        assertTrue(runCatching { repo.cleanupObsoleteShotTakes(shot.id, "obsolete") }.isFailure)
        assertEquals(1, repo.cleanupObsoleteShotTakes(shot.id, "final").deletedCount)
        assertEquals(completed, dao.getShot(shot.id))
        for ((id, file) in filesById) assertEquals(id, id != "obsolete", file.exists())
    }

    @Test fun cleanupOnlyRemovesConfirmedAssetsThatRemainUnused() = runTest {
        val shot = seed()
        val scene = SceneAsset("scene", shot.projectId, "城门", "夜")
        val character = CharacterAsset("old", shot.projectId, "阿青", "主角", "短发", "白衣")
        repo.saveScene(scene)
        repo.saveCharacter(character)
        val preview = repo.findUnusedProjectAssets(shot.projectId)
        repo.saveCharacter(character.copy(id = "later"))
        repo.updateShotAssetBindings(shot.id, emptyList(), scene.id)
        assertEquals(1, repo.cleanupUnusedProjectAssets(shot.projectId, preview).getOrThrow())
        assertNotNull(dao.getScene(scene.id))
        assertNull(dao.getCharacter(character.id))
        assertNotNull(dao.getCharacter("later"))
    }

    @Test fun agentCanReuseCompleteVoiceoversWithoutConfiguringTheProjectProvider() = runTest {
        val audio = files.newFile("ready.wav").apply { writeText("speech") }
        val shot = seed().copy(dialogue = "出发", localAudioPath = audio.path)
        dao.upsertShot(shot.toEntity())
        repo.projectModelRoutingStore.saveRouting(ProjectModelRoutingConfig(shot.projectId,
            ttsProviderType = TtsProviderType.MINIMAX_TTS.id))
        assertTrue(runCatching { repo.resolveTtsConfigForProject(shot.projectId) }.isFailure)
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected remote call") }.build()
        val executor = RepositoryNovelToolExecutor(repo, AgentModelSlotStore(files.root), NovelAgentClient(client))
        val context = ToolExecutionContext("reuse", shot.projectId, AgentApprovalPolicy(), 0.0)
        suspend fun voiceover() = executor.execute("generate_chapter_voiceover", """{"chapter_number":1}""", context)
        val ready = voiceover()
        assertTrue(ready.summary, ready.ok)
        assertEquals(listOf(audio.path), ready.artifactPaths)
        assertEquals(0.0, ready.costDeltaCny, 0.0)
        repo.toggleShotLocked(shot.id)
        assertTrue(audio.delete())
        val blocked = voiceover()
        assertFalse(blocked.ok)
        assertTrue(blocked.payloadJson.contains("已锁定"))
    }

    @Test fun projectVoiceRoutesNeverInheritOtherProvidersCredentials() = runTest {
        val projectId = seed().projectId
        val tts = TtsModelConfig(TtsProviderType.OPENAI_COMPAT_TTS, "https://example.invalid", "custom", "test-key", "custom-voice")
        val lip = LipSyncModelConfig(LipSyncProviderType.KLING_LIPSYNC, "https://example.invalid", "test-key", "test-secondary")
        repo.configStore.saveTtsConfig(tts)
        repo.configStore.saveLipSyncConfig(lip)
        val routes = ProjectModelRoutingConfig(projectId, ttsProviderType = TtsProviderType.MINIMAX_TTS.id,
            lipSyncProviderType = LipSyncProviderType.FAL_LATENTSYNC.name)
        repo.projectModelRoutingStore.saveRouting(routes)
        assertEquals(TtsModelConfig(TtsProviderType.MINIMAX_TTS), repo.estimateTtsConfigForProject(projectId))
        assertEquals(LipSyncModelConfig(LipSyncProviderType.FAL_LATENTSYNC), repo.estimateLipSyncConfigForProject(projectId))
        assertTrue(runCatching { repo.resolveTtsConfigForProject(projectId) }.exceptionOrNull()?.message.orEmpty().contains("未配置"))
        assertTrue(runCatching { repo.resolveLipSyncConfigForProject(projectId) }.exceptionOrNull()?.message.orEmpty().contains("未配置"))
        repo.projectModelRoutingStore.saveRouting(routes.copy(ttsProviderType = TtsProviderType.LOCAL_SYNTH_TTS.name,
            lipSyncProviderType = LipSyncProviderType.DISABLED.id))
        assertEquals(TtsModelConfig(), repo.resolveTtsConfigForProject(projectId))
        assertEquals(LipSyncModelConfig(), repo.resolveLipSyncConfigForProject(projectId))
        repo.projectModelRoutingStore.saveRouting(routes.copy(ttsProviderType = tts.providerType.id, lipSyncProviderType = lip.providerType.id))
        assertEquals(tts, repo.resolveTtsConfigForProject(projectId))
        assertEquals(lip, repo.resolveLipSyncConfigForProject(projectId))
    }
}
