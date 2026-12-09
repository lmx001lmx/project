package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.BuiltInSfxSynthesizer
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType

data class PacingDiagnosticReport(
    val score: Int, // 0..100
    val grade: String, // "S 爆款潜质" / "A 节奏良好" / "B 需打磨" / "C 留存偏弱"
    val suggestions: List<String>,
    val highlightSummary: String
)

object DramaPacingDoctor {

    private const val MAX_IDEAL_AVG_DIALOGUE_LENGTH = 24
    private const val FIRST_SHOT_SUGGESTION =
        "首镜建议改用特写/大特写+推进运镜并压短前3秒台词钩子"

    private val SCALE_CYCLE = listOf(
        ShotScale.CU,
        ShotScale.MS,
        ShotScale.OTS,
        ShotScale.ECU
    )

    private val MOVEMENT_CYCLE = listOf(
        CameraMovement.PUSH_IN,
        CameraMovement.FOLLOW,
        CameraMovement.PAN_UP,
        CameraMovement.ORBIT
    )

    private val CONFLICT_KEYWORDS = listOf(
        "滚", "跪下", "打脸", "离婚", "退婚", "背叛", "复仇", "真相",
        "不可能", "竟敢", "算什么", "后悔", "闭嘴", "谁敢", "休想", "欠债"
    )

    private val STRONG_EMOTION_KEYWORDS = listOf(
        "高潮", "反转", "悬念", "震惊", "爆发", "愤怒", "紧张", "危机",
        "压迫", "冲突", "绝望", "震撼", "杀气"
    )

    private val REVERSAL_HOOK_KEYWORDS = listOf(
        "反转", "真相", "不可能", "竟然", "身份", "秘密", "原来", "背后",
        "真正", "幕后", "下集", "还没完", "才刚开始", "居然", "究竟"
    )

    fun diagnose(episode: Episode, shots: List<StoryboardShot>): PacingDiagnosticReport {
        val ordered = shots.sortedBy { it.shotIndex }
        if (ordered.isEmpty()) {
            return PacingDiagnosticReport(
                score = 0,
                grade = "C 留存偏弱",
                suggestions = listOf("当前暂无分镜，请先生成至少 3 个镜头以构建完整短剧节奏"),
                highlightSummary = "暂无分镜数据，待生成分镜后执行节奏诊断"
            )
        }

        val suggestions = mutableListOf<String>()
        val highlights = mutableListOf<String>()

        // 1. 黄金前3秒冲突 (0..20)
        val first = ordered.first()
        val firstDialogue = first.dialogue.trim()
        val hasCloseScale = first.scale == ShotScale.CU || first.scale == ShotScale.ECU
        val hasPushIn = first.cameraMovement == CameraMovement.PUSH_IN
        val hasDynamicMove = first.cameraMovement != CameraMovement.FIXED
        val hasStrongFirstLine = firstDialogue.isNotEmpty() && (
            containsHookPunctuation(firstDialogue) ||
                CONFLICT_KEYWORDS.any { firstDialogue.contains(it) }
            )
        val hasShortFirstLine = firstDialogue.isNotEmpty() &&
            firstDialogue.length <= MAX_IDEAL_AVG_DIALOGUE_LENGTH

        val visualHookScore = when {
            hasCloseScale && hasPushIn -> 12
            hasCloseScale || hasDynamicMove -> 7
            else -> 0
        }
        val dialogueHookScore = when {
            hasStrongFirstLine && hasShortFirstLine -> 8
            hasStrongFirstLine -> 5
            hasShortFirstLine && STRONG_EMOTION_KEYWORDS.any { first.emotionMood.contains(it) } -> 5
            firstDialogue.isNotEmpty() -> 3
            else -> 0
        }
        val dim1Score = (visualHookScore + dialogueHookScore).coerceIn(0, 20)
        if (dim1Score >= 16) {
            highlights += "黄金前3秒开场冲击力强"
        } else {
            suggestions += FIRST_SHOT_SUGGESTION
        }

        // 2. 台词短促爽感 (0..20)
        val nonBlankDialogues = ordered.map { it.dialogue.trim() }.filter { it.isNotEmpty() }
        val dim2Score = if (nonBlankDialogues.isEmpty()) {
            suggestions += "各镜台词均为空，建议补充短促有力的冲突对白提升留存"
            0
        } else {
            val avgLength = nonBlankDialogues.map { it.length }.average()
            val maxLength = nonBlankDialogues.maxOf { it.length }
            val coverage = nonBlankDialogues.size.toDouble() / ordered.size.toDouble()
            if (avgLength <= MAX_IDEAL_AVG_DIALOGUE_LENGTH) {
                var pts = 16
                if (maxLength <= 32) pts += 2
                if (coverage >= 0.6) pts += 2
                highlights += "台词短促精炼（均长 ${avgLength.toInt()} 字）"
                pts.coerceAtMost(20)
            } else if (avgLength <= 34.0) {
                suggestions += "平均台词偏长（约 ${avgLength.toInt()} 字/镜），建议拆句提速控制在 24 字以内"
                10
            } else {
                suggestions += "台词冗长（平均 ${avgLength.toInt()} 字/镜），建议拆句提速压缩至 24 字以内增强爽感"
                4
            }
        }

        // 3. 景别与运镜节奏变化 (0..20)
        val distinctScales = ordered.map { it.scale }.toSet().size
        val distinctMovements = ordered.map { it.cameraMovement }.toSet().size
        var adjacentSamePairCount = 0
        for (i in 1 until ordered.size) {
            if (ordered[i].scale == ordered[i - 1].scale &&
                ordered[i].cameraMovement == ordered[i - 1].cameraMovement
            ) {
                adjacentSamePairCount++
            }
        }
        val dim3Score = if (ordered.size == 1) {
            suggestions += "镜头数量偏少，建议扩充至多景别与多运镜组合增强视觉节奏"
            10
        } else {
            var pts = 0
            if (distinctScales >= 2) pts += 6
            if (distinctMovements >= 2) pts += 6
            pts += when (adjacentSamePairCount) {
                0 -> 8
                1 -> 3
                else -> 0
            }
            if (pts >= 16) {
                highlights += "景别与运镜切换富有层次"
            } else {
                suggestions += "相邻镜头存在景别/运镜重复（当前 ${distinctScales} 种景别/${distinctMovements} 种运镜），建议错峰交替特写、中景、过肩镜与动态运镜"
            }
            pts.coerceIn(0, 20)
        }

        // 4. 音效与转场爽点密度 (0..20)
        val explicitSfxCount = ordered.count { SfxCueType.fromId(it.sfxCue) != SfxCueType.NONE }
        val inferredSfxCount = ordered.count {
            BuiltInSfxSynthesizer.inferSfxCue(it.visualPrompt, it.dialogue) != SfxCueType.NONE
        }
        val impactTransitionCount = ordered.count {
            ShotTransitionType.fromId(it.transitionType) != ShotTransitionType.CUT
        }
        val dim4Score = when {
            explicitSfxCount > 0 && impactTransitionCount > 0 -> 20
            explicitSfxCount > 0 || impactTransitionCount > 0 -> 15
            inferredSfxCount > 0 -> 12
            else -> 0
        }
        if (dim4Score >= 16) {
            highlights += "音效与转场爽点密集"
        } else {
            suggestions += "爆点音效或冲击转场密度偏低，建议在冲突/反转镜头配置耳光、重低音音效与闪白转场"
        }

        // 5. 片尾悬念钩子 (0..20)
        val lastShot = ordered.last()
        val hasHookEnding = episode.hookEnding.isNotBlank()
        val hasHookDialogue = hasHookEndingCue(lastShot.dialogue)
        val hasLastImpact = ShotTransitionType.fromId(lastShot.transitionType) != ShotTransitionType.CUT ||
            SfxCueType.fromId(lastShot.sfxCue) != SfxCueType.NONE

        val dim5Score = when {
            hasHookEnding && hasHookDialogue -> 20
            (hasHookEnding || hasHookDialogue) && hasLastImpact -> 20
            hasHookEnding || hasHookDialogue -> 16
            hasLastImpact -> 10
            else -> 0
        }
        if (dim5Score >= 16) {
            highlights += "片尾悬念钩子抓人"
        } else {
            suggestions += "片尾缺少强悬念钩子，建议补充下集预告悬念文案或在末镜加入反转质问"
        }

        val totalScore = (dim1Score + dim2Score + dim3Score + dim4Score + dim5Score).coerceIn(0, 100)
        val grade = when {
            totalScore >= 85 -> "S 爆款潜质"
            totalScore >= 70 -> "A 节奏良好"
            totalScore >= 50 -> "B 需打磨"
            else -> "C 留存偏弱"
        }

        val highlightSummary = if (highlights.isNotEmpty()) {
            "亮点：${highlights.joinToString("、")}（综合 ${totalScore} 分）"
        } else {
            "当前分镜节奏偏平缓（综合 ${totalScore} 分），建议一键优化前3秒冲击、运镜变化与片尾悬念"
        }

        return PacingDiagnosticReport(
            score = totalScore,
            grade = grade,
            suggestions = suggestions,
            highlightSummary = highlightSummary
        )
    }

    fun autoOptimizePacing(episode: Episode, shots: List<StoryboardShot>): List<StoryboardShot> {
        val ordered = shots.sortedBy { it.shotIndex }
        if (ordered.isEmpty()) return emptyList()

        val result = ArrayList<StoryboardShot>(ordered.size)

        for (index in ordered.indices) {
            var current = ordered[index]

            // 1. 首镜强化：WS/MS + FIXED -> CU + PUSH_IN
            if (index == 0 &&
                (current.scale == ShotScale.WS || current.scale == ShotScale.MS) &&
                current.cameraMovement == CameraMovement.FIXED
            ) {
                current = current.copy(
                    scale = ShotScale.CU,
                    cameraMovement = CameraMovement.PUSH_IN
                )
            }

            // 2. 打破连续 2 镜以上的景别/运镜单调重复
            if (index > 0) {
                val prev = result[index - 1]
                val nextScale = if (current.scale == prev.scale) {
                    pickAlternate(SCALE_CYCLE, prev.scale, index)
                } else {
                    current.scale
                }
                val nextMovement = if (current.cameraMovement == prev.cameraMovement) {
                    pickAlternate(MOVEMENT_CYCLE, prev.cameraMovement, index)
                } else {
                    current.cameraMovement
                }
                if (nextScale != current.scale || nextMovement != current.cameraMovement) {
                    current = current.copy(
                        scale = nextScale,
                        cameraMovement = nextMovement
                    )
                }
            }

            // 3. 为未手动指定 sfxCue 的镜头自动推断爆点音效
            if (current.sfxCue.isBlank()) {
                val inferred = BuiltInSfxSynthesizer.inferSfxCue(
                    visualPrompt = current.visualPrompt,
                    dialogue = current.dialogue
                )
                if (inferred != SfxCueType.NONE) {
                    current = current.copy(sfxCue = inferred.id)
                }
            }

            // 4. 末镜高潮/钩子自动赋予 flash_white 与 boom
            if (index == ordered.lastIndex && isClimaxOrHookShot(episode, current)) {
                val nextTransition = if (ShotTransitionType.fromId(current.transitionType) == ShotTransitionType.CUT) {
                    ShotTransitionType.FLASH_WHITE.id
                } else {
                    current.transitionType
                }
                val nextSfx = if (current.sfxCue.isBlank()) {
                    SfxCueType.REVERSAL_BOOM.id
                } else {
                    current.sfxCue
                }
                if (nextTransition != current.transitionType || nextSfx != current.sfxCue) {
                    current = current.copy(
                        transitionType = nextTransition,
                        sfxCue = nextSfx
                    )
                }
            }

            result += current
        }

        return result
    }

    private fun <T> pickAlternate(candidates: List<T>, avoid: T, seedIndex: Int): T {
        if (candidates.isEmpty()) return avoid
        val start = Math.floorMod(seedIndex, candidates.size)
        for (offset in candidates.indices) {
            val candidate = candidates[(start + offset) % candidates.size]
            if (candidate != avoid) return candidate
        }
        return candidates.first()
    }

    private fun containsHookPunctuation(text: String): Boolean {
        return text.contains('！') || text.contains('!') || text.contains('？') || text.contains('?')
    }

    private fun hasHookEndingCue(dialogue: String): Boolean {
        val trimmed = dialogue.trim()
        if (trimmed.isEmpty()) return false
        return containsHookPunctuation(trimmed) || REVERSAL_HOOK_KEYWORDS.any { trimmed.contains(it) }
    }

    private fun isClimaxOrHookShot(episode: Episode, shot: StoryboardShot): Boolean {
        if (episode.hookEnding.isNotBlank()) return true
        if (hasHookEndingCue(shot.dialogue)) return true
        if (STRONG_EMOTION_KEYWORDS.any { shot.emotionMood.contains(it) }) return true
        if (BuiltInSfxSynthesizer.inferSfxCue(shot.visualPrompt, shot.dialogue) != SfxCueType.NONE) {
            return true
        }
        return false
    }
}
