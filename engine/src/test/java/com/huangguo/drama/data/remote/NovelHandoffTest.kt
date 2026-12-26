package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelHandoffTest {
    @Test fun memoryKeepsOpeningUnresolvedFactsAndLatestEvent() {
        val setup = "旧案发生在江南。未解伏笔：船票失踪。"
        val history = (1..350).joinToString("") { "第${it}天仍在查案。" }
        val result = NovelHandoff.memory(setup, history, "今天结案。", "今天结案。")
        assertTrue(result.length <= 1600)
        assertTrue(result.startsWith("旧案发生在江南。\n未解伏笔：船票失踪。"))
        assertTrue(result.endsWith("第350天仍在查案。\n今天结案。"))
        assertTrue(result.lines().all { it.endsWith("。") })
        assertEquals(result, NovelHandoff.memory(result))
    }

    @Test fun memoryOnlyAbbreviatesOversizeFactsAndKeepsUnicodeIntact() {
        val text = "雨".repeat(389) + "🌧".repeat(400)
        assertEquals(text, NovelHandoff.memory(text))
        val merged = NovelHandoff.memory(text, "🌧".repeat(1000) + "天晴")
        assertTrue(merged.length <= 1600 && merged.endsWith("天晴"))
        assertEquals(merged, merged.toByteArray().decodeToString())
    }

    @Test fun continuationRequiresEvidenceAndAllowsDialogueRepeatedInSource() {
        val shot = StoryboardShot(id = "s", episodeId = "e", projectId = "p", shotIndex = 1,
            scale = ShotScale.CU, visualPrompt = "桥头", dialogue = "小雨：回头！")
        val first = listOf(shot)
        NovelHandoff.checkContinuation(first, first, "“回头！”")
        assertTrue(runCatching { NovelHandoff.remainingTail("“回头看我！”人群散去。", first) }.isFailure)
        val unrelated = shot.copy(visualPrompt = "山野", dialogue = "发生什么事了")
        assertTrue(runCatching { NovelHandoff.checkContinuation(first, listOf(unrelated), "刺客出现。") }.isFailure)
        assertTrue(runCatching { NovelHandoff.checkContinuation(first, first, "刺客出现。“回头！”") }.isFailure)
    }
}
