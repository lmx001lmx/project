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

data class GeneratedKeyframeResult(
    val localFile: File,
    val remoteUrl: String = "",
    val usedRemote: Boolean = false,
    val editMode: String = "",
    val maskApplied: Boolean = false,
    val outsideMaskPreserved: Boolean = false,
    val compositeApplied: Boolean = false,
    val fullFrameRefinement: Boolean = false,
    val editNotice: String = ""
)

typealias ImageGenerationResult = GeneratedKeyframeResult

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
internal fun resolveAgnesRatioParam(aspectRatio: String?, effectiveSize: String): String {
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
internal fun resolveAgnesSizeTier(size: String): String {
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

/**
 * 面向 Agnes Image 2.5 Flash 的韩漫提示词净化与去写实偏置：
 * 1) 剥离 Story Bible 背景长文与内联负面黑名单，防止权重稀释和反向触发；
 * 2) 修正“卫生间场景 + 被褥遮挡”道具冲突，改为水汽/雾气遮挡；
 * 3) 将容易劫持 Agnes 走写实剧照的摄影光学词转译为明确 2D 韩漫绘画词。
 */
internal fun adaptPromptForAgnesManhwa(prompt: String): String {
    var out = AGNES_STORY_BIBLE_REGEX.replace(prompt, "")
    out = AGNES_INLINE_NEG_REGEX.replace(out, "")
    out = AGNES_LV_BADGE_REGEX.replace(out, "")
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
internal fun sanitizeNegativeForNaturalLanguageCloud(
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
internal fun resolveCloudPromptBudget(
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
internal fun compactPromptForNaturalLanguageCloud(
    prompt: String,
    modelName: String,
    maxChars: Int = resolveCloudPromptBudget(modelName),
    safetyTier: WebtoonCloudSafetyTier? = null,
    modelFamily: ImageModelFamily = ImageModelFamily.AUTO
): String {
    if (!isNaturalLanguageCloudModel(modelName, modelFamily)) return prompt
    val isAgnes = isAgnesImageModel(modelName, modelFamily)
    val safeBase = safetyTier?.sanitizeCloudVisualPrompt(prompt) ?: prompt
    val modelAdapted = if (isAgnes) adaptPromptForAgnesManhwa(safeBase) else safeBase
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
internal fun remapReferenceIndicesInPrompt(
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

private val HEAD_ONLY_WARDROBE_STATES = setOf("INNERWEAR_HALF_OFF", "FULLY_UNDRESSED_DRAPED")

fun comicImageSize(ratio: String): String? = when (ratio.trim()) {
    "4:3" -> "1024x768"
    "3:4" -> "768x1024"
    "4:5" -> "896x1120"
    "2:3" -> "1024x1536"
    "1:1" -> "1024x1024"
    "16:9" -> "1280x720"
    "21:9" -> "1344x576"
    "9:16" -> "720x1280"
    "1:2" -> "640x1280"
    "9:21" -> "624x1456"
    else -> null
}

private fun imageUploadMime(imageFile: File): String =
    when (com.huangguo.drama.comic.ComicExporter.imageExtension(imageFile) ?: imageFile.extension.lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "image/png"
    }

/**
 * 一次逻辑生图操作内可用的额外付费提交次数。
 * 模型层统一控制重试；绝不靠删除用户参考图后再提交来尝试兼容。
 */
internal class PaidRetryBudget(private var remaining: Int) {
    fun tryConsume(): Boolean {
        if (remaining <= 0) return false
        remaining -= 1
        return true
    }
}

internal fun isRetryableProviderStatus(code: Int): Boolean = code == 429 || code == 503

private val missingEditEndpoint = Regex(
    "unknown (endpoint|route)|(?:endpoint|route) (?:not found|unsupported)|cannot post .*/images/edits|404 page not found|接口不存在",
    RegexOption.IGNORE_CASE
)
internal fun isImageModerationRefusal(message: String): Boolean =
    isModerationRefusalMessage(message)

/** 轮询是免费的 GET：只有限流与网关/服务端错误值得再试，其余状态码必须立刻暴露。 */
private fun isTransientPollStatus(code: Int): Boolean = code == 429 || code in 500..599

/** 图床上传只对限流与网关层瞬时错误重试；4xx 语义错误与 500 属于确定性失败。 */
internal fun isRetryableUploadStatus(code: Int): Boolean =
    code == 429 || code == 502 || code == 503 || code == 504

internal fun IOException.isPreConnectImageFailure(): Boolean =
    this is java.net.ConnectException || this is java.net.UnknownHostException ||
        this is java.net.NoRouteToHostException

internal fun providerRetryBackoffMs(
    retryAfterMs: Long?,
    attempt: Int,
    baseBackoffMs: Long = 1500L,
    jitterMs: Long = Random.nextLong(150L, 650L)
): Long {
    val safeJitter = jitterMs.coerceAtLeast(0L)
    val base = retryAfterMs?.coerceIn(HttpAdapterSupport.MIN_RETRY_AFTER_MS, HttpAdapterSupport.MAX_RETRY_AFTER_MS)
        ?: (baseBackoffMs * (1L shl attempt.coerceIn(0, 4)))
    return (base + safeJitter).coerceIn(HttpAdapterSupport.MIN_RETRY_AFTER_MS, HttpAdapterSupport.MAX_RETRY_AFTER_MS)
}

/**
 * 生图提交仅在明确拒绝（429/503）或建连前失败时按配置预算退避重试，
 * 避免对结果待核实的付费请求重复提交造成双倍扣费。
 */
internal suspend fun postImageSubmissionWithRetry(
    config: ImageModelConfig,
    support: HttpAdapterSupport,
    circuitBreaker: ProviderCircuitBreaker?,
    retryBudget: PaidRetryBudget,
    baseBackoffMs: Long = 1500L,
    limiter: ProviderRpmLimiter = ProviderRpmLimiter.shared,
    block: suspend () -> HttpCallResult
): HttpCallResult {
    val submission = coroutineContext[ModelSubmission]
    var attempt = 0
    while (true) {
        coroutineContext.ensureActive()
        limiter.acquire(config.rpmBucketKey.ifBlank { config.providerType.id }, config.rpmLimit)
        val resp = try {
            circuitBreaker.withProviderRequest(config.providerType.id, support, block)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            if (ioe.isPreConnectImageFailure() && retryBudget.tryConsume()) {
                submission?.connectionFailedBeforeSend()
                submission?.prepareRetry()
                delay(providerRetryBackoffMs(null, attempt, baseBackoffMs))
                attempt++
                continue
            }
            throw ioe
        }
        if (isRetryableProviderStatus(resp.code) && !isImageModerationRefusal(resp.body) &&
            submission?.unresolved != true && retryBudget.tryConsume()) {
            submission?.prepareRetry()
            delay(providerRetryBackoffMs(resp.retryAfterMs, attempt, baseBackoffMs))
            attempt++
            continue
        }
        return resp
    }
}

private const val UPLOAD_BASE_BACKOFF_MS = 800L

private fun uploadBackoffMs(
    retryAfterMs: Long?,
    attempt: Int,
    jitterMs: Long = Random.nextLong(100L, 450L)
): Long {
    val safeJitter = jitterMs.coerceAtLeast(0L)
    val base = retryAfterMs?.coerceIn(HttpAdapterSupport.MIN_RETRY_AFTER_MS, HttpAdapterSupport.MAX_RETRY_AFTER_MS)
        ?: (UPLOAD_BASE_BACKOFF_MS * (1L shl attempt.coerceIn(0, 4)))
    return (base + safeJitter).coerceIn(HttpAdapterSupport.MIN_RETRY_AFTER_MS, HttpAdapterSupport.MAX_RETRY_AFTER_MS)
}

class ImageGenerationService(
    private val support: HttpAdapterSupport,
    private val keyframesDir: File,
    private val circuitBreaker: ProviderCircuitBreaker? = null
) {
    private val comfyClient = ComfyUiImageClient(support, circuitBreaker)

    private fun assetReferences(
        subject: ComicImageBinding,
        styleImages: List<String>,
        config: ImageModelConfig
    ): List<ComicImageBinding> {
        if (!config.isReadyForRemote()) return emptyList()
        val candidates = buildList {
            if (subject.path.isNotBlank()) add(subject.copy(path = subject.path.trim()))
            styleImages.map(String::trim).filter(String::isNotEmpty).distinct().forEachIndexed { idx, path ->
                add(ComicImageBinding.style(path, isPrimary = idx == 0))
            }
        }
        val allowed = candidates.map { it.path }.distinct().take(config.effectiveReferenceLimit()).toSet()
        return candidates.filter { it.path in allowed }.onEach {
            val path = it.path
            require(isValidHttpUrl(path) || (config.usesLocalAssetUpload() &&
                File(path.removePrefix("file://")).let { file -> file.isFile && file.length() > 0 })) {
                "素材参考图不存在或尚未上传，请重新绑定或开启直传"
            }
        }
    }

    private fun assetPrompt(prompt: String, refs: List<ComicImageBinding>): String =
        (listOf(prompt) + refs.numberedInstructions(refs.map { it.path })).joinToString("。")

    suspend fun generateCharacterPortrait(
        config: ImageModelConfig,
        character: CharacterAsset,
        project: DramaProject,
        outputFileName: String,
        seed: Long? = null,
        customNegativePrompt: String = "",
        styleImageUrls: List<String> = emptyList()
    ): ImageGenerationResult {
        val prompt = buildCharacterPortraitPrompt(character, project, customNegativePrompt)
        val refs = assetReferences(
            subject = ComicImageBinding.character(character.referenceImageUrl, character.name),
            styleImages = styleImageUrls,
            config = config
        )
        val displayName = character.name.trim().ifBlank { character.roleTag.ifBlank { "未命名角色" } }
        val request: suspend () -> ImageGenerationResult = {
            generateKeyframe(
                config = config,
                prompt = assetPrompt(prompt, refs),
                shotLabel = "角色定妆 · $displayName",
                outputName = outputFileName,
                accentColor = character.accentColor,
                secondaryColor = project.coverColorEnd,
                referenceImageUrls = refs.map { it.path }.distinct(),
                strictReferences = refs.isNotEmpty(),
                aspectRatio = project.aspectRatio,
                seed = seed,
                negativePrompt = customNegativePrompt
            )
        }
        return if (config.providerType == ImageProviderType.COMFYUI) {
            withContext(
                ComfyUiPanelContext(
                    characterNames = listOfNotNull(character.name.trim().takeIf(String::isNotEmpty)),
                    bindings = refs,
                    filenamePrefix = "huangguo_char"
                )
            ) { request() }
        } else {
            request()
        }
    }

    suspend fun generateCharacterTurnaroundSheet(
        config: ImageModelConfig,
        character: CharacterAsset,
        projectStyle: String,
        outputFile: File,
        storyBibleNotes: String = "",
        customNegativePrompt: String = "",
        seed: Long? = null,
        styleImageUrls: List<String> = emptyList()
    ): Result<File> = try {
        val cloudCtx = coroutineContext[CloudImagePanelContext]
        val effectiveFamily = cloudCtx?.modelFamily?.takeIf { it != ImageModelFamily.AUTO }
            ?: config.modelFamily
        val isNlOpenAi = config.providerType == ImageProviderType.OPENAI_COMPAT &&
            isNaturalLanguageCloudModel(config.modelName, effectiveFamily)
        val effectiveTurnaroundNeg = if (isNlOpenAi) {
            sanitizeNegativeForNaturalLanguageCloud(config.modelName, customNegativePrompt, effectiveFamily)
        } else {
            customNegativePrompt
        }
        val description = buildCharacterTurnaroundPrompt(
            character = character,
            projectStyle = projectStyle,
            storyBibleNotes = storyBibleNotes,
            customNegativePrompt = effectiveTurnaroundNeg,
            cloudSafetyTier = if (isNlOpenAi) cloudCtx?.cloudSafetyTier else null,
            sanitizeForNlCloud = isNlOpenAi
        )
        val useRemote = config.providerType != ImageProviderType.LOCAL_KEYFRAME && config.isReadyForRemote()

        if (!useRemote) {
            renderLocalTurnaroundSheet(
                outputFile = outputFile,
                character = character,
                projectStyle = projectStyle,
                storyBibleNotes = storyBibleNotes
            )
            Result.success(outputFile)
        } else {
            val refs = assetReferences(
                subject = ComicImageBinding.character(character.referenceImageUrl, character.name),
                styleImages = styleImageUrls,
                config = config
            )
            val prompt = assetPrompt(description, refs)
            val refUrls = refs.map { it.path }.distinct()
            val resolvedSize = resolveEffectiveSize(config, ComicAspectRatio.LANDSCAPE_16_9.ratio)
            val effectiveSize = if (isSquareOrPortraitSize(resolvedSize)) {
                sizedForAspect(config, resolvedSize, ComicAspectRatio.LANDSCAPE_16_9.imageSize)
            } else {
                resolvedSize
            }
            val effectiveConfig = if (effectiveSize == config.size) config else config.copy(size = effectiveSize)
            withRedactedErrors(effectiveConfig.apiKey) {
                when (effectiveConfig.providerType) {
                    ImageProviderType.OPENAI_COMPAT -> {
                        val turnaroundCloudCtx = coroutineContext[CloudImagePanelContext]
                        val turnaroundPrompt = if (isNaturalLanguageCloudModel(effectiveConfig.modelName, effectiveFamily)) {
                            if (turnaroundCloudCtx?.compactPromptForNl == true || effectiveFamily != ImageModelFamily.AUTO) {
                                compactPromptForNaturalLanguageCloud(
                                    prompt = prompt,
                                    modelName = effectiveConfig.modelName,
                                    safetyTier = turnaroundCloudCtx?.cloudSafetyTier,
                                    modelFamily = effectiveFamily
                                )
                            } else {
                                turnaroundCloudCtx?.cloudSafetyTier?.sanitizeCloudVisualPrompt(prompt) ?: prompt
                            }
                        } else {
                            prompt
                        }
                        generateViaOpenAiCompat(
                            config = effectiveConfig.copy(modelFamily = effectiveFamily),
                            prompt = turnaroundPrompt,
                            outputFile = outputFile,
                            referenceImageUrls = refUrls,
                            seed = seed,
                            aspectRatio = com.huangguo.drama.domain.model.ComicAspectRatio.LANDSCAPE_16_9.ratio
                        )
                    }
                    ImageProviderType.DASHSCOPE_WANX_IMG -> generateViaDashScopeWanx(
                        config = effectiveConfig,
                        prompt = prompt,
                        outputFile = outputFile,
                        referenceImageUrls = refUrls,
                        strictReferences = refs.isNotEmpty(),
                        seed = seed,
                        negativePrompt = customNegativePrompt
                    )
                    ImageProviderType.COMFYUI -> withContext(
                        ComfyUiPanelContext(
                            characterNames = listOfNotNull(character.name.trim().takeIf(String::isNotEmpty)),
                            bindings = refs,
                            filenamePrefix = "huangguo_turnaround"
                        )
                    ) {
                        generateViaComfyUi(
                            config = effectiveConfig,
                            prompt = prompt,
                            negativePrompt = customNegativePrompt,
                            outputFile = outputFile,
                            referenceImageUrls = refUrls,
                            bindings = refs,
                            seed = seed
                        )
                    }
                    ImageProviderType.LOCAL_KEYFRAME -> renderLocalTurnaroundSheet(
                        outputFile = outputFile,
                        character = character,
                        projectStyle = projectStyle,
                        storyBibleNotes = storyBibleNotes
                    )
                }
            }
            Result.success(outputFile)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    internal fun buildCharacterTurnaroundPrompt(
        character: CharacterAsset,
        projectStyle: String,
        storyBibleNotes: String = "",
        customNegativePrompt: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null,
        sanitizeForNlCloud: Boolean = false
    ): String {
        val namePart = character.name.trim().ifBlank { "核心角色" }
        val rolePart = character.roleTag.trim().ifBlank { "主演" }
        val appearancePart = character.appearancePrompt.trim()
            .ifBlank { "五官清晰、轮廓鲜明且可重复绘制的漫画角色" }
        val wardrobePart = character.wardrobePrompt.trim()
            .ifBlank { "角色标志性定妆服饰" }
        val outfitStatePart = character.outfitState.trim()
        val stylePart = projectStyle.trim()
            .ifBlank { "漫画角色设定，稳定的线条、明暗层次和材质表现" }
        val storyBibleSummary = storyBibleNotes
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_TURNAROUND_STORY_BIBLE_CHARS)
        val negativePart = customNegativePrompt.trim()

        val rawPrompt = buildString {
            append("Comic character turnaround sheet (16:9, four aligned full-body views: ")
            append("front view, three-quarter view, side profile view, back view), ")
            append("漫画角色四视图设定表（正面、四分之三侧、正侧面、背面），同一角色自然站姿，头顶与脚底分别对齐，完整展示服装和配饰，")
            append("角色：").append(namePart).append("（").append(rolePart).append("），")
            append("严格锁定角色脸型、五官骨相、发型轮廓与外貌特征：").append(appearancePart).append("，")
            append("严格锁定服装材质与造型细节：").append(wardrobePart).append("，")
            if (outfitStatePart.isNotEmpty()) {
                append("当前着装与连续性状态锁定：").append(outfitStatePart).append("，")
            }
            append("素色背景，统一线宽、五官比例、衣褶与明暗分区，")
            append("各视角保持发饰、衣襟、惯用手和物件左右关系，不镜像替代转身，")
            append("strict facial identity and wardrobe consistency across all 4 angles, ")
            append("项目画风：").append(stylePart)
            if (storyBibleSummary.isNotEmpty()) {
                append("，全书美术与时代设定摘要（Story Bible）：").append(storyBibleSummary)
            }
            if (sanitizeForNlCloud) {
                append("，无水印、无文字、无字幕、无Logo")
            } else {
                append("，无水印、无文字、无字幕、无Logo、无多余肢体畸变")
            }
            if (negativePart.isNotEmpty()) {
                append("，避免元素：").append(negativePart)
            }
            append("。")
        }
        return cloudSafetyTier?.sanitizeCloudVisualPrompt(rawPrompt) ?: rawPrompt
    }

    suspend fun generateSceneConceptArt(
        config: ImageModelConfig,
        scene: SceneAsset,
        project: DramaProject,
        outputFileName: String,
        seed: Long? = null,
        customNegativePrompt: String = "",
        styleImageUrls: List<String> = emptyList()
    ): ImageGenerationResult {
        val prompt = buildSceneConceptArtPrompt(scene, project, customNegativePrompt)
        val refs = assetReferences(
            subject = ComicImageBinding.scene(scene.referenceImageUrl, scene.name),
            styleImages = styleImageUrls,
            config = config
        )
        val displayName = scene.name.trim().ifBlank { "未命名场景" }
        val request: suspend () -> ImageGenerationResult = {
            generateKeyframe(
                config = config,
                prompt = assetPrompt(prompt, refs),
                shotLabel = "场景概念 · $displayName",
                outputName = outputFileName,
                accentColor = project.coverColorStart,
                secondaryColor = project.coverColorEnd,
                referenceImageUrls = refs.map { it.path }.distinct(),
                strictReferences = refs.isNotEmpty(),
                aspectRatio = project.aspectRatio,
                seed = seed,
                negativePrompt = customNegativePrompt
            )
        }
        return if (config.providerType == ImageProviderType.COMFYUI && refs.isNotEmpty()) {
            withContext(
                ComfyUiPanelContext(
                    bindings = refs,
                    filenamePrefix = "huangguo_scene"
                )
            ) { request() }
        } else {
            request()
        }
    }

    fun buildCharacterPortraitPrompt(
        character: CharacterAsset,
        project: DramaProject,
        customNegativePrompt: String = ""
    ): String {
        val isSquare = project.aspectRatio.trim() == "1:1"
        val aspect = ComicAspectRatio.fromRatio(project.aspectRatio)
        val ratio = if (isSquare) "1:1" else aspect.ratio
        val framingLabel = when {
            isSquare -> "方画幅${ratio}漫画构图"
            aspect.isLandscape -> "${ratio}横向漫画构图"
            else -> "竖屏${ratio}漫画构图"
        }
        val namePart = character.name.trim().ifBlank { "核心角色" }
        val rolePart = character.roleTag.trim().ifBlank { "主演" }
        val appearancePart = character.appearancePrompt.trim()
            .ifBlank { "五官清晰、轮廓鲜明且可重复绘制的漫画角色" }
        val wardrobePart = character.wardrobePrompt.trim()
            .ifBlank { "角色标志性高定定妆服饰" }
        val stylePart = project.visualStyle.trim()
            .ifBlank { "清晰线稿，明暗有层次，$framingLabel" }
        val negativePart = customNegativePrompt.trim()

        return buildString {
            append("漫画角色三视图设定表（正面全身、侧面轮廓、面部特写），同一角色，固定发际线、眼形、身高比例和服装配饰，")
            append("角色：").append(namePart).append("（").append(rolePart).append("），")
            append("外貌特征锁定：").append(appearancePart).append("，")
            append("服装与造型锁定：").append(wardrobePart).append("，")
            if (character.outfitState.isNotBlank()) append("当前造型：${character.outfitState.trim()}，")
            append("项目画风：").append(stylePart).append("，题材：").append(project.genre.label).append("，")
            append("简洁背景，统一线稿和明暗，面部五官高度一致清晰，无任何水印、无文字、无字幕、无logo、无多余路人")
            if (negativePart.isNotEmpty()) {
                append("，避免元素：").append(negativePart)
            }
            append("。")
        }
    }

    internal fun buildSceneConceptArtPrompt(
        scene: SceneAsset,
        project: DramaProject,
        customNegativePrompt: String = ""
    ): String {
        val isSquare = project.aspectRatio.trim() == "1:1"
        val aspect = ComicAspectRatio.fromRatio(project.aspectRatio)
        val ratio = if (isSquare) "1:1" else aspect.ratio
        val orientationLabel = when {
            isSquare -> "方画幅"
            aspect.isLandscape -> "宽银幕"
            else -> "竖屏"
        }
        val namePart = scene.name.trim().ifBlank { "核心场景" }
        val envPart = scene.environmentPrompt.trim()
            .ifBlank { "前中后景清晰，建筑与陈设位置明确" }
        val lightingPart = scene.lightingStyle.trim()
            .takeUnless { it.isBlank() || it == "霓虹冷青与暖金强对比" }
            ?: "顺应项目画风和时段，固定光源方向和阴影关系"
        val stylePart = project.visualStyle.trim().ifBlank { "漫画背景，清晰线稿和统一明暗" }
        val negativePart = customNegativePrompt.trim()

        return buildString {
            append("${ratio} ${orientationLabel}空镜场景概念图（漫画环境设定），固定透视、空间尺度与关键道具位置，")
            append("场景名称：").append(namePart).append("，")
            append("环境与陈设描述：").append(envPart).append("，")
            append("光影与氛围：").append(lightingPart).append("，")
            append("项目画风：").append(stylePart).append("，题材：").append(project.genre.label).append("，")
            append("纯空镜环境参考，无人物占位、无人影、无任何水印、无文字、无字幕、无logo")
            if (negativePart.isNotEmpty()) {
                append("，避免元素：").append(negativePart)
            }
            append("。")
        }
    }

    internal fun filterRemoteReferenceUrls(referenceImageUrls: List<String>): List<String> =
        referenceImageUrls
            .asSequence()
            .map { it.trim() }
            .filter {
                it.startsWith("http://", ignoreCase = true) ||
                    it.startsWith("https://", ignoreCase = true)
            }
            .distinct()
            .toList()

    private fun isSquareOrPortraitSize(size: String): Boolean {
        val parts = size.trim().lowercase().split('x', '*')
        if (parts.size != 2) return false
        val w = parts[0].trim().toIntOrNull() ?: return false
        val h = parts[1].trim().toIntOrNull() ?: return false
        return w > 0 && h > 0 && w <= h
    }

    fun resolveEffectiveSize(
        config: ImageModelConfig,
        aspectRatio: String? = null
    ): String {
        val rawSize = config.size.trim()
        val ratioTrimmed = aspectRatio?.trim().orEmpty()
        val isDefaultOrBlank = rawSize.isBlank() ||
            rawSize.equals(DEFAULT_IMAGE_SIZE, ignoreCase = true) ||
            rawSize.equals(LEGACY_PORTRAIT_IMAGE_SIZE, ignoreCase = true) ||
            rawSize.equals("960x1280", ignoreCase = true) ||
            rawSize.equals("960*1280", ignoreCase = true) ||
            rawSize.equals("720*1280", ignoreCase = true) ||
            rawSize.equals("1280*720", ignoreCase = true)
        val panelPreset = comicImageSize(ratioTrimmed) ?: ComicAspectRatio.fromRatio(ratioTrimmed).imageSize
        if (config.providerType == ImageProviderType.OPENAI_COMPAT && !isDefaultOrBlank &&
            (comicStaging || (config.usesMagpie() && rawSize.endsWith("K", true) && ratioTrimmed.isNotBlank()))) {
            return sizedForAspect(config, rawSize, panelPreset)
        }
        val requestedSize = when {
            comicStaging -> panelPreset
            ratioTrimmed.isEmpty() -> rawSize.ifBlank { DEFAULT_IMAGE_SIZE }
            isDefaultOrBlank -> panelPreset
            else -> rawSize
        }
        return modelCompatibleImageSize(config, requestedSize)
    }

    // A comic candidate belongs to a task-specific staging directory, never the shared video cache.
    private var comicStaging = false
    internal fun forComicStaging(directory: File) = ImageGenerationService(support, directory, circuitBreaker).also { it.comicStaging = true }

    private fun keyframeOutputFile(outputName: String, config: ImageModelConfig? = null): File {
        keyframesDir.mkdirs()
        val safeName = outputName.trim()
            .replace(Regex("""[/\\:*?"<>|]+"""), "_")
            .replace("..", "_")
            .trim('_')
            .ifBlank { "keyframe_${System.currentTimeMillis()}" }
        // Callers passing an explicit image extension (including comic staging's `comic_<uuid>.png`
        // and turnaround `.tmp_*.png`) expect that exact path back. Only choose the extension from
        // `config.outputFormat` when `outputName` has no explicit image extension.
        val cleanExt = safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val fileName = when (cleanExt) {
            "png" -> safeName
            "jpg", "jpeg", "webp" -> safeName
            else -> {
                val ext = when (config?.outputFormat?.trim()?.lowercase(Locale.ROOT)) {
                    "jpg", "jpeg" -> "jpg"
                    "webp" -> "webp"
                    else -> "png"
                }
                "$safeName.$ext"
            }
        }
        return File(keyframesDir, fileName)
    }

    suspend fun generateKeyframe(
        config: ImageModelConfig,
        prompt: String,
        shotLabel: String,
        outputName: String,
        accentColor: Long = 0xFFFFB800,
        secondaryColor: Long = 0xFFEA580C,
        referenceImageUrls: List<String> = emptyList(),
        aspectRatio: String? = null,
        seed: Long? = null,
        negativePrompt: String = "",
        strictReferences: Boolean = false,
        denoise: Double? = null,
        controlNetImagePath: String? = null
    ): GeneratedKeyframeResult {
        val outputFile = keyframeOutputFile(outputName, config)
        val remoteRefUrls = filterRemoteReferenceUrls(referenceImageUrls)
        val effectiveSize = resolveEffectiveSize(config, aspectRatio)
        val effectiveConfig = if (effectiveSize == config.size) config else config.copy(size = effectiveSize)
        val isLandscape = aspectRatio?.takeIf { it.isNotBlank() }
            ?.let { ratio -> comicImageSize(ratio)?.let { !isSquareOrPortraitSize(it) }
                ?: ComicAspectRatio.fromRatio(ratio).isLandscape }
            ?: true

        if (effectiveConfig.providerType == ImageProviderType.LOCAL_KEYFRAME || !effectiveConfig.isReadyForRemote()) {
            renderLocalKeyframe(
                outputFile = outputFile,
                prompt = prompt,
                shotLabel = shotLabel,
                accentColor = accentColor,
                secondaryColor = secondaryColor,
                isLandscape = isLandscape,
                isSquare = aspectRatio?.trim() == "1:1"
            )
            return GeneratedKeyframeResult(
                localFile = outputFile,
                remoteUrl = "",
                usedRemote = false
            )
        }

        val cappedRemoteRefs = remoteRefUrls.take(effectiveConfig.effectiveReferenceLimit())
        return withRedactedErrors(effectiveConfig.apiKey) {
            when (effectiveConfig.providerType) {
                ImageProviderType.OPENAI_COMPAT -> {
                    val cloudCtxSafe = coroutineContext[CloudImagePanelContext]
                    val effectiveFamily = cloudCtxSafe?.modelFamily?.takeIf { it != ImageModelFamily.AUTO }
                        ?: effectiveConfig.modelFamily
                    val safeNeg = sanitizeNegativeForNaturalLanguageCloud(effectiveConfig.modelName, negativePrompt, effectiveFamily)
                    val appendAvoid = !isAgnesImageModel(effectiveConfig.modelName, effectiveFamily) &&
                        (comicStaging || cloudCtxSafe?.compactPromptForNl == true) &&
                        safeNeg.isNotBlank()
                    val avoidReserve = if (appendAvoid) safeNeg.length + 9 else 0
                    val shouldCompact = cloudCtxSafe?.compactPromptForNl == true ||
                        effectiveFamily != ImageModelFamily.AUTO ||
                        (cloudCtxSafe?.compactPromptForNl != false && comicStaging)
                    val compacted = if (shouldCompact) {
                        compactPromptForNaturalLanguageCloud(
                            prompt = prompt,
                            modelName = effectiveConfig.modelName,
                            maxChars = (resolveCloudPromptBudget(effectiveConfig.modelName, effectiveFamily) - avoidReserve).coerceAtLeast(320),
                            safetyTier = cloudCtxSafe?.cloudSafetyTier,
                            modelFamily = effectiveFamily
                        )
                    } else if (cloudCtxSafe?.cloudSafetyTier != null) {
                        cloudCtxSafe.cloudSafetyTier.sanitizeCloudVisualPrompt(prompt)
                    } else {
                        prompt
                    }
                    val cloudPrompt = if (appendAvoid) {
                        "$compacted. Avoid: $safeNeg"
                    } else {
                        compacted
                    }
                    generateViaOpenAiCompat(
                        config = effectiveConfig.copy(modelFamily = effectiveFamily),
                        prompt = cloudPrompt,
                        outputFile = outputFile,
                        referenceImageUrls = referenceImageUrls,
                        seed = seed,
                        aspectRatio = aspectRatio
                    )
                }
                ImageProviderType.DASHSCOPE_WANX_IMG -> generateViaDashScopeWanx(
                    config = effectiveConfig,
                    prompt = prompt,
                    outputFile = outputFile,
                    referenceImageUrls = cappedRemoteRefs,
                    strictReferences = strictReferences,
                    seed = seed,
                    negativePrompt = negativePrompt
                )
                ImageProviderType.COMFYUI -> generateViaComfyUi(
                    config = effectiveConfig,
                    prompt = prompt,
                    negativePrompt = negativePrompt,
                    outputFile = outputFile,
                    referenceImageUrls = referenceImageUrls,
                    bindings = coroutineContext[ComfyUiPanelContext]?.bindings.orEmpty(),
                    seed = seed,
                    denoise = denoise,
                    controlNetImagePath = controlNetImagePath
                )
                ImageProviderType.LOCAL_KEYFRAME -> {
                    renderLocalKeyframe(
                        outputFile = outputFile,
                        prompt = prompt,
                        shotLabel = shotLabel,
                        accentColor = accentColor,
                        secondaryColor = secondaryColor,
                        isLandscape = isLandscape,
                isSquare = aspectRatio?.trim() == "1:1"
                    )
                    GeneratedKeyframeResult(localFile = outputFile, remoteUrl = "", usedRemote = false)
                }
            }
        }
    }

    /**
     * 局部区域重绘：按模型能力优先走蒙版原生编辑（OpenAI 兼容 `/images/edits` multipart），
     * 不支持时诚实回退到参考引导重绘，并尝试按蒙版对齐/合成保留选区外像素。
     */
    suspend fun editPanelRegion(
        config: ImageModelConfig,
        originalReferenceUrl: String,
        maskReferenceUrl: String?,
        editInstruction: String,
        outputName: String,
        aspectRatio: String? = null,
        seed: Long? = null,
        negativePrompt: String = "",
        originalImageFile: File? = null,
        maskImageFile: File? = null,
        referenceImageUrls: List<String> = emptyList(),
        referenceFallbackBlockedReason: String? = null,
        referenceInstructions: List<String> = emptyList(),
        denoise: Double? = null
    ): GeneratedKeyframeResult {
        val cleanInstruction = editInstruction.trim()
        require(cleanInstruction.isNotEmpty()) { "局部重绘指令不能为空" }
        val outputFile = keyframeOutputFile(outputName, config)
        val effectiveSize = resolveEffectiveSize(config, aspectRatio)
        val effectiveConfig = if (effectiveSize == config.size) config else config.copy(size = effectiveSize)
        if (effectiveConfig.providerType == ImageProviderType.OPENAI_COMPAT) {
            require(effectiveConfig.effectiveReferenceLimit() > 0) { "局部重绘至少需要原图，请提高参考图上限" }
        }
        val localOriginal = originalImageFile?.takeIf { it.isFile && it.length() > 0L }
        val localMask = maskImageFile?.takeIf { it.isFile && it.length() > 0L }
        val maskRatio = localMask?.let { ComicRegionMaskCompositor.maskSelectionRatio(it) }
        val fullFrame = maskRatio != null && maskRatio <= 0f
        val budget = PaidRetryBudget(effectiveConfig.effectiveMaxRetries())
        val maskNativeCapable = !effectiveConfig.usesReferenceMask() && (
            (
                (effectiveConfig.providerType == ImageProviderType.OPENAI_COMPAT ||
                    effectiveConfig.providerType == ImageProviderType.DASHSCOPE_WANX_IMG) &&
                    effectiveConfig.apiKey.isNotBlank()
                ) || (
                effectiveConfig.providerType == ImageProviderType.COMFYUI &&
                    effectiveConfig.isReadyForRemote()
                )
            ) &&
            localOriginal != null &&
            localMask != null &&
            maskRatio != null &&
            maskRatio > 0f
        val editCloudCtx = coroutineContext[CloudImagePanelContext]
        val editFamily = editCloudCtx?.modelFamily?.takeIf { it != ImageModelFamily.AUTO }
            ?: effectiveConfig.modelFamily
        val cleanNegative = sanitizeNegativeForNaturalLanguageCloud(effectiveConfig.modelName, negativePrompt, editFamily)
        val editPrefix = "Regional inpaint edit on the original frame: "
        val editKeepSuffix = ". Strictly keep unmasked areas consistent in linework, colors, lighting and character identity."
        val negativeSuffix = if (cleanNegative.isNotEmpty() && !isAgnesImageModel(effectiveConfig.modelName, editFamily)) " Avoid: $cleanNegative" else ""
        val compactedInstruction = if (isNaturalLanguageCloudModel(effectiveConfig.modelName, editFamily)) {
            val budgetChars = (resolveCloudPromptBudget(effectiveConfig.modelName, editFamily) -
                editPrefix.length - editKeepSuffix.length - negativeSuffix.length).coerceAtLeast(240)
            compactPromptForNaturalLanguageCloud(
                prompt = cleanInstruction,
                modelName = effectiveConfig.modelName,
                maxChars = budgetChars,
                safetyTier = editCloudCtx?.cloudSafetyTier,
                modelFamily = editFamily
            )
        } else cleanInstruction
        val combinedPrompt = buildString {
            append(editPrefix)
            append(compactedInstruction)
            append(editKeepSuffix)
            append(negativeSuffix)
        }
        var maskNativeFallbackReason = ""
        if (maskNativeCapable) {
            val native: GeneratedKeyframeResult? = withRedactedErrors(effectiveConfig.apiKey) {
                try {
                    when (effectiveConfig.providerType) {
                        ImageProviderType.DASHSCOPE_WANX_IMG -> generateViaDashScopeWanxEdit(
                            config = effectiveConfig,
                            prompt = combinedPrompt,
                            outputFile = outputFile,
                            originalImageFile = localOriginal!!,
                            maskImageFile = localMask!!,
                            seed = seed,
                            negativePrompt = negativePrompt
                        )
                        ImageProviderType.COMFYUI -> generateViaComfyUi(
                            config = effectiveConfig,
                            prompt = combinedPrompt,
                            negativePrompt = negativePrompt,
                            outputFile = outputFile,
                            referenceImageUrls = referenceImageUrls,
                            bindings = coroutineContext[ComfyUiPanelContext]?.bindings.orEmpty(),
                            seed = seed,
                            originalImageFile = localOriginal!!,
                            maskImageFile = localMask!!,
                            denoise = denoise ?: 0.78,
                            requireInpaint = true
                        )
                        else -> generateViaOpenAiCompatEdit(
                            config = effectiveConfig.copy(modelFamily = editFamily),
                            prompt = combinedPrompt,
                            outputFile = outputFile,
                            originalImageFile = localOriginal!!,
                            maskImageFile = localMask!!,
                            seed = seed,
                            budget = budget,
                            extraReferences = if (effectiveConfig.usesLocalAssetUpload()) referenceImageUrls.filterNot {
                                it == originalReferenceUrl || it == maskReferenceUrl || it == localOriginal.absolutePath || it == localMask.absolutePath
                            }.distinct() else emptyList(),
                            referenceInstructions = referenceInstructions,
                            aspectRatio = aspectRatio
                        )
                    }
                } catch (_: MaskEditUnsupportedException) {
                    null
                }
            }
            if (native != null) {
                return finishRegionEdit(
                    result = native,
                    mode = ComicRegionEditMode.MASK_NATIVE,
                    maskNativeSupported = true,
                    originalFile = localOriginal,
                    maskFile = localMask,
                    fullFrame = false,
                    fallbackReason = ""
                )
            }
            maskNativeFallbackReason = "蒙版原生编辑不可用，已回退参考重绘"
        } else {
            maskNativeFallbackReason = when {
                fullFrame -> "未检测到有效涂抹选区，按整图重绘处理"
                effectiveConfig.usesReferenceMask() -> "Magpie 使用参考蒙版引导重绘"
                effectiveConfig.providerType != ImageProviderType.OPENAI_COMPAT &&
                    effectiveConfig.providerType != ImageProviderType.DASHSCOPE_WANX_IMG &&
                    effectiveConfig.providerType != ImageProviderType.COMFYUI -> "当前模型仅支持参考图引导重绘"
                localOriginal == null || localMask == null -> "缺少本地原图或蒙版，使用参考图重绘"
                maskRatio == null -> "蒙版无法解码，使用参考图重绘"
                else -> "当前模型未启用蒙版原生编辑，使用参考图重绘"
            }
        }

        if (!referenceFallbackBlockedReason.isNullOrBlank()) {
            throw AdapterException(0, referenceFallbackBlockedReason)
        }
        val originalRef = originalReferenceUrl.trim()
            .ifBlank { if (effectiveConfig.usesLocalAssetUpload()) localOriginal?.absolutePath.orEmpty() else "" }
            .takeIf { it.isNotEmpty() }
            ?: throw AdapterException(0, "缺少原图参考地址，未执行参考重绘，请检查图床配置")

        val refs = buildList {
            add(originalRef)
            maskReferenceUrl?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            addAll(referenceImageUrls)
        }.distinct()
        val referencePrompt = if (!maskReferenceUrl.isNullOrBlank() && maskReferenceUrl.trim() != originalRef) {
            "$combinedPrompt Use the first image as the original. Edit only the white area of the second image's mask and preserve the black area."
        } else combinedPrompt
        val redrawPrompt = (listOf(referencePrompt) + referenceInstructions).joinToString(". ")
        val referenceResult = if (effectiveConfig.providerType == ImageProviderType.OPENAI_COMPAT) {
            require(refs.size <= effectiveConfig.effectiveReferenceLimit()) { "局部重绘需要 ${refs.size} 张参考图，请提高参考图上限" }
            require(maskRatio == null || maskRatio <= 0f || (!maskReferenceUrl.isNullOrBlank() && maskReferenceUrl.trim() != originalRef)) {
                "缺少有效的参考蒙版，未提交局部重绘"
            }
            withRedactedErrors(effectiveConfig.apiKey) {
                generateViaOpenAiCompat(effectiveConfig.copy(modelFamily = editFamily), redrawPrompt, outputFile, refs, seed, budget, aspectRatio = aspectRatio)
            }
        } else generateKeyframe(
            config = effectiveConfig,
            prompt = redrawPrompt,
            shotLabel = "局部重绘",
            outputName = outputName,
            denoise = denoise,
            referenceImageUrls = refs,
            aspectRatio = aspectRatio,
            seed = seed,
            negativePrompt = negativePrompt
        )
        return finishRegionEdit(
            result = referenceResult,
            mode = ComicRegionEditMode.REFERENCE_REDRAW,
            maskNativeSupported = false,
            originalFile = localOriginal,
            maskFile = localMask,
            fullFrame = fullFrame,
            fallbackReason = maskNativeFallbackReason
        )
    }

    private fun finishRegionEdit(
        result: GeneratedKeyframeResult,
        mode: ComicRegionEditMode,
        maskNativeSupported: Boolean,
        originalFile: File?,
        maskFile: File?,
        fullFrame: Boolean,
        fallbackReason: String
    ): GeneratedKeyframeResult {
        if (fullFrame) {
            return result.copy(
                editMode = mode.name,
                maskApplied = false,
                outsideMaskPreserved = false,
                compositeApplied = false,
                fullFrameRefinement = true,
                editNotice = fallbackReason.ifBlank { "未检测到有效涂抹选区，按整图重绘处理" }
            )
        }
        if (originalFile == null || maskFile == null || !result.localFile.isFile) {
            val notice = listOfNotNull(
                fallbackReason.takeIf { it.isNotBlank() },
                "缺少原图或蒙版，未能校验选区外像素"
            ).joinToString("；")
            return result.copy(
                editMode = mode.name,
                maskApplied = mode == ComicRegionEditMode.MASK_NATIVE,
                outsideMaskPreserved = false,
                compositeApplied = false,
                fullFrameRefinement = false,
                editNotice = notice
            )
        }
        val composite = ComicRegionMaskCompositor.composite(
            originalFile = originalFile,
            generatedFile = result.localFile,
            maskFile = maskFile,
            outputFile = result.localFile
        )
        // Local composite writes PNG bytes; align content with result.localFile's extension (path unchanged).
        runCatching { ensureImageMatchesPathExtension(result.localFile) }
        if (composite.fullFrameRefinement) {
            return result.copy(
                editMode = mode.name,
                maskApplied = false,
                outsideMaskPreserved = false,
                compositeApplied = false,
                fullFrameRefinement = true,
                editNotice = composite.reason
            )
        }
        val notice = if (composite.applied) {
            when (mode) {
                ComicRegionEditMode.MASK_NATIVE -> listOfNotNull(
                    "蒙版原生编辑完成，已按蒙版在本地保留选区外像素",
                    fallbackReason.takeIf { it.isNotBlank() }
                ).joinToString("；")
                ComicRegionEditMode.REFERENCE_REDRAW -> listOfNotNull(
                    "参考重绘完成，已按蒙版在本地合成保留选区外像素",
                    fallbackReason.takeIf { it.isNotBlank() }
                ).joinToString("；")
            }
        } else {
            when (mode) {
                ComicRegionEditMode.MASK_NATIVE -> listOf(
                    "蒙版原生编辑已完成，但未能在本地保留选区外像素",
                    composite.reason.ifBlank { "未执行选区外像素合成" }
                ).joinToString("；")
                ComicRegionEditMode.REFERENCE_REDRAW -> listOfNotNull(
                    fallbackReason.takeIf { it.isNotBlank() },
                    composite.reason.ifBlank { "未执行选区外像素合成" }
                ).joinToString("；")
            }
        }
        return result.copy(
            editMode = mode.name,
            maskApplied = maskNativeSupported,
            outsideMaskPreserved = composite.outsideMaskPreserved,
            compositeApplied = composite.applied,
            fullFrameRefinement = false,
            editNotice = notice
        )
    }

    private class MaskEditUnsupportedException(message: String) : Exception(message)

    private suspend fun generateViaComfyUi(
        config: ImageModelConfig,
        prompt: String,
        negativePrompt: String,
        outputFile: File,
        referenceImageUrls: List<String>,
        bindings: List<ComicImageBinding>,
        seed: Long?,
        originalImageFile: File? = null,
        maskImageFile: File? = null,
        denoise: Double? = null,
        requireInpaint: Boolean = false,
        controlNetImagePath: String? = null
    ): GeneratedKeyframeResult {
        val panelCtx = coroutineContext[ComfyUiPanelContext]
        val effectiveBindings = bindings.ifEmpty {
            panelCtx?.bindings.orEmpty().ifEmpty {
                referenceImageUrls.map(String::trim).filter(String::isNotEmpty).distinct().map {
                    ComicImageBinding(it, "参考图")
                }
            }
        }
        val faceOnlyCropForUndress = panelCtx?.wardrobeState?.trim()?.uppercase().let { ws ->
            ws == "INNERWEAR_HALF_OFF" || ws == "FULLY_UNDRESSED_DRAPED"
        }
        val uploadedCache = mutableMapOf<String, String>()
        val tempCrops = mutableListOf<File>()
        suspend fun uploadRef(rawPath: String, cropFaceOnly: Boolean = false): String? {
            val clean = rawPath.trim()
            if (clean.isEmpty()) return null
            val cacheKey = if (cropFaceOnly) "face::$clean" else clean
            uploadedCache[cacheKey]?.let { return it }
            val isRemote = clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)
            val tempDownload: File? = if (isRemote) {
                downloadComfyTempReference(clean)
            } else null
            val rawLocalFile = tempDownload ?: File(clean.removePrefix("file://"))
            val localFile = if (cropFaceOnly && rawLocalFile.isFile && rawLocalFile.length() > 0L) {
                cropCharacterHeadPortrait(rawLocalFile)?.also { tempCrops += it } ?: rawLocalFile
            } else rawLocalFile
            return try {
                if (!localFile.isFile || localFile.length() == 0L) return null
                val uploaded = comfyClient.uploadImage(config, localFile).wireImageName()
                uploadedCache[cacheKey] = uploaded
                uploaded
            } finally {
                tempDownload?.delete()
            }
        }

        val charPathsForFaceCrop = if (faceOnlyCropForUndress) {
            effectiveBindings.filter { it.kind == com.huangguo.drama.comic.ComicReferenceKind.CHARACTER }
                .map { it.path.trim() }.filter(String::isNotEmpty).toSet()
        } else emptySet()

        val (controlNetName, regionalCharAName, regionalCharBName, ipAdapterStyleNames, ipAdapterIdentityNames) = try {
            val cnName = if (config.comfyUi.controlNet.enabled || config.comfyUi.secondaryControlNet.enabled) {
                controlNetImagePath?.trim()?.takeIf(String::isNotEmpty)?.let { uploadRef(it) }
                    ?: ComfyUiWorkflowBuilder.selectControlNetReferencePath(effectiveBindings, config.comfyUi.controlNet.source)
                        ?.let { uploadRef(it) }
            } else null

            val regA = panelCtx?.regionalCharacterAImagePath?.trim()?.takeIf(String::isNotEmpty)?.let {
                uploadRef(it, cropFaceOnly = faceOnlyCropForUndress)
            }
            val regB = panelCtx?.regionalCharacterBImagePath?.trim()?.takeIf(String::isNotEmpty)?.let {
                uploadRef(it, cropFaceOnly = faceOnlyCropForUndress)
            }

            val (styleNames, idNames) = if (config.comfyUi.ipAdapter.enabled) {
                val (rawStyle, rawIdentity) = ComfyUiWorkflowBuilder.splitIpAdapterReferencePaths(
                    effectiveBindings,
                    config.comfyUi.ipAdapter.maxImages
                )
                rawStyle.mapNotNull { uploadRef(it) }.distinct() to
                    rawIdentity.mapNotNull { uploadRef(it, cropFaceOnly = it.trim() in charPathsForFaceCrop) }.distinct()
            } else emptyList<String>() to emptyList()
            ComfyUploadedRefBundle(cnName, regA, regB, styleNames, idNames)
        } finally {
            tempCrops.forEach { runCatching { it.delete() } }
        }
        val ipAdapterNames = (ipAdapterStyleNames + ipAdapterIdentityNames).distinct()

        val validOrig = originalImageFile?.takeIf { it.isFile && it.length() > 0L }
        val validMask = maskImageFile?.takeIf { it.isFile && it.length() > 0L }
        var normalizedMaskTemp: File? = null
        val (origName, maskName) = try {
            if (validOrig != null && validMask != null) {
                // Normalize raw transparent/colored brush masks into an opaque red-channel PNG aligned to originalFile.
                normalizedMaskTemp = withContext(Dispatchers.IO) {
                    keyframesDir.mkdirs()
                    val temp = File.createTempFile(".comfy_mask_", ".png", keyframesDir)
                    ComicRegionMaskCompositor.prepareReferenceMask(validOrig, validMask, temp)
                        ?: run {
                            temp.delete()
                            null
                        }
                }
                if (normalizedMaskTemp == null) {
                    if (requireInpaint) {
                        throw MaskEditUnsupportedException("蒙版无法标准化为 ComfyUI 通道格式")
                    }
                    null to null
                } else {
                    val oName = comfyClient.uploadImage(config, validOrig).wireImageName()
                    val mName = comfyClient.uploadImage(config, normalizedMaskTemp!!).wireImageName()
                    oName to mName
                }
            } else {
                if (requireInpaint) {
                    throw MaskEditUnsupportedException("缺少原图或蒙版文件，无法执行 ComfyUI 原生局部重绘")
                }
                null to null
            }
        } finally {
            normalizedMaskTemp?.delete()
        }

        val styleSnap = panelCtx?.styleSnapshot
        val (strippedPositive, strippedNegative) = PromptCompiler.splitInlineNegativeForComfy(prompt, negativePrompt)
        val refBindings = ComfyDanbooruTagCompiler.extractReferenceBindingInstructions(strippedPositive)
        val (effectivePositive, effectiveNegative) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = config.modelName,
            cleanPositive = strippedPositive,
            cleanNegative = strippedNegative,
            structuredPositiveTags = panelCtx?.structuredDirectorTags.orEmpty(),
            structuredNegativeTags = panelCtx?.structuredDirectorNegatives.orEmpty(),
            includeLightCensoring = config.comfyUi.includeLightCensoringTags,
            characterNames = panelCtx?.characterNames.orEmpty()
        )
        // 参考图槽位说明（如「第1张图用于角色「甲」」）不再拼进英文 CLIP 提示词，改为写入节点 _meta（0 Token 消耗）。
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = config.comfyUi,
                modelName = config.modelName,
                positivePrompt = effectivePositive,
                negativePrompt = effectiveNegative,
                size = config.size,
                seed = seed,
                panelIndex = panelCtx?.panelIndex ?: 0,
                characterNames = panelCtx?.characterNames.orEmpty(),
                filenamePrefix = panelCtx?.filenamePrefix ?: "huangguo_comic",
                controlNetImageName = controlNetName,
                ipAdapterImageNames = ipAdapterNames,
                ipAdapterStyleImageNames = ipAdapterStyleNames,
                ipAdapterIdentityImageNames = ipAdapterIdentityNames,
                styleLoraName = styleSnap?.loraName.orEmpty(),
                styleLoraWeight = styleSnap?.loraWeight ?: 0.75f,
                styleIpAdapterWeightOverride = styleSnap?.styleWeight?.takeIf { styleSnap.name.isNotBlank() || styleSnap.prompt.isNotBlank() },
                originalImageName = origName,
                maskImageName = maskName,
                denoise = denoise,
                regionalSubjectAPrompt = panelCtx?.regionalSubjectAPrompt.orEmpty(),
                regionalSubjectBPrompt = panelCtx?.regionalSubjectBPrompt.orEmpty(),
                regionalCharacterAIpImageName = regionalCharAName,
                regionalCharacterBIpImageName = regionalCharBName,
                forceRegionalMode = panelCtx?.regionalModeOverride,
                referenceBindingsMeta = refBindings.joinToString("；"),
                wardrobeState = panelCtx?.wardrobeState.orEmpty()
            )
        )
        if (requireInpaint && "Inpaint" !in compiled.appliedFeatures) {
            val detail = compiled.notices.joinToString("；").ifBlank { "工作流不支持 Inpaint 节点注入" }
            throw MaskEditUnsupportedException(detail)
        }
        return runCatching {
            val comfyResult = comfyClient.generate(config, compiled, outputFile)
            ensureImageMatchesPathExtension(outputFile)
            comfyResult
        }.getOrThrow()
    }

    private data class ComfyUploadedRefBundle(
        val controlNetName: String?,
        val regionalCharAName: String?,
        val regionalCharBName: String?,
        val styleNames: List<String>,
        val identityNames: List<String>
    )

    /** 脱卸/半褪镜头复用统一头部肖像裁剪实现（含 16:9 四视图定妆表正面裁剪回退），阻断全衣纹理泄露。 */
    private fun cropCharacterHeadPortrait(sourceFile: File): File? =
        com.huangguo.drama.comic.ComicBubblePlacement.cropCharacterHeadPortrait(sourceFile, keyframesDir)

    private suspend fun downloadComfyTempReference(url: String, prefix: String = ".comfy_ref_"): File = withContext(Dispatchers.IO) {
        keyframesDir.mkdirs()
        val ext = when {
            url.contains(".jpg", ignoreCase = true) || url.contains(".jpeg", ignoreCase = true) -> ".jpg"
            url.contains(".webp", ignoreCase = true) -> ".webp"
            else -> ".png"
        }
        val tmp = File.createTempFile(prefix, ext, keyframesDir)
        try {
            val request = support.sameOriginRequestBuilder(url).get().build()
            support.executeCancellable(request, support.httpClient) { resp ->
                if (!resp.isSuccessful) {
                    throw AdapterException(resp.code, "下载参考图失败 HTTP ${resp.code}")
                }
                val body = resp.body ?: throw AdapterException(resp.code, "参考图响应为空")
                if (tmp.outputStream().use { body.copyBounded(it, IMAGE_LIMIT) } == 0L) {
                    throw AdapterException(resp.code, "参考图内容为空")
                }
            }
            if (com.huangguo.drama.comic.ComicExporter.imageExtension(tmp) == null) {
                throw AdapterException(200, "下载的参考图不是有效的 PNG/JPG/WEBP 图片")
            }
            tmp
        } catch (err: Exception) {
            tmp.delete()
            throw err
        }
    }

    private fun openAiImagesEndpoint(normalizedBase: String, leaf: String): String {
        val cleanBase = normalizedBase.trimEnd('/')
        val strippedSuffixes = listOf("/images/generations", "/images/edits", "/chat/completions", "/responses")
        val matched = strippedSuffixes.firstOrNull { cleanBase.endsWith(it, ignoreCase = true) }
        val root = if (matched != null) cleanBase.dropLast(matched.length).trimEnd('/') else cleanBase
        return "$root/images/$leaf"
    }

    /** JSON, edits and mask edits use the same bounded reader, retry budget and validation. */
    private suspend fun submitImage(
        config: ImageModelConfig, leaf: String, body: RequestBody, outputFile: File,
        budget: PaidRetryBudget, referenceCount: Int, submittedSeed: Long?, nativeMask: Boolean = false
    ): GeneratedKeyframeResult = withContext(Dispatchers.IO) {
        val base = support.normalizeBaseUrl(config.baseUrl.ifBlank { ImageProviderType.OPENAI_COMPAT.defaultBaseUrl })
        val request = support.sameOriginRequestBuilder(openAiImagesEndpoint(base, leaf))
            .header("Authorization", "Bearer ${config.apiKey.trim()}").post(body).build()
        val parent = outputFile.parentFile ?: keyframesDir
        parent.mkdirs()
        val staged = File.createTempFile(".image_", ".tmp", parent)
        try {
            val reader = ImageResponseReader(staged)
            coroutineContext[ModelSubmission]?.imageRequest = com.huangguo.drama.domain.model.ImageRequestInfo(
                config.size, referenceCount, submittedSeed, leaf, nativeMask
            )
            val resp = postImageSubmissionWithRetry(config, support, circuitBreaker, budget, DASH_POLL_INTERVAL_MS) {
                support.executeCancellable(request, timeoutSec = config.timeoutSec) { response ->
                    val raw = response.body?.let {
                        if (response.isSuccessful) reader.read(it) else SecretRedactor.redactKnown(it.boundedText(), config.apiKey.trim())
                    }.orEmpty()
                    HttpCallResult(response.code, response.isSuccessful, raw, JsonPathExtractor.parseOrNull(raw),
                        HttpAdapterSupport.parseRetryAfterMs(response.header("Retry-After")))
                }
            }
            if (!resp.isSuccessful) {
                val reason = support.extractErrorMessage(resp)
                // Only a confirmed missing endpoint can switch protocols. Direct upload would use edits again.
                val unsupported = resp.code == 405 || (resp.code == 404 && missingEditEndpoint.containsMatchIn(resp.body))
                if (nativeMask && !config.usesLocalAssetUpload() && unsupported &&
                    !isImageModerationRefusal(resp.body) && budget.tryConsume()) {
                    coroutineContext[ModelSubmission]?.prepareRetry()
                    throw MaskEditUnsupportedException(reason)
                }
                val detail = if (leaf == "edits" && !nativeMask) "参考图直传 /images/edits 被拒绝：$reason" else reason
                throw AdapterException(resp.code, detail, resp.body, retryAfterMs = resp.retryAfterMs)
            }
            coroutineContext.ensureActive()
            val url = reader.resolve(resp, outputFile)
            if (url.isNotBlank()) downloadImageToFile(url, outputFile, config.effectiveMaxRetries())
            else ensureImageMatchesPathExtension(outputFile)
            GeneratedKeyframeResult(localFile = outputFile, remoteUrl = url, usedRemote = true)
        } finally {
            staged.delete()
        }
    }

    private suspend fun generateViaOpenAiCompatEdit(
        config: ImageModelConfig, prompt: String, outputFile: File, originalImageFile: File, maskImageFile: File,
        seed: Long?, budget: PaidRetryBudget, extraReferences: List<String>, referenceInstructions: List<String>,
        aspectRatio: String? = null
    ): GeneratedKeyframeResult {
        val mask = File.createTempFile(".mask_native_", ".png", outputFile.parentFile ?: keyframesDir)
        try {
            ComicRegionMaskCompositor.prepareOpenAiMask(originalImageFile, maskImageFile, mask)
                ?: throw MaskEditUnsupportedException("无法生成符合尺寸的蒙版原生编辑文件")
            require(extraReferences.size + 1 <= config.effectiveReferenceLimit()) {
                "局部重绘的附加参考图超过配置上限"
            }
            val directions = if (extraReferences.isEmpty()) emptyList() else referenceInstructions
            val cropPaths = resolveCloudHeadOnlyCropPaths(
                cloudCtx = coroutineContext[CloudImagePanelContext],
                comfyCtx = coroutineContext[ComfyUiPanelContext]
            )
            return uploadImageEdit(config, (listOf(prompt) + directions).joinToString(". "), outputFile,
                listOf(originalImageFile.absolutePath) + extraReferences, budget, mask, seed, cropHeadOnlyPaths = cropPaths, aspectRatio = aspectRatio)
        } finally {
            mask.delete()
        }
    }

    private fun resolveCloudHeadOnlyCropPaths(
        cloudCtx: CloudImagePanelContext?,
        comfyCtx: ComfyUiPanelContext?
    ): Set<String> {
        val globalState = (cloudCtx?.wardrobeState ?: comfyCtx?.wardrobeState).orEmpty().trim().uppercase()
        val charStates = cloudCtx?.characterWardrobeStates.orEmpty()
        val bindings = cloudCtx?.bindings.orEmpty().ifEmpty { comfyCtx?.bindings.orEmpty() }
        if (cloudCtx?.forceHeadOnlyRef == true) {
            return bindings
                .filter { it.kind == ComicReferenceKind.CHARACTER }
                .mapTo(linkedSetOf()) { it.path.trim() }
        }
        val globalCrop = globalState in HEAD_ONLY_WARDROBE_STATES
        val anyPerCharCrop = charStates.values.any { it.trim().uppercase() in HEAD_ONLY_WARDROBE_STATES }
        if (!globalCrop && !anyPerCharCrop) return emptySet()
        return bindings.filter { binding ->
            if (binding.kind != ComicReferenceKind.CHARACTER) return@filter false
            val matchedState = charStates.entries.firstOrNull { (k, _) ->
                val clean = k.trim()
                clean.isNotEmpty() && (
                    binding.subject.equals(clean, ignoreCase = true) ||
                        binding.purpose.contains(clean, ignoreCase = true)
                    )
            }?.value?.trim()?.uppercase()
            val effective = matchedState ?: globalState
            effective in HEAD_ONLY_WARDROBE_STATES
        }.mapTo(linkedSetOf()) { it.path.trim() }
    }

    private suspend fun uploadImageEdit(
        config: ImageModelConfig, prompt: String, outputFile: File, paths: List<String>,
        budget: PaidRetryBudget, mask: File? = null, seed: Long? = null,
        cropHeadOnlyPaths: Set<String> = emptySet(), aspectRatio: String? = null
    ): GeneratedKeyframeResult = withContext(Dispatchers.IO) {
        val isNlModel = isNaturalLanguageCloudModel(config.modelName, config.modelFamily)
        val trimmedPaths = paths.map(String::trim)
        val effectivePaths = if (isNlModel) trimmedPaths.filter(String::isNotEmpty).distinct() else paths
        val effectivePrompt = if (isNlModel && effectivePaths != trimmedPaths) {
            remapReferenceIndicesInPrompt(prompt, trimmedPaths, effectivePaths)
        } else {
            prompt
        }
        val downloads = mutableListOf<File>()
        try {
            val isAgnes25 = config.isAgnes25Flash()
            val effectiveSizeStr = config.size.ifBlank { DEFAULT_IMAGE_SIZE }
            val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", config.modelName.ifBlank { ImageProviderType.OPENAI_COMPAT.defaultModel })
                .addFormDataPart("prompt", effectivePrompt)
            if (config.supportsAgnesRatioParam()) {
                form.addFormDataPart("size", resolveAgnesSizeTier(effectiveSizeStr))
                form.addFormDataPart("ratio", resolveAgnesRatioParam(aspectRatio, effectiveSizeStr))
            } else {
                form.addFormDataPart("size", effectiveSizeStr)
            }
            if (!isAgnes25) {
                form.addFormDataPart("n", "1")
                config.quality.trim().takeIf { it.isNotEmpty() }?.let { form.addFormDataPart("quality", it) }
                config.outputFormat.trim().takeIf { it.isNotEmpty() }?.let { form.addFormDataPart("output_format", it) }
            }
            val forceHeadOnly = coroutineContext[CloudImagePanelContext]?.forceHeadOnlyRef == true
            val suppressFidelityForHeadCrop = mask == null && (forceHeadOnly || cropHeadOnlyPaths.isNotEmpty())
            if (config.gptImageGeneration() != null && !suppressFidelityForHeadCrop) {
                config.inputFidelity.trim().takeIf { it.isNotEmpty() }?.let { form.addFormDataPart("input_fidelity", it) }
            }
            val omitSeed = config.usesLocalAssetUpload() || config.gptImageGeneration() != null || config.isAgnes25Flash()
            if (seed != null && !omitSeed) form.addFormDataPart("seed", seed.toString())
            val field = if (effectivePaths.size > 1) "image[]" else "image"
            effectivePaths.forEachIndexed { index, path ->
                val rawFile = if (isValidHttpUrl(path)) {
                    downloadComfyTempReference(path, ".openai_ref_").also { downloads += it }
                } else File(path.removePrefix("file://"))
                if (!rawFile.isFile || rawFile.length() == 0L) {
                    throw AdapterException(0, "第 ${index + 1} 张参考图文件不存在或为空，无法直传 /images/edits")
                }
                val file = if (path.trim() in cropHeadOnlyPaths && rawFile.isFile && rawFile.length() > 0L) {
                    cropCharacterHeadPortrait(rawFile)?.also { downloads += it } ?: rawFile
                } else {
                    rawFile
                }
                if (file.length() > IMAGE_LIMIT) throw AdapterException(0, "第 ${index + 1} 张参考图超过 32 MB 上限")
                val ext = com.huangguo.drama.comic.ComicExporter.imageExtension(file)
                    ?: throw AdapterException(0, "第 ${index + 1} 张参考图格式无效")
                form.addFormDataPart(field, "ref_${index + 1}.$ext", file.asRequestBody(imageUploadMime(file).toMediaType()))
            }
            if (mask != null) form.addFormDataPart("mask", "mask.png", mask.asRequestBody("image/png".toMediaType()))
            submitImage(config, "edits", form.build(), outputFile, budget, effectivePaths.size,
                seed.takeUnless { omitSeed }, nativeMask = mask != null)
        } finally {
            downloads.forEach { it.delete() }
        }
    }

    private suspend fun generateViaOpenAiCompat(
        config: ImageModelConfig, prompt: String, outputFile: File,
        referenceImageUrls: List<String> = emptyList(), seed: Long? = null,
        budget: PaidRetryBudget = PaidRetryBudget(config.effectiveMaxRetries()),
        aspectRatio: String? = null
    ): GeneratedKeyframeResult {
        val isNlModel = isNaturalLanguageCloudModel(config.modelName, config.modelFamily)
        val trimmedOriginal = referenceImageUrls.map(String::trim)
        val refs = trimmedOriginal.filter(String::isNotEmpty).distinct().take(config.effectiveReferenceLimit())
        val effectivePrompt = if (isNlModel && refs != trimmedOriginal) {
            remapReferenceIndicesInPrompt(prompt, trimmedOriginal, refs)
        } else {
            prompt
        }
        if (refs.isNotEmpty() && config.usesLocalAssetUpload()) {
            val cropPaths = resolveCloudHeadOnlyCropPaths(
                cloudCtx = coroutineContext[CloudImagePanelContext],
                comfyCtx = coroutineContext[ComfyUiPanelContext]
            )
            return uploadImageEdit(config, effectivePrompt, outputFile, refs, budget, cropHeadOnlyPaths = cropPaths, aspectRatio = aspectRatio)
        }
        require(refs.all(::isValidHttpUrl)) { "参考图尚未上传，请检查图床或启用直传；未改为纯文生图" }
        val isAgnes25 = config.isAgnes25Flash()
        val effectiveSizeStr = config.size.ifBlank { DEFAULT_IMAGE_SIZE }
        val json = buildJsonObject {
            put("model", config.modelName.ifBlank { ImageProviderType.OPENAI_COMPAT.defaultModel })
            put("prompt", effectivePrompt)
            if (config.supportsAgnesRatioParam()) {
                put("size", resolveAgnesSizeTier(effectiveSizeStr))
                put("ratio", resolveAgnesRatioParam(aspectRatio, effectiveSizeStr))
            } else {
                put("size", effectiveSizeStr)
            }
            if (!isAgnes25) {
                put("n", 1)
                config.quality.trim().takeIf { it.isNotEmpty() }?.let { put("quality", it) }
                config.outputFormat.trim().takeIf { it.isNotEmpty() }?.let { put("output_format", it) }
            }
            val omitSeed = config.usesLocalAssetUpload() || config.gptImageGeneration() != null || isAgnes25
            if (seed != null && !omitSeed) {
                put("seed", seed)
            }
            if (refs.isNotEmpty()) {
                val images = buildJsonArray { refs.forEach { add(it) } }
                if (isAgnes25) {
                    put("image", images)
                } else if (config.useImageArray && refs.size > 1) {
                    put("image", images)
                } else {
                    put("image", refs.first())
                    // 自然语言云端模型单图仅发 image 字段，避免冗余 image_urls；非 NL 旧模型保留以兼容既有契约测试。
                    if (!config.useImageArray && (refs.size > 1 || !isNlModel)) put("image_urls", images)
                }
            }
        }.toString()
        val omitSeedTelemetry = config.usesLocalAssetUpload() || config.gptImageGeneration() != null || isAgnes25
        return submitImage(config, "generations", json.toRequestBody("application/json; charset=utf-8".toMediaType()),
            outputFile, budget, refs.size, seed.takeUnless { omitSeedTelemetry })
    }

    private suspend fun generateViaDashScopeWanx(
        config: ImageModelConfig,
        prompt: String,
        outputFile: File,
        referenceImageUrls: List<String> = emptyList(),
        seed: Long? = null,
        negativePrompt: String = "",
        strictReferences: Boolean = false
    ): GeneratedKeyframeResult {
        val root = support.stripPathSuffix(
            config.baseUrl.ifBlank { ImageProviderType.DASHSCOPE_WANX_IMG.defaultBaseUrl },
            "/api/v1"
        )
        val submitEndpoint = "$root/api/v1/services/aigc/text2image/image-synthesis"

        val model = config.modelName.ifBlank { ImageProviderType.DASHSCOPE_WANX_IMG.defaultModel }
        val normalizedSize = config.size.ifBlank { "1280*720" }.replace('x', '*', ignoreCase = true)
        val remoteRefUrls = filterRemoteReferenceUrls(referenceImageUrls)
        val cleanNegative = negativePrompt.trim()

        fun buildDashBody(includeMultiRefImages: Boolean): String = buildJsonObject {
            put("model", model)
            put("input", buildJsonObject {
                put("prompt", prompt)
                if (cleanNegative.isNotEmpty()) {
                    put("negative_prompt", cleanNegative)
                }
                if (remoteRefUrls.isNotEmpty()) {
                    put("ref_img", remoteRefUrls.first())
                    if (includeMultiRefImages && remoteRefUrls.size > 1) {
                        put("ref_images", buildJsonArray { remoteRefUrls.forEach { add(it) } })
                    }
                }
            })
            put("parameters", buildJsonObject {
                put("size", normalizedSize)
                put("n", 1)
                if (seed != null) {
                    put("seed", seed)
                }
            })
        }.toString()

        val authHeader = "Bearer ${config.apiKey.trim()}"
        val submitHeaders = mapOf(
            "Authorization" to authHeader,
            "X-DashScope-Async" to "enable"
        )
        val maxRetries = config.effectiveMaxRetries()
        // 两条兼容 body 共享同一份额外付费提交预算，避免限流重试在回退分支上叠加。
        val submitBudget = PaidRetryBudget(maxRetries)
        suspend fun postDashSubmit(body: String): HttpCallResult = postImageSubmissionWithRetry(
            config = config,
            support = support,
            circuitBreaker = circuitBreaker,
            retryBudget = submitBudget,
            baseBackoffMs = DASH_POLL_INTERVAL_MS
        ) {
            support.postJson(submitEndpoint, body, submitHeaders, timeoutSec = config.timeoutSec)
        }
        var submitResp = try {
            postDashSubmit(buildDashBody(includeMultiRefImages = true))
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "通义万相文生图接口地址无效: ${redactSensitiveText(e.message ?: submitEndpoint)}")
        }
        if ((comicStaging || strictReferences) && remoteRefUrls.isNotEmpty() && submitResp.code in listOf(400, 422)) {
            val detail = support.extractErrorMessage(submitResp).takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
            throw AdapterException(submitResp.code, "漫画生图请求被拒绝，请检查模型的参考图支持和图片尺寸$detail", redactSensitiveText(submitResp.body))
        }
        if (!submitResp.isSuccessful && remoteRefUrls.size > 1 && submitResp.code in listOf(400, 422)) {
            submitResp = try {
                postDashSubmit(buildDashBody(includeMultiRefImages = false))
            } catch (e: IllegalArgumentException) {
                throw AdapterException(0, "通义万相文生图接口地址无效: ${redactSensitiveText(e.message ?: submitEndpoint)}")
            }
        }
        if (!submitResp.isSuccessful) {
            throw AdapterException(
                submitResp.code,
                support.extractErrorMessage(submitResp),
                redactSensitiveText(submitResp.body),
                retryAfterMs = submitResp.retryAfterMs
            )
        }

        val submitJson = submitResp.parsedJson as? JsonObject
            ?: throw AdapterException(submitResp.code, "通义万相文生图提交返回非 JSON 对象响应", redactSensitiveText(submitResp.body))
        val taskId = JsonPathExtractor.firstNonBlank(submitJson, "output.task_id", "task_id")
        if (taskId.isBlank()) {
            throw AdapterException(submitResp.code, "通义万相文生图返回缺少 output.task_id", redactSensitiveText(submitResp.body))
        }

        return pollDashScopeImageTask(
            root = root,
            taskId = taskId,
            authHeader = authHeader,
            outputFile = outputFile,
            taskLabel = "通义万相文生图",
            maxDownloadRetries = maxRetries
        )
    }

    private suspend fun generateViaDashScopeWanxEdit(
        config: ImageModelConfig,
        prompt: String,
        outputFile: File,
        originalImageFile: File,
        maskImageFile: File,
        seed: Long? = null,
        negativePrompt: String = ""
    ): GeneratedKeyframeResult {
        val root = support.stripPathSuffix(
            config.baseUrl.ifBlank { ImageProviderType.DASHSCOPE_WANX_IMG.defaultBaseUrl },
            "/api/v1"
        )
        val submitEndpoint = "$root/api/v1/services/aigc/image2image/image-synthesis"
        val configuredModel = config.modelName.trim()
        val model = if (configuredModel.contains("imageedit", ignoreCase = true)) {
            configuredModel
        } else {
            "wanx2.1-imageedit"
        }
        val cleanNegative = negativePrompt.trim()

        fun encodeDataUrl(file: File): String {
            val maxDataUrlBytes = 10L * 1024L * 1024L
            val mime = imageUploadMime(file)
            require(file.isFile && file.length() in 1..maxDataUrlBytes) { "局绘图片为空或超过 10 MB Base64 安全上限" }
            val bytes = file.inputStream().use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= maxDataUrlBytes) { "局绘图片超过 10 MB Base64 安全上限" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            val encoded = Base64.getEncoder().encodeToString(bytes)
            return "data:$mime;base64,$encoded"
        }

        val (baseImageDataUrl, maskImageDataUrl) = withContext(Dispatchers.IO) {
            runCatching {
                encodeDataUrl(originalImageFile) to encodeDataUrl(maskImageFile)
            }.getOrNull()
        } ?: throw MaskEditUnsupportedException("无法读取局部重绘原图或蒙版文件")

        val bodyJson = buildJsonObject {
            put("model", model)
            put("input", buildJsonObject {
                put("function", "description_edit_with_mask")
                put("prompt", prompt)
                put("base_image_url", baseImageDataUrl)
                put("mask_image_url", maskImageDataUrl)
                if (cleanNegative.isNotEmpty()) {
                    put("negative_prompt", cleanNegative)
                }
            })
            put("parameters", buildJsonObject {
                put("n", 1)
                if (seed != null) {
                    put("seed", seed)
                }
            })
        }.toString()

        val authHeader = "Bearer ${config.apiKey.trim()}"
        val submitHeaders = mapOf(
            "Authorization" to authHeader,
            "X-DashScope-Async" to "enable"
        )
        val maxRetries = config.effectiveMaxRetries()
        val submitBudget = PaidRetryBudget(maxRetries)
        val submitResp = try {
            postImageSubmissionWithRetry(
                config = config,
                support = support,
                circuitBreaker = circuitBreaker,
                retryBudget = submitBudget,
                baseBackoffMs = DASH_POLL_INTERVAL_MS
            ) {
                support.postJson(submitEndpoint, bodyJson, submitHeaders, timeoutSec = config.timeoutSec)
            }
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "通义万相局部重绘接口地址无效: ${redactSensitiveText(e.message ?: submitEndpoint)}")
        }
        if (!submitResp.isSuccessful) {
            if (submitResp.code in listOf(400, 404, 405, 422, 501)) {
                throw MaskEditUnsupportedException(support.extractErrorMessage(submitResp))
            }
            throw AdapterException(
                submitResp.code,
                support.extractErrorMessage(submitResp),
                redactSensitiveText(submitResp.body),
                retryAfterMs = submitResp.retryAfterMs
            )
        }

        val submitJson = submitResp.parsedJson as? JsonObject
            ?: throw AdapterException(submitResp.code, "通义万相局部重绘提交返回非 JSON 对象响应", redactSensitiveText(submitResp.body))
        val taskId = JsonPathExtractor.firstNonBlank(submitJson, "output.task_id", "task_id")
        if (taskId.isBlank()) {
            throw AdapterException(submitResp.code, "通义万相局部重绘返回缺少 output.task_id", redactSensitiveText(submitResp.body))
        }

        return pollDashScopeImageTask(
            root = root,
            taskId = taskId,
            authHeader = authHeader,
            outputFile = outputFile,
            taskLabel = "通义万相局部重绘",
            maxDownloadRetries = maxRetries
        )
    }

    private suspend fun pollDashScopeImageTask(
        root: String,
        taskId: String,
        authHeader: String,
        outputFile: File,
        taskLabel: String = "通义万相文生图",
        maxDownloadRetries: Int = ImageModelConfig.DEFAULT_MAX_RETRIES
    ): GeneratedKeyframeResult {
        val pollUrl = "$root/api/v1/tasks/$taskId"
        val pollHeaders = mapOf("Authorization" to authHeader)
        var transientPollFailures = 0
        repeat(MAX_DASH_POLL_ATTEMPTS) { attempt ->
            val pollResp = try {
                circuitBreaker.withProviderRequest(ImageProviderType.DASHSCOPE_WANX_IMG.id, support) {
                    getDashScopePollWithRateLimitRetry(pollUrl, pollHeaders)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (io: IOException) {
                // 轮询是免费的 GET：网络抖动值得再试，但不能无限重试掩盖真实故障。
                if (transientPollFailures >= MAX_DASH_POLL_TRANSIENT_RETRIES) {
                    throw AdapterException(
                        0,
                        "${taskLabel}状态查询网络异常 (taskId=$taskId): ${redactSensitiveText(io.message ?: "连接失败")}"
                    )
                }
                transientPollFailures++
                delay(providerRetryBackoffMs(null, transientPollFailures - 1, DASH_POLL_INTERVAL_MS))
                return@repeat
            }
            if (!pollResp.isSuccessful) {
                if (isTransientPollStatus(pollResp.code) && transientPollFailures < MAX_DASH_POLL_TRANSIENT_RETRIES) {
                    transientPollFailures++
                    delay(providerRetryBackoffMs(pollResp.retryAfterMs, transientPollFailures - 1, DASH_POLL_INTERVAL_MS))
                    return@repeat
                }
                throw AdapterException(
                    pollResp.code,
                    support.extractErrorMessage(pollResp),
                    redactSensitiveText(pollResp.body),
                    retryAfterMs = pollResp.retryAfterMs
                )
            }
            transientPollFailures = 0
            val pollJson = pollResp.parsedJson as? JsonObject
                ?: throw AdapterException(pollResp.code, "${taskLabel}状态查询返回非 JSON 对象响应", redactSensitiveText(pollResp.body))
            val status = JsonPathExtractor.firstNonBlank(
                pollJson,
                "output.task_status",
                "task_status"
            ).trim().uppercase()
            if (status.isBlank()) {
                throw AdapterException(pollResp.code, "${taskLabel}状态查询返回缺少 output.task_status", redactSensitiveText(pollResp.body))
            }

            when (status) {
                "SUCCEEDED" -> {
                    val imageUrl = JsonPathExtractor.firstNonBlank(
                        pollJson,
                        "output.results[0].url",
                        "output.url"
                    ).trim()
                    if (imageUrl.isBlank()) {
                        throw AdapterException(
                            pollResp.code,
                            "通义万相任务已完成但缺少 output.results[0].url",
                            redactSensitiveText(pollResp.body)
                        )
                    }
                    downloadImageToFile(imageUrl, outputFile, maxDownloadRetries)
                    return GeneratedKeyframeResult(
                        localFile = outputFile,
                        remoteUrl = imageUrl,
                        usedRemote = true
                    )
                }

                "FAILED", "CANCELED", "CANCELLED", "UNKNOWN" -> {
                    val errMsg = redactSensitiveText(
                        JsonPathExtractor.firstNonBlank(
                            pollJson,
                            "output.message",
                            "message"
                        ).ifBlank { "${taskLabel}任务失败 ($status)" }
                    )
                    throw AdapterException(pollResp.code, errMsg, redactSensitiveText(pollResp.body))
                }

                else -> {
                    if (attempt < MAX_DASH_POLL_ATTEMPTS - 1) {
                        delay(DASH_POLL_INTERVAL_MS)
                    }
                }
            }
        }

        throw AdapterException(408, "${taskLabel}轮询超时 (taskId=$taskId)")
    }

    private suspend fun getDashScopePollWithRateLimitRetry(
        pollUrl: String,
        pollHeaders: Map<String, String>
    ): HttpCallResult {
        var rateLimitRetries = 0
        while (true) {
            if (!coroutineContext.isActive) {
                throw CancellationException("DashScope image poll cancelled")
            }
            val resp = try {
                support.get(pollUrl, pollHeaders)
            } catch (e: IllegalArgumentException) {
                throw AdapterException(0, "通义万相文生图轮询地址无效: ${redactSensitiveText(e.message ?: pollUrl)}")
            }
            if ((resp.code == 429 || resp.code == 503) && rateLimitRetries < MAX_RATE_LIMIT_RETRIES) {
                rateLimitRetries++
                val backoffMs = resp.retryAfterMs
                    ?.coerceIn(HttpAdapterSupport.MIN_RETRY_AFTER_MS, HttpAdapterSupport.MAX_RETRY_AFTER_MS)
                    ?: (DASH_POLL_INTERVAL_MS * (1L shl (rateLimitRetries - 1).coerceIn(0, 5)))
                        .coerceAtMost(HttpAdapterSupport.MAX_RETRY_AFTER_MS)
                delay(backoffMs)
                continue
            }
            return resp
        }
    }

    private suspend fun downloadImageToFile(
        url: String,
        outputFile: File,
        maxRetries: Int = ImageModelConfig.DEFAULT_MAX_RETRIES
    ) = withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        if (!isValidHttpUrl(trimmedUrl)) {
            throw AdapterException(0, "关键帧图片下载地址非法: ${trimmedUrl.take(240)}")
        }
        val request = try {
            Request.Builder().url(trimmedUrl).get().build()
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "关键帧图片下载地址格式无效")
        }
        outputFile.parentFile?.mkdirs()
        val retries = maxRetries.coerceIn(0, ImageModelConfig.MAX_RETRIES_LIMIT)
        for (attempt in 0..retries) {
            coroutineContext.ensureActive()
            val tmpFile = File.createTempFile(".image_", ".tmp", outputFile.parentFile ?: keyframesDir)
            var retryAfterMs: Long? = null
            try {
                support.executeCancellable(request, support.httpClient) { resp ->
                    if (!resp.isSuccessful) {
                        retryAfterMs = HttpAdapterSupport.parseRetryAfterMs(resp.header("Retry-After"))
                        val errBody = resp.body?.boundedText().orEmpty()
                        throw AdapterException(resp.code, "下载关键帧图片失败 HTTP ${resp.code}", errBody)
                    }
                    val body = resp.body ?: throw AdapterException(resp.code, "关键帧图片下载响应为空")
                    if (tmpFile.outputStream().use { body.copyBounded(it, IMAGE_LIMIT) } == 0L) {
                        throw AdapterException(resp.code, "下载关键帧图片字节流为空")
                    }
                }
                publishImagePreservingPath(tmpFile, outputFile)
                return@withContext
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                val retryable = when (error) {
                    is ResponseTooLargeException -> false
                    is IOException -> true
                    is AdapterException -> error.httpCode == 408 || error.httpCode == 429 || error.httpCode in 500..599
                    else -> false
                }
                if (!retryable || attempt == retries) throw error
            } finally {
                tmpFile.delete()
            }
            val backoffMs = (retryAfterMs ?: (500L * (attempt + 1))).coerceIn(250L, 15_000L)
            delay(backoffMs)
        }
    }

    /**
     * Normalizes file extension without renaming [outputFile] (callers rely on the exact path, e.g.
     * `ComicGenerationPipeline` checks `generated.localFile == temp` and turnaround checks `staged`).
     * Only re-encodes when the byte format differs from the extension; matching formats are untouched.
     */
    private fun ensureImageMatchesPathExtension(file: File) {
        if (!file.isFile || file.length() == 0L) return
        val actualExt = comicImageExtension(file) ?: return
        val targetExt = when (file.extension.lowercase(Locale.ROOT)) {
            "jpg", "jpeg" -> "jpg"
            "webp" -> "webp"
            else -> "png"
        }
        if (actualExt == targetExt) return
        val stagedCopy = File(file.parentFile ?: keyframesDir, ".raw_${System.currentTimeMillis()}_${file.name}")
        try {
            file.copyTo(stagedCopy, overwrite = true)
            publishImagePreservingPath(stagedCopy, file)
        } finally {
            stagedCopy.delete()
        }
    }

    /**
     * Writes staged image into [outputFile] without changing its path or extension:
     * - Validates magic header + decodable dimensions so HTML error pages never overwrite existing images.
     * - If the source bytes already match [outputFile]'s extension, atomically moves the raw bytes untouched
     *   (no lossy Bitmap round-trip, no size inflation).
     * - Otherwise encodes to the format matching [outputFile]'s extension (.png/.jpg/.webp).
     */
    private fun publishImagePreservingPath(staged: File, outputFile: File) {
        val stagedExt = comicImageExtension(staged)
        if (stagedExt == null || !isValidDecodableImage(staged)) {
            throw AdapterException(200, "生图结果不是可解码的图片，未覆盖原图")
        }
        val targetExt = when (outputFile.extension.lowercase(Locale.ROOT)) {
            "jpg", "jpeg" -> "jpg"
            "webp" -> "webp"
            else -> "png"
        }
        outputFile.parentFile?.mkdirs()
        if (stagedExt == targetExt) {
            moveFileAtomically(staged, outputFile)
            return
        }
        if (!convertImageToFormat(staged, outputFile, targetExt)) {
            throw AdapterException(200, "生图结果无法转换为 ${targetExt.uppercase(Locale.ROOT)}")
        }
    }

    private fun comicImageExtension(file: File): String? =
        runCatching { com.huangguo.drama.comic.ComicExporter.imageExtension(file) }.getOrNull()

    private fun isValidDecodableImage(file: File): Boolean {
        // Android BitmapFactory is not available on JVM unit tests (stubbed SDK), so probe it in
        // isolation and always fall back to the platform-agnostic ComicExporter decoder.
        val androidDecodable = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            opts.outWidth > 0 && opts.outHeight > 0
        }.getOrDefault(false)
        if (androidDecodable) return true
        return runCatching { com.huangguo.drama.comic.ComicExporter.isDecodableImage(file) }.getOrDefault(false)
    }

    private fun convertImageToFormat(input: File, output: File, ext: String): Boolean {
        if (ext == "png") {
            return runCatching { ComicRegionMaskCompositor.convertToPng(input, output) }.getOrDefault(false)
        }
        val compressFormat = when (ext) {
            "jpg" -> Bitmap.CompressFormat.JPEG
            "webp" -> if (android.os.Build.VERSION.SDK_INT >= 30) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            else -> Bitmap.CompressFormat.PNG
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(input.absolutePath, bounds) }
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val pixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
            if (bounds.outWidth > 8192 || bounds.outHeight > 8192 || pixels > 16_000_000L) return false
        }
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bitmap = runCatching { BitmapFactory.decodeFile(input.absolutePath, opts) }.getOrNull()
        if (bitmap != null) {
            try {
                output.parentFile?.mkdirs()
                val tmp = File(output.parentFile ?: keyframesDir, ".conv_${System.currentTimeMillis()}_${output.name}.tmp")
                try {
                    val ok = tmp.outputStream().use { fos -> bitmap.compress(compressFormat, 95, fos) }
                    if (!ok) return false
                    moveFileAtomically(tmp, output)
                    return true
                } finally {
                    tmp.delete()
                }
            } finally {
                bitmap.recycle()
            }
        }
        // JVM unit-test fallback when Android Bitmap decoding is unavailable (stubbed SDK).
        return runCatching {
            val imageIo = Class.forName("javax.imageio.ImageIO")
            val read = imageIo.getMethod("read", File::class.java)
            val img = read.invoke(null, input) ?: return@runCatching false
            output.parentFile?.mkdirs()
            val write = imageIo.getMethod("write", Class.forName("java.awt.image.RenderedImage"), String::class.java, File::class.java)
            val formatName = if (ext == "jpg") "JPEG" else ext.uppercase(Locale.ROOT)
            (write.invoke(null, img, formatName, output) as? Boolean) == true
        }.getOrDefault(false)
    }

    private suspend fun renderLocalKeyframe(
        outputFile: File,
        prompt: String,
        shotLabel: String,
        accentColor: Long,
        secondaryColor: Long,
        isLandscape: Boolean = false,
        isSquare: Boolean = false
    ) = withContext(Dispatchers.Default) {
        val width = if (isLandscape) LOCAL_LANDSCAPE_WIDTH else LOCAL_WIDTH
        val height = if (isSquare) width else if (isLandscape) LOCAL_LANDSCAPE_HEIGHT else LOCAL_HEIGHT
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val accentInt = accentColor.toInt()
            val secondaryInt = secondaryColor.toInt()

            // Deep cinematic vertical gradient backdrop
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(
                        Color.rgb(12, 14, 22),
                        blendColors(Color.rgb(18, 22, 34), secondaryInt, 0.28f),
                        blendColors(Color.rgb(10, 12, 18), accentInt, 0.22f)
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            // Key light radial glow
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    width * 0.72f,
                    height * 0.26f,
                    width * 0.75f,
                    intArrayOf(withAlpha(accentInt, 130), withAlpha(secondaryInt, 55), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), glowPaint)

            // Rim light at lower-left
            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    width * 0.2f,
                    height * 0.78f,
                    width * 0.65f,
                    intArrayOf(withAlpha(secondaryInt, 110), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), rimPaint)

            // Cinematic letterbox / rule-of-thirds framing lines
            val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(42, 255, 255, 255)
                strokeWidth = 1.5f
                style = Paint.Style.STROKE
            }
            canvas.drawRect(28f, 36f, width - 28f, height - 36f, guidePaint)
            canvas.drawLine(28f, height / 3f, width - 28f, height / 3f, guidePaint)
            canvas.drawLine(28f, height * 2f / 3f, width - 28f, height * 2f / 3f, guidePaint)

            // Top studio badge
            val badgeRect = RectF(44f, 64f, 248f, 108f)
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(accentInt, 225)
            }
            canvas.drawRoundRect(badgeRect, 14f, 14f, badgePaint)

            val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(16, 16, 20)
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("STORYBOARD KEYFRAME", 60f, 93f, badgeTextPaint)

            // Episode / shot title
            val titleText = shotLabel.trim().ifBlank { "未命名分镜" }
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 36f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val titleLayout = StaticLayout.Builder
                .obtain(titleText, 0, titleText.length, titlePaint, width - 96)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(3)
                .build()
            canvas.save()
            canvas.translate(48f, 152f)
            titleLayout.draw(canvas)
            canvas.restore()

            // Accent divider bar
            val accentBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    48f, 0f, 260f, 0f,
                    accentInt, secondaryInt,
                    Shader.TileMode.CLAMP
                )
            }
            val dividerTop = 152f + titleLayout.height + 24f
            canvas.drawRoundRect(RectF(48f, dividerTop, 220f, dividerTop + 6f), 3f, 3f, accentBarPaint)

            // Prompt summary card at lower half
            val cardBottomMargin = if (isLandscape) 40f else 84f
            val cardRect = RectF(40f, height * 0.54f, width - 40f, height - cardBottomMargin)
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(175, 14, 16, 24)
            }
            canvas.drawRoundRect(cardRect, 20f, 20f, cardPaint)
            val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(accentInt, 120)
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            canvas.drawRoundRect(cardRect, 20f, 20f, cardStrokePaint)

            val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentInt
                textSize = 18f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("画面提示词摘要", 64f, cardRect.top + 42f, labelPaint)

            val summary = prompt.trim().ifBlank { "漫画单格插画" }.take(180)
            val promptPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(232, 236, 244)
                textSize = 23f
            }
            val promptLayout = StaticLayout.Builder
                .obtain(summary, 0, summary.length, promptPaint, (cardRect.width() - 48f).toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(6f, 1.1f)
                .setMaxLines(if (isLandscape) 5 else 9)
                .build()
            canvas.save()
            canvas.translate(64f, cardRect.top + 64f)
            promptLayout.draw(canvas)
            canvas.restore()

            outputFile.parentFile?.mkdirs()
            val tmpFile = File.createTempFile(".image_", ".tmp", outputFile.parentFile ?: keyframesDir)
            try {
                FileOutputStream(tmpFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
                    fos.flush()
                }
                moveFileAtomically(tmpFile, outputFile)
            } catch (ce: CancellationException) {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
                throw ce
            } catch (t: Throwable) {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
                throw t
            }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun renderLocalTurnaroundSheet(
        outputFile: File,
        character: CharacterAsset,
        projectStyle: String,
        storyBibleNotes: String
    ) = withContext(Dispatchers.Default) {
        val width = TURNAROUND_WIDTH
        val height = TURNAROUND_HEIGHT
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val portraitThumb = decodeLocalPortraitThumbnail(character)
        try {
            val canvas = Canvas(bitmap)
            val accentInt = character.accentColor.toInt()

            // Neutral professional studio gray backdrop
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    intArrayOf(
                        Color.rgb(54, 57, 63),
                        Color.rgb(44, 47, 52),
                        Color.rgb(34, 37, 42)
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            // Top studio header bar
            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(28, 30, 35)
            }
            canvas.drawRect(0f, 0f, width.toFloat(), 84f, headerPaint)
            val headerAccentLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(accentInt, 210)
            }
            canvas.drawRect(0f, 81f, width.toFloat(), 84f, headerAccentLine)

            val badgeRect = RectF(28f, 20f, 292f, 64f)
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(accentInt, 230)
            }
            canvas.drawRoundRect(badgeRect, 10f, 10f, badgePaint)
            val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(18, 20, 24)
                textSize = 16f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("TURNAROUND · 4-VIEW", 46f, 48f, badgeTextPaint)

            val displayName = character.name.trim().ifBlank { "未命名角色" }
            val roleSuffix = character.roleTag.trim().takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
            val headerTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 26f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("$displayName$roleSuffix", 314f, 52f, headerTitlePaint)

            val outfitStateText = character.outfitState.trim().ifBlank { "标准定妆状态" }
            val outfitPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(212, 218, 228)
                textSize = 17f
            }
            val outfitLabel = "着装状态：${outfitStateText.take(28)}"
            val outfitWidth = outfitPaint.measureText(outfitLabel)
            canvas.drawText(outfitLabel, (width - 28f - outfitWidth).coerceAtLeast(660f), 50f, outfitPaint)

            // 4 equal studio view cards: Front / 3/4 / Side / Back
            val panelLabels = listOf(
                "正面" to "FRONT VIEW",
                "3/4侧" to "THREE-QUARTER VIEW",
                "侧面" to "SIDE PROFILE VIEW",
                "背面" to "BACK VIEW"
            )
            val marginX = 28f
            val gap = 16f
            val cardWidth = (width - marginX * 2f - gap * 3f) / 4f
            val cardTop = 102f
            val cardBottom = 556f

            val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(66, 70, 77)
            }
            val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(104, 110, 120)
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            val cardHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(42, 45, 51)
            }
            val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(46, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = 1.2f
            }
            val silhouettePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(86, 91, 99)
            }
            val cnLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val enLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(accentInt, 235)
                textSize = 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            panelLabels.forEachIndexed { index, (cnTitle, enTitle) ->
                val left = marginX + index * (cardWidth + gap)
                val right = left + cardWidth
                val cardRect = RectF(left, cardTop, right, cardBottom)
                canvas.drawRoundRect(cardRect, 14f, 14f, cardBgPaint)

                // Top view label strip inside card
                val labelStripRect = RectF(left, cardTop, right, cardTop + 56f)
                canvas.drawRoundRect(labelStripRect, 14f, 14f, cardHeaderPaint)
                canvas.drawText(cnTitle, left + 16f, cardTop + 26f, cnLabelPaint)
                canvas.drawText(enTitle, left + 16f, cardTop + 46f, enLabelPaint)

                // Studio portrait stage inside card
                val stageRect = RectF(left + 14f, cardTop + 68f, right - 14f, cardBottom - 16f)
                canvas.drawRect(stageRect, guidePaint)

                if (index == 0 && portraitThumb != null) {
                    val srcRect = computeCenterCropRect(
                        portraitThumb.width,
                        portraitThumb.height,
                        stageRect.width(),
                        stageRect.height()
                    )
                    canvas.drawBitmap(portraitThumb, srcRect, stageRect, null)
                } else {
                    // Subtle studio framing crosshair & silhouette guide
                    val cx = stageRect.centerX()
                    val headCy = stageRect.top + stageRect.height() * 0.28f
                    val headRadius = stageRect.width() * 0.19f
                    canvas.drawLine(cx, stageRect.top + 12f, cx, stageRect.bottom - 12f, guidePaint)
                    canvas.drawCircle(cx, headCy, headRadius, silhouettePaint)
                    val torsoRect = RectF(
                        cx - stageRect.width() * 0.30f,
                        headCy + headRadius + 14f,
                        cx + stageRect.width() * 0.30f,
                        stageRect.bottom - 22f
                    )
                    canvas.drawRoundRect(torsoRect, 28f, 28f, silhouettePaint)
                }

                canvas.drawRoundRect(cardRect, 14f, 14f, cardBorderPaint)
            }

            // Bottom appearance / wardrobe / Story Bible summary strip
            val footerRect = RectF(28f, 572f, width - 28f, height - 22f)
            val footerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(30, 33, 38)
            }
            canvas.drawRoundRect(footerRect, 14f, 14f, footerBgPaint)
            canvas.drawRoundRect(footerRect, 14f, 14f, cardBorderPaint)

            val summaryText = buildString {
                append("外貌锁定：")
                append(character.appearancePrompt.trim().ifBlank { "统一五官比例与发型轮廓" }.take(90))
                append("  |  服饰与着装：")
                append(character.wardrobePrompt.trim().ifBlank { "角色标准定妆服饰" }.take(60))
                if (character.outfitState.isNotBlank()) {
                    append("（").append(character.outfitState.trim().take(36)).append("）")
                }
                if (projectStyle.isNotBlank()) {
                    append("  |  画风：").append(projectStyle.trim().take(48))
                }
                val bible = storyBibleNotes.replace(Regex("\\s+"), " ").trim()
                if (bible.isNotEmpty()) {
                    append("  |  设定：").append(bible.take(64))
                }
            }
            val footerTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(224, 229, 238)
                textSize = 18f
            }
            val footerLayout = StaticLayout.Builder
                .obtain(summaryText, 0, summaryText.length, footerTextPaint, (footerRect.width() - 36f).toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(4f, 1.1f)
                .setMaxLines(4)
                .build()
            canvas.save()
            canvas.translate(footerRect.left + 18f, footerRect.top + 18f)
            footerLayout.draw(canvas)
            canvas.restore()

            outputFile.parentFile?.mkdirs()
            val tmpFile = File.createTempFile(".image_", ".tmp", outputFile.parentFile ?: keyframesDir)
            try {
                FileOutputStream(tmpFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
                    fos.flush()
                }
                moveFileAtomically(tmpFile, outputFile)
            } catch (ce: CancellationException) {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
                throw ce
            } catch (t: Throwable) {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
                throw t
            }
        } finally {
            portraitThumb?.recycle()
            bitmap.recycle()
        }
    }

    private fun decodeLocalPortraitThumbnail(character: CharacterAsset): Bitmap? {
        val candidates = buildList {
            val rawRef = character.referenceImageUrl.trim()
            if (rawRef.isNotEmpty() &&
                !rawRef.startsWith("http://", ignoreCase = true) &&
                !rawRef.startsWith("https://", ignoreCase = true)
            ) {
                add(File(rawRef))
            }
            if (character.id.isNotBlank()) {
                add(File(keyframesDir, "char_${character.id.trim()}.png"))
            }
        }
        val existingFile = candidates.firstOrNull { it.exists() && it.isFile && it.length() > 0L } ?: return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(existingFile.absolutePath, bounds)
            val sampleSize = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                var s = 1
                while (bounds.outWidth / s > 640 || bounds.outHeight / s > 640) {
                    s *= 2
                }
                s
            } else {
                1
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(existingFile.absolutePath, opts)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun computeCenterCropRect(srcW: Int, srcH: Int, dstW: Float, dstH: Float): Rect {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0f || dstH <= 0f) {
            return Rect(0, 0, srcW.coerceAtLeast(1), srcH.coerceAtLeast(1))
        }
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        val dstAspect = dstW / dstH
        return if (srcAspect > dstAspect) {
            val cropW = (srcH * dstAspect).toInt().coerceIn(1, srcW)
            val left = (srcW - cropW) / 2
            Rect(left, 0, left + cropW, srcH)
        } else {
            val cropH = (srcW / dstAspect).toInt().coerceIn(1, srcH)
            val top = (srcH - cropH) / 2
            Rect(0, top, srcW, top + cropH)
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun blendColors(base: Int, overlay: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val r = (Color.red(base) * (1f - t) + Color.red(overlay) * t).toInt()
        val g = (Color.green(base) * (1f - t) + Color.green(overlay) * t).toInt()
        val b = (Color.blue(base) * (1f - t) + Color.blue(overlay) * t).toInt()
        return Color.rgb(r, g, b)
    }

    companion object {
        private const val DEFAULT_IMAGE_SIZE = "1280x720"
        private const val LEGACY_PORTRAIT_IMAGE_SIZE = "720x1280"
        private const val LOCAL_WIDTH = 544
        private const val LOCAL_HEIGHT = 960
        private const val LOCAL_LANDSCAPE_WIDTH = 960
        private const val LOCAL_LANDSCAPE_HEIGHT = 544
        private const val TURNAROUND_WIDTH = 1280
        private const val TURNAROUND_HEIGHT = 720
        private const val MAX_TURNAROUND_STORY_BIBLE_CHARS = 180
        private const val DASH_POLL_INTERVAL_MS = 1500L
        private const val MAX_DASH_POLL_ATTEMPTS = 45
        private const val MAX_RATE_LIMIT_RETRIES = 6
        private const val MAX_DASH_POLL_TRANSIENT_RETRIES = 3
    }
}

class ImageHostUploader(
    private val httpClient: OkHttpClient,
    private val circuitBreaker: ProviderCircuitBreaker? = ProviderCircuitBreaker.shared
) {
    // Only the built-in public host guarantees 24h retention. No credentials or signed URLs in this cache.
    private data class PublicUpload(val digest: String, val name: String, val mediaType: String)
    private data class CachedUpload(val url: String, val createdNanos: Long)
    private val publicUploads = object : LinkedHashMap<PublicUpload, CachedUpload>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PublicUpload, CachedUpload>?) =
            size > MAX_UPLOAD_CACHE_ENTRIES
    }
    private val uploadLocks = Array(64) { Mutex() }

    suspend fun uploadImage(config: ImageHostConfig, imageFile: File): String {
        return uploadFile(config, imageFile, imageUploadMime(imageFile))
    }

    suspend fun uploadFile(
        config: ImageHostConfig,
        file: File,
        mimeType: String = "application/octet-stream"
    ): String = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile) {
            throw AdapterException(0, "待上传文件不存在: ${file.absolutePath}")
        }

        val mediaType = mimeType.trim().toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
        when (config.mode) {
            ImageHostMode.PRESIGNED_PUT -> uploadViaPresignedPut(config, file, mediaType)
            ImageHostMode.CUSTOM_MULTIPART -> uploadViaCustomMultipart(config, file, mediaType)
            ImageHostMode.LITTERBOX_FREE -> {
                val endpoint = config.uploadUrl.trim().ifEmpty { DEFAULT_LITTERBOX_UPLOAD_URL }
                if (endpoint != DEFAULT_LITTERBOX_UPLOAD_URL || config.apiKey.isNotBlank()) {
                    return@withContext uploadToLitterbox(config, file, mediaType)
                }
                val key = PublicUpload(ComicPublishManifest.sha256Hex(file), file.name, mediaType.toString())
                val lock = uploadLocks[Math.floorMod(key.hashCode(), uploadLocks.size)]
                lock.withLock {
                    val cached = synchronized(publicUploads) { publicUploads[key] }
                    if (cached != null && System.nanoTime() - cached.createdNanos < PUBLIC_UPLOAD_TTL_NANOS) {
                        return@withLock cached.url
                    }
                    val url = uploadToLitterbox(config, file, mediaType)
                    // The request body streams from disk. Do not cache a file that changed during upload.
                    check(ComicPublishManifest.sha256Hex(file) == key.digest) { "上传期间文件已变更，请重试" }
                    synchronized(publicUploads) { publicUploads[key] = CachedUpload(url, System.nanoTime()) }
                    url
                }
            }
        }
    }

    private suspend fun uploadToLitterbox(
        config: ImageHostConfig,
        file: File,
        mediaType: okhttp3.MediaType
    ): String {
        val uploadUrl = config.uploadUrl.trim().ifBlank { DEFAULT_LITTERBOX_UPLOAD_URL }
        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("reqtype", "fileupload")
            .addFormDataPart("time", "24h")
            .addFormDataPart(
                "fileToUpload",
                file.name,
                file.asRequestBody(mediaType)
            )
            .build()

        val request = try {
            Request.Builder()
                .url(uploadUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")
                .header("Accept", "text/plain, */*;q=0.8")
                .post(multipartBody)
                .build()
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "图床上传地址无效: ${redactSensitiveText(e.message ?: uploadUrl)}")
        }

        return executeUploadCall(request, config.apiKey, uploadProviderId(uploadUrl)) { resp, raw ->
            if (!resp.isSuccessful) {
                val hint = if (resp.code == 403) "（可在「导演与模型分工 → 绘图模型」开启「参考图直传 /images/edits」或更换自定义图床）" else ""
                throw AdapterException(
                    resp.code,
                    "免配置图床上传失败 HTTP ${resp.code}$hint: ${redactSensitiveText(raw).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            val publicUrl = raw.trim()
            if (publicUrl.isBlank()) {
                throw AdapterException(resp.code, "免配置图床返回空响应", raw)
            }
            if (!isValidHttpUrl(publicUrl)) {
                throw AdapterException(
                    resp.code,
                    "免配置图床返回非法 URL: ${redactSensitiveText(raw).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            publicUrl
        }
    }

    private suspend fun uploadViaPresignedPut(
        config: ImageHostConfig,
        file: File,
        mediaType: okhttp3.MediaType
    ): String {
        val uploadUrl = config.uploadUrl.trim()
        if (uploadUrl.isBlank()) {
            throw AdapterException(0, "图床上传地址未配置")
        }

        val overrideUrl = config.publicUrlOverride.trim()
        if (overrideUrl.isNotBlank() && !isValidHttpUrl(overrideUrl)) {
            throw AdapterException(0, "图床公网访问地址覆盖项无效: ${overrideUrl.take(240)}")
        }

        val request = try {
            Request.Builder()
                .url(uploadUrl)
                .put(file.asRequestBody(mediaType))
                .header("Content-Type", mediaType.toString())
                .build()
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "图床上传地址无效")
        }

        return executeUploadCall(request, "", uploadProviderId(uploadUrl)) { resp, raw ->
            if (!resp.isSuccessful) {
                throw AdapterException(
                    resp.code,
                    "预签名直传失败 HTTP ${resp.code}: ${redactSensitiveText(raw).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            val fallbackPublicUrl = uploadUrl.substringBefore("?")
            if (overrideUrl.isBlank() && !isValidHttpUrl(fallbackPublicUrl)) {
                throw AdapterException(
                    resp.code,
                    "预签名直传公网地址无效: ${fallbackPublicUrl.take(240)}"
                )
            }
            overrideUrl.ifBlank { fallbackPublicUrl }
        }
    }

    private suspend fun uploadViaCustomMultipart(
        config: ImageHostConfig,
        file: File,
        mediaType: okhttp3.MediaType
    ): String {
        val uploadUrl = config.uploadUrl.trim()
        if (uploadUrl.isBlank()) {
            throw AdapterException(0, "图床上传地址未配置")
        }

        val fieldName = config.formFieldName.trim().ifBlank { "file" }
        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                fieldName,
                file.name,
                file.asRequestBody(mediaType)
            )
            .build()

        val request = try {
            val builder = Request.Builder()
                .url(uploadUrl)
                .post(multipartBody)
            if (config.apiKey.isNotBlank() && config.authHeaderName.isNotBlank()) {
                builder.header(
                    config.authHeaderName.trim(),
                    "${config.authValuePrefix}${config.apiKey.trim()}"
                )
            }
            builder.build()
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "图床上传地址无效（或鉴权头非法）")
        }

        return executeUploadCall(request, config.apiKey, uploadProviderId(uploadUrl)) { resp, raw ->
            if (!resp.isSuccessful) {
                throw AdapterException(
                    resp.code,
                    "图床上传失败 HTTP ${resp.code}: ${redactSensitiveText(raw).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            if (raw.isBlank()) {
                throw AdapterException(resp.code, "图床上传返回空响应", raw)
            }
            val parsed = JsonPathExtractor.parseOrNull(raw)
            if (parsed !is JsonObject && parsed !is JsonArray) {
                throw AdapterException(
                    resp.code,
                    "图床上传返回非 JSON 响应: ${redactSensitiveText(raw).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            val jsonPath = config.responseUrlJsonPath.trim().ifBlank { "data.url" }
            val publicUrl = JsonPathExtractor.extractString(parsed, jsonPath).trim()
            if (publicUrl.isBlank()) {
                throw AdapterException(
                    resp.code,
                    "图床响应未能按路径 '$jsonPath' 提取公网 URL",
                    raw
                )
            }
            if (!isValidHttpUrl(publicUrl)) {
                throw AdapterException(
                    resp.code,
                    "图床响应返回的公网 URL 非法: ${redactSensitiveText(publicUrl).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            publicUrl
        }
    }

    private val uploadClient = httpClient.newBuilder().sameOriginRedirects().build()

    private fun uploadProviderId(uploadUrl: String): String {
        val host = uploadUrl.trim().toHttpUrlOrNull()?.host?.trim()?.lowercase(Locale.ROOT)
        return if (host.isNullOrBlank()) "image_host:unknown" else "image_host:$host"
    }

    /**
     * 图床上传按主机记录请求健康状态，并对限流/网关类瞬时错误做有界重试。
     * 诊断记录保留最终请求结果，不以历史失败阻止后续上传。
     */
    private suspend fun executeUploadCall(
        request: Request,
        apiKey: String,
        providerId: String,
        onResponse: (okhttp3.Response, String) -> String
    ): String {
        val breaker = circuitBreaker
        var transientFailures = 0
        while (true) {
            coroutineContext.ensureActive()
            val permit = if (breaker != null) {
                breaker.tryAcquireRequest(providerId)
            } else {
                null
            }
            var success = false
            var fatalReason: String? = null
            var retryAfterMs: Long? = null
            try {
                var retryAfterHeader: String? = null
                val publicUrl = withRedactedErrors(apiKey) {
                    uploadClient.newCall(request).readCancellable { resp ->
                        val raw = resp.body?.boundedText().orEmpty()
                        if (isRetryableUploadStatus(resp.code) && transientFailures < MAX_UPLOAD_RETRIES) {
                            retryAfterHeader = resp.header("Retry-After")
                            null
                        } else {
                            onResponse(resp, raw)
                        }
                    }
                }
                if (publicUrl != null) {
                    success = true
                    return publicUrl
                }
                retryAfterMs = HttpAdapterSupport.parseRetryAfterMs(retryAfterHeader)
            } catch (ce: CancellationException) {
                throw ce
            } catch (be: BudgetExceededException) {
                // 预算拦截与图床健康无关，不记入熔断。
                throw be
            } catch (ae: AdapterException) {
                fatalReason = if (breaker?.isFatalCircuitFailure(ae.httpCode, ae.message) == true) ae.message else null
                throw ae
            } catch (io: IOException) {
                if (transientFailures >= MAX_UPLOAD_RETRIES) {
                    fatalReason = if (breaker?.isFatalCircuitFailure(null, io.message) == true) io.message else null
                    throw io
                }
                retryAfterMs = null
            } catch (e: Exception) {
                fatalReason = if (breaker?.isFatalCircuitFailure(null, e.message) == true) e.message else null
                throw e
            } finally {
                if (breaker != null && permit != null) {
                    breaker.finishRequest(permit, success, fatalReason)
                }
            }
            transientFailures++
            delay(uploadBackoffMs(retryAfterMs, transientFailures - 1))
        }
    }

    companion object {
        private const val MAX_UPLOAD_CACHE_ENTRIES = 256
        private const val PUBLIC_UPLOAD_TTL_NANOS = 12L * 60 * 60 * 1_000_000_000
        const val DEFAULT_LITTERBOX_UPLOAD_URL =
            "https://litterbox.catbox.moe/resources/internals/api.php"
        private const val MAX_UPLOAD_RETRIES = 2
    }
}

private fun isValidHttpUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isBlank() || trimmed.any { it.isWhitespace() }) return false
    val parsed = trimmed.toHttpUrlOrNull() ?: return false
    return (parsed.scheme == "http" || parsed.scheme == "https") && parsed.host.isNotBlank()
}
