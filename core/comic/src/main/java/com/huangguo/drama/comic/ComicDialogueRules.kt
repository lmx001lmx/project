package com.huangguo.drama.comic

import java.util.Locale

/** Shared quotation, speaker and normalization rules for adaptation and repair. */
internal object ComicDialogueRules {
    val dialogueRegex = Regex(
        pattern = """([“「『"])((?:(?<=“)[^”]+(?=”)|(?<=「)[^」]+(?=」)|(?<=『)[^』]+(?=』)|(?<=")[^"]+(?=")))([”」』"])"""
    )

    private const val SPEECH_CUE = "(?:也|又|抬起头|抬头|冷声|低声|沉声|轻声|大声|怒声|笑着|冷笑|咬牙|呢喃|暗自|心里|内心)?(?:说道|问道|喊道|怒吼道|咆哮道|喝道|叹道|笑道|低语道|心想|暗想|默念|回应|补充|回答|说|道|问|喊|吼|叫)"
    private val explicitSpeaker = Regex(
        """(?:^|[\s，。！？、；”」』"])([\u4e00-\u9fa5A-Za-z0-9]{0,8}?)(?:$SPEECH_CUE|\s+(?:shouted|yelled|whispered|asked|said|thought)|(?=[：:]))\s*[：:,，]?\s*$""",
        RegexOption.IGNORE_CASE
    )

    fun namedSpeaker(prefix: String) = explicitSpeaker.find(prefix)?.groupValues?.get(1)
        ?.takeUnless { it in setOf("他", "她", "它", "我", "你", "他们", "她们", "这", "那", "随后", "忽然", "突然") }.orEmpty()

    val stripRegex = Regex("""[\s\p{P}，。！？、；：“”‘’「」『』（）【】《》…—·~～]""")
    fun normalize(text: String): String = text.lowercase(Locale.ROOT).replace(stripRegex, "")
}
