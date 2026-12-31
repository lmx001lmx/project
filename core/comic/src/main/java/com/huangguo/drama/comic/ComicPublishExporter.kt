package com.huangguo.drama.comic

import android.graphics.Bitmap
import com.huangguo.drama.data.PORTABLE_ARCHIVE_LIMIT_BYTES
import com.huangguo.drama.media.StorageSpaceGuard
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object ComicPublishExporter {

    private val bundleJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        prettyPrint = true
    }

    fun compressFormatFor(format: ComicExportFormat): Bitmap.CompressFormat = when (format) {
        ComicExportFormat.PNG -> Bitmap.CompressFormat.PNG
        ComicExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
        ComicExportFormat.WEBP -> if (android.os.Build.VERSION.SDK_INT >= 30) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
    }

    fun buildRichComicInfoXml(
        config: ComicBookPublishConfig,
        pageCount: Int,
        rightToLeft: Boolean,
        isManga: Boolean
    ): String {
        fun esc(s: String) = ComicExporter.escapeXml(s)

        val title = esc(config.seriesTitle.ifBlank { "Huangguo Comic Release" })
        val notes = esc(listOfNotNull(
            config.copyrightNotice.trim().takeIf { it.isNotEmpty() },
            "Published by ${config.publisher.ifBlank { "Huangguo Comic Studio" }}"
        ).joinToString(" | "))
        val mangaTag = if (rightToLeft) "YesAndRightToLeft" else "Yes"

        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<ComicInfo xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n")
            append("  <Title>").append(title).append("</Title>\n")
            append("  <Series>").append(title).append("</Series>\n")
            append("  <Volume>").append(config.volumeNumber.coerceAtLeast(1)).append("</Volume>\n")
            if (config.authorName.isNotBlank()) {
                append("  <Writer>").append(esc(config.authorName.trim())).append("</Writer>\n")
            }
            if (config.publisher.isNotBlank()) {
                append("  <Publisher>").append(esc(config.publisher.trim())).append("</Publisher>\n")
            }
            if (config.synopsis.isNotBlank()) {
                append("  <Summary>").append(esc(config.synopsis.trim())).append("</Summary>\n")
            }
            append("  <PageCount>").append(pageCount).append("</PageCount>\n")
            append("  <Manga>").append(if (isManga) mangaTag else "No").append("</Manga>\n")
            append("  <Notes>").append(notes).append("</Notes>\n")
            append("</ComicInfo>\n")
        }
    }

    /** 导出无字纯图原始分格 ZIP 包（不带对白气泡）。 */
    fun exportUnletteredZip(
        chapters: List<ComicChapter>,
        pageRenderer: ComicPageRenderer,
        outputZip: File,
        config: ComicBookPublishConfig,
        requireVision: Boolean = false,
        requireUniformReadingDirection: Boolean = false
    ): File {
        ComicPublishPreflightChecker.requireReady(
            chapters,
            config.allowOldImages,
            requireVision = requireVision,
            requireUniformReadingDirection = requireUniformReadingDirection
        )
        val sorted = chapters.sortedWith(comicReadingOrder)
        val projectId = sorted.first().projectId
        val tempDir = File(outputZip.parentFile, ".raw_stage_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val fmt = compressFormatFor(config.exportFormat)
        try {
            val entries = linkedMapOf<String, File>()
            val chDigits = maxOf(3, sorted.size.toString().length)
            sorted.forEachIndexed { index, ch ->
                val seq = index + 1
                val seqTag = String.format(Locale.ROOT, "ch%0${chDigits}d", seq)
                val chDir = File(tempDir, seqTag).apply { mkdirs() }
                val rawFiles = pageRenderer.exportUnletteredPanels(
                    chapter = ch,
                    outputDir = chDir,
                    targetWidth = config.exportWidthPx.coerceIn(480, 2160),
                    compressionFormat = fmt,
                    compressionQuality = config.compressionQuality,
                    fileNamePrefix = "raw_$seqTag"
                )
                rawFiles.forEach { file ->
                    require(file.name !in entries) { "ZIP 存在重复导出条目：${file.name}" }
                    entries[file.name] = file
                }
            }
            writeZipFromFiles(entries, emptyMap(), outputZip)
            ComicPublishManifest.writeManifest(
                outputZip,
                ComicPublishManifest.ACTION_UNLETTERED_RAW_ZIP,
                projectId,
                sorted
            )
            return outputZip
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /** 导出分层资源 ZIP 包：raw_panels/ + bubbles.json + pages/（方便外部设计工具二次精修）。 */
    fun exportLayeredZip(
        chapters: List<ComicChapter>,
        pageRenderer: ComicPageRenderer,
        outputZip: File,
        config: ComicBookPublishConfig,
        requireVision: Boolean = false,
        requireUniformReadingDirection: Boolean = false
    ): File {
        ComicPublishPreflightChecker.requireReady(
            chapters,
            config.allowOldImages,
            requireVision = requireVision,
            requireUniformReadingDirection = requireUniformReadingDirection
        )
        val sorted = chapters.sortedWith(comicReadingOrder)
        val projectId = sorted.first().projectId
        val tempDir = File(outputZip.parentFile, ".layered_stage_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val fmt = compressFormatFor(config.exportFormat)
        try {
            val entries = linkedMapOf<String, File>()
            val textEntries = linkedMapOf<String, ByteArray>()
            val layeredChapters = mutableListOf<ComicLayeredChapterExport>()
            val chDigits = maxOf(3, sorted.size.toString().length)

            sorted.forEachIndexed { index, ch ->
                val seqTag = String.format(Locale.ROOT, "ch%0${chDigits}d", index + 1)
                val chDir = File(tempDir, seqTag).apply { mkdirs() }
                val rawDir = File(chDir, "raw").apply { mkdirs() }
                val rawFiles = pageRenderer.exportUnletteredPanels(
                    chapter = ch,
                    outputDir = rawDir,
                    targetWidth = config.exportWidthPx.coerceIn(480, 2160),
                    compressionFormat = fmt,
                    compressionQuality = config.compressionQuality,
                    fileNamePrefix = "raw_$seqTag"
                )
                rawFiles.forEach { f ->
                    addZipFileEntry(entries, "raw_panels/${f.name}", f)
                }

                val pageDir = File(chDir, "pages").apply { mkdirs() }
                val rawPageFiles = if (ch.format == ComicFormat.WEBTOON_STRIP) {
                    pageRenderer.renderWebtoonStrips(
                        ch, pageDir,
                        stripWidth = config.exportWidthPx.coerceIn(480, 2160),
                        maxStripHeightPx = config.maxStripHeightPx.coerceIn(1280, 16384),
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName,
                        maxSliceBytes = config.maxSliceBytes.coerceAtLeast(0L)
                    )
                } else {
                    val mangaWidth = config.exportWidthPx.coerceIn(720, 4096)
                    val mangaHeight = ((mangaWidth * 2048f) / 1440f).toInt().coerceIn(960, 4096)
                    pageRenderer.renderMangaPages(
                        ch, pageDir,
                        pageWidth = mangaWidth,
                        pageHeight = mangaHeight,
                        rightToLeft = ch.rightToLeft,
                        verticalText = ch.rightToLeft,
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName
                    )
                }
                val pageEntryNames = rawPageFiles.map { f ->
                    val entryName = "pages/${seqTag}_${f.name}"
                    addZipFileEntry(entries, entryName, f)
                    entryName
                }
                val rawEntryByPanelIndex = rawFiles.mapIndexed { panelPos, f ->
                    panelPos to "raw_panels/${f.name}"
                }.toMap()
                val secondaryEntryByPanelIndex = linkedMapOf<Int, String>()
                ch.panels.sortedBy { it.panelIndex }.forEachIndexed { panelPos, panel ->
                    val secPath = panel.secondaryImagePath.trim()
                    if (secPath.isNotEmpty()) {
                        val secFile = File(secPath)
                        if (secFile.isFile && ComicExporter.isDecodableImage(secFile)) {
                            val ext = ComicExporter.imageExtension(secFile) ?: "png"
                            val entryName = String.format(Locale.ROOT, "secondary_panels/sec_%s_p%03d.%s", seqTag, panelPos + 1, ext)
                            addZipFileEntry(entries, entryName, secFile)
                            secondaryEntryByPanelIndex[panelPos] = entryName
                        }
                    }
                }
                layeredChapters += ch.toLayeredExportDto(
                    rawEntryByPanelIndex = rawEntryByPanelIndex,
                    pageEntryNames = pageEntryNames,
                    secondaryEntryByPanelIndex = secondaryEntryByPanelIndex
                )
            }
            val metaBytes = bundleJson.encodeToString(
                ListSerializer(ComicLayeredChapterExport.serializer()),
                layeredChapters
            ).toByteArray(StandardCharsets.UTF_8)
            addZipTextEntry(textEntries, entries, "bubbles_and_chapters.json", metaBytes)
            val comicInfo = buildRichComicInfoXml(
                config = config,
                pageCount = entries.keys.count { it.startsWith("pages/") },
                rightToLeft = sorted.any { it.rightToLeft },
                isManga = sorted.any { it.format.isPaged }
            ).toByteArray(StandardCharsets.UTF_8)
            addZipTextEntry(textEntries, entries, "ComicInfo.xml", comicInfo)

            writeZipFromFiles(entries, textEntries, outputZip)
            ComicPublishManifest.writeManifest(
                outputZip,
                ComicPublishManifest.ACTION_LAYERED_EXPORT_ZIP,
                projectId,
                sorted
            )
            return outputZip
        } finally {
            tempDir.deleteRecursively()
        }
    }

    fun exportOfflineHtml(
        chapters: List<ComicChapter>,
        pageRenderer: ComicPageRenderer,
        outputHtml: File,
        config: ComicBookPublishConfig,
        requireVision: Boolean = false,
        requireUniformReadingDirection: Boolean = false
    ): File {
        ComicPublishPreflightChecker.requireReady(
            chapters,
            config.allowOldImages,
            requireVision = requireVision,
            requireUniformReadingDirection = requireUniformReadingDirection
        )
        val sorted = chapters.sortedWith(comicReadingOrder)
        val projectId = sorted.first().projectId
        val tempDir = File(outputHtml.parentFile, ".html_stage_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val fmt = compressFormatFor(config.exportFormat)
        try {
            val renderedImages = mutableListOf<File>()
            val chDigits = maxOf(3, sorted.size.toString().length)
            sorted.forEachIndexed { index, ch ->
                val seqTag = String.format(Locale.ROOT, "ch%0${chDigits}d", index + 1)
                val pageDir = File(tempDir, seqTag).apply { mkdirs() }
                val pageFiles = if (ch.format == ComicFormat.WEBTOON_STRIP) {
                    pageRenderer.renderWebtoonStrips(
                        ch, pageDir,
                        stripWidth = config.exportWidthPx.coerceIn(480, 2160),
                        maxStripHeightPx = config.maxStripHeightPx.coerceIn(1280, 16384),
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName,
                        maxSliceBytes = config.maxSliceBytes.coerceAtLeast(0L)
                    )
                } else {
                    val mangaWidth = config.exportWidthPx.coerceIn(720, 4096)
                    val mangaHeight = ((mangaWidth * 2048f) / 1440f).toInt().coerceIn(960, 4096)
                    pageRenderer.renderMangaPages(
                        ch, pageDir,
                        pageWidth = mangaWidth,
                        pageHeight = mangaHeight,
                        rightToLeft = ch.rightToLeft,
                        verticalText = ch.rightToLeft,
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName
                    )
                }
                renderedImages += pageFiles
            }
            ComicExporter.exportImagesToOfflineHtml(
                imageFiles = renderedImages,
                outputHtml = outputHtml,
                title = config.seriesTitle.ifBlank { sorted.first().title },
                isWebtoon = sorted.all { it.format == ComicFormat.WEBTOON_STRIP },
                rightToLeft = sorted.any { it.rightToLeft },
                author = config.authorName
            )
            ComicPublishManifest.writeHtmlManifest(outputHtml, projectId, sorted)
            return outputHtml
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /** 导出按 `ch001_p001.png` 规范扁平命名的平台上传图片 ZIP 包。 */
    fun exportPlatformRenamedPanelsZip(
        chapters: List<ComicChapter>,
        pageRenderer: ComicPageRenderer,
        outputZip: File,
        config: ComicBookPublishConfig,
        asWebtoon: Boolean = false,
        requireVision: Boolean = false,
        requireUniformReadingDirection: Boolean = false
    ): File {
        ComicPublishPreflightChecker.requireReady(
            chapters,
            config.allowOldImages,
            requireVision = requireVision,
            customCoverPath = config.customCoverPath,
            requireUniformReadingDirection = requireUniformReadingDirection
        )
        val sorted = chapters.sortedWith(comicReadingOrder)
        val projectId = sorted.first().projectId
        val tempDir = File(outputZip.parentFile, ".flat_stage_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val fmt = compressFormatFor(config.exportFormat)
        try {
            val entries = linkedMapOf<String, File>()
            config.customCoverPath.trim().takeIf { it.isNotEmpty() }?.let { coverPath ->
                val cover = File(coverPath)
                require(cover.isFile && ComicExporter.isDecodableImage(cover)) { "独立封面不可用，请重新选择" }
                val ext = ComicExporter.imageExtension(cover) ?: "png"
                addZipFileEntry(entries, "ch000_cover.$ext", cover)
            }
            val chDigits = maxOf(3, sorted.size.toString().length)
            sorted.forEachIndexed { index, ch ->
                val seqTag = String.format(Locale.ROOT, "ch%0${chDigits}d", index + 1)
                val chDir = File(tempDir, seqTag).apply { mkdirs() }
                val rendered = if (asWebtoon || ch.format == ComicFormat.WEBTOON_STRIP) {
                    pageRenderer.renderWebtoonStrips(
                        ch, chDir,
                        stripWidth = config.exportWidthPx.coerceIn(480, 2160),
                        maxStripHeightPx = config.maxStripHeightPx.coerceIn(1280, 16384),
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName,
                        maxSliceBytes = config.maxSliceBytes.coerceAtLeast(0L)
                    )
                } else {
                    pageRenderer.renderMangaPages(
                        ch, chDir,
                        pageWidth = config.exportWidthPx.coerceIn(720, 4096),
                        pageHeight = ((config.exportWidthPx.coerceIn(720, 4096) * 2048f) / 1440f).toInt().coerceIn(960, 4096),
                        rightToLeft = ch.rightToLeft,
                        verticalText = ch.rightToLeft,
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName
                    )
                }
                check(rendered.isNotEmpty()) { "${ch.title} 没有可导出的图像" }
                val pageDigits = maxOf(3, rendered.size.toString().length)
                rendered.forEachIndexed { idx, file ->
                    val name = String.format(
                        Locale.ROOT,
                        "%s_p%0${pageDigits}d.%s",
                        seqTag,
                        idx + 1,
                        file.extension.ifBlank { config.exportFormat.extension }
                    )
                    addZipFileEntry(entries, name, file)
                }
            }
            writeZipFromFiles(entries, emptyMap(), outputZip)
            ComicPublishManifest.writeManifest(
                outputZip,
                if (asWebtoon) ComicPublishManifest.ACTION_WEBTOON_ZIP else ComicPublishManifest.ACTION_RENAMED_FLAT_ZIP,
                projectId,
                sorted
            )
            return outputZip
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /** 导出可编辑 `.hgcomic.zip` 整项目工程包（含章节 JSON、原始分格图片及视觉圣经），支持跨设备恢复迁移。 */
    fun exportEditableProjectBundle(
        projectId: String,
        comicStore: ComicBookStore,
        outputZip: File
    ): File = exportEditableProjectBundle(projectId, comicStore, outputZip, MAX_BUNDLE_JSON_ENTRY_BYTES)

    fun exportEditableProjectBundle(
        projectId: String,
        comicStore: ComicBookStore,
        outputZip: File,
        maxJsonChunkBytes: Long,
        maxArchiveBytes: Long = PORTABLE_ARCHIVE_LIMIT_BYTES
    ): File {
        require(maxArchiveBytes in 1L..PORTABLE_ARCHIVE_LIMIT_BYTES)
        require(maxJsonChunkBytes in 1024L..MAX_BUNDLE_JSON_ENTRY_BYTES) {
            "工程包 JSON 分块上限无效：$maxJsonChunkBytes"
        }
        require(ComicPublishManifest.isSafeProjectId(projectId)) { "无效的工程 ID：$projectId" }
        val chapters = comicStore.archiveChapters(projectId).sortedWith(comicReadingOrder)
        chapters.checkArchive(projectId)
        val bible = ComicBibleStore(comicStore.rootFilesDir).archiveBible(projectId)
        val productionSettings = comicStore.loadProductionSettings(projectId)
        require(chapters.isNotEmpty() || bible != null || productionSettings != null) {
            "没有可备份的漫画章节、制作偏好或视觉设定"
        }
        val fileEntries = linkedMapOf<String, File>()
        val textEntries = linkedMapOf<String, ByteArray>()
        val indexEntries = mutableListOf<ComicEditableBundleFile>()
        val mappedPaths = mutableSetOf<String>()

        fun addMedia(rawPath: String, baseDir: String, kind: String) {
            val original = rawPath.trim()
            if (original.isEmpty()) return
            val normalized = ComicPublishManifest.normalizeMediaPath(original)
            if (normalized.isEmpty() || normalized.startsWith("http://") || normalized.startsWith("https://")) return
            if (!mappedPaths.add(normalized)) return
            val file = File(normalized)
            require(file.isFile && file.length() > 0L) { "工程包素材缺失：${file.name}" }
            require(file.length() <= MAX_BUNDLE_ENTRY_BYTES) { "工程包素材超过单条目大小上限：${file.name}" }
            if (kind == "BIBLE_MEDIA" || isImageMediaName(file.name)) {
                require(ComicExporter.isDecodableImage(file)) { "工程包图片损坏：${file.name}" }
            }
            val safeName = ComicPublishManifest.sanitizeZipFileName(file.name, "media")
            val stem = if (safeName.contains('.')) safeName.substringBeforeLast('.') else safeName
            val ext = if (safeName.contains('.')) ".${safeName.substringAfterLast('.')}" else ""
            var entryName = "$baseDir/$safeName"
            var suffix = 2
            while (entryName in fileEntries) {
                entryName = "$baseDir/${stem}_$suffix$ext"
                suffix++
            }
            require(ComicPublishManifest.isSafeZipEntryName(entryName)) { "工程包媒体路径不安全：$entryName" }
            fileEntries[entryName] = file
            indexEntries += ComicEditableBundleFile(
                originalPath = original,
                normalizedPath = normalized,
                entryName = entryName,
                kind = kind
            )
        }

        chapters.forEachIndexed { index, ch ->
            val seqTag = String.format(Locale.ROOT, "ch%03d", index + 1)
            val safeId = ComicPublishManifest.sanitizeZipFileName(ch.id, "chapter")
            ch.mediaPaths().forEach { path ->
                addMedia(path, "media/chapters/${seqTag}_$safeId", "CHAPTER_MEDIA")
            }
        }
        bible?.allMediaPaths()?.forEach { path ->
            addMedia(path, "media/bible", "BIBLE_MEDIA")
        }

        // Size each chapter once. Summing individually wrapped lists is a conservative
        // bound; never build a single huge JSON string just to discover it needs splitting.
        val chapterSerializer = ListSerializer(ComicChapter.serializer())
        val chunkFiles = mutableListOf<String>()
        val currentChunk = mutableListOf<ComicChapter>()
        var chunkBytes = 0L
        fun flushChunk(last: Boolean) {
            val name = if (last && chunkFiles.isEmpty()) "chapters.json" else
                String.format(Locale.ROOT, "chapters/ch_%03d.json", chunkFiles.size)
            val bytes = bundleJson.encodeToString(chapterSerializer, currentChunk).toByteArray(StandardCharsets.UTF_8)
            require(bytes.size.toLong() <= maxJsonChunkBytes) { "工程包章节分片超过 JSON 大小上限" }
            textEntries[name] = bytes
            chunkFiles += name
            currentChunk.clear()
            chunkBytes = 0L
        }
        for (ch in chapters) {
            val size = bundleJson.encodeToString(chapterSerializer, listOf(ch)).toByteArray(StandardCharsets.UTF_8).size
            require(size <= maxJsonChunkBytes) { "单话章节数据超过工程包 JSON 上限：${ch.id}" }
            if (chunkBytes + size > maxJsonChunkBytes) flushChunk(last = false)
            currentChunk += ch
            chunkBytes += size
        }
        flushChunk(last = true)
        if (chunkFiles.size > 1) {
            textEntries["chapters_manifest.json"] = bundleJson.encodeToString(
                ComicEditableChaptersManifest.serializer(),
                ComicEditableChaptersManifest(files = chunkFiles, totalChapters = chapters.size)
            ).toByteArray(StandardCharsets.UTF_8)
        }
        if (bible != null) {
            textEntries["comic_bible.json"] = bundleJson.encodeToString(ComicBibleState.serializer(), bible)
                .toByteArray(StandardCharsets.UTF_8)
        }
        if (productionSettings != null) {
            textEntries["production_settings.json"] = bundleJson.encodeToString(
                ComicProductionSettings.serializer(),
                productionSettings
            ).toByteArray(StandardCharsets.UTF_8)
        }
        textEntries["bundle_index.json"] = bundleJson.encodeToString(
            ComicEditableBundleIndex.serializer(),
            ComicEditableBundleIndex(files = indexEntries, projectId = projectId, chapterCount = chapters.size)
        ).toByteArray(StandardCharsets.UTF_8)

        require(fileEntries.size + textEntries.size <= MAX_BUNDLE_ENTRY_COUNT) { "工程包条目过多，超出导出上限" }
        textEntries.forEach { (name, bytes) ->
            require(bytes.size.toLong() <= MAX_BUNDLE_JSON_ENTRY_BYTES) { "工程包 JSON 条目过大：$name" }
        }
        val mediaBytes = fileEntries.values.sumOf { it.length() }
        val jsonBytes = textEntries.values.sumOf { it.size.toLong() }
        val usable = StorageSpaceGuard.getAvailableBytes(checkNotNull(outputZip.absoluteFile.parentFile))
        require(mediaBytes + jsonBytes <= usable) { "目标磁盘空间不足，无法安全导出工程包" }

        writeZipFromFiles(fileEntries, textEntries, outputZip, maxArchiveBytes) { commit ->
            comicStore.commitEditableBundle(projectId, chapters, bible, productionSettings, commit)
        }
        ComicPublishManifest.writeManifest(outputZip, ComicPublishManifest.ACTION_EDITABLE_PROJECT_BUNDLE,
            projectId, chapters, bible, productionSettings)
        return outputZip
    }

    /**
     * 从 `.hgcomic.zip` 工程包安全解包导入（严格防范 ZIP-Slip 路径穿越与重复条目），
     * 将全部章节/候选/历史/圣经媒体迁移到目标工程目录并返回导入的章节数量。
     */
    fun importEditableProjectBundle(
        bundleZip: File,
        targetProjectId: String,
        comicStore: ComicBookStore,
        conflictPolicy: ComicImportConflictPolicy = ComicImportConflictPolicy.SAVE_AS_NEW_VERSION,
        checkActive: () -> Unit = {}
    ): Int {
        require(ComicPublishManifest.isSafeProjectId(targetProjectId)) { "无效的目标工程 ID：$targetProjectId" }
        require(bundleZip.isFile) { "工程包不存在" }
        require(bundleZip.length() <= PORTABLE_ARCHIVE_LIMIT_BYTES) { "工程包超过导入大小上限" }
        val tempRoot = File(
            comicStore.rootFilesDir,
            "agent_comics/.import_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}"
        ).apply { mkdirs() }
        val canonicalRoot = tempRoot.canonicalFile.toPath()
        val extracted = linkedMapOf<String, File>()
        try {
            ZipInputStream(FileInputStream(bundleZip)).use { zin ->
                val buf = ByteArray(16_384)
                val seenEntries = mutableSetOf<String>()
                val byteLimit = (StorageSpaceGuard.getAvailableBytes(tempRoot) / 2 - 16L * 1024 * 1024).coerceAtLeast(0L)
                var extractedBytes = 0L
                while (true) {
                    val entry = zin.nextEntry ?: break
                    require(seenEntries.size < MAX_BUNDLE_ENTRY_COUNT) { "工程包条目过多" }
                    val rawName = entry.name
                    val isDirectory = entry.isDirectory || rawName.endsWith("/")
                    val checkName = if (isDirectory) rawName.removeSuffix("/") else rawName
                    require(ComicPublishManifest.isSafeZipEntryName(checkName)) {
                        "检测到非法压缩包路径：$rawName"
                    }
                    if (isDirectory) {
                        require(seenEntries.add("$checkName/")) { "工程包包含重复条目：$rawName" }
                        zin.closeEntry()
                        continue
                    }
                    require(seenEntries.add(checkName)) { "工程包包含重复条目：$checkName" }
                    val target = File(tempRoot, checkName).canonicalFile
                    require(target.toPath().startsWith(canonicalRoot) && target.toPath() != canonicalRoot) {
                        "检测到非法压缩包路径：$rawName"
                    }
                    target.parentFile?.mkdirs()
                    var written = 0L
                    target.outputStream().use { out ->
                        while (true) {
                            checkActive()
                            val n = zin.read(buf)
                            if (n <= 0) break
                            written += n
                            extractedBytes += n
                            require(extractedBytes <= byteLimit) { "存储空间不足，无法安全导入工程包" }
                            if (checkName.endsWith(".json")) require(written <= MAX_BUNDLE_JSON_ENTRY_BYTES) { "工程包描述文件过大" }
                            require(written <= MAX_BUNDLE_ENTRY_BYTES) { "工程包条目过大：$rawName" }
                            out.write(buf, 0, n)
                        }
                    }
                    zin.closeEntry()
                    extracted[checkName] = target
                }
            }

            val singleChaptersFile = extracted["chapters.json"] ?: File(tempRoot, "chapters.json").takeIf { it.isFile }
            val chaptersManifestFile = extracted["chapters_manifest.json"] ?: File(tempRoot, "chapters_manifest.json").takeIf { it.isFile }
            require(singleChaptersFile == null || chaptersManifestFile == null) { "工程包章节索引冲突" }
            val parsedChapters = when {
                singleChaptersFile != null -> bundleJson.decodeFromString(
                    ListSerializer(ComicChapter.serializer()),
                    singleChaptersFile.readText(StandardCharsets.UTF_8)
                )
                chaptersManifestFile != null -> {
                    val manifest = bundleJson.decodeFromString(
                        ComicEditableChaptersManifest.serializer(),
                        chaptersManifestFile.readText(StandardCharsets.UTF_8)
                    )
                    require(manifest.files.isNotEmpty() && manifest.files.distinct().size == manifest.files.size) {
                        "工程包章节分片清单无效"
                    }
                    manifest.files.flatMap { chunkPath ->
                        require(ComicPublishManifest.isSafeZipEntryName(chunkPath) && chunkPath.startsWith("chapters/") && chunkPath.endsWith(".json")) {
                            "工程包章节分片路径非法：$chunkPath"
                        }
                        val chunkFile = extracted[chunkPath] ?: error("工程包缺少章节分片：$chunkPath")
                        bundleJson.decodeFromString(
                            ListSerializer(ComicChapter.serializer()),
                            chunkFile.readText(StandardCharsets.UTF_8)
                        )
                    }.also { decoded ->
                        require(decoded.size == manifest.totalChapters) { "工程包章节数量与分片清单不一致" }
                    }
                }
                else -> error("工程包缺少 chapters.json")
            }
            val indexFile = extracted["bundle_index.json"]
            val index = indexFile?.let {
                bundleJson.decodeFromString(ComicEditableBundleIndex.serializer(), it.readText(StandardCharsets.UTF_8))
            }
            val sourceId = parsedChapters.firstOrNull()?.projectId ?: index?.projectId
            require(sourceId != null && ComicPublishManifest.isSafeProjectId(sourceId)) { "工程包缺少有效的源项目" }
            require(index?.projectId == null || index.projectId == sourceId) { "工程包索引与章节归属不一致" }
            require(index?.chapterCount == null || index.chapterCount == parsedChapters.size) { "工程包章节数量与索引不一致" }
            // Only a new, explicitly zero-chapter index may describe a template. A truncated
            // chapter list in an ordinary or legacy bundle must not turn into a valid import.
            require(parsedChapters.isNotEmpty() || (index?.chapterCount == 0 && singleChaptersFile != null &&
                ("production_settings.json" in extracted || "comic_bible.json" in extracted))) { "工程包内没有漫画章节或设定" }
            parsedChapters.checkArchive(sourceId)

            val settingsFile = extracted["production_settings.json"] ?: File(tempRoot, "production_settings.json").takeIf { it.isFile }
            val parsedProductionSettings = settingsFile?.let { file ->
                bundleJson.decodeFromString(
                    ComicProductionSettings.serializer(),
                    file.readText(StandardCharsets.UTF_8)
                ).also {
                    require(it.maxBudgetCny.isFinite() && it.maxBudgetCny >= 0.0) { "工程包制作预算配置无效" }
                }
            }

            val indexByPath = mutableMapOf<String, String>()
            if (index != null) {
                val seenIndexEntries = mutableSetOf<String>()
                index.files.forEach { item ->
                    require(ComicPublishManifest.isSafeZipEntryName(item.entryName) && item.entryName.startsWith("media/") &&
                        extracted.containsKey(item.entryName)) {
                        "工程包索引包含非法条目：${item.entryName}"
                    }
                    require(seenIndexEntries.add(item.entryName)) { "工程包索引包含重复条目：${item.entryName}" }
                    val normalizedOriginal = ComicPublishManifest.normalizeMediaPath(item.originalPath)
                    val normalizedPath = ComicPublishManifest.normalizeMediaPath(item.normalizedPath)
                    for (key in listOf(normalizedPath, normalizedOriginal, item.entryName).filter { it.isNotBlank() }) {
                        val prior = indexByPath.put(key, item.entryName)
                        require(prior == null || prior == item.entryName) { "工程包媒体索引冲突" }
                    }
                }
            }

            val bibleFile = extracted["comic_bible.json"] ?: File(tempRoot, "comic_bible.json").takeIf { it.isFile }
            val parsedBible = if (bibleFile != null) {
                val parsed = bundleJson.decodeFromString(
                    ComicBibleState.serializer(),
                    bibleFile.readText(StandardCharsets.UTF_8)
                )
                require(parsed.projectId == sourceId) { "工程包视觉设定与章节归属不一致" }
                parsed
            } else null

            fun slotKey(chapter: ComicChapter): Pair<Int, Int> =
                (chapter.parentChapterNumber ?: chapter.chapterNumber) to (chapter.subEpisodeIndex ?: 0)

            val existingChapters = comicStore.archiveChapters(targetProjectId)
            val usedIds = existingChapters.map { it.id }.toMutableSet()
            val existingSlots = existingChapters.map(::slotKey).toSet()
            val primarySlots = existingChapters.filter { it.isPrimaryEdition }.mapTo(mutableSetOf(), ::slotKey)
            val plans = parsedChapters.sortedWith(comicReadingOrder).map { rawCh ->
                val slot = slotKey(rawCh)
                // A bundle can contain several editions of one slot. Only the destination can
                // conflict with an incoming edition; preserve sibling IDs on a clean restore.
                val conflict = rawCh.id in usedIds || slot in existingSlots
                if (conflict && conflictPolicy == ComicImportConflictPolicy.FAIL) {
                    throw IllegalArgumentException("导入冲突：目标工程已存在第 ${rawCh.chapterNumber} 话或同槽位版本《${rawCh.title}》")
                }
                val finalId = if (conflict) generateImportChapterId(usedIds) else rawCh.id
                usedIds += finalId
                val primary = !conflict && rawCh.isPrimaryEdition && primarySlots.add(slot)
                Triple(rawCh, finalId, primary)
            }

            val copiedPaths = mutableMapOf<String, String>()
            val reservedDestPaths = mutableSetOf<String>()
            val stagedMedia = linkedMapOf<File, File>()

            fun resolveEntry(rawPath: String, legacyChapterId: String?): String? {
                val trimmed = rawPath.trim()
                if (trimmed.isEmpty()) return null
                val normalized = ComicPublishManifest.normalizeMediaPath(trimmed)
                indexByPath[normalized]?.let { entry ->
                    if (entry in extracted) return entry
                }
                if (indexFile != null) return null
                val fileName = File(normalized).name
                if (fileName.isEmpty()) return null
                if (legacyChapterId != null) {
                    val direct = "media/$legacyChapterId/$fileName"
                    if (direct in extracted) return direct
                }
                val matches = extracted.keys.filter { key ->
                    key.startsWith("media/") && File(key).name == fileName
                }
                return matches.singleOrNull()
            }

            fun rewritePath(
                rawPath: String,
                legacyChapterId: String?,
                destDir: File,
                requireImage: Boolean,
                onLegacyMissing: (() -> Unit)? = null
            ): String {
                val trimmed = rawPath.trim()
                if (trimmed.isEmpty()) return ""
                if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
                val entryName = resolveEntry(trimmed, legacyChapterId)
                if (entryName == null) {
                    // Only derived previews/exports can be discarded and generated again.
                    if (indexFile == null && onLegacyMissing != null) {
                        onLegacyMissing()
                        return ""
                    }
                    error("工程包缺少素材或无法唯一定位：${File(trimmed).name}")
                }
                val source = extracted.getValue(entryName)
                val imageLike = requireImage || isImageMediaName(source.name)
                require(source.length() > 0L && (!imageLike || ComicExporter.isDecodableImage(source))) { "工程包素材损坏：$entryName" }
                val cacheKey = "${destDir.canonicalPath}|$entryName"
                copiedPaths[cacheKey]?.let { return it }
                val safeName = ComicPublishManifest.sanitizeZipFileName(source.name, "media")
                val stem = if (safeName.contains('.')) safeName.substringBeforeLast('.') else safeName
                val ext = if (safeName.contains('.')) ".${safeName.substringAfterLast('.')}" else ""
                var destFile = File(destDir, safeName)
                var suffix = 2
                while (destFile.exists() || destFile.absolutePath in reservedDestPaths) {
                    destFile = File(destDir, "${stem}_$suffix$ext")
                    suffix++
                }
                checkActive()
                val staged = File.createTempFile("import-", ".asset", tempRoot)
                source.copyTo(staged, overwrite = true)
                stagedMedia[destFile] = staged
                reservedDestPaths += destFile.absolutePath
                copiedPaths[cacheKey] = destFile.absolutePath
                return destFile.absolutePath
            }

            val imported = mutableListOf<ComicChapter>()
            plans.forEach { (rawCh, finalId, primary) ->
                val mediaDir = safeChapterSubdir(comicStore.rootFilesDir, targetProjectId, finalId, "media")
                val exportsDir = safeChapterSubdir(comicStore.rootFilesDir, targetProjectId, finalId, "exports")
                var legacyExportsIncomplete = false
                val panels = rawCh.panels.map { panel ->
                    val importedImage = rewritePath(panel.imagePath, rawCh.id, mediaDir, requireImage = true)
                    val importedRendered = rewritePath(panel.renderedPath, rawCh.id, mediaDir, requireImage = true) {
                        legacyExportsIncomplete = true
                    }
                    val importedSecondary = rewritePath(panel.secondaryImagePath, rawCh.id, mediaDir, requireImage = true)
                    val importedHistory = panel.historyImagePaths.mapIndexedNotNull { index, path ->
                        rewritePath(path, rawCh.id, mediaDir, requireImage = true).takeIf { it.isNotBlank() }
                            ?.let { it to panel.historyStyles.getOrNull(index) }
                    }
                    val importedCandidates = panel.candidates.mapNotNull { candidate ->
                        val path = rewritePath(candidate.imagePath, rawCh.id, mediaDir, requireImage = true)
                        if (path.isBlank()) null else candidate.copy(imagePath = path)
                    }
                    panel.copy(
                        imagePath = importedImage,
                        renderedPath = importedRendered,
                        secondaryImagePath = importedSecondary,
                        historyImagePaths = importedHistory.map { it.first },
                        historyStyles = importedHistory.map { it.second }.dropLastWhile { it == null },
                        candidates = importedCandidates,
                        status = when {
                            panel.status == ComicPanelStatus.RENDERING -> ComicPanelStatus.PENDING
                            panel.status == ComicPanelStatus.READY && importedImage.isBlank() -> ComicPanelStatus.PENDING
                            else -> panel.status
                        }
                    )
                }
                val pages = rawCh.pages.map { page ->
                    page.copy(
                        renderedPagePath = rewritePath(page.renderedPagePath, rawCh.id, exportsDir, requireImage = false) {
                            legacyExportsIncomplete = true
                        }
                    )
                }
                val exportedCover = rewritePath(rawCh.exportedCoverPath, rawCh.id, exportsDir, requireImage = true) {
                    legacyExportsIncomplete = true
                }
                val exportedStrips = rawCh.exportedStripPaths.mapNotNull { path ->
                    rewritePath(path, rawCh.id, exportsDir, requireImage = true) {
                        legacyExportsIncomplete = true
                    }.takeIf { it.isNotBlank() }
                }
                val exportedPdf = rewritePath(rawCh.exportedPdfPath, rawCh.id, exportsDir, requireImage = false) {
                    legacyExportsIncomplete = true
                }
                val exportedCbz = rewritePath(rawCh.exportedCbzPath, rawCh.id, exportsDir, requireImage = false) {
                    legacyExportsIncomplete = true
                }
                val rewritten = rawCh.copy(
                    id = finalId,
                    projectId = targetProjectId,
                    shotLinks = if (targetProjectId == rawCh.projectId) rawCh.shotLinks else emptyMap(),
                    lastProductionBatchId = "",
                    isPrimaryEdition = primary,
                    panels = panels,
                    pages = if (legacyExportsIncomplete) pages.map { it.copy(renderedPagePath = "") } else pages,
                    exportedCoverPath = if (legacyExportsIncomplete) "" else exportedCover,
                    exportedStripPaths = if (legacyExportsIncomplete) emptyList() else exportedStrips,
                    exportedPdfPath = if (legacyExportsIncomplete) "" else exportedPdf,
                    exportedCbzPath = if (legacyExportsIncomplete) "" else exportedCbz,
                    exportedVersion = if (legacyExportsIncomplete) null else rawCh.exportedVersion,
                    exportOptionsKey = if (legacyExportsIncomplete) "" else rawCh.exportOptionsKey
                )
                imported += rewritten
            }

            val importedBible = parsedBible?.let { parsed ->
                val bibleMediaDir = safeBibleMediaDir(comicStore.rootFilesDir, targetProjectId)
                parsed.mapArchiveMedia { path ->
                    rewritePath(path, null, bibleMediaDir, requireImage = true)
                }.copy(projectId = targetProjectId)
            }
            checkActive()
            comicStore.installEditableBundle(
                targetProjectId, imported, stagedMedia, importedBible, checkActive, parsedProductionSettings
            )
            return imported.size
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private const val MAX_BUNDLE_ENTRY_BYTES = 512L * 1024L * 1024L
    private const val MAX_BUNDLE_JSON_ENTRY_BYTES = 32L * 1024L * 1024L
    private const val MAX_BUNDLE_ENTRY_COUNT = 100_000

    @Serializable
    private data class ComicEditableChaptersManifest(
        val files: List<String> = emptyList(),
        val totalChapters: Int = 0
    )

    private fun isImageMediaName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in setOf("png", "jpg", "jpeg", "webp")
    }

    private fun generateImportChapterId(usedIds: Set<String>): String {
        while (true) {
            val candidate = "import_${java.util.UUID.randomUUID().toString().replace("-", "").take(16)}"
            if (candidate !in usedIds) return candidate
        }
    }

    private fun safeChapterSubdir(
        rootFilesDir: File,
        projectId: String,
        chapterId: String,
        dirName: String
    ): File {
        require(ComicPublishManifest.isSafeProjectId(projectId)) { "无效的目标工程 ID：$projectId" }
        require(ComicPublishManifest.isSafeProjectId(chapterId)) { "无效的章节 ID：$chapterId" }
        require(dirName == "media" || dirName == "exports") { "无效的章节子目录：$dirName" }
        val comicsRoot = File(rootFilesDir, "agent_comics").canonicalFile
        val projectDir = File(comicsRoot, projectId).canonicalFile
        val chapterDir = File(projectDir, chapterId).canonicalFile
        val dir = File(chapterDir, dirName).canonicalFile
        require(projectDir.toPath().startsWith(comicsRoot.toPath()) && projectDir.toPath() != comicsRoot.toPath() &&
            chapterDir.toPath().startsWith(projectDir.toPath()) && chapterDir.toPath() != projectDir.toPath() &&
            dir.toPath().startsWith(chapterDir.toPath()) && dir.toPath() != chapterDir.toPath()) {
            "工程包素材目标路径超出工程范围"
        }
        return dir
    }

    private fun safeBibleMediaDir(rootFilesDir: File, projectId: String): File {
        require(ComicPublishManifest.isSafeProjectId(projectId)) { "无效的目标工程 ID：$projectId" }
        val comicsRoot = File(rootFilesDir, "agent_comics").canonicalFile
        val dir = File(comicsRoot, "$projectId/bible_media").canonicalFile
        require(dir.toPath().startsWith(comicsRoot.toPath()) && dir.toPath() != comicsRoot.toPath()) {
            "视觉圣经媒体目录超出工程范围"
        }
        return dir
    }

    private fun addZipFileEntry(entries: MutableMap<String, File>, name: String, file: File) {
        require(ComicPublishManifest.isSafeZipEntryName(name)) { "非法 ZIP 条目路径：$name" }
        require(name !in entries) { "ZIP 存在重复导出条目：$name" }
        entries[name] = file
    }

    private fun addZipTextEntry(
        textEntries: MutableMap<String, ByteArray>,
        fileEntries: Map<String, File>,
        name: String,
        bytes: ByteArray
    ) {
        require(ComicPublishManifest.isSafeZipEntryName(name)) { "非法 ZIP 条目路径：$name" }
        require(name !in textEntries && name !in fileEntries) { "ZIP 存在重复导出条目：$name" }
        textEntries[name] = bytes
    }

    private fun writeZipFromFiles(
        fileEntries: Map<String, File>,
        byteEntries: Map<String, ByteArray>,
        outputZip: File,
        maxArchiveBytes: Long = Long.MAX_VALUE,
        withCommit: (() -> Unit) -> Unit = { commit -> commit() }
    ) {
        val allNames = fileEntries.keys + byteEntries.keys
        require(allNames.size == fileEntries.size + byteEntries.size) { "ZIP 存在重复导出条目" }
        allNames.forEach { name ->
            require(ComicPublishManifest.isSafeZipEntryName(name)) { "非法 ZIP 条目路径：$name" }
        }
        ComicExporter.writeFileAtomically(outputZip, withCommit = { commit ->
            checkRenderActive()
            withCommit {
                checkRenderActive()
                commit()
            }
        }) { rawOut ->
            // Count the actual ZIP stream (including its central directory) before atomic rename.
            ZipOutputStream(object : java.io.FilterOutputStream(rawOut) {
                private var remaining = maxArchiveBytes
                private fun count(bytes: Int) {
                    checkRenderActive()
                    require(bytes <= remaining) { "工程包超过导入大小上限，请减少素材后重试" }
                    remaining -= bytes
                }
                override fun close() = flush()
                override fun write(b: Int) {
                    count(1)
                    rawOut.write(b)
                }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    count(len)
                    rawOut.write(b, off, len)
                }
            }).use { zip ->
                val buf = ByteArray(16_384)
                fileEntries.forEach { (name, file) ->
                    if (!file.isFile) throw IOException("缺失导出文件：${file.name}")
                    zip.putNextEntry(ZipEntry(name))
                    FileInputStream(file).use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            zip.write(buf, 0, n)
                        }
                    }
                    zip.closeEntry()
                }
                byteEntries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                zip.finish()
            }
        }
    }
}
