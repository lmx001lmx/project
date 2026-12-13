package com.huangguo.drama.ui.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ComicChatResultCardParserTest {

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
    }
}
