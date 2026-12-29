package com.huangguo.drama.comic

import org.junit.Assert.assertEquals
import org.junit.Test

class ComicCompositeCropTest {

    @Test
    fun computeCenterCropBounds_preservesAspectRatioWithoutStretching() {
        val renderer = ComicPageRenderer()
        // 3:4 portrait (750x1000) placed into wide inset (360x300, ratio 1.2) -> crops top/bottom
        val insetCrop = renderer.computeCenterCropBounds(750, 1000, 360f, 300f)
        assertEquals(0, insetCrop[0])
        assertEquals(187, insetCrop[1])
        assertEquals(750, insetCrop[2])
        assertEquals(812, insetCrop[3])

        // 1:1 square (1000x1000) placed into tall vertical split (360x1000, ratio 0.36) -> crops left/right
        val splitCrop = renderer.computeCenterCropBounds(1000, 1000, 360f, 1000f)
        assertEquals(320, splitCrop[0])
        assertEquals(0, splitCrop[1])
        assertEquals(680, splitCrop[2])
        assertEquals(1000, splitCrop[3])

        // Exact aspect match -> full frame untouched
        val exactCrop = renderer.computeCenterCropBounds(800, 1200, 400f, 600f)
        assertEquals(0, exactCrop[0])
        assertEquals(0, exactCrop[1])
        assertEquals(800, exactCrop[2])
        assertEquals(1200, exactCrop[3])
    }
}
