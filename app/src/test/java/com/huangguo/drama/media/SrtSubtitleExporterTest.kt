package com.huangguo.drama.media

import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SrtSubtitleExporterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun webVttEscapesCuePayloadOnceAndPreservesTimingArrows() {
        val shot = StoryboardShot(
            id = "s", episodeId = "e", projectId = "p", shotIndex = 1, visualPrompt = "",
            dialogue = "A&B --> <b>🎬", narration = "<甲> & 乙"
        )
        val vtt = SrtSubtitleExporter.exportWebVtt(listOf(shot), tempFolder.newFile("cue.vtt")).readText()
        assertTrue(vtt.startsWith("WEBVTT\n\n00:00:00.000 --> "))
        assertEquals(2, vtt.lineSequence().count { "-->" in it })
        assertTrue("【旁白】&lt;甲&gt; &amp; 乙" in vtt)
        assertTrue("A&amp;B --&gt; &lt;b&gt;🎬" in vtt)
        val srt = SrtSubtitleExporter.exportSrt(listOf(shot), outputFile = tempFolder.newFile("cue.srt"))
        assertTrue(shot.dialogue in srt.readText())
    }
}
