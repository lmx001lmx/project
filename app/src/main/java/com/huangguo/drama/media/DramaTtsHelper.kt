package com.huangguo.drama.media

import android.content.Context
import android.speech.tts.TextToSpeech
import com.huangguo.drama.data.remote.CloudTtsService
import java.util.Locale

class DramaTtsHelper(context: Context) {
    private val lock = Any()

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady = false
    @Volatile
    private var isReleased = false

    private var pendingInitStatus: Int? = null

    init {
        val appContext = context.applicationContext ?: context
        runCatching {
            val engine = TextToSpeech(appContext) { status ->
                val instanceToConfigure: TextToSpeech?
                val instanceToShutdown: TextToSpeech?
                synchronized(lock) {
                    if (isReleased) {
                        isReady = false
                        instanceToConfigure = null
                        instanceToShutdown = tts
                        tts = null
                    } else {
                        val current = tts
                        if (current == null) {
                            // OnInitListener 在构造返回前同步触发，先缓存状态待赋值后处理
                            pendingInitStatus = status
                            instanceToConfigure = null
                            instanceToShutdown = null
                        } else {
                            instanceToConfigure = current
                            instanceToShutdown = null
                        }
                    }
                }
                if (instanceToShutdown != null) {
                    shutdownQuietly(instanceToShutdown)
                    return@TextToSpeech
                }
                if (instanceToConfigure != null) {
                    applyInitStatus(instanceToConfigure, status)
                }
            }

            var bufferedStatus: Int? = null
            var shouldShutdown = false
            synchronized(lock) {
                if (isReleased) {
                    shouldShutdown = true
                } else {
                    tts = engine
                    bufferedStatus = pendingInitStatus
                    pendingInitStatus = null
                }
            }
            if (shouldShutdown) {
                shutdownQuietly(engine)
            } else {
                bufferedStatus?.let { status ->
                    applyInitStatus(engine, status)
                }
            }
        }.onFailure {
            synchronized(lock) {
                isReady = false
                pendingInitStatus = null
                tts = null
            }
        }
    }

    private fun applyInitStatus(engine: TextToSpeech, status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            synchronized(lock) {
                isReady = false
            }
            return
        }
        val languageSupported = runCatching {
            var res = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                res = engine.setLanguage(Locale.CHINESE)
            }
            res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
        }.getOrDefault(false)

        synchronized(lock) {
            isReady = !isReleased && tts === engine && languageSupported
        }
    }

    fun speakDialogue(text: String) {
        if (isReleased || !isReady || text.isBlank()) return
        val cleaned = cleanDialogueText(text)
        if (cleaned.isEmpty()) return
        synchronized(lock) {
            if (!isReleased && isReady) tts?.let { speak(it, cleaned) }
        }
    }

    /** 精确音色不可用时，沿用本地配音的音调和语速近似试听，不发起云端合成。 */
    internal fun previewNarratorVoice(
        text: String,
        voiceId: String,
        profile: CloudTtsService.LocalAndroidTtsProfile? = null
    ): String {
        val sample = cleanDialogueText(text)
        if (sample.isEmpty()) return "没有可试听的旁白内容"
        val requested = voiceId.trim()
        synchronized(lock) {
            val engine = tts?.takeIf { !isReleased && isReady } ?: return "系统中文朗读尚不可用，请检查设备语音设置"
            val previous = runCatching { engine.voice }.getOrNull()
            val installed = if (previous == null) emptyList() else runCatching {
                engine.voices.orEmpty().filter {
                    !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
                }
            }.getOrDefault(emptyList())
            val selected = installed.firstOrNull { it.name == requested }
                ?: installed.firstOrNull { voice ->
                    val name = voice.name.lowercase(Locale.US)
                    voice.locale.language == "zh" && when (profile?.preferFemale) {
                        true -> "female" in name || "woman" in name || "cmn-cn-x-ccc" in name || "cmn-cn-x-cce" in name
                        false -> ("male" in name && "female" !in name) || "cmn-cn-x-ccd" in name || "cmn-cn-x-ssa" in name
                        null -> false
                    }
                } ?: installed.firstOrNull { previous?.isNetworkConnectionRequired == true && it.locale.language == "zh" }
            val switched = selected != null && runCatching {
                engine.setVoice(selected) == TextToSpeech.SUCCESS
            }.getOrDefault(false)
            if (!switched && previous?.isNetworkConnectionRequired == true) return "请先安装离线中文朗读音色"
            try {
                if (profile != null) {
                    runCatching { engine.setPitch(profile.pitch) }
                    runCatching { engine.setSpeechRate(profile.speechRate) }
                }
                if (!speak(engine, sample)) return "系统朗读失败，请检查设备语音设置"
                return when {
                    switched && selected?.name == requested -> "使用本机音色 $requested 试听，非云端合成"
                    requested.isBlank() -> "仅使用系统默认朗读预览，非云端配音"
                    else -> "本机没有匹配音色 $requested，仅用系统朗读近似预览，非实际配音"
                }
            } finally {
                if (switched && previous != null) runCatching { engine.setVoice(previous) }
                if (profile != null) {
                    runCatching { engine.setPitch(1f) }
                    runCatching { engine.setSpeechRate(1f) }
                }
            }
        }
    }

    private fun speak(instance: TextToSpeech, cleaned: String): Boolean {
        val maxLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }
            .getOrDefault(DEFAULT_MAX_SPEECH_LENGTH)
            .takeIf { it > 0 } ?: DEFAULT_MAX_SPEECH_LENGTH
        val safeText = if (cleaned.length > maxLen) cleaned.take(maxLen) else cleaned
        return runCatching {
            instance.speak(safeText, TextToSpeech.QUEUE_FLUSH, null, "shot_${System.currentTimeMillis()}") == TextToSpeech.SUCCESS
        }.getOrDefault(false)
    }

    fun stop() {
        val instance = synchronized(lock) {
            if (isReleased) null else tts
        } ?: return
        runCatching {
            instance.stop()
        }
    }

    fun release() {
        val instance: TextToSpeech?
        synchronized(lock) {
            isReleased = true
            isReady = false
            pendingInitStatus = null
            instance = tts
            tts = null
        }
        if (instance != null) {
            shutdownQuietly(instance)
        }
    }

    private fun shutdownQuietly(instance: TextToSpeech) {
        runCatching { instance.stop() }
        runCatching { instance.shutdown() }
    }

    internal fun cleanDialogueText(text: String): String =
        text
            .replace(INVISIBLE_CHARS_REGEX, "")
            .replace("「", "")
            .replace("」", "")
            .replace(UNICODE_WHITESPACE_REGEX, " ")
            .trim()

    companion object {
        private const val DEFAULT_MAX_SPEECH_LENGTH = 4000
        private val INVISIBLE_CHARS_REGEX = Regex("[\u200B-\u200D\uFEFF]")
        private val UNICODE_WHITESPACE_REGEX = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")
    }
}
