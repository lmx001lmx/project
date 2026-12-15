package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CharacterAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAutoCastingEngineTest {

    private fun character(
        id: String,
        name: String,
        roleTag: String,
        voiceStyle: String = "",
        voiceId: String = "zh_male_calm",
        voiceReferencePath: String = "",
        voiceReferenceUrl: String = "",
        appearancePrompt: String = ""
    ) = CharacterAsset(
        id = id,
        projectId = "proj_1",
        name = name,
        roleTag = roleTag,
        appearancePrompt = appearancePrompt,
        wardrobePrompt = "现代都市正装",
        voiceStyle = voiceStyle,
        voiceId = voiceId,
        voiceReferencePath = voiceReferencePath,
        voiceReferenceUrl = voiceReferenceUrl
    )

    @Test
    fun `defaultVoicePool provides at least 8 distinct voice presets`() {
        val pool = VoiceAutoCastingEngine.defaultVoicePool()
        assertTrue(pool.size >= 8)
        assertEquals(pool.size, pool.map { it.first }.distinct().size)
    }

    @Test
    fun `autoCastCharacters assigns distinct voices and speeds for diverse personas`() {
        val characters = listOf(
            character(
                id = "c_hero",
                name = "林夜",
                roleTag = "男主",
                voiceStyle = "清朗青年音"
            ),
            character(
                id = "c_heroine",
                name = "苏清寒",
                roleTag = "女主",
                voiceStyle = "清冷御姐音"
            ),
            character(
                id = "c_villain",
                name = "沈墨",
                roleTag = "反派",
                voiceStyle = "阴鸷低沉"
            ),
            character(
                id = "c_elder",
                name = "玄机子",
                roleTag = "长者师尊",
                voiceStyle = "沧桑厚重"
            ),
            character(
                id = "c_teen",
                name = "小七",
                roleTag = "少年小弟",
                voiceStyle = "元气清脆"
            )
        )

        val result = VoiceAutoCastingEngine.autoCastCharacters(characters)

        assertEquals(5, result.assignedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(5, result.updatedCharacters.size)
        assertEquals(5, result.decisions.size)

        val assignedVoices = result.updatedCharacters.map { it.voiceId }
        assertEquals("每个角色应分配到不重复的音色", 5, assignedVoices.distinct().size)

        val decisionById = result.decisions.associateBy { it.characterId }
        assertEquals("zh_male_youth", decisionById.getValue("c_hero").assignedVoiceId)
        assertEquals(1.0f, decisionById.getValue("c_hero").assignedSpeed, 0.001f)

        assertEquals("zh_female_cold", decisionById.getValue("c_heroine").assignedVoiceId)
        assertEquals(1.0f, decisionById.getValue("c_heroine").assignedSpeed, 0.001f)

        assertEquals("zh_male_villain", decisionById.getValue("c_villain").assignedVoiceId)
        assertEquals(0.92f, decisionById.getValue("c_villain").assignedSpeed, 0.001f)

        assertEquals("zh_elder_sage", decisionById.getValue("c_elder").assignedVoiceId)
        assertEquals(0.92f, decisionById.getValue("c_elder").assignedSpeed, 0.001f)

        assertEquals("zh_male_teen", decisionById.getValue("c_teen").assignedVoiceId)
        assertEquals(1.08f, decisionById.getValue("c_teen").assignedSpeed, 0.001f)
    }

    @Test
    fun `characters with voiceReferencePath or voiceReferenceUrl are never overwritten`() {
        val lockedByPath = character(
            id = "c_locked_path",
            name = "顾言",
            roleTag = "反派",
            voiceId = "custom_clone_01",
            voiceReferencePath = "/storage/emulated/0/voice/gu_yan.wav"
        )
        val lockedByUrl = character(
            id = "c_locked_url",
            name = "白露",
            roleTag = "少女",
            voiceId = "custom_clone_02",
            voiceReferenceUrl = "https://cdn.example.com/voice/bailu.mp3"
        )
        val normalChar = character(
            id = "c_normal",
            name = "陆沉",
            roleTag = "霸总男主",
            voiceId = "zh_male_calm"
        )

        val result = VoiceAutoCastingEngine.autoCastCharacters(
            characters = listOf(lockedByPath, lockedByUrl, normalChar),
            overwriteExisting = true
        )

        assertEquals(1, result.assignedCount)
        assertEquals(2, result.skippedCount)

        val updatedById = result.updatedCharacters.associateBy { it.id }
        assertEquals("custom_clone_01", updatedById.getValue("c_locked_path").voiceId)
        assertEquals("/storage/emulated/0/voice/gu_yan.wav", updatedById.getValue("c_locked_path").voiceReferencePath)

        assertEquals("custom_clone_02", updatedById.getValue("c_locked_url").voiceId)
        assertEquals("https://cdn.example.com/voice/bailu.mp3", updatedById.getValue("c_locked_url").voiceReferenceUrl)

        assertEquals("zh_male_boss", updatedById.getValue("c_normal").voiceId)

        val decisionById = result.decisions.associateBy { it.characterId }
        assertTrue(decisionById.getValue("c_locked_path").skipped)
        assertTrue(decisionById.getValue("c_locked_url").skipped)
        assertFalse(decisionById.getValue("c_normal").skipped)
    }

    @Test
    fun `unconfirmed characters keep their voice unset during automatic casting`() {
        val unconfirmed = character(
            id = "c_unconfirmed",
            name = "林清音",
            roleTag = "待确认",
            voiceStyle = "",
            voiceId = ""
        )

        val result = VoiceAutoCastingEngine.autoCastCharacters(listOf(unconfirmed), overwriteExisting = true)

        assertEquals(0, result.assignedCount)
        assertEquals(1, result.skippedCount)
        assertEquals("", result.updatedCharacters.single().voiceId)
        assertTrue(result.decisions.single().reason.contains("待确认"))
    }

    @Test
    fun `overwriteExisting false preserves unique explicit voiceId and reassigns duplicate`() {
        val explicitHeroine = character(
            id = "c1",
            name = "叶绾",
            roleTag = "甜美少女",
            voiceId = "zh_female_sweet"
        )
        val duplicateHeroine = character(
            id = "c2",
            name = "林珊",
            roleTag = "御姐女配",
            voiceId = "zh_female_sweet"
        )

        val result = VoiceAutoCastingEngine.autoCastCharacters(
            characters = listOf(explicitHeroine, duplicateHeroine),
            overwriteExisting = false
        )

        assertEquals(1, result.skippedCount)
        assertEquals(1, result.assignedCount)

        val updatedById = result.updatedCharacters.associateBy { it.id }
        assertEquals("zh_female_sweet", updatedById.getValue("c1").voiceId)
        assertNotEquals("zh_female_sweet", updatedById.getValue("c2").voiceId)
    }
}
