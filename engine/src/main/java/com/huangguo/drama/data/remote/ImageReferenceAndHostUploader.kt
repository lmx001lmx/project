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

/** 脱卸/半褪镜头复用统一头部肖像裁剪实现（含 16:9 四视图定妆表正面裁剪回退），阻断全衣纹理泄露。 */
internal fun ImageGenerationService.cropCharacterHeadPortrait(sourceFile: File): File? =
    com.huangguo.drama.comic.ComicBubblePlacement.cropCharacterHeadPortrait(sourceFile, keyframesDir)

internal suspend fun ImageGenerationService.downloadComfyTempReference(url: String, prefix: String = ".comfy_ref_"): File = withContext(Dispatchers.IO) {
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

internal fun ImageGenerationService.resolveCloudHeadOnlyCropPaths(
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

internal fun isValidHttpUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isBlank() || trimmed.any { it.isWhitespace() }) return false
    val parsed = trimmed.toHttpUrlOrNull() ?: return false
    return (parsed.scheme == "http" || parsed.scheme == "https") && parsed.host.isNotBlank()
}
