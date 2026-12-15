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
    fun `mention order is stable and repeated speakers remain distinct`() {
        val text = "林清音说道：「先走。」顾明轩问道：「去哪？」林清音答道：「码头。」"

        assertEquals(
            listOf("林清音", "顾明轩"),
            NovelCharacterNameExtractor.findNames(text)
        )
        assertTrue(NovelCharacterNameExtractor.findMentions(text).count { it.name == "林清音" } >= 2)
    }
}
