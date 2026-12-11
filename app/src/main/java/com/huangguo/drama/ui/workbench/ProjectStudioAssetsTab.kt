package com.huangguo.drama.ui.workbench

import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import java.util.UUID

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
    isAutoCastingVoices: Boolean = false,
    characterAnalyticsSummary: String = "",
    onAutoCastVoices: () -> Unit = {},
    onStatusMessage: (String) -> Unit,
    turnaroundFilePaths: Map<String, String> = emptyMap(),
    onBatchGenerateTurnarounds: (() -> Unit)? = null,
    onOpenGlobalAssetLibrary: (() -> Unit)? = null,
    onSaveCharacterToGlobalLibrary: ((String) -> Unit)? = null,
    onOpenCharacterVariants: ((String) -> Unit)? = null,
    onSaveSceneToGlobalLibrary: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var storyBibleDraft by remember(projectId, storyBibleNotes) { mutableStateOf(storyBibleNotes) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showAddSceneDialog by remember { mutableStateOf(false) }
    var previewTurnaroundChar by remember { mutableStateOf<CharacterAsset?>(null) }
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
                ChipButton(
                    label = if (isAutoCastingVoices) "智能分角配音中..." else "一键智能分角配音",
                    selected = false,
                    enabled = !isAutoCastingVoices && characters.isNotEmpty()
                ) {
                    onAutoCastVoices()
                }
                if (onBatchGenerateTurnarounds != null) {
                    ChipButton(
                        label = "一键补齐三视图",
                        selected = false,
                        enabled = !isBatchGeneratingAssets && characters.isNotEmpty()
                    ) {
                        onBatchGenerateTurnarounds()
                    }
                }
                if (onOpenGlobalAssetLibrary != null) {
                    ChipButton(
                        label = "从全局库导入",
                        selected = false,
                        enabled = true
                    ) {
                        onOpenGlobalAssetLibrary()
                    }
                }
            }
            if (characterAnalyticsSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = characterAnalyticsSummary,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp
                    )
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
                                .then(
                                    if (hasTurnaround) {
                                        Modifier
                                            .border(
                                                1.dp,
                                                HuangguoColors.EmeraldDone.copy(alpha = 0.45f),
                                                RoundedCornerShape(6.dp)
                                            )
                                            .clickable { previewTurnaroundChar = char }
                                    } else {
                                        Modifier
                                    }
                                )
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
                        if (onSaveCharacterToGlobalLibrary != null) {
                            ChipButton(
                                label = "存入全局库",
                                selected = false,
                                enabled = true
                            ) {
                                onSaveCharacterToGlobalLibrary(char.id)
                            }
                        }
                        if (onOpenCharacterVariants != null) {
                            ChipButton(
                                label = "视觉变体",
                                selected = false,
                                enabled = true
                            ) {
                                onOpenCharacterVariants(char.id)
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
                        if (onSaveSceneToGlobalLibrary != null) {
                            ChipButton(
                                label = "存入全局库",
                                selected = false,
                                enabled = true
                            ) {
                                onSaveSceneToGlobalLibrary(sc.id)
                            }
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

    val turnaroundPreviewTarget = previewTurnaroundChar
    if (turnaroundPreviewTarget != null) {
        val explicitTurnaroundPath = turnaroundFilePaths[turnaroundPreviewTarget.id]
        var turnaroundModel by remember(
            turnaroundPreviewTarget.id,
            explicitTurnaroundPath,
            turnaroundPreviewTarget.referenceImageUrl
        ) { mutableStateOf<Any?>(null) }
        LaunchedEffect(
            turnaroundPreviewTarget.id,
            explicitTurnaroundPath,
            turnaroundPreviewTarget.referenceImageUrl
        ) {
            val filesDir = withContext(Dispatchers.IO) { context.filesDir }
            turnaroundModel = resolveTurnaroundImageModel(
                filesDir = filesDir,
                character = turnaroundPreviewTarget,
                explicitPath = explicitTurnaroundPath
            )
        }
        val turnaroundBusy = "turnaround:${turnaroundPreviewTarget.id}" in busyAssetActions
        AlertDialog(
            onDismissRequest = { previewTurnaroundChar = null },
            containerColor = HuangguoColors.SurfaceDark,
            title = {
                Text(
                    text = "${turnaroundPreviewTarget.name} · 三视图设定表",
                    color = HuangguoColors.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (turnaroundModel != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            AsyncImage(
                                model = turnaroundModel,
                                contentDescription = "${turnaroundPreviewTarget.name}三视图设定表",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    } else {
                        Text(
                            text = "未找到本地三视图文件，可点击「重新生成」刷新设定表。",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Text(
                        text = "正面 / 侧颜 / 背面多角度一致性锚定参考图",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !turnaroundBusy,
                    onClick = {
                        val charId = turnaroundPreviewTarget.id
                        previewTurnaroundChar = null
                        onGenerateCharacterTurnaround(charId)
                    }
                ) {
                    Text(
                        text = if (turnaroundBusy) "生成中..." else "重新生成",
                        color = HuangguoColors.MangoGold,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { previewTurnaroundChar = null }) {
                    Text("关闭", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

internal suspend fun resolveTurnaroundImageModel(
    filesDir: File,
    character: CharacterAsset,
    explicitPath: String?
): Any? = withContext(Dispatchers.IO) {
    val explicit = explicitPath?.trim().orEmpty()
    if (explicit.isNotEmpty()) {
        val file = File(explicit)
        if (file.exists() && file.isFile) return@withContext file
    }
    val safeCharId = character.id
        .trim()
        .replace(Regex("[^a-zA-Z0-9_-]"), "_")
        .ifBlank { "character" }
    val localSheet = File(File(filesDir, "character_turnarounds"), "$safeCharId.png")
    if (localSheet.exists() && localSheet.isFile) return@withContext localSheet
    resolveImageModel(character.referenceImageUrl)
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
