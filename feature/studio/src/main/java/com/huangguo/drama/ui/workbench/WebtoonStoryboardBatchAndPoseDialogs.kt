package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.WebtoonPoseTemplate
import com.huangguo.drama.data.selectShotImageProfile
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class StoryboardReviewQuickFilter(val label: String) {
    ALL("全部"),
    UNRENDERED("未出图"),
    FAILED("失败镜"),
    MODERATION_FAILED("风控拦截"),
    HAS_CANDIDATES("有候选图"),
    CHAINED_I2I("链式图生图"),
    CLOSEUP_EMOTION("特写/情绪格"),
    MODEL_SUNBURST("Sunburst 模型"),
    MODEL_FLASH("Flash 模型")
}

internal const val MODEL_BATCH_SUNBURST_ID = "gpt-image-2.6-sunburst"
internal const val MODEL_BATCH_FLASH_ID = "agnes-image-2.5-flash"
internal const val MODEL_BATCH_CUSTOM_ID = "__custom__"
internal const val MODEL_BATCH_RESET_ID = "__reset_default__"

private val storyboardModerationFailureRegex = Regex(
    "content[_ -]?(?:policy|filter)|policy[_ -]?violation|safety|moderation|nsfw|sexually\\s+explicit|审核未通过|内容违规|安全策略|敏感内容|风控|色情|低俗|违规|违禁词|涉黄",
    RegexOption.IGNORE_CASE
)

internal fun isStoryboardModerationFailure(shot: StoryboardShot): Boolean {
    if (shot.status != ShotStatus.FAILED) return false
    val msg = shot.errorMessage
    return msg.isNotBlank() && storyboardModerationFailureRegex.containsMatchIn(msg)
}

internal fun filterShotsForReview(
    shots: List<StoryboardShot>,
    quickFilter: StoryboardReviewQuickFilter,
    sceneFilterId: String?,
    directions: Map<String, ShotImageSettings>,
    modelFilter: String? = null,
    failureReasonFilter: String? = null
): List<StoryboardShot> {
    var byScene = if (sceneFilterId.isNullOrBlank()) shots else shots.filter { it.sceneId == sceneFilterId }
    if (!modelFilter.isNullOrBlank()) {
        byScene = byScene.filter { shot ->
            val modelText = shotModelSearchText(shot, directions[shot.id])
            matchesStoryboardModelFilter(modelText, modelFilter)
        }
    }
    if (!failureReasonFilter.isNullOrBlank()) {
        byScene = when (failureReasonFilter) {
            "moderation" -> byScene.filter { isStoryboardModerationFailure(it) }
            "other" -> byScene.filter {
                it.status == ShotStatus.FAILED && !isStoryboardModerationFailure(it)
            }
            "failed" -> byScene.filter { it.status == ShotStatus.FAILED }
            else -> byScene
        }
    }
    return when (quickFilter) {
        StoryboardReviewQuickFilter.ALL -> byScene
        StoryboardReviewQuickFilter.UNRENDERED -> byScene.filter { it.keyframeLocalPath.isBlank() }
        StoryboardReviewQuickFilter.FAILED -> byScene.filter { it.status == ShotStatus.FAILED }
        StoryboardReviewQuickFilter.MODERATION_FAILED -> byScene.filter { isStoryboardModerationFailure(it) }
        StoryboardReviewQuickFilter.HAS_CANDIDATES -> byScene.filter {
            directions[it.id]?.keyframeHistory.orEmpty().isNotEmpty()
        }
        StoryboardReviewQuickFilter.CHAINED_I2I -> byScene.filter {
            directions[it.id]?.chainPreviousKeyframe == true
        }
        StoryboardReviewQuickFilter.CLOSEUP_EMOTION -> byScene.filter {
            val rhythm = directions[it.id]?.panelRhythm
            it.scale == ShotScale.CU || it.scale == ShotScale.ECU ||
                rhythm == WebtoonPanelRhythm.LONG_EMOTION || rhythm == WebtoonPanelRhythm.FULL_BLEED_HERO
        }
        StoryboardReviewQuickFilter.MODEL_SUNBURST -> byScene.filter {
            matchesStoryboardModelFilter(shotModelSearchText(it, directions[it.id]), "sunburst")
        }
        StoryboardReviewQuickFilter.MODEL_FLASH -> byScene.filter {
            matchesStoryboardModelFilter(shotModelSearchText(it, directions[it.id]), "flash")
        }
    }
}

private fun shotModelSearchText(shot: StoryboardShot, settings: ShotImageSettings?): String {
    return "${shot.modelName} ${settings?.profileId.orEmpty()}".trim().lowercase()
}

private fun matchesStoryboardModelFilter(modelText: String, modelFilter: String): Boolean {
    val target = modelFilter.trim().lowercase()
    if (target.isEmpty()) return true
    return when (target) {
        "sunburst" -> modelText.contains("sunburst") || modelText.contains("gpt-image")
        "flash" -> modelText.contains("flash") || modelText.contains("agnes")
        else -> modelText.split(' ', '\t', '\n').any { it == target } || modelText.contains(target)
    }
}

/**
 * 分镜审片快捷筛选栏 + 同场批量导演快捷入口。
 */
@Composable
internal fun StoryboardReviewFilterBar(
    shots: List<StoryboardShot>,
    scenes: List<SceneAsset>,
    directions: Map<String, ShotImageSettings>,
    activeQuickFilter: StoryboardReviewQuickFilter,
    onSelectQuickFilter: (StoryboardReviewQuickFilter) -> Unit,
    activeSceneFilterId: String?,
    onSelectSceneFilterId: (String?) -> Unit,
    canBatchDirector: Boolean,
    selectedCount: Int,
    onOpenBatchDirector: () -> Unit,
    activeModelFilter: String? = null,
    onSelectModelFilter: ((String?) -> Unit)? = null,
    activeFailureReasonFilter: String? = null,
    onSelectFailureReasonFilter: ((String?) -> Unit)? = null
) {
    val unrenderedCount = remember(shots) { shots.count { it.keyframeLocalPath.isBlank() } }
    val failedCount = remember(shots) { shots.count { it.status == ShotStatus.FAILED } }
    val moderationFailedCount = remember(shots) { shots.count { isStoryboardModerationFailure(it) } }
    val candidatesCount = remember(shots, directions) {
        shots.count { directions[it.id]?.keyframeHistory.orEmpty().isNotEmpty() }
    }
    val chainedCount = remember(shots, directions) {
        shots.count { directions[it.id]?.chainPreviousKeyframe == true }
    }
    val closeupCount = remember(shots, directions) {
        shots.count {
            val r = directions[it.id]?.panelRhythm
            it.scale == ShotScale.CU || it.scale == ShotScale.ECU ||
                r == WebtoonPanelRhythm.LONG_EMOTION || r == WebtoonPanelRhythm.FULL_BLEED_HERO
        }
    }
    val sunburstCount = remember(shots, directions) {
        shots.count { matchesStoryboardModelFilter(shotModelSearchText(it, directions[it.id]), "sunburst") }
    }
    val flashCount = remember(shots, directions) {
        shots.count { matchesStoryboardModelFilter(shotModelSearchText(it, directions[it.id]), "flash") }
    }
    val episodeSceneIds = remember(shots) {
        shots.map { it.sceneId }.filter { it.isNotBlank() }.distinct()
    }
    val sceneById = remember(scenes) { scenes.associateBy { it.id } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChipButton(
                label = "全部(${shots.size})",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.ALL
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.ALL) }
            ChipButton(
                label = "未出图($unrenderedCount)",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.UNRENDERED
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.UNRENDERED) }
            if (failedCount > 0 || activeQuickFilter == StoryboardReviewQuickFilter.FAILED) {
                ChipButton(
                    label = "失败($failedCount)",
                    selected = activeQuickFilter == StoryboardReviewQuickFilter.FAILED
                ) { onSelectQuickFilter(StoryboardReviewQuickFilter.FAILED) }
            }
            if (moderationFailedCount > 0 || activeQuickFilter == StoryboardReviewQuickFilter.MODERATION_FAILED) {
                ChipButton(
                    label = "风控拦截($moderationFailedCount)",
                    selected = activeQuickFilter == StoryboardReviewQuickFilter.MODERATION_FAILED
                ) { onSelectQuickFilter(StoryboardReviewQuickFilter.MODERATION_FAILED) }
            }
            ChipButton(
                label = "有候选($candidatesCount)",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.HAS_CANDIDATES
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.HAS_CANDIDATES) }
            ChipButton(
                label = "链式I2I($chainedCount)",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.CHAINED_I2I
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.CHAINED_I2I) }
            ChipButton(
                label = "特写/情绪($closeupCount)",
                selected = activeQuickFilter == StoryboardReviewQuickFilter.CLOSEUP_EMOTION
            ) { onSelectQuickFilter(StoryboardReviewQuickFilter.CLOSEUP_EMOTION) }
            if (sunburstCount > 0 || activeQuickFilter == StoryboardReviewQuickFilter.MODEL_SUNBURST) {
                ChipButton(
                    label = "Sunburst($sunburstCount)",
                    selected = activeQuickFilter == StoryboardReviewQuickFilter.MODEL_SUNBURST
                ) { onSelectQuickFilter(StoryboardReviewQuickFilter.MODEL_SUNBURST) }
            }
            if (flashCount > 0 || activeQuickFilter == StoryboardReviewQuickFilter.MODEL_FLASH) {
                ChipButton(
                    label = "Flash($flashCount)",
                    selected = activeQuickFilter == StoryboardReviewQuickFilter.MODEL_FLASH
                ) { onSelectQuickFilter(StoryboardReviewQuickFilter.MODEL_FLASH) }
            }
            if (canBatchDirector) {
                ChipButton(
                    label = if (selectedCount > 0) "同场批量导演($selectedCount)" else "同场批量导演",
                    selected = selectedCount > 0
                ) { onOpenBatchDirector() }
            }
        }

        // 模型与失败原因筛选行：外部传入 onSelectModelFilter / onSelectFailureReasonFilter 时走组合筛选回调；
        // 未传入（现有外部调用方）时自动映射到 StoryboardReviewQuickFilter 快捷筛选，保证现有页面无需改动即可直接筛选。
        val modelCallback = onSelectModelFilter
        val failureCallback = onSelectFailureReasonFilter
        if (modelCallback != null || failureCallback != null ||
            activeQuickFilter == StoryboardReviewQuickFilter.MODEL_SUNBURST ||
            activeQuickFilter == StoryboardReviewQuickFilter.MODEL_FLASH ||
            activeQuickFilter == StoryboardReviewQuickFilter.MODERATION_FAILED ||
            sunburstCount > 0 || flashCount > 0 || moderationFailedCount > 0
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("模型：", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                listOf(
                    null to "全部模型",
                    "sunburst" to "Sunburst",
                    "flash" to "Flash"
                ).forEach { (id, label) ->
                    val selected = if (modelCallback != null) activeModelFilter == id else when (id) {
                        "sunburst" -> activeQuickFilter == StoryboardReviewQuickFilter.MODEL_SUNBURST
                        "flash" -> activeQuickFilter == StoryboardReviewQuickFilter.MODEL_FLASH
                        else -> activeQuickFilter != StoryboardReviewQuickFilter.MODEL_SUNBURST &&
                            activeQuickFilter != StoryboardReviewQuickFilter.MODEL_FLASH
                    }
                    ChipButton(label = label, selected = selected) {
                        if (modelCallback != null) {
                            modelCallback(if (activeModelFilter == id) null else id)
                        } else {
                            val target = when (id) {
                                "sunburst" -> StoryboardReviewQuickFilter.MODEL_SUNBURST
                                "flash" -> StoryboardReviewQuickFilter.MODEL_FLASH
                                else -> StoryboardReviewQuickFilter.ALL
                            }
                            onSelectQuickFilter(
                                if (activeQuickFilter == target) StoryboardReviewQuickFilter.ALL else target
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text("失败原因：", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                listOf(
                    null to "不限",
                    "moderation" to "风控审核",
                    "other" to "非风控错误",
                    "failed" to "所有失败"
                ).forEach { (id, label) ->
                    val selected = if (failureCallback != null) activeFailureReasonFilter == id else when (id) {
                        "moderation" -> activeQuickFilter == StoryboardReviewQuickFilter.MODERATION_FAILED
                        "failed" -> activeQuickFilter == StoryboardReviewQuickFilter.FAILED
                        else -> false
                    }
                    ChipButton(label = label, selected = selected) {
                        if (failureCallback != null) {
                            failureCallback(if (activeFailureReasonFilter == id) null else id)
                        } else {
                            val target = when (id) {
                                "moderation" -> StoryboardReviewQuickFilter.MODERATION_FAILED
                                "failed" -> StoryboardReviewQuickFilter.FAILED
                                else -> StoryboardReviewQuickFilter.ALL
                            }
                            onSelectQuickFilter(
                                if (activeQuickFilter == target) StoryboardReviewQuickFilter.ALL else target
                            )
                        }
                    }
                }
            }
        }

        if (episodeSceneIds.size >= 2) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "场次：",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
                ChipButton(
                    label = "全部场次",
                    selected = activeSceneFilterId == null
                ) { onSelectSceneFilterId(null) }
                episodeSceneIds.forEach { sceneId ->
                    val sceneName = sceneById[sceneId]?.name?.takeIf { it.isNotBlank() } ?: "场景"
                    val count = shots.count { it.sceneId == sceneId }
                    ChipButton(
                        label = "$sceneName($count)",
                        selected = activeSceneFilterId == sceneId
                    ) { onSelectSceneFilterId(if (activeSceneFilterId == sceneId) null else sceneId) }
                }
            }
        }
    }
}

/**
 * 同场戏多镜批量导演与仪态阶梯递进对话框。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BatchSceneDirectorDialog(
    targetShots: List<StoryboardShot>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onApply: (
        copyFromShotId: String?,
        lightingPreset: WebtoonLightingPreset?,
        aspectRatioOverride: String?,
        chainPreviousKeyframe: Boolean?,
        applyWardrobeProgression: Boolean
    ) -> Unit,
    onBatchRefineFaces: (() -> Unit)? = null,
    onApplyWithUndressing: ((
        copyFromShotId: String?,
        lightingPreset: WebtoonLightingPreset?,
        aspectRatioOverride: String?,
        chainPreviousKeyframe: Boolean?,
        applyWardrobeProgression: Boolean,
        includeUndressing: Boolean
    ) -> Unit)? = null,
    lockedShotIds: Set<String> = emptySet(),
    onApplyModelOverride: (suspend (List<String>, String) -> Result<String>)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ordered = remember(targetShots) { targetShots.sortedBy { it.shotIndex } }
    val editableShots = remember(ordered, lockedShotIds) { ordered.filter { it.id !in lockedShotIds } }
    val skippedLockedShots = remember(ordered, lockedShotIds) { ordered.filter { it.id in lockedShotIds } }
    val affectedPreviewText = remember(editableShots) {
        if (editableShots.isEmpty()) "无（当前所选镜头均已锁定）"
        else {
            val head = editableShots.take(16).joinToString("、") { "#${it.shotIndex}" }
            if (editableShots.size > 16) "$head …等 ${editableShots.size} 镜" else "$head（共 ${editableShots.size} 镜）"
        }
    }
    val skippedPreviewText = remember(skippedLockedShots) {
        if (skippedLockedShots.isEmpty()) ""
        else {
            val head = skippedLockedShots.take(8).joinToString("、") { "#${it.shotIndex}" }
            val tail = if (skippedLockedShots.size > 8) " 等" else ""
            "将跳过已锁定 ${skippedLockedShots.size} 镜：$head$tail"
        }
    }
    val firstShot = ordered.firstOrNull()
    var copyFromFirst by remember(ordered) { mutableStateOf(false) }
    var selectedLighting by remember { mutableStateOf<WebtoonLightingPreset?>(null) }
    var selectedAspect by remember { mutableStateOf<String?>(null) }
    var modelOverrideChoice by remember { mutableStateOf<String?>(null) }
    var customModelOverride by remember { mutableStateOf("") }
    var modelApplyMessage by remember { mutableStateOf<String?>(null) }
    var modelApplying by remember { mutableStateOf(false) }
    var availableModels by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    var enableChainI2I by remember { mutableStateOf(false) }
    var applyWardrobeStepUp by remember { mutableStateOf(true) }
    var includeUndressing by remember { mutableStateOf(false) }

    // 直接读取模型库 IMAGE 档案列表（id + modelName），避免把 modelName 当 profileId 写入 settings。
    LaunchedEffect(context, targetShots) {
        val repo = (context.applicationContext as? com.huangguo.drama.HuangguoApp)?.getRepositoryOrNull() ?: return@LaunchedEffect
        availableModels = runCatching {
            withContext(Dispatchers.IO) { repo.configStore.shotImageModels.first() }
        }.getOrDefault(emptyList()).map { Triple(it.id, it.model, it.name) }
    }

    fun effectiveModelOverrideValue(): String? = when (modelOverrideChoice) {
        null -> null
        MODEL_BATCH_CUSTOM_ID -> customModelOverride.trim().ifBlank { null }
        MODEL_BATCH_RESET_ID -> ""
        else -> modelOverrideChoice?.trim()
    }

    // 批量应用模型覆盖：把所选模型 ID / 模型名解析到具体 IMAGE 档案 ID（ShotImageModel.id），
    // 再调用公开 selectShotImageProfile 落盘 settings.profileId，真正改变出图路由与计费。
    suspend fun applyBatchModelOverrideToShots(targetIds: List<String>, overrideModel: String): Result<String> {
        val trimmedOverride = overrideModel.trim()
        if (trimmedOverride.isEmpty()) {
            // 空串代表恢复「跟随默认」：通过 selectShotImageProfile(shot, "") 写入空 profileId。
            val repo = (context.applicationContext as? com.huangguo.drama.HuangguoApp)?.getRepositoryOrNull()
                ?: return Result.failure(IllegalStateException("模型服务未就绪"))
            return withContext(Dispatchers.IO) {
                var okCount = 0
                val targetMap = ordered.associateBy { it.id }
                for (id in targetIds.distinct()) {
                    val shot = targetMap[id] ?: continue
                    if (repo.selectShotImageProfile(shot, "").isSuccess) okCount++
                }
                Result.success("已恢复 $okCount 镜为跟随全局默认模型")
            }
        }
        val repo = (context.applicationContext as? com.huangguo.drama.HuangguoApp)?.getRepositoryOrNull()
            ?: return Result.failure(IllegalStateException("模型服务未就绪，无法批量切换模型"))
        return withContext(Dispatchers.IO) {
            try {
                val ids = targetIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                require(ids.isNotEmpty()) { "没有可批量设置模型的分镜" }
                val models = availableModels.ifEmpty {
                    runCatching { repo.configStore.shotImageModels.first() }.getOrDefault(emptyList())
                        .map { Triple(it.id, it.model, it.name) }
                }
                val matchedProfileId = models.firstOrNull { it.first == trimmedOverride }?.first
                    ?: models.firstOrNull { it.second.equals(trimmedOverride, ignoreCase = true) }?.first
                    ?: models.firstOrNull { it.third.trim() == trimmedOverride }?.first
                    ?: runCatching {
                        val base = repo.configStore.getImageConfig()
                        val resolved = repo.resolveImageConfigForPanelOverride(trimmedOverride, base)
                        models.firstOrNull { it.second.equals(resolved.modelName, ignoreCase = true) }?.first
                    }.getOrNull()
                    ?: trimmedOverride

                var successCount = 0
                val failures = mutableListOf<String>()
                val targetShotsById = ordered.associateBy { it.id }
                for (id in ids) {
                    val shot = targetShotsById[id] ?: continue
                    val result = repo.selectShotImageProfile(shot, matchedProfileId)
                    if (result.isSuccess) {
                        successCount++
                    } else {
                        failures.add("#${shot.shotIndex}(${result.exceptionOrNull()?.message?.take(24).orEmpty()})")
                    }
                }
                if (successCount == 0 && failures.isNotEmpty()) {
                    error("模型「$trimmedOverride」未能写入：${failures.take(2).joinToString("；")}。请确认模型中心已添加对应 IMAGE 模型。")
                }
                Result.success(buildString {
                    append("已为 $successCount 镜批量指定模型「$trimmedOverride」")
                    if (failures.isNotEmpty()) append("，跳过 ${failures.size} 镜（${failures.first()}）")
                })
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                Result.failure(err)
            }
        }
    }

    fun submitBatchDirector() {
        if (busy || modelApplying || editableShots.isEmpty()) return
        val overrideModel = effectiveModelOverrideValue()
        val targetIds = editableShots.map { it.id }
        val applyLightingAspect = {
            val undressHandler = onApplyWithUndressing
            if (undressHandler != null) {
                undressHandler(
                    if (copyFromFirst) firstShot?.id else null,
                    selectedLighting,
                    selectedAspect,
                    if (enableChainI2I) true else null,
                    applyWardrobeStepUp,
                    applyWardrobeStepUp && includeUndressing
                )
            } else {
                onApply(
                    if (copyFromFirst) firstShot?.id else null,
                    selectedLighting,
                    selectedAspect,
                    if (enableChainI2I) true else null,
                    applyWardrobeStepUp
                )
            }
        }
        if (overrideModel == null) {
            applyLightingAspect()
            return
        }
        modelApplying = true
        modelApplyMessage = "正在批量写入模型覆盖…"
        val externalHandler = onApplyModelOverride
        scope.launch {
            val result = try {
                if (externalHandler != null) {
                    withContext(Dispatchers.IO) { externalHandler(targetIds, overrideModel) }
                } else {
                    applyBatchModelOverrideToShots(targetIds, overrideModel)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                Result.failure(err)
            }
            modelApplying = false
            result.onSuccess { msg ->
                modelApplyMessage = msg.ifBlank { "已批量设置模型 $overrideModel" }
                // 模型写入已落盘；继续沿用既有批量导演回调应用光影/画幅/递进（不改动外部签名）。
                runCatching { applyLightingAspect() }
                    .onFailure { modelApplyMessage = "模型已写入，但批量导演参数应用失败：${it.message.orEmpty()}" }
            }.onFailure { err ->
                modelApplyMessage = "批量模型覆盖失败：${err.message ?: "请检查模型档案配置"}"
            }
        }
    }

    val aspectChoices = listOf(
        null to "不改动",
        ShotImageSettings.ASPECT_RATIO_AUTO_BY_RHYTHM to "按格高自动",
        "3:4" to "3:4 标准竖格",
        "9:16" to "9:16 情绪长格",
        "16:9" to "16:9 宽条特写"
    )

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("同场戏批量导演（共 ${ordered.size} 镜）", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (firstShot != null) {
                    Text(
                        text = "范围：镜 #${firstShot.shotIndex} ～ 镜 #${ordered.last().shotIndex}",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "受影响镜号：$affectedPreviewText",
                            fontSize = 11.5.sp,
                            color = if (editableShots.isEmpty()) Color(0xFFFF8A80) else HuangguoColors.MangoGold
                        )
                        if (skippedPreviewText.isNotEmpty()) {
                            Text(
                                text = skippedPreviewText,
                                fontSize = 10.5.sp,
                                color = HuangguoColors.TextMuted
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("复制首镜 #${firstShot.shotIndex} 导演/LoRA/骨架", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("同步机位、双人互动、LoRA 与 ControlNet 到整组", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                        }
                        Switch(checked = copyFromFirst, onCheckedChange = { copyFromFirst = it })
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("自动套用仪态阶梯递进", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            if (includeUndressing) "7 阶：整洁 → 领口微散 → … → 褪去外套 → 半褪内搭 → 被褥遮挡"
                            else "4 阶：整理完好 → 领口松散 → 微乱泛红 → 汗湿凌乱",
                            fontSize = 11.sp,
                            color = HuangguoColors.TextMuted
                        )
                    }
                    Switch(checked = applyWardrobeStepUp, onCheckedChange = { applyWardrobeStepUp = it })
                }
                if (applyWardrobeStepUp && onApplyWithUndressing != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("启用褪衣防穿回递进（后 3 阶）", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = HuangguoColors.MangoGold)
                            Text("到达褪衣阶后自动清空基础服饰锚点，防跨格画回原衣物", fontSize = 10.5.sp, color = HuangguoColors.TextMuted)
                        }
                        Switch(checked = includeUndressing, onCheckedChange = { includeUndressing = it })
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("开启链式图生图（从第 2 镜起）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("后续镜头自动衔接上一镜成图，稳定画风与服化", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                    }
                    Switch(checked = enableChainI2I, onCheckedChange = { enableChainI2I = it })
                }

                Text("统一光影预设（可选）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(label = "不改动", selected = selectedLighting == null) { selectedLighting = null }
                    WebtoonLightingPreset.entries.forEach { preset ->
                        ChipButton(
                            label = preset.label,
                            selected = selectedLighting == preset
                        ) { selectedLighting = preset }
                    }
                }

                Text("统一画幅比例（可选）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    aspectChoices.forEach { (value, label) ->
                        ChipButton(
                            label = label,
                            selected = selectedAspect == value
                        ) { selectedAspect = value }
                    }
                }

                Text("批量生图模型覆盖（可选）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(label = "不改动", selected = modelOverrideChoice == null, enabled = !modelApplying) {
                        modelOverrideChoice = null
                        modelApplyMessage = null
                    }
                    ChipButton(label = "跟随全局默认", selected = modelOverrideChoice == MODEL_BATCH_RESET_ID, enabled = !modelApplying) {
                        modelOverrideChoice = MODEL_BATCH_RESET_ID
                        modelApplyMessage = null
                    }
                    ChipButton(label = "Sunburst", selected = modelOverrideChoice == MODEL_BATCH_SUNBURST_ID, enabled = !modelApplying) {
                        modelOverrideChoice = MODEL_BATCH_SUNBURST_ID
                        modelApplyMessage = null
                    }
                    ChipButton(label = "Flash", selected = modelOverrideChoice == MODEL_BATCH_FLASH_ID, enabled = !modelApplying) {
                        modelOverrideChoice = MODEL_BATCH_FLASH_ID
                        modelApplyMessage = null
                    }
                    availableModels.filter { m ->
                        !m.second.contains("gpt-image-2.6-sunburst", ignoreCase = true) &&
                            !m.second.contains("agnes-image-2.5-flash", ignoreCase = true)
                    }.take(6).forEach { m ->
                        ChipButton(
                            label = m.third.take(12),
                            selected = modelOverrideChoice == m.first,
                            enabled = !modelApplying
                        ) {
                            modelOverrideChoice = m.first
                            modelApplyMessage = null
                        }
                    }
                    ChipButton(label = "自定义模型…", selected = modelOverrideChoice == MODEL_BATCH_CUSTOM_ID, enabled = !modelApplying) {
                        modelOverrideChoice = MODEL_BATCH_CUSTOM_ID
                        modelApplyMessage = null
                    }
                }
                if (modelOverrideChoice == MODEL_BATCH_CUSTOM_ID) {
                    OutlinedTextField(
                        value = customModelOverride,
                        onValueChange = { customModelOverride = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("模型 ID / 档案 ID / 模型名") },
                        placeholder = { Text("例如 gpt-image-2.6-sunburst 或 agnes-image-2.5-flash") },
                        enabled = !modelApplying
                    )
                }
                modelApplyMessage?.let { msg ->
                    Text(
                        text = msg,
                        fontSize = 11.sp,
                        color = if (msg.startsWith("批量模型覆盖失败") || msg.startsWith("模型已写入")) Color(0xFFFF8A80) else HuangguoColors.MangoGold
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && !modelApplying && editableShots.isNotEmpty() &&
                    (modelOverrideChoice != MODEL_BATCH_CUSTOM_ID || customModelOverride.trim().isNotBlank()),
                onClick = { submitBatchDirector() }
            ) {
                Text(if (busy || modelApplying) "应用中..." else "批量应用")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val renderedCount = ordered.count { it.keyframeLocalPath.isNotBlank() }
                if (onBatchRefineFaces != null && renderedCount > 0) {
                    TextButton(enabled = !busy, onClick = onBatchRefineFaces) {
                        Text("批量修脸($renderedCount)")
                    }
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

/**
 * 收藏当前分镜成图为可复用构图/姿势模板对话框。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SavePoseTemplateDialog(
    shotIndex: Int,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (name: String, categoryTag: String) -> Unit
) {
    var nameDraft by remember { mutableStateOf("镜#$shotIndex 构图模板") }
    val presetTags = listOf("壁咚", "背后环抱", "俯身压制", "咫尺对视", "仰视特写", "通用构图")
    var selectedTag by remember { mutableStateOf(presetTags.first()) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("收藏为姿势/构图模板", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = { Text("模板名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("分类标签", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presetTags.forEach { tag ->
                        ChipButton(label = tag, selected = selectedTag == tag) { selectedTag = tag }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = { onConfirm(nameDraft, selectedTag) }) {
                Text(if (busy) "保存中..." else "收藏模板")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        }
    )
}

/**
 * 构图/姿势参考模板库选择对话框：一键挂载 ControlNet 姿势参考与双人互动标签。
 */
@Composable
internal fun WebtoonPoseTemplatePickerDialog(
    shotIndex: Int,
    loadTemplates: suspend () -> Result<List<WebtoonPoseTemplate>>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onApplyTemplate: (WebtoonPoseTemplate) -> Unit,
    onDeleteTemplate: ((WebtoonPoseTemplate) -> Unit)? = null,
    onApplyTemplateWithPreprocessor: ((WebtoonPoseTemplate, com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor) -> Unit)? = null,
    onApplyTemplateWithOptions: ((WebtoonPoseTemplate, com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor, Boolean) -> Unit)? = null,
    onRenameTemplate: ((WebtoonPoseTemplate, String, String) -> Unit)? = null
) {
    var templates by remember { mutableStateOf<List<WebtoonPoseTemplate>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableStateOf(0) }
    var selectedCategory by remember { mutableStateOf("全部") }
    var selectedPreprocessor by remember { mutableStateOf(com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.OPENPOSE) }
    var poseImageOnly by remember { mutableStateOf(false) }
    var previewTemplate by remember { mutableStateOf<WebtoonPoseTemplate?>(null) }
    var editingTemplate by remember { mutableStateOf<WebtoonPoseTemplate?>(null) }
    var editNameDraft by remember { mutableStateOf("") }
    var editTagDraft by remember { mutableStateOf("") }

    fun applySelected(tpl: WebtoonPoseTemplate) {
        when {
            onApplyTemplateWithOptions != null -> onApplyTemplateWithOptions(tpl, selectedPreprocessor, poseImageOnly)
            onApplyTemplateWithPreprocessor != null -> onApplyTemplateWithPreprocessor(tpl, selectedPreprocessor)
            else -> onApplyTemplate(tpl)
        }
    }

    LaunchedEffect(refreshKey) {
        loading = true
        loadTemplates().onSuccess { templates = it }
        loading = false
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("镜 #$shotIndex · 姿势/构图模板库", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (loading) {
                    Text("正在加载模板库...", color = HuangguoColors.TextMuted, fontSize = 12.sp)
                } else if (templates.isEmpty()) {
                    Text(
                        text = "还没有收藏的姿势模板。\n在任意已出图分镜上点击「藏姿势」，即可把构图极佳的成图存为跨章复用模板。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                } else {
                    val categories = remember(templates) {
                        listOf("全部") + templates.map { it.categoryTag }.filter { it.isNotBlank() }.distinct()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("预处理器", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        listOf(
                            com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.OPENPOSE to "OpenPose",
                            com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.DEPTH to "Depth",
                            com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.LINEART to "Lineart",
                            com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor.CANNY to "Canny"
                        ).forEach { (prep, label) ->
                            ChipButton(label = label, selected = selectedPreprocessor == prep) {
                                selectedPreprocessor = prep
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("仅挂姿势图（不覆写机位/格高/双人站位）", fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                            Text("适合仅参考骨架轮廓，保留本镜已有导演设定", fontSize = 10.sp, color = HuangguoColors.TextMuted)
                        }
                        Switch(checked = poseImageOnly, onCheckedChange = { poseImageOnly = it })
                    }
                    if (categories.size > 2) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            categories.forEach { cat ->
                                ChipButton(label = cat, selected = selectedCategory == cat) {
                                    selectedCategory = cat
                                }
                            }
                        }
                    }
                    val visibleTemplates = if (selectedCategory == "全部") templates else templates.filter { it.categoryTag == selectedCategory }
                    visibleTemplates.forEach { tpl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .border(0.5.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                                .clickable(enabled = !busy) { applySelected(tpl) }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(52.dp)
                                    .height(65.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF24232B))
                                    .clickable { previewTemplate = tpl },
                                contentAlignment = Alignment.Center
                            ) {
                                AsyncImage(
                                    model = File(tpl.imagePath),
                                    contentDescription = tpl.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .width(52.dp)
                                        .height(65.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xFF24232B))
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tpl.name,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${tpl.categoryTag} · ${tpl.cameraAngle.label} · ${tpl.panelRhythm.shortBadge}",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (onRenameTemplate != null) {
                                TextButton(
                                    enabled = !busy,
                                    onClick = {
                                        editingTemplate = tpl
                                        editNameDraft = tpl.name
                                        editTagDraft = tpl.categoryTag
                                    }
                                ) { Text("改", fontSize = 11.sp) }
                            }
                            if (onDeleteTemplate != null) {
                                TextButton(
                                    enabled = !busy,
                                    onClick = {
                                        onDeleteTemplate(tpl)
                                        refreshKey++
                                    }
                                ) { Text("删", fontSize = 11.sp, color = Color(0xFFFF7A7A)) }
                            }
                            TextButton(
                                enabled = !busy,
                                onClick = { applySelected(tpl) }
                            ) { Text("套用", fontSize = 12.sp) }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") }
        }
    )

    previewTemplate?.let { tpl ->
        Dialog(
            onDismissRequest = { previewTemplate = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF14131A))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "${tpl.name} · ${tpl.categoryTag}",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                AsyncImage(
                    model = File(tpl.imagePath),
                    contentDescription = tpl.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 460.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black)
                )
                Text(
                    text = "${tpl.cameraAngle.label} · ${tpl.panelRhythm.shortBadge} · ${tpl.twoShotStaging.label}",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = { previewTemplate = null }) { Text("关闭预览") }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            previewTemplate = null
                            applySelected(tpl)
                        }
                    ) { Text(if (poseImageOnly) "仅挂此姿势图" else "套用此模板", color = HuangguoColors.MangoGold) }
                }
            }
        }
    }

    editingTemplate?.let { tpl ->
        AlertDialog(
            onDismissRequest = { editingTemplate = null },
            title = { Text("编辑姿势模板", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editNameDraft,
                        onValueChange = { editNameDraft = it },
                        label = { Text("模板名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = editTagDraft,
                        onValueChange = { editTagDraft = it },
                        label = { Text("分类标签（如：壁咚、俯身压制）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && editNameDraft.trim().isNotEmpty(),
                    onClick = {
                        val cleanName = editNameDraft.trim()
                        val cleanTag = editTagDraft.trim().ifBlank { "通用构图" }
                        onRenameTemplate?.invoke(tpl, cleanName, cleanTag)
                        templates = templates.map {
                            if (it.id == tpl.id) it.copy(name = cleanName, categoryTag = cleanTag) else it
                        }
                        editingTemplate = null
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingTemplate = null }) { Text("取消") }
            }
        )
    }
}
