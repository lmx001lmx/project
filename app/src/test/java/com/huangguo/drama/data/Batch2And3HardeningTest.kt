package com.huangguo.drama.data

import com.huangguo.drama.agent.AgentTokenUsage
import com.huangguo.drama.agent.NovelAgentCore
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.data.remote.ComfyUiPromptRequest
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.domain.RemoteErrorCategory
import com.huangguo.drama.domain.RemoteErrorClassifier
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiIpAdapterConfig
import com.huangguo.drama.domain.model.ComfyUiRegionalConfig
import com.huangguo.drama.domain.model.ComfyUiRegionalMode
import com.huangguo.drama.domain.model.DetailInsertFocus
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ShotCameraAngle
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch2And3HardeningTest {

    @Test
    fun remoteErrorClassifier_ignoresNonHttpNumbersAndClassifiesHttpStatusContext() {
        assertEquals(
            RemoteErrorCategory.UNKNOWN_ERROR,
            RemoteErrorClassifier.classify(IllegalStateException("invalid dimension 403x512")).category
        )
        assertEquals(
            RemoteErrorCategory.UNKNOWN_ERROR,
            RemoteErrorClassifier.classify(IllegalStateException("frame rendered in 401ms")).category
        )
        assertEquals(
            RemoteErrorCategory.UNKNOWN_ERROR,
            RemoteErrorClassifier.classify(IllegalStateException("crop width 500px out of bounds")).category
        )
        assertEquals(
            RemoteErrorCategory.UNKNOWN_ERROR,
            RemoteErrorClassifier.classify(IllegalStateException("payload size 429kb")).category
        )

        assertEquals(
            RemoteErrorCategory.AUTH_ERROR,
            RemoteErrorClassifier.classify(IllegalStateException("HTTP 403 Forbidden")).category
        )
        assertEquals(
            RemoteErrorCategory.QUOTA_EXCEEDED,
            RemoteErrorClassifier.classify(IllegalStateException("响应 402 余额不足")).category
        )
        assertEquals(
            RemoteErrorCategory.RATE_LIMIT,
            RemoteErrorClassifier.classify(IllegalStateException("status: 429 too many requests")).category
        )
        assertEquals(
            RemoteErrorCategory.SERVER_ERROR,
            RemoteErrorClassifier.classify(IllegalStateException("code=502 bad gateway")).category
        )
    }

    @Test
    fun actualCostLedger_excludesBudgetCarryFromDimensionCountsWhileKeepingAmount() {
        val visibleEntry = ActualCostLedgerEntry(
            id = "e1",
            timestamp = 1_000L,
            action = "KEYFRAME",
            outcome = "SUCCEEDED",
            providerId = "seedream",
            providerName = "即梦",
            modelName = "seedream-4",
            projectId = "proj_1",
            episodeId = "ep_1",
            shotId = "shot_1",
            amountCny = 0.5
        )
        val carryEntry = visibleEntry.copy(
            id = "carry_1",
            timestamp = 2_000L,
            action = ActualCostLedgerAnalyzer.BUDGET_CARRY,
            amountCny = 1.5
        )
        val entries = listOf(visibleEntry, carryEntry)

        val summary = ActualCostLedgerAnalyzer.summarize(entries)
        assertEquals(1, summary.entryCount)
        assertEquals(1, summary.succeededCount)
        assertEquals(2.0, summary.totalAmountCny, 0.0001)

        val proj = summary.byProject.single()
        assertEquals(1, proj.entryCount)
        assertEquals(1, proj.succeededCount)
        assertEquals(2.0, proj.amountCny, 0.0001)

        val ep = summary.byEpisode.single()
        assertEquals(1, ep.entryCount)
        assertEquals(2.0, ep.amountCny, 0.0001)

        val provider = summary.byProvider.single()
        assertEquals(1, provider.entryCount)
        assertEquals(2.0, provider.amountCny, 0.0001)

        val byModel = ActualCostLedgerAnalyzer.summarizeByModel(entries).single()
        assertEquals(1, byModel.entryCount)
        assertEquals(2.0, byModel.amountCny, 0.0001)

        val byEpModel = ActualCostLedgerAnalyzer.summarizeByEpisodeAndModel(entries)["ep_1"]!!.single()
        assertEquals(1, byEpModel.entryCount)
        assertEquals(2.0, byEpModel.amountCny, 0.0001)
    }

    @Test
    fun comfyUiWorkflowBuilder_customIpAdapterWithRegionalOnlyImagesDoesNotThrow() {
        val customWorkflow = """
            {
              "1": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": "base.safetensors"}},
              "2": {"class_type": "CLIPTextEncode", "inputs": {"text": "pos", "clip": ["1", 1]}},
              "3": {"class_type": "CLIPTextEncode", "inputs": {"text": "neg", "clip": ["1", 1]}},
              "4": {"class_type": "EmptyLatentImage", "inputs": {"width": 896, "height": 1152, "batch_size": 1}},
              "5": {"class_type": "LoadImage", "inputs": {"image": "placeholder.png"}},
              "6": {"class_type": "IPAdapterAdvanced", "inputs": {"model": ["1", 0], "ipadapter": ["1", 0], "image": ["5", 0], "weight": 0.7}},
              "7": {"class_type": "KSampler", "inputs": {"model": ["6", 0], "positive": ["2", 0], "negative": ["3", 0], "latent_image": ["4", 0], "seed": 1, "steps": 20, "cfg": 7.0, "sampler_name": "euler", "scheduler": "normal", "denoise": 1.0}},
              "8": {"class_type": "VAEDecode", "inputs": {"samples": ["7", 0], "vae": ["1", 2]}},
              "9": {"class_type": "SaveImage", "inputs": {"images": ["8", 0], "filename_prefix": "out"}}
            }
        """.trimIndent()

        val cfg = ComfyUiConfig(
            workflowJson = customWorkflow,
            ipAdapter = ComfyUiIpAdapterConfig(enabled = true, maxImages = 2),
            regional = ComfyUiRegionalConfig(
                mode = ComfyUiRegionalMode.LEFT_RIGHT,
                bindPerCharacterIpAdapter = true
            )
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = "base.safetensors",
                positivePrompt = "2people",
                negativePrompt = "lowres",
                size = "896x1152",
                ipAdapterIdentityImageNames = emptyList(),
                regionalSubjectAPrompt = "1boy",
                regionalSubjectBPrompt = "1girl",
                regionalCharacterAIpImageName = "char_a.png"
            )
        )
        assertTrue(compiled.notices.any { it.contains("无可用全局参考图") })
    }

    @Test
    fun promptCompiler_detailInsertCameraAngleSuppressesFacialIdentity() {
        val project = DramaProject(
            id = "p1",
            title = "测试",
            genre = DramaGenre.NOVEL_GENERAL,
            logline = "",
            visualStyle = "日漫线稿",
            aspectRatio = "3:4"
        )
        val character = CharacterAsset(
            id = "c1",
            projectId = "p1",
            name = "林雾",
            roleTag = "女主",
            appearancePrompt = "UNIQUE_FACE_MARKER_12345 琥珀瞳",
            wardrobePrompt = "黑色高领风衣",
            roleTier = CharacterRoleTier.MAIN
        )
        val shot = StoryboardShot(
            id = "s1",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 0,
            characterIds = listOf("c1"),
            visualPrompt = "手腕银表特写",
            dialogue = ""
        )

        val prompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(character),
            cameraAngle = ShotCameraAngle.DETAIL_INSERT,
            detailInsertFocus = DetailInsertFocus.NONE
        )
        assertFalse(prompt.contains("UNIQUE_FACE_MARKER_12345"))
    }

    @Test
    fun dependencyChainPlanner_preservesPreviousPanelChainAcrossInterleavedScenes() {
        val p0 = ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "客厅全景", sceneName = "客厅", characterNames = listOf("林雾"))
        val p1 = ComicPanel(id = "p1", panelIndex = 1, visualPrompt = "走廊转身", sceneName = "走廊", characterNames = listOf("陈砚"))
        val p2 = ComicPanel(id = "p2", panelIndex = 2, visualPrompt = "客厅回望", sceneName = "客厅", characterNames = listOf("林雾"))
        val p3 = ComicPanel(id = "p3", panelIndex = 3, visualPrompt = "林雾继续开口", sceneName = "", characterNames = listOf("林雾"))

        val chains = ComicGenerationPipeline.buildDependencyChains(
            panels = listOf(p0, p1, p2, p3),
            harmonizeSameSceneTone = true
        )
        assertEquals(2, chains.size)
        assertEquals(listOf("p0", "p2", "p3"), chains[0].map { it.id })
        assertEquals(listOf("p1"), chains[1].map { it.id })
    }

    @Test
    fun novelAgentCore_reconcilesDirectorTurnCostFromTokenUsage() {
        val estimate = 0.08
        assertEquals(estimate, NovelAgentCore.reconcileDirectorTurnCostCny(estimate, null), 0.0001)
        assertEquals(estimate, NovelAgentCore.reconcileDirectorTurnCostCny(estimate, AgentTokenUsage()), 0.0001)

        val usage = AgentTokenUsage(promptTokens = 2000, completionTokens = 1000, totalTokens = 3000)
        val expected = estimateModelRequestCny(3000 * 3)
        assertEquals(expected, NovelAgentCore.reconcileDirectorTurnCostCny(estimate, usage), 0.0001)
    }

    @Test
    fun novelAgentCore_detectsPeriod2To4RepeatingToolCycles() {
        val a = listOf("toolA" to "{}")
        val b = listOf("toolB" to "{}")
        val c = listOf("toolC" to "{}")
        val d = listOf("toolD" to "{}")

        assertTrue(NovelAgentCore.detectAlternatingToolCycle(listOf(a, b, a, b)))
        assertTrue(NovelAgentCore.detectAlternatingToolCycle(listOf(a, b, c, a, b, c)))
        assertTrue(NovelAgentCore.detectAlternatingToolCycle(listOf(a, b, c, d, a, b, c, d)))
        assertFalse(NovelAgentCore.detectAlternatingToolCycle(listOf(a, a, a, a)))
        assertFalse(NovelAgentCore.detectAlternatingToolCycle(listOf(a, b, c, d)))
    }
}
