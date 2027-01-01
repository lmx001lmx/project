package com.huangguo.drama.data
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.data.local.DramaDao
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.local.SeedDataFactory
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import android.content.Context
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.createHighConcurrencyConnectionPool
import com.huangguo.drama.data.remote.createHighConcurrencyOkHttpDispatcher
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.remote.ImageHostUploader
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.data.remote.PreflightAgentSlots
import com.huangguo.drama.data.remote.PreflightProfile
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.data.remote.ComfyUiImageClient
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import android.os.StatFs
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.serialization.Serializable
import java.io.InputStream
import java.util.Locale

import com.huangguo.drama.data.DramaRepository.Companion.LIVE_ACTION_VISUAL_STYLE
import com.huangguo.drama.data.DramaRepository.Companion.MAX_SHOT_TAKE_HISTORY
import com.huangguo.drama.data.DramaRepository.Companion.MAX_HTML_INLINE_IMAGE_BYTES
import com.huangguo.drama.data.DramaRepository.Companion.parseDialogueTurns

internal suspend fun DramaRepository.resolveLlmConfigForProjectCoreImpl(projectId: String): LlmModelConfig {
    return configStore.getLlmConfig()
}

internal suspend fun DramaRepository.resolveImageConfigForProjectCoreImpl(projectId: String): ImageModelConfig {
    val override = kotlinx.coroutines.currentCoroutineContext()[com.huangguo.drama.agent.ImageExecutionOverrideConfig]
    if (override != null) return override.image
    val base = configStore.getImageConfig()
    val routing = projectModelRoutingStore.getRouting(projectId) ?: return base
    return configStore.resolveImageConfigForProjectRouting(routing, base)
}

internal suspend fun DramaRepository.resolveImageConfigForPanelOverrideCoreImpl(modelOverride: String, fallback: ImageModelConfig): ImageModelConfig {
    return configStore.resolveImageConfigForOverride(modelOverride, fallback)
}

internal suspend fun DramaRepository.resolveFallbackImageConfigCoreImpl(fallback: ImageModelConfig): ImageModelConfig? {
    return configStore.resolveFallbackImageConfig(fallback)
}

internal suspend fun DramaRepository.generateScriptAndStoryboardCoreImpl(
    projectId: String,
    premise: String,
    episodeCount: Int,
    shotsPerEpisode: Int
): ScriptGenerationOutput =
    generateScriptAndStoryboardImpl(projectId, premise, episodeCount, shotsPerEpisode)

internal suspend fun DramaRepository.generateNextEpisodeCoreImpl(projectId: String): Result<Episode> = generateNextEpisodeImpl(projectId)

internal suspend fun DramaRepository.importNovelAndSplitEpisodesCoreImpl(
    projectId: String,
    novelText: String,
    targetEpisodeCount: Int = 3,
    targetShotCount: Int = 0
): Result<List<Episode>> =
    importNovelAndSplitEpisodesImpl(projectId, novelText, targetEpisodeCount, targetShotCount)

internal suspend fun DramaRepository.importNovelBookCoreImpl(
    projectId: String,
    book: ParsedNovelBook
): Result<List<Episode>> =
    importNovelBookImpl(projectId, book)

internal suspend fun DramaRepository.importNovelFileCoreImpl(
    projectId: String,
    file: File
): Result<ParsedNovelBook> =
    importNovelFileImpl(projectId, file)

internal suspend fun DramaRepository.adaptImportedChapterFaithfullyCoreImpl(
    episodeId: String,
    targetShotCount: Int = 0,
    revisionFeedback: String = "",
    onlyIfEmpty: Boolean = false,
    expectedProjectId: String? = null,
    expectedInput: ChapterAdaptationInput? = null
): Result<List<StoryboardShot>> =
    adaptImportedChapterFaithfullyImpl(
        episodeId = episodeId,
        targetShotCount = targetShotCount,
        revisionFeedback = revisionFeedback,
        onlyIfEmpty = onlyIfEmpty,
        expectedProjectId = expectedProjectId,
        expectedInput = expectedInput
    )

internal suspend fun DramaRepository.batchAdaptChaptersFaithfullyCoreImpl(
    projectId: String,
    episodeIds: List<String> = emptyList(),
    targetShotCount: Int = 0,
    maxConcurrency: Int = 1,
    onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
): Result<Int> =
    batchAdaptChaptersFaithfullyImpl(projectId, episodeIds, targetShotCount, maxConcurrency, onProgress)

internal suspend fun DramaRepository.extractStoryBibleFromNovelCoreImpl(projectId: String): Result<Pair<Int, Int>> =
    extractStoryBibleFromNovelImpl(projectId)

internal fun DramaRepository.buildStratifiedNovelSampleCoreImpl(
    episodes: List<Episode>,
    fallbackLogline: String,
    maxChars: Int = 12_000
): String =
    buildStratifiedNovelSampleImpl(episodes, fallbackLogline, maxChars)

internal suspend fun DramaRepository.generateCharacterPortraitCoreImpl(characterId: String): Result<CharacterAsset> =
    generateCharacterPortraitImpl(characterId)

internal suspend fun DramaRepository.generateSceneConceptArtCoreImpl(sceneId: String): Result<SceneAsset> =
    generateSceneConceptArtImpl(sceneId)

internal suspend fun DramaRepository.generateAllProjectCharacterPortraitsAndScenesCoreImpl(
    projectId: String,
    onProgress: (String) -> Unit = {}
): Result<Pair<Int, Int>> =
    generateAllProjectCharacterPortraitsAndScenesImpl(projectId, onProgress)

internal suspend fun DramaRepository.batchGenerateProjectVisualAssetsCoreImpl(
    projectId: String,
    onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
): Result<Pair<Int, Int>> =
    batchGenerateProjectVisualAssetsImpl(projectId, onProgress)

internal suspend fun DramaRepository.resolveImageGenerationConcurrencyCoreImpl(): Int =
    configStore.resolveImageGenerationConcurrency()

internal suspend fun DramaRepository.resolveImageGenerationFailureThresholdCoreImpl(): Int =
    configStore.resolveImageGenerationFailureThreshold()

internal suspend fun DramaRepository.batchGenerateShotKeyframesCoreImpl(
    shotIds: List<String>,
    useFallbackModel: Boolean = false
): BatchShotGenerationResult =
    batchGenerateShotKeyframesImpl(shotIds, useFallbackModel = useFallbackModel)

internal suspend fun DramaRepository.generateShotKeyframeCoreImpl(shotId: String): Result<StoryboardShot> =
    generateShotKeyframeImpl(shotId)

internal suspend fun DramaRepository.repairShotRegionCoreImpl(
    shotId: String,
    instruction: String,
    denoiseStrength: Float? = null,
    maskLocalPath: String? = null,
    wardrobeEdit: WardrobeDishevelment? = null
): Result<StoryboardShot> = repairShotRegionImpl(shotId, instruction, denoiseStrength, maskLocalPath, wardrobeEdit)

internal suspend fun DramaRepository.generateShotKeyframeCandidatesCoreImpl(
    shotId: String,
    count: Int
): Result<Int> = generateShotKeyframeCandidatesImpl(shotId, count)

/**
 * 成图后一键人脸/眼神精修（ADetailer 风格低重绘幅度精修，自动留存原图历史支持回退）。
 */
internal suspend fun DramaRepository.refineShotFaceDetailCoreImpl(
    shotId: String,
    denoiseStrength: Float = 0.32f
): Result<StoryboardShot> = repairShotRegionImpl(
    shotId = shotId,
    instruction = "ADetailer face and eyes high-detail refinement: crisp expressive glossy webtoon eyes, delicate eyelashes, clean facial symmetry, refined lips and luminous soft skin shading; strictly preserve original composition, pose, camera angle, clothing, lighting and background",
    denoiseStrength = denoiseStrength.coerceIn(0.15f, 0.50f),
    maskLocalPath = null
)

/**
 * 按语义框选预设一键局部精修（修脸/修眼神/修手/修领口锁骨/修衣褶/绯红微汗）。
 */
internal suspend fun DramaRepository.refineShotBySemanticPresetCoreImpl(
    shotId: String,
    preset: com.huangguo.drama.domain.model.WebtoonRepairSemanticPreset,
    maskLocalPath: String? = null
): Result<StoryboardShot> {
    var tempAutoMask: File? = null
    return try {
        val effectiveMask = maskLocalPath?.takeIf { it.isNotBlank() } ?: withContext(Dispatchers.IO) {
            val shot = dao.getShot(shotId)?.toDomain() ?: return@withContext null
            val srcFile = File(shot.keyframeLocalPath.trim()).takeIf { it.isFile && it.length() > 0L }
                ?: return@withContext null
            val faceBox = com.huangguo.drama.comic.ComicBubblePlacement.detectPrimaryFaceBox(srcFile)
            val targetBox = preset.resolveBoxAroundFace(faceBox)
            val outMask = File.createTempFile("auto_semantic_mask_", ".png", srcFile.parentFile)
            if (com.huangguo.drama.comic.ComicBubblePlacement.renderSemanticMaskPng(srcFile, targetBox, outMask)) {
                tempAutoMask = outMask
                outMask.absolutePath
            } else {
                outMask.delete()
                null
            }
        }
        repairShotRegionImpl(
            shotId = shotId,
            instruction = preset.instruction,
            denoiseStrength = preset.recommendedDenoise.coerceIn(0.15f, 0.50f),
            maskLocalPath = effectiveMask
        )
    } finally {
        tempAutoMask?.let { runCatching { it.delete() } }
    }
}

/**
 * 批量一键人脸/眼神精修（自动跳过未出图或已锁定分镜，每镜独立留存旧图历史）。
 */
internal suspend fun DramaRepository.batchRefineShotFaceDetailsCoreImpl(
    shotIds: Collection<String>,
    denoiseStrength: Float = 0.32f
): Result<Pair<Int, Int>> = runSuspendCatching {
    val locked = getLockedShotIds()
    val eligibleIds = withContext(Dispatchers.IO) {
        shotIds.map { it.trim() }
            .filter { it.isNotEmpty() && it !in locked }
            .distinct()
            .filter { id ->
                val shot = dao.getShot(id)?.toDomain()
                shot != null && shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
            }
    }
    require(eligibleIds.isNotEmpty()) { "选中的分镜均未出图或已锁定，无法批量修脸" }
    var succeeded = 0
    var failed = 0
    for (id in eligibleIds) {
        val res = refineShotFaceDetail(id, denoiseStrength)
        if (res.isSuccess) succeeded++ else failed++
    }
    succeeded to failed
}

/**
 * 在指定分镜之后快速插入一格「情绪特写 / 呼吸留白格」，自动继承当前场次、角色、光影与仪态状态。
 */
internal suspend fun DramaRepository.insertWebtoonEmotionInsertAfterCoreImpl(
    afterShotId: String
): Result<StoryboardShot> = runSuspendCatching {
    val anchorShot = withContext(Dispatchers.IO) {
        dao.getShot(afterShotId)?.toDomain()
    } ?: error("未找到基准分镜")
    val anchorSettings = withContext(Dispatchers.IO) { readShotImageSettings(anchorShot) }
    val inserted = insertStoryboardShot(
        episodeId = anchorShot.episodeId,
        afterShotNumber = anchorShot.shotIndex,
        visualPrompt = "情绪呼吸留白特写：放大人物微表情、眼神光与指尖/衣领细节，延续上一镜光影与情绪张力"
    ).getOrThrow()

    val enriched = inserted.copy(
        scale = ShotScale.ECU,
        sceneId = anchorShot.sceneId,
        characterIds = anchorShot.characterIds,
        emotionMood = anchorShot.emotionMood.ifBlank { "情绪留白" },
        providerId = anchorShot.providerId,
        updatedAt = System.currentTimeMillis()
    )
    withContext(Dispatchers.IO) {
        episodeShotMutationLock(anchorShot.episodeId).withLock {
            runInRoomTransaction {
                dao.upsertShot(enriched.toEntity())
                dao.invalidateEpisodeExport(anchorShot.episodeId)
            }
            writeShotImageSettings(
                enriched,
                ShotImageSettings(
                    cameraAngle = ShotCameraAngle.DETAIL_INSERT,
                    panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
                    lightingPreset = anchorSettings.lightingPreset,
                    wardrobeState = anchorSettings.wardrobeState,
                    bubbleStyle = WebtoonBubbleStyle.MONOLOGUE_GRADIENT,
                    chainPreviousKeyframe = true,
                    denoiseStrength = 0.55f,
                    loraOverrides = anchorSettings.loraOverrides,
                    aspectRatioOverride = ShotImageSettings.ASPECT_RATIO_AUTO_BY_RHYTHM
                )
            )
        }
    }
    enriched
}

internal suspend fun DramaRepository.uploadLocalImageToHostCoreImpl(imageFile: File): Result<String> = runSuspendCatching {
    val uploader = imageHostUploader ?: error("图床上传服务未初始化")
    val fileValid = withContext(Dispatchers.IO) {
        imageFile.exists() && imageFile.isFile && imageFile.length() > 0L
    }
    require(fileValid) { "本地图片文件不存在或为空" }
    val hostCfg = configStore.getImageHostConfig()
    require(isImageHostReady(hostCfg)) { "请先在「模型与我」中配置图床上传 URL 或切换至免配置免费图床" }
    uploader.uploadImage(hostCfg, imageFile)
}

internal suspend fun DramaRepository.exportProjectBackupJsonCoreImpl(
    projectId: String,
    outputDir: File? = null
): Result<ProjectBackupSummary> =
    exportProjectBackupJsonImpl(projectId, outputDir)

internal suspend fun DramaRepository.importProjectBackupJsonCoreImpl(backupFile: File): Result<DramaProject> =
    importProjectBackupJsonImpl(backupFile)

internal suspend fun DramaRepository.checkProjectLongFormReadinessCoreImpl(projectId: String): List<PreflightCheckItem> {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val llmConfig = resolveLlmConfigForProject(projectId)
    return ProductionPreflightChecker().checkLongFormReadiness(
        project = project,
        llmConfig = llmConfig
    )
}

internal suspend fun DramaRepository.duplicateProjectCoreImpl(projectId: String): Result<DramaProject> = duplicateProjectImpl(projectId)

internal suspend fun DramaRepository.exportPortableProjectZipCoreImpl(projectId: String): Result<File> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "proj" }
    val outputZipFile = withContext(Dispatchers.IO) {
        val backupDir = File(exportsDir, "backups").apply { if (!exists()) mkdirs() }
        File(backupDir, "huangguo_portable_${safeId}_${System.currentTimeMillis()}.zip")
    }
    exportPortableProjectArchive(projectId, outputZipFile).getOrThrow()
}

internal suspend fun DramaRepository.exportPortableProjectArchiveCoreImpl(
    projectId: String,
    outputZipFile: File
): Result<File> =
    exportPortableProjectArchiveImpl(projectId, outputZipFile)

internal suspend fun DramaRepository.importPortableProjectZipCoreImpl(zipFile: File): Result<DramaProject> =
    importPortableProjectArchive(zipFile)

internal suspend fun DramaRepository.importPortableProjectArchiveCoreImpl(zipFile: File): Result<DramaProject> =
    importPortableProjectArchiveImpl(zipFile)

internal suspend fun DramaRepository.exportStoryboardScriptMarkdownCoreImpl(
    projectId: String,
    episodeId: String? = null
): Result<File> =
    exportStoryboardScriptMarkdownImpl(projectId, episodeId)

internal suspend fun DramaRepository.enqueueBatchAdaptChaptersWorkCoreImpl(
    projectId: String,
    episodeIds: List<String> = emptyList(),
    targetShotCount: Int = 8,
    maxConcurrency: Int = 1,
    policy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT
): String {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
    val resolvedContext = appContext
        ?: runCatching { EngineRuntimeBridge.storageHost?.applicationContextOrNull }.getOrNull()
        ?: error("Application Context 未初始化，无法派发后台批量拆解任务")
    val scheduler = checkNotNull(EngineRuntimeBridge.batchWorkScheduler) { "后台任务调度器未初始化" }
    return scheduler.enqueueBatchAdaptChapters(
        context = resolvedContext,
        projectId = cleanProjectId,
        episodeIds = episodeIds,
        targetShotCount = targetShotCount,
        maxConcurrency = maxConcurrency,
        policy = policy
    )
}

internal suspend fun DramaRepository.cleanupCompletedEpisodeTempCacheCoreImpl(projectId: String): Result<Long> =
    cleanupCompletedEpisodeTempCacheImpl(projectId)

internal suspend fun DramaRepository.inspectStorageUsageCoreImpl(): StorageUsageReport = inspectStorageUsageImpl()

internal suspend fun DramaRepository.cleanupOrphanedTempFilesCoreImpl(): Result<Long> = cleanupOrphanedTempFilesImpl()

internal suspend fun DramaRepository.setActiveDefaultProviderCoreImpl(providerId: String) {
    configStore.setActiveDefaultProvider(providerId)
}

internal suspend fun DramaRepository.saveLlmConfigCoreImpl(config: LlmModelConfig) {
    configStore.saveLlmConfig(config)
}

internal suspend fun DramaRepository.saveImageConfigCoreImpl(config: ImageModelConfig) {
    configStore.saveImageConfig(config)
}



internal suspend fun DramaRepository.saveImageHostConfigCoreImpl(config: ImageHostConfig) {
    configStore.saveImageHostConfig(config)
}

internal suspend fun DramaRepository.clearTaskLogsCoreImpl() {
    dao.clearTaskLogs()
}

internal suspend fun DramaRepository.clearModelCallLogsCoreImpl(): Int {
    val currentCount = dao.observeTaskLogs().first().size
    dao.clearTaskLogs()
    return currentCount
}

internal suspend fun DramaRepository.probeLlmConnectivityCoreImpl(draft: LlmModelConfig? = null): Result<String> = runSuspendCatching {
    val cfg = draft ?: configStore.getLlmConfig()
    val rawBase = cfg.baseUrl.trim()
    val rawKey = cfg.apiKey.trim()
    if (rawBase.startsWith("local://", ignoreCase = true) || (rawKey.isBlank() && rawBase.isNotBlank())) {
        return@runSuspendCatching "当前处于本地编剧兜底模式（未配置远端 API Key），离线拆解可用"
    }
    require(rawBase.isNotBlank()) { "LLM Base URL 未配置，请填写远端接口地址" }
    require(rawKey.isNotBlank()) { "LLM API Key 未配置，请填写有效密钥" }
    require(
        rawBase.startsWith("http://", ignoreCase = true) ||
            rawBase.startsWith("https://", ignoreCase = true)
    ) { "LLM Base URL 格式无效，必须以 http:// 或 https:// 开头" }

    val normalizedBase = httpSupport.normalizeBaseUrl(rawBase)
    val probeUrl = if (normalizedBase.endsWith("/models", ignoreCase = true)) {
        normalizedBase
    } else {
        "$normalizedBase/models"
    }
    val res = httpSupport.probeEndpoint(
        url = probeUrl,
        headers = mapOf("Authorization" to "Bearer $rawKey")
    )
    if (!res.success) {
        error("LLM 连通探测失败：${res.message}")
    }
    val modelLabel = cfg.modelName.trim().ifBlank { "默认模型" }
    "LLM 连通正常（$modelLabel）：${res.message}"
}

internal suspend fun DramaRepository.probeImageConnectivityCoreImpl(draft: ImageModelConfig? = null): Result<String> = runSuspendCatching {
    val cfg = draft ?: configStore.getImageConfig()
    val rawBase = cfg.baseUrl.trim()
    val rawKey = cfg.apiKey.trim()
    if (cfg.providerType == ImageProviderType.LOCAL_KEYFRAME ||
        rawBase.startsWith("local://", ignoreCase = true)
    ) {
        return@runSuspendCatching "已选择本地演练画稿，无需 API Key 或云端连接"
    }
    if (cfg.providerType == ImageProviderType.COMFYUI) {
        require(
            rawBase.startsWith("http://", ignoreCase = true) ||
                rawBase.startsWith("https://", ignoreCase = true)
        ) { "ComfyUI Base URL 格式无效，必须以 http:// 或 https:// 开头" }
        val workflowNote = if (cfg.comfyUi.workflowJson.isNotBlank()) {
            val summary = ComfyUiWorkflowBuilder.inspectWorkflow(cfg.comfyUi.workflowJson).getOrThrow()
            "；模板校验通过（${summary.describe()}）"
        } else {
            "；使用内置默认工作流"
        }
        val res = ComfyUiImageClient(httpSupport, ProviderCircuitBreaker.shared).probe(cfg)
        if (!res.success) {
            error("ComfyUI 连通探测失败：${res.message}")
        }
        return@runSuspendCatching "${res.message}$workflowNote"
    }
    require(rawBase.isNotBlank()) { "漫画绘图 Base URL 未配置，请填写远端接口地址" }
    require(rawKey.isNotBlank()) { "漫画绘图 API Key 未配置，请填写有效密钥" }
    require(
        rawBase.startsWith("http://", ignoreCase = true) ||
            rawBase.startsWith("https://", ignoreCase = true)
    ) { "漫画绘图 Base URL 格式无效，必须以 http:// 或 https:// 开头" }

    val normalizedBase = httpSupport.normalizeBaseUrl(rawBase)
    val probeUrl = when (cfg.providerType) {
        ImageProviderType.OPENAI_COMPAT -> {
            if (normalizedBase.endsWith("/models", ignoreCase = true)) {
                normalizedBase
            } else {
                "$normalizedBase/models"
            }
        }
        ImageProviderType.DASHSCOPE_WANX_IMG -> normalizedBase
        ImageProviderType.COMFYUI -> "$normalizedBase/system_stats"
        ImageProviderType.LOCAL_KEYFRAME -> normalizedBase
    }
    val res = httpSupport.probeEndpoint(
        url = probeUrl,
        headers = mapOf("Authorization" to "Bearer $rawKey")
    )
    if (!res.success) {
        error("漫画绘图连通探测失败（${cfg.providerType.displayName}）：${res.message}")
    }
    "漫画绘图连通正常（${cfg.providerType.displayName}）：${res.message}"
}


internal suspend fun DramaRepository.probeImageHostConnectivityCoreImpl(draft: ImageHostConfig? = null): Result<String> = runSuspendCatching {
    val cfg = draft ?: configStore.getImageHostConfig()
    if (cfg.mode == ImageHostMode.LITTERBOX_FREE) {
        return@runSuspendCatching "免费图床无需配置，未执行上传测试。上传的图片可通过公网链接访问 24 小时，请勿上传敏感图片。"
    }
    val rawUrl = cfg.uploadUrl.trim()
    require(rawUrl.isNotBlank()) { "图床上传地址未配置，请填写有效的 Upload URL" }
    require(
        rawUrl.startsWith("http://", ignoreCase = true) ||
            rawUrl.startsWith("https://", ignoreCase = true)
    ) { "图床上传地址格式无效，必须以 http:// 或 https:// 开头" }

    val headers = if (
        cfg.mode == ImageHostMode.CUSTOM_MULTIPART &&
        cfg.apiKey.isNotBlank() &&
        cfg.authHeaderName.isNotBlank()
    ) {
        mapOf(cfg.authHeaderName.trim() to "${cfg.authValuePrefix}${cfg.apiKey.trim()}")
    } else {
        emptyMap()
    }
    val res = httpSupport.probeEndpoint(
        url = rawUrl,
        headers = headers
    )
    if (!res.success) {
        error("图床连通探测失败（${cfg.mode.displayName}）：${res.message}")
    }
    "图床连通正常（${cfg.mode.displayName}）：${res.message}"
}

internal suspend fun DramaRepository.importNovelDocxAsProjectCoreImpl(
    inputStream: InputStream,
    defaultTitle: String,
    genre: DramaGenre = DramaGenre.NOVEL_GENERAL,
    aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio
): Result<DramaProject> =
    importNovelDocxAsProjectImpl(inputStream, defaultTitle, genre, aspectRatio)

internal suspend fun DramaRepository.importNovelMarkdownAsProjectCoreImpl(
    rawText: String,
    defaultTitle: String,
    genre: DramaGenre = DramaGenre.NOVEL_GENERAL,
    aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio
): Result<DramaProject> =
    importNovelMarkdownAsProjectImpl(rawText, defaultTitle, genre, aspectRatio)

internal suspend fun DramaRepository.exportStoryboardHtmlCoreImpl(episodeId: String): Result<File> = exportStoryboardHtmlImpl(episodeId)

internal suspend fun DramaRepository.duplicateStoryboardShotCoreImpl(shotId: String,
    onCommitted: (StoryboardEditStep) -> Unit = {}): Result<StoryboardShot> = runSuspendCatching {
    require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
    val source = dao.getShot(shotId)?.toDomain() ?: error("未找到源分镜")
    requireShotEditable(source)
    val episodeShots = dao.getEpisodeShots(source.episodeId)
        .map { it.toDomain() }
        .sortedBy { it.shotIndex }
    val sourcePos = episodeShots.indexOfFirst { it.id == source.id }
    val insertPos = if (sourcePos >= 0) sourcePos + 1 else episodeShots.size
    val now = System.currentTimeMillis()
    val newShotId = "shot_${UUID.randomUUID().toString().replace("-", "").take(10)}"
    val cloned = source.copy(
        id = newShotId,
        shotIndex = insertPos + 1,
        status = ShotStatus.DRAFT,
        progressPercent = 0,
        remoteTaskId = "",
        keyframeLocalPath = "",
        errorMessage = "",
        remotePollEndpoint = "",
        updatedAt = now
    )
    val merged = episodeShots.toMutableList().apply {
        add(insertPos, cloned)
    }
    val renumbered = merged.mapIndexed { idx, shot ->
        val targetIdx = idx + 1
        if (shot.shotIndex == targetIdx && shot.id != newShotId) {
            shot
        } else {
            shot.copy(shotIndex = targetIdx, updatedAt = now)
        }
    }
    check(episodeShots.getOrNull(sourcePos) == source) { "源分镜已修改，请重试" }
    replaceEpisodeShotsAtomically(source.episodeId, renumbered, episodeShots)
    onCommitted(StoryboardEditStep("克隆分镜 #${source.shotIndex}", episodeShots, renumbered))
    renumbered.first { it.id == newShotId }
}
