package com.huangguo.drama.domain

import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import java.util.Locale

enum class SearchScopeFilter(val label: String) {
    ALL("全部"),
    DIALOGUE("台词/旁白"),
    VISUAL_PROMPT("画面提示词"),
    CHARACTER_OR_SCENE("角色/场景"),
    PENDING("待生成"),
    FAILED("生成失败"),
    HAS_REVIEW_NOTE("含批注")
}

data class ComicSearchPanel(
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val panelId: String,
    val panelNumber: Int,
    val dialogue: String,
    val visualPrompt: String,
    val charactersAndScene: String,
    val pending: Boolean,
    val failed: Boolean,
    val statusLabel: String,
    val cameraAngle: String = "",
    val failureReason: String = "",
    val reviewNote: String = "",
    val hasReviewNote: Boolean = reviewNote.isNotBlank()
)

data class ShotSearchHit(
    val episodeId: String,
    val episodeNumber: Int,
    val episodeTitle: String,
    val shotId: String,
    val shotNumber: Int,
    val matchedFieldLabel: String,
    val snippet: String,
    val statusLabel: String,
    val hasReviewNote: Boolean,
    val isComic: Boolean = false
)

/**
 * 漫画分格与分镜的跨章节检索。
 *
 * 支持中英文大小写不敏感子串与多词联合检索，覆盖台词、旁白、画面提示词、
 * 景别/画面动作、角色与场景名/ID、章节标题及导演审片批注，并生成紧凑的命中上下文摘要。
 */
object ProjectGlobalSearchEngine {

    private const val DEFAULT_SNIPPET_MAX_LENGTH = 96
    private const val SNIPPET_LEAD_CONTEXT = 28
    private val WHITESPACE_REGEX = Regex("\\s+")

    private data class SearchField(
        val label: String,
        val displayText: String,
        val matchText: String = displayText
    )

    fun searchProjectShots(
        episodes: List<Episode>,
        shotsByEpisodeId: Map<String, List<StoryboardShot>>,
        reviewNotesByShotId: Map<String, String> = emptyMap(),
        query: String,
        filter: SearchScopeFilter = SearchScopeFilter.ALL,
        maxResults: Int = 100,
        characterNamesById: Map<String, String> = emptyMap(),
        sceneNamesById: Map<String, String> = emptyMap(),
        comicPanels: List<ComicSearchPanel> = emptyList()
    ): List<ShotSearchHit> {
        if (maxResults <= 0 || (episodes.isEmpty() && comicPanels.isEmpty())) return emptyList()

        val normalizedQuery = query.trim()
        val tokens = tokenizeQuery(normalizedQuery)
        val allowsEmptyQueryBrowse = filter == SearchScopeFilter.PENDING ||
            filter == SearchScopeFilter.FAILED ||
            filter == SearchScopeFilter.HAS_REVIEW_NOTE

        if (tokens.isEmpty() && !allowsEmptyQueryBrowse) {
            return emptyList()
        }

        val sortedEpisodes = episodes.sortedWith(
            compareBy<Episode> { it.episodeNumber }.thenBy { it.id }
        )

        val hits = ArrayList<ShotSearchHit>(minOf(maxResults, 32))

        for (panel in comicPanels) {
            val panelHasReviewNote = panel.hasReviewNote || panel.reviewNote.isNotBlank()
            if ((filter == SearchScopeFilter.HAS_REVIEW_NOTE && !panelHasReviewNote) ||
                (filter == SearchScopeFilter.PENDING && !panel.pending) ||
                (filter == SearchScopeFilter.FAILED && !panel.failed)) continue
            val dialogue = SearchField("气泡", panel.dialogue)
            val visual = SearchField("画面提示词", panel.visualPrompt)
            val cast = SearchField("角色/场景", panel.charactersAndScene)
            val camera = panel.cameraAngle.takeIf { it.isNotBlank() }?.let {
                SearchField("分镜景别", it.trim())
            }
            val failure = panel.failureReason.takeIf { it.isNotBlank() }?.let {
                SearchField("失败原因", it.trim())
            }
            val review = panel.reviewNote.takeIf { it.isNotBlank() }?.let {
                SearchField("审片批注", it.trim())
            }
            val chapter = SearchField("章节", panel.chapterTitle)
            val fields = when (filter) {
                SearchScopeFilter.DIALOGUE -> listOf(dialogue)
                SearchScopeFilter.VISUAL_PROMPT -> listOfNotNull(visual, camera)
                SearchScopeFilter.CHARACTER_OR_SCENE -> listOf(cast)
                SearchScopeFilter.HAS_REVIEW_NOTE -> listOfNotNull(
                    review, dialogue, visual, cast, camera, chapter, failure
                )
                SearchScopeFilter.FAILED -> listOfNotNull(
                    failure, review, dialogue, visual, cast, camera, chapter
                )
                else -> listOfNotNull(
                    dialogue, visual, cast, camera, review, chapter, failure
                )
            }
            val match = if (tokens.isEmpty()) {
                val (label, text) = when (filter) {
                    SearchScopeFilter.HAS_REVIEW_NOTE -> "审片批注" to panel.reviewNote
                    SearchScopeFilter.FAILED -> if (panel.failureReason.isNotBlank()) {
                        "失败原因" to panel.failureReason
                    } else {
                        "生成失败" to fields.firstOrNull { it.displayText.isNotBlank() }?.displayText.orEmpty()
                    }
                    else -> panel.statusLabel to
                        fields.firstOrNull { it.displayText.isNotBlank() }?.displayText.orEmpty()
                }
                label to buildBoundedSnippet(text, normalizedQuery, tokens)
            } else matchFields(fields, normalizedQuery, tokens) ?: continue
            hits += ShotSearchHit(
                episodeId = panel.chapterId, episodeNumber = panel.chapterNumber,
                episodeTitle = panel.chapterTitle, shotId = panel.panelId, shotNumber = panel.panelNumber,
                matchedFieldLabel = match.first, snippet = match.second, statusLabel = panel.statusLabel,
                hasReviewNote = panelHasReviewNote, isComic = true
            )
            if (hits.size >= maxResults) return hits
        }

        for (episode in sortedEpisodes) {
            val episodeShots = shotsByEpisodeId[episode.id].orEmpty()
                .sortedWith(compareBy<StoryboardShot> { it.shotIndex }.thenBy { it.id })

            for (shot in episodeShots) {
                val reviewNote = reviewNotesByShotId[shot.id]?.trim().orEmpty()
                val hasReviewNote = reviewNote.isNotEmpty()

                if (!passesStatusOrAttributeFilter(shot, hasReviewNote, filter)) {
                    continue
                }

                val candidateFields = buildCandidateFields(
                    episode = episode,
                    shot = shot,
                    reviewNote = reviewNote,
                    filter = filter,
                    characterNamesById = characterNamesById,
                    sceneNamesById = sceneNamesById
                )

                val matchResult = if (tokens.isEmpty()) {
                    buildBrowseSummary(shot, reviewNote, filter)
                } else {
                    matchFields(
                        fields = candidateFields,
                        fullQuery = normalizedQuery,
                        tokens = tokens
                    )
                } ?: continue

                hits += ShotSearchHit(
                    episodeId = episode.id,
                    episodeNumber = episode.episodeNumber,
                    episodeTitle = episode.title,
                    shotId = shot.id,
                    shotNumber = shot.shotIndex,
                    matchedFieldLabel = matchResult.first,
                    snippet = matchResult.second,
                    statusLabel = shot.status.label,
                    hasReviewNote = hasReviewNote
                )

                if (hits.size >= maxResults) {
                    return hits
                }
            }
        }

        return hits
    }

    /**
     * 将 [ShotReviewNote] 列表聚合为按 `shotId` 索引的检索文本映射。
     */
    fun buildReviewNotesMap(
        notes: List<ShotReviewNote>,
        includeResolved: Boolean = true
    ): Map<String, String> {
        if (notes.isEmpty()) return emptyMap()
        return notes
            .asSequence()
            .filter { includeResolved || !it.resolved }
            .filter { it.shotId.isNotBlank() && it.comment.isNotBlank() }
            .groupBy { it.shotId }
            .mapValues { (_, shotNotes) ->
                shotNotes.joinToString(separator = " · ") { note ->
                    "[${note.tag.label}] ${note.comment.trim()}"
                }
            }
    }

    fun buildCharacterNamesMap(characters: List<CharacterAsset>): Map<String, String> =
        characters.associate { it.id to it.name }

    fun buildSceneNamesMap(scenes: List<SceneAsset>): Map<String, String> =
        scenes.associate { it.id to it.name }

    fun formatEpisodeShotBadge(episodeNumber: Int, shotNumber: Int): String =
        "EP%02d · 镜%02d".format(
            Locale.US,
            episodeNumber.coerceAtLeast(0),
            shotNumber.coerceAtLeast(0)
        )

    fun tokenizeQuery(rawQuery: String): List<String> {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return emptyList()
        return trimmed
            .split(WHITESPACE_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
    }

    internal fun buildBoundedSnippet(
        rawText: String,
        fullQuery: String,
        tokens: List<String>,
        maxLength: Int = DEFAULT_SNIPPET_MAX_LENGTH
    ): String {
        val normalized = normalizeWhitespace(rawText)
        if (normalized.isEmpty()) return ""
        if (normalized.length <= maxLength) return normalized

        val lowerText = normalized.lowercase(Locale.ROOT)
        val fullQueryLower = fullQuery.trim().lowercase(Locale.ROOT)

        var matchIndex = if (fullQueryLower.isNotEmpty()) {
            lowerText.indexOf(fullQueryLower)
        } else {
            -1
        }

        if (matchIndex < 0) {
            matchIndex = tokens
                .asSequence()
                .map { lowerText.indexOf(it.lowercase(Locale.ROOT)) }
                .filter { it >= 0 }
                .minOrNull() ?: 0
        }

        val start = (matchIndex - SNIPPET_LEAD_CONTEXT).coerceAtLeast(0)
        val end = (start + maxLength).coerceAtMost(normalized.length)
        val adjustedStart = if (end == normalized.length) {
            (end - maxLength).coerceAtLeast(0)
        } else {
            start
        }

        val core = normalized.substring(adjustedStart, end).trim()
        return buildString(core.length + 2) {
            if (adjustedStart > 0) append('…')
            append(core)
            if (end < normalized.length) append('…')
        }
    }

    private fun passesStatusOrAttributeFilter(
        shot: StoryboardShot,
        hasReviewNote: Boolean,
        filter: SearchScopeFilter
    ): Boolean = when (filter) {
        SearchScopeFilter.PENDING ->
            shot.status != ShotStatus.COMPLETED && shot.status != ShotStatus.FAILED
        SearchScopeFilter.FAILED ->
            shot.status == ShotStatus.FAILED
        SearchScopeFilter.HAS_REVIEW_NOTE ->
            hasReviewNote
        SearchScopeFilter.ALL,
        SearchScopeFilter.DIALOGUE,
        SearchScopeFilter.VISUAL_PROMPT,
        SearchScopeFilter.CHARACTER_OR_SCENE -> true
    }

    private fun buildCandidateFields(
        episode: Episode,
        shot: StoryboardShot,
        reviewNote: String,
        filter: SearchScopeFilter,
        characterNamesById: Map<String, String>,
        sceneNamesById: Map<String, String>
    ): List<SearchField> {
        val dialogueField = shot.dialogue.takeIf { it.isNotBlank() }?.let {
            SearchField("台词", it)
        }
        val narrationField = shot.narration.takeIf { it.isNotBlank() }?.let {
            SearchField("旁白", it)
        }
        val visualPromptField = shot.visualPrompt.takeIf { it.isNotBlank() }?.let {
            SearchField("画面提示词", it)
        }
        val cameraActionField = buildCameraActionField(shot)
        val characterOrSceneField = buildCharacterOrSceneField(
            shot = shot,
            characterNamesById = characterNamesById,
            sceneNamesById = sceneNamesById
        )
        val titleField = buildEpisodeAndShotTitleField(episode, shot)
        val reviewNoteField = reviewNote.takeIf { it.isNotBlank() }?.let {
            SearchField("审片批注", it)
        }
        val errorField = shot.errorMessage.takeIf { it.isNotBlank() }?.let {
            SearchField("失败原因", it)
        }

        return when (filter) {
            SearchScopeFilter.DIALOGUE -> listOfNotNull(dialogueField, narrationField)
            SearchScopeFilter.VISUAL_PROMPT -> listOfNotNull(visualPromptField, cameraActionField)
            SearchScopeFilter.CHARACTER_OR_SCENE -> listOfNotNull(characterOrSceneField)
            SearchScopeFilter.HAS_REVIEW_NOTE -> listOfNotNull(
                reviewNoteField,
                dialogueField,
                narrationField,
                visualPromptField,
                characterOrSceneField,
                cameraActionField,
                titleField,
                errorField
            )
            SearchScopeFilter.FAILED -> listOfNotNull(
                errorField,
                reviewNoteField,
                dialogueField,
                narrationField,
                visualPromptField,
                characterOrSceneField,
                cameraActionField,
                titleField
            )
            SearchScopeFilter.ALL,
            SearchScopeFilter.PENDING -> listOfNotNull(
                dialogueField,
                narrationField,
                visualPromptField,
                characterOrSceneField,
                cameraActionField,
                reviewNoteField,
                titleField,
                errorField
            )
        }
    }

    private fun buildCameraActionField(shot: StoryboardShot): SearchField? {
        val displayParts = buildList {
            add(shot.scale.label)
            if (shot.emotionMood.isNotBlank()) add(shot.emotionMood.trim())
        }
        val matchParts = buildList {
            addAll(displayParts)
            add(shot.scale.name)
        }
        val displayText = displayParts.joinToString(" · ")
        val matchText = matchParts.joinToString(" ")
        return if (matchText.isBlank()) null else SearchField("分镜景别", displayText, matchText)
    }

    private fun buildCharacterOrSceneField(
        shot: StoryboardShot,
        characterNamesById: Map<String, String>,
        sceneNamesById: Map<String, String>
    ): SearchField? {
        val characterDisplayNames = shot.characterIds
            .map { id -> characterNamesById[id]?.takeIf { it.isNotBlank() } ?: id }
            .filter { it.isNotBlank() }
        val sceneDisplayName = shot.sceneId
            .takeIf { it.isNotBlank() }
            ?.let { id -> sceneNamesById[id]?.takeIf { it.isNotBlank() } ?: id }
            .orEmpty()

        val displayParts = buildList {
            if (characterDisplayNames.isNotEmpty()) {
                add("角色：${characterDisplayNames.joinToString("、")}")
            }
            if (sceneDisplayName.isNotBlank()) {
                add("场景：$sceneDisplayName")
            }
        }

        if (displayParts.isEmpty()) return null

        val matchParts = buildList {
            addAll(characterDisplayNames)
            addAll(shot.characterIds.filter { it.isNotBlank() })
            if (sceneDisplayName.isNotBlank()) add(sceneDisplayName)
            if (shot.sceneId.isNotBlank()) add(shot.sceneId)
        }

        return SearchField(
            label = "角色/场景",
            displayText = displayParts.joinToString(" · "),
            matchText = matchParts.joinToString(" ")
        )
    }

    private fun buildEpisodeAndShotTitleField(
        episode: Episode,
        shot: StoryboardShot
    ): SearchField {
        val badge = formatEpisodeShotBadge(episode.episodeNumber, shot.shotIndex)
        val displayText = buildString {
            append(badge)
            if (episode.title.isNotBlank()) {
                append(' ')
                append(episode.title.trim())
            }
        }
        val matchText = buildList {
            add(displayText)
            add("EP${episode.episodeNumber}")
            add("第${episode.episodeNumber}集")
            add("镜${shot.shotIndex}")
            add("镜#${shot.shotIndex}")
            if (episode.synopsis.isNotBlank()) add(episode.synopsis.trim())
        }.joinToString(" ")

        return SearchField(
            label = "章节标题",
            displayText = displayText,
            matchText = matchText
        )
    }

    private fun buildBrowseSummary(
        shot: StoryboardShot,
        reviewNote: String,
        filter: SearchScopeFilter
    ): Pair<String, String> {
        val fallbackText = shot.dialogue.takeIf { it.isNotBlank() }
            ?: shot.visualPrompt.takeIf { it.isNotBlank() }
            ?: shot.narration.takeIf { it.isNotBlank() }
            ?: ""

        return when (filter) {
            SearchScopeFilter.HAS_REVIEW_NOTE ->
                "审片批注" to buildBoundedSnippet(reviewNote, "", emptyList())
            SearchScopeFilter.FAILED -> {
                val failureDetail = shot.errorMessage.takeIf { it.isNotBlank() } ?: fallbackText
                val label = if (shot.errorMessage.isNotBlank()) "失败原因" else "生成失败"
                label to buildBoundedSnippet(failureDetail, "", emptyList())
            }
            SearchScopeFilter.PENDING ->
                shot.status.label to buildBoundedSnippet(fallbackText, "", emptyList())
            else ->
                "分镜" to buildBoundedSnippet(fallbackText, "", emptyList())
        }
    }

    private fun matchFields(
        fields: List<SearchField>,
        fullQuery: String,
        tokens: List<String>
    ): Pair<String, String>? {
        if (fields.isEmpty()) return null

        val lowerTokens = tokens.map { it.lowercase(Locale.ROOT) }

        // 1. 优先匹配单个字段内完整命中所有关键词
        for (field in fields) {
            val lowerMatchText = field.matchText.lowercase(Locale.ROOT)
            if (lowerTokens.all { token -> lowerMatchText.contains(token) }) {
                val snippetSource = pickSnippetSource(field, lowerTokens)
                return field.label to buildBoundedSnippet(snippetSource, fullQuery, tokens)
            }
        }

        // 2. 多词跨字段联合匹配（例如："顾沉 暴雨" 同时命中角色名与画面提示词）
        if (lowerTokens.size > 1) {
            val combinedLower = fields.joinToString(" ") { it.matchText }.lowercase(Locale.ROOT)
            if (lowerTokens.all { token -> combinedLower.contains(token) }) {
                val matchedFields = fields.filter { field ->
                    val lowerMatchText = field.matchText.lowercase(Locale.ROOT)
                    lowerTokens.any { token -> lowerMatchText.contains(token) }
                }
                val primaryField = matchedFields.firstOrNull() ?: fields.first()
                val label = matchedFields
                    .map { it.label }
                    .distinct()
                    .take(2)
                    .joinToString(" · ")
                    .ifEmpty { primaryField.label }
                val snippetSource = pickSnippetSource(primaryField, lowerTokens)
                return label to buildBoundedSnippet(snippetSource, fullQuery, tokens)
            }
        }

        return null
    }

    private fun pickSnippetSource(
        field: SearchField,
        lowerTokens: List<String>
    ): String {
        val displayLower = field.displayText.lowercase(Locale.ROOT)
        return if (lowerTokens.any { displayLower.contains(it) }) {
            field.displayText
        } else {
            field.matchText
        }
    }

    private fun normalizeWhitespace(text: String): String =
        text.trim().replace(WHITESPACE_REGEX, " ")
}

/**
 * 顶层便捷入口，直接委托至 [ProjectGlobalSearchEngine.searchProjectShots]。
 */
fun searchProjectShots(
    episodes: List<Episode>,
    shotsByEpisodeId: Map<String, List<StoryboardShot>>,
    reviewNotesByShotId: Map<String, String> = emptyMap(),
    query: String,
    filter: SearchScopeFilter = SearchScopeFilter.ALL,
    maxResults: Int = 100
): List<ShotSearchHit> = ProjectGlobalSearchEngine.searchProjectShots(
    episodes = episodes,
    shotsByEpisodeId = shotsByEpisodeId,
    reviewNotesByShotId = reviewNotesByShotId,
    query = query,
    filter = filter,
    maxResults = maxResults
)
