package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicSfxFont
import com.huangguo.drama.data.remote.GeneratedShotItem
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToptoonDualCharAndSlowMotionTest {

    private val project = DramaProject(
        id = "proj_1",
        title = "顶通测试",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "测试剧情",
        visualStyle = "韩国顶通半写实厚涂"
    )
    private val charA = CharacterAsset(
        id = "c_a",
        projectId = "proj_1",
        name = "陈墨",
        roleTag = "男主",
        aliases = listOf("墨哥"),
        appearancePrompt = "黑发窄腰深邃眼眸",
        wardrobePrompt = "黑色修身西装"
    )
    private val charB = CharacterAsset(
        id = "c_b",
        projectId = "proj_1",
        name = "林栀",
        roleTag = "女主",
        appearancePrompt = "酒红微卷长发白皙肌肤",
        wardrobePrompt = "米白真丝衬衫"
    )
    private val dualShot = StoryboardShot(
        id = "shot_1",
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 3,
        scale = ShotScale.CU,
        characterIds = listOf("c_a", "c_b"),
        visualPrompt = "陈墨将林栀抵在落地窗边，低头逼近她的耳畔",
        dialogue = "别躲。",
        narration = "雨点敲打玻璃。"
    )

    @Test
    fun legacyShotImageSettingsJsonRemainsUnchanged() {
        val old = """{"prompt":"雨","includeAutomatic":false}"""
        val decoded = Json.decodeFromString<ShotImageSettings>(old)
        assertEquals(old, Json.encodeToString(decoded))
        assertEquals(ToptoonNegativePreset.NONE, decoded.negativePreset)
        assertEquals(TwoShotSpatialAnchor.AUTO, decoded.spatialAnchor)
        assertTrue(decoded.characterWardrobeStates.isEmpty())
    }

    @Test
    fun promptCompilerIsolatesDualCharacterSlotsAsymmetricWardrobeAndNegativePreset() {
        val compiled = PromptCompiler.compileShotPrompt(
            project = project,
            shot = dualShot,
            characters = listOf(charA, charB),
            twoShotStaging = TwoShotStaging.OVER_DOMINANT,
            characterWardrobeStates = mapOf(
                "c_a" to WardrobeDishevelment.NEAT,
                "c_b" to WardrobeDishevelment.DISHEVELED_FLUSHED
            ),
            dominantCharacterId = "c_a",
            spatialAnchor = TwoShotSpatialAnchor.DOMINANT_TOP_RECEPTIVE_BOTTOM,
            negativePreset = ToptoonNegativePreset.TWO_SHOT_ANATOMY,
            povMode = ShotPovMode.OVER_SHOULDER_INTIMATE,
            innerMonologue = "心跳快得几乎藏不住……"
        )
        assertTrue(compiled.prompt.contains("主体A·画面上方主导俯身位"))
        assertTrue(compiled.prompt.contains("主体B·画面下方受制仰视位"))
        assertTrue(compiled.prompt.contains("严格隔离各自发色、发型、瞳色、服饰与体型比例"))
        assertTrue(compiled.prompt.contains("衣着穿戴整洁完好无散乱"))
        assertTrue(compiled.prompt.contains("领口松散贴合肌肤"))
        assertTrue(compiled.prompt.contains("亲密过肩视角"))
        assertTrue(compiled.prompt.contains("心跳快得几乎藏不住"))
        assertTrue(compiled.negativePrompt.contains("双人发色混淆"))
        assertTrue(compiled.negativePrompt.contains("服饰互换"))
    }

    @Test
    fun comicSyncAppliesInnerMonologueSfxStyleAndBubbleTailAndFontScale() {
        val report = ComicShotReport(
            episodeId = "ep_1",
            shots = listOf(dualShot),
            names = mapOf("c_a" to "陈墨", "c_b" to "林栀")
        )
        val panel = ComicPanel(
            id = "p_1",
            panelIndex = 1,
            visualPrompt = dualShot.visualPrompt
        )
        val synced = report.applyToComic(
            panel = panel,
            shot = dualShot,
            field = SyncField.DIALOGUE,
            bubbleStyle = WebtoonBubbleStyle.WHISPER_FLOATING,
            sfxText = "扑通…",
            extraBubbles = listOf(
                WebtoonExtraBubble(
                    speaker = "林栀",
                    text = "别这样…",
                    style = WebtoonBubbleStyle.TREMBLING_EMOTION,
                    fontScale = 0.9f,
                    tailDirection = WebtoonBubbleTailDirection.RIGHT
                )
            ),
            innerMonologue = "他的呼吸太近了",
            sfxStylePreset = WebtoonSfxStylePreset.HEARTBEAT_GLOW,
            primaryBubbleFontScale = 1.15f,
            primaryBubbleTailDirection = WebtoonBubbleTailDirection.LEFT
        )
        val primary = synced.bubbles.first { it.text == "别躲。" }
        assertEquals(1.15f, primary.fontScale, 0.01f)
        assertEquals(WebtoonBubbleTailDirection.LEFT.tailTowardX, primary.tailTowardX)

        val extra = synced.bubbles.first { it.text == "别这样…" }
        assertEquals(0.9f, extra.fontScale, 0.01f)
        assertEquals(WebtoonBubbleTailDirection.RIGHT.tailTowardX, extra.tailTowardX)

        val monologue = synced.bubbles.firstOrNull { it.type == ComicBubbleType.THOUGHT }
        assertNotNull(monologue)
        assertEquals("他的呼吸太近了", monologue?.text)

        val sfx = synced.bubbles.firstOrNull { it.type == ComicBubbleType.SFX }
        assertNotNull(sfx)
        assertEquals(ComicSfxFont.HEAVY, sfx?.sfxStyle?.font)
        assertEquals("#FFB3C1", sfx?.captionStyle?.glowColorHex)
    }

    @Test
    fun scriptGeneratorParsesPerCharacterWardrobeAndMonologueAndPov() {
        val item = GeneratedShotItem(
            visualPrompt = "陈墨扣住林栀手腕",
            characterWardrobeStates = mapOf("墨哥" to "NEAT", "林栀" to "SLIGHTLY_LOOSE"),
            innerMonologue = "逃不掉了……",
            povMode = "FIRST_PERSON_SUBJECTIVE",
            sfxText = "咔哒"
        )
        val hint = LlmScriptGenerator.parseShotDirectionHint(item, listOf(charA, charB))
        assertNotNull(hint)
        assertEquals(WardrobeDishevelment.NEAT, hint!!.characterWardrobeStates["c_a"])
        assertEquals(WardrobeDishevelment.SLIGHTLY_LOOSE, hint.characterWardrobeStates["c_b"])
        assertEquals("逃不掉了……", hint.innerMonologue)
        assertEquals(ShotPovMode.FIRST_PERSON_SUBJECTIVE, hint.povMode)
    }

    @Test
    fun slowMotionExpansionParsesJsonAndBuildsLocalFallback() {
        val raw = """
            {
              "rationale": "四拍慢动作推进",
              "beats": [
                {"scale": "CU", "visualPrompt": "第一拍眼神对峙", "cameraAngle": "POV", "povMode": "FIRST_PERSON_SUBJECTIVE"},
                {"scale": "ECU", "visualPrompt": "第二拍手指收紧衣领", "cameraAngle": "DETAIL_INSERT", "sfxText": "沙沙"},
                {"scale": "CU", "visualPrompt": "第三拍耳尖绯红微喘", "innerMonologue": "怎么这么烫", "wardrobeState": "DISHEVELED_FLUSHED"}
              ]
            }
        """.trimIndent()
        val parsed = SingleShotAiRewriter.parseSlowMotionExpansionResponse(raw, dualShot, 3).getOrThrow()
        assertEquals(3, parsed.beats.size)
        assertEquals(ShotPovMode.FIRST_PERSON_SUBJECTIVE, parsed.beats[0].povMode)
        assertEquals("沙沙", parsed.beats[1].sfxText)
        assertEquals("怎么这么烫", parsed.beats[2].innerMonologue)

        val fallback = SingleShotAiRewriter.buildLocalSlowMotionFallback(dualShot, 5)
        assertEquals(5, fallback.beats.size)
        assertEquals(ShotCameraAngle.DETAIL_INSERT, fallback.beats[1].cameraAngle)
    }
}
