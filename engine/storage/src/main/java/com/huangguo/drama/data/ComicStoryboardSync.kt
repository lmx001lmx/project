package com.huangguo.drama.data

import com.huangguo.drama.comic.*
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import java.util.UUID

enum class SyncField(val label: String) {
    DIALOGUE("台词"),
    NARRATION("旁白"),
    CAST("角色绑定"),
    DIRECTOR_STYLE("导演与排版")
}
enum class SyncDirection { BIND, UNBIND, TO_COMIC, TO_ROOM }

data class ShotDifference(val field: SyncField, val room: String, val comic: String)
data class PanelComparison(val panel: ComicPanel, val shot: StoryboardShot?, val linked: Boolean,
    val differences: List<ShotDifference>, val warning: String = "") {
    val affected get() = differences.isNotEmpty() || warning.isNotBlank()
}
data class SyncRequest(val panelId: String, val shotId: String?, val direction: SyncDirection, val field: SyncField? = null)

private fun ComicSpeechBubble.belongsTo(field: SyncField) = when (field) {
    SyncField.DIALOGUE -> type != ComicBubbleType.NARRATION && type != ComicBubbleType.SFX && type != ComicBubbleType.THOUGHT
    SyncField.NARRATION -> type == ComicBubbleType.NARRATION
    SyncField.CAST, SyncField.DIRECTOR_STYLE -> false
}

private fun ComicPanel.lettering(field: SyncField) = bubbles.filter { it.belongsTo(field) }.joinToString("\n") { it.text }

/** Update text in place where possible, keeping IDs, speakers, tails, lettering and unrelated layers. */
private fun WebtoonBubbleStyle.toComicBubbleType(): ComicBubbleType = when (this) {
    WebtoonBubbleStyle.STANDARD -> ComicBubbleType.SPEECH
    WebtoonBubbleStyle.WHISPER_FLOATING -> ComicBubbleType.WHISPER
    WebtoonBubbleStyle.MONOLOGUE_GRADIENT -> ComicBubbleType.THOUGHT
    WebtoonBubbleStyle.TREMBLING_EMOTION -> ComicBubbleType.SHOUT
}

private fun ComicPanel.replaceText(
    field: SyncField,
    text: String,
    bubbleStyle: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
    sfxText: String = "",
    extraBubbles: List<WebtoonExtraBubble> = emptyList(),
    bubblePlacement: WebtoonBubblePlacement = WebtoonBubblePlacement.BOTTOM,
    innerMonologue: String = "",
    sfxStylePreset: WebtoonSfxStylePreset = WebtoonSfxStylePreset.AUTO,
    sfxRotationOverride: Float? = null,
    sfxFontScale: Float = 1.0f,
    primaryBubbleFontScale: Float = 1.0f,
    primaryBubbleTailDirection: WebtoonBubbleTailDirection = WebtoonBubbleTailDirection.AUTO
): List<ComicSpeechBubble> {
    val lines = if (text.isEmpty()) emptyList() else text.split('\n')
    val count = bubbles.count { it.belongsTo(field) }
    var index = 0
    val rawDialogueType = bubbleStyle.toComicBubbleType()
    // Keep spoken dialogue bubbles isolated from THOUGHT bubbles even if style defaults to MONOLOGUE_GRADIENT.
    val targetDialogueType = if (rawDialogueType == ComicBubbleType.THOUGHT) ComicBubbleType.SPEECH else rawDialogueType
    val result = buildList {
        for (bubble in bubbles) {
            if (!bubble.belongsTo(field)) add(bubble)
            else if (index < lines.size) {
                // Keep additional lines in the final bubble rather than inventing new speakers.
                val updatedType = if (field == SyncField.DIALOGUE && bubbleStyle != WebtoonBubbleStyle.STANDARD) {
                    targetDialogueType
                } else {
                    bubble.type
                }
                val primaryAnchor = when (bubblePlacement) {
                    WebtoonBubblePlacement.TOP -> if (field == SyncField.NARRATION) ComicBubbleAnchor.TOP_CENTER else ComicBubbleAnchor.TOP_LEFT
                    WebtoonBubblePlacement.EDGE_SPLIT -> ComicBubbleAnchor.TOP_CENTER
                    WebtoonBubblePlacement.BOTTOM -> bubble.anchor
                }
                val safeFontScale = if (field == SyncField.DIALOGUE && kotlin.math.abs(primaryBubbleFontScale - 1.0f) > 0.001f) primaryBubbleFontScale.coerceIn(0.6f, 1.8f) else bubble.fontScale
                val nextTailX = if (field == SyncField.DIALOGUE && primaryBubbleTailDirection != WebtoonBubbleTailDirection.AUTO) primaryBubbleTailDirection.tailTowardX else bubble.tailTowardX
                val nextTailY = if (field == SyncField.DIALOGUE && primaryBubbleTailDirection != WebtoonBubbleTailDirection.AUTO) primaryBubbleTailDirection.tailTowardY else bubble.tailTowardY
                add(bubble.copy(
                    text = if (index == count - 1) lines.drop(index).joinToString("\n") else lines[index],
                    type = updatedType,
                    anchor = primaryAnchor,
                    fontScale = safeFontScale,
                    tailTowardX = nextTailX,
                    tailTowardY = nextTailY
                ))
                index++
            }
        }
        if (count == 0 && text.isNotEmpty()) {
            val defaultAnchor = when (bubblePlacement) {
                WebtoonBubblePlacement.TOP -> if (field == SyncField.NARRATION) ComicBubbleAnchor.TOP_CENTER else ComicBubbleAnchor.TOP_LEFT
                WebtoonBubblePlacement.EDGE_SPLIT -> ComicBubbleAnchor.TOP_CENTER
                WebtoonBubblePlacement.BOTTOM -> ComicBubbleAnchor.BOTTOM_LEFT
            }
            add(ComicSpeechBubble(
                id = "sync_${UUID.randomUUID()}",
                text = text,
                type = if (field == SyncField.NARRATION) ComicBubbleType.NARRATION else targetDialogueType,
                anchor = defaultAnchor,
                fontScale = if (field == SyncField.DIALOGUE) primaryBubbleFontScale.coerceIn(0.6f, 1.8f) else 1.0f,
                tailTowardX = if (field == SyncField.DIALOGUE) primaryBubbleTailDirection.tailTowardX else null,
                tailTowardY = if (field == SyncField.DIALOGUE) primaryBubbleTailDirection.tailTowardY else null
            ))
        }
    }
    val merged = result.toMutableList()
    if (field == SyncField.DIALOGUE) {
        // Remove previously auto-synced extra/monologue/SFX bubbles so edits or deletions don't leave stale duplicates.
        merged.removeAll {
            it.id.startsWith("sync_extra_") || it.id.startsWith("sync_mono_") || it.id.startsWith("sync_sfx_")
        }
        extraBubbles.forEachIndexed { idx, extra ->
            val body = extra.text.trim()
            val speaker = extra.speaker.trim()
            if (body.isNotEmpty() && merged.none { it.text.trim() == body && it.speaker.trim().equals(speaker, ignoreCase = true) }) {
                val extraAnchor = when (bubblePlacement) {
                    WebtoonBubblePlacement.TOP -> if (idx % 2 == 0) ComicBubbleAnchor.TOP_RIGHT else ComicBubbleAnchor.TOP_LEFT
                    WebtoonBubblePlacement.EDGE_SPLIT -> if (idx % 2 == 0) ComicBubbleAnchor.BOTTOM_RIGHT else ComicBubbleAnchor.BOTTOM_LEFT
                    WebtoonBubblePlacement.BOTTOM -> if (idx % 2 == 0) ComicBubbleAnchor.BOTTOM_LEFT else ComicBubbleAnchor.BOTTOM_RIGHT
                }
                merged += ComicSpeechBubble(
                    id = "sync_extra_${UUID.randomUUID()}",
                    speaker = extra.speaker.trim(),
                    text = body,
                    type = extra.style.toComicBubbleType(),
                    anchor = extraAnchor,
                    fontScale = extra.fontScale.coerceIn(0.6f, 1.8f),
                    tailTowardX = extra.tailDirection.tailTowardX,
                    tailTowardY = extra.tailDirection.tailTowardY
                )
            }
        }
    }
    val cleanMonologue = innerMonologue.trim()
    if (cleanMonologue.isNotEmpty() && merged.none { it.type == ComicBubbleType.THOUGHT && it.text.trim() == cleanMonologue }) {
        merged += ComicSpeechBubble(
            id = "sync_mono_${UUID.randomUUID()}",
            text = cleanMonologue,
            type = ComicBubbleType.THOUGHT,
            anchor = if (bubblePlacement == WebtoonBubblePlacement.TOP) ComicBubbleAnchor.BOTTOM_CENTER else ComicBubbleAnchor.TOP_CENTER,
            fontScale = 0.94f
        )
    }
    val resolvedSfxRotation = (sfxRotationOverride ?: sfxStylePreset.defaultRotationDeg).coerceIn(-45f, 45f)
    val resolvedSfxFontScale = (sfxFontScale * sfxStylePreset.defaultFontScale).coerceIn(0.6f, 2.0f)
    val resolvedSfxStyle = if (sfxStylePreset != WebtoonSfxStylePreset.AUTO || sfxRotationOverride != null) {
        ComicSfxStyle(
            font = sfxStylePreset.font,
            rotation = resolvedSfxRotation,
            outlineScale = sfxStylePreset.outlineScale
        )
    } else {
        null
    }
    val resolvedSfxCaptionStyle = if (sfxStylePreset.fillHex.isNotBlank()) {
        ComicCaptionStyle(
            fillHex = sfxStylePreset.fillHex,
            outlineHex = "#FFFFFF",
            glowColorHex = sfxStylePreset.glowHex,
            glowRadiusScale = if (sfxStylePreset.glowHex.isNotBlank()) 0.35f else 0f,
            strokeScale = sfxStylePreset.outlineScale
        )
    } else {
        null
    }
    parseWebtoonSfxList(sfxText).forEachIndexed { idx, sfx ->
        if (merged.none { it.type == ComicBubbleType.SFX && it.text.trim() == sfx }) {
            merged += ComicSpeechBubble(
                id = "sync_sfx_${UUID.randomUUID()}",
                text = sfx,
                type = ComicBubbleType.SFX,
                anchor = if (idx % 2 == 0) ComicBubbleAnchor.TOP_RIGHT else ComicBubbleAnchor.BOTTOM_RIGHT,
                fontScale = resolvedSfxFontScale,
                sfxStyle = resolvedSfxStyle,
                captionStyle = resolvedSfxCaptionStyle
            )
        }
    }
    return merged
}

data class ComicShotReport(
    val episodeId: String?,
    val shots: List<StoryboardShot>,
    val names: Map<String, String>,
    val error: String = "",
    val aliasesById: Map<String, List<String>> = emptyMap()
) {
    private val byName = names.keys.groupBy { names.getValue(it).trim() }
    private val uniqueAliasToId: Map<String, String> = run {
        val canonicalKeys = names.values.mapTo(mutableSetOf()) { it.trim().lowercase() }
        val buckets = LinkedHashMap<String, MutableSet<String>>()
        aliasesById.forEach { (id, aliases) ->
            if (id in names) {
                aliases.forEach { alias ->
                    val key = alias.trim().lowercase()
                    if (key.isNotEmpty() && key !in canonicalKeys) {
                        buckets.getOrPut(key) { LinkedHashSet() }.add(id)
                    }
                }
            }
        }
        buckets.mapNotNull { (key, ids) -> ids.singleOrNull()?.let { key to it } }.toMap()
    }
    private val byId = shots.associateBy { it.id }
    private fun cast(shot: StoryboardShot) = shot.characterIds.map { names[it]?.trim() ?: "未知角色[$it]" }
    private fun ids(values: List<String>) = values.map { name ->
        val clean = name.trim()
        val resolved = byName[clean]?.singleOrNull()?.takeIf { clean.isNotEmpty() }
            ?: if (clean.isNotEmpty() && clean !in byName) uniqueAliasToId[clean.lowercase()] else null
        checkNotNull(resolved) { "角色「$name」缺失或重名，请先核对设定" }
    }.distinct()

    fun compare(chapter: ComicChapter): List<PanelComparison> {
        val linkedIds = chapter.shotLinks.values.toSet()
        return chapter.panels.sortedBy { it.panelIndex }.mapIndexed { index, panel ->
            val link = chapter.shotLinks[panel.id]
            val shot = if (link != null) byId[link] else shots.getOrNull(index)?.takeIf {
                chapter.subEpisodeIndex == null && it.id !in linkedIds
            }
            val changes = buildList {
                if (shot != null) {
                    fun diff(field: SyncField, value: String) {
                        val local = panel.lettering(field)
                        if (value != local) add(ShotDifference(field, value, local))
                    }
                    diff(SyncField.DIALOGUE, shot.dialogue)
                    diff(SyncField.NARRATION, shot.narration)
                    val room = cast(shot)
                    if (room.toSet() != panel.characterNames.map { it.trim() }.toSet())
                        add(ShotDifference(SyncField.CAST, room.joinToString("、"), panel.characterNames.joinToString("、")))
                }
            }
            val warning = when {
                link != null && shot == null -> "原分镜已删除或移出本章"
                shot == null && shots.isEmpty() -> ""
                shot == null -> "没有对应分镜，请手动关联"
                shot.characterIds.any { names[it].isNullOrBlank() || byName[names[it]?.trim()]?.size != 1 } -> "角色缺失或重名"
                else -> ""
            }
            PanelComparison(panel, shot, link != null, changes, warning)
        }
    }

    fun applyToComic(
        panel: ComicPanel,
        shot: StoryboardShot,
        field: SyncField,
        bubbleStyle: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
        sfxText: String = "",
        extraBubbles: List<WebtoonExtraBubble> = emptyList(),
        bubblePlacement: WebtoonBubblePlacement = WebtoonBubblePlacement.BOTTOM,
        innerMonologue: String = "",
        sfxStylePreset: WebtoonSfxStylePreset = WebtoonSfxStylePreset.AUTO,
        sfxRotationOverride: Float? = null,
        sfxFontScale: Float = 1.0f,
        primaryBubbleFontScale: Float = 1.0f,
        primaryBubbleTailDirection: WebtoonBubbleTailDirection = WebtoonBubbleTailDirection.AUTO,
        gutterTransition: WebtoonGutterTransition? = null,
        gutterHeightMultiplier: Float = 1.0f,
        compositeLayout: WebtoonCompositeLayout? = null,
        secondaryImagePath: String = "",
        clearSecondaryIfBlank: Boolean = false,
        insetFocusPrompt: String = "",
        actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
        eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
        poseTemplateTag: String = ""
    ): ComicPanel {
        val basePanel = when (field) {
            SyncField.CAST -> {
                val values = cast(shot)
                check(ids(values) == shot.characterIds.distinct()) { "无法唯一解析角色" }
                panel.copy(characterNames = values.distinct())
            }
            SyncField.DIRECTOR_STYLE -> panel
            else -> panel.copy(
                bubbles = panel.replaceText(
                    field = field,
                    text = if (field == SyncField.DIALOGUE) shot.dialogue else shot.narration,
                    bubbleStyle = bubbleStyle,
                    sfxText = sfxText,
                    extraBubbles = extraBubbles,
                    bubblePlacement = bubblePlacement,
                    innerMonologue = innerMonologue,
                    sfxStylePreset = sfxStylePreset,
                    sfxRotationOverride = sfxRotationOverride,
                    sfxFontScale = sfxFontScale,
                    primaryBubbleFontScale = primaryBubbleFontScale,
                    primaryBubbleTailDirection = primaryBubbleTailDirection
                )
            )
        }
        val hasDirectorOverride = field == SyncField.DIRECTOR_STYLE ||
            gutterTransition != null ||
            kotlin.math.abs(gutterHeightMultiplier - 1.0f) > 0.01f ||
            compositeLayout != null ||
            clearSecondaryIfBlank ||
            secondaryImagePath.isNotBlank() ||
            insetFocusPrompt.isNotBlank() ||
            actionBeat != WebtoonActionBeat.NONE ||
            eyeLine != WebtoonEyeLine.NONE ||
            poseTemplateTag.isNotBlank()
        val draft = if (hasDirectorOverride) {
            basePanel.copy(
                gutterTransition = gutterTransition ?: basePanel.gutterTransition,
                gutterHeightMultiplier = if (kotlin.math.abs(gutterHeightMultiplier - 1.0f) > 0.01f) {
                    gutterHeightMultiplier
                } else {
                    basePanel.gutterHeightMultiplier
                },
                compositeLayout = compositeLayout ?: basePanel.compositeLayout,
                secondaryImagePath = if (clearSecondaryIfBlank) secondaryImagePath.trim() else secondaryImagePath.ifBlank { basePanel.secondaryImagePath },
                insetFocusPrompt = insetFocusPrompt.trim().ifBlank { basePanel.insetFocusPrompt },
                actionBeat = if (actionBeat != WebtoonActionBeat.NONE) actionBeat else basePanel.actionBeat,
                eyeLine = if (eyeLine != WebtoonEyeLine.NONE) eyeLine else basePanel.eyeLine,
                poseTemplateTag = poseTemplateTag.trim().ifBlank { basePanel.poseTemplateTag }
            )
        } else {
            basePanel
        }
        return panel.mergeEditorDraft(panel, draft)
    }

    fun applyToRoom(panel: ComicPanel, shot: StoryboardShot, field: SyncField) = when (field) {
        SyncField.CAST -> shot.copy(characterIds = ids(panel.characterNames))
        SyncField.DIALOGUE -> shot.copy(dialogue = panel.lettering(field))
        SyncField.NARRATION -> shot.copy(narration = panel.lettering(field))
        SyncField.DIRECTOR_STYLE -> shot
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
fun DramaRepository.observeComicShots(chapter: ComicChapter): Flow<ComicShotReport> {
    val pid = chapter.projectId
    val number = chapter.parentChapterNumber ?: chapter.chapterNumber
    return dao.observeEpisodeSummaries(pid).map { rows -> rows.singleOrNull { it.episodeNumber == number }?.id }
        .distinctUntilChanged().flatMapLatest { eid ->
            if (eid == null) flowOf(ComicShotReport(null, emptyList(), emptyMap(), "第 $number 章不存在或章号重复"))
            else combine(observeEpisodeShots(eid), observeCharacters(pid)) { shots, cast ->
                ComicShotReport(
                    episodeId = eid,
                    shots = shots.filter { it.projectId == pid }.sortedBy { it.shotIndex },
                    names = cast.associate { it.id to it.name },
                    aliasesById = cast.filter { it.aliases.isNotEmpty() }.associate { it.id to it.aliases }
                )
            }
        }.catch { emit(ComicShotReport(null, emptyList(), emptyMap(), "读取分镜失败：${it.message}")) }
        .flowOn(Dispatchers.IO)
}

/** Only one side is written per action. Never hold a file lock while suspending on Room. */
suspend fun DramaRepository.syncComicShot(expected: ComicChapter, report: ComicShotReport, request: SyncRequest): ComicChapter =
    withContext(Dispatchers.IO) {
        val pid = expected.projectId
        requireRoomTransaction {
            requireProductionAllowed(pid)
            val live = checkNotNull(comicBookStore.loadChapter(pid, expected.id)) { "漫画已删除" }
            check(live.createdAtMs == expected.createdAtMs && live.contentVersion == expected.contentVersion &&
                live.shotLinks == expected.shotLinks && live.panels == expected.panels) { "漫画已变化，请重新核对" }
            val panel = live.panels.single { it.id == request.panelId }
            if (request.direction == SyncDirection.UNBIND) return@requireRoomTransaction comicBookStore.bindStoryboardShot(live, panel.id, null)
            val eid = checkNotNull(dao.getEpisodeSummaries(pid).singleOrNull {
                it.episodeNumber == (live.parentChapterNumber ?: live.chapterNumber)
            }?.id) { "原著章节已变化" }
            val shot = checkNotNull(request.shotId?.let { dao.getShot(it)?.toDomain() }) { "分镜已删除" }
            val liveChars = dao.getCharacters(pid).map { it.toDomain() }
            check(eid == report.episodeId && shot.episodeId == eid && shot.projectId == pid &&
                report.shots.singleOrNull { it.id == shot.id } == shot &&
                liveChars.associate { it.id to it.name } == report.names &&
                liveChars.filter { it.aliases.isNotEmpty() }.associate { it.id to it.aliases } ==
                report.aliasesById.filterValues { it.isNotEmpty() }) { "分镜或角色已变化，请重新核对" }
            if (request.direction == SyncDirection.BIND) return@requireRoomTransaction comicBookStore.bindStoryboardShot(live, panel.id, shot.id)
            check(live.shotLinks[panel.id] == shot.id) { "请先确认关联" }
            val field = requireNotNull(request.field)
            if (request.direction == SyncDirection.TO_ROOM) {
                checkNotNull(saveShotEditableFields(report.applyToRoom(panel, shot, field)))
                if (field == SyncField.DIRECTOR_STYLE) {
                    val baseSettings = runCatching { readShotImageSettings(shot) }.getOrDefault(ShotImageSettings())
                    val updatedSettings = mergeComicPanelIntoShotSettings(baseSettings, panel, liveChars)
                    if (updatedSettings != baseSettings) {
                        writeShotImageSettings(shot, updatedSettings)
                    }
                }
                val latest = checkNotNull(comicBookStore.loadChapter(pid, expected.id)) { "漫画已删除" }
                check(latest.createdAtMs == live.createdAtMs && latest.contentVersion == live.contentVersion &&
                    latest.panels == live.panels && latest.shotLinks == live.shotLinks) { "漫画已变化，已撤销剧本写入" }
                latest
            } else {
                val shotSettings = runCatching { readShotImageSettings(shot) }.getOrNull()
                val syncDialogue = field == SyncField.DIALOGUE
                val syncDirector = field == SyncField.DIRECTOR_STYLE
                val syncedPanel = report.applyToComic(
                    panel = panel,
                    shot = shot,
                    field = field,
                    bubbleStyle = if (syncDialogue) shotSettings?.bubbleStyle ?: WebtoonBubbleStyle.STANDARD else WebtoonBubbleStyle.STANDARD,
                    sfxText = if (syncDialogue) shotSettings?.sfxText.orEmpty() else "",
                    extraBubbles = if (syncDialogue) shotSettings?.extraBubbles.orEmpty() else emptyList(),
                    bubblePlacement = if (syncDialogue || field == SyncField.NARRATION) {
                        shotSettings?.bubblePlacement ?: WebtoonBubblePlacement.BOTTOM
                    } else {
                        WebtoonBubblePlacement.BOTTOM
                    },
                    innerMonologue = if (syncDialogue) shotSettings?.innerMonologue.orEmpty() else "",
                    sfxStylePreset = if (syncDialogue) shotSettings?.sfxStylePreset ?: WebtoonSfxStylePreset.AUTO else WebtoonSfxStylePreset.AUTO,
                    sfxRotationOverride = if (syncDialogue) shotSettings?.sfxRotationOverride else null,
                    sfxFontScale = if (syncDialogue) shotSettings?.sfxFontScale ?: 1.0f else 1.0f,
                    primaryBubbleFontScale = if (syncDialogue) shotSettings?.primaryBubbleFontScale ?: 1.0f else 1.0f,
                    primaryBubbleTailDirection = if (syncDialogue) {
                        shotSettings?.primaryBubbleTailDirection ?: WebtoonBubbleTailDirection.AUTO
                    } else {
                        WebtoonBubbleTailDirection.AUTO
                    },
                    gutterTransition = if (syncDirector) shotSettings?.gutterTransition?.takeIf { it != WebtoonGutterTransition.DEFAULT } else null,
                    gutterHeightMultiplier = if (syncDirector) shotSettings?.gutterHeightMultiplier ?: 1.0f else 1.0f,
                    compositeLayout = if (syncDirector) shotSettings?.compositeLayout?.takeIf { it != WebtoonCompositeLayout.NONE } else null,
                    secondaryImagePath = if (syncDirector) shotSettings?.secondaryImagePath.orEmpty() else "",
                    clearSecondaryIfBlank = syncDirector && shotSettings != null,
                    insetFocusPrompt = if (syncDirector) shotSettings?.insetFocusPrompt.orEmpty() else "",
                    actionBeat = if (syncDirector) shotSettings?.actionBeat ?: WebtoonActionBeat.NONE else WebtoonActionBeat.NONE,
                    eyeLine = if (syncDirector) shotSettings?.eyeLine ?: WebtoonEyeLine.NONE else WebtoonEyeLine.NONE,
                    poseTemplateTag = if (syncDirector) shotSettings?.poseTemplateTag.orEmpty() else ""
                ).let { draft ->
                    if (syncDirector && shotSettings != null) {
                        applyShotDirectorSnapshotToPanel(draft, shotSettings, report.names)
                    } else draft
                }
                comicBookStore.applyStoryboardPanel(live, syncedPanel)
            }
        }
    }

private fun applyShotDirectorSnapshotToPanel(
    panel: ComicPanel,
    settings: ShotImageSettings,
    namesById: Map<String, String>
): ComicPanel {
    val mappedCharWardrobes = settings.characterWardrobeStates.entries.associate { (cid, st) ->
        (namesById[cid] ?: cid) to st.name
    }
    val snapshot = com.huangguo.drama.domain.model.ComicDirectorSnapshot(
        shotAngle = settings.cameraAngle.takeIf { it != ShotCameraAngle.EYE_LEVEL }?.name.orEmpty(),
        panelRhythm = settings.panelRhythm.takeIf { it != WebtoonPanelRhythm.STANDARD }?.name.orEmpty(),
        lightingPreset = settings.lightingPreset.takeIf { it != WebtoonLightingPreset.AUTO }?.name.orEmpty(),
        twoShotStaging = settings.twoShotStaging.takeIf { it != TwoShotStaging.NONE }?.name.orEmpty(),
        dominantCharacterName = namesById[settings.dominantCharacterId].orEmpty(),
        spatialAnchor = settings.spatialAnchor.takeIf { it != TwoShotSpatialAnchor.AUTO }?.name.orEmpty(),
        heightContrast = settings.heightContrast.takeIf { it != TwoShotHeightContrast.AUTO }?.name.orEmpty(),
        wardrobeState = settings.wardrobeState.takeIf { it != WardrobeDishevelment.NEAT }?.name.orEmpty(),
        characterWardrobeStates = mappedCharWardrobes,
        microExpression = settings.microExpression.takeIf { it != WebtoonMicroExpression.NONE }?.name.orEmpty(),
        detailInsertFocus = settings.detailInsertFocus.takeIf { it != DetailInsertFocus.NONE }?.name.orEmpty(),
        triadLayering = settings.triadLayering.takeIf { it != TriadSceneLayering.NONE }?.name.orEmpty(),
        povMode = settings.povMode.takeIf { it != ShotPovMode.NONE }?.name.orEmpty(),
        bubbleStyle = settings.bubbleStyle.takeIf { it != WebtoonBubbleStyle.STANDARD }?.name.orEmpty(),
        innerMonologue = settings.innerMonologue.trim(),
        sfxText = settings.sfxText.trim()
    )
    return panel.copy(
        cameraAngle = snapshot.shotAngle.ifBlank { panel.cameraAngle },
        director = if (snapshot.hasAnyDirective()) snapshot else panel.director
    )
}

private inline fun <reified T : Enum<T>> parseDirectorEnumOrNull(raw: String): T? {
    val clean = raw.trim()
    if (clean.isEmpty()) return null
    return enumValues<T>().firstOrNull { it.name.equals(clean, ignoreCase = true) }
}

private fun mergeComicPanelIntoShotSettings(
    base: ShotImageSettings,
    panel: ComicPanel,
    characters: List<com.huangguo.drama.domain.model.CharacterAsset>
): ShotImageSettings {
    val dir = panel.director
    val mappedCharWardrobes = if (dir != null && dir.characterWardrobeStates.isNotEmpty()) {
        val next = base.characterWardrobeStates.toMutableMap()
        dir.characterWardrobeStates.forEach { (nameOrId, rawSt) ->
            val st = parseDirectorEnumOrNull<WardrobeDishevelment>(rawSt) ?: return@forEach
            val cid = characters.firstOrNull { c ->
                c.id == nameOrId || com.huangguo.drama.domain.model.CharacterNameMatcher.allNames(c)
                    .any { it.equals(nameOrId.trim(), ignoreCase = true) }
            }?.id ?: nameOrId
            next[cid] = st
        }
        next
    } else base.characterWardrobeStates
    val domId = dir?.dominantCharacterName?.trim()?.takeIf { it.isNotEmpty() }?.let { domName ->
        characters.firstOrNull { c ->
            com.huangguo.drama.domain.model.CharacterNameMatcher.allNames(c)
                .any { it.equals(domName, ignoreCase = true) }
        }?.id
    } ?: base.dominantCharacterId
    return base.copy(
        cameraAngle = dir?.shotAngle?.let { parseDirectorEnumOrNull<ShotCameraAngle>(it) }
            ?: parseDirectorEnumOrNull<ShotCameraAngle>(panel.cameraAngle)
            ?: base.cameraAngle,
        panelRhythm = dir?.panelRhythm?.let { parseDirectorEnumOrNull<WebtoonPanelRhythm>(it) } ?: base.panelRhythm,
        lightingPreset = dir?.lightingPreset?.let { parseDirectorEnumOrNull<WebtoonLightingPreset>(it) } ?: base.lightingPreset,
        twoShotStaging = dir?.twoShotStaging?.let { parseDirectorEnumOrNull<TwoShotStaging>(it) } ?: base.twoShotStaging,
        dominantCharacterId = domId,
        spatialAnchor = dir?.spatialAnchor?.let { parseDirectorEnumOrNull<TwoShotSpatialAnchor>(it) } ?: base.spatialAnchor,
        heightContrast = dir?.heightContrast?.let { parseDirectorEnumOrNull<TwoShotHeightContrast>(it) } ?: base.heightContrast,
        wardrobeState = dir?.wardrobeState?.let { parseDirectorEnumOrNull<WardrobeDishevelment>(it) } ?: base.wardrobeState,
        characterWardrobeStates = mappedCharWardrobes,
        microExpression = dir?.microExpression?.let { parseDirectorEnumOrNull<WebtoonMicroExpression>(it) } ?: base.microExpression,
        detailInsertFocus = dir?.detailInsertFocus?.let { parseDirectorEnumOrNull<DetailInsertFocus>(it) } ?: base.detailInsertFocus,
        triadLayering = dir?.triadLayering?.let { parseDirectorEnumOrNull<TriadSceneLayering>(it) } ?: base.triadLayering,
        povMode = dir?.povMode?.let { parseDirectorEnumOrNull<ShotPovMode>(it) } ?: base.povMode,
        bubbleStyle = dir?.bubbleStyle?.let { parseDirectorEnumOrNull<WebtoonBubbleStyle>(it) } ?: base.bubbleStyle,
        innerMonologue = dir?.innerMonologue?.trim()?.takeIf { it.isNotEmpty() } ?: base.innerMonologue,
        sfxText = dir?.sfxText?.trim()?.takeIf { it.isNotEmpty() } ?: base.sfxText,
        gutterTransition = panel.gutterTransition ?: base.gutterTransition,
        gutterHeightMultiplier = if (kotlin.math.abs(panel.gutterHeightMultiplier - 1.0f) > 0.01f) {
            panel.gutterHeightMultiplier
        } else base.gutterHeightMultiplier,
        compositeLayout = panel.compositeLayout ?: base.compositeLayout,
        secondaryImagePath = panel.secondaryImagePath.trim().ifBlank { base.secondaryImagePath },
        insetFocusPrompt = panel.insetFocusPrompt.trim().ifBlank { base.insetFocusPrompt },
        actionBeat = if (panel.actionBeat != WebtoonActionBeat.NONE) panel.actionBeat else base.actionBeat,
        eyeLine = if (panel.eyeLine != WebtoonEyeLine.NONE) panel.eyeLine else base.eyeLine,
        poseTemplateTag = panel.poseTemplateTag.trim().ifBlank { base.poseTemplateTag }
    )
}
