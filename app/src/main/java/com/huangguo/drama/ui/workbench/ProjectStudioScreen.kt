package com.huangguo.drama.ui.workbench

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightStatus
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.components.ShotStatusBadge
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import java.util.UUID

data class ProjectStudioWave2Actions(
    val onLoadEpisodeReviewNotes: (suspend (episodeId: String) -> List<ShotReviewNote>)? = null,
    val onAddShotReviewNote: (suspend (projectId: String, episodeId: String, shotId: String, tag: ReviewIssueTag, comment: String) -> ShotReviewNote)? = null,
    val onToggleShotReviewNoteResolved: (suspend (noteId: String, resolved: Boolean) -> ShotReviewNote?)? = null,
    val onDeleteShotReviewNote: (suspend (noteId: String) -> Boolean)? = null,
    val onGenerateCharacterTurnaround: (suspend (projectId: String, characterId: String) -> Result<File>)? = null,
    val onLoadTurnaroundCharacterIds: (suspend (projectId: String) -> Set<String>)? = null,
    val onLoadEpisodeSnapshots: (suspend (episodeId: String) -> List<EpisodeSnapshot>)? = null,
    val onSaveEpisodeSnapshot: (suspend (projectId: String, episodeId: String, label: String) -> Result<EpisodeSnapshot>)? = null,
    val onRestoreEpisodeSnapshot: (suspend (episodeId: String, snapshotId: String) -> Result<List<StoryboardShot>>)? = null,
    val onDeleteEpisodeSnapshot: (suspend (episodeId: String, snapshotId: String) -> Boolean)? = null,
    val onPreviewBatchReplace: (suspend (projectId: String, episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope, ignoreCase: Boolean) -> BatchReplacePreview)? = null,
    val onApplyBatchReplace: (suspend (projectId: String, episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope, ignoreCase: Boolean) -> Result<BatchReplacePreview>)? = null,
    val onLoadStyleControls: (suspend (projectId: String) -> ProjectStyleControls)? = null,
    val onUpdateStyleControls: (suspend (projectId: String, moodboardLocalPath: String, moodboardUrl: String, globalSeed: Long?) -> ProjectStyleControls)? = null,
    val onLoadCharacterVoiceSpeeds: (suspend () -> Map<String, Float>)? = null,
    val onUpdateCharacterVoiceSpeed: (suspend (characterId: String, speed: Float) -> Float)? = null,
    val onExtractShotFrameAtMs: (suspend (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Result<File>)? = null
)

private class ProjectStudioSessionState {
    var previewClips by mutableStateOf<List<PreviewClip>?>(null)
    var previewBgmPath by mutableStateOf("")
    var previewBgmVolume by mutableFloatStateOf(0f)
    var statusBanner by mutableStateOf<String?>(null)
    var isGeneratingScript by mutableStateOf(false)
    var isImportingNovel by mutableStateOf(false)
    var isImportingNovelFile by mutableStateOf(false)
    var isImportingAudioFirst by mutableStateOf(false)
    var isAdaptingFaithfully by mutableStateOf(false)
    var isBatchAdaptingFaithfully by mutableStateOf(false)
    var isExtractingStoryBible by mutableStateOf(false)
    var isMergingLongFilm by mutableStateOf(false)
    var isBuildingChapterTimestamps by mutableStateOf(false)
    var lastLongFilmOutput by mutableStateOf<Pair<File, File>?>(null)
    var lastLongFilmPath by mutableStateOf<String?>(null)
    var isUpdatingNovelSource by mutableStateOf(false)
    var isInsertingShot by mutableStateOf(false)
    var isExportingMarkdown by mutableStateOf(false)
    var isExportingLongFilmToGallery by mutableStateOf(false)
    var isCleaningCache by mutableStateOf(false)
    var isContinuingNextEpisode by mutableStateOf(false)
    var isInspectingQa by mutableStateOf(false)
    var qaReportsByEpisode by mutableStateOf<Map<String, EpisodeQaReport>>(emptyMap())
    var isEstimatingCost by mutableStateOf(false)
    var productionCostByEpisode by mutableStateOf<Map<String, ProductionCostEstimate>>(emptyMap())
    var isExportingBackup by mutableStateOf(false)
    var lastProjectBackup by mutableStateOf<ProjectBackupSummary?>(null)
    var isSplittingEpisode by mutableStateOf(false)
    var isMergingEpisodeWithNext by mutableStateOf(false)
    var isAutoAssigningVoices by mutableStateOf(false)
    var isMergingCharacters by mutableStateOf(false)
    var isExportingPortableZip by mutableStateOf(false)
    var lastPortableZipFile by mutableStateOf<File?>(null)
    var isBatchGenerating by mutableStateOf(false)
    var isBatchGeneratingAssets by mutableStateOf(false)
    var isAutoProducingAll by mutableStateOf(false)
    var activeVoicePlayer by mutableStateOf<MediaPlayer?>(null)
    var isAssembling by mutableStateOf(false)
    var isExportingJianying by mutableStateOf(false)
    var isExportingSrt by mutableStateOf(false)
    var isPublishing by mutableStateOf(false)
    var isReorderingShots by mutableStateOf(false)
    var isGeneratingCover by mutableStateOf(false)
    var isExportingZip by mutableStateOf(false)
    var busyShotActions by mutableStateOf(emptySet<String>())
    var busyAssetActions by mutableStateOf(emptySet<String>())
    var mergeProgress by mutableIntStateOf(0)
    var isAnalyzingFidelity by mutableStateOf(false)
    var fidelityReportsByEpisode by mutableStateOf<Map<String, NovelFidelityReport>>(emptyMap())
    var isUpdatingStoryMemory by mutableStateOf(false)
    var isBatchDeletingEpisodes by mutableStateOf(false)
    var isSavingGlossary by mutableStateOf(false)
    var isCleaningUnusedAssets by mutableStateOf(false)
    var compiledPromptsByShot by mutableStateOf<Map<String, CompiledPromptPreview>>(emptyMap())
    var isInspectingSync by mutableStateOf(false)
    var isCalibratingDurations by mutableStateOf(false)
    var syncIssuesByEpisode by mutableStateOf<Map<String, List<AudioVideoSyncIssue>>>(emptyMap())
    var isExportingAudiobook by mutableStateOf(false)
    var isExportingWebVtt by mutableStateOf(false)
    var isImportingEditedSrt by mutableStateOf(false)
    var isExportingStoryboardHtml by mutableStateOf(false)
    var isExportingMultiJianying by mutableStateOf(false)
    var isGeneratingCustomCover by mutableStateOf(false)
    var isBuildingPublishKit by mutableStateOf(false)
    var turnaroundCharacterIds by mutableStateOf<Set<String>>(emptySet())
    var styleControls by mutableStateOf(ProjectStyleControls())
    var characterVoiceSpeeds by mutableStateOf<Map<String, Float>>(emptyMap())
    var isSavingSnapshot by mutableStateOf(false)
    var isRestoringSnapshot by mutableStateOf(false)
    var isBatchReplacing by mutableStateOf(false)
    var isSavingStyleControls by mutableStateOf(false)
}

private class ProjectStudioEpisodeState {
    var lastExportedSrtFile by mutableStateOf<File?>(null)
    var lastCoverPosterFile by mutableStateOf<File?>(null)
    var lastJianyingZipFile by mutableStateOf<File?>(null)
    var episodeReviewNotes by mutableStateOf<List<ShotReviewNote>>(emptyList())
    var episodeSnapshots by mutableStateOf<List<EpisodeSnapshot>>(emptyList())
    var batchReplacePreview by mutableStateOf<BatchReplacePreview?>(null)
}

@Composable
fun ProjectStudioScreen(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    videoConfigs: List<VideoModelConfig>,
    onBack: () -> Unit,
    onGenerateScript: suspend (premise: String, epCount: Int, shotsPerEp: Int) -> ScriptGenerationOutput,
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShotVideo: suspend (String) -> Result<StoryboardShot>,
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    onAssembleEpisode: suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, onProgress: (Int) -> Unit) -> Result<String>,
    onPublishToTheater: suspend (episodeId: String) -> Result<Unit>,
    onSpeakDialogue: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onOpenTheater: () -> Unit,
    scenes: List<SceneAsset> = emptyList(),
    takes: List<ShotTake> = emptyList(),
    onSaveScene: (SceneAsset) -> Unit = {},
    onDeleteScene: (String) -> Unit = {},
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException("未配置尾帧提取")) },
    onGenerateShotAudio: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onApplyLipSync: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onAutoProduceEpisode: suspend (episodeId: String, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary> = { _, _ -> Result.failure(UnsupportedOperationException()) },
    onSelectShotTake: (String, ShotTake) -> Unit = { _, _ -> },
    onEnqueueBackgroundBatch: (String) -> Unit = {},
    onExportJianyingDraft: suspend (String) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onGenerateCharacterPortrait: suspend (String) -> Result<CharacterAsset> = { Result.failure(UnsupportedOperationException("未配置定妆照服务")) },
    onGenerateSceneConceptArt: suspend (String) -> Result<SceneAsset> = { Result.failure(UnsupportedOperationException("未配置场景生图服务")) },
    onExportEpisodeSrt: suspend (String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置SRT导出")) },
    onAutoProduceEpisodeWithOptions: (suspend (episodeId: String, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary>)? = null,
    onAssembleEpisodeWithBgmVolume: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onAssembleEpisodeWithOptions: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, filmColorGrade: FilmColorGrade) -> Result<String>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置内置情绪BGM")) },
    onUpdateCharacterOutfitState: suspend (characterId: String, outfitState: String) -> Unit = { _, _ -> },
    onBindCharacterVoiceRef: suspend (characterId: String, audioFile: File) -> Result<CharacterAsset> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹绑定")) },
    onUpdateShotSfxTransition: suspend (shotId: String, sfxCue: String, transitionType: String) -> Unit = { _, _, _ -> },
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置封面海报生成")) },
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置剪映草稿打包")) },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateEpisodeSubtitleStyle: suspend (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onGenerateNextEpisode: suspend (projectId: String) -> Result<Episode> = { Result.failure(UnsupportedOperationException("未配置连续剧续写")) },
    onInspectExportedEpisode: suspend (episodeId: String) -> Result<EpisodeQaReport> = { Result.failure(UnsupportedOperationException("未配置成片质检")) },
    onApplyLiveActionPreset: suspend (projectId: String) -> Unit = {},
    onBatchGenerateCharactersAndScenes: suspend (projectId: String) -> Result<Pair<Int, Int>> = { Result.failure(UnsupportedOperationException("未配置批量定妆生图")) },
    onAutoProduceAllEpisodes: suspend (projectId: String, burnSubtitles: Boolean, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<MultiEpisodeProductionReport> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置全剧多集连产")) },
    onAuditionCharacterVoice: suspend (characterId: String, sampleLine: String) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹试听")) },
    onImportNovelSplitEpisodes: suspend (projectId: String, novelText: String, episodeCount: Int) -> Result<List<Episode>> = { _, _, _ -> Result.failure(UnsupportedOperationException("未配置小说拆集")) },
    onUpdateShotLastFrame: suspend (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    onEnqueueBackgroundProduction: (episodeId: String) -> String = { "" },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onImportNovelFile: (suspend (projectId: String, file: File) -> Result<String>)? = null,
    onUpdateProjectSettings: ((projectId: String, aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit)? = null,
    onAdaptChapterFaithfully: (suspend (episodeId: String, targetShotCount: Int) -> Result<List<StoryboardShot>>)? = null,
    onExtractStoryBible: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onMergeChaptersToLongFilm: (suspend (projectId: String, episodeIds: List<String>) -> Result<Pair<File, File>>)? = null,
    onCleanupProjectCache: (suspend (projectId: String) -> Result<Long>)? = null,
    onBatchAdaptChaptersFaithfully: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int) -> Result<Int>)? = null,
    onBuildLongFilmChapters: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onBatchGenerateVisualAssets: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onUpdateEpisodeNovelSource: (suspend (episodeId: String, title: String, sourceNovelText: String) -> Episode?)? = null,
    onBindCharacterRefImage: (suspend (characterId: String, imageFile: File) -> Result<CharacterAsset>)? = null,
    onBindSceneRefImage: (suspend (sceneId: String, imageFile: File) -> Result<SceneAsset>)? = null,
    onInsertStoryboardShot: (suspend (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Result<StoryboardShot>)? = null,
    onUpdateShotAssetBindings: (suspend (shotId: String, characterIds: List<String>, sceneId: String) -> StoryboardShot?)? = null,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)? = null,
    onExportLongFilmToGallery: (suspend (videoPath: String, displayTitle: String) -> Result<String>)? = null,
    onEnqueueAutoProduceProject: ((projectId: String, episodeIds: List<String>) -> Unit)? = null,
    onPreviewNarratorVoice: ((sampleText: String, voiceId: String) -> Unit)? = null,
    onAssembleEpisodeFull: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    bookRemainingCost: ProductionCostEstimate? = null,
    projectActualCostCny: Double? = null,
    longFormReadinessItems: List<PreflightCheckItem> = emptyList(),
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onSplitEpisodeInHalf: (suspend (episodeId: String) -> Result<Pair<Episode, Episode>>)? = null,
    onMergeEpisodeWithNext: (suspend (episodeId: String) -> Result<Episode>)? = null,
    onMergeCharacters: (suspend (projectId: String, sourceCharacterId: String, targetCharacterId: String) -> Result<CharacterAsset>)? = null,
    onAutoAssignCharacterVoices: (suspend (projectId: String) -> Result<Int>)? = null,
    onEnqueueAutoProduceProjectWithBudget: ((projectId: String, episodeIds: List<String>, maxBudgetCny: Double) -> Unit)? = null,
    onExportPortableZip: (suspend (projectId: String) -> Result<File>)? = null,
    initialEpisodeId: String? = null,
    onActiveEpisodeChanged: ((episodeId: String) -> Unit)? = null,
    availableDiskSpaceBytes: Long = -1L,
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>> = emptyMap(),
    unusedProjectAssets: UnusedProjectAssets? = null,
    onCleanupUnusedAssets: (suspend (projectId: String) -> Result<Int>)? = null,
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onBindLocalShotVideo: (suspend (shotId: String, videoFile: File) -> Result<StoryboardShot>)? = null,
    onApplyPrevShotLastFrame: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onListShotTakes: ((shotId: String) -> List<ShotTakeRecord>)? = null,
    onRestoreShotTake: (suspend (shotId: String, takePath: String) -> Result<StoryboardShot>)? = null,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)? = null,
    onAnalyzeNovelFidelity: (suspend (episodeId: String) -> Result<NovelFidelityReport>)? = null,
    onUpdateEpisodeStoryMemory: (suspend (episodeId: String, summary: String) -> Result<Episode>)? = null,
    onBatchDeleteEpisodes: (suspend (projectId: String, episodeIds: List<String>) -> Result<Int>)? = null,
    onDeriveSceneVariant: (suspend (projectId: String, sceneId: String, variantLabel: String) -> Result<SceneAsset>)? = null,
    projectGlossary: ProjectGlossaryConfig? = null,
    onSaveProjectGlossary: (suspend (projectId: String, config: ProjectGlossaryConfig) -> Unit)? = null,
    onInspectAudioVideoSync: (suspend (episodeId: String) -> List<AudioVideoSyncIssue>)? = null,
    onCalibrateShotDurations: (suspend (episodeId: String) -> Result<Int>)? = null,
    onExportAudiobook: (suspend (episodeId: String) -> Result<Pair<File, File>>)? = null,
    onExportWebVtt: (suspend (episodeId: String) -> Result<File>)? = null,
    onImportEditedSrt: (suspend (episodeId: String, srtContent: String) -> Result<Int>)? = null,
    onExportStoryboardHtml: (suspend (episodeId: String) -> Result<File>)? = null,
    onExportMultiChapterJianying: (suspend (projectId: String, episodeIds: List<String>) -> Result<File>)? = null,
    onGenerateCustomLongFilmCover: (suspend (projectId: String, customTitle: String, customSubtitle: String, badgeText: String) -> Result<File>)? = null,
    onBuildPublishMetadataKit: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onAssembleEpisodePro: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onRenderingActiveChanged: ((Boolean) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    onImportAudioFirstChapter: suspend (title: String, audioFile: File?, subtitleText: String?, subtitleFormat: String?) -> Result<Episode> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置有声书自动切镜")) },
    onAssembleEpisodeWithCache: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, reuseCachedIfUnchanged: Boolean, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    wave2Actions: ProjectStudioWave2Actions = ProjectStudioWave2Actions(),
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(2) } // Default to Storyboard Pipeline for quick action
    val tabs = listOf("剧本拆解", "角色场景", "分镜出片", "合成发布")

    var selectedEpisodeId by remember(project.id, initialEpisodeId) {
        val preferred = initialEpisodeId?.takeIf { id -> episodes.any { it.id == id } }
        mutableStateOf(preferred ?: episodes.firstOrNull()?.id.orEmpty())
    }
    LaunchedEffect(episodes, initialEpisodeId) {
        if (selectedEpisodeId.isBlank() || episodes.none { it.id == selectedEpisodeId }) {
            val preferred = initialEpisodeId?.takeIf { id -> episodes.any { it.id == id } }
            selectedEpisodeId = preferred ?: episodes.firstOrNull()?.id.orEmpty()
        }
    }
    val selectEpisode: (String) -> Unit = { epId ->
        if (epId.isNotBlank()) {
            selectedEpisodeId = epId
            onActiveEpisodeChanged?.invoke(epId)
        }
    }

    val session = remember(project.id) { ProjectStudioSessionState() }
    val episodeState = remember(project.id, selectedEpisodeId) { ProjectStudioEpisodeState() }
    DisposableEffect(session) {
        onDispose {
            runCatching { session.activeVoicePlayer?.release() }
            session.activeVoicePlayer = null
        }
    }

    LaunchedEffect(selectedEpisodeId, wave2Actions.onLoadEpisodeReviewNotes) {
        val loader = wave2Actions.onLoadEpisodeReviewNotes
        if (selectedEpisodeId.isNotBlank() && loader != null) {
            episodeState.episodeReviewNotes = runCatching { loader(selectedEpisodeId) }.getOrElse { emptyList() }
        }
    }
    LaunchedEffect(selectedEpisodeId, wave2Actions.onLoadEpisodeSnapshots) {
        val loader = wave2Actions.onLoadEpisodeSnapshots
        if (selectedEpisodeId.isNotBlank() && loader != null) {
            episodeState.episodeSnapshots = runCatching { loader(selectedEpisodeId) }.getOrElse { emptyList() }
        }
    }
    LaunchedEffect(project.id, characters.size, wave2Actions.onLoadTurnaroundCharacterIds) {
        val loader = wave2Actions.onLoadTurnaroundCharacterIds
        if (loader != null) {
            session.turnaroundCharacterIds = runCatching { loader(project.id) }.getOrElse { emptySet() }
        }
    }
    LaunchedEffect(project.id, wave2Actions.onLoadStyleControls) {
        val loader = wave2Actions.onLoadStyleControls
        if (loader != null) {
            session.styleControls = runCatching { loader(project.id) }.getOrElse { ProjectStyleControls() }
        }
    }
    LaunchedEffect(project.id, characters.size, wave2Actions.onLoadCharacterVoiceSpeeds) {
        val loader = wave2Actions.onLoadCharacterVoiceSpeeds
        if (loader != null) {
            session.characterVoiceSpeeds = runCatching { loader() }.getOrElse { emptyMap() }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(HuangguoColors.ObsidianBg)
            .imePadding()
    ) {
        ProjectStudioTopChrome(
            project = project,
            availableDiskSpaceBytes = availableDiskSpaceBytes,
            statusBanner = session.statusBanner,
            tabs = tabs,
            selectedTab = selectedTab,
            onBack = onBack,
            onGoToModelHub = onGoToModelHub,
            onDismissBanner = { session.statusBanner = null },
            onSelectTab = { selectedTab = it }
        )

        when (selectedTab) {
            0 -> ProjectStudioScriptTabHost(
                project = project,
                episodes = episodes,
                onGenerateScript = onGenerateScript,
                onSpeakDialogue = onSpeakDialogue,
                onGenerateNextEpisode = onGenerateNextEpisode,
                onApplyLiveActionPreset = onApplyLiveActionPreset,
                onImportNovelSplitEpisodes = onImportNovelSplitEpisodes,
                onImportNovelFile = onImportNovelFile,
                onUpdateProjectSettings = onUpdateProjectSettings,
                onAdaptChapterFaithfully = onAdaptChapterFaithfully,
                onBatchAdaptChaptersFaithfully = onBatchAdaptChaptersFaithfully,
                onUpdateEpisodeNovelSource = onUpdateEpisodeNovelSource,
                onEnqueueAutoProduceProject = onEnqueueAutoProduceProject,
                onPreviewNarratorVoice = onPreviewNarratorVoice,
                bookRemainingCost = bookRemainingCost,
                projectActualCostCny = projectActualCostCny,
                longFormReadinessItems = longFormReadinessItems,
                onSplitEpisodeInHalf = onSplitEpisodeInHalf,
                onMergeEpisodeWithNext = onMergeEpisodeWithNext,
                onEnqueueAutoProduceProjectWithBudget = onEnqueueAutoProduceProjectWithBudget,
                onAnalyzeNovelFidelity = onAnalyzeNovelFidelity,
                onUpdateEpisodeStoryMemory = onUpdateEpisodeStoryMemory,
                onBatchDeleteEpisodes = onBatchDeleteEpisodes,
                projectGlossary = projectGlossary,
                onSaveProjectGlossary = onSaveProjectGlossary,
                episodeProgressById = episodeProgressById,
                onImportAudioFirstChapter = onImportAudioFirstChapter,
                wave2Actions = wave2Actions,
                scope = scope,
                session = session,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode,
                onSelectTab = { selectedTab = it }
            )
            1 -> ProjectStudioAssetsTabHost(
                project = project,
                characters = characters,
                onSaveCharacter = onSaveCharacter,
                onDeleteCharacter = onDeleteCharacter,
                scenes = scenes,
                onSaveScene = onSaveScene,
                onDeleteScene = onDeleteScene,
                onGenerateCharacterPortrait = onGenerateCharacterPortrait,
                onGenerateSceneConceptArt = onGenerateSceneConceptArt,
                onUpdateCharacterOutfitState = onUpdateCharacterOutfitState,
                onBindCharacterVoiceRef = onBindCharacterVoiceRef,
                onBatchGenerateCharactersAndScenes = onBatchGenerateCharactersAndScenes,
                onAuditionCharacterVoice = onAuditionCharacterVoice,
                onUpdateProjectSettings = onUpdateProjectSettings,
                onExtractStoryBible = onExtractStoryBible,
                onBatchGenerateVisualAssets = onBatchGenerateVisualAssets,
                onBindCharacterRefImage = onBindCharacterRefImage,
                onBindSceneRefImage = onBindSceneRefImage,
                onMergeCharacters = onMergeCharacters,
                onAutoAssignCharacterVoices = onAutoAssignCharacterVoices,
                characterAppearanceIndex = characterAppearanceIndex,
                unusedProjectAssets = unusedProjectAssets,
                onCleanupUnusedAssets = onCleanupUnusedAssets,
                onDeriveSceneVariant = onDeriveSceneVariant,
                wave2Actions = wave2Actions,
                scope = scope,
                session = session
            )
            2 -> ProjectStudioStoryboardTabHost(
                project = project,
                characters = characters,
                episodes = episodes,
                allShots = allShots,
                videoConfigs = videoConfigs,
                onSaveShot = onSaveShot,
                onDeleteShot = onDeleteShot,
                onGenerateShotVideo = onGenerateShotVideo,
                onBatchGenerateEpisode = onBatchGenerateEpisode,
                onSpeakDialogue = onSpeakDialogue,
                scenes = scenes,
                takes = takes,
                onGenerateKeyframe = onGenerateKeyframe,
                onExtractPrevTailFrame = onExtractPrevTailFrame,
                onGenerateShotAudio = onGenerateShotAudio,
                onApplyLipSync = onApplyLipSync,
                onUploadLocalImage = onUploadLocalImage,
                onAutoProduceEpisode = onAutoProduceEpisode,
                onSelectShotTake = onSelectShotTake,
                onEnqueueBackgroundBatch = onEnqueueBackgroundBatch,
                onAutoProduceEpisodeWithOptions = onAutoProduceEpisodeWithOptions,
                onReorderShot = onReorderShot,
                onUpdateShotSfxTransition = onUpdateShotSfxTransition,
                onUpdateShotTimeline = onUpdateShotTimeline,
                onAutoProduceAllEpisodes = onAutoProduceAllEpisodes,
                onUpdateShotLastFrame = onUpdateShotLastFrame,
                onEnqueueBackgroundProduction = onEnqueueBackgroundProduction,
                onEstimateEpisodeCost = onEstimateEpisodeCost,
                onRetryFailedShots = onRetryFailedShots,
                onInsertStoryboardShot = onInsertStoryboardShot,
                onUpdateShotAssetBindings = onUpdateShotAssetBindings,
                lockedShotIds = lockedShotIds,
                onToggleShotLocked = onToggleShotLocked,
                onDuplicateShot = onDuplicateShot,
                onBindLocalShotVideo = onBindLocalShotVideo,
                onApplyPrevShotLastFrame = onApplyPrevShotLastFrame,
                onListShotTakes = onListShotTakes,
                onRestoreShotTake = onRestoreShotTake,
                onPreviewCompiledPrompt = onPreviewCompiledPrompt,
                episodeProgressById = episodeProgressById,
                wave2Actions = wave2Actions,
                scope = scope,
                session = session,
                episodeState = episodeState,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode
            )
            3 -> ProjectStudioAssembleTabHost(
                project = project,
                characters = characters,
                episodes = episodes,
                allShots = allShots,
                onAssembleEpisode = onAssembleEpisode,
                onPublishToTheater = onPublishToTheater,
                onOpenTheater = onOpenTheater,
                onExportJianyingDraft = onExportJianyingDraft,
                onExportEpisodeSrt = onExportEpisodeSrt,
                onAssembleEpisodeWithBgmVolume = onAssembleEpisodeWithBgmVolume,
                onAssembleEpisodeWithOptions = onAssembleEpisodeWithOptions,
                onReorderShot = onReorderShot,
                onGenerateBuiltInBgm = onGenerateBuiltInBgm,
                onGenerateCoverPoster = onGenerateCoverPoster,
                onExportJianyingZip = onExportJianyingZip,
                onUpdateShotTimeline = onUpdateShotTimeline,
                onUpdateEpisodeSubtitleStyle = onUpdateEpisodeSubtitleStyle,
                onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath,
                onLoadEpisodeBgmPath = onLoadEpisodeBgmPath,
                onInspectExportedEpisode = onInspectExportedEpisode,
                onExportProjectBackup = onExportProjectBackup,
                onMergeChaptersToLongFilm = onMergeChaptersToLongFilm,
                onCleanupProjectCache = onCleanupProjectCache,
                onBuildLongFilmChapters = onBuildLongFilmChapters,
                onExportStoryboardMarkdown = onExportStoryboardMarkdown,
                onExportLongFilmToGallery = onExportLongFilmToGallery,
                onAssembleEpisodeFull = onAssembleEpisodeFull,
                lockedShotIds = lockedShotIds,
                onExportPortableZip = onExportPortableZip,
                onInspectAudioVideoSync = onInspectAudioVideoSync,
                onCalibrateShotDurations = onCalibrateShotDurations,
                onExportAudiobook = onExportAudiobook,
                onExportWebVtt = onExportWebVtt,
                onImportEditedSrt = onImportEditedSrt,
                onExportStoryboardHtml = onExportStoryboardHtml,
                onExportMultiChapterJianying = onExportMultiChapterJianying,
                onGenerateCustomLongFilmCover = onGenerateCustomLongFilmCover,
                onBuildPublishMetadataKit = onBuildPublishMetadataKit,
                onAssembleEpisodePro = onAssembleEpisodePro,
                onRenderingActiveChanged = onRenderingActiveChanged,
                episodeProgressById = episodeProgressById,
                onAssembleEpisodeWithCache = onAssembleEpisodeWithCache,
                wave2Actions = wave2Actions,
                scope = scope,
                session = session,
                episodeState = episodeState,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode
            )
        }
    }

    ProjectStudioPreviewOverlay(
        project = project,
        selectedEpisodeId = selectedEpisodeId,
        scope = scope,
        session = session,
        episodeState = episodeState,
        onAddShotReviewNote = wave2Actions.onAddShotReviewNote
    )
}

@Composable
private fun ProjectStudioTopChrome(
    project: DramaProject,
    availableDiskSpaceBytes: Long,
    statusBanner: String?,
    tabs: List<String>,
    selectedTab: Int,
    onBack: () -> Unit,
    onGoToModelHub: () -> Unit,
    onDismissBanner: () -> Unit,
    onSelectTab: (Int) -> Unit
) {
    // Top Header
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = HuangguoColors.TextPrimary
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = project.title,
                color = HuangguoColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val defaultBadge = VideoProviderType.entries
                .firstOrNull { it.id == project.defaultProviderId }?.displayName ?: project.defaultProviderId
            Text(
                text = "${project.genre.label} · ${VideoAspectRatio.fromRatio(project.aspectRatio).displayName} · $defaultBadge",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1
            )
        }
        Text(
            text = "模型设置",
            color = HuangguoColors.MangoGold,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.AccentSoftBg)
                .clickable { onGoToModelHub() }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }

    if (availableDiskSpaceBytes in 0L until (500L * 1024L * 1024L)) {
        val availMb = (availableDiskSpaceBytes / (1024L * 1024L)).coerceAtLeast(0L)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.ErrorSoftBg)
                .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.35f))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "存储空间不足预警：剩余仅 ${availMb} MB（低于 500 MB），建议先清理缓存再渲染导出",
                color = HuangguoColors.ErrorInk,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
        }
    }

    if (!statusBanner.isNullOrBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.AccentSoftBg)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = statusBanner.orEmpty(),
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "关闭",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier.clickable { onDismissBanner() }
            )
        }
    }

    TabRow(
        selectedTabIndex = selectedTab,
        containerColor = HuangguoColors.SurfaceDark,
        contentColor = HuangguoColors.MangoGold,
        indicator = { positions ->
            if (selectedTab < positions.size) {
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(positions[selectedTab]),
                    color = HuangguoColors.MangoGold
                )
            }
        }
    ) {
        tabs.forEachIndexed { idx, label ->
            Tab(
                selected = selectedTab == idx,
                onClick = { onSelectTab(idx) },
                text = {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (selectedTab == idx) FontWeight.Bold else FontWeight.Normal,
                        color = if (selectedTab == idx) HuangguoColors.MangoGold else HuangguoColors.TextSecondary
                    )
                }
            )
        }
    }
}

@Composable
private fun ProjectStudioPreviewOverlay(
    project: DramaProject,
    selectedEpisodeId: String,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    onAddShotReviewNote: (suspend (projectId: String, episodeId: String, shotId: String, tag: ReviewIssueTag, comment: String) -> ShotReviewNote)?
) {
    session.previewClips?.let { clips ->
        VideoSequencePreviewDialog(
            clips = clips,
            aspectRatio = project.aspectRatio,
            bgmPath = session.previewBgmPath,
            bgmVolume = session.previewBgmVolume,
            onAddQuickReviewNote = onAddShotReviewNote?.let { addReviewNote ->
                { shotId, tag, comment ->
                    if (selectedEpisodeId.isNotBlank()) {
                        scope.launch {
                            try {
                                val created = addReviewNote(project.id, selectedEpisodeId, shotId, tag, comment)
                                episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                                session.statusBanner = "已添加审片批注（${tag.label}）"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                            }
                        }
                    }
                }
            },
            onDismiss = {
                session.previewClips = null
                session.previewBgmPath = ""
                session.previewBgmVolume = 0f
            }
        )
    }
}

@Composable
private fun ProjectStudioScriptTabHost(
    project: DramaProject,
    episodes: List<Episode>,
    onGenerateScript: suspend (premise: String, epCount: Int, shotsPerEp: Int) -> ScriptGenerationOutput,
    onSpeakDialogue: (String) -> Unit,
    onGenerateNextEpisode: suspend (projectId: String) -> Result<Episode> = { Result.failure(UnsupportedOperationException("未配置连续剧续写")) },
    onApplyLiveActionPreset: suspend (projectId: String) -> Unit = {},
    onImportNovelSplitEpisodes: suspend (projectId: String, novelText: String, episodeCount: Int) -> Result<List<Episode>> = { _, _, _ -> Result.failure(UnsupportedOperationException("未配置小说拆集")) },
    onImportNovelFile: (suspend (projectId: String, file: File) -> Result<String>)? = null,
    onUpdateProjectSettings: ((projectId: String, aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit)? = null,
    onAdaptChapterFaithfully: (suspend (episodeId: String, targetShotCount: Int) -> Result<List<StoryboardShot>>)? = null,
    onBatchAdaptChaptersFaithfully: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int) -> Result<Int>)? = null,
    onUpdateEpisodeNovelSource: (suspend (episodeId: String, title: String, sourceNovelText: String) -> Episode?)? = null,
    onEnqueueAutoProduceProject: ((projectId: String, episodeIds: List<String>) -> Unit)? = null,
    onPreviewNarratorVoice: ((sampleText: String, voiceId: String) -> Unit)? = null,
    bookRemainingCost: ProductionCostEstimate?,
    projectActualCostCny: Double?,
    longFormReadinessItems: List<PreflightCheckItem>,
    onSplitEpisodeInHalf: (suspend (episodeId: String) -> Result<Pair<Episode, Episode>>)? = null,
    onMergeEpisodeWithNext: (suspend (episodeId: String) -> Result<Episode>)? = null,
    onEnqueueAutoProduceProjectWithBudget: ((projectId: String, episodeIds: List<String>, maxBudgetCny: Double) -> Unit)? = null,
    onAnalyzeNovelFidelity: (suspend (episodeId: String) -> Result<NovelFidelityReport>)? = null,
    onUpdateEpisodeStoryMemory: (suspend (episodeId: String, summary: String) -> Result<Episode>)? = null,
    onBatchDeleteEpisodes: (suspend (projectId: String, episodeIds: List<String>) -> Result<Int>)? = null,
    projectGlossary: ProjectGlossaryConfig?,
    onSaveProjectGlossary: (suspend (projectId: String, config: ProjectGlossaryConfig) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    onImportAudioFirstChapter: suspend (title: String, audioFile: File?, subtitleText: String?, subtitleFormat: String?) -> Result<Episode> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置有声书自动切镜")) },
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
    selectEpisode: (String) -> Unit,
    onSelectTab: (Int) -> Unit
) {
    ScriptAndAiSplitTab(
        project = project,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        isGenerating = session.isGeneratingScript,
        isImportingNovel = session.isImportingNovel,
        isImportingNovelFile = session.isImportingNovelFile,
        isAdaptingFaithfully = session.isAdaptingFaithfully,
        isBatchAdaptingFaithfully = session.isBatchAdaptingFaithfully,
        isContinuingNext = session.isContinuingNextEpisode,
        onAdaptChapterFaithfully = { epId, targetShots ->
            val adapter = onAdaptChapterFaithfully
            if (adapter == null) {
                session.statusBanner = "当前环境暂未接入原著忠实拆解服务"
            } else if (!session.isAdaptingFaithfully && !session.isBatchAdaptingFaithfully && !session.isGeneratingScript && !session.isImportingNovel && !session.isImportingNovelFile) {
                scope.launch {
                    session.isAdaptingFaithfully = true
                    session.statusBanner = "正在按原著忠实拆解本章分镜（目标 ${targetShots} 镜）..."
                    try {
                        val res = adapter(epId, targetShots)
                        session.statusBanner = res.fold(
                            onSuccess = { generatedShots ->
                                selectedEpisodeId = epId
                                "已按原著忠实拆解生成 ${generatedShots.size} 个分镜！"
                            },
                            onFailure = { err -> "原著忠实拆解失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "原著忠实拆解失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isAdaptingFaithfully = false
                    }
                }
            }
        },
        onBatchAdaptChaptersFaithfully = { targetShots ->
            val batchAdapter = onBatchAdaptChaptersFaithfully
            if (batchAdapter == null) {
                session.statusBanner = "当前环境暂未接入批量原著忠实拆解服务"
            } else if (!session.isBatchAdaptingFaithfully && !session.isAdaptingFaithfully && !session.isGeneratingScript && !session.isImportingNovel && !session.isImportingNovelFile) {
                scope.launch {
                    session.isBatchAdaptingFaithfully = true
                    session.statusBanner = "正在批量忠实拆解未拆章节（每章目标 ${targetShots} 镜）..."
                    try {
                        val res = batchAdapter(project.id, emptyList(), targetShots)
                        session.statusBanner = res.fold(
                            onSuccess = { adaptedCount ->
                                if (adaptedCount > 0) {
                                    "已完成批量忠实拆解：成功拆解 $adaptedCount 个章节！"
                                } else {
                                    "所有章节均已拆解，无需重复处理"
                                }
                            },
                            onFailure = { err -> "批量忠实拆解失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量忠实拆解失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchAdaptingFaithfully = false
                    }
                }
            }
        },
        onImportNovelFile = { file ->
            val importer = onImportNovelFile
            if (importer == null) {
                session.statusBanner = "当前环境暂未接入整本小说文件导入服务"
            } else if (!session.isImportingNovelFile && !session.isImportingNovel && !session.isGeneratingScript) {
                scope.launch {
                    session.isImportingNovelFile = true
                    session.statusBanner = "正在解析并导入整本小说..."
                    try {
                        val res = importer(project.id, file)
                        session.statusBanner = res.fold(
                            onSuccess = { summary -> summary },
                            onFailure = { err -> "导入小说文件失败：${err.message ?: "格式不支持"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导入小说文件失败：${e.message ?: "未知错误"}"
                    } finally {
                        runCatching { file.delete() }
                        session.isImportingNovelFile = false
                    }
                }
            } else {
                runCatching { file.delete() }
            }
        },
        onUpdateProjectSettings = { aspectRatio, narratorVoiceId, storyBibleNotes ->
            val updater = onUpdateProjectSettings
            if (updater != null) {
                updater(project.id, aspectRatio, narratorVoiceId, storyBibleNotes)
            }
        },
        onStatusMessage = { msg -> session.statusBanner = msg },
        onApplyLiveActionPreset = {
            scope.launch {
                try {
                    onApplyLiveActionPreset(project.id)
                    session.statusBanner = "已切换为真人影视级写实画风预设"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "切换画风失败：${e.message}"
                }
            }
        },
        onContinueNext = {
            if (!session.isContinuingNextEpisode && !session.isGeneratingScript) {
                scope.launch {
                    session.isContinuingNextEpisode = true
                    session.statusBanner = "正在基于前情记忆续写下一集..."
                    try {
                        val res = onGenerateNextEpisode(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { ep ->
                                selectedEpisodeId = ep.id
                                "已续写生成 ${ep.title}！"
                            },
                            onFailure = { "续写下一集失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "续写下一集失败：${e.message}"
                    } finally {
                        session.isContinuingNextEpisode = false
                    }
                }
            }
        },
        onGenerate = { premise, epCount, shotsPerEp ->
            if (!session.isGeneratingScript) {
                scope.launch {
                    session.isGeneratingScript = true
                    try {
                        val out = onGenerateScript(premise, epCount, shotsPerEp)
                        session.statusBanner = out.note
                        out.episodes.firstOrNull()?.let { selectedEpisodeId = it.id }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "剧本生成失败：${e.message}"
                    } finally {
                        session.isGeneratingScript = false
                    }
                }
            }
        },
        onImportNovelSplit = { novelText, count ->
            if (!session.isImportingNovel && !session.isGeneratingScript && !session.isContinuingNextEpisode) {
                scope.launch {
                    session.isImportingNovel = true
                    session.statusBanner = "正在拆解长小说为多集分镜..."
                    try {
                        val res = onImportNovelSplitEpisodes(project.id, novelText, count)
                        session.statusBanner = res.fold(
                            onSuccess = { eps ->
                                eps.firstOrNull()?.let { selectedEpisodeId = it.id }
                                "已从长小说拆出 ${eps.size} 集剧本与分镜！"
                            },
                            onFailure = { "长小说拆集失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "长小说拆集失败：${e.message}"
                    } finally {
                        session.isImportingNovel = false
                    }
                }
            }
        },
        isUpdatingNovelSource = session.isUpdatingNovelSource,
        onUpdateEpisodeNovelSource = { epId, title, sourceText ->
            val updater = onUpdateEpisodeNovelSource
            if (updater == null) {
                session.statusBanner = "当前环境暂未接入原著正文编辑保存服务"
            } else if (!session.isUpdatingNovelSource) {
                scope.launch {
                    session.isUpdatingNovelSource = true
                    session.statusBanner = "正在保存本章原著正文..."
                    try {
                        val updated = updater(epId, title, sourceText)
                        session.statusBanner = if (updated != null) {
                            "已保存「${updated.title}」原著正文（${updated.sourceNovelText.length}字）"
                        } else {
                            "保存原著正文失败：未找到对应章节"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存原著正文失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isUpdatingNovelSource = false
                    }
                }
            }
        },
        bookRemainingCost = bookRemainingCost,
        projectActualCostCny = projectActualCostCny,
        longFormReadinessItems = longFormReadinessItems,
        isSplittingEpisode = session.isSplittingEpisode,
        isMergingEpisodeWithNext = session.isMergingEpisodeWithNext,
        onSplitEpisodeInHalf = { epId ->
            val splitter = onSplitEpisodeInHalf
            if (splitter == null) {
                session.statusBanner = "当前环境暂未接入对半拆章服务"
            } else if (!session.isSplittingEpisode && !session.isMergingEpisodeWithNext) {
                scope.launch {
                    session.isSplittingEpisode = true
                    session.statusBanner = "正在将本章对半拆分为两章..."
                    try {
                        val res = splitter(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { (firstEp, secondEp) ->
                                selectedEpisodeId = firstEp.id
                                "已对半拆章：「${firstEp.title}」与「${secondEp.title}」"
                            },
                            onFailure = { err -> "对半拆章失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "对半拆章失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isSplittingEpisode = false
                    }
                }
            }
        },
        onMergeEpisodeWithNext = { epId ->
            val merger = onMergeEpisodeWithNext
            if (merger == null) {
                session.statusBanner = "当前环境暂未接入与下章合并服务"
            } else if (!session.isMergingEpisodeWithNext && !session.isSplittingEpisode) {
                scope.launch {
                    session.isMergingEpisodeWithNext = true
                    session.statusBanner = "正在将本章与下一章合并..."
                    try {
                        val res = merger(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { mergedEp ->
                                selectedEpisodeId = mergedEp.id
                                "已与下章合并为「${mergedEp.title}」"
                            },
                            onFailure = { err -> "与下章合并失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "与下章合并失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isMergingEpisodeWithNext = false
                    }
                }
            }
        },
        onEnqueueAutoProduceProject = { maxBudgetCny ->
            val budgetEnqueuer = onEnqueueAutoProduceProjectWithBudget
            val legacyEnqueuer = onEnqueueAutoProduceProject
            when {
                budgetEnqueuer != null -> {
                    budgetEnqueuer(project.id, emptyList(), maxBudgetCny)
                    val budgetHint = if (maxBudgetCny > 0.0) {
                        "（预算熔断上限 ¥${String.format(Locale.US, "%.0f", maxBudgetCny)}）"
                    } else {
                        "（预算不限）"
                    }
                    session.statusBanner = "已加入后台多章连制队列$budgetHint，切后台/锁屏也能持续出片！"
                }
                legacyEnqueuer != null -> {
                    legacyEnqueuer(project.id, emptyList())
                    session.statusBanner = "已加入后台多章连制队列，切后台/锁屏也能持续出片！"
                }
                else -> {
                    session.statusBanner = "当前环境暂未接入后台多章连制队列"
                }
            }
        },
        onPreviewNarratorVoice = { sampleText, voiceId ->
            val previewer = onPreviewNarratorVoice
            if (previewer != null) {
                previewer(sampleText, voiceId)
                session.statusBanner = "正在试听旁白音色（$voiceId）..."
            } else {
                onSpeakDialogue(sampleText)
                session.statusBanner = "正在使用系统朗读试听旁白..."
            }
        },
        isAnalyzingFidelity = session.isAnalyzingFidelity,
        fidelityReport = session.fidelityReportsByEpisode[selectedEpisodeId],
        onAnalyzeNovelFidelity = { epId ->
            val analyzer = onAnalyzeNovelFidelity
            if (analyzer == null) {
                session.statusBanner = "当前环境暂未接入原著忠实度核对服务"
            } else if (!session.isAnalyzingFidelity) {
                scope.launch {
                    session.isAnalyzingFidelity = true
                    session.statusBanner = "正在核对本章分镜与原著忠实度..."
                    try {
                        val res = analyzer(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { report ->
                                session.fidelityReportsByEpisode = session.fidelityReportsByEpisode + (epId to report)
                                "原著忠实度核对完成：对白覆盖率 ${report.dialogueCoveragePercent}%"
                            },
                            onFailure = { err -> "原著忠实度核对失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "原著忠实度核对失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isAnalyzingFidelity = false
                    }
                }
            }
        },
        isUpdatingStoryMemory = session.isUpdatingStoryMemory,
        onUpdateEpisodeStoryMemory = { epId, summary ->
            val updater = onUpdateEpisodeStoryMemory
            if (updater == null) {
                session.statusBanner = "当前环境暂未接入跨章记忆保存服务"
            } else if (!session.isUpdatingStoryMemory) {
                scope.launch {
                    session.isUpdatingStoryMemory = true
                    session.statusBanner = "正在保存跨章连贯记忆..."
                    try {
                        val res = updater(epId, summary)
                        session.statusBanner = res.fold(
                            onSuccess = { ep -> "已更新「${ep.title}」跨章连贯记忆" },
                            onFailure = { err -> "保存跨章记忆失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存跨章记忆失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isUpdatingStoryMemory = false
                    }
                }
            }
        },
        isBatchDeletingEpisodes = session.isBatchDeletingEpisodes,
        onBatchDeleteEpisodes = { episodeIds ->
            val deleter = onBatchDeleteEpisodes
            if (deleter == null) {
                session.statusBanner = "当前环境暂未接入批量删除章节服务"
            } else if (episodeIds.isNotEmpty() && !session.isBatchDeletingEpisodes) {
                scope.launch {
                    session.isBatchDeletingEpisodes = true
                    session.statusBanner = "正在批量删除 ${episodeIds.size} 个章节..."
                    try {
                        val res = deleter(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { count -> "已批量删除 $count 个章节" },
                            onFailure = { err -> "批量删除章节失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量删除章节失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchDeletingEpisodes = false
                    }
                }
            }
        },
        projectGlossary = projectGlossary,
        isSavingGlossary = session.isSavingGlossary,
        onSaveProjectGlossary = { config ->
            val saver = onSaveProjectGlossary
            if (saver == null) {
                session.statusBanner = "当前环境暂未接入读音词典保存服务"
            } else if (!session.isSavingGlossary) {
                scope.launch {
                    session.isSavingGlossary = true
                    session.statusBanner = "正在保存读音词典与全局负向词..."
                    try {
                        saver(project.id, config)
                        session.statusBanner = "已保存读音词典（${config.pronunciationMap.size} 条）与全局负向词配置"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存读音词典失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isSavingGlossary = false
                    }
                }
            }
        },
        episodeProgressById = episodeProgressById,
        isImportingAudioFirst = session.isImportingAudioFirst,
        onImportAudioFirstChapter = { title, audioFile, subtitleText, subtitleFormat ->
            if (session.isImportingAudioFirst) {
                Result.failure(IllegalStateException("正在执行有声书自动切镜，请稍候"))
            } else {
                session.isImportingAudioFirst = true
                session.statusBanner = "正在按有声书节奏自动切镜建章..."
                try {
                    val res = onImportAudioFirstChapter(title, audioFile, subtitleText, subtitleFormat)
                    res.onSuccess { ep ->
                        selectEpisode(ep.id)
                        session.statusBanner = "已通过有声书自动切镜新建章节：${ep.title}"
                    }.onFailure { err ->
                        session.statusBanner = "有声书自动切镜失败：${err.message ?: "未知错误"}"
                    }
                    res
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "有声书自动切镜失败：${e.message ?: "未知错误"}"
                    Result.failure(e)
                } finally {
                    session.isImportingAudioFirst = false
                }
            }
        },
        styleControls = session.styleControls,
        isSavingStyleControls = session.isSavingStyleControls,
        onSaveStyleControls = { moodboardLocalPath, moodboardUrl, globalSeed ->
            val updater = wave2Actions.onUpdateStyleControls
            if (updater == null) {
                session.statusBanner = "当前环境暂未接入风格锚定保存服务"
            } else if (!session.isSavingStyleControls) {
                scope.launch {
                    session.isSavingStyleControls = true
                    try {
                        val updated = updater(project.id, moodboardLocalPath, moodboardUrl, globalSeed)
                        session.styleControls = updated
                        session.statusBanner = "已保存风格情绪板与全局种子锚定"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存风格锚定失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isSavingStyleControls = false
                    }
                }
            }
        },
        onJumpToStoryboard = { epId ->
            selectEpisode(epId)
            onSelectTab(2)
        }
    )

}

@Composable
private fun ProjectStudioAssetsTabHost(
    project: DramaProject,
    characters: List<CharacterAsset>,
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    scenes: List<SceneAsset>,
    onSaveScene: (SceneAsset) -> Unit = {},
    onDeleteScene: (String) -> Unit = {},
    onGenerateCharacterPortrait: suspend (String) -> Result<CharacterAsset> = { Result.failure(UnsupportedOperationException("未配置定妆照服务")) },
    onGenerateSceneConceptArt: suspend (String) -> Result<SceneAsset> = { Result.failure(UnsupportedOperationException("未配置场景生图服务")) },
    onUpdateCharacterOutfitState: suspend (characterId: String, outfitState: String) -> Unit = { _, _ -> },
    onBindCharacterVoiceRef: suspend (characterId: String, audioFile: File) -> Result<CharacterAsset> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹绑定")) },
    onBatchGenerateCharactersAndScenes: suspend (projectId: String) -> Result<Pair<Int, Int>> = { Result.failure(UnsupportedOperationException("未配置批量定妆生图")) },
    onAuditionCharacterVoice: suspend (characterId: String, sampleLine: String) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹试听")) },
    onUpdateProjectSettings: ((projectId: String, aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit)? = null,
    onExtractStoryBible: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onBatchGenerateVisualAssets: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onBindCharacterRefImage: (suspend (characterId: String, imageFile: File) -> Result<CharacterAsset>)? = null,
    onBindSceneRefImage: (suspend (sceneId: String, imageFile: File) -> Result<SceneAsset>)? = null,
    onMergeCharacters: (suspend (projectId: String, sourceCharacterId: String, targetCharacterId: String) -> Result<CharacterAsset>)? = null,
    onAutoAssignCharacterVoices: (suspend (projectId: String) -> Result<Int>)? = null,
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>>,
    unusedProjectAssets: UnusedProjectAssets?,
    onCleanupUnusedAssets: (suspend (projectId: String) -> Result<Int>)? = null,
    onDeriveSceneVariant: (suspend (projectId: String, sceneId: String, variantLabel: String) -> Result<SceneAsset>)? = null,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState
) {
    CharacterAssetsTab(
        projectId = project.id,
        characters = characters,
        scenes = scenes,
        busyAssetActions = session.busyAssetActions,
        storyBibleNotes = project.storyBibleNotes,
        isExtractingStoryBible = session.isExtractingStoryBible,
        onSaveStoryBible = { notes ->
            val updater = onUpdateProjectSettings
            if (updater != null) {
                updater(project.id, project.aspectRatio, project.narratorVoiceId, notes)
                session.statusBanner = "全书设定圣经已保存"
            } else {
                session.statusBanner = "当前环境暂未接入项目设定保存服务"
            }
        },
        onExtractStoryBible = {
            val extractor = onExtractStoryBible
            if (extractor == null) {
                session.statusBanner = "当前环境暂未接入小说人物与场景自动提取服务"
            } else if (!session.isExtractingStoryBible) {
                scope.launch {
                    session.isExtractingStoryBible = true
                    session.statusBanner = "正在从小说全文自动提取人物与场景资产..."
                    try {
                        val res = extractor(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { (charCount, sceneCount) ->
                                "已从小说自动提取 $charCount 个角色、$sceneCount 个场景并同步全书设定！"
                            },
                            onFailure = { err -> "自动提取人物与场景失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "自动提取人物与场景失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExtractingStoryBible = false
                    }
                }
            }
        },
        onSaveCharacter = onSaveCharacter,
        onDeleteCharacter = onDeleteCharacter,
        onSaveScene = onSaveScene,
        onDeleteScene = onDeleteScene,
        onGenerateCharacterPortrait = { charId ->
            val lockKey = "portrait:$charId"
            if (lockKey !in session.busyAssetActions) {
                scope.launch {
                    session.busyAssetActions = session.busyAssetActions + lockKey
                    session.statusBanner = "正在生成角色定妆照..."
                    try {
                        val res = onGenerateCharacterPortrait(charId)
                        session.statusBanner = res.fold(
                            onSuccess = { "角色「${it.name}」定妆照已生成！" },
                            onFailure = { "定妆照生成失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "定妆照生成失败：${e.message}"
                    } finally {
                        session.busyAssetActions = session.busyAssetActions - lockKey
                    }
                }
            }
        },
        onGenerateSceneConceptArt = { sceneId ->
            val lockKey = "scene_art:$sceneId"
            if (lockKey !in session.busyAssetActions) {
                scope.launch {
                    session.busyAssetActions = session.busyAssetActions + lockKey
                    session.statusBanner = "正在生成场景概念图..."
                    try {
                        val res = onGenerateSceneConceptArt(sceneId)
                        session.statusBanner = res.fold(
                            onSuccess = { "场景「${it.name}」概念图已生成！" },
                            onFailure = { "概念图生成失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "概念图生成失败：${e.message}"
                    } finally {
                        session.busyAssetActions = session.busyAssetActions - lockKey
                    }
                }
            }
        },
        onUpdateCharacterOutfitState = { charId, outfitState ->
            val lockKey = "outfit:$charId"
            if (lockKey !in session.busyAssetActions) {
                scope.launch {
                    session.busyAssetActions = session.busyAssetActions + lockKey
                    try {
                        onUpdateCharacterOutfitState(charId, outfitState)
                        session.statusBanner = "角色本集着装/状态已更新"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "更新着装状态失败：${e.message}"
                    } finally {
                        session.busyAssetActions = session.busyAssetActions - lockKey
                    }
                }
            }
        },
        onBindCharacterVoiceRef = { charId, audioFile ->
            val lockKey = "voice:$charId"
            if (lockKey !in session.busyAssetActions) {
                scope.launch {
                    session.busyAssetActions = session.busyAssetActions + lockKey
                    session.statusBanner = "正在绑定角色参考干声..."
                    try {
                        val res = onBindCharacterVoiceRef(charId, audioFile)
                        session.statusBanner = res.fold(
                            onSuccess = { "角色「${it.name}」参考干声已绑定！" },
                            onFailure = { "参考干声绑定失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "参考干声绑定失败：${e.message}"
                    } finally {
                        session.busyAssetActions = session.busyAssetActions - lockKey
                    }
                }
            }
        },
        isBatchGeneratingAssets = session.isBatchGeneratingAssets,
        isAutoAssigningVoices = session.isAutoAssigningVoices,
        onAutoAssignCharacterVoices = {
            val assigner = onAutoAssignCharacterVoices
            if (assigner == null) {
                session.statusBanner = "当前环境暂未接入智能分配角色音色服务"
            } else if (!session.isAutoAssigningVoices) {
                scope.launch {
                    session.isAutoAssigningVoices = true
                    session.statusBanner = "正在为全剧角色智能分配音色..."
                    try {
                        val res = assigner(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { assignedCount -> "已为 $assignedCount 个角色智能分配音色！" },
                            onFailure = { err -> "智能分配角色音色失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "智能分配角色音色失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isAutoAssigningVoices = false
                    }
                }
            }
        },
        isMergingCharacters = session.isMergingCharacters,
        onMergeCharacters = { sourceCharId, targetCharId ->
            val merger = onMergeCharacters
            if (merger == null) {
                session.statusBanner = "当前环境暂未接入合并重复角色服务"
            } else if (!session.isMergingCharacters) {
                scope.launch {
                    session.isMergingCharacters = true
                    session.statusBanner = "正在合并重复角色并迁移分镜绑定..."
                    try {
                        val res = merger(project.id, sourceCharId, targetCharId)
                        session.statusBanner = res.fold(
                            onSuccess = { merged -> "已合并重复角色至「${merged.name}」！" },
                            onFailure = { err -> "合并重复角色失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "合并重复角色失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isMergingCharacters = false
                    }
                }
            }
        },
        onBatchGenerateCharactersAndScenes = {
            if (!session.isBatchGeneratingAssets) {
                scope.launch {
                    session.isBatchGeneratingAssets = true
                    session.statusBanner = "正在批量生成全员定妆照与场景概念图..."
                    try {
                        val res = onBatchGenerateCharactersAndScenes(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { (charCount, sceneCount) ->
                                "已完成批量生图：角色定妆照 $charCount 张、场景概念图 $sceneCount 张"
                            },
                            onFailure = { "批量定妆/场景生图失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量定妆/场景生图失败：${e.message}"
                    } finally {
                        session.isBatchGeneratingAssets = false
                    }
                }
            }
        },
        onBatchGenerateVisualAssets = {
            if (!session.isBatchGeneratingAssets) {
                scope.launch {
                    session.isBatchGeneratingAssets = true
                    session.statusBanner = "正在一键补齐全部角色与场景图..."
                    try {
                        val res = if (onBatchGenerateVisualAssets != null) {
                            onBatchGenerateVisualAssets(project.id)
                        } else {
                            onBatchGenerateCharactersAndScenes(project.id)
                        }
                        session.statusBanner = res.fold(
                            onSuccess = { (charCount, sceneCount) ->
                                "已补齐全部角色与场景图：角色 $charCount 张、场景 $sceneCount 张"
                            },
                            onFailure = { "补齐角色与场景图失败：${it.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "补齐角色与场景图失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchGeneratingAssets = false
                    }
                }
            }
        },
        onBindCharacterRefImage = { charId, imageFile ->
            val binder = onBindCharacterRefImage
            if (binder == null) {
                runCatching { imageFile.delete() }
                session.statusBanner = "当前环境暂未接入角色参考图导入服务"
            } else {
                val lockKey = "char_ref_img:$charId"
                if (lockKey !in session.busyAssetActions) {
                    scope.launch {
                        session.busyAssetActions = session.busyAssetActions + lockKey
                        session.statusBanner = "正在导入角色参考图..."
                        try {
                            val res = binder(charId, imageFile)
                            session.statusBanner = res.fold(
                                onSuccess = { "角色「${it.name}」参考图已导入绑定！" },
                                onFailure = { "导入角色参考图失败：${it.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "导入角色参考图失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyAssetActions = session.busyAssetActions - lockKey
                        }
                    }
                }
            }
        },
        onBindSceneRefImage = { sceneId, imageFile ->
            val binder = onBindSceneRefImage
            if (binder == null) {
                runCatching { imageFile.delete() }
                session.statusBanner = "当前环境暂未接入场景参考图导入服务"
            } else {
                val lockKey = "scene_ref_img:$sceneId"
                if (lockKey !in session.busyAssetActions) {
                    scope.launch {
                        session.busyAssetActions = session.busyAssetActions + lockKey
                        session.statusBanner = "正在导入场景参考图..."
                        try {
                            val res = binder(sceneId, imageFile)
                            session.statusBanner = res.fold(
                                onSuccess = { "场景「${it.name}」参考图已导入绑定！" },
                                onFailure = { "导入场景参考图失败：${it.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "导入场景参考图失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyAssetActions = session.busyAssetActions - lockKey
                        }
                    }
                }
            }
        },
        onAuditionCharacterVoice = { charId ->
            val lockKey = "audition:$charId"
            if (lockKey !in session.busyAssetActions) {
                scope.launch {
                    session.busyAssetActions = session.busyAssetActions + lockKey
                    val charName = characters.firstOrNull { it.id == charId }?.name.orEmpty().ifBlank { "角色" }
                    session.statusBanner = "正在生成角色「$charName」声纹试听..."
                    try {
                        val res = onAuditionCharacterVoice(charId, "")
                        session.statusBanner = res.fold(
                            onSuccess = { audioFile ->
                                runCatching {
                                    session.activeVoicePlayer?.release()
                                    session.activeVoicePlayer = MediaPlayer().apply {
                                        setDataSource(audioFile.absolutePath)
                                        setOnCompletionListener { mp ->
                                            runCatching { mp.release() }
                                            if (session.activeVoicePlayer === mp) {
                                                session.activeVoicePlayer = null
                                            }
                                        }
                                        prepare()
                                        start()
                                    }
                                }
                                "已生成角色「$charName」声纹试听"
                            },
                            onFailure = { "声纹试听失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "声纹试听失败：${e.message}"
                    } finally {
                        session.busyAssetActions = session.busyAssetActions - lockKey
                    }
                }
            }
        },
        characterAppearanceIndex = characterAppearanceIndex,
        unusedProjectAssets = unusedProjectAssets,
        isCleaningUnusedAssets = session.isCleaningUnusedAssets,
        onCleanupUnusedAssets = {
            val cleaner = onCleanupUnusedAssets
            if (cleaner == null) {
                session.statusBanner = "当前环境暂未接入未引用资产清理服务"
            } else if (!session.isCleaningUnusedAssets) {
                scope.launch {
                    session.isCleaningUnusedAssets = true
                    session.statusBanner = "正在清理未引用角色与场景资产..."
                    try {
                        val res = cleaner(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { count -> "已清理 $count 个未引用角色/场景资产" },
                            onFailure = { err -> "清理未引用资产失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "清理未引用资产失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isCleaningUnusedAssets = false
                    }
                }
            }
        },
        onDeriveSceneVariant = { sceneId, variantLabel ->
            val deriver = onDeriveSceneVariant
            if (deriver == null) {
                session.statusBanner = "当前环境暂未接入场景变体衍生服务"
            } else {
                val lockKey = "derive_scene:$sceneId"
                if (lockKey !in session.busyAssetActions) {
                    scope.launch {
                        session.busyAssetActions = session.busyAssetActions + lockKey
                        session.statusBanner = "正在衍生场景变体（$variantLabel）..."
                        try {
                            val res = deriver(project.id, sceneId, variantLabel)
                            session.statusBanner = res.fold(
                                onSuccess = { derived -> "已衍生场景变体「${derived.name}」！" },
                                onFailure = { err -> "衍生场景变体失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "衍生场景变体失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyAssetActions = session.busyAssetActions - lockKey
                        }
                    }
                }
            }
        },
        turnaroundCharacterIds = session.turnaroundCharacterIds,
        onGenerateCharacterTurnaround = { charId ->
            val generator = wave2Actions.onGenerateCharacterTurnaround
            if (generator == null) {
                session.statusBanner = "当前环境暂未接入三视图设定表生成服务"
            } else {
                val lockKey = "turnaround:$charId"
                if (lockKey !in session.busyAssetActions) {
                    scope.launch {
                        session.busyAssetActions = session.busyAssetActions + lockKey
                        session.statusBanner = "正在生成角色三视图设定表..."
                        try {
                            val res = generator(project.id, charId)
                            session.statusBanner = res.fold(
                                onSuccess = { file ->
                                    session.turnaroundCharacterIds = session.turnaroundCharacterIds + charId
                                    "三视图设定表已生成：${file.name}"
                                },
                                onFailure = { err -> "生成三视图设定表失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "生成三视图设定表失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyAssetActions = session.busyAssetActions - lockKey
                        }
                    }
                }
            }
        },
        characterVoiceSpeeds = session.characterVoiceSpeeds,
        onUpdateCharacterVoiceSpeed = { charId, speed ->
            val updater = wave2Actions.onUpdateCharacterVoiceSpeed
            if (updater == null) {
                session.characterVoiceSpeeds = session.characterVoiceSpeeds + (charId to speed)
                session.statusBanner = "当前环境暂未接入语速保存服务"
            } else {
                scope.launch {
                    try {
                        val applied = updater(charId, speed)
                        session.characterVoiceSpeeds = session.characterVoiceSpeeds + (charId to applied)
                        session.statusBanner = "已更新角色语速为 ${String.format(Locale.US, "%.2fx", applied).replace("0x", "x")}"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "更新角色语速失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        onStatusMessage = { msg -> session.statusBanner = msg }
    )

}

@Composable
private fun ProjectStudioStoryboardTabHost(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    videoConfigs: List<VideoModelConfig>,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShotVideo: suspend (String) -> Result<StoryboardShot>,
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    onSpeakDialogue: (String) -> Unit,
    scenes: List<SceneAsset>,
    takes: List<ShotTake>,
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException("未配置尾帧提取")) },
    onGenerateShotAudio: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onApplyLipSync: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onAutoProduceEpisode: suspend (episodeId: String, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary> = { _, _ -> Result.failure(UnsupportedOperationException()) },
    onSelectShotTake: (String, ShotTake) -> Unit = { _, _ -> },
    onEnqueueBackgroundBatch: (String) -> Unit = {},
    onAutoProduceEpisodeWithOptions: (suspend (episodeId: String, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onUpdateShotSfxTransition: suspend (shotId: String, sfxCue: String, transitionType: String) -> Unit = { _, _, _ -> },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onAutoProduceAllEpisodes: suspend (projectId: String, burnSubtitles: Boolean, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<MultiEpisodeProductionReport> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置全剧多集连产")) },
    onUpdateShotLastFrame: suspend (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    onEnqueueBackgroundProduction: (episodeId: String) -> String = { "" },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onInsertStoryboardShot: (suspend (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Result<StoryboardShot>)? = null,
    onUpdateShotAssetBindings: (suspend (shotId: String, characterIds: List<String>, sceneId: String) -> StoryboardShot?)? = null,
    lockedShotIds: Set<String>,
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onBindLocalShotVideo: (suspend (shotId: String, videoFile: File) -> Result<StoryboardShot>)? = null,
    onApplyPrevShotLastFrame: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onListShotTakes: ((shotId: String) -> List<ShotTakeRecord>)? = null,
    onRestoreShotTake: (suspend (shotId: String, takePath: String) -> Result<StoryboardShot>)? = null,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
    selectEpisode: (String) -> Unit
) {
    StoryboardPipelineTab(
        project = project,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        onSelectEpisode = selectEpisode,
        episodeProgressById = episodeProgressById,
        shots = allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex },
        characters = characters,
        videoConfigs = videoConfigs,
        busyShotActions = session.busyShotActions,
        onSaveShot = onSaveShot,
        onDeleteShot = onDeleteShot,
        onGenerateShot = { shotId ->
            val lockKey = "video:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    try {
                        val res = onGenerateShotVideo(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "镜 #${it.shotIndex} 视频生成成功！" },
                            onFailure = { "生成失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生成失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        },
        isBatchGenerating = session.isBatchGenerating,
        onBatchGenerate = { epId ->
            if (!session.isBatchGenerating) {
                scope.launch {
                    session.isBatchGenerating = true
                    session.statusBanner = "正在批量调度本集分镜视频任务..."
                    try {
                        val (ok, fail) = onBatchGenerateEpisode(epId)
                        session.statusBanner = "批量生成结束：成功 $ok 镜，失败 $fail 镜"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量生成失败：${e.message}"
                    } finally {
                        session.isBatchGenerating = false
                    }
                }
            }
        },
        takes = takes,
        onGenerateKeyframe = { shotId ->
            val lockKey = "keyframe:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    session.statusBanner = "正在生成分镜关键帧首图..."
                    try {
                        val res = onGenerateKeyframe(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "镜 #${it.shotIndex} 首帧图已就绪！" },
                            onFailure = { "生图失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生图失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        },
        onExtractPrevTailFrame = { shotId ->
            val lockKey = "tail:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    try {
                        val res = onExtractPrevTailFrame(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "已提取上一镜尾帧作为镜 #${it.shotIndex} 首帧！" },
                            onFailure = { "尾帧提取失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "尾帧提取失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        },
        onGenerateShotAudio = { shotId ->
            val lockKey = "audio:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    session.statusBanner = "正在合成角色情感配音..."
                    try {
                        val res = onGenerateShotAudio(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "镜 #${it.shotIndex} 配音已生成 (${it.audioDurationMs}ms)！" },
                            onFailure = { "配音失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "配音失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        },
        onSelectTake = onSelectShotTake,
        scenes = scenes,
        onApplyLipSync = { shotId ->
            val lockKey = "lipsync:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    session.statusBanner = "正在提交对口型任务 (Lip-Sync)..."
                    try {
                        val res = onApplyLipSync(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "镜 #${it.shotIndex} 对口型视频已生成！" },
                            onFailure = { "对口型失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "对口型失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        },
        onUploadLocalImage = onUploadLocalImage,
        onAutoProduceEpisode = { epId, enableAutoLipSync ->
            if (!session.isBatchGenerating) {
                scope.launch {
                    session.isBatchGenerating = true
                    try {
                        val progressCb: (AutoProductionProgress) -> Unit = { prog ->
                            scope.launch {
                                session.statusBanner = "[${prog.currentStep}/${prog.totalSteps}] ${prog.stage}"
                            }
                        }
                        val res = if (onAutoProduceEpisodeWithOptions != null) {
                            onAutoProduceEpisodeWithOptions(epId, enableAutoLipSync, progressCb)
                        } else {
                            onAutoProduceEpisode(epId, progressCb)
                        }
                        session.statusBanner = res.fold(
                            onSuccess = { s ->
                                "一键全自动制片完成：成片 ${s.videosSucceeded}/${s.totalShots} 镜，配音 ${s.audioGenerated} 镜" +
                                    if (!s.exportedVideoPath.isNullOrBlank()) "，已导出单集MP4！" else ""
                            },
                            onFailure = { "全自动制片失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "全自动制片失败：${e.message}"
                    } finally {
                        session.isBatchGenerating = false
                    }
                }
            }
        },
        onEnqueueBackgroundBatch = { epId ->
            onEnqueueBackgroundBatch(epId)
            session.statusBanner = "已加入 WorkManager 后台队列，切后台/锁屏也能继续出片！"
        },
        onEnqueueBackgroundProduction = { epId ->
            val workId = onEnqueueBackgroundProduction(epId)
            session.statusBanner = if (workId.isNotBlank()) {
                "已加入后台制片队列（任务ID：$workId），切后台/锁屏不中断！"
            } else {
                "已加入后台制片队列，切后台/锁屏不中断！"
            }
        },
        onUpdateShotLastFrame = { shotId, lastFrameUrl ->
            val lockKey = "lastframe:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    try {
                        onUpdateShotLastFrame(shotId, lastFrameUrl)
                        session.statusBanner = if (lastFrameUrl.isNotBlank()) {
                            "已锁定分镜尾帧参考图"
                        } else {
                            "已清除分镜尾帧锁定"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "锁定尾帧失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        },
        isReorderingShots = session.isReorderingShots,
        onReorderShot = { epId, shotId, moveUp ->
            if (!session.isReorderingShots) {
                scope.launch {
                    session.isReorderingShots = true
                    try {
                        val moved = onReorderShot(epId, shotId, moveUp)
                        if (moved) {
                            session.statusBanner = if (moveUp) "已上移分镜顺序" else "已下移分镜顺序"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "调整分镜顺序失败：${e.message}"
                    } finally {
                        session.isReorderingShots = false
                    }
                }
            }
        },
        onUpdateShotTimeline = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
            scope.launch {
                try {
                    onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                    val offsetStr = if (audioOffsetMs >= 0L) "+${audioOffsetMs}ms" else "${audioOffsetMs}ms"
                    session.statusBanner = "已更新分镜时间轴：入点 ${trimStartMs}ms · 口型偏移 $offsetStr"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "更新时间轴失败：${e.message}"
                }
            }
        },
        onUpdateShotSfxTransition = { shotId, sfxCue, transitionType ->
            scope.launch {
                try {
                    onUpdateShotSfxTransition(shotId, sfxCue, transitionType)
                    val sfxLabel = if (sfxCue.isBlank()) "自动" else SfxCueType.fromId(sfxCue).label
                    val transLabel = ShotTransitionType.fromId(transitionType).label
                    session.statusBanner = "已更新分镜音效($sfxLabel)与转场($transLabel)"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "更新音效/转场失败：${e.message}"
                }
            }
        },
        isEstimatingCost = session.isEstimatingCost,
        productionCostEstimate = session.productionCostByEpisode[selectedEpisodeId],
        onRetryFailed = { epId ->
            val retrier = onRetryFailedShots
            if (retrier != null && !session.isBatchGenerating) {
                scope.launch {
                    session.isBatchGenerating = true
                    session.statusBanner = "正在重试本集失败分镜..."
                    try {
                        retrier(epId).fold(
                            onSuccess = { count ->
                                session.statusBanner = if (count > 0) "已重试 $count 个失败分镜" else "本集暂无需要重试的失败分镜"
                            },
                            onFailure = { err ->
                                session.statusBanner = "重试失败分镜异常：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "重试失败分镜异常：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchGenerating = false
                    }
                }
            }
        },
        onEstimateEpisodeCost = { epId ->
            val estimator = onEstimateEpisodeCost
            if (estimator == null) {
                session.statusBanner = "未配置出片成本预估服务"
            } else if (!session.isEstimatingCost) {
                scope.launch {
                    session.isEstimatingCost = true
                    session.statusBanner = "正在核算本集出片成本与预计耗时..."
                    try {
                        val estimate = estimator(epId)
                        session.productionCostByEpisode = session.productionCostByEpisode + (epId to estimate)
                        val costLabel = formatProductionCostCny(estimate.estimatedCostCny)
                        val durationLabel = formatEstimatedDuration(estimate.estimatedDurationSeconds)
                        session.statusBanner = "出片成本预估完成（${estimate.providerLabel}）：$costLabel · 预计 $durationLabel"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "出片成本预估失败：${e.message}"
                    } finally {
                        session.isEstimatingCost = false
                    }
                }
            }
        },
        isAutoProducingAll = session.isAutoProducingAll,
        onAutoProduceAllEpisodes = {
            if (!session.isBatchGenerating && !session.isAutoProducingAll) {
                scope.launch {
                    session.isAutoProducingAll = true
                    session.statusBanner = "正在启动全剧多集连产..."
                    try {
                        val progressCb: (AutoProductionProgress) -> Unit = { prog ->
                            scope.launch {
                                session.statusBanner = "[${prog.currentStep}/${prog.totalSteps}] ${prog.stage}"
                            }
                        }
                        val res = onAutoProduceAllEpisodes(project.id, true, false, progressCb)
                        session.statusBanner = res.fold(
                            onSuccess = { report ->
                                "全剧多集连产完成：成功 ${report.succeededEpisodes}/${report.totalEpisodes} 集，成片 ${report.totalShotsSucceeded} 镜"
                            },
                            onFailure = { "全剧多集连产失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "全剧多集连产失败：${e.message}"
                    } finally {
                        session.isAutoProducingAll = false
                    }
                }
            }
        },
        isInsertingShot = session.isInsertingShot,
        onInsertStoryboardShot = { epId, afterShotNumber, narration, dialogue, visualPrompt ->
            val inserter = onInsertStoryboardShot
            if (inserter == null) {
                val nextIndex = (afterShotNumber ?: allShots.filter { it.episodeId == epId }.maxOfOrNull { it.shotIndex } ?: 0) + 1
                onSaveShot(
                    StoryboardShot(
                        id = "shot_${UUID.randomUUID().toString().take(8)}",
                        episodeId = epId,
                        projectId = project.id,
                        shotIndex = nextIndex,
                        visualPrompt = visualPrompt,
                        dialogue = dialogue,
                        narration = narration,
                        providerId = project.defaultProviderId
                    )
                )
                session.statusBanner = "已新增分镜 #$nextIndex"
            } else if (!session.isInsertingShot) {
                scope.launch {
                    session.isInsertingShot = true
                    session.statusBanner = "正在新增分镜..."
                    try {
                        val res = inserter(epId, afterShotNumber, narration, dialogue, visualPrompt)
                        session.statusBanner = res.fold(
                            onSuccess = { created -> "已新增分镜 #${created.shotIndex}" },
                            onFailure = { err -> "新增分镜失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "新增分镜失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isInsertingShot = false
                    }
                }
            }
        },
        onUpdateShotAssetBindings = { shotId, characterIds, sceneId ->
            val updater = onUpdateShotAssetBindings
            if (updater != null) {
                scope.launch {
                    try {
                        val updated = updater(shotId, characterIds, sceneId)
                        if (updated != null) {
                            session.statusBanner = "已更新镜 #${updated.shotIndex} 角色与场景绑定"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "更新分镜资产绑定失败：${e.message ?: "未知错误"}"
                    }
                }
            } else {
                allShots.firstOrNull { it.id == shotId }?.let { target ->
                    onSaveShot(target.copy(characterIds = characterIds, sceneId = sceneId))
                    session.statusBanner = "已更新镜 #${target.shotIndex} 角色与场景绑定"
                }
            }
        },
        lockedShotIds = lockedShotIds,
        onToggleShotLocked = { shotId ->
            val toggler = onToggleShotLocked
            if (toggler == null) {
                session.statusBanner = "当前环境暂未接入分镜定稿锁定服务"
            } else {
                val lockKey = "lock:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        try {
                            val locked = toggler(shotId)
                            session.statusBanner = if (locked) "已锁定分镜定稿，防误覆盖" else "已解除分镜定稿锁定"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "切换分镜锁定失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        },
        onDuplicateShot = { shotId ->
            val duplicator = onDuplicateShot
            if (duplicator == null) {
                session.statusBanner = "当前环境暂未接入克隆分镜服务"
            } else {
                val lockKey = "dup:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        session.statusBanner = "正在克隆分镜..."
                        try {
                            val res = duplicator(shotId)
                            session.statusBanner = res.fold(
                                onSuccess = { dup -> "已克隆生成分镜 #${dup.shotIndex}！" },
                                onFailure = { err -> "克隆分镜失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "克隆分镜失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        },
        onBindLocalShotVideo = { shotId, videoFile ->
            val binder = onBindLocalShotVideo
            if (binder == null) {
                runCatching { videoFile.delete() }
                session.statusBanner = "当前环境暂未接入本地视频导入服务"
            } else {
                val lockKey = "local_video:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        session.statusBanner = "正在导入本地视频到分镜..."
                        try {
                            val res = binder(shotId, videoFile)
                            session.statusBanner = res.fold(
                                onSuccess = { updated -> "已为镜 #${updated.shotIndex} 绑定本地视频！" },
                                onFailure = { err -> "导入本地视频失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "导入本地视频失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        },
        onApplyPrevShotLastFrame = { shotId ->
            val lockKey = "prev_last_frame:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    session.statusBanner = "正在承接上一镜尾帧..."
                    try {
                        val res = if (onApplyPrevShotLastFrame != null) {
                            onApplyPrevShotLastFrame(shotId)
                        } else {
                            onExtractPrevTailFrame(shotId)
                        }
                        session.statusBanner = res.fold(
                            onSuccess = { updated -> "已为镜 #${updated.shotIndex} 承接上一镜尾帧！" },
                            onFailure = { err -> "承接上镜尾帧失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "承接上镜尾帧失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        },
        onListShotTakes = { shotId -> onListShotTakes?.invoke(shotId) ?: emptyList() },
        onRestoreShotTake = { shotId, takePath ->
            val restorer = onRestoreShotTake
            if (restorer == null) {
                session.statusBanner = "当前环境暂未接入历史版本恢复服务"
            } else {
                val lockKey = "restore_take:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        session.statusBanner = "正在恢复历史版本..."
                        try {
                            val res = restorer(shotId, takePath)
                            session.statusBanner = res.fold(
                                onSuccess = { updated -> "已恢复镜 #${updated.shotIndex} 历史版本！" },
                                onFailure = { err -> "恢复历史版本失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "恢复历史版本失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        },
        compiledPromptsByShot = session.compiledPromptsByShot,
        onPreviewCompiledPrompt = { shotId ->
            val previewer = onPreviewCompiledPrompt
            if (previewer == null) {
                session.statusBanner = "当前环境暂未接入提示词编译预览服务"
            } else {
                val lockKey = "prompt_preview:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        try {
                            val res = previewer(project.id, shotId)
                            res.fold(
                                onSuccess = { preview ->
                                    session.compiledPromptsByShot = session.compiledPromptsByShot + (shotId to preview)
                                },
                                onFailure = { err ->
                                    session.statusBanner = "获取最终提示词失败：${err.message ?: "未知错误"}"
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "获取最终提示词失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        },
        episodeReviewNotes = episodeState.episodeReviewNotes,
        onAddReviewNote = { shotId, tag, comment ->
            val adder = wave2Actions.onAddShotReviewNote
            if (adder == null) {
                session.statusBanner = "当前环境暂未接入审片批注服务"
            } else if (selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    try {
                        val created = adder(project.id, selectedEpisodeId, shotId, tag, comment)
                        episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                        session.statusBanner = "已添加审片批注（${tag.label}）"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        onToggleReviewNoteResolved = { noteId, resolved ->
            val toggler = wave2Actions.onToggleShotReviewNoteResolved
            if (toggler != null) {
                scope.launch {
                    try {
                        val updated = toggler(noteId, resolved)
                        if (updated != null) {
                            episodeState.episodeReviewNotes = episodeState.episodeReviewNotes.map { if (it.id == noteId) updated else it }
                        }
                        session.statusBanner = if (resolved) "批注已标记为已解决" else "批注已重新打开"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "更新批注状态失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        onDeleteReviewNote = { noteId ->
            val deleter = wave2Actions.onDeleteShotReviewNote
            if (deleter != null) {
                scope.launch {
                    try {
                        if (deleter(noteId)) {
                            episodeState.episodeReviewNotes = episodeState.episodeReviewNotes.filterNot { it.id == noteId }
                            session.statusBanner = "已删除审片批注"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "删除批注失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        episodeSnapshots = episodeState.episodeSnapshots,
        isSavingSnapshot = session.isSavingSnapshot,
        isRestoringSnapshot = session.isRestoringSnapshot,
        onSaveSnapshot = { label ->
            val saver = wave2Actions.onSaveEpisodeSnapshot
            if (saver == null) {
                session.statusBanner = "当前环境暂未接入历史快照服务"
            } else if (!session.isSavingSnapshot && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isSavingSnapshot = true
                    try {
                        val res = saver(project.id, selectedEpisodeId, label)
                        res.fold(
                            onSuccess = { snap ->
                                episodeState.episodeSnapshots = (listOf(snap) + episodeState.episodeSnapshots.filterNot { it.id == snap.id }).take(5)
                                session.statusBanner = "已保存历史快照「${snap.label}」（${snap.shotCount}镜）"
                            },
                            onFailure = { err ->
                                session.statusBanner = "保存历史快照失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存历史快照失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isSavingSnapshot = false
                    }
                }
            }
        },
        onRestoreSnapshot = { snapshotId ->
            val restorer = wave2Actions.onRestoreEpisodeSnapshot
            if (restorer == null) {
                session.statusBanner = "当前环境暂未接入历史快照回滚服务"
            } else if (!session.isRestoringSnapshot && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isRestoringSnapshot = true
                    try {
                        val res = restorer(selectedEpisodeId, snapshotId)
                        session.statusBanner = res.fold(
                            onSuccess = { restored -> "已一键回滚至历史快照（共 ${restored.size} 镜）" },
                            onFailure = { err -> "回滚快照失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "回滚快照失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isRestoringSnapshot = false
                    }
                }
            }
        },
        onDeleteSnapshot = { snapshotId ->
            val deleter = wave2Actions.onDeleteEpisodeSnapshot
            if (deleter != null && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    try {
                        if (deleter(selectedEpisodeId, snapshotId)) {
                            episodeState.episodeSnapshots = episodeState.episodeSnapshots.filterNot { it.id == snapshotId }
                            session.statusBanner = "已删除该历史快照"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "删除快照失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        isBatchReplacing = session.isBatchReplacing,
        batchReplacePreview = episodeState.batchReplacePreview,
        onPreviewBatchReplace = { epIdOrNull, findText, replaceText, fieldScope ->
            val previewer = wave2Actions.onPreviewBatchReplace
            if (previewer == null) {
                session.statusBanner = "当前环境暂未接入批量替换预览服务"
            } else if (findText.isEmpty()) {
                session.statusBanner = "请输入要查找的文本"
            } else if (!session.isBatchReplacing) {
                scope.launch {
                    session.isBatchReplacing = true
                    try {
                        val preview = previewer(project.id, epIdOrNull, findText, replaceText, fieldScope, false)
                        episodeState.batchReplacePreview = preview
                        session.statusBanner = "预览命中 ${preview.matchedShotCount} 镜（${preview.totalOccurrences} 处），跳过锁定 ${preview.skippedLockedShotCount} 镜"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "预览批量替换失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchReplacing = false
                    }
                }
            }
        },
        onApplyBatchReplace = { epIdOrNull, findText, replaceText, fieldScope ->
            val applier = wave2Actions.onApplyBatchReplace
            if (applier == null) {
                session.statusBanner = "当前环境暂未接入批量替换执行服务"
            } else if (findText.isEmpty()) {
                session.statusBanner = "请输入要查找的文本"
            } else if (!session.isBatchReplacing) {
                scope.launch {
                    session.isBatchReplacing = true
                    try {
                        val res = applier(project.id, epIdOrNull, findText, replaceText, fieldScope, false)
                        res.fold(
                            onSuccess = { result ->
                                episodeState.batchReplacePreview = result
                                session.statusBanner = "批量替换完成：更新 ${result.matchedShotCount} 镜（${result.totalOccurrences} 处），跳过锁定 ${result.skippedLockedShotCount} 镜"
                            },
                            onFailure = { err ->
                                session.statusBanner = "执行批量替换失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "执行批量替换失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchReplacing = false
                    }
                }
            }
        },
        onExtractShotFrameAtMs = { shotId, timestampMs, setAsNextFirst ->
            val extractor = wave2Actions.onExtractShotFrameAtMs
            if (extractor == null) {
                session.statusBanner = "当前环境暂未接入精准抽帧服务"
            } else {
                val lockKey = "extract_frame:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        session.statusBanner = "正在精准抽取 ${timestampMs}ms 视频帧..."
                        try {
                            val res = extractor(shotId, timestampMs, setAsNextFirst)
                            session.statusBanner = res.fold(
                                onSuccess = { frameFile ->
                                    if (setAsNextFirst) {
                                        "已抽取帧（${frameFile.name}）并设为下镜首帧！"
                                    } else {
                                        "已精准抽取视频帧：${frameFile.name}"
                                    }
                                },
                                onFailure = { err -> "精准抽帧失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "精准抽帧失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        },
        onStatusMessage = { msg -> session.statusBanner = msg },
        onPreviewShot = { shotId, shotNumber, path ->
            session.previewClips = listOf(
                PreviewClip(
                    shotId = shotId,
                    shotNumber = shotNumber,
                    videoPath = path
                )
            )
            session.previewBgmPath = ""
            session.previewBgmVolume = 0f
        },
        onSpeakDialogue = onSpeakDialogue
    )

}

@Composable
private fun ProjectStudioAssembleTabHost(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    onAssembleEpisode: suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, onProgress: (Int) -> Unit) -> Result<String>,
    onPublishToTheater: suspend (episodeId: String) -> Result<Unit>,
    onOpenTheater: () -> Unit,
    onExportJianyingDraft: suspend (String) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onExportEpisodeSrt: suspend (String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置SRT导出")) },
    onAssembleEpisodeWithBgmVolume: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onAssembleEpisodeWithOptions: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, filmColorGrade: FilmColorGrade) -> Result<String>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置内置情绪BGM")) },
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置封面海报生成")) },
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置剪映草稿打包")) },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateEpisodeSubtitleStyle: suspend (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onInspectExportedEpisode: suspend (episodeId: String) -> Result<EpisodeQaReport> = { Result.failure(UnsupportedOperationException("未配置成片质检")) },
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onMergeChaptersToLongFilm: (suspend (projectId: String, episodeIds: List<String>) -> Result<Pair<File, File>>)? = null,
    onCleanupProjectCache: (suspend (projectId: String) -> Result<Long>)? = null,
    onBuildLongFilmChapters: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)? = null,
    onExportLongFilmToGallery: (suspend (videoPath: String, displayTitle: String) -> Result<String>)? = null,
    onAssembleEpisodeFull: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    lockedShotIds: Set<String>,
    onExportPortableZip: (suspend (projectId: String) -> Result<File>)? = null,
    onInspectAudioVideoSync: (suspend (episodeId: String) -> List<AudioVideoSyncIssue>)? = null,
    onCalibrateShotDurations: (suspend (episodeId: String) -> Result<Int>)? = null,
    onExportAudiobook: (suspend (episodeId: String) -> Result<Pair<File, File>>)? = null,
    onExportWebVtt: (suspend (episodeId: String) -> Result<File>)? = null,
    onImportEditedSrt: (suspend (episodeId: String, srtContent: String) -> Result<Int>)? = null,
    onExportStoryboardHtml: (suspend (episodeId: String) -> Result<File>)? = null,
    onExportMultiChapterJianying: (suspend (projectId: String, episodeIds: List<String>) -> Result<File>)? = null,
    onGenerateCustomLongFilmCover: (suspend (projectId: String, customTitle: String, customSubtitle: String, badgeText: String) -> Result<File>)? = null,
    onBuildPublishMetadataKit: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onAssembleEpisodePro: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onRenderingActiveChanged: ((Boolean) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    onAssembleEpisodeWithCache: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, reuseCachedIfUnchanged: Boolean, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
    selectEpisode: (String) -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    AssembleAndPublishTab(
        projectTitle = project.title,
        projectAspectRatio = project.aspectRatio,
        characters = characters,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        isMergingLongFilm = session.isMergingLongFilm,
        lastLongFilmOutput = session.lastLongFilmOutput,
        lastLongFilmPath = session.lastLongFilmPath,
        isExportingLongFilmToGallery = session.isExportingLongFilmToGallery,
        onExportLongFilmToGallery = { videoPath, displayTitle ->
            val galleryExporter = onExportLongFilmToGallery
            if (galleryExporter == null) {
                session.statusBanner = "当前环境暂未接入相册导出服务"
            } else if (!session.isExportingLongFilmToGallery) {
                scope.launch {
                    session.isExportingLongFilmToGallery = true
                    session.statusBanner = "正在保存长片到系统相册..."
                    try {
                        val res = galleryExporter(videoPath, displayTitle)
                        session.statusBanner = res.fold(
                            onSuccess = { saved -> "已保存长片到系统相册：$saved" },
                            onFailure = { err -> "保存长片到相册失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存长片到相册失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingLongFilmToGallery = false
                    }
                }
            }
        },
        isExportingMarkdown = session.isExportingMarkdown,
        onExportStoryboardMarkdown = { epId ->
            val mdExporter = onExportStoryboardMarkdown
            if (mdExporter == null) {
                session.statusBanner = "当前环境暂未接入分镜脚本导出服务"
            } else if (!session.isExportingMarkdown) {
                scope.launch {
                    session.isExportingMarkdown = true
                    session.statusBanner = "正在导出分镜脚本 (.md)..."
                    try {
                        val res = mdExporter(project.id, epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "分镜脚本已导出：${file.name}" },
                            onFailure = { err -> "导出分镜脚本失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出分镜脚本失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingMarkdown = false
                    }
                }
            }
        },
        onMergeChaptersToLongFilm = { episodeIds ->
            val merger = onMergeChaptersToLongFilm
            if (merger == null) {
                session.statusBanner = "当前环境暂未接入多章合片导出服务"
            } else if (episodeIds.isEmpty()) {
                session.statusBanner = "暂无已成片章节可供合片导出"
            } else if (!session.isMergingLongFilm && !session.isAssembling) {
                scope.launch {
                    session.isMergingLongFilm = true
                    onRenderingActiveChanged?.invoke(true)
                    session.statusBanner = "正在合并 ${episodeIds.size} 个已成片章节为完整长视频..."
                    try {
                        val res = merger(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { pair ->
                                session.lastLongFilmOutput = pair
                                session.lastLongFilmPath = pair.first.absolutePath
                                "多章合片完成：${pair.first.name} + ${pair.second.name}"
                            },
                            onFailure = { err -> "多章合片失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "多章合片失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isMergingLongFilm = false
                        onRenderingActiveChanged?.invoke(false)
                    }
                }
            }
        },
        isBuildingChapterTimestamps = session.isBuildingChapterTimestamps,
        onBuildLongFilmChapters = { episodeIds ->
            val builder = onBuildLongFilmChapters
            if (builder == null) {
                session.statusBanner = "当前环境暂未接入章节时间码目录服务"
            } else if (episodeIds.isEmpty()) {
                session.statusBanner = "请先勾选至少一个已成片章节"
            } else if (!session.isBuildingChapterTimestamps) {
                scope.launch {
                    session.isBuildingChapterTimestamps = true
                    session.statusBanner = "正在生成 ${episodeIds.size} 个章节的时间码目录..."
                    try {
                        val res = builder(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { timestamps ->
                                val trimmed = timestamps.trim()
                                if (trimmed.isBlank()) {
                                    "未能生成有效的章节时间码目录"
                                } else {
                                    clipboardManager.setText(AnnotatedString(trimmed))
                                    val preview = trimmed.lineSequence()
                                        .take(2)
                                        .joinToString(" / ")
                                        .let { if (it.length > 60) "${it.take(60)}..." else it }
                                    "已复制章节时间码目录到剪贴板：$preview"
                                }
                            },
                            onFailure = { err -> "生成章节时间码失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生成章节时间码失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBuildingChapterTimestamps = false
                    }
                }
            }
        },
        isCleaningCache = session.isCleaningCache,
        onCleanupProjectCache = {
            val cleaner = onCleanupProjectCache
            if (cleaner == null) {
                session.statusBanner = "当前环境暂未接入临时缓存清理服务"
            } else if (!session.isCleaningCache && !session.isAssembling && !session.isMergingLongFilm) {
                scope.launch {
                    session.isCleaningCache = true
                    session.statusBanner = "正在清理已成片章节临时缓存..."
                    try {
                        val res = cleaner(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { freedBytes ->
                                "已清理临时缓存，释放空间 ${formatQaFileSize(freedBytes)}"
                            },
                            onFailure = { err -> "清理临时缓存失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "清理临时缓存失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isCleaningCache = false
                    }
                }
            }
        },
        onSelectEpisode = selectEpisode,
        episodeProgressById = episodeProgressById,
        shots = allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex },
        lockedShotIds = lockedShotIds,
        isMerging = session.isAssembling,
        isExportingJianying = session.isExportingJianying,
        isExportingSrt = session.isExportingSrt,
        isGeneratingCover = session.isGeneratingCover,
        isExportingZip = session.isExportingZip,
        isPublishing = session.isPublishing,
        mergeProgress = session.mergeProgress,
        onPreviewSequence = { clips, bgmPath, bgmVolume ->
            session.previewClips = clips
            session.previewBgmPath = bgmPath
            session.previewBgmVolume = bgmVolume
        },
        onAssemble = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, watermarkText, qualityPreset, reuseCachedIfUnchanged ->
            if (!session.isAssembling) {
                scope.launch {
                    session.isAssembling = true
                    onRenderingActiveChanged?.invoke(true)
                    session.mergeProgress = 0
                    try {
                        val progressCb: (Int) -> Unit = { pct ->
                            scope.launch { session.mergeProgress = pct }
                        }
                        val res = when {
                            onAssembleEpisodeWithCache != null -> {
                                onAssembleEpisodeWithCache(
                                    epId,
                                    burnSubtitles,
                                    bgmFile,
                                    bgmVolume,
                                    includeCliffhangerEndCard,
                                    includeChapterTitleCard,
                                    filmColorGrade,
                                    watermarkText.trim(),
                                    qualityPreset,
                                    reuseCachedIfUnchanged,
                                    progressCb
                                )
                            }
                            onAssembleEpisodePro != null -> {
                                onAssembleEpisodePro(
                                    epId,
                                    burnSubtitles,
                                    bgmFile,
                                    bgmVolume,
                                    includeCliffhangerEndCard,
                                    includeChapterTitleCard,
                                    filmColorGrade,
                                    watermarkText.trim(),
                                    qualityPreset,
                                    progressCb
                                )
                            }
                            onAssembleEpisodeFull != null -> {
                                onAssembleEpisodeFull(
                                    epId,
                                    burnSubtitles,
                                    bgmFile,
                                    bgmVolume,
                                    includeCliffhangerEndCard,
                                    includeChapterTitleCard,
                                    filmColorGrade,
                                    progressCb
                                )
                            }
                            onAssembleEpisodeWithOptions != null -> {
                                onAssembleEpisodeWithOptions(
                                    epId,
                                    burnSubtitles,
                                    bgmFile,
                                    bgmVolume,
                                    includeCliffhangerEndCard,
                                    filmColorGrade
                                )
                            }
                            onAssembleEpisodeWithBgmVolume != null -> {
                                onAssembleEpisodeWithBgmVolume(epId, burnSubtitles, bgmFile, bgmVolume, progressCb)
                            }
                            else -> {
                                onAssembleEpisode(epId, burnSubtitles, bgmFile, progressCb)
                            }
                        }
                        session.statusBanner = res.fold(
                            onSuccess = { "单集多轨 MP4（音画+字幕）已合成并保存到 Movies/HuangguoDrama！" },
                            onFailure = { "合成失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "合成失败：${e.message}"
                    } finally {
                        session.isAssembling = false
                        onRenderingActiveChanged?.invoke(false)
                        session.mergeProgress = 0
                    }
                }
            }
        },
        lastExportedSrtFile = episodeState.lastExportedSrtFile,
        lastCoverPosterFile = episodeState.lastCoverPosterFile,
        lastJianyingZipFile = episodeState.lastJianyingZipFile,
        onGenerateBuiltInBgm = onGenerateBuiltInBgm,
        onStatusMessage = { msg -> session.statusBanner = msg },
        onExportSrt = { epId ->
            if (!session.isExportingSrt) {
                scope.launch {
                    session.isExportingSrt = true
                    session.statusBanner = "正在导出 SRT 字幕文件..."
                    try {
                        val res = onExportEpisodeSrt(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file ->
                                if (selectedEpisodeId == epId) {
                                    episodeState.lastExportedSrtFile = file
                                }
                                "SRT 字幕已导出：${file.name}"
                            },
                            onFailure = { "SRT 导出失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "SRT 导出失败：${e.message}"
                    } finally {
                        session.isExportingSrt = false
                    }
                }
            }
        },
        onExportJianying = { epId ->
            if (!session.isExportingJianying) {
                scope.launch {
                    session.isExportingJianying = true
                    session.statusBanner = "正在导出剪映草稿包..."
                    try {
                        val res = onExportJianyingDraft(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { "剪映草稿包已导出：$it" },
                            onFailure = { "草稿导出失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "草稿导出失败：${e.message}"
                    } finally {
                        session.isExportingJianying = false
                    }
                }
            }
        },
        onPublish = { epId ->
            if (!session.isPublishing) {
                scope.launch {
                    session.isPublishing = true
                    try {
                        val res = onPublishToTheater(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { "已发布到「黄果剧场」，现在即可全屏刷剧观看！" },
                            onFailure = { "发布失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "发布失败：${e.message}"
                    } finally {
                        session.isPublishing = false
                    }
                }
            }
        },
        onGenerateCoverPoster = { epId ->
            if (!session.isGeneratingCover) {
                scope.launch {
                    session.isGeneratingCover = true
                    session.statusBanner = "正在生成 9:16 封面海报..."
                    try {
                        val res = onGenerateCoverPoster(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file ->
                                if (selectedEpisodeId == epId) {
                                    episodeState.lastCoverPosterFile = file
                                }
                                "9:16 封面海报已生成：${file.absolutePath}"
                            },
                            onFailure = { "封面海报生成失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "封面海报生成失败：${e.message}"
                    } finally {
                        session.isGeneratingCover = false
                    }
                }
            }
        },
        onUpdateSubtitleStyle = { epId, styleId ->
            scope.launch {
                try {
                    onUpdateEpisodeSubtitleStyle(epId, styleId)
                    session.statusBanner = "字幕模板已切换：${SubtitleStylePreset.fromId(styleId).label}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "切换字幕模板失败：${e.message}"
                }
            }
        },
        onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath,
        onLoadEpisodeBgmPath = onLoadEpisodeBgmPath,
        onExportJianyingZip = { epId, bgmFile ->
            if (!session.isExportingZip) {
                scope.launch {
                    session.isExportingZip = true
                    session.statusBanner = "正在打包剪映草稿 ZIP..."
                    try {
                        val res = onExportJianyingZip(epId, bgmFile)
                        session.statusBanner = res.fold(
                            onSuccess = { file ->
                                if (selectedEpisodeId == epId) {
                                    episodeState.lastJianyingZipFile = file
                                }
                                "剪映草稿 ZIP 已打包：${file.name}"
                            },
                            onFailure = { "剪映草稿 ZIP 打包失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "剪映草稿 ZIP 打包失败：${e.message}"
                    } finally {
                        session.isExportingZip = false
                    }
                }
            }
        },
        onUpdateShotTimeline = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
            scope.launch {
                try {
                    onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                    val offsetStr = if (audioOffsetMs >= 0L) "+${audioOffsetMs}ms" else "${audioOffsetMs}ms"
                    session.statusBanner = "已更新分镜时间轴：入点 ${trimStartMs}ms · 口型偏移 $offsetStr"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "更新时间轴失败：${e.message}"
                }
            }
        },
        onReorderShots = { epId, fromIndex, toIndex ->
            val epShots = allShots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
            if (!session.isReorderingShots && fromIndex in epShots.indices && toIndex in epShots.indices && fromIndex != toIndex) {
                val movingShotId = epShots[fromIndex].id
                val moveUp = toIndex < fromIndex
                val steps = kotlin.math.abs(toIndex - fromIndex)
                scope.launch {
                    session.isReorderingShots = true
                    try {
                        var movedAny = false
                        repeat(steps) {
                            if (onReorderShot(epId, movingShotId, moveUp)) {
                                movedAny = true
                            }
                        }
                        if (movedAny) {
                            session.statusBanner = if (moveUp) "已在时间轴上移分镜顺序" else "已在时间轴下移分镜顺序"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "调整分镜顺序失败：${e.message}"
                    } finally {
                        session.isReorderingShots = false
                    }
                }
            }
        },
        isExportingPortableZip = session.isExportingPortableZip,
        lastPortableZipFile = session.lastPortableZipFile,
        onExportPortableZip = {
            val exporter = onExportPortableZip
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入跨设备工程包导出服务"
            } else if (!session.isExportingPortableZip) {
                scope.launch {
                    session.isExportingPortableZip = true
                    session.statusBanner = "正在打包跨设备工程包 (.zip)..."
                    try {
                        val res = exporter(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { zipFile ->
                                session.lastPortableZipFile = zipFile
                                "跨设备工程包已导出：${zipFile.name}"
                            },
                            onFailure = { err -> "导出跨设备工程包失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出跨设备工程包失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingPortableZip = false
                    }
                }
            }
        },
        isExportingBackup = session.isExportingBackup,
        lastProjectBackup = session.lastProjectBackup,
        onExportProjectBackup = {
            val exporter = onExportProjectBackup
            if (exporter == null) {
                session.statusBanner = "未配置项目工程备份导出服务"
            } else if (!session.isExportingBackup) {
                scope.launch {
                    session.isExportingBackup = true
                    session.statusBanner = "正在导出项目工程备份 (.json)..."
                    try {
                        val res = exporter(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { summary ->
                                session.lastProjectBackup = summary
                                "项目工程备份已导出：${summary.filePath}（${summary.episodeCount}集 · ${summary.characterCount}角色 · ${summary.sceneCount}场景 · ${summary.shotCount}镜）"
                            },
                            onFailure = { "项目工程备份导出失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "项目工程备份导出失败：${e.message}"
                    } finally {
                        session.isExportingBackup = false
                    }
                }
            }
        },
        isInspectingQa = session.isInspectingQa,
        qaReport = session.qaReportsByEpisode[selectedEpisodeId],
        onInspectQa = { epId ->
            if (!session.isInspectingQa) {
                scope.launch {
                    session.isInspectingQa = true
                    session.statusBanner = "正在执行成片发布前质检验收..."
                    try {
                        val res = onInspectExportedEpisode(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { report ->
                                session.qaReportsByEpisode = session.qaReportsByEpisode + (epId to report)
                                report.summary
                            },
                            onFailure = { "成片质检失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "成片质检失败：${e.message}"
                    } finally {
                        session.isInspectingQa = false
                    }
                }
            }
        },
        isInspectingSync = session.isInspectingSync,
        isCalibratingDurations = session.isCalibratingDurations,
        syncIssues = session.syncIssuesByEpisode[selectedEpisodeId],
        onInspectAudioVideoSync = { epId ->
            val inspector = onInspectAudioVideoSync
            if (inspector == null) {
                session.statusBanner = "当前环境暂未接入音画时长自检服务"
            } else if (!session.isInspectingSync) {
                scope.launch {
                    session.isInspectingSync = true
                    session.statusBanner = "正在执行本集音画时长自检..."
                    try {
                        val issues = inspector(epId)
                        session.syncIssuesByEpisode = session.syncIssuesByEpisode + (epId to issues)
                        session.statusBanner = if (issues.isEmpty()) {
                            "音画时长自检通过，暂无偏差分镜"
                        } else {
                            "发现 ${issues.size} 个分镜存在音画时长偏差，可一键校准"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "音画时长自检失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isInspectingSync = false
                    }
                }
            }
        },
        onCalibrateShotDurations = { epId ->
            val calibrator = onCalibrateShotDurations
            if (calibrator == null) {
                session.statusBanner = "当前环境暂未接入一键校准时长服务"
            } else if (!session.isCalibratingDurations) {
                scope.launch {
                    session.isCalibratingDurations = true
                    session.statusBanner = "正在按配音时长校准分镜..."
                    try {
                        val res = calibrator(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { count ->
                                session.syncIssuesByEpisode = session.syncIssuesByEpisode + (epId to emptyList())
                                "已校准 $count 个分镜时长！"
                            },
                            onFailure = { err -> "校准分镜时长失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "校准分镜时长失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isCalibratingDurations = false
                    }
                }
            }
        },
        isExportingAudiobook = session.isExportingAudiobook,
        onExportAudiobook = { epId ->
            val exporter = onExportAudiobook
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入有声剧导出服务"
            } else if (!session.isExportingAudiobook) {
                scope.launch {
                    session.isExportingAudiobook = true
                    session.statusBanner = "正在导出有声剧 (.wav + .lrc)..."
                    try {
                        val res = exporter(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { (wavFile, lrcFile) ->
                                "有声剧已导出：${wavFile.name} + ${lrcFile.name}"
                            },
                            onFailure = { err -> "导出有声剧失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出有声剧失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingAudiobook = false
                    }
                }
            }
        },
        isExportingWebVtt = session.isExportingWebVtt,
        onExportWebVtt = { epId ->
            val exporter = onExportWebVtt
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入 WebVTT 导出服务"
            } else if (!session.isExportingWebVtt) {
                scope.launch {
                    session.isExportingWebVtt = true
                    session.statusBanner = "正在导出 WebVTT (.vtt)..."
                    try {
                        val res = exporter(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "WebVTT 字幕已导出：${file.name}" },
                            onFailure = { err -> "导出 WebVTT 失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出 WebVTT 失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingWebVtt = false
                    }
                }
            }
        },
        isImportingEditedSrt = session.isImportingEditedSrt,
        onImportEditedSrt = { epId, srtContent ->
            val importer = onImportEditedSrt
            if (importer == null) {
                session.statusBanner = "当前环境暂未接入精修 SRT 导入服务"
            } else if (!session.isImportingEditedSrt) {
                scope.launch {
                    session.isImportingEditedSrt = true
                    session.statusBanner = "正在回填精修 SRT 字幕..."
                    try {
                        val res = importer(epId, srtContent)
                        session.statusBanner = res.fold(
                            onSuccess = { count -> "已导入精修 SRT，回填更新 $count 个分镜字幕！" },
                            onFailure = { err -> "导入精修 SRT 失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导入精修 SRT 失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isImportingEditedSrt = false
                    }
                }
            }
        },
        isExportingStoryboardHtml = session.isExportingStoryboardHtml,
        onExportStoryboardHtml = { epId ->
            val exporter = onExportStoryboardHtml
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入图文导演表导出服务"
            } else if (!session.isExportingStoryboardHtml) {
                scope.launch {
                    session.isExportingStoryboardHtml = true
                    session.statusBanner = "正在导出图文导演表 (.html)..."
                    try {
                        val res = exporter(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "图文导演表已导出：${file.name}" },
                            onFailure = { err -> "导出图文导演表失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出图文导演表失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingStoryboardHtml = false
                    }
                }
            }
        },
        isExportingMultiJianying = session.isExportingMultiJianying,
        onExportMultiChapterJianying = { episodeIds ->
            val exporter = onExportMultiChapterJianying
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入多章剪映草稿导出服务"
            } else if (episodeIds.isEmpty()) {
                session.statusBanner = "请先选择至少一个章节"
            } else if (!session.isExportingMultiJianying) {
                scope.launch {
                    session.isExportingMultiJianying = true
                    session.statusBanner = "正在打包 ${episodeIds.size} 章剪映草稿 (.zip)..."
                    try {
                        val res = exporter(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "多章剪映草稿已导出：${file.name}" },
                            onFailure = { err -> "导出多章剪映草稿失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出多章剪映草稿失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingMultiJianying = false
                    }
                }
            }
        },
        isGeneratingCustomCover = session.isGeneratingCustomCover,
        onGenerateCustomLongFilmCover = { customTitle, customSubtitle, badgeText ->
            val generator = onGenerateCustomLongFilmCover
            if (generator == null) {
                session.statusBanner = "当前环境暂未接入合集横屏封面生成服务"
            } else if (!session.isGeneratingCustomCover) {
                scope.launch {
                    session.isGeneratingCustomCover = true
                    session.statusBanner = "正在生成合集横屏封面..."
                    try {
                        val res = generator(project.id, customTitle, customSubtitle, badgeText)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "合集横屏封面已生成：${file.name}" },
                            onFailure = { err -> "生成合集横屏封面失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生成合集横屏封面失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isGeneratingCustomCover = false
                    }
                }
            }
        },
        isBuildingPublishKit = session.isBuildingPublishKit,
        onBuildPublishMetadataKit = { episodeIds ->
            val builder = onBuildPublishMetadataKit
            if (builder == null) {
                session.statusBanner = "当前环境暂未接入发布物料包生成服务"
            } else if (episodeIds.isEmpty()) {
                session.statusBanner = "请先选择至少一个章节"
            } else if (!session.isBuildingPublishKit) {
                scope.launch {
                    session.isBuildingPublishKit = true
                    session.statusBanner = "正在生成发布物料包..."
                    try {
                        val res = builder(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { kitText ->
                                val trimmed = kitText.trim()
                                if (trimmed.isNotBlank()) {
                                    clipboardManager.setText(AnnotatedString(trimmed))
                                    "已复制发布物料包到剪贴板（${trimmed.length} 字）"
                                } else {
                                    "未能生成有效的发布物料包"
                                }
                            },
                            onFailure = { err -> "生成发布物料包失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生成发布物料包失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBuildingPublishKit = false
                    }
                }
            }
        },
        onAddQuickReviewNote = wave2Actions.onAddShotReviewNote?.let { addReviewNote ->
            { shotId, tag, comment ->
                if (selectedEpisodeId.isNotBlank()) {
                    scope.launch {
                        try {
                            val created = addReviewNote(project.id, selectedEpisodeId, shotId, tag, comment)
                            episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                            session.statusBanner = "已添加审片批注（${tag.label}）"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                        }
                    }
                }
            }
        },
        onOpenTheater = onOpenTheater
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptAndAiSplitTab(
    project: DramaProject,
    episodes: List<Episode>,
    selectedEpisodeId: String = episodes.firstOrNull()?.id.orEmpty(),
    isGenerating: Boolean,
    isImportingNovel: Boolean,
    isImportingNovelFile: Boolean = false,
    isAdaptingFaithfully: Boolean = false,
    isBatchAdaptingFaithfully: Boolean = false,
    isContinuingNext: Boolean,
    onAdaptChapterFaithfully: (episodeId: String, targetShotCount: Int) -> Unit = { _, _ -> },
    onBatchAdaptChaptersFaithfully: (targetShotCount: Int) -> Unit = {},
    onImportNovelFile: (File) -> Unit = {},
    onUpdateProjectSettings: (aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit = { _, _, _ -> },
    onStatusMessage: (String) -> Unit = {},
    onApplyLiveActionPreset: () -> Unit,
    onContinueNext: () -> Unit,
    onGenerate: (String, Int, Int) -> Unit,
    onImportNovelSplit: (novelText: String, episodeCount: Int) -> Unit,
    bookRemainingCost: ProductionCostEstimate? = null,
    projectActualCostCny: Double? = null,
    longFormReadinessItems: List<PreflightCheckItem> = emptyList(),
    isUpdatingNovelSource: Boolean = false,
    onUpdateEpisodeNovelSource: (episodeId: String, title: String, sourceNovelText: String) -> Unit = { _, _, _ -> },
    isSplittingEpisode: Boolean = false,
    isMergingEpisodeWithNext: Boolean = false,
    onSplitEpisodeInHalf: (episodeId: String) -> Unit = {},
    onMergeEpisodeWithNext: (episodeId: String) -> Unit = {},
    onEnqueueAutoProduceProject: (maxBudgetCny: Double) -> Unit = {},
    onPreviewNarratorVoice: (sampleText: String, voiceId: String) -> Unit = { _, _ -> },
    isAnalyzingFidelity: Boolean = false,
    fidelityReport: NovelFidelityReport? = null,
    onAnalyzeNovelFidelity: (episodeId: String) -> Unit = {},
    isUpdatingStoryMemory: Boolean = false,
    onUpdateEpisodeStoryMemory: (episodeId: String, summary: String) -> Unit = { _, _ -> },
    isBatchDeletingEpisodes: Boolean = false,
    onBatchDeleteEpisodes: (episodeIds: List<String>) -> Unit = {},
    projectGlossary: ProjectGlossaryConfig? = null,
    isSavingGlossary: Boolean = false,
    onSaveProjectGlossary: (ProjectGlossaryConfig) -> Unit = {},
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    isImportingAudioFirst: Boolean = false,
    onImportAudioFirstChapter: suspend (title: String, audioFile: File?, subtitleText: String?, subtitleFormat: String?) -> Result<Episode> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置有声书自动切镜")) },
    styleControls: ProjectStyleControls = ProjectStyleControls(),
    isSavingStyleControls: Boolean = false,
    onSaveStyleControls: (moodboardLocalPath: String, moodboardUrl: String, globalSeed: Long?) -> Unit = { _, _, _ -> },
    onJumpToStoryboard: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var premise by remember(project.id) { mutableStateOf(project.logline) }
    var isNovelMode by remember(project.id) { mutableStateOf(false) }
    var showNovelSplitPanel by remember(project.id) { mutableStateOf(false) }
    var longNovelText by remember(project.id) { mutableStateOf("") }
    var splitEpisodeCount by remember(project.id) { mutableIntStateOf(3) }
    var epCount by remember { mutableIntStateOf(2) }
    var shotsPerEp by remember { mutableIntStateOf(4) }
    var isCopyingNovelFile by remember(project.id) { mutableStateOf(false) }
    var faithfulTargetShots by remember(project.id) { mutableIntStateOf(8) }
    var maxBudgetCny by remember(project.id) { mutableStateOf(0.0) }
    val activeAspectRatio = VideoAspectRatio.fromRatio(project.aspectRatio)
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId } ?: episodes.firstOrNull()
    var isEditingNovelSource by remember(currentEp?.id) { mutableStateOf(false) }
    var editChapterTitle by remember(currentEp?.id, currentEp?.title) { mutableStateOf(currentEp?.title.orEmpty()) }
    var editChapterNovelText by remember(currentEp?.id, currentEp?.sourceNovelText) {
        mutableStateOf(currentEp?.sourceNovelText.orEmpty())
    }
    var showStoryMemoryEditor by remember(currentEp?.id) { mutableStateOf(false) }
    var storyMemoryDraft by remember(currentEp?.id, currentEp?.storyMemorySummary) {
        mutableStateOf(currentEp?.storyMemorySummary.orEmpty())
    }
    var showBatchManageEpisodes by remember(project.id) { mutableStateOf(false) }
    var selectedDeleteEpIds by remember(project.id, episodes) { mutableStateOf<Set<String>>(emptySet()) }
    var showGlossaryCard by remember(project.id) { mutableStateOf(false) }
    var showStyleControlsCard by remember(project.id) { mutableStateOf(false) }
    var moodboardUrlDraft by remember(project.id, styleControls.moodboardUrl) { mutableStateOf(styleControls.moodboardUrl) }
    var moodboardLocalPathDraft by remember(project.id, styleControls.moodboardLocalPath) { mutableStateOf(styleControls.moodboardLocalPath) }
    var globalSeedDraft by remember(project.id, styleControls.globalSeed) { mutableStateOf(styleControls.globalSeed?.toString().orEmpty()) }
    var showAudioFirstPanel by remember(project.id) { mutableStateOf(false) }
    var audioFirstTitle by remember(project.id) { mutableStateOf("") }
    var audioFirstSubtitleText by remember(project.id) { mutableStateOf("") }
    var audioFirstFile by remember(project.id) { mutableStateOf<File?>(null) }
    var audioFirstFileName by remember(project.id) { mutableStateOf("") }
    var isCopyingAudioFirst by remember(project.id) { mutableStateOf(false) }
    var pronunciationDraft by remember(project.id, projectGlossary) {
        mutableStateOf(
            projectGlossary?.pronunciationMap?.entries
                ?.joinToString("\n") { "${it.key}=${it.value}" }
                .orEmpty()
        )
    }
    var negativePromptDraft by remember(project.id, projectGlossary) {
        mutableStateOf(projectGlossary?.customNegativePrompt.orEmpty())
    }
    var introVideoPathDraft by remember(project.id, projectGlossary) {
        mutableStateOf(projectGlossary?.introVideoPath.orEmpty())
    }
    var outroVideoPathDraft by remember(project.id, projectGlossary) {
        mutableStateOf(projectGlossary?.outroVideoPath.orEmpty())
    }
    val exportedEpisodeCount = episodes.count { it.exportedVideoPath.isNotBlank() }
    val bookProgress = if (episodes.isNotEmpty()) {
        (exportedEpisodeCount.toFloat() / episodes.size.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val novelFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || isCopyingNovelFile || isImportingNovelFile) return@rememberLauncherForActivityResult
        scope.launch {
            isCopyingNovelFile = true
            var tempFile: File? = null
            var handedOffToImporter = false
            try {
                val copied = withContext(Dispatchers.IO) {
                    val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
                    val pathHint = uri.lastPathSegment.orEmpty().lowercase(Locale.US)
                    val ext = if (mime.contains("epub") || pathHint.endsWith(".epub")) "epub" else "txt"
                    val dest = File(context.cacheDir, "novel_import_${System.currentTimeMillis()}.$ext")
                    tempFile = dest
                    val ok = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        } != null
                    }.getOrDefault(false)
                    if (ok && dest.exists() && dest.length() > 0L) dest else null
                }
                if (copied != null) {
                    handedOffToImporter = true
                    onImportNovelFile(copied)
                } else {
                    onStatusMessage("导入失败：无法读取所选小说文件")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onStatusMessage("读取小说文件异常：${e.message ?: "未知错误"}")
            } finally {
                if (!handedOffToImporter) {
                    runCatching { tempFile?.delete() }
                }
                isCopyingNovelFile = false
            }
        }
    }

    val audioFirstPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null || isCopyingAudioFirst) return@rememberLauncherForActivityResult
        scope.launch {
            isCopyingAudioFirst = true
            try {
                val picked = withContext(Dispatchers.IO) {
                    val displayName = runCatching {
                        context.contentResolver.query(
                            uri,
                            arrayOf(OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                        }
                    }.getOrNull()?.trim().orEmpty()
                    val ext = resolveBgmExtension(displayName, context.contentResolver.getType(uri))
                    val dest = File(context.cacheDir, "audio_first_${System.currentTimeMillis()}.$ext")
                    val ok = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        } != null
                    }.getOrDefault(false)
                    if (ok && dest.exists() && dest.length() > 0L) {
                        dest to displayName.ifBlank { dest.name }
                    } else {
                        runCatching { dest.delete() }
                        null
                    }
                }
                if (picked != null) {
                    audioFirstFile = picked.first
                    audioFirstFileName = picked.second
                    onStatusMessage("已选择音频文件：${picked.second}")
                } else {
                    onStatusMessage("读取本地音频文件失败")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onStatusMessage("读取本地音频异常：${e.message ?: "未知错误"}")
            } finally {
                isCopyingAudioFirst = false
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "book_production_progress") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "全书进度：共 ${episodes.size} 章 · 已成片 $exportedEpisodeCount 章",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${(bookProgress * 100).toInt()}%",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                LinearProgressIndicator(
                    progress = { bookProgress },
                    color = HuangguoColors.MangoGold,
                    trackColor = HuangguoColors.SurfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(99.dp))
                )
                if (episodeProgressById.isNotEmpty()) {
                    val aggTotalShots = episodeProgressById.values.sumOf { it.totalShots }
                    val aggCompletedShots = episodeProgressById.values.sumOf { it.completedShots }
                    val aggFailedShots = episodeProgressById.values.sumOf { it.failedShots }
                    if (aggTotalShots > 0) {
                        val failPart = if (aggFailedShots > 0) " · 失败 $aggFailedShots" else ""
                        Text(
                            text = "全书分镜聚合：已完成 $aggCompletedShots / $aggTotalShots 镜$failPart",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        if (bookRemainingCost != null || projectActualCostCny != null || longFormReadinessItems.isNotEmpty()) {
            item(key = "book_budget_and_readiness") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (projectActualCostCny != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "本项目实际已花费（账本）",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = formatProductionCostCny(projectActualCostCny),
                                color = HuangguoColors.EmeraldDone,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (bookRemainingCost != null) {
                        val formattedCost = formatProductionCostCny(bookRemainingCost.estimatedCostCny)
                        val formattedDuration = formatEstimatedDuration(bookRemainingCost.estimatedDurationSeconds)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "全书剩余预估：剩 ${bookRemainingCost.episodeCount} 章 · ${bookRemainingCost.pendingVideoShots} 镜",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "预计 $formattedCost · 耗时 $formattedDuration",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (longFormReadinessItems.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            longFormReadinessItems.forEach { checkItem ->
                                val (dotColor, bgColor, textColor) = when (checkItem.status) {
                                    PreflightStatus.READY -> Triple(
                                        HuangguoColors.EmeraldDone,
                                        HuangguoColors.SuccessSoftBg,
                                        HuangguoColors.EmeraldDone
                                    )
                                    PreflightStatus.LOCAL_FALLBACK,
                                    PreflightStatus.WARN -> Triple(
                                        HuangguoColors.FlameOrange,
                                        HuangguoColors.WarningSoftBg,
                                        HuangguoColors.WarningInk
                                    )
                                    PreflightStatus.ERROR -> Triple(
                                        HuangguoColors.CrimsonHot,
                                        HuangguoColors.ErrorSoftBg,
                                        HuangguoColors.ErrorInk
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(99.dp))
                                        .background(bgColor)
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Text(
                                        text = checkItem.stage,
                                        color = textColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "novel_import_and_settings") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "整本小说导入 (.txt / .epub)",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "自动识别章节结构，保留原著文本用于对照出片",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (isImportingNovelFile || isCopyingNovelFile) "导入中..." else "导入小说文件",
                        selected = true,
                        enabled = !isImportingNovelFile && !isCopyingNovelFile && !isImportingNovel
                    ) {
                        novelFileLauncher.launch(arrayOf("text/plain", "application/epub+zip", "*/*"))
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "全书画幅",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    VideoAspectRatio.entries.forEach { ratio ->
                        ChipButton(
                            label = ratio.displayName,
                            selected = activeAspectRatio == ratio
                        ) {
                            onUpdateProjectSettings(ratio.ratio, project.narratorVoiceId, project.storyBibleNotes)
                            onStatusMessage("已切换全书画幅：${ratio.displayName}")
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "旁白音色",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    NARRATOR_VOICE_PRESETS.forEach { (voiceId, label) ->
                        ChipButton(
                            label = label,
                            selected = project.narratorVoiceId == voiceId
                        ) {
                            onUpdateProjectSettings(project.aspectRatio, voiceId, project.storyBibleNotes)
                            onStatusMessage("已切换旁白讲述人音色：$label")
                        }
                    }
                    ChipButton(
                        label = "试听旁白",
                        selected = false
                    ) {
                        val rawSample = currentEp?.sourceNovelText
                            ?.trim()
                            ?.split('。', '！', '？', '\n')
                            ?.firstOrNull { it.isNotBlank() }
                            ?.trim()
                            ?.take(60)
                            .orEmpty()
                            .ifBlank {
                                currentEp?.synopsis?.trim().orEmpty()
                                    .ifBlank { project.logline.trim() }
                                    .ifBlank { "夜幕低垂，属于这段故事的序章就此拉开。" }
                            }
                        onPreviewNarratorVoice(rawSample, project.narratorVoiceId)
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "原著忠实拆镜",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    listOf(8, 12, 20).forEach { targetCount ->
                        ChipButton(
                            label = "${targetCount}镜",
                            selected = faithfulTargetShots == targetCount,
                            enabled = !isAdaptingFaithfully && !isBatchAdaptingFaithfully
                        ) {
                            faithfulTargetShots = targetCount
                        }
                    }
                    ChipButton(
                        label = if (isAdaptingFaithfully) "忠实拆解中..." else "按原著忠实拆解本章",
                        selected = true,
                        enabled = currentEp != null && !isAdaptingFaithfully && !isBatchAdaptingFaithfully && !isGenerating && !isImportingNovel && !isImportingNovelFile
                    ) {
                        currentEp?.let { ep ->
                            onAdaptChapterFaithfully(ep.id, faithfulTargetShots)
                        }
                    }
                    OutlinedButton(
                        onClick = { onBatchAdaptChaptersFaithfully(faithfulTargetShots) },
                        enabled = episodes.isNotEmpty() && !isBatchAdaptingFaithfully && !isAdaptingFaithfully && !isGenerating && !isImportingNovel && !isImportingNovelFile,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (episodes.isNotEmpty() && !isBatchAdaptingFaithfully && !isAdaptingFaithfully) {
                                HuangguoColors.MangoGold
                            } else {
                                HuangguoColors.BorderSubtle
                            }
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color.White,
                            contentColor = HuangguoColors.MangoGold,
                            disabledContainerColor = HuangguoColors.SurfaceElevated,
                            disabledContentColor = HuangguoColors.TextMuted
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            text = if (isBatchAdaptingFaithfully) "批量拆解中..." else "批量拆解未拆章节",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    ChipButton(
                        label = "后台多章连制",
                        selected = false,
                        enabled = episodes.isNotEmpty()
                    ) {
                        onEnqueueAutoProduceProject(maxBudgetCny)
                    }
                    Text(
                        text = "预算熔断",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    listOf(
                        "不限" to 0.0,
                        "¥20" to 20.0,
                        "¥50" to 50.0,
                        "¥100" to 100.0
                    ).forEach { (budgetLabel, budgetValue) ->
                        ChipButton(
                            label = budgetLabel,
                            selected = maxBudgetCny == budgetValue
                        ) {
                            maxBudgetCny = budgetValue
                        }
                    }
                }
            }
        }

        item(key = "audio_first_chapter_split_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(
                        1.dp,
                        if (showAudioFirstPanel) HuangguoColors.MangoGold.copy(alpha = 0.55f) else HuangguoColors.BorderSubtle,
                        RoundedCornerShape(16.dp)
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAudioFirstPanel = !showAudioFirstPanel },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "有声书自动切镜 (Audio-First)",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "选取音频或粘贴 SRT/LRC 字幕，自动按停顿与节奏切镜建章",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (showAudioFirstPanel) "收起" else "展开",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (showAudioFirstPanel) {
                    OutlinedTextField(
                        value = audioFirstTitle,
                        onValueChange = { audioFirstTitle = it },
                        label = { Text("章节标题（可选）") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChipButton(
                            label = if (isCopyingAudioFirst) "读取音频中..." else "选取本地音频",
                            selected = audioFirstFile != null,
                            enabled = !isCopyingAudioFirst && !isImportingAudioFirst
                        ) {
                            audioFirstPicker.launch("audio/*")
                        }
                        Text(
                            text = if (audioFirstFileName.isNotBlank()) "已选：$audioFirstFileName" else "未选择音频（可仅粘贴字幕）",
                            color = if (audioFirstFileName.isNotBlank()) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (audioFirstFile != null) {
                            Text(
                                text = "清除",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.clickable {
                                    audioFirstFile = null
                                    audioFirstFileName = ""
                                }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = audioFirstSubtitleText,
                        onValueChange = { audioFirstSubtitleText = it },
                        label = { Text("SRT/LRC 字幕粘贴（可选，留空按 WAV 静音能量自动切镜）") },
                        minLines = 3,
                        maxLines = 6,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    MangoGradientButton(
                        text = if (isImportingAudioFirst) "切镜建章中..." else "开始切镜建章",
                        enabled = !isImportingAudioFirst && !isCopyingAudioFirst && (audioFirstFile != null || audioFirstSubtitleText.isNotBlank()),
                        onClick = {
                            scope.launch {
                                val res = onImportAudioFirstChapter(
                                    audioFirstTitle.trim(),
                                    audioFirstFile,
                                    audioFirstSubtitleText.ifBlank { null },
                                    null
                                )
                                if (res.isSuccess) {
                                    showAudioFirstPanel = false
                                    audioFirstTitle = ""
                                    audioFirstSubtitleText = ""
                                    audioFirstFile = null
                                    audioFirstFileName = ""
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (currentEp != null) {
            item(key = "chapter_novel_source_card_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "本章原著对照",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${currentEp.title} · ${currentEp.sourceNovelText.length}字",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ChipButton(
                            label = if (isEditingNovelSource) "收起编辑" else "编辑原著",
                            selected = isEditingNovelSource,
                            enabled = !isUpdatingNovelSource
                        ) {
                            if (isEditingNovelSource) {
                                isEditingNovelSource = false
                            } else {
                                editChapterTitle = currentEp.title
                                editChapterNovelText = currentEp.sourceNovelText
                                isEditingNovelSource = true
                            }
                        }
                    }
                    if (isEditingNovelSource) {
                        OutlinedTextField(
                            value = editChapterTitle,
                            onValueChange = { editChapterTitle = it },
                            label = { Text("章节标题") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = editChapterNovelText,
                            onValueChange = { editChapterNovelText = it },
                            label = { Text("本章原著正文") },
                            minLines = 3,
                            maxLines = 6,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                enabled = !isUpdatingNovelSource,
                                onClick = {
                                    editChapterTitle = currentEp.title
                                    editChapterNovelText = currentEp.sourceNovelText
                                    isEditingNovelSource = false
                                }
                            ) {
                                Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            ChipButton(
                                label = if (isUpdatingNovelSource) "保存中..." else "保存原著",
                                selected = true,
                                enabled = !isUpdatingNovelSource && editChapterTitle.isNotBlank()
                            ) {
                                val nextTitle = editChapterTitle.trim()
                                val nextNovelText = editChapterNovelText
                                isEditingNovelSource = false
                                onUpdateEpisodeNovelSource(currentEp.id, nextTitle, nextNovelText)
                            }
                        }
                    } else {
                        Text(
                            text = currentEp.sourceNovelText.ifBlank { "暂未录入本章原著正文，点击「编辑原著」补充或校对" },
                            color = if (currentEp.sourceNovelText.isNotBlank()) HuangguoColors.TextSecondary else HuangguoColors.TextMuted,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        )
                    }
                    val currentEpIndex = episodes.indexOfFirst { it.id == currentEp.id }
                    val hasNextEpisode = currentEpIndex >= 0 && currentEpIndex < episodes.lastIndex
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = if (isSplittingEpisode) "拆章中..." else "对半拆章",
                            selected = false,
                            enabled = !isSplittingEpisode && !isMergingEpisodeWithNext && !isUpdatingNovelSource
                        ) {
                            onSplitEpisodeInHalf(currentEp.id)
                        }
                        ChipButton(
                            label = if (isMergingEpisodeWithNext) "合并中..." else "与下章合并",
                            selected = false,
                            enabled = hasNextEpisode && !isMergingEpisodeWithNext && !isSplittingEpisode && !isUpdatingNovelSource
                        ) {
                            onMergeEpisodeWithNext(currentEp.id)
                        }
                        ChipButton(
                            label = if (isAnalyzingFidelity) "核对中..." else "原著忠实度核对",
                            selected = fidelityReport != null,
                            enabled = !isAnalyzingFidelity
                        ) {
                            onAnalyzeNovelFidelity(currentEp.id)
                        }
                        ChipButton(
                            label = if (showStoryMemoryEditor) "收起跨章记忆" else "跨章连贯记忆",
                            selected = showStoryMemoryEditor || currentEp.storyMemorySummary.isNotBlank()
                        ) {
                            if (!showStoryMemoryEditor) {
                                storyMemoryDraft = currentEp.storyMemorySummary
                            }
                            showStoryMemoryEditor = !showStoryMemoryEditor
                        }
                    }
                    if (fidelityReport != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "原著忠实度：对白覆盖率 ${fidelityReport.dialogueCoveragePercent}%",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "总时长 ${fidelityReport.estimatedTotalDurationSec}s · ${fidelityReport.shotCount}镜",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            if (fidelityReport.missingCharacterNames.isNotEmpty()) {
                                Text(
                                    text = "漏绑角色：${fidelityReport.missingCharacterNames.joinToString("、")}",
                                    color = HuangguoColors.WarningInk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Text(
                                    text = "角色绑定完整，无漏绑人物",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 11.sp
                                )
                            }
                            if (fidelityReport.summary.isNotBlank()) {
                                Text(
                                    text = fidelityReport.summary,
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 11.sp
                                )
                            }
                            fidelityReport.suggestions.forEach { tip ->
                                Text(
                                    text = "• $tip",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                    if (showStoryMemoryEditor) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "跨章连贯记忆摘要（用于下一章续写与人物状态承接）",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            OutlinedTextField(
                                value = storyMemoryDraft,
                                onValueChange = { storyMemoryDraft = it },
                                label = { Text("本章核心剧情与人物状态记忆") },
                                minLines = 2,
                                maxLines = 5,
                                colors = studioFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                ChipButton(
                                    label = if (isUpdatingStoryMemory) "保存记忆中..." else "保存跨章记忆",
                                    selected = true,
                                    enabled = !isUpdatingStoryMemory
                                ) {
                                    onUpdateEpisodeStoryMemory(currentEp.id, storyMemoryDraft.trim())
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "project_glossary_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showGlossaryCard = !showGlossaryCard },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "读音词典 & 全局负向词",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val ruleCount = projectGlossary?.pronunciationMap?.size ?: 0
                        Text(
                            text = "多音字纠偏（已配 $ruleCount 条）· 全局负向词 · 统一片头片尾",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (showGlossaryCard) "收起配置" else "展开配置",
                        selected = showGlossaryCard
                    ) {
                        showGlossaryCard = !showGlossaryCard
                    }
                }
                if (showGlossaryCard) {
                    OutlinedTextField(
                        value = pronunciationDraft,
                        onValueChange = { pronunciationDraft = it },
                        label = { Text("读音词典（每行 词=读音，如 重楼=崇楼）") },
                        minLines = 2,
                        maxLines = 5,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = negativePromptDraft,
                        onValueChange = { negativePromptDraft = it },
                        label = { Text("全局负向词 (Negative Prompt)") },
                        minLines = 2,
                        maxLines = 4,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = introVideoPathDraft,
                        onValueChange = { introVideoPathDraft = it },
                        label = { Text("统一片头视频路径 (选填)") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = outroVideoPathDraft,
                        onValueChange = { outroVideoPathDraft = it },
                        label = { Text("统一片尾视频路径 (选填)") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        ChipButton(
                            label = if (isSavingGlossary) "保存中..." else "保存词典与负向词",
                            selected = true,
                            enabled = !isSavingGlossary
                        ) {
                            val parsedMap = linkedMapOf<String, String>()
                            pronunciationDraft.lineSequence().forEach { rawLine ->
                                val line = rawLine.trim()
                                val sepIdx = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf('＝')
                                if (sepIdx > 0 && sepIdx < line.lastIndex) {
                                    val key = line.substring(0, sepIdx).trim()
                                    val value = line.substring(sepIdx + 1).trim()
                                    if (key.isNotEmpty() && value.isNotEmpty()) {
                                        parsedMap[key] = value
                                    }
                                }
                            }
                            onSaveProjectGlossary(
                                ProjectGlossaryConfig(
                                    pronunciationMap = parsedMap,
                                    customNegativePrompt = negativePromptDraft.trim(),
                                    introVideoPath = introVideoPathDraft.trim(),
                                    outroVideoPath = outroVideoPathDraft.trim()
                                )
                            )
                        }
                    }
                }
            }
        }

        item(key = "project_style_controls_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showStyleControlsCard = !showStyleControlsCard },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "风格情绪板 & 全局种子",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val seedLabel = styleControls.globalSeed?.toString() ?: "随机"
                        val moodLabel = if (styleControls.moodboardUrl.isNotBlank() || styleControls.moodboardLocalPath.isNotBlank()) "已配置情绪板" else "未配置情绪板"
                        Text(
                            text = "$moodLabel · 全局 Seed：$seedLabel",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (showStyleControlsCard) "收起" else "展开",
                        selected = showStyleControlsCard
                    ) {
                        showStyleControlsCard = !showStyleControlsCard
                    }
                }
                if (showStyleControlsCard) {
                    OutlinedTextField(
                        value = moodboardUrlDraft,
                        onValueChange = { moodboardUrlDraft = it },
                        label = { Text("风格情绪板图片 URL (选填)") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = moodboardLocalPathDraft,
                        onValueChange = { moodboardLocalPathDraft = it },
                        label = { Text("风格情绪板本地路径 (选填)") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = globalSeedDraft,
                        onValueChange = { globalSeedDraft = it },
                        label = { Text("全局数字 Seed（留空表示随机）") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            enabled = !isSavingStyleControls,
                            onClick = {
                                moodboardUrlDraft = ""
                                moodboardLocalPathDraft = ""
                                globalSeedDraft = ""
                            }
                        ) {
                            Text("清空", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        ChipButton(
                            label = if (isSavingStyleControls) "保存中..." else "保存风格锚定",
                            selected = true,
                            enabled = !isSavingStyleControls
                        ) {
                            val trimmedSeed = globalSeedDraft.trim()
                            val parsedSeed = if (trimmedSeed.isEmpty()) {
                                null
                            } else {
                                trimmedSeed.toLongOrNull()
                            }
                            if (trimmedSeed.isNotEmpty() && parsedSeed == null) {
                                onStatusMessage("全局 Seed 必须为纯数字，或留空表示随机")
                            } else {
                                onSaveStyleControls(
                                    moodboardLocalPathDraft.trim(),
                                    moodboardUrlDraft.trim(),
                                    parsedSeed
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "AI 剧本大纲与自动分镜拆解",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "当前画风：${project.visualStyle}",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    ChipButton(
                        label = "切换真人影视画风",
                        selected = project.visualStyle.contains("ARRI"),
                        enabled = !isGenerating && !isContinuingNext
                    ) {
                        onApplyLiveActionPreset()
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(
                        label = "一句话创意",
                        selected = !isNovelMode
                    ) { isNovelMode = false }
                    ChipButton(
                        label = "网文/小说章节拆解",
                        selected = isNovelMode
                    ) { isNovelMode = true }
                    ChipButton(
                        label = "导入长小说拆集",
                        selected = showNovelSplitPanel,
                        enabled = !isImportingNovel
                    ) { showNovelSplitPanel = !showNovelSplitPanel }
                }
                if (showNovelSplitPanel) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = longNovelText,
                            onValueChange = { longNovelText = it },
                            label = { Text("粘贴小说或长剧本正文") },
                            minLines = 4,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("拆分集数：${splitEpisodeCount}集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(2, 3, 5).forEach { count ->
                                    ChipButton(
                                        label = "${count}集",
                                        selected = splitEpisodeCount == count,
                                        enabled = !isImportingNovel
                                    ) { splitEpisodeCount = count }
                                }
                            }
                        }
                        MangoGradientButton(
                            text = if (isImportingNovel) "正在拆分为多集..." else "一键拆分为多集",
                            enabled = !isImportingNovel && longNovelText.isNotBlank(),
                            onClick = { onImportNovelSplit(longNovelText, splitEpisodeCount) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                if (isNovelMode) {
                    Text(
                        text = "网文拆解模式：将自动提取角色库、场景库、黄金 3 秒钩子与卡点断章，建议粘贴章节正文。",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                }
                OutlinedTextField(
                    value = premise,
                    onValueChange = { premise = it },
                    label = {
                        Text(
                            if (isNovelMode) {
                                "粘贴网文/小说章节正文（按原著忠实拆解为 16:9 影视分镜）"
                            } else {
                                "输入故事核心爽点 / 反转设定"
                            }
                        )
                    },
                    minLines = if (isNovelMode) 6 else 3,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("生成集数：$epCount 集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 4).forEach { n ->
                            ChipButton(label = "${n}集", selected = epCount == n) { epCount = n }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("每集分镜：$shotsPerEp 镜", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(3, 4, 5, 6).forEach { n ->
                            ChipButton(label = "${n}镜", selected = shotsPerEp == n) { shotsPerEp = n }
                        }
                    }
                }
                MangoGradientButton(
                    text = if (isGenerating) "正在生成分镜..." else "AI 一键拆解剧本与分镜",
                    enabled = !isGenerating,
                    onClick = {
                        onGenerate(premise, epCount, shotsPerEp)
                    },
                    icon = {
                        Icon(
                            imageVector = HuangguoIcons.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "已生成剧集 (${episodes.size})",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChipButton(
                        label = if (showBatchManageEpisodes) "收起批量管理" else "批量管理章节",
                        selected = showBatchManageEpisodes,
                        enabled = episodes.isNotEmpty()
                    ) {
                        showBatchManageEpisodes = !showBatchManageEpisodes
                        if (!showBatchManageEpisodes) selectedDeleteEpIds = emptySet()
                    }
                    ChipButton(
                        label = if (isContinuingNext) "续写中..." else "续写下一集",
                        selected = episodes.isNotEmpty(),
                        enabled = episodes.isNotEmpty() && !isContinuingNext && !isGenerating
                    ) {
                        onContinueNext()
                    }
                }
            }
            if (showBatchManageEpisodes && episodes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "勾选需要删除的章节（已选 ${selectedDeleteEpIds.size}/${episodes.size} 章）",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        episodes.forEach { ep ->
                            val checked = ep.id in selectedDeleteEpIds
                            ChipButton(
                                label = if (checked) "✓ 第${ep.episodeNumber}章 ${ep.title}" else "第${ep.episodeNumber}章 ${ep.title}",
                                selected = checked,
                                enabled = !isBatchDeletingEpisodes
                            ) {
                                selectedDeleteEpIds = if (checked) {
                                    selectedDeleteEpIds - ep.id
                                } else {
                                    selectedDeleteEpIds + ep.id
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        ChipButton(
                            label = if (isBatchDeletingEpisodes) "删除中..." else "批量删除所选章节",
                            selected = selectedDeleteEpIds.isNotEmpty(),
                            enabled = selectedDeleteEpIds.isNotEmpty() && !isBatchDeletingEpisodes
                        ) {
                            val ids = selectedDeleteEpIds.toList()
                            selectedDeleteEpIds = emptySet()
                            onBatchDeleteEpisodes(ids)
                        }
                    }
                }
            }
        }

        items(episodes, key = { it.id }) { ep ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .clickable { onJumpToStoryboard(ep.id) }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = ep.title,
                        color = HuangguoColors.MangoGold,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "去生成分镜 >",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(text = ep.synopsis, color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                if (ep.hookEnding.isNotBlank()) {
                    Text(
                        text = "卡点悬念：${ep.hookEnding}",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterAssetsTab(
    projectId: String,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    busyAssetActions: Set<String>,
    storyBibleNotes: String = "",
    isExtractingStoryBible: Boolean = false,
    onSaveStoryBible: (String) -> Unit = {},
    onExtractStoryBible: () -> Unit = {},
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onSaveScene: (SceneAsset) -> Unit,
    onDeleteScene: (String) -> Unit,
    onGenerateCharacterPortrait: (String) -> Unit,
    onGenerateSceneConceptArt: (String) -> Unit,
    onUpdateCharacterOutfitState: (characterId: String, outfitState: String) -> Unit,
    onBindCharacterVoiceRef: (characterId: String, audioFile: File) -> Unit,
    isBatchGeneratingAssets: Boolean = false,
    isAutoAssigningVoices: Boolean = false,
    onAutoAssignCharacterVoices: () -> Unit = {},
    isMergingCharacters: Boolean = false,
    onMergeCharacters: (sourceCharacterId: String, targetCharacterId: String) -> Unit = { _, _ -> },
    onBatchGenerateCharactersAndScenes: () -> Unit = {},
    onBatchGenerateVisualAssets: () -> Unit = {},
    onBindCharacterRefImage: (characterId: String, imageFile: File) -> Unit = { _, _ -> },
    onBindSceneRefImage: (sceneId: String, imageFile: File) -> Unit = { _, _ -> },
    onAuditionCharacterVoice: (String) -> Unit = {},
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>> = emptyMap(),
    unusedProjectAssets: UnusedProjectAssets? = null,
    isCleaningUnusedAssets: Boolean = false,
    onCleanupUnusedAssets: () -> Unit = {},
    onDeriveSceneVariant: (sceneId: String, variantLabel: String) -> Unit = { _, _ -> },
    turnaroundCharacterIds: Set<String> = emptySet(),
    onGenerateCharacterTurnaround: (characterId: String) -> Unit = {},
    characterVoiceSpeeds: Map<String, Float> = emptyMap(),
    onUpdateCharacterVoiceSpeed: (characterId: String, speed: Float) -> Unit = { _, _ -> },
    onStatusMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var storyBibleDraft by remember(projectId, storyBibleNotes) { mutableStateOf(storyBibleNotes) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showAddSceneDialog by remember { mutableStateOf(false) }
    var editingOutfitCharId by remember { mutableStateOf<String?>(null) }
    var mergingSourceCharId by remember { mutableStateOf<String?>(null) }
    var outfitDraft by remember { mutableStateOf("") }
    var pendingVoiceCharId by remember { mutableStateOf<String?>(null) }
    var isCopyingVoice by remember { mutableStateOf(false) }
    var pendingRefImageTarget by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var isCopyingRefImage by remember { mutableStateOf(false) }

    val refImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = pendingRefImageTarget
        pendingRefImageTarget = null
        if (uri != null && target != null && !isCopyingRefImage) {
            scope.launch {
                isCopyingRefImage = true
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
                        val ext = when {
                            mime.contains("png") -> "png"
                            mime.contains("webp") -> "webp"
                            else -> "jpg"
                        }
                        val prefix = if (target.first) "char_ref" else "scene_ref"
                        val dest = File(context.cacheDir, "${prefix}_${target.second}_${System.currentTimeMillis()}.$ext")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        if (target.first) {
                            onBindCharacterRefImage(target.second, copied)
                        } else {
                            onBindSceneRefImage(target.second, copied)
                        }
                    } else {
                        onStatusMessage("读取相册参考图失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取相册参考图失败：${e.message}")
                } finally {
                    isCopyingRefImage = false
                }
            }
        }
    }

    val voicePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetCharId = pendingVoiceCharId
        pendingVoiceCharId = null
        if (uri != null && targetCharId != null && !isCopyingVoice) {
            scope.launch {
                isCopyingVoice = true
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
                        val ext = when {
                            mime.contains("wav") -> "wav"
                            mime.contains("mp3") || mime.contains("mpeg") -> "mp3"
                            mime.contains("ogg") -> "ogg"
                            else -> "m4a"
                        }
                        val dest = File(context.cacheDir, "voice_ref_${targetCharId}_${System.currentTimeMillis()}.$ext")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        onBindCharacterVoiceRef(targetCharId, copied)
                    } else {
                        onStatusMessage("读取本地参考干声失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地参考干声失败：${e.message}")
                } finally {
                    isCopyingVoice = false
                }
            }
        }
    }

    val unusedCount = (unusedProjectAssets?.unusedCharacterIds?.size ?: 0) +
        (unusedProjectAssets?.unusedSceneIds?.size ?: 0)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (unusedCount > 0) {
            item(key = "unused_assets_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.WarningSoftBg)
                        .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .clickable(enabled = !isCleaningUnusedAssets) { onCleanupUnusedAssets() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isCleaningUnusedAssets) {
                            "正在清理未引用角色/场景..."
                        } else {
                            "发现 $unusedCount 个未引用角色/场景 · 一键清理"
                        },
                        color = HuangguoColors.WarningInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        item(key = "story_bible_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "全书设定圣经 (Story Bible)",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = storyBibleDraft,
                    onValueChange = { storyBibleDraft = it },
                    label = { Text("世界观 / 时代背景 / 人物与场景视觉规范") },
                    minLines = 2,
                    maxLines = 5,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(
                        label = "保存全书设定",
                        selected = true
                    ) {
                        onSaveStoryBible(storyBibleDraft)
                    }
                    ChipButton(
                        label = if (isExtractingStoryBible) "正在提取人物与场景..." else "从小说自动提取人物与场景",
                        selected = !isExtractingStoryBible,
                        enabled = !isExtractingStoryBible
                    ) {
                        onExtractStoryBible()
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "角色一致性锁定库",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "绑定外貌锚点与参考图，调用可灵/Seedance/海螺时自动注入防止串脸",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                MangoGradientButton(
                    text = "添加角色",
                    onClick = { showAddDialog = true },
                    icon = {
                        Icon(
                            imageVector = HuangguoIcons.PersonAdd,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChipButton(
                    label = if (isBatchGeneratingAssets) "补齐角色与场景图中..." else "一键补齐全部角色与场景图",
                    selected = !isBatchGeneratingAssets,
                    enabled = !isBatchGeneratingAssets && (characters.isNotEmpty() || scenes.isNotEmpty())
                ) {
                    onBatchGenerateVisualAssets()
                }
                ChipButton(
                    label = if (isBatchGeneratingAssets) "全员定妆+场景生图中..." else "一键全员定妆+场景图",
                    selected = false,
                    enabled = !isBatchGeneratingAssets && (characters.isNotEmpty() || scenes.isNotEmpty())
                ) {
                    onBatchGenerateCharactersAndScenes()
                }
                ChipButton(
                    label = if (isAutoAssigningVoices) "分配音色中..." else "一键智能分配角色音色",
                    selected = false,
                    enabled = !isAutoAssigningVoices && characters.isNotEmpty()
                ) {
                    onAutoAssignCharacterVoices()
                }
            }
        }

        if (characters.isEmpty()) {
            item(key = "empty_characters") {
                Text(
                    text = "暂无角色资产，点击「添加角色」锁定主角外貌与音色",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        items(characters, key = { it.id }) { char ->
            val portraitModel = resolveImageModel(char.referenceImageUrl)
            val portraitBusy = "portrait:${char.id}" in busyAssetActions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(if (portraitModel != null) RoundedCornerShape(10.dp) else CircleShape)
                        .background(Color(char.accentColor))
                        .then(
                            if (portraitModel != null) {
                                Modifier.border(
                                    1.dp,
                                    HuangguoColors.MangoGold.copy(alpha = 0.5f),
                                    RoundedCornerShape(10.dp)
                                )
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = char.name.take(1),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    if (portraitModel != null) {
                        AsyncImage(
                            model = portraitModel,
                            contentDescription = "${char.name}定妆照",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(char.name, color = HuangguoColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = char.roleTag,
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    val outfitBusy = "outfit:${char.id}" in busyAssetActions
                    val voiceBusy = "voice:${char.id}" in busyAssetActions
                    val hasVoiceRef = char.voiceReferencePath.isNotBlank() || char.voiceReferenceUrl.isNotBlank()
                    val appearance = characterAppearanceIndex[char.id]
                    if (appearance != null && (appearance.first.isNotEmpty() || appearance.second > 0)) {
                        val chaptersText = if (appearance.first.isNotEmpty()) {
                            "第 ${appearance.first.joinToString("、")} 章"
                        } else {
                            "未分配章"
                        }
                        Text(
                            text = "登场：$chaptersText · 共 ${appearance.second} 镜",
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.InfoSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text("外貌锚点：${char.appearancePrompt}", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    Text("服饰造型：${char.wardrobePrompt} · 音色ID：${char.voiceId}", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                    Text(
                        text = "本集着装/状态：${char.outfitState.ifBlank { "默认造型" }}",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                    val hasTurnaround = char.id in turnaroundCharacterIds
                    val turnaroundBusy = "turnaround:${char.id}" in busyAssetActions
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (hasVoiceRef) "已绑定参考干声" else "未绑定参考干声",
                            color = if (hasVoiceRef) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                        Text(
                            text = if (hasTurnaround) "已生成三视图" else "未生成三视图",
                            color = if (hasTurnaround) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (hasTurnaround) HuangguoColors.SuccessSoftBg else HuangguoColors.InsetSurface)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    val activeVoiceSpeed = characterVoiceSpeeds[char.id] ?: 1.0f
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = "语速：",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                        listOf(
                            0.85f to "0.85x",
                            1.0f to "1.0x",
                            1.15f to "1.15x",
                            1.25f to "1.25x"
                        ).forEach { (speedVal, speedLabel) ->
                            ChipButton(
                                label = speedLabel,
                                selected = abs(activeVoiceSpeed - speedVal) < 0.01f
                            ) {
                                onUpdateCharacterVoiceSpeed(char.id, speedVal)
                            }
                        }
                    }
                    if (char.referenceImageUrl.isNotBlank()) {
                        Text("参考图：${char.referenceImageUrl}", color = HuangguoColors.SkyProcessing, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FlowRow(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = if (portraitBusy) "生成定妆照中..." else "一键定妆照",
                            selected = portraitModel != null,
                            enabled = !portraitBusy
                        ) { onGenerateCharacterPortrait(char.id) }
                        ChipButton(
                            label = if (turnaroundBusy) "生成三视图中..." else "生成三视图设定表",
                            selected = hasTurnaround,
                            enabled = !turnaroundBusy
                        ) { onGenerateCharacterTurnaround(char.id) }
                        val charRefImgBusy = "char_ref_img:${char.id}" in busyAssetActions
                        ChipButton(
                            label = if (charRefImgBusy) "导入参考图中..." else "相册导入参考图",
                            selected = false,
                            enabled = !charRefImgBusy && !isCopyingRefImage
                        ) {
                            pendingRefImageTarget = true to char.id
                            refImagePicker.launch("image/*")
                        }
                        ChipButton(
                            label = if (outfitBusy) "更新着装中..." else "更新着装状态",
                            selected = editingOutfitCharId == char.id,
                            enabled = !outfitBusy
                        ) {
                            if (editingOutfitCharId == char.id) {
                                editingOutfitCharId = null
                            } else {
                                editingOutfitCharId = char.id
                                outfitDraft = char.outfitState
                            }
                        }
                        ChipButton(
                            label = if (voiceBusy) "绑定干声中..." else "绑定参考干声 (5-10s)",
                            selected = hasVoiceRef,
                            enabled = !voiceBusy && !isCopyingVoice
                        ) {
                            pendingVoiceCharId = char.id
                            voicePicker.launch("audio/*")
                        }
                        val auditionBusy = "audition:${char.id}" in busyAssetActions
                        ChipButton(
                            label = if (auditionBusy) "生成试听中..." else "试听声纹",
                            selected = false,
                            enabled = !auditionBusy
                        ) {
                            onAuditionCharacterVoice(char.id)
                        }
                        if (characters.size >= 2) {
                            ChipButton(
                                label = if (mergingSourceCharId == char.id) "收起合并" else "合并重复角色",
                                selected = mergingSourceCharId == char.id,
                                enabled = !isMergingCharacters
                            ) {
                                mergingSourceCharId = if (mergingSourceCharId == char.id) null else char.id
                            }
                        }
                    }
                    if (characters.size >= 2 && mergingSourceCharId == char.id) {
                        val otherChars = characters.filter { it.id != char.id }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "将「${char.name}」并入目标角色：",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                otherChars.forEach { target ->
                                    ChipButton(
                                        label = "并入 ${target.name}",
                                        selected = false,
                                        enabled = !isMergingCharacters
                                    ) {
                                        mergingSourceCharId = null
                                        onMergeCharacters(char.id, target.id)
                                    }
                                }
                            }
                        }
                    }
                    if (editingOutfitCharId == char.id) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.SurfaceDark)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = outfitDraft,
                                onValueChange = { outfitDraft = it },
                                label = { Text("本集服装/状态") },
                                singleLine = true,
                                colors = studioFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(onClick = { editingOutfitCharId = null }) {
                                    Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                                }
                                TextButton(
                                    enabled = !outfitBusy,
                                    onClick = {
                                        val nextOutfit = outfitDraft.trim()
                                        editingOutfitCharId = null
                                        onUpdateCharacterOutfitState(char.id, nextOutfit)
                                    }
                                ) {
                                    Text("保存", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                IconButton(onClick = { onDeleteCharacter(char.id) }) {
                    Icon(Icons.Rounded.Delete, contentDescription = "删除", tint = HuangguoColors.TextMuted)
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "场景一致性资产库 (${scenes.size})",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "锁定固定场景环境与布光，避免切镜头换背景",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                ChipButton(label = "+ 添加场景", selected = true) { showAddSceneDialog = true }
            }
        }

        if (scenes.isEmpty()) {
            item(key = "empty_scenes") {
                Text(
                    text = "暂无场景资产，点击「+ 添加场景」固定背景与布光",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        items(scenes, key = { it.id }) { sc ->
            val sceneImageModel = resolveImageModel(sc.localImagePath.ifBlank { sc.referenceImageUrl })
            val sceneArtBusy = "scene_art:${sc.id}" in busyAssetActions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                if (sceneImageModel != null) {
                    AsyncImage(
                        model = sceneImageModel,
                        contentDescription = "${sc.name}概念图",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .width(72.dp)
                            .height(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(sc.name, color = HuangguoColors.MangoGold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("环境：${sc.environmentPrompt}", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    Text("布光：${sc.lightingStyle}", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                    FlowRow(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = if (sceneArtBusy) "生成概念图中..." else "一键概念图",
                            selected = sceneImageModel != null,
                            enabled = !sceneArtBusy
                        ) { onGenerateSceneConceptArt(sc.id) }
                        val sceneRefImgBusy = "scene_ref_img:${sc.id}" in busyAssetActions
                        ChipButton(
                            label = if (sceneRefImgBusy) "导入参考图中..." else "相册导入参考图",
                            selected = false,
                            enabled = !sceneRefImgBusy && !isCopyingRefImage
                        ) {
                            pendingRefImageTarget = false to sc.id
                            refImagePicker.launch("image/*")
                        }
                        val deriveBusy = "derive_scene:${sc.id}" in busyAssetActions
                        ChipButton(
                            label = if (deriveBusy) "衍生中..." else "衍生夜景",
                            selected = false,
                            enabled = !deriveBusy
                        ) {
                            onDeriveSceneVariant(sc.id, "夜景")
                        }
                        ChipButton(
                            label = if (deriveBusy) "衍生中..." else "衍生雨夜",
                            selected = false,
                            enabled = !deriveBusy
                        ) {
                            onDeriveSceneVariant(sc.id, "雨夜")
                        }
                    }
                }
                IconButton(onClick = { onDeleteScene(sc.id) }) {
                    Icon(Icons.Rounded.Delete, contentDescription = "删除场景", tint = HuangguoColors.TextMuted)
                }
            }
        }
    }

    if (showAddSceneDialog) {
        var sceneName by remember(projectId) { mutableStateOf("") }
        var envPrompt by remember(projectId) { mutableStateOf("") }
        var lighting by remember(projectId) { mutableStateOf("霓虹冷青与暖金强对比") }
        var sceneRefUrl by remember(projectId) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddSceneDialog = false },
            containerColor = HuangguoColors.SurfaceDark,
            title = { Text("新建场景一致性卡片", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = sceneName, onValueChange = { sceneName = it }, label = { Text("场景名 (如：暴雨天穹大厦门口)") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = envPrompt, onValueChange = { envPrompt = it }, label = { Text("环境与建筑细节描述") }, minLines = 2, colors = studioFieldColors())
                    OutlinedTextField(value = lighting, onValueChange = { lighting = it }, label = { Text("固定布光与色调") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = sceneRefUrl, onValueChange = { sceneRefUrl = it }, label = { Text("场景参考图 URL (选填)") }, singleLine = true, colors = studioFieldColors())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (sceneName.isNotBlank()) {
                        onSaveScene(
                            SceneAsset(
                                id = "scene_${UUID.randomUUID().toString().take(8)}",
                                projectId = projectId,
                                name = sceneName.trim(),
                                environmentPrompt = envPrompt.ifBlank { sceneName.trim() },
                                lightingStyle = lighting.trim(),
                                referenceImageUrl = sceneRefUrl.trim()
                            )
                        )
                    }
                    showAddSceneDialog = false
                }) { Text("保存场景", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAddSceneDialog = false }) { Text("取消", color = HuangguoColors.TextSecondary) }
            }
        )
    }

    if (showAddDialog) {
        var name by remember(projectId) { mutableStateOf("") }
        var roleTag by remember(projectId) { mutableStateOf("主角") }
        var appearance by remember(projectId) { mutableStateOf("") }
        var wardrobe by remember(projectId) { mutableStateOf("") }
        var refUrl by remember(projectId) { mutableStateOf("") }
        var voiceId by remember(projectId) { mutableStateOf("zh_male_calm") }

        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = HuangguoColors.SurfaceDark,
            title = { Text("新建角色一致性卡片", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("角色名") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = roleTag, onValueChange = { roleTag = it }, label = { Text("角色定位 (如：男主/反派)") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = appearance, onValueChange = { appearance = it }, label = { Text("外貌特征锚点 (脸型/发型/气质)") }, minLines = 2, colors = studioFieldColors())
                    OutlinedTextField(value = wardrobe, onValueChange = { wardrobe = it }, label = { Text("固定服饰描述") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = refUrl, onValueChange = { refUrl = it }, label = { Text("角色参考图 URL (图生视频选填)") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = voiceId, onValueChange = { voiceId = it }, label = { Text("角色配音音色 ID (如 zh_male_calm / alloy)") }, singleLine = true, colors = studioFieldColors())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) {
                        onSaveCharacter(
                            CharacterAsset(
                                id = "char_${UUID.randomUUID().toString().take(8)}",
                                projectId = projectId,
                                name = name.trim(),
                                roleTag = roleTag.trim(),
                                appearancePrompt = appearance.ifBlank { "高颜值东亚角色，轮廓清晰" },
                                wardrobePrompt = wardrobe.ifBlank { "精致现代服装" },
                                referenceImageUrl = refUrl.trim(),
                                voiceId = voiceId.trim().ifBlank { "zh_male_calm" }
                            )
                        )
                    }
                    showAddDialog = false
                }) {
                    Text("保存角色", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("取消", color = HuangguoColors.TextSecondary) }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoryboardPipelineTab(
    project: DramaProject,
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    shots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    videoConfigs: List<VideoModelConfig>,
    busyShotActions: Set<String>,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShot: (String) -> Unit,
    isBatchGenerating: Boolean,
    onBatchGenerate: (String) -> Unit,
    takes: List<ShotTake>,
    scenes: List<SceneAsset>,
    onGenerateKeyframe: (String) -> Unit,
    onExtractPrevTailFrame: (String) -> Unit,
    onGenerateShotAudio: (String) -> Unit,
    onApplyLipSync: (String) -> Unit,
    onUploadLocalImage: suspend (File) -> Result<String>,
    onAutoProduceEpisode: (String, Boolean) -> Unit,
    onSelectTake: (String, ShotTake) -> Unit,
    onEnqueueBackgroundBatch: (String) -> Unit,
    onEnqueueBackgroundProduction: (String) -> Unit = {},
    onUpdateShotLastFrame: (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    isReorderingShots: Boolean,
    onReorderShot: (episodeId: String, shotId: String, moveUp: Boolean) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateShotSfxTransition: (shotId: String, sfxCue: String, transitionType: String) -> Unit,
    isOptimizingPacing: Boolean = false,
    isEstimatingCost: Boolean = false,
    productionCostEstimate: ProductionCostEstimate? = null,
    onRetryFailed: (episodeId: String) -> Unit = {},
    onEstimateEpisodeCost: (episodeId: String) -> Unit = {},
    isAutoProducingAll: Boolean = false,
    onAutoProduceAllEpisodes: () -> Unit = {},
    isInsertingShot: Boolean = false,
    onInsertStoryboardShot: (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Unit = { _, _, _, _, _ -> },
    onUpdateShotAssetBindings: (shotId: String, characterIds: List<String>, sceneId: String) -> Unit = { _, _, _ -> },
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (shotId: String) -> Unit = {},
    onDuplicateShot: (shotId: String) -> Unit = {},
    onBindLocalShotVideo: (shotId: String, videoFile: File) -> Unit = { _, _ -> },
    onApplyPrevShotLastFrame: (shotId: String) -> Unit = {},
    onListShotTakes: (shotId: String) -> List<ShotTakeRecord> = { emptyList() },
    onRestoreShotTake: (shotId: String, takePath: String) -> Unit = { _, _ -> },
    compiledPromptsByShot: Map<String, CompiledPromptPreview> = emptyMap(),
    onPreviewCompiledPrompt: (shotId: String) -> Unit = {},
    episodeReviewNotes: List<ShotReviewNote> = emptyList(),
    onAddReviewNote: (shotId: String, tag: ReviewIssueTag, comment: String) -> Unit = { _, _, _ -> },
    onToggleReviewNoteResolved: (noteId: String, resolved: Boolean) -> Unit = { _, _ -> },
    onDeleteReviewNote: (noteId: String) -> Unit = {},
    episodeSnapshots: List<EpisodeSnapshot> = emptyList(),
    isSavingSnapshot: Boolean = false,
    isRestoringSnapshot: Boolean = false,
    onSaveSnapshot: (label: String) -> Unit = {},
    onRestoreSnapshot: (snapshotId: String) -> Unit = {},
    onDeleteSnapshot: (snapshotId: String) -> Unit = {},
    isBatchReplacing: Boolean = false,
    batchReplacePreview: BatchReplacePreview? = null,
    onPreviewBatchReplace: (episodeIdOrNull: String?, findText: String, replaceText: String, fieldScope: BatchReplaceFieldScope) -> Unit = { _, _, _, _ -> },
    onApplyBatchReplace: (episodeIdOrNull: String?, findText: String, replaceText: String, fieldScope: BatchReplaceFieldScope) -> Unit = { _, _, _, _ -> },
    onExtractShotFrameAtMs: (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Unit = { _, _, _ -> },
    onStatusMessage: (String) -> Unit = {},
    onPreviewShot: (shotId: String, shotNumber: Int, videoPath: String) -> Unit,
    onSpeakDialogue: (String) -> Unit
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    var showSourceNovelText by remember(selectedEpisodeId) { mutableStateOf(false) }
    var editingShot by remember { mutableStateOf<StoryboardShot?>(null) }
    var editingLastFrameShotId by remember { mutableStateOf<String?>(null) }
    var lastFrameUrlDraft by remember { mutableStateOf("") }
    var enableAutoLipSync by remember(selectedEpisodeId) { mutableStateOf(false) }
    var showInsertShotPanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var newShotVisualPrompt by remember(selectedEpisodeId) { mutableStateOf("") }
    var newShotNarration by remember(selectedEpisodeId) { mutableStateOf("") }
    var newShotDialogue by remember(selectedEpisodeId) { mutableStateOf("") }
    var shotStatusFilter by remember(selectedEpisodeId) { mutableStateOf("ALL") }
    var expandedTakesShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var expandedPromptShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var showSnapshotsPanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var snapshotLabelDraft by remember(selectedEpisodeId) { mutableStateOf("") }
    var showBatchReplacePanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var batchFindText by remember(selectedEpisodeId) { mutableStateOf("") }
    var batchReplaceText by remember(selectedEpisodeId) { mutableStateOf("") }
    var batchReplaceScope by remember(selectedEpisodeId) { mutableStateOf(BatchReplaceFieldScope.ALL) }
    var batchReplaceWholeBook by remember(selectedEpisodeId) { mutableStateOf(false) }
    var expandedReviewShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var reviewNoteTagDraft by remember(selectedEpisodeId) { mutableStateOf(ReviewIssueTag.entries.first()) }
    var reviewNoteCommentDraft by remember(selectedEpisodeId) { mutableStateOf("") }
    var expandedExtractFrameShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var extractFrameMsDraft by remember(selectedEpisodeId) { mutableStateOf("1500") }
    var playingAudioShotId by remember { mutableStateOf<String?>(null) }
    var shotAudioPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var pendingVideoShotId by remember { mutableStateOf<String?>(null) }
    var isCopyingShotVideo by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    fun stopShotAudioPlayback() {
        runCatching {
            shotAudioPlayer?.stop()
            shotAudioPlayer?.release()
        }
        shotAudioPlayer = null
        playingAudioShotId = null
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { shotAudioPlayer?.release() }
            shotAudioPlayer = null
            playingAudioShotId = null
        }
    }

    val shotVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetShotId = pendingVideoShotId
        pendingVideoShotId = null
        if (uri != null && targetShotId != null && !isCopyingShotVideo) {
            scope.launch {
                isCopyingShotVideo = true
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val dest = File(context.cacheDir, "local_shot_${targetShotId}_${System.currentTimeMillis()}.mp4")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        onBindLocalShotVideo(targetShotId, copied)
                    } else {
                        onStatusMessage("读取本地视频文件失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地视频文件失败：${e.message ?: "未知错误"}")
                } finally {
                    isCopyingShotVideo = false
                }
            }
        }
    }

    val unresolvedReviewShotIds = remember(episodeReviewNotes) {
        episodeReviewNotes.filter { !it.resolved }.map { it.shotId }.toSet()
    }
    val filteredShots = remember(shots, shotStatusFilter, lockedShotIds, unresolvedReviewShotIds) {
        when (shotStatusFilter) {
            "PENDING" -> shots.filter { it.status != ShotStatus.COMPLETED }
            "FAILED" -> shots.filter { it.status == ShotStatus.FAILED }
            "LOCKED" -> shots.filter { it.id in lockedShotIds }
            "NEEDS_REVIEW" -> shots.filter { it.id in unresolvedReviewShotIds }
            else -> shots
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Episode Picker Strip + Quick Search + Jump to First Unexported
        if (episodes.isNotEmpty()) {
            item(key = "episode_quick_nav_sb") {
                EpisodeQuickNavigatorBar(
                    episodes = episodes,
                    selectedEpisodeId = selectedEpisodeId,
                    onSelectEpisode = onSelectEpisode,
                    onStatusMessage = onStatusMessage,
                    episodeProgressById = episodeProgressById
                )
            }
            item(key = "shot_status_filter_row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(
                        "ALL" to "全部",
                        "PENDING" to "待出片",
                        "FAILED" to "失败",
                        "LOCKED" to "已锁定",
                        "NEEDS_REVIEW" to "仅看待返修 (${unresolvedReviewShotIds.size})"
                    ).forEach { (filterKey, filterLabel) ->
                        ChipButton(
                            label = filterLabel,
                            selected = shotStatusFilter == filterKey
                        ) {
                            shotStatusFilter = filterKey
                        }
                    }
                    ChipButton(
                        label = "历史快照",
                        selected = showSnapshotsPanel
                    ) {
                        showSnapshotsPanel = !showSnapshotsPanel
                    }
                    ChipButton(
                        label = "批量替换",
                        selected = showBatchReplacePanel
                    ) {
                        showBatchReplacePanel = !showBatchReplacePanel
                    }
                }
            }
            if (showSnapshotsPanel) {
                item(key = "episode_snapshots_panel") {
                    EpisodeSnapshotsPanel(
                        selectedEpisodeId = selectedEpisodeId,
                        episodeSnapshots = episodeSnapshots,
                        snapshotLabelDraft = snapshotLabelDraft,
                        onSnapshotLabelDraftChange = { snapshotLabelDraft = it },
                        isSavingSnapshot = isSavingSnapshot,
                        isRestoringSnapshot = isRestoringSnapshot,
                        onSaveSnapshot = onSaveSnapshot,
                        onRestoreSnapshot = onRestoreSnapshot,
                        onDeleteSnapshot = onDeleteSnapshot
                    )
                }
            }
            if (showBatchReplacePanel) {
                item(key = "batch_replace_panel") {
                    BatchReplacePanel(
                        selectedEpisodeId = selectedEpisodeId,
                        batchFindText = batchFindText,
                        onBatchFindTextChange = { batchFindText = it },
                        batchReplaceText = batchReplaceText,
                        onBatchReplaceTextChange = { batchReplaceText = it },
                        batchReplaceScope = batchReplaceScope,
                        onBatchReplaceScopeChange = { batchReplaceScope = it },
                        batchReplaceWholeBook = batchReplaceWholeBook,
                        onBatchReplaceWholeBookChange = { batchReplaceWholeBook = it },
                        isBatchReplacing = isBatchReplacing,
                        batchReplacePreview = batchReplacePreview,
                        onPreviewBatchReplace = onPreviewBatchReplace,
                        onApplyBatchReplace = onApplyBatchReplace
                    )
                }
            }
        }

        if (currentEp != null && currentEp.sourceNovelText.isNotBlank()) {
            item(key = "source_novel_preview_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSourceNovelText = !showSourceNovelText },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "原著原文对照（${currentEp.sourceNovelText.length}字）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (showSourceNovelText) "收起原文" else "展开对照",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (showSourceNovelText) {
                        Text(
                            text = currentEp.sourceNovelText,
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        )
                    }
                }
            }
        }

        // Batch Actions
        if (selectedEpisodeId.isNotBlank()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val epProgress = episodeProgressById[selectedEpisodeId]
                    val displayTotalShots = epProgress?.totalShots ?: shots.size
                    MangoGradientButton(
                        text = if (isBatchGenerating) "批量生成中..." else "一键生成本集 (${displayTotalShots}镜)",
                        enabled = !isBatchGenerating && displayTotalShots > 0,
                        onClick = { onBatchGenerate(selectedEpisodeId) },
                        icon = {
                            Icon(
                                imageVector = HuangguoIcons.AutoAwesome,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(17.dp)
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                            .clickable {
                                val nextIndex = (shots.maxOfOrNull { it.shotIndex } ?: 0) + 1
                                editingShot = StoryboardShot(
                                    id = "shot_${UUID.randomUUID().toString().take(8)}",
                                    episodeId = selectedEpisodeId,
                                    projectId = project.id,
                                    shotIndex = nextIndex,
                                    visualPrompt = "",
                                    dialogue = "",
                                    providerId = project.defaultProviderId
                                )
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("加镜头", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = if (showInsertShotPanel) "收起新增分镜" else "+ 新增分镜",
                        selected = showInsertShotPanel,
                        enabled = !isInsertingShot
                    ) {
                        showInsertShotPanel = !showInsertShotPanel
                    }
                    val failedShotCountInline = episodeProgressById[selectedEpisodeId]?.failedShots ?: shots.count { it.status == ShotStatus.FAILED }
                    if (failedShotCountInline > 0) {
                        ChipButton(
                            label = if (isBatchGenerating) "重试中..." else "重试失败分镜 ($failedShotCountInline)",
                            selected = true,
                            enabled = !isBatchGenerating
                        ) { onRetryFailed(selectedEpisodeId) }
                    }
                }
                if (showInsertShotPanel) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "快速新增分镜（追加至本集末尾）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        OutlinedTextField(
                            value = newShotVisualPrompt,
                            onValueChange = { newShotVisualPrompt = it },
                            label = { Text("画面提示词 (Visual Prompt)") },
                            minLines = 2,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newShotNarration,
                            onValueChange = { newShotNarration = it },
                            label = { Text("旁白 (选填)") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newShotDialogue,
                            onValueChange = { newShotDialogue = it },
                            label = { Text("角色对白 (选填)") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                enabled = !isInsertingShot,
                                onClick = { showInsertShotPanel = false }
                            ) {
                                Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            ChipButton(
                                label = if (isInsertingShot) "新增中..." else "确认新增分镜",
                                selected = true,
                                enabled = !isInsertingShot
                            ) {
                                val afterShot = shots.maxOfOrNull { it.shotIndex }
                                val promptText = newShotVisualPrompt.trim().ifBlank { "16:9 电影级实拍中景镜头，自然光影" }
                                val narrationText = newShotNarration.trim()
                                val dialogueText = newShotDialogue.trim()
                                newShotVisualPrompt = ""
                                newShotNarration = ""
                                newShotDialogue = ""
                                showInsertShotPanel = false
                                onInsertStoryboardShot(
                                    selectedEpisodeId,
                                    afterShot,
                                    narrationText,
                                    dialogueText,
                                    promptText
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                val defaultProvider = remember(project.defaultProviderId) {
                    VideoProviderType.entries.firstOrNull { it.id == project.defaultProviderId }
                        ?: VideoProviderType.LOCAL_DEMO
                }
                val costEstimate = remember(shots, project.defaultProviderId, enableAutoLipSync) {
                    AutoEpisodeDirector.estimateEpisodeCost(
                        shots = shots,
                        videoProvider = defaultProvider,
                        enableLipSync = enableAutoLipSync
                    )
                }
                if (currentEp != null && (shots.isNotEmpty() || productionCostEstimate != null)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "预算预估：${costEstimate.shotCount}镜 / ${costEstimate.totalDurationSeconds}s · 约 ¥${String.format(Locale.US, "%.2f", costEstimate.estimatedCostCny)} · 预计 ${costEstimate.estimatedMinutes} 分钟",
                                    color = HuangguoColors.WarningInk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (productionCostEstimate == null && costEstimate.breakdown.isNotBlank()) {
                                    Text(
                                        text = costEstimate.breakdown,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            ChipButton(
                                label = if (isEstimatingCost) "预估中..." else "预估出片成本",
                                selected = productionCostEstimate != null,
                                enabled = !isEstimatingCost
                            ) {
                                onEstimateEpisodeCost(currentEp.id)
                            }
                        }
                        if (productionCostEstimate != null) {
                            val formattedCost = formatProductionCostCny(productionCostEstimate.estimatedCostCny)
                            val formattedDuration = formatEstimatedDuration(productionCostEstimate.estimatedDurationSeconds)
                            Text(
                                text = "${productionCostEstimate.providerLabel} · 预估费用 $formattedCost · 预计耗时 $formattedDuration",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            val lipSyncSuffix = if (productionCostEstimate.estimatedLipSyncShots > 0) {
                                " · 对口型 ${productionCostEstimate.estimatedLipSyncShots} 镜"
                            } else {
                                ""
                            }
                            Text(
                                text = "待生成 ${productionCostEstimate.pendingVideoShots}/${productionCostEstimate.shotCount} 镜 (${productionCostEstimate.totalVideoSeconds}s) · 生图 ${productionCostEstimate.estimatedImageCalls} 次 · 配音 ${productionCostEstimate.estimatedTtsChars} 字$lipSyncSuffix",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 10.sp
                            )
                            productionCostEstimate.breakdown.forEach { detailLine ->
                                Text(
                                    text = "• $detailLine",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isBatchGenerating && shots.isNotEmpty()) {
                                onAutoProduceEpisode(selectedEpisodeId, enableAutoLipSync)
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isBatchGenerating) "全自动导演制片中..." else "一键全自动拍完本集 (配音→首尾帧→出片→质检→成片)",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (isAutoProducingAll) "全剧连产中..." else "全剧多集连产",
                        selected = !isAutoProducingAll,
                        enabled = !isBatchGenerating && !isAutoProducingAll && episodes.isNotEmpty()
                    ) {
                        onAutoProduceAllEpisodes()
                    }
                    ChipButton(
                        label = "后台挂起制片",
                        selected = false,
                        enabled = currentEp != null
                    ) {
                        currentEp?.let { ep -> onEnqueueBackgroundProduction(ep.id) }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = if (enableAutoLipSync) "自动对口型：开" else "自动对口型：关",
                        selected = enableAutoLipSync,
                        enabled = !isBatchGenerating
                    ) { enableAutoLipSync = !enableAutoLipSync }
                    if (enableAutoLipSync) {
                        Text(
                            text = "自动为近景/特写台词镜触发口型同步",
                            color = HuangguoColors.WarningInk,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (shots.isNotEmpty()) HuangguoColors.InfoSoftBg else HuangguoColors.SurfaceElevated)
                        .clickable(enabled = shots.isNotEmpty()) { onEnqueueBackgroundBatch(selectedEpisodeId) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "后台持久化队列出片 (WorkManager · 切后台/锁屏不中断)",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (episodes.isEmpty()) {
            item(key = "empty_episodes_sb") {
                Text(
                    text = "暂无剧集，请先前往「剧本拆解」生成分集与分镜",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else if (shots.isEmpty()) {
            item(key = "empty_shots_sb") {
                Text(
                    text = "本集暂无分镜，点击上方「加镜头」添加分镜脚本",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else if (filteredShots.isEmpty()) {
            item(key = "empty_filtered_shots_sb") {
                Text(
                    text = "当前筛选条件下暂无分镜",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            }
        }

        itemsIndexed(filteredShots, key = { _, it -> it.id }) { _, shot ->
            val fullIndex = shots.indexOfFirst { it.id == shot.id }
            val providerCfg = videoConfigs.firstOrNull { it.providerType.id == shot.providerId }
            val providerBadge = providerCfg?.providerType?.shortBadge ?: shot.providerId
            val isBusy = shot.status in listOf(ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING) ||
                "video:${shot.id}" in busyShotActions
            val canMoveUp = fullIndex > 0
            val canMoveDown = fullIndex in 0 until shots.lastIndex

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "镜 #${shot.shotIndex}",
                            color = HuangguoColors.MangoGold,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "${shot.scale.label} · ${shot.cameraMovement.label} · ${shot.durationSeconds}s",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ChipButton(
                            label = "上移",
                            selected = false,
                            enabled = canMoveUp && !isReorderingShots
                        ) {
                            onReorderShot(selectedEpisodeId, shot.id, true)
                        }
                        ChipButton(
                            label = "下移",
                            selected = false,
                            enabled = canMoveDown && !isReorderingShots
                        ) {
                            onReorderShot(selectedEpisodeId, shot.id, false)
                        }
                        ShotStatusBadge(status = shot.status, progressPercent = shot.progressPercent)
                    }
                }

                val isShotLocked = shot.id in lockedShotIds
                val isLockBusy = "lock:${shot.id}" in busyShotActions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = if (isShotLocked) "已定稿锁定" else "锁定定稿",
                        selected = isShotLocked,
                        enabled = !isLockBusy
                    ) {
                        onToggleShotLocked(shot.id)
                    }
                    if (isShotLocked) {
                        Text(
                            text = "已保护，批量重生成时跳过",
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.sp
                        )
                    }
                }
                val shotReviewNotes = episodeReviewNotes.filter { it.shotId == shot.id }
                val unresolvedShotNotes = shotReviewNotes.filter { !it.resolved }
                if (unresolvedShotNotes.isNotEmpty()) {
                    val primaryNote = unresolvedShotNotes.first()
                    val countSuffix = if (unresolvedShotNotes.size > 1) " 等${unresolvedShotNotes.size}条" else ""
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.ErrorSoftBg)
                            .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
                            .clickable {
                                expandedReviewShotId = if (expandedReviewShotId == shot.id) null else shot.id
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "待返修 · ${primaryNote.tag.label}$countSuffix：${primaryNote.comment}",
                            color = HuangguoColors.ErrorInk,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (isBusy) {
                    LinearProgressIndicator(
                        progress = { (shot.progressPercent / 100f).coerceIn(0.05f, 1f) },
                        color = HuangguoColors.MangoGold,
                        trackColor = HuangguoColors.SurfaceElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    val kfExists = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
                    if (kfExists) {
                        AsyncImage(
                            model = File(shot.keyframeLocalPath),
                            contentDescription = "首帧图预览",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(56.dp)
                                .height(96.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        )
                    }
                    Text(
                        text = shot.visualPrompt,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (shot.narration.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "旁白",
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(HuangguoColors.InfoSoftBg)
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                        Text(
                            text = shot.narration,
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { onSpeakDialogue(shot.narration) },
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.RecordVoiceOver,
                                contentDescription = "试听旁白",
                                tint = HuangguoColors.SkyProcessing,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                if (shot.dialogue.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "台词",
                            color = HuangguoColors.WarningInk,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(HuangguoColors.WarningSoftBg)
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                        Text(
                            text = shot.dialogue,
                            color = HuangguoColors.WarningInk,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { onSpeakDialogue(shot.dialogue) },
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.RecordVoiceOver,
                                contentDescription = "试听台词",
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Inline provider selector row
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(VideoProviderType.entries, key = { it.id }) { p ->
                        val active = shot.providerId == p.id
                        val cfg = videoConfigs.firstOrNull { it.providerType == p }
                        val ready = cfg?.isReadyForRemote() == true
                        Text(
                            text = if (ready) p.shortBadge else "${p.shortBadge}(未配Key)",
                            color = when {
                                active -> Color.White
                                ready -> HuangguoColors.TextSecondary
                                else -> HuangguoColors.TextMuted
                            },
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable { onSaveShot(shot.copy(providerId = p.id)) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                if (shot.errorMessage.isNotBlank()) {
                    Text(
                        text = "提示：${shot.errorMessage}",
                        color = HuangguoColors.ErrorInk,
                        fontSize = 11.sp
                    )
                }

                // Two-stage T2I Keyframe + Tail-frame continuity + Voiceover Audio pipeline row
                val hasKeyframe = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
                val hasAudio = shot.localAudioPath.isNotBlank() && File(shot.localAudioPath).exists()
                val kfBusy = "keyframe:${shot.id}" in busyShotActions
                val tailBusy = "tail:${shot.id}" in busyShotActions
                val audioBusy = "audio:${shot.id}" in busyShotActions
                val lipBusy = "lipsync:${shot.id}" in busyShotActions
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        ChipButton(
                            label = when {
                                kfBusy -> "生图中..."
                                hasKeyframe -> "首帧图✓(重绘)"
                                else -> "1.出首帧图"
                            },
                            selected = hasKeyframe,
                            enabled = !kfBusy
                        ) { onGenerateKeyframe(shot.id) }
                    }
                    if (shot.shotIndex > 1) {
                        item {
                            ChipButton(
                                label = if (tailBusy) "提取中..." else "衔接上一镜尾帧",
                                selected = false,
                                enabled = !tailBusy
                            ) {
                                onExtractPrevTailFrame(shot.id)
                            }
                        }
                    }
                    item {
                        val lastFrameLocked = shot.lastFrameUrl.isNotBlank()
                        val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
                        ChipButton(
                            label = when {
                                lastFrameBusy -> "保存尾帧中..."
                                lastFrameLocked -> "已锁尾帧"
                                else -> "锁定尾帧"
                            },
                            selected = lastFrameLocked || editingLastFrameShotId == shot.id,
                            enabled = !lastFrameBusy
                        ) {
                            if (editingLastFrameShotId == shot.id) {
                                editingLastFrameShotId = null
                            } else {
                                editingLastFrameShotId = shot.id
                                lastFrameUrlDraft = shot.lastFrameUrl
                            }
                        }
                    }
                    if (shot.dialogue.isNotBlank() || shot.narration.isNotBlank()) {
                        item {
                            ChipButton(
                                label = when {
                                    audioBusy -> "配音中..."
                                    hasAudio -> "配音✓(${shot.audioDurationMs / 1000}s)"
                                    else -> "2.生成配音"
                                },
                                selected = hasAudio,
                                enabled = !audioBusy
                            ) { onGenerateShotAudio(shot.id) }
                        }
                    }
                    if (hasAudio && shot.remoteVideoUrl.isNotBlank()) {
                        item {
                            ChipButton(
                                label = when {
                                    lipBusy -> "对口型中..."
                                    shot.lipSyncedVideoPath.isNotBlank() -> "口型✓"
                                    else -> "3.对口型"
                                },
                                selected = shot.lipSyncedVideoPath.isNotBlank(),
                                enabled = !lipBusy
                            ) { onApplyLipSync(shot.id) }
                        }
                    }
                }

                if (editingLastFrameShotId == shot.id) {
                    val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = lastFrameUrlDraft,
                            onValueChange = { lastFrameUrlDraft = it },
                            label = { Text("尾帧参考图 URL") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { editingLastFrameShotId = null }) {
                                Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            }
                            TextButton(
                                enabled = !lastFrameBusy,
                                onClick = {
                                    val url = lastFrameUrlDraft.trim()
                                    editingLastFrameShotId = null
                                    onUpdateShotLastFrame(shot.id, url)
                                }
                            ) {
                                Text("保存尾帧", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // SFX & Transition quick toggle row
                val currentSfxLabel = if (shot.sfxCue.isBlank()) "自动" else SfxCueType.fromId(shot.sfxCue).label
                val currentTransitionLabel = ShotTransitionType.fromId(shot.transitionType).label
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = "音效：$currentSfxLabel",
                        selected = shot.sfxCue.isNotBlank() && shot.sfxCue != "none"
                    ) {
                        val curIdx = SFX_CUE_CYCLE.indexOf(shot.sfxCue.lowercase(Locale.US))
                        val nextSfx = SFX_CUE_CYCLE[(curIdx + 1) % SFX_CUE_CYCLE.size]
                        onUpdateShotSfxTransition(shot.id, nextSfx, shot.transitionType)
                    }
                    ChipButton(
                        label = "转场：$currentTransitionLabel",
                        selected = shot.transitionType.lowercase(Locale.US) != "cut"
                    ) {
                        val curIdx = TRANSITION_TYPE_CYCLE.indexOf(shot.transitionType.lowercase(Locale.US))
                        val nextTrans = TRANSITION_TYPE_CYCLE[(curIdx + 1) % TRANSITION_TYPE_CYCLE.size]
                        onUpdateShotSfxTransition(shot.id, shot.sfxCue, nextTrans)
                    }
                    val trimLabel = if (shot.trimStartMs > 0L) "入点：+${shot.trimStartMs}ms" else "入点：0ms"
                    ChipButton(
                        label = trimLabel,
                        selected = shot.trimStartMs > 0L
                    ) {
                        val trimCycle = listOf(0L, 300L, 600L, 1000L)
                        val idx = trimCycle.indexOf(shot.trimStartMs)
                        val nextTrim = trimCycle[(idx + 1) % trimCycle.size]
                        onUpdateShotTimeline(shot.id, nextTrim, shot.trimEndMs, shot.audioOffsetMs)
                    }
                    val offsetLabel = when {
                        shot.audioOffsetMs > 0L -> "口型：+${shot.audioOffsetMs}ms"
                        shot.audioOffsetMs < 0L -> "口型：${shot.audioOffsetMs}ms"
                        else -> "口型：0ms"
                    }
                    ChipButton(
                        label = offsetLabel,
                        selected = shot.audioOffsetMs != 0L
                    ) {
                        val offsetCycle = listOf(0L, 150L, 300L, -150L, -300L)
                        val idx = offsetCycle.indexOf(shot.audioOffsetMs)
                        val nextOffset = offsetCycle[(idx + 1) % offsetCycle.size]
                        onUpdateShotTimeline(shot.id, shot.trimStartMs, shot.trimEndMs, nextOffset)
                    }
                    if (shot.characterIds.size >= 2) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.MangoGold.copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "多角色锁定(${shot.characterIds.size}人)",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (characters.isNotEmpty() || scenes.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "资产绑定",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        characters.forEach { ch ->
                            val isBound = ch.id in shot.characterIds
                            ChipButton(
                                label = if (isBound) "✓ ${ch.name}" else ch.name,
                                selected = isBound
                            ) {
                                val nextCharIds = if (isBound) {
                                    shot.characterIds.filterNot { it == ch.id }
                                } else {
                                    shot.characterIds + ch.id
                                }
                                onUpdateShotAssetBindings(shot.id, nextCharIds, shot.sceneId)
                            }
                        }
                        if (scenes.isNotEmpty()) {
                            val boundScene = scenes.firstOrNull { it.id == shot.sceneId }
                            ChipButton(
                                label = if (boundScene != null) "场景：${boundScene.name}" else "场景：未绑定",
                                selected = boundScene != null
                            ) {
                                val sceneCycle = listOf("") + scenes.map { it.id }
                                val curIdx = sceneCycle.indexOf(shot.sceneId)
                                val nextSceneId = sceneCycle[(curIdx + 1) % sceneCycle.size]
                                onUpdateShotAssetBindings(shot.id, shot.characterIds, nextSceneId)
                            }
                        }
                    }
                }

                // Advanced Shot Actions Row: Audio Preview, Clone, Import Video, Prev Last Frame, Takes, Prompt Preview
                val dupBusy = "dup:${shot.id}" in busyShotActions
                val localVideoBusy = "local_video:${shot.id}" in busyShotActions
                val prevLastFrameBusy = "prev_last_frame:${shot.id}" in busyShotActions
                val promptPreviewBusy = "prompt_preview:${shot.id}" in busyShotActions
                val isPlayingThisShotAudio = playingAudioShotId == shot.id
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (shot.localAudioPath.isNotBlank()) {
                        ChipButton(
                            label = if (isPlayingThisShotAudio) "停止" else "试听配音",
                            selected = isPlayingThisShotAudio
                        ) {
                            if (isPlayingThisShotAudio) {
                                stopShotAudioPlayback()
                            } else {
                                stopShotAudioPlayback()
                                val audioFile = File(shot.localAudioPath)
                                if (!audioFile.exists()) {
                                    onStatusMessage("配音文件不存在：${audioFile.name}")
                                } else {
                                    runCatching {
                                        val player = MediaPlayer().apply {
                                            setDataSource(audioFile.absolutePath)
                                            setOnCompletionListener { mp ->
                                                runCatching { mp.release() }
                                                if (shotAudioPlayer === mp) {
                                                    shotAudioPlayer = null
                                                    playingAudioShotId = null
                                                }
                                            }
                                            prepare()
                                            start()
                                        }
                                        shotAudioPlayer = player
                                        playingAudioShotId = shot.id
                                    }.onFailure { err ->
                                        stopShotAudioPlayback()
                                        onStatusMessage("播放配音失败：${err.message ?: "未知错误"}")
                                    }
                                }
                            }
                        }
                    }
                    ChipButton(
                        label = if (dupBusy) "克隆中..." else "克隆分镜",
                        selected = false,
                        enabled = !dupBusy
                    ) {
                        onDuplicateShot(shot.id)
                    }
                    ChipButton(
                        label = if (localVideoBusy || isCopyingShotVideo) "导入中..." else "导入本地视频",
                        selected = false,
                        enabled = !localVideoBusy && !isCopyingShotVideo
                    ) {
                        pendingVideoShotId = shot.id
                        shotVideoPicker.launch("video/*")
                    }
                    if (shot.shotIndex > 1) {
                        ChipButton(
                            label = if (prevLastFrameBusy) "承接中..." else "承接上镜尾帧",
                            selected = false,
                            enabled = !prevLastFrameBusy
                        ) {
                            onApplyPrevShotLastFrame(shot.id)
                        }
                    }
                    ChipButton(
                        label = if (expandedTakesShotId == shot.id) "收起历史版本" else "历史版本 (Take)",
                        selected = expandedTakesShotId == shot.id
                    ) {
                        expandedTakesShotId = if (expandedTakesShotId == shot.id) null else shot.id
                    }
                    ChipButton(
                        label = if (promptPreviewBusy) "编译中..." else "查看最终提示词",
                        selected = expandedPromptShotId == shot.id,
                        enabled = !promptPreviewBusy
                    ) {
                        if (expandedPromptShotId == shot.id) {
                            expandedPromptShotId = null
                        } else {
                            expandedPromptShotId = shot.id
                            onPreviewCompiledPrompt(shot.id)
                        }
                    }
                    ChipButton(
                        label = when {
                            expandedReviewShotId == shot.id -> "收起批注"
                            shotReviewNotes.isNotEmpty() -> "批注 (${shotReviewNotes.size})"
                            else -> "批注"
                        },
                        selected = expandedReviewShotId == shot.id || unresolvedShotNotes.isNotEmpty()
                    ) {
                        expandedReviewShotId = if (expandedReviewShotId == shot.id) null else shot.id
                    }
                    val extractFrameBusy = "extract_frame:${shot.id}" in busyShotActions
                    if (shot.localVideoPath.isNotBlank() || shot.status == ShotStatus.COMPLETED) {
                        ChipButton(
                            label = if (extractFrameBusy) "抽帧中..." else "精准抽帧",
                            selected = expandedExtractFrameShotId == shot.id,
                            enabled = !extractFrameBusy
                        ) {
                            expandedExtractFrameShotId = if (expandedExtractFrameShotId == shot.id) null else shot.id
                        }
                    }
                }

                if (expandedReviewShotId == shot.id) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "导演审片批注（${shotReviewNotes.size} 条）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        shotReviewNotes.forEach { note ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                    Text(
                                        text = "${note.tag.label}${if (note.resolved) " · 已解决" else " · 待返修"}",
                                        color = if (note.resolved) HuangguoColors.EmeraldDone else HuangguoColors.ErrorInk,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = note.comment,
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 11.sp
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    ChipButton(
                                        label = if (note.resolved) "重开" else "已解决",
                                        selected = note.resolved
                                    ) {
                                        onToggleReviewNoteResolved(note.id, !note.resolved)
                                    }
                                    ChipButton(
                                        label = "删除",
                                        selected = false
                                    ) {
                                        onDeleteReviewNote(note.id)
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ReviewIssueTag.entries.forEach { tag ->
                                ChipButton(
                                    label = tag.label,
                                    selected = reviewNoteTagDraft == tag
                                ) {
                                    reviewNoteTagDraft = tag
                                }
                            }
                        }
                        OutlinedTextField(
                            value = reviewNoteCommentDraft,
                            onValueChange = { reviewNoteCommentDraft = it },
                            label = { Text("批注意见") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            ChipButton(
                                label = "保存批注",
                                selected = true
                            ) {
                                val body = reviewNoteCommentDraft.trim().ifBlank { reviewNoteTagDraft.label }
                                onAddReviewNote(shot.id, reviewNoteTagDraft, body)
                                reviewNoteCommentDraft = ""
                            }
                        }
                    }
                }

                if (expandedExtractFrameShotId == shot.id) {
                    val extractFrameBusy = "extract_frame:${shot.id}" in busyShotActions
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "精准毫秒级抽帧（抽取并承接至下一镜首帧）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(500L to "0.5s", 1500L to "1.5s", 3000L to "3.0s").forEach { (msVal, lbl) ->
                                ChipButton(
                                    label = lbl,
                                    selected = extractFrameMsDraft.trim() == msVal.toString()
                                ) {
                                    extractFrameMsDraft = msVal.toString()
                                }
                            }
                        }
                        OutlinedTextField(
                            value = extractFrameMsDraft,
                            onValueChange = { extractFrameMsDraft = it },
                            label = { Text("抽帧时间戳 (毫秒)") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            ChipButton(
                                label = if (extractFrameBusy) "抽帧中..." else "抽取并设为下镜首帧",
                                selected = true,
                                enabled = !extractFrameBusy
                            ) {
                                val parsedMs = extractFrameMsDraft.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 1500L
                                onExtractShotFrameAtMs(shot.id, parsedMs, true)
                                expandedExtractFrameShotId = null
                            }
                        }
                    }
                }

                if (expandedTakesShotId == shot.id) {
                    val takeRecords = onListShotTakes(shot.id)
                    val restoreBusy = "restore_take:${shot.id}" in busyShotActions
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "历史版本记录 (${takeRecords.size})",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (takeRecords.isEmpty()) {
                            Text(
                                text = "暂无历史版本记录",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        } else {
                            takeRecords.forEach { record ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = record.label.ifBlank { File(record.filePath).name },
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = File(record.filePath).name,
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    ChipButton(
                                        label = if (restoreBusy) "恢复中..." else "恢复此版",
                                        selected = false,
                                        enabled = !restoreBusy
                                    ) {
                                        onRestoreShotTake(shot.id, record.filePath)
                                    }
                                }
                            }
                        }
                    }
                }

                if (expandedPromptShotId == shot.id) {
                    val compiled = compiledPromptsByShot[shot.id]
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (compiled == null) {
                            Text(
                                text = "正在编译最终提示词...",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "最终编译提示词 · 约 ${compiled.estimatedTokens} tokens",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                ChipButton(
                                    label = "一键复制",
                                    selected = true
                                ) {
                                    val combined = buildString {
                                        append(compiled.positivePrompt)
                                        if (compiled.negativePrompt.isNotBlank()) {
                                            append("\n\nNegative: ")
                                            append(compiled.negativePrompt)
                                        }
                                    }
                                    clipboardManager.setText(AnnotatedString(combined))
                                    onStatusMessage("已复制镜 #${shot.shotIndex} 最终提示词到剪贴板")
                                }
                            }
                            Text(
                                text = "正向：${compiled.positivePrompt}",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                            if (compiled.negativePrompt.isNotBlank()) {
                                Text(
                                    text = "负向：${compiled.negativePrompt}",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                }

                // Multi-version Gacha Takes Pool
                val shotTakes = takes.filter { it.shotId == shot.id }
                if (shotTakes.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(shotTakes.withIndex().toList(), key = { it.value.id }) { (idx, take) ->
                            ChipButton(
                                label = "版本#${shotTakes.size - idx}" + if (take.isSelected) "✓" else "",
                                selected = take.isSelected
                            ) { onSelectTake(shot.id, take) }
                        }
                    }
                }

                // Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val hasVideo = shot.localVideoPath.isNotBlank() && File(shot.localVideoPath).exists()
                    if (hasVideo) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.SuccessSoftBg)
                                .clickable { onPreviewShot(shot.id, shot.shotIndex, shot.localVideoPath) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = HuangguoColors.EmeraldDone, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("预览", color = HuangguoColors.EmeraldDone, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isBusy) HuangguoColors.SurfaceElevated else HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isBusy) { onGenerateShot(shot.id) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(color = HuangguoColors.MangoGold, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("生成中...", color = HuangguoColors.MangoGold, fontSize = 12.sp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (hasVideo) "用 $providerBadge 重绘" else "用 $providerBadge 生成",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Text(
                        text = "编辑",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .clickable { editingShot = shot }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                    IconButton(onClick = { onDeleteShot(shot.id) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除分镜", tint = HuangguoColors.TextMuted, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }

    editingShot?.let { target ->
        EditShotDialog(
            shot = target,
            characters = characters,
            scenes = scenes,
            onUploadLocalImage = onUploadLocalImage,
            onDismiss = { editingShot = null },
            onSave = { updated ->
                onSaveShot(updated)
                editingShot = null
            }
        )
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssembleAndPublishTab(
    projectTitle: String = "",
    projectAspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
    characters: List<CharacterAsset> = emptyList(),
    episodes: List<Episode>,
    selectedEpisodeId: String,
    isMergingLongFilm: Boolean = false,
    lastLongFilmOutput: Pair<File, File>? = null,
    lastLongFilmPath: String? = null,
    isExportingLongFilmToGallery: Boolean = false,
    onExportLongFilmToGallery: (videoPath: String, displayTitle: String) -> Unit = { _, _ -> },
    isExportingMarkdown: Boolean = false,
    onExportStoryboardMarkdown: (episodeId: String) -> Unit = {},
    onMergeChaptersToLongFilm: (List<String>) -> Unit = {},
    isBuildingChapterTimestamps: Boolean = false,
    onBuildLongFilmChapters: (List<String>) -> Unit = {},
    isCleaningCache: Boolean = false,
    onCleanupProjectCache: () -> Unit = {},
    onSelectEpisode: (String) -> Unit,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    shots: List<StoryboardShot>,
    lockedShotIds: Set<String> = emptySet(),
    isMerging: Boolean,
    isExportingJianying: Boolean,
    isExportingSrt: Boolean,
    isGeneratingCover: Boolean,
    isExportingZip: Boolean,
    isPublishing: Boolean,
    mergeProgress: Int,
    onPreviewSequence: (clips: List<PreviewClip>, bgmPath: String, bgmVolume: Float) -> Unit,
    lastExportedSrtFile: File?,
    lastCoverPosterFile: File?,
    lastJianyingZipFile: File?,
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File>,
    onStatusMessage: (String) -> Unit,
    onAssemble: (
        episodeId: String,
        burnSubtitles: Boolean,
        bgmFile: File?,
        bgmVolume: Float,
        includeCliffhangerEndCard: Boolean,
        includeChapterTitleCard: Boolean,
        filmColorGrade: FilmColorGrade,
        watermarkText: String,
        qualityPreset: ExportQualityPreset,
        reuseCachedIfUnchanged: Boolean
    ) -> Unit,
    onExportSrt: (episodeId: String) -> Unit,
    onExportJianying: (episodeId: String) -> Unit,
    onPublish: (episodeId: String) -> Unit,
    onGenerateCoverPoster: (episodeId: String) -> Unit,
    onUpdateSubtitleStyle: (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onExportJianyingZip: (episodeId: String, bgmFile: File?) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onReorderShots: (episodeId: String, fromIndex: Int, toIndex: Int) -> Unit = { _, _, _ -> },
    isExportingPortableZip: Boolean = false,
    lastPortableZipFile: File? = null,
    onExportPortableZip: () -> Unit = {},
    isExportingBackup: Boolean = false,
    lastProjectBackup: ProjectBackupSummary? = null,
    onExportProjectBackup: () -> Unit = {},
    isInspectingQa: Boolean = false,
    qaReport: EpisodeQaReport? = null,
    onInspectQa: (episodeId: String) -> Unit = {},
    isInspectingSync: Boolean = false,
    isCalibratingDurations: Boolean = false,
    syncIssues: List<AudioVideoSyncIssue>? = null,
    onInspectAudioVideoSync: (episodeId: String) -> Unit = {},
    onCalibrateShotDurations: (episodeId: String) -> Unit = {},
    isExportingAudiobook: Boolean = false,
    onExportAudiobook: (episodeId: String) -> Unit = {},
    isExportingWebVtt: Boolean = false,
    onExportWebVtt: (episodeId: String) -> Unit = {},
    isImportingEditedSrt: Boolean = false,
    onImportEditedSrt: (episodeId: String, srtContent: String) -> Unit = { _, _ -> },
    isExportingStoryboardHtml: Boolean = false,
    onExportStoryboardHtml: (episodeId: String) -> Unit = {},
    isExportingMultiJianying: Boolean = false,
    onExportMultiChapterJianying: (episodeIds: List<String>) -> Unit = {},
    isGeneratingCustomCover: Boolean = false,
    onGenerateCustomLongFilmCover: (customTitle: String, customSubtitle: String, badgeText: String) -> Unit = { _, _, _ -> },
    isBuildingPublishKit: Boolean = false,
    onBuildPublishMetadataKit: (episodeIds: List<String>) -> Unit = {},
    onAddQuickReviewNote: ((shotId: String, tag: ReviewIssueTag, comment: String) -> Unit)? = null,
    onOpenTheater: () -> Unit
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    val readyClips = shots.filter { it.status == ShotStatus.COMPLETED && it.localVideoPath.isNotBlank() && File(it.localVideoPath).exists() }
    val audioReadyCount = shots.count { it.localAudioPath.isNotBlank() && File(it.localAudioPath).exists() }
    var burnSubtitles by remember(currentEp?.id) { mutableStateOf(currentEp?.burnSubtitles ?: true) }
    var enableSuspenseEndCard by remember(currentEp?.id) { mutableStateOf(true) }
    var enableChapterTitleCard by remember(currentEp?.id) { mutableStateOf(true) }
    var selectedColorGrade by remember(currentEp?.id) { mutableStateOf(FilmColorGrade.NATURAL) }
    var selectedQualityPreset by remember(currentEp?.id) { mutableStateOf(ExportQualityPreset.CINEMA_1080P) }
    var watermarkText by remember(currentEp?.id) { mutableStateOf("") }
    var reuseCachedIfUnchanged by remember(currentEp?.id) { mutableStateOf(true) }
    var showImportSrtPanel by remember(currentEp?.id) { mutableStateOf(false) }
    var importSrtDraft by remember(currentEp?.id) { mutableStateOf("") }
    var showCustomCoverPanel by remember(projectTitle) { mutableStateOf(false) }
    var customCoverTitle by remember(projectTitle) { mutableStateOf(projectTitle) }
    var customCoverSubtitle by remember(projectTitle, episodes.size) { mutableStateOf("共 ${episodes.size} 章完整合集") }
    var customCoverBadge by remember(projectTitle) { mutableStateOf("影视级合集") }
    var selectedBgmFile by remember(currentEp?.id) { mutableStateOf<File?>(null) }
    var selectedBgmPreset by remember(currentEp?.id) { mutableStateOf<BgmMoodPreset?>(null) }
    var bgmVolume by remember(currentEp?.id) { mutableFloatStateOf(0.30f) }
    var selectedTimelineShotId by remember(currentEp?.id) { mutableStateOf(shots.firstOrNull()?.id) }
    LaunchedEffect(shots) {
        if (selectedTimelineShotId == null || shots.none { it.id == selectedTimelineShotId }) {
            selectedTimelineShotId = shots.firstOrNull()?.id
        }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(currentEp?.id) {
        val episodeId = currentEp?.id
        val path = if (episodeId.isNullOrBlank()) {
            ""
        } else {
            try {
                onLoadEpisodeBgmPath(episodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            }
        }
        selectedBgmFile = runCatching {
            path.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
        }.getOrNull()
    }
    var isCopyingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    var isGeneratingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    val bgmPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !isCopyingBgm) {
            scope.launch {
                isCopyingBgm = true
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val bgmDir = File(context.filesDir, "episode_bgm")
                        if (!bgmDir.exists()) bgmDir.mkdirs()
                        val displayName = runCatching {
                            context.contentResolver.query(
                                uri,
                                arrayOf(OpenableColumns.DISPLAY_NAME),
                                null,
                                null,
                                null
                            )?.use { cursor ->
                                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                            }
                        }.getOrNull()
                        val extension = resolveBgmExtension(displayName, context.contentResolver.getType(uri))
                        val dest = File(bgmDir, "bgm_${currentEp?.id}_${System.currentTimeMillis()}.$extension")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        selectedBgmFile = copied
                        selectedBgmPreset = null
                        val episodeId = currentEp?.id
                        if (!episodeId.isNullOrBlank()) {
                            try {
                                onUpdateEpisodeBgmPath(episodeId, copied.absolutePath)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onStatusMessage("本地配乐已导入，但保存章节选择失败：${e.message}")
                            }
                        }
                        onStatusMessage("已导入本地配乐：${copied.name}（支持人声闪避）")
                    } else {
                        onStatusMessage("读取本地 BGM 失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地 BGM 失败：${e.message}")
                } finally {
                    isCopyingBgm = false
                }
            }
        }
    }

    val srtFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                if (!text.isNullOrBlank()) {
                    importSrtDraft = text
                    showImportSrtPanel = true
                    onStatusMessage("已读取 SRT 文件（${text.length} 字符），点击「确认导入精修 SRT」回填分镜")
                } else {
                    onStatusMessage("读取 SRT 文件失败或内容为空")
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (episodes.isNotEmpty()) {
            item(key = "episode_quick_nav_assemble") {
                EpisodeQuickNavigatorBar(
                    episodes = episodes,
                    selectedEpisodeId = selectedEpisodeId,
                    onSelectEpisode = onSelectEpisode,
                    onStatusMessage = onStatusMessage,
                    episodeProgressById = episodeProgressById
                )
            }
        }

        if (currentEp != null) {
            item(key = "inline_cinema_preview_${currentEp.id}") {
                InlineCinemaPreviewPlayer(
                    videoPath = currentEp.exportedVideoPath,
                    aspectRatio = projectAspectRatio,
                    title = if (projectTitle.isNotBlank()) {
                        "$projectTitle · 第${currentEp.episodeNumber}集 ${currentEp.title}"
                    } else {
                        "第${currentEp.episodeNumber}集 ${currentEp.title}"
                    },
                    currentShotId = shots.firstOrNull()?.id.orEmpty(),
                    onAddQuickReviewNote = onAddQuickReviewNote
                )
            }
            item(key = "long_film_and_cache_actions") {
                val exportedEpisodes = episodes
                    .filter { it.exportedVideoPath.isNotBlank() }
                    .sortedBy { it.episodeNumber }
                val exportedEpisodeIds = exportedEpisodes.map { it.id }
                var selectedMergeIdSet by remember(exportedEpisodeIds) {
                    mutableStateOf(exportedEpisodeIds.toSet())
                }
                val selectedMergeIds = exportedEpisodes
                    .map { it.id }
                    .filter { it in selectedMergeIdSet }
                val allExportedSelected = exportedEpisodes.isNotEmpty() && selectedMergeIds.size == exportedEpisodes.size
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "多章合片与缓存管理",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "已成片 ${exportedEpisodes.size}/${episodes.size} 章",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (exportedEpisodes.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ChipButton(
                                label = "全选",
                                selected = allExportedSelected,
                                enabled = !isMergingLongFilm && !isBuildingChapterTimestamps
                            ) {
                                selectedMergeIdSet = if (allExportedSelected) {
                                    emptySet()
                                } else {
                                    exportedEpisodeIds.toSet()
                                }
                            }
                            exportedEpisodes.forEach { ep ->
                                val isChecked = ep.id in selectedMergeIdSet
                                ChipButton(
                                    label = if (isChecked) "✓ 第${ep.episodeNumber}章" else "第${ep.episodeNumber}章",
                                    selected = isChecked,
                                    enabled = !isMergingLongFilm && !isBuildingChapterTimestamps
                                ) {
                                    selectedMergeIdSet = if (isChecked) {
                                        selectedMergeIdSet - ep.id
                                    } else {
                                        selectedMergeIdSet + ep.id
                                    }
                                }
                            }
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = if (isMergingLongFilm) "多章合片导出中..." else "多章合片导出长视频",
                            selected = selectedMergeIds.isNotEmpty() && !isMergingLongFilm,
                            enabled = selectedMergeIds.isNotEmpty() && !isMergingLongFilm && !isMerging
                        ) {
                            onMergeChaptersToLongFilm(selectedMergeIds)
                        }
                        ChipButton(
                            label = if (isBuildingChapterTimestamps) "生成时间码中..." else "复制章节时间码目录",
                            selected = false,
                            enabled = selectedMergeIds.isNotEmpty() && !isBuildingChapterTimestamps && !isMergingLongFilm
                        ) {
                            onBuildLongFilmChapters(selectedMergeIds)
                        }
                        ChipButton(
                            label = if (isCleaningCache) "清理缓存中..." else "清理已成片临时缓存",
                            selected = false,
                            enabled = !isCleaningCache && !isMerging && !isMergingLongFilm
                        ) {
                            onCleanupProjectCache()
                        }
                    }
                    if (lastLongFilmOutput != null) {
                        Text(
                            text = "已合片导出：${lastLongFilmOutput.first.name} + ${lastLongFilmOutput.second.name}",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!lastLongFilmPath.isNullOrBlank()) {
                        ChipButton(
                            label = if (isExportingLongFilmToGallery) "保存相册中..." else "保存长片到系统相册",
                            selected = true,
                            enabled = !isExportingLongFilmToGallery
                        ) {
                            val title = projectTitle.ifBlank { "长片合集" }
                            onExportLongFilmToGallery(lastLongFilmPath, title)
                        }
                    }
                }
            }
            if (shots.isNotEmpty()) {
                item(key = "visual_timeline_${currentEp.id}") {
                    VisualTimelineCard(
                        shots = shots,
                        selectedShotId = selectedTimelineShotId,
                        hasBgm = selectedBgmFile != null,
                        onSelectShot = { shotId -> selectedTimelineShotId = shotId },
                        onUpdateTrimAndOffset = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                            onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                        },
                        onMoveShot = { fromIndex, toIndex ->
                            onReorderShots(currentEp.id, fromIndex, toIndex)
                        },
                        lockedShotIds = lockedShotIds
                    )
                }
            }
            item(key = "assemble_delivery_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(currentEp.title, color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = "成片导出与工程交付",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "已就绪分镜：${readyClips.size} / ${shots.size} 镜 · 已配音：$audioReadyCount 镜（多轨音画+字幕混剪）",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "画质档位",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        ExportQualityPreset.entries.forEach { preset ->
                            ChipButton(
                                label = preset.label,
                                selected = selectedQualityPreset == preset
                            ) {
                                selectedQualityPreset = preset
                                onStatusMessage("导出画质已切换：${preset.label}")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = watermarkText,
                        onValueChange = { watermarkText = it },
                        label = { Text("角落水印文案（选填，如 @工作室名）") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ChipButton(
                            label = if (burnSubtitles) "烧录黄果描边字幕：开" else "烧录黄果描边字幕：关",
                            selected = burnSubtitles
                        ) { burnSubtitles = !burnSubtitles }
                        val activeSubtitlePreset = SubtitleStylePreset.fromId(currentEp.subtitleStyleId)
                        SubtitleStylePreset.entries.forEach { preset ->
                            ChipButton(
                                label = "字幕：${preset.label}",
                                selected = activeSubtitlePreset == preset
                            ) {
                                onUpdateSubtitleStyle(currentEp.id, preset.id)
                            }
                        }
                        ChipButton(
                            label = if (enableChapterTitleCard) "章节片头卡：开" else "章节片头卡：关",
                            selected = enableChapterTitleCard
                        ) {
                            enableChapterTitleCard = !enableChapterTitleCard
                            onStatusMessage(
                                if (enableChapterTitleCard) "已开启章节片头卡（片头自动叠加章名标题卡）"
                                else "已关闭章节片头卡"
                            )
                        }
                        ChipButton(
                            label = if (enableSuspenseEndCard) "片尾悬念尾卡：开" else "片尾悬念尾卡：关",
                            selected = enableSuspenseEndCard
                        ) {
                            enableSuspenseEndCard = !enableSuspenseEndCard
                            onStatusMessage(
                                if (enableSuspenseEndCard) "已开启片尾悬念尾卡（成片末尾自动叠加下集悬念卡）"
                                else "已关闭片尾悬念尾卡"
                            )
                        }
                        ChipButton(
                            label = "胶片调色：${selectedColorGrade.label}",
                            selected = selectedColorGrade != FilmColorGrade.NATURAL
                        ) {
                            val grades = FilmColorGrade.entries
                            val nextIdx = (grades.indexOf(selectedColorGrade) + 1) % grades.size
                            selectedColorGrade = grades[nextIdx]
                            onStatusMessage("胶片调色已切换：${selectedColorGrade.label}")
                        }
                        ChipButton(
                            label = when {
                                isCopyingBgm -> "导入BGM中..."
                                selectedBgmFile != null -> "BGM已选✓"
                                else -> "选本地BGM"
                            },
                            selected = selectedBgmFile != null,
                            enabled = !isCopyingBgm
                        ) { bgmPicker.launch(arrayOf("audio/*")) }
                        ChipButton(
                            label = if (isExportingSrt) "导出SRT中..." else "导出 SRT 字幕",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingSrt
                        ) { onExportSrt(currentEp.id) }
                        ChipButton(
                            label = if (isExportingJianying) "导出中..." else "导出剪映草稿包",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingJianying
                        ) { onExportJianying(currentEp.id) }
                        val exportedMp4File = currentEp.exportedVideoPath
                            .takeIf { it.isNotBlank() }
                            ?.let { File(it) }
                        val hasExportedMp4 = exportedMp4File != null && exportedMp4File.exists() && exportedMp4File.length() > 0L
                        val hasExportedSrt = lastExportedSrtFile != null && lastExportedSrtFile.exists() && lastExportedSrtFile.length() > 0L
                        ChipButton(
                            label = "分享成片 MP4",
                            selected = hasExportedMp4
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = exportedMp4File,
                                mimeType = "video/mp4",
                                chooserTitle = "分享成片 MP4",
                                missingFileMessage = "尚未生成可分享的成片 MP4，请先点击「合成导出 MP4」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        if (hasExportedMp4 && exportedMp4File != null) {
                            ChipButton(
                                label = "预览成片 MP4",
                                selected = true
                            ) {
                                onPreviewSequence(
                                    listOf(
                                        PreviewClip(
                                            shotId = "exported_episode",
                                            shotNumber = 0,
                                            videoPath = exportedMp4File.absolutePath
                                        )
                                    ),
                                    "",
                                    0f
                                )
                            }
                        }
                        ChipButton(
                            label = "分享 SRT 字幕",
                            selected = hasExportedSrt
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastExportedSrtFile,
                                mimeType = "application/x-subrip",
                                chooserTitle = "分享 SRT 字幕",
                                missingFileMessage = "尚未导出 SRT 字幕，请先点击「导出 SRT 字幕」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        val hasCoverPoster = lastCoverPosterFile != null && lastCoverPosterFile.exists() && lastCoverPosterFile.length() > 0L
                        val hasJianyingZip = lastJianyingZipFile != null && lastJianyingZipFile.exists() && lastJianyingZipFile.length() > 0L
                        ChipButton(
                            label = if (isGeneratingCover) "生成海报中..." else "生成 9:16 封面海报",
                            selected = false,
                            enabled = !isGeneratingCover
                        ) { onGenerateCoverPoster(currentEp.id) }
                        ChipButton(
                            label = "分享封面海报",
                            selected = hasCoverPoster
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastCoverPosterFile,
                                mimeType = "image/png",
                                chooserTitle = "分享 9:16 封面海报",
                                missingFileMessage = "尚未生成 9:16 封面海报，请先点击「生成 9:16 封面海报」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        ChipButton(
                            label = if (isExportingZip) "打包ZIP中..." else "打包剪映草稿 ZIP",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingZip
                        ) { onExportJianyingZip(currentEp.id, selectedBgmFile) }
                        ChipButton(
                            label = "分享草稿 ZIP",
                            selected = hasJianyingZip
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastJianyingZipFile,
                                mimeType = "application/zip",
                                chooserTitle = "分享剪映草稿 ZIP",
                                missingFileMessage = "尚未打包剪映草稿 ZIP，请先点击「打包剪映草稿 ZIP」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        ChipButton(
                            label = if (isInspectingQa) "质检验收中..." else "成片质检验收",
                            selected = qaReport?.passed == true,
                            enabled = !isInspectingQa
                        ) {
                            onInspectQa(currentEp.id)
                        }
                        ChipButton(
                            label = if (isExportingMarkdown) "导出脚本中..." else "导出分镜脚本 (.md)",
                            selected = false,
                            enabled = !isExportingMarkdown
                        ) {
                            onExportStoryboardMarkdown(currentEp.id)
                        }
                        ChipButton(
                            label = if (isExportingBackup) "导出备份中..." else "导出项目工程备份 (.json)",
                            selected = lastProjectBackup != null,
                            enabled = !isExportingBackup
                        ) {
                            onExportProjectBackup()
                        }
                        ChipButton(
                            label = if (isExportingPortableZip) "导出工程包中..." else "导出跨设备工程包 (.zip)",
                            selected = lastPortableZipFile != null,
                            enabled = !isExportingPortableZip
                        ) {
                            onExportPortableZip()
                        }
                        ChipButton(
                            label = if (isInspectingSync) "音画自检中..." else "音画时长自检与校准",
                            selected = syncIssues != null,
                            enabled = !isInspectingSync && shots.isNotEmpty()
                        ) {
                            onInspectAudioVideoSync(currentEp.id)
                        }
                    }
                    if (syncIssues != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (syncIssues.isEmpty()) {
                                Text(
                                    text = "音画时长自检通过：所有分镜音画时长匹配良好",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "发现 ${syncIssues.size} 个音画时长偏差分镜",
                                        color = HuangguoColors.WarningInk,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    ChipButton(
                                        label = if (isCalibratingDurations) "校准中..." else "一键校准时长",
                                        selected = true,
                                        enabled = !isCalibratingDurations
                                    ) {
                                        onCalibrateShotDurations(currentEp.id)
                                    }
                                }
                                syncIssues.forEach { issue ->
                                    Text(
                                        text = "• 镜 #${issue.shotIndex}：视频 ${issue.videoDurationSec}s / 配音 ${String.format(Locale.US, "%.1f", issue.audioDurationSec)}s（偏差 ${String.format(Locale.US, "%+.1f", issue.deltaSec)}s）",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "全渠道交付导出快捷区",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val targetMultiEpisodeIds = remember(episodes) {
                            val exportedIds = episodes
                                .filter { it.exportedVideoPath.isNotBlank() }
                                .sortedBy { it.episodeNumber }
                                .map { it.id }
                            exportedIds.ifEmpty { episodes.sortedBy { it.episodeNumber }.map { it.id } }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChipButton(
                                label = if (isExportingAudiobook) "导出有声剧中..." else "导出有声剧 (.wav+.lrc)",
                                selected = false,
                                enabled = !isExportingAudiobook && shots.isNotEmpty()
                            ) {
                                onExportAudiobook(currentEp.id)
                            }
                            ChipButton(
                                label = if (isExportingWebVtt) "导出VTT中..." else "导出 WebVTT (.vtt)",
                                selected = false,
                                enabled = !isExportingWebVtt && shots.isNotEmpty()
                            ) {
                                onExportWebVtt(currentEp.id)
                            }
                            ChipButton(
                                label = if (showImportSrtPanel) "收起导入SRT" else "导入精修 SRT",
                                selected = showImportSrtPanel,
                                enabled = !isImportingEditedSrt
                            ) {
                                showImportSrtPanel = !showImportSrtPanel
                            }
                            ChipButton(
                                label = if (isExportingStoryboardHtml) "导出导演表中..." else "导出图文导演表 (.html)",
                                selected = false,
                                enabled = !isExportingStoryboardHtml && shots.isNotEmpty()
                            ) {
                                onExportStoryboardHtml(currentEp.id)
                            }
                            ChipButton(
                                label = if (isExportingMultiJianying) "打包多章草稿中..." else "导出多章剪映草稿 (.zip)",
                                selected = false,
                                enabled = !isExportingMultiJianying && targetMultiEpisodeIds.isNotEmpty()
                            ) {
                                onExportMultiChapterJianying(targetMultiEpisodeIds)
                            }
                            ChipButton(
                                label = if (showCustomCoverPanel) "收起合集封面" else "生成合集横屏封面",
                                selected = showCustomCoverPanel,
                                enabled = !isGeneratingCustomCover
                            ) {
                                showCustomCoverPanel = !showCustomCoverPanel
                            }
                            ChipButton(
                                label = if (isBuildingPublishKit) "生成物料包中..." else "复制发布物料包",
                                selected = false,
                                enabled = !isBuildingPublishKit && targetMultiEpisodeIds.isNotEmpty()
                            ) {
                                onBuildPublishMetadataKit(targetMultiEpisodeIds)
                            }
                        }
                        if (showImportSrtPanel) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = importSrtDraft,
                                    onValueChange = { importSrtDraft = it },
                                    label = { Text("粘贴精修 SRT 字幕内容") },
                                    minLines = 3,
                                    maxLines = 6,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ChipButton(
                                        label = "从文件读取 .srt",
                                        selected = false
                                    ) {
                                        srtFilePicker.launch(arrayOf("application/x-subrip", "text/plain", "*/*"))
                                    }
                                    ChipButton(
                                        label = if (isImportingEditedSrt) "导入中..." else "确认导入精修 SRT",
                                        selected = true,
                                        enabled = !isImportingEditedSrt && importSrtDraft.isNotBlank()
                                    ) {
                                        val content = importSrtDraft
                                        showImportSrtPanel = false
                                        onImportEditedSrt(currentEp.id, content)
                                    }
                                }
                            }
                        }
                        if (showCustomCoverPanel) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customCoverTitle,
                                    onValueChange = { customCoverTitle = it },
                                    label = { Text("合集封面主标题") },
                                    singleLine = true,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = customCoverSubtitle,
                                    onValueChange = { customCoverSubtitle = it },
                                    label = { Text("合集封面副标题") },
                                    singleLine = true,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = customCoverBadge,
                                    onValueChange = { customCoverBadge = it },
                                    label = { Text("合集封面角标文案") },
                                    singleLine = true,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    ChipButton(
                                        label = if (isGeneratingCustomCover) "生成封面中..." else "确认生成合集封面",
                                        selected = true,
                                        enabled = !isGeneratingCustomCover && customCoverTitle.isNotBlank()
                                    ) {
                                        showCustomCoverPanel = false
                                        onGenerateCustomLongFilmCover(
                                            customCoverTitle.trim(),
                                            customCoverSubtitle.trim(),
                                            customCoverBadge.trim()
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (isGeneratingBgm) "内置情绪 BGM（生成中...）" else "内置情绪 BGM（免版权）",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(BgmMoodPreset.entries, key = { it.name }) { preset ->
                                ChipButton(
                                    label = preset.uiLabel(),
                                    selected = selectedBgmPreset == preset && selectedBgmFile != null,
                                    enabled = !isGeneratingBgm && !isCopyingBgm
                                ) {
                                    if (!isGeneratingBgm) {
                                        scope.launch {
                                            isGeneratingBgm = true
                                            onStatusMessage("正在生成内置情绪 BGM：${preset.uiLabel()}...")
                                            try {
                                                val res = onGenerateBuiltInBgm(currentEp.id, preset)
                                                res.fold(
                                                    onSuccess = { file ->
                                                        selectedBgmFile = file
                                                        selectedBgmPreset = preset
                                                        scope.launch {
                                                            try {
                                                                onUpdateEpisodeBgmPath(currentEp.id, file.absolutePath)
                                                            } catch (e: CancellationException) {
                                                                throw e
                                                            } catch (e: Exception) {
                                                                onStatusMessage("BGM 已选用，但保存章节选择失败：${e.message}")
                                                            }
                                                        }
                                                        onStatusMessage("已选用内置情绪 BGM：${preset.uiLabel()}（支持人声闪避）")
                                                    },
                                                    onFailure = { err ->
                                                        onStatusMessage("内置情绪 BGM 生成失败：${err.message}")
                                                    }
                                                )
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                onStatusMessage("内置情绪 BGM 生成失败：${e.message}")
                                            } finally {
                                                isGeneratingBgm = false
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "BGM音量(人声闪避)",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "静音 0%" to 0.00f,
                                "轻柔 15%" to 0.15f,
                                "轻柔 20%" to 0.20f,
                                "标准 25%" to 0.25f,
                                "标准 30%" to 0.30f,
                                "浓郁 45%" to 0.45f
                            ).forEach { (label, level) ->
                                ChipButton(
                                    label = label,
                                    selected = kotlin.math.abs(bgmVolume - level) < 0.01f
                                ) { bgmVolume = level }
                            }
                        }
                    }

                }
            }
            item(key = "assemble_actions_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isMerging || mergeProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { (mergeProgress / 100f).coerceIn(0f, 1f) },
                            color = HuangguoColors.MangoGold,
                            trackColor = HuangguoColors.SurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(
                                1.dp,
                                if (reuseCachedIfUnchanged) HuangguoColors.MangoGold.copy(alpha = 0.4f) else HuangguoColors.BorderSubtle,
                                RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                reuseCachedIfUnchanged = !reuseCachedIfUnchanged
                                onStatusMessage(
                                    if (reuseCachedIfUnchanged) "已开启未变更渲染缓存复用" else "已关闭渲染缓存复用，本次将强制重渲"
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "复用未变更渲染缓存",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "输入未变时秒级复用上次成片",
                                color = HuangguoColors.TextMuted,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ChipButton(
                            label = if (reuseCachedIfUnchanged) "已开启" else "已关闭",
                            selected = reuseCachedIfUnchanged
                        ) {
                            reuseCachedIfUnchanged = !reuseCachedIfUnchanged
                            onStatusMessage(
                                if (reuseCachedIfUnchanged) "已开启未变更渲染缓存复用" else "已关闭渲染缓存复用，本次将强制重渲"
                            )
                        }
                    }

                    MangoGradientButton(
                        text = if (isMerging) "合成导出中..." else "合成导出 MP4",
                        enabled = readyClips.isNotEmpty() && !isMerging,
                        onClick = {
                            onAssemble(
                                currentEp.id,
                                burnSubtitles,
                                selectedBgmFile,
                                bgmVolume,
                                enableSuspenseEndCard,
                                enableChapterTitleCard,
                                selectedColorGrade,
                                watermarkText.trim(),
                                selectedQualityPreset,
                                reuseCachedIfUnchanged
                            )
                        },
                        icon = {
                            Icon(HuangguoIcons.MovieCreation, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .clickable(enabled = readyClips.isNotEmpty()) {
                                onPreviewSequence(
                                    readyClips.map { shot ->
                                        PreviewClip(
                                            shotId = shot.id,
                                            shotNumber = shot.shotIndex,
                                            videoPath = shot.localVideoPath,
                                            audioPath = shot.localAudioPath,
                                            dialogue = shot.dialogue,
                                            narration = shot.narration,
                                            trimStartMs = shot.trimStartMs,
                                            trimEndMs = shot.trimEndMs,
                                            durationMs = shot.durationSeconds * 1000L,
                                            audioDurationMs = shot.audioDurationMs,
                                            audioOffsetMs = shot.audioOffsetMs,
                                            transitionLabel = shot.transitionType.ifBlank { "切" },
                                            speakerName = characters.firstOrNull { it.id in shot.characterIds }?.name.orEmpty()
                                        )
                                    },
                                    selectedBgmFile?.absolutePath.orEmpty(),
                                    bgmVolume
                                )
                            }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(HuangguoIcons.VideoLibrary, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("时间轴连播预演", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }

                    if (currentEp.exportedVideoPath.isNotBlank() && File(currentEp.exportedVideoPath).exists()) {
                        Text(
                            text = "已导出成片：${File(currentEp.exportedVideoPath).name}",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 12.sp
                        )
                    }

                    if (qaReport != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.SurfaceDark)
                                .border(
                                    1.dp,
                                    if (qaReport.passed) HuangguoColors.EmeraldDone.copy(alpha = 0.5f) else Color(0xFFF59E0B).copy(alpha = 0.6f),
                                    RoundedCornerShape(12.dp)
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (qaReport.passed) "质检通过" else "质检警告",
                                    color = if (qaReport.passed) Color.White else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (qaReport.passed) HuangguoColors.EmeraldDone else Color(0xFFF59E0B))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                                val resText = if (qaReport.width > 0 && qaReport.height > 0) {
                                    "${qaReport.width}x${qaReport.height}"
                                } else {
                                    "未知分辨率"
                                }
                                Text(
                                    text = "时长 ${qaReport.durationMs}ms · $resText · ${formatQaFileSize(qaReport.fileSizeBytes)}",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            Text(
                                text = qaReport.summary,
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp
                            )
                            qaReport.issues.forEach { issue ->
                                Text(
                                    text = "• $issue",
                                    color = if (qaReport.passed) HuangguoColors.TextMuted else HuangguoColors.WarningInk,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    if (lastProjectBackup != null) {
                        Text(
                            text = "最近工程备份：${lastProjectBackup.filePath}（${lastProjectBackup.episodeCount}集 · ${lastProjectBackup.shotCount}镜）",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 11.sp
                        )
                    }


                }
            }
        } else {
            item(key = "empty_assemble_ep") {
                Text(
                    text = "暂无可合成剧集，请先在「剧本拆解」生成分集并出片",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditShotDialog(
    shot: StoryboardShot,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    onUploadLocalImage: suspend (File) -> Result<String>,
    onDismiss: () -> Unit,
    onSave: (StoryboardShot) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var visualPrompt by remember(shot.id) { mutableStateOf(shot.visualPrompt) }
    var dialogue by remember(shot.id) { mutableStateOf(shot.dialogue) }
    var narration by remember(shot.id) { mutableStateOf(shot.narration) }
    var firstFrameUrl by remember(shot.id) { mutableStateOf(shot.firstFrameUrl) }
    var keyframeLocalPath by remember(shot.id) { mutableStateOf(shot.keyframeLocalPath) }
    var uploadNotice by remember(shot.id) { mutableStateOf<String?>(null) }
    var isUploadingImage by remember(shot.id) { mutableStateOf(false) }
    var camera by remember(shot.id) { mutableStateOf(shot.cameraMovement) }
    var scale by remember(shot.id) { mutableStateOf(shot.scale) }
    var duration by remember(shot.id) { mutableIntStateOf(shot.durationSeconds) }
    var selectedCharIds by remember(shot.id) { mutableStateOf(shot.characterIds.toSet()) }
    var selectedSceneId by remember(shot.id) { mutableStateOf(shot.sceneId) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !isUploadingImage) {
            scope.launch {
                isUploadingImage = true
                uploadNotice = "正在读取相册图片..."
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val dest = File(context.cacheDir, "picked_frame_${System.currentTimeMillis()}.jpg")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        keyframeLocalPath = copied.absolutePath
                        uploadNotice = "已选相册图片，正在上传图床..."
                        val up = onUploadLocalImage(copied)
                        uploadNotice = up.fold(
                            onSuccess = { url ->
                                firstFrameUrl = url
                                "图床上传成功，已填入首帧 URL"
                            },
                            onFailure = { "已保存本地预览（${it.message}）" }
                        )
                    } else {
                        uploadNotice = "读取相册图片失败"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    uploadNotice = "图片处理失败：${e.message}"
                } finally {
                    isUploadingImage = false
                }
            }
        }
    }

    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismiss() }
            .padding(horizontal = 18.dp, vertical = 24.dp)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = HuangguoColors.SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("编辑镜 #${shot.shotIndex}", color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                OutlinedTextField(value = visualPrompt, onValueChange = { visualPrompt = it }, label = { Text("画面 Prompt 描述") }, minLines = 2, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = dialogue, onValueChange = { dialogue = it }, label = { Text("角色台词 (Dialogue)") }, singleLine = true, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = narration, onValueChange = { narration = it }, label = { Text("旁白 (Narration)") }, minLines = 2, maxLines = 4, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = firstFrameUrl, onValueChange = { firstFrameUrl = it }, label = { Text("首帧参考图 URL (图生视频选填)") }, singleLine = true, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChipButton(
                        label = if (isUploadingImage) "上传中..." else "从相册选首帧图并上传",
                        selected = false,
                        enabled = !isUploadingImage
                    ) {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    if (!uploadNotice.isNullOrBlank()) {
                        Text(uploadNotice.orEmpty(), color = HuangguoColors.MangoGold, fontSize = 10.sp)
                    }
                }
                Text("景别与运镜", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ShotScale.entries.forEach { s ->
                        ChipButton(s.label, scale == s) { scale = s }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CameraMovement.entries.forEach { c ->
                        ChipButton(c.label, camera == c) { camera = c }
                    }
                }
                if (characters.isNotEmpty()) {
                    Text("出场角色一致性绑定", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        characters.forEach { ch ->
                            val picked = ch.id in selectedCharIds
                            ChipButton(ch.name, picked) {
                                selectedCharIds = if (picked) selectedCharIds - ch.id else selectedCharIds + ch.id
                            }
                        }
                    }
                }
                if (scenes.isNotEmpty()) {
                    Text("绑定场景一致性资产", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton("不绑定", selectedSceneId.isBlank()) { selectedSceneId = "" }
                        scenes.forEach { sc ->
                            ChipButton(sc.name, selectedSceneId == sc.id) { selectedSceneId = sc.id }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("时长：", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    listOf(5, 6, 8, 10).forEach { sec ->
                        ChipButton("${sec}s", duration == sec) { duration = sec }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("取消", color = HuangguoColors.TextSecondary) }
                TextButton(onClick = {
                onSave(
                    shot.copy(
                        visualPrompt = visualPrompt,
                        dialogue = dialogue,
                        narration = narration,
                        firstFrameUrl = firstFrameUrl,
                        keyframeLocalPath = keyframeLocalPath,
                        sceneId = selectedSceneId,
                        cameraMovement = camera,
                        scale = scale,
                        durationSeconds = duration,
                        characterIds = selectedCharIds.toList()
                    )
                )
                }) {
                    Text("保存", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            }
        }
        }
    }
}

@Composable
private fun VideoSequencePreviewDialog(
    clips: List<PreviewClip>,
    aspectRatio: String,
    bgmPath: String,
    bgmVolume: Float,
    onAddQuickReviewNote: ((shotId: String, tag: ReviewIssueTag, comment: String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val validClips = remember(clips) { clips.filter { it.hasPlayableVideo() } }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(HuangguoColors.SurfaceDark)
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "分镜预演 (${validClips.size} 段连播)",
                color = HuangguoColors.MangoGold,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(10.dp))
            if (validClips.isEmpty()) {
                Text(
                    text = "没有可播放的本地分镜视频文件",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 32.dp)
                )
            } else {
                InlineCinemaPreviewPlaylist(
                    clips = validClips,
                    aspectRatio = aspectRatio,
                    title = "未渲染整集预演",
                    bgmPath = bgmPath,
                    bgmVolume = bgmVolume,
                    onAddQuickReviewNote = onAddQuickReviewNote,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onDismiss) {
                Text("关闭预演", color = HuangguoColors.TextPrimary)
            }
        }
    }
}

@Composable
private fun EpisodeQuickNavigatorBar(
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    onStatusMessage: (String) -> Unit = {},
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap()
) {
    var searchQuery by remember { mutableStateOf("") }
    val filteredEpisodes = remember(episodes, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            episodes
        } else {
            episodes.filter { ep ->
                ep.title.contains(q, ignoreCase = true) ||
                    "第${ep.episodeNumber}集".contains(q, ignoreCase = true) ||
                    "第${ep.episodeNumber}章".contains(q, ignoreCase = true) ||
                    ep.episodeNumber.toString() == q
            }
        }
    }
    val firstUnexportedEp = remember(episodes) {
        episodes.firstOrNull { it.exportedVideoPath.isBlank() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("章节快搜", fontSize = 12.sp, color = HuangguoColors.TextMuted) },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.weight(1f)
            )
            ChipButton(
                label = "跳至首个未成片章",
                selected = false,
                enabled = firstUnexportedEp != null
            ) {
                if (firstUnexportedEp != null) {
                    searchQuery = ""
                    onSelectEpisode(firstUnexportedEp.id)
                    onStatusMessage("已定位至首个未成片章：第${firstUnexportedEp.episodeNumber}集 ${firstUnexportedEp.title}")
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filteredEpisodes, key = { it.id }) { ep ->
                val epRow = episodeProgressById[ep.id]
                val epLabel = if (epRow != null && epRow.totalShots > 0) {
                    "第${ep.episodeNumber}集 (${epRow.completedShots}/${epRow.totalShots})"
                } else {
                    "第${ep.episodeNumber}集"
                }
                ChipButton(
                    label = epLabel,
                    selected = ep.id == selectedEpisodeId
                ) { onSelectEpisode(ep.id) }
            }
        }
    }
}

@Composable
private fun ChipButton(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = when {
            !enabled -> HuangguoColors.TextMuted
            selected -> Color.White
            else -> HuangguoColors.TextSecondary
        },
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected && enabled) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
private fun studioFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)

private val SUPPORTED_BGM_EXTENSIONS = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac")

/**
 * 解析本地配乐的目标扩展名：优先使用文件显示名，其次回退到 MIME 子类型。
 */
internal fun resolveBgmExtension(displayName: String?, mimeType: String?): String {
    val fromName = displayName
        ?.substringAfterLast('.', "")
        ?.trim()
        ?.lowercase(Locale.US)
        ?.takeIf { it in SUPPORTED_BGM_EXTENSIONS }
    if (fromName != null) return fromName

    return when (mimeType?.substringAfter('/', "")?.trim()?.lowercase(Locale.US).orEmpty()) {
        "mpeg", "mp3" -> "mp3"
        "wav", "wave", "x-wav" -> "wav"
        "mp4", "m4a", "x-m4a", "aac" -> "m4a"
        "ogg", "vorbis" -> "ogg"
        "flac", "x-flac" -> "flac"
        else -> "audio"
    }
}

private fun resolveImageModel(raw: String): Any? {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return null
    return if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true) ||
        trimmed.startsWith("file://", ignoreCase = true)
    ) {
        trimmed
    } else {
        File(trimmed)
    }
}

private fun BgmMoodPreset.uiLabel(): String = when (this) {
    BgmMoodPreset.TENSE_SUSPENSE -> "悬疑紧张"
    BgmMoodPreset.EPIC_REVENGE -> "战神燃向"
    BgmMoodPreset.SWEET_ROMANCE -> "甜宠钢琴"
    BgmMoodPreset.CYBER_PULSE -> "赛博脉冲"
}

private fun shareFileWithSystem(
    context: Context,
    file: File?,
    mimeType: String,
    chooserTitle: String,
    missingFileMessage: String,
    onStatusMessage: (String) -> Unit
) {
    if (file == null || !file.exists() || file.length() <= 0L) {
        onStatusMessage(missingFileMessage)
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(chooser)
    }.onFailure { err ->
        onStatusMessage("系统分享失败或暂无可用分享目标：${err.message ?: "未知错误"}")
    }
}

private fun formatQaFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatProductionCostCny(costCny: Double): String =
    if (costCny <= 0.0) "免费演练 ¥0.00" else String.format(Locale.US, "¥%.2f", costCny)

private fun formatEstimatedDuration(seconds: Int): String {
    val safeSec = seconds.coerceAtLeast(0)
    val mins = safeSec / 60
    val remSec = safeSec % 60
    return when {
        mins > 0 && remSec > 0 -> "${mins}分${remSec}秒"
        mins > 0 -> "${mins}分钟"
        else -> "${safeSec}秒"
    }
}

private val SFX_CUE_CYCLE = listOf("", "slap", "boom", "heartbeat", "shatter", "whoosh", "rain", "thunder", "sword", "footsteps", "door", "wind", "none")
private val TRANSITION_TYPE_CYCLE = listOf("cut", "flash_white", "fade_black")
private val NARRATOR_VOICE_PRESETS = listOf(
    "zh_male_calm" to "沉稳男声",
    "zh_female_warm" to "温润女声",
    "zh_male_magnetic" to "磁性解说",
    "zh_female_dramatic" to "悬疑女声"
)

@Composable
private fun EpisodeSnapshotsPanel(
    selectedEpisodeId: String,
    episodeSnapshots: List<EpisodeSnapshot>,
    snapshotLabelDraft: String,
    onSnapshotLabelDraftChange: (String) -> Unit,
    isSavingSnapshot: Boolean,
    isRestoringSnapshot: Boolean,
    onSaveSnapshot: (label: String) -> Unit,
    onRestoreSnapshot: (snapshotId: String) -> Unit,
    onDeleteSnapshot: (snapshotId: String) -> Unit
) {
    val snapDateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "分镜历史快照（最多保留 5 条）",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            ChipButton(
                label = if (isSavingSnapshot) "保存中..." else "保存当前快照",
                selected = true,
                enabled = !isSavingSnapshot && selectedEpisodeId.isNotBlank()
            ) {
                val lbl = snapshotLabelDraft.trim().ifBlank {
                    "快照 ${snapDateFmt.format(Date())}"
                }
                onSnapshotLabelDraftChange("")
                onSaveSnapshot(lbl)
            }
        }
        OutlinedTextField(
            value = snapshotLabelDraft,
            onValueChange = onSnapshotLabelDraftChange,
            label = { Text("快照备注（选填）") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        if (episodeSnapshots.isEmpty()) {
            Text(
                text = "暂无历史快照，点击「保存当前快照」留存当前分镜版本",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            episodeSnapshots.take(5).forEach { snap ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = snap.label.ifBlank { "版本快照" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${snapDateFmt.format(Date(snap.createdAt))} · ${snap.shotCount}镜 · ${snap.totalDurationSeconds}s",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.5.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ChipButton(
                            label = if (isRestoringSnapshot) "回滚中..." else "一键回滚",
                            selected = true,
                            enabled = !isRestoringSnapshot
                        ) {
                            onRestoreSnapshot(snap.id)
                        }
                        ChipButton(
                            label = "删除",
                            selected = false,
                            enabled = !isRestoringSnapshot
                        ) {
                            onDeleteSnapshot(snap.id)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchReplacePanel(
    selectedEpisodeId: String,
    batchFindText: String,
    onBatchFindTextChange: (String) -> Unit,
    batchReplaceText: String,
    onBatchReplaceTextChange: (String) -> Unit,
    batchReplaceScope: BatchReplaceFieldScope,
    onBatchReplaceScopeChange: (BatchReplaceFieldScope) -> Unit,
    batchReplaceWholeBook: Boolean,
    onBatchReplaceWholeBookChange: (Boolean) -> Unit,
    isBatchReplacing: Boolean,
    batchReplacePreview: BatchReplacePreview?,
    onPreviewBatchReplace: (episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope) -> Unit,
    onApplyBatchReplace: (episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "分镜文本批量查找替换",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChipButton(
                    label = "本集",
                    selected = !batchReplaceWholeBook
                ) { onBatchReplaceWholeBookChange(false) }
                ChipButton(
                    label = "全书",
                    selected = batchReplaceWholeBook
                ) { onBatchReplaceWholeBookChange(true) }
            }
        }
        OutlinedTextField(
            value = batchFindText,
            onValueChange = onBatchFindTextChange,
            label = { Text("查找词") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = batchReplaceText,
            onValueChange = onBatchReplaceTextChange,
            label = { Text("替换为") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BatchReplaceFieldScope.entries.forEach { scopeOption ->
                ChipButton(
                    label = scopeOption.label,
                    selected = batchReplaceScope == scopeOption
                ) {
                    onBatchReplaceScopeChange(scopeOption)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChipButton(
                label = if (isBatchReplacing) "处理中..." else "预览命中",
                selected = false,
                enabled = !isBatchReplacing && batchFindText.isNotEmpty()
            ) {
                val targetEpId = if (batchReplaceWholeBook) null else selectedEpisodeId.takeIf { it.isNotBlank() }
                onPreviewBatchReplace(targetEpId, batchFindText, batchReplaceText, batchReplaceScope)
            }
            ChipButton(
                label = if (isBatchReplacing) "替换中..." else "执行替换",
                selected = true,
                enabled = !isBatchReplacing && batchFindText.isNotEmpty()
            ) {
                val targetEpId = if (batchReplaceWholeBook) null else selectedEpisodeId.takeIf { it.isNotBlank() }
                onApplyBatchReplace(targetEpId, batchFindText, batchReplaceText, batchReplaceScope)
            }
        }
        batchReplacePreview?.let { preview ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "命中 ${preview.matchedShotCount} 镜（共 ${preview.totalOccurrences} 处）· 跳过已锁定 ${preview.skippedLockedShotCount} 镜",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                preview.samplePreviews.take(3).forEach { sample ->
                    Text(
                        text = "• $sample",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
