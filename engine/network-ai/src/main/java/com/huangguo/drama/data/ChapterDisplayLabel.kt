package com.huangguo.drama.data

private val chapterPrefix = Regex("""^第\s*[0-9０-９零〇一二三四五六七八九十百千万两]+\s*[章集]\s*[:：·]?\s*""")

fun chapterDisplayLabel(number: Int, title: String): String {
    val name = title.trim().replaceFirst(chapterPrefix, "")
    return "第${number}章 $name".trimEnd()
}
