package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SerialContinuationDirectorTest {

    private lateinit var server: MockWebServer
    private lateinit var generator: LlmScriptGenerator
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient())).apply {
            defaultBudgetGate = { _, _ -> }
        }
        tempDir = Files.createTempDirectory("serial_director_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun sampleProject(): DramaProject = DramaProject(
        id = "proj_serial_1",
        title = "暴雨夜的王牌继承人",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "被逐出家门的隐世继承人在暴雨夜亮出黑金权限",
        defaultProviderId = "local_demo"
    )

    private fun sampleCharacters(): List<CharacterAsset> = listOf(
        CharacterAsset(
            id = "char_lead_1",
            projectId = "proj_serial_1",
            name = "沈砚舟",
            roleTag = "男主",
            appearancePrompt = "28岁冷峻总裁，剑眉星目",
            wardrobePrompt = "黑色高定西装",
            outfitState = "左袖口沾染雨水与血迹，胸口别着黑金徽章"
        ),
        CharacterAsset(
            id = "char_foil_2",
            projectId = "proj_serial_1",
            name = "顾明轩",
            roleTag = "反派",
            appearancePrompt = "29岁嚣张豪门公子",
            wardrobePrompt = "酒红丝绒西装",
            outfitState = "领带歪斜，神色惊惶"
        )
    )

    private fun sampleScenes(): List<SceneAsset> = listOf(
        SceneAsset(
            id = "scene_rooftop_1",
            projectId = "proj_serial_1",
            name = "顶层停机坪",
            environmentPrompt = "暴雨夜摩天大楼顶层停机坪，探照灯刺破雨幕",
            lightingStyle = "冷青暴雨霓虹与金色警报灯"
        ),
        SceneAsset(
            id = "scene_hall_2",
            projectId = "proj_serial_1",
            name = "董事局密室",
            environmentPrompt = "黑曜石长桌议事厅，全息投影屏幕闪烁",
            lightingStyle = "高对比暖金顶光"
        )
    )

    @Test
    fun `offline continuation increments episode number inherits hookEnding and reuses asset ids`() = runTest {
        val project = sampleProject()
        val characters = sampleCharacters()
        val scenes = sampleScenes()
        val prevEpisodes = listOf(
            Episode(
                id = "ep_1",
                projectId = project.id,
                episodeNumber = 1,
                title = "第1集：暴雨退婚",
                synopsis = "沈砚舟当众被撕毁婚约",
                hookEnding = "黑卡骤然亮起天穹集团最高权限",
                storyMemorySummary = "第1集：沈砚舟被顾明轩当众羞辱，亮出黑卡震慑全场。"
            ),
            Episode(
                id = "ep_2",
                projectId = project.id,
                episodeNumber = 2,
                title = "第2集：董事局逼宫",
                synopsis = "顾明轩试图封锁顶层停机坪",
                hookEnding = "神秘直升机降落，舱门缓缓开启……",
                storyMemorySummary = "第2集：顾明轩封锁停机坪失败，神秘援军降临。"
            )
        )
        val lastShot = StoryboardShot(
            id = "shot_ep2_last",
            episodeId = "ep_2",
            projectId = project.id,
            shotIndex = 4,
            scale = ShotScale.WS,
            cameraMovement = CameraMovement.PULL_OUT,
            visualPrompt = "探照灯刺破暴雨，直升机气浪吹起沈砚舟风衣",
            dialogue = "「真正的主事人，已经到了。」"
        )

        val result = generator.generateNextEpisodeContinuation(
            config = LlmModelConfig(apiKey = ""),
            project = project,
            previousEpisodes = prevEpisodes,
            characters = characters,
            scenes = scenes,
            previousLastShot = lastShot
        )

        assertFalse(result.usedRemoteLlm)
        assertEquals(3, result.episode.episodeNumber)
        assertEquals(project.id, result.episode.projectId)
        assertTrue(result.episode.synopsis.contains("神秘直升机降落"))
        assertTrue(result.storyMemorySummary.contains("第3章") || result.storyMemorySummary.contains("第3集"))
        assertEquals(result.storyMemorySummary, result.episode.storyMemorySummary)

        assertEquals(4, result.shots.size)
        assertTrue(result.shots.first().visualPrompt.contains("神秘直升机降落"))
        val validCharIds = characters.map { it.id }.toSet()
        val validSceneIds = scenes.map { it.id }.toSet()
        assertTrue(result.shots.all { shot ->
            shot.episodeId == result.episode.id &&
                shot.projectId == project.id &&
                shot.characterIds.isNotEmpty() &&
                shot.characterIds.all { it in validCharIds } &&
                shot.sceneId in validSceneIds
        })
    }

    @Test
    fun `remote MockWebServer continuation injects memory and outfitState and parses response`() = runTest {
        val mockReply = """
            ```json
            {
              "storyMemorySummary": "第3集更新：沈砚舟凭黑金徽章接管董事局，顾明轩被当场撤职并发现幕后另有黑手。",
              "characters": [
                {
                  "name": "沈砚舟",
                  "roleTag": "男主"
                }
              ],
              "scenes": [
                {
                  "name": "董事局密室"
                }
              ],
              "episodes": [
                {
                  "episodeNumber": 3,
                  "title": "第3集：徽章归位，全员跪迎",
                  "synopsis": "沈砚舟带着雨水与血迹步入董事局密室，当众接管最高控制权。",
                  "hookEnding": "加密终端突然弹出父亲失踪前的最后一段录像……",
                  "shots": [
                    {
                      "scale": "ECU",
                      "camera": "PUSH_IN",
                      "characterName": "沈砚舟",
                      "sceneName": "董事局密室",
                      "visualPrompt": "沈砚舟袖口仍带着雨水与血迹，将黑金徽章重重拍在黑曜石长桌上",
                      "dialogue": "「现在，谁赞成，谁反对？」",
                      "emotionMood": "强压迫反转",
                      "durationSeconds": 5
                    },
                    {
                      "scale": "CU",
                      "camera": "ORBIT",
                      "characterName": "顾明轩",
                      "sceneName": "董事局密室",
                      "visualPrompt": "顾明轩领带歪斜跌坐椅中，瞳孔地震看着大屏幕股权变更",
                      "dialogue": "「这不可能……董事局印章怎么会在你手上！」",
                      "emotionMood": "崩溃震惊",
                      "durationSeconds": 5
                    }
                  ]
                }
              ]
            }
            ```
        """.trimIndent()

        val wrappedChatResponse = """
            {
              "id": "chatcmpl-serial-003",
              "choices": [
                {
                  "index": 0,
                  "message": {
                    "role": "assistant",
                    "content": ${kotlinx.serialization.json.JsonPrimitive(mockReply)}
                  }
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrappedChatResponse))

        val project = sampleProject()
        val characters = sampleCharacters()
        val scenes = sampleScenes()
        val prevEpisodes = listOf(
            Episode(
                id = "ep_2",
                projectId = project.id,
                episodeNumber = 2,
                title = "第2集：董事局逼宫",
                synopsis = "顾明轩强行召开紧急董事会",
                hookEnding = "大门被一脚踹开，沈砚舟逆光现身",
                storyMemorySummary = "第2集累计记忆：沈砚舟已拿到父亲遗留的黑金徽章。"
            )
        )
        val prevLastShot = StoryboardShot(
            id = "shot_prev_last",
            episodeId = "ep_2",
            projectId = project.id,
            shotIndex = 4,
            visualPrompt = "大门被踹开，暴雨倾盆涌入走廊",
            dialogue = "「这场董事会，我准许你们散了吗？」"
        )

        val result = generator.generateNextEpisodeContinuation(
            config = LlmModelConfig(
                baseUrl = server.url("/v1").toString(),
                modelName = "deepseek-chat",
                apiKey = "sk-test-serial-key"
            ),
            project = project,
            previousEpisodes = prevEpisodes,
            characters = characters,
            scenes = scenes,
            previousLastShot = prevLastShot
        )

        val recorded = server.takeRequest()
        val requestBody = recorded.body.readUtf8()
        assertEquals("/v1/chat/completions", recorded.path)
        assertTrue(requestBody.contains("沈砚舟已拿到父亲遗留的黑金徽章"))
        assertTrue(requestBody.contains("左袖口沾染雨水与血迹，胸口别着黑金徽章"))
        assertTrue(requestBody.contains("大门被一脚踹开，沈砚舟逆光现身"))
        assertTrue(requestBody.contains("这场董事会，我准许你们散了吗"))

        assertTrue(result.usedRemoteLlm)
        assertEquals(3, result.episode.episodeNumber)
        assertEquals("第3集：徽章归位，全员跪迎", result.episode.title)
        assertEquals("加密终端突然弹出父亲失踪前的最后一段录像……", result.episode.hookEnding)
        assertTrue(result.storyMemorySummary.contains("顾明轩被当场撤职"))
        assertEquals(2, result.shots.size)
        assertEquals(listOf("char_lead_1"), result.shots[0].characterIds)
        assertEquals("scene_hall_2", result.shots[0].sceneId)
        assertEquals(listOf("char_foil_2"), result.shots[1].characterIds)
    }

    @Test
    fun `produceMultipleEpisodesEndToEnd isolates failed episode and aggregates report`() = runTest {
        val director = AutoEpisodeDirector()

        val validVideo1 = File(tempDir, "ep1_s1.mp4").apply { writeBytes(ByteArray(32) { 1 }) }
        val validVideo2 = File(tempDir, "ep1_s2.mp4").apply { writeBytes(ByteArray(32) { 2 }) }
        val validAudio1 = File(tempDir, "ep1_s1.wav").apply { writeBytes(ByteArray(16) { 3 }) }
        val validKf1 = File(tempDir, "ep1_s1.png").apply { writeBytes(ByteArray(16) { 4 }) }

        val ep1Shots = listOf(
            StoryboardShot(
                id = "ep1_s1",
                episodeId = "ep_1",
                projectId = "proj_1",
                shotIndex = 1,
                visualPrompt = "第一集第一镜",
                dialogue = "台词1"
            ),
            StoryboardShot(
                id = "ep1_s2",
                episodeId = "ep_1",
                projectId = "proj_1",
                shotIndex = 2,
                visualPrompt = "第一集第二镜",
                dialogue = "台词2"
            )
        )
        val shotState = ep1Shots.associateBy { it.id }.toMutableMap()

        val report = director.produceMultipleEpisodesEndToEnd(
            episodeIds = listOf("ep_1", "ep_2"),
            loadShots = { epId ->
                if (epId == "ep_2") {
                    throw IllegalStateException("第2集分镜数据损坏")
                }
                shotState.values.toList()
            },
            generateAudio = { shotId ->
                val updated = shotState.getValue(shotId).copy(localAudioPath = validAudio1.absolutePath)
                shotState[shotId] = updated
                Result.success(updated)
            },
            generateKeyframe = { shotId ->
                val updated = shotState.getValue(shotId).copy(keyframeLocalPath = validKf1.absolutePath)
                shotState[shotId] = updated
                Result.success(updated)
            },
            extractPrevTailFrame = { shotId ->
                val updated = shotState.getValue(shotId).copy(keyframeLocalPath = validKf1.absolutePath)
                shotState[shotId] = updated
                Result.success(updated)
            },
            generateVideo = { shotId, _ ->
                val videoFile = if (shotId == "ep1_s1") validVideo1 else validVideo2
                val updated = shotState.getValue(shotId).copy(
                    localVideoPath = videoFile.absolutePath,
                    status = ShotStatus.COMPLETED
                )
                shotState[shotId] = updated
                Result.success(updated)
            },
            assembleEpisode = { epId, _, _, _ ->
                Result.success(File(tempDir, "${epId}_final.mp4").absolutePath)
            }
        )

        assertEquals(2, report.totalEpisodes)
        assertEquals(1, report.succeededEpisodes)
        assertEquals(1, report.failedEpisodes)
        assertEquals(2, report.totalShotsSucceeded)
        assertEquals(0, report.totalVideosFailed)
        assertEquals(2, report.episodeResults.size)

        val first = report.episodeResults[0]
        assertEquals("ep_1", first.episodeId)
        assertTrue(first.success)
        assertNotNull(first.summary)
        assertEquals(2, first.summary?.videosSucceeded)
        assertEquals("", first.errorMessage)

        val second = report.episodeResults[1]
        assertEquals("ep_2", second.episodeId)
        assertFalse(second.success)
        assertNull(second.summary)
        assertTrue(second.errorMessage.contains("第2集分镜数据损坏"))
    }

    @Test
    fun `produceMultipleEpisodesEndToEnd propagates CancellationException`() = runTest {
        val director = AutoEpisodeDirector()
        try {
            director.produceMultipleEpisodesEndToEnd(
                episodeIds = listOf("ep_1", "ep_2"),
                loadShots = { epId ->
                    if (epId == "ep_1") throw CancellationException("用户取消连载队列")
                    emptyList()
                },
                generateAudio = { Result.failure(IllegalStateException("unused")) },
                generateKeyframe = { Result.failure(IllegalStateException("unused")) },
                extractPrevTailFrame = { Result.failure(IllegalStateException("unused")) },
                generateVideo = { _, _ -> Result.failure(IllegalStateException("unused")) },
                assembleEpisode = { _, _, _, _ -> Result.failure(IllegalStateException("unused")) }
            )
            fail("Expected CancellationException to propagate")
        } catch (ce: CancellationException) {
            assertTrue(ce.message?.contains("用户取消连载队列") == true)
        }
    }
}
