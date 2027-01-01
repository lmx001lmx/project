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

class MaskEditUnsupportedException(message: String) : Exception(message)

internal suspend fun ImageGenerationService.generateViaComfyUi(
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
        ws == "INNERWEAR_HALF_OFF" || ws == "FULLY_UNDRESSED_DRAPED" || ws == "FULLY_UNDRESSED"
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
        return try {
            val rawLocalFile = tempDownload ?: File(clean.removePrefix("file://"))
            val localFile = if (cropFaceOnly && rawLocalFile.isFile && rawLocalFile.length() > 0L) {
                cropCharacterHeadPortrait(rawLocalFile)?.also { tempCrops += it } ?: rawLocalFile
            } else rawLocalFile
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

internal data class ComfyUploadedRefBundle(
    val controlNetName: String?,
    val regionalCharAName: String?,
    val regionalCharBName: String?,
    val styleNames: List<String>,
    val identityNames: List<String>
)

internal suspend fun ImageGenerationService.generateViaDashScopeWanx(
    config: ImageModelConfig,
    prompt: String,
    outputFile: File,
    referenceImageUrls: List<String> = emptyList(),
    seed: Long? = null,
    negativePrompt: String = "",
    strictReferences: Boolean = false,
    budget: PaidRetryBudget? = null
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
    val submitBudget = budget ?: PaidRetryBudget(maxRetries)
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
    val canFallbackToSingleRef = remoteRefUrls.size > 1 && submitResp.code in listOf(400, 422) &&
        !isImageModerationRefusal(submitResp.body) && submitBudget.tryConsumeProtocolFallback()
    if (canFallbackToSingleRef) {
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

private fun encodeDashScopeEditDataUrl(file: File): String {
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

private fun buildDashScopeWanxEditBodyJson(
    model: String,
    prompt: String,
    baseImageDataUrl: String,
    maskImageDataUrl: String,
    cleanNegative: String,
    seed: Long?
): String = buildJsonObject {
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

internal suspend fun ImageGenerationService.generateViaDashScopeWanxEdit(
    config: ImageModelConfig,
    prompt: String,
    outputFile: File,
    originalImageFile: File,
    maskImageFile: File,
    seed: Long? = null,
    negativePrompt: String = "",
    budget: PaidRetryBudget? = null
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

    val (baseImageDataUrl, maskImageDataUrl) = withContext(Dispatchers.IO) {
        runCatching {
            encodeDashScopeEditDataUrl(originalImageFile) to encodeDashScopeEditDataUrl(maskImageFile)
        }.getOrNull()
    } ?: throw MaskEditUnsupportedException("无法读取局部重绘原图或蒙版文件")

    val bodyJson = buildDashScopeWanxEditBodyJson(
        model, prompt, baseImageDataUrl, maskImageDataUrl, cleanNegative, seed
    )

    val authHeader = "Bearer ${config.apiKey.trim()}"
    val submitHeaders = mapOf(
        "Authorization" to authHeader,
        "X-DashScope-Async" to "enable"
    )
    val maxRetries = config.effectiveMaxRetries()
    val submitBudget = budget ?: PaidRetryBudget(maxRetries)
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
        val errMsg = support.extractErrorMessage(submitResp)
        val isModeration = isImageModerationRefusal(submitResp.body) || isImageModerationRefusal(errMsg)
        if (submitResp.code in listOf(400, 404, 405, 422, 501) && !isModeration && submitBudget.tryConsumeProtocolFallback()) {
            throw MaskEditUnsupportedException(errMsg)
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

private suspend fun ImageGenerationService.pollDashScopeImageTask(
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

private suspend fun ImageGenerationService.getDashScopePollWithRateLimitRetry(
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

internal suspend fun ImageGenerationService.downloadImageToFile(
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
internal fun ImageGenerationService.ensureImageMatchesPathExtension(file: File) {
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
internal fun ImageGenerationService.publishImagePreservingPath(staged: File, outputFile: File) {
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

private fun ImageGenerationService.convertImageToFormat(input: File, output: File, ext: String): Boolean {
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
