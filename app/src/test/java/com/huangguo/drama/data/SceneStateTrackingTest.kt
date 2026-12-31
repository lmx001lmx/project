package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.SceneStateTracker
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.CharacterSceneState
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneStateTrackingTest {

    @Test fun incompleteObservationPreservesUnreportedPlanningFields() {
        val plan = CharacterSceneState("林", currentOutfit = "风衣", mood = "紧张", emotionIntensity = 4, pose = "站立",
            screenSlot = "LEFT", dishevelment = CharacterSceneState.DISHEVELMENT_MESSY)
        val observation = CharacterSceneState("林", dishevelment = "", pose = "坐下", expressionCue = "皱眉")
        val source = ComicPanel(id = "a", panelIndex = 0, sceneName = "车站", characterNames = listOf("林"),
            visualPrompt = "候车", plannedStates = listOf(plan), observedStates = listOf(observation))
        val next = source.copy(id = "b", panelIndex = 1, plannedStates = emptyList(), observedStates = emptyList())
        val result = SceneStateTracker.propagateChapterStates(listOf(source, next))
        assertEquals(plan.copy(pose = "坐下", expressionCue = "皱眉"), result.last().plannedStates.single())
        assertEquals(plan, result.first().plannedStates.single())
        val measured = observation.copy(currentOutfit = "雨衣", emotionIntensity = 1, emotionIntensityReported = true)
        val updated = SceneStateTracker.propagateChapterStates(listOf(source.copy(observedStates = listOf(measured)), next))
            .last().plannedStates.single()
        assertEquals(1, updated.emotionIntensity)
        assertEquals("雨衣", updated.currentOutfit)
        assertEquals(CharacterSceneState.SOURCE_OBSERVED, updated.wardrobeSource)
    }

    @Test
    fun propagateChapterStates_inheritsAndLocksUndressedStateAndResetsOnSceneChange() {
        val panels = listOf(
            ComicPanel(
                id = "p0",
                panelIndex = 0,
                sceneName = "卧室",
                characterNames = listOf("李延宇"),
                visualPrompt = "李延宇坐在床边",
                plannedStates = listOf(
                    CharacterSceneState(
                        characterName = "李延宇",
                        currentOutfit = "白衬衫",
                        dishevelment = CharacterSceneState.DISHEVELMENT_NEAT,
                        mood = "紧张",
                        screenSlot = "LEFT",
                        facing = "RIGHT"
                    )
                )
            ),
            ComicPanel(
                id = "p1",
                panelIndex = 1,
                sceneName = "卧室",
                characterNames = listOf("李延宇"),
                visualPrompt = "他微微低头",
                director = ComicDirectorSnapshot(wardrobeState = "FULLY_UNDRESSED_DRAPED")
            ),
            ComicPanel(
                id = "p2",
                panelIndex = 2,
                sceneName = "卧室",
                characterNames = listOf("李延宇"),
                visualPrompt = "极近景凝望"
            ),
            ComicPanel(
                id = "p3",
                panelIndex = 3,
                sceneName = "客厅",
                characterNames = listOf("李延宇"),
                visualPrompt = "推门站在阳台边"
            )
        )

        val result = SceneStateTracker.propagateChapterStates(panels)

        val p1State = result[1].plannedStates.single()
        assertEquals(CharacterSceneState.DISHEVELMENT_UNDRESSED, p1State.dishevelment)
        assertEquals(CharacterSceneState.SOURCE_EXPLICIT_CHANGE, p1State.wardrobeSource)
        assertEquals("LEFT", p1State.screenSlot)
        assertEquals("RIGHT", p1State.facing)
        assertEquals("紧张", p1State.mood)

        val p2State = result[2].plannedStates.single()
        assertEquals(CharacterSceneState.DISHEVELMENT_UNDRESSED, p2State.dishevelment)
        assertEquals(CharacterSceneState.SOURCE_INHERITED, p2State.wardrobeSource)
        assertEquals(setOf("李延宇"), SceneStateTracker.resolveHeadOnlyCharacters(result[2]))

        val p3State = result[3].plannedStates.single()
        assertEquals(CharacterSceneState.DISHEVELMENT_NEAT, p3State.dishevelment)
        assertEquals("", p3State.screenSlot)
        assertEquals("", p3State.mood)
    }

    @Test
    fun detectStateMismatches_flagsWardrobeExpressionAndSlotDrift() {
        val planned = listOf(
            CharacterSceneState(
                characterName = "李延宇",
                dishevelment = CharacterSceneState.DISHEVELMENT_UNDRESSED,
                mood = "惊悸厌恶",
                screenSlot = "LEFT"
            )
        )
        val observed = listOf(
            CharacterSceneState(
                characterName = "李延宇",
                dishevelment = CharacterSceneState.DISHEVELMENT_NEAT,
                mood = "温柔微笑",
                screenSlot = "RIGHT"
            )
        )
        val mismatches = CharacterSceneState.detectStateMismatches(planned, observed)
        assertEquals(
            listOf(
                "李延宇:WARDROBE_REVERTED",
                "李延宇:EXPRESSION_DRIFT",
                "李延宇:SLOT_FLIPPED"
            ),
            mismatches
        )
    }

    @Test
    fun toCompactPromptPhrase_omitsWardrobeWhenRequested() {
        val state = CharacterSceneState(
            characterName = "李延宇",
            currentOutfit = "白衬衫",
            dishevelment = CharacterSceneState.DISHEVELMENT_UNDRESSED,
            expressionCue = "眉骨紧蹙、瞳孔微颤",
            pose = "仰卧",
            screenSlot = "LEFT",
            facing = "RIGHT"
        )
        val withWardrobe = state.toCompactPromptPhrase(includeWardrobe = true)
        val faceOnly = state.toCompactPromptPhrase(includeWardrobe = false)
        assertTrue(withWardrobe.contains("裸露肩颈由被褥或阴影自然遮挡"))
        assertFalse(faceOnly.contains("裸露肩颈"))
        assertTrue(faceOnly.contains("眉骨紧蹙、瞳孔微颤"))
        assertFalse(faceOnly.contains("180°"))
        assertFalse(faceOnly.contains("Lv."))
    }

    @Test
    fun promptCompiler_skipsConflictingMicroExpressionAndEcuWardrobeDirective() {
        val project = DramaProject(
            id = "p1",
            title = "测试",
            genre = DramaGenre.NOVEL_GENERAL,
            logline = "",
            visualStyle = "韩漫厚涂",
            aspectRatio = "9:16"
        )
        val character = CharacterAsset(
            id = "c1",
            projectId = "p1",
            name = "李延宇",
            roleTag = "主角",
            appearancePrompt = "黑发深瞳",
            wardrobePrompt = "衬衫",
            roleTier = CharacterRoleTier.MAIN
        )
        val shot = StoryboardShot(
            id = "s1",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 0,
            scale = ShotScale.ECU,
            characterIds = listOf("c1"),
            visualPrompt = "极近景特写李延宇紧蹙的眉骨与颤抖的瞳孔，嘴唇干涩微抿",
            dialogue = "",
            emotionMood = "惊悸厌恶"
        )
        val prompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(character),
            wardrobeState = WardrobeDishevelment.FULLY_UNDRESSED_DRAPED,
            microExpression = WebtoonMicroExpression.RESTRAINED_BLUSH,
            compactForCloudNl = true
        )
        assertFalse(prompt.contains(WebtoonMicroExpression.RESTRAINED_BLUSH.promptDirective))
        assertFalse(prompt.contains(WardrobeDishevelment.FULLY_UNDRESSED_DRAPED.promptDirective))
    }

    @Test
    fun sparseObservationIntensitySurvivesAcrossChainedPanelsAlongsideSlotAndPose() {
        val plan = CharacterSceneState(
            "林", currentOutfit = "风衣", mood = "平静", emotionIntensity = 2,
            pose = "站立", screenSlot = "LEFT", facing = "RIGHT"
        )
        val panels = listOf(
            ComicPanel(
                id = "a", panelIndex = 0, sceneName = "车站", characterNames = listOf("林"),
                visualPrompt = "候车", plannedStates = listOf(plan),
                observedStates = listOf(
                    CharacterSceneState("林", mood = "平静", emotionIntensity = 1, emotionIntensityReported = true)
                )
            ),
            ComicPanel(
                id = "b", panelIndex = 1, sceneName = "车站", characterNames = listOf("林"),
                visualPrompt = "转身",
                observedStates = listOf(
                    CharacterSceneState("林", pose = "坐下") // intensity omitted: default 1, reported=false
                )
            ),
            ComicPanel(
                id = "c", panelIndex = 2, sceneName = "车站", characterNames = listOf("林"),
                visualPrompt = "起身"
            )
        )
        val result = SceneStateTracker.propagateChapterStates(panels)
        val cState = result[2].plannedStates.single()
        assertEquals(1, cState.emotionIntensity)
        assertTrue(cState.emotionIntensityReported)
        assertEquals("坐下", cState.pose)
        assertEquals("LEFT", cState.screenSlot)
        assertEquals("RIGHT", cState.facing)
    }

}
