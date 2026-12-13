package com.huangguo.drama.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.domain.model.DramaGenre
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/**
 * 多平台发布规格预设。
 *
 * 覆盖主流中长视频、短视频、图文种草与通用母版归档场景，提供分辨率、推荐码率、
 * 封面比例、分P/章节时间轴能力以及标题和标签约束。
 */
enum class PublishPlatformPreset(
    val id: String,
    val displayName: String,
    val aspectRatio: String,
    val targetWidth: Int,
    val targetHeight: Int,
    val supportedResolutions: List<String>,
    val recommendedBitrateMbps: Int,
    val coverAspectRatio: String,
    val supportsChapters: Boolean,
    val supportsMultiPart: Boolean,
    val maxTitleLength: Int,
    val maxTagCount: Int,
    val description: String
) {
    BILIBILI_1080P(
        id = "bilibili_1080p",
        displayName = "B站 1080P 横屏",
        aspectRatio = "16:9",
        targetWidth = 1920,
        targetHeight = 1080,
        supportedResolutions = listOf("1920x1080"),
        recommendedBitrateMbps = 8,
        coverAspectRatio = "16:10 / 16:9",
        supportsChapters = true,
        supportsMultiPart = true,
        maxTitleLength = 80,
        maxTagCount = 10,
        description = "16:9 1920x1080，推荐码率 8Mbps，封面 16:10/16:9，支持分P与章节时间戳"
    ),
    YOUTUBE_4K_READY(
        id = "youtube_4k_ready",
        displayName = "YouTube 4K 影院",
        aspectRatio = "16:9",
        targetWidth = 3840,
        targetHeight = 2160,
        supportedResolutions = listOf("1920x1080", "3840x2160"),
        recommendedBitrateMbps = 35,
        coverAspectRatio = "16:9",
        supportsChapters = true,
        supportsMultiPart = false,
        maxTitleLength = 100,
        maxTagCount = 15,
        description = "16:9 1920x1080/3840x2160，章节时间戳 00:00 格式，适合长篇剧集出海与高清归档"
    ),
    DOUYIN_VERTICAL(
        id = "douyin_vertical",
        displayName = "抖音 9:16 竖屏",
        aspectRatio = "9:16",
        targetWidth = 1080,
        targetHeight = 1920,
        supportedResolutions = listOf("1080x1920"),
        recommendedBitrateMbps = 6,
        coverAspectRatio = "3:4 / 9:16",
        supportsChapters = false,
        supportsMultiPart = false,
        maxTitleLength = 55,
        maxTagCount = 5,
        description = "9:16 1080x1920，竖屏封面 3:4/9:16，短平快爆点文案与精简短标签"
    ),
    XIAOHONGSHU_PORTRAIT(
        id = "xiaohongshu_portrait",
        displayName = "小红书 3:4 竖图",
        aspectRatio = "3:4",
        targetWidth = 1080,
        targetHeight = 1440,
        supportedResolutions = listOf("1080x1440", "1080x1920"),
        recommendedBitrateMbps = 6,
        coverAspectRatio = "3:4 / 9:16",
        supportsChapters = false,
        supportsMultiPart = false,
        maxTitleLength = 20,
        maxTagCount = 8,
        description = "3:4/9:16 1080x1440，强首图吸睛文案与高互动话题标签"
    ),
    UNIVERSAL_ARCHIVE(
        id = "universal_archive",
        displayName = "通用归档发行包",
        aspectRatio = "ORIGINAL",
        targetWidth = 0,
        targetHeight = 0,
        supportedResolutions = listOf("ORIGINAL"),
        recommendedBitrateMbps = 0,
        coverAspectRatio = "ORIGINAL",
        supportsChapters = true,
        supportsMultiPart = true,
        maxTitleLength = 120,
        maxTagCount = 20,
        description = "保留原始成片规格，完整归档全套字幕、封面与发行元数据"
    )
}

/**
 * 多平台发行打包请求。
 */
data class PublishPackageRequest(
    val project: DramaProjectEntity,
    val episodes: List<EpisodeEntity>,
    val shotsByEpisode: Map<String, List<StoryboardShotEntity>>,
    val videoFile: File?,
    val coverFile: File?,
    val subtitleFiles: List<File> = emptyList(),
    val platform: PublishPlatformPreset,
    val includeAiDisclosure: Boolean = true,
    val customTags: List<String> = emptyList(),
    val coverFilesByAspect: Map<String, File> = emptyMap(),
    val episodeId: String? = null
)

/** 仅接受本集导出命名，防止 ep_1 误命中 ep_10、长片或其他项目的字幕。 */
internal fun File.isEpisodeSubtitle(episodeId: String): Boolean {
    if (!isFile || !canRead() || length() <= 0L || Files.isSymbolicLink(toPath())) return false
    if (extension.lowercase(Locale.ROOT) !in setOf("srt", "ass", "vtt")) return false
    val safeId = episodeId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
    val stem = nameWithoutExtension
    return !stem.startsWith("longfilm_") && listOf(episodeId, safeId).any { id ->
        id.isNotBlank() && (stem == id || stem == "Huangguo_$id" || stem == "subtitles_$id")
    }
}

/**
 * 多平台发行打包结果。
 */
data class PublishPackageResult(
    val packageDir: File,
    val zipFile: File?,
    val metadataJsonFile: File,
    val publishCopyFile: File,
    val copiedAssetCount: Int,
    val platform: PublishPlatformPreset
)

/**
 * 多平台发布规格预设与发行元数据打包器（Publish Pack）。
 *
 * 根据目标平台规格生成适配的发布文案（标题、简介、章节时间戳、话题标签、AI 合规声明）
 * 与结构化 `metadata.json`，复制成片、封面和全套字幕资产，并可选输出 `.zip` 发行包。
 */
object PublishPackageGenerator {

    private const val SCHEMA_VERSION = "1.0"
    private const val METADATA_FILE_NAME = "metadata.json"
    private const val PUBLISH_COPY_FILE_NAME = "publish_copy.txt"
    private const val IO_BUFFER_SIZE = 16_384

    private val CHAPTER_PREFIX_REGEX = Regex("第\\s*[0-9零一二三四五六七八九十百千万两]+\\s*章")
    private val UNSAFE_PATH_CHARS_REGEX = Regex("[^a-zA-Z0-9\\u4E00-\\u9FFF._-]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val ASPECT_RATIO_REGEX = Regex("(\\d+)\\s*:\\s*(\\d+)")

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    private data class ChapterTimelineItem(
        val episode: EpisodeEntity,
        val chapterLabel: String,
        val startMs: Long,
        val durationMs: Long,
        val timestamp: String,
        val shotCount: Int
    )

    /**
     * 按集数顺序生成 `00:00 第1章 ...` 格式章节时间戳文本（超过 1 小时自动升级为 `HH:MM:SS`）。
     */
    fun buildChapterTimestampsText(
        episodes: List<EpisodeEntity>,
        shotsByEpisode: Map<String, List<StoryboardShotEntity>>
    ): String {
        val timeline = computeChapterTimeline(episodes, shotsByEpisode)
        if (timeline.isEmpty()) return ""
        return timeline.joinToString("\n") { "${it.timestamp} ${it.chapterLabel}" }
    }

    /**
     * 生成目标平台适配的发布文案，包含推荐标题、作品简介、首图建议、章节时间轴、
     * 话题标签及可选的 AI 辅助生成合规声明。
     */
    fun buildPublishCopy(request: PublishPackageRequest): String {
        val platform = request.platform
        val genreLabel = resolveGenreLabel(request.project.genreName)
        val sortedEpisodes = request.episodes.sortedBy { it.episodeNumber }
        val timeline = computeChapterTimeline(sortedEpisodes, request.shotsByEpisode)
        val totalDurationMs = timeline.fold(0L) { acc, item -> safeAddDuration(acc, item.durationMs) }
        val tags = resolveTags(request, genreLabel)
        val recommendedTitle = buildRecommendedTitle(request, genreLabel, sortedEpisodes)
        val synopsisText = buildSynopsisText(request, genreLabel, sortedEpisodes, totalDurationMs)
        val chaptersText = timeline.joinToString("\n") { "${it.timestamp} ${it.chapterLabel}" }

        return buildString {
            appendLine("【发布平台】${platform.displayName}")
            appendLine("【推荐规格】画幅 ${platform.aspectRatio} | 分辨率 ${platform.supportedResolutions.joinToString(" / ")} | 封面 ${platform.coverAspectRatio}" +
                if (platform.recommendedBitrateMbps > 0) " | 推荐码率 ${platform.recommendedBitrateMbps}Mbps" else "")
            appendLine()
            appendLine("【推荐标题】")
            appendLine(recommendedTitle)
            appendLine()

            if (platform == PublishPlatformPreset.XIAOHONGSHU_PORTRAIT) {
                val coverHook = sortedEpisodes.firstOrNull()?.hookEnding?.trim().orEmpty()
                    .ifBlank { request.project.logline.trim() }
                    .ifBlank { "高能名场面，点开即看！" }
                appendLine("【首图吸睛文案】")
                appendLine("主标：${request.project.title.trim().ifBlank { "AI短剧作品" }}")
                appendLine("副标：$coverHook")
                appendLine()
            }

            appendLine("【作品简介】")
            appendLine(synopsisText)

            if (platform.supportsMultiPart && sortedEpisodes.size > 1) {
                appendLine()
                appendLine("【分P目录建议】")
                sortedEpisodes.forEachIndexed { idx, ep ->
                    appendLine("P${idx + 1} ${formatChapterLabel(ep)}")
                }
            }

            if (platform.supportsChapters && chaptersText.isNotBlank()) {
                appendLine()
                appendLine(if (platform == PublishPlatformPreset.YOUTUBE_4K_READY) "【章节时间轴 / Chapters】" else "【章节时间轴】")
                appendLine(chaptersText)
            }

            if (tags.isNotEmpty()) {
                appendLine()
                appendLine("【话题标签】")
                appendLine(tags.joinToString(" ") { "#$it" })
            }

            if (request.includeAiDisclosure) {
                appendLine()
                appendLine("【AI 创作合规声明】")
                appendLine(buildAiDisclosureText(platform))
            }
        }.trimEnd() + "\n"
    }

    /**
     * 生成发行包结构化 `metadata.json` 字符串。
     */
    fun buildMetadataJson(request: PublishPackageRequest): String {
        val sortedEpisodes = request.episodes.sortedBy { it.episodeNumber }
        val timeline = computeChapterTimeline(sortedEpisodes, request.shotsByEpisode)
        val totalShotCount = timeline.sumOf { it.shotCount }
        val totalDurationMs = timeline.fold(0L) { acc, item -> safeAddDuration(acc, item.durationMs) }
        val genreLabel = resolveGenreLabel(request.project.genreName)
        val tags = resolveTags(request, genreLabel)
        val platform = request.platform
        val chaptersText = timeline.joinToString("\n") { "${it.timestamp} ${it.chapterLabel}" }
        val aiDisclosureText = if (request.includeAiDisclosure) buildAiDisclosureText(platform) else ""

        val root: JsonObject = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put("generatedAt", Instant.now().toString())
            put("platform", buildJsonObject {
                put("preset", platform.name)
                put("id", platform.id)
                put("displayName", platform.displayName)
                put("aspectRatio", platform.aspectRatio)
                put("targetWidth", platform.targetWidth)
                put("targetHeight", platform.targetHeight)
                put("supportedResolutions", buildJsonArray {
                    platform.supportedResolutions.forEach { add(it) }
                })
                put("recommendedBitrateMbps", platform.recommendedBitrateMbps)
                put("coverAspectRatio", platform.coverAspectRatio)
                put("supportsChapters", platform.supportsChapters)
                put("supportsMultiPart", platform.supportsMultiPart)
                put("maxTitleLength", platform.maxTitleLength)
                put("maxTagCount", platform.maxTagCount)
                put("description", platform.description)
            })
            put("project", buildJsonObject {
                put("id", request.project.id)
                put("title", request.project.title)
                put("genreName", request.project.genreName)
                put("genreLabel", genreLabel)
                put("logline", request.project.logline)
                put("visualStyle", request.project.visualStyle)
                put("aspectRatio", request.project.aspectRatio)
                put("defaultProviderId", request.project.defaultProviderId)
                put("narratorVoiceId", request.project.narratorVoiceId)
                put("episodeCount", sortedEpisodes.size)
                put("totalShotCount", totalShotCount)
                put("estimatedTotalDurationMs", totalDurationMs)
            })
            put("compliance", buildJsonObject {
                put("includeAiDisclosure", request.includeAiDisclosure)
                put("aiDisclosureText", aiDisclosureText)
            })
            put("tags", buildJsonArray {
                tags.forEach { add(it) }
            })
            put("chapterTimestampsText", chaptersText)
            put("chapters", buildJsonArray {
                timeline.forEach { item ->
                    add(buildJsonObject {
                        put("episodeId", item.episode.id)
                        put("episodeNumber", item.episode.episodeNumber)
                        put("title", item.episode.title)
                        put("chapterLabel", item.chapterLabel)
                        put("timestamp", item.timestamp)
                        put("startMs", item.startMs)
                        put("durationMs", item.durationMs)
                        put("shotCount", item.shotCount)
                        put("synopsis", item.episode.synopsis)
                        put("hookEnding", item.episode.hookEnding)
                    })
                }
            })
            put("assets", buildJsonObject {
                val videoName = request.videoFile?.takeIf { it.isFile }?.name
                val (preferredCover, _) = resolvePreferredCoverFile(
                    platform = request.platform,
                    fallbackCoverFile = request.coverFile,
                    coverFilesByAspect = request.coverFilesByAspect,
                    projectAspectRatio = request.project.aspectRatio
                )
                val coverName = preferredCover?.takeIf { it.isFile }?.name
                if (videoName != null) put("video", videoName) else put("video", "")
                if (coverName != null) put("cover", coverName) else put("cover", "")
                put("subtitles", buildJsonArray {
                    request.subtitleFiles
                        .filter { it.isFile }
                        .forEach { add(it.name) }
                })
            })
        }

        return prettyJson.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    /**
     * 执行完整的多平台发行打包流程：
     * 1. 在 `outputRootDir` 下创建发行包目录；
     * 2. 复制有效的成片、封面与字幕文件；
     * 3. 原子写入 `metadata.json` 与 `publish_copy.txt`；
     * 4. 若 `createZip = true`，经 `.tmp` 原子生成标准 `.zip` 发行包。
     */
    @Synchronized
    fun generatePublishPackage(
        request: PublishPackageRequest,
        outputRootDir: File,
        createZip: Boolean = true,
        coverFilesByAspect: Map<String, File> = emptyMap()
    ): PublishPackageResult {
        val episodeId = request.episodeId
        if (episodeId == null) return writePackage(request, outputRootDir, createZip, coverFilesByAspect)

        val episode = request.episodes.singleOrNull()
        require(episodeId.isNotBlank() && episode != null && episode.id == episodeId && episode.projectId == request.project.id) {
            "单集发行包的章节与工程不匹配"
        }
        require(request.shotsByEpisode.keys.all { it == episodeId } && request.shotsByEpisode[episodeId].orEmpty().all {
            it.projectId == episode.projectId && it.episodeId == episodeId && it.updatedAt <= episode.exportedAt
        }) { "分镜或章节已变化，请重新导出当前集成片" }
        val film = requireNotNull(request.videoFile) { "请先导出当前集成片" }
        require(episode.exportedAt > 0L && episode.exportedVideoPath.isNotBlank() &&
            File(episode.exportedVideoPath.trim().removePrefix("file://")).canonicalFile == film.canonicalFile
        ) { "发行视频与当前集成片不一致，请重新导出成片" }
        val report = VideoQualityInspector.inspectExportedEpisode(film, expectedMinDurationMs = 1L)
        require(report.verified) { "当前集成片不可用：${report.summary}" }
        val latestEdit = request.shotsByEpisode[episodeId].orEmpty().maxOfOrNull { it.updatedAt } ?: 0L
        val scoped = request.copy(subtitleFiles = request.subtitleFiles.filter {
            it.isEpisodeSubtitle(episodeId) && it.lastModified() >= latestEdit
        })
        return writePackage(scoped, outputRootDir, createZip, coverFilesByAspect)
    }

    private fun writePackage(
        request: PublishPackageRequest,
        outputRootDir: File,
        createZip: Boolean,
        coverFilesByAspect: Map<String, File>
    ): PublishPackageResult {
        require(!outputRootDir.exists() || outputRootDir.isDirectory) {
            "Output root path must be a directory: ${outputRootDir.path}"
        }
        if (!outputRootDir.exists() && !outputRootDir.mkdirs()) {
            throw IOException("Failed to create output root directory: ${outputRootDir.path}")
        }

        val slug = sanitizeFileSegment(request.project.title.ifBlank { request.project.id })
        val episodeSuffix = request.episodeId?.let { "_${sanitizeFileSegment(it)}" }.orEmpty()
        val packageDirName = "${slug}${episodeSuffix}_${request.platform.id}_publish_pack"
        val packageDir = File(outputRootDir, packageDirName)
        if (!packageDir.exists() && !packageDir.mkdirs()) {
            throw IOException("Failed to create publish package directory: ${packageDir.path}")
        }

        var copiedAssets = 0
        val packageFiles = mutableListOf<File>()
        val videoDir = File(packageDir, "video")
        val coverDir = File(packageDir, "cover")
        val subtitleDir = File(packageDir, "subtitles")
        val assetDirs = listOf(videoDir, coverDir, subtitleDir)
        require(!Files.isSymbolicLink(packageDir.toPath()) && assetDirs.none { Files.isSymbolicLink(it.toPath()) }) {
            "Publish directories must not be symbolic links"
        }

        val videoFile = request.videoFile?.takeIf { it.isFile && it.canRead() && it.length() > 0L }
        require(request.episodeId == null || videoFile != null) { "打包期间当前集成片已丢失" }
        if (videoFile != null) {
            if (!createZip) {
                val target = File(videoDir, videoFile.name)
                copyFileAtomically(videoFile, target)
                packageFiles += target
            }
            copiedAssets++
        }

        val mergedCoversByAspect = if (coverFilesByAspect.isEmpty()) {
            request.coverFilesByAspect
        } else {
            request.coverFilesByAspect + coverFilesByAspect
        }
        val effectiveRequest = if (mergedCoversByAspect === request.coverFilesByAspect) {
            request
        } else {
            request.copy(coverFilesByAspect = mergedCoversByAspect)
        }
        val (selectedCoverFile, isNativeAspectCover) = resolvePreferredCoverFile(
            platform = effectiveRequest.platform,
            fallbackCoverFile = effectiveRequest.coverFile,
            coverFilesByAspect = effectiveRequest.coverFilesByAspect,
            projectAspectRatio = effectiveRequest.project.aspectRatio
        )
        if (selectedCoverFile != null && selectedCoverFile.exists() && selectedCoverFile.isFile) {
            val targetCover = File(coverDir, selectedCoverFile.name)
            if (isNativeAspectCover) {
                copyFileAtomically(selectedCoverFile, targetCover)
            } else {
                adaptCoverImageAtomically(
                    source = selectedCoverFile,
                    target = targetCover,
                    coverAspectRatioSpec = effectiveRequest.platform.coverAspectRatio
                )
            }
            packageFiles += targetCover
            copiedAssets++
        }

        // 只在本次请求内处理同名字幕冲突，重复导出时覆盖同名旧文件。
        val usedSubtitleNames = mutableSetOf<String>()
        val subtitles = request.subtitleFiles.filter { it.isFile }.distinctBy { it.canonicalPath }.map { source ->
            val target = uniqueTargetFile(subtitleDir, source.name, usedSubtitleNames)
            copyFileAtomically(source, target)
            target
        }
        packageFiles += subtitles
        copiedAssets += subtitles.size

        val metadataJsonFile = File(packageDir, METADATA_FILE_NAME)
        writeTextAtomically(buildMetadataJson(effectiveRequest.copy(subtitleFiles = subtitles)), metadataJsonFile)
        packageFiles += metadataJsonFile

        val publishCopyFile = File(packageDir, PUBLISH_COPY_FILE_NAME)
        writeTextAtomically(buildPublishCopy(request), publishCopyFile)
        packageFiles += publishCopyFile

        val zipFile = if (createZip) {
            val targetZip = File(outputRootDir, "$packageDirName.zip")
            zipPackageAtomically(
                sourceDir = packageDir,
                targetZip = targetZip,
                packageFiles = packageFiles,
                videoFile = videoFile
            )
            targetZip
        } else {
            null
        }

        // 仅清理导出器管理的媒体目录。ZIP 始终只包含本次导出的文件。
        val currentFiles = packageFiles.toSet()
        for (dir in assetDirs) {
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file !in currentFiles && file != videoFile) {
                    Files.deleteIfExists(file.toPath())
                }
            }
        }

        return PublishPackageResult(
            packageDir = packageDir,
            zipFile = zipFile,
            metadataJsonFile = metadataJsonFile,
            publishCopyFile = publishCopyFile,
            copiedAssetCount = copiedAssets,
            platform = request.platform
        )
    }

    private fun computeChapterTimeline(
        episodes: List<EpisodeEntity>,
        shotsByEpisode: Map<String, List<StoryboardShotEntity>>
    ): List<ChapterTimelineItem> {
        val sortedEpisodes = episodes.sortedBy { it.episodeNumber }
        val result = ArrayList<ChapterTimelineItem>(sortedEpisodes.size)
        var offsetMs = 0L

        for (episode in sortedEpisodes) {
            val shots = shotsByEpisode[episode.id].orEmpty().sortedBy { it.shotIndex }
            val chapterDurationMs = shots.fold(0L) { acc, shot ->
                val shotMs = maxOf(
                    shot.durationSeconds.coerceAtLeast(1).toLong() * 1_000L,
                    shot.audioDurationMs.coerceAtLeast(0L)
                )
                safeAddDuration(acc, shotMs)
            }
            result += ChapterTimelineItem(
                episode = episode,
                chapterLabel = formatChapterLabel(episode),
                startMs = offsetMs,
                durationMs = chapterDurationMs,
                timestamp = formatChapterTimestamp(offsetMs),
                shotCount = shots.size
            )
            offsetMs = safeAddDuration(offsetMs, chapterDurationMs)
        }
        return result
    }

    private fun formatChapterTimestamp(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun formatChapterLabel(episode: EpisodeEntity): String {
        val chapterNo = episode.episodeNumber.coerceAtLeast(1)
        val cleanTitle = episode.title.replace(WHITESPACE_REGEX, " ").trim()
        return when {
            cleanTitle.isEmpty() -> "第${chapterNo}章"
            CHAPTER_PREFIX_REGEX.containsMatchIn(cleanTitle) -> cleanTitle
            else -> "第${chapterNo}章 $cleanTitle"
        }
    }

    private fun buildRecommendedTitle(
        request: PublishPackageRequest,
        genreLabel: String,
        sortedEpisodes: List<EpisodeEntity>
    ): String {
        val baseTitle = request.project.title.trim().ifBlank { "AI短剧作品" }
        val firstEpisode = sortedEpisodes.firstOrNull()
        val hook = firstEpisode?.hookEnding?.trim().orEmpty()
        val rawTitle = when (request.platform) {
            PublishPlatformPreset.BILIBILI_1080P -> {
                val partSuffix = if (sortedEpisodes.size > 1) "（全${sortedEpisodes.size}章合集）" else ""
                "【$genreLabel】$baseTitle$partSuffix"
            }
            PublishPlatformPreset.YOUTUBE_4K_READY -> {
                val epSuffix = if (sortedEpisodes.size > 1) " | Full ${sortedEpisodes.size} Chapters" else ""
                "$baseTitle [$genreLabel · 4K]$epSuffix"
            }
            PublishPlatformPreset.DOUYIN_VERTICAL -> {
                if (hook.isNotBlank()) "$baseTitle：$hook" else "$baseTitle｜高能$genreLabel"
            }
            PublishPlatformPreset.XIAOHONGSHU_PORTRAIT -> {
                val shortHook = hook.take(10).ifBlank { "一口气看完" }
                "$baseTitle｜$shortHook"
            }
            PublishPlatformPreset.UNIVERSAL_ARCHIVE -> {
                val epSuffix = if (sortedEpisodes.isNotEmpty()) "（共${sortedEpisodes.size}章）" else ""
                "$baseTitle - $genreLabel$epSuffix"
            }
        }
        return truncateWithEllipsis(rawTitle, request.platform.maxTitleLength)
    }

    private fun buildSynopsisText(
        request: PublishPackageRequest,
        genreLabel: String,
        sortedEpisodes: List<EpisodeEntity>,
        totalDurationMs: Long
    ): String {
        val parts = mutableListOf<String>()
        val logline = request.project.logline.trim()
        if (logline.isNotEmpty()) {
            parts += logline
        }
        val firstSynopsis = sortedEpisodes.firstOrNull()?.synopsis?.trim().orEmpty()
        if (firstSynopsis.isNotEmpty() && firstSynopsis != logline) {
            parts += firstSynopsis
        }
        val styleInfo = buildList {
            if (genreLabel.isNotBlank()) add("题材：$genreLabel")
            if (request.project.visualStyle.isNotBlank()) add("画风：${request.project.visualStyle.trim()}")
            if (sortedEpisodes.isNotEmpty()) add("章节数：${sortedEpisodes.size}")
            if (totalDurationMs > 0L) add("预计时长：${formatChapterTimestamp(totalDurationMs)}")
        }.joinToString(" | ")
        if (styleInfo.isNotEmpty()) {
            parts += styleInfo
        }
        return if (parts.isEmpty()) request.project.title.ifBlank { "AI 影视短剧作品" } else parts.joinToString("\n")
    }

    private fun resolveTags(request: PublishPackageRequest, genreLabel: String): List<String> {
        val raw = LinkedHashSet<String>()
        request.customTags
            .map { it.trim().removePrefix("#").trim() }
            .filter { it.isNotEmpty() }
            .forEach { raw += it }

        if (genreLabel.isNotBlank() && genreLabel != "全部" && genreLabel != "我的作品") {
            raw += genreLabel
        }

        when (request.platform) {
            PublishPlatformPreset.BILIBILI_1080P -> {
                raw += listOf("AI漫剧", "国漫风", "原创短片", "小说改动画")
            }
            PublishPlatformPreset.YOUTUBE_4K_READY -> {
                raw += listOf("AIDrama", "AIFilm", "4K", "ShortFilm")
            }
            PublishPlatformPreset.DOUYIN_VERTICAL -> {
                raw += listOf("AI短剧", "爆款短剧", "反转")
            }
            PublishPlatformPreset.XIAOHONGSHU_PORTRAIT -> {
                raw += listOf("AI漫剧", "追剧推荐", "神仙画质", "电子榨菜")
            }
            PublishPlatformPreset.UNIVERSAL_ARCHIVE -> {
                raw += listOf("AI短剧", "AI影视", "完整归档")
            }
        }

        val normalized = if (request.platform == PublishPlatformPreset.DOUYIN_VERTICAL) {
            raw.map { tag -> if (tag.length > 10) tag.take(10) else tag }.distinct()
        } else {
            raw.toList()
        }
        return normalized.take(request.platform.maxTagCount)
    }

    private fun buildAiDisclosureText(platform: PublishPlatformPreset): String = when (platform) {
        PublishPlatformPreset.BILIBILI_1080P ->
            "本视频画面/配音含 AI 辅助生成内容，已按哔哩哔哩社区规范标注「AI生成」创作声明，仅供娱乐欣赏。"
        PublishPlatformPreset.YOUTUBE_4K_READY ->
            "AI Disclosure: This video contains altered or synthetic visuals/audio created with AI assistance, disclosed in accordance with YouTube synthetic content policies."
        PublishPlatformPreset.DOUYIN_VERTICAL ->
            "本作品含 AI 辅助生成内容，发布时请按抖音平台规范勾选「AI生成」标识。"
        PublishPlatformPreset.XIAOHONGSHU_PORTRAIT ->
            "本笔记视频与封面含 AI 辅助创作内容，发布时请勾选小红书「AI创作声明」。"
        PublishPlatformPreset.UNIVERSAL_ARCHIVE ->
            "本发行包内容包含 AI 辅助生成素材（画面/音频/字幕），分发至各内容平台时请遵循对应平台的 AI 生成内容披露规范。"
    }

    private fun resolveGenreLabel(genreName: String): String =
        runCatching { DramaGenre.valueOf(genreName).label }
            .getOrElse { genreName.ifBlank { DramaGenre.AI_COMIC.label } }

    private fun truncateWithEllipsis(text: String, maxLength: Int): String {
        val clean = text.replace(WHITESPACE_REGEX, " ").trim()
        if (maxLength <= 0 || clean.length <= maxLength) return clean
        return if (maxLength <= 1) clean.take(1) else clean.take(maxLength - 1).trimEnd() + "…"
    }

    private fun sanitizeFileSegment(raw: String): String {
        val cleaned = raw.trim().replace(UNSAFE_PATH_CHARS_REGEX, "_").trim('_')
        return if (cleaned.isEmpty()) "project" else cleaned.take(48)
    }

    private fun uniqueTargetFile(parentDir: File, originalName: String, usedNames: MutableSet<String>): File {
        val safeName = originalName.ifBlank { "asset.bin" }
        var candidate = safeName
        val dotIdx = safeName.lastIndexOf('.')
        val base = if (dotIdx > 0) safeName.substring(0, dotIdx) else safeName
        val ext = if (dotIdx > 0) safeName.substring(dotIdx) else ""
        var counter = 1
        while (!usedNames.add(candidate.lowercase(Locale.ROOT))) {
            candidate = "${base}_$counter$ext"
            counter++
        }
        return File(parentDir, candidate)
    }

    private fun safeAddDuration(baseMs: Long, deltaMs: Long): Long {
        val safeBase = baseMs.coerceAtLeast(0L)
        val safeDelta = deltaMs.coerceAtLeast(0L)
        return if (Long.MAX_VALUE - safeBase < safeDelta) Long.MAX_VALUE else safeBase + safeDelta
    }

    private fun copyFileAtomically(source: File, target: File) {
        val parent = target.parentFile ?: File(".")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create parent directory: ${parent.path}")
        }
        val tmpFile = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        var succeeded = false
        try {
            BufferedInputStream(FileInputStream(source), IO_BUFFER_SIZE).use { input ->
                BufferedOutputStream(FileOutputStream(tmpFile), IO_BUFFER_SIZE).use { output ->
                    input.copyTo(output, IO_BUFFER_SIZE)
                    output.flush()
                }
            }
            moveReplacing(tmpFile, target)
            succeeded = true
        } finally {
            if (!succeeded && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun writeTextAtomically(content: String, target: File) {
        val parent = target.parentFile ?: File(".")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create parent directory: ${parent.path}")
        }
        val tmpFile = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        var succeeded = false
        try {
            tmpFile.writeText(content, Charsets.UTF_8)
            moveReplacing(tmpFile, target)
            succeeded = true
        } finally {
            if (!succeeded && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    internal fun resolvePreferredCoverFile(
        platform: PublishPlatformPreset,
        fallbackCoverFile: File?,
        coverFilesByAspect: Map<String, File>,
        projectAspectRatio: String = ""
    ): Pair<File?, Boolean> {
        if (coverFilesByAspect.isNotEmpty()) {
            val normalizedMap = LinkedHashMap<String, File>(coverFilesByAspect.size)
            for ((rawKey, file) in coverFilesByAspect) {
                if (file.exists() && file.isFile && file.length() > 0L) {
                    val key = normalizeAspectKey(rawKey)
                    if (key.isNotEmpty()) {
                        normalizedMap[key] = file
                    }
                }
            }
            if (normalizedMap.isNotEmpty()) {
                val candidateKeys = buildList {
                    ASPECT_RATIO_REGEX.findAll(platform.coverAspectRatio).forEach { match ->
                        add("${match.groupValues[1]}:${match.groupValues[2]}")
                    }
                    ASPECT_RATIO_REGEX.findAll(platform.aspectRatio).forEach { match ->
                        val ratio = "${match.groupValues[1]}:${match.groupValues[2]}"
                        if (ratio !in this) add(ratio)
                    }
                    if (platform == PublishPlatformPreset.UNIVERSAL_ARCHIVE && projectAspectRatio.isNotBlank()) {
                        val normalizedProj = normalizeAspectKey(projectAspectRatio)
                        if (normalizedProj.isNotEmpty() && normalizedProj !in this) {
                            add(normalizedProj)
                        }
                    }
                }
                for (key in candidateKeys) {
                    val matched = normalizedMap[key]
                    if (matched != null) {
                        return matched to true
                    }
                }
                if (platform == PublishPlatformPreset.UNIVERSAL_ARCHIVE &&
                    (fallbackCoverFile == null || !fallbackCoverFile.exists() || !fallbackCoverFile.isFile)
                ) {
                    return normalizedMap.values.first() to true
                }
            }
        }
        val validFallback = fallbackCoverFile?.takeIf { it.exists() && it.isFile }
        return validFallback to false
    }

    private fun normalizeAspectKey(raw: String): String {
        val match = ASPECT_RATIO_REGEX.find(raw)
        return if (match != null) {
            "${match.groupValues[1]}:${match.groupValues[2]}"
        } else {
            raw.trim().lowercase(Locale.US)
        }
    }

    internal fun parsePrimaryCoverAspectRatio(spec: String): Pair<Int, Int>? {
        val trimmed = spec.trim()
        if (trimmed.isEmpty() || trimmed.equals("ORIGINAL", ignoreCase = true)) {
            return null
        }
        val match = ASPECT_RATIO_REGEX.find(trimmed) ?: return null
        val w = match.groupValues[1].toIntOrNull() ?: return null
        val h = match.groupValues[2].toIntOrNull() ?: return null
        return if (w > 0 && h > 0) w to h else null
    }

    internal fun computeCenterCropRect(
        srcWidth: Int,
        srcHeight: Int,
        ratioWidth: Int,
        ratioHeight: Int
    ): IntArray {
        if (srcWidth <= 0 || srcHeight <= 0 || ratioWidth <= 0 || ratioHeight <= 0) {
            return intArrayOf(0, 0, srcWidth.coerceAtLeast(0), srcHeight.coerceAtLeast(0))
        }
        val srcRatio = srcWidth.toDouble() / srcHeight.toDouble()
        val targetRatio = ratioWidth.toDouble() / ratioHeight.toDouble()
        if (abs(srcRatio - targetRatio) < 0.005) {
            return intArrayOf(0, 0, srcWidth, srcHeight)
        }
        val cropW: Int
        val cropH: Int
        if (srcRatio > targetRatio) {
            cropH = srcHeight
            cropW = (srcHeight * targetRatio).toInt().coerceIn(1, srcWidth)
        } else {
            cropW = srcWidth
            cropH = (srcWidth / targetRatio).toInt().coerceIn(1, srcHeight)
        }
        val cropX = ((srcWidth - cropW) / 2).coerceAtLeast(0)
        val cropY = ((srcHeight - cropH) / 2).coerceAtLeast(0)
        return intArrayOf(cropX, cropY, cropW, cropH)
    }

    private fun adaptCoverImageAtomically(
        source: File,
        target: File,
        coverAspectRatioSpec: String
    ) {
        val ratio = parsePrimaryCoverAspectRatio(coverAspectRatioSpec)
        if (ratio == null) {
            copyFileAtomically(source, target)
            return
        }
        val (ratioW, ratioH) = ratio
        val croppedViaAndroid = runCatching {
            cropCoverWithAndroidBitmap(source, target, ratioW, ratioH)
        }.getOrDefault(false)
        if (croppedViaAndroid) return

        val croppedViaJvm = runCatching {
            cropCoverWithJvmImageIo(source, target, ratioW, ratioH)
        }.getOrDefault(false)
        if (croppedViaJvm) return

        copyFileAtomically(source, target)
    }

    private fun cropCoverWithAndroidBitmap(
        source: File,
        target: File,
        ratioW: Int,
        ratioH: Int
    ): Boolean {
        val decoded = BitmapFactory.decodeFile(source.absolutePath) ?: return false
        var cropped: Bitmap? = null
        try {
            val rect = computeCenterCropRect(decoded.width, decoded.height, ratioW, ratioH)
            val cropX = rect[0]
            val cropY = rect[1]
            val cropW = rect[2]
            val cropH = rect[3]
            if (cropX == 0 && cropY == 0 && cropW == decoded.width && cropH == decoded.height) {
                copyFileAtomically(source, target)
                return true
            }
            cropped = Bitmap.createBitmap(decoded, cropX, cropY, cropW, cropH)
            val parent = target.parentFile ?: File(".")
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Failed to create parent directory: ${parent.path}")
            }
            val tmpFile = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
            var succeeded = false
            try {
                val ext = target.extension.lowercase(Locale.US)
                val format = if (ext == "jpg" || ext == "jpeg") {
                    Bitmap.CompressFormat.JPEG
                } else {
                    Bitmap.CompressFormat.PNG
                }
                val quality = if (format == Bitmap.CompressFormat.JPEG) 92 else 100
                BufferedOutputStream(FileOutputStream(tmpFile), IO_BUFFER_SIZE).use { out ->
                    if (!cropped.compress(format, quality, out)) {
                        return false
                    }
                    out.flush()
                }
                moveReplacing(tmpFile, target)
                succeeded = true
                return true
            } finally {
                if (!succeeded && tmpFile.exists()) {
                    runCatching { tmpFile.delete() }
                }
            }
        } finally {
            if (cropped != null && cropped !== decoded && !cropped.isRecycled) {
                cropped.recycle()
            }
            if (!decoded.isRecycled) {
                decoded.recycle()
            }
        }
    }

    private fun cropCoverWithJvmImageIo(
        source: File,
        target: File,
        ratioW: Int,
        ratioH: Int
    ): Boolean {
        val imageIoClass = Class.forName("javax.imageio.ImageIO")
        val readMethod = imageIoClass.getMethod("read", File::class.java)
        val bufferedImage = readMethod.invoke(null, source) ?: return false
        val width = (bufferedImage.javaClass.getMethod("getWidth").invoke(bufferedImage) as Int)
        val height = (bufferedImage.javaClass.getMethod("getHeight").invoke(bufferedImage) as Int)
        val rect = computeCenterCropRect(width, height, ratioW, ratioH)
        val cropX = rect[0]
        val cropY = rect[1]
        val cropW = rect[2]
        val cropH = rect[3]
        if (cropX == 0 && cropY == 0 && cropW == width && cropH == height) {
            copyFileAtomically(source, target)
            return true
        }
        val getSubimageMethod = bufferedImage.javaClass.getMethod(
            "getSubimage",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        )
        val cropped = getSubimageMethod.invoke(bufferedImage, cropX, cropY, cropW, cropH)
        val parent = target.parentFile ?: File(".")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create parent directory: ${parent.path}")
        }
        val tmpFile = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        var succeeded = false
        try {
            val ext = target.extension.lowercase(Locale.US)
            val formatName = if (ext == "jpg" || ext == "jpeg") "jpg" else "png"
            val renderedImageClass = Class.forName("java.awt.image.RenderedImage")
            val writeMethod = imageIoClass.getMethod("write", renderedImageClass, String::class.java, File::class.java)
            val written = writeMethod.invoke(null, cropped, formatName, tmpFile) as Boolean
            if (!written) return false
            moveReplacing(tmpFile, target)
            succeeded = true
            return true
        } finally {
            if (!succeeded && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun computeCrc32(file: File): Long {
        val crc = CRC32()
        val buffer = ByteArray(IO_BUFFER_SIZE)
        BufferedInputStream(FileInputStream(file), IO_BUFFER_SIZE).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                crc.update(buffer, 0, read)
            }
        }
        return crc.value
    }

    private fun zipPackageAtomically(
        sourceDir: File,
        targetZip: File,
        packageFiles: List<File>,
        videoFile: File?
    ) {
        val parent = targetZip.parentFile ?: File(".")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create zip parent directory: ${parent.path}")
        }
        val tmpFile = File(parent, ".${targetZip.name}.${System.nanoTime()}.tmp")
        var succeeded = false
        try {
            val allEntries = packageFiles.mapTo(mutableListOf()) { file ->
                Triple(file.relativeTo(sourceDir).invariantSeparatorsPath, file, false)
            }
            if (videoFile != null) {
                // 直接从源视频流式 STORED 写入，避免重复落盘和压缩。
                allEntries += Triple("video/${videoFile.name}", videoFile, true)
            }
            allEntries.sortBy { it.first }

            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpFile), IO_BUFFER_SIZE)).use { zos ->
                for ((relPath, file, useStored) in allEntries) {
                    val entry = ZipEntry(relPath)
                    if (useStored) {
                        val fileSize = file.length()
                        val crcValue = computeCrc32(file)
                        entry.method = ZipEntry.STORED
                        entry.size = fileSize
                        entry.compressedSize = fileSize
                        entry.crc = crcValue
                    }
                    zos.putNextEntry(entry)
                    BufferedInputStream(FileInputStream(file), IO_BUFFER_SIZE).use { input ->
                        input.copyTo(zos, IO_BUFFER_SIZE)
                    }
                    zos.closeEntry()
                }
                zos.flush()
            }
            moveReplacing(tmpFile, targetZip)
            succeeded = true
        } finally {
            if (!succeeded && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun moveReplacing(tmpFile: File, target: File) {
        try {
            Files.move(
                tmpFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            Files.move(
                tmpFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }
}
