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

private fun readReviewedBook(file: File): ParsedNovelBook {
    val hash = MessageDigest.getInstance("SHA-256")
    return DataInputStream(DigestInputStream(file.inputStream().buffered(), hash)).use { input ->
        fun text(): String {
            val size = input.readInt()
            require(size >= 0 && size <= input.available() && size <= 4 * NovelChapterParser.MAX_PLAIN_TEXT_FILE_BYTES)
            return ByteArray(size).also { input.readFully(it) }.toString(Charsets.UTF_8)
        }
        val title = text()
        val total = input.readInt()
        val count = input.readInt()
        require(count in 1..(input.available() / 16))
        val chapters = List(count) { ParsedNovelChapter(input.readInt(), text(), text(), input.readInt()) }
        val expected = hash.digest()
        val actual = ByteArray(expected.size).also { input.readFully(it) }
        check(input.read() == -1 && expected.contentEquals(actual)) { "附件校验失败，请重新选择原著" }
        ParsedNovelBook(title, total, chapters)
    }
}

internal fun resolveNovelImport(path: String?, inline: String, title: String): ParsedNovelBook {
    val file = path?.takeIf { it.isNotBlank() }?.let(::File)
    if (file != null) {
        require(file.isFile && file.canRead() && file.length() > 0) { "原著附件已失效，请重新选择文件" }
        if (file.extension == "book") return readReviewedBook(file)
    }
    val text = file?.readText() ?: inline
    require(text.isNotBlank()) { "缺少原著正文" }
    return NovelChapterParser.parseRawText(text, fallbackTitle = title.ifBlank { "长篇小说影视化项目" })
}

internal fun verifyImportedBook(book: ParsedNovelBook, rows: List<Episode>) {
    check(rows.size == book.chapters.size && rows.indices.all { index ->
        val row = rows[index]
        val chapter = book.chapters[index]
        row.episodeNumber == rows.first().episodeNumber + index &&
            row.title == chapter.title.trim().ifBlank { "第${row.episodeNumber}章" } &&
            row.sourceNovelText == chapter.content
    }) { "章节数量、顺序或正文不一致，已保留附件并暂停制作，请先检查已导入的章节" }
}
