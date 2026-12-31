package com.huangguo.drama.data.remote
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.media.moveFileAtomically
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.huangguo.drama.comic.ComicImageBinding
import com.huangguo.drama.comic.ComicPublishManifest
import com.huangguo.drama.comic.ComicReferenceKind
import com.huangguo.drama.comic.numberedInstructions
import com.huangguo.drama.comic.ComicRegionEditMode
import com.huangguo.drama.comic.ComicRegionMaskCompositor
import com.huangguo.drama.domain.model.ToptoonScriptRules
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageModelFamily
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Base64
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.random.Random


/**
 * 面向云端自然语言模型（gpt-image-2.6-sunburst / agnes-image-2.5-flash 等 OPENAI_COMPAT）的上下文元数据：
 * 传递着装褪卸状态与角色参考图绑定，使半褪/全褪镜头在云端同样自动裁切纯头部肖像，阻断全身穿衣定妆照压过提示词。
 */
class CloudImagePanelContext(
    val wardrobeState: String = "",
    val characterWardrobeStates: Map<String, String> = emptyMap(),
    val bindings: List<ComicImageBinding> = emptyList(),
    val cloudSafetyTier: WebtoonCloudSafetyTier? = null,
    val compactPromptForNl: Boolean = true,
    val forceHeadOnlyRef: Boolean = false,
    val modelFamily: ImageModelFamily = ImageModelFamily.AUTO
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CloudImagePanelContext>
}

private val NL_CLOUD_MODEL_REGEX = Regex(
    """gpt-image|agnes-image|\bagnes\b|imagen|gemini.*image|nano-banana|dall-e-3""",
    RegexOption.IGNORE_CASE
)

/** 判断是否为依赖自然语言理解的商业云端生图模型（支持显式 [modelFamily] 覆盖中转别名）。 */
fun isNaturalLanguageCloudModel(
    modelName: String,
    modelFamily: ImageModelFamily = ImageModelFamily.AUTO
): Boolean = when (modelFamily) {
    ImageModelFamily.GPT_IMAGE_26_SUNBURST, ImageModelFamily.AGNES_IMAGE_25_FLASH -> true
    ImageModelFamily.AUTO -> NL_CLOUD_MODEL_REGEX.containsMatchIn(modelName.trim())
}

private val AGNES_MODEL_REGEX = Regex("""(?:^|[/:])agnes(?:-image)?(?:-|/|${'$'})|agnes-image""", RegexOption.IGNORE_CASE)

internal fun isAgnesImageModel(
    modelName: String,
    modelFamily: ImageModelFamily = ImageModelFamily.AUTO
): Boolean = when (modelFamily) {
    ImageModelFamily.AGNES_IMAGE_25_FLASH -> true
    ImageModelFamily.GPT_IMAGE_26_SUNBURST -> false
    ImageModelFamily.AUTO -> AGNES_MODEL_REGEX.containsMatchIn(modelName.trim())
}

/**
 * 将条漫/分镜画幅映射到 Agnes Image 2.5 Flash 原生支持的 `ratio` 枚举值，
 * 避免因缺少 `ratio` 参数或非标准 WxH 静默回退为 1:1 方形构图。
 */
fun resolveAgnesRatioParam(aspectRatio: String?, effectiveSize: String): String {
    val raw = aspectRatio?.trim().orEmpty()
    when (raw) {
        "1:1", "3:4", "4:3", "16:9", "9:16", "2:3", "3:2", "21:9" -> return raw
        "9:21", "1:2" -> return "9:16"
        "4:5" -> return "3:4"
        "5:4" -> return "4:3"
    }
    val dims = Regex("""(\d{1,5})\s*[xX×*]\s*(\d{1,5})""").find(effectiveSize.trim())
    if (dims != null) {
        val w = dims.groupValues[1].toIntOrNull() ?: 0
        val h = dims.groupValues[2].toIntOrNull() ?: 0
        if (w > 0 && h > 0) {
            val r = w.toDouble() / h.toDouble()
            return when {
                r <= 0.62 -> "9:16"
                r <= 0.71 -> "2:3"
                r <= 0.88 -> "3:4"
                r <= 1.14 -> "1:1"
                r <= 1.42 -> "4:3"
                r <= 1.64 -> "3:2"
                r <= 2.05 -> "16:9"
                else -> "21:9"
            }
        }
    }
    return "9:16"
}

/**
 * 将像素尺寸映射为 Agnes Image 2.5 Flash 推荐档位（1K/2K/3K/4K），与 `ratio` 配合使用。
 */
fun resolveAgnesSizeTier(size: String): String {
    val upper = size.trim().uppercase()
    if (upper in setOf("1K", "2K", "3K", "4K")) return upper
    val dims = Regex("""(\d{1,5})\s*[xX×*]\s*(\d{1,5})""").find(upper) ?: return "2K"
    val w = dims.groupValues[1].toLongOrNull() ?: return "2K"
    val h = dims.groupValues[2].toLongOrNull() ?: return "2K"
    val area = w * h
    return when {
        area <= 1_200_000L -> "1K"
        area <= 4_500_000L -> "2K"
        area <= 9_500_000L -> "3K"
        else -> "4K"
    }
}

private val AGNES_BATHROOM_SCENE_REGEX = Regex("""卫生间|浴室|淋浴|花洒|水龙头|bathroom|shower""", RegexOption.IGNORE_CASE)
private val AGNES_BEDSHEET_CONFLICT_REGEX = Regex("""柔软被褥[、,，]?床单褶皱|柔软被褥|床单褶皱|被褥遮挡""")
private val AGNES_LV_BADGE_REGEX = Regex("""Lv\.\d+\s*""", RegexOption.IGNORE_CASE)
private val AGNES_INLINE_NEG_REGEX = Regex("""[，,]\s*避免元素[：:][^。\n]*""")
private val AGNES_STORY_BIBLE_REGEX = Regex("""(?:^|[。，,\n])\s*(?:全书美术与时代设定(?:锚点|摘要)（Story Bible）[：:]|【全书美术与时代设定(?:锚点|摘要)（Story Bible）】|【Story Bible】)[^。\n]*[。]?""")
private val CLOUD_NARRATION_ECHO_REGEX = Regex("""[，,]\s*(?:叙事旁白氛围|角色内心独白情绪)[：:][^。；\n]*""")
private val CLOUD_DARK_LIGHTING_REGEX = Regex("""暗室|未开灯|昏暗|夜景|深夜|凌晨|冷暖逆光|dark room|dimly lit|unlit""", RegexOption.IGNORE_CASE)
private val CLOUD_CONFLICT_WARM_STYLE_REGEX = Regex(""",?\s*(?:soft warm indoor lighting(?: with gentle bloom and rim light)?|vibrant yet harmonious colors)""", RegexOption.IGNORE_CASE)

/**
 * 面向所有云端自然语言生图模型（Sunburst 与 Agnes 共用）的提示词基础净化：
 * 1) 剥离内部状态等级标记（如 Lv.2）与旁白/独白原文，防止渲染出字幕文字；
 * 2) 消除“暗室/未开灯”分镜与默认“柔和暖光/高饱和日常色彩”画风模板的光影冲突。
 */
internal fun normalizeCloudWebtoonPrompt(prompt: String): String {
    var out = AGNES_LV_BADGE_REGEX.replace(prompt, "")
    out = CLOUD_NARRATION_ECHO_REGEX.replace(out, "")
    if (CLOUD_DARK_LIGHTING_REGEX.containsMatchIn(out)) {
        out = CLOUD_CONFLICT_WARM_STYLE_REGEX.replace(out, "")
    }
    return out
}

/**
 * 面向 Agnes Image 2.5 Flash 的韩漫提示词净化与去写实偏置：
 * 1) 剥离 Story Bible 背景长文与内联负面黑名单，防止权重稀释和反向触发；
 * 2) 修正“卫生间场景 + 被褥遮挡”道具冲突，改为水汽/雾气遮挡；
 * 3) 将容易劫持 Agnes 走写实剧照的摄影光学词转译为明确 2D 韩漫绘画词。
 */
internal fun adaptPromptForAgnesManhwa(prompt: String): String {
    var out = AGNES_STORY_BIBLE_REGEX.replace(normalizeCloudWebtoonPrompt(prompt), "")
    out = AGNES_INLINE_NEG_REGEX.replace(out, "")
    if (AGNES_BATHROOM_SCENE_REGEX.containsMatchIn(out)) {
        out = AGNES_BEDSHEET_CONFLICT_REGEX.replace(out, "氤氲水汽与雾气自然遮挡")
    }
    val replacements = listOf(
        Regex("""\bsemi-realistic\b""", RegexOption.IGNORE_CASE) to "stylized 2D manhwa",
        Regex("""半写实""") to "2D韩漫厚涂",
        Regex("""\bshallow depth of field\b""", RegexOption.IGNORE_CASE) to "softly blurred painted background",
        Regex("""\bluminous dewy skin\b""", RegexOption.IGNORE_CASE) to "soft airbrushed cel-shaded skin",
        Regex("""\bsubtle specular highlights\b""", RegexOption.IGNORE_CASE) to "delicate painted highlights",
        Regex("""\bno photorealism\b""", RegexOption.IGNORE_CASE) to "strictly 2D digital webtoon illustration"
    )
    for ((pattern, replacement) in replacements) {
        out = pattern.replace(out, replacement)
    }
    return out
}

private val NL_SAFE_ARTIFACT_NEGATIVES = Regex(
    """^(?:no\s+)?(?:text|watermark|watermarks|logo|logos|signature|signatures|caption|captions|speech\s*bubbles?|gibberish|garbled\s*text|subtitles?|文字|水印|字幕|气泡|签名|标语)$""",
    RegexOption.IGNORE_CASE
)

private val NL_POLLUTING_NEGATIVE_REGEX = Regex(
    """穿回|衣服|衣物|西装|衬衫|外套|大衣|礼服|内衣|内搭|长裤|裙子|裸|露|胸|乳|臀|胯|腿|肤|敏感|畸变|多余|手指|多指|串脸|换脸|肢体|suit|shirt|jacket|blazer|overcoat|coat|clothes|clothed|clothing|dress|undress|bra|underwear|panties|nude|naked|nsfw|nipple|breast|genital|extra\s+limb|extra\s+finger|deform|malformed|face\s+swap""",
    RegexOption.IGNORE_CASE
)

/**
 * 为云端自然语言模型净化负向提示词：
 * - 非自然语言/未命中模型（如 Seedream / Flux-edit）保持原样，避免影响既有行为。
 * - gpt-image / agnes-image 等模型剔除衣物/身体/防穿回/长串畸变词，防止正向末尾 ". Avoid: ..." 引发注意力污染或云端风控，
 *   仅保留最多 4 个简短纯净的无文字/无水印画质护栏词。
 */
fun sanitizeNegativeForNaturalLanguageCloud(
    modelName: String,
    negativePrompt: String,
    modelFamily: ImageModelFamily = ImageModelFamily.AUTO
): String {
    val trimmed = negativePrompt.trim()
    if (trimmed.isEmpty()) return ""
    if (!isNaturalLanguageCloudModel(modelName, modelFamily)) return trimmed
    val kept = linkedSetOf<String>()
    trimmed.split(Regex("[,，;；\n]+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach { token ->
            if (kept.size >= 4) return@forEach
            if (NL_POLLUTING_NEGATIVE_REGEX.containsMatchIn(token)) return@forEach
            if (NL_SAFE_ARTIFACT_NEGATIVES.matches(token)) kept += token
        }
    return kept.joinToString(", ")
}

/** 按商业云端模型差异化分配自然语言提示词预算（sunburst 容量更充裕，flash 更精炼）。 */
fun resolveCloudPromptBudget(
    modelName: String,
    modelFamily: ImageModelFamily = ImageModelFamily.AUTO
): Int = when (modelFamily) {
    ImageModelFamily.GPT_IMAGE_26_SUNBURST -> 1600
    ImageModelFamily.AGNES_IMAGE_25_FLASH -> 1050
    ImageModelFamily.AUTO -> {
        val m = modelName.trim().lowercase()
        when {
            m.contains("sunburst") || m.contains("gpt-image") -> 1600
            m.contains("agnes-image") || m.contains("flash") -> 1050
            else -> 1200
        }
    }
}

private val NL_HARD_LOCK_REF_REGEX = Regex(
    """第\s*\d+\s*张图用于|image\s*\[?\d+\]?|left\s+subject|right\s+subject|upper\s+subject|lower\s+subject""",
    RegexOption.IGNORE_CASE
)

/**
 * 为云端自然语言模型精简超长提示词：
 * 优先保留核心主体、参考图槽位映射、褪衣/着装锁、光影/眼神/微表情与无文字约束，仅按需压缩背景/Story Bible/重复说明段；
 * 支持中英文句号、换行以及超长纯逗号分句切分，避免 ComicArtStyle / 导演长串被整体截断丢失关键指令。
 */
fun compactPromptForNaturalLanguageCloud(
    prompt: String,
    modelName: String,
    maxChars: Int = resolveCloudPromptBudget(modelName),
    safetyTier: WebtoonCloudSafetyTier? = null,
    modelFamily: ImageModelFamily = ImageModelFamily.AUTO
): String {
    if (!isNaturalLanguageCloudModel(modelName, modelFamily)) return prompt
    val isAgnes = isAgnesImageModel(modelName, modelFamily)
    // 无审核兜底模型 Agnes 直出原始顶通张力描述，不经 cloudSafetyTier 软化遮挡
    val safeBase = if (isAgnes) prompt else (safetyTier?.sanitizeCloudVisualPrompt(prompt) ?: prompt)
    val modelAdapted = if (isAgnes) adaptPromptForAgnesManhwa(safeBase) else normalizeCloudWebtoonPrompt(safeBase)
    val budget = maxChars.coerceAtLeast(1)
    val normalized = modelAdapted.replace(Regex("""[ \t]{2,}"""), " ").trim()
    if (normalized.length <= budget) {
        val compact = normalized.replace(Regex("""\s*\n+\s*"""), " ").trim()
        if (!isAgnes) return compact
        val parts = compact
            .split(Regex("""(?<=[。；;])\s*"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val styleIdx = parts.indexOfFirst { it.startsWith("视觉画风") || it.startsWith("【风格】") }
        return if (styleIdx > 0) {
            (listOf(parts[styleIdx]) + parts.filterIndexed { i, _ -> i != styleIdx }).joinToString(" ").trim()
        } else {
            compact
        }
    }
    val coarseSegments = normalized
        .split(Regex("""(?<=[。；;])\s*|\n+|\s*\.\s+(?=[A-Za-z\u4e00-\u9fa5【])"""))
        .map { it.trim().trimEnd('。', '；', ';') }
        .filter { it.isNotEmpty() }
    val segments = buildList {
        for (seg in coarseSegments) {
            if (seg.length > 220 || (coarseSegments.size == 1 && seg.length > budget)) {
                val sub = seg.split(Regex("""\s*[,，]\s*"""))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (sub.size > 1) addAll(sub) else add(seg)
            } else {
                add(seg)
            }
        }
    }.distinct()
    val filteredSegments = if (isAgnes) {
        segments.filterNot { seg ->
            seg.startsWith("全书美术与时代设定锚点") ||
                seg.startsWith("【全书美术与时代设定锚点") ||
                seg.startsWith("【Story Bible】")
        }.ifEmpty { segments }
    } else {
        segments
    }
    val styleSegment = if (isAgnes) {
        filteredSegments.firstOrNull { seg ->
            seg.startsWith("视觉画风") || seg.startsWith("【风格】")
        }
    } else {
        null
    }
    val orderedSegments = if (styleSegment != null && filteredSegments.first() != styleSegment) {
        listOf(styleSegment) + filteredSegments.filterNot { it == styleSegment }
    } else {
        filteredSegments
    }
    val subjectLead = orderedSegments.first()
    val tailSegments = orderedSegments.drop(1)
    fun isHardLock(seg: String): Boolean {
        val l = seg.lowercase()
        return l.contains("wardrobe state") || l.contains("严禁画回") ||
            l.contains("防穿回") || l.contains("着装状态") ||
            l.contains("no text") || l.contains("无文字") ||
            l.contains("no watermark") || l.contains("无水印") ||
            l.contains("spatial identity lock") || l.contains("身份锁定") ||
            l.contains("多角色同框") || l.contains("站位锚点") ||
            NL_HARD_LOCK_REF_REGEX.containsMatchIn(seg)
    }
    fun isCritical(seg: String): Boolean {
        val l = seg.lowercase()
        return isHardLock(seg) || l.contains("camera") ||
            l.contains("角色外貌") || l.contains("视觉画风") ||
            l.contains("rim light") || l.contains("backlight") ||
            l.contains("bokeh") || l.contains("逆光") ||
            l.contains("浅景深") || l.contains("gaze") ||
            l.contains("眼神") || l.contains("blush") ||
            l.contains("微表情") || l.contains("eye contact") ||
            l.contains("eyeline") || l.contains("视线") ||
            l.contains("action beat") || l.contains("180°轴线") ||
            l.contains("safe zone") || l.contains("情绪氛围") ||
            l.contains("spatial identity lock") || l.contains("two-shot") ||
            l.contains("character appearance lock") || l.contains("光影") ||
            l.contains("lighting") || l.contains("height contrast") ||
            l.contains("biting lower lip") || l.contains("trembling") || l.contains("faceless")
    }
    val hardLocks = tailSegments.filter(::isHardLock)
        .sortedByDescending { seg ->
            val l = seg.lowercase()
            when {
                l.contains("no text") || l.contains("无文字") -> 3
                l.contains("wardrobe state") || l.contains("严禁画回") ||
                    l.contains("防穿回") || l.contains("着装状态") -> 2
                l.contains("spatial identity lock") || l.contains("身份锁定") ||
                    l.contains("多角色同框") || l.contains("站位锚点") ||
                    NL_HARD_LOCK_REF_REGEX.containsMatchIn(seg) -> 1
                else -> 0
            }
        }
        .map { it.take(260) }
    val softCritical = tailSegments.filter { isCritical(it) && !isHardLock(it) }.map { it.take(160) }
    val rest = tailSegments.filterNot(::isCritical)
    val reservedForLocks = minOf(hardLocks.sumOf { it.length + 2 }, (budget * 0.62f).toInt())
    val minLead = minOf(80, (budget * 0.45f).toInt().coerceAtLeast(1))
    val maxLead = (budget * 0.45f).toInt().coerceAtLeast(minLead)
    val leadMax = (budget - reservedForLocks).coerceIn(minLead, maxLead)
    val selected = linkedSetOf<String>()
    var length = 0
    val clippedLead = subjectLead.take(leadMax)
    selected += clippedLead
    length += clippedLead.length
    for (seg in hardLocks) {
        val l = seg.lowercase()
        val mustKeep = l.contains("wardrobe state") || l.contains("no text") || l.contains("无文字") ||
            l.contains("严禁画回") || l.contains("防穿回") || l.contains("着装状态") ||
            l.contains("spatial identity lock") || l.contains("身份锁定") ||
            l.contains("多角色同框") || l.contains("站位锚点")
        if (length + seg.length + 2 <= budget) {
            selected += seg
            length += seg.length + 2
        } else if (mustKeep) {
            val remaining = budget - length - 2
            if (remaining >= 24) {
                selected += seg.take(remaining)
                length += remaining + 2
            } else if (remaining > 0 && (
                    l.contains("no text") || l.contains("无文字") ||
                        l.contains("wardrobe state") || l.contains("严禁画回") ||
                        l.contains("防穿回") || l.contains("着装状态")
                    )
            ) {
                val clipped = seg.take(minOf(48, remaining))
                if (clipped.isNotEmpty()) {
                    selected += clipped
                    length += clipped.length + 2
                }
            }
        }
    }
    for (seg in softCritical) {
        if (length + seg.length + 2 <= budget) {
            selected += seg
            length += seg.length + 2
        }
    }
    for (seg in rest) {
        val clipped = when {
            seg.startsWith("全书美术与时代设定锚点") || seg.startsWith("【Story Bible】") -> seg.take(160)
            seg.startsWith("连续性约束") || seg.startsWith("【跨镜连续性") -> seg.take(180)
            else -> seg.take(220)
        }
        if (length + clipped.length + 2 > budget) continue
        selected += clipped
        length += clipped.length + 2
    }
    return selected.joinToString(". ").ifBlank { normalized.take(budget) }
}

private val REF_INDEX_TOKEN_REGEX = Regex(
    """(第\s*)(\d+)(\s*张图)|((?<![A-Za-z0-9_-])image\s*\[)(\d+)(\])""",
    RegexOption.IGNORE_CASE
)

/**
 * 当参考图去重、剔除空项或前置原图导致槽位下标偏移时，单遍重映射提示词中的 `第N张图` 与 `image[N]` 编号。
 * 已被移除且不在 [effectivePaths] 中的槽位保持原文不动，避免误指向其他图片。
 */
fun remapReferenceIndicesInPrompt(
    prompt: String,
    originalPaths: List<String>,
    effectivePaths: List<String>
): String {
    if (prompt.isBlank() || originalPaths.isEmpty() || effectivePaths.isEmpty()) return prompt
    val cleanEffective = effectivePaths.map { it.trim() }.filter { it.isNotEmpty() }
    if (cleanEffective.isEmpty()) return prompt
    val effectiveIndexByPath = linkedMapOf<String, Int>()
    cleanEffective.forEachIndexed { idx, path ->
        effectiveIndexByPath.putIfAbsent(path, idx + 1)
    }
    val indexMap = mutableMapOf<Int, Int>()
    originalPaths.forEachIndexed { idx, raw ->
        val path = raw.trim()
        if (path.isNotEmpty()) {
            val newSlot = effectiveIndexByPath[path]
            if (newSlot != null) indexMap[idx + 1] = newSlot
        }
    }
    if (indexMap.isEmpty() || indexMap.all { (oldIdx, newIdx) -> oldIdx == newIdx }) return prompt
    return REF_INDEX_TOKEN_REGEX.replace(prompt) { match ->
        if (match.groups[1] != null) {
            val oldIdx = match.groupValues[2].toIntOrNull() ?: return@replace match.value
            val newIdx = indexMap[oldIdx] ?: return@replace match.value
            if (newIdx == oldIdx) match.value else "${match.groupValues[1]}$newIdx${match.groupValues[3]}"
        } else {
            val oldIdx = match.groupValues[5].toIntOrNull() ?: return@replace match.value
            val newIdx = indexMap[oldIdx] ?: return@replace match.value
            if (newIdx == oldIdx) match.value else "${match.groupValues[4]}$newIdx${match.groupValues[6]}"
        }
    }
}

internal val HEAD_ONLY_WARDROBE_STATES = setOf("INNERWEAR_HALF_OFF", "FULLY_UNDRESSED_DRAPED")
