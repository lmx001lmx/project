package com.huangguo.drama.comic

import java.io.File

/** All file references in an editable chapter, including earlier revisions and published pages. */
internal fun ComicChapter.mapArchiveMedia(resolve: (String, String) -> String): ComicChapter {
    fun media(path: String) = if (path.isBlank()) "" else resolve(path, "media")
    fun output(path: String) = if (path.isBlank()) "" else resolve(path, "exports/restored")
    return copy(
        panels = panels.map { panel ->
            panel.copy(imagePath = media(panel.imagePath), renderedPath = media(panel.renderedPath),
                historyImagePaths = panel.historyImagePaths.map(::media))
        },
        pages = pages.map { it.copy(renderedPagePath = output(it.renderedPagePath)) },
        exportedStripPaths = exportedStripPaths.map(::output),
        exportedCoverPath = output(exportedCoverPath),
        exportedPdfPath = output(exportedPdfPath),
        exportedCbzPath = output(exportedCbzPath)
    )
}

internal const val COMIC_MEDIA_PREFIX = "sidecar/comic_media/"
private val archiveId = Regex("[a-zA-Z0-9._-]+")

private fun String.isArchiveId() = matches(archiveId) && this != "." && !contains("..")

private fun List<ComicChapter>.checkArchive(projectId: String) {
    require(map { it.id }.distinct().size == size) { "漫画章节 ID 重复" }
    for (chapter in this) {
        require(chapter.projectId == projectId && chapter.id.isArchiveId() &&
            chapter.panels.all { it.id.isArchiveId() && it.revision >= 1 }) { "漫画章节或分格归属无效" }
        require(chapter.panels.none { it.status == ComicPanelStatus.READY && it.imagePath.isBlank() }) {
            "第 ${chapter.chapterNumber} 话缺少已完成分格的图片"
        }
        if (chapter.pages.isNotEmpty()) chapter.checkedPages()
        else require(chapter.panels.distinctBy { it.id }.size == chapter.panels.size) { "漫画分格 ID 重复" }
    }
}

internal fun packComicChapters(
    projectId: String,
    chapters: List<ComicChapter>,
    files: MutableMap<String, File>
): List<ComicChapter> {
    chapters.checkArchive(projectId)
    return chapters.map { chapter ->
        val packed = mutableMapOf<Pair<String, File>, String>()
        chapter.mapArchiveMedia { path, folder ->
            val file = File(path.removePrefix("file://")).canonicalFile
            packed.getOrPut(folder to file) {
                require(file.isFile && file.canRead() && file.length() > 0L) {
                    "第 ${chapter.chapterNumber} 话漫画素材缺失：${file.name}"
                }
                val ext = file.extension.lowercase()
                val document = folder != "media" && ext in setOf("pdf", "cbz")
                require(document || ComicExporter.isDecodableImage(file)) { "漫画图片损坏：${file.name}" }
                val name = file.name.takeIf { it.isArchiveId() && it.length <= 160 }
                    ?: "asset_${packed.size}.${if (document) ext else "png"}"
                val prefix = "$COMIC_MEDIA_PREFIX${chapter.id}/$folder/"
                var entry = prefix + name
                var index = 0
                while (entry in files) entry = "$prefix${++index}_$name"
                files[entry] = file
                entry
            }
        }
    }
}

internal fun restoreComicChapters(
    sourceId: String,
    projectId: String,
    chapters: List<ComicChapter>,
    files: Map<String, File>,
    checksums: Map<String, String>
): List<ComicChapter> {
    chapters.checkArchive(sourceId)
    val used = mutableSetOf<String>()
    val restored = chapters.map { chapter ->
        chapter.mapArchiveMedia { entry, folder ->
            val prefix = "$COMIC_MEDIA_PREFIX${chapter.id}/$folder/"
            require(entry.startsWith(prefix) && entry.removePrefix(prefix).isArchiveId() && entry in checksums) {
                "漫画素材与章节目录或校验清单不符"
            }
            val file = requireNotNull(files[entry]) { "缺少漫画素材：$entry" }
            if (used.add(entry)) {
                val document = folder != "media" && file.extension.lowercase() in setOf("pdf", "cbz")
                require(file.length() > 0L && (document || ComicExporter.isDecodableImage(file))) {
                    "漫画素材损坏：$entry"
                }
            }
            file.absolutePath
        }.copy(projectId = projectId)
    }
    require(files.keys.none { it.startsWith(COMIC_MEDIA_PREFIX) && it !in used }) { "漫画包含未登记的文件" }
    return restored
}
