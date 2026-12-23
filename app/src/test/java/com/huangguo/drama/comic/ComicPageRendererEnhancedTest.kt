package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicPageRendererEnhancedTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun illustrationKeepsWholeArtworkAndOverlaysColorWithoutChangingSource() {
        val source = writeComicTestPng(tempFolder.newFile("art.png"), 190)
        val bytes = source.readBytes()
        val panel = ComicPanel("p", 0, visualPrompt = "forest", aspect = ComicPanelAspect.PORTRAIT_2_3,
            status = ComicPanelStatus.READY, imagePath = source.path)
        val chapter = ComicChapter("ch", "project", 1, "晨", ComicFormat.ILLUSTRATION_PAGE,
            ComicArtStyle.BW_MANGA_TONE, panels = listOf(panel))
        val renderer = ComicPageRenderer()
        val file = renderer.renderMangaPages(chapter, tempFolder.newFolder("pages"), pageWidth = 1448).single()
        val page = readComicTestImage(file)
        assertEquals(1448, page.width)
        assertEquals(2048, page.height)
        // A wide original sits within the portrait sheet with white space above and below.
        assertEquals(0xffffff, page.getRGB(724, 170) and 0xffffff)
        val center = page.getRGB(724, 1024)
        assertTrue(((center ushr 16) and 255) > ((center ushr 8) and 255) + 100)
        val caption = ComicSpeechBubble("s", text = "HELLO", caption = ComicCaption.BLUE)
        val proof = renderer.renderPanelWithBubbles(panel.copy(bubbles = listOf(caption)),
            targetWidth = 720, artStyle = chapter.artStyle, fullPage = true)
        try {
            val pixels = IntArray(proof.width * proof.height)
            proof.getPixels(pixels, 0, proof.width, 0, 0, proof.width, proof.height)
            assertTrue(pixels.any { (it and 255) > ((it ushr 16) and 255) + 60 })
        } finally { proof.recycle() }
        assertTrue(bytes.contentEquals(source.readBytes()))
    }

    @Test
    fun panelEffectsAndSfxAreIndependentNonDestructiveLayers() {
        val bottom = writeComicTestPng(File(tempFolder.root, "base.png"))
        val bytes = bottom.readBytes()
        val panel = ComicPanel("p", 0, visualPrompt = "", imagePath = bottom.absolutePath)
        fun render(value: ComicPanel): IntArray {
            val bitmap = ComicPageRenderer().renderPanelWithBubbles(value, 600)
            return try {
                IntArray(bitmap.width * bitmap.height).also {
                    bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                }
            } finally { bitmap.recycle() }
        }
        val original = render(panel)
        assertTrue(original.contentEquals(render(panel.copy(effects = ComicPanelEffects()))))
        for (effects in listOf(ComicPanelEffects(speedLines = true), ComicPanelEffects(focusLines = true),
            ComicPanelEffects(screentone = true))) {
            assertFalse(original.contentEquals(render(panel.copy(effects = effects))))
        }
        val sfx = ComicSpeechBubble("sfx", text = "BANG", type = ComicBubbleType.SFX)
        val styled = sfx.copy(sfxStyle = ComicSfxStyle(ComicSfxFont.SERIF, 40f, 1.8f))
        assertFalse(render(panel.copy(bubbles = listOf(sfx))).contentEquals(render(panel.copy(bubbles = listOf(styled)))))
        assertTrue(bytes.contentEquals(bottom.readBytes()))
    }

    @Test
    fun localPlacementReadsOnlyPanelsWithAvailableArtAndDialogue() = kotlinx.coroutines.runBlocking {
        val image = writeComicTestPng(File(tempFolder.root, "base.png"))
        val panel = ComicPanel("ready", 0, visualPrompt = "", imagePath = image.absolutePath,
            bubbles = listOf(ComicSpeechBubble("text", text = "雨停了")))
        val chapter = ComicChapter("ch", "proj", 1, "", panels = listOf(panel,
            panel.copy(id = "empty", panelIndex = 1, imagePath = ""),
            panel.copy(id = "noText", panelIndex = 2, bubbles = emptyList())))
        val plan = ComicBubblePlacement.plan(chapter)
        assertEquals(setOf("ready"), plan.keys)
        assertEquals(ComicBubbleAnchor.CUSTOM, plan.getValue("ready").single().anchor)
    }

    // -------------------------------------------------------------------------
    // 1. Japanese Manga RTL Panel Rect Mirroring
    // -------------------------------------------------------------------------

    @Test
    fun computePagePanelRects_rightToLeft_mirrorsAllTemplatesWithinBounds() {
        val pageWidth = 1440f
        val pageHeight = 2048f
        val outerMargin = 36f
        val gutter = 20f
        val contentLeft = outerMargin
        val contentRight = pageWidth - outerMargin

        for (template in ComicPageLayoutTemplate.entries) {
            val ltr = ComicLayoutEngine.computePagePanelRects(
                template = template,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                outerMargin = outerMargin,
                gutter = gutter,
                rightToLeft = false
            )
            val rtl = ComicLayoutEngine.computePagePanelRects(
                template = template,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                outerMargin = outerMargin,
                gutter = gutter,
                rightToLeft = true
            )

            assertEquals("模板 $template RTL 分格数量应与 LTR 一致", ltr.size, rtl.size)

            for (i in ltr.indices) {
                val expectedLeft = contentRight - (ltr[i].right - contentLeft)
                val expectedRight = contentRight - (ltr[i].left - contentLeft)
                assertEquals("模板 $template 格 $i left 镜像公式不匹配", expectedLeft, rtl[i].left, 0.01f)
                assertEquals("模板 $template 格 $i right 镜像公式不匹配", expectedRight, rtl[i].right, 0.01f)
                assertEquals("模板 $template 格 $i top 应保持不变", ltr[i].top, rtl[i].top, 0.01f)
                assertEquals("模板 $template 格 $i bottom 应保持不变", ltr[i].bottom, rtl[i].bottom, 0.01f)
                assertEquals("模板 $template 格 $i 宽度应保持不变", ltr[i].width, rtl[i].width, 0.01f)

                assertTrue("RTL 格 $i left 不得越界", rtl[i].left >= contentLeft - 0.01f)
                assertTrue("RTL 格 $i right 不得越界", rtl[i].right <= contentRight + 0.01f)
            }

            for (i in rtl.indices) {
                for (j in i + 1 until rtl.size) {
                    assertFalse(
                        "模板 $template RTL 格 $i 与 $j 不得重叠",
                        rtl[i].overlaps(rtl[j])
                    )
                }
            }
        }
    }

    @Test
    fun computePagePanelRects_rightToLeft_gridAndUnevenStartAtTopRight() {
        val gridRtl = ComicLayoutEngine.computePagePanelRects(
            template = ComicPageLayoutTemplate.GRID_2X2,
            pageWidth = 1000f,
            pageHeight = 1400f,
            outerMargin = 40f,
            gutter = 20f,
            rightToLeft = true
        )
        assertTrue("GRID_2X2 RTL 第 1 格应在右上（位于第 2 格右侧）", gridRtl[0].left > gridRtl[1].left)
        assertEquals("GRID_2X2 RTL 第 1 格右边缘应对齐内容区右侧", 960f, gridRtl[0].right, 0.01f)
        assertTrue("GRID_2X2 RTL 第 3 格应在右下（位于第 4 格右侧）", gridRtl[2].left > gridRtl[3].left)

        val unevenRtl = ComicLayoutEngine.computePagePanelRects(
            template = ComicPageLayoutTemplate.CLASSIC_4_UNEVEN,
            pageWidth = 1000f,
            pageHeight = 1400f,
            outerMargin = 40f,
            gutter = 20f,
            rightToLeft = true
        )
        assertTrue("CLASSIC_4_UNEVEN RTL 首格（宽格）应翻转到右上", unevenRtl[0].left > unevenRtl[1].left)
        assertTrue("CLASSIC_4_UNEVEN RTL 首格仍宽于次格", unevenRtl[0].width > unevenRtl[1].width)
    }

    // -------------------------------------------------------------------------
    // 2. ComicInfo.xml YesAndRightToLeft, Series & Writer
    // -------------------------------------------------------------------------

    @Test
    fun buildComicInfoXml_rightToLeftAndMetadata_outputsExpectedTags() {
        val chapter = ComicChapter(
            id = "ch-rtl-1",
            projectId = "proj-default",
            chapterNumber = 3,
            title = "剑影 & 霜雪",
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.BW_MANGA_TONE
        )

        val rtlXml = ComicExporter.buildComicInfoXml(
            chapter = chapter,
            pageCount = 12,
            rightToLeft = true,
            series = "青云剑录",
            writer = "陆沉"
        )
        assertTrue(rtlXml.contains("<Manga>YesAndRightToLeft</Manga>"))
        assertTrue(rtlXml.contains("<Series>青云剑录</Series>"))
        assertTrue(rtlXml.contains("<Writer>陆沉</Writer>"))
        assertTrue(rtlXml.contains("<PageCount>12</PageCount>"))
        assertTrue(rtlXml.contains("<BlackAndWhite>Yes</BlackAndWhite>"))

        val ltrXml = ComicExporter.buildComicInfoXml(
            chapter = chapter,
            pageCount = 5,
            rightToLeft = false
        )
        assertTrue(ltrXml.contains("<Manga>Yes</Manga>"))
        assertFalse(ltrXml.contains("YesAndRightToLeft"))
        assertTrue(ltrXml.contains("<Series>proj-default</Series>"))
    }

    @Test
    fun exportImagesToCbz_rightToLeft_embedsYesAndRightToLeftComicInfo() {
        val workDir = tempFolder.newFolder("cbz_rtl")
        val p1 = writeComicTestPng(File(workDir, "page_001.png"))
        val chapter = ComicChapter(
            id = "ch-rtl-cbz",
            projectId = "series-01",
            chapterNumber = 2,
            title = "暗夜突袭",
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.BW_MANGA_TONE
        )
        val outCbz = File(workDir, "rtl_chapter.cbz")

        ComicExporter.exportImagesToCbz(
            chapter = chapter,
            imageFiles = listOf(p1),
            outputCbz = outCbz,
            rightToLeft = true,
            series = "暗夜编年史",
            writer = "林澈"
        )

        ZipFile(outCbz).use { zip ->
            val xmlEntry = zip.getEntry("ComicInfo.xml")
            assertNotNull(xmlEntry)
            val xml = zip.getInputStream(xmlEntry).readBytes().toString(StandardCharsets.UTF_8)
            assertTrue(xml.contains("<Manga>YesAndRightToLeft</Manga>"))
            assertTrue(xml.contains("<Series>暗夜编年史</Series>"))
            assertTrue(xml.contains("<Writer>林澈</Writer>"))
        }
    }

    // -------------------------------------------------------------------------
    // 3. Vertical CJK Wrapping & Whisper/Shout/Screentone Rendering
    // -------------------------------------------------------------------------

    @Test
    fun layoutVerticalColumns_wrapsParagraphsAndRespectsColumnLimit() {
        val cols = ComicLayoutEngine.layoutVerticalColumns(
            text = "「风起云涌」\n剑指苍穹—…",
            maxCharsPerColumn = 3
        )
        assertEquals(listOf("「风起", "云涌」", "剑指苍", "穹—…"), cols)
        assertEquals(listOf("甲😀", "𠀀乙"), ComicLayoutEngine.layoutVerticalColumns("甲😀𠀀乙", 2))
    }

    @Test
    fun renderPanelWithBubbles_verticalTextAndBwMangaToneAndWhisperHelper_succeeds() {
        val renderer = ComicPageRenderer()
        val panel = ComicPanel(
            id = "panel-bw-1",
            panelIndex = 0,
            aspect = ComicPanelAspect.PORTRAIT_3_4,
            visualPrompt = "dramatic sword clash in rain",
            sceneName = "古寺雨夜",
            imagePath = writeComicTestPng(tempFolder.newFile("speech.png")).path,
            status = ComicPanelStatus.READY,
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "b-speech",
                    text = "「你终于来了」—…",
                    type = ComicBubbleType.SPEECH,
                    anchor = ComicBubbleAnchor.TOP_RIGHT,
                    tailTowardX = 0.5f,
                    tailTowardY = 0.6f
                ),
                ComicSpeechBubble(
                    id = "b-shout",
                    text = "接招吧！",
                    type = ComicBubbleType.SHOUT,
                    anchor = ComicBubbleAnchor.BOTTOM_LEFT,
                    tailTowardX = 0.65f,
                    tailTowardY = 0.55f
                ),
                ComicSpeechBubble(
                    id = "b-narration",
                    text = "（夜雨倾盆而下）",
                    type = ComicBubbleType.NARRATION,
                    anchor = ComicBubbleAnchor.TOP_LEFT
                ),
                ComicSpeechBubble(
                    id = "b-whisper",
                    text = "嘘，别惊动守卫……",
                    type = ComicBubbleType.WHISPER,
                    anchor = ComicBubbleAnchor.BOTTOM_RIGHT,
                    tailTowardX = 0.6f,
                    tailTowardY = 0.7f
                )
            )
        )

        val bitmap = renderer.renderPanelWithBubbles(
            panel = panel,
            targetWidth = 600,
            artStyle = ComicArtStyle.BW_MANGA_TONE,
            verticalText = true
        )
        try {
            assertEquals(600, bitmap.width)
            assertEquals(800, bitmap.height)

            // 直接验证虚线耳语气泡与竖排文本绘制辅助函数在 Canvas 上安全执行
            val canvas = Canvas(bitmap)
            val whisperRect = ComicLayoutEngine.PanelRectF(40f, 300f, 260f, 440f)
            renderer.drawWhisperBubble(canvas, whisperRect, 320f, 480f, 3.5f)
            renderer.drawBubbleText(
                canvas = canvas,
                text = "『别出声……』",
                rect = whisperRect,
                insetX = 20f,
                insetY = 18f,
                baseFontSize = 22f,
                bold = false,
                textColor = 0xFF3A3A44.toInt(),
                verticalText = true
            )
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Custom Strip Height Slicing & Export Format Options
    // -------------------------------------------------------------------------

    @Test
    fun renderWebtoonStrips_customMaxStripHeight_slicesIntoMultipleFilesAndSupportsJpeg() {
        val renderer = ComicPageRenderer()
        val panels = (0 until 4).map { idx ->
            ComicPanel(
                id = "strip-p-$idx",
                panelIndex = idx,
                aspect = ComicPanelAspect.PORTRAIT_3_4,
                visualPrompt = "scene $idx",
                imagePath = writeComicTestPng(tempFolder.newFile("strip-$idx.png")).path,
                status = ComicPanelStatus.READY
            )
        }
        val chapter = ComicChapter(
            id = "ch-strip-custom",
            projectId = "proj-strip",
            chapterNumber = 1,
            title = "条漫切片测试",
            format = ComicFormat.WEBTOON_STRIP,
            artStyle = ComicArtStyle.MANHWA_PAINTED,
            panels = panels
        )

        val dirSmall = tempFolder.newFolder("strips_small_max")
        val smallMaxFiles = renderer.renderWebtoonStrips(
            chapter = chapter,
            outputDir = dirSmall,
            stripWidth = 600,
            authorWatermark = "© Studio",
            maxStripHeightPx = 1800,
            compressionFormat = Bitmap.CompressFormat.JPEG,
            compressionQuality = 85
        )

        val dirDefault = tempFolder.newFolder("strips_default_max")
        val defaultMaxFiles = renderer.renderWebtoonStrips(
            chapter = chapter,
            outputDir = dirDefault,
            stripWidth = 600,
            maxStripHeightPx = 8192
        )

        assertTrue(
            "更小的 maxStripHeightPx 应切分出更多条漫分段: small=${smallMaxFiles.size}, default=${defaultMaxFiles.size}",
            smallMaxFiles.size > defaultMaxFiles.size
        )
        assertTrue(smallMaxFiles.all { it.exists() && it.length() > 0L && it.extension == "jpg" })
        assertTrue(defaultMaxFiles.all { it.exists() && it.length() > 0L && it.extension == "png" })
        smallMaxFiles.forEach {
            assertEquals("jpg", ComicExporter.imageExtension(it))
            assertTrue(readComicTestImage(it).height <= 1800)
        }
        val limited = renderer.renderWebtoonStrips(chapter.copy(panels = listOf(panels.first().copy(
            aspect = ComicPanelAspect.TALL_9_16))), tempFolder.newFolder("limited"), stripWidth = 800, maxStripHeightPx = 640)
        assertTrue(readComicTestImage(limited.single()).height <= 640)
    }

    // -------------------------------------------------------------------------
    // 5. Cover Page + Author Watermark + Single Panel Export
    // -------------------------------------------------------------------------

    @Test
    fun appendedMetadataIsAllowedButATruncatedPngIsRejected() {
        val file = writeComicTestPng(tempFolder.newFile("sample.png"))
        val bytes = file.readBytes()
        file.appendText("metadata")
        assertTrue(ComicExporter.isDecodableImage(file))
        file.writeBytes(bytes.copyOf(bytes.size - 1))
        assertEquals(null, ComicExporter.imageExtension(file))
    }

    @Test
    fun renderMangaPages_withCoverPageAndWatermark_createsCoverFirst() {
        val renderer = ComicPageRenderer()
        val panels = (0 until 3).map { idx ->
            ComicPanel(
                id = "manga-p-$idx",
                panelIndex = idx,
                aspect = ComicPanelAspect.PORTRAIT_3_4,
                visualPrompt = "manga scene $idx",
                sceneName = "场景 $idx",
                status = ComicPanelStatus.READY,
                imagePath = writeComicTestPng(tempFolder.newFile("cover-$idx.png")).path,
                bubbles = listOf(
                    ComicSpeechBubble(
                        id = "mb-$idx",
                        text = "「第${idx + 1}格台词」",
                        type = ComicBubbleType.SPEECH,
                        anchor = ComicBubbleAnchor.TOP_RIGHT
                    )
                )
            )
        }
        val chapter = ComicChapter(
            id = "ch-manga-cover",
            projectId = "proj-manga",
            chapterNumber = 5,
            title = "星海远征",
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.BW_MANGA_TONE,
            panels = panels
        )

        val outDir = tempFolder.newFolder("manga_cover_out")
        val files = renderer.renderMangaPages(
            chapter = chapter,
            outputDir = outDir,
            pageWidth = 720,
            pageHeight = 1024,
            rightToLeft = true,
            verticalText = true,
            includeCoverPage = true,
            authorWatermark = "@HuangguoStudio"
        )

        assertEquals("应包含 1 张封面页 + 1 张正文页", 2, files.size)
        assertEquals("page_000_cover.png", files[0].name)
        assertEquals("page_001.png", files[1].name)
        assertTrue("封面页文件必须存在且非空", files[0].exists() && files[0].length() > 0L)
        assertTrue("正文页文件必须存在且非空", files[1].exists() && files[1].length() > 0L)
    }

    @Test
    fun rtlPageKeepsBothEdgeBubblesWhenTallArtFillsAWideSlot() = kotlinx.coroutines.runBlocking {
        val store = ComicBookStore(tempFolder.root)
        val source = writeComicTestPng(tempFolder.newFile("portrait.png"))
        val hero = ComicPanel("hero", 0, aspect = ComicPanelAspect.TALL_9_16, visualPrompt = "night",
            status = ComicPanelStatus.READY, imagePath = source.path, bubbles = listOf(
                ComicSpeechBubble("top", text = "你好", anchor = ComicBubbleAnchor.TOP_LEFT),
                ComicSpeechBubble("bottom", text = "再见", anchor = ComicBubbleAnchor.BOTTOM_RIGHT)))
        val second = hero.copy(id = "second", panelIndex = 1, bubbles = emptyList())
        val chapter = store.saveChapter(ComicChapter("rtl", "project", 1, "夜", ComicFormat.MANGA_PAGE,
            panels = listOf(hero, second), readingDirection = ComicReadingDirection.RTL,
            pages = listOf(ComicPage(0, ComicPageLayoutTemplate.HERO_TOP_3, listOf(hero.id, second.id)))))
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("unexpected render") })
        val result = pipeline.composeAndExportChapter(chapter.projectId, chapter.id, exportCbz = true,
            options = ComicRenderOptions(includeCoverPage = true, authorWatermark = "Studio"))
        assertEquals(listOf(result.exportedCoverPath, result.pages.single().renderedPagePath), result.renderedImagePaths())
        assertTrue(ComicShareHelper.isSafeExportFile(File(result.exportedCbzPath)))
        val image = readComicTestImage(File(result.pages.single().renderedPagePath))
        val slots = ComicLayoutEngine.computePagePanelRects(ComicPageLayoutTemplate.HERO_TOP_3,
            1440f, 2048f * 0.975f, 1440f * 0.032f, 1440f * 0.016f, rightToLeft = true)
        fun isLight(x: Float, y: Float) = (image.getRGB(x.toInt(), y.toInt()) and 0xff) > 200
        val slot = slots.first()
        for (bubble in ComicLayoutEngine.resolveBubbleRects(hero.bubbles, slot.width, slot.height)) {
            val bright = (bubble.top.toInt() until bubble.bottom.toInt()).sumOf { y ->
                (bubble.left.toInt() until bubble.right.toInt()).count { x -> isLight(slot.left + x, slot.top + y) }
            }
            assertTrue("对话气泡在最终槽位中必须可见", bright > bubble.width * bubble.height * 0.2f)
        }
        assertFalse(isLight(slots[1].centerX, slots[1].centerY))
        assertTrue(isLight(slots[2].centerX, slots[2].centerY))
        ZipFile(result.exportedCbzPath).use { zip ->
            assertTrue(zip.getInputStream(zip.getEntry("001.png")).use { it.readBytes() }.contentEquals(File(result.exportedCoverPath).readBytes()))
            assertTrue(zip.getInputStream(zip.getEntry("ComicInfo.xml")).bufferedReader().readText().contains("YesAndRightToLeft"))
        }
    }

    @Test
    fun renderSinglePanelWithBubbles_writesValidOutputFile() {
        val renderer = ComicPageRenderer()
        val panel = ComicPanel(
            id = "single-p-1",
            panelIndex = 0,
            aspect = ComicPanelAspect.SQUARE_1_1,
            visualPrompt = "hero close-up",
            sceneName = "决战前夜",
            imagePath = writeComicTestPng(tempFolder.newFile("single.png")).path,
            status = ComicPanelStatus.READY,
            bubbles = listOf(
                ComicSpeechBubble(
                    id = "sb-1",
                    text = "「这一战，绝不退缩！」",
                    type = ComicBubbleType.SPEECH,
                    anchor = ComicBubbleAnchor.TOP_LEFT
                )
            )
        )
        val outDir = tempFolder.newFolder("single_panel_out")
        val outFile = File(outDir, "panel_share.png")

        val result = renderer.renderSinglePanelWithBubbles(
            panel = panel,
            artStyle = ComicArtStyle.BW_MANGA_TONE,
            outputFile = outFile,
            verticalText = true
        )

        assertEquals(outFile.absolutePath, result.absolutePath)
        assertTrue("单格导出文件必须存在且非空", result.exists() && result.length() > 0L)
    }

    @Test
    fun composeOmnibusExportWithCoverAndTocPrependsRenderedFrontMatterAndValidatesCount() = kotlinx.coroutines.runBlocking {
        val store = ComicBookStore(tempFolder.root)
        val projectId = "proj_omni_cover"
        val panelImg1 = writeComicTestPng(tempFolder.newFile("omni_p1.png"))
        val panelImg2 = writeComicTestPng(tempFolder.newFile("omni_p2.png"))

        val ch1 = store.saveChapter(
            ComicChapter(
                id = "ch1",
                projectId = projectId,
                chapterNumber = 1,
                title = "风起长安",
                format = ComicFormat.MANGA_PAGE,
                readingDirection = ComicReadingDirection.RTL,
                panels = listOf(ComicPanel("c1_p1", 0, visualPrompt = "风起", status = ComicPanelStatus.READY, imagePath = panelImg1.path)),
                pages = listOf(ComicPage(0, ComicPageLayoutTemplate.GRID_2X2, listOf("c1_p1")))
            )
        )
        val ch2 = store.saveChapter(
            ComicChapter(
                id = "ch2",
                projectId = projectId,
                chapterNumber = 2,
                title = "月落皇城",
                format = ComicFormat.MANGA_PAGE,
                readingDirection = ComicReadingDirection.RTL,
                panels = listOf(ComicPanel("c2_p1", 0, visualPrompt = "月落", status = ComicPanelStatus.READY, imagePath = panelImg2.path)),
                pages = listOf(ComicPage(0, ComicPageLayoutTemplate.GRID_2X2, listOf("c2_p1")))
            )
        )

        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("unexpected image call") })
        val omnibus = pipeline.composeOmnibusExport(
            projectId = projectId,
            chapterIds = listOf(ch1.id, ch2.id),
            omnibusTitle = "长安行·上卷",
            exportPdf = true,
            exportCbz = true,
            includeCoverAndToc = true,
            authorWatermark = "清风"
        )

        assertEquals(4, omnibus.totalPageCount)
        assertEquals(2, omnibus.sourceImagePaths.size)
        val pdfFile = File(omnibus.exportedPdfPath)
        val cbzFile = File(omnibus.exportedCbzPath)
        assertTrue(ComicShareHelper.isSafeExportFile(pdfFile))
        assertTrue(ComicShareHelper.isSafeExportFile(cbzFile))
        assertEquals(4, store.currentOmnibusPageCount(pdfFile))
        assertEquals(4, store.currentOmnibusPageCount(cbzFile))

        ZipFile(cbzFile).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertTrue(names.containsAll(listOf("001.png", "002.png", "003.png", "004.png", "ComicInfo.xml")))
            val coverImg = zip.getInputStream(zip.getEntry("001.png")).use { bytes ->
                tempFolder.newFile("decoded_cover.png").apply { writeBytes(bytes.readBytes()) }
            }
            val tocImg = zip.getInputStream(zip.getEntry("002.png")).use { bytes ->
                tempFolder.newFile("decoded_toc.png").apply { writeBytes(bytes.readBytes()) }
            }
            assertTrue(ComicExporter.isDecodableImage(coverImg))
            assertTrue(ComicExporter.isDecodableImage(tocImg))
        }
    }

    @Test
    fun tonePostProcessPreservesSpotColorAndDesaturatesMutedPixels() {
        val srcFile = tempFolder.newFile("spot_source.png")
        val bmp = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        try {
            // Left half: muted warm gray-brown (low saturation -> becomes neutral gray).
            // Right half: saturated cyan spot color (#3CB4D2 -> saturation ~0.71 -> preserved!).
            val mutedColor = android.graphics.Color.rgb(150, 130, 120)
            val spotCyan = android.graphics.Color.rgb(60, 180, 210)
            for (y in 0 until 240) {
                for (x in 0 until 240) {
                    bmp.setPixel(x, y, if (x < 120) mutedColor else spotCyan)
                }
            }
            srcFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bmp.recycle()
        }
        val panel = ComicPanel(
            id = "p-spot",
            panelIndex = 0,
            visualPrompt = "",
            aspect = ComicPanelAspect.SQUARE_1_1,
            status = ComicPanelStatus.READY,
            imagePath = srcFile.path,
            effects = ComicPanelEffects(
                preserveOriginal = true,
                speedLines = false,
                focusLines = false,
                screentone = false,
                postProcess = ComicTonePostProcess(
                    mode = ComicToneMode.GRAYSCALE_SPOT_COLOR,
                    spotSaturationThreshold = 0.30f,
                    contrast = 1.0f
                )
            )
        )
        val rendered = ComicPageRenderer().renderPanelWithBubbles(panel, targetWidth = 240, fullPage = true)
        try {
            val leftPx = rendered.getPixel(60, 120)
            assertEquals(android.graphics.Color.red(leftPx), android.graphics.Color.green(leftPx))
            assertEquals(android.graphics.Color.green(leftPx), android.graphics.Color.blue(leftPx))

            val rightPx = rendered.getPixel(180, 120)
            assertTrue(
                "Expected cyan spot color retained, got rgb(${android.graphics.Color.red(rightPx)}, ${android.graphics.Color.green(rightPx)}, ${android.graphics.Color.blue(rightPx)})",
                android.graphics.Color.blue(rightPx) > android.graphics.Color.red(rightPx) + 60
            )
        } finally {
            rendered.recycle()
        }
    }

    @Test
    fun typographyFallbackAndCaptionStyleRenderWithoutCrashing() {
        val fallbackStyle = ComicPageRenderStyle.fromTypography(
            ComicTypographyConfig(
                bodyFontPath = "/nonexistent/font.ttf",
                serifFontPath = "/tmp/not_a_font.txt",
                sfxAccentHex = "#C4516C",
                inkHex = "#1A1A22",
                panelBorderWidthScale = 1.5f
            )
        )
        assertEquals(0xFFC4516C.toInt(), fallbackStyle.sfxAccent)
        assertEquals(0xFF1A1A22.toInt(), fallbackStyle.ink)
        assertEquals(1.5f, fallbackStyle.panelBorderWidthScale, 0.001f)
        assertEquals(null, fallbackStyle.bodyTypeface)
        assertEquals(null, fallbackStyle.serifTypeface)

        val base = writeComicTestPng(tempFolder.newFile("caption_base.png"), 120)
        val bubble = ComicSpeechBubble(
            id = "c1",
            text = "冰裂",
            caption = ComicCaption.ICE_BLUE,
            captionStyle = ComicCaptionStyle(
                fillHex = "#62B1C7",
                outlineHex = "#0E1D2B",
                secondaryOutlineHex = "#FFFFFF",
                glowColorHex = "#AAE2F0",
                glowRadiusScale = 0.6f,
                gradientEndHex = "#141080",
                strokeScale = 1.1f
            )
        )
        val panel = ComicPanel("p", 0, visualPrompt = "", status = ComicPanelStatus.READY, imagePath = base.path)
        val plain = ComicPageRenderer().renderPanelWithBubbles(panel, targetWidth = 480)
        val styled = ComicPageRenderer().renderPanelWithBubbles(panel.copy(bubbles = listOf(bubble)), targetWidth = 480)
        try {
            val plainPx = IntArray(plain.width * plain.height).also { plain.getPixels(it, 0, plain.width, 0, 0, plain.width, plain.height) }
            val styledPx = IntArray(styled.width * styled.height).also { styled.getPixels(it, 0, styled.width, 0, 0, styled.width, styled.height) }
            assertFalse(plainPx.contentEquals(styledPx))
        } finally {
            plain.recycle()
            styled.recycle()
        }
    }

    @Test
    fun stylePackSnapshotCarriesPostProcessWithPrecedence() {
        val pack = ComicStylePack(
            name = "灰阶点缀",
            prompt = "soft grayscale",
            negativePrompt = "full color",
            accentPaletteHex = listOf("62b1c7"),
            loraName = "ink.safetensors",
            loraWeight = 0.6f,
            tonePostProcess = ComicTonePostProcess.ILLUSTRATION_SPOT_COLOR
        )
        val snap = pack.toSnapshot()
        assertEquals(listOf("#62B1C7"), snap.accentPaletteHex)
        assertEquals(ComicTonePostProcess.ILLUSTRATION_SPOT_COLOR, snap.tonePostProcess)
        val panel = ComicPanel("p", 0, visualPrompt = "scene", drawnStyle = snap)
        assertEquals(ComicTonePostProcess.ILLUSTRATION_SPOT_COLOR, panel.resolvedPostProcess())
        assertEquals(ComicTonePostProcess.DARK_EMOTIONAL, panel.resolvedPostProcess(ComicTonePostProcess.DARK_EMOTIONAL))
        val overrideNone = panel.copy(effects = ComicPanelEffects(postProcess = ComicTonePostProcess(mode = ComicToneMode.NONE, contrast = 1f)))
        assertEquals(null, overrideNone.resolvedPostProcess(ComicTonePostProcess.DARK_EMOTIONAL))
    }
}
