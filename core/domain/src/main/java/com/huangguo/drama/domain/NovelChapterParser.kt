package com.huangguo.drama.domain

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.io.StringReader
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipEntry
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
    const val DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS = 0
    const val MAX_ZIP_ENTRY_BYTES = 25 * 1024 * 1024
    const val MAX_PLAIN_TEXT_FILE_BYTES = 25 * 1024 * 1024L
    const val MAX_EPUB_TOTAL_BYTES = 50 * 1024 * 1024L
    private const val MAX_DOCX_XML_BYTES = MAX_ZIP_ENTRY_BYTES
    private const val ENCODING_PROBE_BYTES = 64 * 1024

    private val GB18030_CHARSET: Charset = Charset.forName("GB18030")
    private val UTF_32LE_CHARSET: Charset = Charset.forName("UTF-32LE")
    private val UTF_32BE_CHARSET: Charset = Charset.forName("UTF-32BE")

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

    // Matches Korean webnovel/webtoon chapter headings with balanced brackets: "제1화", "1화", "1장", "1부", "[1화]", "【제1화】", "[프롤로그]", "【외전 1】"
    private val KO_CHAPTER_BODY = """(?:제\s*\d+\s*[화장회부편]|\d+\s*[화장부]|프롤로그|에필로그|외전\s*\d*|후기)"""
    private val KO_CHAPTER_REGEX = Regex(
        """^(?:$KO_CHAPTER_BODY|\[$KO_CHAPTER_BODY\]|【$KO_CHAPTER_BODY】|\($KO_CHAPTER_BODY\))(?:$|[\s:：·\-—.．].*)$"""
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
    private val RUBY_RT_TAG_REGEX = Regex("""<rt\b[^>]*>[\s\S]*?</rt>""", RegexOption.IGNORE_CASE)
    private val RUBY_RP_TAG_REGEX = Regex("""<rp\b[^>]*>[\s\S]*?</rp>""", RegexOption.IGNORE_CASE)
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
    private val EPUB_FORBIDDEN_ENTITY_DECL_REGEX = Regex(
        """<!ENTITY\b""",
        RegexOption.IGNORE_CASE
    )
    private val MD_CHAPTER_HEADING_REGEX = Regex("""^\s*(#{1,2})\s+(.+?)\s*#*\s*$""")
    private val MD_SETEXT_H1_UNDERLINE_REGEX = Regex("""^\s*=+\s*$""")
    private val MD_SETEXT_H2_UNDERLINE_REGEX = Regex("""^\s*-+\s*$""")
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
        cleanWebNovelNoise: Boolean = false,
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
        cleanWebNovelNoise: Boolean = false,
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
        cleanWebNovelNoise: Boolean = false,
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
        cleanNoise: Boolean = false,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
    ): ParsedNovelResult {
        var documentXmlBytes: ByteArray? = null
        var coreXmlBytes: ByteArray? = null
        var footnotesXmlBytes: ByteArray? = null
        var endnotesXmlBytes: ByteArray? = null

        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val rawName = entry.name.orEmpty()
                val safePath = normalizeSafeZipPath(rawName)
                    ?: throw IllegalArgumentException("不安全的 DOCX 压缩路径: $rawName")

                if (!entry.isDirectory) {
                    when {
                        safePath.equals("word/document.xml", ignoreCase = true) -> {
                            documentXmlBytes = readBoundedZipEntryBytes(
                                input = zis,
                                maxBytes = MAX_DOCX_XML_BYTES,
                                entryLabel = "DOCX 正文",
                                declaredSize = entry.size
                            )
                        }
                        safePath.equals("docProps/core.xml", ignoreCase = true) -> {
                            coreXmlBytes = readBoundedZipEntryBytes(
                                input = zis,
                                maxBytes = MAX_DOCX_XML_BYTES,
                                entryLabel = "DOCX 元数据",
                                declaredSize = entry.size
                            )
                        }
                        safePath.equals("word/footnotes.xml", ignoreCase = true) -> {
                            footnotesXmlBytes = readBoundedZipEntryBytes(
                                input = zis,
                                maxBytes = MAX_DOCX_XML_BYTES,
                                entryLabel = "DOCX 脚注",
                                declaredSize = entry.size
                            )
                        }
                        safePath.equals("word/endnotes.xml", ignoreCase = true) -> {
                            endnotesXmlBytes = readBoundedZipEntryBytes(
                                input = zis,
                                maxBytes = MAX_DOCX_XML_BYTES,
                                entryLabel = "DOCX 尾注",
                                declaredSize = entry.size
                            )
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val xmlBytes = documentXmlBytes
            ?: throw IllegalArgumentException("无效的 DOCX 文件：缺少 word/document.xml")

        val metadataTitle = coreXmlBytes
            ?.let { extractDocxMetadataTitle(it) }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val resolvedTitle = metadataTitle ?: defaultTitle
        val mainText = extractPlainTextFromDocxXml(xmlBytes)
        val noteTexts = buildList {
            footnotesXmlBytes?.let { add(extractOptionalDocxNotes(it)) }
            endnotesXmlBytes?.let { add(extractOptionalDocxNotes(it)) }
        }.filter { it.isNotBlank() }
        val plainText = if (noteTexts.isEmpty()) mainText else (listOf(mainText) + noteTexts).joinToString("\n\n")
        return parseRawText(
            rawText = plainText,
            fallbackTitle = resolvedTitle,
            cleanWebNovelNoise = cleanNoise,
            mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
        )
    }

    private fun extractDocxMetadataTitle(xmlBytes: ByteArray): String? {
        ensureSafeDocxXml(xmlBytes)
        val title = runCatching {
            val doc = createSafeEpubDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
            findFirstElementText(doc.documentElement, "title")
        }.getOrNull()
        return title?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun extractOptionalDocxNotes(xmlBytes: ByteArray): String {
        ensureSafeDocxXml(xmlBytes)
        return runCatching { extractPlainTextFromDocxXml(xmlBytes) }.getOrDefault("")
    }

    private fun ensureSafeDocxXml(xmlBytes: ByteArray) {
        val preview = decodeTextBytes(xmlBytes)
        require(!DOCX_FORBIDDEN_XML_DECL_REGEX.containsMatchIn(preview)) {
            "不安全的 DOCX XML：禁止 DOCTYPE 或外部实体声明"
        }
    }

    private data class MarkdownHeading(
        val lineIndex: Int,
        val level: Int,
        val title: String,
        val underlineLineIndex: Int? = null
    ) {
        fun bodyStartLineIndex(): Int =
            if (underlineLineIndex == lineIndex + 1) lineIndex + 2 else lineIndex + 1
    }

    private fun setextHeadingLevel(line: String): Int? = when {
        MD_SETEXT_H1_UNDERLINE_REGEX.matches(line) -> 1
        MD_SETEXT_H2_UNDERLINE_REGEX.matches(line) -> 2
        else -> null
    }

    private fun isSetextHeadingTextLine(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return false
        if (line.startsWith("    ") || line.startsWith("\t")) return false
        if (MD_FENCE_LINE_REGEX.matches(line)) return false
        if (MD_CHAPTER_HEADING_REGEX.matches(line)) return false
        if (MD_ANY_HEADING_PREFIX_REGEX.containsMatchIn(line)) return false
        if (MD_HR_LINE_REGEX.matches(line)) return false
        if (setextHeadingLevel(line) != null) return false
        if (MD_BLOCKQUOTE_PREFIX_REGEX.containsMatchIn(line)) return false
        if (MD_UNORDERED_LIST_PREFIX_REGEX.containsMatchIn(line)) return false
        if (MD_ORDERED_LIST_PREFIX_REGEX.containsMatchIn(line)) return false
        return true
    }

    fun parseMarkdown(
        rawText: String,
        defaultTitle: String = "未命名小说",
        cleanNoise: Boolean = false,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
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
        val headings = mutableListOf<MarkdownHeading>()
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
                    headings.add(MarkdownHeading(idx, level, titleText))
                }
                continue
            }
            val setextLevel = setextHeadingLevel(line)
            if (setextLevel != null && idx > 0) {
                val previousIndex = idx - 1
                val previousLine = rawLines[previousIndex]
                if (isSetextHeadingTextLine(previousLine) &&
                    headings.none { it.lineIndex == previousIndex || it.underlineLineIndex == previousIndex }
                ) {
                    val titleText = cleanMarkdownInline(previousLine.trim()).trim()
                    if (titleText.isNotEmpty()) {
                        headings.add(
                            MarkdownHeading(
                                lineIndex = previousIndex,
                                level = setextLevel,
                                title = titleText,
                                underlineLineIndex = idx
                            )
                        )
                    }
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
        val hasLevel2Headings = headings.any { it.level == 2 }
        if (firstHeading.level == 1 && hasLevel2Headings && headings.size >= 2) {
            val betweenStart = firstHeading.bodyStartLineIndex()
            val betweenLines = if (betweenStart < headings[1].lineIndex) {
                rawLines.subList(betweenStart, headings[1].lineIndex)
            } else {
                emptyList()
            }
            val cleanedBetween = cleanMarkdownLines(betweenLines)
            val betweenWordCount = countWordChars(cleanedBetween)
            if (betweenWordCount == 0 || !shouldKeepPreambleAsChapter(cleanedBetween, firstHeading.title)) {
                if (resolvedBookTitle == "未命名小说") {
                    resolvedBookTitle = firstHeading.title
                }
                chapterStartHeadingIdx = 1
            }
        }

        val activeHeadings = headings.subList(chapterStartHeadingIdx, headings.size)
        val chapters = mutableListOf<ParsedNovelChapter>()

        if (chapterStartHeadingIdx == 0 && activeHeadings.first().lineIndex > 0) {
            val preambleRaw = rawLines.subList(0, activeHeadings.first().lineIndex)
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
            val heading = activeHeadings[i]
            val headingTitle = heading.title
            val bodyStartLineIdx = heading.bodyStartLineIndex()
            val endLineIdx = if (i + 1 < activeHeadings.size) activeHeadings[i + 1].lineIndex else rawLines.size
            val bodyRawLines = if (bodyStartLineIdx < endLineIdx) {
                rawLines.subList(bodyStartLineIdx, endLineIdx)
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

    private enum class SniffedZipFormat {
        EPUB,
        DOCX
    }

    fun parseFile(
        file: File,
        cleanWebNovelNoise: Boolean = false,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
    ): ParsedNovelBook {
        require(file.exists() && file.isFile) { "小说文件不存在或不可读: ${file.absolutePath}" }
        rejectUnsupportedBinaryDocument(file)
        val fallbackTitle = file.nameWithoutExtension.trim().ifBlank { "未命名小说" }
        when (sniffZipArchiveFormat(file)) {
            SniffedZipFormat.EPUB -> {
                return parseEpubFile(
                    file = file,
                    fallbackTitle = fallbackTitle,
                    cleanWebNovelNoise = cleanWebNovelNoise,
                    mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                )
            }
            SniffedZipFormat.DOCX -> {
                return file.inputStream().use { input ->
                    parseDocx(
                        inputStream = input,
                        defaultTitle = fallbackTitle,
                        cleanNoise = cleanWebNovelNoise,
                        mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                    )
                }
            }
            null -> Unit
        }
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
            file.extension.equals("pdf", ignoreCase = true) -> {
                throw IllegalArgumentException("暂不支持直接解析 PDF 文件，请先将 PDF 转换为 TXT、EPUB 或 DOCX 后再导入")
            }
            file.extension.equals("doc", ignoreCase = true) -> {
                throw IllegalArgumentException("暂不支持旧版 Word（.doc / OLE2）二进制格式，请先另存为 .docx 或 .txt 后再导入")
            }
            file.extension.equals("html", ignoreCase = true) ||
                file.extension.equals("htm", ignoreCase = true) ||
                file.extension.equals("xhtml", ignoreCase = true) -> {
                val bytes = readBoundedPlainTextFileBytes(file)
                val html = decodeTextBytes(bytes)
                val (htmlTitle, plainText) = extractPlainTextFromHtml(html)
                val resolvedTitle = htmlTitle
                    ?.takeIf { it.isNotBlank() && !isChapterHeading(it) }
                    ?: fallbackTitle
                parseRawText(
                    rawText = plainText,
                    fallbackTitle = resolvedTitle,
                    cleanWebNovelNoise = cleanWebNovelNoise,
                    mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                )
            }
            file.extension.equals("md", ignoreCase = true) ||
                file.extension.equals("markdown", ignoreCase = true) -> {
                val bytes = readBoundedPlainTextFileBytes(file)
                val text = decodeTextBytes(bytes)
                parseMarkdown(
                    rawText = text,
                    defaultTitle = fallbackTitle,
                    cleanNoise = cleanWebNovelNoise,
                    mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                )
            }
            else -> {
                parsePlainTextFileStreaming(
                    file = file,
                    fallbackTitle = fallbackTitle,
                    cleanWebNovelNoise = cleanWebNovelNoise,
                    mergeTinyChaptersUnderChars = mergeTinyChaptersUnderChars
                )
            }
        }
    }

    private fun rejectUnsupportedBinaryDocument(file: File) {
        if (file.length() < 4L) return
        val header = ByteArray(8)
        val read = runCatching {
            file.inputStream().use { input -> input.read(header) }
        }.getOrDefault(-1)
        if (read >= 5 &&
            header[0] == 0x25.toByte() && // '%'
            header[1] == 0x50.toByte() && // 'P'
            header[2] == 0x44.toByte() && // 'D'
            header[3] == 0x46.toByte() && // 'F'
            header[4] == 0x2D.toByte()    // '-'
        ) {
            throw IllegalArgumentException("暂不支持直接解析 PDF 文件（检测到 %PDF- 文件头），请先转换为 TXT、EPUB 或 DOCX 后再导入")
        }
        if (read >= 4 &&
            header[0] == 0xD0.toByte() &&
            header[1] == 0xCF.toByte() &&
            header[2] == 0x11.toByte() &&
            header[3] == 0xE0.toByte()
        ) {
            throw IllegalArgumentException("暂不支持旧版 Word（.doc / OLE2 二进制格式），请先另存为 .docx 或 .txt 后再导入")
        }
    }

    private fun hasZipMagicHeader(file: File): Boolean {
        if (file.length() < 4L) return false
        val magic = ByteArray(4)
        val read = runCatching {
            file.inputStream().use { input -> input.read(magic) }
        }.getOrDefault(-1)
        return read == 4 &&
            magic[0] == 0x50.toByte() &&
            magic[1] == 0x4B.toByte() &&
            magic[2] == 0x03.toByte() &&
            magic[3] == 0x04.toByte()
    }

    private fun sniffZipArchiveFormat(file: File): SniffedZipFormat? {
        if (!hasZipMagicHeader(file)) return null
        return runCatching {
            ZipFile(file).use { zip ->
                if (zip.getEntry("META-INF/container.xml") != null) {
                    return@use SniffedZipFormat.EPUB
                }
                if (zip.getEntry("word/document.xml") != null) {
                    return@use SniffedZipFormat.DOCX
                }
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val safePath = normalizeSafeZipPath(entry.name.orEmpty()) ?: continue
                    if (safePath.equals("META-INF/container.xml", ignoreCase = true)) {
                        return@use SniffedZipFormat.EPUB
                    }
                    if (safePath.equals("word/document.xml", ignoreCase = true)) {
                        return@use SniffedZipFormat.DOCX
                    }
                }
                null
            }
        }.getOrNull()
    }

    internal data class DetectedEncoding(
        val charset: Charset,
        val bomSkipBytes: Int,
        val lenientUtf8: Boolean = false
    )

    internal fun detectTextEncoding(sample: ByteArray, length: Int = sample.size): DetectedEncoding {
        val len = length.coerceIn(0, sample.size)
        if (len == 0) return DetectedEncoding(Charsets.UTF_8, 0)

        // UTF-32 LE BOM (FF FE 00 00) MUST be checked before UTF-16 LE BOM (FF FE)
        if (len >= 4 &&
            sample[0] == 0xFF.toByte() &&
            sample[1] == 0xFE.toByte() &&
            sample[2] == 0x00.toByte() &&
            sample[3] == 0x00.toByte()
        ) {
            return DetectedEncoding(UTF_32LE_CHARSET, 4)
        }
        // UTF-32 BE BOM (00 00 FE FF)
        if (len >= 4 &&
            sample[0] == 0x00.toByte() &&
            sample[1] == 0x00.toByte() &&
            sample[2] == 0xFE.toByte() &&
            sample[3] == 0xFF.toByte()
        ) {
            return DetectedEncoding(UTF_32BE_CHARSET, 4)
        }
        // UTF-8 BOM (EF BB BF)
        if (len >= 3 &&
            sample[0] == 0xEF.toByte() &&
            sample[1] == 0xBB.toByte() &&
            sample[2] == 0xBF.toByte()
        ) {
            return DetectedEncoding(Charsets.UTF_8, 3, lenientUtf8 = true)
        }
        // UTF-16 LE BOM (FF FE)
        if (len >= 2 && sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte()) {
            return DetectedEncoding(Charsets.UTF_16LE, 2)
        }
        // UTF-16 BE BOM (FE FF)
        if (len >= 2 && sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte()) {
            return DetectedEncoding(Charsets.UTF_16BE, 2)
        }

        // No-BOM UTF-16LE / UTF-16BE null-byte parity heuristic
        var evenNulls = 0
        var oddNulls = 0
        val pairEnd = len and 1.inv()
        if (len >= 4) {
            var i = 0
            while (i < pairEnd) {
                if (sample[i] == 0x00.toByte()) evenNulls++
                if (sample[i + 1] == 0x00.toByte()) oddNulls++
                i += 2
            }
            if ((oddNulls >= 2 && evenNulls == 0) || (oddNulls >= 4 && oddNulls >= evenNulls * 5)) {
                return DetectedEncoding(Charsets.UTF_16LE, 0)
            }
            if ((evenNulls >= 2 && oddNulls == 0) || (evenNulls >= 4 && evenNulls >= oddNulls * 5)) {
                return DetectedEncoding(Charsets.UTF_16BE, 0)
            }
        }

        // Trim up to 3 trailing incomplete UTF-8 lead/continuation bytes when probing a truncated prefix
        val safeUtf8Len = if (len >= ENCODING_PROBE_BYTES) trimIncompleteTrailingUtf8(sample, len) else len
        val isStrictUtf8 = try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(sample, 0, safeUtf8Len))
            true
        } catch (_: CharacterCodingException) {
            false
        }
        if (isStrictUtf8) {
            return DetectedEncoding(Charsets.UTF_8, 0)
        }

        // Pure-CJK UTF-16LE / UTF-16BE without BOM may have occasional 0x00 in low byte (e.g. U+4E00 '一');
        // compare decoded CJK/printable score against GB18030 when null bytes are present.
        if (pairEnd >= 4 && (evenNulls + oddNulls) >= 2) {
            val evalLen = minOf(pairEnd, 8 * 1024)
            val leScore = scoreDecodedCjkText(String(sample, 0, evalLen, Charsets.UTF_16LE))
            val beScore = scoreDecodedCjkText(String(sample, 0, evalLen, Charsets.UTF_16BE))
            val gbScore = scoreDecodedCjkText(String(sample, 0, evalLen, GB18030_CHARSET))
            if (leScore > gbScore + 10 && leScore > beScore + 10) {
                return DetectedEncoding(Charsets.UTF_16LE, 0)
            }
            if (beScore > gbScore + 10 && beScore > leScore + 10) {
                return DetectedEncoding(Charsets.UTF_16BE, 0)
            }
        }

        return if (shouldUseLenientUtf8(sample, safeUtf8Len)) {
            DetectedEncoding(Charsets.UTF_8, 0, lenientUtf8 = true)
        } else {
            DetectedEncoding(GB18030_CHARSET, 0)
        }
    }

    private fun trimIncompleteTrailingUtf8(bytes: ByteArray, length: Int): Int {
        var end = length
        val minEnd = (length - 4).coerceAtLeast(0)
        var back = end - 1
        while (back >= minEnd && (bytes[back].toInt() and 0xC0) == 0x80) {
            back--
        }
        if (back >= minEnd) {
            val lead = bytes[back].toInt() and 0xFF
            val expectedSeqLen = when {
                lead <= 0x7F -> 1
                lead in 0xC2..0xDF -> 2
                lead in 0xE0..0xEF -> 3
                lead in 0xF0..0xF4 -> 4
                else -> 1
            }
            if (back + expectedSeqLen > length) {
                end = back
            }
        }
        return end.coerceAtLeast(0)
    }

    fun decodeTextBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val detected = probeTextEncoding(bytes)
        val offset = detected.bomSkipBytes.coerceAtMost(bytes.size)
        val length = bytes.size - offset
        if (length <= 0) return ""
        return if (detected.charset == Charsets.UTF_8) {
            decodeUtf8Tolerant(bytes, offset, length)
        } else {
            String(bytes, offset, length, detected.charset)
        }
    }

    private fun isPureAscii(bytes: ByteArray, length: Int = bytes.size): Boolean {
        val len = length.coerceIn(0, bytes.size)
        var i = 0
        while (i < len) {
            if ((bytes[i].toInt() and 0x80) != 0) return false
            i++
        }
        return true
    }

    private fun acceptsAsciiPrefixRefinement(detected: DetectedEncoding): Boolean =
        detected.charset == Charsets.UTF_8 && detected.bomSkipBytes == 0 && !detected.lenientUtf8

    private fun refineEncodingFromTailProbe(tail: ByteArray, tailLength: Int): DetectedEncoding? {
        if (tailLength <= 0) return null
        val tailDetected = detectTextEncoding(tail, tailLength)
        // A BOM-looking byte pair at an arbitrary tail offset must not switch the whole file to UTF-16.
        if (tailDetected.bomSkipBytes != 0) return null
        if (tailDetected.charset != Charsets.UTF_8 && tailDetected.charset != GB18030_CHARSET) return null
        return DetectedEncoding(tailDetected.charset, 0, lenientUtf8 = tailDetected.lenientUtf8)
    }

    private fun probeTextEncoding(bytes: ByteArray): DetectedEncoding {
        val probeLength = minOf(bytes.size, ENCODING_PROBE_BYTES)
        val initial = detectTextEncoding(bytes, probeLength)
        if (!acceptsAsciiPrefixRefinement(initial)) return initial
        if (probeLength < ENCODING_PROBE_BYTES || bytes.size <= ENCODING_PROBE_BYTES) return initial
        if (!isPureAscii(bytes, probeLength)) return initial
        var firstNonAscii = probeLength
        while (firstNonAscii < bytes.size && (bytes[firstNonAscii].toInt() and 0x80) == 0) {
            firstNonAscii++
        }
        if (firstNonAscii >= bytes.size) return initial
        val tailLength = minOf(bytes.size - firstNonAscii, ENCODING_PROBE_BYTES)
        val tail = bytes.copyOfRange(firstNonAscii, firstNonAscii + tailLength)
        return refineEncodingFromTailProbe(tail, tailLength) ?: initial
    }

    private fun probeFileEncoding(
        file: File,
        probeBuffer: ByteArray,
        probeRead: Int
    ): DetectedEncoding {
        val initial = detectTextEncoding(probeBuffer, probeRead)
        if (!acceptsAsciiPrefixRefinement(initial)) return initial
        if (probeRead < ENCODING_PROBE_BYTES) return initial
        if (!isPureAscii(probeBuffer, probeRead)) return initial
        val fileLength = file.length()
        if (fileLength <= probeRead.toLong()) return initial
        val firstNonAscii = findFirstNonAsciiOffset(file, probeRead.toLong()) ?: return initial
        val tailLength = minOf(fileLength - firstNonAscii, ENCODING_PROBE_BYTES.toLong()).toInt()
        if (tailLength <= 0) return initial
        val tail = ByteArray(tailLength)
        val tailRead = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(firstNonAscii)
                var offset = 0
                while (offset < tailLength) {
                    val n = raf.read(tail, offset, tailLength - offset)
                    if (n < 0) break
                    offset += n
                }
                offset
            }
        }.getOrDefault(0)
        return refineEncodingFromTailProbe(tail, tailRead) ?: initial
    }

    private fun findFirstNonAsciiOffset(file: File, startOffset: Long): Long? {
        var result: Long? = null
        runCatching {
            file.inputStream().use { raw ->
                var toSkip = startOffset
                while (toSkip > 0L) {
                    val skipped = raw.skip(toSkip)
                    if (skipped <= 0L) {
                        if (raw.read() < 0) return@use
                        toSkip--
                    } else {
                        toSkip -= skipped
                    }
                }
                val buffer = ByteArray(8192)
                var offset = startOffset
                while (result == null) {
                    val n = raw.read(buffer)
                    if (n < 0) break
                    var i = 0
                    while (i < n) {
                        if ((buffer[i].toInt() and 0x80) != 0) {
                            result = offset + i
                            break
                        }
                        i++
                    }
                    offset += n
                }
            }
        }
        return result
    }

    private fun decodeUtf8Tolerant(bytes: ByteArray, offset: Int, length: Int): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        return decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
    }

    private fun shouldUseLenientUtf8(bytes: ByteArray, length: Int = bytes.size): Boolean {
        var i = 0
        var validMultiByteSeqs = 0
        var validCjkUtf8Seqs = 0
        var invalidBytes = 0
        val len = length.coerceIn(0, bytes.size)
        while (i < len) {
            val b0 = bytes[i].toInt() and 0xFF
            when {
                b0 <= 0x7F -> i++
                b0 in 0xC2..0xDF -> {
                    if (i + 1 < len && (bytes[i + 1].toInt() and 0xC0) == 0x80) {
                        validMultiByteSeqs++
                        i += 2
                    } else {
                        invalidBytes++
                        i++
                    }
                }
                b0 in 0xE0..0xEF -> {
                    if (i + 2 < len) {
                        val b1 = bytes[i + 1].toInt() and 0xFF
                        val b2 = bytes[i + 2].toInt() and 0xFF
                        val validSecond = when (b0) {
                            0xE0 -> b1 in 0xA0..0xBF
                            0xED -> b1 in 0x80..0x9F
                            else -> b1 in 0x80..0xBF
                        }
                        if (validSecond && b2 in 0x80..0xBF) {
                            validMultiByteSeqs++
                            if (b0 in 0xE3..0xE9) {
                                validCjkUtf8Seqs++
                            }
                            i += 3
                        } else {
                            invalidBytes++
                            i++
                        }
                    } else {
                        invalidBytes++
                        i++
                    }
                }
                b0 in 0xF0..0xF4 -> {
                    if (i + 3 < len) {
                        val b1 = bytes[i + 1].toInt() and 0xFF
                        val b2 = bytes[i + 2].toInt() and 0xFF
                        val b3 = bytes[i + 3].toInt() and 0xFF
                        val validSecond = when (b0) {
                            0xF0 -> b1 in 0x90..0xBF
                            0xF4 -> b1 in 0x80..0x8F
                            else -> b1 in 0x80..0xBF
                        }
                        if (validSecond && b2 in 0x80..0xBF && b3 in 0x80..0xBF) {
                            validMultiByteSeqs++
                            i += 4
                        } else {
                            invalidBytes++
                            i++
                        }
                    } else {
                        invalidBytes++
                        i++
                    }
                }
                else -> {
                    invalidBytes++
                    i++
                }
            }
        }
        if (invalidBytes == 0) return true
        if (validMultiByteSeqs < 3 || validMultiByteSeqs < invalidBytes * 3) return false

        // CJK-weighted tie-breaker comparing lenient UTF-8 vs GB18030 on up to 8KB sample
        val evalLen = minOf(len, 8 * 1024)
        val utf8Text = decodeUtf8Tolerant(bytes, 0, evalLen)
        val gbText = String(bytes, 0, evalLen, GB18030_CHARSET)
        val utf8Score = scoreDecodedCjkText(utf8Text) + validCjkUtf8Seqs * 2
        val gbScore = scoreDecodedCjkText(gbText)
        return utf8Score >= gbScore
    }

    private fun scoreDecodedCjkText(text: String): Int {
        var score = 0
        for (ch in text) {
            val code = ch.code
            when {
                ch == '\uFFFD' -> score -= 6
                code in 0x4E00..0x9FFF -> score += 3
                code in 0x3000..0x303F || code in 0xFF00..0xFFEF -> score += 2
                ch == '\n' || ch == '\r' || ch == '\t' || code in 0x20..0x7E -> score += 1
                code < 0x20 -> score -= 4
            }
        }
        return score
    }

    private fun parsePlainTextFileStreaming(
        file: File,
        fallbackTitle: String,
        cleanWebNovelNoise: Boolean,
        mergeTinyChaptersUnderChars: Int
    ): ParsedNovelBook {
        val declaredLength = file.length()
        if (declaredLength > MAX_PLAIN_TEXT_FILE_BYTES) {
            throw IllegalArgumentException("文本文件体积超过安全上限（${MAX_PLAIN_TEXT_FILE_BYTES / (1024 * 1024)}MB）")
        }
        val defaultTitle = fallbackTitle.trim().ifBlank { "未命名小说" }
        if (declaredLength == 0L) {
            return ParsedNovelBook(
                bookTitle = defaultTitle,
                totalWordCount = 0,
                chapters = emptyList()
            )
        }

        val probeBuffer = ByteArray(minOf(declaredLength, ENCODING_PROBE_BYTES.toLong()).toInt())
        val probeRead = file.inputStream().use { input ->
            var offset = 0
            while (offset < probeBuffer.size) {
                val n = input.read(probeBuffer, offset, probeBuffer.size - offset)
                if (n < 0) break
                offset += n
            }
            offset
        }
        if (probeRead <= 0) {
            return ParsedNovelBook(
                bookTitle = defaultTitle,
                totalWordCount = 0,
                chapters = emptyList()
            )
        }
        val detected = probeFileEncoding(file, probeBuffer, probeRead)

        var resolvedBookTitle = defaultTitle
        val chapters = mutableListOf<ParsedNovelChapter>()
        var currentHeading: String? = null
        val currentLines = mutableListOf<String>()
        var seenAnyHeading = false
        var consecutiveBlankCount = 0
        var isFirstLine = true

        fun flushSection() {
            if (currentLines.isEmpty()) return
            if (!seenAnyHeading) {
                val extractedTitle = extractTitleFromPreamble(currentLines)
                if (resolvedBookTitle == "未命名小说" && !extractedTitle.isNullOrBlank()) {
                    resolvedBookTitle = extractedTitle
                }
                val preambleBody = trimBlankEdgeLines(currentLines)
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
            } else {
                val heading = currentHeading.orEmpty()
                val body = trimBlankEdgeLines(currentLines)
                if (body.isNotBlank()) {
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
            currentLines.clear()
        }

        BufferedInputStream(file.inputStream(), 16_384).use { bis ->
            var remainingSkip = detected.bomSkipBytes.toLong()
            while (remainingSkip > 0L) {
                val skipped = bis.skip(remainingSkip)
                if (skipped <= 0L) {
                    if (bis.read() < 0) break
                    remainingSkip--
                } else {
                    remainingSkip -= skipped
                }
            }
            val reader = if (detected.charset == Charsets.UTF_8) {
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                BufferedReader(InputStreamReader(bis, decoder), 16_384)
            } else {
                BufferedReader(InputStreamReader(bis, detected.charset), 16_384)
            }
            reader.use { br ->
                var rawLine = br.readLine()
                while (rawLine != null) {
                    val line = if (isFirstLine) {
                        isFirstLine = false
                        rawLine.removePrefix("\uFEFF")
                    } else {
                        rawLine
                    }
                    val trimmed = line.trim()
                    if (cleanWebNovelNoise) {
                        if (trimmed.isEmpty()) {
                            if (currentLines.isNotEmpty() && consecutiveBlankCount == 0) {
                                currentLines.add("")
                            }
                            consecutiveBlankCount++
                            rawLine = br.readLine()
                            continue
                        }
                        if (isWebNovelNoiseLine(trimmed)) {
                            rawLine = br.readLine()
                            continue
                        }
                        consecutiveBlankCount = 0
                    }

                    if (isChapterHeading(line)) {
                        flushSection()
                        seenAnyHeading = true
                        currentHeading = trimmed
                        consecutiveBlankCount = 0
                    } else {
                        currentLines.add(line)
                    }
                    rawLine = br.readLine()
                }
            }
        }

        if (seenAnyHeading) {
            flushSection()
        } else if (currentLines.isNotEmpty()) {
            val cleanedFullText = trimBlankEdgeLines(currentLines)
            currentLines.clear()
            if (cleanedFullText.isNotBlank()) {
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
        }

        val finalChapters = mergeTinyChapters(chapters, mergeTinyChaptersUnderChars)
        return ParsedNovelBook(
            bookTitle = resolvedBookTitle,
            totalWordCount = finalChapters.sumOf { it.wordCount },
            chapters = finalChapters
        )
    }

    private fun parseEpubFile(
        file: File,
        fallbackTitle: String,
        cleanWebNovelNoise: Boolean = false,
        mergeTinyChaptersUnderChars: Int = DEFAULT_MERGE_TINY_CHAPTERS_UNDER_CHARS
    ): ParsedNovelBook {
        ZipFile(file).use { zip ->
            val entryByLowerPath = HashMap<String, ZipEntry>()
            val allEntries = zip.entries()
            while (allEntries.hasMoreElements()) {
                val e = allEntries.nextElement()
                if (e.isDirectory) continue
                val safe = normalizeSafeZipPath(e.name.orEmpty()) ?: continue
                entryByLowerPath.putIfAbsent(safe.lowercase(), e)
            }

            fun resolveZipEntry(path: String): ZipEntry? =
                zip.getEntry(path) ?: entryByLowerPath[path.lowercase()]

            val containerEntry = resolveZipEntry("META-INF/container.xml")
                ?: throw IllegalArgumentException("无效的 EPUB 文件：缺少 META-INF/container.xml")
            val containerBytes = zip.getInputStream(containerEntry).use {
                readBoundedZipEntryBytes(
                    input = it,
                    maxBytes = MAX_ZIP_ENTRY_BYTES,
                    entryLabel = "EPUB container.xml",
                    declaredSize = containerEntry.size
                )
            }
            val opfRawPath = parseOpfPathFromContainer(containerBytes)
                ?: throw IllegalArgumentException("无效的 EPUB 文件：container.xml 未指定 OPF 路径")
            val opfPath = normalizeSafeZipPath(opfRawPath.trimStart('/'))
                ?: throw IllegalArgumentException("不安全的 EPUB OPF 路径: $opfRawPath")

            val opfEntry = resolveZipEntry(opfPath)
                ?: throw IllegalArgumentException("无效的 EPUB 文件：找不到 OPF 文件 $opfPath")
            val opfBytes = zip.getInputStream(opfEntry).use {
                readBoundedZipEntryBytes(
                    input = it,
                    maxBytes = MAX_ZIP_ENTRY_BYTES,
                    entryLabel = "EPUB OPF",
                    declaredSize = opfEntry.size
                )
            }
            val opfInfo = parseOpfDocument(opfBytes)
            val bookTitle = opfInfo.bookTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle
            val opfDir = opfPath.substringBeforeLast('/', "")

            var totalEpubBytes = containerBytes.size.toLong() + opfBytes.size.toLong()
            if (totalEpubBytes > MAX_EPUB_TOTAL_BYTES) {
                throw IllegalArgumentException("EPUB 解压总体积超过安全上限（${MAX_EPUB_TOTAL_BYTES / (1024 * 1024)}MB）")
            }

            val visitedEntryPaths = HashSet<String>()
            val rawSections = mutableListOf<Pair<String?, String>>()
            for (idRef in opfInfo.spineIdRefs) {
                val rawHref = opfInfo.manifestHrefById[idRef] ?: continue
                val decodedHref = decodeHrefPath(rawHref.substringBefore('#').substringBefore('?')).trim()
                val hadLeadingSlash = decodedHref.startsWith("/")
                val cleanHref = decodedHref.trimStart('/')
                if (cleanHref.isEmpty()) continue
                val primaryCombined = if (hadLeadingSlash || opfDir.isEmpty()) cleanHref else "$opfDir/$cleanHref"
                var safeEntryPath = normalizeSafeZipPath(primaryCombined)
                var chapterEntry = safeEntryPath?.let { resolveZipEntry(it) }
                if (chapterEntry == null && hadLeadingSlash && opfDir.isNotEmpty()) {
                    val fallbackPath = normalizeSafeZipPath("$opfDir/$cleanHref")
                    if (fallbackPath != null) {
                        val fallbackEntry = resolveZipEntry(fallbackPath)
                        if (fallbackEntry != null) {
                            safeEntryPath = fallbackPath
                            chapterEntry = fallbackEntry
                        }
                    }
                }
                if (safeEntryPath == null || chapterEntry == null) continue
                if (!visitedEntryPaths.add(safeEntryPath.lowercase())) continue
                if (chapterEntry.isDirectory) continue
                val remainingBudget = (MAX_EPUB_TOTAL_BYTES - totalEpubBytes)
                    .coerceAtMost(MAX_ZIP_ENTRY_BYTES.toLong())
                if (remainingBudget <= 0L) {
                    throw IllegalArgumentException("EPUB 解压总体积超过安全上限（${MAX_EPUB_TOTAL_BYTES / (1024 * 1024)}MB）")
                }
                val htmlBytes = zip.getInputStream(chapterEntry).use {
                    readBoundedZipEntryBytes(
                        input = it,
                        maxBytes = remainingBudget.toInt(),
                        entryLabel = "EPUB 章节 $safeEntryPath",
                        declaredSize = chapterEntry.size
                    )
                }
                totalEpubBytes += htmlBytes.size.toLong()
                if (totalEpubBytes > MAX_EPUB_TOTAL_BYTES) {
                    throw IllegalArgumentException("EPUB 解压总体积超过安全上限（${MAX_EPUB_TOTAL_BYTES / (1024 * 1024)}MB）")
                }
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

                if (headingCount == 1) {
                    val headingIdx = lines.indexOfFirst { isChapterHeading(it) }
                    if (headingIdx == firstNonBlankIdx) {
                        chapterTitle = firstLine
                        val rest = trimBlankEdgeLines(lines.subList(firstNonBlankIdx + 1, lines.size))
                        chapterBody = rest.ifBlank { firstLine }
                    } else {
                        val preambleLines = lines.subList(0, headingIdx)
                        val preambleBody = trimBlankEdgeLines(preambleLines)
                        val extractedTitle = extractTitleFromPreamble(preambleLines)
                        val headingLine = lines[headingIdx].trim()
                        val rest = trimBlankEdgeLines(lines.subList(headingIdx + 1, lines.size))
                        if (rest.isNotBlank() && shouldKeepPreambleAsChapter(preambleBody, extractedTitle)) {
                            val preambleWc = countWordChars(preambleBody)
                            if (preambleWc > 0) {
                                val preambleTitle = htmlTitle
                                    ?.takeIf { it.isNotBlank() && it != headingLine }
                                    ?: "序章"
                                chapters.add(
                                    ParsedNovelChapter(
                                        chapterNumber = chapters.size + 1,
                                        title = preambleTitle,
                                        content = preambleBody,
                                        wordCount = preambleWc
                                    )
                                )
                            }
                        }
                        chapterTitle = headingLine
                        chapterBody = rest.ifBlank { preambleBody.ifBlank { headingLine } }
                    }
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
                if (headingCount == 0 && wc > DEFAULT_AUTO_SPLIT_TARGET_CHARS) {
                    val splitParts = splitByParagraphBoundary(chapterBody, DEFAULT_AUTO_SPLIT_TARGET_CHARS)
                    if (splitParts.size > 1) {
                        splitParts.forEachIndexed { idx, part ->
                            val partWc = countWordChars(part)
                            if (partWc > 0) {
                                val partTitle = if (!htmlTitle.isNullOrBlank()) {
                                    "$htmlTitle (${idx + 1})"
                                } else {
                                    "第${chapters.size + 1}章"
                                }
                                chapters.add(
                                    ParsedNovelChapter(
                                        chapterNumber = chapters.size + 1,
                                        title = partTitle,
                                        content = part,
                                        wordCount = partWc
                                    )
                                )
                            }
                        }
                        continue
                    }
                }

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
        val containerPreview = decodeTextBytes(containerBytes)
        if (EPUB_FORBIDDEN_ENTITY_DECL_REGEX.containsMatchIn(containerPreview)) {
            throw IllegalArgumentException("不安全的 EPUB container.xml：禁止 DOCTYPE 外部实体声明")
        }
        val doc = createSafeEpubDocumentBuilder().parse(ByteArrayInputStream(containerBytes))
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
        val opfPreview = decodeTextBytes(opfBytes)
        if (EPUB_FORBIDDEN_ENTITY_DECL_REGEX.containsMatchIn(opfPreview)) {
            throw IllegalArgumentException("不安全的 EPUB OPF XML：禁止 DOCTYPE 外部实体声明")
        }
        val doc = createSafeEpubDocumentBuilder().parse(ByteArrayInputStream(opfBytes))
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
                val linear = el.getAttribute("linear").trim()
                if (linear.equals("no", ignoreCase = true)) continue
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

    private fun createSafeEpubDocumentBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        runCatching { isXIncludeAware = false }
        runCatching { isExpandEntityReferences = false }
    }.newDocumentBuilder().apply {
        setEntityResolver { _, _ -> InputSource(StringReader("")) }
    }

    fun normalizeSafeZipPath(path: String): String? {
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
        val withoutRubyRt = RUBY_RT_TAG_REGEX.replace(withoutStyles, "")
        val withoutRuby = RUBY_RP_TAG_REGEX.replace(withoutRubyRt, "")

        val headingCandidate = HTML_HEADING_TAG_REGEX.find(withoutRuby)
            ?.groupValues?.getOrNull(1)
            ?.let { decodeHtmlEntities(HTML_ANY_TAG_REGEX.replace(it, "")).trim() }
            ?.takeIf { it.isNotEmpty() && it.length <= 80 }

        val titleCandidate = HTML_TITLE_TAG_REGEX.find(withoutRuby)
            ?.groupValues?.getOrNull(1)
            ?.let { decodeHtmlEntities(HTML_ANY_TAG_REGEX.replace(it, "")).trim() }
            ?.takeIf { it.isNotEmpty() && it.length <= 80 }

        // Remove <head>...</head> so metadata title doesn't leak into body paragraphs
        val bodySource = Regex("""<head\b[^>]*>[\s\S]*?</head>""", RegexOption.IGNORE_CASE)
            .replace(withoutRuby, "")

        val withBreaks = HTML_BLOCK_BREAK_REGEX.replace(bodySource, "\n")
        val stripped = HTML_ANY_TAG_REGEX.replace(withBreaks, "")
        val decoded = decodeHtmlEntities(stripped)
        val normalized = normalizeLineEndings(decoded)

        val cleanedLines = normalized.split('\n')
            .map { line -> line.replace(Regex("""[ \t\u00A0]+"""), " ").trim() }
            .filter { it.isNotEmpty() }

        return (headingCandidate ?: titleCandidate) to cleanedLines.joinToString("\n")
    }

    fun decodeHtmlEntities(text: String): String {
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
            .replace("&emsp;", "\u2003")
            .replace("&ensp;", "\u2002")
            .replace("&thinsp;", "\u2009")
            .replace("&middot;", "·")
            .replace("&bull;", "•")
            .replace("&laquo;", "«")
            .replace("&raquo;", "»")
            .replace("&deg;", "°")
            .replace("&copy;", "©")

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
        if (isQuotedDialogueLine(line) ||
            line.startsWith('“') ||
            line.startsWith('「') ||
            line.startsWith('『') ||
            line.startsWith('"')
        ) {
            return false
        }
        if (line.endsWith('。') || line.endsWith('！') || line.endsWith('？') || line.contains('。')) {
            return false
        }
        if (CN_CHAPTER_WITH_SEP_REGEX.matches(line)) return true
        if (CN_SPECIAL_SECTION_REGEX.matches(line)) return true
        if (EN_CHAPTER_REGEX.matches(line)) return true
        if (KO_CHAPTER_REGEX.matches(line)) return true
        if (line.length <= 36 &&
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
        return countWordChars(preambleBody) > 0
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

    private fun scanBalancedDialogueQuotes(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        val stack = ArrayDeque<Char>()
        var quoteStart = 0
        text.forEachIndexed { i, c ->
            if (stack.lastOrNull() == c) {
                stack.removeLast()
                if (stack.isEmpty()) ranges.add(quoteStart..i)
            } else {
                val close = when (c) {
                    '“' -> '”'
                    '「' -> '」'
                    '『' -> '』'
                    '"' -> '"'
                    else -> null
                }
                if (close != null) {
                    if (stack.isEmpty()) quoteStart = i
                    stack.addLast(close)
                }
            }
        }
        return ranges
    }

    private fun containingQuoteRange(quoteRanges: List<IntRange>, pos: Int): IntRange? {
        var lo = 0
        var hi = quoteRanges.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val range = quoteRanges[mid]
            when {
                pos <= range.first -> hi = mid - 1
                pos > range.last -> lo = mid + 1
                else -> return range
            }
        }
        return null
    }

    private fun isSentenceEndChar(ch: Char): Boolean =
        ch == '。' || ch == '！' || ch == '？' || ch == '.' || ch == '!' || ch == '?' || ch == '；' || ch == ';'

    private fun isClosingQuoteChar(ch: Char): Boolean =
        ch == '”' || ch == '」' || ch == '』' || ch == '"'

    private fun splitOversizedParagraph(paragraph: String, targetChars: Int): List<String> {
        val parts = mutableListOf<String>()
        val quoteRanges = scanBalancedDialogueQuotes(paragraph)
        var start = 0
        val total = paragraph.length
        while (start < total) {
            var end = (start + targetChars).coerceAtMost(total)
            if (end < total) {
                // Search backwards for a natural sentence boundary within the last 25% of the chunk
                val minSearch = (start + (targetChars * 3) / 4).coerceAtLeast(start + 1)
                var bestCut = -1
                var bestClosingQuoteCut = -1
                for (pos in end downTo minSearch) {
                    if (containingQuoteRange(quoteRanges, pos) != null) continue
                    val ch = paragraph[pos - 1]
                    if (isSentenceEndChar(ch)) {
                        bestCut = pos
                        break
                    }
                    if (bestClosingQuoteCut < 0 && isClosingQuoteChar(ch)) {
                        bestClosingQuoteCut = pos
                    }
                }
                if (bestCut < 0) bestCut = bestClosingQuoteCut
                if (bestCut > start) {
                    end = bestCut
                } else {
                    val spanningQuote = containingQuoteRange(quoteRanges, end)
                    if (spanningQuote != null) {
                        val quoteLength = spanningQuote.last + 1 - spanningQuote.first
                        if (spanningQuote.first > start && (quoteLength <= targetChars || spanningQuote.first >= minSearch)) {
                            end = spanningQuote.first
                        } else {
                            // Single uninterrupted quote exceeds targetChars (or starts right at chunk start):
                            // prefer an inner sentence boundary before falling back to raw limit.
                            var innerSentenceCut = -1
                            for (pos in end downTo minSearch) {
                                if (isSentenceEndChar(paragraph[pos - 1])) {
                                    innerSentenceCut = pos
                                    break
                                }
                            }
                            if (innerSentenceCut > start) {
                                end = innerSentenceCut
                            } else if (end > start && Character.isSurrogatePair(paragraph[end - 1], paragraph[end])) {
                                end++
                            }
                        }
                    } else if (end > start && Character.isSurrogatePair(paragraph[end - 1], paragraph[end])) {
                        end++
                    }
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

    private fun readBoundedPlainTextFileBytes(
        file: File,
        maxBytes: Long = MAX_PLAIN_TEXT_FILE_BYTES
    ): ByteArray {
        val declaredLength = file.length()
        if (declaredLength > maxBytes) {
            throw IllegalArgumentException("文本文件体积超过安全上限（${maxBytes / (1024 * 1024)}MB）")
        }
        return file.inputStream().use { input ->
            readBoundedZipEntryBytes(
                input = input,
                maxBytes = maxBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                entryLabel = "文本文件",
                declaredSize = declaredLength
            )
        }
    }

    private fun readBoundedZipEntryBytes(
        input: InputStream,
        maxBytes: Int,
        entryLabel: String = "压缩包条目",
        declaredSize: Long = -1L
    ): ByteArray {
        if (declaredSize > maxBytes.toLong()) {
            throw IllegalArgumentException("$entryLabel 体积超过安全上限（${maxBytes / (1024 * 1024)}MB）")
        }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("$entryLabel 体积超过安全上限（${maxBytes / (1024 * 1024)}MB）")
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun extractPlainTextFromDocxXml(xmlBytes: ByteArray): String {
        // Use the same decoded characters for validation and SAX, even on Android
        // parsers that don't support the optional Xerces feature switches.
        val encoding = probeTextEncoding(xmlBytes)
        fun openXml() = InputStreamReader(
            ByteArrayInputStream(xmlBytes, encoding.bomSkipBytes, xmlBytes.size - encoding.bomSkipBytes),
            encoding.charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
        )
        openXml().use { reader ->
            val buffer = CharArray(8192)
            var tail = ""
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                val window = tail + String(buffer, 0, count)
                require(!DOCX_FORBIDDEN_XML_DECL_REGEX.containsMatchIn(window)) {
                    "不安全的 DOCX XML：禁止 DOCTYPE 或外部实体声明"
                }
                tail = window.takeLast("<!DOCTYPE".length)
            }
        }

        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val saxParser = factory.newSAXParser()

        val paragraphs = mutableListOf<String>()
        val currentParagraph = StringBuilder()
        var paragraphDepth = 0
        var textDepth = 0
        var skipDepth = 0

        saxParser.parse(
            InputSource(openXml()),
            object : DefaultHandler() {
                override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
                    throw org.xml.sax.SAXException("不安全的 DOCX XML：禁止解析外部实体")

                override fun startElement(
                    uri: String?,
                    localName: String?,
                    qName: String?,
                    attributes: Attributes?
                ) {
                    if (skipDepth > 0) {
                        skipDepth++
                        return
                    }
                    val rawName = qName.orEmpty().ifBlank { localName.orEmpty() }
                    val resolvedLocal = localName?.takeIf { it.isNotBlank() } ?: rawName.substringAfter(':')
                    val shouldSkipSubtree = resolvedLocal.equals("Fallback", ignoreCase = true) ||
                        rawName.equals("mc:Fallback", ignoreCase = true) ||
                        resolvedLocal.equals("rt", ignoreCase = true) ||
                        resolvedLocal.equals("rp", ignoreCase = true)
                    if (shouldSkipSubtree) {
                        skipDepth = 1
                        return
                    }
                    when (resolvedLocal) {
                        "p" -> {
                            if (paragraphDepth > 0 && currentParagraph.isNotEmpty()) {
                                currentParagraph.append('\n')
                            }
                            paragraphDepth++
                        }
                        "t" -> {
                            if (paragraphDepth > 0) {
                                textDepth++
                            }
                        }
                        "br", "cr" -> {
                            if (paragraphDepth > 0) {
                                currentParagraph.append('\n')
                            }
                        }
                        "tab" -> {
                            if (paragraphDepth > 0) {
                                currentParagraph.append('\t')
                            }
                        }
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (skipDepth == 0 && paragraphDepth > 0 && textDepth > 0 && length > 0) {
                        currentParagraph.append(ch, start, length)
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    if (skipDepth > 0) {
                        skipDepth--
                        return
                    }
                    val rawName = qName.orEmpty().ifBlank { localName.orEmpty() }
                    val resolvedLocal = localName?.takeIf { it.isNotBlank() } ?: rawName.substringAfter(':')
                    when (resolvedLocal) {
                        "t" -> {
                            textDepth = (textDepth - 1).coerceAtLeast(0)
                        }
                        "p" -> {
                            paragraphDepth = (paragraphDepth - 1).coerceAtLeast(0)
                            if (paragraphDepth == 0) {
                                val line = currentParagraph.toString().trim()
                                if (line.isNotEmpty()) {
                                    paragraphs.add(line)
                                }
                                currentParagraph.setLength(0)
                            }
                        }
                    }
                }
            }
        )

        if (currentParagraph.isNotBlank()) {
            paragraphs.add(currentParagraph.toString().trim())
        }
        return paragraphs.joinToString("\n\n")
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
