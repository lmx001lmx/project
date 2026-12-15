package com.huangguo.drama.comic

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException

@RunWith(RobolectricTestRunner::class)
class ComicShareIntentTest {
    private fun exports(): Pair<File, File> {
        val store = ComicBookStore(RuntimeEnvironment.getApplication().filesDir)
        val raw = writeComicTestPng(store.panelImageFile("proj", "delivery", "p"))
        val page = writeComicTestPng(File(store.exportsDir("proj", "delivery"), "page.png"))
        val panel = ComicPanel("p", 0, visualPrompt = "night", imagePath = raw.path, status = ComicPanelStatus.READY)
        val chapter = ComicChapter("delivery", "proj", 1, "book", panels = listOf(panel))
        val cbz = ComicExporter.exportImagesToCbz(chapter, listOf(page), File(page.parent, "book.cbz"))
        store.saveChapter(chapter.copy(exportedStripPaths = listOf(page.path), exportedVersion = 0, exportedCbzPath = cbz.path))
        return page to cbz
    }

    @Test
    @Config(sdk = [35])
    fun closingTheStreamCanCancelBeforeMediaStorePublication() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        assertTrue(ComicShareHelper.hasLegacyPublicStoragePermission(context))
        val resolver = shadowOf(context.contentResolver)
        val (page, cbz) = exports()
        for ((index, file) in listOf(page, cbz).withIndex()) {
            val collection = if (file == page) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
            resolver.setNextDatabaseIdForInserts(index)
            val uri = Uri.withAppendedPath(collection, (index + 1).toString())
            var closed = false
            val output = object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    closed = true
                }
            }
            resolver.registerOutputStream(uri, output)
            val cancelled = CancellationException("cancel before publication")
            val checkActive: () -> Unit = { if (closed) throw cancelled }
            val thrown = runCatching {
                if (file == page) ComicShareHelper.saveImageToGallery(context, file, checkActive = checkActive)
                else ComicShareHelper.saveDocumentToDownloads(context, file, checkActive = checkActive)
            }.exceptionOrNull()
            assertTrue(thrown === cancelled)
            assertTrue(file.readBytes().contentEquals(output.toByteArray()))
            assertTrue(resolver.updateStatements.none { it.uri == uri })
            assertEquals(1, resolver.deleteStatements.count { it.uri == uri })
            assertTrue(ComicShareHelper.isSafeExportFile(file))
        }
    }

    @Test
    @Config(sdk = [28])
    fun legacyDeliveryRespectsRevocationPreservesExistingFilesAndCleansCancelledCopies() {
        val context = RuntimeEnvironment.getApplication()
        val (page, cbz) = exports()
        for (file in listOf(page, cbz)) {
            fun save(checkActive: () -> Unit = {}) = if (file == page) {
                ComicShareHelper.saveImageToGallery(context, file, checkActive = checkActive)
            } else ComicShareHelper.saveDocumentToDownloads(context, file, checkActive = checkActive)
            shadowOf(context).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            assertTrue(save().exceptionOrNull() is SecurityException)
            shadowOf(context).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            val first = File(save().getOrThrow())
            assertEquals(file.name, first.name)
            first.writeText("existing user file")
            val second = File(save().getOrThrow())
            assertEquals("${file.nameWithoutExtension} (2).${file.extension}", second.name)
            assertEquals("existing user file", first.readText())
            assertTrue(file.readBytes().contentEquals(second.readBytes()))
            val dir = checkNotNull(first.parentFile)
            val before = checkNotNull(dir.list()).toSet()
            val cancelled = CancellationException("cancel after copy")
            val thrown = runCatching {
                save {
                    if (dir.listFiles().orEmpty().any { it.name.endsWith(".tmp") && it.length() > 0L }) throw cancelled
                }
            }.exceptionOrNull()
            assertTrue(thrown === cancelled)
            assertEquals(before, checkNotNull(dir.list()).toSet())
            shadowOf(context).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            assertTrue(save().exceptionOrNull() is SecurityException)
            assertTrue(ComicShareHelper.isSafeExportFile(file))
            assertEquals(before, checkNotNull(dir.list()).toSet())
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun grantsOnlyCachedCopiesOfCurrentExportsFromOneChapter() {
        val context = RuntimeEnvironment.getApplication()
        val store = ComicBookStore(context.filesDir)
        fun prepare(id: String): File {
            val raw = writeComicTestPng(store.panelImageFile("proj", id, "p"))
            val page = writeComicTestPng(File(store.exportsDir("proj", id), "$id.png"))
            val panel = ComicPanel("p", 0, visualPrompt = "night", imagePath = raw.path, status = ComicPanelStatus.READY)
            store.saveChapter(ComicChapter(id, "proj", 1, "book", panels = listOf(panel), exportedVersion = 0,
                exportedStripPaths = listOf(page.path)))
            return page
        }
        val first = prepare("one")
        val other = prepare("two")
        assertTrue(ComicShareHelper.buildShareIntent(context, listOf(first, other)).isFailure)
        assertTrue(runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", first) }.isFailure)
        val chooser = ComicShareHelper.buildShareIntent(context, listOf(first)).getOrThrow()
        val send = checkNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = checkNotNull(send.clipData).getItemAt(0).uri
        assertEquals("comic_share", uri.pathSegments.first())
        assertEquals(uri, send.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
        val copy = File(context.cacheDir, uri.pathSegments.joinToString("/"))
        assertTrue(copy.readBytes().contentEquals(first.readBytes()))
        store.renameChapter("proj", "one", "changed")
        assertTrue(ComicShareHelper.buildShareIntent(context, listOf(first)).isFailure)
    }
}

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
    fun longNamesKeepDistinctPagesSubepisodesAndBranchesWithIdenticalLabels() {
        val branch = ComicChapter("one", "project", 3, "title", parentChapterNumber = 3,
            subEpisodeIndex = 2, subEpisodeTotal = 3, isPrimaryEdition = false, editionLabel = "修订版".repeat(6))
        fun name(chapter: ComicChapter, page: String) = ComicShareHelper.buildComicExportFileName(
            "长篇小说".repeat(20), 3, page, "png", ComicShareHelper.buildChapterExportTag(chapter))
        val first = name(branch, "P01")
        assertEquals(first, name(branch, "P01"))
        assertTrue(first.contains("第03话-分02_"))
        val names = listOf(first, name(branch, "P02"), name(branch.copy(id = "two"), "P01"),
            name(branch.copy(subEpisodeIndex = 3), "P01"))
        assertEquals(4, names.distinct().size)
        assertTrue(names.all { it.toByteArray().size <= 180 && (it.endsWith("_P01.png") || it.endsWith("_P02.png")) })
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
    fun onlyCurrentAllowlistedOutputsMayBeShared() {
        val validFile = tempFolder.newFile("valid_comic.cbz")
        validFile.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01))

        assertFalse(ComicShareHelper.isSafeExportFile(validFile))
        val store = ComicBookStore(tempFolder.root)
        val raw = writeComicTestPng(store.panelImageFile("proj", "ch", "p"))
        val page = writeComicTestPng(File(store.exportsDir("proj", "ch"), "strip.png"))
        val panel = ComicPanel("p", 0, visualPrompt = "night", imagePath = raw.path, status = ComicPanelStatus.READY)
        val chapter = ComicChapter("ch", "proj", 1, "book", panels = listOf(panel))
        val cbz = ComicExporter.exportImagesToCbz(chapter, listOf(page), File(page.parent, "chapter.cbz"))
        store.saveChapter(chapter.copy(exportedStripPaths = listOf(page.path), exportedVersion = 0, exportedCbzPath = cbz.path))
        assertTrue(ComicShareHelper.isSafeExportFile(page))
        assertTrue(ComicShareHelper.isSafeExportFile(cbz))
        assertFalse(ComicShareHelper.isSafeExportFile(raw))
        assertFalse(ComicShareHelper.isSafeExportFile(File(checkNotNull(page.parentFile).parent, "chapter.json")))
        store.renameChapter("proj", "ch", "updated")
        assertFalse(ComicShareHelper.isSafeExportFile(page))
        assertFalse(ComicShareHelper.isSafeExportFile(cbz))
    }

    // endregion
}
