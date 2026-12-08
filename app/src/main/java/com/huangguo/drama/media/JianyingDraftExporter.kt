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
        val draftDir = File(outputDir, "jianying_${episode.id}").apply { mkdirs() }
        val mediaDir = File(draftDir, "media").apply { mkdirs() }

        val orderedShots = shots.sortedBy { it.shotIndex }
        val draftId = UUID.randomUUID().toString().uppercase()
        val draftName = "${project.title}_第${episode.episodeNumber}集_${episode.title}"
        val nowUs = System.currentTimeMillis() * 1000L

        val videoMaterials = mutableListOf<JsonObject>()
        val audioMaterials = mutableListOf<JsonObject>()
        val textMaterials = mutableListOf<JsonObject>()

        val videoSegments = mutableListOf<JsonObject>()
        val audioSegments = mutableListOf<JsonObject>()
        val textSegments = mutableListOf<JsonObject>()

        var timelineCursorUs = 0L

        orderedShots.forEachIndexed { index, shot ->
            val shotDurationMs = maxOf(
                shot.durationSeconds.coerceAtLeast(1) * 1000L,
                shot.audioDurationMs
            )
            val shotDurationUs = shotDurationMs * 1000L
            val segmentStartUs = timelineCursorUs

            val sourceVideo = resolveExistingFile(shot.lipSyncedVideoPath, shot.localVideoPath)
            val videoFileName = "shot_${index + 1}_${shot.id}.${sourceVideo?.extension?.ifBlank { "mp4" } ?: "mp4"}"
            val exportedVideoPath = if (sourceVideo != null) {
                val dest = File(mediaDir, videoFileName)
                sourceVideo.copyTo(dest, overwrite = true)
                "media/$videoFileName"
            } else {
                ""
            }

            val videoMaterialId = "vid_${shot.id}"
            videoMaterials += buildJsonObject {
                put("id", videoMaterialId)
                put("type", "video")
                put("material_name", videoFileName)
                put("path", exportedVideoPath)
                put("duration", shotDurationUs)
                put("width", 1080)
                put("height", 1920)
            }
            videoSegments += buildTimelineSegment(
                segmentId = "seg_vid_${shot.id}",
                materialId = videoMaterialId,
                startUs = segmentStartUs,
                durationUs = shotDurationUs,
                includeSourceRange = true
            )

            val sourceAudio = resolveExistingFile(shot.localAudioPath)
            if (sourceAudio != null) {
                val audioExt = sourceAudio.extension.ifBlank { "mp3" }
                val audioFileName = "audio_${index + 1}_${shot.id}.$audioExt"
                val destAudio = File(mediaDir, audioFileName)
                sourceAudio.copyTo(destAudio, overwrite = true)

                val audioDurationUs = if (shot.audioDurationMs > 0L) {
                    shot.audioDurationMs * 1000L
                } else {
                    shotDurationUs
                }
                val audioMaterialId = "aud_${shot.id}"
                audioMaterials += buildJsonObject {
                    put("id", audioMaterialId)
                    put("type", "extract_music")
                    put("name", audioFileName)
                    put("path", "media/$audioFileName")
                    put("duration", audioDurationUs)
                }
                audioSegments += buildTimelineSegment(
                    segmentId = "seg_aud_${shot.id}",
                    materialId = audioMaterialId,
                    startUs = segmentStartUs,
                    durationUs = audioDurationUs.coerceAtMost(shotDurationUs),
                    includeSourceRange = true
                )
            }

            if (shot.dialogue.isNotBlank()) {
                val textMaterialId = "txt_${shot.id}"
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
                    segmentId = "seg_txt_${shot.id}",
                    materialId = textMaterialId,
                    startUs = segmentStartUs,
                    durationUs = shotDurationUs,
                    includeSourceRange = false
                )
            }

            timelineCursorUs += shotDurationUs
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
                put("width", 1080)
                put("height", 1920)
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

        File(draftDir, "draft_content.json").writeText(
            prettyJson.encodeToString(JsonObject.serializer(), draftContent),
            Charsets.UTF_8
        )
        File(draftDir, "draft_meta_info.json").writeText(
            prettyJson.encodeToString(JsonObject.serializer(), draftMetaInfo),
            Charsets.UTF_8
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
            if (candidate.exists() && candidate.length() > 0L) {
                return candidate
            }
        }
        return null
    }
}
