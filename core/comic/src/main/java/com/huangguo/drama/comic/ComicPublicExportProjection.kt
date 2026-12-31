package com.huangguo.drama.comic

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class ComicLayeredBubbleExport(
    val id: String,
    val speaker: String = "",
    val text: String,
    val type: ComicBubbleType = ComicBubbleType.SPEECH,
    val anchor: ComicBubbleAnchor = ComicBubbleAnchor.TOP_LEFT,
    val normalizedX: Float = anchor.defaultX,
    val normalizedY: Float = anchor.defaultY,
    val tailTowardX: Float? = null,
    val tailTowardY: Float? = null,
    val fontScale: Float = 1.0f,
    val verticalTextOverride: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sfxStyle: ComicSfxStyle? = null,
    val caption: ComicCaption? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val captionStyle: ComicCaptionStyle? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val placementZone: ComicBubblePlacementZone = ComicBubblePlacementZone.IN_PANEL,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val targetSubPanel: ComicBubbleSubPanel = ComicBubbleSubPanel.PRIMARY
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class ComicLayeredPanelExport(
    val id: String,
    val panelIndex: Int,
    val pageIndex: Int = 0,
    val aspect: ComicPanelAspect = ComicPanelAspect.WIDE_16_9,
    val relativeRawFile: String = "",
    val relativeSecondaryFile: String = "",
    val gutterTransition: String? = null,
    val gutterHeightMultiplier: Float = 1.0f,
    val compositeLayout: String? = null,
    val secondaryCropFocusX: Float = 0.5f,
    val secondaryCropFocusY: Float = 0.5f,
    val compositeSecondaryRatio: Float = 0.36f,
    val compositeDiagonalAngleOffset: Float = 0.08f,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val insetFocusPrompt: String = "",
    val actionBeat: String? = null,
    val eyeLine: String? = null,
    val poseTemplateTag: String = "",
    val lightingKey: String? = null,
    val accentColorHint: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val safeZoneHint: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cameraAngle: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val characterNames: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sceneName: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val modelOverride: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val effects: ComicPanelEffects? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val drawnStyle: ComicStyleSnapshot? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val director: com.huangguo.drama.domain.model.ComicDirectorSnapshot? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val occlusionRegions: List<ComicOcclusionRegion> = emptyList(),
    val bubbles: List<ComicLayeredBubbleExport> = emptyList()
)

@Serializable
internal data class ComicLayeredPageExport(
    val pageIndex: Int,
    val layoutTemplate: ComicPageLayoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
    val panelIds: List<String> = emptyList(),
    val relativePageFile: String = "",
    val isDoubleSpread: Boolean = false,
    val borderless: Boolean = false,
    val bleedOut: Boolean = false,
    val customPanelWeights: List<Float> = emptyList(),
    val gutterScale: Float = 1.0f,
    val marginScale: Float = 1.0f
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class ComicLayeredChapterExport(
    val chapterNumber: Int,
    val parentChapterNumber: Int? = null,
    val subEpisodeIndex: Int? = null,
    val subEpisodeTotal: Int? = null,
    val title: String,
    val format: ComicFormat = ComicFormat.WEBTOON_STRIP,
    val artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
    val readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
    val defaultAspect: ComicPanelAspect = ComicPanelAspect.WIDE_16_9,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val authorName: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val tonePostProcess: ComicTonePostProcess? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val typography: ComicTypographyConfig? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val hookEnding: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val editionLabel: String = "",
    val isPrimaryEdition: Boolean = true,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val groupId: String = "",
    val layers: List<String> = listOf("raw_panels", "pages", "bubbles_and_chapters.json"),
    val relativePageFiles: List<String> = emptyList(),
    val panels: List<ComicLayeredPanelExport> = emptyList(),
    val pages: List<ComicLayeredPageExport> = emptyList()
)

internal fun ComicChapter.toLayeredExportDto(
    rawEntryByPanelIndex: Map<Int, String>,
    pageEntryNames: List<String>,
    secondaryEntryByPanelIndex: Map<Int, String> = emptyMap()
): ComicLayeredChapterExport {
    val sortedPanels = panels.sortedBy { it.panelIndex }
    val exportedPanels = sortedPanels.mapIndexed { idx, panel ->
        ComicLayeredPanelExport(
            id = panel.id,
            panelIndex = panel.panelIndex,
            pageIndex = panel.pageIndex,
            aspect = panel.aspect,
            relativeRawFile = rawEntryByPanelIndex[idx].orEmpty(),
            relativeSecondaryFile = secondaryEntryByPanelIndex[idx].orEmpty(),
            gutterTransition = panel.gutterTransition?.name,
            gutterHeightMultiplier = panel.gutterHeightMultiplier,
            compositeLayout = panel.compositeLayout?.name,
            secondaryCropFocusX = panel.secondaryCropFocusX,
            secondaryCropFocusY = panel.secondaryCropFocusY,
            compositeSecondaryRatio = panel.compositeSecondaryRatio,
            compositeDiagonalAngleOffset = panel.compositeDiagonalAngleOffset,
            insetFocusPrompt = "",
            actionBeat = panel.actionBeat.name.takeIf { it != "NONE" },
            eyeLine = panel.eyeLine.name.takeIf { it != "NONE" },
            poseTemplateTag = panel.poseTemplateTag,
            lightingKey = panel.lightingKey?.name,
            accentColorHint = panel.accentColorHint,
            safeZoneHint = "",
            cameraAngle = panel.cameraAngle,
            characterNames = panel.characterNames,
            sceneName = panel.sceneName,
            modelOverride = "",
            effects = panel.effects,
            drawnStyle = panel.drawnStyle?.copy(
                prompt = "",
                negativePrompt = "",
                loraName = ""
            ),
            director = panel.director,
            occlusionRegions = panel.occlusionRegions,
            bubbles = panel.bubbles.map { bubble ->
                ComicLayeredBubbleExport(
                    id = bubble.id,
                    speaker = bubble.speaker,
                    text = bubble.text,
                    type = bubble.type,
                    anchor = bubble.anchor,
                    normalizedX = bubble.normalizedX,
                    normalizedY = bubble.normalizedY,
                    tailTowardX = bubble.tailTowardX,
                    tailTowardY = bubble.tailTowardY,
                    fontScale = bubble.fontScale,
                    verticalTextOverride = bubble.verticalTextOverride,
                    sfxStyle = bubble.sfxStyle,
                    caption = bubble.caption,
                    captionStyle = bubble.captionStyle,
                    placementZone = bubble.placementZone,
                    targetSubPanel = bubble.targetSubPanel
                )
            }
        )
    }
    val exportedPages = if (format.isPaged) {
        pages.sortedBy { it.pageIndex }.mapIndexed { idx, page ->
            ComicLayeredPageExport(
                pageIndex = page.pageIndex,
                layoutTemplate = page.layoutTemplate,
                panelIds = page.panelIds,
                relativePageFile = pageEntryNames.getOrNull(idx).orEmpty(),
                isDoubleSpread = page.isDoubleSpread,
                borderless = page.borderless,
                bleedOut = page.bleedOut,
                customPanelWeights = page.customPanelWeights,
                gutterScale = page.gutterScale,
                marginScale = page.marginScale
            )
        }
    } else {
        emptyList()
    }
    val layers = buildList {
        add("raw_panels")
        if (secondaryEntryByPanelIndex.isNotEmpty()) add("secondary_panels")
        add("pages")
        add("bubbles_and_chapters.json")
    }
    return ComicLayeredChapterExport(
        chapterNumber = chapterNumber,
        parentChapterNumber = parentChapterNumber,
        subEpisodeIndex = subEpisodeIndex,
        subEpisodeTotal = subEpisodeTotal,
        title = title,
        format = format,
        artStyle = artStyle,
        readingDirection = readingDirection,
        defaultAspect = defaultAspect,
        authorName = authorName,
        tonePostProcess = tonePostProcess,
        typography = typography,
        hookEnding = hookEnding,
        editionLabel = editionLabel,
        isPrimaryEdition = isPrimaryEdition,
        groupId = groupId,
        layers = layers,
        relativePageFiles = pageEntryNames,
        panels = exportedPanels,
        pages = exportedPages
    )
}
