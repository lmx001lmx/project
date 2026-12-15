package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CharacterAsset

data class VoiceCastingDecision(
    val characterId: String,
    val characterName: String,
    val assignedVoiceId: String,
    val assignedSpeed: Float,
    val reason: String,
    val skipped: Boolean = false
)

data class VoiceCastingResult(
    val updatedCharacters: List<CharacterAsset>,
    val decisions: List<VoiceCastingDecision>,
    val assignedCount: Int,
    val skippedCount: Int
)

object VoiceAutoCastingEngine {

    private enum class VoiceArchetype(val label: String) {
        NARRATOR("旁白声线"),
        ELDER("老年长者"),
        VILLAIN("反派低沉"),
        TEEN("少年活力"),
        FEMALE_COLD("御姐清冷"),
        FEMALE_SWEET("甜美少女"),
        MALE_BOSS("沉稳霸总"),
        MALE_YOUTH("青年男声")
    }

    private val DEFAULT_FALLBACK_VOICE_IDS = setOf(
        "",
        "default",
        "alloy",
        "zh_male_calm"
    )

    private val NARRATOR_KEYWORDS = listOf("旁白", "解说", "叙述", "narrator", "storyteller")
    private val ELDER_KEYWORDS = listOf(
        "长者", "老年", "老者", "老人", "爷爷", "奶奶", "老祖", "太后",
        "太爷", "师父", "师尊", "掌门", "长老", "沧桑", "暮年", "elder", "sage", "senior"
    )
    private val VILLAIN_KEYWORDS = listOf(
        "反派", "阴鸷", "狠辣", "恶毒", "黑化", "魔尊", "魔王", "奸臣",
        "幕后", "毒妇", "阴沉", "诡异", "暴虐", "villain", "antagonist"
    )
    private val TEEN_KEYWORDS = listOf(
        "少年", "正太", "幼年", "孩童", "儿童", "小弟", "小厮", "稚嫩",
        "元气", "跳脱", "急促", "teen", "boy", "kid", "child"
    )
    private val FEMALE_SWEET_KEYWORDS = listOf(
        "少女", "甜美", "软萌", "软糯", "可爱", "萝莉", "妹妹", "娇俏",
        "灵动", "呆萌", "小公主", "甜妹", "sweet", "cute"
    )
    private val FEMALE_COLD_KEYWORDS = listOf(
        "御姐", "清冷", "高冷", "女王", "女主", "千金", "大小姐", "女强人",
        "冷艳", "女帝", "夫人", "姐姐", "姑姑", "女配", "女性", "女", "female", "cold", "queen"
    )
    private val MALE_BOSS_KEYWORDS = listOf(
        "霸总", "总裁", "战神", "帝王", "皇上", "君王", "王爷", "督军",
        "枭雄", "冷峻", "霸道", "压迫", "沉稳男", "boss", "ceo"
    )
    private val MALE_YOUTH_KEYWORDS = listOf(
        "男主", "青年", "少爷", "书生", "温和", "儒雅", "阳光", "男生",
        "男配", "男性", "男", "male", "youth", "young", "calm"
    )

    fun defaultVoicePool(): List<Pair<String, String>> = listOf(
        "zh_male_youth" to "青年男声·阳光清朗",
        "zh_male_boss" to "沉稳男/霸总·磁性低沉",
        "zh_male_calm" to "沉稳男声·温和儒雅",
        "zh_male_teen" to "少年声线·清脆活力",
        "zh_female_cold" to "御姐女声·清冷果断",
        "zh_female_sweet" to "甜美少女·灵动软糯",
        "zh_male_villain" to "反派低沉·阴鸷压迫",
        "zh_elder_sage" to "老年长者·沧桑浑厚",
        "zh_narrator_warm" to "旁白声线·叙事厚重"
    )

    fun autoCastCharacters(
        characters: List<CharacterAsset>,
        availableVoices: List<Pair<String, String>> = defaultVoicePool(),
        overwriteExisting: Boolean = false
    ): VoiceCastingResult {
        if (characters.isEmpty()) {
            return VoiceCastingResult(
                updatedCharacters = emptyList(),
                decisions = emptyList(),
                assignedCount = 0,
                skippedCount = 0
            )
        }

        val voicePool = availableVoices.ifEmpty { defaultVoicePool() }
        val voiceArchetypes = voicePool.map { (id, label) ->
            Triple(id, label, classifyVoice(id, label))
        }

        val usedVoiceIds = linkedSetOf<String>()
        val usageCounts = mutableMapOf<String, Int>()

        // Pre-register voices locked by reference audio so unassigned characters avoid colliding with them.
        characters.forEach { character ->
            val hasReferenceAudio = character.voiceReferencePath.isNotBlank() ||
                character.voiceReferenceUrl.isNotBlank()
            if (hasReferenceAudio && character.voiceId.isNotBlank()) {
                usedVoiceIds.add(character.voiceId)
                usageCounts[character.voiceId] = (usageCounts[character.voiceId] ?: 0) + 1
            }
        }

        val updatedCharacters = mutableListOf<CharacterAsset>()
        val decisions = mutableListOf<VoiceCastingDecision>()

        characters.forEach { character ->
            val hasReferenceAudio = character.voiceReferencePath.isNotBlank() ||
                character.voiceReferenceUrl.isNotBlank()
            if (hasReferenceAudio) {
                updatedCharacters.add(character)
                decisions.add(
                    VoiceCastingDecision(
                        characterId = character.id,
                        characterName = character.name,
                        assignedVoiceId = character.voiceId,
                        assignedSpeed = 1.0f,
                        reason = "已绑定参考干声，严格跳过自动分角",
                        skipped = true
                    )
                )
                return@forEach
            }

            val existingVoiceId = character.voiceId.trim()
            if (character.roleTag.trim() == "待确认") {
                updatedCharacters.add(character)
                decisions.add(
                    VoiceCastingDecision(
                        characterId = character.id,
                        characterName = character.name,
                        assignedVoiceId = existingVoiceId,
                        assignedSpeed = 1.0f,
                        reason = "角色身份与音色待确认，已跳过自动分角",
                        skipped = true
                    )
                )
                return@forEach
            }
            val isExplicitNonDefault = existingVoiceId.isNotBlank() &&
                existingVoiceId !in DEFAULT_FALLBACK_VOICE_IDS
            if (!overwriteExisting && isExplicitNonDefault && existingVoiceId !in usedVoiceIds) {
                usedVoiceIds.add(existingVoiceId)
                usageCounts[existingVoiceId] = (usageCounts[existingVoiceId] ?: 0) + 1
                updatedCharacters.add(character)
                decisions.add(
                    VoiceCastingDecision(
                        characterId = character.id,
                        characterName = character.name,
                        assignedVoiceId = existingVoiceId,
                        assignedSpeed = inferSpeed(character, inferCharacterArchetype(character)),
                        reason = "保留已有专属音色 ($existingVoiceId)",
                        skipped = true
                    )
                )
                return@forEach
            }

            val archetype = inferCharacterArchetype(character)
            val speed = inferSpeed(character, archetype)
            val chosenVoice = selectBestVoice(
                targetArchetype = archetype,
                voiceArchetypes = voiceArchetypes,
                usedVoiceIds = usedVoiceIds,
                usageCounts = usageCounts
            )

            usedVoiceIds.add(chosenVoice.first)
            usageCounts[chosenVoice.first] = (usageCounts[chosenVoice.first] ?: 0) + 1

            updatedCharacters.add(character.copy(voiceId = chosenVoice.first))
            decisions.add(
                VoiceCastingDecision(
                    characterId = character.id,
                    characterName = character.name,
                    assignedVoiceId = chosenVoice.first,
                    assignedSpeed = speed,
                    reason = "匹配【${archetype.label}】人设，分配音色「${chosenVoice.second}」(${chosenVoice.first})，语速 ${speed}x",
                    skipped = false
                )
            )
        }

        return VoiceCastingResult(
            updatedCharacters = updatedCharacters,
            decisions = decisions,
            assignedCount = decisions.count { !it.skipped },
            skippedCount = decisions.count { it.skipped }
        )
    }

    private fun inferCharacterArchetype(character: CharacterAsset): VoiceArchetype {
        val combined = listOf(
            character.name,
            character.roleTag,
            character.voiceStyle,
            character.appearancePrompt,
            character.wardrobePrompt,
            character.outfitState
        ).joinToString(" ").lowercase()

        return when {
            NARRATOR_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.NARRATOR
            ELDER_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.ELDER
            VILLAIN_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.VILLAIN
            TEEN_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.TEEN
            FEMALE_SWEET_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.FEMALE_SWEET
            FEMALE_COLD_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.FEMALE_COLD
            MALE_BOSS_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.MALE_BOSS
            MALE_YOUTH_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.MALE_YOUTH
            else -> VoiceArchetype.MALE_YOUTH
        }
    }

    private fun inferSpeed(character: CharacterAsset, archetype: VoiceArchetype): Float {
        val combined = listOf(
            character.name,
            character.roleTag,
            character.voiceStyle,
            character.appearancePrompt
        ).joinToString(" ").lowercase()

        if (combined.contains("急促") || combined.contains("语速快") || combined.contains("急性子")) {
            return 1.08f
        }
        return when (archetype) {
            VoiceArchetype.VILLAIN, VoiceArchetype.ELDER -> 0.92f
            VoiceArchetype.TEEN -> 1.08f
            VoiceArchetype.MALE_BOSS -> 0.96f
            VoiceArchetype.NARRATOR,
            VoiceArchetype.FEMALE_COLD,
            VoiceArchetype.FEMALE_SWEET,
            VoiceArchetype.MALE_YOUTH -> 1.0f
        }
    }

    private fun classifyVoice(voiceId: String, label: String): VoiceArchetype {
        val combined = "$voiceId $label".lowercase()
        return when {
            NARRATOR_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.NARRATOR
            ELDER_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.ELDER
            VILLAIN_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.VILLAIN
            TEEN_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.TEEN
            FEMALE_SWEET_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.FEMALE_SWEET
            FEMALE_COLD_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.FEMALE_COLD
            MALE_BOSS_KEYWORDS.any { combined.contains(it) } -> VoiceArchetype.MALE_BOSS
            else -> VoiceArchetype.MALE_YOUTH
        }
    }

    private fun selectBestVoice(
        targetArchetype: VoiceArchetype,
        voiceArchetypes: List<Triple<String, String, VoiceArchetype>>,
        usedVoiceIds: Set<String>,
        usageCounts: Map<String, Int>
    ): Triple<String, String, VoiceArchetype> {
        // 1. Exact archetype match, unused
        voiceArchetypes.firstOrNull { it.third == targetArchetype && it.first !in usedVoiceIds }
            ?.let { return it }

        // 2. Fallback compatible archetypes, unused
        val fallbackOrder = when (targetArchetype) {
            VoiceArchetype.MALE_YOUTH -> listOf(VoiceArchetype.MALE_BOSS, VoiceArchetype.NARRATOR, VoiceArchetype.TEEN)
            VoiceArchetype.MALE_BOSS -> listOf(VoiceArchetype.MALE_YOUTH, VoiceArchetype.VILLAIN, VoiceArchetype.NARRATOR)
            VoiceArchetype.TEEN -> listOf(VoiceArchetype.MALE_YOUTH, VoiceArchetype.FEMALE_SWEET)
            VoiceArchetype.FEMALE_COLD -> listOf(VoiceArchetype.FEMALE_SWEET, VoiceArchetype.NARRATOR)
            VoiceArchetype.FEMALE_SWEET -> listOf(VoiceArchetype.FEMALE_COLD, VoiceArchetype.TEEN)
            VoiceArchetype.VILLAIN -> listOf(VoiceArchetype.MALE_BOSS, VoiceArchetype.ELDER, VoiceArchetype.NARRATOR)
            VoiceArchetype.ELDER -> listOf(VoiceArchetype.NARRATOR, VoiceArchetype.MALE_BOSS, VoiceArchetype.VILLAIN)
            VoiceArchetype.NARRATOR -> listOf(VoiceArchetype.MALE_BOSS, VoiceArchetype.MALE_YOUTH, VoiceArchetype.ELDER)
        }
        for (fallback in fallbackOrder) {
            voiceArchetypes.firstOrNull { it.third == fallback && it.first !in usedVoiceIds }
                ?.let { return it }
        }

        // 3. Any unused voice in pool
        voiceArchetypes.firstOrNull { it.first !in usedVoiceIds }
            ?.let { return it }

        // 4. Pool exhausted: pick least-used voice matching target archetype, or least-used overall
        return voiceArchetypes
            .filter { it.third == targetArchetype }
            .minByOrNull { usageCounts[it.first] ?: 0 }
            ?: voiceArchetypes.minBy { usageCounts[it.first] ?: 0 }
    }
}
