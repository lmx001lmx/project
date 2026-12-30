package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.VisionInspectionResult
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.comic.resolveInpaintMaskDimensions
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Base64

private const val REGRESSION_RED = 0xFFFF0000.toInt()
private const val REGRESSION_GREEN = 0xFF00FF00.toInt()
private const val REGRESSION_BLUE = 0xFF0000FF.toInt()
private const val REGRESSION_BLACK = 0xFF000000.toInt()
private const val REGRESSION_WHITE = 0xFFFFFFFF.toInt()

private class RegressionPng(val width: Int, val height: Int, val pixels: IntArray) {
    fun pixel(x: Int, y: Int): Int = pixels[y * width + x]
}

private fun regressionBufferedImage(width: Int, height: Int, argbAt: (Int, Int) -> Int): Any {
    val bufImgCls = Class.forName("java.awt.image.BufferedImage")
    val typeIntArgb = bufImgCls.getField("TYPE_INT_ARGB").getInt(null)
    val image = bufImgCls.getConstructor(
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType
    ).newInstance(width, height, typeIntArgb)
    val setRgb = bufImgCls.getMethod(
        "setRGB",
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType
    )
    for (y in 0 until height) {
        for (x in 0 until width) {
            setRgb.invoke(image, x, y, argbAt(x, y))
        }
    }
    return image
}

private fun buildRegressionPngBytes(width: Int, height: Int, argbAt: (Int, Int) -> Int): ByteArray {
    val image = regressionBufferedImage(width, height, argbAt)
    val imageIoCls = Class.forName("javax.imageio.ImageIO")
    val renderedImgCls = Class.forName("java.awt.image.RenderedImage")
    val writeMethod = imageIoCls.getMethod(
        "write",
        renderedImgCls,
        String::class.java,
        java.io.OutputStream::class.java
    )
    val out = ByteArrayOutputStream()
    check(writeMethod.invoke(null, image, "png", out) == true)
    return out.toByteArray()
}

private fun writeRegressionPng(file: File, width: Int, height: Int, argbAt: (Int, Int) -> Int): File {
    file.parentFile?.mkdirs()
    file.writeBytes(buildRegressionPngBytes(width, height, argbAt))
    return file
}

private fun readRegressionPng(file: File): RegressionPng {
    val imageIoCls = Class.forName("javax.imageio.ImageIO")
    val image = checkNotNull(imageIoCls.getMethod("read", File::class.java).invoke(null, file)) {
        "ImageIO failed to decode ${file.absolutePath}"
    }
    val width = image.javaClass.getMethod("getWidth").invoke(image) as Int
    val height = image.javaClass.getMethod("getHeight").invoke(image) as Int
    val getRgb = image.javaClass.getMethod(
        "getRGB",
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        IntArray::class.java,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType
    )
    val pixels = IntArray(width * height)
    getRgb.invoke(image, 0, 0, width, height, pixels, 0, width)
    return RegressionPng(width, height, pixels)
}

private fun regressionVisionProfile(): AgentModelProfile = AgentModelProfile(
    id = "vision_regression",
    name = "Vision Regression",
    providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
    baseUrl = "https://api.example.invalid/v1",
    modelName = "gpt-4o-mini",
    apiKeyAlias = "vision_key"
)

class ComicSelectionRegionCandidateRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun pngFile(name: String, argbAt: (Int, Int) -> Int): File =
        writeRegressionPng(File(tempFolder.root, name), 48, 32, argbAt)

    private fun saveChapter(
        store: ComicBookStore,
        projectId: String,
        chapterId: String,
        selectedCharacterNames: List<String>?,
        seed: Long? = null,
        panels: List<ComicPanel>
    ): ComicChapter = store.saveChapter(
        ComicChapter(
            id = chapterId,
            projectId = projectId,
            chapterNumber = 1,
            title = "回归章节",
            artStyle = ComicArtStyle.MANHWA_PAINTED,
            selectedCharacterNames = selectedCharacterNames,
            seed = seed,
            panels = panels
        )
    )

    @Test
    fun bibleReferencesUseOnlyActiveOutfitWhileProtectionKeepsAllMedia() {
        val active = pngFile("shen_active.png") { _, _ -> REGRESSION_GREEN }
        val inactive = pngFile("shen_inactive.png") { _, _ -> REGRESSION_BLUE }
        val front = pngFile("shen_front.png") { _, _ -> REGRESSION_RED }
        val side = pngFile("shen_side.png") { _, _ -> REGRESSION_WHITE }

        val entry = ComicCharacterBibleEntry(
            characterName = "沈砚",
            activeOutfitId = "outfit_active",
            outfits = listOf(
                ComicCharacterOutfit(
                    id = "outfit_active",
                    name = "玄色战衣",
                    wardrobePrompt = "破损玄色风衣",
                    referenceImagePath = active.absolutePath
                ),
                ComicCharacterOutfit(
                    id = "outfit_inactive",
                    name = "白衣",
                    wardrobePrompt = "干净白衣",
                    referenceImagePath = inactive.absolutePath
                )
            ),
            frontPortraitPath = front.absolutePath,
            sidePortraitPath = side.absolutePath,
            pinnedSeed = 888L
        )

        assertEquals(listOf(active.absolutePath, front.absolutePath, side.absolutePath), entry.allReferencePaths())
        assertTrue(entry.buildConsistencyAnchor().contains("当前造型[破损玄色风衣]"))
        assertFalse(entry.buildConsistencyAnchor().contains("白衣"))

        val fallbackEntry = entry.copy(
            outfits = listOf(
                ComicCharacterOutfit(id = "outfit_active", name = "玄色战衣"),
                ComicCharacterOutfit(
                    id = "outfit_inactive",
                    name = "白衣",
                    referenceImagePath = inactive.absolutePath
                )
            )
        )
        assertEquals(
            listOf(front.absolutePath, side.absolutePath),
            fallbackEntry.allReferencePaths()
        )

        assertEquals(
            setOf(active.absolutePath, inactive.absolutePath, front.absolutePath, side.absolutePath),
            entry.allStoredReferencePaths().toSet()
        )
    }

    @Test
    fun mergeCreationContextEnforcesSelectionLocksActiveOutfitAndSceneRetention() {
        val base = ComicCreationContextMaps(
            characterPortraitMap = mapOf(
                "沈砚" to "base_shen.png",
                "林晚" to "base_lin.png"
            ),
            sceneReferenceMap = mapOf(
                "古街" to "base_scene.png",
                "城楼" to "tower.png"
            ),
            characterAppearanceAnchors = mapOf(
                "沈砚" to "基础沈砚外貌",
                "林晚" to "基础林晚外貌"
            ),
            characterMultiAngleRefs = mapOf(
                "沈砚" to listOf("base_shen.png"),
                "林晚" to listOf("base_lin.png")
            ),
            characterSeedMap = mapOf(
                "沈砚" to 111L,
                "林晚" to 222L
            ),
            seriesSeed = 123L
        )
        val bible = ComicBibleState(
            projectId = "proj_selection",
            seriesSeed = 777L,
            characters = listOf(
                ComicCharacterBibleEntry(
                    characterName = "沈砚",
                    hairSpec = "黑色碎发",
                    activeOutfitId = "shen_current",
                    outfits = listOf(
                        ComicCharacterOutfit(
                            id = "shen_current",
                            name = "玄衣",
                            wardrobePrompt = "破损玄衣",
                            referenceImagePath = "shen_active.png"
                        ),
                        ComicCharacterOutfit(
                            id = "shen_other",
                            name = "白衣",
                            wardrobePrompt = "旧白衣",
                            referenceImagePath = "shen_inactive.png"
                        )
                    ),
                    frontPortraitPath = "shen_front.png",
                    pinnedSeed = 888L,
                    locked = true
                ),
                ComicCharacterBibleEntry(
                    characterName = "林晚",
                    activeOutfitId = "lin_current",
                    outfits = listOf(
                        ComicCharacterOutfit(
                            id = "lin_current",
                            name = "青衫",
                            wardrobePrompt = "青色长衫",
                            referenceImagePath = "lin_active.png"
                        )
                    ),
                    pinnedSeed = 999L,
                    locked = false
                ),
                ComicCharacterBibleEntry(
                    characterName = "苏墨",
                    activeOutfitId = "su_current",
                    outfits = listOf(
                        ComicCharacterOutfit(
                            id = "su_current",
                            name = "黑袍",
                            wardrobePrompt = "墨色大氅",
                            referenceImagePath = "su_active.png"
                        )
                    ),
                    pinnedSeed = 555L,
                    locked = true
                )
            ),
            scenes = listOf(
                ComicSceneBibleEntry(
                    sceneName = "古街",
                    layoutSpec = "青石长街",
                    primaryRefPath = "bible_scene.png",
                    locked = true
                ),
                ComicSceneBibleEntry(
                    sceneName = "古寺",
                    layoutSpec = "雪庭",
                    primaryRefPath = "locked_off_scene.png",
                    locked = false
                )
            )
        )

        val all = ComicBibleStore.mergeCreationContext(base, bible, null)
        assertEquals("shen_active.png", all.characterPortraitMap["沈砚"])
        assertEquals("base_lin.png", all.characterPortraitMap["林晚"])
        assertEquals("su_active.png", all.characterPortraitMap["苏墨"])
        assertEquals(listOf("shen_active.png", "shen_front.png"), all.characterMultiAngleRefs["沈砚"])
        assertEquals(888L, all.characterSeedMap["沈砚"])
        assertEquals(222L, all.characterSeedMap["林晚"])
        assertEquals(555L, all.characterSeedMap["苏墨"])
        assertTrue(all.characterAppearanceAnchors["沈砚"].orEmpty().contains("当前造型[破损玄衣]"))
        assertFalse(all.characterAppearanceAnchors["沈砚"].orEmpty().contains("白衣"))
        assertEquals("基础林晚外貌", all.characterAppearanceAnchors["林晚"])
        assertEquals("bible_scene.png", all.sceneReferenceMap["古街"])
        assertEquals("tower.png", all.sceneReferenceMap["城楼"])
        assertFalse(all.sceneReferenceMap.containsKey("古寺"))
        assertTrue(all.sceneConsistencyAnchors["古街"].orEmpty().contains("空间布局：青石长街"))
        assertFalse(all.sceneConsistencyAnchors.containsKey("古寺"))
        assertEquals(777L, all.seriesSeed)

        val none = ComicBibleStore.mergeCreationContext(base, bible, emptyList())
        assertTrue(none.characterPortraitMap.isEmpty())
        assertTrue(none.characterAppearanceAnchors.isEmpty())
        assertTrue(none.characterMultiAngleRefs.isEmpty())
        assertTrue(none.characterSeedMap.isEmpty())
        assertEquals("bible_scene.png", none.sceneReferenceMap["古街"])
        assertEquals("tower.png", none.sceneReferenceMap["城楼"])
        assertEquals(777L, none.seriesSeed)

        val single = ComicBibleStore.mergeCreationContext(base, bible, listOf("沈砚"))
        assertEquals(setOf("沈砚"), single.characterPortraitMap.keys)
        assertEquals("shen_active.png", single.characterPortraitMap["沈砚"])
        assertEquals(setOf("沈砚"), single.characterSeedMap.keys)
        assertTrue(single.characterSeedMap["沈砚"] == 888L)
        assertTrue(single.characterAppearanceAnchors["沈砚"].orEmpty().contains("破损玄衣"))
        assertEquals("bible_scene.png", single.sceneReferenceMap["古街"])
        assertEquals("tower.png", single.sceneReferenceMap["城楼"])

        val withoutSeriesSeed = ComicBibleStore.mergeCreationContext(
            base,
            bible.copy(seriesSeed = null),
            null
        )
        assertEquals(123L, withoutSeriesSeed.seriesSeed)
    }

    @Test
    fun ordinaryRenderSelectionEmptyAndSingleShareRefsAnchorsAndSeedRules() = runBlocking {
        val shenActive = pngFile("shen_active.png") { _, _ -> REGRESSION_GREEN }
        val shenInactive = pngFile("shen_inactive.png") { _, _ -> REGRESSION_BLUE }
        val shenFront = pngFile("shen_front.png") { _, _ -> REGRESSION_WHITE }
        val shenBase = pngFile("shen_base.png") { _, _ -> REGRESSION_RED }
        val linActive = pngFile("lin_active.png") { _, _ -> REGRESSION_BLACK }
        val linBase = pngFile("lin_base.png") { _, _ -> REGRESSION_GREEN }
        val sceneBase = pngFile("scene_base.png") { _, _ -> REGRESSION_BLUE }
        val sceneBible = pngFile("scene_bible.png") { _, _ -> REGRESSION_WHITE }

        val projectId = "proj_render_selection"
        val root = tempFolder.root
        ComicBibleStore(root).saveBible(
            ComicBibleState(
                projectId = projectId,
                seriesSeed = 777L,
                characters = listOf(
                    ComicCharacterBibleEntry(
                        characterName = "沈砚",
                        hairSpec = "黑色碎发",
                        activeOutfitId = "shen_current",
                        outfits = listOf(
                            ComicCharacterOutfit(
                                id = "shen_current",
                                name = "玄色战衣",
                                wardrobePrompt = "破损玄色风衣",
                                referenceImagePath = shenActive.absolutePath
                            ),
                            ComicCharacterOutfit(
                                id = "shen_old",
                                name = "白衣",
                                wardrobePrompt = "干净白衣",
                                referenceImagePath = shenInactive.absolutePath
                            )
                        ),
                        frontPortraitPath = shenFront.absolutePath,
                        pinnedSeed = 888L,
                        locked = true
                    ),
                    ComicCharacterBibleEntry(
                        characterName = "林晚",
                        activeOutfitId = "lin_current",
                        outfits = listOf(
                            ComicCharacterOutfit(
                                id = "lin_current",
                                name = "青衫",
                                wardrobePrompt = "青色长衫",
                                referenceImagePath = linActive.absolutePath
                            )
                        ),
                        pinnedSeed = 999L,
                        locked = true
                    )
                ),
                scenes = listOf(
                    ComicSceneBibleEntry(
                        sceneName = "古街",
                        layoutSpec = "青石长街",
                        primaryRefPath = sceneBible.absolutePath,
                        locked = true
                    )
                )
            )
        )

        val characters = listOf(
            CharacterAsset(
                id = "c_shen",
                projectId = projectId,
                name = "沈砚",
                roleTag = "男主",
                appearancePrompt = "冷峻青年",
                wardrobePrompt = "基础长衫",
                referenceImageUrl = shenBase.absolutePath
            ),
            CharacterAsset(
                id = "c_lin",
                projectId = projectId,
                name = "林晚",
                roleTag = "女主",
                appearancePrompt = "清冷少女",
                wardrobePrompt = "基础襦裙",
                referenceImageUrl = linBase.absolutePath
            )
        )
        val scenes = listOf(
            SceneAsset(
                id = "s_street",
                projectId = projectId,
                name = "古街",
                environmentPrompt = "雨夜长街",
                localImagePath = sceneBase.absolutePath
            )
        )

        val seenRefs = mutableListOf<List<String>>()
        val seenSeeds = mutableListOf<Long?>()
        val seenPanels = mutableListOf<ComicPanel>()
        val store = ComicBookStore(root)
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            seededGenerator = PanelImageGenerator { panel, _, refs, out, seed ->
                seenPanels += panel
                seenRefs += refs
                seenSeeds += seed
                Result.success(writeRegressionPng(out, 64, 48) { x, y -> (x shl 16) or y })
            },
            referenceImageUploader = { file -> "https://cdn.example.invalid/${file.name}" }
        )

        val emptyCtx = ComicGenerationPipeline.buildCreationContextMaps(
            characters = characters,
            scenes = scenes,
            selectedCharacterNames = emptyList()
        )
        saveChapter(
            store = store,
            projectId = projectId,
            chapterId = "ch_empty",
            selectedCharacterNames = emptyList(),
            seed = 41L,
            panels = listOf(
                ComicPanel(
                    id = "p_empty",
                    panelIndex = 0,
                    visualPrompt = "沈砚与林晚走在古街",
                    characterNames = listOf("沈砚", "林晚"),
                    sceneName = "古街"
                )
            )
        )
        pipeline.renderChapterPanels(
            projectId = projectId,
            chapterId = "ch_empty",
            characterPortraitMap = emptyCtx.characterPortraitMap,
            sceneReferenceMap = emptyCtx.sceneReferenceMap,
            characterAppearanceAnchors = emptyCtx.characterAppearanceAnchors
        )

        val singleCtx = ComicGenerationPipeline.buildCreationContextMaps(
            characters = characters,
            scenes = scenes,
            selectedCharacterNames = listOf("沈砚")
        )
        saveChapter(
            store = store,
            projectId = projectId,
            chapterId = "ch_single",
            selectedCharacterNames = listOf("沈砚"),
            seed = 41L,
            panels = listOf(
                ComicPanel(
                    id = "p_single",
                    panelIndex = 0,
                    visualPrompt = "沈砚与林晚走在古街",
                    characterNames = listOf("沈砚", "林晚"),
                    sceneName = "古街"
                )
            )
        )
        pipeline.renderChapterPanels(
            projectId = projectId,
            chapterId = "ch_single",
            characterPortraitMap = singleCtx.characterPortraitMap,
            sceneReferenceMap = singleCtx.sceneReferenceMap,
            characterAppearanceAnchors = singleCtx.characterAppearanceAnchors
        )

        // All-unselected: no character refs/anchors/pinned seed; scene reference still applies.
        assertEquals(
            listOf("https://cdn.example.invalid/${sceneBible.name}"),
            seenRefs[0]
        )
        assertEquals(41L, seenSeeds[0])
        assertTrue(seenPanels[0].characterNames.isEmpty())
        assertFalse(seenPanels[0].visualPrompt.contains("破损玄色风衣"))
        assertFalse(seenPanels[0].visualPrompt.contains("黑色碎发"))
        assertFalse(seenPanels[0].visualPrompt.contains("沈砚 ("))

        // Single-selected: only the selected character's current outfit ref/anchor + pinned seed.
        assertEquals(
            listOf(
                "https://cdn.example.invalid/${shenActive.name}",
                "https://cdn.example.invalid/${shenFront.name}",
                "https://cdn.example.invalid/${sceneBible.name}"
            ),
            seenRefs[1]
        )
        assertEquals(888L, seenSeeds[1])
        assertEquals(listOf("沈砚"), seenPanels[1].characterNames)
        assertTrue(seenPanels[1].visualPrompt.contains("当前造型[破损玄色风衣]"))
        assertFalse(seenPanels[1].visualPrompt.contains("干净白衣"))
        assertFalse(seenRefs[1].contains("https://cdn.example.invalid/${shenInactive.name}"))
        assertFalse(seenRefs[1].contains("https://cdn.example.invalid/${shenBase.name}"))
        assertFalse(seenRefs[1].contains("https://cdn.example.invalid/${linActive.name}"))
        assertFalse(seenRefs[1].contains("https://cdn.example.invalid/${linBase.name}"))
    }

    @Test
    fun interruptedVisionReviewDoesNotRegenerateThePaidCandidate() = runBlocking {
        val store = ComicBookStore(tempFolder.root)
        saveChapter(store, "p", "ch", null, panels = listOf(ComicPanel("first", 0, visualPrompt = "天空")))
        var draws = 0
        var reviews = 0
        val backend = object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult = error("unexpected script request")
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult {
                if (++reviews == 1 || reviews == 3) throw kotlinx.coroutines.CancellationException("interrupted inspection")
                return VisionInspectionResult(true, if (profile.modelName == "original") 74 else 95, "ok")
            }
        }
        suspend fun generate(model: String = "original") = ComicGenerationPipeline(ComicBookStore(tempFolder.root), panelImageGenerator = { _, _, _, out ->
            draws++
            Result.success(writeRegressionPng(out, 48, 32) { _, _ -> REGRESSION_BLUE })
        }).generatePanelCandidates("p", "ch", "first", candidateCount = 2, qualityGate = ComicQualityGate(backend),
            qualityLlmProfile = regressionVisionProfile().copy(modelName = model), qualityApiKey = "fake")
        assertTrue(runCatching { generate() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(2, draws)
        assertTrue(runCatching { generate() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(2, draws)
        assertEquals(3, reviews)
        val result = generate("replacement-reviewer").panels.single().candidates
        assertEquals(2, draws)
        assertEquals(5, reviews)
        assertEquals(2, result.size)
        assertTrue(result.all { it.qualityStatus == ComicQualityStatus.VISION_PASSED && it.qualityScore == 95 })
    }

    @Test
    fun candidatesUseSelectionSeedsAndHonestQualityStatuses() = runBlocking {
        val projectId = "proj_candidates"
        val root = tempFolder.root
        val shenActive = pngFile("cand_shen_active.png") { _, _ -> REGRESSION_GREEN }
        val shenInactive = pngFile("cand_shen_inactive.png") { _, _ -> REGRESSION_BLUE }
        val baseImage = pngFile("cand_base.png") { _, _ -> REGRESSION_RED }
        ComicBibleStore(root).saveBible(
            ComicBibleState(
                projectId = projectId,
                seriesSeed = 777L,
                characters = listOf(
                    ComicCharacterBibleEntry(
                        characterName = "沈砚",
                        activeOutfitId = "current",
                        outfits = listOf(
                            ComicCharacterOutfit(
                                id = "current",
                                name = "玄衣",
                                wardrobePrompt = "破损玄衣",
                                referenceImagePath = shenActive.absolutePath
                            ),
                            ComicCharacterOutfit(
                                id = "old",
                                name = "白衣",
                                wardrobePrompt = "旧白衣",
                                referenceImagePath = shenInactive.absolutePath
                            )
                        ),
                        pinnedSeed = 888L,
                        locked = true
                    )
                )
            )
        )
        val characters = listOf(
            CharacterAsset(
                id = "char_shen",
                projectId = projectId,
                name = "沈砚",
                roleTag = "男主",
                appearancePrompt = "冷峻青年",
                wardrobePrompt = "基础长衫",
                referenceImageUrl = baseImage.absolutePath
            )
        )
        val ctx = ComicGenerationPipeline.buildCreationContextMaps(
            characters = characters,
            scenes = emptyList(),
            selectedCharacterNames = listOf("沈砚")
        )
        val store = ComicBookStore(root)
        val seenSeeds = mutableListOf<Long?>()
        val seenRefs = mutableListOf<List<String>>()
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            seededGenerator = PanelImageGenerator { draft, _, refs, out, seed ->
                assertTrue(draft.visualPrompt.contains("第1张图用于角色「沈砚」"))
                seenSeeds += seed
                seenRefs += refs
                Result.success(writeRegressionPng(out, 64, 48) { x, y -> ((seed ?: 1).toInt() shl 16) or (x shl 8) or y })
            },
            referenceImageUploader = { file -> "https://cdn.example.invalid/${file.name}" }
        )

        fun addChapter(chapterId: String) {
            saveChapter(
                store = store,
                projectId = projectId,
                chapterId = chapterId,
                selectedCharacterNames = listOf("沈砚"),
                seed = 41L,
                panels = listOf(
                    ComicPanel(
                        id = "panel_$chapterId",
                        panelIndex = 0,
                        visualPrompt = "沈砚持剑",
                        characterNames = listOf("沈砚"),
                        imagePath = baseImage.absolutePath,
                        status = ComicPanelStatus.READY,
                        usedRemote = true
                    )
                )
            )
        }

        addChapter("ch_unchecked")
        val unchecked = pipeline.generatePanelCandidates(
            projectId = projectId,
            chapterId = "ch_unchecked",
            panelId = "panel_ch_unchecked",
            candidateCount = 3,
            characterPortraitMap = ctx.characterPortraitMap,
            sceneReferenceMap = ctx.sceneReferenceMap,
            characterAppearanceAnchors = ctx.characterAppearanceAnchors
        )
        assertEquals(
            listOf(888L + 97L, 888L + 194L, 888L + 291L),
            seenSeeds.mapNotNull { it }.sorted()
        )
        assertEquals(
            listOf("https://cdn.example.invalid/${shenActive.name}"),
            seenRefs.first()
        )
        assertFalse(seenRefs.first().contains("https://cdn.example.invalid/${shenInactive.name}"))
        val uncheckedCandidates = unchecked.panels.single().candidates
        assertEquals(3, uncheckedCandidates.size)
        assertEquals(3, uncheckedCandidates.map { it.id }.distinct().size)
        assertTrue(uncheckedCandidates.all { it.qualityStatus == ComicQualityStatus.NOT_CHECKED })
        assertTrue(uncheckedCandidates.all { it.qualityScore == 0 })
        assertTrue(uncheckedCandidates.all { it.summary == "未评分（未启用质量检查）" })
        assertTrue(uncheckedCandidates.all {
            comicCandidateQualityLabel(it.qualityStatus, it.qualityScore) == "未评分 · 未启用视觉质量检查"
        })

        addChapter("ch_local")
        val local = pipeline.generatePanelCandidates(
            projectId = projectId,
            chapterId = "ch_local",
            panelId = "panel_ch_local",
            candidateCount = 3,
            characterPortraitMap = ctx.characterPortraitMap,
            sceneReferenceMap = ctx.sceneReferenceMap,
            characterAppearanceAnchors = ctx.characterAppearanceAnchors,
            qualityGate = ComicQualityGate()
        )
        val localCandidates = local.panels.single().candidates
        assertTrue(localCandidates.all { it.qualityStatus == ComicQualityStatus.LOCAL_ONLY })
        assertTrue(localCandidates.all { it.qualityScore == 80 })
        assertTrue(localCandidates.all { it.summary == "仅本地图片检查，未启用视觉模型抽检" })
        assertTrue(localCandidates.all {
            comicCandidateQualityLabel(it.qualityStatus, it.qualityScore) ==
                "来源：本地基础检查 · 80 分（未启用视觉模型）"
        })

        addChapter("ch_vision_error")
        val visionError = pipeline.generatePanelCandidates(
            projectId = projectId,
            chapterId = "ch_vision_error",
            panelId = "panel_ch_vision_error",
            candidateCount = 3,
            characterPortraitMap = ctx.characterPortraitMap,
            sceneReferenceMap = ctx.sceneReferenceMap,
            characterAppearanceAnchors = ctx.characterAppearanceAnchors,
            qualityGate = ComicQualityGate(),
            qualityLlmProfile = regressionVisionProfile(),
            qualityApiKey = "test-key"
        )
        val errorCandidates = visionError.panels.single().candidates
        assertTrue(errorCandidates.all { it.qualityStatus == ComicQualityStatus.VISION_ERROR })
        assertTrue(errorCandidates.all { it.qualityScore == 0 })
        assertTrue(errorCandidates.all { it.summary == "缺少视觉后端或 API Key，无法执行视觉审核" })
        assertTrue(errorCandidates.all {
            comicCandidateQualityLabel(it.qualityStatus, it.qualityScore) ==
                "来源：视觉模型 · 质检异常 · 未评分"
        })

        addChapter("ch_vision_pass")
        val fakeBackend = object : AgentLlmBackend {
            override suspend fun completeWithTools(
                profile: AgentModelProfile,
                apiKey: String,
                messages: List<AgentLlmMessage>,
                tools: List<AgentToolSpec>
            ): AgentLlmTurnResult = throw UnsupportedOperationException("unused")

            override suspend fun inspectImageWithVision(
                profile: AgentModelProfile,
                apiKey: String,
                imageFile: File,
                expectedDescription: String
            ): VisionInspectionResult = VisionInspectionResult(
                passed = true,
                score = 92,
                summary = "构图干净，人物一致"
            )
        }
        val visionPassed = pipeline.generatePanelCandidates(
            projectId = projectId,
            chapterId = "ch_vision_pass",
            panelId = "panel_ch_vision_pass",
            candidateCount = 2,
            characterPortraitMap = ctx.characterPortraitMap,
            sceneReferenceMap = ctx.sceneReferenceMap,
            characterAppearanceAnchors = ctx.characterAppearanceAnchors,
            qualityGate = ComicQualityGate(fakeBackend),
            qualityLlmProfile = regressionVisionProfile(),
            qualityApiKey = "test-key"
        )
        val passedCandidates = visionPassed.panels.single().candidates
        assertEquals(2, passedCandidates.size)
        assertTrue(passedCandidates.all { it.qualityStatus == ComicQualityStatus.VISION_PASSED })
        assertTrue(passedCandidates.all { it.qualityScore == 92 })
        assertTrue(passedCandidates.all { it.summary == "构图干净，人物一致" })
        assertTrue(passedCandidates.all {
            comicCandidateQualityLabel(it.qualityStatus, it.qualityScore) == "来源：视觉模型 · 通过 · 92 分"
        })
        assertTrue(passedCandidates.none {
            comicCandidateQualityLabel(it.qualityStatus, it.qualityScore).contains("AI评分")
        })

        // Verify opt-in earlyStopScore stops right after candidate #1 when vision score meets target
        addChapter("ch_early_stop")
        val seedsBeforeEarlyStop = seenSeeds.size
        val earlyStopped = pipeline.generatePanelCandidates(
            projectId = projectId,
            chapterId = "ch_early_stop",
            panelId = "panel_ch_early_stop",
            candidateCount = 3,
            characterPortraitMap = ctx.characterPortraitMap,
            sceneReferenceMap = ctx.sceneReferenceMap,
            characterAppearanceAnchors = ctx.characterAppearanceAnchors,
            qualityGate = ComicQualityGate(fakeBackend),
            qualityLlmProfile = regressionVisionProfile(),
            qualityApiKey = "test-key",
            earlyStopScore = 90
        )
        assertEquals("早停阈值命中后应仅保存 1 张候选图", 1, earlyStopped.panels.single().candidates.size)
        assertEquals("早停阈值命中后不应继续调用剩余 2 次生图", 1, seenSeeds.size - seedsBeforeEarlyStop)
        assertEquals(Pair(1024, 1536), resolveInpaintMaskDimensions(sourceWidth = 1080, aspectRatio = 1024f / 1536f))
        assertEquals(Pair(768, 1365), resolveInpaintMaskDimensions(sourceWidth = 0, aspectRatio = 9f / 16f))
        assertEquals(Pair(512, 512), resolveInpaintMaskDimensions(sourceWidth = 320, aspectRatio = 1f))
        val tallMask = resolveInpaintMaskDimensions(sourceWidth = 1024, aspectRatio = 9f / 21f)
        assertTrue("超长图蒙版高不得超过 2048: $tallMask", tallMask.second <= 2048)
    }

    @Test
    fun maskCompositorAlignsCoordinatesPreservesOutsidePixelsAndRejectsCorruptMasks() {
        val original = pngFile("comp_orig.png") { _, _ -> REGRESSION_RED }
            .let { writeRegressionPng(it, 8, 8) { _, _ -> REGRESSION_RED } }
        val generated = writeRegressionPng(
            File(tempFolder.root, "comp_gen.png"), 4, 4
        ) { _, _ -> REGRESSION_GREEN }
        val mask = writeRegressionPng(
            File(tempFolder.root, "comp_mask.png"), 4, 4
        ) { x, y -> if (x < 2 && y < 2) REGRESSION_WHITE else REGRESSION_BLACK }

        assertEquals(0.25f, ComicRegionMaskCompositor.maskSelectionRatio(mask) ?: -1f, 0.001f)
        val output = File(tempFolder.root, "comp_out.png")
        val result = ComicRegionMaskCompositor.composite(original, generated, mask, output)
        assertTrue(result.applied)
        assertTrue(result.outsideMaskPreserved)
        assertFalse(result.fullFrameRefinement)
        assertEquals(0.25f, result.maskedPixelRatio, 0.001f)
        val pixels = readRegressionPng(output)
        assertEquals(8, pixels.width)
        assertEquals(8, pixels.height)
        assertEquals(REGRESSION_GREEN, pixels.pixel(0, 0))
        assertEquals(REGRESSION_GREEN, pixels.pixel(3, 3))
        assertEquals(REGRESSION_RED, pixels.pixel(4, 0))
        assertEquals(REGRESSION_RED, pixels.pixel(0, 4))
        assertEquals(REGRESSION_RED, pixels.pixel(7, 7))

        val emptyMask = writeRegressionPng(
            File(tempFolder.root, "comp_empty_mask.png"), 4, 4
        ) { _, _ -> REGRESSION_BLACK }
        assertEquals(0f, ComicRegionMaskCompositor.maskSelectionRatio(emptyMask) ?: -1f, 0.0001f)
        val emptyOut = File(tempFolder.root, "comp_empty_out.png")
        val fullFrame = ComicRegionMaskCompositor.composite(original, generated, emptyMask, emptyOut)
        assertFalse(fullFrame.applied)
        assertFalse(fullFrame.outsideMaskPreserved)
        assertTrue(fullFrame.fullFrameRefinement)
        assertFalse(emptyOut.exists())

        val corrupt = File(tempFolder.root, "comp_corrupt.png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        }
        assertNull(ComicRegionMaskCompositor.maskSelectionRatio(corrupt))
        val corruptResult = ComicRegionMaskCompositor.composite(original, generated, corrupt, File(tempFolder.root, "comp_corrupt_out.png"))
        assertFalse(corruptResult.applied)
        assertFalse(corruptResult.outsideMaskPreserved)
        assertFalse(corruptResult.fullFrameRefinement)
        assertTrue(corruptResult.reason.isNotBlank())
        assertNull(ComicRegionMaskCompositor.prepareOpenAiMask(original, corrupt, File(tempFolder.root, "comp_bad_prepared.png")))

        val prepared = File(tempFolder.root, "comp_prepared_openai_mask.png")
        assertNotNull(ComicRegionMaskCompositor.prepareOpenAiMask(original, mask, prepared))
        val preparedPixels = readRegressionPng(prepared)
        assertEquals(8, preparedPixels.width)
        assertEquals(8, preparedPixels.height)
        assertEquals(0, (preparedPixels.pixel(1, 1) ushr 24) and 0xFF)
        assertEquals(0, (preparedPixels.pixel(3, 3) ushr 24) and 0xFF)
        assertEquals(0xFF, (preparedPixels.pixel(4, 0) ushr 24) and 0xFF)
        assertEquals(0xFF, (preparedPixels.pixel(7, 7) ushr 24) and 0xFF)

        val reference = File(tempFolder.root, "comp_reference.png")
        assertNull(ComicRegionMaskCompositor.prepareReferenceMask(original, corrupt, reference))
        assertNotNull(ComicRegionMaskCompositor.prepareReferenceMask(original, mask, reference))
        val referencePixels = readRegressionPng(reference)
        assertEquals(8, referencePixels.width)
        assertEquals(8, referencePixels.height)
        assertEquals(REGRESSION_WHITE, referencePixels.pixel(3, 3))
        assertEquals(REGRESSION_BLACK, referencePixels.pixel(4, 0))
        assertEquals(REGRESSION_BLACK, referencePixels.pixel(0, 4))
    }

    @Test
    fun referenceMaskPreservesPixelsAcrossPngChunks() {
        val random = java.util.Random(42L)
        val source = writeRegressionPng(tempFolder.newFile("noise.png"), 512, 512) { _, _ ->
            if (random.nextBoolean()) REGRESSION_WHITE else REGRESSION_BLACK
        }
        val output = tempFolder.newFile("normalized.png")
        assertNotNull(ComicRegionMaskCompositor.prepareReferenceMask(source, source, output))
        assertTrue(output.length() > 16 * 1024)
        assertTrue(readRegressionPng(source).pixels.contentEquals(readRegressionPng(output).pixels))
    }

    @Test
    fun pipelineRegionEditReportsCompositedResultAndFailurePreservesOldImage() = runBlocking {
        val projectId = "proj_region_pipeline"
        val root = tempFolder.root
        val shenActive = pngFile("region_shen_active.png") { _, _ -> REGRESSION_GREEN }
        val shenInactive = pngFile("region_shen_inactive.png") { _, _ -> REGRESSION_BLUE }
        val original = writeRegressionPng(
            File(tempFolder.root, "region_original.png"), 16, 16
        ) { _, _ -> REGRESSION_RED }
        val mask = writeRegressionPng(
            File(tempFolder.root, "region_mask.png"), 4, 4
        ) { x, y -> if (x < 2 && y < 2) REGRESSION_WHITE else REGRESSION_BLACK }
        val generated = writeRegressionPng(
            File(tempFolder.root, "region_generated.png"), 16, 16
        ) { _, _ -> REGRESSION_GREEN }

        ComicBibleStore(root).saveBible(
            ComicBibleState(
                projectId = projectId,
                seriesSeed = 777L,
                characters = listOf(
                    ComicCharacterBibleEntry(
                        characterName = "沈砚",
                        hairSpec = "黑色碎发",
                        activeOutfitId = "current",
                        outfits = listOf(
                            ComicCharacterOutfit(
                                id = "current",
                                name = "玄衣",
                                wardrobePrompt = "破损玄色风衣",
                                referenceImagePath = shenActive.absolutePath
                            ),
                            ComicCharacterOutfit(
                                id = "old",
                                name = "白衣",
                                wardrobePrompt = "干净白衣",
                                referenceImagePath = shenInactive.absolutePath
                            )
                        ),
                        pinnedSeed = 888L,
                        locked = true
                    )
                )
            )
        )
        val store = ComicBookStore(root)
        saveChapter(
            store = store,
            projectId = projectId,
            chapterId = "ch_region_ok",
            selectedCharacterNames = listOf("沈砚"),
            seed = 41L,
            panels = listOf(
                ComicPanel(
                    id = "p_region_ok",
                    panelIndex = 0,
                    visualPrompt = "沈砚持剑站立",
                    characterNames = listOf("沈砚", "林晚"),
                    imagePath = original.absolutePath,
                    status = ComicPanelStatus.READY,
                    usedRemote = true,
                    revision = 1
                )
            )
        )

        val seenRefs = mutableListOf<List<String>>()
        val seenSeeds = mutableListOf<Long?>()
        val seenPrompts = mutableListOf<String>()
        val uploaded = mutableListOf<File>()
        val okPipeline = ComicGenerationPipeline(
            comicStore = store,
            seededGenerator = PanelImageGenerator { panel, _, refs, out, seed ->
                seenRefs += refs
                seenSeeds += seed
                seenPrompts += panel.visualPrompt
                Result.success(generated.copyTo(out, overwrite = true))
            },
            referenceImageUploader = { file ->
                uploaded += file
                if (uploaded.size == 2) {
                    val pixels = readRegressionPng(file)
                    assertEquals(16, pixels.width)
                    assertEquals(16, pixels.height)
                    assertEquals(REGRESSION_WHITE, pixels.pixel(7, 7))
                    assertEquals(REGRESSION_BLACK, pixels.pixel(8, 7))
                }
                "https://cdn.example.invalid/${file.name}"
            }
        )
        var okReport: ComicRegionEditReport? = null
        val edited = okPipeline.generatePanelRegionEdit(
            projectId = projectId,
            chapterId = "ch_region_ok",
            panelId = "p_region_ok",
            editInstruction = "修正左上角手部",
            maskPngFile = mask,
            maskCoverageDescription = "左上角",
            seed = null,
            onRegionEditResolved = { okReport = it }
        )
        val editedPanel = edited.panels.single()
        assertNotEquals(original.absolutePath, editedPanel.imagePath)
        assertEquals(2, editedPanel.revision)
        assertEquals(ComicPanelStatus.READY, editedPanel.status)
        assertTrue(editedPanel.historyImagePaths.contains(original.absolutePath))
        assertEquals(888L, seenSeeds.single())
        assertEquals(original, uploaded.first())
        assertNotEquals(mask, uploaded[1])
        assertFalse(uploaded[1].exists())
        assertEquals(uploaded.take(2).map { "https://cdn.example.invalid/${it.name}" }, seenRefs.single().take(2))
        assertTrue(seenRefs.single().contains("https://cdn.example.invalid/${shenActive.name}"))
        assertFalse(seenRefs.single().contains("https://cdn.example.invalid/${shenInactive.name}"))
        assertTrue(seenPrompts.single().contains("修正左上角手部"))
        assertTrue(seenPrompts.single().contains("第1张图用于局部重绘原图"))
        assertTrue(seenPrompts.single().contains("第2张图用于蒙版"))
        assertTrue(seenPrompts.single().contains("第3张图用于角色「沈砚」"))
        val report = checkNotNull(okReport)
        assertTrue(report.succeeded)
        assertEquals(ComicRegionEditMode.REFERENCE_REDRAW, report.mode)
        assertFalse(report.maskNativeSupported)
        assertTrue(report.compositeApplied)
        assertTrue(report.outsideMaskPreserved)
        assertFalse(report.fullFrameRefinement)
        assertEquals(0.25f, report.maskedPixelRatio, 0.01f)
        assertTrue(report.message.isNotBlank())
        val editedPixels = readRegressionPng(File(editedPanel.imagePath))
        assertEquals(REGRESSION_GREEN, editedPixels.pixel(1, 1))
        assertEquals(REGRESSION_GREEN, editedPixels.pixel(7, 7))
        assertEquals(REGRESSION_RED, editedPixels.pixel(8, 8))
        assertEquals(REGRESSION_RED, editedPixels.pixel(15, 15))

        val failProjectId = "proj_region_pipeline_fail"
        val oldImage = writeRegressionPng(
            File(tempFolder.root, "region_old_fail.png"), 16, 16
        ) { _, _ -> REGRESSION_BLUE }
        saveChapter(
            store = store,
            projectId = failProjectId,
            chapterId = "ch_region_fail",
            selectedCharacterNames = null,
            seed = 55L,
            panels = listOf(
                ComicPanel(
                    id = "p_region_fail",
                    panelIndex = 0,
                    visualPrompt = "原始提示词",
                    imagePath = oldImage.absolutePath,
                    status = ComicPanelStatus.READY,
                    usedRemote = true,
                    revision = 3,
                    seed = 777L
                )
            )
        )
        val failPipeline = ComicGenerationPipeline(
            comicStore = store,
            seededGenerator = PanelImageGenerator { _, _, _, _, _ ->
                Result.failure(IOException("模拟局部重绘失败"))
            }
        )
        var failReport: ComicRegionEditReport? = null
        val failedChapter = failPipeline.generatePanelRegionEdit(
            projectId = failProjectId,
            chapterId = "ch_region_fail",
            panelId = "p_region_fail",
            editInstruction = "修复面部",
            maskPngFile = mask,
            maskCoverageDescription = "左上角",
            seed = null,
            onRegionEditResolved = { failReport = it }
        )
        val failedPanel = failedChapter.panels.single()
        assertEquals(oldImage.absolutePath, failedPanel.imagePath)
        assertEquals(3, failedPanel.revision)
        assertEquals(777L, failedPanel.seed)
        assertEquals("原始提示词", failedPanel.visualPrompt)
        assertEquals(ComicPanelStatus.READY, failedPanel.status)
        assertTrue(failedPanel.failureReason.contains("模拟局部重绘失败"))
        val reportAfterFail = checkNotNull(failReport)
        assertFalse(reportAfterFail.succeeded)
        assertFalse(reportAfterFail.compositeApplied)
        assertFalse(reportAfterFail.outsideMaskPreserved)
        assertTrue(reportAfterFail.message.contains("模拟局部重绘失败"))
        assertTrue(oldImage.isFile)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicRegionEditServiceRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var support: HttpAdapterSupport

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        support = HttpAdapterSupport(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun config(apiKey: String = "sk-region-test"): ImageModelConfig = ImageModelConfig(
        providerType = ImageProviderType.OPENAI_COMPAT,
        baseUrl = server.url("/api/v3").toString(),
        modelName = "flux-edit",
        apiKey = apiKey,
        size = "720x1280"
    )

    private fun regionFixtures(prefix: String): Triple<File, File, String> {
        val original = writeRegressionPng(
            File(tempFolder.root, "${prefix}_original.png"), 16, 16
        ) { _, _ -> REGRESSION_RED }
        val mask = writeRegressionPng(
            File(tempFolder.root, "${prefix}_mask.png"), 16, 16
        ) { x, y -> if (x < 8 && y < 8) REGRESSION_WHITE else REGRESSION_BLACK }
        val generatedBytes = buildRegressionPngBytes(16, 16) { _, _ -> REGRESSION_GREEN }
        val generatedB64 = Base64.getEncoder().encodeToString(generatedBytes)
        return Triple(original, mask, generatedB64)
    }

    @Test
    fun editPanelRegionSendsMaskNativeMultipartAndCompositesOutsidePixels() = runBlocking {
        val (original, mask, generatedB64) = regionFixtures("native")
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"b64_json":"$generatedB64"}]}""")
        )
        val service = ImageGenerationService(support, tempFolder.newFolder("native_out"))
        val result = service.editPanelRegion(
            config = config(),
            originalReferenceUrl = "https://img.example.invalid/original.png",
            maskReferenceUrl = null,
            editInstruction = "修复左上角手部",
            outputName = "native_edit",
            aspectRatio = "16:9",
            seed = 777L,
            negativePrompt = "watermark",
            originalImageFile = original,
            maskImageFile = mask
        )

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v3/images/edits", request.path)
        assertEquals("Bearer sk-region-test", request.getHeader("Authorization"))
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("name=\"model\""))
        assertTrue(body.contains("flux-edit"))
        assertTrue(body.contains("name=\"prompt\""))
        assertTrue(body.contains("修复左上角手部"))
        assertTrue(body.contains("name=\"size\""))
        assertTrue(body.contains("1280x720"))
        assertTrue(body.contains("name=\"seed\""))
        assertTrue(body.contains("777"))
        assertTrue(body.contains("name=\"image\""))
        assertTrue(body.contains("name=\"mask\""))

        assertEquals("MASK_NATIVE", result.editMode)
        assertTrue(result.usedRemote)
        assertTrue(result.maskApplied)
        assertTrue(result.compositeApplied)
        assertTrue(result.outsideMaskPreserved)
        assertFalse(result.fullFrameRefinement)
        assertTrue(result.editNotice.contains("蒙版原生编辑"))
        assertTrue(result.localFile.isFile)
        val out = readRegressionPng(result.localFile)
        assertEquals(REGRESSION_GREEN, out.pixel(1, 1))
        assertEquals(REGRESSION_GREEN, out.pixel(7, 7))
        assertEquals(REGRESSION_RED, out.pixel(8, 8))
        assertEquals(REGRESSION_RED, out.pixel(15, 15))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun seedream55NativeEditSendsValidPortraitDimensions() = runBlocking {
        val (original, mask, generatedB64) = regionFixtures("seedream_native")
        server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$generatedB64"}]}"""))
        val service = ImageGenerationService(support, tempFolder.newFolder("seedream_native_out"))
        val result = service.editPanelRegion(
            config = config().copy(modelName = "doubao-seedream-5-5-261028", size = "768x1024"),
            originalReferenceUrl = "https://img.example.invalid/original.png",
            maskReferenceUrl = null,
            editInstruction = "修复左上角手部",
            outputName = "seedream_native_edit",
            aspectRatio = "3:4",
            originalImageFile = original,
            maskImageFile = mask
        )
        val request = server.takeRequest()
        assertEquals("/api/v3/images/edits", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("960x1280"))
        assertFalse(body.contains("768x1024"))
        assertEquals("MASK_NATIVE", result.editMode)
        assertTrue(result.outsideMaskPreserved)
        assertEquals(REGRESSION_RED, readRegressionPng(result.localFile).pixel(15, 15))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun editPanelRegionFallsBackToReferenceRedrawWhenNativeEndpointIsUnsupported() = runBlocking {
        val (original, mask, generatedB64) = regionFixtures("fallback")
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"message":"unknown endpoint"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"b64_json":"$generatedB64"}]}""")
        )
        val service = ImageGenerationService(support, tempFolder.newFolder("fallback_out"))
        val result = service.editPanelRegion(
            config = config(),
            originalReferenceUrl = "https://img.example.invalid/original.png",
            maskReferenceUrl = "https://img.example.invalid/mask.png",
            editInstruction = "替换背景灯光",
            outputName = "fallback_edit",
            aspectRatio = "16:9",
            seed = 555L,
            originalImageFile = original,
            maskImageFile = mask,
            referenceImageUrls = listOf("https://img.example.invalid/character.png")
        )

        val editRequest = server.takeRequest()
        assertEquals("/api/v3/images/edits", editRequest.path)
        val generationRequest = server.takeRequest()
        assertEquals("/api/v3/images/generations", generationRequest.path)
        val generationBody = generationRequest.body.readUtf8()
        assertTrue(generationBody.contains("\"size\":\"1280x720\""))
        assertTrue(generationBody.contains("\"seed\":555"))
        assertTrue(generationBody.contains("https://img.example.invalid/original.png"))
        assertTrue(generationBody.contains("https://img.example.invalid/mask.png"))
        assertTrue(generationBody.contains("Edit only the white area"))
        assertTrue(generationBody.contains("preserve the black area"))
        assertTrue(generationBody.contains("https://img.example.invalid/character.png"))

        assertEquals("REFERENCE_REDRAW", result.editMode)
        assertFalse(result.maskApplied)
        assertTrue(result.compositeApplied)
        assertTrue(result.outsideMaskPreserved)
        assertFalse(result.fullFrameRefinement)
        assertTrue(result.editNotice.contains("蒙版原生编辑不可用，已回退参考重绘"))
        assertTrue(result.editNotice.contains("本地合成"))
        val out = readRegressionPng(result.localFile)
        assertEquals(REGRESSION_GREEN, out.pixel(1, 1))
        assertEquals(REGRESSION_RED, out.pixel(12, 12))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun editPanelRegionReportsCorruptMaskFallbackHonestlyAndBlocksMissingOriginalRef() = runBlocking {
        val (original, _, generatedB64) = regionFixtures("corrupt")
        val corruptMask = File(tempFolder.root, "corrupt_mask.png").apply {
            writeBytes(byteArrayOf(9, 8, 7, 6, 5))
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"b64_json":"$generatedB64"}]}""")
        )
        val service = ImageGenerationService(support, tempFolder.newFolder("corrupt_out"))
        val result = service.editPanelRegion(
            config = config(),
            originalReferenceUrl = "https://img.example.invalid/original.png",
            maskReferenceUrl = null,
            editInstruction = "修复面部",
            outputName = "corrupt_edit",
            aspectRatio = "16:9",
            seed = 555L,
            originalImageFile = original,
            maskImageFile = corruptMask
        )
        val request = server.takeRequest()
        assertEquals("/api/v3/images/generations", request.path)
        assertEquals("REFERENCE_REDRAW", result.editMode)
        assertFalse(result.maskApplied)
        assertFalse(result.compositeApplied)
        assertFalse(result.outsideMaskPreserved)
        assertTrue(result.editNotice.contains("蒙版无法解码，使用参考图重绘"))
        assertFalse(result.editNotice.contains("已按蒙版在本地合成"))
        assertEquals(1, server.requestCount)

        val beforeMissingRef = server.requestCount
        val thrown = runCatching {
            service.editPanelRegion(
                config = config(),
                originalReferenceUrl = "   ",
                maskReferenceUrl = null,
                editInstruction = "修复面部",
                outputName = "missing_ref_edit",
                aspectRatio = "16:9",
                originalImageFile = original,
                maskImageFile = corruptMask
            )
        }.exceptionOrNull()
        assertTrue("Expected AdapterException for missing original reference", thrown is AdapterException)
        assertTrue(thrown?.message.orEmpty().contains("缺少原图参考地址"))
        assertEquals(beforeMissingRef, server.requestCount)
    }

    @Test
    fun editPanelRegionPropagatesServerFailureWithoutClaimingFallbackSuccess() = runBlocking {
        val (original, mask, _) = regionFixtures("server_error")
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setBody("""{"error":{"message":"upstream failure"}}""")
        )
        val service = ImageGenerationService(support, tempFolder.newFolder("server_error_out"))
        val thrown = runCatching {
            service.editPanelRegion(
                config = config(),
                originalReferenceUrl = "https://img.example.invalid/original.png",
                maskReferenceUrl = null,
                editInstruction = "修复手部",
                outputName = "server_error_edit",
                aspectRatio = "16:9",
                originalImageFile = original,
                maskImageFile = mask
            )
        }.exceptionOrNull()
        assertTrue("Expected AdapterException for HTTP 500", thrown is AdapterException)
        assertEquals(500, (thrown as AdapterException).httpCode)
        assertEquals(1, server.requestCount)
    }
}
