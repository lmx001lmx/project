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
    fun `lintPrompt flags severe violence and provides safe sanitized rewrite`() {
        val prompt = "暴雨夜废墟中，刺客挥刀斩首并捅刺敌人，地面喷血，周围躺着尸体。"

        val report = PromptSafetyLintChecker.lintPrompt(prompt, shotId = "shot_1", shotIndex = 1)

        assertFalse(report.isSafe)
        assertTrue(report.hits.any { it.category == PromptRiskCategory.SEVERE_VIOLENCE && it.severity == PromptRiskSeverity.HIGH })
        assertEquals("shot_1", report.shotId)
        assertEquals(1, report.shotIndex)
        assertEquals(prompt, report.originalPrompt)
        assertFalse(report.sanitizedPrompt.contains("斩首"))
        assertFalse(report.sanitizedPrompt.contains("喷血"))
        assertFalse(report.sanitizedPrompt.contains("尸体"))
        assertEquals(report.sanitizedPrompt, PromptSafetyLintChecker.sanitizePrompt(prompt))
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
    fun `lintPrompt flags explicit and suggestive terms while leaving IP names untouched`() {
        val zhReport = PromptSafetyLintChecker.lintPrompt("角色身穿透视装，呈现出迪士尼风格的宫崎骏画面，同时包含全裸和钢铁侠元素。")
        assertFalse(zhReport.isSafe)
        assertTrue(zhReport.hits.any { it.category == PromptRiskCategory.EXPLICIT_SEXUAL && it.severity == PromptRiskSeverity.HIGH })
        assertTrue(zhReport.hits.any { it.category == PromptRiskCategory.SUGGESTIVE_RISK && it.severity == PromptRiskSeverity.MEDIUM })
        assertFalse(zhReport.sanitizedPrompt.contains("全裸"))
        assertFalse(zhReport.sanitizedPrompt.contains("透视装"))
        assertTrue(zhReport.sanitizedPrompt.contains("迪士尼"))

        val ipPrompt = "Disney and Marvel characters, Iron Man in Studio Ghibli style."
        val ipReport = PromptSafetyLintChecker.lintPrompt(ipPrompt)
        assertTrue(ipReport.isSafe)
        assertTrue(ipReport.hits.isEmpty())
        assertEquals(ipPrompt, ipReport.sanitizedPrompt)
    }

    @Test
    fun `lintPrompt does not truncate clean content exactly at length limit`() {
        val prompt = "冷峻对峙，迪士尼风格的宫崎骏画面，保留完整结尾😀"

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
    fun `lintEpisodeShots counts high-risk violence and overlong prompts accurately`() {
        val shots = listOf(
            shot("s1", 1, "电影级35mm写实画面，清晨薄雾中的古镇石板路，温暖晨光。"),
            shot("s2", 2, "暗巷决斗，断肢与血泊触目惊心。"),
            shot("s3", 3, "主角穿着性感撩人的衣裙，带有吉卜力风格氛围。"),
            shot("s4", 4, "漫长史诗空镜描述，云海翻涌与山峦叠嶂。".repeat(30))
        )

        val summary = PromptSafetyLintChecker.lintEpisodeShots(shots, maxPromptLength = 200)

        assertEquals(4, summary.totalShots)
        assertEquals(2, summary.riskyShotCount)
        assertEquals(1, summary.highRiskCount)
        assertEquals(1, summary.mediumRiskCount)
        assertEquals(4, summary.reports.size)
        assertTrue(summary.reports[0].isSafe)
        assertFalse(summary.reports[1].isSafe)
        assertTrue(summary.reports[1].hits.any { it.category == PromptRiskCategory.SEVERE_VIOLENCE })
        assertTrue(summary.reports[2].isSafe)
        assertFalse(summary.reports[3].isSafe)
        assertEquals(shots[3].visualPrompt, summary.reports[3].originalPrompt)
        assertEquals(PromptRiskCategory.LENGTH_OVERFLOW, summary.reports[3].hits.single().category)
        assertTrue(summary.summaryText.contains("共检测 4 个镜头"))
    }
}
