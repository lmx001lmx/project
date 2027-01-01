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


import com.huangguo.drama.data.remote.ImageGenerationService.Companion.DEFAULT_IMAGE_SIZE
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.LEGACY_PORTRAIT_IMAGE_SIZE
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.LOCAL_WIDTH
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.LOCAL_HEIGHT
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.LOCAL_LANDSCAPE_WIDTH
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.LOCAL_LANDSCAPE_HEIGHT
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.TURNAROUND_WIDTH
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.TURNAROUND_HEIGHT
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.MAX_TURNAROUND_STORY_BIBLE_CHARS
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.DASH_POLL_INTERVAL_MS
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.MAX_DASH_POLL_ATTEMPTS
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.MAX_RATE_LIMIT_RETRIES
import com.huangguo.drama.data.remote.ImageGenerationService.Companion.MAX_DASH_POLL_TRANSIENT_RETRIES

internal fun openAiImagesEndpoint(normalizedBase: String, leaf: String): String {
    val cleanBase = normalizedBase.trimEnd('/')
    val strippedSuffixes = listOf("/images/generations", "/images/edits", "/chat/completions", "/responses")
    val matched = strippedSuffixes.firstOrNull { cleanBase.endsWith(it, ignoreCase = true) }
    val root = if (matched != null) cleanBase.dropLast(matched.length).trimEnd('/') else cleanBase
    return "$root/images/$leaf"
}

/** JSON, edits and mask edits use the same bounded reader, retry budget and validation. */
internal suspend fun ImageGenerationService.submitImage(
    config: ImageModelConfig, leaf: String, body: RequestBody, outputFile: File,
    budget: PaidRetryBudget, referenceCount: Int, submittedSeed: Long?, nativeMask: Boolean = false,
    reportedSize: String = config.size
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
            reportedSize, referenceCount, submittedSeed, leaf, nativeMask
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
            if (shouldFallbackMissingNativeMask(resp, config, nativeMask, budget)) {
                coroutineContext[ModelSubmission]?.prepareRetry()
                throw MaskEditUnsupportedException(reason)
            }
            val detail = if (leaf == "edits" && !nativeMask) "参考图直传 /images/edits 被拒绝：$reason" else reason
            throw AdapterException(resp.code, detail, resp.body, retryAfterMs = resp.retryAfterMs)
        }
        coroutineContext.ensureActive()
        val url = reader.resolve(resp, outputFile)
        if (url.isNotBlank()) downloadImageToFile(url, outputFile, config.effectiveMaxRetries())
        ensureImageMatchesPathExtension(outputFile)
        GeneratedKeyframeResult(localFile = outputFile, remoteUrl = url, usedRemote = true)
    } finally {
        staged.delete()
    }
}

// Only a confirmed missing endpoint can switch protocols. Direct upload would use edits again.
private fun shouldFallbackMissingNativeMask(
    resp: HttpCallResult,
    config: ImageModelConfig,
    nativeMask: Boolean,
    budget: PaidRetryBudget
): Boolean {
    if (!nativeMask || config.usesLocalAssetUpload() || isImageModerationRefusal(resp.body)) return false
    val unsupported = resp.code == 405 || (resp.code == 404 && missingEditEndpoint.containsMatchIn(resp.body))
    return unsupported && budget.tryConsumeProtocolFallback()
}

internal suspend fun ImageGenerationService.generateViaOpenAiCompatEdit(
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

private suspend fun ImageGenerationService.uploadImageEdit(
    config: ImageModelConfig, prompt: String, outputFile: File, paths: List<String>,
    budget: PaidRetryBudget, mask: File? = null, seed: Long? = null,
    cropHeadOnlyPaths: Set<String> = emptySet(), aspectRatio: String? = null
): GeneratedKeyframeResult = withContext(Dispatchers.IO) {
    val isNlModel = isNaturalLanguageCloudModel(config.modelName, config.modelFamily)
    val trimmedPaths = paths.map(String::trim)
    val dedupedPaths = if (isNlModel) trimmedPaths.filter(String::isNotEmpty).distinct() else paths
    val maxRefCap = config.effectiveReferenceLimit()
    val shouldCapNaturalLanguageRefs = mask == null && isNlModel && maxRefCap > 0 && dedupedPaths.size > maxRefCap
    val effectivePaths = if (shouldCapNaturalLanguageRefs) {
        dedupedPaths.take(maxRefCap)
    } else {
        dedupedPaths
    }
    val effectivePrompt = if (isNlModel && effectivePaths != trimmedPaths) {
        remapReferenceIndicesInPrompt(prompt, trimmedPaths, effectivePaths)
    } else {
        prompt
    }
    val downloads = mutableListOf<File>()
    try {
        val isAgnes25 = config.isAgnes25Flash()
        val effectiveSizeStr = config.size.ifBlank { DEFAULT_IMAGE_SIZE }
        val reportedSize = if (config.supportsAgnesRatioParam()) {
            "${resolveAgnesSizeTier(effectiveSizeStr)}@${resolveAgnesRatioParam(aspectRatio, effectiveSizeStr)}"
        } else {
            effectiveSizeStr
        }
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
        val normalizedCropHeadOnlyPaths = cropHeadOnlyPaths
            .map { it.trim().removePrefix("file://") }
            .filter { it.isNotEmpty() }
            .toSet()
        val field = if (effectivePaths.size > 1) "image[]" else "image"
        effectivePaths.forEachIndexed { index, path ->
            val rawFile = if (isValidHttpUrl(path)) {
                downloadComfyTempReference(path, ".openai_ref_").also { downloads += it }
            } else File(path.removePrefix("file://"))
            if (!rawFile.isFile || rawFile.length() == 0L) {
                throw AdapterException(0, "第 ${index + 1} 张参考图文件不存在或为空，无法直传 /images/edits")
            }
            val normalizedPath = path.trim().removePrefix("file://")
            val file = if (normalizedPath in normalizedCropHeadOnlyPaths && rawFile.isFile && rawFile.length() > 0L) {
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
            seed.takeUnless { omitSeed }, nativeMask = mask != null, reportedSize = reportedSize)
    } finally {
        downloads.forEach { it.delete() }
    }
}

internal suspend fun ImageGenerationService.generateViaOpenAiCompat(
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
    val reportedSize = if (config.supportsAgnesRatioParam()) {
        "${resolveAgnesSizeTier(effectiveSizeStr)}@${resolveAgnesRatioParam(aspectRatio, effectiveSizeStr)}"
    } else {
        effectiveSizeStr
    }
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
    return try {
        submitImage(config, "generations", json.toRequestBody("application/json; charset=utf-8".toMediaType()),
            outputFile, budget, refs.size, seed.takeUnless { omitSeedTelemetry }, reportedSize = reportedSize)
    } catch (error: AdapterException) {
        val canUseMultipartEdit = refs.isNotEmpty() && (config.gptImageGeneration() != null || isAgnes25) &&
            error.httpCode in setOf(400, 404, 405, 415, 422) &&
            !isImageModerationRefusal(error.rawBody) && !isImageModerationRefusal(error.message.orEmpty()) &&
            (error.httpCode in setOf(404, 405, 415) ||
                generationImageUnsupportedRegex.containsMatchIn(error.message.orEmpty())) &&
            budget.tryConsumeProtocolFallback()
        if (!canUseMultipartEdit) throw error
        coroutineContext[ModelSubmission]?.prepareRetry()
        uploadImageEdit(config, effectivePrompt, outputFile, refs, budget, aspectRatio = aspectRatio)
    }
}

private val generationImageUnsupportedRegex = Regex(
    """(?:unknown|unsupported|unexpected|unrecognized|extra_forbidden|invalid)\s+(?:parameter|field|argument|property|key)[^\n]{0,40}['"]?(?:image|images|image_urls)['"]?""" +
        """|['"](?:image|image_urls)['"][^\n]{0,60}(?:unknown|unsupported|not\s+support\w*|not\s+allowed|not\s+permitted|extra_forbidden|only\s+supported|/images/edits|multipart)""" +
        """|(?:parameter|field|argument)\s+['"]?(?:image|image_urls)['"]?\s+(?:is\s+)?(?:not\s+support\w*|not\s+allowed|unsupported)""",
    RegexOption.IGNORE_CASE
)
