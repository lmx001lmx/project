package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.CharacterSceneState
import java.util.Locale

/**
 * 同场戏角色状态机追踪器：
 * 在同一 `sceneName` 内单向继承服装、情绪视线与动作站位 4 元组；
 * 优先采用上一格已经视觉质检确认的 [ComicPanel.observedStates]，其次使用 [ComicPanel.plannedStates]。
 */
object SceneStateTracker {

    private val UNDRESS_CUE_REGEX = Regex("脱下|褪去|褪下|解开|拉下|滑落|散落|赤裸|裸露|undress|take off", RegexOption.IGNORE_CASE)
    private val DRESS_BACK_CUE_REGEX = Regex("穿回|穿上|披上|系好|扣好|整理好衣物|put on|get dressed", RegexOption.IGNORE_CASE)

    /**
     * 按分格顺序计算并回填每一格的 [ComicPanel.plannedStates]。
     * 跨场景（`sceneName` 变更）时重置动作/站位/临时情绪，避免错误串场。
     */
    fun propagateChapterStates(panels: List<ComicPanel>): List<ComicPanel> {
        if (panels.isEmpty()) return panels
        val ordered = panels.sortedBy { it.panelIndex }
        val activeSceneStates = mutableMapOf<String, CharacterSceneState>()
        var lastSceneKey = ""
        val updatedById = LinkedHashMap<String, ComicPanel>(ordered.size)

        for (panel in ordered) {
            val sceneKey = panel.sceneName.trim().lowercase(Locale.ROOT)
            val sceneChanged = sceneKey.isNotEmpty() && lastSceneKey.isNotEmpty() && sceneKey != lastSceneKey
            if (sceneChanged) {
                activeSceneStates.clear()
            }
            if (sceneKey.isNotEmpty()) {
                lastSceneKey = sceneKey
            }

            val explicitPlannedByName = panel.plannedStates.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }
            val explicitObservedByName = panel.observedStates.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }
            val names = (panel.characterNames + panel.plannedStates.map { it.characterName } + panel.observedStates.map { it.characterName })
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase(Locale.ROOT) }

            val nextPlanned = names.map { name ->
                val key = name.lowercase(Locale.ROOT)
                val prev = activeSceneStates[key]
                val explicit = explicitPlannedByName[key]
                val nextState = mergeStateForPanel(name, prev, explicit, panel)
                // 下一格优先继承视觉实测确认状态（Observed），否则继承本轮计划状态
                activeSceneStates[key] = explicitObservedByName[key] ?: nextState
                nextState
            }
            updatedById[panel.id] = panel.copy(plannedStates = nextPlanned)
        }
        return panels.map { updatedById[it.id] ?: it }
    }

    /** 返回本分格必须强制使用纯头部肖像参考图（阻断全身穿衣图污染）的角色名集合。 */
    fun resolveHeadOnlyCharacters(panel: ComicPanel): Set<String> =
        panel.plannedStates
            .filter { it.requiresHeadOnlyReference }
            .map { it.characterName.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun mergeStateForPanel(
        name: String,
        prev: CharacterSceneState?,
        explicit: CharacterSceneState?,
        panel: ComicPanel
    ): CharacterSceneState {
        val directorWardrobe = panel.director?.effectiveWardrobeStateFor(name).orEmpty()
        val mappedDirectorDishevel = mapDirectorWardrobeToDishevelment(directorWardrobe)
        val hasUndressCue = UNDRESS_CUE_REGEX.containsMatchIn(panel.visualPrompt)
        val hasDressBackCue = DRESS_BACK_CUE_REGEX.containsMatchIn(panel.visualPrompt)
        val prevDishevel = prev?.dishevelment ?: CharacterSceneState.DISHEVELMENT_NEAT

        val (resolvedDishevel, wardrobeSource) = when {
            explicit != null && explicit.wardrobeSource == CharacterSceneState.SOURCE_EXPLICIT_CHANGE ->
                explicit.dishevelment to CharacterSceneState.SOURCE_EXPLICIT_CHANGE
            mappedDirectorDishevel != null ->
                mappedDirectorDishevel to CharacterSceneState.SOURCE_EXPLICIT_CHANGE
            hasDressBackCue ->
                CharacterSceneState.DISHEVELMENT_NEAT to CharacterSceneState.SOURCE_EXPLICIT_CHANGE
            hasUndressCue -> {
                val target = if (panel.visualPrompt.contains("赤裸") || panel.visualPrompt.contains("全褪") || panel.visualPrompt.contains("褪去衣物")) {
                    CharacterSceneState.DISHEVELMENT_UNDRESSED
                } else {
                    CharacterSceneState.DISHEVELMENT_HALF_OFF
                }
                target to CharacterSceneState.SOURCE_EXPLICIT_CHANGE
            }
            // 同场戏一旦进入半褪/全褪状态，除非显式穿回，否则单向锁定
            prevDishevel in CharacterSceneState.HEAD_ONLY_DISHEVELMENT_STATES ->
                prevDishevel to CharacterSceneState.SOURCE_INHERITED
            else ->
                (explicit?.dishevelment?.takeIf { it.isNotBlank() } ?: prevDishevel) to CharacterSceneState.SOURCE_INHERITED
        }

        val resolvedEyeLine = explicit?.eyeLine?.takeIf { it.isNotBlank() }
            ?: panel.eyeLine.name.takeIf { it != "NONE" }
            ?: prev?.eyeLine.orEmpty()

        return CharacterSceneState(
            characterName = name,
            currentOutfit = explicit?.currentOutfit?.takeIf { it.isNotBlank() } ?: prev?.currentOutfit.orEmpty(),
            dishevelment = resolvedDishevel,
            wardrobeSource = wardrobeSource,
            mood = explicit?.mood?.takeIf { it.isNotBlank() } ?: prev?.mood.orEmpty(),
            expressionCue = explicit?.expressionCue?.takeIf { it.isNotBlank() }.orEmpty(),
            eyeLine = resolvedEyeLine,
            emotionIntensity = explicit?.emotionIntensity ?: prev?.emotionIntensity ?: 1,
            pose = explicit?.pose?.takeIf { it.isNotBlank() } ?: prev?.pose.orEmpty(),
            screenSlot = explicit?.screenSlot?.takeIf { it.isNotBlank() } ?: prev?.screenSlot.orEmpty(),
            facing = explicit?.facing?.takeIf { it.isNotBlank() } ?: prev?.facing.orEmpty(),
            contact = explicit?.contact?.takeIf { it.isNotBlank() } ?: prev?.contact.orEmpty()
        )
    }

    private fun mapDirectorWardrobeToDishevelment(raw: String): String? = when (raw.trim().uppercase(Locale.ROOT)) {
        "FULLY_UNDRESSED_DRAPED", "UNDRESSED" -> CharacterSceneState.DISHEVELMENT_UNDRESSED
        "INNERWEAR_HALF_OFF", "HALF_OFF" -> CharacterSceneState.DISHEVELMENT_HALF_OFF
        "DISHEVELED", "MESSY" -> CharacterSceneState.DISHEVELMENT_MESSY
        "NEAT", "FULLY_CLOTHED" -> CharacterSceneState.DISHEVELMENT_NEAT
        else -> null
    }
}
