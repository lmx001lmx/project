package com.huangguo.drama

import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theater.VerticalPlayerScreen
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.BatchGenerationWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        val app = application as HuangguoApp
        setContent {
            HuangguoTheme {
                HuangguoRootApp(
                    repository = app.repository,
                    onSpeakDialogue = { text -> app.ttsHelper.speakDialogue(text) }
                )
            }
        }
    }
}

internal enum class TopTab(val route: String, val label: String, val icon: ImageVector) {
    WORKBENCH("workbench", "工作台", HuangguoIcons.MovieCreation),
    QUEUE("queue", "生成队列", HuangguoIcons.AutoAwesome),
    MODELS("models", "模型引擎", HuangguoIcons.Tune)
}

private val TOP_TAB_ROUTES: Set<String> = TopTab.entries.map { it.route }.toSet()

internal fun buildPlayerRoute(dramaId: String, episodeNumber: Int? = null): String {
    val encodedId = Uri.encode(dramaId.trim())
    return if (episodeNumber != null && episodeNumber > 0) {
        "player/$encodedId?episode=$episodeNumber"
    } else {
        "player/$encodedId"
    }
}

internal fun buildStudioRoute(projectId: String): String =
    "studio/${Uri.encode(projectId.trim())}"

private fun WorkInfo.toQueueTaskItem(episodeTitleById: Map<String, String> = emptyMap()): QueueTaskItem {
    val epId = progress.getString(BatchGenerationWorker.KEY_EPISODE_ID)
        ?: outputData.getString(BatchGenerationWorker.KEY_EPISODE_ID)
        ?: tags.firstOrNull { it.startsWith("batch_ep_") || it.startsWith("auto_produce_") }
            ?.removePrefix("batch_ep_")
            ?.removePrefix("auto_produce_")
        ?: id.toString().take(8)
    val isAutoProduce = tags.any { it.startsWith("auto_produce_") }
    val titlePrefix = if (isAutoProduce) "全自动出片" else "批量分镜生成"
    val stage = progress.getString(BatchGenerationWorker.KEY_STAGE).orEmpty()
    val defaultProgress = if (state == WorkInfo.State.SUCCEEDED) 100 else 0
    val percent = progress.getInt(BatchGenerationWorker.KEY_PROGRESS_PERCENT, defaultProgress).coerceIn(0, 100)
    val isRunning = state == WorkInfo.State.RUNNING ||
        state == WorkInfo.State.ENQUEUED ||
        state == WorkInfo.State.BLOCKED
    val stateLabel = when (state) {
        WorkInfo.State.ENQUEUED -> "排队等待中"
        WorkInfo.State.RUNNING -> if (stage.isNotBlank()) "执行中 · $stage" else "执行中"
        WorkInfo.State.SUCCEEDED -> "已完成"
        WorkInfo.State.FAILED -> "执行失败"
        WorkInfo.State.BLOCKED -> "等待依赖"
        WorkInfo.State.CANCELLED -> "已取消"
    }
    return QueueTaskItem(
        id = id.toString(),
        title = "$titlePrefix · ${episodeTitleById[epId] ?: "剧集 #${epId.removePrefix("ep_").take(8)}"}",
        stateLabel = stateLabel,
        progressPercent = percent,
        isRunning = isRunning
    )
}

@Composable
fun HuangguoRootApp(
    repository: DramaRepository,
    onSpeakDialogue: (String) -> Unit
) {
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()

    val projects by repository.projectsFlow.collectAsState(initial = emptyList())
    val dramas by repository.theaterDramasFlow.collectAsState(initial = emptyList())
    val allEpisodes by repository.allTheaterEpisodesFlow.collectAsState(initial = emptyList())
    val followedDramas by repository.followedDramasFlow.collectAsState(initial = emptyList())
    val watchHistory by repository.watchHistoryFlow.collectAsState(initial = emptyList())
    val videoConfigs by repository.videoConfigsFlow.collectAsState(initial = emptyList())
    val context = LocalContext.current
    val llmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val imageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    val ttsConfig by repository.ttsConfigFlow.collectAsState(initial = TtsModelConfig())
    val lipSyncConfig by repository.lipSyncConfigFlow.collectAsState(initial = LipSyncModelConfig())
    val imageHostConfig by repository.imageHostConfigFlow.collectAsState(initial = ImageHostConfig())
    val activeProviderId by repository.activeProviderIdFlow.collectAsState(initial = VideoProviderType.LOCAL_DEMO.id)
    val taskLogs by repository.taskLogsFlow.collectAsState(initial = emptyList())
    val readyVideoUris by repository.readyVideoUris.collectAsState()

    val batchWorkInfos by remember(context) {
        runCatching {
            WorkManager.getInstance(context)
                .getWorkInfosByTagFlow(BatchGenerationWorker::class.java.name)
        }.getOrElse { flowOf(emptyList()) }
    }.collectAsState(initial = emptyList())

    val episodeTitleById = remember(allEpisodes) {
        allEpisodes.associate { it.id to "第${it.episodeNumber}集 ${it.title}" }
    }
    val queueTasks = remember(batchWorkInfos, episodeTitleById) {
        batchWorkInfos
            .sortedByDescending { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
            .map { it.toQueueTaskItem(episodeTitleById) }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute in TOP_TAB_ROUTES
    var isCreatingProject by remember { mutableStateOf(false) }

    fun navigateTopTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = HuangguoColors.ObsidianBg,
        bottomBar = {
            if (showBottomBar) {
                HuangguoBottomBar(
                    currentRoute = currentRoute,
                    runningQueueCount = queueTasks.count { it.isRunning },
                    onSelectTab = { navigateTopTab(it.route) }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopTab.WORKBENCH.route,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = if (showBottomBar) innerPadding.calculateBottomPadding() else 0.dp)
        ) {
            composable(TopTab.WORKBENCH.route) {
                WorkbenchProjectsScreen(
                    projects = projects,
                    videoConfigs = videoConfigs,
                    activeDefaultProviderId = activeProviderId,
                    onOpenProject = { projectId ->
                        if (projectId.isNotBlank()) navController.navigate(buildStudioRoute(projectId))
                    },
                    onCreateProject = { title, genre, logline, style, providerId ->
                        if (!isCreatingProject) {
                            scope.launch {
                                isCreatingProject = true
                                try {
                                    val created = repository.createProject(title, genre, logline, style, providerId)
                                    repository.generateScriptAndStoryboard(created.id, logline, 2, 4)
                                    navController.navigate(buildStudioRoute(created.id))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    isCreatingProject = false
                                }
                            }
                        }
                    },
                    onDeleteProject = { id ->
                        scope.launch { repository.deleteProject(id) }
                    },
                    onGoToModelHub = { navigateTopTab(TopTab.MODELS.route) },
                    onImportProjectBackup = { backupFile ->
                        repository.importProjectBackupJson(backupFile)
                    }
                )
            }

            composable(TopTab.QUEUE.route) {
                GenerationQueueScreen(
                    activeTasks = queueTasks,
                    taskLogs = taskLogs,
                    projects = projects,
                    onCancelTask = { taskId ->
                        runCatching {
                            WorkManager.getInstance(context).cancelWorkById(UUID.fromString(taskId))
                        }
                    },
                    onOpenProject = { projectId ->
                        if (projectId.isNotBlank()) navController.navigate(buildStudioRoute(projectId))
                    },
                    onGoToModelHub = { navigateTopTab(TopTab.MODELS.route) },
                    onGoToWorkbench = { navigateTopTab(TopTab.WORKBENCH.route) }
                )
            }

            composable(
                route = "player/{dramaId}?episode={episode}",
                arguments = listOf(
                    navArgument("dramaId") { type = NavType.StringType },
                    navArgument("episode") {
                        type = NavType.IntType
                        defaultValue = -1
                    }
                )
            ) { entry ->
                val dramaId = entry.arguments?.getString("dramaId")?.takeIf { it.isNotBlank() }
                val episodeNum = entry.arguments?.getInt("episode")?.takeIf { it > 0 }
                VerticalPlayerScreen(
                    dramas = dramas,
                    allEpisodes = allEpisodes,
                    readyVideoUris = readyVideoUris,
                    initialDramaId = dramaId,
                    initialEpisodeNumber = episodeNum,
                    showBackButton = true,
                    onBack = { navController.popBackStack() },
                    onToggleFollow = { drama ->
                        scope.launch { repository.toggleFollowDrama(drama.id, drama.isFollowed) }
                    },
                    onToggleLikeEpisode = { ep ->
                        scope.launch { repository.toggleLikeEpisode(ep) }
                    },
                    onSendDanmaku = { ep, text ->
                        scope.launch { repository.appendDanmaku(ep, text) }
                    },
                    onRecordWatch = { dId, epNum ->
                        scope.launch { repository.recordWatchHistory(dId, epNum) }
                    },
                    onRemixToWorkbench = { drama ->
                        if (!isCreatingProject) {
                            scope.launch {
                                isCreatingProject = true
                                try {
                                    val eps = allEpisodes.filter { it.dramaId == drama.id }
                                    val created = repository.forkDramaIntoWorkbench(drama, eps)
                                    navController.navigate(buildStudioRoute(created.id))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    isCreatingProject = false
                                }
                            }
                        }
                    },
                    onEnsureEpisodeReady = { ep ->
                        scope.launch { repository.ensureTheaterEpisodeReady(ep) }
                    }
                )
            }

            composable(
                route = "studio/{projectId}",
                arguments = listOf(navArgument("projectId") { type = NavType.StringType })
            ) { entry ->
                val projectId = entry.arguments?.getString("projectId").orEmpty()
                val project by repository.observeProject(projectId).collectAsState(initial = null)
                val chars by repository.observeCharacters(projectId).collectAsState(initial = emptyList())
                val scenes by repository.observeScenes(projectId).collectAsState(initial = emptyList())
                val takes by repository.observeProjectTakes(projectId).collectAsState(initial = emptyList())
                val eps by repository.observeEpisodes(projectId).collectAsState(initial = emptyList())
                val shots by repository.observeProjectShots(projectId).collectAsState(initial = emptyList())

                val activeProj = project
                if (activeProj != null) {
                    ProjectStudioScreen(
                        project = activeProj,
                        characters = chars,
                        episodes = eps,
                        allShots = shots,
                        videoConfigs = videoConfigs,
                        onBack = { navController.popBackStack() },
                        onGenerateScript = { premise, epCount, shotsPerEp ->
                            repository.generateScriptAndStoryboard(projectId, premise, epCount, shotsPerEp)
                        },
                        onSaveCharacter = { ch -> scope.launch { repository.saveCharacter(ch) } },
                        onDeleteCharacter = { chId -> scope.launch { repository.deleteCharacter(chId) } },
                        onSaveShot = { shot -> scope.launch { repository.saveShot(shot) } },
                        onDeleteShot = { shotId -> scope.launch { repository.deleteShot(shotId) } },
                        onGenerateShotVideo = { shotId -> repository.generateShotVideo(shotId) },
                        onBatchGenerateEpisode = { epId -> repository.generateAllShotsInEpisode(epId) },
                        onAssembleEpisode = { epId, burnSubtitles, bgmFile, onProgress ->
                            repository.assembleEpisodeVideo(
                                episodeId = epId,
                                exportToGallery = true,
                                burnSubtitles = burnSubtitles,
                                bgmFile = bgmFile,
                                onProgress = onProgress
                            )
                        },
                        onPublishToTheater = { epId ->
                            repository.publishEpisodeToTheater(projectId, epId).map { }
                        },
                        onSpeakDialogue = onSpeakDialogue,
                        onGoToModelHub = { navigateTopTab(TopTab.MODELS.route) },
                        onOpenTheater = { navigateTopTab(TopTab.WORKBENCH.route) },
                        scenes = scenes,
                        takes = takes,
                        onSaveScene = { sc -> scope.launch { repository.saveScene(sc) } },
                        onDeleteScene = { scId -> scope.launch { repository.deleteScene(scId) } },
                        onGenerateKeyframe = { shotId -> repository.generateShotKeyframe(shotId) },
                        onExtractPrevTailFrame = { shotId -> repository.extractPreviousTailFrameToShot(shotId) },
                        onGenerateShotAudio = { shotId -> repository.generateShotAudio(shotId) },
                        onApplyLipSync = { shotId -> repository.applyLipSyncToShot(shotId) },
                        onUploadLocalImage = { file -> repository.uploadLocalImageToHost(file) },
                        onAutoProduceEpisode = { epId, onProg ->
                            repository.produceEpisodeAuto(episodeId = epId, onProgress = onProg)
                        },
                        onSelectShotTake = { shotId, take -> scope.launch { repository.selectShotTake(shotId, take) } },
                        onEnqueueBackgroundBatch = { epId -> BatchGenerationScheduler.enqueueEpisode(context, epId) },
                        onExportJianyingDraft = { epId -> repository.exportJianyingDraft(epId) },
                        onGenerateCharacterPortrait = { charId -> repository.generateCharacterPortrait(charId) },
                        onGenerateSceneConceptArt = { sceneId -> repository.generateSceneConceptArt(sceneId) },
                        onExportEpisodeSrt = { epId -> repository.exportEpisodeSrt(epId) },
                        onAutoProduceEpisodeWithOptions = { epId, enableAutoLipSync, onProg ->
                            repository.produceEpisodeAuto(
                                episodeId = epId,
                                enableAutoLipSync = enableAutoLipSync,
                                onProgress = onProg
                            )
                        },
                        onAssembleEpisodeWithBgmVolume = { epId, burnSubtitles, bgmFile, bgmVolume, onProgress ->
                            repository.assembleEpisodeVideo(
                                episodeId = epId,
                                exportToGallery = true,
                                burnSubtitles = burnSubtitles,
                                bgmFile = bgmFile,
                                bgmVolume = bgmVolume,
                                onProgress = onProgress
                            )
                        },
                        onAssembleEpisodeWithOptions = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, filmColorGrade ->
                            repository.assembleEpisodeVideo(
                                episodeId = epId,
                                exportToGallery = true,
                                burnSubtitles = burnSubtitles,
                                bgmFile = bgmFile,
                                bgmVolume = bgmVolume,
                                includeCliffhangerEndCard = includeCliffhangerEndCard,
                                filmColorGrade = filmColorGrade
                            )
                        },
                        onReorderShot = { epId, shotId, moveUp ->
                            repository.reorderShot(epId, shotId, moveUp)
                        },
                        onGenerateBuiltInBgm = { epId, preset ->
                            repository.generateBuiltInBgm(epId, preset)
                        },
                        onUpdateCharacterOutfitState = { charId, outfitState ->
                            repository.updateCharacterOutfitState(projectId, charId, outfitState)
                        },
                        onBindCharacterVoiceRef = { charId, audioFile ->
                            repository.bindCharacterVoiceReference(projectId, charId, audioFile)
                        },
                        onUpdateShotSfxTransition = { shotId, sfxCue, transitionType ->
                            repository.updateShotSfxAndTransition(shotId, sfxCue, transitionType)
                        },
                        onAutoOptimizePacing = { epId ->
                            repository.autoOptimizeEpisodePacing(epId)
                        },
                        onGenerateCoverPoster = { epId ->
                            repository.generateEpisodeCoverPoster(epId)
                        },
                        onExportJianyingZip = { epId, bgmFile ->
                            repository.exportJianyingDraftZip(epId, bgmFile)
                        },
                        onUpdateShotTimeline = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                            repository.updateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                        },
                        onUpdateEpisodeSubtitleStyle = { epId, styleId ->
                            repository.updateEpisodeSubtitleStyle(epId, styleId)
                        },
                        onGenerateNextEpisode = { projId ->
                            repository.generateNextEpisode(projId)
                        },
                        onInspectExportedEpisode = { epId ->
                            repository.inspectExportedEpisode(epId)
                        },
                        onApplyLiveActionPreset = { projId ->
                            repository.applyLiveActionStylePreset(projId)
                        },
                        onBatchGenerateCharactersAndScenes = { projId ->
                            repository.generateAllProjectCharacterPortraitsAndScenes(projId)
                        },
                        onAutoProduceAllEpisodes = { projId, burnSubtitles, enableAutoLipSync, onProg ->
                            repository.autoProduceAllEpisodes(
                                projectId = projId,
                                burnSubtitles = burnSubtitles,
                                enableAutoLipSync = enableAutoLipSync,
                                onProgress = onProg
                            )
                        },
                        onAuditionCharacterVoice = { charId, sampleLine ->
                            repository.auditionCharacterVoice(charId, sampleLine)
                        },
                        onImportNovelSplitEpisodes = { projId, novelText, episodeCount ->
                            repository.importNovelAndSplitEpisodes(projId, novelText, episodeCount)
                        },
                        onUpdateShotLastFrame = { shotId, lastFrameUrl ->
                            repository.updateShotLastFrame(shotId, lastFrameUrl)
                        },
                        onEnqueueBackgroundProduction = { epId ->
                            BatchGenerationScheduler.enqueueAutoProduceEpisode(context, epId)
                        },
                        onEstimateEpisodeCost = { epId ->
                            repository.estimateEpisodeProductionCost(epId)
                        },
                        onExportProjectBackup = { projId ->
                            repository.exportProjectBackupJson(projId)
                        },
                        onRetryFailedShots = { epId ->
                            repository.retryFailedShotsInEpisode(epId)
                        }
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(HuangguoColors.ObsidianBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = if (projectId.isBlank()) "项目参数缺失" else "正在加载项目或项目不存在",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 14.sp
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            TextButton(onClick = { navController.popBackStack() }) {
                                Text("返回工作台", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            composable(TopTab.MODELS.route) {
                ModelHubAndProfileScreen(
                    videoConfigs = videoConfigs,
                    activeDefaultProviderId = activeProviderId,
                    llmConfig = llmConfig,
                    taskLogs = taskLogs,
                    followedDramas = followedDramas,
                    allDramas = dramas,
                    watchHistory = watchHistory,
                    onSaveVideoConfig = { cfg -> scope.launch { repository.saveVideoModelConfig(cfg) } },
                    onSetDefaultProvider = { id -> scope.launch { repository.setActiveDefaultProvider(id) } },
                    onTestProvider = { cfg -> repository.testProviderConnection(cfg) },
                    onSaveLlmConfig = { cfg -> scope.launch { repository.saveLlmConfig(cfg) } },
                    onClearLogs = { scope.launch { repository.clearTaskLogs() } },
                    onPlayDrama = {},
                    onResumeDrama = { _, _ -> },
                    imageConfig = imageConfig,
                    ttsConfig = ttsConfig,
                    lipSyncConfig = lipSyncConfig,
                    imageHostConfig = imageHostConfig,
                    onSaveImageConfig = { cfg -> scope.launch { repository.saveImageConfig(cfg) } },
                    onSaveTtsConfig = { cfg -> scope.launch { repository.saveTtsConfig(cfg) } },
                    onSaveLipSyncConfig = { cfg -> scope.launch { repository.saveLipSyncConfig(cfg) } },
                    onSaveImageHostConfig = { cfg -> scope.launch { repository.saveImageHostConfig(cfg) } }
                )
            }
        }
    }
}

@Composable
private fun HuangguoBottomBar(
    currentRoute: String?,
    runningQueueCount: Int = 0,
    onSelectTab: (TopTab) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFAFFFFFF))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(HuangguoColors.BorderSubtle)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(vertical = 7.dp, horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TopTab.entries.forEach { tab ->
                val selected = currentRoute == tab.route
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectTab(tab) }
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = if (selected) {
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                        } else {
                            Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                        }
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                            modifier = Modifier.size(21.dp)
                        )
                        if (tab == TopTab.QUEUE && runningQueueCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(HuangguoColors.MangoGold)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = tab.label,
                        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }
    }
}
