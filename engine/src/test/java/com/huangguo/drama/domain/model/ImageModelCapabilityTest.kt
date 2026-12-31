package com.huangguo.drama.domain.model

import com.huangguo.drama.domain.ProductionCostEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageModelCapabilityTest {

    @Test
    fun explicitModelFamilyOverridesRelayAliases() {
        val sunburstAlias = ImageModelCapabilityRegistry.resolve(
            modelName = "group/2",
            modelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
        )
        assertSame(SunburstImageModelCapability, sunburstAlias)
        assertEquals("2", sunburstAlias.gptImageGeneration("group/2"))
        assertFalse(sunburstAlias.isAgnesImage("group/2"))
        assertFalse(sunburstAlias.isAgnes25Flash("group/2"))
        assertFalse(sunburstAlias.supportsAgnesRatioParam("group/2"))
        assertEquals(1600, sunburstAlias.promptBudgetFor("group/2"))
        assertEquals(0.24, sunburstAlias.openAiCompatPricePerCallCny("group/2")!!, 0.0001)
        assertEquals(3, sunburstAlias.toneReferenceScoreFor("group/2"))
        assertNull(sunburstAlias.maxReferenceImagesCap)
        assertEquals(10, ImageModelCapabilityRegistry.clampReferenceLimit(10, "group/2", ImageModelFamily.GPT_IMAGE_26_SUNBURST))

        val agnesAlias = ImageModelCapabilityRegistry.resolve(
            modelName = "group/t",
            modelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
        )
        assertSame(Agnes25FlashImageModelCapability, agnesAlias)
        assertNull(agnesAlias.gptImageGeneration("group/t"))
        assertTrue(agnesAlias.isAgnesImage("group/t"))
        assertTrue(agnesAlias.isAgnes25Flash("group/t"))
        assertTrue(agnesAlias.supportsAgnesRatioParam("group/t"))
        assertEquals(1050, agnesAlias.promptBudgetFor("group/t"))
        assertEquals(0.06, agnesAlias.openAiCompatPricePerCallCny("group/t")!!, 0.0001)
        assertEquals(1, agnesAlias.toneReferenceScoreFor("group/t"))
        assertEquals(4, agnesAlias.maxReferenceImagesCap)
        assertEquals(4, ImageModelCapabilityRegistry.clampReferenceLimit(10, "group/t", ImageModelFamily.AGNES_IMAGE_25_FLASH))
    }

    @Test
    fun autoModeResolvesKnownDualModelsAndPreservesGptImageMixBoundary() {
        assertSame(SunburstImageModelCapability, ImageModelCapabilityRegistry.resolve("gpt-image-2.6-sunburst"))
        assertSame(Agnes25FlashImageModelCapability, ImageModelCapabilityRegistry.resolve("agnes-image-2.5-flash"))

        assertEquals("1", ImageModelCapabilityRegistry.gptImageGeneration("account/gpt-image-1.5"))
        assertEquals("2", ImageModelCapabilityRegistry.gptImageGeneration("remote/openai/gpt-image-2"))
        assertNull(ImageModelCapabilityRegistry.openAiCompatPricePerCallCny("remote/openai/gpt-image-2"))

        assertNull(ImageModelCapabilityRegistry.gptImageGeneration("group/my-gpt-image-mix"))
        val mixCfg = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "group/my-gpt-image-mix",
            magpieMode = true
        )
        assertTrue(mixCfg.usesReferenceMask())

        val sunburstCfg = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            apiKey = "sk-test",
            modelName = "group/t",
            modelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
        )
        assertEquals(0.24, ProductionCostEstimator.imagePricePerCallCny(sunburstCfg), 0.0001)
    }
}
