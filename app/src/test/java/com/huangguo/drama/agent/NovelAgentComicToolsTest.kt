package com.huangguo.drama.agent

import android.graphics.Bitmap
import android.graphics.Color
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import kotlin.time.Duration.Companion.seconds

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

    private fun writeQualityValidPng(file: File, width: Int = 128, height: Int = 128): File {
        file.parentFile?.mkdirs()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val r = (x * 7 + y * 13) and 0xFF
                    val g = (x * 11 + y * 5 + 73) and 0xFF
                    val b = (x * 3 + y * 17 + 191) and 0xFF
                    pixels[y * width + x] = Color.argb(255, r, g, b)
                }
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bitmap.recycle()
        }
        // 确保测试产物严格超过 ComicQualityGate.MIN_VALID_IMAGE_BYTES (1024B)
        if (file.length() < ComicQualityGate.MIN_VALID_IMAGE_BYTES) {
            FileOutputStream(file, true).use { out ->
                out.write(ByteArray(ComicQualityGate.MIN_VALID_IMAGE_BYTES.toInt()))
            }
        }
        return file
    }

    private fun createExecutor(
        store: ComicBookStore = ComicBookStore(tempFolder.root),
        llmBackend: AgentLlmBackend? = null,
        qualityGate: ComicQualityGate? = null,
        imageCalls: AtomicInteger = AtomicInteger(0),
        failPanelPredicate: (String) -> Boolean = { false },
        writeLargeImages: Boolean = false,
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
                    val written = if (writeLargeImages) {
                        writeQualityValidPng(outputFile)
                    } else {
                        writeValidPng(outputFile)
                    }
                    Result.success(written)
                }
            }
        )
        val executor = NovelAgentComicToolExecutor(
            repository = null,
            modelSlotStore = null,
            comicBookStore = store,
            comicGenerationPipeline = pipeline,
            qualityGate = qualityGate
        )
        return executor to store
    }

    // -------------------------------------------------------------------------
    // 1. 10 个工具的 toolSpecs() Schema 完整性与 supports() 路由校验
    // -------------------------------------------------------------------------

    @Test
    fun toolSpecs_exposesTenValidComicSchemasAndSupportsRouting() {
        val specs = NovelAgentComicTools.toolSpecs()
        assertEquals(10, specs.size)
        assertEquals(10, NovelAgentComicTools.TOOL_NAMES.size)

        val expectedNames = setOf(
            NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS,
            NovelAgentComicTools.TOOL_GET_COMIC_CHAPTER,
            NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES,
            NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL,
            NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
            NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE,
            NovelAgentComicTools.TOOL_DELETE_COMIC_CHAPTER,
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

        val editStructureSpec = specs.first { it.name == NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE }
        val structureSchema = json.parseToJsonElement(editStructureSpec.parametersSchemaJson).jsonObject
        val structureRequired = structureSchema["required"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        assertTrue("edit_comic_structure 应声明 action 为必填", "action" in structureRequired)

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
    fun endToEndComicWorkflow_adaptListEditRenderRegenerateExport() = runTest(timeout = 60.seconds) {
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
        // Robolectric ShadowPdfDocument.writeTo 为空实现（写入 0 字节），仅校验文件已落盘存在；CBZ 仍校验非空字节
        assertTrue("PDF 文件应存在", pdfPath.isNotBlank() && File(pdfPath).isFile)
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
    // 4. get_comic_chapter 完整字段与分页详情校验
    // -------------------------------------------------------------------------

    @Test
    fun getComicChapter_returnsFullPanelAndPageDetails() = runTest {
        val (executor, _) = createExecutor()
        val context = testContext(projectId = "proj_get_detail")

        val adaptResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """
                {
                  "chapter_number": 2,
                  "format": "页漫",
                  "art_style": "黑白",
                  "title": "第二话 雾夜伏击",
                  "custom_text": "雾气弥漫巷口。\n少年拔刀：“谁在那里！”\n屋檐黑影掠过。\n火花四溅。\n长刀落地。\n沉默笼罩小巷。"
                }
            """.trimIndent(),
            context = context
        )
        assertTrue(adaptResult.ok)

        val getResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_GET_COMIC_CHAPTER,
            argumentsJson = """{"chapter_number": 2}""",
            context = context
        )
        assertTrue("get_comic_chapter 应成功: ${getResult.summary}", getResult.ok)
        val payload = json.parseToJsonElement(getResult.payloadJson).jsonObject
        assertEquals("comic_ch_2", payload["chapter_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("第二话 雾夜伏击", payload["title"]?.jsonPrimitive?.contentOrNull)

        val panels = payload["panels"]!!.jsonArray
        assertTrue("panels 应非空", panels.size >= 6)
        val firstPanel = panels[0].jsonObject
        assertTrue(firstPanel["panel_id"]?.jsonPrimitive?.contentOrNull.orEmpty().isNotBlank())
        assertEquals(1, firstPanel["panel_index"]?.jsonPrimitive?.intOrNull)
        assertEquals(ComicPanelStatus.PENDING.name, firstPanel["status"]?.jsonPrimitive?.contentOrNull)
        assertTrue(firstPanel["visual_prompt"]?.jsonPrimitive?.contentOrNull.orEmpty().isNotBlank())
        assertTrue(firstPanel["camera_angle"]?.jsonPrimitive?.contentOrNull.orEmpty().isNotBlank())
        assertNotNull(firstPanel["character_names"]?.jsonArray)
        assertEquals(0, firstPanel["quality_score"]?.jsonPrimitive?.intOrNull)
        assertEquals("", firstPanel["error_message"]?.jsonPrimitive?.contentOrNull)
        assertNotNull(firstPanel["bubbles"]?.jsonArray)

        val pages = payload["pages"]!!.jsonArray
        assertTrue("页漫应包含分页信息", pages.isNotEmpty())
        val firstPage = pages[0].jsonObject
        assertEquals(1, firstPage["page_index"]?.jsonPrimitive?.intOrNull)
        assertTrue(firstPage["layout_template"]?.jsonPrimitive?.contentOrNull.orEmpty().isNotBlank())
        assertTrue(firstPage["panel_ids"]!!.jsonArray.isNotEmpty())
    }

    // -------------------------------------------------------------------------
    // 5. inspect_comic_quality 本地体检降级、落盘评分与 auto_regenerate 单次上限校验
    // -------------------------------------------------------------------------

    @Test
    fun inspectComicQuality_persistsScoresAndAutoRegeneratesFailedPanelsOnce() = runTest {
        val regenAttemptsByPanel = mutableMapOf<String, Int>()
        val store = ComicBookStore(tempFolder.root)
        var failPanelId = ""
        var failOnRegen = false

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            llmBackend = null,
            panelImageGenerator = { panel, _, _, outputFile ->
                regenAttemptsByPanel[panel.id] = (regenAttemptsByPanel[panel.id] ?: 0) + 1
                if (panel.id == failPanelId && failOnRegen) {
                    // 写入小于 1024B 的极小文件：生图调用本身返回成功，但仍无法通过 ComicQualityGate 体积硬体检
                    outputFile.parentFile?.mkdirs()
                    outputFile.writeBytes(ByteArray(32) { 1 })
                    Result.success(outputFile)
                } else {
                    Result.success(writeQualityValidPng(outputFile))
                }
            }
        )
        val executor = NovelAgentComicToolExecutor(
            repository = null,
            modelSlotStore = null,
            comicBookStore = store,
            comicGenerationPipeline = pipeline,
            qualityGate = ComicQualityGate(llmBackend = null)
        )
        val context = testContext(projectId = "proj_quality")

        val adaptResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """
                {
                  "chapter_number": 1,
                  "format": "条漫",
                  "custom_text": "第一镜。\n第二镜。\n第三镜。\n第四镜。\n第五镜。\n第六镜。"
                }
            """.trimIndent(),
            context = context
        )
        assertTrue(adaptResult.ok)
        val chapterId = "comic_ch_1"

        // 先渲染全部格（均为 >= 1024B 有效 PNG）
        val renderResult = executor.execute(
            toolName = NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            argumentsJson = """{"chapter_id": "$chapterId"}""",
            context = context
        )
        assertTrue(renderResult.ok)

        // 破坏第 2 格图片路径，使其无法通过本地硬体检
        val chapterBeforeInspect = store.loadChapter("proj_quality", chapterId)!!
        val secondPanel = chapterBeforeInspect.panels.sortedBy { it.panelIndex }[1]
        failPanelId = secondPanel.id
        store.updatePanel("proj_quality", chapterId, failPanelId) { panel ->
            panel.copy(imagePath = "")
        }
        regenAttemptsByPanel.clear()

        // 1) 不开启 auto_regenerate：应检出 1 格失败并持久化其他格 80 分、失败格 0 分
        val inspectOnly = executor.execute(
            toolName = NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
            argumentsJson = """{"chapter_id": "$chapterId", "auto_regenerate": false}""",
            context = context
        )
        assertTrue(inspectOnly.ok)
        val inspectOnlyPayload = json.parseToJsonElement(inspectOnly.payloadJson).jsonObject
        assertEquals(false, inspectOnlyPayload["passed"]?.jsonPrimitive?.booleanOrNull)
        val failedPanels = inspectOnlyPayload["failed_panels"]!!.jsonArray
        assertEquals(1, failedPanels.size)
        assertEquals(failPanelId, failedPanels[0].jsonObject["panel_id"]?.jsonPrimitive?.contentOrNull)
        assertTrue(
            "失败分格应附带 suggested_prompt_fix",
            failedPanels[0].jsonObject["suggested_prompt_fix"]?.jsonPrimitive?.contentOrNull.orEmpty().isNotBlank()
        )
        assertEquals(0, regenAttemptsByPanel[failPanelId] ?: 0)

        val persistedAfterInspectOnly = store.loadChapter("proj_quality", chapterId)!!
        assertEquals(
            ComicQualityGate.LOCAL_FALLBACK_SCORE,
            persistedAfterInspectOnly.panels.sortedBy { it.panelIndex }[0].qualityScore
        )
        assertEquals(0, persistedAfterInspectOnly.panels.first { it.id == failPanelId }.qualityScore)

        // 2) 开启 auto_regenerate 且允许重绘成功：仅对失败格重试 1 次后全部通过
        failOnRegen = false
        val inspectAndFix = executor.execute(
            toolName = NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
            argumentsJson = """{"chapter_id": "$chapterId", "auto_regenerate": true}""",
            context = context
        )
        assertTrue(inspectAndFix.ok)
        val fixedPayload = json.parseToJsonElement(inspectAndFix.payloadJson).jsonObject
        assertEquals(true, fixedPayload["passed"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(ComicQualityGate.LOCAL_FALLBACK_SCORE, fixedPayload["average_score"]?.jsonPrimitive?.intOrNull)
        assertEquals(0, fixedPayload["failed_panels"]!!.jsonArray.size)
        assertEquals(listOf(failPanelId), fixedPayload["regenerated_panel_ids"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("每格自动重绘应严格限制为 1 次", 1, regenAttemptsByPanel[failPanelId])

        val persistedAfterFix = store.loadChapter("proj_quality", chapterId)!!
        assertEquals(
            ComicQualityGate.LOCAL_FALLBACK_SCORE,
            persistedAfterFix.panels.first { it.id == failPanelId }.qualityScore
        )

        // 3) 单格质检 + 即使重绘后仍失败也严格只重试 1 次
        store.updatePanel("proj_quality", chapterId, failPanelId) { it.copy(imagePath = "") }
        regenAttemptsByPanel.clear()
        failOnRegen = true
        val singleInspectStillFailed = executor.execute(
            toolName = NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
            argumentsJson = """{"chapter_id": "$chapterId", "panel_id": "$failPanelId", "auto_regenerate": true}""",
            context = context
        )
        assertTrue(singleInspectStillFailed.ok)
        val singlePayload = json.parseToJsonElement(singleInspectStillFailed.payloadJson).jsonObject
        assertEquals(false, singlePayload["passed"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(1, singlePayload["inspected_panels"]?.jsonPrimitive?.intOrNull)
        assertEquals("即使仍失败也最多重试 1 次", 1, regenAttemptsByPanel[failPanelId])
    }

    // -------------------------------------------------------------------------
    // 6. delete_comic_chapter 安全校验与删除验证
    // -------------------------------------------------------------------------

    @Test
    fun deleteComicChapter_validatesIdsAndRemovesChapterFromStore() = runTest {
        val (executor, store) = createExecutor()
        val context = testContext(projectId = "proj_delete")

        val adapted = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """{"chapter_number": 1, "custom_text": "一。\n二。\n三。\n四。\n五。\n六。"}""",
            context = context
        )
        assertTrue(adapted.ok)
        assertNotNull(store.loadChapter("proj_delete", "comic_ch_1"))

        // 路径穿越 ID 必须拒绝
        val badId = executor.execute(
            toolName = NovelAgentComicTools.TOOL_DELETE_COMIC_CHAPTER,
            argumentsJson = """{"chapter_id": "../secret"}""",
            context = context
        )
        assertFalse(badId.ok)

        // 正常删除
        val deleted = executor.execute(
            toolName = NovelAgentComicTools.TOOL_DELETE_COMIC_CHAPTER,
            argumentsJson = """{"chapter_id": "comic_ch_1"}""",
            context = context
        )
        assertTrue("delete_comic_chapter 应成功: ${deleted.summary}", deleted.ok)
        val deletePayload = json.parseToJsonElement(deleted.payloadJson).jsonObject
        assertEquals(true, deletePayload["deleted"]?.jsonPrimitive?.booleanOrNull)
        assertNull("删除后 chapter 应不存在", store.loadChapter("proj_delete", "comic_ch_1"))

        // 重复删除应报错
        val deleteAgain = executor.execute(
            toolName = NovelAgentComicTools.TOOL_DELETE_COMIC_CHAPTER,
            argumentsJson = """{"chapter_id": "comic_ch_1"}""",
            context = context
        )
        assertFalse(deleteAgain.ok)
    }

    // -------------------------------------------------------------------------
    // 7. edit_comic_structure 四种结构动作与页漫缓存失效验证
    // -------------------------------------------------------------------------

    @Test
    fun editComicStructure_supportsRenameDeleteReorderAndUpdatePageLayout() = runTest {
        val (executor, store) = createExecutor()
        val context = testContext(projectId = "proj_struct")

        val adapted = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """
                {
                  "chapter_number": 1,
                  "format": "页漫",
                  "title": "原标题",
                  "custom_text": "格一。\n格二。\n格三。\n格四。\n格五。\n格六。"
                }
            """.trimIndent(),
            context = context
        )
        assertTrue(adapted.ok)
        val chapterId = "comic_ch_1"

        // 预写入假的 renderedPagePath 以验证结构变更会清理过期页漫缓存
        val initial = store.loadChapter("proj_struct", chapterId)!!
        store.saveChapter(
            initial.copy(
                pages = initial.pages.mapIndexed { idx, p ->
                    p.copy(renderedPagePath = "/tmp/fake_page_${idx + 1}.png")
                }
            )
        )

        // 1) rename_chapter
        val renameRes = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE,
            argumentsJson = """{"chapter_id": "$chapterId", "action": "rename_chapter", "new_title": "第一话 重铸乾坤"}""",
            context = context
        )
        assertTrue("rename_chapter 应成功: ${renameRes.summary}", renameRes.ok)
        assertEquals("第一话 重铸乾坤", store.loadChapter("proj_struct", chapterId)!!.title)

        // 2) update_page_layout
        val layoutRes = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE,
            argumentsJson = """{"chapter_id": "$chapterId", "action": "update_page_layout", "page_index": 1, "layout_template": "GRID_2X2"}""",
            context = context
        )
        assertTrue("update_page_layout 应成功: ${layoutRes.summary}", layoutRes.ok)
        val afterLayout = store.loadChapter("proj_struct", chapterId)!!
        assertEquals(ComicPageLayoutTemplate.GRID_2X2, afterLayout.pages[0].layoutTemplate)
        assertEquals("切换布局后该页 renderedPagePath 应清空", "", afterLayout.pages[0].renderedPagePath)

        // 3) reorder_panels（反转所有格顺序）
        val reversedIds = afterLayout.panels.sortedBy { it.panelIndex }.map { it.id }.reversed()
        val orderJson = reversedIds.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
        val reorderRes = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE,
            argumentsJson = """{"chapter_id": "$chapterId", "action": "reorder_panels", "panel_order": $orderJson}""",
            context = context
        )
        assertTrue("reorder_panels 应成功: ${reorderRes.summary}", reorderRes.ok)
        val afterReorder = store.loadChapter("proj_struct", chapterId)!!
        assertEquals(reversedIds, afterReorder.panels.sortedBy { it.panelIndex }.map { it.id })
        assertTrue("重排后所有页的 renderedPagePath 应清空", afterReorder.pages.all { it.renderedPagePath.isEmpty() })

        // 4) delete_panel（删除第 1 格）
        val firstIdBeforeDelete = afterReorder.panels.sortedBy { it.panelIndex }.first().id
        store.saveChapter(
            afterReorder.copy(
                pages = afterReorder.pages.mapIndexed { idx, p ->
                    p.copy(renderedPagePath = "/tmp/stale_page_${idx + 1}.png")
                }
            )
        )
        val deletePanelRes = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE,
            argumentsJson = """{"chapter_id": "$chapterId", "action": "delete_panel", "panel_id": "$firstIdBeforeDelete"}""",
            context = context
        )
        assertTrue("delete_panel 应成功: ${deletePanelRes.summary}", deletePanelRes.ok)
        val afterDelete = store.loadChapter("proj_struct", chapterId)!!
        assertEquals(reversedIds.size - 1, afterDelete.panels.size)
        assertFalse(afterDelete.panels.any { it.id == firstIdBeforeDelete })
        assertEquals("删除分格所在页的 renderedPagePath 应清空", "", afterDelete.pages[0].renderedPagePath)
    }

    // -------------------------------------------------------------------------
    // 8. edit_comic_panel_bubbles 自定义归一化坐标、尾角指向与页漫缓存失效
    // -------------------------------------------------------------------------

    @Test
    fun editComicPanelBubbles_supportsCustomCoordsTailTargetingAndClearsPageCache() = runTest {
        val (executor, store) = createExecutor()
        val context = testContext(projectId = "proj_bubble_coords")

        val adapted = executor.execute(
            toolName = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER,
            argumentsJson = """
                {
                  "chapter_number": 1,
                  "format": "页漫",
                  "custom_text": "格一。\n格二。\n格三。\n格四。\n格五。\n格六。"
                }
            """.trimIndent(),
            context = context
        )
        assertTrue(adapted.ok)
        val chapterId = "comic_ch_1"

        val initial = store.loadChapter("proj_bubble_coords", chapterId)!!
        assertTrue("页漫至少应有 2 页以便验证单页缓存失效", initial.pages.size >= 2)
        store.saveChapter(
            initial.copy(
                pages = initial.pages.mapIndexed { idx, page ->
                    page.copy(renderedPagePath = "/tmp/manga_page_${idx + 1}.png")
                }
            )
        )

        val editRes = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES,
            argumentsJson = """
                {
                  "chapter_id": "$chapterId",
                  "panel_index": 1,
                  "bubbles": [
                    {
                      "speaker": "林晚",
                      "text": "你看那里！",
                      "type": "SPEECH",
                      "normalized_x": 0.72,
                      "normalized_y": 0.24,
                      "tail_toward_x": 0.45,
                      "tail_toward_y": 0.68,
                      "font_scale": 1.1
                    }
                  ]
                }
            """.trimIndent(),
            context = context
        )
        assertTrue("自定义坐标气泡编辑应成功: ${editRes.summary}", editRes.ok)

        val editPayload = json.parseToJsonElement(editRes.payloadJson).jsonObject
        val bubbleJson = editPayload["bubbles"]!!.jsonArray[0].jsonObject
        assertEquals(ComicBubbleAnchor.CUSTOM.name, bubbleJson["anchor"]?.jsonPrimitive?.contentOrNull)
        assertEquals(0.72, bubbleJson["normalized_x"]!!.jsonPrimitive.doubleOrNull!!, 1e-4)
        assertEquals(0.24, bubbleJson["normalized_y"]!!.jsonPrimitive.doubleOrNull!!, 1e-4)
        assertEquals(0.45, bubbleJson["tail_toward_x"]!!.jsonPrimitive.doubleOrNull!!, 1e-4)
        assertEquals(0.68, bubbleJson["tail_toward_y"]!!.jsonPrimitive.doubleOrNull!!, 1e-4)

        val reloaded = store.loadChapter("proj_bubble_coords", chapterId)!!
        val savedBubble = reloaded.panels.sortedBy { it.panelIndex }.first().bubbles.single()
        assertEquals(ComicBubbleAnchor.CUSTOM, savedBubble.anchor)
        assertEquals(0.72f, savedBubble.normalizedX, 1e-4f)
        assertEquals(0.24f, savedBubble.normalizedY, 1e-4f)
        assertEquals(0.45f, savedBubble.tailTowardX!!, 1e-4f)
        assertEquals(0.68f, savedBubble.tailTowardY!!, 1e-4f)

        assertEquals("包含已编辑分格的第 1 页缓存应清空", "", reloaded.pages[0].renderedPagePath)
        assertEquals("未受影响的第 2 页缓存应保留", "/tmp/manga_page_2.png", reloaded.pages[1].renderedPagePath)

        // 越界坐标（> 1.0）必须拒绝
        val outOfRangeCoord = executor.execute(
            toolName = NovelAgentComicTools.TOOL_EDIT_COMIC_PANEL_BUBBLES,
            argumentsJson = """
                {
                  "chapter_id": "$chapterId",
                  "panel_index": 1,
                  "bubbles": [
                    { "text": "越界测试", "normalized_x": 1.5 }
                  ]
                }
            """.trimIndent(),
            context = context
        )
        assertFalse(outOfRangeCoord.ok)
    }

    // -------------------------------------------------------------------------
    // 9. 默认项目回退与非法参数容错 + 密钥脱敏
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
    // 10. CancellationException 透传校验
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
