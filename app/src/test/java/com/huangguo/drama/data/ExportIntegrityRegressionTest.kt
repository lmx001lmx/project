package com.huangguo.drama.data

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.LocalDemoVideoAdapter
import com.huangguo.drama.data.remote.VideoGenerationCoordinator
import com.huangguo.drama.data.remote.VideoModelAdapterRegistry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.EpisodeVideoAssembler
import com.huangguo.drama.media.FcpXmlExportOptions
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.SrtSubtitleExporter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class ExportIntegrityRegressionTest {
    private lateinit var db: DramaDatabase
    private lateinit var root: File
    private lateinit var repo: DramaRepository
    private val dao get() = db.dramaDao()
    private val project = DramaProject("p", "雨巷", DramaGenre.CYBER_SCI_FI, "重逢", aspectRatio = "9:16")
    private val episode = Episode("ep_1", project.id, 1, "相遇", "雨中重逢")
    private val shot = StoryboardShot("s", episode.id, project.id, 1, visualPrompt = "雨巷", dialogue = "你好", updatedAt = 10L)
    private val pending = listOf(ShotStatus.QUEUED, ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java).allowMainThreadQueries().build()
        root = Files.createTempDirectory(context.cacheDir.toPath(), "export_integrity_").toFile()
        val shots = File(root, "shots").apply { mkdirs() }
        val synth = LocalDramaVideoSynthesizer()
        val registry = VideoModelAdapterRegistry(listOf(LocalDemoVideoAdapter(synth, shots)))
        val config = SecureConfigStore(context)
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network request") }.build()
        repo = DramaRepository(
            dao, config, registry, VideoGenerationCoordinator(dao, config, registry, client, shots),
            LlmScriptGenerator(HttpAdapterSupport(client)), synth, EpisodeVideoAssembler(context),
            File(root, "theater"), File(root, "exports").apply { mkdirs() }, appContext = context, roomDatabase = db
        )
    }

    @After
    fun tearDown() {
        ShadowMediaMetadataRetriever.reset()
        db.close()
        root.deleteRecursively()
    }

    private suspend fun seed(vararg shots: StoryboardShot, ep: Episode = episode) {
        dao.upsertProject(project.toEntity())
        dao.upsertEpisode(ep.toEntity())
        dao.upsertShots(shots.map { it.toEntity() })
    }

    @Test
    fun dialogMergesOnlyChangedFieldsAndRejectsConflictsAndStaleRewrites() = runTest {
        val newer = shot.copy(dialogue = "久等了", localAudioPath = "new.wav", localVideoPath = "new.mp4",
            status = ShotStatus.COMPLETED, updatedAt = 11L)
        seed(newer)
        val saved = repo.saveDialogEdit(shot, shot.copy(durationSeconds = shot.durationSeconds + 1))
        assertEquals(newer.dialogue, saved.dialogue)
        assertEquals(newer.localAudioPath, saved.localAudioPath)
        assertEquals("", saved.localVideoPath)
        assertEquals(shot.durationSeconds + 1, saved.durationSeconds)
        val conflict = runCatching { repo.saveDialogEdit(shot, shot.copy(dialogue = "再见")) }
        assertTrue(conflict.exceptionOrNull()?.message.orEmpty().contains("对白"))
        assertTrue(repo.applySingleShotRewrite(shot.id, "旧提示", "", "旧对白", expectedShot = shot).isFailure)
        repo.toggleShotLocked(shot.id)
        assertTrue(runCatching { repo.saveDialogEdit(saved, saved.copy(narration = "旁白")) }.isFailure)
        assertEquals(saved.toEntity(), dao.getShot(shot.id))
    }

    @Test
    fun queuedRenderRejectsChangedMusicAndTheaterAutoRenderRequiresVoiceover() = runTest {
        val video = File(root, "shot.mp4").apply { writeBytes(ByteArray(8192)) }
        seed(shot.copy(status = ShotStatus.COMPLETED, localVideoPath = video.absolutePath))
        val music = File(root, "music.wav").apply { writeBytes(ByteArray(128)) }
        repo.updateEpisodeBgmPath(episode.id, music.absolutePath)
        val stale = repo.renderEpisode(episode.id, true, EpisodeAssemblyOptions(expectedBgmPath = "")) {}
        assertTrue(stale.exceptionOrNull()?.message.orEmpty().contains("配乐已变更"))
        val publish = repo.publishEpisodeToTheater(project.id, episode.id)
        assertTrue(publish.exceptionOrNull()?.message.orEmpty().contains("缺少必要配音"))
        assertNull(dao.getTheaterEpisode("te_user_${episode.id}"))
    }

    @Test
    fun srtRejectsWholeBatchForLockedOrInFlightEditsThenInvalidatesMediaAndFilm() = runTest {
        val first = shot.copy(status = ShotStatus.COMPLETED, localAudioPath = "voice.wav", audioDurationMs = 1000L,
            localVideoPath = "base.mp4", lipSyncedVideoPath = "lip.mp4", keyframeLocalPath = "still.png")
        val second = shot.copy(id = "s2", shotIndex = 2)
        val film = episode.copy(exportedVideoPath = "episode.mp4", exportedAt = 123L)
        seed(first, second, ep = film)
        val edited = repo.exportEpisodeSrt(episode.id).getOrThrow().readText().replace("你好", "再见")
        repo.toggleShotLocked(second.id)
        assertTrue(repo.importEditedSrtToEpisode(episode.id, edited).isFailure)
        repo.toggleShotLocked(second.id)
        for (status in pending) {
            dao.upsertShot(second.copy(status = status).toEntity())
            assertTrue(repo.importEditedSrtToEpisode(episode.id, edited).isFailure)
            assertEquals(first.toEntity(), dao.getShot(first.id))
            assertEquals(film.toEntity(), dao.getEpisode(episode.id))
        }
        assertTrue(repo.listEpisodeSnapshots(episode.id).isEmpty())
        dao.upsertShot(second.toEntity())
        assertEquals(2, repo.importEditedSrtToEpisode(episode.id, edited).getOrThrow())
        val saved = dao.getShot(first.id)!!.toDomain()
        assertEquals("再见", saved.dialogue)
        assertEquals(ShotStatus.DRAFT, saved.status)
        assertEquals("", saved.localAudioPath)
        assertEquals(0L, saved.audioDurationMs)
        assertEquals("", saved.localVideoPath)
        assertEquals("", saved.lipSyncedVideoPath)
        assertEquals(first.keyframeLocalPath, saved.keyframeLocalPath)
        assertEquals("", dao.getEpisode(episode.id)!!.exportedVideoPath)
        assertEquals(0L, dao.getEpisode(episode.id)!!.exportedAt)
        assertEquals(first.localAudioPath, repo.listEpisodeSnapshots(episode.id).single().shots.first().localAudioPath)
    }

    @Test
    fun episodeAndLongFilmPreserveExplicitSpeakersAndContinuationThroughSrtEditing() = runTest {
        val original = shot.copy(dialogue = "甲：你来了。\n乙:我来了。\n好久不见。", characterIds = listOf("c"))
        seed(original)
        val text = repo.exportEpisodeSrt(episode.id).getOrThrow().readText()
        assertEquals(listOf("【甲】你来了。", "【乙】我来了。", "【乙】好久不见。"),
            SrtSubtitleExporter.parseSrtEntries(text).map { it.text })
        val merged = SrtSubtitleExporter.mergeChapterSrtFiles(
            listOf(Triple(episode, listOf(original), 5000L)), File(root, "merged.srt"), mapOf("c" to "丙")
        )
        assertEquals(text, merged.readText())
        assertEquals(0, repo.importEditedSrtToEpisode(episode.id, text).getOrThrow())
        assertEquals(1, repo.importEditedSrtToEpisode(episode.id, text.replace("好久不见", "明天见")).getOrThrow())
        assertEquals("甲：你来了。\n乙：我来了。明天见。", dao.getShot(shot.id)!!.dialogue)
    }

    @Test
    fun audiobookCannotOmitMissingOrBrokenNarrationButAllowsSilentShots() = runTest {
        val wav = File(root, "voice.wav").apply {
            writeBytes(ByteBuffer.allocate(44 + 3200).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + 3200).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(3200)
            }.array())
        }
        val silent = shot.copy(id = "s2", shotIndex = 2, dialogue = "")
        seed(shot.copy(localAudioPath = wav.path), silent)
        val broken = File(root, "broken.wav")
        suspend fun assertRejected(path: String) {
            dao.upsertShot(silent.copy(narration = "雨落", localAudioPath = path).toEntity())
            assertTrue(repo.exportEpisodeAudiobook(episode.id).isFailure)
            assertFalse(repo.exportsDir.listFiles().orEmpty().any { it.name.contains("audiobook") })
        }
        assertRejected("")
        assertRejected(broken.path)
        broken.createNewFile()
        assertRejected(broken.path)
        broken.writeText("not audio")
        assertRejected(broken.path)
        dao.upsertShot(silent.toEntity())
        val (audio, lyrics) = repo.exportEpisodeAudiobook(episode.id).getOrThrow()
        assertEquals(wav.length(), audio.length())
        assertTrue(lyrics.readText().contains(shot.dialogue))
    }

    @Test
    fun cloneCleansCopiesOnPartialFileFailureAndLateDatabaseAbort() = runTest {
        val video = File(root, "video.mp4").apply { writeText("original") }
        val audio = File(root, "voice.wav").apply { writeText("voice") }
        seed(shot.copy(localVideoPath = video.path, localAudioPath = audio.path))
        repo.audioDir.delete()
        assertTrue(repo.audioDir.createNewFile())
        assertTrue(repo.duplicateProject(project.id).isFailure)
        assertFalse(root.walkTopDown().any { it.name.startsWith("clone_") })
        assertTrue(repo.audioDir.delete())
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_copy BEFORE INSERT ON storyboard_shots BEGIN SELECT RAISE(ABORT, 'copy failed'); END"
        )
        assertTrue(repo.duplicateProject(project.id).isFailure)
        assertEquals(listOf(project.id), dao.observeProjects().first().map { it.id })
        assertFalse(root.walkTopDown().any { it.name.startsWith("clone_") })
        assertEquals("original", video.readText())
        assertEquals("voice", audio.readText())
    }

    @Test
    fun jsonCannotCopyAnUnrelatedFileEvenWithAMediaExtensionOrTraversal() = runTest {
        val source = File(root, "allowed.mp4").apply { writeText("original") }
        val other = File(root, "unrelated.mp4").apply { writeText("private") }
        seed(shot.copy(localVideoPath = source.path, status = ShotStatus.COMPLETED))
        val backup = File(repo.exportProjectBackupJson(project.id).getOrThrow().filePath)
        val json = backup.readText()
        for (path in listOf(other.path, "${root.path}/shots/../unrelated.mp4")) {
            backup.writeText(json.replace(source.path, path))
            assertTrue(repo.importProjectBackupJson(backup).isFailure)
            assertTrue(File(root, "shots").listFiles().orEmpty().isEmpty())
        }
        assertEquals("private", other.readText())
    }

    @Test
    fun cloneAndJsonDetachRemoteWorkWithoutMutatingSourceOrLosingCompletedFiles() = runTest {
        val active = pending.mapIndexed { i, status -> shot.copy(id = "task$i", shotIndex = i + 2,
            status = status, progressPercent = 63, remoteTaskId = "task", remotePollEndpoint = "poll", remoteVideoUrl = "url") }
        val video = File(root, "video.mp4").apply { writeText("completed") }
        val completed = shot.copy(status = ShotStatus.COMPLETED, localVideoPath = video.path, remoteTaskId = "old")
        seed(completed, *active.toTypedArray())
        val backup = File(repo.exportProjectBackupJson(project.id).getOrThrow().filePath)
        val copies = listOf(repo.duplicateProject(project.id).getOrThrow(), repo.importProjectBackupJson(backup).getOrThrow())
        for (copy in copies) {
            val shots = dao.getProjectShots(copy.id).map { it.toDomain() }.sortedBy { it.shotIndex }
            assertEquals(1 + pending.size, shots.size)
            assertTrue(shots.all { it.remoteTaskId.isEmpty() && it.remotePollEndpoint.isEmpty() })
            assertTrue(shots.drop(1).all { it.status == ShotStatus.DRAFT && it.progressPercent == 0 && it.remoteVideoUrl.isEmpty() })
            assertEquals(ShotStatus.COMPLETED, shots.first().status)
            assertNotEquals(video.path, shots.first().localVideoPath)
            assertEquals("completed", File(shots.first().localVideoPath).readText())
        }
        assertEquals(active.first().toEntity(), dao.getShot(active.first().id))
    }

    @Test
    fun portableArchiveMapsHistoricalShotsAndTakesAndPreservesLegacyNull() = runTest {
        val oldVideo = File(root, "history.mp4").apply { writeText("history") }
        val current = File(root, "current.mp4").apply { writeText("current") }
        val oldShot = shot.copy(id = "history", shotIndex = 2, status = ShotStatus.POLLING, remoteTaskId = "old_task")
        val liveTake = ShotTake("take_pre_lipsync_live", shot.id, project.id, "local_demo", localVideoPath = current.path)
        val historical = liveTake.copy(id = "take_lipsync_old", shotId = oldShot.id, localVideoPath = oldVideo.path, isSelected = true)
        seed(shot)
        dao.upsertShotTake(liveTake.toEntity())
        repo.episodeSnapshotStore.saveSnapshot(project.id, episode.id, "legacy", listOf(shot))
        repo.episodeSnapshotStore.saveSnapshot(project.id, episode.id, "empty", listOf(shot), takes = emptyList())
        repo.episodeSnapshotStore.saveSnapshot(project.id, episode.id, "history", listOf(shot, oldShot), takes = listOf(liveTake, historical))
        val zip = repo.exportPortableProjectZip(project.id).getOrThrow()
        assertTrue(oldVideo.delete())
        val imported = repo.importPortableProjectZip(zip).getOrThrow()
        val ep = dao.getProjectEpisodes(imported.id).single()
        val snapshots = repo.listEpisodeSnapshots(ep.id).associateBy { it.label }
        assertNull(snapshots.getValue("legacy").takes)
        assertEquals(emptyList<ShotTake>(), snapshots.getValue("empty").takes)
        val restored = snapshots.getValue("history")
        val previous = restored.shots.single { it.shotIndex == 2 }
        assertNotEquals(oldShot.id, previous.id)
        assertEquals(ShotStatus.DRAFT.name, previous.status)
        assertEquals("", previous.remoteTaskId)
        val takes = requireNotNull(restored.takes)
        assertEquals(dao.getProjectTakes(imported.id).single().id, takes.single { !it.isSelected }.id)
        assertTrue(takes.single { !it.isSelected }.id.startsWith("take_pre_lipsync_"))
        val selected = takes.single { it.isSelected }
        assertEquals(imported.id, selected.projectId)
        assertEquals(previous.id, selected.shotId)
        assertNotEquals(historical.id, selected.id)
        assertTrue(selected.id.startsWith("take_lipsync_"))
        assertEquals("history", File(selected.localVideoPath).readText())
    }

    @Test
    fun filmPositionUsesIntroAndLoopedSourceRangesAndExcludesOutro() {
        val first = FilmShotPlan("s1", 1L, 5000L, 1000L, 4000L,
            listOf(1000L to 4000L, 1000L to 3000L), 5000L, 3000L)
        val second = first.copy(id = "s2", startMs = 8000L)
        val playback = FilmPlayback("ep", 1L, FilmPlan("film.mp4", 100L, 1L, listOf(first, second),
            "intro.mp4" to 3000L, "outro.mp4" to 2000L))
        assertNull(playback.locate(2999L))
        assertEquals(FilmPosition("s1", 3999L, "s2"), playback.locate(5999L))
        assertEquals(FilmPosition("s1", 1000L, "s2"), playback.locate(6000L))
        assertEquals(FilmPosition("s2", 1000L, null), playback.locate(8000L))
        assertNull(playback.locate(13000L))
    }

    @Test
    fun bothCleanupsKeepSnapshotOnlyTakeAndComposerGapReferences() = runTest {
        seed(shot)
        val gapDir = File(requireNotNull(repo.appContext).cacheDir, COMPOSER_GAPS_DIR_NAME).apply { mkdirs() }
        val gap = File.createTempFile("history", ".wav", gapDir)
        try {
            val takeFile = File(repo.shotsDir, "history.tmp")
            val orphan = File(repo.shotsDir, "orphan.tmp")
            listOf(takeFile, gap, orphan).forEach {
                it.writeText("audio")
                it.setLastModified(1L)
            }
            val take = ShotTake("take", shot.id, project.id, "local_demo", localVideoPath = takeFile.path)
            repo.episodeSnapshotStore.saveSnapshot(project.id, episode.id, "history",
                listOf(shot.copy(localAudioPath = gap.path)), takes = listOf(take))
            com.huangguo.drama.media.ActiveMediaWork.acquire(repo.shotsDir).use {
                com.huangguo.drama.media.ActiveMediaWork.acquire(repo.shotsDir).use {
                    repo.cleanupCompletedEpisodeTempCache(project.id).getOrThrow()
                    assertTrue(orphan.exists())
                }
                repo.cleanupOrphanedTempFiles().getOrThrow()
                assertTrue(orphan.exists())
            }
            repo.cleanupCompletedEpisodeTempCache(project.id).getOrThrow()
            assertFalse(orphan.exists())
            repo.cleanupOrphanedTempFiles().getOrThrow()
            assertTrue(gap.exists())
            assertTrue(takeFile.exists())
        } finally {
            gap.delete()
        }
    }

    @Test
    fun publishingSkipsOnlyStaleEmptyOrDraftSubtitlesAndSeparatesSameNamedPackages() {
        val draft = File(root, "drafts").apply { mkdirs() }
        val current = File(root, "current.srt").apply { writeText("成片字幕") }
        val stale = File(root, "old.ass").apply { writeText("旧字幕"); setLastModified(1L) }
        val empty = File(root, "new.vtt").apply { createNewFile() }
        val preview = File(draft, "draft.srt").apply { writeText("草稿") }
        val (keep, skipped) = selectPublishSubtitles(listOf(stale, current, empty, preview), current.lastModified())
        assertEquals(listOf(current), keep)
        assertEquals(listOf(stale, empty, preview), skipped)
        val outputs = listOf("a/b" to "ep", "a_b" to "ep", "a_b" to "ep2").map { (projectId, id) ->
            File(fcpPackageDirectory(root, projectId, id), "同名_01_fcpxml.zip").canonicalPath
        }
        assertEquals(3, outputs.distinct().size)
    }

    @Test
    fun episodeDeliveryRequiresCurrentVideoAndIsolatesChapterMetadataAndSubtitles() = runTest {
        val film = File(root, "film.mp4").apply { writeBytes(ByteArray(64)) }
        val ep = episode.copy(exportedVideoPath = film.path, exportedAt = 100L)
        seed(shot, ep = ep)
        dao.upsertEpisode(episode.copy(id = "ep_10", episodeNumber = 10, title = "尾声").toEntity())
        val names = listOf("Huangguo_ep_1.srt", "subtitles_ep_1.ass", "Huangguo_ep_10.srt", "longfilm_p_ep_1.srt")
        val subtitles = names.map { File(repo.exportsDir, it).apply { writeText("subtitle") } }
        assertEquals(names.take(2).toSet(), repo.findEpisodeSubtitleFiles(project.id, ep.id).map { it.name }.toSet())
        suspend fun deliver(video: File?) = repo.buildProjectPublishPackage(
            project.id, PublishPlatformPreset.UNIVERSAL_ARCHIVE, video, null, File(root, "delivery"), subtitles, episodeId = ep.id
        )
        assertTrue(runCatching { deliver(null) }.isFailure)
        assertTrue(runCatching { deliver(film) }.isFailure)
        film.writeBytes(ByteArray(64).apply { "ftypisom".toByteArray().copyInto(this, 4) })
        ShadowMediaMetadataRetriever.addMetadata(film.path, MediaMetadataRetriever.METADATA_KEY_DURATION, "5000")
        ShadowMediaMetadataRetriever.addMetadata(film.path, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, "720")
        ShadowMediaMetadataRetriever.addMetadata(film.path, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, "1280")
        dao.upsertShot(shot.copy(updatedAt = 101L).toEntity())
        assertTrue(runCatching { deliver(film) }.isFailure)
        dao.upsertShot(shot.toEntity())
        val result = deliver(film)
        assertFalse(result.metadataJsonFile.readText().contains("ep_10"))
        assertFalse(result.publishCopyFile.readText().contains("尾声"))
        ZipFile(requireNotNull(result.zipFile)).use { zip ->
            assertEquals(film.length(), zip.getEntry("video/${film.name}").size)
            assertEquals(names.take(2).map { "subtitles/$it" }.toSet(),
                zip.entries().asSequence().map { it.name }.filter { it.startsWith("subtitles/") }.toSet())
        }
    }

    @Test
    fun plainFcpxmlInheritsPortraitForBothScopesAndRespectsOverride() = runTest {
        seed(shot)
        val single = File(root, "episode.fcpxml")
        val all = File(root, "project.fcpxml")
        repo.exportEpisodeFcpXmlBundle(project.id, episode.id, single)
        repo.exportProjectFcpXmlBundle(project.id, all)
        listOf(single, all).forEach { assertTrue(it.readText().contains("width=\"720\" height=\"1280\"")) }
        repo.exportEpisodeFcpXmlBundle(project.id, episode.id, single, FcpXmlExportOptions(width = 1920, height = 800))
        assertTrue(single.readText().contains("width=\"1920\" height=\"800\""))
    }
}
