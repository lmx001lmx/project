package com.huangguo.drama.data

import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PromptPresetStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(subDir: String = "presets"): PromptPresetStore {
        val dir = File(tempFolder.root, subDir)
        return PromptPresetStore(dir)
    }

    private fun sampleShotEntity(
        id: String = "shot_1",
        visualPrompt: String = "85mm定焦浅景深，清冷月光轮廓逆光，青灰冷月调，主角在雨夜长廊转身",
        cameraMovementName: String = CameraMovement.PUSH_IN.name,
        scaleName: String = ShotScale.CU.name,
        emotionMood: String = "冷峻克制"
    ): StoryboardShotEntity = StoryboardShotEntity(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 0,
        scaleName = scaleName,
        cameraMovementName = cameraMovementName,
        characterIdsJson = "[]",
        visualPrompt = visualPrompt,
        dialogue = "",
        emotionMood = emotionMood,
        durationSeconds = 5,
        firstFrameUrl = "",
        lastFrameUrl = "",
        providerId = "local_demo",
        modelName = "",
        statusName = ShotStatus.DRAFT.name,
        progressPercent = 0,
        remoteTaskId = "",
        remoteVideoUrl = "",
        localVideoPath = "",
        errorMessage = "",
        updatedAt = 1000L
    )

    @Test
    fun `built-in presets contain at least 12 distinct live-action director templates`() {
        val store = newStore()
        val all = store.listAllPresets()

        assertTrue("Built-in preset count should be >= 12", all.size >= 12)
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertTrue(all.all { it.isBuiltIn })
        assertTrue(all.all { it.name.isNotBlank() && it.lensSpec.isNotBlank() && it.lightingSpec.isNotBlank() })
        assertTrue(all.all { it.colorGradeSpec.isNotBlank() && it.promptSuffix.isNotBlank() })

        val categories = all.map { it.category }.toSet()
        assertTrue(PresetCategory.CINEMA_LIGHTING in categories)
        assertTrue(PresetCategory.CAMERA_GRAMMAR in categories)
        assertTrue(PresetCategory.GENRE_MOOD in categories)
    }

    @Test
    fun `built-in presets are protected against deletion and overwrite`() {
        val store = newStore()
        val builtIn = store.listAllPresets().first()
        val initialCount = store.listAllPresets().size

        assertFalse(store.deleteCustomPreset(builtIn.id))
        assertEquals(initialCount, store.listAllPresets().size)

        try {
            store.saveCustomPreset(builtIn.copy(name = "试图篡改内置预设", isBuiltIn = false))
            fail("Expected IllegalArgumentException when overwriting built-in preset ID")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertEquals(builtIn.name, store.getPresetById(builtIn.id)?.name)
    }

    @Test
    fun `custom preset CRUD persists across store instances`() {
        val dir = File(tempFolder.root, "crud_store")
        val store = PromptPresetStore(dir)
        val builtInCount = store.listAllPresets().size

        // Create
        val created = store.saveCustomPreset(
            PromptPreset(
                id = "",
                name = "  暗夜竹林剑影  ",
                category = PresetCategory.CUSTOM,
                lensSpec = "50mm变形镜头",
                lightingSpec = "青冷月光穿透竹叶",
                colorGradeSpec = "墨绿冷青高对比",
                cameraMovement = CameraMovement.ORBIT,
                promptSuffix = "真人武侠电影质感，风吹竹叶飞舞",
                isBuiltIn = true // 应被强制置为 false
            )
        )
        assertTrue(created.id.isNotBlank())
        assertEquals("暗夜竹林剑影", created.name)
        assertFalse(created.isBuiltIn)
        assertEquals(builtInCount + 1, store.listAllPresets().size)
        assertEquals(1, store.listCustomPresets().size)

        // Update existing custom preset
        val updated = store.saveCustomPreset(
            created.copy(
                name = "暗夜竹林剑影·升级版",
                cameraMovement = CameraMovement.FOLLOW
            )
        )
        assertEquals(created.id, updated.id)
        assertEquals("暗夜竹林剑影·升级版", updated.name)
        assertEquals(CameraMovement.FOLLOW, updated.cameraMovement)
        assertEquals(1, store.listCustomPresets().size)

        // Reload from disk via a fresh store instance
        val reloadedStore = PromptPresetStore(dir)
        val loaded = reloadedStore.getPresetById(created.id)
        assertNotNull(loaded)
        assertEquals("暗夜竹林剑影·升级版", loaded?.name)
        assertEquals(CameraMovement.FOLLOW, loaded?.cameraMovement)
        assertFalse(File(dir, "${PromptPresetStore.PRESETS_FILE_NAME}.tmp").exists())

        // Delete
        assertTrue(reloadedStore.deleteCustomPreset(created.id))
        assertFalse(reloadedStore.deleteCustomPreset(created.id))
        assertEquals(0, reloadedStore.listCustomPresets().size)
        assertEquals(builtInCount, reloadedStore.listAllPresets().size)
    }

    @Test
    fun `createPresetFromShot extracts cinematography fields from entity and domain shot`() {
        val store = newStore("from_shot")
        val entity = sampleShotEntity()

        val extracted = store.createPresetFromShot("雨夜长廊预设", entity)
        assertFalse(extracted.isBuiltIn)
        assertEquals(PresetCategory.CUSTOM, extracted.category)
        assertEquals(CameraMovement.PUSH_IN, extracted.cameraMovement)
        assertTrue(extracted.lensSpec.contains("85mm"))
        assertTrue(extracted.lightingSpec.contains("月光"))
        assertTrue(extracted.colorGradeSpec.contains("冷月调"))
        assertTrue(extracted.promptSuffix.contains("雨夜长廊"))
        assertNotNull(store.getPresetById(extracted.id))

        val domainShot = StoryboardShot(
            id = "shot_domain_1",
            episodeId = "ep_1",
            projectId = "proj_1",
            shotIndex = 1,
            scale = ShotScale.WS,
            cameraMovement = CameraMovement.PULL_OUT,
            visualPrompt = "主角独自站在古城墙上远望",
            dialogue = "",
            emotionMood = "苍凉史诗"
        )
        val extractedFromDomain = store.createPresetFromShot("古城墙远景", domainShot)
        assertEquals(CameraMovement.PULL_OUT, extractedFromDomain.cameraMovement)
        assertTrue(extractedFromDomain.lensSpec.contains("全景"))
        assertTrue(extractedFromDomain.colorGradeSpec.contains("苍凉史诗"))
        assertEquals(2, store.listCustomPresets().size)
    }

    @Test
    fun `applyPresetToPrompt deduplicates clauses and is idempotent on repeated application`() {
        val store = newStore("apply_prompt")
        val preset = store.listAllPresets().first { it.id == "builtin_cold_moon_ancient_backlight" }

        val base = "古装女侠立于屋檐之上，ARRI Alexa 50mm f/1.4定焦浅景深"
        val appliedOnce = store.applyPresetToPrompt(base, preset)

        // 原有已存在的镜头规格不应重复出现
        val lensOccurrences = Regex(Regex.escape("ARRI Alexa 50mm f/1.4定焦浅景深"))
            .findAll(appliedOnce)
            .count()
        assertEquals(1, lensOccurrences)
        assertTrue(appliedOnce.contains("清冷月光轮廓逆光"))
        assertTrue(appliedOnce.contains("青灰冷月调"))
        assertTrue(appliedOnce.contains("真人实拍古装电影质感"))

        // 二次重复应用应完全幂等
        val appliedTwice = store.applyPresetToPrompt(appliedOnce, preset)
        assertEquals(appliedOnce, appliedTwice)

        // 空基础提示词直接生成完整预设后缀
        val fromBlank = store.applyPresetToPrompt("   ", preset)
        assertTrue(fromBlank.startsWith("ARRI Alexa 50mm f/1.4定焦浅景深"))
    }

    @Test
    fun `applyPresetToShot updates visualPrompt and cameraMovement while respecting lock flag`() {
        val store = newStore("apply_shot")
        val preset = store.listAllPresets().first { it.id == "builtin_rainy_neon_cyber" }
        val shot = sampleShotEntity(
            visualPrompt = "侦探撑伞穿过霓虹巷口",
            cameraMovementName = CameraMovement.FIXED.name
        )

        // 锁定状态不应修改镜头
        val lockedResult = store.applyPresetToShot(shot, preset, isLocked = true)
        assertEquals(shot, lockedResult)

        // 非锁定状态应更新 visualPrompt 与 cameraMovementName
        val unlockedResult = store.applyPresetToShot(shot, preset, isLocked = false)
        assertEquals(CameraMovement.FOLLOW.name, unlockedResult.cameraMovementName)
        assertTrue(unlockedResult.visualPrompt.contains("侦探撑伞穿过霓虹巷口"))
        assertTrue(unlockedResult.visualPrompt.contains("35mm变形宽银幕电影镜头"))
    }

    @Test
    fun `exportCustomPresetsJson and importCustomPresetsJson round-trip with deduplication and safety`() {
        val sourceStore = newStore("export_source")
        val customA = sourceStore.saveCustomPreset(
            PromptPreset(
                id = "custom_a",
                name = "暗调废土逆光",
                category = PresetCategory.GENRE_MOOD,
                lensSpec = "35mm广角定焦",
                lightingSpec = "沙尘逆光硬影",
                colorGradeSpec = "低饱和黄褐废土调",
                cameraMovement = CameraMovement.PULL_OUT,
                promptSuffix = "真人末世电影质感"
            )
        )
        val customB = sourceStore.saveCustomPreset(
            PromptPreset(
                id = "custom_b",
                name = "冷蓝海底微光",
                category = PresetCategory.CINEMA_LIGHTING,
                lensSpec = "28mm水下广角",
                lightingSpec = "水面折射丁达尔光束",
                colorGradeSpec = "深海幽蓝青色调",
                cameraMovement = CameraMovement.ORBIT,
                promptSuffix = "真人深海写实电影质感"
            )
        )

        val exportedJson = sourceStore.exportCustomPresetsJson()
        // 导出仅包含自定义预设，不包含内置预设
        assertTrue(exportedJson.contains(customA.id))
        assertTrue(exportedJson.contains(customB.id))
        assertFalse(exportedJson.contains("builtin_cold_moon_ancient_backlight"))

        val targetStore = newStore("import_target")
        assertEquals(2, targetStore.importCustomPresetsJson(exportedJson))
        assertEquals(setOf(customA.id, customB.id), targetStore.listCustomPresets().map { it.id }.toSet())

        // 重复导入应全部去重返回 0
        assertEquals(0, targetStore.importCustomPresetsJson(exportedJson))
        assertEquals(2, targetStore.listCustomPresets().size)

        // 损坏 JSON 与内置 ID 冲突应安全跳过
        assertEquals(0, targetStore.importCustomPresetsJson("{ broken json ["))
        val builtInCollisionJson = PromptPresetStore.encodePresetsJson(
            listOf(
                PromptPreset(
                    id = "builtin_cold_moon_ancient_backlight",
                    name = "伪造内置预设",
                    category = PresetCategory.CUSTOM,
                    lensSpec = "x",
                    lightingSpec = "y",
                    colorGradeSpec = "z",
                    promptSuffix = "w"
                )
            )
        )
        assertEquals(0, targetStore.importCustomPresetsJson(builtInCollisionJson))
        assertEquals(2, targetStore.listCustomPresets().size)
    }
}
