package com.huangguo.drama.media

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

class DramaTtsHelper(context: Context) {
    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady = false
    @Volatile
    private var isReleased = false

    init {
        runCatching {
            val engine = TextToSpeech(context.applicationContext) { status ->
                if (isReleased) {
                    isReady = false
                    runCatching { tts?.shutdown() }
                    tts = null
                    return@TextToSpeech
                }
                if (status == TextToSpeech.SUCCESS) {
                    val instance = tts
                    if (instance != null) {
                        var res = instance.setLanguage(Locale.SIMPLIFIED_CHINESE)
                        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                            res = instance.setLanguage(Locale.CHINESE)
                        }
                        isReady = !isReleased &&
                            res != TextToSpeech.LANG_MISSING_DATA &&
                            res != TextToSpeech.LANG_NOT_SUPPORTED
                    }
                } else {
                    isReady = false
                }
            }
            if (isReleased) {
                runCatching { engine.shutdown() }
            } else {
                tts = engine
            }
        }.onFailure {
            isReady = false
            tts = null
        }
    }

    fun speakDialogue(text: String) {
        if (isReleased || !isReady || text.isBlank()) return
        val cleaned = cleanDialogueText(text)
        if (cleaned.isEmpty()) return
        val maxLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }
            .getOrDefault(DEFAULT_MAX_SPEECH_LENGTH)
            .coerceAtLeast(1)
        val safeText = if (cleaned.length > maxLen) cleaned.take(maxLen) else cleaned
        runCatching {
            tts?.speak(safeText, TextToSpeech.QUEUE_FLUSH, null, "shot_${System.currentTimeMillis()}")
        }
    }

    fun stop() {
        runCatching {
            tts?.stop()
        }
    }

    fun release() {
        isReleased = true
        isReady = false
        val instance = tts
        tts = null
        runCatching {
            instance?.stop()
            instance?.shutdown()
        }
    }

    internal fun cleanDialogueText(text: String): String =
        text.replace("「", "").replace("」", "").trim()

    companion object {
        private const val DEFAULT_MAX_SPEECH_LENGTH = 4000
    }
}
