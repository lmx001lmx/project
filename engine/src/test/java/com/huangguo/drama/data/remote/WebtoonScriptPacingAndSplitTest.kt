package com.huangguo.drama.data.remote

import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.DialogueProofreader
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonExtraBubble
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LlmModelConfig
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonScriptPacingAndSplitTest {
    private val server = MockWebServer()
    private val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "test-only")
    private val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient())).apply {
        defaultBudgetGate = { _, _ -> }
    }
    private val project = DramaProject("toptoon_book", "深夜办公室", DramaGenre.DOMINEERING_CEO, "韩漫顶通厚涂")

    @After
    fun close() = server.shutdown()

    @Test
    fun shotTargetsWeightIntimateClimaxHigherThanTransition() {
        val transitionChunk = "次日清晨，他照常坐地铁去办公室，路上平静无事，整理完会议文件便一如往常开始日常工作。" +
            "午后阳光照在窗台上，时间过得飞快，转眼就到了下班收拾桌面的时刻。"
        val intimateChunk = "他俯身将她抵在墙边，滚烫的呼吸交错在耳畔。她脸红发烫，指尖微微颤抖着抓紧他的衣领，低声喘息：“别……别靠这么近！”" +
            "四目相对的瞬间，心跳骤然失控，他轻吻她泛红的锁骨，低语道：“已经晚了。”"

        assertEquals(ChunkPacingTier.TRANSITION, NovelSegments.classifyPacing(transitionChunk))
        assertEquals(ChunkPacingTier.HIGH_TENSION, NovelSegments.classifyPacing(intimateChunk))

        val targets = NovelSegments.shotTargets(listOf(transitionChunk, intimateChunk), total = 16)
        assertEquals(2, targets.size)
        assertEquals(16, targets.sum())
        assertTrue("亲密高潮段应分配到更多分镜配额，实际=$targets", targets[1] > targets[0] + 2)
    }

    @Test
    fun smartEpisodeSplitAvoidsCuttingInsideIntimateScene() {
        val text = listOf(
            "清晨他整理完会议资料，照常坐地铁来到公司大楼。",
            "上午的例会平静无波，大家按部就班地核对季度报表，一如往常。",
            "午休结束前，同事提醒她今晚还要留下来核对最后一版设计稿。",
            "",
            "当晚加班到十点，办公室只剩一盏暖黄台灯，门外突然传来脚步声……",
            "他推开门走近，俯身将她抵在办公桌边，滚烫的呼吸落在她耳畔。",
            "“科长……现在还在公司……”她脸红颤抖，指尖揪紧了他的衣领。",
            "“叫我哥。”他低头轻吻她的锁骨，声音低沉沙哑，令她呼吸一滞。"
        ).joinToString("\n")

        val cut = NovelSegments.findSmartEpisodeSplitCut(text)
        val firstHalf = text.substring(0, cut)
        val secondHalf = text.substring(cut)

        assertTrue("上话应保留前半段铺垫", firstHalf.contains("核对季度报表"))
        assertTrue("下话应完整保留亲密戏起承转合，避免腰斩", secondHalf.contains("俯身将她抵在办公桌边") && secondHalf.contains("叫我哥"))
        assertFalse("不应在双人亲密对话中间切开", firstHalf.contains("科长……现在还在公司"))
    }

    @Test
    fun extractCliffhangerHookReturnsCleanCompleteSentence() {
        val half = "前面是一大段长达一百多字的日常铺垫内容，用来测试提取章末余韵时是否会像过去一样直接截断半句话。\n" +
            "灯突然灭了，他在黑暗中握住她的手腕，贴在耳边低语：“别出声，门外有人。”"
        val hook = NovelSegments.extractCliffhangerHook(half, maxChars = 48)
        assertTrue("应包含完整卡点句：$hook", hook.contains("别出声，门外有人"))
        assertTrue("长度不应超限：$hook", hook.length <= 48)
        assertFalse("不应截出残缺开头：$hook", hook.startsWith("的") || hook.startsWith("了"))
    }

    @Test
    fun adaptChapterParsesDualSpeakerExtraBubblesAndBindsBothCharacters() = runTest {
        val charA = CharacterAsset(id = "c_a", projectId = project.id, name = "林夕", roleTag = "女主", appearancePrompt = "黑长直职场女性", wardrobePrompt = "白衬衫与包臀裙")
        val charB = CharacterAsset(id = "c_b", projectId = project.id, name = "韩叙", roleTag = "男主", appearancePrompt = "深邃眉眼年轻上司", wardrobePrompt = "深色修身西装")
        val payload = """
            {
              "characters": [],
              "scenes": [{"name": "深夜办公室", "environmentPrompt": "落地窗夜景", "lightingStyle": "暗房暖边光"}],
              "episodes": [{
                "episodeNumber": 1,
                "shots": [{
                  "scale": "CU",
                  "characterName": "林夕",
                  "sceneName": "深夜办公室",
                  "visualPrompt": "两人咫尺对视，韩叙俯身靠近林夕耳畔",
                  "dialogue": "学长，门还没锁……",
                  "narration": "",
                  "extraBubbles": [
                    {"speaker": "韩叙", "text": "叫我哥，锁我已经反锁了。", "style": "WHISPER_FLOATING"}
                  ],
                  "sourceIds": ["S001", "S002"],
                  "emotionMood": "暧昧窒息"
                }]
              }]
            }
        """.trimIndent()
        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"finish_reason":"stop","message":{"content":${JsonPrimitive(payload)}}}]}"""
            )
        )

        val result = generator.adaptNovelChapterFaithfully(
            config = config.copy(providerKindId = "OPENAI_COMPATIBLE"),
            project = project,
            chapterNumber = 1,
            chapterTitle = "反锁的门",
            chapterText = "林夕低声道：“学长，门还没锁……”韩叙贴近她耳畔轻笑：“叫我哥，锁我已经反锁了。”",
            existingCharacters = listOf(charA, charB),
            mode = ChapterScriptMode.CREATIVE
        )

        val shot = result.shots.single()
        assertTrue("双人交叠对白应把两位角色都绑定进 characterIds: ${shot.characterIds}", shot.characterIds.containsAll(listOf("c_a", "c_b")))
        val extras = result.shotExtraBubblesByShotId[shot.id].orEmpty()
        assertEquals(1, extras.size)
        assertEquals("韩叙", extras[0].speaker)
        assertEquals("叫我哥，锁我已经反锁了。", extras[0].text)
        assertEquals(WebtoonBubbleStyle.WHISPER_FLOATING, extras[0].style)
    }

    @Test
    fun adaptChapterParsesDirectToptoonDirectionTagsAndSfxText() = runTest {
        val payload = """
            {
              "characters": [],
              "scenes": [{"name": "主卧", "environmentPrompt": "暖黄台灯与窗帘投影", "lightingStyle": "暗房暖边光"}],
              "episodes": [{
                "episodeNumber": 1,
                "shots": [{
                  "scale": "ECU",
                  "characterName": "林夕",
                  "sceneName": "主卧",
                  "visualPrompt": "暖黄灯光勾勒锁骨剪影，指尖攥紧白色床单",
                  "dialogue": "别看……",
                  "narration": "",
                  "cameraAngle": "DETAIL_INSERT",
                  "panelRhythm": "LONG_EMOTION",
                  "twoShotStaging": "FACE_TO_FACE_CLOSE",
                  "wardrobeState": "DISHEVELED_FLUSHED",
                  "bubbleStyle": "WHISPER_FLOATING",
                  "sfxText": "扑通|哈啊…",
                  "sourceIds": ["S001"],
                  "emotionMood": "克制窒息"
                }]
              }]
            }
        """.trimIndent()
        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"finish_reason":"stop","message":{"content":${JsonPrimitive(payload)}}}]}"""
            )
        )

        val result = generator.adaptNovelChapterFaithfully(
            config = config.copy(providerKindId = "OPENAI_COMPATIBLE"),
            project = project,
            chapterNumber = 1,
            chapterTitle = "暗夜微光",
            chapterText = "林夕攥紧床单低声道：“别看……”",
            mode = ChapterScriptMode.CREATIVE
        )

        val shot = result.shots.single()
        val hint = result.shotDirectionHintsByShotId[shot.id]
        assertTrue("应解析出 LLM 直出的顶通导演字段", hint != null)
        assertEquals(ShotCameraAngle.DETAIL_INSERT, hint!!.cameraAngle)
        assertEquals(WebtoonPanelRhythm.LONG_EMOTION, hint.panelRhythm)
        assertEquals(TwoShotStaging.FACE_TO_FACE_CLOSE, hint.twoShotStaging)
        assertEquals(WardrobeDishevelment.DISHEVELED_FLUSHED, hint.wardrobeState)
        assertEquals(WebtoonBubbleStyle.WHISPER_FLOATING, hint.bubbleStyle)
        assertEquals("扑通|哈啊…", hint.sfxText)
    }

    @Test
    fun singleShotRewriterSupportsToptoonPresetsAndMultiFieldOutput() {
        val fallbackShot = StoryboardShot(
            id = "s1", episodeId = "ep1", projectId = project.id, shotIndex = 1,
            visualPrompt = "原画面", dialogue = "原对白", narration = "原旁白"
        )
        val raw = """
            {
              "visualPrompt": "暖光勾勒两人咫尺剪影，她指尖微颤攥住他衣领",
              "dialogue": "学长……门外有人。",
              "narration": "",
              "sfxText": "咔嗒|扑通",
              "extraBubbles": [{"speaker": "韩叙", "text": "嘘，叫我哥。", "style": "WHISPER_FLOATING"}],
              "rationale": "已切换为顶通暧昧气口与双气泡"
            }
        """.trimIndent()
        val proposal = SingleShotAiRewriter.parseRewriteResponse(raw, fallbackShot).getOrThrow()
        assertEquals("咔嗒|扑通", proposal.sfxText)
        assertEquals(1, proposal.extraBubbles.size)
        assertEquals("韩叙", proposal.extraBubbles[0].speaker)
        assertEquals(WebtoonBubbleStyle.WHISPER_FLOATING, proposal.extraBubbles[0].style)
        assertTrue(ShotRewritePreset.entries.containsAll(listOf(
            ShotRewritePreset.TOPTOON_TENSION,
            ShotRewritePreset.DUAL_WHISPER_SPLIT
        )))
    }

    @Test
    fun dialogueProofreaderChecksExtraBubblesAndFlagsLongBubbles() {
        val ep = Episode(id = "ep1", projectId = project.id, episodeNumber = 1, title = "测试话", synopsis = "")
        val shot = StoryboardShot(
            id = "s1", episodeId = ep.id, projectId = project.id, shotIndex = 1,
            visualPrompt = "双人对视",
            dialogue = "林夕：这是一句刻意写得非常非常长、超过二十八个字在手机竖屏条漫里会塞满整格画面的长台词测试。"
        )
        val lines = DialogueProofreader.proofreadChapter(
            episode = ep,
            shots = listOf(shot),
            characters = emptyList(),
            characterProfiles = emptyMap(),
            resolvedByShotIndex = emptyMap(),
            extraBubblesByShotId = mapOf(
                shot.id to listOf(WebtoonExtraBubble(speaker = "韩叙", text = "嘘，小声点。", style = WebtoonBubbleStyle.WHISPER_FLOATING))
            )
        )
        assertEquals(2, lines.size)
        assertTrue("超过28字的主对白应触发 LONG_BUBBLE 预警", lines[0].issues.any { it.kind == "LONG_BUBBLE" })
        assertTrue("短促追加气泡不应触发超字预警", lines[1].issues.none { it.kind == "LONG_BUBBLE" })
        assertEquals("韩叙", lines[1].speakerName)
    }
}
