package com.huangguo.drama.domain

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.EpisodeMediaComposer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PacingAndHookTest {

    private fun makeEpisode(
        hookEnding: String = ""
    ): Episode = Episode(
        id = "ep_1",
        projectId = "proj_1",
        episodeNumber = 1,
        title = "第1集 归来",
        synopsis = "主角在宴会大厅重返巅峰",
        hookEnding = hookEnding
    )

    private fun makeShot(
        id: String,
        shotIndex: Int,
        scale: ShotScale = ShotScale.WS,
        cameraMovement: CameraMovement = CameraMovement.FIXED,
        visualPrompt: String = "宴会大厅全景人物站立对话",
        dialogue: String = "今天天气很不错，我们慢慢聊一下这件事吧",
        emotionMood: String = "平静",
        sfxCue: String = "",
        transitionType: String = "cut"
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = shotIndex,
        scale = scale,
        cameraMovement = cameraMovement,
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        emotionMood = emotionMood,
        sfxCue = sfxCue,
        transitionType = transitionType
    )

    @Test
    fun diagnoseScoresLowForFlatScriptAndProvidesActionableSuggestions() {
        val flatEpisode = makeEpisode(hookEnding = "")
        val flatShots = listOf(
            makeShot(
                id = "s1",
                shotIndex = 0,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.FIXED,
                dialogue = "今天我们大家坐在这里主要是想把之前公司合同里的每一个细节都逐条核对清楚，不要有任何遗漏"
            ),
            makeShot(
                id = "s2",
                shotIndex = 1,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.FIXED,
                dialogue = "其实我也觉得这件事情还需要再花一点时间仔细研究一下，毕竟大家都有各自的考虑和安排"
            ),
            makeShot(
                id = "s3",
                shotIndex = 2,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.FIXED,
                dialogue = "那我们就先按照原计划继续推进吧，等下周开会的时候再看看具体的执行进度怎么样"
            )
        )

        val report = DramaPacingDoctor.diagnose(flatEpisode, flatShots)

        assertTrue("Expected low score (< 50), got ${report.score}", report.score < 50)
        assertEquals("C 留存偏弱", report.grade)
        assertTrue(report.suggestions.isNotEmpty())
        assertTrue(
            "Expected first-shot suggestion in ${report.suggestions}",
            report.suggestions.any { it.contains("首镜建议改用特写/大特写+推进运镜并压短前3秒台词钩子") }
        )
        assertTrue(
            "Expected long-dialogue suggestion in ${report.suggestions}",
            report.suggestions.any { it.contains("拆句提速") }
        )
        assertTrue(report.highlightSummary.isNotBlank())
    }

    @Test
    fun diagnoseScoresHighForViralDramaScript() {
        val viralEpisode = makeEpisode(hookEnding = "神秘黑衣人摘下面具，竟是失踪三年的亲生父亲！")
        val viralShots = listOf(
            makeShot(
                id = "v1",
                shotIndex = 0,
                scale = ShotScale.CU,
                cameraMovement = CameraMovement.PUSH_IN,
                visualPrompt = "暴雨夜女主眼神凌厉逼近镜头",
                dialogue = "三年了，这一巴掌我亲自讨回来！",
                emotionMood = "爆发",
                sfxCue = "slap",
                transitionType = "cut"
            ),
            makeShot(
                id = "v2",
                shotIndex = 1,
                scale = ShotScale.OTS,
                cameraMovement = CameraMovement.FOLLOW,
                visualPrompt = "反派踉跄后退打翻红酒杯",
                dialogue = "你竟敢动手？保安给我上！",
                emotionMood = "震惊",
                sfxCue = "shatter",
                transitionType = "cut"
            ),
            makeShot(
                id = "v3",
                shotIndex = 2,
                scale = ShotScale.ECU,
                cameraMovement = CameraMovement.PAN_UP,
                visualPrompt = "黑金徽章特写灯光一闪",
                dialogue = "看清楚，天穹集团真正的主人是谁！",
                emotionMood = "反转高潮",
                sfxCue = "boom",
                transitionType = "flash_white"
            )
        )

        val report = DramaPacingDoctor.diagnose(viralEpisode, viralShots)

        assertTrue("Expected viral S-tier score (>= 85), got ${report.score}", report.score >= 85)
        assertEquals("S 爆款潜质", report.grade)
        assertTrue("Expected no suggestions for S-tier script, got ${report.suggestions}", report.suggestions.isEmpty())
        assertTrue(report.highlightSummary.contains("亮点"))
    }

    @Test
    fun autoOptimizePacingUpgradesFirstShotBreaksRepetitionInfersSfxBoostsLastShotAndImprovesScore() {
        val episode = makeEpisode(hookEnding = "下一秒，隐藏十年的真实身份彻底曝光！")
        // Intentionally pass shots out of shotIndex order
        val rawShots = listOf(
            makeShot(
                id = "shot_3",
                shotIndex = 3,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.FIXED,
                visualPrompt = "黑衣人推开宴会大门逆光走来",
                dialogue = "你以为这就结束了吗？",
                emotionMood = "反转高潮",
                sfxCue = "",
                transitionType = "cut"
            ),
            makeShot(
                id = "shot_1",
                shotIndex = 1,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.FIXED,
                visualPrompt = "女主扬手一巴掌狠狠打脸反派",
                dialogue = "这一记耳光替我妈还你！",
                emotionMood = "愤怒",
                sfxCue = "",
                transitionType = "cut"
            ),
            makeShot(
                id = "shot_2",
                shotIndex = 2,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.FIXED,
                visualPrompt = "宾客交头接耳神色紧张",
                dialogue = "场面彻底失控了。",
                emotionMood = "紧张",
                sfxCue = "",
                transitionType = "cut"
            ),
            makeShot(
                id = "shot_0",
                shotIndex = 0,
                scale = ShotScale.WS,
                cameraMovement = CameraMovement.FIXED,
                visualPrompt = "宴会厅大门缓缓打开",
                dialogue = "我回来了。",
                emotionMood = "冷静",
                sfxCue = "",
                transitionType = "cut"
            )
        )

        val beforeReport = DramaPacingDoctor.diagnose(episode, rawShots)
        val optimized = DramaPacingDoctor.autoOptimizePacing(episode, rawShots)
        val afterReport = DramaPacingDoctor.diagnose(episode, optimized)

        // Preserves total count, IDs, and sorts by shotIndex
        assertEquals(rawShots.size, optimized.size)
        assertEquals(listOf("shot_0", "shot_1", "shot_2", "shot_3"), optimized.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), optimized.map { it.shotIndex })

        // First shot upgraded from WS + FIXED -> CU + PUSH_IN
        assertEquals(ShotScale.CU, optimized[0].scale)
        assertEquals(CameraMovement.PUSH_IN, optimized[0].cameraMovement)

        // Adjacent shots must not repeat the same scale or camera movement
        for (i in 1 until optimized.size) {
            assertNotEquals(
                "Adjacent shots ${i - 1} and $i repeated scale ${optimized[i].scale}",
                optimized[i - 1].scale,
                optimized[i].scale
            )
            assertNotEquals(
                "Adjacent shots ${i - 1} and $i repeated cameraMovement ${optimized[i].cameraMovement}",
                optimized[i - 1].cameraMovement,
                optimized[i].cameraMovement
            )
        }

        // Inferred SFX for shot_1 ("巴掌"/"耳光" -> "slap")
        assertEquals("slap", optimized[1].sfxCue)

        // Last climax/hook shot upgraded to flash_white + boom
        val lastShot = optimized.last()
        assertEquals("flash_white", lastShot.transitionType)
        assertEquals("boom", lastShot.sfxCue)

        // Strict score improvement after optimization
        assertTrue(
            "Expected optimized score (${afterReport.score}) > before score (${beforeReport.score})",
            afterReport.score > beforeReport.score
        )
    }

    @Test
    fun autoOptimizePacingPreservesManualSfxAndHandlesEmptyShotsSafely() {
        val episode = makeEpisode(hookEnding = "真相即将揭晓！")

        assertTrue(DramaPacingDoctor.autoOptimizePacing(episode, emptyList()).isEmpty())
        val emptyReport = DramaPacingDoctor.diagnose(episode, emptyList())
        assertEquals(0, emptyReport.score)
        assertEquals("C 留存偏弱", emptyReport.grade)

        val shots = listOf(
            makeShot(
                id = "m1",
                shotIndex = 0,
                scale = ShotScale.MS,
                cameraMovement = CameraMovement.FIXED,
                visualPrompt = "红酒杯摔碎在地面",
                dialogue = "你给我站住！",
                sfxCue = "shatter",
                transitionType = "cut"
            ),
            makeShot(
                id = "m2",
                shotIndex = 1,
                scale = ShotScale.MS,
                cameraMovement = CameraMovement.FIXED,
                visualPrompt = "大门轰然打开众人震惊",
                dialogue = "怎么会是你？！",
                emotionMood = "反转高潮",
                sfxCue = "heartbeat",
                transitionType = "cut"
            )
        )

        val optimized = DramaPacingDoctor.autoOptimizePacing(episode, shots)
        assertEquals(ShotScale.CU, optimized[0].scale)
        assertEquals(CameraMovement.PUSH_IN, optimized[0].cameraMovement)
        assertEquals("shatter", optimized[0].sfxCue)
        // Manual sfxCue on last shot should be preserved while transition still upgrades to flash_white
        assertEquals("heartbeat", optimized[1].sfxCue)
        assertEquals("flash_white", optimized[1].transitionType)
    }

    @Test
    fun renderHookBannerBitmapProduces920x112BitmapHandlesLongTextAndRecyclesCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val composer = EpisodeMediaComposer(context)

        val normalBitmap = composer.renderHookBannerBitmap("神秘黑衣人摘下面具，竟是失踪三年的亲生父亲！")
        try {
            assertEquals(920, normalBitmap.width)
            assertEquals(112, normalBitmap.height)
            assertEquals(Bitmap.Config.ARGB_8888, normalBitmap.config)
            assertFalse(normalBitmap.isRecycled)
        } finally {
            normalBitmap.recycle()
        }
        assertTrue(normalBitmap.isRecycled)

        val longText = "下集高能预警：\n\n婚礼现场大屏突然播放三年前的监控录像，\t全城豪门瞬间哗然，谁才是幕后真正黑手？"
        val longBitmap = composer.renderHookBannerBitmap(longText)
        try {
            assertEquals(920, longBitmap.width)
            assertEquals(112, longBitmap.height)
            assertEquals(Bitmap.Config.ARGB_8888, longBitmap.config)
            assertFalse(longBitmap.isRecycled)
        } finally {
            longBitmap.recycle()
        }
        assertTrue(longBitmap.isRecycled)

        val blankBitmap = composer.renderHookBannerBitmap("   ")
        try {
            assertEquals(920, blankBitmap.width)
            assertEquals(112, blankBitmap.height)
            assertFalse(blankBitmap.isRecycled)
        } finally {
            blankBitmap.recycle()
        }
        assertTrue(blankBitmap.isRecycled)
    }
}
