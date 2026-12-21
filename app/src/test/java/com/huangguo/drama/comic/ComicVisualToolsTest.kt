package com.huangguo.drama.comic

import com.huangguo.drama.comic.ComicLayoutEngine.PanelRectF
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ComicVisualToolsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val panels = List(3) { ComicPanel("p$it", it, visualPrompt = "行走", characterNames = listOf("甲")) }
    private val chapter = ComicChapter("ch", "project", 201, "上篇", panels = panels, parentChapterNumber = 2)

    @Test fun scopedVariantsStylePropsAndPreviousAreResolvedAtDrawTime() = runTest {
        val store = ComicBookStore(tmp.root)
        store.saveChapter(chapter)
        val base = ComicCharacterOutfit("a", "少年", referenceImagePath = "https://example.org/a")
        val injured = ComicCharacterOutfit("b", "负伤", referenceImagePath = "https://example.org/b", scope = "2-3")
        val disguise = ComicCharacterOutfit("c", "易容", referenceImagePath = "https://example.org/c", scope = "2:2")
        val bible = ComicBibleState("project", usePreviousPanel = true, characters = listOf(
            ComicCharacterBibleEntry("甲", outfits = listOf(base, injured, disguise), activeOutfitId = "c",
                frontPortraitPath = base.referenceImagePath)
        ), props = listOf(ComicProp("剑", "青铜", "https://example.org/prop", "2:2-3")),
            stylePacks = listOf(ComicStylePack("全书", "水彩"),
                ComicStylePack("上卷", "重墨", listOf("https://example.org/style"), "1-2")))
        ComicBibleStore(tmp.root).saveBible(bible)
        val seen = mutableListOf<Pair<ComicPanel, List<String>>>()
        val pipeline = ComicGenerationPipeline(comicStore = store, panelImageGenerator = { panel, _, refs, file ->
            seen += panel to refs
            Result.success(writeComicTestPng(file, panel.panelIndex + 1))
        })
        val result = pipeline.renderChapterPanels("project", "ch", maxConcurrency = 3)
        assertEquals(listOf(0, 1, 2), seen.map { it.first.panelIndex })
        val style = "https://example.org/style"
        val prop = "https://example.org/prop"
        assertEquals(listOf(style, injured.referenceImagePath), seen[0].second)
        assertEquals(listOf(style, prop, result.panels[0].imagePath, disguise.referenceImagePath), seen[1].second)
        assertEquals(listOf(style, prop, result.panels[1].imagePath, injured.referenceImagePath), seen[2].second)
        assertTrue(seen[1].first.visualPrompt.contains("易容"))
        assertTrue(seen[1].first.visualPrompt.contains("青铜"))
        assertTrue(seen.all { it.first.visualPrompt.contains("重墨") && !it.first.visualPrompt.contains("水彩") })
        val prompt = chapter.artStyle.compilePanelPrompt(seen.first().first)
        assertFalse(prompt.contains(chapter.artStyle.promptPrefix))
        assertTrue(prompt.contains(ComicArtStyle.MANDATORY_NO_TEXT_CONSTRAINT))
        assertTrue(result.panels.all { it.visualPrompt == "行走" })
        val later = bible.referencesFor(chapter.copy(parentChapterNumber = 4), panels[0])
        assertEquals(base, later.bible!!.characters.single().activeOutfit())
        assertTrue(later.instructions.single().contains("水彩"))
    }

    @Test fun legacyDefaultsInvalidScopesAndUnavailablePreviousPanels() {
        val bible = Json.decodeFromString<ComicBibleState>("""{"projectId":"project"}""")
        assertFalse(bible.usePreviousPanel)
        assertTrue(bible.copy(usePreviousPanel = true).referencesFor(chapter, panels[1]).paths.isEmpty())
        assertTrue(validVisualScope("1-5，8：1-3"))
        listOf("0", "1:0", "1-", "3-2", "1:2:3", "A").forEach { assertFalse(validVisualScope(it)) }
        assertThrows(IllegalArgumentException::class.java) { ComicStylePack("风格", images = List(4) { "$it" }) }
        val props = bible.copy(props = listOf(ComicProp("项链", "银色", "necklace")))
        assertTrue(props.referencesFor(chapter, panels[0]).paths.isEmpty())
        assertEquals(listOf("necklace"), props.referencesFor(chapter, panels[0].copy(visualPrompt = "戴上项链")).paths)
    }

    @Test fun faceAvoidancePreservesLetteringAndCanUndoOnlyAgainstMatchingVersion() {
        val face = PanelRectF(0f, 0f, 0.58f, 0.55f)
        val text = ComicSpeechBubble("speech", text = "你好", tailTowardX = 0.3f, tailTowardY = 0.5f)
        val sfx = ComicSpeechBubble("sfx", text = "砰", type = ComicBubbleType.SFX, anchor = ComicBubbleAnchor.BOTTOM_RIGHT,
            sfxStyle = ComicSfxStyle(ComicSfxFont.HEAVY, 30f, 1.8f))
        val bubbles = listOf(text, sfx)
        val placed = ComicBubblePlacement.place(bubbles, 1000f, 1000f, listOf(face))
        val rects = ComicLayoutEngine.resolveBubbleRects(placed, 1000f, 1000f)
        assertFalse(rects.first().overlaps(PanelRectF(0f, 0f, 580f, 550f)))
        assertFalse(rects.first().overlaps(rects.last()))
        assertEquals(text.tailTowardX, placed.first().tailTowardX)
        assertEquals(sfx, placed.last())
        val panel = panels.first().copy(bubbles = bubbles)
        val edited = panel.mergeEditorDraft(panel, panel.copy(effects = ComicPanelEffects(true, true, true)))
        assertFalse(edited.needsRedraw)
        val store = ComicBookStore(tmp.root)
        val saved = store.saveChapter(chapter.copy(panels = listOf(edited)))
        val plan = mapOf(panel.id to placed)
        val updated = store.applyBubblePlacement(saved, plan)
        assertEquals(placed, updated.panels.single().bubbles)
        assertThrows(IllegalStateException::class.java) { store.applyBubblePlacement(saved, plan) }
        assertEquals(edited, store.undoChapter("project", "ch", updated)!!.panels.single())
    }

    @Test fun visualMediaRoundTripsThroughEditableArchive() {
        val store = ComicBookStore(tmp.root)
        store.saveChapter(chapter)
        fun asset(n: Int) = writeComicTestPng(File(tmp.root, "asset$n.png"), n).absolutePath
        val bible = ComicBibleState("project", props = listOf(ComicProp("剑", referenceImagePath = asset(1))),
            stylePacks = listOf(ComicStylePack("卷一", images = listOf(asset(2), asset(3), asset(4)), scope = "1-5")),
            usePreviousPanel = true)
        ComicBibleStore(tmp.root).saveBible(bible)
        val zip = ComicPublishExporter.exportEditableProjectBundle("project", store, File(tmp.root, "bundle.zip"))
        val target = tmp.newFolder("other")
        ComicPublishExporter.importEditableProjectBundle(zip, "restored", ComicBookStore(target))
        val restored = ComicBibleStore(target).loadBible("restored")!!
        assertTrue(restored.usePreviousPanel)
        assertEquals(4, restored.allMediaPaths().size)
        assertTrue(restored.allMediaPaths().all { File(it).isFile && File(it).toPath().startsWith(target.toPath()) })
    }
}
