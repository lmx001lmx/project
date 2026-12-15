package com.huangguo.drama.domain

/**
 * Conservative character-name discovery for local Story Bible extraction.
 *
 * A name is emitted only when the original text contains explicit speech attribution.
 * Actions, poses, scenery and narrative fragments are never sufficient evidence by themselves.
 */
object NovelCharacterNameExtractor {
    data class Mention(val name: String, val start: Int)

    private const val CJK = "\\u3400-\\u4dbf\\u4e00-\\u9fff"
    private const val NAME = "([$CJK]{2,4}?)"
    private const val SPEECH =
        "(?:说道|问道|答道|回道|喊道|喝道|怒道|叹道|低声道|轻声道|沉声道|开口道|开口说|冷笑道|笑道|喃喃道|自语道|嘱咐道|叫道|质问|回应|回复|说[：:]|问[：:]|道[：:]|说道|说|问道|问|答道|答)"
    private const val SPEECH_ADVERB =
        "(?:低声|轻声|沉声|怒声|冷声|大声|小声|淡淡|平静|哽咽|颤声|朗声|含笑|缓缓)"
    private const val ACTION =
        "(?:冷笑|笑道|抬头|转身|皱眉|沉默|点头|摇头|顿了顿|停顿|犹豫|叹气|叹息|看向|看着|望向|站起身|起身|坐下)"
    private val directSpeech = Regex("$NAME$SPEECH")
    private val adverbSpeech = Regex("$NAME$SPEECH_ADVERB(?:$SPEECH|开口)")
    private val directQuote = Regex("$NAME[：:]\\s*[「“『\"]")
    private val actionSpeech = Regex(
        "(?:^|[。！？!?；;\\n])\\s*$NAME(?:$ACTION)[^。！？!?；;\\n]{0,32}?(?:$SPEECH_ADVERB)?(?:$SPEECH|开口)"
    )

    private val leadingNarrativeWords = listOf(
        "只见", "此时", "此刻", "随后", "然后", "接着", "突然", "忽然", "顿时", "终于",
        "只见得", "不远处", "话音落", "说话间", "沉默中", "人群中", "画面中", "小说中"
    )
    private val genericCandidates = setOf(
        "自己", "他们", "她们", "我们", "你们", "大家", "众人", "人们", "有人", "无人", "对方",
        "声音", "目光", "脸色", "嘴角", "眉头", "眼神", "脚步", "身影", "话音", "空气", "女子",
        "男子", "男人", "女人", "少年", "少女", "老人", "老者", "旁人", "路人", "来人", "所有人",
        "时候", "突然", "忽然", "随后", "接着", "然而", "但是", "不过", "只是", "已经", "没有",
        "不是", "这个", "那个", "这里", "那里", "此时", "此刻", "片刻", "半晌", "良久", "终于",
        "竟然", "果然", "仿佛", "似乎", "开始", "继续", "连忙", "急忙", "缓缓", "轻轻", "深深",
        "静静", "默默", "心中", "心里", "眼前", "面前", "四周", "周围", "里面", "外面", "门口",
        "窗外", "屋里", "大厅", "房间", "一声", "一句", "一下", "一边", "一面", "一时", "所有",
        "一切", "什么", "怎么", "为何", "因为", "所以", "虽然", "如果", "若是", "却是", "倒是",
        "主角", "配角", "旁白", "原文", "小说", "本章", "作者", "读者", "画外音", "第一章"
    )
    private val actionOrScenePattern = Regex(
        "(?:单膝|双膝|跪地|跪坐|并坐|并排|围坐|坐下|起身|站起|转身|回头|抬头|低头|皱眉|沉默|冷笑|笑道|看着|望向|推开|走进|走出|点头|摇头|喊道|喝道|铺的|边缘|角落|周围|附近|一旁|面前|身后|头顶|脚下|门外|窗前|雨中|风中|夜色|月光|灯火|神色|表情|动作|镜头|画面|场景)"
    )
    private val discoursePattern = Regex(
        "(?:说道|问道|答道|回道|喊道|喝道|怒道|叹道|开口|低声|轻声|沉声|闻言|见状|闻声|听罢|说罢|话落|话音|随即|接着|然后|一边|不禁|不由)"
    )

    fun findMentions(novelText: String): List<Mention> {
        if (novelText.isBlank()) return emptyList()
        return sequenceOf(directSpeech, adverbSpeech, directQuote, actionSpeech)
            .flatMap { pattern ->
                pattern.findAll(novelText).mapNotNull { match ->
                    val raw = match.groupValues[1]
                    val nameRange = match.groups[1]?.range ?: return@mapNotNull null
                    val candidate = normalizeCandidate(raw) ?: return@mapNotNull null
                    Mention(candidate, nameRange.first + raw.indexOf(candidate).coerceAtLeast(0))
                }
            }
            .distinctBy { it.start to it.name }
            .sortedBy { it.start }
            .toList()
    }

    fun findNames(novelText: String): List<String> = findMentions(novelText).map { it.name }.distinct()

    private fun normalizeCandidate(raw: String): String? {
        var candidate = raw.trim()
        var changed = true
        while (changed) {
            changed = false
            leadingNarrativeWords.firstOrNull {
                candidate.startsWith(it) && candidate.length > it.length + 1
            }?.let {
                candidate = candidate.removePrefix(it)
                changed = true
            }
        }
        if (candidate.length !in 2..4 || candidate in genericCandidates) return null
        if (actionOrScenePattern.containsMatchIn(candidate) || discoursePattern.containsMatchIn(candidate)) return null
        if (candidate.all { it.isDigit() } || candidate.any { it in "\r\n\t，。！？；：、“”「」『』" }) return null
        return candidate
    }
}
