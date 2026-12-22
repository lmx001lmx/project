package com.huangguo.drama.comic

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ComicModelsAndStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun chapterAndSummaryJsonRoundTripPreservesAllFields() {
        val bubble1 = ComicSpeechBubble(
            id = "b1",
            speaker = "林墨",
            text = "这一剑，斩断因果！",
            type = ComicBubbleType.SHOUT,
            anchor = ComicBubbleAnchor.TOP_RIGHT,
            tailTowardX = 0.55f,
            tailTowardY = 0.42f,
            fontScale = 1.25f
        )
        val bubble2 = ComicSpeechBubble(
            id = "b2",
            text = "轰隆——",
            type = ComicBubbleType.SFX,
            anchor = ComicBubbleAnchor.BOTTOM_CENTER
        )
        val bubble3 = ComicSpeechBubble(
            id = "b3",
            speaker = "苏璃",
            text = "小心身后……",
            type = ComicBubbleType.WHISPER,
            anchor = ComicBubbleAnchor.BOTTOM_LEFT
        )
        assertEquals(ComicBubbleAnchor.TOP_RIGHT.defaultX, bubble1.normalizedX, 0.0001f)
        assertEquals(ComicBubbleAnchor.BOTTOM_CENTER.defaultY, bubble2.normalizedY, 0.0001f)
        assertEquals("低语", ComicBubbleType.WHISPER.label)

        val panel1 = ComicPanel(
            id = "p1",
            panelIndex = 0,
            pageIndex = 0,
            aspect = ComicPanelAspect.TALL_9_16,
            visualPrompt = "young swordsman leaping across bamboo forest under moonlight",
            safeZoneHint = "top 30% misty sky clean background",
            cameraAngle = "low angle wide shot",
            characterNames = listOf("林墨", "苏璃"),
            sceneName = "月夜竹林",
            bubbles = listOf(bubble1, bubble2, bubble3),
            imagePath = writeComicTestPng(tempFolder.newFile("p1_r2.png")).absolutePath,
            renderedPath = "/tmp/p1_rendered.png",
            status = ComicPanelStatus.READY,
            qualityScore = 94,
            errorMessage = "",
            revision = 2,
            seed = 424242L,
            historyImagePaths = listOf("/tmp/p1_r1.png")
        )
        val panel2 = ComicPanel(
            id = "p2",
            panelIndex = 1,
            pageIndex = 0,
            aspect = ComicPanelAspect.WIDE_16_9,
            visualPrompt = "ancient stone gate trembling in storm",
            status = ComicPanelStatus.PENDING
        )
        val page = ComicPage(
            pageIndex = 0,
            layoutTemplate = ComicPageLayoutTemplate.HERO_TOP_3,
            panelIds = listOf("p1", "p2"),
            renderedPagePath = "/tmp/page_0.png"
        )
        val chapter = ComicChapter(
            id = "ch_001",
            projectId = "proj_alpha",
            chapterNumber = 1,
            title = "第一章：月夜问道",
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.BW_MANGA_TONE,
            panels = listOf(panel1, panel2),
            pages = listOf(page),
            exportedStripPaths = listOf("/tmp/strip_1.png"),
            exportedPdfPath = "/tmp/ch_001.pdf",
            exportedCbzPath = "/tmp/ch_001.cbz",
            createdAtMs = 1700000000000L,
            updatedAtMs = 1700000005000L,
            readingDirection = ComicReadingDirection.RTL,
            authorName = "清风客",
            seed = 987654321L,
            lastReadPageIndex = 0,
            bookmarkedPageIndices = listOf(0)
        )

        val encoded = json.encodeToString(ComicChapter.serializer(), chapter)
        val decoded = json.decodeFromString(ComicChapter.serializer(), encoded)
        assertEquals(chapter, decoded)

        val summary = chapter.toSummary()
        val encodedSummary = json.encodeToString(ComicChapterSummary.serializer(), summary)
        val decodedSummary = json.decodeFromString(ComicChapterSummary.serializer(), encodedSummary)
        assertEquals(summary, decodedSummary)
        assertEquals(2, decodedSummary.panelCount)
        assertEquals(1, decodedSummary.readyPanelCount)

        assertTrue(ComicArtStyle.BW_MANGA_TONE.isMonochrome)
        assertFalse(ComicArtStyle.MANHWA_PAINTED.isMonochrome)
        assertFalse(ComicArtStyle.GUOFENG_INK.isMonochrome)
    }

    @Test
    fun newEnumsAndLegacyJsonDeserializationDefaultsAreBackwardCompatible() {
        assertEquals("从左到右", ComicReadingDirection.LTR.label)
        assertEquals("日漫从右到左", ComicReadingDirection.RTL.label)
        assertEquals("png", ComicExportFormat.PNG.extension)
        assertEquals("PNG无损", ComicExportFormat.PNG.label)
        assertEquals("jpg", ComicExportFormat.JPEG.extension)
        assertEquals("JPEG轻量", ComicExportFormat.JPEG.label)
        assertEquals("webp", ComicExportFormat.WEBP.extension)
        assertEquals("WebP高清", ComicExportFormat.WEBP.label)
        assertEquals("低语", ComicBubbleType.WHISPER.label)
        assertEquals(3, ComicPageLayoutTemplate.STRIP_VERTICAL.panelCount)

        val legacyChapterJson = """
            {
              "id": "ch_legacy",
              "projectId": "proj_legacy",
              "chapterNumber": 1,
              "title": "旧版章节",
              "format": "MANGA_PAGE",
              "artStyle": "ANIME_CEL",
              "panels": [
                {
                  "id": "p1",
                  "panelIndex": 0,
                  "visualPrompt": "legacy scene"
                }
              ],
              "pages": [
                {
                  "pageIndex": 0,
                  "layoutTemplate": "GRID_2X2",
                  "panelIds": ["p1"]
                }
              ],
              "createdAtMs": 1700000000000,
              "updatedAtMs": 1700000001000
            }
        """.trimIndent()

        val decoded = json.decodeFromString(ComicChapter.serializer(), legacyChapterJson)
        assertEquals(ComicReadingDirection.LTR, decoded.readingDirection)
        assertEquals("", decoded.authorName)
        assertNull(decoded.seed)
        assertEquals(0, decoded.lastReadPageIndex)
        assertEquals(emptyList<Int>(), decoded.bookmarkedPageIndices)
        assertEquals(1, decoded.panels.size)
        assertNull(decoded.panels[0].seed)
        assertEquals(emptyList<String>(), decoded.panels[0].historyImagePaths)
    }

    @Test
    fun compilePanelPromptInjectsStyleCameraSafeZoneAndNoTextConstraint() {
        val panel = ComicPanel(
            id = "p1",
            panelIndex = 0,
            visualPrompt = "silver-haired heroine standing on a rooftop in rain",
            safeZoneHint = "top 25% clean night sky",
            cameraAngle = "dramatic Dutch angle",
            characterNames = listOf("白露"),
            sceneName = "雨夜天台"
        )

        ComicArtStyle.entries.forEach { style ->
            val compiled = style.compilePanelPrompt(panel)
            assertTrue("Missing style prefix for $style", compiled.contains(style.promptPrefix))
            assertTrue("Missing visual prompt for $style", compiled.contains(panel.visualPrompt))
            assertTrue("Missing camera angle for $style", compiled.contains(panel.cameraAngle))
            assertTrue("Missing safe zone hint for $style", compiled.contains(panel.safeZoneHint))
            assertTrue("Missing character name for $style", compiled.contains("白露"))
            assertTrue("Missing scene name for $style", compiled.contains("雨夜天台"))
            assertTrue(
                "Missing mandatory no-text constraint for $style",
                compiled.contains("no text, no speech bubbles, no watermarks, clean comic art")
            )
        }
    }

    @Test
    fun illustrationChapterAndLetteringRoundTrip() {
        val store = ComicBookStore(tempFolder.root)
        val panel = ComicPanel("p", 0, visualPrompt = "林间", drawnStyle = ComicStyleSnapshot("雾", "淡灰"),
            bubbles = listOf(ComicSpeechBubble("s", text = "风起了"),
                ComicSpeechBubble("n", text = "清晨", type = ComicBubbleType.NARRATION)))
        val chapter = ComicChapter("ch", "project", 1, "晨", ComicFormat.ILLUSTRATION_PAGE, panels = listOf(panel))
        val saved = store.saveChapter(chapter.copy(pages = chapter.checkedPages()))
        store.applyBubbleStyleToChapter("project", "ch", 1f, false, ComicBubbleType.SPEECH, saved, ComicCaption.BLUE)
        val restored = checkNotNull(store.loadChapter("project", "ch")).panels.single()
        assertEquals(ComicCaption.BLUE, restored.bubbles.first().caption)
        assertNull(restored.bubbles.last().caption)
        assertEquals(panel.drawnStyle, restored.drawnStyle)
        assertFalse(restored.customStyleApplied)
    }
    @Test
    fun storeAtomicSaveLoadAndOverwriteLeavesNoTempFiles() {
        val store = ComicBookStore(tempFolder.root)
        val original = sampleChapter(id = "ch_01", projectId = "proj_1", chapterNumber = 1, title = "初版")

        store.saveChapter(original)
        val loaded = store.loadChapter("proj_1", "ch_01")
        assertEquals(original, loaded)

        val chapterDir = File(tempFolder.root, "agent_comics/proj_1/ch_01")
        assertTrue(File(chapterDir, "chapter.json").isFile)
        assertFalse(File(chapterDir, "chapter.json.tmp").exists())

        val updated = original.copy(title = "修订版", updatedAtMs = original.updatedAtMs + 1000L)
        store.saveChapter(updated)
        assertEquals(updated.copy(contentVersion = 1), store.loadChapter("proj_1", "ch_01"))
        assertTrue(chapterDir.listFiles().orEmpty().none { it.extension == "tmp" })
        assertNull(store.loadChapter("proj_1", "nonexistent"))
    }

    @Test
    fun listChaptersSortsByChapterNumberAndSummariesCountReadyPanels() {
        val store = ComicBookStore(tempFolder.root)
        val ch3 = sampleChapter(
            id = "ch_3",
            projectId = "proj_sort",
            chapterNumber = 3,
            title = "第三章",
            statuses = listOf(ComicPanelStatus.READY, ComicPanelStatus.READY)
        )
        val ch1 = sampleChapter(
            id = "ch_1",
            projectId = "proj_sort",
            chapterNumber = 1,
            title = "第一章",
            statuses = listOf(ComicPanelStatus.READY, ComicPanelStatus.PENDING)
        )
        val ch2 = sampleChapter(
            id = "ch_2",
            projectId = "proj_sort",
            chapterNumber = 2,
            title = "第二章",
            statuses = listOf(ComicPanelStatus.FAILED)
        )
        val otherProjectChapter = sampleChapter(
            id = "ch_99",
            projectId = "proj_other",
            chapterNumber = 1,
            title = "其他项目"
        )

        val png = writeComicTestPng(tempFolder.newFile("ready.png"))
        fun withImages(chapter: ComicChapter) = chapter.copy(panels = chapter.panels.map {
            if (it.status == ComicPanelStatus.READY) it.copy(imagePath = png.absolutePath) else it
        })
        store.saveChapter(withImages(ch3))
        store.saveChapter(withImages(ch1))
        store.saveChapter(ch2)
        store.saveChapter(otherProjectChapter)

        val listed = store.listChapters("proj_sort")
        assertEquals(listOf(1, 2, 3), listed.map { it.chapterNumber })
        assertEquals(listOf("ch_1", "ch_2", "ch_3"), listed.map { it.id })

        val summaries = store.listChapterSummaries("proj_sort")
        assertEquals(3, summaries.size)
        assertEquals(2, summaries[0].panelCount)
        assertEquals(1, summaries[0].readyPanelCount)
        assertEquals(1, summaries[1].panelCount)
        assertEquals(0, summaries[1].readyPanelCount)
        assertEquals(2, summaries[2].panelCount)
        assertEquals(2, summaries[2].readyPanelCount)
        png.writeText("broken")
        assertTrue(store.listChapterSummaries("proj_sort").all { it.readyPanelCount == 0 })
    }

    @Test
    fun updatePanelAndUpdatePanelBubblesPersistChangesAndInvalidateContainingPage() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = sampleChapter(
            id = "ch_edit",
            projectId = "proj_edit",
            chapterNumber = 1,
            title = "气泡编辑测试"
        ).copy(
            format = ComicFormat.MANGA_PAGE,
            pages = listOf(
                ComicPage(
                    pageIndex = 0,
                    layoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
                    panelIds = listOf("p1"),
                    renderedPagePath = "/tmp/page_0.png"
                ),
                ComicPage(
                    pageIndex = 1,
                    layoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
                    panelIds = listOf("p2"),
                    renderedPagePath = "/tmp/page_1.png"
                )
            )
        )
        store.saveChapter(chapter)

        val updatedStatus = store.updatePanel("proj_edit", "ch_edit", "p1") { panel ->
            panel.copy(
                status = ComicPanelStatus.READY,
                qualityScore = 96,
                revision = 2
            )
        }
        assertNotNull(updatedStatus)
        assertEquals(ComicPanelStatus.READY, updatedStatus!!.panels[0].status)
        assertEquals(96, updatedStatus.panels[0].qualityScore)
        assertEquals(ComicPanelStatus.PENDING, updatedStatus.panels[1].status)

        val newBubbles = listOf(
            ComicSpeechBubble(
                id = "b_new",
                speaker = "主角",
                text = "终于找到线索了。",
                type = ComicBubbleType.THOUGHT,
                anchor = ComicBubbleAnchor.TOP_CENTER
            )
        )
        val updatedBubbles = store.updatePanelBubbles("proj_edit", "ch_edit", "p2", newBubbles)
        assertNotNull(updatedBubbles)

        val reloaded = store.loadChapter("proj_edit", "ch_edit")
        assertNotNull(reloaded)
        assertEquals(ComicPanelStatus.READY, reloaded!!.panels[0].status)
        assertEquals(newBubbles, reloaded.panels[1].bubbles)
        assertEquals("", reloaded.pages[0].renderedPagePath)
        assertEquals("", reloaded.pages[1].renderedPagePath)

        assertNull(store.updatePanel("proj_edit", "ch_edit", "missing_panel") { it })
        assertNull(store.updatePanelBubbles("proj_edit", "missing_chapter", "p1", newBubbles))
    }

    @Test
    fun renameChapterTrimsTitleAndRejectsBlank() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = sampleChapter(id = "ch_ren", projectId = "proj_ren", chapterNumber = 1, title = "原标题")
        store.saveChapter(chapter)

        val renamed = store.renameChapter("proj_ren", "ch_ren", "  新标题：破晓  ")
        assertNotNull(renamed)
        assertEquals("新标题：破晓", renamed!!.title)
        assertEquals("新标题：破晓", store.loadChapter("proj_ren", "ch_ren")!!.title)

        assertNull(store.renameChapter("proj_ren", "missing_ch", "有效标题"))
        assertThrowsIllegalArgument { store.renameChapter("proj_ren", "ch_ren", "   ") }
    }

    @Test
    fun addPanelReindexesUpdatesPagesAndInvalidatesRenderedPages() {
        val store = ComicBookStore(tempFolder.root)
        val mangaChapter = sampleChapter(
            id = "ch_add_manga",
            projectId = "proj_add",
            chapterNumber = 1,
            title = "页漫增格",
            statuses = listOf(ComicPanelStatus.READY, ComicPanelStatus.READY, ComicPanelStatus.READY)
        ).copy(
            format = ComicFormat.MANGA_PAGE,
            pages = listOf(
                ComicPage(
                    pageIndex = 0,
                    layoutTemplate = ComicPageLayoutTemplate.HERO_TOP_3,
                    panelIds = listOf("p1", "p2", "p3"),
                    renderedPagePath = "/tmp/p0.png"
                )
            )
        )
        store.saveChapter(mangaChapter)

        // Append when last page is at capacity -> creates a new page and clears renderedPagePath.
        val p4 = ComicPanel(id = "p4", panelIndex = 99, visualPrompt = "panel 4")
        val afterAppend = store.addPanel("proj_add", "ch_add_manga", p4)
        assertNotNull(afterAppend)
        assertEquals(listOf("p1", "p2", "p3", "p4"), afterAppend!!.panels.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), afterAppend.panels.map { it.panelIndex })
        assertEquals(2, afterAppend.pages.size)
        assertEquals(listOf("p4"), afterAppend.pages[1].panelIds)
        assertEquals(1, afterAppend.panels[3].pageIndex)
        assertTrue(afterAppend.pages.all { it.renderedPagePath.isEmpty() })

        // Insert at index 1 -> inserted before p2 on page 0.
        val pMid = ComicPanel(id = "p_mid", panelIndex = 0, visualPrompt = "inserted panel")
        val afterInsert = store.addPanel("proj_add", "ch_add_manga", pMid, insertAtIndex = 1)
        assertNotNull(afterInsert)
        assertEquals(listOf("p1", "p_mid", "p2", "p3", "p4"), afterInsert!!.panels.map { it.id })
        assertEquals(listOf(0, 1, 2, 3, 4), afterInsert.panels.map { it.panelIndex })
        assertEquals(listOf("p1", "p_mid", "p2"), afterInsert.pages[0].panelIds)
        assertEquals(afterInsert.panels.map { it.id }, afterInsert.checkedPages().flatMap { it.panelIds })
        assertEquals(0, afterInsert.panels[1].pageIndex)

        // Duplicate panel ID should throw.
        assertThrowsIllegalArgument {
            store.addPanel("proj_add", "ch_add_manga", ComicPanel(id = "p1", panelIndex = 0, visualPrompt = "dup"))
        }
        assertNull(store.addPanel("proj_add", "missing", ComicPanel(id = "p9", panelIndex = 0, visualPrompt = "x")))

        // Webtoon strip mode creates a dedicated page per panel.
        val webtoonChapter = sampleChapter(
            id = "ch_add_webtoon",
            projectId = "proj_add",
            chapterNumber = 2,
            title = "条漫增格"
        ).copy(
            format = ComicFormat.WEBTOON_STRIP,
            pages = listOf(
                ComicPage(0, ComicPageLayoutTemplate.STRIP_VERTICAL, listOf("p1"), "/tmp/w0.png"),
                ComicPage(1, ComicPageLayoutTemplate.STRIP_VERTICAL, listOf("p2"), "/tmp/w1.png")
            )
        )
        store.saveChapter(webtoonChapter)

        val webtoonUpdated = store.addPanel(
            "proj_add",
            "ch_add_webtoon",
            ComicPanel(id = "p_top", panelIndex = 0, visualPrompt = "opening"),
            insertAtIndex = 0
        )
        assertNotNull(webtoonUpdated)
        assertEquals(listOf("p_top", "p1", "p2"), webtoonUpdated!!.panels.map { it.id })
        assertEquals(listOf(0, 1, 2), webtoonUpdated.panels.map { it.panelIndex })
        assertEquals(listOf(0, 1, 2), webtoonUpdated.pages.map { it.pageIndex })
        assertEquals(listOf(listOf("p_top"), listOf("p1"), listOf("p2")), webtoonUpdated.pages.map { it.panelIds })
        assertTrue(webtoonUpdated.pages.all { it.renderedPagePath.isEmpty() })
    }

    @Test
    fun deletePanelReindexesRemovesEmptyPagesAndInvalidatesRenderedPages() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = sampleChapter(
            id = "ch_del_panel",
            projectId = "proj_del_panel",
            chapterNumber = 1,
            title = "删格测试",
            statuses = listOf(ComicPanelStatus.READY, ComicPanelStatus.READY, ComicPanelStatus.READY)
        ).copy(
            format = ComicFormat.MANGA_PAGE,
            pages = listOf(
                ComicPage(0, ComicPageLayoutTemplate.GRID_2X2, listOf("p1"), "/tmp/pg0.png"),
                ComicPage(1, ComicPageLayoutTemplate.GRID_2X2, listOf("p2", "p3"), "/tmp/pg1.png")
            ),
            lastReadPageIndex = 1,
            bookmarkedPageIndices = listOf(0, 1)
        )
        store.saveChapter(chapter)

        // Delete p1 -> page 0 becomes empty and is removed; page 1 shifts to index 0.
        val updated = store.deletePanel("proj_del_panel", "ch_del_panel", "p1")
        assertNotNull(updated)
        assertEquals(listOf("p2", "p3"), updated!!.panels.map { it.id })
        assertEquals(listOf(0, 1), updated.panels.map { it.panelIndex })
        assertEquals(listOf(0, 0), updated.panels.map { it.pageIndex })
        assertEquals(1, updated.pages.size)
        assertEquals(0, updated.pages[0].pageIndex)
        assertEquals(listOf("p2", "p3"), updated.pages[0].panelIds)
        assertEquals("", updated.pages[0].renderedPagePath)
        assertEquals(0, updated.lastReadPageIndex)
        assertEquals(listOf(0), updated.bookmarkedPageIndices)

        assertNull(store.deletePanel("proj_del_panel", "ch_del_panel", "nonexistent"))
        assertNull(store.deletePanel("proj_del_panel", "missing_ch", "p2"))
    }

    @Test
    fun deletePanelRejectsStaleExpectedChapterAtomically() {
        val store = ComicBookStore(tempFolder.root)
        val initial = store.saveChapter(
            sampleChapter(
                id = "ch_del_atomic",
                projectId = "proj_del_atomic",
                chapterNumber = 1,
                title = "原子删格",
                statuses = listOf(ComicPanelStatus.READY, ComicPanelStatus.READY)
            )
        )
        store.saveChapter(initial.copy(title = "外部已修改"))

        assertThrowsIllegalState {
            store.deletePanel("proj_del_atomic", "ch_del_atomic", "p1", expectedChapter = initial)
        }
        assertEquals(listOf("p1", "p2"), store.loadChapter("proj_del_atomic", "ch_del_atomic")!!.panels.map { it.id })
    }

    @Test
    fun reorderPanelsValidatesIdsReindexesAndInvalidatesRenderedPages() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = sampleChapter(
            id = "ch_reorder",
            projectId = "proj_reorder",
            chapterNumber = 1,
            title = "重排测试",
            statuses = listOf(ComicPanelStatus.READY, ComicPanelStatus.READY, ComicPanelStatus.READY)
        ).copy(
            format = ComicFormat.MANGA_PAGE,
            pages = listOf(
                ComicPage(0, ComicPageLayoutTemplate.GRID_2X2, listOf("p1", "p2"), "/tmp/r0.png"),
                ComicPage(1, ComicPageLayoutTemplate.HERO_TOP_3, listOf("p3"), "/tmp/r1.png")
            )
        )
        store.saveChapter(chapter)

        val reordered = store.reorderPanels("proj_reorder", "ch_reorder", listOf("p3", "p1", "p2"))
        assertNotNull(reordered)
        assertEquals(listOf("p3", "p1", "p2"), reordered!!.panels.map { it.id })
        assertEquals(listOf(0, 1, 2), reordered.panels.map { it.panelIndex })
        assertEquals(listOf("p3", "p1"), reordered.pages[0].panelIds)
        assertEquals(listOf("p2"), reordered.pages[1].panelIds)
        assertEquals(listOf(0, 0, 1), reordered.panels.map { it.pageIndex })
        assertTrue(reordered.pages.all { it.renderedPagePath.isEmpty() })

        assertThrowsIllegalArgument { store.reorderPanels("proj_reorder", "ch_reorder", listOf("p1", "p2")) }
        assertThrowsIllegalArgument { store.reorderPanels("proj_reorder", "ch_reorder", listOf("p1", "p1", "p2")) }
        assertThrowsIllegalArgument { store.reorderPanels("proj_reorder", "ch_reorder", listOf("p1", "p2", "pX")) }
        assertNull(store.reorderPanels("proj_reorder", "missing", listOf("p1")))
    }

    @Test
    fun updatePageLayoutAndInvalidateRenderedPagesWorkCorrectly() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = sampleChapter(
            id = "ch_layout",
            projectId = "proj_layout",
            chapterNumber = 1,
            title = "版式切换测试"
        ).copy(
            format = ComicFormat.MANGA_PAGE,
            pages = listOf(
                ComicPage(0, ComicPageLayoutTemplate.GRID_2X2, listOf("p1"), "/tmp/page0.png"),
                ComicPage(1, ComicPageLayoutTemplate.HERO_TOP_3, listOf("p2"), "/tmp/page1.png")
            )
        )
        store.saveChapter(chapter)

        val layoutUpdated = store.updatePageLayout(
            "proj_layout",
            "ch_layout",
            pageIndex = 0,
            template = ComicPageLayoutTemplate.DYNAMIC_5
        )
        assertNotNull(layoutUpdated)
        assertEquals(ComicPageLayoutTemplate.DYNAMIC_5, layoutUpdated!!.pages[0].layoutTemplate)
        assertEquals("", layoutUpdated.pages[0].renderedPagePath)
        assertEquals("", layoutUpdated.pages[1].renderedPagePath)
        assertNull(store.updatePageLayout("proj_layout", "ch_layout", pageIndex = 9, template = ComicPageLayoutTemplate.GRID_2X2))

        val invalidated = store.invalidateRenderedPages("proj_layout", "ch_layout")
        assertNotNull(invalidated)
        assertTrue(invalidated!!.pages.all { it.renderedPagePath.isEmpty() })
        assertNull(store.invalidateRenderedPages("proj_layout", "missing"))
    }

    @Test
    fun stripBookmarksAndDraftFollowSurvivingPanelThroughDeletion() {
        val store = ComicBookStore(tempFolder.root)
        val original = sampleChapter("ch", "book", 1, "旧稿", List(4) { ComicPanelStatus.PENDING })
        val saved = store.saveChapter(original.copy(
            panels = original.panels.mapIndexed { index, panel -> panel.copy(pageIndex = index) },
            pages = original.panels.mapIndexed { index, panel -> ComicPage(index, ComicPageLayoutTemplate.STRIP_VERTICAL, listOf(panel.id)) },
            lastReadPageIndex = 2, bookmarkedPageIndices = listOf(0, 2)))
        val expected = saved.panels[2]
        val draft = expected.copy(bubbles = listOf(ComicSpeechBubble("b", text = "原话")))
        val changed = store.deletePanel("book", "ch", "p1")!!
        assertEquals(1, changed.lastReadPageIndex)
        assertEquals(listOf(1), changed.bookmarkedPageIndices)
        assertNull(store.updateReadingProgress("book", "ch", 2, listOf(2), saved))
        val moved = changed.panels[1].copy(cameraAngle = "特写")
        val merged = moved.mergeEditorDraft(expected, draft)
        assertEquals(moved.copy(bubbles = draft.bubbles), merged)
        assertThrowsIllegalState {
            moved.copy(bubbles = listOf(ComicSpeechBubble("other", text = "新稿"))).mergeEditorDraft(expected, draft)
        }
    }

    @Test
    fun repeatedExportsRetainMatchingFormatsUntilContentChanges() {
        val store = ComicBookStore(tempFolder.root)
        store.saveChapter(sampleChapter("ch", "book", 1, "作品"))
        fun export(format: String): ComicChapter {
            val task = store.beginTask("book", "ch")
            try {
                val staging = store.stagingDir(task)
                val image = writeComicTestPng(File(staging, "strip.png"))
                fun document(ext: String) = if (format == ext) File(staging, "out.$ext").apply { writeText(ext) } else null
                return store.commitExport(task, staging, listOf(image), document("pdf"), document("cbz"), optionsKey = "same")
            } finally { store.finishTask(task) }
        }
        val pdf = export("pdf").exportedPdfPath
        val cbz = export("cbz").exportedCbzPath
        val images = export("png")
        assertEquals(pdf, images.exportedPdfPath)
        assertEquals(cbz, images.exportedCbzPath)
        assertTrue(File(pdf).isFile && File(cbz).isFile)
        val edited = store.updatePanelBubbles("book", "ch", "p1", listOf(ComicSpeechBubble("b", text = "修改")))!!
        assertTrue(edited.exportPaths().isEmpty())
    }

    @Test
    fun readingProgressAndBookmarksUsePageIdsForSparseOutOfOrderPages() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = store.saveChapter(ComicChapter("ch", "project", 1, "乱序页漫",
            format = ComicFormat.MANGA_PAGE,
            panels = listOf(ComicPanel("first", 0, pageIndex = 2, visualPrompt = "开场"),
                ComicPanel("second", 1, pageIndex = 7, visualPrompt = "结尾")),
            pages = listOf(ComicPage(7, panelIds = listOf("second")), ComicPage(2, panelIds = listOf("first")))))
        val updated = checkNotNull(store.updateReadingProgress("project", "ch", 7, listOf(0, 2, 7, 5), chapter))
        assertEquals(7, updated.lastReadPageIndex)
        assertEquals(listOf(2, 7), updated.bookmarkedPageIndices)
        val stale = chapter.copy(pages = chapter.pages.mapIndexed { index, page -> page.copy(pageIndex = index) })
        assertNull(store.updateReadingProgress("project", "ch", 0, listOf(0), stale))
        assertEquals(updated, store.loadChapter("project", "ch"))
    }

    @Test
    fun stripProgressPersistsForMultiplePanelsOnOnePageAndRejectsStalePanelOrder() {
        val store = ComicBookStore(tempFolder.root)
        val original = sampleChapter("strip", "book", 1, "同页条漫", List(3) { ComicPanelStatus.PENDING })
        val saved = store.saveChapter(original.copy(
            pages = listOf(ComicPage(0, panelIds = original.panels.map { it.id }))
        ))
        val reading = checkNotNull(store.updateReadingProgress("book", "strip", 2, listOf(1, 2), saved))
        assertEquals(2, reading.lastReadPageIndex)
        assertEquals(listOf(1, 2), reading.bookmarkedPageIndices)
        assertEquals(reading, ComicBookStore(tempFolder.root).loadChapter("book", "strip"))

        val reordered = store.saveChapter(reading.copy(
            panels = reading.panels.reversed().mapIndexed { index, panel -> panel.copy(panelIndex = index) }
        ))
        assertEquals(saved.pages.map { it.panelIds }, reordered.pages.map { it.panelIds })
        assertEquals(0, reordered.lastReadPageIndex)
        assertEquals(listOf(0, 1), reordered.bookmarkedPageIndices)
        assertNull(store.updateReadingProgress("book", "strip", 2, listOf(2), reading))

        val deleted = checkNotNull(store.deletePanel("book", "strip", "p2"))
        assertEquals(0, deleted.lastReadPageIndex)
        assertEquals(listOf(0), deleted.bookmarkedPageIndices)
        assertEquals(deleted, ComicBookStore(tempFolder.root).loadChapter("book", "strip"))
    }

    @Test
    fun stripPixelOffsetFollowsPanelAcrossReloadBookmarksAndReorder() {
        val store = ComicBookStore(tempFolder.root)
        val saved = store.saveChapter(sampleChapter("strip", "book", 1, "像素续读"))
        val reading = checkNotNull(store.updateReadingProgress("book", "strip", 1, expectedChapter = saved, panelOffsetPx = 387))
        assertEquals(387, ComicBookStore(tempFolder.root).loadChapter("book", "strip")?.lastReadPanelOffsetPx)
        val bookmarked = checkNotNull(store.updateReadingProgress("book", "strip", 1, listOf(1), reading))
        assertEquals(387, bookmarked.lastReadPanelOffsetPx)
        val reordered = store.saveChapter(bookmarked.copy(
            panels = bookmarked.panels.reversed().mapIndexed { index, panel -> panel.copy(panelIndex = index) }
        ))
        assertEquals(0, reordered.lastReadPageIndex)
        assertEquals(387, reordered.lastReadPanelOffsetPx)
        assertNull(store.updateReadingProgress("book", "strip", 1, expectedChapter = reading, panelOffsetPx = 30))
        val deleted = checkNotNull(store.deletePanel("book", "strip", "p2"))
        assertEquals(0, deleted.lastReadPanelOffsetPx)
        assertEquals(0, store.updateReadingProgress("book", "strip", 0, panelOffsetPx = -1)?.lastReadPanelOffsetPx)
        assertEquals(0, store.updateReadingProgress("book", "strip", 10, panelOffsetPx = 82)?.lastReadPanelOffsetPx)
        val strip = checkNotNull(store.updateReadingProgress("book", "strip", 0, panelOffsetPx = 123))
        assertEquals(0, store.saveChapter(strip.copy(format = ComicFormat.MANGA_PAGE)).lastReadPanelOffsetPx)
        assertEquals(0, store.updateReadingProgress("book", "strip", 0, panelOffsetPx = 65)?.lastReadPanelOffsetPx)
    }

    @Test
    fun repairMarksAreIndependentOfArtworkAndRejectObsoleteEdits() {
        val store = ComicBookStore(tempFolder.root)
        val saved = store.saveChapter(sampleChapter("strip", "book", 1, "批注").copy(
            exportedPdfPath = "published.pdf", exportedVersion = 0,
            pages = listOf(ComicPage(0, panelIds = listOf("p1", "p2"), renderedPagePath = "page.png"))
        ))
        val marked = store.updateRepairNote(saved, "p1", "")
        assertEquals(saved.copy(repairNotes = mapOf("p1" to "")), marked)
        val annotated = store.updateRepairNote(marked, "p1", "  左手  ")
        assertEquals(saved.copy(repairNotes = mapOf("p1" to "左手")), annotated)
        assertEquals(annotated, ComicBookStore(tempFolder.root).loadChapter("book", "strip"))
        assertThrowsIllegalState { store.updateRepairNote(marked, "p1", null) }
        assertThrowsIllegalState { store.updateRepairNote(annotated, "missing", "") }
        assertThrowsIllegalArgument { store.updateRepairNote(annotated, "p1", "a".repeat(501)) }
        val edited = checkNotNull(store.updatePanel("book", "strip", "p1") { it.copy(cameraAngle = "俯拍") })
        assertEquals(annotated.repairNotes, edited.repairNotes)
        assertThrowsIllegalState { store.updateRepairNote(annotated, "p1", null) }
        store.updateRepairNote(edited, "p1", null)
        store.updateReadingProgress("book", "strip", 1, panelOffsetPx = 92)
        val undone = checkNotNull(store.undoChapter("book", "strip"))
        assertTrue(undone.repairNotes.isEmpty())
        assertEquals(92, undone.lastReadPanelOffsetPx)
        store.updateRepairNote(undone, "p2", "背景")
        assertTrue(checkNotNull(store.deletePanel("book", "strip", "p2")).repairNotes.isEmpty())
        assertEquals(mapOf("p2" to "背景"), store.undoChapter("book", "strip")?.repairNotes)
    }

    @Test
    fun readingAnchorsSurviveStripToSparseMangaAndBack() {
        val store = ComicBookStore(tempFolder.root)
        val original = sampleChapter("formats", "book", 1, "格式切换", List(3) { ComicPanelStatus.PENDING })
        val strip = store.saveChapter(original.copy(lastReadPageIndex = 2, bookmarkedPageIndices = listOf(0, 2)))
        val manga = store.saveChapter(strip.copy(
            format = ComicFormat.MANGA_PAGE,
            panels = strip.panels.mapIndexed { index, panel -> panel.copy(pageIndex = if (index == 0) 2 else 7) },
            pages = listOf(ComicPage(7, panelIds = listOf("p2", "p3")), ComicPage(2, panelIds = listOf("p1")))
        ))
        assertEquals(7, manga.lastReadPageIndex)
        assertEquals(listOf(2, 7), manga.bookmarkedPageIndices)
        assertNull(store.updateReadingProgress("book", "formats", 2, listOf(2), strip))

        val restored = store.saveChapter(manga.copy(format = ComicFormat.WEBTOON_STRIP))
        assertEquals(1, restored.lastReadPageIndex)
        assertEquals(listOf(0, 1), restored.bookmarkedPageIndices)
        assertEquals(restored, ComicBookStore(tempFolder.root).loadChapter("book", "formats"))
    }

    @Test
    fun unpaginatedMangaProgressMatchesReaderFallbackPages() {
        val store = ComicBookStore(tempFolder.root)
        val original = sampleChapter("fallback", "book", 1, "未分页", List(5) { ComicPanelStatus.PENDING })
        val saved = store.saveChapter(original.copy(format = ComicFormat.MANGA_PAGE, panels = original.panels.reversed()))
        val updated = checkNotNull(store.updateReadingProgress("book", "fallback", 1, listOf(0, 1, 2), saved))
        assertEquals(1, updated.lastReadPageIndex)
        assertEquals(listOf(0, 1), updated.bookmarkedPageIndices)
        assertEquals(listOf(listOf("p1", "p2", "p3", "p4"), listOf("p5")),
            comicReadingPages(saved.pages, saved.panels).map { it.panelIds })
    }

    @Test
    fun updateReadingProgressSanitizesAndPreservesOptionalBookmarks() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = sampleChapter(
            id = "ch_prog",
            projectId = "proj_prog",
            chapterNumber = 1,
            title = "阅读进度测试",
            statuses = listOf(ComicPanelStatus.READY, ComicPanelStatus.READY, ComicPanelStatus.READY)
        ).copy(
            pages = listOf(
                ComicPage(0, ComicPageLayoutTemplate.STRIP_VERTICAL, listOf("p1")),
                ComicPage(1, ComicPageLayoutTemplate.STRIP_VERTICAL, listOf("p2")),
                ComicPage(2, ComicPageLayoutTemplate.STRIP_VERTICAL, listOf("p3"))
            )
        )
        store.saveChapter(chapter)

        val step1 = store.updateReadingProgress(
            "proj_prog",
            "ch_prog",
            lastReadPageIndex = 2,
            bookmarkedPageIndices = listOf(2, 0, 2, -1, 99)
        )
        assertNotNull(step1)
        assertEquals(2, step1!!.lastReadPageIndex)
        assertEquals(listOf(0, 2), step1.bookmarkedPageIndices)

        // Passing null for bookmarkedPageIndices keeps existing bookmarks; out-of-range pageIndex is clamped.
        val step2 = store.updateReadingProgress(
            "proj_prog",
            "ch_prog",
            lastReadPageIndex = 10,
            bookmarkedPageIndices = null
        )
        assertNotNull(step2)
        assertEquals(2, step2!!.lastReadPageIndex)
        assertEquals(listOf(0, 2), step2.bookmarkedPageIndices)

        val step3 = store.updateReadingProgress("proj_prog", "ch_prog", lastReadPageIndex = -5)
        assertEquals(0, step3!!.lastReadPageIndex)
        assertNull(store.updateReadingProgress("proj_prog", "missing", 1))
    }

    @Test
    fun revertPanelRevisionSwapsImageAndInvalidatesPageCache() {
        val store = ComicBookStore(tempFolder.root)
        val p1r1 = writeComicTestPng(store.panelImageFile("proj_rev", "ch_rev", "p1", 1))
        val p1r2 = store.panelImageFile("proj_rev", "ch_rev", "p1", 2).apply { writeBytes(byteArrayOf(2)) }
        val p1r3 = store.panelImageFile("proj_rev", "ch_rev", "p1", 3).apply { writeBytes(byteArrayOf(3)) }

        val chapter = ComicChapter(
            id = "ch_rev",
            projectId = "proj_rev",
            chapterNumber = 1,
            title = "版本回退测试",
            format = ComicFormat.MANGA_PAGE,
            panels = listOf(
                ComicPanel(
                    id = "p1",
                    panelIndex = 0,
                    visualPrompt = "hero",
                    imagePath = p1r3.absolutePath,
                    renderedPath = "/tmp/p1_rendered.png",
                    status = ComicPanelStatus.FAILED,
                    errorMessage = "bad redraw",
                    revision = 3,
                    historyStyles = listOf(ComicStyleSnapshot("初版", "灰阶")),
                    historyImagePaths = listOf(p1r1.absolutePath, p1r2.absolutePath)
                ),
                ComicPanel(id = "p2", panelIndex = 1, visualPrompt = "villain")
            ),
            pages = listOf(
                ComicPage(0, ComicPageLayoutTemplate.GRID_2X2, listOf("p1"), "/tmp/pg0.png"),
                ComicPage(1, ComicPageLayoutTemplate.GRID_2X2, listOf("p2"), "/tmp/pg1.png")
            )
        )
        store.saveChapter(chapter)

        val reverted = store.revertPanelRevision("proj_rev", "ch_rev", "p1", p1r1.absolutePath)
        assertNotNull(reverted)
        val panel1 = reverted!!.panels[0]
        assertEquals(p1r1.absolutePath, panel1.imagePath)
        assertEquals(ComicStyleSnapshot("初版", "灰阶"), panel1.drawnStyle)
        assertTrue(panel1.historyStyles.isEmpty())
        assertEquals("", panel1.renderedPath)
        assertEquals(ComicPanelStatus.READY, panel1.status)
        assertEquals("", panel1.errorMessage)
        assertEquals(4, panel1.revision)
        assertEquals(listOf(p1r2.absolutePath, p1r3.absolutePath), panel1.historyImagePaths)
        assertEquals("", reverted.pages[0].renderedPagePath)
        assertEquals("", reverted.pages[1].renderedPagePath)
        assertNull(store.revertPanelRevision("proj_rev", "ch_rev", "p1", p1r2.path))

        // Unknown target image path returns null.
        assertNull(store.revertPanelRevision("proj_rev", "ch_rev", "p1", "/tmp/unknown_r9.png"))
        assertNull(store.revertPanelRevision("proj_rev", "ch_rev", "missing_panel", p1r1.absolutePath))
        assertThrowsIllegalArgument { store.revertPanelRevision("proj_rev", "ch_rev", "p1", "   ") }
    }

    @Test
    fun cleanupOldPanelRevisionsDeletesOnlyObsoleteFilesAndPrunesHistory() {
        val store = ComicBookStore(tempFolder.root)
        val p1r1 = store.panelImageFile("proj_clean", "ch_clean", "p1", 1).apply { writeBytes(byteArrayOf(1)) }
        val p1r2 = store.panelImageFile("proj_clean", "ch_clean", "p1", 2).apply { writeBytes(byteArrayOf(2)) }
        val p1r3 = store.panelImageFile("proj_clean", "ch_clean", "p1", 3).apply { writeBytes(byteArrayOf(3)) }
        val p1r4 = store.panelImageFile("proj_clean", "ch_clean", "p1", 4).apply { writeBytes(byteArrayOf(4)) }
        val p1r5 = store.panelImageFile("proj_clean", "ch_clean", "p1", 5).apply { writeBytes(byteArrayOf(5)) }
        val nonRevisionFile = File(store.chapterMediaDir("proj_clean", "ch_clean"), "page_0_cover.png")
            .apply { writeBytes(byteArrayOf(9)) }

        val chapter = ComicChapter(
            id = "ch_clean",
            projectId = "proj_clean",
            chapterNumber = 1,
            title = "清理旧版本测试",
            panels = listOf(
                ComicPanel(
                    id = "p1",
                    panelIndex = 0,
                    visualPrompt = "scene",
                    imagePath = p1r5.absolutePath,
                    status = ComicPanelStatus.READY,
                    revision = 5,
                    historyImagePaths = listOf(
                        p1r1.absolutePath,
                        p1r2.absolutePath,
                        p1r3.absolutePath,
                        p1r4.absolutePath
                    )
                )
            )
        )
        store.saveChapter(chapter)

        val deletedCount = store.cleanupOldPanelRevisions("proj_clean", "ch_clean", keepLatestCount = 2)
        assertEquals(2, deletedCount)
        assertFalse(p1r1.exists())
        assertFalse(p1r2.exists())
        assertTrue(p1r3.exists())
        assertTrue(p1r4.exists())
        assertTrue(p1r5.exists())
        assertTrue(nonRevisionFile.exists())

        val reloaded = store.loadChapter("proj_clean", "ch_clean")
        assertNotNull(reloaded)
        assertEquals(listOf(p1r3.absolutePath, p1r4.absolutePath), reloaded!!.panels[0].historyImagePaths)

        assertEquals(0, store.cleanupOldPanelRevisions("proj_clean", "missing_ch", keepLatestCount = 2))
        assertThrowsIllegalArgument {
            store.cleanupOldPanelRevisions("proj_clean", "ch_clean", keepLatestCount = -1)
        }
    }

    @Test
    fun deleteChapterRemovesMetadataMediaAndExports() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = sampleChapter(id = "ch_del", projectId = "proj_del", chapterNumber = 1, title = "待删除")
        store.saveChapter(chapter)

        val mediaDir = store.chapterMediaDir("proj_del", "ch_del")
        val panelFile = store.panelImageFile("proj_del", "ch_del", "p1", 3)
        panelFile.writeBytes(byteArrayOf(1, 2, 3))
        val exportsDir = store.exportsDir("proj_del", "ch_del")
        val pdfFile = File(exportsDir, "chapter.pdf").apply { writeText("pdf") }

        assertTrue(mediaDir.isDirectory)
        assertEquals("p1_r3.png", panelFile.name)
        assertTrue(panelFile.isFile)
        assertTrue(pdfFile.isFile)

        assertTrue(store.deleteChapter("proj_del", "ch_del"))
        assertNull(store.loadChapter("proj_del", "ch_del"))
        assertFalse(panelFile.exists())
        assertFalse(pdfFile.exists())
        assertFalse(store.deleteChapter("proj_del", "ch_del"))
    }

    @Test
    fun deleteChapterRejectsStaleExpectedChapterWithoutDeletingFiles() {
        val store = ComicBookStore(tempFolder.root)
        val initial = store.saveChapter(
            sampleChapter(id = "ch_del_stale", projectId = "proj_del_stale", chapterNumber = 1, title = "待校验")
        )
        val panelFile = store.panelImageFile("proj_del_stale", "ch_del_stale", "p1", 1).apply {
            writeBytes(byteArrayOf(7, 8, 9))
        }
        val exportsDir = store.exportsDir("proj_del_stale", "ch_del_stale")
        val pdfFile = File(exportsDir, "chapter.pdf").apply { writeText("pdf") }
        val latest = store.saveChapter(initial.copy(title = "已更新"))

        assertThrowsIllegalState {
            store.deleteChapter("proj_del_stale", "ch_del_stale", expectedChapter = initial)
        }
        assertNotNull(store.loadChapter("proj_del_stale", "ch_del_stale"))
        assertTrue(panelFile.isFile)
        assertTrue(pdfFile.isFile)

        assertTrue(store.deleteChapter("proj_del_stale", "ch_del_stale", expectedChapter = latest))
        assertNull(store.loadChapter("proj_del_stale", "ch_del_stale"))
        assertFalse(panelFile.exists())
        assertFalse(pdfFile.exists())
    }

    @Test
    fun pathTraversalSegmentsAreRejected() {
        val store = ComicBookStore(tempFolder.root)
        val maliciousIds = listOf(
            "..",
            ".",
            "../escape",
            "a/b",
            "a\\b",
            "proj..bad",
            "   ",
            "",
            "bad\u0000id"
        )

        maliciousIds.forEach { bad ->
            assertThrowsIllegalArgument { store.loadChapter(bad, "ch_1") }
            assertThrowsIllegalArgument { store.loadChapter("proj_1", bad) }
            assertThrowsIllegalArgument { store.listChapters(bad) }
            assertThrowsIllegalArgument { store.deleteChapter(bad, "ch_1") }
            assertThrowsIllegalArgument { store.chapterMediaDir("proj_1", bad) }
            assertThrowsIllegalArgument { store.exportsDir(bad, "ch_1") }
            assertThrowsIllegalArgument { store.panelImageFile("proj_1", "ch_1", bad, 1) }
            assertThrowsIllegalArgument {
                store.saveChapter(sampleChapter(id = bad, projectId = "proj_1", chapterNumber = 1, title = "bad"))
            }
        }
        assertThrowsIllegalArgument { store.panelImageFile("proj_1", "ch_1", "p1", 0) }
    }

    @Test
    fun concurrentPanelUpdatesAreThreadSafe() {
        val store = ComicBookStore(tempFolder.root)
        val panelCount = 12
        val panels = (1..panelCount).map { idx ->
            ComicPanel(
                id = "p$idx",
                panelIndex = idx - 1,
                visualPrompt = "panel $idx scene"
            )
        }
        val chapter = ComicChapter(
            id = "ch_concurrent",
            projectId = "proj_concurrent",
            chapterNumber = 1,
            title = "并发测试",
            panels = panels
        )
        store.saveChapter(chapter)

        val executor = Executors.newFixedThreadPool(4)
        val latch = CountDownLatch(panelCount)
        try {
            for (idx in 1..panelCount) {
                executor.submit {
                    try {
                        ComicBookStore(tempFolder.root).updatePanel("proj_concurrent", "ch_concurrent", "p$idx") { panel ->
                            panel.copy(status = ComicPanelStatus.READY, qualityScore = 80 + idx)
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(15, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        val reloaded = store.loadChapter("proj_concurrent", "ch_concurrent")
        assertNotNull(reloaded)
        assertEquals(panelCount, reloaded!!.panels.count { it.status == ComicPanelStatus.READY })
    }

    @Test
    fun shrinkingTemplateSplitsPageAndClearsEveryDerivedFileButReadingProgressDoesNot() {
        val store = ComicBookStore(tempFolder.root)
        val original = sampleChapter("ch", "project", 1, "test", List(5) { ComicPanelStatus.READY })
        val page = ComicPage(0, ComicPageLayoutTemplate.DYNAMIC_5, original.panels.map { it.id }, "page.png")
        store.saveChapter(original.copy(format = ComicFormat.MANGA_PAGE, pages = listOf(page),
            exportedStripPaths = listOf("strip.png"), exportedPdfPath = "a.pdf", exportedCbzPath = "a.cbz", exportedVersion = 0))
        assertEquals("a.pdf", store.updateReadingProgress("project", "ch", 0)!!.exportedPdfPath)
        val shrunk = store.updatePageLayout("project", "ch", 0, ComicPageLayoutTemplate.HERO_TOP_3)!!
        assertEquals(listOf(3, 2), shrunk.checkedPages().map { it.panelIds.size })
        assertEquals(page.panelIds, shrunk.pages.flatMap { it.panelIds })
        assertEquals(listOf(0, 0, 0, 1, 1), shrunk.panels.map { it.pageIndex })
        assertTrue(shrunk.exportedStripPaths.isEmpty() && shrunk.exportedPdfPath.isEmpty() && shrunk.exportedCbzPath.isEmpty())
        assertTrue(shrunk.contentVersion > original.contentVersion)
    }

    private fun sampleChapter(
        id: String,
        projectId: String,
        chapterNumber: Int,
        title: String,
        statuses: List<ComicPanelStatus> = listOf(ComicPanelStatus.PENDING, ComicPanelStatus.PENDING)
    ): ComicChapter {
        val panels = statuses.mapIndexed { index, status ->
            ComicPanel(
                id = "p${index + 1}",
                panelIndex = index,
                visualPrompt = "scene ${index + 1}",
                status = status
            )
        }
        return ComicChapter(
            id = id,
            projectId = projectId,
            chapterNumber = chapterNumber,
            title = title,
            panels = panels,
            createdAtMs = 1700000000000L + chapterNumber * 1000L,
            updatedAtMs = 1700000000000L + chapterNumber * 1000L
        )
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException", threw)
    }

    private fun assertThrowsIllegalState(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("Expected IllegalStateException", threw)
    }
}
