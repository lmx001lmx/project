package com.huangguo.drama.data

import com.huangguo.drama.domain.model.NormalizedMaskBox

import android.net.Uri
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.copyBounded
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.IMAGE_LIMIT
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Explicit generation mode for a storyboard shot; text-to-image and image-to-image never share prompts. */
@Serializable
enum class ShotImageMode(val label: String) {
    TEXT_TO_IMAGE("文生图"),
    IMAGE_TO_IMAGE("图生图")
}

/** Lightweight, UI-safe projection of a shot's active image mode and inputs. */
data class ShotImageSummary(
    val mode: ShotImageMode,
    val profileId: String,
    val manualReferenceCount: Int,
    val includeAutomatic: Boolean,
    val hasCustomPrompt: Boolean,
    val customPromptPreview: String = "",
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
    val lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
    val twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
    val wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
    val bubbleStyle: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
    val bubblePlacement: WebtoonBubblePlacement = WebtoonBubblePlacement.BOTTOM,
    val sfxText: String = "",
    val denoiseStrength: Float? = null,
    val chainPreviousKeyframe: Boolean = false,
    val extraBubbles: List<WebtoonExtraBubble> = emptyList(),
    val seed: Long? = null,
    val aspectRatioOverride: String = "",
    val keyframeHistory: List<String> = emptyList(),
    val dominantCharacterId: String = "",
    val spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
    val characterWardrobeStates: Map<String, WardrobeDishevelment> = emptyMap(),
    val negativePreset: ToptoonNegativePreset = ToptoonNegativePreset.NONE,
    val povMode: ShotPovMode = ShotPovMode.NONE,
    val innerMonologue: String = "",
    val sfxStylePreset: WebtoonSfxStylePreset = WebtoonSfxStylePreset.AUTO,
    val primaryBubbleFontScale: Float = 1.0f,
    val primaryBubbleTailDirection: WebtoonBubbleTailDirection = WebtoonBubbleTailDirection.AUTO,
    val microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
    val heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
    val detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
    val triadLayering: TriadSceneLayering = TriadSceneLayering.NONE,
    val gutterTransition: WebtoonGutterTransition = WebtoonGutterTransition.DEFAULT,
    val gutterHeightMultiplier: Float = 1.0f,
    val compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
    val insetFocusPrompt: String = "",
    val secondaryImagePath: String = "",
    val sceneAnchorOverride: String = "",
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val poseTemplateTag: String = ""
)

/**
 * Null follows the compiler; an explicitly cleared negative prompt stays empty.
 * Image-to-image keeps `prompt`/`negativePrompt` for compatibility with existing manifests.
 * Text-to-image stores independent overrides in `textPrompt`/`textNegativePrompt`.
 */
@Serializable
data class ShotImageSettings(
    val prompt: String? = null,
    val negativePrompt: String? = null,
    val references: List<String> = emptyList(),
    // Keep explicit opt-outs in existing manifests and paid task identities.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val includeAutomatic: Boolean = false,
    // Empty follows the default image slot. Never persist a connection or credentials here.
    val profileId: String = "",
    // Null preserves legacy manifests: infer I2I only when references or automatic refs are enabled.
    val mode: ShotImageMode? = null,
    val textPrompt: String? = null,
    val textNegativePrompt: String? = null,
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
    val lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
    val twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
    val wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
    val bubbleStyle: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
    val bubblePlacement: WebtoonBubblePlacement = WebtoonBubblePlacement.BOTTOM,
    val sfxText: String = "",
    val denoiseStrength: Float? = null,
    val chainPreviousKeyframe: Boolean = false,
    val extraBubbles: List<WebtoonExtraBubble> = emptyList(),
    val loraOverrides: List<ShotLoraOverride> = emptyList(),
    val controlNetOverride: ShotControlNetOverride? = null,
    val seed: Long? = null,
    val aspectRatioOverride: String = "",
    val keyframeHistory: List<String> = emptyList(),
    val dominantCharacterId: String = "",
    val spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
    val characterWardrobeStates: Map<String, WardrobeDishevelment> = emptyMap(),
    val negativePreset: ToptoonNegativePreset = ToptoonNegativePreset.NONE,
    val povMode: ShotPovMode = ShotPovMode.NONE,
    val innerMonologue: String = "",
    val sfxStylePreset: WebtoonSfxStylePreset = WebtoonSfxStylePreset.AUTO,
    val sfxRotationOverride: Float? = null,
    val sfxFontScale: Float = 1.0f,
    val primaryBubbleFontScale: Float = 1.0f,
    val primaryBubbleTailDirection: WebtoonBubbleTailDirection = WebtoonBubbleTailDirection.AUTO,
    val microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
    val heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
    val detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
    val triadLayering: TriadSceneLayering = TriadSceneLayering.NONE,
    val gutterTransition: WebtoonGutterTransition = WebtoonGutterTransition.DEFAULT,
    val gutterHeightMultiplier: Float = 1.0f,
    val compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
    val insetFocusPrompt: String = "",
    val secondaryImagePath: String = "",
    val sceneAnchorOverride: String = "",
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val poseTemplateTag: String = ""
) {
    /**
     * 计算本镜最终生图画幅比例：支持跟随项目、显式指定比例，或按条漫格高节奏自动切换。
     */
    fun effectiveAspectRatio(projectAspectRatio: String): String {
        val raw = aspectRatioOverride.trim()
        return when {
            raw == ASPECT_RATIO_AUTO_BY_RHYTHM -> when (panelRhythm) {
                WebtoonPanelRhythm.COMPACT_BEAT -> "4:3"
                WebtoonPanelRhythm.STANDARD -> projectAspectRatio.ifBlank { "3:4" }
                WebtoonPanelRhythm.LONG_EMOTION -> "9:16"
                WebtoonPanelRhythm.FULL_BLEED_HERO -> "9:16"
            }
            raw.isNotEmpty() -> raw
            else -> projectAspectRatio
        }
    }

    companion object {
        const val ASPECT_RATIO_AUTO_BY_RHYTHM = "AUTO_BY_RHYTHM"
        const val MAX_KEYFRAME_HISTORY = 8

        fun appendKeyframeHistory(
            existingHistory: List<String>,
            previousPath: String
        ): List<String> {
            val clean = previousPath.trim()
            if (clean.isEmpty()) return existingHistory.take(MAX_KEYFRAME_HISTORY)
            return (listOf(clean) + existingHistory.filter { it.isNotBlank() && it != clean })
                .take(MAX_KEYFRAME_HISTORY)
        }
    }
    val effectiveMode: ShotImageMode
        get() = mode ?: if (references.isNotEmpty() || includeAutomatic) {
            ShotImageMode.IMAGE_TO_IMAGE
        } else {
            ShotImageMode.TEXT_TO_IMAGE
        }

    fun activePromptOverride(forMode: ShotImageMode = effectiveMode): String? =
        if (forMode == ShotImageMode.IMAGE_TO_IMAGE) prompt else textPrompt

    fun activeNegativeOverride(forMode: ShotImageMode = effectiveMode): String? =
        if (forMode == ShotImageMode.IMAGE_TO_IMAGE) negativePrompt else textNegativePrompt

    fun withPromptOverride(forMode: ShotImageMode, value: String?): ShotImageSettings =
        if (forMode == ShotImageMode.IMAGE_TO_IMAGE) copy(prompt = value) else copy(textPrompt = value)

    fun withNegativeOverride(forMode: ShotImageMode, value: String?): ShotImageSettings =
        if (forMode == ShotImageMode.IMAGE_TO_IMAGE) copy(negativePrompt = value) else copy(textNegativePrompt = value)

    internal fun validate(limit: Int) {
        require(prompt == null || prompt.isNotBlank()) { "图生图最终提示词不能为空" }
        require(textPrompt == null || textPrompt.isNotBlank()) { "文生图最终提示词不能为空" }
        require(references.distinct().size == references.size) { "请移除重复参考图" }
        if (effectiveMode == ShotImageMode.IMAGE_TO_IMAGE) {
            require(references.size <= limit) { "本镜有 ${references.size} 张手选图，当前模型上限 $limit 张，请调整后再生成" }
        }
    }

    internal fun validateStoredReferences(limit: Int) {
        validate(limit)
        if (effectiveMode != ShotImageMode.IMAGE_TO_IMAGE) return
        references.forEachIndexed { index, path ->
            check(ComicExporter.isDecodableImage(File(path))) { "手选参考图 ${index + 1} 缺失或损坏，请移除后重新选择" }
        }
    }

    internal fun selectReferences(automatic: List<String>, limit: Int): List<String> {
        validate(limit)
        if (effectiveMode == ShotImageMode.TEXT_TO_IMAGE) return emptyList()
        references.forEachIndexed { index, path ->
            check(ComicExporter.isDecodableImage(File(path))) { "手选参考图 ${index + 1} 缺失或损坏，请移除后重新选择" }
        }
        val autoPool = when {
            includeAutomatic -> automatic
            chainPreviousKeyframe -> automatic.take(1)
            else -> emptyList()
        }
        val selected = (references + autoPool).distinct().take(limit)
        check(selected.isNotEmpty()) {
            if (limit <= 0) "当前模型参考图上限为 0，无法图生图；请切换支持参考图的模型或改用文生图"
            else "图生图模式至少需要 1 张参考图，请添加参考图、开启自动补图，或切回文生图"
        }
        return selected
    }
}

private fun directoryKey(id: String) = UUID.nameUUIDFromBytes(id.toByteArray()).toString()
private fun DramaRepository.imageSettingsDir(projectId: String) =
    File(sidecarRootDir, "shot_image_inputs/${directoryKey(projectId)}")
private fun DramaRepository.imageSettingsDir(shot: StoryboardShot) =
    File(imageSettingsDir(shot.projectId), directoryKey(shot.id))

internal fun DramaRepository.deleteShotImageInputs(projectId: String, ids: List<String>, wholeProject: Boolean) {
    val root = imageSettingsDir(projectId)
    val dirs = if (wholeProject) listOf(root) else ids.map { File(root, directoryKey(it)) }
    for (dir in dirs) check(!dir.exists() || dir.deleteRecursively()) { "分镜参考图清理失败" }
}

private val referenceName = Regex("""[0-9a-f-]{36}\.(png|jpg|webp)""")

internal fun DramaRepository.readShotImageSettings(shot: StoryboardShot): ShotImageSettings {
    val dir = imageSettingsDir(shot)
    val manifest = File(dir, "settings.json")
    if (!manifest.exists()) return ShotImageSettings()
    // Never interpret a missing/corrupt paid input as a request to generate without references.
    val stored = Json.decodeFromString<ShotImageSettings>(manifest.readText())
    return stored.copy(references = stored.references.map { name ->
        require(referenceName.matches(name)) { "分镜参考图记录无效" }
        File(dir, name).absolutePath
    })
}

internal suspend fun <T> DramaRepository.withShotImageAction(shotId: String, block: suspend () -> T): Result<T> =
    runSuspendCatching {
        check(activeShotImageActions.add(shotId)) { "本镜正在保存或生图，请稍后再试" }
        try { block() } finally { activeShotImageActions.remove(shotId) }
    }

private suspend fun DramaRepository.importShotReference(shot: StoryboardShot, source: String, dir: File): File {
    dir.mkdirs()
    val temp = File.createTempFile(".import-", ".tmp", dir)
    try {
        val isEpisodeKeyframe = source.isNotBlank() && (
            source == shot.keyframeLocalPath ||
                dao.getEpisodeShots(shot.episodeId).any { it.keyframeLocalPath == source }
        )
        val input = when {
            isEpisodeKeyframe -> resolveExistingLocalFile(source)?.inputStream()
            source.startsWith("content://") -> appContext?.contentResolver?.openInputStream(Uri.parse(source))
            else -> null
        } ?: error("无法读取参考图，请重新选择")
        input.use { stream -> temp.outputStream().use { copyBounded(stream, it, IMAGE_LIMIT) } }
        val ext = ComicExporter.imageExtension(temp)
        require(ext != null && ComicExporter.isDecodableImage(temp)) { "参考图无效，请选择 PNG、JPEG 或 WebP 图片" }
        val file = File(dir, "${UUID.randomUUID()}.$ext")
        replaceFileAtomically(temp, file)
        return file
    } finally {
        temp.delete()
    }
}

/** Stage private copies first. Publish the new list only after the shot and its lock are rechecked. */
internal suspend fun DramaRepository.saveShotImageInputs(
    shot: StoryboardShot, previous: ShotImageSettings, edited: ShotImageSettings, limit: Int
) = withContext(Dispatchers.IO) {
    edited.validate(limit)
    val dir = imageSettingsDir(shot)
    val created = mutableListOf<File>()
    var committed = false
    try {
        val files = edited.references.map { source ->
            if (source in previous.references) File(source)
            else importShotReference(shot, source, dir).also(created::add)
        }
        val saved = edited.copy(references = files.map { it.absolutePath })
        saved.validateStoredReferences(limit)
        commitShotImageSettings(shot, previous, saved) { committed = true }
        (previous.references - saved.references.toSet()).forEach { File(it).delete() }
    } finally {
        if (!committed) created.forEach { it.delete() }
    }
}

suspend fun DramaRepository.saveShotImageSettings(
    preview: CompiledPromptPreview, edited: ShotImageSettings
): Result<Unit> = withShotImageAction(preview.shot.id) {
    val shot = preview.shot
    requireShotEditable(shot)
    require(edited.profileId == preview.settings.profileId) { "请在分镜卡片中切换模型" }
    val config = configStore.imageConfigForShot(edited.profileId)
    check(config.modelName == preview.modelName && config.effectiveReferenceLimit() == preview.referenceLimit &&
        config.usesLocalAssetUpload() == preview.directUpload && config.providerType == preview.providerType) { "绘图模型已变化，请重新打开编辑器" }
    saveShotImageInputs(shot, preview.settings, edited, preview.referenceLimit)
}

internal suspend fun DramaRepository.commitShotImageSettings(
    shot: StoryboardShot, previous: ShotImageSettings, saved: ShotImageSettings, onCommit: () -> Unit = {}
) = lockedShotsMutex.withLock {
    runInRoomTransaction {
        check(dao.getShot(shot.id)?.toDomain() == shot) { "分镜已变化，请重新打开编辑器" }
        requireShotEditable(shot)
        check(readShotImageSettings(shot) == previous) { "本镜生图设置已更新，请重新打开编辑器" }
        if (saved != previous) writeShotImageSettings(shot, saved)
        onCommit()
    }
}

internal fun DramaRepository.writeShotImageSettings(shot: StoryboardShot, settings: ShotImageSettings) {
    val stored = settings.copy(references = settings.references.map { File(it).name })
    atomicWriteText(File(imageSettingsDir(shot), "settings.json"), Json.encodeToString(stored))
}

/**
 * 将分镜关键帧一键回退/切换为历史版本，同时把当前成图压入历史栈顶，避免误操作丢失。
 */
suspend fun DramaRepository.restoreShotKeyframeVersion(
    shotId: String,
    historyPath: String
): Result<StoryboardShot> = withShotImageAction(shotId) {
    val targetPath = historyPath.trim()
    require(targetPath.isNotEmpty()) { "历史版本路径为空" }
    val targetFile = resolveExistingLocalFile(targetPath) ?: error("历史成图文件已不存在，无法回退")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    requireShotEditable(shot)
    val currentSettings = readShotImageSettings(shot)
    val currentPath = shot.keyframeLocalPath.trim()
    val updatedHistory = if (currentPath.isNotEmpty() && currentPath != targetFile.absolutePath) {
        ShotImageSettings.appendKeyframeHistory(
            currentSettings.keyframeHistory.filterNot { it == targetFile.absolutePath },
            currentPath
        )
    } else {
        currentSettings.keyframeHistory.filterNot { it == targetFile.absolutePath }
    }
    val updatedShot = shot.copy(
        keyframeLocalPath = targetFile.absolutePath,
        status = com.huangguo.drama.domain.model.ShotStatus.COMPLETED,
        progressPercent = 100,
        errorMessage = "",
        updatedAt = System.currentTimeMillis()
    )
    runInRoomTransaction {
        writeShotImageSettings(shot, currentSettings.copy(keyframeHistory = updatedHistory))
        dao.invalidateEpisodeExport(shot.episodeId)
        dao.upsertShot(updatedShot.toEntity())
    }
    updatedShot
}

suspend fun DramaRepository.shotImageProfileId(shot: StoryboardShot): String =
    withContext(Dispatchers.IO) { readShotImageSettings(shot).profileId }

suspend fun DramaRepository.shotImageSummary(shot: StoryboardShot): ShotImageSummary =
    withContext(Dispatchers.IO) {
        val settings = readShotImageSettings(shot)
        val mode = settings.effectiveMode
        val activePrompt = settings.activePromptOverride(mode)
        ShotImageSummary(
            mode = mode,
            profileId = settings.profileId,
            manualReferenceCount = settings.references.size,
            includeAutomatic = mode == ShotImageMode.IMAGE_TO_IMAGE && settings.includeAutomatic,
            hasCustomPrompt = activePrompt != null,
            customPromptPreview = activePrompt.orEmpty(),
            cameraAngle = settings.cameraAngle,
            panelRhythm = settings.panelRhythm,
            lightingPreset = settings.lightingPreset,
            twoShotStaging = settings.twoShotStaging,
            wardrobeState = settings.wardrobeState,
            bubbleStyle = settings.bubbleStyle,
            bubblePlacement = settings.bubblePlacement,
            sfxText = settings.sfxText,
            denoiseStrength = settings.denoiseStrength,
            chainPreviousKeyframe = settings.chainPreviousKeyframe,
            extraBubbles = settings.extraBubbles,
            seed = settings.seed,
            aspectRatioOverride = settings.aspectRatioOverride,
            keyframeHistory = settings.keyframeHistory,
            dominantCharacterId = settings.dominantCharacterId,
            spatialAnchor = settings.spatialAnchor,
            characterWardrobeStates = settings.characterWardrobeStates,
            negativePreset = settings.negativePreset,
            povMode = settings.povMode,
            innerMonologue = settings.innerMonologue,
            sfxStylePreset = settings.sfxStylePreset,
            primaryBubbleFontScale = settings.primaryBubbleFontScale,
            primaryBubbleTailDirection = settings.primaryBubbleTailDirection,
            microExpression = settings.microExpression,
            heightContrast = settings.heightContrast,
            detailInsertFocus = settings.detailInsertFocus,
            triadLayering = settings.triadLayering,
            gutterTransition = settings.gutterTransition,
            gutterHeightMultiplier = settings.gutterHeightMultiplier,
            compositeLayout = settings.compositeLayout,
            insetFocusPrompt = settings.insetFocusPrompt,
            secondaryImagePath = settings.secondaryImagePath,
            sceneAnchorOverride = settings.sceneAnchorOverride,
            actionBeat = settings.actionBeat,
            eyeLine = settings.eyeLine,
            poseTemplateTag = settings.poseTemplateTag
        )
    }

suspend fun DramaRepository.loadChapterDirectionSettings(episodeId: String): Map<String, ShotImageSettings> =
    withContext(Dispatchers.IO) {
        dao.getEpisodeShots(episodeId).map { it.toDomain() }.associate { it.id to readShotImageSettings(it) }
    }

suspend fun DramaRepository.autoOptimizeChapterWebtoonRhythm(
    episodeId: String,
    expectedIds: Set<String>,
    expectedLocked: Set<String>
): Result<String> = runSuspendCatching {
    val shots = withContext(Dispatchers.IO) {
        dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    }
    val currentMap = withContext(Dispatchers.IO) {
        shots.associate { it.id to readShotImageSettings(it) }
    }
    val patches = WebtoonRhythmAuditor.buildAutoOptimizePatches(
        shots = shots.filterNot { it.id in expectedLocked },
        settingsByShotId = currentMap
    )
    if (patches.isEmpty()) {
        return@runSuspendCatching "本章条漫节奏已较均衡，无需自动破局"
    }
    val patchedCount = withContext(Dispatchers.IO) {
        var count = 0
        for (shot in shots) {
            if (shot.id in expectedLocked) continue
            val target = patches[shot.id] ?: continue
            val prev = readShotImageSettings(shot)
            if (prev != target) {
                commitShotImageSettings(shot, prev, target)
                count++
            }
        }
        count
    }
    "已为本章 $patchedCount 个单调连拍分镜自动破局（插入局部特写/俯仰机位/情绪长格）"
}

suspend fun DramaRepository.chapterImageModes(episodeId: String): Map<String, ShotImageMode> =
    withContext(Dispatchers.IO) {
        dao.getEpisodeShots(episodeId).map { it.toDomain() }.associate { it.id to readShotImageSettings(it).effectiveMode }
    }

/** Switching mode never drops either mode's prompt or references, and never submits a paid request. */
suspend fun DramaRepository.selectShotImageMode(shot: StoryboardShot, mode: ShotImageMode): Result<String> =
    withShotImageAction(shot.id) {
        withContext(Dispatchers.IO) {
            val previous = readShotImageSettings(shot)
            val updated = previous.copy(mode = mode)
            commitShotImageSettings(shot, previous, updated)
            when (mode) {
                ShotImageMode.TEXT_TO_IMAGE -> "镜 #${shot.shotIndex} 已切为文生图（不发送参考图，保留图生图草稿）"
                ShotImageMode.IMAGE_TO_IMAGE -> {
                    val hasRefs = updated.references.isNotEmpty() || updated.includeAutomatic
                    if (hasRefs) "镜 #${shot.shotIndex} 已切为图生图"
                    else "镜 #${shot.shotIndex} 已切为图生图，请添加参考图或开启自动补图后再生成"
                }
            }
        }
    }

/** Updates per-shot camera angle, webtoon panel rhythm, and Toptoon lighting preset without touching prompts or references. */
suspend fun DramaRepository.selectShotDirection(
    shot: StoryboardShot,
    cameraAngle: ShotCameraAngle,
    panelRhythm: WebtoonPanelRhythm,
    lightingPreset: WebtoonLightingPreset,
    twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
    wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
    bubbleStyle: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
    sfxText: String? = null
): Result<String> = withShotImageAction(shot.id) {
    withContext(Dispatchers.IO) {
        val previous = readShotImageSettings(shot)
        val updated = previous.copy(
            cameraAngle = cameraAngle,
            panelRhythm = panelRhythm,
            lightingPreset = lightingPreset,
            twoShotStaging = twoShotStaging,
            wardrobeState = wardrobeState,
            bubbleStyle = bubbleStyle,
            sfxText = sfxText?.trim() ?: previous.sfxText
        )
        commitShotImageSettings(shot, previous, updated)
        val tags = buildList {
            if (cameraAngle != ShotCameraAngle.EYE_LEVEL) add(cameraAngle.label)
            if (panelRhythm != WebtoonPanelRhythm.STANDARD) add(panelRhythm.shortBadge)
            if (lightingPreset != WebtoonLightingPreset.AUTO) add(lightingPreset.shortBadge)
            if (twoShotStaging != TwoShotStaging.NONE) add(twoShotStaging.shortBadge)
            if (wardrobeState != WardrobeDishevelment.NEAT) add(wardrobeState.shortBadge)
            if (bubbleStyle != WebtoonBubbleStyle.STANDARD) add(bubbleStyle.shortBadge)
            if (updated.sfxText.isNotBlank()) add("音效:${updated.sfxText}")
        }
        val summary = if (tags.isEmpty()) "默认导演预设（平视 · 标准格 · 跟随场景）" else tags.joinToString(" · ")
        "镜 #${shot.shotIndex} 已更新：$summary"
    }
}

/**
 * AI 拆镜落库后，为尚无 settings.json 的新分镜自动写入机位/条漫格高/光影/互动与气泡标签。
 * 绝不覆盖用户已经手动配置过的分镜设置。
 */
internal suspend fun DramaRepository.autoPopulateShotDirectionSettings(
    shots: List<StoryboardShot>,
    projectVisualStyle: String,
    extraBubblesByShotId: Map<String, List<WebtoonExtraBubble>> = emptyMap(),
    directionHintsByShotId: Map<String, ShotImageSettings> = emptyMap()
) = withContext(Dispatchers.IO) {
    val defaultSettings = ShotImageSettings()
    val ordered = shots.sortedBy { it.shotIndex }
    var prevSceneId = ""
    var prevCharIds: Set<String> = emptySet()
    var prevWardrobe = WardrobeDishevelment.NEAT
    var prevCharWardrobes: Map<String, WardrobeDishevelment> = emptyMap()
    for (shot in ordered) {
        val manifest = File(imageSettingsDir(shot), "settings.json")
        if (manifest.exists()) {
            val existing = runCatching { readShotImageSettings(shot) }.getOrNull()
            if (existing != null) {
                prevSceneId = shot.sceneId
                prevCharIds = shot.characterIds.toSet()
                prevWardrobe = existing.wardrobeState
                prevCharWardrobes = existing.characterWardrobeStates
            }
            continue
        }
        val inferred = ShotDirectionAutoTagger.inferForShot(shot, projectVisualStyle)
        val hint = directionHintsByShotId[shot.id]
        val extraBubbles = extraBubblesByShotId[shot.id].orEmpty()
            .filter { it.text.isNotBlank() }
        val sameSceneOverlap = shot.sceneId.isNotBlank() && shot.sceneId == prevSceneId &&
            (shot.characterIds.isEmpty() || prevCharIds.isEmpty() || shot.characterIds.any { it in prevCharIds })
        val isRedressing = ShotDirectionAutoTagger.REDRESS_REGEX.containsMatchIn(
            "${shot.visualPrompt} ${shot.emotionMood} ${shot.dialogue} ${shot.narration}"
        )
        val baseWardrobe = hint?.wardrobeState?.takeIf { it != WardrobeDishevelment.NEAT } ?: inferred.wardrobeState
        val stickyWardrobe = if (sameSceneOverlap && !isRedressing &&
            prevWardrobe.suppressesBaseWardrobe && baseWardrobe.ordinal < prevWardrobe.ordinal
        ) {
            prevWardrobe
        } else {
            baseWardrobe
        }
        val baseCharWardrobes = hint?.characterWardrobeStates?.takeIf { it.isNotEmpty() } ?: inferred.characterWardrobeStates
        val stickyCharWardrobes = if (sameSceneOverlap && !isRedressing && prevCharWardrobes.isNotEmpty()) {
            val mergedMap = baseCharWardrobes.toMutableMap()
            shot.characterIds.forEach { cid ->
                val prevSt = prevCharWardrobes[cid]
                val curSt = mergedMap[cid] ?: stickyWardrobe
                if (prevSt != null && prevSt.suppressesBaseWardrobe && curSt.ordinal < prevSt.ordinal) {
                    mergedMap[cid] = prevSt
                }
            }
            mergedMap
        } else {
            baseCharWardrobes
        }
        val merged = inferred.copy(
            cameraAngle = hint?.cameraAngle?.takeIf { it != ShotCameraAngle.EYE_LEVEL } ?: inferred.cameraAngle,
            panelRhythm = hint?.panelRhythm?.takeIf { it != WebtoonPanelRhythm.STANDARD } ?: inferred.panelRhythm,
            lightingPreset = hint?.lightingPreset?.takeIf { it != WebtoonLightingPreset.AUTO } ?: inferred.lightingPreset,
            twoShotStaging = hint?.twoShotStaging?.takeIf { it != TwoShotStaging.NONE } ?: inferred.twoShotStaging,
            heightContrast = hint?.heightContrast?.takeIf { it != TwoShotHeightContrast.AUTO } ?: inferred.heightContrast,
            wardrobeState = stickyWardrobe,
            characterWardrobeStates = stickyCharWardrobes,
            dominantCharacterId = hint?.dominantCharacterId?.takeIf { it.isNotBlank() } ?: inferred.dominantCharacterId,
            spatialAnchor = hint?.spatialAnchor?.takeIf { it != TwoShotSpatialAnchor.AUTO } ?: inferred.spatialAnchor,
            negativePreset = hint?.negativePreset?.takeIf { it != ToptoonNegativePreset.NONE } ?: inferred.negativePreset,
            povMode = hint?.povMode?.takeIf { it != ShotPovMode.NONE } ?: inferred.povMode,
            microExpression = hint?.microExpression?.takeIf { it != WebtoonMicroExpression.NONE } ?: inferred.microExpression,
            detailInsertFocus = hint?.detailInsertFocus?.takeIf { it != DetailInsertFocus.NONE } ?: inferred.detailInsertFocus,
            triadLayering = hint?.triadLayering?.takeIf { it != TriadSceneLayering.NONE } ?: inferred.triadLayering,
            gutterTransition = hint?.gutterTransition?.takeIf { it != WebtoonGutterTransition.DEFAULT } ?: inferred.gutterTransition,
            gutterHeightMultiplier = hint?.gutterHeightMultiplier?.takeIf { kotlin.math.abs(it - 1.0f) > 0.01f } ?: inferred.gutterHeightMultiplier,
            compositeLayout = hint?.compositeLayout?.takeIf { it != WebtoonCompositeLayout.NONE } ?: inferred.compositeLayout,
            insetFocusPrompt = hint?.insetFocusPrompt?.takeIf { it.isNotBlank() } ?: inferred.insetFocusPrompt,
            actionBeat = hint?.actionBeat?.takeIf { it != WebtoonActionBeat.NONE } ?: inferred.actionBeat,
            eyeLine = hint?.eyeLine?.takeIf { it != WebtoonEyeLine.NONE } ?: inferred.eyeLine,
            poseTemplateTag = hint?.poseTemplateTag?.takeIf { it.isNotBlank() } ?: inferred.poseTemplateTag,
            innerMonologue = hint?.innerMonologue?.takeIf { it.isNotBlank() } ?: inferred.innerMonologue,
            bubbleStyle = hint?.bubbleStyle?.takeIf { it != WebtoonBubbleStyle.STANDARD } ?: inferred.bubbleStyle,
            sfxText = hint?.sfxText?.takeIf { it.isNotBlank() } ?: inferred.sfxText,
            extraBubbles = if (extraBubbles.isNotEmpty()) extraBubbles else inferred.extraBubbles
        )
        val withMatchedPose = if (merged.controlNetOverride == null &&
            (merged.poseTemplateTag.isNotBlank() || merged.twoShotStaging != TwoShotStaging.NONE)
        ) {
            val templates = runCatching {
                val scopedFile = poseTemplateManifestFile(shot.projectId)
                val scoped = readPoseTemplateList(scopedFile)
                if (scoped.isNotEmpty()) scoped else {
                    val legacyFile = poseTemplateManifestFile("")
                    if (legacyFile.exists()) {
                        readPoseTemplateList(legacyFile).filter { it.projectId.isBlank() || it.projectId == shot.projectId }
                    } else emptyList()
                }
            }.onFailure { err ->
                java.util.logging.Logger.getLogger("ShotImageSettings")
                    .warning("读取姿势模板清单失败，跳过自动匹配：${err.message}")
            }.getOrDefault(emptyList())
            val matched = findMatchingPoseTemplate(merged, templates)
            if (matched != null) {
                merged.copy(
                    poseTemplateTag = merged.poseTemplateTag.ifBlank { matched.name },
                    controlNetOverride = ShotControlNetOverride(
                        referenceImagePath = matched.imagePath,
                        preprocessor = ComfyUiControlNetPreprocessor.OPENPOSE,
                        strength = 0.68f,
                        endPercent = 0.85f
                    )
                )
            } else merged
        } else merged
        if (withMatchedPose != defaultSettings) {
            runCatching { writeShotImageSettings(shot, withMatchedPose) }
        }
        prevSceneId = shot.sceneId
        prevCharIds = shot.characterIds.toSet()
        prevWardrobe = withMatchedPose.wardrobeState
        prevCharWardrobes = withMatchedPose.characterWardrobeStates
    }
}

/** A route change never drops references, rewrites the prompt or submits a paid request. */
suspend fun DramaRepository.selectShotImageProfile(shot: StoryboardShot, profileId: String): Result<String> =
    withShotImageAction(shot.id) {
        withContext(Dispatchers.IO) {
            val previous = readShotImageSettings(shot)
            val config = configStore.imageConfigForShot(profileId)
            commitShotImageSettings(shot, previous, previous.copy(profileId = profileId))
            val limit = config.effectiveReferenceLimit()
            if (previous.effectiveMode == ShotImageMode.IMAGE_TO_IMAGE && previous.references.size > limit)
                "已切换，当前模型最多支持 $limit 张参考图，请在图生图中移除多余图片"
            else "镜 #${shot.shotIndex} 已切换为 ${config.modelName.ifBlank { config.providerType.displayName }}"
        }
    }

suspend fun DramaRepository.selectChapterImageProfile(
    episodeId: String, expectedIds: Set<String>, expectedLocked: Set<String>, profileId: String
): Result<String> = runSuspendCatching {
    val config = configStore.imageConfigForShot(profileId)
    val label = if (profileId.isEmpty()) "跟随默认" else config.modelName.ifBlank { config.providerType.displayName }
    val limit = config.effectiveReferenceLimit()
    var overLimit = 0
    updateChapterImageSettings(episodeId, expectedIds, expectedLocked) { previous ->
        if (previous.effectiveMode == ShotImageMode.IMAGE_TO_IMAGE && previous.references.size > limit) overLimit++
        previous.copy(profileId = profileId)
    }
    buildString {
        append("本章 ${expectedIds.size - expectedLocked.size} 镜已设为 $label")
        if (expectedLocked.isNotEmpty()) append("，跳过 ${expectedLocked.size} 个已锁定分镜")
        if (overLimit > 0) append("。$overLimit 个图生图分镜的手选图超过 $limit 张，请调整后再生成")
    }
}

/** Switching chapter mode never drops either mode's prompt or references, and never submits a paid request. */
suspend fun DramaRepository.selectChapterImageMode(
    episodeId: String,
    expectedIds: Set<String>,
    expectedLocked: Set<String>,
    mode: ShotImageMode
): Result<String> = runSuspendCatching {
    var missingRefs = 0
    updateChapterImageSettings(episodeId, expectedIds, expectedLocked) { previous ->
        val updated = previous.copy(mode = mode)
        if (mode == ShotImageMode.IMAGE_TO_IMAGE && updated.references.isEmpty() && !updated.includeAutomatic) {
            missingRefs++
        }
        updated
    }
    val editableCount = expectedIds.size - expectedLocked.size
    buildString {
        append("本章 $editableCount 镜已设为${mode.label}")
        if (expectedLocked.isNotEmpty()) append("，跳过 ${expectedLocked.size} 个已锁定分镜")
        when (mode) {
            ShotImageMode.TEXT_TO_IMAGE -> append("（不发送参考图，保留图生图草稿）")
            ShotImageMode.IMAGE_TO_IMAGE -> if (missingRefs > 0) {
                append("。其中 $missingRefs 镜暂无参考图且未开启自动补图，请补充后再生成")
            }
        }
    }
}

/** Applies a Toptoon Korean webtoon lighting & anti-drift preset to all unlocked shots in the chapter. */
suspend fun DramaRepository.selectChapterLightingPreset(
    episodeId: String,
    expectedIds: Set<String>,
    expectedLocked: Set<String>,
    lightingPreset: WebtoonLightingPreset
): Result<String> = runSuspendCatching {
    updateChapterImageSettings(episodeId, expectedIds, expectedLocked) { previous ->
        previous.copy(lightingPreset = lightingPreset)
    }
    val editableCount = expectedIds.size - expectedLocked.size
    buildString {
        append("本章 $editableCount 镜已设为「${lightingPreset.label}」")
        if (expectedLocked.isNotEmpty()) append("，跳过 ${expectedLocked.size} 个已锁定分镜")
        if (lightingPreset != WebtoonLightingPreset.AUTO) append("（已启用韩漫防跑偏约束）")
    }
}

/**
 * Null restores each matching shot's own compiled prompt.
 * Only modifies unlocked shots in [targetMode], strictly isolating text-to-image and image-to-image prompts.
 */
suspend fun DramaRepository.setChapterImagePrompt(
    episodeId: String, expectedIds: Set<String>, expectedLocked: Set<String>, prompt: String?,
    source: CompiledPromptPreview? = null,
    targetMode: ShotImageMode = ShotImageMode.IMAGE_TO_IMAGE
): Result<Int> = runSuspendCatching {
    require(prompt == null || prompt.isNotBlank()) { "最终提示词不能为空" }
    updateChapterImageSettings(
        episodeId, expectedIds, expectedLocked, source,
        filter = { settings -> settings.effectiveMode == targetMode },
        emptyMessage = "本章未锁定分镜中没有${targetMode.label}分镜，请先切换对应分镜的模式"
    ) { previous ->
        previous.withPromptOverride(targetMode, prompt).copy(mode = targetMode)
    }
}

/** Reserve the full editable chapter before changing any settings, even when the list is filtered. */
private suspend fun DramaRepository.updateChapterImageSettings(
    episodeId: String, expectedIds: Set<String>, expectedLocked: Set<String>,
    source: CompiledPromptPreview? = null,
    filter: (ShotImageSettings) -> Boolean = { true },
    emptyMessage: String = "本章已全部锁定，请先解锁",
    transform: (ShotImageSettings) -> ShotImageSettings
): Int = withContext(Dispatchers.IO) {
    require(episodeId.isNotBlank() && expectedIds.isNotEmpty()) { "本章暂无分镜" }
    val reserved = mutableListOf<String>()
    val written = mutableListOf<Pair<StoryboardShot, ShotImageSettings>>()
    lockedShotsMutex.withLock {
        try {
            runInRoomTransaction {
                val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
                check(shots.map { it.id }.toSet() == expectedIds && expectedIds.intersect(getLockedShotIds()) == expectedLocked) {
                    "本章分镜或锁定状态已变化，请重新选择"
                }
                val targets = shots.filterNot { it.id in expectedLocked }
                check(targets.isNotEmpty()) { "本章已全部锁定，请先解锁" }
                // Reserve all targets before reading or changing the first manifest.
                for (shot in targets) {
                    requireNoActiveShotWork(shot)
                    check(activeShotImageActions.add(shot.id)) { "镜 #${shot.shotIndex} 正在保存或生图，请稍后重试" }
                    reserved.add(shot.id)
                }
                val inputs = targets.map { it to readShotImageSettings(it) }
                val matched = inputs.filter { (_, settings) -> filter(settings) }
                check(matched.isNotEmpty()) { emptyMessage }
                if (source != null) {
                    check(matched.any { (shot, settings) -> shot == source.shot && settings == source.settings }) {
                        "当前分镜或生图设置已变化，请重新打开编辑器"
                    }
                }
                for ((shot, previous) in matched) {
                    val updated = transform(previous)
                    if (updated == previous) continue
                    writeShotImageSettings(shot, updated)
                    written.add(shot to previous)
                }
                matched.size
            }
        } catch (failure: Throwable) {
            // Room cannot roll back the private files. Restore every completed write before releasing the shots.
            for ((shot, previous) in written.asReversed()) {
                runCatching { writeShotImageSettings(shot, previous) }.onFailure { failure.addSuppressed(it) }
            }
            if (failure.suppressed.isNotEmpty() && failure !is kotlinx.coroutines.CancellationException) {
                error("部分生图设置未能恢复，请检查存储空间并核对本章分镜")
            }
            throw failure
        } finally {
            reserved.forEach { activeShotImageActions.remove(it) }
        }
    }
}

/**
 * 读取漫画章节关联分镜的条漫格高节奏，映射为成稿导出的留白倍率与跨屏出血分格集合。
 */
internal suspend fun DramaRepository.readWebtoonLayoutHintsForChapter(
    chapter: ComicChapter
): Pair<Map<Int, Float>, Set<Int>> = withContext(Dispatchers.IO) {
    if (chapter.shotLinks.isEmpty()) return@withContext emptyMap<Int, Float>() to emptySet()
    val scales = linkedMapOf<Int, Float>()
    val bleeds = linkedSetOf<Int>()
    for (panel in chapter.panels) {
        val shotId = chapter.shotLinks[panel.id] ?: continue
        val shot = dao.getShot(shotId)?.toDomain() ?: continue
        val settings = runCatching { readShotImageSettings(shot) }.getOrNull() ?: continue
        val rhythm = settings.panelRhythm
        if (rhythm != WebtoonPanelRhythm.STANDARD) {
            scales[panel.panelIndex] = rhythm.stripGutterMultiplier
        }
        if (rhythm.fullBleed) {
            bleeds += panel.panelIndex
        }
    }
    scales to bleeds
}

/**
 * 将关联分镜的格间留白渐变、格距倍率与复合分格排版（画中画/斜切对峙）同步到渲染用 ComicChapter 副本。
 * 显式在 ComicPanel 上设置的值优先，不破坏旧章节与手动排版。
 */
internal suspend fun DramaRepository.enrichWebtoonPanelsFromShotSettings(
    chapter: ComicChapter
): ComicChapter = withContext(Dispatchers.IO) {
    if (chapter.shotLinks.isEmpty()) return@withContext chapter
    val updatedPanels = chapter.panels.map { panel ->
        val shotId = chapter.shotLinks[panel.id] ?: return@map panel
        val shot = dao.getShot(shotId)?.toDomain() ?: return@map panel
        val settings = runCatching { readShotImageSettings(shot) }.getOrNull() ?: return@map panel
        panel.copy(
            gutterTransition = panel.gutterTransition
                ?: settings.gutterTransition.takeIf { it != WebtoonGutterTransition.DEFAULT },
            gutterHeightMultiplier = if (kotlin.math.abs(panel.gutterHeightMultiplier - 1.0f) > 0.01f) {
                panel.gutterHeightMultiplier
            } else {
                settings.gutterHeightMultiplier
            },
            compositeLayout = panel.compositeLayout
                ?: settings.compositeLayout.takeIf { it != WebtoonCompositeLayout.NONE },
            secondaryImagePath = panel.secondaryImagePath.ifBlank { settings.secondaryImagePath },
            insetFocusPrompt = panel.insetFocusPrompt.ifBlank { settings.insetFocusPrompt },
            actionBeat = if (panel.actionBeat != WebtoonActionBeat.NONE) panel.actionBeat else settings.actionBeat,
            eyeLine = if (panel.eyeLine != WebtoonEyeLine.NONE) panel.eyeLine else settings.eyeLine,
            poseTemplateTag = panel.poseTemplateTag.ifBlank { settings.poseTemplateTag }
        )
    }
    chapter.copy(panels = updatedPanels)
}

/**
 * 为 AI 漫改主流程（ComicGenerationPipeline）统一提取分镜线保存的顶通导演增强约束，
 * 防止「复合排版 / 场景陈设锚点 / 7 阶褪衣防穿回锁 / 微表情 / 机位 / 光影」只在 Studio 线生效而漫改线空转。
 * 若分格无关联分镜或所有导演字段均为默认值，返回 null（保持原有 prompt 与缓存键不变）。
 */
internal suspend fun DramaRepository.readDirectorOverlayForComicPanel(
    chapter: ComicChapter,
    panel: com.huangguo.drama.comic.ComicPanel,
    suppressCompositeDirective: Boolean = false
): Pair<String, String>? = withContext(Dispatchers.IO) {
    val shotId = chapter.shotLinks[panel.id]
    val shot = shotId?.let { dao.getShot(it)?.toDomain() }
    val settings = shot?.let { runCatching { readShotImageSettings(it) }.getOrNull() }
    // 漫画直出路径（无 shotLinks）不再静默丢弃 panel.director，统一向云端和 ComfyUI 透传 16+ 项顶通导演字段。
    if (shot == null || settings == null) {
        val dir = panel.director
        val directPos = dir?.toCloudPromptDirectives(
            characterNames = panel.characterNames,
            actionBeat = panel.actionBeat,
            eyeLine = panel.eyeLine,
            compositeLayout = panel.compositeLayout,
            insetFocusPrompt = panel.insetFocusPrompt,
            suppressCompositeDirective = suppressCompositeDirective
        ) ?: buildList {
            if (panel.actionBeat.promptDirective.isNotBlank()) add(panel.actionBeat.promptDirective)
            if (panel.eyeLine.promptDirective.isNotBlank()) add(panel.eyeLine.promptDirective)
            val localLayout = panel.compositeLayout
            if (!suppressCompositeDirective && localLayout != null && localLayout != WebtoonCompositeLayout.NONE) {
                val focus = panel.insetFocusPrompt.trim().takeIf { it.isNotEmpty() }?.let { "（副格聚焦：$it）" }.orEmpty()
                add("${localLayout.promptDirective}$focus")
            }
        }
        val directRel = runCatching {
            formatRelationshipVisualDirectives(chapter.projectId, panel.characterNames)
        }.getOrDefault("")
        val mergedDirectPos = directPos + listOf(directRel).filter { it.isNotBlank() }
        val directNeg = dir?.toAntiReclothingNegative(panel.characterNames).orEmpty()
        if (mergedDirectPos.isEmpty() && directNeg.isBlank()) return@withContext null
        return@withContext mergedDirectPos.joinToString("；") to directNeg
    }
    val sceneAnchor = if (shot.sceneId.isNotBlank() && continuityV2Store.hasSnapshot(chapter.projectId)) {
        runCatching {
            continuityV2Store.loadSnapshot(chapter.projectId)
                .sceneSpatialAnchors.firstOrNull { it.sceneId == shot.sceneId }
        }.getOrNull()
    } else null
    val positives = buildList {
        if (settings.cameraAngle.promptDirective.isNotBlank()) add(settings.cameraAngle.promptDirective)
        if (settings.povMode.promptDirective.isNotBlank()) add(settings.povMode.promptDirective)
        if (settings.panelRhythm.promptDirective.isNotBlank()) add(settings.panelRhythm.promptDirective)
        val effLayout = panel.compositeLayout ?: settings.compositeLayout
        if (!suppressCompositeDirective && effLayout.promptDirective.isNotBlank()) {
            val focus = settings.insetFocusPrompt.trim().takeIf { it.isNotEmpty() }?.let { "（副格聚焦：$it）" }.orEmpty()
            add("${effLayout.promptDirective}$focus")
        }
        if (settings.twoShotStaging.promptDirective.isNotBlank()) add(settings.twoShotStaging.promptDirective)
        if (settings.heightContrast.promptDirective.isNotBlank() && shot.characterIds.size >= 2) add(settings.heightContrast.promptDirective)
        if (settings.microExpression.promptDirective.isNotBlank()) add(settings.microExpression.promptDirective)
        if (settings.detailInsertFocus.promptDirective.isNotBlank()) add(settings.detailInsertFocus.promptDirective)
        if (settings.triadLayering.promptDirective.isNotBlank()) add(settings.triadLayering.promptDirective)
        if (settings.actionBeat.promptDirective.isNotBlank()) add(settings.actionBeat.promptDirective)
        if (settings.eyeLine.promptDirective.isNotBlank()) add(settings.eyeLine.promptDirective)
        if (settings.characterWardrobeStates.isNotEmpty()) {
            // 不对称双人着装仅按角色单独输出，避免全局着装指令与逐角色覆写自相矛盾。
            val charNames = dao.getCharacters(chapter.projectId).associate { it.id to it.name }
            settings.characterWardrobeStates.forEach { (cid, st) ->
                if (st.promptDirective.isNotBlank()) {
                    val cname = charNames[cid] ?: cid
                    val lockTag = if (st.suppressesBaseWardrobe) "（严禁画回原衣物）" else ""
                    add("${cname}：${st.promptDirective}$lockTag")
                }
            }
        } else if (settings.wardrobeState.promptDirective.isNotBlank()) {
            val lockTag = if (settings.wardrobeState.suppressesBaseWardrobe) "（已清空基础服饰锚点，严禁画回原衣物）" else ""
            add("${settings.wardrobeState.promptDirective}$lockTag")
        }
        if (settings.lightingPreset.positiveDirective.isNotBlank()) add(settings.lightingPreset.positiveDirective)
        sceneAnchor?.formatPromptHint()?.takeIf { it.isNotBlank() }?.let(this::add)
        settings.sceneAnchorOverride.trim().takeIf { it.isNotEmpty() }?.let { add("本镜空间锚点覆盖：$it") }
        val activeCharNames = runCatching {
            val namesById = dao.getCharacters(chapter.projectId).associate { it.id to it.name }
            shot.characterIds.mapNotNull { namesById[it] }
        }.getOrDefault(panel.characterNames)
        formatRelationshipVisualDirectives(chapter.projectId, activeCharNames)
            .takeIf { it.isNotBlank() }?.let(this::add)
        val poseTag = panel.poseTemplateTag.ifBlank { settings.poseTemplateTag }.trim()
        if (poseTag.isNotBlank() || settings.twoShotStaging != TwoShotStaging.NONE) {
            val templates = runCatching {
                val scoped = readPoseTemplateList(poseTemplateManifestFile(chapter.projectId))
                if (scoped.isNotEmpty()) scoped else listWebtoonPoseTemplates(chapter.projectId)
            }.getOrDefault(emptyList())
            findMatchingPoseTemplate(settings.copy(poseTemplateTag = poseTag), templates)
                ?.formatCloudPoseDirective()
                ?.takeIf { it.isNotBlank() }?.let(this::add)
        }
    }
    val negatives = buildList {
        if (settings.negativePreset.negativeTerms.isNotBlank()) add(settings.negativePreset.negativeTerms)
        if (settings.detailInsertFocus.negativeDirective.isNotBlank()) add(settings.detailInsertFocus.negativeDirective)
        if (settings.lightingPreset.antiDriftNegativeTokens.isNotBlank()) add(settings.lightingPreset.antiDriftNegativeTokens)
        if (settings.characterWardrobeStates.isNotEmpty()) {
            // 不对称双人着装严禁注入全局防穿回负向词；仅当所有已标注角色均进入褪衣阶段时才注入最高阶负向约束。
            val allSuppressed = settings.characterWardrobeStates.values.all { it.suppressesBaseWardrobe }
            if (allSuppressed) {
                val highest = settings.characterWardrobeStates.values.maxByOrNull { it.ordinal }
                if (highest != null && highest.antiReclothingNegativeTokens.isNotBlank()) {
                    add(highest.antiReclothingNegativeTokens)
                }
            }
        } else if (settings.wardrobeState.suppressesBaseWardrobe) {
            add(settings.wardrobeState.antiReclothingNegativeTokens)
        }
    }.filter { it.isNotBlank() }
    if (positives.isEmpty() && negatives.isEmpty()) return@withContext null
    positives.joinToString("；") to negatives.joinToString(", ")
}

/**
 * 将 `ShotImageSettings` 的结构化导演枚举直接转译为 ComfyUI（Illustrious/NoobAI/Pony/SDXL）
 * 可高保真识别的英文 Danbooru 正向/负向 Tag 列表，补齐中文长句正则提取的语义损耗。
 */
fun ShotImageSettings.extractComfyStructuredTags(shotCharacterCount: Int = 1): Pair<List<String>, List<String>> {
    val pos = linkedSetOf<String>()
    val neg = linkedSetOf<String>()
    fun addPos(raw: String) {
        raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach(pos::add)
    }
    fun addNeg(raw: String) {
        raw.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }.forEach(neg::add)
    }
    when (cameraAngle) {
        ShotCameraAngle.LOW_ANGLE -> addPos("(from below:1.15), low angle")
        ShotCameraAngle.HIGH_ANGLE -> addPos("(from above:1.15), high angle")
        ShotCameraAngle.POV -> addPos("(pov:1.2), looking at viewer, eye contact")
        ShotCameraAngle.DETAIL_INSERT -> addPos("(extreme close-up:1.2), shallow depth of field, detail focus")
        ShotCameraAngle.EYE_LEVEL -> Unit
    }
    when (povMode) {
        ShotPovMode.FIRST_PERSON_SUBJECTIVE -> addPos("(pov:1.2), first person view, looking at viewer")
        ShotPovMode.OVER_SHOULDER_INTIMATE -> addPos("over-the-shoulder, blurred foreground shoulder, intimate close-up")
        ShotPovMode.THIRD_PERSON_OBSERVER -> addPos("voyeurism framing, doorway foreground frame, cinematic depth")
        ShotPovMode.NONE -> Unit
    }
    when (lightingPreset) {
        WebtoonLightingPreset.TOPTOON_SOFT_GLOW -> addPos("soft diffused lighting, airbrush shading, translucent luminous skin, delicate dark brown lineart")
        WebtoonLightingPreset.DARK_ROOM_RIM -> addPos("dim room, cool ambient light, (warm rim lighting:1.15), glowing hair edges, subsurface scattering")
        WebtoonLightingPreset.CURTAIN_BACKLIGHT -> addPos("sheer curtains, warm backlighting, dappled sunlight, dust motes, soft bokeh")
        WebtoonLightingPreset.FLUSHED_CLOSEUP -> addPos("(shallow depth of field:1.15), glossy eyes, soft glow, flushed skin, glistening collarbone")
        WebtoonLightingPreset.AUTO -> Unit
    }
    when (twoShotStaging) {
        TwoShotStaging.OVER_DOMINANT -> addPos("leaning over, pinning down, dominant posture, distinct hair colors")
        TwoShotStaging.WALL_PIN -> addPos("kabedon, against wall, close distance, distinct hair colors")
        TwoShotStaging.BACK_HUG -> addPos("hug from behind, arms around waist, whispering near ear, distinct hair colors")
        TwoShotStaging.FACE_TO_FACE_CLOSE -> addPos("face to face, close faces, noses almost touching, distinct hair colors")
        TwoShotStaging.NONE -> Unit
    }
    if (shotCharacterCount >= 2) {
        when (spatialAnchor) {
            TwoShotSpatialAnchor.DOMINANT_TOP_RECEPTIVE_BOTTOM -> addPos("vertical composition, person above leaning down, person below looking up")
            TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT -> addPos("dominant character on left facing right, receptive character on right facing left")
            TwoShotSpatialAnchor.DOMINANT_RIGHT_RECEPTIVE_LEFT -> addPos("dominant character on right facing left, receptive character on left facing right")
            TwoShotSpatialAnchor.DOMINANT_BACK_RECEPTIVE_FRONT -> addPos("character behind embracing, character in front leaning back")
            TwoShotSpatialAnchor.AUTO -> Unit
        }
        when (heightContrast) {
            TwoShotHeightContrast.TALL_DOMINANT_PETITE_RECEPTIVE -> addPos("(size difference:1.2), (height difference:1.2), broad shoulders, petite partner")
            TwoShotHeightContrast.MODERATE_CONTRAST -> addPos("height difference, taller partner")
            TwoShotHeightContrast.EQUAL_EYE_LEVEL -> addPos("similar height, eye-level confrontation")
            TwoShotHeightContrast.AUTO -> Unit
        }
    }
    when (triadLayering) {
        TriadSceneLayering.FOREGROUND_INTIMATE_BG_OBLIVIOUS -> addPos("3people, depth of field, intimate couple in foreground, oblivious person in blurred background")
        TriadSceneLayering.DOORWAY_EAVESDROP -> addPos("3people, peeking through doorway, dark foreground frame, couple inside room")
        TriadSceneLayering.UNDER_TABLE_COVERT -> addPos("3people, under table, secret hand holding, split focus")
        TriadSceneLayering.NONE -> Unit
    }
    when (detailInsertFocus) {
        DetailInsertFocus.HANDS_WRIST_GRIP -> {
            addPos("(faceless:1.25), focus on hands, gripping wrist, detailed fingers, veins")
            addNeg("face, head, eyes, chin, half face, portrait")
        }
        DetailInsertFocus.NECK_COLLARBONE -> {
            addPos("(faceless:1.25), neck, collarbone, earlobe, soft skin highlights, warm rim light")
            addNeg("full face, eyes, forehead, eyebrows, portrait")
        }
        DetailInsertFocus.WAIST_FABRIC_DRAPE -> {
            addPos("(faceless:1.25), waist focus, creased fabric, undone buttons, cloth folds")
            addNeg("face, head, eyes, portrait")
        }
        DetailInsertFocus.SHOES_FLOOR_PROPS -> {
            addPos("no humans, focus on high heels, rumpled bedsheets, shallow depth of field")
            addNeg("face, head, eyes, portrait")
        }
        DetailInsertFocus.NONE -> Unit
    }
    when (microExpression) {
        WebtoonMicroExpression.RESTRAINED_BLUSH -> addPos("(subtle blush:1.1), red ears, restrained expression, parted lips")
        WebtoonMicroExpression.WATERY_UNFOCUSED -> addPos("(watery eyes:1.2), glossy pupils, unfocused dreamy gaze, rosy cheeks")
        WebtoonMicroExpression.BITING_LIP_TENSE -> addPos("(biting lip:1.2), furrowed brows, flushed cheekbones, trembling eyelashes")
        WebtoonMicroExpression.SWEAT_FLUSHED_BREATH -> addPos("(sweat:1.15), glistening skin, heavy breathing, flushed face, parted lips")
        WebtoonMicroExpression.AFTERGLOW_SOFT -> addPos("half-closed eyes, lingering blush, tousled damp hair, calm afterglow")
        WebtoonMicroExpression.NONE -> Unit
    }
    fun addWardrobeTags(st: WardrobeDishevelment) {
        when (st) {
            WardrobeDishevelment.NEAT -> Unit
            WardrobeDishevelment.SLIGHTLY_LOOSE -> addPos("open collar, slightly disheveled clothes, loose tie")
            WardrobeDishevelment.DISHEVELED_FLUSHED -> addPos("disheveled clothes, wrinkled shirt, messy hair, flushed")
            WardrobeDishevelment.HEAVY_TENSION -> addPos("messy damp hair, parted lips, heavy breathing, taut fabric folds")
            WardrobeDishevelment.OUTERWEAR_REMOVED -> addPos("(jacket removed:1.2), unbuttoned collar, inner shirt only, loosened tie")
            WardrobeDishevelment.INNERWEAR_HALF_OFF -> addPos("(partially undressed:1.2), off shoulder, strap slip, bare shoulders, collarbone")
            WardrobeDishevelment.FULLY_UNDRESSED_DRAPED -> addPos("(undressed:1.25), (covered by blanket:1.25), bedsheet drape, bare shoulders, steam")
        }
    }
    if (characterWardrobeStates.isNotEmpty()) {
        val hasClothedPartner = characterWardrobeStates.values.any { !it.suppressesBaseWardrobe }
        val hasUndressedChar = characterWardrobeStates.values.any { it.suppressesBaseWardrobe }
        if (hasClothedPartner && hasUndressedChar) {
            addPos("clothed and undressed contrast")
        }
        characterWardrobeStates.values.forEach(::addWardrobeTags)
        if (!hasClothedPartner && hasUndressedChar) {
            val highest = characterWardrobeStates.values.maxByOrNull { it.ordinal }
            if (highest != null && highest.suppressesBaseWardrobe) addNeg(highest.antiReclothingNegativeTokens)
        }
    } else {
        addWardrobeTags(wardrobeState)
        if (wardrobeState.suppressesBaseWardrobe) addNeg(wardrobeState.antiReclothingNegativeTokens)
    }
    when (compositeLayout) {
        WebtoonCompositeLayout.INSET_BOTTOM_RIGHT -> addPos("inset panel, picture-in-picture, white border inset closeup")
        WebtoonCompositeLayout.INSET_BOTTOM_LEFT -> addPos("inset panel, picture-in-picture, bottom left closeup inset")
        WebtoonCompositeLayout.SPLIT_VERTICAL_LR -> addPos("split screen, vertical border, two panels side by side")
        WebtoonCompositeLayout.DIAGONAL_SPLIT_LR -> addPos("diagonal split panel, comic panel border, dual reaction closeup")
        WebtoonCompositeLayout.NONE -> Unit
    }
    if (actionBeat.danbooruTags.isNotBlank()) addPos(actionBeat.danbooruTags)
    if (eyeLine.danbooruTags.isNotBlank()) addPos(eyeLine.danbooruTags)
    return pos.toList() to neg.toList()
}


/**
 * 计算连续多镜的仪态/脱卸阶梯递进序列：
 * - 默认（[includeUndressing] = false）：前 4 阶情绪张力递进（整洁 → 领口微散 → 衣衫微乱 → 水光微喘）；
 * - 开启褪衣递进（[includeUndressing] = true）：完整 7 阶渐进状态机（… → 褪去外套 → 半褪内搭 → 被褥遮挡）。
 */
internal fun computeWardrobeProgressionStages(
    count: Int,
    includeUndressing: Boolean = false
): List<WardrobeDishevelment> {
    if (count <= 0) return emptyList()
    val stages = if (includeUndressing) {
        WardrobeDishevelment.FULL_UNDRESS_PROGRESSION
    } else {
        WardrobeDishevelment.TENSION_PROGRESSION
    }
    if (count == 1) return listOf(WardrobeDishevelment.SLIGHTLY_LOOSE)
    return List(count) { idx ->
        val stageIndex = ((idx * stages.size) / count).coerceIn(0, stages.lastIndex)
        stages[stageIndex]
    }
}

/**
 * 同场戏多镜批量导演配置：支持将选中分镜（或整场同场景分镜）一键套用光影、链式图生图、画幅比例、
 * 复制首镜导演/LoRA/ControlNet，或自动套用「仪态/褪衣阶梯递进」。
 */
suspend fun DramaRepository.batchApplyShotDirection(
    episodeId: String,
    shotIds: Collection<String>,
    copyFromShotId: String? = null,
    lightingPreset: WebtoonLightingPreset? = null,
    aspectRatioOverride: String? = null,
    chainPreviousKeyframe: Boolean? = null,
    denoiseStrength: Float? = null,
    applyWardrobeProgression: Boolean = false,
    negativePreset: ToptoonNegativePreset? = null,
    wardrobeProgressionCharacterId: String? = null,
    microExpression: WebtoonMicroExpression? = null,
    includeUndressingStages: Boolean = false
): Result<String> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val targetIdSet = shotIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        require(episodeId.isNotBlank() && targetIdSet.isNotEmpty()) { "请先选择要批量设置的同场分镜" }
        val lockedIds = getLockedShotIds()
        val orderedTargets = dao.getEpisodeShots(episodeId)
            .map { it.toDomain() }
            .filter { it.id in targetIdSet && it.id !in lockedIds }
            .sortedBy { it.shotIndex }
        require(orderedTargets.isNotEmpty()) { "选中的分镜均已锁定或不存在" }

        val seedSettings = copyFromShotId?.trim()?.takeIf { it.isNotEmpty() }?.let { seedId ->
            dao.getShot(seedId)?.toDomain()?.let { readShotImageSettings(it) }
        }
        val progression = if (applyWardrobeProgression) {
            computeWardrobeProgressionStages(orderedTargets.size, includeUndressing = includeUndressingStages)
        } else {
            emptyList()
        }

        val reserved = mutableListOf<String>()
        val written = mutableListOf<Pair<StoryboardShot, ShotImageSettings>>()
        lockedShotsMutex.withLock {
            try {
                for (shot in orderedTargets) {
                    requireNoActiveShotWork(shot)
                    check(activeShotImageActions.add(shot.id)) { "镜 #${shot.shotIndex} 正在保存或生图，请稍后重试" }
                    reserved.add(shot.id)
                }
                orderedTargets.forEachIndexed { idx, shot ->
                    val previous = readShotImageSettings(shot)
                    var updated = previous
                    if (seedSettings != null) {
                        updated = updated.copy(
                            cameraAngle = seedSettings.cameraAngle,
                            lightingPreset = seedSettings.lightingPreset,
                            twoShotStaging = seedSettings.twoShotStaging,
                            aspectRatioOverride = seedSettings.aspectRatioOverride,
                            chainPreviousKeyframe = seedSettings.chainPreviousKeyframe,
                            denoiseStrength = seedSettings.denoiseStrength,
                            loraOverrides = seedSettings.loraOverrides,
                            controlNetOverride = seedSettings.controlNetOverride
                        )
                    }
                    if (lightingPreset != null) {
                        updated = updated.copy(lightingPreset = lightingPreset)
                    }
                    if (aspectRatioOverride != null) {
                        updated = updated.copy(aspectRatioOverride = aspectRatioOverride.trim())
                    }
                    if (chainPreviousKeyframe != null) {
                        updated = updated.copy(
                            chainPreviousKeyframe = if (idx == 0 && copyFromShotId == null && chainPreviousKeyframe) {
                                // 选区首镜保留自身起手状态，从第 2 镜起链式接续上一镜成图
                                previous.chainPreviousKeyframe
                            } else {
                                chainPreviousKeyframe
                            }
                        )
                    }
                    if (denoiseStrength != null) {
                        updated = updated.copy(denoiseStrength = denoiseStrength.coerceIn(0.15f, 0.95f))
                    }
                    if (negativePreset != null) {
                        updated = updated.copy(negativePreset = negativePreset)
                    }
                    if (microExpression != null) {
                        updated = updated.copy(microExpression = microExpression)
                    }
                    if (applyWardrobeProgression && idx < progression.size) {
                        val targetCharId = wardrobeProgressionCharacterId?.trim().orEmpty()
                        if (targetCharId.isNotEmpty()) {
                            val nextMap = updated.characterWardrobeStates.toMutableMap()
                            nextMap[targetCharId] = progression[idx]
                            updated = updated.copy(characterWardrobeStates = nextMap)
                        } else {
                            updated = updated.copy(wardrobeState = progression[idx])
                        }
                    }
                    if (updated != previous) {
                        writeShotImageSettings(shot, updated)
                        written.add(shot to previous)
                    }
                }
            } catch (failure: Throwable) {
                for ((shot, previous) in written.asReversed()) {
                    runCatching { writeShotImageSettings(shot, previous) }.onFailure { failure.addSuppressed(it) }
                }
                throw failure
            } finally {
                reserved.forEach { activeShotImageActions.remove(it) }
            }
        }
        val skippedLocked = targetIdSet.size - orderedTargets.size
        buildString {
            append("已为 ${orderedTargets.size} 个同场分镜批量套用导演配置")
            if (applyWardrobeProgression) {
                append(if (includeUndressingStages) "（含 7 阶褪衣递进）" else "（含仪态阶梯递进）")
            }
            if (skippedLocked > 0) append("，跳过 $skippedLocked 个已锁定分镜")
        }
    }
}

/**
 * 竖屏条漫预演流中的轻量级单镜快捷微调（格高节奏 / 气泡停靠区）。
 */
suspend fun DramaRepository.quickUpdateShotWebtoonPreview(
    shot: StoryboardShot,
    panelRhythm: WebtoonPanelRhythm? = null,
    bubblePlacement: WebtoonBubblePlacement? = null
): Result<String> = withShotImageAction(shot.id) {
    withContext(Dispatchers.IO) {
        val latest = dao.getShot(shot.id)?.toDomain() ?: error("未找到分镜")
        requireShotEditable(latest)
        val previous = readShotImageSettings(latest)
        val updated = previous.copy(
            panelRhythm = panelRhythm ?: previous.panelRhythm,
            bubblePlacement = bubblePlacement ?: previous.bubblePlacement
        )
        if (updated != previous) {
            commitShotImageSettings(latest, previous, updated)
        }
        buildString {
            append("镜 #${latest.shotIndex} 已更新")
            if (panelRhythm != null) append(" · ${panelRhythm.label}")
            if (bubblePlacement != null) append(" · 气泡${bubblePlacement.label}")
        }
    }
}

/** 供 feature:studio 调用的人脸/肤色簇动态框选桥接，避免 UI 模块直接依赖 core:comic。 */
fun detectSemanticRepairFaceBox(imagePath: String): NormalizedMaskBox? {
    val file = File(imagePath.trim())
    if (!file.isFile || file.length() == 0L) return null
    return com.huangguo.drama.comic.ComicBubblePlacement.detectPrimaryFaceBox(file)
}
