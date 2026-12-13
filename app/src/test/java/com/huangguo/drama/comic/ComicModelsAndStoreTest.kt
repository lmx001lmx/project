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
        assertEquals(ComicBubbleAnchor.TOP_RIGHT.defaultX, bubble1.normalizedX, 0.0001f)
        assertEquals(ComicBubbleAnchor.BOTTOM_CENTER.defaultY, bubble2.normalizedY, 0.0001f)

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
            bubbles = listOf(bubble1, bubble2),
            imagePath = "/tmp/p1_r1.png",
            renderedPath = "/tmp/p1_rendered.png",
            status = ComicPanelStatus.READY,
            qualityScore = 94,
            errorMessage = "",
            revision = 2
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
            updatedAtMs = 1700000005000L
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
        assertEquals(updated, store.loadChapter("proj_1", "ch_01"))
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

        store.saveChapter(ch3)
        store.saveChapter(ch1)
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
    }

    @Test
    fun updatePanelAndUpdatePanelBubblesPersistChanges() {
        val store = ComicBookStore(tempFolder.root)
        val chapter = sampleChapter(
            id = "ch_edit",
            projectId = "proj_edit",
            chapterNumber = 1,
            title = "气泡编辑测试"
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

        assertNull(store.updatePanel("proj_edit", "ch_edit", "missing_panel") { it })
        assertNull(store.updatePanelBubbles("proj_edit", "missing_chapter", "p1", newBubbles))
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
                        store.updatePanel("proj_concurrent", "ch_concurrent", "p$idx") { panel ->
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
}
