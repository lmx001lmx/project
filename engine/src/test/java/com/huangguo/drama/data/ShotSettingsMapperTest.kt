package com.huangguo.drama.data

import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.domain.model.AspectSpec
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.PromptDirectiveSpec
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.createDramaJson
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShotSettingsMapperTest {

    @Serializable
    private data class CoerceSample(
        val ratio: ComicAspectRatio = ComicAspectRatio.PORTRAIT_3_4,
        val flag: Boolean = true
    )

    @Test
    fun toRewriteContextAndMergeProposalPreserveCameraAngleAndLightingPreset() {
        val shot = StoryboardShot(
            id = "s1",
            projectId = "p1",
            episodeId = "e1",
            shotIndex = 1,
            visualPrompt = "old",
            dialogue = "hi"
        )
        val initial = ShotImageSettings(
            cameraAngle = ShotCameraAngle.LOW_ANGLE,
            lightingPreset = WebtoonLightingPreset.FLUSHED_CLOSEUP
        )

        val ctx = ShotSettingsMapper.toRewriteContext(
            projectTitle = "测试",
            episodeTitle = "第1集",
            previousShot = null,
            currentShot = shot,
            nextShot = null,
            settings = initial
        )
        assertEquals(ShotCameraAngle.LOW_ANGLE, ctx.cameraAngle)
        assertEquals(WebtoonLightingPreset.FLUSHED_CLOSEUP, ctx.lightingPreset)

        val proposal = ShotRewriteProposal(
            visualPrompt = "new",
            dialogue = "hello",
            rationale = "test",
            cameraAngle = ShotCameraAngle.HIGH_ANGLE,
            lightingPreset = WebtoonLightingPreset.FLUSHED_CLOSEUP
        )
        val merged = ShotSettingsMapper.mergeProposal(
            base = ShotImageSettings(),
            proposal = proposal
        )
        assertEquals(ShotCameraAngle.HIGH_ANGLE, merged.cameraAngle)
        assertEquals(WebtoonLightingPreset.FLUSHED_CLOSEUP, merged.lightingPreset)
    }

    @Test
    fun sharedSpecsAndCreateDramaJsonWorkAsExpected() {
        val lightingSpec: PromptDirectiveSpec = WebtoonLightingPreset.FLUSHED_CLOSEUP
        assertEquals(WebtoonLightingPreset.FLUSHED_CLOSEUP.positiveDirective, lightingSpec.promptDirective)
        assertTrue(lightingSpec.hasDirective)

        val aspectSpec: AspectSpec = ComicAspectRatio.PORTRAIT_3_4
        assertEquals("3:4", aspectSpec.ratioLabel)

        val json = createDramaJson()
        val decoded = json.decodeFromString(
            CoerceSample.serializer(),
            """{"ratio":"UNKNOWN_VALUE","flag":null,"extra":123}"""
        )
        assertEquals(ComicAspectRatio.PORTRAIT_3_4, decoded.ratio)
        assertTrue(decoded.flag)
    }
}
