package com.huangguo.drama.media

import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AssAndBilingualSubtitleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun formatAssTimestampFollowsHMmSsCcFormat() {
        assertEquals("0:00:00.00", AssSubtitleExporter.formatAssTimestamp(-250L))
        assertEquals("0:00:00.00", AssSubtitleExporter.formatAssTimestamp(0L))
        assertEquals("0:00:01.55", AssSubtitleExporter.formatAssTimestamp(1_559L))
        assertEquals("0:01:05.43", AssSubtitleExporter.formatAssTimestamp(65_430L))
        assertEquals("1:01:01.09", AssSubtitleExporter.formatAssTimestamp(3_661_090L))
        assertEquals("12:34:56.78", AssSubtitleExporter.formatAssTimestamp(45_296_780L))
    }

    @Test
    fun exportAssIncludesScriptInfoFourStylesAndBilingualEvents() {
        val shots = listOf(
            sampleShot(
                id = "shot_1",
                shotIndex = 0,
                durationSeconds = 4,
                narration = "暴雨夜，旧仓库的铁门缓缓推开。",
                dialogue = ""
            ),
            sampleShot(
                id = "shot_2",
                shotIndex = 1,
                durationSeconds = 5,
                characterIdsJson = """["char_lin"]""",
                dialogue = "「林渊：你以为这样就能赢吗？」"
            ),
            sampleShot(
                id = "shot_empty",
                shotIndex = 2,
                durationSeconds = 2,
                dialogue = "",
                narration = ""
            ),
            sampleShot(
                id = "shot_3",
                shotIndex = 3,
                durationSeconds = 4,
                characterIdsJson = """["char_su"]""",
                dialogue = "「苏晚：胜负现在才刚开始。」"
            )
        )
        val translations = mapOf(
            "shot_1" to "On a stormy night, the iron gate of the old warehouse slowly opened.",
            "shot_2" to "Do you really think you can win like this?",
            "shot_3" to "The game has only just begun."
        )
        val outFile = File(tempFolder.root, "episode1.ass")

        val exported = AssSubtitleExporter.exportAss(
            episodeTitle = "第1集：暴雨重逢",
            shots = shots,
            translations = translations,
            outputFile = outFile,
            config = AssStyleConfig(
                playResX = 1920,
                playResY = 1080,
                fontName = "Noto Sans CJK SC",
                fontSize = 52,
                bilingualFontSize = 36,
                colorByCharacter = true
            )
        )

        assertTrue(exported.exists())
        val content = exported.readText(Charsets.UTF_8)

        // [Script Info]
        assertTrue(content.contains("[Script Info]"))
        assertTrue(content.contains("ScriptType: v4.00+"))
        assertTrue(content.contains("PlayResX: 1920"))
        assertTrue(content.contains("PlayResY: 1080"))
        assertTrue(content.contains("Title: 第1集：暴雨重逢"))

        // [V4+ Styles]
        assertTrue(content.contains("[V4+ Styles]"))
        assertTrue(content.contains("Style: Dialogue,Noto Sans CJK SC,52,"))
        assertTrue(content.contains("Style: Narration,Noto Sans CJK SC,"))
        assertTrue(content.contains("Style: ChapterTitle,Noto Sans CJK SC,"))
        assertTrue(content.contains("Style: BilingualSub,Noto Sans CJK SC,36,"))

        // [Events]
        assertTrue(content.contains("[Events]"))
        assertTrue(content.contains("Dialogue: 1,0:00:00.00,0:00:03.00,ChapterTitle,,0,0,0,,{\\fad(350,350)}第1集：暴雨重逢"))
        assertTrue(content.replace("\\N", "").contains("Dialogue: 0,0:00:00.00,0:00:04.00,Narration,Narrator,0,0,0,,【旁白】暴雨夜，旧仓库的铁门缓缓推开。"))
        assertTrue(content.contains("Dialogue: 0,0:00:00.00,0:00:04.00,BilingualSub,Narrator,0,0,0,,On a stormy night, the iron gate of the old warehouse slowly opened."))
        assertTrue(content.contains("Dialogue: 0,0:00:04.00,0:00:09.00,Dialogue,林渊,0,0,0,,"))
        assertTrue(content.contains("Dialogue: 0,0:00:04.00,0:00:09.00,BilingualSub,林渊,0,0,0,,Do you really think you can win like this?"))
        // 空分镜（2秒）跳过输出，但时间轴正确推进到 0:00:11.00 ~ 0:00:15.00
        assertTrue(content.contains("Dialogue: 0,0:00:11.00,0:00:15.00,Dialogue,苏晚,0,0,0,,"))
        assertTrue(content.contains("Dialogue: 0,0:00:11.00,0:00:15.00,BilingualSub,苏晚,0,0,0,,The game has only just begun."))
    }

    @Test
    fun characterColorsAreDeterministicBgrAndDifferAcrossSpeakers() {
        val colorLinA = AssSubtitleExporter.resolveCharacterColor("林渊")
        val colorLinB = AssSubtitleExporter.resolveCharacterColor("林渊")
        val colorSu = AssSubtitleExporter.resolveCharacterColor("苏晚")

        assertEquals(colorLinA, colorLinB)
        assertTrue(colorLinA.matches(Regex("^&H00[0-9A-F]{6}$")))
        assertTrue(colorSu.matches(Regex("^&H00[0-9A-F]{6}$")))
        assertNotEquals(colorLinA, colorSu)

        val shots = listOf(
            sampleShot(id = "s1", shotIndex = 0, durationSeconds = 3, dialogue = "林渊：站住。"),
            sampleShot(id = "s2", shotIndex = 1, durationSeconds = 3, dialogue = "苏晚：我不会回头。")
        )
        val coloredFile = File(tempFolder.root, "colored.ass")
        val plainFile = File(tempFolder.root, "plain.ass")

        AssSubtitleExporter.exportAss(
            episodeTitle = "测试",
            shots = shots,
            outputFile = coloredFile,
            config = AssStyleConfig(colorByCharacter = true)
        )
        AssSubtitleExporter.exportAss(
            episodeTitle = "测试",
            shots = shots,
            outputFile = plainFile,
            config = AssStyleConfig(colorByCharacter = false)
        )

        val coloredText = coloredFile.readText(Charsets.UTF_8)
        val plainText = plainFile.readText(Charsets.UTF_8)
        assertTrue(coloredText.contains("{\\1c${colorLinA}&}"))
        assertTrue(coloredText.contains("{\\1c${colorSu}&}"))
        assertFalse(plainText.contains("{\\1c"))
    }

    @Test
    fun exportBilingualSrtAndVttContainPrimaryAndTranslatedLines() {
        val shots = listOf(
            sampleShot(
                id = "s1",
                shotIndex = 0,
                durationSeconds = 3,
                dialogue = "「你迟到了三分钟。」"
            ),
            sampleShot(
                id = "s2",
                shotIndex = 1,
                durationSeconds = 4,
                narration = "窗外雨声渐急。",
                dialogue = ""
            )
        )
        val translations = mapOf(
            "s1" to "You are three minutes late.",
            "s2" to "The rain outside grew heavier."
        )

        val srtFile = File(tempFolder.root, "bilingual.srt")
        val vttFile = File(tempFolder.root, "bilingual.vtt")

        AssSubtitleExporter.exportBilingualSrt(shots, translations, srtFile)
        AssSubtitleExporter.exportBilingualVtt(shots, translations, vttFile)

        val srt = srtFile.readText(Charsets.UTF_8)
        assertTrue(srt.contains("1\n00:00:00,000 --> 00:00:03,000\n你迟到了三分钟。\nYou are three minutes late."))
        assertTrue(srt.contains("2\n00:00:03,000 --> 00:00:07,000\n【旁白】窗外雨声渐急。\nThe rain outside grew heavier."))

        val vtt = vttFile.readText(Charsets.UTF_8)
        assertTrue(vtt.startsWith("WEBVTT\n\n"))
        assertTrue(vtt.contains("00:00:00.000 --> 00:00:03.000\n你迟到了三分钟。\nYou are three minutes late."))
        assertTrue(vtt.contains("00:00:03.000 --> 00:00:07.000\n【旁白】窗外雨声渐急。\nThe rain outside grew heavier."))
    }

    @Test
    fun sidecarRoundTripManualOverrideAndOfflineFallbackWorkWithoutThrowing() = runTest {
        val projectDir = tempFolder.newFolder("project_bilingual")
        val episode = sampleEpisode()
        val shots = listOf(
            sampleShot(id = "s1", shotIndex = 0, durationSeconds = 4, dialogue = "林渊：把合同给我。"),
            sampleShot(id = "s2", shotIndex = 1, durationSeconds = 3, narration = "灯光骤然熄灭。", dialogue = "")
        )

        // 1. llmTranslator 为空时使用确定性离线回退并持久化 sidecar
        val offlineMap = BilingualSubtitleTranslator.translateEpisodeShots(
            projectDir = projectDir,
            episode = episode,
            shots = shots,
            targetLang = "en",
            llmTranslator = null
        )
        assertEquals(2, offlineMap.size)
        assertEquals("[EN] 林渊：把合同给我。", offlineMap.getValue("s1").translatedText)
        assertEquals("[EN] 灯光骤然熄灭。", offlineMap.getValue("s2").translatedText)
        assertTrue(offlineMap.getValue("s2").isNarration)

        val sidecarFile = File(projectDir, BilingualSubtitleTranslator.SIDECAR_FILE_NAME)
        assertTrue(sidecarFile.exists())
        val reloadedOffline = BilingualSubtitleTranslator.loadSidecar(projectDir)
        assertEquals(offlineMap, reloadedOffline)

        // 2. 手动编辑覆盖 s1 译文，之后调用 llmTranslator 仅刷新未覆盖的 s2
        BilingualSubtitleTranslator.updateManualTranslation(
            projectDir = projectDir,
            shotId = "s1",
            primaryText = "林渊：把合同给我。",
            translatedText = "Hand me the contract right now.",
            speaker = "林渊",
            isNarration = false,
            targetLang = "en"
        )

        val calledShotIds = mutableListOf<String>()
        val remoteMap = BilingualSubtitleTranslator.translateEpisodeShots(
            projectDir = projectDir,
            episode = episode,
            shots = shots,
            targetLang = "en",
            llmTranslator = { pairs ->
                calledShotIds.addAll(pairs.map { it.first })
                mapOf("s2" to "The lights suddenly went out.")
            }
        )
        assertEquals(listOf("s2"), calledShotIds)
        assertEquals("Hand me the contract right now.", remoteMap.getValue("s1").translatedText)
        assertEquals("The lights suddenly went out.", remoteMap.getValue("s2").translatedText)

        // 3. llmTranslator 抛出异常时安全回退，不抛未捕获异常
        val newShot = sampleShot(id = "s3", shotIndex = 2, durationSeconds = 3, dialogue = "谁在那里？")
        val fallbackMap = BilingualSubtitleTranslator.translateEpisodeShots(
            projectDir = projectDir,
            episode = episode,
            shots = shots + newShot,
            targetLang = "en",
            llmTranslator = { throw IllegalStateException("Simulated network timeout") }
        )
        assertEquals("Hand me the contract right now.", fallbackMap.getValue("s1").translatedText)
        assertEquals("The lights suddenly went out.", fallbackMap.getValue("s2").translatedText)
        assertEquals("[EN] 谁在那里？", fallbackMap.getValue("s3").translatedText)

        // 4. 最终 sidecar 往返读写一致
        val finalLoaded = BilingualSubtitleTranslator.loadSidecar(projectDir)
        assertEquals(3, finalLoaded.size)
        assertEquals("Hand me the contract right now.", finalLoaded.getValue("s1").translatedText)
        assertEquals("The lights suddenly went out.", finalLoaded.getValue("s2").translatedText)
        assertEquals("[EN] 谁在那里？", finalLoaded.getValue("s3").translatedText)
    }

    private fun sampleEpisode(): EpisodeEntity = EpisodeEntity(
        id = "ep_1",
        projectId = "proj_1",
        episodeNumber = 1,
        title = "第1集：暴雨重逢",
        synopsis = "雨夜重逢对峙",
        hookEnding = "灯光骤灭",
        exportedVideoPath = "",
        exportedAt = 0L
    )

    private fun sampleShot(
        id: String,
        shotIndex: Int,
        durationSeconds: Int,
        characterIdsJson: String = "[]",
        dialogue: String = "",
        narration: String = ""
    ): StoryboardShotEntity = StoryboardShotEntity(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = shotIndex,
        scaleName = "MS",
        cameraMovementName = "PUSH_IN",
        characterIdsJson = characterIdsJson,
        visualPrompt = "雨夜仓库对峙",
        dialogue = dialogue,
        emotionMood = "紧张",
        durationSeconds = durationSeconds,
        firstFrameUrl = "",
        lastFrameUrl = "",
        providerId = "mock",
        modelName = "mock",
        statusName = "COMPLETED",
        progressPercent = 100,
        remoteTaskId = "",
        remoteVideoUrl = "",
        localVideoPath = "",
        errorMessage = "",
        updatedAt = 0L,
        narration = narration
    )
}
