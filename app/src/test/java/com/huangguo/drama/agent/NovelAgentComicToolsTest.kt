package com.huangguo.drama.agent

import android.graphics.Bitmap
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanelStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class NovelAgentComicToolsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun testContext(
        projectId: String = "proj_comic_test",
        onStatusUpdate: (String) -> Unit = {}
    ): ToolExecutionContext = ToolExecutionContext(
        sessionId = "sess_comic_1",
        projectId = projectId,
        approvalPolicy = AgentApprovalPolicy(),
        spentCny = 0.0,
        onStatusUpdate = onStatusUpdate
    )

    private fun writeValidPng(file: File, width: Int = 64, height: Int = 64): File {
        file.parentFile?.mkdirs()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun createExecutor(
        store: ComicBookStore = ComicBookStore(tempFolder.root),
        llmBackend: AgentLlmBackend? = null,
        imageCalls: AtomicInteger = AtomicInteger(0),
        failPanelPredicate: (String) -> Boolean = { false },
        onGenerate: (String) -> Unit = {}
    ): Pair<NovelAgentComicToolExecutor, ComicBookStore> {
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            llmBackend = llmBackend,
            panelImageGenerator = { panel, _, _, outputFile ->
                imageCalls.incrementAndGet()
                onGenerate(panel.id)
                if (failPanelPredicate(panel.id)) {
                    Result.failure(RuntimeException("simulated image failure"))
                } else {
                    Result.success(writeValidPng(outputFile))
                }
            }
        )
        val executor = NovelAgentComicToolExecutor(
            repository = null,
            modelSlotStore = null,
            comicBookStore = store,
            comicGenerationPipeline = pipeline
        )
        return executor to store
    }

    // -------------------------------------------------------------------------
    // 1. 6 个工具的 toolSpecs() Schema 完整性与 supports() 路由校验
    // -------------------------------------------------------------------------

    @Test
    fun toolSpecs_exposesSixValidComicSchemasAndSupportsRouting() {
        val specs = NovelAgentComicTools.toolSpecs()
        assertEquals(6, specs.size)
        assertEquals(6, NovelAgentComicTools.TOOL_NAMES.size)

        val expectedNames = setOf(
            NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS,
            NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES,
            NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL,
            NovelAgentComicTools.TOOL_EXPORT_COMIC_CHAPTER
        )
        assertEquals(expectedNames, NovelAgentComicTools.TOOL_NAMES)
        assertEquals(expectedNames, specs.map { it.name }.toSet())

        specs.forEach { spec ->
            assertTrue("displayTitle 不能为空: ${spec.name}", spec.displayTitle.isNotBlank())
            assertTrue("description 不能为空: ${spec.name}", spec.description.isNotBlank())

            val schema = json.parseToJsonElement(spec.parametersSchemaJson).jsonObject
            assertEquals("object", schema["type"]?.jsonPrimitive?.contentOrNull)
            val props = schema["properties"] as? JsonObject
            assertNotNull("properties 必须为对象: ${spec.name}", props)
            assertTrue("properties 不应为空: ${spec.name}", props!!.isNotEmpty())
        }

        val editBubblesSpec = specs.first { it.name == NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES }
        val editSchema = json.parseToJsonElement(editBubblesSpec.parametersSchemaJson).jsonObject
        val required = editSchema["required"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        assertTrue("edit_comic_panel_bubbles 应声明 bubbles 为必填", "bubbles" in required)

        val (executor, _) = createExecutor()
        expectedNames.forEach { name ->
            assertTrue("应支持漫画工具 $name", executor.supports(name))
        }
        assertFalse(executor.supports("get_project_status"))
        assertFalse(executor.supports("unknown_tool"))
    }

    // -------------------------------------------------------------------------
    // 2. 中文画风/形态别名解析覆盖
    // -------------------------------------------------------------------------

    @Test
    fun aliasParsing_supportsAllFormatsAndSixArtStyles() {
        assertEquals(ComicFormat.WEBTOON_STRIP, NovelAgentComicToolExecutor.parseComicFormat("webtoon_strip"))
        assertEquals(ComicFormat.WEBTOON_STRIP, NovelAgentComicToolExecutor.parseComicFormat("WEBTOON_STRIP"))
        assertEquals(ComicFormat.WEBTOON_STRIP, NovelAgentComicToolExecutor.parseComicFormat("条漫"))
        assertEquals(ComicFormat.MANGA_PAGE, NovelAgentComicToolExecutor.parseComicFormat("manga_page"))
        assertEquals(ComicFormat.MANGA_PAGE, NovelAgentComicToolExecutor.parseComicFormat("页漫"))

        assertEquals(ComicArtStyle.MANHWA_PAINTED, NovelAgentComicToolExecutor.parseComicArtStyle("韩漫"))
        assertEquals(ComicArtStyle.ANIME_CEL, NovelAgentComicToolExecutor.parseComicArtStyle("日漫"))
        assertEquals(ComicArtStyle.GUOFENG_INK, NovelAgentComicToolExecutor.parseComicArtStyle("国风"))
        assertEquals(ComicArtStyle.BW_MANGA_TONE, NovelAgentComicToolExecutor.parseComicArtStyle("黑白"))
        assertEquals(ComicArtStyle.AMERICAN_COMIC, NovelAgentComicToolExecutor.parseComicArtStyle("美漫"))
        assertEquals(ComicArtStyle.CINEMATIC_REALISM, NovelAgentComicToolExecutor.parseComicArtStyle("写实"))

        ComicArtStyle.entries.forEach { style ->
            assertEquals(style, NovelAgentComicToolExecutor.parseComicArtStyle(style.name))
            assertEquals(style, NovelAgentComicToolExecutor.parseComicArtStyle(style.name.lowercase()))
            assertEquals(style, NovelAgentComicToolExecutor.parseComicArtStyle(style.label))
        }
    }

    // -------------------------------------------------------------------------
    // 3. 全链路单测：adapt → list → edit_bubbles → render → regenerate → export
    // -------------------------------------------------------------------------

    @Test
    fun endToEndComicWorkflow_adaptListEditRenderRegenerateExport() = runTest {
        val imageCalls = AtomicInteger(0)
        val statusUpdates = mutableListOf<String>()
        val (executor, store) = createExecutor(imageCalls = imageCalls)
        val context = testContext(
            projectId = "proj_e2e_comic",
            onStatusUpdate = { statusUpdates += it }
        )

        val novelText = """
            雨夜天穹大厦天台，狂风呼啸。
            沈砚转过身，目光冷峻：“你终于来了。”
            林晚握紧怀表，轻声说道：“真相绝不会埋在雨里。”
            闪电划破夜空，远处警笛由远及近。
            沈砚迈步向前：“跟我走，天亮前必须离开这里。”
            林晚深吸一口气，坚定点头。
        """.trimIndent()

        // Step 1: adapt_comic_chapter（使用中文形态「条漫」和中文画风「国风」）
        val adaptResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """
                {
                  "chapter_number": 1,
                  "format": "条漫",
                  "art_style": "国风",
                  "title": "第一话 雨夜重逢",
                  "custom_text": ${JsonPrimitive(novelText)}
                }
            """.trimIndent(),
            context = context
        )
        assertTrue("adapt 应成功: ${adaptResult.summary}", adaptResult.ok)
        val adaptPayload = json.parseToJsonElement(adaptResult.payloadJson).jsonObject
        val chapterId = adaptPayload["chapter_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertEquals("comic_ch_1", chapterId)
        assertEquals(ComicFormat.WEBTOON_STRIP.name, adaptPayload["format"]?.jsonPrimitive?.contentOrNull)
        assertEquals(ComicArtStyle.GUOFENG_INK.name, adaptPayload["art_style"]?.jsonPrimitive?.contentOrNull)
        val panelCount = adaptPayload["panel_count"]?.jsonPrimitive?.intOrNull ?: 0
        assertTrue("分格数应 >= 6", panelCount >= 6)
        val previewPanels = adaptPayload["preview_panels"]?.jsonArray.orEmpty()
        assertEquals("应返回前 3 格摘要", 3, previewPanels.size)

        // Step 2: list_comic_chapters（渲染前查询）
        val listBefore = executor.execute(
            toolName = NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS,
            argumentsJson = "{}",
            context = context
        )
        assertTrue(listBefore.ok)
        val listBeforePayload = json.parseToJsonElement(listBefore.payloadJson).jsonObject
        assertEquals(1, listBeforePayload["chapter_count"]?.jsonPrimitive?.intOrNull)
        val listedChapter = listBeforePayload["chapters"]!!.jsonArray[0].jsonObject
        assertEquals(chapterId, listedChapter["chapter_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals(0, listedChapter["ready_panel_count"]?.jsonPrimitive?.intOrNull)

        // Step 3: edit_comic_panel_bubbles（按 1-based panel_index=1 本地 0 费用修改气泡）
        val callsBeforeBubbleEdit = imageCalls.get()
        val editResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES,
            argumentsJson = """
                {
                  "chapter_id": "$chapterId",
                  "panel_index": 1,
                  "bubbles": [
                    {
                      "speaker": "沈砚",
                      "text": "雨停之前，谁也别想离开。",
                      "type": "SHOUT",
                      "anchor": "TOP_RIGHT",
                      "font_scale": 1.25
                    },
                    {
                      "speaker": "",
                      "text": "轰隆！",
                      "type": "拟声词",
                      "anchor": "左下",
                      "font_scale": 1.5
                    }
                  ]
                }
            """.trimIndent(),
            context = context
        )
        assertTrue("edit_comic_panel_bubbles 应成功: ${editResult.summary}", editResult.ok)
        assertEquals("编辑气泡不应触发任何出图调用", callsBeforeBubbleEdit, imageCalls.get())
        assertEquals(0.0, editResult.costDeltaCny, 1e-6)

        val editPayload = json.parseToJsonElement(editResult.payloadJson).jsonObject
        assertEquals(2, editPayload["bubble_count"]?.jsonPrimitive?.intOrNull)
        val editedPanelId = editPayload["panel_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(editedPanelId.isNotBlank())

        val reloadedAfterEdit = store.loadChapter("proj_e2e_comic", chapterId)!!
        val firstPanel = reloadedAfterEdit.panels.first { it.id == editedPanelId }
        assertEquals(2, firstPanel.bubbles.size)
        assertEquals("沈砚", firstPanel.bubbles[0].speaker)
        assertEquals(ComicBubbleType.SHOUT, firstPanel.bubbles[0].type)
        assertEquals(ComicBubbleAnchor.TOP_RIGHT, firstPanel.bubbles[0].anchor)
        assertEquals(1.25f, firstPanel.bubbles[0].fontScale, 0.01f)
        assertEquals(ComicBubbleType.SFX, firstPanel.bubbles[1].type)
        assertEquals(ComicBubbleAnchor.BOTTOM_LEFT, firstPanel.bubbles[1].anchor)

        // Step 4: render_comic_panels（按 chapter_number 渲染全部格）
        val renderResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            argumentsJson = """{"chapter_number": 1, "max_concurrency": 2}""",
            context = context
        )
        assertTrue("render_comic_panels 应成功: ${renderResult.summary}", renderResult.ok)
        val renderPayload = json.parseToJsonElement(renderResult.payloadJson).jsonObject
        assertEquals(panelCount, renderPayload["ready_panel_count"]?.jsonPrimitive?.intOrNull)
        assertEquals(0, renderPayload["failed_panel_count"]?.jsonPrimitive?.intOrNull)
        assertEquals("artifactPaths 应截断为前 4 张", 4, renderResult.artifactPaths.size)
        assertTrue(renderResult.artifactPaths.all { File(it).isFile && File(it).length() > 0L })
        assertTrue("应通过 context.onStatusUpdate 上报渲染进度", statusUpdates.any { it.contains("($panelCount/$panelCount)") })

        val oldFirstImagePath = store.loadChapter("proj_e2e_comic", chapterId)!!
            .panels.first { it.id == editedPanelId }.imagePath

        // Step 5: regenerate_comic_panel（按 panel_id + prompt_override 单格重绘）
        val regenResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL,
            argumentsJson = """
                {
                  "chapter_id": "$chapterId",
                  "panel_id": "$editedPanelId",
                  "prompt_override": "水墨雨夜天台，孤影执剑立于霓虹残光之中，大广角仰拍"
                }
            """.trimIndent(),
            context = context
        )
        assertTrue("regenerate_comic_panel 应成功: ${regenResult.summary}", regenResult.ok)
        val regenPayload = json.parseToJsonElement(regenResult.payloadJson).jsonObject
        assertEquals(2, regenPayload["revision"]?.jsonPrimitive?.intOrNull)
        assertEquals(ComicPanelStatus.READY.name, regenPayload["status"]?.jsonPrimitive?.contentOrNull)
        assertEquals(1, regenResult.artifactPaths.size)
        val newImagePath = regenResult.artifactPaths.single()
        assertNotEquals("重绘后应生成新版本图片文件", oldFirstImagePath, newImagePath)
        assertTrue(File(newImagePath).isFile && File(newImagePath).length() > 0L)

        // Step 6: export_comic_chapter（条漫合成 + PDF + CBZ 导出）
        val exportResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EXPORT_COMIC_CHAPTER,
            argumentsJson = """
                {
                  "chapter_id": "$chapterId",
                  "export_pdf": true,
                  "export_cbz": true
                }
            """.trimIndent(),
            context = context
        )
        assertTrue("export_comic_chapter 应成功: ${exportResult.summary}", exportResult.ok)
        val exportPayload = json.parseToJsonElement(exportResult.payloadJson).jsonObject
        val stripPaths = exportPayload["exported_strip_paths"]!!.jsonArray.map { it.jsonPrimitive.content }
        val pdfPath = exportPayload["exported_pdf_path"]!!.jsonPrimitive.content
        val cbzPath = exportPayload["exported_cbz_path"]!!.jsonPrimitive.content

        assertTrue("应生成至少 1 张条漫长图", stripPaths.isNotEmpty())
        assertTrue("PDF 文件应存在", pdfPath.isNotBlank() && File(pdfPath).isFile && File(pdfPath).length() > 0L)
        assertTrue("CBZ 文件应存在", cbzPath.isNotBlank() && File(cbzPath).isFile && File(cbzPath).length() > 0L)
        assertTrue(pdfPath in exportResult.artifactPaths)
        assertTrue(cbzPath in exportResult.artifactPaths)
        assertTrue(stripPaths.all { it in exportResult.artifactPaths })

        // Step 7: 导出后再次 list_comic_chapters 验证就绪格数与导出路径
        val listAfter = executor.execute(
            toolName = NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS,
            argumentsJson = "{}",
            context = context
        )
        assertTrue(listAfter.ok)
        val listedAfter = json.parseToJsonElement(listAfter.payloadJson).jsonObject["chapters"]!!.jsonArray[0].jsonObject
        assertEquals(panelCount, listedAfter["ready_panel_count"]?.jsonPrimitive?.intOrNull)
        assertEquals(pdfPath, listedAfter["exported_pdf_path"]?.jsonPrimitive?.contentOrNull)
        assertEquals(cbzPath, listedAfter["exported_cbz_path"]?.jsonPrimitive?.contentOrNull)
    }

    // -------------------------------------------------------------------------
    // 4. 默认项目回退与非法参数容错 + 密钥脱敏
    // -------------------------------------------------------------------------

    @Test
    fun invalidArgumentsAndMissingResources_returnErrorWithoutCrashing() = runTest {
        val (executor, _) = createExecutor()
        val emptyProjectCtx = testContext(projectId = "")

        // 空 projectId 时 list_comic_chapters 应回退到 default_comic_project
        val defaultList = executor.execute(
            toolName = NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS,
            argumentsJson = "",
            context = emptyProjectCtx
        )
        assertTrue(defaultList.ok)
        assertEquals(
            NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID,
            json.parseToJsonElement(defaultList.payloadJson).jsonObject["project_id"]?.jsonPrimitive?.contentOrNull
        )

        // 非法 JSON
        val badJson = executor.execute(
            toolName = NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS,
            argumentsJson = "{invalid_json",
            context = emptyProjectCtx
        )
        assertFalse(badJson.ok)

        // JSON 非对象（数组）
        val arrayJson = executor.execute(
            toolName = NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS,
            argumentsJson = "[1, 2, 3]",
            context = emptyProjectCtx
        )
        assertFalse(arrayJson.ok)

        // 未知工具名
        val unknown = executor.execute(
            toolName = "not_a_comic_tool",
            argumentsJson = "{}",
            context = emptyProjectCtx
        )
        assertFalse(unknown.ok)

        // 非法画风与非法形态
        val badFormat = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """{"format": "3d_vr_movie", "custom_text": "正文"}""",
            context = emptyProjectCtx
        )
        assertFalse(badFormat.ok)

        val badStyle = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """{"art_style": "unknown_style", "custom_text": "正文"}""",
            context = emptyProjectCtx
        )
        assertFalse(badStyle.ok)

        // 缺少正文且无 repository
        val noText = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """{"chapter_number": 1}""",
            context = emptyProjectCtx
        )
        assertFalse(noText.ok)

        // 非法 chapter_number
        val badChapterNum = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """{"chapter_number": 0, "custom_text": "正文"}""",
            context = emptyProjectCtx
        )
        assertFalse(badChapterNum.ok)

        // 路径穿越 chapter_id
        val traversal = executor.execute(
            toolName = NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            argumentsJson = """{"chapter_id": "../escape"}""",
            context = emptyProjectCtx
        )
        assertFalse(traversal.ok)

        // 先创建一话用于测试 edit_comic_panel_bubbles 非法参数
        val adapted = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """{"chapter_number": 1, "format": "页漫", "art_style": "黑白", "custom_text": "第一句。\n第二句。\n第三句。"}""",
            context = emptyProjectCtx
        )
        assertTrue(adapted.ok)

        // 越界 panel_index
        val outOfBounds = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES,
            argumentsJson = """{"chapter_number": 1, "panel_index": 999, "bubbles": []}""",
            context = emptyProjectCtx
        )
        assertFalse(outOfBounds.ok)

        // bubbles 缺少必填 text
        val emptyBubbleText = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES,
            argumentsJson = """{"chapter_number": 1, "panel_index": 1, "bubbles": [{"speaker": "甲", "text": "   "}]}""",
            context = emptyProjectCtx
        )
        assertFalse(emptyBubbleText.ok)

        // 密钥脱敏校验
        val sanitized = NovelAgentComicToolExecutor.sanitizeMessage(
            "Upstream error with Bearer secretToken123456 and sk-live1234567890abcd"
        )
        assertFalse(sanitized.contains("secretToken123456"))
        assertFalse(sanitized.contains("sk-live1234567890abcd"))
        assertTrue(sanitized.contains("[REDACTED]"))
    }

    // -------------------------------------------------------------------------
    // 5. CancellationException 透传校验
    // -------------------------------------------------------------------------

    @Test
    fun execute_rethrowsCancellationExceptionFromPipeline() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val cancellingPipeline = ComicGenerationPipeline(
            comicStore = store,
            llmBackend = null,
            panelImageGenerator = { _, _, _, _ ->
                throw CancellationException("user cancelled render")
            }
        )
        val executor = NovelAgentComicToolExecutor(
            repository = null,
            modelSlotStore = null,
            comicBookStore = store,
            comicGenerationPipeline = cancellingPipeline
        )
        val context = testContext(projectId = "proj_cancel")

        val adaptResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """{"chapter_number": 1, "custom_text": "测试取消透传。\n第二句。\n第三句。"}""",
            context = context
        )
        assertTrue(adaptResult.ok)

        // render_comic_panels 中触发 CancellationException 必须透传
        try {
            executor.execute(
                toolName = NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
                argumentsJson = """{"chapter_number": 1}""",
                context = context
            )
            fail("Expected CancellationException to be rethrown from render_comic_panels")
        } catch (_: CancellationException) {
            // expected
        }

        // regenerate_comic_panel 中触发 CancellationException 必须透传
        try {
            executor.execute(
                toolName = NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL,
                argumentsJson = """{"chapter_number": 1, "panel_index": 1}""",
                context = context
            )
            fail("Expected CancellationException to be rethrown from regenerate_comic_panel")
        } catch (_: CancellationException) {
            // expected
        }
    }
}
