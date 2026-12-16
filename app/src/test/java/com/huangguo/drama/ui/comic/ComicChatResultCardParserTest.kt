package com.huangguo.drama.ui.comic

import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPage
import com.huangguo.drama.comic.ComicPanel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicChatResultCardParserTest {

    @Test
    fun omnibusCardRequiresEverySourceAndKeepsDocumentsForDelivery() {
        val model = requireNotNull(parseComicCardSummaryFromToolPayload("export_comic_omnibus",
            """{"project_id":"project","title":"第一卷","chapter_ids":["two","one"],"page_count":5,"exported_pdf_path":"/bundle.pdf","exported_cbz_path":"/bundle.cbz"}"""))
        val chapters = listOf(ComicChapter("one", "project", 1, "第一话").toSummary(),
            ComicChapter("two", "project", 2, "第二话").toSummary())
        assertTrue(model.isOmnibus)
        assertTrue(model.chapterId.isEmpty())
        assertEquals(listOf("two", "one"), model.omnibusChapterIds)
        assertEquals(5, model.pageCount)
        assertEquals(listOf("/bundle.pdf", "/bundle.cbz"), model.shareablePaths)
        assertTrue(model.isAvailable(chapters))
        assertFalse(model.isAvailable(chapters.take(1)))
        assertFalse(model.isAvailable(chapters.map { it.copy(projectId = "different") }))
        assertNull(parseComicCardSummaryFromToolPayload("export_comic_omnibus", """{"title":"缺失来源"}"""))
    }

    @Test
    fun pagePreviewTargetsFirstPanelOnPageAndRtlNavigationHonorsZoomAndBounds() {
        val model = requireNotNull(parseComicCardSummaryFromToolPayload("export_comic_chapter",
            """{"chapter_id":"book","exported_page_paths":["/page1.png","/page2.png"]}"""))
        val chapter = ComicChapter("book", "project", 1, "book",
            panels = List(6) { ComicPanel("p$it", it, pageIndex = it / 3, visualPrompt = "panel") },
            pages = listOf(ComicPage(0, panelIds = listOf("p0", "p1", "p2")),
                ComicPage(1, panelIds = listOf("p3", "p4", "p5"))))
        val page = model.thumbnails.last()
        assertEquals("page", page.kind)
        assertEquals(3, page.resolvePanelIndex(chapter))
        assertNull(page.resolvePanelIndex(chapter.copy(pages = chapter.pages.take(1))))
        assertEquals(1, comicPageTarget(0, 2, rightToLeft = true, leftButton = true, scale = 1.05f))
        assertEquals(0, comicPageTarget(1, 2, rightToLeft = false, leftButton = true, scale = 1f))
        assertNull(comicPageTarget(1, 2, rightToLeft = true, leftButton = true, scale = 1f))
        assertNull(comicPageTarget(1, 2, rightToLeft = true, leftButton = false, scale = 1.06f))
        assertNull(comicPageTarget(0, 0, rightToLeft = false, leftButton = false, scale = 1f))
    }

    @Test
    fun `parses adapt_comic_chapter payload with enum normalization`() {
        val json = """
            {
              "chapter_id": "ch_001",
              "chapter_number": 1,
              "title": "雨夜初遇",
              "format": "WEBTOON_STRIP",
              "art_style": "GUOFENG_INK",
              "panel_count": 8,
              "ready_panel_count": 0
            }
        """.trimIndent()

        val model = parseComicCardSummaryFromToolPayload(
            toolName = "adapt_comic_chapter",
            payloadJson = json
        )

        assertNotNull(model)
        assertEquals("ch_001", model!!.chapterId)
        assertEquals(1, model.chapterNumber)
        assertEquals("雨夜初遇", model.title)
        assertEquals("竖屏条漫", model.formatLabel)
        assertEquals("国风水墨", model.artStyleLabel)
        assertEquals(8, model.panelCount)
        assertEquals(0, model.readyPanelCount)
        assertEquals(emptyList<String>(), model.previewImagePaths)
        assertEquals("", model.exportedPdfPath)
        assertEquals("", model.exportedCbzPath)
        assertNull(model.qualityScore)
        assertNull(model.qualityPassed)
        assertEquals(0, model.failedPanelCount)
        assertEquals(emptyList<String>(), model.shareablePaths)
    }

    @Test
    fun fallbackCountsOnlyReadyDrawingsAndRespectsLegacyChapterTotals() {
        val detail = checkNotNull(parseComicCardSummaryFromToolPayload("get_comic_chapter", """
            {"chapter_id":"ch", "panels":[
                {"status":"READY", "image_path":"ready.png"},
                {"status":"FAILED", "image_path":"failed.png"},
                {"status":"READY", "image_path":""},
                {"status":"READY", "image_path":"draft.png", "needs_redraw":true},
                {"status":"READY", "image_path":"low.png", "quality_status":"VISION_PASSED", "quality_score":1},
                {"status":"READY", "image_path":"error.png", "quality_status":"VISION_ERROR"},
                {"status":"READY", "image_path":"rejected.png", "quality_status":"VISION_FAILED"}
            ]}
        """))
        assertEquals(1, detail.readyPanelCount)
        val subset = checkNotNull(parseComicCardSummaryFromToolPayload("render_comic_panels",
            """{"chapter_id":"ch","chapter_panel_count":7,"total_panels":1,"ready_panel_count":1}"""))
        assertEquals(7, subset.panelCount)
        assertEquals(ComicChatResultStage.InProgress, buildComicChatResultPresentation(subset).stage)
    }

    @Test
    fun `parses render_comic_panels payload and merges deduplicated top 4 images`() {
        val json = """
            {
              "chapter_id": "ch_002",
              "chapter_number": 2,
              "title": "剑起青云",
              "format": "MANGA_PAGE",
              "art_style": "ANIME_CEL",
              "panel_count": 6,
              "ready_panel_count": 6,
              "preview_image_paths": [
                "/storage/comic/p1.png",
                "/storage/comic/p2.JPG",
                "/storage/comic/not_an_image.txt"
              ]
            }
        """.trimIndent()

        val artifacts = listOf(
            "/storage/comic/p2.JPG",
            "/storage/comic/p3.jpeg",
            "/storage/comic/p4.webp",
            "/storage/comic/p5.png",
            "/storage/comic/script.json"
        )

        val model = parseComicCardSummaryFromToolPayload(
            toolName = "render_comic_panels",
            payloadJson = json,
            artifactPaths = artifacts
        )

        assertNotNull(model)
        assertEquals("ch_002", model!!.chapterId)
        assertEquals(2, model.chapterNumber)
        assertEquals("剑起青云", model.title)
        assertEquals("传统页漫", model.formatLabel)
        assertEquals("日系赛璐璐", model.artStyleLabel)
        assertEquals(6, model.panelCount)
        assertEquals(6, model.readyPanelCount)
        assertEquals(
            listOf(
                "/storage/comic/p1.png",
                "/storage/comic/p2.JPG",
                "/storage/comic/p3.jpeg",
                "/storage/comic/p4.webp"
            ),
            model.previewImagePaths
        )
    }

    @Test
    fun `parses edit_comic_panel_bubbles payload preserving custom labels`() {
        val json = """
            {
              "chapter_id": "ch_003",
              "chapter_number": "3",
              "title": "茶馆密谈",
              "format": "竖屏条漫",
              "art_style": "手绘水彩风",
              "panel_count": "10",
              "ready_panel_count": "9"
            }
        """.trimIndent()

        val model = parseComicCardSummaryFromToolPayload(
            toolName = "edit_comic_panel_bubbles",
            payloadJson = json,
            artifactPaths = listOf("/storage/comic/edited_panel.webp")
        )

        assertNotNull(model)
        assertEquals("ch_003", model!!.chapterId)
        assertEquals(3, model.chapterNumber)
        assertEquals("茶馆密谈", model.title)
        assertEquals("竖屏条漫", model.formatLabel)
        assertEquals("手绘水彩风", model.artStyleLabel)
        assertEquals(10, model.panelCount)
        assertEquals(9, model.readyPanelCount)
        assertEquals(listOf("/storage/comic/edited_panel.webp"), model.previewImagePaths)
    }

    @Test
    fun `parses regenerate_comic_panel payload with single image_path`() {
        val json = """
            {
              "chapter_id": "ch_004",
              "chapter_number": 4,
              "title": "雪夜突围",
              "format": "WEBTOON_STRIP",
              "art_style": "BW_MANGA_TONE",
              "panel_count": 5,
              "ready_panel_count": 5,
              "project_id": "project-a",
              "panel_id": "panel-four",
              "panel_index": 4,
              "image_path": "/storage/comic/panel_4_v2.png"
            }
        """.trimIndent()

        val model = parseComicCardSummaryFromToolPayload(
            toolName = "regenerate_comic_panel",
            payloadJson = json
        )

        assertNotNull(model)
        assertEquals("ch_004", model!!.chapterId)
        assertEquals("黑白网点日漫", model.artStyleLabel)
        assertEquals(listOf("/storage/comic/panel_4_v2.png"), model.previewImagePaths)
        val target = model.thumbnails.single()
        assertEquals(3, target.panelIndex)
        val live = ComicChapter(model.chapterId, "project-a", 4, "雪夜突围",
            panels = listOf(ComicPanel("panel-four", 1, visualPrompt = "雪")))
        assertEquals(1, target.resolvePanelIndex(live))
        assertNull(target.resolvePanelIndex(live.copy(panels = emptyList())))
        assertTrue(model.isAvailable(listOf(live.toSummary())))
        assertFalse(model.isAvailable(listOf(live.copy(projectId = "project-b").toSummary())))
        assertFalse(model.isAvailable(emptyList()))
    }

    @Test
    fun `parses export_comic_chapter payload and resolves pdf cbz from json or artifacts`() {
        val json = """
            {
              "chapter_id": "ch_005",
              "chapter_number": 5,
              "title": "终章归途",
              "format": "MANGA_PAGE",
              "art_style": "CINEMATIC_REALISM",
              "panel_count": 12,
              "ready_panel_count": 12,
              "exported_pdf_path": "/storage/exports/ch_005.pdf"
            }
        """.trimIndent()

        val model = parseComicCardSummaryFromToolPayload(
            toolName = "export_comic_chapter",
            payloadJson = json,
            artifactPaths = listOf(
                "/storage/exports/ch_005.cbz",
                "/storage/exports/page_1.png",
                "/storage/exports/readme.md"
            )
        )

        assertNotNull(model)
        assertEquals("ch_005", model!!.chapterId)
        assertEquals("电影写实漫", model.artStyleLabel)
        assertEquals("/storage/exports/ch_005.pdf", model.exportedPdfPath)
        assertEquals("/storage/exports/ch_005.cbz", model.exportedCbzPath)
        assertEquals(listOf("/storage/exports/page_1.png"), model.previewImagePaths)
        assertEquals(
            listOf(
                "/storage/exports/ch_005.pdf",
                "/storage/exports/ch_005.cbz",
                "/storage/exports/page_1.png",
                "/storage/exports/readme.md"
            ),
            model.shareablePaths
        )
    }

    @Test
    fun retainedReviewsAndPendingDrawingsKeepTheirProvenance() {
        val retained = checkNotNull(parseComicCardSummaryFromToolPayload("inspect_comic_quality",
            """{"chapter_id":"one","average_score":95,"passed":true,"retained_visual_panel_ids":["p1"]}"""))
        assertEquals(1, retained.retainedVisualCount)
        assertEquals(true, retained.qualityPassed)
        val pending = checkNotNull(parseComicCardSummaryFromToolPayload("regenerate_comic_panel",
            """{"chapter_id":"one","redraw_succeeded":false,"pending_review_panel_ids":["p1"]}"""))
        assertEquals(1, pending.pendingReviewCount)
        assertEquals(0, pending.failedPanelCount)
        assertTrue(pending.shareablePaths.isEmpty())
    }

    @Test
    fun `parses inspect_comic_quality payload for passing and failing quality reports`() {
        val passedJson = """
            {
              "chapter_id": "ch_007",
              "chapter_number": 7,
              "title": "山门试剑",
              "format": "WEBTOON_STRIP",
              "art_style": "GUOFENG_INK",
              "panel_count": 6,
              "ready_panel_count": 6,
              "average_score": 92.4,
              "passed": true,
              "failed_count": 0
            }
        """.trimIndent()

        val passedModel = parseComicCardSummaryFromToolPayload(
            toolName = "inspect_comic_quality",
            payloadJson = passedJson
        )

        assertNotNull(passedModel)
        assertEquals("ch_007", passedModel!!.chapterId)
        assertEquals(92, passedModel.qualityScore)
        assertTrue(passedModel.qualityPassed == true)
        assertEquals(0, passedModel.failedPanelCount)
        val stalePass = parseComicCardSummaryFromToolPayload("inspect_comic_quality", passedJson.replace("92.4", "71"))
        assertEquals(false, stalePass?.qualityPassed)

        val failedJson = """
            {
              "chapter_id": "ch_008",
              "chapter_number": 8,
              "title": "古刹夜战",
              "panel_count": 8,
              "ready_panel_count": 8,
              "report": {
                "average_score": 68,
                "passed": false,
                "failed_count": 2
              }
            }
        """.trimIndent()

        val failedModel = parseComicCardSummaryFromToolPayload(
            toolName = "inspect_comic_quality",
            payloadJson = failedJson
        )

        assertNotNull(failedModel)
        assertEquals("ch_008", failedModel!!.chapterId)
        assertEquals(68, failedModel.qualityScore)
        assertFalse(failedModel.qualityPassed ?: true)
        assertEquals(2, failedModel.failedPanelCount)
    }

    @Test
    fun `parses get_comic_chapter and edit_comic_structure payloads cleanly`() {
        val getChapterJson = """
            {
              "chapter": {
                "chapter_id": "ch_009",
                "chapter_number": 9,
                "title": "青崖重逢",
                "format": "WEBTOON_STRIP",
                "art_style": "ANIME_CEL",
                "panels": [
                  {"status": "READY", "image_path": "/storage/comic/ch9_p1.png"},
                  {"status": "READY", "image_path": "/storage/comic/ch9_p2.png"},
                  {"status": "PENDING", "image_path": ""}
                ]
              }
            }
        """.trimIndent()

        val getModel = parseComicCardSummaryFromToolPayload(
            toolName = "get_comic_chapter",
            payloadJson = getChapterJson
        )

        assertNotNull(getModel)
        assertEquals("ch_009", getModel!!.chapterId)
        assertEquals(9, getModel.chapterNumber)
        assertEquals("青崖重逢", getModel.title)
        assertEquals(3, getModel.panelCount)
        assertEquals(2, getModel.readyPanelCount)
        assertEquals(
            listOf("/storage/comic/ch9_p1.png", "/storage/comic/ch9_p2.png"),
            getModel.previewImagePaths
        )
        assertEquals(
            listOf("/storage/comic/ch9_p1.png", "/storage/comic/ch9_p2.png"),
            getModel.shareablePaths
        )

        val structureJson = """
            {
              "chapter_id": "ch_009",
              "chapter_number": 9,
              "title": "青崖重逢",
              "panel_count": 4,
              "ready_panel_count": 2
            }
        """.trimIndent()

        val structureModel = parseComicCardSummaryFromToolPayload(
            toolName = "edit_comic_structure",
            payloadJson = structureJson
        )

        assertNotNull(structureModel)
        assertEquals(4, structureModel!!.panelCount)
        assertEquals(2, structureModel.readyPanelCount)
    }

    @Test
    fun `returns null for delete_comic_chapter so no dead card is shown`() {
        val json = """
            {
              "chapter_id": "ch_010",
              "chapter_number": 10,
              "title": "已删章节",
              "deleted": true
            }
        """.trimIndent()

        assertNull(
            parseComicCardSummaryFromToolPayload(
                toolName = "delete_comic_chapter",
                payloadJson = json,
                artifactPaths = listOf("/storage/comic/deleted.png")
            )
        )
    }

    @Test
    fun `merges preview_artifact_paths exported_page_paths exported_strip_paths and artifacts into shareablePaths`() {
        val json = """
            {
              "chapter_id": "ch_011",
              "chapter_number": 11,
              "title": "长卷终篇",
              "format": "MANGA_PAGE",
              "panel_count": 6,
              "ready_panel_count": 6,
              "exported_pdf_path": "/storage/exports/ch_011.pdf",
              "exported_cbz_path": "/storage/exports/ch_011.cbz",
              "preview_artifact_paths": [
                "/storage/preview/p1.png",
                "/storage/preview/p2.webp"
              ],
              "exported_strip_paths": [
                "/storage/strips/s1.png",
                "/storage/strips/s2.png"
              ],
              "exported_page_paths": [
                "/storage/pages/page_1.jpg",
                "/storage/pages/page_2.jpg",
                "/storage/pages/page_3.jpg"
              ]
            }
        """.trimIndent()

        val model = parseComicCardSummaryFromToolPayload(
            toolName = "export_comic_chapter",
            payloadJson = json,
            artifactPaths = listOf(
                "/storage/exports/ch_011.pdf",
                "/storage/strips/s1.png",
                "/storage/exports/extra_cover.png"
            )
        )

        assertNotNull(model)
        assertEquals(
            listOf(
                "/storage/preview/p1.png",
                "/storage/preview/p2.webp",
                "/storage/strips/s1.png",
                "/storage/strips/s2.png"
            ),
            model!!.previewImagePaths
        )
        assertEquals(
            listOf(
                "/storage/exports/ch_011.pdf",
                "/storage/exports/ch_011.cbz",
                "/storage/strips/s1.png",
                "/storage/strips/s2.png",
                "/storage/pages/page_1.jpg",
                "/storage/pages/page_2.jpg",
                "/storage/pages/page_3.jpg",
                "/storage/preview/p1.png",
                "/storage/preview/p2.webp",
                "/storage/exports/extra_cover.png"
            ),
            model.shareablePaths
        )
    }

    @Test
    fun `returns null for non-comic tools`() {
        val json = """
            {
              "chapter_id": "ch_001",
              "chapter_number": 1,
              "title": "非漫画工具"
            }
        """.trimIndent()

        assertNull(
            parseComicCardSummaryFromToolPayload(
                toolName = "generate_storyboard_video",
                payloadJson = json
            )
        )
        assertNull(
            parseComicCardSummaryFromToolPayload(
                toolName = "",
                payloadJson = json
            )
        )
    }

    @Test
    fun `returns null gracefully for malformed or non-object json`() {
        assertNull(
            parseComicCardSummaryFromToolPayload(
                toolName = "adapt_comic_chapter",
                payloadJson = "{not valid json"
            )
        )
        assertNull(
            parseComicCardSummaryFromToolPayload(
                toolName = "render_comic_panels",
                payloadJson = "   "
            )
        )
        assertNull(
            parseComicCardSummaryFromToolPayload(
                toolName = "export_comic_chapter",
                payloadJson = "[\"array_not_object\"]"
            )
        )
        assertNull(
            parseComicCardSummaryFromToolPayload(
                toolName = "adapt_comic_chapter",
                payloadJson = "{}"
            )
        )
    }

    @Test
    fun `filters image extensions with query strings and falls back pdf and cbz from artifacts`() {
        val json = """
            {
              "chapter_id": "ch_006",
              "chapter_number": 6,
              "title": "海上灯塔",
              "panel_count": 4,
              "ready_panel_count": 4,
              "preview_image_paths": [
                "https://cdn.example.com/a.png?v=1",
                "https://cdn.example.com/b.gif",
                "https://cdn.example.com/a.png?v=1"
              ]
            }
        """.trimIndent()

        val model = parseComicCardSummaryFromToolPayload(
            toolName = "export_comic_chapter",
            payloadJson = json,
            artifactPaths = listOf(
                "/tmp/out/book.PDF",
                "/tmp/out/archive.CBZ",
                "/tmp/out/cover.webp",
                "/tmp/out/notes.zip"
            )
        )

        assertNotNull(model)
        assertEquals(
            listOf(
                "https://cdn.example.com/a.png?v=1",
                "/tmp/out/cover.webp"
            ),
            model!!.previewImagePaths
        )
        assertEquals("/tmp/out/book.PDF", model.exportedPdfPath)
        assertEquals("/tmp/out/archive.CBZ", model.exportedCbzPath)
        assertEquals(
            listOf(
                "/tmp/out/book.PDF",
                "/tmp/out/archive.CBZ",
                "https://cdn.example.com/a.png?v=1",
                "/tmp/out/cover.webp",
                "/tmp/out/notes.zip"
            ),
            model.shareablePaths
        )
    }
}
