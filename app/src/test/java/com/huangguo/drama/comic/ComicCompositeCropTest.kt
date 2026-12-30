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

    @Test
    fun computeFocalCropBounds_andCompositeRect_respectFocusAndGeometryOverrides() {
        val renderer = ComicPageRenderer()
        // Right-biased face (focusX = 0.8) in 1000x1000 square cropped to 360x1000 tall split
        val rightFocus = renderer.computeFocalCropBounds(1000, 1000, 360f, 1000f, focusX = 0.8f, focusY = 0.5f)
        assertEquals(620, rightFocus[0])
        assertEquals(980, rightFocus[2])

        // Top-biased face (focusY = 0.1) in 750x1000 portrait cropped to 360x300 wide inset
        val topFocus = renderer.computeFocalCropBounds(750, 1000, 360f, 300f, focusX = 0.5f, focusY = 0.1f)
        assertEquals(0, topFocus[1])
        assertEquals(625, topFocus[3])

        // Adjustable secondary ratio on vertical split (0.42 -> left edge at 58% of 1000 = 580)
        val splitRect = renderer.computeCompositeSecondaryRect(
            com.huangguo.drama.domain.model.WebtoonCompositeLayout.SPLIT_VERTICAL_LR,
            left = 0f, top = 0f, width = 1000f, height = 1200f,
            secondaryRatio = 0.42f
        )
        assertEquals(580f, splitRect.left, 0.5f)
        assertEquals(1000f, splitRect.right, 0.5f)

        // Gutter floating bubble sits cleanly inside the gutter below panel
        val floating = ComicLayoutEngine.computeFloatingBubbleRect(
            bubble = ComicSpeechBubble(
                id = "g1", text = "别走。",
                anchor = ComicBubbleAnchor.GUTTER_BOTTOM,
                placementZone = ComicBubblePlacementZone.GUTTER_BELOW
            ),
            panelLeft = 32f, panelTop = 200f, panelWidth = 900f, panelHeight = 1000f,
            gapAbove = 60f, gapBelow = 140f, stripWidth = 964f, stripHeight = 1800f
        )
        assertEquals(true, floating.centerY > 1200f)
    }
}
