package com.huangguo.drama.data.remote

import android.media.MediaMetadataRetriever
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    private val audioDir: File
) {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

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

        val resolvedVoice = voiceId.trim().ifBlank { config.defaultVoiceId.trim().ifBlank { "alloy" } }

        return when {
            config.providerType == TtsProviderType.OPENAI_COMPAT_TTS && config.apiKey.isNotBlank() -> {
                synthesizeOpenAiCompat(config, cleanedText, resolvedVoice, outputBaseName)
            }

            config.providerType == TtsProviderType.FISH_SPEECH && config.apiKey.isNotBlank() -> {
                synthesizeFishSpeech(config, cleanedText, resolvedVoice, outputBaseName)
            }

            else -> {
                synthesizeLocalWav(cleanedText, outputBaseName)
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
        val endpoint = if (base.endsWith("/audio/speech")) base else "$base/audio/speech"

        val payload = buildJsonObject {
            put("model", config.modelName.ifBlank { TtsProviderType.OPENAI_COMPAT_TTS.defaultModel })
            put("input", cleanedText)
            put("voice", voiceId)
            put("speed", config.speed)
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
        val endpoint = if (base.endsWith("/v1/tts")) base else "$base/v1/tts"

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

    private fun postAndWriteAudio(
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
        httpClient.newCall(request).execute().use { response ->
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
            FileOutputStream(outFile).use { fos ->
                body.byteStream().copyTo(fos)
            }
        }
        if (outFile.length() == 0L) {
            throw AdapterException(200, "TTS 返回音频数据为空")
        }
        return outFile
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
}
