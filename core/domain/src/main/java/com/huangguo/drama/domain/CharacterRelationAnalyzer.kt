package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot

data class CharacterCoOccurrence(
    val partnerId: String,
    val partnerName: String,
    val sharedShotCount: Int
)

data class CharacterFrequencyStat(
    val characterId: String,
    val characterName: String,
    val shotCount: Int,
    val episodeCount: Int,
    val topPartners: List<CharacterCoOccurrence>,
    val partners: List<CharacterCoOccurrence> = topPartners,
    val shotsByEpisode: Map<String, Int> = emptyMap()
)

data class CharacterCastAnalytics(
    val totalShots: Int,
    val rankedCharacters: List<CharacterFrequencyStat>,
    val unusedCharacterIds: List<String>,
    val unusedCharacterNames: List<String>,
    val summaryText: String
)

data class ComicPanelCast(val chapterId: String, val names: List<String>, val characterIds: List<String> = emptyList())

object CharacterRelationAnalyzer {
    private data class Appearance(val episodeId: String, val characterIds: List<String>)

    private const val MAX_TOP_PARTNERS = 3
    private const val MAX_SUMMARY_LEAD_CHARACTERS = 2

    fun analyze(
        characters: List<CharacterAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>
    ): CharacterCastAnalytics = aggregate(
        characters, shots.map { Appearance(it.episodeId, it.characterIds) },
        episodes.map { it.id }.toSet(), emptyMap(), "镜"
    )

    fun analyzeComic(characters: List<CharacterAsset>, panels: List<ComicPanelCast>): CharacterCastAnalytics {
        val uniqueCharacters = characters.distinctBy { it.id }
        val uniqueNameIndex = CharacterNameMatcher.buildUniqueNameIndex(uniqueCharacters)
        val usedIds = uniqueCharacters.mapTo(mutableSetOf()) { it.id }
        val extraIds = mutableMapOf<String, String>()
        val appearances = panels.map { panel ->
            val ids = panel.names.mapNotNull { raw ->
                val name = raw.trim()
                if (name.isBlank() || name == "旁白") return@mapNotNull null
                val key = CharacterNameMatcher.normalizeDedupKey(name)
                uniqueNameIndex[key] ?: extraIds.getOrPut(name) {
                    var id = "comic:${extraIds.size}"
                    while (!usedIds.add(id)) id += "_"
                    id
                }
            }
            Appearance(panel.chapterId, ids + panel.characterIds)
        }
        return aggregate(characters, appearances, emptySet(), extraIds.entries.associate { it.value to it.key }, "格")
    }

    private fun aggregate(
        characters: List<CharacterAsset>,
        shots: List<Appearance>,
        knownEpisodeIds: Set<String>,
        extraNames: Map<String, String>,
        unit: String
    ): CharacterCastAnalytics {
        val uniqueCharacters = characters.distinctBy { it.id }
        val nameById = uniqueCharacters.associate { it.id to it.name.ifBlank { it.id } }

        val shotCounts = mutableMapOf<String, Int>()
        val episodeCounts = mutableMapOf<String, MutableMap<String, Int>>()
        val coOccurrences = mutableMapOf<String, MutableMap<String, Int>>()

        for (shot in shots) {
            val distinctCharacterIds = shot.characterIds
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()

            if (distinctCharacterIds.isEmpty()) continue

            val episodeKey = shot.episodeId.trim().takeIf {
                it.isNotEmpty() && (knownEpisodeIds.isEmpty() || it in knownEpisodeIds)
            }

            for (charId in distinctCharacterIds) {
                shotCounts[charId] = (shotCounts[charId] ?: 0) + 1
                if (episodeKey != null) {
                    val counts = episodeCounts.getOrPut(charId) { mutableMapOf() }
                    counts[episodeKey] = (counts[episodeKey] ?: 0) + 1
                }
            }

            if (distinctCharacterIds.size >= 2) {
                for (i in distinctCharacterIds.indices) {
                    val primaryId = distinctCharacterIds[i]
                    val partnerMap = coOccurrences.getOrPut(primaryId) { mutableMapOf() }
                    for (j in distinctCharacterIds.indices) {
                        if (i == j) continue
                        val partnerId = distinctCharacterIds[j]
                        partnerMap[partnerId] = (partnerMap[partnerId] ?: 0) + 1
                    }
                }
            }
        }

        val allTrackedIds = nameById.keys + shotCounts.keys
        fun displayName(id: String) = nameById[id] ?: extraNames[id] ?: id

        val rankedCharacters = allTrackedIds
            .map { charId ->
                val charName = displayName(charId)
                val partnerCounts = coOccurrences[charId].orEmpty()
                val partners = partnerCounts.entries
                    .map { (partnerId, sharedCount) ->
                        CharacterCoOccurrence(
                            partnerId = partnerId,
                            partnerName = displayName(partnerId),
                            sharedShotCount = sharedCount
                        )
                    }
                    .sortedWith(
                        compareByDescending<CharacterCoOccurrence> { it.sharedShotCount }
                            .thenBy { it.partnerId }
                            .thenBy { it.partnerName }
                    )

                CharacterFrequencyStat(
                    characterId = charId,
                    characterName = charName,
                    shotCount = shotCounts[charId] ?: 0,
                    episodeCount = episodeCounts[charId]?.size ?: 0,
                    topPartners = partners.take(MAX_TOP_PARTNERS),
                    partners = partners,
                    shotsByEpisode = episodeCounts[charId].orEmpty()
                )
            }
            .sortedWith(
                compareByDescending<CharacterFrequencyStat> { it.shotCount }
                    .thenByDescending { it.episodeCount }
                    .thenBy { it.characterName }
                    .thenBy { it.characterId }
            )

        val unusedCharacters = uniqueCharacters.filter { (shotCounts[it.id] ?: 0) == 0 }
        val unusedCharacterIds = unusedCharacters.map { it.id }
        val unusedCharacterNames = unusedCharacters.map { it.name.ifBlank { it.id } }

        val summaryText = buildSummaryText(
            totalShots = shots.size,
            rankedCharacters = rankedCharacters,
            unusedCount = unusedCharacterIds.size,
            hasCast = uniqueCharacters.isNotEmpty(),
            unit = unit
        )

        return CharacterCastAnalytics(
            totalShots = shots.size,
            rankedCharacters = rankedCharacters,
            unusedCharacterIds = unusedCharacterIds,
            unusedCharacterNames = unusedCharacterNames,
            summaryText = summaryText
        )
    }

    private fun buildSummaryText(
        totalShots: Int,
        rankedCharacters: List<CharacterFrequencyStat>,
        unusedCount: Int,
        hasCast: Boolean,
        unit: String
    ): String {
        val parts = mutableListOf<String>()
        parts += "共分析 $totalShots $unit"

        val leads = rankedCharacters
            .filter { it.shotCount > 0 }
            .take(MAX_SUMMARY_LEAD_CHARACTERS)
        if (leads.isNotEmpty()) {
            val leadText = leads.joinToString("、") { "${it.characterName}(${it.shotCount}$unit)" }
            parts += "主力角色：$leadText"
        }

        if (unusedCount > 0) {
            parts += "$unusedCount 个角色暂未出场"
        } else if (hasCast && totalShots > 0) {
            parts += "全员均已出场"
        }

        return parts.joinToString(" · ")
    }
}
