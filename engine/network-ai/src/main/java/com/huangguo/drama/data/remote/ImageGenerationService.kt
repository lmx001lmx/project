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

internal fun imageUploadMime(imageFile: File): String =
    when (com.huangguo.drama.comic.ComicExporter.imageExtension(imageFile) ?: imageFile.extension.lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "image/png"
    }

/**
 * 一次逻辑生图操作内可用的额外付费提交次数。
 * 模型层统一控制重试；绝不靠删除用户参考图后再提交来尝试兼容。
 */
class PaidRetryBudget(private var remaining: Int) {
    private var protocolFallbackConsumed = false

    fun tryConsume(): Boolean {
        if (remaining <= 0) return false
        remaining -= 1
        return true
    }

    /** 允许一次无计费语义的协议兼容回退（如 404/405 缺少原生 mask 端点），不受 maxRetries == 0 阻塞。 */
    fun tryConsumeProtocolFallback(): Boolean {
        if (protocolFallbackConsumed) return false
        protocolFallbackConsumed = true
        return true
    }
}

internal fun isRetryableProviderStatus(code: Int): Boolean = code == 429 || code == 503

internal val missingEditEndpoint = Regex(
    "unknown (endpoint|route)|(?:endpoint|route) (?:not found|unsupported)|cannot post .*/images/edits|404 page not found|接口不存在",
    RegexOption.IGNORE_CASE
)
fun isImageModerationRefusal(message: String): Boolean =
    isModerationRefusalMessage(message)

/** 轮询是免费的 GET：只有限流与网关/服务端错误值得再试，其余状态码必须立刻暴露。 */
internal fun isTransientPollStatus(code: Int): Boolean = code == 429 || code in 500..599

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
suspend fun postImageSubmissionWithRetry(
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
        val routeBucketKey = config.rpmBucketKey.ifBlank {
            val modelSuffix = config.modelName.trim().lowercase(java.util.Locale.ROOT).takeIf { it.isNotEmpty() }
            if (modelSuffix != null) "${config.providerType.id}:$modelSuffix" else config.providerType.id
        }
        limiter.acquire(routeBucketKey, config.rpmLimit)
        val resp = try {
            circuitBreaker.withProviderRequest(routeBucketKey, support, block)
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

internal fun uploadBackoffMs(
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
    val support: HttpAdapterSupport,
    val keyframesDir: File,
    val circuitBreaker: ProviderCircuitBreaker? = null
) {
    val comfyClient = ComfyUiImageClient(support, circuitBreaker)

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
            cloudSafetyTier = if (isNlOpenAi && !isAgnesImageModel(config.modelName, effectiveFamily)) cloudCtx?.cloudSafetyTier else null,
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
                            } else if (!isAgnesImageModel(effectiveConfig.modelName, effectiveFamily)) {
                                turnaroundCloudCtx?.cloudSafetyTier?.sanitizeCloudVisualPrompt(prompt) ?: prompt
                            } else {
                                prompt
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

    internal fun isSquareOrPortraitSize(size: String): Boolean {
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
        val usesTierWithRatio = (config.usesMagpie() || config.isAgnesImage()) &&
            rawSize.endsWith("K", true) && ratioTrimmed.isNotBlank()
        val shouldSizeForAspect = comicStaging || usesTierWithRatio
        if (config.providerType == ImageProviderType.OPENAI_COMPAT && !isDefaultOrBlank && shouldSizeForAspect) {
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
    internal var comicStaging = false
    fun forComicStaging(directory: File) = ImageGenerationService(support, directory, circuitBreaker).also { it.comicStaging = true }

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
        controlNetImagePath: String? = null,
        retryBudget: PaidRetryBudget? = null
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
                    val isAgnes = isAgnesImageModel(effectiveConfig.modelName, effectiveFamily)
                    val shouldCompact = cloudCtxSafe?.compactPromptForNl == true ||
                        isAgnes ||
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
                    } else if (cloudCtxSafe?.cloudSafetyTier != null && !isAgnesImageModel(effectiveConfig.modelName, effectiveFamily)) {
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
                        budget = retryBudget ?: PaidRetryBudget(effectiveConfig.effectiveMaxRetries()),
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
                    negativePrompt = negativePrompt,
                    budget = retryBudget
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
        val editCloudCtx = coroutineContext[CloudImagePanelContext]
        val editFamily = editCloudCtx?.modelFamily?.takeIf { it != ImageModelFamily.AUTO }
            ?: config.modelFamily
        val familyConfig = if (editFamily == config.modelFamily) config else config.copy(modelFamily = editFamily)
        val outputFile = keyframeOutputFile(outputName, familyConfig)
        val effectiveSize = resolveEffectiveSize(familyConfig, aspectRatio)
        val effectiveConfig = if (effectiveSize == familyConfig.size) familyConfig else familyConfig.copy(size = effectiveSize)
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
        val combinedPrompt = if (effectiveConfig.providerType == ImageProviderType.COMFYUI) {
            compactedInstruction
        } else {
            buildString {
                append(editPrefix)
                append(compactedInstruction)
                append(editKeepSuffix)
                append(negativeSuffix)
            }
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
                            negativePrompt = negativePrompt,
                            budget = budget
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
                effectiveConfig.usesReferenceMask() -> if (effectiveConfig.isAgnesImage()) "Agnes 使用参考蒙版引导重绘" else "Magpie 使用参考蒙版引导重绘"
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

        val baseRefs = buildList {
            add(originalRef)
            maskReferenceUrl?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
        }.distinct()
        val extraRefs = referenceImageUrls.map(String::trim).filter { it.isNotEmpty() && it !in baseRefs }.distinct()
        val cappedExtraRefs = if (effectiveConfig.isAgnesImage()) {
            val remaining = (effectiveConfig.effectiveReferenceLimit() - baseRefs.size).coerceAtLeast(0)
            extraRefs.take(remaining)
        } else {
            extraRefs
        }
        val refs = baseRefs + cappedExtraRefs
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
            negativePrompt = negativePrompt,
            retryBudget = budget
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

    companion object {
        internal const val DEFAULT_IMAGE_SIZE = "1280x720"
        internal const val LEGACY_PORTRAIT_IMAGE_SIZE = "720x1280"
        internal const val LOCAL_WIDTH = 544
        internal const val LOCAL_HEIGHT = 960
        internal const val LOCAL_LANDSCAPE_WIDTH = 960
        internal const val LOCAL_LANDSCAPE_HEIGHT = 544
        internal const val TURNAROUND_WIDTH = 1280
        internal const val TURNAROUND_HEIGHT = 720
        internal const val MAX_TURNAROUND_STORY_BIBLE_CHARS = 180
        internal const val DASH_POLL_INTERVAL_MS = 1500L
        internal const val MAX_DASH_POLL_ATTEMPTS = 45
        internal const val MAX_RATE_LIMIT_RETRIES = 6
        internal const val MAX_DASH_POLL_TRANSIENT_RETRIES = 3
    }
}
