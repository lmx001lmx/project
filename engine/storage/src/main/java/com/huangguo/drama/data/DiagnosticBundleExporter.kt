package com.huangguo.drama.data

import android.content.Context
import android.os.Build
import com.huangguo.drama.engine.storage.BuildConfig
import com.huangguo.drama.data.local.ConfigHealthState
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.model.TaskLogEntry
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
 * 收集脱敏配置摘要、滚动崩溃日志与失败任务日志，
 * 经统一正则脱敏后打包为 `huangguo_diag_*.zip`。
 */
object DiagnosticBundleExporter {

    const val CRASH_LOGS_DIR_NAME = "crash_logs"
    const val DIAGNOSTICS_DIR_NAME = "diagnostics"
    internal const val MAX_SINGLE_LOG_CHARS = 256 * 1024
    private const val MAX_FAILED_TASK_LOGS = 200

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun sanitizeText(raw: String): String = com.huangguo.drama.security.SecretRedactor.redact(raw)
    /**
     * 写入一份滚动崩溃日志并自动按最新时间裁剪保留数量。
     */
    fun writeRollingCrashLog(
        appFilesDir: File,
        reportText: String,
        maxFiles: Int = EngineRuntimeBridge.MAX_ROLLING_CRASH_LOGS,
        timestampMs: Long = System.currentTimeMillis()
    ): File {
        val dir = File(appFilesDir, CRASH_LOGS_DIR_NAME).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timestampMs))
        val target = File(dir, "crash_$stamp.log")
        val tmp = File(dir, ".crash_${stamp}_${java.util.UUID.randomUUID()}.tmp")
        try {
            tmp.writeText(reportText, Charsets.UTF_8)
            try {
                java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }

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
    ): Result<DiagnosticBundleResult> = withContext(Dispatchers.IO) {
        try {
            val appFilesDir = (context.applicationContext ?: context).filesDir
            if (!outputDir.exists()) {
                outputDir.mkdirs()
            }

            val timestampStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val zipFile = File(outputDir, "huangguo_diag_$timestampStr.zip")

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
                        id = sanitizeText(entry.id),
                        timestamp = entry.timestamp,
                        providerName = sanitizeText(entry.providerName),
                        shotId = sanitizeText(entry.shotId),
                        action = sanitizeText(entry.action),
                        httpCode = entry.httpCode,
                        message = sanitizeText(entry.message),
                        rawSnippet = sanitizeText(entry.rawSnippet)
                    )
                }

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
                    writeZipTextEntry(zos, "config_summary_sanitized.json", sanitizedConfigJson, includedEntries)
                    writeZipTextEntry(zos, "failed_task_logs.json", failedTasksJson, includedEntries)
                    val slots = ((context.applicationContext as? EngineStorageHost) ?: EngineRuntimeBridge.storageHost)?.agentModelSlotStore
                    if (slots != null) {
                        val summary = kotlinx.serialization.json.buildJsonObject {
                            com.huangguo.drama.agent.AgentModelSlot.entries.forEach { slot ->
                                val profile = slots.registryState.value.profileFor(slot)
                                put(slot.name, kotlinx.serialization.json.buildJsonObject {
                                    put("configured", kotlinx.serialization.json.JsonPrimitive(profile != null))
                                    put("provider", kotlinx.serialization.json.JsonPrimitive(profile?.providerKind?.name.orEmpty()))
                                    put("model", kotlinx.serialization.json.JsonPrimitive(sanitizeText(profile?.modelName.orEmpty())))
                                    put("has_api_key", kotlinx.serialization.json.JsonPrimitive(profile?.let { slots.hasApiKey(it.apiKeyAlias) } == true))
                                    put("thinking_enabled", kotlinx.serialization.json.JsonPrimitive(profile?.thinkingEnabled == true))
                                    put("thinking_effort", kotlinx.serialization.json.JsonPrimitive(profile?.thinkingEffort?.name.orEmpty()))
                                })
                            }
                        }
                        writeZipTextEntry(zos, "agent_slots_sanitized.json", summary.toString(), includedEntries)
                    }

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
        val lastCrash = File(appFilesDir, EngineRuntimeBridge.CRASH_LOG_FILE_NAME)
        if (lastCrash.exists() && lastCrash.isFile && lastCrash.length() > 0L) {
            result += "crash_logs/${EngineRuntimeBridge.CRASH_LOG_FILE_NAME}" to lastCrash
        }
        val rollingDir = File(appFilesDir, CRASH_LOGS_DIR_NAME)
        if (rollingDir.exists() && rollingDir.isDirectory) {
            val rollingFiles = rollingDir.listFiles { f -> f.isFile && f.length() > 0L }
                .orEmpty()
                .sortedByDescending { it.lastModified() }
                .take(EngineRuntimeBridge.MAX_ROLLING_CRASH_LOGS)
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

    fun readBoundedText(file: File, maxChars: Int = MAX_SINGLE_LOG_CHARS): String {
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

}
