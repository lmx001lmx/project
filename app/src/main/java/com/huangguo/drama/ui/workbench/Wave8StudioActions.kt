package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.EpisodeAssemblyOptions
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.ReframeMode
import java.io.File

/**
 * Wave-8 工作室 UI 动作回调聚合包。
 *
 * 沿用 [ProjectStudioWave2Actions] / [ProjectStudioWave3Actions] 的独立动作对象模式，
 * 将 Wave-8 的 17 项分镜编排、批量操作、单镜重塑、全局检索、重构图、自包含导出与后台连制回调
 * 打包为单一参数透传，避免 `MainActivity` / `ProjectStudioScreen` 参数与字节码膨胀触发
 * `MethodTooLargeException`。
 */
data class StudioWave8Actions(
    val onSplitShot: suspend (shotId: String) -> Result<Pair<StoryboardShot, StoryboardShot>> = NOOP_SPLIT_SHOT,
    val onMergeWithNextShot: suspend (firstShotId: String, secondShotId: String) -> Result<StoryboardShot> = NOOP_MERGE_WITH_NEXT_SHOT,
    val onMoveShot: suspend (episodeId: String, shotId: String, targetIndex: Int) -> Result<Unit> = NOOP_MOVE_SHOT,
    val onBatchLockShots: suspend (shotIds: Collection<String>, locked: Boolean) -> Result<Int> = NOOP_BATCH_LOCK_SHOTS,
    val onBatchChangeProvider: suspend (episodeId: String, shotIds: Collection<String>, providerId: String, modelName: String) -> Result<Int> = NOOP_BATCH_CHANGE_PROVIDER,
    val onBatchChangeDuration: suspend (episodeId: String, shotIds: Collection<String>, durationSeconds: Int) -> Result<Int> = NOOP_BATCH_CHANGE_DURATION,
    val onBatchDeleteShots: suspend (episodeId: String, shotIds: Collection<String>) -> Result<Int> = NOOP_BATCH_DELETE_SHOTS,
    val onRollbackLipSync: suspend (shotId: String) -> Result<StoryboardShot> = NOOP_ROLLBACK_LIP_SYNC,
    val onImportShotAudio: suspend (shotId: String, audioFile: File) -> Result<StoryboardShot> = NOOP_IMPORT_SHOT_AUDIO,
    val onOpenGlobalSearch: () -> Unit = NOOP_OPEN_GLOBAL_SEARCH,
    val onOpenSingleShotRewrite: (shotId: String) -> Unit = NOOP_OPEN_SINGLE_SHOT_REWRITE,
    val onOpenProjectModelRouting: (projectId: String) -> Unit = NOOP_OPEN_PROJECT_MODEL_ROUTING,
    val onReframeEpisodeVideo: suspend (
        episodeId: String,
        targetWidth: Int,
        targetHeight: Int,
        mode: ReframeMode,
        horizontalOffsetFraction: Float
    ) -> Result<File> = NOOP_REFRAME_EPISODE_VIDEO,
    val onExportFcpXmlZip: suspend (episodeId: String) -> Result<File> = NOOP_EXPORT_FCPXML_ZIP,
    val onEnqueueBackgroundAssemble: suspend (episodeId: String, burnSubtitles: Boolean) -> String = NOOP_ENQUEUE_BACKGROUND_ASSEMBLE,
    val onEnqueueBackgroundMergeLongFilm: suspend (projectId: String, episodeIds: List<String>) -> String = NOOP_ENQUEUE_BACKGROUND_MERGE_LONG_FILM,
    val onBatchArchiveEpisodes: suspend (projectId: String, episodeIds: List<String>, archiveFormat: String) -> Result<File> = NOOP_BATCH_ARCHIVE_EPISODES,
    val onRenderEpisode: (suspend (String, Boolean, EpisodeAssemblyOptions, File?, (Int) -> Unit) -> Result<String>)? = null,
    val onQueueEpisodeRender: (suspend (String, Boolean, EpisodeAssemblyOptions) -> String)? = null
) {

    /**
     * 诊断辅助：检查当前动作包是否挂载了至少一个非默认（非 noop）的自定义业务回调。
     */
    fun hasAnyCustomHandler(): Boolean =
        onSplitShot !== NOOP_SPLIT_SHOT ||
            onMergeWithNextShot !== NOOP_MERGE_WITH_NEXT_SHOT ||
            onMoveShot !== NOOP_MOVE_SHOT ||
            onBatchLockShots !== NOOP_BATCH_LOCK_SHOTS ||
            onBatchChangeProvider !== NOOP_BATCH_CHANGE_PROVIDER ||
            onBatchChangeDuration !== NOOP_BATCH_CHANGE_DURATION ||
            onBatchDeleteShots !== NOOP_BATCH_DELETE_SHOTS ||
            onRollbackLipSync !== NOOP_ROLLBACK_LIP_SYNC ||
            onImportShotAudio !== NOOP_IMPORT_SHOT_AUDIO ||
            onOpenGlobalSearch !== NOOP_OPEN_GLOBAL_SEARCH ||
            onOpenSingleShotRewrite !== NOOP_OPEN_SINGLE_SHOT_REWRITE ||
            onOpenProjectModelRouting !== NOOP_OPEN_PROJECT_MODEL_ROUTING ||
            onReframeEpisodeVideo !== NOOP_REFRAME_EPISODE_VIDEO ||
            onExportFcpXmlZip !== NOOP_EXPORT_FCPXML_ZIP ||
            onEnqueueBackgroundAssemble !== NOOP_ENQUEUE_BACKGROUND_ASSEMBLE ||
            onEnqueueBackgroundMergeLongFilm !== NOOP_ENQUEUE_BACKGROUND_MERGE_LONG_FILM ||
            onBatchArchiveEpisodes !== NOOP_BATCH_ARCHIVE_EPISODES || onRenderEpisode != null || onQueueEpisodeRender != null

    companion object {
        private val NOOP_SPLIT_SHOT: suspend (String) -> Result<Pair<StoryboardShot, StoryboardShot>> = {
            Result.failure(UnsupportedOperationException("未配置拆分分镜回调"))
        }

        private val NOOP_MERGE_WITH_NEXT_SHOT: suspend (String, String) -> Result<StoryboardShot> = { _, _ ->
            Result.failure(UnsupportedOperationException("未配置合并相邻分镜回调"))
        }

        private val NOOP_MOVE_SHOT: suspend (String, String, Int) -> Result<Unit> = { _, _, _ ->
            Result.failure(UnsupportedOperationException("未配置分镜重排回调"))
        }

        private val NOOP_BATCH_LOCK_SHOTS: suspend (Collection<String>, Boolean) -> Result<Int> = { _, _ ->
            Result.success(0)
        }

        private val NOOP_BATCH_CHANGE_PROVIDER: suspend (String, Collection<String>, String, String) -> Result<Int> = { _, _, _, _ ->
            Result.success(0)
        }

        private val NOOP_BATCH_CHANGE_DURATION: suspend (String, Collection<String>, Int) -> Result<Int> = { _, _, _ ->
            Result.success(0)
        }

        private val NOOP_BATCH_DELETE_SHOTS: suspend (String, Collection<String>) -> Result<Int> = { _, _ ->
            Result.success(0)
        }

        private val NOOP_ROLLBACK_LIP_SYNC: suspend (String) -> Result<StoryboardShot> = {
            Result.failure(UnsupportedOperationException("未配置口型同步回滚回调"))
        }

        private val NOOP_IMPORT_SHOT_AUDIO: suspend (String, File) -> Result<StoryboardShot> = { _, _ ->
            Result.failure(UnsupportedOperationException("未配置导入分镜自定义音频回调"))
        }

        private val NOOP_OPEN_GLOBAL_SEARCH: () -> Unit = {}

        private val NOOP_OPEN_SINGLE_SHOT_REWRITE: (String) -> Unit = {}

        private val NOOP_OPEN_PROJECT_MODEL_ROUTING: (String) -> Unit = {}

        private val NOOP_REFRAME_EPISODE_VIDEO: suspend (String, Int, Int, ReframeMode, Float) -> Result<File> = { _, _, _, _, _ ->
            Result.failure(UnsupportedOperationException("未配置剧集视频重构图回调"))
        }

        private val NOOP_EXPORT_FCPXML_ZIP: suspend (String) -> Result<File> = {
            Result.failure(UnsupportedOperationException("未配置 FCPXML 媒体包导出回调"))
        }

        private val NOOP_ENQUEUE_BACKGROUND_ASSEMBLE: suspend (String, Boolean) -> String = { _, _ -> "" }

        private val NOOP_ENQUEUE_BACKGROUND_MERGE_LONG_FILM: suspend (String, List<String>) -> String = { _, _ -> "" }

        private val NOOP_BATCH_ARCHIVE_EPISODES: suspend (String, List<String>, String) -> Result<File> = { _, _, _ ->
            Result.failure(UnsupportedOperationException("未配置多集批量归档回调"))
        }

        private val NOOP_INSTANCE = StudioWave8Actions()

        /**
         * 返回全默认空实现实例，便于预览、单测或未接线场景安全占位。
         */
        fun noop(): StudioWave8Actions = NOOP_INSTANCE
    }
}
