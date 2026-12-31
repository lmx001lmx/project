package com.huangguo.drama.data

import android.content.Context
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageModelFamily
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * 项目级模型路由覆盖配置。
 *
 * 仅引用配置名 / 供应商 ID / 模型名，严禁存放任何明文 API Key 或鉴权令牌。
 */
@Serializable
data class ProjectModelRoutingConfig(
    val projectId: String = "",
    val videoProviderId: String = "",
    val videoModelName: String = "",
    val videoResolution: String = "",
    val imageModelName: String = "",
    val llmModelName: String = "",
    val ttsProviderType: String = "",
    val lipSyncProviderType: String = "",
    val updatedAtMs: Long = 0L,
    val imageProviderId: String = ""
) {
    fun resolveImage(global: ImageModelConfig): ImageModelConfig {
        val provider = imageProviderId.trim()
        val config = when {
            provider.isEmpty() -> global
            provider == ImageProviderType.LOCAL_KEYFRAME.id -> ImageModelConfig(
                size = global.size,
                maxRetries = global.effectiveMaxRetries(),
                maxConcurrency = global.effectiveMaxConcurrency(),
                maxConsecutiveFailures = global.effectiveMaxConsecutiveFailures()
            )
            provider == global.providerType.id && global.isReadyForRemote() -> global
            else -> error("项目指定的生图服务不可用，请在模型中心配置该服务或修改项目路由")
        }
        val model = imageModelName.trim()
        if (model.isEmpty() || provider == ImageProviderType.LOCAL_KEYFRAME.id) return config
        val changedModel = !model.equals(config.modelName.trim(), ignoreCase = true)
        val nextFamily = if (changedModel) ImageModelFamily.AUTO else config.modelFamily
        val next = config.copy(modelName = model, modelFamily = nextFamily)
        val leavingGptImage = config.gptImageGeneration() != null && next.gptImageGeneration() == null
        return if (leavingGptImage) {
            next.copy(quality = "", outputFormat = "", inputFidelity = "")
        } else {
            next
        }
    }

    /**
     * 优先按项目路由的 (imageProviderId, imageModelName) 从绘图模型库解析完整档案（含网关、API Key、画质、直传/图床、并发上限），
     * 避免把主力模型（如 Sunburst）的中转站与专属参数串漏给兜底模型（如 Agnes）。
     */
    fun resolveImage(
        global: ImageModelConfig,
        resolveMatchingProfile: (providerId: String, modelName: String) -> ImageModelConfig?
    ): ImageModelConfig {
        val provider = imageProviderId.trim()
        val model = imageModelName.trim()
        if (provider.isEmpty() && model.isEmpty()) return global
        if (provider == ImageProviderType.LOCAL_KEYFRAME.id) return resolveImage(global)
        resolveMatchingProfile(provider, model)?.let { return it }
        return resolveImage(global)
    }

    fun hasComicOverride(): Boolean =
        imageProviderId.isNotBlank() || imageModelName.isNotBlank() || llmModelName.isNotBlank()

    fun hasAnyOverride(): Boolean =
        hasComicOverride() || videoProviderId.isNotBlank() ||
            videoModelName.isNotBlank() ||
            videoResolution.isNotBlank() ||
            ttsProviderType.isNotBlank() ||
            lipSyncProviderType.isNotBlank()
}

class CorruptedProjectRoutingException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

/**
 * 项目级模型路由覆盖侧车存储引擎（`project_routing/routing_<safeId>.json`）。
 *
 * - 每个项目独立原子落盘，避免跨项目写放大。
 * - 内置密钥防泄漏校验，拒绝将明文 API Key / Bearer Token 写入路由覆盖文件。
 * - 仅当覆盖文件不存在时表示“使用全局默认配置”；若文件存在但为空、损坏或不可读，则抛出
 *   [CorruptedProjectRoutingException] 并保留原文件，阻止静默回退到全局默认配置。
 */
class ProjectModelRoutingStore(baseDir: File) {

    constructor(context: Context) : this(File(context.filesDir, DEFAULT_SUBDIR))

    private val routingDir: File =
        if (baseDir.name == DEFAULT_SUBDIR) baseDir else File(baseDir, DEFAULT_SUBDIR)

    fun getRoutingDir(): File = routingDir

    fun routingFileFor(projectId: String): File {
        val safeId = sanitizeProjectId(projectId)
        return File(routingDir, "routing_${safeId}.json")
    }

    /**
     * 读取指定项目的路由覆盖；若文件不存在则返回 `null`。
     * 若路由文件已损坏或不可读，则抛出 [CorruptedProjectRoutingException] 并保留原文件。
     */
    fun getRouting(projectId: String): ProjectModelRoutingConfig? {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return null
        val file = routingFileFor(cleanId)
        return ProjectSidecarRegistry.withCanonicalPathLock(file) {
            readFileLocked(file, cleanId)
        }
    }

    /**
     * 读取指定项目的路由覆盖；不存在时返回全默认空配置。
     */
    fun getEffectiveRouting(projectId: String): ProjectModelRoutingConfig {
        val cleanId = projectId.trim()
        return getRouting(cleanId) ?: ProjectModelRoutingConfig(projectId = cleanId)
    }

    /**
     * 保存项目级模型路由覆盖。若所有覆盖字段均为空，则清理对应侧车文件。
     */
    fun saveRouting(
        config: ProjectModelRoutingConfig,
        nowMs: Long = System.currentTimeMillis()
    ): ProjectModelRoutingConfig {
        val normalized = normalizeRouting(config).copy(
            updatedAtMs = if (nowMs > 0L) nowMs else System.currentTimeMillis()
        )
        val targetFile = routingFileFor(normalized.projectId)
        return ProjectSidecarRegistry.withCanonicalPathLock(targetFile) {
            if (normalized.hasAnyOverride()) {
                writeAtomicallyLocked(targetFile, normalized)
            } else {
                deleteRoutingLocked(targetFile)
            }
            normalized
        }
    }

    private fun normalizeRouting(config: ProjectModelRoutingConfig): ProjectModelRoutingConfig {
        val cleanId = config.projectId.trim()
        require(cleanId.isNotEmpty()) { "项目 ID 不能为空" }
        return config.copy(
            projectId = cleanId,
            videoProviderId = sanitizeRefField("videoProviderId", config.videoProviderId),
            videoModelName = sanitizeRefField("videoModelName", config.videoModelName),
            videoResolution = sanitizeRefField("videoResolution", config.videoResolution),
            imageProviderId = sanitizeRefField("imageProviderId", config.imageProviderId),
            imageModelName = sanitizeRefField("imageModelName", config.imageModelName),
            llmModelName = sanitizeRefField("llmModelName", config.llmModelName),
            ttsProviderType = sanitizeRefField("ttsProviderType", config.ttsProviderType),
            lipSyncProviderType = sanitizeRefField("lipSyncProviderType", config.lipSyncProviderType)
        )
    }

    /**
     * 清除指定项目的路由覆盖配置（回退至全局默认配置）。
     */
    fun clearRouting(projectId: String): Boolean {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return false
        val file = routingFileFor(cleanId)
        return ProjectSidecarRegistry.withCanonicalPathLock(file) {
            deleteRoutingLocked(file)
        }
    }

    private fun deleteRoutingLocked(file: File): Boolean {
        if (!file.exists()) return false
        check(file.isFile && file.delete()) { "清除项目模型路由失败，请检查存储后重试" }
        return true
    }

    /**
     * 列出当前目录下所有有效的项目级路由覆盖配置。
     */
    fun listAllRoutings(): List<ProjectModelRoutingConfig> {
        if (!routingDir.exists() || !routingDir.isDirectory) return emptyList()
        val files = routingDir.listFiles { file ->
            file.isFile &&
                file.name.startsWith("routing_") &&
                file.name.endsWith(".json", ignoreCase = true)
        } ?: return emptyList()

        return files
            .mapNotNull { file ->
                ProjectSidecarRegistry.withCanonicalPathLock(file) { readFileLocked(file) }
            }
            .sortedByDescending { it.updatedAtMs }
    }

    private fun readFileLocked(file: File, expectedProjectId: String? = null): ProjectModelRoutingConfig? {
        if (!file.exists()) return null
        if (!file.isFile) {
            throw CorruptedProjectRoutingException(
                "项目模型路由文件状态异常（${file.name}），已阻止回退默认配置，请恢复或清除项目路由覆盖"
            )
        }
        return try {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) {
                throw CorruptedProjectRoutingException(
                    "项目模型路由文件为空（${file.name}），已阻止回退默认配置，请恢复或清除项目路由覆盖"
                )
            }
            val config = normalizeRouting(json.decodeFromString(ProjectModelRoutingConfig.serializer(), raw))
            require(config.hasAnyOverride())
            require(if (expectedProjectId != null) config.projectId == expectedProjectId else routingFileFor(config.projectId) == file)
            config
        } catch (e: CorruptedProjectRoutingException) {
            throw e
        } catch (e: Exception) {
            throw CorruptedProjectRoutingException(
                "项目模型路由文件已损坏或不可读（${file.name}），请恢复或清除项目路由覆盖",
                e
            )
        }
    }

    private fun writeAtomicallyLocked(targetFile: File, config: ProjectModelRoutingConfig) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val encoded = json.encodeToString(ProjectModelRoutingConfig.serializer(), config)
        val tempFile = File(
            parent ?: targetFile.absoluteFile.parentFile,
            ".${targetFile.name}.${UUID.randomUUID().toString().take(8)}.tmp"
        )
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(encoded.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

    private fun sanitizeRefField(fieldName: String, raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        require(!containsLikelySecret(trimmed)) {
            "路由配置字段 $fieldName 仅允许引用模型/供应商配置名，禁止存放明文密钥"
        }
        return trimmed
    }

    companion object {
        const val DEFAULT_SUBDIR = "project_routing"

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = false
            prettyPrint = true
        }

        private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")

        fun sanitizeProjectId(projectId: String): String {
            val trimmed = projectId.trim()
            if (trimmed.isEmpty()) return "project"
            if (SAFE_ID_REGEX.matches(trimmed)) return trimmed

            val cleaned = buildString {
                for (ch in trimmed) {
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '-') {
                        append(ch)
                    } else {
                        append('_')
                    }
                }
            }.trim('_').take(40).ifEmpty { "project" }

            val digest = MessageDigest.getInstance("SHA-256")
                .digest(trimmed.toByteArray(Charsets.UTF_8))
                .take(4)
                .joinToString("") { byte -> "%02x".format(Locale.US, byte) }
            return "${cleaned}_$digest"
        }

        fun containsLikelySecret(value: String): Boolean {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) return false
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower.startsWith("sk-") || lower.startsWith("sk_")) return true
            if (lower.startsWith("bearer ")) return true
            if (trimmed.startsWith("AIza") && trimmed.length >= 20) return true
            if (trimmed.startsWith("ghp_") || trimmed.startsWith("AKIA")) return true
            if (lower.contains("api_key=") || lower.contains("apikey=") || lower.contains("secret=")) return true
            return false
        }
    }
}
