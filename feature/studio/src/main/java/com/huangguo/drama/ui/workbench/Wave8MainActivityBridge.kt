package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import com.huangguo.drama.domain.ComicSearchPanel
import com.huangguo.drama.data.loadComicSearchPanels
import androidx.compose.runtime.remember
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.applySingleShotRewrite
import com.huangguo.drama.data.batchDeleteShots
import com.huangguo.drama.data.batchSetShotsLocked
import com.huangguo.drama.data.mergeAdjacentStoryboardShots
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.data.reorderStoryboardShot
import com.huangguo.drama.data.splitStoryboardShot
import com.huangguo.drama.data.withScriptBilling
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 构建 Wave-8 工作室动作桥接包。
 * 抽离为独立顶层函数，避免 `MainActivity` 字节码膨胀触发 `MethodTooLargeException`。
 */
fun buildStudioWave8Actions(
    repo: DramaRepository,
    allShotsProvider: () -> List<StoryboardShot>,
    onOpenGlobalSearch: () -> Unit,
    onOpenSingleShotRewrite: (String) -> Unit,
    onOpenProjectModelRouting: (String) -> Unit,
): StudioWave8Actions = StudioWave8Actions(
    onSplitShot = { shotId ->
        withContext(Dispatchers.IO) { repo.splitStoryboardShot(shotId) }
    },
    onMergeWithNextShot = { firstShotId, secondShotId ->
        withContext(Dispatchers.IO) { repo.mergeAdjacentStoryboardShots(firstShotId, secondShotId) }
    },
    onMoveShot = { episodeId, shotId, targetIndex ->
        withContext(Dispatchers.IO) {
            val episodeShots = allShotsProvider()
                .filter { it.episodeId == episodeId }
                .sortedBy { it.shotIndex }
            val fromIndex = episodeShots.indexOfFirst { it.id == shotId }
            if (fromIndex < 0) {
                Result.failure(IllegalArgumentException("未找到分镜：$shotId"))
            } else {
                repo.reorderStoryboardShot(episodeId, fromIndex, targetIndex).map { Unit }
            }
        }
    },
    onBatchLockShots = { shotIds, locked ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable { repo.batchSetShotsLocked(shotIds, locked) }
        }
    },
    onBatchDeleteShots = { episodeId, shotIds ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable { repo.batchDeleteShots(episodeId, shotIds) }
        }
    },
    onOpenGlobalSearch = onOpenGlobalSearch,
    onOpenSingleShotRewrite = onOpenSingleShotRewrite,
    onOpenProjectModelRouting = onOpenProjectModelRouting,
)

/**
 * 统一承载 Wave-8 工作室三大弹窗：全剧全局搜索、单镜 AI 精修、单项目级模型路由覆写。
 */
@Composable
fun Wave8StudioModalHost(
    repo: DramaRepository,
    rewriter: SingleShotAiRewriter?,
    scope: CoroutineScope,
    project: DramaProject,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    llmConfig: LlmModelConfig,
    configuredImageProviderId: String = "",
    onOpenModelCenter: (() -> Unit)? = null,
    globalDefaultImageModel: String,
    showGlobalSearch: Boolean,
    onDismissGlobalSearch: () -> Unit,
    onJumpToComic: (String, String) -> Unit,
    onJumpToEpisodeShot: (episodeId: String, shotId: String) -> Unit,
    rewriteTargetShotId: String?,
    onDismissSingleShotRewrite: () -> Unit,
    showModelRouting: Boolean,
    projectRoutingConfig: ProjectModelRoutingConfig,
    routingCorruptionNotice: String? = null,
    onProjectRoutingUpdated: (ProjectModelRoutingConfig) -> Unit,
    onDismissModelRouting: () -> Unit,
    reviewNotesByShotId: Map<String, List<ShotReviewNote>> = emptyMap(),
    onRewriteApplied: () -> Unit = {},
    onMessage: (String) -> Unit = {}
) {
    if (showGlobalSearch) {
        val comicPanels = remember(project.id) { mutableStateOf(emptyList<ComicSearchPanel>()) }
        val loading = remember(project.id) { mutableStateOf(true) }
        val error = remember(project.id) { mutableStateOf<String?>(null) }
        val retry = remember(project.id) { mutableStateOf(0) }
        LaunchedEffect(project.id, retry.value) {
            loading.value = true
            error.value = null
            try {
                comicPanels.value = repo.loadComicSearchPanels(project.id)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error.value = "漫画检索数据读取失败：${failure.message.orEmpty()}"
            } finally {
                loading.value = false
            }
        }
        val shotsByEp = allShots.groupBy { it.episodeId }
        val charNames = characters.associate { it.id to it.name }
        val sceneNames = scenes.associate { it.id to it.name }
        val reviewNoteTextByShotId = reviewNotesByShotId
            .mapValues { (_, notes) ->
                notes.mapNotNull { note ->
                    val comment = note.comment.trim()
                    if (comment.isEmpty()) null else comment
                }.joinToString("；")
            }
            .filterValues { it.isNotEmpty() }
        ProjectGlobalSearchDialog(
            comicPanels = comicPanels.value,
            isLoading = loading.value,
            loadError = error.value,
            onRetry = { retry.value++ },
            onSelectComic = { chapterId, panelId ->
                onDismissGlobalSearch()
                onJumpToComic(chapterId, panelId)
            },
            episodes = episodes,
            shotsByEpisodeId = shotsByEp,
            reviewNotesByShotId = reviewNoteTextByShotId,
            characterNamesById = charNames,
            sceneNamesById = sceneNames,
            onDismiss = onDismissGlobalSearch,
            onSelectHit = { epId, shotId ->
                onDismissGlobalSearch()
                onJumpToEpisodeShot(epId, shotId)
            }
        )
    }

    val targetShot = rewriteTargetShotId?.let { id -> allShots.firstOrNull { it.id == id } }
    val activeRewriter = rewriter
    if (targetShot != null && activeRewriter != null) {
        val ep = episodes.firstOrNull { it.id == targetShot.episodeId }
        val epShots = allShots.filter { it.episodeId == targetShot.episodeId }.sortedBy { it.shotIndex }
        val idx = epShots.indexOfFirst { it.id == targetShot.id }
        val rewriteContext = ShotRewriteContext(
            projectTitle = project.title,
            aspectRatio = project.aspectRatio,
            visualStyle = project.visualStyle,
            episodeTitle = ep?.title.orEmpty(),
            previousShot = epShots.getOrNull(idx - 1),
            currentShot = targetShot,
            nextShot = epShots.getOrNull(idx + 1),
            characterNotes = characters.filter { it.id in targetShot.characterIds }.joinToString("；") { "${it.name}：${it.appearancePrompt}" }
        )
        // Dispose the proposal and its generation scope when any source changes.
        androidx.compose.runtime.key(rewriteContext, projectRoutingConfig, llmConfig) {
            SingleShotRewriteDialog(
                context = rewriteContext,
                onGenerateProposal = { preset, instruction ->
                    repo.withScriptBilling(project.id) {
                        val resolved = repo.resolveLlmConfigForProject(project.id)
                        activeRewriter.rewriteShot(resolved, rewriteContext, preset, instruction) { amount, label ->
                            repo.assertWithinBudget(project.id, amount, label)
                        }
                    }
                },
                onApplyProposal = { proposal: ShotRewriteProposal ->
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            repo.applySingleShotRewrite(
                                shotId = targetShot.id,
                                visualPrompt = proposal.visualPrompt,
                                dialogue = proposal.dialogue,
                                expectedShot = targetShot
                            )
                        }
                        result.onSuccess {
                            onRewriteApplied()
                            onDismissSingleShotRewrite()
                            onMessage("已应用第 ${targetShot.shotIndex} 镜 AI 改写")
                        }.onFailure { error ->
                            onMessage(error.message?.takeIf { it.isNotBlank() } ?: "应用分镜改写失败")
                        }
                    }
                },
                onDismiss = onDismissSingleShotRewrite
            )
        }
    }

    if (showModelRouting) {
        ProjectModelRoutingDialog(
            projectTitle = project.title,
            currentConfig = projectRoutingConfig,
            configuredImageProviderId = configuredImageProviderId,
            onOpenModelCenter = onOpenModelCenter?.let { openModels ->
                {
                    onDismissModelRouting()
                    openModels()
                }
            },
            globalDefaultLlmModel = llmConfig.modelName,
            globalDefaultImageModel = globalDefaultImageModel,
            corruptionNotice = routingCorruptionNotice,
            onSaveRouting = { updated ->
                scope.launch {
                    runCatchingCancellable {
                        withContext(Dispatchers.IO) {
                            repo.projectModelRoutingStore
                                .saveRouting(updated.copy(projectId = project.id))
                        }
                    }.onSuccess { saved ->
                        onProjectRoutingUpdated(saved)
                        onDismissModelRouting()
                    }.onFailure { err ->
                        onMessage(err.message ?: "保存项目路由失败，请重试")
                    }
                }
            },
            onClearRouting = {
                scope.launch {
                    runCatchingCancellable {
                        withContext(Dispatchers.IO) {
                            repo.projectModelRoutingStore.clearRouting(project.id)
                        }
                    }.onSuccess {
                        onProjectRoutingUpdated(ProjectModelRoutingConfig(projectId = project.id))
                        onDismissModelRouting()
                    }.onFailure { err ->
                        onMessage(err.message ?: "清除项目路由失败，请重试")
                    }
                }
            },
            onDismiss = onDismissModelRouting
        )
    }
}
