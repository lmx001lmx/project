package com.huangguo.drama.comic

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import com.huangguo.drama.domain.model.AspectSpec
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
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
    ),
    ILLUSTRATION_PAGE("插画页漫", "一页一图，完整保留构图和明暗");

    val isPaged: Boolean get() = this != WEBTOON_STRIP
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
    FINE_GRAYSCALE(
        label = "精细灰阶插画",
        subtitle = "细线稿、柔和灰阶和局部深黑，保留底图明暗",
        promptPrefix = "Grayscale manga illustration, delicate variable-weight ink lines, fine hair and fabric detail, layered midtones, soft transitions, selective deep blacks and clear highlights",
        negativePrompt = "flat cel shading, uniform halftone, heavy speed lines, crushed blacks, blown highlights, text, speech bubbles, watermark"
    ),
    CINEMATIC_REALISM(
        label = "电影写实漫",
        subtitle = "电影级构图与写实光影质感，适合历史、谍战与硬核剧情",
        promptPrefix = "Cinematic realistic graphic novel illustration, filmic lighting, detailed textures, painterly realism with crisp comic framing",
        negativePrompt = "cartoonish caricature, chibi, flat vector, text, speech bubbles, watermark"
    );

    fun compilePanelPrompt(
        panel: ComicPanel,
        suppressCompositeDirective: Boolean = false
    ): String {
        val parts = mutableListOf<String>()
        if (!panel.customStyleApplied) parts += promptPrefix.trim()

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

        panel.lightingKey?.let { key ->
            parts += when (key) {
                ComicLightingKey.HIGH_KEY -> "high-key bright illustration lighting, generous clean white negative space, airy delicate shading"
                ComicLightingKey.MID -> "balanced continuous midtone grayscale shading, soft tonal transitions, clean focal contrast"
                ComicLightingKey.LOW_KEY_SILHOUETTE -> "low-key dramatic dark mood lighting, deep atmospheric shadows, stark silhouette framing"
            }
        }

        val accentHint = panel.accentColorHint.trim()
        if (accentHint.isNotEmpty() && !accentHint.equals("none", ignoreCase = true)) {
            parts += "selective localized spot color accent ($accentHint) over restrained grayscale base"
        }

        val directorDirectives = panel.director?.toCloudPromptDirectives(
            characterNames = characters,
            actionBeat = panel.actionBeat,
            eyeLine = panel.eyeLine,
            compositeLayout = panel.compositeLayout,
            insetFocusPrompt = panel.insetFocusPrompt,
            suppressCompositeDirective = suppressCompositeDirective
        ) ?: buildList {
            if (panel.actionBeat.promptDirective.isNotBlank()) add(panel.actionBeat.promptDirective)
            if (panel.eyeLine.promptDirective.isNotBlank()) add(panel.eyeLine.promptDirective)
            if (!suppressCompositeDirective && panel.compositeLayout != null && panel.compositeLayout != WebtoonCompositeLayout.NONE) {
                val focus = panel.insetFocusPrompt.trim().takeIf { it.isNotEmpty() }?.let { " (inset focus: $it)" }.orEmpty()
                add("${panel.compositeLayout.promptDirective}$focus")
            }
        }
        directorDirectives.forEach { d ->
            if (d.isNotBlank() && !parts.any { it.contains(d, ignoreCase = true) }) {
                parts += d
            }
        }

        parts += MANDATORY_NO_TEXT_CONSTRAINT
        return parts.joinToString(separator = ", ")
    }

    /**
     * Merge base art-style negative constraints with custom style-pack exclusions instead of dropping
     * built-in quality/shading guards when a custom style is attached.
     */
    fun effectiveNegativePrompt(panel: ComicPanel): String {
        val repairNegatives = ComicRepair.negatives(panel)
        if (!panel.customStyleApplied && repairNegatives.isEmpty()) return negativePrompt
        val customNeg = if (panel.customStyleApplied) panel.drawnStyle?.negativePrompt.orEmpty() else ""
        val customAllowsColor = !panel.drawnStyle?.accentPaletteHex.isNullOrEmpty() ||
            panel.accentColorHint.isNotBlank() && !panel.accentColorHint.equals("none", ignoreCase = true) ||
            panel.drawnStyle?.prompt?.let { p ->
                val lower = p.lowercase()
                lower.contains("spot color") || lower.contains("点缀") || lower.contains("局部") || lower.contains("色彩") || lower.contains("color accent")
            } == true
        val merged = LinkedHashMap<String, String>()
        fun addTokens(raw: String, skipTokens: Set<String> = emptySet()) {
            raw.split(',', '，', ';', '；').forEach { token ->
                val trimmed = token.trim()
                if (trimmed.isEmpty()) return@forEach
                val key = trimmed.lowercase()
                if (key in skipTokens) return@forEach
                merged.putIfAbsent(key, trimmed)
            }
        }
        val skipBase = if (panel.customStyleApplied && customAllowsColor) setOf("full color", "color", "colorful", "vibrant colors") else emptySet()
        addTokens(customNeg)
        addTokens(negativePrompt, skipBase)
        addTokens("text, captions, speech bubbles, watermark")
        repairNegatives.forEach { addTokens(it) }
        return merged.values.joinToString(", ")
    }

    companion object {
        const val MANDATORY_NO_TEXT_CONSTRAINT: String =
            "no text, no speech bubbles, no watermarks, clean comic art"
    }
}

@Serializable
enum class ComicPanelAspect(
    override val ratioLabel: String,
    override val widthRatio: Float,
    override val heightRatio: Float
) : AspectSpec {
    WIDE_16_9("16:9", 16f, 9f),
    ULTRAWIDE_21_9("21:9", 21f, 9f),
    STANDARD_4_3("4:3", 4f, 3f),
    SQUARE_1_1("1:1", 1f, 1f),
    PORTRAIT_3_4("3:4", 3f, 4f),
    PORTRAIT_4_5("4:5", 4f, 5f),
    TALL_9_16("9:16", 9f, 16f),
    TALL_1_2("1:2", 1f, 2f),
    TALL_9_21("9:21", 9f, 21f),
    PORTRAIT_2_3("2:3", 2f, 3f);

    override val aspectRatio: Float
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
    CUSTOM("自定义", 0.50f, 0.50f),
    GUTTER_TOP("上留白带", 0.50f, -0.06f),
    GUTTER_BOTTOM("下留白带", 0.50f, 1.06f),
    BORDER_OVERLAP_TOP("跨上边线", 0.50f, 0.0f),
    BORDER_OVERLAP_BOTTOM("跨下边线", 0.50f, 1.0f)
}

@Serializable
enum class ComicBubblePlacementZone(val label: String) {
    IN_PANEL("格内"),
    GUTTER_ABOVE("上留白带悬浮"),
    GUTTER_BELOW("下留白带悬浮"),
    STRADDLE_TOP("跨上边线悬浮"),
    STRADDLE_BOTTOM("跨下边线悬浮")
}

@Serializable
enum class ComicBubbleSubPanel(val label: String) {
    PRIMARY("主格"),
    SECONDARY("副格/插格")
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
    SPLIT_2("双格均分", 2),
    CLASSIC_4_UNEVEN("经典错落四格", 4),
    DYNAMIC_5("五格快节奏", 5),
    FULL_PAGE("单幅插画", 1)
}

@Serializable
enum class ComicSfxFont(val label: String) {
    DEFAULT("默认"), HEAVY("粗黑"), SERIF("衬线"), MONO("等宽"),
    HANDWRITTEN("手写颤抖"), WHISPER_MIST("水雾气音")
}

@Serializable
data class ComicSfxStyle(
    val font: ComicSfxFont = ComicSfxFont.DEFAULT,
    val rotation: Float = -11f,
    val outlineScale: Float = 1f,
    /** 手写颤抖偏移幅度（px），>0 时按字形施加确定性微颤抖位移与偏角。 */
    val jitterPx: Float = 0f,
    /** 弧线排布弯曲率（-1f..1f；0 为直线，>0 上拱，<0 下弯）。 */
    val arcCurvature: Float = 0f,
    /** 水雾/柔光半透明度（0.25f..1.0f；默认 1.0 不透）。 */
    val mistBlurAlpha: Float = 1.0f
)

@Serializable
enum class ComicToneMode(val label: String) {
    NONE("原图直出"),
    SOFT_GRAYSCALE("柔和连续灰阶"),
    GRAYSCALE_SPOT_COLOR("灰阶保留点缀色"),
    MONO_HIGH_CONTRAST("高反差黑白")
}

@Serializable
enum class ComicLightingKey(val label: String) {
    HIGH_KEY("高调留白"),
    MID("均衡灰阶"),
    LOW_KEY_SILHOUETTE("暗调剪影")
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ComicTonePostProcess(
    val mode: ComicToneMode = ComicToneMode.NONE,
    val spotSaturationThreshold: Float = 0.28f,
    val spotPreservation: Float = 1.0f,
    val contrast: Float = 1.06f,
    val blackPoint: Float = 0.0f,
    val whitePoint: Float = 1.0f,
    val vignetteStrength: Float = 0.0f,
    val bottomFadeDarkness: Float = 0.0f,
    val grainStrength: Float = 0.0f,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val warmGlowStrength: Float = 0.0f
) {
    fun hasEffect(): Boolean = mode != ComicToneMode.NONE ||
        absDiff(contrast, 1f) > 0.005f ||
        blackPoint > 0.005f ||
        whitePoint < 0.995f ||
        vignetteStrength > 0.005f ||
        bottomFadeDarkness > 0.005f ||
        grainStrength > 0.005f ||
        warmGlowStrength > 0.005f

    private fun absDiff(a: Float, b: Float): Float = if (a >= b) a - b else b - a

    companion object {
        val ILLUSTRATION_SPOT_COLOR = ComicTonePostProcess(
            mode = ComicToneMode.GRAYSCALE_SPOT_COLOR,
            spotSaturationThreshold = 0.28f,
            spotPreservation = 1.0f,
            contrast = 1.06f,
            vignetteStrength = 0.12f,
            grainStrength = 0.03f
        )

        val DARK_EMOTIONAL = ComicTonePostProcess(
            mode = ComicToneMode.GRAYSCALE_SPOT_COLOR,
            spotSaturationThreshold = 0.26f,
            spotPreservation = 1.0f,
            contrast = 1.14f,
            blackPoint = 0.02f,
            vignetteStrength = 0.26f,
            bottomFadeDarkness = 0.34f,
            grainStrength = 0.04f
        )
    }
}

@Serializable
data class ComicTypographyConfig(
    val bodyFontPath: String = "",
    val serifFontPath: String = "",
    val sfxFontPath: String = "",
    val sfxAccentHex: String = "",
    val inkHex: String = "",
    val panelBorderWidthScale: Float = 1f,
    val pageBorderWidthScale: Float = 1f,
    val bubbleStrokeWidthScale: Float = 1f,
    val sfxStrokeWidthScale: Float = 1f,
    val sfxRotationDegrees: Float = -11f
)

@Serializable
data class ComicPanelEffects(
    val speedLines: Boolean = false,
    val focusLines: Boolean = false,
    val screentone: Boolean = false,
    val preserveOriginal: Boolean = false,
    val postProcess: ComicTonePostProcess? = null
) {
    companion object {
        fun forStyle(style: ComicArtStyle?) = ComicPanelEffects(
            focusLines = style == ComicArtStyle.BW_MANGA_TONE,
            screentone = style == ComicArtStyle.BW_MANGA_TONE
        )
    }
}

@Serializable
enum class ComicCaption(val label: String, val color: Int, val outline: Int) {
    BLUE("深蓝白边", 0xFF141080.toInt(), -1),
    CYAN("浅青黑边", 0xFFAAE2F0.toInt(), 0xFF10202C.toInt()),
    GOLD("浅金黑边", 0xFFFFE58A.toInt(), 0xFF241D10.toInt()),
    WHITE("白字黑边", -1, 0xFF171717.toInt()),
    ROSE("玫红深边", 0xFFC4516C.toInt(), 0xFF280D16.toInt()),
    CRIMSON("绯红黑边", 0xFFD92638.toInt(), 0xFF1A0709.toInt()),
    ICE_BLUE("冰青深蓝", 0xFF62B1C7.toInt(), 0xFF0E1D2B.toInt()),
    AMBER("琥珀黑边", 0xFFE1B04E.toInt(), 0xFF241708.toInt())
}

@Serializable
data class ComicCaptionStyle(
    val fillHex: String = "",
    val outlineHex: String = "",
    val secondaryOutlineHex: String = "",
    val glowColorHex: String = "",
    val glowRadiusScale: Float = 0f,
    val gradientEndHex: String = "",
    val strokeScale: Float = 0.7f
)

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
    val fontScale: Float = 1.0f,
    val verticalTextOverride: Boolean? = null,
    val sfxStyle: ComicSfxStyle? = null,
    val caption: ComicCaption? = null,
    val captionStyle: ComicCaptionStyle? = null,
    val placementZone: ComicBubblePlacementZone = ComicBubblePlacementZone.IN_PANEL,
    val targetSubPanel: ComicBubbleSubPanel = ComicBubbleSubPanel.PRIMARY
)

@Serializable
data class ComicStyleSnapshot(
    val name: String,
    val prompt: String,
    val negativePrompt: String = "",
    val styleWeight: Float = 0.7f,
    val accentPaletteHex: List<String> = emptyList(),
    val loraName: String = "",
    val loraWeight: Float = 0.75f,
    val tonePostProcess: ComicTonePostProcess? = null
)
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ComicPanelCandidate(
    val id: String,
    val imagePath: String,
    val seed: Long? = null,
    val qualityScore: Int = 0,
    val qualityStatus: ComicQualityStatus = ComicQualityStatus.NOT_CHECKED,
    val summary: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val drawnStyle: ComicStyleSnapshot? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val actualModelName: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val actualModelFamily: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val routeReason: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val review: ComicPanelQualityReport? = null
)

@Serializable
enum class ComicOcclusionStyle(val label: String) {
    NONE("无遮挡"),
    LIGHT_BEAM("圣光"),
    STEAM_MIST("水雾蒸汽"),
    MOSAIC("马赛克")
}

@Serializable
data class ComicOcclusionRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val style: ComicOcclusionStyle = ComicOcclusionStyle.STEAM_MIST,
    val intensity: Float = 0.82f
)

@Serializable
data class ComicPanel(
    val id: String,
    val panelIndex: Int,
    val pageIndex: Int = 0,
    val aspect: ComicPanelAspect = ComicPanelAspect.WIDE_16_9,
    val visualPrompt: String,
    val safeZoneHint: String = "top 25% clean background",
    val cameraAngle: String = "",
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
    val failureReason: String = "",
    val needsRedraw: Boolean = false,
    val candidates: List<ComicPanelCandidate> = emptyList(),
    val sourceRange: ComicSourceRange? = null,
    val replacementRevision: Int? = null,
    val effects: ComicPanelEffects? = null,
    val drawnStyle: ComicStyleSnapshot? = null,
    // Parallel to historyImagePaths so archive path remapping cannot leak local paths.
    val historyStyles: List<ComicStyleSnapshot?> = emptyList(),
    val lightingKey: ComicLightingKey? = null,
    val accentColorHint: String = "",
    val gutterTransition: WebtoonGutterTransition? = null,
    val gutterHeightMultiplier: Float = 1.0f,
    val compositeLayout: WebtoonCompositeLayout? = null,
    val secondaryImagePath: String = "",
    val insetFocusPrompt: String = "",
    val secondaryCropFocusX: Float = 0.5f,
    val secondaryCropFocusY: Float = 0.5f,
    val compositeSecondaryRatio: Float = 0.36f,
    val compositeDiagonalAngleOffset: Float = 0.08f,
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val poseTemplateTag: String = "",
    val director: com.huangguo.drama.domain.model.ComicDirectorSnapshot? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val occlusionRegions: List<ComicOcclusionRegion> = emptyList(),
    /** Optional per-panel cloud model override (e.g. "agnes-image-2.5-flash" or "gpt-image-2.6-sunburst"). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val modelOverride: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val plannedStates: List<com.huangguo.drama.domain.model.CharacterSceneState> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val observedStates: List<com.huangguo.drama.domain.model.CharacterSceneState> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val actualModelName: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val actualModelFamily: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val routeReason: String = "",
    // Request-only: the project lock replaces the built-in style prefix, never the no-text constraint.
    @kotlinx.serialization.Transient val customStyleApplied: Boolean = false
) {
    internal fun styleForImage(path: String): ComicStyleSnapshot? {
        if (path == imagePath) return drawnStyle
        return historyStyles.getOrNull(historyImagePaths.indexOf(path))
            ?: candidates.firstOrNull { it.imagePath == path }?.drawnStyle
    }

    internal fun stylesForHistory(
        paths: List<String>, fallback: (String) -> ComicStyleSnapshot? = { null }
    ): List<ComicStyleSnapshot?> {
        val prior = historyImagePaths.withIndex().associate { (i, path) -> path to historyStyles.getOrNull(i) }
        return paths.map { path ->
            when {
                path == imagePath -> drawnStyle
                path in prior -> prior[path]
                else -> fallback(path)
            }
        }.dropLastWhile { it == null }
    }

    val preservesOriginal: Boolean get() = drawnStyle != null || effects?.preserveOriginal == true

    fun resolvedEffects(style: ComicArtStyle?, fullPage: Boolean = false): ComicPanelEffects =
        effects ?: if (fullPage || preservesOriginal) ComicPanelEffects() else ComicPanelEffects.forStyle(style)

    fun resolvedPostProcess(chapterPostProcess: ComicTonePostProcess? = null): ComicTonePostProcess? {
        val explicit = effects?.postProcess
        if (explicit != null) return explicit.takeIf { it.hasEffect() }
        val chapterLevel = chapterPostProcess?.takeIf { it.hasEffect() }
        if (chapterLevel != null) return chapterLevel
        return drawnStyle?.tonePostProcess?.takeIf { it.hasEffect() }
    }

    val canConfirmReplacement: Boolean get() = needsRedraw && replacementRevision == revision &&
        status == ComicPanelStatus.READY && imagePath.isNotBlank() && !isPlaceholder &&
        qualityStatus == ComicQualityStatus.NOT_CHECKED
}

/** An earlier drawing or score cannot certify a changed drawing brief. Bubble edits are independent. */
internal fun ComicPanel.invalidateDrawing(): ComicPanel = copy(
    candidates = emptyList(), renderedPath = "", needsRedraw = needsRedraw || imagePath.isNotBlank(),
    replacementRevision = null,
    qualityScore = 0, qualityStatus = ComicQualityStatus.NOT_CHECKED, originalScore = null,
    recheckResult = null, repairPrompt = ""
)

fun ComicPanel.mergeEditorDraft(expected: ComicPanel, draft: ComicPanel): ComicPanel {
    require(id == expected.id && id == draft.id)
    fun <T> merge(live: T, before: T, after: T): T {
        if (before == after) return live
        check(live == before || live == after) { "同一字段已被修改，请重新打开分格" }
        return after
    }
    val merged = copy(
        visualPrompt = merge(visualPrompt, expected.visualPrompt, draft.visualPrompt),
        cameraAngle = merge(cameraAngle, expected.cameraAngle, draft.cameraAngle),
        characterNames = merge(characterNames, expected.characterNames, draft.characterNames),
        aspect = merge(aspect, expected.aspect, draft.aspect),
        lightingKey = merge(lightingKey, expected.lightingKey, draft.lightingKey),
        accentColorHint = merge(accentColorHint, expected.accentColorHint, draft.accentColorHint),
        effects = merge(effects, expected.effects, draft.effects),
        bubbles = merge(bubbles, expected.bubbles, draft.bubbles),
        gutterTransition = merge(gutterTransition, expected.gutterTransition, draft.gutterTransition),
        gutterHeightMultiplier = merge(gutterHeightMultiplier, expected.gutterHeightMultiplier, draft.gutterHeightMultiplier),
        compositeLayout = merge(compositeLayout, expected.compositeLayout, draft.compositeLayout),
        secondaryImagePath = merge(secondaryImagePath, expected.secondaryImagePath, draft.secondaryImagePath),
        insetFocusPrompt = merge(insetFocusPrompt, expected.insetFocusPrompt, draft.insetFocusPrompt),
        secondaryCropFocusX = merge(secondaryCropFocusX, expected.secondaryCropFocusX, draft.secondaryCropFocusX),
        secondaryCropFocusY = merge(secondaryCropFocusY, expected.secondaryCropFocusY, draft.secondaryCropFocusY),
        compositeSecondaryRatio = merge(compositeSecondaryRatio, expected.compositeSecondaryRatio, draft.compositeSecondaryRatio),
        compositeDiagonalAngleOffset = merge(compositeDiagonalAngleOffset, expected.compositeDiagonalAngleOffset, draft.compositeDiagonalAngleOffset),
        actionBeat = merge(actionBeat, expected.actionBeat, draft.actionBeat),
        eyeLine = merge(eyeLine, expected.eyeLine, draft.eyeLine),
        poseTemplateTag = merge(poseTemplateTag, expected.poseTemplateTag, draft.poseTemplateTag),
        director = merge(director, expected.director, draft.director),
        occlusionRegions = merge(occlusionRegions, expected.occlusionRegions, draft.occlusionRegions),
        plannedStates = merge(plannedStates, expected.plannedStates, draft.plannedStates),
        modelOverride = merge(modelOverride, expected.modelOverride, draft.modelOverride)
    )
    val drawingFieldsChanged = merged.visualPrompt != visualPrompt || merged.cameraAngle != cameraAngle ||
        merged.characterNames != characterNames || merged.aspect != aspect ||
        merged.lightingKey != lightingKey || merged.accentColorHint != accentColorHint ||
        merged.insetFocusPrompt != insetFocusPrompt ||
        merged.actionBeat != actionBeat ||
        merged.eyeLine != eyeLine ||
        merged.director != director || merged.plannedStates != plannedStates
    val layoutFieldsChanged = merged.effects != effects || merged.bubbles != bubbles ||
        merged.occlusionRegions != occlusionRegions ||
        merged.gutterTransition != gutterTransition ||
        merged.gutterHeightMultiplier != gutterHeightMultiplier ||
        merged.compositeLayout != compositeLayout ||
        merged.secondaryImagePath != secondaryImagePath ||
        merged.secondaryCropFocusX != secondaryCropFocusX ||
        merged.secondaryCropFocusY != secondaryCropFocusY ||
        merged.compositeSecondaryRatio != compositeSecondaryRatio ||
        merged.compositeDiagonalAngleOffset != compositeDiagonalAngleOffset
    return when {
        drawingFieldsChanged -> merged.invalidateDrawing()
        layoutFieldsChanged -> merged.copy(renderedPath = "")
        else -> merged
    }
}

@Serializable
data class ComicPage(
    val pageIndex: Int,
    val layoutTemplate: ComicPageLayoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
    val panelIds: List<String> = emptyList(),
    val renderedPagePath: String = "",
    val isDoubleSpread: Boolean = false,
    val borderless: Boolean = false,
    val bleedOut: Boolean = false,
    val customPanelWeights: List<Float> = emptyList(),
    val gutterScale: Float = 1.0f,
    val marginScale: Float = 1.0f
)

@OptIn(ExperimentalSerializationApi::class)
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
    // A checkpoint written in the creation millisecond must not lose its edition identity.
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val createdAtMs: Long = System.currentTimeMillis(),
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val updatedAtMs: Long = System.currentTimeMillis(),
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
    val exportOptionsKey: String = "",
    val includeCoverPage: Boolean = false,
    val enableQualityGate: Boolean = false,
    val selectedCharacterNames: List<String>? = null,
    val sourceNovelText: String = "",
    val sourceCharRangeLabel: String = "",
    val parentChapterNumber: Int? = null,
    val subEpisodeIndex: Int? = null,
    val subEpisodeTotal: Int? = null,
    val groupId: String = "",
    val editionLabel: String = "",
    val isPrimaryEdition: Boolean = true,
    val defaultAspect: ComicPanelAspect = ComicPanelAspect.WIDE_16_9,
    val continuityNotes: String = "",
    // Original production target. Manual splits and merges do not change it.
    val requestedPanelCount: Int? = null,
    // Written atomically with the content, so a crash before the next batch checkpoint is recoverable.
    val lastProductionBatchId: String = "",
    // Legacy chapters have no request record. A recorded null count means automatic layout.
    val productionRequestRecorded: Boolean = false,
    val mixedAspectRequested: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val lastReadPanelOffsetPx: Int = 0,
    // Key presence means marked, even if the optional annotation is empty. Not a quality verdict.
    @EncodeDefault(EncodeDefault.Mode.NEVER) val repairNotes: Map<String, String> = emptyMap(),
    // Explicit panel ID -> Room shot ID; never infer a permanent link from position.
    @EncodeDefault(EncodeDefault.Mode.NEVER) val shotLinks: Map<String, String> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val endSnapshot: ComicChapterEndSnapshot? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val tonePostProcess: ComicTonePostProcess? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val typography: ComicTypographyConfig? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val hookEnding: String = ""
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

    fun mediaPaths(): List<String> = buildList {
        panels.forEach {
            add(it.imagePath)
            add(it.renderedPath)
            add(it.secondaryImagePath)
            addAll(it.historyImagePaths)
            it.candidates.forEach { cand -> add(cand.imagePath) }
        }
        pages.forEach { add(it.renderedPagePath) }
        add(exportedCoverPath)
        addAll(exportedStripPaths)
        add(exportedPdfPath)
        add(exportedCbzPath)
        endSnapshot?.anchorImagePath?.let(::add)
    }.filter { it.isNotBlank() }

    fun hasCompleteLayout(): Boolean = !truncated && panels.isNotEmpty() && panels.none { it.id.isBlank() } &&
        runCatching { checkedPages() }.isSuccess

    fun isFullPage(panel: ComicPanel): Boolean = pages.firstOrNull { panel.id in it.panelIds }?.let {
        it.layoutTemplate == ComicPageLayoutTemplate.FULL_PAGE
    } ?: (format == ComicFormat.ILLUSTRATION_PAGE)

    fun readingPages(): List<ComicPage> = if (format == ComicFormat.ILLUSTRATION_PAGE && pages.isEmpty()) {
        ComicScriptAdapter.autoAssignPages(panels.sortedBy { it.panelIndex }, format)
    } else comicReadingPages(pages, panels)

    fun checkedPages(): List<ComicPage> {
        val result = pages.ifEmpty { ComicScriptAdapter.autoAssignPages(panels, format) }.sortedBy { it.pageIndex }
        val ids = panels.map { it.id }
        val placed = result.flatMap { it.panelIds }
        require(ids.distinct().size == ids.size && placed.size == ids.size && placed.toSet() == ids.toSet() &&
            result.map { it.pageIndex }.distinct().size == result.size &&
            result.all { it.panelIds.size in 1..it.layoutTemplate.panelCount }) { "漫画分页缺格、重复或超出模板容量" }
        return result
    }
    fun toSummary(requireVision: Boolean = false): ComicChapterSummary = ComicChapterSummary(
        id = id,
        projectId = projectId,
        chapterNumber = chapterNumber,
        title = title,
        format = format,
        artStyle = artStyle,
        panelCount = panels.size,
        readyPanelCount = panels.count { it.isProductionReady(enableQualityGate, requireVision) },
        updatedAtMs = updatedAtMs,
        parentChapterNumber = parentChapterNumber,
        subEpisodeIndex = subEpisodeIndex,
        contentVersion = contentVersion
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
    val updatedAtMs: Long,
    val parentChapterNumber: Int? = null,
    val subEpisodeIndex: Int? = null,
    val contentVersion: Long = 0
)

/**
 * 多版本管理的版本组键：按阅读槽位（原章号/父章号 + 子话序号）分组，
 * 与发行主稿分组、阅读排序及 `NovelAgentComicTools` 主版本导出保持一致；
 * 同一槽位的历史分支稿无论是否填写显式 groupId 都归为同一主稿组。
 * 非拆分子话（subEpisodeIndex == null）与显式子话序号分开，避免与导出分组错位。
 */
fun ComicChapter.editionGroupKey(): String {
    val slot = parentChapterNumber ?: chapterNumber
    val sub = subEpisodeIndex?.let { "sub$it" } ?: "main"
    return "slot:$slot:$sub"
}

enum class ComicRetryCategory(val label: String) {
    FAILED("实际失败"),
    PENDING_REVIEW("待审"),
    UNSELECTED("未选"),
    NEEDS_REDRAW("待重绘")
}

/** 全书问题分格分类：只有 FAILED 属于默认可付费重试目标。 */
fun ComicPanel.retryCategory(): ComicRetryCategory? {
    if (needsRedraw) return ComicRetryCategory.NEEDS_REDRAW
    val readable = runCatching { hasReadableImage() }.getOrDefault(false)
    if (!readable && candidates.isNotEmpty()) return ComicRetryCategory.UNSELECTED
    if (status == ComicPanelStatus.PENDING || status == ComicPanelStatus.RENDERING) return ComicRetryCategory.PENDING_REVIEW
    if (status == ComicPanelStatus.FAILED ||
        qualityStatus == ComicQualityStatus.VISION_FAILED ||
        (status == ComicPanelStatus.READY && !readable)
    ) {
        return ComicRetryCategory.FAILED
    }
    if (needsVisionReview() || hasLocalAspectFailure() || qualityScore in 1 until ComicQualityGate.DEFAULT_PASS_THRESHOLD)
        return ComicRetryCategory.PENDING_REVIEW
    return null
}

fun ComicPanel.retryCategoryReason(category: ComicRetryCategory): String = when (category) {
    ComicRetryCategory.FAILED -> failureReason.ifBlank {
        errorMessage.ifBlank {
            when {
                qualityStatus == ComicQualityStatus.VISION_FAILED -> "视觉质检未通过"
                status == ComicPanelStatus.FAILED -> "生图失败"
                else -> "成图缺失或损坏"
            }
        }
    }
    ComicRetryCategory.NEEDS_REDRAW -> "提示词已修改，需重绘"
    ComicRetryCategory.UNSELECTED -> "已有 ${candidates.size} 张候选图待选定"
    ComicRetryCategory.PENDING_REVIEW -> {
        val usable = runCatching { isUsable() }.getOrDefault(false)
        when {
            hasLocalAspectFailure() -> "画幅偏差过大，待复核"
            !usable && qualityStatus == ComicQualityStatus.VISION_ERROR -> "视觉质检异常，待复审"
            !usable && (status == ComicPanelStatus.PENDING || status == ComicPanelStatus.RENDERING) -> "草稿待审，尚未成图"
            !usable -> "成图待复核"
            qualityStatus == ComicQualityStatus.NOT_CHECKED -> "尚未质检"
            qualityStatus == ComicQualityStatus.LOCAL_ONLY && qualityScore >= ComicQualityGate.DEFAULT_PASS_THRESHOLD -> "仅本地检查，待视觉复核"
            else -> "画质评分偏低（${qualityScore}分）"
        }
    }
}

data class ComicRetryItem(
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val panelId: String,
    val panelIndex: Int,
    val category: ComicRetryCategory,
    val reason: String
)

data class ComicBookRetryPlan(
    val items: List<ComicRetryItem> = emptyList(),
    val versions: Map<String, Pair<Long, Long>> = emptyMap()
) {
    val failedItems: List<ComicRetryItem> get() = items.filter { it.category == ComicRetryCategory.FAILED }
    fun itemsOf(category: ComicRetryCategory): List<ComicRetryItem> = items.filter { it.category == category }
    fun count(category: ComicRetryCategory): Int = items.count { it.category == category }
    fun hasDefaultTargets(): Boolean = items.any { it.category == ComicRetryCategory.FAILED }
    fun defaultTargetPanelIdsByChapter(): Map<String, Set<String>> =
        failedItems.groupBy { it.chapterId }.mapValues { (_, rows) -> rows.map { it.panelId }.toSet() }
}

fun buildComicBookRetryPlan(chapters: List<ComicChapter>, requireVision: Boolean = false): ComicBookRetryPlan {
    val items = mutableListOf<ComicRetryItem>()
    chapters.sortedWith(comicReadingOrder).forEach { chapter ->
        chapter.panels.sortedBy { it.panelIndex }.forEach panelLoop@{ panel ->
            val category = panel.retryCategory() ?: if (chapter.enableQualityGate && !panel.hasPassingScore(requireVision)) {
                ComicRetryCategory.PENDING_REVIEW
            } else return@panelLoop
            items += ComicRetryItem(
                chapterId = chapter.id,
                chapterNumber = chapter.chapterNumber,
                chapterTitle = chapter.title,
                panelId = panel.id,
                panelIndex = panel.panelIndex,
                category = category,
                reason = panel.retryCategoryReason(category)
            )
        }
    }
    val targets = items.filter { it.category == ComicRetryCategory.FAILED }.map { it.chapterId }.toSet()
    return ComicBookRetryPlan(items, chapters.filter { it.id in targets }.associate { it.id to (it.createdAtMs to it.contentVersion) })
}

/** 全书重试结束后的逐项核对结果：成功 / 失败 / 跳过，以及未复核的剩余失败格数。 */
data class ComicBookRetryReport(
    val attemptedPanels: Int = 0,
    val succeededPanels: Int = 0,
    val failedPanels: Int = 0,
    val skippedPanels: Int = 0,
    val skippedByCategory: Map<ComicRetryCategory, Int> = emptyMap(),
    val failureMessages: List<String> = emptyList(),
    val succeededPanelIds: List<String> = emptyList(),
    val failedPanelIds: List<String> = emptyList(),
    val remainingFailedPanels: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun summaryText(): String = buildString {
        append("成功 ${succeededPanels} 格，失败 ${failedPanels} 格，跳过 ${skippedPanels} 格")
        if (remainingFailedPanels > 0) append("；重试后仍剩 ${remainingFailedPanels} 格实际失败")
    }
}

@Serializable
data class ComicOmnibusSource(
    val chapterId: String,
    val createdAtMs: Long,
    val contentVersion: Long,
    val exportPaths: List<String>
)

@Serializable
data class ComicOmnibusManifest(
    val projectId: String,
    val sources: List<ComicOmnibusSource>,
    val pageCount: Int,
    val fileNames: List<String>,
    val frontMatterPageCount: Int = 0,
    val allPrimaries: Boolean = false,
    val primarySources: List<ComicPublishSourceChapter> = emptyList()
)
