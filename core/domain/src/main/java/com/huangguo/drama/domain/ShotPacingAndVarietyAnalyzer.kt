package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition

enum class PacingIssueKind(val label: String) {
    CONSECUTIVE_SAME_SCALE("连续景别重复"),
    LOW_SCALE_VARIETY("景别层次单一"),
    ACTION_BEAT_PHASE_GAP("动作相位断层"),
    MISSING_PRE_PEAK_PAUSE("高潮前缺静音留白"),
    EYELINE_AXIS_JUMP("视线越轴跳切"),
    WARDROBE_PROGRESSION_REGRESSION("着装阶段倒挂")
}

/** V2 导演维度节奏体检输入帧（纯领域模型，供工作室与漫画工坊复用）。 */
data class V2PacingFrame(
    val shotIndex: Int,
    val cameraAngle: String = "",
    val scale: String? = null,
    val sceneKey: String = "",
    val textCue: String = "",
    val hasDialogue: Boolean = false,
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val gutterTransition: WebtoonGutterTransition = WebtoonGutterTransition.DEFAULT,
    val panelRhythm: String = "",
    val wardrobeState: String = "",
    val characterKey: String = "",
    val spatialAnchor: String = "",
    val dominantCharacterName: String = ""
)

data class PacingIssue(
    val kind: PacingIssueKind,
    val affectedShotIndexes: List<Int>,
    val message: String,
    val suggestion: String
)

data class ShotPacingReport(
    val totalShots: Int,
    val distinctScaleCount: Int,
    val maxConsecutiveSameScale: Int,
    val varietyScore: Int,
    val issues: List<PacingIssue>,
    val summary: String
) {
    val isHealthy: Boolean get() = issues.isEmpty()
    val rhythmScore: Int get() = varietyScore
    val summaryText: String get() = summary
}

typealias EpisodePacingReport = ShotPacingReport

data class PacingOptimizeResult(
    val updatedShots: List<StoryboardShot>,
    val modifiedCount: Int,
    val beforeScore: Int,
    val afterScore: Int
)

object ShotPacingAndVarietyAnalyzer {

    private const val MAX_CONSECUTIVE_SCALE = 3

    private val WARDROBE_RANK: Map<String, Int> = mapOf(
        "NEAT" to 0,
        "SLIGHTLY_LOOSE" to 1,
        "DISHEVELED_FLUSHED" to 2,
        "HEAVY_TENSION" to 3,
        "OUTERWEAR_REMOVED" to 4,
        "INNERWEAR_HALF_OFF" to 5,
        "FULLY_UNDRESSED_DRAPED" to 6
    )
    private val RECLOTH_CUE_REGEX = Regex("""穿回|穿上|换上|披上|整理好|扣好|重新穿|拉上拉链|系好""")

    private data class Framing(val shotIndex: Int, val scale: String?)

    fun analyze(shots: List<StoryboardShot>): ShotPacingReport =
        analyzeFraming(shots.sortedBy { it.shotIndex }.map { Framing(it.shotIndex, it.scale.name) })

    fun analyzeComic(angles: List<Pair<Int, String>>): ShotPacingReport {
        val frames = angles.sortedBy { it.first }.map { (index, raw) ->
            Framing(index, inferScaleFromAngle(raw))
        }
        return analyzeFraming(frames)
    }

    /** V2 全维度节奏体检：覆盖景别连续性、动作相位序列、高潮前静音留白、相邻视线越轴与 7 阶着装倒挂。 */
    fun analyzeV2(frames: List<V2PacingFrame>): ShotPacingReport {
        val sorted = frames.sortedBy { it.shotIndex }
        if (sorted.isEmpty()) {
            return ShotPacingReport(0, 0, 0, 100, emptyList(), "暂无漫画分格")
        }
        val base = analyzeFraming(sorted.map { Framing(it.shotIndex, it.scale?.takeIf(String::isNotBlank) ?: inferScaleFromAngle(it.cameraAngle)) })
        val v2Issues = mutableListOf<PacingIssue>()

        // 1) WebtoonActionBeat 相位断层检查：ANTICIPATION 直跳 PEAK 缺 CONTACT，或存在 PEAK 却无余韵
        val phaseGapIndexes = mutableListOf<Int>()
        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val cur = sorted[i]
            val sameScene = prev.sceneKey.isBlank() || cur.sceneKey.isBlank() || prev.sceneKey == cur.sceneKey
            if (sameScene && prev.actionBeat == WebtoonActionBeat.ANTICIPATION && cur.actionBeat == WebtoonActionBeat.PEAK) {
                phaseGapIndexes += cur.shotIndex
            }
        }
        val hasPeak = sorted.any { it.actionBeat == WebtoonActionBeat.PEAK }
        val lastPeakIdx = sorted.indexOfLast { it.actionBeat == WebtoonActionBeat.PEAK }
        val missingAfterglow = hasPeak && lastPeakIdx in 0 until sorted.lastIndex &&
            sorted.subList(lastPeakIdx + 1, sorted.size).none { it.actionBeat == WebtoonActionBeat.AFTERGLOW }
        if (phaseGapIndexes.isNotEmpty() || missingAfterglow) {
            val affected = (phaseGapIndexes + if (missingAfterglow) listOf(sorted[lastPeakIdx].shotIndex) else emptyList()).distinct()
            val detail = buildString {
                if (phaseGapIndexes.isNotEmpty()) append("起势(ANTICIPATION)直跳峰值(PEAK)，缺少触碰建立(CONTACT)过渡格")
                if (phaseGapIndexes.isNotEmpty() && missingAfterglow) append("；")
                if (missingAfterglow) append("峰值后缺少余韵留白(AFTERGLOW)收尾格")
            }
            v2Issues += PacingIssue(
                kind = PacingIssueKind.ACTION_BEAT_PHASE_GAP,
                affectedShotIndexes = affected,
                message = "动作相位断层：$detail",
                suggestion = "按「起势→接触→峰值→余韵」补齐微镜头过渡，避免情绪推进生硬跳变"
            )
        }

        // 2) 高潮/满屏大格前是否预留静音或拉长留白格
        val missingPauseIndexes = mutableListOf<Int>()
        for (i in sorted.indices) {
            val cur = sorted[i]
            val isPeakFrame = cur.actionBeat == WebtoonActionBeat.PEAK ||
                cur.panelRhythm.equals("FULL_BLEED_HERO", ignoreCase = true)
            if (!isPeakFrame || i == 0) continue
            val window = sorted.subList((i - 2).coerceAtLeast(0), i)
            val hasBreathing = window.any { p ->
                !p.hasDialogue ||
                    p.gutterTransition == WebtoonGutterTransition.SILENT_PAUSE_WHITE ||
                    p.gutterTransition == WebtoonGutterTransition.BREATHING_WHITE ||
                    p.gutterTransition == WebtoonGutterTransition.FADE_TO_DARK ||
                    p.panelRhythm.equals("LONG_EMOTION", ignoreCase = true)
            }
            if (!hasBreathing) missingPauseIndexes += cur.shotIndex
        }
        if (missingPauseIndexes.isNotEmpty()) {
            v2Issues += PacingIssue(
                kind = PacingIssueKind.MISSING_PRE_PEAK_PAUSE,
                affectedShotIndexes = missingPauseIndexes,
                message = "高潮/满屏格前 2 格均未预留静音停顿或拉长留白呼吸格",
                suggestion = "在高潮格前插入 1 格零对白眼神特写或拉长 SILENT_PAUSE_WHITE / LONG_EMOTION 蓄力停顿"
            )
        }

        // 3) 相邻格视线越轴跳切：不同主体切换时同向 LOOK_LEFT/LOOK_RIGHT 或同向俯仰 LOOK_UP/LOOK_DOWN
        val axisJumpIndexes = mutableListOf<Int>()
        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val cur = sorted[i]
            val sameScene = prev.sceneKey.isBlank() || cur.sceneKey.isBlank() || prev.sceneKey == cur.sceneKey
            if (!sameScene || prev.eyeLine == WebtoonEyeLine.NONE || cur.eyeLine == WebtoonEyeLine.NONE) continue
            val speakerChanged = prev.characterKey.isNotBlank() && cur.characterKey.isNotBlank() && prev.characterKey != cur.characterKey
            if (speakerChanged && prev.eyeLine == cur.eyeLine &&
                cur.eyeLine in setOf(
                    WebtoonEyeLine.LOOKING_LEFT,
                    WebtoonEyeLine.LOOKING_RIGHT,
                    WebtoonEyeLine.LOOKING_UP,
                    WebtoonEyeLine.LOOKING_DOWN
                )
            ) {
                axisJumpIndexes += cur.shotIndex
            }
        }
        if (axisJumpIndexes.isNotEmpty()) {
            v2Issues += PacingIssue(
                kind = PacingIssueKind.EYELINE_AXIS_JUMP,
                affectedShotIndexes = axisJumpIndexes,
                message = "相邻正反打镜头视线同向（疑越轴跳切），削弱对视空间连贯性",
                suggestion = "交替切换主体的视线应互为镜像（如望右↔望左、俯视↔仰视），或插入 EYE_CONTACT_LOCKED 锚定"
            )
        }

        // 3b) 同格双人站位锚点与视线方向矛盾检查（仅在主体未指向受控方时触发，避免反打客体误报）
        val anchorConflictIndexes = sorted.filter { frame ->
            val dom = frame.dominantCharacterName.trim()
            val curChar = frame.characterKey.trim()
            if (dom.isNotEmpty() && curChar.isNotEmpty() && !curChar.equals(dom, ignoreCase = true)) {
                return@filter false
            }
            val anchor = frame.spatialAnchor.trim().uppercase()
            when (anchor) {
                "DOMINANT_LEFT_RECEPTIVE_RIGHT" -> frame.eyeLine == WebtoonEyeLine.LOOKING_LEFT
                "DOMINANT_RIGHT_RECEPTIVE_LEFT" -> frame.eyeLine == WebtoonEyeLine.LOOKING_RIGHT
                "DOMINANT_TOP_RECEPTIVE_BOTTOM" -> frame.eyeLine == WebtoonEyeLine.LOOKING_UP
                else -> false
            }
        }.map { it.shotIndex }
        if (anchorConflictIndexes.isNotEmpty()) {
            v2Issues += PacingIssue(
                kind = PacingIssueKind.EYELINE_AXIS_JUMP,
                affectedShotIndexes = anchorConflictIndexes,
                message = "主导角色站位锚点与视线朝向矛盾（如左压右却标为向左看，疑似 180° 越轴）",
                suggestion = "核对主导位站位（LEFT/RIGHT/TOP）与 eyeLine 方向，确保视线指向受控方"
            )
        }

        // 4) 同场戏 7 阶着装进度倒挂检查
        val wardrobeRegressIndexes = mutableListOf<Int>()
        val maxRankByScene = mutableMapOf<String, Pair<Int, Int>>() // sceneKey -> (maxRank, shotIndex)
        for (cur in sorted) {
            val rank = WARDROBE_RANK[cur.wardrobeState.trim().uppercase()] ?: continue
            val sKey = cur.sceneKey.trim().ifBlank { "__default__" }
            val prev = maxRankByScene[sKey]
            if (prev != null && rank < prev.first && !RECLOTH_CUE_REGEX.containsMatchIn(cur.textCue)) {
                wardrobeRegressIndexes += cur.shotIndex
            } else if (prev == null || rank > prev.first || RECLOTH_CUE_REGEX.containsMatchIn(cur.textCue)) {
                maxRankByScene[sKey] = rank to cur.shotIndex
            }
        }
        if (wardrobeRegressIndexes.isNotEmpty()) {
            v2Issues += PacingIssue(
                kind = PacingIssueKind.WARDROBE_PROGRESSION_REGRESSION,
                affectedShotIndexes = wardrobeRegressIndexes,
                message = "同场戏 7 阶着装状态出现无故回退/穿回（未检测到穿衣/整理剧情线索）",
                suggestion = "检查并对齐同场戏着装递进阶梯，或补充明确的穿衣/整理过渡描写"
            )
        }

        val allIssues = base.issues + v2Issues
        val penalty = base.issues.size * 15 + v2Issues.size * 12
        val score = (100 - penalty).coerceIn(15, 100)
        return base.copy(
            varietyScore = score,
            issues = allIssues,
            summary = if (allIssues.isEmpty()) base.summary else "发现 ${allIssues.size} 项构图与 V2 导演节奏建议"
        )
    }

    private fun inferScaleFromAngle(raw: String): String? {
        val angle = raw.trim().lowercase().replace('-', ' ')
        return when {
            "大特写" in angle || "extreme close" in angle || angle == "ecu" -> "ECU"
            "特写" in angle || "close up" in angle || angle == "cu" -> "CU"
            "近景" in angle || "medium close" in angle -> "MCU"
            "中景" in angle || "medium shot" in angle || angle == "ms" -> "MS"
            "远景" in angle || "long shot" in angle -> "LS"
            "全景" in angle || "wide shot" in angle || angle == "ws" -> "WS"
            "过肩" in angle || "over the shoulder" in angle || angle == "ots" -> "OTS"
            else -> null
        }
    }

    private fun analyzeFraming(shots: List<Framing>): ShotPacingReport {
        if (shots.isEmpty()) {
            return ShotPacingReport(0, 0, 0, 100, emptyList(), "暂无漫画分格")
        }
        val issues = mutableListOf<PacingIssue>()
        var maxRun = 0
        var curRun = 0
        val repeatedIndexes = mutableListOf<Int>()
        for ((i, shot) in shots.withIndex()) {
            curRun = when {
                shot.scale == null -> 0
                shot.scale == shots.getOrNull(i - 1)?.scale -> curRun + 1
                else -> 1
            }
            maxRun = maxOf(maxRun, curRun)
            if (curRun > MAX_CONSECUTIVE_SCALE) repeatedIndexes.add(shot.shotIndex)
        }
        if (repeatedIndexes.isNotEmpty()) {
            issues.add(
                PacingIssue(
                    kind = PacingIssueKind.CONSECUTIVE_SAME_SCALE,
                    affectedShotIndexes = repeatedIndexes,
                    message = "连续超过 $MAX_CONSECUTIVE_SCALE 格使用相同景别",
                    suggestion = "在特写、中景与全景之间交替切换以增强漫画阅读节奏"
                )
            )
        }
        val distinctScales = shots.mapNotNull { it.scale }.toSet().size
        if (shots.size >= 4 && maxRun == shots.size) {
            issues.add(
                PacingIssue(
                    kind = PacingIssueKind.LOW_SCALE_VARIETY,
                    affectedShotIndexes = shots.map { it.shotIndex },
                    message = "整话所有分格均为同一景别",
                    suggestion = "至少使用 2-3 种景别构图丰富画面层次"
                )
            )
        }
        val score = (100 - issues.size * 20).coerceIn(20, 100)
        return ShotPacingReport(
            totalShots = shots.size,
            distinctScaleCount = distinctScales,
            maxConsecutiveSameScale = maxRun,
            varietyScore = score,
            issues = issues,
            summary = when {
                issues.isNotEmpty() -> "发现 ${issues.size} 项构图节奏建议"
                distinctScales == 0 -> "暂无明确景别"
                else -> "漫画分格构图节奏良好（${distinctScales} 种景别）"
            }
        )
    }

    fun autoDiversify(shots: List<StoryboardShot>, lockedShotIds: Set<String> = emptySet()): List<StoryboardShot> {
        if (shots.size < 3) return shots
        val narrativeOrder = listOf(ShotScale.MS, ShotScale.CU, ShotScale.OTS, ShotScale.WS, ShotScale.ECU)
            .filter { it in ShotScale.entries }
            .ifEmpty { ShotScale.entries }
        val result = shots.toMutableList()
        var run = 1
        val indexes = shots.indices.sortedBy { shots[it].shotIndex }
        for (position in 1 until indexes.size) {
            val i = indexes[position]
            val current = result[i]
            val previous = result[indexes[position - 1]]
            if (current.scale == previous.scale) {
                run++
                val isProtectedEstablishing = position == 0 || (current.shotIndex == 1 && current.scale == ShotScale.WS)
                val isSilentBreathBeat = current.dialogue.isBlank() && current.narration.isBlank()
                if (isProtectedEstablishing || isSilentBreathBeat) {
                    run = 1
                } else if (run > MAX_CONSECUTIVE_SCALE && current.id !in lockedShotIds) {
                    val nextScale = indexes.getOrNull(position + 1)?.let { result[it].scale }
                    val allowOts = current.characterIds.size >= 2
                    val alt = narrativeOrder.firstOrNull {
                        it != previous.scale && it != nextScale && (allowOts || it != ShotScale.OTS)
                    } ?: ShotScale.MS
                    result[i] = current.copy(scale = alt)
                    run = 1
                }
            } else {
                run = 1
            }
        }
        return result
    }

    fun optimizeMonotonousShots(
        shots: List<StoryboardShot>,
        lockedShotIds: Set<String> = emptySet()
    ): PacingOptimizeResult {
        if (shots.isEmpty()) {
            return PacingOptimizeResult(
                updatedShots = emptyList(),
                modifiedCount = 0,
                beforeScore = 100,
                afterScore = 100
            )
        }
        val beforeReport = analyze(shots)
        val diversified = autoDiversify(shots, lockedShotIds)
        val modifiedCount = shots.zip(diversified).count { (orig, upd) -> orig != upd }
        val afterReport = analyze(diversified)
        return PacingOptimizeResult(
            updatedShots = diversified,
            modifiedCount = modifiedCount,
            beforeScore = beforeReport.varietyScore,
            afterScore = afterReport.varietyScore
        )
    }
}
