package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.anthropicOutputLimit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class SharedResponsePolicyTest {
    @Test
    fun rewriteKeepsCompleteFieldsWithoutInventingTruncatedDialogue() {
        val response = """<think>discard reasoning</think>
            ```json
            {"visual_prompt":"窗外下雨","dialogue":"未完成
        """.trimIndent()
        val result = Json.parseToJsonElement(LlmJsonPayloads.extractJsonObjectPayload(response)).jsonObject
        assertEquals("窗外下雨", result["visual_prompt"]?.jsonPrimitive?.content)
        assertFalse(result.containsKey("dialogue"))
    }

    @Test
    fun completeJsonAndEscapedBracesSurviveBothEntryPoints() {
        val payload = """{"dialogue":"他说：\"{保留}\"","visual_prompt":"雨夜"}"""
        val response = "<THINK>reasoning</THINK>```json\n$payload\n```"
        assertEquals(payload, LlmJsonPayloads.extractJsonObjectPayload(response))
        assertEquals(payload, LlmJsonPayloads.extractJsonPayload(response))
        assertFalse(LlmJsonPayloads.extractJsonPayloadWithStatus(response).wasTruncatedRepaired)
    }

    @Test
    fun storyboardRepairPreservesCompleteContainersOnly() {
        val response = """[{"panels":[{"visual_prompt":"雨夜"}]},{"panels":[{"visual_prompt":"截断"""
        val result = LlmJsonPayloads.extractJsonPayloadWithStatus(response)
        assertTrue(result.wasTruncatedRepaired)
        assertEquals("""[{"panels":[{"visual_prompt":"雨夜"}]}]""", result.json)
    }

    @Test
    fun anthropicThinkingHasSpaceForTheAnswer() {
        assertEquals(8192, anthropicOutputLimit(0, 4096))
        assertEquals(28672, anthropicOutputLimit(8192, 24576))
        assertEquals(64000, anthropicOutputLimit(64000, 24576))
        assertEquals(123, anthropicOutputLimit(123, null))
        assertEquals(4096, anthropicOutputLimit(0, null))
        assertEquals(Int.MAX_VALUE, anthropicOutputLimit(0, Int.MAX_VALUE))
    }
}
