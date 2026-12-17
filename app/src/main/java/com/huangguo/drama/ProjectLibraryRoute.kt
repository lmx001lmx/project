package com.huangguo.drama

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ProjectLifecycleRecord
import com.huangguo.drama.data.ProjectTemplateManager
import com.huangguo.drama.data.createProjectFromStyleTemplate
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.data.projectLifecycleStore
import com.huangguo.drama.data.purgeTrashedProjectIfUnchanged
import com.huangguo.drama.data.restoreTrashedProject
import com.huangguo.drama.data.trashLock
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import com.huangguo.drama.work.BatchGenerationScheduler
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Composable
internal fun ProjectLibraryRoute(
    repository: DramaRepository,
    scope: CoroutineScope,
    projects: List<DramaProject>,
    availableStyleTemplates: List<Pair<String, String>>,
    projectProgressMap: Map<String, Pair<Int, Int>>,
    projectShotProgress: Map<String, ProjectShotProgressRow>,
    library: ProjectLibraryState,
    notices: MutableState<String?>,
    onOpenProject: (String) -> Unit,
    onGoToModelHub: () -> Unit
) {
    val context = LocalContext.current
    var backgroundNotice by notices
    val pendingLifecycle = library.pendingLifecycle
    var lifecycleRecords by library.records
    var isCreatingProject by library.creating

    fun updateLifecycleRecord(errorLabel: String, mutate: com.huangguo.drama.data.ProjectLifecycleStore.() -> Unit) {
        scope.launch {
            runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    val store = repository.projectLifecycleStore(context.filesDir)
                    store.mutate()
                    store.loadAll()
                }
            }.onSuccess { updated ->
                lifecycleRecords = updated
            }.onFailure { err ->
                backgroundNotice = err.message ?: errorLabel
            }
        }
    }
    fun changeLifecycle(id: String, success: String, pause: Boolean = false, change: suspend () -> Unit) {
        if (!pendingLifecycle.add(id)) return
        scope.launch {
            try {
                withContext(Dispatchers.IO) { change() }
                backgroundNotice = success
                if (pause) {
                    runCatchingCancellable { BatchGenerationScheduler.pauseTrashedProject(context, repository, id) }
                        .onFailure { backgroundNotice = "$success，请检查后台任务暂停状态" }
                }
                lifecycleRecords = withContext(Dispatchers.IO) { repository.projectLifecycleStore(context.filesDir).loadAll() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backgroundNotice = "项目操作或列表刷新失败：${e.message ?: "请重试"}"
            } finally { pendingLifecycle.remove(id) }
        }
    }
    fun createAndStart(title: String, genre: com.huangguo.drama.domain.model.DramaGenre, logline: String,
                       style: String, providerId: String, ratio: String = "") {
        if (isCreatingProject) return
        isCreatingProject = true
        scope.launch {
            try {
                val created = repository.createProject(title, genre, logline, style, "")
                var stage = "生图服务保存"
                runCatchingCancellable {
                    if (providerId.isNotBlank()) withContext(Dispatchers.IO) {
                        repository.projectModelRoutingStore.saveRouting(
                            ProjectModelRoutingConfig(projectId = created.id, imageProviderId = providerId)
                        )
                    }
                    stage = "生产设置保存"
                    if (ratio.isNotBlank() && ratio != created.aspectRatio) repository.updateProjectProductionSettings(
                        created.id, ratio, created.storyBibleNotes
                    )
                    stage = "首次剧本生成"
                    repository.generateScriptAndStoryboard(created.id, logline, 2, 4)
                }.onFailure { backgroundNotice = "《${created.title}》已创建，${stage}失败：${it.message ?: "请在本项目重试"}" }
                onOpenProject(created.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backgroundNotice = "创建未完成：${e.message ?: "请检查项目列表"}"
            } finally {
                isCreatingProject = false
            }
        }
    }

    suspend fun deleteProjectOrNotify(id: String): Boolean =
        runCatchingCancellable { repository.deleteProject(id) }.onFailure { error ->
            Toast.makeText(context, "删除项目失败：${error.message ?: "请稍后重试"}", Toast.LENGTH_LONG).show()
        }.isSuccess

    val imageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    WorkbenchProjectsScreen(
        projects = projects,
        configuredImageProviderId = imageConfig.takeIf { it.isReadyForRemote() }?.providerType?.id.orEmpty(),
        onOpenProject = { projectId ->
            if (projectId.isNotBlank()) onOpenProject(projectId)
        },
        onCreateProject = { title, genre, logline, style, providerId ->
            createAndStart(title, genre, logline, style, providerId)
        },
        onDeleteProject = { id ->
            scope.launch { deleteProjectOrNotify(id) }
        },
        onGoToModelHub = onGoToModelHub,
        onImportProjectBackup = { backupFile ->
            repository.importProjectBackupJson(backupFile)
        },
        onCreateProjectWithAspectRatio = { title, genre, logline, style, providerId, aspectRatio ->
            createAndStart(title, genre, logline, style, providerId, aspectRatio)
        },
        onDuplicateProject = { projId ->
            repository.duplicateProject(projId)
        },
        onImportPortableZip = { zipFile ->
            repository.importPortableProjectZip(zipFile)
        },
        projectProgressMap = projectProgressMap,
        onUpdateProjectMetadata = { projectId, title, genre, aspectRatio ->
            repository.updateProjectMetadata(projectId, title, genre, aspectRatio)
        },
        projectShotProgress = projectShotProgress,
        availableTemplates = availableStyleTemplates,
        onCreateProjectWithTemplate = { title, templateId ->
            if (!isCreatingProject) {
                scope.launch {
                    isCreatingProject = true
                    try {
                        val templatesDir = File(context.filesDir, "templates")
                        val allTemplates = withContext(Dispatchers.IO) {
                            ProjectTemplateManager.builtInTemplates() +
                                ProjectTemplateManager.listSavedTemplates(templatesDir)
                        }
                        val matchedTemplate = allTemplates.firstOrNull { it.templateId == templateId }
                            ?: ProjectTemplateManager.builtInTemplates().first()
                        val created = repository.createProjectFromStyleTemplate(
                            title = title,
                            template = matchedTemplate,
                            baseDir = context.filesDir,
                        )
                        onOpenProject(created.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (error: Exception) {
                        backgroundNotice = "模板建项失败：${error.message ?: "请检查模板"}"
                    } finally {
                        isCreatingProject = false
                    }
                }
            }
        },
        lifecycleRecords = lifecycleRecords.orEmpty(),
        onTogglePinProject = { projectId, pinned ->
            updateLifecycleRecord("置顶状态保存失败，请重试") { setPinned(projectId, pinned) }
        },
        onToggleArchiveProject = { projectId, archived ->
            updateLifecycleRecord("归档状态保存失败，请重试") { setArchived(projectId, archived) }
        },
        onSoftDeleteProject = { projectId ->
            changeLifecycle(projectId, "项目已移入回收站", pause = true) {
                trashLock(projectId).withLock {
                    check(repository.observeProject(projectId).first() != null) { "项目不存在" }
                    repository.projectLifecycleStore(context.filesDir).softDeleteProject(projectId)
                }
            }
        },
        onRestoreProject = { projectId ->
            changeLifecycle(projectId, "项目已恢复") {
                repository.restoreTrashedProject(context.filesDir, projectId)
            }
        },
        onPurgeTrashedProject = { projectId ->
            val candidate = lifecycleRecords?.get(projectId)
            changeLifecycle(projectId, "项目已彻底删除") {
                check(candidate != null && repository.purgeTrashedProjectIfUnchanged(context.filesDir, candidate)) { "回收站状态已变化" }
            }
        },
        onUpdateProjectTags = { projectId, tags ->
            updateLifecycleRecord("标签保存失败，请重试") { setTags(projectId, tags) }
        },
        onImportNovelDocx = { inputStream, defaultTitle, genre, aspectRatio, narratorVoiceId ->
            repository.importNovelDocxAsProject(inputStream, defaultTitle, genre, aspectRatio, narratorVoiceId)
        },
        onImportNovelMarkdown = { rawText, defaultTitle, genre, aspectRatio, narratorVoiceId ->
            repository.importNovelMarkdownAsProject(rawText, defaultTitle, genre, aspectRatio, narratorVoiceId)
        },
        onImportNovelFileAsProject = { file, defaultTitle, genre, aspectRatio, _ ->
            importNovelFileCreatingProject(
                repository = repository,
                file = file,
                defaultTitle = defaultTitle,
                genre = genre,
                aspectRatio = aspectRatio,
                providerId = ""
            )
        },
    )
}

// Retain in-flight operations when navigating away from the project list.
internal class ProjectLibraryState {
    val pendingLifecycle = mutableSetOf<String>()
    val creating = mutableStateOf(false)
    val records = mutableStateOf<Map<String, ProjectLifecycleRecord>?>(null)
}
