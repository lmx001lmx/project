package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.ShotTake
import java.io.File
import java.io.IOException
import java.util.UUID

data class ComicMotionConflict(val episode: Episode, val shots: List<StoryboardShot>, val takes: List<ShotTake>)

/**
 * 纯 Kotlin 转换桥接器：将漫画章节 [ComicChapter] 映射为现有动态漫/视频管线的
 * [Episode] 与 [StoryboardShot] 列表，零数据库 Schema 变更（Room 保持 v5）。
 */
object ComicMotionBridge {

    private const val MIN_SHOT_DURATION_SEC = 3
    private const val MAX_SHOT_DURATION_SEC = 8
    private const val CHARS_PER_SECOND = 6

    /**
     * 将 [chapter] 转换为可供视频/I2V 动态漫管线直接消费的 [Episode] 与 [StoryboardShot] 列表。
     *
     * - 分镜格按 [ComicPanel.panelIndex] 升序排列。
     * - `visualPrompt` 保留镜头景别/角度并附加动态漫推镜描述。
     * - 非旁白/非拟声词气泡拼接为 `dialogue`；旁白气泡拼接为 `narration`；拟声词气泡映射为 `sfxCue`。
     * - 指定 [targetKeyframesDir] 时复制已就绪的原图。只生成预览模型时不绑定漫画源文件。
     * - 时长依据气泡文本字数估算并钳位到 `3..8` 秒。
     */
    fun buildMotionEpisodeAndShots(
        chapter: ComicChapter,
        projectId: String,
        episodeNumber: Int,
        defaultShotDurationSec: Int = 4,
        targetKeyframesDir: File? = null,
        allowStaleArtwork: Boolean = false,
        checkActive: () -> Unit = {}
    ): Pair<Episode, List<StoryboardShot>> {
        require(projectId.isNotBlank() && projectId == chapter.projectId && chapter.id.isNotBlank())
        val sortedPanels = chapter.panels.sortedBy { it.panelIndex }
        require(sortedPanels.distinctBy { it.id }.size == sortedPanels.size)
        val episodeId = "motion_${chapter.id}"
        val resolvedTitle = chapter.title.trim().ifEmpty { "第${episodeNumber}集 动态漫" }

        val copies = mutableListOf<File>()
        val shots = try {
            sortedPanels.mapIndexed { orderIndex, panel ->
                checkActive()
                val keyframe = if (targetKeyframesDir == null || panel.status != ComicPanelStatus.READY) "" else {
                    if (!allowStaleArtwork && panel.needsRedraw) {
                        throw IllegalStateException("第 ${panel.panelIndex + 1} 格描述已改但尚未重绘，请先重绘或确认沿用旧图后再转动态漫")
                    }
                    if (!panel.isUsable()) throw IOException("漫画分格无法转换：${panel.id}")
                    val source = File(panel.imagePath)
                    val extension = ComicExporter.imageExtension(source) ?: throw IOException("未知的漫画图片格式")
                    val target = File(targetKeyframesDir, "motion_${UUID.randomUUID()}.$extension")
                    copies += target
                    ComicExporter.writeFileAtomically(target) { output ->
                        source.inputStream().use { input ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                checkActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    if (!ComicExporter.isDecodableImage(target)) throw IOException("关键帧复制失败")
                    target.absolutePath
                }
                panelToShot(panel, orderIndex, episodeId, projectId, defaultShotDurationSec, keyframe)
            }
        } catch (error: Throwable) {
            copies.forEach { it.delete() }
            throw error
        }

        val synopsisLead = shots.firstNotNullOfOrNull { shot ->
            shot.narration.takeIf { it.isNotBlank() } ?: shot.dialogue.takeIf { it.isNotBlank() }
        }.orEmpty().take(80)

        val synopsis = buildString {
            append("由漫画章节《")
            append(resolvedTitle)
            append("》（")
            append(chapter.artStyle.label)
            append("，共 ")
            append(shots.size)
            append(" 镜）转换的动态漫分集")
            if (synopsisLead.isNotEmpty()) {
                append("：")
                append(synopsisLead)
            }
        }

        val episode = Episode(
            id = episodeId,
            projectId = projectId,
            episodeNumber = episodeNumber,
            title = resolvedTitle,
            synopsis = "$synopsis\n[sourceComicChapterId=${chapter.id}]",
            bgmStyle = "动态漫燃向",
            burnSubtitles = true
        )

        return episode to shots
    }

    internal fun buildMotionVisualPrompt(panel: ComicPanel): String {
        val camera = panel.cameraAngle.trim().ifEmpty { "medium shot" }
        val visual = panel.visualPrompt.trim()
        return "${camera}，轻微推镜动态漫镜头：${visual}"
    }

    internal fun extractDialogue(bubbles: List<ComicSpeechBubble>): String =
        bubbles
            .filter {
                it.type == ComicBubbleType.SPEECH ||
                    it.type == ComicBubbleType.SHOUT ||
                    it.type == ComicBubbleType.THOUGHT ||
                    it.type == ComicBubbleType.WHISPER
            }
            .mapNotNull { bubble ->
                val text = bubble.text.trim()
                if (text.isEmpty()) {
                    null
                } else {
                    val speaker = bubble.speaker.trim()
                    if (speaker.isNotEmpty()) "${speaker}：${text}" else text
                }
            }
            .joinToString(separator = "\n")

    internal fun extractNarration(bubbles: List<ComicSpeechBubble>): String =
        bubbles
            .filter { it.type == ComicBubbleType.NARRATION }
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(separator = "\n")

    internal fun extractSfxCue(bubbles: List<ComicSpeechBubble>): String =
        bubbles
            .filter { it.type == ComicBubbleType.SFX }
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(separator = " / ")

    internal fun estimateShotDurationSeconds(
        panel: ComicPanel,
        defaultShotDurationSec: Int = 4
    ): Int {
        val spokenChars = panel.bubbles
            .filter { it.type != ComicBubbleType.SFX }
            .sumOf { it.text.trim().length }

        if (spokenChars == 0) {
            return defaultShotDurationSec.coerceIn(MIN_SHOT_DURATION_SEC, MAX_SHOT_DURATION_SEC)
        }

        val estimated = 2 + (spokenChars + CHARS_PER_SECOND - 1) / CHARS_PER_SECOND
        return estimated.coerceIn(MIN_SHOT_DURATION_SEC, MAX_SHOT_DURATION_SEC)
    }

    private fun panelToShot(
        panel: ComicPanel,
        orderIndex: Int,
        episodeId: String,
        projectId: String,
        defaultShotDurationSec: Int,
        readyKeyframePath: String
    ): StoryboardShot {
        return StoryboardShot(
            id = "${episodeId}_${panel.id}",
            episodeId = episodeId,
            projectId = projectId,
            shotIndex = orderIndex + 1,
            scale = inferShotScale(panel.cameraAngle),
            cameraMovement = CameraMovement.PUSH_IN,
            visualPrompt = buildMotionVisualPrompt(panel),
            dialogue = extractDialogue(panel.bubbles),
            emotionMood = inferEmotionMood(panel.bubbles),
            durationSeconds = estimateShotDurationSeconds(panel, defaultShotDurationSec),
            status = ShotStatus.DRAFT,
            keyframeLocalPath = readyKeyframePath,
            sfxCue = extractSfxCue(panel.bubbles),
            narration = extractNarration(panel.bubbles)
        )
    }

    private fun inferShotScale(cameraAngle: String): ShotScale {
        val normalized = cameraAngle.trim().lowercase()
        return when {
            normalized.contains("extreme close") || normalized.contains("ecu") || normalized.contains("大特写") ->
                ShotScale.ECU
            normalized.contains("close") || normalized.contains("特写") ->
                ShotScale.CU
            normalized.contains("over the shoulder") || normalized.contains("ots") || normalized.contains("过肩") ->
                ShotScale.OTS
            normalized.contains("wide") || normalized.contains("long") || normalized.contains("全景") || normalized.contains("远景") ->
                ShotScale.WS
            else -> ShotScale.MS
        }
    }

    private fun inferEmotionMood(bubbles: List<ComicSpeechBubble>): String =
        when {
            bubbles.any { it.type == ComicBubbleType.SHOUT } -> "激烈冲突"
            bubbles.any { it.type == ComicBubbleType.THOUGHT } -> "内心独白"
            bubbles.any { it.type == ComicBubbleType.NARRATION } -> "沉浸叙事"
            else -> "紧张悬念"
        }
}
