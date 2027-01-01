package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelCapabilityRegistry
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.ensureActive

internal data class BookShotMatch(val shot: StoryboardShot, val label: String)

internal fun bookShotMatches(
    shots: List<StoryboardShot>,
    numbers: Map<String, Int>,
    agnes: Boolean,
    overrides: Set<String>,
    agnesModelNames: Set<String> = emptySet()
): List<BookShotMatch> = shots.mapNotNull { shot ->
    val number = numbers[shot.episodeId] ?: return@mapNotNull null
    val reason = if (agnes) {
        val rendered = shot.keyframeLocalPath.isNotBlank() && (
            ImageModelCapabilityRegistry.isAgnesImage(shot.modelName) ||
                shot.modelName.trim().lowercase() in agnesModelNames
            )
        when {
            rendered && shot.id in overrides -> "成图和指定模型均为 Agnes"
            rendered -> "成图使用 Agnes"
            shot.id in overrides -> "已指定 Agnes"
            else -> return@mapNotNull null
        }
    } else {
        if (shot.status != ShotStatus.FAILED) return@mapNotNull null
        "生成失败"
    }
    BookShotMatch(shot, "第${number}章 · 镜 #${shot.shotIndex} · $reason")
}.sortedWith(compareBy({ numbers[it.shot.episodeId] }, { it.shot.shotIndex }))

@Composable
internal fun BookShotDialog(
    episodes: List<Episode>, shots: List<StoryboardShot>, actions: ShotModelActions?, agnes: Boolean,
    onDismiss: () -> Unit, onJump: (StoryboardShot) -> Unit
) {
    val numbers = remember(episodes) { episodes.associate { it.id to it.episodeNumber } }
    val profiles = remember(actions?.models) { actions?.models.orEmpty().filter { it.isAgnes }.map { it.id }.toSet() }
    val agnesModelNames = remember(actions?.models) {
        actions?.models.orEmpty().filter { it.isAgnes }.map { it.model.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    }
    val loader = actions?.loadChapterDirections
    var overrides by remember { mutableStateOf(emptySet<String>()) }
    var progress by remember { mutableStateOf("") }
    LaunchedEffect(agnes, profiles, numbers, actions?.chapterRevision, loader != null) {
        overrides = emptySet()
        progress = ""
        if (!agnes || profiles.isEmpty() || loader == null) return@LaunchedEffect
        // Read private manifests only while the user is searching for overrides.
        val matches = mutableSetOf<String>()
        var failures = 0
        numbers.keys.forEachIndexed { index, id ->
            ensureActive()
            progress = "正在读取单镜设置 ${index + 1}/${numbers.size}"
            loader(id).fold(
                onSuccess = { settings -> settings.forEach { (shotId, value) ->
                    if (value.profileId in profiles) matches.add(shotId)
                } },
                onFailure = { failures++ }
            )
        }
        overrides = matches
        progress = if (failures > 0) "$failures 章设置读取失败，结果可能不完整" else ""
    }
    val matches = remember(shots, numbers, agnes, overrides, agnesModelNames) {
        bookShotMatches(shots, numbers, agnes, overrides, agnesModelNames)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text((if (agnes) "全书 Agnes" else "全书失败") + " · ${matches.size} 镜") },
        text = {
            Column {
                if (progress.isNotEmpty()) Text(progress)
                if (matches.isEmpty() && progress.isEmpty()) Text("没有符合条件的分镜")
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(matches, key = { it.shot.id }) { match ->
                        TextButton(onClick = { onJump(match.shot) }, modifier = Modifier.fillMaxWidth()) {
                            Text(match.label)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
