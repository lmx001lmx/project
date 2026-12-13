package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EpisodeSnapshotStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(maxSnapshotsPerEpisode: Int = 5): Pair<EpisodeSnapshotStore, File> {
        val dir = File(tempFolder.root, "episode_snapshots")
        return EpisodeSnapshotStore(dir, maxSnapshotsPerEpisode) to dir
    }

    private fun buildRichShot(
        id: String,
        episodeId: String = "ep_1",
        projectId: String = "proj_1",
        shotIndex: Int = 1,
        durationSeconds: Int = 6
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = episodeId,
        projectId = projectId,
        shotIndex = shotIndex,
        scale = ShotScale.ECU,
        cameraMovement = CameraMovement.ORBIT,
        characterIds = listOf("char_hero", "char_rival"),
        visualPrompt = "暴雨霓虹天台，主角缓缓转身，雨滴在镜头前定格",
        dialogue = "你以为这场游戏真的结束了吗？",
        emotionMood = "冷峻压迫",
        durationSeconds = durationSeconds,
        firstFrameUrl = "https://cdn.example.com/frames/$id-first.png",
        lastFrameUrl = "https://cdn.example.com/frames/$id-last.png",
        providerId = "seedance_v2",
        modelName = "seedance-2.0-pro",
        status = ShotStatus.COMPLETED,
        progressPercent = 100,
        remoteTaskId = "task_$id",
        remoteVideoUrl = "https://cdn.example.com/videos/$id.mp4",
        localVideoPath = "/storage/emulated/0/drama/videos/$id.mp4",
        errorMessage = "",
        updatedAt = 1733800000123L + shotIndex,
        sceneId = "scene_rooftop_rain",
        keyframeLocalPath = "/storage/emulated/0/drama/keyframes/$id.jpg",
        localAudioPath = "/storage/emulated/0/drama/audio/$id.wav",
        audioDurationMs = 5420L,
        lipSyncedVideoPath = "/storage/emulated/0/drama/lipsync/$id.mp4",
        remotePollEndpoint = "https://api.example.com/v1/tasks/task_$id",
        sfxCue = "thunder_crack_heavy",
        transitionType = "crossfade",
        trimStartMs = 350L,
        trimEndMs = 5100L,
        audioOffsetMs = 180L,
        narration = "那一夜，整座城市的霓虹都在为他的归来颤抖。"
    )

    @Test
    fun `saveSnapshot and restoreShots preserve every StoryboardShot field losslessly`() = runBlocking {
        val (store, dir) = newStore()
        val shot1 = buildRichShot(id = "shot_1", shotIndex = 1, durationSeconds = 6)
        val shot2 = buildRichShot(id = "shot_2", shotIndex = 2, durationSeconds = 4).copy(
            scale = ShotScale.OTS,
            cameraMovement = CameraMovement.PAN_UP,
            characterIds = listOf("char_rival"),
            status = ShotStatus.FAILED,
            progressPercent = 42,
            errorMessage = "云端超时，请重试",
            transitionType = "dip_to_black",
            sfxCue = "heartbeat_low",
            trimStartMs = 0L,
            trimEndMs = 3800L,
            audioOffsetMs = -120L,
            narration = "下一秒，命运的齿轮彻底逆转。"
        )

        val saved = store.saveSnapshot(
            projectId = "proj_1",
            episodeId = "ep_1",
            label = "导演精修 v1",
            shots = listOf(shot1, shot2)
        )

        assertEquals("proj_1", saved.projectId)
        assertEquals("ep_1", saved.episodeId)
        assertEquals("导演精修 v1", saved.label)
        assertEquals(2, saved.shotCount)
        assertEquals(10, saved.totalDurationSeconds)
        assertEquals(2, saved.shots.size)

        val fetched = store.getSnapshot("ep_1", saved.id)
        assertNotNull(fetched)
        assertEquals(saved, fetched)

        val restored = store.restoreShots("ep_1", saved.id)
        assertNotNull(restored)
        assertEquals(listOf(shot1, shot2), restored)

        // 确认按章节隔离落盘且无残留 .tmp 文件
        val snapshotFile = File(dir, "snapshot_ep_1.json")
        assertTrue(snapshotFile.exists())
        assertFalse(File(dir, "snapshot_ep_1.json.tmp").exists())
    }

    @Test
    fun `saveSnapshot evicts oldest snapshots beyond maxSnapshotsPerEpisode and lists descending`() = runBlocking {
        val (store, _) = newStore(maxSnapshotsPerEpisode = 5)
        val created = mutableListOf<EpisodeSnapshot>()

        for (version in 1..7) {
            val shot = buildRichShot(
                id = "shot_v$version",
                episodeId = "ep_trim",
                projectId = "proj_1",
                shotIndex = version,
                durationSeconds = version
            )
            created += store.saveSnapshot(
                projectId = "proj_1",
                episodeId = "ep_trim",
                label = "版本 #$version",
                shots = listOf(shot)
            )
        }

        val listed = store.listSnapshots("ep_trim")
        assertEquals(5, listed.size)
        // 应仅保留最新 5 版（版本 7 -> 3），并按 createdAt DESC 倒序排列
        assertEquals(
            listOf("版本 #7", "版本 #6", "版本 #5", "版本 #4", "版本 #3"),
            listed.map { it.label }
        )
        assertTrue(listed.zipWithNext().all { (newer, older) -> newer.createdAt > older.createdAt })

        // 最旧的 2 个版本已被淘汰
        assertNull(store.getSnapshot("ep_trim", created[0].id))
        assertNull(store.getSnapshot("ep_trim", created[1].id))
        assertNull(store.restoreShots("ep_trim", created[0].id))

        // 最新版本可无损还原
        val latestRestored = store.restoreShots("ep_trim", created.last().id)
        assertNotNull(latestRestored)
        assertEquals("shot_v7", latestRestored!!.single().id)
    }

    @Test
    fun `deleteSnapshot and cascade delete for episode and project work cleanly`() = runBlocking {
        val (store, dir) = newStore()

        val ep1SnapA = store.saveSnapshot(
            projectId = "proj_1",
            episodeId = "ep_1",
            label = "ep1-A",
            shots = listOf(buildRichShot("s1", episodeId = "ep_1", projectId = "proj_1"))
        )
        val ep1SnapB = store.saveSnapshot(
            projectId = "proj_1",
            episodeId = "ep_1",
            label = "ep1-B",
            shots = listOf(buildRichShot("s2", episodeId = "ep_1", projectId = "proj_1"))
        )
        store.saveSnapshot(
            projectId = "proj_1",
            episodeId = "ep_2",
            label = "ep2-A",
            shots = listOf(buildRichShot("s3", episodeId = "ep_2", projectId = "proj_1"))
        )
        val proj2Snap = store.saveSnapshot(
            projectId = "proj_2",
            episodeId = "ep_3",
            label = "proj2-ep3-A",
            shots = listOf(buildRichShot("s4", episodeId = "ep_3", projectId = "proj_2"))
        )

        // 删除单条快照
        assertTrue(store.deleteSnapshot("ep_1", ep1SnapA.id))
        assertFalse(store.deleteSnapshot("ep_1", ep1SnapA.id))
        assertFalse(store.deleteSnapshot("ep_1", "missing_id"))
        assertEquals(listOf(ep1SnapB.id), store.listSnapshots("ep_1").map { it.id })

        // 按章节级联删除
        store.deleteSnapshotsForEpisode("ep_1")
        assertTrue(store.listSnapshots("ep_1").isEmpty())
        assertFalse(File(dir, "snapshot_ep_1.json").exists())
        assertEquals(1, store.listSnapshots("ep_2").size)

        // 按项目级联删除（仅清理 proj_1，保留 proj_2）
        store.deleteSnapshotsForProject("proj_1")
        assertTrue(store.listSnapshots("ep_2").isEmpty())
        assertFalse(File(dir, "snapshot_ep_2.json").exists())
        assertEquals(listOf(proj2Snap.id), store.listSnapshots("ep_3").map { it.id })
        assertTrue(File(dir, "snapshot_ep_3.json").exists())
    }

    @Test
    fun `corrupt json file degrades safely to empty list and recovers on save`() = runBlocking {
        val (store, dir) = newStore()
        dir.mkdirs()
        val corruptFile = File(dir, "snapshot_ep_broken.json")
        corruptFile.writeText("{ broken json [ not valid", Charsets.UTF_8)

        assertTrue(store.listSnapshots("ep_broken").isEmpty())
        assertTrue(runCatching { store.snapshotsForReferences("proj_1", "ep_broken") }.isFailure)
        assertTrue(store.snapshotsForReferences("proj_1", "ep_missing").isEmpty())
        assertNull(store.getSnapshot("ep_broken", "any_id"))
        assertNull(store.restoreShots("ep_broken", "any_id"))
        assertFalse(store.deleteSnapshot("ep_broken", "any_id"))
        assertTrue(EpisodeSnapshotStore.parseSnapshotsJson("invalid json").isEmpty())

        // 损坏状态下继续保存快照，应原子覆盖并恢复可用
        val recovered = store.saveSnapshot(
            projectId = "proj_1",
            episodeId = "ep_broken",
            label = "灾难恢复快照",
            shots = listOf(buildRichShot("shot_recovered", episodeId = "ep_broken", projectId = "proj_1"))
        )
        assertEquals(listOf(recovered.id), store.listSnapshots("ep_broken").map { it.id })
        assertEquals("shot_recovered", store.restoreShots("ep_broken", recovered.id)?.single()?.id)
    }

    @Test
    fun `legacy snapshot json missing newer fields deserializes with defaults`() = runBlocking {
        val (store, dir) = newStore()
        dir.mkdirs()
        val legacyJson = """
            [
              {
                "id": "snap_legacy",
                "projectId": "proj_legacy",
                "episodeId": "ep_legacy",
                "label": "旧版快照",
                "shotCount": 1,
                "totalDurationSeconds": 5,
                "createdAt": 1700000000000,
                "shots": [
                  {
                    "id": "shot_old_1",
                    "episodeId": "ep_legacy",
                    "projectId": "proj_legacy",
                    "shotIndex": 1,
                    "visualPrompt": "老版本镜头描述",
                    "dialogue": "老版本台词"
                  }
                ]
              }
            ]
        """.trimIndent()
        File(dir, "snapshot_ep_legacy.json").writeText(legacyJson, Charsets.UTF_8)

        val restored = store.restoreShots("ep_legacy", "snap_legacy")
        assertNotNull(restored)
        val shot = restored!!.single()
        assertEquals("shot_old_1", shot.id)
        assertEquals("老版本镜头描述", shot.visualPrompt)
        assertEquals("老版本台词", shot.dialogue)
        assertEquals(ShotScale.MS, shot.scale)
        assertEquals(CameraMovement.PUSH_IN, shot.cameraMovement)
        assertEquals(ShotStatus.DRAFT, shot.status)
        assertEquals("cut", shot.transitionType)
        assertEquals("", shot.narration)
        assertEquals("", shot.sfxCue)
        assertEquals(0L, shot.audioDurationMs)
        assertEquals(0L, shot.audioOffsetMs)
        assertEquals(0L, shot.trimStartMs)
        assertEquals(0L, shot.trimEndMs)
    }

    @Test
    fun `concurrent saveSnapshot calls preserve thread safety and retention limit`() = runBlocking {
        val (store, _) = newStore(maxSnapshotsPerEpisode = 5)

        val saved = (1..12).map { idx ->
            async {
                store.saveSnapshot(
                    projectId = "proj_concurrent",
                    episodeId = "ep_concurrent",
                    label = "并发快照 #$idx",
                    shots = listOf(buildRichShot("shot_$idx", episodeId = "ep_concurrent", projectId = "proj_concurrent"))
                )
            }
        }.awaitAll()

        assertEquals(12, saved.size)
        val listed = store.listSnapshots("ep_concurrent")
        assertEquals(5, listed.size)
        assertTrue(listed.zipWithNext().all { (newer, older) -> newer.createdAt > older.createdAt })
    }
}
