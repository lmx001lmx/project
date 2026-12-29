package com.huangguo.drama.data

import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.IMAGE_TEST_PNG
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.ComfyUiLoraEntry
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class ShotImageSettingsTest {
    @get:Rule val directory = TemporaryFolder()
    private val shot = StoryboardShot("s", "ep", "p", 1, visualPrompt = "分镜原文", dialogue = "原对白")
    private fun reference() = directory.newFile().apply { writeBytes(Base64.getDecoder().decode(IMAGE_TEST_PNG)) }.absolutePath
    private fun preview(settings: ShotImageSettings) = CompiledPromptPreview(
        shot, settings, "自动画风与人物", "默认负向", 2, 2, true, ImageProviderType.OPENAI_COMPAT, 10
    )

    @Test fun legacyInputKeepsItsSerializationUntilAModelIsPinned() {
        val old = """{"prompt":"雨","includeAutomatic":false}"""
        val input = Json.decodeFromString<ShotImageSettings>(old)
        assertEquals("", input.profileId)
        assertEquals(old, Json.encodeToString(input))
        val pinned = input.copy(profileId = "profile-1")
        assertEquals(pinned, Json.decodeFromString<ShotImageSettings>(Json.encodeToString(pinned)))
    }

    @Test fun committedAgentRewriteKeepsTheApprovedModelAndInputCheck() = runTest {
        val default = ImageModelConfig()
        val custom = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, modelName = "group/t", apiKey = "mock")
        var checks = 0
        val plan = MediaGenerationPlan(listOf(shot), default, shotImages = mapOf(shot.id to custom)) { checks++ }
        assertEquals(default, plan.imageFor("other"))
        val saved = shot.copy(visualPrompt = "改为远景")
        withContext(plan) {
            withCommittedShot(shot, saved) {
                val updated = checkNotNull(currentCoroutineContext()[MediaGenerationPlan])
                updated.requireOriginal(saved)
                assertEquals(custom, updated.imageFor(saved.id))
                updated.verifyInputs()
            }
        }
        assertEquals(1, checks)
    }

    @Test fun estimateUsesEachPendingShotsProviderAndOmitsLockedShots() {
        val local = ImageModelConfig(ImageProviderType.LOCAL_KEYFRAME)
        val remote = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, apiKey = "mock")
        val episode = Episode("ep", "p", 1, "标题", "梗概")
        val shots = listOf(shot, shot.copy(id = "remote"), shot.copy(id = "locked"))
        val estimate = ProductionCostEstimator.estimateBookRemainingCost(listOf(episode), mapOf("ep" to shots),
            local, setOf("locked"), mapOf("remote" to remote, "locked" to remote))
        assertEquals(2, estimate.estimatedImageCalls)
        assertEquals(0.15, estimate.totalCostCny, 0.00001)
        assertEquals(11, estimate.estimatedSeconds)
    }

    @Test fun automaticReferencesRequireAnExplicitOptInAndRememberIt() {
        val automatic = listOf("character", "scene", "style")
        val manual = reference()
        val legacy = Json.decodeFromString<ShotImageSettings>("""{"prompt":"雨夜"}""")
        assertEquals(ShotImageMode.TEXT_TO_IMAGE, ShotImageSettings().effectiveMode)
        assertEquals(ShotImageMode.TEXT_TO_IMAGE, legacy.effectiveMode)
        assertNull(preview(legacy).settings.activePromptOverride(ShotImageMode.TEXT_TO_IMAGE))
        assertEquals("自动画风与人物", preview(legacy).positivePrompt)
        for (settings in listOf(ShotImageSettings(), legacy)) {
            assertFalse(settings.includeAutomatic)
            assertTrue(settings.selectReferences(automatic, 4).isEmpty())
            assertEquals(listOf(manual), settings.copy(references = listOf(manual)).selectReferences(automatic, 4))
        }
        val enabled = legacy.copy(includeAutomatic = true)
        val reopened = Json.decodeFromString<ShotImageSettings>(Json.encodeToString(enabled))
        assertEquals(ShotImageMode.IMAGE_TO_IMAGE, reopened.effectiveMode)
        assertTrue(reopened.includeAutomatic)
        assertEquals(automatic, reopened.selectReferences(automatic, 4))
    }

    @Test fun manualImagesComeFirstAndCanReplaceAllAutomaticReferences() {
        val first = reference()
        val second = reference()
        val draft = ShotImageSettings(references = listOf(first), includeAutomatic = true)
        val automatic = listOf(first, second, "style")
        assertEquals(listOf(first, second), draft.selectReferences(automatic, 2))
        assertEquals(listOf(first), draft.copy(includeAutomatic = false).selectReferences(automatic, 2))
        assertEquals(listOf(second, first), draft.copy(references = listOf(second, first)).selectReferences(automatic, 2))
        // Explicit image-to-image without any reference must fail instead of falling back to text-to-image.
        assertTrue(runCatching { ShotImageSettings(mode = ShotImageMode.IMAGE_TO_IMAGE, includeAutomatic = false).selectReferences(automatic, 2) }.isFailure)
        // Explicit text-to-image always sends zero references even if I2I references are kept on disk.
        val t2iWithSavedI2i = draft.copy(mode = ShotImageMode.TEXT_TO_IMAGE, textPrompt = "纯文生图描述")
        assertEquals(emptyList<String>(), t2iWithSavedI2i.selectReferences(automatic, 2))
        assertEquals(emptyList<String>(), t2iWithSavedI2i.selectReferences(automatic, 0))
        assertEquals(emptyList<String>(), ShotImageSettings(includeAutomatic = false).selectReferences(automatic, 2))
    }

    @Test fun invalidManualInputsNeverFallBackToTextOrAnAutomaticImage() {
        val path = reference()
        val draft = ShotImageSettings(references = listOf(path))
        val invalid = listOf(draft.copy(prompt = " \n"), draft.copy(references = listOf(path, path)),
            draft.copy(references = listOf(path, reference())), draft.copy(references = listOf("missing.png")),
            draft.copy(references = listOf(directory.newFile().apply { writeText("not an image") }.absolutePath)))
        invalid.forEach { assertTrue(runCatching { it.selectReferences(listOf("auto"), 1) }.isFailure) }
        assertTrue(runCatching { draft.selectReferences(emptyList(), 0) }.isFailure)
    }

    @Test fun customTextRoundTripsAndResetFollowsTheCompilerAgain() {
        val draft = ShotImageSettings("  双人远景\n只保留这个描述  ", "", listOf(reference()), false)
        val loaded = Json.decodeFromString<ShotImageSettings>(Json.encodeToString(draft))
        assertEquals(draft, loaded)
        assertEquals(draft.prompt, preview(loaded).positivePrompt)
        assertEquals("", preview(loaded).copy(providerType = ImageProviderType.COMFYUI).negativePrompt)
        val reset = preview(loaded.copy(prompt = null, negativePrompt = null))
        assertEquals("自动画风与人物", reset.positivePrompt)
        assertEquals("默认负向", reset.copy(providerType = ImageProviderType.COMFYUI).negativePrompt)
        assertEquals("", reset.negativePrompt)
        assertEquals("原对白", shot.dialogue)
    }

    @Test fun textAndImagePromptsStayIsolatedAcrossModeSwitches() {
        val ref = reference()
        val settings = ShotImageSettings(
            prompt = "图1 保持构图，换成水彩",
            negativePrompt = "图生图负向",
            references = listOf(ref),
            includeAutomatic = false,
            mode = ShotImageMode.IMAGE_TO_IMAGE,
            textPrompt = "雨夜街角的背影",
            textNegativePrompt = "文生图负向"
        )
        val loaded = Json.decodeFromString<ShotImageSettings>(Json.encodeToString(settings))
        assertEquals(settings, loaded)
        val i2iPreview = preview(loaded)
        assertEquals(ShotImageMode.IMAGE_TO_IMAGE, i2iPreview.mode)
        assertEquals("图1 保持构图，换成水彩", i2iPreview.positivePrompt)
        assertEquals("图生图负向", i2iPreview.copy(providerType = ImageProviderType.COMFYUI).negativePrompt)
        val t2iPreview = preview(loaded.copy(mode = ShotImageMode.TEXT_TO_IMAGE))
        assertEquals(ShotImageMode.TEXT_TO_IMAGE, t2iPreview.mode)
        assertEquals("雨夜街角的背影", t2iPreview.positivePrompt)
        assertEquals("文生图负向", t2iPreview.copy(providerType = ImageProviderType.COMFYUI).negativePrompt)
        assertTrue(t2iPreview.settings.selectReferences(listOf("auto"), 4).isEmpty())
        assertEquals(listOf(ref), t2iPreview.settings.references)
    }

    @Test fun magpieSendsOnlyTheEditedPromptAndSelectedImageForBothModelFamilies() = runTest {
        val text = "图 1 为构图参考。\n  两人并肩看雨  "
        val input = preview(ShotImageSettings(prompt = text, references = listOf(reference()), includeAutomatic = false))
        val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), directory.root)
        MockWebServer().use { server ->
            for (model in listOf("gpt-image-2", "doubao-seedream-5-5-261028")) {
                server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$IMAGE_TEST_PNG"}]}"""))
                val config = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, server.url("/v1").toString(), model, "mock", magpieMode = true)
                service.generateKeyframe(config, input.positivePrompt, "镜1", model,
                    referenceImageUrls = input.settings.selectReferences(listOf("missing-auto"), 2),
                    negativePrompt = input.negativePrompt, strictReferences = true)
                val request = server.takeRequest()
                assertEquals("/v1/images/edits", request.path)
                val body = request.body.readUtf8()
                assertEquals(text, body.substringAfter("name=\"prompt\"").substringAfter("\r\n\r\n").substringBefore("\r\n--"))
                assertTrue(body.contains("name=\"image\""))
                assertFalse(body.contains("name=\"image[]\""))
                assertFalse(body.contains("自动画风"))
                assertFalse(body.contains("默认负向"))
            }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun directionPresetsRoundTripWithoutBreakingLegacyJsonDefaults() {
        val defaultJson = Json.encodeToString(ShotImageSettings(prompt = "雨", includeAutomatic = false))
        assertEquals("""{"prompt":"雨","includeAutomatic":false}""", defaultJson)

        val directed = ShotImageSettings(
            cameraAngle = ShotCameraAngle.LOW_ANGLE,
            panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
            lightingPreset = WebtoonLightingPreset.DARK_ROOM_RIM
        )
        val encoded = Json.encodeToString(directed)
        val decoded = Json.decodeFromString<ShotImageSettings>(encoded)
        assertEquals(directed, decoded)
        assertEquals(ShotCameraAngle.LOW_ANGLE, decoded.cameraAngle)
        assertEquals(WebtoonPanelRhythm.LONG_EMOTION, decoded.panelRhythm)
        assertEquals(WebtoonLightingPreset.DARK_ROOM_RIM, decoded.lightingPreset)

        val extended = directed.copy(
            twoShotStaging = TwoShotStaging.OVER_DOMINANT,
            wardrobeState = WardrobeDishevelment.DISHEVELED_FLUSHED,
            bubbleStyle = WebtoonBubbleStyle.WHISPER_FLOATING,
            sfxText = "扑通…"
        )
        assertEquals(extended, Json.decodeFromString<ShotImageSettings>(Json.encodeToString(extended)))

        val autoShot = shot.copy(
            characterIds = listOf("c1", "c2"),
            visualPrompt = "昏暗卧室门缝透入微光，男主跨坐俯身逼近，女主双颊绯红发丝微乱",
            dialogue = "轻声低语：别动…"
        )
        val autoTagged = ShotDirectionAutoTagger.inferForShot(autoShot, "现代韩漫顶通厚涂")
        assertEquals(ShotCameraAngle.HIGH_ANGLE, autoTagged.cameraAngle)
        assertEquals(WebtoonLightingPreset.DARK_ROOM_RIM, autoTagged.lightingPreset)
        assertEquals(TwoShotStaging.OVER_DOMINANT, autoTagged.twoShotStaging)
        assertEquals(WardrobeDishevelment.DISHEVELED_FLUSHED, autoTagged.wardrobeState)
        assertEquals(WebtoonBubbleStyle.WHISPER_FLOATING, autoTagged.bubbleStyle)
    }

    @Test fun chainedI2iDenoiseExtraBubblesAndRhythmAuditorWorkWithoutBreakingLegacyJson() {
        val defaultJson = Json.encodeToString(ShotImageSettings(prompt = "雨", includeAutomatic = false))
        assertEquals("""{"prompt":"雨","includeAutomatic":false}""", defaultJson)

        val advanced = ShotImageSettings(
            mode = ShotImageMode.IMAGE_TO_IMAGE,
            denoiseStrength = 0.5f,
            chainPreviousKeyframe = true,
            sfxText = "扑通… | 呼…、咔哒",
            extraBubbles = listOf(
                WebtoonExtraBubble(speaker = "女主", text = "别靠这么近…", style = WebtoonBubbleStyle.WHISPER_FLOATING),
                WebtoonExtraBubble(speaker = "男主", text = "已经晚了。", style = WebtoonBubbleStyle.TREMBLING_EMOTION)
            )
        )
        val roundTripped = Json.decodeFromString<ShotImageSettings>(Json.encodeToString(advanced))
        assertEquals(advanced, roundTripped)
        assertEquals(listOf("扑通…", "呼…", "咔哒"), parseWebtoonSfxList(roundTripped.sfxText))
        assertEquals(listOf("prev_keyframe.png"), roundTripped.selectReferences(listOf("prev_keyframe.png", "char.png"), 2))

        val monotonousShots = (1..12).map { idx ->
            shot.copy(id = "s_$idx", shotIndex = idx, visualPrompt = "普通室内对话镜头 $idx")
        }
        val report = WebtoonRhythmAuditor.audit(monotonousShots, emptyMap())
        assertTrue(report.hasIssues)
        assertTrue(report.issues.any { it.kind == WebtoonRhythmIssueKind.MONOTONOUS_STREAK })
        assertTrue(report.issues.any { it.kind == WebtoonRhythmIssueKind.MISSING_BREATHING_CLIMAX })

        val patches = WebtoonRhythmAuditor.buildAutoOptimizePatches(monotonousShots, emptyMap())
        assertTrue(patches.isNotEmpty())
        val afterAudit = WebtoonRhythmAuditor.audit(monotonousShots, patches)
        assertFalse(afterAudit.issues.any { it.kind == WebtoonRhythmIssueKind.MISSING_BREATHING_CLIMAX })
    }

    @Test fun shotLoraAndControlNetOverridesMergeIntoComfyConfigWithoutBreakingLegacyJson() {
        val defaultJson = Json.encodeToString(ShotImageSettings(prompt = "雨", includeAutomatic = false))
        assertEquals("""{"prompt":"雨","includeAutomatic":false}""", defaultJson)

        val settings = ShotImageSettings(
            loraOverrides = listOf(
                ShotLoraOverride(name = "heroine_face.safetensors", modelWeight = 1.15f, clipWeight = 1.10f),
                ShotLoraOverride(name = "toptoon_lighting.safetensors", modelWeight = 0.45f, clipWeight = 0.45f)
            ),
            controlNetOverride = ShotControlNetOverride(
                referenceImagePath = "/tmp/pose_couple.png",
                preprocessor = ComfyUiControlNetPreprocessor.OPENPOSE,
                strength = 0.80f,
                modelName = "control_v11p_sd15_openpose.pth"
            )
        )
        val roundTripped = Json.decodeFromString<ShotImageSettings>(Json.encodeToString(settings))
        assertEquals(settings, roundTripped)

        val baseComfy = ImageModelConfig(
            providerType = ImageProviderType.COMFYUI,
            comfyUi = ComfyUiConfig(
                loras = listOf(ComfyUiLoraEntry(name = "heroine_face.safetensors", modelWeight = 0.7f, clipWeight = 0.7f))
            )
        )
        val merged = roundTripped.applyComfyOverrides(baseComfy)
        assertEquals(2, merged.comfyUi.loras.size)
        assertEquals(1.15f, merged.comfyUi.loras[0].modelWeight, 0.001f)
        assertEquals("toptoon_lighting.safetensors", merged.comfyUi.loras[1].name)
        assertTrue(merged.comfyUi.controlNet.enabled)
        assertEquals(ComfyUiControlNetPreprocessor.OPENPOSE, merged.comfyUi.controlNet.preprocessor)
        assertEquals(0.80f, merged.comfyUi.controlNet.strength, 0.001f)
        assertEquals("control_v11p_sd15_openpose.pth", merged.comfyUi.controlNet.modelName)
    }

    @Test fun seedAspectRatioOverrideAndKeyframeHistoryRoundTripSafely() {
        val defaultJson = Json.encodeToString(ShotImageSettings(prompt = "雨", includeAutomatic = false))
        assertEquals("""{"prompt":"雨","includeAutomatic":false}""", defaultJson)

        val autoLong = ShotImageSettings(
            panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
            aspectRatioOverride = ShotImageSettings.ASPECT_RATIO_AUTO_BY_RHYTHM,
            seed = 123456789L
        )
        assertEquals("9:16", autoLong.effectiveAspectRatio("3:4"))
        assertEquals("4:3", autoLong.copy(panelRhythm = WebtoonPanelRhythm.COMPACT_BEAT).effectiveAspectRatio("3:4"))
        assertEquals("2:3", autoLong.copy(aspectRatioOverride = "2:3").effectiveAspectRatio("3:4"))
        assertEquals("3:4", autoLong.copy(aspectRatioOverride = "").effectiveAspectRatio("3:4"))

        val history = (1..8).fold(emptyList<String>()) { acc, i ->
            ShotImageSettings.appendKeyframeHistory(acc, "/tmp/kf_$i.png")
        }
        assertEquals(ShotImageSettings.MAX_KEYFRAME_HISTORY, history.size)
        assertEquals("/tmp/kf_8.png", history.first())
        val deduped = ShotImageSettings.appendKeyframeHistory(history, "/tmp/kf_5.png")
        assertEquals("/tmp/kf_5.png", deduped.first())
        assertEquals(ShotImageSettings.MAX_KEYFRAME_HISTORY, deduped.size)

        val packed = autoLong.copy(keyframeHistory = deduped)
        assertEquals(packed, Json.decodeFromString<ShotImageSettings>(Json.encodeToString(packed)))
    }

    @Test fun bubblePlacementAndInheritDirectionFromPreviousShotWorkCleanly() {
        val defaultJson = Json.encodeToString(ShotImageSettings(prompt = "雨", includeAutomatic = false))
        assertEquals("""{"prompt":"雨","includeAutomatic":false}""", defaultJson)

        val prev = ShotImageSettings(
            cameraAngle = ShotCameraAngle.LOW_ANGLE,
            panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
            lightingPreset = WebtoonLightingPreset.DARK_ROOM_RIM,
            twoShotStaging = TwoShotStaging.OVER_DOMINANT,
            wardrobeState = WardrobeDishevelment.NEAT,
            bubbleStyle = WebtoonBubbleStyle.WHISPER_FLOATING,
            bubblePlacement = WebtoonBubblePlacement.EDGE_SPLIT,
            denoiseStrength = 0.50f,
            aspectRatioOverride = "9:16",
            seed = 777L,
            loraOverrides = listOf(ShotLoraOverride("heroine_face.safetensors", 1.1f, 1.1f)),
            controlNetOverride = ShotControlNetOverride("/tmp/pose.png", ComfyUiControlNetPreprocessor.OPENPOSE, 0.75f)
        )
        val current = ShotImageSettings(
            prompt = "当前镜独有提示词",
            sfxText = "扑通…",
            keyframeHistory = listOf("/tmp/old.png")
        )
        val inherited = current.inheritDirectionAndLoraFrom(prev, advanceWardrobe = true)
        assertEquals("当前镜独有提示词", inherited.prompt)
        assertEquals("扑通…", inherited.sfxText)
        assertEquals(listOf("/tmp/old.png"), inherited.keyframeHistory)
        assertEquals(ShotCameraAngle.LOW_ANGLE, inherited.cameraAngle)
        assertEquals(WebtoonLightingPreset.DARK_ROOM_RIM, inherited.lightingPreset)
        assertEquals(WebtoonBubblePlacement.EDGE_SPLIT, inherited.bubblePlacement)
        assertEquals(WardrobeDishevelment.SLIGHTLY_LOOSE, inherited.wardrobeState)
        assertEquals(777L, inherited.seed)
        assertEquals("9:16", inherited.aspectRatioOverride)
        assertEquals(prev.loraOverrides, inherited.loraOverrides)
        assertEquals(prev.controlNetOverride, inherited.controlNetOverride)
        assertEquals(inherited, Json.decodeFromString<ShotImageSettings>(Json.encodeToString(inherited)))
    }
}
