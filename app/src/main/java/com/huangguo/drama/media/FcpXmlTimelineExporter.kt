package com.huangguo.drama.media

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.ShotSfxMixSpec
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToLong

/**
 * FCPXML 1.10 专业剪辑软件（Final Cut Pro / DaVinci Resolve / Premiere Pro）工程导出配置。
 */
data class FcpXmlExportOptions(
    val frameRate: Int = 24,
    val width: Int = 1920,
    val height: Int = 1080,
    val includeReviewMarkers: Boolean = true,
    val includeBgmAndSfxTracks: Boolean = true,
    val sfxMixSpecs: Map<String, ShotSfxMixSpec> = emptyMap()
)

/**
 * FCPXML 1.10 导出统计结果。
 */
data class FcpXmlExportResult(
    val xmlFile: File,
    val episodeCount: Int,
    val shotCount: Int,
    val markerCount: Int,
    val missingMediaCount: Int
)

/**
 * FCPXML 1.10 专业剪辑软件时间轴导出器。
 *
 * 使用纯 Kotlin 标准库生成符合 FCPXML 1.10 规范的工程文件（零新增第三方依赖），
 * 支持：
 * - 单集导出与多章合集导出（每章开头自动插入 `<chapter-marker>`）
 * - `<resources>` 本地音视频素材自动去重及缺失素材安全占位（`hasVideo="0"`）
 * - 导演审片批注（`ShotReviewNote`）映射为时间轴 `<marker>` 与已解决 `<note>`
 * - 多音轨挂载：对白（`lane="1" audioRole="dialogue"`）、BGM（`lane="2" audioRole="music"`）、SFX（`lane="3" audioRole="effects"`）
 */
class FcpXmlTimelineExporter(
    private val videoHasAudioProbe: (File) -> Boolean = ::defaultProbeVideoHasAudio
) {

    private data class ResourceAsset(
        val id: String,
        val name: String,
        var srcUri: String,
        var durationFrames: Long,
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val formatId: String? = null,
        val sourceFile: File? = null
    )

    private data class AttachedAudioClip(
        val assetId: String,
        val lane: Int,
        val role: String,
        val name: String,
        val offsetFramesInParent: Long,
        val startFrames: Long,
        val durationFrames: Long,
        val gain: Float = 1f
    )

    private data class ChapterMarkerEntry(
        val startFramesInParent: Long,
        val value: String
    )

    private data class ReviewMarkerEntry(
        val startFramesInParent: Long,
        val value: String
    )

    private data class SpineClip(
        val isGap: Boolean,
        val assetId: String?,
        val name: String,
        val offsetFrames: Long,
        val startFrames: Long,
        val durationFrames: Long,
        val hasVideo: Boolean,
        val chapterMarkers: MutableList<ChapterMarkerEntry> = mutableListOf(),
        val reviewMarkers: MutableList<ReviewMarkerEntry> = mutableListOf(),
        val resolvedNotes: MutableList<String> = mutableListOf(),
        val attachedAudioClips: MutableList<AttachedAudioClip> = mutableListOf()
    )

    private data class BuiltTimeline(
        val xmlContent: String,
        val episodeCount: Int,
        val shotCount: Int,
        val markerCount: Int,
        val missingMediaCount: Int,
        val packagedMediaEntries: List<Pair<String, File>>
    )

    /**
     * 导出单集 FCPXML 1.10 工程文件。
     */
    fun exportEpisodeFcpXml(
        project: DramaProjectEntity,
        episode: EpisodeEntity,
        shots: List<StoryboardShotEntity>,
        reviewNotes: List<ShotReviewNote>,
        outputFile: File,
        options: FcpXmlExportOptions = FcpXmlExportOptions(),
        bgmFile: File? = null,
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry> = emptyMap(),
        boundaries: EpisodeBoundaryClips = EpisodeBoundaryClips()
    ): FcpXmlExportResult {
        val bgmMap = if (bgmFile != null) mapOf(episode.id to bgmFile) else emptyMap()
        return exportInternal(
            project = project,
            episodesWithShots = listOf(episode to shots),
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = options,
            isMultiChapter = false,
            bgmFilesByEpisodeId = bgmMap,
            shotPlans = shotPlans,
            boundariesByEpisode = mapOf(episode.id to boundaries)
        )
    }

    /**
     * 导出多章合集 FCPXML 1.10 工程文件，并在每章开头插入 `<chapter-marker>`。
     */
    fun exportMultiChapterFcpXml(
        project: DramaProjectEntity,
        episodesWithShots: List<Pair<EpisodeEntity, List<StoryboardShotEntity>>>,
        reviewNotes: List<ShotReviewNote>,
        outputFile: File,
        options: FcpXmlExportOptions = FcpXmlExportOptions(),
        bgmFilesByEpisodeId: Map<String, File> = emptyMap(),
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry> = emptyMap(),
        boundariesByEpisode: Map<String, EpisodeBoundaryClips> = emptyMap()
    ): FcpXmlExportResult {
        require(episodesWithShots.isNotEmpty()) { "至少需要选择一个章节才能导出多章 FCPXML 工程" }
        return exportInternal(
            project = project,
            episodesWithShots = episodesWithShots,
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = options,
            isMultiChapter = true,
            bgmFilesByEpisodeId = bgmFilesByEpisodeId,
            shotPlans = shotPlans,
            boundariesByEpisode = boundariesByEpisode
        )
    }

    /**
     * 导出单集自包含 FCPXML 1.10 工程 ZIP 包。
     *
     * 将引用的本地视频、对白音频、SFX 与 BGM 打包到 ZIP 内 `media/` 目录，
     * XML 中使用相对路径 `file://./media/<filename>`，避免导入 DaVinci Resolve / Final Cut Pro 时离线。
     */
    fun exportFcpXmlPackageZip(
        project: DramaProjectEntity,
        episode: EpisodeEntity,
        shots: List<StoryboardShotEntity>,
        reviewNotes: List<ShotReviewNote> = emptyList(),
        outputZipFile: File,
        options: FcpXmlExportOptions = FcpXmlExportOptions(),
        bgmFile: File? = null,
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry> = emptyMap(),
        boundaries: EpisodeBoundaryClips = EpisodeBoundaryClips()
    ): FcpXmlExportResult {
        val bgmMap = if (bgmFile != null) mapOf(episode.id to bgmFile) else emptyMap()
        return exportPackageZipInternal(
            project = project,
            episodesWithShots = listOf(episode to shots),
            reviewNotes = reviewNotes,
            outputZipFile = outputZipFile,
            options = options,
            isMultiChapter = false,
            bgmFilesByEpisodeId = bgmMap,
            shotPlans = shotPlans,
            boundariesByEpisode = mapOf(episode.id to boundaries)
        )
    }

    /**
     * 导出多章自包含 FCPXML 1.10 工程 ZIP 包。
     *
     * 将引用的本地视频、对白音频、SFX 与 BGM 打包到 ZIP 内 `media/` 目录，
     * XML 中使用相对路径 `file://./media/<filename>`，避免导入 DaVinci Resolve / Final Cut Pro 时离线。
     */
    fun exportFcpXmlPackageZip(
        project: DramaProjectEntity,
        episodesWithShots: List<Pair<EpisodeEntity, List<StoryboardShotEntity>>>,
        reviewNotes: List<ShotReviewNote> = emptyList(),
        outputZipFile: File,
        options: FcpXmlExportOptions = FcpXmlExportOptions(),
        bgmFilesByEpisodeId: Map<String, File> = emptyMap(),
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry> = emptyMap(),
        boundariesByEpisode: Map<String, EpisodeBoundaryClips> = emptyMap()
    ): FcpXmlExportResult {
        require(episodesWithShots.isNotEmpty()) { "至少需要选择一个章节才能导出 FCPXML 工程包" }
        return exportPackageZipInternal(
            project = project,
            episodesWithShots = episodesWithShots,
            reviewNotes = reviewNotes,
            outputZipFile = outputZipFile,
            options = options,
            isMultiChapter = episodesWithShots.size > 1,
            bgmFilesByEpisodeId = bgmFilesByEpisodeId,
            shotPlans = shotPlans,
            boundariesByEpisode = boundariesByEpisode
        )
    }

    private fun exportPackageZipInternal(
        project: DramaProjectEntity,
        episodesWithShots: List<Pair<EpisodeEntity, List<StoryboardShotEntity>>>,
        reviewNotes: List<ShotReviewNote>,
        outputZipFile: File,
        options: FcpXmlExportOptions,
        isMultiChapter: Boolean,
        bgmFilesByEpisodeId: Map<String, File>,
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry>,
        boundariesByEpisode: Map<String, EpisodeBoundaryClips>
    ): FcpXmlExportResult {
        val parentDir = outputZipFile.parentFile ?: File(".")
        parentDir.mkdirs()
        val stagingMediaDir = File(parentDir, ".fcpxml_pkg_media_${System.nanoTime()}").apply { mkdirs() }
        val tmpZip = File(parentDir, ".${outputZipFile.name}.${System.nanoTime()}.tmp")
        var succeeded = false
        try {
            val built = buildTimeline(
                project = project,
                episodesWithShots = episodesWithShots,
                reviewNotes = reviewNotes,
                companionMediaDir = stagingMediaDir,
                options = options,
                isMultiChapter = isMultiChapter,
                bgmFilesByEpisodeId = bgmFilesByEpisodeId,
                packageRelativeMedia = true,
                shotPlans = shotPlans,
                boundariesByEpisode = boundariesByEpisode
            )
            check(built.missingMediaCount == 0) { "工程包缺少 ${built.missingMediaCount} 项素材，请补齐后导出" }
            val xmlEntryName = "${sanitizePathToken(outputZipFile.nameWithoutExtension, "timeline")}.fcpxml"
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZip), 16_384)).use { zos ->
                val xmlBytes = built.xmlContent.toByteArray(Charsets.UTF_8)
                zos.putNextEntry(ZipEntry(xmlEntryName))
                zos.write(xmlBytes)
                zos.closeEntry()

                val buffer = ByteArray(16_384)
                for ((mediaFileName, sourceFile) in built.packagedMediaEntries) {
                    requireDeliveryMedia("工程包素材", sourceFile)
                    val entryName = "media/$mediaFileName"
                    val entry = ZipEntry(entryName)
                    if (isAlreadyCompressedMedia(sourceFile)) {
                        val crc = computeCrc32(sourceFile)
                        val size = sourceFile.length()
                        entry.method = ZipEntry.STORED
                        entry.size = size
                        entry.compressedSize = size
                        entry.crc = crc
                    }
                    zos.putNextEntry(entry)
                    BufferedInputStream(FileInputStream(sourceFile), 16_384).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zos.write(buffer, 0, read)
                        }
                    }
                    zos.closeEntry()
                }
                zos.flush()
            }

            publishMediaZip(tmpZip, outputZipFile, built.packagedMediaEntries.associate { "media/${it.first}" to it.second }, setOf(xmlEntryName))
            succeeded = true
            return FcpXmlExportResult(
                xmlFile = outputZipFile,
                episodeCount = built.episodeCount,
                shotCount = built.shotCount,
                markerCount = built.markerCount,
                missingMediaCount = built.missingMediaCount
            )
        } finally {
            if (!succeeded && tmpZip.exists()) {
                runCatching { tmpZip.delete() }
            }
            runCatching { stagingMediaDir.deleteRecursively() }
        }
    }

    private fun exportInternal(
        project: DramaProjectEntity,
        episodesWithShots: List<Pair<EpisodeEntity, List<StoryboardShotEntity>>>,
        reviewNotes: List<ShotReviewNote>,
        outputFile: File,
        options: FcpXmlExportOptions,
        isMultiChapter: Boolean,
        bgmFilesByEpisodeId: Map<String, File>,
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry>,
        boundariesByEpisode: Map<String, EpisodeBoundaryClips>
    ): FcpXmlExportResult {
        val companionMediaDir = File(
            outputFile.parentFile ?: File("."),
            "${sanitizePathToken(outputFile.nameWithoutExtension, "fcpxml")}_media"
        )
        val built = buildTimeline(
            project = project,
            episodesWithShots = episodesWithShots,
            reviewNotes = reviewNotes,
            companionMediaDir = companionMediaDir,
            options = options,
            isMultiChapter = isMultiChapter,
            bgmFilesByEpisodeId = bgmFilesByEpisodeId,
            packageRelativeMedia = false,
            shotPlans = shotPlans,
            boundariesByEpisode = boundariesByEpisode
        )
        writeTextAtomically(outputFile, built.xmlContent)
        return FcpXmlExportResult(
            xmlFile = outputFile,
            episodeCount = built.episodeCount,
            shotCount = built.shotCount,
            markerCount = built.markerCount,
            missingMediaCount = built.missingMediaCount
        )
    }

    /**
     * 把一段音频按时间线切分并挂到对应的主线片段上。
     *
     * FCPXML 中子片段的 `offset` 使用父片段的素材时间坐标，因此循环展开后的镜头
     * 必须把音频按各片段覆盖的时间线区间拆分，否则 offset 会落到片段之外。
     */
    private fun attachAudioAcrossShotClips(
        clips: List<SpineClip>,
        assetId: String,
        lane: Int,
        role: String,
        name: String,
        shotTimelineStartFrames: Long,
        audioInPointFrames: Long,
        durationFrames: Long,
        gain: Float = 1f
    ) {
        if (clips.isEmpty() || durationFrames <= 0L) return
        val audioStart = shotTimelineStartFrames
        val audioEnd = audioStart + durationFrames
        for (clip in clips) {
            val clipStart = clip.offsetFrames
            val clipEnd = clip.offsetFrames + clip.durationFrames
            val overlapStart = maxOf(audioStart, clipStart)
            val overlapEnd = minOf(audioEnd, clipEnd)
            if (overlapEnd <= overlapStart) continue
            clip.attachedAudioClips += AttachedAudioClip(
                assetId = assetId,
                lane = lane,
                role = role,
                name = name,
                offsetFramesInParent = clip.startFrames + (overlapStart - clipStart),
                startFrames = audioInPointFrames + (overlapStart - audioStart),
                durationFrames = overlapEnd - overlapStart,
                gain = gain
            )
        }
    }

    private fun buildTimeline(
        project: DramaProjectEntity,
        episodesWithShots: List<Pair<EpisodeEntity, List<StoryboardShotEntity>>>,
        reviewNotes: List<ShotReviewNote>,
        companionMediaDir: File,
        options: FcpXmlExportOptions,
        isMultiChapter: Boolean,
        bgmFilesByEpisodeId: Map<String, File>,
        packageRelativeMedia: Boolean,
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry>,
        boundariesByEpisode: Map<String, EpisodeBoundaryClips>
    ): BuiltTimeline {
        val fps = options.frameRate.coerceIn(1, 240)
        val width = options.width.coerceAtLeast(16)
        val height = options.height.coerceAtLeast(16)
        val formatId = "r1"
        val formatName = buildFormatName(width = width, height = height, frameRate = fps)
        val frameDuration = "1/${fps}s"

        val safeProjectTitle = normalizeLabel(project.title, fallback = "未命名影视项目")

        val assets = mutableListOf<ResourceAsset>()
        val assetByKey = LinkedHashMap<String, ResourceAsset>()
        var nextResourceSeq = 2

        fun registerAsset(
            dedupKey: String,
            name: String,
            srcUri: String,
            durationFrames: Long,
            hasVideo: Boolean,
            hasAudio: Boolean,
            useFormat: Boolean,
            sourceFile: File? = null
        ): ResourceAsset {
            val minAssetFrames = if (hasAudio && !hasVideo) 1L else fps.toLong()
            val normalizedDurationFrames = durationFrames.coerceAtLeast(minAssetFrames)
            val existing = assetByKey[dedupKey]
            if (existing != null) {
                if (normalizedDurationFrames > existing.durationFrames) {
                    existing.durationFrames = normalizedDurationFrames
                }
                return existing
            }
            val created = ResourceAsset(
                id = "r${nextResourceSeq++}",
                name = name,
                srcUri = srcUri,
                durationFrames = normalizedDurationFrames,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                formatId = if (useFormat) formatId else null,
                sourceFile = sourceFile
            )
            assetByKey[dedupKey] = created
            assets += created
            return created
        }

        val notesByShotId: Map<String, List<ShotReviewNote>> = reviewNotes
            .groupBy { it.shotId }
            .mapValues { (_, list) -> list.sortedBy { it.createdAt } }

        val spineClips = mutableListOf<SpineClip>()
        var timelineCursorMs = 0L
        var timelineCursorFrames = 0L
        var totalShotCount = 0
        var totalBgmSegments = 0L
        var totalMarkerCount = 0
        var missingMediaCount = 0

        episodesWithShots.forEachIndexed { chapterIndex, (episode, rawShots) ->
            val orderedShots = rawShots.sortedBy { it.shotIndex }
            val safeEpisodeTitle = normalizeLabel(
                episode.title,
                fallback = if (isMultiChapter) "第${episode.episodeNumber}章" else "第${episode.episodeNumber}集"
            )
            val chapterLabel = "第${episode.episodeNumber}章 $safeEpisodeTitle"
            val chapterStartFrames = timelineCursorFrames
            val chapterStartMs = timelineCursorMs
            val chapterFirstClipIndex = spineClips.size

            if (orderedShots.isEmpty()) {
                if (isMultiChapter) {
                    val gapFrames = msToFrames(1000L, fps)
                    val gapClip = SpineClip(
                        isGap = true,
                        assetId = null,
                        name = chapterLabel,
                        offsetFrames = chapterStartFrames,
                        startFrames = 0L,
                        durationFrames = gapFrames,
                        hasVideo = false
                    )
                    gapClip.chapterMarkers += ChapterMarkerEntry(
                        startFramesInParent = 0L,
                        value = chapterLabel
                    )
                    totalMarkerCount++
                    spineClips += gapClip
                    timelineCursorMs += 1_000L
                    timelineCursorFrames += gapFrames
                }
                return@forEachIndexed
            }

            fun appendBoundary(clip: EpisodeBoundaryClip?): SpineClip? {
                if (clip == null) return null
                timelineCursorMs += clip.durationMs
                val duration = (msToFrames(timelineCursorMs, fps) - timelineCursorFrames).coerceAtLeast(1L)
                val asset = registerAsset(
                    dedupKey = "video:${resolveCanonicalKey(clip.file)}",
                    name = clip.file.name,
                    srcUri = toFileUri(clip.file),
                    durationFrames = maxOf(duration, msToFrames(clip.durationMs, fps)),
                    hasVideo = true,
                    hasAudio = runCatching { videoHasAudioProbe(clip.file) }.getOrDefault(false),
                    useFormat = true,
                    sourceFile = clip.file
                )
                return SpineClip(
                    isGap = false,
                    assetId = asset.id,
                    name = clip.file.name,
                    offsetFrames = timelineCursorFrames,
                    startFrames = 0L,
                    durationFrames = duration,
                    hasVideo = true
                ).also {
                    spineClips += it
                    timelineCursorFrames += duration
                }
            }
            val boundaries = boundariesByEpisode[episode.id]
            val introClip = appendBoundary(boundaries?.intro)
            if (isMultiChapter && introClip != null) {
                introClip.chapterMarkers += ChapterMarkerEntry(0L, chapterLabel)
                totalMarkerCount++
            }

            orderedShots.forEachIndexed { shotIdx, shot ->
                totalShotCount++
                // 成片计划优先：源区间、循环衔接与时长全部来自成片时间线，
                // 避免工程请求超出真实源片段的区间，或与成片时间码不一致。
                val plan = shotPlans[shot.id]
                val rawDurationMs = plan?.sourceDurationMs?.takeIf { it > 0L } ?: maxOf(
                    shot.durationSeconds.coerceAtLeast(1).toLong() * 1000L,
                    shot.audioDurationMs.coerceAtLeast(0L)
                )
                val (trimStartMs, trimEndMs) = if (plan != null) {
                    plan.trimStartMs to plan.trimEndMs
                } else {
                    resolveEffectiveTrimRangeMs(
                        trimStartMs = shot.trimStartMs,
                        trimEndMs = shot.trimEndMs,
                        clipDurationMs = rawDurationMs
                    )
                }
                val clipRanges = plan?.clipRanges?.takeIf { it.isNotEmpty() }
                    ?: listOf(trimStartMs to trimEndMs)
                val effectiveDurationMs = plan?.durationMs
                    ?: (trimEndMs - trimStartMs).coerceAtLeast(MIN_TRIM_DURATION_MS)
                val rawDurationFrames = msToFrames(rawDurationMs, fps)
                val clipOffsetFrames = timelineCursorFrames
                val shotLabel = buildShotClipName(
                    episodeNumber = episode.episodeNumber,
                    shotIndex = shot.shotIndex.takeIf { it > 0 } ?: (shotIdx + 1),
                    visualPrompt = shot.visualPrompt
                )

                val existingVideo = resolveExistingFile(shot.lipSyncedVideoPath, shot.localVideoPath)
                if (packageRelativeMedia) {
                    val label = "第${episode.episodeNumber}章第${shot.shotIndex}镜"
                    require(existingVideo != null) { "${label}视频缺失：${shot.localVideoPath}" }
                }
                val videoAsset = if (existingVideo != null) {
                    val canonicalKey = "video:${resolveCanonicalKey(existingVideo)}"
                    val videoHasAudio = runCatching { videoHasAudioProbe(existingVideo) }.getOrDefault(false)
                    registerAsset(
                        dedupKey = canonicalKey,
                        name = existingVideo.name,
                        srcUri = toFileUri(existingVideo),
                        durationFrames = rawDurationFrames,
                        hasVideo = true,
                        hasAudio = videoHasAudio,
                        useFormat = true,
                        sourceFile = existingVideo
                    )
                } else {
                    missingMediaCount++
                    val rawPath = shot.lipSyncedVideoPath.ifBlank { shot.localVideoPath }.trim()
                    val placeholderFile = if (rawPath.isNotEmpty()) {
                        File(rawPath)
                    } else {
                        File("/missing/${sanitizePathToken(shot.id, "shot_${shotIdx + 1}")}.mp4")
                    }
                    val dedupKey = "missing_video:${placeholderFile.path}"
                    registerAsset(
                        dedupKey = dedupKey,
                        name = placeholderFile.name.ifBlank { "missing_${shot.id}.mp4" },
                        srcUri = toFileUri(placeholderFile),
                        durationFrames = rawDurationFrames,
                        hasVideo = false,
                        hasAudio = false,
                        useFormat = false,
                        sourceFile = null
                    )
                }

                // 对累计时间做帧取整，避免每次循环的舍入误差推迟后续镜头。
                var chunkOffsetFrames = clipOffsetFrames
                val shotClips = clipRanges.map { (rangeStartMs, rangeEndMs) ->
                    timelineCursorMs += rangeEndMs - rangeStartMs
                    val outPointLimit = msToFrames(rangeEndMs, fps).coerceIn(1L, rawDurationFrames)
                    val chunkDurationFrames = (msToFrames(timelineCursorMs, fps) - chunkOffsetFrames)
                        .coerceIn(1L, outPointLimit)
                    val inPointFrames = msToFrames(rangeStartMs, fps).coerceAtMost(outPointLimit - chunkDurationFrames)
                    val chunkClip = SpineClip(
                        isGap = false,
                        assetId = videoAsset.id,
                        name = shotLabel,
                        offsetFrames = chunkOffsetFrames,
                        startFrames = inPointFrames,
                        durationFrames = chunkDurationFrames,
                        hasVideo = videoAsset.hasVideo
                    )
                    chunkOffsetFrames += chunkDurationFrames
                    chunkClip
                }
                val spineClip = shotClips.first()
                val effectiveDurationFrames = chunkOffsetFrames - clipOffsetFrames

                if (isMultiChapter && shotIdx == 0 && introClip == null) {
                    spineClip.chapterMarkers += ChapterMarkerEntry(
                        startFramesInParent = spineClip.startFrames,
                        value = chapterLabel
                    )
                    totalMarkerCount++
                }

                // 审片批注映射：未解决 -> <marker>，已解决 -> <note>
                if (options.includeReviewMarkers) {
                    val shotNotes = notesByShotId[shot.id].orEmpty()
                    for (note in shotNotes) {
                        val cleanComment = note.comment.trim()
                        if (cleanComment.isEmpty()) continue
                        val tagLabel = note.tag.label
                        if (!note.resolved) {
                            val startMs = plan?.startMs ?: (timelineCursorMs - chapterStartMs - effectiveDurationMs)
                            val elapsedMs = (note.timestampMs - startMs).coerceIn(0L, effectiveDurationMs - 1L)
                            val frame = clipOffsetFrames + msToFrames(elapsedMs, fps).coerceAtMost(effectiveDurationFrames - 1L)
                            val parent = shotClips.last { it.offsetFrames <= frame }
                            parent.reviewMarkers += ReviewMarkerEntry(
                                startFramesInParent = parent.startFrames + frame - parent.offsetFrames,
                                value = "[$tagLabel] $cleanComment"
                            )
                            totalMarkerCount++
                        } else {
                            spineClip.resolvedNotes += "[已解决][$tagLabel] $cleanComment"
                        }
                    }
                }

                // 对白音轨 (lane="1", audioRole="dialogue")
                if (shot.localAudioPath.isNotBlank()) {
                    val voiceFile = resolveExistingFile(shot.localAudioPath)
                    if (packageRelativeMedia) require(voiceFile != null) {
                        "第${episode.episodeNumber}章第${shot.shotIndex}镜配音缺失：${shot.localAudioPath}"
                    }
                    if (voiceFile != null) {
                        val voiceDurationMs = if (shot.audioDurationMs > 0L) {
                            shot.audioDurationMs
                        } else {
                            probeAudioDurationMs(voiceFile, effectiveDurationMs)
                        }
                        val voiceDurationFrames = msToFrames(voiceDurationMs, fps).coerceAtLeast(1L)
                        val voiceAsset = registerAsset(
                            dedupKey = "audio:${resolveCanonicalKey(voiceFile)}",
                            name = voiceFile.name,
                            srcUri = toFileUri(voiceFile),
                            durationFrames = voiceDurationFrames,
                            hasVideo = false,
                            hasAudio = true,
                            useFormat = false,
                            sourceFile = voiceFile
                        )
                        val audioStartFrames = msToFrames(-shot.audioOffsetMs.coerceIn(-voiceDurationMs, 0L), fps)
                        val delayFrames = msToFrames(shot.audioOffsetMs, fps)
                        val attachedDurationFrames = minOf(
                            voiceDurationFrames - audioStartFrames,
                            effectiveDurationFrames - delayFrames
                        )
                        if (attachedDurationFrames > 0L) {
                            attachAudioAcrossShotClips(
                                clips = shotClips,
                                assetId = voiceAsset.id,
                                lane = LANE_DIALOGUE,
                                role = ROLE_DIALOGUE,
                                name = voiceFile.name,
                                shotTimelineStartFrames = clipOffsetFrames + delayFrames,
                                audioInPointFrames = audioStartFrames,
                                durationFrames = attachedDurationFrames
                            )
                        }
                    } else {
                        missingMediaCount++
                    }
                }

                // SFX 音效轨 (lane="3", audioRole="effects")
                val mix = options.sfxMixSpecs[shot.id] ?: ShotSfxMixSpec()
                if (options.includeBgmAndSfxTracks && mix.sfxGain > 0f) {
                    if (packageRelativeMedia) requireDeliveryEffects("第${episode.episodeNumber}章第${shot.shotIndex}镜音效", shot.sfxCue)
                    val sfxFileAndLabel = resolveOrSynthesizeSfx(shot, companionMediaDir)
                    if (packageRelativeMedia && soundEffectParts(shot.sfxCue).any { !it.equals("none", true) }) {
                        require(sfxFileAndLabel != null) { "第${episode.episodeNumber}章第${shot.shotIndex}镜音效缺失：${shot.sfxCue}" }
                    }
                    if (sfxFileAndLabel != null) {
                        val (sfxFile, sfxName) = sfxFileAndLabel
                        val sfxDurationMs = probeAudioDurationMs(
                            audioFile = sfxFile,
                            fallbackMs = minOf(effectiveDurationMs, 1000L)
                        )
                        val sfxDurationFrames = msToFrames(sfxDurationMs, fps).coerceAtLeast(1L)
                        val delay = msToFrames(mix.sfxOffsetMs.coerceIn(0L, effectiveDurationMs), fps)
                        val skip = msToFrames(-mix.sfxOffsetMs.coerceIn(-sfxDurationMs, 0L), fps)
                        val sfxAsset = registerAsset(
                            dedupKey = "sfx:${resolveCanonicalKey(sfxFile)}",
                            name = sfxName,
                            srcUri = toFileUri(sfxFile),
                            durationFrames = sfxDurationFrames,
                            hasVideo = false,
                            hasAudio = true,
                            useFormat = false,
                            sourceFile = sfxFile
                        )
                        attachAudioAcrossShotClips(
                            clips = shotClips,
                            assetId = sfxAsset.id,
                            lane = LANE_SFX,
                            role = ROLE_EFFECTS,
                            name = sfxName,
                            shotTimelineStartFrames = clipOffsetFrames + delay,
                            audioInPointFrames = skip,
                            durationFrames = minOf(sfxDurationFrames - skip, effectiveDurationFrames - delay),
                            gain = mix.sfxGain
                        )
                    }
                }

                spineClips += shotClips
                timelineCursorFrames = chunkOffsetFrames
            }
            appendBoundary(boundaries?.outro)

            // 每次循环都挂载到其起点所在的镜头，offset 使用该镜头的素材时间坐标。
            val chapterDurationFrames = (timelineCursorFrames - chapterStartFrames).coerceAtLeast(0L)
            if (options.includeBgmAndSfxTracks && chapterDurationFrames > 0L && chapterFirstClipIndex < spineClips.size) {
                val chapterDurationMs = ((chapterDurationFrames * 1000L) / fps.toLong()).coerceAtLeast(1000L)
                val explicitBgm = bgmFilesByEpisodeId[episode.id]
                if (packageRelativeMedia && explicitBgm != null) requireDeliveryMedia("第${episode.episodeNumber}章配乐", explicitBgm)
                val resolvedBgm = explicitBgm?.takeIf(::isReadableNonEmptyFile)?.let { it to it.name }
                if (resolvedBgm != null) {
                    val (bgmFile, bgmLabel) = resolvedBgm
                    val probedBgmDurationMs = probeAudioDurationMs(bgmFile, chapterDurationMs)
                    val bgmAssetDurationFrames = msToFrames(probedBgmDurationMs, fps).coerceAtLeast(1L)
                    val requiredSegments = (chapterDurationFrames - 1L) / bgmAssetDurationFrames + 1L
                    require(requiredSegments <= MAX_BGM_SEGMENTS - totalBgmSegments) {
                        "配乐过短，循环片段超过 $MAX_BGM_SEGMENTS 个，请使用更长的配乐"
                    }
                    totalBgmSegments += requiredSegments
                    val bgmAsset = registerAsset(
                        dedupKey = "bgm:${resolveCanonicalKey(bgmFile)}",
                        name = bgmLabel,
                        srcUri = toFileUri(bgmFile),
                        durationFrames = bgmAssetDurationFrames,
                        hasVideo = false,
                        hasAudio = true,
                        useFormat = false,
                        sourceFile = bgmFile
                    )
                    var anchorIndex = chapterFirstClipIndex
                    var loopStart = chapterStartFrames
                    while (loopStart < timelineCursorFrames) {
                        while (anchorIndex < spineClips.lastIndex && spineClips[anchorIndex + 1].offsetFrames <= loopStart) {
                            anchorIndex++
                        }
                        val anchorClip = spineClips[anchorIndex]
                        val segmentFrames = minOf(bgmAssetDurationFrames, timelineCursorFrames - loopStart)
                        anchorClip.attachedAudioClips += AttachedAudioClip(
                            assetId = bgmAsset.id,
                            lane = LANE_BGM,
                            role = ROLE_MUSIC,
                            name = bgmLabel,
                            offsetFramesInParent = anchorClip.startFrames + (loopStart - anchorClip.offsetFrames),
                            startFrames = 0L,
                            durationFrames = segmentFrames
                        )
                        loopStart += segmentFrames
                    }
                } else if (explicitBgm != null) {
                    missingMediaCount++
                }
            }
        }

        val packagedMediaEntries = mutableListOf<Pair<String, File>>()
        if (packageRelativeMedia) {
            val usedMediaNames = mutableSetOf<String>()
            for (asset in assets) {
                val srcFile = requireNotNull(asset.sourceFile) { "缺少工程素材：${asset.name}" }
                requireDeliveryMedia("工程素材", srcFile)
                val uniqueName = buildUniqueMediaFilename(
                    rawFileName = srcFile.name,
                    fallbackStem = asset.id,
                    usedNames = usedMediaNames
                )
                asset.srcUri = "file://./media/${encodeUriPathSegment(uniqueName)}"
                packagedMediaEntries += uniqueName to srcFile
            }
        }

        val totalDurationFrames = timelineCursorFrames
        val sequenceName = if (isMultiChapter) {
            "$safeProjectTitle - 多章合集(${episodesWithShots.size}章)"
        } else {
            val ep = episodesWithShots.first().first
            val epTitle = normalizeLabel(ep.title, fallback = "第${ep.episodeNumber}集")
            "$safeProjectTitle - 第${ep.episodeNumber}集 $epTitle"
        }

        val xmlContent = renderFcpXml(
            formatId = formatId,
            formatName = formatName,
            frameDuration = frameDuration,
            width = width,
            height = height,
            fps = fps,
            eventName = safeProjectTitle,
            projectName = sequenceName,
            totalDurationFrames = totalDurationFrames,
            assets = assets,
            spineClips = spineClips
        )

        return BuiltTimeline(
            xmlContent = xmlContent,
            episodeCount = episodesWithShots.size,
            shotCount = totalShotCount,
            markerCount = totalMarkerCount,
            missingMediaCount = missingMediaCount,
            packagedMediaEntries = packagedMediaEntries
        )
    }

    private fun renderFcpXml(
        formatId: String,
        formatName: String,
        frameDuration: String,
        width: Int,
        height: Int,
        fps: Int,
        eventName: String,
        projectName: String,
        totalDurationFrames: Long,
        assets: List<ResourceAsset>,
        spineClips: List<SpineClip>
    ): String {
        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<!DOCTYPE fcpxml>\n")
        sb.append("<fcpxml version=\"1.10\">\n")

        // <resources>
        sb.append("    <resources>\n")
        sb.append("        <format id=\"")
            .append(escapeXml(formatId))
            .append("\" name=\"")
            .append(escapeXml(formatName))
            .append("\" frameDuration=\"")
            .append(escapeXml(frameDuration))
            .append("\" width=\"")
            .append(width)
            .append("\" height=\"")
            .append(height)
            .append("\" colorSpace=\"1-1-1 (Rec. 709)\"/>\n")

        for (asset in assets) {
            sb.append("        <asset id=\"")
                .append(escapeXml(asset.id))
                .append("\" name=\"")
                .append(escapeXml(asset.name))
                .append("\" start=\"0s\" duration=\"")
                .append(formatFrames(asset.durationFrames, fps))
                .append("\" hasVideo=\"")
                .append(if (asset.hasVideo) "1" else "0")
                .append("\" hasAudio=\"")
                .append(if (asset.hasAudio) "1" else "0")
                .append("\"")
            if (asset.formatId != null) {
                sb.append(" format=\"").append(escapeXml(asset.formatId)).append("\"")
            }
            if (asset.hasAudio) {
                asset.sourceFile?.let(::audioProperties)?.let { (rate, channels) ->
                    sb.append(" audioSources=\"1\" audioChannels=\"$channels\" audioRate=\"$rate\"")
                }
            }
            sb.append(">\n")
            sb.append("            <media-rep kind=\"original-media\" src=\"")
                .append(escapeXml(asset.srcUri))
                .append("\"/>\n")
            sb.append("        </asset>\n")
        }
        sb.append("    </resources>\n")

        // <library> -> <event> -> <project> -> <sequence> -> <spine>
        sb.append("    <library>\n")
        sb.append("        <event name=\"").append(escapeXml(eventName)).append("\">\n")
        sb.append("            <project name=\"").append(escapeXml(projectName)).append("\">\n")
        sb.append("                <sequence format=\"")
            .append(escapeXml(formatId))
            .append("\" duration=\"")
            .append(formatFrames(totalDurationFrames, fps))
            .append("\" tcStart=\"0s\" tcFormat=\"NDF\" audioLayout=\"stereo\" audioRate=\"48k\">\n")
        sb.append("                    <spine>\n")

        for (clip in spineClips) {
            val hasChildren = clip.chapterMarkers.isNotEmpty() ||
                clip.reviewMarkers.isNotEmpty() ||
                clip.resolvedNotes.isNotEmpty() ||
                clip.attachedAudioClips.isNotEmpty()

            if (clip.isGap) {
                sb.append("                        <gap name=\"")
                    .append(escapeXml(clip.name))
                    .append("\" offset=\"")
                    .append(formatFrames(clip.offsetFrames, fps))
                    .append("\" start=\"0s\" duration=\"")
                    .append(formatFrames(clip.durationFrames, fps))
                    .append("\"")
                if (!hasChildren) {
                    sb.append("/>\n")
                    continue
                }
                sb.append(">\n")
            } else {
                sb.append("                        <asset-clip ref=\"")
                    .append(escapeXml(clip.assetId.orEmpty()))
                    .append("\" offset=\"")
                    .append(formatFrames(clip.offsetFrames, fps))
                    .append("\" name=\"")
                    .append(escapeXml(clip.name))
                    .append("\" start=\"")
                    .append(formatFrames(clip.startFrames, fps))
                    .append("\" duration=\"")
                    .append(formatFrames(clip.durationFrames, fps))
                    .append("\"")
                if (clip.hasVideo) {
                    sb.append(" format=\"").append(escapeXml(formatId)).append("\"")
                }
                sb.append(" tcFormat=\"NDF\"")
                if (!hasChildren) {
                    sb.append("/>\n")
                    continue
                }
                sb.append(">\n")
            }

            // FCPXML 1.10: note?, anchor_item*, marker_item* for both asset-clip and gap.
            if (clip.resolvedNotes.isNotEmpty()) {
                sb.append("                            <note>")
                    .append(escapeXml(clip.resolvedNotes.joinToString(" | ")))
                    .append("</note>\n")
            }

            for (audioClip in clip.attachedAudioClips.sortedBy { it.lane }) {
                sb.append("                            <asset-clip ref=\"")
                    .append(escapeXml(audioClip.assetId))
                    .append("\" lane=\"")
                    .append(audioClip.lane)
                    .append("\" offset=\"")
                    .append(formatFrames(audioClip.offsetFramesInParent, fps))
                    .append("\" name=\"")
                    .append(escapeXml(audioClip.name))
                    .append("\" start=\"")
                    .append(formatFrames(audioClip.startFrames, fps))
                    .append("\" duration=\"")
                    .append(formatFrames(audioClip.durationFrames, fps))
                    .append("\" audioRole=\"")
                    .append(escapeXml(audioClip.role))
                if (audioClip.gain == 1f) {
                    sb.append("\"/>\n")
                } else {
                    val db = 20.0 * kotlin.math.log10(audioClip.gain.toDouble())
                    sb.append("\"><adjust-volume amount=\"")
                        .append(String.format(java.util.Locale.ROOT, "%.4fdB", db))
                        .append("\"/></asset-clip>\n")
                }
            }

            for (chMarker in clip.chapterMarkers) {
                sb.append("                            <chapter-marker start=\"")
                    .append(formatFrames(chMarker.startFramesInParent, fps))
                    .append("\" duration=\"")
                    .append(escapeXml(frameDuration))
                    .append("\" value=\"")
                    .append(escapeXml(chMarker.value))
                    .append("\" posterOffset=\"0s\"/>\n")
            }

            for (marker in clip.reviewMarkers) {
                sb.append("                            <marker start=\"")
                    .append(formatFrames(marker.startFramesInParent, fps))
                    .append("\" duration=\"1s\" value=\"")
                    .append(escapeXml(marker.value))
                    .append("\"/>\n")
            }

            if (clip.isGap) {
                sb.append("                        </gap>\n")
            } else {
                sb.append("                        </asset-clip>\n")
            }
        }

        sb.append("                    </spine>\n")
        sb.append("                </sequence>\n")
        sb.append("            </project>\n")
        sb.append("        </event>\n")
        sb.append("    </library>\n")
        sb.append("</fcpxml>\n")
        return sb.toString()
    }

    private fun resolveOrSynthesizeSfx(
        shot: StoryboardShotEntity,
        mediaDir: File
    ): Pair<File, String>? {
        val rawCue = shot.sfxCue.trim()
        if (rawCue.equals("none", ignoreCase = true)) return null

        // 若 sfxCue 直接指向本地音频文件，优先使用
        if (rawCue.isNotEmpty()) {
            val directFile = resolveExistingFile(rawCue)
            if (directFile != null) {
                return directFile to directFile.name
            }
        }

        // 合镜的多个音效从同一时刻播放，与成片、剪映复用相同的混音逻辑。
        if (soundEffectParts(rawCue).size > 1) {
            mediaDir.mkdirs()
            val key = UUID.nameUUIDFromBytes(rawCue.toByteArray(Charsets.UTF_8))
            val mixed = renderMergedEffects(rawCue, File(mediaDir, "sfx_mix_$key.wav")) ?: return null
            return mixed to "SFX_复合音效"
        }

        val cue = SfxCueType.fromId(
            rawCue.ifBlank {
                BuiltInSfxSynthesizer.inferSfxCue(shot.visualPrompt, shot.dialogue).id
            }
        )
        if (cue == SfxCueType.NONE) return null

        return runCatching {
            mediaDir.mkdirs()
            val sfxFile = File(mediaDir, "sfx_${cue.id}.wav")
            val readyFile = if (sfxFile.exists() && sfxFile.length() > 0L) {
                sfxFile
            } else {
                BuiltInSfxSynthesizer.generateSfxWav(cue, sfxFile)
            }
            if (readyFile != null && readyFile.exists() && readyFile.length() > 0L) {
                readyFile to "SFX_${cue.label}"
            } else {
                null
            }
        }.getOrNull()
    }

    private fun audioProperties(file: File): Pair<Int, Int>? {
        readPcmWav(file)?.let { return it.sampleRate to it.channels }
        return runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                val track = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                    .first { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                (track.getInteger(MediaFormat.KEY_SAMPLE_RATE) to track.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    .takeIf { it.first > 0 && it.second > 0 }
            } finally {
                extractor.release()
            }
        }.getOrNull()
    }

    private fun buildShotClipName(
        episodeNumber: Int,
        shotIndex: Int,
        visualPrompt: String
    ): String {
        val label = normalizeLabel(visualPrompt, fallback = "")
        val snippet = label.substring(0, label.offsetByCodePoints(0, minOf(24, label.codePointCount(0, label.length))))
        return if (snippet.isNotEmpty()) {
            "E${episodeNumber}_S${shotIndex}_$snippet"
        } else {
            "E${episodeNumber}_S$shotIndex"
        }
    }

    private fun buildFormatName(width: Int, height: Int, frameRate: Int): String = when {
        width == 1920 && height == 1080 -> "FFVideoFormat1080p$frameRate"
        width == 1280 && height == 720 -> "FFVideoFormat720p$frameRate"
        width == 3840 && height == 2160 -> "FFVideoFormat3840x2160p$frameRate"
        else -> "FFVideoFormat${width}x${height}p$frameRate"
    }

    private fun resolveEffectiveTrimRangeMs(
        trimStartMs: Long,
        trimEndMs: Long,
        clipDurationMs: Long
    ): Pair<Long, Long> {
        if (clipDurationMs <= 0L) return 0L to 0L
        if (clipDurationMs <= MIN_TRIM_DURATION_MS) return 0L to clipDurationMs

        val safeStart = trimStartMs.coerceIn(0L, clipDurationMs)
        val rawEnd = if (trimEndMs <= 0L) {
            clipDurationMs
        } else {
            trimEndMs.coerceAtMost(clipDurationMs)
        }

        if (rawEnd - safeStart >= MIN_TRIM_DURATION_MS) {
            return safeStart to rawEnd
        }

        return if (safeStart + MIN_TRIM_DURATION_MS <= clipDurationMs) {
            safeStart to (safeStart + MIN_TRIM_DURATION_MS)
        } else {
            (clipDurationMs - MIN_TRIM_DURATION_MS) to clipDurationMs
        }
    }

    private fun probeAudioDurationMs(audioFile: File, fallbackMs: Long): Long =
        probeTimelineAudioDurationUs(audioFile)?.let { (it / 1000L).coerceAtLeast(1L) } ?: fallbackMs

    private fun resolveExistingFile(vararg paths: String): File? {
        for (path in paths) {
            if (path.isBlank()) continue
            val candidate = File(path.trim())
            if (isReadableNonEmptyFile(candidate)) {
                return candidate
            }
        }
        return null
    }

    private fun isReadableNonEmptyFile(file: File): Boolean =
        file.exists() && file.isFile && file.canRead() && file.length() > 0L

    private fun resolveCanonicalKey(file: File): String =
        runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

    private fun normalizeLabel(raw: String, fallback: String): String {
        val cleaned = raw.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        return cleaned.ifBlank { fallback }
    }

    private fun sanitizePathToken(raw: String, fallback: String): String {
        val cleaned = raw.trim()
            .replace("..", "_")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('.', '_')
            .take(48)
            .trim('.', '_')
        return cleaned.ifBlank { fallback }
    }

    private fun writeTextAtomically(target: File, content: String) {
        val parent = target.parentFile ?: File(".")
        parent.mkdirs()
        val tempFile = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            tempFile.writeText(content, Charsets.UTF_8)
            if (target.exists()) {
                target.delete()
            }
            if (!tempFile.renameTo(target)) {
                tempFile.copyTo(target, overwrite = true)
                runCatching { tempFile.delete() }
            }
        } catch (t: Throwable) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            throw t
        }
    }

    private fun buildUniqueMediaFilename(
        rawFileName: String,
        fallbackStem: String,
        usedNames: MutableSet<String>
    ): String {
        val dotIdx = rawFileName.lastIndexOf('.')
        val rawStem = if (dotIdx > 0) rawFileName.substring(0, dotIdx) else rawFileName
        val rawExt = if (dotIdx > 0 && dotIdx < rawFileName.length - 1) {
            rawFileName.substring(dotIdx + 1).lowercase().replace(Regex("[^a-z0-9]"), "")
        } else {
            ""
        }
        val stem = sanitizePathToken(rawStem, fallbackStem)
        val extSuffix = if (rawExt.isNotEmpty()) ".$rawExt" else ""
        var candidate = "$stem$extSuffix"
        var counter = 1
        while (!usedNames.add(candidate.lowercase())) {
            candidate = "${stem}_$counter$extSuffix"
            counter++
        }
        return candidate
    }

    private fun encodeUriPathSegment(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    private fun isAlreadyCompressedMedia(file: File): Boolean {
        val ext = file.extension.lowercase()
        return ext in COMPRESSED_MEDIA_EXTENSIONS
    }

    private fun computeCrc32(file: File): Long {
        val crc = CRC32()
        val buffer = ByteArray(16_384)
        BufferedInputStream(FileInputStream(file), 16_384).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                crc.update(buffer, 0, read)
            }
        }
        return crc.value
    }

    companion object {
        private const val MAX_BGM_SEGMENTS = 10_000L
        private const val MIN_TRIM_DURATION_MS = 200L
        private const val LANE_DIALOGUE = 1
        private const val LANE_BGM = 2
        private const val LANE_SFX = 3
        private const val ROLE_DIALOGUE = "dialogue"
        private const val ROLE_MUSIC = "music"
        private const val ROLE_EFFECTS = "effects"
        private val COMPRESSED_MEDIA_EXTENSIONS = setOf(
            "mp4", "mov", "m4v", "mkv", "webm",
            "mp3", "aac", "m4a", "ogg", "opus",
            "jpg", "jpeg", "png", "webp"
        )

        /**
         * 将毫秒时长按帧率量化为整数帧数（用于帧累加器消除多镜头舍入漂移）。
         */
        internal fun defaultProbeVideoHasAudio(file: File): Boolean {
            val extractor = MediaExtractor()
            return try {
                extractor.setDataSource(file.absolutePath)
                val trackCount = extractor.trackCount
                if (trackCount <= 0) {
                    Build.FINGERPRINT == null
                } else {
                    var foundAudio = false
                    for (i in 0 until trackCount) {
                        val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/", ignoreCase = true)) {
                            foundAudio = true
                            break
                        }
                    }
                    foundAudio
                }
            } catch (_: Throwable) {
                false
            } finally {
                runCatching { extractor.release() }
            }
        }

        internal fun msToFrames(ms: Long, fps: Int): Long {
            if (ms <= 0L) return 0L
            val safeFps = fps.coerceAtLeast(1).toLong()
            if (ms % 1000L == 0L) {
                return (ms / 1000L) * safeFps
            }
            return ((ms.toDouble() * safeFps.toDouble()) / 1000.0).roundToLong().coerceAtLeast(1L)
        }

        /**
         * 将整数帧数转换为 FCPXML 1.10 标准有理数时间字符串（自动约分）。
         */
        internal fun formatFrames(frames: Long, fps: Int): String {
            if (frames <= 0L) return "0s"
            val safeFps = fps.coerceAtLeast(1).toLong()
            val divisor = gcd(frames, safeFps)
            val num = frames / divisor
            val den = safeFps / divisor
            return if (den == 1L) "${num}s" else "$num/${den}s"
        }

        /**
         * 将毫秒时长转换为 FCPXML 1.10 标准有理数时间字符串（帧对齐并约分）。
         */
        internal fun formatTimeMs(ms: Long, fps: Int): String {
            if (ms <= 0L) return "0s"
            return formatFrames(msToFrames(ms, fps), fps)
        }

        private fun gcd(a: Long, b: Long): Long {
            var x = if (a < 0L) -a else a
            var y = if (b < 0L) -b else b
            while (y != 0L) {
                val r = x % y
                x = y
                y = r
            }
            return if (x == 0L) 1L else x
        }

        /**
         * 将本地文件转换为 RFC 3986 合规的 `file:///` URI。
         */
        internal fun toFileUri(file: File): String {
            val raw = file.absoluteFile.toURI().toASCIIString()
            return when {
                raw.startsWith("file:///") -> raw
                raw.startsWith("file:/") -> "file:///" + raw.removePrefix("file:/")
                else -> raw
            }
        }

        /**
         * 完整 XML 1.0 特殊字符转义（`& < > " '`）并过滤非法控制字符。
         */
        internal fun escapeXml(raw: String): String {
            if (raw.isEmpty()) return ""
            val sb = StringBuilder(raw.length + 16)
            var index = 0
            while (index < raw.length) {
                val code = raw.codePointAt(index)
                index += Character.charCount(code)
                when (code) {
                    '&'.code -> sb.append("&amp;")
                    '<'.code -> sb.append("&lt;")
                    '>'.code -> sb.append("&gt;")
                    '"'.code -> sb.append("&quot;")
                    '\''.code -> sb.append("&apos;")
                    0x9, 0xA, 0xD, in 0x20..0xD7FF, in 0xE000..0xFFFD, in 0x10000..0x10FFFF ->
                        sb.appendCodePoint(code)
                }
            }
            return sb.toString()
        }
    }
}
