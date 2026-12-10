package com.huangguo.drama.media

import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Media3 成片混剪渲染指纹缓存。
 *
 * 基于所有影响成片像素与音轨的输入参数计算确定性 SHA-256 指纹，
 * 并通过与输出文件同目录的 `.render_fingerprint.json` 原子落盘实现增量命中复用。
 */
object RenderFingerprintCache {

    const val FINGERPRINT_FILE_NAME: String = ".render_fingerprint.json"
    private const val SCHEMA_VERSION: Int = 1

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    /**
     * 计算当次成片混剪的确定性 SHA-256 指纹（64 位小写十六进制）。
     */
    fun computeFingerprint(
        segments: List<ShotRenderSegment>,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        bgmVolume: Float = 0.25f,
        episodeBadgeText: String = "",
        normalizeResolution: Boolean = false,
        hookBannerText: String = "",
        subtitleStyle: SubtitleStylePreset = SubtitleStylePreset.HONGGUO_GOLD,
        respectVerticalSafeArea: Boolean = true,
        coldOpenTitleText: String = "",
        includeCliffhangerEndCard: Boolean = false,
        filmColorGrade: FilmColorGrade = FilmColorGrade.NATURAL,
        aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
        watermarkText: String = "",
        qualityPreset: ExportQualityPreset = ExportQualityPreset.CINEMA_1080P,
        introVideoFile: File? = null,
        outroVideoFile: File? = null
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hasher = CanonicalHasher(digest)

        hasher.field("schemaVersion", SCHEMA_VERSION.toString())
        hasher.field("burnSubtitles", burnSubtitles.toString())
        hasher.fileField("bgmFile", bgmFile)
        val safeBgmVol = if (bgmVolume.isFinite()) bgmVolume else 0f
        hasher.field("bgmVolumeBits", safeBgmVol.toRawBits().toString())
        hasher.field("episodeBadgeText", episodeBadgeText)
        hasher.field("normalizeResolution", normalizeResolution.toString())
        hasher.field("hookBannerText", hookBannerText)
        hasher.field("subtitleStyle", subtitleStyle.id)
        hasher.field("respectVerticalSafeArea", respectVerticalSafeArea.toString())
        hasher.field("coldOpenTitleText", coldOpenTitleText)
        hasher.field("includeCliffhangerEndCard", includeCliffhangerEndCard.toString())
        hasher.field("filmColorGrade", filmColorGrade.id)
        hasher.field("aspectRatio", VideoAspectRatio.fromRatio(aspectRatio).ratio)
        hasher.field("watermarkText", watermarkText)
        hasher.field("qualityPreset", qualityPreset.id)
        hasher.fileField("introVideoFile", introVideoFile)
        hasher.fileField("outroVideoFile", outroVideoFile)

        hasher.field("segmentCount", segments.size.toString())
        segments.forEachIndexed { index, segment ->
            val prefix = "seg[$index]"
            hasher.fileField("$prefix.videoFile", segment.videoFile)
            hasher.fileField("$prefix.audioFile", segment.audioFile)
            hasher.field("$prefix.dialogue", segment.dialogue)
            hasher.field("$prefix.narration", segment.narration)
            hasher.field("$prefix.durationMs", segment.durationMs.toString())
            hasher.field("$prefix.audioDurationMs", segment.audioDurationMs.toString())
            hasher.field("$prefix.sfxCue", segment.sfxCue)
            hasher.field("$prefix.transitionType", segment.transitionType)
            hasher.field("$prefix.trimStartMs", segment.trimStartMs.toString())
            hasher.field("$prefix.trimEndMs", segment.trimEndMs.toString())
            hasher.field("$prefix.audioOffsetMs", segment.audioOffsetMs.toString())
            hasher.field("$prefix.speakerName", segment.speakerName)
            hasher.field("$prefix.speakerColorHex", segment.speakerColorHex.toString())
        }

        return digest.digest().joinToString(separator = "") { byte ->
            "%02x".format(byte.toInt() and 0xFF)
        }
    }

    /**
     * 返回指定输出文件同目录的指纹索引文件 `.render_fingerprint.json`。
     */
    fun fingerprintFileFor(outputFile: File): File {
        val parent = outputFile.parentFile ?: File(".")
        return File(parent, FINGERPRINT_FILE_NAME)
    }

    /**
     * 校验 [outputFile] 是否有效非空且与缓存中的 [fingerprint] 完全命中。
     *
     * @return `true` 表示可直接复用现有成片文件，无需重新触发 Media3 渲染。
     */
    fun tryReuseCachedOutput(fingerprint: String, outputFile: File): Boolean {
        if (fingerprint.isBlank()) return false
        if (!outputFile.exists() || !outputFile.isFile || !outputFile.canRead()) return false
        val actualLength = outputFile.length()
        if (actualLength <= 0L) return false

        val indexFile = fingerprintFileFor(outputFile)
        if (!indexFile.exists() || !indexFile.isFile || !indexFile.canRead()) return false

        return try {
            val raw = indexFile.readText(Charsets.UTF_8)
            val root = json.parseToJsonElement(raw).jsonObject
            val entries = root["entries"]?.jsonObject ?: return false
            val entry = entries[outputFile.name]?.jsonObject ?: return false
            val cachedFingerprint = entry["fingerprint"]?.jsonPrimitive?.content.orEmpty()
            val cachedLength = entry["outputLength"]?.jsonPrimitive?.longOrNull ?: -1L
            cachedFingerprint == fingerprint && cachedLength == actualLength && cachedLength > 0L
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 将已成功落盘的成片 [outputFile] 与其 [fingerprint] 原子写入同目录 `.render_fingerprint.json`。
     */
    fun recordRenderedOutput(fingerprint: String, outputFile: File): Boolean {
        if (fingerprint.isBlank()) return false
        if (!outputFile.exists() || !outputFile.isFile) return false
        val actualLength = outputFile.length()
        if (actualLength <= 0L) return false

        val parentDir = outputFile.parentFile ?: File(".")
        if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            return false
        }

        val indexFile = File(parentDir, FINGERPRINT_FILE_NAME)
        val existingEntries = readExistingEntries(indexFile)
        val mergedEntries = LinkedHashMap<String, JsonObject>(existingEntries.size + 1)
        mergedEntries.putAll(existingEntries)
        mergedEntries[outputFile.name] = buildJsonObject {
            put("fingerprint", fingerprint)
            put("outputFileName", outputFile.name)
            put("outputLength", actualLength)
            put("outputLastModified", outputFile.lastModified())
            put("recordedAtMs", System.currentTimeMillis())
        }

        val root = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put(
                "entries",
                buildJsonObject {
                    mergedEntries.forEach { (key, value) ->
                        put(key, value)
                    }
                }
            )
        }

        val encoded = json.encodeToString(JsonObject.serializer(), root)
        val tempFile = File(parentDir, ".render_fingerprint.${System.nanoTime()}.tmp")
        return try {
            tempFile.writeText(encoded, Charsets.UTF_8)
            moveFileAtomically(tempFile, indexFile)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        } finally {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

    private fun readExistingEntries(indexFile: File): Map<String, JsonObject> {
        if (!indexFile.exists() || !indexFile.isFile || !indexFile.canRead()) {
            return emptyMap()
        }
        return try {
            val raw = indexFile.readText(Charsets.UTF_8)
            val root = json.parseToJsonElement(raw).jsonObject
            val entriesObj = root["entries"]?.jsonObject ?: return emptyMap()
            val result = LinkedHashMap<String, JsonObject>(entriesObj.size)
            entriesObj.forEach { (key, element) ->
                val obj = runCatching { element.jsonObject }.getOrNull()
                if (obj != null) {
                    result[key] = obj
                }
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun moveFileAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            return
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // 部分文件系统不支持 ATOMIC_MOVE，回退标准覆盖移动
        } catch (_: UnsupportedOperationException) {
            // 回退标准覆盖移动
        }

        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            return
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // 回退传统重命名 / 拷贝
        }

        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            runCatching { source.delete() }
        }
    }

    private class CanonicalHasher(private val digest: MessageDigest) {
        fun field(name: String, value: String) {
            updateLengthPrefixed(name)
            updateLengthPrefixed(value)
        }

        fun fileField(name: String, file: File?) {
            if (file == null) {
                field(name, "<null>")
                return
            }
            val resolvedPath = try {
                file.canonicalPath
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                file.absolutePath
            }
            val exists = file.exists() && file.isFile
            val length = if (exists) file.length() else -1L
            val mtime = if (exists) file.lastModified() else -1L
            field("$name.path", resolvedPath)
            field("$name.exists", exists.toString())
            field("$name.length", length.toString())
            field("$name.mtime", mtime.toString())
        }

        private fun updateLengthPrefixed(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val lenBytes = "${bytes.size}:".toByteArray(Charsets.US_ASCII)
            digest.update(lenBytes)
            digest.update(bytes)
            digest.update(';'.code.toByte())
        }
    }
}
