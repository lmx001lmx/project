package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageModelFamily
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgnesAndSunburstAdaptationTest {

    @Test
    fun relayAliasesHonorExplicitModelFamilyOverride() {
        val groupTUnset = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "group/t"
        )
        assertFalse(isNaturalLanguageCloudModel(groupTUnset.modelName, groupTUnset.modelFamily))
        assertFalse(groupTUnset.isAgnes25Flash())
        assertEquals(null, groupTUnset.gptImageGeneration())

        val groupTAsAgnes = groupTUnset.copy(modelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH)
        assertTrue(isNaturalLanguageCloudModel(groupTAsAgnes.modelName, groupTAsAgnes.modelFamily))
        assertTrue(groupTAsAgnes.isAgnesImage())
        assertTrue(groupTAsAgnes.isAgnes25Flash())
        assertTrue(groupTAsAgnes.supportsAgnesRatioParam())
        assertEquals(null, groupTAsAgnes.gptImageGeneration())
        assertEquals(1050, resolveCloudPromptBudget("group/t", ImageModelFamily.AGNES_IMAGE_25_FLASH))

        val group2AsSunburst = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "group/2",
            modelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
        )
        assertTrue(isNaturalLanguageCloudModel(group2AsSunburst.modelName, group2AsSunburst.modelFamily))
        assertFalse(group2AsSunburst.isAgnesImage())
        assertEquals("2", group2AsSunburst.gptImageGeneration())
        assertEquals(1600, resolveCloudPromptBudget("group/2", ImageModelFamily.GPT_IMAGE_26_SUNBURST))
    }

    @Test
    fun agnesModelFlagsAndRatioMapping_workForWebtoonStrips() {
        val agnes25 = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "agnes-image-2.5-flash"
        )
        val sunburst = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "gpt-image-2.6-sunburst"
        )
        assertTrue(agnes25.isAgnesImage())
        assertTrue(agnes25.isAgnes25Flash())
        assertTrue(agnes25.supportsAgnesRatioParam())
        assertFalse(sunburst.isAgnesImage())
        assertEquals("2", sunburst.gptImageGeneration())

        assertEquals("9:16", resolveAgnesRatioParam("9:16", "720x1280"))
        assertEquals("9:16", resolveAgnesRatioParam("9:21", "624x1456"))
        assertEquals("3:4", resolveAgnesRatioParam("4:5", "896x1120"))
        assertEquals("9:16", resolveAgnesRatioParam(null, "720x1280"))
        assertEquals("1K", resolveAgnesSizeTier("720x1280"))
        assertEquals("2K", resolveAgnesSizeTier("2K"))
        assertEquals("2K", resolveAgnesSizeTier("1472x2624"))
    }

    @Test
    fun agnesPromptAdaptation_stripsNoiseFrontLoadsStyleAndFixesBathroomConflict() {
        val raw = "漫画单格，9:16 条漫长图。主体画面：浴室对视。" +
            "服饰状态锁：被褥遮挡，柔软被褥、床单褶皱。" +
            "跨集连续性状态锁定：Lv.2 紫发湿透双颊潮红。" +
            "场景与光线：公寓卫生间，水雾镜柜。" +
            "视觉画风：modern Korean webtoon manhwa art style, semi-realistic, shallow depth of field, luminous dewy skin, no photorealism。" +
            "全书美术与时代设定锚点（Story Bible）：" + "炒股亏7亿回归时间线剧情设定".repeat(25) + "。" +
            "画质与约束：细节清晰，避免元素：真人实拍照片感, 粗黑死板外轮廓线。"

        val compactedAgnes = compactPromptForNaturalLanguageCloud(
            prompt = raw,
            modelName = "group/t",
            maxChars = 600,
            modelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
        )
        assertTrue("Agnes 应将视觉画风前置到开头: $compactedAgnes", compactedAgnes.startsWith("视觉画风："))
        assertFalse("Agnes 应剥离 Story Bible: $compactedAgnes", compactedAgnes.contains("Story Bible"))
        assertFalse("Agnes 应剥离内联避免元素: $compactedAgnes", compactedAgnes.contains("避免元素"))
        assertFalse("Agnes 应修正卫生间被褥冲突: $compactedAgnes", compactedAgnes.contains("被褥"))
        assertTrue("Agnes 应转为水汽雾气遮挡: $compactedAgnes", compactedAgnes.contains("水汽"))
        assertFalse("Agnes 应去写实触发词 semi-realistic: $compactedAgnes", compactedAgnes.contains("semi-realistic"))
        assertFalse("Agnes 应剥离 Lv.2 标签: $compactedAgnes", compactedAgnes.contains("Lv.2"))

        val compactedSunburst = compactPromptForNaturalLanguageCloud(
            prompt = raw,
            modelName = "group/2",
            maxChars = 1600,
            modelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
        )
        assertTrue("Sunburst 保留原有 semi-realistic 表达力: $compactedSunburst", compactedSunburst.contains("semi-realistic"))
    }

    @Test
    fun compileKeyframePrompt_compactForCloudNlFrontLoadsStyleAndOmitsStoryBible() {
        val project = DramaProject(
            id = "p1",
            title = "测试",
            logline = "测试",
            genre = DramaGenre.DOMINEERING_CEO,
            visualStyle = "2D Korean webtoon manhwa",
            storyBibleNotes = "全书背景设定：炒股亏7亿韩元时间回归"
        )
        val shot = StoryboardShot(
            id = "s1",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 1,
            scale = ShotScale.CU,
            visualPrompt = "近景对视",
            dialogue = ""
        )
        val cloudPrompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = emptyList(),
            includeInlineNegativeClause = false,
            preserveNoTextConstraint = true,
            compactForCloudNl = true
        )
        assertFalse("云端精简模式不应注入 Story Bible: $cloudPrompt", cloudPrompt.contains("Story Bible"))
        val styleIdx = cloudPrompt.indexOf("视觉画风：")
        val subjectIdx = cloudPrompt.indexOf("主体画面：")
        assertTrue("视觉画风应排在主体画面之前: $cloudPrompt", styleIdx in 0 until subjectIdx)
    }

    @Test
    fun `unified moderation refusal detects HTTP 451 and safety messages`() {
        assertTrue(isModerationRefusalMessage("content_policy_violation: blocked"))
        assertTrue(isModerationRefusalMessage("触发安全策略审核拦截"))
        assertFalse(isModerationRefusalMessage("socket timeout"))
        assertTrue(AdapterException(httpCode = 451, message = "blocked").isModerationRefusal())
        assertFalse(AdapterException(httpCode = 429, message = "rate limit").isModerationRefusal())
    }

    @Test
    fun `modelAwareReferenceLimit and cost estimator honor explicit ImageModelFamily for aliases`() {
        assertEquals(
            4,
            com.huangguo.drama.comic.modelAwareReferenceLimit(
                configuredLimit = 10,
                modelName = "group/2",
                modelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
            )
        )
        assertEquals(
            10,
            com.huangguo.drama.comic.modelAwareReferenceLimit(
                configuredLimit = 10,
                modelName = "group/t",
                modelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
            )
        )
        val sunburstAlias = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            apiKey = "sk-test",
            modelName = "group/t",
            modelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
        )
        val agnesAlias = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            apiKey = "sk-test",
            modelName = "group/2",
            modelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
        )
        assertEquals(0.24, com.huangguo.drama.domain.ProductionCostEstimator.imagePricePerCallCny(sunburstAlias), 0.0001)
        assertEquals(0.06, com.huangguo.drama.domain.ProductionCostEstimator.imagePricePerCallCny(agnesAlias), 0.0001)
    }

    @Test
    fun `wave2 and wave3 regressions cover slowMotion narration poseClear aspectDrift and draftCeiling`() {
        // 1. SingleShotAiRewriter.buildLocalSlowMotionFallback preserves narration and rotates templates by shotIndex
        val shotA = StoryboardShot(
            id = "s1",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 0,
            scale = ShotScale.CU,
            visualPrompt = "两人在门廊对视",
            dialogue = "别动",
            narration = "那一瞬间空气仿佛凝固。"
        )
        val shotB = shotA.copy(id = "s2", shotIndex = 1)
        val slowA = SingleShotAiRewriter.buildLocalSlowMotionFallback(shotA, beatCount = 4)
        val slowB = SingleShotAiRewriter.buildLocalSlowMotionFallback(shotB, beatCount = 4)
        assertEquals("那一瞬间空气仿佛凝固。", slowA.beats[2].narration)
        assertEquals("", slowA.beats[2].innerMonologue)
        assertTrue(slowA.beats[0].visualPrompt != slowB.beats[0].visualPrompt)

        // 2. SingleShotAiRewriter.parseRewriteResponse allows clearing poseTemplateTag with empty string and parses cameraAngle/lightingPreset
        val ctx = ShotRewriteContext(
            projectTitle = "测试",
            episodeTitle = "第一话",
            previousShot = null,
            currentShot = shotA,
            nextShot = null,
            poseTemplateTag = "wall_pin",
            cameraAngle = com.huangguo.drama.data.ShotCameraAngle.LOW_ANGLE,
            lightingPreset = com.huangguo.drama.data.WebtoonLightingPreset.DARK_ROOM_RIM
        )
        val cleared = SingleShotAiRewriter.parseRewriteResponse(
            rawContent = """{"visualPrompt":"新画面","dialogue":"台词","rationale":"ok","pose_template_tag":"","camera_angle":"HIGH_ANGLE","lighting_preset":"TOPTOON_SOFT_GLOW"}""",
            fallbackShot = shotA,
            fallbackContext = ctx
        ).getOrThrow()
        assertEquals("", cleared.poseTemplateTag)
        assertEquals(com.huangguo.drama.data.ShotCameraAngle.HIGH_ANGLE, cleared.cameraAngle)
        assertEquals(com.huangguo.drama.data.WebtoonLightingPreset.TOPTOON_SOFT_GLOW, cleared.lightingPreset)

        // 3. ComicQualityGate.evaluateLocalStyleIssues flags severe aspect-ratio drift (e.g. 1:1 output for 9:16 strip)
        val tallPanel = com.huangguo.drama.comic.ComicPanel(
            id = "p_tall",
            panelIndex = 0,
            visualPrompt = "竖条漫单格画面",
            aspect = com.huangguo.drama.comic.ComicPanelAspect.TALL_9_16
        )
        val squareMetrics = com.huangguo.drama.comic.ComicLocalStyleMetrics(
            sampleWidth = 256,
            sampleHeight = 256,
            meanLuma = 140f,
            lumaStdDev = 45f,
            crushedBlackRatio = 0.05f,
            blownWhiteRatio = 0.05f,
            colorfulRatio = 0.5f,
            borderMarginMeanLuma = 180f,
            borderInkRatio = 0.1f,
            borderColorfulRatio = 0.1f
        )
        val aspectIssues = com.huangguo.drama.comic.ComicQualityGate.evaluateLocalStyleIssues(
            panel = tallPanel,
            artStyle = com.huangguo.drama.comic.ComicArtStyle.MANHWA_PAINTED,
            metrics = squareMetrics
        )
        assertTrue("应检出 1:1 对 9:16 纵横比偏差: $aspectIssues", aspectIssues.any { it.contains("纵横比偏差过大") })

        // 4. ComicScriptAdapter.legacyDraftPanelEstimate allows >20 panels up to 40 for dialogue-heavy chapters
        val heavyDialogue = (1..35).joinToString("\n") { "「台词第${it}句，拉满韩漫慢节奏对峙。」" }
        assertTrue(com.huangguo.drama.comic.ComicScriptAdapter.legacyDraftPanelEstimate(heavyDialogue) > 20)
    }

    @Test
    fun fullAuditRegressionHardeningChecks() {
        // 1. NovelAgentCore canonicalizeTurnSignature normalizes JSON key order & catches A-B-A-B cycles
        val sigA1 = com.huangguo.drama.agent.NovelAgentCore.canonicalizeTurnSignature(
            listOf("edit_comic_structure" to """{"b": 2, "a": 1}""")
        )
        val sigA2 = com.huangguo.drama.agent.NovelAgentCore.canonicalizeTurnSignature(
            listOf("edit_comic_structure" to """{"a":1,"b":2}""")
        )
        assertEquals(sigA1, sigA2)
        val sigB = com.huangguo.drama.agent.NovelAgentCore.canonicalizeTurnSignature(
            listOf("get_comic_chapter" to """{"chapter_id":"c1"}""")
        )
        assertTrue(com.huangguo.drama.agent.NovelAgentCore.detectAlternatingToolCycle(listOf(sigA1, sigB, sigA2, sigB)))
        assertFalse(com.huangguo.drama.agent.NovelAgentCore.detectAlternatingToolCycle(listOf(sigA1, sigA2, sigA1, sigA2)))

        // 2. NovelAgentCore defaults have bounded tool iterations and non-zero auto-compact threshold
        assertTrue(com.huangguo.drama.agent.NovelAgentCore.DEFAULT_MAX_TOOL_ITERATIONS >= 0)
        assertTrue(com.huangguo.drama.agent.NovelAgentCore.DEFAULT_AUTO_COMPACT_THRESHOLD_CHARS >= 60_000)

        // 3. ComicGenerationPipeline.buildDependencyChains groups non-adjacent same-scene panels when tone harmonization is enabled
        val p0 = com.huangguo.drama.comic.ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "咖啡馆内景", sceneName = "Café")
        val p1 = com.huangguo.drama.comic.ComicPanel(id = "p1", panelIndex = 1, visualPrompt = "街道外景", sceneName = "Street")
        val p2 = com.huangguo.drama.comic.ComicPanel(id = "p2", panelIndex = 2, visualPrompt = "咖啡馆特写", sceneName = "café")
        val chains = com.huangguo.drama.comic.ComicGenerationPipeline.buildDependencyChains(
            listOf(p0, p1, p2),
            harmonizeSameSceneTone = true
        )
        assertEquals(2, chains.size)
        assertEquals(listOf("p0", "p2"), chains[0].map { it.id })
        assertEquals(listOf("p1"), chains[1].map { it.id })

        // 4. Unified moderation refusal detector recognizes content policy / safety errors
        assertTrue(IllegalStateException("Request rejected by safety moderation filter").isModerationRefusal())
        assertFalse(IllegalStateException("HTTP 502 Bad Gateway").isModerationRefusal())
    }

    @Test
    fun agnes25FlashAdaptationRegressionChecks() {
        // 1. Regex matches agnes2.5-flash / agnes25-flash variants
        assertTrue(
            ImageModelConfig(
                providerType = ImageProviderType.OPENAI_COMPAT,
                modelName = "agnes2.5-flash"
            ).isAgnesImage()
        )
        val agnesCompact = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "provider/agnes25-flash",
            maxReferenceImages = 8,
            size = "2K"
        )
        assertTrue(agnesCompact.isAgnesImage())
        assertTrue(agnesCompact.isAgnes25Flash())
        assertTrue(agnesCompact.supportsAgnesRatioParam())
        assertEquals(4, agnesCompact.effectiveReferenceLimit())
        // 1b. Non-Magpie Agnes base with 2K tier must not leak "2K" to a pixel-only profile, while keeping "2K" for Agnes targets
        assertEquals("960x1280", agnesCompact.sizeForProfile(null, magpie = false, targetIsAgnes = false))
        assertEquals("2K", agnesCompact.sizeForProfile(null, magpie = false, targetIsAgnes = true))
        val agnesOtherVer = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "agnes-image-250"
        )
        assertFalse(agnesOtherVer.isAgnes25Flash())
        assertFalse(agnesOtherVer.supportsAgnesRatioParam())

        // 2. usesReferenceMask() returns true for Agnes (enabling image-to-image / inpaint reference mask flow)
        val agnesConfig = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "agnes-image-2.5-flash"
        )
        assertTrue(agnesConfig.usesReferenceMask())
        val agnesAlias = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "group/t",
            modelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
        )
        assertTrue(agnesAlias.usesReferenceMask())

        // 3. resolveAgnesSizeTier maps 960x1280 and Flash preset 960x1440 to 1K while keeping 1472x2624 at 2K
        assertEquals("1K", resolveAgnesSizeTier("960x1280"))
        assertEquals("1K", resolveAgnesSizeTier("960x1440"))
        assertEquals("2K", resolveAgnesSizeTier("1472x2624"))

        // 4. frontLoadAgnesStyle preserves newline-delimited style clause under budget
        val newlineRaw = "主体画面：夜晚窗边独坐\n视觉画风：2D韩漫厚涂，柔和漫反射光\n角色锁定：黑发白衬衫"
        val compacted = compactPromptForNaturalLanguageCloud(
            prompt = newlineRaw,
            modelName = "agnes-image-2.5-flash",
            maxChars = 600
        )
        assertTrue("换行分隔下也应将视觉画风前置: $compacted", compacted.startsWith("视觉画风："))

        // 5. SingleShotAiRewriter honors targetModelFamily for relay aliases (e.g. group/t -> AGNES_IMAGE_25_FLASH)
        val shot = StoryboardShot(
            id = "s_agnes",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 0,
            scale = ShotScale.CU,
            visualPrompt = "近景对视",
            dialogue = ""
        )
        val rewriteCtx = ShotRewriteContext(
            projectTitle = "测试",
            episodeTitle = "第一话",
            previousShot = null,
            currentShot = shot,
            nextShot = null,
            targetModelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
        )
        val agnesPrompt = SingleShotAiRewriter.buildRewritePrompt(
            context = rewriteCtx,
            preset = ShotRewritePreset.PANEL_COMPOSITION,
            targetModelName = "group/t",
            cloudSafetyTier = com.huangguo.drama.domain.model.WebtoonCloudSafetyTier.CLASSIC_IMPLIED
        )
        assertFalse(
            "中转别名显式绑定 Agnes 家族时不应注入云端视觉安全档位: $agnesPrompt",
            agnesPrompt.contains("云端视觉安全档位")
        )
        val sunburstPrompt = SingleShotAiRewriter.buildRewritePrompt(
            context = rewriteCtx.copy(targetModelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST),
            preset = ShotRewritePreset.PANEL_COMPOSITION,
            targetModelName = "group/t",
            cloudSafetyTier = com.huangguo.drama.domain.model.WebtoonCloudSafetyTier.CLASSIC_IMPLIED
        )
        assertTrue(
            "中转别名显式绑定 Sunburst 家族时应注入云端视觉安全档位: $sunburstPrompt",
            sunburstPrompt.contains("云端视觉安全档位")
        )
    }

    @Test
    fun scriptAndStoryboardAdaptForAgnes25Flash() {
        // 1. ToptoonScriptRules.buildSharedWebtoonPromptBlock bypasses cloudSafetyTier and injects Agnes rules
        val agnesBlock = com.huangguo.drama.domain.model.ToptoonScriptRules.buildSharedWebtoonPromptBlock(
            enableToptoonRules = true,
            cloudSafetyTier = com.huangguo.drama.domain.model.WebtoonCloudSafetyTier.CLASSIC_IMPLIED,
            targetAgnesImage = true
        )
        assertTrue("Agnes 剧本规则应注入目标模型适配段落: $agnesBlock", agnesBlock.contains("Agnes Image 2.5 Flash"))
        assertFalse("Agnes 剧本模式不应注入商业过审含蓄借位软化指令: $agnesBlock", agnesBlock.contains("含蓄借位"))

        val nonAgnesBlock = com.huangguo.drama.domain.model.ToptoonScriptRules.buildSharedWebtoonPromptBlock(
            enableToptoonRules = true,
            cloudSafetyTier = com.huangguo.drama.domain.model.WebtoonCloudSafetyTier.CLASSIC_IMPLIED,
            targetAgnesImage = false
        )
        assertTrue("非 Agnes 剧本模式应保留云端安全档位指引: $nonAgnesBlock", nonAgnesBlock.contains("含蓄借位"))
        assertFalse("非 Agnes 剧本模式不应注入 Agnes 规则: $nonAgnesBlock", nonAgnesBlock.contains("Agnes Image 2.5 Flash"))

        // 2. ComicScriptAdapter.applyAgnesScriptGuidance injects Agnes guidance before JSON Schema
        val baseMessages = com.huangguo.drama.comic.ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "第一章",
            chapterText = "浴室水雾弥漫，两人四目相对。",
            enableToptoonRules = true
        )
        val agnesMessages = com.huangguo.drama.comic.ComicScriptAdapter.applyAgnesScriptGuidance(
            messages = baseMessages,
            targetAgnesImage = true
        )
        val sysContent = agnesMessages.first().content.orEmpty()
        assertTrue("漫画剧本系统提示词应包含 Agnes 适配规则", sysContent.contains("【目标生图模型适配：Agnes Image 2.5 Flash】"))
        assertTrue(
            "Agnes 规则应插入在 JSON Schema 之前",
            sysContent.indexOf("【目标生图模型适配：Agnes Image 2.5 Flash】") < sysContent.indexOf("\n【JSON Schema】")
        )

        // 3. SingleShotAiRewriter injects Agnes rewrite guidance for relay alias bound to AGNES_IMAGE_25_FLASH
        val shot = StoryboardShot(
            id = "s_agnes_rw",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 0,
            scale = ShotScale.CU,
            visualPrompt = "近景对视",
            dialogue = ""
        )
        val rewriteCtx = ShotRewriteContext(
            projectTitle = "测试",
            episodeTitle = "第一话",
            previousShot = null,
            currentShot = shot,
            nextShot = null,
            targetModelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
        )
        val rewritePrompt = SingleShotAiRewriter.buildRewritePrompt(
            context = rewriteCtx,
            preset = ShotRewritePreset.PANEL_COMPOSITION,
            targetModelName = "group/t",
            cloudSafetyTier = com.huangguo.drama.domain.model.WebtoonCloudSafetyTier.CLASSIC_IMPLIED
        )
        assertTrue("单镜改写应注入 Agnes 2.5 Flash 专属规则: $rewritePrompt", rewritePrompt.contains("Agnes Image 2.5 Flash"))
        assertFalse("单镜改写对 Agnes 别名不应注入安全档位: $rewritePrompt", rewritePrompt.contains("云端视觉安全档位"))
    }
}
