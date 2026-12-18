package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LargeProjectDaoProjectionTest {

    private lateinit var context: Context
    private lateinit var db: DramaDatabase
    private lateinit var dao: DramaDao

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DramaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.dramaDao()
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun oversizedChapterRoundTripsAcrossByteBoundariesAndTargetedUpdates() = runTest {
        val project = makeProject("large", "长章", 1L).copy(aspectRatio = "21:9")
        val source = "章🌕句".repeat(310_000)
        val export = "/tmp/comic.png"
        val episode = makeEpisode("long", project.id, 2, "第二章").copy(
            sourceNovelText = source, exportedComicPath = export, exportedAt = 99L)
        dao.upsertProject(project)
        dao.upsertEpisode(episode)
        assertEquals(listOf(episode.id), dao.episodeIdsAtNumber(project.id, 2))
        assertTrue(dao.episodeIdsAtNumber("other", 2).isEmpty())
        assertTrue(checkNotNull(dao.getEpisodeReadRow(episode.id)).episode.sourceNovelText.isEmpty())
        assertTrue(dao.matchesImportedChapter(episode.id, project.id, 2, episode.title, source))
        assertFalse(dao.matchesImportedChapter(episode.id, project.id, 2, episode.title, source.dropLast(1) + "尾"))
        val index = dao.getEpisodeIndex(project.id).single()
        assertEquals(930_000, index.sourceCodePoints)
        val clip = makeShot("clip", project.id, episode.id, 1, ShotStatus.COMPLETED)
        dao.upsertShot(clip.copy(updatedAt = 100L))
        assertEquals("", dao.getEpisodeIndex(project.id).single().exportedComicPath)
        dao.upsertShot(clip.copy(updatedAt = 90L, keyframeLocalPath = export))
        assertEquals("", dao.getEpisodeIndex(project.id).single().exportedComicPath)
        dao.upsertShot(clip.copy(updatedAt = 90L))
        assertEquals(export, dao.getEpisodeIndex(project.id).single().exportedComicPath)
        assertEquals(episode, dao.observeEpisodes(project.id).first().single())
        assertEquals(1, dao.updateProjectVisualStyle(project.id, "新风格", 10L))
        assertEquals(project.copy(visualStyle = "新风格", updatedAt = 10L), dao.getProject(project.id))
        assertEquals(1, dao.updateEpisodeMemory(episode.id, "前情"))
        assertEquals(episode.copy(storyMemorySummary = "前情"), dao.getEpisode(episode.id))
        dao.deleteEpisodeCascade(episode.id)
        dao.deleteProject(project.id)
        assertEquals(0, dao.updateEpisodeMemory(episode.id, "已删除"))
        assertEquals(0, dao.updateProjectVisualStyle(project.id, "已删除", 11L))
        assertTrue(dao.getProjectEpisodes(project.id).isEmpty())
    }

    @Test
    fun adaptationRequiresAShotBelongingToTheCurrentChapterAndProject() = runTest {
        dao.upsertProject(makeProject("p", "漫画", 1L))
        dao.upsertProject(makeProject("other", "其他漫画", 2L))
        dao.upsertEpisode(makeEpisode("ep", "p", 1, "第一章").copy(exportedComicPath = "/tmp/old.png"))
        assertFalse(dao.hasAdaptedEpisode("p", "ep"))
        assertTrue(dao.getAdaptedEpisodeIds("p").isEmpty())
        dao.upsertShot(makeShot("s", "p", "ep", 1, ShotStatus.DRAFT))
        assertTrue(dao.hasAdaptedEpisode("p", "ep"))
        assertEquals(listOf("ep"), dao.getAdaptedEpisodeIds("p"))
        dao.upsertEpisode(makeEpisode("ep", "other", 1, "第一章"))
        for (projectId in listOf("p", "other")) {
            assertFalse(dao.hasAdaptedEpisode(projectId, "ep"))
            assertTrue(dao.getAdaptedEpisodeIds(projectId).isEmpty())
        }
    }

    @Test
    fun multiProjectAndEpisodeProgressAggregation_andEpisodeShotOrdering_areExact() = runTest {
        // Insert 3 projects: proj-1 (multi-episode mixed states), proj-2 (single episode), proj-3 (no shots)
        dao.upsertProject(makeProject("proj-1", "霓虹暗涌", 3000L))
        dao.upsertProject(makeProject("proj-2", "古剑问道", 2000L))
        dao.upsertProject(makeProject("proj-3", "空项目无分镜", 1000L))

        dao.upsertEpisodes(
            listOf(
                makeEpisode("ep-1-1", "proj-1", 1, "第一章"),
                makeEpisode("ep-1-2", "proj-1", 2, "第二章"),
                makeEpisode("ep-1-3", "proj-1", 3, "第三章空镜"),
                makeEpisode("ep-2-1", "proj-2", 1, "序章")
            )
        )

        // Intentionally insert shots out of shotIndex order to verify ORDER BY shotIndex ASC
        dao.upsertShots(
            listOf(
                // proj-1 / ep-1-1: 5 shots total -> 2 completed with keyframe, 1 completed without, 1 failed, 1 draft
                makeShot("s-1-1-4", "proj-1", "ep-1-1", 4, ShotStatus.DRAFT),
                makeShot("s-1-1-2", "proj-1", "ep-1-1", 2, ShotStatus.COMPLETED, "/tmp/k2.png"),
                makeShot("s-1-1-5", "proj-1", "ep-1-1", 5, ShotStatus.FAILED),
                makeShot("s-1-1-1", "proj-1", "ep-1-1", 1, ShotStatus.COMPLETED, "/tmp/k1.png"),
                makeShot("s-1-1-3", "proj-1", "ep-1-1", 3, ShotStatus.COMPLETED),

                // proj-1 / ep-1-2: 4 shots total -> 1 completed with keyframe, 1 completed with blank path, 2 failed
                makeShot("s-1-2-3", "proj-1", "ep-1-2", 3, ShotStatus.FAILED),
                makeShot("s-1-2-1", "proj-1", "ep-1-2", 1, ShotStatus.COMPLETED, "/tmp/k3.png"),
                makeShot("s-1-2-4", "proj-1", "ep-1-2", 4, ShotStatus.FAILED),
                makeShot("s-1-2-2", "proj-1", "ep-1-2", 2, ShotStatus.COMPLETED),

                // proj-2 / ep-2-1: 3 shots total -> 1 completed with keyframe, 0 failed, 2 draft/rendering
                makeShot("s-2-1-2", "proj-2", "ep-2-1", 2, ShotStatus.DRAFT),
                makeShot("s-2-1-1", "proj-2", "ep-2-1", 1, ShotStatus.COMPLETED, "/tmp/k4.png"),
                makeShot("s-2-1-3", "proj-2", "ep-2-1", 3, ShotStatus.POLLING)
            )
        )

        // 1. Verify observeEpisodeShots returns strictly sorted shots by shotIndex ASC
        val ep11Shots = dao.observeEpisodeShots("ep-1-1").first()
        assertEquals(5, dao.episodeShotCount("ep-1-1"))
        assertEquals(listOf(1, 2, 3, 4, 5), ep11Shots.map { it.shotIndex })
        assertEquals(
            listOf("s-1-1-1", "s-1-1-2", "s-1-1-3", "s-1-1-4", "s-1-1-5"),
            ep11Shots.map { it.id }
        )

        val ep12Shots = dao.observeEpisodeShots("ep-1-2").first()
        assertEquals(listOf(1, 2, 3, 4), ep12Shots.map { it.shotIndex })

        // 2. Verify observeProjectEpisodeProgress & getProjectEpisodeProgress for proj-1
        val expectedProj1Episodes = mapOf(
            "ep-1-1" to EpisodeShotProgressRow(
                episodeId = "ep-1-1",
                totalShots = 5,
                completedShots = 2,
                failedShots = 1
            ),
            "ep-1-2" to EpisodeShotProgressRow(
                episodeId = "ep-1-2",
                totalShots = 4,
                completedShots = 1,
                failedShots = 2
            )
        )
        val observedProj1Progress = dao.observeProjectEpisodeProgress("proj-1").first().associateBy { it.episodeId }
        val suspendedProj1Progress = dao.getProjectEpisodeProgress("proj-1").associateBy { it.episodeId }
        assertEquals(expectedProj1Episodes, observedProj1Progress)
        assertEquals(expectedProj1Episodes, suspendedProj1Progress)

        // 3. Verify observeProjectEpisodeProgress & getProjectEpisodeProgress for proj-2
        val expectedProj2Episodes = mapOf(
            "ep-2-1" to EpisodeShotProgressRow(
                episodeId = "ep-2-1",
                totalShots = 3,
                completedShots = 1,
                failedShots = 0
            )
        )
        assertEquals(
            expectedProj2Episodes,
            dao.observeProjectEpisodeProgress("proj-2").first().associateBy { it.episodeId }
        )
        assertEquals(
            expectedProj2Episodes,
            dao.getProjectEpisodeProgress("proj-2").associateBy { it.episodeId }
        )

        // 4. Verify observeAllProjectShotProgress aggregates across all projects with shots (proj-3 excluded)
        val allProjectProgress = dao.observeAllProjectShotProgress().first().associateBy { it.projectId }
        assertEquals(
            mapOf(
                "proj-1" to ProjectShotProgressRow(
                    projectId = "proj-1",
                    totalShots = 9,
                    completedShots = 3,
                    failedShots = 3
                ),
                "proj-2" to ProjectShotProgressRow(
                    projectId = "proj-2",
                    totalShots = 3,
                    completedShots = 1,
                    failedShots = 0
                )
            ),
            allProjectProgress
        )

        // 5. Verify project with zero shots and episode with zero shots safely return empty lists
        assertTrue(dao.observeEpisodeShots("ep-1-3").first().isEmpty())
        assertTrue(dao.observeProjectEpisodeProgress("proj-3").first().isEmpty())
        assertTrue(dao.getProjectEpisodeProgress("proj-3").isEmpty())
    }

    @Test
    fun emptyDatabase_returnsEmptyListsSafely() = runTest {
        assertTrue(dao.observeEpisodeShots("non-existent-ep").first().isEmpty())
        assertTrue(dao.observeProjectEpisodeProgress("non-existent-proj").first().isEmpty())
        assertTrue(dao.getProjectEpisodeProgress("non-existent-proj").isEmpty())
        assertTrue(dao.observeAllProjectShotProgress().first().isEmpty())
    }

    private fun makeProject(id: String, title: String, updatedAt: Long): DramaProjectEntity =
        DramaProjectEntity(
            id = id,
            title = title,
            genreName = DramaGenre.AI_COMIC.name,
            logline = "测试梗概",
            visualStyle = "电影级质感",
            aspectRatio = "9:16",
            defaultProviderId = "demo",
            coverColorStart = 0xFF1A1A2EL,
            coverColorEnd = 0xFF16213EL,
            updatedAt = updatedAt
        )

    private fun makeEpisode(id: String, projectId: String, number: Int, title: String): EpisodeEntity =
        EpisodeEntity(
            id = id,
            projectId = projectId,
            episodeNumber = number,
            title = title,
            synopsis = "章节简介",
            hookEnding = "悬念结尾",
            exportedComicPath = "",
            exportedAt = 0L
        )

    private fun makeShot(
        id: String,
        projectId: String,
        episodeId: String,
        shotIndex: Int,
        status: ShotStatus,
        keyframeLocalPath: String = ""
    ): StoryboardShotEntity =
        StoryboardShotEntity(
            id = id,
            episodeId = episodeId,
            projectId = projectId,
            shotIndex = shotIndex,
            scaleName = ShotScale.MS.name,
            characterIdsJson = "[]",
            visualPrompt = "镜头画面提示词 $shotIndex",
            dialogue = "台词 $shotIndex",
            emotionMood = "紧张",
            providerId = "demo",
            modelName = "demo-v1",
            statusName = status.name,
            progressPercent = if (status == ShotStatus.COMPLETED) 100 else 0,
            keyframeLocalPath = keyframeLocalPath,
            remoteTaskId = "",
            errorMessage = if (status == ShotStatus.FAILED) "生成失败" else "",
            updatedAt = 1000L + shotIndex
        )
}
