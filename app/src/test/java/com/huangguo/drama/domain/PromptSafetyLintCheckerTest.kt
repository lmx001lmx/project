package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSafetyLintCheckerTest {

    private fun shot(
        id: String,
        shotIndex: Int,
        visualPrompt: String
    ): StoryboardShot =
        StoryboardShot(
            id = id,
            episodeId = "ep_1",
            projectId = "proj_1",
            shotIndex = shotIndex,
            visualPrompt = visualPrompt,
            dialogue = "台词"
        )

    @Test
    fun `lintPrompt preserves violent descriptions without content checks or rewriting`() {
        val prompt = "暴雨夜废墟中，刺客挥刀斩首并捅刺敌人，地面喷血，周围躺着尸体。"

        val report = PromptSafetyLintChecker.lintPrompt(prompt, shotId = "shot_1", shotIndex = 1)

        assertTrue(report.isSafe)
        assertTrue(report.hits.isEmpty())
        assertEquals("shot_1", report.shotId)
        assertEquals(1, report.shotIndex)
        assertEquals(prompt, report.originalPrompt)
        assertEquals(prompt, report.sanitizedPrompt)
        assertEquals(prompt, PromptSafetyLintChecker.sanitizePrompt(prompt))
    }

    @Test
    fun `lintPrompt preserves clean cinematic prompt`() {
        val prompt = "35mm电影级写实镜头，黄昏逆光下的古风庭院，青衫书生推开木门，尘埃在暖金光束中飘浮，缓慢推进特写。"

        val report = PromptSafetyLintChecker.lintPrompt(prompt)

        assertTrue(report.isSafe)
        assertTrue(report.hits.isEmpty())
        assertEquals(prompt, report.sanitizedPrompt)
    }

    @Test
    fun `lintPrompt reports overflow and keeps full original with a shortening suggestion`() {
        val prompt = "电影级写实质感，暴雨夜霓虹街头，主角撑伞缓步前行，镜头缓慢推进，光影层次分明。".repeat(25)
        assertTrue(prompt.length > 800)

        val report = PromptSafetyLintChecker.lintPrompt(prompt, maxPromptLength = 800)

        assertFalse(report.isSafe)
        assertEquals(prompt, report.originalPrompt)
        assertEquals(1, report.hits.size)
        assertEquals(PromptRiskCategory.LENGTH_OVERFLOW, report.hits.single().category)
        assertEquals(PromptRiskSeverity.MEDIUM, report.hits.single().severity)
        assertTrue(report.sanitizedPrompt.length <= 800)
        assertTrue(report.sanitizedPrompt.isNotEmpty())
    }

    @Test
    fun `lintPrompt preserves sensitive descriptions and IP names`() {
        val prompts = listOf(
            "角色身穿透视装，呈现出迪士尼风格的宫崎骏画面，同时包含全裸和钢铁侠元素。",
            "Disney and Marvel characters, Iron Man in Studio Ghibli style."
        )

        for (prompt in prompts) {
            val report = PromptSafetyLintChecker.lintPrompt(prompt)

            assertTrue(report.isSafe)
            assertTrue(report.hits.isEmpty())
            assertEquals(prompt, report.originalPrompt)
            assertEquals(prompt, report.sanitizedPrompt)
            assertEquals(prompt, PromptSafetyLintChecker.sanitizePrompt(prompt))
        }
    }

    @Test
    fun `lintPrompt does not expand or truncate content exactly at length limit`() {
        val prompt = "斩首、喷血、尸体，迪士尼风格的宫崎骏画面，保留完整结尾😀"

        val report = PromptSafetyLintChecker.lintPrompt(prompt, maxPromptLength = prompt.length)

        assertTrue(report.isSafe)
        assertTrue(report.hits.isEmpty())
        assertEquals(prompt, report.sanitizedPrompt)
        assertEquals(prompt, PromptSafetyLintChecker.sanitizePrompt(prompt, prompt.length))
    }

    @Test
    fun `shortening never splits a UTF-16 surrogate pair at the length limit`() {
        assertEquals("a", PromptSafetyLintChecker.sanitizePrompt("a😀尾", maxPromptLength = 2))
        assertEquals("a😀", PromptSafetyLintChecker.sanitizePrompt("a😀尾", maxPromptLength = 3))
        assertEquals("", PromptSafetyLintChecker.sanitizePrompt("😀尾", maxPromptLength = 1))
        assertEquals("😀", PromptSafetyLintChecker.sanitizePrompt("😀", maxPromptLength = 2))
    }

    @Test
    fun `lintPrompt accepts empty input and normalizes nonpositive limits`() {
        assertTrue(PromptSafetyLintChecker.lintPrompt("", maxPromptLength = 0).isSafe)
        assertEquals("", PromptSafetyLintChecker.sanitizePrompt("", maxPromptLength = 0))
        assertEquals("a", PromptSafetyLintChecker.sanitizePrompt("ab", maxPromptLength = -1))
        assertEquals(
            PromptRiskCategory.LENGTH_OVERFLOW,
            PromptSafetyLintChecker.lintPrompt("ab", maxPromptLength = 0).hits.single().category
        )
    }

    @Test
    fun `lintEpisodeShots counts only overlong prompts and preserves short content`() {
        val shots = listOf(
            shot("s1", 1, "电影级35mm写实画面，清晨薄雾中的古镇石板路，温暖晨光。"),
            shot("s2", 2, "暗巷决斗，断肢与血泊触目惊心。"),
            shot("s3", 3, "主角穿着性感撩人的衣裙，带有吉卜力风格氛围。"),
            shot("s4", 4, "漫长史诗空镜描述，云海翻涌与山峦叠嶂。".repeat(30))
        )

        val summary = PromptSafetyLintChecker.lintEpisodeShots(shots, maxPromptLength = 200)

        assertEquals(4, summary.totalShots)
        assertEquals(1, summary.riskyShotCount)
        assertEquals(0, summary.highRiskCount)
        assertEquals(1, summary.mediumRiskCount)
        assertEquals(4, summary.reports.size)
        for (index in 0..2) {
            assertTrue(summary.reports[index].isSafe)
            assertTrue(summary.reports[index].hits.isEmpty())
            assertEquals(shots[index].visualPrompt, summary.reports[index].sanitizedPrompt)
        }
        assertFalse(summary.reports[3].isSafe)
        assertEquals(shots[3].visualPrompt, summary.reports[3].originalPrompt)
        assertEquals(PromptRiskCategory.LENGTH_OVERFLOW, summary.reports[3].hits.single().category)
        assertTrue(summary.summaryText.contains("共检测 4 个镜头"))
        assertTrue(summary.summaryText.contains("1 个超长提示词"))
    }
}
