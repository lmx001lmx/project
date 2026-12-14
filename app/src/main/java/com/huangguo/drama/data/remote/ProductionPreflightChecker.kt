package com.huangguo.drama.data.remote

import com.huangguo.drama.LanOnlyCleartextInterceptor
import com.huangguo.drama.lanOnlyCleartext
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.domain.PromptSafetyLintChecker
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import kotlin.coroutines.coroutineContext
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

enum class PreflightStatus {
    READY,
    LOCAL_FALLBACK,
    WARN,
    ERROR
}

data class PreflightCheckItem(
    val stage: String,
    val providerName: String,
    val status: PreflightStatus,
    val latencyMs: Long = 0L,
    val detail: String,
    val actionHint: String = ""
)

typealias PreflightItem = PreflightCheckItem
typealias PreflightIssue = PreflightCheckItem

data class PreflightReport(
    val overallScore: Int,
    val readyForCloudProduction: Boolean,
    val checkedAt: Long,
    val items: List<PreflightCheckItem>,
    val summary: String
)

/**
 * 真实 API 全链路联调体检引擎：
 * 依次诊断 6 大生产环节（编剧 LLM、文生图、云端视频+容灾、情感配音 TTS、图床外链、唇形同步），
 * 并支持针对长篇小说真人长视频项目执行画幅、旁白音色、全书故事圣经与忠实拆章就绪度检查。
 */
class ProductionPreflightChecker(
    httpClient: OkHttpClient = defaultPreflightClient()
) {
    private val probeClient: OkHttpClient = httpClient.newBuilder()
        .lanOnlyCleartext()
        .sameOriginRedirects()
        .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    suspend fun runPreflightCheck(
        videoConfig: VideoModelConfig,
        backupVideoConfigs: List<VideoModelConfig>,
        imageConfig: ImageModelConfig,
        ttsConfig: TtsModelConfig,
        lipSyncConfig: LipSyncModelConfig,
        imageHostConfig: ImageHostConfig,
        llmConfig: LlmModelConfig,
        probeRemote: Boolean = true,
        project: DramaProject? = null,
        episodes: List<EpisodeEntity> = emptyList(),
        continuityWarnings: List<Pair<String, String>> = emptyList(),
        shots: List<StoryboardShot> = emptyList(),
        circuitBreakerHealths: List<ProviderHealthStatus> = emptyList(),
        audioHostConfig: AudioHostConfig = AudioHostConfig()
    ): PreflightReport {
        val llmItem = checkLlmStage(llmConfig, probeRemote)
        val imageItem = checkImageStage(imageConfig, probeRemote)
        val videoItem = checkVideoStage(videoConfig, backupVideoConfigs, probeRemote)
        val ttsItem = checkTtsStage(ttsConfig, probeRemote)
        val imageHostItem = checkImageHostStage(imageHostConfig, videoConfig)
        val lipSyncItem = checkLipSyncStage(
            config = lipSyncConfig,
            probeRemote = probeRemote,
            audioHostConfig = audioHostConfig,
            imageHostConfig = imageHostConfig
        )

        val baseItems = listOf(
            llmItem,
            imageItem,
            videoItem,
            ttsItem,
            imageHostItem,
            lipSyncItem
        )
        val longFormItems = if (project != null) {
            checkLongFormReadiness(project = project, llmConfig = llmConfig, ttsConfig = ttsConfig)
        } else {
            emptyList()
        }
        val continuityItems = if (continuityWarnings.isNotEmpty()) {
            checkContinuityReadiness(episodes = episodes, continuityWarnings = continuityWarnings)
        } else {
            emptyList()
        }
        val promptSafetyItems = if (shots.isNotEmpty()) {
            checkPromptSafetyReadiness(shots)
        } else {
            emptyList()
        }
        val circuitBreakerItems = buildCircuitBreakerPreflightItems(circuitBreakerHealths)
        val items = baseItems + longFormItems + continuityItems + promptSafetyItems + circuitBreakerItems

        val overallScore = computeOverallScore(
            llmItem = llmItem,
            imageItem = imageItem,
            videoItem = videoItem,
            ttsItem = ttsItem,
            imageHostItem = imageHostItem,
            lipSyncItem = lipSyncItem,
            promptSafetyItems = promptSafetyItems,
            circuitBreakerItems = circuitBreakerItems
        )

        val hasPromptSafetyError = promptSafetyItems.any {
            it.stage == STAGE_PROMPT_SAFETY && it.status == PreflightStatus.ERROR
        }
        val readyForCloudProduction =
            videoConfig.providerType != VideoProviderType.LOCAL_DEMO &&
                videoItem.status != PreflightStatus.ERROR &&
                imageHostItem.status != PreflightStatus.ERROR &&
                !hasPromptSafetyError

        val summary = buildSummary(
            items = items,
            readyForCloudProduction = readyForCloudProduction
        )

        return PreflightReport(
            overallScore = overallScore,
            readyForCloudProduction = readyForCloudProduction,
            checkedAt = System.currentTimeMillis(),
            items = items,
            summary = summary
        )
    }

    /**
     * 长篇小说真人长视频项目级体检：
     * 检查宽屏电影画幅、旁白音色配置、全书故事圣经沉淀以及编剧 LLM 忠实拆章就绪状态。
     */
    fun checkLongFormReadiness(
        project: DramaProject,
        llmConfig: LlmModelConfig,
        ttsConfig: TtsModelConfig
    ): List<PreflightCheckItem> {
        val aspect = VideoAspectRatio.fromRatio(project.aspectRatio)
        val aspectItem = if (aspect.isLandscape) {
            PreflightCheckItem(
                stage = STAGE_LONGFORM_ASPECT,
                providerName = aspect.displayName,
                status = PreflightStatus.READY,
                detail = "已启用宽屏电影画幅（${aspect.ratio}，${aspect.imageSize}），适合长篇小说真人影视化"
            )
        } else {
            PreflightCheckItem(
                stage = STAGE_LONGFORM_ASPECT,
                providerName = aspect.displayName,
                status = PreflightStatus.WARN,
                detail = "当前项目为竖屏画幅（${aspect.ratio}），非宽屏电影比例",
                actionHint = "建议在项目设置中切换为 16:9 电影宽屏或 21:9 宽银幕以提升长视频观感"
            )
        }

        val voiceId = project.narratorVoiceId.trim()
        val ttsProviderName = ttsConfig.providerType.displayName
        val isCloudTts = ttsConfig.providerType != TtsProviderType.LOCAL_SYNTH_TTS
        val isCloudTtsReady = isCloudTts &&
            ttsConfig.apiKey.trim().isNotBlank() &&
            isValidHttpUrl(ttsConfig.baseUrl)
        val narratorItem = when {
            voiceId.isBlank() -> PreflightCheckItem(
                stage = STAGE_LONGFORM_NARRATOR,
                providerName = ttsProviderName,
                status = PreflightStatus.WARN,
                detail = "未配置项目旁白音色（narratorVoiceId 为空），多章旁白声线可能不一致",
                actionHint = "请在项目设置中指定旁白音色 ID（如 zh_male_calm），锁定全书旁白声线"
            )
            !isCloudTts -> PreflightCheckItem(
                stage = STAGE_LONGFORM_NARRATOR,
                providerName = ttsProviderName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "已绑定旁白音色（$voiceId），当前使用本地 Android TTS 合成",
                actionHint = "配置云端情感配音（MiniMax / 百炼 CosyVoice / Fish Speech）可提升长篇旁白质感"
            )
            !isCloudTtsReady -> PreflightCheckItem(
                stage = STAGE_LONGFORM_NARRATOR,
                providerName = ttsProviderName,
                status = PreflightStatus.ERROR,
                detail = "已配置旁白音色（$voiceId），但云端 TTS 缺少有效的 API Key 或 Base URL",
                actionHint = "请补全云端 TTS 的 API Key 与有效 Base URL，或切回本地 Android TTS"
            )
            else -> PreflightCheckItem(
                stage = STAGE_LONGFORM_NARRATOR,
                providerName = ttsProviderName,
                status = PreflightStatus.READY,
                detail = "旁白音色（$voiceId）与云端配音服务均已就绪"
            )
        }

        val storyBible = project.storyBibleNotes.trim()
        val storyBibleItem = when {
            storyBible.isBlank() -> PreflightCheckItem(
                stage = STAGE_LONGFORM_STORY_BIBLE,
                providerName = "全书设定圣经",
                status = PreflightStatus.WARN,
                detail = "尚未沉淀全书故事圣经（storyBibleNotes 为空），多章连制可能出现设定漂移",
                actionHint = "建议补充世界观、核心人物关系、视觉基调与关键伏笔，供各章忠实拆镜共享"
            )
            storyBible.length < MIN_STORY_BIBLE_CHARS -> PreflightCheckItem(
                stage = STAGE_LONGFORM_STORY_BIBLE,
                providerName = "全书设定圣经",
                status = PreflightStatus.WARN,
                detail = "全书故事圣经内容较简略（仅 ${storyBible.length} 字），建议补充核心设定",
                actionHint = "建议完善人物外貌锚点、时代背景与主线脉络，提升跨章一致性"
            )
            else -> PreflightCheckItem(
                stage = STAGE_LONGFORM_STORY_BIBLE,
                providerName = "全书设定圣经",
                status = PreflightStatus.READY,
                detail = "已沉淀全书故事圣经（${storyBible.length} 字），跨章世界观与人物设定已锁定"
            )
        }

        val llmProviderName = llmConfig.providerLabel.ifBlank { "OpenAI 兼容编剧模型" }
        val llmApiKey = llmConfig.apiKey.trim()
        val llmBaseUrl = llmConfig.baseUrl.trim()
        val faithfulLlmItem = when {
            llmApiKey.isBlank() -> PreflightCheckItem(
                stage = STAGE_LONGFORM_FAITHFUL_LLM,
                providerName = llmProviderName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "未配置编剧 LLM API Key，忠实拆章将退回本地规则切分",
                actionHint = "配置 DeepSeek / Qwen 等长上下文编剧模型 API Key 可实现高保真小说忠实分镜拆解"
            )
            !isValidHttpUrl(llmBaseUrl) -> PreflightCheckItem(
                stage = STAGE_LONGFORM_FAITHFUL_LLM,
                providerName = llmProviderName,
                status = PreflightStatus.ERROR,
                detail = "编剧 LLM Base URL 格式无效：${llmBaseUrl.ifBlank { "未填写" }}",
                actionHint = "请将编剧模型 Base URL 修正为以 http:// 或 https:// 开头的有效地址"
            )
            else -> PreflightCheckItem(
                stage = STAGE_LONGFORM_FAITHFUL_LLM,
                providerName = llmProviderName,
                status = PreflightStatus.READY,
                detail = "云端编剧 LLM 已就绪（模型：${llmConfig.modelName.ifBlank { "默认" }}），支持长篇章节忠实拆镜"
            )
        }

        return listOf(aspectItem, narratorItem, storyBibleItem, faithfulLlmItem)
    }

    /**
     * 跨集服化道/角色/道具状态连续性预警检查：
     * 在存在跨集状态冲突时输出清晰可定位的 WARN 项；无冲突时返回空列表，零侵入。
     */
    fun checkContinuityReadiness(
        episodes: List<EpisodeEntity>,
        continuityWarnings: List<Pair<String, String>>
    ): List<PreflightIssue> {
        val episodeLabelsById = episodes.associate { ep ->
            val safeTitle = ep.title.trim().ifBlank { "第${ep.episodeNumber}集" }
            ep.id.trim() to "第${ep.episodeNumber}集《$safeTitle》"
        }
        return buildContinuityPreflightIssues(
            episodeLabelsById = episodeLabelsById,
            continuityWarnings = continuityWarnings
        )
    }

    /**
     * 领域模型 Episode 列表重载版本，便于上层直接传入领域剧集对象。
     */
    @JvmName("checkContinuityReadinessDomain")
    fun checkContinuityReadiness(
        episodes: List<Episode>,
        continuityWarnings: List<Pair<String, String>>
    ): List<PreflightIssue> {
        val episodeLabelsById = episodes.associate { ep ->
            val safeTitle = ep.title.trim().ifBlank { "第${ep.episodeNumber}集" }
            ep.id.trim() to "第${ep.episodeNumber}集《$safeTitle》"
        }
        return buildContinuityPreflightIssues(
            episodeLabelsById = episodeLabelsById,
            continuityWarnings = continuityWarnings
        )
    }

    private fun buildContinuityPreflightIssues(
        episodeLabelsById: Map<String, String>,
        continuityWarnings: List<Pair<String, String>>
    ): List<PreflightIssue> {
        if (continuityWarnings.isEmpty()) return emptyList()
        return continuityWarnings.mapNotNull { (rawTarget, rawDetail) ->
            val target = rawTarget.trim()
            val detail = rawDetail.trim()
            if (target.isEmpty() && detail.isEmpty()) return@mapNotNull null

            val resolvedEpisodeLabel = episodeLabelsById[target]
            val providerName = when {
                resolvedEpisodeLabel != null -> resolvedEpisodeLabel
                target.isNotEmpty() -> target
                else -> "跨集状态连续性"
            }
            val formattedDetail = when {
                resolvedEpisodeLabel != null && detail.isNotEmpty() ->
                    "[$resolvedEpisodeLabel] $detail"
                target.isNotEmpty() && detail.isNotEmpty() ->
                    "[$target] $detail"
                detail.isNotEmpty() -> detail
                else -> "检测到 [$providerName] 存在跨集状态连续性冲突"
            }
            PreflightCheckItem(
                stage = STAGE_CONTINUITY,
                providerName = providerName,
                status = PreflightStatus.WARN,
                detail = formattedDetail,
                actionHint = "请在「连续性账本」核对跨集服化道、伤势或道具状态，或在镜头 Prompt 中补充连续性约束指令"
            )
        }
    }

    /**
     * 方案 O：对单集分镜提示词执行云端过审安全预检（血腥暴力、敏感合规、受限名人/IP 与超长截断）。
     */
    fun checkPromptSafetyReadiness(
        shots: List<StoryboardShot>,
        maxPromptLength: Int = 800
    ): List<PreflightCheckItem> {
        if (shots.isEmpty()) return emptyList()
        val summary = PromptSafetyLintChecker.lintEpisodeShots(
            shots = shots,
            maxPromptLength = maxPromptLength
        )
        if (summary.riskyShotCount == 0) {
            return listOf(
                PreflightCheckItem(
                    stage = STAGE_PROMPT_SAFETY,
                    providerName = "提示词风控引擎",
                    status = PreflightStatus.READY,
                    detail = summary.summaryText
                )
            )
        }

        val sampleShots = summary.reports
            .filter { !it.isSafe }
            .take(3)
            .joinToString("；") { report ->
                val terms = report.hits.take(2).joinToString("、") { it.matchedTerm }
                "镜#${report.shotIndex}（$terms）"
            }
        val status = if (summary.highRiskCount > 0) PreflightStatus.ERROR else PreflightStatus.WARN
        return listOf(
            PreflightCheckItem(
                stage = STAGE_PROMPT_SAFETY,
                providerName = "提示词风控引擎",
                status = status,
                detail = "${summary.summaryText} 重点镜头：$sampleShots",
                actionHint = "请前往「分镜导演台 → 过审自检」一键执行影视化安全改写，降低云端拒审与废片率"
            )
        )
    }

    private fun buildCircuitBreakerPreflightItems(
        circuitBreakerHealths: List<ProviderHealthStatus>
    ): List<PreflightCheckItem> {
        val openCircuits = circuitBreakerHealths.filter { it.state == CircuitState.OPEN }
        if (openCircuits.isEmpty()) return emptyList()

        val providerNames = openCircuits.joinToString("、") { health ->
            health.providerId.trim().ifBlank { "未知引擎" }
        }
        val circuitDetails = openCircuits.joinToString("；") { health ->
            val name = health.providerId.trim().ifBlank { "未知引擎" }
            val cooldownSec = ((health.remainingCooldownMs + 999L) / 1000L).coerceAtLeast(0L)
            val errorSuffix = health.lastError.trim()
                .takeIf { it.isNotEmpty() }
                ?.let { "，最近错误：$it" }
                .orEmpty()
            "$name（连续失败 ${health.consecutiveFailures} 次，剩余冷却 ${cooldownSec}s$errorSuffix）"
        }
        return listOf(
            PreflightCheckItem(
                stage = STAGE_VIDEO,
                providerName = providerNames,
                status = PreflightStatus.WARN,
                detail = "检测到 ${openCircuits.size} 个云端视频引擎处于冷却熔断态（OPEN）：$circuitDetails",
                actionHint = "熔断期间将自动跳过该引擎并尝试切换备用模型；请排查限流/余额异常或等待冷却后重试"
            )
        )
    }

    private suspend fun checkLlmStage(
        config: LlmModelConfig,
        probeRemote: Boolean
    ): PreflightCheckItem {
        val providerName = config.providerLabel.ifBlank { "OpenAI 兼容编剧模型" }
        val apiKey = config.apiKey.trim()
        val baseUrl = config.baseUrl.trim()

        if (apiKey.isBlank()) {
            return PreflightCheckItem(
                stage = STAGE_LLM,
                providerName = providerName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "未填写 API Key，将使用本地爽剧节拍编剧引擎",
                actionHint = "在「编剧LLM & 日志」填入 DeepSeek / Qwen 等 API Key 可启用云端分镜编剧"
            )
        }
        if (!isValidHttpUrl(baseUrl)) {
            return PreflightCheckItem(
                stage = STAGE_LLM,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "Base URL 格式无效：${baseUrl.ifBlank { "未填写" }}",
                actionHint = "请将编剧模型 Base URL 修正为以 http:// 或 https:// 开头的有效地址"
            )
        }
        if (!probeRemote) {
            return applyPublicCleartextWarningIfNeeded(
                PreflightCheckItem(
                    stage = STAGE_LLM,
                    providerName = providerName,
                    status = PreflightStatus.READY,
                    detail = "已配置 Key 与接口地址（模型：${config.modelName.ifBlank { "默认" }}，已跳过远端探测）"
                ),
                baseUrl
            )
        }
        return applyPublicCleartextWarningIfNeeded(
            probeModelsEndpoint(
                stage = STAGE_LLM,
                providerName = providerName,
                baseUrl = baseUrl,
                apiKey = apiKey,
                keyHintTarget = "编剧大模型"
            ),
            baseUrl
        )
    }

    private suspend fun checkImageStage(
        config: ImageModelConfig,
        probeRemote: Boolean
    ): PreflightCheckItem {
        val providerName = config.providerType.displayName
        if (config.providerType == ImageProviderType.LOCAL_KEYFRAME) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE,
                providerName = providerName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "使用本地演练分镜关键帧（免 Key）",
                actionHint = "切换 Seedream / 通义生图并配置 Key，可生成高清角色定妆照与首尾帧"
            )
        }

        val apiKey = config.apiKey.trim()
        val baseUrl = config.baseUrl.trim()
        if (apiKey.isBlank()) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "已选择云端文生图，但未配置 API Key",
                actionHint = "请在「编剧LLM & 日志」填入文生图 API Key，或切回本地关键帧演练"
            )
        }
        if (!isValidHttpUrl(baseUrl)) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "文生图 Base URL 格式无效：${baseUrl.ifBlank { "未填写" }}",
                actionHint = "请填写以 http:// 或 https:// 开头的文生图 Base URL"
            )
        }
        if (!probeRemote) {
            return applyPublicCleartextWarningIfNeeded(
                PreflightCheckItem(
                    stage = STAGE_IMAGE,
                    providerName = providerName,
                    status = PreflightStatus.READY,
                    detail = "云端文生图配置完整（模型：${config.modelName.ifBlank { "默认" }}，未探测远端）"
                ),
                baseUrl
            )
        }
        return applyPublicCleartextWarningIfNeeded(
            probeModelsEndpoint(
                stage = STAGE_IMAGE,
                providerName = providerName,
                baseUrl = baseUrl,
                apiKey = apiKey,
                keyHintTarget = "文生图"
            ),
            baseUrl
        )
    }

    private suspend fun checkVideoStage(
        videoConfig: VideoModelConfig,
        backupVideoConfigs: List<VideoModelConfig>,
        probeRemote: Boolean
    ): PreflightCheckItem {
        val providerName = videoConfig.providerType.displayName
        val readyBackupCount = backupVideoConfigs.count { backup ->
            backup.providerType != VideoProviderType.LOCAL_DEMO &&
                backup.providerType != videoConfig.providerType &&
                backup.enabled &&
                backup.apiKey.isNotBlank() &&
                isValidHttpUrl(backup.baseUrl)
        }

        if (videoConfig.providerType == VideoProviderType.LOCAL_DEMO) {
            return PreflightCheckItem(
                stage = STAGE_VIDEO,
                providerName = providerName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "当前默认使用本地 MediaCodec 演练引擎（免 Key），已就绪备用云端模型：$readyBackupCount 个",
                actionHint = if (readyBackupCount > 0) {
                    "已有 $readyBackupCount 个云端视频模型就绪，可随时设为默认出片引擎"
                } else {
                    "在「第三方视频模型」配置 Seedance / 可灵 / 海螺等 API Key 即可切换云端高清出片"
                }
            )
        }

        val apiKey = videoConfig.apiKey.trim()
        val baseUrl = videoConfig.baseUrl.trim()
        val backupSummary = if (readyBackupCount > 0) {
            "备用容灾就绪：$readyBackupCount 个"
        } else {
            "备用容灾：0 个"
        }
        val backupActionHint = if (readyBackupCount == 0) {
            "建议再配置 1 个备用云端视频模型以启用自动故障转移"
        } else {
            ""
        }

        if (apiKey.isBlank()) {
            return PreflightCheckItem(
                stage = STAGE_VIDEO,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "主视频模型未配置 API Key（$backupSummary）",
                actionHint = "请点击「配置 Key / 模型」为 ${videoConfig.providerType.shortBadge} 填入有效 API Key"
            )
        }
        if (!isValidHttpUrl(baseUrl)) {
            return PreflightCheckItem(
                stage = STAGE_VIDEO,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "主视频模型 Base URL 格式无效（$backupSummary）",
                actionHint = "请将 ${videoConfig.providerType.shortBadge} Base URL 修正为 http:// 或 https:// 开头"
            )
        }

        if (!probeRemote) {
            return applyPublicCleartextWarningIfNeeded(
                PreflightCheckItem(
                    stage = STAGE_VIDEO,
                    providerName = providerName,
                    status = PreflightStatus.READY,
                    detail = "主模型配置完整（$backupSummary，已跳过远端探测）",
                    actionHint = backupActionHint
                ),
                baseUrl
            )
        }

        val probeResult = probeModelsEndpoint(
            stage = STAGE_VIDEO,
            providerName = providerName,
            baseUrl = baseUrl,
            apiKey = apiKey,
            keyHintTarget = videoConfig.providerType.shortBadge
        )
        val mergedDetail = "${probeResult.detail}（$backupSummary）"
        val mergedHint = when {
            probeResult.actionHint.isNotBlank() && backupActionHint.isNotBlank() ->
                "${probeResult.actionHint}；$backupActionHint"
            probeResult.actionHint.isNotBlank() -> probeResult.actionHint
            else -> backupActionHint
        }
        return applyPublicCleartextWarningIfNeeded(
            probeResult.copy(detail = mergedDetail, actionHint = mergedHint),
            baseUrl
        )
    }

    private suspend fun checkTtsStage(
        config: TtsModelConfig,
        probeRemote: Boolean
    ): PreflightCheckItem {
        val providerName = config.providerType.displayName
        if (config.providerType == TtsProviderType.LOCAL_SYNTH_TTS) {
            return PreflightCheckItem(
                stage = STAGE_TTS,
                providerName = providerName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "使用本地 Android TTS 录音兜底（免 Key）",
                actionHint = "配置 MiniMax / 百炼 CosyVoice / Fish Speech / OpenAI TTS 可提升角色情感配音表现"
            )
        }

        val apiKey = config.apiKey.trim()
        val baseUrl = config.baseUrl.trim()
        if (apiKey.isBlank()) {
            return PreflightCheckItem(
                stage = STAGE_TTS,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "已选择云端配音，但未配置 TTS API Key",
                actionHint = "请在「编剧LLM & 日志」填入 TTS API Key，或切换为本地 Android TTS 兜底"
            )
        }
        if (!isValidHttpUrl(baseUrl)) {
            return PreflightCheckItem(
                stage = STAGE_TTS,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "TTS Base URL 格式无效：${baseUrl.ifBlank { "未填写" }}",
                actionHint = "请填写以 http:// 或 https:// 开头的有效 TTS 接口地址"
            )
        }
        if (!probeRemote) {
            return applyPublicCleartextWarningIfNeeded(
                PreflightCheckItem(
                    stage = STAGE_TTS,
                    providerName = providerName,
                    status = PreflightStatus.READY,
                    detail = "云端配音配置完整（模型：${config.modelName.ifBlank { "默认" }}，未探测远端）"
                ),
                baseUrl
            )
        }
        return applyPublicCleartextWarningIfNeeded(
            probeModelsEndpoint(
                stage = STAGE_TTS,
                providerName = providerName,
                baseUrl = baseUrl,
                apiKey = apiKey,
                keyHintTarget = "情感配音 TTS"
            ),
            baseUrl
        )
    }

    private fun checkImageHostStage(
        config: ImageHostConfig,
        videoConfig: VideoModelConfig
    ): PreflightCheckItem {
        val providerName = config.mode.displayName
        val isCloudVideo = videoConfig.providerType != VideoProviderType.LOCAL_DEMO

        if (config.mode == ImageHostMode.LITTERBOX_FREE) {
            val customUrl = config.uploadUrl.trim()
            if (customUrl.isNotBlank() && !isValidHttpUrl(customUrl)) {
                return PreflightCheckItem(
                    stage = STAGE_IMAGE_HOST,
                    providerName = providerName,
                    status = PreflightStatus.ERROR,
                    detail = "免配置图床自定义上传 URL 格式无效：$customUrl",
                    actionHint = "请清空自定义地址以使用默认图床，或填写以 http:// / https:// 开头的有效地址"
                )
            }
            return PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.READY,
                detail = "已启用免配置免费临时图床 (24h)，支持本地首尾帧与参考图公网直传"
            )
        }

        val uploadUrl = config.uploadUrl.trim()
        if (uploadUrl.isBlank()) {
            return if (isCloudVideo) {
                PreflightCheckItem(
                    stage = STAGE_IMAGE_HOST,
                    providerName = providerName,
                    status = PreflightStatus.WARN,
                    detail = "主视频模型为云端模式，但图床上传地址未配置",
                    actionHint = "云端图生视频需要公网图片 URL，建议切换为免配置免费临时图床 (24h) 或配置 OSS 预签名直传"
                )
            } else {
                PreflightCheckItem(
                    stage = STAGE_IMAGE_HOST,
                    providerName = providerName,
                    status = PreflightStatus.LOCAL_FALLBACK,
                    detail = "当前为本地演练模式，暂无需公网图床外链",
                    actionHint = "切换云端图生视频前，建议启用免配置免费临时图床 (24h) 或配置 OSS 预签名直传"
                )
            }
        }

        if (!isValidHttpUrl(uploadUrl)) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "图床上传 URL 格式无效：$uploadUrl",
                actionHint = "请填写以 http:// 或 https:// 开头的有效上传 URL，或切换为免配置免费临时图床 (24h)"
            )
        }

        if (config.mode == ImageHostMode.PRESIGNED_PUT &&
            config.publicUrlOverride.isNotBlank() &&
            !isValidHttpUrl(config.publicUrlOverride)
        ) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "图床公网访问 URL 覆盖项格式无效",
                actionHint = "请修正公网访问 URL（http:// 或 https:// 开头），或留空由系统自动去参"
            )
        }

        return applyPublicCleartextWarningIfNeeded(
            PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.READY,
                detail = "图床上传网关已就绪（${config.mode.displayName}）"
            ),
            uploadUrl
        )
    }

    internal suspend fun checkLipSyncStage(
        config: LipSyncModelConfig,
        probeRemote: Boolean,
        audioHostConfig: AudioHostConfig = AudioHostConfig(),
        imageHostConfig: ImageHostConfig? = null
    ): PreflightCheckItem {
        val providerName = config.providerType.displayName
        if (config.providerType == LipSyncProviderType.DISABLED) {
            return PreflightCheckItem(
                stage = STAGE_LIP_SYNC,
                providerName = providerName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "当前未启用自动对口型（可选增强模块）",
                actionHint = "可按需在「编剧LLM & 日志」开启可灵口型或 MuseTalk 1.5"
            )
        }

        val apiKey = config.apiKey.trim()
        val baseUrl = config.baseUrl.trim()
        if (apiKey.isBlank()) {
            return PreflightCheckItem(
                stage = STAGE_LIP_SYNC,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "已启用唇形同步，但未配置 API Key",
                actionHint = "请填入对口型 API Key，或先关闭自动对口型"
            )
        }
        if (!isValidHttpUrl(baseUrl)) {
            return PreflightCheckItem(
                stage = STAGE_LIP_SYNC,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "唇形同步 Base URL 格式无效：${baseUrl.ifBlank { "未填写" }}",
                actionHint = "请填写以 http:// 或 https:// 开头的有效对口型服务地址"
            )
        }

        val hasAudioHost = hasUsableAudioHost(audioHostConfig)
        val hasFallbackImageHost = hasUsableFallbackImageHost(imageHostConfig)
        val missingAudioHosting = !hasAudioHost && !hasFallbackImageHost

        val baseResult = if (!probeRemote) {
            PreflightCheckItem(
                stage = STAGE_LIP_SYNC,
                providerName = providerName,
                status = PreflightStatus.READY,
                detail = "唇形同步配置完整（未探测远端）"
            )
        } else {
            probeModelsEndpoint(
                stage = STAGE_LIP_SYNC,
                providerName = providerName,
                baseUrl = baseUrl,
                apiKey = apiKey,
                keyHintTarget = "唇形同步"
            )
        }

        val checkedBase = applyPublicCleartextWarningIfNeeded(baseResult, baseUrl)
        if (!missingAudioHosting || checkedBase.status == PreflightStatus.ERROR) {
            return checkedBase
        }

        val audioHostWarning = "未配置音频托管（AudioHostConfig）或可用图床外链，云端对口型可能无法获取公网音频直链"
        val audioHostHint = "请在设置中启用并配置独立音频托管上传地址（AudioHostConfig），或配置免配置临时图床/自定义图床作为音频托管兜底"
        val mergedDetail = if (checkedBase.detail.isNotBlank()) {
            "${checkedBase.detail}；$audioHostWarning"
        } else {
            audioHostWarning
        }
        val mergedHint = if (checkedBase.actionHint.isNotBlank()) {
            "${checkedBase.actionHint}；$audioHostHint"
        } else {
            audioHostHint
        }
        return checkedBase.copy(
            status = PreflightStatus.WARN,
            detail = mergedDetail,
            actionHint = mergedHint
        )
    }

    private fun hasUsableAudioHost(config: AudioHostConfig): Boolean {
        if (!config.enabled) return false
        val overrideUrl = config.publicUrlOverride.trim()
        if (overrideUrl.isNotBlank()) {
            return isValidHttpUrl(overrideUrl)
        }
        return config.uploadUrl.isNotBlank() && isValidHttpUrl(config.uploadUrl)
    }

    private fun hasUsableFallbackImageHost(config: ImageHostConfig?): Boolean {
        if (config == null) return false
        return when (config.mode) {
            ImageHostMode.LITTERBOX_FREE ->
                config.uploadUrl.isBlank() || isValidHttpUrl(config.uploadUrl)
            ImageHostMode.PRESIGNED_PUT,
            ImageHostMode.CUSTOM_MULTIPART ->
                config.uploadUrl.isNotBlank() && isValidHttpUrl(config.uploadUrl)
        }
    }

    private suspend fun probeModelsEndpoint(
        stage: String,
        providerName: String,
        baseUrl: String,
        apiKey: String,
        keyHintTarget: String
    ): PreflightCheckItem = withContext(Dispatchers.IO) {
        val probeUrl = "${baseUrl.trim().trimEnd('/')}/models"
        val startMs = System.currentTimeMillis()
        if (!coroutineContext.isActive) {
            throw CancellationException("Preflight probe cancelled")
        }
        var cancelHandle: DisposableHandle? = null
        val result = try {
            val request = Request.Builder()
                .url(probeUrl)
                .get()
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .build()

            val call = probeClient.newCall(request)
            cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }

            Result.success(call.execute().use { response ->
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val code = response.code
                when {
                    code in 200..299 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.READY,
                        latencyMs = latency,
                        detail = "接口连通正常（HTTP $code，${latency}ms）"
                    )
                    code == 401 || code == 403 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.ERROR,
                        latencyMs = latency,
                        detail = "鉴权失败（HTTP $code）",
                        actionHint = "请检查${keyHintTarget} API Key 是否填写正确、有效或已欠费"
                    )
                    code == 404 || code == 405 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.READY,
                        latencyMs = latency,
                        detail = "接口可达（HTTP $code，服务端未开放 /models 列表，${latency}ms）"
                    )
                    code == 429 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.WARN,
                        latencyMs = latency,
                        detail = "接口可达但触发限流（HTTP 429，${latency}ms）",
                        actionHint = "当前账号触发频率限制，建议稍后重试或降低批量生成并发"
                    )
                    code in 500..599 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.ERROR,
                        latencyMs = latency,
                        detail = "远端服务异常（HTTP $code，${latency}ms）",
                        actionHint = "服务端暂不可用，请稍后重试或切换备用模型"
                    )
                    else -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.WARN,
                        latencyMs = latency,
                        detail = "接口可达但返回非常规状态（HTTP $code，${latency}ms）",
                        actionHint = "请确认${keyHintTarget} Base URL 路径与服务商文档一致"
                    )
                }
            })
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            if (!coroutineContext.isActive) {
                throw CancellationException("Preflight probe cancelled", e)
            }
            Result.failure(e)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            cancelHandle?.dispose()
        }

        result.getOrElse { throwable ->
            if (throwable is CancellationException) {
                throw throwable
            }
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            val (detail, hint) = describeNetworkError(throwable)
            PreflightCheckItem(
                stage = stage,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                latencyMs = latency,
                detail = SecretRedactor.redactKnown(detail, apiKey),
                actionHint = hint
            )
        }
    }

    private fun describeNetworkError(throwable: Throwable): Pair<String, String> = when (throwable) {
        is SocketTimeoutException ->
            "探测超时（超过 ${PROBE_TIMEOUT_SECONDS}s）" to "请检查当前网络延迟、代理设置或服务端响应状态"
        is UnknownHostException ->
            "域名无法解析" to "请检查 Base URL 域名拼写以及设备网络连接"
        is ConnectException ->
            "无法连接目标服务器" to "请确认服务端地址端口可达或代理配置正确"
        is SSLException ->
            "HTTPS 证书校验失败" to "请检查设备系统时间或服务端 TLS 证书配置"
        is UnknownServiceException ->
            "明文 HTTP 被网络安全策略拦截：${throwable.message.orEmpty()}" to
                "公网服务请改用 https://；局域网/本机自建服务请使用 localhost、.local 或私网 IP（如 192.168.x.x / 10.x.x.x）"
        is IllegalArgumentException ->
            "请求地址或鉴权头格式非法" to "请检查 Base URL 是否以 http:// 或 https:// 开头且不含非法字符"
        else ->
            "网络探测失败：${throwable.message ?: throwable.javaClass.simpleName}" to "请检查网络连接、Base URL 与 API Key 配置"
    }

    private fun computeOverallScore(
        llmItem: PreflightCheckItem,
        imageItem: PreflightCheckItem,
        videoItem: PreflightCheckItem,
        ttsItem: PreflightCheckItem,
        imageHostItem: PreflightCheckItem,
        lipSyncItem: PreflightCheckItem,
        promptSafetyItems: List<PreflightCheckItem> = emptyList(),
        circuitBreakerItems: List<PreflightCheckItem> = emptyList()
    ): Int {
        fun stageScore(item: PreflightCheckItem, weight: Int, isOptional: Boolean = false): Int {
            return when (item.status) {
                PreflightStatus.READY -> weight
                PreflightStatus.LOCAL_FALLBACK -> if (isOptional) (weight * 4) / 5 else (weight * 65) / 100
                PreflightStatus.WARN -> weight / 2
                PreflightStatus.ERROR -> 0
            }
        }

        val promptSafetyPenalty = when {
            promptSafetyItems.any { it.stage == STAGE_PROMPT_SAFETY && it.status == PreflightStatus.ERROR } ->
                PROMPT_SAFETY_ERROR_PENALTY
            promptSafetyItems.any { it.stage == STAGE_PROMPT_SAFETY && it.status == PreflightStatus.WARN } ->
                PROMPT_SAFETY_WARN_PENALTY
            else -> 0
        }
        val circuitBreakerPenalty = if (circuitBreakerItems.any { it.status == PreflightStatus.WARN }) {
            CIRCUIT_BREAKER_WARN_PENALTY
        } else {
            0
        }

        val total = stageScore(videoItem, weight = 30) +
            stageScore(llmItem, weight = 20) +
            stageScore(imageItem, weight = 15) +
            stageScore(ttsItem, weight = 15) +
            stageScore(imageHostItem, weight = 15) +
            stageScore(lipSyncItem, weight = 5, isOptional = true) -
            promptSafetyPenalty -
            circuitBreakerPenalty

        return total.coerceIn(0, 100)
    }

    private fun buildSummary(
        items: List<PreflightCheckItem>,
        readyForCloudProduction: Boolean
    ): String {
        val errorCount = items.count { it.status == PreflightStatus.ERROR }
        val warnCount = items.count { it.status == PreflightStatus.WARN }
        val readyCount = items.count { it.status == PreflightStatus.READY }

        return when {
            errorCount > 0 ->
                "发现 $errorCount 项阻塞错误（$readyCount/${items.size} 已就绪），请先按修复建议处理后再批量出片"
            readyForCloudProduction && warnCount == 0 ->
                "云端全链路已就绪（$readyCount/${items.size} 云端可用），可直接开启批量成片"
            readyForCloudProduction ->
                "云端主链路可用，但有 $warnCount 项优化警告，建议补齐以防批量出片异常"
            else ->
                "当前为本地演练模式（免 Key 可跑通流程），填入云端模型 API Key 即可切换高清云端出片"
        }
    }

    private fun isValidHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank() || trimmed.any { it.isWhitespace() }) return false
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        return (parsed.scheme.equals("http", ignoreCase = true) ||
            parsed.scheme.equals("https", ignoreCase = true)) &&
            parsed.host.isNotBlank()
    }

    internal fun isPublicCleartextHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        return parsed.scheme.equals("http", ignoreCase = true) &&
            !LanOnlyCleartextInterceptor.isLanOrLocalHost(parsed.host)
    }

    private fun applyPublicCleartextWarningIfNeeded(
        item: PreflightCheckItem,
        url: String
    ): PreflightCheckItem {
        if (item.status == PreflightStatus.ERROR || !isPublicCleartextHttpUrl(url)) {
            return item
        }
        val warning = "当前使用公网明文 http:// 地址，将被安全策略拦截并存在凭证泄露风险"
        val hint = "公网服务请改用 https://；仅本机或局域网自建服务（如 192.168.x.x / 10.x.x.x / localhost / .local）允许使用 http://"
        return item.copy(
            status = PreflightStatus.WARN,
            detail = if (item.detail.isNotBlank()) "${item.detail}；$warning" else warning,
            actionHint = if (item.actionHint.isNotBlank()) "${item.actionHint}；$hint" else hint
        )
    }

    companion object {
        private const val PROBE_TIMEOUT_SECONDS = 5L
        private const val MIN_STORY_BIBLE_CHARS = 20
        private const val PROMPT_SAFETY_ERROR_PENALTY = 20
        private const val PROMPT_SAFETY_WARN_PENALTY = 5
        private const val CIRCUIT_BREAKER_WARN_PENALTY = 5

        const val STAGE_LLM = "编剧大模型"
        const val STAGE_IMAGE = "文生图/定妆照"
        const val STAGE_VIDEO = "云端视频生成"
        const val STAGE_TTS = "情感配音 TTS"
        const val STAGE_IMAGE_HOST = "图床外链"
        const val STAGE_LIP_SYNC = "唇形同步"

        const val STAGE_LONGFORM_ASPECT = "长篇电影画幅"
        const val STAGE_LONGFORM_NARRATOR = "旁白音色配置"
        const val STAGE_LONGFORM_STORY_BIBLE = "全书设定圣经"
        const val STAGE_LONGFORM_FAITHFUL_LLM = "忠实拆章编剧"
        const val STAGE_CONTINUITY = "跨集连续性预警"
        const val STAGE_PROMPT_SAFETY = "提示词过审自检"

        private fun defaultPreflightClient(): OkHttpClient = OkHttpClient.Builder()
            .lanOnlyCleartext()
            .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
}
