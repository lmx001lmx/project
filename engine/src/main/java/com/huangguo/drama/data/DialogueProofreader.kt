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

/** 跨话对白与物理状态承接快照：将上一话末尾的敬语/称谓亲密度及物理痕迹无缝延续至下一话。 */
data class EpisodeContinuityCarryover(
    val honorificByPair: Map<String, String> = emptyMap(),
    val intimatePairs: Set<String> = emptySet(),
    val physicalTraces: Set<String> = emptySet(),
    val physicalTracesByCharacter: Map<String, Set<String>> = emptyMap()
)

/**
 * 纯台词批量校对引擎（类 CSP Story Editor）：
 * 剥离画面描述纯读整章台词，自动高亮违反 `voiceCard.neverSayExamples` 禁说词、
 * `RELATIONSHIP_ADDRESS` 称呼矩阵、跨话敬语/称谓回退及物理痕迹丢失的句子。
 */
object DialogueProofreader {

    private val SPEAKER_PREFIX_REGEX = Regex("""^([^：:“‘「『"\s]{1,16})[：:]\s*(.+)$""")
    private val QUOTED_SEGMENT_REGEX = Regex("""[“「『"][^”」』"]*[”」』"]""")
    private val CASUAL_SELF_PRONOUN_REGEX = Regex("""(?<![自忘超无])我""")
    private val POLITE_YOU_REGEX = Regex("""(?<![您])您(?![们])""")
    private val CASUAL_YOU_REGEX = Regex("""(?<![你迷])你(?![们好啊])""")
    private val FORMAL_TITLE_SUFFIX_REGEX = Regex("""([\u4e00-\u9fa5]{1,2})(总|先生|小姐|老师|前辈|学长|学姐|夫人|少爷|董事|经理|医生|律师)""")
    private val PHYSICAL_TRACE_TERMS = listOf("湿发", "汗湿", "红痕", "吻痕", "指印", "衣衫凌乱", "衣领敞开", "领口微散", "发丝凌乱", "眼眶泛红", "伤痕", "渗血")
    private val TRACE_RESET_CUE_REGEX = Regex("""吹干|擦干|洗净|换上|换好|整理好|扣好|上药|包扎|次日|第二天|几天后|数日后|清晨|翌日""")
    private val MONOLOGUE_IN_NARRATION_REGEX = Regex("""我觉得|我心想|我忍不住|我竟然|凭什么|难道我|为什么我""")

    const val DEFAULT_MAX_WEBTOON_BUBBLE_CHARS = 25

    /**
     * 将角色说话指纹（自称、句式、语气卡、口癖、禁说词）格式化为编剧与改写 Prompt 强约束块。
     */
    fun formatCharacterVoiceFingerprintsForPrompt(
        characters: List<CharacterAsset>,
        profiles: Map<String, CharacterContinuityProfile>
    ): String {
        if (characters.isEmpty() || profiles.isEmpty()) return ""
        val lines = buildList {
            for (ch in characters) {
                val p = profiles[ch.id] ?: profiles[ch.id.trim()] ?: continue
                val selfP = p.selfPronoun.trim()
                val style = p.sentenceStyle.trim()
                val fp = p.speechFingerprint.trim()
                val catches = p.catchphrases.map { it.trim() }.filter { it.isNotEmpty() }
                val nevers = p.neverSayExamples.map { it.trim() }.filter { it.isNotEmpty() }
                if (selfP.isEmpty() && style.isEmpty() && fp.isEmpty() && catches.isEmpty() && nevers.isEmpty()) continue
                val parts = buildList {
                    if (selfP.isNotEmpty()) add("自称「$selfP」")
                    if (style.isNotEmpty()) add("句式：$style")
                    if (fp.isNotEmpty()) add("语气：$fp")
                    if (catches.isNotEmpty()) add("口癖：${catches.joinToString("/")}")
                    if (nevers.isNotEmpty()) add("禁说：${nevers.joinToString("/")}")
                }
                add("- ${ch.name.trim()}：${parts.joinToString("｜")}")
            }
        }
        if (lines.isEmpty()) return ""
        return "【角色说话指纹与口癖约束（严禁千人一面 AI 腔）】\n${lines.joinToString("\n")}"
    }

    /**
     * 将直出漫画话次（ComicChapter）桥接至校对引擎，复用跨话敬语/称谓防回退、说话指纹与超长气泡检查。
     */
    fun proofreadComicChapter(
        chapter: com.huangguo.drama.comic.ComicChapter,
        characters: List<CharacterAsset> = emptyList(),
        characterProfiles: Map<String, CharacterContinuityProfile> = emptyMap(),
        priorCarryover: EpisodeContinuityCarryover? = null,
        maxBubbleChars: Int = DEFAULT_MAX_WEBTOON_BUBBLE_CHARS
    ): List<ProofreadDialogueLine> {
        val ep = Episode(
            id = chapter.id,
            projectId = chapter.projectId,
            episodeNumber = chapter.chapterNumber,
            title = chapter.title,
            synopsis = chapter.title
        )
        val charIdByName = characters.associate { it.name.trim().lowercase() to it.id }
        val shots = chapter.panels.sortedBy { it.panelIndex }.map { panel ->
            val dialogueLines = panel.bubbles
                .filter { it.type == com.huangguo.drama.comic.ComicBubbleType.SPEECH ||
                    it.type == com.huangguo.drama.comic.ComicBubbleType.WHISPER ||
                    it.type == com.huangguo.drama.comic.ComicBubbleType.SHOUT }
                .joinToString("\n") { b ->
                    val sp = b.speaker.trim()
                    if (sp.isNotEmpty()) "$sp：${b.text.trim()}" else b.text.trim()
                }
            val narrationLines = panel.bubbles
                .filter { it.type == com.huangguo.drama.comic.ComicBubbleType.NARRATION }
                .joinToString("\n") { it.text.trim() }
            StoryboardShot(
                id = panel.id,
                episodeId = chapter.id,
                projectId = chapter.projectId,
                shotIndex = panel.panelIndex + 1,
                scale = com.huangguo.drama.domain.model.ShotScale.MS,
                characterIds = panel.characterNames.mapNotNull { charIdByName[it.trim().lowercase()] },
                sceneId = panel.sceneName,
                visualPrompt = panel.visualPrompt,
                narration = narrationLines,
                dialogue = dialogueLines
            )
        }
        val baseLines = proofreadChapter(
            episode = ep,
            shots = shots,
            characters = characters,
            characterProfiles = characterProfiles,
            resolvedByShotIndex = emptyMap(),
            maxBubbleChars = maxBubbleChars,
            priorCarryover = priorCarryover
        )
        val monologueIssuesByShot = mutableMapOf<Int, MutableList<DialogueLintIssue>>()
        chapter.panels.sortedBy { it.panelIndex }.forEach { panel ->
            panel.bubbles
                .filter { it.type == com.huangguo.drama.comic.ComicBubbleType.NARRATION }
                .forEach { b ->
                    val txt = b.text.trim()
                    if (txt.isNotEmpty() && MONOLOGUE_IN_NARRATION_REGEX.containsMatchIn(txt)) {
                        monologueIssuesByShot.getOrPut(panel.panelIndex + 1) { mutableListOf() } += DialogueLintIssue(
                            episodeId = chapter.id,
                            episodeNumber = chapter.chapterNumber,
                            shotIndex = panel.panelIndex + 1,
                            speakerId = "",
                            speakerName = "旁白",
                            dialogueLine = txt,
                            kind = "MONOLOGUE_IN_NARRATION",
                            message = "旁白框内含第一人称心声，建议改用 THOUGHT / MONOLOGUE_GRADIENT 渐变心声框",
                            severity = DialogueLintSeverity.WARNING
                        )
                    }
                }
        }
        if (monologueIssuesByShot.isEmpty()) return baseLines
        val consumedShots = mutableSetOf<Int>()
        val merged = baseLines.map { line ->
            val extra = monologueIssuesByShot[line.shotIndex]
            if (extra != null && consumedShots.add(line.shotIndex)) {
                line.copy(issues = line.issues + extra)
            } else line
        }.toMutableList()
        monologueIssuesByShot.forEach { (shotIdx, extra) ->
            if (shotIdx !in consumedShots) {
                merged += ProofreadDialogueLine(
                    episodeId = chapter.id,
                    episodeNumber = chapter.chapterNumber,
                    shotIndex = shotIdx,
                    speakerId = "",
                    speakerName = "旁白",
                    text = extra.first().dialogueLine,
                    issues = extra
                )
            }
        }
        return merged.sortedBy { it.shotIndex }
    }

    fun proofreadChapter(
        episode: Episode,
        shots: List<StoryboardShot>,
        characters: List<CharacterAsset>,
        characterProfiles: Map<String, CharacterContinuityProfile>,
        resolvedByShotIndex: Map<Int, ResolvedShotContinuity>,
        extraBubblesByShotId: Map<String, List<WebtoonExtraBubble>> = emptyMap(),
        maxBubbleChars: Int = DEFAULT_MAX_WEBTOON_BUBBLE_CHARS,
        priorCarryover: EpisodeContinuityCarryover? = null
    ): List<ProofreadDialogueLine> {
        val charById = characters.associateBy { it.id }
        val lines = mutableListOf<ProofreadDialogueLine>()
        // Track honorific & formal/intimate address state per (speakerId, targetId), seeded from previous episode
        val honorificByPair = priorCarryover?.honorificByPair?.toMutableMap() ?: mutableMapOf()
        val addressTierByPair = mutableMapOf<String, String>() // "FORMAL:<term>" or "INTIMATE:<term>"
        val sawIntimateByPair = priorCarryover?.intimatePairs?.toMutableSet() ?: mutableSetOf()
        val carriedTracesByChar: Map<String, Set<String>> =
            if (priorCarryover?.physicalTracesByCharacter?.isNotEmpty() == true) {
                priorCarryover.physicalTracesByCharacter
            } else if (priorCarryover?.physicalTraces?.isNotEmpty() == true) {
                mapOf("__GLOBAL__" to priorCarryover.physicalTraces)
            } else emptyMap()
        val orderedShots = shots.sortedBy { it.shotIndex }
        val checkedTraceSubjects = mutableSetOf<String>()
        val chapterTextJoined = orderedShots.joinToString(" ") { "${it.visualPrompt} ${it.dialogue} ${it.narration}" }
        val openingResetText = orderedShots.take(4).joinToString(" ") { "${it.visualPrompt} ${it.dialogue} ${it.narration}" }
        val globalTimeResetInOpening = Regex("""次日|第二天|几天后|数日后|清晨|翌日""").containsMatchIn(openingResetText)
        val resetCharIdsInOpening = orderedShots.take(4)
            .filter { it.characterIds.size == 1 && TRACE_RESET_CUE_REGEX.containsMatchIn("${it.visualPrompt} ${it.dialogue} ${it.narration}") }
            .map { it.characterIds.single() }
            .toSet()

        for (shot in orderedShots) {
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
                    // 1b) 自称漂移校验（例如古风设定锁定“本座/在下/朕”，却冒出现代口语“我”）
                    val expectedPronoun = profile.selfPronoun.trim()
                    if (expectedPronoun.isNotEmpty() && expectedPronoun != "我") {
                        val unquoted = QUOTED_SEGMENT_REGEX.replace(speechText, "")
                        if (CASUAL_SELF_PRONOUN_REGEX.containsMatchIn(unquoted) && !unquoted.contains(expectedPronoun)) {
                            issues += DialogueLintIssue(
                                episodeId = episode.id,
                                episodeNumber = episode.episodeNumber,
                                shotIndex = shot.shotIndex,
                                speakerId = speakerId,
                                speakerName = speakerName,
                                dialogueLine = speechText,
                                kind = "VOICE_PRONOUN_DRIFT",
                                message = "「$speakerName」设定自称为「$expectedPronoun」，本句出现「我」疑似人设串味",
                                severity = DialogueLintSeverity.WARNING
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

                // 2b) 现代/韩漫敬语漂移（您 ↔ 你）与称谓回退（亲密直呼后又退回「XX总/前辈」）
                if (speakerId.isNotEmpty()) {
                    val unquoted = QUOTED_SEGMENT_REGEX.replace(speechText, "")
                    val partnerIds = shot.characterIds.filter { it != speakerId && it in charById }
                    val targetIdForPair = partnerIds.singleOrNull() ?: partnerIds.firstOrNull { pid ->
                        val tName = charById[pid]?.name?.trim().orEmpty()
                        tName.length >= 2 && (unquoted.contains(tName) ||
                            unquoted.contains("阿${tName.last()}") ||
                            FORMAL_TITLE_SUFFIX_REGEX.findAll(unquoted).any {
                                it.groupValues[1] == tName.take(1) || it.groupValues[1] == tName.take(2)
                            })
                    }
                    if (targetIdForPair != null) {
                        val pairKey = "$speakerId->$targetIdForPair"
                        val hasPolite = POLITE_YOU_REGEX.containsMatchIn(unquoted)
                        val hasCasual = CASUAL_YOU_REGEX.containsMatchIn(unquoted)
                        val observedHonorific = when {
                            hasPolite && !hasCasual -> "您"
                            hasCasual && !hasPolite -> "你"
                            else -> null
                        }
                        if (observedHonorific != null) {
                            val prev = honorificByPair[pairKey]
                            if (prev != null && prev != observedHonorific) {
                                val targetName = charById[targetIdForPair]?.name.orEmpty().ifBlank { "对方" }
                                issues += DialogueLintIssue(
                                    episodeId = episode.id,
                                    episodeNumber = episode.episodeNumber,
                                    shotIndex = shot.shotIndex,
                                    speakerId = speakerId,
                                    speakerName = speakerName,
                                    dialogueLine = speechText,
                                    kind = "HONORIFIC_DRIFT",
                                    message = "对「$targetName」的敬语在本话由「$prev」漂移为「$observedHonorific」，疑似人设/关系口吻跳变",
                                    severity = DialogueLintSeverity.WARNING
                                )
                            } else {
                                honorificByPair[pairKey] = observedHonorific
                            }
                        }
                    }
                    for (partnerId in partnerIds) {
                        val targetAsset = charById[partnerId] ?: continue
                        val targetName = targetAsset.name.trim()
                        if (targetName.length < 2) continue
                        val pairKey = "$speakerId->$partnerId"
                        val surname = targetName.take(1)
                        val formalMatch = FORMAL_TITLE_SUFFIX_REGEX.findAll(unquoted)
                            .firstOrNull { it.groupValues[1] == surname || it.groupValues[1] == targetName.take(2) }
                            ?.value
                        val given = if (targetName.length >= 3) targetName.drop(1) else targetName
                        val petForm = "阿${targetName.last()}"
                        val hasIntimate = unquoted.contains(petForm) ||
                            (formalMatch == null && (unquoted.contains(targetName) || (given.length >= 2 && unquoted.contains(given))))
                        if (hasIntimate) {
                            sawIntimateByPair += pairKey
                            addressTierByPair[pairKey] = "INTIMATE:${if (unquoted.contains(petForm)) petForm else targetName}"
                        } else if (formalMatch != null) {
                            if (pairKey in sawIntimateByPair) {
                                val prevIntimate = addressTierByPair[pairKey]?.removePrefix("INTIMATE:").orEmpty().ifBlank { targetName }
                                issues += DialogueLintIssue(
                                    episodeId = episode.id,
                                    episodeNumber = episode.episodeNumber,
                                    shotIndex = shot.shotIndex,
                                    speakerId = speakerId,
                                    speakerName = speakerName,
                                    dialogueLine = speechText,
                                    kind = "ADDRESS_REGRESSION",
                                    message = "对「$targetName」已使用过亲密/直呼「$prevIntimate」，本句又退回敬称「$formalMatch」（如非刻意冷战/疏离请核对）",
                                    severity = DialogueLintSeverity.WARNING
                                )
                            }
                            addressTierByPair.putIfAbsent(pairKey, "FORMAL:$formalMatch")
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

                if (carriedTracesByChar.isNotEmpty() && !globalTimeResetInOpening) {
                    val subjectKey = if (speakerId.isNotEmpty() && speakerId in carriedTracesByChar) speakerId else "__GLOBAL__"
                    if (subjectKey !in resetCharIdsInOpening && checkedTraceSubjects.add(subjectKey)) {
                        val subjectTraces = carriedTracesByChar[subjectKey].orEmpty()
                        val missing = subjectTraces.filterNot { chapterTextJoined.contains(it) }
                        if (missing.isNotEmpty()) {
                            val ownerLabel = if (subjectKey == "__GLOBAL__") "上一话末尾" else "「${charById[subjectKey]?.name ?: subjectKey}」上一话"
                            issues += DialogueLintIssue(
                                episodeId = episode.id,
                                episodeNumber = episode.episodeNumber,
                                shotIndex = shot.shotIndex,
                                speakerId = speakerId,
                                speakerName = speakerName,
                                dialogueLine = speechText,
                                kind = "PHYSICAL_TRACE_LOST",
                                message = "${ownerLabel}保留的物理痕迹（${missing.joinToString("、")}）在本话未承接，且未见吹干/换衣/转场线索",
                                severity = DialogueLintSeverity.WARNING
                            )
                        }
                    }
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

    /** 从本话末尾提取可跨话继承的敬语/称呼亲密度与未清除物理痕迹快照。 */
    fun extractEpisodeCarryover(
        shots: List<StoryboardShot>,
        characters: List<CharacterAsset>,
        priorCarryover: EpisodeContinuityCarryover? = null
    ): EpisodeContinuityCarryover {
        val charById = characters.associateBy { it.id }
        val honorificByPair = priorCarryover?.honorificByPair?.toMutableMap() ?: mutableMapOf()
        val intimatePairs = priorCarryover?.intimatePairs?.toMutableSet() ?: mutableSetOf()
        val tracesBySubject = mutableMapOf<String, MutableSet<String>>()
        if (priorCarryover?.physicalTracesByCharacter?.isNotEmpty() == true) {
            priorCarryover.physicalTracesByCharacter.forEach { (k, v) ->
                if (v.isNotEmpty()) tracesBySubject[k] = v.toMutableSet()
            }
        } else {
            priorCarryover?.physicalTraces?.takeIf { it.isNotEmpty() }?.let {
                tracesBySubject["__GLOBAL__"] = it.toMutableSet()
            }
        }

        for (shot in shots.sortedBy { it.shotIndex }) {
            val combined = "${shot.visualPrompt} ${shot.dialogue} ${shot.narration}"
            val subjectKey = if (shot.characterIds.size == 1) shot.characterIds.single() else "__GLOBAL__"
            if (TRACE_RESET_CUE_REGEX.containsMatchIn(combined)) {
                val isGlobalReset = Regex("""次日|第二天|几天后|数日后|清晨|翌日""").containsMatchIn(combined)
                when {
                    isGlobalReset -> tracesBySubject.clear()
                    subjectKey == "__GLOBAL__" -> tracesBySubject.remove("__GLOBAL__")
                    else -> tracesBySubject.remove(subjectKey)
                }
            }
            for (term in PHYSICAL_TRACE_TERMS) {
                if (combined.contains(term)) {
                    tracesBySubject.getOrPut(subjectKey) { mutableSetOf() } += term
                }
            }
            for (rawLine in shot.dialogue.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
                val match = SPEAKER_PREFIX_REGEX.matchEntire(rawLine)
                val speakerLabel = match?.groupValues?.get(1)?.trim().orEmpty()
                val speechText = match?.groupValues?.get(2)?.trim().orEmpty().ifBlank { rawLine }
                val speaker = resolveSpeaker(speakerLabel, shot.characterIds, characters, charById) ?: continue
                val unquoted = QUOTED_SEGMENT_REGEX.replace(speechText, "")
                val partnerIds = shot.characterIds.filter { it != speaker.id && it in charById }
                val singlePartner = partnerIds.singleOrNull() ?: partnerIds.firstOrNull { pid ->
                    val tName = charById[pid]?.name?.trim().orEmpty()
                    tName.length >= 2 && (unquoted.contains(tName) ||
                        unquoted.contains("阿${tName.last()}") ||
                        FORMAL_TITLE_SUFFIX_REGEX.findAll(unquoted).any {
                            it.groupValues[1] == tName.take(1) || it.groupValues[1] == tName.take(2)
                        })
                }
                if (singlePartner != null) {
                    val key = "${speaker.id}->$singlePartner"
                    val hasPolite = POLITE_YOU_REGEX.containsMatchIn(unquoted)
                    val hasCasual = CASUAL_YOU_REGEX.containsMatchIn(unquoted)
                    if (hasPolite && !hasCasual) honorificByPair[key] = "您"
                    else if (hasCasual && !hasPolite) honorificByPair[key] = "你"
                }
                for (pid in partnerIds) {
                    val target = charById[pid] ?: continue
                    val targetName = target.name.trim()
                    if (targetName.length < 2) continue
                    val key = "${speaker.id}->$pid"
                    val given = if (targetName.length >= 3) targetName.drop(1) else targetName
                    val petForm = "阿${targetName.last()}"
                    val formalMatch = FORMAL_TITLE_SUFFIX_REGEX.findAll(unquoted)
                        .firstOrNull { it.groupValues[1] == targetName.take(1) || it.groupValues[1] == targetName.take(2) }
                    if (unquoted.contains(petForm) || (formalMatch == null && (unquoted.contains(targetName) || (given.length >= 2 && unquoted.contains(given))))) {
                        intimatePairs += key
                    }
                }
            }
        }
        val traces = tracesBySubject.values.flatten().toSet()
        return EpisodeContinuityCarryover(
            honorificByPair = honorificByPair,
            intimatePairs = intimatePairs,
            physicalTraces = traces,
            physicalTracesByCharacter = tracesBySubject.mapValues { it.value.toSet() }
        )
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
