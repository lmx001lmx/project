package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.data.remote.BudgetExceededException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private class TurnaroundFailureGate(private val limit: Int) {
    private val streak = AtomicInteger()
    private val stopped = java.util.concurrent.atomic.AtomicBoolean(false)

    fun isStopped(): Boolean = stopped.get()

    fun recordSuccess() {
        if (!stopped.get()) streak.set(0)
    }

    fun recordFailure(): Boolean {
        if (!stopped.get() && streak.incrementAndGet() >= limit) stopped.set(true)
        return stopped.get()
    }
}

@Composable
internal fun ProjectStudioAssetsTabHost(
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
    onBatchGenerateCharactersAndScenes: suspend (projectId: String) -> Result<Pair<Int, Int>> = { Result.failure(UnsupportedOperationException("未配置批量定妆生图")) },
    onExtractStoryBible: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onBatchGenerateVisualAssets: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onBindCharacterRefImage: (suspend (characterId: String, imageFile: File) -> Result<CharacterAsset>)? = null,
    onBindSceneRefImage: (suspend (sceneId: String, imageFile: File) -> Result<SceneAsset>)? = null,
    onMergeCharacters: (suspend (projectId: String, sourceCharacterId: String, targetCharacterId: String) -> Result<CharacterAsset>)? = null,
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>>,
    unusedProjectAssets: UnusedProjectAssets?,
    onCleanupUnusedAssets: (suspend (projectId: String) -> Result<Int>)? = null,
    onDeriveSceneVariant: (suspend (projectId: String, sceneId: String, variantLabel: String) -> Result<SceneAsset>)? = null,
    wave2Actions: ProjectStudioWave2Actions,
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    onBatchGenerateTurnarounds: (() -> Unit)? = null,
    onOpenGlobalAssetLibrary: (() -> Unit)? = null,
    onSaveCharacterToGlobalLibrary: ((String) -> Unit)? = null,
    onOpenCharacterVariants: ((String) -> Unit)? = null,
    onSaveSceneToGlobalLibrary: ((String) -> Unit)? = null,
    onUpdateProjectSettings: suspend (String, String, String) -> Unit = { _, _, _ -> },
    onOpenGlobalStyle: (() -> Unit)? = null,
    imageMaxConcurrency: Int = 2,
    imageMaxConsecutiveFailures: Int = 4
) {
    val maxConsecutiveFailureLimit = imageMaxConsecutiveFailures.coerceIn(1, 20)
    var confirmBatchTurnarounds by remember(project.id) { mutableStateOf(false) }
    if (confirmBatchTurnarounds) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmBatchTurnarounds = false },
            title = { androidx.compose.material3.Text("补齐角色四视图？") },
            text = {
                androidx.compose.material3.Text(
                    "仅生成尚无四视图的角色，按绘图模型并发设置批量生成。单张失败会继续；连续失败达到 $maxConsecutiveFailureLimit 次或费用不足时停止新请求，已完成图片会保留。"
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirmBatchTurnarounds = false
                    val generator = wave2Actions.onGenerateCharacterTurnaround
                    val pending = characters.filter { it.id !in session.turnaroundCharacterIds }
                    if (generator != null && session.busyAssetActions.isEmpty() && !session.isBatchGeneratingAssets) {
                        val locks = pending.map { "turnaround:${it.id}" }.toSet()
                        session.busyAssetActions = session.busyAssetActions + locks
                        session.isBatchGeneratingAssets = true
                        scope.launch {
                            val failureGate = TurnaroundFailureGate(maxConsecutiveFailureLimit)
                            val semaphore = Semaphore(imageMaxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT))
                            val started = AtomicInteger()
                            val completedFiles = ConcurrentHashMap<String, File>()
                            try {
                                val outcomes = coroutineScope {
                                    pending.map { character ->
                                        async {
                                            semaphore.withPermit {
                                                if (failureGate.isStopped()) return@withPermit null
                                                val ordinal = started.incrementAndGet()
                                                session.statusBanner = "正在并发补齐四视图：${character.name}（$ordinal/${pending.size}）"
                                                try {
                                                    val file = generator(project.id, character.id).getOrThrow()
                                                    failureGate.recordSuccess()
                                                    completedFiles[character.id] = file
                                                    file
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: BudgetExceededException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    failureGate.recordFailure()
                                                    null
                                                }
                                            }
                                        }
                                    }.awaitAll()
                                }
                                val completed = outcomes.count { it != null }
                                val failed = pending.size - completed
                                session.statusBanner = when {
                                    failureGate.isStopped() ->
                                        "连续生图失败达到 ${maxConsecutiveFailureLimit} 次，已停止后续请求：成功 $completed 个，失败或跳过 $failed 个"
                                    failed > 0 -> "四视图批量生成结束：成功 $completed 个，失败 $failed 个"
                                    else -> "已补齐 $completed 个角色四视图"
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                session.statusBanner = "已完成 ${completedFiles.size} 个四视图，后续生成停止：${e.message ?: "未知错误"}"
                            } finally {
                                completedFiles.forEach { (characterId, file) ->
                                    session.turnaroundCharacterIds = session.turnaroundCharacterIds + characterId
                                    session.turnaroundFilePaths = session.turnaroundFilePaths +
                                        (characterId to file.absolutePath)
                                }
                                session.busyAssetActions = session.busyAssetActions - locks
                                session.isBatchGeneratingAssets = false
                            }
                        }
                    } else {
                        session.statusBanner = "请等待当前资产操作完成后再补齐四视图"
                    }
                }) { androidx.compose.material3.Text("开始生成") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmBatchTurnarounds = false }) { androidx.compose.material3.Text("取消") } }
        )
    }
    CharacterAssetsTab(
        projectId = project.id,
        characters = characters,
        scenes = scenes,
        busyAssetActions = session.busyAssetActions,
        storyBibleNotes = project.storyBibleNotes,
        isExtractingStoryBible = session.isExtractingStoryBible,
        onSaveStoryBible = { notes ->
            scope.launch {
                try {
                    onUpdateProjectSettings(project.id, project.aspectRatio, notes)
                    session.statusBanner = "全书设定圣经已保存"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "全书设定圣经保存失败：${e.message ?: "未知错误"}"
                }
            }
        },
        onExtractStoryBible = {
            val extractor = onExtractStoryBible
            if (extractor == null) {
                session.statusBanner = "当前环境暂未接入小说人物与场景自动提取服务"
            } else if (!session.isExtractingStoryBible) {
                session.isExtractingStoryBible = true
                scope.launch {
                    session.statusBanner = "正在分批提取原著中的人物与场景..."
                    try {
                        val res = extractor(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { (charCount, sceneCount) ->
                                if (charCount == 0) {
                                    "本批未新增角色，新增 $sceneCount 个场景。已入库的角色会跳过，可继续提取后续章节或手动添加角色。"
                                } else {
                                    "新增 $charCount 个待确认角色、$sceneCount 个场景。请对照原著核对姓名。"
                                }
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
            if (lockKey !in session.busyAssetActions && !session.isBatchGeneratingAssets) {
                session.busyAssetActions = session.busyAssetActions + lockKey
                scope.launch {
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
            if (lockKey !in session.busyAssetActions && !session.isBatchGeneratingAssets) {
                session.busyAssetActions = session.busyAssetActions + lockKey
                scope.launch {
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
            if (lockKey !in session.busyAssetActions && !session.isBatchGeneratingAssets) {
                session.busyAssetActions = session.busyAssetActions + lockKey
                scope.launch {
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
        isBatchGeneratingAssets = session.isBatchGeneratingAssets,
        isMergingCharacters = session.isMergingCharacters,
        onMergeCharacters = { sourceCharId, targetCharId ->
            val merger = onMergeCharacters
            if (merger == null) {
                session.statusBanner = "当前环境暂未接入合并重复角色服务"
            } else if (!session.isMergingCharacters) {
                session.isMergingCharacters = true
                scope.launch {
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
        onBatchGenerateVisualAssets = {
            if (!session.isBatchGeneratingAssets) {
                session.isBatchGeneratingAssets = true
                scope.launch {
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
                session.statusBanner = "当前环境暂未接入角色参考图导入服务"
            } else {
                val lockKey = "char_ref_img:$charId"
                if (lockKey !in session.busyAssetActions && !session.isBatchGeneratingAssets) {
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
        },
        onBindSceneRefImage = { sceneId, imageFile ->
            val binder = onBindSceneRefImage
            if (binder == null) {
                session.statusBanner = "当前环境暂未接入场景参考图导入服务"
            } else {
                val lockKey = "scene_ref_img:$sceneId"
                if (lockKey !in session.busyAssetActions && !session.isBatchGeneratingAssets) {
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
        },
        characterAppearanceIndex = characterAppearanceIndex,
        unusedProjectAssets = unusedProjectAssets,
        isCleaningUnusedAssets = session.isCleaningUnusedAssets,
        onCleanupUnusedAssets = {
            val cleaner = onCleanupUnusedAssets
            if (cleaner == null) {
                session.statusBanner = "当前环境暂未接入未引用资产清理服务"
            } else if (!session.isCleaningUnusedAssets) {
                session.isCleaningUnusedAssets = true
                scope.launch {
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
                if (lockKey !in session.busyAssetActions && !session.isBatchGeneratingAssets) {
                    session.busyAssetActions = session.busyAssetActions + lockKey
                    scope.launch {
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
                session.statusBanner = "当前环境暂未接入四视图设定表生成服务"
            } else {
                val lockKey = "turnaround:$charId"
                if (lockKey !in session.busyAssetActions && !session.isBatchGeneratingAssets) {
                    session.busyAssetActions = session.busyAssetActions + lockKey
                    scope.launch {
                        session.statusBanner = "正在生成角色四视图设定表..."
                        try {
                            val res = generator(project.id, charId)
                            session.statusBanner = res.fold(
                                onSuccess = { file ->
                                    session.turnaroundCharacterIds = session.turnaroundCharacterIds + charId
                                    session.turnaroundFilePaths = session.turnaroundFilePaths + (charId to file.absolutePath)
                                    "四视图设定表已生成：${file.name}"
                                },
                                onFailure = { err -> "生成四视图设定表失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "生成四视图设定表失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyAssetActions = session.busyAssetActions - lockKey
                        }
                    }
                }
            }
        },
        characterAnalyticsSummary = wave3Actions.characterAnalyticsSummary,
        onStatusMessage = { msg -> session.statusBanner = msg },
        turnaroundFilePaths = session.turnaroundFilePaths,
        onBatchGenerateTurnarounds = onBatchGenerateTurnarounds ?: wave2Actions.onGenerateCharacterTurnaround?.let {
            { confirmBatchTurnarounds = true }
        },
        onOpenGlobalAssetLibrary = onOpenGlobalAssetLibrary,
        onSaveCharacterToGlobalLibrary = onSaveCharacterToGlobalLibrary,
        onOpenCharacterVariants = onOpenCharacterVariants,
        onSaveSceneToGlobalLibrary = onSaveSceneToGlobalLibrary,
        onOpenGlobalStyle = onOpenGlobalStyle
    )

}
