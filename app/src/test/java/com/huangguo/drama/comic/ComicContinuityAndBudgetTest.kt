package com.huangguo.drama.comic

import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetConfig
import com.huangguo.drama.domain.model.ComfyUiHiresFixConfig
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ComicContinuityAndBudgetTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val validPngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
        0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
        0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
        0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
        0x42, 0x60, 0x82.toByte()
    )

    private fun makePngFile(name: String): File {
        val f = File(tempFolder.root, name)
        f.parentFile?.mkdirs()
        f.writeBytes(validPngBytes)
        return f
    }

    @Test
    fun referenceBudgetDeduplicatesRanksAndPreservesRelativeOrder() {
        val raw = listOf(
            ComicImageBinding.scene("/ref/scene_extra.png", "客栈", isPrimary = false),
            ComicImageBinding.prop("/ref/prop.png", "玄铁剑"),
            ComicImageBinding.character("/ref/hero_extra.png", "林墨", isPrimary = false),
            ComicImageBinding.scene("/ref/scene_main.png", "客栈", isPrimary = true),
            ComicImageBinding.crossChapter("/ref/ch1_tail.png", 1),
            ComicImageBinding("/ref/prev.png", "上一格", ComicReferenceKind.PREVIOUS),
            ComicImageBinding.character("/ref/hero_main.png", "林墨", isPrimary = true),
            ComicImageBinding.style("/ref/style_main.png", isPrimary = true),
            // Duplicate path with higher priority/mandatory flag
            ComicImageBinding.scene("/ref/scene_extra.png", "强制锚点", isPrimary = false).copy(mandatory = true)
        )

        val result = raw.applyReferenceBudget(4)
        // Mandatory (/ref/scene_extra.png) takes 1 slot, leaving 3 slots:
        // primary STYLE > primary CHARACTER > PREVIOUS
        val keptPaths = result.bindings.map { it.path }.distinct()
        assertEquals(4, keptPaths.size)
        // Relative order of kept bindings from original list is preserved!
        assertEquals(
            listOf("/ref/scene_extra.png", "/ref/prev.png", "/ref/hero_main.png", "/ref/style_main.png"),
            keptPaths
        )
        assertTrue(result.droppedBindings.any { it.path == "/ref/ch1_tail.png" })
        assertTrue(result.droppedBindings.any { it.path == "/ref/prop.png" })
        assertTrue(result.droppedBindings.any { it.path == "/ref/scene_main.png" })

        // Limit 0 keeps only mandatory
        val zeroResult = raw.applyReferenceBudget(0)
        assertEquals(listOf("/ref/scene_extra.png"), zeroResult.bindings.map { it.path }.distinct())

        // Cross-chapter outranks prop when budget allows
        val noMandatory = raw.dropLast(1)
        val fiveResult = noMandatory.applyReferenceBudget(5)
        assertTrue(fiveResult.bindings.any { it.path == "/ref/ch1_tail.png" })
        assertTrue(fiveResult.bindings.any { it.path == "/ref/scene_main.png" })
        assertFalse(fiveResult.bindings.any { it.path == "/ref/prop.png" })

        val cast = (1..3).map { ComicImageBinding.character("/$it.png", "角色$it", isPrimary = true) }
        val four = (listOf(raw[1], raw[3]) + cast).applyReferenceBudget(4)
        assertEquals(listOf(raw[3]) + cast, four.bindings)
    }

    @Test
    fun previousChapterHandlesStandardChaptersAndSubEpisodes() {
        fun ch(id: String, num: Int, parent: Int? = null, sub: Int? = null) = ComicChapter(
            id = id,
            projectId = "p1",
            chapterNumber = num,
            parentChapterNumber = parent,
            subEpisodeIndex = sub,
            title = id,
            panels = listOf(ComicPanel(id = "panel_$id", panelIndex = 0, visualPrompt = "test"))
        )

        val chapters = listOf(
            ch("c1", 1),
            ch("c2_1", 2, parent = 2, sub = 1),
            ch("c2_2", 3, parent = 2, sub = 2),
            ch("c3", 4, parent = 3)
        )
        assertNull(ComicContinuity.previousChapter(chapters, "p1", targetParentChapterNumber = 1))
        assertEquals("c1", ComicContinuity.previousChapter(chapters, "p1", targetParentChapterNumber = 2, targetSubEpisodeIndex = 1)?.id)
        assertEquals("c2_1", ComicContinuity.previousChapter(chapters, "p1", targetParentChapterNumber = 2, targetSubEpisodeIndex = 2)?.id)
        assertEquals("c2_2", ComicContinuity.previousChapter(chapters, "p1", targetParentChapterNumber = 3)?.id)
    }

    @Test
    fun buildChapterEndSnapshotTracksStateCarryOverHealingAndManualOverride() {
        val tailPng = makePngFile("ch1_p1.png")
        val invalidRedrawPng = makePngFile("ch1_p2.png")
        val ch1 = ComicChapter(
            id = "ch1",
            projectId = "p1",
            chapterNumber = 1,
            title = "雨夜初战",
            continuityNotes = "林墨左臂负伤退入竹林",
            panels = listOf(
                ComicPanel(
                    id = "p0",
                    panelIndex = 0,
                    sceneName = "古寺庭院",
                    characterNames = listOf("林墨", "苏璃"),
                    visualPrompt = "暴雨中林墨手持青铜剑，左臂受伤流血，愤怒挥斩",
                    imagePath = tailPng.absolutePath,
                    status = ComicPanelStatus.READY,
                    usedRemote = true,
                    needsRedraw = false
                ),
                ComicPanel(
                    id = "p1",
                    panelIndex = 1,
                    sceneName = "古寺庭院",
                    characterNames = listOf("林墨"),
                    visualPrompt = "林墨退入阴影，警惕回望",
                    imagePath = invalidRedrawPng.absolutePath,
                    status = ComicPanelStatus.READY,
                    usedRemote = true,
                    needsRedraw = true
                )
            )
        )
        val bible = ComicBibleState(
            projectId = "p1",
            useCrossChapterReference = true,
            maxReferenceImages = 5,
            characters = listOf(
                ComicCharacterBibleEntry(
                    characterName = "林墨",
                    outfits = listOf(ComicCharacterOutfit(id = "o1", name = "夜行衣", wardrobePrompt = "湿透黑色劲装", scope = "1-3"))
                )
            ),
            props = listOf(ComicProp(name = "青铜剑", prompt = "刻有云纹", scope = "1-3"))
        )

        val snap1 = ComicContinuity.buildChapterEndSnapshot(ch1, bible = bible, nowMs = 1000L)
        assertFalse(snap1.manuallyEdited)
        assertEquals("古寺庭院", snap1.sceneName)
        assertEquals("暴雨", snap1.lightingOrWeather)
        assertEquals("", snap1.anchorPanelId)
        assertEquals("", snap1.anchorImagePath)
        assertEquals("", ComicContinuity.resolveAnchorImagePath(ch1))
        val linmo1 = snap1.characterStates.first { it.characterName == "林墨" }
        assertEquals("夜行衣", linmo1.outfitName)
        assertTrue(linmo1.injuryState.contains("受伤"))
        assertTrue(linmo1.heldItems.contains("青铜剑"))

        // Chapter 2: Lin Mo healed & dropped sword, Su Li absent -> Su Li should carry over if she had state
        val prevWithSuLi = snap1.copy(
            characterStates = snap1.characterStates.map {
                if (it.characterName == "苏璃") it.copy(injuryState = "轻伤") else it
            }
        )
        val ch2 = ComicChapter(
            id = "ch2",
            projectId = "p1",
            chapterNumber = 2,
            title = "休整",
            panels = listOf(
                ComicPanel(
                    id = "p2_0",
                    panelIndex = 0,
                    sceneName = "客栈",
                    characterNames = listOf("林墨"),
                    visualPrompt = "清晨阳光，林墨伤势已愈，放下长剑，神色平静"
                )
            )
        )
        val snap2 = ComicContinuity.buildChapterEndSnapshot(ch2, bible = bible, previousSnapshot = prevWithSuLi, nowMs = 2000L)
        val linmo2 = snap2.characterStates.first { it.characterName == "林墨" }
        assertEquals("", linmo2.injuryState)
        assertFalse(linmo2.heldItems.contains("青铜剑"))
        assertTrue(snap2.characterStates.any { it.characterName == "苏璃" && it.injuryState == "轻伤" })

        // Manually edited snapshot is preserved on auto rebuild
        val manual = snap1.copy(sceneName = "手动指定山洞", manuallyEdited = true,
            anchorImagePath = tailPng.absolutePath, anchorPanelId = "p0")
        val rebuilt = ComicContinuity.buildChapterEndSnapshot(ch1, bible = bible, existing = manual, nowMs = 3000L)
        assertTrue(rebuilt.manuallyEdited)
        assertEquals("手动指定山洞", rebuilt.sceneName)
        assertEquals(tailPng.absolutePath, rebuilt.anchorImagePath)

        // If manual anchor path is broken/missing, auto rebuild refreshes only the anchor
        val brokenAnchorManual = manual.copy(anchorImagePath = "/nonexistent/deleted.png")
        val completed = ch1.copy(panels = ch1.panels.take(1))
        val repaired = ComicContinuity.buildChapterEndSnapshot(completed, bible = bible, existing = brokenAnchorManual, nowMs = 4000L)
        assertTrue(repaired.manuallyEdited)
        assertEquals("手动指定山洞", repaired.sceneName)
        assertEquals(tailPng.absolutePath, repaired.anchorImagePath)
    }

    @Test
    fun referencesForAndScriptAdapterIntegrateCrossChapterSnapshot() {
        val anchorFile = makePngFile("anchor.png")
        val prev = ComicChapter(
            id = "ch1",
            projectId = "p1",
            chapterNumber = 1,
            title = "序章",
            continuityNotes = "准备夜袭",
            panels = listOf(
                ComicPanel(
                    id = "p0",
                    panelIndex = 0,
                    sceneName = "古寺",
                    characterNames = listOf("林墨"),
                    visualPrompt = "雨夜立于屋檐",
                    imagePath = anchorFile.absolutePath,
                    status = ComicPanelStatus.READY,
                    usedRemote = true
                )
            ),
            endSnapshot = ComicChapterEndSnapshot(
                sceneName = "古寺",
                lightingOrWeather = "暴雨",
                characterStates = listOf(
                    ComicCharacterStateSnapshot(
                        characterName = "林墨",
                        outfitName = "破损黑衣",
                        injuryState = "左臂包扎",
                        emotionState = "警觉",
                        heldItems = listOf("青铜剑")
                    )
                ),
                anchorPanelId = "p0",
                anchorImagePath = anchorFile.absolutePath
            )
        )
        val bible = ComicBibleState(projectId = "p1", useCrossChapterReference = true, maxReferenceImages = 4)
        val cur = ComicChapter(
            id = "ch2",
            projectId = "p1",
            chapterNumber = 2,
            title = "续章",
            panels = listOf(
                ComicPanel(id = "c2p0", panelIndex = 0, sceneName = "古寺", characterNames = listOf("林墨"), visualPrompt = "转身"),
                ComicPanel(id = "c2p1", panelIndex = 1, sceneName = "古寺", characterNames = listOf("林墨"), visualPrompt = "前行")
            )
        )

        val openingRefs = bible.referencesFor(cur, cur.panels[0], previousChapter = prev)
        assertTrue(openingRefs.bindings.any { it.kind == ComicReferenceKind.CROSS_CHAPTER && it.path == anchorFile.absolutePath })
        val openingInst = openingRefs.instructions.joinToString("\n")
        assertTrue(openingInst.contains("破损黑衣"))
        assertTrue(openingInst.contains("左臂包扎"))
        assertTrue(openingInst.contains("警觉"))
        assertTrue(openingInst.contains("青铜剑"))

        val secondRefs = bible.referencesFor(cur, cur.panels[1], previousChapter = prev)
        // Cross-chapter anchor image only attaches to panelIndex == 0
        assertFalse(secondRefs.bindings.any { it.kind == ComicReferenceKind.CROSS_CHAPTER })
        val secondInst = secondRefs.instructions.joinToString("\n")
        assertTrue(secondInst.contains("左臂包扎"))
        // Emotion only carries into opening panel
        assertFalse(secondInst.contains("延续情绪[警觉]"))

        val summary = ComicScriptAdapter.summarizePreviousChapterContinuity(prev)
        assertTrue(summary.contains("话末快照["))
        assertTrue(summary.contains("左臂包扎"))
        assertTrue(summary.contains("青铜剑"))
    }

    @Test
    fun storeAutoEndSnapshotSkipsUndoAndSerializationOmitsNull() {
        val store = ComicBookStore(tempFolder.root)
        val ch = ComicChapter(
            id = "ch_snap",
            projectId = "p_snap",
            chapterNumber = 1,
            title = "测试话",
            panels = listOf(ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "开场"))
        )
        // Null snapshot omitted when encodeDefaults = false
        val encodedNull = json.encodeToString(ch)
        assertFalse(encodedNull.contains("endSnapshot"))

        store.saveChapter(ch)
        val snap = ComicChapterEndSnapshot(
            sceneName = "雪山",
            lightingOrWeather = "风雪",
            characterStates = listOf(ComicCharacterStateSnapshot("林墨", injuryState = "擦伤")),
            updatedAtMs = 100L
        )
        val afterManual = store.updateEndSnapshot(ch, snap, manuallyEdited = true)
        assertNotNull(afterManual.endSnapshot)
        assertTrue(afterManual.endSnapshot!!.manuallyEdited)
        assertTrue(store.canUndo("p_snap", "ch_snap"))

        val roundTripped = json.decodeFromString<ComicChapter>(json.encodeToString(afterManual))
        assertEquals("雪山", roundTripped.endSnapshot?.sceneName)
        assertEquals("擦伤", roundTripped.endSnapshot?.characterStates?.firstOrNull()?.injuryState)

        // recordAutoEndSnapshot writes via Task without pushing an undo frame and deduplicates ignoring updatedAtMs
        val chAuto = ComicChapter(
            id = "ch_auto",
            projectId = "p_snap",
            chapterNumber = 2,
            title = "自动快照话",
            panels = listOf(ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "开场"))
        )
        store.saveChapter(chAuto)
        val task = store.beginTask("p_snap", "ch_auto")
        try {
            val updatedByAuto = store.recordAutoEndSnapshot(task, snap.copy(sceneName = "山脚", manuallyEdited = false, updatedAtMs = 200L))
            assertEquals("山脚", updatedByAuto.endSnapshot?.sceneName)
            assertFalse(store.canUndo("p_snap", "ch_auto"))
            val unchanged = store.recordAutoEndSnapshot(task, snap.copy(sceneName = "山脚", manuallyEdited = false, updatedAtMs = 999L))
            assertEquals(updatedByAuto.updatedAtMs, unchanged.updatedAtMs)
        } finally {
            store.finishTask(task)
        }
    }

    @Test
    fun snapshotIsolatesEmotionUpdatesEarlierAppearancesAndDeduplicatesNotes() {
        val prev = ComicChapterEndSnapshot(
            sceneName = "竹林",
            locationNotes = "雨夜追击",
            characterStates = listOf(
                ComicCharacterStateSnapshot("林墨", heldItems = listOf("青铜剑", "玉佩")),
                ComicCharacterStateSnapshot("韩枫", injuryState = "擦伤", emotionState = "愤怒", heldItems = listOf("玉佩", "短刀")),
                ComicCharacterStateSnapshot("苏璃", injuryState = "轻伤", emotionState = "惊恐", heldItems = listOf("折扇"))
            )
        )
        val ch = ComicChapter(
            id = "ch_iso",
            projectId = "p_iso",
            chapterNumber = 2,
            title = "隔离测试",
            continuityNotes = "雨夜追击",
            panels = listOf(
                ComicPanel(
                    id = "p0",
                    panelIndex = 0,
                    sceneName = "竹林",
                    characterNames = listOf("韩枫"),
                    visualPrompt = "韩枫伤势已愈，放下短刀，转身离开"
                ),
                ComicPanel(
                    id = "p1",
                    panelIndex = 1,
                    sceneName = "竹林",
                    characterNames = listOf("林墨"),
                    visualPrompt = "林墨放下长剑，握紧玉佩"
                ),
                ComicPanel(
                    id = "p2",
                    panelIndex = 2,
                    sceneName = "竹林",
                    characterNames = listOf("无名客"),
                    visualPrompt = "无名客惊恐尖叫"
                ),
                ComicPanel(
                    id = "p3",
                    panelIndex = 3,
                    sceneName = "竹林",
                    characterNames = listOf("林墨"),
                    visualPrompt = "林墨安静凝视远方"
                )
            )
        )

        val snap = ComicContinuity.buildChapterEndSnapshot(ch, previousSnapshot = prev, nowMs = 5000L)
        assertEquals("", snap.locationNotes)

        val linmo = snap.characterStates.first { it.characterName == "林墨" }
        assertEquals("", linmo.emotionState)
        assertFalse(linmo.heldItems.contains("青铜剑"))
        assertTrue(linmo.heldItems.contains("玉佩"))

        val hanfeng = snap.characterStates.first { it.characterName == "韩枫" }
        assertEquals("", hanfeng.injuryState)
        assertEquals("", hanfeng.emotionState)
        assertFalse(hanfeng.heldItems.contains("短刀"))
        assertTrue(hanfeng.heldItems.contains("玉佩"))

        val suli = snap.characterStates.first { it.characterName == "苏璃" }
        assertEquals("轻伤", suli.injuryState)
        assertEquals("惊恐", suli.emotionState)
        assertEquals(listOf("折扇"), suli.heldItems)

        // summarizeSnapshot excludes locationNotes that duplicate continuityNotes
        assertFalse(ComicContinuity.summarizeSnapshot(prev, excludeLocationNotes = "雨夜追击").contains("状态备注[雨夜追击]"))
        assertTrue(ComicContinuity.summarizeSnapshot(prev, excludeLocationNotes = "其它").contains("状态备注[雨夜追击]"))

        // snapshotInstructionsForPanel falls back to previousContinuityNotes only when sameScene is true
        val emptyNoteSnap = snap.copy(sceneName = "古寺", locationNotes = "")
        val sameSceneInst = ComicContinuity.snapshotInstructionsForPanel(
            panel = ComicPanel(id = "np0", panelIndex = 0, sceneName = "古寺", visualPrompt = "开场"),
            previousSnapshot = emptyNoteSnap,
            isOpeningPanel = true,
            previousContinuityNotes = "雨夜追击"
        ).joinToString("\n")
        assertTrue(sameSceneInst.contains("雨夜追击"))
        val diffSceneInst = ComicContinuity.snapshotInstructionsForPanel(
            panel = ComicPanel(id = "np1", panelIndex = 0, sceneName = "皇宫", visualPrompt = "开场"),
            previousSnapshot = emptyNoteSnap,
            isOpeningPanel = true,
            previousContinuityNotes = "雨夜追击"
        ).joinToString("\n")
        assertFalse(diffSceneInst.contains("雨夜追击"))
    }

    @Test
    fun recordAutoEndSnapshotPreservesManualContentAndRepairsOnlyBrokenAnchor() {
        val validAnchor = makePngFile("valid_anchor.png")
        val newAnchor = makePngFile("new_anchor.png")
        val store = ComicBookStore(tempFolder.root)
        val ch = ComicChapter(
            id = "ch_manual",
            projectId = "p_manual",
            chapterNumber = 1,
            title = "手动保护",
            panels = listOf(ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "开场"))
        )
        store.saveChapter(ch)
        val manualValid = ComicChapterEndSnapshot(
            sceneName = "手动场景",
            locationNotes = "手动备注",
            characterStates = listOf(ComicCharacterStateSnapshot("林墨", injuryState = "重伤")),
            anchorPanelId = "p0",
            anchorImagePath = validAnchor.absolutePath,
            updatedAtMs = 100L,
            manuallyEdited = true
        )
        store.updateEndSnapshot(ch, manualValid, manuallyEdited = true)

        val task = store.beginTask("p_manual", "ch_manual")
        try {
            val ignored = store.recordAutoEndSnapshot(
                task,
                ComicChapterEndSnapshot(
                    sceneName = "自动覆盖",
                    anchorPanelId = "p1",
                    anchorImagePath = newAnchor.absolutePath,
                    updatedAtMs = 200L
                )
            )
            assertEquals("手动场景", ignored.endSnapshot?.sceneName)
            assertEquals(validAnchor.absolutePath, ignored.endSnapshot?.anchorImagePath)
            assertEquals(100L, ignored.endSnapshot?.updatedAtMs)
        } finally {
            store.finishTask(task)
        }

        // Now break manual anchor and verify empty incoming keeps it unchanged, non-empty repairs only anchor fields
        val cur = store.loadChapter("p_manual", "ch_manual")!!
        val brokenManual = manualValid.copy(anchorImagePath = "/nonexistent/missing.png", updatedAtMs = 150L)
        store.updateEndSnapshot(cur, brokenManual, manuallyEdited = true)
        val task2 = store.beginTask("p_manual", "ch_manual")
        try {
            val stillBroken = store.recordAutoEndSnapshot(
                task2,
                ComicChapterEndSnapshot(sceneName = "自动场景", anchorPanelId = "", anchorImagePath = "", updatedAtMs = 300L)
            )
            assertEquals("手动场景", stillBroken.endSnapshot?.sceneName)
            assertEquals("/nonexistent/missing.png", stillBroken.endSnapshot?.anchorImagePath)

            val repaired = store.recordAutoEndSnapshot(
                task2,
                ComicChapterEndSnapshot(sceneName = "自动场景", anchorPanelId = "p9", anchorImagePath = newAnchor.absolutePath, updatedAtMs = 400L)
            )
            assertEquals(true, repaired.endSnapshot?.manuallyEdited)
            assertEquals("手动场景", repaired.endSnapshot?.sceneName)
            assertEquals("手动备注", repaired.endSnapshot?.locationNotes)
            assertEquals("重伤", repaired.endSnapshot?.characterStates?.firstOrNull()?.injuryState)
            assertEquals("p9", repaired.endSnapshot?.anchorPanelId)
            assertEquals(newAnchor.absolutePath, repaired.endSnapshot?.anchorImagePath)
            assertEquals(400L, repaired.endSnapshot?.updatedAtMs)
        } finally {
            store.finishTask(task2)
        }
    }

    @Test
    fun preflightRedactsInvalidComfyUrlAndFlagsInvalidHiresOrMissingControlNet() = runTest {
        val checker = ProductionPreflightChecker(OkHttpClient())
        val host = ImageHostConfig(mode = ImageHostMode.LITTERBOX_FREE)
        val llm = LlmModelConfig(baseUrl = "https://api.example.com/v1", apiKey = "sk-x", modelName = "m")

        val badUrlReport = checker.runPreflightCheck(
            imageConfig = ImageModelConfig(
                providerType = ImageProviderType.COMFYUI,
                baseUrl = "ftp://user:secret-pass@bad.host/path"
            ),
            imageHostConfig = host,
            llmConfig = llm,
            probeRemote = false
        )
        val badItem = badUrlReport.items.single { it.stage == ProductionPreflightChecker.STAGE_IMAGE }
        assertEquals(PreflightStatus.ERROR, badItem.status)
        assertFalse(badItem.detail.contains("secret-pass"))
        assertFalse(badItem.detail.contains("bad.host"))

        val blankUrlReport = checker.runPreflightCheck(
            imageConfig = ImageModelConfig(providerType = ImageProviderType.COMFYUI, baseUrl = "   "),
            imageHostConfig = host,
            llmConfig = llm,
            probeRemote = false
        )
        assertTrue(blankUrlReport.items.single { it.stage == ProductionPreflightChecker.STAGE_IMAGE }.detail.contains("未填写"))

        val featureReport = checker.runPreflightCheck(
            imageConfig = ImageModelConfig(
                providerType = ImageProviderType.COMFYUI,
                baseUrl = "http://127.0.0.1:8188",
                comfyUi = ComfyUiConfig(
                    controlNet = ComfyUiControlNetConfig(enabled = true, modelName = ""),
                    hiresFix = ComfyUiHiresFixConfig(enabled = true, scale = Float.NaN)
                )
            ),
            imageHostConfig = host,
            llmConfig = llm,
            probeRemote = false
        )
        val featureDetail = featureReport.items.single { it.stage == ProductionPreflightChecker.STAGE_IMAGE }.detail
        assertTrue(featureDetail.contains("ControlNet(缺模型名)"))
        assertTrue(featureDetail.contains("Hires(倍率无效已忽略)"))

        val placeholderWorkflow = """
            {
              "1": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": "m.safetensors"}},
              "2": {"class_type": "CustomCond", "inputs": {"image": "{{controlnet_image}}"}},
              "5": {"class_type": "KSampler", "inputs": {"seed": 1, "steps": 10, "cfg": 6.0}},
              "7": {"class_type": "SaveImage", "inputs": {"filename_prefix": "out"}}
            }
        """.trimIndent()
        val okPlaceholder = checker.runPreflightCheck(
            imageConfig = ImageModelConfig(
                providerType = ImageProviderType.COMFYUI,
                baseUrl = "http://127.0.0.1:8188",
                comfyUi = ComfyUiConfig(
                    workflowJson = placeholderWorkflow,
                    controlNet = ComfyUiControlNetConfig(enabled = true, modelName = "")
                )
            ),
            imageHostConfig = host,
            llmConfig = llm,
            probeRemote = false
        )
        val okDetail = okPlaceholder.items.single { it.stage == ProductionPreflightChecker.STAGE_IMAGE }.detail
        assertFalse(okDetail.contains("ControlNet(缺模型名)"))
        assertTrue(okDetail.contains("ControlNet"))
    }
}
