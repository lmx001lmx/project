package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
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
    val topPartners: List<CharacterCoOccurrence>
)

data class CharacterCastAnalytics(
    val totalShots: Int,
    val rankedCharacters: List<CharacterFrequencyStat>,
    val unusedCharacterIds: List<String>,
    val unusedCharacterNames: List<String>,
    val summaryText: String
)

object CharacterRelationAnalyzer {

    private const val MAX_TOP_PARTNERS = 3
    private const val MAX_SUMMARY_LEAD_CHARACTERS = 2

    fun analyze(
        characters: List<CharacterAsset>,
        episodes: List<Episode>,
        shots: List<StoryboardShot>
    ): CharacterCastAnalytics {
        val uniqueCharacters = characters.distinctBy { it.id }
        val nameById = uniqueCharacters.associate { it.id to it.name.ifBlank { it.id } }
        val knownEpisodeIds = episodes.map { it.id }.toSet()

        val shotCounts = mutableMapOf<String, Int>()
        val episodeSets = mutableMapOf<String, MutableSet<String>>()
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
                    episodeSets.getOrPut(charId) { mutableSetOf() }.add(episodeKey)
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

        val allTrackedIds = buildList {
            addAll(uniqueCharacters.map { it.id })
            for (appearedId in shotCounts.keys) {
                if (appearedId !in nameById) {
                    add(appearedId)
                }
            }
        }

        val rankedCharacters = allTrackedIds
            .map { charId ->
                val charName = nameById[charId] ?: charId
                val partnerCounts = coOccurrences[charId].orEmpty()
                val topPartners = partnerCounts.entries
                    .map { (partnerId, sharedCount) ->
                        CharacterCoOccurrence(
                            partnerId = partnerId,
                            partnerName = nameById[partnerId] ?: partnerId,
                            sharedShotCount = sharedCount
                        )
                    }
                    .sortedWith(
                        compareByDescending<CharacterCoOccurrence> { it.sharedShotCount }
                            .thenBy { it.partnerName }
                            .thenBy { it.partnerId }
                    )
                    .take(MAX_TOP_PARTNERS)

                CharacterFrequencyStat(
                    characterId = charId,
                    characterName = charName,
                    shotCount = shotCounts[charId] ?: 0,
                    episodeCount = episodeSets[charId]?.size ?: 0,
                    topPartners = topPartners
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
            hasCast = uniqueCharacters.isNotEmpty()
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
        hasCast: Boolean
    ): String {
        val parts = mutableListOf<String>()
        parts += "共分析 $totalShots 镜"

        val leads = rankedCharacters
            .filter { it.shotCount > 0 }
            .take(MAX_SUMMARY_LEAD_CHARACTERS)
        if (leads.isNotEmpty()) {
            val leadText = leads.joinToString("、") { "${it.characterName}(${it.shotCount}镜)" }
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
