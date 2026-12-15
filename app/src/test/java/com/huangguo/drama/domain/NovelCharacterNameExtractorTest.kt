package com.huangguo.drama.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelCharacterNameExtractorTest {

    @Test
    fun `explicit speakers survive intervening actions and speech adverbs`() {
        val text = """
            夜色笼罩着天穹宴会厅，沈砚舟推开雕花大门。
            林清音抬头看着来人，轻声说道：「你终于回来了。」
            顾明轩冷笑一声，转身望向天穹宴会厅外的暴雨，开口问道：「旧账怎么算？」
            苏晚晴沉声道：“现在就走。”
            谢无咎：「留下证据。」
        """.trimIndent()

        val names = NovelCharacterNameExtractor.findNames(text)

        assertTrue(names.containsAll(listOf("林清音", "顾明轩", "苏晚晴", "谢无咎")))
        assertFalse(names.any { it.contains("夜色") || it.contains("来人") })
    }

    @Test
    fun `poses scenery and narrative fragments are never promoted to characters`() {
        val screenshotRegression = """
            单膝跪地，周围并坐，铺的边缘。
            单膝跪地说道：「我不会走。」
            周围并坐问道：「怎么办？」
            铺的边缘：「只是场景。」
            他们转身，女人抬头，众人沉默，周围看着，门口走进。
        """.trimIndent()

        val names = NovelCharacterNameExtractor.findNames(screenshotRegression)

        assertFalse(names.contains("单膝跪地"))
        assertFalse(names.contains("周围并坐"))
        assertFalse(names.contains("铺的边缘"))
        assertFalse(names.contains("他们转身"))
        assertFalse(names.contains("众人沉默"))
        assertFalse(names.contains("周围看着"))
    }

    @Test
    fun `ordinary verbs and the noun answer never supply a name from the preceding characters`() {
        val text = """
            她再三试图说服同事，把话岔开说起了天气。一天里会说多少次呢？
            不管怎么往好了说，之前说过的话也收不回来。
            他给了肯定的回答。没等到一个像样的回答，她带着笑容继续说道：“别再跟我说了。”
            讨论结束前，小组代表终于获得答复。
        """.trimIndent()
        assertEquals(emptyList<String>(), NovelCharacterNameExtractor.findNames(text))
        val fragments = listOf("三番试图", "把话岔开", "一天里会", "么往好了", "之前", "了肯定的", "像样的回", "笑容继续", "再跟我")
        fragments.forEach { fragment ->
            assertTrue(fragment, NovelCharacterNameExtractor.isNarrativeFragment(fragment))
            assertTrue(fragment, NovelCharacterNameExtractor.findNames("${fragment}说道：\"是的。\"").isEmpty())
        }
    }

    @Test
    fun `introductions postposed speakers and repeated subjects retain source offsets`() {
        val text = """
            “我叫姜秀妍。”
            "快走。"韩智宇回答。只见欧阳明月低声问：“去哪儿？”
            “艾琳·贝尔，等等！”艾琳·贝尔走到门边。
            李允熙的手在发抖。有人看向李允熙。沈舟推开大门。
        """.trimIndent()
        val mentions = NovelCharacterNameExtractor.findMentions(text)
        assertEquals(listOf("姜秀妍", "韩智宇", "欧阳明月", "艾琳·贝尔", "李允熙"), mentions.map { it.name }.distinct())
        assertTrue(mentions.all { text.startsWith(it.name, it.start) })
        assertEquals(listOf("艾琳·贝尔", "李允熙"), NovelCharacterNameExtractor.rankedNames(text).take(2))
    }

    @Test
    fun `summary names must appear in the source and skip description lists`() {
        val text = "晚报登出了温澜和云璃的合影。两人之前去过江南。"
        val summary = "【核心人物】温澜（记者、江南、主角）、云璃（朋友）、叶舟、之前\n【时代与世界观】江南"
        assertEquals(listOf("温澜", "云璃"), NovelCharacterNameExtractor.namesFromSummary(summary, text))
    }

    @Test
    fun `a speech verb cannot become part of a caption name`() {
        val text = "林青说道：“稍等。”韩智宇说：“好。”谢无咎：「走吧。」之前说道：“不行。”"
        assertEquals(listOf("林青", "韩智宇", "谢无咎"), NovelCharacterNameExtractor.findMentions(text).map { it.name })
    }

    @Test
    fun `mention order is stable and repeated speakers remain distinct`() {
        val text = "林清音说道：「先走。」顾明轩问道：「去哪？」林清音答道：「码头。」"

        assertEquals(
            listOf("林清音", "顾明轩"),
            NovelCharacterNameExtractor.findNames(text)
        )
        assertTrue(NovelCharacterNameExtractor.findMentions(text).count { it.name == "林清音" } >= 2)
    }
}
