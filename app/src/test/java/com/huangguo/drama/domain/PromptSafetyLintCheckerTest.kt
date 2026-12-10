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
    fun `lintPrompt detects high risk gore terms and rewrites into cinematic safe visuals`() {
        val rawPrompt = "暴雨夜废墟中，刺客挥刀斩首并捅刺敌人，地面喷血，周围躺着尸体。"

        val report = PromptSafetyLintChecker.lintPrompt(
            prompt = rawPrompt,
            shotId = "shot_1",
            shotIndex = 1
        )

        assertFalse(report.isSafe)
        assertEquals("shot_1", report.shotId)
        assertEquals(1, report.shotIndex)
        assertEquals(rawPrompt, report.originalPrompt)
        assertTrue(report.hits.isNotEmpty())
        assertTrue(
            report.hits.all {
                it.category == PromptRiskCategory.GORE_VIOLENCE &&
                    it.severity == PromptRiskSeverity.HIGH
            }
        )
        assertEquals(setOf("斩首", "捅刺", "喷血", "尸体"), report.hits.map { it.matchedTerm }.toSet())

        // 改写结果不应再残留高危血腥原词，并包含影视化安全表达
        assertFalse(report.sanitizedPrompt.contains("斩首"))
        assertFalse(report.sanitizedPrompt.contains("捅刺"))
        assertFalse(report.sanitizedPrompt.contains("喷血"))
        assertFalse(report.sanitizedPrompt.contains("尸体"))
        assertTrue(report.sanitizedPrompt.contains("剪影") || report.sanitizedPrompt.contains("光影"))
        assertEquals(report.sanitizedPrompt, PromptSafetyLintChecker.sanitizePrompt(rawPrompt))
    }

    @Test
    fun `lintPrompt has zero false positives on clean cinematic prompt`() {
        val safePrompt = "35mm电影级写实镜头，黄昏逆光下的古风庭院，青衫书生推开木门，尘埃在暖金光束中飘浮，缓慢推进特写。"

        val report = PromptSafetyLintChecker.lintPrompt(
            prompt = safePrompt,
            shotId = "shot_clean",
            shotIndex = 2
        )

        assertTrue(report.isSafe)
        assertTrue(report.hits.isEmpty())
        assertEquals(safePrompt, report.sanitizedPrompt)
    }

    @Test
    fun `lintPrompt flags LENGTH_OVERFLOW and truncates prompt within maxPromptLength`() {
        val longPrompt = "电影级写实质感，暴雨夜霓虹街头，主角撑伞缓步前行，镜头缓慢推进，光影层次分明。".repeat(25)
        assertTrue(longPrompt.length > 800)

        val report = PromptSafetyLintChecker.lintPrompt(
            prompt = longPrompt,
            shotId = "shot_long",
            shotIndex = 3,
            maxPromptLength = 800
        )

        assertFalse(report.isSafe)
        assertTrue(report.hits.any { it.category == PromptRiskCategory.LENGTH_OVERFLOW })
        assertTrue(report.sanitizedPrompt.length <= 800)
        assertTrue(report.sanitizedPrompt.isNotEmpty())
    }

    @Test
    fun `lintPrompt detects sensitive borderline content and restricted IP terms`() {
        val mixedPrompt = "角色身穿透视装，呈现出迪士尼风格的宫崎骏画面，同时包含全裸和钢铁侠元素。"

        val report = PromptSafetyLintChecker.lintPrompt(mixedPrompt, shotId = "shot_mix", shotIndex = 4)

        assertFalse(report.isSafe)
        val categories = report.hits.map { it.category }.toSet()
        assertTrue(PromptRiskCategory.SENSITIVE_CONTENT in categories)
        assertTrue(PromptRiskCategory.RESTRICTED_IP_CELEBRITY in categories)
        assertFalse(report.sanitizedPrompt.contains("全裸"))
        assertFalse(report.sanitizedPrompt.contains("透视装"))
        assertFalse(report.sanitizedPrompt.contains("迪士尼"))
        assertFalse(report.sanitizedPrompt.contains("宫崎骏"))
        assertFalse(report.sanitizedPrompt.contains("钢铁侠"))
    }

    @Test
    fun `lintEpisodeShots aggregates risk counts and summary across entire episode`() {
        val shots = listOf(
            shot(
                id = "s1",
                shotIndex = 1,
                visualPrompt = "电影级35mm写实画面，清晨薄雾中的古镇石板路，温暖晨光。"
            ),
            shot(
                id = "s2",
                shotIndex = 2,
                visualPrompt = "暗巷决斗，断肢与血泊触目惊心。"
            ),
            shot(
                id = "s3",
                shotIndex = 3,
                visualPrompt = "主角穿着性感撩人的衣裙，带有吉卜力风格氛围。"
            ),
            shot(
                id = "s4",
                shotIndex = 4,
                visualPrompt = "漫长史诗空镜描述，云海翻涌与山峦叠嶂。".repeat(30)
            )
        )

        val summary = PromptSafetyLintChecker.lintEpisodeShots(shots, maxPromptLength = 200)

        assertEquals(4, summary.totalShots)
        assertEquals(3, summary.riskyShotCount)
        assertEquals(2, summary.highRiskCount)   // s2: 断肢(HIGH) + 血泊(HIGH)
        assertEquals(3, summary.mediumRiskCount) // s3: 性感撩人(MEDIUM) + 吉卜力(MEDIUM); s4: LENGTH_OVERFLOW(MEDIUM)
        assertEquals(4, summary.reports.size)
        assertTrue(summary.reports[0].isSafe)
        assertFalse(summary.reports[1].isSafe)
        assertFalse(summary.reports[2].isSafe)
        assertFalse(summary.reports[3].isSafe)
        assertTrue(summary.summaryText.contains("共检测 4 个镜头"))
        assertTrue(summary.summaryText.contains("3 个风险镜头"))
    }
}
