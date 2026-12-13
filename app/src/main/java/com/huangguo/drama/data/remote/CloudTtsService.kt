package com.huangguo.drama.data.remote

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.huangguo.drama.LanOnlyCleartextInterceptor
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * 跨云端 TTS 供应商统一的标准情绪枚举（严格对齐 7 项合法英文标签）。
 */
enum class CanonicalTtsEmotion(
    val apiTag: String,
    val openAiInstruction: String
) {
    HAPPY("happy", "Speak in a bright, warm, cheerful tone."),
    SAD("sad", "Speak in a gentle, somber, melancholic tone."),
    ANGRY("angry", "Speak in a tense, forceful, angry tone."),
    FEARFUL("fearful", "Speak in a nervous, breathless, suspenseful tone."),
    DISGUSTED("disgusted", "Speak in a cold, scornful, disgusted tone."),
    SURPRISED("surprised", "Speak in an astonished, startled tone."),
    NEUTRAL("neutral", "Speak in a calm, natural, steady tone.");

    companion object {
        val VALID_TAGS: Set<String> = entries.map { it.apiTag }.toSet()

        private val ENGLISH_ALIASES: Map<String, CanonicalTtsEmotion> = mapOf(
            "happy" to HAPPY,
            "joy" to HAPPY,
            "joyful" to HAPPY,
            "cheerful" to HAPPY,
            "excited" to HAPPY,
            "warm" to HAPPY,
            "sad" to SAD,
            "sorrow" to SAD,
            "melancholic" to SAD,
            "melancholy" to SAD,
            "somber" to SAD,
            "gloomy" to SAD,
            "angry" to ANGRY,
            "anger" to ANGRY,
            "furious" to ANGRY,
            "intense" to ANGRY,
            "confrontational" to ANGRY,
            "fearful" to FEARFUL,
            "fear" to FEARFUL,
            "scared" to FEARFUL,
            "anxious" to FEARFUL,
            "tense" to FEARFUL,
            "suspense" to FEARFUL,
            "suspenseful" to FEARFUL,
            "disgusted" to DISGUSTED,
            "disgust" to DISGUSTED,
            "scornful" to DISGUSTED,
            "contempt" to DISGUSTED,
            "surprised" to SURPRISED,
            "surprise" to SURPRISED,
            "shocked" to SURPRISED,
            "astonished" to SURPRISED,
            "neutral" to NEUTRAL,
            "calm" to NEUTRAL,
            "normal" to NEUTRAL
        )

        private val CHINESE_SEMANTIC_RULES: List<Pair<CanonicalTtsEmotion, List<String>>> = listOf(
            FEARFUL to listOf(
                "紧张", "悬念", "恐惧", "害怕", "惊恐", "慌张", "焦虑", "诡异",
                "阴森", "危机", "惊悚", "窒息", "颤抖", "悬疑", "不安", "惊惧"
            ),
            ANGRY to listOf(
                "高压", "对峙", "愤怒", "暴怒", "冲突", "激烈", "怒火", "爆发",
                "质问", "威胁", "狠厉", "决裂", "剑拔弩张", "肃杀", "激昂", "怒斥"
            ),
            SAD to listOf(
                "沉静", "苍凉", "悲伤", "哀伤", "难过", "绝望", "凄凉", "忧郁",
                "哭泣", "心碎", "落寞", "悲痛", "伤感", "压抑", "孤独", "萧瑟", "悲凉"
            ),
            HAPPY to listOf(
                "喜悦", "开心", "欢快", "欣喜", "甜蜜", "温暖", "轻松", "幸福",
                "兴奋", "雀跃", "愉悦", "浪漫", "温馨", "喜庆", "欢喜", "明快"
            ),
            SURPRISED to listOf(
                "震惊", "惊讶", "惊愕", "错愕", "诧异", "意外", "震撼", "吃惊", "惊叹"
            ),
            DISGUSTED to listOf(
                "厌恶", "嫌弃", "鄙夷", "轻蔑", "嘲讽", "冷笑", "恶心", "反感", "不屑"
            ),
            NEUTRAL to listOf(
                "平静", "中性", "克制", "淡然", "冷静", "叙述", "旁白", "日常", "客观"
            )
        )

        fun fromApiTagOrNull(raw: String): CanonicalTtsEmotion? {
            val normalized = raw.trim().lowercase(Locale.ROOT)
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { it.apiTag == normalized }
        }

        /**
         * 将原始情绪标签（英文枚举、英文近义词或中文 `shot.emotionMood` 短语）安全归一化为 [CanonicalTtsEmotion]。
         * 若无法识别则返回 `null`，由调用方回退至台词文本情绪推断。
         */
        fun fromRawEmotionOrNull(rawEmotion: String): CanonicalTtsEmotion? {
            val trimmed = rawEmotion.trim()
            if (trimmed.isEmpty()) return null

            val lower = trimmed.lowercase(Locale.ROOT)
            ENGLISH_ALIASES[lower]?.let { return it }

            // 英文复合短语匹配（如 "tense suspense" / "angry confrontation"）
            for ((alias, emotion) in ENGLISH_ALIASES) {
                if (lower.contains(alias)) {
                    return emotion
                }
            }

            // 中文语义关键词映射（如 "紧张悬念" / "高压对峙" / "沉静苍凉" / "喜悦" / "震惊" / "厌恶"）
            for ((emotion, keywords) in CHINESE_SEMANTIC_RULES) {
                if (keywords.any { trimmed.contains(it) }) {
                    return emotion
                }
            }
            return null
        }
    }
}

data class TtsSynthesisResult(
    val audioFile: File,
    val durationMs: Long,
    val usedRemote: Boolean,
    val cacheHit: Boolean = false
)

class CloudTtsService(
    private val httpClient: OkHttpClient,
    private val audioDir: File,
    private val context: Context? = null
) {

    private val httpSupport = HttpAdapterSupport(httpClient)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val androidTtsMutex = Mutex()

    suspend fun synthesizeDialogue(
        config: TtsModelConfig,
        text: String,
        voiceId: String,
        outputBaseName: String,
        emotion: String = "",
        referenceAudioPath: String = "",
        referenceAudioUrl: String = ""
    ): TtsSynthesisResult {
        val cleanedText = preprocessPauseTags(text)
        if (cleanedText.isBlank()) {
            throw IllegalArgumentException("配音台词不能为空")
        }

        val safeBaseName = outputBaseName.trim()
            .replace(Regex("[/\\\\:*?\"<>|]"), "_")
            .ifBlank { "tts_${System.currentTimeMillis()}" }
        val rawVoice = voiceId.trim().ifBlank { config.defaultVoiceId.trim().ifBlank { "alloy" } }
        val resolvedVoice = mapInternalVoiceId(
            voiceId = rawVoice,
            provider = config.providerType,
            baseUrl = config.baseUrl,
            modelName = config.modelName
        )
        val canonicalEmotion = normalizeEmotion(emotion, cleanedText)
        val isRemoteProvider = config.providerType != TtsProviderType.LOCAL_SYNTH_TTS &&
            (config.apiKey.isNotBlank() || isFishSpeechLocalEndpoint(config))
        val useCache = isRemoteProvider || config.providerType == TtsProviderType.LOCAL_SYNTH_TTS
        val fingerprint = if (useCache) {
            computeSynthesisFingerprint(
                config = config,
                voiceId = resolvedVoice,
                canonicalEmotion = canonicalEmotion,
                text = text,
                referenceAudioPath = referenceAudioPath,
                referenceAudioUrl = referenceAudioUrl
            )
        } else {
            ""
        }

        suspend fun synthesize() = when {
            config.providerType == TtsProviderType.OPENAI_COMPAT_TTS && config.apiKey.isNotBlank() -> {
                synthesizeOpenAiCompat(
                    config = config,
                    cleanedText = cleanedText,
                    voiceId = resolvedVoice,
                    outputBaseName = safeBaseName,
                    emotion = canonicalEmotion
                )
            }

            config.providerType == TtsProviderType.FISH_SPEECH &&
                (config.apiKey.isNotBlank() || isFishSpeechLocalEndpoint(config)) -> {
                synthesizeFishSpeech(
                    config = config,
                    cleanedText = cleanedText,
                    voiceId = resolvedVoice,
                    outputBaseName = safeBaseName,
                    referenceAudioPath = referenceAudioPath
                )
            }

            config.providerType == TtsProviderType.MINIMAX_TTS && config.apiKey.isNotBlank() -> {
                synthesizeMiniMaxTts(
                    config = config,
                    cleanedText = cleanedText,
                    voiceId = resolvedVoice,
                    outputBaseName = safeBaseName,
                    emotion = canonicalEmotion.apiTag,
                    referenceAudioUrl = referenceAudioUrl
                )
            }

            config.providerType == TtsProviderType.DASHSCOPE_COSYVOICE && config.apiKey.isNotBlank() -> {
                synthesizeDashScopeCosyVoice(
                    config = config,
                    cleanedText = cleanedText,
                    voiceId = resolvedVoice,
                    outputBaseName = safeBaseName,
                    emotion = canonicalEmotion.apiTag,
                    referenceAudioUrl = referenceAudioUrl
                )
            }

            else -> {
                val pauseSegments = parsePauseSegments(text)
                if (canUseAndroidDeviceTts()) {
                    synthesizeWithAndroidTtsSegmented(
                        cleanedText = cleanedText,
                        pauseSegments = pauseSegments,
                        outputBaseName = safeBaseName,
                        speed = config.speed,
                        voiceId = rawVoice
                    ) ?: synthesizeWithAndroidTtsSegmented(
                        cleanedText = cleanedText,
                        pauseSegments = pauseSegments,
                        outputBaseName = safeBaseName,
                        speed = config.speed,
                        voiceId = rawVoice
                    ) ?: throw AdapterException(
                        504,
                        "本地系统语音合成超时或失败（已重试，单次超时 ${ANDROID_TTS_TIMEOUT_MS / 1000}s），请检查系统中文语音引擎或切换云端配音"
                    )
                } else {
                    synthesizeLocalWav(cleanedText, safeBaseName, pauseSegments)
                }
            }
        }

        if (!useCache) return synthesize()
        val key = File(ttsCacheDir(), fingerprint).canonicalPath
        val mine = CompletableDeferred<TtsSynthesisResult>()
        val other = inFlight.putIfAbsent(key, mine)
        if (other != null) {
            // A waiter never dispatches (even if writing the cache failed), and cancellation of
            // the waiter does not cancel the owner. Give each caller its own disposable output.
            val result = other.await()
            val copyName = "${safeBaseName}_${java.util.UUID.randomUUID()}"
            return tryReadFromCache(fingerprint, copyName, cleanedText, isRemoteProvider)
                ?: withContext(Dispatchers.IO) {
                    val copy = writeAudioAtomically(copyName, result.audioFile.extension) {
                        result.audioFile.copyTo(it, overwrite = true)
                    }
                    result.copy(audioFile = copy, cacheHit = true)
                }
        }
        try {
            val result = tryReadFromCache(fingerprint, safeBaseName, cleanedText, isRemoteProvider)
                ?: synthesize().also { saveToCacheAndPrune(fingerprint, it.audioFile) }
            mine.complete(result)
            return result
        } catch (failure: Throwable) {
            mine.completeExceptionally(failure)
            throw failure
        } finally {
            inFlight.remove(key, mine)
        }
    }

    internal fun computeSynthesisFingerprint(
        config: TtsModelConfig,
        voiceId: String,
        canonicalEmotion: CanonicalTtsEmotion,
        text: String,
        referenceAudioPath: String = "",
        referenceAudioUrl: String = ""
    ): String {
        val trimmedRefPath = referenceAudioPath.trim()
        val refFileMeta = if (trimmedRefPath.isNotEmpty()) {
            val refFile = File(trimmedRefPath)
            if (refFile.exists() && refFile.isFile) {
                "${refFile.length()}:${refFile.lastModified()}"
            } else {
                "missing"
            }
        } else {
            ""
        }
        val payload = buildString {
            append(config.providerType.id).append('\n')
            append(httpSupport.normalizeBaseUrl(config.baseUrl)).append('\n')
            append(config.modelName.trim()).append('\n')
            append(voiceId.trim()).append('\n')
            append(String.format(Locale.US, "%.3f", config.speed)).append('\n')
            append(canonicalEmotion.apiTag).append('\n')
            append(referenceAudioUrl.trim()).append('\n')
            append(trimmedRefPath).append('|').append(refFileMeta).append('\n')
            append(text.trim())
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte ->
            String.format(Locale.US, "%02x", byte.toInt() and 0xFF)
        }
    }

    private fun ttsCacheDir(): File = File(audioDir, TTS_CACHE_DIR_NAME)

    private suspend fun tryReadFromCache(
        fingerprint: String,
        outputBaseName: String,
        cleanedText: String,
        usedRemote: Boolean
    ): TtsSynthesisResult? = withContext(Dispatchers.IO) {
        val cacheDir = ttsCacheDir()
        if (!cacheDir.exists() || !cacheDir.isDirectory) return@withContext null
        val matchedExtAndFile = TTS_CACHE_EXTENSIONS.firstNotNullOfOrNull { ext ->
            val candidate = File(cacheDir, "$fingerprint.$ext")
            if (candidate.exists() && candidate.isFile && candidate.length() > 0L) {
                ext to candidate
            } else {
                null
            }
        } ?: return@withContext null

        val (ext, cachedFile) = matchedExtAndFile
        runCatching {
            val isolatedCopy = writeAudioAtomically(outputBaseName, ext) { tmpFile ->
                cachedFile.copyTo(tmpFile, overwrite = true)
            }
            runCatching { cachedFile.setLastModified(System.currentTimeMillis()) }
            TtsSynthesisResult(
                audioFile = isolatedCopy,
                durationMs = resolveAudioDurationMs(isolatedCopy, cleanedText),
                usedRemote = usedRemote,
                cacheHit = true
            )
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }.getOrNull()
    }

    private suspend fun saveToCacheAndPrune(fingerprint: String, sourceFile: File) = withContext(Dispatchers.IO) {
        runCatching {
            if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() <= 0L) return@runCatching
            val ext = sourceFile.extension.lowercase(Locale.ROOT)
                .takeIf { it in TTS_CACHE_EXTENSIONS }
                ?: "wav"
            val cacheDir = ttsCacheDir()
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            val targetFile = File(cacheDir, "$fingerprint.$ext")
            val tmpFile = File(cacheDir, ".$fingerprint.$ext.${System.nanoTime()}.tmp")
            try {
                sourceFile.copyTo(tmpFile, overwrite = true)
                if (targetFile.exists() && !targetFile.delete()) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                } else if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
            } finally {
                if (tmpFile.exists()) {
                    runCatching { tmpFile.delete() }
                }
            }
            pruneTtsCacheLocked(cacheDir, protectedFile = targetFile)
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
    }

    private fun pruneTtsCacheLocked(cacheDir: File, protectedFile: File) {
        val entries = cacheDir.listFiles { file ->
            file.isFile && !file.name.endsWith(".tmp")
        }?.toList().orEmpty()
        if (entries.isEmpty()) return

        var totalBytes = entries.sumOf { it.length() }
        var remainingCount = entries.size
        if (remainingCount <= TTS_CACHE_MAX_FILES && totalBytes <= TTS_CACHE_MAX_BYTES) {
            return
        }

        val protectedCanonical = runCatching { protectedFile.canonicalPath }.getOrDefault(protectedFile.absolutePath)
        val sortedOldest = entries.sortedBy { it.lastModified() }
        for (candidate in sortedOldest) {
            if (remainingCount <= TTS_CACHE_MAX_FILES && totalBytes <= TTS_CACHE_MAX_BYTES) break
            val candidateCanonical = runCatching { candidate.canonicalPath }.getOrDefault(candidate.absolutePath)
            if (candidateCanonical == protectedCanonical) continue
            val len = candidate.length()
            if (runCatching { candidate.delete() }.getOrDefault(false)) {
                remainingCount--
                totalBytes -= len
            }
        }
    }

    /**
     * 将外部传入的 `shot.emotionMood`（含中文情绪词）归一化为 7 项标准英文枚举；
     * 未命中时自动回退至 [inferEmotionFromDialogue]。
     */
    fun normalizeEmotion(rawEmotion: String, dialogueText: String = ""): CanonicalTtsEmotion {
        CanonicalTtsEmotion.fromRawEmotionOrNull(rawEmotion)?.let { return it }
        val inferred = inferEmotionFromDialogue(dialogueText)
        return CanonicalTtsEmotion.fromApiTagOrNull(inferred) ?: CanonicalTtsEmotion.NEUTRAL
    }

    /**
     * 轻量停顿与气口标签预处理：清洗 `[停顿Xms]`、`[气口]` 等导演标注，避免 TTS 直接将其作为台词朗读出来。
     * 若标签位于句中且两侧无标点，则替换为自然中文逗号停顿；若位于句首/句尾或紧邻标点则直接移除。
     */
    fun preprocessPauseTags(rawText: String): String {
        val withoutQuotes = rawText.replace("「", "").replace("」", "")
        if (withoutQuotes.isBlank()) return ""

        val sb = StringBuilder(withoutQuotes.length)
        var lastEnd = 0
        for (match in PAUSE_TAG_REGEX.findAll(withoutQuotes)) {
            val start = match.range.first
            val end = match.range.last + 1
            sb.append(withoutQuotes, lastEnd, start)

            val prevChar = sb.lastOrNull { !it.isWhitespace() }
            val nextChar = withoutQuotes.substring(end).firstOrNull { !it.isWhitespace() }
            val needsPunctuation = prevChar != null &&
                nextChar != null &&
                prevChar !in PUNCTUATION_CHARS &&
                nextChar !in PUNCTUATION_CHARS
            if (needsPunctuation) {
                sb.append('，')
            }
            lastEnd = end
        }
        sb.append(withoutQuotes, lastEnd, withoutQuotes.length)

        return sb.toString()
            .replace(Regex("[ \\t\\u3000]+"), " ")
            .replace(Regex(" *([，。！？；：、]) *"), "$1")
            .trim()
    }

    /**
     * 将含停顿/气口标签的台词解析为 `(台词片段, 句后停顿毫秒)` 列表：
     * - 保留 `[停顿500ms]`、`[pause=1.2s]` 等显式数值停顿并安全钳位至 `100L..5000L` ms；
     * - `[气口]`/`[breath]` 等呼吸标注映射为短停顿（200ms）；
     * - 无停顿标签时返回单段 `(cleanedText, 0L)`。
     */
    fun parsePauseSegments(text: String): List<Pair<String, Long>> {
        val withoutQuotes = text.replace("「", "").replace("」", "")
        if (withoutQuotes.isBlank()) return emptyList()

        val segments = mutableListOf<Pair<String, Long>>()
        var lastEnd = 0

        for (match in PAUSE_TAG_REGEX.findAll(withoutQuotes)) {
            val start = match.range.first
            val end = match.range.last + 1
            val rawChunk = normalizeSegmentText(withoutQuotes.substring(lastEnd, start))
            val pauseMs = parsePauseDurationMs(match.value)

            if (rawChunk.isNotEmpty()) {
                segments.add(rawChunk to pauseMs)
            } else if (segments.isNotEmpty() && pauseMs > 0L) {
                val lastIdx = segments.lastIndex
                val (prevText, prevPause) = segments[lastIdx]
                segments[lastIdx] = prevText to (prevPause + pauseMs).coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS)
            }
            lastEnd = end
        }

        val tail = normalizeSegmentText(withoutQuotes.substring(lastEnd))
        if (tail.isNotEmpty()) {
            segments.add(tail to 0L)
        }

        return segments
    }

    private fun normalizeSegmentText(raw: String): String =
        raw.replace(Regex("[ \\t\\u3000]+"), " ")
            .replace(Regex(" *([，。！？；：、]) *"), "$1")
            .trim()

    private fun parsePauseDurationMs(tag: String): Long {
        val inner = tag.trim()
            .removePrefix("[")
            .removePrefix("【")
            .removeSuffix("]")
            .removeSuffix("】")
            .trim()
            .lowercase(Locale.ROOT)

        if (inner == "气口" || inner == "换气" || inner == "吸气" || inner == "叹气" || inner == "breath") {
            return SHORT_BREATH_PAUSE_MS
        }

        val numMatch = PAUSE_NUMERIC_VALUE_REGEX.find(inner)
        if (numMatch != null) {
            val rawNum = numMatch.groupValues[1]
            val value = rawNum.toDoubleOrNull() ?: return DEFAULT_PAUSE_MS
            val unit = numMatch.groupValues[2].lowercase(Locale.ROOT)
            val rawMs = when (unit) {
                "s", "秒" -> (value * 1000.0).toLong()
                "ms", "毫秒" -> value.toLong()
                else -> if (rawNum.contains('.') && value <= 10.0) {
                    (value * 1000.0).toLong()
                } else {
                    value.toLong()
                }
            }
            return rawMs.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS)
        }

        return DEFAULT_PAUSE_MS
    }

    internal fun inferEmotionFromDialogue(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return "neutral"
        return when {
            ANGRY_KEYWORDS.any { trimmed.contains(it) } -> "angry"
            SURPRISED_KEYWORDS.any { trimmed.contains(it) } ||
                trimmed.contains("？！") || trimmed.contains("?!") -> "surprised"
            SAD_KEYWORDS.any { trimmed.contains(it) } -> "sad"
            HAPPY_KEYWORDS.any { trimmed.contains(it) } -> "happy"
            trimmed.contains("！") || trimmed.contains("!") -> "angry"
            else -> "neutral"
        }
    }

    internal fun supportsOpenAiInstructions(modelName: String): Boolean {
        val lower = modelName.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        return lower.contains("gpt-4o-mini-tts") ||
            lower.contains("gpt-4o-audio") ||
            lower.contains("instruct") ||
            lower.contains("tts-2")
    }

    internal data class LocalAndroidTtsProfile(
        val pitch: Float,
        val speechRate: Float,
        val preferFemale: Boolean?,
        val roleTag: String
    )

    fun mapInternalVoiceId(
        voiceId: String,
        provider: TtsProviderType
    ): String = mapInternalVoiceId(voiceId, provider, baseUrl = "", modelName = "")

    internal fun mapInternalVoiceId(
        voiceId: String,
        provider: TtsProviderType,
        baseUrl: String = "",
        modelName: String = ""
    ): String {
        val trimmed = voiceId.trim()
        if (trimmed.isEmpty()) {
            return when (provider) {
                TtsProviderType.OPENAI_COMPAT_TTS -> "alloy"
                TtsProviderType.MINIMAX_TTS -> "male-qn-qingse"
                TtsProviderType.DASHSCOPE_COSYVOICE -> "longxiaochun"
                TtsProviderType.FISH_SPEECH -> ""
                TtsProviderType.LOCAL_SYNTH_TTS -> "zh_narrator_warm"
            }
        }
        val lower = trimmed.lowercase(Locale.US)
        val isInternalToken = lower.startsWith("zh_") &&
            !lower.contains("_bigtts") &&
            !lower.contains("_mars_") &&
            !lower.contains("_moon_")
        if (!isInternalToken) {
            return trimmed
        }

        val urlAndModel = "${baseUrl.lowercase(Locale.US)} ${modelName.lowercase(Locale.US)}"
        val isEdgeCompat = urlAndModel.contains("edge")
        val isVolcCompat = urlAndModel.contains("volc") ||
            urlAndModel.contains("bytedance") ||
            urlAndModel.contains("doubao")

        return when (provider) {
            TtsProviderType.OPENAI_COMPAT_TTS -> when {
                isEdgeCompat -> mapInternalToEdgeVoice(lower)
                isVolcCompat -> mapInternalToVolcVoice(lower)
                else -> mapInternalToOpenAiVoice(lower)
            }
            TtsProviderType.MINIMAX_TTS -> mapInternalToMiniMaxVoice(lower)
            TtsProviderType.DASHSCOPE_COSYVOICE -> mapInternalToCosyVoice(lower)
            TtsProviderType.FISH_SPEECH -> trimmed
            TtsProviderType.LOCAL_SYNTH_TTS -> trimmed
        }
    }

    private fun mapInternalToOpenAiVoice(token: String): String = when (token) {
        "zh_male_calm", "zh_male_magnetic", "zh_male_elder", "zh_male_old" -> "onyx"
        "zh_male_boss", "zh_male_villain" -> "ash"
        "zh_male_young", "zh_male_youth", "zh_male_teen" -> "echo"
        "zh_female_gentle", "zh_female_warm", "zh_female_sweet", "zh_female_young" -> "nova"
        "zh_female_cold", "zh_female_dramatic", "zh_female_elder" -> "shimmer"
        "zh_narrator_warm", "zh_male_narrator_warm", "zh_narrator_calm" -> "sage"
        else -> when {
            token.contains("narrator") && token.contains("female") -> "nova"
            token.contains("narrator") -> "sage"
            token.contains("female") -> if (token.contains("cold") || token.contains("dramatic")) "shimmer" else "nova"
            token.contains("boss") || token.contains("villain") -> "ash"
            token.contains("young") || token.contains("youth") || token.contains("teen") -> "echo"
            else -> "onyx"
        }
    }

    private fun mapInternalToEdgeVoice(token: String): String = when {
        token.contains("narrator") && token.contains("female") -> "zh-CN-XiaoxiaoNeural"
        token.contains("narrator") -> "zh-CN-YunyangNeural"
        token.contains("female") && (token.contains("cold") || token.contains("dramatic")) -> "zh-CN-XiaoyiNeural"
        token.contains("female") -> "zh-CN-XiaoxiaoNeural"
        token.contains("boss") || token.contains("villain") -> "zh-CN-YunjianNeural"
        else -> "zh-CN-YunxiNeural"
    }

    private fun mapInternalToVolcVoice(token: String): String = when {
        token.contains("narrator") && token.contains("female") -> "zh_female_wenrou_moon_bigtts"
        token.contains("narrator") -> "zh_male_jingqiangkanye_moon_bigtts"
        token.contains("female") && (token.contains("cold") || token.contains("dramatic")) -> "zh_female_gaolengyujie_moon_bigtts"
        token.contains("female") -> "zh_female_wenrou_moon_bigtts"
        token.contains("boss") || token.contains("villain") -> "zh_male_badaozongcai_moon_bigtts"
        token.contains("young") || token.contains("youth") || token.contains("teen") -> "zh_male_shaonianzixin_moon_bigtts"
        else -> "zh_male_chunhou_mars_bigtts"
    }

    private fun mapInternalToMiniMaxVoice(token: String): String = when (token) {
        "zh_male_calm", "zh_male_elder", "zh_male_old" -> "male-qn-jingying"
        "zh_male_boss", "zh_male_villain" -> "male-qn-badao"
        "zh_male_young", "zh_male_youth", "zh_male_teen" -> "male-qn-qingse"
        "zh_male_magnetic" -> "male-qn-daxuesheng"
        "zh_female_gentle", "zh_female_warm" -> "female-tianmei"
        "zh_female_cold", "zh_female_dramatic", "zh_female_elder" -> "female-yujie"
        "zh_female_sweet", "zh_female_young" -> "female-shaonv"
        "zh_narrator_warm", "zh_male_narrator_warm", "zh_narrator_calm" -> "presenter_male"
        else -> when {
            token.contains("narrator") && token.contains("female") -> "presenter_female"
            token.contains("narrator") -> "presenter_male"
            token.contains("female") && (token.contains("cold") || token.contains("dramatic")) -> "female-yujie"
            token.contains("female") && (token.contains("sweet") || token.contains("young")) -> "female-shaonv"
            token.contains("female") -> "female-tianmei"
            token.contains("boss") || token.contains("villain") -> "male-qn-badao"
            token.contains("young") || token.contains("youth") || token.contains("teen") -> "male-qn-qingse"
            else -> "male-qn-jingying"
        }
    }

    private fun mapInternalToCosyVoice(token: String): String = when (token) {
        "zh_male_calm" -> "longcheng"
        "zh_male_boss", "zh_male_villain" -> "longshuo"
        "zh_male_young", "zh_male_youth", "zh_male_teen" -> "longyuan"
        "zh_male_magnetic", "zh_male_elder", "zh_male_old" -> "longlaotie"
        "zh_female_gentle", "zh_female_warm" -> "longxiaochun"
        "zh_female_cold", "zh_female_dramatic", "zh_female_elder" -> "longwan"
        "zh_female_sweet", "zh_female_young" -> "longxiaoxia"
        "zh_narrator_warm", "zh_male_narrator_warm", "zh_narrator_calm" -> "longshu"
        else -> when {
            token.contains("narrator") && token.contains("female") -> "longxiaochun"
            token.contains("narrator") -> "longshu"
            token.contains("female") && (token.contains("cold") || token.contains("dramatic")) -> "longwan"
            token.contains("female") && (token.contains("sweet") || token.contains("young")) -> "longxiaoxia"
            token.contains("female") -> "longxiaochun"
            token.contains("boss") || token.contains("villain") -> "longshuo"
            token.contains("young") || token.contains("youth") || token.contains("teen") -> "longyuan"
            else -> "longcheng"
        }
    }

    internal fun resolveLocalAndroidTtsProfile(
        voiceId: String,
        baseSpeed: Float = 1.0f
    ): LocalAndroidTtsProfile {
        val safeBaseSpeed = if (baseSpeed.isFinite()) baseSpeed.coerceIn(0.5f, 2.0f) else 1.0f
        val token = voiceId.trim().lowercase(Locale.US)
        val isNarrator = token.contains("narrator") || token.contains("旁白") || token.contains("presenter")
        val isFemale = token.contains("female") ||
            token.contains("nova") ||
            token.contains("shimmer") ||
            token.contains("shaonv") ||
            token.contains("yujie") ||
            token.contains("tianmei") ||
            token.contains("xiaochun") ||
            token.contains("xiaoxia") ||
            token.contains("女")
        val isMale = (token.contains("male") && !token.contains("female")) ||
            token.contains("onyx") ||
            token.contains("echo") ||
            token.contains("ash") ||
            token.contains("boss") ||
            token.contains("badao") ||
            token.contains("男")
        val isElder = token.contains("elder") || token.contains("old") || token.contains("老")
        val isYoung = token.contains("young") ||
            token.contains("youth") ||
            token.contains("teen") ||
            token.contains("sweet") ||
            token.contains("shaonv") ||
            token.contains("少")
        val isBossOrVillain = token.contains("boss") || token.contains("villain") || token.contains("badao")
        val isCold = token.contains("cold") || token.contains("dramatic") || token.contains("yujie")

        return when {
            isNarrator -> LocalAndroidTtsProfile(
                pitch = when {
                    isFemale -> 1.06f
                    isMale -> 0.92f
                    else -> 0.96f
                },
                speechRate = (safeBaseSpeed * 0.94f).coerceIn(0.5f, 2.0f),
                preferFemale = when {
                    isFemale -> true
                    isMale -> false
                    else -> null
                },
                roleTag = "narrator"
            )
            isElder -> LocalAndroidTtsProfile(
                pitch = if (isFemale) 0.90f else 0.80f,
                speechRate = (safeBaseSpeed * 0.88f).coerceIn(0.5f, 2.0f),
                preferFemale = if (isFemale) true else false,
                roleTag = "elder"
            )
            isFemale && isYoung -> LocalAndroidTtsProfile(
                pitch = 1.22f,
                speechRate = (safeBaseSpeed * 1.06f).coerceIn(0.5f, 2.0f),
                preferFemale = true,
                roleTag = "female_young"
            )
            isFemale && isCold -> LocalAndroidTtsProfile(
                pitch = 1.08f,
                speechRate = (safeBaseSpeed * 0.97f).coerceIn(0.5f, 2.0f),
                preferFemale = true,
                roleTag = "female_cold"
            )
            isFemale -> LocalAndroidTtsProfile(
                pitch = 1.15f,
                speechRate = (safeBaseSpeed * 1.00f).coerceIn(0.5f, 2.0f),
                preferFemale = true,
                roleTag = "female"
            )
            isYoung -> LocalAndroidTtsProfile(
                pitch = 1.06f,
                speechRate = (safeBaseSpeed * 1.05f).coerceIn(0.5f, 2.0f),
                preferFemale = false,
                roleTag = "male_young"
            )
            isBossOrVillain -> LocalAndroidTtsProfile(
                pitch = 0.84f,
                speechRate = (safeBaseSpeed * 0.94f).coerceIn(0.5f, 2.0f),
                preferFemale = false,
                roleTag = "male_boss"
            )
            isMale -> LocalAndroidTtsProfile(
                pitch = 0.90f,
                speechRate = (safeBaseSpeed * 0.98f).coerceIn(0.5f, 2.0f),
                preferFemale = false,
                roleTag = "male"
            )
            else -> LocalAndroidTtsProfile(
                pitch = 1.00f,
                speechRate = safeBaseSpeed,
                preferFemale = null,
                roleTag = "default"
            )
        }
    }

    private fun canUseAndroidDeviceTts(): Boolean {
        if (context == null) return false
        val fingerprint = Build.FINGERPRINT.orEmpty()
        return fingerprint.isNotBlank() && !fingerprint.equals("robolectric", ignoreCase = true)
    }

    private suspend fun synthesizeWithAndroidTtsSegmented(
        cleanedText: String,
        pauseSegments: List<Pair<String, Long>>,
        outputBaseName: String,
        speed: Float,
        voiceId: String = ""
    ): TtsSynthesisResult? {
        val hasPauseGaps = pauseSegments.size > 1 || pauseSegments.any { it.second > 0L }
        if (!hasPauseGaps || pauseSegments.isEmpty()) {
            return synthesizeWithAndroidTts(cleanedText, outputBaseName, speed, voiceId)
        }
        val tempFiles = mutableListOf<File>()
        return try {
            val pcmChunks = mutableListOf<ByteArray>()
            var sampleRate = 0
            var channels = 0
            var bitsPerSample = 0

            for ((index, segment) in pauseSegments.withIndex()) {
                val (segText, pauseMs) = segment
                val partName = "${outputBaseName}_seg_$index"
                val partResult = synthesizeWithAndroidTts(segText, partName, speed, voiceId)
                    ?: return synthesizeWithAndroidTts(cleanedText, outputBaseName, speed, voiceId)
                tempFiles.add(partResult.audioFile)

                val parsed = parsePcmWav(partResult.audioFile)
                    ?: return synthesizeWithAndroidTts(cleanedText, outputBaseName, speed, voiceId)
                if (sampleRate == 0) {
                    sampleRate = parsed.sampleRate
                    channels = parsed.channels
                    bitsPerSample = parsed.bitsPerSample
                } else if (parsed.sampleRate != sampleRate ||
                    parsed.channels != channels ||
                    parsed.bitsPerSample != bitsPerSample
                ) {
                    return synthesizeWithAndroidTts(cleanedText, outputBaseName, speed, voiceId)
                }
                pcmChunks.add(parsed.pcmData)
                if (pauseMs > 0L) {
                    val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
                    val silenceFrames = ((sampleRate.toLong() * pauseMs) / 1000L).toInt().coerceAtLeast(1)
                    pcmChunks.add(ByteArray(silenceFrames * channels * bytesPerSample))
                }
            }

            if (sampleRate <= 0 || channels <= 0 || bitsPerSample <= 0) {
                return synthesizeWithAndroidTts(cleanedText, outputBaseName, speed, voiceId)
            }
            val totalDataSize = pcmChunks.sumOf { it.size }
            val outFile = writeAudioAtomically(outputBaseName, "wav") { tmpFile ->
                writeWavFromPcmChunks(
                    targetFile = tmpFile,
                    sampleRate = sampleRate,
                    channels = channels,
                    bitsPerSample = bitsPerSample,
                    chunks = pcmChunks
                )
            }
            val bytesPerSecond = sampleRate.toLong() * channels * (bitsPerSample / 8).coerceAtLeast(1)
            val durationMs = if (bytesPerSecond > 0L) {
                (totalDataSize.toLong() * 1000L / bytesPerSecond).coerceAtLeast(1L)
            } else {
                resolveAudioDurationMs(outFile, cleanedText)
            }
            TtsSynthesisResult(
                audioFile = outFile,
                durationMs = durationMs,
                usedRemote = false
            )
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            tempFiles.forEach { file -> runCatching { if (file.exists()) file.delete() } }
        }
    }

    private suspend fun synthesizeWithAndroidTts(
        cleanedText: String,
        outputBaseName: String,
        speed: Float,
        voiceId: String = ""
    ): TtsSynthesisResult? = androidTtsMutex.withLock {
        withContext(Dispatchers.IO) {
            val appContext = context?.applicationContext ?: context ?: return@withContext null
            if (!audioDir.exists()) {
                audioDir.mkdirs()
            }
            val wavFile = File(audioDir, "$outputBaseName.wav")
            if (wavFile.exists()) {
                wavFile.delete()
            }

            val utteranceId = "huangguo_tts_${System.currentTimeMillis()}_${outputBaseName.hashCode()}"
            val synthesized = try {
                withTimeoutOrNull(ANDROID_TTS_TIMEOUT_MS) {
                    suspendCancellableCoroutine<Boolean> { cont ->
                        val stateLock = Any()
                        val ttsRef = AtomicReference<TextToSpeech?>(null)
                        val pendingInitStatus = AtomicReference<Int?>(null)
                        val isDisposed = AtomicBoolean(false)
                        val isResumed = AtomicBoolean(false)

                        fun shutdownOnce() {
                            val engineToRelease = synchronized(stateLock) {
                                isDisposed.set(true)
                                pendingInitStatus.set(null)
                                ttsRef.getAndSet(null)
                            }
                            if (engineToRelease != null) {
                                runCatching { engineToRelease.stop() }
                                runCatching { engineToRelease.shutdown() }
                            }
                        }

                        fun finish(success: Boolean) {
                            shutdownOnce()
                            if (isResumed.compareAndSet(false, true) && cont.isActive) {
                                cont.resume(success)
                            }
                        }

                        fun startSynthesisOnInit(engine: TextToSpeech, status: Int) {
                            if (status != TextToSpeech.SUCCESS || isDisposed.get()) {
                                finish(false)
                                return
                            }
                            runCatching {
                                val langResult = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                                if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                                    langResult == TextToSpeech.LANG_NOT_SUPPORTED
                                ) {
                                    engine.setLanguage(Locale.CHINESE)
                                }
                                val ttsProfile = resolveLocalAndroidTtsProfile(voiceId, speed)
                                runCatching {
                                    val zhVoices = engine.voices
                                        ?.filter { v ->
                                            !v.isNetworkConnectionRequired &&
                                                v.locale?.language.equals("zh", ignoreCase = true)
                                        }
                                        .orEmpty()
                                    if (zhVoices.isNotEmpty()) {
                                        val matchedVoice = when (ttsProfile.preferFemale) {
                                            true -> zhVoices.firstOrNull { v ->
                                                val n = v.name.lowercase(Locale.US)
                                                n.contains("female") || n.contains("woman") || n.contains("cmn-cn-x-ccc") || n.contains("cmn-cn-x-cce")
                                            }
                                            false -> zhVoices.firstOrNull { v ->
                                                val n = v.name.lowercase(Locale.US)
                                                n.contains("male") && !n.contains("female") || n.contains("cmn-cn-x-ccd") || n.contains("cmn-cn-x-ssa")
                                            }
                                            null -> zhVoices.firstOrNull { v ->
                                                v.locale?.country.equals("CN", ignoreCase = true)
                                            }
                                        } ?: zhVoices.firstOrNull { v ->
                                            v.locale?.country.equals("CN", ignoreCase = true)
                                        } ?: zhVoices.first()
                                        engine.voice = matchedVoice
                                    }
                                }
                                engine.setPitch(ttsProfile.pitch)
                                engine.setSpeechRate(ttsProfile.speechRate)
                                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                    override fun onStart(id: String?) = Unit

                                    override fun onDone(id: String?) {
                                        if (id == utteranceId) {
                                            finish(true)
                                        }
                                    }

                                    @Deprecated("Deprecated in Java")
                                    override fun onError(id: String?) {
                                        if (id == utteranceId) {
                                            finish(false)
                                        }
                                    }

                                    override fun onError(id: String?, errorCode: Int) {
                                        if (id == utteranceId) {
                                            finish(false)
                                        }
                                    }

                                    override fun onStop(id: String?, interrupted: Boolean) {
                                        if (id == utteranceId) {
                                            finish(false)
                                        }
                                    }
                                })
                                val synthCode = engine.synthesizeToFile(cleanedText, null, wavFile, utteranceId)
                                if (synthCode != TextToSpeech.SUCCESS) {
                                    finish(false)
                                }
                            }.onFailure {
                                finish(false)
                            }
                        }

                        cont.invokeOnCancellation {
                            isResumed.set(true)
                            shutdownOnce()
                        }

                        try {
                            val created = TextToSpeech(appContext) { status ->
                                val engine = synchronized(stateLock) {
                                    if (isDisposed.get()) {
                                        null
                                    } else {
                                        val current = ttsRef.get()
                                        if (current == null) {
                                            pendingInitStatus.set(status)
                                        }
                                        current
                                    }
                                }
                                if (engine != null) {
                                    startSynthesisOnInit(engine, status)
                                }
                            }
                            var deferredInitStatus: Int? = null
                            val disposedDuringInit = synchronized(stateLock) {
                                if (isDisposed.get()) {
                                    true
                                } else {
                                    ttsRef.set(created)
                                    deferredInitStatus = pendingInitStatus.getAndSet(null)
                                    false
                                }
                            }
                            if (disposedDuringInit) {
                                runCatching { created.stop() }
                                runCatching { created.shutdown() }
                            } else if (deferredInitStatus != null) {
                                startSynthesisOnInit(created, deferredInitStatus!!)
                            }
                        } catch (ce: CancellationException) {
                            shutdownOnce()
                            throw ce
                        } catch (e: Exception) {
                            finish(false)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                runCatching { if (wavFile.exists()) wavFile.delete() }
                throw ce
            }

            if (synthesized == true && wavFile.exists() && wavFile.length() > WAV_HEADER_SIZE_BYTES) {
                TtsSynthesisResult(
                    audioFile = wavFile,
                    durationMs = resolveAudioDurationMs(wavFile, cleanedText),
                    usedRemote = false
                )
            } else {
                runCatching {
                    if (wavFile.exists()) wavFile.delete()
                }
                null
            }
        }
    }

    private suspend fun synthesizeOpenAiCompat(
        config: TtsModelConfig,
        cleanedText: String,
        voiceId: String,
        outputBaseName: String,
        emotion: CanonicalTtsEmotion = CanonicalTtsEmotion.NEUTRAL
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        val base = httpSupport.normalizeBaseUrl(config.baseUrl).ifBlank {
            TtsProviderType.OPENAI_COMPAT_TTS.defaultBaseUrl
        }
        val endpoint = if (base.endsWith("/audio/speech", ignoreCase = true)) {
            base
        } else {
            "$base/audio/speech"
        }
        val resolvedModel = config.modelName.ifBlank { TtsProviderType.OPENAI_COMPAT_TTS.defaultModel }

        val payload = buildJsonObject {
            put("model", resolvedModel)
            put("input", cleanedText)
            put("voice", voiceId)
            put("speed", config.speed.coerceIn(0.25f, 4.0f))
            put("response_format", "mp3")
            if (supportsOpenAiInstructions(resolvedModel)) {
                put("instructions", emotion.openAiInstruction)
            }
        }.toString()

        val outFile = postAndWriteAudio(
            endpoint = endpoint,
            payload = payload,
            apiKey = config.apiKey.trim(),
            outputBaseName = outputBaseName,
            extension = "mp3"
        )
        TtsSynthesisResult(
            audioFile = outFile,
            durationMs = resolveAudioDurationMs(outFile, cleanedText),
            usedRemote = true
        )
    }

    private suspend fun synthesizeFishSpeech(
        config: TtsModelConfig,
        cleanedText: String,
        voiceId: String,
        outputBaseName: String,
        referenceAudioPath: String = ""
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        val base = httpSupport.normalizeBaseUrl(config.baseUrl).ifBlank {
            TtsProviderType.FISH_SPEECH.defaultBaseUrl
        }
        val endpoint = when {
            base.endsWith("/v1/tts", ignoreCase = true) -> base
            base.endsWith("/v1", ignoreCase = true) -> "$base/tts"
            else -> "$base/v1/tts"
        }

        val referenceAudioBase64 = referenceAudioPath.trim()
            .takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.exists() && it.isFile && it.length() in 1L..MAX_REFERENCE_AUDIO_BYTES }
            ?.let { Base64.getEncoder().encodeToString(it.readBytes()) }
            .orEmpty()

        val payload = buildJsonObject {
            put("text", cleanedText)
            put("reference_id", voiceId)
            put("format", "mp3")
            put("speed", config.speed.coerceIn(0.5f, 2.0f))
            if (referenceAudioBase64.isNotBlank()) {
                putJsonArray("references") {
                    addJsonObject {
                        put("audio", referenceAudioBase64)
                        put("text", "")
                    }
                }
            }
        }.toString()

        val outFile = postAndWriteAudio(
            endpoint = endpoint,
            payload = payload,
            apiKey = config.apiKey.trim(),
            outputBaseName = outputBaseName,
            extension = "mp3"
        )
        TtsSynthesisResult(
            audioFile = outFile,
            durationMs = resolveAudioDurationMs(outFile, cleanedText),
            usedRemote = true
        )
    }

    private suspend fun synthesizeMiniMaxTts(
        config: TtsModelConfig,
        cleanedText: String,
        voiceId: String,
        outputBaseName: String,
        emotion: String,
        referenceAudioUrl: String = ""
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        val base = httpSupport.normalizeBaseUrl(config.baseUrl).ifBlank {
            TtsProviderType.MINIMAX_TTS.defaultBaseUrl
        }
        val endpoint = if (base.endsWith("/t2a_v2", ignoreCase = true)) {
            base
        } else {
            "$base/t2a_v2"
        }
        // MiniMax 严格限定 7 项标准英文情绪枚举
        val strictEmotionTag = (CanonicalTtsEmotion.fromRawEmotionOrNull(emotion)
            ?: CanonicalTtsEmotion.NEUTRAL).apiTag

        val payload = buildJsonObject {
            put("model", config.modelName.ifBlank { TtsProviderType.MINIMAX_TTS.defaultModel })
            put("text", cleanedText)
            put("stream", false)
            putJsonObject("voice_setting") {
                put("voice_id", voiceId)
                put("speed", config.speed.coerceIn(0.5f, 2.0f))
                put("emotion", strictEmotionTag)
                val trimmedRefUrl = referenceAudioUrl.trim()
                if (trimmedRefUrl.isNotBlank()) {
                    put("reference_audio_url", trimmedRefUrl)
                }
            }
            putJsonObject("audio_setting") {
                put("format", "mp3")
                put("sample_rate", 32000)
            }
        }.toString()

        val trimmedKey = config.apiKey.trim()
        val request = buildRequestSafely(endpoint, "MiniMax TTS") {
            if (trimmedKey.isNotBlank()) {
                header("Authorization", "Bearer $trimmedKey")
            }
            header("Content-Type", "application/json")
            post(payload.toRequestBody(jsonMediaType))
        }

        val audioBytes = httpSupport.executeCancellable(request) { response ->
            val rawBody = response.body?.string().orEmpty()
            val safeRawBody = redactSensitiveText(rawBody)
            if (!response.isSuccessful) {
                throw AdapterException(
                    httpCode = response.code,
                    message = "MiniMax TTS 请求失败 HTTP ${response.code}: ${safeRawBody.take(240)}",
                    rawBody = safeRawBody
                )
            }
            val parsed = JsonPathExtractor.parseOrNull(rawBody)
                ?: throw AdapterException(
                    httpCode = response.code,
                    message = "MiniMax TTS 返回非合法 JSON: ${safeRawBody.take(240)}",
                    rawBody = safeRawBody
                )
            val statusCode = JsonPathExtractor.extractString(parsed, "base_resp.status_code").toIntOrNull()
            if (statusCode != 0) {
                val errMsg = redactSensitiveText(
                    JsonPathExtractor.firstNonBlank(
                        parsed,
                        "base_resp.status_msg",
                        "error.message",
                        "message"
                    ).ifBlank { safeRawBody.take(240) }
                )
                throw AdapterException(
                    httpCode = response.code,
                    message = "MiniMax TTS 业务错误 (status_code=${statusCode ?: "missing"}): ${errMsg.take(240)}",
                    rawBody = safeRawBody
                )
            }
            val audioHex = JsonPathExtractor.extractString(parsed, "data.audio").trim()
            if (audioHex.isBlank()) {
                throw AdapterException(
                    httpCode = response.code,
                    message = "MiniMax TTS 未返回音频数据 (data.audio 为空)",
                    rawBody = safeRawBody
                )
            }
            decodeHexAudio(audioHex, response.code, safeRawBody)
        }

        val outFile = writeAudioAtomically(outputBaseName, "mp3") { tmpFile ->
            FileOutputStream(tmpFile).use { fos ->
                fos.write(audioBytes)
            }
        }
        TtsSynthesisResult(
            audioFile = outFile,
            durationMs = resolveAudioDurationMs(outFile, cleanedText),
            usedRemote = true
        )
    }

    private suspend fun synthesizeDashScopeCosyVoice(
        config: TtsModelConfig,
        cleanedText: String,
        voiceId: String,
        outputBaseName: String,
        emotion: String,
        referenceAudioUrl: String = ""
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        val base = httpSupport.normalizeBaseUrl(config.baseUrl).ifBlank {
            TtsProviderType.DASHSCOPE_COSYVOICE.defaultBaseUrl
        }
        val suffix = "/services/aigc/multimodal-generation/generation"
        val endpoint = if (base.endsWith(suffix, ignoreCase = true)) {
            base
        } else {
            "$base$suffix"
        }
        val strictEmotionTag = (CanonicalTtsEmotion.fromRawEmotionOrNull(emotion)
            ?: CanonicalTtsEmotion.NEUTRAL).apiTag

        val outFile = executeDashScopeRequest(
            endpoint, config, cleanedText, voiceId, outputBaseName, strictEmotionTag, referenceAudioUrl
        )

        TtsSynthesisResult(
            audioFile = outFile,
            durationMs = resolveAudioDurationMs(outFile, cleanedText),
            usedRemote = true
        )
    }

    private suspend fun executeDashScopeRequest(
        endpoint: String,
        config: TtsModelConfig,
        cleanedText: String,
        voiceId: String,
        outputBaseName: String,
        emotionTag: String?,
        referenceAudioUrl: String
    ): File {
        val payload = buildJsonObject {
            put("model", config.modelName.ifBlank { TtsProviderType.DASHSCOPE_COSYVOICE.defaultModel })
            putJsonObject("input") {
                put("text", cleanedText)
                put("voice", voiceId)
                if (!emotionTag.isNullOrBlank()) {
                    put("emotion", emotionTag)
                }
            }
            putJsonObject("parameters") {
                put("format", "mp3")
                put("speech_rate", config.speed.coerceIn(0.5f, 2.0f))
                val trimmedRefUrl = referenceAudioUrl.trim()
                if (trimmedRefUrl.isNotBlank()) {
                    put("reference_audio_url", trimmedRefUrl)
                }
            }
        }.toString()

        val trimmedKey = config.apiKey.trim()
        val request = buildRequestSafely(endpoint, "CosyVoice TTS") {
            if (trimmedKey.isNotBlank()) {
                header("Authorization", "Bearer $trimmedKey")
            }
            header("Content-Type", "application/json")
            post(payload.toRequestBody(jsonMediaType))
        }

        var downloadUrl: String? = null
        var directFile: File? = null

        val retryWithoutEmotion = httpSupport.executeCancellable(request) { response ->
            // Only the original POST can reject emotion. A failed audio download must never resubmit.
            if (response.request.method == "POST" && response.code == 400 && emotionTag != null) {
                return@executeCancellable true
            }
            if (!response.isSuccessful) {
                val safeErrBody = redactSensitiveText(response.body?.string().orEmpty())
                throw AdapterException(
                    httpCode = response.code,
                    message = "CosyVoice TTS 请求失败 HTTP ${response.code}: ${safeErrBody.take(240)}",
                    rawBody = safeErrBody
                )
            }
            val body = response.body
                ?: throw AdapterException(response.code, "CosyVoice TTS 响应体为空")
            val contentType = response.header("Content-Type").orEmpty()
            val isBinaryAudioHeader = contentType.startsWith("audio/", ignoreCase = true) ||
                contentType.contains("octet-stream", ignoreCase = true)

            if (isBinaryAudioHeader) {
                directFile = writeAudioAtomically(outputBaseName, "mp3") { tmpFile ->
                    FileOutputStream(tmpFile).use { fos ->
                        body.byteStream().use { input ->
                            input.copyTo(fos)
                        }
                    }
                }
            } else {
                val rawBytes = body.bytes()
                if (rawBytes.isEmpty()) {
                    throw AdapterException(response.code, "CosyVoice TTS 返回音频数据为空")
                }
                val looksLikeJson = contentType.contains("json", ignoreCase = true) ||
                    rawBytes.firstOrNull { !it.toInt().toChar().isWhitespace() } == '{'.code.toByte()
                if (looksLikeJson) {
                    val rawText = rawBytes.toString(Charsets.UTF_8)
                    val safeRawText = redactSensitiveText(rawText)
                    val parsed = JsonPathExtractor.parseOrNull(rawText)
                        ?: throw AdapterException(
                            httpCode = response.code,
                            message = "CosyVoice TTS 返回非合法 JSON: ${safeRawText.take(240)}",
                            rawBody = safeRawText
                        )
                    val resolvedUrl = JsonPathExtractor.firstNonBlank(
                        parsed,
                        "output.audio.url",
                        "output.audio_url",
                        "data.url"
                    )
                    if (resolvedUrl.isBlank()) {
                        val errMsg = redactSensitiveText(
                            JsonPathExtractor.firstNonBlank(
                                parsed,
                                "message",
                                "output.message",
                                "code",
                                "error.message"
                            ).ifBlank { safeRawText.take(240) }
                        )
                        throw AdapterException(
                            httpCode = response.code,
                            message = "CosyVoice TTS 未返回音频地址: ${errMsg.take(240)}",
                            rawBody = safeRawText
                        )
                    }
                    downloadUrl = resolvedUrl
                } else {
                    directFile = writeAudioAtomically(outputBaseName, "mp3") { tmpFile ->
                        FileOutputStream(tmpFile).use { fos ->
                            fos.write(rawBytes)
                        }
                    }
                }
            }
            false
        }
        if (retryWithoutEmotion) {
            return executeDashScopeRequest(endpoint, config, cleanedText, voiceId, outputBaseName, null, referenceAudioUrl)
        }

        return directFile ?: downloadAudioAtomically(
            url = downloadUrl ?: throw AdapterException(200, "CosyVoice TTS 未返回有效音频"),
            outputBaseName = outputBaseName,
            extension = "mp3"
        )
    }

    private fun isFishSpeechLocalEndpoint(config: TtsModelConfig): Boolean {
        if (config.providerType != TtsProviderType.FISH_SPEECH) return false
        val base = httpSupport.normalizeBaseUrl(config.baseUrl)
        return base.isNotBlank() && LanOnlyCleartextInterceptor.isLanOrLocalUrl(base)
    }

    private fun requireValidHttpUrl(rawUrl: String, label: String): HttpUrl {
        val trimmed = rawUrl.trim()
        val parsed = trimmed.toHttpUrlOrNull()
        if (parsed == null || (!parsed.scheme.equals("http", ignoreCase = true) && !parsed.scheme.equals("https", ignoreCase = true))) {
            throw AdapterException(0, "$label 请求地址格式非法: ${redactSensitiveText(trimmed)}")
        }
        return parsed
    }

    private fun buildRequestSafely(
        rawUrl: String,
        label: String,
        configure: Request.Builder.() -> Unit
    ): Request {
        val parsedUrl = requireValidHttpUrl(rawUrl, label)
        return try {
            Request.Builder()
                .url(parsedUrl)
                .apply(configure)
                .build()
        } catch (e: IllegalArgumentException) {
            throw AdapterException(0, "$label 请求构造失败: ${redactSensitiveText(e.message.orEmpty())}")
        }
    }

    private suspend fun postAndWriteAudio(
        endpoint: String,
        payload: String,
        apiKey: String,
        outputBaseName: String,
        extension: String
    ): File {
        val trimmedKey = apiKey.trim()
        val request = buildRequestSafely(endpoint, "TTS") {
            if (trimmedKey.isNotBlank()) {
                header("Authorization", "Bearer $trimmedKey")
            }
            header("Content-Type", "application/json")
            post(payload.toRequestBody(jsonMediaType))
        }

        return httpSupport.executeCancellable(request) { response ->
            if (!response.isSuccessful) {
                val safeErrBody = redactSensitiveText(response.body?.string().orEmpty())
                throw AdapterException(
                    httpCode = response.code,
                    message = "TTS 请求失败 HTTP ${response.code}: ${safeErrBody.take(240)}",
                    rawBody = safeErrBody
                )
            }
            val body = response.body
                ?: throw AdapterException(response.code, "TTS 响应体为空")
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.contains("json", ignoreCase = true)) {
                val safeErrBody = redactSensitiveText(body.string())
                throw AdapterException(
                    httpCode = response.code,
                    message = "TTS 返回 JSON 错误而非音频流: ${safeErrBody.take(240)}",
                    rawBody = safeErrBody
                )
            }
            writeAudioAtomically(outputBaseName, extension) { tmpFile ->
                FileOutputStream(tmpFile).use { fos ->
                    body.byteStream().use { input ->
                        input.copyTo(fos)
                    }
                }
            }
        }
    }

    private suspend fun downloadAudioAtomically(
        url: String,
        outputBaseName: String,
        extension: String
    ): File {
        val downloadRequest = buildRequestSafely(url, "TTS 音频下载") {
            get()
        }
        return httpSupport.executeCancellable(downloadRequest) { response ->
            if (!response.isSuccessful) {
                val safeErrBody = redactSensitiveText(response.body?.string().orEmpty())
                throw AdapterException(
                    httpCode = response.code,
                    message = "TTS 音频下载失败 HTTP ${response.code}: ${safeErrBody.take(240)}",
                    rawBody = safeErrBody
                )
            }
            val body = response.body
                ?: throw AdapterException(response.code, "TTS 下载响应体为空")
            writeAudioAtomically(outputBaseName, extension) { tmpFile ->
                FileOutputStream(tmpFile).use { fos ->
                    body.byteStream().use { input ->
                        input.copyTo(fos)
                    }
                }
            }
        }
    }

    private fun writeAudioAtomically(
        outputBaseName: String,
        extension: String,
        writer: (File) -> Unit
    ): File {
        if (!audioDir.exists()) {
            audioDir.mkdirs()
        }
        val outFile = File(audioDir, "$outputBaseName.$extension")
        val tmpFile = File(audioDir, "${outputBaseName}_${System.nanoTime()}.$extension.tmp")
        try {
            writer(tmpFile)
            if (!tmpFile.exists() || tmpFile.length() == 0L) {
                throw AdapterException(200, "TTS 返回音频数据为空")
            }
            if (outFile.exists() && !outFile.delete()) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            } else if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
            return outFile
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }

    private fun decodeHexAudio(hex: String, httpCode: Int, rawBody: String): ByteArray {
        val cleanHex = hex.removePrefix("0x").removePrefix("0X").trim()
        if (cleanHex.isEmpty() || cleanHex.length % 2 != 0) {
            throw AdapterException(
                httpCode = httpCode,
                message = "MiniMax TTS 返回的十六进制音频长度非法",
                rawBody = rawBody
            )
        }
        val result = ByteArray(cleanHex.length / 2)
        var i = 0
        while (i < cleanHex.length) {
            val high = Character.digit(cleanHex[i], 16)
            val low = Character.digit(cleanHex[i + 1], 16)
            if (high == -1 || low == -1) {
                throw AdapterException(
                    httpCode = httpCode,
                    message = "MiniMax TTS 返回的十六进制音频包含非法字符",
                    rawBody = rawBody
                )
            }
            result[i / 2] = ((high shl 4) + low).toByte()
            i += 2
        }
        return result
    }

    private suspend fun synthesizeLocalWav(
        cleanedText: String,
        outputBaseName: String,
        pauseSegments: List<Pair<String, Long>> = emptyList()
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        if (!audioDir.exists()) {
            audioDir.mkdirs()
        }
        val hasPauseGaps = pauseSegments.size > 1 || pauseSegments.any { it.second > 0L }
        if (!hasPauseGaps) {
            val durationMs = estimateDurationMs(cleanedText)
            val outFile = writeAudioAtomically(outputBaseName, "wav") { tmpFile ->
                writePcm16MonoWav(tmpFile, durationMs)
            }
            return@withContext TtsSynthesisResult(
                audioFile = outFile,
                durationMs = durationMs,
                usedRemote = false
            )
        }

        val segmentPlan = pauseSegments.map { (segText, pauseMs) ->
            val segDurationMs = if (pauseSegments.size == 1) {
                estimateDurationMs(segText)
            } else {
                estimateSegmentDurationMs(segText)
            }
            segDurationMs to pauseMs.coerceAtLeast(0L)
        }
        val totalDurationMs = segmentPlan.sumOf { it.first + it.second }.coerceAtLeast(1L)
        val outFile = writeAudioAtomically(outputBaseName, "wav") { tmpFile ->
            writePcm16MonoWavWithPauses(tmpFile, segmentPlan)
        }
        TtsSynthesisResult(
            audioFile = outFile,
            durationMs = totalDurationMs,
            usedRemote = false
        )
    }

    private fun estimateSegmentDurationMs(segmentText: String): Long =
        (segmentText.length * 260L).coerceIn(400L, 9000L)

    private fun writePcm16MonoWavWithPauses(
        targetFile: File,
        segments: List<Pair<Long, Long>>
    ) {
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val bytesPerSample = bitsPerSample / 8
        val chunks = mutableListOf<ByteArray>()

        for ((speechMs, pauseMs) in segments) {
            val speechSamples = ((sampleRate * speechMs) / 1000L).toInt().coerceAtLeast(1)
            chunks.add(generateSoftTonePcm16(speechSamples, sampleRate))
            if (pauseMs > 0L) {
                val silenceSamples = ((sampleRate * pauseMs) / 1000L).toInt().coerceAtLeast(1)
                chunks.add(ByteArray(silenceSamples * channels * bytesPerSample))
            }
        }

        writeWavFromPcmChunks(
            targetFile = targetFile,
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            chunks = chunks
        )
    }

    private fun generateSoftTonePcm16(numSamples: Int, sampleRate: Int): ByteArray {
        val pcmBytes = ByteArray(numSamples * 2)
        val pcmBuffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val fadeSamples = min(numSamples / 10, 800).coerceAtLeast(1)
        val baseAmplitude = 180.0
        val freqHz = 220.0

        for (i in 0 until numSamples) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > numSamples - fadeSamples -> (numSamples - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val sample = (sin(2.0 * PI * freqHz * i / sampleRate) * baseAmplitude * env)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            pcmBuffer.putShort(sample)
        }
        return pcmBytes
    }

    private data class ParsedPcmWav(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val pcmData: ByteArray
    )

    private fun parsePcmWav(file: File): ParsedPcmWav? {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.size < 44) return null
        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val wave = String(bytes, 8, 4, Charsets.US_ASCII)
        if (riff != "RIFF" || wave != "WAVE") return null

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSize = 0

        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = buf.getInt(offset + 4)
            val chunkStart = offset + 8
            if (chunkSize < 0 || chunkStart + chunkSize > bytes.size) break
            when (chunkId) {
                "fmt " -> if (chunkSize >= 16) {
                    audioFormat = buf.getShort(chunkStart).toInt() and 0xFFFF
                    channels = buf.getShort(chunkStart + 2).toInt() and 0xFFFF
                    sampleRate = buf.getInt(chunkStart + 4)
                    bitsPerSample = buf.getShort(chunkStart + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataOffset = chunkStart
                    dataSize = chunkSize
                    break
                }
            }
            offset = chunkStart + chunkSize + (chunkSize and 1)
        }

        if (audioFormat != 1 || channels <= 0 || sampleRate <= 0 || bitsPerSample <= 0 || dataOffset < 0) {
            return null
        }
        return ParsedPcmWav(
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            pcmData = bytes.copyOfRange(dataOffset, dataOffset + dataSize)
        )
    }

    private fun writeWavFromPcmChunks(
        targetFile: File,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        chunks: List<ByteArray>
    ) {
        val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
        val dataSize = chunks.sumOf { it.size }
        val byteRate = sampleRate * channels * bytesPerSample
        val blockAlign = channels * bytesPerSample

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        FileOutputStream(targetFile).use { fos ->
            fos.write(header)
            for (chunk in chunks) {
                fos.write(chunk)
            }
        }
    }

    private fun writePcm16MonoWav(targetFile: File, durationMs: Long) {
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val bytesPerSample = bitsPerSample / 8
        val numSamples = ((sampleRate * durationMs) / 1000L).toInt().coerceAtLeast(1)
        val dataSize = numSamples * channels * bytesPerSample
        val byteRate = sampleRate * channels * bytesPerSample
        val blockAlign = channels * bytesPerSample

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1.toShort()) // AudioFormat = 1 (PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        val pcmBytes = ByteArray(dataSize)
        val pcmBuffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val fadeSamples = min(numSamples / 10, 800).coerceAtLeast(1)
        val baseAmplitude = 180.0 // Very soft low-amplitude tone for clean Media3 muxing
        val freqHz = 220.0

        for (i in 0 until numSamples) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > numSamples - fadeSamples -> (numSamples - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val sample = (sin(2.0 * PI * freqHz * i / sampleRate) * baseAmplitude * env)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            pcmBuffer.putShort(sample)
        }

        FileOutputStream(targetFile).use { fos ->
            fos.write(header)
            fos.write(pcmBytes)
        }
    }

    private fun resolveAudioDurationMs(audioFile: File, cleanedText: String): Long {
        val probed = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(audioFile.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
        return if (probed != null && probed > 0L) probed else estimateDurationMs(cleanedText)
    }

    private fun estimateDurationMs(cleanedText: String): Long =
        (cleanedText.length * 260L).coerceIn(1800L, 9000L)

    companion object {
        private val inFlight = ConcurrentHashMap<String, CompletableDeferred<TtsSynthesisResult>>()
        internal const val ANDROID_TTS_TIMEOUT_MS = 25_000L
        private const val TTS_CACHE_DIR_NAME = "tts_cache"
        private const val TTS_CACHE_MAX_FILES = 200
        private const val TTS_CACHE_MAX_BYTES = 150L * 1024L * 1024L
        private val TTS_CACHE_EXTENSIONS = listOf("wav", "mp3", "ogg")
        private const val WAV_HEADER_SIZE_BYTES = 44L
        private const val MAX_REFERENCE_AUDIO_BYTES = 5_000_000L
        private const val MIN_PAUSE_MS = 100L
        private const val MAX_PAUSE_MS = 5000L
        private const val SHORT_BREATH_PAUSE_MS = 200L
        private const val DEFAULT_PAUSE_MS = 400L
        private val PAUSE_NUMERIC_VALUE_REGEX = Regex("""(\d+(?:\.\d+)?)\s*(ms|s|毫秒|秒)?""", RegexOption.IGNORE_CASE)
        private val ANGRY_KEYWORDS = listOf("滚", "闭嘴", "住手", "放肆", "杀", "愤怒")
        private val SURPRISED_KEYWORDS = listOf("什么", "不可能", "竟然", "怎么会")
        private val SAD_KEYWORDS = listOf("对不起", "哭", "再见", "离开", "原谅", "痛")
        private val HAPPY_KEYWORDS = listOf("哈哈", "太好了", "恭喜", "爱你", "终于")
        private val PAUSE_TAG_REGEX = Regex(
            pattern = """[\[【]\s*(?:停顿\s*(?:\d+(?:\.\d+)?\s*(?:ms|s|毫秒|秒)?)?|气口|换气|吸气|叹气|pause(?:\s*[=:]?\s*\d+(?:\.\d+)?\s*(?:ms|s)?)?|break(?:\s*[=:]?\s*\d+(?:\.\d+)?\s*(?:ms|s)?)?|breath)\s*[\]】]""",
            option = RegexOption.IGNORE_CASE
        )
        private val PUNCTUATION_CHARS = setOf(
            '，', '。', '！', '？', '；', '：', '、', '…', '—',
            ',', '.', '!', '?', ';', ':'
        )
    }
}
