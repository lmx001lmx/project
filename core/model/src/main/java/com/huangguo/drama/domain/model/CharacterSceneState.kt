package com.huangguo.drama.domain.model

import kotlinx.serialization.Serializable

/**
 * 分格级角色连续性追踪状态（服装 / 表情视线 / 动作站位 4 元组）。
 * 同一场戏内单向继承，出图后可由视觉质检回写 [observedStates] 与计划值对账。
 */
@Serializable
data class CharacterSceneState(
    val characterName: String,
    val currentOutfit: String = "",
    val dishevelment: String = DISHEVELMENT_NEAT,
    val wardrobeSource: String = SOURCE_INHERITED,
    val mood: String = "",
    val expressionCue: String = "",
    val eyeLine: String = "",
    val emotionIntensity: Int = 1,
    val pose: String = "",
    val screenSlot: String = "",
    val facing: String = "",
    val contact: String = "",
    // An explicit observation of 1 differs from an omitted intensity in legacy reviews.
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val emotionIntensityReported: Boolean = false
) {
    val requiresHeadOnlyReference: Boolean
        get() = dishevelment.trim().uppercase() in HEAD_ONLY_DISHEVELMENT_STATES

    /**
     * 编译为不含内部元数据（无 Lv.x、无 180°轴线术语、无衣物否定词）的纯净正向视觉短句。
     */
    fun toCompactPromptPhrase(includeWardrobe: Boolean = true): String {
        val parts = mutableListOf<String>()
        val slotLabel = when (screenSlot.trim().uppercase()) {
            "LEFT" -> "画面左侧"
            "RIGHT" -> "画面右侧"
            "CENTER" -> "画面中央"
            "FG" -> "前景"
            "BG" -> "后景"
            else -> ""
        }
        val facingLabel = when (facing.trim().uppercase()) {
            "LEFT" -> "朝左"
            "RIGHT" -> "朝右"
            "FRONT" -> "面向镜头"
            "BACK" -> "背对镜头"
            else -> ""
        }
        if (slotLabel.isNotEmpty()) parts += slotLabel
        if (facingLabel.isNotEmpty()) parts += facingLabel
        if (pose.isNotBlank()) parts += pose.trim()
        if (contact.isNotBlank() && contact.trim() != "无") parts += contact.trim()
        if (expressionCue.isNotBlank()) {
            parts += expressionCue.trim()
        } else if (mood.isNotBlank()) {
            parts += mood.trim()
        }
        if (includeWardrobe) {
            when (dishevelment.trim().uppercase()) {
                DISHEVELMENT_UNDRESSED -> parts += "裸露肩颈由被褥或阴影自然遮挡"
                DISHEVELMENT_HALF_OFF -> parts += currentOutfit.trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let { "${it}半褪散落" } ?: "衣物半褪凌乱"
                DISHEVELMENT_MESSY -> parts += currentOutfit.trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let { "${it}褶皱凌乱" } ?: "衣着凌乱"
                else -> if (currentOutfit.isNotBlank()) parts += currentOutfit.trim()
            }
        }
        val cleanName = characterName.trim()
        return if (parts.isEmpty()) cleanName else "$cleanName（${parts.joinToString("，")}）"
    }

    companion object {
        const val DISHEVELMENT_NEAT = "NEAT"
        const val DISHEVELMENT_MESSY = "MESSY"
        const val DISHEVELMENT_HALF_OFF = "HALF_OFF"
        const val DISHEVELMENT_UNDRESSED = "UNDRESSED"

        const val SOURCE_INHERITED = "INHERITED"
        const val SOURCE_EXPLICIT_CHANGE = "EXPLICIT_CHANGE"
        const val SOURCE_OBSERVED = "OBSERVED"

        const val MISMATCH_WARDROBE_REVERTED = "WARDROBE_REVERTED"
        const val MISMATCH_EXPRESSION_DRIFT = "EXPRESSION_DRIFT"
        const val MISMATCH_SLOT_FLIPPED = "SLOT_FLIPPED"

        val HEAD_ONLY_DISHEVELMENT_STATES: Set<String> = setOf(
            DISHEVELMENT_HALF_OFF,
            DISHEVELMENT_UNDRESSED
        )

        private val POSITIVE_MOOD_REGEX = Regex("微笑|温柔|深情|开心|喜悦|甜蜜|陶醉|smile|happy|gentle", RegexOption.IGNORE_CASE)
        private val NEGATIVE_MOOD_REGEX = Regex("厌恶|惊悸|惊恐|恐惧|哭|抗拒|愤怒|绝望|痛苦|冷漠|disgust|fear|angry|cry", RegexOption.IGNORE_CASE)

        /**
         * 对比计划状态与视觉质检实测状态，返回需要自动纠偏的偏差标记列表。
         */
        fun detectStateMismatches(
            planned: List<CharacterSceneState>,
            observed: List<CharacterSceneState>
        ): List<String> {
            if (planned.isEmpty() || observed.isEmpty()) return emptyList()
            val observedByName = observed.associateBy { it.characterName.trim().lowercase() }
            val mismatches = mutableListOf<String>()
            for (intent in planned) {
                val actual = observedByName[intent.characterName.trim().lowercase()] ?: continue
                val name = intent.characterName.trim()
                val intentDishevel = intent.dishevelment.trim().uppercase()
                val actualDishevel = actual.dishevelment.trim().uppercase()
                if (intentDishevel in HEAD_ONLY_DISHEVELMENT_STATES && actualDishevel == DISHEVELMENT_NEAT) {
                    mismatches += "$name:$MISMATCH_WARDROBE_REVERTED"
                }
                val intentMood = "${intent.mood} ${intent.expressionCue}"
                val actualMood = "${actual.mood} ${actual.expressionCue}"
                val polarityFlipped = (NEGATIVE_MOOD_REGEX.containsMatchIn(intentMood) && POSITIVE_MOOD_REGEX.containsMatchIn(actualMood)) ||
                    (POSITIVE_MOOD_REGEX.containsMatchIn(intentMood) && NEGATIVE_MOOD_REGEX.containsMatchIn(actualMood))
                if (polarityFlipped) {
                    mismatches += "$name:$MISMATCH_EXPRESSION_DRIFT"
                }
                val intentSlot = intent.screenSlot.trim().uppercase()
                val actualSlot = actual.screenSlot.trim().uppercase()
                val isEdgeSwap = when (intentSlot) {
                    "LEFT" -> actualSlot == "RIGHT"
                    "RIGHT" -> actualSlot == "LEFT"
                    else -> false
                }
                if (isEdgeSwap) {
                    mismatches += "$name:$MISMATCH_SLOT_FLIPPED"
                }
            }
            return mismatches
        }
    }
}
