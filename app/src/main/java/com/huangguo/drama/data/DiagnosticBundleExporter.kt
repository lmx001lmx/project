package com.huangguo.drama.data

import android.content.Context
import android.os.Build
import com.huangguo.drama.BuildConfig
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.local.ConfigHealthState
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.media.CodecCapabilityInfo
import com.huangguo.drama.media.DeviceCodecDiagnostics
import com.huangguo.drama.media.DeviceCodecReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class DiagnosticBundleResult(
    val zipFile: File,
    val includedEntries: List<String>,
    val crashLogCount: Int,
    val failedTaskCount: Int,
    val totalBytes: Long
)

@Serializable
private data class DiagnosticManifest(
    val formatVersion: Int = 1,
    val generatedAt: String,
    val appVersionName: String,
    val appVersionCode: Int,
    val deviceManufacturer: String,
    val deviceModel: String,
    val androidSdkInt: Int,
    val configHealthStatus: String,
    val configHealthMessage: String,
    val crashLogCount: Int,
    val failedTaskCount: Int,
    val redactionApplied: Boolean = true
)

@Serializable
private data class SerializableCodecCapability(
    val mimeType: String,
    val codecName: String,
    val isHardwareAccelerated: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFrameRate: Int,
    val maxBitrateBps: Int
)

@Serializable
private data class SerializableCodecDiagnostics(
    val summaryText: String,
    val hasHardwareH264: Boolean,
    val hasHardwareHevc: Boolean,
    val maxSafeWidth: Int,
    val maxSafeHeight: Int,
    val maxSafeFps: Int,
    val h264Encoders: List<SerializableCodecCapability>,
    val hevcEncoders: List<SerializableCodecCapability>,
    val aacEncoders: List<SerializableCodecCapability>
)

@Serializable
private data class SanitizedFailedTaskLog(
    val id: String,
    val timestamp: Long,
    val providerName: String,
    val shotId: String,
    val action: String,
    val httpCode: Int,
    val message: String,
    val rawSnippet: String
)

/**
 * 一键故障诊断包导出器（P0-F2）：
 * 收集设备编解码体检、脱敏配置摘要、滚动崩溃日志与失败任务日志，
 * 经统一正则脱敏后打包为 `huangguo_diag_*.zip`。
 */
object DiagnosticBundleExporter {

    const val CRASH_LOGS_DIR_NAME = "crash_logs"
    const val DIAGNOSTICS_DIR_NAME = "diagnostics"
    private const val MAX_ROLLING_CRASH_FILES = 10
    internal const val MAX_SINGLE_LOG_CHARS = 256 * 1024
    private const val MAX_FAILED_TASK_LOGS = 200

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val AUTH_HEADER_REGEX = Regex(
        pattern = """(?i)(Authorization\s*[:=]\s*(?:Bearer|Basic|Token)\s+)[^\s"',;\}\]]+"""
    )
    private val BEARER_TOKEN_REGEX = Regex(
        pattern = """(?i)\b(Bearer\s+)[A-Za-z0-9._~+/=-]{8,}"""
    )
    private val JWT_REGEX = Regex(
        pattern = """\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b"""
    )
    private val PREFIX_SECRET_KEY_REGEX = Regex(
        pattern = """\b(?:sk|ak|rk|pk|ghp|gho|xoxb|xoxp)[-_][A-Za-z0-9_-]{8,}\b"""
    )
    private val GOOGLE_API_KEY_REGEX = Regex(
        pattern = """\bAIza[0-9A-Za-z_-]{20,}\b"""
    )
    private val JSON_SECRET_FIELD_REGEX = Regex(
        pattern = """(?i)("?(?:api[_-]?key|secondary[_-]?key|secret[_-]?key|secret|access[_-]?token|refresh[_-]?token|password|passphrase|x-api-key|token)"?\s*[:=]\s*")([^"]+)(")"""
    )
    private val QUERY_SECRET_PARAM_REGEX = Regex(
        pattern = """(?i)([?&](?:api_key|apikey|token|access_token|secret|key|password|sig|signature)=)([^&\s"']+)"""
    )
    private val KV_SECRET_REGEX = Regex(
        pattern = """(?i)\b(api[_-]?key|secondary[_-]?key|secret[_-]?key|access[_-]?token|refresh[_-]?token|password|passphrase|x-api-key|token|secret)\s*[:=]\s*([^\s"',;\}\]]+)"""
    )

    /**
     * 对任意诊断文本执行统一敏感凭证脱敏。
     */
    fun sanitizeText(raw: String): String {
        if (raw.isEmpty()) return raw
        var out = raw
        out = AUTH_HEADER_REGEX.replace(out, "$1[REDACTED]")
        out = BEARER_TOKEN_REGEX.replace(out, "$1[REDACTED]")
        out = JWT_REGEX.replace(out, "[REDACTED_JWT]")
        out = PREFIX_SECRET_KEY_REGEX.replace(out, "[REDACTED_KEY]")
        out = GOOGLE_API_KEY_REGEX.replace(out, "[REDACTED_KEY]")
        out = JSON_SECRET_FIELD_REGEX.replace(out) { match ->
            val value = match.groupValues[2]
            if (value.isBlank() || value.startsWith("[REDACTED")) {
                match.value
            } else {
                "${match.groupValues[1]}[REDACTED]${match.groupValues[3]}"
            }
        }
        out = QUERY_SECRET_PARAM_REGEX.replace(out, "$1[REDACTED]")
        out = KV_SECRET_REGEX.replace(out) { match ->
            val value = match.groupValues[2]
            if (value.startsWith("[REDACTED")) {
                match.value
            } else {
                "${match.groupValues[1]}=[REDACTED]"
            }
        }
        return out
    }

    /**
     * 写入一份滚动崩溃日志并自动按最新时间裁剪保留数量。
     */
    fun writeRollingCrashLog(
        appFilesDir: File,
        reportText: String,
        maxFiles: Int = MAX_ROLLING_CRASH_FILES,
        timestampMs: Long = System.currentTimeMillis()
    ): File {
        val dir = File(appFilesDir, CRASH_LOGS_DIR_NAME).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timestampMs))
        val target = File(dir, "crash_$stamp.log")
        target.writeText(reportText, Charsets.UTF_8)

        val keepLimit = maxFiles.coerceAtLeast(1)
        val existing = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
        if (existing.size > keepLimit) {
            existing.drop(keepLimit).forEach { runCatching { it.delete() } }
        }
        return target
    }

    suspend fun exportDiagnosticBundle(
        context: Context,
        configStore: SecureConfigStore,
        taskLogs: List<TaskLogEntry> = emptyList(),
        outputDir: File = File((context.applicationContext ?: context).filesDir, DIAGNOSTICS_DIR_NAME),
        codecReportProvider: () -> DeviceCodecReport = { DeviceCodecDiagnostics.probeDeviceCodecs() }
    ): Result<DiagnosticBundleResult> = withContext(Dispatchers.IO) {
        try {
            val appFilesDir = (context.applicationContext ?: context).filesDir
            if (!outputDir.exists()) {
                outputDir.mkdirs()
            }

            val timestampStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val zipFile = File(outputDir, "huangguo_diag_$timestampStr.zip")

            val codecReport = runCatching { codecReportProvider() }
                .getOrElse { DeviceCodecDiagnostics.probeDeviceCodecs() }
            val configHealth: ConfigHealthState = runCatching { configStore.getConfigHealthState() }
                .getOrDefault(ConfigHealthState())
            val sanitizedConfigJson = sanitizeText(
                runCatching { configStore.exportSanitizedConfigJson(includeSecrets = false) }
                    .getOrElse { "{\"error\":\"config_export_unavailable\"}" }
            )

            val crashFiles = collectCrashLogFiles(appFilesDir)
            val failedTasks = taskLogs
                .filter { !it.success }
                .sortedByDescending { it.timestamp }
                .take(MAX_FAILED_TASK_LOGS)
                .map { entry ->
                    SanitizedFailedTaskLog(
                        id = entry.id,
                        timestamp = entry.timestamp,
                        providerName = entry.providerName,
                        shotId = entry.shotId,
                        action = entry.action,
                        httpCode = entry.httpCode,
                        message = sanitizeText(entry.message),
                        rawSnippet = sanitizeText(entry.rawSnippet)
                    )
                }

            val codecJson = prettyJson.encodeToString(codecReport.toSerializable())
            val failedTasksJson = prettyJson.encodeToString(failedTasks)
            val manifest = DiagnosticManifest(
                generatedAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()),
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
                deviceManufacturer = Build.MANUFACTURER.orEmpty(),
                deviceModel = Build.MODEL.orEmpty(),
                androidSdkInt = Build.VERSION.SDK_INT,
                configHealthStatus = configHealth.status.name,
                configHealthMessage = sanitizeText(configHealth.message),
                crashLogCount = crashFiles.size,
                failedTaskCount = failedTasks.size,
                redactionApplied = true
            )
            val manifestJson = prettyJson.encodeToString(manifest)

            val includedEntries = mutableListOf<String>()
            val tmpZipFile = File(outputDir, ".${zipFile.name}.${System.nanoTime()}.tmp")
            try {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZipFile))).use { zos ->
                    writeZipTextEntry(zos, "manifest.json", manifestJson, includedEntries)
                    writeZipTextEntry(zos, "codec_diagnostics.json", codecJson, includedEntries)
                    writeZipTextEntry(zos, "config_summary_sanitized.json", sanitizedConfigJson, includedEntries)
                    writeZipTextEntry(zos, "failed_task_logs.json", failedTasksJson, includedEntries)

                    if (crashFiles.isEmpty()) {
                        writeZipTextEntry(zos, "crash_logs/README.txt", "暂无本地崩溃日志。\n", includedEntries)
                    } else {
                        for ((entryName, file) in crashFiles) {
                            val content = readBoundedText(file)
                            writeZipTextEntry(zos, entryName, sanitizeText(content), includedEntries)
                        }
                    }
                }
                if (!tmpZipFile.renameTo(zipFile)) {
                    tmpZipFile.copyTo(zipFile, overwrite = true)
                    runCatching { tmpZipFile.delete() }
                }
            } finally {
                if (tmpZipFile.exists()) {
                    runCatching { tmpZipFile.delete() }
                }
            }

            Result.success(
                DiagnosticBundleResult(
                    zipFile = zipFile,
                    includedEntries = includedEntries.toList(),
                    crashLogCount = crashFiles.size,
                    failedTaskCount = failedTasks.size,
                    totalBytes = zipFile.length()
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    private fun collectCrashLogFiles(appFilesDir: File): List<Pair<String, File>> {
        val result = mutableListOf<Pair<String, File>>()
        val lastCrash = File(appFilesDir, HuangguoApp.CRASH_LOG_FILE_NAME)
        if (lastCrash.exists() && lastCrash.isFile && lastCrash.length() > 0L) {
            result += "crash_logs/${HuangguoApp.CRASH_LOG_FILE_NAME}" to lastCrash
        }
        val rollingDir = File(appFilesDir, CRASH_LOGS_DIR_NAME)
        if (rollingDir.exists() && rollingDir.isDirectory) {
            val rollingFiles = rollingDir.listFiles { f -> f.isFile && f.length() > 0L }
                .orEmpty()
                .sortedByDescending { it.lastModified() }
                .take(MAX_ROLLING_CRASH_FILES)
            for (file in rollingFiles) {
                val safeName = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val entryPath = "crash_logs/$safeName"
                if (result.none { it.first == entryPath }) {
                    result += entryPath to file
                }
            }
        }
        return result
    }

    internal fun readBoundedText(file: File, maxChars: Int = MAX_SINGLE_LOG_CHARS): String {
        if (maxChars <= 0) return ""
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLength = raf.length()
                if (fileLength <= 0L) return@use ""
                val maxReadBytes = maxChars.toLong() * 4L
                val startOffset = (fileLength - maxReadBytes).coerceAtLeast(0L)
                val bytesToRead = (fileLength - startOffset).toInt()
                val buffer = ByteArray(bytesToRead)
                raf.seek(startOffset)
                raf.readFully(buffer)

                var startIdx = 0
                if (startOffset > 0L) {
                    while (startIdx < buffer.size && startIdx < 4 && (buffer[startIdx].toInt() and 0xC0) == 0x80) {
                        startIdx++
                    }
                }
                val decoded = String(buffer, startIdx, buffer.size - startIdx, Charsets.UTF_8)
                when {
                    startOffset > 0L -> {
                        val tail = if (decoded.length > maxChars) decoded.takeLast(maxChars) else decoded
                        val skippedBytes = startOffset + startIdx
                        "...[truncated $skippedBytes bytes]...\n$tail"
                    }
                    decoded.length > maxChars -> {
                        "...[truncated ${decoded.length - maxChars} chars]...\n" +
                            decoded.takeLast(maxChars)
                    }
                    else -> decoded
                }
            }
        }.getOrDefault("")
    }

    private fun writeZipTextEntry(
        zos: ZipOutputStream,
        entryName: String,
        content: String,
        includedEntries: MutableList<String>
    ) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
        includedEntries += entryName
    }

    private fun DeviceCodecReport.toSerializable(): SerializableCodecDiagnostics =
        SerializableCodecDiagnostics(
            summaryText = summaryText,
            hasHardwareH264 = hasHardwareH264,
            hasHardwareHevc = hasHardwareHevc,
            maxSafeWidth = maxSafeWidth,
            maxSafeHeight = maxSafeHeight,
            maxSafeFps = maxSafeFps,
            h264Encoders = h264Encoders.map { it.toSerializable() },
            hevcEncoders = hevcEncoders.map { it.toSerializable() },
            aacEncoders = aacEncoders.map { it.toSerializable() }
        )

    private fun CodecCapabilityInfo.toSerializable(): SerializableCodecCapability =
        SerializableCodecCapability(
            mimeType = mimeType,
            codecName = codecName,
            isHardwareAccelerated = isHardwareAccelerated,
            maxWidth = maxWidth,
            maxHeight = maxHeight,
            maxFrameRate = maxFrameRate,
            maxBitrateBps = maxBitrateBps
        )
}
