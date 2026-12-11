package com.huangguo.drama.data.local

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
data class ShotSfxMixSpec(
    val sfxOffsetMs: Long = 0L,
    val sfxGain: Float = 0.85f
)

/**
 * Per-shot SFX offset & gain sidecar JSON store (`shot_sfx_mix.json`) under `sidecarRootDir`.
 *
 * Thread-safe via synchronized lock and atomic `.tmp` + move writes; zero Room schema changes.
 */
class ShotSfxMixStore(sidecarRootDir: File) {

    private val storageFile: File =
        if (sidecarRootDir.name.endsWith(".json", ignoreCase = true) && !sidecarRootDir.isDirectory) {
            sidecarRootDir
        } else {
            File(sidecarRootDir, DEFAULT_FILE_NAME)
        }

    fun getStorageFile(): File = storageFile

    fun getSpec(shotId: String): ShotSfxMixSpec = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = shotId.trim()
        if (cleanId.isEmpty()) return@withCanonicalPathLock ShotSfxMixSpec()
        readMapLocked()[cleanId] ?: ShotSfxMixSpec()
    }

    fun setSpec(shotId: String, spec: ShotSfxMixSpec): ShotSfxMixSpec = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = shotId.trim()
        val normalized = normalizeSpec(spec)
        if (cleanId.isEmpty()) return@withCanonicalPathLock normalized

        val current = readMapLocked().toMutableMap()
        current[cleanId] = normalized
        writeMapAtomicallyLocked(current)
        normalized
    }

    fun removeShots(shotIds: Collection<String>): Int = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        if (shotIds.isEmpty()) return@withCanonicalPathLock 0
        val targets = shotIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (targets.isEmpty()) return@withCanonicalPathLock 0

        val current = readMapLocked().toMutableMap()
        var removed = 0
        for (id in targets) {
            if (current.remove(id) != null) {
                removed++
            }
        }
        if (removed > 0) {
            writeMapAtomicallyLocked(current)
        }
        removed
    }

    fun getAllSpecs(): Map<String, ShotSfxMixSpec> = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        readMapLocked().toMap()
    }

    private fun readMapLocked(): Map<String, ShotSfxMixSpec> {
        if (!storageFile.exists() || !storageFile.isFile) return emptyMap()
        return try {
            val raw = storageFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return emptyMap()
            val decoded = storeJson.decodeFromString(mapSerializer, raw)
            buildMap(decoded.size) {
                for ((key, value) in decoded) {
                    val cleanKey = key.trim()
                    if (cleanKey.isNotEmpty()) {
                        put(cleanKey, normalizeSpec(value))
                    }
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun writeMapAtomicallyLocked(specs: Map<String, ShotSfxMixSpec>) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: File("."), ".${storageFile.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        val encodedBytes = storeJson.encodeToString(mapSerializer, specs).toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encodedBytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: UnsupportedOperationException) {
                if (storageFile.exists()) {
                    storageFile.delete()
                }
                if (!tmpFile.renameTo(storageFile)) {
                    tmpFile.copyTo(storageFile, overwrite = true)
                    runCatching { tmpFile.delete() }
                }
            }
        } catch (t: Throwable) {
            runCatching {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            }
            throw t
        }
    }

    companion object {
        const val DEFAULT_FILE_NAME = "shot_sfx_mix.json"
        const val DEFAULT_SFX_GAIN = 0.85f
        const val MIN_SFX_GAIN = 0.0f
        const val MAX_SFX_GAIN = 2.0f

        private val storeJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            encodeDefaults = true
            prettyPrint = true
        }

        private val mapSerializer = MapSerializer(String.serializer(), ShotSfxMixSpec.serializer())

        fun normalizeSpec(spec: ShotSfxMixSpec): ShotSfxMixSpec {
            val safeOffsetMs = spec.sfxOffsetMs.coerceAtLeast(0L)
            val safeGain = if (spec.sfxGain.isFinite()) {
                spec.sfxGain.coerceIn(MIN_SFX_GAIN, MAX_SFX_GAIN)
            } else {
                DEFAULT_SFX_GAIN
            }
            return ShotSfxMixSpec(
                sfxOffsetMs = safeOffsetMs,
                sfxGain = safeGain
            )
        }
    }
}
