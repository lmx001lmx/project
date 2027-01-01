package com.huangguo.drama.data

import com.huangguo.drama.data.local.ResolvedCharacterVariant
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StateProvenance
import com.huangguo.drama.domain.model.StateProvenanceKind
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonWardrobeStateMachineTest {

    private val project = DramaProject("p1", "暗夜契约", DramaGenre.DOMINEERING_CEO, "都市情感", aspectRatio = "3:4")
    private val scene = SceneAsset("sc1", "p1", "顶层卧室", "现代极简暗光卧室")
    private val hero = CharacterAsset(
        id = "c_hero",
        projectId = "p1",
        name = "沈砚",
        roleTag = "男主",
        appearancePrompt = "黑发冷峻眉眼",
        wardrobePrompt = "黑色高定三件套西装",
        outfitState = "深灰西装与银色领带"
    )
    private val heroine = CharacterAsset(
        id = "c_heroine",
        projectId = "p1",
        name = "苏念",
        roleTag = "女主",
        appearancePrompt = "深棕长卷发",
        wardrobePrompt = "酒红色丝绒晚礼服",
        outfitState = "酒红长裙配珍珠项链"
    )

    @Test
    fun progressionStages_default4AndOptIn7AreMonotonic() {
        val defaultFour = computeWardrobeProgressionStages(4)
        assertEquals(WardrobeDishevelment.TENSION_PROGRESSION, defaultFour)

        val fullStages = computeWardrobeProgressionStages(WardrobeDishevelment.entries.size, includeUndressing = true)
        assertEquals(WardrobeDishevelment.entries.toList(), fullStages)
        assertEquals(WardrobeDishevelment.NEAT, fullStages.first())
        assertEquals(WardrobeDishevelment.FULLY_UNDRESSED, fullStages.last())

        var cur = WardrobeDishevelment.NEAT
        repeat(10) { cur = cur.advanceOneStep() }
        assertEquals(WardrobeDishevelment.FULLY_UNDRESSED, cur)
    }

    @Test
    fun autoTagger_detectsNewUndressingStagesAndRedressCue() {
        val s1 = StoryboardShot("s1", "ep1", "p1", 1, visualPrompt = "他脱下外套甩在沙发上，解开领带", dialogue = "")
        val s2 = StoryboardShot("s2", "ep1", "p1", 2, visualPrompt = "她只剩贴身内搭肩带轻滑半褪", dialogue = "")
        val s3 = StoryboardShot("s3", "ep1", "p1", 3, visualPrompt = "两人全褪隐入柔软被褥遮挡的暗光中", dialogue = "")

        assertEquals(WardrobeDishevelment.OUTERWEAR_REMOVED, ShotDirectionAutoTagger.inferForShot(s1).wardrobeState)
        assertEquals(WardrobeDishevelment.INNERWEAR_HALF_OFF, ShotDirectionAutoTagger.inferForShot(s2).wardrobeState)
        assertEquals(WardrobeDishevelment.FULLY_UNDRESSED_DRAPED, ShotDirectionAutoTagger.inferForShot(s3).wardrobeState)
        assertTrue(ShotDirectionAutoTagger.REDRESS_REGEX.containsMatchIn("他起身穿回衬衫系好领带"))
    }

    @Test
    fun singleCharacterUndressed_suppressesBaseOutfitVariantCostumeTurnaroundAndAddsNegativeLock() {
        val shot = StoryboardShot("s1", "ep1", "p1", 1, characterIds = listOf("c_heroine"), sceneId = "sc1", visualPrompt = "暗光床边回眸", dialogue = "")
        val variant = ResolvedCharacterVariant(
            characterId = "c_heroine",
            activeVariants = emptyList(),
            wardrobeOverride = "璀璨金色亮片礼服",
            appearanceDelta = "",
            preferredImagePath = "",
            preferredImageUrl = ""
        )
        val resolved = ResolvedShotContinuity(
            episodeId = "ep1",
            episodeNumber = 1,
            shotIndex = 1,
            activeStates = listOf(
                ActiveContinuityState(
                    slotKey = "COSTUME|c_heroine|",
                    category = ContinuityV2Category.COSTUME,
                    subjectId = "c_heroine",
                    subjectName = "苏念",
                    visualTag = "酒红色丝绒礼服",
                    scope = PersistenceScope.SCENE,
                    salience = SalienceLevel.HIGH,
                    reviewStatus = ReviewStatus.CONFIRMED,
                    provenance = StateProvenance(StateProvenanceKind.CURRENT_EPISODE_EVENT, 1, 1)
                )
            )
        )

        val compiled = PromptCompiler.compileShotPrompt(
            project = project,
            shot = shot,
            characters = listOf(heroine),
            scene = scene,
            turnaroundCharacterIds = setOf("c_heroine"),
            continuityDirectives = "COSTUME|苏念：酒红色晚礼服\nPROP|苏念：珍珠耳环",
            resolvedCharacterVariants = mapOf("c_heroine" to variant),
            resolvedContinuity = resolved,
            wardrobeState = WardrobeDishevelment.FULLY_UNDRESSED_DRAPED
        )

        assertFalse("基础服饰应被清空", compiled.prompt.contains("酒红色丝绒晚礼服"))
        assertFalse("outfitState 应被清空", compiled.prompt.contains("酒红长裙配珍珠项链"))
        assertFalse("变体服饰覆盖应被清空", compiled.prompt.contains("璀璨金色亮片礼服"))
        assertFalse("V2 COSTUME 应被过滤", compiled.prompt.contains("酒红色丝绒礼服"))
        assertTrue("应包含防穿回锁标记", compiled.prompt.contains("已清空基础服饰锚点"))
        assertTrue("三视图应仅锁定面部与发型", compiled.prompt.contains("不画回已褪去的基础服装"))
        assertTrue("负向词应包含防穿回约束", compiled.negativePrompt.contains("穿回衣服"))

        val keyframe = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(heroine),
            scene = scene,
            resolvedCharacterVariants = mapOf("c_heroine" to variant),
            resolvedContinuity = resolved,
            wardrobeState = WardrobeDishevelment.INNERWEAR_HALF_OFF
        )
        assertFalse(keyframe.contains("璀璨金色亮片礼服"))
        assertFalse(keyframe.contains("酒红色丝绒晚礼服"))
        assertTrue(keyframe.contains("穿回外衣"))
    }

    @Test
    fun asymmetricTwoShot_clearsOnlyUndressedCharacterAndProtectsClothedPartner() {
        val shot = StoryboardShot("s2", "ep1", "p1", 2, characterIds = listOf("c_hero", "c_heroine"), sceneId = "sc1", visualPrompt = "双人近距离对视", dialogue = "")
        val prov = StateProvenance(StateProvenanceKind.CURRENT_EPISODE_EVENT, 1, 1)
        val resolved = ResolvedShotContinuity(
            episodeId = "ep1",
            episodeNumber = 1,
            shotIndex = 2,
            activeStates = listOf(
                ActiveContinuityState("COSTUME|c_hero|", ContinuityV2Category.COSTUME, "c_hero", "沈砚", "", "黑西装外套", null, null, PersistenceScope.SCENE, SalienceLevel.HIGH, ReviewStatus.CONFIRMED, prov),
                ActiveContinuityState("COSTUME|c_heroine|", ContinuityV2Category.COSTUME, "c_heroine", "苏念", "", "红丝绒礼服", null, null, PersistenceScope.SCENE, SalienceLevel.HIGH, ReviewStatus.CONFIRMED, prov)
            )
        )

        val compiled = PromptCompiler.compileShotPrompt(
            project = project,
            shot = shot,
            characters = listOf(hero, heroine),
            scene = scene,
            resolvedContinuity = resolved,
            characterWardrobeStates = mapOf(
                "c_hero" to WardrobeDishevelment.NEAT,
                "c_heroine" to WardrobeDishevelment.FULLY_UNDRESSED_DRAPED
            )
        )

        assertTrue("整洁一方应保留 V2 COSTUME", compiled.prompt.contains("黑西装外套"))
        assertFalse("褪衣一方基础礼服应被清空", compiled.prompt.contains("酒红色丝绒晚礼服"))
        assertFalse("褪衣一方 V2 COSTUME 应被过滤", compiled.prompt.contains("红丝绒礼服"))
        assertFalse("不对称双人镜不应向全局负向词注入“完整西装”", compiled.negativePrompt.contains("完整西装"))

        // 当整洁一方没有 V2 COSTUME 覆盖时，应完整保留其基础 wardrobePrompt
        val withoutV2 = PromptCompiler.compileShotPrompt(
            project = project,
            shot = shot,
            characters = listOf(hero, heroine),
            scene = scene,
            characterWardrobeStates = mapOf(
                "c_hero" to WardrobeDishevelment.NEAT,
                "c_heroine" to WardrobeDishevelment.FULLY_UNDRESSED_DRAPED
            )
        )
        assertTrue("无 V2 覆盖时整洁一方应保留基础西装锚点", withoutV2.prompt.contains("黑色高定三件套西装"))
        assertFalse("褪衣一方基础礼服仍应被清空", withoutV2.prompt.contains("酒红色丝绒晚礼服"))
    }

    @Test
    fun rhythmAuditor_flagsReclothingRegressionExplicitly() {
        val shots = listOf(
            StoryboardShot("s1", "ep1", "p1", 1, characterIds = listOf("c_heroine"), sceneId = "sc1", visualPrompt = "镜1", dialogue = ""),
            StoryboardShot("s2", "ep1", "p1", 2, characterIds = listOf("c_heroine"), sceneId = "sc1", visualPrompt = "镜2", dialogue = "")
        )
        val settings = mapOf(
            "s1" to ShotImageSettings(wardrobeState = WardrobeDishevelment.INNERWEAR_HALF_OFF),
            "s2" to ShotImageSettings(wardrobeState = WardrobeDishevelment.NEAT)
        )
        val report = WebtoonRhythmAuditor.audit(shots, settings)
        val issue = report.issues.firstOrNull { it.kind == WebtoonRhythmIssueKind.WARDROBE_REGRESSION }
        assertTrue(issue != null)
        assertTrue(issue!!.summary.contains("自动穿回穿帮"))
        assertTrue(issue.summary.contains("半褪内搭"))
    }
}
