package com.huangguo.drama.media

import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class TimelineAudioExportRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    private val project = DramaProject("project", "测试", DramaGenre.GOD_OF_WAR, "")
    private val first = Episode("ep1", project.id, 1, "第一章", "", bgmStyle = "")

    private fun shot(episode: Episode) = StoryboardShot(
        id = "shot_${episode.id}", episodeId = episode.id, projectId = project.id, shotIndex = 1,
        visualPrompt = "远景", dialogue = "", durationSeconds = 2, status = ShotStatus.COMPLETED,
        localVideoPath = temp.newFile("${episode.id}.mp4").apply { writeBytes(byteArrayOf(1)) }.absolutePath,
        sfxCue = "none"
    )

    private fun bgm() = temp.newFile("short.wav").apply {
        // 6001 帧 = 750125 微秒，不能先转成毫秒再循环。
        EpisodeAudioMixPipeline.writePcm16MonoWav(this, 8_000, ByteArray(6_001 * 2))
    }

    private fun assertBgmTimeline(json: String, offsetUs: Long, episodeId: String? = null) {
        val draft = Json.parseToJsonElement(json).jsonObject
        val material = draft.getValue("materials").jsonObject.getValue("audios").jsonArray.single().jsonObject
        assertEquals(750_125L, material.getValue("duration").jsonPrimitive.long)
        if (episodeId != null) assertEquals(episodeId, material.getValue("episode_id").jsonPrimitive.content)
        val track = draft.getValue("tracks").jsonArray.single {
            it.jsonObject.getValue("id").jsonPrimitive.content == "track_bgm_0"
        }.jsonObject
        val segments = track.getValue("segments").jsonArray.map { it.jsonObject }
        assertEquals(3, segments.size)
        assertEquals(3, segments.map { it.getValue("id") }.distinct().size)
        var cursor = offsetUs
        segments.forEachIndexed { index, segment ->
            val duration = if (index == 2) 499_750L else 750_125L
            assertEquals(material.getValue("id"), segment.getValue("material_id"))
            assertRange(segment.getValue("source_timerange").jsonObject, 0L, duration)
            assertRange(segment.getValue("target_timerange").jsonObject, cursor, duration)
            cursor += duration
        }
        assertEquals(draft.getValue("duration").jsonPrimitive.long, cursor)
    }

    private fun assertRange(range: JsonObject, start: Long, duration: Long) {
        assertEquals(start, range.getValue("start").jsonPrimitive.long)
        assertEquals(duration, range.getValue("duration").jsonPrimitive.long)
    }

    @Test fun shortBgmRestartsFromZeroAndTrimsLastLoop() {
        val dir = JianyingDraftExporter().exportDraftBundle(project, first, listOf(shot(first)), temp.root, bgm())
        assertBgmTimeline(File(dir, "draft_content.json").readText(), 0L)
    }

    @Test fun multiChapterBgmStartsAtTheChapterBoundary() {
        val second = first.copy(id = "ep2", episodeNumber = 2)
        val zip = JianyingDraftExporter().exportMultiChapterJianyingDraft(
            project, listOf(first to listOf(shot(first)), second to listOf(shot(second))),
            File(temp.root, "multi.zip"), bgmFilesByEpisodeId = mapOf(second.id to bgm())
        )
        ZipFile(zip).use { archive ->
            val entry = archive.entries().asSequence().single { it.name.endsWith("draft_content.json") }
            assertBgmTimeline(archive.getInputStream(entry).bufferedReader().use { it.readText() }, 2_000_000L, second.id)
        }
    }

    @Test fun literalPlusInCustomEffectFilenameIsNotAnInstructionToMix() {
        val source = temp.newFile("wind + rain.wav")
        EpisodeAudioMixPipeline.writePcm16MonoWav(source, 8_000, ByteArray(4_000) { 7 })
        val custom = shot(first).copy(sfxCue = source.absolutePath)
        val dir = JianyingDraftExporter().exportDraftBundle(project, first, listOf(custom), temp.root)
        val draft = Json.parseToJsonElement(File(dir, "draft_content.json").readText()).jsonObject
        val effect = draft.getValue("materials").jsonObject.getValue("audios").jsonArray.single().jsonObject
        assertEquals(250_000L, effect.getValue("duration").jsonPrimitive.long)
        val copied = File(dir, effect.getValue("path").jsonPrimitive.content)
        assertTrue(source.readBytes().contentEquals(copied.readBytes()))
    }

    @Test fun mergedExportChecksEachLocalEffectAndKeepsLastGoodPackagesOnFailure() {
        val episode = first.copy(exportedVideoPath = "film.mp4")
        val effect = temp.newFile("custom.wav")
        EpisodeAudioMixPipeline.writePcm16MonoWav(effect, 16_000, ByteArray(8_000))
        val merged = shot(episode).copy(sfxCue = "${effect.absolutePath} + slap")
        val xmlZip = File(temp.root, "complete.zip")
        fun fcp(shot: StoryboardShot, music: File? = null) = FcpXmlTimelineExporter { false }.exportFcpXmlPackageZip(
            project.toEntity(), episode.toEntity(), listOf(shot.toEntity()), outputZipFile = xmlZip, bgmFile = music
        )
        fun draft(shot: StoryboardShot) = JianyingDraftExporter().exportDraftZip(project, episode, listOf(shot), temp.root)
        fcp(merged)
        val draftZip = draft(merged)
        val originalXml = xmlZip.readBytes()
        val originalDraft = draftZip.readBytes()
        val missing = File(temp.root, "missing.wav")
        assertTrue(runCatching { fcp(merged, missing) }.isFailure)
        val missingVoice = merged.copy(localAudioPath = missing.path)
        assertTrue(runCatching { fcp(missingVoice) }.isFailure)
        assertTrue(runCatching { draft(missingVoice) }.isFailure)
        assertTrue(effect.delete())
        for (cue in listOf(merged.sfxCue, "slap + ${effect.absolutePath}")) {
            val broken = merged.copy(sfxCue = cue)
            assertTrue(runCatching { fcp(broken) }.isFailure)
            assertTrue(runCatching { draft(broken) }.isFailure)
        }
        assertTrue(originalXml.contentEquals(xmlZip.readBytes()))
        assertTrue(originalDraft.contentEquals(draftZip.readBytes()))
    }

    @Test fun fcpxmlPackagesOneSimultaneousMixForMergedEffects() {
        val merged = shot(first).copy(sfxCue = "slap + whoosh")
        val result = FcpXmlTimelineExporter { false }.exportFcpXmlPackageZip(
            project.toEntity(), first.toEntity(), listOf(merged.toEntity()), outputZipFile = File(temp.root, "fx.zip")
        )
        ZipFile(result.xmlFile).use { archive ->
            val entries = archive.entries().asSequence().toList()
            val mix = entries.single { it.name.startsWith("media/sfx_mix_") && it.name.endsWith(".wav") }
            val xml = archive.getInputStream(entries.single { it.name.endsWith(".fcpxml") })
                .bufferedReader().use { it.readText() }
            assertTrue(xml.contains("file://./${mix.name}"))
            val effects = xml.lineSequence().single { it.contains("audioRole=\"effects\"") }
            assertTrue(effects.contains("lane=\"3\""))
            val mixedFile = temp.newFile("mixed.wav")
            archive.getInputStream(mix).use { input -> mixedFile.outputStream().use { input.copyTo(it) } }
            val lengths = listOf(SfxCueType.SLAP, SfxCueType.WHOOSH).map { cue ->
                val wav = File(temp.root, "${cue.id}.wav")
                BuiltInSfxSynthesizer.generateSfxWav(cue, wav)
                requireNotNull(probeTimelineAudioDurationUs(wav))
            }
            assertEquals(lengths.max(), requireNotNull(probeTimelineAudioDurationUs(mixedFile)))
        }
    }
}
