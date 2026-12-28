package com.huangguo.drama.ui.agent

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.comic.ComicStudioCallbacks
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val blue = Color(0xff2563eb)
private val node = RoundedCornerShape(10.dp)

@Composable
internal fun ProjectTimeline(projectId: String?, characters: List<CharacterAsset>, episodes: List<Episode>,
    studio: ComicStudioCallbacks, edit: () -> Unit) {
    var data by remember(projectId) { mutableStateOf<CharacterTimeline?>(null) }
    var error by remember(projectId) { mutableStateOf<String?>(null) }
    LaunchedEffect(projectId, characters, episodes) {
        error = null
        try {
            data = withContext(Dispatchers.IO) {
                characterTimeline(characters, episodes, studio.loadProjectShots().filter { it.projectId == projectId },
                    studio.loadAllProjectChapters().filter { it.projectId == projectId },
                    studio.loadComicBible()?.takeIf { it.projectId == projectId })
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            error = "图谱读取失败 · ${failure.message}"
        }
    }
    val snapshot = data
    when {
        error != null -> Text(error.orEmpty(), color = HuangguoColors.ErrorInk)
        snapshot == null -> Text("正在统计出场分格…")
        snapshot.cast.isEmpty() -> Text("建立角色或漫画分格后，可在这里核对同框关系与出场章节。")
        else -> CharacterTimelineView(snapshot, edit)
    }
}

@Composable
fun CharacterTimelineView(data: CharacterTimeline, edit: () -> Unit) {
    val byId = remember(data) { data.cast.associateBy { it.characterId } }
    var selected by remember(data) { mutableStateOf(data.cast.firstOrNull()?.characterId) }
    val focus = byId[selected] ?: return
    var page by remember(focus) { mutableIntStateOf(0) }
    val partners = focus.partners.drop(page * 4).take(4)
    val rows = listOf(focus) + partners.mapNotNull { byId[it.partnerId] }
    var chapter by remember(data) { mutableStateOf(data.chapters.firstOrNull { it.toString() in focus.shotsByEpisode }
        ?: data.chapters.firstOrNull()) }
    val timelineScroll = rememberLazyListState()
    LaunchedEffect(chapter, data) {
        val index = data.chapters.indexOf(chapter)
        if (index >= 0 && timelineScroll.layoutInfo.visibleItemsInfo.none { it.index == index }) {
            timelineScroll.scrollToItem(index)
        }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp), contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("人物关系 · 同框次数", fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(data.cast, key = { it.characterId }) { person ->
                    Text(person.characterName, Modifier.background(if (person == focus) blue.copy(alpha = .13f)
                        else HuangguoColors.InsetSurface, node).clickable { selected = person.characterId }.padding(12.dp))
                }
            }
            Text("${focus.characterName} · ${focus.episodeCount} 章出场 ${focus.shotCount} 次 · 同框 ${focus.partners.size} 人")
        }
        item {
            if (partners.isEmpty()) Text("尚无同框记录") else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).border(2.dp, blue, node).padding(10.dp), contentAlignment = Alignment.Center) {
                        Text(focus.characterName, fontWeight = FontWeight.Bold)
                    }
                    Canvas(Modifier.width(48.dp).height(52.dp * partners.size)) {
                        val maxShared = focus.partners.maxOfOrNull { it.sharedShotCount }?.coerceAtLeast(1) ?: 1
                        partners.forEachIndexed { i, other ->
                            val end = Offset(size.width, size.height * (i + .5f) / partners.size)
                            val share = (other.sharedShotCount.toFloat() / maxShared).coerceIn(0f, 1f)
                            drawLine(blue, Offset(0f, size.height / 2), end, (1 + 3 * share).dp.toPx())
                            drawCircle(blue, 4.dp.toPx(), end)
                        }
                    }
                    Column(Modifier.weight(1.35f)) {
                        for (other in partners) {
                            Box(Modifier.fillMaxWidth().height(52.dp).clickable { selected = other.partnerId }.padding(start = 10.dp),
                                contentAlignment = Alignment.CenterStart) {
                                Text("${other.partnerName} · ${other.sharedShotCount} 次", maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (focus.partners.size > 4) Row {
                    TextButton(enabled = page > 0, onClick = { page-- }) { Text("上一组") }
                    TextButton(enabled = page * 4 + 4 < focus.partners.size, onClick = { page++ }) { Text("下一组") }
                }
            }
        }
        item {
            Text("章节出场热力图", fontWeight = FontWeight.Bold)
            Text("按原章统计，主版漫画优先，缺少漫画时取剧本。每格或每镜计一次，含发言人。", fontSize = 12.sp)
            Text("浅至深 0–${data.peak} 次 · — 暂无分镜 · 横滑选章", fontSize = 12.sp)
            Row {
                Column(Modifier.width(90.dp)) {
                    Label("原章")
                    rows.forEach { Label(it.characterName) }
                }
                LazyRow(Modifier.weight(1f), state = timelineScroll) {
                    items(data.chapters, key = { it }) { number ->
                        Column(Modifier.width(52.dp)) {
                            Label("$number")
                            for (person in rows) {
                                val count = if (number in data.source) person.shotsByEpisode[number.toString()] ?: 0 else null
                                val ratio = (count ?: 0).toFloat() / data.peak.coerceAtLeast(1)
                                val fill = blue.copy(alpha = ratio).compositeOver(Color.White)
                                val value = count?.toString() ?: "—"
                                val outline = if (number == chapter && person == focus) Modifier.border(2.dp, HuangguoColors.TextPrimary, node) else Modifier
                                Box(Modifier.size(52.dp).padding(2.dp).then(outline).background(fill, node)
                                    .semantics { contentDescription = "${person.characterName} 第${number}章 ${count?.let { "$it 次" } ?: "暂无分镜"}" }
                                    .clickable { selected = person.characterId; chapter = number }, contentAlignment = Alignment.Center) {
                                    Text(value, color = if (fill.luminance() < .179f) Color.White else Color.Black, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            chapter?.let { number ->
                val count = focus.shotsByEpisode[number.toString()] ?: 0
                Text("第${number}章 · ${focus.characterName} · ${data.source[number]?.let { "$it $count 次" } ?: "暂无分镜"}", fontWeight = FontWeight.Bold)
                if (data.source[number] == "漫画" && count > 0) {
                    val matches = data.outfits(focus.characterName, number)
                    Text(matches.joinToString("\n").ifBlank { "本章未匹配锁定服装" })
                }
            }
            val scopes = data.scopes(focus.characterName)
            if (scopes.isNotBlank()) Text("锁定区间 · $scopes", fontSize = 13.sp)
            TextButton(onClick = edit) { Text("编辑服装与适用区间") }
        }
    }
}

@Composable
private fun Label(text: String) {
    Box(Modifier.fillMaxWidth().height(52.dp), contentAlignment = Alignment.Center) {
        Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
    }
}
