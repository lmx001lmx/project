package com.huangguo.drama.media

import com.huangguo.drama.data.local.ShotSfxMixSpec
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.round

class JianyingDraftExporter {

    private val prettyJson = Json { prettyPrint = true }
    private val compactJson = Json { prettyPrint = false }

    private fun publishDraft(staged: File, target: File, dir: File) {
        val materials = prettyJson.parseToJsonElement(File(dir, "draft_content.json").readText())
            .jsonObject.getValue("materials").jsonObject
        val paths = listOf("videos", "audios").flatMap { materials.getValue(it).jsonArray }
            .map { it.jsonObject.getValue("path").jsonPrimitive.content }
        publishMediaZip(staged, target, paths.associateWith { File(dir, it) }, setOf("draft_content.json", "draft_meta_info.json"))
    }

    private fun verifyChapter(episode: Episode, shots: List<StoryboardShot>, bgm: File?) {
        bgm?.let { requireDeliveryMedia("第${episode.episodeNumber}章配乐", it) }
        if (episode.exportedVideoPath.isBlank()) return // 未成片草稿允许占位
        shots.forEach { shot ->
            val label = "第${episode.episodeNumber}章第${shot.shotIndex}镜"
            require(resolveExistingFile(shot.lipSyncedVideoPath, shot.localVideoPath) != null) { "${label}视频缺失" }
            if (shot.localAudioPath.isNotBlank()) requireDeliveryMedia("${label}配音", File(shot.localAudioPath))
            requireDeliveryEffects("${label}音效", shot.sfxCue)
        }
    }

    fun exportDraftBundle(
        project: DramaProject,
        episode: Episode,
        shots: List<StoryboardShot>,
        outputDir: File,
        bgmFile: File? = null,
        aspectRatio: String = project.aspectRatio.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio },
        sfxMixSpecs: Map<String, ShotSfxMixSpec> = emptyMap(),
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry> = emptyMap(),
        boundaries: EpisodeBoundaryClips = EpisodeBoundaryClips()
    ): File {
        verifyChapter(episode, shots, bgmFile)
        val safeEpisodeId = sanitizePathToken(episode.id, fallback = "episode")
        val draftDir = File(outputDir, "jianying_$safeEpisodeId").apply { mkdirs() }
        val mediaDir = File(draftDir, "media").apply { mkdirs() }

        val orderedShots = shots.sortedBy { it.shotIndex }
        val draftId = UUID.randomUUID().toString().uppercase()
        val safeProjectTitle = project.title.replace(Regex("[\\r\\n\\t]+"), " ").trim().ifBlank { "未命名短剧" }
        val safeEpisodeTitle = episode.title.replace(Regex("[\\r\\n\\t]+"), " ").trim().ifBlank { "第${episode.episodeNumber}集" }
        val draftName = "${safeProjectTitle}_第${episode.episodeNumber}集_${safeEpisodeTitle}"
        val nowUs = System.currentTimeMillis() * 1000L
        val effectiveAspectRatio = aspectRatio.ifBlank {
            project.aspectRatio.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio }
        }
        val (canvasWidth, canvasHeight) = resolveCanvasSize(effectiveAspectRatio)
        val canvasRatioLabel = resolveCanvasRatioLabel(effectiveAspectRatio)
        val subtitlePreset = SubtitleStylePreset.fromId(episode.subtitleStyleId)
        val subtitleFillColorHex = formatRgbHex(subtitlePreset.fillColorHex)
        val subtitleBgColorHex = formatRgbHex(subtitlePreset.bgColorHex)
        val subtitleBgAlpha = ((subtitlePreset.bgColorHex ushr 24) and 0xFFL).toDouble() / 255.0

        val videoMaterials = mutableListOf<JsonObject>()
        val audioMaterials = mutableListOf<JsonObject>()
        val textMaterials = mutableListOf<JsonObject>()
        val transitionMaterials = mutableListOf<JsonObject>()

        val videoSegments = mutableListOf<JsonObject>()
        val audioSegments = mutableListOf<JsonObject>()
        val textSegments = mutableListOf<JsonObject>()
        val bgmSegments = mutableListOf<JsonObject>()
        val sfxSegments = mutableListOf<JsonObject>()

        val exportedMediaNames = mutableSetOf<String>()
        val usedShotKeys = mutableSetOf<String>()
        var timelineCursorUs = 0L

        fun appendBoundary(clip: EpisodeBoundaryClip?, key: String) {
            timelineCursorUs += appendBoundaryClip(
                clip, key, timelineCursorUs, mediaDir, canvasWidth, canvasHeight,
                videoMaterials, videoSegments, exportedMediaNames
            )
        }
        appendBoundary(boundaries.intro, "intro")
        orderedShots.forEachIndexed { index, shot ->
            val baseShotKey = sanitizePathToken(shot.id, fallback = "shot_${index + 1}")
            var candidateKey = baseShotKey
            var suffix = index + 1
            while (!usedShotKeys.add(candidateKey)) {
                candidateKey = "${baseShotKey}_$suffix"
                suffix++
            }
            val uniqueShotKey = candidateKey

            val rawShotDurationMs = maxOf(
                shot.durationSeconds.coerceAtLeast(1).toLong() * 1000L,
                shot.audioDurationMs.coerceAtLeast(0L)
            )
            // 成片计划优先：源区间、循环衔接与镜头时长全部来自成片时间线，
            // 避免工程请求超出真实源片段的区间，或与成片时间码不一致。
            val plan = shotPlans[shot.id]
            val (trimStartMs, trimEndMs) = if (plan != null) {
                plan.trimStartMs to plan.trimEndMs
            } else {
                resolveEffectiveTrimRangeMs(
                    trimStartMs = shot.trimStartMs,
                    trimEndMs = shot.trimEndMs,
                    clipDurationMs = rawShotDurationMs
                )
            }
            // 素材时长：有成片计划时以探测到的真实源视频时长为准。
            val materialDurationMs = plan?.sourceDurationMs?.takeIf { it > 0L } ?: rawShotDurationMs
            val rawShotDurationUs = materialDurationMs * 1000L
            val effectiveShotDurationUs = if (plan != null) {
                plan.durationMs * 1000L
            } else {
                (trimEndMs - trimStartMs) * 1000L
            }
            // 循环衔接的镜头在工程里展开为多个片段；无计划时保持单段，行为与旧版完全一致。
            val videoClipRanges = plan?.clipRanges?.takeIf { it.isNotEmpty() }
                ?: listOf(trimStartMs to trimEndMs)
            val videoChunkDurationUsList = videoClipRanges.map { (rangeStartMs, rangeEndMs) ->
                (rangeEndMs - rangeStartMs).coerceAtLeast(1L) * 1000L
            }
            val segmentStartUs = timelineCursorUs

            val sourceVideo = resolveExistingFile(shot.lipSyncedVideoPath, shot.localVideoPath)
            require(sourceVideo != null || episode.exportedVideoPath.isBlank()) { "第${shot.shotIndex}镜视频缺失" }
            if (sourceVideo != null) {
                val videoExt = sanitizeExtension(sourceVideo.extension, fallback = "mp4")
                val videoFileName = "shot_${index + 1}_$uniqueShotKey.$videoExt"
                val destVideo = File(mediaDir, videoFileName)
                if (copyFileSafely(sourceVideo, destVideo)) {
                    exportedMediaNames += videoFileName
                    val videoMaterialId = "vid_$uniqueShotKey"
                    videoMaterials += buildJsonObject {
                        put("id", videoMaterialId)
                        put("type", "video")
                        put("material_name", videoFileName)
                        put("path", "media/$videoFileName")
                        put("duration", rawShotDurationUs)
                        put("width", canvasWidth)
                        put("height", canvasHeight)
                    }
                    val transitionMaterial = buildTransitionMaterial(
                        transitionKey = uniqueShotKey,
                        rawTransitionType = shot.transitionType,
                        shotDurationUs = effectiveShotDurationUs
                    )
                    val extraRefs = if (transitionMaterial != null) {
                        transitionMaterials += transitionMaterial.second
                        listOf(transitionMaterial.first)
                    } else {
                        emptyList()
                    }
                    var chunkCursorUs = segmentStartUs
                    videoClipRanges.forEachIndexed { chunkIdx, (rangeStartMs, _) ->
                        val chunkDurationUs = videoChunkDurationUsList[chunkIdx]
                        videoSegments += buildTimelineSegment(
                            segmentId = if (chunkIdx == 0) {
                                "seg_vid_$uniqueShotKey"
                            } else {
                                "seg_vid_${uniqueShotKey}_$chunkIdx"
                            },
                            materialId = videoMaterialId,
                            startUs = chunkCursorUs,
                            durationUs = chunkDurationUs,
                            includeSourceRange = true,
                            sourceStartUs = rangeStartMs * 1000L,
                            // 转场只挂在首段，避免同一转场在循环片段上重复生效。
                            extraMaterialRefs = if (chunkIdx == 0) extraRefs else emptyList()
                        )
                        chunkCursorUs += chunkDurationUs
                    }
                }
            }

            appendDialogueAudio(
                shot, uniqueShotKey, mediaDir, "audio_${index + 1}", segmentStartUs, effectiveShotDurationUs,
                audioMaterials, audioSegments
            )?.let { exportedMediaNames += it }

            appendSoundEffect(
                shot, uniqueShotKey, mediaDir, "sfx_${index + 1}", segmentStartUs, effectiveShotDurationUs,
                sfxMixSpecs[shot.id], audioMaterials, sfxSegments
            )?.let { exportedMediaNames += it }

            val cleanNarration = shot.narration.trim()
            val cleanDialogue = shot.dialogue.trim()
            when {
                cleanNarration.isNotEmpty() && cleanDialogue.isNotEmpty() && effectiveShotDurationUs >= 2L -> {
                    val (narrationDurationUs, dialogueDurationUs) = splitSubtitleDurationUs(
                        narrationLength = cleanNarration.length,
                        dialogueLength = cleanDialogue.length,
                        totalDurationUs = effectiveShotDurationUs
                    )
                    val narrationMaterialId = "txt_nar_$uniqueShotKey"
                    textMaterials += buildSubtitleMaterial(
                        materialId = narrationMaterialId,
                        content = formatNarrationContent(cleanNarration),
                        fontSize = 7.5,
                        subtitlePreset = subtitlePreset,
                        fillColorHex = subtitleFillColorHex,
                        bgColorHex = subtitleBgColorHex,
                        bgAlpha = subtitleBgAlpha,
                        subtitleRole = "narration"
                    )
                    textSegments += buildTimelineSegment(
                        segmentId = "seg_txt_nar_$uniqueShotKey",
                        materialId = narrationMaterialId,
                        startUs = segmentStartUs,
                        durationUs = narrationDurationUs,
                        includeSourceRange = false
                    )

                    val dialogueMaterialId = "txt_$uniqueShotKey"
                    textMaterials += buildSubtitleMaterial(
                        materialId = dialogueMaterialId,
                        content = cleanDialogue,
                        fontSize = 8.0,
                        subtitlePreset = subtitlePreset,
                        fillColorHex = subtitleFillColorHex,
                        bgColorHex = subtitleBgColorHex,
                        bgAlpha = subtitleBgAlpha,
                        subtitleRole = "dialogue"
                    )
                    textSegments += buildTimelineSegment(
                        segmentId = "seg_txt_$uniqueShotKey",
                        materialId = dialogueMaterialId,
                        startUs = segmentStartUs + narrationDurationUs,
                        durationUs = dialogueDurationUs,
                        includeSourceRange = false
                    )
                }
                cleanNarration.isNotEmpty() -> {
                    val narrationMaterialId = "txt_nar_$uniqueShotKey"
                    val content = if (cleanDialogue.isNotEmpty()) {
                        "${formatNarrationContent(cleanNarration)}\n$cleanDialogue"
                    } else {
                        formatNarrationContent(cleanNarration)
                    }
                    textMaterials += buildSubtitleMaterial(
                        materialId = narrationMaterialId,
                        content = content,
                        fontSize = 7.5,
                        subtitlePreset = subtitlePreset,
                        fillColorHex = subtitleFillColorHex,
                        bgColorHex = subtitleBgColorHex,
                        bgAlpha = subtitleBgAlpha,
                        subtitleRole = "narration"
                    )
                    textSegments += buildTimelineSegment(
                        segmentId = "seg_txt_nar_$uniqueShotKey",
                        materialId = narrationMaterialId,
                        startUs = segmentStartUs,
                        durationUs = effectiveShotDurationUs,
                        includeSourceRange = false
                    )
                }
                cleanDialogue.isNotEmpty() -> {
                    val textMaterialId = "txt_$uniqueShotKey"
                    textMaterials += buildSubtitleMaterial(
                        materialId = textMaterialId,
                        content = cleanDialogue,
                        fontSize = 8.0,
                        subtitlePreset = subtitlePreset,
                        fillColorHex = subtitleFillColorHex,
                        bgColorHex = subtitleBgColorHex,
                        bgAlpha = subtitleBgAlpha,
                        subtitleRole = "dialogue"
                    )
                    textSegments += buildTimelineSegment(
                        segmentId = "seg_txt_$uniqueShotKey",
                        materialId = textMaterialId,
                        startUs = segmentStartUs,
                        durationUs = effectiveShotDurationUs,
                        includeSourceRange = false
                    )
                }
            }

            timelineCursorUs += if (plan != null) {
                videoChunkDurationUsList.sum()
            } else {
                effectiveShotDurationUs
            }
        }

        appendBoundary(boundaries.outro, "outro")
        if (timelineCursorUs > 0L && bgmFile != null) {
            val bgmExt = sanitizeExtension(bgmFile.extension, fallback = "wav")
            val bgmFileName = "bgm_track.$bgmExt"
            val destBgm = File(mediaDir, bgmFileName)
            if (copyFileSafely(bgmFile, destBgm)) {
                exportedMediaNames += bgmFileName
                appendBgm(destBgm, "bgm_$safeEpisodeId", 0L, timelineCursorUs, audioMaterials, bgmSegments)
            }
        }

        // Remove stale media files left behind by previous exports of the same episode
        mediaDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.name !in exportedMediaNames) {
                runCatching { existing.delete() }
            }
        }

        val totalDurationUs = timelineCursorUs

        val draftContent = buildJsonObject {
            put("id", draftId)
            put("name", draftName)
            put("version", 360000)
            put("new_version", "110.0.0")
            put("fps", 30.0)
            put("duration", totalDurationUs)
            put("canvas_config", buildJsonObject {
                put("width", canvasWidth)
                put("height", canvasHeight)
                put("ratio", canvasRatioLabel)
            })
            put("materials", buildJsonObject {
                put("videos", buildJsonArray { videoMaterials.forEach { add(it) } })
                put("audios", buildJsonArray { audioMaterials.forEach { add(it) } })
                put("texts", buildJsonArray { textMaterials.forEach { add(it) } })
                put("transitions", buildJsonArray { transitionMaterials.forEach { add(it) } })
            })
            put("tracks", buildJsonArray {
                add(buildJsonObject {
                    put("id", "track_video_0")
                    put("type", "video")
                    put("attribute", 0)
                    put("flag", 0)
                    put("segments", buildJsonArray { videoSegments.forEach { add(it) } })
                })
                add(buildJsonObject {
                    put("id", "track_audio_0")
                    put("type", "audio")
                    put("attribute", 0)
                    put("flag", 0)
                    put("segments", buildJsonArray { audioSegments.forEach { add(it) } })
                })
                add(buildJsonObject {
                    put("id", "track_text_0")
                    put("type", "text")
                    put("attribute", 0)
                    put("flag", 0)
                    put("segments", buildJsonArray { textSegments.forEach { add(it) } })
                })
                if (bgmSegments.isNotEmpty()) {
                    add(buildJsonObject {
                        put("id", "track_bgm_0")
                        put("type", "audio")
                        put("attribute", 0)
                        put("flag", 0)
                        put("segments", buildJsonArray { bgmSegments.forEach { add(it) } })
                    })
                }
                if (sfxSegments.isNotEmpty()) {
                    add(buildJsonObject {
                        put("id", "track_sfx_0")
                        put("type", "audio")
                        put("attribute", 0)
                        put("flag", 0)
                        put("segments", buildJsonArray { sfxSegments.forEach { add(it) } })
                    })
                }
            })
        }

        val draftMetaInfo = buildJsonObject {
            put("draft_id", draftId)
            put("draft_name", draftName)
            put("draft_root_path", "")
            put("draft_fold_path", "")
            put("draft_removable_storage_device", "")
            put("tm_draft_create", nowUs)
            put("tm_draft_modified", nowUs)
            put("tm_duration", totalDurationUs)
            put("project_id", project.id)
            put("episode_id", episode.id)
            put("episode_number", episode.episodeNumber)
            put("draft_materials", buildJsonArray {})
        }

        writeTextAtomically(
            target = File(draftDir, "draft_content.json"),
            content = prettyJson.encodeToString(JsonObject.serializer(), draftContent)
        )
        writeTextAtomically(
            target = File(draftDir, "draft_meta_info.json"),
            content = prettyJson.encodeToString(JsonObject.serializer(), draftMetaInfo)
        )

        return draftDir
    }

    fun exportDraftZip(
        project: DramaProject,
        episode: Episode,
        shots: List<StoryboardShot>,
        outputDir: File,
        bgmFile: File? = null,
        aspectRatio: String = project.aspectRatio.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio },
        sfxMixSpecs: Map<String, ShotSfxMixSpec> = emptyMap(),
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry> = emptyMap(),
        boundaries: EpisodeBoundaryClips = EpisodeBoundaryClips()
    ): File {
        val draftDir = exportDraftBundle(
            project = project,
            episode = episode,
            shots = shots,
            outputDir = outputDir,
            bgmFile = bgmFile,
            aspectRatio = aspectRatio,
            sfxMixSpecs = sfxMixSpecs,
            shotPlans = shotPlans,
            boundaries = boundaries
        )
        val safeEpisodeId = sanitizePathToken(episode.id, fallback = "episode")
        outputDir.mkdirs()
        val targetZip = File(outputDir, "jianying_$safeEpisodeId.zip")
        val tmpZip = File(outputDir, ".jianying_$safeEpisodeId.zip.${System.nanoTime()}.tmp")

        var succeeded = false
        try {
            val filesToZip = draftDir.walkTopDown()
                .filter { it.isFile && !it.name.endsWith(".tmp") }
                .sortedBy { it.relativeTo(draftDir).invariantSeparatorsPath }
                .toList()

            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZip), 16_384)).use { zos ->
                val buffer = ByteArray(8_192)
                for (file in filesToZip) {
                    val entryName = file.relativeTo(draftDir).invariantSeparatorsPath
                    zos.putNextEntry(ZipEntry(entryName))
                    BufferedInputStream(FileInputStream(file), 8_192).use { input ->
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

            publishDraft(tmpZip, targetZip, draftDir)
            succeeded = true
            return targetZip
        } finally {
            if (!succeeded && tmpZip.exists()) {
                runCatching { tmpZip.delete() }
            }
        }
    }

    fun exportMultiChapterJianyingDraft(
        project: DramaProject,
        chapters: List<Pair<Episode, List<StoryboardShot>>>,
        outputZipFile: File,
        characters: List<CharacterAsset> = emptyList(),
        bgmFilesByEpisodeId: Map<String, File> = emptyMap(),
        sfxMixSpecs: Map<String, ShotSfxMixSpec> = emptyMap(),
        shotPlans: Map<String, EpisodeTimelinePlanner.ShotTimelineEntry> = emptyMap(),
        boundariesByEpisode: Map<String, EpisodeBoundaryClips> = emptyMap()
    ): File {
        require(chapters.isNotEmpty()) { "至少需要选择一个章节才能导出多章剪映草稿" }
        chapters.forEach { (ep, shots) -> verifyChapter(ep, shots, bgmFilesByEpisodeId[ep.id]) }

        val parentDir = outputZipFile.parentFile ?: File(".")
        parentDir.mkdirs()

        val stagingDir = File(parentDir, ".jianying_multi_${System.nanoTime()}").apply { mkdirs() }
        val mediaDir = File(stagingDir, "media").apply { mkdirs() }
        val tmpZip = File(parentDir, ".${outputZipFile.name}.${System.nanoTime()}.tmp")

        val draftId = UUID.randomUUID().toString().uppercase()
        val safeProjectTitle = project.title.replace(Regex("[\\r\\n\\t]+"), " ").trim().ifBlank { "未命名影视项目" }
        val draftName = "${safeProjectTitle}_多章合集_${chapters.size}章"
        val nowUs = System.currentTimeMillis() * 1000L
        val effectiveAspectRatio = project.aspectRatio.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio }
        val (canvasWidth, canvasHeight) = resolveCanvasSize(effectiveAspectRatio)
        val canvasRatioLabel = resolveCanvasRatioLabel(effectiveAspectRatio)
        val characterNameMap = characters.associate { it.id to it.name.trim() }

        val videoMaterials = mutableListOf<JsonObject>()
        val audioMaterials = mutableListOf<JsonObject>()
        val textMaterials = mutableListOf<JsonObject>()
        val transitionMaterials = mutableListOf<JsonObject>()

        val videoSegments = mutableListOf<JsonObject>()
        val audioSegments = mutableListOf<JsonObject>()
        val textSegments = mutableListOf<JsonObject>()
        val bgmSegments = mutableListOf<JsonObject>()
        val sfxSegments = mutableListOf<JsonObject>()
        val chapterMarkers = mutableListOf<JsonObject>()

        val usedShotKeys = mutableSetOf<String>()
        var timelineCursorUs = 0L
        var globalShotCounter = 0

        var succeeded = false
        try {
            chapters.forEachIndexed { chapterIdx, (episode, shots) ->
                val orderedShots = shots.sortedBy { it.shotIndex }
                val chapterStartUs = timelineCursorUs
                val safeChapterTitle = episode.title.replace(Regex("[\\r\\n\\t]+"), " ").trim()
                    .ifBlank { "第${episode.episodeNumber}章" }
                val chapterToken = sanitizePathToken(episode.id, fallback = "ch_${chapterIdx + 1}")
                val subtitlePreset = SubtitleStylePreset.fromId(episode.subtitleStyleId)
                val subtitleFillColorHex = formatRgbHex(subtitlePreset.fillColorHex)
                val subtitleBgColorHex = formatRgbHex(subtitlePreset.bgColorHex)
                val subtitleBgAlpha = ((subtitlePreset.bgColorHex ushr 24) and 0xFFL).toDouble() / 255.0

                fun appendBoundary(clip: EpisodeBoundaryClip?, label: String) {
                    timelineCursorUs += appendBoundaryClip(
                        clip, "ch${chapterIdx + 1}_$label", timelineCursorUs, mediaDir,
                        canvasWidth, canvasHeight, videoMaterials, videoSegments
                    )
                }
                val boundaries = boundariesByEpisode[episode.id]
                appendBoundary(boundaries?.intro, "intro")
                orderedShots.forEachIndexed { shotIdx, shot ->
                    globalShotCounter++
                    val baseShotKey = "${chapterToken}_${sanitizePathToken(shot.id, fallback = "shot_${shotIdx + 1}")}"
                    var candidateKey = baseShotKey
                    var suffix = globalShotCounter
                    while (!usedShotKeys.add(candidateKey)) {
                        candidateKey = "${baseShotKey}_$suffix"
                        suffix++
                    }
                    val uniqueShotKey = candidateKey

                    val rawShotDurationMs = maxOf(
                        shot.durationSeconds.coerceAtLeast(1).toLong() * 1000L,
                        shot.audioDurationMs.coerceAtLeast(0L)
                    )
                    // 成片计划优先：源区间、循环衔接与镜头时长全部来自成片时间线。
                    val plan = shotPlans[shot.id]
                    val (trimStartMs, trimEndMs) = if (plan != null) {
                        plan.trimStartMs to plan.trimEndMs
                    } else {
                        resolveEffectiveTrimRangeMs(
                            trimStartMs = shot.trimStartMs,
                            trimEndMs = shot.trimEndMs,
                            clipDurationMs = rawShotDurationMs
                        )
                    }
                    val materialDurationMs = plan?.sourceDurationMs?.takeIf { it > 0L } ?: rawShotDurationMs
                    val rawShotDurationUs = materialDurationMs * 1000L
                    val effectiveShotDurationUs = if (plan != null) {
                        plan.durationMs * 1000L
                    } else {
                        (trimEndMs - trimStartMs) * 1000L
                    }
                    val videoClipRanges = plan?.clipRanges?.takeIf { it.isNotEmpty() }
                        ?: listOf(trimStartMs to trimEndMs)
                    val videoChunkDurationUsList = videoClipRanges.map { (rangeStartMs, rangeEndMs) ->
                        (rangeEndMs - rangeStartMs).coerceAtLeast(1L) * 1000L
                    }
                    val segmentStartUs = timelineCursorUs

                    val sourceVideo = resolveExistingFile(shot.lipSyncedVideoPath, shot.localVideoPath)
                    require(sourceVideo != null || episode.exportedVideoPath.isBlank()) { "第${episode.episodeNumber}章第${shot.shotIndex}镜视频缺失" }
                    if (sourceVideo != null) {
                        val videoExt = sanitizeExtension(sourceVideo.extension, fallback = "mp4")
                        val videoFileName = "ch${chapterIdx + 1}_shot_${shotIdx + 1}_$uniqueShotKey.$videoExt"
                        val destVideo = File(mediaDir, videoFileName)
                        if (copyFileSafely(sourceVideo, destVideo)) {
                            val videoMaterialId = "vid_$uniqueShotKey"
                            videoMaterials += buildJsonObject {
                                put("id", videoMaterialId)
                                put("type", "video")
                                put("material_name", videoFileName)
                                put("path", "media/$videoFileName")
                                put("duration", rawShotDurationUs)
                                put("width", canvasWidth)
                                put("height", canvasHeight)
                                put("episode_id", episode.id)
                                put("episode_number", episode.episodeNumber)
                            }
                            val transitionMaterial = buildTransitionMaterial(
                                transitionKey = uniqueShotKey,
                                rawTransitionType = shot.transitionType,
                                shotDurationUs = effectiveShotDurationUs
                            )
                            val extraRefs = if (transitionMaterial != null) {
                                transitionMaterials += transitionMaterial.second
                                listOf(transitionMaterial.first)
                            } else {
                                emptyList()
                            }
                            var chunkCursorUs = segmentStartUs
                            videoClipRanges.forEachIndexed { chunkIdx, (rangeStartMs, _) ->
                                val chunkDurationUs = videoChunkDurationUsList[chunkIdx]
                                videoSegments += buildTimelineSegment(
                                    segmentId = if (chunkIdx == 0) {
                                        "seg_vid_$uniqueShotKey"
                                    } else {
                                        "seg_vid_${uniqueShotKey}_$chunkIdx"
                                    },
                                    materialId = videoMaterialId,
                                    startUs = chunkCursorUs,
                                    durationUs = chunkDurationUs,
                                    includeSourceRange = true,
                                    sourceStartUs = rangeStartMs * 1000L,
                                    extraMaterialRefs = if (chunkIdx == 0) extraRefs else emptyList()
                                )
                                chunkCursorUs += chunkDurationUs
                            }
                        }
                    }

                    appendDialogueAudio(
                        shot, uniqueShotKey, mediaDir, "ch${chapterIdx + 1}_audio_${shotIdx + 1}",
                        segmentStartUs, effectiveShotDurationUs, audioMaterials, audioSegments, episode.id
                    )

                    appendSoundEffect(
                        shot, uniqueShotKey, mediaDir, "ch${chapterIdx + 1}_sfx_${shotIdx + 1}",
                        segmentStartUs, effectiveShotDurationUs, sfxMixSpecs[shot.id], audioMaterials, sfxSegments
                    )

                    val speakerPrefix = shot.characterIds
                        .firstNotNullOfOrNull { characterNameMap[it]?.takeIf { name -> name.isNotBlank() } }
                        .orEmpty()
                    val cleanNarration = shot.narration.trim()
                    val rawDialogue = shot.dialogue.trim()
                    val alreadyHasSpeakerPrefix = rawDialogue.startsWith("$speakerPrefix：") ||
                        rawDialogue.startsWith("$speakerPrefix:") ||
                        hasLeadingSpeakerPrefix(rawDialogue)
                    val formattedDialogue = if (rawDialogue.isNotEmpty() && speakerPrefix.isNotEmpty() && !alreadyHasSpeakerPrefix) {
                        "$speakerPrefix：$rawDialogue"
                    } else {
                        rawDialogue
                    }

                    when {
                        cleanNarration.isNotEmpty() && formattedDialogue.isNotEmpty() && effectiveShotDurationUs >= 2L -> {
                            val (narrationDurationUs, dialogueDurationUs) = splitSubtitleDurationUs(
                                narrationLength = cleanNarration.length,
                                dialogueLength = formattedDialogue.length,
                                totalDurationUs = effectiveShotDurationUs
                            )
                            val narrationMaterialId = "txt_nar_$uniqueShotKey"
                            textMaterials += buildSubtitleMaterial(
                                materialId = narrationMaterialId,
                                content = formatNarrationContent(cleanNarration),
                                fontSize = 7.5,
                                subtitlePreset = subtitlePreset,
                                fillColorHex = subtitleFillColorHex,
                                bgColorHex = subtitleBgColorHex,
                                bgAlpha = subtitleBgAlpha,
                                subtitleRole = "narration"
                            )
                            textSegments += buildTimelineSegment(
                                segmentId = "seg_txt_nar_$uniqueShotKey",
                                materialId = narrationMaterialId,
                                startUs = segmentStartUs,
                                durationUs = narrationDurationUs,
                                includeSourceRange = false
                            )

                            val dialogueMaterialId = "txt_$uniqueShotKey"
                            textMaterials += buildSubtitleMaterial(
                                materialId = dialogueMaterialId,
                                content = formattedDialogue,
                                fontSize = 8.0,
                                subtitlePreset = subtitlePreset,
                                fillColorHex = subtitleFillColorHex,
                                bgColorHex = subtitleBgColorHex,
                                bgAlpha = subtitleBgAlpha,
                                subtitleRole = "dialogue"
                            )
                            textSegments += buildTimelineSegment(
                                segmentId = "seg_txt_$uniqueShotKey",
                                materialId = dialogueMaterialId,
                                startUs = segmentStartUs + narrationDurationUs,
                                durationUs = dialogueDurationUs,
                                includeSourceRange = false
                            )
                        }
                        cleanNarration.isNotEmpty() -> {
                            val narrationMaterialId = "txt_nar_$uniqueShotKey"
                            val content = if (formattedDialogue.isNotEmpty()) {
                                "${formatNarrationContent(cleanNarration)}\n$formattedDialogue"
                            } else {
                                formatNarrationContent(cleanNarration)
                            }
                            textMaterials += buildSubtitleMaterial(
                                materialId = narrationMaterialId,
                                content = content,
                                fontSize = 7.5,
                                subtitlePreset = subtitlePreset,
                                fillColorHex = subtitleFillColorHex,
                                bgColorHex = subtitleBgColorHex,
                                bgAlpha = subtitleBgAlpha,
                                subtitleRole = "narration"
                            )
                            textSegments += buildTimelineSegment(
                                segmentId = "seg_txt_nar_$uniqueShotKey",
                                materialId = narrationMaterialId,
                                startUs = segmentStartUs,
                                durationUs = effectiveShotDurationUs,
                                includeSourceRange = false
                            )
                        }
                        formattedDialogue.isNotEmpty() -> {
                            val textMaterialId = "txt_$uniqueShotKey"
                            textMaterials += buildSubtitleMaterial(
                                materialId = textMaterialId,
                                content = formattedDialogue,
                                fontSize = 8.0,
                                subtitlePreset = subtitlePreset,
                                fillColorHex = subtitleFillColorHex,
                                bgColorHex = subtitleBgColorHex,
                                bgAlpha = subtitleBgAlpha,
                                subtitleRole = "dialogue"
                            )
                            textSegments += buildTimelineSegment(
                                segmentId = "seg_txt_$uniqueShotKey",
                                materialId = textMaterialId,
                                startUs = segmentStartUs,
                                durationUs = effectiveShotDurationUs,
                                includeSourceRange = false
                            )
                        }
                    }

                    timelineCursorUs += if (plan != null) {
                        videoChunkDurationUsList.sum()
                    } else {
                        effectiveShotDurationUs
                    }
                }

                appendBoundary(boundaries?.outro, "outro")
                val chapterDurationUs = (timelineCursorUs - chapterStartUs).coerceAtLeast(0L)
                val chapterBgmFile = bgmFilesByEpisodeId[episode.id]
                if (chapterDurationUs > 0L && chapterBgmFile != null) {
                    val bgmExt = sanitizeExtension(chapterBgmFile.extension, fallback = "wav")
                    val bgmFileName = "ch${chapterIdx + 1}_bgm_$chapterToken.$bgmExt"
                    val destBgm = File(mediaDir, bgmFileName)
                    if (copyFileSafely(chapterBgmFile, destBgm)) {
                        appendBgm(
                            destBgm, "bgm_ch${chapterIdx + 1}_$chapterToken", chapterStartUs,
                            chapterDurationUs, audioMaterials, bgmSegments, episode.id
                        )
                    }
                }
                chapterMarkers += buildJsonObject {
                    put("id", "marker_ch_${chapterIdx + 1}_$chapterToken")
                    put("episode_id", episode.id)
                    put("episode_number", episode.episodeNumber)
                    put("name", "第${episode.episodeNumber}章 $safeChapterTitle")
                    put("title", safeChapterTitle)
                    put("start", chapterStartUs)
                    put("duration", chapterDurationUs)
                    put("shot_count", orderedShots.size)
                }
            }

            val totalDurationUs = timelineCursorUs
            val draftContent = buildJsonObject {
                put("id", draftId)
                put("name", draftName)
                put("version", 360000)
                put("new_version", "110.0.0")
                put("fps", 30.0)
                put("duration", totalDurationUs)
                put("canvas_config", buildJsonObject {
                    put("width", canvasWidth)
                    put("height", canvasHeight)
                    put("ratio", canvasRatioLabel)
                })
                put("markers", buildJsonArray { chapterMarkers.forEach { add(it) } })
                put("materials", buildJsonObject {
                    put("videos", buildJsonArray { videoMaterials.forEach { add(it) } })
                    put("audios", buildJsonArray { audioMaterials.forEach { add(it) } })
                    put("texts", buildJsonArray { textMaterials.forEach { add(it) } })
                    put("transitions", buildJsonArray { transitionMaterials.forEach { add(it) } })
                })
                put("tracks", buildJsonArray {
                    add(buildJsonObject {
                        put("id", "track_video_0")
                        put("type", "video")
                        put("attribute", 0)
                        put("flag", 0)
                        put("segments", buildJsonArray { videoSegments.forEach { add(it) } })
                    })
                    add(buildJsonObject {
                        put("id", "track_audio_0")
                        put("type", "audio")
                        put("attribute", 0)
                        put("flag", 0)
                        put("segments", buildJsonArray { audioSegments.forEach { add(it) } })
                    })
                    add(buildJsonObject {
                        put("id", "track_text_0")
                        put("type", "text")
                        put("attribute", 0)
                        put("flag", 0)
                        put("segments", buildJsonArray { textSegments.forEach { add(it) } })
                    })
                    if (bgmSegments.isNotEmpty()) {
                        add(buildJsonObject {
                            put("id", "track_bgm_0")
                            put("type", "audio")
                            put("attribute", 0)
                            put("flag", 0)
                            put("segments", buildJsonArray { bgmSegments.forEach { add(it) } })
                        })
                    }
                    if (sfxSegments.isNotEmpty()) {
                        add(buildJsonObject {
                            put("id", "track_sfx_0")
                            put("type", "audio")
                            put("attribute", 0)
                            put("flag", 0)
                            put("segments", buildJsonArray { sfxSegments.forEach { add(it) } })
                        })
                    }
                })
            }

            val draftMetaInfo = buildJsonObject {
                put("draft_id", draftId)
                put("draft_name", draftName)
                put("draft_root_path", "")
                put("draft_fold_path", "")
                put("draft_removable_storage_device", "")
                put("tm_draft_create", nowUs)
                put("tm_draft_modified", nowUs)
                put("tm_duration", totalDurationUs)
                put("project_id", project.id)
                put("chapter_count", chapters.size)
                put("character_count", characters.size)
                put("chapters", buildJsonArray { chapterMarkers.forEach { add(it) } })
                put("draft_materials", buildJsonArray {})
            }

            writeTextAtomically(
                target = File(stagingDir, "draft_content.json"),
                content = prettyJson.encodeToString(JsonObject.serializer(), draftContent)
            )
            writeTextAtomically(
                target = File(stagingDir, "draft_meta_info.json"),
                content = prettyJson.encodeToString(JsonObject.serializer(), draftMetaInfo)
            )

            val filesToZip = stagingDir.walkTopDown()
                .filter { it.isFile && !it.name.endsWith(".tmp") }
                .sortedBy { it.relativeTo(stagingDir).invariantSeparatorsPath }
                .toList()

            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZip), 16_384)).use { zos ->
                val buffer = ByteArray(8_192)
                for (file in filesToZip) {
                    val entryName = file.relativeTo(stagingDir).invariantSeparatorsPath
                    zos.putNextEntry(ZipEntry(entryName))
                    BufferedInputStream(FileInputStream(file), 8_192).use { input ->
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

            publishDraft(tmpZip, outputZipFile, stagingDir)
            succeeded = true
            return outputZipFile
        } finally {
            if (!succeeded && tmpZip.exists()) {
                runCatching { tmpZip.delete() }
            }
            runCatching { stagingDir.deleteRecursively() }
        }
    }

    private fun appendSoundEffect(
        shot: StoryboardShot,
        shotKey: String,
        mediaDir: File,
        filePrefix: String,
        shotStartUs: Long,
        shotDurationUs: Long,
        mix: ShotSfxMixSpec?,
        materials: MutableList<JsonObject>,
        segments: MutableList<JsonObject>
    ): String? {
        if (shotDurationUs <= 0L) return null
        val raw = shot.sfxCue.ifBlank {
            BuiltInSfxSynthesizer.inferSfxCue(shot.visualPrompt, shot.dialogue).id
        }.trim()
        val cue = SfxCueType.fromId(raw)
        val custom = if (raw.startsWith('/')) resolveExistingFile(raw) else null
        val ext = sanitizeExtension(custom?.extension ?: "wav", fallback = "wav")
        val file = File(mediaDir, "${filePrefix}_$shotKey.$ext")
        val cueId = when {
            custom != null -> {
                if (!copyFileSafely(custom, file)) return null
                "custom"
            }
            cue != SfxCueType.NONE -> {
                BuiltInSfxSynthesizer.generateSfxWav(cue, file) ?: return null
                cue.id
            }
            soundEffectParts(raw).size > 1 -> {
                renderMergedEffects(raw, file) ?: return null
                "merged"
            }
            else -> return null
        }
        val sourceUs = probeTimelineAudioDurationUs(file) ?: minOf(shotDurationUs, 1_000_000L)
        val offsetMs = mix?.sfxOffsetMs ?: 0L
        if (offsetMs < -sourceUs / 1000L || offsetMs > shotDurationUs / 1000L) {
            file.delete()
            return null
        }
        val sourceStartUs = -offsetMs.coerceAtMost(0L) * 1000L
        val offsetUs = offsetMs.coerceAtLeast(0L) * 1000L
        val visibleUs = minOf(sourceUs - sourceStartUs, shotDurationUs - offsetUs)
        if (visibleUs <= 0L) {
            file.delete()
            return null
        }
        val materialId = "sfx_$shotKey"
        materials += buildJsonObject {
            put("id", materialId)
            put("type", "sound")
            put("name", file.name)
            put("path", "media/${file.name}")
            put("duration", sourceUs)
            put("cue", cueId)
        }
        segments += buildTimelineSegment(
            segmentId = "seg_$materialId", materialId = materialId, startUs = shotStartUs + offsetUs,
            durationUs = visibleUs, includeSourceRange = true, sourceStartUs = sourceStartUs,
            volume = mix?.sfxGain?.takeIf { it.isFinite() }?.let {
                round(it.coerceIn(0f, 2.0f).toDouble() * 1000.0) / 1000.0
            }
        )
        return file.name
    }

    private fun appendDialogueAudio(
        shot: StoryboardShot,
        shotKey: String,
        mediaDir: File,
        filePrefix: String,
        shotStartUs: Long,
        shotDurationUs: Long,
        materials: MutableList<JsonObject>,
        segments: MutableList<JsonObject>,
        episodeId: String? = null
    ): String? {
        val source = resolveExistingFile(shot.localAudioPath) ?: run {
            require(shot.localAudioPath.isBlank()) { "第${shot.shotIndex}镜配音缺失：${shot.localAudioPath}" }
            return null
        }
        val audioDurationMs = shot.audioDurationMs.takeIf { it > 0L } ?: (shotDurationUs / 1000L)
        // 负偏移裁掉音频开头，正偏移推迟播放。完全在镜头外的音频不写入草稿。
        if (shot.audioOffsetMs <= -audioDurationMs || shot.audioOffsetMs >= shotDurationUs / 1000L) return null
        val sourceStartUs = -shot.audioOffsetMs.coerceAtMost(0L) * 1000L
        val delayUs = shot.audioOffsetMs.coerceAtLeast(0L) * 1000L
        val audioDurationUs = audioDurationMs * 1000L
        val durationUs = minOf(audioDurationUs - sourceStartUs, shotDurationUs - delayUs)
        val ext = sanitizeExtension(source.extension, fallback = "mp3")
        val fileName = "${filePrefix}_$shotKey.$ext"
        if (!copyFileSafely(source, File(mediaDir, fileName))) return null
        val materialId = "aud_$shotKey"
        materials += buildJsonObject {
            put("id", materialId)
            put("type", "extract_music")
            put("name", fileName)
            put("path", "media/$fileName")
            put("duration", audioDurationUs)
            if (episodeId != null) put("episode_id", episodeId)
        }
        segments += buildTimelineSegment(
            segmentId = "seg_aud_$shotKey",
            materialId = materialId,
            startUs = shotStartUs + delayUs,
            durationUs = durationUs,
            includeSourceRange = true,
            sourceStartUs = sourceStartUs
        )
        return fileName
    }

    private fun buildSubtitleMaterial(
        materialId: String,
        content: String,
        fontSize: Double,
        subtitlePreset: SubtitleStylePreset,
        fillColorHex: String,
        bgColorHex: String,
        bgAlpha: Double,
        subtitleRole: String
    ): JsonObject = buildJsonObject {
        val richTextContent = encodeRichTextContent(
            text = content,
            fontSize = fontSize,
            fillArgb = subtitlePreset.fillColorHex
        )
        put("id", materialId)
        put("type", "subtitle")
        put("subtitle_role", subtitleRole)
        put("content", richTextContent)
        put("font_size", fontSize)
        put("style_preset", subtitlePreset.id)
        put("fill_color", fillColorHex)
        put("text_color", fillColorHex)
        put("background_color", bgColorHex)
        put("background_alpha", bgAlpha)
    }

    private fun encodeRichTextContent(
        text: String,
        fontSize: Double,
        fillArgb: Long
    ): String {
        val r = ((fillArgb ushr 16) and 0xFFL).toDouble() / 255.0
        val g = ((fillArgb ushr 8) and 0xFFL).toDouble() / 255.0
        val b = (fillArgb and 0xFFL).toDouble() / 255.0
        val alpha = (((fillArgb ushr 24) and 0xFFL).takeIf { it > 0L } ?: 0xFFL).toDouble() / 255.0
        val richObj = buildJsonObject {
            put("text", text)
            put("styles", buildJsonArray {
                add(buildJsonObject {
                    put("fill", buildJsonObject {
                        put("alpha", alpha)
                        put("content", buildJsonObject {
                            put("render_type", "solid")
                            put("solid", buildJsonObject {
                                put("alpha", alpha)
                                put("color", buildJsonArray {
                                    add(r)
                                    add(g)
                                    add(b)
                                })
                            })
                        })
                    })
                    put("range", buildJsonArray {
                        add(0)
                        add(text.length)
                    })
                    put("size", fontSize)
                    put("bold", false)
                    put("italic", false)
                    put("underline", false)
                })
            })
        }
        return compactJson.encodeToString(JsonObject.serializer(), richObj)
    }

    private fun buildTransitionMaterial(
        transitionKey: String,
        rawTransitionType: String,
        shotDurationUs: Long
    ): Pair<String, JsonObject>? {
        val normalized = rawTransitionType.trim().lowercase(Locale.US)
        if (normalized.isEmpty() || normalized == ShotTransitionType.CUT.id || normalized == "none") {
            return null
        }
        val (displayName, effectId) = when (normalized) {
            ShotTransitionType.FLASH_WHITE.id -> "闪白" to ShotTransitionType.FLASH_WHITE.id
            ShotTransitionType.FADE_BLACK.id -> "黑场" to ShotTransitionType.FADE_BLACK.id
            "dissolve", "cross_dissolve" -> "叠化" to "dissolve"
            else -> normalized to normalized
        }
        val transitionId = "trn_$transitionKey"
        val durationUs = minOf(DEFAULT_TRANSITION_DURATION_US, (shotDurationUs / 2L).coerceAtLeast(MIN_TRANSITION_DURATION_US))
            .coerceAtLeast(MIN_TRANSITION_DURATION_US)
        val obj = buildJsonObject {
            put("id", transitionId)
            put("type", "transition")
            put("name", displayName)
            put("effect_id", effectId)
            put("resource_id", effectId)
            put("category_name", "基础")
            put("duration", durationUs)
            put("is_overlap", true)
            put("transition_type", normalized)
        }
        return transitionId to obj
    }

    private fun splitSubtitleDurationUs(
        narrationLength: Int,
        dialogueLength: Int,
        totalDurationUs: Long
    ): Pair<Long, Long> {
        val safeTotal = totalDurationUs.coerceAtLeast(2L)
        val nWeight = narrationLength.coerceAtLeast(1).toLong()
        val dWeight = dialogueLength.coerceAtLeast(1).toLong()
        val minPartUs = if (safeTotal >= MIN_SUBTITLE_PART_US * 2L) MIN_SUBTITLE_PART_US else 1L
        val rawNarrationUs = (safeTotal * nWeight) / (nWeight + dWeight)
        val narrationUs = rawNarrationUs.coerceIn(minPartUs, safeTotal - minPartUs)
        val dialogueUs = (safeTotal - narrationUs).coerceAtLeast(1L)
        return narrationUs to dialogueUs
    }

    private fun formatNarrationContent(cleanedNarration: String): String {
        return if (
            cleanedNarration.startsWith("【旁白】") ||
            cleanedNarration.startsWith("[旁白]") ||
            cleanedNarration.startsWith("（旁白）") ||
            cleanedNarration.startsWith("旁白：") ||
            cleanedNarration.startsWith("旁白:")
        ) {
            cleanedNarration
        } else {
            "【旁白】$cleanedNarration"
        }
    }

    private fun appendBgm(
        file: File,
        materialId: String,
        startUs: Long,
        durationUs: Long,
        materials: MutableList<JsonObject>,
        segments: MutableList<JsonObject>,
        episodeId: String? = null
    ) {
        // 无法探测的旧素材仍保留单段可编辑引用，不凭空猜测循环周期。
        val sourceUs = probeTimelineAudioDurationUs(file) ?: durationUs
        val loopCount = (durationUs - 1L) / sourceUs + 1L
        require(loopCount <= MAX_DRAFT_BGM_SEGMENTS - segments.size) {
            "配乐过短，循环片段超过 $MAX_DRAFT_BGM_SEGMENTS 个，请使用更长的配乐"
        }
        materials += buildJsonObject {
            put("id", materialId)
            put("type", "music")
            put("name", file.name)
            put("path", "media/${file.name}")
            put("duration", sourceUs)
            if (episodeId != null) put("episode_id", episodeId)
        }
        var elapsedUs = 0L
        repeat(loopCount.toInt()) { index ->
            val chunkUs = minOf(sourceUs, durationUs - elapsedUs)
            segments += buildTimelineSegment(
                segmentId = if (index == 0) "seg_$materialId" else "seg_${materialId}_loop_$index",
                materialId = materialId,
                startUs = startUs + elapsedUs,
                durationUs = chunkUs,
                includeSourceRange = true
            )
            elapsedUs += chunkUs
        }
    }

    private fun hasLeadingSpeakerPrefix(dialogue: String): Boolean {
        val firstLine = dialogue.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return false
        return LEADING_SPEAKER_PREFIX_REGEX.containsMatchIn(firstLine)
    }

    private fun appendBoundaryClip(
        clip: EpisodeBoundaryClip?,
        key: String,
        startUs: Long,
        mediaDir: File,
        width: Int,
        height: Int,
        materials: MutableList<JsonObject>,
        segments: MutableList<JsonObject>,
        exportedMediaNames: MutableSet<String>? = null
    ): Long {
        if (clip == null) return 0L
        val fileName = "boundary_$key.${sanitizeExtension(clip.file.extension, fallback = "mp4")}"
        check(copyFileSafely(clip.file, File(mediaDir, fileName))) { "无法复制片头或片尾素材 ${clip.file.name}" }
        exportedMediaNames?.add(fileName)
        val materialId = "boundary_vid_$key"
        val durationUs = clip.durationMs * 1000L
        materials += buildJsonObject {
            put("id", materialId)
            put("type", "video")
            put("material_name", fileName)
            put("path", "media/$fileName")
            put("duration", durationUs)
            put("width", width)
            put("height", height)
        }
        segments += buildTimelineSegment(
            segmentId = "boundary_seg_$key",
            materialId = materialId,
            startUs = startUs,
            durationUs = durationUs,
            includeSourceRange = true
        )
        return durationUs
    }

    private fun buildTimelineSegment(
        segmentId: String,
        materialId: String,
        startUs: Long,
        durationUs: Long,
        includeSourceRange: Boolean,
        sourceStartUs: Long = 0L,
        extraMaterialRefs: List<String> = emptyList(),
        volume: Double? = null
    ): JsonObject = buildJsonObject {
        put("id", segmentId)
        put("material_id", materialId)
        if (extraMaterialRefs.isNotEmpty()) {
            put("extra_material_refs", buildJsonArray { extraMaterialRefs.forEach { add(it) } })
        }
        if (volume != null && volume.isFinite()) {
            put("volume", volume.coerceIn(0.0, 2.0))
        }
        if (includeSourceRange) {
            put("source_timerange", buildJsonObject {
                put("start", sourceStartUs)
                put("duration", durationUs)
            })
        }
        put("target_timerange", buildJsonObject {
            put("start", startUs)
            put("duration", durationUs)
        })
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

    private fun formatRgbHex(argbColor: Long): String {
        val rgb = argbColor and 0xFFFFFFL
        return String.format(Locale.US, "#%06X", rgb)
    }

    private fun resolveExistingFile(vararg paths: String): File? {
        for (path in paths) {
            if (path.isBlank()) continue
            val candidate = File(path)
            if (candidate.exists() && candidate.isFile && candidate.canRead() && candidate.length() > 0L) {
                return candidate
            }
        }
        return null
    }

    private fun copyFileSafely(source: File, dest: File): Boolean {
        requireDeliveryMedia("剪映素材", source)
        val sameFile = runCatching { source.canonicalFile == dest.canonicalFile }.getOrDefault(false)
        if (sameFile) return true
        copyMediaFileAtomically(source, dest) {}
        check(dest.length() == source.length() && dest.length() > 0L) { "剪映素材复制不完整：${source.name}" }
        return true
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

    internal fun sanitizePathToken(raw: String, fallback: String): String {
        val cleaned = raw.trim()
            .replace("..", "_")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('.', '_')
            .take(64)
            .trim('.', '_')
        return cleaned.ifBlank { fallback }
    }

    private fun sanitizeExtension(rawExt: String, fallback: String): String {
        val cleaned = rawExt.trim().lowercase().replace(Regex("[^a-z0-9]"), "")
        return cleaned.ifBlank { fallback }
    }

    private fun resolveCanvasRatioLabel(aspectRatio: String): String = when (aspectRatio.trim()) {
        "1:1", "4:3", "3:4" -> aspectRatio.trim()
        else -> VideoAspectRatio.fromRatio(aspectRatio).ratio
    }

    internal fun resolveCanvasSize(aspectRatio: String): Pair<Int, Int> = when (aspectRatio.trim()) {
        "1:1" -> 1080 to 1080
        "4:3" -> 1440 to 1080
        "3:4" -> 1080 to 1440
        else -> when (VideoAspectRatio.fromRatio(aspectRatio)) {
            VideoAspectRatio.LANDSCAPE_16_9 -> 1920 to 1080
            VideoAspectRatio.CINEMA_21_9 -> 2560 to 1080
            VideoAspectRatio.PORTRAIT_9_16 -> 1080 to 1920
        }
    }

    companion object {
        private const val MAX_DRAFT_BGM_SEGMENTS = 10_000
        private val LEADING_SPEAKER_PREFIX_REGEX = Regex(
            "^(?!https?://)([\\u4E00-\\u9FA5A-Za-z][\\u4E00-\\u9FA5A-Za-z0-9_·•\\-\\s]{0,15})(?:[（(][^）)\\r\\n]{1,12}[）)])?[：:]"
        )
        private const val MIN_TRIM_DURATION_MS = 200L
        private const val MIN_SUBTITLE_PART_US = 450_000L
        private const val DEFAULT_TRANSITION_DURATION_US = 500_000L
        private const val MIN_TRANSITION_DURATION_US = 100_000L
    }
}
