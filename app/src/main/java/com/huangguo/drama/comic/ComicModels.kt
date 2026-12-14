package com.huangguo.drama.comic

import kotlinx.serialization.Serializable

@Serializable
enum class ComicFormat(
    val label: String,
    val subtitle: String
) {
    WEBTOON_STRIP(
        label = "竖屏条漫",
        subtitle = "9:16 纵向无缝滑动，适合手机阅读与长图分享"
    ),
    MANGA_PAGE(
        label = "传统页漫",
        subtitle = "经典多格翻页排版，支持导出 PDF / CBZ 漫画书"
    )
}

@Serializable
enum class ComicReadingDirection(val label: String) {
    LTR("从左到右"),
    RTL("日漫从右到左")
}

@Serializable
enum class ComicExportFormat(
    val extension: String,
    val label: String
) {
    PNG("png", "PNG无损"),
    JPEG("jpg", "JPEG轻量"),
    WEBP("webp", "WebP高清")
}

@Serializable
enum class ComicArtStyle(
    val label: String,
    val subtitle: String,
    val promptPrefix: String,
    val negativePrompt: String,
    val isMonochrome: Boolean = false
) {
    ANIME_CEL(
        label = "日系赛璐璐",
        subtitle = "清透平涂与锐利线稿，适合青春、奇幻与轻小说改编",
        promptPrefix = "Japanese anime cel-shaded comic illustration, crisp ink lineart, vibrant clean flat colors, expressive character acting",
        negativePrompt = "photorealistic, 3d render, muddy shading, blurry lines, text, speech bubbles, watermark"
    ),
    MANHWA_PAINTED(
        label = "韩漫厚涂",
        subtitle = "精致光影厚涂与现代都市质感，适合条漫连载",
        promptPrefix = "Korean webtoon manhwa digital painting, polished semi-realistic anime shading, dramatic rim lighting, glossy rich colors",
        negativePrompt = "flat sketch, rough doodle, low detail, monochrome halftone, text, speech bubbles, watermark"
    ),
    GUOFENG_INK(
        label = "国风水墨",
        subtitle = "东方意境笔墨与青绿设色，适合玄幻、仙侠与古风题材",
        promptPrefix = "Chinese guofeng ink-wash comic art, flowing calligraphic brushwork, mineral pigment washes, atmospheric mist and elegance",
        negativePrompt = "western superhero style, neon cyberpunk, plastic 3d, cluttered text, speech bubbles, watermark"
    ),
    BW_MANGA_TONE(
        label = "黑白网点日漫",
        subtitle = "纯正黑白墨线与网点纸层次，还原纸质单行本张力",
        promptPrefix = "Classic black and white Japanese manga panel, G-pen ink linework, screentone shading, high-contrast dramatic speedlines, monochrome",
        negativePrompt = "full color, watercolor, 3d render, soft airbrush gradient, text, speech bubbles, watermark",
        isMonochrome = true
    ),
    AMERICAN_COMIC(
        label = "美漫硬派",
        subtitle = "粗犷墨块与硬核明暗对比，适合动作、科幻与悬疑题材",
        promptPrefix = "Modern American graphic novel comic art, bold ink shadows, dynamic crosshatching, saturated cinematic color palette",
        negativePrompt = "chibi, pastel kawaii, soft blurry painting, text, speech bubbles, watermark"
    ),
    CINEMATIC_REALISM(
        label = "电影写实漫",
        subtitle = "电影级构图与写实光影质感，适合历史、谍战与硬核剧情",
        promptPrefix = "Cinematic realistic graphic novel illustration, filmic lighting, detailed textures, painterly realism with crisp comic framing",
        negativePrompt = "cartoonish caricature, chibi, flat vector, text, speech bubbles, watermark"
    );

    fun compilePanelPrompt(panel: ComicPanel): String {
        val parts = mutableListOf<String>()
        parts += promptPrefix.trim()

        val visual = panel.visualPrompt.trim()
        if (visual.isNotEmpty()) {
            parts += visual
        }

        val camera = panel.cameraAngle.trim()
        if (camera.isNotEmpty()) {
            parts += "camera framing: $camera"
        }

        val scene = panel.sceneName.trim()
        if (scene.isNotEmpty()) {
            parts += "scene: $scene"
        }

        val characters = panel.characterNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (characters.isNotEmpty()) {
            parts += "characters: ${characters.joinToString(", ")}"
        }

        val safeZone = panel.safeZoneHint.trim()
        if (safeZone.isNotEmpty()) {
            parts += "composition safe zone: $safeZone"
        }

        parts += MANDATORY_NO_TEXT_CONSTRAINT
        return parts.joinToString(separator = ", ")
    }

    companion object {
        const val MANDATORY_NO_TEXT_CONSTRAINT: String =
            "no text, no speech bubbles, no watermarks, clean comic art"
    }
}

@Serializable
enum class ComicPanelAspect(
    val ratioLabel: String,
    val widthRatio: Float,
    val heightRatio: Float
) {
    WIDE_16_9("16:9", 16f, 9f),
    STANDARD_4_3("4:3", 4f, 3f),
    SQUARE_1_1("1:1", 1f, 1f),
    PORTRAIT_3_4("3:4", 3f, 4f),
    TALL_9_16("9:16", 9f, 16f);

    val aspectRatio: Float
        get() = widthRatio / heightRatio
}

@Serializable
enum class ComicBubbleType(val label: String) {
    SPEECH("对白"),
    SHOUT("尖叫"),
    THOUGHT("内心"),
    WHISPER("低语"),
    NARRATION("旁白"),
    SFX("拟声词")
}

@Serializable
enum class ComicBubbleAnchor(
    val label: String,
    val defaultX: Float,
    val defaultY: Float
) {
    TOP_LEFT("左上", 0.22f, 0.14f),
    TOP_CENTER("正上", 0.50f, 0.14f),
    TOP_RIGHT("右上", 0.78f, 0.14f),
    BOTTOM_LEFT("左下", 0.22f, 0.84f),
    BOTTOM_CENTER("正下", 0.50f, 0.84f),
    BOTTOM_RIGHT("右下", 0.78f, 0.84f),
    CUSTOM("自定义", 0.50f, 0.50f)
}

@Serializable
enum class ComicPanelStatus {
    PENDING,
    RENDERING,
    READY,
    FAILED
}

@Serializable
enum class ComicPageLayoutTemplate(
    val label: String,
    val panelCount: Int
) {
    /**
     * 竖屏条漫三行纵排模板：与页面渲染器（`ComicLayoutEngine.computePagePanelRects`）的 3 行分格对齐；
     * 在 `WEBTOON_STRIP` 流式模式下，单页仍可按 1 格流式承载。
     */
    STRIP_VERTICAL("竖屏条漫", 3),
    GRID_2X2("四格均分", 4),
    HERO_TOP_3("顶跨三格", 3),
    HERO_BOTTOM_3("底跨三格", 3),
    CLASSIC_4_UNEVEN("经典错落四格", 4),
    DYNAMIC_5("五格快节奏", 5)
}

@Serializable
data class ComicSpeechBubble(
    val id: String,
    val speaker: String = "",
    val text: String,
    val type: ComicBubbleType = ComicBubbleType.SPEECH,
    val anchor: ComicBubbleAnchor = ComicBubbleAnchor.TOP_LEFT,
    val normalizedX: Float = anchor.defaultX,
    val normalizedY: Float = anchor.defaultY,
    val tailTowardX: Float? = null,
    val tailTowardY: Float? = null,
    val fontScale: Float = 1.0f
)

@Serializable
data class ComicPanel(
    val id: String,
    val panelIndex: Int,
    val pageIndex: Int = 0,
    val aspect: ComicPanelAspect = ComicPanelAspect.PORTRAIT_3_4,
    val visualPrompt: String,
    val safeZoneHint: String = "top 25% clean background",
    val cameraAngle: String = "medium shot",
    val characterNames: List<String> = emptyList(),
    val sceneName: String = "",
    val bubbles: List<ComicSpeechBubble> = emptyList(),
    val imagePath: String = "",
    val renderedPath: String = "",
    val status: ComicPanelStatus = ComicPanelStatus.PENDING,
    val qualityScore: Int = 0,
    val errorMessage: String = "",
    val revision: Int = 1,
    val seed: Long? = null,
    val historyImagePaths: List<String> = emptyList(),
    val isPlaceholder: Boolean = false,
    val usedRemote: Boolean? = null,
    val qualityStatus: ComicQualityStatus = ComicQualityStatus.NOT_CHECKED,
    val originalScore: Int? = null,
    val repairPrompt: String = "",
    val recheckResult: ComicPanelQualityReport? = null,
    val failureReason: String = ""
)

internal fun ComicPanel.mergeEditorDraft(expected: ComicPanel, draft: ComicPanel): ComicPanel {
    require(id == expected.id && id == draft.id)
    fun <T> merge(live: T, before: T, after: T): T {
        if (before == after) return live
        check(live == before || live == after) { "同一字段已被修改，请重新打开分格" }
        return after
    }
    return copy(cameraAngle = merge(cameraAngle, expected.cameraAngle, draft.cameraAngle),
        characterNames = merge(characterNames, expected.characterNames, draft.characterNames),
        aspect = merge(aspect, expected.aspect, draft.aspect), bubbles = merge(bubbles, expected.bubbles, draft.bubbles))
}

@Serializable
data class ComicPage(
    val pageIndex: Int,
    val layoutTemplate: ComicPageLayoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
    val panelIds: List<String> = emptyList(),
    val renderedPagePath: String = ""
)

@Serializable
data class ComicChapter(
    val id: String,
    val projectId: String,
    val chapterNumber: Int,
    val title: String,
    val format: ComicFormat = ComicFormat.WEBTOON_STRIP,
    val artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
    val panels: List<ComicPanel> = emptyList(),
    val pages: List<ComicPage> = emptyList(),
    val exportedStripPaths: List<String> = emptyList(),
    val exportedPdfPath: String = "",
    val exportedCbzPath: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
    val authorName: String = "",
    val seed: Long? = null,
    val lastReadPageIndex: Int = 0,
    val bookmarkedPageIndices: List<Int> = emptyList(),
    val contentVersion: Long = 0,
    val exportedVersion: Long? = null,
    val fidelityReport: ComicFidelityReport? = null,
    val processedChars: Int = 0,
    val truncated: Boolean = false,
    val exportedCoverPath: String = "",
    val exportOptionsKey: String = ""
) {
    val rightToLeft: Boolean get() = readingDirection == ComicReadingDirection.RTL

    fun renderedImagePaths(): List<String> = if (exportedVersion != contentVersion) emptyList() else buildList {
        if (exportedCoverPath.isNotBlank()) add(exportedCoverPath)
        if (format == ComicFormat.WEBTOON_STRIP) addAll(exportedStripPaths)
        else addAll(pages.sortedBy { it.pageIndex }.map { it.renderedPagePath })
    }

    fun exportPaths(): List<String> = if (exportedVersion != contentVersion) emptyList() else buildList {
        addAll(renderedImagePaths())
        add(exportedPdfPath)
        add(exportedCbzPath)
    }.filter { it.isNotBlank() }

    internal fun mediaPaths(): List<String> = buildList {
        panels.forEach { add(it.imagePath); add(it.renderedPath); addAll(it.historyImagePaths) }
        pages.forEach { add(it.renderedPagePath) }
        add(exportedCoverPath)
        addAll(exportedStripPaths)
        add(exportedPdfPath)
        add(exportedCbzPath)
    }.filter { it.isNotBlank() }

    internal fun checkedPages(): List<ComicPage> {
        val result = pages.ifEmpty { ComicScriptAdapter.autoAssignPages(panels, format) }.sortedBy { it.pageIndex }
        val ids = panels.map { it.id }
        val placed = result.flatMap { it.panelIds }
        require(ids.distinct().size == ids.size && placed.size == ids.size && placed.toSet() == ids.toSet() &&
            result.map { it.pageIndex }.distinct().size == result.size &&
            result.all { it.panelIds.size in 1..it.layoutTemplate.panelCount }) { "漫画分页缺格、重复或超出模板容量" }
        return result
    }
    fun toSummary(): ComicChapterSummary = ComicChapterSummary(
        id = id,
        projectId = projectId,
        chapterNumber = chapterNumber,
        title = title,
        format = format,
        artStyle = artStyle,
        panelCount = panels.size,
        readyPanelCount = panels.count { it.isUsable() },
        updatedAtMs = updatedAtMs
    )
}

@Serializable
data class ComicChapterSummary(
    val id: String,
    val projectId: String,
    val chapterNumber: Int,
    val title: String,
    val format: ComicFormat,
    val artStyle: ComicArtStyle,
    val panelCount: Int,
    val readyPanelCount: Int,
    val updatedAtMs: Long
)
