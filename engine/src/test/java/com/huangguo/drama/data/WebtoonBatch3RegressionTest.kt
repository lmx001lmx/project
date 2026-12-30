package com.huangguo.drama.data

import com.huangguo.drama.agent.AgentSkillStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPublishPreflightChecker
import com.huangguo.drama.data.remote.modelCompatibleImageSize
import com.huangguo.drama.data.remote.sizedForAspect
import com.huangguo.drama.domain.PacingIssueKind
import com.huangguo.drama.domain.ShotPacingAndVarietyAnalyzer
import com.huangguo.drama.domain.V2PacingFrame
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.ContinuityDeltaEvent
import com.huangguo.drama.domain.model.ContinuityDeltaOp
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.SceneTransitionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WebtoonBatch3RegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sizing_clampsExtremeAspectRatiosInsteadOfThrowing() {
        val agnes = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "agnes-image-2.5-flash"
        )
        val agnesOut = sizedForAspect(agnes, "1200x200", null)
        val (aw, ah) = agnesOut.split('x').map { it.toInt() }
        assertTrue("超长比例应钳制到模型上限 3:1，而非抛错: $agnesOut", aw.toDouble() / ah <= 3.01)
        assertEquals("agnes 宽度应按 16 对齐: $agnesOut", 0, aw % 16)
        assertEquals("agnes 高度应按 16 对齐: $agnesOut", 0, ah % 16)
        assertTrue("agnes 像素面积应不低于下限: $agnesOut", aw.toLong() * ah >= 655_360L)
        assertTrue("agnes 像素面积应不超过上限: $agnesOut", aw.toLong() * ah <= 8_294_400L)

        val seedream = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "doubao-seedream-5-5-261028"
        )
        val seedreamOut = modelCompatibleImageSize(seedream, "4000x100")
        val (sw, sh) = seedreamOut.split('x').map { it.toInt() }
        assertTrue("seedream 超长比例应钳制到 16:1，而非抛错: $seedreamOut", sw.toDouble() / sh <= 16.01)
        assertEquals("seedream 宽度应按 8 对齐: $seedreamOut", 0, sw % 8)
        assertEquals("seedream 高度应按 8 对齐: $seedreamOut", 0, sh % 8)
        assertTrue("seedream 像素面积应落在合法区间: $seedreamOut", sw.toLong() * sh in 921_600L..8_294_400L)
    }

    @Test
    fun pacingV2_flagsWeakEndingHook_andTracksWardrobePerCharacterWithTimeReset() {
        val plainFrames = (1..8).map { i ->
            V2PacingFrame(
                shotIndex = i,
                cameraAngle = "中景",
                scale = "MS",
                sceneKey = "room",
                textCue = "台词$i",
                hasDialogue = true
            )
        }
        val weakKinds = ShotPacingAndVarietyAnalyzer.analyzeV2(plainFrames).issues.map { it.kind }.toSet()
        assertTrue("8 格常规平视收尾应提示 WEAK_ENDING_HOOK: $weakKinds", PacingIssueKind.WEAK_ENDING_HOOK in weakKinds)

        val heroTail = plainFrames.dropLast(1) + plainFrames.last().copy(panelRhythm = "FULL_BLEED_HERO")
        assertFalse(
            "末格为跨屏大格时不应提示 WEAK_ENDING_HOOK",
            ShotPacingAndVarietyAnalyzer.analyzeV2(heroTail).issues.any { it.kind == PacingIssueKind.WEAK_ENDING_HOOK }
        )

        val wardrobeFrames = listOf(
            V2PacingFrame(shotIndex = 1, sceneKey = "room", characterKey = "A", wardrobeState = "NEAT"),
            V2PacingFrame(shotIndex = 2, sceneKey = "room", characterKey = "B", wardrobeState = "OUTERWEAR_REMOVED"),
            V2PacingFrame(shotIndex = 3, sceneKey = "room", characterKey = "A", wardrobeState = "NEAT")
        )
        assertFalse(
            "按角色独立追踪时，A 保持自身基线不应被 B 的高阶着装误报倒挂",
            ShotPacingAndVarietyAnalyzer.analyzeV2(wardrobeFrames).issues
                .any { it.kind == PacingIssueKind.WARDROBE_PROGRESSION_REGRESSION }
        )

        val nextDayFrames = listOf(
            V2PacingFrame(shotIndex = 1, sceneKey = "room", characterKey = "A", wardrobeState = "OUTERWEAR_REMOVED"),
            V2PacingFrame(
                shotIndex = 2,
                sceneKey = "room",
                characterKey = "A",
                wardrobeState = "NEAT",
                textCue = "次日清晨，客厅"
            )
        )
        assertFalse(
            "次日/时间跳跃线索应重置着装进度基线，不误报倒挂",
            ShotPacingAndVarietyAnalyzer.analyzeV2(nextDayFrames).issues
                .any { it.kind == PacingIssueKind.WARDROBE_PROGRESSION_REGRESSION }
        )
    }

    @Test
    fun continuityFold_newerDeltaSupersedesLegacyManual_andCostumeModifierKeepsAnchor() {
        val costumeKey = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c1")
        val legacy = ContinuityEntry(
            id = "legacy_costume",
            projectId = "p1",
            category = ContinuityCategory.COSTUME,
            subjectName = "林渊",
            description = "旧白袍",
            startEpisodeIndex = 1,
            endEpisodeIndex = null,
            isActive = true,
            origin = ContinuityOrigin.MANUAL
        )
        val ep1 = ChapterContinuityEvents(
            projectId = "p1",
            episodeId = "ep_1",
            sourceChapterId = "ch1",
            episodeNumber = 1,
            events = listOf(
                ContinuityDeltaEvent(
                    id = "ev_set",
                    sourceChapterId = "ch1",
                    episodeNumber = 1,
                    shotIndex = 1,
                    op = ContinuityDeltaOp.SET,
                    category = ContinuityV2Category.COSTUME,
                    subjectId = "c1",
                    subjectName = "林渊",
                    visualTag = "黑色风衣",
                    scope = PersistenceScope.ARC,
                    salience = SalienceLevel.HIGH
                ),
                ContinuityDeltaEvent(
                    id = "ev_change",
                    sourceChapterId = "ch1",
                    episodeNumber = 1,
                    shotIndex = 3,
                    op = ContinuityDeltaOp.UPDATE,
                    category = ContinuityV2Category.COSTUME,
                    subjectId = "c1",
                    subjectName = "林渊",
                    visualTag = "衣衫凌乱",
                    scope = PersistenceScope.ARC,
                    salience = SalienceLevel.HIGH
                )
            )
        )
        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p1",
                chapters = listOf(ep1),
                shotsByEpisode = mapOf(
                    1 to (1..3).map { FoldShotMeta("ep_1", 1, it, listOf("c1")) }
                ),
                legacyManualEntries = listOf(legacy),
                characterNameToId = mapOf("林渊" to "c1")
            )
        )
        fun costumeTagAt(shot: Int): String? =
            result.get(1, shot)?.activeStates.orEmpty().firstOrNull { it.slotKey == costumeKey }?.visualTag

        assertEquals("锚点之前旧 MANUAL 仍优先", "旧白袍", costumeTagAt(1))
        val afterChange = costumeTagAt(3).orEmpty()
        assertTrue("新 deltaEvent 之后旧 MANUAL 应让位: $afterChange", afterChange != "旧白袍")
        assertTrue("仅状态修饰的 COSTUME 更新应保留基础服装锚点: $afterChange", afterChange.contains("黑色风衣"))
        assertTrue("仅状态修饰的 COSTUME 更新应合并状态词: $afterChange", afterChange.contains("衣衫凌乱"))
    }

    @Test
    fun continuityFold_sameDayLaterDecaysIntimateResidueToWeakerState() {
        val residueKey = ContinuitySlotKey.build(ContinuityV2Category.INTIMATE_RESIDUE, "c1")
        val ep1 = ChapterContinuityEvents(
            projectId = "p1",
            episodeId = "ep_1",
            sourceChapterId = "ch1",
            episodeNumber = 1,
            events = listOf(
                ContinuityDeltaEvent(
                    id = "ev_residue",
                    sourceChapterId = "ch1",
                    episodeNumber = 1,
                    shotIndex = 1,
                    op = ContinuityDeltaOp.SET,
                    category = ContinuityV2Category.INTIMATE_RESIDUE,
                    subjectId = "c1",
                    subjectName = "林晚",
                    visualTag = "潮红未退",
                    scope = PersistenceScope.DAY,
                    salience = SalienceLevel.HIGH
                )
            )
        )
        val ep2 = ChapterContinuityEvents(
            projectId = "p1",
            episodeId = "ep_2",
            sourceChapterId = "ch2",
            episodeNumber = 2,
            openingTransition = SceneTransitionType.SAME_DAY_LATER
        )
        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p1",
                chapters = listOf(ep1, ep2),
                shotsByEpisode = mapOf(
                    1 to listOf(FoldShotMeta("ep_1", 1, 1, listOf("c1"))),
                    2 to listOf(FoldShotMeta("ep_2", 2, 1, listOf("c1")))
                )
            )
        )
        val before = result.get(1, 1)?.activeStates.orEmpty().firstOrNull { it.slotKey == residueKey }?.visualTag
        assertEquals("潮红未退", before)
        val after = result.get(2, 1)?.activeStates.orEmpty().firstOrNull { it.slotKey == residueKey }?.visualTag.orEmpty()
        assertTrue("同日稍后应弱化为余韵淡红而非原样保留: $after", after == "余韵淡红")
    }

    @Test
    fun preflight_warnsOnDuplicateAndGapPanelIndexes() {
        val chapter = ComicChapter(
            id = "ch_gap",
            projectId = "p1",
            chapterNumber = 1,
            title = "编号校验",
            panels = listOf(
                ComicPanel("p1", 0, visualPrompt = "a"),
                ComicPanel("p2", 2, visualPrompt = "b"),
                ComicPanel("p3", 2, visualPrompt = "c")
            )
        )
        val codes = ComicPublishPreflightChecker.checkChapters(listOf(chapter), checkDuplicates = false)
            .map { it.code }
            .toSet()
        assertTrue("重复 panelIndex 应产生 DUPLICATE_PANEL_INDEX 警告: $codes", "DUPLICATE_PANEL_INDEX" in codes)
        assertTrue("panelIndex 缺号应产生 PANEL_INDEX_GAP 警告: $codes", "PANEL_INDEX_GAP" in codes)
    }

    @Test
    fun agentSkillStore_upgradesUntouchedLegacyBuiltInPreservingEnabled_andSkipsEditedSkill() {
        val root = File(tempFolder.root, "skills_batch3_${System.nanoTime()}")
        val store = AgentSkillStore(root)
        store.listSkills()

        // 模拟 v1 旧内置技能文件：缺少 builtin_version 行且用户已关闭该技能。
        val untouchedName = AgentSkillStore.SKILL_CHARACTER_CONSISTENCY_AUDIT
        val untouchedFile = File(File(root, untouchedName), AgentSkillStore.SKILL_FILE_NAME)
        val untouchedRaw = untouchedFile.readText(Charsets.UTF_8)
            .replace(Regex("(?m)^builtin_version:.*\\n"), "")
            .replace(Regex("(?m)^enabled: true$"), "enabled: false")
        untouchedFile.writeText(untouchedRaw, Charsets.UTF_8)

        // 模拟用户编辑过标题的旧内置技能：不应被自动升级覆盖。
        val editedName = AgentSkillStore.SKILL_DUAL_MODEL_ROUTING
        val editedFile = File(File(root, editedName), AgentSkillStore.SKILL_FILE_NAME)
        val editedRaw = editedFile.readText(Charsets.UTF_8)
            .replace(Regex("(?m)^builtin_version:.*\\n"), "")
            .replace(Regex("(?m)^title:.*$"), "title: \"用户自定义标题\"")
        editedFile.writeText(editedRaw, Charsets.UTF_8)

        val reloaded = AgentSkillStore(root)
        val upgraded = reloaded.getSkill(untouchedName)
        assertEquals("未改动的旧内置技能应升级到最新版本", AgentSkillStore.BUILT_IN_SKILL_VERSION, upgraded?.builtinVersion)
        assertEquals("升级应保留用户禁用状态", false, upgraded?.enabled)

        val edited = reloaded.getSkill(editedName)
        assertEquals("用户编辑过的内置技能不应被自动覆盖", "用户自定义标题", edited?.title)
        assertTrue("用户编辑过的内置技能不应被标记为已升级", (edited?.builtinVersion ?: 0) < AgentSkillStore.BUILT_IN_SKILL_VERSION)
    }
}
