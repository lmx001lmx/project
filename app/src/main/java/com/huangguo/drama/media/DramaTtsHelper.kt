package com.huangguo.drama.media

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

class DramaTtsHelper(context: Context) {
    private var tts: TextToSpeech? = null
    private var isReady = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale.SIMPLIFIED_CHINESE)
                isReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
    }

    fun speakDialogue(text: String) {
        if (!isReady || text.isBlank()) return
        val cleaned = text.replace("「", "").replace("」", "").trim()
        tts?.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, "shot_${System.currentTimeMillis()}")
    }

    fun stop() {
        tts?.stop()
    }

    fun release() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
