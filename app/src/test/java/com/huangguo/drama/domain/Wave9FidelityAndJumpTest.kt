package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.workbench.inferAudioExtensionFromMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave9FidelityAndJumpTest {

    @Test
    fun novelFidelityCheckerPopulatesMissingDialoguesAndMissingCharacterIds() {
        val episode = Episode(
            id = "ep_wave9_1",
            projectId = "proj_wave9",
            episodeNumber = 1,
            title = "暗夜交锋",
            synopsis = "林深与苏晚在天台面对顾沉。",
            sourceNovelText = """
                寒风呼啸，林深护着苏晚退到天台边缘，冷冷盯着阴影里的顾沉。
                “把证据交出来，今晚谁也别想离开！”顾沉沉声说道。
                苏晚咬紧牙关：「你休想掩盖当年的真相！」
                林深淡淡一笑："账本早就送到警局了。"
            """.trimIndent()
        )

        val characters = listOf(
            CharacterAsset(
                id = "char_linshen",
                projectId = "proj_wave9",
                name = "林深",
                roleTag = "男主",
                appearancePrompt = "黑发青年",
                wardrobePrompt = "黑色风衣"
            ),
            CharacterAsset(
                id = "char_suwan",
                projectId = "proj_wave9",
                name = "苏晚",
                roleTag = "女主",
                appearancePrompt = "长发女子",
                wardrobePrompt = "米色大衣"
            ),
            CharacterAsset(
                id = "char_guchen",
                projectId = "proj_wave9",
                name = "顾沉",
                roleTag = "反派",
                appearancePrompt = "西装男子",
                wardrobePrompt = "深灰西装"
            ),
            CharacterAsset(
                id = "char_absent",
                projectId = "proj_wave9",
                name = "陈警官",
                roleTag = "配角",
                appearancePrompt = "中年警官",
                wardrobePrompt = "制服"
            )
        )

        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = "ep_wave9_1",
                projectId = "proj_wave9",
                shotIndex = 1,
                characterIds = listOf("char_linshen"),
                visualPrompt = "天台全景，寒风呼啸",
                dialogue = "把证据交出来，今晚谁也别想离开！",
                narration = "林深站在天台边缘。",
                durationSeconds = 6
            )
        )

        val report = NovelFidelityChecker.analyze(
            episode = episode,
            shots = shots,
            projectCharacters = characters
        )

        assertEquals(
            listOf("你休想掩盖当年的真相！", "账本早就送到警局了。"),
            report.missingDialogues
        )
        assertFalse(report.missingDialogues.any { it.contains("把证据交出来") })
        assertEquals(listOf("char_suwan", "char_guchen"), report.missingCharacterIds)
        assertEquals(listOf("苏晚", "顾沉"), report.missingCharacterNames)
        assertFalse("char_absent" in report.missingCharacterIds)
        assertFalse("char_linshen" in report.missingCharacterIds)
    }

    @Test
    fun novelFidelityCheckerReturnsEmptyMissingListsWhenFullyCovered() {
        val episode = Episode(
            id = "ep_wave9_2",
            projectId = "proj_wave9",
            episodeNumber = 2,
            title = "尘埃落定",
            synopsis = "林深与苏晚走出警局。",
            sourceNovelText = """
                朝阳升起，林深看向苏晚：“一切都结束了。”
                苏晚点头：「我们重新开始吧。」
            """.trimIndent()
        )

        val characters = listOf(
            CharacterAsset(
                id = "char_linshen",
                projectId = "proj_wave9",
                name = "林深",
                roleTag = "男主",
                appearancePrompt = "黑发青年",
                wardrobePrompt = "黑色风衣"
            ),
            CharacterAsset(
                id = "char_suwan",
                projectId = "proj_wave9",
                name = "苏晚",
                roleTag = "女主",
                appearancePrompt = "长发女子",
                wardrobePrompt = "米色大衣"
            )
        )

        val shots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = "ep_wave9_2",
                projectId = "proj_wave9",
                shotIndex = 1,
                characterIds = listOf("char_linshen", "char_suwan"),
                visualPrompt = "警局门前晨光",
                dialogue = "一切都结束了。我们重新开始吧。",
                narration = "朝阳升起。",
                durationSeconds = 8
            )
        )

        val report = NovelFidelityChecker.analyze(episode, shots, characters)

        assertEquals(100, report.dialogueCoveragePercent)
        assertTrue(report.missingDialogues.isEmpty())
        assertTrue(report.missingCharacterIds.isEmpty())
        assertTrue(report.missingCharacterNames.isEmpty())
    }

    @Test
    fun novelFidelityCheckerMarksAllDialoguesAndAppearingCharactersMissingWhenNoShots() {
        val episode = Episode(
            id = "ep_wave9_3",
            projectId = "proj_wave9",
            episodeNumber = 3,
            title = "空章测试",
            synopsis = "",
            sourceNovelText = "林深说道：“还没开始拍。”"
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_linshen",
                projectId = "proj_wave9",
                name = "林深",
                roleTag = "男主",
                appearancePrompt = "黑发青年",
                wardrobePrompt = "黑色风衣"
            )
        )

        val report = NovelFidelityChecker.analyze(episode, emptyList(), characters)

        assertEquals(0, report.dialogueCoveragePercent)
        assertEquals(listOf("还没开始拍。"), report.missingDialogues)
        assertEquals(listOf("char_linshen"), report.missingCharacterIds)
    }

    @Test
    fun inferAudioExtensionFromMimeTypeMapsCommonAudioFormats() {
        assertEquals(".mp3", inferAudioExtensionFromMimeType("audio/mpeg"))
        assertEquals(".mp3", inferAudioExtensionFromMimeType("AUDIO/MP3"))
        assertEquals(".m4a", inferAudioExtensionFromMimeType("audio/mp4"))
        assertEquals(".m4a", inferAudioExtensionFromMimeType("audio/x-m4a"))
        assertEquals(".m4a", inferAudioExtensionFromMimeType("audio/aac"))
        assertEquals(".ogg", inferAudioExtensionFromMimeType("audio/ogg"))
        assertEquals(".ogg", inferAudioExtensionFromMimeType("audio/opus"))
        assertEquals(".wav", inferAudioExtensionFromMimeType("audio/wav"))
        assertEquals(".wav", inferAudioExtensionFromMimeType("audio/x-wav"))
        assertEquals(".wav", inferAudioExtensionFromMimeType(null))
        assertEquals(".wav", inferAudioExtensionFromMimeType(""))
        assertEquals(".wav", inferAudioExtensionFromMimeType("application/octet-stream"))
    }

    @Test
    fun `wave15 NovelFidelityChecker scores quote-less narration chapters and long storyboards accurately`() {
        val narrationOnlyNovel = """
            深秋的细雨敲打着青砖屋檐，整条长街在暮色中显得格外冷清。
            陈安推开吱呀作响的木门，将湿透的油纸伞靠在门廊的石柱旁。
            厅堂尽头的长案上点着一盏孤灯，几页泛黄的手稿在微风里轻轻翻动。
            他走上前去拾起最上面的一页，指尖触到纸角残留的干涸墨迹。
        """.trimIndent()

        val narrEp = Episode(
            id = "ep_narr",
            projectId = "proj_narr",
            episodeNumber = 1,
            title = "深秋细雨",
            synopsis = "纯旁白章节",
            sourceNovelText = narrationOnlyNovel
        )
        val emptyShots = listOf(
            StoryboardShot(
                id = "shot_1",
                episodeId = "ep_narr",
                projectId = "proj_narr",
                shotIndex = 1,
                visualPrompt = "完全无关的太空飞船画面",
                dialogue = "",
                narration = "无关的测试旁白内容。"
            )
        )
        val reportUncovered = NovelFidelityChecker.analyze(
            episode = narrEp,
            shots = emptyShots,
            projectCharacters = emptyList()
        )
        assertTrue(
            "Quote-less chapter with uncovered narration must not return 100%, actual=${reportUncovered.dialogueCoveragePercent}",
            reportUncovered.dialogueCoveragePercent < 100
        )
        assertTrue(reportUncovered.missingNarrationSentences.isNotEmpty())
        assertEquals(reportUncovered.narrationCoveragePercent, reportUncovered.dialogueCoveragePercent)

        val longFiller = "环境细节与光影描写铺垫。".repeat(40) // > 480 chars
        val coveredShots = listOf(
            StoryboardShot(
                id = "shot_2",
                episodeId = "ep_narr",
                projectId = "proj_narr",
                shotIndex = 1,
                visualPrompt = longFiller,
                dialogue = "",
                narration = narrationOnlyNovel
            )
        )
        val reportCovered = NovelFidelityChecker.analyze(
            episode = narrEp,
            shots = coveredShots,
            projectCharacters = emptyList()
        )
        assertEquals(100, reportCovered.narrationCoveragePercent)
        assertEquals(100, reportCovered.overallFidelityPercent)
    }
}
