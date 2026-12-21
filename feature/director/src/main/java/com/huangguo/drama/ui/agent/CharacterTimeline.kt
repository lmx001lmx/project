package com.huangguo.drama.ui.agent

import com.huangguo.drama.comic.*
import com.huangguo.drama.domain.CharacterFrequencyStat
import com.huangguo.drama.domain.CharacterRelationAnalyzer
import com.huangguo.drama.domain.ComicPanelCast
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot

class CharacterTimeline(
    val cast: List<CharacterFrequencyStat>,
    val chapters: List<Int>,
    val source: Map<Int, String>,
    private val clothing: Map<Pair<String, Int>, List<String>>,
    private val wardrobe: Map<String, ComicCharacterBibleEntry>
) {
    val peak = cast.maxOfOrNull { it.shotsByEpisode.values.maxOrNull() ?: 0 } ?: 0
    fun scopes(name: String) = wardrobe[name.trim()]?.takeIf { it.locked }?.outfits.orEmpty()
        .filter { it.scope.isNotBlank() }.joinToString(" · ") { "${it.name} ${it.scope}" }
    fun outfits(name: String, number: Int) = clothing[name.trim() to number].orEmpty()
}

/** One column per source chapter. A primary comic supersedes its Room adaptation. */
fun characterTimeline(
    characters: List<CharacterAsset>, episodes: List<Episode>, shots: List<StoryboardShot>,
    editions: List<ComicChapter>, bible: ComicBibleState?
): CharacterTimeline {
    val numbers = episodes.associate { it.id to it.episodeNumber }
    val primary = editions.filter { it.isPrimaryEdition }.sortedBy { it.subEpisodeIndex ?: 0 }
    val chapters = (numbers.values + primary.map { it.parentChapterNumber ?: it.chapterNumber }).distinct().sorted()
    val panels = mutableListOf<ComicPanelCast>()
    val source = mutableMapOf<Int, String>()
    val wardrobe = bible?.characters.orEmpty().associateBy { it.characterName.trim() }
    val clothing = mutableMapOf<Pair<String, Int>, MutableList<String>>()
    for (chapter in primary) {
        val number = chapter.parentChapterNumber ?: chapter.chapterNumber
        val matches = mutableMapOf<Pair<String, ComicCharacterOutfit>, MutableList<Int>>()
        for (panel in chapter.panels.sortedBy { it.panelIndex }) {
            source[number] = "漫画"
            val speakers = panel.bubbles.filter { it.type != ComicBubbleType.SFX && it.type != ComicBubbleType.NARRATION }
                .map { it.speaker }
            panels += ComicPanelCast(number.toString(), panel.characterNames + speakers)
            for (name in panel.characterNames.map { it.trim() }.distinct()) {
                val outfit = wardrobe[name]?.outfitAt(number, panel.panelIndex + 1) ?: continue
                matches.getOrPut(name to outfit) { mutableListOf() }.add(panel.panelIndex + 1)
            }
        }
        for ((key, indexes) in matches) {
            val (name, outfit) = key
            val part = chapter.subEpisodeIndex?.let { "分话 $it · " }.orEmpty()
            clothing.getOrPut(name to number) { mutableListOf() }
                .add("$part${outfit.name}（${outfit.scope.ifBlank { "默认" }}）· 第${ranges(indexes)}格")
        }
    }
    for (shot in shots) {
        val number = numbers[shot.episodeId] ?: continue
        if (source[number] == "漫画") continue
        source[number] = "剧本"
        panels += ComicPanelCast(number.toString(), emptyList(), shot.characterIds)
    }
    val cast = CharacterRelationAnalyzer.analyzeComic(characters, panels).rankedCharacters
    return CharacterTimeline(cast, chapters, source, clothing, wardrobe)
}

private fun ranges(sorted: List<Int>) = buildList<String> {
    var first = sorted.first()
    sorted.forEachIndexed { index, value ->
        if (sorted.getOrNull(index + 1) != value + 1) {
            add(if (first == value) "$value" else "$first–$value")
            first = sorted.getOrNull(index + 1) ?: value
        }
    }
}.joinToString("、")
