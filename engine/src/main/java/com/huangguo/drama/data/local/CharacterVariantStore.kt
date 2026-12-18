package com.huangguo.drama.data.local

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 角色视觉变体类型：支持换装、伤妆/战损、年龄阶段及自定义多维叠加。
 */
@Serializable
enum class CharacterVariantType(val label: String) {
    COSTUME("换装"),
    INJURY_MAKEUP("伤妆/战损"),
    AGE_STAGE("年龄阶段"),
    CUSTOM("自定义")
}

/**
 * 角色视觉变体侧车记录（按项目隔离存储，零 Room Schema 改动）。
 */
@Serializable
data class CharacterVisualVariant(
    val id: String,
    val projectId: String,
    val characterId: String,
    val variantType: CharacterVariantType = CharacterVariantType.COSTUME,
    val label: String,
    val appearanceDelta: String = "",
    val wardrobeOverride: String = "",
    val startEpisodeIndex: Int = 1,
    val endEpisodeIndex: Int? = null,
    val boundShotIds: Set<String> = emptySet(),
    val localImagePath: String = "",
    val remoteImageUrl: String = "",
    val isActive: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * 单镜头解析后的角色视觉变体合成结果。
 */
data class ResolvedCharacterVariant(
    val characterId: String,
    val activeVariants: List<CharacterVisualVariant>,
    val wardrobeOverride: String,
    val appearanceDelta: String,
    val preferredImagePath: String,
    val preferredImageUrl: String
)

@Serializable
private data class CharacterVariantFilePayload(
    val version: Int = 1,
    val projectId: String = "",
    val variants: List<CharacterVisualVariant> = emptyList()
)

/**
 * 角色视觉变体端侧 sidecar 存储引擎（`sidecarRootDir/character_variants/variants_<projectId>.json`）。
 *
 * - 通过同目录 `.tmp` + `fsync` + 原子替换保障落盘一致性。
 * - 支持按镜头精确绑定（`boundShotIds`）覆盖同类型集数区间变体，同时允许
 *   `COSTUME` + `INJURY_MAKEUP` + `AGE_STAGE` + `CUSTOM` 多维干净叠加。
 */
class CharacterVariantStore(private val rootDir: File) {

    constructor(context: Context) : this(File(context.filesDir, DEFAULT_SUBDIR))

    private val storeDir: File =
        if (rootDir.name == DEFAULT_SUBDIR) rootDir else File(rootDir, DEFAULT_SUBDIR)

    fun getStoreDir(): File = storeDir

    fun storeFileFor(projectId: String): File =
        File(storeDir, "$FILE_PREFIX${toSafeProjectId(projectId)}$FILE_SUFFIX")

    fun listVariants(
        projectId: String,
        characterId: String? = null
    ): List<CharacterVisualVariant> {
        val normalizedProjectId = projectId.trim()
        if (normalizedProjectId.isEmpty()) return emptyList()
        val file = storeFileFor(normalizedProjectId)
        return ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val all = readVariantsLocked(file)
            val normalizedCharId = characterId?.trim().orEmpty()
            val filtered = if (normalizedCharId.isEmpty()) {
                all
            } else {
                all.filter { it.characterId.trim() == normalizedCharId }
            }
            sortVariants(filtered)
        }
    }

    fun upsertVariant(variant: CharacterVisualVariant): List<CharacterVisualVariant> {
        val normalizedProjectId = variant.projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val normalizedCharacterId = variant.characterId.trim()
        require(normalizedCharacterId.isNotEmpty()) { "characterId 不能为空" }
        val normalizedLabel = variant.label.trim()
        require(normalizedLabel.isNotEmpty()) { "变体名称不能为空" }

        val normalizedId = variant.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val normalizedShotIds = variant.boundShotIds
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val normalizedVariant = variant.copy(
            id = normalizedId,
            projectId = normalizedProjectId,
            characterId = normalizedCharacterId,
            label = normalizedLabel,
            appearanceDelta = variant.appearanceDelta.trim(),
            wardrobeOverride = variant.wardrobeOverride.trim(),
            startEpisodeIndex = variant.startEpisodeIndex.coerceAtLeast(1),
            endEpisodeIndex = variant.endEpisodeIndex,
            boundShotIds = normalizedShotIds,
            localImagePath = variant.localImagePath.trim(),
            remoteImageUrl = variant.remoteImageUrl.trim(),
            updatedAtMs = if (variant.updatedAtMs > 0L) variant.updatedAtMs else System.currentTimeMillis()
        )

        val file = storeFileFor(normalizedProjectId)
        return ProjectSidecarRegistry.withCanonicalPathLock(file) {
            checkPendingEdit(normalizedProjectId, normalizedId, normalizedCharacterId)
            val existing = readChecked(file, normalizedProjectId)
            val updated = sortVariants(existing.filterNot { it.id == normalizedId } + normalizedVariant)
            writeVariantsAtomicallyLocked(file, normalizedProjectId, updated)
            updated
        }
    }

    fun removeShotBindings(projectId: String, shotIds: Set<String>) {
        if (shotIds.isEmpty()) return
        val file = storeFileFor(projectId)
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            check(Files.notExists(pendingFile(projectId).toPath())) { "角色变体迁移尚未恢复" }
            val existing = readChecked(file, projectId)
            val updated = existing.map { variant ->
                if (variant.boundShotIds.none { it in shotIds }) variant else {
                    val remaining = variant.boundShotIds - shotIds
                    variant.copy(
                        boundShotIds = remaining,
                        isActive = variant.isActive && remaining.isNotEmpty(),
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
            }
            if (existing != updated) writeVariantsAtomicallyLocked(file, projectId, updated)
        }
    }

    internal fun variantsForMutation(projectId: String): List<CharacterVisualVariant> {
        val file = storeFileFor(projectId)
        return ProjectSidecarRegistry.withCanonicalPathLock(file) {
            check(Files.notExists(pendingFile(projectId).toPath())) { "角色变体迁移尚未恢复" }
            readChecked(file, projectId)
        }
    }

    private fun readChecked(file: File, projectId: String): List<CharacterVisualVariant> {
        if (Files.notExists(file.toPath())) return emptyList()
        val payload = json.decodeFromString(CharacterVariantFilePayload.serializer(), file.readText())
        return checkedVariants(payload, projectId)
    }

    private fun checkedVariants(payload: CharacterVariantFilePayload, projectId: String): List<CharacterVisualVariant> {
        val ids = hashSetOf<String>()
        check(payload.version == SCHEMA_VERSION && projectId.isNotBlank() && payload.projectId == projectId &&
            payload.variants.all { it.projectId == projectId && it.characterId.isNotBlank() && it.id.isNotBlank() && ids.add(it.id) }) {
            "角色变体文件归属、编号或版本异常"
        }
        return payload.variants
    }

    private fun checkPendingEdit(projectId: String, id: String, characterId: String? = null) {
        val pending = pendingFile(projectId)
        if (Files.notExists(pending.toPath())) return
        val originals = readChecked(pending, projectId)
        val source = originals.map { it.characterId }.distinct().single()
        check(source != characterId && originals.none { it.id == id }) { "角色变体迁移尚未恢复，暂不能修改该变体" }
    }

    private fun pendingFile(projectId: String) = File(storeDir, "${storeFileFor(projectId).name}.pending")

    // The Room deletion of the source character is the commit marker. Keep just the affected
    // records so that recovery never overwrites other variants in the same project.
    fun stageCharacterRewrite(projectId: String, source: String, target: String?) {
        val file = storeFileFor(projectId)
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val pending = pendingFile(projectId)
            check(Files.notExists(pending.toPath())) { "上次角色变体迁移尚未恢复" }
            val variants = variantsForMutation(projectId)
            val originals = variants.filter { it.characterId == source }
            if (originals.isEmpty()) return@withCanonicalPathLock
            writeVariantsAtomicallyLocked(pending, projectId, originals)
            val updated = variants.mapNotNull { variant ->
                if (variant.characterId != source) variant else target?.let { variant.copy(characterId = it) }
            }
            writeVariantsAtomicallyLocked(file, projectId, sortVariants(updated))
        }
    }

    internal suspend fun recoverRewrites(projectId: String? = null, sourceExists: suspend (String, String) -> Boolean) {
        val files = if (projectId == null) storeDir.listFiles { file ->
            file.name.startsWith(FILE_PREFIX) && file.name.endsWith("$FILE_SUFFIX.pending")
        }.orEmpty().toList() else listOf(pendingFile(projectId))
        for (pending in files) {
            if (Files.notExists(pending.toPath())) continue
            try {
                recoverRewrite(pending, projectId, sourceExists)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (projectId != null) throw e
                android.util.Log.w("CharacterVariants", "保留无法恢复的迁移记录 ${pending.name}", e)
            }
        }
    }

    private suspend fun recoverRewrite(pending: File, projectId: String?, sourceExists: suspend (String, String) -> Boolean) {
        val payload = json.decodeFromString(CharacterVariantFilePayload.serializer(), pending.readText())
        val originals = checkedVariants(payload, projectId ?: payload.projectId)
        val source = originals.map { it.characterId }.distinct().single()
        check(pending == pendingFile(payload.projectId))
        val rollback = sourceExists(payload.projectId, source)
        val file = storeFileFor(payload.projectId)
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val current = readChecked(file, payload.projectId)
            if (rollback) {
                val ids = originals.mapTo(hashSetOf()) { it.id }
                val retained = current.filterNot { it.id in ids }
                writeVariantsAtomicallyLocked(file, payload.projectId, sortVariants(retained + originals))
            }
            Files.deleteIfExists(pending.toPath())
        }
    }

    fun deleteVariant(projectId: String, variantId: String): List<CharacterVisualVariant> {
        val normalizedProjectId = projectId.trim()
        val normalizedVariantId = variantId.trim()
        if (normalizedProjectId.isEmpty() || normalizedVariantId.isEmpty()) {
            return emptyList()
        }
        val file = storeFileFor(normalizedProjectId)
        return ProjectSidecarRegistry.withCanonicalPathLock(file) {
            checkPendingEdit(normalizedProjectId, normalizedVariantId)
            val existing = readChecked(file, normalizedProjectId)
            val remaining = sortVariants(existing.filterNot { it.id == normalizedVariantId })
            if (remaining.size != existing.size) {
                writeVariantsAtomicallyLocked(file, normalizedProjectId, remaining)
            }
            remaining
        }
    }

    fun deleteProjectVariants(projectId: String): Boolean {
        val normalizedProjectId = projectId.trim()
        if (normalizedProjectId.isEmpty()) return false
        val file = storeFileFor(normalizedProjectId)
        return ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val directory = file.parentFile ?: storeDir
            val companions = directory.listFiles { candidate ->
                candidate.name == "${file.name}.pending" || candidate.name == "${file.name}.tmp" ||
                    (candidate.name.startsWith("${file.name}.") && candidate.name.endsWith(".tmp"))
            } ?: if (directory.exists()) error("无法读取角色变体目录") else emptyArray()
            var deleted = false
            val failures = mutableListOf<String>()
            (companions.toList() + file).distinct().forEach { target ->
                if (target.exists()) {
                    if (target.isFile && target.delete()) deleted = true else failures += target.name
                }
            }
            check(failures.isEmpty()) { "无法清理角色变体：${failures.joinToString()}" }
            deleted
        }
    }

    /**
     * 解析指定角色在目标集数与镜头下生效的视觉变体。
     *
     * 优先级规则：
     * 1. `boundShotIds` 精确命中当前 `shotId` > 集数区间命中（`startEpisodeIndex..endEpisodeIndex`）。
     * 2. 带非空 `boundShotIds` 的变体仅对绑定镜头生效，不泄露至同集其他镜头。
     * 3. 不同 `CharacterVariantType`（`COSTUME` / `INJURY_MAKEUP` / `AGE_STAGE` / `CUSTOM`）可同时叠加。
     */
    fun resolveForShot(
        projectId: String,
        characterId: String,
        episodeNumber: Int,
        shotId: String? = null
    ): ResolvedCharacterVariant? {
        val normalizedCharId = characterId.trim()
        if (normalizedCharId.isEmpty()) return null
        val normalizedShotId = shotId?.trim().orEmpty()

        val candidates = listVariants(projectId, normalizedCharId).filter { it.isActive }
        if (candidates.isEmpty()) return null

        val shotMatchesByType = LinkedHashMap<CharacterVariantType, MutableList<CharacterVisualVariant>>()
        val episodeMatchesByType = LinkedHashMap<CharacterVariantType, MutableList<CharacterVisualVariant>>()

        for (variant in candidates) {
            if (variant.boundShotIds.isNotEmpty()) {
                if (normalizedShotId.isNotEmpty() && variant.boundShotIds.any { it.trim() == normalizedShotId }) {
                    shotMatchesByType.getOrPut(variant.variantType) { mutableListOf() }.add(variant)
                }
            } else {
                val endEp = variant.endEpisodeIndex
                val inRange = variant.startEpisodeIndex <= episodeNumber &&
                    (endEp == null || episodeNumber <= endEp)
                if (inRange) {
                    episodeMatchesByType.getOrPut(variant.variantType) { mutableListOf() }.add(variant)
                }
            }
        }

        val selected = mutableListOf<Pair<CharacterVisualVariant, Boolean>>()
        val recencyComparator = compareByDescending<CharacterVisualVariant> { it.startEpisodeIndex }
            .thenByDescending { it.updatedAtMs }
            .thenBy { it.id }

        for (type in TYPE_COMPOSITION_ORDER) {
            val shotMatches = shotMatchesByType[type].orEmpty().sortedWith(recencyComparator)
            val epMatches = episodeMatchesByType[type].orEmpty().sortedWith(recencyComparator)
            when {
                shotMatches.isNotEmpty() -> {
                    if (type == CharacterVariantType.CUSTOM) {
                        shotMatches.forEach { selected += it to true }
                    } else {
                        selected += shotMatches.first() to true
                    }
                }
                epMatches.isNotEmpty() -> {
                    if (type == CharacterVariantType.CUSTOM) {
                        epMatches.forEach { selected += it to false }
                    } else {
                        selected += epMatches.first() to false
                    }
                }
            }
        }

        if (selected.isEmpty()) return null

        val prioritized = selected.sortedWith(
            compareByDescending<Pair<CharacterVisualVariant, Boolean>> { it.second }
                .thenBy { TYPE_PRIORITY_INDEX[it.first.variantType] ?: Int.MAX_VALUE }
                .thenByDescending { it.first.startEpisodeIndex }
                .thenByDescending { it.first.updatedAtMs }
                .thenBy { it.first.id }
        )

        val activeVariants = prioritized.map { it.first }

        val wardrobeOverride = prioritized
            .firstOrNull { it.first.wardrobeOverride.isNotBlank() }
            ?.first
            ?.wardrobeOverride
            ?.trim()
            .orEmpty()

        val appearanceDelta = activeVariants
            .asSequence()
            .map { it.appearanceDelta.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("；")

        val preferredImagePath = prioritized
            .map { it.first.localImagePath.trim() }
            .filter { it.isNotEmpty() }
            .let { paths ->
                paths.firstOrNull { File(it).isFile } ?: paths.firstOrNull().orEmpty()
            }

        val preferredImageUrl = prioritized
            .firstOrNull { it.first.remoteImageUrl.isNotBlank() }
            ?.first
            ?.remoteImageUrl
            ?.trim()
            .orEmpty()

        return ResolvedCharacterVariant(
            characterId = normalizedCharId,
            activeVariants = activeVariants,
            wardrobeOverride = wardrobeOverride,
            appearanceDelta = appearanceDelta,
            preferredImagePath = preferredImagePath,
            preferredImageUrl = preferredImageUrl
        )
    }

    private fun readVariantsLocked(file: File): List<CharacterVisualVariant> {
        if (!file.exists() || !file.isFile) return emptyList()
        return try {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return emptyList()
            json.decodeFromString(CharacterVariantFilePayload.serializer(), raw).variants
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeVariantsAtomicallyLocked(
        targetFile: File,
        projectId: String,
        variants: List<CharacterVisualVariant>
    ) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: storeDir, "${targetFile.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        val payload = CharacterVariantFilePayload(
            version = SCHEMA_VERSION,
            projectId = projectId,
            variants = variants
        )
        val encoded = json.encodeToString(CharacterVariantFilePayload.serializer(), payload)
            .toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encoded)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                    // 某些虚拟文件系统不支持 fsync，忽略即可
                }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (e: Exception) {
            try {
                if (tmpFile.exists()) tmpFile.delete()
            } catch (_: Exception) {
                // ignore cleanup failure
            }
            throw e
        }
    }

    private fun sortVariants(variants: List<CharacterVisualVariant>): List<CharacterVisualVariant> =
        variants.sortedWith(
            compareBy<CharacterVisualVariant>(
                { it.characterId },
                { it.startEpisodeIndex },
                { TYPE_PRIORITY_INDEX[it.variantType] ?: Int.MAX_VALUE },
                { -it.updatedAtMs },
                { it.id }
            )
        )

    companion object {
        const val DEFAULT_SUBDIR = "character_variants"

        private const val SCHEMA_VERSION = 1
        private const val FILE_PREFIX = "variants_"
        private const val FILE_SUFFIX = ".json"

        private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_-]")

        private val TYPE_COMPOSITION_ORDER = listOf(
            CharacterVariantType.COSTUME,
            CharacterVariantType.AGE_STAGE,
            CharacterVariantType.INJURY_MAKEUP,
            CharacterVariantType.CUSTOM
        )

        private val TYPE_PRIORITY_INDEX = TYPE_COMPOSITION_ORDER
            .withIndex()
            .associate { (idx, type) -> type to idx }

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        fun toSafeProjectId(projectId: String): String {
            val trimmed = projectId.trim()
            if (trimmed.isEmpty()) return "unknown"
            val sanitized = SAFE_ID_REGEX.replace(trimmed, "_").take(64)
            return if (sanitized == trimmed) {
                sanitized
            } else {
                val suffix = trimmed.hashCode().toUInt().toString(16)
                "${sanitized.ifEmpty { "proj" }}_$suffix"
            }
        }
    }
}
