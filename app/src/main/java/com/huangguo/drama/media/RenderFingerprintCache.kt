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
 * 基于所有影响成片像素与音轨的输入参数及 [RENDER_PIPELINE_VERSION] 计算确定性 SHA-256 指纹，
 * 并通过与输出文件同目录的 `.render_fingerprint.json` 原子落盘实现增量命中复用。
 *
 * 支持：
 * - 同路径复用校验（含 `outputLength` 与 `outputLastModified` 双重校验）
 * - 按指纹跨文件名反查磁盘上仍有效的已导出 MP4（修复时间戳命名导致的 0% 命中率问题）
 * - LRU 容量上限（[MAX_CACHE_ENTRIES] = 64）、30 天 TTL 过期与死链自动清理
 */
object RenderFingerprintCache {

    const val FINGERPRINT_FILE_NAME: String = ".render_fingerprint.json"
    const val RENDER_PIPELINE_VERSION: Int = 5
    const val MAX_CACHE_ENTRIES: Int = 64
    const val CACHE_TTL_MS: Long = 30L * 24L * 60L * 60L * 1000L

    private const val SCHEMA_VERSION: Int = 2

    @Volatile
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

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
        outroVideoFile: File? = null,
        pipelineVersion: Int = RENDER_PIPELINE_VERSION,
        subtitleBurnInConfig: SubtitleBurnInConfig = SubtitleBurnInConfig(),
        defaultTransitionType: String = "cut",
        transitionDurationPresetId: String = TransitionDurationPreset.STANDARD.id,
        watermarkSignature: String = "",
        chapterCardSignature: String = ""
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hasher = CanonicalHasher(digest)

        hasher.field("schemaVersion", SCHEMA_VERSION.toString())
        hasher.field("renderPipelineVersion", pipelineVersion.toString())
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
        val safeBurnIn = subtitleBurnInConfig.normalized()
        hasher.field("burnIn.fontScaleBits", safeBurnIn.fontScale.toRawBits().toString())
        hasher.field("burnIn.strokeWidthScaleBits", safeBurnIn.strokeWidthScale.toRawBits().toString())
        hasher.field("burnIn.respectVerticalSafeArea", safeBurnIn.respectVerticalSafeArea.toString())
        hasher.field("burnIn.showSpeakerBadge", safeBurnIn.showSpeakerBadge.toString())
        hasher.field("burnIn.verticalOffsetNdcBits", safeBurnIn.verticalOffsetNdc.toRawBits().toString())
        hasher.field("defaultTransitionType", defaultTransitionType.trim().lowercase())
        hasher.field("transitionDurationPresetId", transitionDurationPresetId.trim().lowercase())
        hasher.field("watermarkSignature", watermarkSignature)
        hasher.field("chapterCardSignature", chapterCardSignature)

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
            soundEffectParts(segment.sfxCue).forEachIndexed { partIndex, part ->
                val file = File(part)
                if (file.isAbsolute) {
                    val key = "$prefix.sfxFile[$partIndex]"
                    hasher.fileField(key, file)
                    // A replacement WAV may retain both the original size and modification time.
                    if (file.isFile) hasher.contentField(key, file)
                }
            }
            hasher.field("$prefix.transitionType", segment.transitionType)
            hasher.field("$prefix.trimStartMs", segment.trimStartMs.toString())
            hasher.field("$prefix.trimEndMs", segment.trimEndMs.toString())
            hasher.field("$prefix.audioOffsetMs", segment.audioOffsetMs.toString())
            hasher.field("$prefix.speakerName", segment.speakerName)
            hasher.field("$prefix.speakerColorHex", segment.speakerColorHex.toString())
            segment.speakerColorByName.toSortedMap().forEach { (name, color) ->
                hasher.field("$prefix.speakerColorByName.key", name)
                hasher.field("$prefix.speakerColorByName.value", color.toString())
            }
            hasher.field("$prefix.sfxOffsetMs", segment.sfxOffsetMs.toString())
            val safeSfxGain = if (segment.sfxGain.isFinite()) segment.sfxGain else 0.85f
            hasher.field("$prefix.sfxGainBits", safeSfxGain.toRawBits().toString())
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
     * 校验 [outputFile] 是否有效非空且与缓存中的 [fingerprint]、大小、修改时间及 TTL 完全命中。
     *
     * @return `true` 表示可直接复用现有成片文件，无需重新触发 Media3 渲染。
     */
    @Synchronized
    fun tryReuseCachedOutput(fingerprint: String, outputFile: File): Boolean {
        if (fingerprint.isBlank()) return false
        if (!outputFile.exists() || !outputFile.isFile || !outputFile.canRead()) return false
        val actualLength = outputFile.length()
        if (actualLength <= 0L) return false
        val actualLastModified = outputFile.lastModified()
        if (actualLastModified <= 0L) return false

        val parentDir = outputFile.parentFile ?: File(".")
        val indexFile = File(parentDir, FINGERPRINT_FILE_NAME)
        if (!indexFile.exists() || !indexFile.isFile || !indexFile.canRead()) return false

        val nowMs = currentTimeMillisProvider()
        return try {
            val existingEntries = readExistingEntries(indexFile)
            val entry = existingEntries[outputFile.name] ?: return false
            if (!isEntryValidForFile(entry, fingerprint, outputFile, actualLength, actualLastModified, nowMs)) {
                return false
            }
            val updated = LinkedHashMap<String, JsonObject>(existingEntries.size)
            updated.putAll(existingEntries)
            updated[outputFile.name] = touchEntryAccessTime(entry, nowMs)
            val pruned = pruneEntries(parentDir, updated, nowMs)
            writeEntriesAtomically(parentDir, indexFile, pruned)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 按 [fingerprint] 在 [dir] 目录的指纹索引中反查磁盘上仍存在、未过期，
     * 且文件大小与 `outputLastModified` 均匹配的已导出 MP4 文件。
     *
     * 反查过程中若发现过期条目或磁盘死链，会自动清理并回写索引。
     */
    @Synchronized
    fun findReusableOutputByFingerprint(dir: File, fingerprint: String): File? {
        if (fingerprint.isBlank()) return null
        if (!dir.exists() || !dir.isDirectory) return null

        val indexFile = File(dir, FINGERPRINT_FILE_NAME)
        if (!indexFile.exists() || !indexFile.isFile || !indexFile.canRead()) return null

        val nowMs = currentTimeMillisProvider()
        return try {
            val existingEntries = readExistingEntries(indexFile)
            if (existingEntries.isEmpty()) return null

            val pruned = pruneEntries(dir, existingEntries, nowMs)
            val hadStaleEntries = pruned.size != existingEntries.size

            val matchedPair = pruned.entries
                .sortedByDescending { (_, entry) -> entryAccessTimestamp(entry) }
                .firstOrNull { (fileName, entry) ->
                    val candidate = File(dir, fileName)
                    candidate.extension.equals("mp4", ignoreCase = true) &&
                        candidate.exists() &&
                        candidate.isFile &&
                        candidate.canRead() &&
                        isEntryValidForFile(
                            entry = entry,
                            expectedFingerprint = fingerprint,
                            file = candidate,
                            actualLength = candidate.length(),
                            actualLastModified = candidate.lastModified(),
                            nowMs = nowMs
                        )
                }

            if (matchedPair != null) {
                pruned[matchedPair.key] = touchEntryAccessTime(matchedPair.value, nowMs)
                writeEntriesAtomically(dir, indexFile, pruned)
                File(dir, matchedPair.key)
            } else {
                if (hadStaleEntries) {
                    writeEntriesAtomically(dir, indexFile, pruned)
                }
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 将已成功落盘的成片 [outputFile] 与其 [fingerprint] 原子写入同目录 `.render_fingerprint.json`，
     * 并自动执行死链清理、30 天 TTL 过期淘汰及 64 条 LRU 上限裁剪。
     */
    @Synchronized
    fun recordRenderedOutput(fingerprint: String, outputFile: File): Boolean {
        if (fingerprint.isBlank()) return false
        if (!outputFile.exists() || !outputFile.isFile) return false
        val actualLength = outputFile.length()
        if (actualLength <= 0L) return false
        val actualLastModified = outputFile.lastModified()
        if (actualLastModified <= 0L) return false

        val parentDir = outputFile.parentFile ?: File(".")
        if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            return false
        }

        val nowMs = currentTimeMillisProvider()
        val indexFile = File(parentDir, FINGERPRINT_FILE_NAME)
        val existingEntries = readExistingEntries(indexFile)
        val mergedEntries = LinkedHashMap<String, JsonObject>(existingEntries.size + 1)
        mergedEntries.putAll(existingEntries)
        mergedEntries[outputFile.name] = buildJsonObject {
            put("fingerprint", fingerprint)
            put("outputFileName", outputFile.name)
            put("outputLength", actualLength)
            put("outputLastModified", actualLastModified)
            put("recordedAtMs", nowMs)
            put("lastAccessedAtMs", nowMs)
            put("renderPipelineVersion", RENDER_PIPELINE_VERSION)
        }

        val prunedEntries = pruneEntries(parentDir, mergedEntries, nowMs)
        return writeEntriesAtomically(parentDir, indexFile, prunedEntries)
    }

    @Synchronized
    internal fun readCachedEntryCount(dir: File): Int {
        val indexFile = File(dir, FINGERPRINT_FILE_NAME)
        return readExistingEntries(indexFile).size
    }

    internal fun pruneEntries(
        dir: File,
        entries: Map<String, JsonObject>,
        nowMs: Long = currentTimeMillisProvider(),
        maxEntries: Int = MAX_CACHE_ENTRIES,
        ttlMs: Long = CACHE_TTL_MS
    ): LinkedHashMap<String, JsonObject> {
        val valid = mutableListOf<Pair<String, JsonObject>>()
        entries.forEach { (fileName, entry) ->
            if (isEntryAlive(dir, fileName, entry, nowMs, ttlMs)) {
                valid += fileName to entry
            }
        }
        val capped = if (valid.size > maxEntries) {
            valid.sortedByDescending { (_, entry) -> entryAccessTimestamp(entry) }
                .take(maxEntries)
        } else {
            valid
        }
        val result = LinkedHashMap<String, JsonObject>(capped.size)
        capped.forEach { (key, value) -> result[key] = value }
        return result
    }

    private fun isEntryAlive(
        dir: File,
        fileName: String,
        entry: JsonObject,
        nowMs: Long,
        ttlMs: Long
    ): Boolean {
        val recordedAtMs = entry["recordedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L
        if (recordedAtMs > 0L && nowMs - recordedAtMs > ttlMs) {
            return false
        }
        val file = File(dir, fileName)
        if (!file.exists() || !file.isFile || !file.canRead()) {
            return false
        }
        val actualLength = file.length()
        if (actualLength <= 0L) return false
        val cachedLength = entry["outputLength"]?.jsonPrimitive?.longOrNull ?: -1L
        if (cachedLength <= 0L || cachedLength != actualLength) return false

        val cachedLastModified = entry["outputLastModified"]?.jsonPrimitive?.longOrNull ?: -1L
        if (cachedLastModified <= 0L || cachedLastModified != file.lastModified()) return false

        return true
    }

    private fun isEntryValidForFile(
        entry: JsonObject,
        expectedFingerprint: String,
        file: File,
        actualLength: Long,
        actualLastModified: Long,
        nowMs: Long
    ): Boolean {
        if (!file.exists() || !file.isFile || !file.canRead()) return false
        val recordedAtMs = entry["recordedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L
        if (recordedAtMs > 0L && nowMs - recordedAtMs > CACHE_TTL_MS) {
            return false
        }
        val cachedFingerprint = entry["fingerprint"]?.jsonPrimitive?.content.orEmpty()
        val cachedLength = entry["outputLength"]?.jsonPrimitive?.longOrNull ?: -1L
        val cachedLastModified = entry["outputLastModified"]?.jsonPrimitive?.longOrNull ?: -1L
        return cachedFingerprint == expectedFingerprint &&
            cachedLength > 0L &&
            cachedLength == actualLength &&
            cachedLastModified > 0L &&
            cachedLastModified == actualLastModified
    }

    private fun entryAccessTimestamp(entry: JsonObject): Long {
        return entry["lastAccessedAtMs"]?.jsonPrimitive?.longOrNull
            ?: entry["recordedAtMs"]?.jsonPrimitive?.longOrNull
            ?: 0L
    }

    private fun touchEntryAccessTime(entry: JsonObject, nowMs: Long): JsonObject {
        return buildJsonObject {
            entry.forEach { (key, value) ->
                if (key != "lastAccessedAtMs") {
                    put(key, value)
                }
            }
            put("lastAccessedAtMs", nowMs)
        }
    }

    private fun writeEntriesAtomically(
        parentDir: File,
        indexFile: File,
        entries: Map<String, JsonObject>
    ): Boolean {
        val root = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put("renderPipelineVersion", RENDER_PIPELINE_VERSION)
            put(
                "entries",
                buildJsonObject {
                    entries.forEach { (key, value) ->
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

        fun contentField(name: String, file: File) {
            val content = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    content.update(buffer, 0, count)
                }
            }
            field("$name.sha256", content.digest().joinToString("") { "%02x".format(it) })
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
