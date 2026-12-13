package com.huangguo.drama.domain

import androidx.work.Data
import androidx.work.ListenableWorker
import com.huangguo.drama.data.ContinuityCategory
import com.huangguo.drama.data.ContinuityEntry
import com.huangguo.drama.data.ContinuityStateStore
import com.huangguo.drama.data.enrichShotCharacterIds
import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.data.remote.EpisodeBatchItemResult
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.work.BatchGenerationWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NovelCleaningCostAndWorkerTest {

    // -------------------------------------------------------------------------
    // 1. NovelChapterParser: Web-Novel Noise Cleaning & Tiny Chapter Merging
    // -------------------------------------------------------------------------

    @Test
    fun `cleanNovelNoise filters common web novel noise lines without harming dialogue`() {
        val raw = """
            第一章 雨夜归来
            暴雨敲打着青石板，街角灯笼在风中微微摇晃。
            “兄弟，今晚这局要是赢了，我请你去听戏打赏十两银子！”
            林渊没有回头，只将伞沿压低了几分。
            求月票！求推荐票！求订阅！
            求打赏，感谢各位书友支持！
            PS：明天双更，大家记得投月票哦。
            作者的话：这一章埋了个大伏笔。
            手机阅读请访问 m.example.com 更新最快无弹窗
            （本章完）
            ——未完待续——
        """.trimIndent()

        val cleaned = NovelChapterParser.cleanNovelNoise(raw)

        assertTrue(cleaned.contains("第一章 雨夜归来"))
        assertTrue(cleaned.contains("暴雨敲打着青石板，街角灯笼在风中微微摇晃。"))
        assertTrue(cleaned.contains("“兄弟，今晚这局要是赢了，我请你去听戏打赏十两银子！”"))
        assertTrue(cleaned.contains("林渊没有回头，只将伞沿压低了几分。"))

        assertFalse(cleaned.contains("求月票"))
        assertFalse(cleaned.contains("求推荐票"))
        assertFalse(cleaned.contains("求打赏"))
        assertFalse(cleaned.contains("PS："))
        assertFalse(cleaned.contains("作者的话"))
        assertFalse(cleaned.contains("手机阅读请访问"))
        assertFalse(cleaned.contains("更新最快"))
        assertFalse(cleaned.contains("本章完"))
        assertFalse(cleaned.contains("未完待续"))
    }

    @Test
    fun `parseRawText merges leading middle and trailing tiny chapters into adjacent normal chapters`() {
        val normalBodyA = "夜雨笼罩着整座新长安城，高架桥下的积水映出冷青色霓虹。林渊收起雨伞，缓步走上天穹大厦的石阶，目光掠过旋转门后灯火通明的大厅，三年前那场数据风暴的记忆再次清晰地浮现在眼前。"
        val normalBodyB = "会议室内鸦雀无声，长桌尽头的水晶吊灯折射出微暖的光晕。顾倾城将泛黄的旧档案推过桌面，指尖微微停顿，眼神中带着克制而锐利的试探，等待着林渊给出今晚的最终答复。窗外雨声渐密，整座金融塔仿佛屏住了呼吸。"

        val raw = """
            楔子
            第一卷：雨夜序幕。

            第1章 档案重启
            $normalBodyA

            第2章 过渡页
            次日清晨。

            第3章 董事局对峙
            $normalBodyB

            尾声
            风起长安。
        """.trimIndent()

        val parsed = NovelChapterParser.parseRawText(
            rawText = raw,
            fallbackTitle = "零号协议",
            cleanWebNovelNoise = true,
            mergeTinyChaptersUnderChars = 80
        )

        assertEquals(2, parsed.chapters.size)
        assertEquals(1, parsed.chapters[0].chapterNumber)
        assertEquals("第1章 档案重启", parsed.chapters[0].title)
        assertTrue(parsed.chapters[0].content.contains("第一卷：雨夜序幕。"))
        assertTrue(parsed.chapters[0].content.contains(normalBodyA))

        assertEquals(2, parsed.chapters[1].chapterNumber)
        assertEquals("第3章 董事局对峙", parsed.chapters[1].title)
        assertTrue(parsed.chapters[1].content.contains("次日清晨。"))
        assertTrue(parsed.chapters[1].content.contains(normalBodyB))
        assertTrue(parsed.chapters[1].content.contains("风起长安。"))
        assertEquals(parsed.chapters.sumOf { it.wordCount }, parsed.totalWordCount)

        // Disabling merge keeps all 5 sections intact
        val unmerged = NovelChapterParser.parseRawText(
            rawText = raw,
            fallbackTitle = "零号协议",
            cleanWebNovelNoise = true,
            mergeTinyChaptersUnderChars = 0
        )
        assertEquals(5, unmerged.chapters.size)
    }

    // -------------------------------------------------------------------------
    // 2. ProductionCostEstimator: Narration + Dialogue TTS & Book Remaining Cost
    // -------------------------------------------------------------------------

    @Test
    fun `accepted video jobs retain pending work without another video or image charge`() {
        val shot = StoryboardShot(id = "pending", projectId = "p", episodeId = "ep", shotIndex = 1,
            visualPrompt = "雨夜", dialogue = "", providerId = VideoProviderType.SEEDANCE.id,
            remoteTaskId = "accepted", status = ShotStatus.POLLING)
        fun estimate(item: StoryboardShot) = ProductionCostEstimator.estimateEpisode(
            shots = listOf(item), videoProvider = VideoProviderType.SEEDANCE,
            imageProvider = ImageProviderType.OPENAI_COMPAT, ttsProvider = TtsProviderType.LOCAL_SYNTH_TTS,
            lipSyncProvider = LipSyncProviderType.DISABLED)
        for (state in listOf(ShotStatus.POLLING, ShotStatus.DOWNLOADING)) {
            val result = estimate(shot.copy(status = state))
            assertEquals(1, result.pendingVideoShots)
            assertEquals(0, result.estimatedImageCalls)
            assertEquals(0.0, result.estimatedCostCny, 0.0001)
        }
        assertTrue(estimate(shot.copy(remoteTaskId = "")).estimatedCostCny > 0.0)
    }

    @Test
    fun `ProductionCostEstimator includes narration and dialogue chars in TTS estimation`() {
        val shots = listOf(
            StoryboardShot(
                id = "s_narr_only",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                scale = ShotScale.WS,
                visualPrompt = "雨夜远景",
                narration = "暴雨倾盆，整座城市陷入寂静。",
                dialogue = "",
                durationSeconds = 5,
                status = ShotStatus.DRAFT
            ),
            StoryboardShot(
                id = "s_dual_track",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 2,
                scale = ShotScale.CU,
                visualPrompt = "主角特写",
                narration = "林渊抬起头。",
                dialogue = "「今晚必须查清真相。」",
                durationSeconds = 5,
                status = ShotStatus.DRAFT
            ),
            StoryboardShot(
                id = "s_already_voiced",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 3,
                scale = ShotScale.MS,
                visualPrompt = "已配音镜头",
                narration = "这段旁白已经完成配音。",
                dialogue = "「不用重复计费。」",
                durationSeconds = 5,
                localAudioPath = java.io.File.createTempFile("voiced", ".wav").apply {
                    writeBytes(byteArrayOf(1)); deleteOnExit()
                }.absolutePath,
                status = ShotStatus.DRAFT
            )
        )

        val estimate = ProductionCostEstimator.estimateEpisode(
            shots = shots,
            videoProvider = VideoProviderType.SEEDANCE,
            imageProvider = ImageProviderType.OPENAI_COMPAT,
            ttsProvider = TtsProviderType.MINIMAX_TTS,
            lipSyncProvider = LipSyncProviderType.FAL_LATENTSYNC
        )

        val expectedChars = "暴雨倾盆，整座城市陷入寂静。".length +
            "林渊抬起头。".length +
            "「今晚必须查清真相。」".length
        assertEquals(expectedChars, estimate.estimatedTtsChars)
        assertEquals(0, estimate.estimatedLipSyncShots)
        val voiced = shots.last()
        val audio = java.io.File(voiced.localAudioPath)
        for (missing in listOf(false, true)) {
            if (missing) assertTrue(audio.delete()) else audio.writeBytes(byteArrayOf())
            val stale = ProductionCostEstimator.estimateEpisode(
                shots = listOf(voiced), videoProvider = VideoProviderType.LOCAL_DEMO,
                imageProvider = ImageProviderType.LOCAL_KEYFRAME, ttsProvider = TtsProviderType.MINIMAX_TTS,
                lipSyncProvider = LipSyncProviderType.FAL_LATENTSYNC
            )
            assertEquals(voiced.dialogue.length + voiced.narration.length, stale.estimatedTtsChars)
            assertEquals(0, stale.estimatedLipSyncShots)
        }
        assertTrue(estimate.estimatedCostCny > 0.0)
        assertTrue(estimate.breakdown.any { it.contains("旁白") && it.contains("$expectedChars") })
    }

    @Test
    fun `estimateBookRemainingCost skips exported episodes and estimates unadapted chapters`() {
        val project = DramaProject(
            id = "proj_book_1",
            title = "长安雨夜：零号协议",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "长篇科幻悬疑"
        )
        val epExported = Episode(
            id = "ep_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1章",
            synopsis = "已成片章节",
            exportedVideoPath = java.io.File.createTempFile("episode_export", ".mp4").apply {
                writeBytes(byteArrayOf(1)); deleteOnExit()
            }.absolutePath
        )
        val epPartial = Episode(
            id = "ep_2",
            projectId = project.id,
            episodeNumber = 2,
            title = "第2章",
            synopsis = "部分已生成"
        )
        val epUnadapted = Episode(
            id = "ep_3",
            projectId = project.id,
            episodeNumber = 3,
            title = "第3章",
            synopsis = "尚未拆镜",
            sourceNovelText = "夜雨不停，林渊沿着长廊走向档案室尽头，推开尘封已久的铁门，发现墙面上贴满了三年前的加密图纸与手写批注。"
        )

        val existingShots = listOf(
            StoryboardShot(
                id = "s2_done",
                episodeId = epPartial.id,
                projectId = project.id,
                shotIndex = 1,
                scale = ShotScale.WS,
                visualPrompt = "已完成镜",
                narration = "已完成",
                dialogue = "",
                durationSeconds = 5,
                localVideoPath = java.io.File.createTempFile("episode_shot", ".mp4").apply {
                    writeBytes(byteArrayOf(1)); deleteOnExit()
                }.absolutePath,
                localAudioPath = java.io.File.createTempFile("episode_audio", ".wav").apply {
                    writeBytes(byteArrayOf(1)); deleteOnExit()
                }.absolutePath,
                keyframeLocalPath = "/tmp/s2_1.png",
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "s2_pending",
                episodeId = epPartial.id,
                projectId = project.id,
                shotIndex = 2,
                scale = ShotScale.CU,
                visualPrompt = "待生成镜",
                narration = "灯光骤然熄灭。",
                dialogue = "「小心！」",
                durationSeconds = 5,
                status = ShotStatus.DRAFT
            )
        )

        val estimate = ProductionCostEstimator.estimateBookRemainingCost(
            project = project,
            episodes = listOf(epExported, epPartial, epUnadapted),
            existingShots = existingShots,
            targetShotsPerUnadaptedChapter = 6,
            videoConfig = VideoModelConfig(providerType = VideoProviderType.SEEDANCE, defaultDuration = 5),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.MINIMAX_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED)
        )

        // 2 remaining episodes: epPartial (2 shots, 1 pending) + epUnadapted (6 estimated shots, all pending)
        assertEquals(2, estimate.episodeCount)
        assertEquals(8, estimate.shotCount)
        assertEquals(7, estimate.pendingVideoShots)
        assertEquals(35, estimate.totalVideoSeconds)
        assertEquals(7, estimate.estimatedImageCalls)
        assertTrue(estimate.estimatedTtsChars > "灯光骤然熄灭。".length + "「小心！」".length)
        assertTrue(estimate.estimatedCostCny > 0.0)
        assertTrue(estimate.estimatedDurationSeconds > 0)
        assertTrue(estimate.breakdown.first().contains("未成片 2/3 章"))

        // All episodes exported -> zero cost and zero remaining episodes
        val allDone = ProductionCostEstimator.estimateBookRemainingCost(
            project = project,
            episodes = listOf(epExported),
            existingShots = emptyList(),
            videoConfig = VideoModelConfig(providerType = VideoProviderType.SEEDANCE),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.MINIMAX_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED)
        )
        assertEquals(0, allDone.episodeCount)
        assertEquals(0.0, allDone.estimatedCostCny, 0.0001)
        assertEquals(0, allDone.estimatedDurationSeconds)

        val foreign = ProductionCostEstimator.estimateBookRemainingCost(
            project = project.copy(id = "empty_project"), episodes = listOf(epPartial), existingShots = existingShots,
            videoConfig = VideoModelConfig(providerType = VideoProviderType.SEEDANCE),
            imageConfig = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.MINIMAX_TTS),
            lipSyncConfig = LipSyncModelConfig(providerType = LipSyncProviderType.DISABLED)
        )
        assertEquals(0, foreign.shotCount)
        assertEquals(0.0, foreign.estimatedCostCny, 0.0)
    }

    // -------------------------------------------------------------------------
    // 3. ProductionPreflightChecker: Long-Form Readiness Checks
    // -------------------------------------------------------------------------

    @Test
    fun `checkLongFormReadiness diagnoses aspect ratio narrator voice story bible and faithful LLM`() {
        val checker = ProductionPreflightChecker(OkHttpClient())

        val readyProject = DramaProject(
            id = "p_ready",
            title = "长安雨夜",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "长篇小说影视化",
            aspectRatio = VideoAspectRatio.LANDSCAPE_16_9.ratio,
            narratorVoiceId = "zh_male_calm",
            storyBibleNotes = "近未来新长安城地下算力网络「零号协议」，主角林渊与顾倾城共同追查三年前失踪日志与幕后真相，整体采用16:9电影实拍冷暖对比风格。"
        )
        val readyItems = checker.checkLongFormReadiness(
            project = readyProject,
            llmConfig = LlmModelConfig(
                baseUrl = "https://api.deepseek.com/v1",
                modelName = "deepseek-chat",
                apiKey = "sk-llm-ready"
            ),
            ttsConfig = TtsModelConfig(
                providerType = TtsProviderType.MINIMAX_TTS,
                baseUrl = "https://api.minimaxi.chat/v1",
                apiKey = "sk-tts-ready"
            )
        )

        assertEquals(4, readyItems.size)
        assertTrue(readyItems.all { it.status == PreflightStatus.READY })

        val incompleteProject = DramaProject(
            id = "p_warn",
            title = "未配置项目",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "测试",
            aspectRatio = VideoAspectRatio.PORTRAIT_9_16.ratio,
            narratorVoiceId = "",
            storyBibleNotes = ""
        )
        val warnItems = checker.checkLongFormReadiness(
            project = incompleteProject,
            llmConfig = LlmModelConfig(apiKey = ""),
            ttsConfig = TtsModelConfig(providerType = TtsProviderType.LOCAL_SYNTH_TTS)
        )

        val aspectItem = warnItems.first { it.stage == ProductionPreflightChecker.STAGE_LONGFORM_ASPECT }
        val narratorItem = warnItems.first { it.stage == ProductionPreflightChecker.STAGE_LONGFORM_NARRATOR }
        val bibleItem = warnItems.first { it.stage == ProductionPreflightChecker.STAGE_LONGFORM_STORY_BIBLE }
        val llmItem = warnItems.first { it.stage == ProductionPreflightChecker.STAGE_LONGFORM_FAITHFUL_LLM }

        assertEquals(PreflightStatus.WARN, aspectItem.status)
        assertEquals(PreflightStatus.WARN, narratorItem.status)
        assertEquals(PreflightStatus.WARN, bibleItem.status)
        assertEquals(PreflightStatus.LOCAL_FALLBACK, llmItem.status)

        // Invalid cloud TTS / LLM URL triggers ERROR
        val errorItems = checker.checkLongFormReadiness(
            project = readyProject,
            llmConfig = LlmModelConfig(baseUrl = "not-a-url", apiKey = "sk-key"),
            ttsConfig = TtsModelConfig(
                providerType = TtsProviderType.MINIMAX_TTS,
                baseUrl = "invalid-url",
                apiKey = "sk-tts"
            )
        )
        assertEquals(
            PreflightStatus.ERROR,
            errorItems.first { it.stage == ProductionPreflightChecker.STAGE_LONGFORM_NARRATOR }.status
        )
        assertEquals(
            PreflightStatus.ERROR,
            errorItems.first { it.stage == ProductionPreflightChecker.STAGE_LONGFORM_FAITHFUL_LLM }.status
        )
    }

    // -------------------------------------------------------------------------
    // 4. BatchGenerationWorker: MODE_AUTO_PRODUCE_PROJECT Mode & Execution
    // -------------------------------------------------------------------------

    @Test
    fun `BatchGenerationWorker resolves auto_produce_project mode parses episodeIds and reports progress`() = runTest {
        assertEquals(
            BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            BatchGenerationWorker.resolveWorkMode("  auto_produce_project  ")
        )
        assertEquals(
            BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE,
            BatchGenerationWorker.resolveWorkMode(BatchGenerationWorker.MODE_AUTO_PRODUCE_EPISODE)
        )
        assertEquals(
            BatchGenerationWorker.MODE_SHOTS_ONLY,
            BatchGenerationWorker.resolveWorkMode("")
        )
        assertNull(BatchGenerationWorker.resolveWorkMode("unknown_mode"))

        assertEquals(
            listOf("ep_1", "ep_2", "ep_3"),
            BatchGenerationWorker.parseEpisodeIds(" ep_1 , ep_2, , ep_1, ep_3 ")
        )
        assertTrue(BatchGenerationWorker.parseEpisodeIds("   ").isEmpty())

        // Missing projectId fails clearly
        val missingProj = BatchGenerationWorker.executeAutoProduceProjectWork(
            projectId = "  ",
            runAttemptCount = 0,
            producer = { _, _, _, _, _ -> Result.failure(IllegalStateException("unreachable")) }
        )
        assertTrue(missingProj is ListenableWorker.Result.Failure)
        assertEquals(
            "missing_project_id",
            (missingProj as ListenableWorker.Result.Failure).outputData
                .getString(BatchGenerationWorker.KEY_ERROR_MESSAGE)
        )

        // Successful multi-chapter production reports progress and final counts
        val progressEvents = mutableListOf<Data>()
        val okRes = BatchGenerationWorker.executeAutoProduceProjectWork(
            projectId = "proj_long_1",
            episodeIds = listOf("ep_1", "ep_2"),
            burnSubtitles = true,
            enableLipSync = false,
            runAttemptCount = 0,
            onProgress = { progressEvents += it },
            producer = { projId, epIds, burn, lipSync, reportStepProgress ->
                assertEquals("proj_long_1", projId)
                assertEquals(listOf("ep_1", "ep_2"), epIds)
                assertTrue(burn)
                assertFalse(lipSync)
                reportStepProgress("第1章 · 合成成片", 50, 1, 0)
                reportStepProgress("第2章 · 合成成片", 95, 2, 0)
                Result.success(
                    MultiEpisodeProductionReport(
                        totalEpisodes = 2,
                        succeededEpisodes = 2,
                        failedEpisodes = 0,
                        totalShotsSucceeded = 16,
                        totalVideosFailed = 0,
                        episodeResults = listOf(
                            EpisodeBatchItemResult("ep_1", true),
                            EpisodeBatchItemResult("ep_2", true)
                        )
                    )
                )
            }
        )

        assertTrue(okRes is ListenableWorker.Result.Success)
        val out = (okRes as ListenableWorker.Result.Success).outputData
        assertEquals("proj_long_1", out.getString(BatchGenerationWorker.KEY_PROJECT_ID))
        assertEquals(BatchGenerationWorker.STAGE_COMPLETED, out.getString(BatchGenerationWorker.KEY_STAGE))
        assertEquals(100, out.getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, -1))
        assertEquals(2, out.getInt(BatchGenerationWorker.KEY_OK_COUNT, -1))
        assertEquals(0, out.getInt(BatchGenerationWorker.KEY_FAIL_COUNT, -1))
        assertEquals(3, progressEvents.size)
        assertEquals(50, progressEvents[1].getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, -1))
        assertEquals("第1章 · 合成成片", progressEvents[1].getString(BatchGenerationWorker.KEY_STAGE))
        assertEquals(1, progressEvents[1].getInt(BatchGenerationWorker.KEY_OK_COUNT, -1))

        // CancellationException must be rethrown, never swallowed
        try {
            BatchGenerationWorker.executeAutoProduceProjectWork(
                projectId = "proj_cancel",
                runAttemptCount = 0,
                producer = { _, _, _, _, _ -> throw CancellationException("worker cancelled") }
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
    }

    // -------------------------------------------------------------------------
    // 5. SeedDataFactory: 16:9 Long-Form Starter Data Verification
    // -------------------------------------------------------------------------

    @Test
    fun `SeedDataFactory provides 16_9 widescreen starter project with story bible source novel and dual-track shots`() {
        val bundle = SeedDataFactory.createSeedBundle("/tmp/cache")
        assertEquals("proj_cyber_son_in_law", bundle.project.id)
        assertEquals(VideoAspectRatio.LANDSCAPE_16_9.ratio, bundle.project.aspectRatio)
        assertTrue(bundle.project.narratorVoiceId.isNotBlank())
        assertTrue(bundle.project.storyBibleNotes.length >= 20)
        assertTrue(bundle.episodes.all { it.sourceNovelText.isNotBlank() })
        assertTrue(bundle.shots.all { it.narration.isNotBlank() && it.dialogue.isNotBlank() })
    }

    @Test
    fun `wave15 NovelChapterParser defaults preserve short preambles, tiny chapters, and raw text losslessly`() {
        val rawNovel = """
            雪夜归人，他推开茶馆木门。
            檐角风铃轻响。

            第一章 短章引子
            门开了。

            第二章 正式开篇
            求月票求推荐票，正文内容在这里继续展开，长街灯火通明。
        """.trimIndent()

        val parsed = NovelChapterParser.parseRawText(rawNovel, fallbackTitle = "雪夜记")
        assertEquals(3, parsed.chapters.size)
        assertTrue("Short preamble (<40 chars) should be preserved", parsed.chapters[0].content.contains("雪夜归人"))
        assertTrue("Tiny chapter should not be merged by default", parsed.chapters[1].content.contains("门开了"))
        assertTrue("Raw text should not be stripped by default when cleanWebNovelNoise=false", parsed.chapters[2].content.contains("求月票"))
    }

    // -------------------------------------------------------------------------
    // 6. Wave-16 Track C: Parser, Fidelity, Continuity & Character Binding Hardening
    // -------------------------------------------------------------------------

    @Test
    fun `wave16 NovelChapterParser handles no-BOM UTF16, expanded entities, strict headings, and EPUB 2_0`() {
        // 1. No-BOM UTF-16LE / UTF-16BE detection & streaming TXT parse
        val sampleTxt = "第一章 寒夜听雪\n林渊推开木门。\n\n第二章 密信初现\n案几上留着半页残纸。"
        val utf16LeNoBom = sampleTxt.toByteArray(Charsets.UTF_16LE)
        val utf16BeNoBom = sampleTxt.toByteArray(Charsets.UTF_16BE)
        assertEquals(sampleTxt, NovelChapterParser.decodeTextBytes(utf16LeNoBom))
        assertEquals(sampleTxt, NovelChapterParser.decodeTextBytes(utf16BeNoBom))

        val tmpDir = Files.createTempDirectory("wave16_parser_test").toFile()
        try {
            val txtFile = File(tmpDir, "utf16_nobom.txt").apply { writeBytes(utf16LeNoBom) }
            val streamed = NovelChapterParser.parseFile(txtFile)
            assertEquals(2, streamed.chapters.size)
            assertEquals("第一章 寒夜听雪", streamed.chapters[0].title)
            assertEquals("第二章 密信初现", streamed.chapters[1].title)

            // 2. Expanded HTML entities
            val decodedEntities = NovelChapterParser.decodeHtmlEntities(
                "A&emsp;B&ensp;C&thinsp;D&middot;E&bull;F&laquo;G&raquo;36&deg;&copy;"
            )
            assertEquals("A\u2003B\u2002C\u2009D·E•F«G»36°©", decodedEntities)

            // 3. Tightened chapter heading detection rejects body sentences & dialogue quotes
            val trickyText = """
                第一章 真正标题
                “第一章 别听他胡说！”林渊冷笑道。
                第二章 我们今天必须出发。
                第三章 这件事难道就这么算了？
                第四章 快停下！
                第二章 真正的第二章
                夜色如墨，长街无声。
            """.trimIndent()
            val trickyParsed = NovelChapterParser.parseRawText(trickyText, fallbackTitle = "测试")
            assertEquals(2, trickyParsed.chapters.size)
            assertEquals("第一章 真正标题", trickyParsed.chapters[0].title)
            assertTrue(trickyParsed.chapters[0].content.contains("第二章 我们今天必须出发。"))
            assertEquals("第二章 真正的第二章", trickyParsed.chapters[1].title)

            // 4. EPUB 2.0 DOCTYPE + case-insensitive href + leading slash + linear="no" skip
            val epubFile = File(tmpDir, "epub2_hardening.epub")
            ZipOutputStream(FileOutputStream(epubFile)).use { zos ->
                fun addEntry(name: String, body: String) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(body.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                addEntry(
                    "META-INF/container.xml",
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles>
                        <rootfile full-path="OEBPS/Content.opf" media-type="application/oebps-package+xml"/>
                      </rootfiles>
                    </container>
                    """.trimIndent()
                )
                addEntry(
                    "OEBPS/Content.opf",
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <!DOCTYPE package PUBLIC "+//ISBN 0-9673008-1-9//DTD OEB 1.2 Package//EN" "http://openebook.org/dtds/oeb-1.2/oebpkg12.dtd">
                    <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <dc:title>古卷奇谈</dc:title>
                      </metadata>
                      <manifest>
                        <item id="cover" href="Text/Cover.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ch1" href="/OEBPS/text/Ch1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ch2" href="TEXT/CH2.xhtml" media-type="application/xhtml+xml"/>
                      </manifest>
                      <spine>
                        <itemref idref="cover" linear="no"/>
                        <itemref idref="ch1"/>
                        <itemref idref="ch2"/>
                      </spine>
                    </package>
                    """.trimIndent()
                )
                addEntry("OEBPS/Text/Cover.xhtml", "<html><body><p>封面版权页</p></body></html>")
                addEntry("OEBPS/Text/ch1.xhtml", "<html><body><h1>第一章 启程</h1><p>青石街上细雨纷纷。</p></body></html>")
                addEntry("OEBPS/Text/ch2.xhtml", "<html><body><h1>第二章 归途</h1><p>灯火映照长廊尽头。</p></body></html>")
            }
            val epubParsed = NovelChapterParser.parseEpub(epubFile)
            assertEquals("古卷奇谈", epubParsed.bookTitle)
            assertEquals(2, epubParsed.chapters.size)
            assertFalse(epubParsed.chapters.any { it.content.contains("封面版权页") })
            assertEquals("第一章 启程", epubParsed.chapters[0].title)
            assertEquals("第二章 归途", epubParsed.chapters[1].title)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `wave16 NovelFidelityChecker rejects scattered character false positives on short dialogues`() {
        val episode = Episode(
            id = "ep_w16_fid",
            projectId = "proj_w16",
            episodeNumber = 1,
            title = "短台词测试",
            synopsis = "",
            sourceNovelText = "林渊压低声音说道：“快离开这里！”"
        )
        // 800-char unrelated narration that happens to contain scattered '快', '离', '开', '这', '里' far apart
        val unrelatedCorpus = buildString {
            append("清晨的风吹过长街，速度很")
            append("快")
            append("地卷起了地上的落叶。".repeat(12))
            append("远处的船只慢慢驶")
            append("离")
            append("了雾气弥漫的码头。".repeat(12))
            append("铁门缓缓打")
            append("开")
            append("后露出空荡的庭院。".repeat(12))
            append("他望着")
            append("这")
            append("片寂静的院落。".repeat(12))
            append("屋檐下的灯笼在夜色")
            append("里")
            append("轻轻摇晃不停。".repeat(12))
        }
        val shot = StoryboardShot(
            id = "s1",
            episodeId = episode.id,
            projectId = episode.projectId,
            shotIndex = 1,
            visualPrompt = "远景",
            narration = unrelatedCorpus,
            dialogue = ""
        )
        val report = NovelFidelityChecker.analyze(episode, listOf(shot), emptyList())
        assertEquals(0, report.dialogueCoveragePercent)
        assertEquals(listOf("快离开这里！"), report.missingDialogues)
    }

    @Test
    fun `wave16 ContinuityStateStore shared singleton, batch upsert, legacy subdir migration and corrupt quarantine`() {
        val tmpRoot = Files.createTempDirectory("wave16_cont_test").toFile()
        try {
            val ledgerDir = File(tmpRoot, ContinuityStateStore.DEFAULT_SUBDIR)
            val s1 = ContinuityStateStore.shared(ledgerDir)
            val s2 = ContinuityStateStore.shared(File(ledgerDir.absolutePath + "/."))
            assertTrue("shared() should return same instance for canonical path", s1 === s2)

            // Legacy continuity_state/ migration
            val legacySubdir = File(tmpRoot, "continuity_state").apply { mkdirs() }
            val legacyFile = File(legacySubdir, "continuity_proj_mig16.json")
            legacyFile.writeText(
                """[{"id":"e1","projectId":"proj_mig16","category":"PROP","subjectName":"林渊","description":"佩剑断裂","startEpisodeIndex":1,"isActive":true}]"""
            )
            val migrated = s1.listEntries("proj_mig16")
            assertEquals(1, migrated.size)
            assertEquals("佩剑断裂", migrated.single().description)
            assertFalse(legacyFile.exists())

            // Batch upsert
            val batchSaved = s1.upsertEntriesBatch(
                listOf(
                    ContinuityEntry("b1", "proj_batch16", ContinuityCategory.COSTUME, "林渊", "身穿玄色风衣", 1),
                    ContinuityEntry("b2", "proj_batch16", ContinuityCategory.WEATHER_TIME, "全局", "暴雨倾盆", 1)
                )
            )
            assertEquals(2, batchSaved.size)

            // Corrupt JSON is quarantined instead of overwritten with empty list
            val corruptFile = File(ledgerDir, "continuity_proj_corrupt16.json").apply {
                parentFile?.mkdirs()
                writeText("{corrupt_json!!!")
            }
            val afterCorruptRead = s1.listEntries("proj_corrupt16")
            assertTrue(afterCorruptRead.isEmpty())
            assertFalse("Corrupt file should be moved aside", corruptFile.exists())
            val quarantined = ledgerDir.listFiles()?.any { it.name.startsWith("continuity_proj_corrupt16.json.corrupt.") } == true
            assertTrue("Corrupt file should be quarantined with .corrupt.<ts> suffix", quarantined)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun `wave16 enrichShotCharacterIds ignores characters merely mentioned in quoted dialogue body`() {
        val linYuan = CharacterAsset("c_lin", "p1", "林渊", "男主", "", "")
        val guChen = CharacterAsset("c_gu", "p1", "顾沉", "反派", "", "")
        val suWan = CharacterAsset("c_su", "p1", "苏晚", "女主", "", "")

        val shot = StoryboardShot(
            id = "s_mention",
            episodeId = "ep1",
            projectId = "p1",
            shotIndex = 1,
            visualPrompt = "室内近景，林渊独自站在窗边",
            narration = "窗外雨声渐密。",
            dialogue = "林渊：「听说顾沉和苏晚昨晚已经离开长安了。」"
        )
        val boundIds = enrichShotCharacterIds(shot, listOf(linYuan, guChen, suWan))
        assertEquals(listOf("c_lin"), boundIds)
    }
}
