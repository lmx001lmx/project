package com.huangguo.drama.data

import com.huangguo.drama.data.local.StoryboardShotEntity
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
        scaleName: String = ShotScale.CU.name,
        emotionMood: String = "冷峻克制"
    ): StoryboardShotEntity = StoryboardShotEntity(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 0,
        scaleName = scaleName,
        characterIdsJson = "[]",
        visualPrompt = visualPrompt,
        dialogue = "",
        emotionMood = emotionMood,
        providerId = "local_demo",
        modelName = "",
        statusName = ShotStatus.DRAFT.name,
        progressPercent = 0,
        remoteTaskId = "",
        errorMessage = "",
        updatedAt = 1000L
    )

    @Test
    fun `comic presets come first and preserve existing live action choices`() {
        val store = newStore()
        val all = store.listAllPresets()

        val comics = all.takeWhile { it.id.startsWith("builtin_comic_") }
        assertEquals(3, comics.size)
        assertTrue(all.size - comics.size >= 12)
        comics.forEach { preset ->
            val prompt = store.applyPresetToPrompt("", preset)
            assertFalse(Regex("真人|实拍|电影|\\d+mm|\\d+:\\d+").containsMatchIn(prompt))
            assertEquals(prompt, store.applyPresetToPrompt(prompt, preset))
            val shot = sampleShotEntity(visualPrompt = prompt)
            assertEquals(shot, store.applyPresetToShot(shot, preset))
        }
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
    fun `extracted comic presets keep composition and avoid imposing a photographic style`() {
        val store = newStore()
        val fallback = store.createPresetFromShot("巷口", sampleShotEntity(visualPrompt = "女孩站在巷口", emotionMood = ""))
        val prompt = store.applyPresetToPrompt("", fallback)
        assertTrue(prompt.contains(ShotScale.CU.label))
        assertTrue(prompt.contains("女孩站在巷口"))
        assertFalse(Regex("电影|写实|实拍|\\d+:\\d+").containsMatchIn(prompt))
        val ink = store.createPresetFromShot("黑白", sampleShotEntity(visualPrompt = "右上留白，细密网点，主人公抬头"))
        assertEquals("右上留白", ink.lensSpec)
        assertEquals("细密网点", ink.colorGradeSpec)
        assertEquals("主人公抬头", ink.promptSuffix)
    }

    @Test
    fun `custom category survives storage and export without becoming a drawing instruction`() {
        val store = newStore()
        val saved = store.saveCustomPreset(
            PromptPreset("", "山谷", PresetCategory.CUSTOM, "", "", "", " 远山淡墨 ", customCategoryLabel = "  水墨风景  ")
        )
        assertEquals("水墨风景", newStore().getPresetById(saved.id)?.categoryLabel)
        val target = newStore("import")
        assertEquals(1, target.importCustomPresetsJson(store.exportCustomPresetsJson()))
        val imported = target.listCustomPresets().single()
        assertEquals(saved, imported)
        assertEquals("远山淡墨", target.applyPresetToPrompt("", imported))
    }

    @Test
    fun `legacy custom placeholder is hidden while actual composition survives`() {
        val store = newStore()
        val json = """[{"id":"old","name":"黑白","category":"CUSTOM","lensSpec":"自定义","lightingSpec":"","colorGradeSpec":"","promptSuffix":"黑白线稿"}]"""
        val old = PromptPresetStore.parsePresetsJson(json).single()
        assertEquals(PresetCategory.CUSTOM.label, old.categoryLabel)
        assertEquals("", old.compositionSpec)
        assertEquals("黑白线稿", store.applyPresetToPrompt("", old))
        assertEquals("前景留白，黑白线稿", store.applyPresetToPrompt("", old.copy(lensSpec = "前景留白")))
        assertEquals(1, store.importCustomPresetsJson(json))
        assertEquals("", store.listCustomPresets().single().lensSpec)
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
