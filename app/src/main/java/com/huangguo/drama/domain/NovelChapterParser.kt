package com.huangguo.drama.domain

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

data class ParsedNovelChapter(
    val chapterNumber: Int,
    val title: String,
    val content: String,
    val wordCount: Int
)

data class ParsedNovelBook(
    val bookTitle: String,
    val totalWordCount: Int,
    val chapters: List<ParsedNovelChapter>
)

typealias ParsedNovelResult = ParsedNovelBook

object NovelChapterParser {

    const val DEFAULT_AUTO_SPLIT_TARGET_CHARS = 3_000
    const val DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS = 80
    private const val MAX_DOCX_XML_BYTES = 32 * 1024 * 1024

    private val GB18030_CHARSET: Charset = Charset.forName("GB18030")

    // Matches volume/book prefix + Chinese chapter marker with separator/end-of-line
    // e.g. "第1章", "第一百二十三章 雨夜", "第1回", "卷一 第一章 初入江湖", "第一卷 第3节"
    private val CN_CHAPTER_WITH_SEP_REGEX = Regex(
        """^(?:(?:第\s*[零一二三四五六七八九十百千万两〇\d]+\s*[卷部篇册]|[上中下]卷|卷\s*[零一二三四五六七八九十百千万两〇\d]+)\s+)?第\s*[零一二三四五六七八九十百千万两〇\d]+\s*[章节回集话幕](?:$|[\s:：·\-—、.．].*)$"""
    )

    // Matches Chinese chapter marker directly followed by short title without whitespace
    // e.g. "第一章风起云涌", "第12章决战"
    private val CN_CHAPTER_COMPACT_REGEX = Regex(
        """^(?:(?:第\s*[零一二三四五六七八九十百千万两〇\d]+\s*[卷部篇册]|[上中下]卷|卷\s*[零一二三四五六七八九十百千万两〇\d]+)\s+)?第\s*[零一二三四五六七八九十百千万两〇\d]+\s*[章节回集话幕][^\s:：·\-—、.．].*$"""
    )

    // Matches standalone special Chinese sections: 楔子, 序章, 引子, 尾声, 番外等
    private val CN_SPECIAL_SECTION_REGEX = Regex(
        """^(?:楔子|序章|序幕|序言|引子|尾声|终章|后记|番外[零一二三四五六七八九十百千万两〇\d]*)(?:$|[\s:：·\-—、.．].*)$"""
    )

    // Matches English chapter headings: "Chapter 1", "CHAPTER XII - Dawn", "Book 1 Chapter 2", "Prologue"
    private val EN_CHAPTER_REGEX = Regex(
        """^(?:(?:Book|Part|Volume|Vol\.?)\s+(?:[IVXLCDM]+|\d+)\s+)?(?:(?:Chapter|Episode)\s+(?:[IVXLCDM]+|\d+)|Prologue|Epilogue|Interlude)(?:$|[\s:：·\-—.．].*)$""",
        RegexOption.IGNORE_CASE
    )

    private val BOOK_TITLE_BRACKET_REGEX = Regex("""^《([^《》]{1,40})》$""")
    private val BOOK_TITLE_LABEL_REGEX = Regex("""^(?:书名|作品|小说名)\s*[:：]\s*(.{1,40})$""")

    // Web-novel non-story noise patterns
    private val NOISE_STANDALONE_END_MARKER_REGEX = Regex(
        """^[\s\-—~～=*·•(（【\[]*(?:本章完|本节完|本卷完|未完待续|待续|全文完|完本感言)[。！!~～.\s\-—=*·•)）】\]]*$"""
    )
    private val NOISE_AUTHOR_PREFIX_REGEX = Regex(
        """^[\s(（【\[]*(?:P\.?S\.?\s*[:：]|作者的话|作者有话说|作家的话|作者寄语|作者题外话|题外话\s*[:：]|小剧场\s*[:：]|感谢.{0,20}(?:打赏|月票|推荐票|订阅|盟主))""",
        RegexOption.IGNORE_CASE
    )
    private val NOISE_PROMO_KEYWORD_REGEX = Regex(
        """(?:求月票|求推荐票|求打赏|求订阅|求首订|求全订|求自动订阅|求收藏|求追读|求鲜花|求评价票|投月票|投推荐票|点个收藏|加入书架|催更|加更规则)"""
    )
    private val NOISE_SITE_WATERMARK_REGEX = Regex(
        """(?:手机阅读请访问|更新最快|最新章节请访问|请记住本书首发域名|天才一秒记住|一秒记住|无弹窗|手机用户请浏览|阅读体验更佳|高速文字手打|笔趣阁|起点中文网|纵横中文网|晋江文学城|免费全文阅读|https?://|www\.[a-zA-Z0-9\-]+\.[a-zA-Z]{2,})""",
        RegexOption.IGNORE_CASE
    )

    private val SCRIPT_TAG_REGEX = Regex("""<script\b[^>]*>[\s\S]*?</script>""", RegexOption.IGNORE_CASE)
    private val STYLE_TAG_REGEX = Regex("""<style\b[^>]*>[\s\S]*?</style>""", RegexOption.IGNORE_CASE)
    private val HTML_TITLE_TAG_REGEX = Regex("""<title\b[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
    private val HTML_HEADING_TAG_REGEX = Regex("""<h[1-3]\b[^>]*>([\s\S]*?)</h[1-3]>""", RegexOption.IGNORE_CASE)
    private val HTML_BLOCK_BREAK_REGEX = Regex(
        """</?(?:p|div|section|article|blockquote|li|tr|h[1-6]|br|hr)\b[^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val HTML_ANY_TAG_REGEX = Regex("""<[^>]+>""")
    private val NUMERIC_DEC_ENTITY_REGEX = Regex("""&#(\d+);""")
    private val NUMERIC_HEX_ENTITY_REGEX = Regex("""&#[xX]([0-9a-fA-F]+);""")
    private val DOCX_FORBIDDEN_XML_DECL_REGEX = Regex(
        """<!(?:DOCTYPE|ENTITY)\b""",
        RegexOption.IGNORE_CASE
    )
    private val MD_CHAPTER_HEADING_REGEX = Regex("""^\s*(#{1,2})\s+(.+?)\s*#*\s*$""")
    private val MD_ANY_HEADING_PREFIX_REGEX = Regex("""^\s*#{1,6}\s+""")
    private val MD_FENCE_LINE_REGEX = Regex("""^\s*(?:```|~~~).*$""")
    private val MD_HR_LINE_REGEX = Regex("""^\s*(?:[-*_]\s*){3,}$""")
    private val MD_BLOCKQUOTE_PREFIX_REGEX = Regex("""^\s*(?:>\s*)+""")
    private val MD_UNORDERED_LIST_PREFIX_REGEX = Regex("""^\s*[-*+]\s+""")
    private val MD_ORDERED_LIST_PREFIX_REGEX = Regex("""^\s*\d+[.)]\s+""")
    private val MD_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\([^)]*\)""")
    private val MD_LINK_REGEX = Regex("""\[([^\]]+)\]\([^)]*\)""")
    private val MD_INLINE_CODE_REGEX = Regex("""`+([^`]*)`+""")
    private val MD_BOLD_ITALIC_STAR_REGEX = Regex("""\*\*\*([^*]+)\*\*\*""")
    private val MD_BOLD_STAR_REGEX = Regex("""\*\*([^*]+)\*\*""")
    private val MD_BOLD_UNDER_REGEX = Regex("""__([^_]+)__""")
    private val MD_STRIKE_REGEX = Regex("""~~([^~]+)~~""")
    private val MD_ITALIC_STAR_REGEX = Regex("""\*([^*\n]+)\*""")

    fun cleanNovelNoise(raw: String): String {
        val normalized = normalizeLineEndings(raw)
        if (normalized.isBlank()) return ""

        val cleanedLines = mutableListOf<String>()
        var consecutiveBlankCount = 0

        for (line in normalized.split('\n')) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                if (cleanedLines.isNotEmpty() && consecutiveBlankCount == 0) {
                    cleanedLines.add("")
                }
                consecutiveBlankCount++
                continue
            }
            if (isWebNovelNoiseLine(trimmed)) {
                continue
            }
            cleanedLines.add(line)
            consecutiveBlankCount = 0
        }

        return trimBlankEdgeLines(cleanedLines)
    }

    fun parseRawText(
        rawText: String,
        fallbackTitle: String = "未命名小说",
        cleanWebNovelNoise: Boolean = true,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
    ): ParsedNovelBook {
        val defaultTitle = fallbackTitle.trim().ifBlank { "未命名小说" }
        val prepared = if (cleanWebNovelNoise) cleanNovelNoise(rawText) else normalizeLineEndings(rawText)
        if (prepared.isBlank()) {
            return ParsedNovelBook(
                bookTitle = defaultTitle,
                totalWordCount = 0,
                chapters = emptyList()
            )
        }

        val lines = prepared.split('\n')
        val headingIndices = mutableListOf<Int>()
        for (idx in lines.indices) {
            if (isChapterHeading(lines[idx])) {
                headingIndices.add(idx)
            }
        }

        var resolvedBookTitle = defaultTitle
        val chapters = mutableListOf<ParsedNovelChapter>()

        if (headingIndices.isNotEmpty()) {
            val firstHeadingIdx = headingIndices.first()
            if (firstHeadingIdx > 0) {
                val preambleLines = lines.subList(0, firstHeadingIdx)
                val extractedTitle = extractTitleFromPreamble(preambleLines)
                if (resolvedBookTitle == "未命名小说" && !extractedTitle.isNullOrBlank()) {
                    resolvedBookTitle = extractedTitle
                }
                val preambleBody = trimBlankEdgeLines(preambleLines)
                if (shouldKeepPreambleAsChapter(preambleBody, extractedTitle)) {
                    val wc = countWordChars(preambleBody)
                    if (wc > 0) {
                        chapters.add(
                            ParsedNovelChapter(
                                chapterNumber = 1,
                                title = "序章",
                                content = preambleBody,
                                wordCount = wc
                            )
                        )
                    }
                }
            }

            for (i in headingIndices.indices) {
                val startIdx = headingIndices[i]
                val endIdx = if (i + 1 < headingIndices.size) headingIndices[i + 1] else lines.size
                val heading = lines[startIdx].trim()
                val bodyLines = if (startIdx + 1 < endIdx) lines.subList(startIdx + 1, endIdx) else emptyList()
                val body = trimBlankEdgeLines(bodyLines)
                if (body.isBlank()) continue
                val wc = countWordChars(body)
                chapters.add(
                    ParsedNovelChapter(
                        chapterNumber = chapters.size + 1,
                        title = heading,
                        content = body,
                        wordCount = wc
                    )
                )
            }
        }

        // If no valid chapters were extracted via headings, auto-split at ~3,000-char natural paragraph boundaries
        if (chapters.isEmpty()) {
            val cleanedFullText = trimBlankEdgeLines(lines)
            val splitParts = splitByParagraphBoundary(cleanedFullText, DEFAULT_AUTO_SPLIT_TARGET_CHARS)
            splitParts.forEachIndexed { idx, part ->
                val wc = countWordChars(part)
                if (wc > 0) {
                    chapters.add(
                        ParsedNovelChapter(
                            chapterNumber = idx + 1,
                            title = "第${idx + 1}章",
                            content = part,
                            wordCount = wc
                        )
                    )
                }
            }
        }

        val finalChapters = mergeTinyChapters(chapters, mergeTinyChaptersUnderChars)
        return ParsedNovelBook(
            bookTitle = resolvedBookTitle,
            totalWordCount = finalChapters.sumOf { it.wordCount },
            chapters = finalChapters
        )
    }

    fun parsePlainText(
        rawText: String,
        fallbackTitle: String = "未命名小说",
        cleanWebNovelNoise: Boolean = true,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
    ): ParsedNovelBook = parseRawText(
        rawText = rawText,
        fallbackTitle = fallbackTitle,
        cleanWebNovelNoise = cleanWebNovelNoise,
        mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
    )

    fun parseEpub(
        file: File,
        fallbackTitle: String = file.nameWithoutExtension.trim().ifBlank { "未命名小说" },
        cleanWebNovelNoise: Boolean = true,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
    ): ParsedNovelBook = parseEpubFile(
        file = file,
        fallbackTitle = fallbackTitle,
        cleanWebNovelNoise = cleanWebNovelNoise,
        mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
    )

    fun parseDocx(
        inputStream: InputStream,
        defaultTitle: String = "未命名小说",
        cleanNoise: Boolean = true,
        mergeTinyChaptersUnderChars: Int = 0
    ): ParsedNovelResult {
        var documentXmlBytes: ByteArray? = null

        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val rawName = entry.name.orEmpty()
                val safePath = normalizeSafeZipPath(rawName)
                    ?: throw IllegalArgumentException("不安全的 DOCX 压缩路径: $rawName")

                if (!entry.isDirectory && safePath.equals("word/document.xml", ignoreCase = true)) {
                    documentXmlBytes = readBoundedZipEntryBytes(zis, MAX_DOCX_XML_BYTES)
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val xmlBytes = documentXmlBytes
            ?: throw IllegalArgumentException("无效的 DOCX 文件：缺少 word/document.xml")

        val plainText = extractPlainTextFromDocxXml(xmlBytes)
        return parseRawText(
            rawText = plainText,
            fallbackTitle = defaultTitle,
            cleanWebNovelNoise = cleanNoise,
            mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
        )
    }

    fun parseMarkdown(
        rawText: String,
        defaultTitle: String = "未命名小说",
        cleanNoise: Boolean = true,
        mergeTinyChaptersUnderChars: Int = 0
    ): ParsedNovelResult {
        val resolvedDefaultTitle = defaultTitle.trim().ifBlank { "未命名小说" }
        val normalized = normalizeLineEndings(rawText)
        if (normalized.isBlank()) {
            return ParsedNovelBook(
                bookTitle = resolvedDefaultTitle,
                totalWordCount = 0,
                chapters = emptyList()
            )
        }

        val rawLines = normalized.split('\n')
        val headings = mutableListOf<Triple<Int, Int, String>>() // (lineIndex, level, cleanedTitle)
        var inCodeFence = false
        for (idx in rawLines.indices) {
            val line = rawLines[idx]
            if (MD_FENCE_LINE_REGEX.matches(line)) {
                inCodeFence = !inCodeFence
                continue
            }
            if (inCodeFence) continue
            val match = MD_CHAPTER_HEADING_REGEX.matchEntire(line)
            if (match != null) {
                val level = match.groupValues[1].length
                val titleText = cleanMarkdownInline(match.groupValues[2]).trim()
                if (titleText.isNotEmpty()) {
                    headings.add(Triple(idx, level, titleText))
                }
            }
        }

        if (headings.isEmpty()) {
            val cleanedPlain = cleanMarkdownLines(rawLines)
            return parseRawText(
                rawText = cleanedPlain,
                fallbackTitle = resolvedDefaultTitle,
                cleanWebNovelNoise = cleanNoise,
                mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
            )
        }

        var resolvedBookTitle = resolvedDefaultTitle
        var chapterStartHeadingIdx = 0

        val firstHeading = headings.first()
        val hasLevel2Headings = headings.any { it.second == 2 }
        if (firstHeading.second == 1 && hasLevel2Headings && headings.size >= 2) {
            val betweenLines = if (firstHeading.first + 1 < headings[1].first) {
                rawLines.subList(firstHeading.first + 1, headings[1].first)
            } else {
                emptyList()
            }
            val cleanedBetween = cleanMarkdownLines(betweenLines)
            val betweenWordCount = countWordChars(cleanedBetween)
            if (betweenWordCount == 0 || !shouldKeepPreambleAsChapter(cleanedBetween, firstHeading.third)) {
                if (resolvedBookTitle == "未命名小说") {
                    resolvedBookTitle = firstHeading.third
                }
                chapterStartHeadingIdx = 1
            }
        }

        val activeHeadings = headings.subList(chapterStartHeadingIdx, headings.size)
        val chapters = mutableListOf<ParsedNovelChapter>()

        if (chapterStartHeadingIdx == 0 && activeHeadings.first().first > 0) {
            val preambleRaw = rawLines.subList(0, activeHeadings.first().first)
            val preambleCleaned = cleanMarkdownLines(preambleRaw)
            val preamblePrepared = if (cleanNoise) cleanNovelNoise(preambleCleaned) else preambleCleaned
            val preambleLines = preamblePrepared.split('\n')
            val extractedTitle = extractTitleFromPreamble(preambleLines)
            if (resolvedBookTitle == "未命名小说" && !extractedTitle.isNullOrBlank()) {
                resolvedBookTitle = extractedTitle
            }
            if (shouldKeepPreambleAsChapter(preamblePrepared, extractedTitle)) {
                val wc = countWordChars(preamblePrepared)
                if (wc > 0) {
                    chapters.add(
                        ParsedNovelChapter(
                            chapterNumber = 1,
                            title = "序章",
                            content = preamblePrepared,
                            wordCount = wc
                        )
                    )
                }
            }
        }

        for (i in activeHeadings.indices) {
            val (startLineIdx, _, headingTitle) = activeHeadings[i]
            val endLineIdx = if (i + 1 < activeHeadings.size) activeHeadings[i + 1].first else rawLines.size
            val bodyRawLines = if (startLineIdx + 1 < endLineIdx) {
                rawLines.subList(startLineIdx + 1, endLineIdx)
            } else {
                emptyList()
            }
            val cleanedBody = cleanMarkdownLines(bodyRawLines)
            val preparedBody = if (cleanNoise) cleanNovelNoise(cleanedBody) else cleanedBody
            if (preparedBody.isBlank()) continue
            val wc = countWordChars(preparedBody)
            if (wc > 0) {
                chapters.add(
                    ParsedNovelChapter(
                        chapterNumber = chapters.size + 1,
                        title = headingTitle,
                        content = preparedBody,
                        wordCount = wc
                    )
                )
            }
        }

        if (chapters.isEmpty()) {
            val cleanedAll = cleanMarkdownLines(rawLines)
            return parseRawText(
                rawText = cleanedAll,
                fallbackTitle = resolvedBookTitle,
                cleanWebNovelNoise = cleanNoise,
                mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
            )
        }

        val finalChapters = mergeTinyChapters(chapters, mergeTinyChaptersUnderChars)
        return ParsedNovelBook(
            bookTitle = resolvedBookTitle,
            totalWordCount = finalChapters.sumOf { it.wordCount },
            chapters = finalChapters
        )
    }

    fun parseFile(
        file: File,
        cleanWebNovelNoise: Boolean = true,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
    ): ParsedNovelBook {
        require(file.exists() && file.isFile) { "小说文件不存在或不可读: ${file.absolutePath}" }
        val fallbackTitle = file.nameWithoutExtension.trim().ifBlank { "未命名小说" }
        return when {
            file.extension.equals("epub", ignoreCase = true) -> {
                parseEpubFile(
                    file = file,
                    fallbackTitle = fallbackTitle,
                    cleanWebNovelNoise = cleanWebNovelNoise,
                    mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                )
            }
            file.extension.equals("docx", ignoreCase = true) -> {
                file.inputStream().use { input ->
                    parseDocx(
                        inputStream = input,
                        defaultTitle = fallbackTitle,
                        cleanNoise = cleanWebNovelNoise,
                        mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                    )
                }
            }
            file.extension.equals("md", ignoreCase = true) ||
                file.extension.equals("markdown", ignoreCase = true) -> {
                val bytes = file.readBytes()
                val text = decodeTextBytes(bytes)
                parseMarkdown(
                    rawText = text,
                    defaultTitle = fallbackTitle,
                    cleanNoise = cleanWebNovelNoise,
                    mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                )
            }
            else -> {
                val bytes = file.readBytes()
                val text = decodeTextBytes(bytes)
                parseRawText(
                    rawText = text,
                    fallbackTitle = fallbackTitle,
                    cleanWebNovelNoise = cleanWebNovelNoise,
                    mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                )
            }
        }
    }

    internal fun decodeTextBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""

        // UTF-8 BOM
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        // UTF-16 LE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        // UTF-16 BE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }

        // Strict UTF-8 validation; fall back to GB18030 (superset of GBK) on any malformed sequence
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, GB18030_CHARSET)
        }
    }

    private fun parseEpubFile(
        file: File,
        fallbackTitle: String,
        cleanWebNovelNoise: Boolean = true,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
    ): ParsedNovelBook {
        ZipFile(file).use { zip ->
            val containerEntry = zip.getEntry("META-INF/container.xml")
                ?: throw IllegalArgumentException("无效的 EPUB 文件：缺少 META-INF/container.xml")
            val containerBytes = zip.getInputStream(containerEntry).use { it.readBytes() }
            val opfRawPath = parseOpfPathFromContainer(containerBytes)
                ?: throw IllegalArgumentException("无效的 EPUB 文件：container.xml 未指定 OPF 路径")
            val opfPath = normalizeSafeZipPath(opfRawPath)
                ?: throw IllegalArgumentException("不安全的 EPUB OPF 路径: $opfRawPath")

            val opfEntry = zip.getEntry(opfPath)
                ?: throw IllegalArgumentException("无效的 EPUB 文件：找不到 OPF 文件 $opfPath")
            val opfBytes = zip.getInputStream(opfEntry).use { it.readBytes() }
            val opfInfo = parseOpfDocument(opfBytes)
            val bookTitle = opfInfo.bookTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle
            val opfDir = opfPath.substringBeforeLast('/', "")

            val rawSections = mutableListOf<Pair<String?, String>>()
            for (idRef in opfInfo.spineIdRefs) {
                val rawHref = opfInfo.manifestHrefById[idRef] ?: continue
                val cleanHref = decodeHrefPath(rawHref.substringBefore('#').substringBefore('?'))
                val combined = if (opfDir.isEmpty()) cleanHref else "$opfDir/$cleanHref"
                val safeEntryPath = normalizeSafeZipPath(combined) ?: continue
                val chapterEntry = zip.getEntry(safeEntryPath) ?: continue
                if (chapterEntry.isDirectory) continue
                val htmlBytes = zip.getInputStream(chapterEntry).use { it.readBytes() }
                val htmlText = decodeTextBytes(htmlBytes)
                val (htmlTitle, plainBody) = extractPlainTextFromHtml(htmlText)
                val cleanedBody = if (cleanWebNovelNoise) cleanNovelNoise(plainBody) else plainBody
                if (cleanedBody.isNotBlank()) {
                    rawSections.add(htmlTitle to cleanedBody)
                }
            }

            if (rawSections.isEmpty()) {
                return ParsedNovelBook(
                    bookTitle = bookTitle,
                    totalWordCount = 0,
                    chapters = emptyList()
                )
            }

            // Single spine section: delegate to parseRawText so internal headings or auto-split apply
            if (rawSections.size == 1) {
                return parseRawText(
                    rawText = rawSections.first().second,
                    fallbackTitle = bookTitle,
                    cleanWebNovelNoise = cleanWebNovelNoise,
                    mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                )
            }

            val chapters = mutableListOf<ParsedNovelChapter>()
            for ((htmlTitle, sectionText) in rawSections) {
                val lines = sectionText.split('\n')
                val headingCount = lines.count { isChapterHeading(it) }
                if (headingCount >= 2) {
                    val subBook = parseRawText(
                        rawText = sectionText,
                        fallbackTitle = bookTitle,
                        cleanWebNovelNoise = false,
                        mergeTinyChaptersUnderChars = 0
                    )
                    subBook.chapters.forEach { sub ->
                        chapters.add(sub.copy(chapterNumber = chapters.size + 1))
                    }
                    continue
                }

                val firstNonBlankIdx = lines.indexOfFirst { it.isNotBlank() }
                if (firstNonBlankIdx < 0) continue
                val firstLine = lines[firstNonBlankIdx].trim()
                val chapterTitle: String
                val chapterBody: String

                if (isChapterHeading(firstLine)) {
                    chapterTitle = firstLine
                    val rest = trimBlankEdgeLines(lines.subList(firstNonBlankIdx + 1, lines.size))
                    chapterBody = rest.ifBlank { firstLine }
                } else if (!htmlTitle.isNullOrBlank()) {
                    chapterTitle = htmlTitle
                    chapterBody = if (firstLine == htmlTitle) {
                        val rest = trimBlankEdgeLines(lines.subList(firstNonBlankIdx + 1, lines.size))
                        rest.ifBlank { sectionText }
                    } else {
                        sectionText
                    }
                } else {
                    chapterTitle = "第${chapters.size + 1}章"
                    chapterBody = sectionText
                }

                val wc = countWordChars(chapterBody)
                if (wc > 0) {
                    chapters.add(
                        ParsedNovelChapter(
                            chapterNumber = chapters.size + 1,
                            title = chapterTitle,
                            content = chapterBody,
                            wordCount = wc
                        )
                    )
                }
            }

            val finalChapters = mergeTinyChapters(chapters, mergeTinyChaptersUnderChars)
            return ParsedNovelBook(
                bookTitle = bookTitle,
                totalWordCount = finalChapters.sumOf { it.wordCount },
                chapters = finalChapters
            )
        }
    }

    private fun isWebNovelNoiseLine(trimmedLine: String): Boolean {
        if (trimmedLine.isEmpty()) return false
        if (isChapterHeading(trimmedLine)) return false
        if (NOISE_STANDALONE_END_MARKER_REGEX.matches(trimmedLine)) return true
        // Preserve quoted character dialogue from accidental filtering
        if (isQuotedDialogueLine(trimmedLine)) return false
        if (NOISE_AUTHOR_PREFIX_REGEX.containsMatchIn(trimmedLine)) return true
        if (NOISE_SITE_WATERMARK_REGEX.containsMatchIn(trimmedLine) && trimmedLine.length <= 160) {
            return true
        }
        if (NOISE_PROMO_KEYWORD_REGEX.containsMatchIn(trimmedLine) && trimmedLine.length <= 100) {
            return true
        }
        return false
    }

    private fun isQuotedDialogueLine(trimmedLine: String): Boolean {
        if (trimmedLine.length < 2) return false
        val first = trimmedLine.first()
        val last = trimmedLine.last()
        return (first == '“' && last == '”') ||
            (first == '「' && last == '」') ||
            (first == '『' && last == '』') ||
            (first == '"' && last == '"')
    }

    private fun mergeTinyChapters(
        chapters: List<ParsedNovelChapter>,
        minChars: Int
    ): List<ParsedNovelChapter> {
        if (minChars <= 0 || chapters.size < 2) return chapters
        // Only merge tiny transition chapters when the book has normal-length chapters,
        // avoiding collapsing short synthetic excerpts.
        if (chapters.none { it.wordCount >= minChars }) return chapters

        val result = mutableListOf<ParsedNovelChapter>()
        val pendingPrefixContents = mutableListOf<String>()

        for (chapter in chapters) {
            if (chapter.wordCount < minChars) {
                val piece = buildString {
                    if (chapter.title.isNotBlank() && !chapter.content.startsWith(chapter.title)) {
                        append(chapter.title).append('\n')
                    }
                    append(chapter.content)
                }.trim()
                if (piece.isNotEmpty()) {
                    pendingPrefixContents.add(piece)
                }
            } else {
                val mergedContent = if (pendingPrefixContents.isNotEmpty()) {
                    (pendingPrefixContents + chapter.content).joinToString("\n\n")
                } else {
                    chapter.content
                }
                pendingPrefixContents.clear()
                result.add(
                    chapter.copy(
                        chapterNumber = result.size + 1,
                        content = mergedContent,
                        wordCount = countWordChars(mergedContent)
                    )
                )
            }
        }

        if (pendingPrefixContents.isNotEmpty() && result.isNotEmpty()) {
            val last = result.removeAt(result.lastIndex)
            val mergedContent = (listOf(last.content) + pendingPrefixContents).joinToString("\n\n")
            result.add(
                last.copy(
                    content = mergedContent,
                    wordCount = countWordChars(mergedContent)
                )
            )
        }

        return result
    }

    private data class OpfPackageInfo(
        val bookTitle: String?,
        val manifestHrefById: Map<String, String>,
        val spineIdRefs: List<String>
    )

    private fun parseOpfPathFromContainer(containerBytes: ByteArray): String? {
        val doc = createSafeDocumentBuilder().parse(ByteArrayInputStream(containerBytes))
        val rootfiles = doc.getElementsByTagName("rootfile")
        for (i in 0 until rootfiles.length) {
            val node = rootfiles.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val fullPath = (node as Element).getAttribute("full-path").trim()
                if (fullPath.isNotEmpty()) return fullPath
            }
        }
        return null
    }

    private fun parseOpfDocument(opfBytes: ByteArray): OpfPackageInfo {
        val doc = createSafeDocumentBuilder().parse(ByteArrayInputStream(opfBytes))
        val title = findFirstElementText(doc.documentElement, "title")

        val manifestMap = LinkedHashMap<String, String>()
        val items = doc.getElementsByTagName("*")
        for (i in 0 until items.length) {
            val el = items.item(i) as? Element ?: continue
            val localName = el.localName ?: el.tagName.substringAfter(':')
            if (localName.equals("item", ignoreCase = true)) {
                val id = el.getAttribute("id").trim()
                val href = el.getAttribute("href").trim()
                val mediaType = el.getAttribute("media-type").trim().lowercase()
                val isHtmlLike = mediaType.isEmpty() ||
                    mediaType.contains("html") ||
                    mediaType.contains("xml") ||
                    href.endsWith(".xhtml", ignoreCase = true) ||
                    href.endsWith(".html", ignoreCase = true) ||
                    href.endsWith(".htm", ignoreCase = true)
                if (id.isNotEmpty() && href.isNotEmpty() && isHtmlLike) {
                    manifestMap[id] = href
                }
            }
        }

        val spineRefs = mutableListOf<String>()
        for (i in 0 until items.length) {
            val el = items.item(i) as? Element ?: continue
            val localName = el.localName ?: el.tagName.substringAfter(':')
            if (localName.equals("itemref", ignoreCase = true)) {
                val idref = el.getAttribute("idref").trim()
                if (idref.isNotEmpty()) {
                    spineRefs.add(idref)
                }
            }
        }

        return OpfPackageInfo(
            bookTitle = title,
            manifestHrefById = manifestMap,
            spineIdRefs = spineRefs
        )
    }

    private fun findFirstElementText(root: Element, targetLocalName: String): String? {
        val nodes = root.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val localName = el.localName ?: el.tagName.substringAfter(':')
            if (localName.equals(targetLocalName, ignoreCase = true)) {
                val text = el.textContent?.trim().orEmpty()
                if (text.isNotEmpty()) return text
            }
        }
        return null
    }

    private fun createSafeDocumentBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        runCatching { isXIncludeAware = false }
        runCatching { isExpandEntityReferences = false }
    }.newDocumentBuilder()

    internal fun normalizeSafeZipPath(path: String): String? {
        val cleaned = path.replace('\\', '/').trim()
        if (cleaned.isEmpty() || cleaned.startsWith("/") || cleaned.contains('\u0000')) {
            return null
        }
        // Reject Windows drive letters like C:/...
        if (cleaned.length >= 2 && cleaned[1] == ':' && cleaned[0].isLetter()) {
            return null
        }
        val segments = ArrayDeque<String>()
        for (part in cleaned.split('/')) {
            when {
                part.isEmpty() || part == "." -> continue
                part == ".." -> {
                    if (segments.isEmpty()) return null
                    segments.removeLast()
                }
                else -> segments.addLast(part)
            }
        }
        if (segments.isEmpty()) return null
        return segments.joinToString("/")
    }

    private fun decodeHrefPath(href: String): String {
        val safePlus = href.replace("+", "%2B")
        return runCatching { URLDecoder.decode(safePlus, "UTF-8") }.getOrDefault(href)
    }

    internal fun extractPlainTextFromHtml(html: String): Pair<String?, String> {
        val withoutScripts = SCRIPT_TAG_REGEX.replace(html, "")
        val withoutStyles = STYLE_TAG_REGEX.replace(withoutScripts, "")

        val headingCandidate = HTML_HEADING_TAG_REGEX.find(withoutStyles)
            ?.groupValues?.getOrNull(1)
            ?.let { decodeHtmlEntities(HTML_ANY_TAG_REGEX.replace(it, "")).trim() }
            ?.takeIf { it.isNotEmpty() && it.length <= 80 }

        val titleCandidate = HTML_TITLE_TAG_REGEX.find(withoutStyles)
            ?.groupValues?.getOrNull(1)
            ?.let { decodeHtmlEntities(HTML_ANY_TAG_REGEX.replace(it, "")).trim() }
            ?.takeIf { it.isNotEmpty() && it.length <= 80 }

        // Remove <head>...</head> so metadata title doesn't leak into body paragraphs
        val bodySource = Regex("""<head\b[^>]*>[\s\S]*?</head>""", RegexOption.IGNORE_CASE)
            .replace(withoutStyles, "")

        val withBreaks = HTML_BLOCK_BREAK_REGEX.replace(bodySource, "\n")
        val stripped = HTML_ANY_TAG_REGEX.replace(withBreaks, "")
        val decoded = decodeHtmlEntities(stripped)
        val normalized = normalizeLineEndings(decoded)

        val cleanedLines = normalized.split('\n')
            .map { line -> line.replace(Regex("""[ \t\u00A0]+"""), " ").trim() }
            .filter { it.isNotEmpty() }

        return (headingCandidate ?: titleCandidate) to cleanedLines.joinToString("\n")
    }

    internal fun decodeHtmlEntities(text: String): String {
        if (!text.contains('&')) return text
        var result = text
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")
            .replace("&lsquo;", "‘")
            .replace("&rsquo;", "’")

        result = NUMERIC_DEC_ENTITY_REGEX.replace(result) { match ->
            val codePoint = match.groupValues[1].toIntOrNull()
            if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }
        result = NUMERIC_HEX_ENTITY_REGEX.replace(result) { match ->
            val codePoint = match.groupValues[1].toIntOrNull(16)
            if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }
        // Decode &amp; last so double-encoded entities like &amp;lt; become &lt;
        return result.replace("&amp;", "&")
    }

    private fun isChapterHeading(rawLine: String): Boolean {
        val line = rawLine.trim()
        if (line.isEmpty() || line.length > 80) return false
        if (CN_CHAPTER_WITH_SEP_REGEX.matches(line)) return true
        if (CN_SPECIAL_SECTION_REGEX.matches(line)) return true
        if (EN_CHAPTER_REGEX.matches(line)) return true
        if (line.length <= 36 &&
            !line.contains('。') &&
            !line.contains('，') &&
            !line.contains('；') &&
            CN_CHAPTER_COMPACT_REGEX.matches(line)
        ) {
            return true
        }
        return false
    }

    private fun extractTitleFromPreamble(preambleLines: List<String>): String? {
        val nonBlank = preambleLines.map { it.trim() }.filter { it.isNotEmpty() }
        for (line in nonBlank.take(5)) {
            BOOK_TITLE_BRACKET_REGEX.matchEntire(line)?.let { return it.groupValues[1].trim() }
            BOOK_TITLE_LABEL_REGEX.matchEntire(line)?.let { return it.groupValues[1].trim() }
        }
        return null
    }

    private fun shouldKeepPreambleAsChapter(preambleBody: String, extractedTitle: String?): Boolean {
        if (preambleBody.isBlank()) return false
        val nonBlankLines = preambleBody.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        // Skip pure title/author metadata header
        if (nonBlankLines.size <= 3 && countWordChars(preambleBody) <= 60) {
            val allMetadataLike = nonBlankLines.all { line ->
                BOOK_TITLE_BRACKET_REGEX.matches(line) ||
                    BOOK_TITLE_LABEL_REGEX.matches(line) ||
                    line.startsWith("作者") ||
                    line == extractedTitle
            }
            if (allMetadataLike) return false
        }
        return countWordChars(preambleBody) >= 40
    }

    private fun splitByParagraphBoundary(text: String, targetChars: Int): List<String> {
        val safeTarget = targetChars.coerceAtLeast(500)
        val paragraphs = text.split('\n')
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }

        if (paragraphs.isEmpty()) return emptyList()

        val result = mutableListOf<String>()
        val currentParagraphs = mutableListOf<String>()
        var currentCount = 0

        fun flushCurrent() {
            if (currentParagraphs.isNotEmpty()) {
                result.add(currentParagraphs.joinToString("\n"))
                currentParagraphs.clear()
                currentCount = 0
            }
        }

        for (para in paragraphs) {
            val paraLen = countWordChars(para)
            if (paraLen > safeTarget) {
                // Flush accumulated paragraphs first, then split oversized single paragraph at sentence boundaries
                flushCurrent()
                result.addAll(splitOversizedParagraph(para, safeTarget))
                continue
            }

            if (currentCount > 0 && currentCount + paraLen > safeTarget) {
                flushCurrent()
            }
            currentParagraphs.add(para)
            currentCount += paraLen
        }
        flushCurrent()

        return result
    }

    private fun splitOversizedParagraph(paragraph: String, targetChars: Int): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        val total = paragraph.length
        while (start < total) {
            var end = (start + targetChars).coerceAtMost(total)
            if (end < total) {
                // Search backwards for a natural sentence boundary within the last 25% of the chunk
                val minSearch = (start + (targetChars * 3) / 4).coerceAtLeast(start + 1)
                var bestCut = -1
                for (pos in end downTo minSearch) {
                    val ch = paragraph[pos - 1]
                    if (ch == '。' || ch == '！' || ch == '？' || ch == '.' || ch == '!' || ch == '?' || ch == '；' || ch == ';') {
                        bestCut = pos
                        break
                    }
                }
                if (bestCut > start) {
                    end = bestCut
                }
            }
            val slice = paragraph.substring(start, end).trim()
            if (slice.isNotEmpty()) {
                parts.add(slice)
            }
            start = end
        }
        return parts
    }

    private fun normalizeLineEndings(raw: String): String =
        raw.removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\r", "\n")

    private fun trimBlankEdgeLines(lines: List<String>): String {
        var first = 0
        var last = lines.size - 1
        while (first <= last && lines[first].isBlank()) first++
        while (last >= first && lines[last].isBlank()) last--
        if (first > last) return ""
        return lines.subList(first, last + 1).joinToString("\n")
    }

    private fun readBoundedZipEntryBytes(zis: ZipInputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        var total = 0
        while (true) {
            val read = zis.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("DOCX 正文体积超过安全上限（${maxBytes / (1024 * 1024)}MB）")
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun extractPlainTextFromDocxXml(xmlBytes: ByteArray): String {
        val xmlPreview = decodeTextBytes(xmlBytes)
        if (DOCX_FORBIDDEN_XML_DECL_REGEX.containsMatchIn(xmlPreview)) {
            throw IllegalArgumentException("不安全的 DOCX XML：禁止 DOCTYPE 或外部实体声明")
        }

        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val parser = factory.newPullParser()
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        val paragraphs = mutableListOf<String>()
        val currentParagraph = StringBuilder()
        var paragraphDepth = 0
        var inText = false

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val localName = parser.name?.substringAfter(':').orEmpty()
                    when (localName) {
                        "p" -> {
                            if (paragraphDepth > 0 && currentParagraph.isNotEmpty()) {
                                currentParagraph.append('\n')
                            }
                            paragraphDepth++
                        }
                        "t" -> {
                            if (paragraphDepth > 0) {
                                inText = true
                            }
                        }
                        "br", "cr" -> {
                            if (paragraphDepth > 0) {
                                currentParagraph.append('\n')
                            }
                        }
                        "tab" -> {
                            if (paragraphDepth > 0) {
                                currentParagraph.append('	')
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (paragraphDepth > 0 && inText) {
                        currentParagraph.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    val localName = parser.name?.substringAfter(':').orEmpty()
                    when (localName) {
                        "t" -> inText = false
                        "p" -> {
                            if (paragraphDepth > 0) {
                                paragraphDepth--
                                if (paragraphDepth == 0) {
                                    paragraphs.add(currentParagraph.toString())
                                    currentParagraph.setLength(0)
                                    inText = false
                                }
                            }
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        if (currentParagraph.isNotEmpty()) {
            paragraphs.add(currentParagraph.toString())
        }
        return paragraphs.joinToString("\n")
    }

    private fun cleanMarkdownLines(lines: List<String>): String {
        val cleaned = mutableListOf<String>()
        for (line in lines) {
            if (MD_FENCE_LINE_REGEX.matches(line)) continue
            if (MD_HR_LINE_REGEX.matches(line)) {
                cleaned.add("")
                continue
            }
            cleaned.add(cleanMarkdownLine(line))
        }
        return trimBlankEdgeLines(cleaned)
    }

    private fun cleanMarkdownLine(rawLine: String): String {
        var line = rawLine
        line = MD_BLOCKQUOTE_PREFIX_REGEX.replace(line, "")
        line = MD_ANY_HEADING_PREFIX_REGEX.replace(line, "")
        line = MD_UNORDERED_LIST_PREFIX_REGEX.replace(line, "")
        line = MD_ORDERED_LIST_PREFIX_REGEX.replace(line, "")
        return cleanMarkdownInline(line).trimEnd()
    }

    private fun cleanMarkdownInline(text: String): String {
        var result = text
        result = MD_IMAGE_REGEX.replace(result, "\$1")
        result = MD_LINK_REGEX.replace(result, "\$1")
        result = MD_INLINE_CODE_REGEX.replace(result, "\$1")
        result = MD_BOLD_ITALIC_STAR_REGEX.replace(result, "\$1")
        result = MD_BOLD_STAR_REGEX.replace(result, "\$1")
        result = MD_BOLD_UNDER_REGEX.replace(result, "\$1")
        result = MD_STRIKE_REGEX.replace(result, "\$1")
        result = MD_ITALIC_STAR_REGEX.replace(result, "\$1")
        result = result.replace("**", "").replace("`", "")
        return result
    }

    internal fun countWordChars(text: String): Int = text.count { !it.isWhitespace() }
}
