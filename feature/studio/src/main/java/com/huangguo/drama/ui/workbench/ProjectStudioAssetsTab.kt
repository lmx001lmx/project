package com.huangguo.drama.ui.workbench

import android.media.MediaPlayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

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
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    onBatchGenerateTurnarounds: (() -> Unit)? = null,
    onOpenGlobalAssetLibrary: (() -> Unit)? = null,
    onSaveCharacterToGlobalLibrary: ((String) -> Unit)? = null,
    onOpenCharacterVariants: ((String) -> Unit)? = null,
    onSaveSceneToGlobalLibrary: ((String) -> Unit)? = null
) {
    var turnaroundFilePaths by remember(project.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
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
                session.statusBanner = "当前环境暂未接入角色参考图导入服务"
            } else {
                val lockKey = "char_ref_img:$charId"
                if (lockKey !in session.busyAssetActions) {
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
                if (lockKey !in session.busyAssetActions) {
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
                                val previousPlayer = session.activeVoicePlayer
                                session.activeVoicePlayer = null
                                if (previousPlayer != null) {
                                    runCatching { previousPlayer.setOnPreparedListener(null) }
                                    runCatching { previousPlayer.setOnCompletionListener(null) }
                                    runCatching { previousPlayer.setOnErrorListener(null) }
                                    runCatching { previousPlayer.release() }
                                }
                                val mp = MediaPlayer()
                                session.activeVoicePlayer = mp
                                try {
                                    mp.setDataSource(audioFile.absolutePath)
                                    mp.setOnPreparedListener { player ->
                                        if (session.activeVoicePlayer !== player) {
                                            runCatching { player.release() }
                                            return@setOnPreparedListener
                                        }
                                        runCatching { player.start() }.onFailure {
                                            runCatching { player.release() }
                                            if (session.activeVoicePlayer === player) {
                                                session.activeVoicePlayer = null
                                            }
                                        }
                                    }
                                    mp.setOnCompletionListener { player ->
                                        runCatching { player.release() }
                                        if (session.activeVoicePlayer === player) {
                                            session.activeVoicePlayer = null
                                        }
                                    }
                                    mp.setOnErrorListener { player, _, _ ->
                                        runCatching { player.release() }
                                        if (session.activeVoicePlayer === player) {
                                            session.activeVoicePlayer = null
                                        }
                                        true
                                    }
                                    mp.prepareAsync()
                                } catch (_: Exception) {
                                    runCatching { mp.release() }
                                    if (session.activeVoicePlayer === mp) {
                                        session.activeVoicePlayer = null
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
                                    turnaroundFilePaths = turnaroundFilePaths + (charId to file.absolutePath)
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
        isAutoCastingVoices = session.isAutoCastingVoices,
        characterAnalyticsSummary = wave3Actions.characterAnalyticsSummary,
        onAutoCastVoices = {
            val caster = wave3Actions.onAutoCastVoices
            if (caster == null) {
                session.statusBanner = "当前环境暂未接入智能分角配音服务"
            } else if (!session.isAutoCastingVoices) {
                scope.launch {
                    session.isAutoCastingVoices = true
                    session.statusBanner = "正在执行智能分角配音..."
                    try {
                        caster(project.id).fold(
                            onSuccess = { count -> session.statusBanner = "已完成 $count 个角色的智能分角配音！" },
                            onFailure = { err -> session.statusBanner = "智能分角配音失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "智能分角配音失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isAutoCastingVoices = false
                    }
                }
            }
        },
        onStatusMessage = { msg -> session.statusBanner = msg },
        turnaroundFilePaths = turnaroundFilePaths,
        onBatchGenerateTurnarounds = onBatchGenerateTurnarounds,
        onOpenGlobalAssetLibrary = onOpenGlobalAssetLibrary,
        onSaveCharacterToGlobalLibrary = onSaveCharacterToGlobalLibrary,
        onOpenCharacterVariants = onOpenCharacterVariants,
        onSaveSceneToGlobalLibrary = onSaveSceneToGlobalLibrary
    )

}
