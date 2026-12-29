package com.huangguo.drama.data.remote

/**
 * 面向 ComfyUI（Illustrious / NoobAI / Pony / SDXL 韩漫微调底模）的
 * 英文 Danbooru Tag 编译器与正负冲突清洗器（纯 Kotlin）。
 *
 * 1. 按底模家族注入标准质量起手式、英文 Danbooru 导演/顶通高频词汇与英文防崩负向词；
 * 2. 默认剥离未翻译的纯中文长句，防止挤爆 CLIP 77-Token 窗口并稀释关键 Tag 权重；
 * 3. 双人场景自动推导 `1boy, 1girl` / `2girls` / `2boys` 角色数量锚点与防串色隔离词；
 * 4. 取消硬注入 `soft light censoring`（改为 `includeLightCensoring` 显式开关），并执行正负服装/特征互斥清洗。
 */
object ComfyDanbooruTagCompiler {

    enum class ModelFamily(
        val qualityPrefix: String,
        val defaultNegativeTags: String
    ) {
        PONY(
            qualityPrefix = "score_9, score_8_up, score_7_up, source_anime, manhwa, korean webtoon, semi-realistic, painterly shading, detailed eyes",
            defaultNegativeTags = "score_4, score_5, score_6, worst quality, low quality, lowres, bad anatomy, bad hands, extra digits, fewer digits, fused fingers, deformed, blurry, watermark, text, speech bubble, logo, chibi, 3d render, photorealistic"
        ),
        ILLUSTRIOUS_NOOBAI(
            qualityPrefix = "masterpiece, best quality, absurdres, korean webtoon, manhwa, semi-realistic, soft painterly lighting, luminous skin, glossy eyes, delicate lineart",
            defaultNegativeTags = "worst quality, low quality, normal quality, lowres, bad anatomy, bad hands, extra digits, missing fingers, fused fingers, extra limbs, distorted face, wall-eyed, blurry, watermark, text, speech bubble, logo, flat cel shading, thick black outlines, chibi, 3d render, photorealistic"
        ),
        SDXL_ANIME(
            qualityPrefix = "masterpiece, best quality, high detail, manhwa, webtoon illustration, polished digital painting, expressive eyes, cinematic lighting",
            defaultNegativeTags = "worst quality, low quality, lowres, bad anatomy, bad hands, extra fingers, extra limbs, ugly face, blurry, watermark, text, speech bubble, logo, chibi, 3d render"
        ),
        GENERAL(
            qualityPrefix = "",
            defaultNegativeTags = ""
        )
    }

    private val PONY_REGEX = Regex("""\bpony\b|autismmix|pdxl|everclear.*pony|ebara.*pony""", RegexOption.IGNORE_CASE)
    private val ILLUSTRIOUS_REGEX = Regex("""illustrious|noobai|\bnoob\b|\bilxl\b|wai[-_]?nsfw|hassaku.*xl|rouwei""", RegexOption.IGNORE_CASE)
    private val SDXL_ANIME_REGEX = Regex("""sdxl|animagine|kohaku|counterfeit.*xl|manhwa|webtoon|toptoon|hentai|nsfw.*xl|korean""", RegexOption.IGNORE_CASE)

    private val CJK_REGEX = Regex("""[\u4E00-\u9FFF]""")
    private val LATIN_TAG_REGEX = Regex("""[A-Za-z][A-Za-z0-9_:\-().,\s]*""")
    private val LORA_TAG_REGEX = Regex("""<lora:[^>]+>""", RegexOption.IGNORE_CASE)
    private val WEIGHT_WRAPPER_REGEX = Regex("""^\(+|\)+$""")
    private val WEIGHT_SUFFIX_REGEX = Regex(""":\s*-?\d+(?:\.\d+)?$""")

    private val FEMALE_CUE_REGEX = Regex("""女|她|少女|御姐|小姐|夫人|妻|姐|妹|裙|丝袜|高跟|胸|内衣|肩带|\b1girl\b|\bgirl\b|\bwoman\b""", RegexOption.IGNORE_CASE)
    private val MALE_CUE_REGEX = Regex("""男|他|霸总|先生|少爷|哥|弟|喉结|宽肩|领带|西装|\b1boy\b|\bboy\b|\bman\b""", RegexOption.IGNORE_CASE)
    private val DUAL_SCENE_REGEX = Regex("""双人|两人|二人|对峙|壁咚|俯身压迫|背后环抱|鼻尖相对|贴身|拥吻|亲吻|交叠|couple|kabedon|hug from behind|leaning over|pinning down|2people""", RegexOption.IGNORE_CASE)
    private val TRIAD_SCENE_REGEX = Regex("""三人|第三人|门缝.*窥视|桌下|3people|peeking through doorway|oblivious person""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_COUNT_REGEX = Regex("""\b(1boy|1girl|2boys|2girls|multiple boys|multiple girls|3girls|3boys)\b""", RegexOption.IGNORE_CASE)

    private val UNDRESSED_POS_MARKERS = setOf(
        "undressed", "partially undressed", "covered by blanket", "nude", "topless", "naked"
    )
    private val OUTERWEAR_REMOVED_MARKERS = setOf(
        "jacket removed", "inner shirt only", "no jacket"
    )
    private val FULL_CLOTHING_CONFLICTS = setOf(
        "suit", "suit jacket", "blazer", "overcoat", "coat", "jacket",
        "buttoned shirt", "tied necktie", "necktie", "evening dress", "dress",
        "fully clothed", "clothed", "dressed", "uniform"
    )
    private val OUTERWEAR_CONFLICTS = setOf(
        "suit jacket", "blazer", "overcoat", "coat", "tied necktie", "cape", "cloak"
    )

    /** 韩国顶通高频视觉词汇库（50+ 条，不含硬编码圣光遮挡与泛化 2people）。 */
    private val POSITIVE_TAG_RULES: List<Pair<Regex, String>> = listOf(
        // 机位与视角
        Regex("低角度仰拍|仰拍") to "(from below:1.15), low angle",
        Regex("高角度俯拍|俯拍") to "(from above:1.15), high angle",
        Regex("第一人称主观|主观POV|POV") to "(pov:1.2), looking at viewer, eye contact",
        Regex("局部插入特写|局部特写") to "(close-up:1.2), shallow depth of field, detail focus",
        Regex("过肩|窥视视角|门缝.*窥视") to "over-the-shoulder, peeking through doorway, voyeuristic framing, foreground silhouette",
        Regex("镜面|倒影|落地窗.*雨|雨夜窗") to "reflection, mirror, floor-to-ceiling window, rain on window, city night lights",
        Regex("浅景深|柔焦虚化|前景虚化") to "shallow depth of field, soft bokeh, blurred foreground, cinematic framing",
        // 光影氛围
        Regex("暗室|冷青蓝环境微光|台灯侧逆光") to "dim room, (rim lighting:1.15), warm lamp light, cool ambient shadow, atmospheric",
        Regex("午后窗帘|丁达尔光斑|窗帘斜光") to "window light, sheer curtains, warm backlighting, soft bokeh, dust motes",
        Regex("微红柔焦|水光折射|微红特写") to "soft glow, (glossy eyes:1.15), flushed cheeks, glistening skin, depth of field",
        Regex("顶通柔光") to "soft diffused lighting, airbrush shading, translucent skin highlights",
        Regex("逆光剪影|轮廓光|剪影") to "(backlight:1.2), silhouette, glowing rim outline, dramatic shadow",
        Regex("昏暗卧室|床头暖灯|暗灯") to "dark bedroom, warm bedside lamp, moody shadows, high contrast",
        // 双人构图（性别数量锚点由 inferSubjectCountTags 统一注入，避免泛化 2people 串色）
        Regex("上下位俯身压迫") to "leaning over, pinning down, dominant posture, looking down, distinct hair colors",
        Regex("壁咚|近距逼近") to "kabedon, against wall, close distance, tense gaze, distinct hair colors",
        Regex("背后环抱") to "hug from behind, arms around waist, whispering near ear, distinct hair colors",
        Regex("鼻尖相对") to "close faces, noses almost touching, intense eye contact, profile, distinct hair colors",
        Regex("强身高差|体型反差") to "(size difference:1.2), (height difference:1.15), broad shoulders, petite partner",
        // 手部与肢体微动作
        Regex("抓床单|紧攥床单|攥紧床单|抓皱床单") to "(gripping bedsheets:1.2), clenched hands, wrinkled silk sheets, knuckle detail",
        Regex("解纽扣|解开扣子|解衬衫") to "unbuttoning shirt, fingers on collar, open buttons",
        Regex("扯领带|松领带|拉领带") to "loosening necktie, pulling necktie, hand on tie",
        Regex("掐腰|揽腰|搂腰|扣腰") to "hand on waist, grabbing waist, firm grip, slim waist",
        Regex("捏下巴|抬下巴|挑起下巴") to "chin lift, holding chin, tilting head up, tense eye contact",
        Regex("扣腕|按手腕|攥住手腕|握腕") to "wrist grab, pinning wrist, expressive fingers, skin contact",
        Regex("十指相扣|紧扣手指") to "interlocked fingers, holding hands, close-up hands",
        Regex("抵唇|轻捂嘴|捂住嘴") to "finger on lips, covering mouth, hushed silence",
        // 肌肤质感与痕迹
        Regex("锁骨.*高光|锁骨") to "collarbone, clavicle highlight, luminous skin, warm rim light",
        Regex("腰线|腰窝|细腰|拱背") to "slim waist, waist curve, arched back, soft body highlight",
        Regex("指印|红痕|勒痕|掐痕") to "(handprint on skin:1.15), red marks, faint skin indentation",
        Regex("吻痕|草莓印|颈侧红印") to "hickey, kiss mark on neck, flushed skin",
        Regex("亲吻颈侧|咬耳垂|耳边低语|贴耳") to "kissing neck, kissing earlobe, whispering near ear, warm breath on neck",
        Regex("丝绸床单|凌乱床单|床褥凌乱") to "silk sheets, rumpled bedsheets, messy bed, deep fabric folds",
        // 眼神、微表情与呼吸感
        Regex("咬唇") to "biting own lip, tense expression",
        Regex("耳尖.*红|双颊.*绯红|红晕|耳根潮红") to "(blush:1.15), flushed face, red ears, flushed neck",
        Regex("微汗|汗珠|汗湿|香汗") to "(sweat:1.15), glistening skin, sweat sheen, dewy skin, damp hair",
        Regex("含水光|泪光|水光微颤") to "(watery eyes:1.15), detailed glossy pupils, trembling eyelashes",
        Regex("迷离|半睁眼|半垂眼|涣散") to "(half-closed eyes:1.2), bedroom eyes, unfocused gaze, hazy eyes",
        Regex("冷眸|审视|冷笑|勾唇") to "sharp eyes, cold gaze, smirk, subtle intensity",
        Regex("惊慌|错愕|瞳孔震颤|瞪大眼") to "wide eyes, dilated pupils, trembling eyes, startled expression",
        Regex("喘息|热气|水汽|雾气|急促呼吸") to "parted lips, heavy breathing, warm breath, steam, humid air, glossy lips",
        // 服装褪卸状态机（7 阶；不在此硬注入 soft light censoring）
        Regex("外套.*已褪去|褪去外套") to "(jacket removed:1.2), unbuttoned collar, inner shirt only, loosened tie",
        Regex("内衣/半褪|仅保留贴身内搭|半褪内搭") to "(partially undressed:1.2), strap slip, off shoulder, collarbone, bare shoulders",
        Regex("已褪去衣物|被褥遮挡|被褥、床单褶皱") to "(undressed:1.25), (covered by blanket:1.25), bedsheet drape, bare shoulders, steam, soft backlight silhouette",
        Regex("衣领微微敞开|领口微散") to "open collar, slightly disheveled clothes, messy loose hair",
        Regex("衣衫褶皱微乱|衣衫微乱") to "disheveled clothes, wrinkled shirt, loose collar, messy hair",
        Regex("发丝凌乱微湿|水光喘息") to "messy damp hair, parted lips, heavy breathing, taut fabric folds",
        Regex("湿透|湿衬衫|贴身湿衣") to "(wet shirt:1.2), sheer fabric, clinging clothes, glistening skin",
        Regex("肩带滑落|露肩") to "(strap slip:1.2), off shoulder, exposed shoulder",
        Regex("丝袜|黑丝|高跟鞋") to "sheer pantyhose, thighhighs, high heels",
        Regex("浴袍.*敞|睡袍|浴巾") to "open bathrobe, loose robe, wet hair, post-bath glow",
        // 复合排版
        Regex("复合画中画构图|右下角.*小方框") to "inset panel, picture-in-picture, white border inset closeup",
        Regex("左右双格对峙") to "split screen, vertical border, two panels side by side",
        Regex("斜切对峙复合构图") to "diagonal split panel, comic panel border, dual reaction closeup"
    )

    private val NEGATIVE_CN_TO_EN: List<Pair<Regex, String>> = listOf(
        Regex("穿回衣服|完整着装") to "(clothed:1.3), fully clothed, dressed, shirt, suit, dress, jacket",
        Regex("穿回外衣|扣紧衬衫|完整礼服") to "(fully clothed:1.25), buttoned shirt, suit jacket, evening dress",
        Regex("穿回外套|完整西装外套|领带已系好") to "suit jacket, overcoat, blazer, tied necktie",
        Regex("廉价日漫平涂赛璐璐") to "flat cel shading, cheap anime flat color",
        Regex("粗黑死板外轮廓线") to "thick black outlines, harsh ink lines",
        Regex("低幼Q版大头比例") to "chibi, oversized head, childlike proportions",
        Regex("塑料感3D建模") to "3d render, plastic skin, cgi, doll",
        Regex("真人实拍照片感") to "photorealistic, photograph, live action, real life",
        Regex("肢体融合|身体穿透|第三只手") to "merged bodies, extra arms, third hand, clipping limbs, fused limbs",
        Regex("手指粘连|畸变手指|多余手指") to "bad hands, fused fingers, extra digits, mutated hands",
        Regex("串脸|双人发色混淆|服饰互换") to "face swap, cloned face, swapped hair color, outfit swap",
        Regex("斗鸡眼|不对称瞳孔") to "cross-eyed, asymmetrical eyes, deformed pupils",
        Regex("过度曝光死白") to "overexposed, blown highlights",
        Regex("脏污暗部噪点") to "muddy shadows, heavy noise, jpeg artifacts",
        Regex("网点纸黑白漫画") to "monochrome, halftone, screentone, grayscale"
    )

    fun detectModelFamily(modelName: String): ModelFamily {
        val clean = modelName.trim()
        if (clean.isEmpty()) return ModelFamily.GENERAL
        return when {
            PONY_REGEX.containsMatchIn(clean) -> ModelFamily.PONY
            ILLUSTRIOUS_REGEX.containsMatchIn(clean) -> ModelFamily.ILLUSTRIOUS_NOOBAI
            SDXL_ANIME_REGEX.containsMatchIn(clean) -> ModelFamily.SDXL_ANIME
            else -> ModelFamily.GENERAL
        }
    }

    private fun normalizeTagCore(raw: String): String =
        raw.trim()
            .let { WEIGHT_WRAPPER_REGEX.replace(it, "") }
            .let { WEIGHT_SUFFIX_REGEX.replace(it, "") }
            .replace('_', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
            .lowercase()

    /**
     * 仅保留可被 CLIP 有效理解的英文 Tag / 权重 / LoRA 触发词，丢弃纯中文长句以避免挤爆 77-Token 窗口。
     */
    private fun extractResidualEnglishTags(rawText: String): List<String> {
        if (rawText.isBlank()) return emptyList()
        val kept = linkedSetOf<String>()
        LORA_TAG_REGEX.findAll(rawText).forEach { kept += it.value.trim() }
        val withoutLora = LORA_TAG_REGEX.replace(rawText, ",")
        withoutLora.split(",", "，", ";", "；", "\n", "。")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { chunk ->
                val hasCjk = CJK_REGEX.containsMatchIn(chunk)
                if (!hasCjk) {
                    kept += chunk
                } else {
                    // 混合段中仅抽离英文 Tag/短语（长度>=3），扔掉中文自然语言描述
                    LATIN_TAG_REGEX.findAll(chunk)
                        .map { it.value.trim().trim('(', ')', ':', '-', '_') }
                        .filter { it.length >= 3 && !it.equals("pov", ignoreCase = true) }
                        .forEach { kept += it }
                }
            }
        return kept.toList()
    }

    /**
     * 为双人/三人场景推导明确性别与人数 Danbooru 锚点（优先 `1boy, 1girl` 替代泛化 `2people`）。
     */
    private fun inferSubjectCountTags(
        cleanPositive: String,
        structuredTags: List<String>,
        characterNames: List<String>
    ): List<String> {
        val combined = buildString {
            append(cleanPositive)
            append(' ')
            append(structuredTags.joinToString(" "))
            append(' ')
            append(characterNames.joinToString(" "))
        }
        if (EXPLICIT_COUNT_REGEX.containsMatchIn(combined)) return emptyList()
        if (TRIAD_SCENE_REGEX.containsMatchIn(combined) || characterNames.size >= 3) {
            return listOf("3people", "clear subject separation", "distinct hair colors")
        }
        val isDual = DUAL_SCENE_REGEX.containsMatchIn(combined) || characterNames.size == 2
        if (!isDual) return emptyList()
        val hasFemale = FEMALE_CUE_REGEX.containsMatchIn(combined)
        val hasMale = MALE_CUE_REGEX.containsMatchIn(combined)
        return when {
            !hasMale && (Regex("""两女|双女|两位女|百合|\byuri\b|\b2girls\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) ||
                (hasFemale && combined.count { it == '她' } >= 2)) ->
                listOf("2girls", "yuri", "distinct hair colors", "clear subject separation")
            !hasFemale && (Regex("""两男|双男|两位男|耽美|\byaoi\b|\b2boys\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) ||
                (hasMale && combined.count { it == '他' } >= 2)) ->
                listOf("2boys", "yaoi", "distinct hair colors", "clear subject separation")
            else ->
                listOf("1boy", "1girl", "hetero", "distinct hair colors", "clear subject separation")
        }
    }

    /**
     * 将已经过 `splitInlineNegativeForComfy` 清洗后的正向/负向文本，
     * 按底模家族编译为高信噪比英文 Danbooru Tag（默认剔除纯中文长句、关闭圣光词硬注入、并清洗正负冲突）。
     */
    fun enhanceForModelFamily(
        modelName: String,
        cleanPositive: String,
        cleanNegative: String,
        structuredPositiveTags: List<String> = emptyList(),
        structuredNegativeTags: List<String> = emptyList(),
        includeLightCensoring: Boolean = false,
        characterNames: List<String> = emptyList(),
        retainRawChinesePositive: Boolean = false
    ): Pair<String, String> {
        val family = detectModelFamily(modelName)
        if (family == ModelFamily.GENERAL) return cleanPositive to cleanNegative

        val matchedPosTags = linkedSetOf<String>()
        for (raw in structuredPositiveTags) {
            raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach(matchedPosTags::add)
        }
        for ((regex, tags) in POSITIVE_TAG_RULES) {
            if (regex.containsMatchIn(cleanPositive)) {
                tags.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach(matchedPosTags::add)
            }
        }
        val subjectAnchors = inferSubjectCountTags(cleanPositive, structuredPositiveTags, characterNames)
        if (subjectAnchors.isNotEmpty()) {
            // 移除泛化 2people，避免与 1boy/1girl 等精确人数锚点重复或互相干扰
            matchedPosTags.removeAll { normalizeTagCore(it) == "2people" }
            val reordered = linkedSetOf<String>()
            reordered.addAll(subjectAnchors)
            reordered.addAll(matchedPosTags)
            matchedPosTags.clear()
            matchedPosTags.addAll(reordered)
        }
        if (includeLightCensoring) {
            val posCoresNow = matchedPosTags.map { normalizeTagCore(it) }.toSet()
            if (posCoresNow.any { it in UNDRESSED_POS_MARKERS }) {
                matchedPosTags.add("soft light censoring")
                matchedPosTags.add("light rays censoring")
            }
        }

        // 正向补充英文残留词（默认不把未翻译的整段中文塞到末尾挤爆 77-Token 窗口）
        if (retainRawChinesePositive) {
            cleanPositive.trim().takeIf { it.isNotEmpty() }?.let(matchedPosTags::add)
        } else {
            extractResidualEnglishTags(cleanPositive).forEach(matchedPosTags::add)
        }

        // 正负冲突清洗（第一步：脱卸场景清理正向残留完整服饰词，不对称场景除外）
        val posCoresBeforeScrub = matchedPosTags.map { normalizeTagCore(it) }.toSet()
        val hasAsymmetricContrast = posCoresBeforeScrub.contains("clothed and undressed contrast")
        val hasFullOrHalfUndress = !hasAsymmetricContrast && posCoresBeforeScrub.any { it in UNDRESSED_POS_MARKERS }
        val hasOuterwearRemoved = !hasAsymmetricContrast && posCoresBeforeScrub.any { it in OUTERWEAR_REMOVED_MARKERS }
        if (hasFullOrHalfUndress) {
            matchedPosTags.removeAll { normalizeTagCore(it) in FULL_CLOTHING_CONFLICTS }
        } else if (hasOuterwearRemoved) {
            matchedPosTags.removeAll { normalizeTagCore(it) in OUTERWEAR_CONFLICTS }
        }

        val alreadyHasQuality = matchedPosTags.any {
            val c = normalizeTagCore(it)
            c == "masterpiece" || c == "score_9" || c == "score 9"
        }
        val enhancedPositive = buildList {
            if (!alreadyHasQuality && family.qualityPrefix.isNotBlank()) add(family.qualityPrefix)
            if (matchedPosTags.isNotEmpty()) add(matchedPosTags.joinToString(", "))
        }.joinToString(", ")

        val matchedNegTags = linkedSetOf<String>()
        val negLookupSource = buildList {
            if (cleanNegative.isNotBlank()) add(cleanNegative)
            if (structuredNegativeTags.isNotEmpty()) add(structuredNegativeTags.joinToString(", "))
        }.joinToString(", ")
        for ((regex, tags) in NEGATIVE_CN_TO_EN) {
            if (regex.containsMatchIn(negLookupSource)) {
                tags.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach(matchedNegTags::add)
            }
        }
        // 仅保留英文负向 Tag（默认过滤纯中文负向句，避免污染 CLIP 负向 77-Token 窗口）
        structuredNegativeTags.forEach { raw ->
            extractResidualEnglishTags(raw).forEach(matchedNegTags::add)
        }
        extractResidualEnglishTags(cleanNegative).forEach(matchedNegTags::add)

        // 正负冲突清洗（第二步：负向词不得与当前激活的正向特征同核打架）
        val finalPosCores = (
            (if (!alreadyHasQuality && family.qualityPrefix.isNotBlank()) family.qualityPrefix.split(",") else emptyList()) +
                matchedPosTags
            ).map { normalizeTagCore(it) }.toSet()

        val mergedNegative = buildList {
            if (family.defaultNegativeTags.isNotBlank()) add(family.defaultNegativeTags)
            if (matchedNegTags.isNotEmpty()) add(matchedNegTags.joinToString(", "))
        }.flatMap { it.split(",", "，", ";", "；") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { negTag ->
                val core = normalizeTagCore(negTag)
                core.isNotEmpty() && core in finalPosCores
            }
            .distinctBy { normalizeTagCore(it) }
            .joinToString(", ")

        return enhancedPositive to mergedNegative
    }
}
