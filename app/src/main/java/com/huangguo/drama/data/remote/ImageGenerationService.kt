package com.huangguo.drama.data.remote

import android.graphics.Bitmap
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
import kotlinx.coroutines.Job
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
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.coroutineContext

data class GeneratedKeyframeResult(
    val localFile: File,
    val remoteUrl: String = "",
    val usedRemote: Boolean = false
)

typealias ImageGenerationResult = GeneratedKeyframeResult

class ImageGenerationService(
    private val support: HttpAdapterSupport,
    private val keyframesDir: File
) {

    suspend fun generateCharacterPortrait(
        config: ImageModelConfig,
        character: CharacterAsset,
        project: DramaProject,
        outputFileName: String
    ): ImageGenerationResult {
        val prompt = buildCharacterPortraitPrompt(character, project)
        val refUrls = listOfNotNull(
            character.referenceImageUrl.trim().takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }
        )
        val displayName = character.name.trim().ifBlank { character.roleTag.ifBlank { "未命名角色" } }
        return generateKeyframe(
            config = config,
            prompt = prompt,
            shotLabel = "角色定妆 · $displayName",
            outputName = outputFileName,
            accentColor = character.accentColor,
            secondaryColor = project.coverColorEnd,
            referenceImageUrls = refUrls,
            aspectRatio = project.aspectRatio
        )
    }

    suspend fun generateSceneConceptArt(
        config: ImageModelConfig,
        scene: SceneAsset,
        project: DramaProject,
        outputFileName: String
    ): ImageGenerationResult {
        val prompt = buildSceneConceptArtPrompt(scene, project)
        val refUrls = listOfNotNull(
            scene.referenceImageUrl.trim().takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }
        )
        val displayName = scene.name.trim().ifBlank { "未命名场景" }
        return generateKeyframe(
            config = config,
            prompt = prompt,
            shotLabel = "场景概念 · $displayName",
            outputName = outputFileName,
            accentColor = project.coverColorStart,
            secondaryColor = project.coverColorEnd,
            referenceImageUrls = refUrls,
            aspectRatio = project.aspectRatio
        )
    }

    internal fun buildCharacterPortraitPrompt(
        character: CharacterAsset,
        project: DramaProject
    ): String {
        val namePart = character.name.trim().ifBlank { "核心角色" }
        val rolePart = character.roleTag.trim().ifBlank { "主演" }
        val appearancePart = character.appearancePrompt.trim()
            .ifBlank { "五官立体清晰、气质鲜明的微短剧主演" }
        val wardrobePart = character.wardrobePrompt.trim()
            .ifBlank { "角色标志性高定定妆服饰" }
        val stylePart = project.visualStyle.trim()
            .ifBlank { "电影级写实质感，高对比暖金冷青布光，竖屏9:16微短剧构图" }

        return buildString {
            append("影视级短剧角色定妆照与三视图设定表（正面半身、侧面轮廓、面部特写参考），")
            append("角色：").append(namePart).append("（").append(rolePart).append("），")
            append("外貌特征锁定：").append(appearancePart).append("，")
            append("服装与造型锁定：").append(wardrobePart).append("，")
            append("项目画风：").append(stylePart).append("，题材：").append(project.genre.label).append("，")
            append("干净影棚与剧集氛围光影，面部五官高度一致清晰，无任何水印、无文字、无字幕、无logo、无多余路人。")
        }
    }

    internal fun buildSceneConceptArtPrompt(
        scene: SceneAsset,
        project: DramaProject
    ): String {
        val namePart = scene.name.trim().ifBlank { "核心场景" }
        val envPart = scene.environmentPrompt.trim()
            .ifBlank { "电影级微短剧实景空间，建筑与陈设层次丰富" }
        val lightingPart = scene.lightingStyle.trim()
            .ifBlank { "霓虹冷青与暖金强对比" }
        val stylePart = project.visualStyle.trim()
            .ifBlank { "电影级写实质感，高对比暖金冷青布光，竖屏9:16微短剧构图" }

        return buildString {
            append("9:16 竖屏空镜场景概念图（影视美术环境设定），")
            append("场景名称：").append(namePart).append("，")
            append("环境与陈设描述：").append(envPart).append("，")
            append("光影与氛围：").append(lightingPart).append("，")
            append("项目画风：").append(stylePart).append("，题材：").append(project.genre.label).append("，")
            append("纯空镜环境参考，无人物占位、无人影、无任何水印、无文字、无字幕、无logo。")
        }
    }

    internal fun resolveEffectiveSize(
        config: ImageModelConfig,
        aspectRatio: String? = null
    ): String {
        val rawSize = config.size.trim()
        val ratioTrimmed = aspectRatio?.trim().orEmpty()
        if (ratioTrimmed.isEmpty()) {
            return rawSize.ifBlank { DEFAULT_IMAGE_SIZE }
        }
        val isDefaultOrBlank = rawSize.isBlank() ||
            rawSize.equals(DEFAULT_IMAGE_SIZE, ignoreCase = true) ||
            rawSize.equals("720*1280", ignoreCase = true)
        return if (isDefaultOrBlank) {
            VideoAspectRatio.fromRatio(ratioTrimmed).imageSize
        } else {
            rawSize
        }
    }

    suspend fun generateKeyframe(
        config: ImageModelConfig,
        prompt: String,
        shotLabel: String,
        outputName: String,
        accentColor: Long = 0xFFFFB800,
        secondaryColor: Long = 0xFFEA580C,
        referenceImageUrls: List<String> = emptyList(),
        aspectRatio: String? = null
    ): GeneratedKeyframeResult {
        keyframesDir.mkdirs()
        val safeName = outputName.trim()
            .replace(Regex("""[/\\:*?"<>|]+"""), "_")
            .replace("..", "_")
            .trim('_')
            .ifBlank { "keyframe_${System.currentTimeMillis()}" }
        val fileName = if (safeName.endsWith(".png", ignoreCase = true)) safeName else "$safeName.png"
        val outputFile = File(keyframesDir, fileName)
        val validRefUrls = referenceImageUrls.map { it.trim() }.filter { it.isNotBlank() }
        val effectiveSize = resolveEffectiveSize(config, aspectRatio)
        val effectiveConfig = if (effectiveSize == config.size) config else config.copy(size = effectiveSize)
        val isLandscape = aspectRatio?.takeIf { it.isNotBlank() }
            ?.let { VideoAspectRatio.fromRatio(it).isLandscape }
            ?: false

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
                referenceImageUrls = validRefUrls
            )
            ImageProviderType.DASHSCOPE_WANX_IMG -> generateViaDashScopeWanx(
                config = effectiveConfig,
                prompt = prompt,
                outputFile = outputFile,
                referenceImageUrls = validRefUrls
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
        referenceImageUrls: List<String> = emptyList()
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
        val size = config.size.ifBlank { "720x1280" }
        fun buildOpenAiImgBody(includeRefs: Boolean): String = buildJsonObject {
            put("model", model)
            put("prompt", prompt)
            put("size", size)
            put("n", 1)
            if (includeRefs && referenceImageUrls.isNotEmpty()) {
                put("image", referenceImageUrls.first())
                put("image_urls", buildJsonArray { referenceImageUrls.forEach { add(it) } })
            }
        }.toString()

        val headers = mapOf("Authorization" to "Bearer ${config.apiKey.trim()}")
        var resp = try {
            support.postJson(endpoint, buildOpenAiImgBody(includeRefs = true), headers)
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "OpenAI 兼容文生图接口地址无效: ${e.message ?: endpoint}")
        }
        if (!resp.isSuccessful && referenceImageUrls.isNotEmpty() && resp.code in listOf(400, 422)) {
            resp = try {
                support.postJson(endpoint, buildOpenAiImgBody(includeRefs = false), headers)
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
        referenceImageUrls: List<String> = emptyList()
    ): GeneratedKeyframeResult {
        val root = support.stripPathSuffix(
            config.baseUrl.ifBlank { ImageProviderType.DASHSCOPE_WANX_IMG.defaultBaseUrl },
            "/api/v1"
        )
        val submitEndpoint = "$root/api/v1/services/aigc/text2image/image-synthesis"

        val model = config.modelName.ifBlank { ImageProviderType.DASHSCOPE_WANX_IMG.defaultModel }
        val normalizedSize = config.size.ifBlank { "720*1280" }.replace('x', '*', ignoreCase = true)

        val body = buildJsonObject {
            put("model", model)
            put("input", buildJsonObject {
                put("prompt", prompt)
                if (referenceImageUrls.isNotEmpty()) {
                    put("ref_img", referenceImageUrls.first())
                }
            })
            put("parameters", buildJsonObject {
                put("size", normalizedSize)
                put("n", 1)
            })
        }.toString()

        val authHeader = "Bearer ${config.apiKey.trim()}"
        val submitHeaders = mapOf(
            "Authorization" to authHeader,
            "X-DashScope-Async" to "enable"
        )
        val submitResp = try {
            support.postJson(submitEndpoint, body, submitHeaders)
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "通义万相文生图接口地址无效: ${e.message ?: submitEndpoint}")
        }
        if (!submitResp.isSuccessful) {
            throw AdapterException(submitResp.code, support.extractErrorMessage(submitResp), submitResp.body)
        }

        val submitJson = submitResp.parsedJson as? JsonObject
            ?: throw AdapterException(submitResp.code, "通义万相文生图提交返回非 JSON 对象响应", submitResp.body)
        val taskId = JsonPathExtractor.firstNonBlank(submitJson, "output.task_id", "task_id")
        if (taskId.isBlank()) {
            throw AdapterException(submitResp.code, "通义万相文生图返回缺少 output.task_id", submitResp.body)
        }

        val pollUrl = "$root/api/v1/tasks/$taskId"
        val pollHeaders = mapOf("Authorization" to authHeader)
        repeat(MAX_DASH_POLL_ATTEMPTS) { attempt ->
            val pollResp = try {
                support.get(pollUrl, pollHeaders)
            } catch (e: IllegalArgumentException) {
                throw AdapterException(0, "通义万相文生图轮询地址无效: ${e.message ?: pollUrl}")
            }
            if (!pollResp.isSuccessful) {
                throw AdapterException(pollResp.code, support.extractErrorMessage(pollResp), pollResp.body)
            }
            val pollJson = pollResp.parsedJson as? JsonObject
                ?: throw AdapterException(pollResp.code, "通义万相文生图状态查询返回非 JSON 对象响应", pollResp.body)
            val status = JsonPathExtractor.firstNonBlank(
                pollJson,
                "output.task_status",
                "task_status"
            ).trim().uppercase()
            if (status.isBlank()) {
                throw AdapterException(pollResp.code, "通义万相文生图状态查询返回缺少 output.task_status", pollResp.body)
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
                            pollResp.body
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
                    val errMsg = JsonPathExtractor.firstNonBlank(
                        pollJson,
                        "output.message",
                        "message"
                    ).ifBlank { "通义万相文生图任务失败 ($status)" }
                    throw AdapterException(pollResp.code, errMsg, pollResp.body)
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
        private const val DEFAULT_IMAGE_SIZE = "720x1280"
        private const val LOCAL_WIDTH = 544
        private const val LOCAL_HEIGHT = 960
        private const val LOCAL_LANDSCAPE_WIDTH = 960
        private const val LOCAL_LANDSCAPE_HEIGHT = 544
        private const val DASH_POLL_INTERVAL_MS = 1500L
        private const val MAX_DASH_POLL_ATTEMPTS = 45
    }
}

class ImageHostUploader(
    private val httpClient: OkHttpClient
) {

    suspend fun uploadImage(config: ImageHostConfig, imageFile: File): String {
        val resolvedMime = when (imageFile.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "image/png"
        }
        return uploadFile(config, imageFile, resolvedMime)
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
            throw AdapterException(0, "图床上传地址无效: ${e.message ?: uploadUrl}")
        }

        return executeUploadCall(request) { resp, raw ->
            if (!resp.isSuccessful) {
                throw AdapterException(
                    resp.code,
                    "免配置图床上传失败 HTTP ${resp.code}: ${raw.take(240)}",
                    raw
                )
            }
            val publicUrl = raw.trim()
            if (publicUrl.isBlank()) {
                throw AdapterException(resp.code, "免配置图床返回空响应", raw)
            }
            if (!isValidPublicHttpUrl(publicUrl)) {
                throw AdapterException(
                    resp.code,
                    "免配置图床返回非法 URL: ${raw.take(240)}",
                    raw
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
            throw AdapterException(0, "图床上传地址无效（或鉴权头非法）: ${e.message ?: uploadUrl}")
        }

        return executeUploadCall(request) { resp, raw ->
            if (!resp.isSuccessful) {
                throw AdapterException(
                    resp.code,
                    "预签名直传失败 HTTP ${resp.code}: ${raw.take(240)}",
                    raw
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
            throw AdapterException(0, "图床上传地址无效（或鉴权头非法）: ${e.message ?: uploadUrl}")
        }

        return executeUploadCall(request) { resp, raw ->
            if (!resp.isSuccessful) {
                throw AdapterException(
                    resp.code,
                    "图床上传失败 HTTP ${resp.code}: ${raw.take(240)}",
                    raw
                )
            }
            if (raw.isBlank()) {
                throw AdapterException(resp.code, "图床上传返回空响应", raw)
            }
            val parsed = JsonPathExtractor.parseOrNull(raw)
            if (parsed !is JsonObject && parsed !is JsonArray) {
                throw AdapterException(
                    resp.code,
                    "图床上传返回非 JSON 响应: ${raw.take(240)}",
                    raw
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
                    "图床响应返回的公网 URL 非法: ${publicUrl.take(240)}",
                    raw
                )
            }
            publicUrl
        }
    }

    private suspend fun executeUploadCall(
        request: Request,
        onResponse: (okhttp3.Response, String) -> String
    ): String {
        if (!coroutineContext.isActive) {
            throw CancellationException("Upload cancelled")
        }
        val call = httpClient.newCall(request)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }
        return try {
            call.execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                onResponse(resp, raw)
            }
        } catch (e: IOException) {
            if (!coroutineContext.isActive) {
                throw CancellationException("Upload cancelled", e)
            }
            throw e
        } finally {
            cancelHandle?.dispose()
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
