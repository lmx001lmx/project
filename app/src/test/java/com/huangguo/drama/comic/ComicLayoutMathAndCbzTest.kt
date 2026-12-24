package com.huangguo.drama.comic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

class ComicLayoutMathAndCbzTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // 1. computePagePanelRects 全部模板的边界与无重叠验证
    // -------------------------------------------------------------------------

    @Test
    fun illustrationLayoutKeepsOnePanelPerPageAndPreservesTone() {
        val format = ComicFormat.ILLUSTRATION_PAGE
        val panels = List(4) { ComicPanel("p$it", it, visualPrompt = "清晨") }
        val chapter = ComicChapter("ch", "project", 1, "晨", format, panels = panels)
        val pages = chapter.checkedPages()
        assertEquals(panels.map { listOf(it.id) }, pages.map { it.panelIds })
        assertEquals(pages, chapter.readingPages())
        assertTrue(pages.all { it.layoutTemplate == ComicPageLayoutTemplate.FULL_PAGE })
        assertTrue(chapter.isFullPage(panels.first()))
        assertEquals(ComicPanelAspect.PORTRAIT_2_3, ComicScriptAdapter.parsePanelAspect("2:3", format))
        val bw = ComicArtStyle.BW_MANGA_TONE
        assertTrue(panels.first().resolvedEffects(bw).screentone)
        assertEquals(ComicPanelEffects(), panels.first().resolvedEffects(bw, fullPage = true))
        val custom = panels.first().copy(drawnStyle = ComicStyleSnapshot("雾", "柔和明暗"))
        assertTrue(custom.preservesOriginal)
        assertFalse(custom.resolvedEffects(bw).focusLines)
        assertTrue(custom.copy(effects = ComicPanelEffects(speedLines = true)).resolvedEffects(bw).speedLines)
    }
    @Test
    fun computePagePanelRects_allTemplates_withinBoundsAndNonOverlapping() {
        val pageWidth = 1440f
        val pageHeight = 2048f
        val outerMargin = 36f
        val gutter = 20f

        val expectedCounts = mapOf(
            ComicPageLayoutTemplate.STRIP_VERTICAL to 3,
            ComicPageLayoutTemplate.GRID_2X2 to 4,
            ComicPageLayoutTemplate.HERO_TOP_3 to 3,
            ComicPageLayoutTemplate.HERO_BOTTOM_3 to 3,
            ComicPageLayoutTemplate.SPLIT_2 to 2,
            ComicPageLayoutTemplate.CLASSIC_4_UNEVEN to 4,
            ComicPageLayoutTemplate.FULL_PAGE to 1,
            ComicPageLayoutTemplate.DYNAMIC_5 to 5
        )

        assertEquals(
            "应当覆盖 ComicPageLayoutTemplate 全部模板",
            ComicPageLayoutTemplate.entries.size,
            expectedCounts.size
        )

        val splitRects = ComicLayoutEngine.computePagePanelRects(
            template = ComicPageLayoutTemplate.SPLIT_2,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            outerMargin = outerMargin,
            gutter = gutter
        )
        assertEquals(2, splitRects.size)
        val (top, bottom) = splitRects
        for (rect in splitRects) {
            assertEquals(outerMargin, rect.left, 0.01f)
            assertEquals(pageWidth - outerMargin, rect.right, 0.01f)
        }
        assertEquals(outerMargin, top.top, 0.01f)
        assertEquals(pageHeight - outerMargin, bottom.bottom, 0.01f)
        assertEquals(top.height, bottom.height, 0.01f)
        assertEquals(gutter, bottom.top - top.bottom, 0.01f)

        for ((template, expectedCount) in expectedCounts) {
            val rects = ComicLayoutEngine.computePagePanelRects(
                template = template,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                outerMargin = outerMargin,
                gutter = gutter
            )

            assertEquals("模板 $template 分格数量不匹配", expectedCount, rects.size)

            for ((idx, r) in rects.withIndex()) {
                assertTrue("模板 $template 格 $idx 宽度必须大于 0", r.width > 10f)
                assertTrue("模板 $template 格 $idx 高度必须大于 0", r.height > 10f)
                assertTrue("模板 $template 格 $idx left 越界: ${r.left}", r.left >= outerMargin - 0.01f)
                assertTrue("模板 $template 格 $idx top 越界: ${r.top}", r.top >= outerMargin - 0.01f)
                assertTrue(
                    "模板 $template 格 $idx right 越界: ${r.right}",
                    r.right <= pageWidth - outerMargin + 0.01f
                )
                assertTrue(
                    "模板 $template 格 $idx bottom 越界: ${r.bottom}",
                    r.bottom <= pageHeight - outerMargin + 0.01f
                )
            }

            // 两两无重叠
            for (i in rects.indices) {
                for (j in i + 1 until rects.size) {
                    assertFalse(
                        "模板 $template 格 $i 与格 $j 存在重叠: ${rects[i]} vs ${rects[j]}",
                        rects[i].overlaps(rects[j])
                    )
                }
            }
        }
    }

    @Test
    fun dynamicLayoutUsesFirstPanelWeightWithoutOverlappingRows() {
        val baseline = ComicLayoutEngine.computePagePanelRects(
            ComicPageLayoutTemplate.DYNAMIC_5, 1000f, 1500f,
            customPanelWeights = List(5) { 1f }
        )
        val weighted = ComicLayoutEngine.computePagePanelRects(
            ComicPageLayoutTemplate.DYNAMIC_5, 1000f, 1500f,
            customPanelWeights = listOf(3f, 1f, 1f, 1f, 1f)
        )
        assertTrue(weighted[0].height > baseline[0].height)
        assertTrue(weighted[1].height < baseline[1].height)
        assertEquals(baseline[4].bottom, weighted[4].bottom, 0.01f)
        for (i in weighted.indices) {
            for (j in i + 1 until weighted.size) {
                assertFalse(weighted[i].overlaps(weighted[j]))
            }
        }
    }

    @Test
    fun nonFiniteWeightsProduceFinitePanelBounds() {
        for (template in ComicPageLayoutTemplate.entries) {
            val rects = ComicLayoutEngine.computePagePanelRects(
                template, 1000f, 1500f,
                customPanelWeights = listOf(Float.NaN, Float.POSITIVE_INFINITY, 1f, 1f, 1f)
            )
            assertTrue(rects.all {
                it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite()
            })
        }
    }

    @Test
    fun computePagePanelRects_heroAndUnevenTemplates_preserveExpectedProportions() {
        val heroTop = ComicLayoutEngine.computePagePanelRects(
            ComicPageLayoutTemplate.HERO_TOP_3,
            pageWidth = 1000f,
            pageHeight = 1500f
        )
        assertTrue("HERO_TOP_3 顶部主格应宽于底部两格", heroTop[0].width > heroTop[1].width * 1.5f)
        assertTrue("HERO_TOP_3 顶部主格应高于底部两格", heroTop[0].height > heroTop[1].height)

        val heroBottom = ComicLayoutEngine.computePagePanelRects(
            ComicPageLayoutTemplate.HERO_BOTTOM_3,
            pageWidth = 1000f,
            pageHeight = 1500f
        )
        assertTrue("HERO_BOTTOM_3 底部主格应宽于顶部两格", heroBottom[2].width > heroBottom[0].width * 1.5f)
        assertTrue("HERO_BOTTOM_3 底部主格应高于顶部两格", heroBottom[2].height > heroBottom[0].height)

        val uneven = ComicLayoutEngine.computePagePanelRects(
            ComicPageLayoutTemplate.CLASSIC_4_UNEVEN,
            pageWidth = 1000f,
            pageHeight = 1500f
        )
        assertTrue("CLASSIC_4_UNEVEN 上排左宽右窄", uneven[0].width > uneven[1].width)
        assertTrue("CLASSIC_4_UNEVEN 下排左窄右宽", uneven[3].width > uneven[2].width)
    }

    // -------------------------------------------------------------------------
    // 2. resolveBubbleRects 多气泡碰撞避让与不越界验证
    // -------------------------------------------------------------------------

    @Test
    fun resolveBubbleRects_sameAnchorMultipleBubbles_avoidsOverlapAndStaysInBounds() {
        val panelW = 1080f
        val panelH = 1440f

        val bubbles = listOf(
            makeBubble(id = "b1", text = "快退后，结界马上就要破碎了！", type = ComicBubbleType.SHOUT, anchor = ComicBubbleAnchor.TOP_LEFT),
            makeBubble(id = "b2", text = "不行，我不能丢下大家独自逃跑。", type = ComicBubbleType.SPEECH, anchor = ComicBubbleAnchor.TOP_LEFT),
            makeBubble(id = "b3", text = "难道这就是古籍里提到的禁忌之力……", type = ComicBubbleType.THOUGHT, anchor = ComicBubbleAnchor.TOP_LEFT),
            makeBubble(id = "b4", text = "就在那一瞬间，夜空被一道炽白雷光撕裂。", type = ComicBubbleType.NARRATION, anchor = ComicBubbleAnchor.TOP_LEFT)
        )

        val rects = ComicLayoutEngine.resolveBubbleRects(bubbles, panelW, panelH)
        assertEquals(bubbles.size, rects.size)

        for ((i, r) in rects.withIndex()) {
            assertTrue("气泡 $i 宽度应大于 0", r.width > 0f)
            assertTrue("气泡 $i 高度应大于 0", r.height > 0f)
            assertTrue("气泡 $i left 越界: ${r.left}", r.left >= 0f)
            assertTrue("气泡 $i top 越界: ${r.top}", r.top >= 0f)
            assertTrue("气泡 $i right 越界: ${r.right}", r.right <= panelW)
            assertTrue("气泡 $i bottom 越界: ${r.bottom}", r.bottom <= panelH)
        }

        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                assertFalse(
                    "同锚点气泡 $i 与 $j 不应互相遮挡: ${rects[i]} vs ${rects[j]}",
                    rects[i].overlaps(rects[j])
                )
            }
        }
    }

    @Test
    fun resolveBubbleRects_crowdedPanelStressTest_zeroOverlapAndInBounds() {
        val panelW = 720f
        val panelH = 960f

        val bubbles = (1..6).map { i ->
            makeBubble(
                id = "crowded-$i",
                text = "第 $i 句长台词测试：在狭窄的分格里依然需要清晰排版与碰撞避让！",
                type = ComicBubbleType.entries[i % ComicBubbleType.entries.size],
                anchor = ComicBubbleAnchor.CUSTOM,
                normalizedX = 0.5f,
                normalizedY = 0.5f,
                fontScale = 1.25f
            )
        }

        val rects = ComicLayoutEngine.resolveBubbleRects(bubbles, panelW, panelH)
        assertEquals(6, rects.size)

        for ((i, r) in rects.withIndex()) {
            assertTrue("拥挤场景气泡 $i 超出左边界", r.left >= 0f)
            assertTrue("拥挤场景气泡 $i 超出上边界", r.top >= 0f)
            assertTrue("拥挤场景气泡 $i 超出右边界", r.right <= panelW + 0.01f)
            assertTrue("拥挤场景气泡 $i 超出下边界", r.bottom <= panelH + 0.01f)
        }

        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                assertFalse(
                    "拥挤场景气泡 $i 与 $j 发生重叠: ${rects[i]} vs ${rects[j]}",
                    rects[i].overlaps(rects[j])
                )
            }
        }
    }

    @Test
    fun resolveBubbleRects_emptyList_returnsEmpty() {
        assertTrue(ComicLayoutEngine.resolveBubbleRects(emptyList(), 1080f, 1440f).isEmpty())
    }

    // -------------------------------------------------------------------------
    // 3. sliceStripChunks 防 OOM 自动切分验证
    // -------------------------------------------------------------------------

    @Test
    fun sliceStripChunks_splitsByMaxChunkHeightAndCoversAllPanels() {
        val heights = listOf(1400, 1400, 1400, 1400, 1400, 1400, 1400, 1400)
        val gutter = 28
        val maxHeight = 4500

        val chunks = ComicLayoutEngine.sliceStripChunks(
            panelHeights = heights,
            gutterPx = gutter,
            maxChunkHeightPx = maxHeight
        )

        // 3 * 1400 + 2 * 28 = 4256 <= 4500；4 格会超过 4500，因此应分为 3 段：[0..2], [3..5], [6..7]
        assertEquals(listOf(0..2, 3..5, 6..7), chunks)

        for (range in chunks) {
            val totalH = range.sumOf { heights[it] } + (range.last - range.first) * gutter
            assertTrue("分段 $range 高度 $totalH 不得超过上限 $maxHeight", totalH <= maxHeight)
        }
    }

    @Test
    fun sliceStripChunks_oversizedSinglePanel_isolatedWithoutDropping() {
        val heights = listOf(2000, 9500, 1800, 1800)
        val chunks = ComicLayoutEngine.sliceStripChunks(
            panelHeights = heights,
            gutterPx = 28,
            maxChunkHeightPx = 8192
        )

        assertEquals(listOf(0..0, 1..1, 2..3), chunks)
    }

    @Test
    fun sliceStripChunks_emptyList_returnsEmpty() {
        assertTrue(ComicLayoutEngine.sliceStripChunks(emptyList()).isEmpty())
    }

    // -------------------------------------------------------------------------
    // 4. ComicExporter.exportImagesToCbz 真实 ZIP 与 ComicInfo.xml 校验
    // -------------------------------------------------------------------------

    @Test
    fun pdfKeepsFullHeightStripAndUsesDirectionOfEachExport() {
        val strip = writeBlankComicPng(tempFolder.newFile("strip.png"), 1080, 8192)
        val pdf = tempFolder.newFile("strip.pdf")
        ComicExporter.exportImagesToPdf(listOf(strip), pdf, rightToLeft = true)
        val text = pdf.readText(Charsets.ISO_8859_1)
        assertTrue(text.contains("/Width 1080 /Height 8192"))
        assertTrue(text.contains("/Direction /R2L"))
        ComicExporter.exportImagesToPdf(listOf(writeComicTestPng(tempFolder.newFile("ltr.png"))), pdf)
        assertFalse(pdf.readText(Charsets.ISO_8859_1).contains("/Direction /R2L"))
    }

    @Test
    fun pdfPageObjectsReferenceTheOriginalPixelsAndFailurePreservesBothDocuments() {
        val pages = listOf(37, 179).map { writeComicTestPng(tempFolder.newFile("$it.png"), it) }
        val pdf = ComicExporter.exportImagesToPdf(pages, tempFolder.newFile("comic.pdf"))
        val cbz = ComicExporter.exportImagesToCbz(pages, tempFolder.newFile("comic.cbz"))
        val bytes = pdf.readBytes()
        val text = bytes.toString(Charsets.ISO_8859_1)
        val xref = text.substringAfterLast("startxref\n").substringBefore('\n').toInt()
        val lines = text.substring(xref).lines()
        assertEquals("xref", lines.first())
        fun offset(id: Int) = lines[id + 2].take(10).toInt().also { assertTrue(text.startsWith("$id 0 obj", it)) }
        for ((index, page) in pages.withIndex()) {
            val id = 3 + 4 * index
            val resources = text.substring(offset(id), offset(id + 1))
            assertTrue(resources.contains("/Im0 ${id + 2} 0 R"))
            assertTrue(resources.contains("/Contents ${id + 1} 0 R"))
            assertTrue(text.substring(offset(id + 1), offset(id + 2)).contains("/Im0 Do"))
            val start = text.indexOf("stream\n", offset(id + 2)) + 7
            val length = text.substring(offset(id + 3)).lines()[1].toInt()
            val pixels = java.util.zip.InflaterInputStream(bytes.inputStream(start, length)).use { it.readBytes() }
            val source = readComicTestImage(page)
            assertEquals(source.width * source.height * 3, pixels.size)
            var pos = 0
            for (y in 0 until source.height) for (x in 0 until source.width) {
                val color = source.getRGB(x, y)
                for (shift in 16 downTo 0 step 8) assertEquals((color ushr shift).toByte(), pixels[pos++])
            }
        }
        val priorZip = cbz.readBytes()
        val broken = listOf(pages.first(), tempFolder.newFile("missing.png"), pages.last())
        assertTrue(runCatching { ComicExporter.exportImagesToPdf(broken, pdf) }.isFailure)
        assertTrue(runCatching { ComicExporter.exportImagesToCbz(broken, cbz) }.isFailure)
        assertArrayEquals(bytes, pdf.readBytes())
        assertArrayEquals(priorZip, cbz.readBytes())
    }

    @Test
    fun exportImagesToCbz_writesValidZipWithNumberedPagesAndComicInfoXml() {
        val workDir = tempFolder.newFolder("cbz_test")
        val img1 = writeComicTestPng(File(workDir, "page_a.png"), 1)
        val img2 = writeComicTestPng(File(workDir, "page_b.jpg"), 2)
        val img3 = writeComicTestPng(File(workDir, "page_c.png"), 3)
        val img1Bytes = img1.readBytes()
        val img2Bytes = img2.readBytes()
        val img3Bytes = img3.readBytes()

        val chapter = ComicChapter(
            id = "ch-007",
            projectId = "proj-001",
            chapterNumber = 7,
            title = "风雪夜归\u0001 & <古刹惊雷>",
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.entries.first(),
            panels = emptyList(),
            pages = emptyList(),
            exportedStripPaths = emptyList(),
            exportedPdfPath = "",
            exportedCbzPath = "",
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_001_000L
        )

        val outputCbz = File(workDir, "chapter_07.cbz")
        val exported = ComicExporter.exportImagesToCbz(
            chapter = chapter,
            imageFiles = listOf(img1, img2, img3),
            outputCbz = outputCbz
        )

        assertEquals(outputCbz.absolutePath, exported.absolutePath)
        assertTrue("CBZ 文件必须存在且非空", exported.exists() && exported.length() > 0L)

        ZipFile(exported).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            assertEquals(listOf("001.png", "002.png", "003.png", "ComicInfo.xml"), names)

            assertArrayEquals(img1Bytes, zip.getInputStream(zip.getEntry("001.png")).readBytes())
            assertArrayEquals(img2Bytes, zip.getInputStream(zip.getEntry("002.png")).readBytes())
            assertArrayEquals(img3Bytes, zip.getInputStream(zip.getEntry("003.png")).readBytes())

            val xmlEntry = zip.getEntry("ComicInfo.xml")
            assertNotNull("必须包含 ComicInfo.xml 元数据文件", xmlEntry)
            val xmlText = zip.getInputStream(xmlEntry).readBytes().toString(StandardCharsets.UTF_8)

            assertTrue("ComicInfo.xml 必须声明 XML 头", xmlText.startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>"))
            assertTrue("ComicInfo.xml 必须包含正确转义后的标题", xmlText.contains("<Title>风雪夜归 &amp; &lt;古刹惊雷&gt;</Title>"))
            assertTrue("ComicInfo.xml 必须包含章节号", xmlText.contains("<Number>7</Number>"))
            assertTrue("ComicInfo.xml 必须包含精确页数", xmlText.contains("<PageCount>3</PageCount>"))
            assertTrue("ComicInfo.xml 必须包含 Manga 标记", xmlText.contains("<Manga>Yes</Manga>"))
            val expectedBw = if (chapter.artStyle.isMonochrome) "Yes" else "No"
            assertTrue("ComicInfo.xml 必须包含黑白标记", xmlText.contains("<BlackAndWhite>$expectedBw</BlackAndWhite>"))
        }
    }

    private fun makeBubble(
        id: String,
        text: String,
        type: ComicBubbleType,
        anchor: ComicBubbleAnchor,
        normalizedX: Float = anchor.defaultX,
        normalizedY: Float = anchor.defaultY,
        tailTowardX: Float = 0.5f,
        tailTowardY: Float = 0.55f,
        fontScale: Float = 1.0f
    ): ComicSpeechBubble {
        return ComicSpeechBubble(
            id = id,
            speaker = "主角",
            text = text,
            type = type,
            anchor = anchor,
            normalizedX = normalizedX,
            normalizedY = normalizedY,
            tailTowardX = tailTowardX,
            tailTowardY = tailTowardY,
            fontScale = fontScale
        )
    }
}
