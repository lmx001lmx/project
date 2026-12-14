package com.huangguo.drama.data.remote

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
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import kotlin.coroutines.coroutineContext

data class GeneratedKeyframeResult(
    val localFile: File,
    val remoteUrl: String = "",
    val usedRemote: Boolean = false
)

typealias ImageGenerationResult = GeneratedKeyframeResult

internal fun comicImageSize(ratio: String): String? = when (ratio.trim()) {
    "4:3" -> "1024x768"
    "3:4" -> "768x1024"
    "1:1" -> "1024x1024"
    "16:9" -> "1280x720"
    "9:16" -> "720x1280"
    else -> null
}

class ImageGenerationService(
    private val support: HttpAdapterSupport,
    private val keyframesDir: File
) {

    suspend fun generateCharacterPortrait(
        config: ImageModelConfig,
        character: CharacterAsset,
        project: DramaProject,
        outputFileName: String,
        seed: Long? = null,
        customNegativePrompt: String = ""
    ): ImageGenerationResult {
        val prompt = buildCharacterPortraitPrompt(character, project, customNegativePrompt)
        val refUrls = filterRemoteReferenceUrls(listOf(character.referenceImageUrl))
        val displayName = character.name.trim().ifBlank { character.roleTag.ifBlank { "未命名角色" } }
        return generateKeyframe(
            config = config,
            prompt = prompt,
            shotLabel = "角色定妆 · $displayName",
            outputName = outputFileName,
            accentColor = character.accentColor,
            secondaryColor = project.coverColorEnd,
            referenceImageUrls = refUrls,
            aspectRatio = project.aspectRatio,
            seed = seed,
            negativePrompt = customNegativePrompt
        )
    }

    suspend fun generateCharacterTurnaroundSheet(
        config: ImageModelConfig,
        character: CharacterAsset,
        projectStyle: String,
        outputFile: File,
        storyBibleNotes: String = "",
        customNegativePrompt: String = "",
        seed: Long? = null
    ): Result<File> = try {
        val prompt = buildCharacterTurnaroundPrompt(
            character = character,
            projectStyle = projectStyle,
            storyBibleNotes = storyBibleNotes,
            customNegativePrompt = customNegativePrompt
        )
        val useRemote = config.providerType != ImageProviderType.LOCAL_KEYFRAME &&
            config.apiKey.isNotBlank() &&
            config.baseUrl.isNotBlank()

        if (!useRemote) {
            renderLocalTurnaroundSheet(
                outputFile = outputFile,
                character = character,
                projectStyle = projectStyle,
                storyBibleNotes = storyBibleNotes
            )
            Result.success(outputFile)
        } else {
            val refUrls = listOfNotNull(
                character.referenceImageUrl.trim().takeIf {
                    it.startsWith("http://", ignoreCase = true) ||
                        it.startsWith("https://", ignoreCase = true)
                }
            )
            val resolvedSize = resolveEffectiveSize(config, VideoAspectRatio.LANDSCAPE_16_9.ratio)
            val effectiveSize = if (isSquareOrPortraitSize(resolvedSize)) {
                VideoAspectRatio.LANDSCAPE_16_9.imageSize
            } else {
                resolvedSize
            }
            val effectiveConfig = if (effectiveSize == config.size) config else config.copy(size = effectiveSize)
            when (effectiveConfig.providerType) {
                ImageProviderType.OPENAI_COMPAT -> generateViaOpenAiCompat(
                    config = effectiveConfig,
                    prompt = prompt,
                    outputFile = outputFile,
                    referenceImageUrls = refUrls,
                    seed = seed
                )
                ImageProviderType.DASHSCOPE_WANX_IMG -> generateViaDashScopeWanx(
                    config = effectiveConfig,
                    prompt = prompt,
                    outputFile = outputFile,
                    referenceImageUrls = refUrls,
                    seed = seed
                )
                ImageProviderType.LOCAL_KEYFRAME -> renderLocalTurnaroundSheet(
                    outputFile = outputFile,
                    character = character,
                    projectStyle = projectStyle,
                    storyBibleNotes = storyBibleNotes
                )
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
        customNegativePrompt: String = ""
    ): String {
        val namePart = character.name.trim().ifBlank { "核心角色" }
        val rolePart = character.roleTag.trim().ifBlank { "主演" }
        val appearancePart = character.appearancePrompt.trim()
            .ifBlank { "五官立体清晰、气质鲜明的电影主演" }
        val wardrobePart = character.wardrobePrompt.trim()
            .ifBlank { "角色标志性定妆服饰" }
        val outfitStatePart = character.outfitState.trim()
        val stylePart = projectStyle.trim()
            .ifBlank { "电影级真人写实定妆质感，自然柔和棚拍光影" }
        val storyBibleSummary = storyBibleNotes
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_TURNAROUND_STORY_BIBLE_CHARS)
        val negativePart = customNegativePrompt.trim()

        return buildString {
            append("Cinematic character turnaround reference sheet (16:9 widescreen 4-panel studio layout: ")
            append("front view, three-quarter view, side profile view, back view), ")
            append("专业电影级角色四视图设定表（正面 / 3/4侧 / 侧面 / 背面四联棚拍定妆照），")
            append("角色：").append(namePart).append("（").append(rolePart).append("），")
            append("严格锁定角色脸型、五官骨相、发型轮廓与外貌特征：").append(appearancePart).append("，")
            append("严格锁定服装材质与造型细节：").append(wardrobePart).append("，")
            if (outfitStatePart.isNotEmpty()) {
                append("当前着装与连续性状态锁定：").append(outfitStatePart).append("，")
            }
            append("neutral studio gray backdrop, 中性棚拍灰底，真人写实定妆质感，")
            append("photorealistic live-action costume test photography, even softbox studio lighting, ")
            append("strict facial identity and wardrobe consistency across all 4 angles, ")
            append("项目画风：").append(stylePart)
            if (storyBibleSummary.isNotEmpty()) {
                append("，全书美术与时代设定摘要（Story Bible）：").append(storyBibleSummary)
            }
            append("，无水印、无文字、无字幕、无Logo、无多余肢体畸变")
            if (negativePart.isNotEmpty()) {
                append("，避免元素：").append(negativePart)
            }
            append("。")
        }
    }

    suspend fun generateSceneConceptArt(
        config: ImageModelConfig,
        scene: SceneAsset,
        project: DramaProject,
        outputFileName: String,
        seed: Long? = null,
        customNegativePrompt: String = ""
    ): ImageGenerationResult {
        val prompt = buildSceneConceptArtPrompt(scene, project, customNegativePrompt)
        val refUrls = filterRemoteReferenceUrls(listOf(scene.referenceImageUrl))
        val displayName = scene.name.trim().ifBlank { "未命名场景" }
        return generateKeyframe(
            config = config,
            prompt = prompt,
            shotLabel = "场景概念 · $displayName",
            outputName = outputFileName,
            accentColor = project.coverColorStart,
            secondaryColor = project.coverColorEnd,
            referenceImageUrls = refUrls,
            aspectRatio = project.aspectRatio,
            seed = seed,
            negativePrompt = customNegativePrompt
        )
    }

    internal fun buildCharacterPortraitPrompt(
        character: CharacterAsset,
        project: DramaProject,
        customNegativePrompt: String = ""
    ): String {
        val isSquare = project.aspectRatio.trim() == "1:1"
        val aspect = VideoAspectRatio.fromRatio(project.aspectRatio)
        val ratio = if (isSquare) "1:1" else aspect.ratio
        val framingLabel = when {
            isSquare -> "方画幅${ratio}电影感构图"
            aspect.isLandscape -> "${ratio}宽银幕电影感构图"
            else -> "竖屏${ratio}影视构图"
        }
        val namePart = character.name.trim().ifBlank { "核心角色" }
        val rolePart = character.roleTag.trim().ifBlank { "主演" }
        val appearancePart = character.appearancePrompt.trim()
            .ifBlank { "五官立体清晰、气质鲜明的电影主演" }
        val wardrobePart = character.wardrobePrompt.trim()
            .ifBlank { "角色标志性高定定妆服饰" }
        val stylePart = project.visualStyle.trim()
            .ifBlank { "电影级写实质感，高对比暖金冷青布光，$framingLabel" }
        val negativePart = customNegativePrompt.trim()

        return buildString {
            append("影视级角色定妆照与三视图设定表（正面半身、侧面轮廓、面部特写参考），")
            append("角色：").append(namePart).append("（").append(rolePart).append("），")
            append("外貌特征锁定：").append(appearancePart).append("，")
            append("服装与造型锁定：").append(wardrobePart).append("，")
            append("项目画风：").append(stylePart).append("，题材：").append(project.genre.label).append("，")
            append("干净影棚与剧集氛围光影，面部五官高度一致清晰，无任何水印、无文字、无字幕、无logo、无多余路人")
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
        val aspect = VideoAspectRatio.fromRatio(project.aspectRatio)
        val ratio = if (isSquare) "1:1" else aspect.ratio
        val orientationLabel = when {
            isSquare -> "方画幅"
            aspect.isLandscape -> "宽银幕"
            else -> "竖屏"
        }
        val namePart = scene.name.trim().ifBlank { "核心场景" }
        val envPart = scene.environmentPrompt.trim()
            .ifBlank { "电影级实景空间，建筑与陈设层次丰富" }
        val lightingPart = scene.lightingStyle.trim()
            .ifBlank { "霓虹冷青与暖金强对比" }
        val stylePart = project.visualStyle.trim()
            .ifBlank { "电影级写实质感，高对比暖金冷青布光，${ratio}${orientationLabel}影视构图" }
        val negativePart = customNegativePrompt.trim()

        return buildString {
            append("${ratio} ${orientationLabel}空镜场景概念图（影视美术环境设定），")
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

    internal fun resolveEffectiveSize(
        config: ImageModelConfig,
        aspectRatio: String? = null
    ): String {
        val rawSize = config.size.trim()
        val ratioTrimmed = aspectRatio?.trim().orEmpty()
        val isDefaultOrBlank = rawSize.isBlank() ||
            rawSize.equals(DEFAULT_IMAGE_SIZE, ignoreCase = true) ||
            rawSize.equals(LEGACY_PORTRAIT_IMAGE_SIZE, ignoreCase = true) ||
            rawSize.equals("720*1280", ignoreCase = true) ||
            rawSize.equals("1280*720", ignoreCase = true)
        if (ratioTrimmed.isEmpty()) {
            return rawSize.ifBlank { DEFAULT_IMAGE_SIZE }
        }
        return if (isDefaultOrBlank) {
            comicImageSize(ratioTrimmed) ?: VideoAspectRatio.fromRatio(ratioTrimmed).imageSize
        } else {
            rawSize
        }
    }

    // A comic candidate belongs to a task-specific staging directory, never the shared video cache.
    private var comicStaging = false
    internal fun forComicStaging(directory: File) = ImageGenerationService(support, directory).also { it.comicStaging = true }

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
        negativePrompt: String = ""
    ): GeneratedKeyframeResult {
        keyframesDir.mkdirs()
        val safeName = outputName.trim()
            .replace(Regex("""[/\\:*?"<>|]+"""), "_")
            .replace("..", "_")
            .trim('_')
            .ifBlank { "keyframe_${System.currentTimeMillis()}" }
        val fileName = if (safeName.endsWith(".png", ignoreCase = true)) safeName else "$safeName.png"
        val outputFile = File(keyframesDir, fileName)
        val remoteRefUrls = filterRemoteReferenceUrls(referenceImageUrls)
        val effectiveSize = if (comicStaging) requireNotNull(comicImageSize(aspectRatio.orEmpty()))
            else resolveEffectiveSize(config, aspectRatio)
        val effectiveConfig = if (effectiveSize == config.size) config else config.copy(size = effectiveSize)
        val isLandscape = aspectRatio?.takeIf { it.isNotBlank() }
            ?.let { ratio -> comicImageSize(ratio)?.let { !isSquareOrPortraitSize(it) }
                ?: VideoAspectRatio.fromRatio(ratio).isLandscape }
            ?: true

        if (effectiveConfig.providerType == ImageProviderType.LOCAL_KEYFRAME || effectiveConfig.apiKey.isBlank()) {
            renderLocalKeyframe(
                outputFile = outputFile,
                prompt = prompt,
                shotLabel = shotLabel,
                accentColor = accentColor,
                secondaryColor = secondaryColor,
                isLandscape = isLandscape
            )
            return GeneratedKeyframeResult(
                localFile = outputFile,
                remoteUrl = "",
                usedRemote = false
            )
        }

        return when (effectiveConfig.providerType) {
            ImageProviderType.OPENAI_COMPAT -> generateViaOpenAiCompat(
                config = effectiveConfig,
                prompt = prompt,
                outputFile = outputFile,
                referenceImageUrls = remoteRefUrls,
                seed = seed
            )
            ImageProviderType.DASHSCOPE_WANX_IMG -> generateViaDashScopeWanx(
                config = effectiveConfig,
                prompt = prompt,
                outputFile = outputFile,
                referenceImageUrls = remoteRefUrls,
                seed = seed,
                negativePrompt = negativePrompt
            )
            ImageProviderType.LOCAL_KEYFRAME -> {
                renderLocalKeyframe(
                    outputFile = outputFile,
                    prompt = prompt,
                    shotLabel = shotLabel,
                    accentColor = accentColor,
                    secondaryColor = secondaryColor,
                    isLandscape = isLandscape
                )
                GeneratedKeyframeResult(localFile = outputFile, remoteUrl = "", usedRemote = false)
            }
        }
    }

    private suspend fun generateViaOpenAiCompat(
        config: ImageModelConfig,
        prompt: String,
        outputFile: File,
        referenceImageUrls: List<String> = emptyList(),
        seed: Long? = null
    ): GeneratedKeyframeResult {
        val normalizedBase = support.normalizeBaseUrl(
            config.baseUrl.ifBlank { ImageProviderType.OPENAI_COMPAT.defaultBaseUrl }
        )
        val endpoint = if (normalizedBase.endsWith("/images/generations", ignoreCase = true)) {
            normalizedBase
        } else {
            "$normalizedBase/images/generations"
        }

        val model = config.modelName.ifBlank { ImageProviderType.OPENAI_COMPAT.defaultModel }
        val size = config.size.ifBlank { DEFAULT_IMAGE_SIZE }
        val remoteRefUrls = filterRemoteReferenceUrls(referenceImageUrls)
        fun buildOpenAiImgBody(includeRefs: Boolean, includeMultiRefArray: Boolean = true): String = buildJsonObject {
            put("model", model)
            put("prompt", prompt)
            put("size", size)
            put("n", 1)
            if (seed != null) {
                put("seed", seed)
            }
            if (includeRefs && remoteRefUrls.isNotEmpty()) {
                put("image", remoteRefUrls.first())
                if (includeMultiRefArray) {
                    put("image_urls", buildJsonArray { remoteRefUrls.forEach { add(it) } })
                }
            }
        }.toString()

        val headers = mapOf("Authorization" to "Bearer ${config.apiKey.trim()}")
        var resp = try {
            support.postJson(endpoint, buildOpenAiImgBody(includeRefs = true, includeMultiRefArray = true), headers)
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "OpenAI 兼容文生图接口地址无效: ${e.message ?: endpoint}")
        }
        if (comicStaging && remoteRefUrls.isNotEmpty() && resp.code in listOf(400, 422)) {
            throw AdapterException(resp.code, "漫画生图请求被拒绝，请检查模型的参考图支持和图片尺寸")
        }
        if (!resp.isSuccessful && remoteRefUrls.size > 1 && resp.code in listOf(400, 422)) {
            resp = try {
                support.postJson(endpoint, buildOpenAiImgBody(includeRefs = true, includeMultiRefArray = false), headers)
            } catch (e: IllegalArgumentException) {
                throw AdapterException(0, "OpenAI 兼容文生图接口地址无效: ${e.message ?: endpoint}")
            }
        }
        if (!resp.isSuccessful && remoteRefUrls.isNotEmpty() && resp.code in listOf(400, 422)) {
            resp = try {
                support.postJson(endpoint, buildOpenAiImgBody(includeRefs = false, includeMultiRefArray = false), headers)
            } catch (e: IllegalArgumentException) {
                throw AdapterException(0, "OpenAI 兼容文生图接口地址无效: ${e.message ?: endpoint}")
            }
        }
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }

        val respJson = resp.parsedJson as? JsonObject
            ?: throw AdapterException(
                resp.code,
                "OpenAI 兼容文生图返回非 JSON 对象响应",
                resp.body
            )

        val imageUrl = JsonPathExtractor.extractString(respJson, "data[0].url").trim()
        if (imageUrl.isNotBlank()) {
            downloadImageToFile(imageUrl, outputFile)
            return GeneratedKeyframeResult(
                localFile = outputFile,
                remoteUrl = imageUrl,
                usedRemote = true
            )
        }

        val b64Json = JsonPathExtractor.extractString(respJson, "data[0].b64_json")
        if (b64Json.isNotBlank()) {
            val cleaned = b64Json.substringAfter("base64,", b64Json).trim()
            val decodedBytes = runCatching { Base64.getMimeDecoder().decode(cleaned) }
                .getOrElse { e ->
                    throw AdapterException(resp.code, "Base64 图片解码失败: ${e.message}", resp.body)
                }
            if (decodedBytes.isEmpty()) {
                throw AdapterException(resp.code, "Base64 图片解码结果为空", resp.body)
            }
            withContext(Dispatchers.IO) {
                outputFile.parentFile?.mkdirs()
                val tmpFile = File(outputFile.parentFile ?: keyframesDir, "${outputFile.name}.tmp")
                try {
                    tmpFile.writeBytes(decodedBytes)
                    replaceFileAtomically(tmpFile, outputFile)
                } catch (ce: CancellationException) {
                    runCatching { if (tmpFile.exists()) tmpFile.delete() }
                    throw ce
                } catch (t: Throwable) {
                    runCatching { if (tmpFile.exists()) tmpFile.delete() }
                    throw t
                }
            }
            return GeneratedKeyframeResult(
                localFile = outputFile,
                remoteUrl = "",
                usedRemote = true
            )
        }

        throw AdapterException(
            resp.code,
            "OpenAI 兼容文生图响应缺少 data[0].url 或 data[0].b64_json",
            resp.body
        )
    }

    private suspend fun generateViaDashScopeWanx(
        config: ImageModelConfig,
        prompt: String,
        outputFile: File,
        referenceImageUrls: List<String> = emptyList(),
        seed: Long? = null,
        negativePrompt: String = ""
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
        var submitResp = try {
            support.postJson(submitEndpoint, buildDashBody(includeMultiRefImages = true), submitHeaders)
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "通义万相文生图接口地址无效: ${redactSensitiveText(e.message ?: submitEndpoint)}")
        }
        if (comicStaging && remoteRefUrls.isNotEmpty() && submitResp.code in listOf(400, 422)) {
            throw AdapterException(submitResp.code, "漫画生图请求被拒绝，请检查模型的参考图支持和图片尺寸")
        }
        if (!submitResp.isSuccessful && remoteRefUrls.size > 1 && submitResp.code in listOf(400, 422)) {
            submitResp = try {
                support.postJson(submitEndpoint, buildDashBody(includeMultiRefImages = false), submitHeaders)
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

        val pollUrl = "$root/api/v1/tasks/$taskId"
        val pollHeaders = mapOf("Authorization" to authHeader)
        repeat(MAX_DASH_POLL_ATTEMPTS) { attempt ->
            val pollResp = getDashScopePollWithRateLimitRetry(pollUrl, pollHeaders)
            if (!pollResp.isSuccessful) {
                throw AdapterException(
                    pollResp.code,
                    support.extractErrorMessage(pollResp),
                    redactSensitiveText(pollResp.body),
                    retryAfterMs = pollResp.retryAfterMs
                )
            }
            val pollJson = pollResp.parsedJson as? JsonObject
                ?: throw AdapterException(pollResp.code, "通义万相文生图状态查询返回非 JSON 对象响应", redactSensitiveText(pollResp.body))
            val status = JsonPathExtractor.firstNonBlank(
                pollJson,
                "output.task_status",
                "task_status"
            ).trim().uppercase()
            if (status.isBlank()) {
                throw AdapterException(pollResp.code, "通义万相文生图状态查询返回缺少 output.task_status", redactSensitiveText(pollResp.body))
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
                    downloadImageToFile(imageUrl, outputFile)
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
                        ).ifBlank { "通义万相文生图任务失败 ($status)" }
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

        throw AdapterException(408, "通义万相文生图轮询超时 (taskId=$taskId)")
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
            if (resp.code == 429 && rateLimitRetries < MAX_RATE_LIMIT_RETRIES) {
                rateLimitRetries++
                val backoffMs = resp.retryAfterMs
                    ?.coerceIn(HttpAdapterSupport.MIN_RETRY_AFTER_MS, HttpAdapterSupport.MAX_RETRY_AFTER_MS)
                    ?: (DASH_POLL_INTERVAL_MS * (1L shl (rateLimitRetries - 1).coerceIn(0, 4)))
                        .coerceAtMost(HttpAdapterSupport.MAX_RETRY_AFTER_MS)
                delay(backoffMs)
                continue
            }
            return resp
        }
    }

    private suspend fun downloadImageToFile(url: String, outputFile: File) = withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        if (!isValidPublicHttpUrl(trimmedUrl)) {
            throw AdapterException(0, "关键帧图片下载地址非法: ${trimmedUrl.take(240)}")
        }
        val request = try {
            Request.Builder().url(trimmedUrl).get().build()
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "关键帧图片下载地址格式无效: ${e.message ?: trimmedUrl}")
        }
        outputFile.parentFile?.mkdirs()
        val tmpFile = File(outputFile.parentFile ?: keyframesDir, "${outputFile.name}.tmp")
        try {
            support.executeCancellable(request) { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    throw AdapterException(resp.code, "下载关键帧图片失败 HTTP ${resp.code}", errBody)
                }
                val bytes = resp.body?.bytes()
                    ?: throw AdapterException(resp.code, "下载关键帧图片返回空响应体")
                if (bytes.isEmpty()) {
                    throw AdapterException(resp.code, "下载关键帧图片字节流为空")
                }
                tmpFile.writeBytes(bytes)
            }
            replaceFileAtomically(tmpFile, outputFile)
        } catch (ce: CancellationException) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }

    private fun replaceFileAtomically(tmpFile: File, targetFile: File) {
        if (targetFile.exists() && !targetFile.delete()) {
            try {
                tmpFile.copyTo(targetFile, overwrite = true)
            } finally {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
            }
            return
        }
        if (!tmpFile.renameTo(targetFile)) {
            try {
                tmpFile.copyTo(targetFile, overwrite = true)
            } finally {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
            }
        }
    }

    private suspend fun renderLocalKeyframe(
        outputFile: File,
        prompt: String,
        shotLabel: String,
        accentColor: Long,
        secondaryColor: Long,
        isLandscape: Boolean = false
    ) = withContext(Dispatchers.Default) {
        val width = if (isLandscape) LOCAL_LANDSCAPE_WIDTH else LOCAL_WIDTH
        val height = if (isLandscape) LOCAL_LANDSCAPE_HEIGHT else LOCAL_HEIGHT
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

            val summary = prompt.trim().ifBlank { "竖屏 9:16 电影感分镜关键帧" }.take(180)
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
            val tmpFile = File(outputFile.parentFile ?: keyframesDir, "${outputFile.name}.tmp")
            try {
                FileOutputStream(tmpFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
                    fos.flush()
                }
                replaceFileAtomically(tmpFile, outputFile)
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
                append(character.appearancePrompt.trim().ifBlank { "标准真人写实五官与发型锚点" }.take(90))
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
            val tmpFile = File(outputFile.parentFile ?: keyframesDir, "${outputFile.name}.tmp")
            try {
                FileOutputStream(tmpFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
                    fos.flush()
                }
                replaceFileAtomically(tmpFile, outputFile)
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
        private const val MAX_RATE_LIMIT_RETRIES = 3
    }
}

class ImageHostUploader(
    private val httpClient: OkHttpClient
) {

    suspend fun uploadAudio(config: AudioHostConfig, audioFile: File): String = withContext(Dispatchers.IO) {
        if (!coroutineContext.isActive) {
            throw CancellationException("Audio upload cancelled")
        }
        if (!audioFile.exists() || !audioFile.isFile) {
            throw AdapterException(0, "待上传音频文件不存在: ${audioFile.absolutePath}")
        }

        val overrideUrl = config.publicUrlOverride.trim()
        if (overrideUrl.isNotBlank()) {
            if (!isValidPublicHttpUrl(overrideUrl)) {
                throw AdapterException(0, "音频托管公网访问地址覆盖项无效: ${overrideUrl.take(240)}")
            }
            return@withContext overrideUrl
        }

        val uploadUrl = config.uploadUrl.trim()
        if (uploadUrl.isBlank()) {
            throw AdapterException(0, "音频托管上传地址未配置")
        }
        if (!isValidPublicHttpUrl(uploadUrl)) {
            throw AdapterException(0, "音频托管上传地址无效: ${uploadUrl.take(240)}")
        }

        val resolvedMime = when (audioFile.extension.lowercase()) {
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            else -> "application/octet-stream"
        }
        val mediaType = resolvedMime.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
        val fieldName = config.formFieldName.trim().ifBlank { "file" }
        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                fieldName,
                audioFile.name,
                audioFile.asRequestBody(mediaType)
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
            throw AdapterException(0, "音频托管上传地址无效（或鉴权头非法）: ${redactSensitiveText(e.message ?: uploadUrl)}")
        }

        try {
            executeUploadCall(request) { resp, raw ->
                if (!resp.isSuccessful) {
                    throw AdapterException(
                        resp.code,
                        "音频托管上传失败 HTTP ${resp.code}: ${redactSensitiveText(raw).take(240)}",
                        redactSensitiveText(raw)
                    )
                }
                if (raw.isBlank()) {
                    throw AdapterException(resp.code, "音频托管上传返回空响应", raw)
                }
                val parsed = JsonPathExtractor.parseOrNull(raw)
                if (parsed !is JsonObject && parsed !is JsonArray) {
                    throw AdapterException(
                        resp.code,
                        "音频托管上传返回非 JSON 响应: ${redactSensitiveText(raw).take(240)}",
                        redactSensitiveText(raw)
                    )
                }
                val jsonPath = config.responseUrlJsonPath.trim().ifBlank { "data.url" }
                val publicUrl = JsonPathExtractor.extractString(parsed, jsonPath).trim()
                if (publicUrl.isBlank()) {
                    throw AdapterException(
                        resp.code,
                        "音频托管响应未能按路径 '$jsonPath' 提取公网 URL",
                        raw
                    )
                }
                if (!isValidPublicHttpUrl(publicUrl)) {
                    throw AdapterException(
                        resp.code,
                        "音频托管响应返回的公网 URL 非法: ${redactSensitiveText(publicUrl).take(240)}",
                        redactSensitiveText(raw)
                    )
                }
                publicUrl
            }
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    suspend fun uploadImage(config: ImageHostConfig, imageFile: File): String {
        return uploadFile(config, imageFile, imageUploadMime(imageFile))
    }

    internal fun imageUploadMime(imageFile: File): String =
        when (com.huangguo.drama.comic.ComicExporter.imageExtension(imageFile) ?: imageFile.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "image/png"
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
            ImageHostMode.LITTERBOX_FREE -> uploadToLitterbox(config, file, mediaType)
            ImageHostMode.PRESIGNED_PUT -> uploadViaPresignedPut(config, file, mediaType)
            ImageHostMode.CUSTOM_MULTIPART -> uploadViaCustomMultipart(config, file, mediaType)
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
                .post(multipartBody)
                .build()
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "图床上传地址无效: ${redactSensitiveText(e.message ?: uploadUrl)}")
        }

        return executeUploadCall(request) { resp, raw ->
            if (!resp.isSuccessful) {
                throw AdapterException(
                    resp.code,
                    "免配置图床上传失败 HTTP ${resp.code}: ${redactSensitiveText(raw).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            val publicUrl = raw.trim()
            if (publicUrl.isBlank()) {
                throw AdapterException(resp.code, "免配置图床返回空响应", raw)
            }
            if (!isValidPublicHttpUrl(publicUrl)) {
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
        if (overrideUrl.isNotBlank() && !isValidPublicHttpUrl(overrideUrl)) {
            throw AdapterException(0, "图床公网访问地址覆盖项无效: ${overrideUrl.take(240)}")
        }

        val request = try {
            val builder = Request.Builder()
                .url(uploadUrl)
                .put(file.asRequestBody(mediaType))
                .header("Content-Type", mediaType.toString())
            if (config.apiKey.isNotBlank() && config.authHeaderName.isNotBlank()) {
                builder.header(
                    config.authHeaderName.trim(),
                    "${config.authValuePrefix}${config.apiKey.trim()}"
                )
            }
            builder.build()
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "图床上传地址无效（或鉴权头非法）: ${redactSensitiveText(e.message ?: uploadUrl)}")
        }

        return executeUploadCall(request) { resp, raw ->
            if (!resp.isSuccessful) {
                throw AdapterException(
                    resp.code,
                    "预签名直传失败 HTTP ${resp.code}: ${redactSensitiveText(raw).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            overrideUrl.ifBlank { uploadUrl.substringBefore("?") }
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
            throw AdapterException(0, "图床上传地址无效（或鉴权头非法）: ${redactSensitiveText(e.message ?: uploadUrl)}")
        }

        return executeUploadCall(request) { resp, raw ->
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
            if (!isValidPublicHttpUrl(publicUrl)) {
                throw AdapterException(
                    resp.code,
                    "图床响应返回的公网 URL 非法: ${redactSensitiveText(publicUrl).take(240)}",
                    redactSensitiveText(raw)
                )
            }
            publicUrl
        }
    }

    private suspend fun executeUploadCall(
        request: Request,
        onResponse: (okhttp3.Response, String) -> String
    ): String {
        return httpClient.newCall(request).readCancellable { resp ->
            val raw = resp.body?.string().orEmpty()
            onResponse(resp, raw)
        }
    }

    companion object {
        const val DEFAULT_LITTERBOX_UPLOAD_URL =
            "https://litterbox.catbox.moe/resources/internals/api.php"
    }
}

private fun isValidPublicHttpUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isBlank() || trimmed.any { it.isWhitespace() }) return false
    val parsed = trimmed.toHttpUrlOrNull() ?: return false
    return (parsed.scheme.equals("http", ignoreCase = true) ||
        parsed.scheme.equals("https", ignoreCase = true)) &&
        parsed.host.isNotBlank()
}
