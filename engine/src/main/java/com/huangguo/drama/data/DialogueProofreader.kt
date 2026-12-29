package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.StoryboardShot

enum class DialogueLintSeverity { WARNING, ERROR }

data class DialogueLintIssue(
    val episodeId: String,
    val episodeNumber: Int,
    val shotIndex: Int,
    val speakerId: String,
    val speakerName: String,
    val dialogueLine: String,
    val kind: String, // VOICE_CARD_VIOLATION / ADDRESS_MISMATCH
    val message: String,
    val severity: DialogueLintSeverity
)

data class ProofreadDialogueLine(
    val episodeId: String,
    val episodeNumber: Int,
    val shotIndex: Int,
    val speakerId: String,
    val speakerName: String,
    val text: String,
    val issues: List<DialogueLintIssue> = emptyList()
)

/**
 * 纯台词批量校对引擎（类 CSP Story Editor）：
 * 剥离画面描述纯读整章台词，自动高亮违反 `voiceCard.neverSayExamples` 禁说词
 * 或 `RELATIONSHIP_ADDRESS` 称呼矩阵的句子。
 */
object DialogueProofreader {

    private val SPEAKER_PREFIX_REGEX = Regex("""^([^：:“‘「『"\s]{1,16})[：:]\s*(.+)$""")

    const val DEFAULT_MAX_WEBTOON_BUBBLE_CHARS = 28

    fun proofreadChapter(
        episode: Episode,
        shots: List<StoryboardShot>,
        characters: List<CharacterAsset>,
        characterProfiles: Map<String, CharacterContinuityProfile>,
        resolvedByShotIndex: Map<Int, ResolvedShotContinuity>,
        extraBubblesByShotId: Map<String, List<WebtoonExtraBubble>> = emptyMap(),
        maxBubbleChars: Int = DEFAULT_MAX_WEBTOON_BUBBLE_CHARS
    ): List<ProofreadDialogueLine> {
        val charById = characters.associateBy { it.id }
        val lines = mutableListOf<ProofreadDialogueLine>()

        for (shot in shots.sortedBy { it.shotIndex }) {
            val rawDialogue = shot.dialogue.trim()
            val extraLines = extraBubblesByShotId[shot.id].orEmpty()
                .filter { it.text.isNotBlank() }
                .map { extra ->
                    val sp = extra.speaker.trim()
                    if (sp.isNotEmpty()) "$sp：${extra.text.trim()}" else extra.text.trim()
                }
            if (rawDialogue.isEmpty() && extraLines.isEmpty()) continue
            val resolved = resolvedByShotIndex[shot.shotIndex]
            val activeAddresses = resolved?.activeAddresses.orEmpty()

            val splitLines = rawDialogue.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList() + extraLines

            for (rawLine in splitLines) {
                val match = SPEAKER_PREFIX_REGEX.matchEntire(rawLine)
                val speakerLabel = match?.groupValues?.get(1)?.trim().orEmpty()
                val speechText = match?.groupValues?.get(2)?.trim().orEmpty().ifBlank { rawLine }

                val speakerAsset = resolveSpeaker(speakerLabel, shot.characterIds, characters, charById)
                val speakerId = speakerAsset?.id.orEmpty()
                val speakerName = speakerAsset?.name ?: speakerLabel.ifBlank { "未标注说话人" }
                val issues = mutableListOf<DialogueLintIssue>()

                // 1) 语气卡禁说词校验（neverSayExamples）
                val profile = if (speakerId.isNotEmpty()) characterProfiles[speakerId] else null
                if (profile != null) {
                    for (forbidden in profile.neverSayExamples) {
                        val token = forbidden.trim()
                        if (token.isNotEmpty() && speechText.contains(token, ignoreCase = true)) {
                            issues += DialogueLintIssue(
                                episodeId = episode.id,
                                episodeNumber = episode.episodeNumber,
                                shotIndex = shot.shotIndex,
                                speakerId = speakerId,
                                speakerName = speakerName,
                                dialogueLine = speechText,
                                kind = "VOICE_CARD_VIOLATION",
                                message = "命中「$speakerName」语气卡禁说词：$token",
                                severity = DialogueLintSeverity.ERROR
                            )
                        }
                    }
                }

                // 2) 二维称呼矩阵校验（当同镜出现称呼对象或直呼本名但已锁定特定称呼时预警）
                if (speakerId.isNotEmpty() && activeAddresses.isNotEmpty()) {
                    val prefix = "$speakerId->"
                    for ((pairKey, expectedAddress) in activeAddresses) {
                        if (!pairKey.startsWith(prefix)) continue
                        val targetId = pairKey.removePrefix(prefix)
                        if (shot.characterIds.isNotEmpty() && targetId !in shot.characterIds) continue
                        val targetAsset = charById[targetId] ?: continue
                        val cleanExpected = expectedAddress.trim()
                        if (cleanExpected.isEmpty()) continue
                        val targetName = targetAsset.name.trim()
                        val callsByRawName = targetName.length >= 2 &&
                            targetName != cleanExpected &&
                            speechText.contains(targetName) &&
                            !speechText.contains(cleanExpected)
                        if (callsByRawName) {
                            issues += DialogueLintIssue(
                                episodeId = episode.id,
                                episodeNumber = episode.episodeNumber,
                                shotIndex = shot.shotIndex,
                                speakerId = speakerId,
                                speakerName = speakerName,
                                dialogueLine = speechText,
                                kind = "ADDRESS_MISMATCH",
                                message = "对「$targetName」直呼本名，当前称呼矩阵锁定为「$cleanExpected」",
                                severity = DialogueLintSeverity.WARNING
                            )
                        }
                    }
                }

                if (maxBubbleChars > 0 && speechText.length > maxBubbleChars) {
                    issues += DialogueLintIssue(
                        episodeId = episode.id,
                        episodeNumber = episode.episodeNumber,
                        shotIndex = shot.shotIndex,
                        speakerId = speakerId,
                        speakerName = speakerName,
                        dialogueLine = speechText,
                        kind = "LONG_BUBBLE",
                        message = "单气泡 ${speechText.length} 字（建议 ≤$maxBubbleChars 字），竖屏条漫建议拆成短句或追加气口气泡",
                        severity = DialogueLintSeverity.WARNING
                    )
                }

                lines += ProofreadDialogueLine(
                    episodeId = episode.id,
                    episodeNumber = episode.episodeNumber,
                    shotIndex = shot.shotIndex,
                    speakerId = speakerId,
                    speakerName = speakerName,
                    text = speechText,
                    issues = issues
                )
            }
        }
        return lines
    }

    /** 导出剥离画面描述后的纯台词校对文本。 */
    fun extractPlainScript(lines: List<ProofreadDialogueLine>): String =
        lines.joinToString("\n") { line ->
            val tag = if (line.issues.isNotEmpty()) " [!]" else ""
            "镜#${line.shotIndex} ${line.speakerName}：${line.text}$tag"
        }

    private fun resolveSpeaker(
        speakerLabel: String,
        shotCharacterIds: List<String>,
        characters: List<CharacterAsset>,
        charById: Map<String, CharacterAsset>
    ): CharacterAsset? {
        if (speakerLabel.isNotEmpty()) {
            val norm = CharacterNameMatcher.normalizeDedupKey(speakerLabel)
            characters.firstOrNull { ch ->
                CharacterNameMatcher.allNames(ch).any { cand ->
                    cand.equals(speakerLabel, ignoreCase = true) ||
                        (norm.isNotEmpty() && CharacterNameMatcher.normalizeDedupKey(cand) == norm)
                }
            }?.let { return it }
        }
        if (shotCharacterIds.size == 1) {
            return charById[shotCharacterIds.single()]
        }
        return null
    }
}
