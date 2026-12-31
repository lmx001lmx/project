package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.DramaProject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

data class ArcChapterDigest(
    val episodeNumber: Int,
    val title: String,
    val synopsis: String
)

data class ArcTreatmentChapterPlan(
    val episodeNumber: Int,
    val targetShotCount: Int,
    val keyScenes: List<String> = emptyList(),
    val lookaheadPropsOrCostumes: List<String> = emptyList(),
    val isClimaxAnchor: Boolean = false,
    val intimacyBeatBudget: Int = 0,
    val adultIntensityHint: String = ""
)

data class ArcTreatmentPlan(
    val projectId: String,
    val arcLabel: String = "",
    val climaxEpisodeStart: Int = 10,
    val climaxEpisodeEnd: Int = 15,
    val chapterPlans: List<ArcTreatmentChapterPlan> = emptyList(),
    val recommendedVariants: List<String> = emptyList(),
    val frequentScenes: List<String> = emptyList(),
    val generatedByLlm: Boolean = false
) {
    fun planFor(episodeNumber: Int): ArcTreatmentChapterPlan? =
        chapterPlans.firstOrNull { it.episodeNumber == episodeNumber }
}

/**
 * Phase 0：Arc Treatment 卷批预扫描规划器（10~20 章摘要窗口）。
 *
 * 在批量并发改写前识别：
 * - 必画名场面锚点与每话格数预算（默认对齐韩漫 60~80 格或用户设定）；
 * - 第 10~15 话区间一阶大高潮定位；
 * - 3~5 章前瞻窗口（Lookahead）中的“后补服装/核心道具”提示；
 * - 建议收敛的角色变体与高频复用场景。
 */
object ArcTreatmentPlanner {

    private const val LOOKAHEAD_WINDOW_CHAPTERS = 4
    private const val MIN_CLIMAX_EP = 10
    private const val MAX_CLIMAX_EP = 15

    private val NEGATED_CLIMAX_REGEX = Regex(
        """(?:并非|并不是|不是|没有|未曾|绝无|毫无|假装|假意|谈不上|不算)[\u4e00-\u9fa5]{0,4}(?:高潮|决战|反转|揭晓|真相|摊牌|告白|订婚|退婚|突破|觉醒|背叛|死亡|爆炸|围杀|大婚|越界|试探|撞破|失控|壁咚|强吻|拥吻|同床|捉奸|秘密曝光)"""
    )

    private val CLIMAX_KEYWORDS = Regex(
        "高潮|决战|反转|揭晓|真相|摊牌|告白|订婚|退婚|突破|觉醒|背叛|死亡|爆炸|围杀|大婚|坠崖|重生|对决|巅峰|终局|" +
            "越界|试探|撞破|修罗场|把柄|条件交换|失控|壁咚|强吻|拥吻|初吻|同床|共度|事后|余韵|升温|误会|吃醋|占有|捉奸|秘密曝光|协议"
    )
    private val INTIMACY_KEYWORDS = Regex(
        "越界|壁咚|强吻|拥吻|初吻|同床|共度|事后|余韵|暧昧|失控|低喘|耳语|褪|脱|锁骨|拥抱|贴近|亲密|占有"
    )
    private val PROP_OR_COSTUME_KEYWORDS = Regex(
        "(黑衣|白袍|战甲|铠甲|礼服|婚纱|斗篷|风衣|制服|长裙|玉佩|银戒|断剑|宝剑|长剑|匕首|密信|令牌|印章|合同|黑伞|面具|发簪|怀表|钥匙|药瓶|古籍|" +
            "西装|衬衫|领带|浴袍|睡裙|丝袜|高跟鞋|床单|房卡|门锁|手铐|红酒|酒杯|项链|耳环|口红|香水|手机|监控|录音|照片|支票|离婚协议|保密协议)"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun buildPrompt(
        project: DramaProject,
        chapters: List<ArcChapterDigest>,
        defaultTargetShotCount: Int = 64
    ): String {
        val safeTarget = defaultTargetShotCount.coerceIn(1, 120)
        val ordered = chapters.sortedBy { it.episodeNumber }.take(20)
        val digestBlock = ordered.joinToString("\n") { ch ->
            "- 第${ch.episodeNumber}话《${ch.title.ifBlank { "未命名" }}》：${ch.synopsis.replace("\n", " ").take(160)}"
        }
        return """
            你是韩漫总编剧与制作统筹。请对以下卷批摘要进行 Phase 0 Arc Treatment 预扫描：
            1. 标出每话必画名场面（高潮、关键转折、关系定型瞬间），按容量倒推分配格数预算（基准约 $safeTarget 格/话，第1话前3屏直切钩子）；
            2. 将第一场大高潮尽量对齐第 10~15 话区间；
            3. 用 3~5 章前瞻窗口识别后文才显露但前序需埋入的核心道具/换装（勿剧透反转结局）；
            4. 给出建议收敛的角色视觉变体与高频复用场景。
            作品：《${project.title}》（${project.genre.label}）
            章节摘要：
            $digestBlock
            仅返回 JSON：
            {
              "arcLabel": "本卷标题",
              "climaxEpisodeStart": 10,
              "climaxEpisodeEnd": 15,
              "recommendedVariants": ["角色名-战损/晚礼服"],
              "frequentScenes": ["高频场景名"],
              "chapterPlans": [
                {
                  "episodeNumber": 1,
                  "targetShotCount": $safeTarget,
                  "keyScenes": ["必画名场面1"],
                  "lookaheadPropsOrCostumes": ["核心道具或服装"],
                  "isClimaxAnchor": false,
                  "intimacyBeatBudget": 0,
                  "adultIntensityHint": "日常铺垫|暧昧升温|高张力亲密|余韵过渡"
                }
              ]
            }
        """.trimIndent()
    }

    /** 离线确定性预扫描基线：零网络阻塞，保证 16 路并发前即可产出格数预算与前瞻提示。 */
    fun buildLocalBaselinePlan(
        projectId: String,
        chapters: List<ArcChapterDigest>,
        defaultTargetShotCount: Int = 8,
        arcLabel: String = ""
    ): ArcTreatmentPlan {
        if (chapters.isEmpty()) {
            return ArcTreatmentPlan(projectId = projectId, arcLabel = arcLabel)
        }
        val ordered = chapters.sortedBy { it.episodeNumber }
        val baseShots = if (defaultTargetShotCount <= 0) 8 else defaultTargetShotCount.coerceIn(1, 120)
        val epNumbers = ordered.map { it.episodeNumber }
        val climaxRange = if (epNumbers.any { it in MIN_CLIMAX_EP..MAX_CLIMAX_EP }) {
            MIN_CLIMAX_EP..MAX_CLIMAX_EP
        } else {
            val start = ordered[ordered.size * 2 / 3].episodeNumber
            start..ordered.last().episodeNumber
        }

        val scores = ordered.associate { ch ->
            val sanitized = NEGATED_CLIMAX_REGEX.replace("${ch.title} ${ch.synopsis}", "")
            ch.episodeNumber to CLIMAX_KEYWORDS.findAll(sanitized).count()
        }
        val climaxCandidates = ordered.filter { it.episodeNumber in climaxRange }
        val topClimaxEp = (climaxCandidates.ifEmpty { ordered })
            .maxWithOrNull(compareBy<ArcChapterDigest>({ scores[it.episodeNumber] ?: 0 }, { it.episodeNumber }))
            ?.episodeNumber

        val cuesByEp = ordered.associate { ch ->
            val cues = PROP_OR_COSTUME_KEYWORDS.findAll("${ch.title} ${ch.synopsis}")
                .map { it.value }
                .distinct()
                .take(4)
                .toList()
            ch.episodeNumber to cues
        }

        val plans = ordered.mapIndexed { idx, ch ->
            val isClimax = ch.episodeNumber == topClimaxEp && ((scores[ch.episodeNumber] ?: 0) > 0 || ordered.size >= 3)
            val lookaheadWindow = ordered
                .subList(idx + 1, minOf(ordered.size, idx + 1 + LOOKAHEAD_WINDOW_CHAPTERS))
            val lookaheadCues = lookaheadWindow
                .flatMap { cuesByEp[it.episodeNumber].orEmpty() }
                .distinct()
                .take(5)
            val budget = if (isClimax) (baseShots * 1.25f).toInt().coerceAtLeast(baseShots + 1).coerceAtMost(120) else baseShots
            val keyScenes = CLIMAX_KEYWORDS.findAll(NEGATED_CLIMAX_REGEX.replace(ch.synopsis, ""))
                .map { it.value }
                .distinct()
                .take(3)
                .toList()
            val sanitizedSynopsis = NEGATED_CLIMAX_REGEX.replace("${ch.title} ${ch.synopsis}", "")
            val intimacyHits = INTIMACY_KEYWORDS.findAll(sanitizedSynopsis).count()
            val intimacyBeatBudget = when {
                intimacyHits >= 2 -> (budget * 0.4f).toInt().coerceAtLeast(4)
                intimacyHits == 1 -> (budget * 0.25f).toInt().coerceAtLeast(2)
                else -> 0
            }
            val adultIntensityHint = when {
                intimacyHits >= 2 -> "高张力亲密"
                intimacyHits == 1 -> "暧昧升温"
                isClimax -> "戏剧高潮"
                else -> "日常铺垫"
            }
            ArcTreatmentChapterPlan(
                episodeNumber = ch.episodeNumber,
                targetShotCount = budget,
                keyScenes = keyScenes,
                lookaheadPropsOrCostumes = lookaheadCues,
                isClimaxAnchor = isClimax,
                intimacyBeatBudget = intimacyBeatBudget,
                adultIntensityHint = adultIntensityHint
            )
        }

        return ArcTreatmentPlan(
            projectId = projectId,
            arcLabel = arcLabel,
            climaxEpisodeStart = climaxRange.first,
            climaxEpisodeEnd = climaxRange.last,
            chapterPlans = plans,
            generatedByLlm = false
        )
    }

    /** 容错解析 LLM 返回的 Arc Treatment JSON；失败时无缝回退至 [fallback]。 */
    fun parseOrFallback(
        rawJson: String?,
        projectId: String,
        fallback: ArcTreatmentPlan
    ): ArcTreatmentPlan {
        val trimmed = rawJson?.trim().orEmpty()
        if (trimmed.isEmpty()) return fallback
        val root = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return fallback
        val chapterPlans = (root["chapterPlans"] as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>()
            .mapNotNull { obj ->
                val ep = obj.intField("episodeNumber") ?: return@mapNotNull null
                if (ep <= 0) return@mapNotNull null
                val budget = (obj.intField("targetShotCount") ?: fallback.planFor(ep)?.targetShotCount ?: 8)
                    .coerceIn(1, 120)
                ArcTreatmentChapterPlan(
                    episodeNumber = ep,
                    targetShotCount = budget,
                    keyScenes = obj.stringListField("keyScenes").take(5),
                    lookaheadPropsOrCostumes = obj.stringListField("lookaheadPropsOrCostumes").take(6),
                    isClimaxAnchor = obj.booleanField("isClimaxAnchor") ?: false,
                    intimacyBeatBudget = (obj.intField("intimacyBeatBudget")
                        ?: fallback.planFor(ep)?.intimacyBeatBudget ?: 0).coerceIn(0, budget),
                    adultIntensityHint = (obj["adultIntensityHint"] as? JsonPrimitive)?.contentOrNull?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: fallback.planFor(ep)?.adultIntensityHint.orEmpty()
                )
            }
            .sortedBy { it.episodeNumber }
        if (chapterPlans.isEmpty()) return fallback

        val start = (root.intField("climaxEpisodeStart") ?: fallback.climaxEpisodeStart).coerceAtLeast(1)
        val end = (root.intField("climaxEpisodeEnd") ?: fallback.climaxEpisodeEnd).coerceAtLeast(start)
        return ArcTreatmentPlan(
            projectId = projectId,
            arcLabel = root.stringField("arcLabel").ifBlank { fallback.arcLabel },
            climaxEpisodeStart = start,
            climaxEpisodeEnd = end,
            chapterPlans = chapterPlans,
            recommendedVariants = root.stringListField("recommendedVariants").take(12),
            frequentScenes = root.stringListField("frequentScenes").take(12),
            generatedByLlm = true
        )
    }

    /** 将本章预扫描预算与后补道具/服装前瞻提示格式化为紧凑无剧透指令。 */
    fun formatChapterHint(plan: ArcTreatmentPlan?, episodeNumber: Int): String {
        val chPlan = plan?.planFor(episodeNumber) ?: return ""
        val parts = mutableListOf<String>()
        if (episodeNumber == 1) {
            parts += "第1话开篇前3屏直切事件钩子，严禁大段旁白铺陈世界观"
        }
        if (chPlan.isClimaxAnchor) {
            parts += "本章为卷批高潮锚点（建议预留充足情绪格与关键大格）"
        }
        if (chPlan.keyScenes.isNotEmpty()) {
            parts += "必画名场面聚焦：${chPlan.keyScenes.joinToString("、")}"
        }
        if (chPlan.lookaheadPropsOrCostumes.isNotEmpty()) {
            parts += "前瞻道具/服装一致留痕（勿剧透后文剧情）：${chPlan.lookaheadPropsOrCostumes.joinToString("、")}"
        }
        return if (parts.isEmpty()) "" else "【Arc Treatment 预扫描】${parts.joinToString("；")}"
    }

    private fun JsonObject.stringField(name: String): String =
        (get(name) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun JsonObject.intField(name: String): Int? =
        (get(name) as? JsonPrimitive)?.intOrNull

    private fun JsonObject.booleanField(name: String): Boolean? =
        (get(name) as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.stringListField(name: String): List<String> =
        (get(name) as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
}
