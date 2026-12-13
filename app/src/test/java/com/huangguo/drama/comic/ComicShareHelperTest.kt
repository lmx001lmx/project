package com.huangguo.drama.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ComicShareHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // region buildComicExportFileName

    @Test
    fun buildComicExportFileName_formatsStandardChineseTitleAndChapter() {
        val fileName = ComicShareHelper.buildComicExportFileName(
            projectTitle = "我的小说",
            chapterNumber = 1,
            suffix = "条漫01",
            extension = "png"
        )
        assertEquals("我的小说_第01话_条漫01.png", fileName)
    }

    @Test
    fun buildComicExportFileName_stripsIllegalCharactersAndPathTraversal() {
        val fileName = ComicShareHelper.buildComicExportFileName(
            projectTitle = "../../非法:标题*?/\\<>|\"测试",
            chapterNumber = 12,
            suffix = "..\\..\\条漫/01:*?",
            extension = ".CBZ"
        )
        assertFalse("不应包含路径穿越 ..", fileName.contains(".."))
        assertFalse("不应包含斜杠 /", fileName.contains('/'))
        assertFalse("不应包含反斜杠 \\", fileName.contains('\\'))
        assertFalse(
            "不应包含 Windows/Android 非法字符",
            Regex("[:*?\"<>|\\x00-\\x1F\\x7F]").containsMatchIn(fileName)
        )
        assertTrue("应包含两位数章节号", fileName.contains("_第12话_"))
        assertTrue("应标准化为小写 .cbz 扩展名", fileName.endsWith(".cbz"))
    }

    @Test
    fun buildComicExportFileName_handlesEmptyAndOnlyIllegalTitle() {
        val fromBlank = ComicShareHelper.buildComicExportFileName(
            projectTitle = "   \t\n  ",
            chapterNumber = 3,
            suffix = "页漫02",
            extension = "pdf"
        )
        assertEquals("未命名漫画_第03话_页漫02.pdf", fromBlank)

        val fromIllegalOnly = ComicShareHelper.buildComicExportFileName(
            projectTitle = "...///\\\\:::***",
            chapterNumber = 0,
            suffix = "   ",
            extension = ""
        )
        assertEquals("未命名漫画_第00话.png", fromIllegalOnly)
    }

    @Test
    fun buildComicExportFileName_truncatesOverlongTitleAndPreservesExtension() {
        val longChineseTitle = "超长修仙漫画标题测试".repeat(30)
        val longSuffix = "高清长图分卷".repeat(20)

        val fileName = ComicShareHelper.buildComicExportFileName(
            projectTitle = longChineseTitle,
            chapterNumber = 108,
            suffix = longSuffix,
            extension = "webp"
        )

        assertTrue("应保留目标扩展名 .webp", fileName.endsWith(".webp"))
        assertTrue(
            "UTF-8 字节数应严格受限于安全上限，实际=${fileName.toByteArray(Charsets.UTF_8).size}",
            fileName.toByteArray(Charsets.UTF_8).size <= 180
        )
        assertFalse("截断后不应包含路径穿越", fileName.contains(".."))
    }

    // endregion

    // region resolveComicMimeType

    @Test
    fun resolveComicMimeType_mapsAllFiveFormatsAndFallback() {
        assertEquals("image/png", ComicShareHelper.resolveComicMimeType("ch01_strip01.png"))
        assertEquals("image/jpeg", ComicShareHelper.resolveComicMimeType("cover.jpg"))
        assertEquals("image/jpeg", ComicShareHelper.resolveComicMimeType("page_01.jpeg"))
        assertEquals("image/webp", ComicShareHelper.resolveComicMimeType("strip_02.webp"))
        assertEquals("application/pdf", ComicShareHelper.resolveComicMimeType("comic_ch01.pdf"))
        assertEquals(
            "application/vnd.comicbook+zip",
            ComicShareHelper.resolveComicMimeType("volume_01.cbz")
        )
        assertEquals(
            "application/octet-stream",
            ComicShareHelper.resolveComicMimeType("unknown.bin")
        )
        assertEquals(
            "application/octet-stream",
            ComicShareHelper.resolveComicMimeType("no_extension")
        )
        assertEquals(
            "application/octet-stream",
            ComicShareHelper.resolveComicMimeType("   ")
        )
    }

    @Test
    fun resolveComicMimeType_handlesUppercaseMixedCaseAndFullPaths() {
        assertEquals("image/png", ComicShareHelper.resolveComicMimeType("/storage/emulated/0/Pictures/CH01.PNG"))
        assertEquals("image/jpeg", ComicShareHelper.resolveComicMimeType("C:\\Comics\\Cover.JPG"))
        assertEquals("image/jpeg", ComicShareHelper.resolveComicMimeType("/tmp/comics/Page02.JpEg"))
        assertEquals("image/webp", ComicShareHelper.resolveComicMimeType("/data/comic/Strip.WeBp"))
        assertEquals("application/pdf", ComicShareHelper.resolveComicMimeType("/sdcard/Download/Book.PDF"))
        assertEquals(
            "application/vnd.comicbook+zip",
            ComicShareHelper.resolveComicMimeType("/sdcard/Download/v1.0/Issue01.CBZ")
        )
        assertEquals(
            "application/octet-stream",
            ComicShareHelper.resolveComicMimeType("/sdcard/folder.png/no_ext_file")
        )
    }

    // endregion

    // region isSafeExportFile

    @Test
    fun isSafeExportFile_returnsFalseForMissingEmptyDirectoryAndBlankPath() {
        val missingFile = File(tempFolder.root, "not_exists.png")
        assertFalse("不存在的文件应返回 false", ComicShareHelper.isSafeExportFile(missingFile))

        val emptyFile = tempFolder.newFile("empty.png")
        assertEquals(0L, emptyFile.length())
        assertFalse("0 字节空文件应返回 false", ComicShareHelper.isSafeExportFile(emptyFile))

        val directory = tempFolder.newFolder("comic_dir")
        assertFalse("目录应返回 false", ComicShareHelper.isSafeExportFile(directory))

        assertFalse("空路径应返回 false", ComicShareHelper.isSafeExportFile(File("")))
        assertFalse("纯空白路径应返回 false", ComicShareHelper.isSafeExportFile(File("   ")))
    }

    @Test
    fun isSafeExportFile_returnsTrueForValidNonEmptyFile() {
        val validFile = tempFolder.newFile("valid_comic.cbz")
        validFile.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01))

        assertTrue("有效非空普通文件应返回 true", ComicShareHelper.isSafeExportFile(validFile))
    }

    // endregion
}
