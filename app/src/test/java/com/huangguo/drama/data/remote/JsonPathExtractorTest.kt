package com.huangguo.drama.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class JsonPathExtractorTest {

    @Test
    fun `extractString resolves nested objects and array indices`() {
        val raw = """
            {
              "code": 0,
              "data": {
                "task_id": "task_9988",
                "task_result": {
                  "videos": [
                    { "url": "https://cdn.example.com/clip1.mp4" },
                    { "url": "https://cdn.example.com/clip2.mp4" }
                  ]
                }
              },
              "output": ["https://runway.example.com/out.mp4"]
            }
        """.trimIndent()
        val root = JsonPathExtractor.parseOrNull(raw)
        assertNotNull(root)
        assertEquals("task_9988", JsonPathExtractor.extractString(root, "data.task_id"))
        assertEquals(
            "https://cdn.example.com/clip1.mp4",
            JsonPathExtractor.extractString(root, "data.task_result.videos[0].url")
        )
        assertEquals(
            "https://runway.example.com/out.mp4",
            JsonPathExtractor.extractString(root, "output[0]")
        )
        assertEquals("", JsonPathExtractor.extractString(root, "data.missing.field[3]"))
    }

    @Test
    fun `renderTemplate escapes quotes newlines and backslashes`() {
        val tpl = """{"model":"{{model}}","prompt":"{{prompt}}","duration":{{duration}}}"""
        val rendered = JsonPathExtractor.renderTemplate(
            tpl,
            mapOf(
                "model" to "sora-2",
                "prompt" to "林渊说：\"开始\"\n下一行\\路径",
                "duration" to "5"
            )
        )
        val parsed = JsonPathExtractor.parseOrNull(rendered)
        assertNotNull(parsed)
        assertEquals("sora-2", JsonPathExtractor.extractString(parsed, "model"))
        assertEquals("林渊说：\"开始\"\n下一行\\路径", JsonPathExtractor.extractString(parsed, "prompt"))
        assertEquals("5", JsonPathExtractor.extractString(parsed, "duration"))
    }
}
