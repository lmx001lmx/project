package com.huangguo.drama.agent

import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.ParsedNovelBook
import com.huangguo.drama.domain.ParsedNovelChapter
import com.huangguo.drama.domain.model.Episode
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

// The preview's chapter boundaries are authoritative. Stream one chapter at a time, with a
// checksum over all lengths, titles and bodies so a damaged attachment cannot become an excerpt.
internal fun writeReviewedBook(stream: OutputStream, book: ParsedNovelBook) {
    val hash = MessageDigest.getInstance("SHA-256")
    val out = DataOutputStream(DigestOutputStream(stream.buffered(), hash))
    fun text(value: String) {
        val bytes = value.toByteArray()
        out.writeInt(bytes.size)
        out.write(bytes)
    }
    text(book.bookTitle)
    out.writeInt(book.totalWordCount)
    out.writeInt(book.chapters.size)
    for (chapter in book.chapters) {
        out.writeInt(chapter.chapterNumber)
        text(chapter.title)
        text(chapter.content)
        out.writeInt(chapter.wordCount)
    }
    out.write(hash.digest())
    out.flush()
}

private const val MAX_REVIEWED_BOOK_BYTES = 4 * NovelChapterParser.MAX_PLAIN_TEXT_FILE_BYTES

private fun readReviewedBook(file: File): ParsedNovelBook {
    val declaredLength = file.length()
    require(declaredLength in 1..MAX_REVIEWED_BOOK_BYTES) { "原著附件体积异常，请重新选择原著" }
    val hash = MessageDigest.getInstance("SHA-256")
    return DataInputStream(DigestInputStream(file.inputStream().buffered(), hash)).use { input ->
        // available() 不能可靠反映剩余字节，改用「已消费字节」对声明长度做确定性边界检查。
        var consumed = 0L
        fun remaining(): Long = declaredLength - consumed
        fun readInt(): Int {
            require(remaining() >= 4L) { "原著附件结构异常，请重新选择原著" }
            consumed += 4L
            return input.readInt()
        }
        fun text(): String {
            val size = readInt()
            require(
                size >= 0 &&
                    size.toLong() <= remaining() &&
                    size.toLong() <= 4 * NovelChapterParser.MAX_PLAIN_TEXT_FILE_BYTES
            ) { "原著附件结构异常，请重新选择原著" }
            val bytes = ByteArray(size).also { input.readFully(it) }
            consumed += size.toLong()
            return bytes.toString(Charsets.UTF_8)
        }
        val title = text()
        val total = readInt()
        val count = readInt()
        require(count >= 1 && count.toLong() <= remaining() / 16) { "原著附件结构异常，请重新选择原著" }
        val chapters = List(count) { ParsedNovelChapter(readInt(), text(), text(), readInt()) }
        val expected = hash.digest()
        val actual = ByteArray(expected.size).also { input.readFully(it) }
        check(input.read() == -1 && expected.contentEquals(actual)) { "附件校验失败，请重新选择原著" }
        ParsedNovelBook(title, total, chapters)
    }
}

fun resolveNovelImport(path: String?, inline: String, title: String): ParsedNovelBook {
    val file = path?.takeIf { it.isNotBlank() }?.let(::File)
    if (file != null) {
        require(file.isFile && file.canRead() && file.length() > 0) { "原著附件已失效，请重新选择文件" }
        if (file.extension == "book") return readReviewedBook(file)
        // 非审阅附件一律走解析器的安全入口：25MB 上限、EPUB/DOCX、GB18030/UTF-16 探测、
        // PDF/旧版 .doc 明确拒绝，避免整文件 readText() 产生乱码或 OOM。
        val parsed = NovelChapterParser.parseFile(file)
        require(parsed.chapters.isNotEmpty()) { "缺少原著正文" }
        val requestedTitle = title.trim()
        if (requestedTitle.isNotEmpty()) return parsed.copy(bookTitle = requestedTitle)
        val fileFallback = file.nameWithoutExtension.trim().ifBlank { "未命名小说" }
        return if (parsed.bookTitle.isNotBlank() && parsed.bookTitle != fileFallback) {
            parsed
        } else {
            parsed.copy(bookTitle = "长篇小说漫画创作项目")
        }
    }
    require(inline.isNotBlank()) { "缺少原著正文" }
    return NovelChapterParser.parseRawText(inline, fallbackTitle = title.ifBlank { "长篇小说漫画创作项目" })
}

fun verifyImportedBook(book: ParsedNovelBook, rows: List<Episode>) {
    check(rows.size == book.chapters.size && rows.indices.all { index ->
        val row = rows[index]
        val chapter = book.chapters[index]
        row.episodeNumber == rows.first().episodeNumber + index &&
            row.title == chapter.title.trim().ifBlank { "第${row.episodeNumber}章" } &&
            row.sourceNovelText == chapter.content
    }) { "章节数量、顺序或正文不一致，已保留附件并暂停制作，请先检查已导入的章节" }
}
