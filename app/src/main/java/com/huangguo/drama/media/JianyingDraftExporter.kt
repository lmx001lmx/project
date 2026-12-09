package com.huangguo.drama.media

import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

class JianyingDraftExporter {

    private val prettyJson = Json { prettyPrint = true }

    fun exportDraftBundle(
        project: DramaProject,
        episode: Episode,
        shots: List<StoryboardShot>,
        outputDir: File
    ): File {
        val safeEpisodeId = sanitizePathToken(episode.id, fallback = "episode")
        val draftDir = File(outputDir, "jianying_$safeEpisodeId").apply { mkdirs() }
        val mediaDir = File(draftDir, "media").apply { mkdirs() }

        val orderedShots = shots.sortedBy { it.shotIndex }
        val draftId = UUID.randomUUID().toString().uppercase()
        val draftName = "${project.title}_第${episode.episodeNumber}集_${episode.title}"
        val nowUs = System.currentTimeMillis() * 1000L
        val (canvasWidth, canvasHeight) = resolveCanvasSize(project.aspectRatio)

        val videoMaterials = mutableListOf<JsonObject>()
        val audioMaterials = mutableListOf<JsonObject>()
        val textMaterials = mutableListOf<JsonObject>()

        val videoSegments = mutableListOf<JsonObject>()
        val audioSegments = mutableListOf<JsonObject>()
        val textSegments = mutableListOf<JsonObject>()

        val exportedMediaNames = mutableSetOf<String>()
        val usedShotKeys = mutableSetOf<String>()
        var timelineCursorUs = 0L

        orderedShots.forEachIndexed { index, shot ->
            val baseShotKey = sanitizePathToken(shot.id, fallback = "shot_${index + 1}")
            val uniqueShotKey = if (usedShotKeys.add(baseShotKey)) {
                baseShotKey
            } else {
                "${baseShotKey}_${index + 1}".also { usedShotKeys.add(it) }
            }

            val shotDurationMs = maxOf(
                shot.durationSeconds.coerceAtLeast(1).toLong() * 1000L,
                shot.audioDurationMs.coerceAtLeast(0L)
            )
            val shotDurationUs = shotDurationMs * 1000L
            val segmentStartUs = timelineCursorUs

            val sourceVideo = resolveExistingFile(shot.lipSyncedVideoPath, shot.localVideoPath)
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
                        put("duration", shotDurationUs)
                        put("width", canvasWidth)
                        put("height", canvasHeight)
                    }
                    videoSegments += buildTimelineSegment(
                        segmentId = "seg_vid_$uniqueShotKey",
                        materialId = videoMaterialId,
                        startUs = segmentStartUs,
                        durationUs = shotDurationUs,
                        includeSourceRange = true
                    )
                }
            }

            val sourceAudio = resolveExistingFile(shot.localAudioPath)
            if (sourceAudio != null) {
                val audioExt = sanitizeExtension(sourceAudio.extension, fallback = "mp3")
                val audioFileName = "audio_${index + 1}_$uniqueShotKey.$audioExt"
                val destAudio = File(mediaDir, audioFileName)
                if (copyFileSafely(sourceAudio, destAudio)) {
                    exportedMediaNames += audioFileName
                    val audioDurationUs = if (shot.audioDurationMs > 0L) {
                        shot.audioDurationMs * 1000L
                    } else {
                        shotDurationUs
                    }
                    val audioMaterialId = "aud_$uniqueShotKey"
                    audioMaterials += buildJsonObject {
                        put("id", audioMaterialId)
                        put("type", "extract_music")
                        put("name", audioFileName)
                        put("path", "media/$audioFileName")
                        put("duration", audioDurationUs)
                    }
                    audioSegments += buildTimelineSegment(
                        segmentId = "seg_aud_$uniqueShotKey",
                        materialId = audioMaterialId,
                        startUs = segmentStartUs,
                        durationUs = audioDurationUs.coerceAtMost(shotDurationUs),
                        includeSourceRange = true
                    )
                }
            }

            if (shot.dialogue.isNotBlank()) {
                val textMaterialId = "txt_$uniqueShotKey"
                textMaterials += buildJsonObject {
                    put("id", textMaterialId)
                    put("type", "subtitle")
                    put("content", shot.dialogue.trim())
                    put("font_size", 8.0)
                    put("text_color", "#FFD54F")
                    put("background_color", "#000000")
                    put("background_alpha", 0.72)
                }
                textSegments += buildTimelineSegment(
                    segmentId = "seg_txt_$uniqueShotKey",
                    materialId = textMaterialId,
                    startUs = segmentStartUs,
                    durationUs = shotDurationUs,
                    includeSourceRange = false
                )
            }

            timelineCursorUs += shotDurationUs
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
                put("ratio", project.aspectRatio.ifBlank { "9:16" })
            })
            put("materials", buildJsonObject {
                put("videos", buildJsonArray { videoMaterials.forEach { add(it) } })
                put("audios", buildJsonArray { audioMaterials.forEach { add(it) } })
                put("texts", buildJsonArray { textMaterials.forEach { add(it) } })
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
            })
        }

        val draftMetaInfo = buildJsonObject {
            put("draft_id", draftId)
            put("draft_name", draftName)
            put("draft_root_path", draftDir.absolutePath)
            put("draft_fold_path", draftDir.absolutePath)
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

    private fun buildTimelineSegment(
        segmentId: String,
        materialId: String,
        startUs: Long,
        durationUs: Long,
        includeSourceRange: Boolean
    ): JsonObject = buildJsonObject {
        put("id", segmentId)
        put("material_id", materialId)
        if (includeSourceRange) {
            put("source_timerange", buildJsonObject {
                put("start", 0L)
                put("duration", durationUs)
            })
        }
        put("target_timerange", buildJsonObject {
            put("start", startUs)
            put("duration", durationUs)
        })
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
        val sameFile = runCatching { source.canonicalFile == dest.canonicalFile }.getOrDefault(false)
        if (sameFile) return true
        return try {
            source.copyTo(dest, overwrite = true)
            dest.exists() && dest.length() > 0L
        } catch (_: Exception) {
            runCatching { if (dest.exists()) dest.delete() }
            false
        }
    }

    private fun writeTextAtomically(target: File, content: String) {
        val tempFile = File(target.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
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
        return cleaned.ifBlank { fallback }
    }

    private fun sanitizeExtension(rawExt: String, fallback: String): String {
        val cleaned = rawExt.trim().lowercase().replace(Regex("[^a-z0-9]"), "")
        return cleaned.ifBlank { fallback }
    }

    internal fun resolveCanvasSize(aspectRatio: String): Pair<Int, Int> = when (aspectRatio.trim()) {
        "16:9" -> 1920 to 1080
        "1:1" -> 1080 to 1080
        "4:3" -> 1440 to 1080
        "3:4" -> 1080 to 1440
        else -> 1080 to 1920
    }
}
