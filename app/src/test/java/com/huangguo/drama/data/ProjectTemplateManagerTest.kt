package com.huangguo.drama.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ProjectTemplateManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `exportTemplateJson and importTemplateJson preserve all fields in round trip`() {
        val original = ProjectStyleTemplate(
            templateVersion = 1,
            templateId = "tpl_custom_001",
            name = "雨夜悬疑胶片感",
            description = "低照度冷暖对比与手持呼吸感镜头",
            visualStyleTag = "35mm胶片颗粒，青橙暗调",
            moodboardPrompt = "Rainy noir street, sodium streetlamp glow, wet reflections",
            globalSeed = 987654321L,
            customPresetsJson = """[{"id":"custom_1","name":"雨夜逆光"}]""",
            defaultPlatformName = "COMIC_PAGE",
            assFontName = "Source Han Sans CN",
            assFontSize = 48,
            createdAtMs = 1_710_000_123_456L
        )

        val json = ProjectTemplateManager.exportTemplateJson(original)
        val restored = ProjectTemplateManager.importTemplateJson(json)

        assertEquals(original, restored)

        val withoutSeed = original.copy(templateId = "tpl_custom_002", globalSeed = null)
        val restoredWithoutSeed = ProjectTemplateManager.importTemplateJson(
            ProjectTemplateManager.exportTemplateJson(withoutSeed)
        )
        assertNull(restoredWithoutSeed.globalSeed)
        assertEquals(withoutSeed, restoredWithoutSeed)
    }

    @Test
    fun `importTemplateJson throws IllegalArgumentException on malformed or incomplete json`() {
        val invalidPayloads = listOf(
            "",
            "   ",
            "{not valid json",
            "[]",
            """{"templateVersion":1,"name":"缺少ID"}""",
            """{"templateVersion":1,"templateId":"tpl_1","name":"   "}""",
            """{"templateVersion":0,"templateId":"tpl_1","name":"非法版本"}""",
            """{"templateVersion":1,"templateId":"tpl_1","name":"非法种子","globalSeed":"abc"}"""
        )

        invalidPayloads.forEach { payload ->
            try {
                ProjectTemplateManager.importTemplateJson(payload)
                fail("Expected IllegalArgumentException for payload: $payload")
            } catch (e: IllegalArgumentException) {
                assertTrue(!e.message.isNullOrBlank())
            }
        }
    }

    @Test
    fun `concurrent saves use independent temporary files`() {
        val file = File(tempFolder.newFolder("concurrent"), "x")
        val templates = ProjectTemplateManager.builtInTemplates()
        val executor = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 20).map { index ->
                executor.submit(java.util.concurrent.Callable {
                    ProjectTemplateManager.saveTemplateToFile(templates[index % templates.size], file)
                })
            }
            futures.forEach { it.get() }
            assertTrue(ProjectTemplateManager.loadTemplateFromFile(file) in templates)
            assertEquals(listOf("x"), file.parentFile!!.listFiles()!!.map { it.name })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `builtInTemplates provides at least 3 templates and file save list load works`() {
        val builtIns = ProjectTemplateManager.builtInTemplates()
        assertTrue("Built-in template count should be >= 3", builtIns.size >= 3)
        assertEquals(builtIns.size, builtIns.map { it.templateId }.toSet().size)
        assertTrue(builtIns.all { it.name.isNotBlank() && it.visualStyleTag.isNotBlank() && it.moodboardPrompt.isNotBlank() })

        builtIns.forEach { template ->
            val json = ProjectTemplateManager.exportTemplateJson(template)
            assertTrue(!json.contains("\"assFontName\"") && !json.contains("\"assFontSize\""))
            assertEquals(template, ProjectTemplateManager.importTemplateJson(json))
        }

        val dir = tempFolder.newFolder("templates")
        val firstFile = File(dir, "${builtIns[0].templateId}.json")
        val secondFile = File(dir, "${builtIns[1].templateId}.json")

        ProjectTemplateManager.saveTemplateToFile(builtIns[0], firstFile)
        ProjectTemplateManager.saveTemplateToFile(builtIns[1], secondFile)
        File(dir, "broken.json").writeText("{corrupted", Charsets.UTF_8)
        File(dir, "readme.txt").writeText("ignored", Charsets.UTF_8)

        val loadedFirst = ProjectTemplateManager.loadTemplateFromFile(firstFile)
        assertEquals(builtIns[0], loadedFirst)

        val listed = ProjectTemplateManager.listSavedTemplates(dir)
        assertEquals(2, listed.size)
        assertEquals(builtIns[1].templateId, listed[0].templateId)
        assertEquals(builtIns[0].templateId, listed[1].templateId)

        val missingDir = File(tempFolder.root, "non_existent_dir")
        assertTrue(ProjectTemplateManager.listSavedTemplates(missingDir).isEmpty())
    }
}
