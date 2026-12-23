package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.media.StorageSpaceGuard
import com.huangguo.drama.media.moveFileAtomically
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicDeepAuditWavesRegressionTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun writePng(file: File, color: Int = Color.rgb(42, 120, 200), w: Int = 32, h: Int = 32): File {
        file.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(color)
        FileOutputStream(file).use { out ->
            check(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        bmp.recycle()
        return file
    }

    @Test
    fun corruptedComicBibleThrowsExplicitExceptionAndCrossProjectProtectionExcludesSelf() {
        val storeDir = temp.newFolder("bible_root")
        val bibleStore = ComicBibleStore(storeDir)
        val p1Img = writePng(File(storeDir, "agent_comics/p1/bible_media/char1.png"))
        val p2Img = writePng(File(storeDir, "agent_comics/p2/bible_media/char2.png"))
        bibleStore.saveBible(
            ComicBibleState(
                projectId = "p1",
                characters = listOf(ComicCharacterBibleEntry("女主", frontPortraitPath = p1Img.absolutePath))
            )
        )
        bibleStore.saveBible(
            ComicBibleState(
                projectId = "p2",
                characters = listOf(ComicCharacterBibleEntry("男主", frontPortraitPath = p2Img.absolutePath))
            )
        )

        val protectedWhenDeletingP1 = bibleStore.allProtectedCanonicalPathsForAllProjects(excludedProjectId = "p1")
        assertTrue(p2Img.canonicalPath in protectedWhenDeletingP1)
        assertFalse(p1Img.canonicalPath in protectedWhenDeletingP1)

        File(storeDir, "agent_comics/p1/comic_bible.json").writeText("{corrupt_json")
        assertTrue(runCatching { bibleStore.loadBible("p1") }.exceptionOrNull() is CorruptedComicBibleException)
        assertTrue(runCatching { bibleStore.archiveBible("p1") }.exceptionOrNull() is CorruptedComicBibleException)
        assertTrue(runCatching { bibleStore.allProtectedCanonicalPaths("p1") }.exceptionOrNull() is CorruptedComicBibleException)

        bibleStore.deleteBible("p1")
        assertFalse(File(storeDir, "agent_comics/p1/comic_bible.json").exists())
    }

    @Test
    fun comicHistoryRejectsCorruptedUndoStackAndRecoversPendingTransactionOnReload() {
        val store = ComicBookStore(temp.root)
        val img = writePng(store.panelImageFile("proj", "ch1", "p1"))
        val initial = store.saveChapter(
            ComicChapter(
                id = "ch1",
                projectId = "proj",
                chapterNumber = 1,
                title = "初章",
                sourceNovelText = "“站住。”林晚回头。",
                panels = listOf(
                    ComicPanel(
                        id = "p1",
                        panelIndex = 0,
                        visualPrompt = "street at dusk",
                        status = ComicPanelStatus.READY,
                        imagePath = img.absolutePath,
                        bubbles = listOf(ComicSpeechBubble("b1", "林晚", "站住。"))
                    )
                )
            )
        )
        val updated = store.updateContinuity(initial, "林晚换穿青色长衫")
        assertEquals("林晚换穿青色长衫", updated.continuityNotes)

        // The last undo is already deleted when the first redo cannot be installed.
        val snapshotsDir = File(temp.root, "agent_comics/proj/ch1/snapshots")
        val failing = ComicBookStore(temp.root) { src, dest ->
            if (dest.name == "redo_stack.json") throw IOException("redo unavailable")
            moveFileAtomically(src, dest)
        }
        assertTrue(runCatching { failing.undoChapter("proj", "ch1", updated) }.exceptionOrNull() is IOException)
        val pending = File(snapshotsDir, "pending_tx.json")
        assertTrue(pending.isFile)
        assertFalse(File(snapshotsDir, "undo_stack.json").exists())
        assertFalse(File(snapshotsDir, "redo_stack.json").exists())
        val reopened = ComicBookStore(temp.root)
        val undone = checkNotNull(reopened.loadChapter("proj", "ch1"))
        assertEquals("", undone.continuityNotes)
        assertTrue(reopened.canRedo("proj", "ch1"))
        assertFalse(reopened.canUndo("proj", "ch1"))
        assertFalse(pending.exists())

        // Fidelity recheck with stale snapshot must fail, matching live source succeeds
        assertTrue(runCatching {
            store.recheckChapterFidelity("proj", "ch1", expectedChapter = updated)
        }.isFailure)
        val checked = checkNotNull(store.recheckChapterFidelity("proj", "ch1", expectedChapter = undone))
        assertNotNull(checked.fidelityReport)

        // Corrupt undo stack -> explicit CorruptedComicHistoryException instead of silent empty stack
        File(snapshotsDir, "undo_stack.json").writeText("not-json")
        assertTrue(runCatching {
            store.undoChapter("proj", "ch1", checked)
        }.exceptionOrNull() is CorruptedComicHistoryException)
    }

    @Test
    fun undoIsAllOldBeforeJournalOrAllNewAtEveryRecordBoundary() {
        for (point in listOf("pending_tx.json", "undo_stack.json", "redo_stack.json", "chapter.json", "after_chapter")) {
            val root = temp.newFolder(point)
            val store = ComicBookStore(root)
            val initial = store.saveChapter(ComicChapter("ch", "p", 1, "初章"))
            val first = store.updateContinuity(initial, "一")
            val second = store.updateContinuity(first, "二")
            val failing = ComicBookStore(root) { src, dest ->
                if (dest.name == point) throw IOException(point)
                moveFileAtomically(src, dest)
                if (point == "after_chapter" && dest.name == "chapter.json") throw IOException(point)
            }
            assertEquals(point, runCatching { failing.undoChapter("p", "ch", second) }.exceptionOrNull()?.message)
            val pending = File(root, "agent_comics/p/ch/snapshots/pending_tx.json")
            val committed = point != "pending_tx.json"
            assertEquals(committed, pending.isFile)
            val reopened = ComicBookStore(root)
            // History may be queried before the chapter is opened.
            assertEquals(committed, reopened.canRedo("p", "ch"))
            assertFalse(pending.exists())
            assertEquals(if (committed) 1 else 2, reopened.listSnapshots("p", "ch").size)
            val live = checkNotNull(reopened.loadChapter("p", "ch"))
            assertEquals(if (committed) "一" else "二", live.continuityNotes)
            assertEquals(second.contentVersion + (if (committed) 1L else 0L), live.contentVersion)
            val restored = if (committed) checkNotNull(reopened.redoChapter("p", "ch", live)) else live
            assertEquals("二", restored.continuityNotes)
            assertFalse(reopened.canRedo("p", "ch"))
            assertEquals(2, reopened.listSnapshots("p", "ch").size)
        }
    }

    @Test
    fun newEditsAndDrawingsAfterUndoRetireOnlyTheAbandonedRedoBranch() {
        val picked = writePng(File(temp.root, "picked.png"), Color.RED)
        for (edit in listOf("title", "direction", "publication", "history", "gallery", "redraw", "batch")) {
            val root = temp.newFolder(edit)
            val store = ComicBookStore(root)
            val image = writePng(store.panelImageFile("p", "ch", "panel"))
            val original = store.saveChapter(ComicChapter("ch", "p", 1, "初章", panels = listOf(
                ComicPanel("panel", 0, visualPrompt = "雨", status = ComicPanelStatus.READY,
                    imagePath = image.path, historyImagePaths = listOf(picked.path)))))
            val prior = store.updateContinuity(original, "仍要保留")
            val abandoned = store.updateContinuity(prior, "旧分支")
            val undone = checkNotNull(store.undoChapter("p", "ch", abandoned))
            val live = checkNotNull(store.updateReadingProgress("p", "ch", 1, listOf(1), undone))
            assertEquals(live, store.renameChapter("p", "ch", " 初章 ", live))
            assertTrue(edit, store.canRedo("p", "ch"))
            val saved = checkNotNull(when (edit) {
                "title" -> store.renameChapter("p", "ch", "新标题", live)
                "direction" -> store.updateReadingDirection("p", "ch", ComicReadingDirection.RTL, live)
                "publication" -> store.updatePublicationSettings("p", "ch", "署名", true, live)
                "history" -> store.revertPanelRevision("p", "ch", "panel", picked.path, live)
                "gallery" -> store.replacePanelImageFromFile("p", "ch", "panel", picked, live)
                else -> {
                    val batch = if (edit == "batch") ComicBatchGuard(live.id,
                        ComicBatchRevision(live.createdAtMs, live.contentVersion), "a".repeat(32)) else null
                    val task = store.beginTask("p", "ch", batch = batch, expectedChapter = live)
                    try {
                        val panel = live.panels.single()
                        val fresh = writePng(File(store.stagingDir(task), "new.png"), Color.GREEN)
                        store.commitPanel(task, panel, panel.copy(revision = panel.revision + 1,
                            imagePath = fresh.path, historyImagePaths = emptyList()))
                        store.current(task).also {
                            assertEquals(batch?.batchId.orEmpty(), it.lastProductionBatchId)
                            assertNotEquals(image.path, it.panels.single().imagePath)
                        }
                    } finally {
                        store.finishTask(task)
                    }
                }
            })
            assertTrue(edit, saved.contentVersion > live.contentVersion)
            val reopened = ComicBookStore(root)
            assertFalse(edit, reopened.canRedo("p", "ch"))
            assertNull(edit, reopened.redoChapter("p", "ch", saved))
            assertEquals(edit, saved, reopened.loadChapter("p", "ch"))
            assertEquals(edit, "仍要保留", saved.continuityNotes)
            // Per-panel drawing keeps earlier undo entries but does not add one per frame.
            val drawing = edit == "batch" || edit == "redraw"
            assertEquals(edit, if (drawing) 1 else 2, reopened.listSnapshots("p", "ch").size)
            val back = checkNotNull(reopened.undoChapter("p", "ch", saved))
            assertEquals(edit, if (drawing) original.continuityNotes else prior.continuityNotes, back.continuityNotes)
            assertEquals(edit, original.panels, back.panels)
            val forward = checkNotNull(reopened.redoChapter("p", "ch", back))
            assertTrue(edit, ComicExporter.isDecodableImage(File(forward.panels.single().imagePath)))
            assertEquals(edit, saved.includeCoverPage, forward.includeCoverPage)
            assertEquals(edit, saved.title, forward.title)
            assertEquals(edit, saved.continuityNotes, forward.continuityNotes)
            assertEquals(edit, saved.panels, forward.panels)
            assertEquals(edit, saved.authorName, forward.authorName)
            assertEquals(edit, saved.readingDirection, forward.readingDirection)
        }
    }

    @Test
    fun firstRevisionCanPublishMultipleHistoryImagesWithoutOverwritingMedia() {
        val store = ComicBookStore(temp.root)
        val oldImage = writePng(store.panelImageFile("p", "ch", "panel"), Color.RED)
        val original = store.saveChapter(ComicChapter("ch", "p", 1, "初章", panels = listOf(
            ComicPanel("panel", 0, visualPrompt = "雨", status = ComicPanelStatus.READY,
                imagePath = oldImage.path))))
        val task = store.beginTask("p", "ch", expectedChapter = original)
        try {
            val staging = store.stagingDir(task)
            val history = listOf(writePng(File(staging, "first.png"), Color.GREEN),
                writePng(File(staging, "second.png"), Color.BLUE))
            val fresh = writePng(File(staging, "new.png"), Color.WHITE)
            val panel = original.panels.single()
            store.commitPanel(task, panel, panel.copy(revision = 1, imagePath = fresh.path,
                historyImagePaths = history.map { it.path }))
            val saved = store.current(task)
            val result = saved.panels.single()
            val paths = result.historyImagePaths + result.imagePath
            assertEquals(4, paths.distinct().size)
            assertTrue(paths.all { ComicExporter.isDecodableImage(File(it)) })
            assertTrue(oldImage.path in result.historyImagePaths)
            assertEquals(saved, ComicBookStore(temp.root).loadChapter("p", "ch"))
        } finally {
            store.finishTask(task)
        }
    }

    @Test
    fun legacyHistoryRecoversOnlyForTheOriginalChapterAndNeverRecreatesADeletedFile() {
        val store = ComicBookStore(temp.root)
        val original = store.saveChapter(ComicChapter("ch", "p", 1, "初章", createdAtMs = 10))
        val failing = ComicBookStore(temp.root) { src, dest ->
            if (dest.name == "chapter.json") throw IOException("full")
            moveFileAtomically(src, dest)
        }
        assertEquals("full", runCatching { failing.updateContinuity(original, "新承接") }.exceptionOrNull()?.message)
        val chapter = File(temp.root, "agent_comics/p/ch/chapter.json")
        val pending = File(chapter.parentFile, "snapshots/pending_tx.json")
        val record = kotlinx.serialization.json.Json.parseToJsonElement(pending.readText()) as kotlinx.serialization.json.JsonObject
        assertTrue("previousChapterDigest" in record)
        pending.writeText(kotlinx.serialization.json.JsonObject(record - "previousChapterDigest").toString())
        val bytes = chapter.readBytes()
        assertTrue(chapter.delete())
        assertTrue(runCatching { store.loadChapter("p", "ch") }.exceptionOrNull() is CorruptedComicHistoryException)
        assertFalse(chapter.exists())
        chapter.writeText(kotlinx.serialization.json.Json.encodeToString(ComicChapter.serializer(), original.copy(createdAtMs = 11)))
        assertTrue(runCatching { store.loadChapter("p", "ch") }.exceptionOrNull() is CorruptedComicHistoryException)
        assertTrue(pending.isFile)
        chapter.writeBytes(bytes)
        assertEquals("新承接", ComicBookStore(temp.root).loadChapter("p", "ch")?.continuityNotes)
        assertFalse(pending.exists())
        assertEquals("", store.undoChapter("p", "ch")?.continuityNotes)
    }

    @Test
    fun journalOwnsReplacementMediaAndCannotOverwriteAnotherEdition() {
        val store = ComicBookStore(temp.root)
        val old = writePng(store.panelImageFile("p", "ch", "p1"))
        val new = writePng(File(temp.root, "picked.png"), Color.RED)
        val chapter = store.saveChapter(ComicChapter("ch", "p", 1, "初章", panels = listOf(
            ComicPanel("p1", 0, visualPrompt = "rain", status = ComicPanelStatus.READY, imagePath = old.path))))
        val failing = ComicBookStore(temp.root) { src, dest ->
            if (dest.name == "chapter.json") throw IOException("chapter full")
            moveFileAtomically(src, dest)
        }
        assertEquals("chapter full", runCatching {
            failing.replacePanelImageFromFile("p", "ch", "p1", new, chapter)
        }.exceptionOrNull()?.message)
        val pending = File(temp.root, "agent_comics/p/ch/snapshots/pending_tx.json")
        val journal = pending.readBytes()
        val reopened = ComicBookStore(temp.root)
        val replaced = checkNotNull(reopened.loadChapter("p", "ch"))
        val media = File(replaced.panels.single().imagePath)
        assertNotEquals(old.path, media.path)
        assertTrue(new.readBytes().contentEquals(media.readBytes()))
        val undone = checkNotNull(reopened.undoChapter("p", "ch", replaced))
        assertEquals(old.path, undone.panels.single().imagePath)
        assertTrue(media.canonicalPath in reopened.allMediaPaths())
        val redo = File(pending.parentFile, "redo_stack.json")
        val originalRedo = redo.readBytes()
        redo.writeText("{damaged")
        assertTrue(runCatching { reopened.updateContinuity(undone, "新编辑") }.exceptionOrNull() is CorruptedComicHistoryException)
        assertEquals("{damaged", redo.readText())
        assertFalse(pending.exists())
        redo.writeBytes(originalRedo)
        pending.writeBytes(journal)
        assertTrue(runCatching { reopened.loadChapter("p", "ch") }.exceptionOrNull() is CorruptedComicHistoryException)
        assertTrue(pending.isFile)
        assertTrue(redo.readBytes().contentEquals(originalRedo))
        assertTrue(pending.delete())
        assertEquals(undone, reopened.loadChapter("p", "ch"))
        assertEquals(media.path, reopened.redoChapter("p", "ch", undone)?.panels?.single()?.imagePath)
    }

    @Test
    fun primaryElectionReconcilesInterruptedIntentAndPreventsDuplicatePrimaries() {
        val store = ComicBookStore(temp.root)
        val img = writePng(store.panelImageFile("proj", "orig", "p1"))
        val orig = store.saveChapter(
            ComicChapter(
                id = "orig",
                projectId = "proj",
                chapterNumber = 1,
                title = "第一话",
                isPrimaryEdition = true,
                panels = listOf(ComicPanel("p1", 0, visualPrompt = "rain", status = ComicPanelStatus.READY, imagePath = img.path))
            )
        )
        val branch = store.branchEdition(orig)
        val sub = store.saveChapter(orig.copy(id = "sub1", parentChapterNumber = 1, subEpisodeIndex = 1))
        val root = File(temp.root, "agent_comics/proj")
        val branchFile = File(root, "${branch.id}/chapter.json")
        val failing = ComicBookStore(temp.root) { src, dest ->
            if (dest == branchFile) throw IOException("promotion failed")
            moveFileAtomically(src, dest)
        }
        assertEquals("promotion failed", runCatching {
            failing.setPrimaryEdition("proj", branch.id, branch)
        }.exceptionOrNull()?.message)
        val intent = root.listFiles()!!.single { it.name.startsWith(".primary_") }
        val originalIntent = intent.readBytes()
        val originalBranch = branchFile.readBytes()
        val demotedFile = File(root, "orig/chapter.json")
        assertTrue(demotedFile.readText().contains("\"isPrimaryEdition\": false"))
        val reopened = ComicBookStore(temp.root)
        intent.writeText("{damaged")
        assertTrue(runCatching { reopened.listChapters("proj") }.exceptionOrNull() is IOException)
        assertTrue(intent.isFile)
        intent.writeBytes(originalIntent)
        branchFile.writeText("{unreadable")
        assertTrue(runCatching { reopened.normalizePrimaryEditions("proj") }.exceptionOrNull() is IOException)
        assertTrue(intent.isFile)
        branchFile.writeBytes(originalBranch)
        val reloaded = reopened.listChapters("proj")
        assertFalse(intent.exists())
        assertEquals(setOf(sub.id, branch.id), reloaded.filter { it.isPrimaryEdition }.map { it.id }.toSet())
        assertEquals(sub, reopened.loadChapter("proj", sub.id))
        assertEquals(0, reopened.normalizePrimaryEditions("proj"))

        // Normalization with an explicit preference uses the same journal, including target deletion.
        val failNormalize = ComicBookStore(temp.root) { src, dest ->
            if (dest == demotedFile) throw IOException("normalization failed")
            moveFileAtomically(src, dest)
        }
        assertEquals("normalization failed", runCatching {
            failNormalize.normalizePrimaryEditions("proj", orig.id)
        }.exceptionOrNull()?.message)
        assertTrue(intent.isFile)
        assertTrue(demotedFile.delete())
        assertTrue(checkNotNull(reopened.loadChapter("proj", branch.id)).isPrimaryEdition)
        assertFalse(intent.exists())
        assertEquals(0, reopened.normalizePrimaryEditions("proj"))
    }

    @Test
    fun layeredExportStripsPiiAndInternalPromptsAndHonorsExportWidth() {
        val store = ComicBookStore(temp.root)
        val img = writePng(store.panelImageFile("proj", "ch1", "p1"))
        val secretNovel = "SECRET_RAW_NOVEL_TEXT_DO_NOT_LEAK"
        val secretPrompt = "SECRET_VISUAL_PROMPT_DO_NOT_LEAK"
        val ch = store.saveChapter(
            ComicChapter(
                id = "ch1",
                projectId = "proj",
                chapterNumber = 1,
                title = "保密测试",
                format = ComicFormat.MANGA_PAGE,
                sourceNovelText = secretNovel,
                continuityNotes = "SECRET_CONTINUITY_NOTE",
                lastProductionBatchId = "SECRET_BATCH_ID",
                panels = listOf(
                    ComicPanel(
                        id = "p1",
                        panelIndex = 0,
                        visualPrompt = secretPrompt,
                        repairPrompt = "SECRET_REPAIR_PROMPT",
                        status = ComicPanelStatus.READY,
                        imagePath = img.absolutePath,
                        bubbles = listOf(ComicSpeechBubble("b1", "角色甲", "你好世界"))
                    )
                ),
                pages = listOf(ComicPage(0, ComicPageLayoutTemplate.GRID_2X2, listOf("p1")))
            )
        )
        val outZip = File(temp.root, "layered.zip")
        val cfg = ComicBookPublishConfig(exportWidthPx = 800, exportFormat = ComicExportFormat.PNG)
        ComicPublishExporter.exportLayeredZip(listOf(ch), ComicPageRenderer(), outZip, cfg)

        ZipFile(outZip).use { zf ->
            val meta = zf.getInputStream(zf.getEntry("bubbles_and_chapters.json")).bufferedReader().readText()
            assertFalse(meta.contains(secretNovel))
            assertFalse(meta.contains(secretPrompt))
            assertFalse(meta.contains("SECRET_CONTINUITY_NOTE"))
            assertFalse(meta.contains("SECRET_BATCH_ID"))
            assertFalse(meta.contains("SECRET_REPAIR_PROMPT"))
            assertFalse(meta.contains(img.absolutePath))
            assertTrue(meta.contains("raw_panels/"))
            assertTrue(meta.contains("pages/"))
            assertTrue(meta.contains("你好世界"))
        }
    }

    @Test
    fun editableBundleSupportsChunkedManifestPreservesSettingsAndRollsBackJournalOnCrash() {
        val srcDir = temp.newFolder("src_bundle")
        val srcStore = ComicBookStore(srcDir)
        val imgs = (1..3).map { idx ->
            val img = writePng(srcStore.panelImageFile("p_src", "c$idx", "p1"), color = Color.rgb(idx * 50, 80, 90))
            srcStore.saveChapter(
                ComicChapter(
                    id = "c$idx",
                    projectId = "p_src",
                    chapterNumber = idx,
                    title = "第${idx}话 · 超长分块测试",
                    sourceNovelText = "长文本填充".repeat(120),
                    panels = listOf(ComicPanel("p1", 0, visualPrompt = "scene $idx", status = ComicPanelStatus.READY, imagePath = img.path))
                )
            )
        }
        assertEquals(3, imgs.size)
        val savedSettings = ComicProductionSettings(
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.GUOFENG_INK,
            readingDirection = ComicReadingDirection.RTL,
            targetPanelCount = 10,
            maxBudgetCny = 15.0
        )
        srcStore.saveProductionSettings("p_src", savedSettings)

        val bundleZip = File(temp.root, "chunked.hgcomic.zip")
        // A single chapter must fit; then force one chapter per entry using the real serialized size.
        val tooSmall = runCatching {
            ComicPublishExporter.exportEditableProjectBundle("p_src", srcStore, bundleZip, maxJsonChunkBytes = 1024L)
        }.exceptionOrNull()
        assertTrue(tooSmall is IllegalArgumentException && tooSmall.message.orEmpty().contains("单话"))
        assertFalse(bundleZip.exists())
        val json = kotlinx.serialization.json.Json { encodeDefaults = true; prettyPrint = true }
        val maxBytes = imgs.maxOf { chapter ->
            json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ComicChapter.serializer()), listOf(chapter))
                .toByteArray().size.toLong()
        }
        ComicPublishExporter.exportEditableProjectBundle("p_src", srcStore, bundleZip, maxJsonChunkBytes = maxBytes)
        ZipFile(bundleZip).use { zf ->
            assertNull(zf.getEntry("chapters.json"))
            assertNotNull(zf.getEntry("chapters_manifest.json"))
            for (i in 0..2) {
                val entry = checkNotNull(zf.getEntry("chapters/ch_00$i.json"))
                assertTrue(entry.size in 1L..maxBytes)
            }
            assertNotNull(zf.getEntry("production_settings.json"))
        }

        // Use the real compressed size including ZIP headers and directory, not the much
        // larger sum of uncompressed JSON and images. A failed rewrite must keep both files.
        val previousBytes = bundleZip.readBytes()
        val sidecar = ComicPublishManifest.manifestFileFor(bundleZip)
        val previousManifest = sidecar.readBytes()
        fun rewrite(limit: Long) = ComicPublishExporter.exportEditableProjectBundle(
            "p_src", srcStore, bundleZip, maxJsonChunkBytes = maxBytes, maxArchiveBytes = limit
        )
        val overflow = runCatching { rewrite(previousBytes.size.toLong() - 1) }.exceptionOrNull()
        assertTrue(overflow?.message.orEmpty().contains("导入大小上限"))
        assertTrue(previousBytes.contentEquals(bundleZip.readBytes()))
        assertTrue(previousManifest.contentEquals(sidecar.readBytes()))
        assertEquals(previousBytes.size.toLong(), rewrite(previousBytes.size.toLong()).length())

        val dstDir = temp.newFolder("dst_bundle")
        val dstStore = ComicBookStore(dstDir)
        val priorProbe = StorageSpaceGuard.availableBytesProvider
        val validZip = bundleZip.readBytes()
        val validManifest = sidecar.readBytes()
        try {
            val relativeTarget = File("missing-storage-probe-${System.nanoTime()}/nested")
            val existingParent = StorageSpaceGuard.resolveExistingDirectory(relativeTarget)
            assertTrue(existingParent.isAbsolute)
            assertTrue(existingParent.isDirectory)
            StorageSpaceGuard.availableBytesProvider = { probe ->
                assertEquals(existingParent, probe)
                1024L
            }
            assertEquals(1024L, StorageSpaceGuard.getAvailableBytes(relativeTarget))
            StorageSpaceGuard.availableBytesProvider = { 0L }
            val noRoom = runCatching { rewrite(validZip.size.toLong()) }.exceptionOrNull()
            assertTrue(noRoom?.message.orEmpty().contains("空间不足"))
            assertTrue(validZip.contentEquals(bundleZip.readBytes()))
            assertTrue(validManifest.contentEquals(sidecar.readBytes()))
            StorageSpaceGuard.availableBytesProvider = { 32L * 1024 * 1024 }
            val cannotExtract = runCatching {
                ComicPublishExporter.importEditableProjectBundle(bundleZip, "p_dst", dstStore)
            }.exceptionOrNull()
            assertTrue(cannotExtract?.message.orEmpty().contains("空间不足"))
            assertTrue(dstStore.listChapters("p_dst").isEmpty())
            assertNull(dstStore.loadProductionSettings("p_dst"))
        } finally {
            StorageSpaceGuard.availableBytesProvider = priorProbe
        }
        val imported = ComicPublishExporter.importEditableProjectBundle(bundleZip, "p_dst", dstStore)
        assertEquals(3, imported)
        assertEquals(3, dstStore.listChapters("p_dst").size)
        assertEquals(savedSettings, dstStore.loadProductionSettings("p_dst"))

        // Conflicting chapters.json + chapters_manifest.json must be rejected
        val conflictZip = File(temp.root, "conflict.hgcomic.zip")
        ZipFile(bundleZip).use { input ->
            ZipOutputStream(conflictZip.outputStream()).use { out ->
                for (entry in input.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    input.getInputStream(entry).copyTo(out)
                    out.closeEntry()
                }
                out.putNextEntry(ZipEntry("chapters.json"))
                out.write("[]".toByteArray())
                out.closeEntry()
            }
        }
        assertTrue(runCatching { ComicPublishExporter.importEditableProjectBundle(conflictZip, "p_dst2", dstStore) }.isFailure)

        // Crash recovery test: orphan journal removes newly created partial files & restores previous bible
        val crashStore = ComicBookStore(temp.newFolder("crash_bundle"))
        val keptImg = writePng(crashStore.panelImageFile("p_crash", "kept", "p1"))
        val kept = crashStore.saveChapter(
            ComicChapter(
                id = "kept",
                projectId = "p_crash",
                chapterNumber = 1,
                title = "已有",
                panels = listOf(ComicPanel("p1", 0, visualPrompt = "ok", status = ComicPanelStatus.READY, imagePath = keptImg.path))
            )
        )
        val ghostDir = File(crashStore.rootFilesDir, "agent_comics/p_crash/import_ghost")
        val ghostJson = File(ghostDir, "chapter.json").apply { parentFile?.mkdirs(); writeText("{broken_partial") }
        val bibleFile = File(crashStore.rootFilesDir, "agent_comics/p_crash/comic_bible.json").apply {
            parentFile?.mkdirs()
            writeText("{\"projectId\":\"p_crash\"}")
        }
        bibleFile.writeText("{\"projectId\":\"p_crash\",\"seriesSeed\":999}")
        val journalDir = File(crashStore.rootFilesDir, "agent_comics/.bundle_imports/p_crash").apply { mkdirs() }
        File(journalDir, "dead_tx.json").writeText(
            """{"projectId":"p_crash","createdPaths":["${ghostJson.absolutePath.replace("\\", "\\\\")}"],"createdDirs":["${ghostDir.absolutePath.replace("\\", "\\\\")}"],"bibleFilePath":"${bibleFile.absolutePath.replace("\\", "\\\\")}","hadBibleBefore":true,"previousBibleContent":"{\"projectId\":\"p_crash\"}","createdSettingsPath":null}"""
        )
        val recovered = crashStore.listChapters("p_crash")
        assertEquals(listOf(kept), recovered)
        assertFalse(ghostJson.exists())
        assertTrue(bibleFile.readText().contains("\"p_crash\"") && !bibleFile.readText().contains("999"))
    }

    @Test
    fun planSkipsCompletedBranchesAndMotionDerivativesWithoutChangingThePrimary() {
        val ep = Episode("one", "project", 1, "初雪", "山中初雪")
        val derived = ep.copy(id = "motion", episodeNumber = 2, synopsis = "  ")
        val settings = ComicProductionSettings()
        val panel = ComicPanel("panel", 0, visualPrompt = "雪", status = ComicPanelStatus.READY,
            imagePath = writePng(File(temp.root, "snow.png")).absolutePath)
        val main = ComicChapter("a", "project", 1, ep.title, sourceNovelText = ep.synopsis,
            artStyle = ComicArtStyle.MANHWA_PAINTED, panels = listOf(panel))
        val branch = main.copy(id = "b", isPrimaryEdition = false, artStyle = settings.artStyle)
        val library = listOf(main, branch, branch.copy(id = "c"))
        val plan = ComicBookPlanner.buildBookProductionPlan("project", listOf(ep), library, productionSettings = settings)
        val part = plan.items.single().subEpisodes.single()
        assertEquals(listOf("b", "c"), part.completedBranchIds)
        assertTrue(part.existingChapterId.isEmpty())
        assertEquals(0, plan.pendingEpisodes)
        assertTrue(ComicBookPlanner.buildPendingBatchInputs("project", listOf(ep), library, listOf(1), settings).isEmpty())
        assertTrue(main.isPrimaryEdition)
        assertFalse(branch.isPrimaryEdition)
    }

    @Test
    fun emptyEpisodesContributeNeitherCoverageNorPriceAndNeverEnterTheBatch() {
        val empty = Episode("empty", "p", 1, "空章", " \n\t", sourceNovelText = "\r\n")
        val valid = Episode("valid", "p", 2, "雨夜", "灯火未熄。")
        val settings = ComicProductionSettings(targetPanelCount = 6)
        fun plan(episodes: List<Episode>) = ComicBookPlanner.buildBookProductionPlan(
            "p", episodes, emptyList(), costPerPanelCny = 0.5, productionSettings = settings)
        val episodes = listOf(empty, valid)
        val result = plan(episodes)
        val baseline = plan(listOf(valid))
        assertEquals(1, result.totalBookEpisodes)
        assertEquals(1, result.pendingEpisodes)
        assertEquals(0, result.coveredEpisodes)
        assertEquals(0, result.items.first().pendingSubEpisodes)
        assertEquals(0, result.items.first().estimatedPanels)
        assertEquals(baseline.totalEstimatedCostCny, result.totalEstimatedCostCny, 0.0)
        assertEquals(baseline.suggestedBatches, result.suggestedBatches)
        assertEquals(2, ComicBookPlanner.buildPendingBatchInputs("p", episodes, emptyList(), listOf(1, 2), settings).single().chapterNumber)
        assertTrue(plan(listOf(empty)).suggestedBatches.isEmpty())
    }

    @Test
    fun selectedProductionIgnoresPriceAndLegacyCapsButChecksManuscriptAndSettings() {
        val first = Episode("first", "p", 1, "初雪", "雪落无声。")
        val second = Episode("second", "p", 2, "雨夜", "灯火未熄。")
        val settings = ComicProductionSettings(targetPanelCount = 6)
        val confirmed = ComicBookPlanner.buildBookProductionPlan("p", listOf(first, second), emptyList(),
            costPerPanelCny = 0.5, productionSettings = settings.copy(maxBudgetCny = 1.0))
        fun latest(episode: Episode = second, options: ComicProductionSettings = settings) =
            ComicBookPlanner.buildBookProductionPlan("p", listOf(episode), emptyList(),
                costPerPanelCny = 1.5, productionSettings = options)
        val selected = listOf(2)
        assertTrue(latest().matchesSelectedProduction(confirmed, selected))
        assertFalse(latest(second.copy(synopsis = "灯火已熄。")).matchesSelectedProduction(confirmed, selected))
        assertFalse(latest(options = settings.copy(enableQualityGate = true)).matchesSelectedProduction(confirmed, selected))
        assertFalse(latest().matchesSelectedProduction(confirmed, listOf(1, 2)))
        assertFalse(latest().matchesSelectedProduction(confirmed.copy(projectId = "other"), selected))
    }

    @Test
    fun recordedAutomaticAndMixedRequestsDoNotMatchFixedProduction() {
        val settings = ComicProductionSettings(targetPanelCount = 12)
        val legacy = ComicChapter("legacy", "p", 1, "初雪", artStyle = settings.artStyle,
            panels = listOf(ComicPanel("p", 0, visualPrompt = "山")))
        val auto = legacy.copy(productionRequestRecorded = true)
        assertTrue(ComicBookPlanner.isExistingReusable(legacy, settings))
        assertFalse(ComicBookPlanner.isExistingReusable(auto, settings))
        val fixed = auto.copy(requestedPanelCount = 12)
        val mixed = fixed.copy(mixedAspectRequested = true)
        assertTrue(ComicBookPlanner.isExistingReusable(fixed, settings))
        assertFalse(ComicBookPlanner.isExistingReusable(mixed, settings))
        assertFalse(ComicBookPlanner.isExistingReusable(fixed, settings.copy(aspectOverride = null)))
        assertTrue(ComicBookPlanner.isExistingReusable(mixed, settings.copy(aspectOverride = null)))
    }

    @Test
    fun failedThirdCandidateKeepsTheFirstTwoAcrossRestart() = runTest {
        val store = ComicBookStore(temp.root)
        store.saveChapter(ComicChapter("ch", "p", 1, "初雨", panels = listOf(ComicPanel("panel", 0, visualPrompt = "雨"))))
        var calls = 0
        suspend fun draw() = ComicGenerationPipeline(ComicBookStore(temp.root), panelImageGenerator = { _, _, _, out ->
            calls++
            if (calls == 3) error("第三张中断")
            Result.success(writePng(out))
        }).generatePanelCandidates("p", "ch", "panel", candidateCount = 3, baseSeed = 1L)
        val partial = draw()
        assertEquals(2, partial.panels.single().candidates.size)
        assertEquals(2, checkNotNull(store.loadChapter("p", "ch")).panels.single().candidates.size)
        val dir = store.candidateResumeDir("p", "ch", "panel")
        val manifest = dir.resolve("manifest.json")
        val saved = manifest.readText()
        manifest.writeText("{")
        assertTrue(runCatching { draw() }.exceptionOrNull() is ComicCheckpointException)
        assertEquals("{", manifest.readText())
        assertTrue(manifest.delete())
        assertTrue(runCatching { draw() }.exceptionOrNull() is ComicCheckpointException)
        manifest.writeText(saved)
        val first = dir.listFiles()!!.first { it.extension == "png" }
        val bytes = first.readBytes()
        val orphan = first.copyTo(dir.resolve(first.nameWithoutExtension + "_interrupted.png"))
        assertTrue(runCatching { draw() }.exceptionOrNull() is ComicCheckpointException)
        assertTrue(orphan.delete())
        writePng(first, Color.RED)
        assertTrue(runCatching { draw() }.exceptionOrNull() is ComicCheckpointException)
        assertEquals(saved, manifest.readText())
        assertEquals(3, calls)
        first.writeBytes(bytes)
        val candidates = draw().panels.single().candidates
        assertEquals(4, calls)
        assertEquals(3, candidates.size)
        assertTrue(candidates.all { ComicExporter.isDecodableImage(File(it.imagePath)) })
        assertFalse(store.candidateResumeDir("p", "ch", "panel").exists())
    }

    @Test
    fun sparseCandidateCheckpointResumesWhenEarlierIndexFails() = runTest {
        val store = ComicBookStore(temp.root)
        store.saveChapter(ComicChapter("ch", "p", 1, "初雨", panels = listOf(ComicPanel("panel", 0, visualPrompt = "雨"))))
        var failedFirst = false
        val requestedSeeds = java.util.Collections.synchronizedList(mutableListOf<Long?>())
        suspend fun draw() = ComicGenerationPipeline(
            ComicBookStore(temp.root),
            seededGenerator = PanelImageGenerator { _, _, _, out, seed ->
                requestedSeeds += seed
                if (seed == 108L && !failedFirst) {
                    failedFirst = true
                    Result.failure(java.io.IOException("第一张临时失败"))
                } else {
                    Result.success(writePng(out))
                }
            }
        ).generatePanelCandidates("p", "ch", "panel", candidateCount = 2, baseSeed = 11L)

        val partial = draw()
        assertEquals(listOf(205L), partial.panels.single().candidates.map { it.seed })
        assertEquals(2, requestedSeeds.size)
        assertTrue(store.candidateResumeDir("p", "ch", "panel").resolve("manifest.json").isFile)

        val resumed = draw().panels.single().candidates
        assertEquals(listOf(108L, 205L), resumed.map { it.seed })
        assertEquals(2, requestedSeeds.count { it == 108L })
        assertEquals(1, requestedSeeds.count { it == 205L })
        assertFalse(store.candidateResumeDir("p", "ch", "panel").exists())
    }

    @Test
    fun interruptedCandidatesMatchActualCameraAndReferenceBytesRatherThanFileMetadata() = runTest {
        for (change in listOf("camera", "reference", "timestamp")) {
            val root = temp.newFolder(change)
            val store = ComicBookStore(root)
            val ref = File(root, "rain.png")
            // Choose two real PNGs of equal length without assuming a particular encoder.
            val bySize = mutableMapOf<Int, ByteArray>()
            val replacement = (0..255).firstNotNullOf { red ->
                val bytes = writePng(ref, Color.rgb(red, 40, 90)).readBytes()
                bySize.put(bytes.size, bytes)
            }
            val panel = ComicPanel("panel", 0, visualPrompt = "雨", sceneName = "街道")
            store.saveChapter(ComicChapter("ch", "p", 1, "初雨", panels = listOf(panel)))
            val angles = mutableListOf<String>()
            suspend fun draw() = ComicGenerationPipeline(ComicBookStore(root), panelImageGenerator = { draft, _, refs, out ->
                angles += draft.cameraAngle
                assertEquals(listOf(ref.path), refs)
                if (angles.size == 2) error("第二张中断")
                Result.success(writePng(out))
            }).generatePanelCandidates("p", "ch", "panel", candidateCount = 2, baseSeed = 1L,
                sceneReferenceMap = mapOf("街道" to ref.path))
            val partial = draw()
            assertEquals(1, partial.panels.single().candidates.size)
            val stamp = ref.lastModified()
            when (change) {
                "camera" -> store.updatePanel("p", "ch", "panel") { it.copy(cameraAngle = "俯拍") }
                "reference" -> {
                    assertEquals(ref.length(), replacement.size.toLong())
                    assertFalse(ref.readBytes().contentEquals(replacement))
                    ref.writeBytes(replacement)
                    assertTrue(ref.setLastModified(stamp))
                }
                "timestamp" -> assertTrue(ref.setLastModified(stamp - 60_000))
            }
            val updated = draw()
            assertEquals(if (change == "timestamp") 2 else 3, updated.panels.single().candidates.size)
            assertEquals(change, if (change == "timestamp") 3 else 4, angles.size)
            if (change == "camera") assertEquals(listOf("俯拍", "俯拍"), angles.takeLast(2))
        }
    }

    @Test
    fun candidateOverflowOnlyReclaimsUnreferencedDrawingsAndSkipsAnIncompleteScan() = runTest {
        val store = ComicBookStore(temp.root)
        store.saveChapter(ComicChapter("ch", "p", 1, "初雨", panels = listOf(ComicPanel("panel", 0, visualPrompt = "雨"))))
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, out -> Result.success(writePng(out)) })
        suspend fun draw(seed: Long) = pipeline.generatePanelCandidates("p", "ch", "panel", candidateCount = 4, baseSeed = seed)
            .panels.single().candidates.map { File(it.imagePath) }
        val first = draw(1)
        assertEquals(4, first.size)
        val bibles = ComicBibleStore(temp.root)
        bibles.saveBible(ComicBibleState("other", characters = listOf(
            ComicCharacterBibleEntry("甲", frontPortraitPath = first[0].path))))
        val shared = store.saveChapter(ComicChapter("shared", "other", 1, "雨巷", panels = listOf(
            ComicPanel("ref", 0, visualPrompt = "雨", imagePath = first[1].path))))
        store.updateContinuity(shared, "雨停了")
        val current = checkNotNull(store.loadChapter("other", "shared"))
        store.saveChapter(current.copy(panels = listOf(current.panels.single().copy(imagePath = ""))))
        val owner = checkNotNull(store.loadChapter("p", "ch"))
        store.saveChapter(owner.copy(panels = listOf(owner.panels.single().copy(historyImagePaths = listOf(first[2].path)))))
        val second = draw(2).take(4)
        assertTrue(first.all { it.exists() })
        val remaining = draw(3)
        assertEquals(8, remaining.size)
        assertTrue(remaining.none { it in first })
        assertTrue(first.take(3).all { ComicExporter.isDecodableImage(it) })
        assertFalse(first.last().exists())
        File(temp.root, "agent_comics/other/comic_bible.json").writeText("{")
        val next = draw(4)
        assertTrue(next.none { it in second })
        assertTrue(second.all { it.exists() })
        assertTrue(next.all { ComicExporter.isDecodableImage(it) })
    }

    @Test
    fun replacementConfirmationRejectsStaleRevisionsAndNeverGrantsAPassingScore() {
        val store = ComicBookStore(temp.root)
        val original = writePng(File(store.chapterMediaDir("p", "ch"), "original.png"))
        val panel = ComicPanel("panel", 0, visualPrompt = "雨", status = ComicPanelStatus.READY,
            imagePath = original.absolutePath, needsRedraw = true)
        val initial = store.saveChapter(ComicChapter("ch", "p", 1, "初雨", panels = listOf(panel)))
        val changed = checkNotNull(store.replacePanelImageFromFile("p", "ch", "panel",
            writePng(File(temp.root, "new.png")), initial))
        assertFalse(changed.panels.single().canInspectDrawing())
        val restored = checkNotNull(store.revertPanelRevision("p", "ch", "panel", original.absolutePath, changed))
        assertTrue(runCatching { store.confirmReplacement(changed, "panel") }.isFailure)
        val confirmed = store.confirmReplacement(restored, "panel").panels.single()
        assertTrue(confirmed.canInspectDrawing())
        assertEquals(ComicQualityStatus.NOT_CHECKED, confirmed.qualityStatus)
        assertFalse(confirmed.isProductionReady(true, true))
    }

}
