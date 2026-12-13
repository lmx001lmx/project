package com.huangguo.drama.comic

import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 漫画章节与媒体资产文件存储层。
 *
 * 目录结构：
 * - `<rootFilesDir>/agent_comics/<projectId>/<chapterId>/chapter.json`
 * - `<rootFilesDir>/agent_comics/<projectId>/<chapterId>/media/<panelId>_r<revision>.png`
 * - `<rootFilesDir>/agent_comics/<projectId>/<chapterId>/exports/`
 *
 * 特性：
 * - 严格路径段校验与规范路径边界检查，阻断 `..`、`/`、`\` 等路径穿越。
 * - 先写 `.tmp` 并同步落盘，再原子替换目标文件，防止半写损坏。
 * - 使用 [ReentrantLock] 保证多线程读写与局部更新一致。
 */
class ComicBookStore(
    private val rootFilesDir: File
) {
    private val comicsRootDir: File = File(rootFilesDir, ROOT_DIR_NAME)
    private val lock = ReentrantLock()
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
        prettyPrint = true
    }

    fun saveChapter(chapter: ComicChapter): ComicChapter = lock.withLock {
        val targetFile = chapterJsonFile(chapter.projectId, chapter.id)
        val payload = json.encodeToString(ComicChapter.serializer(), chapter)
        writeFileAtomically(targetFile, payload)
        chapter
    }

    fun loadChapter(projectId: String, chapterId: String): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        readChapterLocked(targetFile)
    }

    fun listChapters(projectId: String): List<ComicChapter> = lock.withLock {
        val projectDir = projectDir(projectId)
        val children = projectDir.listFiles() ?: return@withLock emptyList()
        children
            .asSequence()
            .filter { it.isDirectory }
            .mapNotNull { dir ->
                val file = File(dir, CHAPTER_FILE_NAME)
                readChapterLocked(file)
            }
            .sortedWith(
                compareBy<ComicChapter>(
                    { it.chapterNumber },
                    { it.createdAtMs },
                    { it.id }
                )
            )
            .toList()
    }

    fun listChapterSummaries(projectId: String): List<ComicChapterSummary> =
        listChapters(projectId).map { it.toSummary() }

    fun updatePanel(
        projectId: String,
        chapterId: String,
        panelId: String,
        transform: (ComicPanel) -> ComicPanel
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val panelIndex = existing.panels.indexOfFirst { it.id == panelId }
        if (panelIndex < 0) return@withLock null

        val updatedPanels = existing.panels.toMutableList()
        updatedPanels[panelIndex] = transform(updatedPanels[panelIndex])
        val now = System.currentTimeMillis()
        val updated = existing.copy(
            panels = updatedPanels,
            updatedAtMs = if (now >= existing.updatedAtMs) now else existing.updatedAtMs
        )
        writeFileAtomically(targetFile, json.encodeToString(ComicChapter.serializer(), updated))
        updated
    }

    fun updatePanelBubbles(
        projectId: String,
        chapterId: String,
        panelId: String,
        bubbles: List<ComicSpeechBubble>
    ): ComicChapter? = updatePanel(projectId, chapterId, panelId) { panel ->
        panel.copy(bubbles = bubbles)
    }

    fun deleteChapter(projectId: String, chapterId: String): Boolean = lock.withLock {
        val dir = chapterDir(projectId, chapterId)
        if (!dir.exists()) return@withLock false
        dir.deleteRecursively()
    }

    fun chapterMediaDir(projectId: String, chapterId: String): File = lock.withLock {
        val dir = safeChild(chapterDir(projectId, chapterId), MEDIA_DIR_NAME)
        ensureDirectory(dir)
        dir
    }

    fun panelImageFile(
        projectId: String,
        chapterId: String,
        panelId: String,
        revision: Int = 1
    ): File = lock.withLock {
        val safePanelId = validateSegment(panelId, "panelId")
        require(revision >= 1) { "revision must be >= 1, got $revision" }
        val mediaDir = chapterMediaDir(projectId, chapterId)
        safeChild(mediaDir, "${safePanelId}_r${revision}.png")
    }

    fun exportsDir(projectId: String, chapterId: String): File = lock.withLock {
        val dir = safeChild(chapterDir(projectId, chapterId), EXPORTS_DIR_NAME)
        ensureDirectory(dir)
        dir
    }

    private fun projectDir(projectId: String): File {
        val safeProjectId = validateSegment(projectId, "projectId")
        return safeChild(comicsRootDir, safeProjectId)
    }

    private fun chapterDir(projectId: String, chapterId: String): File {
        val safeChapterId = validateSegment(chapterId, "chapterId")
        return safeChild(projectDir(projectId), safeChapterId)
    }

    private fun chapterJsonFile(projectId: String, chapterId: String): File =
        safeChild(chapterDir(projectId, chapterId), CHAPTER_FILE_NAME)

    private fun readChapterLocked(file: File): ComicChapter? {
        if (!file.isFile) return null
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return null
            json.decodeFromString(ComicChapter.serializer(), raw)
        }.getOrNull()
    }

    private fun writeFileAtomically(target: File, content: String) {
        val parent = target.parentFile
            ?: throw IOException("Target file has no parent directory: ${target.path}")
        ensureDirectory(parent)
        val tmp = File(parent, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: UnsupportedOperationException) {
                if (!tmp.renameTo(target)) {
                    if (target.exists() && !target.delete()) {
                        throw IOException("Failed to delete existing file before rename: ${target.path}")
                    }
                    if (!tmp.renameTo(target)) {
                        throw IOException("Failed to rename temp file ${tmp.path} to ${target.path}")
                    }
                }
            }
        } catch (error: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            throw error
        }
    }

    private fun ensureDirectory(dir: File) {
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Failed to create directory: ${dir.absolutePath}")
        }
    }

    private fun validateSegment(value: String, fieldName: String): String {
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "$fieldName must not be blank" }
        require(trimmed == value) { "$fieldName must not contain leading or trailing whitespace" }
        require(trimmed != "." && trimmed != ".." && !trimmed.contains("..")) {
            "$fieldName contains illegal path traversal sequence: $value"
        }
        require(!trimmed.contains('/') && !trimmed.contains('\\') && !trimmed.contains('\u0000')) {
            "$fieldName contains illegal path separator or null character: $value"
        }
        require(SAFE_SEGMENT_REGEX.matches(trimmed)) {
            "$fieldName contains unsupported characters: $value"
        }
        return trimmed
    }

    private fun safeChild(parent: File, childName: String): File {
        val candidate = File(parent, childName)
        val rootCanonical = comicsRootDir.canonicalFile.toPath()
        val candidateCanonical = candidate.canonicalFile.toPath()
        require(candidateCanonical.startsWith(rootCanonical) && candidateCanonical != rootCanonical) {
            "Resolved path escapes comics root directory: $childName"
        }
        return candidate
    }

    companion object {
        private const val ROOT_DIR_NAME = "agent_comics"
        private const val CHAPTER_FILE_NAME = "chapter.json"
        private const val MEDIA_DIR_NAME = "media"
        private const val EXPORTS_DIR_NAME = "exports"
        private val SAFE_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")
    }
}
