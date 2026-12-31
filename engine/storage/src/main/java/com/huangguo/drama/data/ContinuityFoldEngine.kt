package com.huangguo.drama.data

import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.ArcBaselineCheckpoint
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.ContinuityDeltaEvent
import com.huangguo.drama.domain.model.ContinuityDeltaOp
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.LightDirection
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.SceneBlock
import com.huangguo.drama.domain.model.SceneCameraPreset
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.ShotContinuityOverride
import com.huangguo.drama.domain.model.ShotOverrideAction
import com.huangguo.drama.domain.model.ShotPriorityTier
import com.huangguo.drama.domain.model.StateProvenance
import com.huangguo.drama.domain.model.StateProvenanceKind

/** 复合状态槽位主键规范 */
object ContinuitySlotKey {
    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * 规范化规则：
     * - 单槽位类别（COSTUME / AGE_STAGE / DAMAGE_TIER / ARENA_DESTRUCTION / WEATHER_TIME / LOCATION_STATE）：
     *   强制忽略 slotSuffix（恒为 ""），确保同角色/同场景同一时刻仅有一个主槽位，避免新旧服装并存冲突。
     * - 多槽位类别（PROP / INJURY_MAKEUP / RELATIONSHIP_ADDRESS）：
     *   保留 normalizedSlotSuffix（trim + lowercase + 连续空白折叠为单下划线），允许同角色同时持有多个道具、多处伤势或对多个对象的称呼。
     */
    fun build(
        category: ContinuityV2Category,
        subjectId: String,
        slotSuffix: String = ""
    ): String {
        val cleanSubject = subjectId.trim().ifEmpty { GLOBAL_SUBJECT }
        val isSingleSlot = when (category) {
            ContinuityV2Category.COSTUME,
            ContinuityV2Category.AGE_STAGE,
            ContinuityV2Category.DAMAGE_TIER,
            ContinuityV2Category.ARENA_DESTRUCTION,
            ContinuityV2Category.WEATHER_TIME,
            ContinuityV2Category.LOCATION_STATE -> true
            ContinuityV2Category.PROP,
            ContinuityV2Category.INJURY_MAKEUP,
            ContinuityV2Category.RELATIONSHIP_ADDRESS,
            ContinuityV2Category.INTIMATE_RESIDUE -> false
        }
        val cleanSuffix = if (isSingleSlot) "" else slotSuffix.trim().lowercase().replace(WHITESPACE_REGEX, "_")
        return "${category.name}|$cleanSubject|$cleanSuffix"
    }

    const val GLOBAL_SUBJECT = "GLOBAL"

    fun parseCategory(slotKey: String): ContinuityV2Category? {
        val name = slotKey.substringBefore('|', missingDelimiterValue = "")
        return ContinuityV2Category.entries.firstOrNull { it.name == name }
    }

    internal fun parseSubjectId(slotKey: String): String {
        val afterCategory = slotKey.substringAfter('|', missingDelimiterValue = "")
        return afterCategory.substringBefore('|', missingDelimiterValue = "").ifEmpty { GLOBAL_SUBJECT }
    }

    internal fun parseSuffix(slotKey: String): String {
        val first = slotKey.indexOf('|')
        if (first < 0) return ""
        val second = slotKey.indexOf('|', first + 1)
        if (second < 0) return ""
        return slotKey.substring(second + 1)
    }
}

/** 镜头元数据轻量输入（解耦 Room Entity，纯 JVM 可构造） */
data class FoldShotMeta(
    val episodeId: String,
    val episodeNumber: Int,
    val shotIndex: Int,
    val characterIds: List<String> = emptyList(),
    val sceneId: String = ""
)

data class ContinuityFoldInput(
    val projectId: String,
    val genre: DramaGenre = DramaGenre.NOVEL_GENERAL,
    val chapters: List<ChapterContinuityEvents>,
    val shotsByEpisode: Map<Int, List<FoldShotMeta>>,
    val baselines: List<ArcBaselineCheckpoint> = emptyList(),
    val shotOverrides: List<ShotContinuityOverride> = emptyList(),
    val legacyManualEntries: List<ContinuityEntry> = emptyList(), // 仅传入 origin == MANUAL 且 isActive == true
    val sceneCameraPresets: List<SceneCameraPreset> = emptyList(),
    val characterNameToId: Map<String, String> = emptyMap(),      // 用于兼容旧 MANUAL 条目按角色名反查 ID
    val upToEpisodeNumber: Int? = null                            // 可选：仅归约到指定话以加速单话实时预览
)

data class ContinuityFoldResult(
    /** key = Pair(episodeNumber, shotIndex) */
    val resolvedByShot: Map<Pair<Int, Int>, ResolvedShotContinuity>,
    /** 每话末尾的主线状态快照（供下一话章首“承接上一章”确认条展示与一键固化 Baseline） */
    val episodeEndStates: Map<Int, List<ActiveContinuityState>>
) {
    fun get(episodeNumber: Int, shotIndex: Int): ResolvedShotContinuity? =
        resolvedByShot[episodeNumber to shotIndex]
}

/**
 * 确定性跨章连续性归约引擎（Phase B，纯 Kotlin / 零 Android 依赖）。
 *
 * 严格按 `(episodeNumber, shotIndex)` 顺序归约，杜绝章内状态倒灌；
 * 支持 6 类转场 × 3 档题材衰减、战损阶梯单调递增、POV 冻结、回忆杀沙箱、
 * 二维称呼矩阵、单镜 SUPPRESS/CLEAR/PIN、旧台账 MANUAL 高优升格与 Season Rebase 基线截断。
 */
object ContinuityFoldEngine {

    private enum class CostumeDecayProfile { FREQUENT_CHANGE, ARC_PERSISTENT, STANDARD }

    private data class MappedLegacyEntry(
        val slotKey: String,
        val state: ActiveContinuityState,
        val startEpisodeIndex: Int,
        val endEpisodeIndex: Int?
    )

    private val STATE_ORDER = compareBy<ActiveContinuityState>(
        { it.category.ordinal },
        { it.subjectId },
        { it.slotSuffix },
        { it.slotKey }
    )

    /** 比较 (episodeNumber, shotIndex) 位置先后，避免依赖 Pair 的 Comparable（Kotlin Pair 不实现 Comparable）。 */
    private fun isPositionAfter(pos: Pair<Int, Int>, anchor: Pair<Int, Int>): Boolean =
        pos.first > anchor.first || (pos.first == anchor.first && pos.second > anchor.second)

    private val RESIDUE_STRONG_TAG_REGEX = Regex(
        "湿透|淋漓|湿发滴水|满身汗|大汗淋漓|潮红未退|红潮未退|双颊绯红|耳根通红|余韵绯红|吻痕明显|咬痕鲜红"
    )
    private val RESIDUE_WEAK_TAG_REGEX = Regex(
        "微潮|微汗|薄汗|薄潮|汗迹渐干|淡淡|余韵|浅红|淡红|微红|微痕"
    )
    private val RESIDUE_CLEANSE_TAG_REGEX = Regex("沐浴后|洗浴后|洗净|冲洗干净|淋浴后|泡澡后")
    private val MAKEUP_SWEAT_OR_FLUSH_REGEX = Regex(
        "一身冷汗|一身热汗|一身汗|香汗淋漓|香汗|汗湿|薄汗|微汗|汗流浃背|大汗淋漓|潮红|绯红|红晕未退|发丝凌乱|头发凌乱|乱发"
    )
    private val MAKEUP_WEAK_SURFACE_REGEX = Regex("薄汗|微汗|淡红|微红|浅红|几缕乱发|余汗")

    private fun weakenResidueVisualTag(tag: String): String {
        return tag
            .replace("香汗淋漓", "薄汗微潮")
            .replace("大汗淋漓", "微汗")
            .replace("汗湿淋漓", "薄汗微湿")
            .replace("湿透", "微潮")
            .replace("淋漓", "薄汗")
            .replace("湿发滴水", "发丝微潮")
            .replace("满身汗", "薄汗")
            .replace("潮红未退", "余韵淡红")
            .replace("红潮未退", "余韵淡红")
            .replace("双颊绯红", "颊边淡红")
            .replace("耳根通红", "耳尖微红")
            .replace("余韵绯红", "余韵浅红")
            .replace("吻痕明显", "浅淡吻痕")
            .replace("咬痕鲜红", "浅淡牙印")
    }

    /** 同日稍后且身体连续（非跨日、非沐浴洗净）：亲密残留从强态降级为弱态，再逐步消退，而非一刀切清空或永不消退。 */
    private fun decayIntimateResidueOnSameDayLater(state: ActiveContinuityState): ActiveContinuityState? {
        if (RESIDUE_CLEANSE_TAG_REGEX.containsMatchIn(state.visualTag)) return null
        if (RESIDUE_STRONG_TAG_REGEX.containsMatchIn(state.visualTag)) {
            // 强态降为弱一级，保持原 scope：SCENE 强态下次同日转场再清，DAY 弱态可跨一次同日转场。
            return state.copy(visualTag = weakenResidueVisualTag(state.visualTag))
        }
        if (RESIDUE_WEAK_TAG_REGEX.containsMatchIn(state.visualTag)) {
            return if (state.scope == PersistenceScope.SCENE) null else state
        }
        return if (state.scope == PersistenceScope.SCENE) null else state
    }

    /** 局部体表汗液/潮红/发丝凌乱衰减：强态先弱化为薄汗/淡红/微乱，弱态跨场逐步消退。 */
    private fun decayBodySurfaceMakeup(state: ActiveContinuityState): ActiveContinuityState? {
        if (RESIDUE_CLEANSE_TAG_REGEX.containsMatchIn(state.visualTag)) return null
        if (!MAKEUP_SWEAT_OR_FLUSH_REGEX.containsMatchIn(state.visualTag)) {
            return if (state.scope == PersistenceScope.SCENE) null else state
        }
        if (MAKEUP_WEAK_SURFACE_REGEX.containsMatchIn(state.visualTag)) {
            return if (state.scope == PersistenceScope.SCENE) null else state
        }
        val weakened = state.visualTag
            .replace("香汗淋漓", "薄汗")
            .replace("大汗淋漓", "薄汗")
            .replace("汗流浃背", "微汗")
            .replace("汗湿", "薄汗")
            .replace("一身冷汗", "额角薄汗")
            .replace("一身热汗", "微汗")
            .replace("一身汗", "微汗")
            .replace("潮红未退", "淡淡红晕")
            .replace("红晕未退", "淡淡红晕")
            .replace("潮红", "淡红")
            .replace("绯红", "微红")
            .replace("头发凌乱", "几缕乱发")
            .replace("发丝凌乱", "几缕乱发")
            .replace("乱发披散", "几缕乱发")
        return state.copy(visualTag = weakened)
    }

    fun foldProject(input: ContinuityFoldInput): ContinuityFoldResult {
        val chaptersByEpisode = input.chapters
            .sortedWith(compareBy<ChapterContinuityEvents>({ it.episodeNumber }, { it.updatedAtMs }, { it.episodeId }))
            .associateBy { it.episodeNumber }

        val overridesByEpisode = input.shotOverrides
            .groupBy { it.episodeNumber }
            .mapValues { (_, list) ->
                list.sortedWith(compareBy<ShotContinuityOverride>({ it.shotIndex }, { it.updatedAtMs }, { it.id }))
            }

        val allEpisodes = sortedSetOf<Int>()
        allEpisodes.addAll(chaptersByEpisode.keys)
        allEpisodes.addAll(input.shotsByEpisode.keys)
        allEpisodes.addAll(overridesByEpisode.keys)

        val upperBound = input.upToEpisodeNumber
        val boundedEpisodes = if (upperBound != null) allEpisodes.filter { it <= upperBound } else allEpisodes.toList()
        if (boundedEpisodes.isEmpty()) {
            return ContinuityFoldResult(emptyMap(), emptyMap())
        }

        val effectiveTargetEp = upperBound ?: boundedEpisodes.last()
        val activeBaseline = input.baselines
            .filter { it.effectiveFromEpisode <= effectiveTargetEp }
            .maxWithOrNull(compareBy<ArcBaselineCheckpoint>({ it.effectiveFromEpisode }, { it.updatedAtMs }, { it.id }))

        val startEpisode = activeBaseline?.effectiveFromEpisode ?: boundedEpisodes.first()
        val episodesToFold = boundedEpisodes.filter { it >= startEpisode }
        if (episodesToFold.isEmpty()) {
            return ContinuityFoldResult(emptyMap(), emptyMap())
        }

        val costumeProfile = resolveCostumeDecayProfile(input.genre)
        val presetsById = input.sceneCameraPresets.associateBy { it.presetId }
        val presetsByScene = input.sceneCameraPresets.groupBy { it.sceneId }
        val legacyEntries = mapLegacyManualEntries(input.legacyManualEntries, input.characterNameToId)

        var mainStateMap = LinkedHashMap<String, ActiveContinuityState>()
        if (activeBaseline != null) {
            val defaultLabel = activeBaseline.label.ifBlank { "第${activeBaseline.effectiveFromEpisode}话基线" }
            for (st in activeBaseline.baselineStates) {
                val normalizedKey = ContinuitySlotKey.build(st.category, st.subjectId, st.slotSuffix)
                val provenance = if (st.provenance.kind == StateProvenanceKind.ARC_BASELINE) {
                    st.provenance
                } else {
                    StateProvenance(
                        kind = StateProvenanceKind.ARC_BASELINE,
                        sourceEpisodeNumber = activeBaseline.effectiveFromEpisode,
                        sourceEventId = activeBaseline.id,
                        badgeLabel = defaultLabel
                    )
                }
                mainStateMap[normalizedKey] = st.copy(slotKey = normalizedKey, provenance = provenance)
            }
        }

        val pinnedSlots = HashSet<String>()
        // slotKey -> 触发 CLEAR_FROM_THIS_SHOT 的话数，用于压制起始话数 <= clearEp 的旧 MANUAL 条目
        val clearedByOverrideAtEp = HashMap<String, Int>()
        // 预扫描 Season Rebase 基线之前触发过的 CLEAR_FROM_THIS_SHOT，防止被截断的历史清除记录丢失导致旧 MANUAL 条目复活
        for (ov in input.shotOverrides) {
            if (ov.episodeNumber < startEpisode && ov.action == ShotOverrideAction.CLEAR_FROM_THIS_SHOT) {
                val prevClear = clearedByOverrideAtEp[ov.slotKey]
                if (prevClear == null || ov.episodeNumber > prevClear) {
                    clearedByOverrideAtEp[ov.slotKey] = ov.episodeNumber
                }
            }
        }

        val resolvedByShot = LinkedHashMap<Pair<Int, Int>, ResolvedShotContinuity>()
        val episodeEndStates = LinkedHashMap<Int, List<ActiveContinuityState>>()

        // 旧 MANUAL 条目仅在锁生效锚点之后、尚未被同槽位更新 deltaEvent 覆盖时优先；
        // 一旦锚点之后出现新的 SET/UPDATE/CLEAR（含后续话换装/褪衣），立即让位且不回跳。
        val mainlineDeltaPosBySlot = HashMap<String, Pair<Int, Int>>()
        val legacyAnchorPosById = HashMap<String, Pair<Int, Int>>()
        val supersededLegacyIds = HashSet<String>()
        fun legacyIdentityOf(legacy: MappedLegacyEntry): String =
            "${legacy.slotKey}|${legacy.startEpisodeIndex}|${legacy.endEpisodeIndex}|${legacy.state.provenance.sourceEventId}"

        var previousSceneId = ""
        var previousChapterTailAnchor = ""
        var previousEpisodeNumber: Int? = null
        var previousShotStates: Map<String, ActiveContinuityState>? = null

        for (episodeNumber in episodesToFold) {
            val chapter = chaptersByEpisode[episodeNumber]
            val episodeOverrides = overridesByEpisode[episodeNumber].orEmpty()
            val overridesByShot = episodeOverrides.groupBy { it.shotIndex }
            val eventsSorted = chapter?.events.orEmpty()
                .sortedWith(compareBy<ContinuityDeltaEvent>({ it.shotIndex }, { it.id }))
            val eventsByShot = eventsSorted.groupBy { it.shotIndex }
            val sceneBlocks = chapter?.sceneBlocks.orEmpty()
                .sortedWith(compareBy<SceneBlock>({ it.startShotIndex }, { it.endShotIndex }, { it.blockId }))

            val shotMetas = resolveEpisodeShots(
                episodeNumber = episodeNumber,
                chapter = chapter,
                providedShots = input.shotsByEpisode[episodeNumber].orEmpty(),
                eventsSorted = eventsSorted,
                sceneBlocks = sceneBlocks,
                overrides = episodeOverrides
            )

            val chapterEpisodeId = chapter?.episodeId?.takeIf { it.isNotBlank() }
                ?: shotMetas.firstOrNull { it.episodeId.isNotBlank() }?.episodeId
                ?: ""

            // 将上一话本话触发的事件翻转为 INHERITED_PREV_EPISODE 来源角标
            if (previousEpisodeNumber != null && previousEpisodeNumber != episodeNumber) {
                promoteToInheritedProvenance(mainStateMap, previousEpisodeNumber)
            }

            // 以 Baseline 作为起点的那一话保留基线状态，不立即对基线做章首衰减
            val isBaselineStartEpisode = activeBaseline != null && episodeNumber == activeBaseline.effectiveFromEpisode
            val openingTransition = chapter?.openingTransition ?: SceneTransitionType.SEAMLESS
            val chapterHasShotMetadata = input.shotsByEpisode[episodeNumber].orEmpty().isNotEmpty()
            val chapterPresentChars: Set<String>? = if (chapterHasShotMetadata) {
                buildPresentCharacterSet(shotMetas, eventsSorted)
            } else {
                null
            }

            val isWholeChapterFlashback = openingTransition == SceneTransitionType.FLASHBACK && sceneBlocks.isEmpty()
            var wholeChapterMainBackup: LinkedHashMap<String, ActiveContinuityState>? = null
            var wholeChapterPrevSceneId: String? = null
            if (isWholeChapterFlashback) {
                wholeChapterMainBackup = LinkedHashMap(mainStateMap)
                wholeChapterPrevSceneId = previousSceneId
            } else if (!isBaselineStartEpisode && previousEpisodeNumber != null) {
                val firstSceneId = sceneBlocks.firstOrNull()?.sceneId?.ifBlank { "" }
                    ?: shotMetas.firstOrNull()?.sceneId.orEmpty()
                val sceneChangedAtOpen = previousSceneId.isNotBlank() && firstSceneId.isNotBlank() && previousSceneId != firstSceneId
                mainStateMap = decayStateMap(
                    stateMap = mainStateMap,
                    transition = openingTransition,
                    costumeProfile = costumeProfile,
                    sceneChanged = sceneChangedAtOpen,
                    presentCharacterIds = chapterPresentChars,
                    pinnedSlots = pinnedSlots
                )
            }

            var activeBlock: SceneBlock? = null
            var flashbackMainBackup: LinkedHashMap<String, ActiveContinuityState>? = null
            var flashbackStateMap: LinkedHashMap<String, ActiveContinuityState>? = null
            var flashbackPreviousSceneId: String? = null
            val flashbackModifiedSlots = HashSet<String>()
            var lastProcessedEventShotIndex = Int.MIN_VALUE
            val firstShotIndex = shotMetas.firstOrNull()?.shotIndex

            for (shotMeta in shotMetas) {
                val shotIndex = shotMeta.shotIndex
                val matchedBlock = sceneBlocks.firstOrNull { shotIndex in it.startShotIndex..it.endShotIndex }
                var enteredNonSeamlessBlock = false

                if (matchedBlock != activeBlock) {
                    // 离开回忆沙箱：原样恢复主线快照与主线场景ID，绝不污染后续镜头与章节
                    if (activeBlock?.isFlashback == true) {
                        flashbackMainBackup?.let { mainStateMap = it }
                        flashbackPreviousSceneId?.let { previousSceneId = it }
                        flashbackMainBackup = null
                        flashbackStateMap = null
                        flashbackPreviousSceneId = null
                        flashbackModifiedSlots.clear()
                        enteredNonSeamlessBlock = true
                    }
                    val isFirstBlockOfEpisode = activeBlock == null
                    activeBlock = matchedBlock
                    if (matchedBlock != null) {
                        val blockSceneId = matchedBlock.sceneId.ifBlank { shotMeta.sceneId }
                        val blockSceneChanged = previousSceneId.isNotBlank() &&
                            blockSceneId.isNotBlank() &&
                            previousSceneId != blockSceneId
                        if (matchedBlock.isFlashback) {
                            flashbackMainBackup = LinkedHashMap(mainStateMap)
                            flashbackStateMap = LinkedHashMap(mainStateMap)
                            flashbackPreviousSceneId = previousSceneId
                            flashbackModifiedSlots.clear()
                            enteredNonSeamlessBlock = true
                        } else {
                            // 首块若与章首转场相同，避免对同一边界重复衰减
                            val shouldApplyBlockTransition = if (isFirstBlockOfEpisode) {
                                !isBaselineStartEpisode &&
                                    matchedBlock.transitionFromPrev != SceneTransitionType.SEAMLESS &&
                                    matchedBlock.transitionFromPrev != openingTransition
                            } else {
                                true
                            }
                            if (shouldApplyBlockTransition) {
                                val blockShots = shotMetas.filter { it.shotIndex in matchedBlock.startShotIndex..matchedBlock.endShotIndex }
                                val blockEvents = eventsSorted.filter { it.shotIndex in matchedBlock.startShotIndex..matchedBlock.endShotIndex }
                                val blockPresentChars = if (chapterHasShotMetadata) {
                                    buildPresentCharacterSet(blockShots, blockEvents)
                                } else {
                                    null
                                }
                                mainStateMap = decayStateMap(
                                    stateMap = mainStateMap,
                                    transition = matchedBlock.transitionFromPrev,
                                    costumeProfile = costumeProfile,
                                    sceneChanged = blockSceneChanged,
                                    presentCharacterIds = blockPresentChars,
                                    pinnedSlots = pinnedSlots
                                )
                                if (matchedBlock.transitionFromPrev != SceneTransitionType.SEAMLESS) {
                                    enteredNonSeamlessBlock = true
                                }
                            } else if (blockSceneChanged && !isBaselineStartEpisode) {
                                // 同一转场下仅发生换景时仍清理旧场景天气/状态
                                mainStateMap = decayStateMap(
                                    stateMap = mainStateMap,
                                    transition = SceneTransitionType.SEAMLESS,
                                    costumeProfile = costumeProfile,
                                    sceneChanged = true,
                                    presentCharacterIds = chapterPresentChars,
                                    pinnedSlots = pinnedSlots
                                )
                            }
                        }
                    }
                }

                val inFlashback = isWholeChapterFlashback || activeBlock?.isFlashback == true
                val effectiveSceneId = activeBlock?.sceneId?.ifBlank { shotMeta.sceneId } ?: shotMeta.sceneId
                val sceneChanged = previousSceneId.isNotBlank() &&
                    effectiveSceneId.isNotBlank() &&
                    previousSceneId != effectiveSceneId

                if (!inFlashback && sceneChanged && matchedBlock == null) {
                    mainStateMap = decayStateMap(
                        stateMap = mainStateMap,
                        transition = SceneTransitionType.SEAMLESS,
                        costumeProfile = costumeProfile,
                        sceneChanged = true,
                        presentCharacterIds = chapterPresentChars,
                        pinnedSlots = pinnedSlots
                    )
                }

                val workingMap = if (inFlashback && flashbackStateMap != null) flashbackStateMap else mainStateMap

                // 应用本镜及之前尚未应用的事件（严格不倒灌到前置镜头）
                val pendingEventShots = eventsByShot.keys
                    .filter { it > lastProcessedEventShotIndex && it <= shotIndex }
                    .sorted()
                for (eventShot in pendingEventShots) {
                    for (event in eventsByShot[eventShot].orEmpty()) {
                        val appliedSlot = applyDeltaEvent(
                            targetMap = workingMap,
                            event = event,
                            episodeNumber = episodeNumber,
                            pinnedSlots = if (inFlashback) emptySet() else pinnedSlots
                        )
                        if (appliedSlot != null) {
                            if (inFlashback) {
                                flashbackModifiedSlots.add(appliedSlot)
                            } else {
                                mainlineDeltaPosBySlot[appliedSlot] = episodeNumber to eventShot
                            }
                        }
                    }
                    lastProcessedEventShotIndex = eventShot
                }

                // 应用单镜人工微操作
                val suppressedThisShot = HashSet<String>()
                for (override in overridesByShot[shotIndex].orEmpty()) {
                    when (override.action) {
                        ShotOverrideAction.SUPPRESS_THIS_SHOT -> {
                            suppressedThisShot.add(normalizeOverrideSlotKey(override))
                        }
                        ShotOverrideAction.CLEAR_FROM_THIS_SHOT -> {
                            val key = normalizeOverrideSlotKey(override)
                            workingMap.remove(key)
                            if (inFlashback) {
                                flashbackModifiedSlots.add(key)
                            } else {
                                pinnedSlots.remove(key)
                                clearedByOverrideAtEp[key] = episodeNumber
                                mainlineDeltaPosBySlot[key] = episodeNumber to shotIndex
                            }
                        }
                        ShotOverrideAction.PIN_FROM_THIS_SHOT -> {
                            val pinnedState = buildPinnedState(override, workingMap[normalizeOverrideSlotKey(override)], episodeNumber)
                            workingMap[pinnedState.slotKey] = pinnedState
                            if (inFlashback) {
                                flashbackModifiedSlots.add(pinnedState.slotKey)
                            } else {
                                pinnedSlots.add(pinnedState.slotKey)
                                clearedByOverrideAtEp.remove(pinnedState.slotKey)
                            }
                        }
                    }
                }

                // 叠加当前话生效的旧台账 MANUAL 高优先级条目（低于单镜 Override，高于 LLM 与继承态；不复活早于 Season Rebase 基线的历史条目）
                val effectiveMap = LinkedHashMap(workingMap)
                for (legacy in legacyEntries) {
                    if (activeBaseline != null && legacy.startEpisodeIndex < activeBaseline.effectiveFromEpisode) continue
                    if (episodeNumber < legacy.startEpisodeIndex) continue
                    if (legacy.endEpisodeIndex != null && episodeNumber > legacy.endEpisodeIndex) continue
                    val clearedAt = clearedByOverrideAtEp[legacy.slotKey]
                    if (clearedAt != null && legacy.startEpisodeIndex <= clearedAt) continue
                    if (legacy.slotKey in pinnedSlots) continue
                    if (inFlashback && legacy.slotKey in flashbackModifiedSlots) continue
                    val legacyId = legacyIdentityOf(legacy)
                    val anchorPos = legacyAnchorPosById.getOrPut(legacyId) { episodeNumber to shotIndex }
                    val latestDeltaPos = mainlineDeltaPosBySlot[legacy.slotKey]
                    val superseded = legacyId in supersededLegacyIds ||
                        (latestDeltaPos != null && isPositionAfter(latestDeltaPos, anchorPos))
                    if (superseded) {
                        if (!inFlashback) supersededLegacyIds.add(legacyId)
                        continue
                    }
                    effectiveMap[legacy.slotKey] = legacy.state
                }

                val activeStates = effectiveMap.values
                    .asSequence()
                    .filterNot { it.slotKey in suppressedThisShot }
                    .filter { isStateRelevantToScene(it, effectiveSceneId) }
                    .sortedWith(STATE_ORDER)
                    .toList()

                val activeCostumeVariantByChar = LinkedHashMap<String, String>()
                val activeAddresses = LinkedHashMap<String, String>()
                for (state in activeStates) {
                    if (state.reviewStatus == ReviewStatus.PENDING_REVIEW || state.reviewStatus == ReviewStatus.DISMISSED) {
                        continue
                    }
                    val variantId = state.variantId
                    if (state.category == ContinuityV2Category.COSTUME && !variantId.isNullOrBlank()) {
                        activeCostumeVariantByChar[state.subjectId] = variantId
                    }
                    if (state.category == ContinuityV2Category.RELATIONSHIP_ADDRESS &&
                        state.slotSuffix.isNotBlank() &&
                        state.visualTag.isNotBlank()
                    ) {
                        activeAddresses["${state.subjectId}->${state.slotSuffix}"] = state.visualTag
                    }
                }

                val prevMap = previousShotStates
                val deltaOnlyForI2I = if (prevMap == null || sceneChanged || enteredNonSeamlessBlock) {
                    activeStates
                } else {
                    activeStates.filter { state ->
                        val prev = prevMap[state.slotKey]
                        prev == null ||
                            prev.visualTag != state.visualTag ||
                            prev.numericTier != state.numericTier ||
                            prev.variantId != state.variantId
                    }
                }

                val recommendedAnchor = resolveRecommendedAnchor(
                    activeBlock = activeBlock,
                    effectiveSceneId = effectiveSceneId,
                    openingTransition = openingTransition,
                    isEpisodeOpeningShot = shotIndex == firstShotIndex,
                    previousChapterTailAnchor = previousChapterTailAnchor,
                    presetsById = presetsById,
                    presetsByScene = presetsByScene
                )

                resolvedByShot[episodeNumber to shotIndex] = ResolvedShotContinuity(
                    episodeId = shotMeta.episodeId.ifBlank { chapterEpisodeId },
                    episodeNumber = episodeNumber,
                    shotIndex = shotIndex,
                    sceneBlock = activeBlock,
                    activeStates = activeStates,
                    activeCostumeVariantByChar = activeCostumeVariantByChar,
                    deltaOnlyForI2I = deltaOnlyForI2I,
                    activeAddresses = activeAddresses,
                    lightDirection = activeBlock?.lightDirection ?: LightDirection.AUTO,
                    colorScriptId = activeBlock?.colorScriptId.orEmpty(),
                    stageLeftCharacterIds = activeBlock?.stageLeftCharacterIds.orEmpty(),
                    stageRightCharacterIds = activeBlock?.stageRightCharacterIds.orEmpty(),
                    shotPriorityTier = chapter?.shotPriorities?.get(shotIndex) ?: ShotPriorityTier.TRANSITION_SHOT,
                    recommendedAnchorImagePath = recommendedAnchor,
                    isFlashback = inFlashback
                )

                previousShotStates = activeStates.associateBy { it.slotKey }
                if (effectiveSceneId.isNotBlank()) {
                    previousSceneId = effectiveSceneId
                }
            }

            // 应用 shotIndex 大于本话末镜的尾部事件（若有），保证章末快照完整
            val tailEventShots = eventsByShot.keys
                .filter { it > lastProcessedEventShotIndex }
                .sorted()
            val tailInFlashback = isWholeChapterFlashback || (activeBlock?.isFlashback == true && flashbackStateMap != null)
            val tailTargetMap = if (activeBlock?.isFlashback == true && flashbackStateMap != null) {
                flashbackStateMap
            } else {
                mainStateMap
            }
            for (eventShot in tailEventShots) {
                for (event in eventsByShot[eventShot].orEmpty()) {
                    val appliedSlot = applyDeltaEvent(
                        targetMap = tailTargetMap,
                        event = event,
                        episodeNumber = episodeNumber,
                        pinnedSlots = if (tailInFlashback) emptySet() else pinnedSlots
                    )
                    if (appliedSlot != null && !tailInFlashback) {
                        mainlineDeltaPosBySlot[appliedSlot] = episodeNumber to eventShot
                    }
                }
            }

            // 章末若仍处于回忆沙箱，必须恢复主线快照与场景ID防止污染下一章
            if (activeBlock?.isFlashback == true && flashbackMainBackup != null) {
                mainStateMap = flashbackMainBackup
                flashbackPreviousSceneId?.let { previousSceneId = it }
            }
            if (isWholeChapterFlashback && wholeChapterMainBackup != null) {
                mainStateMap = wholeChapterMainBackup
                wholeChapterPrevSceneId?.let { previousSceneId = it }
            }

            // 计算章末主线快照（含当前话生效的旧 MANUAL 条目，供 UI 与 Season Rebase 固化使用）
            val endSnapshotMap = LinkedHashMap(mainStateMap)
            for (legacy in legacyEntries) {
                if (activeBaseline != null && legacy.startEpisodeIndex < activeBaseline.effectiveFromEpisode) continue
                if (episodeNumber < legacy.startEpisodeIndex) continue
                if (legacy.endEpisodeIndex != null && episodeNumber > legacy.endEpisodeIndex) continue
                val clearedAt = clearedByOverrideAtEp[legacy.slotKey]
                if (clearedAt != null && legacy.startEpisodeIndex <= clearedAt) continue
                if (legacy.slotKey in pinnedSlots) continue
                val legacyId = legacyIdentityOf(legacy)
                val anchorPos = legacyAnchorPosById.getOrPut(legacyId) {
                    legacy.startEpisodeIndex to (shotMetas.firstOrNull()?.shotIndex ?: 1)
                }
                val latestDeltaPos = mainlineDeltaPosBySlot[legacy.slotKey]
                val superseded = legacyId in supersededLegacyIds ||
                    (latestDeltaPos != null && isPositionAfter(latestDeltaPos, anchorPos))
                if (superseded) continue
                endSnapshotMap[legacy.slotKey] = legacy.state
            }
            episodeEndStates[episodeNumber] = endSnapshotMap.values.sortedWith(STATE_ORDER)

            if (chapter != null && chapter.tailAnchorImagePath.isNotBlank()) {
                previousChapterTailAnchor = chapter.tailAnchorImagePath
            }
            previousEpisodeNumber = episodeNumber
        }

        return ContinuityFoldResult(
            resolvedByShot = resolvedByShot,
            episodeEndStates = episodeEndStates
        )
    }

    private fun resolveCostumeDecayProfile(genre: DramaGenre): CostumeDecayProfile = when (genre) {
        DramaGenre.DOMINEERING_CEO,
        DramaGenre.HISTORICAL_EPIC -> CostumeDecayProfile.FREQUENT_CHANGE

        DramaGenre.XIANXIA_FANTASY,
        DramaGenre.GOD_OF_WAR,
        DramaGenre.SCI_FI_EPIC,
        DramaGenre.CYBER_SCI_FI -> CostumeDecayProfile.ARC_PERSISTENT

        else -> CostumeDecayProfile.STANDARD
    }

    private fun isCharacterScoped(category: ContinuityV2Category): Boolean = when (category) {
        ContinuityV2Category.COSTUME,
        ContinuityV2Category.INJURY_MAKEUP,
        ContinuityV2Category.DAMAGE_TIER,
        ContinuityV2Category.PROP,
        ContinuityV2Category.AGE_STAGE,
        ContinuityV2Category.RELATIONSHIP_ADDRESS,
        ContinuityV2Category.INTIMATE_RESIDUE -> true

        ContinuityV2Category.WEATHER_TIME,
        ContinuityV2Category.LOCATION_STATE,
        ContinuityV2Category.ARENA_DESTRUCTION -> false
    }

    private fun decayStateMap(
        stateMap: LinkedHashMap<String, ActiveContinuityState>,
        transition: SceneTransitionType,
        costumeProfile: CostumeDecayProfile,
        sceneChanged: Boolean,
        presentCharacterIds: Set<String>?,
        pinnedSlots: Set<String>
    ): LinkedHashMap<String, ActiveContinuityState> {
        val next = LinkedHashMap<String, ActiveContinuityState>(stateMap.size)
        for ((key, state) in stateMap) {
            // 单镜 PIN 锁定的状态不受自动转场衰减影响，需显式 CLEAR 或新 PIN 解除
            if (key in pinnedSlots) {
                next[key] = state
                continue
            }
            val survived = applyTransitionDecay(
                state = state,
                transition = transition,
                costumeProfile = costumeProfile,
                sceneChanged = sceneChanged,
                presentCharacterIds = presentCharacterIds
            )
            if (survived != null) {
                next[key] = survived
            }
        }
        return next
    }

    private fun applyTransitionDecay(
        state: ActiveContinuityState,
        transition: SceneTransitionType,
        costumeProfile: CostumeDecayProfile,
        sceneChanged: Boolean,
        presentCharacterIds: Set<String>?
    ): ActiveContinuityState? {
        if (transition == SceneTransitionType.SEAMLESS) {
            return if (sceneChanged &&
                (state.category == ContinuityV2Category.WEATHER_TIME || state.category == ContinuityV2Category.LOCATION_STATE)
            ) {
                null
            } else {
                state
            }
        }

        if (transition == SceneTransitionType.POV_SWITCH) {
            return when (state.category) {
                ContinuityV2Category.WEATHER_TIME,
                ContinuityV2Category.LOCATION_STATE -> null
                else -> state
            }
        }

        // PERMANENT 跨场/跨日/跨年始终继承
        if (state.scope == PersistenceScope.PERMANENT) {
            return state
        }

        // 角色独立时钟：非全局 TIME_SKIP 下，未出场角色原样冻结
        if (transition != SceneTransitionType.TIME_SKIP &&
            presentCharacterIds != null &&
            isCharacterScoped(state.category) &&
            state.subjectId != ContinuitySlotKey.GLOBAL_SUBJECT &&
            state.subjectId !in presentCharacterIds
        ) {
            return state
        }

        return when (transition) {
            SceneTransitionType.SAME_DAY_LATER -> when (state.category) {
                ContinuityV2Category.AGE_STAGE,
                ContinuityV2Category.RELATIONSHIP_ADDRESS -> state

                ContinuityV2Category.COSTUME -> when (costumeProfile) {
                    CostumeDecayProfile.FREQUENT_CHANGE ->
                        state.copy(reviewStatus = ReviewStatus.PENDING_REVIEW)
                    CostumeDecayProfile.ARC_PERSISTENT -> state
                    CostumeDecayProfile.STANDARD ->
                        if (state.scope == PersistenceScope.SCENE) null else state
                }

                ContinuityV2Category.INJURY_MAKEUP ->
                    decayBodySurfaceMakeup(state)

                ContinuityV2Category.INTIMATE_RESIDUE ->
                    decayIntimateResidueOnSameDayLater(state)

                ContinuityV2Category.DAMAGE_TIER,
                ContinuityV2Category.ARENA_DESTRUCTION -> null

                ContinuityV2Category.PROP ->
                    if (state.scope == PersistenceScope.ARC) state else null

                ContinuityV2Category.WEATHER_TIME,
                ContinuityV2Category.LOCATION_STATE -> null
            }

            SceneTransitionType.NEXT_DAY -> when (state.category) {
                ContinuityV2Category.AGE_STAGE,
                ContinuityV2Category.RELATIONSHIP_ADDRESS -> state

                ContinuityV2Category.COSTUME -> when (costumeProfile) {
                    CostumeDecayProfile.FREQUENT_CHANGE -> null
                    CostumeDecayProfile.ARC_PERSISTENT -> state
                    CostumeDecayProfile.STANDARD ->
                        if (state.scope == PersistenceScope.ARC) state else null
                }

                ContinuityV2Category.INJURY_MAKEUP ->
                    if (state.scope == PersistenceScope.ARC) state else null

                ContinuityV2Category.INTIMATE_RESIDUE ->
                    if (state.scope == PersistenceScope.ARC || state.scope == PersistenceScope.PERMANENT) state else null

                ContinuityV2Category.DAMAGE_TIER,
                ContinuityV2Category.ARENA_DESTRUCTION -> null

                ContinuityV2Category.PROP ->
                    if (state.scope == PersistenceScope.ARC) state else null

                ContinuityV2Category.WEATHER_TIME,
                ContinuityV2Category.LOCATION_STATE -> null
            }

            SceneTransitionType.TIME_SKIP -> when (state.category) {
                ContinuityV2Category.AGE_STAGE,
                ContinuityV2Category.RELATIONSHIP_ADDRESS -> state

                ContinuityV2Category.COSTUME -> when (costumeProfile) {
                    CostumeDecayProfile.FREQUENT_CHANGE -> null
                    CostumeDecayProfile.ARC_PERSISTENT ->
                        state.copy(reviewStatus = ReviewStatus.PENDING_REVIEW)
                    CostumeDecayProfile.STANDARD ->
                        if (state.scope == PersistenceScope.ARC) {
                            state.copy(reviewStatus = ReviewStatus.PENDING_REVIEW)
                        } else {
                            null
                        }
                }

                ContinuityV2Category.INJURY_MAKEUP ->
                    if (state.scope == PersistenceScope.ARC) {
                        state.copy(reviewStatus = ReviewStatus.PENDING_REVIEW)
                    } else {
                        null
                    }

                ContinuityV2Category.INTIMATE_RESIDUE ->
                    if (state.scope == PersistenceScope.PERMANENT) state else null

                ContinuityV2Category.DAMAGE_TIER,
                ContinuityV2Category.ARENA_DESTRUCTION -> null

                ContinuityV2Category.PROP ->
                    if (state.scope == PersistenceScope.ARC) state else null

                ContinuityV2Category.WEATHER_TIME,
                ContinuityV2Category.LOCATION_STATE -> null
            }

            SceneTransitionType.FLASHBACK,
            SceneTransitionType.SEAMLESS,
            SceneTransitionType.POV_SWITCH -> state
        }
    }

    private fun applyDeltaEvent(
        targetMap: LinkedHashMap<String, ActiveContinuityState>,
        event: ContinuityDeltaEvent,
        episodeNumber: Int,
        pinnedSlots: Set<String>
    ): String? {
        if (event.reviewStatus == ReviewStatus.DISMISSED) return null
        val slotKey = ContinuitySlotKey.build(event.category, event.subjectId, event.slotSuffix)
        if (slotKey in pinnedSlots) return null

        if (event.op == ContinuityDeltaOp.CLEAR) {
            targetMap.remove(slotKey)
            return slotKey
        }

        val cleanSubjectId = event.subjectId.trim().ifEmpty { ContinuitySlotKey.GLOBAL_SUBJECT }
        val cleanSuffix = event.slotSuffix.trim()
        val prev = targetMap[slotKey]
        val mergedVisualTag = if (event.category == ContinuityV2Category.COSTUME && prev != null) {
            mergeCostumeTagKeepingGarmentAnchor(prev.visualTag, event.visualTag)
        } else {
            event.visualTag.trim()
        }

        // 战损与场地破损阶梯：连续战斗中只升不降（显式 CLEAR 或休整转场除外）
        if ((event.category == ContinuityV2Category.DAMAGE_TIER || event.category == ContinuityV2Category.ARENA_DESTRUCTION) &&
            prev != null
        ) {
            val prevTier = prev.numericTier ?: 0
            val nextTier = event.numericTier ?: prevTier
            if (nextTier < prevTier || (event.numericTier == null && prev.numericTier != null && event.visualTag.isBlank())) {
                return null
            }
            val mergedTag = event.visualTag.trim().ifEmpty { prev.visualTag }
            targetMap[slotKey] = prev.copy(
                visualTag = mergedTag,
                numericTier = maxOf(prevTier, nextTier),
                scope = event.scope,
                salience = event.salience,
                reviewStatus = event.reviewStatus,
                provenance = StateProvenance(
                    kind = StateProvenanceKind.CURRENT_EPISODE_EVENT,
                    sourceEpisodeNumber = episodeNumber,
                    sourceShotIndex = event.shotIndex,
                    sourceEventId = event.id,
                    badgeLabel = "第${event.shotIndex}镜触发"
                )
            )
            return slotKey
        }

        targetMap[slotKey] = ActiveContinuityState(
            slotKey = slotKey,
            category = event.category,
            subjectId = cleanSubjectId,
            subjectName = event.subjectName.trim().ifEmpty { cleanSubjectId },
            slotSuffix = cleanSuffix,
            visualTag = mergedVisualTag,
            numericTier = event.numericTier,
            variantId = event.variantId?.trim()?.takeIf { it.isNotEmpty() },
            scope = event.scope,
            salience = event.salience,
            reviewStatus = event.reviewStatus,
            provenance = StateProvenance(
                kind = StateProvenanceKind.CURRENT_EPISODE_EVENT,
                sourceEpisodeNumber = episodeNumber,
                sourceShotIndex = event.shotIndex,
                sourceEventId = event.id,
                badgeLabel = "第${event.shotIndex}镜触发"
            )
        )
        return slotKey
    }

    private val GARMENT_NOUN_FOR_MERGE_REGEX = Regex(
        "风衣|西装|西服|礼服|长袍|战甲|铠甲|校服|白裙|黑裙|红裙|长裙|短裙|裙子|连衣裙|雨衣|外套|斗篷|大衣|夹克|衬衫|卫衣|毛衣|制服|睡衣|道袍|汉服|旗袍|婚纱|婚服|工装|丝袜|裤袜|内衣|胸衣|背心|T恤|长裤|短裤|牛仔裤"
    )
    private val STOCKING_DAMAGE_FOR_MERGE_REGEX = Regex("(?:丝袜|裤袜)(?:破损|勾丝|撕裂|破洞|扯破)")
    private val COSTUME_MODIFIER_ONLY_REGEX = Regex(
        "^(?:衣着)?(?:微乱|凌乱|凌乱不堪|衣衫不整|领口微散|领口松散|领口敞开|衣襟敞开|湿透|微湿|半湿|染血|沾血|污渍|泥渍|撕裂|破损|扯开|被扯开|半褪|滑落|汗湿)[了]?$"
    )

    /**
     * COSTUME 单槽合并保护：若新事件仅描述「衣衫凌乱/湿透/破损」等状态修饰而无明确衣物名词，
     * 保留前序服装锚点（如「黑色风衣（衣摆微湿）」），避免基础穿搭被裸状态词覆盖丢失。
     */
    private fun mergeCostumeTagKeepingGarmentAnchor(prevTag: String, newTag: String): String {
        val prevClean = prevTag.trim()
        val newClean = newTag.trim()
        if (newClean.isEmpty()) return prevClean
        if (prevClean.isEmpty()) return newClean
        if (GARMENT_NOUN_FOR_MERGE_REGEX.containsMatchIn(newClean) &&
            !STOCKING_DAMAGE_FOR_MERGE_REGEX.containsMatchIn(newClean)
        ) {
            return newClean
        }
        val looksLikePureModifier = COSTUME_MODIFIER_ONLY_REGEX.containsMatchIn(newClean) ||
            STOCKING_DAMAGE_FOR_MERGE_REGEX.containsMatchIn(newClean) ||
            (newClean.length <= 14 && Regex("凌乱|湿透|微湿|破损|染血|沾血|扯开|敞开|撕裂|勾丝|半褪|滑落|汗湿").containsMatchIn(newClean) &&
                !Regex("换|穿|脱|卸|褪下|取").containsMatchIn(newClean))
        if (!looksLikePureModifier) return newClean
        // 防止在括号修饰上无限嵌套膨胀
        val basePart = prevClean.substringBefore('（').trim().ifEmpty { prevClean }
        val existingMod = prevClean.substringAfter('（', "").substringBefore('）').trim()
        val mergedMod = if (existingMod.isNotEmpty()) "$existingMod，$newClean" else newClean
        return "${basePart}（${mergedMod.take(28)}）".take(72)
    }

    private fun promoteToInheritedProvenance(
        stateMap: LinkedHashMap<String, ActiveContinuityState>,
        prevEpisodeNumber: Int
    ) {
        for ((key, state) in stateMap.entries.toList()) {
            if (state.provenance.kind == StateProvenanceKind.CURRENT_EPISODE_EVENT) {
                val srcEp = state.provenance.sourceEpisodeNumber.takeIf { it > 0 } ?: prevEpisodeNumber
                stateMap[key] = state.copy(
                    provenance = state.provenance.copy(
                        kind = StateProvenanceKind.INHERITED_PREV_EPISODE,
                        badgeLabel = "承接第${srcEp}话"
                    )
                )
            }
        }
    }

    private fun normalizeOverrideSlotKey(override: ShotContinuityOverride): String {
        val rawKey = override.slotKey.trim()
        val category = override.pinnedCategory ?: ContinuitySlotKey.parseCategory(rawKey)
        if (category == null) return rawKey
        val subjectId = override.pinnedSubjectId.trim().ifEmpty { ContinuitySlotKey.parseSubjectId(rawKey) }
        val suffix = override.pinnedSlotSuffix.trim().ifEmpty { ContinuitySlotKey.parseSuffix(rawKey) }
        return ContinuitySlotKey.build(category, subjectId, suffix)
    }

    private fun buildPinnedState(
        override: ShotContinuityOverride,
        existing: ActiveContinuityState?,
        episodeNumber: Int
    ): ActiveContinuityState {
        val rawKey = override.slotKey.trim()
        val category = override.pinnedCategory
            ?: ContinuitySlotKey.parseCategory(rawKey)
            ?: existing?.category
            ?: ContinuityV2Category.COSTUME
        val subjectId = override.pinnedSubjectId.trim()
            .ifEmpty { existing?.subjectId.orEmpty() }
            .ifEmpty { ContinuitySlotKey.parseSubjectId(rawKey) }
        val slotSuffix = override.pinnedSlotSuffix.trim()
            .ifEmpty { existing?.slotSuffix.orEmpty() }
            .ifEmpty { ContinuitySlotKey.parseSuffix(rawKey) }
        val normalizedKey = ContinuitySlotKey.build(category, subjectId, slotSuffix)
        return ActiveContinuityState(
            slotKey = normalizedKey,
            category = category,
            subjectId = subjectId,
            subjectName = override.pinnedSubjectName.trim()
                .ifEmpty { existing?.subjectName.orEmpty() }
                .ifEmpty { subjectId },
            slotSuffix = slotSuffix,
            visualTag = override.pinnedVisualTag.trim().ifEmpty { existing?.visualTag.orEmpty() },
            numericTier = override.pinnedNumericTier ?: existing?.numericTier,
            variantId = override.pinnedVariantId?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.variantId,
            scope = override.pinnedScope,
            salience = SalienceLevel.HIGH,
            reviewStatus = ReviewStatus.CONFIRMED,
            provenance = StateProvenance(
                kind = StateProvenanceKind.SHOT_OVERRIDE_PIN,
                sourceEpisodeNumber = episodeNumber,
                sourceShotIndex = override.shotIndex,
                sourceEventId = override.id,
                badgeLabel = "手动锁"
            )
        )
    }

    private fun mapLegacyManualEntries(
        legacyManualEntries: List<ContinuityEntry>,
        characterNameToId: Map<String, String>
    ): List<MappedLegacyEntry> {
        if (legacyManualEntries.isEmpty()) return emptyList()
        val normalizedNameMap = LinkedHashMap<String, String>(characterNameToId.size)
        for ((name, id) in characterNameToId) {
            val cleanName = CharacterNameMatcher.normalizeDedupKey(name)
            val cleanId = id.trim()
            if (cleanName.isNotEmpty() && cleanId.isNotEmpty()) {
                normalizedNameMap[cleanName] = cleanId
            }
        }
        return legacyManualEntries
            .filter { it.origin == ContinuityOrigin.MANUAL && it.isActive && it.description.isNotBlank() }
            .sortedWith(compareBy<ContinuityEntry>({ it.startEpisodeIndex }, { it.updatedAtMs }, { it.id }))
            .map { entry ->
                val v2Category = when (entry.category) {
                    ContinuityCategory.COSTUME -> ContinuityV2Category.COSTUME
                    ContinuityCategory.INJURY_MAKEUP -> ContinuityV2Category.INJURY_MAKEUP
                    ContinuityCategory.PROP -> ContinuityV2Category.PROP
                    ContinuityCategory.WEATHER_TIME -> ContinuityV2Category.WEATHER_TIME
                    ContinuityCategory.LOCATION_STATE -> ContinuityV2Category.LOCATION_STATE
                    ContinuityCategory.AGE_STAGE -> ContinuityV2Category.AGE_STAGE
                }
                val rawSubject = entry.subjectName.trim()
                val subjectId = if (v2Category == ContinuityV2Category.WEATHER_TIME) {
                    ContinuitySlotKey.GLOBAL_SUBJECT
                } else {
                    normalizedNameMap[CharacterNameMatcher.normalizeDedupKey(rawSubject)]
                    ?: rawSubject.ifEmpty { ContinuitySlotKey.GLOBAL_SUBJECT }
                }
                val slotSuffix = if (v2Category == ContinuityV2Category.PROP) entry.description.trim() else ""
                val slotKey = ContinuitySlotKey.build(v2Category, subjectId, slotSuffix)
                MappedLegacyEntry(
                    slotKey = slotKey,
                    startEpisodeIndex = entry.startEpisodeIndex,
                    endEpisodeIndex = entry.endEpisodeIndex,
                    state = ActiveContinuityState(
                        slotKey = slotKey,
                        category = v2Category,
                        subjectId = subjectId,
                        subjectName = rawSubject.ifEmpty { subjectId },
                        slotSuffix = slotSuffix,
                        visualTag = entry.description.trim(),
                        numericTier = null,
                        variantId = null,
                        scope = PersistenceScope.ARC,
                        salience = SalienceLevel.HIGH,
                        reviewStatus = ReviewStatus.CONFIRMED,
                        provenance = StateProvenance(
                            kind = StateProvenanceKind.LEGACY_MANUAL_ENTRY,
                            sourceEpisodeNumber = entry.startEpisodeIndex,
                            sourceEventId = entry.id,
                            badgeLabel = "手动锁"
                        )
                    )
                )
            }
    }

    private fun resolveEpisodeShots(
        episodeNumber: Int,
        chapter: ChapterContinuityEvents?,
        providedShots: List<FoldShotMeta>,
        eventsSorted: List<ContinuityDeltaEvent>,
        sceneBlocks: List<SceneBlock>,
        overrides: List<ShotContinuityOverride>
    ): List<FoldShotMeta> {
        if (providedShots.isNotEmpty()) {
            return providedShots.sortedBy { it.shotIndex }
        }
        val indices = sortedSetOf<Int>()
        eventsSorted.forEach { indices.add(it.shotIndex) }
        overrides.forEach { indices.add(it.shotIndex) }
        chapter?.shotPriorities?.keys?.let { indices.addAll(it) }
        sceneBlocks.forEach { block ->
            if (block.endShotIndex >= block.startShotIndex && (block.endShotIndex - block.startShotIndex) <= 500) {
                for (i in block.startShotIndex..block.endShotIndex) indices.add(i)
            }
        }
        val episodeId = chapter?.episodeId.orEmpty()
        return indices.map { shotIndex ->
            FoldShotMeta(
                episodeId = episodeId,
                episodeNumber = episodeNumber,
                shotIndex = shotIndex
            )
        }
    }

    private fun buildPresentCharacterSet(
        shots: List<FoldShotMeta>,
        events: List<ContinuityDeltaEvent>
    ): Set<String> {
        val present = HashSet<String>()
        for (shot in shots) {
            for (cid in shot.characterIds) {
                val trimmed = cid.trim()
                if (trimmed.isNotEmpty()) present.add(trimmed)
            }
        }
        for (event in events) {
            if (isCharacterScoped(event.category)) {
                val trimmed = event.subjectId.trim()
                if (trimmed.isNotEmpty() && trimmed != ContinuitySlotKey.GLOBAL_SUBJECT) {
                    present.add(trimmed)
                }
            }
        }
        return present
    }

    private fun isStateRelevantToScene(state: ActiveContinuityState, effectiveSceneId: String): Boolean {
        if (effectiveSceneId.isBlank()) return true
        if (state.category != ContinuityV2Category.LOCATION_STATE &&
            state.category != ContinuityV2Category.ARENA_DESTRUCTION
        ) {
            return true
        }
        return state.subjectId == ContinuitySlotKey.GLOBAL_SUBJECT || state.subjectId == effectiveSceneId
    }

    private fun resolveRecommendedAnchor(
        activeBlock: SceneBlock?,
        effectiveSceneId: String,
        openingTransition: SceneTransitionType,
        isEpisodeOpeningShot: Boolean,
        previousChapterTailAnchor: String,
        presetsById: Map<String, SceneCameraPreset>,
        presetsByScene: Map<String, List<SceneCameraPreset>>
    ): String {
        val bankPath = activeBlock?.bankEstablishingPath?.trim().orEmpty()
        if (bankPath.isNotEmpty()) return bankPath

        val presetId = activeBlock?.cameraPresetId?.trim().orEmpty()
        if (presetId.isNotEmpty()) {
            presetsById[presetId]?.referenceImagePath?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }

        if (isEpisodeOpeningShot && openingTransition == SceneTransitionType.SEAMLESS && previousChapterTailAnchor.isNotBlank()) {
            return previousChapterTailAnchor
        }

        if (effectiveSceneId.isNotBlank()) {
            val candidates = presetsByScene[effectiveSceneId].orEmpty()
            candidates.firstOrNull { it.isBankCut && it.referenceImagePath.isNotBlank() }?.let {
                return it.referenceImagePath.trim()
            }
            candidates.firstOrNull { it.referenceImagePath.isNotBlank() }?.let {
                return it.referenceImagePath.trim()
            }
        }

        return ""
    }
}
