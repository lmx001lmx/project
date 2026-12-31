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

internal suspend fun ImageGenerationService.renderLocalKeyframe(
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

internal suspend fun ImageGenerationService.renderLocalTurnaroundSheet(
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
