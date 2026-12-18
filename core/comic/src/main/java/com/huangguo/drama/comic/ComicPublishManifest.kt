package com.huangguo.drama.comic

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile

/** 工程包导入遇到目标工程已有同一话次/版本时的处理策略。 */
enum class ComicImportConflictPolicy {
    SAVE_AS_NEW_VERSION,
    FAIL
}

@Serializable
data class ComicPublishSourceChapter(
    val chapterId: String,
    val chapterNumber: Int,
    val parentChapterNumber: Int? = null,
    val subEpisodeIndex: Int? = null,
    val subEpisodeTotal: Int? = null,
    val groupId: String = "",
    val editionLabel: String = "",
    val isPrimaryEdition: Boolean = true,
    val createdAtMs: Long,
    val contentVersion: Long
)

/** Keep the works hub's selection stable across the asynchronous preflight load. */
class ComicPublicationSelection(chapters: List<ComicChapter>, val allPrimaries: Boolean = false) {
    private val projectId = requireNotNull(chapters.firstOrNull()) { "请选择待发行话次" }.projectId
    private val expected = ComicPublishManifest.sourceSnapshots(chapters)
    private val ids = expected.mapTo(mutableSetOf()) { it.chapterId }

    init {
        require(ids.size == chapters.size && chapters.all { it.projectId == projectId }) { "发行选稿无效" }
    }

    fun reload(store: ComicBookStore, currentProjectId: String): List<ComicChapter> {
        check(currentProjectId == projectId) { "漫画项目已切换" }
        return resolve(if (allPrimaries) store.archiveChapters(projectId) else ids.mapNotNull { store.loadChapter(projectId, it) })
    }

    fun resolve(library: List<ComicChapter>): List<ComicChapter> {
        val current = library.filter { it.projectId == projectId }
        val selected = if (allPrimaries) {
            current.groupBy { it.editionGroupKey() }.values.map { versions ->
                checkNotNull(versions.singleOrNull { it.isPrimaryEdition }) { "主稿缺失或重复，请重新指定主稿" }
            }
        } else current.filter { it.id in ids }
        check(ComicPublishManifest.sourceSnapshots(selected) == expected) { "选稿后话次或主稿已变化，请重新选择" }
        return selected.sortedWith(comicReadingOrder)
    }
}

@Serializable
data class ComicPublishZipEntry(
    val name: String,
    val sizeBytes: Long,
    val crc32: Long
)

@Serializable
data class ComicPublishZipManifest(
    val schemaVersion: Int = 1,
    val action: String,
    val projectId: String,
    val artifactName: String,
    val sizeBytes: Long,
    val sha256: String,
    val sourceChapterIds: List<String> = emptyList(),
    val sources: List<ComicPublishSourceChapter> = emptyList(),
    val entries: List<ComicPublishZipEntry> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val bibleDigest: String? = null,
    val productionSettingsDigest: String? = null
)

@Serializable
data class ComicEditableBundleFile(
    val originalPath: String,
    val normalizedPath: String,
    val entryName: String,
    val kind: String = "MEDIA"
)

@Serializable
data class ComicEditableBundleIndex(
    val files: List<ComicEditableBundleFile> = emptyList(),
    val projectId: String? = null,
    val chapterCount: Int? = null
)

/**
 * 发布 ZIP 的独立有效性清单与校验工具。
 *
 * 清单不写入 ZIP 内部，而是作为同目录 `foo.manifest.json` 独立落盘，
 * 记录源章节快照、章节区分字段、产物 SHA-256 与每个 ZIP 条目的大小/CRC32。
 */
object ComicPublishManifest {

    const val MANIFEST_SUFFIX = ".manifest.json"
    const val ACTION_UNLETTERED_RAW_ZIP = "UNLETTERED_RAW_ZIP"
    const val ACTION_LAYERED_EXPORT_ZIP = "LAYERED_EXPORT_ZIP"
    const val ACTION_WEBTOON_ZIP = "WEBTOON_ZIP"
    const val ACTION_RENAMED_FLAT_ZIP = "RENAMED_FLAT_ZIP"
    const val ACTION_EDITABLE_PROJECT_BUNDLE = "EDITABLE_PROJECT_BUNDLE"
    const val ACTION_OFFLINE_HTML = "OFFLINE_HTML"

    val KNOWN_ACTIONS: Set<String> = setOf(
        ACTION_UNLETTERED_RAW_ZIP,
        ACTION_LAYERED_EXPORT_ZIP,
        ACTION_WEBTOON_ZIP,
        ACTION_RENAMED_FLAT_ZIP,
        ACTION_EDITABLE_PROJECT_BUNDLE,
        ACTION_OFFLINE_HTML
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun manifestFileFor(zipFile: File): File =
        File(zipFile.parentFile ?: File("."), "${zipFile.nameWithoutExtension}$MANIFEST_SUFFIX")

    fun sourceSnapshots(chapters: List<ComicChapter>): List<ComicPublishSourceChapter> =
        chapters.sortedWith(comicReadingOrder).map { chapter ->
            ComicPublishSourceChapter(
                chapterId = chapter.id,
                chapterNumber = chapter.chapterNumber,
                parentChapterNumber = chapter.parentChapterNumber,
                subEpisodeIndex = chapter.subEpisodeIndex,
                subEpisodeTotal = chapter.subEpisodeTotal,
                groupId = chapter.groupId,
                editionLabel = chapter.editionLabel,
                isPrimaryEdition = chapter.isPrimaryEdition,
                createdAtMs = chapter.createdAtMs,
                contentVersion = chapter.contentVersion
            )
        }

    private val projectIdPattern = Regex("^[A-Za-z0-9._-]+$")

    fun isSafeProjectId(projectId: String): Boolean {
        if (projectId.isBlank() || projectId != projectId.trim()) return false
        if (projectId == "." || projectId == ".." || projectId.contains("..")) return false
        if (projectId.contains('/') || projectId.contains('\\') || projectId.contains('\u0000')) return false
        return projectIdPattern.matches(projectId)
    }

    fun normalizeMediaPath(path: String): String =
        path.trim().removePrefix("file://")

    fun isSafeZipEntryName(name: String): Boolean {
        if (name.isBlank() || name != name.trim()) return false
        if (name.startsWith("/") || name.contains('\\') || name.contains('\u0000')) return false
        val segments = name.split('/')
        return segments.all { segment ->
            segment.isNotEmpty() && segment != "." && segment != ".." && !segment.contains("..")
        }
    }

    fun sanitizeZipFileName(rawName: String, fallback: String = "file"): String {
        val cleaned = rawName.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F\\x7F]+"), "_")
            .replace(Regex("\\.{2,}"), "_")
            .trim('.', ' ', '_')
        return cleaned.ifEmpty { fallback }.take(120)
    }

    private fun bibleDigest(bible: ComicBibleState?): String? = bible?.let {
        val bytes = json.encodeToString(ComicBibleState.serializer(), it).toByteArray(StandardCharsets.UTF_8)
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun settingsDigest(settings: ComicProductionSettings?): String? = settings?.let {
        val bytes = json.encodeToString(ComicProductionSettings.serializer(), it).toByteArray(StandardCharsets.UTF_8)
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte -> "%02x".format(byte) }
    }

    fun writeManifest(
        zipFile: File,
        action: String,
        projectId: String,
        chapters: List<ComicChapter>,
        bible: ComicBibleState? = null,
        productionSettings: ComicProductionSettings? = null
    ): File {
        require(zipFile.isFile && zipFile.length() > 0L) { "待登记清单的 ZIP 产物不存在或为空" }
        require(action in KNOWN_ACTIONS) { "ZIP 清单动作无效：$action" }
        require(isSafeProjectId(projectId)) { "ZIP 清单工程 ID 无效：$projectId" }
        val entries = readZipEntries(zipFile)
        require(entries.isNotEmpty()) { "ZIP 产物不能为空" }
        val sources = sourceSnapshots(chapters)
        require(sources.isNotEmpty() || (action == ACTION_EDITABLE_PROJECT_BUNDLE &&
            (bible != null || productionSettings != null))) { "ZIP 清单缺少源章节或工程设定" }
        val manifest = ComicPublishZipManifest(
            action = action,
            projectId = projectId,
            artifactName = zipFile.name,
            sizeBytes = zipFile.length(),
            sha256 = sha256Hex(zipFile),
            sourceChapterIds = sources.map { it.chapterId },
            sources = sources,
            entries = entries,
            bibleDigest = bibleDigest(bible),
            productionSettingsDigest = settingsDigest(productionSettings)
        )
        val manifestFile = manifestFileFor(zipFile)
        writeTextAtomically(manifestFile, json.encodeToString(ComicPublishZipManifest.serializer(), manifest))
        return manifestFile
    }

    fun writeHtmlManifest(
        htmlFile: File,
        projectId: String,
        chapters: List<ComicChapter>
    ): File {
        require(htmlFile.isFile && htmlFile.length() > 0L) { "待登记清单的离线 HTML 产物不存在或为空" }
        require(isSafeProjectId(projectId)) { "离线 HTML 清单工程 ID 无效：$projectId" }
        val sources = sourceSnapshots(chapters)
        require(sources.isNotEmpty()) { "离线 HTML 清单缺少源章节" }
        val manifest = ComicPublishZipManifest(
            action = ACTION_OFFLINE_HTML,
            projectId = projectId,
            artifactName = htmlFile.name,
            sizeBytes = htmlFile.length(),
            sha256 = sha256Hex(htmlFile),
            sourceChapterIds = sources.map { it.chapterId },
            sources = sources,
            entries = emptyList()
        )
        val manifestFile = manifestFileFor(htmlFile)
        writeTextAtomically(manifestFile, json.encodeToString(ComicPublishZipManifest.serializer(), manifest))
        return manifestFile
    }

    fun isValidExportHtml(
        htmlFile: File,
        expectedProjectId: String,
        loadChapter: (projectId: String, chapterId: String) -> ComicChapter?
    ): Boolean = runCatching {
        if (!htmlFile.isFile || !htmlFile.canRead() || htmlFile.length() <= 0L) return@runCatching false
        if (htmlFile.name != htmlFile.canonicalFile.name) return@runCatching false
        val manifest = readManifest(htmlFile) ?: return@runCatching false
        if (manifest.schemaVersion != 1) return@runCatching false
        if (manifest.action != ACTION_OFFLINE_HTML) return@runCatching false
        if (manifest.projectId != expectedProjectId) return@runCatching false
        if (manifest.artifactName != htmlFile.name) return@runCatching false
        if (manifest.sizeBytes != htmlFile.length()) return@runCatching false
        if (manifest.sha256.length != 64 || !manifest.sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
            return@runCatching false
        }
        if (manifest.sha256 != sha256Hex(htmlFile)) return@runCatching false
        if (manifest.sources.isEmpty()) return@runCatching false
        if (manifest.sourceChapterIds != manifest.sources.map { it.chapterId }) return@runCatching false
        if (manifest.sources.map { it.chapterId }.distinct().size != manifest.sources.size) {
            return@runCatching false
        }
        manifest.sources.all { source ->
            val live = loadChapter(expectedProjectId, source.chapterId)
            live != null &&
                live.projectId == expectedProjectId &&
                live.id == source.chapterId &&
                live.chapterNumber == source.chapterNumber &&
                live.parentChapterNumber == source.parentChapterNumber &&
                live.subEpisodeIndex == source.subEpisodeIndex &&
                live.subEpisodeTotal == source.subEpisodeTotal &&
                live.groupId == source.groupId &&
                live.editionLabel == source.editionLabel &&
                live.isPrimaryEdition == source.isPrimaryEdition &&
                live.createdAtMs == source.createdAtMs &&
                live.contentVersion == source.contentVersion
        }
    }.getOrDefault(false)

    fun readManifest(zipFile: File): ComicPublishZipManifest? {
        val manifestFile = manifestFileFor(zipFile)
        if (!manifestFile.isFile) return null
        return runCatching {
            json.decodeFromString(ComicPublishZipManifest.serializer(), manifestFile.readText(StandardCharsets.UTF_8))
        }.getOrNull()
    }

    /**
     * 校验导出目录 ZIP 的清单、产物字节与当前源章节版本是否仍一致。
     * 任何解析异常、缺失清单、条目不一致、源章节变更/删除都会返回 false。
     */
    fun isValidExportZip(
        zipFile: File,
        expectedProjectId: String,
        loadChapter: (projectId: String, chapterId: String) -> ComicChapter?
    ): Boolean {
        return runCatching {
            if (!zipFile.isFile || !zipFile.canRead() || zipFile.length() <= 0L) return@runCatching false
            if (zipFile.name != zipFile.canonicalFile.name) return@runCatching false
            val manifest = readManifest(zipFile) ?: return@runCatching false
            if (manifest.schemaVersion != 1) return@runCatching false
            if (manifest.action !in KNOWN_ACTIONS) return@runCatching false
            if (manifest.projectId != expectedProjectId) return@runCatching false
            if (manifest.artifactName != zipFile.name) return@runCatching false
            if (manifest.sizeBytes != zipFile.length()) return@runCatching false
            if (manifest.sha256.length != 64 || !manifest.sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
                return@runCatching false
            }
            if (manifest.sha256 != sha256Hex(zipFile)) return@runCatching false
            if (manifest.entries.isEmpty()) return@runCatching false
            if (manifest.sources.isEmpty() && (manifest.action != ACTION_EDITABLE_PROJECT_BUNDLE ||
                zipFile.parentFile?.name != "exports_center" ||
                (manifest.bibleDigest == null && manifest.productionSettingsDigest == null))) return@runCatching false
            if (manifest.sourceChapterIds != manifest.sources.map { it.chapterId }) return@runCatching false
            if (manifest.sources.map { it.chapterId }.distinct().size != manifest.sources.size) {
                return@runCatching false
            }
            if (manifest.action == ACTION_EDITABLE_PROJECT_BUNDLE && zipFile.parentFile?.name == "exports_center") {
                val root = zipFile.parentFile?.parentFile?.parentFile?.parentFile ?: return@runCatching false
                val store = ComicBookStore(root)
                if (sourceSnapshots(store.archiveChapters(expectedProjectId)) != manifest.sources ||
                    bibleDigest(ComicBibleStore(root).archiveBible(expectedProjectId)) != manifest.bibleDigest ||
                    settingsDigest(store.loadProductionSettings(expectedProjectId)) != manifest.productionSettingsDigest) {
                    return@runCatching false
                }
            }
            val actualEntries = readZipEntries(zipFile)
            if (actualEntries != manifest.entries) return@runCatching false
            if (!verifyZipEntryContents(zipFile, manifest.entries)) return@runCatching false
            if (actualEntries.any { !isSafeZipEntryName(it.name) || it.sizeBytes < 0L }) {
                return@runCatching false
            }
            if (actualEntries.map { it.name }.distinct().size != actualEntries.size) {
                return@runCatching false
            }
            manifest.sources.all { source ->
                val live = loadChapter(expectedProjectId, source.chapterId)
                live != null &&
                    live.projectId == expectedProjectId &&
                    live.id == source.chapterId &&
                    live.chapterNumber == source.chapterNumber &&
                    live.parentChapterNumber == source.parentChapterNumber &&
                    live.subEpisodeIndex == source.subEpisodeIndex &&
                    live.subEpisodeTotal == source.subEpisodeTotal &&
                    live.groupId == source.groupId &&
                    live.editionLabel == source.editionLabel &&
                    live.isPrimaryEdition == source.isPrimaryEdition &&
                    live.createdAtMs == source.createdAtMs &&
                    live.contentVersion == source.contentVersion
            }
        }.getOrDefault(false)
    }

    fun readZipEntries(zipFile: File): List<ComicPublishZipEntry> {
        val entries = mutableListOf<ComicPublishZipEntry>()
        val seen = mutableSetOf<String>()
        ZipFile(zipFile).use { zip ->
            val enumeration = zip.entries()
            while (enumeration.hasMoreElements()) {
                val entry = enumeration.nextElement()
                if (entry.isDirectory) continue
                require(isSafeZipEntryName(entry.name)) { "非法 ZIP 条目路径：${entry.name}" }
                require(seen.add(entry.name)) { "ZIP 包含重复条目路径：${entry.name}" }
                require(entry.size >= 0L && entry.crc >= 0L) { "ZIP 条目缺少大小或校验信息：${entry.name}" }
                entries += ComicPublishZipEntry(name = entry.name, sizeBytes = entry.size, crc32 = entry.crc)
            }
        }
        return entries
    }

    /** 实际解压读取每个条目并重算大小与 CRC32，防止只有 ZIP 目录头被篡改/损坏。 */
    fun verifyZipEntryContents(zipFile: File, expected: List<ComicPublishZipEntry>): Boolean {
        val expectedByName = expected.associateBy { it.name }
        if (expectedByName.size != expected.size) return false
        var seen = 0
        ZipFile(zipFile).use { zip ->
            val enumeration = zip.entries()
            while (enumeration.hasMoreElements()) {
                val entry = enumeration.nextElement()
                if (entry.isDirectory) continue
                val target = expectedByName[entry.name] ?: return false
                val crc = java.util.zip.CRC32()
                var size = 0L
                zip.getInputStream(entry).use { input ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        crc.update(buf, 0, read)
                        size += read
                        if (size > target.sizeBytes) return false
                    }
                }
                if (size != target.sizeBytes || crc.value != target.crc32) return false
                seen++
            }
        }
        return seen == expected.size
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun writeTextAtomically(target: File, text: String) {
        val parent = target.parentFile ?: File(".")
        if (!parent.exists()) parent.mkdirs()
        val tmp = File.createTempFile(".comic-manifest-", ".tmp", parent)
        try {
            FileOutputStream(tmp).use { output ->
                output.write(text.toByteArray(StandardCharsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }
}
