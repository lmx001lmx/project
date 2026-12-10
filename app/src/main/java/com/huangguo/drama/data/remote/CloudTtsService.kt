package com.huangguo.drama.data.remote

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import kotlinx.coroutines.CancellationException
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale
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
    val usedRemote: Boolean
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
        val resolvedVoice = voiceId.trim().ifBlank { config.defaultVoiceId.trim().ifBlank { "alloy" } }
        val canonicalEmotion = normalizeEmotion(emotion, cleanedText)

        return when {
            config.providerType == TtsProviderType.OPENAI_COMPAT_TTS && config.apiKey.isNotBlank() -> {
                synthesizeOpenAiCompat(
                    config = config,
                    cleanedText = cleanedText,
                    voiceId = resolvedVoice,
                    outputBaseName = safeBaseName,
                    emotion = canonicalEmotion
                )
            }

            config.providerType == TtsProviderType.FISH_SPEECH && config.apiKey.isNotBlank() -> {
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
                if (canUseAndroidDeviceTts()) {
                    synthesizeWithAndroidTts(cleanedText, safeBaseName, config.speed)
                        ?: synthesizeLocalWav(cleanedText, safeBaseName)
                } else {
                    synthesizeLocalWav(cleanedText, safeBaseName)
                }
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

    private fun canUseAndroidDeviceTts(): Boolean {
        if (context == null) return false
        val fingerprint = Build.FINGERPRINT.orEmpty()
        return fingerprint.isNotBlank() && !fingerprint.equals("robolectric", ignoreCase = true)
    }

    private suspend fun synthesizeWithAndroidTts(
        cleanedText: String,
        outputBaseName: String,
        speed: Float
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
                        val isDisposed = AtomicBoolean(false)
                        val isResumed = AtomicBoolean(false)

                        fun shutdownOnce() {
                            val engineToRelease = synchronized(stateLock) {
                                isDisposed.set(true)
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

                        cont.invokeOnCancellation {
                            isResumed.set(true)
                            shutdownOnce()
                        }

                        try {
                            val created = TextToSpeech(appContext) { status ->
                                val engine = synchronized(stateLock) {
                                    if (isDisposed.get()) null else ttsRef.get()
                                }
                                if (status != TextToSpeech.SUCCESS || engine == null) {
                                    finish(false)
                                    return@TextToSpeech
                                }
                                runCatching {
                                    val langResult = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                                    if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                                        langResult == TextToSpeech.LANG_NOT_SUPPORTED
                                    ) {
                                        engine.setLanguage(Locale.CHINESE)
                                    }
                                    engine.setSpeechRate(speed.coerceIn(0.5f, 2.0f))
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
                            val disposedDuringInit = synchronized(stateLock) {
                                if (isDisposed.get()) {
                                    true
                                } else {
                                    ttsRef.set(created)
                                    false
                                }
                            }
                            if (disposedDuringInit) {
                                runCatching { created.stop() }
                                runCatching { created.shutdown() }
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

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey.trim()}")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        val audioBytes = httpSupport.executeCancellable(request) { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw AdapterException(
                    httpCode = response.code,
                    message = "MiniMax TTS 请求失败 HTTP ${response.code}: ${rawBody.take(240)}",
                    rawBody = rawBody
                )
            }
            val parsed = JsonPathExtractor.parseOrNull(rawBody)
                ?: throw AdapterException(
                    httpCode = response.code,
                    message = "MiniMax TTS 返回非合法 JSON: ${rawBody.take(240)}",
                    rawBody = rawBody
                )
            val statusCode = JsonPathExtractor.extractString(parsed, "base_resp.status_code").toIntOrNull()
            if (statusCode != 0) {
                val errMsg = JsonPathExtractor.firstNonBlank(
                    parsed,
                    "base_resp.status_msg",
                    "error.message",
                    "message"
                ).ifBlank { rawBody.take(240) }
                throw AdapterException(
                    httpCode = response.code,
                    message = "MiniMax TTS 业务错误 (status_code=${statusCode ?: "missing"}): $errMsg",
                    rawBody = rawBody
                )
            }
            val audioHex = JsonPathExtractor.extractString(parsed, "data.audio").trim()
            if (audioHex.isBlank()) {
                throw AdapterException(
                    httpCode = response.code,
                    message = "MiniMax TTS 未返回音频数据 (data.audio 为空)",
                    rawBody = rawBody
                )
            }
            decodeHexAudio(audioHex, response.code, rawBody)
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

        val outFile = try {
            executeDashScopeRequest(
                endpoint = endpoint,
                config = config,
                cleanedText = cleanedText,
                voiceId = voiceId,
                outputBaseName = outputBaseName,
                emotionTag = strictEmotionTag,
                referenceAudioUrl = referenceAudioUrl
            )
        } catch (e: AdapterException) {
            // 部分 CosyVoice 音色不支持 emotion 参数时会返回 HTTP 400，自动剥离 emotion 重试一次
            if (e.httpCode == 400) {
                executeDashScopeRequest(
                    endpoint = endpoint,
                    config = config,
                    cleanedText = cleanedText,
                    voiceId = voiceId,
                    outputBaseName = outputBaseName,
                    emotionTag = null,
                    referenceAudioUrl = referenceAudioUrl
                )
            } else {
                throw e
            }
        }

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

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey.trim()}")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        var downloadUrl: String? = null
        var directFile: File? = null

        httpSupport.executeCancellable(request) { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty()
                throw AdapterException(
                    httpCode = response.code,
                    message = "CosyVoice TTS 请求失败 HTTP ${response.code}: ${errBody.take(240)}",
                    rawBody = errBody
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
                    val parsed = JsonPathExtractor.parseOrNull(rawText)
                        ?: throw AdapterException(
                            httpCode = response.code,
                            message = "CosyVoice TTS 返回非合法 JSON: ${rawText.take(240)}",
                            rawBody = rawText
                        )
                    val resolvedUrl = JsonPathExtractor.firstNonBlank(
                        parsed,
                        "output.audio.url",
                        "output.audio_url",
                        "data.url"
                    )
                    if (resolvedUrl.isBlank()) {
                        val errMsg = JsonPathExtractor.firstNonBlank(
                            parsed,
                            "message",
                            "output.message",
                            "code",
                            "error.message"
                        ).ifBlank { rawText.take(240) }
                        throw AdapterException(
                            httpCode = response.code,
                            message = "CosyVoice TTS 未返回音频地址: $errMsg",
                            rawBody = rawText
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
        }

        return directFile ?: downloadAudioAtomically(
            url = downloadUrl ?: throw AdapterException(200, "CosyVoice TTS 未返回有效音频"),
            outputBaseName = outputBaseName,
            extension = "mp3"
        )
    }

    private suspend fun postAndWriteAudio(
        endpoint: String,
        payload: String,
        apiKey: String,
        outputBaseName: String,
        extension: String
    ): File {
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        return httpSupport.executeCancellable(request) { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty()
                throw AdapterException(
                    httpCode = response.code,
                    message = "TTS 请求失败 HTTP ${response.code}: ${errBody.take(240)}",
                    rawBody = errBody
                )
            }
            val body = response.body
                ?: throw AdapterException(response.code, "TTS 响应体为空")
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.contains("json", ignoreCase = true)) {
                val errBody = body.string()
                throw AdapterException(
                    httpCode = response.code,
                    message = "TTS 返回 JSON 错误而非音频流: ${errBody.take(240)}",
                    rawBody = errBody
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
        val downloadRequest = Request.Builder()
            .url(url)
            .get()
            .build()
        return httpSupport.executeCancellable(downloadRequest) { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty()
                throw AdapterException(
                    httpCode = response.code,
                    message = "TTS 音频下载失败 HTTP ${response.code}: ${errBody.take(240)}",
                    rawBody = errBody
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
        val tmpFile = File(audioDir, "$outputBaseName.$extension.tmp")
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
        outputBaseName: String
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        if (!audioDir.exists()) {
            audioDir.mkdirs()
        }
        val durationMs = estimateDurationMs(cleanedText)
        val outFile = writeAudioAtomically(outputBaseName, "wav") { tmpFile ->
            writePcm16MonoWav(tmpFile, durationMs)
        }
        TtsSynthesisResult(
            audioFile = outFile,
            durationMs = durationMs,
            usedRemote = false
        )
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
        private const val ANDROID_TTS_TIMEOUT_MS = 8000L
        private const val WAV_HEADER_SIZE_BYTES = 44L
        private const val MAX_REFERENCE_AUDIO_BYTES = 5_000_000L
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
