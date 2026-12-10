package com.huangguo.drama.media

import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.DramaProjectEntity
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/**
 * FCPXML 1.10 专业剪辑软件（Final Cut Pro / DaVinci Resolve / Premiere Pro）工程导出配置。
 */
data class FcpXmlExportOptions(
    val frameRate: Int = 24,
    val width: Int = 1920,
    val height: Int = 1080,
    val includeReviewMarkers: Boolean = true,
    val includeBgmAndSfxTracks: Boolean = true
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
 * - 多音轨挂载：对白（`lane="1" role="dialogue"`）、BGM（`lane="2" role="music"`）、SFX（`lane="3" role="effects"`）
 */
class FcpXmlTimelineExporter {

    private data class ResourceAsset(
        val id: String,
        val name: String,
        val srcUri: String,
        var durationMs: Long,
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val formatId: String? = null
    )

    private data class AttachedAudioClip(
        val assetId: String,
        val lane: Int,
        val role: String,
        val name: String,
        val offsetMsInParent: Long,
        val durationMs: Long
    )

    private data class ChapterMarkerEntry(
        val startMsInParent: Long,
        val value: String
    )

    private data class ReviewMarkerEntry(
        val startMsInParent: Long,
        val value: String
    )

    private data class SpineClip(
        val isGap: Boolean,
        val assetId: String?,
        val name: String,
        val offsetMs: Long,
        val startMs: Long,
        val durationMs: Long,
        val hasVideo: Boolean,
        val chapterMarkers: MutableList<ChapterMarkerEntry> = mutableListOf(),
        val reviewMarkers: MutableList<ReviewMarkerEntry> = mutableListOf(),
        val resolvedNotes: MutableList<String> = mutableListOf(),
        val attachedAudioClips: MutableList<AttachedAudioClip> = mutableListOf()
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
        bgmFile: File? = null
    ): FcpXmlExportResult {
        val bgmMap = if (bgmFile != null) mapOf(episode.id to bgmFile) else emptyMap()
        return exportInternal(
            project = project,
            episodesWithShots = listOf(episode to shots),
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = options,
            isMultiChapter = false,
            bgmFilesByEpisodeId = bgmMap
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
        bgmFilesByEpisodeId: Map<String, File> = emptyMap()
    ): FcpXmlExportResult {
        require(episodesWithShots.isNotEmpty()) { "至少需要选择一个章节才能导出多章 FCPXML 工程" }
        return exportInternal(
            project = project,
            episodesWithShots = episodesWithShots,
            reviewNotes = reviewNotes,
            outputFile = outputFile,
            options = options,
            isMultiChapter = true,
            bgmFilesByEpisodeId = bgmFilesByEpisodeId
        )
    }

    private fun exportInternal(
        project: DramaProjectEntity,
        episodesWithShots: List<Pair<EpisodeEntity, List<StoryboardShotEntity>>>,
        reviewNotes: List<ShotReviewNote>,
        outputFile: File,
        options: FcpXmlExportOptions,
        isMultiChapter: Boolean,
        bgmFilesByEpisodeId: Map<String, File>
    ): FcpXmlExportResult {
        val fps = options.frameRate.coerceIn(1, 240)
        val width = options.width.coerceAtLeast(16)
        val height = options.height.coerceAtLeast(16)
        val formatId = "r1"
        val formatName = buildFormatName(width = width, height = height, frameRate = fps)
        val frameDuration = "1/${fps}s"

        val safeProjectTitle = normalizeLabel(project.title, fallback = "未命名影视项目")
        val companionMediaDir = File(
            outputFile.parentFile ?: File("."),
            "${sanitizePathToken(outputFile.nameWithoutExtension, "fcpxml")}_media"
        )

        val assets = mutableListOf<ResourceAsset>()
        val assetByKey = LinkedHashMap<String, ResourceAsset>()
        var nextResourceSeq = 2

        fun registerAsset(
            dedupKey: String,
            name: String,
            srcUri: String,
            durationMs: Long,
            hasVideo: Boolean,
            hasAudio: Boolean,
            useFormat: Boolean
        ): ResourceAsset {
            val existing = assetByKey[dedupKey]
            if (existing != null) {
                if (durationMs > existing.durationMs) {
                    existing.durationMs = durationMs
                }
                return existing
            }
            val created = ResourceAsset(
                id = "r${nextResourceSeq++}",
                name = name,
                srcUri = srcUri,
                durationMs = durationMs.coerceAtLeast(1000L),
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                formatId = if (useFormat) formatId else null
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
        var totalShotCount = 0
        var totalMarkerCount = 0
        var missingMediaCount = 0

        episodesWithShots.forEachIndexed { chapterIndex, (episode, rawShots) ->
            val orderedShots = rawShots.sortedBy { it.shotIndex }
            val safeEpisodeTitle = normalizeLabel(
                episode.title,
                fallback = if (isMultiChapter) "第${episode.episodeNumber}章" else "第${episode.episodeNumber}集"
            )
            val chapterLabel = "第${episode.episodeNumber}章 $safeEpisodeTitle"
            val chapterStartMs = timelineCursorMs
            val chapterFirstClipIndex = spineClips.size

            if (orderedShots.isEmpty()) {
                if (isMultiChapter) {
                    val gapClip = SpineClip(
                        isGap = true,
                        assetId = null,
                        name = chapterLabel,
                        offsetMs = chapterStartMs,
                        startMs = 0L,
                        durationMs = 1000L,
                        hasVideo = false
                    )
                    gapClip.chapterMarkers += ChapterMarkerEntry(
                        startMsInParent = 0L,
                        value = chapterLabel
                    )
                    totalMarkerCount++
                    spineClips += gapClip
                    timelineCursorMs += 1000L
                }
                return@forEachIndexed
            }

            orderedShots.forEachIndexed { shotIdx, shot ->
                totalShotCount++
                val rawDurationMs = maxOf(
                    shot.durationSeconds.coerceAtLeast(1).toLong() * 1000L,
                    shot.audioDurationMs.coerceAtLeast(0L)
                )
                val (trimStartMs, trimEndMs) = resolveEffectiveTrimRangeMs(
                    trimStartMs = shot.trimStartMs,
                    trimEndMs = shot.trimEndMs,
                    clipDurationMs = rawDurationMs
                )
                val effectiveDurationMs = (trimEndMs - trimStartMs).coerceAtLeast(MIN_TRIM_DURATION_MS)
                val clipOffsetMs = timelineCursorMs
                val shotLabel = buildShotClipName(
                    episodeNumber = episode.episodeNumber,
                    shotIndex = shot.shotIndex.takeIf { it > 0 } ?: (shotIdx + 1),
                    visualPrompt = shot.visualPrompt
                )

                val existingVideo = resolveExistingFile(shot.lipSyncedVideoPath, shot.localVideoPath)
                val videoAsset = if (existingVideo != null) {
                    val canonicalKey = "video:${resolveCanonicalKey(existingVideo)}"
                    registerAsset(
                        dedupKey = canonicalKey,
                        name = existingVideo.name,
                        srcUri = toFileUri(existingVideo),
                        durationMs = rawDurationMs,
                        hasVideo = true,
                        hasAudio = true,
                        useFormat = true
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
                        durationMs = rawDurationMs,
                        hasVideo = false,
                        hasAudio = false,
                        useFormat = false
                    )
                }

                val spineClip = SpineClip(
                    isGap = false,
                    assetId = videoAsset.id,
                    name = shotLabel,
                    offsetMs = clipOffsetMs,
                    startMs = trimStartMs,
                    durationMs = effectiveDurationMs,
                    hasVideo = videoAsset.hasVideo
                )

                if (isMultiChapter && shotIdx == 0) {
                    spineClip.chapterMarkers += ChapterMarkerEntry(
                        startMsInParent = trimStartMs,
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
                            spineClip.reviewMarkers += ReviewMarkerEntry(
                                startMsInParent = trimStartMs,
                                value = "[$tagLabel] $cleanComment"
                            )
                            totalMarkerCount++
                        } else {
                            spineClip.resolvedNotes += "[已解决][$tagLabel] $cleanComment"
                        }
                    }
                }

                // 对白音轨 (lane="1", role="dialogue")
                if (shot.localAudioPath.isNotBlank()) {
                    val voiceFile = resolveExistingFile(shot.localAudioPath)
                    if (voiceFile != null) {
                        val voiceDurationMs = if (shot.audioDurationMs > 0L) {
                            shot.audioDurationMs
                        } else {
                            effectiveDurationMs
                        }
                        val voiceAsset = registerAsset(
                            dedupKey = "audio:${resolveCanonicalKey(voiceFile)}",
                            name = voiceFile.name,
                            srcUri = toFileUri(voiceFile),
                            durationMs = voiceDurationMs,
                            hasVideo = false,
                            hasAudio = true,
                            useFormat = false
                        )
                        val audioRelativeOffsetMs = (trimStartMs + shot.audioOffsetMs).coerceAtLeast(0L)
                        spineClip.attachedAudioClips += AttachedAudioClip(
                            assetId = voiceAsset.id,
                            lane = LANE_DIALOGUE,
                            role = ROLE_DIALOGUE,
                            name = voiceFile.name,
                            offsetMsInParent = audioRelativeOffsetMs,
                            durationMs = voiceDurationMs.coerceAtMost(effectiveDurationMs)
                        )
                    } else {
                        missingMediaCount++
                    }
                }

                // SFX 音效轨 (lane="3", role="effects")
                if (options.includeBgmAndSfxTracks) {
                    val sfxFileAndLabel = resolveOrSynthesizeSfx(
                        shot = shot,
                        mediaDir = companionMediaDir
                    )
                    if (sfxFileAndLabel != null) {
                        val (sfxFile, sfxName) = sfxFileAndLabel
                        val sfxDurationMs = resolveWavDurationMs(
                            wavFile = sfxFile,
                            fallbackMs = minOf(effectiveDurationMs, 1000L)
                        ).coerceAtLeast(MIN_TRIM_DURATION_MS)
                        val sfxAsset = registerAsset(
                            dedupKey = "sfx:${resolveCanonicalKey(sfxFile)}",
                            name = sfxName,
                            srcUri = toFileUri(sfxFile),
                            durationMs = sfxDurationMs,
                            hasVideo = false,
                            hasAudio = true,
                            useFormat = false
                        )
                        spineClip.attachedAudioClips += AttachedAudioClip(
                            assetId = sfxAsset.id,
                            lane = LANE_SFX,
                            role = ROLE_EFFECTS,
                            name = sfxName,
                            offsetMsInParent = trimStartMs,
                            durationMs = sfxDurationMs.coerceAtMost(effectiveDurationMs)
                        )
                    }
                }

                spineClips += spineClip
                timelineCursorMs += effectiveDurationMs
            }

            // BGM 配乐轨 (lane="2", role="music")，挂载于本章首个镜头并覆盖整章时长
            val chapterDurationMs = (timelineCursorMs - chapterStartMs).coerceAtLeast(0L)
            if (options.includeBgmAndSfxTracks && chapterDurationMs > 0L && chapterFirstClipIndex < spineClips.size) {
                val explicitBgm = bgmFilesByEpisodeId[episode.id]
                val resolvedBgm = resolveOrSynthesizeBgm(
                    episode = episode,
                    explicitBgmFile = explicitBgm,
                    durationMs = chapterDurationMs,
                    mediaDir = companionMediaDir,
                    chapterIndex = chapterIndex
                )
                if (resolvedBgm != null) {
                    val (bgmFile, bgmLabel) = resolvedBgm
                    val bgmAsset = registerAsset(
                        dedupKey = "bgm:${resolveCanonicalKey(bgmFile)}",
                        name = bgmLabel,
                        srcUri = toFileUri(bgmFile),
                        durationMs = chapterDurationMs,
                        hasVideo = false,
                        hasAudio = true,
                        useFormat = false
                    )
                    val anchorClip = spineClips[chapterFirstClipIndex]
                    anchorClip.attachedAudioClips += AttachedAudioClip(
                        assetId = bgmAsset.id,
                        lane = LANE_BGM,
                        role = ROLE_MUSIC,
                        name = bgmLabel,
                        offsetMsInParent = anchorClip.startMs,
                        durationMs = chapterDurationMs
                    )
                } else if (explicitBgm != null) {
                    missingMediaCount++
                }
            }
        }

        val totalDurationMs = timelineCursorMs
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
            totalDurationMs = totalDurationMs,
            assets = assets,
            spineClips = spineClips
        )

        writeTextAtomically(outputFile, xmlContent)

        return FcpXmlExportResult(
            xmlFile = outputFile,
            episodeCount = episodesWithShots.size,
            shotCount = totalShotCount,
            markerCount = totalMarkerCount,
            missingMediaCount = missingMediaCount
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
        totalDurationMs: Long,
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
                .append("\" src=\"")
                .append(escapeXml(asset.srcUri))
                .append("\" start=\"0s\" duration=\"")
                .append(formatTimeMs(asset.durationMs, fps))
                .append("\" hasVideo=\"")
                .append(if (asset.hasVideo) "1" else "0")
                .append("\" hasAudio=\"")
                .append(if (asset.hasAudio) "1" else "0")
                .append("\"")
            if (asset.formatId != null) {
                sb.append(" format=\"").append(escapeXml(asset.formatId)).append("\"")
            }
            if (asset.hasAudio) {
                sb.append(" audioSources=\"1\" audioChannels=\"2\" audioRate=\"48000\"")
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
            .append(formatTimeMs(totalDurationMs, fps))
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
                    .append(formatTimeMs(clip.offsetMs, fps))
                    .append("\" start=\"0s\" duration=\"")
                    .append(formatTimeMs(clip.durationMs, fps))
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
                    .append(formatTimeMs(clip.offsetMs, fps))
                    .append("\" name=\"")
                    .append(escapeXml(clip.name))
                    .append("\" start=\"")
                    .append(formatTimeMs(clip.startMs, fps))
                    .append("\" duration=\"")
                    .append(formatTimeMs(clip.durationMs, fps))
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

            for (chMarker in clip.chapterMarkers) {
                sb.append("                            <chapter-marker start=\"")
                    .append(formatTimeMs(chMarker.startMsInParent, fps))
                    .append("\" duration=\"")
                    .append(escapeXml(frameDuration))
                    .append("\" value=\"")
                    .append(escapeXml(chMarker.value))
                    .append("\" posterOffset=\"0s\"/>\n")
            }

            for (marker in clip.reviewMarkers) {
                sb.append("                            <marker start=\"")
                    .append(formatTimeMs(marker.startMsInParent, fps))
                    .append("\" duration=\"1s\" value=\"")
                    .append(escapeXml(marker.value))
                    .append("\"/>\n")
            }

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
                    .append(formatTimeMs(audioClip.offsetMsInParent, fps))
                    .append("\" name=\"")
                    .append(escapeXml(audioClip.name))
                    .append("\" start=\"0s\" duration=\"")
                    .append(formatTimeMs(audioClip.durationMs, fps))
                    .append("\" role=\"")
                    .append(escapeXml(audioClip.role))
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

    private fun resolveOrSynthesizeBgm(
        episode: EpisodeEntity,
        explicitBgmFile: File?,
        durationMs: Long,
        mediaDir: File,
        chapterIndex: Int
    ): Pair<File, String>? {
        if (explicitBgmFile != null) {
            return if (isReadableNonEmptyFile(explicitBgmFile)) {
                explicitBgmFile to explicitBgmFile.name
            } else {
                null
            }
        }

        val style = episode.bgmStyle.trim()
        if (style.isEmpty() || style.equals("none", ignoreCase = true) || style == "无") {
            return null
        }

        // 若 bgmStyle 直接是本地文件路径
        val directBgm = resolveExistingFile(style)
        if (directBgm != null) {
            return directBgm to directBgm.name
        }

        val preset = resolveBgmPreset(style)
        return runCatching {
            mediaDir.mkdirs()
            val safeEpToken = sanitizePathToken(episode.id, "ep_${chapterIndex + 1}")
            val bgmFile = File(mediaDir, "bgm_${safeEpToken}_${preset.id}.wav")
            val generated = BuiltInBgmSynthesizer.generatePresetWav(
                preset = preset,
                durationMs = durationMs,
                outputFile = bgmFile
            )
            if (isReadableNonEmptyFile(generated)) {
                generated to "BGM_${preset.label}"
            } else {
                null
            }
        }.getOrNull()
    }

    private fun resolveBgmPreset(style: String): BgmMoodPreset {
        val lower = style.lowercase()
        return when {
            lower.contains("甜") || lower.contains("恋") || lower.contains("romance") || lower.contains("钢琴") ->
                BgmMoodPreset.SWEET_ROMANCE
            lower.contains("赛博") || lower.contains("cyber") || lower.contains("科幻") || lower.contains("电子") ->
                BgmMoodPreset.CYBER_PULSE
            lower.contains("燃") || lower.contains("战神") || lower.contains("逆袭") || lower.contains("epic") ->
                BgmMoodPreset.EPIC_REVENGE
            else -> BgmMoodPreset.TENSE_SUSPENSE
        }
    }

    private fun buildShotClipName(
        episodeNumber: Int,
        shotIndex: Int,
        visualPrompt: String
    ): String {
        val snippet = normalizeLabel(visualPrompt, fallback = "").take(24)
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

    private fun resolveWavDurationMs(wavFile: File, fallbackMs: Long): Long {
        return runCatching {
            if (wavFile.length() < 44L) return@runCatching fallbackMs
            val header = ByteArray(44)
            FileInputStream(wavFile).use { input ->
                if (input.read(header) < 44) return@runCatching fallbackMs
            }
            if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(header, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) {
                return@runCatching fallbackMs
            }
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val byteRate = buf.getInt(28).toLong()
            val dataSize = buf.getInt(40).toLong()
            if (byteRate <= 0L || dataSize <= 0L) {
                fallbackMs
            } else {
                (dataSize * 1000L) / byteRate
            }
        }.getOrDefault(fallbackMs)
    }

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

    companion object {
        private const val MIN_TRIM_DURATION_MS = 200L
        private const val LANE_DIALOGUE = 1
        private const val LANE_BGM = 2
        private const val LANE_SFX = 3
        private const val ROLE_DIALOGUE = "dialogue"
        private const val ROLE_MUSIC = "music"
        private const val ROLE_EFFECTS = "effects"

        /**
         * 将毫秒时长转换为 FCPXML 1.10 标准有理数时间字符串（帧对齐并约分）。
         */
        internal fun formatTimeMs(ms: Long, fps: Int): String {
            if (ms <= 0L) return "0s"
            val safeFps = fps.coerceAtLeast(1).toLong()
            if (ms % 1000L == 0L) {
                return "${ms / 1000L}s"
            }
            val frames = ((ms.toDouble() * safeFps.toDouble()) / 1000.0).roundToLong().coerceAtLeast(1L)
            val divisor = gcd(frames, safeFps)
            val num = frames / divisor
            val den = safeFps / divisor
            return if (den == 1L) "${num}s" else "$num/${den}s"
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
            for (ch in raw) {
                when (ch) {
                    '&' -> sb.append("&amp;")
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '"' -> sb.append("&quot;")
                    '\'' -> sb.append("&apos;")
                    else -> {
                        val code = ch.code
                        val valid = code == 0x9 || code == 0xA || code == 0xD ||
                            (code in 0x20..0xD7FF) || (code in 0xE000..0xFFFD)
                        if (valid) {
                            sb.append(ch)
                        }
                    }
                }
            }
            return sb.toString()
        }
    }
}
