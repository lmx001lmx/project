package com.huangguo.drama.comic

import java.io.File

/** All file references in an editable chapter, including earlier revisions and published pages. */
fun ComicChapter.mapArchiveMedia(resolve: (String, String) -> String): ComicChapter {
    fun media(path: String) = if (path.isBlank()) "" else resolve(path, "media")
    fun font(path: String) = if (path.isBlank()) "" else resolve(path, "fonts")
    fun output(path: String) = if (path.isBlank()) "" else resolve(path, "exports/restored")
    return copy(
        panels = panels.map { panel ->
            panel.copy(imagePath = media(panel.imagePath), renderedPath = media(panel.renderedPath),
                secondaryImagePath = media(panel.secondaryImagePath),
                historyImagePaths = panel.historyImagePaths.map(::media),
                candidates = panel.candidates.map { it.copy(imagePath = media(it.imagePath)) })
        },
        pages = pages.map { it.copy(renderedPagePath = output(it.renderedPagePath)) },
        exportedStripPaths = exportedStripPaths.map(::output),
        exportedCoverPath = output(exportedCoverPath),
        exportedPdfPath = output(exportedPdfPath),
        exportedCbzPath = output(exportedCbzPath),
        endSnapshot = endSnapshot?.copy(anchorImagePath = media(endSnapshot.anchorImagePath)),
        typography = typography?.copy(
            bodyFontPath = font(typography.bodyFontPath),
            serifFontPath = font(typography.serifFontPath),
            sfxFontPath = font(typography.sfxFontPath)
        )
    )
}

internal fun ComicBibleState.mapArchiveMedia(resolve: (String) -> String): ComicBibleState {
    fun ref(path: String) = if (path.isBlank()) "" else resolve(path)
    return copy(
        props = props.map { it.copy(referenceImagePath = ref(it.referenceImagePath)) },
        stylePacks = stylePacks.map { it.copy(images = it.images.map(::ref)) },
        characters = characters.map { entry ->
            entry.copy(
                outfits = entry.outfits.map { it.copy(referenceImagePath = ref(it.referenceImagePath)) },
                frontPortraitPath = ref(entry.frontPortraitPath),
                sidePortraitPath = ref(entry.sidePortraitPath),
                backPortraitPath = ref(entry.backPortraitPath),
                headshotImagePath = ref(entry.headshotImagePath),
                loungewearPortraitPath = ref(entry.loungewearPortraitPath)
            )
        },
        scenes = scenes.map { scene ->
            scene.copy(
                primaryRefPath = ref(scene.primaryRefPath),
                alternateAnglePaths = scene.alternateAnglePaths.map(::ref)
            )
        }
    )
}

const val COMIC_MEDIA_PREFIX = "sidecar/comic_media/"
const val COMIC_BIBLE_MEDIA_PREFIX = "sidecar/comic_bible_media/"
private val archiveId = Regex("[a-zA-Z0-9._-]+")

private fun String.isArchiveId() = matches(archiveId) && this != "." && !contains("..")

internal fun List<ComicChapter>.checkArchive(projectId: String) {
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

fun packComicChapters(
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
                val fontAsset = folder == "fonts" && ext in setOf("ttf", "otf", "ttc", "woff", "woff2")
                require(document || fontAsset || ComicExporter.isDecodableImage(file)) { "漫画图片损坏：${file.name}" }
                val name = file.name.takeIf { it.isArchiveId() && it.length <= 160 }
                    ?: "asset_${packed.size}.${if (document || fontAsset) ext else "png"}"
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

fun restoreComicChapters(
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
                val ext = file.extension.lowercase()
                val document = folder != "media" && ext in setOf("pdf", "cbz")
                val fontAsset = folder == "fonts" && ext in setOf("ttf", "otf", "ttc", "woff", "woff2")
                require(file.length() > 0L && (document || fontAsset || ComicExporter.isDecodableImage(file))) {
                    "漫画素材损坏：$entry"
                }
            }
            file.absolutePath
        }.copy(projectId = projectId)
    }
    require(files.keys.none { it.startsWith(COMIC_MEDIA_PREFIX) && it !in used }) { "漫画包含未登记的文件" }
    return restored
}

fun packComicBible(
    projectId: String,
    bible: ComicBibleState,
    files: MutableMap<String, File>
): ComicBibleState {
    require(bible.projectId == projectId) { "角色视觉圣经工程归属无效" }
    val packed = mutableMapOf<File, String>()
    return bible.mapArchiveMedia { path ->
        val file = File(path.removePrefix("file://")).canonicalFile
        packed.getOrPut(file) {
            require(file.isFile && file.canRead() && file.length() > 0L) {
                "角色视觉圣经素材缺失：${file.name}"
            }
            require(ComicExporter.isDecodableImage(file)) {
                "角色视觉圣经图片损坏：${file.name}"
            }
            val name = file.name.takeIf { it.isArchiveId() && it.length <= 160 }
                ?: "bible_asset_${packed.size}.png"
            var entry = "$COMIC_BIBLE_MEDIA_PREFIX$name"
            var index = 0
            while (entry in files) entry = "$COMIC_BIBLE_MEDIA_PREFIX${++index}_$name"
            files[entry] = file
            entry
        }
    }
}

fun restoreComicBible(
    sourceId: String,
    projectId: String,
    bible: ComicBibleState,
    files: Map<String, File>,
    checksums: Map<String, String>
): ComicBibleState {
    require(bible.projectId == sourceId) { "角色视觉圣经来源工程归属无效" }
    val used = mutableSetOf<String>()
    val restored = bible.mapArchiveMedia { entry ->
        require(entry.startsWith(COMIC_BIBLE_MEDIA_PREFIX) &&
            entry.removePrefix(COMIC_BIBLE_MEDIA_PREFIX).isArchiveId() &&
            entry in checksums) {
            "角色视觉圣经素材与清单不符"
        }
        val file = requireNotNull(files[entry]) { "缺少角色视觉圣经素材：$entry" }
        if (used.add(entry)) {
            require(file.length() > 0L && ComicExporter.isDecodableImage(file)) {
                "角色视觉圣经素材损坏：$entry"
            }
        }
        file.absolutePath
    }.copy(projectId = projectId)
    require(files.keys.none { it.startsWith(COMIC_BIBLE_MEDIA_PREFIX) && it !in used }) {
        "角色视觉圣经包含未登记的文件"
    }
    return restored
}
