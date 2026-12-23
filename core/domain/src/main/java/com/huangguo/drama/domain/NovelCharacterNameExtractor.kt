package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterNameMatcher

/** Local Story Bible candidates. Offsets always refer to the unmodified source. */
object NovelCharacterNameExtractor {
    data class Mention(val name: String, val start: Int)

    private const val CJK = "\\u3400-\\u4dbf\\u4e00-\\u9fff"
    private const val NAME = "([$CJK]{1,5}[·・][$CJK]{1,6}|[$CJK]{2,4}?|[A-Z][a-z]{1,15})"
    // Never slide a window backwards from 说/问/答 into the middle of an unrelated clause.
    private const val START = "(?:^|[\\s，,。！？!?；;：:、…“”「」『』\"])(?:只见得?|这时|此时|此刻|随后|然后|接着|突然|忽然|终于|不远处的?|人群中的?)?"
    private const val ADVERB = "(?:低声|轻声|沉声|怒声|冷声|大声|小声|淡淡|平静|哽咽|颤声|朗声|含笑|缓缓|笑着|哭着|冷冷|轻轻|继续|开口)(?:地)?"
    private const val SPEECH = "(?:说道|问道|答道|回道|喊道|喝道|怒道|叹道|开口道|冷笑道|笑道|喃喃道|自语道|嘱咐道|叫道|回答道?|反问道?|追问道?|质问|回应|回复|说|问|答|道|喊|叫|开口)"
    private const val ACTION = "(?:冷笑|抬头|低头|抬起|转身|转过身|回头|皱眉|沉默|点头|摇头|顿了顿|停顿|犹豫|叹气|叹息|看向|看着|望向|望着|站起身|起身|坐下|走进|走出|走到|站在|坐在|推开|伸手|拿起|放下|睁开|闭上|深吸|愣了|笑了|笑着|哭了|听到|听见|看见|看到|想起|忍不住)"
    private const val END = "(?=\\s|[，,。！？!?；;：:、…“”「」『』\"]|$)"
    private val speaker = Regex("$START$NAME[ \\t]*(?:$ACTION)?(?:$ADVERB)?$SPEECH$END")
    private val caption = Regex("$START$NAME[ \\t]*[：:]\\s*[「“『\"]")
    private val actionSpeaker = Regex(
        "$START$NAME$ACTION[^。！？!?；;：:\\n“”「」『』\"]{0,36}?[，,]\\s*(?:$ADVERB)?$SPEECH$END"
    )
    private val introduction = Regex("(?:我叫|他叫|她叫|名叫|名为|名字叫|名字是|姓名[：:]|自称)\\s*[「“『\"]?$NAME$END")
    private val subject = Regex("$START$NAME(?:$ACTION|的(?:目光|眼神|表情|脸|手|声音|视线|嘴角|身影|心里)|说完|说着|问起|回答了)")
    private val addressed = Regex("[「“『\"]\\s*$NAME(?=[，,！!？?…])")
    private val objectName = Regex("(?:看着|看向|望着|望向|看见|叫住|喊住|跟着|遇见|盯着|找到|想起)$NAME$END")
    private val nameShape = Regex(NAME)
    private val description = Regex("[（(][^（）()]*[）)]")
    private val genericCandidates = setOf(
        "自己", "他们", "她们", "我们", "你们", "大家", "众人", "人们", "有人", "无人", "对方",
        "声音", "目光", "脸色", "嘴角", "眉头", "眼神", "脚步", "身影", "话音", "空气", "女子",
        "男子", "男人", "女人", "少年", "少女", "老人", "老者", "旁人", "路人", "来人", "所有人",
        "黑衣人", "白衣人", "神秘人", "蒙面人", "守卫", "侍卫", "护卫", "士兵", "管家", "随从", "丫鬟",
        "大汉", "壮汉", "老汉", "老头", "老妇", "青年", "中年", "小孩", "孩子", "婴儿", "女孩", "男孩",
        "店主", "掌柜", "老板", "伙计", "小二", "路人甲", "路人乙", "群众", "宾客", "弟子", "长老",
        "时候", "突然", "忽然", "随后", "接着", "然而", "但是", "不过", "只是", "已经", "没有",
        "不是", "这个", "那个", "这里", "那里", "此时", "此刻", "片刻", "半晌", "良久", "终于",
        "竟然", "果然", "仿佛", "似乎", "开始", "继续", "连忙", "急忙", "缓缓", "轻轻", "深深",
        "静静", "默默", "心中", "心里", "眼前", "面前", "四周", "周围", "里面", "外面", "门口",
        "窗外", "屋里", "大厅", "房间", "一声", "一句", "一下", "一边", "一面", "一时", "所有",
        "一切", "什么", "怎么", "为何", "因为", "所以", "虽然", "如果", "若是", "却是", "倒是",
        "主角", "配角", "旁白", "原文", "小说", "本章", "作者", "读者", "画外音", "第一章",
        "之前", "之后", "以前", "以后", "刚才", "今天", "明天", "昨天", "现在", "这时", "那时",
        "没错", "当然", "等等", "谢谢", "抱歉", "再见", "妈妈", "爸爸", "哥哥", "姐姐", "先生", "小姐",
        "服务员", "司机", "医生", "护士", "老师", "警官", "警察", "同学", "同事", "朋友", "客人",
        "未提及", "起来", "事情", "比如", "只能", "只好", "想要", "觉得", "以为", "发现", "好像",
        "其实", "果然", "依然", "还是", "而且", "并且", "甚至", "究竟", "到底", "也许", "或许",
        "大约", "几乎", "本来", "原来", "于是", "因此", "否则", "除非", "哪怕", "即使", "虽然"
    )
    private val narrative = Regex(
        "(?:[我你他她它们的了着吗呢吧么]|^[把被将从跟让对在又再就也还却正很不没这那]|[会要又还就地得]$|" +
            "单膝|双膝|跪地|跪坐|并坐|并排|围坐|站起|铺的|边缘|角落|周围|附近|一旁|面前|身后|头顶|脚下|门外|窗前|雨中|风中|夜色|月光|灯火|神色|表情|动作|镜头|画面|场景|" +
            "笑容|试图|尝试|继续|闻言|见状|闻声|听罢|说罢|话落|话音|随即|接着|然后|一边|不禁|不由|" +
            "客厅|卧室|书房|厨房|阳台|走廊|长廊|庭院|街道|巷口|码头|车站|医院|病房|教室|办公室|会议室|宴会厅|大厅|天台|密室|" +
            "目光|眼神|脸色|嘴角|眉头|身影|脚步|声音|语气|情绪|空气|雨水|暴雨|黑衣|白衣|蒙面|神秘|$ACTION|$ADVERB)"
    )

    private val asciiBoundary = Regex("^[A-Z][a-z]{1,15}$")
    private val genericEnglishWords = setOf(
        "The", "This", "That", "There", "Here", "Then", "When", "What", "Where", "Which",
        "Who", "Why", "How", "He", "She", "They", "We", "You", "It", "His", "Her", "Their",
        "Our", "Your", "But", "And", "For", "Not", "Just", "Now", "After", "Before", "Suddenly"
    )

    fun isNarrativeFragment(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || clean in genericCandidates || clean in genericEnglishWords) return true
        if (clean.length > 16) return true
        if (narrative.containsMatchIn(clean)) return true
        return false
    }

    private fun isValidCandidateAt(text: String, name: String, start: Int): Boolean {
        if (isNarrativeFragment(name)) return false
        val end = start + name.length
        if (asciiBoundary.matches(name)) {
            if (start > 0 && CharacterNameMatcher.isLatinOrWordChar(text[start - 1])) return false
            if (end < text.length && CharacterNameMatcher.isLatinOrWordChar(text[end])) return false
        }
        return true
    }

    fun findMentions(novelText: String): List<Mention> {
        if (novelText.isBlank()) return emptyList()
        val confirmed = mutableSetOf<String>()
        val subjects = mutableSetOf<String>()
        val mentions = linkedSetOf<Mention>()
        val speakerOffsets = mutableSetOf<Int>()
        fun collect(pattern: Regex, evidence: MutableSet<String>? = null) {
            for (match in pattern.findAll(novelText)) {
                val group = match.groups[1] ?: continue
                // “林青说道：” is a speech clause even if the subject (e.g. “之前”) is rejected.
                if (pattern === speaker) speakerOffsets += group.range.first
                if (pattern === caption && group.range.first in speakerOffsets) continue
                if (!isValidCandidateAt(novelText, group.value, group.range.first)) continue
                evidence?.add(group.value)
                mentions += Mention(group.value, group.range.first)
            }
        }
        collect(speaker, confirmed)
        collect(caption, confirmed)
        collect(actionSpeaker, confirmed)
        collect(introduction, confirmed)
        // An isolated action or a greeting alone is too weak. Require a second, distinct
        // occurrence of the same name and at least one human subject in the narration.
        collect(subject, subjects)
        collect(addressed)
        collect(objectName)
        val counts = mentions.groupingBy { it.name }.eachCount()
        return mentions.filter { it.name in confirmed || (it.name in subjects && counts.getValue(it.name) >= 2) }
            .sortedBy { it.start }
    }

    fun findNames(novelText: String): List<String> = findMentions(novelText).map { it.name }.distinct()

    fun rankedNames(novelText: String): List<String> = findMentions(novelText)
        .groupingBy { it.name }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    /** Supplement local evidence only with explicitly listed names present in the source. */
    fun namesFromSummary(summary: String, novelText: String): List<String> {
        val people = summary.substringAfter("【核心人物】", "").substringBefore('【').take(1500)
            .replace(description, "")
        return people.split('、', '；', ';', '，', ',', '\n').mapNotNull { entry ->
            val name = entry.substringBefore('：').trim().removeSuffix("。")
            name.takeIf {
                nameShape.matches(it) &&
                    !isNarrativeFragment(it) &&
                    CharacterNameMatcher.containsBoundarySafe(novelText, it, ignoreCase = false)
            }
        }.distinct()
    }
}
