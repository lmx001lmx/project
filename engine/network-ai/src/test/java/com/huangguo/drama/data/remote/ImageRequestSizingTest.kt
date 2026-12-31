package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ImageRequestSizingTest {
    private val config = ImageModelConfig(
        providerType = ImageProviderType.OPENAI_COMPAT,
        modelName = "doubao-seedream-5-5-261028"
    )

    @Test fun seedream55RaisesLegacyPortraitLandscapeAndUltrawideSizes() {
        assertEquals("960x1280", modelCompatibleImageSize(config, "768x1024"))
        assertEquals("1280x960", modelCompatibleImageSize(config, "1024x768"))
        assertEquals("1736x744", modelCompatibleImageSize(config, "1344x576"))
    }

    @Test fun allComicRatiosStayWithinSeedream55PixelRangeWithoutChangingRatio() {
        val sizes = listOf("1024x768", "768x1024", "1024x1024", "1280x720", "1344x576", "720x1280")
        for (size in sizes) {
            val (w, h) = size.split('x').map { it.toInt() }
            val (outW, outH) = modelCompatibleImageSize(config, size).split('x').map { it.toInt() }
            assertTrue(outW.toLong() * outH in 921_600L..8_294_400L)
            assertEquals(w.toLong() * outH, h.toLong() * outW)
        }
    }

    @Test fun validCustomSizesAndResolutionTiersArePreserved() {
        for (size in listOf("960x1280", "1536x2048", "1280x720", "720x1280", "1024x1024", "2880x2880", "1K", "1.5K", "2K")) {
            assertEquals(size, modelCompatibleImageSize(config, size))
        }
    }

    @Test fun otherSeedreamVersionsAndProvidersKeepTheirSizes() {
        for (model in listOf("doubao-seedream-3-0-t2i-250415", "flux-edit", "my-seedream-5-5-lookalike")) {
            assertEquals("768x1024", modelCompatibleImageSize(config.copy(modelName = model), "768x1024"))
        }
        assertEquals("768x1024", modelCompatibleImageSize(config.copy(providerType = ImageProviderType.DASHSCOPE_WANX_IMG), "768x1024"))
    }

    @Test fun seedream4And5RaiseSmallPresetsAndRespectPixelCaps() {
        for (model in listOf("doubao-seedream-4-0-260415", "ark/doubao-seedream-5-0-pro-260628", "Seedream-5.0-flash")) {
            assertEquals("960x1280", modelCompatibleImageSize(config.copy(modelName = model), "768x1024"))
        }
        assertEquals("2880x2880", modelCompatibleImageSize(config, "4096x4096"))
        assertEquals("1280x960", modelCompatibleImageSize(config, "1280×960"))
    }

    @Test fun providerPrefixedAndCaseInsensitiveModelIdsMatch() {
        assertEquals("960x1280", modelCompatibleImageSize(config.copy(modelName = "bytedance/SEEDREAM-5.5"), "768x1024"))
        assertEquals("960x1280", modelCompatibleImageSize(config.copy(modelName = "DOUBAO-SEEDREAM-5-5-261028"), "768x1024"))
    }

    @Test fun separatorAndInvalidInputHandlingIsBounded() {
        assertEquals("960x1280", modelCompatibleImageSize(config, " 768 * 1024 "))
        for (size in listOf("auto", "", "0x1024", "-1x1024", "999999999999x1024", "broken")) {
            assertEquals(size, modelCompatibleImageSize(config, size))
        }
    }

    @Test fun coprimeCustomSizeDoesNotExpandBeyondMaximumPixelCount() {
        val result = modelCompatibleImageSize(config, "701x1000")
        val (width, height) = result.split('x').map { it.toInt() }
        assertTrue(width.toLong() * height in 921_600L..8_294_400L)
        assertTrue(abs(width.toDouble() / height - 0.701) < 0.01)
    }
}
