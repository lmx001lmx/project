package com.huangguo.drama.data.remote

/**
 * 面向 ComfyUI（Illustrious / NoobAI / Pony / SDXL 韩漫微调底模）的
 * 英文 Danbooru Tag 增强与模型家族质量起手式编译器（纯 Kotlin）。
 *
 * 解决中文长句直传 CLIP 编码器几乎无效、以及缺少标准质量起手式与英文负向词的问题；
 * 在保留原画面细节文本的同时，为匹配的底模家族自动注入对应的英文 Tag、权重与防崩负向词。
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

    /** (中文关键字, 英文 Danbooru Tag, 可选仅加到负向词) */
    private val POSITIVE_TAG_RULES: List<Pair<Regex, String>> = listOf(
        // 机位与视角
        Regex("低角度仰拍|仰拍") to "(from below:1.15), low angle",
        Regex("高角度俯拍|俯拍") to "(from above:1.15), high angle",
        Regex("第一人称主观|主观POV|POV") to "(pov:1.2), looking at viewer, eye contact",
        Regex("局部插入特写|局部特写") to "(close-up:1.2), shallow depth of field, detail focus",
        // 光影氛围
        Regex("暗室|冷青蓝环境微光|台灯侧逆光") to "dim room, (rim lighting:1.15), warm lamp light, cool ambient shadow, atmospheric",
        Regex("午后窗帘|丁达尔光斑|窗帘斜光") to "window light, sheer curtains, warm backlighting, soft bokeh, dust motes",
        Regex("微红柔焦|水光折射|微红特写") to "soft glow, (glossy eyes:1.15), flushed cheeks, glistening skin, depth of field",
        Regex("顶通柔光") to "soft diffused lighting, airbrush shading, translucent skin highlights",
        // 双人构图
        Regex("上下位俯身压迫") to "2people, leaning over, pinning down, dominant posture, looking down",
        Regex("壁咚|近距逼近") to "2people, kabedon, against wall, close distance, tense gaze",
        Regex("背后环抱") to "2people, hug from behind, arms around waist, whispering near ear",
        Regex("鼻尖相对") to "2people, close faces, noses almost touching, intense eye contact, profile",
        // 微表情
        Regex("咬唇") to "biting own lip, tense expression",
        Regex("耳尖.*红|双颊.*绯红|红晕") to "(blush:1.15), flushed face, red ears",
        Regex("微汗|汗珠|汗湿") to "(sweat:1.1), glistening skin, damp hair",
        Regex("含水光|泪光|水光微颤") to "(watery eyes:1.15), detailed glossy pupils",
        // 服装褪卸状态机（7 阶）
        Regex("外套.*已褪去|褪去外套") to "(jacket removed:1.2), unbuttoned collar, inner shirt only, loosened tie",
        Regex("内衣/半褪|仅保留贴身内搭|半褪内搭") to "(partially undressed:1.2), strap slip, off shoulder, collarbone, bare shoulders, soft light censoring",
        Regex("已褪去衣物|被褥遮挡|被褥、床单褶皱") to "(undressed:1.25), (covered by blanket:1.25), bedsheet drape, bare shoulders, steam, soft backlight silhouette",
        Regex("衣领微微敞开|领口微散") to "open collar, slightly disheveled clothes, messy loose hair",
        Regex("衣衫褶皱微乱|衣衫微乱") to "disheveled clothes, wrinkled shirt, loose collar, messy hair",
        Regex("发丝凌乱微湿|水光喘息") to "messy damp hair, parted lips, heavy breathing, taut fabric folds",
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

    /**
     * 将已经过 `splitInlineNegativeForComfy` 清洗后的正向/负向文本，
     * 按底模家族注入英文 Danbooru 质量起手式、导演语义 Tag 与英文负向防崩词。
     * 若无法识别为 SDXL/Pony/Illustrious 动画微调家族，则保持原文本不变。
     */
    fun enhanceForModelFamily(
        modelName: String,
        cleanPositive: String,
        cleanNegative: String,
        structuredPositiveTags: List<String> = emptyList(),
        structuredNegativeTags: List<String> = emptyList()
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
        val alreadyHasQuality = cleanPositive.contains("masterpiece", ignoreCase = true) ||
            cleanPositive.contains("score_9", ignoreCase = true)
        val enhancedPositive = buildList {
            if (!alreadyHasQuality && family.qualityPrefix.isNotBlank()) add(family.qualityPrefix)
            if (matchedPosTags.isNotEmpty()) add(matchedPosTags.joinToString(", "))
            if (cleanPositive.isNotBlank()) add(cleanPositive.trim())
        }.joinToString(", ")

        val matchedNegTags = linkedSetOf<String>()
        for (raw in structuredNegativeTags) {
            raw.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }.forEach(matchedNegTags::add)
        }
        val negLookupSource = buildList {
            if (cleanNegative.isNotBlank()) add(cleanNegative)
            if (structuredNegativeTags.isNotEmpty()) add(structuredNegativeTags.joinToString(", "))
        }.joinToString(", ")
        for ((regex, tags) in NEGATIVE_CN_TO_EN) {
            if (regex.containsMatchIn(negLookupSource)) {
                tags.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach(matchedNegTags::add)
            }
        }
        val mergedNegative = buildList {
            if (family.defaultNegativeTags.isNotBlank()) add(family.defaultNegativeTags)
            if (matchedNegTags.isNotEmpty()) add(matchedNegTags.joinToString(", "))
            if (cleanNegative.isNotBlank()) add(cleanNegative.trim())
        }.flatMap { it.split(",", "，", ";", "；") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .joinToString(", ")

        return enhancedPositive to mergedNegative
    }
}
