package com.huangguo.drama.data

import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.NovelCharacterNameExtractor
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DuplicateMatchReason
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterExtractionOverhaulTest {

    private fun newGenerator(): LlmScriptGenerator =
        LlmScriptGenerator(HttpAdapterSupport(OkHttpClient())).apply {
            defaultBudgetGate = { _, _ -> }
        }

    @Test
    fun `matcher enforces word middle-dot and single-char boundaries and longest match`() {
        val ann = CharacterAsset("c_ann", "p1", "Ann", "女主", "", "")
        val anna = CharacterAsset("c_anna", "p1", "Anna", "配角", "", "")
        val rain = CharacterAsset("c_rain", "p1", "雨", "配角", "", "")
        val shenShort = CharacterAsset("c_s1", "p1", "沈砚", "配角", "", "")
        val shenFull = CharacterAsset("c_s2", "p1", "沈砚舟", "男主", "", "", aliases = listOf("砚舟"))
        val bell = CharacterAsset("c_bell", "p1", "贝尔", "配角", "", "")

        assertFalse(CharacterNameMatcher.containsBoundarySafe("Anna walked in.", "Ann"))
        assertTrue(CharacterNameMatcher.containsBoundarySafe("Ann, come here.", "Ann"))
        assertFalse(CharacterNameMatcher.containsBoundarySafe("雨夜很冷", "雨"))
        assertTrue(CharacterNameMatcher.containsBoundarySafe("“雨，快走！”", "雨"))
        assertFalse(CharacterNameMatcher.containsBoundarySafe("艾琳·贝尔推开门", "贝尔"))
        assertTrue(CharacterNameMatcher.containsBoundarySafe("贝尔推开门", "贝尔"))

        val matchedFull = CharacterNameMatcher.matchCharactersInText(
            "沈砚舟与Anna站在门前，砚舟回头看了一眼。",
            listOf(ann, anna, rain, shenShort, shenFull, bell),
            minLength = 1
        )
        assertEquals(listOf("c_s2", "c_anna"), matchedFull.map { it.id })
    }

    @Test
    fun `matcher excludes ambiguous aliases and gives canonical names precedence`() {
        val a = CharacterAsset("a", "p1", "顾明轩", "男主", "", "", aliases = listOf("先生", "明轩"))
        val b = CharacterAsset("b", "p1", "周景川", "配角", "", "", aliases = listOf("先生", "林晚"))
        val c = CharacterAsset("c", "p1", "林晚", "女主", "", "")

        val index = CharacterNameMatcher.buildUniqueNameIndex(listOf(a, b, c))
        assertEquals("c", index[CharacterNameMatcher.normalizeDedupKey("林晚")])
        assertNull(index[CharacterNameMatcher.normalizeDedupKey("先生")])
        assertEquals("a", index[CharacterNameMatcher.normalizeDedupKey("明轩")])
        assertEquals(
            listOf("c"),
            CharacterNameMatcher.matchCharacterIdsInText("先生看向林晚。", listOf(a, b, c), minLength = 2)
        )
    }

    @Test
    fun `matcher finds alias and containment duplicates and recommends higher priority target`() {
        val full = CharacterAsset(
            id = "c_full",
            projectId = "p1",
            name = "沈砚舟",
            roleTag = "男主",
            appearancePrompt = "身姿挺拔，眉眼深邃，黑发微湿",
            wardrobePrompt = "玄色风衣",
            referenceImageUrl = "/tmp/ref.png",
            aliases = listOf("阿舟"),
            roleTier = CharacterRoleTier.MAIN
        )
        val aliasStub = CharacterAsset(
            id = "c_alias",
            projectId = "p1",
            name = "阿舟",
            roleTag = "待确认",
            appearancePrompt = "原著人物（阿舟），外貌与神态符合原著描写",
            wardrobePrompt = "契合原著时代与身份的服装",
            roleTier = CharacterRoleTier.SUPPORTING
        )
        val shortStub = CharacterAsset(
            id = "c_short",
            projectId = "p1",
            name = "沈砚",
            roleTag = "待确认",
            appearancePrompt = "原著人物（沈砚），外貌与神态符合原著描写",
            wardrobePrompt = "契合原著时代与身份的服装",
            roleTier = CharacterRoleTier.SUPPORTING
        )
        val generic = CharacterAsset("c_g1", "p1", "先生", "配角", "", "")
        val generic2 = CharacterAsset("c_g2", "p1", "王先生", "配角", "", "")

        val candidates = CharacterNameMatcher.findDuplicateCandidates(listOf(aliasStub, full, shortStub, generic, generic2))
        assertTrue(candidates.any { it.reason == DuplicateMatchReason.EXACT_OR_ALIAS && it.sourceId == "c_alias" && it.targetId == "c_full" })
        assertTrue(candidates.any { it.reason == DuplicateMatchReason.NAME_CONTAINMENT && it.sourceId == "c_short" && it.targetId == "c_full" })
        assertFalse(candidates.any { (it.sourceId == "c_g1" && it.targetId == "c_g2") || (it.sourceId == "c_g2" && it.targetId == "c_g1") })
    }

    @Test
    fun `local extractor rejects generic archetypes and English substrings`() {
        val text = """
            黑衣人沉声道：“把东西交出来。”
            神秘人冷笑道：“晚了。”
            侍卫低声问道：“大人，要追吗？”
            掌柜开口道：“本店打烊了。”
            Another day passed. Then Anna said: "Hello!"
            沈砚舟抬头说道：“走。”
        """.trimIndent()
        val names = NovelCharacterNameExtractor.findNames(text)
        assertFalse(names.contains("黑衣人"))
        assertFalse(names.contains("神秘人"))
        assertFalse(names.contains("侍卫"))
        assertFalse(names.contains("掌柜"))
        assertFalse(names.contains("Another"))
        assertFalse(names.contains("Then"))
        assertTrue(names.contains("沈砚舟"))

        assertTrue(
            NovelCharacterNameExtractor.namesFromSummary(
                "【核心人物】Ann、沈砚舟",
                "Anna walked past沈砚舟。"
            ) == listOf("沈砚舟")
        )
    }

    @Test
    fun `extractStoryBibleWithNames parses structured JSON filters extras and does not mix regex names`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val existing = CharacterAsset(
                id = "c_existing",
                projectId = "p1",
                name = "沈砚舟",
                roleTag = "待确认",
                appearancePrompt = "原著人物（沈砚舟），外貌与神态符合原著描写",
                wardrobePrompt = "契合原著时代与身份的服装",
                aliases = listOf("阿舟"),
                roleTier = CharacterRoleTier.SUPPORTING
            )
            val jsonPayload = """
                {
                  "worldSummary": "民国雨夜港口，冷暖霓虹与石板街巷",
                  "mainPlot": "沈砚舟追查失落的青铜怀表",
                  "keyObjects": ["青铜怀表"],
                  "newCharacters": [
                    {
                      "name": "苏晚晴",
                      "aliases": ["晚晴", "苏小姐"],
                      "roleTag": "报社记者",
                      "tier": "MAIN",
                      "isNamedIndividual": true,
                      "staticAppearance": "24岁，短发清冷，左眉尾有一颗小痣",
                      "dynamicWardrobe": "浅灰风衣",
                      "personalityOrRelation": "与沈砚舟联手追查真相",
                      "evidenceQuote": "苏晚晴举起怀表"
                    },
                    {
                      "name": "码头侍卫",
                      "tier": "MINOR",
                      "isNamedIndividual": true,
                      "evidenceQuote": "码头侍卫喝止众人"
                    },
                    {
                      "name": "无名黑衣人",
                      "tier": "SUPPORTING",
                      "isNamedIndividual": false,
                      "evidenceQuote": "黑衣人闪身离开"
                    },
                    {
                      "name": "虚构反派",
                      "tier": "SUPPORTING",
                      "isNamedIndividual": true,
                      "evidenceQuote": "原文完全没有这句话"
                    },
                    {
                      "name": "阿舟",
                      "tier": "MAIN",
                      "isNamedIndividual": true,
                      "staticAppearance": "28岁，黑发湿冷，轮廓深邃",
                      "evidenceQuote": "阿舟抬眼望向江面"
                    }
                  ],
                  "updatedCharacters": [
                    {
                      "name": "沈砚舟",
                      "aliases": ["沈探长"],
                      "roleTag": "巡捕房探长",
                      "tier": "MAIN",
                      "isNamedIndividual": true,
                      "evidenceQuote": "沈砚舟亮出证件"
                    }
                  ],
                  "scenes": [
                    {
                      "name": "旧码头仓库",
                      "environmentPrompt": "斑驳砖墙与潮湿木箱",
                      "lightingStyle": "暴雨夜昏黄路灯"
                    }
                  ]
                }
            """.trimIndent()
            server.enqueue(
                MockResponse().setBody(
                    """{"choices":[{"message":{"content":${JsonPrimitive(jsonPayload)}}}]}"""
                )
            )
            val source = """
                苏晚晴举起怀表，沈砚舟亮出证件。阿舟抬眼望向江面。
                码头侍卫喝止众人，黑衣人闪身离开。
                顾明轩冷笑一声说道：“你们来晚了。”
            """.trimIndent()
            val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), modelName = "gpt-4o", apiKey = "sk-test")
            val extraction = newGenerator().extractStoryBibleWithNames(
                config = config,
                title = "雨夜怀表",
                genre = DramaGenre.ANCIENT_MYSTERY,
                sampledNovelText = source,
                sourceText = source,
                existingCharacters = listOf(existing)
            ).getOrThrow()

            assertFalse(extraction.local)
            // Remote success must NOT pull regex-extracted "顾明轩" in when LLM omitted it.
            assertEquals(listOf("苏晚晴"), extraction.names)
            assertEquals(listOf("苏晚晴"), extraction.newCharacters.map { it.name })
            assertEquals(listOf("晚晴", "苏小姐"), extraction.newCharacters.first().aliases)
            // Existing "沈砚舟" updated; alias "阿舟" rerouted and merged into updatedCharacters.
            assertEquals(listOf("沈砚舟"), extraction.updatedCharacters.map { it.name })
            assertTrue(extraction.updatedCharacters.first().aliases.contains("沈探长"))
            assertTrue(extraction.updatedCharacters.first().staticAppearance.contains("28岁"))
            assertEquals(listOf("旧码头仓库"), extraction.scenes.map { it.name })
            assertTrue(extraction.text.contains("苏晚晴"))
            assertTrue(extraction.text.contains("民国雨夜港口"))
            assertTrue(extraction.text.contains("青铜怀表"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `extractStoryBibleWithNames legacy plain text fallback does not mix regex names`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val reply = """
                【核心人物】谢无咎（大理寺少卿）
                【时代与世界观】盛唐长安
                【核心设定】青铜密令
            """.trimIndent()
            server.enqueue(
                MockResponse().setBody(
                    """{"choices":[{"message":{"content":${JsonPrimitive(reply)}}}]}"""
                )
            )
            val source = "谢无咎沉声道：“出发。”周捕快大声道：“遵命！”"
            val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), modelName = "deepseek-chat", apiKey = "sk-test")
            val extraction = newGenerator().extractStoryBibleWithNames(
                config = config,
                title = "长安",
                genre = DramaGenre.ANCIENT_MYSTERY,
                sampledNovelText = source,
                sourceText = source
            ).getOrThrow()

            assertFalse(extraction.local)
            assertEquals(listOf("谢无咎"), extraction.names)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `resolveShotCharacterIds and enrichShotCharacterIds bind aliases and strip quoted mentions`() {
        val shen = CharacterAsset("c_shen", "p1", "沈砚舟", "男主", "", "", aliases = listOf("沈探长"))
        val su = CharacterAsset("c_su", "p1", "苏晚晴", "女主", "", "", aliases = listOf("晚晴"))
        val lin = CharacterAsset("c_lin", "p1", "沈砚", "配角", "", "")

        val resolved = newGenerator().resolveShotCharacterIds(
            characterName = "沈探长",
            visualPrompt = "雨夜街巷中沈砚舟撑伞站立",
            characters = listOf(shen, su, lin),
            dialogue = "沈探长：「晚晴还没回来吗？」",
            narration = ""
        )
        assertEquals(listOf("c_shen"), resolved)

        val enriched = enrichShotCharacterIds(
            StoryboardShot(
                id = "s1",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = 1,
                visualPrompt = "室内近景，晚晴翻看旧信",
                dialogue = "晚晴：「沈探长昨天去过码头。」",
                narration = ""
            ),
            listOf(shen, su, lin)
        )
        assertEquals(listOf("c_su"), enriched)
    }

    @Test
    fun `bibleParts splits long chapter on natural boundaries with overlap`() {
        val paragraph = "沈砚舟在雨夜中走到长廊尽头，停下脚步回头望向昏黄的灯笼。\n"
        val longText = paragraph.repeat(420)
        val parts = bibleParts(1, longText, "正文").toList()
        assertTrue("Expected multiple parts, got ${parts.size}", parts.size >= 2)

        val rangeRegex = Regex("""\[(\d+),(\d+)\)""")
        val ranges = parts.map { part ->
            val m = rangeRegex.find(part.label)!!
            m.groupValues[1].toInt() to m.groupValues[2].toInt()
        }
        assertEquals(0, ranges.first().first)
        assertEquals(longText.length, ranges.last().second)
        for (i in 1 until ranges.size) {
            val prevEnd = ranges[i - 1].second
            val currStart = ranges[i].first
            val overlap = prevEnd - currStart
            assertTrue("Expected overlap in 150..650, got $overlap", overlap in 150..650)
            assertTrue("Chunk should end at paragraph/sentence boundary", longText[prevEnd - 1] == '\n' || longText[prevEnd - 1] == '。')
        }
    }
}
