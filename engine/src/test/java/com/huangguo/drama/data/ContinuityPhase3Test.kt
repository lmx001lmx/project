package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelQualityReport
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicRepair
import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.StateProvenance
import com.huangguo.drama.domain.model.StateProvenanceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuityPhase3Test {

    @Test
    fun comicRepair_distinguishesLocalizedDefectsFromGlobalFailures() {
        val panel = ComicPanel(
            id = "p1",
            panelIndex = 0,
            visualPrompt = "林渊拔剑对峙",
            characterNames = listOf("林渊"),
            sceneName = "客栈"
        )
        val localizedHand = ComicPanelQualityReport(
            panelId = "p1",
            panelIndex = 0,
            passed = false,
            score = 52,
            summary = "林渊手指畸变多指",
            issues = listOf("手部多出一根手指"),
            status = ComicQualityStatus.VISION_FAILED
        )
        assertTrue(ComicRepair.isLocalizedDefect(localizedHand))
        val instruction = ComicRepair.localizedRegionEditInstruction(panel, localizedHand)
        assertTrue(instruction.contains("保持原有构图"))
        assertTrue(instruction.contains("180°轴线"))

        val localizedText = localizedHand.copy(summary = "右上角出现乱码水印", issues = listOf("水印文字"))
        assertTrue(ComicRepair.isLocalizedDefect(localizedText))

        val globalStyle = localizedHand.copy(summary = "整体画风与黑白网点不符", issues = listOf("画风跑偏"))
        assertFalse(ComicRepair.isLocalizedDefect(globalStyle))

        val unreadable = localizedHand.copy(summary = "图片文件不存在", issues = listOf("图片文件不存在"))
        assertFalse(ComicRepair.isLocalizedDefect(unreadable))

        val visionError = localizedHand.copy(status = ComicQualityStatus.VISION_ERROR)
        assertFalse(ComicRepair.isLocalizedDefect(visionError))

        val tooManyIssues = localizedHand.copy(issues = listOf("多指", "服装走样", "背景错", "乱码水印"))
        assertFalse(ComicRepair.isLocalizedDefect(tooManyIssues))
    }

    @Test
    fun qualityGate_hardAnchorsPreserveEmptyDigestAndChangeWhenProvided() {
        val gate = ComicQualityGate(llmBackend = null)
        val panel = ComicPanel(id = "p1", panelIndex = 0, visualPrompt = "雨夜持剑", characterNames = listOf("林渊"))
        val base = gate.reviewDigest(panel, ComicArtStyle.MANHWA_PAINTED, null, "")
        val emptyAnchors = gate.reviewDigest(panel, ComicArtStyle.MANHWA_PAINTED, null, "", hardAnchors = emptyList())
        val withAnchors = gate.reviewDigest(
            panel,
            ComicArtStyle.MANHWA_PAINTED,
            null,
            "",
            hardAnchors = listOf("林渊：玄色劲装", "林渊：左臂绷带", "暴雨", "被截断的第四项")
        )
        assertEquals(base, emptyAnchors)
        assertNotEquals(base, withAnchors)
    }

    @Test
    fun resolvePdHardAnchors_keepsTopThreeHighSalienceConfirmedVisualStates() {
        val prov = StateProvenance(StateProvenanceKind.INHERITED_PREV_EPISODE, 1)
        val resolved = ResolvedShotContinuity(
            episodeId = "ep_2",
            episodeNumber = 2,
            shotIndex = 1,
            activeStates = listOf(
                ActiveContinuityState("COSTUME|c1|", ContinuityV2Category.COSTUME, "c1", "林渊", "", "玄色劲装", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.CONFIRMED, prov),
                ActiveContinuityState("DAMAGE_TIER|c1|", ContinuityV2Category.DAMAGE_TIER, "c1", "林渊", "", "破甲血迹", 2, null, PersistenceScope.SCENE, SalienceLevel.HIGH, ReviewStatus.AUTO_ACCEPTED, prov),
                ActiveContinuityState("WEATHER_TIME|GLOBAL|", ContinuityV2Category.WEATHER_TIME, "GLOBAL", "全局", "", "暴雨", null, null, PersistenceScope.SCENE, SalienceLevel.HIGH, ReviewStatus.AUTO_ACCEPTED, prov),
                ActiveContinuityState("PROP|c1|ring", ContinuityV2Category.PROP, "c1", "林渊", "ring", "银戒", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.AUTO_ACCEPTED, prov),
                ActiveContinuityState("PROP|c1|cup", ContinuityV2Category.PROP, "c1", "林渊", "cup", "低显著茶杯", null, null, PersistenceScope.SCENE, SalienceLevel.LOW, ReviewStatus.AUTO_ACCEPTED, prov),
                ActiveContinuityState("INJURY_MAKEUP|c1|x", ContinuityV2Category.INJURY_MAKEUP, "c1", "林渊", "x", "待确认伤", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.PENDING_REVIEW, prov),
                ActiveContinuityState("RELATIONSHIP_ADDRESS|c1|c2", ContinuityV2Category.RELATIONSHIP_ADDRESS, "c1", "林渊", "c2", "苏师姐", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.CONFIRMED, prov)
            )
        )
        val anchors = resolvePdHardAnchors(resolved)
        assertEquals(listOf("林渊：玄色劲装", "林渊：Lv.2 破甲血迹", "暴雨"), anchors)
    }
}
