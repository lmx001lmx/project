package com.huangguo.drama.data

import com.huangguo.drama.agent.AgentQualityInspector
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.data.remote.SlowMotionBeatItem
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import java.util.UUID
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.ExportDeliveryHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * 批量归档章节成功条目。
 */
data class ArchivedEpisodeEntry(
    val episodeId: String,
    val episodeNumber: Int,
    val episodeTitle: String,
    val sourceFilePath: String,
    val archivedFilePath: String,
    val bytesCopied: Long
)

/**
 * 批量归档漫画章节报告。
 */
data class BatchArchiveEpisodeReport(
    val projectId: String,
    val projectTitle: String,
    val outputDirPath: String,
    val requestedCount: Int,
    val succeededEpisodes: List<ArchivedEpisodeEntry>,
    val missingEpisodeIds: List<String>,
    val failedEpisodes: Map<String, String>,
    val totalBytesCopied: Long,
    val archiveZipPath: String = ""
) {
    val succeededCount: Int get() = succeededEpisodes.size
    val missingCount: Int get() = missingEpisodeIds.size
    val failedCount: Int get() = failedEpisodes.size
}

/**
 * 将指定章节内索引为 [fromIndex] 的分镜移动至 [toIndex]（均基于当前按 `shotIndex` 排序后的 0-based 位置），
 * 重新连续编排 1-based `shotIndex` 并原子持久化。
 */
suspend fun DramaRepository.reorderStoryboardShot(
    episodeId: String,
    fromIndex: Int,
    toIndex: Int
): Result<List<StoryboardShot>> = runWave8Catching {
    val cleanEpisodeId = episodeId.trim()
    require(cleanEpisodeId.isNotEmpty()) { "章节 ID 不能为空" }

    val orderedShots = observeEpisodeShots(cleanEpisodeId).first()
        .sortedBy { it.shotIndex }
    require(orderedShots.isNotEmpty()) { "当前章节暂无可重排的分镜" }
    require(fromIndex in orderedShots.indices) {
        "源位置索引越界: fromIndex=$fromIndex, total=${orderedShots.size}"
    }
    require(toIndex in orderedShots.indices) {
        "目标位置索引越界: toIndex=$toIndex, total=${orderedShots.size}"
    }

    val reordered = computeReorderedShots(
        shots = orderedShots,
        fromIndex = fromIndex,
        toIndex = toIndex,
        updatedAt = System.currentTimeMillis()
    )
    if (reordered != orderedShots) {
        replaceEpisodeShotsAtomically(cleanEpisodeId, reordered, orderedShots)
    }
    reordered
}

/**
 * 将 AI 单分镜改写提案应用至指定未锁定分镜并持久化。
 */
suspend fun DramaRepository.applySingleShotRewrite(
    shotId: String,
    visualPrompt: String,
    dialogue: String,
    expectedShot: StoryboardShot? = null,
    narration: String? = null,
    innerMonologue: String? = null,
    sfxText: String? = null,
    extraBubbles: List<WebtoonExtraBubble>? = null,
    proposal: ShotRewriteProposal? = null
): Result<StoryboardShot> = runWave8Catching {
    val cleanShotId = shotId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }

    val existing = dao.getShot(cleanShotId)?.toDomain()
        ?: error("未找到指定分镜: $cleanShotId")
    check(expectedShot == null || expectedShot == existing) { "改写期间分镜已变更，请重新生成提案" }
    require(!isShotLocked(existing.id)) { "已锁定的分镜不支持改写，请先解锁" }

    val resolvedVisualPrompt = visualPrompt.trim().ifEmpty { existing.visualPrompt }
    val resolvedDialogue = dialogue.trim()

    val updated = existing.copy(
        visualPrompt = resolvedVisualPrompt,
        dialogue = resolvedDialogue,
        narration = narration?.trim() ?: existing.narration,
        updatedAt = System.currentTimeMillis()
    )
    val (saved, edit) = lockedShotsMutex.withLock {
        runInRoomTransaction {
            check(dao.getShot(existing.id)?.toDomain() == existing && !isShotLocked(existing.id)) { "分镜已修改，请刷新后重试" }
            val before = dao.getEpisodeShots(existing.episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            val saved = checkNotNull(saveShotEditableFields(updated))
            val after = dao.getEpisodeShots(existing.episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
            saved to StoryboardEditStep("AI 改写分镜 #${existing.shotIndex}", before, after)
        }
    }
    if (!sfxText.isNullOrBlank() || !extraBubbles.isNullOrEmpty() || !innerMonologue.isNullOrBlank() || proposal != null) {
        runCatching {
            val prevSettings = readShotImageSettings(saved)
            val mergedSettings = prevSettings.copy(
                innerMonologue = innerMonologue?.trim()?.takeIf { it.isNotEmpty() } ?: prevSettings.innerMonologue,
                sfxText = sfxText?.trim()?.takeIf { it.isNotEmpty() } ?: prevSettings.sfxText,
                extraBubbles = extraBubbles?.filter { it.text.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: prevSettings.extraBubbles,
                microExpression = proposal?.microExpression ?: prevSettings.microExpression,
                detailInsertFocus = proposal?.detailInsertFocus ?: prevSettings.detailInsertFocus,
                spatialAnchor = proposal?.spatialAnchor ?: prevSettings.spatialAnchor,
                heightContrast = proposal?.heightContrast ?: prevSettings.heightContrast,
                wardrobeState = proposal?.wardrobeState ?: prevSettings.wardrobeState,
                povMode = proposal?.povMode ?: prevSettings.povMode,
                actionBeat = proposal?.actionBeat ?: prevSettings.actionBeat,
                eyeLine = proposal?.eyeLine ?: prevSettings.eyeLine,
                poseTemplateTag = proposal?.poseTemplateTag ?: prevSettings.poseTemplateTag,
                compositeLayout = proposal?.compositeLayout ?: prevSettings.compositeLayout,
                gutterTransition = proposal?.gutterTransition ?: prevSettings.gutterTransition
            )
            if (mergedSettings != prevSettings) {
                writeShotImageSettings(saved, mergedSettings)
            }
        }
    }
    undoRedoManager.recordEdit(edit)
    saved
}

/**
 * 将单个分镜原子替换为 3～5 格慢动作微镜头组镜，自动顺延后续镜号、写入每格导演/独白/音效配置并开启链式接续。
 */
suspend fun DramaRepository.applySlowMotionExpansion(
    shotId: String,
    beats: List<SlowMotionBeatItem>,
    expectedShot: StoryboardShot? = null
): Result<List<StoryboardShot>> = runWave8Catching {
    val cleanShotId = shotId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }
    require(beats.size in 2..5) { "慢动作微镜头数量需在 2～5 格之间" }

    val existing = dao.getShot(cleanShotId)?.toDomain()
        ?: error("未找到指定分镜: $cleanShotId")
    check(expectedShot == null || expectedShot == existing) { "扩镜期间原分镜已变化，请重试" }
    require(!isShotLocked(existing.id)) { "已锁定的分镜不支持慢动作扩镜，请先解锁" }

    val baseSettings = withContext(Dispatchers.IO) { readShotImageSettings(existing) }
    val ordered = observeEpisodeShots(existing.episodeId).first().sortedBy { it.shotIndex }
    val idx = ordered.indexOfFirst { it.id == existing.id }
    require(idx >= 0) { "当前章节中未找到该分镜" }

    val now = System.currentTimeMillis()
    val expandedShots = beats.mapIndexed { beatIdx, beat ->
        val newId = if (beatIdx == 0) existing.id else "shot_${UUID.randomUUID().toString().take(8)}"
        existing.copy(
            id = newId,
            scale = beat.scale,
            visualPrompt = beat.visualPrompt.trim().ifBlank { existing.visualPrompt },
            dialogue = beat.dialogue.trim(),
            narration = beat.narration.trim(),
            emotionMood = beat.emotionMood.trim().ifBlank { existing.emotionMood },
            keyframeLocalPath = if (beatIdx == 0) existing.keyframeLocalPath else "",
            status = if (beatIdx == 0) existing.status else ShotStatus.DRAFT,
            progressPercent = if (beatIdx == 0) existing.progressPercent else 0,
            errorMessage = "",
            updatedAt = now
        )
    }

    val updatedList = buildList {
        addAll(ordered.subList(0, idx))
        addAll(expandedShots)
        if (idx + 1 < ordered.size) addAll(ordered.subList(idx + 1, ordered.size))
    }.mapIndexed { pos, s ->
        val targetIndex = pos + 1
        if (s.shotIndex == targetIndex) s else s.copy(shotIndex = targetIndex, updatedAt = now)
    }

    replaceEpisodeShotsAtomically(existing.episodeId, updatedList, ordered)

    withContext(Dispatchers.IO) {
        expandedShots.forEachIndexed { beatIdx, newShot ->
            val beat = beats[beatIdx]
            val mergedSettings = baseSettings.copy(
                cameraAngle = beat.cameraAngle,
                panelRhythm = beat.panelRhythm,
                twoShotStaging = if (beat.twoShotStaging != TwoShotStaging.NONE) beat.twoShotStaging else baseSettings.twoShotStaging,
                wardrobeState = beat.wardrobeState,
                bubbleStyle = beat.bubbleStyle,
                sfxText = beat.sfxText.trim(),
                innerMonologue = beat.innerMonologue.trim(),
                povMode = beat.povMode,
                microExpression = beat.microExpression,
                detailInsertFocus = beat.detailInsertFocus,
                spatialAnchor = beat.spatialAnchor,
                heightContrast = beat.heightContrast,
                actionBeat = beat.actionBeat,
                eyeLine = beat.eyeLine,
                poseTemplateTag = beat.poseTemplateTag.ifBlank { baseSettings.poseTemplateTag },
                compositeLayout = beat.compositeLayout,
                gutterTransition = beat.gutterTransition,
                chainPreviousKeyframe = if (beatIdx > 0) true else baseSettings.chainPreviousKeyframe,
                denoiseStrength = if (beatIdx > 0) (baseSettings.denoiseStrength ?: 0.55f) else baseSettings.denoiseStrength,
                keyframeHistory = if (beatIdx == 0) baseSettings.keyframeHistory else emptyList()
            )
            runCatching { writeShotImageSettings(newShot, mergedSettings) }
        }
    }
    expandedShots
}

/**
 * 端到端单拍慢动作扩镜：结合前后相邻分镜调用 AI（未配置模型时自动走本地顶通慢放模板），
 * 将 1 镜拆解为 3～5 格微镜头组镜并原子落库。
 */
suspend fun DramaRepository.expandShotToSlowMotionBeats(
    shotId: String,
    beatCount: Int = 4,
    customInstruction: String = "",
    rewriter: SingleShotAiRewriter = SingleShotAiRewriter()
): Result<Int> = runWave8Catching {
    val cleanShotId = shotId.trim()
    require(cleanShotId.isNotEmpty()) { "分镜 ID 不能为空" }
    val safeCount = beatCount.coerceIn(3, 5)
    val target = dao.getShot(cleanShotId)?.toDomain() ?: error("未找到指定分镜")
    require(!isShotLocked(target.id)) { "已锁定的分镜不支持慢动作扩镜，请先解锁" }
    val project = dao.getProject(target.projectId)?.toDomain() ?: error("未找到所属项目")
    val episode = dao.getEpisode(target.episodeId)?.toDomain()
    val epShots = dao.getEpisodeShots(target.episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val idx = epShots.indexOfFirst { it.id == target.id }
    val chars = dao.getCharacters(project.id).map { it.toDomain() }
    val charNotes = chars.filter { it.id in target.characterIds }
        .joinToString("；") { "${it.name}：${it.appearancePrompt}" }
    val targetSettings = withContext(Dispatchers.IO) { runCatching { readShotImageSettings(target) }.getOrNull() }
    val scriptState = withContext(Dispatchers.IO) { runCatching { getProjectWebtoonScriptState(project.id) }.getOrNull() }
    val context = ShotRewriteContext(
        projectTitle = project.title,
        episodeTitle = episode?.title.orEmpty(),
        previousShot = epShots.getOrNull(idx - 1),
        currentShot = target,
        nextShot = epShots.getOrNull(idx + 1),
        characterNotes = charNotes,
        aspectRatio = project.aspectRatio,
        visualStyle = project.visualStyle,
        relationshipContext = scriptState?.relationships?.let { formatRelationshipCardsForPrompt(it) }.orEmpty(),
        actionBeat = targetSettings?.actionBeat ?: com.huangguo.drama.domain.model.WebtoonActionBeat.NONE,
        eyeLine = targetSettings?.eyeLine ?: com.huangguo.drama.domain.model.WebtoonEyeLine.NONE,
        poseTemplateTag = targetSettings?.poseTemplateTag.orEmpty(),
        compositeLayout = targetSettings?.compositeLayout ?: com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE,
        gutterTransition = targetSettings?.gutterTransition ?: com.huangguo.drama.domain.model.WebtoonGutterTransition.DEFAULT,
        tensionArcGuidance = scriptState?.tensionArcPreset?.takeIf { it != WebtoonTensionArcPreset.AUTO }?.let { "${it.label}：${it.promptGuidance}" }.orEmpty(),
        microExpression = targetSettings?.microExpression ?: WebtoonMicroExpression.NONE,
        detailInsertFocus = targetSettings?.detailInsertFocus ?: DetailInsertFocus.NONE,
        spatialAnchor = targetSettings?.spatialAnchor ?: TwoShotSpatialAnchor.AUTO,
        heightContrast = targetSettings?.heightContrast ?: TwoShotHeightContrast.AUTO,
        wardrobeState = targetSettings?.wardrobeState ?: WardrobeDishevelment.NEAT,
        povMode = targetSettings?.povMode ?: ShotPovMode.NONE
    )
    val targetModelName = withContext(Dispatchers.IO) {
        runCatching { configStore.imageConfigForShot(targetSettings?.profileId.orEmpty()).modelName }.getOrNull()
    }.orEmpty()
    val cloudSafetyTier = withContext(Dispatchers.IO) {
        runCatching { ComicBibleStore(sidecarRootDir).loadBible(project.id)?.cloudSafetyTier }.getOrNull()
    }
    val proposal = withScriptBilling(project.id) {
        val llmCfg = resolveLlmConfigForProject(project.id)
        rewriter.expandShotToSlowMotionBeats(
            config = llmCfg,
            context = context,
            beatCount = safeCount,
            customInstruction = customInstruction,
            targetModelName = targetModelName,
            cloudSafetyTier = cloudSafetyTier,
            budgetGate = { amount, label ->
                assertWithinBudget(project.id, amount, label)
            }
        ).getOrThrow()
    }
    val inserted = applySlowMotionExpansion(
        shotId = target.id,
        beats = proposal.beats,
        expectedShot = target
    ).getOrThrow()
    inserted.size
}


/** 复制选中章节的有效漫画导出文件，全部成功后才打包为 ZIP。 */
suspend fun DramaRepository.batchArchiveAssembledEpisodes(
    projectId: String,
    episodeIds: List<String>,
    outputDir: File
): Result<BatchArchiveEpisodeReport> = runWave8Catching {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    val project = dao.getProject(cleanProjectId)?.toDomain()
        ?: error("未找到指定项目: $cleanProjectId")

    val requestedIds = episodeIds.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()

    require(requestedIds.isNotEmpty()) { "请选择待归档章节" }

    withContext(Dispatchers.IO) {
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }
        check(outputDir.exists() && outputDir.isDirectory) {
            "归档输出目录不可用: ${outputDir.absolutePath}"
        }

        val succeeded = mutableListOf<ArchivedEpisodeEntry>()
        val missing = mutableListOf<String>()
        val failed = LinkedHashMap<String, String>()
        val usedFileNames = outputDir.list().orEmpty().mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val archivedVersions = mutableMapOf<String, Episode>()

        for (epId in requestedIds) {
            currentCoroutineContext().ensureActive()
            val episode = dao.getEpisodeReadRow(epId)?.episode?.toDomain()?.takeIf { it.projectId == cleanProjectId }
            if (episode == null) {
                missing += epId
                continue
            }
            val sourceFile = AgentQualityInspector.currentComicExport(
                cleanProjectId, episode, dao.getEpisodeShots(epId).map { it.toDomain() }
            )
            if (sourceFile == null) {
                missing += epId
                continue
            }

            val ext = sourceFile.extension.lowercase(Locale.ROOT)
            val baseName = buildArchiveEpisodeFileName(project.title, episode.episodeNumber, ext)
            var reserved: File? = null
            try {
                val destFile = reserveArchiveFile(outputDir, baseName, usedFileNames)
                reserved = destFile
                val tmpFile = File.createTempFile(".archive_", ".tmp", outputDir)
                try {
                    sourceFile.copyTo(tmpFile, overwrite = true)
                    check(tmpFile.length() > 0L && sourceFile.length() == tmpFile.length() &&
                        dao.getEpisodeReadRow(epId)?.episode?.toDomain() == episode) {
                        "归档期间漫画导出文件版本已变更"
                    }
                    check(tmpFile.renameTo(destFile)) { "归档文件写入失败" }
                } finally {
                    tmpFile.delete()
                }
                archivedVersions[epId] = episode
                succeeded += ArchivedEpisodeEntry(
                    episodeId = episode.id,
                    episodeNumber = episode.episodeNumber,
                    episodeTitle = episode.title,
                    sourceFilePath = sourceFile.absolutePath,
                    archivedFilePath = destFile.absolutePath,
                    bytesCopied = destFile.length().coerceAtLeast(0L)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed[epId] = e.message?.takeIf { it.isNotBlank() } ?: "归档复制失败"
            } finally {
                if (epId !in archivedVersions) reserved?.delete()
            }
        }

        check(succeeded.isNotEmpty()) {
            (failed.map { (id, reason) -> "$id：$reason" } + missing.map { "$it：章节缺失或漫画导出文件无效、已过期" })
                .joinToString("；", prefix = "没有可归档漫画导出文件：")
        }
        val archivedFiles = succeeded.map { File(it.archivedFilePath) }
            .filter { it.exists() && it.isFile && it.canRead() && it.length() > 0L }
        val archiveZipPath = if (succeeded.size == requestedIds.size) {
            check(archivedFiles.size == requestedIds.size) { "部分归档文件已丢失" }
            val safeProject = sanitizeArchiveFilenameSegment(project.title, fallback = "project")
            val outputZip = reserveArchiveFile(outputDir, "${safeProject}_archive_${archivedFiles.size}ep.zip", usedFileNames)
            try {
                ExportDeliveryHelper.streamPackFilesToStoredZip(archivedFiles, outputZip).getOrThrow()
                java.util.zip.ZipFile(outputZip).use { zip ->
                    val expected = succeeded.associate { File(it.archivedFilePath).name to it.bytesCopied }
                    check(zip.size() == requestedIds.size && expected.size == requestedIds.size &&
                        expected.all { (name, bytes) -> bytes > 0L && zip.getEntry(name)?.size == bytes }) { "ZIP 清单与所选章节不一致" }
                }
                check(archivedVersions.all { (id, version) ->
                    dao.getEpisodeReadRow(id)?.episode?.toDomain() == version && AgentQualityInspector.currentComicExport(
                        project.id, version, dao.getEpisodeShots(id).map { it.toDomain() }
                    ) != null
                }) { "打包期间漫画导出文件已变更" }
                outputZip.absolutePath
            } catch (e: Exception) {
                outputZip.delete()
                throw e
            }
        } else {
            ""
        }

        aggregateBatchArchiveReport(
            projectId = project.id,
            projectTitle = project.title,
            outputDir = outputDir,
            requestedCount = requestedIds.size,
            succeeded = succeeded,
            missing = missing,
            failed = failed,
            archiveZipPath = archiveZipPath
        )
    }
}

fun computeReorderedShots(
    shots: List<StoryboardShot>,
    fromIndex: Int,
    toIndex: Int,
    updatedAt: Long = System.currentTimeMillis()
): List<StoryboardShot> {
    require(shots.isNotEmpty()) { "分镜列表不能为空" }
    require(fromIndex in shots.indices) {
        "源位置索引越界: fromIndex=$fromIndex, size=${shots.size}"
    }
    require(toIndex in shots.indices) {
        "目标位置索引越界: toIndex=$toIndex, size=${shots.size}"
    }

    val mutable = shots.toMutableList()
    if (fromIndex != toIndex) {
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
    }
    return mutable.mapIndexed { idx, shot ->
        val expectedShotIndex = idx + 1
        if (shot.shotIndex == expectedShotIndex && (fromIndex == toIndex || idx != toIndex)) {
            shot
        } else {
            shot.copy(shotIndex = expectedShotIndex, updatedAt = updatedAt)
        }
    }
}

fun sanitizeArchiveFilenameSegment(
    raw: String,
    fallback: String = "project",
    maxLength: Int = 48
): String {
    val replaced = raw.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F\\x7F\\s]+"), "_")
        .replace(Regex("[^\\u3400-\\u9FFFA-Za-z0-9._-]"), "_")
        .replace(Regex("_+"), "_")
        .trim('_', '.')
    val clipped = if (maxLength > 0 && replaced.length > maxLength) {
        replaced.take(maxLength).trim('_', '.')
    } else {
        replaced
    }
    return clipped.ifEmpty { fallback }
}

fun formatEpisodeCode(episodeNumber: Int): String =
    "EP${episodeNumber.coerceAtLeast(1).toString().padStart(2, '0')}"

fun buildArchiveEpisodeFileName(
    projectTitle: String,
    episodeNumber: Int,
    extension: String = "pdf"
): String {
    val safeProject = sanitizeArchiveFilenameSegment(projectTitle, fallback = "project")
    val safeExt = extension.trim().trimStart('.').lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]"), "")
        .ifEmpty { "pdf" }
    return "${safeProject}_${formatEpisodeCode(episodeNumber)}.$safeExt"
}

fun allocateUniqueArchiveFileName(
    projectTitle: String,
    episodeNumber: Int,
    extension: String = "pdf",
    usedNames: MutableSet<String>
): String = uniqueArchiveName(buildArchiveEpisodeFileName(projectTitle, episodeNumber, extension), usedNames)

private fun reserveArchiveFile(directory: File, name: String, usedNames: MutableSet<String>): File {
    while (true) {
        val file = File(directory, uniqueArchiveName(name, usedNames))
        if (file.createNewFile()) return file
    }
}

private fun uniqueArchiveName(baseFileName: String, usedNames: MutableSet<String>): String {
    if (usedNames.add(baseFileName.lowercase(Locale.ROOT))) {
        return baseFileName
    }
    val dotIdx = baseFileName.lastIndexOf('.')
    val stem = if (dotIdx > 0) baseFileName.substring(0, dotIdx) else baseFileName
    val ext = if (dotIdx > 0) baseFileName.substring(dotIdx) else ""
    var suffix = 2
    while (true) {
        val candidate = "${stem}_${suffix}$ext"
        if (usedNames.add(candidate.lowercase(Locale.ROOT))) {
            return candidate
        }
        suffix++
    }
}

fun aggregateBatchArchiveReport(
    projectId: String,
    projectTitle: String,
    outputDir: File,
    requestedCount: Int,
    succeeded: List<ArchivedEpisodeEntry>,
    missing: List<String>,
    failed: Map<String, String>,
    archiveZipPath: String = ""
): BatchArchiveEpisodeReport {
    val totalBytes = succeeded.sumOf { it.bytesCopied.coerceAtLeast(0L) }
    return BatchArchiveEpisodeReport(
        projectId = projectId,
        projectTitle = projectTitle,
        outputDirPath = outputDir.absolutePath,
        requestedCount = requestedCount.coerceAtLeast(0),
        succeededEpisodes = succeeded.toList(),
        missingEpisodeIds = missing.toList(),
        failedEpisodes = LinkedHashMap(failed),
        totalBytesCopied = totalBytes,
        archiveZipPath = archiveZipPath
    )
}

private inline fun <T> runWave8Catching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

/**
 * 解析单格改写/慢动作扩镜所需的生图模型名与云端安全档位（用于自然语言生图模型的安全转译）。
 */
suspend fun DramaRepository.resolveShotRewriteModelContext(
    shotId: String
): Pair<String, WebtoonCloudSafetyTier?> = withContext(Dispatchers.IO) {
    val cleanId = shotId.trim()
    if (cleanId.isEmpty()) return@withContext "" to null
    val shot = dao.getShot(cleanId)?.toDomain() ?: return@withContext "" to null
    val settings = runCatching { readShotImageSettings(shot) }.getOrNull()
    val modelName = runCatching {
        configStore.imageConfigForShot(settings?.profileId.orEmpty()).modelName
    }.getOrNull().orEmpty()
    val safetyTier = runCatching {
        ComicBibleStore(sidecarRootDir).loadBible(shot.projectId)?.cloudSafetyTier
    }.getOrNull()
    modelName to safetyTier
}
