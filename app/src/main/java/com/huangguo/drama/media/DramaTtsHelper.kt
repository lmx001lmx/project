package com.huangguo.drama.media

import android.content.Context
import android.speech.tts.TextToSpeech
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

        val instance = synchronized(lock) {
            if (isReleased || !isReady) null else tts
        } ?: return

        val maxLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }
            .getOrDefault(DEFAULT_MAX_SPEECH_LENGTH)
            .coerceAtLeast(1)
        val safeText = if (cleaned.length > maxLen) cleaned.take(maxLen) else cleaned
        runCatching {
            instance.speak(safeText, TextToSpeech.QUEUE_FLUSH, null, "shot_${System.currentTimeMillis()}")
        }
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
