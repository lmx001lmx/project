@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package com.huangguo.drama.data

import com.huangguo.drama.data.ProjectBackupManager.IdentifierRemapResult
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.media.moveFileAtomically
import com.huangguo.drama.comic.COMIC_BIBLE_MEDIA_PREFIX
import com.huangguo.drama.comic.COMIC_MEDIA_PREFIX
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicProductionSettings
import com.huangguo.drama.comic.packComicBible
import com.huangguo.drama.comic.packComicChapters
import com.huangguo.drama.comic.restoreComicBible
import com.huangguo.drama.comic.restoreComicChapters

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal fun ProjectBackupManager.importPortableProjectArchiveImpl(
    zipFile: File,
    assetsTargetDir: File
): ImportedProjectBundle = importPortableArchiveZip(
    zipFile = zipFile,
    assetsTargetDir = assetsTargetDir
)

@OptIn(ExperimentalSerializationApi::class)
internal fun ProjectBackupManager.importPortableArchiveZipImpl(
    zipFile: File,
    assetsTargetDir: File
): ImportedProjectBundle = importPortableArchiveZipInternal(zipFile, assetsTargetDir)

internal fun ProjectBackupManager.importPortableArchiveZipInternalImpl(
    zipFile: File,
    assetsTargetDir: File,
    maxBinaryEntryBytes: Long = MAX_ZIP_BINARY_ENTRY_BYTES,
    maxTotalBytes: Long = MAX_ZIP_TOTAL_BYTES
): ImportedProjectBundle {
    if (!zipFile.exists() || !zipFile.isFile) {
        throw IllegalArgumentException("工程压缩包不存在: ${zipFile.absolutePath}")
    }
    require(zipFile.length() <= MAX_PORTABLE_ARCHIVE_BYTES) { "工程包超过导入大小上限" }
    if (!assetsTargetDir.exists() && !assetsTargetDir.mkdirs()) {
        throw IOException("无法创建资产解压目录: ${assetsTargetDir.absolutePath}")
    }

    val targetRootCanonical = assetsTargetDir.canonicalFile
    val rootPathWithSep = targetRootCanonical.path.let { path ->
        if (path.endsWith(File.separator)) path else path + File.separator
    }

    var parsedPayloadFromZip: ProjectBackupPayload? = null
    var parsedSidecarManifest: PortableArchiveSidecarManifest? = null
    val extractedAssets = LinkedHashMap<String, String>()
    val extractedSidecarFiles = LinkedHashMap<String, File>()
    val extractedSidecarTexts = LinkedHashMap<String, String>()
    val actualEntrySha256 = LinkedHashMap<String, String>()
    val createdFiles = mutableListOf<File>()
    val rollbackBackups = mutableListOf<ImportRollbackBackup>()
    val seenEntries = HashSet<String>()
    val usableDiskBytes = targetRootCanonical.usableSpace
    val diskSafeBudget = if (usableDiskBytes > 0L) {
        (usableDiskBytes - 16L * 1024L * 1024L).coerceAtLeast(0L)
    } else {
        maxTotalBytes
    }
    val ratioSafeBudget = maxOf(
        64L * 1024L * 1024L,
        zipFile.length().coerceAtLeast(1L).let { len ->
            if (len > Long.MAX_VALUE / 100L) maxTotalBytes else len * 100L
        }
    )
    var remainingBytes = minOf(maxTotalBytes, diskSafeBudget, ratioSafeBudget)
    if (remainingBytes <= 0L) {
        throw IOException("设备剩余存储空间不足，无法安全解压工程包")
    }
    var remainingSidecarTextBytes = MAX_ZIP_TEXT_ENTRY_BYTES

    try {
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val normalizedName = validateAndNormalizeZipEntryName(
                    rawName = entry.name,
                    targetRootCanonical = targetRootCanonical,
                    rootPathWithSep = rootPathWithSep
                )
                val resolvedTarget = File(targetRootCanonical, normalizedName).canonicalFile
                if (!seenEntries.add(resolvedTarget.path) || seenEntries.size > MAX_ZIP_ENTRIES) {
                    throw IOException("工程包条目重复或数量超限: $normalizedName")
                }

                if (entry.isDirectory) {
                    if (zis.read() != -1) throw IOException("工程包目录包含数据: $normalizedName")
                    zis.closeEntry()
                    continue
                }

                val limit = minOf(remainingBytes, maxBinaryEntryBytes)
                if (entry.size > limit) throw IOException("ZIP 条目大小超过安全上限: $normalizedName")
                // DEFLATED entries often have unknown sizes until EOF. Count the actual bytes.
                val input = BoundedInputStream(zis, limit, normalizedName)
                when {
                    normalizedName == ARCHIVE_JSON_ENTRY -> {
                        val (payload, digestHex) = decodeZipJsonEntryBoundedWithSha256<ProjectBackupPayload>(
                            zis = input,
                            entry = entry,
                            entryName = normalizedName,
                            emptyErrorMessage = "工程包缺少有效的 $ARCHIVE_JSON_ENTRY",
                            corruptErrorPrefix = "工程包 JSON 格式损坏或字段缺失"
                        )
                        parsedPayloadFromZip = payload
                        actualEntrySha256[normalizedName] = digestHex
                    }
                    normalizedName == ARCHIVE_SIDECAR_MANIFEST_ENTRY -> {
                        val (manifest, _) = decodeZipJsonEntryBoundedWithSha256<PortableArchiveSidecarManifest>(
                            zis = input,
                            entry = entry,
                            entryName = normalizedName,
                            emptyErrorMessage = null,
                            corruptErrorPrefix = "工程包 sidecar 清单格式损坏"
                        )
                        requireNotNull(manifest) { "工程包完整性校验失败：附属清单为空" }
                        val hashes = linkedMapOf<String, String>()
                        for ((path, hash) in manifest.entrySha256) {
                            val name = path.trim().replace('\\', '/')
                            require(hashes.put(name, hash.trim().lowercase(Locale.US)) == null) {
                                "工程包完整性校验失败：清单条目重复"
                            }
                        }
                        parsedSidecarManifest = manifest.copy(entrySha256 = hashes)
                    }
                    normalizedName == ARCHIVE_SIDECAR_GLOSSARY_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_COST_LEDGER_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_REVIEW_NOTES_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_PROMPT_PRESETS_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_CONTINUITY_LEDGER_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_STYLE_CONTROLS_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_CHARACTER_VOICE_SPEEDS_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_EPISODE_SNAPSHOTS_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_MODEL_ROUTING_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_PROJECT_LIFECYCLE_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_CHARACTER_VARIANTS_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_PROJECT_ARC_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_WEBTOON_RELATIONSHIPS_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_WEBTOON_POSE_TEMPLATES_ENTRY ||
                        normalizedName == ARCHIVE_SIDECAR_SHOT_SFX_MIX_ENTRY ||
                        normalizedName == FILM_PLANS_ENTRY ||
                        normalizedName == COMIC_CHAPTERS_ENTRY ||
                        normalizedName == COMIC_BIBLE_ENTRY ||
                        normalizedName == COMIC_SETTINGS_ENTRY ||
                        (normalizedName.startsWith(ARCHIVE_SIDECAR_CONTINUITY_PREFIX) &&
                            normalizedName.endsWith(".json")) -> {
                        val (text, digestHex) = readZipEntryUtf8BoundedWithSha256(
                            input, entry, normalizedName, remainingSidecarTextBytes
                        )
                        remainingSidecarTextBytes -= input.totalBytesRead
                        extractedSidecarTexts[normalizedName] = text
                        actualEntrySha256[normalizedName] = digestHex
                    }
                    normalizedName.startsWith(ARCHIVE_ASSETS_PREFIX) -> {
                        val targetExisted = resolvedTarget.exists()
                        val digestHex = atomicWriteStreamWithSha256(input, resolvedTarget, rollbackBackups)
                        if (!targetExisted) createdFiles.add(resolvedTarget)
                        extractedAssets[normalizedName] = resolvedTarget.absolutePath
                        actualEntrySha256[normalizedName] = digestHex
                    }
                    normalizedName.startsWith(ARCHIVE_SIDECAR_CHARACTER_TURNAROUNDS_PREFIX) -> {
                        val turnaroundRelPath = normalizedName.removePrefix(ARCHIVE_SIDECAR_PREFIX)
                        validateAndNormalizeZipEntryName(
                            rawName = turnaroundRelPath,
                            targetRootCanonical = targetRootCanonical,
                            rootPathWithSep = rootPathWithSep
                        )
                        val turnaroundTarget = File(targetRootCanonical, turnaroundRelPath).canonicalFile
                        val targetExisted = turnaroundTarget.exists()
                        val digestHex = atomicWriteStreamWithSha256(input, turnaroundTarget, rollbackBackups)
                        if (!targetExisted) createdFiles.add(turnaroundTarget)
                        extractedSidecarFiles[normalizedName] = turnaroundTarget
                        actualEntrySha256[normalizedName] = digestHex
                    }
                    normalizedName.startsWith(ARCHIVE_SIDECAR_MEDIA_PREFIX) ||
                        normalizedName.startsWith(COMIC_MEDIA_PREFIX) ||
                        normalizedName.startsWith(COMIC_BIBLE_MEDIA_PREFIX) ||
                        normalizedName.startsWith(ARCHIVE_SIDECAR_BGM_PREFIX) ||
                        normalizedName.startsWith(ARCHIVE_SIDECAR_TAKES_PREFIX) -> {
                        val targetExisted = resolvedTarget.exists()
                        val digestHex = atomicWriteStreamWithSha256(input, resolvedTarget, rollbackBackups)
                        if (!targetExisted) createdFiles.add(resolvedTarget)
                        extractedSidecarFiles[normalizedName] = resolvedTarget
                        actualEntrySha256[normalizedName] = digestHex
                    }
                    else -> {
                        // Validate retired/unknown entries in legacy manifests without restoring them.
                        actualEntrySha256[normalizedName] = copyStreamWithSha256(input, null)
                    }
                }
                remainingBytes -= input.totalBytesRead
                zis.closeEntry()
            }
        }

        val parsedPayload = parsedPayloadFromZip
            ?: throw IllegalArgumentException("工程包缺少有效的 $ARCHIVE_JSON_ENTRY")

        if (parsedPayload.schemaVersion !in 1..SCHEMA_VERSION) {
            throw IllegalArgumentException("不支持的备份 schemaVersion: ${parsedPayload.schemaVersion}")
        }

        val effectiveArchiveVersion = maxOf(
            parsedPayload.archiveVersion,
            parsedSidecarManifest?.archiveVersion ?: ARCHIVE_VERSION_V1
        )
        if (effectiveArchiveVersion !in ARCHIVE_VERSION_V1..CURRENT_ARCHIVE_VERSION) {
            throw IllegalArgumentException("不支持的工程包 archiveVersion: $effectiveArchiveVersion")
        }

        if (effectiveArchiveVersion == ARCHIVE_VERSION_V2) {
            require(parsedSidecarManifest?.archiveVersion == ARCHIVE_VERSION_V2 &&
                parsedSidecarManifest.entrySha256.isNotEmpty() &&
                parsedSidecarManifest.originalProjectId == parsedPayload.project.id && parsedPayload.project.id.isNotBlank()) {
                "V2 工程包缺少有效的附属清单，或清单与工程不匹配"
            }
        }
        if (parsedSidecarManifest != null) {
            if (parsedSidecarManifest.minSupportedArchiveVersion !in ARCHIVE_VERSION_V1..CURRENT_ARCHIVE_VERSION) {
                throw IllegalArgumentException(
                    "不支持的工程包最低版本要求 minSupportedArchiveVersion: ${parsedSidecarManifest.minSupportedArchiveVersion}"
                )
            }
            if (parsedSidecarManifest.entrySha256.isNotEmpty()) {
                for ((rawEntryPath, rawExpectedHash) in parsedSidecarManifest.entrySha256) {
                    val normalizedEntry = rawEntryPath.trim().replace('\\', '/')
                    val expectedHash = rawExpectedHash.trim().lowercase(Locale.US)
                    if (normalizedEntry.isEmpty() ||
                        normalizedEntry == ARCHIVE_SIDECAR_MANIFEST_ENTRY ||
                        !sha256Pattern.matches(expectedHash)
                    ) {
                        throw IOException("工程包完整性校验失败：条目 $normalizedEntry SHA-256 无效")
                    }
                    val actualHash = actualEntrySha256[normalizedEntry]
                        ?: throw IOException("工程包完整性校验失败：缺少条目 $normalizedEntry")
                    if (actualHash != expectedHash) {
                        throw IOException("工程包完整性校验失败：条目 $normalizedEntry SHA-256 校验不匹配")
                    }
                }
                require(actualEntrySha256.keys == parsedSidecarManifest.entrySha256.keys) {
                    "工程包完整性校验失败：清单未覆盖全部条目"
                }
            }
        }

    fun restoreAssetPath(rawPath: String): String {
        val normalized = rawPath.trim().replace('\\', '/')
        if (!normalized.startsWith(ARCHIVE_ASSETS_PREFIX)) {
            require(!normalized.startsWith('/') && !normalized.startsWith("file:", true) &&
                !normalized.startsWith("content:", true)) { "工程包仍引用源设备本地文件：$normalized" }
            return rawPath
        }
        return extractedAssets[normalized]?.takeIf { File(it).length() > 0L }
            ?: throw IOException("工程包引用的素材缺失或为空：$normalized")
    }

    fun resolveExtractedSidecarFile(rawEntryPath: String?): File? {
        val normalized = rawEntryPath?.trim()?.replace('\\', '/')?.takeIf { it.isNotEmpty() } ?: return null
        if (!normalized.startsWith(ARCHIVE_SIDECAR_PREFIX)) return null
        validateAndNormalizeZipEntryName(normalized, targetRootCanonical, rootPathWithSep)
        extractedSidecarFiles[normalized]?.takeIf { it.exists() && it.isFile }?.let { return it }
        if (normalized.startsWith(ARCHIVE_SIDECAR_CHARACTER_TURNAROUNDS_PREFIX)) {
            val turnaroundRelPath = normalized.removePrefix(ARCHIVE_SIDECAR_PREFIX)
            resolveSafeSubFile(turnaroundRelPath, targetRootCanonical, rootPathWithSep)
                ?.takeIf { it.exists() && it.isFile }
                ?.let { return it }
        }
        val candidate = resolveSafeSubFile(normalized, targetRootCanonical, rootPathWithSep)
        return candidate?.takeIf { it.exists() && it.isFile }
    }

    val restoredPayload = parsedPayload.copy(
        characters = parsedPayload.characters.map { character ->
            character.copy(
                referenceImageUrl = restoreAssetPath(character.referenceImageUrl)
            )
        },
        scenes = parsedPayload.scenes.map { scene ->
            scene.copy(
                localImagePath = restoreAssetPath(scene.localImagePath),
                referenceImageUrl = restoreAssetPath(scene.referenceImageUrl)
            )
        },
        episodes = parsedPayload.episodes.map { episode ->
            episode.copy(exportedComicPath = restoreAssetPath(episode.exportedComicPath))
        },
        shots = parsedPayload.shots.map { shot ->
            shot.copy(
                keyframeLocalPath = restoreAssetPath(shot.keyframeLocalPath)
            )
        }
    )

    val remapResult = remapIdentifiersInternal(restoredPayload)

    val restoredSidecar = if (parsedSidecarManifest == null) {
        SidecarRestorePayload(archiveVersion = effectiveArchiveVersion)
    } else {
        fun requiredMedia(path: String): File = resolveExtractedSidecarFile(path)?.takeIf { it.length() > 0L }
            ?: throw IOException("工程包声明的媒体缺失或为空：$path")
        val introFile = parsedSidecarManifest.introVideoEntryPath?.takeIf { it.isNotBlank() }?.let(::requiredMedia)
        val outroFile = parsedSidecarManifest.outroVideoEntryPath?.takeIf { it.isNotBlank() }?.let(::requiredMedia)
        listOfNotNull(parsedSidecarManifest.glossaryEntryPath, parsedSidecarManifest.costLedgerEntryPath,
            parsedSidecarManifest.reviewNotesEntry, parsedSidecarManifest.continuityStateEntryPath,
            parsedSidecarManifest.promptPresetsEntryPath, parsedSidecarManifest.continuityLedgerEntryPath,
            parsedSidecarManifest.styleControlsEntryPath, parsedSidecarManifest.characterVoiceSpeedsEntryPath,
            parsedSidecarManifest.episodeSnapshotsEntryPath).filter { it.isNotBlank() }.forEach { raw ->
            val path = raw.trim().replace('\\', '/')
            if (extractedSidecarTexts[path].isNullOrBlank()) requiredMedia(path)
        }

        val glossaryEntry = parsedSidecarManifest.glossaryEntryPath
            ?.trim()
            ?.replace('\\', '/')
            ?.takeIf { it.isNotEmpty() }
        val rawRestoredGlossary = glossaryEntry?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }
        val restoredGlossary = rawRestoredGlossary?.let { rawText ->
            rewriteGlossaryForImport(
                rawGlossaryJson = rawText,
                resolveSidecarFile = { entryPath -> resolveExtractedSidecarFile(entryPath) },
                fallbackIntroFile = introFile,
                fallbackOutroFile = outroFile
            )
        }

        val restoredLockedShotIds = parsedSidecarManifest.lockedShotIds
            .mapNotNull { oldShotId -> remapResult.shotIdMap[oldShotId.trim()] }
            .toCollection(LinkedHashSet())

        val restoredEpisodeBgmFiles = LinkedHashMap<String, File>()
        for ((oldEpisodeId, entryPath) in parsedSidecarManifest.episodeBgmEntries) {
            val newEpisodeId = remapResult.episodeIdMap[oldEpisodeId.trim()] ?: continue
            val file = requiredMedia(entryPath)
            restoredEpisodeBgmFiles[newEpisodeId] = file
        }

        val restoredShotTakeFiles = LinkedHashMap<String, List<File>>()
        for ((oldShotId, entryPaths) in parsedSidecarManifest.shotTakeEntries) {
            val newShotId = remapResult.shotIdMap[oldShotId.trim()] ?: continue
            val files = entryPaths.map(::requiredMedia)
            if (files.isNotEmpty()) {
                restoredShotTakeFiles[newShotId] = files
            }
        }

        val ledgerEntry = parsedSidecarManifest.costLedgerEntryPath
            ?.trim()
            ?.replace('\\', '/')
            ?.takeIf { it.isNotEmpty() }
        val rawLedgerText = ledgerEntry?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }
        val oldProjectIdForLedger = parsedSidecarManifest.originalProjectId.ifBlank {
            remapResult.oldProjectId
        }
        val restoredCostLedgerLines = rawLedgerText
            ?.lineSequence()
            ?.mapNotNull { line ->
                remapCostLedgerLine(
                    rawLine = line,
                    oldProjectId = oldProjectIdForLedger,
                    newProjectId = remapResult.newProjectId,
                    episodeIdMap = remapResult.episodeIdMap,
                    shotIdMap = remapResult.shotIdMap
                )
            }
            ?.toList()
            .orEmpty()

        val restoredLastActiveEpisodeId = parsedSidecarManifest.lastActiveEpisodeId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { oldEpId -> remapResult.episodeIdMap[oldEpId] }

        val reviewNotesEntryPath = parsedSidecarManifest.reviewNotesEntry
            .trim()
            .replace('\\', '/')
            .takeIf { it.isNotEmpty() }
        val rawReviewNotesText = reviewNotesEntryPath?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }
        val restoredReviewNotesJson = rawReviewNotesText?.let { rawText ->
            remapReviewNotesJson(
                rawReviewNotesJson = rawText,
                newProjectId = remapResult.newProjectId,
                episodeIdMap = remapResult.episodeIdMap,
                shotIdMap = remapResult.shotIdMap
            )
        }

        val restoredCharacterTurnaroundFiles = LinkedHashMap<String, File>()
        for ((oldCharacterId, entryPath) in parsedSidecarManifest.characterTurnaroundEntries) {
            val normalizedEntryPath = entryPath.trim().replace('\\', '/')
            if (normalizedEntryPath.isNotEmpty()) {
                validateAndNormalizeZipEntryName(normalizedEntryPath, targetRootCanonical, rootPathWithSep)
            }
            val newCharacterId = remapResult.characterIdMap[oldCharacterId.trim()] ?: continue
            val file = requiredMedia(normalizedEntryPath)
            restoredCharacterTurnaroundFiles[newCharacterId] = file
        }

        val continuityEntryPath = parsedSidecarManifest.continuityStateEntryPath
            ?.trim()
            ?.replace('\\', '/')
            ?.takeIf { it.isNotEmpty() }
        val rawContinuityText = continuityEntryPath?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }
        val restoredContinuityJson = rawContinuityText?.let { rawText ->
            remapContinuityStateJson(
                rawContinuityJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId,
                characterIdMap = remapResult.characterIdMap,
                episodeIdMap = remapResult.episodeIdMap,
                shotIdMap = remapResult.shotIdMap
            )
        }
        val restoredContinuityFile = restoredContinuityJson?.let { remappedText ->
            val fileName = "continuity_${remapResult.newProjectId}.json"
            val targetFile = resolveSafeSubFile(fileName, targetRootCanonical, rootPathWithSep)
            if (targetFile != null) {
                val targetExisted = targetFile.exists()
                atomicWriteStream(
                    remappedText.toByteArray(Charsets.UTF_8).inputStream(),
                    targetFile,
                    rollbackBackups
                )
                if (!targetExisted) createdFiles.add(targetFile)
            }
            targetFile
        }

        val promptPresetsEntryPath = parsedSidecarManifest.promptPresetsEntryPath
            ?.trim()
            ?.replace('\\', '/')
            ?.takeIf { it.isNotEmpty() }
        val restoredPromptPresetsJson = promptPresetsEntryPath?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }?.trim()?.takeIf { it.isNotEmpty() }

        val continuityLedgerEntryPath = parsedSidecarManifest.continuityLedgerEntryPath
            ?.trim()
            ?.replace('\\', '/')
            ?.takeIf { it.isNotEmpty() }
        val rawContinuityLedgerText = continuityLedgerEntryPath?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }
        val restoredContinuityLedgerJson = rawContinuityLedgerText?.let { rawText ->
            remapContinuityLedgerJson(
                rawLedgerJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId,
                characterIdMap = remapResult.characterIdMap,
                episodeIdMap = remapResult.episodeIdMap,
                shotIdMap = remapResult.shotIdMap
            )
        }

        val styleControlsEntryPath = parsedSidecarManifest.styleControlsEntryPath
            ?.trim()
            ?.replace('\\', '/')
            ?.takeIf { it.isNotEmpty() }
        val restoredStyleControlsJson = styleControlsEntryPath?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }?.trim()?.takeIf { it.isNotEmpty() }?.let { rewriteMoodboardPath(it, ::restoreAssetPath) }

        val characterVoiceSpeedsEntryPath = parsedSidecarManifest.characterVoiceSpeedsEntryPath
            ?.trim()
            ?.replace('\\', '/')
            ?.takeIf { it.isNotEmpty() }
        val rawCharacterVoiceSpeedsText = characterVoiceSpeedsEntryPath?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }
        val restoredCharacterVoiceSpeedsJson = rawCharacterVoiceSpeedsText?.let { rawText ->
            remapCharacterVoiceSpeedsJson(
                rawVoiceSpeedsJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId,
                characterIdMap = remapResult.characterIdMap
            )
        }

        val episodeSnapshotsEntryPath = parsedSidecarManifest.episodeSnapshotsEntryPath
            ?.trim()
            ?.replace('\\', '/')
            ?.takeIf { it.isNotEmpty() }
        val rawEpisodeSnapshotsText = episodeSnapshotsEntryPath?.let { entryKey ->
            validateAndNormalizeZipEntryName(entryKey, targetRootCanonical, rootPathWithSep)
            extractedSidecarTexts[entryKey]
                ?: resolveExtractedSidecarFile(entryKey)?.let { readFileUtf8Bounded(it) }
        }
        // A variant may be bound to a shot that exists only in a rollback snapshot.
        val snapshotShotIds = remapResult.shotIdMap.toMutableMap()
        val restoredEpisodeSnapshotsJson = rawEpisodeSnapshotsText?.let { rawText ->
            remapEpisodeSnapshotsJson(
                rawSnapshotsJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId,
                characterIdMap = remapResult.characterIdMap,
                episodeIdMap = remapResult.episodeIdMap,
                shotIdMap = snapshotShotIds,
                sceneIdMap = remapResult.sceneIdMap,
                restoreAsset = ::restoreAssetPath
            )
        }

        fun readManifestSidecarJsonOrInline(manifestField: String?, defaultEntryPath: String): String? {
            val trimmed = manifestField?.trim()?.takeIf { it.isNotEmpty() }
            if (trimmed != null) {
                val normalized = trimmed.replace('\\', '/')
                if (normalized.startsWith(ARCHIVE_SIDECAR_PREFIX)) {
                    validateAndNormalizeZipEntryName(normalized, targetRootCanonical, rootPathWithSep)
                    return extractedSidecarTexts[normalized]?.takeIf { it.isNotBlank() }
                        ?: readFileUtf8Bounded(requiredMedia(normalized))
                }
                return trimmed
            }
            return extractedSidecarTexts[defaultEntryPath]
                ?: resolveExtractedSidecarFile(defaultEntryPath)?.let { readFileUtf8Bounded(it) }
        }

        val rawModelRoutingText = readManifestSidecarJsonOrInline(
            manifestField = parsedSidecarManifest.modelRoutingJson,
            defaultEntryPath = ARCHIVE_SIDECAR_MODEL_ROUTING_ENTRY
        )
        val restoredModelRoutingJson = rawModelRoutingText?.let { rawText ->
            remapProjectScopedSidecarJson(
                rawJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId
            )
        }

        val rawLifecycleRecordText = readManifestSidecarJsonOrInline(
            manifestField = parsedSidecarManifest.lifecycleRecordJson,
            defaultEntryPath = ARCHIVE_SIDECAR_PROJECT_LIFECYCLE_ENTRY
        )
        val restoredLifecycleRecordJson = rawLifecycleRecordText?.let { rawText ->
            remapProjectScopedSidecarJson(
                rawJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId
            )
        }

        val rawCharacterVariantsText = readManifestSidecarJsonOrInline(
            manifestField = parsedSidecarManifest.characterVariantsEntryPath,
            defaultEntryPath = ARCHIVE_SIDECAR_CHARACTER_VARIANTS_ENTRY
        )
        val restoredCharacterVariantsJson = rawCharacterVariantsText?.let { rawText ->
            remapCharacterVariantsJson(
                rawVariantsJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId,
                characterIdMap = remapResult.characterIdMap,
                episodeIdMap = remapResult.episodeIdMap,
                shotIdMap = snapshotShotIds,
                restoreAsset = { path -> restoreAssetPath(path) }
            )
        }

        val rawProjectArcText = readManifestSidecarJsonOrInline(
            manifestField = parsedSidecarManifest.projectArcEntryPath,
            defaultEntryPath = ARCHIVE_SIDECAR_PROJECT_ARC_ENTRY
        )
        val restoredProjectArcJson = rawProjectArcText?.let { rawText ->
            remapProjectArcJson(
                rawArcJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId,
                episodeIdMap = remapResult.episodeIdMap
            )
        }

        val rawShotSfxMixText = readManifestSidecarJsonOrInline(
            manifestField = parsedSidecarManifest.shotSfxMixEntryPath,
            defaultEntryPath = ARCHIVE_SIDECAR_SHOT_SFX_MIX_ENTRY
        )
        val restoredShotSfxMixJson = rawShotSfxMixText?.let { rawText ->
            remapShotSfxMixJson(
                rawSfxMixJson = rawText,
                oldProjectId = oldProjectIdForLedger,
                newProjectId = remapResult.newProjectId,
                shotIdMap = remapResult.shotIdMap
            )
        }

        val rawWebtoonRelText = readManifestSidecarJsonOrInline(
            manifestField = parsedSidecarManifest.webtoonRelationshipsEntryPath,
            defaultEntryPath = ARCHIVE_SIDECAR_WEBTOON_RELATIONSHIPS_ENTRY
        )
        val restoredWebtoonRelationshipsJson = rawWebtoonRelText?.let { rawText ->
            val decoded = backupJson.decodeFromString<ProjectWebtoonScriptState>(rawText)
            fun remapProp(p: RelationshipUpdateProposal) = p.copy(
                projectId = remapResult.newProjectId,
                characterAId = remapResult.characterIdMap[p.characterAId] ?: p.characterAId,
                characterBId = remapResult.characterIdMap[p.characterBId] ?: p.characterBId
            )
            backupJson.encodeToString(
                decoded.copy(
                    projectId = remapResult.newProjectId,
                    relationships = decoded.relationships.map { card ->
                        card.copy(
                            projectId = remapResult.newProjectId,
                            characterAId = remapResult.characterIdMap[card.characterAId] ?: card.characterAId,
                            characterBId = remapResult.characterIdMap[card.characterBId] ?: card.characterBId
                        )
                    },
                    pendingProposals = decoded.pendingProposals.map(::remapProp),
                    archivedProposals = decoded.archivedProposals.map(::remapProp)
                )
            )
        }

        val rawPoseTemplatesText = readManifestSidecarJsonOrInline(
            manifestField = parsedSidecarManifest.webtoonPoseTemplatesEntryPath,
            defaultEntryPath = ARCHIVE_SIDECAR_WEBTOON_POSE_TEMPLATES_ENTRY
        )
        val restoredWebtoonPoseTemplatesJson = rawPoseTemplatesText?.let { rawText ->
            val decoded = backupJson.decodeFromString<List<WebtoonPoseTemplate>>(rawText)
            val remapped = decoded.mapNotNull { tpl ->
                val restoredPath = tpl.imagePath.takeIf { it.isNotBlank() }?.let { restoreAssetPath(it) }.orEmpty()
                if (restoredPath.isBlank()) null else tpl.copy(
                    projectId = remapResult.newProjectId,
                    imagePath = restoredPath
                )
            }
            if (remapped.isEmpty()) null else backupJson.encodeToString(remapped)
        }

        val comicEntry = parsedSidecarManifest.comicChaptersEntryPath
        val comicText = extractedSidecarTexts[COMIC_CHAPTERS_ENTRY]
        require(if (comicEntry == null) comicText == null else comicEntry == COMIC_CHAPTERS_ENTRY &&
            comicText != null && comicEntry in parsedSidecarManifest.entrySha256) { "工程包漫画清单不完整" }
        val comics = restoreComicChapters(parsedPayload.project.id, remapResult.newProjectId,
            comicText?.let { backupJson.decodeFromString<List<ComicChapter>>(it) }.orEmpty(),
            extractedSidecarFiles, parsedSidecarManifest.entrySha256)
        val bibleEntry = parsedSidecarManifest.comicBibleEntryPath
        val bibleText = extractedSidecarTexts[COMIC_BIBLE_ENTRY]
        require(if (bibleEntry == null) {
            bibleText == null && extractedSidecarFiles.keys.none { it.startsWith(COMIC_BIBLE_MEDIA_PREFIX) }
        } else {
            bibleEntry == COMIC_BIBLE_ENTRY &&
                bibleText != null &&
                bibleEntry in parsedSidecarManifest.entrySha256
        }) { "工程包角色视觉圣经清单不完整" }
        val restoredBible = bibleText?.let { raw ->
            restoreComicBible(
                sourceId = parsedPayload.project.id,
                projectId = remapResult.newProjectId,
                bible = backupJson.decodeFromString<ComicBibleState>(raw),
                files = extractedSidecarFiles,
                checksums = parsedSidecarManifest.entrySha256
            )
        }
        val settingsEntry = parsedSidecarManifest.comicProductionSettingsEntryPath
        val settingsText = extractedSidecarTexts[COMIC_SETTINGS_ENTRY]
        require(if (settingsEntry == null) settingsText == null else settingsEntry == COMIC_SETTINGS_ENTRY &&
            settingsText != null && settingsEntry in parsedSidecarManifest.entrySha256) { "工程包漫画制作设置清单不完整" }
        val settings = settingsText?.let { raw ->
            backupJson.decodeFromString<ComicProductionSettings>(raw).also {
                require(it.maxBudgetCny.isFinite() && it.maxBudgetCny >= 0.0) { "工程包制作预算配置无效" }
            }
        }
        val restoredFilmPlansJson = (
            readManifestSidecarJsonOrInline(
                manifestField = parsedSidecarManifest.filmPlansEntryPath,
                defaultEntryPath = FILM_PLANS_ENTRY
            ) ?: extractedSidecarTexts[FILM_PLANS_ENTRY]
        )?.trim()?.takeIf { it.isNotEmpty() }
        SidecarRestorePayload(
            archiveVersion = effectiveArchiveVersion,
            comicProductionSettings = settings,
            comicChapters = comics,
            comicBible = restoredBible,
            glossaryJson = restoredGlossary,
            introVideoFile = introFile,
            outroVideoFile = outroFile,
            lockedShotIds = restoredLockedShotIds,
            episodeBgmFiles = restoredEpisodeBgmFiles,
            shotTakeFiles = restoredShotTakeFiles,
            costLedgerLines = restoredCostLedgerLines,
            lastActiveEpisodeId = restoredLastActiveEpisodeId,
            reviewNotesJson = restoredReviewNotesJson,
            characterTurnaroundFiles = restoredCharacterTurnaroundFiles,
            continuityStateJson = restoredContinuityJson,
            continuityStateFile = restoredContinuityFile,
            promptPresetsJson = restoredPromptPresetsJson,
            continuityLedgerJson = restoredContinuityLedgerJson,
            styleControlsJson = restoredStyleControlsJson,
            characterVoiceSpeedsJson = restoredCharacterVoiceSpeedsJson,
            episodeSnapshotsJson = restoredEpisodeSnapshotsJson,
            modelRoutingJson = restoredModelRoutingJson,
            lifecycleRecordJson = restoredLifecycleRecordJson,
            characterVariantsJson = restoredCharacterVariantsJson,
            projectArcJson = restoredProjectArcJson,
            shotSfxMixJson = restoredShotSfxMixJson,
            filmPlansJson = restoredFilmPlansJson,
            webtoonRelationshipsJson = restoredWebtoonRelationshipsJson,
            webtoonPoseTemplatesJson = restoredWebtoonPoseTemplatesJson
        )
    }

        cleanupRollbackBackups(rollbackBackups)
        return remapResult.bundle.copy(
            archiveVersion = effectiveArchiveVersion,
            sidecar = restoredSidecar
        )
    } catch (e: CancellationException) {
        cleanupFiles(createdFiles)
        restoreRollbackBackups(rollbackBackups)
        throw e
    } catch (t: Throwable) {
        cleanupFiles(createdFiles)
        restoreRollbackBackups(rollbackBackups)
        throw t
    }
}

internal fun ProjectBackupManager.importProjectFromFileImpl(backupFile: File): RemappedProjectBackup =
    importProjectBackup(backupFile)

@OptIn(ExperimentalSerializationApi::class)
internal fun ProjectBackupManager.importProjectBackupImpl(backupFile: File): RemappedProjectBackup {
    if (!backupFile.exists() || !backupFile.isFile) {
        throw IllegalArgumentException("备份文件不存在: ${backupFile.absolutePath}")
    }
    if (backupFile.length() == 0L) {
        throw IllegalArgumentException("备份文件内容为空")
    }

    val payload = try {
        FileInputStream(backupFile).use { fis ->
            val tracking = BoundedInputStream(fis, MAX_ZIP_TEXT_ENTRY_BYTES, backupFile.name)
            val bis = BufferedInputStream(tracking)
            try {
                backupJson.decodeFromStream<ProjectBackupPayload>(bis)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (!tracking.sawNonWhitespace) {
                    throw IllegalArgumentException("备份文件内容为空")
                }
                throw IllegalArgumentException("备份文件 JSON 格式损坏或字段缺失: ${t.message}", t)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (t: Throwable) {
        throw IllegalArgumentException("备份文件 JSON 格式损坏或字段缺失: ${t.message}", t)
    }

    if (payload.schemaVersion !in 1..SCHEMA_VERSION) {
        throw IllegalArgumentException("不支持的备份 schemaVersion: ${payload.schemaVersion}")
    }

    return remapIdentifiers(payload)
}

