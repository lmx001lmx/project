package com.huangguo.drama.data

import com.huangguo.drama.agent.VisionInspectionResult
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicCharacterBibleEntry
import com.huangguo.drama.comic.ComicCharacterOutfit
import com.huangguo.drama.comic.ComicDefectCategory
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicLightingKey
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicRepair
import com.huangguo.drama.comic.ComicRepairAction
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicToneHarmonizer
import com.huangguo.drama.comic.hasAnySmartPreviousPanelDependency
import com.huangguo.drama.comic.shouldCarryPreviousPanelReference
import com.huangguo.drama.data.remote.compactPromptForNaturalLanguageCloud
import com.huangguo.drama.data.remote.isNaturalLanguageCloudModel
import com.huangguo.drama.data.remote.sanitizeNegativeForNaturalLanguageCloud
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import com.huangguo.drama.domain.model.ToptoonScriptRules
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class WebtoonCloudAndPipelineUpgradesTest {

    private fun minimalPngFile(): File {
        val bytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
        )
        return File.createTempFile("cloud_upgrade_", ".png").apply { writeBytes(bytes) }
    }

    @Test
    fun nlCloudNegativeSanitizer_stripsClothingAndBodyTokensWhileKeepingArtifacts() {
        assertTrue(isNaturalLanguageCloudModel("gpt-image-2.6-sunburst"))
        assertTrue(isNaturalLanguageCloudModel("agnes-image-2.5-flash"))
        assertFalse(isNaturalLanguageCloudModel("seedream-4.0"))

        val dirty = "畸变手指, 穿回衣服, 衬衫, 完整西装, 裸露, 胸部, 串脸, 水印, watermark, logo, text, speech bubbles, extra blur"
        val cleaned = sanitizeNegativeForNaturalLanguageCloud("gpt-image-2.6-sunburst", dirty)
        assertFalse(cleaned.contains("西装"))
        assertFalse(cleaned.contains("衬衫"))
        assertFalse(cleaned.contains("裸露"))
        assertFalse(cleaned.contains("畸变"))
        assertTrue(cleaned.contains("watermark"))
        assertTrue(cleaned.split(",").size <= 4)

        // Legacy/non-NL model keeps original string intact
        assertEquals("heavy screen tone", sanitizeNegativeForNaturalLanguageCloud("seedream-4.0", "heavy screen tone"))
        // Single artifact token preserved for gpt-image edits contract
        assertEquals("watermark", sanitizeNegativeForNaturalLanguageCloud("gpt-image-2.6-sunburst", "watermark"))
    }

    @Test
    fun nlCloudPromptCompactor_trimsLongStoryBibleAndAppliesSafetyTier() {
        val longBible = "全书美术与时代设定锚点：" + "现代都市韩漫".repeat(120)
        val raw = "两人近距壁咚对峙，全裸紧抱。$longBible。no text, no speech bubbles, no watermark"
        val compacted = compactPromptForNaturalLanguageCloud(
            prompt = raw,
            modelName = "gpt-image-2.6-sunburst",
            maxChars = 420,
            safetyTier = WebtoonCloudSafetyTier.CLASSIC_IMPLIED
        )
        assertTrue(compacted.length < raw.length)
        assertFalse(compacted.contains("全裸"))
        assertTrue(compacted.contains("no text"))

        // Option B: Agnes intentionally bypasses cloudSafetyTier softening while still trimming Story Bible
        val agnesCompacted = compactPromptForNaturalLanguageCloud(
            prompt = raw,
            modelName = "agnes-image-2.5-flash",
            maxChars = 420,
            safetyTier = WebtoonCloudSafetyTier.CLASSIC_IMPLIED
        )
        assertTrue(agnesCompacted.length < raw.length)
        assertTrue(agnesCompacted.contains("全裸"))
        assertTrue(agnesCompacted.contains("no text"))
    }

    @Test
    fun directorSnapshot_compilesToCloudPromptAndSuppressesCompositeWhenManaged() {
        val dir = ComicDirectorSnapshot(
            shotAngle = "LOW_ANGLE",
            twoShotStaging = "WALL_PIN",
            spatialAnchor = "DOMINANT_LEFT_RECEPTIVE_RIGHT",
            wardrobeState = "OUTERWEAR_REMOVED",
            characterWardrobeStates = mapOf("沈砚" to "NEAT", "林晚" to "INNERWEAR_HALF_OFF"),
            microExpression = "BITING_LIP_TENSE",
            lightingPreset = "DARK_ROOM_RIM"
        )
        val panel = ComicPanel(
            id = "p1",
            panelIndex = 0,
            visualPrompt = "走廊壁咚",
            characterNames = listOf("沈砚", "林晚"),
            compositeLayout = WebtoonCompositeLayout.INSET_BOTTOM_RIGHT,
            insetFocusPrompt = "紧攥手指",
            director = dir
        )

        val compiledWithComposite = ComicArtStyle.MANHWA_PAINTED.compilePanelPrompt(panel, suppressCompositeDirective = false)
        val compiledNoComposite = ComicArtStyle.MANHWA_PAINTED.compilePanelPrompt(panel, suppressCompositeDirective = true)

        assertTrue(compiledWithComposite.contains("wall-pin"))
        assertTrue(compiledWithComposite.contains("dark", ignoreCase = true) || compiledWithComposite.contains("amber rim"))
        assertTrue(compiledWithComposite.contains("画中画"))
        assertFalse("独立副格模式下主图不应要求模型自带画中画边框", compiledNoComposite.contains("画中画"))

        // Asymmetric wardrobe must NOT emit global anti-reclothing negative
        assertEquals("", dir.toAntiReclothingNegative(listOf("沈砚", "林晚")))
        assertTrue(dir.suppressesBaseWardrobeFor("林晚"))
        assertFalse(dir.suppressesBaseWardrobeFor("沈砚"))

        val bibleChar = ComicCharacterBibleEntry(
            characterName = "林晚",
            hairSpec = "黑长直",
            outfits = listOf(ComicCharacterOutfit(id = "o1", name = "黑色西装", wardrobePrompt = "黑色修身西装"))
        )
        assertTrue(bibleChar.buildConsistencyAnchor(includeWardrobe = true).contains("黑色修身西装"))
        assertFalse(bibleChar.buildConsistencyAnchor(includeWardrobe = false).contains("黑色修身西装"))
        assertTrue(bibleChar.buildConsistencyAnchor(includeWardrobe = false).contains("黑长直"))
    }

    @Test
    fun smartPreviousPanelTrigger_breaksOnDetailInsertReverseAngleAndLightingFlip() {
        val prev = ComicPanel(
            id = "p0", panelIndex = 0, visualPrompt = "站在客厅中央", sceneName = "客厅",
            cameraAngle = "全景", lightingKey = ComicLightingKey.HIGH_KEY
        )
        val sameBeat = ComicPanel(
            id = "p1", panelIndex = 1, visualPrompt = "缓步走近", sceneName = "客厅",
            cameraAngle = "中景", lightingKey = ComicLightingKey.HIGH_KEY
        )
        val detailInsert = ComicPanel(
            id = "p2", panelIndex = 2, visualPrompt = "指尖收紧", sceneName = "客厅",
            cameraAngle = "手部特写", lightingKey = ComicLightingKey.HIGH_KEY
        )
        val reverseShot = ComicPanel(
            id = "p3", panelIndex = 3, visualPrompt = "看向门外", sceneName = "客厅",
            cameraAngle = "反打过肩", lightingKey = ComicLightingKey.HIGH_KEY
        )
        val darkFlip = ComicPanel(
            id = "p4", panelIndex = 4, visualPrompt = "灯骤然熄灭", sceneName = "客厅",
            cameraAngle = "中景", lightingKey = ComicLightingKey.LOW_KEY_SILHOUETTE
        )

        assertTrue(shouldCarryPreviousPanelReference(prev, sameBeat))
        assertFalse(shouldCarryPreviousPanelReference(prev, detailInsert))
        assertFalse(shouldCarryPreviousPanelReference(prev, reverseShot))
        assertFalse(shouldCarryPreviousPanelReference(prev, darkFlip))

        val parallelChapter = ComicChapter(
            id = "ch_p", projectId = "proj", chapterNumber = 1, title = "t",
            panels = listOf(prev, detailInsert)
        )
        assertFalse(hasAnySmartPreviousPanelDependency(parallelChapter))
    }

    @Test
    fun commercialLongChapterChunks_andSharedSafetyPromptBlockWork() {
        val text = (1..20).joinToString("\n\n") { "第${it}段雨夜对峙，她攥紧衣领，他低声逼近，呼吸交错在窗边。" }
        val plan = ComicScriptAdapter.planCommercialLongChapterChunks(text, requestedTotalPanels = 64)
        assertTrue(plan.size >= 3)
        assertEquals(64, plan.sumOf { it.second })
        assertTrue(plan.all { it.second <= ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS })

        val msgs = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "第3话",
            chapterText = text,
            format = ComicFormat.WEBTOON_STRIP,
            targetPanelCount = 60,
            cloudSafetyTier = WebtoonCloudSafetyTier.SILHOUETTE_MIST,
            episodeNumber = 3
        )
        val sys = msgs.first().content.orEmpty()
        assertTrue(sys.contains("剪影水雾"))
        assertTrue(sys.contains("跨话亲密度曲线"))
        assertTrue(sys.contains("长话精简输出稳定性"))
        assertTrue(sys.contains("付费卡点"))
    }

    @Test
    fun toneHarmonizer_nudgesWarmthTowardSceneReferenceWithoutCrushing() {
        val refPixels = IntArray(16) { 0xFFD8B098.toInt() }
        val tgtPixels = IntArray(16) { 0xFF98B0D0.toInt() }
        val refStats = ComicToneHarmonizer.computeStats(refPixels)!!
        val beforeR = (tgtPixels[0] ushr 16) and 0xFF
        val beforeB = tgtPixels[0] and 0xFF
        val changed = ComicToneHarmonizer.harmonizePixelsInPlace(tgtPixels, refStats, strength = 0.5f)
        val afterR = (tgtPixels[0] ushr 16) and 0xFF
        val afterB = tgtPixels[0] and 0xFF
        assertTrue(changed)
        assertTrue("红色暖调应向参考图靠拢: before=$beforeR after=$afterR", afterR > beforeR)
        assertTrue("蓝色冷调应向参考图收敛: before=$beforeB after=$afterB", afterB < beforeB)
    }

    @Test
    fun qualityGate_classifiesToptoonDefectsAndRoutesRepairAction() = kotlinx.coroutines.runBlocking {
        val img = minimalPngFile()
        try {
            val panel = ComicPanel(
                id = "p_undress",
                panelIndex = 0,
                visualPrompt = "暗室床上",
                imagePath = img.absolutePath,
                status = ComicPanelStatus.READY,
                usedRemote = true,
                director = ComicDirectorSnapshot(wardrobeState = "INNERWEAR_HALF_OFF")
            )
            val gate = ComicQualityGate(
                llmBackend = object : com.huangguo.drama.agent.AgentLlmBackend {
                    override suspend fun completeWithTools(
                        profile: com.huangguo.drama.agent.AgentModelProfile,
                        apiKey: String,
                        messages: List<com.huangguo.drama.agent.AgentLlmMessage>,
                        tools: List<com.huangguo.drama.agent.AgentToolSpec>
                    ) = error("unused")

                    override suspend fun inspectImageWithVision(
                        profile: com.huangguo.drama.agent.AgentModelProfile,
                        apiKey: String,
                        imageFile: File,
                        expectedDescription: String
                    ): VisionInspectionResult {
                        assertTrue(expectedDescription.contains("穿回衣服"))
                        return VisionInspectionResult(
                            passed = false,
                            score = 42,
                            summary = "模型自主和谐穿回完整西装，且双人手臂穿模、右上角出现乱码文字",
                            issues = listOf("穿回衣服", "双人手臂穿模多指", "底图出现乱码文字")
                        )
                    }
                }
            )
            val profile = com.huangguo.drama.agent.AgentModelProfile(
                id = "v1",
                name = "vision",
                providerKind = com.huangguo.drama.agent.AgentProviderKind.OPENAI_COMPATIBLE,
                baseUrl = "https://example.invalid/v1",
                modelName = "gpt-vision",
                apiKeyAlias = "test-alias"
            )
            val report = gate.inspectPanel(panel, ComicArtStyle.MANHWA_PAINTED, profile, apiKey = "k")
            assertTrue(ComicDefectCategory.RECLOTHED_REGRESSION in report.defectCategories)
            assertTrue(ComicDefectCategory.LIMB_CLIPPING_OR_EXTRA_DIGITS in report.defectCategories)
            assertTrue(ComicDefectCategory.BAKED_TEXT_ARTIFACT in report.defectCategories)
            assertEquals(ComicRepairAction.REDRAW_HEAD_ONLY_REF, report.recommendedRepairAction)
            assertFalse("穿回衣服必须走头部参考整图重绘而非局部遮罩修补", ComicRepair.isLocalizedDefect(report))
        } finally {
            img.delete()
        }
    }
}
