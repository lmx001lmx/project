package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBubblePlacement
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicImageBinding
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicReferenceKind
import com.huangguo.drama.comic.referencesFor
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.work.BatchGenerationWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class WebtoonRefFaceAndModerationFixesTest {

    private fun minimalPngFile(): File {
        val bytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
        )
        return File.createTempFile("ref_face_", ".png").apply { writeBytes(bytes) }
    }

    @Test
    fun characterBinding_omitsKeepClothingWhenPreserveWardrobeIsFalse() {
        val clothed = ComicImageBinding.character("/a.png", "林晚", preserveWardrobe = true)
        val undressed = ComicImageBinding.character("/a.png", "林晚", preserveWardrobe = false)
        assertTrue(clothed.purpose.contains("和服装"))
        assertTrue(undressed.purpose.contains("忽略参考图原有服装"))
        assertFalse(undressed.purpose.contains("保持五官、发型、体型和服装"))
    }

    @Test
    fun previousPanel_staysConnectedAcrossSameStageUndressAndBreaksOnEscalation() {
        val img = minimalPngFile()
        try {
            val neat = ComicPanel(
                id = "p0", panelIndex = 0, visualPrompt = "对话", sceneName = "卧室",
                imagePath = img.absolutePath, status = ComicPanelStatus.READY, usedRemote = true,
                director = ComicDirectorSnapshot(wardrobeState = "NEAT")
            )
            val halfOffPrev = ComicPanel(
                id = "p1", panelIndex = 0, visualPrompt = "低语贴近", sceneName = "卧室",
                imagePath = img.absolutePath, status = ComicPanelStatus.READY, usedRemote = true,
                director = ComicDirectorSnapshot(wardrobeState = "INNERWEAR_HALF_OFF")
            )
            val halfOffNext = ComicPanel(
                id = "p2", panelIndex = 1, visualPrompt = "眼眶微湿", sceneName = "卧室",
                director = ComicDirectorSnapshot(wardrobeState = "INNERWEAR_HALF_OFF")
            )
            val drapedNext = ComicPanel(
                id = "p3", panelIndex = 1, visualPrompt = "被单轻掩", sceneName = "卧室",
                director = ComicDirectorSnapshot(wardrobeState = "FULLY_UNDRESSED_DRAPED")
            )
            val bible = ComicBibleState(projectId = "p", usePreviousPanel = true)

            val enterUndressCh = ComicChapter(id = "c1", projectId = "p", chapterNumber = 1, title = "t", panels = listOf(neat, halfOffNext))
            assertTrue("穿衣切半褪必须断开上一格", bible.referencesFor(enterUndressCh, halfOffNext).bindings.none { it.kind == ComicReferenceKind.PREVIOUS })

            val sameStageCh = ComicChapter(id = "c2", projectId = "p", chapterNumber = 1, title = "t", panels = listOf(halfOffPrev, halfOffNext))
            assertTrue("同阶段半褪连续格应保留上一格以锁住光影/床单", bible.referencesFor(sameStageCh, halfOffNext).bindings.any { it.kind == ComicReferenceKind.PREVIOUS })

            val escalateCh = ComicChapter(id = "c3", projectId = "p", chapterNumber = 1, title = "t", panels = listOf(halfOffPrev, drapedNext))
            assertTrue("半褪升至全褪应断开上一格", bible.referencesFor(escalateCh, drapedNext).bindings.none { it.kind == ComicReferenceKind.PREVIOUS })
        } finally {
            img.delete()
        }
    }

    @Test
    fun defaultReferenceBudget_isSixAndExplicitOpenAiRaisesAreHonored() {
        assertEquals(6, ComicBibleState.DEFAULT_MAX_REFERENCE_IMAGES)
        val cloudRaised = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = "https://example.invalid/v1",
            modelName = "gpt-image-2.6-sunburst",
            apiKey = "k",
            useEditsDirectUpload = false,
            magpieMode = false,
            maxReferenceImages = 6
        )
        assertEquals(6, cloudRaised.effectiveReferenceLimit())
    }

    @Test
    fun skinToneMap_detectsCoolDarkRoomRimSkin_andUpperClusterAvoidsChestMerge() {
        // Cool dim rim-lit skin pixel (DARK_ROOM_RIM moonlight tint)
        val coolSkin = IntArray(24 * 24) { 0xFF7B6E74.toInt() }
        val coolMap = ComicBubblePlacement.skinToneMap(coolSkin, 24, 24)
        assertTrue("暗室冷光偏暗肤色应被检出", coolMap.average() > 0.5)

        // Head + connected exposed torso running down into chest: box should focus on upper head core, not drag down to chest.
        val map = FloatArray(24 * 24)
        for (y in 2..13) for (x in 9..14) map[y * 24 + x] = 0.9f
        // Disconnected wider torso blob lower down
        for (y in 9..14) for (x in 2..21) map[y * 24 + x] = 0.9f
        val box = ComicBubblePlacement.detectUpperSkinClusterBox(map)!!
        assertTrue("头部框应停留在上半幅核心区域而非下移到胸口: $box", box.bottom <= 0.45f)
    }

    @Test
    fun batchWorker_classifiesModerationErrorsAndRewritesSafely() {
        val (catPolicy, retryPolicy) = BatchGenerationWorker.classifyWorkerError(
            AdapterException(400, "Your request was rejected by our safety system: content_policy_violation")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_MODERATION, catPolicy)
        assertFalse(retryPolicy)

        val (cat451, retry451) = BatchGenerationWorker.classifyWorkerError(
            AdapterException(451, "Unavailable for legal/policy reasons")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_MODERATION, cat451)
        assertFalse(retry451)

        val (catZh, retryZh) = BatchGenerationWorker.classifyWorkerError(
            IllegalStateException("云端审核拒绝：触发敏感词风控")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_MODERATION, catZh)
        assertFalse(retryZh)

        val (catModRuntime, retryModRuntime) = BatchGenerationWorker.classifyWorkerError(
            RuntimeException("云端审核拒绝：触发敏感词风控")
        )
        assertEquals(BatchGenerationWorker.ERROR_CATEGORY_MODERATION, catModRuntime)
        assertFalse(retryModRuntime)

        val rewritten = BatchGenerationWorker.rewritePromptForModerationRetry("卧室床边全裸紧抱", WebtoonCloudSafetyTier.SILHOUETTE_MIST)
        assertFalse(rewritten.contains("全裸"))
        assertTrue(rewritten.contains("silhouette framing"))
    }
}
