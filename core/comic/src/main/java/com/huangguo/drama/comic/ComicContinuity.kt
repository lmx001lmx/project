package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.ReviewStatus
import kotlinx.serialization.Serializable
import java.io.File
import java.util.Locale

@Serializable
data class ComicCharacterStateSnapshot(
    val characterName: String,
    val outfitName: String = "",
    val outfitId: String = "",
    val wardrobeState: String = "",
    val injuryState: String = "",
    val emotionState: String = "",
    val heldItems: List<String> = emptyList(),
    val notes: String = ""
) {
    fun isMeaningful(): Boolean =
        outfitName.isNotBlank() || wardrobeState.isNotBlank() || injuryState.isNotBlank() ||
            emotionState.isNotBlank() || heldItems.any(String::isNotBlank) || notes.isNotBlank()

    fun summaryText(): String = buildList {
        val outfit = listOf(outfitName.trim(), wardrobeState.trim()).filter { it.isNotEmpty() }.distinct().joinToString("/")
        if (outfit.isNotEmpty()) add("服装:$outfit")
        injuryState.trim().takeIf { it.isNotEmpty() }?.let { add("伤势:$it") }
        emotionState.trim().takeIf { it.isNotEmpty() }?.let { add("情绪:$it") }
        val items = heldItems.map(String::trim).filter(String::isNotEmpty).distinct()
        if (items.isNotEmpty()) add("持物:${items.joinToString("、")}")
        notes.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
    }.joinToString("，")

    fun promptAnchor(includeEmotion: Boolean = true): String {
        val name = characterName.trim()
        if (name.isEmpty()) return ""
        val parts = buildList {
            val outfit = wardrobeState.trim().ifBlank { outfitName.trim() }
            if (outfit.isNotEmpty()) add("服装保持[$outfit]")
            injuryState.trim().takeIf { it.isNotEmpty() }?.let { add("伤势状态[$it]") }
            if (includeEmotion) emotionState.trim().takeIf { it.isNotEmpty() }?.let { add("延续情绪[$it]") }
            val items = heldItems.map(String::trim).filter(String::isNotEmpty).distinct()
            if (items.isNotEmpty()) add("持有道具[${items.joinToString("、")}]")
            notes.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        }
        return if (parts.isEmpty()) "" else "角色「$name」跨话状态：${parts.joinToString("，")}"
    }
}

@Serializable
data class ComicChapterEndSnapshot(
    val sceneName: String = "",
    val lightingOrWeather: String = "",
    val locationNotes: String = "",
    val characterStates: List<ComicCharacterStateSnapshot> = emptyList(),
    val anchorPanelId: String = "",
    val anchorImagePath: String = "",
    val updatedAtMs: Long = 0L,
    val manuallyEdited: Boolean = false
) {
    fun hasContent(): Boolean =
        sceneName.isNotBlank() || lightingOrWeather.isNotBlank() || locationNotes.isNotBlank() ||
            characterStates.any { it.isMeaningful() } || anchorImagePath.isNotBlank()

    fun normalized(): ComicChapterEndSnapshot = copy(
        sceneName = sceneName.trim().take(80),
        lightingOrWeather = lightingOrWeather.trim().take(80),
        locationNotes = locationNotes.trim().take(160),
        characterStates = characterStates
            .map { state ->
                state.copy(
                    characterName = state.characterName.trim().take(48),
                    outfitName = state.outfitName.trim().take(60),
                    outfitId = state.outfitId.trim().take(80),
                    wardrobeState = state.wardrobeState.trim().take(100),
                    injuryState = state.injuryState.trim().take(80),
                    emotionState = state.emotionState.trim().take(60),
                    heldItems = state.heldItems.map { it.trim().take(40) }.filter(String::isNotEmpty).distinct().take(6),
                    notes = state.notes.trim().take(120)
                )
            }
            .filter { it.characterName.isNotEmpty() }
            .distinctBy { it.characterName.lowercase(Locale.ROOT) }
            .take(12),
        anchorPanelId = anchorPanelId.trim(),
        anchorImagePath = anchorImagePath.trim()
    )
}

object ComicContinuity {

    private val injuryTerms = listOf(
        "重伤", "轻伤", "受伤", "负伤", "流血", "出血", "血迹", "鲜血",
        "伤口", "断臂", "骨折", "包扎", "绷带", "淤青", "擦伤", "裂伤", "昏迷", "吐血"
    )
    private val healedTerms = listOf("痊愈", "愈合", "伤势已愈", "恢复如初", "拆下绷带", "不再流血")
    private val dropTerms = listOf("放下", "丢下", "失去", "脱下", "收起", "交出", "摔碎", "遗失")
    private val emotionTerms = listOf(
        "暴怒", "愤怒", "怒吼", "冷笑", "冷峻", "悲伤", "泪流", "哭泣", "流泪",
        "惊恐", "震惊", "骇然", "恐惧", "警惕", "紧张", "疲惫", "虚弱", "绝望",
        "坚定", "决绝", "欣喜", "微笑", "平静", "沉思", "疑惑", "慌张", "激动"
    )
    private val heldItemRegex = Regex(
        """(?:手持|握着|紧握|攥着|拔出|挥舞|抱着|抱紧|提着|背着|托着|举着|端着|佩戴着|戴着)([一-龥A-Za-z0-9]{1,10})"""
    )
    private val itemClassChars = setOf(
        '剑', '刀', '枪', '棍', '棒', '弓', '箭', '盾', '杖', '扇', '鞭', '斧', '锤',
        '铃', '笛', '琴', '伞', '灯', '镜', '书', '卷', '印', '牌', '符', '瓶', '杯',
        '碗', '盒', '包', '袋', '衣', '袍', '裳', '衫', '帽', '靴', '甲'
    )
    private val clauseSplitRegex = Regex("""[，。；！？、\n]+""")
    private val weatherTerms = listOf(
        "暴雨", "大雨", "细雨", "雨夜", "雨中", "风雪", "大雪", "雪夜", "雷电", "闪电",
        "黄昏", "夕阳", "黎明", "清晨", "正午", "深夜", "夜晚", "月光", "月色", "雾气", "浓雾", "霓虹", "烛光", "火光"
    )
    private val heldStopWords = setOf("自己", "对方", "彼此", "双手", "拳头", "声音", "气息", "眼神", "地面", "身体")

    /** Find the most recent predecessor chapter before `(targetParentChapterNumber, targetSubEpisodeIndex)`. */
    fun previousChapter(
        chapters: List<ComicChapter>,
        projectId: String,
        targetParentChapterNumber: Int,
        targetSubEpisodeIndex: Int? = null,
        excludeChapterId: String = ""
    ): ComicChapter? = chapters
        .filter { it.projectId == projectId && it.id != excludeChapterId && it.panels.isNotEmpty() }
        .filter { chapter ->
            val parent = chapter.parentChapterNumber ?: chapter.chapterNumber
            when {
                parent < targetParentChapterNumber -> true
                parent > targetParentChapterNumber -> false
                targetSubEpisodeIndex != null -> (chapter.subEpisodeIndex ?: 0) in 1 until targetSubEpisodeIndex
                else -> false
            }
        }
        .sortedWith(Comparator { left, right ->
            val leftSlot = (left.parentChapterNumber ?: left.chapterNumber) to (left.subEpisodeIndex ?: 0)
            val rightSlot = (right.parentChapterNumber ?: right.chapterNumber) to (right.subEpisodeIndex ?: 0)
            val slotOrder = rightSlot.first.compareTo(leftSlot.first)
                .takeIf { it != 0 } ?: rightSlot.second.compareTo(leftSlot.second)
            if (slotOrder != 0) slotOrder else comicReadingOrder.compare(left, right)
        })
        .firstOrNull()

    private fun usableTail(chapter: ComicChapter): ComicPanel? =
        chapter.panels.maxByOrNull { it.panelIndex }?.takeIf { !it.needsRedraw && it.isUsable() }

    fun resolveAnchorImagePath(previousChapter: ComicChapter?): String {
        val prev = previousChapter ?: return ""
        // Only a manual override may point at a different image than the current final panel.
        prev.endSnapshot?.takeIf { it.manuallyEdited }?.anchorImagePath?.trim()
            ?.takeIf { isUsableRefPath(it) }?.let { return it }
        return usableTail(prev)?.imagePath?.trim().orEmpty()
    }

    fun currentSnapshot(chapter: ComicChapter?): ComicChapterEndSnapshot? {
        val snapshot = chapter?.endSnapshot ?: return null
        if (snapshot.manuallyEdited) return snapshot
        val tail = chapter.panels.maxByOrNull { it.panelIndex } ?: return null
        return snapshot.takeIf { it.anchorPanelId == tail.id && it.anchorImagePath == tail.imagePath &&
            !tail.needsRedraw && tail.isUsable() }
    }

    /** Extract a deterministic end-of-chapter snapshot without overwriting user-edited snapshots. */
    fun buildChapterEndSnapshot(
        chapter: ComicChapter,
        bible: ComicBibleState? = null,
        previousSnapshot: ComicChapterEndSnapshot? = null,
        existing: ComicChapterEndSnapshot? = chapter.endSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): ComicChapterEndSnapshot {
        val ordered = chapter.panels.sortedBy { it.panelIndex }
        val anchorPanel = usableTail(chapter)
        val anchorId = anchorPanel?.id.orEmpty()
        val anchorPath = anchorPanel?.imagePath?.trim().orEmpty()

        if (existing?.manuallyEdited == true) {
            val existingAnchorValid = existing.anchorImagePath.isNotBlank() && isUsableRefPath(existing.anchorImagePath)
            return if (existingAnchorValid || anchorPath.isEmpty()) existing
            else existing.copy(anchorPanelId = anchorId, anchorImagePath = anchorPath, updatedAtMs = nowMs)
        }

        val tail = ordered.takeLast(3)
        val lastScene = tail.lastOrNull { it.sceneName.isNotBlank() }?.sceneName?.trim().orEmpty()
            .ifBlank { ordered.lastOrNull { it.sceneName.isNotBlank() }?.sceneName?.trim().orEmpty() }
            .ifBlank { previousSnapshot?.sceneName.orEmpty() }

        val tailText = tail.joinToString("\n") { panel ->
            panel.visualPrompt + " " + panel.bubbles.joinToString(" ") { it.text }
        }
        val lighting = weatherTerms.firstOrNull { tailText.contains(it) }
            ?: tail.lastOrNull { it.director?.lightingPreset?.isNotBlank() == true }
                ?.director?.lightingPreset?.trim()?.takeIf { it.isNotEmpty() && !it.equals("AUTO", ignoreCase = true) }
            ?: bible?.scenes?.firstOrNull { it.sceneName.trim().equals(lastScene, true) }?.let {
                listOf(it.timeAndWeather.trim(), it.lightingAnchors.trim()).filter(String::isNotEmpty).joinToString("，")
            }.orEmpty()
            .ifBlank { if (lastScene.equals(previousSnapshot?.sceneName, ignoreCase = true)) previousSnapshot?.lightingOrWeather.orEmpty() else "" }

        val chapterNo = chapter.parentChapterNumber ?: chapter.chapterNumber
        val prevByChar = previousSnapshot?.characterStates
            ?.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }.orEmpty()
        val activeCharNames = buildList {
            tail.flatMap { it.characterNames }.forEach { name ->
                val clean = name.trim()
                if (clean.isNotEmpty()) add(clean)
            }
        }.distinctBy { it.lowercase(Locale.ROOT) }.take(8)
        val allChapterCharKeys = ordered.flatMap { it.characterNames }
            .map { it.trim().lowercase(Locale.ROOT) }.filter(String::isNotEmpty).toSet()
        val bibleByChar = bible?.characters
            ?.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }.orEmpty()

        fun characterTextFrom(panels: List<ComicPanel>, charName: String): String =
            panels.filter { p -> p.characterNames.any { it.trim().equals(charName, true) } }
                .joinToString("\n") { p ->
                    p.visualPrompt + " " + p.bubbles
                        .filter { it.speaker.isBlank() || it.speaker.equals(charName, true) }
                        .joinToString(" ") { it.text }
                }

        val characterStates = activeCharNames.map { charName ->
            val key = charName.lowercase(Locale.ROOT)
            val prevState = prevByChar[key]
            val lastPanelForChar = tail.lastOrNull { p -> p.characterNames.any { it.trim().equals(charName, true) } }
                ?: tail.lastOrNull()
            val charTailText = characterTextFrom(tail, charName)
            val outfit = bibleByChar[key]?.outfitAt(chapterNo, (lastPanelForChar?.panelIndex ?: 0) + 1)
            val plannedCharState = lastPanelForChar?.plannedStates
                ?.firstOrNull { it.characterName.trim().equals(charName, ignoreCase = true) }
            val directorWardrobe = lastPanelForChar?.director
                ?.effectiveWardrobeStateFor(charName)
                ?.takeIf { it.isNotBlank() && !it.equals("NEAT", ignoreCase = true) }
            val resolvedWardrobeState = when {
                plannedCharState != null &&
                    !plannedCharState.dishevelment.equals(com.huangguo.drama.domain.model.CharacterSceneState.DISHEVELMENT_NEAT, ignoreCase = true) ->
                    plannedCharState.toCompactPromptPhrase(includeWardrobe = true)
                directorWardrobe != null -> directorWardrobe
                else -> outfit?.wardrobePrompt?.trim().orEmpty()
                    .ifBlank { outfit?.name?.trim().orEmpty() }
                    .ifBlank { prevState?.wardrobeState.orEmpty() }
            }
            val detectedInjury = detectInjury(charTailText, prevState?.injuryState.orEmpty())
            val detectedEmotion = emotionTerms.firstOrNull { charTailText.contains(it) }.orEmpty()
                .ifBlank { plannedCharState?.mood?.trim().orEmpty() }
            val detectedItems = detectHeldItems(
                charText = charTailText,
                previousItems = prevState?.heldItems.orEmpty(),
                knownProps = bible?.props.orEmpty()
            )
            ComicCharacterStateSnapshot(
                characterName = charName,
                outfitName = outfit?.name?.trim().orEmpty().ifBlank { prevState?.outfitName.orEmpty() },
                outfitId = outfit?.id?.trim().orEmpty().ifBlank { prevState?.outfitId.orEmpty() },
                wardrobeState = resolvedWardrobeState,
                injuryState = detectedInjury,
                emotionState = detectedEmotion,
                heldItems = detectedItems,
                notes = if (prevState != null && key in allChapterCharKeys) prevState.notes else ""
            )
        }

        // For previously tracked characters absent from the last 3 panels:
        // - if they never appeared in this chapter, carry their state over untouched;
        // - if they appeared earlier in this chapter, apply healing/drops/outfit updates from those panels.
        val includedKeys = characterStates.map { it.characterName.lowercase(Locale.ROOT) }.toSet()
        val carriedOver = previousSnapshot?.characterStates.orEmpty()
            .filter { it.characterName.trim().lowercase(Locale.ROOT) !in includedKeys }
            .mapNotNull { prevState ->
                val key = prevState.characterName.trim().lowercase(Locale.ROOT)
                if (key !in allChapterCharKeys) {
                    prevState
                } else {
                    val charChapterText = characterTextFrom(ordered, prevState.characterName.trim())
                    val lastPanelForChar = ordered.lastOrNull {
                        it.characterNames.any { n -> n.trim().equals(prevState.characterName.trim(), true) }
                    }
                    val outfit = bibleByChar[key]?.outfitAt(chapterNo, (lastPanelForChar?.panelIndex ?: 0) + 1)
                    prevState.copy(
                        outfitName = outfit?.name?.trim().orEmpty().ifBlank { prevState.outfitName },
                        outfitId = outfit?.id?.trim().orEmpty().ifBlank { prevState.outfitId },
                        wardrobeState = outfit?.wardrobePrompt?.trim().orEmpty()
                            .ifBlank { outfit?.name?.trim().orEmpty() }
                            .ifBlank { prevState.wardrobeState },
                        injuryState = detectInjury(charChapterText, prevState.injuryState),
                        emotionState = "",
                        heldItems = detectHeldItems(
                            charText = charChapterText,
                            previousItems = prevState.heldItems,
                            knownProps = bible?.props.orEmpty()
                        )
                    )
                }
            }
            .filter { it.injuryState.isNotBlank() || it.heldItems.isNotEmpty() || it.outfitName.isNotBlank() || it.notes.isNotBlank() }
            .take((8 - characterStates.size).coerceAtLeast(0))

        return ComicChapterEndSnapshot(
            sceneName = lastScene,
            lightingOrWeather = lighting,
            locationNotes = "",
            characterStates = (characterStates + carriedOver).filter { it.characterName.isNotBlank() },
            anchorPanelId = anchorId,
            anchorImagePath = anchorPath,
            updatedAtMs = nowMs,
            manuallyEdited = false
        ).normalized()
    }

    fun summarizeSnapshot(
        snapshot: ComicChapterEndSnapshot?,
        excludeLocationNotes: String = ""
    ): String {
        val snap = snapshot ?: return ""
        if (!snap.hasContent()) return ""
        val excluded = excludeLocationNotes.trim()
        return buildList {
            snap.sceneName.trim().takeIf { it.isNotEmpty() }?.let { add("场景[$it]") }
            snap.lightingOrWeather.trim().takeIf { it.isNotEmpty() }?.let { add("光影天气[$it]") }
            snap.locationNotes.trim()
                .takeIf { it.isNotEmpty() && it != excluded }
                ?.let { add("状态备注[$it]") }
            snap.characterStates.filter { it.isMeaningful() }.take(4).forEach { charState ->
                add("${charState.characterName}(${charState.summaryText()})")
            }
        }.joinToString("·")
    }

    fun snapshotInstructionsForPanel(
        panel: ComicPanel,
        previousSnapshot: ComicChapterEndSnapshot?,
        isOpeningPanel: Boolean,
        previousContinuityNotes: String = ""
    ): List<String> {
        val snap = previousSnapshot
        val extraNotes = previousContinuityNotes.trim()
        if ((snap == null || !snap.hasContent()) && (!isOpeningPanel || extraNotes.isEmpty())) return emptyList()
        val instructions = mutableListOf<String>()
        if (isOpeningPanel) {
            val noteText = snap?.locationNotes?.trim().orEmpty().ifBlank { extraNotes }
            val sceneCue = listOf(
                snap?.sceneName?.trim()?.takeIf { it.isNotEmpty() }?.let { "场景「$it」" },
                snap?.lightingOrWeather?.trim()?.takeIf { it.isNotEmpty() }?.let { "光影天气「$it」" },
                noteText.takeIf { it.isNotEmpty() }?.let { "承接备注：$it" }
            ).filterNotNull()
            val sameScene = snap == null || snap.sceneName.isBlank() || panel.sceneName.isBlank() ||
                snap.sceneName.trim().equals(panel.sceneName.trim(), ignoreCase = true)
            if (sceneCue.isNotEmpty() && sameScene) {
                instructions += "跨话开篇衔接：${sceneCue.joinToString("，")}"
            }
        }
        val stateByName = snap?.characterStates
            ?.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }.orEmpty()
        panel.characterNames.forEach { rawName ->
            val key = rawName.trim().lowercase(Locale.ROOT)
            val state = stateByName[key] ?: return@forEach
            val effective = if (isOpeningPanel) state else state.copy(emotionState = "")
            val anchor = effective.promptAnchor(includeEmotion = isOpeningPanel)
            if (anchor.isNotEmpty()) instructions += anchor
        }
        return instructions
    }

    private val injuryNegationRegex = Regex("(未|没|没有|并未|毫无|不曾|无)")

    private fun lastPositiveMatchOffset(text: String, term: String): Int {
        var idx = text.indexOf(term)
        var lastHit = -1
        while (idx >= 0) {
            val clauseStart = text.lastIndexOfAny(charArrayOf('，', '。', '；', '！', '？', ',', '.', ';', '\n'), (idx - 1).coerceAtLeast(0))
                .let { if (it < 0) 0 else it + 1 }
            val prefix = text.substring(maxOf(clauseStart, idx - 12), idx)
            if (!injuryNegationRegex.containsMatchIn(prefix)) {
                lastHit = idx
            }
            idx = text.indexOf(term, idx + term.length)
        }
        return lastHit
    }

    private fun detectInjury(text: String, previousInjury: String): String {
        val lastHealedOffset = healedTerms.maxOfOrNull { lastPositiveMatchOffset(text, it) } ?: -1
        val positiveInjuries = injuryTerms.mapNotNull { term ->
            val offset = lastPositiveMatchOffset(text, term)
            if (offset >= 0) term to offset else null
        }
        if (lastHealedOffset >= 0) {
            val injuriesAfterHeal = positiveInjuries
                .filter { (_, offset) -> offset > lastHealedOffset }
                .map { it.first }
                .distinct()
                .take(2)
            return injuriesAfterHeal.joinToString("、")
        }
        val found = positiveInjuries.map { it.first }.distinct().take(2)
        return if (found.isNotEmpty()) found.joinToString("、") else previousInjury
    }

    private fun detectHeldItems(
        charText: String,
        previousItems: List<String>,
        knownProps: List<ComicProp>
    ): List<String> {
        val result = linkedSetOf<String>()
        val clauses = clauseSplitRegex.split(charText).map(String::trim).filter(String::isNotEmpty)
        previousItems.map(String::trim)
            .filter { it.isNotEmpty() && !isItemDropped(it, clauses) }
            .forEach(result::add)
        knownProps.forEach { prop ->
            val name = prop.name.trim()
            if (name.isEmpty()) return@forEach
            if (charText.contains(name, true) && !isItemDropped(name, clauses)) {
                result += name
            }
        }
        heldItemRegex.findAll(charText).forEach { match ->
            val candidate = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (candidate.length >= 2 && candidate !in heldStopWords &&
                dropTerms.none { candidate.startsWith(it) }
            ) {
                result += candidate
            }
        }
        return result.take(5)
    }

    private fun isItemDropped(item: String, clauses: List<String>): Boolean {
        val clean = item.trim()
        if (clean.isEmpty()) return true
        val tailChar = clean.last()
        return clauses.any { clause ->
            val dropIdx = dropTerms.mapNotNull { term ->
                clause.indexOf(term).takeIf { it >= 0 }?.let { it + term.length }
            }.minOrNull() ?: return@any false
            val afterDrop = clause.substring(dropIdx)
            afterDrop.contains(clean, ignoreCase = true) ||
                (clean.length >= 2 && afterDrop.contains(clean.takeLast(2), ignoreCase = true)) ||
                (clean.length >= 2 && tailChar in itemClassChars && afterDrop.take(6).contains(tailChar))
        }
    }

    /** 将 ContinuityFoldEngine 的章末状态列表投影为 ComicChapterEndSnapshot（绝不覆写手工快照）。 */
    fun projectFromV2EndStates(
        endStates: List<ActiveContinuityState>,
        existing: ComicChapterEndSnapshot? = null,
        anchorPanelId: String = "",
        anchorImagePath: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): ComicChapterEndSnapshot {
        if (existing?.manuallyEdited == true) {
            return existing
        }
        val accepted = endStates.filter {
            it.reviewStatus != ReviewStatus.PENDING_REVIEW &&
                it.reviewStatus != ReviewStatus.DISMISSED
        }
        val weather = accepted.firstOrNull { it.category == ContinuityV2Category.WEATHER_TIME }?.visualTag.orEmpty()
        val locationState = accepted.firstOrNull {
            it.category == ContinuityV2Category.LOCATION_STATE || it.category == ContinuityV2Category.ARENA_DESTRUCTION
        }
        val byChar = LinkedHashMap<String, MutableList<ActiveContinuityState>>()
        for (st in accepted) {
            if (st.category == ContinuityV2Category.WEATHER_TIME ||
                st.category == ContinuityV2Category.LOCATION_STATE ||
                st.category == ContinuityV2Category.ARENA_DESTRUCTION ||
                st.category == ContinuityV2Category.RELATIONSHIP_ADDRESS
            ) {
                continue
            }
            if (st.subjectId.equals("GLOBAL", ignoreCase = true)) continue
            val name = st.subjectName.trim().ifBlank { st.subjectId.trim() }
            if (name.isEmpty()) continue
            byChar.getOrPut(name) { mutableListOf() }.add(st)
        }
        val charSnapshots = byChar.entries.map { (name, states) ->
            val costume = states.firstOrNull { it.category == ContinuityV2Category.COSTUME }
            val injuries = states.filter { it.category == ContinuityV2Category.INJURY_MAKEUP || it.category == ContinuityV2Category.DAMAGE_TIER }
                .map { st ->
                    val tier = st.numericTier?.let { "Lv.$it " }.orEmpty()
                    "$tier${st.visualTag}".trim()
                }.filter { it.isNotEmpty() }.distinct().joinToString("、")
            val props = states.filter { it.category == ContinuityV2Category.PROP }
                .map { it.visualTag.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            val age = states.firstOrNull { it.category == ContinuityV2Category.AGE_STAGE }?.visualTag.orEmpty()
            ComicCharacterStateSnapshot(
                characterName = name,
                outfitName = costume?.visualTag.orEmpty(),
                outfitId = costume?.variantId.orEmpty(),
                wardrobeState = costume?.visualTag.orEmpty(),
                injuryState = injuries,
                heldItems = props,
                notes = if (age.isNotEmpty()) "年龄阶段:$age" else ""
            )
        }
        return ComicChapterEndSnapshot(
            sceneName = locationState?.subjectName?.takeIf { !it.equals("GLOBAL", true) }.orEmpty()
                .ifBlank { existing?.sceneName.orEmpty() },
            lightingOrWeather = weather.ifBlank { existing?.lightingOrWeather.orEmpty() },
            locationNotes = locationState?.visualTag.orEmpty(),
            characterStates = charSnapshots,
            anchorPanelId = anchorPanelId.ifBlank { existing?.anchorPanelId.orEmpty() },
            anchorImagePath = anchorImagePath.ifBlank { existing?.anchorImagePath.orEmpty() },
            updatedAtMs = nowMs,
            manuallyEdited = false
        ).normalized()
    }

    internal fun isUsableRefPath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
            return true
        }
        val file = File(trimmed.removePrefix("file://"))
        return file.isFile && file.length() > 0L
    }
}
