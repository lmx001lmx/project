package com.huangguo.drama.ui.workbench

import com.huangguo.drama.copyBounded
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.StringReader

class AssemblyInputRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun detectsMissingDialogueAndNarrationWithoutFlaggingSilentShots() {
        val silent = StoryboardShot("shot", "ep", "project", 1, visualPrompt = "远景", dialogue = " ")
        val voice = temp.newFile("voice.wav").apply { writeBytes(byteArrayOf(1)) }
        val shots = listOf(
            silent,
            silent.copy(shotIndex = 2, dialogue = "对白"),
            silent.copy(shotIndex = 3, narration = "旁白", localAudioPath = temp.newFile().absolutePath),
            silent.copy(shotIndex = 4, dialogue = "已有配音", localAudioPath = voice.absolutePath),
            silent.copy(shotIndex = 5, dialogue = "路径为目录", localAudioPath = temp.root.absolutePath)
        )
        assertEquals(listOf(2, 3, 5), missingVoiceoverIndexes(shots))
        assertTrue(voice.delete())
        assertEquals(listOf(2, 3, 4, 5), missingVoiceoverIndexes(shots))
    }

    @Test fun srtAcceptsExactLimitAndRejectsLargerStreamsWithoutReadingTheTail() {
        assertEquals("字幕", readAssembleSrt(StringReader("\uFEFF字幕")))
        val exact = "字".repeat(MAX_ASSEMBLE_SRT_CHARS)
        assertEquals(exact, readAssembleSrt(StringReader(exact)))
        val oversized = StringReader(exact + "超限内容")
        val failure = assertThrows(IllegalArgumentException::class.java) { readAssembleSrt(oversized) }
        assertTrue(failure.message.orEmpty().contains("超过"))
        assertEquals('限'.code, oversized.read())
    }

    @Test fun binaryImportsRejectEmptyAndOversizedInputsEvenWithoutDeclaredLength() = runTest {
        val limit = 8_192L
        val output = ByteArrayOutputStream()
        val empty = runCatching { copyBounded(ByteArray(0).inputStream(), output, limit) }
        assertTrue(empty.exceptionOrNull() is IllegalArgumentException)
        copyBounded(ByteArray(limit.toInt()).inputStream(), output, limit)
        assertEquals(limit.toInt(), output.size())
        val oversized = ByteArray(limit.toInt() + 2).inputStream()
        output.reset()
        val result = runCatching { copyBounded(oversized, output, limit) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertTrue(output.size() <= limit)
        assertEquals(1, oversized.available())
    }
}
