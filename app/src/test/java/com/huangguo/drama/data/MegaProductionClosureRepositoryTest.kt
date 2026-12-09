package com.huangguo.drama.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.DramaDatabase
import com.huangguo.drama.data.local.ProductionProfilePreset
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
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoAspectRatio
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
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MegaProductionClosureRepositoryTest {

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
        testRootDir = File(context.cacheDir, "mega_closure_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        testRootDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun buildRepository(
        okHttpClient: OkHttpClient = OkHttpClient()
    ): DramaRepository {
        val exportsDir = File(testRootDir, "exports").apply { mkdirs() }
        val keyframesDir = File(testRootDir, "keyframes").apply { mkdirs() }
        val audioDir = File(testRootDir, "audio").apply { mkdirs() }
        val shotsDir = File(testRootDir, "shots").apply { mkdirs() }
        val theaterCacheDir = File(testRootDir, "theater_cache").apply { mkdirs() }
        val httpSupport = HttpAdapterSupport(okHttpClient)
        val configStore = SecureConfigStore(context)
        val synthesizer = LocalDramaVideoSynthesizer()

        val fakeAdapter = object : VideoModelAdapter {
            override val providerType: VideoProviderType = VideoProviderType.LOCAL_DEMO

            override suspend fun submitTask(
                config: VideoModelConfig,
                request: VideoGenerationRequest
            ): VideoTaskSubmission {
                val outFile = File(shotsDir, "fake_${request.shotId}_${System.nanoTime()}.mp4").apply {
                    writeBytes(ByteArray(128) { idx -> (idx + 7).toByte() })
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
                ConnectionTestResult(true, 200, "OK 120ms", 120L)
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

    private fun buildMinimalDocxBytes(paragraphs: List<String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            val body = paragraphs.joinToString("") { p ->
                val escaped = p.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                "<w:p><w:r><w:t>$escaped</w:t></w:r></w:p>"
            }
            val xml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>$body</w:body></w:document>""".trimIndent()
            zos.write(xml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun writeValidWavFile(target: File, durationMs: Long = 2000L): File {
        target.parentFile?.mkdirs()
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val bytesPerSample = bitsPerSample / 8
        val numSamples = ((sampleRate * durationMs) / 1000L).toInt().coerceAtLeast(160)
        val dataSize = numSamples * channels * bytesPerSample
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * bytesPerSample)
            putShort((channels * bytesPerSample).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        FileOutputStream(target).use { fos ->
            fos.write(header)
            fos.write(ByteArray(dataSize))
        }
        return target
    }

    @Test
    fun importNovelMarkdownAndDocxAsProject_createsProjectsAndEpisodes() = runTest {
        val repo = buildRepository()

        val mdNovel = """
            # 苍穹剑尊
            
            ## 第一章 暴雨夜觉醒
            林渊站在破庙屋檐下，冷笑道：「你们欠我的，今晚一并讨回。」
            
            ## 第二章 宗门大比
            次日清晨，林渊踏上演武场，一剑震慑全场。
        """.trimIndent()
        val mdProject = repo.importNovelMarkdownAsProject(
            rawText = mdNovel,
            defaultTitle = "苍穹剑尊",
            genre = DramaGenre.GOD_OF_WAR,
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            narratorVoiceId = "zh_male_narrator_warm"
        ).getOrThrow()
        assertEquals("苍穹剑尊", mdProject.title)
        assertEquals("16:9", mdProject.aspectRatio)
        assertEquals("zh_male_narrator_warm", mdProject.narratorVoiceId)
        val mdEpisodes = db.dramaDao().getProjectEpisodes(mdProject.id)
        assertTrue(mdEpisodes.size >= 2)

        val docxBytes = buildMinimalDocxBytes(
            listOf(
                "第一章 契约重逢",
                "沈清欢推开宴会厅大门，说道：「这纸婚约，我来撕。」",
                "第二章 逆风翻盘",
                "陆景深沉默片刻，低声道：「你终于回来了。」"
            )
        )
        val docxProject = repo.importNovelDocxAsProject(
            inputStream = ByteArrayInputStream(docxBytes),
            defaultTitle = "契约重逢录",
            genre = DramaGenre.DOMINEERING_CEO,
            aspectRatio = VideoAspectRatio.PORTRAIT_9_16.ratio
        ).getOrThrow()
        assertEquals("契约重逢录", docxProject.title)
        assertEquals("9:16", docxProject.aspectRatio)
        assertTrue(db.dramaDao().getProjectEpisodes(docxProject.id).size >= 2)
    }

    @Test
    fun duplicateShot_updateProjectMetadata_batchDeleteEpisodes_andStoryMemory() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("旧片名", DramaGenre.ANCIENT_MYSTERY, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)

        val updatedMeta = repo.updateProjectMetadata(
            projectId = project.id,
            title = "新片名·精装版",
            genre = DramaGenre.CYBER_SCI_FI,
            aspectRatio = VideoAspectRatio.CINEMA_21_9.ratio
        ).getOrThrow()
        assertEquals("新片名·精装版", updatedMeta.title)
        assertEquals(DramaGenre.CYBER_SCI_FI, updatedMeta.genre)
        assertEquals("21:9", updatedMeta.aspectRatio)

        val ep1 = Episode("ep_1", project.id, 1, "第一章", "梗概1")
        val ep2 = Episode("ep_2", project.id, 2, "第二章", "梗概2")
        val ep3 = Episode("ep_3", project.id, 3, "第三章", "梗概3")
        db.dramaDao().upsertEpisodes(listOf(ep1, ep2, ep3).map { it.toEntity() })

        val s1 = StoryboardShot("shot_1", ep1.id, project.id, 1, visualPrompt = "雨夜特写", dialogue = "走吧", status = ShotStatus.COMPLETED, localVideoPath = "/tmp/fake.mp4")
        val s2 = StoryboardShot("shot_2", ep1.id, project.id, 2, visualPrompt = "全景推进", dialogue = "快跑")
        db.dramaDao().upsertShots(listOf(s1, s2).map { it.toEntity() })

        val cloned = repo.duplicateStoryboardShot(s1.id).getOrThrow()
        assertNotEquals(s1.id, cloned.id)
        assertEquals(2, cloned.shotIndex)
        assertEquals(ShotStatus.DRAFT, cloned.status)
        assertEquals("", cloned.localVideoPath)
        assertEquals("雨夜特写", cloned.visualPrompt)
        val reordered = db.dramaDao().getEpisodeShots(ep1.id).sortedBy { it.shotIndex }
        assertEquals(listOf(1, 2, 3), reordered.map { it.shotIndex })

        val memEp = repo.updateEpisodeStoryMemory(ep3.id, "主角掌握了星舰核心密钥").getOrThrow()
        assertEquals("主角掌握了星舰核心密钥", memEp.storyMemorySummary)

        val deletedCount = repo.batchDeleteEpisodes(project.id, listOf(ep1.id, ep2.id)).getOrThrow()
        assertEquals(2, deletedCount)
        val remaining = db.dramaDao().getProjectEpisodes(project.id).sortedBy { it.episodeNumber }
        assertEquals(1, remaining.size)
        assertEquals(ep3.id, remaining.first().id)
        assertEquals(1, remaining.first().episodeNumber)
    }

    @Test
    fun deriveSceneVariant_characterIndex_andUnusedAssetsCleanup() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("资产测试", DramaGenre.GOD_OF_WAR, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val cUsed = CharacterAsset("char_used", project.id, "林渊", "男主", "黑发剑眉", "黑衣")
        val cUnused = CharacterAsset("char_unused", project.id, "路人甲", "龙套", "普通", "灰衣")
        db.dramaDao().upsertCharacters(listOf(cUsed, cUnused).map { it.toEntity() })

        val scBase = SceneAsset("scene_base", project.id, "天穹大厦天台", "高楼天台停机坪与玻璃幕墙", "晴日自然光")
        val scUnused = SceneAsset("scene_unused", project.id, "废弃仓库", "空旷铁皮屋", "暗调")
        db.dramaDao().upsertScene(scBase.toEntity())
        db.dramaDao().upsertScene(scUnused.toEntity())

        val variant = repo.deriveSceneVariant(project.id, scBase.id, "雨夜").getOrThrow()
        assertTrue(variant.name.contains("雨夜"))
        assertTrue(variant.environmentPrompt.contains("高楼天台停机坪"))
        assertTrue(variant.lightingStyle.contains("雨夜"))

        val ep1 = Episode("ep_idx_1", project.id, 1, "第一章", "梗概")
        val ep2 = Episode("ep_idx_2", project.id, 2, "第二章", "梗概")
        db.dramaDao().upsertEpisodes(listOf(ep1, ep2).map { it.toEntity() })
        db.dramaDao().upsertShots(
            listOf(
                StoryboardShot("sh_a", ep1.id, project.id, 1, characterIds = listOf(cUsed.id), sceneId = scBase.id, visualPrompt = "A", dialogue = "a"),
                StoryboardShot("sh_b", ep2.id, project.id, 1, characterIds = listOf(cUsed.id), sceneId = variant.id, visualPrompt = "B", dialogue = "b")
            ).map { it.toEntity() }
        )

        val index = repo.buildCharacterAppearanceIndex(project.id)
        assertEquals(listOf(1, 2) to 2, index[cUsed.id])
        assertNull(index[cUnused.id])

        val unused = repo.findUnusedProjectAssets(project.id)
        assertEquals(listOf(cUnused.id), unused.unusedCharacterIds)
        assertEquals(listOf(scUnused.id), unused.unusedSceneIds)

        val cleanedCount = repo.cleanupUnusedProjectAssets(project.id).getOrThrow()
        assertEquals(2, cleanedCount)
        assertEquals(1, db.dramaDao().getCharacters(project.id).size)
        assertEquals(2, db.dramaDao().getScenes(project.id).size)
    }

    @Test
    fun shotTakeHistory_bindLocalVideo_andRestoreTake() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("Take测试", DramaGenre.GOD_OF_WAR, "梗概", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_take", project.id, 1, "第一章", "梗概")
        db.dramaDao().upsertEpisode(ep.toEntity())
        val shot = StoryboardShot("shot_take_1", ep.id, project.id, 1, visualPrompt = "镜头1", dialogue = "台词1")
        db.dramaDao().upsertShot(shot.toEntity())

        val v1 = File(testRootDir, "v1.mp4").apply { writeBytes("VIDEO_V1_DATA".toByteArray()) }
        val v2 = File(testRootDir, "v2.mp4").apply { writeBytes("VIDEO_V2_DATA".toByteArray()) }

        val bound1 = repo.bindLocalShotVideo(shot.id, v1).getOrThrow()
        assertEquals(ShotStatus.COMPLETED, bound1.status)
        assertTrue(File(bound1.localVideoPath).exists())

        val bound2 = repo.bindLocalShotVideo(shot.id, v2).getOrThrow()
        assertEquals("VIDEO_V2_DATA", File(bound2.localVideoPath).readText())

        val takes = repo.listShotTakes(shot.id)
        assertEquals(1, takes.size)
        assertEquals("VIDEO_V1_DATA", File(takes.first().filePath).readText())

        val restored = repo.restoreShotTake(shot.id, takes.first().filePath).getOrThrow()
        assertEquals(ShotStatus.COMPLETED, restored.status)
        assertEquals("VIDEO_V1_DATA", File(restored.localVideoPath).readText())
        assertEquals(2, repo.listShotTakes(shot.id).size)
    }

    @Test
    fun glossaryNegativePrompt_promptPreview_novelFidelity_andAudioVideoSyncCalibration() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("忠实度测试", DramaGenre.ANCIENT_MYSTERY, "古装探案", "写实古装", VideoProviderType.LOCAL_DEMO.id)
        val c1 = CharacterAsset("c_lin", project.id, "林渊", "男主", "玄衣佩剑", "青衫")
        val c2 = CharacterAsset("c_su", project.id, "苏晚", "女主", "白衣温婉", "素裙")
        db.dramaDao().upsertCharacters(listOf(c1, c2).map { it.toEntity() })

        val ep = Episode(
            id = "ep_fid",
            projectId = project.id,
            episodeNumber = 1,
            title = "长夜破局",
            synopsis = "林渊与苏晚在古宅对峙",
            sourceNovelText = "林渊冷冷看着苏晚说道：「真相只有一个，你逃不掉的。」苏晚反驳道：「你太天真了。」"
        )
        db.dramaDao().upsertEpisode(ep.toEntity())

        val wav1 = writeValidWavFile(File(testRootDir, "sync_1.wav"), durationMs = 7200L)
        val shot = StoryboardShot(
            id = "shot_fid_1",
            episodeId = ep.id,
            projectId = project.id,
            shotIndex = 1,
            characterIds = listOf(c1.id),
            visualPrompt = "古宅大堂对峙",
            dialogue = "真相只有一个，你逃不掉的。",
            durationSeconds = 4,
            localAudioPath = wav1.absolutePath,
            audioDurationMs = 7200L
        )
        db.dramaDao().upsertShot(shot.toEntity())

        repo.saveProjectGlossary(
            project.id,
            ProjectGlossaryConfig(
                pronunciationMap = mapOf("单于" to "chan2 yu2", "重明" to "chong2 ming2"),
                customNegativePrompt = "现代汽车, 穿帮麦克风"
            )
        )
        val loadedGlossary = repo.getProjectGlossary(project.id)
        assertEquals("chan2 yu2", loadedGlossary.pronunciationMap["单于"])
        assertEquals("现代汽车, 穿帮麦克风", loadedGlossary.customNegativePrompt)

        val preview = repo.previewCompiledShotPrompt(project.id, shot.id).getOrThrow()
        assertTrue(preview.positivePrompt.contains("古宅大堂对峙"))
        assertTrue(preview.negativePrompt.contains("现代汽车"))
        assertTrue(preview.estimatedTokens > 10)

        val fidelity = repo.analyzeEpisodeNovelFidelity(ep.id).getOrThrow()
        assertEquals(1, fidelity.shotCount)
        assertTrue(fidelity.dialogueCoveragePercent >= 40)
        assertTrue(fidelity.missingCharacterNames.contains("苏晚"))

        val syncIssues = repo.inspectAudioVideoDurationSync(ep.id)
        assertEquals(1, syncIssues.size)
        assertEquals(4, syncIssues.first().videoDurationSec)
        assertTrue(syncIssues.first().deltaSec > 2.5)

        val calibratedCount = repo.calibrateShotDurationsToAudio(ep.id).getOrThrow()
        assertEquals(1, calibratedCount)
        assertEquals(8, db.dramaDao().getShot(shot.id)!!.durationSeconds)
        assertTrue(repo.inspectAudioVideoDurationSync(ep.id).size <= 1)
    }

    @Test
    fun exportAudiobook_webVtt_srtReimport_htmlStoryboard_publishKit_andResumeState() = runTest {
        val repo = buildRepository()
        val project = repo.createProject("暗夜行者", DramaGenre.CYBER_SCI_FI, "赛博都市潜行反击", "写实", VideoProviderType.LOCAL_DEMO.id)
        val ep = Episode("ep_out", project.id, 1, "霓虹雨夜", "潜入行动开始", hookEnding = "下一秒警报骤响")
        db.dramaDao().upsertEpisode(ep.toEntity())

        val kf = File(testRootDir, "kf1.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)) }
        val wav1 = writeValidWavFile(File(testRootDir, "ab_1.wav"), 1500L)
        val wav2 = writeValidWavFile(File(testRootDir, "ab_2.wav"), 1500L)
        val s1 = StoryboardShot("sh_out_1", ep.id, project.id, 1, visualPrompt = "雨夜街角", narration = "雨越下越大", dialogue = "行动开始", durationSeconds = 4, keyframeLocalPath = kf.absolutePath, localAudioPath = wav1.absolutePath, audioDurationMs = 1500L)
        val s2 = StoryboardShot("sh_out_2", ep.id, project.id, 2, visualPrompt = "潜入大厅", dialogue = "别出声", durationSeconds = 5, localAudioPath = wav2.absolutePath, audioDurationMs = 1500L)
        db.dramaDao().upsertShots(listOf(s1, s2).map { it.toEntity() })

        val (abWav, abLrc) = repo.exportEpisodeAudiobook(ep.id).getOrThrow()
        assertTrue(abWav.exists() && abWav.length() > 44L)
        assertTrue(abLrc.exists() && abLrc.readText().isNotBlank())

        val vttFile = repo.exportEpisodeWebVtt(ep.id).getOrThrow()
        assertTrue(vttFile.exists() && vttFile.readText().startsWith("WEBVTT"))

        val htmlFile = repo.exportStoryboardHtml(ep.id).getOrThrow()
        val htmlContent = htmlFile.readText()
        assertTrue(htmlContent.contains("@media print"))
        assertTrue(htmlContent.contains("data:image/png;base64,"))
        assertTrue(htmlContent.contains("雨夜街角"))

        val editedSrt = """
            1
            00:00:00,000 --> 00:00:04,000
            【旁白】暴雨倾盆而下
            全员就位！

            2
            00:00:04,000 --> 00:00:09,000
            保持绝对静默！
        """.trimIndent()
        val importedCount = repo.importEditedSrtToEpisode(ep.id, editedSrt).getOrThrow()
        assertEquals(2, importedCount)
        assertEquals("暴雨倾盆而下", db.dramaDao().getShot(s1.id)!!.narration)
        assertEquals("全员就位！", db.dramaDao().getShot(s1.id)!!.dialogue)
        assertEquals("保持绝对静默！", db.dramaDao().getShot(s2.id)!!.dialogue)

        val multiZip = repo.exportMultiChapterJianyingDraft(project.id, listOf(ep.id)).getOrThrow()
        assertTrue(multiZip.exists() && multiZip.length() > 0L)

        val customCover = repo.generateCustomLongFilmCover(project.id, "暗夜行者·典藏版", "全集连播高燃剪辑", "4K 精制").getOrThrow()
        assertTrue(customCover.exists() && customCover.length() > 0L)

        repo.saveLastActiveEpisodeId(project.id, ep.id)
        assertEquals(ep.id, repo.getLastActiveEpisodeId(project.id))

        val publishKit = repo.buildPublishMetadataKit(project.id).getOrThrow()
        assertTrue(publishKit.contains("备选爆款标题"))
        assertTrue(publishKit.contains("00:00"))
        assertTrue(publishKit.contains("AI 创作声明"))

        assertTrue(repo.checkAvailableDiskSpaceBytes() >= 0L)
    }

    @Test
    fun connectivityProbes_logStats_profilePreset_concurrency_andConfigJsonRoundTrip() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        server.start()
        try {
            val repo = buildRepository()

            val videoProbe = repo.probeVideoConnectivity().getOrThrow()
            assertTrue(videoProbe.contains("本地演练"))

            repo.saveLipSyncConfig(LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED))
            val disabledLipProbe = repo.probeLipSyncConnectivity().getOrThrow()
            assertTrue(disabledLipProbe.contains("关闭"))

            repo.saveLipSyncConfig(
                LipSyncModelConfig(
                    providerType = LipSyncProviderType.MUSETALK_COMPAT,
                    baseUrl = server.url("/health").toString(),
                    apiKey = ""
                )
            )
            val liveLipProbe = repo.probeLipSyncConnectivity().getOrThrow()
            assertTrue(liveLipProbe.contains("连通正常"))

            db.dramaDao().insertTaskLog(
                TaskLogEntry("l1", System.currentTimeMillis(), "Seedance", "s1", "SUBMIT", 200, true, "OK 200ms").toEntity()
            )
            db.dramaDao().insertTaskLog(
                TaskLogEntry("l2", System.currentTimeMillis(), "Seedance", "s2", "SUBMIT", 500, false, "Timeout 400ms").toEntity()
            )
            val stats = repo.summarizeModelCallLogs()
            assertEquals(2, stats.totalCalls)
            assertEquals(1, stats.successCount)
            assertEquals(1, stats.failureCount)
            assertEquals(50, stats.successRatePercent)
            assertEquals(300L, stats.avgDurationMs)
            assertEquals(2, stats.byCategory["SUBMIT"])

            val draftMsg = repo.applyProductionProfilePreset(ProductionProfilePreset.DRAFT_LOW_COST).getOrThrow()
            assertTrue(draftMsg.contains("720p"))
            assertEquals(1, repo.getMaxVideoConcurrency())

            val cinemaMsg = repo.applyProductionProfilePreset(ProductionProfilePreset.CINEMA_PRODUCTION).getOrThrow()
            assertTrue(cinemaMsg.contains("1080p"))
            assertEquals(3, repo.getMaxVideoConcurrency())

            repo.setMaxVideoConcurrency(2)
            assertEquals(2, repo.getMaxVideoConcurrency())
            repo.setMaxVideoConcurrency(99)
            assertEquals(3, repo.getMaxVideoConcurrency())

            val exportedJson = repo.exportSanitizedEngineConfigJson(includeSecrets = false)
            assertTrue(exportedJson.contains("schemaVersion"))
            val importedItems = repo.importEngineConfigJson(exportedJson).getOrThrow()
            assertTrue(importedItems > 0)
        } finally {
            server.shutdown()
        }
    }
}
