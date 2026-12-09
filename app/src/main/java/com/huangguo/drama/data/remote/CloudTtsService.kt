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
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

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

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val androidTtsMutex = Mutex()

    suspend fun synthesizeDialogue(
        config: TtsModelConfig,
        text: String,
        voiceId: String,
        outputBaseName: String
    ): TtsSynthesisResult {
        val cleanedText = text.replace("「", "").replace("」", "").trim()
        if (cleanedText.isBlank()) {
            throw IllegalArgumentException("配音台词不能为空")
        }

        val safeBaseName = outputBaseName.trim()
            .replace(Regex("[/\\\\:*?\"<>|]"), "_")
            .ifBlank { "tts_${System.currentTimeMillis()}" }
        val resolvedVoice = voiceId.trim().ifBlank { config.defaultVoiceId.trim().ifBlank { "alloy" } }

        return when {
            config.providerType == TtsProviderType.OPENAI_COMPAT_TTS && config.apiKey.isNotBlank() -> {
                synthesizeOpenAiCompat(config, cleanedText, resolvedVoice, safeBaseName)
            }

            config.providerType == TtsProviderType.FISH_SPEECH && config.apiKey.isNotBlank() -> {
                synthesizeFishSpeech(config, cleanedText, resolvedVoice, safeBaseName)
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
        outputBaseName: String
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        val base = config.baseUrl.trim().trimEnd('/').ifBlank {
            TtsProviderType.OPENAI_COMPAT_TTS.defaultBaseUrl
        }
        val endpoint = if (base.endsWith("/audio/speech", ignoreCase = true)) {
            base
        } else {
            "$base/audio/speech"
        }

        val payload = buildJsonObject {
            put("model", config.modelName.ifBlank { TtsProviderType.OPENAI_COMPAT_TTS.defaultModel })
            put("input", cleanedText)
            put("voice", voiceId)
            put("speed", config.speed.coerceIn(0.25f, 4.0f))
            put("response_format", "mp3")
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
        outputBaseName: String
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        val base = config.baseUrl.trim().trimEnd('/').ifBlank {
            TtsProviderType.FISH_SPEECH.defaultBaseUrl
        }
        val endpoint = when {
            base.endsWith("/v1/tts", ignoreCase = true) -> base
            base.endsWith("/v1", ignoreCase = true) -> "$base/tts"
            else -> "$base/v1/tts"
        }

        val payload = buildJsonObject {
            put("text", cleanedText)
            put("reference_id", voiceId)
            put("format", "mp3")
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

    private suspend fun postAndWriteAudio(
        endpoint: String,
        payload: String,
        apiKey: String,
        outputBaseName: String,
        extension: String
    ): File {
        if (!audioDir.exists()) {
            audioDir.mkdirs()
        }
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        val outFile = File(audioDir, "$outputBaseName.$extension")
        val tmpFile = File(audioDir, "$outputBaseName.$extension.tmp")
        val call = httpClient.newCall(request)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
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
                FileOutputStream(tmpFile).use { fos ->
                    body.byteStream().use { input ->
                        input.copyTo(fos)
                    }
                }
            }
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
        } catch (e: IOException) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            if (!coroutineContext.isActive) {
                throw CancellationException("TTS request cancelled", e)
            }
            throw e
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun synthesizeLocalWav(
        cleanedText: String,
        outputBaseName: String
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        if (!audioDir.exists()) {
            audioDir.mkdirs()
        }
        val durationMs = estimateDurationMs(cleanedText)
        val outFile = File(audioDir, "$outputBaseName.wav")
        writePcm16MonoWav(outFile, durationMs)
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
    }
}
